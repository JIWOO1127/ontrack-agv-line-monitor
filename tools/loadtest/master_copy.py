"""부하 환경 전용 기준정보 사본 (T3-XXX). 실제 기준정보는 바꾸지 않는다.

원본 폴더를 통째로 복사하고 세 시트에만 행을 더한다(계획 §3 a·b, §5).
- zones.json: 부하 시험 구역 LT 1행. 라우팅에 넣지 않으므로 라인·셀이 아니다.
- equipment.json: 복제 설비(21대 + 라인 몫 7개) × (N−1). zone_id = LT라 backend 셀 설비 목록(cellEquipments)에 안 낀다.
- agvs.json: 복제 AGV 6대 × (N−1). agv_kind = 부품이라 정지 권고(차체 AGV만)에 안 낀다.
backend만 MASTER_DATA_DIR로 이 사본을 본다. FMS·시뮬레이터는 원본을 본다.

  python tools/loadtest/master_copy.py --scale 20 --out <저장소 밖 폴더>\\master-data-x20
"""

from __future__ import annotations

import argparse
import copy
import json
import shutil
import sys
from pathlib import Path

from loadgen import LINE_ZONES, MIN_UNIT, REAL_EQUIP_IDS, line_proxy_id, replica_id

LOAD_ZONE = "LT"
ZONE_TEMPLATE = "WH"            # 창고 구역 행을 본뜬다(셀·라인이 아님)
LINE_PROXY_TEMPLATE = "IN-EQ1"  # 라인 몫 설비 행은 컨베이어 행을 본뜬다
AGV_TEMPLATE_KIND = "부품"


def _read(folder: Path, sheet: str) -> dict:
    return json.loads((folder / f"{sheet}.json").read_text(encoding="utf-8"))


def _write(folder: Path, sheet: str, data: dict) -> None:
    (folder / f"{sheet}.json").write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def make_copy(src: Path, dst: Path, scale: int) -> dict:
    """src를 dst로 복사하고 복제 행을 더한다. dst가 이미 있으면 거부한다(덮어쓰지 않음)."""
    src, dst = Path(src).resolve(), Path(dst).resolve()
    if scale < 1:
        raise ValueError(f"배율은 1 이상: {scale}")
    if dst == src or src in dst.parents:
        raise ValueError(f"사본은 원본 폴더 밖에 만든다: {dst}")
    if dst.exists():
        raise FileExistsError(f"이미 있다(덮어쓰지 않음): {dst}")
    shutil.copytree(src, dst)

    zones = _read(dst, "zones")
    zone_row = copy.deepcopy(next(r for r in zones["rows"] if r["zone_id"] == ZONE_TEMPLATE))
    zone_row.update({"zone_id": LOAD_ZONE, "zone_name": "부하 시험 복제 장비", "note": "T3-XXX 부하 시험 전용 사본"})
    zones["rows"].append(zone_row)
    _write(dst, "zones", zones)

    equipment = _read(dst, "equipment")
    by_id = {r["equip_id"]: r for r in equipment["rows"]}
    agvs = _read(dst, "agvs")
    agv_rows = list(agvs["rows"])
    added_eq = added_agv = 0
    for unit in range(MIN_UNIT, scale + 1):
        for eq in REAL_EQUIP_IDS:
            row = copy.deepcopy(by_id[eq])
            row.update({"equip_id": replica_id(eq, unit), "zone_id": LOAD_ZONE})
            equipment["rows"].append(row)
            added_eq += 1
        for zone in LINE_ZONES:
            row = copy.deepcopy(by_id[LINE_PROXY_TEMPLATE])
            row.update({"equip_id": line_proxy_id(zone, unit), "zone_id": LOAD_ZONE,
                        "equip_name": f"라인 {zone} 상태 몫 (부하 시험)"})
            equipment["rows"].append(row)
            added_eq += 1
        for a in agv_rows:
            row = copy.deepcopy(a)
            row["agv_id"] = replica_id(a["agv_id"], unit)
            if row["agv_kind"] != AGV_TEMPLATE_KIND:   # 차체 AGV 복제는 부품으로 둔다(정지 권고 제외)
                parts = next(r for r in agv_rows if r["agv_kind"] == AGV_TEMPLATE_KIND)
                row.update({"agv_kind": AGV_TEMPLATE_KIND, "job": parts["job"],
                            "home_station": parts["home_station"], "charge_zone": parts["charge_zone"]})
            row["note"] = "T3-XXX 부하 시험 복제"
            agvs["rows"].append(row)
            added_agv += 1
    _write(dst, "equipment", equipment)
    _write(dst, "agvs", agvs)
    return {"scale": scale, "dst": str(dst), "equipment_added": added_eq, "agvs_added": added_agv}


def main(argv: list[str] | None = None) -> int:
    default_md = Path(__file__).resolve().parents[2] / "docs" / "design" / "master-data-loop"
    ap = argparse.ArgumentParser(description="부하 시험 전용 기준정보 사본")
    ap.add_argument("--scale", type=int, required=True)
    ap.add_argument("--src", type=Path, default=default_md)
    ap.add_argument("--out", type=Path, required=True, help="새로 만들 폴더(저장소 밖 권장)")
    args = ap.parse_args(argv)
    print(json.dumps(make_copy(args.src, args.out, args.scale), ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main())
