#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从三个双拼方案的 speller/algebra 生成「方案能接受的完整双拼码」夹具。

产物：engine/src/test/resources/dp_codes_<方案>.txt，一条码一行。
`DoublePinyinTest.decodesEverySchemaCode` 拿它逐条断言解码器能解，编码器漏一个写法就会红。

用法：python3 tools/gen_dp_codes.py
"""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "engine-rime/src/main/assets/rime"
OUT = ROOT / "engine/src/test/resources"
DICT = ASSETS / "zheguang_pinyin_26.dict.yaml"

SCHEMAS = {
    "xiaohe": ASSETS / "zheguang_flypy.schema.yaml",
    "ziranma": ASSETS / "zheguang_ziranma.schema.yaml",
    "microsoft": ASSETS / "zheguang_microsoft.schema.yaml",
}


def algebra_rules(path):
    """取出 speller/algebra 的运算符列表。"""
    rules, inside = [], False
    for raw in path.read_text(encoding="utf-8").splitlines():
        if not inside:
            if raw.rstrip() == "  algebra:":
                inside = True
            continue
        if not raw.strip():
            continue
        if len(raw) - len(raw.lstrip()) < 4:
            break
        item = raw.strip()
        if item.startswith("- "):
            rules.append(item[2:].strip())
    return rules


def apply_algebra(rules, syllable):
    """按 librime 的算子语义把音节改写成码；简拼边只影响一键码，这里不算。"""
    forms = {syllable}
    for rule in rules:
        parts = rule.split("/")
        op, args = parts[0], parts[1:]
        if op == "erase":
            forms = {form for form in forms if not re.search(args[0], form)}
        elif op == "abbrev":
            continue
        elif op == "derive":
            forms = forms | {re.sub(args[0], _replacement(args[1]), form) for form in forms}
        elif op == "xform":
            forms = {re.sub(args[0], _replacement(args[1]), form) for form in forms}
        elif op == "xlit":
            table = str.maketrans(args[0], args[1])
            forms = {form.translate(table) for form in forms}
        else:
            raise SystemExit(f"未知运算符 {op}（{rule}）")
    return {form.lower() for form in forms}


def _replacement(text):
    """rime 的替换串用 $1 这两个标记，转成 Python 的 \\1。"""
    return text.replace("$", "\\")


def syllables():
    """词库正文里出现过的全部音节写法。"""
    result, body = set(), False
    for line in DICT.read_text(encoding="utf-8").splitlines():
        if not body:
            if line.startswith("..."):
                body = True
            continue
        parts = line.split("\t")
        if len(parts) >= 2:
            result.update(parts[1].split())
    return result


def main():
    pool = syllables()
    for name, path in SCHEMAS.items():
        rules = algebra_rules(path)
        codes = set()
        for syllable in pool:
            codes.update(code for code in apply_algebra(rules, syllable) if len(code) == 2)
        target = OUT / f"dp_codes_{name}.txt"
        target.write_text(
            "# 由 tools/gen_dp_codes.py 从方案 algebra 生成：该方案能接受的完整双拼码\n"
            + "\n".join(sorted(codes))
            + "\n",
            encoding="utf-8",
        )
        print(f"{name}: {len(codes)} 条 → {target.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
