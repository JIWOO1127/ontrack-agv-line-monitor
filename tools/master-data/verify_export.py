"""Verify a backend export with the existing openpyxl-based Excel parser.

Run after MasterDataExportApiTest:
    python tools/master-data/verify_export.py backend/build/test-exports/master-data.xlsx
"""

import json
import sys
from pathlib import Path

from openpyxl import load_workbook
from xlsx2json import convert


def verify(path: Path) -> None:
    source = Path(__file__).resolve().parents[2] / "docs/design/master-data"
    expected = {
        file.stem: json.loads(file.read_text(encoding="utf-8"))
        for file in source.glob("*.json")
    }
    order = [
        "zones", "nodes", "edges", "stations", "equipment", "tags", "agvs",
        "specs", "routing", "kits", "inventory_policy", "codes", "settings",
        "production_plan", "routes", "route_matrix",
    ]
    workbook = load_workbook(path, data_only=False)
    try:
        assert workbook.sheetnames == [expected[key]["sheet"] for key in order]
        for key in order:
            data = expected[key]
            sheet = workbook[data["sheet"]]
            columns = data["columns"]
            assert [cell.value for cell in sheet[1]] == columns, key
            assert sheet.max_row == len(data["rows"]) + 1, key
            for row_no, row in enumerate(data["rows"], start=2):
                for col_no, column in enumerate(columns, start=1):
                    value = row.get(column)
                    cell = sheet.cell(row_no, col_no)
                    assert cell.value == value, (key, row_no, column, cell.value, value)
                    if isinstance(value, str):
                        assert cell.data_type == "s", (key, row_no, column)
                    elif isinstance(value, (int, float)):
                        assert cell.data_type == "n", (key, row_no, column)
    finally:
        workbook.close()
    assert convert(path) == expected, "existing Excel parser round trip"
    print("PASS: 16 sheets, all headers/rows/cell types, existing Excel parser round trip")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
