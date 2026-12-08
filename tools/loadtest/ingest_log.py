"""요약 로그(ingest_stats) 단계별 읽기 (#11). backend 로그에서 요약 줄을 읽어 단계 값(끝 줄 − 시작 줄)을 낸다.

형식: docs/measure/ingest-stats-log.md. 요약 줄 값은 앱 시작 뒤 누적이라 단계 값은 두 줄의 차이로 구한다.
고른 두 줄의 시각(window)은 DB 방식(analyze.py) 구간으로 그대로 쓴다(계획 "눈금 맞추기 측정").

  python tools/loadtest/ingest_log.py <backend 로그> --from <epoch> --to <epoch>
"""

from __future__ import annotations

import argparse
import bisect
import json
import re
import sys
from dataclasses import dataclass, field
from datetime import datetime
from decimal import Decimal, InvalidOperation
from pathlib import Path
from typing import Iterable, Sequence

KINDS = ("state", "event")
RESULTS = ("ok", "dup", "stale", "rej", "fail")
FAIL_KINDS = ("transient", "nontransient", "other")
REQUIRED = tuple(f"{r}_{k}" for k in KINDS for r in ("recv",) + RESULTS) + tuple(f"fail_{f}" for f in FAIL_KINDS) \
    + ("period_s", "lat_n", "lat_neg", "lat_max_s", "lat_le_s", "lat_b")
_REJ_REASON = re.compile(r"^rej_[A-Z][A-Z_]*$")
_SUMMARY = re.compile(r"(?:^|\s)ingest_stats\s+(.*)$")
IN_FLIGHT_TOLERANCE = 1   # 콜백 스레드 1개라 줄마다 처리 중인 메시지는 최대 1건(ingest-stats-log.md §3)


class IngestLogError(Exception):
    """계산을 믿을 수 없어 멈춰야 하는 경우."""


@dataclass(frozen=True)
class StatsLine:
    lineno: int
    epoch: float
    body: str                   # "ingest_stats " 뒤 전부. 같은 줄인지 볼 때 쓴다
    period_s: float
    counts: dict[str, int]      # 누적 정수 값(recv_*, ok_*, …, rej_<이유>, lat_n, lat_neg)
    le_s: tuple[float, ...]
    bins: tuple[int, ...]
    lat_max_s: float | None
    broker_dropped: int | None
    broker_dropped_inc: int | None


@dataclass
class ParsedLog:
    lines: list[StatsLine]
    broken: list[dict] = field(default_factory=list)   # {"line": 줄 번호, "reason": 이유}
    duplicates: int = 0


class _Broken(ValueError):
    pass


def _number_or_none(v: str, cast):
    return None if v == "-" else cast(v)


def _parse_line(lineno: int, line: str) -> StatsLine | None:
    """요약 줄이 아니면 None. 요약 줄인데 읽을 수 없으면 _Broken."""
    m = _SUMMARY.search(line)
    if not m:
        return None
    head = line[:m.start()].strip()
    body = m.group(1).strip()
    try:
        epoch = datetime.fromisoformat(head.split()[0]).timestamp() if head else None
    except ValueError:
        epoch = None
    if epoch is None:
        raise _Broken("줄 앞에 시각이 없다")
    kv: dict[str, str] = {}
    for tok in body.split():
        k, sep, v = tok.partition("=")
        if not sep or not v:
            raise _Broken(f"key=value가 아니다: {tok[:40]}")
        kv[k] = v
    missing = [k for k in REQUIRED if k not in kv]
    if missing:
        raise _Broken(f"키 없음: {','.join(missing[:5])}")
    try:
        counts = {k: int(v) for k, v in kv.items()
                  if k in REQUIRED and k not in ("period_s", "lat_max_s", "lat_le_s", "lat_b") or _REJ_REASON.match(k)}
        le_s = tuple(float(x) for x in kv["lat_le_s"].split(","))
        bins = tuple(int(x) for x in kv["lat_b"].split(","))
        lat_max = _number_or_none(kv["lat_max_s"], float)
        dropped = _number_or_none(kv["broker_dropped"], int) if "broker_dropped" in kv else None
        dropped_inc = int(kv["broker_dropped_inc"]) if "broker_dropped_inc" in kv else None
        period = float(kv["period_s"])
    except ValueError as e:
        raise _Broken(f"숫자가 아니다: {e}") from None
    if len(bins) != len(le_s) + 1:
        raise _Broken(f"lat_b 칸 수 {len(bins)} ≠ 경계 수 {len(le_s)} + 1")
    if any(b <= a for a, b in zip(le_s, le_s[1:])):
        raise _Broken("lat_le_s가 커지는 순서가 아니다")
    return StatsLine(lineno, epoch, body, period, counts, le_s, bins, lat_max, dropped, dropped_inc)


