#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""安卓笔画输入法（zheguang_stroke）离线独立质量门禁与量化对比评测。

检查项：
1. 硬性红线：全链路零 `⼄`(U+2F04)/`𠃍`(U+200CB)/`㇕`(U+31D5) 残留、5 号键统一为 `㇜`(U+31DC)、Schema 配置合规；
2. 词库结构与覆盖：`engine/src/main/resources/stroke_dict.tsv.gz` 与
   `engine-rime/src/main/assets/rime/zheguang_stroke.dict.yaml` 体积、分层、
   Top-3500 覆盖率（含 乾/於/徵/夥/吒）、繁转简串码回归、〇 降权；
3. 量化效率与候选质量对比（对照阶段 1 基线）：
   - Top-500 / 1500 / 3500 高频字平均需画数与频次加权均画（Top-1 / Top-5 / Top-9）；
   - 全量 1~5 画前缀生僻/Ext-A 倒挂率与 30 个典型前缀 Ext-A 清零；
   - 21 个典型高频/多笔画难字出字画数；
   - 20 例常见倒插笔容错命中率 & 通配符 `*` 候选质量；
   - 可通过 `--engine-json <路径>` 直接校核真实 Kotlin `StrokeEngine` 导出结果。

用法：
  python3 eval/eval_stroke.py [--engine-json path/to/metrics.json] [--json out.json]
退出码：
  0 全部门禁通过；1 量化或质量门禁未达标；2 词库/红线存在硬伤；3 产物缺失未跑完。
"""

from __future__ import annotations

import argparse
import gzip
import json
import math
import re
import statistics
import sys
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STROKE_TSV_GZ = ROOT / "engine" / "src" / "main" / "resources" / "stroke_dict.tsv.gz"
RIME_STROKE_DICT = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_stroke.dict.yaml"
RIME_STROKE_SCHEMA = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_stroke.schema.yaml"
RIME_PINYIN_26_DICT = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_pinyin_26.dict.yaml"
HANZI_FREQ = ROOT / "core" / "src" / "main" / "resources" / "hanzi_frequency.tsv.gz"

SHAPE_KEYBOARDS_KT = ROOT / "core" / "src" / "main" / "kotlin" / "dev" / "yunluo" / "zheguang" / "core" / "ShapeKeyboards.kt"
SHAPE_KEYBOARDS_TEST_KT = ROOT / "core" / "src" / "test" / "kotlin" / "dev" / "yunluo" / "zheguang" / "core" / "ShapeKeyboardsTest.kt"
KEYBOARD_LAYOUTS_KT = ROOT / "core" / "src" / "main" / "kotlin" / "dev" / "yunluo" / "zheguang" / "core" / "KeyboardLayouts.kt"
STROKE_RADICALS_KT = ROOT / "core" / "src" / "main" / "kotlin" / "dev" / "yunluo" / "zheguang" / "core" / "StrokeRadicals.kt"
STROKE_GLYPH_RENDERER_KT = ROOT / "ime-view" / "src" / "main" / "kotlin" / "dev" / "yunluo" / "zheguang" / "imeview" / "StrokeGlyphRenderer.kt"

CODE_RE = re.compile(r"^[hspnz]+$")
VALID_STROKE_CHARS = "hspnz"
FORBIDDEN_HZ_CHARS = ("\u2f04", "\U000200cb", "\u31d5")  # ⼄ (U+2F04), 𠃍 (U+200CB), ㇕ (U+31D5)
REQUIRED_Z_CHAR = "\u31dc"  # ㇜ (U+31DC, CJK STROKE PZ / 撇折)

# 阶段 1 现网 librime 基线锚点（见 #8 报告，用于 before vs after 量化对比）
BASELINE = {
    "top500_fw_t1": 5.85,
    "top500_fw_t5": 4.60,
    "top500_fw_t9": 4.28,
    "top500_avg_t5": 4.87,
    "top1500_fw_t5": 4.72,
    "top1500_fw_t9": 4.38,
    "top1500_le4_t5_pct": 34.8,
    "top1500_le4_t9_pct": 44.3,
    "top3500_fw_t5": 4.78,
    "top3500_avg_t5": 5.80,
    "inv_len1_pct": 60.0,
    "inv_len2_pct": 68.0,
    "inv_len3_pct": 74.8,
    "inv_len4_pct": 70.1,
    "inv_len5_pct": 52.9,
    "sample30_exta_count": 36,
    "variant20_top9_pct": 20.0,
}

SAMPLE_30_PREFIXES = (
    "h", "s", "p", "n", "z",
    "hh", "hs", "hp", "hn", "hz",
    "ps", "sp", "nz", "nn", "sz",
    "hhh", "hsp", "pzh", "nnz", "psz", "szh", "nhp", "phs",
    "hspn", "szhh", "pszh", "nnhp",
    "pszhh", "szhhh", "phshz",
)

HARD_21_TARGETS = tuple("的是我你他这国为说就会都没看想谢数藏赢餐警")
ULTRA_HIGH_2_STROKE_T5 = tuple("的是我这说就没他")
HIGH_3_STROKE_T5 = tuple("你会看想为")
MEDIUM_4_STROKE_T5 = tuple("都谢数赢餐")

# 繁转简串码回归黑名单：(简体字, 规范最大合理画数) —— 若 flags=0 出现超过该画数的码，判定为繁体脏码残留
T2S_MAX_CANONICAL_LEN = {
    "车": 5,   # 简体 4 画，繁体 車 7 画
    "干": 4,   # 简体 3 画，繁体 乾 11 画 / 幹 13 画
    "于": 4,   # 简体 3 画，繁体 於 8 画
    "伙": 7,   # 简体 6 画，繁体 夥 14 画
    "苏": 8,   # 简体 7 画，繁体 蘇 19 画
    "宁": 6,   # 简体 5 画，繁体 寧 14 画
    "升": 5,   # 简体 4 画，繁体 昇 8 画 / 陞 10 画
    "么": 4,   # 简体 3 画，繁体 麼 14 画
    "书": 5,   # 简体 4 画，繁体 書 10 画
    "东": 6,   # 简体 5 画，繁体 東 8 画
    "长": 5,   # 简体 4 画，繁体 長 8 画
    "马": 4,   # 简体 3 画，繁体 馬 10 画
    "门": 4,   # 简体 3 画，繁体 門 8 画
    "风": 5,   # 简体 4 画，繁体 風 9 画
    "飞": 4,   # 简体 3 画，繁体 飛 9 画
    "为": 5,   # 简体 4 画，繁体 為 9/12 画
}

REQUIRED_RECOVERED_CHARS = ("乾", "於", "徵", "夥", "吒")

# 全 BMP 零漏字与粤语/港台常用抽检（共 22 字）
REQUIRED_BMP_PROBES = tuple("嘅佢喺咗咁啲嘢哋嗰嚟諗啱噃喎囉妳臺灣麼為説國")
MIN_BMP_UNIQUE_CHARS = 20_992  # 上游 rime-stroke 全量 BMP 汉字

# 9 大高频规范全码 #1 锚点（修复变体/未写完长字反杀 #1）
CANONICAL_9_ANCHORS = (
    ("口", "szh"),
    ("木", "hspn"),
    ("月", "pzhh"),
    ("飞", "zpn"),
    ("几", "pz"),
    ("反", "hpzn"),
    ("五", "hszh"),
    ("队", "zspn"),
    ("公", "pnzn"),
)

# 12 组中间态防低频/变体短字截胡探针
MID_12_ANTIHIIJACK_PROBES = (
    ("他", "pszs"),
    ("去", "hshz"),
    ("起", "hshs"),
    ("成", "hpzz"),
    ("阿", "zshs"),
    ("哪", "szhzh"),
    ("经", "zzhz"),
    ("连", "hzhsn"),
    ("更", "hszhh"),
    ("两", "hszp"),
    ("们", "pssn"),
    ("以", "znp"),
)

# 拼音词库补录的 18 条粤语/日常高频单字（校验存在、低权且不扰动普通话前排）
PINYIN_CANTONESE_PATCH = (
    ("嘅", "ge", 30, 15),
    ("嘅", "kai", 1, 13),
    ("佢", "qu", 30, 15),
    ("喺", "xi", 30, 15),
    ("咗", "zuo", 10, 15),
    ("咁", "gan", 30, 15),
    ("啲", "di", 30, 15),
    ("嘢", "ye", 30, 15),
    ("哋", "di", 30, 15),
    ("哋", "die", 1, 15),
    ("嗰", "ge", 30, 15),
    ("嚟", "li", 30, 15),
    ("諗", "shen", 30, 15),
    ("啱", "yan", 30, 15),
    ("噃", "bo", 30, 15),
    ("喎", "wai", 30, 3),
    ("囉", "luo", 30, 15),
    ("妳", "ni", 80, 15),
)

# 20 例常见倒插笔容错探针（与阶段 1 基线口径完全一致）
VARIANT_20_PROBES = (
    ("万", "hpn"),
    ("方", "nhpz"),
    ("火", "npnn"),
    ("力", "pz"),
    ("义", "pnn"),
    ("为", "pznn"),
    ("必", "nnpzn"),
    ("长", "hpzn"),
    ("片", "pzhz"),
    ("出", "szssz"),
    ("车", "hzhz"),
    ("花", "shhpsz"),
    ("草", "shhszhhhs"),
    ("快", "nsnzhpn"),
    ("情", "nsnhhshszhh"),
    ("里", "szhhshh"),
    ("重", "phszhhshh"),
    ("区", "hzpn"),
    ("医", "hzpnhpnn"),
    ("母", "zzhhn"),
)

WILDCARD_PROBES = ("h*", "h*s", "p*z", "sz*h", "h**", "*szh")


def is_ext_a(ch: str) -> bool:
    cp = ord(ch)
    return 0x3400 <= cp <= 0x4DBF


def is_supp_cjk(ch: str) -> bool:
    return ord(ch) >= 0x20000


def strip_kotlin_comments(text: str) -> str:
    """移除 Kotlin // 行注释与 /* */ 块注释，避免误判说明性注释中的禁用字符示例。"""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    lines = []
    for line in text.splitlines():
        # 保留字符串内内容，简单剥离明显注释部分（不在引号内的 //）
        in_str = False
        esc = False
        cut = len(line)
        for i, c in enumerate(line):
            if esc:
                esc = False
                continue
            if c == "\\" and in_str:
                esc = True
                continue
            if c == '"':
                in_str = not in_str
            elif not in_str and c == "/" and i + 1 < len(line) and line[i + 1] == "/":
                cut = i
                break
        lines.append(line[:cut])
    return "\n".join(lines)


