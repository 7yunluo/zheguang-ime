# SPDX-License-Identifier: GPL-3.0-or-later
# Keep the API headers and the runtime packaged alongside the IME at the same version.
include(FetchContent)
if(APPLE)
  set(ort_target osx-universal2)
  set(ort_sha cfa6f6584d87555ed9f6e7e8a000d3947554d589efe3723b8bfa358cd263d03c)
  set(ort_lib libonnxruntime.dylib)
elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "^(aarch64|arm64)$")
  set(ort_target linux-aarch64)
  set(ort_sha bb76395092d150b52c7092dc6b8f2fe4d80f0f3bf0416d2f269193e347e24702)
  set(ort_lib libonnxruntime.so)
elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "^(x86_64|AMD64|amd64)$")
  set(ort_target linux-x64)
  set(ort_sha 8344d55f93d5bc5021ce342db50f62079daf39aaafb5d311a451846228be49b3)
  set(ort_lib libonnxruntime.so)
else()
  find_path(ZG_ONNXRUNTIME_INCLUDE_DIR NAMES onnxruntime_c_api.h PATH_SUFFIXES onnxruntime REQUIRED)
  find_library(ZG_ONNXRUNTIME_LIBRARY NAMES onnxruntime REQUIRED)
  configure_file("${ZG_ONNXRUNTIME_LIBRARY}" "${CMAKE_BINARY_DIR}/runtime/libonnxruntime.so" COPYONLY)
  return()
endif()

FetchContent_Declare(zg_ort
  URL "https://github.com/microsoft/onnxruntime/releases/download/v1.22.0/onnxruntime-${ort_target}-1.22.0.tgz"
  URL_HASH "SHA256=${ort_sha}"
)
FetchContent_MakeAvailable(zg_ort)
set(ZG_ONNXRUNTIME_INCLUDE_DIR "${zg_ort_SOURCE_DIR}/include")
configure_file("${zg_ort_SOURCE_DIR}/lib/${ort_lib}" "${CMAKE_BINARY_DIR}/runtime/${ort_lib}" COPYONLY)
configure_file("${zg_ort_SOURCE_DIR}/LICENSE" "${CMAKE_BINARY_DIR}/runtime/onnxruntime-LICENSE.txt" COPYONLY)