def _monotonic_values(s: StatsLine) -> dict[str, float]:
    """줄면 안 되는 누적 값. broker_dropped는 브로커 값이라 뺀다(브로커 재시작 때 준다)."""
    vals: dict[str, float] = dict(s.counts)
    vals.update({f"lat_b[{i}]": c for i, c in enumerate(s.bins)})
    vals["lat_max_s"] = -1.0 if s.lat_max_s is None else s.lat_max_s
    if s.broker_dropped_inc is not None:
        vals["broker_dropped_inc"] = s.broker_dropped_inc
    return vals


def parse_log(lines: Iterable[str]) -> ParsedLog:
    """로그 줄 → 시간 순서의 요약 줄. 깨진 줄은 건너뛰고 적는다. 믿을 수 없으면 IngestLogError."""
    out: list[StatsLine] = []
    broken: list[dict] = []
    by_time: dict[float, StatsLine] = {}
    dup = 0
    for no, raw in enumerate(lines, start=1):
        try:
            s = _parse_line(no, raw.rstrip("\r\n"))
        except _Broken as e:
            broken.append({"line": no, "reason": str(e)})
            continue
        if s is None:
            continue
        prev = by_time.get(s.epoch)
        if prev is not None:
            if prev.body != s.body:
                raise IngestLogError(f"같은 시각에 내용이 다른 요약 줄이 있다: 줄 {prev.lineno}, {no}")
            dup += 1
            continue
        by_time[s.epoch] = s
        out.append(s)
    if not out:
        raise IngestLogError("요약 줄 없음")
    out.sort(key=lambda s: s.epoch)
    return ParsedLog(out, broken, dup)


def _check_continuous(lines: list[StatsLine]) -> None:
    """고른 구간 안의 줄이 한 실행에서 나왔는지 본다(#13). 구간 밖의 재시작은 보지 않는다.

    한 로그 파일에 실행이 두 번 들어 있을 수 있다(측정 날 backend를 다시 켬). 구간이 재시작에 걸치면 멈춘다.
    """
    first = lines[0]
    for s in lines[1:]:
        if s.le_s != first.le_s:
            raise IngestLogError(f"lat_le_s가 줄마다 다르다: 줄 {first.lineno}, {s.lineno}")
    for a, b in zip(lines, lines[1:]):
        va, vb = _monotonic_values(a), _monotonic_values(b)
        for k, v in va.items():
            if k in vb and vb[k] < v:
                raise IngestLogError(f"누적 값이 줄었다(앱 재시작으로 봄): {k} {v} → {vb[k]}, 줄 {a.lineno} → {b.lineno}")


def to_ns(x: str | Decimal | int) -> int:
    """경계·값 → 나노초 정수. Java LatencyHistogram이 BigDecimal(문자열).movePointRight(9)로 하는 것과 같다.

    float는 받지 않는다. "0.07"이 float를 거치면 0.07000000000000000666…이 되어 경계 비교가 틀릴 수 있다.
    """
    if isinstance(x, (float, bool)) or not isinstance(x, (str, Decimal, int)):
        raise TypeError(f"문자열·Decimal·int만 받는다: {x!r}")
    try:
        ns = Decimal(x).scaleb(9)
    except InvalidOperation:
        raise ValueError(f"숫자가 아니다: {x!r}") from None
    if ns != ns.to_integral_value():
        raise ValueError(f"나노초로 나누어떨어지지 않는다: {x!r}")
    return int(ns)


