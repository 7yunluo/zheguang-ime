#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 pinyin-data 切出带声调的读音表。

输出 `core/src/main/resources/hanzi_readings.tsv.gz`，一行 `字<TAB>读音1,读音2…`：
读音带声调符号（`cháng`），多音字全列出来，顺序先按随包拼音词库的权重排、
词库里没有的那些接在后面。词库里出现过的字全收，声调给注音键盘过滤候选用，
手写候选的读音注释只取前几条。

数据来源：mozillazg/pinyin-data（MIT），`pinyin.txt`，格式 `U+957F: zhǎng,cháng  # 长`。
"""
import gzip
import pathlib
import re
import sys
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
DICT = ROOT / "engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml"
TARGET = ROOT / "core/src/main/resources/hanzi_readings.tsv.gz"
SOURCE_URL = "https://raw.githubusercontent.com/mozillazg/pinyin-data/master/pinyin.txt"
CACHE = pathlib.Path("/tmp/pinyin_data.txt")

LINE = re.compile(r"^U\+([0-9A-Fa-f]{4,6}):\s*([^#]+?)\s*(?:#.*)?$")

# 声调符号还原成不带调的字母，用来和词库里的拼音对齐
TONE_MAP = str.maketrans(
    "āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüńňǹḿ",
    "aaaaeeeeiiiioooouuuuüüüüunnn m".replace(" ", ""),
)


def strip_tone(text: str) -> str:
    return text.translate(TONE_MAP)


def load_dict() -> tuple[dict[str, dict[str, int]], set[str]]:
    """词库里的单字读音权重，以及词库出现过的全部字。"""
    weights: dict[str, dict[str, int]] = {}
    chars: set[str] = set()
    with DICT.open(encoding="utf-8") as handle:
        for line in handle:
            if line.startswith("#") or "\t" not in line:
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            word, pinyin, weight = parts[0], parts[1], parts[2]
            chars.update(word)
            if len(word) != 1:
                continue
            try:
                value = int(weight)
            except ValueError:
                continue
            bucket = weights.setdefault(word, {})
            if value > bucket.get(pinyin, 0):
                bucket[pinyin] = value
    return weights, chars


def load_pinyin_data() -> dict[str, list[str]]:
    if not CACHE.is_file():
        print(f"下载 {SOURCE_URL}", file=sys.stderr)
        with urllib.request.urlopen(SOURCE_URL, timeout=60) as response:
            CACHE.write_bytes(response.read())
    readings: dict[str, list[str]] = {}
    with CACHE.open(encoding="utf-8") as handle:
        for line in handle:
            match = LINE.match(line.strip())
            if not match:
                continue
            char = chr(int(match.group(1), 16))
            if len(char) != 1:
                continue
            toned = [item.strip() for item in match.group(2).split(",") if item.strip()]
            if len(toned) == 1 and toned[0] == "0":
                continue
            readings[char] = toned
    return readings


def main() -> int:
    if not DICT.is_file():
        print(f"找不到词库：{DICT}", file=sys.stderr)
        return 1
    weights, chars = load_dict()
    toned = load_pinyin_data()

    table: dict[str, list[str]] = {}
    for char in chars:
        base = weights.get(char, {})
        options = toned.get(char, [])
        if not options:
            # pinyin-data 里没有这个字：保留词库里的不带调读音
            table[char] = [name for name, _ in sorted(base.items(), key=lambda kv: -kv[1])]
            continue
        ordered: list[str] = []
        # 词库里权重最高的那个读音排最前（同一个不带调读音可能有几种声调，取 pinyin-data 里靠前的那个）
        if base:
            primary = sorted(base.items(), key=lambda kv: -kv[1])[0][0]
            for name in options:
                if strip_tone(name) == primary:
                    ordered.append(name)
                    break
        for name in options:
            if name not in ordered:
                ordered.append(name)
        table[char] = ordered

    with gzip.open(TARGET, "wt", encoding="utf-8", compresslevel=9) as out:
        for char in sorted(table):
            out.write(f"{char}\t{','.join(table[char])}\n")
    polyphonic = sum(1 for value in table.values() if len(value) > 1)
    print(f"{TARGET.relative_to(ROOT)}：{len(table)} 个字（{polyphonic} 个多音字），"
          f"{TARGET.stat().st_size} 字节")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
