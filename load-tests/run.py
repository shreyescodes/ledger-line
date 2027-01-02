#!/usr/bin/env python3
"""Run one benchmark against the isolated Ledgerline Compose stack."""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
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
# "rate" sends so many requests a second, "clients" so many at a time. See README.md.
PROFILES = {
    "steady": {"rate": 12},
    "duplicates": {"rate": 10},
    "slow-psp": {"rate": 10},
    "many-accounts": {"clients": 16},
    "hot-account": {"clients": 16},
    "ledger-distributed": {"clients": 32, "bystanders": 20},
    "ledger-hot": {"clients": 32, "bystanders": 20},
    "ledger-fees": {"clients": 32, "bystanders": 20},
}
# Payment-service takes 2%, so that a payment writes to the account for fees like a real one does.
AMOUNT = 2_500
FEE = 50
FUNDS = 1_000_000_000  # per wallet, more than a run can spend
POLL_INTERVAL = 0.75
# Among how many balances the busy merchant shares its payments (ADR-0048).
MERCHANT_PARTS = int(os.environ.get("LEDGERLINE_PERF_MERCHANT_PARTS", "1"))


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

    def system_account(kind):
        return api(f"{LEDGER}/system-accounts/{kind}/INR", ops, tenant, method="PUT")["id"]

    def accounts(kind, number):
        return list(pool.map(
            lambda _: api(f"{LEDGER}/accounts", ops, tenant, {"type": kind, "currency": "INR"})["id"],
            range(number)))

    with ThreadPoolExecutor(8) as pool:
        def group(number):
            return {"wallets": accounts("CUSTOMER_WALLET", number), "merchants": accounts("MERCHANT", number),
                    "others": accounts("MERCHANT", number)}

        busy, bystanders = group(64), group(16)
    clearing, fees = system_account("PSP_CLEARING"), system_account("FEE_REVENUE")
    if MERCHANT_PARTS > 1:
        # The profiles for one busy merchant all pay this one.
        url = f"{LEDGER}/accounts/{busy['merchants'][0]}/parts"
        shared = api(url, ops, tenant, {"parts": MERCHANT_PARTS}, "PUT")["parts"]
        if len(shared) != MERCHANT_PARTS:
            raise RuntimeError(f"the busy merchant has {len(shared)} parts, not {MERCHANT_PARTS}")
    payers = busy["wallets"] + bystanders["wallets"]
    for start in range(0, len(payers), 40):
        funded = payers[start:start + 40]
        api(f"{LEDGER}/transactions", ops, tenant, {
            "type": "TOP_UP", "reference": "load-fixture", "entries": [
                {"accountId": clearing, "side": "DEBIT", "amount": len(funded) * FUNDS, "currency": "INR"},
                *[{"accountId": wallet, "side": "CREDIT", "amount": FUNDS, "currency": "INR"} for wallet in funded],
            ],
        })
    return ops, {
        "tenant": tenant, "token": shop, "amount": AMOUNT, "fee": FEE, "fees": fees,
        **busy, "bystanders": bystanders,
    }


def power():
    """Where a Mac gets its power from, and if it saves some. Both change how fast it is."""
    if platform.system() != "Darwin":
        return "unknown"
    source = "battery" if "'Battery Power'" in shell(["pmset", "-g", "batt"]) else "mains"
    saving = any(line.split() == ["lowpowermode", "1"] for line in shell(["pmset", "-g"]).splitlines())
    return f"{source}, low power mode {'on' if saving else 'off'}"


def cpu_usage():
    values = dict(line.split() for line in shell(
        COMPOSE + ["exec", "-T", "postgres", "cat", "/sys/fs/cgroup/cpu.stat"], timeout=10,
    ).splitlines())
    return int(values["usage_usec"])


def pool_totals():
    """Per service: how often a request got a database connection so far, and how long that took together."""
    totals = {}
    for service, url in (("ledger", LEDGER), ("payment", APP)):
        with urlopen(url.split("/v1")[0] + "/actuator/prometheus", timeout=10) as response:
            lines = response.read().decode().splitlines()
        totals[service] = [sum(float(line.rsplit(" ", 1)[1]) for line in lines
                               if line.startswith(f"hikaricp_connections_acquire_seconds_{what}{{"))
                           for what in ("count", "sum")]
    return totals


