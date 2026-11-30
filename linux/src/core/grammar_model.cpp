// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/grammar_model.h"

#include <cstring>
#include <filesystem>
#include <fstream>
#include <system_error>

#include "core/paths.h"
#include "core/settings.h"

namespace zg {
namespace {

constexpr const char *kFormatPrefix = "Rime::Grammar/";
constexpr size_t kFormatPrefixLen = 14;

uint32_t readUInt32LE(const uint8_t *buf, size_t offset) {
  return static_cast<uint32_t>(buf[offset]) |
         (static_cast<uint32_t>(buf[offset + 1]) << 8) |
         (static_cast<uint32_t>(buf[offset + 2]) << 16) |
         (static_cast<uint32_t>(buf[offset + 3]) << 24);
}

int32_t readInt32LE(const uint8_t *buf, size_t offset) {
  return static_cast<int32_t>(readUInt32LE(buf, offset));
}

std::string toForwardSlashes(std::string path) {
  for (char &ch : path) {
    if (ch == '\\') {
      ch = '/';
    }
  }
  return path;
}

}  // namespace

GrammarModelId parseGrammarModelId(const std::string &code) {
  if (code == "wanxiang_lts") {
    return GrammarModelId::WanxiangLts;
  }
  return GrammarModelId::Builtin;
}

std::string grammarModelIdToString(GrammarModelId id) {
  switch (id) {
    case GrammarModelId::WanxiangLts:
      return "wanxiang_lts";
    case GrammarModelId::Builtin:
    default:
      return "builtin";
  }
}

std::string grammarModelsDir() {
  return pathToUtf8(utf8Path(homeDir()) / "grammar" / "models");
}

std::string grammarModelFilePath(GrammarModelId id) {
  if (id != GrammarModelId::WanxiangLts) {
    return {};
  }
  return pathToUtf8(utf8Path(grammarModelsDir()) / kWanxiangFileName);
}

bool isValidGrammarHeader(const uint8_t *header, size_t len, uint64_t fileSize) {
  if (header == nullptr || len < kGrammarHeaderBytes ||
      fileSize < kGrammarHeaderBytes) {
    return false;
  }
  size_t nul = 0;
  while (nul < 32 && header[nul] != 0) {
    ++nul;
  }
  if (nul < kFormatPrefixLen ||
      std::memcmp(header, kFormatPrefix, kFormatPrefixLen) != 0) {
    return false;
  }
  const uint64_t arraySize = static_cast<uint64_t>(readUInt32LE(header, 36));
  if (arraySize == 0) {
    return false;
  }
  const int64_t arrayOffset = static_cast<int64_t>(readInt32LE(header, 40));
  const int64_t arrayStartSigned = 40LL + arrayOffset;
  if (arrayStartSigned < static_cast<int64_t>(kGrammarHeaderBytes) ||
      static_cast<uint64_t>(arrayStartSigned) >= fileSize) {
    return false;
  }
  const uint64_t arrayStart = static_cast<uint64_t>(arrayStartSigned);
  const uint64_t arrayBytes = arraySize * 4ULL;
  if (arrayBytes == 0 || arrayBytes > fileSize - arrayStart) {
    return false;
  }
  return true;
}

bool isValidGrammarFile(const std::string &path, uint64_t minBytes) {
  if (path.empty()) {
    return false;
  }
  const std::filesystem::path fsPath = utf8Path(path);
  std::error_code ec;
  if (!std::filesystem::is_regular_file(fsPath, ec) || ec) {
    return false;
  }
  const uint64_t size = std::filesystem::file_size(fsPath, ec);
  if (ec || size < minBytes || size < kGrammarHeaderBytes) {
    return false;
  }
  std::ifstream in(fsPath, std::ios::binary);
  if (!in) {
    return false;
  }
  uint8_t header[kGrammarHeaderBytes] = {};
  in.read(reinterpret_cast<char *>(header),
          static_cast<std::streamsize>(kGrammarHeaderBytes));
  if (in.gcount() != static_cast<std::streamsize>(kGrammarHeaderBytes)) {
    return false;
  }
  return isValidGrammarHeader(header, kGrammarHeaderBytes, size);
}

std::string grammarLanguageForUserDir(const std::string &userDir,
                                      const std::string &gramFilePath) {
  if (gramFilePath.empty()) {
    return {};
  }
  std::filesystem::path target = utf8Path(gramFilePath);
  if (target.extension() == ".gram") {
    target.replace_extension();
  }
  if (!userDir.empty()) {
    const std::filesystem::path base = utf8Path(userDir).lexically_normal();
    const std::filesystem::path normTarget = target.lexically_normal();
    const std::filesystem::path rel = normTarget.lexically_relative(base);
    if (!rel.empty()) {
      return toForwardSlashes(pathToUtf8(rel));
    }
  }
  return toForwardSlashes(pathToUtf8(target));
}

std::optional<GrammarPatch> resolveGrammarPatchForFile(
    GrammarModelId id, const std::string &userDir,
    const std::string &gramFilePath, uint64_t minBytes) {
  if (id != GrammarModelId::WanxiangLts) {
    return std::nullopt;
  }
  if (!isValidGrammarFile(gramFilePath, minBytes)) {
    return std::nullopt;
  }
  const std::string language = grammarLanguageForUserDir(userDir, gramFilePath);
  if (language.empty()) {
    return std::nullopt;
  }
  GrammarPatch patch;
  patch.language = language;
  patch.collocationMaxLength = 5;
  patch.collocationMinLength = 2;
  patch.collocationPenalty = -14;
  patch.nonCollocationPenalty = -6;
  patch.weakCollocationPenalty = -100;
  patch.rearPenalty = -18;
  return patch;
}

std::optional<GrammarPatch> resolveActiveGrammarPatch(
    const Settings &settings, const std::string &userDir) {
  const GrammarModelId id = parseGrammarModelId(settings.grammarModel);
  if (id == GrammarModelId::Builtin) {
    return std::nullopt;
  }
  return resolveGrammarPatchForFile(id, userDir, grammarModelFilePath(id));
}

}  // namespace zg
