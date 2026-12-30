#!/usr/bin/env python3
"""Prepare an offline source artifact for canonical district codes."""

import argparse
import json
from pathlib import Path
import re

LOCALES = ("en", "ja", "zh-CN", "zh-TW", "zh-HK")
SOURCE_ROW = re.compile(
    r"^\s*\('([0-9]{5})','[0-9]{2}','([^']*)',(NULL|'[^']*'),(?:NULL|'[^']*'),(?:NULL|'[^']*'),'([^']*)',",
    re.MULTILINE,
)
MAX_BILLABLE_CHARACTERS = 20000


def source_rows(sql: str) -> list[dict[str, str]]:
    rows = []
    for match in SOURCE_ROW.finditer(sql):
        code, province, district, full_name = match.groups()
        name = province if district == "NULL" else district[1:-1]
        rows.append({"code": code, "sourceName": name, "sourceFullName": full_name})
    if len(rows) < 250 or len({row["code"] for row in rows}) != len(rows):
        raise ValueError("The canonical migration has missing or duplicate district codes")
    return rows


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("source_sql", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--translate", action="store_true", help="disabled: no shared free allowance")
    args = parser.parse_args()
    if args.translate:
        parser.error("Google translation blocked: no shared free allowance in this script")
    rows = source_rows(args.source_sql.read_text(encoding="utf-8"))
    # Province context disambiguates repeated names such as Jung-gu, Dong-gu and Seo-gu.
    distinct = list(dict.fromkeys(row["sourceFullName"] for row in rows))
    billable = sum(len(name) for name in distinct) * len(LOCALES)
    if billable > MAX_BILLABLE_CHARACTERS:
        raise ValueError(f"Translation budget exceeded: {billable} characters")
    print(json.dumps({"districts": len(rows), "distinctNames": len(distinct), "maxBillableCharacters": billable}))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps({"source": "region_sigungu_reference", "districts": rows}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
