#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 rime-ice（雾凇拼音）词库生成 engine 模块与 rime 资产使用的拼音词表。"""

from __future__ import annotations

import argparse
import math
import urllib.request
from pathlib import Path

from build_pinyin_lexicon import write_from_merged

# 默认合并的词库：字表 + 基础词库 + 杂项（容错读音）
DEFAULT_TABLES = "8105,base,others"
# 字表的每一条读音都要保留，不参与词频裁剪
DEFAULT_CHAR_TABLES = "8105"
# 词频下限：低于它的词条不进词库
DEFAULT_MIN_WEIGHT = 100
SOURCE_TEMPLATE = (
    "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/{name}.dict.yaml"
)
CACHE_DIR = Path("/tmp/rime-ice")
ROOT = Path(__file__).resolve().parent.parent
DICT_DIR = Path(__file__).resolve().parent
EXTRA_FILE = DICT_DIR / "extra_words.tsv"
RESCUE_FILE = DICT_DIR / "rescue_words.tsv"
RIME_OUTPUT = (
    DICT_DIR / "zheguang_pinyin.dict.yaml"
)
LEXICON_OUTPUT = ROOT / "core" / "src" / "main" / "resources" / "pinyin_lexicon.tsv.gz"

# rime 侧表格头部
RIME_HEADER = """\
# Rime dictionary
# encoding: utf-8

---
name: zheguang_pinyin
version: "1.0"
sort: by_weight
use_preset_vocabulary: true
vocabulary: essay
# 预设词表只补词库里没有的词，太长的短语和权重太低的生僻词不要
max_phrase_length: 8
min_phrase_weight: 1
columns:
  - text
  - code
  - weight
...

"""


def fetch_table(name: str, source: Path | None) -> Path:
    """取一张 rime-ice 词库：有本地副本就读本地，否则下载到 /tmp。"""
    if source is not None:
        local = source / "cn_dicts" / f"{name}.dict.yaml"
        return local if local.exists() else source / f"{name}.dict.yaml"
    cached = CACHE_DIR / "cn_dicts" / f"{name}.dict.yaml"
    if not cached.exists():
        cached.parent.mkdir(parents=True, exist_ok=True)
        url = SOURCE_TEMPLATE.format(name=name)
        print(f"下载 {url}")
        urllib.request.urlretrieve(url, cached)
    return cached


def read_table(path: Path) -> list[tuple[str, str, int | None]]:
    """读取词库正文的 词、拼音、词频 三列；缺词频记 None。"""
    rows: list[tuple[str, str, int | None]] = []
    in_body = False
    columns: list[str] = []
    in_columns = False
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.startswith("columns:"):
                    in_columns = True
                elif in_columns and line.startswith("  - "):
                    columns.append(line[4:].strip())
                else:
                    in_columns = False
                if line.strip() == "...":
                    # 没有 code 列的词库（如 tencent 只有 text / weight）拼不出拼音
                    if columns and "code" not in columns:
                        raise SystemExit(f"{path.name} 没有 code 列，拼不出拼音，不能合并")
                    in_body = True
                continue
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            word = parts[0].strip()
            code = parts[1].strip()
            weight: int | None = None
            if len(parts) > 2 and parts[2].strip():
                value = parts[2].strip()
                weight = int(value) if value.isdigit() else None
            if not word or not code:
                continue
            rows.append((word, code, weight))
    return rows


def normalise_syllables(code: str) -> list[str] | None:
    """把小写化的音节列表摊平；带非 a-z 字符时返回 None。"""
    syllables = code.lower().replace("ü", "v").split()
    if not syllables:
        return None
    for syllable in syllables:
        if any(ch not in "abcdefghijklmnopqrstuvwxyz" for ch in syllable):
            return None
    return syllables


def read_extra(path: Path) -> list[tuple[str, str, int]]:
    """读取补充词表，格式为 拼音、词、词频。"""
    rows: list[tuple[str, str, int]] = []
    if not path.exists():
        return rows
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) != 3:
                continue
            pinyin, word, freq = (part.strip() for part in parts)
            if not word or not pinyin or not freq.isdigit():
                continue
            code = pinyin.lower().replace("ü", "v")
            rows.append((word, code, int(freq)))
    return rows


def segment(code: str, syllables: set[str]) -> list[str] | None:
    """把连写的拼音切回音节，切不动就返回 None。"""
    if " " in code:
        return normalise_syllables(code)
    result: list[str] = []
    index = 0
    while index < len(code):
        for length in range(min(6, len(code) - index), 0, -1):
            chunk = code[index : index + length]
            if chunk in syllables:
                result.append(chunk)
                index += length
                break
        else:
            return None
    return result


