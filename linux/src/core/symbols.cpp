// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/symbols.h"

#include <algorithm>
#include <cstddef>

#include "core/text.h"

namespace zg {
namespace {

/** 英文名字最长多少个字母，比这串输入还长就不可能是名字。 */
constexpr std::size_t kMaxNameLength = 16;

/** 汉字名字在候选里往前看几条。 */
constexpr std::size_t kLookahead = 6;

bool asciiLetter(char ch) {
  return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
}

bool asciiLettersOnly(const std::string &text) {
  if (text.empty()) {
    return false;
  }
  return std::all_of(text.begin(), text.end(), asciiLetter);
}

std::string asciiLower(const std::string &text) {
  std::string out = text;
  for (char &ch : out) {
    if (ch >= 'A' && ch <= 'Z') {
      ch = static_cast<char>(ch - 'A' + 'a');
    }
  }
  return out;
}

}  // namespace

SymbolNames &SymbolNames::instance() {
  static SymbolNames names;
  return names;
}

bool SymbolNames::load(const std::string &path) {
  if (loaded_) {
    return true;
  }
  for (const auto &row : loadTsv(path)) {
    if (row.size() < 2) {
      continue;
    }
    const std::string name = trim(row[0]);
    const std::string symbol = trim(row[1]);
    if (name.empty() || symbol.empty() || name.front() == '#') {
      continue;
    }
    if (asciiLettersOnly(name)) {
      latin_.emplace(name, symbol);
    } else {
      han_.emplace(name, symbol);
    }
  }
  loaded_ = !latin_.empty() || !han_.empty();
  return loaded_;
}

std::string SymbolNames::forInput(const std::string &input) const {
  if (input.empty() || input.size() > kMaxNameLength ||
      !asciiLettersOnly(input)) {
    return {};
  }
  auto it = latin_.find(input);
  if (it == latin_.end()) {
    it = latin_.find(asciiLower(input));
  }
  return it == latin_.end() ? std::string() : it->second;
}

std::string SymbolNames::forCandidates(const Candidates &candidates) const {
  const std::size_t limit = std::min(kLookahead, candidates.size());
  for (std::size_t index = 0; index < limit; ++index) {
    auto it = han_.find(candidates[index].text);
    if (it != han_.end()) {
      return it->second;
    }
  }
  return {};
}

std::string SymbolNames::match(const std::string &input,
                               const Candidates &candidates) const {
  std::string symbol = forInput(input);
  if (!symbol.empty()) {
    return symbol;
  }
  return forCandidates(candidates);
}

}  // namespace zg