def strip_yaml_comments(text: str) -> str:
    return "\n".join(line.split("#", 1)[0] for line in text.splitlines())


def load_hanzi_freq() -> tuple[list[tuple[str, int]], dict[str, int], dict[str, int]]:
    hf: list[tuple[str, int]] = []
    with gzip.open(HANZI_FREQ, "rt", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) >= 2 and len(parts[0]) == 1:
                hf.append((parts[0], int(parts[1])))
    hf.sort(key=lambda x: (-x[1], x[0]))
    rank = {c: i + 1 for i, (c, _) in enumerate(hf)}
    weight = {c: w for c, w in hf}
    return hf, rank, weight


def audit_forbidden_symbols() -> tuple[list[str], list[str]]:
    """红线 1：检查源码、Schema 与测试中 5 号键统一为 `㇜`(U+31DC)，且零 `⼄`(U+2F04)/`𠃍`(U+200CB)/`㇕`(U+31D5) 残留。"""
    errors: list[str] = []
    notes: list[str] = []

    yaml_files = [RIME_STROKE_SCHEMA]
    kt_files = [
        SHAPE_KEYBOARDS_KT,
        KEYBOARD_LAYOUTS_KT,
        STROKE_RADICALS_KT,
        STROKE_GLYPH_RENDERER_KT,
    ]

    for path in yaml_files:
        if not path.is_file():
            errors.append(f"缺少文件：{path.relative_to(ROOT)}")
            continue
        raw = path.read_text(encoding="utf-8")
        cleaned = strip_yaml_comments(raw)
        for ch in FORBIDDEN_HZ_CHARS:
            if ch in cleaned:
                errors.append(f"{path.relative_to(ROOT)} 含禁用折画符号 {ch!r} (U+{ord(ch):04X})")
        if f"xlit/hspnz/一丨丿丶{REQUIRED_Z_CHAR}/" not in cleaned:
            errors.append(f"{path.relative_to(ROOT)} 未配置标准 `xlit/hspnz/一丨丿丶{REQUIRED_Z_CHAR}/` (U+31DC)")
        if re.search(r"^\s*enable_sentence\s*:\s*true\b", cleaned, flags=re.M):
            errors.append(f"{path.relative_to(ROOT)} 仍开启 enable_sentence: true")

    for path in kt_files:
        if not path.is_file():
            notes.append(f"可选/待建文件暂不存在：{path.relative_to(ROOT)}")
            continue
        cleaned = strip_kotlin_comments(path.read_text(encoding="utf-8"))
        for ch in FORBIDDEN_HZ_CHARS:
            if ch in cleaned:
                errors.append(f"{path.relative_to(ROOT)} 非注释代码含禁用符号 {ch!r} (U+{ord(ch):04X})")
            esc_lower = f"\\u{ord(ch):04x}"
            esc_upper = f"\\u{ord(ch):04X}"
            if ord(ch) <= 0xFFFF and (esc_lower in cleaned or esc_upper in cleaned):
                errors.append(f"{path.relative_to(ROOT)} 非注释代码含禁用转义 {esc_lower} (U+{ord(ch):04X})")

    if SHAPE_KEYBOARDS_KT.is_file():
        cleaned = strip_kotlin_comments(SHAPE_KEYBOARDS_KT.read_text(encoding="utf-8"))
        has_pz = (REQUIRED_Z_CHAR in cleaned) or ("\\u31dc" in cleaned.lower())
        if not has_pz:
            errors.append(f"{SHAPE_KEYBOARDS_KT.relative_to(ROOT)} 未配置 5 号键标准符号 `㇜` (U+31DC)")
    if STROKE_GLYPH_RENDERER_KT.is_file():
        cleaned = strip_kotlin_comments(STROKE_GLYPH_RENDERER_KT.read_text(encoding="utf-8"))
        has_pz = (
            (REQUIRED_Z_CHAR in cleaned)
            or ("\\u31dc" in cleaned.lower())
            or ("StrokeKeys.DEFAULT_HZ_CHAR" in cleaned)
        )
        if not has_pz:
            errors.append(f"{STROKE_GLYPH_RENDERER_KT.relative_to(ROOT)} 未绑定 5 号键标准符号 `㇜` (StrokeKeys.DEFAULT_HZ_CHAR)")

    # 单测里允许用 assertFalse/notContains 断言不含禁用符号，但禁止 assertEquals 断言 ⼄/㇕
    if SHAPE_KEYBOARDS_TEST_KT.is_file():
        cleaned = strip_kotlin_comments(SHAPE_KEYBOARDS_TEST_KT.read_text(encoding="utf-8"))
        for lineno, line in enumerate(cleaned.splitlines(), 1):
            if ("assertEquals" in line) and any(ch in line for ch in FORBIDDEN_HZ_CHARS):
                errors.append(
                    f"{SHAPE_KEYBOARDS_TEST_KT.relative_to(ROOT)}:{lineno} 仍用 assertEquals 断言禁用折画符号"
                )

    return errors, notes


