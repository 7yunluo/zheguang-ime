#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""把 rime-ice 的 base 余量与 ext 补进词库，结合 wordfreq 重调权重并裁剪低质同音词，生成随包的厚词库。

用法：
  uv run --with wordfreq python3 dict/build_thick_dict.py [--source /path/to/rime-ice] [--frost /path/to/rime-frost]

不传 --source 时把 base / ext 下载到 /tmp/rime-ice。合并薄词库、rime-ice、白霜（rime-frost）与 extra_words.tsv，
单字保留晢珖自己的排序只缩到白霜量级；多字词结合白霜、雾凇与 wordfreq 通用词频做上调重排，
拯救被白霜压低的常用词与口语短语，最后做词表校核与同音低频词裁剪。
输出是 zheguang_pinyin_26.dict.yaml。
"""

from __future__ import annotations

import argparse
from collections import defaultdict
import math
import statistics
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DICT_DIR = Path(__file__).resolve().parent
ASSETS = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime"
THIN = DICT_DIR / "zheguang_pinyin.dict.yaml"
EXTRA_FILE = DICT_DIR / "extra_words.tsv"
THICK = ASSETS / "zheguang_pinyin_26.dict.yaml"
CACHE_DIR = Path("/tmp/rime-ice")
SOURCE_TEMPLATE = "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/{name}.dict.yaml"

HEADER = """\
# Rime dictionary
# encoding: utf-8

---
name: zheguang_pinyin_26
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

# 词表校核用的参考词表（jieba 的 dict.txt，词<TAB>词频<TAB>词性）
LEXICON_URL = "https://raw.githubusercontent.com/fxsjy/jieba/master/jieba/dict.txt"
LEXICON_CACHE = Path("/tmp/jieba_dict.txt")
# 五字以上的词条要过权重这一关；三到四字的只认词表与薄词库（--min-weight-short 可放宽）
MIN_WEIGHT_SHORT = 0
MIN_WEIGHT_LONG = 300

NUMERAL_CHARS = set("〇零一二三四五六七八九十百千万亿两")
NUMERAL_UNITS = set("年月日岁个份次条只人天分秒元块斤度号万千百十")
OFFICIAL_TAIL = ("条例", "办法", "规定", "细则", "通知", "公约", "章程", "准则")
STICKY_PREP_PREFIXES = set("把被给往向跟")
STICKY_FRAGMENTS = ("自己的", "的时候", "方面的", "过程中")
SURNAMES = set(
    "赵钱孙李周吴郑王冯陈蒋沈韩杨朱秦许何吕施张孔曹严华金魏陶姜谢邹柏窦章苏潘葛"
    "范彭郎鲁韦马苗凤花方俞任袁柳鲍史唐薛雷贺倪汤罗毕郝邬安常傅卞齐康伍余元顾孟"
    "平黄和穆萧尹姚邵汪毛米贝明臧戴谈宋茅庞熊纪舒屈项祝董梁杜阮蓝闵席季麻强贾路"
    "娄江童颜郭梅盛林刁钟徐邱骆高夏蔡田樊胡凌霍虞万支柯管卢莫房解应宗丁邓郁单杭"
    "洪包诸左石崔吉龚程邢裴陆荣翁荀羊惠甄芮靳段富巫乌焦巴弓牧隗山谷车侯全班仰秋"
    "仲伊宫宁仇甘厉祖武符刘景詹束龙叶幸司韶郜黎印宿白怀蒲邰鄂索咸赖卓蔺屠蒙池乔"
    "胥苍双闻莘党翟谭贡劳姬申冉宰郦雍桑桂濮牛寿通边扈燕冀浦尚农温庄晏柴瞿阎慕连"
    "茹习艾鱼容向古易慎戈廖庾终居衡步都耿满弘匡国文寇广禄阙东欧沃利蔚越师巩聂晁"
    "融冷辛简饶曾沙养鞠须丰巢关查后荆红游权盖"
)

# 上游语料带进来的错别字、港台异体残影与下载站/论坛抓取模板词
BAD_WORDS = {
    "因该", "优惠卷", "农名工", "蜂涌而上", "名信片", "按装", "兰球", "干隆",
    "甚么", "部份", "大部份", "身分", "帐号", "帐户", "计画", "连结", "报导",
    "彷佛", "接著", "随著", "好象", "机率", "成份", "型态", "网路上", "纽西兰",
    "软件类别", "收藏本页", "软件语言", "最后登录", "下载说明", "下一主题",
    "上一主题", "自动滚屏", "查看次数", "宠物资料", "热卖价", "我公司", "在这里的",
    "公室", "段时间", "篇文章", "这歌", "拟好", "津田", "金田",
}

