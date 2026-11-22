"""부하 발생기 단위 테스트. 실행: python -m unittest discover -s tools/loadtest -v"""

from __future__ import annotations

import json
import random
import unittest
from collections import Counter
from datetime import datetime, timedelta, timezone
from pathlib import Path

from loadgen import (
    CHANGE_P,
    CHARGER_IDS,
    EVENT_RATE_PER_UNIT,
    HZ,
    LINE_ZONES,
    MAX_ID_LEN,
    REAL_EQUIP_IDS,
    AgvSim,
    EquipSim,
    SecondCounter,
    build_devices,
    event_message,
    event_times,
    is_replica,
    judge_validity,
    line_proxy_id,
    replica_id,
    schedule,
    target_rates,
    validate_against_master,
)

MASTER = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data-loop"
AGV_IDS = ("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04", "AGV-P01", "AGV-P02")
T0 = datetime(2026, 11, 22, 4, 0, 0, tzinfo=timezone.utc)


def rows(sheet: str) -> list[dict]:
    return json.loads((MASTER / f"{sheet}.json").read_text(encoding="utf-8"))["rows"]


class ReplicaIdTest(unittest.TestCase):

    def test_prefix_and_unit_number(self):
        self.assertEqual("LT002-S2-EQ1", replica_id("S2-EQ1", 2))
        self.assertEqual("LT100-AGV-B01", replica_id("AGV-B01", 100))
        self.assertEqual("LT007-LS-BF", line_proxy_id("BF", 7))

    def test_unit_1_is_the_real_factory_and_out_of_range_is_rejected(self):
        for bad in (-1, 0, 1, 1000):
            with self.assertRaises(ValueError):
                replica_id("S2-EQ1", bad)

    def test_too_long_id_is_rejected(self):
        with self.assertRaises(ValueError):
            replica_id("X" * 20, 2)

    def test_is_replica(self):
        self.assertTrue(is_replica("LT002-S2-EQ1"))
        self.assertFalse(is_replica("S2-EQ1"))
        self.assertFalse(is_replica("LT-EQ1"))  # 숫자 3자리가 아니면 복제가 아니다

    def test_all_ids_at_x999_fit_db_columns_and_are_unique(self):
        devices = build_devices(999, AGV_IDS, random.Random(1))
        ids = [d.device_id for d in devices]
        self.assertEqual(len(ids), len(set(ids)))
        self.assertLessEqual(max(map(len, ids)), MAX_ID_LEN)  # equip_id·agv_id varchar(20)

    def test_first_segment_never_matches_a_real_zone_cell_or_device_prefix(self):
        # FMS는 첫 '-' 앞을 셀로 읽는다(FmsMqttHandler.zoneOf). 복제가 진짜 셀·구역으로 읽히면 안 된다
        real = {r["zone_id"] for r in rows("zones")}
        real |= {z.split("-")[0] for z in real}
        real |= {r["equip_id"].split("-")[0] for r in rows("equipment")}
        real |= {r["agv_id"].split("-")[0] for r in rows("agvs")}
        for d in build_devices(100, AGV_IDS, random.Random(1)):
            self.assertNotIn(d.device_id.split("-")[0], real, d.device_id)


class DevicesTest(unittest.TestCase):

    def test_scale_1_has_no_replicas(self):
        self.assertEqual([], build_devices(1, AGV_IDS, random.Random(1)))

    def test_scale_below_1_is_rejected(self):
        with self.assertRaises(ValueError):
            build_devices(0, AGV_IDS, random.Random(1))

    def test_one_replica_unit_has_21_equip_7_line_6_agv(self):
        kinds = Counter(d.kind for d in build_devices(2, AGV_IDS, random.Random(1)))
        self.assertEqual({"equip": 21, "line": 7, "agv": 6}, dict(kinds))

    def test_scale_n_has_n_minus_1_units(self):
        self.assertEqual(34 * 49, len(build_devices(50, AGV_IDS, random.Random(1))))

    def test_replicated_equipment_is_what_run2_published(self):
        self.assertEqual(21, len(REAL_EQUIP_IDS))
        self.assertNotIn("S1-PLC1", REAL_EQUIP_IDS)
        self.assertNotIn("Q-CV1", REAL_EQUIP_IDS)
        self.assertLessEqual(set(CHARGER_IDS), set(REAL_EQUIP_IDS))

    def test_phase_is_inside_one_period(self):
        for d in build_devices(10, AGV_IDS, random.Random(3)):
            self.assertGreaterEqual(d.phase_s, 0)
            self.assertLess(d.phase_s, d.period_s)

    def test_periods_follow_baseline_hz(self):
        for d in build_devices(2, AGV_IDS, random.Random(1)):
            self.assertAlmostEqual(1 / HZ[d.kind], d.period_s)

    def test_validate_against_master_accepts_loop_master_data(self):
        validate_against_master(MASTER)  # 예외 없음

    def test_validate_against_master_rejects_unknown_equipment(self):
        with self.assertRaises(ValueError):
            validate_against_master(MASTER, equip_ids=("S2-EQ1", "NO-SUCH"))


