#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 使用隔离 ZHEGUANG_HOME 对 zheguang-cli 进行全套候选与开关冒烟验证。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MAC_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$MAC_ROOT/.." && pwd)"

CLI_BIN="${1:-$MAC_ROOT/build/zheguang-cli}"
if [ ! -x "$CLI_BIN" ]; then
  echo "找不到可执行文件: $CLI_BIN" >&2
  exit 1
fi

TMP_HOME="$(mktemp -d /tmp/zg_mac_smoke.XXXXXX)"
trap 'rm -rf "$TMP_HOME"' EXIT

export ZHEGUANG_HOME="$TMP_HOME"

python3 "$REPO_ROOT/linux/tools/build_assets.py" --target-os macos --out "$TMP_HOME/shared" >/dev/null
mkdir -p "$TMP_HOME/data"
cp "$REPO_ROOT/core/src/main/resources/han_s2t.tsv.gz" "$TMP_HOME/data/"
cp "$REPO_ROOT/core/src/main/resources/han_t2s.tsv.gz" "$TMP_HOME/data/"
cp "$REPO_ROOT/core/src/main/resources/symbol_names.tsv" "$TMP_HOME/data/"
cp "$REPO_ROOT/core/src/main/resources/assoc_zh.tsv.gz" "$TMP_HOME/data/"
cp "$REPO_ROOT/core/src/main/resources/assoc_char.tsv.gz" "$TMP_HOME/data/"
cp "$REPO_ROOT/engine/src/main/resources/rare_chars.tsv.gz" "$TMP_HOME/data/"
cp "$REPO_ROOT/engine/src/main/resources/common_chars.txt" "$TMP_HOME/data/"

echo "== 1. doctor & deploy =="
"$CLI_BIN" doctor
"$CLI_BIN" deploy

echo "== 2. schemas =="
SCHEMAS_OUT="$("$CLI_BIN" schemas)"
echo "$SCHEMAS_OUT"
for s in zheguang_pinyin zheguang_flypy zheguang_ziranma zheguang_microsoft; do
  echo "$SCHEMAS_OUT" | grep -q "$s" || { echo "缺少方案: $s" >&2; exit 1; }
done

echo "== 3. 全拼 / 双拼 / 混输 / 快速符号 / 纠错 =="
PINYIN_OUT="$("$CLI_BIN" type zheguang_pinyin n i h a o)"
echo "$PINYIN_OUT"
echo "$PINYIN_OUT" | grep -q "你好" || { echo "全拼 nihao 未出 你好" >&2; exit 1; }

SYM_OUT="$("$CLI_BIN" type zheguang_pinyin c h e c k)"
echo "$SYM_OUT"
echo "$SYM_OUT" | grep -q "✓" || { echo "快速打符号 check 未出 ✓" >&2; exit 1; }

MIXED_OUT="$("$CLI_BIN" type zheguang_pinyin n i h a o w i n d o w s)"
echo "$MIXED_OUT"

FLYPY_OUT="$("$CLI_BIN" type zheguang_flypy n i h c)"
echo "$FLYPY_OUT"
echo "$FLYPY_OUT" | grep -q "你好" || { echo "小鹤双拼 nihc 未出 你好" >&2; exit 1; }

ZIRANMA_OUT="$("$CLI_BIN" type zheguang_ziranma n i h k)"
echo "$ZIRANMA_OUT"
echo "$ZIRANMA_OUT" | grep -q "你好" || { echo "自然码双拼 nihk 未出 你好" >&2; exit 1; }

echo "== 4. 标点与统计 =="
"$CLI_BIN" punct ,
"$CLI_BIN" stats

echo "OK: macOS zheguang-cli 冒烟全部通过"
