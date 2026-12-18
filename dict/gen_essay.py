#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成 rime 的预设词表 essay.txt（librime preset_vocabulary）。

词来源是 jieba 的词典（词 + 词频），essay.txt 只收随包词库没有的常用词与长词，
权重按「词库权重 ↔ jieba 词频」拟合出来的关系换算，跟词库同一个量级；
两三字短词提高词频门槛，避免把随包词库已经裁掉的生僻同音词又从预设词表塞回来。

依赖：pip install jieba（或 uv run --with jieba）
"""

from __future__ import annotations

import argparse
import math
import sys
from pathlib import Path

from build_thick_dict import BAD_WORDS, is_numeral

ESSAY_TRUNCATED_OR_NOISE = {
    "万多公里", "余平方米", "多万平方米", "十一五首年", "明太子太", "纳孙夫人",
    "令狐冲笑", "令狐冲心", "令狐公子", "公孙谷主", "左右两座", "大作文章",
    "数十万万", "武进士徐", "武进士梅", "百四十六", "罗纳尔迪", "怎地", "一古脑儿",
    "胡秉宸", "李高成", "王琦瑶", "丁能通", "宋献策", "黄依依",
    "叶大鹰", "杭天醉", "韩子奇", "顾秋水", "叶莲子",
}

ROOT = Path(__file__).resolve().parent.parent
DICT_FILE = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_pinyin_26.dict.yaml"
DEFAULT_OUTPUT = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "essay.txt"

MIN_LENGTH = 2
MAX_LENGTH = 8
# 四字以上用 100；两三字短词用更高门槛，免得把主词库裁掉的冷门同音词又补回来
MIN_FREQ_LONG = 100
MIN_FREQ_SHORT = 800
MAX_WORDS = 20000


def is_chinese(word: str) -> bool:
    return all("一" <= ch <= "鿿" for ch in word)


def resolve_jieba_path(given: Path) -> Path:
    if given.is_file():
        return given
    fallback = Path("/tmp/jieba_dict.txt")
    if fallback.is_file():
        return fallback
    try:
        import jieba  # type: ignore
        pkg = Path(jieba.__file__).parent / "dict.txt"
        if pkg.is_file():
            return pkg
    except Exception:
        pass
    return given


def read_dict(path: Path) -> dict[str, int]:
    """读取现有词库的 词 -> 权重。"""
    words: dict[str, int] = {}
    in_body = False
    for line in path.read_text(encoding="utf-8").splitlines():
        if not in_body:
            if line.strip() == "...":
                in_body = True
            continue
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 3:
            continue
        word, _code, weight = parts[0], parts[1], parts[2]
        try:
            words[word] = max(words.get(word, 0), int(weight))
        except ValueError:
            continue
    return words


def load_jieba(path: Path) -> dict[str, int]:
    """读取 jieba 词典的 词 -> 词频。"""
    words: dict[str, int] = {}
    for line in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        parts = line.split(" ")
        if len(parts) < 2:
            continue
        try:
            words[parts[0]] = int(parts[1])
        except ValueError:
            continue
    return words


def fit_scale(existing: dict[str, int], jieba: dict[str, int]) -> tuple[float, float]:
    """用两边都有的词拟合 log10(词库权重) 与 log10(jieba 词频) 的线性关系。"""
    points = []
    for word, weight in existing.items():
        freq = jieba.get(word)
        if not freq or weight < 1:
            continue
        points.append((math.log10(freq), math.log10(weight)))
    if not points:
        return 1.0, 0.0
    n = len(points)
    mean_x = sum(p[0] for p in points) / n
    mean_y = sum(p[1] for p in points) / n
    cov = sum((x - mean_x) * (y - mean_y) for x, y in points)
    var = sum((x - mean_x) ** 2 for x, _ in points)
    slope = cov / var if var else 1.0
    return slope, mean_y - slope * mean_x


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--dict", type=Path, default=DICT_FILE, help="依据哪份词库的权重量纲")
    parser.add_argument("--max-words", type=int, default=MAX_WORDS)
    parser.add_argument(
        "--jieba",
        type=Path,
        default=Path("/tmp/wf/jieba/dict.txt"),
        help="jieba 词典路径（词 词频 词性）",
    )
    args = parser.parse_args()

    jieba_path = resolve_jieba_path(args.jieba)
    if not jieba_path.is_file():
        print(f"找不到 jieba 词典：{args.jieba}", file=sys.stderr)
        return 1

    existing = read_dict(args.dict)
    jieba = load_jieba(jieba_path)
    slope, intercept = fit_scale(existing, jieba)
    print(f"词库 {len(existing)} 条，jieba {len(jieba)} 条；"
          f"权重≈10^({slope:.2f}*log10(jieba){intercept:+.2f})")

    rows: list[tuple[str, int]] = []
    for word, freq in jieba.items():
        if len(rows) >= args.max_words:
            break
        if (
            word in BAD_WORDS
            or word in ESSAY_TRUNCATED_OR_NOISE
            or is_numeral(word)
            or not MIN_LENGTH <= len(word) <= MAX_LENGTH
            or not is_chinese(word)
        ):
            continue
        min_freq = MIN_FREQ_SHORT if len(word) <= 3 else MIN_FREQ_LONG
        if freq < min_freq or word in existing:
            continue
        weight = int(round(10 ** (slope * math.log10(freq) + intercept)))
        if weight < 1:
            continue
        rows.append((word, min(weight, 1_000_000)))

    rows.sort(key=lambda r: -r[1])
    with args.output.open("w", encoding="utf-8", newline="\n") as handle:
        for word, weight in rows:
            handle.write(f"{word}\t{weight}\n")
    shown = args.output.relative_to(ROOT) if args.output.is_relative_to(ROOT) else args.output
    print(f"写出 {len(rows)} 条到 {shown}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
