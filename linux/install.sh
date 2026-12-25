#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 安装（或更新）晢珖 Linux 端：构建插件、铺 rime 配置包与数据表、部署、登记输入法。
#
#   ./install.sh              装到系统目录（需要 sudo，fcitx5 全局可用）
#   ./install.sh --user       只装到用户目录（.so 放 ~/.local/lib/fcitx5，需手动设 LD_LIBRARY_PATH）
#   ./install.sh --no-build   用已有构建产物，跳过 cmake
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(dirname "$ROOT")"
DATA_HOME="${ZHEGUANG_HOME:-${XDG_DATA_HOME:-$HOME/.local/share}/zheguang}"
MODE=system
BUILD=1
WITH_SYNC=1

for arg in "$@"; do
  case "$arg" in
    --user) MODE=user ;;
    --no-build) BUILD=0 ;;
    --no-sync) WITH_SYNC=0 ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    *) echo "未知参数：$arg" >&2; exit 2 ;;
  esac
done

need() {
  command -v "$1" >/dev/null 2>&1 || { echo "缺少依赖：$1" >&2; exit 1; }
}
need cmake
need python3
need pkg-config
pkg-config --exists rime || { echo "缺少 librime 开发文件（rime.pc）" >&2; exit 1; }
pkg-config --exists Fcitx5Core || { echo "缺少 fcitx5 开发文件（Fcitx5Core.pc）" >&2; exit 1; }

if [ "$BUILD" = 1 ]; then
  echo "==> 构建插件与命令行"
  cmake -S "$ROOT" -B "$ROOT/build" -G Ninja -DCMAKE_BUILD_TYPE=Release >/dev/null
  cmake --build "$ROOT/build"
fi

echo "==> 生成 rime 配置包"
python3 "$ROOT/tools/build_assets.py" --out "$ROOT/build/rime" >/dev/null

echo "==> 铺资源到 $DATA_HOME"
mkdir -p "$DATA_HOME/shared" "$DATA_HOME/data" "$DATA_HOME/user"
cp -a "$ROOT/build/rime/." "$DATA_HOME/shared/"
cp -a "$ROOT/build/runtime/." "$DATA_HOME/shared/rerank/"

# 应用层数据表：繁简、生僻字、常用字、符号名与静态搭配表
for item in \
  "core/src/main/resources/han_t2s.tsv.gz" \
  "core/src/main/resources/han_s2t.tsv.gz" \
  "engine/src/main/resources/rare_chars.tsv.gz" \
  "engine/src/main/resources/common_chars.txt" \
  "core/src/main/resources/symbol_names.tsv" \
  "core/src/main/resources/assoc_zh.tsv.gz" \
  "core/src/main/resources/assoc_char.tsv.gz"; do
  cp -f "$REPO/$item" "$DATA_HOME/data/"
done

echo "==> 部署 rime"
"$ROOT/build/zheguang-cli" deploy >/dev/null || echo "（部署未完成，稍后可跑 zheguang-cli deploy）"

if [ "$WITH_SYNC" = 1 ]; then
  if command -v cargo >/dev/null 2>&1 && [ -f "$REPO/desktop-sync-rs/Cargo.toml" ]; then
    echo "==> 构建词库同步命令行（Rust）"
    cargo build --release --manifest-path "$REPO/desktop-sync-rs/Cargo.toml"
    if [ "$MODE" = system ]; then
      sudo rm -rf /usr/local/lib/zheguang-sync /usr/local/bin/zheguang-sync
      sudo install -Dm755 "$REPO/desktop-sync-rs/target/release/zheguang-sync" /usr/local/bin/zheguang-sync
    else
      mkdir -p "$HOME/.local/bin"
      rm -rf "$HOME/.local/lib/zheguang-sync" "$HOME/.local/bin/zheguang-sync"
      install -Dm755 "$REPO/desktop-sync-rs/target/release/zheguang-sync" "$HOME/.local/bin/zheguang-sync"
    fi
    echo "    词库同步：zheguang-sync config mode=cloud cloud_url=https://<同步服务地址> cloud_user=<账号> cloud_password=<密码>"
  else
    echo "==> 跳过词库同步命令行（缺 cargo 或 desktop-sync-rs）"
  fi
fi

ICON_SIZES=(16 22 24 32 48 64 128 256)

install_fcitx_icons() {
  local icon_root="$1"
  local use_sudo="$2"
  for sz in "${ICON_SIZES[@]}"; do
    local dir="$icon_root/${sz}x${sz}/apps"
    local src="$ROOT/gui/icons/${sz}.png"
    local target="$dir/org.fcitx.Fcitx5.fcitx-zheguang.png"
    local link="$dir/fcitx-zheguang.png"
    if [ "$use_sudo" = 1 ]; then
      sudo install -Dm644 "$src" "$target"
      sudo ln -sf org.fcitx.Fcitx5.fcitx-zheguang.png "$link"
    else
      install -Dm644 "$src" "$target"
      ln -sf org.fcitx.Fcitx5.fcitx-zheguang.png "$link"
    fi
  done
  if [ "$use_sudo" = 1 ]; then
    sudo gtk-update-icon-cache -f -t "$icon_root" >/dev/null 2>&1 || true
  else
    gtk-update-icon-cache -f -t "$icon_root" >/dev/null 2>&1 || true
  fi
}

