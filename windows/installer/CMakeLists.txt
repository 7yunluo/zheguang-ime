# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

if(NOT TARGET ZLIB::ZLIB)
  set(ZLIB_USE_STATIC_LIBS ON)
  find_package(ZLIB REQUIRED)
endif()

set(ZG_WIN_VERSION_NAME "0.2.0-beta.1")
set(ZG_WIN_VERSION_PROPS "${CMAKE_CURRENT_SOURCE_DIR}/../version.properties")
if(EXISTS "${ZG_WIN_VERSION_PROPS}")
  set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${ZG_WIN_VERSION_PROPS}")
  file(STRINGS "${ZG_WIN_VERSION_PROPS}" _zg_ver_lines)
  foreach(_line IN LISTS _zg_ver_lines)
    if(_line MATCHES "^versionName=(.+)$")
      string(STRIP "${CMAKE_MATCH_1}" ZG_WIN_VERSION_NAME)
    endif()
  endforeach()
endif()

add_library(zg_installer_core STATIC
  "${CMAKE_CURRENT_SOURCE_DIR}/archive_codec.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/installer_ops.cpp"
)
target_compile_definitions(zg_installer_core PUBLIC
  ZG_APP_VERSION_WIDE=L"${ZG_WIN_VERSION_NAME}"
)
target_include_directories(zg_installer_core PUBLIC
  "${CMAKE_CURRENT_SOURCE_DIR}"
)
target_link_libraries(zg_installer_core PUBLIC
  ZLIB::ZLIB
  advapi32
  shell32
  ole32
  user32
  shlwapi
)
if(COMMAND zg_apply_msvc_flags)
  zg_apply_msvc_flags(zg_installer_core)
elseif(MSVC)
  target_compile_options(zg_installer_core PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
  target_compile_definitions(zg_installer_core PRIVATE
    NOMINMAX WIN32_LEAN_AND_MEAN _CRT_SECURE_NO_WARNINGS UNICODE _UNICODE
  )
endif()

add_executable(ZheGuangSetupStub WIN32
  "${CMAKE_CURRENT_SOURCE_DIR}/setup_main.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/installer.manifest"
  "${CMAKE_CURRENT_SOURCE_DIR}/ZheGuangInstaller.rc"
)
target_link_libraries(ZheGuangSetupStub PRIVATE
  zg_installer_core
  user32
  gdi32
  d2d1
  dwrite
  dwmapi
  comctl32
  uxtheme
  shcore
  shell32
  ole32
  uuid
  advapi32
)
if(TARGET zg_skin_tokens)
  target_link_libraries(ZheGuangSetupStub PRIVATE zg_skin_tokens)
  target_include_directories(ZheGuangSetupStub PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../common")
  target_compile_definitions(ZheGuangSetupStub PRIVATE ZG_HAS_SKIN_TOKENS=1)
endif()
set_target_properties(ZheGuangSetupStub PROPERTIES
  RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}"
)
if(MSVC)
  target_link_options(ZheGuangSetupStub PRIVATE "/MANIFESTUAC:NO")
endif()
if(COMMAND zg_apply_msvc_flags)
  zg_apply_msvc_flags(ZheGuangSetupStub)
elseif(MSVC)
  target_compile_options(ZheGuangSetupStub PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
  target_compile_definitions(ZheGuangSetupStub PRIVATE
    NOMINMAX WIN32_LEAN_AND_MEAN _CRT_SECURE_NO_WARNINGS UNICODE _UNICODE
  )
endif()

add_executable(Uninstall WIN32
  "${CMAKE_CURRENT_SOURCE_DIR}/uninstall_main.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/installer.manifest"
  "${CMAKE_CURRENT_SOURCE_DIR}/ZheGuangInstaller.rc"
)
target_link_libraries(Uninstall PRIVATE
  zg_installer_core
  user32
  shell32
  ole32
  advapi32
)
set_target_properties(Uninstall PROPERTIES
  RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}"
)
if(MSVC)
  target_link_options(Uninstall PRIVATE "/MANIFESTUAC:NO")
endif()
if(COMMAND zg_apply_msvc_flags)
  zg_apply_msvc_flags(Uninstall)
elseif(MSVC)
  target_compile_options(Uninstall PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
  target_compile_definitions(Uninstall PRIVATE
    NOMINMAX WIN32_LEAN_AND_MEAN _CRT_SECURE_NO_WARNINGS UNICODE _UNICODE
  )
endif()
