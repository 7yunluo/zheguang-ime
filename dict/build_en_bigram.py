#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成英文联想用的 en_bigram.bin：词频表里的每个词 → 语料里它后面最常接的几个词。

语料是 Tatoeba 的英文句子（CC BY 2.0 FR，约 200 万句 / 1576 万 token），只做闭词表统计：
词表就是 `engine/src/main/resources/english_words.txt`，语料里不在表里的词当断句。

产物格式（小端）：

    magic      "ZGEB"
    version    u8    = 1
    reserved   u8    = 0
    vocabCount u32   词表条数（必须与 english_words.txt 的行数一致）
    vocabHash  u32   词表内容的 FNV-1a（读者用它确认两边是同一份词表）
    offsets    u32 × (vocabCount + 1)   每个前词的候选区间，按前词 id 升序
    data       每条 (u16 后继 id, u8 量化 log 概率)

后继 id 是词频表里的行号（按词频降序），行内按概率降序。u8 的换算见 LOG_MIN。
"""

from __future__ import annotations

import argparse
import bz2
import re
import struct
import urllib.request
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
VOCAB_FILE = ROOT / "engine" / "src" / "main" / "resources" / "english_words.txt"
OUTPUT = ROOT / "engine" / "src" / "main" / "resources" / "en_bigram.bin"
CORPUS_URL = "https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2"
CACHE = Path("/tmp/zheguang-en-bigram/eng_sentences.tsv.bz2")

# 每个前词最多留几个后继
TOP_K = 5
# 一条词对至少出现几次才要
MIN_COUNT = 2
# u8 量化用的下限：log(1/LIMIT) 对应 0
LOG_MIN = -11.0
MAGIC = b"ZGEB"
VERSION = 1
TOKEN = re.compile(r"[a-z]+(?:'[a-z]+)*")


def load_vocab(path: Path) -> list[str]:
    """读词频表：一行「词<TAB>词频」，行序即 id。"""
    words: list[str] = []
    for line in path.open("r", encoding="utf-8"):
        fields = line.rstrip("\n").split("\t")
        if len(fields) == 2 and fields[0]:
            words.append(fields[0])
    return words


def vocab_hash(words: list[str]) -> int:
    """词表内容的 FNV-1a，与 Kotlin 侧 EnglishBigram 里的算法一致。"""
    value = 0x811C9DC5
    for word in words:
        for byte in word.encode("utf-8"):
            value = ((value ^ byte) * 0x01000193) & 0xFFFFFFFF
        value = ((value ^ 0x0A) * 0x01000193) & 0xFFFFFFFF
    return value


def download() -> Path:
    """取语料；已经下过就不再下。"""
    if CACHE.is_file():
        return CACHE
    CACHE.parent.mkdir(parents=True, exist_ok=True)
    print(f"下载 {CORPUS_URL}")
    urllib.request.urlretrieve(CORPUS_URL, CACHE)
    print(f"语料 {CACHE.stat().st_size} 字节 -> {CACHE}")
    return CACHE


def count_pairs(corpus: Path, index: dict[str, int]) -> tuple[dict[int, Counter], Counter, int]:
    """流式统计词对与词频；句子边界与词表外的词都算断句。"""
    pairs: dict[int, Counter] = defaultdict(Counter)
    unigrams: Counter = Counter()
    tokens = 0
    with bz2.open(corpus, "rt", encoding="utf-8", errors="replace") as handle:
        for line in handle:
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 3:
                continue
            previous = -1
            for match in TOKEN.finditer(fields[2].lower()):
                word = match.group(0).replace("'", "")
                tokens += 1
                current = index.get(word)
                if current is None:
                    previous = -1
                    continue
                unigrams[current] += 1
                if previous >= 0:
                    pairs[previous][current] += 1
                previous = current
    return pairs, unigrams, tokens


def quantize(probability: float) -> int:
    """把概率换成 u8：1.0 → 255，LOG_MIN 及以下 → 0。"""
    import math

    if probability <= 0:
        return 0
    value = math.log(probability)
    if value <= LOG_MIN:
        return 0
    return max(1, min(255, round(255 * (1 - value / LOG_MIN))))


def build(pairs: dict[int, Counter], unigrams: Counter, vocab: list[str], top_k: int, min_count: int) -> bytes:
    """按格式拼出二进制内容。"""
    rows: dict[int, list[tuple[int, int]]] = {}
    kept = 0
    for previous, counter in pairs.items():
        total = unigrams[previous]
        if total <= 0:
            continue
        items = [(word, count) for word, count in counter.items() if count >= min_count]
        if not items:
            continue
        items.sort(key=lambda item: (-item[1], item[0]))
        items = items[:top_k]
        total_kept = sum(count for _, count in items)
        if total_kept <= 0:
            continue
        rows[previous] = [(word, quantize(count / total)) for word, count in items]
        kept += len(items)

    count = len(vocab)
    offsets = [0] * (count + 1)
    position = 0
    for index in range(count):
        offsets[index] = position
        row = rows.get(index)
        position += len(row) if row else 0
    offsets[count] = position

    out = bytearray()
    out += MAGIC
    out += struct.pack("<BBII", VERSION, 0, count, vocab_hash(vocab))
    for offset in offsets:
        out += struct.pack("<I", offset)
    for index in range(count):
        row = rows.get(index)
        if not row:
            continue
        for word, value in row:
            out += struct.pack("<HB", word, value)
    print(f"词对 {kept} 条，覆盖前词 {len(rows)} 个，产物 {len(out)} 字节")
    return bytes(out)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--corpus", type=Path, help="本地语料（缺省下载 Tatoeba 英文句子）")
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--top-k", type=int, default=TOP_K)
    parser.add_argument("--min-count", type=int, default=MIN_COUNT)
    args = parser.parse_args()

    vocab = load_vocab(VOCAB_FILE)
    index = {word: position for position, word in enumerate(vocab)}
    print(f"词表 {len(vocab)} 条")
    corpus = args.corpus or download()
    pairs, unigrams, tokens = count_pairs(corpus, index)
    print(f"语料 token {tokens}，进词表的 {sum(unigrams.values())}，前词 {len(pairs)} 个")

    data = build(pairs, unigrams, vocab, args.top_k, args.min_count)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(data)
    print(f"写出 {args.output}")

    # 抽查：几个高频前词的后继，肉眼看一下合不合理
    for word in ("thank", "i", "how", "good", "see"):
        position = index.get(word)
        row = pairs.get(position) if position is not None else None
        if not row:
            print(f"抽查 {word}：没有后继")
            continue
        top = ", ".join(f"{vocab[w]}:{c}" for w, c in row.most_common(5))
        print(f"抽查 {word} → {top}")


if __name__ == "__main__":
    main()
