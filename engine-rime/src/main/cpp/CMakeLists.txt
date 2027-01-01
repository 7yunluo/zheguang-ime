# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

cmake_minimum_required(VERSION 3.22)
project(zheguang_rime LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(PREBUILT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../engine-native/prebuilt")
set(RIME_LIB_DIR "${PREBUILT_DIR}/${ANDROID_ABI}/lib")

add_library(zheguang_rime SHARED zheguang_rime.cpp user_dict_abi.h)

target_include_directories(zheguang_rime PRIVATE "${PREBUILT_DIR}/include")

target_link_libraries(zheguang_rime PRIVATE
    "-Wl,--start-group"
    "${RIME_LIB_DIR}/librime.a"
    "${RIME_LIB_DIR}/libglog.a"
    "${RIME_LIB_DIR}/libleveldb.a"
    "${RIME_LIB_DIR}/libsnappy.a"
    "${RIME_LIB_DIR}/libmarisa.a"
    "${RIME_LIB_DIR}/libopencc.a"
    "${RIME_LIB_DIR}/libyaml-cpp.a"
    "-Wl,--end-group"
    log
)

target_link_options(zheguang_rime PRIVATE
    "-Wl,--exclude-libs,ALL"
    "-Wl,--gc-sections"
)

# 共享 C++20 排序/记忆核心 JNI 动态库（与桌面端共用 core-native/ 单一真源）
add_subdirectory(
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../core-native/jni"
    "${CMAKE_CURRENT_BINARY_DIR}/core_jni"
)
