"""재생기 테스트. 브로커 없이 가짜 시계와 가짜 발행기로 돌린다.

실행: python -m unittest discover -s tools/replay -v
"""

import io
import json
import unittest
from contextlib import redirect_stderr, redirect_stdout
from datetime import datetime, timedelta, timezone
from pathlib import Path

from replay import (
    FIXTURE_KINDS,
    Replayer,
    ScenarioError,
    load_fixtures,
    load_scenario,
    main,
    parse_scenario,
    resolve_client_id,
)

KST = timezone(timedelta(hours=9))
ROOT = Path(__file__).resolve().parents[2]
FIXTURE_DIR = ROOT / "docs" / "design" / "fixtures"
BASIC = Path(__file__).resolve().parent / "scenarios" / "basic.jsonl"

# 인터페이스 계약 3장의 예시에 있는 필드
ONTRACK_REQUIRED = {
    "equip-status": {"msg_id", "ts", "equip_id", "state", "current_body_no", "alarm_code", "source"},
    "line-status": {"msg_id", "ts", "zone_id", "state", "occupied", "capacity", "stop_reason"},
    "vehicle-event-body-registered": {"msg_id", "ts", "event_type", "body_no", "spec", "plan_id", "plan_seq"},
    "vehicle-event-step": {"msg_id", "ts", "event_type", "body_no", "step_id", "phase", "result", "ng_code"},
}
# VDA 5050 2.1.0 json_schemas/state.schema 의 required
VDA_STATE_REQUIRED = {
    "headerId", "timestamp", "version", "manufacturer", "serialNumber", "orderId", "orderUpdateId",
    "lastNodeId", "lastNodeSequenceId", "nodeStates", "edgeStates", "driving", "actionStates",
    "batteryState", "operatingMode", "errors", "safetyState",
}


class FakeTime:
    """sleep 하면 시계가 그만큼 바로 넘어간다."""

    def __init__(self):
        self.t = 0.0
        self.base = datetime(2026, 11, 16, 10, 0, 0, tzinfo=KST)

    def clock(self):
        return self.t

    def wall(self):
        return self.base + timedelta(seconds=self.t)

    def sleep(self, seconds):
        self.t += max(0.0, seconds)


class ListPublisher:
    def __init__(self, fake_time):
        self.time = fake_time
        self.sent = []  # (보낸 시각 초, 토픽, payload dict, retain)

    def publish(self, topic, payload, retain):
        self.sent.append((round(self.time.t, 3), topic, json.loads(payload), retain))

    def on(self, topic):
        return [s for s in self.sent if s[1] == topic]


def run(lines, heartbeat=1.0, hold=0.0):
    fixtures = load_fixtures(FIXTURE_DIR)
    steps = parse_scenario(lines, fixtures)
    fake = FakeTime()
    pub = ListPublisher(fake)
    Replayer(steps, fixtures, pub, clock=fake.clock, wall=fake.wall, sleep=fake.sleep,
             heartbeat=heartbeat, hold=hold).run()
    return pub


def line(**kw):
    return json.dumps(kw, ensure_ascii=False)


class FixtureTest(unittest.TestCase):
    def test_fixture마다_계약의_필드가_모두_있다(self):
        fixtures = load_fixtures(FIXTURE_DIR)
        self.assertEqual(set(fixtures), set(FIXTURE_KINDS))
        for name, required in ONTRACK_REQUIRED.items():
            with self.subTest(name):
                self.assertTrue(required <= set(fixtures[name]), required - set(fixtures[name]))
                ts = datetime.fromisoformat(fixtures[name]["ts"])
                self.assertEqual(ts.utcoffset(), timedelta(hours=9))

    def test_AGV_state_fixture는_VDA_5050_필수_필드를_모두_가진다(self):
        state = load_fixtures(FIXTURE_DIR)["agv-state"]
        self.assertTrue(VDA_STATE_REQUIRED <= set(state), VDA_STATE_REQUIRED - set(state))
        self.assertEqual(state["version"], "2.1.0")
        self.assertTrue(state["timestamp"].endswith("Z"))


