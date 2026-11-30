#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 JMdict 生成动词活用形，补进 jaroomaji 的日语词库。

JMdict 只收辞书形（食べる），rime 的 script_translator 又没有活用合成，
所以「たべました」会被切成「たべ真下」。这个脚本按 JMdict 的品词标记
（v1 / v5k / vs / vk …）把常用动词的活用形直接写进词库。

用法：
    python3 dict/build_ja_inflection.py --jmdict /path/to/JMdict_e \
        --out engine-rime/src/main/assets/rime-ja/jaroomaji.inflection.dict.yaml
"""

from __future__ import annotations

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KANA_DICT = ROOT / "engine-rime/src/main/assets/rime-ja/jaroomaji.kana_kigou.dict.yaml"
JMDICT_DICT = ROOT / "engine-rime/src/main/assets/rime-ja/jaroomaji.jmdict.dict.yaml"

# 活用形的字面权重：比词库里同码的错误切分高一档，又不至于盖过辞书形
FORM_WEIGHT = 40002
# 没有常用标记的写法排在这些后面
FALLBACK_WEIGHT = 39980

# JMdict 的常用度标记换算成名次加分：越常见的写法分数越高
PRIOR_BONUS = {"ichi1": 30, "ichi2": 22, "news1": 28, "news2": 20, "spec1": 18, "spec2": 14}

# 五段动词的段变换：把词尾换到 a / i / e / o 段
GODAN_ROWS = {
    "う": ("わ", "い", "え", "お"),
    "く": ("か", "き", "け", "こ"),
    "ぐ": ("が", "ぎ", "げ", "ご"),
    "す": ("さ", "し", "せ", "そ"),
    "つ": ("た", "ち", "て", "と"),
    "ぬ": ("な", "に", "ね", "の"),
    "ぶ": ("ば", "び", "べ", "ぼ"),
    "む": ("ま", "み", "め", "も"),
    "る": ("ら", "り", "れ", "ろ"),
}

# 五段动词的て / た形（音便）
GODAN_TE = {
    "う": "って", "つ": "って", "る": "って",
    "む": "んで", "ぶ": "んで", "ぬ": "んで",
    "く": "いて", "ぐ": "いで", "す": "して",
}
SPECIAL_TE = {"行く": "行って", "逝く": "逝って"}

# 一段动词的形：去掉词尾 る 之后接这些
ICHIDAN_FORMS = [
    "ます", "ました", "ません", "ませんでした",
    "て", "た", "ない", "なかった",
    "たい", "たかった", "ている", "ています", "ていた",
    "れば", "よう", "られる", "られます", "られない",
    "させる", "させます", "させない",
]

# 五段动词：由段变换得到的语尾（(段, 语尾)）
GODAN_FORMS = [
    (1, "ます"), (1, "ました"), (1, "ません"), (1, "ませんでした"),
    (0, "ない"), (0, "なかった"),
    (1, "たい"), (1, "たかった"),
    (2, "れば"), (3, "う"),
    # 可能形（書ける）、受身（書かれる）、使役（書かせる）
    (2, "る"), (2, "ます"), (2, "ません"), (2, "ない"), (2, "なかった"),
    (0, "れる"), (0, "れます"), (0, "れない"),
    (0, "せる"), (0, "せます"), (0, "せない"),
]

# 五段动词的て形后面接这些（て形 + いる 才是 飲んでいる）
GODAN_TE_FORMS = ["いる", "います", "いた", "いません"]

# サ変（〜する）
SURU_FORMS = [
    "します", "しました", "しません", "しませんでした",
    "して", "した", "しない", "しなかった",
    "したい", "している", "しています", "すれば", "しよう",
    "される", "させる",
]

# イ形容词（高い）：去掉词尾 い 之后接这些
IADJ_FORMS = [
    "く", "かった", "くない", "くなかった", "ければ", "くて",
    "かったら", "くても", "くなる", "くなった", "すぎる", "そう",
]

# ナ形容词（静か）：词干本身后面接这些
NAADJ_FORMS = [
    "だ", "です", "だった", "でした", "ではない", "じゃない", "ではありません",
    "なら", "だろう", "で", "に", "な",
]

# て形后面接的补助动词 / 句型（汉字写法, 假名读音）
TE_PHRASES = [
    ("ください", "ください"),
    ("しまう", "しまう"), ("しまった", "しまった"), ("しまいました", "しまいました"),
    ("おく", "おく"), ("おいた", "おいた"),
    ("みる", "みる"), ("みた", "みた"), ("みます", "みます"),
    ("から", "から"), ("もいい", "もいい"), ("はいけない", "はいけない"),
]

# イ形容词的叮咛形
IADJ_POLITE = ["です", "かったです", "くないです"]

# カ変（来る）：(字面语尾, 读音语尾)
KURU_FORMS = [
    ("来ます", "きます"), ("来ました", "きました"), ("来ません", "きません"),
    ("来て", "きて"), ("来た", "きた"), ("来ない", "こない"),
    ("来なかった", "こなかった"), ("来たい", "きたい"), ("来ている", "きている"),
    ("来れば", "くれば"), ("来よう", "こよう"), ("来られる", "こられる"),
    ("来させる", "こさせる"),
]


def load_kana_codes(path: Path) -> dict[str, str]:
    """读平假名 / 片假名条目，得到「假名 -> 罗马音码」。"""
    codes: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) < 2:
            continue
        kana, code = parts[0], parts[1]
        if not kana or code.lower() != code:
            continue
        codes.setdefault(kana, code)
    return codes


def kana_to_code(kana: str, codes: dict[str, str]) -> str | None:
    """把假名串转成词库里的罗马音码（空格分音节），转不动时返回 None。"""
    out: list[str] = []
    index = 0
    while index < len(kana):
        for length in (2, 1):
            piece = kana[index:index + length]
            code = codes.get(piece)
            if code is not None:
                out.append(code)
                index += length
                break
        else:
            return None
    return " ".join(out)


def pos_class(tags: set[str]) -> str | None:
    """把 JMdict 的品词标记翻成活用类型。

    JMdict 的 &v1; 这类实体展开后是英文描述，所以按前缀文字认。
    """
    for tag in tags:
        if tag.startswith("Ichidan verb"):
            return "ichidan"
        if tag.startswith("Kuru verb"):
            return "kuru"
        if tag.startswith("noun or participle which takes"):
            return "suru-noun"
        if tag.startswith("suru verb"):
            return "suru"
    if any(tag.startswith("yoi/ii class") for tag in tags):
        return "iadj-ii"
    if any(tag.startswith("adjective (keiyoushi)") for tag in tags):
        return "iadj"
    if any(tag.startswith("adjectival nouns") for tag in tags):
        return "naadj"
    for tag in tags:
        if tag.startswith("Godan verb"):
            return "godan"
    return None


def load_surface_order(path: Path) -> dict[str, int]:
    """辞书形在词库里的行号：权重相同的活用形按它排，跟辞书形保持一致。"""
    order: dict[str, int] = {}
    with path.open(encoding="utf-8") as handle:
        for index, line in enumerate(handle):
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            order.setdefault(parts[0], index)
    return order


def best_bonus(priors: set[str]) -> int:
    """常用度标记里最高的那档加分。"""
    best = 0
    for prior in priors:
        if prior in PRIOR_BONUS:
            best = max(best, PRIOR_BONUS[prior])
        elif prior.startswith("nf"):
            rank = int(prior[2:] or "48")
            best = max(best, max(0, 26 - rank // 2))
    return best


def te_form(surface: str, reading: str, cls: str) -> tuple[str, str] | None:
    """て形（字面, 读音）：短语展开与活用形共用一份音便规则。"""
    if cls == "ichidan":
        if not surface.endswith("る") or not reading.endswith("る"):
            return None
        return surface[:-1] + "て", reading[:-1] + "て"
    if cls in ("suru", "suru-noun"):
        if cls == "suru":
            if not surface.endswith("する") or not reading.endswith("する"):
                return None
            return surface[:-2] + "して", reading[:-2] + "して"
        return surface + "して", reading + "して"
    if cls == "kuru":
        return ("来て", "きて") if (surface, reading) == ("来る", "くる") else None
    if cls == "godan":
        if not surface or not reading:
            return None
        if surface in SPECIAL_TE:
            last = reading[-1]
            return SPECIAL_TE[surface], reading[:-1] + GODAN_TE.get(last, "って")[1:]
        last, read_last = surface[-1], reading[-1]
        if last not in GODAN_TE or read_last not in GODAN_TE:
            return None
        return surface[:-1] + GODAN_TE[last], reading[:-1] + GODAN_TE[read_last]
    return None


def phrases(surface: str, reading: str, cls: str) -> list[tuple[str, str]]:
    """て形 + 补助动词的整条短语（食べてください），rime 没法把两条候选拼起来。"""
    te = te_form(surface, reading, cls)
    if te is None:
        return []
    surface_te, read_te = te
    return [(surface_te + aux, read_te + aux) for aux, _ in TE_PHRASES]


def polite(surface: str, reading: str, cls: str) -> list[tuple[str, str]]:
    """イ形容词的叮咛形（高かったです）。"""
    if cls not in ("iadj", "iadj-ii"):
        return []
    if not surface.endswith("い") or not reading.endswith("い"):
        return []
    stem, read_stem = surface[:-1], reading[:-1]
    if read_stem.endswith("い") and cls == "iadj-ii":
        read_stem = read_stem[:-1] + "よ"
    out = []
    for tail in IADJ_POLITE:
        out.append((stem + tail, read_stem + tail))
    return out


def inflect(surface: str, reading: str, cls: str) -> list[tuple[str, str]]:
    """按活用类型生成 (字面, 读音) 列表。"""
    forms: list[tuple[str, str]] = []
    if cls == "ichidan":
        if not surface.endswith("る") or not reading.endswith("る"):
            return forms
        stem = surface[:-1]
        read_stem = reading[:-1]
        for tail in ICHIDAN_FORMS:
            forms.append((stem + tail, read_stem + tail))
    elif cls == "godan":
        if not surface or not reading:
            return forms
        last, read_last = surface[-1], reading[-1]
        row = GODAN_ROWS.get(last)
        if row is None or read_last != last:
            return forms
        stem, read_stem = surface[:-1], reading[:-1]
        read_row = GODAN_ROWS.get(read_last)
        if read_row is None:
            return forms
        for index, tail in GODAN_FORMS:
            forms.append((stem + row[index] + tail, read_stem + read_row[index] + tail))
        surface_te, read_te = SPECIAL_TE.get(surface), None
        if surface_te is not None:
            read_te = read_stem + GODAN_TE.get(read_last, "")[1:]
        else:
            surface_te = stem + GODAN_TE[last]
            read_te = read_stem + GODAN_TE[read_last]
        forms.append((surface_te, read_te))
        forms.append((surface_te[:-1] + "た", read_te[:-1] + "た"))
        for tail in GODAN_TE_FORMS:
            forms.append((surface_te + tail, read_te + tail))
    elif cls in ("iadj", "iadj-ii"):
        if not surface.endswith("い") or not reading.endswith("い"):
            return forms
        stem, read_stem = surface[:-1], reading[:-1]
        # いい / かっこいい 这类口语形按 よい 活用（よかった・よくない）
        if read_stem.endswith("い") and cls == "iadj-ii":
            read_stem = read_stem[:-1] + "よ"
        for tail in IADJ_FORMS:
            forms.append((stem + tail, read_stem + tail))
    elif cls == "naadj":
        for tail in NAADJ_FORMS:
            forms.append((surface + tail, reading + tail))
    elif cls in ("suru", "suru-noun"):
        if cls == "suru-noun":
            # 汉语名词本身不带 する（勉強），活用形直接接在后面（勉強します）
            stem, read_stem = surface, reading
        else:
            if not surface.endswith("する") or not reading.endswith("する"):
                return forms
            stem, read_stem = surface[:-2], reading[:-2]
        if not stem:
            return forms
        for tail in SURU_FORMS:
            forms.append((stem + tail, read_stem + tail))
    elif cls == "kuru":
        if surface != "来る" or reading != "くる":
            return forms
        forms.extend(KURU_FORMS)
    return forms


def parse_entries(path: Path):
    """逐个读出 JMdict 条目：字面、读音、品词标记、是否常用。"""
    context = ET.iterparse(str(path), events=("end",))
    for _, element in context:
        if element.tag != "entry":
            continue
        # 每个字面记住它是不是常用写法（ke_pri），同一词条的异体字不带
        surfaces = []
        for k_ele in element.iter("k_ele"):
            keb = k_ele.find("keb")
            if keb is None or not keb.text:
                continue
            priors = {node.text for node in k_ele.iter("ke_pri") if node.text}
            surfaces.append((keb.text, priors))
        readings = []
        for r_ele in element.iter("r_ele"):
            if r_ele.find("re_nokanji") is not None:
                continue
            reb = r_ele.find("reb")
            if reb is not None and reb.text:
                priors = {node.text for node in r_ele.iter("re_pri") if node.text}
                readings.append((reb.text, priors))
        tags = {pos.text for sense in element.iter("sense")
                for pos in sense.iter("pos") if pos.text}
        priors = {node.text for node in element.iter("ke_pri") if node.text}
        priors |= {node.text for node in element.iter("re_pri") if node.text}
        yield surfaces, readings, tags, priors
        element.clear()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--jmdict", required=True, help="JMdict_e 文件路径")
    parser.add_argument("--out", required=True, help="输出词库文件")
    parser.add_argument("--all-verbs", action="store_true",
                        help="不按常用度筛，全部动词都展开")
    parser.add_argument("--bonus", help="build_ja_frequency.py 出的「词形 -> 加分」tsv")
    args = parser.parse_args()

    codes = load_kana_codes(KANA_DICT)
    freq: dict[str, int] = {}
    if args.bonus:
        for line in Path(args.bonus).read_text(encoding="utf-8").splitlines():
            parts = line.split("\t")
            if len(parts) >= 2 and parts[1].isdigit():
                freq[parts[0]] = int(parts[1])
    print(f"假名表 {len(codes)} 条", file=sys.stderr)
    seen: set[tuple[str, str]] = set()
    rows: list[tuple[str, tuple[str, str]]] = []
    verbs = kept = 0
    for surfaces, readings, tags, priors in parse_entries(Path(args.jmdict)):
        cls = pos_class(tags)
        if cls is None:
            continue
        verbs += 1
        if not args.all_verbs and not priors:
            continue
        kept += 1
        # 只展开常用写法，异体字（喰べる）不进来，免得跟 食べる 抢第一位
        primary = [(surface, priors) for surface, priors in surfaces if priors]
        chosen = primary if primary else [(surfaces[0][0], set())] if surfaces else []
        # 读音也只留常用的那一批：JMdict 里还挂着 たかーい / たっけー 这种口语形
        primary_readings = [reading for reading, priors in readings if priors]
        if not primary_readings and readings:
            primary_readings = [readings[0][0]]
        # 短语与叮咛形只给最常用的词做，否则体积翻倍
        common = bool(priors & {"ichi1", "ichi2", "news1", "news2"})
        for surface, surface_priors in chosen:
            weight = FORM_WEIGHT + best_bonus(surface_priors) if surface_priors else FALLBACK_WEIGHT
            # 同权重的一批派生形按 mozc 词代价分开（読みます 要压过 詠みます）
            weight += freq.get(surface, 0)
            for reading in primary_readings:
                for word, kana in inflect(surface, reading, cls):
                    key = (word, kana)
                    if key in seen:
                        continue
                    code = kana_to_code(kana, codes)
                    if code is None:
                        continue
                    seen.add(key)
                    rows.append((word, code, weight, surface))
                if common:
                    for word, kana in phrases(surface, reading, cls) + polite(surface, reading, cls):
                        key = (word, kana)
                        if key in seen:
                            continue
                        code = kana_to_code(kana, codes)
                        if code is None:
                            continue
                        seen.add(key)
                        rows.append((word, code, weight, surface))

    order = load_surface_order(JMDICT_DICT)
    # 同权重的活用形跟着辞书形在词库里的先后排，辞书形没收录的垫到最后
    rows.sort(key=lambda row: (order.get(row[3], 10 ** 9), row[0], row[1]))
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("w", encoding="utf-8") as handle:
        handle.write(
            "# Rime dictionary\n"
            "# encoding: utf-8\n"
            "#\n"
            "# 動詞の活用形（dict/build_ja_inflection.py が JMdict から生成）\n"
            "# JMdict (CC BY-SA 4.0) の派生物：\n"
            "# https://www.edrdg.org/edrdg/licence.html\n"
            "#\n"
            "---\n"
            "name: jaroomaji.inflection\n"
            'version: "1.0"\n'
            "sort: by_weight\n"
            "use_preset_vocabulary: false\n"
            "...\n\n"
        )
        for row in rows:
                handle.write(f"{row[0]}\t{row[1]}\t{row[2]}\n")
    print(f"用言 {verbs} 条，展开 {kept} 条，写出 {len(rows)} 行 → {out}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
