#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""用 mozc 词典的词代价给日语词库排权重。

JMdict 的常用度标记只有 ichi1 / news1 / nfNN 几档，同一个编码下词频相近的
（`読む` / `詠む`、`書く` / `描く`）分不开，候选顺序就靠词库行号撞运气。
mozc 的 `dictionary_oss` 每条都带词代价（越小越常用，来自 ipadic 与 mozc 自己的
统计），正好补这一层。

用法：
    # 1. 算出每个词的加分，落一份 tsv 给活用形脚本共用
    python3 dict/build_ja_frequency.py --mozc-dir /path/to/mozc/src/data/dictionary_oss \
        --bonus /tmp/ja_bonus.tsv
    # 2. 重排辞书形词库的权重（原地改 jaroomaji.jmdict.dict.yaml）
    python3 dict/build_ja_frequency.py --mozc-dir ... --reweight
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JMDICT_DICT = ROOT / "engine-rime/src/main/assets/rime-ja/jaroomaji.jmdict.dict.yaml"

# 词代价换算成权重加分：代价越小加分越高，最高 60（词库基数是 40000，远低于假名的 80000）
COST_BASE = 6000
COST_STEP = 100
MAX_BONUS = 60

# 词库基权重：和词库里原有的 4000x 一档对应
BASE_WEIGHT = 40000


def load_costs(mozc_dir: Path) -> dict[str, int]:
    """读 mozc 词典，得到「词形 -> 最低词代价」。"""
    costs: dict[str, int] = {}
    for path in sorted(mozc_dir.glob("dictionary*.txt")):
        with path.open(encoding="utf-8") as handle:
            for line in handle:
                parts = line.rstrip("\n").split("\t")
                if len(parts) < 5:
                    continue
                word, cost = parts[4], parts[3]
                if not word or cost.lstrip("-").isdigit() is False:
                    continue
                value = int(cost)
                if value < 0:
                    continue
                known = costs.get(word)
                if known is None or value < known:
                    costs[word] = value
    return costs


def bonus_of(cost: int) -> int:
    """代价换算成加分。"""
    raw = round((COST_BASE - cost) / COST_STEP)
    return max(0, min(MAX_BONUS, raw))


def write_bonus(costs: dict[str, int], out: Path) -> None:
    """把有加分的词写成 tsv，活用形脚本据此给派生形排权重。"""
    rows = []
    for word, cost in costs.items():
        bonus = bonus_of(cost)
        if bonus > 0:
            rows.append((word, bonus))
    rows.sort()
    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("w", encoding="utf-8") as handle:
        for word, bonus in rows:
            handle.write(f"{word}\t{bonus}\n")
    print(f"有加分的词 {len(rows)} 条 → {out}", file=sys.stderr)


def reweight(costs: dict[str, int], path: Path) -> None:
    """按词代价重写辞书形词库的权重，其它列原样保留。"""
    lines: list[str] = []
    changed = 0
    with path.open(encoding="utf-8") as handle:
        for line in handle:
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3 or not parts[2].lstrip("-").isdigit():
                lines.append(line)
                continue
            word = parts[0]
            old = int(parts[2])
            # 原有的 4000x 一档保留成 1/2 的区分（有没有 JMdict 常用标记）
            tier = max(0, min(2, old - BASE_WEIGHT))
            new = BASE_WEIGHT + bonus_of(costs.get(word, COST_BASE)) + tier
            if new != old:
                changed += 1
            lines.append(f"{word}\t{parts[1]}\t{new}\n")
    path.write_text("".join(lines), encoding="utf-8")
    print(f"重排权重：{changed} 行变动 → {path}", file=sys.stderr)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--mozc-dir", required=True, help="mozc 的 dictionary_oss 目录")
    parser.add_argument("--bonus", help="输出「词形 -> 加分」的 tsv")
    parser.add_argument("--reweight", action="store_true", help="重排辞书形词库的权重")
    parser.add_argument("--dict", default=str(JMDICT_DICT), help="要重排的辞书形词库")
    args = parser.parse_args()

    costs = load_costs(Path(args.mozc_dir))
    print(f"mozc 词条 {len(costs)} 条", file=sys.stderr)
    if args.bonus:
        write_bonus(costs, Path(args.bonus))
    if args.reweight:
        reweight(costs, Path(args.dict))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
