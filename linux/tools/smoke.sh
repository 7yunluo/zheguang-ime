#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 桌面端冒烟：在临时数据目录里部署 rime 配置包，跑一串按键场景并断言候选。
#
#   ./linux/tools/smoke.sh            用 linux/build 里已有的构建产物
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO="$(dirname "$ROOT")"
BUILD="$ROOT/build"
CLI="$BUILD/zheguang-cli"
HOME_DIR="${SMOKE_HOME:-/tmp/zheguang-smoke}"
export XDG_CONFIG_HOME="$HOME_DIR/config"

fail=0
pass=0

ok() { pass=$((pass + 1)); printf '  ok   %s\n' "$1"; }
bad() { fail=$((fail + 1)); printf '  FAIL %s\n     %s\n' "$1" "$2"; }

# expect_first <用例名> <期望的首选> <方案> <按键...>
expect_first() {
  local name="$1" expected="$2" schema="$3"
  shift 3
  local out
  out="$(ZHEGUANG_HOME="$HOME_DIR" "$CLI" type "$schema" "$@" 2>/dev/null | tail -n +2)"
  local first
  first="$(printf '%s\n' "$out" | grep '^   1\. ' | tail -1 | sed -e 's/^ *1\. //' -e 's/  —  .*//')"
  if [ "$first" = "$expected" ]; then
    ok "$name（首选 $expected）"
  else
    bad "$name" "首选应为 $expected，实际 $first"
  fi
}

# expect_contains <用例名> <期望出现的候选> <方案> <按键...>
expect_contains() {
  local name="$1" expected="$2" schema="$3"
  shift 3
  local out
  out="$(ZHEGUANG_HOME="$HOME_DIR" "$CLI" type "$schema" "$@" 2>/dev/null | tail -n +2)"
  if printf '%s\n' "$out" | grep -q -- "$expected"; then
    ok "$name（出现 $expected）"
  else
    bad "$name" "候选里没找到 $expected"
  fi
}

echo "==> 准备数据目录 $HOME_DIR"
rm -rf "$HOME_DIR"
mkdir -p "$HOME_DIR/shared" "$HOME_DIR/data" "$HOME_DIR/user"
python3 "$ROOT/tools/build_assets.py" --out "$ROOT/build/rime" >/dev/null
cp -a "$ROOT/build/rime/." "$HOME_DIR/shared/"
cp -f "$REPO/core/src/main/resources/han_t2s.tsv.gz" \
      "$REPO/core/src/main/resources/han_s2t.tsv.gz" \
      "$REPO/core/src/main/resources/assoc_zh.tsv.gz" \
      "$REPO/core/src/main/resources/assoc_char.tsv.gz" \
      "$REPO/engine/src/main/resources/rare_chars.tsv.gz" \
      "$REPO/engine/src/main/resources/common_chars.txt" \
      "$REPO/core/src/main/resources/symbol_names.tsv" "$HOME_DIR/data/"

echo "==> 部署"
ZHEGUANG_HOME="$HOME_DIR" "$CLI" deploy >/dev/null 2>&1 || true
[ -d "$HOME_DIR/user/build" ] || { echo "部署失败：$HOME_DIR/user/build 不存在"; exit 1; }

echo "==> 候选场景"
expect_first "全拼 nihao"        "你好"   zheguang_pinyin n i h a o
expect_first "双拼·小鹤 nihc"    "你好"   zheguang_flypy n i h c
expect_contains "全拼 shi 的候选" "是"    zheguang_pinyin s h i
expect_contains "全拼 zhongguo"  "中国"   zheguang_pinyin z h o n g g u o
expect_contains "多键纠错 nihaoo" "你好"  zheguang_pinyin n i h a o o
expect_first "打错 nihso 纠错救回" "你好"  zheguang_pinyin n i h s o
expect_first "顺序纠错 zhognguo 救回" "中国" zheguang_pinyin z h o g n g u o
expect_first "输入可信时原序不动" "中古"  zheguang_pinyin z h o n g g u u
expect_contains "生僻字不串到前面" "你"   zheguang_pinyin n i h a o

