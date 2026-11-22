"""부하 발생기 (T3-XXX). 진짜 공장 ×1 위에 복제 장비 (N−1)단위를 얹어 MQTT로 보낸다.

배속(시간 압축)은 하지 않는다. 같은 장비가 초당 여러 건 보내면 '장비가 많은 공장'이 아니고, ts가 어긋나
미래 시각 거부·지연 계산이 틀어진다. 대신 장비 ID를 복제한다: `LT<단위 3자리>-<원래 ID>`.
첫 '-' 앞(LT002)이 실제 셀·구역 이름이 아니게 해서 FMS가 첫 '-' 앞을 셀로 읽는 문제를 피한다
(FmsMqttHandler.zoneOf). 계획: docs/plan/T3-XXX.md §5.

  python tools/loadtest/loadgen.py --scale 20 --duration 600 --port 1884 --out <결과 폴더>
  python tools/loadtest/loadgen.py --scale 2 --dry-run 10
"""

from __future__ import annotations

import argparse
import csv
import heapq
import json
import math
import multiprocessing as mp
import os
import random
import re
import sys
import threading
import time
import uuid
from collections import defaultdict
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Iterable, Iterator

# ---------------------------------------------------------------- 기준값 (계획 §2·§5)

# run2에서 equip/{id}/status를 보낸 21대 (측정, 12:52:45~+3,301초). S1-PLC1·Q-CV1(설비 DAS 전용)은 없었다
REAL_EQUIP_IDS = (
    "IN-EQ1", "M1-EQ1", "M2-EQ1", "M3-EQ1", "M3-EQ2", "M4-EQ1", "M5-EQ1", "BF-EQ1",
    "S1-EQ1", "S1-EQ2", "S2-EQ1", "S2-EQ2", "S3-EQ1", "S3-EQ2", "S4-EQ1", "S4-EQ2",
    "Q1-EQ1", "Q2-EQ1", "Q3-EQ1", "CHA-EQ1", "CHB-EQ1",
)
CHARGER_IDS = ("CHA-EQ1", "CHB-EQ1")
# 라인 7개 몫은 설비 status로 대신 보낸다(사용자 결정 11/22). 라인 구역은 라우팅에서 나오므로 복제할 수 없다
LINE_ZONES = ("IN", "M1", "M2", "M3", "M4", "M5", "BF")
# 장비당 발행 빈도 (측정, 작업 지시서 기준선)
HZ = {"equip": 0.97, "line": 0.96, "agv": 1.05}
# 직전 메시지와 내용이 다른 비율 (측정, run2. msg_id·시각 제외, AGV는 위치·1% 미만 배터리 제외)
CHANGE_P = {"equip": 0.009, "line": 0.002, "agv": 0.096}
# backend로 들어가는 사건 (측정, run2. fms/task·vehicle/event·equip/event·fms/assignment, agv order 제외)
EVENT_RATE_PER_UNIT = 0.49

MAX_ID_LEN = 20          # equipment_state.equip_id·agv_state.agv_id varchar(20)
MIN_UNIT, MAX_UNIT = 2, 999   # 단위 1은 진짜 공장
PREFIX = "ontrack/v1/"
KST = timezone(timedelta(hours=9))
_REPLICA = re.compile(r"^LT\d{3}-")
NG_CODES = tuple(f"NG0{n}" for n in range(1, 8))
NG_RATE = 0.05           # (가정) JUDGMENT 중 NG 비율. 저장 비용에는 영향 없음
NODES = tuple(f"LT-N{n:02d}" for n in range(1, 21))   # 복제 AGV용 가짜 노드. 차체 AGV가 아니라 M9가 안 본다


# ---------------------------------------------------------------- ID

def replica_id(original: str, unit: int) -> str:
    if not MIN_UNIT <= unit <= MAX_UNIT:
        raise ValueError(f"단위 번호는 {MIN_UNIT}~{MAX_UNIT}: {unit}")
    rid = f"LT{unit:03d}-{original}"
    if len(rid) > MAX_ID_LEN:
        raise ValueError(f"ID가 {MAX_ID_LEN}자를 넘는다: {rid}")
    return rid


def line_proxy_id(zone: str, unit: int) -> str:
    return replica_id(f"LS-{zone}", unit)


def is_replica(device_id: str) -> bool:
    return bool(_REPLICA.match(device_id))


# ---------------------------------------------------------------- 장비 목록·일정

