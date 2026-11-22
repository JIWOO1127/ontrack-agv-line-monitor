"""DB 샘플 분석 (T3-XXX). sampler.py가 남긴 상태 표 샘플·커밋 수로 지연·처리율·커밋/s를 계산한다.

지연 = last_received_at − last_ts. last_received_at은 TrackingService.handle()이 잠금을 얻은 뒤의 시각이라
"브로커·구독 대기열 + 처리 시작까지"를 잰다. UPSERT·커밋 시간은 빠진다(계획 §3 d).

대상은 "그 단계에서 실제로 보내고 있는 장비"만이다: 진짜 장비 전부 + 그 단계 발생기 devices.csv의 복제 장비.
앞 단계에서 멈춘 복제 장비는 last_ts가 오래돼 지연이 크게 찍히므로 뺀다(사용자 11/22).

  python tools/loadtest/analyze.py <결과 폴더> --from <epoch> --to <epoch>
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import sys
from collections import Counter
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable

from loadgen import is_replica


@dataclass
class DeviceSamples:
    kind: str
    updates: list[tuple[float, float]] = field(default_factory=list)   # (ts, received), 받은 순서


def parse_samples(lines: Iterable[str]) -> dict[str, DeviceSamples]:
    """sampler 줄 `kind,id,ts_epoch,received_epoch` → 장비별 갱신 목록. 겹친 샘플의 같은 갱신은 하나로."""
    seen: dict[str, set[tuple[float, float]]] = {}
    out: dict[str, DeviceSamples] = {}
    for line in lines:
        parts = line.strip().split(",")
        if len(parts) != 4:
            continue
        kind, device_id, ts_s, recv_s = parts
        try:
            upd = (float(ts_s), float(recv_s))
        except ValueError:
            continue
        if upd in seen.setdefault(device_id, set()):
            continue
        seen[device_id].add(upd)
        out.setdefault(device_id, DeviceSamples(kind)).updates.append(upd)
    for d in out.values():
        d.updates.sort(key=lambda u: u[1])
    return out


def percentile(values: list[float], p: float) -> float | None:
    """nearest-rank 백분위."""
    if not values:
        return None
    s = sorted(values)
    return s[max(0, math.ceil(p / 100 * len(s)) - 1)]


def load_active_ids(devices_csv: Path) -> set[str]:
    """그 단계 발생기가 보낸 복제 장비 ID (loadgen.py가 남긴 devices.csv)."""
    with Path(devices_csv).open(encoding="utf-8") as f:
        return {r["device_id"] for r in csv.DictReader(f)}


def _included(device_id: str, replica: bool | None, active: set[str] | None) -> bool:
    rep = is_replica(device_id)
    if replica is not None and rep != replica:
        return False
    return not (rep and active is not None and device_id not in active)   # 멈춘 복제 장비는 뺀다


def _latencies(samples: dict[str, DeviceSamples], t_from: float, t_to: float,
               replica: bool | None, active: set[str] | None = None) -> list[float]:
    out = []
    for device_id, d in samples.items():
        if not _included(device_id, replica, active):
            continue
        out += [recv - ts for ts, recv in d.updates if t_from <= recv < t_to]
    return out


def latency_stats(samples: dict[str, DeviceSamples], t_from: float, t_to: float,
                  replica: bool | None = None, active: set[str] | None = None) -> dict:
    """active: 그 단계에서 보낸 복제 장비 ID. None이면 거르지 않는다(복제가 없는 ×1 등)."""
    lat = _latencies(samples, t_from, t_to, replica, active)
    return {"n": len(lat), "p50": percentile(lat, 50), "p95": percentile(lat, 95),
            "p99": percentile(lat, 99), "max": max(lat) if lat else None}


def trend(samples: dict[str, DeviceSamples], t_from: float, t_to: float, window: float = 60.0,
          active: set[str] | None = None) -> dict:
    """처음 1분과 마지막 1분의 지연. 처리율 < 입력이면 지연이 자란다."""
    first = latency_stats(samples, t_from, t_from + window, active=active)
    last = latency_stats(samples, t_to - window, t_to, active=active)
    growth = None
    if first["p50"] is not None and last["p50"] is not None:
        growth = last["p50"] - first["p50"]
    return {"first_p50": first["p50"], "first_p99": first["p99"], "last_p50": last["p50"],
            "last_p99": last["p99"], "growth_p50": growth}


def max_gap(samples: dict[str, DeviceSamples], t_from: float, t_to: float) -> tuple[str, float] | None:
    """진짜 장비(복제 아님)의 갱신 간격 최대. 샘플이 1초마다라 해상도는 약 1초."""
    best: tuple[str, float] | None = None
    for device_id, d in samples.items():
        if is_replica(device_id):
            continue
        recvs = [recv for _, recv in d.updates if t_from <= recv < t_to]
        for a, b in zip(recvs, recvs[1:]):
            if best is None or b - a > best[1]:
                best = (device_id, round(b - a, 3))
    return best


def commit_rate(stats: list[tuple[float, int]], sampler_commits_per_sample: int) -> float | None:
    """pg_stat_database.xact_commit 증가량/s에서 샘플러 자신의 커밋을 뺀다."""
    if len(stats) < 2:
        return None
    (t0, c0), (t1, c1) = stats[0], stats[-1]
    own = sampler_commits_per_sample * (len(stats) - 1)
    return (c1 - c0 - own) / (t1 - t0)


def reconcile(sent: Iterable[str], stored: Iterable[str]) -> dict:
    """보낸(또는 기록용 구독자가 받은) msg_id ↔ DB에 저장된 msg_id."""
    sent = list(sent)
    stored_set = set(stored)
    counts = Counter(sent)
    unique = list(counts)
    missing = [m for m in unique if m not in stored_set]
    return {"sent": len(unique), "stored_of_sent": len(unique) - len(missing), "missing": missing,
            "stored_not_sent": len(stored_set - set(unique)),
            "duplicate_sent": sum(c - 1 for c in counts.values())}


def _read_stats(path: Path) -> list[tuple[float, int]]:
    with path.open(encoding="utf-8") as f:
        return [(float(r["epoch"]), int(r["xact_commit"])) for r in csv.DictReader(f)]


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="부하 시험 DB 샘플 분석")
    ap.add_argument("folder", type=Path, help="sampler 결과 폴더(samples.csv, stats.csv)")
    ap.add_argument("--from", dest="t_from", type=float, required=True, help="구간 시작 epoch")
    ap.add_argument("--to", dest="t_to", type=float, required=True, help="구간 끝 epoch")
    ap.add_argument("--sampler-commits", type=int, default=2, help="샘플 1회당 샘플러 쿼리(커밋) 수")
    ap.add_argument("--devices", type=Path, help="그 단계 발생기의 devices.csv(활성 복제 장비). 복제가 있으면 꼭 준다")
    args = ap.parse_args(argv)

    with (args.folder / "samples.csv").open(encoding="utf-8") as f:
        samples = parse_samples(f)
    if args.devices is not None:
        active: set[str] | None = load_active_ids(args.devices)
    elif any(is_replica(i) for i in samples):
        ap.error("샘플에 복제 장비가 있다. --devices(그 단계 devices.csv)를 준다")
    else:
        active = None
    stats = [s for s in _read_stats(args.folder / "stats.csv") if args.t_from <= s[0] < args.t_to]
    a, b = args.t_from, args.t_to
    result = {
        "window": [a, b],
        "active_replicas": None if active is None else len(active),
        "latency_all": latency_stats(samples, a, b, active=active),
        "latency_real": latency_stats(samples, a, b, replica=False),
        "latency_replica": latency_stats(samples, a, b, replica=True, active=active),
        "trend": trend(samples, a, b, active=active),
        "real_max_gap": max_gap(samples, a, b),
        "commit_per_s": commit_rate(stats, args.sampler_commits),
        "updates_per_s": latency_stats(samples, a, b, active=active)["n"] / (b - a),
    }
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
