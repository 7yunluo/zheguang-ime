# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

cmake_minimum_required(VERSION 3.20)
cmake_policy(SET CMP0091 NEW)

set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded")

project(zheguang_speech VERSION 0.1.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
  set(CMAKE_BUILD_TYPE Release)
endif()

# Default test option mirrors parent ZG_BUILD_TESTS when included via add_subdirectory.
if(DEFINED ZG_BUILD_TESTS)
  set(_zg_speech_default_tests "${ZG_BUILD_TESTS}")
else()
  set(_zg_speech_default_tests ON)
endif()
option(ZG_SPEECH_BUILD_TESTS "Build zheguang-speech unit tests" ${_zg_speech_default_tests})

if(NOT DEFINED ZG_DEPS_DIR)
  if(WIN32)
    set(ZG_DEPS_DIR "C:/deps" CACHE PATH "Dependency install prefix")
  else()
    set(ZG_DEPS_DIR "" CACHE PATH "Optional dependency install prefix")
  endif()
endif()

if(ZG_DEPS_DIR)
  list(PREPEND CMAKE_PREFIX_PATH "${ZG_DEPS_DIR}")
endif()

set(ZG_SPEECH_LINUX_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../linux")
set(ZG_SPEECH_CORE_RESOURCES_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../core/src/main/resources")

function(zg_speech_apply_flags target_name)
  if(MSVC)
    target_compile_options(${target_name} PRIVATE /std:c++20 /utf-8 /W4 /EHsc)
    target_compile_definitions(${target_name} PRIVATE
      NOMINMAX
      WIN32_LEAN_AND_MEAN
      _CRT_SECURE_NO_WARNINGS
      UNICODE
      _UNICODE
    )
  else()
    target_compile_options(${target_name} PRIVATE -std=c++20 -Wall -Wextra)
  endif()
endfunction()

# Standalone builds define zg_core directly from ../linux/src/core.
if(NOT TARGET zg_core)
  if(WIN32)
    set(ZLIB_USE_STATIC_LIBS ON)
  endif()
  find_package(ZLIB REQUIRED)

  set(ZG_SPEECH_CORE_NATIVE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../core-native")
  if(NOT TARGET zg_shared_core)
    add_subdirectory("${ZG_SPEECH_CORE_NATIVE_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/core-native")
  endif()

  set(_zg_ort_hints)
  if(ZG_DEPS_DIR)
    list(APPEND _zg_ort_hints "${ZG_DEPS_DIR}/include" "${ZG_DEPS_DIR}/include/onnxruntime")
  endif()
  find_path(ZG_SPEECH_ORT_INCLUDE_DIR
    NAMES onnxruntime_c_api.h
    PATHS ${_zg_ort_hints}
  )

  file(GLOB ZG_SPEECH_ZG_CORE_SOURCES CONFIGURE_DEPENDS
    "${ZG_SPEECH_LINUX_DIR}/src/core/*.cpp"
  )
  list(FILTER ZG_SPEECH_ZG_CORE_SOURCES EXCLUDE REGEX "(^|/)\\._")

  add_library(zg_core STATIC ${ZG_SPEECH_ZG_CORE_SOURCES})
  target_include_directories(zg_core PUBLIC "${ZG_SPEECH_LINUX_DIR}/src")
  if(ZG_SPEECH_ORT_INCLUDE_DIR)
    target_include_directories(zg_core PRIVATE "${ZG_SPEECH_ORT_INCLUDE_DIR}")
  endif()
  target_link_libraries(zg_core PUBLIC zg_shared_core ZLIB::ZLIB)
  if(WIN32)
    target_link_libraries(zg_core PUBLIC shell32 ole32 advapi32)
  endif()
  zg_speech_apply_flags(zg_core)
endif()

# Locate sherpa-onnx C API v1.13+.
set(_zg_sherpa_inc_hints)
set(_zg_sherpa_lib_hints)
set(_zg_sherpa_bin_hints)
if(ZG_DEPS_DIR)
  list(APPEND _zg_sherpa_inc_hints "${ZG_DEPS_DIR}/include")
  list(APPEND _zg_sherpa_lib_hints "${ZG_DEPS_DIR}/lib")
  list(APPEND _zg_sherpa_bin_hints "${ZG_DEPS_DIR}/bin" "${ZG_DEPS_DIR}/lib")
endif()

find_path(ZG_SHERPA_INCLUDE_DIR
  NAMES sherpa-onnx/c-api/c-api.h
  PATHS ${_zg_sherpa_inc_hints}
  REQUIRED
)

find_library(ZG_SHERPA_LIBRARY
  NAMES sherpa-onnx-c-api
  PATHS ${_zg_sherpa_lib_hints}
  REQUIRED
)

if(WIN32)
  find_file(ZG_SHERPA_DLL
    NAMES sherpa-onnx-c-api.dll
    PATHS ${_zg_sherpa_bin_hints}
    NO_DEFAULT_PATH
    REQUIRED
  )
  find_file(ZG_SPEECH_ORT_DLL
    NAMES onnxruntime.dll
    PATHS ${_zg_sherpa_bin_hints}
    NO_DEFAULT_PATH
    REQUIRED
  )
endif()

if(NOT TARGET sherpa-onnx-c-api)
  add_library(sherpa-onnx-c-api SHARED IMPORTED GLOBAL)
  if(WIN32)
    set_target_properties(sherpa-onnx-c-api PROPERTIES
      IMPORTED_IMPLIB "${ZG_SHERPA_LIBRARY}"
      IMPORTED_LOCATION "${ZG_SHERPA_DLL}"
      INTERFACE_INCLUDE_DIRECTORIES "${ZG_SHERPA_INCLUDE_DIR}"
    )
  else()
    set_target_properties(sherpa-onnx-c-api PROPERTIES
      IMPORTED_LOCATION "${ZG_SHERPA_LIBRARY}"
      INTERFACE_INCLUDE_DIRECTORIES "${ZG_SHERPA_INCLUDE_DIR}"
    )
  endif()
endif()

# Embed core/src/main/resources/asr_probe.wav (46,444 bytes, Apache-2.0) into build dir.
set(ZG_PROBE_WAV_SRC "${ZG_SPEECH_CORE_RESOURCES_DIR}/asr_probe.wav")
set(ZG_PROBE_WAV_CPP "${CMAKE_CURRENT_BINARY_DIR}/generated/asr_probe_wav_data.cpp")
add_custom_command(
  OUTPUT "${ZG_PROBE_WAV_CPP}"
  COMMAND "${CMAKE_COMMAND}"
    "-DINPUT_WAV=${ZG_PROBE_WAV_SRC}"
    "-DOUTPUT_CPP=${ZG_PROBE_WAV_CPP}"
    -P "${CMAKE_CURRENT_SOURCE_DIR}/cmake/embed_probe_wav.cmake"
  DEPENDS "${ZG_PROBE_WAV_SRC}" "${CMAKE_CURRENT_SOURCE_DIR}/cmake/embed_probe_wav.cmake"
  COMMENT "Embedding asr_probe.wav for online ASR connection probe"
  VERBATIM
)

# Dedicated miniaudio implementation TU with third-party warnings suppressed.
add_library(zg_miniaudio STATIC
  "${CMAKE_CURRENT_SOURCE_DIR}/src/miniaudio_impl.cpp"
)
target_include_directories(zg_miniaudio PUBLIC
  "${CMAKE_CURRENT_SOURCE_DIR}/third_party"
)
if(MSVC)
  target_compile_options(zg_miniaudio PRIVATE /std:c++20 /utf-8 /W0 /EHsc)
  target_compile_definitions(zg_miniaudio PRIVATE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _CRT_SECURE_NO_WARNINGS
    UNICODE
    _UNICODE
  )
else()
  target_compile_options(zg_miniaudio PRIVATE -std=c++20 -w)
  target_link_libraries(zg_miniaudio PUBLIC pthread dl m)
endif()

# Core voice recognition library.
add_library(zg_speech_core STATIC
  "${CMAKE_CURRENT_SOURCE_DIR}/src/json_util.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/speech_text_clean.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/voice_disfluency_clean.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/voice_corrector.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/voice_lm_corrector.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/hotwords_loader.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/online_asr.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/voice_polish.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/audio_capture.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/sherpa_engine.cpp"
  "${CMAKE_CURRENT_SOURCE_DIR}/src/ipc_server.cpp"
  "${ZG_PROBE_WAV_CPP}"
)
target_include_directories(zg_speech_core PUBLIC
  "${CMAKE_CURRENT_SOURCE_DIR}/src"
  "${ZG_SPEECH_LINUX_DIR}/src"
  "${ZG_SHERPA_INCLUDE_DIR}"
)
target_link_libraries(zg_speech_core PUBLIC
  zg_core
  zg_miniaudio
  sherpa-onnx-c-api
)
if(WIN32)
  target_link_libraries(zg_speech_core PUBLIC
    winhttp
    ole32
    uuid
    advapi32
  )
else()
  find_package(Threads REQUIRED)
  target_link_libraries(zg_speech_core PUBLIC Threads::Threads)
endif()
zg_speech_apply_flags(zg_speech_core)

# Helper to stage sherpa-onnx & onnxruntime DLLs next to Windows executables.
function(zg_speech_stage_dlls target_name)
  if(WIN32)
    add_custom_command(TARGET ${target_name} POST_BUILD
      COMMAND "${CMAKE_COMMAND}" -E copy_if_different
        "${ZG_SHERPA_DLL}" "$<TARGET_FILE_DIR:${target_name}>/sherpa-onnx-c-api.dll"
      COMMAND "${CMAKE_COMMAND}" -E copy_if_different
        "${ZG_SPEECH_ORT_DLL}" "$<TARGET_FILE_DIR:${target_name}>/onnxruntime.dll"
      COMMENT "Staging sherpa-onnx-c-api.dll and onnxruntime.dll next to ${target_name}"
    )
  endif()
endfunction()

# Standalone speech daemon & CLI executable.
add_executable(zheguang-speech
  "${CMAKE_CURRENT_SOURCE_DIR}/src/main.cpp"
)
target_link_libraries(zheguang-speech PRIVATE
  zg_speech_core
  zg_core
  sherpa-onnx-c-api
)
zg_speech_apply_flags(zheguang-speech)
zg_speech_stage_dlls(zheguang-speech)

if(ZG_SPEECH_BUILD_TESTS)
  enable_testing()
  add_executable(test_speech_core
    "${CMAKE_CURRENT_SOURCE_DIR}/tests/test_speech_core.cpp"
  )
  target_link_libraries(test_speech_core PRIVATE
    zg_speech_core
    zg_core
    sherpa-onnx-c-api
  )
  target_compile_definitions(test_speech_core PRIVATE
    ZG_TEST_CORE_RESOURCES_DIR="${ZG_SPEECH_CORE_RESOURCES_DIR}"
  )
  zg_speech_apply_flags(test_speech_core)
  zg_speech_stage_dlls(test_speech_core)
  add_test(NAME test_speech_core COMMAND test_speech_core)
endif()
