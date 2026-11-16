"""fixture를 시나리오대로 MQTT에 보내는 재생기 (T3-8 1단계).

설비 DAS와 AGV 시뮬레이터 대신 메시지를 보낸다. 시나리오에는 "바뀌는 것"만 적고,
상태 토픽(설비·라인 status, AGV state)은 실제 DAS처럼 1초마다 마지막 값을 다시 보낸다.

사용법
  python tools/replay/replay.py tools/replay/scenarios/basic.jsonl            # 브로커로 보내기
  python tools/replay/replay.py tools/replay/scenarios/basic.jsonl --dry-run  # 보내지 않고 바로 출력
  python tools/replay/replay.py <시나리오> --exclude-topic uagv/                # 이 접두어의 토픽은 보내지 않음
  python tools/replay/replay.py tools/replay/scenarios/manual/0001-S2.jsonl --now  # 다른 재생이 도는 중에 손으로 보냄

시나리오 형식(JSON Lines, 한 줄에 하나, # 으로 시작하는 줄은 주석)
  {"at": 3, "fixture": "equip-status", "set": {"equip_id": "S2-EQ1", "state": "RUN"}}
      at        시작 후 몇 초에 보낼지 (줄 순서대로 같거나 커야 함)
      fixture   docs/design/fixtures/<이름>.json 을 바탕으로 한다
      set       바꿀 필드 (fixture에 있는 필드만). 문자열의 {yymmdd} 는 오늘 날짜로 바뀐다
      ts_shift  ts를 이만큼(초) 옮겨서 보낸다. 미래 시각(+), 늦게 도착한 이벤트(-) 시험용. 이 한 번만 적용
      label     나중에 resend 로 똑같이 다시 보낼 때 쓰는 이름
  {"at": 4, "resend": "<label>"}                 같은 msg_id·ts로 다시 보냄 (QoS 1 중복 시험)
  {"at": 40, "mute": "<상태 토픽>", "for": 7}     그 동안 1초 재전송을 멈춤 (통신 끊김 시험)
"""

from __future__ import annotations

import argparse
import copy
import json
import math
import os
import sys
import threading
import time
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Callable, Iterable, Protocol

KST = timezone(timedelta(hours=9))
DEFAULT_FIXTURES = Path(__file__).resolve().parents[2] / "docs" / "design" / "fixtures"


@dataclass(frozen=True)
class FixtureKind:
    topic: str        # payload 필드로 채우는 토픽 틀
    retain: bool      # 인터페이스 계약 2장의 retained 열
    heartbeat: bool   # 1초마다 다시 보내는 상태 토픽인가
    header: str       # "ontrack" = msg_id·ts, "vda5050" = headerId·timestamp


# D-003: 재생기는 M8이 받는 4종 토픽만 보낸다.
FIXTURE_KINDS: dict[str, FixtureKind] = {
    "equip-status": FixtureKind("ontrack/v1/equip/{equip_id}/status", True, True, "ontrack"),
    "line-status": FixtureKind("ontrack/v1/line/{zone_id}/status", True, True, "ontrack"),
    "vehicle-event-body-registered": FixtureKind("ontrack/v1/vehicle/event", False, False, "ontrack"),
    "vehicle-event-step": FixtureKind("ontrack/v1/vehicle/event", False, False, "ontrack"),
    "agv-state": FixtureKind("uagv/v2/ontrack/{serialNumber}/state", False, True, "vda5050"),
}

PUBLISH_KEYS = {"at", "fixture", "set", "ts_shift", "label"}
RESEND_KEYS = {"at", "resend"}
MUTE_KEYS = {"at", "mute", "for"}


class ScenarioError(ValueError):
    pass


@dataclass
class Step:
    lineno: int
    at: float
    fixture: str | None = None
    values: dict = field(default_factory=dict)
    ts_shift: float = 0.0
    label: str | None = None
    resend: str | None = None
    mute: str | None = None
    duration: float = 0.0


class Publisher(Protocol):
    def publish(self, topic: str, payload: bytes, retain: bool) -> None: ...


# ── 불러오기 ──────────────────────────────────────────────────


def load_fixtures(directory: Path) -> dict[str, dict]:
    fixtures = {}
    for name in FIXTURE_KINDS:
        path = Path(directory) / f"{name}.json"
        with open(path, encoding="utf-8") as f:
            fixtures[name] = json.load(f)
    return fixtures


