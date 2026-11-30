#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成字形输入方案（笔画 / 仓颉）的随包码表。

用法：
  python3 dict/build_shape_dicts.py [--source /path/to/rime-ice] [--stroke --cangjie]

码表来源固定版本，按雾凇 8105 字频排序：
  笔画：rime/rime-stroke 的 stroke.dict.yaml（LGPL-3.0），h/s/p/n/z 五笔画
  仓颉：Jackchows/Cangjie5 的 Cangjie5.txt（MIT），仓颉五代
两张表都是繁体字面，统一过一遍 HanVariant 的繁转简，词面与其它词库一样存简体；
8105 以外的字只留基本汉字扩展 A，增补平面与部首、笔画、兼容汉字丢掉（本机字体画不出）。

输出 engine-rime/src/main/assets/rime/zheguang_stroke.dict.yaml 与 zheguang_cangjie.dict.yaml。
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DICT_DIR = Path(__file__).resolve().parent
ASSETS = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime"
CACHE_DIR = Path("/tmp/zg-shape")

STROKE_URL = (
    "https://raw.githubusercontent.com/rime/rime-stroke/"
    "1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48/stroke.dict.yaml"
)
STROKE_FILE = "stroke.dict.yaml"
CANGJIE_URL = (
    "https://raw.githubusercontent.com/Jackchows/Cangjie5/"
    "c9b64e77951cba48bdfa5de8eaedd1a908666b9b/Cangjie5.txt"
)
CANGJIE_FILE = "Cangjie5.txt"
ICE_SOURCE_TEMPLATE = (
    "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/{name}.dict.yaml"
)
ICE_CACHE = Path("/tmp/rime-ice")

HAN_T2S = ROOT / "core" / "src" / "main" / "resources" / "han_t2s.tsv.gz"

STROKE_OUT = ASSETS / "zheguang_stroke.dict.yaml"
CANGJIE_OUT = ASSETS / "zheguang_cangjie.dict.yaml"

STROKE_HEADER = """\
# Rime dictionary
# encoding: utf-8

# 五笔画码表：字<TAB>hspnz 编码<TAB>权重
# 数据来自 rime/rime-stroke（LGPL-3.0），由 dict/build_shape_dicts.py 生成，别手改
---
name: zheguang_stroke
version: "1.0"
sort: by_weight
use_preset_vocabulary: true
vocabulary: essay
max_phrase_length: 1
columns:
  - text
  - code
  - weight
...

"""

CANGJIE_HEADER = """\
# Rime dictionary
# encoding: utf-8

# 仓颉五代码表：字<TAB>仓颉码<TAB>权重
# 数据来自 Jackchows/Cangjie5（MIT），由 dict/build_shape_dicts.py 生成，别手改
---
name: zheguang_cangjie
version: "1.0"
sort: by_weight
use_preset_vocabulary: true
vocabulary: essay
max_phrase_length: 1
columns:
  - text
  - code
  - weight
...

"""

# 扩展 A 的字没有 8105 字频，按最低权重的同量级参与排序
EXT_A_WEIGHT = 1
EXT_A_RANGE = (0x3400, 0x4DBF)


def fetch(url: str, name: str) -> Path:
    """下载到缓存目录；已有同名文件就直接用。"""
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    target = CACHE_DIR / name
    if target.is_file() and target.stat().st_size > 0:
        return target
    with urllib.request.urlopen(url) as response:
        data = response.read()
    target.write_bytes(data)
    digest = hashlib.sha256(data).hexdigest()
    print(f"下载 {name} {len(data)} 字节 sha256={digest}")
    return target


def read_ice_table(name: str, source: Path | None) -> Path:
    """取一张 rime-ice 词库：有本地副本就读本地，否则下载到 /tmp。"""
    if source is not None:
        local = source / "cn_dicts" / f"{name}.dict.yaml"
        return local if local.exists() else source / f"{name}.dict.yaml"
    ICE_CACHE.mkdir(parents=True, exist_ok=True)
    target = ICE_CACHE / "cn_dicts" / f"{name}.dict.yaml"
    if target.is_file() and target.stat().st_size > 0:
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(ICE_SOURCE_TEMPLATE.format(name=name)) as response:
        target.write_bytes(response.read())
    return target


