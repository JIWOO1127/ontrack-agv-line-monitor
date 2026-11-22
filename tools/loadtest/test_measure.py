"""측정 도구(기록용 구독자, DB 샘플 분석) 단위 테스트. 실행: python -m unittest discover -s tools/loadtest -v"""

from __future__ import annotations

import json
import unittest

from analyze import (
    commit_rate,
    latency_stats,
    load_active_ids,
    max_gap,
    parse_samples,
    percentile,
    reconcile,
    trend,
)
from recorder import EVENT_TOPICS, event_record
from sampler import STATS_MARK, sample_sql, split_block

T = 1_795_000_000.0   # 아무 기준 epoch


def sample_line(kind, device_id, ts_epoch, recv_epoch):
    return f"{kind},{device_id},{ts_epoch:.3f},{recv_epoch:.3f}"


class RecorderTest(unittest.TestCase):

    def test_event_topics_are_the_four_backend_event_topics(self):
        self.assertEqual({"ontrack/v1/vehicle/event", "ontrack/v1/equip/+/event",
                          "ontrack/v1/fms/task", "ontrack/v1/fms/assignment"}, set(EVENT_TOPICS))

    def test_event_record_keeps_msg_id_ts_and_source(self):
        p = json.dumps({"msg_id": "m1", "ts": "2026-11-22T13:00:00.000+09:00", "equip_id": "S2-EQ1",
                        "event_type": "JUDGMENT"}).encode()
        r = event_record("ontrack/v1/equip/S2-EQ1/event", p, T)
        self.assertEqual({"recv": T, "topic": "ontrack/v1/equip/S2-EQ1/event", "msg_id": "m1",
                          "ts": "2026-11-22T13:00:00.000+09:00", "replica": False}, r)

    def test_replica_event_is_marked(self):
        p = json.dumps({"msg_id": "m2", "ts": "x", "equip_id": "LT002-S2-EQ1"}).encode()
        self.assertTrue(event_record("ontrack/v1/equip/LT002-S2-EQ1/event", p, T)["replica"])

    def test_broken_payload_is_kept_as_error(self):
        r = event_record("ontrack/v1/fms/task", b"{not json", T)
        self.assertIsNone(r["msg_id"])
        self.assertIn("error", r)