def load_scenario(path: Path, fixtures: dict[str, dict]) -> list[Step]:
    with open(path, encoding="utf-8") as f:
        return parse_scenario(f, fixtures)


def parse_scenario(lines: Iterable[str], fixtures: dict[str, dict]) -> list[Step]:
    steps: list[Step] = []
    labels: set[str] = set()
    heartbeat_topics: set[str] = set()
    last_at = 0.0
    for lineno, raw in enumerate(lines, start=1):
        text = raw.strip()
        if not text or text.startswith("#"):
            continue

        def fail(message: str) -> ScenarioError:
            return ScenarioError(f"{lineno}번째 줄: {message}")

        try:
            obj = json.loads(text)
        except json.JSONDecodeError as e:
            raise fail(f"JSON 형식이 틀렸습니다 ({e.msg})") from None
        if not isinstance(obj, dict):
            raise fail("한 줄은 JSON 객체 하나여야 합니다")

        at = obj.get("at")
        if isinstance(at, bool) or not isinstance(at, (int, float)) or at < 0:
            raise fail("at은 0 이상의 숫자여야 합니다")
        if at < last_at:
            raise fail(f"at({at})이 앞줄({last_at})보다 작습니다. 시각 순서대로 적어 주세요")
        last_at = float(at)

        kinds = [k for k in ("fixture", "resend", "mute") if k in obj]
        if len(kinds) != 1:
            raise fail("fixture, resend, mute 중 하나만 있어야 합니다")
        allowed = {"fixture": PUBLISH_KEYS, "resend": RESEND_KEYS, "mute": MUTE_KEYS}[kinds[0]]
        unknown = set(obj) - allowed
        if unknown:
            raise fail(f"모르는 키: {', '.join(sorted(unknown))}")

        step = Step(lineno=lineno, at=float(at))
        if kinds[0] == "fixture":
            name = obj["fixture"]
            if name not in FIXTURE_KINDS:
                raise fail(f"없는 fixture '{name}'. 쓸 수 있는 것: {', '.join(FIXTURE_KINDS)}")
            values = obj.get("set", {})
            if not isinstance(values, dict):
                raise fail("set은 객체여야 합니다")
            extra = set(values) - set(fixtures[name])
            if extra:
                raise fail(f"fixture '{name}'에 없는 필드: {', '.join(sorted(extra))}")
            shift = obj.get("ts_shift", 0)
            if isinstance(shift, bool) or not isinstance(shift, (int, float)):
                raise fail("ts_shift는 숫자여야 합니다")
            step.fixture, step.values, step.ts_shift = name, values, float(shift)
            label = obj.get("label")
            if label is not None:
                if label in labels:
                    raise fail(f"label '{label}'이 이미 있습니다")
                labels.add(label)
                step.label = label
            kind = FIXTURE_KINDS[name]
            if kind.heartbeat:
                heartbeat_topics.add(kind.topic.format_map({**fixtures[name], **values}))
        elif kinds[0] == "resend":
            if obj["resend"] not in labels:
                raise fail(f"앞줄에 label '{obj['resend']}'이 없습니다")
            step.resend = obj["resend"]
        else:
            duration = obj.get("for")
            if isinstance(duration, bool) or not isinstance(duration, (int, float)) or duration <= 0:
                raise fail("for는 0보다 큰 숫자(초)여야 합니다")
            if obj["mute"] not in heartbeat_topics:
                raise fail(f"mute 대상 '{obj['mute']}'은 앞줄에서 보낸 상태 토픽이 아닙니다")
            step.mute, step.duration = obj["mute"], float(duration)
        steps.append(step)
    return steps


# ── 재생 ──────────────────────────────────────────────────────


def _fill_date(value, yymmdd: str):
    if isinstance(value, str):
        return value.replace("{yymmdd}", yymmdd)
    if isinstance(value, list):
        return [_fill_date(v, yymmdd) for v in value]
    if isinstance(value, dict):
        return {k: _fill_date(v, yymmdd) for k, v in value.items()}
    return value


def _vda_timestamp(moment: datetime) -> str:
    """VDA 5050 2.1.0 형식: YYYY-MM-DDTHH:mm:ss.ffZ (UTC)"""
    utc = moment.astimezone(timezone.utc)
    return f"{utc:%Y-%m-%dT%H:%M:%S}.{utc.microsecond // 10000:02d}Z"