install_settings_icons() {
  local icon_root="$1"
  local use_sudo="$2"
  local old_svg="$icon_root/scalable/apps/dev.yunluo.zheguang.Settings.svg"
  if [ "$use_sudo" = 1 ]; then
    sudo rm -f "$old_svg"
  else
    rm -f "$old_svg"
  fi
  for sz in "${ICON_SIZES[@]}"; do
    local dir="$icon_root/${sz}x${sz}/apps"
    local src="$ROOT/gui/icons/${sz}.png"
    local dest="$dir/dev.yunluo.zheguang.Settings.png"
    if [ "$use_sudo" = 1 ]; then
      sudo install -Dm644 "$src" "$dest"
    else
      install -Dm644 "$src" "$dest"
    fi
  done
  if [ "$use_sudo" = 1 ]; then
    sudo gtk-update-icon-cache -f -t "$icon_root" >/dev/null 2>&1 || true
  else
    gtk-update-icon-cache -f -t "$icon_root" >/dev/null 2>&1 || true
  fi
}

echo "==> 安装状态栏图标"
if [ "$MODE" = system ]; then
  install_fcitx_icons /usr/share/icons/hicolor 1
else
  install_fcitx_icons "$HOME/.local/share/icons/hicolor" 0
fi

echo "==> 构建并安装设置界面（Rust + Slint）"
if command -v cargo >/dev/null 2>&1 && [ -f "$REPO/desktop-settings-rs/Cargo.toml" ]; then
  if [ "$BUILD" = 1 ] || [ ! -x "$REPO/desktop-settings-rs/target/release/zheguang-settings" ]; then
    cargo build --release --manifest-path "$REPO/desktop-settings-rs/Cargo.toml"
  fi
  SETTINGS_BIN="$REPO/desktop-settings-rs/target/release/zheguang-settings"
  if [ "$MODE" = system ]; then
    sudo install -Dm755 "$SETTINGS_BIN" /usr/local/bin/zheguang-settings
    sudo install -Dm644 "$ROOT/gui/dev.yunluo.zheguang.Settings.desktop" \
      /usr/share/applications/dev.yunluo.zheguang.Settings.desktop
    install_settings_icons /usr/share/icons/hicolor 1
  else
    mkdir -p "$HOME/.local/bin" "$HOME/.local/share/applications"
    install -Dm755 "$SETTINGS_BIN" "$HOME/.local/bin/zheguang-settings"
    install -m644 "$ROOT/gui/dev.yunluo.zheguang.Settings.desktop" \
      "$HOME/.local/share/applications/dev.yunluo.zheguang.Settings.desktop"
    install_settings_icons "$HOME/.local/share/icons/hicolor" 0
  fi
else
  echo "    跳过设置界面（缺 cargo 或 desktop-settings-rs）" >&2
fi

if [ "$MODE" = system ]; then
  LIBDIR="$(pkg-config --variable=libdir Fcitx5Core)"
  DATADIR="/usr/share/fcitx5"
  echo "==> 安装插件到 $LIBDIR/fcitx5 与 $DATADIR"
  sudo install -Dm755 "$ROOT/build/libzheguang.so" "$LIBDIR/fcitx5/libzheguang.so"
  sudo install -Dm644 "$ROOT/build/zheguang.conf" "$DATADIR/addon/zheguang.conf"
  sudo install -Dm644 "$ROOT/config/zheguang-im.conf" "$DATADIR/inputmethod/zheguang.conf"
  sudo install -Dm755 "$ROOT/build/zheguang-cli" "/usr/local/bin/zheguang-cli"
else
  # fcitx5 只在自己编译期定的目录里找 addon 库，用户目录要靠 FCITX_ADDON_DIRS 指过去
  USER_LIB="$HOME/.local/lib/fcitx5"
  echo "==> 安装插件到 $USER_LIB 与用户数据目录"
  mkdir -p "$USER_LIB" "$HOME/.local/share/fcitx5/addon" "$HOME/.local/share/fcitx5/inputmethod" "$HOME/.local/bin"
  install -m755 "$ROOT/build/libzheguang.so" "$USER_LIB/libzheguang.so"
  install -m644 "$ROOT/build/zheguang.conf" "$HOME/.local/share/fcitx5/addon/zheguang.conf"
  install -m644 "$ROOT/config/zheguang-im.conf" "$HOME/.local/share/fcitx5/inputmethod/zheguang.conf"
  install -m755 "$ROOT/build/zheguang-cli" "$HOME/.local/bin/zheguang-cli"
  mkdir -p "$HOME/.config/environment.d"
  cat > "$HOME/.config/environment.d/90-zheguang.conf" <<EOF
FCITX_ADDON_DIRS=$USER_LIB
EOF
  echo "    已写 ~/.config/environment.d/90-zheguang.conf（FCITX_ADDON_DIRS），重新登录后生效"
  echo "    如果插件还是加载不起来（日志里 Could not locate library libzheguang.so），改用系统安装：./install.sh"
fi

echo "==> 让出 Shift 单击（交给晢珖切中英）"
python3 "$ROOT/tools/relax_alt_trigger.py"

cat <<EOF

装好了。接下来：
  1. 重启 fcitx5：fcitx5 -r -d （或退出后重新登录）
  2. 打开 fcitx5 配置 → 输入法 → 添加「晢珖」
     设置都在「晢珖设置」（应用菜单里搜，或者跑 zheguang-settings）
  3. 命令行自检：zheguang-cli doctor
  4. 词库同步：zheguang-sync config mode=cloud cloud_url=https://<同步服务地址> cloud_user=<账号> cloud_password=<密码>
               zheguang-sync sync            （见 desktop-sync/README.md）
EOF