class PublishTest(unittest.TestCase):
    def test_토픽은_payload의_ID로_만든다(self):
        pub = run([line(at=0, fixture="equip-status", set={"equip_id": "Q1-EQ1"}),
                   line(at=0, fixture="line-status", set={"zone_id": "M3"}),
                   line(at=0, fixture="vehicle-event-step"),
                   line(at=0, fixture="agv-state", set={"serialNumber": "AGV-P02"})], heartbeat=10)
        topics = [s[1] for s in pub.sent]
        self.assertEqual(topics, ["ontrack/v1/equip/Q1-EQ1/status", "ontrack/v1/line/M3/status",
                                  "ontrack/v1/vehicle/event", "uagv/v2/ontrack/AGV-P02/state"])

    def test_보낼_때마다_새_msg_id와_보낸_시각이_들어간다(self):
        pub = run([line(at=0, fixture="vehicle-event-step"), line(at=2.5, fixture="vehicle-event-step")])
        (t1, _, m1, _), (t2, _, m2, _) = pub.sent
        self.assertNotEqual(m1["msg_id"], m2["msg_id"])
        self.assertEqual(datetime.fromisoformat(m1["ts"]), FakeTime().base)
        self.assertEqual(datetime.fromisoformat(m2["ts"]), FakeTime().base + timedelta(seconds=2.5))
        self.assertTrue(m2["ts"].endswith("+09:00"))

    def test_ts_shift만큼_ts가_옮겨진다(self):
        pub = run([line(at=1, fixture="vehicle-event-step", ts_shift=6),
                   line(at=1, fixture="vehicle-event-step", ts_shift=-2)])
        shifted = [datetime.fromisoformat(s[2]["ts"]) - FakeTime().base for s in pub.sent]
        self.assertEqual(shifted, [timedelta(seconds=7), timedelta(seconds=-1)])

    def test_resend는_같은_msg_id와_ts로_다시_보낸다(self):
        pub = run([line(at=0, fixture="vehicle-event-step", label="end"),
                   line(at=1, resend="end")])
        self.assertEqual(len(pub.sent), 2)
        self.assertEqual(pub.sent[0][2], pub.sent[1][2])

    def test_상태는_retained로_1초마다_다시_보내고_이벤트는_한_번만_보낸다(self):
        pub = run([line(at=0, fixture="equip-status"), line(at=0, fixture="vehicle-event-step"),
                   line(at=3, fixture="vehicle-event-step")])
        status = pub.on("ontrack/v1/equip/S2-EQ1/status")
        self.assertEqual([s[0] for s in status], [0, 1, 2, 3])
        self.assertTrue(all(s[3] for s in status))
        self.assertEqual(len({s[2]["msg_id"] for s in status}), 4)
        events = pub.on("ontrack/v1/vehicle/event")
        self.assertEqual([s[0] for s in events], [0, 3])
        self.assertFalse(any(s[3] for s in events))

    def test_다시_보내는_상태에는_ts_shift를_적용하지_않는다(self):
        pub = run([line(at=0, fixture="equip-status", ts_shift=6), line(at=2, fixture="vehicle-event-step")])
        offsets = [datetime.fromisoformat(s[2]["ts"]) - FakeTime().base
                   for s in pub.on("ontrack/v1/equip/S2-EQ1/status")]
        self.assertEqual(offsets, [timedelta(seconds=6), timedelta(seconds=1), timedelta(seconds=2)])

    def test_mute_동안은_상태를_다시_보내지_않는다(self):
        pub = run([line(at=0, fixture="equip-status"),
                   line(at=1.5, mute="ontrack/v1/equip/S2-EQ1/status", **{"for": 7}),
                   line(at=12, fixture="vehicle-event-step")])
        times = [s[0] for s in pub.on("ontrack/v1/equip/S2-EQ1/status")]
        self.assertEqual(times, [0, 1, 9, 10, 11, 12])

    def test_AGV_state는_headerId가_1씩_늘고_UTC_시각이며_msg_id가_없다(self):
        pub = run([line(at=0, fixture="agv-state"), line(at=2, fixture="vehicle-event-step")])
        states = [s[2] for s in pub.on("uagv/v2/ontrack/AGV-B01/state")]
        self.assertEqual([s["headerId"] for s in states], [0, 1, 2])
        self.assertTrue(all(s["timestamp"].endswith("Z") for s in states))
        self.assertEqual(datetime.fromisoformat(states[1]["timestamp"]), FakeTime().base + timedelta(seconds=1))
        self.assertTrue(all("msg_id" not in s and "ts" not in s for s in states))

    def test_yymmdd는_보내는_날짜로_바꾼다(self):
        pub = run([line(at=0, fixture="vehicle-event-step", set={"body_no": "PV5-{yymmdd}-0001"})])
        self.assertEqual(pub.sent[0][2]["body_no"], "PV5-261116-0001")

    def test_hold만큼_마지막_줄_뒤에도_상태를_보낸다(self):
        pub = run([line(at=0, fixture="line-status")], hold=2)
        self.assertEqual([s[0] for s in pub.sent], [0, 1, 2])


