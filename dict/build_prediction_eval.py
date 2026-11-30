#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成联想整链路评测夹具 `eval/fixtures/prediction_cases.tsv`。

探针来自 LCCC 的**留出段**：随包连续表的训练上限是前 600 万轮（见 `assoc_cont.tsv.json` 的
`corpus_limit`），这里只从 610 万轮往后取样，训练里没见过的句子才有意义。

每行一条探针：`id / context / last_word / pinyin / target / split`。
`context` 是已经打出来的文字，`target` 是真正接下去的这个词，`last_word` 与它的拼音一并写出来，
因为 rime 的 predictor 是按「上一条上屏文本」查 `predict.db` 的，回放时要先把这个词真的提交一次。

用法：
  python3 dict/build_prediction_eval.py                       # 默认取 2400 条探针
  python3 dict/build_prediction_eval.py --limit 500 --start 6100000 --end 6200000
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CORPUS = Path("/tmp/zheguang-predict/lccc_base_train.jsonl.gz")
PINYIN = ROOT / "core" / "src" / "main" / "resources" / "pinyin_lexicon.tsv.gz"
OUTPUT = ROOT / "eval" / "fixtures" / "prediction_cases.tsv"

# 连续表的训练上限；探针必须取在它之后
TRAIN_LIMIT = 6_000_000
# 上文最长几个字：服务层查表取末尾 6 字，更长的不用
MAX_CONTEXT = 8
# 词的上下限：太长的词拼音码不好回放，也太少见
MIN_WORD = 1
MAX_WORD = 4


def is_han(text: str) -> bool:
    return bool(text) and all('一' <= char <= '鿿' for char in text)


def load_pinyin() -> dict[str, str]:
    """单字 → 第一个读音，够拼出回放用的码。"""
    readings: dict[str, str] = {}
    with gzip.open(PINYIN, "rt", encoding="utf-8") as handle:
        for line in handle:
            if line.startswith("#"):
                continue
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 2 or not fields[0] or not fields[1]:
                continue
            readings.setdefault(fields[0], fields[1].split(",")[0])
    return readings


def pinyin_of(word: str, readings: dict[str, str]) -> str | None:
    syllables = []
    for char in word:
        syllable = readings.get(char)
        if not syllable:
            return None
        syllables.append(syllable)
    return " ".join(syllables)


def split_of(text: str) -> str:
    """按文本哈希固定切两半，调参只看 tune。"""
    digest = hashlib.sha256(text.encode("utf-8")).digest()
    return "tune" if digest[1] % 2 == 0 else "final"


def utterances(line: str):
    try:
        data = json.loads(line)
    except ValueError:
        return []
    if isinstance(data, dict):
        data = data.get("dialog") or []
    return data if isinstance(data, list) else []


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--corpus", type=Path, default=CORPUS)
    parser.add_argument("--start", type=int, default=TRAIN_LIMIT + 100_000)
    parser.add_argument("--end", type=int, default=TRAIN_LIMIT + 400_000)
    parser.add_argument("--limit", type=int, default=2400)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()

    if not args.corpus.is_file():
        print(f"缺语料：{args.corpus}", file=sys.stderr)
        return 2
    readings = load_pinyin()
    probes: list[tuple[str, str, str, str, str, str]] = []
    seen: set[tuple[str, str]] = set()
    index = 0
    scanned = 0
    with gzip.open(args.corpus, "rt", encoding="utf-8", errors="ignore") as handle:
        for line in handle:
            if index >= args.end:
                break
            for utterance in utterances(line):
                index += 1
                if index < args.start:
                    continue
                scanned += 1
                tokens = [token for token in str(utterance).split(" ") if token]
                if len(tokens) < 2 or not all(is_han(token) for token in tokens):
                    continue
                digest = hashlib.sha256(str(utterance).encode("utf-8")).digest()
                position = 1 + digest[2] % (len(tokens) - 1)
                last_word = tokens[position - 1]
                target = tokens[position]
                context = "".join(tokens[:position])
                if not (MIN_WORD <= len(last_word) <= MAX_WORD):
                    continue
                if not (MIN_WORD <= len(target) <= MAX_WORD):
                    continue
                if not (2 <= len(context) <= MAX_CONTEXT):
                    continue
                syllables = pinyin_of(last_word, readings)
                if syllables is None:
                    continue
                key = (context, target)
                if key in seen:
                    continue
                seen.add(key)
                target_syllables = pinyin_of(target, readings)
                if target_syllables is None:
                    continue
                probes.append(
                    (context, last_word, syllables, target, split_of(context + "|" + target), target_syllables)
                )
                if len(probes) >= args.limit:
                    break
            if len(probes) >= args.limit:
                break

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("w", encoding="utf-8") as out:
        out.write(f"# LCCC 留出段（第 {args.start}–{index} 轮）采样，共 {len(probes)} 条探针\n")
        out.write("# id\tcontext\tlast_word\tpinyin\ttarget\tsplit\ttarget_pinyin\n")
        for number, probe in enumerate(probes):
            context, last_word, syllables, target, split, target_syllables = probe
            probe_id = f"p{number + 1:04d}"
            out.write(
                f"{probe_id}\t{context}\t{last_word}\t{syllables}\t{target}\t{split}\t{target_syllables}\n"
            )
    tune = sum(1 for probe in probes if probe[4] == "tune")
    print(f"探针 {len(probes)} 条（tune {tune} / final {len(probes) - tune}），扫过 {scanned} 句 → {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