def summarize(fixture: str, msg: dict) -> str:
    if fixture == "equip-status":
        extra = f" {msg['alarm_code']}" if msg.get("alarm_code") else ""
        body = f" ({msg['current_body_no']})" if msg.get("current_body_no") else ""
        return f"설비 {msg['equip_id']} {msg['state']}{extra}{body}"
    if fixture == "line-status":
        reason = f" {msg['stop_reason']}" if msg.get("stop_reason") else ""
        return f"라인 {msg['zone_id']} {msg['state']} {msg['occupied']}/{msg['capacity']}{reason}"
    if fixture == "vehicle-event-body-registered":
        return f"등록 {msg['body_no']} {msg['spec']}"
    if fixture == "vehicle-event-step":
        result = f" {msg['result']}" if msg.get("result") else ""
        ng = f" {msg['ng_code']}" if msg.get("ng_code") else ""
        return f"공정 {msg['body_no']} {msg['step_id']} {msg['phase']}{result}{ng}"
    pos = msg.get("agvPosition") or {}
    return (f"AGV {msg['serialNumber']} ({pos.get('x')}, {pos.get('y')}) "
            f"주행={msg['driving']} 배터리={msg['batteryState']['batteryCharge']}")


class Replayer:
    def __init__(self, steps: list[Step], fixtures: dict[str, dict], publisher: Publisher, *,
                 clock: Callable[[], float] = time.monotonic,
                 wall: Callable[[], datetime] = lambda: datetime.now(KST),
                 sleep: Callable[[float], None] = time.sleep,
                 heartbeat: float = 1.0, hold: float = 0.0,
                 log: Callable[[float, str, str], None] | None = None, verbose: bool = False,
                 exclude: Iterable[str] = ()):
        self.steps, self.fixtures, self.publisher = steps, fixtures, publisher
        self.exclude = tuple(exclude)                    # 보내지 않을 토픽 접두어 (--exclude-topic)
        self.skipped = 0                                 # 접두어 때문에 건너뛴 시나리오 줄 수
        self.clock, self.wall, self.sleep = clock, wall, sleep
        self.period, self.hold = heartbeat, hold
        self.log, self.verbose = log, verbose
        self.latest: dict[str, tuple[str, dict]] = {}    # 상태 토픽 → (fixture, ts 없는 마지막 값)
        self.due: dict[str, float] = {}                  # 상태 토픽 → 다음 재전송 시각(초)
        self.muted_until: dict[str, float] = {}
        self.header_ids: dict[str, int] = {}
        self.by_label: dict[str, tuple[str, bytes, bool]] = {}
        self.count = 0

    def run(self) -> int:
        start = self.clock()
        end_at = (self.steps[-1].at if self.steps else 0.0) + self.hold
        i = 0
        while True:
            next_step = self.steps[i].at if i < len(self.steps) else math.inf
            next_beat = min(self.due.values(), default=math.inf)
            t = min(next_step, next_beat)
            if t > end_at + 1e-9:
                break
            remaining = start + t - self.clock()
            if remaining > 0:
                self.sleep(remaining)
            if next_step <= t:
                self._step(self.steps[i], t)
                i += 1
            else:
                for topic in sorted(k for k, v in self.due.items() if v <= t + 1e-9):
                    self._beat(topic, t)
        return self.count

    def _step(self, step: Step, t: float) -> None:
        if step.resend:
            if step.resend not in self.by_label:  # 원래 줄을 --exclude-topic 으로 건너뛰었다
                self.skipped += 1
                return
            topic, payload, retain = self.by_label[step.resend]
            self._send(topic, payload, retain)
            self._log(t, topic, f"중복 재전송 '{step.resend}'")
            return
        if step.mute:
            self.muted_until[step.mute] = t + step.duration
            self._log(t, step.mute, f"{step.duration:g}초 동안 재전송 멈춤")
            return
        kind = FIXTURE_KINDS[step.fixture]
        moment = self.wall()
        msg = copy.deepcopy(self.fixtures[step.fixture])
        msg.update(_fill_date(copy.deepcopy(step.values), f"{moment.astimezone(KST):%y%m%d}"))
        topic = kind.topic.format_map(msg)
        if topic.startswith(self.exclude):
            # 재전송 목록에도 넣지 않는다. 그 토픽은 다른 프로그램(예: AGV 시뮬레이터)이 보낸다
            self.skipped += 1
            return
        if kind.heartbeat:
            self.latest[topic] = (step.fixture, copy.deepcopy(msg))
            self.due[topic] = round(t + self.period, 6)
        payload = self._stamp(kind, topic, msg, moment + timedelta(seconds=step.ts_shift))
        self._send(topic, payload, kind.retain)
        if step.label:
            self.by_label[step.label] = (topic, payload, kind.retain)
        shift = f" (ts {step.ts_shift:+g}초)" if step.ts_shift else ""
        self._log(t, topic, summarize(step.fixture, msg) + shift)

    def _beat(self, topic: str, t: float) -> None:
        self.due[topic] = round(t + self.period, 6)
        if t < self.muted_until.get(topic, -math.inf) - 1e-9:
            return
        fixture, base = self.latest[topic]
        kind = FIXTURE_KINDS[fixture]
        msg = copy.deepcopy(base)
        self._send(topic, self._stamp(kind, topic, msg, self.wall()), kind.retain)
        if self.verbose:
            self._log(t, topic, "(1초 재전송) " + summarize(fixture, msg))

    def _stamp(self, kind: FixtureKind, topic: str, msg: dict, moment: datetime) -> bytes:
        if kind.header == "vda5050":
            header_id = self.header_ids.get(topic, 0)
            self.header_ids[topic] = header_id + 1
            msg["headerId"] = header_id
            msg["timestamp"] = _vda_timestamp(moment)
        else:
            msg["msg_id"] = str(uuid.uuid4())
            msg["ts"] = moment.astimezone(KST).isoformat(timespec="milliseconds")
        return json.dumps(msg, ensure_ascii=False, separators=(",", ":")).encode("utf-8")

    def _send(self, topic: str, payload: bytes, retain: bool) -> None:
        self.publisher.publish(topic, payload, retain)
        self.count += 1

    def _log(self, t: float, topic: str, text: str) -> None:
        if self.log:
            self.log(t, topic, text)


