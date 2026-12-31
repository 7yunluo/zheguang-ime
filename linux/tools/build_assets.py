#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 rime 资产生成桌面端（Linux / Windows / macOS）用的 Rime 配置包。

差异只在方案层面：拼音侧保留四个拼音方案，去掉联想（predictor / predict.db），
把菜单页压到 9 条（fcitx5 会把一整页候选全画出来），方案名换成「晢珖」；
同时从 engine-rime/src/main/assets/rime-wubi/ 复制桌面端五笔 86 方案与码表。
中英混输的表按方案各写一份，由插件部署前铺进 rime 用户目录。
"""

from __future__ import annotations

import argparse
import re
import shutil
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SRC = REPO / "engine-rime" / "src" / "main" / "assets" / "rime"
WUBI_SRC = REPO / "engine-rime" / "src" / "main" / "assets" / "rime-wubi"

DOUBLE_PINYIN = {"zheguang_flypy", "zheguang_ziranma", "zheguang_microsoft"}

PINYIN_SCHEMAS = {
    "zheguang_pinyin": "晢珖拼音",
    "zheguang_flypy": "晢珖小鹤双拼",
    "zheguang_ziranma": "晢珖自然码双拼",
    "zheguang_microsoft": "晢珖微软双拼",
}
SCHEMAS = PINYIN_SCHEMAS

WUBI_SCHEMAS = {
    "zheguang_wubi86": "晢珖五笔86",
    "zheguang_wubi86_pinyin": "晢珖五笔86·拼音",
}

WUBI_ASSETS = [
    "zheguang_wubi86.dict.yaml",
    "zheguang_wubi86.LICENSE.txt",
    "zheguang_wubi86.NOTICE.md",
]

KEEP = [
    "default.yaml",
    "essay.txt",
    "LICENSE.txt",
    "zh-moqi.gram",
    "zh-moqi.NOTICE.txt",
    "zheguang_pinyin_26.dict.yaml",
]
KEEP_DIRS = ["opencc", "mixed"]
SCHEMA_EXTRAS = {
    "zheguang_pinyin_26.LICENSE.txt",
    "zheguang_pinyin_26.NOTICE.md",
}

DEFAULT_YAML = """# Rime 全局配置（{title}）
config_version: "1.0"

# 部署时按此顺序登记方案，第一个为默认方案
schema_list:
{schema_list}

menu:
  page_size: 9
