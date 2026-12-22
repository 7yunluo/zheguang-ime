# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Generates a C++ source file embedding asr_probe.wav (Apache-2.0) as a static byte array.

if(NOT DEFINED OUTPUT_CPP)
  message(FATAL_ERROR "OUTPUT_CPP is required")
endif()

get_filename_component(_out_dir "${OUTPUT_CPP}" DIRECTORY)
file(MAKE_DIRECTORY "${_out_dir}")

if(DEFINED INPUT_WAV AND EXISTS "${INPUT_WAV}")
  file(READ "${INPUT_WAV}" _hex HEX)
  string(LENGTH "${_hex}" _hex_len)
  math(EXPR _byte_len "${_hex_len} / 2")
  if(_byte_len GREATER 44)
    string(REGEX REPLACE "(..)" "0x\\1," _bytes "${_hex}")
    string(REGEX REPLACE "((0x..[,]){16})" "\\1\n  " _formatted "${_bytes}")
    set(_content
"// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
// Generated from core/src/main/resources/asr_probe.wav (Apache-2.0). Do not edit.

#include <cstddef>
#include <cstdint>

namespace zg::speech {

extern const uint8_t kEmbeddedProbeWav[] = {
  ${_formatted}
};
extern const size_t kEmbeddedProbeWavSize = ${_byte_len};

}  // namespace zg::speech
")
    file(WRITE "${OUTPUT_CPP}" "${_content}")
    return()
  endif()
endif()

file(WRITE "${OUTPUT_CPP}"
"// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
// Fallback empty embedded probe WAV (asr_probe.wav not found at build time).

#include <cstddef>
#include <cstdint>

namespace zg::speech {

extern const uint8_t kEmbeddedProbeWav[] = {0};
extern const size_t kEmbeddedProbeWavSize = 0;

}  // namespace zg::speech
")