class ScenarioErrorTest(unittest.TestCase):
    def assertError(self, lines, text):
        with self.assertRaises(ScenarioError) as ctx:
            parse_scenario(lines, load_fixtures(FIXTURE_DIR))
        self.assertIn(text, str(ctx.exception))

    def test_오류는_줄_번호와_함께_알려준다(self):
        self.assertError(["# 주석", "", line(at=0, fixture="없는-파일")], "3번째 줄")

    def test_없는_fixture(self):
        self.assertError([line(at=0, fixture="equip-data")], "fixture")

    def test_fixture에_없는_필드(self):
        self.assertError([line(at=0, fixture="vehicle-event-step", set={"body_n": "x"})], "body_n")

    def test_모르는_키(self):
        self.assertError([line(at=0, fixture="vehicle-event-step", topic="x")], "topic")

    def test_시각이_거꾸로_가면_거부(self):
        self.assertError([line(at=5, fixture="vehicle-event-step"), line(at=4, fixture="vehicle-event-step")], "at")

    def test_앞에_없는_label을_resend하면_거부(self):
        self.assertError([line(at=0, resend="x")], "x")

    def test_보낸_적_없는_상태_토픽을_mute하면_거부(self):
        self.assertError([line(at=0, mute="ontrack/v1/equip/S9-EQ1/status", **{"for": 5})], "mute")

    def test_같은_label_두_번은_거부(self):
        self.assertError([line(at=0, fixture="vehicle-event-step", label="a"),
                          line(at=1, fixture="vehicle-event-step", label="a")], "label")


class BasicScenarioTest(unittest.TestCase):
    """basic.jsonl 이 plan.md 시나리오 체크리스트의 상황을 모두 담고 있는지 확인한다."""

    @classmethod
    def setUpClass(cls):
        cls.fixtures = load_fixtures(FIXTURE_DIR)
        cls.steps = load_scenario(BASIC, cls.fixtures)
        fake = FakeTime()
        cls.pub = ListPublisher(fake)
        Replayer(cls.steps, cls.fixtures, cls.pub, clock=fake.clock, wall=fake.wall, sleep=fake.sleep).run()

    def events(self, **match):
        return [s[2] for s in self.pub.on("ontrack/v1/vehicle/event")
                if all(s[2].get(k) == v for k, v in match.items())]

    def test_M8이_받는_4종_토픽만_보낸다(self):
        kinds = set()
        for _, topic, _, _ in self.pub.sent:
            parts = topic.split("/")
            if parts[:3] == ["ontrack", "v1", "equip"] and parts[4] == "status":
                kinds.add("equip-status")
            elif parts[:3] == ["ontrack", "v1", "line"] and parts[4] == "status":
                kinds.add("line-status")
            elif topic == "ontrack/v1/vehicle/event":
                kinds.add("vehicle-event")
            elif parts[:3] == ["uagv", "v2", "ontrack"] and parts[4] == "state":
                kinds.add("agv-state")
            else:
                self.fail(f"범위 밖 토픽: {topic}")
        self.assertEqual(kinds, {"equip-status", "line-status", "vehicle-event", "agv-state"})

    def test_정상_2대와_NG_재작업_1대가_모두_출고된다(self):
        registered = self.events(event_type="BODY_REGISTERED")
        self.assertEqual(len(registered), 3)
        self.assertIn("CHASSIS", {e["spec"] for e in registered})
        self.assertEqual(len(self.events(step_id="OUT", phase="END")), 3)
        ng = self.events(result="NG")
        self.assertEqual(len(ng), 1)
        body, step = ng[0]["body_no"], ng[0]["step_id"]
        self.assertEqual(len(self.events(body_no=body, step_id=step, phase="START")), 2)

    def test_중복_순서이상_미래시각_상황이_들어_있다(self):
        self.assertTrue(any(s.resend for s in self.steps), "중복(resend)")
        shifts = [s.ts_shift for s in self.steps if s.ts_shift]
        self.assertTrue(any(x > 5 for x in shifts), "미래 시각 5초 초과 (거부 대상)")
        self.assertTrue(any(0 < x <= 5 for x in shifts), "미래 시각 5초 이하 (허용 대상)")
        self.assertTrue(any(x < 0 for x in shifts), "순서 뒤바뀜 (나중에 온 START)")

    def test_설비_고장과_복구가_들어_있다(self):
        states = [s[2]["state"] for s in self.pub.sent if s[1].startswith("ontrack/v1/equip/")]
        self.assertIn("FAULT", states)
        fault = next(s[2] for s in self.pub.sent if s[1].startswith("ontrack/v1/equip/") and s[2]["state"] == "FAULT")
        self.assertIsNotNone(fault["alarm_code"])

    def test_설비와_AGV_통신_끊김이_5초를_넘는다(self):
        muted = {s.mute: s.duration for s in self.steps if s.mute}
        self.assertTrue(any("/equip/" in t and d > 5 for t, d in muted.items()))
        self.assertTrue(any(t.startswith("uagv/") and d > 5 for t, d in muted.items()))

    def test_BF_점유가_2칸까지_찬다(self):
        occupied = {s[2]["occupied"] for s in self.pub.on("ontrack/v1/line/BF/status")}
        self.assertEqual(occupied, {0, 1, 2})

    def test_검사_라인_인버터가_차가_없는_동안_멈췄다가_다시_돈다(self):
        # 차량 2가 100초에 검사 라인을 떠나고, 차량 3이 115초에 Q1에 온다 (T3-8 decision D-034)
        changes = []
        for t, _, payload, _ in self.pub.on("ontrack/v1/equip/Q-CV1/status"):
            if not changes or changes[-1][1] != payload["state"]:
                changes.append((t, payload["state"]))
        self.assertEqual(changes, [(0.0, "RUN"), (101.0, "STOP"), (112.0, "RUN")])

        bodies = [e["body_no"] for e in self.events(event_type="BODY_REGISTERED")]
        car2_left = self.sent_at(body_no=bodies[1], step_id="OUT", phase="END")
        car3_q1 = self.sent_at(body_no=bodies[2], step_id="Q1", phase="ARRIVE")
        self.assertLess(car2_left, 101.0)  # 차량 2가 떠난 뒤에 멈추고
        self.assertLess(112.0, car3_q1)    # 차량 3이 Q1에 오기 전에 다시 돈다

    def sent_at(self, **match):
        """조건에 맞는 차량 이벤트를 보낸 시각(초). 하나만 있어야 한다."""
        times = [t for t, _, p, _ in self.pub.on("ontrack/v1/vehicle/event")
                 if all(p.get(k) == v for k, v in match.items())]
        self.assertEqual(len(times), 1, match)
        return times[0]


