#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从随包粤拼词库的码列抽出音节表，给 `:core` 的 `YueSyllables` 用。

词库里每个词条的码是空格分开的带调音节（`nei5 hou2`），去掉结尾的声调数字就是音节本身。
产物 `core/src/main/resources/yue_syllables.txt`：一行一个音节，纯 ASCII 小写，已排序。

默认只取单字表与词组表的码列：杂项表（lettered）里是英文借词的粤化转写（`feel`、`iks`、
`plen`），不是粤拼音节，混进最长匹配表只会把输入切错；短语表与地名表的上游词条没有码列。
需要连杂项表一起收时给 `--tables chars,words,lettered`。

用法：
    python3 dict/build_yue_syllables.py
    python3 dict/build_yue_syllables.py --tables chars,words,lettered
"""

from __future__ import annotations

import argparse
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DICT_FILE = ROOT / "engine-rime/src/main/assets/rime-yue/zheguang_jyutping.dict.yaml"
OUTPUT = ROOT / "core/src/main/resources/yue_syllables.txt"

# 合并词库里每一段的来源标注行，形如 `# ===== jyut6ping3.chars.dict.yaml（单字表）=====`
SECTION_PREFIX = "# ===== "

# 默认取哪几段：单字表与词组表的码列
DEFAULT_TABLES = ("chars", "words")

TONE_TRAILING = re.compile(r"[1-6]$")
SYLLABLE = re.compile(r"[a-z]+")


def section_name(line: str) -> str | None:
    """段标注行给出这段来自哪张表（`chars` / `words` / `lettered` …）。"""
    if not line.startswith(SECTION_PREFIX):
        return None
    rest = line[len(SECTION_PREFIX) :].strip()
    if not rest.startswith("jyut6ping3."):
        return None
    tail = rest[len("jyut6ping3.") :]
    return tail.split(".", 1)[0].strip()


def collect(path: Path, tables: set[str]) -> tuple[list[str], dict[str, int]]:
    """按段读词条码列，返回排好序的音节表与每段的词条数。"""
    syllables: set[str] = set()
    counts: dict[str, int] = {}
    in_body = False
    current = ""
    for line in path.read_text(encoding="utf-8").splitlines():
        if not in_body:
            if line.strip() == "...":
                in_body = True
            continue
        name = section_name(line)
        if name is not None:
            current = name
            continue
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        counts[current] = counts.get(current, 0) + 1
        if current not in tables:
            continue
        columns = line.split("\t")
        if len(columns) < 2:
            continue
        for token in columns[1].split(" "):
            base = TONE_TRAILING.sub("", token)
            if base and SYLLABLE.fullmatch(base):
                syllables.add(base)
    return sorted(syllables), counts


def shown(path: Path) -> str:
    """相对仓库根打印路径，仓库外就用绝对路径。"""
    try:
        return str(path.relative_to(ROOT))
    except ValueError:
        return str(path)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dict", type=Path, default=DICT_FILE, help="合并后的粤拼词库")
    parser.add_argument("--output", type=Path, default=OUTPUT, help="音节表输出路径")
    parser.add_argument(
        "--tables",
        default=",".join(DEFAULT_TABLES),
        help="取哪几段的码列，逗号分隔（chars / words / lettered）",
    )
    args = parser.parse_args()

    tables = {name.strip() for name in args.tables.split(",") if name.strip()}
    syllables, counts = collect(args.dict, tables)

    for name in sorted(counts):
        mark = "取码列" if name in tables else "跳过"
        print(f"{name or '(开头)':<10} {counts[name]:>8} 条  {mark}")
    if not syllables:
        raise SystemExit(f"{args.dict} 里一条音节都没抽到，检查 --tables 与词库文件")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(syllables) + "\n", encoding="utf-8")
    single = sum(1 for item in syllables if len(item) == 1)
    print(f"\n{shown(args.output)}: {len(syllables)} 个音节（{single} 个单字母）")


if __name__ == "__main__":
    main()
