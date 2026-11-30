#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""把九键回放事件打成名次分。

事件格式（一行一个，`EVAL` 前缀由回放测试打印）：
    EVAL<TAB>id<TAB>stage<TAB>rank<TAB>candidates
stage 取 immediate_chars / immediate_clauses / settled_chars / settled_clauses；
rank 从 1 起，-1 表示不在候选里；candidates 用 `|` 连接，可为 `-`。

用法：python3 eval/score.py <事件文件> [--fixtures 夹具] [--ratio 0.5] [--cutoff 4]
                              [--split all|tune|final] [--json 输出]
退出码：0 通过；2 证据无效；3 门禁没跑完（优先级 2 > 3 > 0）。
"""

from __future__ import annotations

import argparse
import json
import math
import statistics
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FIXTURES = ROOT / "eval" / "fixtures" / "t9_cases.tsv"

STAGES = (
    "immediate_chars",
    "immediate_clauses",
    "wide_chars",
    "wide_clauses",
    "segmented_clauses",
    "settled_chars",
    "settled_clauses",
    "pinyin_chars",
    "pinyin_clauses",
    "pinyin_abbrev",
    "flypy_chars",
    "flypy_clauses",
    "flypy_abbrev",
    "ziranma_chars",
    "ziranma_clauses",
    "ziranma_abbrev",
    "microsoft_chars",
    "microsoft_clauses",
    "microsoft_abbrev",
)

# 成对的主分组：本次跑哪一对，就要求那一对完整，并默认用它算 overall
FAMILIES = (
    ("immediate_chars", "immediate_clauses"),
    ("pinyin_chars", "pinyin_clauses"),
    ("flypy_chars", "flypy_clauses"),
    ("ziranma_chars", "ziranma_clauses"),
    ("microsoft_chars", "microsoft_clauses"),
)


def read_fixtures(path: Path) -> dict[str, str]:
    """夹具的 id 到 tune/final 分组。"""
    splits: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#") or line.startswith("id\t"):
            continue
        fields = line.split("\t")
        if len(fields) == 5:
            splits[fields[0]] = fields[4]
    return splits


def read_events(path: Path) -> tuple[dict[tuple[str, str], int], list[str]]:
    """事件文件到 (id, stage) → rank，以及格式问题。"""
    events: dict[tuple[str, str], int] = {}
    errors: list[str] = []
    for number, line in enumerate(path.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
        stripped = line.lstrip()
        if not stripped.startswith("EVAL\t"):
            continue
        fields = stripped.split("\t")
        if len(fields) < 4:
            errors.append(f"第 {number} 行字段数 {len(fields)} < 4")
            continue
        case_id, stage, rank = fields[1], fields[2], fields[3]
        if stage not in STAGES:
            errors.append(f"第 {number} 行 stage 未知：{stage}")
            continue
        if not rank.lstrip("-").isdigit():
            errors.append(f"第 {number} 行 rank 不是整数：{rank}")
            continue
        key = (case_id, stage)
        if key in events:
            errors.append(f"第 {number} 行重复事件：{case_id} {stage}")
            continue
        events[key] = int(rank)
    return events, errors


def weighted(rank: int, ratio: float, cutoff: int) -> float:
    """名次分：第 1 名 1 分，之后按 ratio 递减，cutoff 名之外 0 分。"""
    if rank < 1 or rank > cutoff:
        return 0.0
    return ratio ** (rank - 1)


def summarize(ranks: list[int], ratio: float, cutoff: int) -> dict[str, float]:
    """一组事件的 top1、平均名次分与置信区间。"""
    if not ranks:
        return {"n": 0, "top1": 0.0, "score": 0.0, "ci": 0.0, "miss": 0.0, "late": 0.0}
    scores = [weighted(rank, ratio, cutoff) for rank in ranks]
    mean = statistics.fmean(scores)
    ci = 1.96 * statistics.stdev(scores) / math.sqrt(len(scores)) if len(scores) > 1 else 0.0
    return {
        "n": len(ranks),
        "top1": sum(1 for rank in ranks if rank == 1) / len(ranks),
        "score": mean,
        "ci": ci,
        "miss": sum(1 for rank in ranks if rank < 1) / len(ranks),
        "late": sum(1 for rank in ranks if rank > cutoff) / len(ranks),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("events", type=Path, help="回放事件文件")
    parser.add_argument("--fixtures", type=Path, default=FIXTURES)
    parser.add_argument("--ratio", type=float, default=0.5, help="相邻名次的分数比")
    parser.add_argument("--cutoff", type=int, default=4, help="计分的最差名次")
    parser.add_argument("--split", choices=("all", "tune", "final"), default="all")
    parser.add_argument(
        "--overall-stages",
        default=None,
        help="参与 overall 的分组，逗号分隔；不给就按本次跑的那一对主分组",
    )
    parser.add_argument("--json", type=Path, default=None, help="把结果写成 JSON")
    args = parser.parse_args()

    splits = read_fixtures(args.fixtures)
    keep = {case_id for case_id, split in splits.items() if args.split in ("all", split)}
    events, errors = read_events(args.events)
    errors += [f"夹具里没有 id {case_id}" for case_id, _ in events if case_id not in splits]
    if errors:
        for error in errors:
            print(f"INVALID {error}")
        return 2

    result: dict[str, dict[str, float]] = {}
    missing: list[str] = []
    for stage in STAGES:
        ranks = [rank for (case_id, name), rank in events.items() if name == stage and case_id in keep]
        if not ranks:
            continue
        if len(ranks) < len(keep):
            missing.append(f"{stage} 少 {len(keep) - len(ranks)} 条")
        result[stage] = summarize(ranks, args.ratio, args.cutoff)

    if args.overall_stages:
        overall_stages = [name.strip() for name in args.overall_stages.split(",") if name.strip()]
    else:
        overall_stages = next((list(f) for f in FAMILIES if set(f) <= set(result)), [])
        if not overall_stages:
            overall_stages = next((list(f) for f in FAMILIES if set(f) & set(result)), [])
    if not overall_stages:
        missing.append("主分组一条都没有")
    for family in FAMILIES:
        if set(family) & set(result) and not set(family) <= set(result):
            missing.append(f"主分组 {family[0]}/{family[1]} 只跑了一半")
    overall = summarize(
        [
            rank
            for (case_id, stage), rank in events.items()
            if case_id in keep and stage in overall_stages
        ],
        args.ratio,
        args.cutoff,
    )
    if overall_stages:
        result["overall"] = overall

    print(f"{'stage':<20}{'n':>5}{'top1':>9}{'score':>9}{'±ci':>9}{'miss':>8}{'late':>8}")
    for stage, row in result.items():
        print(
            f"{stage:<20}{row['n']:>5.0f}{row['top1']:>9.1%}{row['score']:>9.1%}"
            f"{row['ci']:>9.1%}{row['miss']:>8.1%}{row['late']:>8.1%}"
        )
    print(f"ratio={args.ratio} cutoff={args.cutoff} split={args.split} 夹具 {len(keep)} 条")
    print(
        f"overall 取自 {','.join(overall_stages)}；miss 指不在回放读到的候选窗口内，"
        "late 指在窗口内但排在 cutoff 之后（命中却拿不到分）"
    )

    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(
            json.dumps(
                {"fixtures": str(args.fixtures), "ratio": args.ratio, "cutoff": args.cutoff,
                 "split": args.split, "cases": sorted(keep), "stages": result},
                ensure_ascii=False, indent=2, sort_keys=True,
            ) + "\n",
            encoding="utf-8",
        )

    if missing:
        for line in missing:
            print(f"INCOMPLETE {line}")
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
