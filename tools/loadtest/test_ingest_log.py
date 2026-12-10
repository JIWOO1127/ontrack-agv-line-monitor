"""ingest_log.py 테스트 (#11). 입력 줄은 backend/build/pr4b-run.log, pr4c-run.log의 실제 요약 줄을 본떴다."""

import contextlib
import io
import json
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path

from decimal import Decimal

from ingest_log import IngestLogError, bin_index, bin_percentile, bounds_ns, count_bins, main, parse_log, stage, to_ns

# 실제 줄 그대로 (pr4b-run.log 마지막 줄: #7 전 형식이라 broker_* 키가 없다)
REAL_PR4B = (
    "2026-12-07T21:34:03.441+09:00  INFO 11272 --- [backend] [ng-ingest-stats] c.s.t.tracking.config.TrackingRunner"
    "     : ingest_stats period_s=10 recv_state=2686 ok_state=2685 dup_state=0 stale_state=0 rej_state=1 fail_state=0"
    " recv_event=96 ok_event=95 dup_event=1 stale_event=0 rej_event=0 fail_event=0 fail_transient=0"
    " fail_nontransient=0 fail_other=0 rej_MALFORMED=0 rej_UNKNOWN_TOPIC=0 rej_MISSING_FIELD=0 rej_UNKNOWN_ID=0"
    " rej_INVALID_VALUE=0 rej_FUTURE_TS=1 lat_n=2685 lat_neg=1 lat_max_s=0.116 lat_p50_s=- lat_p95_s=- lat_p99_s=-"
    " lat_pmax_s=- lat_le_s=0.01,0.015,0.02,0.03,0.05,0.07,0.1,0.15,0.2,0.3,0.5,0.7,1,1.5,2,3,5,7,10,15,20,30,50,70,"
    "100,150,200,300,500,700 lat_b=188,341,418,763,881,84,5,5,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0"
)
# 실제 줄 그대로 (pr4c-run.log 첫 줄)
REAL_PR4C = (
    "2026-12-08T11:01:59.396+09:00  INFO 32216 --- [backend] [ng-ingest-stats] c.s.t.tracking.config.TrackingRunner"
    "     : ingest_stats period_s=10 recv_state=0 ok_state=0 dup_state=0 stale_state=0 rej_state=0 fail_state=0"
    " recv_event=0 ok_event=0 dup_event=0 stale_event=0 rej_event=0 fail_event=0 fail_transient=0"
    " fail_nontransient=0 fail_other=0 rej_MALFORMED=0 rej_UNKNOWN_TOPIC=0 rej_MISSING_FIELD=0 rej_UNKNOWN_ID=0"
    " rej_INVALID_VALUE=0 rej_FUTURE_TS=0 lat_n=0 lat_neg=0 lat_max_s=- lat_p50_s=- lat_p95_s=- lat_p99_s=-"
    " lat_pmax_s=- lat_le_s=0.01,0.015,0.02,0.03,0.05,0.07,0.1,0.15,0.2,0.3,0.5,0.7,1,1.5,2,3,5,7,10,15,20,30,50,70,"
    "100,150,200,300,500,700 lat_b=0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0"
    " broker_dropped=0 broker_dropped_inc=0"
)

LE = "0.01,0.015,0.02,0.03,0.05,0.07,0.1,0.15,0.2,0.3,0.5,0.7,1,1.5,2,3,5,7,10,15,20,30,50,70,100,150,200,300,500,700"
N_BINS = 31
KST = timezone(timedelta(hours=9))
T0 = datetime(2026, 12, 8, 11, 0, 0, tzinfo=KST)
E0 = T0.timestamp()
COUNT_KEYS = ("recv_state", "ok_state", "dup_state", "stale_state", "rej_state", "fail_state",
              "recv_event", "ok_event", "dup_event", "stale_event", "rej_event", "fail_event",
              "fail_transient", "fail_nontransient", "fail_other",
              "rej_MALFORMED", "rej_UNKNOWN_TOPIC", "rej_MISSING_FIELD", "rej_UNKNOWN_ID", "rej_INVALID_VALUE",
              "rej_FUTURE_TS")


