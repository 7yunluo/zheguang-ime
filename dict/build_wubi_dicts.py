#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成桌面端五笔 86 码表与单字全码映射表。

产出两份同源资产（放在 engine-rime/src/main/assets/rime-wubi/，不打进 Android APK）：
  1. `zheguang_wubi86.dict.yaml`
     - 以 rime/rime-wubi（LGPL-3.0）的 `wubi86.dict.yaml` 为标准王码 86 主干，
       完整保留 25 个一级简码及其 2 码造词 stem、标准二级/三级简码与单字全码，
       剔除仅繁体单字以消除 1300+ 组无意义的简繁重码（繁体输出由 OpenCC 统一负责），
       覆盖 8105 通用规范简体汉字与现代 BMP 汉字。
     - 吸收 KyleBing/rime-wubi86-jidian（MIT）的现代简体纯汉字词条与补充字（如 𰻝），
       并以本仓 `zheguang_pinyin_26.dict.yaml` 校验并补充高频现代词汇（严格规避口语碎片、
       不破坏 1/2/3 级简码、不压过既有四码单字首位）。
  2. `wubi86_chars.tsv`
     - UTF-8 TSV：`<单字>\\t<最长/全码五笔86编码>\\n`，按字符码位排序，
       供 `desktop-sync-rs` 按标准 86 五笔构词规则编码跨平台共享多字词组。

用法：
  python3 dict/build_wubi_dicts.py [--source-wubi /path/to/wubi86.dict.yaml]
                                   [--source-jidian /path/to/wubi86_jidian.dict.yaml]
                                   [--source-jidian-extra /path/to/wubi86_jidian_extra.dict.yaml]
"""

from __future__ import annotations

import argparse
import collections
import gzip
import hashlib
import sys
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PINYIN_26 = (
    ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_pinyin_26.dict.yaml"
)
HAN_T2S = ROOT / "core" / "src" / "main" / "resources" / "han_t2s.tsv.gz"
OUT_DIR = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime-wubi"
DICT_OUT = OUT_DIR / "zheguang_wubi86.dict.yaml"
CHARS_OUT = OUT_DIR / "wubi86_chars.tsv"
CACHE_DIR = Path(tempfile.gettempdir()) / "zg-wubi"

RIME_WUBI_COMMIT = "3c3ae84262477f41dadb20aff6bc2b39fa3b38de"
RIME_WUBI_URL = (
    f"https://raw.githubusercontent.com/rime/rime-wubi/{RIME_WUBI_COMMIT}/wubi86.dict.yaml"
)
RIME_WUBI_SHA256 = "f833d86b72341fe82e069a425b6625f29ef85f1bc0f34f6fb7975fe514888b5a"

JIDIAN_COMMIT = "4d08110b8080f6577dad733ada7e5ae5c5e878fd"
JIDIAN_URL = (
    f"https://raw.githubusercontent.com/KyleBing/rime-wubi86-jidian/{JIDIAN_COMMIT}/wubi86_jidian.dict.yaml"
)
JIDIAN_SHA256 = "89df3685e4a0c3d319a1c56a3a64e3df4ee3bfa3ba3892a6dadc77b21c989c5b"

JIDIAN_EXTRA_URL = (
    f"https://raw.githubusercontent.com/KyleBing/rime-wubi86-jidian/{JIDIAN_COMMIT}/wubi86_jidian_extra.dict.yaml"
)
JIDIAN_EXTRA_SHA256 = "3cf5f6110ab0df9157009bb88d3164c5405c970218e6888d08c5e67fc97a6e9c"

# 王码五笔 86 标准一级简码与对应 2 码造词 stem
LEVEL1_STANDARD: dict[str, tuple[str, str]] = {
    "a": ("工", "aa"),
    "b": ("了", "bn"),
    "c": ("以", "ny"),
    "d": ("在", "dh"),
    "e": ("有", "de"),
    "f": ("地", "fb"),
    "g": ("一", "gg"),
    "h": ("上", "hh"),
    "i": ("不", "gi"),
    "j": ("是", "jg"),
    "k": ("中", "kh"),
    "l": ("国", "lg"),
    "m": ("同", "mg"),
    "n": ("民", "na"),
    "o": ("为", "yl"),
    "p": ("这", "yp"),
    "q": ("我", "tr"),
    "r": ("的", "rq"),
    "s": ("要", "sv"),
    "t": ("和", "tk"),
    "u": ("产", "ut"),
    "v": ("发", "nt"),
    "w": ("人", "ww"),
    "x": ("经", "xc"),
    "y": ("主", "yg"),
}

# 避免把口语碎片（如“的时候”“都是”“不是”“我觉得”）灌进五笔四码词库破坏低重码体验
FRAGMENT_STOP_CHARS = frozenset(
    "的了是在不有我你他她它这那也都很要把被给和与或而但却还只又再才已没让从向往到于为以之个么呢吧啊吗呀哦嘛啦呗啥谁哪怎"
)

DICT_HEADER = """\
# Rime dictionary
# encoding: utf-8

