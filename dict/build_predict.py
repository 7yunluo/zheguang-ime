#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成联想用的 predict.db（librime-predict 的数据文件）。

两路词对合并：

- **词库切分**：词频词库里除了单词还收了很多词组（`中国政府`、`我们今天`），把词组按词切开
  就是一条共现，权重取词组词频。书面词的搭配主要靠这一路。
- **对话语料（LCCC）**：`thu-coai/CDial-GPT` 的 LCCC 语料（MIT），jieba 切词后统计真实句子
  里相邻的词对。口语衔接靠这一路（`在 → 哪 / 哪里 / 一起`、`谢谢 → 你 / 啦`）。

两路权重不可比，所以每一路先算条件概率 `count / 该前缀在本路的总数`，再乘源权重相加：
分数是概率尺度，可以跨前缀比较，也保留了「这条词对有多可信」（语料权重高于词库切分）。

产物：`engine-rime/src/main/assets/rime/predict.db`，由 rime 的 predictor 在
用户目录/shared 目录里按 `predictor/db` 找。每条前缀同时写简体和 OpenCC s2t 生成的
繁体键，繁体模式下上屏繁体词后仍能查到联想。

依赖：主机上的 g++、libglog-dev、libmarisa-dev；走语料那一路还要 `pip install jieba`，
生成繁体键还要 `pip install opencc`。
"""

from __future__ import annotations

import argparse
import collections
import gzip
import hashlib
import json
import subprocess
import urllib.request
from pathlib import Path

LIBRIME_VERSION = "1.17.0"
PREDICT_COMMIT = "920bd41ebf6f9bf6855d14fbe80212e54e749791"
LCCC_URL = "https://huggingface.co/datasets/silver/lccc/resolve/main/lccc_base_train.jsonl.gz"

ROOT = Path(__file__).resolve().parent.parent
DICT_FILE = (
    ROOT / "dict" / "zheguang_pinyin.dict.yaml"
)
OUTPUT = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "predict.db"
CACHE = Path("/tmp/zheguang-predict")

# 单字计数低于这个值的词对会在统计过程中丢掉，避免几千万条一次性占满内存
PRUNE_BELOW = 3
# 每处理这么多语句清理一次
PRUNE_EVERY = 500_000

# 主机编译 build_predict 用到的 build_config.h，与 Android 构建产出的内容一致
BUILD_CONFIG = """\
#ifndef RIME_BUILD_CONFIG_H_
#define RIME_BUILD_CONFIG_H_
#define RIME_ENABLE_LOGGING
#define RIME_DATA_DIR "rime-data"
#define RIME_PLUGINS_DIR "rime-plugins"
#endif
"""


def fetch_sources() -> tuple[Path, Path]:
    """取 librime 与 librime-predict 的源码：有缓存就用缓存，否则下载。"""
    rime = CACHE / f"librime-{LIBRIME_VERSION}"
    if not (rime / "src" / "rime" / "dict" / "mapped_file.cc").exists():
        subprocess.run(
            [
                "git", "clone", "--depth", "1", "--branch", LIBRIME_VERSION,
                "https://github.com/rime/librime.git", str(rime),
            ],
            check=True,
        )
    predict = CACHE / "librime-predict"
    if not (predict / "src" / "predict_db.cc").exists():
        subprocess.run(
            ["git", "clone", "https://github.com/rime/librime-predict.git", str(predict)],
            check=True,
        )
    subprocess.run(
        ["git", "-C", str(predict), "checkout", "--quiet", PREDICT_COMMIT], check=True
    )
    return rime, predict


def build_tool(rime: Path, predict: Path) -> Path:
    """编译 librime-predict 自带的 build_predict（stdin 读 `词 词 权重`，写 predict.db）。"""
    config_dir = CACHE / "include"
    config_dir.mkdir(parents=True, exist_ok=True)
    (config_dir / "rime").mkdir(exist_ok=True)
    config = config_dir / "rime" / "build_config.h"
    if not config.exists() or config.read_text() != BUILD_CONFIG:
        config.write_text(BUILD_CONFIG)

    tool = CACHE / "build_predict"
    sources = [
        predict / "tools" / "build_predict.cc",
        predict / "src" / "predict_db.cc",
        rime / "src" / "rime" / "dict" / "mapped_file.cc",
        rime / "src" / "rime" / "dict" / "string_table.cc",
    ]
    subprocess.run(
        [
            "g++", "-std=c++17", "-O2", "-DGLOG_USE_GLOG_EXPORT",
            "-I", str(rime / "src"),
            "-I", str(rime / "include"),
            "-I", str(config_dir),
            "-I", str(predict / "src"),
            "-o", str(tool),
            *[str(s) for s in sources],
            "-lglog", "-lmarisa",
        ],
        check=True,
    )
    return tool


def load_words(path: Path = DICT_FILE, by_order: bool = False) -> dict[str, int]:
    """读词库：`词<TAB>音节<TAB>词频`，同词保留最大词频。

    [by_order] 时对没有词频列的行按行序给权重（粤拼这类 `sort: by_weight` 却没有权重列的
    词库），越靠前权重越大。
    """
    words: dict[str, int] = {}
    started = False
    position = 0
    with path.open(encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if line.startswith("..."):
                started = True
                continue
            if not started or not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            text = parts[0]
            if len(parts) >= 3:
                try:
                    freq = int(parts[2])
                except ValueError:
                    freq = 0
            elif by_order:
                # 行序当权重，靠前的词更常见
                position += 1
                freq = max(1, 1_000_000 - position)
            else:
                continue
            if freq <= 0:
                continue
            if words.get(text, -1) < freq:
                words[text] = freq
    return words


def fetch_corpus(url: str) -> Path:
    """把 LCCC 压缩包下到缓存目录，已存在就直接用。"""
    CACHE.mkdir(parents=True, exist_ok=True)
    target = CACHE / Path(url).name
    if target.is_file() and target.stat().st_size > 0:
        return target
    part = target.with_suffix(target.suffix + ".part")
    print(f"下载 {url}", flush=True)
    with urllib.request.urlopen(url) as response, part.open("wb") as out:
        while True:
            chunk = response.read(1 << 20)
            if not chunk:
                break
            out.write(chunk)
    part.rename(target)
    print(f"语料 {target}：{target.stat().st_size} 字节", flush=True)
    return target


def collect_dict_pairs(
    words: dict[str, int], min_weight: int
) -> dict[str, dict[str, int]]:
    """把词组切成「前词 + 后词」，得到词组切分的共现表。"""
    pairs: dict[str, dict[str, int]] = collections.defaultdict(dict)
    for text, freq in words.items():
        if freq < min_weight or len(text) < 2:
            continue
        for i in range(1, len(text)):
            head, tail = text[:i], text[i:]
            if head in words and tail in words:
                row = pairs[head]
                if row.get(tail, 0) < freq:
                    row[tail] = freq
    return pairs


def collect_corpus_pairs(
    words: dict[str, int], corpus: Path, limit: int
) -> dict[str, dict[str, int]]:
    """统计语料里相邻两个词的对子。

    语料是按字切好的（空格分隔单字），先拼回原句再交给 jieba 切词；只统计两个词都在随包
    词库里的相邻对，避免把半截词当候选。
    """
    try:
        import jieba
    except ImportError as error:
        raise SystemExit("走语料那一路需要 jieba：pip install jieba") from error
    jieba.setLogLevel(60)

    pairs: dict[str, dict[str, int]] = collections.defaultdict(dict)
    try:
        read_corpus(pairs, corpus, words, limit, jieba)
    except (EOFError, OSError) as error:
        # 语料被截断时读到尾部会抛异常，前面统计到的照样能用
        print(f"  语料读取中断（{error}），按已读部分继续")
    return pairs


def read_corpus(
    pairs: dict[str, dict[str, int]],
    corpus: Path,
    words: dict[str, int],
    limit: int,
    jieba,
) -> None:
    """按行读语料并累加词对与词频计数。"""
    utterances = 0
    chars = 0
    with gzip.open(corpus, "rt", encoding="utf-8", errors="ignore") as f:
        for index, line in enumerate(f):
            if index >= limit:
                break
            try:
                dialog = json.loads(line)
            except ValueError:
                continue
            for utterance in dialog:
                text = "".join(utterance.split())
                utterances += 1
                chars += len(text)
                tokens = jieba.lcut(text)
                for head, tail in zip(tokens, tokens[1:]):
                    if head != tail and head in words and tail in words:
                        row = pairs[head]
                        row[tail] = row.get(tail, 0) + 1
                if utterances % PRUNE_EVERY == 0:
                    prune(pairs)
            if index % 50_000 == 0 and index:
                print(f"  语料 {index} 轮 / {utterances} 句 / {chars / 1e6:.1f}M 字", flush=True)
    prune(pairs)
    print(f"语料 {utterances} 句 / {chars / 1e6:.1f}M 字", flush=True)


def prune(pairs: dict[str, dict[str, int]]) -> None:
    """丢掉计数还很低的对子，控制统计过程中的内存。"""
    for head in list(pairs):
        row = pairs[head]
        for tail in [t for t, c in row.items() if c < PRUNE_BELOW]:
            del row[tail]
        if not row:
            del pairs[head]


def merge(
    sources: list[tuple[dict[str, dict[str, int]], float, int]],
    max_per_key: int,
    max_contexts: int = 0,
    min_total: int = 0,
    legacy_normalize: bool = False,
) -> tuple[list[tuple[str, str, int, dict[str, float]]], dict[str, int]]:
    """按条件概率合并几路词对。

    每一路算出 `p = count / 该前缀在本路的总数`，再乘源权重相加，所以分数是概率尺度、
    可以跨前缀比较，也保留了「这条词对有多可信」。返回 (行, 每个前缀的总数)。
    [legacy_normalize] 改用「除以该前缀在本路的最大值」，用于复现旧表或做新旧对比。
    """
    heads: set[str] = set()
    totals: dict[str, int] = collections.defaultdict(int)
    scores: dict[str, dict[str, float]] = collections.defaultdict(dict)
    detail: dict[tuple[str, str], dict[str, float]] = {}
    for name, (pairs, weight, min_count) in enumerate(sources):
        for head, row in pairs.items():
            usable = {tail: count for tail, count in row.items() if count >= min_count}
            total = sum(usable.values())
            if not total or total < min_total:
                continue
            heads.add(head)
            totals[head] += total
            target = scores[head]
            scale = max(usable.values()) if legacy_normalize else total
            for tail, count in usable.items():
                probability = count / total
                target[tail] = target.get(tail, 0.0) + weight * count / scale
                detail.setdefault((head, tail), {})[f"p{name}"] = probability

    if max_contexts and len(heads) > max_contexts:
        heads = set(sorted(heads, key=lambda head: (-totals[head], head))[:max_contexts])

    rows: list[tuple[str, str, int, dict[str, float]]] = []
    for head in sorted(heads):
        best = sorted(scores[head].items(), key=lambda kv: (-kv[1], kv[0]))[:max_per_key]
        for tail, score in best:
            rows.append((head, tail, max(1, round(score * 1000)), detail[(head, tail)]))
    return rows, dict(totals)


def add_traditional(
    rows: list[tuple[str, str, int, dict[str, float]]],
) -> list[tuple[str, str, int, dict[str, float]]]:
    """给每条前缀补一份简转繁的查询键，后继词仍保持简体由 rime 过滤。"""
    try:
        from opencc import OpenCC
    except ImportError as error:
        raise SystemExit("生成繁体联想键需要 opencc：pip install opencc") from error
    converter = OpenCC(str(ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "opencc" / "s2t.json"))
    seen = {(head, tail) for head, tail, _, _ in rows}
    extra: list[tuple[str, str, int, dict[str, float]]] = []
    for head, tail, weight, detail in rows:
        traditional = converter.convert(head)
        traditional_tail = converter.convert(tail)
        key = (traditional, traditional_tail)
        if traditional != head and key not in seen:
            seen.add(key)
            extra.append((traditional, traditional_tail, weight, detail))
    print(f"繁体前缀：{len(extra)} 条")
    return rows + extra


def write_table(rows: list[tuple[str, str, int, dict[str, float]]], output: Path) -> None:
    """把词对写成 librime-predict 的 MappedFile。"""
    rime, predict = fetch_sources()
    tool = build_tool(rime, predict)
    output.parent.mkdir(parents=True, exist_ok=True)
    payload = "".join(f"{head}\t{tail}\t{weight}\n" for head, tail, weight, _ in rows)
    subprocess.run([str(tool), str(output)], input=payload.encode("utf-8"), check=True)
    shown = output.relative_to(ROOT) if output.is_relative_to(ROOT) else output
    print(f"写出 {shown}：{output.stat().st_size} 字节")


def write_tsv(
    rows: list[tuple[str, str, int, dict[str, float]]],
    totals: dict[str, int],
    path: Path,
) -> None:
    """把每条词对的分数与各路概率写成 TSV，供 eval_predict.py 评测。"""
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as out:
        out.write("head\ttail\tscore\tp_dict\tp_corpus\ttotal\n")
        for head, tail, score, detail in rows:
            out.write(
                f"{head}\t{tail}\t{score}\t{detail.get('p0', 0):.6f}\t"
                f"{detail.get('p1', 0):.6f}\t{totals.get(head, 0)}\n"
            )


def write_manifest(
    path: Path,
    args: argparse.Namespace,
    rows: list[tuple[str, str, int, dict[str, float]]],
    totals: dict[str, int],
    output: Path,
) -> None:
    """写生成参数与校验信息，供复现与追溯。"""
    digest = hashlib.sha256(output.read_bytes()).hexdigest()
    payload = {
        "generator": "dict/build_predict.py",
        "purpose": "上屏后联想（下一词预测），不参与组字解码",
        "source": {
            "dictionary": str(DICT_FILE.relative_to(ROOT)),
            "corpus": None if args.corpus == "none" else LCCC_URL,
            "corpus_license": "dict/lccc.LICENSE",
            "librime": LIBRIME_VERSION,
            "librime_predict": PREDICT_COMMIT,
        },
        "params": {
            "min_weight": args.min_weight,
            "max_per_key": args.max_per_key,
            "corpus_min_count": args.corpus_min_count,
            "corpus_limit": args.corpus_limit,
            "corpus_weight": args.corpus_weight,
            "dict_weight": args.dict_weight,
            "max_contexts": args.max_contexts,
            "min_total": args.min_total,
            "score_mode": args.score,
        },
        "score": "per-key-max：weight = round(1000 * Σ_s w_s · count_s / max_s)；"
                 "probability：分母换成该前缀在本路的出现总数",
        "table": {
            "prefixes": len({head for head, _, _, _ in rows}),
            "rows": len(rows),
            "bytes": output.stat().st_size,
            "sha256": digest,
            "context_totals": len(totals),
        },
    }
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    shown = path.relative_to(ROOT) if path.is_relative_to(ROOT) else path
    print(f"写出 {shown}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--min-weight", type=int, default=500, help="参与切分的词组最低词频")
    parser.add_argument("--max-per-key", type=int, default=12, help="每条前缀最多留几个后继词")
    parser.add_argument(
        "--corpus",
        choices=("lccc", "none"),
        default="lccc",
        help="是否并入对话语料的词对（none 只用词库切分）",
    )
    parser.add_argument("--corpus-min-count", type=int, default=5, help="语料词对最低出现次数")
    parser.add_argument("--corpus-limit", type=int, default=10**9, help="只读语料前几轮对话")
    parser.add_argument("--corpus-weight", type=float, default=1.0, help="语料词对的合并权重")
    parser.add_argument("--dict-weight", type=float, default=0.5, help="词库切分词对的合并权重")
    parser.add_argument("--max-contexts", type=int, default=0, help="最多保留几个前缀，0 为不截断")
    parser.add_argument("--min-total", type=int, default=0, help="一路里该前缀的出现总数低于它就丢掉")
    parser.add_argument("--dict", type=Path, default=DICT_FILE, help="词库路径")
    parser.add_argument(
        "--by-order",
        action="store_true",
        help="词库没有词频列时按行序给权重（粤拼词库这种）",
    )
    parser.add_argument("--output", type=Path, default=OUTPUT, help="predict.db 输出路径")
    parser.add_argument("--emit-tsv", type=Path, default=None, help="把词对与各路概率写成 TSV")
    parser.add_argument("--no-manifest", action="store_true", help="不写 manifest")
    parser.add_argument("--emit-only", action="store_true", help="只算词对、不建 predict.db（给 build_gram.py 喂料）")
    parser.add_argument(
        "--score",
        choices=("per-key-max", "probability"),
        default="per-key-max",
        help="跨源合并的算分方式：per-key-max 按该前缀在本路的最大值归一，probability 用条件概率",
    )
    args = parser.parse_args()

    words = load_words(args.dict, args.by_order)
    print(f"词库 {len(words)} 条")
    dict_pairs = collect_dict_pairs(words, args.min_weight)
    print(f"词库切分：{len(dict_pairs)} 个前缀 / {sum(len(r) for r in dict_pairs.values())} 条")

    sources = [(dict_pairs, args.dict_weight, 1)]
    if args.corpus == "lccc":
        corpus = fetch_corpus(LCCC_URL)
        corpus_pairs = collect_corpus_pairs(words, corpus, args.corpus_limit)
        print(
            f"语料词对：{len(corpus_pairs)} 个前缀 / "
            f"{sum(len(r) for r in corpus_pairs.values())} 条"
        )
        sources.append((corpus_pairs, args.corpus_weight, args.corpus_min_count))

    rows, totals = merge(
        sources, args.max_per_key, args.max_contexts, args.min_total, args.score == "per-key-max"
    )
    rows = add_traditional(rows)
    print(f"合并后 {len(rows)} 条 / {len({r[0] for r in rows})} 个前缀")

    if not args.emit_only:
        write_table(rows, args.output)
    if args.emit_tsv:
        write_tsv(rows, totals, args.emit_tsv)
        print(f"写出 {args.emit_tsv}：{len(rows)} 条")
    if not args.no_manifest:
        write_manifest(args.output.parent / "predict.manifest.json", args, rows, totals, args.output)


if __name__ == "__main__":
    main()