def make_line(sec: float, bins: dict[int, int] | None = None, lat_max="-", le=LE,
              broker: tuple | None = (0, 0), lat_n=None, lat_neg=0, **counts) -> str:
    """실제 줄 모양의 요약 줄. sec = T0부터 초. bins = {칸 번호: 누적 수}."""
    ts = (T0 + timedelta(seconds=sec)).isoformat(timespec="milliseconds")
    b = [0] * N_BINS
    for i, c in (bins or {}).items():
        b[i] = c
    vals = {k: counts.get(k, 0) for k in COUNT_KEYS}
    parts = ["period_s=10"] + [f"{k}={v}" for k, v in vals.items()]
    parts += [f"lat_n={sum(b) if lat_n is None else lat_n}", f"lat_neg={lat_neg}", f"lat_max_s={lat_max}",
              "lat_p50_s=-", "lat_p95_s=-", "lat_p99_s=-", "lat_pmax_s=-", f"lat_le_s={le}",
              "lat_b=" + ",".join(map(str, b))]
    if broker is not None:
        parts += [f"broker_dropped={broker[0]}", f"broker_dropped_inc={broker[1]}"]
    return (f"{ts}  INFO 32216 --- [backend] [ng-ingest-stats] c.s.t.tracking.config.TrackingRunner     : "
            "ingest_stats " + " ".join(parts))


def three_lines() -> list[str]:
    """0초·10초·20초. 10→20초에 상태 300(반영 290, 데이터 10은 지연 없음), 사건 20."""
    return [
        make_line(0, bins={0: 5}, lat_max="0.009", recv_state=5, ok_state=5),
        make_line(10, bins={0: 105, 4: 0}, lat_max="0.009", recv_state=105, ok_state=105, recv_event=2, ok_event=2),
        make_line(20, bins={0: 105, 3: 200, 4: 90}, lat_max="0.048", recv_state=405, ok_state=395, rej_state=10,
                  rej_UNKNOWN_ID=10, recv_event=22, ok_event=21, dup_event=1, lat_neg=3),
    ]


class RealLineTest(unittest.TestCase):

    def test_reads_real_pr4b_line_without_broker_keys(self):
        p = parse_log([REAL_PR4B])
        self.assertEqual(len(p.lines), 1)
        s = p.lines[0]
        self.assertAlmostEqual(s.epoch, datetime(2026, 12, 7, 12, 34, 3, 441000, tzinfo=timezone.utc).timestamp())
        self.assertEqual(s.counts["recv_state"], 2686)
        self.assertEqual(s.counts["rej_FUTURE_TS"], 1)
        self.assertEqual(len(s.le_s), 30)
        self.assertEqual(s.le_s[-1], 700.0)
        self.assertEqual(sum(s.bins), 2685)
        self.assertEqual(s.lat_max_s, 0.116)
        self.assertIsNone(s.broker_dropped)
        self.assertIsNone(s.broker_dropped_inc)

    def test_reads_real_pr4c_line_with_broker_keys(self):
        s = parse_log([REAL_PR4C]).lines[0]
        self.assertEqual(s.broker_dropped, 0)
        self.assertEqual(s.broker_dropped_inc, 0)
        self.assertIsNone(s.lat_max_s)

    def test_reads_line_with_state_flush_keys_and_ignores_them(self):
        # #29: 줄 끝에 state_write_mode, flush_*, save_lat_* 가 붙어도 기존 값은 그대로 읽는다.
        # 새 키 이름은 TrackingRunnerStateFlushTest.NEW_KEYS 와 같다. 숫자가 아닌 값(batch, -)이 있어도 깨지지 않는다
        flush = (" state_write_mode=batch flush_n=12 flush_ok=11 flush_fail=1 flush_fail_transient=0"
                 " flush_fail_nontransient=1 flush_fail_other=0 flush_fail_streak=0 flush_rows_equip=240"
                 " flush_rows_line=84 flush_rows_agv=60 flush_rows_event=3 flush_rows_dropped=0"
                 " flush_events_dropped=0 flush_keys_separate=0 flush_pending=2 flush_pending_events=0"
                 " flush_ms_sum=96 flush_ms_max=21 save_lat_n=384 save_lat_max_s=- save_lat_b="
                 + ",".join(["0"] * N_BINS))
        plain = parse_log([REAL_PR4C]).lines[0]
        s = parse_log([REAL_PR4C + flush]).lines[0]
        self.assertEqual(s.counts, plain.counts)          # flush_fail_* 를 fail_*, rej_* 로 세지 않는다
        self.assertEqual(s.bins, plain.bins)              # save_lat_b 를 lat_b 로 읽지 않는다
        self.assertIsNone(s.lat_max_s)
        self.assertEqual((s.broker_dropped, s.broker_dropped_inc), (0, 0))
        self.assertTrue(s.body.endswith(flush.strip().split(" ")[-1]))


