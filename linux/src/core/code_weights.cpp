// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/code_weights.h"

#include <algorithm>
#include <cctype>
#include <cstddef>
#include <string_view>

#include "core/text.h"

namespace zg {
namespace {

// 哈希只留 31 位，保证排序与二分用同一个口径。
constexpr uint32_t kHashMask = 0x7fffffffu;

// FNV-1a，同一串读音每次都落同一格。
uint32_t hashOf(std::string_view code) {
  uint32_t hash = 2166136261u;
  for (char ch : code) {
    hash ^= static_cast<uint32_t>(static_cast<unsigned char>(ch));
    hash *= 16777619u;
  }
  return hash & kHashMask;
}

// 边跳过分隔符边计算 FNV-1a，零堆分配。
bool hashFlattened(std::string_view code, uint32_t &outHash) {
  uint32_t hash = 2166136261u;
  bool any = false;
  for (char ch : code) {
    if (ch == ' ' || ch == '\t' || ch == '\'') {
      continue;
    }
    hash ^= static_cast<uint32_t>(static_cast<unsigned char>(ch));
    hash *= 16777619u;
    any = true;
  }
  outHash = hash & kHashMask;
  return any;
}

bool parseExactUint32(std::string_view text, uint32_t &out) {
  if (text.empty()) {
    return false;
  }
  uint64_t val = 0;
  for (char ch : text) {
    if (ch < '0' || ch > '9') {
      return false;
    }
    val = val * 10 + static_cast<uint64_t>(ch - '0');
    if (val > 0xFFFFFFFFull) {
      val = 0xFFFFFFFFull;
    }
  }
  out = static_cast<uint32_t>(val);
  return true;
}

}  // namespace

CodeWeights &CodeWeights::instance() {
  static CodeWeights weights;
  return weights;
}

bool CodeWeights::load(const std::string &dictYaml) {
  if (loaded_) {
    return true;
  }
  const std::string data = readTextFile(dictYaml);
  return loadFromBuffer(data);
}

bool CodeWeights::loadFromBuffer(std::string_view data) {
  if (loaded_) {
    return true;
  }
  if (data.empty()) {
    return false;
  }
  entries_.clear();
  entries_.reserve(std::max<size_t>(1024, data.size() / 24));

  size_t pos = 0;
  const size_t n = data.size();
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
    if (tab1 == std::string_view::npos) {
      continue;
    }
    const size_t tab2 = line.find('\t', tab1 + 1);
    if (tab2 == std::string_view::npos) {
      continue;
    }
    const size_t tab3 = line.find('\t', tab2 + 1);
    const std::string_view col2 = (tab3 == std::string_view::npos)
                                      ? line.substr(tab2 + 1)
                                      : line.substr(tab2 + 1, tab3 - tab2 - 1);
    uint32_t weight = 0;
    if (!parseExactUint32(col2, weight) ||
        weight < static_cast<uint32_t>(kMinWeight)) {
      continue;
    }
    const std::string_view col1 = line.substr(tab1 + 1, tab2 - tab1 - 1);
    uint32_t h = 0;
    if (!hashFlattened(col1, h)) {
      continue;
    }
    entries_.emplace_back(h, weight);
  }
  if (entries_.empty()) {
    return false;
  }
  // 同哈希按权重降序，方便原地去重只保留最大词频
  std::sort(entries_.begin(), entries_.end(),
            [](const auto &a, const auto &b) {
              if (a.first != b.first) return a.first < b.first;
              return a.second > b.second;
            });
  size_t writeIdx = 0;
  for (size_t i = 0; i < entries_.size(); ++i) {
    if (writeIdx == 0 || entries_[i].first != entries_[writeIdx - 1].first) {
      entries_[writeIdx++] = entries_[i];
    }
  }
  entries_.resize(writeIdx);
  loaded_ = !entries_.empty();
  return loaded_;
}

int CodeWeights::weightOf(const std::string &code) const {
  if (entries_.empty() || code.empty()) {
    return 0;
  }
  const uint32_t hash = hashOf(code);
  auto low = entries_.begin();
  auto high = entries_.end();
  while (low != high) {
    const auto middle = low + (high - low) / 2;
    if (middle->first < hash) {
      low = middle + 1;
    } else if (middle->first > hash) {
      high = middle;
    } else {
      return static_cast<int>(middle->second);
    }
  }
  return 0;
}

}  // namespace zg
