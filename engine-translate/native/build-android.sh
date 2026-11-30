#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_DIR="$(cd "$HERE/.." && pwd)"
NDK="${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/28.2.13676358}"
CMAKE="${CMAKE:-$HOME/Android/Sdk/cmake/3.22.1/bin/cmake}"
WORK="${WORK:-/tmp/zheguang-slimt-build}"
SLIMT_DIR="${SLIMT_DIR:-$WORK/slimt}"
COMMIT="fdc0f98706b193bf17cb419f2fe08bf1d9913607"
JOBS="${JOBS:-$(nproc)}"

mkdir -p "$WORK"
if [ ! -d "$SLIMT_DIR/.git" ]; then
  git clone --depth 1 https://github.com/DavidVentura/slimt.git "$SLIMT_DIR"
  git -C "$SLIMT_DIR" fetch --depth 1 origin "$COMMIT"
  git -C "$SLIMT_DIR" checkout -q "$COMMIT"
  git -C "$SLIMT_DIR" submodule update --init --recursive --depth 1
fi

for abi in arm64-v8a x86_64; do
  "$CMAKE" -S "$HERE" -B "$WORK/build-$abi" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" \
    -DANDROID_PLATFORM=android-26 \
    -DANDROID_STL=c++_static \
    -DSLIMT_SOURCE_DIR="$SLIMT_DIR"
  "$CMAKE" --build "$WORK/build-$abi" --target zheguang_translate -j "$JOBS"
  OUT_DIR="$MODULE_DIR/src/main/jniLibs/$abi"
  mkdir -p "$OUT_DIR"
  cp "$WORK/build-$abi/libzheguang_translate.so" "$OUT_DIR/libzheguang_translate.so"
  if "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-nm -D --undefined-only "$OUT_DIR/libzheguang_translate.so" | grep -v -e '@LIBC' -e '@LIBDL' -e '@LIBLOG' -e ' __android_log_'; then
    echo "unresolved symbols in $OUT_DIR/libzheguang_translate.so" >&2
    exit 1
  fi
done

ls -lh "$MODULE_DIR"/src/main/jniLibs/*/libzheguang_translate.so
