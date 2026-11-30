#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成 librime-octagram 的 gram 数据库（词级搭配表）。

数据来自 `dict/build_predict.py --emit-tsv` 的词对（`词1 → 词2` 的概率）与随包词库的词频：
每条词对按 `上下文尾 k 字 + 后继词前 m 字` 展开成窗口键，值取该搭配的估计频次，
另外给每个词写一条 `词$` 键（标出「这个词可以在这里结束」）。

用法：
    python3 dict/build_gram.py --pairs /tmp/predict.tsv --output /tmp/zh-hans-word.gram
    python3 dict/build_gram.py --pairs /tmp/predict.tsv --context 2 --word-prefix 2   # 长窗口
"""

from __future__ import annotations

import argparse
import math
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DICT_FILE = ROOT / "dict" / "zheguang_pinyin.dict.yaml"
CACHE = Path("/tmp/zheguang-predict")
OCTAGRAM_URL = "https://github.com/lotem/librime-octagram.git"

# 编码后单个词窗口最多这么多字，与 librime-octagram 的 kMaxEncodedUnicode 一致
MAX_ENCODED = 8

HAN = re.compile(r"^[\u4e00-\u9fff]+$")
# 与 dict/gen_essay.py 的拟合一致：权重 ≈ 10^(slope·log10(jieba) + intercept)
JIEBA_SLOPE = 0.36
JIEBA_INTERCEPT = 3.66
DEFAULT_JIEBA = Path.home() / ".local/share/uv/tools/opensquilla/lib/python3.12/site-packages/jieba/dict.txt"


def load_jieba_words(path: Path, min_freq: int = 20) -> dict[str, int]:
    """读 jieba 词表（`词 词频 词性`），把词频换算到词库的权重空间。"""
    words: dict[str, int] = {}
    for line in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        fields = line.split()
        if len(fields) < 2:
            continue
        word, freq = fields[0], fields[1]
        if not HAN.match(word) or len(word) > 8:
            continue
        try:
            value = int(freq)
        except ValueError:
            continue
        if value < min_freq:
            continue
        words[word] = int(10 ** (JIEBA_SLOPE * math.log10(value) + JIEBA_INTERCEPT))
    return words


def fetch_sources() -> tuple[Path, Path]:
    """取 librime 与 librime-octagram 的源码：有缓存就用缓存，否则下载。"""
    sys.path.insert(0, str(ROOT / "dict"))
    import build_predict

    rime, _ = build_predict.fetch_sources()
    octagram = CACHE / "librime-octagram"
    if not (octagram / "src" / "gram_db.cc").exists():
        subprocess.run(["git", "clone", "--depth", "1", OCTAGRAM_URL, str(octagram)], check=True)
    return rime, octagram


def build_tool(rime: Path, octagram: Path) -> Path:
    """编译读 `窗口 值` 的建库工具。"""
    import build_predict

    config_dir = CACHE / "include"
    (config_dir / "rime").mkdir(parents=True, exist_ok=True)
    config = config_dir / "rime" / "build_config.h"
    if not config.exists() or config.read_text() != build_predict.BUILD_CONFIG:
        config.write_text(build_predict.BUILD_CONFIG)

    tool = CACHE / "build_gram"
    sources = [
        ROOT / "dict" / "build_gram.cc",
        octagram / "src" / "gram_db.cc",
        octagram / "src" / "gram_encoding.cc",
        rime / "src" / "rime" / "dict" / "mapped_file.cc",
    ]
    subprocess.run(
        [
            "g++", "-std=c++17", "-O2", "-DGLOG_USE_GLOG_EXPORT",
            "-I", str(rime / "src"),
            "-I", str(config_dir),
            "-I", str(rime / "include"),
            "-I", str(octagram / "src"),
            "-o", str(tool),
            *[str(source) for source in sources],
            "-lmarisa", "-lglog",
        ],
        check=True,
    )
    return tool


def load_words() -> dict[str, int]:
    """词库里的词与词频。"""
    words: dict[str, int] = {}
    started = False
    for line in DICT_FILE.read_text(encoding="utf-8").splitlines():
        if line.startswith("..."):
            started = True
            continue
        if not started or not line or line.startswith("#"):
            continue
        fields = line.split("\t")
        if len(fields) < 3:
            continue
        try:
            freq = int(fields[2])
        except ValueError:
            continue
        if words.get(fields[0], -1) < freq:
            words[fields[0]] = freq
    return words


def load_pairs(path: Path) -> list[tuple[str, str, float]]:
    """读词对表：`head tail score`，其余列忽略。"""
    pairs: list[tuple[str, str, float]] = []
    with path.open(encoding="utf-8") as rows:
        header = rows.readline().rstrip("\n").split("\t")
        if header[:3] != ["head", "tail", "score"]:
            raise SystemExit(f"{path} 不是 --emit-tsv 的输出：表头 {header}")
        for line in rows:
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 3:
                continue
            try:
                pairs.append((fields[0], fields[1], float(fields[2]) / 1000))
            except ValueError:
                continue
    return pairs


def build_windows(
    words: dict[str, int],
    pairs: list[tuple[str, str, float]],
    context: int,
    word_prefix: int,
    min_value: float,
    char_from_words: bool = True,
) -> dict[str, float]:
    """把词对展开成 `上下文 + 后继` 的窗口键，值取估计频次。

    [char_from_words] 另外把词库每个词内部的相邻两字也记成窗口（按词频加权），
    补上「没有词对数据但词库里有的搭配」。
    """
    windows: dict[str, float] = {}

    def put(key: str, value: float) -> None:
        if len(key) > MAX_ENCODED or value <= 0:
            return
        if windows.get(key, 0.0) < value:
            windows[key] = value

    for head, tail, probability in pairs:
        base = max(words.get(head, 1), 1) * probability
        for back in range(1, min(context, len(head)) + 1):
            for ahead in range(1, min(word_prefix, len(tail)) + 1):
                put(head[-back:] + tail[:ahead], base)

    if char_from_words:
        for word, freq in words.items():
            for index in range(len(word) - 1):
                put(word[index:index + 2], float(freq))

    # 词尾键：这个词可以在这里结束
    for word, freq in words.items():
        if len(word) <= MAX_ENCODED:
            put(word + "$", float(freq))
    return {key: value for key, value in windows.items() if value >= min_value}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pairs", type=Path, required=True, help="--emit-tsv 写出的词对表")
    parser.add_argument("--output", type=Path, required=True, help="输出的 .gram 路径")
    parser.add_argument("--context", type=int, default=1, help="上下文取末尾几个字")
    parser.add_argument("--word-prefix", type=int, default=1, help="后继词取开头几个字")
    parser.add_argument("--min-value", type=float, default=1.0, help="低于它的窗口丢掉")
    parser.add_argument(
        "--jieba-dict",
        type=Path,
        default=DEFAULT_JIEBA,
        help="jieba 词表，用来补词库没有的词的相邻两字（不存在就跳过）",
    )
    parser.add_argument(
        "--no-char-from-words",
        dest="char_from_words",
        action="store_false",
        help="不把词库词内部的相邻两字记成窗口",
    )
    args = parser.parse_args()

    words = load_words()
    if args.jieba_dict.is_file():
        jieba_words = load_jieba_words(args.jieba_dict)
        jieba_words.update(words)
        print(f"jieba 词表补进 {len(jieba_words) - len(words)} 个词")
        words = jieba_words
    pairs = load_pairs(args.pairs)
    windows = build_windows(
        words, pairs, args.context, args.word_prefix, args.min_value, args.char_from_words
    )
    print(f"词库 {len(words)} 条 / 词对 {len(pairs)} 条 / 窗口 {len(windows)} 个")

    rime, octagram = fetch_sources()
    tool = build_tool(rime, octagram)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    payload = "".join(f"{key}\t{value:.0f}\n" for key, value in sorted(windows.items()))
    subprocess.run([str(tool), str(args.output)], input=payload.encode("utf-8"), check=True)
    print(f"写出 {args.output}：{args.output.stat().st_size} 字节")
    return 0


if __name__ == "__main__":
    sys.exit(main())
