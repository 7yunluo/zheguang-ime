#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""统计 LCCC 语料里每个词的出现次数，供词库重加权与补词用。

语料是按字切好的（空格分隔单字），脚本拼回原句后用 jieba 切词，只保留纯汉字词。

用法：uv run --with jieba python3 dict/corpus_counts.py --limit 300000 --output /tmp/counts.tsv
"""

from __future__ import annotations

import argparse
import collections
import gzip
import json
import re
import sys
from pathlib import Path

CACHE = Path("/tmp/zheguang-predict")
DEFAULT_CORPUS = CACHE / "lccc_base_train.jsonl.gz"
DEFAULT_OUTPUT = CACHE / "counts.tsv"

HAN = re.compile(r"^[一-鿿]+$")
DICT_FILE = (
    Path(__file__).resolve().parent.parent
    / "dict" / "zheguang_pinyin.dict.yaml"
)


def load_dict_words() -> set[str]:
    """随包词库里的词。"""
    words: set[str] = set()
    started = False
    for line in DICT_FILE.read_text(encoding="utf-8").splitlines():
        if line.startswith("..."):
            started = True
            continue
        if not started or not line or line.startswith("#"):
            continue
        fields = line.split("\t")
        if len(fields) >= 3:
            words.add(fields[0])
    return words


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, default=DEFAULT_CORPUS, help="LCCC 压缩包")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT, help="输出的词频表")
    parser.add_argument("--start", type=int, default=0, help="从第几轮对话开始统计")
    parser.add_argument("--limit", type=int, default=10**9, help="统计到第几轮对话")
    parser.add_argument("--min-count", type=int, default=2, help="出现次数低于它就丢掉")
    parser.add_argument("--max-length", type=int, default=8, help="词长上限")
    parser.add_argument("--le-output", type=Path, default=None, help="另出一份「X 与 X了」的按字统计")
    args = parser.parse_args()

    if not args.corpus.is_file():
        print(f"没有语料：{args.corpus}（先跑一次 dict/build_predict.py 下到缓存）")
        return 2
    try:
        import jieba
    except ImportError as error:
        raise SystemExit("统计要 jieba：uv run --with jieba python3 dict/corpus_counts.py …") from error
    jieba.setLogLevel(60)

    dict_words = load_dict_words() if args.le_output else set()
    stem_counts: collections.Counter[str] = collections.Counter()
    le_counts: collections.Counter[str] = collections.Counter()
    counts: collections.Counter[str] = collections.Counter()
    utterances = 0
    chars = 0
    with gzip.open(args.corpus, "rt", encoding="utf-8", errors="ignore") as lines:
        for index, line in enumerate(lines):
            if index < args.start:
                continue
            if index >= args.limit:
                break
            try:
                dialog = json.loads(line)
            except ValueError:
                continue
            for utterance in dialog:
                text = "".join(utterance.split())
                utterances += 1
                chars += len(text)
                for token in jieba.lcut(text):
                    if HAN.match(token) and len(token) <= args.max_length:
                        counts[token] += 1
                if dict_words:
                    for pos in range(len(text) - 1):
                        stem = text[pos:pos + 2]
                        if stem not in dict_words:
                            continue
                        stem_counts[stem] += 1
                        if pos + 2 < len(text) and text[pos + 2] == "了":
                            le_counts[stem] += 1
            if index % 50_000 == 0 and index:
                print(f"  {index} 轮 / {utterances} 句 / {chars / 1e6:.1f}M 字", flush=True)

    kept = {word: count for word, count in counts.items() if count >= args.min_count}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("w", encoding="utf-8") as out:
        for word in sorted(kept, key=lambda w: (-kept[w], w)):
            out.write(f"{word}\t{kept[word]}\n")
    print(f"语料 {utterances} 句 / {chars / 1e6:.1f}M 字 → {len(kept)} 个词，写出 {args.output}")
    if args.le_output:
        args.le_output.parent.mkdir(parents=True, exist_ok=True)
        with args.le_output.open("w", encoding="utf-8") as out:
            for stem in sorted(stem_counts, key=lambda w: (-le_counts[w], w)):
                out.write(f"{stem}\t{stem_counts[stem]}\t{le_counts[stem]}\n")
        print(f"「X 了」统计 {len(stem_counts)} 个词，写出 {args.le_output}")
    top = sorted(kept.items(), key=lambda kv: -kv[1])[:15]
    print("高频：" + "  ".join(f"{word}({count})" for word, count in top))
    return 0


if __name__ == "__main__":
    sys.exit(main())
