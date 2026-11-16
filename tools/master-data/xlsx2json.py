"""기준정보 시트(.xlsx)를 시트마다 JSON 파일로 바꾼다.

사용법
  pip install -r tools/master-data/requirements.txt
  python tools/master-data/xlsx2json.py 내려받은파일.xlsx            # docs/design/master-data/ 에 씀
  python tools/master-data/xlsx2json.py 내려받은파일.xlsx --check    # 쓰지 않고 바뀌는 파일만 알려 줌

규칙
- 시트 첫 줄이 열 이름이다. 빈 줄은 건너뛴다.
- 정수인 숫자(1.0)는 정수(1)로, 날짜·시각은 ISO 문자열로 바꾼다.
- 아래 SHEETS 표에 없는 시트가 있으면 멈춘다(새 시트는 표에 이름을 더한다).
- 문자열 안의 상용 제품명은 PUBLIC_NAMES 표대로 일반 명칭으로 바꾼다(AGENTS.md §11).
  시트 원본은 그대로 두고, 저장소에 들어가는 JSON만 바꾼다.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import sys
from pathlib import Path

OUT_DIR = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data"

# 시트 이름 → 파일 이름. None이면 JSON으로 만들지 않는다.
SHEETS = {
    "개요": None,
    "구역": "zones",
    "스테이션": "stations",
    "운반 구간": "routes",
    "설비": "equipment",
    "태그": "tags",
    "AGV": "agvs",
    "사양": "specs",
    "라우팅": "routing",
    "키트": "kits",
    "재고 기준": "inventory_policy",
    "공통 코드": "codes",
    "운영 기준": "settings",
    "투입 계획": "production_plan",
    "노드": "nodes",
    "간선": "edges",
    "구간 거리표": "route_matrix",
}

# 시트 원문 → 저장소에 쓰는 일반 명칭 (AGENTS.md §11). 위에서부터 차례로 바꾼다.
PUBLIC_NAMES = [
    ("SMWP", "작업자 HMI"),
    ("인버터 LS SV008iG5A", "인버터"),
    ("PLC (Q03UDECPU)", "PLC"),
]


def public_text(text: str) -> str:
    for original, generic in PUBLIC_NAMES:
        text = text.replace(original, generic)
    return text


def clean(value):
    if isinstance(value, float) and value.is_integer():
        return int(value)
    if isinstance(value, dt.datetime):
        return value.isoformat()
    if isinstance(value, (dt.date, dt.time)):
        return value.isoformat()
    if isinstance(value, str):
        value = public_text(value.strip())
        return value if value else None
    return value


def sheet_rows(ws) -> tuple[list[str], list[dict]]:
    rows = ws.iter_rows(values_only=True)
    try:
        header = next(rows)
    except StopIteration:
        return [], []
    columns = [str(h).strip() for h in header if h is not None and str(h).strip()]
    width = len(columns)
    records = []
    for raw in rows:
        values = [clean(v) for v in list(raw)[:width]]
        values += [None] * (width - len(values))
        if all(v is None for v in values):
            continue
        records.append(dict(zip(columns, values)))
    return columns, records


def convert(xlsx: Path) -> dict[str, dict]:
    try:
        from openpyxl import load_workbook
    except ImportError:
        raise SystemExit("openpyxl이 없습니다. 먼저 실행: pip install -r tools/master-data/requirements.txt")
    # read_only 모드는 파일을 열어 둔 채로 읽는다. 닫지 않으면 Windows에서 파일이 잠긴다.
    wb = load_workbook(xlsx, data_only=True, read_only=True)  # data_only: 수식은 계산된 값으로
    try:
        unknown = [name for name in wb.sheetnames if name not in SHEETS]
        if unknown:
            raise SystemExit(f"모르는 시트: {', '.join(unknown)}. tools/master-data/xlsx2json.py 의 SHEETS 표에 더하세요")
        out = {}
        for name in wb.sheetnames:
            file = SHEETS[name]
            if file is None:
                continue
            columns, records = sheet_rows(wb[name])
            out[file] = {"sheet": name, "columns": columns, "rows": records}
    finally:
        wb.close()
    missing = [n for n, f in SHEETS.items() if f and f not in out]
    if missing:
        raise SystemExit(f"시트가 없습니다: {', '.join(missing)}")
    return out


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description="기준정보 .xlsx → docs/design/master-data/*.json")
    p.add_argument("xlsx", type=Path)
    p.add_argument("--out", type=Path, default=OUT_DIR)
    p.add_argument("--check", action="store_true", help="쓰지 않고 바뀌는 파일만 출력")
    args = p.parse_args(argv)
    data = convert(args.xlsx)
    changed = []
    for file, body in data.items():
        text = json.dumps(body, ensure_ascii=False, indent=2) + "\n"
        path = args.out / f"{file}.json"
        if not path.exists() or path.read_text(encoding="utf-8") != text:
            changed.append(f"{file}.json ({len(body['rows'])}행)")
            if not args.check:
                args.out.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding="utf-8", newline="\n")
    print(("바뀔 파일: " if args.check else "바뀐 파일: ") + (", ".join(changed) if changed else "없음"))
    return 1 if args.check and changed else 0


if __name__ == "__main__":
    sys.exit(main())
