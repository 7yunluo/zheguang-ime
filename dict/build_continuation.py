#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成联想底表 `assoc_cont.tsv.gz`：`上下文<TAB>后继词<TAB>条件概率`。

上下文取自**真实连读的文字**（每个词之前 1–4 个汉字，逐级回退），所以能对上服务手里那串
「最近输入的文字」，跨词边界也接得上（`我昨天在 → 上班`）。两路来源：

- **对话语料（LCCC，MIT）**：jieba 切词后按原句顺序累积上文，统计「上文 → 下一个词」的次数。
- **词库切分**：词频词库里除了单词还收了词组，把词组切开就是一条搭配；这一路没有原句，
  上下文取前一个词的末尾 1–4 个字。

用法：
  python3 dict/build_continuation.py                    # 全量，产物进 core 资源
  python3 dict/build_continuation.py --corpus-limit 20000   # 冒烟
"""

from __future__ import annotations

import argparse
import collections
import gzip
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import build_predict as bp  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "core" / "src" / "main" / "resources" / "assoc_cont.tsv.gz"

# 上下文最长几个字；查询端 `ContinuationTable` 的回退顺序与它一致
MAX_CONTEXT = 4
# 后继词最长几个字，更长的多半是整句碎片
MAX_WORD = 6
# 统计过程中丢掉低于这次数的 (上下文, 词)，控制内存
PRUNE_BELOW = 2
PRUNE_EVERY = 500_000


def count_corpus(
    scores: dict[str, dict[str, float]],
    corpus: Path,
    limit: int,
    only_chars: bool,
) -> tuple[int, int]:
    """按原句顺序累积上文，统计「上文 → 下一个词」的次数。"""
    import jieba

    jieba.setLogLevel(60)
    utterances = 0
    chars = 0
    with gzip.open(corpus, "rt", encoding="utf-8", errors="ignore") as handle:
        for line_number, line in enumerate(handle):
            if line_number >= limit:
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
                chars += len(text)
                tail = ""
                for token in jieba.lcut(text):
                    if not token or not all("一" <= ch <= "鿿" for ch in token) or len(token) > MAX_WORD:
                        tail = ""
                        continue
                    if only_chars and token not in only_chars:
                        tail = (tail + token)[-MAX_CONTEXT:]
                        continue
                    if tail:
                        for size in range(1, min(MAX_CONTEXT, len(tail)) + 1):
                            row = scores[tail[-size:]]
                            row[token] = row.get(token, 0.0) + 1.0
                    tail = (tail + token)[-MAX_CONTEXT:]
            if line_number and line_number % PRUNE_EVERY == 0:
                for context in list(scores):
                    row = scores[context]
                    for word in [w for w, c in row.items() if c < PRUNE_BELOW]:
                        del row[word]
                    if not row:
                        del scores[context]
                print(f"  语料 {line_number} 轮 / {utterances} 句 / {chars / 1e6:.0f}M 字", flush=True)
    return utterances, chars


def add_dict_pairs(
    scores: dict[str, dict[str, float]],
    pairs: dict[str, dict[str, int]],
    weight: float,
) -> None:
    """词库切分的搭配：上下文取前一个词的末尾 1–4 个字。"""
    for head, row in pairs.items():
        total = sum(row.values())
        if total <= 0:
            continue
        for tail, count in row.items():
            if len(tail) > MAX_WORD:
                continue
            value = weight * count / total
            for size in range(1, min(MAX_CONTEXT, len(head)) + 1):
                target = scores[head[-size:]]
                target[tail] = target.get(tail, 0.0) + value


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--corpus-limit", type=int, default=10**9, help="读多少轮对话语料")
    parser.add_argument("--dict-min-weight", type=int, default=500, help="词库词频门槛")
    parser.add_argument("--dict-weight", type=float, default=0.25, help="词库切分那一路的权重")
    parser.add_argument("--top", type=int, default=6, help="每个上下文留几个后继")
    parser.add_argument("--contexts", type=int, default=120_000, help="最多留几个上下文")
    parser.add_argument("--min-total", type=int, default=20, help="该上下文的总次数低于它就丢掉")
    parser.add_argument("--min-prob", type=float, default=0.03, help="首选词的概率低于它的上下文整行丢掉")
    parser.add_argument("--purge-words", action="store_true", help="只留随包词库里的词")
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()

    words = bp.load_words()
    print(f"词库 {len(words)} 词", flush=True)
    scores: dict[str, dict[str, float]] = collections.defaultdict(dict)

    if args.dict_weight > 0:
        pairs = bp.collect_dict_pairs(words, args.dict_min_weight)
        add_dict_pairs(scores, pairs, args.dict_weight)
        print(f"词库切分 {len(pairs)} 个前缀", flush=True)

    corpus = bp.fetch_corpus(bp.LCCC_URL)
    utterances, chars = count_corpus(scores, corpus, args.corpus_limit, words if args.purge_words else None)
    print(f"语料 {utterances} 句 / {chars / 1e6:.0f}M 字，摊平到 {len(scores)} 个上下文", flush=True)

    totals = {context: sum(row.values()) for context, row in scores.items()}
    ranked = sorted(totals.items(), key=lambda item: (-item[1], item[0]))
    kept = [context for context, total in ranked[: args.contexts] if total >= args.min_total]
    # 输出按上下文排序，查询端才能二分
    kept.sort()

    lines: list[str] = []
    dropped = 0
    for context in kept:
        row = scores[context]
        total = totals[context]
        best = sorted(row.items(), key=lambda kv: (-kv[1], kv[0]))[: args.top]
        if not best or best[0][1] / total < args.min_prob:
            dropped += 1
            continue
        for word, score in best:
            lines.append(f"{context}\t{word}\t{score / total:.6f}")
    text = "\n".join(lines) + "\n"
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(args.output, "wt", encoding="utf-8", compresslevel=9) as handle:
        handle.write(text)
    size = args.output.stat().st_size
    distinct = len({line.split("\t")[1] for line in lines})
    contexts_out = len(lines) and len({line.split("\t")[0] for line in lines}) or 0
    manifest = {
        "contexts": contexts_out,
        "contexts_dropped_rare": dropped,
        "entries": len(lines),
        "words": distinct,
        "bytes": size,
        "max_context": MAX_CONTEXT,
        "top_per_context": args.top,
        "corpus_limit": args.corpus_limit,
        "corpus_utterances": utterances,
        "dict_weight": args.dict_weight,
        "source": "LCCC(MIT) 按原句累积上文 + 词库切分(zheguang_pinyin_26)",
        "score": "count / 该上下文的总数，即 P(下一个词 | 上文)",
    }
    args.output.with_suffix(".json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(
        f"{args.output}: {contexts_out} 个上下文 / {len(lines)} 条 / {distinct} 个词，"
        f"{size / 1024:.0f}KB gzip",
        flush=True,
    )


if __name__ == "__main__":
    main()