class StageTest(unittest.TestCase):

    def test_normal_stage_is_end_minus_start(self):
        r = stage(parse_log(three_lines()), E0 - 1, E0 + 21)
        self.assertEqual(r["window"], [E0, E0 + 20])
        self.assertEqual(r["seconds"], 20)
        self.assertEqual(r["lines_in_window"], 3)
        self.assertEqual(r["counts"]["state"], {"recv": 400, "ok": 390, "dup": 0, "stale": 0, "rej": 10, "fail": 0})
        self.assertEqual(r["counts"]["event"], {"recv": 22, "ok": 21, "dup": 1, "stale": 0, "rej": 0, "fail": 0})
        self.assertEqual(r["rej_reasons"]["UNKNOWN_ID"], 10)
        self.assertEqual(r["fail_kinds"], {"transient": 0, "nontransient": 0, "other": 0})
        self.assertAlmostEqual(r["per_s"]["ok_state"], 19.5)
        self.assertAlmostEqual(r["per_s"]["recv_event"], 1.1)
        lat = r["latency"]
        self.assertEqual(lat["n"], 390)
        self.assertEqual(lat["neg"], 3)
        self.assertEqual(lat["bins"][:5], [100, 0, 0, 200, 90])
        self.assertEqual(len(lat["le_s"]), 30)
        self.assertEqual((lat["p50"], lat["p95"], lat["p99"]), (0.03, 0.05, 0.05))
        self.assertEqual(lat["max"], {"value": 0.048, "exact": True})
        for where in ("start", "end", "diff"):
            for eq in ("state", "event", "rej", "fail", "lat_n"):
                self.assertEqual(r["checks"][where][eq]["status"], "일치", (where, eq))

    def test_window_picks_first_and_last_line_inside(self):
        lines = three_lines() + [make_line(30, bins={0: 105, 3: 200, 4: 90}, lat_max="0.048", lat_neg=3,
                                           recv_state=405, ok_state=395,
                                           rej_state=10, rej_UNKNOWN_ID=10, recv_event=22, ok_event=21, dup_event=1)]
        r = stage(parse_log(lines), E0 + 5, E0 + 25)
        self.assertEqual(r["window"], [E0 + 10, E0 + 20])
        self.assertEqual(r["counts"]["state"]["recv"], 300)

    def test_fewer_than_two_lines_in_window_is_an_error(self):
        with self.assertRaisesRegex(IngestLogError, "2줄"):
            stage(parse_log(three_lines()), E0 + 5, E0 + 15)

    def test_unchanged_max_falls_back_to_highest_bin_upper_bound(self):
        lines = [make_line(0, bins={4: 5}, lat_max="0.048"), make_line(10, bins={1: 3, 4: 5}, lat_max="0.048")]
        r = stage(parse_log(lines), E0, E0 + 10)
        self.assertEqual(r["latency"]["max"], {"value": 0.015, "exact": False})

    def test_max_from_dash_to_value_is_exact(self):
        lines = [make_line(0), make_line(10, bins={2: 1}, lat_max="0.017")]
        r = stage(parse_log(lines), E0, E0 + 10)
        self.assertEqual(r["latency"]["max"], {"value": 0.017, "exact": True})

    def test_no_samples_gives_null_percentiles_and_max(self):
        r = stage(parse_log([make_line(0), make_line(10)]), E0, E0 + 10)
        self.assertEqual(r["latency"]["n"], 0)
        self.assertIsNone(r["latency"]["p50"])
        self.assertIsNone(r["latency"]["p99"])
        self.assertIsNone(r["latency"]["max"])

    def test_broker_values(self):
        lines = [make_line(0, broker=(7, 0)), make_line(10, broker=(12, 5))]
        r = stage(parse_log(lines), E0, E0 + 10)
        self.assertEqual(r["broker"], {"dropped_start": 7, "dropped_end": 12, "dropped_inc": 5})

    def test_broker_values_are_null_for_old_format_lines(self):
        lines = [make_line(0, broker=None), make_line(10, broker=None)]
        r = stage(parse_log(lines), E0, E0 + 10)
        self.assertEqual(r["broker"], {"dropped_start": None, "dropped_end": None, "dropped_inc": None})

    def test_gap_longer_than_period_times_factor_is_marked(self):
        lines = [make_line(0), make_line(10), make_line(26)]
        r = stage(parse_log(lines), E0, E0 + 26)
        self.assertEqual(r["gaps"], [{"from": E0 + 10, "to": E0 + 26, "gap_s": 16.0}])
        self.assertEqual(stage(parse_log(lines), E0, E0 + 26, gap_factor=2.0)["gaps"], [])


