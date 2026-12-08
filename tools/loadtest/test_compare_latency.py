"""compare_latency.py 테스트 (#13). 입력은 ingest_log.py·analyze.py --ingest가 내는 JSON 모양을 손으로 만든다."""

import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path

from compare_latency import CompareError, compare_stage, main

LE = [0.01, 0.015, 0.02, 0.03, 0.05, 0.07, 0.1, 0.15, 0.2, 0.3, 0.5, 0.7, 1.0, 1.5, 2.0, 3.0, 5.0, 7.0, 10.0,
      15.0, 20.0, 30.0, 50.0, 70.0, 100.0, 150.0, 200.0, 300.0, 500.0, 700.0]
N = 31
W = [1796313901.728, 1796314201.73]
I_1S = LE.index(1.0)   # 12
I_5S = LE.index(5.0)   # 16


def bins(**at):
    b = [0] * N
    for k, v in at.items():
        b[int(k[1:])] = v
    return b


def pct(b, p):
    from ingest_log import bin_percentile
    return bin_percentile(b, tuple(LE), p)


def ingest_doc(b, neg=0, window=W, le=LE):
    return {"window": list(window), "window_local": ["a", "b"], "seconds": window[1] - window[0],
            "latency": {"n": sum(b), "neg": neg, "le_s": list(le), "bins": b,
                        "p50": pct(b, 50), "p95": pct(b, 95), "p99": pct(b, 99),
                        "max": {"value": 0.048, "exact": True}}}


def binned(b, neg=0):
    top = max((i for i, c in enumerate(b) if c), default=None)
    return {"n": sum(b), "neg": neg, "bins": b, "p50": pct(b, 50), "p95": pct(b, 95), "p99": pct(b, 99),
            "max_bin": None if top is None else (LE[top] if top < len(LE) else "inf")}


def analyze_doc(b, neg=0, filtered=None, exact=(0.031, 0.045, 0.049, 0.05), window=W, le=LE):
    p50, p95, p99, mx = exact
    return {"window": list(window), "window_rule": "(from, to]",
            "latency_unfiltered": {"n": sum(b), "p50": p50, "p95": p95, "p99": p99, "max": mx},
            "latency_all": {"n": sum(filtered or b), "p50": p50, "p95": p95, "p99": p99, "max": mx},
            "latency_bins": {"le_s": list(le), "unfiltered": binned(b, neg),
                             "filtered": None if filtered is None else binned(filtered)}}