# ── 발행기 ────────────────────────────────────────────────────


class MqttPublisher:
    """paho-mqtt로 QoS 1 발행. 브로커가 받았다는 응답(PUBACK)을 기다린다."""

    def __init__(self, host: str, port: int, client_id: str):
        try:
            import paho.mqtt.client as mqtt
        except ImportError:
            raise SystemExit("paho-mqtt가 없습니다. 먼저 실행: pip install -r tools/replay/requirements.txt")
        self.connected = threading.Event()
        self.client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=client_id)
        self.client.on_connect = lambda c, u, f, reason, p: (not reason.is_failure) and self.connected.set()
        try:
            self.client.connect(host, port, keepalive=30)
        except OSError as e:
            raise SystemExit(f"브로커 {host}:{port}에 연결하지 못했습니다 ({e}). docker compose up -d 로 띄웠는지 확인하세요")
        self.client.loop_start()
        if not self.connected.wait(timeout=5):
            raise SystemExit(f"브로커 {host}:{port}가 연결을 받아 주지 않았습니다")

    def publish(self, topic: str, payload: bytes, retain: bool) -> None:
        self.client.publish(topic, payload, qos=1, retain=retain).wait_for_publish(timeout=5)

    def close(self) -> None:
        self.client.loop_stop()
        self.client.disconnect()


class PrintPublisher:
    def publish(self, topic: str, payload: bytes, retain: bool) -> None:
        print(f"{topic}{' [retained]' if retain else ''} {payload.decode('utf-8')}")

    def close(self) -> None:
        pass


class InstantClock:
    """--dry-run 용. 기다리지 않고 시계만 넘긴다."""

    def __init__(self):
        self.t, self.base = 0.0, datetime.now(KST)

    def clock(self) -> float:
        return self.t

    def wall(self) -> datetime:
        return self.base + timedelta(seconds=self.t)

    def sleep(self, seconds: float) -> None:
        self.t += seconds


def _topic_prefix(text: str) -> str:
    """빈 접두어는 모든 토픽과 맞아 아무것도 보내지 않게 되므로 받지 않는다."""
    if not text.strip():
        raise argparse.ArgumentTypeError("빈 접두어는 쓸 수 없습니다")
    return text


