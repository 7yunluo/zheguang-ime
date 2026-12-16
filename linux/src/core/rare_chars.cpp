// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "rare_chars.h"

#include "core/text.h"

namespace zg {
namespace {

/** 音节键统一转小写，并把全拼常见的 lue/nue 归一到表里的 lve/nve。 */
std::string canonicalRareKey(const std::string &text) {
  std::string result = text;
  for (char &ch : result) {
    if (ch >= 'A' && ch <= 'Z') {
      ch = static_cast<char>(ch - 'A' + 'a');
    }
  }
  if (result == "lue") {
    return "lve";
  }
  if (result == "nue") {
    return "nve";
  }
  return result;
}

}  // namespace

RareChars &RareChars::instance() {
  static RareChars table;
  return table;
}

bool RareChars::load(const std::string &path) {
  if (loaded_) {
    return true;
  }
  const std::string data = readTextFile(path);
  if (data.empty()) {
    return false;
  }
  std::unordered_map<std::string, std::string> table;
  table.reserve(512);
  size_t begin = 0;
  while (begin < data.size()) {
    size_t end = data.find('\n', begin);
    if (end == std::string::npos) {
      end = data.size();
    }
    std::string line = data.substr(begin, end - begin);
    begin = end + 1;
    if (!line.empty() && line.back() == '\r') {
      line.pop_back();
    }
    // 表里每行 `音节<TAB>汉字…`
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t tab = line.find('\t');
    if (tab == std::string::npos || tab == 0 || tab + 1 >= line.size()) {
      continue;
    }
    table.emplace(canonicalRareKey(line.substr(0, tab)), line.substr(tab + 1));
  }
  if (table.empty()) {
    return false;
  }
  table_ = std::move(table);
  loaded_ = true;
  return true;
}

std::vector<std::string> RareChars::charsOf(const std::string &syllable) const {
  const auto hit = table_.find(canonicalRareKey(syllable));
  if (hit == table_.end()) {
    return {};
  }
  return utf8Split(hit->second);
}

bool RareChars::hasSyllable(const std::string &syllable) const {
  return table_.find(canonicalRareKey(syllable)) != table_.end();
}

std::set<std::string> loadCommonChars(const std::string &path) {
  const std::string data = readTextFile(path);
  std::set<std::string> chars;
  for (const auto &line : splitKeepEmpty(data, '\n')) {
    for (const auto &ch : utf8Split(line)) {
      const uint32_t codepoint = utf8Codepoint(ch);
      if (isHan(codepoint)) {
        chars.insert(ch);
      }
    }
  }
  return chars;
}

}  // namespace zg
