# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

cmake_minimum_required(VERSION 3.18)
project(zheguang_translate CXX C)

set(SLIMT_SOURCE_DIR "" CACHE PATH "slimt source checkout")

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# -ffp-contract=off 保证 ARM 与 x86 数值路径一致；隐藏符号并用 gc-sections 裁剪未用代码。
set(COMMON_FLAGS "-fdebug-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=. -ffile-prefix-map=${SLIMT_SOURCE_DIR}=slimt -Wno-builtin-macro-redefined -ffunction-sections -fdata-sections -fvisibility=hidden -g0 -ffp-contract=off")
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} ${COMMON_FLAGS}")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} ${COMMON_FLAGS} -fvisibility-inlines-hidden -Wno-unused-command-line-argument -Wno-nan-infinity-disabled")
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,--gc-sections -Wl,--strip-all -Wl,--exclude-libs,ALL")
if(CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
  set(USE_NEON ON CACHE BOOL "" FORCE)
elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
  set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -march=x86-64-v2")
  set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -march=x86-64-v2")
endif()

set(WITH_TESTS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(BUILD_STATIC ON CACHE BOOL "" FORCE)
set(BUILD_PYTHON OFF CACHE BOOL "" FORCE)
set(BUILD_JNI OFF CACHE BOOL "" FORCE)
set(USE_BUILTIN_SENTENCEPIECE ON CACHE BOOL "" FORCE)
set(SPM_ENABLE_SHARED OFF CACHE BOOL "" FORCE)
set(SPM_ENABLE_TCMALLOC OFF CACHE BOOL "" FORCE)
include_directories(${SLIMT_SOURCE_DIR} ${CMAKE_BINARY_DIR}/slimt)
add_subdirectory(${SLIMT_SOURCE_DIR} slimt EXCLUDE_FROM_ALL)

add_library(zheguang_translate SHARED zheguang_translate.cc)
target_link_libraries(zheguang_translate PRIVATE slimt-static)
if(ANDROID)
  target_link_libraries(zheguang_translate PRIVATE log)
endif()
