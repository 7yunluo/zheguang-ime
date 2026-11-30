#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成英文单词表：下载 FrequencyWords 词频列表，过滤后写入 engine 资源。"""

import re
import urllib.request
from pathlib import Path

SOURCE = "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/en/en_50k.txt"
OUTPUT = Path(__file__).resolve().parent.parent / "engine/src/main/resources/english_words.txt"
WORD = re.compile(r"[a-z]{1,24}")


def main() -> None:
    with urllib.request.urlopen(SOURCE, timeout=60) as response:
        lines = response.read().decode("utf-8").splitlines()

    words: dict[str, int] = {}
    for line in lines:
        parts = line.split()
        if len(parts) != 2:
            continue
        word, count = parts[0].lower(), parts[1]
        if not WORD.fullmatch(word):
            continue
        if len(word) == 1 and word not in {"a", "i"}:
            continue
        try:
            frequency = int(count)
        except ValueError:
            continue
        if frequency > words.get(word, 0):
            words[word] = frequency

    with OUTPUT.open("w", encoding="utf-8", newline="\n") as output:
        for word, frequency in words.items():
            output.write(f"{word}\t{frequency}\n")
    print(f"{len(words)} words -> {OUTPUT}")


if __name__ == "__main__":
    main()
