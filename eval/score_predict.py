#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""联想整链路评测的打分与配对比较。

事件（每行一个，`PredictionEval` 打出）：
    EVAL<TAB>id<TAB>config<TAB>rank<TAB>候选|候选|…
`rank` 从 1 起、目标不在联想行里记 -1；`config` 是一组融合参数的代号
（`full` / `old_max` / `cont_only` / `rime_only` / `no_wholeword`）。

指标：`top1` / `top3` / `top5` / `hit8`、多字词前三与名次分 `ratio**(rank-1)`（默认 ratio=0.5、cutoff=8），
外加 1.96·σ/√n 的置信区间。`overall` 只认 `full`。

用法：
  python3 eval/score_predict.py <事件文件> [--probes 夹具] [--baseline 目录]
                                [--ratio 0.5] [--cutoff 8] [--split all|tune|final]
                                [--json 输出]
退出码：0 通过；1 `full` 退步；2 证据无效（夹具或配置对不上）；3 门禁没跑完。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import statistics
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PROBES = ROOT / "eval" / "fixtures" / "prediction_cases.tsv"

# 默认必须有这几组，缺一组就说明评测没跑完
REQUIRED = ("full",)
# 参考组：与 overall 一起报，方便看各路的贡献
REFERENCE = ("old_max", "cont_only", "rime_only", "no_wholeword")


def read_probes(path: Path) -> dict[str, tuple[str, str]]:
    """探针 id → (split, 目标词)。"""
    probes: dict[str, tuple[str, str]] = {}
    with path.open(encoding="utf-8") as handle:
        for line in handle:
            if line.startswith("#") or not line.strip():
                continue
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 6 or fields[0] == "id":
                continue
            probes[fields[0]] = fields[5], fields[4]
    return probes


def read_events(path: Path) -> dict[str, dict[str, int]]:
    """config → {探针 id: 名次}。"""
    events: dict[str, dict[str, int]] = {}
    with path.open(encoding="utf-8") as handle:
        for line in handle:
            if not line.startswith("EVAL\t"):
                continue
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 4:
                continue
            probe_id, config, rank = fields[1], fields[2], fields[3]
            try:
                events.setdefault(config, {})[probe_id] = int(rank)
            except ValueError:
                continue
    return events


def rank_score(rank: int, ratio: float, cutoff: int) -> float:
    if rank < 1 or rank > cutoff:
        return 0.0
    return ratio ** (rank - 1)


def summarize(ranks: list[int], ratio: float, cutoff: int) -> dict:
    total = len(ranks)
    if total == 0:
        return {"n": 0}
    scores = [rank_score(rank, ratio, cutoff) for rank in ranks]
    mean = statistics.fmean(scores)
    deviation = statistics.pstdev(scores) if total > 1 else 0.0
    return {
        "n": total,
        "top1": sum(1 for rank in ranks if rank == 1) / total,
        "top3": sum(1 for rank in ranks if 1 <= rank <= 3) / total,
        "top5": sum(1 for rank in ranks if 1 <= rank <= 5) / total,
        "hit8": sum(1 for rank in ranks if 1 <= rank <= cutoff) / total,
        "miss": sum(1 for rank in ranks if rank < 1) / total,
        "score": mean,
        "ci": 1.96 * deviation / math.sqrt(total),
    }


def paired_score(baseline: dict[str, int], current: dict[str, int], ratio: float, cutoff: int) -> dict:
    ids = sorted(set(baseline) & set(current))
    if not ids:
        return {"n": 0}
    deltas = [
        rank_score(current[probe], ratio, cutoff) - rank_score(baseline[probe], ratio, cutoff)
        for probe in ids
    ]
    mean = statistics.fmean(deltas)
    deviation = statistics.pstdev(deltas) if len(deltas) > 1 else 0.0
    fixed = sum(1 for probe in ids if baseline[probe] < 1 <= current[probe])
    broke = sum(1 for probe in ids if current[probe] < 1 <= baseline[probe])
    return {
        "n": len(ids),
        "delta": mean,
        "ci": 1.96 * deviation / math.sqrt(len(deltas)),
        "fixed": fixed,
        "broke": broke,
    }


