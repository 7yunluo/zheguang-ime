#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 LCCC 语料统计音节 bigram，生成 engine 资源 `syllable_bigram.bin`。

用法：
  python3 dict/build_syllable_bigram.py [--limit 300000] [--output ...]

矩阵是 421×421（419 个音节 + 句首 + 句尾），每格 1 字节：`min(255, round(ln(count+1)*16))`。
音节顺序与 `engine/.../Syllables.kt` 的 BASE + EXTRA 一致；改音节表后要重新生成。
"""

from __future__ import annotations

import argparse
import gzip
import json
import math
import re
import urllib.request
from pathlib import Path

CACHE = Path("/tmp/zheguang-predict/lccc_base_train.jsonl.gz")
URL = "https://huggingface.co/datasets/silver/lccc/resolve/main/lccc_base_train.jsonl.gz"
ROOT = Path(__file__).resolve().parent.parent
DICT = ROOT / "dict" / "zheguang_pinyin.dict.yaml"
OUTPUT = ROOT / "engine" / "src" / "main" / "resources" / "syllable_bigram.bin"

MAGIC = b"SGBG"
SCALE = 16.0
START = "\u0001"
END = "\u0002"


def syllables_from_kt() -> list[str]:
    """从 Syllables.kt 读出 BASE 与 EXTRA 的音节顺序。"""
    text = (ROOT / "engine/src/main/kotlin/dev/yunluo/zheguang/engine/Syllables.kt").read_text(encoding="utf-8")
    base = text.split("val BASE")[1].split('"""')[1].split()
    extra = text.split("val EXTRA")[1].split('"""')[1].split()
    return base + extra


def read_dict() -> dict[str, list[str]]:
    """词 → 音节序列；同词多读音取第一条。"""
    words: dict[str, list[str]] = {}
    in_body = False
    with DICT.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            code = parts[1].strip().split()
            if code and parts[0] not in words:
                words[parts[0]] = code
    return words


def ensure_corpus() -> Path:
    if not CACHE.exists():
        CACHE.parent.mkdir(parents=True, exist_ok=True)
        print(f"下载 {URL}")
        urllib.request.urlretrieve(URL, CACHE)
    return CACHE


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--limit", type=int, default=300_000)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()

    import jieba
    import pypinyin

    syllables = syllables_from_kt()
    index = {syllable: number for number, syllable in enumerate(syllables)}
    start, end = len(syllables), len(syllables) + 1
    size = len(syllables) + 2
    counts = [[0] * size for _ in range(size)]
    words = read_dict()

    def token_syllables(token: str) -> list[str] | None:
        known = words.get(token)
        if known:
            return known
        if not all("一" <= ch <= "鿿" for ch in token):
            return None
        return pypinyin.lazy_pinyin(token, style=pypinyin.Style.NORMAL, v_to_u=False)

    utterances = 0
    with gzip.open(ensure_corpus(), "rt", encoding="utf-8", errors="ignore") as handle:
        for line_number, line in enumerate(handle):
            if line_number >= args.limit:
                break
            try:
                dialog = json.loads(line)
            except ValueError:
                continue
            for utterance in dialog:
                text = "".join(utterance.split())
                if not text:
                    continue
                utterances += 1
                previous = start
                for token in jieba.lcut(text):
                    for syllable in token_syllables(token) or []:
                        current = index.get(syllable)
                        if current is None:
                            continue
                        counts[previous][current] += 1
                        previous = current
                counts[previous][end] += 1
            if line_number % 50_000 == 0 and line_number:
                print(f"  语料 {line_number} 轮 / {utterances} 句", flush=True)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("wb") as out:
        out.write(MAGIC)
        out.write(size.to_bytes(2, "little"))
        out.write(int(SCALE).to_bytes(2, "little"))
        for row in counts:
            out.write(bytes(min(255, round(math.log(value + 1) * SCALE)) for value in row))
    print(f"{args.output}: {size}×{size}，{utterances} 句，{args.output.stat().st_size} 字节")


if __name__ == "__main__":
    main()