MASTER_DIR = ROOT / "docs" / "design" / "master-data"
LINE_STOP_RISK = FIXTURE_DIR / "line-stop-risk.jsonl"


def master_rows(sheet):
    with open(MASTER_DIR / f"{sheet}.json", encoding="utf-8") as f:
        return json.load(f)["rows"]


class LineStopRiskScenarioTest(unittest.TestCase):
    """정지 권고 장면(line-stop-risk.jsonl)의 형식과 장면 구성을 확인한다 (T3-19).

    경보 단계가 기대 시각에 바뀌는지는 백엔드 LineStopRiskScenarioTest가 같은 파일로 확인한다.
    """

    @classmethod
    def setUpClass(cls):
        cls.fixtures = load_fixtures(FIXTURE_DIR)
        cls.steps = load_scenario(LINE_STOP_RISK, cls.fixtures)  # 형식이 틀리면 여기서 ScenarioError
        fake = FakeTime()
        cls.pub = ListPublisher(fake)
        Replayer(cls.steps, cls.fixtures, cls.pub, clock=fake.clock, wall=fake.wall, sleep=fake.sleep).run()
        cls.body_agvs = {a["agv_id"] for a in master_rows("agvs") if a["agv_kind"] == "차체"}
        cls.node_station = {n["node_id"]: n.get("station_id") for n in master_rows("nodes")}
        cls.time_to_bf = {r["from_station"]: r["time_empty_s (1.2 m/s)"] for r in master_rows("route_matrix")
                          if r["to_station"] == "ST-BF-OUT" and r["network"] == "차체"}

    def test_at은_정수_초이고_resend_mute는_쓰지_않는다(self):
        # 백엔드 ScenarioPlayer가 1초 단위로만 재생한다
        for s in self.steps:
            self.assertEqual(s.at, int(s.at), f"{s.lineno}번째 줄")
            self.assertIsNone(s.resend)
            self.assertIsNone(s.mute)

    def test_ID는_기준정보_시트_값이다(self):
        zones = {z["zone_id"] for z in master_rows("zones")}
        specs = {s["spec_code"] for s in master_rows("specs")}
        for s in self.steps:
            v = s.values
            if "zone_id" in v:
                self.assertIn(v["zone_id"], zones)
            if "step_id" in v:
                self.assertIn(v["step_id"], zones)
            if "spec" in v:
                self.assertIn(v["spec"], specs)
            if "serialNumber" in v:
                self.assertIn(v["serialNumber"], self.body_agvs)
                station = self.node_station.get(v["lastNodeId"])
                self.assertIn(station, self.time_to_bf, f"{v['lastNodeId']}는 BF까지 거리표가 있는 스테이션이어야 한다")

    def test_차체_AGV_4대를_모두_처음부터_보낸다(self):
        first = {s.values["serialNumber"] for s in self.steps if s.fixture == "agv-state" and s.at == 0}
        self.assertEqual(first, self.body_agvs)

    @staticmethod
    def idle(p):
        """쉬는 AGV (decision D-064): 남은 노드·엣지 없음, 서 있음, 짐 없음, 배터리 20% 이상. orderId는 보지 않는다"""
        return (not p["nodeStates"] and not p["edgeStates"] and not p["driving"] and not p["loads"]
                and p["batteryState"]["batteryCharge"] >= 20)

    def last_agvs(self, t):
        last = {}
        for sent, topic, p, _ in self.pub.sent:
            if sent <= t and topic.startswith("uagv/"):
                last[p["serialNumber"]] = p
        return last

    def idle_eta(self, t):
        """t초에 마지막으로 보낸 AGV 상태 기준, 쉬는 차체 AGV의 BF까지 최소 시간 (없으면 None)"""
        times = [self.time_to_bf[self.node_station[p["lastNodeId"]]] for p in self.last_agvs(t).values()
                 if self.idle(p)]
        return min(times, default=None)

    def test_AGV_state_줄은_nodeStates와_edgeStates를_직접_적는다(self):
        # fixture 기본값에 기대지 않는다: 작업 중 판단의 근거가 장면 파일에 보이게
        for s in self.steps:
            if s.fixture == "agv-state":
                self.assertIn("nodeStates", s.values, f"{s.lineno}번째 줄")
                self.assertIn("edgeStates", s.values, f"{s.lineno}번째 줄")

    def test_주문을_끝낸_뒤_orderId가_남은_쉬는_AGV가_나온다(self):
        # 10초(B01)와 40초(B03): orderId가 남아도 쉬는 AGV로 세야 장면 결과가 표와 같다
        for t, agv in ((10, "AGV-B01"), (40, "AGV-B03"), (52, "AGV-B03")):
            p = self.last_agvs(t)[agv]
            self.assertTrue(p["orderId"], (t, agv))
            self.assertTrue(self.idle(p), (t, agv))

    def bf_at(self, t):
        return [p for sent, _, p, _ in self.pub.on("ontrack/v1/line/BF/status") if sent <= t][-1]

    def test_장면1_BF가_가득_차고_쉬는_AGV는_멀다(self):
        bf = self.bf_at(10)
        self.assertEqual(bf["occupied"], bf["capacity"])
        self.assertEqual(self.idle_eta(10), 94)  # S1 북쪽 도킹뿐

    def test_장면2_칸이_비고_가까운_AGV가_오며_중간에_한_번_떨어진다(self):
        self.assertEqual(self.bf_at(45)["occupied"], 1)
        self.assertEqual(self.idle_eta(45), 18)  # 대기 장소
        self.assertEqual(self.idle_eta(50), 94)  # 떨어짐: 가까운 AGV가 작업을 받음
        self.assertEqual(self.idle_eta(52), 18)  # 다시 오름

    def test_해제를_볼_수_있게_다시_오른_뒤_10초보다_오래_보낸다(self):
        self.assertGreater(self.steps[-1].at, 52 + 10)


