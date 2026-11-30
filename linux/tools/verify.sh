#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 桌面端一道门禁：干净构建 + 单元测试 + 候选冒烟。
#
#   ./linux/tools/verify.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD="${VERIFY_BUILD:-/tmp/zheguang-verify}"

echo "==> 干净构建 $BUILD"
rm -rf "$BUILD"
cmake -S "$ROOT" -B "$BUILD" -G Ninja -DCMAKE_BUILD_TYPE=Release >/dev/null
cmake --build "$BUILD"

echo "==> 单元测试"
(cd "$BUILD" && ctest --output-on-failure)

echo "==> 候选冒烟"
SMOKE_HOME="${SMOKE_HOME:-/tmp/zheguang-smoke}" bash "$ROOT/tools/smoke.sh"

echo "==> 插件符号"
# 刚链接完就读符号偶尔会扑空，允许重试一次
symbols="$(nm -D "$BUILD/libzheguang.so" 2>/dev/null || true)"
# 用 here-string 而不是管道：pipefail 下 grep -q 提前退出会让管道判成失败
if ! grep -q fcitx_addon_factory_instance_zheguang <<<"$symbols"; then
  sleep 1
  symbols="$(nm -D "$BUILD/libzheguang.so" 2>/dev/null || true)"
fi
if grep -q fcitx_addon_factory_instance_zheguang <<<"$symbols"; then
  echo "  ok   libzheguang.so 导出了 addon 工厂"
else
  echo "  FAIL libzheguang.so 没有 addon 工厂符号" >&2
  exit 1
fi

echo "全部通过"
