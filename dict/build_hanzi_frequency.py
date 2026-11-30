#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从随包拼音词库切出单字频次表，给手写候选按常用度重排用。

输出 `core/src/main/resources/hanzi_frequency.tsv.gz`，一行一个 `字<TAB>权重`；
一个字有多个读音时取权重最大的那条。
"""
import gzip
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCE = ROOT / "engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml"
TARGET = ROOT / "core/src/main/resources/hanzi_frequency.tsv.gz"


def main() -> int:
    if not SOURCE.is_file():
        print(f"找不到词库：{SOURCE}", file=sys.stderr)
        return 1
    best: dict[str, int] = {}
    with SOURCE.open(encoding="utf-8") as handle:
        for line in handle:
            if line.startswith("#") or "\t" not in line:
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3 or len(parts[0]) != 1:
                continue
            word, weight = parts[0], parts[2]
            try:
                value = int(weight)
            except ValueError:
                continue
            if value > best.get(word, 0):
                best[word] = value
    with gzip.open(TARGET, "wt", encoding="utf-8", compresslevel=9) as out:
        for word in sorted(best):
            out.write(f"{word}\t{best[word]}\n")
    print(f"{TARGET.relative_to(ROOT)}：{len(best)} 个字，"
          f"{TARGET.stat().st_size} 字节")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
