# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

if(NOT TARGET zg_common)
  cmake_minimum_required(VERSION 3.20)
  cmake_policy(SET CMP0091 NEW)
  set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded")
  project(zheguang_tsf LANGUAGES CXX)

  set(CMAKE_CXX_STANDARD 20)
  set(CMAKE_CXX_STANDARD_REQUIRED ON)
  if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
  endif()

  set(ZG_COMMON_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../common" CACHE PATH "Path to windows/common")
  add_library(zg_common STATIC
    "${ZG_COMMON_DIR}/ipc_protocol.cpp"
    "${ZG_COMMON_DIR}/ipc_win32.cpp"
  )
  target_include_directories(zg_common PUBLIC "${ZG_COMMON_DIR}")
  target_link_libraries(zg_common PUBLIC advapi32 user32 shell32 ole32)
  if(MSVC)
    target_compile_options(zg_common PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
    target_compile_definitions(zg_common PRIVATE
      NOMINMAX
      WIN32_LEAN_AND_MEAN
      _CRT_SECURE_NO_WARNINGS
      UNICODE
      _UNICODE
    )
  endif()
endif()

add_library(ZheGuangTSF SHARED
  dll_main.cpp
  class_factory.cpp
  register.cpp
  ipc_client.cpp
  display_attr.cpp
  lang_bar.cpp
  lang_bar_icon.cpp
  edit_session.cpp
  popup_proxy.cpp
  text_service.cpp
  key_event_sink.cpp
  ZheGuangTSF.def
  ZheGuangTSF.rc
)

if(CMAKE_SIZEOF_VOID_P EQUAL 8)
  set(_zg_tsf_output_name "ZheGuangTSF64")
else()
  set(_zg_tsf_output_name "ZheGuangTSF32")
endif()

set_target_properties(ZheGuangTSF PROPERTIES
  OUTPUT_NAME "${_zg_tsf_output_name}"
  PREFIX ""
  SUFFIX ".dll"
  RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}"
  LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}"
)

target_include_directories(ZheGuangTSF PRIVATE
  "${CMAKE_CURRENT_SOURCE_DIR}"
)

target_link_libraries(ZheGuangTSF PRIVATE
  zg_common
  ole32
  oleaut32
  uuid
  advapi32
  user32
  shell32
  gdi32
)

if(MSVC)
  target_compile_options(ZheGuangTSF PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
  target_compile_definitions(ZheGuangTSF PRIVATE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _CRT_SECURE_NO_WARNINGS
    UNICODE
    _UNICODE
  )
endif()