@dataclass(frozen=True)
class Device:
    kind: str          # equip | line | agv
    device_id: str
    source_id: str     # 복제 원본 (라인 몫은 LS-<zone>)
    unit: int
    period_s: float
    phase_s: float     # 0 ≤ phase < period. 장비마다 무작위라 한 순간에 몰리지 않는다

    @property
    def sends_events(self) -> bool:
        return self.kind == "equip" and self.source_id not in CHARGER_IDS


def build_devices(scale: int, agv_ids: Iterable[str], rng: random.Random,
                  equip_ids: Iterable[str] = REAL_EQUIP_IDS) -> list[Device]:
    """배율 scale(진짜 공장 포함)의 복제 장비. 단위 2~scale."""
    if scale < 1:
        raise ValueError(f"배율은 1 이상: {scale}")
    equip_ids, agv_ids = tuple(equip_ids), tuple(agv_ids)
    devices: list[Device] = []

    def add(kind: str, rid: str, src: str, unit: int):
        period = 1 / HZ[kind]
        devices.append(Device(kind, rid, src, unit, period, rng.random() * period))

    for unit in range(MIN_UNIT, scale + 1):
        for eq in equip_ids:
            add("equip", replica_id(eq, unit), eq, unit)
        for zone in LINE_ZONES:
            add("line", line_proxy_id(zone, unit), f"LS-{zone}", unit)
        for agv in agv_ids:
            add("agv", replica_id(agv, unit), agv, unit)
    return devices


def target_rates(scale: int) -> dict[str, float]:
    """복제 부하의 목표 건/s (진짜 공장 몫 제외)."""
    units = max(scale - 1, 0)
    return {
        "equip": units * len(REAL_EQUIP_IDS) * HZ["equip"],
        "line": units * len(LINE_ZONES) * HZ["line"],
        "agv": units * 6 * HZ["agv"],
        "event": units * EVENT_RATE_PER_UNIT,
    }


def schedule(devices: Iterable[Device], start: float, end: float) -> Iterator[tuple[float, Device]]:
    """[start, end) 안의 발행 시각(초, 상대)을 시간 순서로. 장비는 phase + k·period에 보낸다."""
    def one(d: Device) -> Iterator[tuple[float, str, Device]]:
        k = max(0, math.ceil((start - d.phase_s) / d.period_s))
        while (t := d.phase_s + k * d.period_s) < end:
            if t >= start:
                yield t, d.device_id, d
            k += 1
    for t, _, d in heapq.merge(*(one(d) for d in devices)):
        yield t, d


def event_times(rate: float, start: float, end: float, rng: random.Random) -> Iterator[float]:
    """푸아송 간격 사건 시각."""
    if rate <= 0:
        return
    t = start
    while (t := t + rng.expovariate(rate)) < end:
        yield t


# ---------------------------------------------------------------- payload

def ts_kst(now: datetime) -> str:
    return now.astimezone(KST).isoformat(timespec="milliseconds")


def ts_utc(now: datetime) -> str:
    u = now.astimezone(timezone.utc)
    return u.strftime("%Y-%m-%dT%H:%M:%S.") + f"{u.microsecond // 1000:03d}Z"


class EquipSim:
    """설비(라인 몫 포함) status. 복제는 RUN/IDLE만, current_body_no·alarm_code는 null(진짜 판정에 안 섞이게)."""

    def __init__(self, device: Device, rng: random.Random):
        self.d = device
        self.rng = rng
        self.state = "RUN" if rng.random() < 0.7 else "IDLE"
        self.topic = f"{PREFIX}equip/{device.device_id}/status"

    def message(self, now: datetime) -> tuple[str, dict, int, bool]:
        if self.rng.random() < CHANGE_P[self.d.kind]:
            self.state = "IDLE" if self.state == "RUN" else "RUN"
        body = {"msg_id": str(uuid.uuid4()), "ts": ts_kst(now), "equip_id": self.d.device_id,
                "state": self.state, "current_body_no": None, "alarm_code": None, "source": "OPC_UA"}
        return self.topic, body, 1, True   # interface.md: QoS 1, retained