def run_excluding(lines, exclude, heartbeat=1.0):
    fixtures = load_fixtures(FIXTURE_DIR)
    steps = parse_scenario(lines, fixtures)
    fake = FakeTime()
    pub = ListPublisher(fake)
    replayer = Replayer(steps, fixtures, pub, clock=fake.clock, wall=fake.wall, sleep=fake.sleep,
                        heartbeat=heartbeat, exclude=exclude)
    replayer.run()
    return pub, replayer


class ExcludeTopicTest(unittest.TestCase):
    """--exclude-topic: 접두어가 맞는 토픽은 보내지 않는다 (T3-22, AGV 시뮬레이터와 같이 쓸 때)"""

    def test_접두어가_맞는_토픽은_처음에도_1초_재전송에도_보내지_않는다(self):
        pub, replayer = run_excluding([line(at=0, fixture="agv-state"),
                                       line(at=0, fixture="equip-status"),
                                       line(at=2, fixture="vehicle-event-step")], ["uagv/"])
        self.assertEqual(pub.on("uagv/v2/ontrack/AGV-B01/state"), [])
        self.assertEqual([s[0] for s in pub.on("ontrack/v1/equip/S2-EQ1/status")], [0, 1, 2])
        self.assertEqual(len(pub.on("ontrack/v1/vehicle/event")), 1)
        self.assertEqual(replayer.skipped, 1)  # 시나리오 줄 1개를 건너뜀 (재전송은 세지 않음)

    def test_접두어를_여러_개_줄_수_있다(self):
        pub, _ = run_excluding([line(at=0, fixture="agv-state"),
                                line(at=0, fixture="equip-status", set={"equip_id": "Q-CV1"}),
                                line(at=0, fixture="equip-status", set={"equip_id": "S2-EQ1"})],
                               ["uagv/", "ontrack/v1/equip/Q-CV1/"])
        self.assertEqual({s[1] for s in pub.sent}, {"ontrack/v1/equip/S2-EQ1/status"})

    def test_제외한_줄을_resend해도_보내지_않고_멈추지_않는다(self):
        pub, replayer = run_excluding([line(at=0, fixture="vehicle-event-step", label="dup"),
                                       line(at=1, resend="dup"),
                                       line(at=2, fixture="equip-status")], ["ontrack/v1/vehicle/"])
        self.assertEqual({s[1] for s in pub.sent}, {"ontrack/v1/equip/S2-EQ1/status"})
        self.assertEqual(replayer.skipped, 2)

    def test_제외하지_않으면_전과_같다(self):
        lines = [line(at=0, fixture="agv-state"), line(at=2, fixture="vehicle-event-step")]
        with_empty, _ = run_excluding(lines, [])
        self.assertEqual([s[1] for s in with_empty.sent], [s[1] for s in run(lines).sent])

    def test_명령줄에서_basic을_uagv_빼고_미리보기(self):
        out = io.StringIO()
        with redirect_stdout(out):
            code = main([str(BASIC), "--dry-run", "--exclude-topic", "uagv/"])
        self.assertEqual(code, 0)
        topics = [row.split(" ", 1)[0] for row in out.getvalue().splitlines() if row.startswith(("ontrack/", "uagv/"))]
        self.assertTrue(topics)
        self.assertFalse([t for t in topics if t.startswith("uagv/")])

    def test_빈_접두어는_거부한다(self):
        # 빈 문자열은 모든 토픽과 맞아 아무것도 보내지 않게 된다
        with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as ctx:
            main([str(BASIC), "--dry-run", "--exclude-topic", " "])
        self.assertEqual(ctx.exception.code, 2)