def build(
    tables: list[str],
    char_tables: set[str],
    source: Path | None,
    min_weight: int,
    max_syllables: int,
) -> tuple[
    dict[tuple[str, str], tuple[int, list[str] | None]],
    dict[str, int],
    dict[str, int],
]:
    """合并去重成 (拼音, 词) → (词频, 音节) 的表，并返回各表条目数与丢弃统计。"""
    counts: dict[str, int] = {}
    raw: list[tuple[str, str, int | None, bool]] = []
    for name in tables:
        path = fetch_table(name, source)
        rows = read_table(path)
        counts[name] = len(rows)
        is_char = name in char_tables
        raw.extend((word, code, weight, is_char) for word, code, weight in rows)

    # 连写拼音切音节时用到的音节表
    syllable_set: set[str] = set()
    for _, code, _, _ in raw:
        for syllable in code.lower().replace("ü", "v").split():
            if any(ch not in "abcdefghijklmnopqrstuvwxyz" for ch in syllable):
                continue
            syllable_set.add(syllable)

    merged: dict[tuple[str, str], tuple[int, list[str] | None]] = {}
    dropped: dict[str, int] = {}
    for word, code, weight, is_char in raw:
        syllables = normalise_syllables(code)
        if syllables is None:
            dropped["拼音含非 a-z"] = dropped.get("拼音含非 a-z", 0) + 1
            continue
        if len(syllables) > max_syllables:
            dropped["音节数超限"] = dropped.get("音节数超限", 0) + 1
            continue
        if not is_char and weight is not None and min_weight and weight < min_weight:
            dropped["词频低于阈值"] = dropped.get("词频低于阈值", 0) + 1
            continue
        key = ("".join(syllables), word)
        freq = weight or 0
        merged[key] = (max(merged.get(key, (0, syllables))[0], freq), syllables)

    for word, code, freq in read_extra(EXTRA_FILE) + read_extra(RESCUE_FILE):
        syllables = segment(code, syllable_set)
        if syllables is None or not all(
            all(ch in "abcdefghijklmnopqrstuvwxyz" for ch in s) for s in syllables
        ):
            # 拼音切不成音节的外文词进不了 rime 词库
            dropped["补充词表拼音切不成音节"] = (
                dropped.get("补充词表拼音切不成音节", 0) + 1
            )
            existing = merged.get((code, word))
            merged[(code, word)] = (
                max(existing[0] if existing else 0, freq),
                existing[1] if existing else None,
            )
            continue
        if len(syllables) > max_syllables:
            dropped["音节数超限"] = dropped.get("音节数超限", 0) + 1
            continue
        key = ("".join(syllables), word)
        merged[key] = (max(merged.get(key, (0, syllables))[0], freq), syllables)

    return merged, counts, dropped


def read_chat_counts(path: Path) -> dict[str, int]:
    """读对话语料的词频表：`词<TAB>次数`。"""
    counts: dict[str, int] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        fields = line.split("\t")
        if len(fields) != 2:
            continue
        try:
            counts[fields[0]] = int(fields[1])
        except ValueError:
            continue
    return counts


def apply_chat_weights(
    merged: dict[tuple[str, str], tuple[int, list[str] | None]],
    chat: dict[str, int],
    beta: float,
    keep_scale: bool = True,
) -> int:
    """按对话语料几何混合词频：`w' = exp((1-β)·ln w + β·ln(语料次数重标))`。

    语料里没出现的词保持原词频（只上调不下调）。[keep_scale] 把整表权重按原总量还原，
    这样 essay（只补词库没有的词）与词库之间的量级关系不变。返回被改动的条数。
    """
    total_before = sum(freq for freq, _ in merged.values())
    by_word: dict[str, int] = {}
    for (_, word), (freq, _) in merged.items():
        by_word[word] = max(by_word.get(word, 0), freq)
    shared = [word for word in by_word if chat.get(word)]
    if not shared:
        return 0
    scale = sum(by_word[word] for word in shared) / sum(chat[word] for word in shared)
    changed = 0
    for key, (freq, syllables) in list(merged.items()):
        count = chat.get(key[1])
        if not count:
            continue
        mixed = math.exp((1 - beta) * math.log(max(freq, 1)) + beta * math.log(count * scale))
        new_freq = max(1, round(mixed))
        if new_freq != freq:
            merged[key] = (new_freq, syllables)
            changed += 1
    if not changed:
        return 0
    if keep_scale:
        total_after = sum(freq for freq, _ in merged.values())
        if total_after > 0:
            factor = total_before / total_after
            for key, (freq, syllables) in list(merged.items()):
                merged[key] = (max(1, round(freq * factor)), syllables)
    return changed


def read_le_counts(path: Path) -> dict[str, tuple[int, int]]:
    """读「X 与 X了」的按字统计：`X<TAB>count(X)<TAB>count(X了)`。"""
    counts: dict[str, tuple[int, int]] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        fields = line.split("\t")
        if len(fields) != 3:
            continue
        try:
            counts[fields[0]] = (int(fields[1]), int(fields[2]))
        except ValueError:
            continue
    return counts