class AgvSim:
    """VDA 5050 state. 배터리 50~100(낮음 경보 20% 위), order 없음. 바뀌는 것은 driving·lastNodeId·배터리 1%."""

    def __init__(self, device: Device, rng: random.Random):
        self.d = device
        self.rng = rng
        self.header = 0
        self.driving = rng.random() < 0.5
        self.node = rng.randrange(len(NODES))
        self.battery = float(rng.randint(60, 100))
        self.x, self.y, self.theta = rng.uniform(0, 100), rng.uniform(0, 50), rng.uniform(-3.14, 3.14)
        self.topic = f"uagv/v2/ontrack/{device.device_id}/state"

    def _change(self):
        what = self.rng.randrange(3)
        if what == 0:
            self.driving = not self.driving
        elif what == 1:
            self.node = (self.node + 1) % len(NODES)
        else:
            self.battery = 100.0 if self.battery <= 50 else self.battery - 1.0

    def message(self, now: datetime) -> tuple[str, dict, int, bool]:
        if self.rng.random() < CHANGE_P["agv"]:
            self._change()
        if self.driving:   # 위치는 비교에서 뺀 필드라 주행 중이면 매번 조금 움직인다
            self.x = (self.x + 0.5 * math.cos(self.theta)) % 100
            self.y = (self.y + 0.5 * math.sin(self.theta)) % 50
        self.header += 1
        body = {
            "headerId": self.header, "timestamp": ts_utc(now), "version": "2.1.0", "manufacturer": "ontrack",
            "serialNumber": self.d.device_id, "orderId": "", "orderUpdateId": 0,
            "lastNodeId": NODES[self.node], "lastNodeSequenceId": 0, "nodeStates": [], "edgeStates": [],
            "driving": self.driving, "paused": False, "operatingMode": "AUTOMATIC",
            "agvPosition": {"x": round(self.x, 3), "y": round(self.y, 3), "theta": round(self.theta, 4),
                            "mapId": "plant-east", "positionInitialized": True},
            "velocity": {"vx": 1.0 if self.driving else 0.0, "vy": 0.0, "omega": 0.0},
            "loads": [], "batteryState": {"batteryCharge": self.battery, "charging": False},
            "actionStates": [], "errors": [], "safetyState": {"eStop": "NONE", "fieldViolation": False},
        }
        return self.topic, body, 0, False   # AGV 시뮬레이터와 같음: QoS 0, retained 아님


def event_message(equip_id: str, now: datetime, rng: random.Random, seq: int) -> tuple[str, dict, int, bool]:
    """복제 사건: JUDGMENT만(키트 이벤트는 진짜 셀 재고를 바꾼다, 계획 §3 c)."""
    ng = rng.random() < NG_RATE
    body = {"msg_id": str(uuid.uuid4()), "ts": ts_kst(now), "equip_id": equip_id, "event_type": "JUDGMENT",
            "body_no": f"{equip_id.split('-')[0]}-B{seq:06d}", "result": "NG" if ng else "OK",
            "ng_code": rng.choice(NG_CODES) if ng else None}
    return f"{PREFIX}equip/{equip_id}/event", body, 1, False   # QoS 1, retained 아님


# ---------------------------------------------------------------- 기록·판정

class SecondCounter:
    """초마다 종류별 보낸 건수와 가장 늦은 발행(예정 시각 대비)."""

    def __init__(self):
        self.count: dict[tuple[int, str], int] = defaultdict(int)
        self.late: dict[tuple[int, str], float] = defaultdict(float)

    def add(self, sent_epoch: float, kind: str, late_s: float):
        key = (int(sent_epoch), kind)
        self.count[key] += 1
        self.late[key] = max(self.late[key], late_s)

    def rows(self) -> list[tuple[int, str, int, float]]:
        return [(s, k, self.count[(s, k)], self.late[(s, k)]) for s, k in sorted(self.count)]


def judge_validity(per_second: dict[int, int], target_per_s: float) -> dict:
    """평균 ≥ 목표의 98%, 목표의 90% 미만인 초 ≤ 5%면 유효. 처음·마지막 초(덜 찬 초)는 뺀다."""
    if target_per_s <= 0:
        return {"valid": True, "seconds": 0, "avg_ratio": None, "slow_seconds": 0}
    if not per_second:
        return {"valid": False, "seconds": 0, "avg_ratio": 0.0, "slow_seconds": 0}
    secs = range(min(per_second) + 1, max(per_second))
    counts = [per_second.get(s, 0) for s in secs]
    if not counts:
        return {"valid": False, "seconds": 0, "avg_ratio": 0.0, "slow_seconds": 0}
    avg_ratio = sum(counts) / len(counts) / target_per_s
    slow = sum(1 for c in counts if c < 0.9 * target_per_s)
    return {"valid": avg_ratio >= 0.98 and slow <= 0.05 * len(counts),
            "seconds": len(counts), "avg_ratio": round(avg_ratio, 4), "slow_seconds": slow}


