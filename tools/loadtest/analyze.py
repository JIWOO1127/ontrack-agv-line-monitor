"""DB 샘플 분석 (T3-XXX). sampler.py가 남긴 상태 표 샘플·커밋 수로 지연·처리율·커밋/s를 계산한다.

지연 = last_received_at − last_ts. last_received_at은 TrackingService.handle()이 잠금을 얻은 뒤의 시각이라
"브로커·구독 대기열 + 처리 시작까지"를 잰다. UPSERT·커밋 시간은 빠진다(계획 §3 d).

대상은 "그 단계에서 실제로 보내고 있는 장비"만이다: 진짜 장비 전부 + 그 단계 발생기 devices.csv의 복제 장비.
앞 단계에서 멈춘 복제 장비는 last_ts가 오래돼 지연이 크게 찍히므로 뺀다(사용자 11/22).

  python tools/loadtest/analyze.py <결과 폴더> --from <epoch> --to <epoch>

눈금 맞추기(#13): --ingest <ingest_log.py 결과 JSON>을 주면 그 window와 경계(le_s)로 앱 히스토그램과 같은 칸에
DB 지연을 센다(latency_bins). 이 경로의 구간은 앱과 같은 쪽 (시작, 끝]이다. --from/--to 경로는 [from, to) 그대로.
--all-devices는 복제 장비를 거르지 않는다(앱과 같은 모집단, D21).

  python tools/loadtest/analyze.py <결과 폴더> --ingest <ingest.json> [--devices <devices.csv> | --all-devices]
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import sys
from collections import Counter
from dataclasses import dataclass, field
from decimal import Decimal, InvalidOperation
from pathlib import Path
from typing import Iterable

from ingest_log import bin_percentile, bounds_ns, count_bins
from loadgen import is_replica


@dataclass
class DeviceSamples:
    kind: str
    updates: list[tuple[float, float]] = field(default_factory=list)   # (ts, received), 받은 순서
    # 갱신 → 지연(마이크로초 정수). 원래 문자열에서 바로 계산한다(float 빼기 오차 없이 칸에 넣으려고, #13)
    lat_us: dict[tuple[float, float], int] = field(default_factory=dict)


def _epoch_us(text: str) -> int | None:
    """psql extract(epoch) 문자열 → 마이크로초 정수. 소수 6자리보다 길면 반올림(가정: psql은 6자리까지만 낸다)."""
    try:
        return int((Decimal(text) * 1_000_000).to_integral_value())
    except InvalidOperation:
        return None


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
        d = out.setdefault(device_id, DeviceSamples(kind))
        d.updates.append(upd)
        ts_us, recv_us = _epoch_us(ts_s), _epoch_us(recv_s)
        if ts_us is not None and recv_us is not None:
            d.lat_us[upd] = recv_us - ts_us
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


def _in_window(recv: float, t_from: float, t_to: float, right_closed: bool) -> bool:
    """기존 경로는 [from, to). --ingest 경로는 앱 요약 줄 두 개 사이와 같은 (from, to] (#13)."""
    return t_from < recv <= t_to if right_closed else t_from <= recv < t_to


def _updates(samples: dict[str, DeviceSamples], t_from: float, t_to: float, replica: bool | None,
             active: set[str] | None, right_closed: bool) -> Iterable[tuple[DeviceSamples, tuple[float, float]]]:
    for device_id, d in samples.items():
        if not _included(device_id, replica, active):
            continue
        for upd in d.updates:
            if _in_window(upd[1], t_from, t_to, right_closed):
                yield d, upd


def _latencies(samples: dict[str, DeviceSamples], t_from: float, t_to: float,
               replica: bool | None, active: set[str] | None = None, right_closed: bool = False) -> list[float]:
    return [recv - ts for _, (ts, recv) in _updates(samples, t_from, t_to, replica, active, right_closed)]


def latency_stats(samples: dict[str, DeviceSamples], t_from: float, t_to: float,
                  replica: bool | None = None, active: set[str] | None = None, right_closed: bool = False) -> dict:
    """active: 그 단계에서 보낸 복제 장비 ID. None이면 거르지 않는다(복제가 없는 ×1 등)."""
    lat = _latencies(samples, t_from, t_to, replica, active, right_closed)
    return {"n": len(lat), "p50": percentile(lat, 50), "p95": percentile(lat, 95),
            "p99": percentile(lat, 99), "max": max(lat) if lat else None}


def binned_stats(samples: dict[str, DeviceSamples], t_from: float, t_to: float, le_s: list,
                 active: set[str] | None = None) -> dict:
    """앱 히스토그램과 같은 경계·칸 규칙으로 센 DB 지연 (#13). 구간은 (t_from, t_to].

    le_s: ingest_log 결과의 경계(Decimal 또는 문자열, float 아님). 칸 넣기·백분위는 ingest_log 함수를 그대로 쓴다.
    DB 값은 마이크로초 단위라 나노초로 바꿔(×1000) 비교한다.
    """
    bounds = bounds_ns(le_s)
    lat_us = [d.lat_us[upd] for d, upd in _updates(samples, t_from, t_to, None, active, True) if upd in d.lat_us]
    bins = count_bins((v * 1000 for v in lat_us), bounds)
    labels = tuple(float(x) for x in le_s)
    top = max((i for i, c in enumerate(bins) if c), default=None)
    return {"n": len(lat_us), "neg": sum(1 for v in lat_us if v < 0), "bins": bins,
            "p50": bin_percentile(bins, labels, 50), "p95": bin_percentile(bins, labels, 95),
            "p99": bin_percentile(bins, labels, 99),
            "max_bin": None if top is None else (labels[top] if top < len(labels) else "inf")}


def load_ingest(path: Path) -> tuple[tuple[float, float], list[Decimal]]:
    """ingest_log.py 결과 JSON → (window, 경계). 경계는 float를 거치지 않게 Decimal로 읽는다."""
    with Path(path).open(encoding="utf-8") as f:
        doc = json.load(f, parse_float=Decimal)
    try:
        a, b = doc["window"]
        le_s = list(doc["latency"]["le_s"])
    except (KeyError, TypeError, ValueError):
        raise ValueError("ingest_log 결과에 window(두 값)와 latency.le_s가 있어야 한다") from None
    if not le_s:
        raise ValueError("ingest_log 결과의 latency.le_s가 비었다")
    return (float(a), float(b)), [x if isinstance(x, Decimal) else Decimal(str(x)) for x in le_s]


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
    ap.add_argument("--from", dest="t_from", type=float, help="구간 시작 epoch. 구간은 [from, to)")
    ap.add_argument("--to", dest="t_to", type=float, help="구간 끝 epoch")
    ap.add_argument("--ingest", type=Path,
                    help="ingest_log.py 결과 JSON. 그 window(구간 (시작, 끝])와 le_s(경계)로 칸별 수를 낸다. --from/--to와 같이 못 씀")
    ap.add_argument("--sampler-commits", type=int, default=2, help="샘플 1회당 샘플러 쿼리(커밋) 수")
    who = ap.add_mutually_exclusive_group()
    who.add_argument("--devices", type=Path, help="그 단계 발생기의 devices.csv(활성 복제 장비). 복제가 있으면 이것이나 --all-devices")
    who.add_argument("--all-devices", action="store_true", help="복제 장비를 거르지 않는다(앱과 같은 모집단)")
    args = ap.parse_args(argv)

    le_s = None
    if args.ingest is not None:
        if args.t_from is not None or args.t_to is not None:
            ap.error("--ingest와 --from/--to는 같이 쓰지 않는다(구간이 두 개가 된다)")
        try:
            (a, b), le_s = load_ingest(args.ingest)
        except ValueError as e:
            ap.error(str(e))
    elif args.t_from is None or args.t_to is None:
        ap.error("--from과 --to, 또는 --ingest를 준다")
    else:
        a, b = args.t_from, args.t_to
    rc = le_s is not None   # --ingest 경로는 (a, b]

    with (args.folder / "samples.csv").open(encoding="utf-8") as f:
        samples = parse_samples(f)
    if args.devices is not None:
        active: set[str] | None = load_active_ids(args.devices)
    elif any(is_replica(i) for i in samples) and not args.all_devices:
        ap.error("샘플에 복제 장비가 있다. --devices(그 단계 devices.csv)나 --all-devices(거르지 않음)를 준다")
    else:
        active = None
    stats = [s for s in _read_stats(args.folder / "stats.csv") if a <= s[0] < b]
    result = {
        "window": [a, b],
        "active_replicas": None if active is None else len(active),
        "latency_all": latency_stats(samples, a, b, active=active, right_closed=rc),
        "latency_real": latency_stats(samples, a, b, replica=False, right_closed=rc),
        "latency_replica": latency_stats(samples, a, b, replica=True, active=active, right_closed=rc),
        "trend": trend(samples, a, b, active=active),
        "real_max_gap": max_gap(samples, a, b),
        "commit_per_s": commit_rate(stats, args.sampler_commits),
        "updates_per_s": latency_stats(samples, a, b, active=active, right_closed=rc)["n"] / (b - a),
        # 아래는 #13에서 더한 항목. 위 항목과 값은 바꾸지 않는다
        "window_rule": "(from, to]" if rc else "[from, to)",
        "latency_unfiltered": latency_stats(samples, a, b, right_closed=rc),
    }
    if le_s is not None:
        result["latency_bins"] = {
            "le_s": [float(x) for x in le_s],
            "unfiltered": binned_stats(samples, a, b, le_s),
            "filtered": None if args.devices is None else binned_stats(samples, a, b, le_s, active=active),
        }
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
