#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 Unicode 的 emoji-test.txt 生成 EmojiCatalog.kt。

用法：
    curl -o /tmp/emoji-test.txt https://unicode.org/Public/emoji/15.1/emoji-test.txt
    python3 dict/gen_emoji_catalog.py /tmp/emoji-test.txt

只保留 fully-qualified 的条目；肤色变体与「旗帜」里的 tag 序列（英格兰、苏格兰这类
细分旗帜）不收录，键盘里放不下也显示不全。
"""

import sys

TARGET = "app/src/main/kotlin/dev/yunluo/zheguang/app/EmojiCatalog.kt"

# Unicode 分组 → 键盘上的分类名
GROUPS = [
    ("Smileys & Emotion", "笑脸"),
    ("People & Body", "人物"),
    ("Animals & Nature", "动物"),
    ("Food & Drink", "食物"),
    ("Travel & Places", "出行"),
    ("Activities", "活动"),
    ("Objects", "物品"),
    ("Symbols", "符号"),
    ("Flags", "旗帜"),
]

SKIN_TONES = range(0x1F3FB, 0x1F400)
TAG_CHARS = range(0xE0020, 0xE0080)
CHUNK = 24


def load(path):
    grouped = {name: [] for name, _ in GROUPS}
    chinese = dict(GROUPS)
    group = None
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.rstrip("\n")
            if line.startswith("# group:"):
                group = line.split(":", 1)[1].strip()
                continue
            if not line or line.startswith("#"):
                continue
            if group not in grouped:
                continue
            codes, rest = line.split(";", 1)
            if rest.split("#")[0].strip() != "fully-qualified":
                continue
            points = [int(value, 16) for value in codes.split()]
            if any(p in SKIN_TONES for p in points) or any(p in TAG_CHARS for p in points):
                continue
            grouped[group].append("".join(chr(p) for p in points))
    return [(chinese[name], grouped[name]) for name, _ in GROUPS if grouped[name]]


def chunks(items, size):
    for index in range(0, len(items), size):
        yield " ".join(items[index:index + size])


def main(path):
    catalog = load(path)
    lines = [
        "package dev.yunluo.zheguang.app",
        "",
        "/** 内置 Emoji 分类，由 dict/gen_emoji_catalog.py 从 Unicode emoji-test.txt 生成。 */",
        "object EmojiCatalog {",
        "",
        "    val categories: List<Pair<String, List<String>>> = listOf(",
    ]
    for title, items in catalog:
        lines.append(f'        "{title}" to split(')
        pieces = list(chunks(items, CHUNK))
        for index, piece in enumerate(pieces):
            if index < len(pieces) - 1:
                lines.append(f'            "{piece} " +')
            else:
                lines.append(f'            "{piece}"')
        lines.append("        ),")
    lines += [
        "    )",
        "",
        "    private fun split(source: String): List<String> =",
        '        source.trim().split(" ").filter { it.isNotEmpty() }',
        "}",
        "",
    ]
    with open(TARGET, "w", encoding="utf-8") as handle:
        handle.write("\n".join(lines))
    total = sum(len(items) for _, items in catalog)
    print(f"{TARGET}: {len(catalog)} 类共 {total} 个")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "/tmp/emoji-test.txt")