def validate_against_master(folder: Path, equip_ids: Iterable[str] = REAL_EQUIP_IDS,
                            line_zones: Iterable[str] = LINE_ZONES) -> tuple[str, ...]:
    """복제 원본이 기준정보에 있는지 확인하고 AGV ID들을 돌려준다."""
    def col(sheet: str, key: str) -> list[str]:
        rows = json.loads((Path(folder) / f"{sheet}.json").read_text(encoding="utf-8"))["rows"]
        return [r[key] for r in rows]
    missing = [e for e in equip_ids if e not in set(col("equipment", "equip_id"))]
    missing += [z for z in line_zones if z not in set(col("zones", "zone_id"))]
    if missing:
        raise ValueError(f"기준정보에 없다: {missing}")
    return tuple(col("agvs", "agv_id"))


# ---------------------------------------------------------------- 실제 발행 (프로세스 하나)

@dataclass
class WorkerConfig:
    worker: int
    workers: int
    scale: int
    seed: int
    host: str
    port: int
    start_epoch: float
    duration: float
    out: str
    agv_ids: tuple[str, ...]


def run_worker(cfg: WorkerConfig) -> None:
    import paho.mqtt.client as mqtt  # 테스트가 paho 없이 돌게 여기서 읽는다

    devices = build_devices(cfg.scale, cfg.agv_ids, random.Random(cfg.seed))[cfg.worker::cfg.workers]
    rng = random.Random(cfg.seed * 1000 + cfg.worker)
    sims = {d.device_id: (AgvSim if d.kind == "agv" else EquipSim)(d, rng) for d in devices}
    event_sources = [d.device_id for d in devices if d.sends_events]
    event_rate = target_rates(cfg.scale)["event"] / cfg.workers if event_sources else 0.0

    acked = [0]
    lock = threading.Lock()

    def on_publish(client, userdata, mid, reason_code, properties):
        with lock:
            acked[0] += 1

    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=f"loadgen-{cfg.worker}")
    client.on_publish = on_publish
    client.max_inflight_messages_set(1000)
    client.max_queued_messages_set(0)       # 0 = 제한 없음
    client.connect(cfg.host, cfg.port, keepalive=30)
    client.loop_start()

    counter = SecondCounter()
    qos1 = errors = 0
    seq = 0
    out = Path(cfg.out)
    ev_file = (out / f"events-w{cfg.worker}.csv").open("w", newline="", encoding="utf-8")
    ev_csv = csv.writer(ev_file)
    ev_csv.writerow(["msg_id", "equip_id", "ts", "sent_epoch", "rc"])

    def items() -> Iterator[tuple[float, object]]:
        status = ((t, d) for t, d in schedule(devices, 0.0, cfg.duration))
        events = ((t, None) for t in event_times(event_rate, 0.0, cfg.duration, rng))
        return heapq.merge(status, events, key=lambda x: x[0])

    try:
        for t_rel, d in items():
            target = cfg.start_epoch + t_rel
            wait = target - time.time()
            if wait > 0.0005:
                time.sleep(wait)
            now_epoch = time.time()
            now = datetime.fromtimestamp(now_epoch, timezone.utc)   # ts는 보내는 순간
            if d is None:
                seq += 1
                src = rng.choice(event_sources)
                topic, body, qos, retain = event_message(src, now, rng, seq)
                kind = "event"
            else:
                topic, body, qos, retain = sims[d.device_id].message(now)
                kind = d.kind
            info = client.publish(topic, json.dumps(body, ensure_ascii=False), qos=qos, retain=retain)
            if info.rc != mqtt.MQTT_ERR_SUCCESS:
                errors += 1
                kind = "error"
            qos1 += qos
            counter.add(now_epoch, kind, now_epoch - target)
            if d is None:
                ev_csv.writerow([body["msg_id"], src, body["ts"], f"{now_epoch:.3f}", info.rc])
    except KeyboardInterrupt:
        pass
    finally:
        deadline = time.time() + 10           # QoS 1 PUBACK을 잠깐 기다린다
        while time.time() < deadline and acked[0] < qos1:
            time.sleep(0.05)
        client.loop_stop()
        client.disconnect()
        ev_file.close()
        with (out / f"sent-w{cfg.worker}.csv").open("w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["second", "kind", "count", "max_late_s"])
            for s, k, c, late in counter.rows():
                w.writerow([s, k, c, f"{late:.4f}"])
        (out / f"worker-{cfg.worker}.json").write_text(json.dumps(
            {"devices": len(devices), "qos1_sent": qos1, "qos1_acked": acked[0], "publish_errors": errors}),
            encoding="utf-8")


def merge_results(out: Path, workers: int, scale: int) -> dict:
    """프로세스별 기록을 합쳐 sent_per_second.csv와 summary.json을 만든다."""
    per_kind: dict[tuple[int, str], list] = {}
    for w in range(workers):
        with (out / f"sent-w{w}.csv").open(encoding="utf-8") as f:
            for r in csv.DictReader(f):
                key = (int(r["second"]), r["kind"])
                c, late = per_kind.get(key, [0, 0.0])
                per_kind[key] = [c + int(r["count"]), max(late, float(r["max_late_s"]))]
    with (out / "sent_per_second.csv").open("w", newline="", encoding="utf-8") as f:
        wr = csv.writer(f)
        wr.writerow(["second", "kind", "count", "max_late_s"])
        for (s, k), (c, late) in sorted(per_kind.items()):
            wr.writerow([s, k, c, f"{late:.4f}"])
    totals: dict[int, int] = defaultdict(int)
    for (s, k), (c, _) in per_kind.items():
        if k != "error":
            totals[s] += c
    target = sum(target_rates(scale).values())
    workers_info = [json.loads((out / f"worker-{w}.json").read_text(encoding="utf-8")) for w in range(workers)]
    summary = {
        "scale": scale, "target_per_s": round(target, 2), "targets": target_rates(scale),
        "sent_total": sum(totals.values()), "validity": judge_validity(dict(totals), target),
        "max_late_s": max((late for _, late in per_kind.values()), default=0.0),
        "qos1_sent": sum(w["qos1_sent"] for w in workers_info),
        "qos1_acked": sum(w["qos1_acked"] for w in workers_info),
        "publish_errors": sum(w["publish_errors"] for w in workers_info),
    }
    (out / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    return summary


# ---------------------------------------------------------------- CLI

def main(argv: list[str] | None = None) -> int:
    default_md = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data-loop"
    ap = argparse.ArgumentParser(description="OnTrack 부하 발생기 (복제 장비)")
    ap.add_argument("--scale", type=int, required=True, help="전체 배율(진짜 공장 포함). 복제는 scale−1 단위")
    ap.add_argument("--duration", type=float, default=600, help="보낼 시간(초)")
    ap.add_argument("--workers", type=int, default=4, help="발행 프로세스 수")
    ap.add_argument("--host", default=os.environ.get("MQTT_HOST", "localhost"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("MQTT_PORT", "1883")))
    ap.add_argument("--master-data", type=Path, default=default_md, help="원본 기준정보(복제 원본 확인용)")
    ap.add_argument("--out", type=Path, help="결과 폴더(없으면 만든다)")
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--start-delay", type=float, default=3.0, help="프로세스가 모두 붙을 때까지 기다릴 초")
    ap.add_argument("--dry-run", type=int, metavar="N", help="브로커 없이 처음 N건을 출력하고 끝낸다")
    args = ap.parse_args(argv)

    agv_ids = validate_against_master(args.master_data)
    devices = build_devices(args.scale, agv_ids, random.Random(args.seed))
    rates = target_rates(args.scale)
    print(f"배율 ×{args.scale}: 복제 장비 {len(devices)}대, 목표 {sum(rates.values()):.1f}건/s "
          f"(진짜 공장 몫 제외) {json.dumps({k: round(v, 1) for k, v in rates.items()})}", file=sys.stderr)

    if args.dry_run is not None:
        rng = random.Random(args.seed)
        sims = {d.device_id: (AgvSim if d.kind == "agv" else EquipSim)(d, rng) for d in devices}
        base = datetime.now(timezone.utc)
        for i, (t, d) in enumerate(schedule(devices, 0.0, args.duration)):
            if i >= args.dry_run:
                break
            topic, body, qos, retain = sims[d.device_id].message(base + timedelta(seconds=t))
            print(f"{t:8.3f} qos={qos} retain={int(retain)} {topic} {json.dumps(body, ensure_ascii=False)}")
        return 0

    if args.out is None:
        ap.error("--out이 필요하다(--dry-run이 아니면)")
    args.out.mkdir(parents=True, exist_ok=True)
    with (args.out / "devices.csv").open("w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["device_id", "kind", "source_id", "unit", "period_s", "phase_s"])
        for d in devices:
            w.writerow([d.device_id, d.kind, d.source_id, d.unit, f"{d.period_s:.4f}", f"{d.phase_s:.4f}"])

    start = time.time() + args.start_delay
    procs = [mp.Process(target=run_worker, args=(WorkerConfig(
        w, args.workers, args.scale, args.seed, args.host, args.port, start, args.duration,
        str(args.out), agv_ids),)) for w in range(args.workers)]
    for p in procs:
        p.start()
    try:
        for p in procs:
            p.join()
    except KeyboardInterrupt:
        for p in procs:
            p.join()
    summary = merge_results(args.out, args.workers, args.scale)
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0 if summary["validity"]["valid"] else 2


if __name__ == "__main__":
    sys.exit(main())
