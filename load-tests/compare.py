#!/usr/bin/env python3
"""Compare versions of ledger-service in turns, so that a warm or busy laptop hits them all alike.

Example: busy accounts with one balance and with eight.

  load-tests/compare.py --out /tmp/parts \\
      --variant one LEDGERLINE_PERF_FEE_PARTS=1 LEDGERLINE_PERF_MERCHANT_PARTS=1 \\
      --variant eight LEDGERLINE_PERF_FEE_PARTS=8 LEDGERLINE_PERF_MERCHANT_PARTS=8

Every turn starts ledger-service afresh, warms it up and runs every profile once. summary.md is
rewritten after each turn, so a run that is stopped early leaves what it has.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
from statistics import median
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
PROFILES = ["many-accounts", "hot-account", "ledger-distributed", "ledger-hot", "ledger-fees"]
WARMUP = [("steady", 10), ("ledger-distributed", 15)]
# Seconds. The old runs needed 3 beside their window. The start of ledger-service is a guess.
RUN_OVERHEAD, START = 5, 30
# With four runs each, pure chance puts all runs of one version ahead of the other in 2 of 70 cases.
ENOUGH = 4


def turns(names, rounds):
    """Every second round goes backwards: whatever grows steadily, like heat, evens out."""
    return [name for number in range(rounds) for name in (names if number % 2 == 0 else names[::-1])]


def expected_seconds(number_of_turns, profiles, seconds, rest):
    warmup = sum(length + RUN_OVERHEAD for _, length in WARMUP)
    turn = START + warmup + len(profiles) * (seconds + RUN_OVERHEAD)
    return number_of_turns * turn + (number_of_turns - 1) * rest


def measures(report):
    """The numbers that count for a profile, as name: (value, whether more is better)."""
    found = {"p95 ms": (report["latency_ms"]["p(95)"], False)}
    if "clients" in report["load"]:
        found = {"accepted/s": (report["accepted_originals_per_second"], True), **found}
    if report["bystander_latency_ms"]:
        found["bystanders p95 ms"] = (report["bystander_latency_ms"]["p(95)"], False)
    found["wait for a connection ms"] = (report["mean_wait_for_a_connection_ms"]["ledger"], False)
    found["connections waiting for a row"] = (waiting_for_a_row(report), False)
    return found


def waiting_for_a_row(report):
    """How many of the ledger's database connections waited for a locked row, on average per look."""
    waits = sum(report["wait_samples"].get(f"ledger/Lock/{kind}", 0) for kind in ("transactionid", "tuple"))
    return waits / max(1, report["wait_snapshot_count"])


def shown(number):
    return f"{number:.1f}" if number < 10 else f"{number:,.0f}"


def verdict(first, second, more_is_better):
    """Which of two lists of runs is better: "first", "second", or None if they overlap."""
    if min(len(first), len(second)) < ENOUGH:
        return None
    if max(first) < min(second):
        return "second" if more_is_better else "first"
    if max(second) < min(first):
        return "first" if more_is_better else "second"
    return None


def clean(report):
    return report["accepted_writes_match_ledger"] and report["ledger_invariants"]["ok"]


def summary(names, reports, newcomers=()):
    """A Markdown table. The first name is the version that the others are compared with.

    newcomers: containers that started after the comparison did
    """
    lines = ["| Profile | Measure | " + " | ".join(names) + " | Better |", "|---|---|" + "---:|" * len(names) + "---|"]
    for profile in dict.fromkeys(report["profile"] for _, report in reports):
        runs = {name: [measures(r) for n, r in reports if n == name and r["profile"] == profile] for name in names}
        for measure in next(run[0] for run in runs.values() if run):
            values = {name: [run[measure][0] for run in runs[name]] for name in names}
            more_is_better = next(run[0] for run in runs.values() if run)[measure][1]
            cells = [f"{shown(median(v))} ({shown(min(v))} to {shown(max(v))})" if v else "" for v in values.values()]
            better = []
            for name in names[1:]:
                winner = verdict(values[names[0]], values[name], more_is_better)
                better.append({"first": names[0], "second": name, None: "not clear"}[winner])
            lines.append(f"| `{profile}` | {measure} | " + " | ".join(cells) + " | " + ", ".join(better) + " |")
    fewest = min(sum(n == name and r["profile"] == p for n, r in reports)
                 for name in names for p in {r["profile"] for _, r in reports})
    lines += ["", f"Median, and lowest to highest, of at least {fewest} runs. A version counts as better only "
              f"if all its runs beat all runs of the other, and with at least {ENOUGH} runs each."]
    dropped = sum(r["dropped_iterations"] for _, r in reports)
    errors = sum(r["write_error_rate"] > 0 for _, r in reports)
    wrong = sum(not clean(r) for _, r in reports)
    lines.append(f"Runs with failed requests: {errors}. Requests not sent in time: {dropped:,.0f}. "
                 f"Runs whose books don't match the accepted requests: {wrong}.")
    power = sorted({r["power"] for _, r in reports})
    lines.append(f"Power: {power[0]}." if len(power) == 1 else
                 f"**The power changed on the way ({'; '.join(power)}), so the runs can't be compared.**")
    load = {name: [r["load_average_before"] for n, r in reports if n == name] for name in names}
    lines.append("Load of the computer before the runs: " +
                 ", ".join(f"{name} {median(v):.0f} ({min(v):.0f} to {max(v):.0f})" for name, v in load.items() if v) + ".")
    if newcomers:
        lines.append(f"**Started meanwhile, so the runs were disturbed: {', '.join(sorted(newcomers))}.**")
    return "\n".join(lines) + "\n"