def load_and_audit_stroke_tsv(
    hf: list[tuple[str, int]],
    freq_rank: dict[str, int],
) -> tuple[list[tuple[str, str, int, int, int]], list[str], list[str], dict]:
    """解析并校验 `engine/src/main/resources/stroke_dict.tsv.gz`。"""
    errors: list[str] = []
    warnings: list[str] = []
    rows: list[tuple[str, str, int, int, int]] = []
    meta: dict = {}

    if not STROKE_TSV_GZ.is_file():
        return rows, [f"MISSING:{STROKE_TSV_GZ.relative_to(ROOT)}"], warnings, meta

    size_bytes = STROKE_TSV_GZ.stat().st_size
    meta["size_bytes"] = size_bytes
    meta["size_kb"] = round(size_bytes / 1024.0, 1)
    if size_bytes >= 500 * 1024:
        errors.append(f"stroke_dict.tsv.gz 体积超 500KB 红线：{meta['size_kb']} KB")
    elif size_bytes > 300 * 1024:
        warnings.append(f"stroke_dict.tsv.gz 体积偏大：{meta['size_kb']} KB (>300KB)")

    seen_pairs: set[tuple[str, str]] = set()
    by_char: dict[str, list[tuple[str, int, int, int]]] = defaultdict(list)
    tier_counts = Counter()
    flag_counts = Counter()
    exta_in_t01 = 0
    supp_in_t01 = 0
    dup_count = 0

    with gzip.open(STROKE_TSV_GZ, "rt", encoding="utf-8") as f:
        for lineno, line in enumerate(f, 1):
            s = line.rstrip("\r\n")
            if not s or s.startswith("#"):
                continue
            parts = s.split("\t")
            if len(parts) != 5:
                errors.append(f"stroke_dict.tsv.gz:{lineno} 列数 {len(parts)} != 5")
                if len(errors) > 20:
                    break
                continue
            ch, code, freq_s, tier_s, flags_s = parts
            if len(ch) != 1:
                errors.append(f"stroke_dict.tsv.gz:{lineno} 非单字：{ch!r}")
                continue
            if not CODE_RE.match(code):
                errors.append(f"stroke_dict.tsv.gz:{lineno} 非法笔画码：{code!r}")
                continue
            try:
                freq = int(freq_s)
                tier = int(tier_s)
                flags = int(flags_s)
            except ValueError:
                errors.append(f"stroke_dict.tsv.gz:{lineno} 非整数列：{parts[2:]}")
                continue
            if freq <= 0 or tier not in (0, 1, 2) or flags not in (0, 1):
                errors.append(f"stroke_dict.tsv.gz:{lineno} 数值越界：freq={freq} tier={tier} flags={flags}")
                continue
            pair = (ch, code)
            if pair in seen_pairs:
                dup_count += 1
            else:
                seen_pairs.add(pair)
            if tier in (0, 1):
                if is_ext_a(ch):
                    exta_in_t01 += 1
                if is_supp_cjk(ch):
                    supp_in_t01 += 1
            rows.append((ch, code, freq, tier, flags))
            by_char[ch].append((code, freq, tier, flags))
            tier_counts[tier] += 1
            flag_counts[flags] += 1

    if dup_count > 0:
        errors.append(f"stroke_dict.tsv.gz 存在 {dup_count} 条重复 (char, code)")
    if exta_in_t01 > 0:
        errors.append(f"stroke_dict.tsv.gz 有 {exta_in_t01} 条 Ext-A 字泄漏到 Tier 0/1")
    if supp_in_t01 > 0:
        errors.append(f"stroke_dict.tsv.gz 有 {supp_in_t01} 条增补平面字泄漏到 Tier 0/1")

    # 覆盖率校验
    top3500 = [c for c, _ in hf[:3500]]
    covered_3500 = sum(1 for c in top3500 if c in by_char)
    cov_pct = 100.0 * covered_3500 / len(top3500)
    missing_3500 = [c for c in top3500 if c not in by_char]
    meta["rows"] = len(rows)
    meta["unique_chars"] = len(by_char)
    meta["tier_counts"] = dict(tier_counts)
    meta["flag_counts"] = dict(flag_counts)
    meta["top3500_covered"] = covered_3500
    meta["top3500_cov_pct"] = round(cov_pct, 2)
    meta["missing_top3500"] = missing_3500[:20]

    if cov_pct < 99.9:
        errors.append(f"Top-3500 覆盖率 {cov_pct:.2f}% ({covered_3500}/3500) < 99.9%，缺失：{missing_3500[:15]}")

    for ch in REQUIRED_RECOVERED_CHARS:
        if ch not in by_char:
            errors.append(f"必须补回字缺失：{ch}")

    # 全 BMP 零漏字硬门禁
    bmp_unique = sum(1 for ch in by_char if 0x4E00 <= ord(ch) <= 0x9FFF)
    meta["bmp_unique_chars"] = bmp_unique
    if bmp_unique < MIN_BMP_UNIQUE_CHARS:
        errors.append(f"stroke_dict.tsv.gz BMP 汉字仅 {bmp_unique} < {MIN_BMP_UNIQUE_CHARS}（漏删 BMP）")
    missing_bmp_probes = [ch for ch in REQUIRED_BMP_PROBES if ch not in by_char]
    if missing_bmp_probes:
        errors.append(f"stroke_dict.tsv.gz 缺失 BMP/粤语/繁体抽检字：{''.join(missing_bmp_probes)}")
    ge_codes = {cd: fl for cd, _, _, fl in by_char.get("嘅", [])}
    if ge_codes.get("szhzhhznhzpz") != 0:
        errors.append(f"「嘅」缺少 12 画规范码 szhzhhznhzpz (flags=0)，当前={ge_codes}")
    if "szhpszhhpzhzpz" not in ge_codes:
        errors.append(f"「嘅」缺少 14 画港台变体码 szhpszhhpzhzpz，当前={ge_codes}")

    # 〇 降权检查
    if "\u3007" in by_char:
        max_o = max(f for _, f, _, _ in by_char["\u3007"])
        if max_o > 500:
            errors.append(f"「〇」权重仍过高：{max_o} (>500)")

    # 繁转简串码回归检查（只查规范码 flags==0）
    t2s_violations = []
    for ch, max_len in T2S_MAX_CANONICAL_LEN.items():
        if ch not in by_char:
            t2s_violations.append(f"{ch}(缺失)")
            continue
        bad_codes = [cd for cd, _, _, fl in by_char[ch] if fl == 0 and len(cd) > max_len]
        if bad_codes:
            t2s_violations.append(f"{ch}:{bad_codes}")
    if t2s_violations:
        errors.append(f"繁转简规范码污染回归：{', '.join(t2s_violations)}")

    return rows, errors, warnings, meta