# 晢珖五笔 86 码表：词条<TAB>五笔86编码<TAB>权重[<TAB>造词码(stem)]
# 数据源：rime/rime-wubi（LGPL-3.0）+ KyleBing/rime-wubi86-jidian（MIT）+ zheguang_pinyin_26 词频校验
# 由 dict/build_wubi_dicts.py 自动生成，请勿手改
---
name: zheguang_wubi86
version: "1.0"
sort: by_weight
use_preset_vocabulary: false
columns:
  - text
  - code
  - weight
  - stem
encoder:
  exclude_patterns:
    - '^z.*$'
  rules:
    - length_equal: 2
      formula: "AaAbBaBb"
    - length_equal: 3
      formula: "AaBaCaCb"
    - length_in_range: [4, 10]
      formula: "AaBaCaZa"
...

"""


def is_valid_wubi_code(code: str) -> bool:
    return bool(code) and len(code) <= 4 and all("a" <= ch <= "y" for ch in code)


def is_han_char(ch: str) -> bool:
    if len(ch) != 1:
        return False
    cp = ord(ch)
    return (
        cp == 0x3007
        or (0x3400 <= cp <= 0x4DBF)
        or (0x4E00 <= cp <= 0x9FFF)
        or (0x20000 <= cp <= 0x323AF)
    )


def is_bmp_han(ch: str) -> bool:
    return len(ch) == 1 and (0x4E00 <= ord(ch) <= 0x9FFF)


def fetch(url: str, filename: str, expected_sha256: str, override: Path | None) -> Path:
    if override is not None:
        if not override.is_file():
            raise FileNotFoundError(f"找不到本地文件：{override}")
        return override
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    target = CACHE_DIR / filename
    if target.is_file() and target.stat().st_size > 0:
        digest = hashlib.sha256(target.read_bytes()).hexdigest()
        if digest == expected_sha256:
            return target
    with urllib.request.urlopen(url, timeout=30) as response:
        data = response.read()
    digest = hashlib.sha256(data).hexdigest()
    if digest != expected_sha256:
        raise ValueError(
            f"{filename} 校验失败：期望 {expected_sha256}，实际 {digest}"
        )
    target.write_bytes(data)
    print(f"下载 {filename}: {len(data)} 字节 sha256={digest[:16]}...")
    return target


def load_t2s() -> set[str]:
    """返回所有繁简有别的繁体单字集合。"""
    trad: set[str] = set()
    with gzip.open(HAN_T2S, "rt", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if "\t" not in line:
                continue
            src, dst = line.split("\t", 1)
            if len(src) == 1 and len(dst) == 1 and src != dst:
                trad.add(src)
    return trad


def load_pinyin_reference() -> tuple[dict[str, int], dict[str, int]]:
    """读取本仓 zheguang_pinyin_26.dict.yaml 的单字集合/字频与词组词频。"""
    singles: dict[str, int] = {}
    phrases: dict[str, int] = {}
    in_body = False
    with PINYIN_26.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\r\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 3:
                continue
            text = parts[0]
            try:
                weight = int(float(parts[2]))
            except ValueError:
                continue
            if len(text) == 1:
                singles[text] = singles.get(text, 0) + weight
            else:
                if weight > phrases.get(text, 0):
                    phrases[text] = weight
    return singles, phrases


def parse_rime_dict(path: Path) -> list[tuple[str, str, int, str]]:
    entries: list[tuple[str, str, int, str]] = []
    in_body = False
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\r\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            text, code = parts[0], parts[1]
            if not text or not is_valid_wubi_code(code):
                continue
            weight = 0
            if len(parts) >= 3 and parts[2]:
                try:
                    weight = int(float(parts[2]))
                except ValueError:
                    weight = 0
            stem = parts[3] if len(parts) >= 4 else ""
            if stem and not is_valid_wubi_code(stem):
                stem = ""
            entries.append((text, code, weight, stem))
    return entries


def encode_phrase(word: str, primary_codes: dict[str, str]) -> str | None:
    chars = list(word)
    if len(chars) < 2:
        return None
    codes = [primary_codes.get(ch) for ch in chars]
    if any(c is None or len(c) < 2 for c in codes):
        return None
    if len(chars) == 2:
        code = codes[0][:2] + codes[1][:2]  # type: ignore[index]
    elif len(chars) == 3:
        code = codes[0][0] + codes[1][0] + codes[2][:2]  # type: ignore[index]
    else:
        code = codes[0][0] + codes[1][0] + codes[2][0] + codes[-1][0]  # type: ignore[index]
    return code if len(code) == 4 and is_valid_wubi_code(code) else None


def scale_rw_weight(raw_weight: int, is_common_char: bool) -> int:
    if raw_weight > 0:
        return max(1, (raw_weight + 50) // 100)
    return 1 if is_common_char else 0


def build_wubi_assets(
    source_wubi: Path | None = None,
    source_jidian: Path | None = None,
    source_jidian_extra: Path | None = None,
) -> int:
    rw_path = fetch(RIME_WUBI_URL, "wubi86.dict.yaml", RIME_WUBI_SHA256, source_wubi)
    jd_path = fetch(JIDIAN_URL, "wubi86_jidian.dict.yaml", JIDIAN_SHA256, source_jidian)
    jde_path = fetch(
        JIDIAN_EXTRA_URL,
        "wubi86_jidian_extra.dict.yaml",
        JIDIAN_EXTRA_SHA256,
        source_jidian_extra,
    )

    trad_all = load_t2s()
    py_singles, py_phrases = load_pinyin_reference()
    trad_only = trad_all - set(py_singles.keys())

    rw_entries = parse_rime_dict(rw_path)
    jd_entries = parse_rime_dict(jd_path)
    jde_entries = parse_rime_dict(jde_path)

    # 1. 聚合单字编码，用于生成 wubi86_chars.tsv（覆盖全部 BMP + 8105 简体字）
    char_candidates: dict[str, list[tuple[str, int]]] = collections.defaultdict(list)
    char_stems: dict[str, str] = {}
    for code, (ch, stem) in LEVEL1_STANDARD.items():
        char_stems[ch] = stem

    for text, code, weight, stem in rw_entries:
        if len(text) == 1 and is_han_char(text):
            char_candidates[text].append((code, weight))
            if stem and text not in char_stems:
                char_stems[text] = stem

    # 补充 rime-wubi 缺失但极点五笔有的 8105/现代字（如 𰻝）
    jd_supplement_singles: list[tuple[str, str, int]] = []
    for text, code, weight, _ in jd_entries:
        if len(text) == 1 and is_han_char(text) and text not in char_candidates:
            if text in py_singles or (is_bmp_han(text) and text not in trad_only):
                char_candidates[text].append((code, max(weight, 10)))
                jd_supplement_singles.append((text, code, max(weight, 10)))

    # 每个单字选出最长/主全码（优先匹配 stem 前缀，再按码长降序、权重降序、字典序稳定）
    primary_codes: dict[str, str] = {}
    for ch, items in char_candidates.items():
        if not (is_bmp_han(ch) or ch in py_singles):
            continue
        stem = char_stems.get(ch, "")
        valid_items = [(c, w) for c, w in items if len(c) >= 2]
        if not valid_items:
            continue
        best_code = max(
            valid_items,
            key=lambda it: (
                1 if (not stem or it[0].startswith(stem)) else 0,
                len(it[0]),
                it[1],
                it[0],
            ),
        )[0]
        primary_codes[ch] = best_code

    # 2. 组装 zheguang_wubi86.dict.yaml 的单字与词组条目
    # key=(text, code) -> [weight, stem]
    table: dict[tuple[str, str], list[object]] = {}
    kept_single_chars: set[str] = set()
    code_single_min_weight: dict[str, int] = {}

    def put_entry(text: str, code: str, weight: int, stem: str = "") -> None:
        key = (text, code)
        existing = table.get(key)
        if existing is None:
            table[key] = [weight, stem]
        else:
            if weight > existing[0]:  # type: ignore[operator]
                existing[0] = weight
            if stem and not existing[1]:
                existing[1] = stem

    # 2a. 先写入 rime-wubi 标准单字（覆盖全部 8105 简体字 + 非纯繁体 BMP 字）
    for text, code, raw_weight, stem in rw_entries:
        if len(text) != 1 or not is_han_char(text):
            continue
        if len(code) == 1:
            # 一级简码严格按王码 86 标准与 stem 写入
            std = LEVEL1_STANDARD.get(code)
            if std is None or std[0] != text:
                continue
            stem = std[1]
        in_py = text in py_singles
        if not (in_py or (is_bmp_han(text) and text not in trad_only)):
            continue
        w = scale_rw_weight(raw_weight, in_py)
        put_entry(text, code, w, stem)
        kept_single_chars.add(text)
        if len(code) == 4 and w > 0:
            prev = code_single_min_weight.get(code)
            if prev is None or w < prev:
                code_single_min_weight[code] = w

    for text, code, _ in jd_supplement_singles:
        if len(code) >= 2:
            put_entry(text, code, max(1, py_singles.get(text, 10)))
            kept_single_chars.add(text)

    # 2b. 写入 rime-wubi 核心简体四码词组
    existing_phrases: set[str] = set()
    code_counts: collections.Counter[str] = collections.Counter(c for _, c in table)
    for text, code, raw_weight, _ in rw_entries:
        if len(text) < 2 or len(code) != 4:
            continue
        if not all(is_han_char(ch) and ch not in trad_only for ch in text):
            continue
        w = scale_rw_weight(raw_weight, False)
        put_entry(text, code, w)
        existing_phrases.add(text)
        code_counts[code] += 1

    # 2c. 补充极点五笔（主表 + 扩展表）的现代简体纯汉字四码词组（严格符合 86 构词规则，不抢单字首位）
    added_jidian = 0
    for src_entries in (jd_entries, jde_entries):
        for text, code, _, _ in src_entries:
            if not (2 <= len(text) <= 6) or len(code) != 4:
                continue
            if text in existing_phrases:
                continue
            if not all(ch in kept_single_chars for ch in text):
                continue
            if encode_phrase(text, primary_codes) != code:
                continue
            py_w = py_phrases.get(text, 0)
            # 仅收录有现代词频支撑或极点主表常见词，避免冷僻生造词抬高重码
            if src_entries is jde_entries and py_w < 50:
                continue
            w = max(50, py_w * 400) if py_w > 0 else 100
            single_floor = code_single_min_weight.get(code)
            if single_floor is not None:
                w = min(w, max(1, single_floor - 1))
            put_entry(text, code, w)
            existing_phrases.add(text)
            code_counts[code] += 1
            added_jidian += 1

    # 2d. 补充本仓 zheguang_pinyin_26 的高频现代词汇（跳过口语碎片，仅填补空码或低重码位，不压单字首位）
    added_modern = 0
    for text, py_w in sorted(py_phrases.items(), key=lambda it: -it[1]):
        if py_w < 1500:
            break
        if not (2 <= len(text) <= 5) or text in existing_phrases:
            continue
        if any(ch in FRAGMENT_STOP_CHARS for ch in text):
            continue
        if not all(ch in py_singles and ch in kept_single_chars for ch in text):
            continue
        code = encode_phrase(text, primary_codes)
        if code is None:
            continue
        # 空码位直接收录；已有 1 条候选时仅收录超高频现代词（>= 3000）
        existing_n = code_counts[code]
        if existing_n >= 2 or (existing_n == 1 and py_w < 3000):
            continue
        w = py_w * 400
        single_floor = code_single_min_weight.get(code)
        if single_floor is not None:
            w = min(w, max(1, single_floor - 1))
        put_entry(text, code, w)
        existing_phrases.add(text)
        code_counts[code] += 1
        added_modern += 1

    # 3. 强约束自检
    level1_actual = [(c, t, s) for (t, c), (w, s) in table.items() if len(c) == 1]
    assert len(level1_actual) == 25, f"一级简码数量异常：{len(level1_actual)}"
    for code, (std_char, std_stem) in LEVEL1_STANDARD.items():
        matches = [(t, s) for (t, c), (_, s) in table.items() if c == code]
        assert matches == [(std_char, std_stem)], (
            f"一级简码 {code} 异常：期望 {(std_char, std_stem)}，实际 {matches}"
        )

    short_phrases = [
        (t, c) for (t, c) in table.keys() if len(t) > 1 and len(c) < 4
    ]
    assert not short_phrases, f"发现短码词组污染 1-3 级简码：{short_phrases[:5]}"

    z_entries = [(t, c) for (t, c) in table.keys() if not is_valid_wubi_code(c)]
    assert not z_entries, f"发现非法编码（含 z 或超长）：{z_entries[:5]}"

    for ch, expected in [
        ("一", "ggll"),
        ("工", "aaaa"),
        ("我", "trnt"),
        ("的", "rqyy"),
        ("中", "khk"),
        ("国", "lgyi"),
        ("折", "rrh"),
        ("光", "iqb"),
        ("民", "nav"),
        ("已", "nnnn"),
        ("了", "bnh"),
        ("不", "gii"),
        ("在", "dhfd"),
        ("有", "def"),
    ]:
        actual = primary_codes.get(ch)
        assert actual == expected, f"wubi86_chars.tsv 校验失败：{ch} 期望 {expected}，实际 {actual}"

    # 4. 写出文件（UTF-8，LF 换行）
    OUT_DIR.mkdir(parents=True, exist_ok=True)

    # 排序：码长升序 -> 编码升序 -> 权重降序 -> 词条升序，方便 diff 与肉眼检查
    rows = sorted(
        ((text, code, int(meta[0]), str(meta[1])) for (text, code), meta in table.items()),
        key=lambda row: (len(row[1]), row[1], -row[2], row[0]),
    )
    with DICT_OUT.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(DICT_HEADER)
        for text, code, weight, stem in rows:
            if stem:
                handle.write(f"{text}\t{code}\t{weight}\t{stem}\n")
            else:
                handle.write(f"{text}\t{code}\t{weight}\n")

    with CHARS_OUT.open("w", encoding="utf-8", newline="\n") as handle:
        for ch in sorted(primary_codes.keys(), key=ord):
            handle.write(f"{ch}\t{primary_codes[ch]}\n")

    single_rows = sum(1 for r in rows if len(r[0]) == 1)
    phrase_rows = len(rows) - single_rows
    py_covered = len(set(py_singles.keys()) & kept_single_chars)
    print(
        f"{DICT_OUT.name}: {len(rows)} 条（单字条目 {single_rows} / 独立单字 {len(kept_single_chars)}，"
        f"词组 {phrase_rows}，含极点补充 {added_jidian} + 现代高频词 {added_modern}），"
        f"{DICT_OUT.stat().st_size / 1024:.0f} KB"
    )
    print(
        f"zheguang_pinyin_26 单字覆盖：{py_covered}/{len(py_singles)} "
        f"({100.0 * py_covered / len(py_singles):.2f}%)"
    )
    print(
        f"{CHARS_OUT.name}: {len(primary_codes)} 字，{CHARS_OUT.stat().st_size / 1024:.0f} KB"
    )
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="生成五笔 86 码表与单字全码表")
    parser.add_argument("--source-wubi", type=Path, default=None, help="本地 rime-wubi 的 wubi86.dict.yaml")
    parser.add_argument("--source-jidian", type=Path, default=None, help="本地 wubi86_jidian.dict.yaml")
    parser.add_argument("--source-jidian-extra", type=Path, default=None, help="本地 wubi86_jidian_extra.dict.yaml")
    args = parser.parse_args()
    return build_wubi_assets(
        source_wubi=args.source_wubi,
        source_jidian=args.source_jidian,
        source_jidian_extra=args.source_jidian_extra,
    )


if __name__ == "__main__":
    raise SystemExit(main())
