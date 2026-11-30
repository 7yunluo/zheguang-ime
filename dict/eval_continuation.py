#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""联想底表的评测：留出集上量 top1 / top3 / miss / covered。

用法：
  python3 dict/eval_continuation.py --start 6100000 --end 6200000
  python3 dict/eval_continuation.py --start 6100000 --end 6200000 \
      --table /tmp/assoc_cont.tagged.tsv.gz --mask --min-share 0.15

`--start` 要落在连续表的训练语料之后（`build_continuation.py` 默认读前 600 万轮），
这样新表是干净的；旧的两张静态表是全量语料训的，对它们反而有利。

带第 4 列（`补词?`）的表可以用 `--mask` 开掩码：上屏整词时滤掉「把上一个词补长」的
候选，只接下一个词；`--min-share` 再给「回退到 1 字上下文」那行加个首选概率门槛。
"""

from __future__ import annotations

import argparse
import gzip
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import eval_char_assoc as base  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
CONTINUATION = ROOT / "core" / "src" / "main" / "resources" / "assoc_cont.tsv.gz"


def load_scored(path: Path) -> dict[str, list[tuple[str, float, bool]]]:
    """读表：`上下文 / 后继词 / 概率 / 补词?`，第 4 列可缺。"""
    table: dict[str, list[tuple[str, float, bool]]] = {}
    with gzip.open(path, "rt", encoding="utf-8") as handle:
        for line in handle:
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 3:
                continue
            try:
                probability = float(fields[2])
            except ValueError:
                continue
            completes = len(fields) > 3 and fields[3] == "1"
            table.setdefault(fields[0], []).append((fields[1], probability, completes))
    return table


def rank_scored(
    table: dict[str, list[tuple[str, float, bool]]],
    context: str,
    last_word: str,
    expected: str,
    mask: bool = False,
    min_share: float = 0.0,
) -> int:
    """4→1 字后缀回退；[mask] 滤掉补词行，[min_share] 给 1 字回退行加门槛。"""
    for source in (context, last_word):
        for length in range(min(4, len(source)), 0, -1):
            row = table.get(source[-length:])
            if not row:
                continue
            if length == 1 and len(source) >= 2 and min_share > 0 and row[0][1] < min_share:
                continue
            words = [word for word, _, completes in row if not (mask and completes)]
            if not words:
                continue
            return words.index(expected) + 1 if expected in words else -1
    return -1


def report(name: str, ranks: list[int]) -> None:
    s = base.summarize(ranks)
    print(
        f"  {name:<28} n={s['n']:<7} top1={s['top1']:.1%} top3={s['top3']:.1%} "
        f"miss={s['miss']:.1%} covered={s['covered']:.1%}"
    )


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--start", type=int, required=True)
    parser.add_argument("--end", type=int, default=None)
    parser.add_argument("--table", type=Path, default=CONTINUATION, help="要比的连续表，默认随包那份")
    parser.add_argument("--mask", action="store_true", help="用第 4 列的补词标记过滤")
    parser.add_argument("--min-share", type=float, default=0.0, help="1 字回退行的首选概率门槛")
    parser.add_argument("--old-tables", action="store_true", help="同时跑旧的两张静态表做对照")
    args = parser.parse_args()
    end = args.end if args.end is not None else 10**9

    words = base.load_words()
    probes = base.build_probes(args.start, end, words)
    if not probes:
        raise SystemExit("没取到探测样本")
    continuation = load_scored(args.table)

    def run(**kwargs) -> list[int]:
        return [
            rank_scored(continuation, ctx, last, want, **kwargs)
            for ctx, last, want in probes
        ]

    # 上屏的是整词（≥2 字）时才启用 wholeWordOnly，这是掩码真正生效的场景
    whole = [index for index, (_, last, _) in enumerate(probes) if len(last) >= 2]

    def subset(ranks: list[int]) -> list[int]:
        return [ranks[index] for index in whole]

    print(f"探测 {len(probes)} 条（其中上屏整词 {len(whole)} 条）")
    print("全部探针：")
    plain = run()
    report("连续表", plain)
    if args.mask or args.min_share > 0:
        report(
            f"连续表（mask={args.mask} share={args.min_share}）",
            run(mask=args.mask, min_share=args.min_share),
        )
    print("上屏整词子集：")
    report("不加掩码", subset(plain))
    if args.mask or args.min_share > 0:
        report("加掩码", subset(run(mask=args.mask, min_share=args.min_share)))

    if args.old_tables:
        char_table = base.load_table(base.CHAR_TABLE)
        word_table = base.load_table(base.WORD_TABLE)
        char_ranks = [base.rank(char_table, ctx, last, want) for ctx, last, want in probes]
        merged = []
        for (ctx, last, want), char_rank in zip(probes, char_ranks):
            merged.append(char_rank if char_rank > 0 else base.rank(word_table, last, last, want))
        print("旧表对照（全量探针）：")
        report("旧字符表", char_ranks)
        report("旧合并", merged)


if __name__ == "__main__":
    main()