class ChecksTest(unittest.TestCase):

    def test_in_flight_one_is_allowed_and_two_is_mismatch(self):
        lines = [make_line(0, recv_state=1),                       # 처리 중 1건
                 make_line(10, recv_state=12, ok_state=10)]        # 2건 차이
        r = stage(parse_log(lines), E0, E0 + 10)
        self.assertEqual(r["checks"]["start"]["state"], {"residual": 1, "status": "허용"})
        self.assertEqual(r["checks"]["end"]["state"], {"residual": 2, "status": "불일치"})
        self.assertEqual(r["checks"]["diff"]["state"], {"residual": 1, "status": "허용"})

    def test_rejection_and_failure_kind_sums(self):
        lines = [make_line(0),
                 make_line(10, recv_state=3, rej_state=3, rej_MALFORMED=1,
                           recv_event=2, fail_event=2, fail_transient=1, fail_other=1)]
        r = stage(parse_log(lines), E0, E0 + 10)
        self.assertEqual(r["checks"]["end"]["rej"], {"residual": 2, "status": "불일치"})
        self.assertEqual(r["checks"]["end"]["fail"], {"residual": 0, "status": "일치"})

    def test_lat_n_must_equal_bin_sum_exactly(self):
        lines = [make_line(0), make_line(10, bins={0: 4}, lat_n=5)]
        r = stage(parse_log(lines), E0, E0 + 10)
        self.assertEqual(r["checks"]["end"]["lat_n"], {"residual": 1, "status": "불일치"})


class ParseTest(unittest.TestCase):

    def test_same_line_twice_counts_once(self):
        once = stage(parse_log(three_lines()), E0, E0 + 20)
        lines = three_lines()
        p = parse_log(lines[:2] + [lines[1]] + lines[2:])
        self.assertEqual(p.duplicates, 1)
        twice = stage(p, E0, E0 + 20)
        self.assertEqual(twice["counts"], once["counts"])
        self.assertEqual(twice["latency"], once["latency"])
        self.assertEqual(twice["lines_in_window"], 3)

    def test_same_time_different_content_is_an_error(self):
        lines = three_lines()
        other = make_line(10, recv_state=106, ok_state=106)
        with self.assertRaisesRegex(IngestLogError, "같은 시각"):
            parse_log(lines + [other])

    def test_empty_log_is_an_error(self):
        with self.assertRaisesRegex(IngestLogError, "요약 줄 없음"):
            parse_log([])

    def test_log_without_summary_lines_is_an_error(self):
        lines = ["2026-12-08T11:01:49.000+09:00  INFO 1 --- [backend] [main] c.s.t.Team3Application : 시작",
                 "Started Team3Application in 2.515 seconds"]
        with self.assertRaisesRegex(IngestLogError, "요약 줄 없음"):
            parse_log(lines)

    def test_broken_lines_are_skipped_with_line_numbers(self):
        good = three_lines()
        no_time = "ingest_stats " + good[0].split("ingest_stats ", 1)[1]
        not_number = make_line(5).replace("recv_state=0", "recv_state=x")
        short_bins = make_line(6).replace("lat_b=0,", "lat_b=", 1)
        cut = make_line(7)[:200]                                  # 줄이 중간에서 잘림
        p = parse_log([good[0], no_time, not_number, "한글 로그 줄", short_bins, cut, good[1], good[2]])
        self.assertEqual([b["line"] for b in p.broken], [2, 3, 5, 6])
        self.assertEqual(len(p.lines), 3)
        r = stage(p, E0, E0 + 20)
        self.assertEqual(r["counts"]["state"]["recv"], 400)

    def test_decreasing_cumulative_value_is_an_error(self):
        lines = [make_line(0, recv_state=10, ok_state=10), make_line(10, recv_state=3, ok_state=3)]
        with self.assertRaisesRegex(IngestLogError, "recv_state"):
            stage(parse_log(lines), E0, E0 + 10)   # #13: 검사는 고른 구간 안에서 한다

    def test_decreasing_bin_is_an_error(self):
        lines = [make_line(0, bins={2: 4}), make_line(10, bins={2: 3, 5: 1})]   # lat_n은 4 그대로, 칸만 줆
        with self.assertRaisesRegex(IngestLogError, "lat_b"):
            stage(parse_log(lines), E0, E0 + 10)

    def test_decreasing_broker_dropped_is_not_an_error(self):
        lines = [make_line(0, broker=(9, 0)), make_line(10, broker=(2, 0))]
        self.assertEqual(len(parse_log(lines).lines), 2)

    def test_different_bounds_between_lines_is_an_error(self):
        other = LE.replace(",700", ",800")
        with self.assertRaisesRegex(IngestLogError, "lat_le_s"):
            stage(parse_log([make_line(0), make_line(10, le=other)]), E0, E0 + 10)

    def test_lines_are_sorted_by_time(self):
        lines = three_lines()
        p = parse_log([lines[2], lines[0], lines[1]])
        self.assertEqual([s.epoch for s in p.lines], [E0, E0 + 10, E0 + 20])