"""


def strip_predictor(text: str) -> str:
    # 联想开关
    text = re.sub(
        r"\n  - name: prediction\n(?:    .*\n|      .*\n)*", "\n", text
    )
    # predictor 处理器与 predict_translator 翻译器
    text = re.sub(r"\n    - predictor", "", text)
    text = re.sub(r"\n    - predict_translator", "", text)
    # 末尾的 predictor: 段
    text = re.sub(r"\npredictor:\n(?:  .*\n|    .*\n)*", "\n", text)
    return text


def keep_mixed(text: str, dict_name: str) -> str:
    """中英混输的两个翻译器留在方案里，混词表按方案分别指向自己那份。"""
    return re.sub(
        r"(?m)^mixed:\n(?:  .*\n)*",
        "mixed:\n"
        '  dictionary: ""\n'
        f"  user_dict: mixed_{dict_name}\n"
        "  db_class: stabledb\n"
        "  enable_completion: false\n"
        "  enable_sentence: false\n"
        "  initial_quality: 0.5\n",
        text,
        count=1,
    )


def enable_learning(text: str, native_correction: bool = False) -> str:
    """桌面端由 zg::UserWords 统一管学词与复合调频（单字锁首、3 次渐进门槛），
    关闭 librime 自带 script_translator 用户词典，避免单次选中生僻字（如鲃/𬶋）
    写进 zheguang_user.userdb 后直接抢占单声母或单音节首位。"""
    text = text.replace("  enable_user_dict: true", "  enable_user_dict: false")
    text = re.sub(
        r"(?m)^  (?:user_dict: user_words_script|memorize_user_dict: .*|user_phrase_blocks_sentence: .*|user_dict_sentence_credibility: .*)\n",
        "",
        text,
    )
    if not native_correction:
        text = re.sub(
            r"(?m)^  (?:enable_correction: .*|zg_smart_correction: .*|zg_double_pinyin: .*)\n",
            "",
            text,
        )
    return text.replace(
        "translator:\n  dictionary: zheguang_pinyin_26",
        "translator:\n  dictionary: zheguang_pinyin_26\n  user_dict: zheguang_user",
    )


def add_emoji_switch(text: str) -> str:
    """桌面端把 emoji 候选默认打开（Android 由服务推 option，这里靠方案自带的开关）。"""
    return text.replace(
        "  - name: traditional\n",
        "  - name: emoji\n    reset: 1\n    states: [无表情, 有表情]\n  - name: traditional\n",
        1,
    )


TABLE_BLOCKS = {
    # 块名: (user_dict 名, initial_quality)
    "user_words": ("zheguang_synced", "6.0"),
    "custom_phrase": ("custom_phrase", "5.0"),
    "quick_phrase": ("quick_phrase", "5.5"),
}


def normalize_tables(text: str, suffix: str) -> str:
    """把三个文本表块按方案拆成独立表名，避免双拼各方案与全拼之间跨编码串词。"""
    for block, (dict_prefix, quality) in TABLE_BLOCKS.items():
        dict_name = f"{dict_prefix}_{suffix}"
        pattern = rf"(?m)^{block}:\n(?:  .*\n)*"
        # 短语表只做直接匹配，跨词组句统一由 script_translator 与 UserWords 处理。
        body = (
            f"{block}:\n"
            '  dictionary: ""\n'
            f"  user_dict: {dict_name}\n"
            "  db_class: stabledb\n"
            "  enable_completion: false\n"
            "  enable_sentence: false\n"
            f"  initial_quality: {quality}\n"
        )
        if re.search(rf"(?m)^{block}:", text):
            text = re.sub(pattern, body, text, count=1)
        else:
            # 方案里没有这个块时补一份，否则 rime 会报 dictionary not specified
            text = text.rstrip("\n") + "\n\n" + body
    return text


def add_quick_phrase_translator(text: str) -> str:
    """快捷短语单独一张表：`zheguang-sync quick-phrase` 写到 user/quick_phrase.txt。"""
    return text.replace(
        "    - table_translator@custom_phrase\n",
        "    - table_translator@custom_phrase\n    - table_translator@quick_phrase\n",
        1,
    )


def ensure_nbest_sentences(text: str) -> str:
    """保留源 schema 中的 max_sentences（若未显式声明则补为 4，供桌面 N-best 整句重排消歧）。"""
    if re.search(r"(?m)^  max_sentences:\s*\d+", text):
        return text
    return re.sub(
        r"(?m)^(  spelling_hints:\s*\d+)$",
        r"\1\n  max_sentences: 4",
        text,
        count=1,
    )


def strip_double_pinyin_abbrev(text: str) -> str:
    """双拼默认关闭简拼，由用户开关动态写 .custom.yaml 补丁开启。"""
    text = re.sub(r"(?m)^    # 双拼简拼：.*\n", "", text)
    text = re.sub(r"(?m)^    - abbrev/\^\(\[a-z\]\)\.\+\$/\$1/\n", "", text)
    return text


def rewrite_schema(
    text: str,
    name: str,
    mixed_dict: str,
    native_correction: bool = False,
    double_pinyin: bool = False,
) -> str:
    text = strip_predictor(text)
    text = keep_mixed(text, mixed_dict)
    text = enable_learning(text, native_correction=native_correction)
    text = add_emoji_switch(text)
    text = normalize_tables(text, mixed_dict)
    text = add_quick_phrase_translator(text)
    if double_pinyin:
        text = strip_double_pinyin_abbrev(text)
    # 与桌面整句预测的 48 字窗口对齐，长句同样保留逐字读音，并保留 max_sentences。
    text = re.sub(r"(?m)^  spelling_hints: \d+$", "  spelling_hints: 48", text)
    text = ensure_nbest_sentences(text)
    text = re.sub(r"^(\s*)name: .*$", rf"\1name: {name}", text, count=1, flags=re.M)
    text = re.sub(r"^(\s*page_size:) \d+$", r"\1 9", text, flags=re.M)
    return text


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", default=str(REPO / "linux" / "build" / "rime"))
    parser.add_argument(
        "--target-os", choices=("linux", "windows", "macos"), default="linux"
    )
    parser.add_argument(
        "--native-correction",
        action="store_true",
        help="保留 schema 中的 enable_correction / zg_smart_correction（仅用于已合入 02-smart-correction.patch 的桌面 librime）",
    )
    args = parser.parse_args()
    out = Path(args.out)
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    rerank = REPO / "engine-handwriting" / "src" / "main" / "assets" / "rerank"
    shutil.copytree(rerank, out / "rerank")

    for item in KEEP + sorted(SCHEMA_EXTRAS):
        source = SRC / item
        if source.exists():
            shutil.copy(source, out / item)
    for directory in KEEP_DIRS:
        source = SRC / directory
        if source.is_dir():
            shutil.copytree(source, out / directory, copy_function=shutil.copy)

    schema_list = []
    for schema_id, name in PINYIN_SCHEMAS.items():
        source = SRC / f"{schema_id}.schema.yaml"
        mixed_dict = schema_id.removeprefix("zheguang_")
        text = rewrite_schema(
            source.read_text(encoding="utf-8"),
            name,
            mixed_dict,
            native_correction=args.native_correction,
            double_pinyin=(schema_id in DOUBLE_PINYIN),
        )
        (out / f"{schema_id}.schema.yaml").write_bytes(
            text.replace("\r\n", "\n").encode("utf-8")
        )
        schema_list.append(f"  - schema: {schema_id}")

    if WUBI_SRC.is_dir():
        for item in WUBI_ASSETS:
            source = WUBI_SRC / item
            if source.is_file():
                (out / item).write_bytes(
                    source.read_text(encoding="utf-8")
                    .replace("\r\n", "\n")
                    .encode("utf-8")
                )
        for schema_id, name in WUBI_SCHEMAS.items():
            source = WUBI_SRC / f"{schema_id}.schema.yaml"
            if not source.is_file():
                continue
            text = source.read_text(encoding="utf-8")
            text = re.sub(
                r"^(\s*)name: .*$", rf"\1name: {name}", text, count=1, flags=re.M
            )
            text = re.sub(r"^(\s*page_size:) \d+$", r"\1 9", text, flags=re.M)
            (out / f"{schema_id}.schema.yaml").write_bytes(
                text.replace("\r\n", "\n").encode("utf-8")
            )
            schema_list.append(f"  - schema: {schema_id}")

    # 中英切换由插件自己处理，rime 的 ascii_composer 不要抢 Shift
    (out / "default.custom.yaml").write_bytes(
        (
            "patch:\n"
            "  ascii_composer:\n"
            "    good_old_caps_lock: false\n"
            "    switch_key:\n"
            "      Shift_L: noop\n"
            "      Shift_R: noop\n"
            "      Control_L: noop\n"
            "      Control_R: noop\n"
            "      Caps_Lock: noop\n"
            "      Eisu_toggle: noop\n"
        ).encode("utf-8")
    )

    if args.target_os == "windows":
        title = "晢珖 Windows 版"
    elif args.target_os == "macos":
        title = "晢珖 macOS 版"
    else:
        title = "晢珖 Linux 版"
    (out / "default.yaml").write_bytes(
        DEFAULT_YAML.format(title=title, schema_list="\n".join(schema_list))
        .replace("\r\n", "\n")
        .encode("utf-8")
    )
    print(f"生成 {out}")
    for item in sorted(out.rglob("*")):
        if item.is_file():
            print(f"  {item.relative_to(out)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