def bounds_ns(le_s: Sequence[str | Decimal | int]) -> list[int]:
    """경계 목록 → 나노초 정수 목록. 비었거나 커지는 순서가 아니면 ValueError."""
    out = [to_ns(x) for x in le_s]
    if not out:
        raise ValueError("경계가 없다")
    if any(b <= a for a, b in zip(out, out[1:])):
        raise ValueError("경계가 커지는 순서가 아니다")
    return out


def bin_index(value_ns: int, bounds: Sequence[int]) -> int:
    """값 이상인 첫 경계의 칸 = (아래, 위] 칸. 음수는 0번 칸, 마지막 경계보다 크면 넘침 칸(len(bounds)).

    Java LatencyHistogram.bucketOf(Arrays.binarySearch)와 같은 결과. 정수끼리만 비교한다.
    """
    if isinstance(value_ns, bool) or not isinstance(value_ns, int):
        raise TypeError(f"나노초 정수만 받는다: {value_ns!r}")
    if not bounds:
        raise ValueError("경계가 없다")
    return bisect.bisect_left(bounds, value_ns)


def count_bins(values_ns: Iterable[int], bounds: Sequence[int]) -> list[int]:
    """값(나노초 정수)들을 칸별로 센다. 칸 수 = 경계 수 + 1(넘침 칸)."""
    out = [0] * (len(bounds) + 1)
    for v in values_ns:
        out[bin_index(v, bounds)] += 1
    return out