def fixture_hash(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("events", type=Path)
    parser.add_argument("--probes", type=Path, default=PROBES)
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--ratio", type=float, default=0.5)
    parser.add_argument("--cutoff", type=int, default=8)
    parser.add_argument("--split", choices=("all", "tune", "final"), default="all")
    parser.add_argument("--json", type=Path)
    parser.add_argument("--baseline-name", default="score.json", help="基线目录里的文件名")
    parser.add_argument(
        "--require",
        default=",".join(REQUIRED),
        help="必须有的 config（逗号分隔），第一个当 overall 做退步判定",
    )
    args = parser.parse_args()

    if not args.events.is_file():
        print(f"INCOMPLETE 没有事件文件：{args.events}", file=sys.stderr)
        return 3
    probes = read_probes(args.probes)
    events = read_events(args.events)
    required = [item for item in args.require.split(",") if item]
    missing = [config for config in required if config not in events]
    if missing:
        print(f"INCOMPLETE 缺配置：{', '.join(missing)}", file=sys.stderr)
        return 3
    keep = {
        probe for probe, (split, _) in probes.items()
        if args.split == "all" or split == args.split
    }
    for config in required:
        missing_ids = keep.difference(events[config])
        if not keep or missing_ids:
            print(f"INCOMPLETE {config} 缺少 {len(missing_ids)} / {len(keep)} 条探针", file=sys.stderr)
            return 3
    events = {
        config: {probe: rank for probe, rank in ranks.items() if probe in keep}
        for config, ranks in events.items()
    }
    summary = {}
    for config, ranks in events.items():
        metrics = summarize(list(ranks.values()), args.ratio, args.cutoff)
        multi = [rank for probe, rank in ranks.items() if len(probes[probe][1]) >= 2]
        metrics["multi_n"] = len(multi)
        metrics["multi_top3"] = sum(1 <= rank <= 3 for rank in multi) / len(multi) if multi else None
        summary[config] = metrics
    result = {
        "probes_sha256": fixture_hash(args.probes),
        "split": args.split,
        "ratio": args.ratio,
        "cutoff": args.cutoff,
        "metrics": summary,
        "ranks": {config: events[config] for config in sorted(events)},
    }

    print(f"{'config':<14}{'n':>6}{'top1':>8}{'top3':>8}{'top5':>8}{'multi@3':>9}{'hit8':>8}{'miss':>8}{'score':>9}{'±':>8}")
    overall = required[0]
    for config in sorted(summary, key=lambda name: (name != overall, name)):
        metric = summary[config]
        if not metric.get("n"):
            continue
        multi_top3 = "-" if metric["multi_top3"] is None else f"{metric['multi_top3']:.1%}"
        print(
            f"{config:<14}{metric['n']:>6}{metric['top1']:>8.1%}{metric['top3']:>8.1%}"
            f"{metric['top5']:>8.1%}{multi_top3:>9}"
            f"{metric['hit8']:>8.1%}{metric['miss']:>8.1%}{metric['score']:>9.4f}{metric['ci']:>8.4f}"
        )

    for config in REFERENCE:
        if config in summary and summary[overall].get("n") and summary[config].get("n"):
            gap = summary[overall]["score"] - summary[config]["score"]
            print(f"  {overall} − {config}: {gap:+.4f}")

    status = 0
    if args.baseline:
        baseline_file = args.baseline / args.baseline_name
        if not baseline_file.is_file():
            print(f"没有基线（{baseline_file}），本次结果可存为基线", file=sys.stderr)
        else:
            baseline = json.loads(baseline_file.read_text(encoding="utf-8"))
            if baseline.get("probes_sha256") != result["probes_sha256"]:
                print("INVALID 夹具变了，旧基线不可比（重跑一次基线）", file=sys.stderr)
                return 2
            comparisons = {}
            for config, ranks in sorted(events.items()):
                delta = paired_score(baseline.get("ranks", {}).get(config, {}), ranks, args.ratio, args.cutoff)
                if delta.get("n"):
                    comparisons[config] = delta
            result["compare"] = comparisons
            print("\n与基线比较（名次分 delta，正数=变好）：")
            for config in sorted(comparisons, key=lambda name: (name != overall, name)):
                delta = comparisons[config]
                print(
                    f"  {config:<14}{delta['delta']:+.4f} ± {delta['ci']:.4f}"
                    f"  fixed={delta['fixed']} broke={delta['broke']} n={delta['n']}"
                )
            primary = comparisons.get(overall)
            if primary and primary["delta"] < 0 and abs(primary["delta"]) > primary["ci"]:
                print(f"REGRESSION overall（{overall}）显著退步", file=sys.stderr)
                status = 1

    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"\n结果写到 {args.json}")
    return status


if __name__ == "__main__":
    raise SystemExit(main())