def audit_rime_dict(hf: list[tuple[str, int]]) -> tuple[list[str], dict]:
    """校验 Rime 兼容词库 `zheguang_stroke.dict.yaml`。"""
    errors: list[str] = []
    meta: dict = {}
    if not RIME_STROKE_DICT.is_file():
        return [f"缺少文件：{RIME_STROKE_DICT.relative_to(ROOT)}"], meta

    size_kb = round(RIME_STROKE_DICT.stat().st_size / 1024.0, 1)
    meta["size_kb"] = size_kb
    in_body = False
    by_char: dict[str, list[tuple[str, int]]] = defaultdict(list)
    exta_rows = 0
    total_rows = 0
    with RIME_STROKE_DICT.open(encoding="utf-8") as f:
        for line in f:
            s = line.strip()
            if not in_body:
                if s == "...":
                    in_body = True
                continue
            if not s or s.startswith("#"):
                continue
            parts = s.split("\t")
            if len(parts) < 2:
                continue
            ch, code = parts[0], parts[1]
            w = int(parts[2]) if len(parts) >= 3 else 0
            total_rows += 1
            if len(ch) == 1 and is_ext_a(ch):
                exta_rows += 1
            by_char[ch].append((code, w))

    meta["rows"] = total_rows
    meta["unique_chars"] = len(by_char)
    meta["exta_rows"] = exta_rows
    top3500 = [c for c, _ in hf[:3500]]
    cov = sum(1 for c in top3500 if c in by_char)
    meta["top3500_cov_pct"] = round(100.0 * cov / len(top3500), 2)

    if exta_rows > 0:
        errors.append(f"Rime zheguang_stroke.dict.yaml 仍含 {exta_rows} 条 Ext-A 字")
    if meta["top3500_cov_pct"] < 99.9:
        errors.append(f"Rime dict Top-3500 覆盖率 {meta['top3500_cov_pct']:.2f}% < 99.9%")
    if "\u3007" in by_char and max(w for _, w in by_char["\u3007"]) > 500:
        errors.append("Rime dict 中「〇」权重仍 > 500")
    t2s_bad = []
    for ch, max_len in T2S_MAX_CANONICAL_LEN.items():
        if ch in by_char:
            # Rime dict 可能含少量容错变体，但单字长度极度异常（如 干 11 画、伙 14 画）仍为繁体脏码
            bad = [cd for cd, _ in by_char[ch] if len(cd) > max_len + 2]
            if bad:
                t2s_bad.append(f"{ch}:{bad}")
    if t2s_bad:
        errors.append(f"Rime dict 疑含繁体多画脏码：{', '.join(t2s_bad)}")
    return errors, meta


def audit_pinyin_cantonese_patch() -> tuple[list[str], dict]:
    """校验 `zheguang_pinyin_26.dict.yaml` 中粤语高频补录字存在、低权且零扰动普通话前排。"""
    errors: list[str] = []
    meta: dict = {"checked": len(PINYIN_CANTONESE_PATCH), "present": 0, "ranks": {}}
    if not RIME_PINYIN_26_DICT.is_file():
        return [f"缺少文件：{RIME_PINYIN_26_DICT.relative_to(ROOT)}"], meta

    target_syls = {syl for _, syl, _, _ in PINYIN_CANTONESE_PATCH}
    buckets: dict[str, list[tuple[str, int]]] = defaultdict(list)
    seen_pairs: set[tuple[str, str]] = set()
    dup_pairs: list[str] = []
    in_body = False
    with RIME_PINYIN_26_DICT.open(encoding="utf-8") as f:
        for line in f:
            s = line.strip()
            if not in_body:
                if s == "...":
                    in_body = True
                continue
            if not s or s.startswith("#"):
                continue
            parts = s.split("\t")
            if len(parts) < 3:
                continue
            word, code = parts[0], parts[1]
            if code not in target_syls:
                continue
            w = int(parts[2])
            pair = (word, code)
            if pair in seen_pairs:
                dup_pairs.append(f"{word}/{code}")
            else:
                seen_pairs.add(pair)
            if len(word) == 1:
                buckets[code].append((word, w))

    if dup_pairs:
        errors.append(f"zheguang_pinyin_26.dict.yaml 目标音节存在重复词条：{dup_pairs[:10]}")

    for ch, syl, max_w, min_rank_after in PINYIN_CANTONESE_PATCH:
        entries = buckets.get(syl, [])
        # 按词典权重大到小（保持原顺序）求实际排名（1-based）
        sorted_entries = sorted(entries, key=lambda kv: -kv[1])
        pos = next((i + 1 for i, (w_ch, _) in enumerate(sorted_entries) if w_ch == ch), None)
        weight = next((wt for w_ch, wt in entries if w_ch == ch), None)
        if pos is None or weight is None:
            errors.append(f"zheguang_pinyin_26.dict.yaml 缺失补录单字：{ch} ({syl})")
            continue
        meta["present"] += 1
        meta["ranks"][f"{ch}/{syl}"] = {"rank": pos, "weight": weight, "bucket_size": len(sorted_entries)}
        if weight > max_w:
            errors.append(f"zheguang_pinyin_26.dict.yaml 补录字 {ch}({syl}) 权重 {weight} > {max_w}")
        if pos <= min_rank_after:
            errors.append(
                f"zheguang_pinyin_26.dict.yaml 补录字 {ch}({syl}) 排名 #{pos} 侵占普通话 Top-{min_rank_after}"
            )
    return errors, meta


