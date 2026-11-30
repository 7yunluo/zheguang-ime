#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""对比字符上下文联想表与词对联想表在 LCCC 留出集上的 top1/top3。

用法：
  python3 dict/eval_char_assoc.py --start 300000 --end 305000
"""

from __future__ import annotations

import argparse
import gzip
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CORPUS = Path("/tmp/zheguang-predict/lccc_base_train.jsonl.gz")
CHAR_TABLE = ROOT / "core" / "src" / "main" / "resources" / "assoc_char.tsv.gz"
WORD_TABLE = ROOT / "core" / "src" / "main" / "resources" / "assoc_zh.tsv.gz"
DICT = ROOT / "dict" / "zheguang_pinyin.dict.yaml"


def load_table(path: Path) -> dict[str, list[str]]:
    table: dict[str, list[str]] = {}
    with gzip.open(path, "rt", encoding="utf-8") as handle:
        for line in handle:
            fields = line.rstrip("\n").split("\t")
            if len(fields) >= 2:
                table[fields[0]] = fields[1:]
    return table


def load_words() -> set[str]:
    words: set[str] = set()
    body = False
    with DICT.open(encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not body:
                if line.strip() == "...":
                    body = True
                continue
            if line and not line.startswith("#"):
                fields = line.split("\t")
                if len(fields) >= 2:
                    words.add(fields[0])
    return words


def build_probes(start: int, end: int, words: set[str]) -> list[tuple[str, str, str]]:
    """返回 (4 字上下文, 上一个词, 期望词)。"""
    import jieba
    jieba.setLogLevel(60)
    probes: list[tuple[str, str, str]] = []
    with gzip.open(CORPUS, "rt", encoding="utf-8", errors="ignore") as handle:
        for index, line in enumerate(handle):
            if index < start:
                continue
            if index >= end:
                break
            try:
                dialog = json.loads(line)
            except ValueError:
                continue
            for utterance in dialog:
                text = "".join(utterance.split())
                tokens = jieba.lcut(text)
                previous = ""
                last_word = ""
                for token in tokens:
                    if token and all("一" <= ch <= "鿿" for ch in token) and token in words:
                        if previous:
                            probes.append((previous[-4:], last_word, token))
                        last_word = token
                    previous = (previous + token)[-8:]
    return probes


def rank(table: dict[str, list[str]], context: str, fallback: str, expected: str) -> int:
    for length in range(min(4, len(context)), 0, -1):
        tails = table.get(context[-length:])
        if not tails:
            continue
        return tails.index(expected) + 1 if expected in tails else -1
    for length in range(min(4, len(fallback)), 0, -1):
        tails = table.get(fallback[-length:])
        if not tails:
            continue
        return tails.index(expected) + 1 if expected in tails else -1
    return -1


def summarize(ranks: list[int]) -> dict[str, float]:
    total = len(ranks) or 1
    return {
        "n": len(ranks),
        "top1": sum(1 for r in ranks if r == 1) / total,
        "top3": sum(1 for r in ranks if 1 <= r <= 3) / total,
        "miss": sum(1 for r in ranks if r < 0) / total,
        "covered": sum(1 for r in ranks if r > 0) / total,
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--start", type=int, required=True)
    parser.add_argument("--end", type=int, default=None)
    args = parser.parse_args()
    end = args.end if args.end is not None else 10**9
    words = load_words()
    probes = build_probes(args.start, end, words)
    char_table = load_table(CHAR_TABLE)
    word_table = load_table(WORD_TABLE)
    char_ranks = [rank(char_table, context, last_word, expected) for context, last_word, expected in probes]
    word_ranks = [rank(word_table, last_word, last_word, expected) for _, last_word, expected in probes]
    # 合并：字符表优先，字符表没有的再用词表
    merged_ranks = []
    for (context, last_word, expected), char_rank in zip(probes, char_ranks):
        if char_rank > 0:
            merged_ranks.append(char_rank)
        else:
            merged_ranks.append(rank(word_table, last_word, last_word, expected))
    print(f"探测 {len(probes)} 条")
    for name, ranks in (("字符表", char_ranks), ("词表", word_ranks), ("合并", merged_ranks)):
        s = summarize(ranks)
        print(f"{name:<6} top1={s['top1']:.1%} top3={s['top3']:.1%} miss={s['miss']:.1%} covered={s['covered']:.1%}")


if __name__ == "__main__":
    main()
