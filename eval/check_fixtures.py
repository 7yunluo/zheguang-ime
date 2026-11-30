#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""校验九键评测夹具：字段数、音节数、数字码、tune/final 分组。

用法：python3 eval/check_fixtures.py [夹具路径]
退出码：0 通过；2 有问题。
"""

from __future__ import annotations

import hashlib
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FIXTURES = ROOT / "eval" / "fixtures" / "t9_cases.tsv"
DICT = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_pinyin_26.dict.yaml"

LETTERS = "abcdefghijklmnopqrstuvwxyz"
DIGITS = "22233344455566677778889999"
KEY = dict(zip(LETTERS, DIGITS))


def dict_readings() -> dict[str, set[str]]:
    """单字到全部合法读音。"""
    readings: dict[str, set[str]] = {}
    body = DICT.read_text(encoding="utf-8").split("\n...\n", 1)[1]
    for line in body.splitlines():
        parts = line.split("\t")
        if len(parts) < 2:
            continue
        text, code = parts[0], parts[1]
        if len(text) == 1 and re.fullmatch(r"[a-z]+", code):
            readings.setdefault(text, set()).add(code)
    return readings


def expected_split(text: str) -> str:
    """按文本定的 tune/final 分组。"""
    return "tune" if hashlib.sha256(text.encode()).digest()[0] % 2 == 0 else "final"


def keys_of(syllables: list[str]) -> str:
    """音节串的九键数字码。"""
    return "".join(KEY[c] for syllable in syllables for c in syllable)


def main() -> int:
    if len(sys.argv) > 1 and sys.argv[1] in ("-h", "--help"):
        print(__doc__.strip())
        return 0
    path = Path(sys.argv[1]) if len(sys.argv) > 1 else FIXTURES
    readings = dict_readings()
    errors: list[str] = []
    seen: set[str] = set()
    tune = final = 0

    lines = [line for line in path.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    header, rows = lines[0].split("\t"), lines[1:]
    if header != ["id", "text", "pinyin", "keys", "split"]:
        return _fail([f"表头应为 id/text/pinyin/keys/split，实际 {header}"])

    for number, line in enumerate(rows, 2):
        fields = line.split("\t")
        if len(fields) != 5:
            errors.append(f"第 {number} 行字段数 {len(fields)} != 5")
            continue
        case_id, text, pinyin, keys, split = fields
        if case_id in seen:
            errors.append(f"第 {number} 行 id 重复：{case_id}")
        seen.add(case_id)
        syllables = pinyin.split(" ")
        if len(syllables) != len(text):
            errors.append(f"{case_id} {text}：音节数 {len(syllables)} != 字数 {len(text)}")
            continue
        for char, syllable in zip(text, syllables):
            allowed = readings.get(char)
            if not allowed:
                errors.append(f"{case_id} {text}：音节表里没有「{char}」")
            elif syllable not in allowed:
                errors.append(f"{case_id} {text}：「{char}」没有读音 {syllable}（合法：{sorted(allowed)}）")
        want = keys_of(syllables)
        if keys != want:
            errors.append(f"{case_id} {text}：数字码 {keys} != 期望 {want}")
        if any(c not in "23456789" for c in keys):
            errors.append(f"{case_id} {text}：数字码含 2-9 之外的字符：{keys}")
        if split != expected_split(text):
            errors.append(f"{case_id} {text}：分组 {split} != 期望 {expected_split(text)}")
        tune += split == "tune"
        final += split == "final"

    if errors:
        return _fail(errors)
    print(f"{path} 通过：{len(rows)} 条（tune {tune} / final {final}）")
    return 0


def _fail(errors: list[str]) -> int:
    """打印问题并按「证据无效」退出。"""
    for error in errors:
        print(f"FAIL {error}")
    print(f"{len(errors)} 个问题")
    return 2


if __name__ == "__main__":
    sys.exit(main())
