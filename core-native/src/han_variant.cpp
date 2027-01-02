// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/han_variant.h"

#include <algorithm>
#include <string_view>

#include "core/text.h"

namespace zg {
namespace {

/** 去掉行尾的 `\r`，兼容 CRLF 文件。 */
void stripCr(std::string &line) {
  if (!line.empty() && line.back() == '\r') {
    line.pop_back();
  }
}

/** 一行的第一个制表符之后的第一个字段，即转换目标。 */
std::string fieldAt(const std::string &line, size_t from) {
  const size_t tab = line.find('\t', from);
  return line.substr(from, tab == std::string::npos ? std::string::npos : tab - from);
}

}  // namespace

HanVariant &HanVariant::instance() {
  static HanVariant table;
  return table;
}

void HanVariant::reset() {
  t2s_ = Table{};
  s2t_ = Table{};
  loaded_ = false;
}

bool HanVariant::load(const std::string &t2sPath, const std::string &s2tPath) {
  if (loaded_) {
    return true;
  }
  Table t2s;
  Table s2t;
  if (!loadTable(t2sPath, t2s) || !loadTable(s2tPath, s2t)) {
    return false;
  }
  t2s_ = std::move(t2s);
  s2t_ = std::move(s2t);
  loaded_ = true;
  return true;
}

bool HanVariant::loadFromBuffers(std::string_view t2sData,
                                 std::string_view s2tData) {
  if (loaded_) {
    return true;
  }
  if (t2sData.empty() && s2tData.empty()) {
    return false;
  }
  Table t2s;
  Table s2t;
  if (!t2sData.empty() && !loadTableFromText(t2sData, t2s)) {
    return false;
  }
  if (!s2tData.empty() && !loadTableFromText(s2tData, s2t)) {
    return false;
  }
  t2s_ = std::move(t2s);
  s2t_ = std::move(s2t);
  loaded_ = !t2s_.entries.empty() || !s2t_.entries.empty();
  return loaded_;
}

std::string HanVariant::toSimplified(const std::string &text) const {
  return convert(text, t2s_);
}

std::string HanVariant::toTraditional(const std::string &text) const {
  return convert(text, s2t_);
}

bool HanVariant::loadTableFromText(std::string_view data, Table &table) {
  if (data.empty()) {
    return false;
  }
  size_t begin = 0;
  while (begin < data.size()) {
    size_t end = data.find('\n', begin);
    if (end == std::string_view::npos) {
      end = data.size();
    }
    std::string line(data.substr(begin, end - begin));
    begin = end + 1;
    stripCr(line);
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t tab = line.find('\t');
    if (tab == std::string::npos || tab == 0 || tab + 1 >= line.size()) {
      continue;
    }
    const std::string key = line.substr(0, tab);
    const std::string value = fieldAt(line, tab + 1);
    if (value.empty()) {
      continue;
    }
    const std::vector<std::string> chars = utf8Split(key);
    if (chars.empty()) {
      continue;
    }
    table.starts.insert(chars.front());
    table.maxChars = std::max(table.maxChars, chars.size());
    table.entries.emplace(key, value);
  }
  return !table.entries.empty();
}

bool HanVariant::loadTable(const std::string &path, Table &table) {
  const std::string data = readTextFile(path);
  return loadTableFromText(data, table);
}

std::string HanVariant::convert(const std::string &text, const Table &table) {
  if (text.empty() || table.entries.empty()) {
    return text;
  }
  const std::vector<std::string> chars = utf8Split(text);
  // 整串都没有可作转换开头的字时原样返回
  bool candidate = false;
  for (const auto &ch : chars) {
    if (table.starts.count(ch) != 0) {
      candidate = true;
      break;
    }
  }
  if (!candidate) {
    return text;
  }
  std::string out;
  out.reserve(text.size());
  size_t index = 0;
  while (index < chars.size()) {
    if (table.starts.count(chars[index]) == 0) {
      out += chars[index];
      ++index;
      continue;
    }
    // 先试最长的词条，整段对上了就整段换掉
    const size_t longest = std::min(table.maxChars, chars.size() - index);
    bool matched = false;
    for (size_t length = longest; length >= 2; --length) {
      std::string key;
      key.reserve(length * 3);
      for (size_t i = 0; i < length; ++i) {
        key += chars[index + i];
      }
      const auto hit = table.entries.find(key);
      if (hit != table.entries.end()) {
        out += hit->second;
        index += length;
        matched = true;
        break;
      }
    }
    if (matched) {
      continue;
    }
    const auto single = table.entries.find(chars[index]);
    out += single != table.entries.end() ? single->second : chars[index];
    ++index;
  }
  return out;
}

}  // namespace zg