# 仅保留真正句末语气助词；「了 / 的」在旧语料里大量附着于名词/残片尾部（如「白菜了」「板凳了」「把刀了」「奥比岛的」），
# 不能单凭末字为「了 / 的」就跳过白霜与 wordfreq 词频校核强行保底到 80。
SPOKEN_TAILS = set("吗呢吧啊呀啦呗哦哈嘛喔哟")
SPOKEN_HEADS = {
    "今天", "明天", "昨天", "后天", "现在", "马上", "晚上", "早上", "下午", "中午",
    "周末", "最近", "刚才", "已经", "不要", "不能", "不想", "不会", "不用", "没有",
    "还没", "怎么", "什么", "哪里", "多少", "可以", "可能", "应该", "觉得", "喜欢",
    "希望", "谢谢", "麻烦", "不好", "没关", "没事", "注意", "早点", "记得", "快点",
    "稍等", "等一", "你在", "我在", "你有", "我有", "你吃", "我吃", "去哪", "在哪",
}


def is_spoken(word: str) -> bool:
    """常见日常口语短语（带语气助词尾或口语高频起首）。"""
    return bool(word) and (
        word[-1] in SPOKEN_TAILS or (len(word) >= 3 and word[:2] in SPOKEN_HEADS)
    )


def load_wordfreq() -> dict[str, float]:
    """加载 wordfreq 现代汉语词频表；未安装时返回空表。"""
    try:
        import wordfreq  # type: ignore
        return wordfreq.get_frequency_dict("zh")
    except Exception:
        return {}


def read_body(path: Path) -> list[list[str]]:
    """读 rime dict.yaml 正文，返回按制表符切开的行。"""
    rows: list[list[str]] = []
    in_body = False
    with path.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if not in_body:
                if line.strip() == "...":
                    in_body = True
                continue
            if not line or line.startswith("#"):
                continue
            rows.append(line.split("\t"))
    return rows


def segment_code(code: str, syllables: set[str]) -> str | None:
    """把补充词表的拼音归一为空格分隔的合法音节串。"""
    cleaned = code.lower().replace("ü", "v").strip()
    if not cleaned:
        return None
    if " " in cleaned:
        parts = cleaned.split()
        return " ".join(parts) if all(p in syllables for p in parts) else None
    result: list[str] = []
    index = 0
    while index < len(cleaned):
        for length in range(min(6, len(cleaned) - index), 0, -1):
            chunk = cleaned[index : index + length]
            if chunk in syllables:
                result.append(chunk)
                index += length
                break
        else:
            return None
    return " ".join(result) if result else None


def read_extra(path: Path, syllables: set[str]) -> dict[tuple[str, str], int]:
    """读取 extra_words.tsv，返回 (词, 空格分隔音节) -> 词频。"""
    extra: dict[tuple[str, str], int] = {}
    if not path.is_file():
        return extra
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != 3:
            continue
        raw_code, word, freq = (p.strip() for p in parts)
        if not word or not raw_code or not freq.isdigit():
            continue
        code = segment_code(raw_code, syllables)
        if code is None:
            continue
        key = (word, code)
        extra[key] = max(extra.get(key, 0), int(freq))
    return extra


FROST_TABLES = ("8105", "base", "ext", "others")
FROST_TEMPLATE = "https://raw.githubusercontent.com/gaboolic/rime-frost/master/cn_dicts/{name}.dict.yaml"


def fetch_frost(name: str, source: Path | None) -> Path:
    """取一张白霜词库：有本地副本就读本地，否则下载到 /tmp/rime-frost。"""
    if source is not None:
        local = source / "cn_dicts" / f"{name}.dict.yaml"
        return local if local.exists() else source / f"{name}.dict.yaml"
    cached = Path("/tmp/rime-frost") / "cn_dicts" / f"{name}.dict.yaml"
    if not cached.exists():
        cached.parent.mkdir(parents=True, exist_ok=True)
        url = FROST_TEMPLATE.format(name=name)
        print(f"下载 {url}")
        urllib.request.urlretrieve(url, cached)
    return cached


def fetch(name: str, source: Path | None) -> Path:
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


