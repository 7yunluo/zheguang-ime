# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

cmake_minimum_required(VERSION 3.20)
cmake_policy(SET CMP0091 NEW)

set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded")

project(zheguang_windows VERSION 0.1.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

option(ZG_TSF_ONLY "Only build thin TSF DLL target (for x86 WOW64)" OFF)
option(ZG_BUILD_TESTS "Build Windows unit tests" ON)

set(ZG_DEPS_DIR "C:/deps" CACHE PATH "Static /MT dependency install prefix")
list(PREPEND CMAKE_PREFIX_PATH "${ZG_DEPS_DIR}")

set(ZG_LINUX_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../linux")

function(zg_apply_msvc_flags target_name)
  if(MSVC)
    target_compile_options(${target_name} PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
    target_compile_definitions(${target_name} PRIVATE
      NOMINMAX
      WIN32_LEAN_AND_MEAN
      _CRT_SECURE_NO_WARNINGS
      UNICODE
      _UNICODE
    )
  endif()
endfunction()

# Skin tokens library (OS-independent, used by server & tests; avoid /fp:fast)
add_library(zg_skin_tokens STATIC
  ${CMAKE_CURRENT_SOURCE_DIR}/common/skin_tokens.cpp
)
target_include_directories(zg_skin_tokens PUBLIC
  ${CMAKE_CURRENT_SOURCE_DIR}/common
)
zg_apply_msvc_flags(zg_skin_tokens)
if(MSVC)
  set_source_files_properties(
    ${CMAKE_CURRENT_SOURCE_DIR}/common/skin_tokens.cpp
    PROPERTIES COMPILE_OPTIONS "/fp:precise"
  )
endif()

# Common IPC protocol & Win32 Named Pipe / SDDL helpers (dual-arch: x64 & x86 TSF DLLs)
add_library(zg_common STATIC
  ${CMAKE_CURRENT_SOURCE_DIR}/common/ipc_protocol.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/common/ipc_win32.cpp
)
target_include_directories(zg_common PUBLIC
  ${CMAKE_CURRENT_SOURCE_DIR}/common
)
target_link_libraries(zg_common PUBLIC advapi32 user32 shell32 ole32)
zg_apply_msvc_flags(zg_common)

# Dual-arch COM TSF DLL (x64 ZheGuangTSF64.dll and x86 ZheGuangTSF32.dll)
add_subdirectory(tsf)

if(ZG_BUILD_TESTS)
  enable_testing()
  # Exercise the same COM and wizard focus paths in native and WOW64 hosts.
  add_executable(test_tsf_com "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_tsf_com.cpp")
  add_dependencies(test_tsf_com ZheGuangTSF)
  target_link_libraries(test_tsf_com PRIVATE ole32 oleaut32 uuid comctl32)
  zg_apply_msvc_flags(test_tsf_com)
  add_test(NAME test_tsf_com COMMAND test_tsf_com "$<TARGET_FILE:ZheGuangTSF>")

  add_executable(test_lang_bar_icon tests/test_lang_bar_icon.cpp tsf/lang_bar_icon.cpp)
  target_link_libraries(test_lang_bar_icon PRIVATE user32 gdi32)
  zg_apply_msvc_flags(test_lang_bar_icon)
  add_test(NAME test_lang_bar_icon COMMAND test_lang_bar_icon)
endif()

if(CMAKE_SIZEOF_VOID_P EQUAL 8 AND NOT ZG_TSF_ONLY)
  set(ZLIB_USE_STATIC_LIBS ON)
  find_package(ZLIB REQUIRED)

  find_path(RIME_INCLUDE_DIR NAMES rime_api.h PATHS "${ZG_DEPS_DIR}/include" NO_DEFAULT_PATH REQUIRED)
  find_library(RIME_LIBRARY NAMES librime rime PATHS "${ZG_DEPS_DIR}/lib" NO_DEFAULT_PATH REQUIRED)
  find_library(GLOG_LIBRARY NAMES glog PATHS "${ZG_DEPS_DIR}/lib" NO_DEFAULT_PATH REQUIRED)
  find_library(LEVELDB_LIBRARY NAMES leveldb PATHS "${ZG_DEPS_DIR}/lib" NO_DEFAULT_PATH REQUIRED)
  find_library(SNAPPY_LIBRARY NAMES snappy PATHS "${ZG_DEPS_DIR}/lib" NO_DEFAULT_PATH REQUIRED)
  find_library(MARISA_LIBRARY NAMES marisa PATHS "${ZG_DEPS_DIR}/lib" NO_DEFAULT_PATH REQUIRED)
  find_library(OPENCC_LIBRARY NAMES opencc PATHS "${ZG_DEPS_DIR}/lib" NO_DEFAULT_PATH REQUIRED)
  find_library(YAML_CPP_LIBRARY NAMES yaml-cpp PATHS "${ZG_DEPS_DIR}/lib" NO_DEFAULT_PATH REQUIRED)

  # 候选重排与智能预测共用 ONNX Runtime。
  find_path(ZG_ONNXRUNTIME_INCLUDE_DIR
    NAMES onnxruntime_c_api.h REQUIRED
    PATHS "${ZG_DEPS_DIR}/include" "${ZG_DEPS_DIR}/include/onnxruntime"
  )

  set(ZG_CORE_NATIVE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../core-native")
  if(NOT TARGET zg_shared_core)
    add_subdirectory("${ZG_CORE_NATIVE_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/core-native")
  endif()

  # Pure desktop core (no librime dependency -> all shared tests run standalone)
  file(GLOB ZG_CORE_SOURCES CONFIGURE_DEPENDS
    "${ZG_LINUX_DIR}/src/core/*.cpp"
  )
  list(FILTER ZG_CORE_SOURCES EXCLUDE REGEX "(^|/)\\._")
  add_library(zg_core STATIC ${ZG_CORE_SOURCES})
  target_include_directories(zg_core PUBLIC "${ZG_LINUX_DIR}/src")
  if(ZG_ONNXRUNTIME_INCLUDE_DIR)
    target_include_directories(zg_core PRIVATE "${ZG_ONNXRUNTIME_INCLUDE_DIR}")
  endif()
  target_link_libraries(zg_core PUBLIC zg_shared_core ZLIB::ZLIB shell32 ole32 advapi32)
  zg_apply_msvc_flags(zg_core)

  # Cross-platform out-of-process voice recognition core (zheguang-speech.exe + sherpa-onnx-c-api.dll)
  set(ZG_SPEECH_BUILD_TESTS ${ZG_BUILD_TESTS} CACHE BOOL "" FORCE)
  add_subdirectory("${CMAKE_CURRENT_SOURCE_DIR}/../desktop-speech" "${CMAKE_CURRENT_BINARY_DIR}/desktop-speech")
  add_custom_target(stage_zheguang_speech ALL
    DEPENDS zheguang-speech
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "$<TARGET_FILE:zheguang-speech>" "${CMAKE_BINARY_DIR}/zheguang-speech.exe"
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "$<TARGET_FILE:zheguang-speech>" "${CMAKE_BINARY_DIR}/$<CONFIG>/zheguang-speech.exe"
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_DEPS_DIR}/bin/sherpa-onnx-c-api.dll" "${CMAKE_BINARY_DIR}/sherpa-onnx-c-api.dll"
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_DEPS_DIR}/bin/sherpa-onnx-c-api.dll" "${CMAKE_BINARY_DIR}/$<CONFIG>/sherpa-onnx-c-api.dll"
    COMMENT "Staging zheguang-speech.exe and sherpa-onnx-c-api.dll alongside ZheGuangServer.exe"
  )

  # Rime engine wrapper (links static /MT librime + librime-octagram + deps)
  add_library(zg_engine STATIC
    "${ZG_LINUX_DIR}/src/engine/rime_engine.cpp"
  )
  target_include_directories(zg_engine PUBLIC
    "${ZG_LINUX_DIR}/src"
    "${RIME_INCLUDE_DIR}"
  )
  target_compile_definitions(zg_engine PUBLIC
    ZG_RIME_STATIC_OCTAGRAM
    GLOG_STATIC_DEFINE
    GLOG_EXPORT=
    GLOG_NO_EXPORT=
    YAML_CPP_STATIC_DEFINE
    Opencc_BUILT_AS_STATIC
    BOOST_ALL_NO_LIB
  )
  target_link_libraries(zg_engine PUBLIC
    zg_core
    "${RIME_LIBRARY}"
    "${GLOG_LIBRARY}"
    "${LEVELDB_LIBRARY}"
    "${SNAPPY_LIBRARY}"
    "${MARISA_LIBRARY}"
    "${OPENCC_LIBRARY}"
    "${YAML_CPP_LIBRARY}"
    ZLIB::ZLIB
    dbghelp
  )
  zg_apply_msvc_flags(zg_engine)

  # CLI driver
  add_executable(zheguang-cli
    "${ZG_LINUX_DIR}/src/app/cli_main.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/cli/zheguang_cli.manifest"
  )
  target_link_libraries(zheguang-cli PRIVATE zg_engine shell32)
  zg_apply_msvc_flags(zheguang-cli)

  # Server core library (reused by ZheGuangServer.exe and server session unit tests)
  add_library(zg_server_core STATIC
    "${CMAKE_CURRENT_SOURCE_DIR}/server/config_watcher.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/key_translator.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/session_manager.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/server_engine.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/pipe_server.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/tray_icon.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/autostart.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/animated_bitmap.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/skin_package.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/skin_settings.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/d2d_popup_layout.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/d2d_popup_window.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/d2d_status_bar.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/d2d_voice_ball.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/win32_speech_bridge.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/win32_sync_bridge.cpp"
  )
  target_include_directories(zg_server_core PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/server"
    "${CMAKE_CURRENT_SOURCE_DIR}/common"
    "${ZG_LINUX_DIR}/src"
  )
  target_link_libraries(zg_server_core PUBLIC
    zg_engine
    zg_common
    zg_skin_tokens
    user32
    shell32
    advapi32
    ole32
    shlwapi
    d2d1
    dwrite
    windowscodecs
    dwmapi
    uxtheme
    shcore
    gdi32
    imm32
  )
  zg_apply_msvc_flags(zg_server_core)

  # Out-of-proc IME daemon (WIN32 GUI subsystem, /MT static CRT)
  add_executable(ZheGuangServer WIN32
    "${CMAKE_CURRENT_SOURCE_DIR}/server/main.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/ZheGuangServer.manifest"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/ZheGuangServer.rc"
  )
  target_link_libraries(ZheGuangServer PRIVATE zg_server_core)
  zg_apply_msvc_flags(ZheGuangServer)

  # 将模型运行库放到服务程序所在目录。
  find_file(ZG_ONNXRUNTIME_DLL
    NAMES onnxruntime.dll REQUIRED
    PATHS "${ZG_DEPS_DIR}/bin" "${ZG_DEPS_DIR}/lib"
    NO_DEFAULT_PATH
  )
  if(ZG_ONNXRUNTIME_DLL)
    add_custom_command(TARGET ZheGuangServer POST_BUILD
      COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_ONNXRUNTIME_DLL}" "$<TARGET_FILE_DIR:ZheGuangServer>/onnxruntime.dll"
      COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_ONNXRUNTIME_DLL}" "${CMAKE_BINARY_DIR}/onnxruntime.dll"
      COMMENT "Staging onnxruntime.dll next to ZheGuangServer.exe"
    )
  endif()

  # Minimalist on-demand clipboard spotlight popup (pure Win32 GDI/DWM, /MT static CRT, zero idle RAM)
  add_library(zg_clipboard_popup_logic STATIC
    "${CMAKE_CURRENT_SOURCE_DIR}/clipboard/clipboard_popup_logic.cpp"
  )
  target_include_directories(zg_clipboard_popup_logic PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/clipboard"
    "${ZG_LINUX_DIR}/src"
  )
  target_link_libraries(zg_clipboard_popup_logic PUBLIC zg_core)
  zg_apply_msvc_flags(zg_clipboard_popup_logic)

  add_executable(ZheGuangClipboard WIN32
    "${CMAKE_CURRENT_SOURCE_DIR}/clipboard/clipboard_popup_main.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/ZheGuangServer.manifest"
    "${CMAKE_CURRENT_SOURCE_DIR}/server/ZheGuangServer.rc"
  )
  target_link_libraries(ZheGuangClipboard PRIVATE
    zg_clipboard_popup_logic
    zg_skin_tokens
    user32
    gdi32
    dwmapi
    shell32
    advapi32
  )
  zg_apply_msvc_flags(ZheGuangClipboard)

  find_program(ZG_CARGO_EXE NAMES cargo
    PATHS "$ENV{USERPROFILE}/.cargo/bin" "$ENV{CARGO_HOME}/bin" "$ENV{HOME}/.cargo/bin"
    REQUIRED
  )

  # Cross-platform Rust + Slint Settings GUI (ZheGuangSettings.exe, /MT static CRT)
  set(ZG_SETTINGS_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../desktop-settings-rs")
  set(ZG_SETTINGS_CARGO_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/settings/cargo-target")
  set(ZG_SETTINGS_CARGO_BIN "${ZG_SETTINGS_CARGO_TARGET_DIR}/release/zheguang-settings${CMAKE_EXECUTABLE_SUFFIX}")
  set(ZG_SETTINGS_OUT_BIN "${CMAKE_BINARY_DIR}/ZheGuangSettings${CMAKE_EXECUTABLE_SUFFIX}")
  add_custom_target(ZheGuangSettings ALL
    COMMAND "${ZG_CARGO_EXE}" build --release
      --manifest-path "${ZG_SETTINGS_SRC_DIR}/Cargo.toml"
      --target-dir "${ZG_SETTINGS_CARGO_TARGET_DIR}"
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_SETTINGS_CARGO_BIN}" "${ZG_SETTINGS_OUT_BIN}"
    WORKING_DIRECTORY "${ZG_SETTINGS_SRC_DIR}"
    COMMENT "Building Rust + Slint ZheGuangSettings"
    VERBATIM
  )

  # Standalone Rust Sync CLI (zheguang-sync.exe, /MT static CRT, zero JRE)
  set(ZG_SYNC_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../desktop-sync-rs")
  set(ZG_SYNC_CARGO_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/desktop-sync/cargo-target")
  set(ZG_SYNC_BIN_NAME "zheguang-sync${CMAKE_EXECUTABLE_SUFFIX}")
  set(ZG_SYNC_BUILT_BIN "${ZG_SYNC_CARGO_TARGET_DIR}/release/${ZG_SYNC_BIN_NAME}")
  set(ZG_SYNC_OUT_BIN "${CMAKE_BINARY_DIR}/${ZG_SYNC_BIN_NAME}")
  add_custom_target(zheguang-sync ALL
    COMMAND "${ZG_CARGO_EXE}" build --release
      --manifest-path "${ZG_SYNC_SRC_DIR}/Cargo.toml"
      --target-dir "${ZG_SYNC_CARGO_TARGET_DIR}"
    COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_SYNC_BUILT_BIN}" "${ZG_SYNC_OUT_BIN}"
    WORKING_DIRECTORY "${ZG_SYNC_SRC_DIR}"
    COMMENT "Building Rust zheguang-sync"
    VERBATIM
  )

  # Native Windows Installer & Uninstaller (ZheGuangSetupStub.exe, Uninstall.exe, /MT static CRT)
  add_subdirectory(installer)

  if(ZG_BUILD_TESTS)
    file(GLOB ZG_TEST_SOURCES CONFIGURE_DEPENDS
      "${ZG_LINUX_DIR}/tests/test_*.cpp"
    )
    list(FILTER ZG_TEST_SOURCES EXCLUDE REGEX "(^|/)\\._")
    list(FILTER ZG_TEST_SOURCES EXCLUDE REGEX "test_config\\.cpp$")
    set(ZG_DATA_TESTS test_tables)
    foreach(test_source ${ZG_TEST_SOURCES})
      get_filename_component(test_name ${test_source} NAME_WE)
      add_executable(${test_name} ${test_source})
      target_link_libraries(${test_name} PRIVATE zg_core shell32)
      target_include_directories(${test_name} PRIVATE
        "${ZG_LINUX_DIR}/src"
        "${ZG_LINUX_DIR}/src/core"
        "${ZG_CORE_NATIVE_DIR}/include/core"
      )
      target_compile_definitions(${test_name} PRIVATE
        ZG_TEST_DIR="${ZG_LINUX_DIR}/tests"
        ZG_SYMBOL_NAMES="${CMAKE_CURRENT_SOURCE_DIR}/../core/src/main/resources/symbol_names.tsv"
        ZG_ASSETS_DIR="${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime"
      )
      zg_apply_msvc_flags(${test_name})
      if(NOT test_name IN_LIST ZG_DATA_TESTS)
        add_test(NAME ${test_name} COMMAND ${test_name})
      endif()
    endforeach()

    set(ZG_DATA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../core/src/main/resources")
    set(ZG_ENGINE_DATA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../engine/src/main/resources")
    add_test(NAME test_tables_data COMMAND test_tables
      "${ZG_DATA_DIR}/han_t2s.tsv.gz"
      "${ZG_DATA_DIR}/han_s2t.tsv.gz"
      "${ZG_ENGINE_DATA_DIR}/rare_chars.tsv.gz"
      "${ZG_ENGINE_DATA_DIR}/common_chars.txt"
    )

    add_executable(test_skin_tokens
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_skin_tokens.cpp"
    )
    target_link_libraries(test_skin_tokens PRIVATE zg_skin_tokens)
    zg_apply_msvc_flags(test_skin_tokens)
    add_test(NAME test_skin_tokens COMMAND test_skin_tokens)

    add_executable(test_npu_runtime
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_npu_runtime.cpp"
    )
    target_link_libraries(test_npu_runtime PRIVATE zg_core)
    target_include_directories(test_npu_runtime PRIVATE
      "${ZG_LINUX_DIR}/src"
      "${ZG_LINUX_DIR}/src/core"
    )
    zg_apply_msvc_flags(test_npu_runtime)
    add_test(NAME test_npu_runtime COMMAND test_npu_runtime)

    # M2 Test #16: IPC protocol & UTF-8 sanitizer
    add_executable(test_ipc_protocol
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_ipc_protocol.cpp"
    )
    target_link_libraries(test_ipc_protocol PRIVATE zg_common)
    zg_apply_msvc_flags(test_ipc_protocol)
    add_test(NAME test_ipc_protocol COMMAND test_ipc_protocol)

    # M2 Test #17: Named Pipe + AppContainer + Fuzz
    add_executable(test_ipc_pipe
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_ipc_pipe.cpp"
      "${CMAKE_CURRENT_SOURCE_DIR}/server/pipe_server.cpp"
    )
    target_include_directories(test_ipc_pipe PRIVATE
      "${CMAKE_CURRENT_SOURCE_DIR}/server"
    )
    target_link_libraries(test_ipc_pipe PRIVATE zg_common userenv advapi32 user32)
    zg_apply_msvc_flags(test_ipc_pipe)
    add_test(NAME test_ipc_pipe COMMAND test_ipc_pipe)

    # M2 Test #18: ServerEngine session/hot-reload/fuzzy/literals/punct/stats
    find_program(ZG_PYTHON_EXE NAMES python python3
      PATHS "C:/Program Files/Python312" "C:/Program Files/Python311"
    )
    set(ZG_TEST_SHARED_DIR "${CMAKE_CURRENT_BINARY_DIR}/test_rime_shared")
    if(ZG_PYTHON_EXE)
      add_custom_command(
        OUTPUT "${ZG_TEST_SHARED_DIR}/default.yaml"
        COMMAND "${ZG_PYTHON_EXE}" "${ZG_LINUX_DIR}/tools/build_assets.py"
          --target-os windows --native-correction --out "${ZG_TEST_SHARED_DIR}"
        DEPENDS "${ZG_LINUX_DIR}/tools/build_assets.py"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime/zheguang_pinyin.schema.yaml"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime/zheguang_flypy.schema.yaml"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime/zheguang_ziranma.schema.yaml"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime/zheguang_microsoft.schema.yaml"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime/mixed/en.txt"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime/mixed/cn_en.txt"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime-wubi/zheguang_wubi86.dict.yaml"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime-wubi/zheguang_wubi86.schema.yaml"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime-wubi/zheguang_wubi86_pinyin.schema.yaml"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime-wubi/zheguang_wubi86.LICENSE.txt"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-rime/src/main/assets/rime-wubi/zheguang_wubi86.NOTICE.md"
                "${ZG_LINUX_DIR}/src/rime/zheguang_pinyin.schema.yaml"
                "${ZG_LINUX_DIR}/src/rime/zheguang_flypy.schema.yaml"
                "${ZG_LINUX_DIR}/src/rime/zheguang_ziranma.schema.yaml"
                "${ZG_LINUX_DIR}/src/rime/zheguang_microsoft.schema.yaml"
                "${ZG_LINUX_DIR}/src/rime/mixed/en.txt"
                "${ZG_LINUX_DIR}/src/rime/mixed/cn_en.txt"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-handwriting/src/main/assets/rerank/lm_step.ort"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-handwriting/src/main/assets/rerank/rerank-vocab.json"
                "${CMAKE_CURRENT_SOURCE_DIR}/../engine-handwriting/src/main/assets/rerank/rerank-model.json"
        COMMENT "Building desktop Rime assets for test_server_session and zheguang-cli"
      )
      add_custom_target(zg_test_assets DEPENDS "${ZG_TEST_SHARED_DIR}/default.yaml")
      add_dependencies(zheguang-cli zg_test_assets)
      add_custom_command(TARGET zheguang-cli POST_BUILD
        COMMAND "${CMAKE_COMMAND}" -E copy_directory "${ZG_TEST_SHARED_DIR}" "$<TARGET_FILE_DIR:zheguang-cli>/shared"
        COMMAND "${CMAKE_COMMAND}" -E make_directory "$<TARGET_FILE_DIR:zheguang-cli>/data"
        COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_DATA_DIR}/han_t2s.tsv.gz" "$<TARGET_FILE_DIR:zheguang-cli>/data/han_t2s.tsv.gz"
        COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_DATA_DIR}/han_s2t.tsv.gz" "$<TARGET_FILE_DIR:zheguang-cli>/data/han_s2t.tsv.gz"
        COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_DATA_DIR}/symbol_names.tsv" "$<TARGET_FILE_DIR:zheguang-cli>/data/symbol_names.tsv"
        COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_DATA_DIR}/assoc_zh.tsv.gz" "$<TARGET_FILE_DIR:zheguang-cli>/data/assoc_zh.tsv.gz"
        COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_DATA_DIR}/assoc_char.tsv.gz" "$<TARGET_FILE_DIR:zheguang-cli>/data/assoc_char.tsv.gz"
        COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_ENGINE_DATA_DIR}/rare_chars.tsv.gz" "$<TARGET_FILE_DIR:zheguang-cli>/data/rare_chars.tsv.gz"
        COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_ENGINE_DATA_DIR}/common_chars.txt" "$<TARGET_FILE_DIR:zheguang-cli>/data/common_chars.txt"
        COMMAND "${CMAKE_COMMAND}" -E copy_if_different "${ZG_ONNXRUNTIME_DLL}" "$<TARGET_FILE_DIR:zheguang-cli>/onnxruntime.dll"
        COMMENT "Staging fresh shared/, data/, and onnxruntime.dll next to zheguang-cli.exe"
      )
    endif()

    add_executable(test_server_session
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_server_session.cpp"
    )
    if(TARGET zg_test_assets)
      add_dependencies(test_server_session zg_test_assets)
    endif()
    target_link_libraries(test_server_session PRIVATE zg_server_core)
    target_compile_definitions(test_server_session PRIVATE
      ZG_TEST_SHARED_DIR="${ZG_TEST_SHARED_DIR}"
      ZG_TEST_CORE_DATA_DIR="${ZG_DATA_DIR}"
      ZG_TEST_ENGINE_DATA_DIR="${ZG_ENGINE_DATA_DIR}"
    )
    zg_apply_msvc_flags(test_server_session)
    add_test(NAME test_server_session COMMAND test_server_session)

    # M3 Test #19: D2D popup layout, skin settings, DPI, contrast & hit-test
    add_executable(test_m3_popup_ui
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_m3_popup_ui.cpp"
    )
    target_link_libraries(test_m3_popup_ui PRIVATE zg_server_core)
    zg_apply_msvc_flags(test_m3_popup_ui)
    add_test(NAME test_m3_popup_ui COMMAND test_m3_popup_ui)

    # M5 Test #20: Win32SyncBridge auto_sync, sync.conf reload, CF_DIB ignore & pipe PUSH/EOF
    add_executable(test_m5_sync_bridge
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_m5_sync_bridge.cpp"
    )
    target_link_libraries(test_m5_sync_bridge PRIVATE zg_server_core)
    zg_apply_msvc_flags(test_m5_sync_bridge)
    add_test(NAME test_m5_sync_bridge COMMAND test_m5_sync_bridge)

    # M6 Test #22: Settings model clamping, dedup, skin preservation, sync, phrases & stats (Rust unit tests)
    add_test(NAME test_m6_settings_model
      COMMAND "${ZG_CARGO_EXE}" test
        --manifest-path "${ZG_SETTINGS_SRC_DIR}/Cargo.toml"
        --target-dir "${ZG_SETTINGS_CARGO_TARGET_DIR}"
    )

    # Desktop Sync Rust unit tests (crypto, shards, 3-way merge, typing stats, clipboard, rime codes)
    add_test(NAME test_desktop_sync
      COMMAND "${ZG_CARGO_EXE}" test
        --manifest-path "${ZG_SYNC_SRC_DIR}/Cargo.toml"
        --target-dir "${ZG_SYNC_CARGO_TARGET_DIR}"
    )

    # M6 Test #23: Installer CLI parsing, protected paths, zlib trailer pack/unpack & locked-DLL ops
    add_executable(test_m6_installer_ops
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_m6_installer_ops.cpp"
    )
    target_link_libraries(test_m6_installer_ops PRIVATE zg_installer_core)
    zg_apply_msvc_flags(test_m6_installer_ops)
    add_test(NAME test_m6_installer_ops COMMAND test_m6_installer_ops)

    # Minimalist Windows clipboard spotlight popup state machine & layout tests
    add_executable(test_clipboard_popup
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_clipboard_popup.cpp"
    )
    target_link_libraries(test_clipboard_popup PRIVATE zg_clipboard_popup_logic)
    zg_apply_msvc_flags(test_clipboard_popup)
    add_test(NAME test_clipboard_popup COMMAND test_clipboard_popup)

    # Windows voice state machine, IPC voice config, SpeechBridge codec & status bar mic tests
    add_executable(test_voice_server
      "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_voice_server.cpp"
    )
    if(TARGET zg_test_assets)
      add_dependencies(test_voice_server zg_test_assets)
    endif()
    target_link_libraries(test_voice_server PRIVATE zg_server_core)
    target_compile_definitions(test_voice_server PRIVATE
      ZG_TEST_SHARED_DIR="${ZG_TEST_SHARED_DIR}"
      ZG_TEST_CORE_DATA_DIR="${ZG_DATA_DIR}"
      ZG_TEST_ENGINE_DATA_DIR="${ZG_ENGINE_DATA_DIR}"
    )
    zg_apply_msvc_flags(test_voice_server)
    add_test(NAME test_voice_server COMMAND test_voice_server)
  endif()
endif()