class CompareStageTest(unittest.TestCase):

    def test_normal_stage(self):
        app = bins(b3=100, b4=100)
        db = bins(b3=10, b4=30)
        r = compare_stage("x1", ingest_doc(app, neg=2), analyze_doc(db, neg=1, filtered=bins(b3=9, b4=30)))
        self.assertEqual(r["stage"], "x1")
        self.assertEqual((r["app"]["n"], r["db"]["n"], r["db_ref"]["n"]), (200, 40, 39))
        self.assertEqual((r["app"]["neg"], r["db"]["neg"]), (2, 1))
        c = r["criteria"]
        self.assertEqual(c["1"]["result"], "통과")
        self.assertEqual(c["2"]["result"], "통과")
        self.assertEqual(c["2"]["p99_le_1s"], {"app": True, "db": True})
        self.assertEqual(c["2"]["max_lt_5s"], {"app": True, "db": True})
        self.assertEqual(c["3"]["p50"]["result"], "한 칸 차이")      # 앱 0.03, DB 0.05
        self.assertEqual(c["3"]["p99"]["result"], "같음")
        self.assertAlmostEqual(c["4"]["n_ratio"], 0.2)
        self.assertAlmostEqual(c["4"]["max_cum_diff"]["value"], -0.25)
        self.assertEqual(c["4"]["max_cum_diff"]["at_le"], 0.03)
        self.assertAlmostEqual(c["4"]["exact_minus_app"]["p99"], 0.049 - 0.05)

    def test_same_input_twice_gives_same_result(self):
        i, a = ingest_doc(bins(b3=5)), analyze_doc(bins(b3=2))
        self.assertEqual(compare_stage("x1", i, a), compare_stage("x1", i, a))

    def test_criterion1_allows_one_over_and_fails_on_two(self):
        app = bins(b3=10, b4=10)
        ok = compare_stage("x1", ingest_doc(app), analyze_doc(bins(b3=11, b4=10)))
        self.assertEqual(ok["criteria"]["1"]["result"], "통과")
        bad = compare_stage("x1", ingest_doc(app), analyze_doc(bins(b3=12, b4=10)))
        self.assertEqual(bad["criteria"]["1"]["result"], "실패")
        self.assertEqual(bad["criteria"]["1"]["over"], [{"bin": 3, "le": 0.03, "app": 10, "db": 12}])

    def test_criterion2_fails_when_p99_judgment_differs(self):
        app = bins(b12=100)                                    # 앱 p99 = 1초 칸(1초 이하, 통과)
        db = bins(b12=50, b13=50)                              # DB p99 = 1.5초 칸
        r = compare_stage("x10", ingest_doc(app), analyze_doc(db))
        self.assertEqual(r["criteria"]["2"]["result"], "실패")
        self.assertEqual(r["criteria"]["2"]["p99_le_1s"], {"app": True, "db": False})

    def test_criterion2_fails_when_max_judgment_differs(self):
        app = bins(b3=100, b17=1)                              # 5초 위 칸에 1건
        db = bins(b3=10)
        r = compare_stage("x10", ingest_doc(app), analyze_doc(db))
        self.assertEqual(r["criteria"]["2"]["max_lt_5s"], {"app": False, "db": True})
        self.assertEqual(r["criteria"]["2"]["result"], "실패")

    def test_value_on_5s_bound_counts_as_below(self):
        r = compare_stage("x10", ingest_doc(bins(b16=3)), analyze_doc(bins(b16=1)))
        self.assertEqual(r["criteria"]["2"]["max_lt_5s"], {"app": True, "db": True})

    def test_criterion3_two_bins_apart_is_different_and_inf_is_a_bin(self):
        r = compare_stage("x20", ingest_doc(bins(b30=10)), analyze_doc(bins(b28=10)))
        self.assertEqual(r["criteria"]["3"]["p99"], {"app": "inf", "db": 500.0, "diff_bins": 2, "result": "다름"})
        self.assertIsNone(r["criteria"]["4"]["exact_minus_app"]["p99"])   # 앱이 넘침 칸이면 차이를 못 잰다

    def test_zero_samples_is_undecidable(self):
        for app, db in ((bins(), bins(b3=1)), (bins(b3=1), bins())):
            r = compare_stage("x1", ingest_doc(app), analyze_doc(db))
            for k in ("1", "2", "3", "4"):
                self.assertEqual(r["criteria"][k]["result"], "판정 불가", (k, app, db))

    def test_missing_reference_population_is_none(self):
        r = compare_stage("x1", ingest_doc(bins(b3=1)), analyze_doc(bins(b3=1)))
        self.assertIsNone(r["db_ref"])

    def test_mismatched_bounds_or_window_is_an_error(self):
        other = LE[:-1] + [800.0]
        with self.assertRaisesRegex(CompareError, "경계"):
            compare_stage("x1", ingest_doc(bins(b3=1)), analyze_doc(bins(b3=1), le=other))
        with self.assertRaisesRegex(CompareError, "구간"):
            compare_stage("x1", ingest_doc(bins(b3=1)), analyze_doc(bins(b3=1), window=[W[0], W[1] + 1]))

    def test_analyze_without_bins_is_an_error(self):
        a = analyze_doc(bins(b3=1))
        del a["latency_bins"]
        with self.assertRaisesRegex(CompareError, "--ingest"):
            compare_stage("x1", ingest_doc(bins(b3=1)), a)


class CliTest(unittest.TestCase):

    def run_main(self, pairs, *extra):
        with tempfile.TemporaryDirectory() as d:
            argv = []
            for name, i, a in pairs:
                ip, ap = Path(d) / f"{name}-ingest.json", Path(d) / f"{name}-analyze.json"
                ip.write_text(json.dumps(i), encoding="utf-8")
                ap.write_text(json.dumps(a), encoding="utf-8")
                argv += ["--stage", name, str(ip), str(ap)]
            out, err = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                rc = main(argv + list(extra))
            return rc, out.getvalue(), err.getvalue()

    def test_markdown_has_each_stage_and_criteria(self):
        pairs = [("x1", ingest_doc(bins(b3=10)), analyze_doc(bins(b3=3))),
                 ("x10", ingest_doc(bins(b12=10)), analyze_doc(bins(b12=4)))]
        rc, out, _ = self.run_main(pairs)
        self.assertEqual(rc, 0)
        for text in ("## x1", "## x10", "기준 1", "기준 2", "기준 3", "기준 4", "통과"):
            self.assertIn(text, out)

    def test_json_output_and_same_input_twice(self):
        pairs = [("x1", ingest_doc(bins(b3=10)), analyze_doc(bins(b3=3)))]
        rc, out1, _ = self.run_main(pairs, "--json")
        rc, out2, _ = self.run_main(pairs, "--json")
        self.assertEqual(out1, out2)
        self.assertEqual(json.loads(out1)[0]["criteria"]["1"]["result"], "통과")

    def test_error_exits_with_message(self):
        a = analyze_doc(bins(b3=1))
        del a["latency_bins"]
        rc, _, err = self.run_main([("x1", ingest_doc(bins(b3=1)), a)])
        self.assertEqual(rc, 1)
        self.assertIn("--ingest", err)

    def test_no_stage_is_an_error(self):
        with self.assertRaises(SystemExit):
            self.run_main([])


if __name__ == "__main__":
    unittest.main()
