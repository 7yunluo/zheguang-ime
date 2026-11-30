// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/wordset.h"

#include <algorithm>
#include <cctype>
#include <cstddef>
#include <string_view>

#include "core/text.h"

namespace zg {
namespace {

bool isSingleUtf8Char(std::string_view sv) {
  if (sv.empty() || sv.size() > 4) {
    return false;
  }
  const auto lead = static_cast<unsigned char>(sv[0]);
  size_t width = 1;
  if ((lead & 0x80) == 0) {
    width = 1;
  } else if ((lead & 0xE0) == 0xC0) {
    width = 2;
  } else if ((lead & 0xF0) == 0xE0) {
    width = 3;
  } else if ((lead & 0xF8) == 0xF0) {
    width = 4;
  }
  return width == sv.size();
}

uint32_t parsePositiveWeight(std::string_view sv) {
  if (sv.empty() || sv[0] < '0' || sv[0] > '9') {
    return 1;
  }
  uint64_t val = 0;
  for (char ch : sv) {
    if (ch < '0' || ch > '9') {
      break;
    }
    val = val * 10 + static_cast<uint64_t>(ch - '0');
    if (val > 0xFFFFFFFFull) {
      val = 0xFFFFFFFFull;
      break;
    }
  }
  return val > 0 ? static_cast<uint32_t>(val) : 1u;
}

}  // namespace

WordSet &WordSet::instance() {
  static WordSet set;
  return set;
}

bool WordSet::load(const std::string &dictYaml) {
  if (loaded_) {
    return true;
  }
  const std::string data = readTextFile(dictYaml);
  return loadFromBuffer(data);
}

bool WordSet::loadFromBuffer(std::string_view data) {
  if (loaded_) {
    return true;
  }
  if (data.empty()) {
    return false;
  }
  // 粗估词条行数（平均约 16 字节/行），避免大词库反复 rehash
  weights_.reserve(std::max<size_t>(1024, data.size() / 15));
  charReadings_.reserve(16384);

  size_t pos = 0;
  const size_t n = data.size();
  std::string keyBuf;
  keyBuf.reserve(64);
  while (pos < n) {
    size_t lineEnd = data.find('\n', pos);
    if (lineEnd == std::string_view::npos) {
      lineEnd = n;
    }
    std::string_view line = data.substr(pos, lineEnd - pos);
    pos = lineEnd + 1;
    if (!line.empty() && line.back() == '\r') {
      line.remove_suffix(1);
    }
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t tab1 = line.find('\t');
    const std::string_view word =
        (tab1 == std::string_view::npos) ? line : line.substr(0, tab1);
    if (word.empty() || word[0] == '#' || word == "---" || word == "...") {
      continue;
    }
    if (tab1 == std::string_view::npos && word.find(':') != std::string_view::npos) {
      continue;
    }

    std::string_view col1;
    std::string_view col2;
    if (tab1 != std::string_view::npos) {
      const size_t tab2 = line.find('\t', tab1 + 1);
      if (tab2 == std::string_view::npos) {
        col1 = line.substr(tab1 + 1);
      } else {
        col1 = line.substr(tab1 + 1, tab2 - tab1 - 1);
        const size_t tab3 = line.find('\t', tab2 + 1);
        col2 = (tab3 == std::string_view::npos)
                   ? line.substr(tab2 + 1)
                   : line.substr(tab2 + 1, tab3 - tab2 - 1);
      }
    }

    const uint32_t weight = parsePositiveWeight(col2);
    keyBuf.assign(word.data(), word.size());
    auto [it, inserted] = weights_.emplace(keyBuf, weight);
    if (!inserted && weight > it->second) {
      it->second = weight;
    }
    if (tab1 != std::string_view::npos && !col1.empty() &&
        isSingleUtf8Char(word) && col1.find(' ') == std::string_view::npos) {
      auto &list = charReadings_[keyBuf];
      if (std::find(list.begin(), list.end(), col1) == list.end()) {
        list.emplace_back(col1.data(), col1.size());
      }
    }
  }
  loaded_ = !weights_.empty();
  return loaded_;
}

bool WordSet::contains(const std::string &word) const {
  return !weights_.empty() && weights_.find(word) != weights_.end();
}

int WordSet::weightOf(const std::string &word) const {
  const auto found = weights_.find(word);
  return found == weights_.end() ? 0 : static_cast<int>(found->second);
}

bool WordSet::hasReading(const std::string &word,
                         const std::string &pinyin) const {
  const auto found = charReadings_.find(word);
  if (found == charReadings_.end()) {
    return false;
  }
  return std::find(found->second.begin(), found->second.end(), pinyin) !=
         found->second.end();
}

}  // namespace zg
