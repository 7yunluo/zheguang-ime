#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""评测联想表（predict.db 的中间产物）的命中率。

输入是 `build_predict.py --emit-tsv` 写出的词对表；探测集是 LCCC 语料的一段留出轮次。
每条探测：取上屏词的后 1-4 字当上下文，用它最长能命中的后缀查表，看下一个词排第几。

用法：python3 dict/eval_predict.py --table new.tsv [--compare old.tsv]
                                   [--start 200000] [--end 205000] [--json out.json]
退出码：0 通过；2 输入有问题。
"""

from __future__ import annotations

import argparse
import collections
import gzip
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DICT_FILE = ROOT / "dict" / "zheguang_pinyin.dict.yaml"
CACHE = Path("/tmp/zheguang-predict")

# 上下文最多回退到几个字
MAX_CONTEXT = 4


def load_table(path: Path) -> dict[str, list[str]]:
    """读词对表：前缀到按分数排好的后继词。"""
    table: dict[str, list[tuple[str, int]]] = collections.defaultdict(list)
    with path.open(encoding="utf-8") as rows:
        header = rows.readline().rstrip("\n").split("\t")
        if header[:3] != ["head", "tail", "score"]:
            raise SystemExit(f"{path} 不是 --emit-tsv 的输出：表头 {header}")
        score_index = header.index("score")
        for line in rows:
            fields = line.rstrip("\n").split("\t")
            if len(fields) <= score_index:
                continue
            head, tail, score = fields[0], fields[1], int(fields[score_index])
            table[head].append((tail, score))
    result: dict[str, list[str]] = {}
    for head, items in table.items():
        items.sort(key=lambda kv: (-kv[1], kv[0]))
        result[head] = [tail for tail, _ in items]
    return result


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


def build_probes(corpus: Path, words: set[str], start: int, end: int) -> list[tuple[str, str]]:
    """留出轮次里相邻词组成的 (上下文, 期望后继)。"""
    try:
        import jieba
    except ImportError as error:
        raise SystemExit("评测要 jieba：uv run --with jieba python3 dict/eval_predict.py …") from error
    jieba.setLogLevel(60)

    probes: list[tuple[str, str]] = []
    with gzip.open(corpus, "rt", encoding="utf-8", errors="ignore") as lines:
        for index, line in enumerate(lines):
            if index < start:
                continue
            if index >= end:
                break
            try:
                dialog = json.loads(line)
            except ValueError:
                continue
            for utterance in dialog:
                tokens = jieba.lcut("".join(utterance.split()))
                for head, tail in zip(tokens, tokens[1:]):
                    if head in words and tail in words:
                        probes.append((head, tail))
    return probes


def rank_of(table: dict[str, list[str]], head: str, expected: str) -> int:
    """期望后继在候选里的名次；上下文从长到短回退，都没有返回 -1。"""
    for length in range(min(MAX_CONTEXT, len(head)), 0, -1):
        tails = table.get(head[-length:])
        if not tails:
            continue
        if expected in tails:
            return tails.index(expected) + 1
        return -1
    return -1


def summarize(table: dict[str, list[str]], probes: list[tuple[str, str]]) -> dict[str, float]:
    """top1、top3 与全不在候选里的比例。"""
    ranks = [rank_of(table, head, tail) for head, tail in probes]
    total = len(ranks) or 1
    hits = [rank for rank in ranks if rank >= 1]
    return {
        "n": len(ranks),
        "top1": sum(1 for rank in ranks if rank == 1) / total,
        "top3": sum(1 for rank in ranks if 1 <= rank <= 3) / total,
        "miss": sum(1 for rank in ranks if rank < 1) / total,
        "covered": len(hits) / total,
        "top1_hit": (sum(1 for rank in hits if rank == 1) / len(hits)) if hits else 0.0,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--table", type=Path, required=True, help="新表的 --emit-tsv 输出")
    parser.add_argument("--compare", type=Path, default=None, help="旧表，同一个留出集上对比")
    parser.add_argument("--corpus", type=Path, default=None, help="LCCC 压缩包，默认用缓存")
    parser.add_argument("--start", type=int, required=True, help="留出集起始轮次")
    parser.add_argument("--end", type=int, default=None, help="留出集结束轮次，默认到文件尾")
    parser.add_argument("--misses", type=int, default=12, help="打印多少条未命中用例")
    parser.add_argument("--json", type=Path, default=None)
    args = parser.parse_args()

    corpus = args.corpus or (CACHE / "lccc_base_train.jsonl.gz")
    if not corpus.is_file():
        print(f"没有语料：{corpus}（先跑一次 build_predict.py 下到缓存）")
        return 2
    end = args.end if args.end is not None else 10**9
    words = load_dict_words()
    probes = build_probes(corpus, words, args.start, end)
    if not probes:
        print(f"留出集 [{args.start}, {end}) 里没有可用的探测")
        return 2

    fresh = load_table(args.table)
    result = {"table": str(args.table), "probes": len(probes), "new": summarize(fresh, probes)}
    if args.compare:
        old = load_table(args.compare)
        result["old"] = summarize(old, probes)
        result["table"] = f"{args.table} vs {args.compare}"

    print(f"探测 {len(probes)} 条，上下文回退 {MAX_CONTEXT} 字")
    header = f"{'table':<24}{'n':>7}{'top1':>8}{'top3':>8}{'miss':>8}{'covered':>9}{'top1_hit':>10}"
    print(header)
    for name in ("old", "new"):
        if name in result:
            row = result[name]
            print(
                f"{name:<24}{row['n']:>7}{row['top1']:>8.1%}{row['top3']:>8.1%}"
                f"{row['miss']:>8.1%}{row['covered']:>9.1%}{row['top1_hit']:>10.1%}"
            )
    if "old" in result:
        print(
            f"delta top1 {result['new']['top1'] - result['old']['top1']:+.1%} "
            f"top3 {result['new']['top3'] - result['old']['top3']:+.1%}"
        )

    misses = [
        (head, tail, rank_of(fresh, head, tail))
        for head, tail in probes
        if rank_of(fresh, head, tail) < 1
    ]
    for head, tail, _ in misses[: args.misses]:
        print(f"  miss  {head} → {tail}")
    if len(misses) > args.misses:
        print(f"  …… 另有 {len(misses) - args.misses} 条")

    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(
            json.dumps({**result, "misses": [f"{h} → {t}" for h, t, _ in misses]},
                       ensure_ascii=False, indent=2, sort_keys=True) + "\n",
            encoding="utf-8",
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