class ScheduleTest(unittest.TestCase):

    def test_60_seconds_send_count_matches_target_within_2_percent(self):
        scale = 20
        devices = build_devices(scale, AGV_IDS, random.Random(5))
        sends = list(schedule(devices, 0.0, 60.0))
        status_target = sum(v for k, v in target_rates(scale).items() if k != "event") * 60
        self.assertAlmostEqual(status_target, len(sends), delta=status_target * 0.02)

    def test_same_device_never_sends_twice_within_one_period(self):
        devices = build_devices(3, AGV_IDS, random.Random(5))
        last: dict[str, float] = {}
        for t, d in schedule(devices, 0.0, 30.0):
            if d.device_id in last:
                self.assertAlmostEqual(d.period_s, t - last[d.device_id], places=6)
            last[d.device_id] = t

    def test_schedule_is_in_time_order(self):
        times = [t for t, _ in schedule(build_devices(5, AGV_IDS, random.Random(2)), 10.0, 20.0)]
        self.assertEqual(sorted(times), times)
        self.assertTrue(all(10.0 <= t < 20.0 for t in times))

    def test_event_times_follow_rate(self):
        rate = EVENT_RATE_PER_UNIT * 99
        times = list(event_times(rate, 0.0, 600.0, random.Random(9)))
        self.assertAlmostEqual(rate * 600, len(times), delta=rate * 600 * 0.05)
        self.assertEqual(sorted(times), times)

    def test_zero_event_rate_gives_no_events(self):
        self.assertEqual([], list(event_times(0.0, 0.0, 60.0, random.Random(1))))

    def test_target_rates(self):
        r = target_rates(11)
        self.assertAlmostEqual(10 * 21 * 0.97, r["equip"])
        self.assertAlmostEqual(10 * 7 * 0.96, r["line"])
        self.assertAlmostEqual(10 * 6 * 1.05, r["agv"])
        self.assertAlmostEqual(10 * 0.49, r["event"])
        self.assertEqual({"equip": 0, "line": 0, "agv": 0, "event": 0}, target_rates(1))


class PayloadTest(unittest.TestCase):

    def device(self, kind: str):
        return next(d for d in build_devices(2, AGV_IDS, random.Random(1)) if d.kind == kind)

    def test_equip_status_shape_qos_retain(self):
        d = self.device("equip")
        topic, p, qos, retain = EquipSim(d, random.Random(1)).message(T0)
        self.assertEqual(f"ontrack/v1/equip/{d.device_id}/status", topic)
        self.assertEqual((1, True), (qos, retain))
        for f in ("msg_id", "ts", "equip_id", "state"):  # MessageValidator 필수 필드
            self.assertIsNotNone(p[f], f)
        self.assertEqual(d.device_id, p["equip_id"])
        self.assertEqual("2026-11-22T13:00:00.000+09:00", p["ts"])  # 시간대 포함 ISO 8601, KST
        self.assertIsNone(p["current_body_no"])
        self.assertIsNone(p["alarm_code"])

    def test_line_proxy_is_sent_as_equip_status(self):
        d = self.device("line")
        topic, p, qos, retain = EquipSim(d, random.Random(1)).message(T0)
        self.assertEqual(f"ontrack/v1/equip/{d.device_id}/status", topic)
        self.assertEqual((1, True), (qos, retain))

    def test_agv_state_shape_qos_retain(self):
        d = self.device("agv")
        topic, p, qos, retain = AgvSim(d, random.Random(1)).message(T0)
        self.assertEqual(f"uagv/v2/ontrack/{d.device_id}/state", topic)
        self.assertEqual((0, False), (qos, retain))  # AGV 시뮬레이터와 같음
        self.assertEqual(d.device_id, p["serialNumber"])
        self.assertEqual("2026-11-22T04:00:00.000Z", p["timestamp"])
        for f in ("headerId", "timestamp", "serialNumber", "driving", "batteryState"):
            self.assertIn(f, p)
        self.assertEqual([], p["nodeStates"])
        self.assertEqual([], p["edgeStates"])

    def test_msg_id_and_header_id_are_new_every_time(self):
        eq = EquipSim(self.device("equip"), random.Random(1))
        ids = {eq.message(T0)[1]["msg_id"] for _ in range(1000)}
        self.assertEqual(1000, len(ids))
        agv = AgvSim(self.device("agv"), random.Random(1))
        headers = [agv.message(T0)[1]["headerId"] for _ in range(5)]
        self.assertEqual(sorted(set(headers)), headers)

    def test_ts_is_the_send_time(self):
        later = T0 + timedelta(seconds=12, milliseconds=345)
        p = EquipSim(self.device("equip"), random.Random(1)).message(later)[1]
        self.assertEqual("2026-11-22T13:00:12.345+09:00", p["ts"])

    def test_event_is_judgment_qos1_not_retained(self):
        topic, p, qos, retain = event_message("LT002-S2-EQ1", T0, random.Random(1), seq=1)
        self.assertEqual("ontrack/v1/equip/LT002-S2-EQ1/event", topic)
        self.assertEqual((1, False), (qos, retain))
        self.assertEqual("JUDGMENT", p["event_type"])
        self.assertIn(p["result"], ("OK", "NG"))
        self.assertTrue(p["body_no"].startswith("LT002-"))
        self.assertLessEqual(len(p["body_no"]), 32)

    def test_event_ng_has_code_and_ok_has_none(self):
        rng = random.Random(4)
        for i in range(500):
            p = event_message("LT002-S2-EQ1", T0, rng, seq=i)[1]
            if p["result"] == "NG":
                self.assertIn(p["ng_code"], {f"NG0{n}" for n in range(1, 8)})
            else:
                self.assertIsNone(p["ng_code"])


