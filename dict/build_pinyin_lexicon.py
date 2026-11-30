#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从随包拼音词库生成词库导入用的拼音表。"""

from __future__ import annotations

import argparse
import gzip
import io
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_INPUT = (
    ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_pinyin_26.dict.yaml"
)
DEFAULT_OUTPUT = ROOT / "core" / "src" / "main" / "resources" / "pinyin_lexicon.tsv.gz"

# 单字高频读音与词频统计不一致时，按这里指定的读音作为默认
DEFAULT_READING_OVERRIDES = {
    "行": "xing",
    "系": "xi",
    "盛": "sheng",
    "熟": "shu",
}

HEADER = "# 晢珖输入法词库导入拼音表\n"


def read_rime(path: Path) -> list[tuple[str, list[str], int]]:
    """读取 rime 词典正文的 词、音节、词频 三列。"""
    rows: list[tuple[str, list[str], int]] = []
    in_body = False
    for line in path.read_text("utf-8").splitlines():
        if not in_body:
            if line.strip() == "...":
                in_body = True
            continue
        if not line.strip() or line.startswith("#"):
            continue
        fields = line.split("\t")
        if len(fields) < 2:
            continue
        syllables = fields[1].split()
        if not syllables:
            continue
        weight = int(fields[2]) if len(fields) > 2 and fields[2].isdigit() else 0
        rows.append((fields[0].strip(), syllables, weight))
    return rows


def _best_char_readings(
    rows: list[tuple[str, list[str], int]],
) -> dict[str, str]:
    """按单字词频选默认读音，再用人工表修正。"""
    best: dict[str, tuple[int, str]] = {}
    for word, syllables, weight in rows:
        if len(word) != 1 or len(syllables) != 1:
            continue
        old = best.get(word)
        if old is None or weight > old[0]:
            best[word] = (weight, syllables[0])
    readings = {char: value[1] for char, value in best.items()}
    readings.update(DEFAULT_READING_OVERRIDES)
    return readings


def _best_words(
    rows: list[tuple[str, list[str], int]],
) -> dict[str, list[str]]:
    """同一个词有多种读音时保留词频最高的那一条。"""
    best: dict[str, tuple[int, list[str]]] = {}
    for word, syllables, weight in rows:
        if len(word) <= 1:
            continue
        old = best.get(word)
        if old is None or weight > old[0]:
            best[word] = (weight, syllables)
    return {word: value[1] for word, value in best.items()}


def build_lines(rows: list[tuple[str, list[str], int]]) -> list[str]:
    """拼出单字默认读音与词级多音字读音。"""
    chars = _best_char_readings(rows)
    words = _best_words(rows)
    lines = [f"{char}\t{chars[char]}" for char in sorted(chars)]
    for word in sorted(words):
        syllables = words[word]
        defaults = [chars.get(char) for char in word]
        if all(default is not None for default in defaults) and " ".join(defaults) == " ".join(
            syllables
        ):
            continue
        lines.append(f"{word}\t{' '.join(syllables)}")
    return lines


def write_lexicon(rows: list[tuple[str, list[str], int]], output: Path) -> int:
    """写出 gzip 资源，返回词级读音条数。"""
    lines = build_lines(rows)
    text = HEADER + "\n".join(lines) + "\n"
    output.parent.mkdir(parents=True, exist_ok=True)
    buffer = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buffer, mtime=0) as stream:
        stream.write(text.encode("utf-8"))
    output.write_bytes(buffer.getvalue())
    return sum(1 for line in lines if len(line.split("\t", 1)[0]) > 1)


def write_from_merged(merged: dict, output: Path) -> int:
    """从 build_dict.py 的合并结果写出拼音表。"""
    rows = [
        (word, syllables, weight)
        for (_, word), (weight, syllables) in merged.items()
        if syllables
    ]
    return write_lexicon(rows, output)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", type=Path, default=DEFAULT_INPUT)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    args = parser.parse_args()
    rows = read_rime(args.input)
    count = write_lexicon(rows, args.output)
    print(f"写出 {count} 条词级读音 / {args.output.stat().st_size} 字节：{args.output}")


if __name__ == "__main__":
    main()