def mean_waits(before, after):
    """Mean time in ms that a request waited for a connection from the pool, per service."""
    return {service: 1000 * (after[service][1] - before[service][1]) / max(1, after[service][0] - before[service][0])
            for service in after}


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
    postings = json.loads(db("ledger", f"""
        SELECT json_build_object('transactions', count(DISTINCT t.id),
                                 'minor_units', coalesce(sum(e.amount), 0),
                                 'fees', coalesce(sum(e.amount) FILTER (WHERE a.type = 'FEE_REVENUE'), 0))
          FROM ledger_transaction t
          JOIN entry e ON e.transaction_id = t.id AND e.tenant_id = t.tenant_id
          JOIN account a ON a.id = e.account_id AND a.tenant_id = e.tenant_id
         WHERE t.tenant_id = '{tenant}' AND t.type = 'PAYMENT' AND e.side = 'CREDIT'
    """))
    invariants = api(f"{LEDGER}/invariants", ops, tenant)
    return {
        "payment_states": counts, "drain_seconds": time.monotonic() - began,
        "postings": postings, "ledger_invariants": invariants,
    }


def expected_postings(profile, accepted, bystanders):
    """What the books must show if every accepted request was posted exactly once."""
    with_fee = accepted if not profile.startswith("ledger-") or profile == "ledger-fees" else 0
    return {"transactions": accepted + bystanders, "minor_units": (accepted + bystanders) * AMOUNT,
            "fees": with_fee * FEE}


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
            load = {f"LEDGERLINE_{name.upper()}": str(value) for name, value in PROFILES[args.profile].items()}
            env = dict(os.environ, **load, LEDGERLINE_PROFILE=args.profile,
                       LEDGERLINE_SECONDS=str(args.seconds), LEDGERLINE_FIXTURE=str(local_fixture),
                       LEDGERLINE_SUMMARY=str(out / "k6.json"))
            busy = os.getloadavg()[0]
            before = cpu_usage()
            pools = pool_totals()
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
                pool_waits = mean_waits(pools, pool_totals())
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
    bystanders = metric(summary, "bystanders_accepted")
    expected = result["postings"] == expected_postings(args.profile, accepted, bystanders)
    if not args.profile.startswith("ledger-"):
        expected = expected and result["payment_states"] == {"COMPLETED": accepted}
    ledger_environment = dict(line.split("=", 1) for line in shell(
        ["docker", "inspect", "-f", "{{range .Config.Env}}{{println .}}{{end}}", "ledgerline-perf-ledger-service-1"]
    ).splitlines() if "=" in line)
    info = {
        "ledger_settings": {name: value for name, value in ledger_environment.items() if name.startswith("LEDGER_POSTING_")},
        "merchant_parts": MERCHANT_PARTS,
        "profile": args.profile,
        "load": PROFILES[args.profile],
        "amount": AMOUNT,
        "load_average_before": busy,
        "power": power(),
        "scheduled_seconds": args.seconds,
        "measurement_wall_seconds": duration,
        "cpu_before_usec": before,
        "cpu_after_usec": cpu_after,
        "mean_postgres_cpu_percent_of_one_core": (cpu_after - before) / duration / 10_000,
        "wait_snapshot_count": len(lines),
        "wait_samples": dict(waits),
        "mean_wait_for_a_connection_ms": pool_waits,
        "host": platform.platform(),
        "host_logical_cpu": os.cpu_count(),
        "docker_vm_cpus": int(shell(["docker", "info", "--format", "{{.NCPU}}"])),
        "k6_version": shell([args.k6, "version"]),
        "git_head": shell(["git", "rev-parse", "HEAD"]),
        "ledger_image_id": shell(["docker", "inspect", "-f", "{{.Image}}", "ledgerline-perf-ledger-service-1"]),
        "payment_image_id": shell(["docker", "inspect", "-f", "{{.Image}}", "ledgerline-perf-payment-service-1"]),
        "postgres_version": db("postgres", "SHOW server_version"),
        "latency_ms": {key: metric(summary, "write_latency", key) for key in ("p(50)", "p(95)", "p(99)")},
        "bystander_latency_ms": {
            key: metric(summary, "bystander_latency", key) for key in ("p(50)", "p(95)", "p(99)")
        } if bystanders else None,
        "requests": metric(summary, "http_reqs"),
        "write_error_rate": metric(summary, "write_errors", "rate"),
        "accepted_originals": accepted,
        "accepted_originals_per_second": accepted / args.seconds,
        "accepted_bystanders": bystanders,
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
    parser.add_argument("--seconds", type=int, default=20)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--k6", default=shutil.which("k6"))
    args = parser.parse_args()
    if not args.k6:
        parser.error("Install k6 or supply --k6 /path/to/k6.")
    if not 1 <= args.seconds <= 120:
        parser.error("Use a duration from 1 to 120 seconds.")
    raise SystemExit(run(args))