class RestartTest(unittest.TestCase):
    """#13: 한 로그 파일에 실행이 두 번 들어 있어도 고른 구간이 한 실행 안이면 계산한다."""

    def two_runs(self, le_first=LE):
        run1 = [make_line(0, le=le_first, recv_state=10, ok_state=10),
                make_line(10, le=le_first, recv_state=20, ok_state=20),
                make_line(20, le=le_first, recv_state=30, ok_state=30)]
        run2 = [make_line(40), make_line(50, recv_state=5, ok_state=5), make_line(60, recv_state=9, ok_state=9)]
        return run1 + run2

    def test_window_inside_second_run_is_computed(self):
        r = stage(parse_log(self.two_runs()), E0 + 40, E0 + 60)
        self.assertEqual(r["counts"]["state"]["recv"], 9)

    def test_window_inside_first_run_is_computed(self):
        r = stage(parse_log(self.two_runs()), E0, E0 + 20)
        self.assertEqual(r["counts"]["state"]["recv"], 20)

    def test_window_across_restart_is_an_error(self):
        with self.assertRaisesRegex(IngestLogError, "앱 재시작"):
            stage(parse_log(self.two_runs()), E0 + 10, E0 + 50)

    def test_other_bounds_outside_window_are_ignored(self):
        lines = self.two_runs(le_first=LE.replace(",700", ",800"))
        self.assertEqual(stage(parse_log(lines), E0 + 40, E0 + 60)["counts"]["state"]["recv"], 9)
        with self.assertRaisesRegex(IngestLogError, "lat_le_s"):
            stage(parse_log(lines), E0 + 20, E0 + 40)

    def test_same_two_run_log_twice_gives_same_result(self):
        lines = self.two_runs()
        once = stage(parse_log(lines), E0 + 40, E0 + 60)
        twice = stage(parse_log(lines + lines), E0 + 40, E0 + 60)
        self.assertEqual(twice["counts"], once["counts"])
        self.assertEqual(twice["latency"], once["latency"])


