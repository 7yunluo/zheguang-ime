# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

cmake_minimum_required(VERSION 3.20)
project(zheguang_shared_core LANGUAGES CXX)

add_library(zg_shared_core STATIC
  ${CMAKE_CURRENT_SOURCE_DIR}/src/app_scene.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/backspace_demote.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/candidate_gate.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/contextual_regret.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/fuzzy_rules.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/han_variant.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/session_topic_cache.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/shape.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/syllable.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/text.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/user_words.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/src/wordset.cpp
)

target_compile_features(zg_shared_core PUBLIC cxx_std_20)
set_target_properties(zg_shared_core PROPERTIES
  CXX_STANDARD 20
  CXX_STANDARD_REQUIRED ON
  POSITION_INDEPENDENT_CODE ON
)

target_include_directories(zg_shared_core PUBLIC
  "${CMAKE_CURRENT_SOURCE_DIR}/include"
)

if(MSVC)
  target_compile_options(zg_shared_core PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
  target_compile_definitions(zg_shared_core PRIVATE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _CRT_SECURE_NO_WARNINGS
  )
else()
  target_compile_options(zg_shared_core PRIVATE -Wall -Wextra)
endif()

option(ZG_CORE_ENABLE_ZLIB "Enable zlib gzip decompression in zg_shared_core" ON)

if(ZG_CORE_ENABLE_ZLIB)
  target_compile_definitions(zg_shared_core PRIVATE ZG_CORE_HAVE_ZLIB=1)
  if(ANDROID)
    target_link_libraries(zg_shared_core PRIVATE z)
  else()
    find_package(ZLIB REQUIRED)
    target_link_libraries(zg_shared_core PRIVATE ZLIB::ZLIB)
  endif()
endif()
