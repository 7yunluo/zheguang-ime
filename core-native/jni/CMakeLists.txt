# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

cmake_minimum_required(VERSION 3.20)
project(zheguang_core_jni LANGUAGES CXX)

if(NOT TARGET zg_shared_core)
  if(NOT ANDROID AND NOT DEFINED ZG_CORE_ENABLE_ZLIB)
    # 宿主 JVM 单测侧通过 Kotlin GZIPInputStream 解压资源再喂给 loadFromBuffers，不依赖宿主 zlib
    set(ZG_CORE_ENABLE_ZLIB OFF CACHE BOOL "Disable zlib for host JVM JNI build")
  endif()
  add_subdirectory("${CMAKE_CURRENT_SOURCE_DIR}/.." "${CMAKE_CURRENT_BINARY_DIR}/core_native")
endif()

add_library(zheguang_core_jni SHARED
  "${CMAKE_CURRENT_SOURCE_DIR}/zheguang_core_jni.cpp"
)

target_compile_features(zheguang_core_jni PRIVATE cxx_std_20)
set_target_properties(zheguang_core_jni PROPERTIES
  CXX_STANDARD 20
  CXX_STANDARD_REQUIRED ON
  POSITION_INDEPENDENT_CODE ON
)

target_link_libraries(zheguang_core_jni PRIVATE zg_shared_core)

if(ANDROID)
  target_link_libraries(zheguang_core_jni PRIVATE log z)
  target_compile_options(zheguang_core_jni PRIVATE
    -Wall -Wextra -fvisibility=hidden -fvisibility-inlines-hidden
    -ffunction-sections -fdata-sections
  )
  target_link_options(zheguang_core_jni PRIVATE
    "-Wl,--exclude-libs,ALL"
    "-Wl,--gc-sections"
  )
else()
  find_package(JNI REQUIRED)
  target_include_directories(zheguang_core_jni PRIVATE ${JNI_INCLUDE_DIRS})
  # 统一单配置与多配置生成器（Visual Studio / Xcode）输出位置到 build 目录根，供 Gradle 定位
  set_target_properties(zheguang_core_jni PROPERTIES
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}"
    RUNTIME_OUTPUT_DIRECTORY_DEBUG "${CMAKE_CURRENT_BINARY_DIR}"
    RUNTIME_OUTPUT_DIRECTORY_RELEASE "${CMAKE_CURRENT_BINARY_DIR}"
    RUNTIME_OUTPUT_DIRECTORY_RELWITHDEBINFO "${CMAKE_CURRENT_BINARY_DIR}"
    RUNTIME_OUTPUT_DIRECTORY_MINSIZEREL "${CMAKE_CURRENT_BINARY_DIR}"
    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}"
    LIBRARY_OUTPUT_DIRECTORY_DEBUG "${CMAKE_CURRENT_BINARY_DIR}"
    LIBRARY_OUTPUT_DIRECTORY_RELEASE "${CMAKE_CURRENT_BINARY_DIR}"
    LIBRARY_OUTPUT_DIRECTORY_RELWITHDEBINFO "${CMAKE_CURRENT_BINARY_DIR}"
    LIBRARY_OUTPUT_DIRECTORY_MINSIZEREL "${CMAKE_CURRENT_BINARY_DIR}"
  )
  if(MSVC)
    target_compile_options(zheguang_core_jni PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
    target_compile_definitions(zheguang_core_jni PRIVATE
      NOMINMAX
      WIN32_LEAN_AND_MEAN
      _CRT_SECURE_NO_WARNINGS
    )
  else()
    target_compile_options(zheguang_core_jni PRIVATE
      -Wall -Wextra -fvisibility=hidden -fvisibility-inlines-hidden
    )
  endif()
endif()