def char_weights(table: Path) -> dict[str, int]:
    """单字权重：同字多条读音（多音字）的权重相加。"""
    weights: dict[str, int] = {}
    in_body = False
    with table.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line or line.startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 3:
                continue
            try:
                weight = int(float(fields[2]))
            except ValueError:
                continue
            weights[fields[0]] = weights.get(fields[0], 0) + weight
    return weights


def simp_map() -> dict[str, str]:
    """繁转简：繁 -> 简。"""
    mapping: dict[str, str] = {}
    with gzip.open(HAN_T2S, "rt", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not line or "\t" not in line:
                continue
            source, target = line.split("\t", 1)
            if len(source) == 1 and len(target) == 1:
                mapping[source] = target
    return mapping


def rank_of(char: str, weights: dict[str, int]) -> int:
    """一个字的排序权重：8105 里的用字频，扩展 A 给最低一档，其余返回 0 表示不收。"""
    weight = weights.get(char)
    if weight is not None:
        return weight
    point = ord(char[0]) if char else 0
    if EXT_A_RANGE[0] <= point <= EXT_A_RANGE[1]:
        return EXT_A_WEIGHT
    return 0


def write_rows(path: Path, header: str, rows: list[tuple[str, str, int]]) -> None:
    rows.sort(key=lambda row: (-row[2], row[0], row[1]))
    with path.open("w", encoding="utf-8") as handle:
        handle.write(header)
        for char, code, weight in rows:
            handle.write(f"{char}\t{code}\t{weight}\n")
    print(f"{path.name}: {len(rows)} 条，{path.stat().st_size / 1024:.0f} KB")


def build_stroke(weights: dict[str, int], simplify: dict[str, str]) -> None:
    """笔画码表：rime-stroke 的 stroke.dict.yaml。"""
    source = fetch(STROKE_URL, STROKE_FILE)
    rows: dict[tuple[str, str], int] = {}
    in_body = False
    with source.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line or line.startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 2:
                continue
            char, code = fields[0], fields[1]
            if len(char) != 1 or not code or not set(code) <= set("hspnz"):
                continue
            weight = rank_of(char, weights)
            if weight <= 0:
                continue
            char = simplify.get(char, char)
            key = (char, code)
            rows[key] = max(rows.get(key, 0), weight)
    write_rows(STROKE_OUT, STROKE_HEADER, [(c, k, w) for (c, k), w in rows.items()])


def build_cangjie(weights: dict[str, int], simplify: dict[str, str]) -> None:
    """仓颉码表：Jackchows/Cangjie5 的 Cangjie5.txt。"""
    source = fetch(CANGJIE_URL, CANGJIE_FILE)
    rows: dict[tuple[str, str], int] = {}
    with source.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            fields = line.split("\t")
            if len(fields) < 2:
                continue
            char, code = fields[0], fields[1]
            # 表头与注释行、多字行、非字母码（含 * 的变体码）都不要
            if len(char) != 1 or not code or not code.isalpha() or not code.islower():
                continue
            weight = rank_of(char, weights)
            if weight <= 0:
                continue
            char = simplify.get(char, char)
            key = (char, code)
            rows[key] = max(rows.get(key, 0), weight)
    write_rows(CANGJIE_OUT, CANGJIE_HEADER, [(c, k, w) for (c, k), w in rows.items()])


def main() -> int:
    parser = argparse.ArgumentParser(description="生成笔画 / 仓颉码表")
    parser.add_argument("--source", type=Path, default=None, help="本地 rime-ice 仓库副本")
    parser.add_argument("--stroke", action="store_true", help="只生成笔画码表")
    parser.add_argument("--cangjie", action="store_true", help="只生成仓颉码表")
    args = parser.parse_args()

    weights = char_weights(read_ice_table("8105", args.source))
    if len(weights) < 8000:
        print(f"字频表看起来不完整：{len(weights)} 个字", file=sys.stderr)
        return 1
    simplify = simp_map()

    both = not (args.stroke or args.cangjie)
    if both or args.stroke:
        build_stroke(weights, simplify)
    if both or args.cangjie:
        build_cangjie(weights, simplify)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