def bin_percentile(bins: Iterable[int], le_s: tuple[float, ...], p: int) -> float | str | None:
    """nearest-rank 순위 표본이 든 칸의 위 경계. 앱(LatencyHistogram.percentile)과 같은 정수 올림 순위."""
    bins = list(bins)
    n = sum(bins)
    if n == 0:
        return None
    rank = max(1, (p * n + 99) // 100)
    cum = 0
    for i, c in enumerate(bins):
        cum += c
        if cum >= rank:
            return le_s[i] if i < len(le_s) else "inf"
    return "inf"   # 닿지 않음(cum 끝 = n ≥ rank)


def _status(residual: int, tolerance: int) -> dict:
    if residual == 0:
        st = "일치"
    elif abs(residual) <= tolerance:
        st = "허용"
    else:
        st = "불일치"
    return {"residual": residual, "status": st}


def _residuals(c: dict[str, int], bins_sum: int) -> dict[str, int]:
    """검산식 좌변 − 우변 (ingest-stats-log.md §3)."""
    r = {k: c[f"recv_{k}"] - sum(c[f"{x}_{k}"] for x in RESULTS) for k in KINDS}
    reasons = sum(v for k, v in c.items() if _REJ_REASON.match(k))
    r["rej"] = c["rej_state"] + c["rej_event"] - reasons
    r["fail"] = c["fail_state"] + c["fail_event"] - sum(c[f"fail_{f}"] for f in FAIL_KINDS)
    r["lat_n"] = c["lat_n"] - bins_sum
    return r


def _checks(r: dict[str, int]) -> dict:
    # lat_n = lat_b 합은 실행 중에도 항상 맞는다(§3). 나머지는 처리 중인 수만큼 어긋날 수 있다
    return {k: _status(v, 0 if k == "lat_n" else IN_FLIGHT_TOLERANCE) for k, v in r.items()}


def stage(parsed: ParsedLog, t_from: float, t_to: float, gap_factor: float = 1.5) -> dict:
    """[t_from, t_to] 안의 첫 요약 줄과 마지막 요약 줄로 단계 값을 낸다."""
    inside = [s for s in parsed.lines if t_from <= s.epoch <= t_to]
    if len(inside) < 2:
        raise IngestLogError(f"구간 안 요약 줄이 2줄보다 적다({len(inside)}줄): {t_from} ~ {t_to}")
    _check_continuous(inside)
    a, b = inside[0], inside[-1]
    seconds = b.epoch - a.epoch
    d = {k: b.counts[k] - a.counts.get(k, 0) for k in b.counts}
    bins = [y - x for x, y in zip(a.bins, b.bins)]

    gaps = [{"from": x.epoch, "to": y.epoch, "gap_s": round(y.epoch - x.epoch, 3)}
            for x, y in zip(inside, inside[1:]) if y.epoch - x.epoch > x.period_s * gap_factor]

    if b.lat_max_s is not None and (a.lat_max_s is None or b.lat_max_s > a.lat_max_s):
        lat_max = {"value": b.lat_max_s, "exact": True}          # 단계 안에서 누적 최대가 늘었다
    else:
        top = max((i for i, c in enumerate(bins) if c > 0), default=None)
        lat_max = None if top is None else {
            "value": b.le_s[top] if top < len(b.le_s) else "inf", "exact": False}

    def per_s(key: str) -> float | None:
        return d[key] / seconds if seconds > 0 else None

    def kst(t: float) -> str:
        return datetime.fromtimestamp(t).astimezone().isoformat(timespec="milliseconds")

    broker_inc = None
    if a.broker_dropped_inc is not None and b.broker_dropped_inc is not None:
        broker_inc = b.broker_dropped_inc - a.broker_dropped_inc
    return {
        "window": [a.epoch, b.epoch],
        "window_local": [kst(a.epoch), kst(b.epoch)],
        "seconds": seconds,
        "lines_in_window": len(inside),
        "period_s": b.period_s,
        "gaps": gaps,
        "broken_lines": parsed.broken,
        "duplicate_lines": parsed.duplicates,
        "counts": {k: {r: d[f"{r}_{k}"] for r in ("recv",) + RESULTS} for k in KINDS},
        "per_s": {f"{r}_{k}": per_s(f"{r}_{k}") for k in KINDS for r in ("recv", "ok")},
        "rej_reasons": {k[4:]: v for k, v in d.items() if _REJ_REASON.match(k)},
        "fail_kinds": {f: d[f"fail_{f}"] for f in FAIL_KINDS},
        "checks": {
            "start": _checks(_residuals(a.counts, sum(a.bins))),
            "end": _checks(_residuals(b.counts, sum(b.bins))),
            "diff": _checks(_residuals(d, sum(bins))),
        },
        "latency": {
            "n": d["lat_n"], "neg": d["lat_neg"], "le_s": list(b.le_s), "bins": bins,
            "p50": bin_percentile(bins, b.le_s, 50), "p95": bin_percentile(bins, b.le_s, 95),
            "p99": bin_percentile(bins, b.le_s, 99), "max": lat_max,
        },
        "broker": {"dropped_start": a.broker_dropped, "dropped_end": b.broker_dropped, "dropped_inc": broker_inc},
    }


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="요약 로그(ingest_stats) 단계별 값")
    ap.add_argument("log", type=Path, help="backend 로그 파일")
    ap.add_argument("--from", dest="t_from", type=float, required=True, help="단계 시작 epoch")
    ap.add_argument("--to", dest="t_to", type=float, required=True, help="단계 끝 epoch")
    ap.add_argument("--gap-factor", type=float, default=1.5,
                    help="줄 간격이 period_s × 이 값을 넘으면 표시(정한 기본값, 측정값 아님)")
    args = ap.parse_args(argv)
    try:
        # 한글 줄이 다른 인코딩이어도 요약 줄(영문·숫자)만 읽으면 되므로 바꿔 읽는다
        with args.log.open(encoding="utf-8", errors="replace") as f:
            result = stage(parse_log(f), args.t_from, args.t_to, args.gap_factor)
    except IngestLogError as e:
        print(f"오류: {e}", file=sys.stderr)
        return 1
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