def resolve_client_id(client_id: str | None, now: bool) -> str:
    """--now 는 통합 재생과 함께 돈다. 같은 client_id로 붙으면 브로커가 먼저 붙은 쪽을 끊으므로 다른 기본값을 쓴다."""
    if client_id:
        return client_id
    return "replay-now-1" if now else "replay-1"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="fixture를 시나리오대로 MQTT에 보낸다 (T3-8)")
    parser.add_argument("scenario", type=Path, help="시나리오 파일 (.jsonl)")
    parser.add_argument("--host", default=os.environ.get("MQTT_HOST", "localhost"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("MQTT_PORT", "1883")))
    parser.add_argument("--client-id", default=None,
                        help="계약 규칙: 프로그램-노트북번호. 기본 replay-1, --now 이면 replay-now-1")
    parser.add_argument("--fixtures", type=Path, default=DEFAULT_FIXTURES)
    parser.add_argument("--heartbeat", type=float, default=1.0, help="상태 토픽 재전송 주기(초)")
    parser.add_argument("--hold", type=float, default=0.0, help="마지막 줄 뒤에도 상태를 보낼 시간(초)")
    parser.add_argument("--dry-run", action="store_true", help="보내지 않고 기다림 없이 출력")
    parser.add_argument("-v", "--verbose", action="store_true", help="1초 재전송도 출력")
    parser.add_argument("--exclude-topic", action="append", default=[], type=_topic_prefix, metavar="접두어",
                        help="이 접두어로 시작하는 토픽은 보내지 않는다. 여러 번 쓸 수 있다 (예: uagv/)")
    parser.add_argument("--now", action="store_true",
                        help="다른 재생이 도는 중에 이벤트 파일을 손으로 보낸다. ts·msg_id는 보내는 순간 값, "
                             "상태 토픽(1초 재전송)이 든 파일은 거부")
    args = parser.parse_args(argv)

    try:
        fixtures = load_fixtures(args.fixtures)
        steps = load_scenario(args.scenario, fixtures)
    except (OSError, ScenarioError) as e:
        print(f"시나리오 오류: {e}", file=sys.stderr)
        return 2
    if args.now:
        status_lines = [s.lineno for s in steps if s.fixture and FIXTURE_KINDS[s.fixture].heartbeat]
        if status_lines:
            # 상태 토픽은 함께 도는 재생이 1초마다 다시 보내서, 손으로 보낸 값이 1초 안에 덮어써진다 (발행자는 토픽마다 하나)
            print(f"시나리오 오류: --now 에서는 상태 토픽(설비·라인 status, AGV state)을 보낼 수 없습니다 "
                  f"({', '.join(map(str, status_lines))}번째 줄). 그 값은 돌고 있는 재생 시나리오에서 바꿔 주세요",
                  file=sys.stderr)
            return 2

    if args.dry_run:
        fake = InstantClock()
        publisher, clock, wall, sleep = PrintPublisher(), fake.clock, fake.wall, fake.sleep
        log = None
    else:
        publisher = MqttPublisher(args.host, args.port, resolve_client_id(args.client_id, args.now))
        clock, wall, sleep = time.monotonic, (lambda: datetime.now(KST)), time.sleep
        log = lambda t, topic, text: print(f"{t:7.1f}s  {text}", flush=True)  # noqa: E731
        total = steps[-1].at + args.hold if steps else 0
        print(f"{args.host}:{args.port} 로 {args.scenario.name} 재생 시작 (약 {total:.0f}초)", flush=True)
        if args.exclude_topic:
            print(f"보내지 않는 토픽: {', '.join(args.exclude_topic)}", flush=True)

    replayer = Replayer(steps, fixtures, publisher, clock=clock, wall=wall, sleep=sleep,
                        heartbeat=args.heartbeat, hold=args.hold, log=log, verbose=args.verbose,
                        exclude=args.exclude_topic)
    try:
        count = replayer.run()
    except KeyboardInterrupt:
        print("중단했습니다", file=sys.stderr)
        return 130
    finally:
        publisher.close()
    if not args.dry_run:
        skipped = f", 제외한 줄 {replayer.skipped}개" if args.exclude_topic else ""
        print(f"끝. 메시지 {count}개를 보냈습니다{skipped}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