class ReferenceStrokeRanker:
    """按 #10/#13 契约与 StrokeEngine.DEFAULT_CONFIG 对齐的离线参考排序模型。"""

    def __init__(self, rows: list[tuple[str, str, int, int, int]]):
        self.rows = rows
        self.by_char_canonical: dict[str, list[str]] = defaultdict(list)
        self.by_char_all: dict[str, list[str]] = defaultdict(list)

        for ch, code, freq, tier, flags in rows:
            self.by_char_all[ch].append(code)
            if flags == 0:
                self.by_char_canonical[ch].append(code)

        self._trie_children: list[dict[str, int]] = [{}]
        self._trie_entries: list[list[int]] = [[]]
        for idx, (ch, code, freq, tier, flags) in enumerate(rows):
            node = 0
            for c in code:
                nxt = self._trie_children[node].get(c)
                if nxt is None:
                    nxt = len(self._trie_children)
                    self._trie_children[node][c] = nxt
                    self._trie_children.append({})
                    self._trie_entries.append([])
                node = nxt
            self._trie_entries[node].append(idx)

        self._cache: dict[tuple[str, int], list[str]] = {}

    @staticmethod
    def _score_modern(freq: int, tier: int, flags: int, rem: int, query_len: int) -> float:
        is_exact = rem == 0
        is_variant = flags == 1
        log_freq = math.log(freq + 1.0)
        score = log_freq
        if tier == 0:
            score += 1.00
        if is_exact:
            if query_len <= 1:
                raw_exact = 2.50 if freq >= 500_000 else 0.35
            elif query_len == 2:
                raw_exact = 2.15 if tier == 0 else 0.90
            elif query_len == 3:
                if tier == 0:
                    lift = max(0.0, min(0.65, (log_freq - 9.5) * 0.35))
                    raw_exact = 2.65 + lift
                else:
                    raw_exact = 1.30
            elif query_len == 4:
                if tier == 0:
                    lift = max(0.0, (log_freq - 8.0) * 0.42)
                    raw_exact = min(4.10, 2.90 + lift)
                else:
                    raw_exact = 2.60
            elif query_len == 5:
                if tier == 0:
                    lift = max(0.0, (log_freq - 8.0) * 0.42)
                    raw_exact = min(4.40, 3.40 + lift)
                else:
                    raw_exact = 2.60
            else:
                if tier == 0:
                    lift = max(0.0, (log_freq - 7.5) * 0.35)
                    raw_exact = min(4.60, 4.10 + lift)
                else:
                    raw_exact = 2.60
            score += raw_exact * 0.68 if is_variant else raw_exact
        else:
            score -= 0.04 * min(rem, 14)
        if is_variant:
            score -= 1.45 if is_exact else 2.20
        return score

    def _collect_subtree(
        self,
        start_node: int,
        base_rem: int,
        query_len: int,
        modern_out: dict[str, tuple[float, int, bool, int, int]],
        rare_exact: dict[str, tuple[float, int]],
        rare_comp: dict[str, tuple[float, int]],
    ) -> None:
        stack = [(start_node, base_rem)]
        children = self._trie_children
        t_entries = self._trie_entries
        rows = self.rows
        score_fn = self._score_modern
        while stack:
            node, rem = stack.pop()
            for idx in t_entries[node]:
                ch, _code, freq, tier, flags = rows[idx]
                if tier < 2:
                    is_exact = rem == 0
                    sc = (score_fn(freq, tier, flags, rem, query_len), freq, is_exact, tier, flags)
                    prev = modern_out.get(ch)
                    if prev is None or (sc[0], sc[1]) > (prev[0], prev[1]):
                        modern_out[ch] = sc
                else:
                    is_exact = rem == 0
                    rsc = (
                        math.log(freq + 1.0)
                        + (5.0 if is_exact else -0.18 * min(rem, 16))
                        - (0.5 if flags == 1 else 0.0),
                        freq,
                    )
                    target = rare_exact if is_exact else rare_comp
                    prev = target.get(ch)
                    if prev is None or rsc > prev:
                        target[ch] = rsc
            for nxt in children[node].values():
                stack.append((nxt, rem + 1))

    def query(self, pattern: str, limit: int = 32) -> list[str]:
        key = (pattern, limit)
        cached = self._cache.get(key)
        if cached is not None:
            return cached

        matched_nodes: list[int] = [0]
        for c in pattern:
            nxt_nodes: list[int] = []
            if c == "*":
                for nd in matched_nodes:
                    nxt_nodes.extend(self._trie_children[nd].values())
            else:
                for nd in matched_nodes:
                    child = self._trie_children[nd].get(c)
                    if child is not None:
                        nxt_nodes.append(child)
            matched_nodes = nxt_nodes
            if not matched_nodes:
                self._cache[key] = []
                return []

        modern: dict[str, tuple[float, int, bool, int, int]] = {}
        rare_exact: dict[str, tuple[float, int]] = {}
        rare_comp: dict[str, tuple[float, int]] = {}
        qlen = len(pattern)
        for nd in matched_nodes:
            self._collect_subtree(nd, 0, qlen, modern, rare_exact, rare_comp)

        # 与 StrokeEngine.capVariantUnderCanonicalExact 保持一致
        if "*" not in pattern and modern:
            canon_t0_scores = [v[0] for v in modern.values() if v[2] and v[3] == 0 and v[4] == 0]
            if canon_t0_scores:
                max_canon = max(canon_t0_scores)
                cap_score = max_canon - 0.05
                for ch, v in list(modern.items()):
                    if v[2] and v[4] == 1 and v[0] >= max_canon:
                        modern[ch] = (cap_score, v[1], v[2], v[3], v[4])

        out = [ch for ch, _ in sorted(modern.items(), key=lambda kv: (-kv[1][0], -kv[1][1], kv[0]))[:limit]]
        # Tier-2 边界：现代层有命中时仅末尾补精确全码；现代层 0 命中时允许补全兜底
        if len(out) < limit and rare_exact:
            seen = set(out)
            for ch, _ in sorted(rare_exact.items(), key=lambda kv: (-kv[1][0], -kv[1][1], kv[0])):
                if ch not in seen:
                    seen.add(ch)
                    out.append(ch)
                    if len(out) >= limit:
                        break
        if not modern and len(out) < limit and rare_comp:
            seen = set(out)
            for ch, _ in sorted(rare_comp.items(), key=lambda kv: (-kv[1][0], -kv[1][1], kv[0])):
                if ch not in seen:
                    seen.add(ch)
                    out.append(ch)
                    if len(out) >= limit:
                        break
        self._cache[key] = out
        return out


def classify_char(ch: str, freq_rank: dict[str, int]) -> str:
    if is_ext_a(ch) or is_supp_cjk(ch):
        return "ext_a"
    r = freq_rank.get(ch)
    if r is not None and r <= 3500:
        return "top3500"
    if r is not None and r <= 6500:
        return "mid"
    return "rare"


