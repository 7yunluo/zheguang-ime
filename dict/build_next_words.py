#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成 Android 联想连续表。使用 LCCC 自带分词，依赖 numpy，临时文件约 3 GB。

python dict/build_next_words.py --corpus /tmp/zheguang-predict/lccc_base_train.jsonl.gz
"""

from __future__ import annotations

import argparse
import gzip
import json
import re
import struct
import tempfile
from pathlib import Path

import numpy as np

RESOURCES = Path(__file__).resolve().parents[1] / "core/src/main/resources"
CONTEXT_LENGTH = 4
CHAR_BITS = 15
START_BIT = 1 << (CHAR_BITS * CONTEXT_LENGTH)
WORD_BITS = 20
BLOCK = 2_000_000
HAN = re.compile("[一-鿿]{1,6}")


def encode(corpus: Path, limit: int, target: Path) -> tuple[list[str], int]:
    """按原句保留词边界，0 表示句首或非汉字分隔符。"""
    ids: dict[str, int] = {}
    pending: list[int] = []
    utterances = 0
    with gzip.open(corpus, "rt", encoding="utf-8") as source, target.open("wb") as out:
        for number, line in enumerate(source):
            if number >= limit:
                break
            for text in json.loads(line):
                utterances += 1
                pending.append(0)
                for word in text.split():
                    index = ids.get(word)
                    if index is None:
                        if not HAN.fullmatch(word):
                            pending.append(0)
                            continue
                        index = len(ids) + 1
                        ids[word] = index
                    pending.append(index)
                if len(pending) >= BLOCK:
                    np.asarray(pending, dtype="<u4").tofile(out)
                    pending.clear()
        np.asarray(pending, dtype="<u4").tofile(out)
    if not ids or len(ids) >= 1 << WORD_BITS:
        raise ValueError("语料为空或词数超出编码范围")
    return ["", *ids], utterances


def contexts(tokens: np.ndarray, words: list[str], path: Path) -> np.memmap:
    """逆向拼接前 4 字，多检查一个词以确定是否到达句首。"""
    codes = np.zeros(len(words), dtype=np.uint64)
    sizes = np.zeros(len(words), dtype=np.uint8)
    for i, word in enumerate(words):
        value = 0
        for ch in word[-CONTEXT_LENGTH:]:
            value = (value << CHAR_BITS) | (ord(ch) - ord("一") + 1)
        codes[i] = value
        sizes[i] = min(len(word), CONTEXT_LENGTH + 1)
    history = np.memmap(path, mode="w+", dtype="<u8", shape=tokens.shape)
    for left in range(0, len(tokens), BLOCK):
        right = min(len(tokens), left + BLOCK)
        packed = np.zeros(right - left, dtype=np.uint64)
        length = np.zeros(right - left, dtype=np.uint8)
        active = np.ones(right - left, dtype=bool)
        for offset in range(1, CONTEXT_LENGTH + 2):
            if left:
                prev = tokens[left - offset:right - offset]
            else:
                prev = np.pad(tokens[:max(0, right - offset)], (offset, 0))[:right]
            valid = active & (prev != 0)
            packed |= np.where(valid, codes[prev] << (length * CHAR_BITS), 0)
            length += np.where(valid, sizes[prev], 0).astype("u1")
            active = valid & (length <= CONTEXT_LENGTH)
        packed &= START_BIT - 1
        packed[length <= CONTEXT_LENGTH] |= START_BIT
        packed[tokens[left:right] == 0] = 0
        history[left:right] = packed
    return history


def sentence_weights(tokens: np.ndarray) -> np.ndarray:
    """按连续中文片段平衡长短句，每段的相邻词对共享 255 份权重。"""
    end = np.flatnonzero(tokens == 0)
    lengths = np.diff(end, append=len(tokens))
    weights = np.maximum(1, np.rint(255 / np.maximum(lengths - 2, 1))).astype("u1")
    return np.repeat(weights, lengths)


def count_layer(history: np.ndarray, tokens: np.ndarray, weights: np.ndarray, layer: int):
    """先为高频上文分配行号，再按 (行号, 词号) 排序计数。"""
    if layer == CONTEXT_LENGTH + 1:
        keys = history & (START_BIT - 1)
        keys[history < START_BIT] = 0
    else:
        keys = history & ((1 << (CHAR_BITS * layer)) - 1)
        keys[keys < 1 << (CHAR_BITS * (layer - 1))] = 0
    unique, totals = np.unique(keys, return_counts=True)
    keep = (unique != 0) & (totals >= 3)
    unique, totals = unique[keep], totals[keep]
    if not len(unique):
        return None
    pairs = np.empty(len(tokens), dtype=np.uint64)
    end = 0
    for left in range(0, len(tokens), BLOCK):
        part = keys[left:left + BLOCK]
        index = np.searchsorted(unique, part).clip(max=len(unique) - 1)
        match = unique[index] == part
        encoded = (index[match].astype("<u8") << WORD_BITS) | tokens[left:left + len(part)][match]
        pairs[end:end + len(encoded)] = (encoded << 8) | weights[left:left + len(part)][match]
        end += len(encoded)
    del keys
    pairs = pairs[:end]
    pairs.sort()
    shares = pairs.astype("u1")
    pairs >>= 8
    starts = np.r_[0, np.flatnonzero(pairs[1:] != pairs[:-1]) + 1]
    counts = np.diff(starts, append=len(pairs))
    repeated = counts >= 2
    ids = pairs[starts[repeated]]
    row = ids >> WORD_BITS
    weighted = np.add.reduceat(shares, starts, dtype=np.int64)
    mass = np.bincount((pairs[starts] >> WORD_BITS).astype("i4"), weights=weighted, minlength=len(unique))
    return (unique[row], totals[row], ids & ((1 << WORD_BITS) - 1), counts[repeated],
            weighted[repeated] / 255, mass[row] / 255)


def select_rows(layer: int, key, total, word, count, weighted, mass):
    # 高频上文多留后继，稀疏行只保留有重复证据的搭配。
    minimum = [0, 3, 4, 5, 7, 3][layer]
    keep = (count >= minimum) | ((count >= 2) & (total >= 100))
    if not keep.any():
        return None
    # 短句提供更强的口语信号，稀疏上下文使用普通词频平滑。
    count = (weighted * total + 6 * count) / (mass + 6)
    key, total, word, count = (col[keep] for col in (key, total, word, count))
    order = np.lexsort((word, -count, key))
    key, total, word, count = (col[order] for col in (key, total, word, count))
    index = np.arange(len(key))
    first = np.r_[True, key[1:] != key[:-1]]
    ranks = index - np.maximum.accumulate(np.where(first, index, 0))
    caps = np.select([total >= 1000, total >= 200, total >= 60, total >= 25], [18, 10, 6, 3], 1)
    if layer == CONTEXT_LENGTH + 1:
        key |= START_BIT
    return tuple(col[ranks < caps] for col in (key, total, word, count))


def export(layers, words, target: Path):
    keys, totals, word, counts = (np.concatenate(col) for col in zip(*layers))
    starts = np.r_[0, np.flatnonzero(keys[1:] != keys[:-1]) + 1]
    row_keys = keys[starts]
    ids, indices = np.unique(word, return_inverse=True)
    if len(ids) > 65536 or len(starts) > 2_000_000 or len(keys) > 5_000_000:
        raise ValueError("超出 ContinuationTable 读取上限")
    if not np.all(row_keys[1:] > row_keys[:-1]):
        raise ValueError("上文未严格递增")
    text = "".join(words[i] for i in ids).encode("utf-16-le")
    offsets = np.cumsum([0] + [len(words[i]) for i in ids], dtype="<i4")
    # 概率使用对数量化，保留稀疏词的相对分差。
    shares = np.rint(255 * 20 / (20 + totals[starts])).astype("u1")
    probabilities = np.clip(np.rint(-np.log(counts / totals) * 20), 0, 255).astype("u1")
    target.parent.mkdir(parents=True, exist_ok=True)
    columns = (row_keys.astype("<u8"), np.r_[starts, len(keys)].astype("<i4"),
               shares, indices.astype("<u2"), probabilities, offsets)
    with target.open("wb") as raw, gzip.GzipFile(
        filename="", mode="wb", fileobj=raw, compresslevel=5, mtime=0
    ) as out:
        out.write(struct.pack("<4siiii", b"ZGN1", len(starts), len(keys), len(ids), len(text) // 2))
        for column in columns:
            out.write(column.tobytes())
        out.write(text)
    return {"contexts": len(starts), "entries": len(keys), "words": len(ids), "bytes": target.stat().st_size}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--corpus", type=Path, default=Path("/tmp/zheguang-predict/lccc_base_train.jsonl.gz"))
    parser.add_argument("--corpus-limit", type=int, default=6_000_000)
    parser.add_argument("--output", type=Path, default=RESOURCES / "next_words.bin.gz")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        words, utterances = encode(args.corpus, args.corpus_limit, root / "tokens")
        tokens = np.memmap(root / "tokens", mode="r", dtype="<u4")
        history = contexts(tokens, words, root / "history")
        weights = sentence_weights(tokens)
        layers = []
        try:
            for layer in range(1, CONTEXT_LENGTH + 2):
                counts = count_layer(history, tokens, weights, layer)
                if counts is not None:
                    selected = select_rows(layer, *counts)
                    if selected is not None:
                        layers.append(selected)
                    del counts
                print(f"已统计第 {layer} 层", flush=True)
        finally:
            del history, tokens
        if not layers:
            parser.error("样本不足，未找到重复搭配")
        result = export(layers, words, args.output)
        result.update(corpus_limit=args.corpus_limit, corpus_utterances=utterances,
                      source="LCCC (MIT), 原始分词，1–4 字后缀及句首", format="ZGN1")
        args.output.with_suffix(".json").write_text(
            json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        print(result)


if __name__ == "__main__":
    main()
