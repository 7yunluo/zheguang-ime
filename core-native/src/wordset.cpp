// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/wordset.h"

#include <algorithm>
#include <cctype>
#include <cstddef>
#include <string_view>

#include "core/syllable.h"
#include "core/text.h"

namespace zg {
namespace {

size_t utf8CharWidth(unsigned char lead) {
  if ((lead & 0x80) == 0) return 1;
  if ((lead & 0xE0) == 0xC0) return 2;
  if ((lead & 0xF0) == 0xE0) return 3;
  if ((lead & 0xF8) == 0xF0) return 4;
  return 1;
}

bool isSingleUtf8Char(std::string_view sv) {
  if (sv.empty() || sv.size() > 4) {
    return false;
  }
  return utf8CharWidth(static_cast<unsigned char>(sv[0])) == sv.size();
}

bool isTwoUtf8Chars(std::string_view sv) {
  if (sv.size() < 2 || sv.size() > 8) {
    return false;
  }
  const size_t w1 = utf8CharWidth(static_cast<unsigned char>(sv[0]));
  if (w1 >= sv.size()) {
    return false;
  }
  const size_t w2 = utf8CharWidth(static_cast<unsigned char>(sv[w1]));
  return w1 + w2 == sv.size();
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

std::string normalizeSingleSyllable(std::string_view raw) {
  std::string lower;
  lower.reserve(raw.size());
  for (char c : raw) {
    if (c >= 'A' && c <= 'Z') {
      lower.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if (c >= 'a' && c <= 'z') {
      lower.push_back(c);
    }
  }
  if (lower.empty()) return {};
  return canonicalFullPinyin(lower);
}

/** 音节到紧凑 1..1023 编号的映射（用于二字词末音节零堆分配位打包）。 */
uint16_t syllableCompactId(const std::string &canonSyl) {
  static const std::unordered_map<std::string, uint16_t> kTable = [] {
    std::unordered_map<std::string, uint16_t> m;
    const auto &list = fullPinyinSyllables();
    m.reserve(list.size() * 2);
    uint16_t id = 1;
    for (const auto &s : list) {
      const std::string c = canonicalFullPinyin(s);
      if (m.find(c) == m.end() && id < 1023) {
        m.emplace(c, id++);
      }
    }
    return m;
  }();
  const auto it = kTable.find(canonSyl);
  return it == kTable.end() ? 0 : it->second;
}

bool packedContainsId(uint64_t packed, uint16_t id) {
  for (int shift = 0; shift < 60; shift += 10) {
    const uint16_t slot = static_cast<uint16_t>((packed >> shift) & 0x3FFu);
    if (slot == 0) return false;
    if (slot == id) return true;
  }
  return false;
}

bool packInsertId(uint64_t *packed, uint16_t id) {
  for (int shift = 0; shift < 60; shift += 10) {
    const uint16_t slot = static_cast<uint16_t>((*packed >> shift) & 0x3FFu);
    if (slot == id) return true;
    if (slot == 0) {
      *packed |= (static_cast<uint64_t>(id) << shift);
      return true;
    }
  }
  return false;
}

}  // namespace

WordSet &WordSet::instance() {
  static WordSet set;
  return set;
}

void WordSet::reset() {
  loaded_ = false;
  weights_.clear();
  charReadingWeights_.clear();
  word2LastReadings_.clear();
  word2LastReadingsOverflow_.clear();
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
  // 按输入规模保守预估词条行数，避免 Android 侧极小正反问词典片段反复预分配 16K 哈希桶
  const size_t estRows = std::max<size_t>(8, data.size() / 15);
  weights_.reserve(estRows);
  if (data.size() >= 4096) {
    charReadingWeights_.reserve(std::min<size_t>(16384, estRows));
    word2LastReadings_.reserve(estRows / 2);
  }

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

    if (tab1 != std::string_view::npos && !col1.empty()) {
      if (isSingleUtf8Char(word) && col1.find(' ') == std::string_view::npos) {
        const std::string normSyl = normalizeSingleSyllable(col1);
        if (!normSyl.empty()) {
          auto &list = charReadingWeights_[keyBuf];
          bool found = false;
          for (auto &pair : list) {
            if (pair.first == normSyl) {
              if (weight > pair.second) {
                pair.second = weight;
              }
              found = true;
              break;
            }
          }
          if (!found) {
            list.emplace_back(normSyl, weight);
          }
        }
      } else if (isTwoUtf8Chars(word)) {
        const size_t lastSp = col1.rfind(' ');
        if (lastSp != std::string_view::npos && lastSp + 1 < col1.size()) {
          const std::string lastSyl =
              normalizeSingleSyllable(col1.substr(lastSp + 1));
          if (!lastSyl.empty()) {
            const uint16_t id = syllableCompactId(lastSyl);
            if (id != 0) {
              uint64_t &packed = word2LastReadings_[keyBuf];
              if (!packInsertId(&packed, id)) {
                auto &ov = word2LastReadingsOverflow_[keyBuf];
                if (std::find(ov.begin(), ov.end(), lastSyl) == ov.end()) {
                  ov.push_back(lastSyl);
                }
              }
            } else {
              auto &ov = word2LastReadingsOverflow_[keyBuf];
              if (std::find(ov.begin(), ov.end(), lastSyl) == ov.end()) {
                ov.push_back(lastSyl);
              }
            }
          }
        }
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

int WordSet::weightOfReading(const std::string &word,
                             const std::string &pinyin) const {
  if (word.empty()) return 0;
  if (isSingleUtf8Char(word) && !pinyin.empty()) {
    const auto found = charReadingWeights_.find(word);
    if (found != charReadingWeights_.end()) {
      const std::string normSyl = normalizeSingleSyllable(pinyin);
      if (normSyl.empty()) return weightOf(word);
      for (const auto &pair : found->second) {
        if (pair.first == normSyl) {
          return static_cast<int>(pair.second);
        }
      }
      return 0;
    }
  }
  return weightOf(word);
}

bool WordSet::hasReading(const std::string &word,
                         const std::string &pinyin) const {
  const auto found = charReadingWeights_.find(word);
  if (found == charReadingWeights_.end()) {
    return false;
  }
  const std::string normSyl = normalizeSingleSyllable(pinyin);
  if (normSyl.empty()) return false;
  for (const auto &pair : found->second) {
    if (pair.first == normSyl) {
      return true;
    }
  }
  return false;
}

std::vector<std::string> WordSet::readingsOf(const std::string &ch) const {
  const auto found = charReadingWeights_.find(ch);
  if (found == charReadingWeights_.end()) {
    return {};
  }
  std::vector<std::string> out;
  out.reserve(found->second.size());
  for (const auto &pair : found->second) {
    out.push_back(pair.first);
  }
  return out;
}

bool WordSet::isRarePolyphoneReading(const std::string &ch,
                                     const std::string &pinyin) const {
  if (!loaded_ || !isSingleUtf8Char(ch) || pinyin.empty()) {
    return false;
  }
  const int maxW = weightOf(ch);
  if (maxW <= 0) {
    return false;
  }
  const int readW = weightOfReading(ch, pinyin);
  return static_cast<uint64_t>(std::max(0, readW)) * 5ull <
         static_cast<uint64_t>(maxW);
}

bool WordSet::hasWordEndingWithReading(const std::string &word,
                                       const std::string &lastSyllable) const {
  if (!loaded_ || word.empty() || lastSyllable.empty()) {
    return false;
  }
  const std::string normSyl = normalizeSingleSyllable(lastSyllable);
  if (normSyl.empty()) {
    return false;
  }
  const uint16_t id = syllableCompactId(normSyl);
  if (id != 0) {
    const auto it = word2LastReadings_.find(word);
    if (it != word2LastReadings_.end() && packedContainsId(it->second, id)) {
      return true;
    }
  }
  const auto ovIt = word2LastReadingsOverflow_.find(word);
  if (ovIt != word2LastReadingsOverflow_.end()) {
    return std::find(ovIt->second.begin(), ovIt->second.end(), normSyl) !=
           ovIt->second.end();
  }
  return false;
}

bool WordSet::hasCompoundReading(const std::string &prevChar,
                                 const std::string &ch,
                                 const std::string &lastSyllable) const {
  if (prevChar.empty() || ch.empty()) return false;
  return hasWordEndingWithReading(prevChar + ch, lastSyllable);
}

}  // namespace zg