INTEGRATION = Path(__file__).resolve().parent / "scenarios" / "integration.jsonl"
PLAN_ID = "PLAN-261116-01"
MAIN_LINE = ["M1", "M2", "M3", "M4", "M5"]


class IntegrationScenarioTest(unittest.TestCase):
    """integration.jsonl: 11/16 통합 시험용. AGV는 시뮬레이터, 배차는 FMS가 맡는다 (T3-22)."""

    @classmethod
    def setUpClass(cls):
        cls.fixtures = load_fixtures(FIXTURE_DIR)
        cls.steps = load_scenario(INTEGRATION, cls.fixtures)
        fake = FakeTime()
        cls.pub = ListPublisher(fake)
        Replayer(cls.steps, cls.fixtures, cls.pub, clock=fake.clock, wall=fake.wall, sleep=fake.sleep).run()
        cls.events = [(t, p) for t, _, p, _ in cls.pub.on("ontrack/v1/vehicle/event")]
        cls.registered = [p for _, p in cls.events if p["event_type"] == "BODY_REGISTERED"]

    def test_AGV_state는_보내지_않는다(self):
        # AGV state는 시뮬레이터가 보낸다. 같은 토픽에 두 발행자가 있으면 안 된다(계약 §2)
        self.assertFalse([s for s in self.steps if s.fixture == "agv-state"])
        self.assertFalse([s for s in self.pub.sent if not s[1].startswith("ontrack/v1/")])

    def test_ID는_기준정보_시트_값이다(self):
        equipment = {e["equip_id"] for e in master_rows("equipment")}
        line_zones = {"IN", *MAIN_LINE, "BF"}  # 계약 §3: 라인 상태는 IN, M1~M5, BF
        for s in self.steps:
            v = s.values
            with self.subTest(line=s.lineno):
                if "equip_id" in v:
                    self.assertIn(v["equip_id"], equipment)
                if "zone_id" in v:
                    self.assertIn(v["zone_id"], line_zones)

    def test_검사_라인_설비_상태도_보낸다(self):
        sent = {s.values["equip_id"] for s in self.steps if s.fixture == "equip-status"}
        self.assertTrue({"Q-CV1", "Q1-EQ1", "Q2-EQ1", "Q3-EQ1"} <= sent)

    def test_차량은_투입_계획_PLAN_261116_01의_순번과_사양을_따른다(self):
        plan = {r["seq"]: r for r in master_rows("production_plan") if r["plan_id"] == PLAN_ID}
        self.assertTrue(self.registered)
        used = {}
        for e in self.registered:
            with self.subTest(body=e["body_no"]):
                self.assertEqual(e["plan_id"], PLAN_ID)
                self.assertIn(e["plan_seq"], plan)
                self.assertEqual(e["spec"], plan[e["plan_seq"]]["spec"])
                self.assertRegex(e["body_no"], r"^PV5-261116-\d{4}$")
                used[e["plan_seq"]] = used.get(e["plan_seq"], 0) + 1
        for seq, n in used.items():
            self.assertLessEqual(n, plan[seq]["qty"], f"순번 {seq}의 대수")
        self.assertEqual(len({e["body_no"] for e in self.registered}), len(self.registered))

    def steps_of(self, body):
        return [(p["step_id"], p["phase"]) for _, p in self.events
                if p["event_type"] == "STEP" and p["body_no"] == body]

    def test_차마다_M1부터_M5를_거쳐_BF_도착에서_끝난다(self):
        # BF 이후(셀·검사)는 FMS·AGV 시뮬레이터가 옮기는 구간이라 재생기가 보내지 않는다
        expected = [(z, ph) for z in MAIN_LINE for ph in ("ARRIVE", "START", "END")] + [("BF", "ARRIVE")]
        for e in self.registered:
            with self.subTest(body=e["body_no"]):
                self.assertEqual(self.steps_of(e["body_no"]), expected)
                first_step = next(t for t, p in self.events if p.get("body_no") == e["body_no"]
                                  and p["event_type"] == "STEP")
                registered_at = next(t for t, p in self.events if p is e)
                self.assertLess(registered_at, first_step)

    def bf_at(self, t):
        return [p for sent, _, p, _ in self.pub.on("ontrack/v1/line/BF/status") if sent <= t][-1]

    def on_m5_at(self, t):
        """t초에 M5에서 일하는 중(START 뒤, END 전)인 차"""
        current = {}
        for sent, p in self.events:
            if sent <= t and p["event_type"] == "STEP":
                current[p["body_no"]] = (p["step_id"], p["phase"])
        return [b for b, step in current.items() if step in (("M5", "ARRIVE"), ("M5", "START"))]

    def test_BF_도착마다_점유가_늘고_칸_수를_넘지_않는다(self):
        for t, p in self.events:
            if p.get("step_id") == "BF":
                with self.subTest(body=p["body_no"]):
                    before = self.bf_at(t - 0.5)["occupied"]
                    self.assertEqual(self.bf_at(t)["occupied"], before + 1)
        for _, _, p, _ in self.pub.on("ontrack/v1/line/BF/status"):
            self.assertLessEqual(p["occupied"], p["capacity"])

    def test_정지_권고_장면_BF_2칸이_찬_동안_M5에_차가_있다(self):
        # 여유 = (2 − 점유) × 124 + t_next − ETA. 2칸이 차고 M5에 차가 있으면 여유 < 124초 → WARNING
        full = [t for t, _, p, _ in self.pub.on("ontrack/v1/line/BF/status") if p["occupied"] == p["capacity"]]
        self.assertTrue(full, "BF 2칸이 차는 때가 있어야 한다")
        self.assertTrue([t for t in full if self.on_m5_at(t)], "그때 M5에 차가 있어야 한다")

    def test_업로드용_계획_CSV는_기준정보_투입_계획과_같다(self):
        import csv
        path = INTEGRATION.parent / "plan-261116-01.csv"
        with open(path, encoding="utf-8", newline="") as f:
            rows = list(csv.DictReader(f))
        expected = [r for r in master_rows("production_plan") if r["plan_id"] == PLAN_ID]
        self.assertEqual(len(rows), len(expected))
        for got, want in zip(rows, expected):
            with self.subTest(seq=want["seq"]):
                for key in ("plan_id", "seq", "spec", "qty", "planned_start", "priority"):
                    self.assertEqual(got[key], str(want[key]))

    def test_BF는_AGV가_실어_갔을_추정_시각마다_줄어_끝에는_빈다(self):
        # BF 상태는 이 재생이 1초마다 다시 보내므로, 줄이는 것도 이 파일이 한다(수동으로 보내면 덮어써짐)
        drops = []
        last = None
        for t, _, p, _ in self.pub.on("ontrack/v1/line/BF/status"):
            if last is not None and p["occupied"] < last:
                drops.append(t)
            last = p["occupied"]
        self.assertEqual(len(drops), len(self.registered))
        self.assertEqual(last, 0)