class SamplesTest(unittest.TestCase):

    def test_parse_dedupes_overlapping_samples(self):
        lines = [
            sample_line("e", "S2-EQ1", T, T + 0.1),
            sample_line("e", "S2-EQ1", T, T + 0.1),          # 다음 샘플에서 또 보임
            sample_line("e", "S2-EQ1", T + 1, T + 1.2),
            "garbage line",
            "",
        ]
        s = parse_samples(lines)
        self.assertEqual([(T, T + 0.1), (T + 1, T + 1.2)], s["S2-EQ1"].updates)
        self.assertEqual("e", s["S2-EQ1"].kind)

    def test_latency_stats_split_real_and_replica_and_window(self):
        lines = [sample_line("e", "S2-EQ1", T + i, T + i + 0.010 * (i + 1)) for i in range(100)]
        lines += [sample_line("a", "LT002-AGV-B01", T + i, T + i + 2.0) for i in range(100)]
        s = parse_samples(lines)
        # 구간은 [from, to). 마지막 갱신은 T+100.0에 받았으므로 끝을 T+101로 둔다
        real = latency_stats(s, T, T + 101, replica=False)
        self.assertEqual(100, real["n"])
        self.assertAlmostEqual(0.50, real["p50"], places=3)
        self.assertAlmostEqual(0.99, real["p99"], places=3)
        self.assertAlmostEqual(1.00, real["max"], places=3)
        self.assertAlmostEqual(2.0, latency_stats(s, T, T + 102, replica=True)["p50"])
        both = latency_stats(s, T, T + 102)
        self.assertEqual(200, both["n"])
        self.assertEqual(99, latency_stats(s, T, T + 100, replica=False)["n"])  # 끝 시각은 안 넣는다
        self.assertEqual(10, latency_stats(s, T, T + 10, replica=False)["n"])

    def test_stopped_replica_is_left_out_of_latency(self):
        # 앞 단계에서 멈춘 복제 장비: last_ts가 오래됐다. 어떤 이유로 구간 안에 행이 보여도 지연에 넣지 않는다
        lines = [sample_line("e", "S2-EQ1", T + i, T + i + 0.1) for i in range(10)]
        lines += [sample_line("e", "LT002-S2-EQ1", T + i, T + i + 0.2) for i in range(10)]   # 이번 단계에서 보냄
        lines += [sample_line("e", "LT050-S2-EQ1", T - 600, T + 5)]                          # 멈춘 장비
        s = parse_samples(lines)
        active = {"LT002-S2-EQ1"}
        st = latency_stats(s, T, T + 20, active=active)
        self.assertEqual(20, st["n"])
        self.assertAlmostEqual(0.2, st["max"], places=3)
        self.assertEqual(0, latency_stats(s, T, T + 20, replica=True, active=set())["n"])
        self.assertEqual(10, latency_stats(s, T, T + 20, replica=False, active=set())["n"])  # 진짜 장비는 늘 넣는다
        # 마지막 칸 [T+5, T+10)에 멈춘 장비(지연 605초)가 들어 있다. 거르지 않으면 p99가 605초가 된다
        self.assertGreater(trend(s, T, T + 10, window=5)["last_p99"], 600)
        self.assertLess(trend(s, T, T + 10, window=5, active=active)["last_p99"], 1)

    def test_active_ids_come_from_generator_devices_csv(self):
        import tempfile
        from pathlib import Path
        with tempfile.TemporaryDirectory() as d:
            f = Path(d) / "devices.csv"
            f.write_text("device_id,kind,source_id,unit,period_s,phase_s\n"
                         "LT002-S2-EQ1,equip,S2-EQ1,2,1.0309,0.1\n"
                         "LT002-AGV-B01,agv,AGV-B01,2,0.9524,0.5\n", encoding="utf-8")
            self.assertEqual({"LT002-S2-EQ1", "LT002-AGV-B01"}, load_active_ids(f))

    def test_empty_window(self):
        self.assertEqual({"n": 0, "p50": None, "p95": None, "p99": None, "max": None},
                         latency_stats(parse_samples([]), T, T + 1))

    def test_percentile_nearest_rank(self):
        self.assertEqual(1, percentile([1], 99))
        self.assertEqual(99, percentile(list(range(1, 101)), 99))
        self.assertEqual(50, percentile(list(range(1, 101)), 50))
        self.assertIsNone(percentile([], 50))

    def test_trend_compares_first_and_last_minute(self):
        # 지연이 0.1초에서 1.0초로 자란다
        lines = [sample_line("e", "S2-EQ1", T + i, T + i + 0.1 + 0.9 * i / 599) for i in range(600)]
        t = trend(parse_samples(lines), T, T + 600)
        self.assertLess(t["first_p50"], 0.2)
        self.assertGreater(t["last_p50"], 0.9)
        self.assertGreater(t["growth_p50"], 0.7)

    def test_max_gap_of_real_devices_only(self):
        lines = [sample_line("e", "S2-EQ1", T + t, T + t) for t in (0, 1, 2, 6.5, 7.5)]
        lines += [sample_line("e", "LT002-S2-EQ1", T + t, T + t) for t in (0, 30)]
        g = max_gap(parse_samples(lines), T, T + 10)
        self.assertEqual(("S2-EQ1", 4.5), g)

    def test_commit_rate_subtracts_sampler_queries(self):
        stats = [(T + i, 1000 + 52 * i) for i in range(11)]   # 10초 동안 520 커밋
        self.assertAlmostEqual(50.0, commit_rate(stats, sampler_commits_per_sample=2))

    def test_commit_rate_needs_two_samples(self):
        self.assertIsNone(commit_rate([(T, 5)], 1))


class SamplerParseTest(unittest.TestCase):

    def test_split_block_into_samples_and_stats(self):
        block = ["e,S2-EQ1,1795000000.120000,1795000000.130000",
                 "a,LT002-AGV-B01,1795000000.200000,1795000000.900000",
                 STATS_MARK,
                 "1795000001.000100,12345"]
        samples, stats = split_block(block)
        self.assertEqual(block[:2], samples)
        self.assertEqual((1795000001.0001, 12345), stats)

    def test_block_without_stats(self):
        self.assertEqual((["e,X,1,2"], None), split_block(["e,X,1,2", STATS_MARK]))

    def test_sample_query_covers_three_status_tables_and_rejects_bad_window(self):
        q = sample_sql(2.0)
        for table in ("equipment_state", "line_state", "agv_state"):
            self.assertIn(table, q)
        self.assertIn("interval '2.0 seconds'", q)
        with self.assertRaises(ValueError):
            sample_sql(-1)


class ReconcileTest(unittest.TestCase):

    def test_missing_and_unexpected(self):
        r = reconcile(sent=["a", "b", "c"], stored=["a", "c", "z"])
        self.assertEqual({"sent": 3, "stored_of_sent": 2, "missing": ["b"], "stored_not_sent": 1,
                          "duplicate_sent": 0}, r)

    def test_duplicate_sent_ids_are_counted(self):
        r = reconcile(sent=["a", "a", "b"], stored=["a", "b"])
        self.assertEqual(1, r["duplicate_sent"])
        self.assertEqual([], r["missing"])


if __name__ == "__main__":
    unittest.main()
