#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 从万象 LTS gram 生成随包的 2 字键 gram。
set -euo pipefail

usage() {
  echo "用法: $0 <wanxiang-lts-zh-hans.gram> [输出.gram]" >&2
  echo "默认输出: engine-rime/src/main/assets/rime/wanxiang-lts-2char.gram" >&2
}

if [[ $# -lt 1 || $# -gt 2 ]]; then
  usage
  exit 2
fi

src=$1
if [[ ! -f "$src" ]]; then
  echo "找不到输入文件: $src" >&2
  exit 2
fi

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
out=${2:-"$root/engine-rime/src/main/assets/rime/wanxiang-lts-2char.gram"}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

"${CXX:-g++}" -O2 -std=c++17 -o "$tmp/gram" "$root"/dict/gram/*.cc

# dump 的深度参数比目标键长多 1：5 层覆盖到 4 字节（2 个汉字）。
"$tmp/gram" dump "$src" 5 2>"$tmp/dump.log" \
  | "$tmp/gram" prune --max-bytes 4 2>"$tmp/prune.log" \
  | "$tmp/gram" mkg "$tmp/out.gram" 2>"$tmp/mkg.log"

mkdir -p "$(dirname -- "$out")"
install -m 0644 "$tmp/out.gram" "$out"

size=$(stat -c %s "$out")
sha=$(sha256sum "$out" | cut -d' ' -f1)
echo "生成 $out"
echo "  $size 字节, sha256 $sha"
tail -n 1 "$tmp/prune.log" | sed 's/^/  /'