echo "==> 智能输入的其它几项"
punct="$(ZHEGUANG_HOME="$HOME_DIR" "$CLI" punct '(' 2>/dev/null | head -2 | tr '\n' ' ')"
if [ "$punct" = "中文标点：（ 成对标点：（） " ]; then
  ok "成对标点自动补全"
else
  bad "成对标点" "$punct"
fi
rare="$(ZHEGUANG_HOME="$HOME_DIR" "$CLI" config rare_chars=true >/dev/null; ZHEGUANG_HOME="$HOME_DIR" "$CLI" type zheguang_pinyin s h i 2>/dev/null | grep -c '(生僻)')"
ZHEGUANG_HOME="$HOME_DIR" "$CLI" config rare_chars=false >/dev/null
if [ "$rare" -gt 0 ]; then
  ok "生僻字候选接在末尾（$rare 条）"
else
  bad "生僻字候选" "一条都没有"
fi

echo "==> 中英混输"
english_off="$(ZHEGUANG_HOME="$HOME_DIR" "$CLI" config mixed_input=false >/dev/null
  ZHEGUANG_HOME="$HOME_DIR" "$CLI" type zheguang_pinyin h e l l o 2>/dev/null | grep -cE '^   [0-9]+\. hello$')"
english_on="$(ZHEGUANG_HOME="$HOME_DIR" "$CLI" config mixed_input=true >/dev/null
  ZHEGUANG_HOME="$HOME_DIR" "$CLI" type zheguang_pinyin h e l l o 2>/dev/null | grep -cE '^   [0-9]+\. hello$')"
if [ "$english_off" -eq 0 ] && [ "$english_on" -gt 0 ]; then
  ok "英文候选跟着开关走（hello）"
else
  bad "中英混输开关" "关掉时 $english_off 条、打开时 $english_on 条"
fi
expect_contains "混词 减CD" "减CD" zheguang_pinyin j i a n c d
latin="$(ZHEGUANG_HOME="$HOME_DIR" "$CLI" type zheguang_pinyin n i h a o 2>/dev/null | tail -n +2 | grep -cE '^   [0-9]+\. [a-zA-Z]+$')"
if [ "$latin" -eq 0 ]; then
  ok "合法拼音里不掺纯英文候选"
else
  bad "纯英文候选" "nihao 里混进 $latin 条"
fi

echo "==> 上屏"
out="$(ZHEGUANG_HOME="$HOME_DIR" "$CLI" type zheguang_pinyin n i h a o sel0 2>/dev/null)"
if printf '%s\n' "$out" | grep -q '上屏 "你好"'; then
  ok "选首选上屏 你好"
else
  bad "选首选上屏" "$(printf '%s\n' "$out" | tail -3 | tr '\n' ' ')"
fi

echo "==> 常用字词参与整句"
mkdir -p "$HOME_DIR/data/userdict"
cat > "$HOME_DIR/data/userdict/learned.txt" <<'EOF'
不对	bu dui	204
部队	bu dui	2
喵	miao	134
秒	miao	71
妙	miao	6
李织烟	li zhi yan	5
EOF
expect_first "小鹤双拼 budvmn 口癖组句" "不对喵" zheguang_flypy b u d v m n
expect_first "小鹤双拼 buuimn 口癖组句" "不是喵" zheguang_flypy b u u i m n
expect_first "全拼 bushimiao 口癖组句"  "不是喵" zheguang_pinyin b u s h i m i a o
expect_first "全拼 yimiao 常用词不盖掉" "疫苗"   zheguang_pinyin y i m i a o
expect_first "全拼长句参组 我不认识李织烟" "我不认识李织烟" zheguang_pinyin w o b u r e n s h i l i z h i y a n

printf '\n通过 %d，失败 %d\n' "$pass" "$fail"
[ "$fail" -eq 0 ]