def add_le_words(
    merged: dict[tuple[str, str], tuple[int, list[str] | None]],
    le_counts: dict[str, tuple[int, int]],
    floor: float,
    min_stem: int,
) -> int:
    """补 `X了`：`w(X了) = w(X) · count(X了) / count(X)`，库里没有才补。

    [le_counts] 是按字统计的 (X 出现次数, X了 出现次数)，不是分词结果——jieba 会把「嫌弃了」
    切成「嫌弃 / 了」，按 token 统计根本数不到。返回补进来的条数。
    """
    existing = {key[1] for key in merged}
    added = 0
    for (code, word), (freq, syllables) in list(merged.items()):
        if syllables is None or len(syllables) != 2 or len(word) != 2:
            continue
        if word.endswith("了"):
            continue
        target = word + "了"
        if target in existing:
            continue
        stem_count, joined = le_counts.get(word, (0, 0))
        if stem_count < min_stem:
            continue
        ratio = joined / stem_count
        if ratio < floor:
            continue
        new_key = (code + "le", target)
        if new_key in merged:
            continue
        merged[new_key] = (max(1, round(freq * ratio)), syllables + ["le"])
        existing.add(target)
        added += 1
    return added


def write_rime(merged, output: Path) -> int:
    """写出 rime 侧词库：音节之间带空格。"""
    lines = sorted(merged.items(), key=lambda item: (item[0][0], -item[1][0], item[0][1]))
    output.parent.mkdir(parents=True, exist_ok=True)
    written = 0
    with output.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(RIME_HEADER)
        for (_, word), (freq, syllables) in lines:
            if syllables is None:
                continue
            handle.write(f"{word}\t{' '.join(syllables)}\t{freq}\n")
            written += 1
    return written


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--tables", default=DEFAULT_TABLES, help="参与合并的 rime-ice 词库，逗号分隔"
    )
    parser.add_argument(
        "--char-tables", default=DEFAULT_CHAR_TABLES, help="不参与词频裁剪的字表"
    )
    parser.add_argument("--source", type=Path, help="本地 rime-ice 仓库目录")
    parser.add_argument(
        "--min-weight", type=int, default=DEFAULT_MIN_WEIGHT, help="丢弃词频低于该值的词条，0 表示不裁"
    )
    parser.add_argument("--max-syllables", type=int, default=8, help="丢弃音节数超过该值的词条")
    parser.add_argument("--rime-output", type=Path, default=RIME_OUTPUT)
    parser.add_argument("--lexicon-output", type=Path, default=LEXICON_OUTPUT)
    parser.add_argument("--chat-counts", type=Path, help="对话语料词频表，用于按口语重加权")
    parser.add_argument("--beta", type=float, default=0.3, help="语料词频的混合比重")
    parser.add_argument(
        "--no-keep-scale",
        dest="keep_scale",
        action="store_false",
        help="重加权后不把整表权重还原到原总量",
    )
    parser.add_argument("--add-le", action="store_true", help="补「X了」这类库里缺的常用词")
    parser.add_argument("--le-counts", type=Path, help="「X 与 X了」按字统计，补词要用")
    parser.add_argument("--le-floor", type=float, default=0.02, help="补词的最低 P(了|X)")
    parser.add_argument("--le-min-stem", type=int, default=20, help="补词要求的 X 最低语料次数")
    args = parser.parse_args()

    tables = [name.strip() for name in args.tables.split(",") if name.strip()]
    char_tables = {name.strip() for name in args.char_tables.split(",") if name.strip()}
    merged, counts, dropped = build(
        tables, char_tables, args.source, args.min_weight, args.max_syllables
    )

    for name in tables:
        print(f"  {name}: {counts[name]} 条")
    if dropped:
        detail = "，".join(f"{reason} {count} 条" for reason, count in sorted(dropped.items()))
        print(f"丢弃：{detail}")
    if args.chat_counts:
        chat = read_chat_counts(args.chat_counts)
        print(f"语料词频 {len(chat)} 个词")
        changed = apply_chat_weights(merged, chat, args.beta, args.keep_scale)
        print(f"口语重加权 {changed} 条（beta={args.beta}）")
    if args.add_le:
        if not args.le_counts:
            raise SystemExit("补「X了」需要 --le-counts：uv run --with jieba python3 dict/corpus_counts.py --le-output …")
        le_counts = read_le_counts(args.le_counts)
        added = add_le_words(merged, le_counts, args.le_floor, args.le_min_stem)
        print(f"补「X了」{added} 条")

    rime_count = write_rime(merged, args.rime_output)
    print(
        f"写出 {rime_count} 条 / {args.rime_output.stat().st_size} 字节：{args.rime_output}"
    )
    lexicon_count = write_from_merged(merged, args.lexicon_output)
    print(
        f"写出 {lexicon_count} 条词级读音 / {args.lexicon_output.stat().st_size} 字节："
        f"{args.lexicon_output}"
    )


if __name__ == "__main__":
    main()
