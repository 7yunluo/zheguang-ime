#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成联想的「本机自学习」代理夹具 `eval/fixtures/personal_pairs.tsv.gz`。

真实的自学习词对是用户自己打出来的（`filesDir/word_pairs/zh.tsv`），评测里没有用户，
所以用 LCCC 的**训练段**（前 600 万轮，与探针所在的留出段不交叉）统计的相邻词对当代理：
`上文词<TAB>下一个词<TAB>次数`。它衡量的是「用户历史大致等于大众语料时」自学习值多少，
不是真实用户的值——真机上一份在手，读数只会更偏个人化。

用法：
  python3 dict/build_personal_pairs.py                     # 全量训练段
  python3 dict/build_personal_pairs.py --limit 500000      # 冒烟
"""

from __future__ import annotations

import argparse
import collections
import gzip
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CORPUS = Path("/tmp/zheguang-predict/lccc_base_train.jsonl.gz")
OUTPUT = ROOT / "eval" / "fixtures" / "personal_pairs.tsv.gz"

# 与连续表口径一致：只用训练段
TRAIN_LIMIT = 6_000_000
# 统计中丢掉低于这次数的词对，控制内存
PRUNE_BELOW = 3
PRUNE_EVERY = 500_000
# 产物最多留多少条（按次数降序）
KEEP = 200_000


def is_han(text: str) -> bool:
    return bool(text) and all('一' <= char <= '鿿' for char in text)


def utterances(line: str):
    try:
        data = json.loads(line)
    except ValueError:
        return []
    if isinstance(data, dict):
        data = data.get("dialog") or []
    return data if isinstance(data, list) else []


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--corpus", type=Path, default=CORPUS)
    parser.add_argument("--limit", type=int, default=TRAIN_LIMIT)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()
    if not args.corpus.is_file():
        print(f"缺语料：{args.corpus}", file=sys.stderr)
        return 2

    pairs: collections.Counter[tuple[str, str]] = collections.Counter()
    index = 0
    with gzip.open(args.corpus, "rt", encoding="utf-8", errors="ignore") as handle:
        for line in handle:
            if index >= args.limit:
                break
            for utterance in utterances(line):
                index += 1
                tokens = [token for token in str(utterance).split(" ") if token]
                if len(tokens) < 2 or not all(is_han(token) for token in tokens):
                    continue
                for left, right in zip(tokens, tokens[1:]):
                    if len(left) > 4 or len(right) > 4:
                        continue
                    pairs[(left, right)] += 1
                if len(pairs) > 4_000_000:
                    pairs = collections.Counter(
                        {key: value for key, value in pairs.items() if value >= PRUNE_BELOW}
                    )
            if index and index % PRUNE_EVERY < 100:
                print(f"  {index} 轮，词对 {len(pairs)} 条", flush=True)

    top = pairs.most_common(KEEP)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(args.output, "wt", encoding="utf-8") as out:
        for (left, right), count in top:
            out.write(f"{left}\t{right}\t{count}\n")
    print(f"词对 {len(top)} 条（从 {len(pairs)} 条里取前 {KEEP}）→ {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
