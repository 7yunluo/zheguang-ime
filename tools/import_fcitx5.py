#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""把本机 fcitx5（Rime）的词库转成晢珖输入法的用户词表。

输入两份数据：

* Rime 的 userdb 导出（全拼 + 词 + 次数），一般是
  `~/.local/share/fcitx5/rime/sync/<id>/xxxx.userdb.txt`
* Rime 的自定义短语表（词 + 小鹤双拼码 + 权重），一般是
  `~/.local/share/fcitx5/rime/custom_phrase_double.txt`

输出 `词<TAB>拼音<TAB>次数`，可以直接喂给设置页的「导入词库」，
或者 push 到 `files/userdict/user_words.txt`。

用法::

    python3 tools/import_fcitx5.py --out /tmp/user_words.txt
"""

from __future__ import annotations

import argparse
import glob
import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
DEFAULT_DICT = REPO / "engine-rime/src/main/assets/rime/zheguang_pinyin.dict.yaml"

# 小鹤双拼：声母键与韵母键，与 engine/DoublePinyin.kt 的 XIAOHE_FINALS 一致
INITIALS = {"v": "zh", "i": "ch", "u": "sh"}
FINALS = {
    "a": "a", "o": "o", "e": "e",
    "d": "ai", "w": "ei", "c": "ao", "z": "ou",
    "j": "an", "f": "en", "h": "ang", "g": "eng", "r": "er",
    "i": "i", "x": "ia", "p": "ie", "n": "iao", "q": "iu",
    "m": "ian", "b": "in", "l": "iang", "k": "ing", "s": "iong",
    "u": "u", "y": "un", "v": "v", "t": "ue",
}
# 韵母键对应的全部候选（l/k/r/s/v 一个键对应多个韵母）
FINALS_ALL = {
    "a": ["a"], "o": ["o", "uo"], "e": ["e"], "d": ["ai"], "w": ["ei"],
    "c": ["ao"], "z": ["ou"], "j": ["an"], "f": ["en"], "h": ["ang"],
    "g": ["eng"], "r": ["er", "uan"], "i": ["i"],
    "x": ["ia", "ua"], "p": ["ie"], "n": ["iao"], "q": ["iu"],
    "m": ["ian"], "b": ["in"], "l": ["iang", "uang"], "k": ["ing", "uai"],
    "s": ["iong", "ong"], "u": ["u"], "y": ["un"], "v": ["v", "ui"],
    "t": ["ue", "ve"],
}
# 零声母音节的双拼写法
ZERO = {
    "aa": "a", "oo": "o", "ee": "e", "ai": "ai", "ei": "ei",
    "ao": "ao", "ou": "ou", "an": "an", "en": "en",
    "ah": "ang", "eg": "eng", "er": "er",
}

CJK = re.compile(r"[一-鿿]")
COUNT = re.compile(r"c=(\d+)")


def load_syllables(path: Path) -> set[str]:
    """从随包词典里收集合法音节。"""
    syllables = set()
    started = False
    with path.open(encoding="utf-8") as handle:
        for line in handle:
            if not started:
                started = line.strip() == "..."
                continue
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 2:
                continue
            for token in fields[1].split():
                if token.isascii() and token.isalpha() and token.islower():
                    syllables.add(token)
    return syllables


def decode_chunk(chunk: str, syllables: set[str]) -> list[str]:
    """两字母的双拼码转成一个音节的候选。"""
    if chunk in ZERO and ZERO[chunk] in syllables:
        return [ZERO[chunk]]
    first, second = chunk[0], chunk[1]
    initial = INITIALS.get(first, first if first.isalpha() else first)
    candidates = []
    for final in FINALS_ALL.get(second, []):
        syllable = initial + final
        if syllable in syllables:
            candidates.append(syllable)
    # 零声母：韵母自己打头，例如 ang 打成 ah 之外也可能打成 ag
    if first in "aeo":
        for final in FINALS_ALL.get(second, []):
            if final.startswith(first) and final in syllables:
                candidates.append(final)
    return candidates


def decode_code(code: str, word: str, syllables: set[str]) -> str | None:
    """把整串双拼码解码成音节，按词长切分。"""
    code = code.strip().lower()
    if not code.isalpha() or len(code) != len(word) * 2:
        return None
    result: list[str] = []
    for index in range(0, len(code), 2):
        candidates = decode_chunk(code[index:index + 2], syllables)
        if not candidates:
            return None
        result.append(candidates[0])
    return " ".join(result)


def parse_userdb(paths: list[Path]) -> list[tuple[str, str, int]]:
    """读 Rime userdb 导出：全拼、词、次数。"""
    entries = []
    for path in paths:
        with path.open(encoding="utf-8", errors="ignore") as handle:
            for line in handle:
                if line.startswith("#"):
                    continue
                fields = line.rstrip("\n").split("\t")
                if len(fields) < 2:
                    continue
                pinyin = fields[0].strip()
                word = fields[1].strip()
                if not CJK.search(word) or not pinyin:
                    continue
                match = COUNT.search(fields[2]) if len(fields) > 2 else None
                entries.append((word, pinyin, int(match.group(1)) if match else 1))
    return entries


def parse_custom(path: Path, syllables: set[str]) -> tuple[list[tuple[str, str, int]], int]:
    """读自定义短语表：词、双拼码、权重。"""
    entries = []
    skipped = 0
    with path.open(encoding="utf-8", errors="ignore") as handle:
        for line in handle:
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 2:
                continue
            word = fields[0].strip()
            if not word or not all(CJK.match(char) for char in word):
                continue
            pinyin = decode_code(fields[1], word, syllables)
            if pinyin is None:
                skipped += 1
                continue
            weight = fields[2].strip() if len(fields) > 2 else "1"
            entries.append((word, pinyin, int(weight) if weight.isdigit() else 1))
    return entries, skipped


def main() -> int:
    parser = argparse.ArgumentParser(description="fcitx5 词库转晢珖用户词表")
    parser.add_argument(
        "--rime-userdb",
        action="append",
        default=None,
        help="Rime userdb 导出文件，可重复；默认取 ~/.local/share/fcitx5/rime/sync/*/*.userdb.txt",
    )
    parser.add_argument(
        "--custom-phrase",
        default=str(Path.home() / ".local/share/fcitx5/rime/custom_phrase_double.txt"),
        help="Rime 自定义短语表（小鹤双拼码）",
    )
    parser.add_argument("--dict", default=str(DEFAULT_DICT), help="随包词典，用来校验音节")
    parser.add_argument("--out", default="user_words.txt", help="输出文件")
    args = parser.parse_args()

    syllables = load_syllables(Path(args.dict))
    if not syllables:
        print("没能从词典里读到音节表", file=sys.stderr)
        return 1

    if args.rime_userdb:
        userdb_paths = [Path(item) for item in args.rime_userdb]
    else:
        pattern = str(Path.home() / ".local/share/fcitx5/rime/sync/*/*.userdb.txt")
        userdb_paths = [Path(item) for item in glob.glob(pattern)]

    merged: dict[tuple[str, str], int] = {}
    total_userdb = 0
    for word, pinyin, count in parse_userdb(userdb_paths):
        total_userdb += 1
        key = (word, " ".join(pinyin.lower().split()))
        merged[key] = max(merged.get(key, 0), count)

    custom, skipped = parse_custom(Path(args.custom_phrase), syllables)
    for word, pinyin, count in custom:
        key = (word, pinyin)
        merged[key] = max(merged.get(key, 0), count)

    lines = [
        f"{word}\t{pinyin}\t{max(1, min(count, 9_999_999))}"
        for (word, pinyin), count in sorted(merged.items())
    ]
    Path(args.out).write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"userdb {total_userdb} 条（{len(userdb_paths)} 个文件）")
    print(f"自定义短语 {len(custom)} 条，解码失败 {skipped} 条")
    print(f"合并后 {len(lines)} 条 → {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
