#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 静态编译 macOS 端 librime（含 librime-octagram）及其全部依赖。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MAC_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$MAC_ROOT/.." && pwd)"

LIBRIME_VERSION="${LIBRIME_VERSION:-1.17.0}"
BOOST_VERSION="${BOOST_VERSION:-1.92.0}"
SNAPPY_VERSION="${SNAPPY_VERSION:-1.2.2}"
OCTAGRAM_PLUGIN="${OCTAGRAM_PLUGIN:-librime-octagram}"
MACOSX_DEPLOYMENT_TARGET="${MACOSX_DEPLOYMENT_TARGET:-13.0}"
export MACOSX_DEPLOYMENT_TARGET

if command -v sysctl >/dev/null 2>&1; then
  JOBS="${JOBS:-$(sysctl -n hw.ncpu)}"
else
  JOBS="${JOBS:-4}"
fi

ARCH="${1:-$(uname -m)}"
case "$ARCH" in
  aarch64) ARCH="arm64" ;;
  arm64|x86_64|universal) ;;
  *)
    echo "不支持的 macOS 架构: $ARCH（支持 arm64 / x86_64 / universal）" >&2
    exit 1
    ;;
esac

SRC="$MAC_ROOT/build/src"
OUT="$MAC_ROOT/build/deps-work"
DEPS="$MAC_ROOT/deps"

fetch_sources() {
  mkdir -p "$SRC"

  # 复用本地 engine-native 已有源码镜像（只读拷贝，不污染 Android 构建树）
  local android_src="$REPO_ROOT/engine-native/build/src"
  if [ ! -d "$SRC/librime" ] && [ -d "$android_src/librime" ]; then
    echo "== 复用 engine-native/build/src/librime =="
    cp -a "$android_src/librime" "$SRC/librime"
  fi
  if [ ! -d "$SRC/snappy" ] && [ -d "$android_src/snappy" ]; then
    echo "== 复用 engine-native/build/src/snappy =="
    cp -a "$android_src/snappy" "$SRC/snappy"
  fi
  if [ ! -d "$SRC/boost-$BOOST_VERSION" ] && [ -d "$android_src/boost-$BOOST_VERSION" ]; then
    echo "== 复用 engine-native/build/src/boost-$BOOST_VERSION =="
    cp -a "$android_src/boost-$BOOST_VERSION" "$SRC/boost-$BOOST_VERSION"
  fi

  if [ ! -d "$SRC/librime" ]; then
    git clone --depth 1 --branch "$LIBRIME_VERSION" \
      --recurse-submodules --shallow-submodules \
      https://github.com/rime/librime.git "$SRC/librime"
  fi
  if [ ! -d "$SRC/librime/plugins/$OCTAGRAM_PLUGIN" ]; then
    git clone --depth 1 \
      "https://github.com/lotem/$OCTAGRAM_PLUGIN.git" \
      "$SRC/librime/plugins/$OCTAGRAM_PLUGIN"
  fi
  if [ ! -d "$SRC/snappy" ]; then
    git clone --depth 1 --branch "$SNAPPY_VERSION" \
      https://github.com/google/snappy.git "$SRC/snappy"
  fi
  if [ ! -d "$SRC/boost-$BOOST_VERSION" ]; then
    local archive="$SRC/boost-$BOOST_VERSION-cmake.tar.xz"
    if [ ! -f "$archive" ]; then
      curl -L --fail -o "$archive" \
        "https://github.com/boostorg/boost/releases/download/boost-$BOOST_VERSION/boost-$BOOST_VERSION-cmake.tar.xz"
    fi
    tar -xf "$archive" -C "$SRC"
  fi
}

apply_patches() {
  local patch_dir="$REPO_ROOT/engine-native/patches"
  [ -d "$patch_dir" ] || return 0
  local patch
  for patch in "$patch_dir"/*.patch; do
    [ -f "$patch" ] || continue
    if git -C "$SRC/librime" apply --check "$patch" 2>/dev/null; then
      echo "== 应用补丁 $(basename "$patch") =="
      git -C "$SRC/librime" apply "$patch"
    fi
  done
}

prepare_boost_headers() {
  local dest="$OUT/boost-include"
  local stamp="$dest/.complete"
  if [ -f "$stamp" ]; then
    return
  fi
  rm -rf "$dest"
  mkdir -p "$dest"
  local inc
  for inc in "$SRC/boost-$BOOST_VERSION"/libs/*/include; do
    if [ -d "$inc" ]; then
      cp -a "$inc/." "$dest/"
    fi
  done
  touch "$stamp"
}

cmake_generator_args() {
  if command -v ninja >/dev/null 2>&1; then
    echo "-G Ninja"
  fi
}

build_dep() {
  local arch="$1" name="$2" source="$3"
  shift 3
  local prefix="$DEPS/$arch"
  local build="$OUT/$name-$arch"
  local lib_name="$name"
  if [ -f "$prefix/lib/lib$lib_name.a" ]; then
    return
  fi
  # shellcheck disable=SC2046
  cmake -S "$source" -B "$build" $(cmake_generator_args) \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_OSX_ARCHITECTURES="$arch" \
    -DCMAKE_OSX_DEPLOYMENT_TARGET="$MACOSX_DEPLOYMENT_TARGET" \
    -DCMAKE_INSTALL_PREFIX="$prefix" \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    "$@"
  cmake --build "$build" --target install -j "$JOBS"
}