class BinIndexTest(unittest.TestCase):
    """#13: DB 값을 앱(LatencyHistogram.bucketOf)과 같은 칸에 넣는다. 나노초 정수로만 비교한다."""
    TEXT = LE.split(",")
    B = bounds_ns(TEXT)
    US = 1_000   # 1마이크로초 = 1000나노초

    def test_bound_text_becomes_exact_nanoseconds_without_float(self):
        self.assertEqual(to_ns("0.015"), 15_000_000)
        self.assertEqual(to_ns("0.07"), 70_000_000)
        self.assertEqual(to_ns(Decimal("0.03")), 30_000_000)
        self.assertEqual(to_ns("700"), 700_000_000_000)
        self.assertEqual(to_ns(1), 1_000_000_000)
        with self.assertRaises(TypeError):
            to_ns(0.03)                       # float는 받지 않는다
        with self.assertRaises(ValueError):
            to_ns("0.0000000001")             # 나노초로 나누어떨어지지 않음

    def test_value_equal_to_bound_goes_to_that_bound_bin(self):
        for text in ("0.01", "0.03", "0.07", "1", "5", "700"):
            i = self.TEXT.index(text)
            self.assertEqual(bin_index(to_ns(text), self.B), i, text)

    def test_one_microsecond_above_bound_goes_to_next_bin(self):
        for text in ("0.01", "0.03", "0.07", "1", "5", "700"):
            i = self.TEXT.index(text)
            self.assertEqual(bin_index(to_ns(text) + self.US, self.B), i + 1, text)
        self.assertEqual(bin_index(to_ns("700") + self.US, self.B), 30)   # 넘침 칸

    def test_zero_and_negative_go_to_first_bin(self):
        self.assertEqual(bin_index(0, self.B), 0)
        self.assertEqual(bin_index(-1, self.B), 0)
        self.assertEqual(bin_index(-5 * 10**9, self.B), 0)

    def test_float_value_and_bad_bounds_are_rejected(self):
        with self.assertRaises(TypeError):
            bin_index(0.03, self.B)
        with self.assertRaises(ValueError):
            bounds_ns([])
        with self.assertRaises(ValueError):
            bounds_ns(["0.03", "0.02"])

    def test_count_bins(self):
        values = [to_ns("0.01"), to_ns("0.01") + self.US, -self.US, to_ns("700") + self.US]
        b = count_bins(values, self.B)
        self.assertEqual(len(b), 31)
        self.assertEqual((b[0], b[1], b[30], sum(b)), (2, 1, 1, 4))
        self.assertEqual(count_bins(values, self.B), b)          # 같은 입력 두 번
        self.assertEqual(count_bins([], self.B), [0] * 31)       # 빈 입력


class BinPercentileTest(unittest.TestCase):
    LE_S = tuple(float(x) for x in LE.split(","))

    def bins(self, **at):
        b = [0] * N_BINS
        for k, v in at.items():
            b[int(k[1:])] = v
        return b

    def test_rank_on_bin_edge_stays_in_lower_bin(self):
        b = self.bins(b0=50, b1=50)                              # n=100, p50 순위 50 = 0번 칸 마지막
        self.assertEqual(bin_percentile(b, self.LE_S, 50), 0.01)
        self.assertEqual(bin_percentile(b, self.LE_S, 51), 0.015)

    def test_rank_rounds_up(self):
        b = self.bins(b0=1, b5=2)                                 # n=3, p50 순위 ceil(1.5)=2
        self.assertEqual(bin_percentile(b, self.LE_S, 50), 0.07)

    def test_overflow_bin_is_inf(self):
        self.assertEqual(bin_percentile(self.bins(b30=1), self.LE_S, 99), "inf")

    def test_no_samples_is_none(self):
        self.assertIsNone(bin_percentile(self.bins(), self.LE_S, 50))


class CliTest(unittest.TestCase):

    def test_cli_reads_file_with_korean_and_bad_bytes(self):
        with tempfile.TemporaryDirectory() as d:
            log = Path(d) / "backend.out.log"
            body = "\n".join(three_lines()).encode("utf-8")
            log.write_bytes("메시지 거부 topic=x\n".encode("cp949") + b"\xff\xfe\n" + body + b"\n")
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                rc = main([str(log), "--from", str(E0), "--to", str(E0 + 20)])
        self.assertEqual(rc, 0)
        r = json.loads(out.getvalue())
        self.assertEqual(r["counts"]["state"]["recv"], 400)

    def test_cli_error_exits_with_message(self):
        with tempfile.TemporaryDirectory() as d:
            log = Path(d) / "empty.log"
            log.write_text("", encoding="utf-8")
            err = io.StringIO()
            with contextlib.redirect_stderr(err):
                rc = main([str(log), "--from", "0", "--to", "1"])
        self.assertEqual(rc, 1)
        self.assertIn("요약 줄 없음", err.getvalue())


if __name__ == "__main__":
    unittest.main()