class SafetyAndChangeTest(unittest.TestCase):
    """복제는 진짜 공장 판정을 바꾸지 않는다(계획 §5). 내용 변화 비율은 run2 측정값."""

    N = 40_000

    def run_sim(self, kind: str, seed: int = 7):
        d = next(x for x in build_devices(2, AGV_IDS, random.Random(1)) if x.kind == kind)
        sim = (AgvSim if kind == "agv" else EquipSim)(d, random.Random(seed))
        return [sim.message(T0)[1] for _ in range(self.N)]

    def test_equip_only_run_or_idle_and_no_body(self):
        for p in self.run_sim("equip"):
            self.assertIn(p["state"], ("RUN", "IDLE"))
            self.assertIsNone(p["current_body_no"])

    def test_agv_battery_stays_50_to_100_and_no_order(self):
        for p in self.run_sim("agv"):
            self.assertGreaterEqual(p["batteryState"]["batteryCharge"], 50)
            self.assertLessEqual(p["batteryState"]["batteryCharge"], 100)
            self.assertEqual("", p["orderId"])

    def assert_change_rate(self, kind: str, fields):
        msgs = self.run_sim(kind)
        changed = sum(1 for a, b in zip(msgs, msgs[1:]) if fields(a) != fields(b))
        rate = changed / (len(msgs) - 1)
        self.assertAlmostEqual(CHANGE_P[kind], rate, delta=max(0.002, CHANGE_P[kind] * 0.15), msg=f"{kind} {rate}")

    def test_equip_change_rate(self):
        self.assert_change_rate("equip", lambda p: p["state"])

    def test_line_change_rate(self):
        self.assert_change_rate("line", lambda p: p["state"])

    def test_agv_change_rate_excluding_position_and_small_battery(self):
        # run2 비교 방법과 같다: 위치·각도 제외, 배터리는 1% 이상 바뀔 때만
        self.assert_change_rate("agv", lambda p: (p["driving"], p["lastNodeId"],
                                                  int(p["batteryState"]["batteryCharge"])))


class SecondCounterTest(unittest.TestCase):

    def test_counts_per_second_and_kind_with_lateness(self):
        c = SecondCounter()
        c.add(100.2, "equip", late_s=0.010)
        c.add(100.9, "equip", late_s=0.050)
        c.add(100.9, "agv", late_s=0.0)
        c.add(101.0, "event", late_s=0.2)
        self.assertEqual([
            (100, "agv", 1, 0.0),
            (100, "equip", 2, 0.05),
            (101, "event", 1, 0.2),
        ], c.rows())


class ValidityTest(unittest.TestCase):
    """발생기가 목표 건수를 실제로 냈는지(계획 §5): 평균 ≥ 98%, 90% 미만인 초 ≤ 5%. 처음·마지막 초는 뺀다."""

    def test_full_rate_is_valid(self):
        per_sec = {s: 100 for s in range(0, 62)}
        v = judge_validity(per_sec, 100.0)
        self.assertTrue(v["valid"])
        self.assertEqual(60, v["seconds"])  # 0초·61초 제외

    def test_low_average_is_invalid(self):
        per_sec = {s: 97 for s in range(0, 62)}
        self.assertFalse(judge_validity(per_sec, 100.0)["valid"])

    def test_too_many_slow_seconds_is_invalid(self):
        per_sec = {s: 100 for s in range(0, 62)}
        for s in range(1, 5):  # 60초 중 4초(6.7%)가 90% 미만
            per_sec[s] = 50
        for s in range(5, 9):  # 평균은 메워 둔다
            per_sec[s] = 150
        v = judge_validity(per_sec, 100.0)
        self.assertGreaterEqual(v["avg_ratio"], 0.98)
        self.assertFalse(v["valid"])

    def test_missing_seconds_count_as_zero(self):
        per_sec = {s: 100 for s in range(0, 62) if s != 30}
        v = judge_validity(per_sec, 100.0)
        self.assertEqual(1, v["slow_seconds"])

    def test_zero_target_is_valid(self):
        self.assertTrue(judge_validity({}, 0.0)["valid"])


if __name__ == "__main__":
    unittest.main()