MANUAL_DIR = Path(__file__).resolve().parent / "scenarios" / "manual"


def write_temp(lines):
    import tempfile
    f = tempfile.NamedTemporaryFile("w", suffix=".jsonl", delete=False, encoding="utf-8")
    f.write("\n".join(lines) + "\n")
    f.close()
    return f.name


def dry_run(argv):
    out, err = io.StringIO(), io.StringIO()
    with redirect_stdout(out), redirect_stderr(err):
        code = main(argv)
    return code, out.getvalue(), err.getvalue()


class NowModeTest(unittest.TestCase):
    """--now: 통합 재생이 도는 중에 사람이 이벤트 파일을 지금 시각으로 보낸다 (T3-22)"""

    def sent(self, out):
        # 한 줄 = "토픽 [retained] {JSON}". 상태 토픽에만 [retained]가 붙는다
        return [json.loads(row[row.index("{"):]) for row in out.splitlines() if row.startswith("ontrack/")]

    def test_보낼_때마다_지금_시각과_새_msg_id를_넣는다(self):
        path = str(MANUAL_DIR / "0001-S2.jsonl")
        before = datetime.now(KST)
        code, out1, _ = dry_run([path, "--now", "--dry-run"])
        _, out2, _ = dry_run([path, "--now", "--dry-run"])
        self.assertEqual(code, 0)
        first, second = self.sent(out1), self.sent(out2)
        self.assertEqual(len(first), 3)
        for m in first:
            ts = datetime.fromisoformat(m["ts"])
            self.assertLess(abs((ts - before).total_seconds()), 60)  # 파일에 적힌 시각이 아니라 지금
        self.assertFalse({m["msg_id"] for m in first} & {m["msg_id"] for m in second})

    def test_상태_토픽이_든_파일은_거부한다(self):
        # 통합 재생이 같은 상태 토픽을 1초마다 다시 보내므로, 손으로 보낸 값은 1초 안에 덮어써진다
        path = write_temp([line(at=0, fixture="line-status", set={"zone_id": "BF", "occupied": 0})])
        code, out, err = dry_run([path, "--now", "--dry-run"])
        self.assertEqual(code, 2)
        self.assertIn("상태 토픽", err)
        self.assertEqual(self.sent(out), [])

    def test_now가_아니면_상태_토픽도_보낸다(self):
        path = write_temp([line(at=0, fixture="line-status", set={"zone_id": "BF", "occupied": 0})])
        code, out, _ = dry_run([path, "--dry-run"])
        self.assertEqual(code, 0)
        self.assertEqual(len(self.sent(out)), 1)

    def test_client_id는_통합_재생과_겹치지_않는다(self):
        # 같은 client_id로 붙으면 브로커가 먼저 붙은 쪽(통합 재생)을 끊는다
        self.assertEqual(resolve_client_id(None, now=False), "replay-1")
        self.assertEqual(resolve_client_id(None, now=True), "replay-now-1")
        self.assertEqual(resolve_client_id("replay-2", now=True), "replay-2")


