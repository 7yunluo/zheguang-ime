#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""把 build_predict.py --emit-tsv 的词对表裁成「每个前缀 top-3」的联想表。

用法：
  python3 dict/build_assoc.py --tsv /tmp/predict-new.tsv

产物是 `core/src/main/resources/assoc_zh.tsv.gz`，每行 `前缀<TAB>后继1<TAB>后继2<TAB>后继3`。
查询端只按最后 1–4 个字查（`core/AssociationTable.kt`），所以前缀统一裁到 4 个字。
"""

from __future__ import annotations

import argparse
import collections
import gzip
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "core" / "src" / "main" / "resources" / "assoc_zh.tsv.gz"

MAX_HEAD = 4


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--tsv", type=Path, required=True)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--min-score", type=int, default=1)
    args = parser.parse_args()

    rows: dict[str, dict[str, int]] = collections.defaultdict(dict)
    with args.tsv.open(encoding="utf-8") as handle:
        header = handle.readline().rstrip("\n").split("\t")
        score_index = header.index("score")
        for line in handle:
            fields = line.rstrip("\n").split("\t")
            if len(fields) <= score_index:
                continue
            try:
                score = int(fields[score_index])
            except ValueError:
                continue
            if score < args.min_score:
                continue
            head = fields[0][-MAX_HEAD:]
            tail = fields[1]
            if not head or not tail:
                continue
            # 同一个后缀键可能由不同长度的前缀合并而来，同一后继取最高分
            if score > rows[head].get(tail, 0):
                rows[head][tail] = score

    lines: list[str] = []
    for head, items in rows.items():
        best = sorted(items.items(), key=lambda item: (-item[1], item[0]))[:3]
        lines.append(head + "\t" + "\t".join(word for word, _ in best))
    text = "\n".join(lines) + "\n"
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(args.output, "wt", encoding="utf-8", compresslevel=9) as handle:
        handle.write(text)
    print(f"{args.output}: {len(lines)} 个前缀，{len(text.encode()) / 1048576:.1f}MB 原始，"
          f"{args.output.stat().st_size / 1024:.0f}KB gzip")


if __name__ == "__main__":
    main()
