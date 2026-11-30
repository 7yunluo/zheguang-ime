#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 rime-ice 的英文词库与中英混输词表生成 rime 用的 mixed/en.txt 与 mixed/cn_en.txt。

词面（哪些词进表）用 rime-ice 的 `en.dict.yaml` + `en_ext.dict.yaml`，权重用我们的
`english_words.txt` 词频。**不要**把词面换成词频表：词频表来自字幕语料，含大量碎词
（`hel` 排在第 14,249 位、`wom` 之类），进了混输表就会在拼音模式下把整码英文顶到中文前面
（`MixedInputSmokeTest.partialPinyinKeepsChineseFirst` 就是钉这个的）。
"""

from __future__ import annotations

import argparse
import math
import re
import urllib.request
from pathlib import Path

SOURCE_TEMPLATE = "https://raw.githubusercontent.com/iDvel/rime-ice/main/en_dicts/{name}"
CACHE_DIR = Path("/tmp/rime-ice-mixed")
ROOT = Path(__file__).resolve().parent.parent
MIXED_DIR = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "mixed"
EN_OUTPUT = MIXED_DIR / "en.txt"
CN_EN_OUTPUT = MIXED_DIR / "cn_en.txt"
FREQ_FILE = ROOT / "engine" / "src" / "main" / "resources" / "english_words.txt"
PINYIN_DICT = (
    ROOT / "dict" / "zheguang_pinyin.dict.yaml"
)

# 英文词库：正经单词 + 缩写与互联网词
EN_TABLES = ("en.dict.yaml", "en_ext.dict.yaml")
CN_EN_TABLE = "cn_en.txt"

EN_HEADER = """\
# Rime mixed english table
# 格式：词<TAB>权重（数据由 dict/build_mixed.py 生成）
# 词面来自 rime-ice 的 en.dict / en_ext.dict（GPL-3.0），权重来自 english_words.txt（CC BY-SA 4.0）
"""
CN_EN_HEADER = """\
# Rime mixed cn_en table
# 格式：词<TAB>块 块 …<TAB>块类型（p 拼音音节，l 拉丁字母段）
# 数据由 dict/build_mixed.py 生成，来源 rime-ice，GPL-3.0
"""

# 两字母词只留缩写（OK、TV、AI），另放行这两个常用小写词
TWO_LETTER_WHITELIST = {"ok", "hi"}
# 词面允许的形状：纯字母，或带撇号的缩写（don't）；其余符号、空格、点一律不要
WORD_FORM = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*")
# 阿拉伯数字的读音，每位数占一个音节
DIGIT_READINGS = ("ling", "yi", "yao", "er", "liang", "san", "si", "wu", "liu", "qi", "ba", "jiu")
# 英文权重的对数刻度上限
MAX_WEIGHT = 1000


def fetch(name: str, source: Path | None) -> Path:
    """取一张 rime-ice 数据文件：有本地副本就读本地，否则下载到 /tmp。"""
    if source is not None:
        return source / "en_dicts" / name
    cached = CACHE_DIR / "en_dicts" / name
    if not cached.exists():
        cached.parent.mkdir(parents=True, exist_ok=True)
        url = SOURCE_TEMPLATE.format(name=name)
        print(f"下载 {url}")
        urllib.request.urlretrieve(url, cached)
    return cached


def read_en_dict(path: Path) -> list[str]:
    """读英文词库正文的词面（第一列）。"""
    words: list[str] = []
    in_body = False
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            word = line.split("\t")[0].strip()
            if word:
                words.append(word)
    return words


def read_cn_en(path: Path) -> list[tuple[str, str]]:
    """读中英混输词表的 词、编码 两列。"""
    rows: list[tuple[str, str]] = []
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 2:
                continue
            word, code = fields[0].strip(), fields[1].strip()
            if word and code:
                rows.append((word, code))
    return rows


def read_freqs(path: Path) -> dict[str, int]:
    """读英文词频表：`词<TAB>词频`。"""
    freqs: dict[str, int] = {}
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            fields = line.rstrip("\n").split("\t")
            if len(fields) != 2:
                continue
            try:
                freqs[fields[0]] = int(fields[1])
            except ValueError:
                continue
    return freqs


def read_char_readings(path: Path) -> dict[str, list[str]]:
    """读单字读音表：字 → 音节列表，取不到的音节长的排前面。"""
    readings: dict[str, list[str]] = {}
    in_body = False
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 2:
                continue
            word, code = fields[0].strip(), fields[1].strip()
            if len(word) != 1:
                continue
            syllables = [part for part in code.lower().split() if part]
            if not syllables or any(ch not in "abcdefghijklmnopqrstuvwxyz" for ch in "".join(syllables)):
                continue
            readings.setdefault(word, []).extend(syllables)
    for syllables in readings.values():
        syllables.sort(key=len, reverse=True)
    return readings


def english_code(word: str) -> str:
    """英文词面的编码：转小写后只留 a-z。"""
    return "".join(ch for ch in word.lower() if "a" <= ch <= "z")


def is_hanzi(char: str) -> bool:
    return (
        "㐀" <= char <= "䶿"
        or "一" <= char <= "鿿"
        or "豈" <= char <= "﫿"
        or "\U00020000" <= char <= "\U0002ffff"
    )


def split_blocks(word: str) -> list[tuple[str, str]]:
    """词面切成块：汉字、单个数字、连续的拉丁字母段，其余符号丢掉。"""
    blocks: list[tuple[str, str]] = []
    index = 0
    while index < len(word):
        char = word[index]
        if char.isascii() and char.isdigit():
            blocks.append(("d", char))
            index += 1
        elif char.isascii() and char.isalpha():
            end = index
            while end < len(word) and word[end].isascii() and word[end].isalpha():
                end += 1
            blocks.append(("l", word[index:end].lower()))
            index = end
        elif is_hanzi(char):
            blocks.append(("h", char))
            index += 1
        else:
            index += 1
    return blocks


def align(
    blocks: list[tuple[str, str]], code: str, readings: dict[str, list[str]]
) -> list[str] | None:
    """把编码按块切分对齐到词面；对不齐返回 None。"""
    options: list[list[str]] = []
    for kind, text in blocks:
        if kind == "l":
            options.append([text])
        elif kind == "d":
            options.append(list(DIGIT_READINGS))
        else:
            options.append(readings.get(text, []))
    failed: set[tuple[int, int]] = set()

    def walk(pos: int, index: int, picked: list[str]) -> list[str] | None:
        if pos == len(blocks):
            return picked if index == len(code) else None
        key = (pos, index)
        if key in failed:
            return None
        for option in options[pos]:
            if option and code.startswith(option, index):
                found = walk(pos + 1, index + len(option), picked + [option])
                if found is not None:
                    return found
        failed.add(key)
        return None

    return walk(0, 0, [])


def build_english(source: Path | None, freqs: dict[str, int]) -> tuple[list[tuple[str, int]], dict[str, int]]:
    """生成英文词、权重与过滤统计。"""
    top = max(freqs.values()) if freqs else 0
    log_top = math.log(top + 1) if top > 1 else 0.0
    dropped = {
        "含数字": 0,
        "词面含符号": 0,
        "编码短于两位": 0,
        "两字母非缩写": 0,
        "撞码让位": 0,
        "大小写重复": 0,
    }
    seen: set[str] = set()
    candidates: list[tuple[str, int, str]] = []
    surface: list[str] = []
    for name in EN_TABLES:
        surface += read_en_dict(fetch(name, source))
    for raw in surface:
        word = raw.strip()
        if not word or word in seen:
            continue
        if any(ch.isascii() and ch.isdigit() for ch in word):
            dropped["含数字"] += 1
            continue
        if not WORD_FORM.fullmatch(word):
            dropped["词面含符号"] += 1
            continue
        code = english_code(word)
        if len(code) < 2:
            dropped["编码短于两位"] += 1
            continue
        if len(code) == 2 and code not in TWO_LETTER_WHITELIST and not any(
            ch.isupper() for ch in word
        ):
            dropped["两字母非缩写"] += 1
            continue
        freq = freqs.get(code, 0)
        weight = 1 if freq <= 0 or log_top <= 0 else max(
            1, round(MAX_WEIGHT * math.log(freq + 1) / log_top)
        )
        seen.add(word)
        candidates.append((word, weight, code))
    # 撇号词抹掉撇号后与真词同码时让位给真词（he'll → hell、we're → were）
    plain = {code for word, _, code in candidates if "'" not in word and "’" not in word}
    # 同一编码的大小写两种写法只留一条，优先全小写（Sir/sir、May/may 不重复占候选位）
    by_code: dict[str, tuple[str, int]] = {}
    for word, weight, code in candidates:
        if code in plain and ("'" in word or "’" in word):
            dropped["撞码让位"] += 1
            continue
        kept = by_code.get(code)
        if kept is None:
            by_code[code] = (word, weight)
            continue
        dropped["大小写重复"] += 1
        if word.islower() and not kept[0].islower():
            by_code[code] = (word, weight)
    rows: list[tuple[str, int]] = list(by_code.values())
    rows.sort(key=lambda row: (-row[1], row[0]))
    return rows, dropped


def build_cn_en(source: Path | None, readings: dict[str, list[str]]) -> tuple[list[tuple[str, str, str]], list[str]]:
    """生成混词的块与块类型，并返回对不齐被跳过的词。"""
    rows: list[tuple[str, str, str]] = []
    skipped: list[str] = []
    seen: set[str] = set()
    for word, code in read_cn_en(fetch(CN_EN_TABLE, source)):
        if code != code.lower():
            # 同一个词的大小写两条编码，只留全小写那条
            continue
        if word in seen:
            continue
        blocks = split_blocks(word)
        if not blocks:
            skipped.append(word)
            continue
        syllables = align(blocks, code, readings)
        if syllables is None:
            skipped.append(word)
            continue
        kinds = "".join("l" if kind == "l" else "p" for kind, _ in blocks)
        seen.add(word)
        rows.append((word, " ".join(syllables), kinds))
    rows.sort(key=lambda row: row[0])
    return rows, skipped


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--source", type=Path, help="本地 rime-ice 仓库目录（缺省下载到 /tmp/rime-ice-mixed）"
    )
    parser.add_argument("--en-output", type=Path, default=EN_OUTPUT)
    parser.add_argument("--cn-en-output", type=Path, default=CN_EN_OUTPUT)
    args = parser.parse_args()

    freqs = read_freqs(FREQ_FILE)
    print(f"英文词频 {len(freqs)} 条")
    english, dropped = build_english(args.source, freqs)
    detail = "，".join(f"{reason} {count} 条" for reason, count in dropped.items())
    print(f"英文 {len(english)} 条（丢弃：{detail}）")

    readings = read_char_readings(PINYIN_DICT)
    print(f"单字读音 {len(readings)} 个")
    mixed, skipped = build_cn_en(args.source, readings)
    print(f"混词 {len(mixed)} 条（对不齐跳过 {len(skipped)} 条）")
    for word in skipped[:20]:
        print(f"  跳过：{word}")
    if len(skipped) > 20:
        print(f"  ……其余 {len(skipped) - 20} 条略")

    args.en_output.parent.mkdir(parents=True, exist_ok=True)
    with args.en_output.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(EN_HEADER)
        for word, weight in english:
            handle.write(f"{word}\t{weight}\n")
    with args.cn_en_output.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(CN_EN_HEADER)
        for word, blocks, kinds in mixed:
            handle.write(f"{word}\t{blocks}\t{kinds}\n")
    print(
        f"写出 {len(english)} 行 / {args.en_output.stat().st_size} 字节：{args.en_output}"
    )
    print(
        f"写出 {len(mixed)} 行 / {args.cn_en_output.stat().st_size} 字节：{args.cn_en_output}"
    )

    # 抽查：英文按词面、混词按块，印出来能直观看出对不对
    by_word = {word: weight for word, weight in english}
    missing: list[str] = []
    for word in ("iPhone", "Google", "hello"):
        weight = by_word.get(word)
        print(f"抽查英文 {word}：权重 {weight} 编码 {english_code(word)}")
        if weight is None:
            missing.append(word)
    mixed_by_word = {word: (blocks, kinds) for word, blocks, kinds in mixed}
    for word in ("哆啦A梦", "卡拉OK", "B站", "T恤"):
        row = mixed_by_word.get(word)
        print(f"抽查混词 {word}：{row}")
        if row is None:
            missing.append(word)
    if missing:
        raise SystemExit(f"缺少预期的词条：{'、'.join(missing)}")


if __name__ == "__main__":
    main()
