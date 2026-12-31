// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/literals.h"

#include <vector>

#include "core/syllable.h"
#include "core/text.h"

namespace zg {
namespace {

/** 编码里的按键（去掉分隔符与空格）。 */
std::vector<char> keyChars(const std::string &code) {
  std::vector<char> keys;
  keys.reserve(code.size());
  for (char c : code) {
    if (c != '\'' && c != ' ') {
      keys.push_back(c);
    }
  }
  return keys;
}

/** 每个音节结束在第几键；切不开时返回空。 */
std::vector<int> syllableBounds(const std::string &code, bool doublePinyin) {
  const std::vector<char> keys = keyChars(code);
  std::vector<int> bounds;
  if (keys.empty()) {
    return bounds;
  }
  if (doublePinyin) {
    // 两键一个音节；末尾正在打的半个音节不算边界
    for (size_t at = 2; at <= keys.size(); at += 2) {
      bounds.push_back(static_cast<int>(at));
    }
    return bounds;
  }
  const std::vector<std::string> syllables =
      splitFullPinyin(std::string(keys.begin(), keys.end()));
  int at = 0;
  for (const std::string &syllable : syllables) {
    at += static_cast<int>(syllable.size());
    bounds.push_back(at);
  }
  return bounds;
}

}  // namespace

int keyCount(const std::string &code) {
  int count = 0;
  for (char c : code) {
    if (c != '\'' && c != ' ') {
      ++count;
    }
  }
  return count;
}

std::string literalsText(const std::vector<Literal> &literals) {
  std::string text;
  for (const Literal &literal : literals) {
    text += literal.text;
  }
  return text;
}

bool deletesLiteral(const std::string &code,
                    const std::vector<Literal> &literals) {
  if (literals.empty()) {
    return false;
  }
  return keyCount(code) <= literals.back().keys;
}

std::string insertLiterals(const std::string &code,
                           const std::vector<Literal> &literals) {
  if (literals.empty()) {
    return code;
  }
  // 不是纯按键串（部分选字后原文上屏会带汉字）时按字节算位置会错，整段接在最后
  for (char c : code) {
    if (static_cast<unsigned char>(c) >= 0x80) {
      return code + literalsText(literals);
    }
  }
  // offsets[k] = 第 k 个键连同紧跟其后的分隔符之后的字节偏移
  std::vector<size_t> offsets;
  offsets.push_back(0);
  for (size_t at = 0; at < code.size(); ++at) {
    const char c = code[at];
    if (c == '\'' || c == ' ') {
      continue;
    }
    size_t end = at + 1;
    while (end < code.size() && (code[end] == '\'' || code[end] == ' ')) {
      ++end;
    }
    offsets.push_back(end);
  }
  const int keys = static_cast<int>(offsets.size()) - 1;
  std::string out;
  size_t cursor = 0;
  size_t index = 0;
  for (int k = 0; k <= keys; ++k) {
    const size_t end = offsets[static_cast<size_t>(k)];
    out.append(code, cursor, end - cursor);
    cursor = end;
    while (index < literals.size() && literals[index].keys <= k) {
      out += literals[index].text;
      ++index;
    }
  }
  // 位置超过编码长度的接在最后
  for (; index < literals.size(); ++index) {
    out += literals[index].text;
  }
  return out;
}

std::string splitByLiterals(const std::string &word, const std::string &code,
                            const std::vector<Literal> &literals,
                            bool doublePinyin, bool rawTailOnly) {
  if (literals.empty()) {
    return word;
  }
  if (rawTailOnly) {
    return word + literalsText(literals);
  }
  const std::vector<std::string> chars = utf8Split(word);
  const std::vector<int> bounds = syllableBounds(code, doublePinyin);
  // 音节数与字数对不上就判不出位置，整段接在最后
  if (bounds.empty() || bounds.size() != chars.size()) {
    return word + literalsText(literals);
  }
  std::string out;
  size_t from = 0;
  for (const Literal &literal : literals) {
    size_t cut = 0;
    for (const int bound : bounds) {
      if (bound <= literal.keys) {
        ++cut;
      }
    }
    cut = cut < from ? from : cut;
    cut = cut > chars.size() ? chars.size() : cut;
    for (size_t at = from; at < cut; ++at) {
      out += chars[at];
    }
    out += literal.text;
    from = cut;
  }
  for (size_t at = from; at < chars.size(); ++at) {
    out += chars[at];
  }
  return out;
}

}  // namespace zg