def compute_metrics(
    ranker: ReferenceStrokeRanker,
    rows: list[tuple[str, str, int, int, int]],
    hf: list[tuple[str, int]],
    freq_rank: dict[str, int],
    freq_weight: dict[str, int],
) -> dict:
    # 1. 每个字的最短规范码（与阶段 1 口径一致）
    canonical_code: dict[str, str] = {}
    for ch, codes in ranker.by_char_canonical.items():
        canonical_code[ch] = min(codes, key=len)
    for ch, codes in ranker.by_char_all.items():
        if ch not in canonical_code:
            canonical_code[ch] = min(codes, key=len)

    def strokes_needed(ch: str, code: str, top_k: int) -> int | None:
        for L in range(1, len(code) + 1):
            if ch in ranker.query(code[:L], 32)[:top_k]:
                return L
        return None

    metrics: dict = {"tiers": {}, "prefixes": {}, "hard21": {}, "variants20": {}, "wildcards": {}}

    # 2. Top-500 / 1500 / 3500 效率
    for n in (500, 1500, 3500):
        chars = [c for c, _ in hf[:n] if c in canonical_code]
        w_sum = sum(freq_weight[c] for c in chars)
        tier_res: dict = {"n": len(chars)}
        for k in (1, 5, 9):
            needs = []
            miss = 0
            le4 = 0
            for c in chars:
                cd = canonical_code[c]
                nd = strokes_needed(c, cd, k)
                if nd is None:
                    miss += 1
                    nd = len(cd)
                needs.append(nd)
                if nd <= 4:
                    le4 += 1
            fw = sum(freq_weight[c] * nd for c, nd in zip(chars, needs)) / w_sum
            tier_res[f"t{k}_avg"] = round(statistics.mean(needs), 2)
            tier_res[f"t{k}_fw"] = round(fw, 2)
            tier_res[f"t{k}_le4_pct"] = round(100.0 * le4 / len(chars), 1)
            tier_res[f"t{k}_miss_pct"] = round(100.0 * miss / len(chars), 2)
        metrics["tiers"][f"top{n}"] = tier_res

    # 3. 1~5 画全前缀倒挂率（只要该前缀下仍有未展示的 Top-3500 字，生僻/Ext-A 不得排在 Top-10）
    prefix_common = defaultdict(set)
    for ch, code, _freq, _tier, flags in rows:
        if flags != 0:
            continue
        if classify_char(ch, freq_rank) == "top3500":
            for L in range(1, min(len(code), 5) + 1):
                prefix_common[code[:L]].add(ch)

    for plen in (1, 2, 3, 4, 5):
        all_p = sorted(p for p, s in prefix_common.items() if len(p) == plen and len(s) > 0)
        inv = 0
        for p in all_p:
            avail = len(prefix_common[p])
            top10 = ranker.query(p, 10)[:10]
            seen_common = sum(1 for c in top10 if classify_char(c, freq_rank) == "top3500")
            unshown = max(0, avail - seen_common)
            for i, c in enumerate(top10):
                if classify_char(c, freq_rank) in ("rare", "ext_a"):
                    later_common = any(classify_char(x, freq_rank) == "top3500" for x in top10[i + 1 :])
                    if later_common or unshown > 0:
                        inv += 1
                        break
        metrics["prefixes"][f"len{plen}_eligible"] = len(all_p)
        metrics["prefixes"][f"len{plen}_inv_pct"] = round(100.0 * inv / max(1, len(all_p)), 2)

    # 30 个典型前缀 Top-10 扩展 A 计数 + 单键 z 首位核查
    sample30_exta = 0
    sample30_detail = {}
    for p in SAMPLE_30_PREFIXES:
        top10 = ranker.query(p, 10)[:10]
        exta = sum(1 for c in top10 if is_ext_a(c) or is_supp_cjk(c))
        sample30_exta += exta
        sample30_detail[p] = "".join(top10)
    metrics["prefixes"]["sample30_exta_count"] = sample30_exta
    metrics["prefixes"]["z_top10"] = sample30_detail["z"]
    metrics["prefixes"]["nn_top10"] = sample30_detail["nn"]
    metrics["prefixes"]["nnz_top10"] = sample30_detail["nnz"]
    metrics["prefixes"]["ps_top10"] = sample30_detail["ps"]
    metrics["prefixes"]["sz_top10"] = sample30_detail["sz"]

    # 4. 21 难字
    for ch in HARD_21_TARGETS:
        cd = canonical_code.get(ch)
        if not cd:
            metrics["hard21"][ch] = {"code": None, "t1": None, "t5": None, "t9": None}
        else:
            metrics["hard21"][ch] = {
                "code": cd,
                "len": len(cd),
                "t1": strokes_needed(ch, cd, 1),
                "t5": strokes_needed(ch, cd, 5),
                "t9": strokes_needed(ch, cd, 9),
            }

    # 5. 20 例常见倒插笔容错
    v_hit9 = 0
    v_misses = []
    for ch, wrong_code in VARIANT_20_PROBES:
        top9 = ranker.query(wrong_code, 9)[:9]
        if ch in top9:
            v_hit9 += 1
        else:
            v_misses.append(f"{ch}({wrong_code}->{''.join(top9[:5])})")
    metrics["variants20"] = {
        "hit9": v_hit9,
        "total": len(VARIANT_20_PROBES),
        "pct": round(100.0 * v_hit9 / len(VARIANT_20_PROBES), 1),
        "misses": v_misses,
    }

    # 6. 通配符 `*`
    wc_exta = 0
    wc_common = 0
    wc_slots = 0
    wc_samples = {}
    for pat in WILDCARD_PROBES:
        top10 = ranker.query(pat, 10)[:10]
        wc_samples[pat] = "".join(top10)
        wc_slots += len(top10)
        wc_exta += sum(1 for c in top10 if is_ext_a(c) or is_supp_cjk(c))
        wc_common += sum(1 for c in top10 if classify_char(c, freq_rank) == "top3500")
    metrics["wildcards"] = {
        "exta_count": wc_exta,
        "common_pct": round(100.0 * wc_common / max(1, wc_slots), 1),
        "samples": wc_samples,
    }

    # 7. #1 归位与防截胡指标 + 「嘅」双笔顺/零污染实况
    exact_flag_lookup: dict[tuple[str, str], int] = {}
    for ch, cd, _fr, _tr, fl in rows:
        prev_fl = exact_flag_lookup.get((ch, cd))
        if prev_fl is None or fl < prev_fl:
            exact_flag_lookup[(ch, cd)] = fl

    anchors_miss = []
    for ch, cd in CANONICAL_9_ANCHORS:
        top5 = ranker.query(cd, 5)
        if not top5 or top5[0] != ch:
            anchors_miss.append(f"{ch}({cd}->{''.join(top5[:3])})")

    mid_miss = []
    for ch, pfx in MID_12_ANTIHIIJACK_PROBES:
        top5 = ranker.query(pfx, 5)
        if not top5 or top5[0] != ch:
            mid_miss.append(f"{ch}({pfx}->{''.join(top5[:3])})")

    t3500_exact_t1 = 0
    t3500_exact_t2 = 0
    t3500_var_beats = 0
    t3500_unfin_beats = 0
    for ch, _ in hf[:3500]:
        cd = canonical_code.get(ch)
        if not cd:
            continue
        top5 = ranker.query(cd, 5)
        if not top5:
            continue
        if top5[0] == ch:
            t3500_exact_t1 += 1
        else:
            if len(top5) >= 2 and top5[1] == ch:
                t3500_exact_t2 += 1
            winner = top5[0]
            wfl = exact_flag_lookup.get((winner, cd))
            if wfl == 1:
                t3500_var_beats += 1
            elif wfl is None:
                t3500_unfin_beats += 1

    ge_12_top5 = ranker.query("szhzhhznhzpz", 5)
    ge_14_top5 = ranker.query("szhpszhhpzhzpz", 5)
    ge_8_top9 = ranker.query("szhzhhzn", 9)
    ge_short_polluted = any("嘅" in ranker.query(p, 10) for p in ("s", "sz", "szh", "szhz")) or (
        "嘅" in ranker.query("szhzh", 5)
    )

    metrics["placement"] = {
        "anchors9_hit": len(CANONICAL_9_ANCHORS) - len(anchors_miss),
        "anchors9_total": len(CANONICAL_9_ANCHORS),
        "anchors9_misses": anchors_miss,
        "mid12_hit": len(MID_12_ANTIHIIJACK_PROBES) - len(mid_miss),
        "mid12_total": len(MID_12_ANTIHIIJACK_PROBES),
        "mid12_misses": mid_miss,
        "top3500_exact_t1": t3500_exact_t1,
        "top3500_exact_t2": t3500_exact_t2,
        "top3500_variant_beats_canon": t3500_var_beats,
        "top3500_unfinished_beats_canon": t3500_unfin_beats,
        "ge_12_is_top1": bool(ge_12_top5 and ge_12_top5[0] == "嘅"),
        "ge_14_in_top5": "嘅" in ge_14_top5,
        "ge_8_in_top9": "嘅" in ge_8_top9,
        "ge_short_polluted": ge_short_polluted,
    }

    return metrics


