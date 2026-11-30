#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""配对比较两份九键回放事件，判断改动是变好还是变坏。

用法：python3 eval/compare.py <基线事件> <新事件> [--fixtures 夹具] [--ratio 0.5] [--cutoff 4]
                              [--split all|tune|final] [--json 输出]
退出码：0 通过；2 证据无效（两侧用例不同）；1 有分组退步；3 有分组没跑完。
优先级 2 > 1 > 3 > 0。
"""

from __future__ import annotations

import argparse
import json
import math
import statistics
import sys
from pathlib import Path

from score import FIXTURES, STAGES, read_events, read_fixtures, weighted


def compare(baseline: list[int], fresh: list[int], ratio: float, cutoff: int) -> dict[str, float]:
    """两组配对的平均名次分差与置信区间。"""
    if not baseline:
        return {"n": 0, "delta": 0.0, "ci": 0.0}
    old = [weighted(rank, ratio, cutoff) for rank in baseline]
    new = [weighted(rank, ratio, cutoff) for rank in fresh]
    diffs = [b - a for a, b in zip(old, new)]
    mean = statistics.fmean(diffs)
    ci = 1.96 * statistics.stdev(diffs) / math.sqrt(len(diffs)) if len(diffs) > 1 else 0.0
    return {"n": len(diffs), "delta": mean, "ci": ci}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("fresh", type=Path)
    parser.add_argument("--fixtures", type=Path, default=FIXTURES)
    parser.add_argument("--ratio", type=float, default=0.5)
    parser.add_argument("--cutoff", type=int, default=4)
    parser.add_argument("--split", choices=("all", "tune", "final"), default="all")
    parser.add_argument(
        "--overall-stages",
        default="immediate_chars,immediate_clauses",
        help="参与 overall 的分组，逗号分隔",
    )
    parser.add_argument("--json", type=Path, default=None)
    args = parser.parse_args()

    splits = read_fixtures(args.fixtures)
    keep = {case_id for case_id, split in splits.items() if args.split in ("all", split)}
    old_events, old_errors = read_events(args.baseline)
    new_events, new_errors = read_events(args.fresh)
    errors = old_errors + new_errors

    old_cases = {case_id for case_id, _ in old_events if case_id in keep}
    new_cases = {case_id for case_id, _ in new_events if case_id in keep}
    errors += [f"基线缺 {case_id}" for case_id in sorted(new_cases - old_cases)]
    errors += [f"新跑缺 {case_id}" for case_id in sorted(old_cases - new_cases)]
    if errors:
        for error in errors:
            print(f"INVALID {error}")
        return 2

    rows: dict[str, dict[str, float]] = {}
    regressed: list[str] = []
    incomplete: list[str] = []
    transitions: dict[str, int] = {}
    for stage in STAGES:
        if not any((case_id, stage) in old_events | new_events for case_id in old_cases):
            continue
        pairs = [
            (old_events[(case_id, stage)], new_events[(case_id, stage)])
            for case_id in sorted(old_cases)
            if (case_id, stage) in old_events and (case_id, stage) in new_events
        ]
        if len(pairs) < len(old_cases):
            incomplete.append(f"{stage} 两边配上的只有 {len(pairs)}/{len(old_cases)} 条")
        if not pairs:
            continue
        row = compare([a for a, _ in pairs], [b for _, b in pairs], args.ratio, args.cutoff)
        row["fixed"] = sum(1 for a, b in pairs if b == 1 and a != 1)
        row["broke"] = sum(1 for a, b in pairs if a == 1 and b != 1)
        rows[stage] = row
        for a, b in pairs:
            key = f"{a if a >= 1 else '-'}->{b if b >= 1 else '-'}"
            transitions[key] = transitions.get(key, 0) + 1

    overall_stages = {name.strip() for name in args.overall_stages.split(",") if name.strip()}
    overall_pairs = [
        (old_events[(case_id, stage)], new_events[(case_id, stage)])
        for case_id in sorted(old_cases)
        for stage in sorted(overall_stages)
        if (case_id, stage) in old_events and (case_id, stage) in new_events
    ]
    if overall_pairs:
        rows["overall"] = compare(
            [a for a, _ in overall_pairs], [b for _, b in overall_pairs], args.ratio, args.cutoff
        )

    print(f"{'stage':<20}{'n':>5}{'delta':>10}{'±ci':>9}{'fixed':>7}{'broke':>7}")
    for stage, row in rows.items():
        print(
            f"{stage:<20}{row['n']:>5.0f}{row['delta']:>+10.1%}{row['ci']:>9.1%}"
            f"{row.get('fixed', 0):>7.0f}{row.get('broke', 0):>7.0f}"
        )
        if row["delta"] < -row["ci"]:
            regressed.append(stage)
    top = sorted(transitions.items(), key=lambda kv: (-kv[1], kv[0]))[:8]
    print("名次迁移 " + "  ".join(f"{key}×{count}" for key, count in top))
    print(f"ratio={args.ratio} cutoff={args.cutoff} split={args.split} 夹具 {len(keep)} 条")

    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(
            json.dumps(
                {"ratio": args.ratio, "cutoff": args.cutoff, "split": args.split,
                 "stages": rows, "transitions": transitions},
                ensure_ascii=False, indent=2, sort_keys=True,
            ) + "\n",
            encoding="utf-8",
        )

    if regressed:
        print("REGRESSED " + " ".join(regressed))
        return 1
    if incomplete:
        for line in incomplete:
            print(f"INCOMPLETE {line}")
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
