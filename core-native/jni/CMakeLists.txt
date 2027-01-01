# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

cmake_minimum_required(VERSION 3.20)
project(zheguang_core_jni LANGUAGES CXX)

if(NOT TARGET zg_shared_core)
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
  if(MSVC)
    target_compile_options(zheguang_core_jni PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
  else()
    target_compile_options(zheguang_core_jni PRIVATE
      -Wall -Wextra -fvisibility=hidden -fvisibility-inlines-hidden
    )
  endif()
endif()
