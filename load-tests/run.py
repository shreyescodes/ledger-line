#!/usr/bin/env python3
"""Run one benchmark against the isolated Ledgerline Compose stack."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import threading
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
COMPOSE_DIR = ROOT / "infra/compose"
COMPOSE = [
    "docker", "compose", "-p", "ledgerline-perf",
    "-f", str(COMPOSE_DIR / "compose.yaml"), "-f", str(ROOT / "load-tests/compose.yaml"),
]
ISSUER = "http://localhost:18180"
LEDGER = "http://127.0.0.1:18081/v1"
PSP = "http://127.0.0.1:18083/control/behaviour"
APP = "http://127.0.0.1:18082/v1"
PROFILES = {
    "steady": 12, "duplicates": 10, "hot-account": 18, "slow-psp": 10,
    "ledger-hot": 220, "ledger-distributed": 220,
}
POLL_INTERVAL = 0.75


def shell(args, **kwargs):
    return subprocess.check_output(args, cwd=ROOT, text=True, **kwargs).strip()


def api(url, token=None, tenant=None, body=None, method=None):
    headers = {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if tenant:
        headers["X-Tenant-Id"] = tenant
    if body is not None:
        headers["Content-Type"] = "application/json"
        headers["Idempotency-Key"] = str(uuid4())
    request = Request(
        url, headers=headers, method=method,
        data=None if body is None else json.dumps(body).encode(),
    )
    try:
        with urlopen(request, timeout=30) as response:
            return json.load(response)
    except HTTPError as error:
        raise RuntimeError(f"{error.code} {error.reason} at {url}") from None


def db(database, sql):
    return shell(COMPOSE + ["exec", "-T", "postgres", "psql", "-XAt", "-v", "ON_ERROR_STOP=1",
                            "-U", "postgres", "-d", database, "-c", sql], timeout=20)


def credentials(tenant):
    env = dict(os.environ, KEYCLOAK_URL=ISSUER)
    client = f"perf-{tenant}"
    values = dict(line.split("=", 1) for line in shell(
        [str(COMPOSE_DIR / "new-tenant.sh"), client, tenant], env=env, timeout=30,
    ).splitlines())
    ops = shell([str(COMPOSE_DIR / "token.sh"), "operations"], env=env, timeout=30)
    tenant_env = dict(env, CLIENT_SECRET=values["CLIENT_SECRET"])
    shop = shell([str(COMPOSE_DIR / "token.sh"), values["CLIENT_ID"]], env=tenant_env, timeout=30)
    return ops, shop


def setup():
    tenant = str(uuid4())
    ops, shop = credentials(tenant)

    def account(kind):
        return api(f"{LEDGER}/accounts", ops, tenant, {"type": kind, "currency": "INR"})["id"]

    wallets = [account("CUSTOMER_WALLET") for _ in range(64)]
    merchants = [account("MERCHANT") for _ in range(16)]
    clearing = api(f"{LEDGER}/system-accounts/PSP_CLEARING/INR", ops, tenant, method="PUT")["id"]
    for start in range(0, len(wallets), 32):
        group = wallets[start:start + 32]
        api(f"{LEDGER}/transactions", ops, tenant, {
            "type": "TOP_UP", "reference": "load-fixture", "entries": [
                {"accountId": clearing, "side": "DEBIT", "amount": len(group) * 1_000_000, "currency": "INR"},
                *[{"accountId": wallet, "side": "CREDIT", "amount": 1_000_000, "currency": "INR"} for wallet in group],
            ],
        })
    return ops, {"tenant": tenant, "token": shop, "wallets": wallets, "merchants": merchants}


def cpu_usage():
    values = dict(line.split() for line in shell(
        COMPOSE + ["exec", "-T", "postgres", "cat", "/sys/fs/cgroup/cpu.stat"], timeout=10,
    ).splitlines())
    return int(values["usage_usec"])


def sample_locks(stop, out):
    # Each sampled backend marked active was running a statement or waiting on it at that instant.
    with out.open("w") as stream:
        while not stop.wait(POLL_INTERVAL):
            try:
                sample = db("postgres", """
                    SELECT json_build_object(
                      'at', clock_timestamp(),
                      'backends', coalesce(json_object_agg(backend, count), '{}'::json))
                    FROM (
                      SELECT concat(datname, '/', coalesce(wait_event_type, 'running'), '/',
                                    coalesce(wait_event, 'none')) AS backend, count(*)
                      FROM pg_stat_activity
                      WHERE datname IN ('ledger', 'payment') AND state = 'active'
                      GROUP BY 1
                    ) AS states
                """)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                sample = '{"error":"sample unavailable"}'
            stream.write(sample + "\n")


def outcomes(profile, tenant):
    if profile.startswith("ledger-"):
        return {}
    return json.loads(db("payment", f"""
        SELECT coalesce(json_object_agg(state, count), '{{}}'::json)
        FROM (SELECT state, count(*) FROM payment WHERE tenant_id = '{tenant}' GROUP BY state) AS totals
    """))


def reconcile(profile, tenant, ops):
    began = time.monotonic()
    final = {"COMPLETED", "COMPENSATED", "FAILED"}
    while True:
        counts = outcomes(profile, tenant)
        if counts.keys() <= final or time.monotonic() - began >= 45:
            break
        time.sleep(1)
    credit = json.loads(db("ledger", f"""
        SELECT json_build_object('transactions', count(DISTINCT e.transaction_id),
                                 'credits', count(*), 'minor_units', coalesce(sum(e.amount), 0))
          FROM entry e JOIN account a ON a.id = e.account_id AND a.tenant_id = e.tenant_id
         WHERE e.tenant_id = '{tenant}' AND a.type = 'MERCHANT' AND e.side = 'CREDIT'
    """))
    invariants = api(f"{LEDGER}/invariants", ops, tenant)
    return {
        "payment_states": counts, "drain_seconds": time.monotonic() - began,
        "merchant_postings": credit, "ledger_invariants": invariants,
    }


def metric(summary, name, stat="count"):
    return summary["metrics"].get(name, {}).get("values", {}).get(stat, 0)


def run(args):
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=False)
    for service in ("ledger-service", "payment-service", "mock-psp"):
        url = {"ledger-service": LEDGER, "payment-service": APP, "mock-psp": PSP}[service]
        base = url.split("/v1")[0].split("/control")[0]
        api(f"{base}/actuator/health/readiness")
    ops, fixture = setup()
    if args.profile.startswith("ledger-"):
        fixture["token"] = ops
    api(PSP, body={"latencyMillis": 200} if args.profile == "slow-psp" else {}, method="PUT")
    sampler_stop = threading.Event()
    sampler = threading.Thread(target=sample_locks, args=(sampler_stop, out / "waits.jsonl"))
    try:
        with tempfile.TemporaryDirectory(prefix="ledgerline-perf-") as temp:
            local_fixture = Path(temp) / "fixture.json"
            local_fixture.write_text(json.dumps(fixture))
            env = dict(os.environ, LEDGERLINE_PROFILE=args.profile, LEDGERLINE_RATE=str(args.rate),
                       LEDGERLINE_SECONDS=str(args.seconds), LEDGERLINE_FIXTURE=str(local_fixture),
                       LEDGERLINE_SUMMARY=str(out / "k6.json"))
            before = cpu_usage()
            start = time.monotonic()
            sampler.start()
            try:
                with (out / "k6.log").open("w") as log:
                    process = subprocess.run(
                        [args.k6, "run", "--quiet", "--no-color", str(ROOT / "load-tests/payments.js")],
                        cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT,
                        timeout=args.seconds + 50, check=False,
                    )
            finally:
                cpu_after = cpu_usage()
                duration = time.monotonic() - start
                sampler_stop.set()
                sampler.join()
        if not (out / "k6.json").exists():
            raise RuntimeError(f"k6 did not write a summary. See {out / 'k6.log'}.")
        summary = json.loads((out / "k6.json").read_text())
        result = reconcile(args.profile, fixture["tenant"], ops)
    finally:
        api(PSP, body={}, method="PUT")
    waits = Counter()
    lines = (out / "waits.jsonl").read_text().splitlines()
    for line in lines:
        waits.update(json.loads(line).get("backends", {}))
    accepted = metric(summary, "originals_accepted")
    totals = result["merchant_postings"]
    expected = totals["transactions"] == accepted and totals["credits"] == accepted and totals["minor_units"] == accepted * 23
    if not args.profile.startswith("ledger-"):
        expected = expected and result["payment_states"] == {"COMPLETED": accepted}
    ledger_environment = dict(line.split("=", 1) for line in shell(
        ["docker", "inspect", "-f", "{{range .Config.Env}}{{println .}}{{end}}", "ledgerline-perf-ledger-service-1"]
    ).splitlines() if "=" in line)
    admission = json.loads(ledger_environment.get("SPRING_APPLICATION_JSON", "{}"))
    info = {
        "credit_admission_override": admission.get("ledger", {}).get("posting", {}).get("credit-admission-enabled"),
        "profile": args.profile,
        "target_iterations_per_second": args.rate,
        "scheduled_seconds": args.seconds,
        "measurement_wall_seconds": duration,
        "cpu_before_usec": before,
        "cpu_after_usec": cpu_after,
        "mean_postgres_cpu_percent_of_one_core": (cpu_after - before) / duration / 10_000,
        "wait_snapshot_count": len(lines),
        "wait_samples": dict(waits),
        "host": platform.platform(),
        "host_logical_cpu": os.cpu_count(),
        "docker_vm_cpus": int(shell(["docker", "info", "--format", "{{.NCPU}}"])),
        "k6_version": shell([args.k6, "version"]),
        "git_head": shell(["git", "rev-parse", "HEAD"]),
        "ledger_image_id": shell(["docker", "inspect", "-f", "{{.Image}}", "ledgerline-perf-ledger-service-1"]),
        "payment_image_id": shell(["docker", "inspect", "-f", "{{.Image}}", "ledgerline-perf-payment-service-1"]),
        "postgres_version": db("postgres", "SHOW server_version"),
        "latency_ms": {key: metric(summary, "write_latency", key) for key in ("p(50)", "p(95)", "p(99)")},
        "writes": metric(summary, "http_reqs"),
        "writes_per_scheduled_second": metric(summary, "http_reqs") / args.seconds,
        "write_error_rate": metric(summary, "write_errors", "rate"),
        "accepted_originals": accepted,
        "accepted_originals_per_scheduled_second": accepted / args.seconds,
        "accepted_pending_responses": metric(summary, "writes_pending"),
        "duplicate_requests": metric(summary, "duplicate_requests"),
        "duplicate_mismatches": metric(summary, "duplicate_mismatches"),
        "dropped_iterations": metric(summary, "dropped_iterations"),
        **result, "accepted_writes_match_ledger": expected,
    }
    (out / "report.json").write_text(json.dumps(info, indent=2) + "\n")
    print(json.dumps(info, indent=2))
    return int(process.returncode != 0 or not accepted or not expected or not result["ledger_invariants"]["ok"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", required=True, choices=PROFILES)
    parser.add_argument("--rate", type=int)
    parser.add_argument("--seconds", type=int, default=15)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--k6", default=shutil.which("k6"))
    args = parser.parse_args()
    if not args.k6:
        parser.error("Install k6 or supply --k6 /path/to/k6.")
    if args.rate is None:
        args.rate = PROFILES[args.profile]
    if args.rate < 1 or not 1 <= args.seconds <= 120:
        parser.error("Use a positive request rate and a duration from 1 through 120 seconds.")
    raise SystemExit(run(args))