build_for_arch() {
  local arch="$1"
  local prefix="$DEPS/$arch"
  local boost="$OUT/boost-include"
  mkdir -p "$prefix/include" "$prefix/lib"

  echo "== macOS ($arch): glog =="
  build_dep "$arch" glog "$SRC/librime/deps/glog" \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_TESTING=OFF -DWITH_GFLAGS=OFF -DWITH_UNWIND=OFF

  echo "== macOS ($arch): yaml-cpp =="
  build_dep "$arch" yaml-cpp "$SRC/librime/deps/yaml-cpp" \
    -DBUILD_SHARED_LIBS=OFF -DYAML_CPP_BUILD_TESTS=OFF -DYAML_CPP_BUILD_TOOLS=OFF -DYAML_CPP_BUILD_CONTRIB=OFF

  echo "== macOS ($arch): snappy =="
  build_dep "$arch" snappy "$SRC/snappy" \
    -DBUILD_SHARED_LIBS=OFF -DSNAPPY_BUILD_TESTS=OFF -DSNAPPY_BUILD_BENCHMARKS=OFF

  echo "== macOS ($arch): leveldb =="
  build_dep "$arch" leveldb "$SRC/librime/deps/leveldb" \
    -DBUILD_SHARED_LIBS=OFF -DLEVELDB_BUILD_TESTS=OFF -DLEVELDB_BUILD_BENCHMARKS=OFF \
    -DHAVE_SNAPPY=ON -DCMAKE_CXX_FLAGS="-I$prefix/include" \
    -DCMAKE_EXE_LINKER_FLAGS="-L$prefix/lib"

  echo "== macOS ($arch): marisa =="
  build_dep "$arch" marisa "$SRC/librime/deps/marisa-trie" \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_TESTING=OFF -DENABLE_TOOLS=OFF

  echo "== macOS ($arch): opencc =="
  local py3
  py3="$(command -v python3 || true)"
  build_dep "$arch" opencc "$SRC/librime/deps/opencc" \
    -DBUILD_SHARED_LIBS=OFF -DENABLE_GTEST=OFF -DENABLE_BENCHMARK=OFF \
    -DUSE_SYSTEM_MARISA=ON -DLIBMARISA="$prefix/lib/libmarisa.a" \
    ${py3:+-DPYTHON_EXECUTABLE="$py3"} \
    -DCMAKE_PREFIX_PATH="$prefix" -DCMAKE_CXX_FLAGS="-I$prefix/include" \
    -DCMAKE_EXE_LINKER_FLAGS="-L$prefix/lib"

  echo "== macOS ($arch): librime =="
  if [ ! -f "$prefix/lib/librime.a" ]; then
    # shellcheck disable=SC2046
    cmake -S "$SRC/librime" -B "$OUT/rime-$arch" $(cmake_generator_args) \
      -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_OSX_ARCHITECTURES="$arch" \
      -DCMAKE_OSX_DEPLOYMENT_TARGET="$MACOSX_DEPLOYMENT_TARGET" \
      -DCMAKE_INSTALL_PREFIX="$prefix" \
      -DCMAKE_PREFIX_PATH="$prefix" \
      -DBoost_INCLUDE_DIR="$boost" \
      -DBUILD_SHARED_LIBS=OFF -DBUILD_STATIC=ON -DBUILD_TEST=OFF \
      -DBUILD_MERGED_PLUGINS=ON -DBUILD_TOOLS=OFF \
      -DENABLE_LOGGING=ON -DENABLE_THREADING=ON \
      -DCMAKE_POSITION_INDEPENDENT_CODE=ON
    cmake --build "$OUT/rime-$arch" --target install -j "$JOBS"
  fi
  echo "== macOS ($arch) 静态依赖构建完成: $prefix =="
}

merge_universal() {
  local dst="$DEPS/universal"
  rm -rf "$dst"
  mkdir -p "$dst/lib" "$dst/include"
  cp -a "$DEPS/arm64/include/." "$dst/include/"
  local lib
  for lib in "$DEPS/arm64/lib"/*.a; do
    [ -f "$lib" ] || continue
    local base
    base="$(basename "$lib")"
    if [ -f "$DEPS/x86_64/lib/$base" ]; then
      lipo -create "$DEPS/arm64/lib/$base" "$DEPS/x86_64/lib/$base" -output "$dst/lib/$base"
    else
      cp -a "$lib" "$dst/lib/$base"
    fi
  done
  echo "== Universal 依赖合并完成: $dst =="
}

fetch_sources
apply_patches
prepare_boost_headers

if [ "$ARCH" = "universal" ]; then
  build_for_arch arm64
  build_for_arch x86_64
  merge_universal
else
  build_for_arch "$ARCH"
fi
