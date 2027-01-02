"""Tests the parts that need no containers: python3 -m unittest discover load-tests"""
import unittest

import compare
import run


def report(profile, accepted=100.0, p95=50.0, bystanders=None, ok=True, load=None, power="mains"):
    return {
        "profile": profile, "load": load or run.PROFILES[profile], "accepted_originals_per_second": accepted,
        "latency_ms": {"p(95)": p95}, "bystander_latency_ms": bystanders and {"p(95)": bystanders},
        "dropped_iterations": 0, "write_error_rate": 0, "power": power,
        "accepted_writes_match_ledger": ok, "ledger_invariants": {"ok": True},
        "load_average_before": 5.0, "mean_wait_for_a_connection_ms": {"ledger": 1.0, "payment": 1.0},
        "wait_snapshot_count": 4, "wait_samples": {
            "ledger/Lock/transactionid": 5, "ledger/Lock/tuple": 1, "ledger/Lock/extend": 9,
            "ledger/LWLock/WALWrite": 9, "payment/Lock/transactionid": 9},
    }


class CompareTest(unittest.TestCase):

    def test_every_second_round_goes_backwards(self):
        self.assertEqual(compare.turns(["off", "on"], 4), ["off", "on", "on", "off", "off", "on", "on", "off"])

    def test_a_steady_slowdown_hits_both_versions_alike(self):
        order = compare.turns(["off", "on"], 4)
        places = {name: sum(i for i, turn in enumerate(order) if turn == name) for name in ("off", "on")}
        self.assertEqual(places["off"], places["on"])

    def test_overlapping_runs_are_no_result(self):
        self.assertIsNone(compare.verdict([100, 110, 120, 130], [125, 140, 150, 160], True))

    def test_runs_that_dont_overlap_are_one(self):
        slow, fast = [100, 110, 120, 130], [140, 150, 160, 170]
        self.assertEqual(compare.verdict(slow, fast, more_is_better=True), "second")
        self.assertEqual(compare.verdict(slow, fast, more_is_better=False), "first")
        self.assertEqual(compare.verdict(fast, slow, more_is_better=True), "first")

    def test_the_runs_of_december_prove_nothing(self):
        # One run each: p95 of hot-account with the queue off and on.
        self.assertIsNone(compare.verdict([1_181], [342], more_is_better=False))

    def test_the_summary_names_a_better_version_only_if_it_is_clear(self):
        reports = []
        for i in range(4):
            reports.append(("off", report("ledger-hot", accepted=200 + i, bystanders=40 + i)))
            reports.append(("on", report("ledger-hot", accepted=300 + i, bystanders=41 + i)))
        table = compare.summary(["off", "on"], reports)
        self.assertIn("| `ledger-hot` | accepted/s | 202 (200 to 203) | 302 (300 to 303) | on |", table)
        self.assertIn("| `ledger-hot` | bystanders p95 ms | 42 (40 to 43) | 42 (41 to 44) | not clear |", table)

    def test_a_fixed_rate_is_judged_by_latency_only(self):
        self.assertEqual(list(compare.measures(report("steady"))), ["p95 ms", "wait for a connection ms", "connections waiting for a row"])

    def test_only_waits_of_the_ledger_for_a_row_count(self):
        self.assertEqual(compare.waiting_for_a_row(report("ledger-hot")), 1.5)
        table = compare.summary(["off", "on"], [("off", report("ledger-hot"))])
        self.assertIn("| connections waiting for a row | 1.5 (1.5 to 1.5) |", table)

    def test_the_summary_works_after_the_first_turn_and_counts_wrong_books(self):
        table = compare.summary(["off", "on"], [("off", report("hot-account", ok=False))])
        self.assertIn("books don't match the accepted requests: 1.", table)

    def test_the_summary_warns_if_the_power_changed(self):
        runs = [("off", report("hot-account")), ("on", report("hot-account", power="battery"))]
        self.assertIn("The power changed", compare.summary(["off", "on"], runs))
        self.assertIn("Power: mains.", compare.summary(["off", "on"], runs[:1]))

    def test_the_summary_names_what_started_meanwhile(self):
        runs = [("off", report("hot-account"))]
        self.assertIn("so the runs were disturbed: other-db.", compare.summary(["off", "on"], runs, {"other-db"}))
        self.assertNotIn("disturbed", compare.summary(["off", "on"], runs))
        self.assertIn("before the runs: off 5 (5 to 5).", compare.summary(["off", "on"], runs))

    def test_variants_need_settings_like_key_value(self):
        self.assertEqual(compare.variant(["on", "A=1", "B=x=y"]), ("on", {"A": "1", "B": "x=y"}))
        with self.assertRaises(ValueError):
            compare.variant(["on", "A"])

    def test_every_profile_exists(self):
        self.assertLessEqual({*compare.PROFILES, *(name for name, _ in compare.WARMUP)}, set(run.PROFILES))


class PoolTest(unittest.TestCase):

    def test_the_wait_for_a_connection_is_a_mean_of_this_run_only(self):
        before, after = {"ledger": [100, 50.0]}, {"ledger": [300, 51.0]}
        self.assertEqual(run.mean_waits(before, after), {"ledger": 5.0})
        self.assertEqual(run.mean_waits(after, after), {"ledger": 0.0})


class BooksTest(unittest.TestCase):

    def test_the_fee_is_what_payment_service_takes(self):
        self.assertEqual(run.FEE, run.AMOUNT * 200 // 10_000)

    def test_only_payments_and_the_fee_profile_have_fees(self):
        self.assertEqual(run.expected_postings("hot-account", 10, 0),
                         {"transactions": 10, "minor_units": 25_000, "fees": 500})
        self.assertEqual(run.expected_postings("ledger-fees", 10, 3),
                         {"transactions": 13, "minor_units": 32_500, "fees": 500})
        self.assertEqual(run.expected_postings("ledger-hot", 10, 3)["fees"], 0)


if __name__ == "__main__":
    unittest.main()
