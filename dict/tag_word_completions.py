#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""给连续表加「补词 / 接词」标记：`上下文<TAB>后继词<TAB>概率<TAB>补词?`。

**结论：没启用。** 2026-11 在留出集上量过，加了掩码 top3 反而掉 1.0–1.6 个点——
我们的表是拿**语料里 jieba 切好的相邻词对**统计的，相邻词对本来就不「补上一个词」，
需要掩码的行只有 2.8%，其中大半还是上下文碎片造成的假阳性。脚本留着做记录。

上屏的是一个整词时，联想只该接**下一个词**；把上一个词补长（`一` + `开始` → 「一开始」）
那一类要滤掉，否则打完「一」就冒出「开始」。判定照 CyIME 的做法：拿词库看
`上下文末字 + 候选` 是不是一个更长的词，而且那个词比候选自己单独用更常见——
光看「在词库里」会误伤 `一丁点` + `的`（「点的」是词）这种助词接续。

用法：
  python3 dict/tag_word_completions.py --ratio 3
"""

from __future__ import annotations

import argparse
import gzip
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TABLE = ROOT / "core" / "src" / "main" / "resources" / "assoc_cont.tsv.gz"
DICT_FILE = ROOT / "dict" / "zheguang_pinyin.dict.yaml"
OUTPUT = Path("/tmp/assoc_cont.tagged.tsv.gz")

MAX_COMPOUND = 6


def load_words() -> dict[str, int]:
    """读词库：`词<TAB>音节<TAB>词频`，同词保留最大词频。"""
    words: dict[str, int] = {}
    started = False
    with DICT_FILE.open(encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not started:
                if line.strip() == "...":
                    started = True
                continue
            if not line or line.startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 3:
                continue
            try:
                freq = int(fields[2])
            except ValueError:
                continue
            if words.get(fields[0], -1) < freq:
                words[fields[0]] = freq
    return words


def is_completion(words: dict[str, int], context: str, word: str, ratio: float) -> bool:
    """`word` 是不是把上一个词补长（而不是接下一个词）。"""
    compound = context[-1] + word
    if len(compound) > MAX_COMPOUND:
        return False
    freq = words.get(compound, 0)
    if freq <= 0:
        return False
    if ratio <= 0:
        return True
    # 这个组合得比候选自己单独用更常见，才算「粘成词」；否则多半是助词接续
    return freq >= ratio * words.get(word, 0)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--table", type=Path, default=TABLE)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--ratio", type=float, default=0.0, help="组合词频要比候选自己的词频高多少倍，0 表示只看在不在词库")
    args = parser.parse_args()

    words = load_words()
    rows = 0
    marked = 0
    lines: list[str] = []
    with gzip.open(args.table, "rt", encoding="utf-8") as handle:
        for line in handle:
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 3:
                continue
            context, word, probability = fields[0], fields[1], fields[2]
            hit = is_completion(words, context, word, args.ratio)
            rows += 1
            if hit:
                marked += 1
            lines.append(f"{context}\t{word}\t{probability}\t{1 if hit else 0}")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(args.output, "wt", encoding="utf-8", compresslevel=9) as handle:
        handle.write("\n".join(lines) + "\n")
    print(
        f"{args.output}: 标记 {marked} / {rows} = {marked / rows * 100:.1f}%，"
        f"{args.output.stat().st_size / 1024:.0f}KB gzip（ratio={args.ratio}）"
    )


if __name__ == "__main__":
    main()