def check_gates(metrics: dict) -> list[str]:
    """按 #8 第三节与 #10 契约校验全部量化硬门禁，返回未达标清单。"""
    failures: list[str] = []

    z_top10 = metrics["prefixes"].get("z_top10", "")
    if z_top10.startswith("乙") or z_top10.startswith("〇"):
        failures.append(f"单按 z 首选仍被「{z_top10[:1]}」抢占：{z_top10}")

    if metrics["prefixes"]["sample30_exta_count"] != 0:
        failures.append(f"30 个典型前缀 Top-10 仍含 Ext-A：{metrics['prefixes']['sample30_exta_count']} 个（要求 0）")

    for plen in (1, 2, 3, 4, 5):
        inv = metrics["prefixes"][f"len{plen}_inv_pct"]
        if inv > 0.5:
            failures.append(f"{plen} 画前缀生僻/Ext-A 倒挂率 {inv:.2f}% > 0.5%")

    t500 = metrics["tiers"]["top500"]
    t1500 = metrics["tiers"]["top1500"]
    t3500 = metrics["tiers"]["top3500"]
    checks = [
        ("Top-500 频次加权 Top-1", t500["t1_fw"], "<=", 3.9),
        ("Top-500 频次加权 Top-5", t500["t5_fw"], "<=", 2.5),
        ("Top-500 频次加权 Top-9", t500["t9_fw"], "<=", 2.1),
        ("Top-500 无权均画 Top-5", t500["t5_avg"], "<=", 3.6),
        ("Top-1500 频次加权 Top-5", t1500["t5_fw"], "<=", 2.8),
        ("Top-1500 频次加权 Top-9", t1500["t9_fw"], "<=", 2.4),
        ("Top-1500 Top-5 ≤4画占比%", t1500["t5_le4_pct"], ">=", 52.0),
        ("Top-1500 Top-9 ≤4画占比%", t1500["t9_le4_pct"], ">=", 68.0),
        ("Top-3500 频次加权 Top-5", t3500["t5_fw"], "<=", 3.0),
        ("Top-3500 无权均画 Top-5", t3500["t5_avg"], "<=", 5.2),
        ("Top-3500 全码未进 Top-9%", t3500["t9_miss_pct"], "<=", 0.5),
    ]
    for name, val, op, thr in checks:
        ok = (val <= thr) if op == "<=" else (val >= thr)
        if not ok:
            failures.append(f"{name} = {val}，未达门禁 {op} {thr}")

    hard21 = metrics["hard21"]
    for ch in ULTRA_HIGH_2_STROKE_T5:
        v = hard21.get(ch, {}).get("t5")
        if v is None or v > 2:
            failures.append(f"超高频字「{ch}」进 Top-5 需 {v} 画（要求 ≤ 2 画）")
    for ch in HIGH_3_STROKE_T5:
        v = hard21.get(ch, {}).get("t5")
        if v is None or v > 3:
            failures.append(f"高频字「{ch}」进 Top-5 需 {v} 画（要求 ≤ 3 画）")
    for ch in MEDIUM_4_STROKE_T5:
        v = hard21.get(ch, {}).get("t5")
        if v is None or v > 4:
            failures.append(f"高频难字「{ch}」进 Top-5 需 {v} 画（要求 ≤ 4 画）")

    if metrics["variants20"]["pct"] < 85.0:
        failures.append(
            f"倒插笔容错 Top-9 命中率 {metrics['variants20']['pct']}% ({metrics['variants20']['hit9']}/20) < 85%，未命中：{metrics['variants20']['misses'][:8]}"
        )
    if metrics["wildcards"]["exta_count"] != 0:
        failures.append(f"通配符 Top-10 含 Ext-A：{metrics['wildcards']['exta_count']}（要求 0）")
    if metrics["wildcards"]["common_pct"] < 90.0:
        failures.append(f"通配符 Top-10 一级常用字占比 {metrics['wildcards']['common_pct']}% < 90%")

    pl = metrics.get("placement")
    if not pl:
        failures.append("缺少 #1 归位与全 BMP 「嘅」门禁数据 (placement)")
    else:
        if pl.get("anchors9_hit", 0) < pl.get("anchors9_total", 9):
            failures.append(
                f"9 大高频规范全码锚点未全居 #1：{pl.get('anchors9_hit')}/{pl.get('anchors9_total')}，未命中={pl.get('anchors9_misses')}"
            )
        if pl.get("top3500_variant_beats_canon", 999) > 2:
            failures.append(
                f"Top-3500 规范全码被变体反杀数 {pl.get('top3500_variant_beats_canon')} > 2"
            )
        if pl.get("mid12_hit", 0) < pl.get("mid12_total", 12):
            failures.append(
                f"12 组中间态防截胡未全部翻正 #1：{pl.get('mid12_hit')}/{pl.get('mid12_total')}，未命中={pl.get('mid12_misses')}"
            )
        if not pl.get("ge_12_is_top1"):
            failures.append("「嘅」12 画规范全码未排 #1")
        if not pl.get("ge_14_in_top5"):
            failures.append("「嘅」14 画港台变体码未进 Top-5")
        if not pl.get("ge_8_in_top9"):
            failures.append("「嘅」第 8 画前缀未进 Top-9")
        if pl.get("ge_short_polluted"):
            failures.append("「嘅」污染了 1~4 画 Top-10 或 5 画 Top-5")

    return failures


