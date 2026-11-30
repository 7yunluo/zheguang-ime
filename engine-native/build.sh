#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 构建 librime 及依赖的 Android 静态库。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
NDK="${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/28.2.13676358}"
CMAKE="${CMAKE:-$HOME/Android/Sdk/cmake/3.22.1/bin/cmake}"
LIBRIME_VERSION="${LIBRIME_VERSION:-1.17.0}"
BOOST_VERSION="${BOOST_VERSION:-1.92.0}"
SNAPPY_VERSION="${SNAPPY_VERSION:-1.2.2}"
OCTAGRAM_PLUGIN="${OCTAGRAM_PLUGIN:-librime-octagram}"
PREDICT_PLUGIN="${PREDICT_PLUGIN:-librime-predict}"
JOBS="${JOBS:-$(nproc)}"

SRC="$ROOT/build/src"
OUT="$ROOT/build/out"
PREFIX="$ROOT/build/prefix"
STAGE="$ROOT/prebuilt"

ABIS=("$@")
if [ ${#ABIS[@]} -eq 0 ]; then
  ABIS=(arm64-v8a x86_64)
fi

export PATH="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"

fetch_sources() {
  mkdir -p "$SRC"
  if [ ! -d "$SRC/librime" ]; then
    git clone --depth 1 --branch "$LIBRIME_VERSION" \
      --recurse-submodules --shallow-submodules \
      https://github.com/rime/librime.git "$SRC/librime"
  fi
  # 语法模型插件，由 librime 的 plugins/ 目录在编译期并入
  if [ ! -d "$SRC/librime/plugins/$OCTAGRAM_PLUGIN" ]; then
    git clone --depth 1 \
      "https://github.com/lotem/$OCTAGRAM_PLUGIN.git" \
      "$SRC/librime/plugins/$OCTAGRAM_PLUGIN"
  fi
  # 联想（下一词预测）插件
  if [ ! -d "$SRC/librime/plugins/$PREDICT_PLUGIN" ]; then
    git clone --depth 1 \
      "https://github.com/rime/$PREDICT_PLUGIN.git" \
      "$SRC/librime/plugins/$PREDICT_PLUGIN"
  fi
  # leveldb 的块压缩后端，userdb 的 .ldb 靠它压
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

common_flags() {
  echo "-DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake" \
    "-DANDROID_PLATFORM=android-26" \
    "-DANDROID_STL=c++_static" \
    "-DCMAKE_BUILD_TYPE=Release" \
    "-DCMAKE_INSTALL_PREFIX=$1" \
    "-DCMAKE_FIND_ROOT_PATH_MODE_LIBRARY=BOTH" \
    "-DCMAKE_FIND_ROOT_PATH_MODE_INCLUDE=BOTH"
}

build_dep() {
  local abi="$1" name="$2" source="$3"
  shift 3
  local prefix="$PREFIX/$abi"
  local build="$OUT/$name-$abi"
  local lib_name="$name"
  case "$name" in
    yaml-cpp) lib_name="yaml-cpp" ;;
  esac
  if [ -f "$prefix/lib/lib$lib_name.a" ]; then
    return
  fi
  "$CMAKE" -S "$source" -B "$build" -G Ninja \
    $(common_flags "$prefix") \
    -DANDROID_ABI="$abi" \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    "$@"
  "$CMAKE" --build "$build" --target install -j "$JOBS"
}

build_for_abi() {
  local abi="$1"
  local prefix="$PREFIX/$abi"
  local boost="$OUT/boost-include"
  rm -rf "$prefix"
  mkdir -p "$prefix" "$STAGE/$abi/lib"

  echo "== $abi: glog =="
  build_dep "$abi" glog "$SRC/librime/deps/glog" \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_TESTING=OFF -DWITH_GFLAGS=OFF -DWITH_UNWIND=OFF

  echo "== $abi: yaml-cpp =="
  build_dep "$abi" yaml-cpp "$SRC/librime/deps/yaml-cpp" \
    -DBUILD_SHARED_LIBS=OFF -DYAML_CPP_BUILD_TESTS=OFF -DYAML_CPP_BUILD_TOOLS=OFF -DYAML_CPP_BUILD_CONTRIB=OFF

  echo "== $abi: snappy =="
  build_dep "$abi" snappy "$SRC/snappy" \
    -DBUILD_SHARED_LIBS=OFF -DSNAPPY_BUILD_TESTS=OFF -DSNAPPY_BUILD_BENCHMARKS=OFF

  echo "== $abi: leveldb =="
  # 打开 leveldb 的 snappy 块压缩
  build_dep "$abi" leveldb "$SRC/librime/deps/leveldb" \
    -DBUILD_SHARED_LIBS=OFF -DLEVELDB_BUILD_TESTS=OFF -DLEVELDB_BUILD_BENCHMARKS=OFF \
    -DHAVE_SNAPPY=ON -DCMAKE_CXX_FLAGS="-I$prefix/include" \
    -DCMAKE_EXE_LINKER_FLAGS="-L$prefix/lib"

  echo "== $abi: marisa =="
  build_dep "$abi" marisa "$SRC/librime/deps/marisa-trie" \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_TESTING=OFF -DENABLE_TOOLS=OFF

  echo "== $abi: opencc =="
  build_dep "$abi" opencc "$SRC/librime/deps/opencc" \
    -DBUILD_SHARED_LIBS=OFF -DENABLE_GTEST=OFF -DENABLE_BENCHMARK=OFF \
    -DUSE_SYSTEM_MARISA=ON -DLIBMARISA="$prefix/lib/libmarisa.a" \
    -DCMAKE_PREFIX_PATH="$prefix" -DCMAKE_CXX_FLAGS="-I$prefix/include" \
    -DCMAKE_EXE_LINKER_FLAGS="-L$prefix/lib"

  echo "== $abi: librime =="
  "$CMAKE" -S "$SRC/librime" -B "$OUT/rime-$abi" -G Ninja \
    $(common_flags "$prefix") \
    -DANDROID_ABI="$abi" \
    -DCMAKE_PREFIX_PATH="$prefix" \
    -DBoost_INCLUDE_DIR="$boost" \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_STATIC=ON -DBUILD_TEST=OFF \
    -DBUILD_MERGED_PLUGINS=ON -DBUILD_TOOLS=OFF \
    -DENABLE_LOGGING=ON -DENABLE_THREADING=ON \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON
  "$CMAKE" --build "$OUT/rime-$abi" --target install -j "$JOBS"

  local libs=(librime libglog libleveldb libmarisa libopencc libyaml-cpp libsnappy)
  local lib
  for lib in "${libs[@]}"; do
    cp "$prefix/lib/$lib.a" "$STAGE/$abi/lib/$lib.a"
    llvm-strip --strip-debug "$STAGE/$abi/lib/$lib.a"
  done
  mkdir -p "$STAGE/include"
  cp "$prefix/include/rime_api.h" "$STAGE/include/"
  cp "$prefix/include/rime_api_deprecated.h" "$STAGE/include/"
  cp "$prefix/include/rime_api_stdbool.h" "$STAGE/include/"
  cp "$prefix/include/rime_levers_api.h" "$STAGE/include/"
  echo "== $abi done =="
  du -sh "$STAGE/$abi"
}

# 把自己的补丁打到 librime 源码上；已在工作树里的补丁会被 git apply 跳过
apply_patches() {
  local dir="$ROOT/patches"
  [ -d "$dir" ] || return 0
  local patch
  for patch in "$dir"/*.patch; do
    [ -f "$patch" ] || continue
    if git -C "$SRC/librime" apply --check "$patch" 2>/dev/null; then
      echo "== patch $(basename "$patch")"
      git -C "$SRC/librime" apply "$patch"
    fi
  done
}

fetch_sources
apply_patches
prepare_boost_headers
for abi in "${ABIS[@]}"; do
  build_for_abi "$abi"
done
