#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成简繁互转表 `core/src/main/resources/han_t2s.tsv.gz` 与 `han_s2t.tsv.gz`。

表里每行 `源<TAB>目标`；一对多时取 OpenCC 排在第一位的写法。
词库统一存简体（t2s），繁体模式下显示候选时再转回繁体（s2t），两张表都按最长的词条优先匹配。

用法：
  python3 dict/build_han_variants.py                    # 下载 OpenCC 词典到 /tmp 再生成
  python3 dict/build_han_variants.py --source-dir DIR   # 用本地已下载的四份 txt
"""

from __future__ import annotations

import argparse
import gzip
import urllib.request
from pathlib import Path

TAG = "ver.1.1.9"
BASE_URL = "https://raw.githubusercontent.com/BYVoid/OpenCC/" + TAG + "/data/dictionary/"
CACHE_DIR = Path("/tmp/opencc-han")

ROOT = Path(__file__).resolve().parent.parent
RESOURCES = ROOT / "core" / "src" / "main" / "resources"
OUTPUT_T2S = RESOURCES / "han_t2s.tsv.gz"
OUTPUT_S2T = RESOURCES / "han_s2t.tsv.gz"
LICENSE = RESOURCES / "han_variants.LICENSE.txt"

# 繁→简：字表 + 词表（词表负责 乾隆、瞭解 这类按字转不对的）
T2S_SOURCES = ("TSCharacters.txt", "TSPhrases.txt")
# 简→繁：同上
S2T_SOURCES = ("STCharacters.txt", "STPhrases.txt")

LICENSE_TEXT = """简繁互转表 han_t2s.tsv.gz / han_s2t.tsv.gz 的来源

由 OpenCC {tag} 的 TSCharacters / TSPhrases（繁→简）与 STCharacters / STPhrases（简→繁）
转换而来，每行「源<TAB>目标」，一对多时取 OpenCC 排在第一位的写法。

OpenCC 1.1.9: https://github.com/BYVoid/OpenCC
许可：Apache License 2.0
生成脚本：dict/build_han_variants.py
"""


def fetch(name: str, source_dir: Path | None) -> list[str]:
    """读一份词典：给定目录就直接读，否则从 OpenCC 仓库下载并缓存。"""
    if source_dir is not None:
        return (source_dir / name).read_text(encoding="utf-8").splitlines()
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    cached = CACHE_DIR / name
    if not cached.is_file():
        with urllib.request.urlopen(BASE_URL + name, timeout=60) as response:
            cached.write_bytes(response.read())
    return cached.read_text(encoding="utf-8").splitlines()


def build(names: tuple[str, ...], source_dir: Path | None) -> dict[str, str]:
    """把几份词典合成一张映射，后读的词表覆盖字表。"""
    table: dict[str, str] = {}
    for name in names:
        for line in fetch(name, source_dir):
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) < 2:
                continue
            key = fields[0].strip()
            # 一对多取第一个候选，和 OpenCC 自身的默认选择一致
            value = fields[1].split(" ")[0].strip()
            if not key or not value:
                continue
            # 单字转成自己没意义；多字的「转成自己」是保护词条（乾隆、皇后），要留着，
            # 否则这类词会被按字拆开转错
            if key == value and len(key) == 1:
                continue
            table[key] = value
    return table


def write(table: dict[str, str], output: Path) -> None:
    """按字典序写一张表；顺序无关，固定下来只为了 diff 稳定。"""
    body = "".join(f"{key}\t{table[key]}\n" for key in sorted(table))
    output.write_bytes(gzip.compress(body.encode("utf-8"), 9))
    print(f"{output.name}: {len(table)} 条 / {output.stat().st_size} 字节")


def main() -> None:
    parser = argparse.ArgumentParser(description="生成简繁互转表")
    parser.add_argument("--source-dir", type=Path, help="放着四份 OpenCC 词典 txt 的目录")
    args = parser.parse_args()

    t2s = build(T2S_SOURCES, args.source_dir)
    s2t = build(S2T_SOURCES, args.source_dir)
    if not t2s or not s2t:
        raise SystemExit("词典读不到，检查 --source-dir 或网络")
    RESOURCES.mkdir(parents=True, exist_ok=True)
    write(t2s, OUTPUT_T2S)
    write(s2t, OUTPUT_S2T)
    LICENSE.write_text(LICENSE_TEXT.format(tag=TAG), encoding="utf-8")


if __name__ == "__main__":
    main()
