#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 LCCC 语料统计「字符上下文 → 下一个词」的联想表。

用法：
  python3 dict/build_char_assoc.py --limit 300000

上下文取每个词之前的 1-3 个汉字，按总次数取前 --contexts 个；输出
`core/src/main/resources/assoc_char.tsv.gz`，每行 `上下文<TAB>后继1<TAB>后继2<TAB>后继3`。
"""

from __future__ import annotations

import argparse
import collections
import gzip
import json
import urllib.request
from pathlib import Path

CACHE = Path("/tmp/zheguang-predict/lccc_base_train.jsonl.gz")
URL = "https://huggingface.co/datasets/silver/lccc/resolve/main/lccc_base_train.jsonl.gz"
ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "core" / "src" / "main" / "resources" / "assoc_char.tsv.gz"


def ensure_corpus() -> Path:
    if not CACHE.exists():
        CACHE.parent.mkdir(parents=True, exist_ok=True)
        print(f"下载 {URL}")
        urllib.request.urlretrieve(URL, CACHE)
    return CACHE


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--limit", type=int, default=300_000)
    parser.add_argument("--contexts", type=int, default=40_000)
    parser.add_argument("--top", type=int, default=10)
    parser.add_argument("--min-total", type=int, default=80)
    parser.add_argument("--min-count", type=int, default=3)
    parser.add_argument("--max-context", type=int, default=3)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()

    import jieba
    jieba.setLogLevel(60)

    rows: dict[str, collections.Counter[str]] = collections.defaultdict(collections.Counter)
    totals: collections.Counter[str] = collections.Counter()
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
                tail = ""
                for token in jieba.lcut(text):
                    if not token or not all("一" <= ch <= "鿿" for ch in token):
                        tail = ""
                        continue
                    for size in range(1, min(args.max_context, len(tail)) + 1):
                        context = tail[-size:]
                        rows[context][token] += 1
                        totals[context] += 1
                    tail = (tail + token)[-args.max_context:]
            if line_number % 50_000 == 0 and line_number:
                print(f"  语料 {line_number} 轮 / {utterances} 句", flush=True)

    selected = [context for context, total in totals.most_common(args.contexts) if total >= args.min_total]
    lines: list[str] = []
    kept_rows = 0
    for context in selected:
        counter = rows.get(context)
        if not counter:
            continue
        items = [(word, count) for word, count in counter.items() if count >= args.min_count]
        items.sort(key=lambda item: (-item[1], item[0]))
        tails = [word for word, _ in items[: args.top]]
        if not tails:
            continue
        lines.append(context + "\t" + "\t".join(tails))
        kept_rows += len(tails)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(args.output, "wt", encoding="utf-8", compresslevel=9) as handle:
        handle.write("\n".join(lines) + "\n")
    print(f"{args.output}: {len(lines)} 个上下文 / {kept_rows} 条后继，"
          f"{args.output.stat().st_size / 1024:.0f}KB gzip，{utterances} 句")


if __name__ == "__main__":
    main()