class ManualFilesTest(unittest.TestCase):
    """manual/: 1구간 task COMPLETED를 본 뒤 사람이 보내는 셀 이벤트"""

    @classmethod
    def setUpClass(cls):
        cls.fixtures = load_fixtures(FIXTURE_DIR)
        cls.files = sorted(MANUAL_DIR.glob("*.jsonl"))
        cls.bodies = {s.values["body_no"]: s.values["spec"] for s in load_scenario(INTEGRATION, cls.fixtures)
                      if s.fixture == "vehicle-event-body-registered"}

    def test_차량_0001_S2와_0003_S2_S4_파일이_있다(self):
        self.assertEqual({f.stem for f in self.files}, {"0001-S2", "0003-S2", "0003-S4"})

    def test_셀마다_ARRIVE_START_END_OK이고_차량_이벤트만_있다(self):
        cells = {s["spec_code"]: {s["default_cell"], s["overflow_cell"]} for s in master_rows("specs")}
        for f in self.files:
            with self.subTest(file=f.name):
                steps = load_scenario(f, self.fixtures)
                self.assertTrue(all(s.fixture == "vehicle-event-step" for s in steps))
                body, cell = f.stem.split("-")
                body_no = f"PV5-261116-{body}"
                self.assertIn(body_no, self.bodies)  # integration.jsonl에서 등록한 차
                self.assertIn(cell, cells[self.bodies[body_no]])
                got = [(s.values["body_no"], s.values["step_id"], s.values["phase"], s.values["result"]) for s in steps]
                self.assertEqual(got, [(body_no, cell, "ARRIVE", None), (body_no, cell, "START", None),
                                       (body_no, cell, "END", "OK")])


if __name__ == "__main__":
    unittest.main()
