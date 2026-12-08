"""눈금 맞추기 비교표 (#13). 단계마다 앱 히스토그램(ingest_log.py 결과)과 DB 방식(analyze.py --ingest 결과)을
나란히 놓고 판정 기준 1~4(계획 docs/plan/1-ingest-reliability.md "판정 기준")를 낸다.

판정은 "전체 장비" 모집단(앱과 같은 모집단, D21)으로 한다. "진짜 장비 + devices.csv" 값은 참고로만 낸다.

  python tools/loadtest/compare_latency.py --stage x1 <x1 ingest.json> <x1 analyze.json> \\
                                           --stage x10 <x10 ingest.json> <x10 analyze.json> [--json]
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

BOUNDARY_TOLERANCE = 1   # 기준 1: 구간 경계 오차 ±1 (판정 기준 원문)
P99_LIMIT_S = 1.0        # 기준 2: "p99 ≤ 1초"
MAX_LIMIT_S = 5.0        # 기준 2: "최대 < 5초(5초 위 칸이 0)"
PCTS = ("p50", "p95", "p99")
UNDECIDABLE = "판정 불가"


class CompareError(Exception):
    """두 결과를 나란히 놓을 수 없는 경우."""


def _bin_of(label, le_s: list[float]) -> int:
    """칸 백분위 값(칸 위 경계 또는 "inf") → 칸 번호."""
    return len(le_s) if label == "inf" else le_s.index(label)


def _le_limit(label, limit: float) -> bool:
    return label != "inf" and label <= limit


def _check_pair(ingest: dict, analyze: dict) -> None:
    if "latency_bins" not in analyze:
        raise CompareError("analyze 결과에 latency_bins가 없다. analyze.py를 --ingest로 다시 돌린다")
    if ingest["latency"]["le_s"] != analyze["latency_bins"]["le_s"]:
        raise CompareError("앱과 DB의 칸 경계(le_s)가 다르다")
    if list(ingest["window"]) != list(analyze["window"]):
        raise CompareError(f"앱과 DB의 구간(window)이 다르다: {ingest['window']} ≠ {analyze['window']}")


def _criteria(app: dict, db: dict, db_exact: dict, le_s: list[float]) -> dict:
    if app["n"] == 0 or db["n"] == 0:
        why = f"표본 0 (앱 {app['n']}, DB {db['n']})"
        return {k: {"result": UNDECIDABLE, "reason": why} for k in ("1", "2", "3", "4")}

    # 기준 1 포함 관계: 모든 칸에서 DB 수 ≤ 앱 수 (+1 허용)
    over = [{"bin": i, "le": le_s[i] if i < len(le_s) else "inf", "app": a, "db": d}
            for i, (a, d) in enumerate(zip(app["bins"], db["bins"])) if d > a + BOUNDARY_TOLERANCE]
    c1 = {"result": "실패" if over else "통과", "over": over}

    # 기준 2 판정 일치: p99 ≤ 1초, 최대 < 5초(5초 위 칸이 0). 5초 칸은 "5초 이하"라 정확히 5초는 통과로 잡힌다
    i5 = le_s.index(MAX_LIMIT_S)
    p99_ok = {"app": _le_limit(app["p99"], P99_LIMIT_S), "db": _le_limit(db["p99"], P99_LIMIT_S)}
    max_ok = {"app": sum(app["bins"][i5 + 1:]) == 0, "db": sum(db["bins"][i5 + 1:]) == 0}
    same = p99_ok["app"] == p99_ok["db"] and max_ok["app"] == max_ok["db"]
    c2 = {"result": "통과" if same else "실패", "p99_le_1s": p99_ok, "max_lt_5s": max_ok}

    # 기준 3 백분위 칸: 같은 칸 / 한 칸 차이 / 두 칸 이상 다름
    c3 = {}
    for p in PCTS:
        diff = abs(_bin_of(db[p], le_s) - _bin_of(app[p], le_s))
        c3[p] = {"app": app[p], "db": db[p], "diff_bins": diff,
                 "result": "같음" if diff == 0 else "한 칸 차이" if diff == 1 else "다름"}

    # 기준 4 기록만: 표본 비율, 누적 비율 차이 최대, DB 정확한 값 − 앱 칸 위 경계
    best = None
    ca = cd = 0
    for i in range(len(le_s)):
        ca += app["bins"][i]
        cd += db["bins"][i]
        diff = cd / db["n"] - ca / app["n"]
        if best is None or abs(diff) > abs(best["value"]):
            best = {"value": diff, "at_le": le_s[i]}
    exact_minus = {p: None if app[p] == "inf" or db_exact.get(p) is None else db_exact[p] - app[p] for p in PCTS}
    c4 = {"n_ratio": db["n"] / app["n"], "max_cum_diff": best, "exact_minus_app": exact_minus}
    return {"1": c1, "2": c2, "3": c3, "4": c4}


def compare_stage(name: str, ingest: dict, analyze: dict) -> dict:
    """한 단계의 비교. 두 결과의 경계·구간이 다르면 CompareError."""
    _check_pair(ingest, analyze)
    le_s = list(ingest["latency"]["le_s"])
    lat = ingest["latency"]
    app = {k: lat[k] for k in ("n", "neg", "bins", "p50", "p95", "p99", "max")}
    lb = analyze["latency_bins"]
    db = dict(lb["unfiltered"], exact=analyze["latency_unfiltered"])
    db_ref = None if lb["filtered"] is None else dict(lb["filtered"], exact=analyze["latency_all"])
    return {"stage": name, "window": list(ingest["window"]), "window_local": ingest.get("window_local"),
            "seconds": ingest.get("seconds"), "le_s": le_s, "app": app, "db": db, "db_ref": db_ref,
            "criteria": _criteria(app, db, db["exact"], le_s)}


# ---- 마크다운 ----

def _f(v, fmt: str = ".6g") -> str:
    if v is None:
        return "-"
    if isinstance(v, bool):
        return "예" if v else "아니오"
    if isinstance(v, (int, float)):
        return format(v, fmt)
    return str(v)


def _bin_label(i: int, le_s: list[float]) -> str:
    if i == 0:
        return f"{le_s[0]:g} 이하"
    if i == len(le_s):
        return f"{le_s[-1]:g} 초과"
    return f"({le_s[i - 1]:g}, {le_s[i]:g}]"


def _max_text(app_max) -> str:
    if app_max is None:
        return "-"
    return f"{_f(app_max['value'])} ({'정확' if app_max['exact'] else '칸'})"


def render_markdown(stages: list[dict]) -> str:
    out = ["# 눈금 맞추기 비교표", "",
           "판정 모집단: DB 전체 장비(앱과 같은 모집단). \"DB 참고\"는 진짜 장비 + devices.csv(판정에 쓰지 않음).",
           "칸 값은 그 칸의 위 경계(초)다. 정확한 값은 DB만 있다.", ""]
    for s in stages:
        app, db, ref, le = s["app"], s["db"], s["db_ref"], s["le_s"]
        rget = (lambda k: ref.get(k) if ref else None)
        out += [f"## {s['stage']}", ""]
        wl = s.get("window_local") or s["window"]
        out += [f"구간: {wl[0]} ~ {wl[1]} ({_f(s.get('seconds'))}초). 앱 (시작, 끝], DB (시작, 끝].", ""]
        out += ["| 항목 | 앱 | DB 전체 장비 | DB 참고 |", "| --- | --- | --- | --- |",
                f"| 표본 수 | {app['n']} | {db['n']} | {_f(rget('n'))} |",
                f"| 음수 지연 수 | {app['neg']} | {db['neg']} | {_f(rget('neg'))} |"]
        for p in PCTS:
            out.append(f"| {p} 칸 | {_f(app[p])} | {_f(db[p])} | {_f(rget(p))} |")
        out.append(f"| 최대 | {_max_text(app['max'])} | {_f(db['exact']['max'])} (정확), 칸 {_f(db['max_bin'])} "
                   f"| {_f(ref['exact']['max']) if ref else '-'} |")
        for p in PCTS:
            out.append(f"| {p} 정확 | - | {_f(db['exact'][p])} | {_f(ref['exact'][p]) if ref else '-'} |")
        out += ["", "칸별 수 (어느 쪽이든 0이 아닌 칸만):", "",
                "| 칸(초) | 앱 | DB 전체 장비 | DB − 앱 | DB 참고 |", "| --- | --- | --- | --- | --- |"]
        for i, (a, d) in enumerate(zip(app["bins"], db["bins"])):
            r = ref["bins"][i] if ref else None
            if a or d or r:
                out.append(f"| {_bin_label(i, le)} | {a} | {d} | {d - a} | {_f(r)} |")
        c = s["criteria"]
        out += ["", "| 판정 | 결과 | 근거 |", "| --- | --- | --- |"]
        if c["1"]["result"] == UNDECIDABLE:
            for k in ("1", "2", "3", "4"):
                out.append(f"| 기준 {k} | {UNDECIDABLE} | {c[k]['reason']} |")
        else:
            over = ", ".join(f"{_bin_label(o['bin'], le)} 앱 {o['app']} DB {o['db']}" for o in c["1"]["over"])
            out.append(f"| 기준 1 포함 관계 | {c['1']['result']} | "
                       f"{'넘은 칸: ' + over if over else f'모든 칸 DB ≤ 앱 + {BOUNDARY_TOLERANCE}'} |")
            p99, mx = c["2"]["p99_le_1s"], c["2"]["max_lt_5s"]
            out.append(f"| 기준 2 판정 일치 | {c['2']['result']} | p99 ≤ 1초: 앱 {_f(p99['app'])}, DB {_f(p99['db'])}."
                       f" 최대 < 5초: 앱 {_f(mx['app'])}, DB {_f(mx['db'])} |")
            for p in PCTS:
                x = c["3"][p]
                out.append(f"| 기준 3 {p} | {x['result']} | 앱 {_f(x['app'])}, DB {_f(x['db'])}, {x['diff_bins']}칸 차이 |")
            c4 = c["4"]
            em = ", ".join(f"{p} {_f(c4['exact_minus_app'][p], '+.6g')}" for p in PCTS)
            out.append(f"| 기준 4 (기록) | - | DB n / 앱 n = {c4['n_ratio']:.4f}. 누적 비율 차이 최대 "
                       f"{c4['max_cum_diff']['value']:+.4f} ({c4['max_cum_diff']['at_le']:g}초 경계). "
                       f"DB 정확 − 앱 칸(초): {em} |")
        out.append("")
    return "\n".join(out)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="눈금 맞추기 비교표(앱 히스토그램 vs DB 방식)")
    ap.add_argument("--stage", nargs=3, action="append", metavar=("NAME", "INGEST_JSON", "ANALYZE_JSON"),
                    required=True, help="단계 이름, ingest_log.py 결과, analyze.py --ingest 결과. 여러 번 준다")
    ap.add_argument("--json", action="store_true", help="마크다운 대신 JSON")
    args = ap.parse_args(argv)
    try:
        stages = []
        for name, ingest_path, analyze_path in args.stage:
            with Path(ingest_path).open(encoding="utf-8") as f:
                ingest = json.load(f)
            with Path(analyze_path).open(encoding="utf-8") as f:
                analyze = json.load(f)
            stages.append(compare_stage(name, ingest, analyze))
    except (CompareError, OSError, ValueError, KeyError) as e:
        print(f"오류: {e}", file=sys.stderr)
        return 1
    print(json.dumps(stages, ensure_ascii=False, indent=2) if args.json else render_markdown(stages))
    return 0


if __name__ == "__main__":
    sys.exit(main())