def print_comparison(metrics: dict, source_label: str) -> None:
    print(f"\n=== 量化对比表（来源：{source_label} vs 阶段 1 现网 librime 基线）===")
    t500 = metrics["tiers"]["top500"]
    t1500 = metrics["tiers"]["top1500"]
    t3500 = metrics["tiers"]["top3500"]
    rows = [
        ("Top-500 频次加权 Top-1 (画)", BASELINE["top500_fw_t1"], t500["t1_fw"], "≤ 3.9"),
        ("Top-500 频次加权 Top-5 (画)", BASELINE["top500_fw_t5"], t500["t5_fw"], "≤ 2.5"),
        ("Top-500 频次加权 Top-9 (画)", BASELINE["top500_fw_t9"], t500["t9_fw"], "≤ 2.1"),
        ("Top-500 无权均画 Top-5 (画)", BASELINE["top500_avg_t5"], t500["t5_avg"], "≤ 3.6"),
        ("Top-1500 频次加权 Top-5 (画)", BASELINE["top1500_fw_t5"], t1500["t5_fw"], "≤ 2.8"),
        ("Top-1500 频次加权 Top-9 (画)", BASELINE["top1500_fw_t9"], t1500["t9_fw"], "≤ 2.4"),
        ("Top-1500 Top-5 ≤4画占比 (%)", BASELINE["top1500_le4_t5_pct"], t1500["t5_le4_pct"], "≥ 52.0"),
        ("Top-1500 Top-9 ≤4画占比 (%)", BASELINE["top1500_le4_t9_pct"], t1500["t9_le4_pct"], "≥ 68.0"),
        ("Top-3500 频次加权 Top-5 (画)", BASELINE["top3500_fw_t5"], t3500["t5_fw"], "≤ 3.0"),
        ("Top-3500 无权均画 Top-5 (画)", BASELINE["top3500_avg_t5"], t3500["t5_avg"], "≤ 5.2"),
        ("3画前缀生僻/ExtA倒挂率 (%)", BASELINE["inv_len3_pct"], metrics["prefixes"]["len3_inv_pct"], "≤ 0.5"),
        ("4画前缀生僻/ExtA倒挂率 (%)", BASELINE["inv_len4_pct"], metrics["prefixes"]["len4_inv_pct"], "≤ 0.5"),
        ("30典型前缀 Top-10 ExtA 数", BASELINE["sample30_exta_count"], metrics["prefixes"]["sample30_exta_count"], "= 0"),
        ("20例倒插笔容错 Top-9 (%)", BASELINE["variant20_top9_pct"], metrics["variants20"]["pct"], "≥ 85.0"),
    ]
    print(f"  {'指标':<28s} | {'优化前':>7s} | {'优化后':>7s} | {'变化':>8s} | {'门禁':>7s}")
    print("  " + "-" * 68)
    for name, before, after, gate in rows:
        delta = after - before
        sign = "+" if delta > 0 else ""
        print(f"  {name:<28s} | {before:7.2f} | {after:7.2f} | {sign}{delta:7.2f} | {gate:>7s}")

    print("\n  典型前缀 Top-10 实况：")
    for k in ("z_top10", "ps_top10", "sz_top10", "nn_top10", "nnz_top10"):
        print(f"    {k:<10s}: {metrics['prefixes'].get(k, '')}")
    print("  通配符 Top-10 实况：")
    for pat, s in metrics["wildcards"]["samples"].items():
        print(f"    {pat:<8s}: {s}")
    print("  21 难字 Top-1 / Top-5 / Top-9 画数：")
    line_items = []
    for ch in HARD_21_TARGETS:
        d = metrics["hard21"].get(ch, {})
        line_items.append(f"{ch}:{d.get('t1')}/{d.get('t5')}/{d.get('t9')}")
    for i in range(0, len(line_items), 7):
        print("    " + "  ".join(line_items[i : i + 7]))
    pl = metrics.get("placement")
    if pl:
        print(
            f"  #1 归位与防截胡：9锚点={pl.get('anchors9_hit')}/{pl.get('anchors9_total')} | "
            f"12中间态={pl.get('mid12_hit')}/{pl.get('mid12_total')} | "
            f"Top3500全码#1={pl.get('top3500_exact_t1')} #2={pl.get('top3500_exact_t2')} "
            f"变体反杀={pl.get('top3500_variant_beats_canon')} 未写完压精确={pl.get('top3500_unfinished_beats_canon')} | "
            f"嘅(12#1={pl.get('ge_12_is_top1')},14T5={pl.get('ge_14_in_top5')},8T9={pl.get('ge_8_in_top9')},零污染={not pl.get('ge_short_polluted')})"
        )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--engine-json",
        type=Path,
        default=None,
        help="由 Kotlin StrokeBenchmarkTest 导出的真实引擎评测 JSON；提供时以真实引擎数据做门禁校验",
    )
    parser.add_argument("--json", type=Path, default=None, help="把完整评测结果写入 JSON 文件")
    args = parser.parse_args()

    hf, freq_rank, freq_weight = load_hanzi_freq()
    redline_errors, notes = audit_forbidden_symbols()
    rows, tsv_errors, tsv_warnings, tsv_meta = load_and_audit_stroke_tsv(hf, freq_rank)
    rime_errors, rime_meta = audit_rime_dict(hf)
    pinyin_errors, pinyin_meta = audit_pinyin_cantonese_patch()

    print("=== 1. 红线与资产结构审计 ===")
    print(f"  stroke_dict.tsv.gz : {tsv_meta if tsv_meta else 'MISSING'}")
    print(f"  zheguang_stroke.dict.yaml : {rime_meta}")
    print(f"  zheguang_pinyin_26粤语补录 : {pinyin_meta['present']}/{pinyin_meta['checked']} 命中")
    for note in notes:
        print(f"  [NOTE] {note}")
    for w in tsv_warnings:
        print(f"  [WARN] {w}")

    missing_tsv = any(e.startswith("MISSING:") for e in tsv_errors)
    all_struct_errors = (
        redline_errors
        + [e for e in tsv_errors if not e.startswith("MISSING:")]
        + rime_errors
        + pinyin_errors
    )

    if missing_tsv and args.engine_json is None:
        for e in all_struct_errors:
            print(f"  [REDLINE] {e}")
        print(f"\nINCOMPLETE: {STROKE_TSV_GZ.relative_to(ROOT)} 尚未生成（退出码 3）")
        return 3

    if args.engine_json is not None:
        metrics = json.loads(args.engine_json.read_text(encoding="utf-8"))
        source_label = f"真实 Kotlin StrokeEngine ({args.engine_json.name})"
    else:
        ranker = ReferenceStrokeRanker(rows)
        metrics = compute_metrics(ranker, rows, hf, freq_rank, freq_weight)
        source_label = "离线参考排序模型 (stroke_dict.tsv.gz)"

    print_comparison(metrics, source_label)
    gate_failures = check_gates(metrics)

    report = {
        "source": source_label,
        "tsv_meta": tsv_meta,
        "rime_meta": rime_meta,
        "struct_errors": all_struct_errors,
        "gate_failures": gate_failures,
        "metrics": metrics,
    }
    if args.json is not None:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    print("\n=== 2. 门禁裁决 ===")
    if all_struct_errors:
        for e in all_struct_errors:
            print(f"  [FAIL-REDLINE] {e}")
    if gate_failures:
        for f in gate_failures:
            print(f"  [FAIL-METRIC]  {f}")

    if all_struct_errors:
        print(f"\nRESULT: FAIL (存在 {len(all_struct_errors)} 项结构/红线硬伤，退出码 2)")
        return 2
    if gate_failures:
        print(f"\nRESULT: FAIL (存在 {len(gate_failures)} 项量化指标未达标，退出码 1)")
        return 1

    print("\nRESULT: PASS (全部红线与量化门禁 100% 达标！退出码 0)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