def other_containers():
    listed = subprocess.run(
        ["docker", "ps", "--format", '{{.Label "com.docker.compose.project"}}\t{{.Names}}'],
        capture_output=True, text=True, check=True).stdout.splitlines()
    return [line.split("\t") for line in listed if not line.startswith("ledgerline-perf\t")]


def compare(args, order):
    others = other_containers()
    if any(project == "ledgerline" for project, _ in others):
        sys.exit("The normal stack is running, and its background jobs would disturb the numbers. Stop it: make down")
    if others:
        print("Also running, and maybe disturbing: " + ", ".join(name for _, name in others))
    args.out.mkdir(parents=True)
    names = list(args.variants)
    (args.out / "setup.json").write_text(json.dumps({
        "variants": args.variants, "order": order, "profiles": args.profiles, "seconds": args.seconds,
        "rest": args.rest, "other_containers": [name for _, name in others]}, indent=2) + "\n")

    def run(name, profile, seconds, out):
        with out.with_suffix(".log").open("w") as log:
            code = subprocess.run([ROOT / "load-tests/run.py", "--k6", args.k6, "--profile", profile,
                                   "--seconds", str(seconds), "--out", out], stdout=log, stderr=log,
                                  env={**os.environ, **args.variants[name]}).returncode
        if not (out / "report.json").exists():
            sys.exit(f"{profile} stopped with exit code {code}, see {out.with_suffix('.log')}")
        return json.loads((out / "report.json").read_text())

    subprocess.run([ROOT / "load-tests/stack.sh", "up"], check=True)
    reports, newcomers = [], set()
    for number, name in enumerate(order, 1):
        if number > 1:
            time.sleep(args.rest)
        print(f"Turn {number} of {len(order)}: {name}", flush=True)
        subprocess.run([ROOT / "load-tests/stack.sh", "ledger"], check=True, env={**os.environ, **args.variants[name]})
        turn = args.out / f"{number:02}-{name}"
        turn.mkdir()
        for profile, seconds in WARMUP:
            run(name, profile, seconds, turn / f"warmup-{profile}")
        for profile in args.profiles:
            reports.append((name, run(name, profile, args.seconds, turn / profile)))
        appeared = {other for _, other in other_containers()} - {other for _, other in others}
        if appeared - newcomers:
            print("Started meanwhile, and disturbing: " + ", ".join(sorted(appeared - newcomers)), flush=True)
        newcomers |= appeared
        (args.out / "summary.md").write_text(summary(names, reports, newcomers))
    print((args.out / "summary.md").read_text())
    return int(not all(clean(report) for _, report in reports))


def variant(words):
    name, *settings = words
    if not name.replace("-", "").isalnum() or not all("=" in setting for setting in settings):
        raise ValueError(f"not a name with settings like KEY=VALUE: {' '.join(words)}")
    return name, dict(setting.split("=", 1) for setting in settings)


def arguments(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--variant", nargs="+", action="append", required=True, metavar=("NAME", "KEY=VALUE"))
    parser.add_argument("--rounds", type=int, default=ENOUGH, help="how often each version has its turn")
    parser.add_argument("--profiles", nargs="+", default=PROFILES)
    parser.add_argument("--seconds", type=int, default=20, help="length of one measurement")
    parser.add_argument("--rest", type=int, default=30, help="pause between turns, to cool down")
    parser.add_argument("--k6", default=shutil.which("k6"))
    parser.add_argument("--plan", action="store_true", help="only print the order and how long it takes")
    args = parser.parse_args(argv)
    try:
        args.variants = dict(map(variant, args.variant))
    except ValueError as error:
        parser.error(str(error))
    if len(args.variants) < 2 or len(args.variants) != len(args.variant):
        parser.error("Name at least two versions, each once.")
    if args.rounds < 1 or args.rest < 0:
        parser.error("Use at least one round and no negative rest.")
    if not args.plan and args.out.exists():
        parser.error(f"{args.out} exists already.")
    if not args.plan and not args.k6:
        parser.error("Install k6 or supply --k6 /path/to/k6.")
    return args


if __name__ == "__main__":
    options = arguments()
    sequence = turns(list(options.variants), options.rounds)
    minutes = expected_seconds(len(sequence), options.profiles, options.seconds, options.rest) / 60
    print(f"{' '.join(sequence)}: about {minutes:.0f} minutes", flush=True)
    if options.rounds < ENOUGH:
        print(f"With fewer than {ENOUGH} rounds the summary won't call any version better.")
    if not options.plan:
        raise SystemExit(compare(options, sequence))