def fetch_lexicon(path: Path | None) -> set[str]:
    """取 jieba 词表，返回词集合。"""
    source = path
    if source is None:
        source = LEXICON_CACHE
        if not source.exists():
            try:
                import jieba  # type: ignore
                local_jb = Path(jieba.__file__).parent / "dict.txt"
                if local_jb.is_file():
                    source = local_jb
            except Exception:
                pass
        if not source.exists():
            print(f"下载 {LEXICON_URL}")
            urllib.request.urlretrieve(LEXICON_URL, source)
    words: set[str] = set()
    with source.open("r", encoding="utf-8", errors="ignore") as handle:
        for line in handle:
            parts = line.split()
            if parts:
                words.add(parts[0])
    return words


def is_numeral(word: str) -> bool:
    """词条整体由数词与计量单位组成。"""
    body = word[1:] if word.startswith("第") else word
    if not body:
        return False
    core = body[:-1] if len(body) > 1 and body[-1] in NUMERAL_UNITS else body
    return bool(core) and all(ch in NUMERAL_CHARS for ch in core)


def drop_reason(word: str, code: str, lexicon: set[str], thin_words: set[str] | None = None) -> str | None:
    """词条该被丢掉的原因，该留则返回 None。"""
    if word in BAD_WORDS:
        return "脏词"
    if len(word) > 8 or len(code.split()) > 8:
        return "超长"
    in_trusted = word in lexicon or (thin_words is not None and word in thin_words)
    if len(word) >= 3 and is_numeral(word) and not in_trusted:
        return "数字"
    if len(word) >= 8 and word.endswith(OFFICIAL_TAIL):
        return "法规"
    if len(word) == 2 and word[0] == "姓" and word[1] in SURNAMES:
        return "姓氏"
    if not in_trusted:
        if len(word) >= 3 and word[0] in STICKY_PREP_PREFIXES and word[:2] not in SPOKEN_HEADS:
            return "粘连碎片"
        if len(word) >= 4 and (word.endswith("的") or any(frag in word for frag in STICKY_FRAGMENTS)) and word[:2] not in SPOKEN_HEADS:
            return "粘连碎片"
    return None


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path)
    parser.add_argument("--frost", type=Path)
    parser.add_argument("--lexicon", type=Path, help="jieba dict.txt 的本地副本")
    parser.add_argument("--min-weight-short", type=int, default=MIN_WEIGHT_SHORT,
                        help="三到四字词条在词表外时的权重下限，0 表示只认词表与薄词库")
    parser.add_argument("--min-weight-long", type=int, default=MIN_WEIGHT_LONG,
                        help="五字以上词条的权重下限")
    parser.add_argument("--no-check", action="store_true", help="不做词表校核，整份并入")
    args = parser.parse_args()

    thin = read_body(THIN)
    thin_by_key: dict[tuple[str, str], int] = {}
    syllable_set: set[str] = set()
    for row in thin:
        if len(row) < 2:
            continue
        w, c = row[0], row[1]
        freq = int(row[2]) if len(row) > 2 and row[2].isdigit() else 0
        thin_by_key[(w, c)] = max(thin_by_key.get((w, c), 0), freq)
        for syl in c.split():
            if syl.isalpha():
                syllable_set.add(syl)

    extra_by_key = read_extra(EXTRA_FILE, syllable_set)
    for key, freq in extra_by_key.items():
        thin_by_key[key] = max(thin_by_key.get(key, 0), freq)

    ice_base: dict[tuple[str, str], int] = {}
    for row in read_body(fetch("base", args.source)):
        if len(row) >= 3 and row[2].isdigit():
            word, code = row[0], row[1]
            if len(code.split(" ")) != len(word):
                fixed = segment_code(code, syllable_set)
                if fixed is None or len(fixed.split(" ")) != len(word):
                    continue
                code = fixed
            key = (word, code)
            ice_base[key] = max(ice_base.get(key, 0), int(row[2]))

    frost: dict[tuple[str, str], int] = {}
    for table in FROST_TABLES:
        for row in read_body(fetch_frost(table, args.frost)):
            if len(row) < 3 or not row[2].isdigit():
                continue
            word, code = row[0], row[1]
            if len(code.split(" ")) != len(word):
                fixed = segment_code(code, syllable_set)
                if fixed is None or len(fixed.split(" ")) != len(word):
                    continue
                code = fixed
            key = (word, code)
            frost[key] = max(frost.get(key, 0), int(row[2]))

    ratios: dict[int, list[float]] = {1: [], 2: [], 3: []}
    for (word, code), weight in thin_by_key.items():
        other = frost.get((word, code))
        if other and weight > 0 and (len(word) == 1 or other >= 500):
            ratios[min(len(word), 3)].append(weight / other)
    scale = {length: (statistics.median(values) if values else 1.0) for length, values in ratios.items()}

    # 单字保留晢珖自己的排序（白霜的单字词频口径不同，直接换会打乱单字首选），按单字总权重对齐到白霜量级
    # （用中位数会把常用单字压扁 2–5 倍，九键单音节易被同音二字词反超；按总和对齐只放大单字整体刻度、排序不变）
    our_chars = [weight for (word, _), weight in thin_by_key.items() if len(word) == 1 and weight > 0]
    frost_chars = [weight for (word, _), weight in frost.items() if len(word) == 1 and weight > 0]
    char_ratio = (sum(frost_chars) / sum(our_chars)) if our_chars and frost_chars else 1.0

    wf = load_wordfreq()
    wf_scale: dict[int, float] = {2: 4.3e8, 3: 1.0e9, 4: 1.1e9}
    if wf:
        wf_ratios: dict[int, list[float]] = defaultdict(list)
        for (w, _), fw in frost.items():
            if len(w) >= 2 and fw >= 100 and w in wf:
                wf_ratios[min(len(w), 4)].append(fw / wf[w])
        for k, vals in wf_ratios.items():
            if vals:
                wf_scale[k] = statistics.median(vals)

    lexicon = fetch_lexicon(args.lexicon)
    all_keys = set(frost.keys()) | set(thin_by_key.keys()) | set(ice_base.keys())
    word_total: dict[str, int] = defaultdict(int)
    frost_char_total: dict[str, int] = defaultdict(int)
    for (w, c) in all_keys:
        word_total[w] += max(frost.get((w, c), 0), 1)
    for (w, _), fw in frost.items():
        if len(w) == 1 and fw > 0:
            frost_char_total[w] += fw

    wf_char_scale = 0.0
    if wf:
        ours_char_sum = sum(
            max(1, round(thin_by_key.get((w, c), frost.get((w, c), 0)) * char_ratio))
            for (w, c) in all_keys
            if len(w) == 1
        )
        wf_char_sum = sum(
            wf.get(w, 0.0) * (frost.get((w, c), 0) / frost_char_total[w])
            for (w, c) in all_keys
            if len(w) == 1 and frost_char_total[w] > 0
        )
        if wf_char_sum > 0:
            wf_char_scale = ours_char_sum / wf_char_sum

    dropped: dict[str, int] = {}
    by_code: dict[str, list[tuple[int, str, bool]]] = defaultdict(list)
    merged = len(all_keys)
    thin_words = {w for (w, _) in thin_by_key}

    for (word, code) in all_keys:
        is_extra = (word, code) in extra_by_key
        if not args.no_check and not is_extra:
            reason = drop_reason(word, code, lexicon, thin_words)
            if reason is not None:
                dropped[reason] = dropped.get(reason, 0) + 1
                continue
        if len(word) == 1:
            fw = frost.get((word, code), 0)
            tw = thin_by_key.get((word, code), fw)
            base_c = max(1, round(tw * char_ratio))
            if wf_char_scale > 0 and fw > 0 and frost_char_total[word] > 0:
                char_share = fw / frost_char_total[word]
                ww_c = wf.get(word, 0.0) * char_share * wf_char_scale
                consensus = min(float(fw), ww_c)
                # 仅当白霜与 wordfreq 双双高于当前权重 2 倍以上时温和上调，修复「了 < 来」等高频单字倒挂
                if consensus > base_c * 2.0:
                    base_c = max(1, round(math.exp(0.65 * math.log(base_c) + 0.35 * math.log(consensus))))
            by_code[code].append((base_c, word, True))
            continue

        fw = frost.get((word, code), 0)
        raw_ice = max(ice_base.get((word, code), 0), thin_by_key.get((word, code), 0))
        iw = raw_ice / scale[min(len(word), 3)]
        share = max(fw, 1) / word_total[word]
        w_freq = wf.get(word, 0.0) * share
        ww = w_freq * wf_scale[min(len(word), 4)]
        in_thin = (word, code) in thin_by_key
        in_jb = word in lexicon
        spoken = is_spoken(word) and in_thin

        if not args.no_check and not is_extra and (word, code) not in frost:
            if w_freq < 5e-7 and not (iw >= 300 and in_jb) and not (spoken and iw >= 30):
                dropped["白霜已删碎片"] = dropped.get("白霜已删碎片", 0) + 1
                continue

        base_w = max(float(fw), min(iw, ww)) if fw < ww * 0.25 else float(fw)
        if spoken and fw < 80 and iw >= 10:
            base_w = max(base_w, min(round(iw * 0.6), 500), 80)
        if iw >= 100 and fw < iw * 0.2 and (in_jb or w_freq > 0):
            base_w = max(base_w, round(iw * 0.5))
        if is_extra:
            extra_scaled = extra_by_key[(word, code)] / 20.0
            base_w = max(base_w, extra_scaled)
        # 温和拉高 wordfreq 明显高于白霜的词（0.65 系数会把书面词与低频异写抬高数倍，0.20 既能兜底又不挤掉日常词）
        if ww > base_w:
            new_w = max(1, round(math.exp(0.80 * math.log(max(base_w, 1.0)) + 0.20 * math.log(ww))))
        else:
            new_w = max(1, round(base_w))

        by_code[code].append((new_w, word, in_thin or in_jb or w_freq > 0 or is_extra))

    rows: list[tuple[str, str, int]] = []
    for code, items in by_code.items():
        items.sort(key=lambda item: (-item[0], item[1]))
        if " " not in code or args.no_check:
            for nw, word, _ in items:
                rows.append((word, code, nw))
            continue
        n_syl = code.count(" ") + 1
        max_homo = 10 if n_syl == 2 else (6 if n_syl == 3 else 4)
        top_w = items[0][0] if items else 0
        for idx, (nw, word, known_or_thin) in enumerate(items):
            if (word, code) in extra_by_key:
                rows.append((word, code, nw))
                continue
            w_freq = wf.get(word, 0.0)
            in_jb = word in lexicon
            spoken = is_spoken(word) and (word, code) in thin_by_key
            if idx == 0:
                if n_syl == 2:
                    if nw < 30 and w_freq == 0 and not in_jb and not spoken:
                        dropped["低频生造词"] = dropped.get("低频生造词", 0) + 1
                        continue
                    if nw < 25 and w_freq == 0 and not spoken:
                        dropped["低频生造词"] = dropped.get("低频生造词", 0) + 1
                        continue
                elif n_syl <= 4:
                    if not known_or_thin and (args.min_weight_short <= 0 or nw < args.min_weight_short):
                        dropped["词表外"] = dropped.get("词表外", 0) + 1
                        continue
                    if nw < 6 and w_freq == 0 and not spoken:
                        dropped["低频生造词"] = dropped.get("低频生造词", 0) + 1
                        continue
                    if nw < 20 and w_freq == 0 and not in_jb and not spoken:
                        dropped["低频生造词"] = dropped.get("低频生造词", 0) + 1
                        continue
                else:
                    if nw < args.min_weight_long and w_freq < 1e-6:
                        dropped["长词低频"] = dropped.get("长词低频", 0) + 1
                        continue
            else:
                if idx >= max_homo and nw < 800:
                    dropped["同音尾部裁剪"] = dropped.get("同音尾部裁剪", 0) + 1
                    continue
                if nw < 60:
                    dropped["同音尾部裁剪"] = dropped.get("同音尾部裁剪", 0) + 1
                    continue
                if nw < top_w * 0.003 and nw < 300:
                    dropped["同音尾部裁剪"] = dropped.get("同音尾部裁剪", 0) + 1
                    continue
                if w_freq == 0 and not in_jb and not spoken and nw < 250:
                    dropped["同音尾部裁剪"] = dropped.get("同音尾部裁剪", 0) + 1
                    continue
            rows.append((word, code, nw))

    rows.sort(key=lambda item: (item[1].replace(" ", ""), -item[2], item[0]))
    with THICK.open("w", encoding="utf-8", newline="\n") as handle:
        handle.write(HEADER)
        for word, code, weight in rows:
            handle.write(f"{word}\t{code}\t{weight}\n")
    print(f"{THICK}: {len(rows)} 条（候选池 {merged} 条，白霜 {len(frost)} 条，"
          f"补充热词 {len(extra_by_key)} 条，比例 {scale}）")
    if dropped:
        detail = "、".join(f"{reason} {count}" for reason, count in sorted(dropped.items(), key=lambda kv: -kv[1]))
        print(f"词表校核与同音裁剪共丢掉 {sum(dropped.values())} 条：{detail}")


if __name__ == "__main__":
    main()
