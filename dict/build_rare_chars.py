#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成生僻字读音表 `engine/src/main/resources/rare_chars.tsv.gz`。

表里收录随包主词库（`engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml`）中
未包含的单字读音 `(音节, 汉字)`，按音节分桶：每行 `音节<TAB>汉字汉字…`，桶内按笔画数从少到多排。

用法：
  python3 dict/build_rare_chars.py                    # 下载数据到 /tmp 再生成
  python3 dict/build_rare_chars.py --source-dir DIR   # 用本地已下载的 pinyin.txt 与 Unihan.zip
"""

from __future__ import annotations

import argparse
import collections
import gzip
import re
import urllib.request
import zipfile
from pathlib import Path

PINYIN_URL = "https://raw.githubusercontent.com/mozillazg/pinyin-data/master/pinyin.txt"
UNIHAN_URL = "https://www.unicode.org/Public/UCD/latest/ucd/Unihan.zip"
CACHE_DIR = Path("/tmp/pinyin-data")

ROOT = Path(__file__).resolve().parent.parent
MAIN_DICT = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_pinyin_26.dict.yaml"
OUTPUT = ROOT / "engine" / "src" / "main" / "resources" / "rare_chars.tsv.gz"
LICENSE = ROOT / "engine" / "src" / "main" / "resources" / "rare_chars.LICENSE.txt"

# 带调拼音的字母 → 不带调的写法，`ü` 统一记成 `v`
TONE_MAP = {
    "ā": "a", "á": "a", "ǎ": "a", "à": "a",
    "ē": "e", "é": "e", "ě": "e", "è": "e", "ê": "e", "ế": "e", "ề": "e",
    "ī": "i", "í": "i", "ǐ": "i", "ì": "i",
    "ō": "o", "ó": "o", "ǒ": "o", "ò": "o",
    "ū": "u", "ú": "u", "ǔ": "u", "ù": "u",
    "ǖ": "v", "ǘ": "v", "ǚ": "v", "ǜ": "v", "ü": "v",
    "ń": "n", "ň": "n", "ǹ": "n", "ḿ": "m",
}

ENTRY = re.compile(r"U\+([0-9A-F]+):\s*(.+)")
STROKE = re.compile(r"U\+([0-9A-F]+)\tkTotalStrokes\t(\S+)")
SYLLABLE = re.compile(r"[a-z]+")


def is_han(code_point: int) -> bool:
    """汉字：基本区、扩展区 A、扩展区 B 及以后。"""
    return 0x4E00 <= code_point <= 0x9FFF or 0x3400 <= code_point <= 0x4DBF or code_point >= 0x20000


def toneless(pinyin: str) -> str:
    """带调拼音转成不带调音节，顺带丢掉组合用声调符。"""
    builder = []
    for char in pinyin:
        if char in TONE_MAP:
            builder.append(TONE_MAP[char])
        elif 0x300 <= ord(char) <= 0x36F:
            continue
        else:
            builder.append(char)
    return "".join(builder)


def download(url: str, target: Path) -> Path:
    """下载到缓存目录，已存在就复用。"""
    if target.exists() and target.stat().st_size > 0:
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    print(f"下载 {url}")
    with urllib.request.urlopen(url) as response, target.open("wb") as handle:
        handle.write(response.read())
    return target


def load_strokes(source_dir: Path | None) -> dict[int, int]:
    """Unihan 的笔画数，用来给同一音节里的生僻字排序；取不到时返回空表。"""
    if source_dir is not None:
        archive = source_dir / "Unihan.zip"
    else:
        archive = download(UNIHAN_URL, CACHE_DIR / "Unihan.zip")
    if not archive.exists():
        return {}
    strokes: dict[int, int] = {}
    with zipfile.ZipFile(archive) as zip_file:
        with zip_file.open("Unihan_IRGSources.txt") as raw:
            for line in raw.read().decode("utf-8").splitlines():
                match = STROKE.match(line)
                if match:
                    strokes[int(match.group(1), 16)] = int(match.group(2).split()[0])
    return strokes


def load_main_dict_pairs(dict_path: Path) -> set[tuple[str, int]]:
    """读取主词库已收录的单字 (音节, 码点) 对，避免生僻字表与主词库重复。"""
    pairs: set[tuple[str, int]] = set()
    in_body = False
    with dict_path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line or line.startswith("#") or "\t" not in line:
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            word, code = parts[0], parts[1].strip()
            if len(word) != 1 or not SYLLABLE.fullmatch(code):
                continue
            pairs.add((code, ord(word)))
    return pairs


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--source-dir",
        type=Path,
        default=None,
        help="已下载 pinyin.txt 与 Unihan.zip 的目录，不传就下载到 /tmp/pinyin-data",
    )
    parser.add_argument(
        "--dict",
        type=Path,
        default=MAIN_DICT,
        help="随包主拼音词库路径，用于剔除已收录的单字读音",
    )
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()

    if args.source_dir is not None:
        pinyin_file = args.source_dir / "pinyin.txt"
    else:
        pinyin_file = download(PINYIN_URL, CACHE_DIR / "pinyin.txt")
    dict_pairs = load_main_dict_pairs(args.dict)
    strokes = load_strokes(args.source_dir)

    buckets: dict[str, list[int]] = collections.defaultdict(list)
    seen: set[tuple[str, int]] = set()
    unique_chars: set[int] = set()
    for line in pinyin_file.read_text(encoding="utf-8").splitlines():
        match = ENTRY.match(line.split("#", 1)[0].strip())
        if not match:
            continue
        code_point = int(match.group(1), 16)
        if not is_han(code_point):
            continue
        for reading in match.group(2).split(","):
            syllable = toneless(reading.strip())
            if not SYLLABLE.fullmatch(syllable):
                continue
            if (syllable, code_point) in dict_pairs or (syllable, code_point) in seen:
                continue
            seen.add((syllable, code_point))
            unique_chars.add(code_point)
            buckets[syllable].append(code_point)

    lines = []
    for syllable in sorted(buckets):
        # 笔画少的在前，笔画缺失的按码点排在后面
        ordered = sorted(buckets[syllable], key=lambda cp: (strokes.get(cp, 999), cp))
        lines.append(syllable + "\t" + "".join(chr(cp) for cp in ordered))
    payload = ("\n".join(lines) + "\n").encode("utf-8")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(args.output, "wb", compresslevel=9) as handle:
        handle.write(payload)

    pairs = sum(len(v) for v in buckets.values())
    print(f"生僻字 {len(unique_chars)} 个，读音 {pairs} 条，音节 {len(buckets)} 个")
    print(f"未压缩 {len(payload) / 1024:.0f} KB → {args.output.stat().st_size / 1024:.0f} KB")
    print(f"最大一档 {max(len(v) for v in buckets.values())} 字（{max(buckets, key=lambda k: len(buckets[k]))}）")
    LICENSE.write_text(LICENSE_TEXT, encoding="utf-8")


LICENSE_TEXT = """\
rare_chars.tsv.gz 是生僻字读音表，格式为「音节<TAB>汉字…」。
由 dict/build_rare_chars.py 生成。

读音来源：pinyin-data（https://github.com/mozillazg/pinyin-data），MIT License，
Copyright (c) 2016 mozillazg。该项目的拼音数据取自 Unihan 数据库
（UNICODE LICENSE V3）、汉典与 CC-CEDICT。
笔画数来源：Unihan 数据库 kTotalStrokes（UNICODE LICENSE V3）。
"""


if __name__ == "__main__":
    main()
