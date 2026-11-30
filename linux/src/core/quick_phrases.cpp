// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "quick_phrases.h"

#include "core/text.h"

namespace zg {
namespace {

// 名称与内容之间的分隔符。
constexpr char kField = '\t';
// 两条短语之间的分隔符。
constexpr char kItem = '\n';
// 没填名称时最多借用内容开头几个字。
constexpr size_t kTitleFallback = 10;

/** 换行、制表符与反斜杠转义成能放进一行的写法。 */
std::string escapeField(const std::string &value) {
  std::string result;
  result.reserve(value.size());
  for (char ch : value) {
    switch (ch) {
      case '\\':
        result += "\\\\";
        break;
      case '\n':
        result += "\\n";
        break;
      case '\t':
        result += "\\t";
        break;
      default:
        result.push_back(ch);
        break;
    }
  }
  return result;
}

/** 还原 [escapeField] 写下的转义。 */
std::string unescapeField(const std::string &value) {
  std::string result;
  result.reserve(value.size());
  for (size_t i = 0; i < value.size();) {
    if (value[i] == '\\' && i + 1 < value.size()) {
      switch (value[i + 1]) {
        case 'n':
          result.push_back('\n');
          break;
        case 't':
          result.push_back('\t');
          break;
        case '\\':
          result.push_back('\\');
          break;
        default:
          result.push_back(value[i + 1]);
          break;
      }
      i += 2;
    } else {
      result.push_back(value[i]);
      ++i;
    }
  }
  return result;
}

}  // namespace

std::vector<QuickPhrase> parseQuickPhrases(const std::string &stored) {
  std::vector<QuickPhrase> phrases;
  if (stored.empty()) {
    return phrases;
  }
  for (const auto &line : splitKeepEmpty(stored, kItem)) {
    const auto cut = line.find(kField);
    if (cut == std::string::npos) {
      // 老格式只有一列，整行都算内容
      const auto content = unescapeField(line);
      if (!content.empty()) {
        phrases.push_back({std::string(), content});
      }
      continue;
    }
    const auto label = unescapeField(line.substr(0, cut));
    const auto content = unescapeField(line.substr(cut + 1));
    if (content.empty()) {
      continue;
    }
    phrases.push_back({label, content});
  }
  return phrases;
}

std::string formatQuickPhrases(const std::vector<QuickPhrase> &phrases) {
  std::string result;
  bool first = true;
  for (const auto &phrase : phrases) {
    if (phrase.content.empty()) {
      continue;
    }
    if (!first) {
      result.push_back(kItem);
    }
    first = false;
    result += escapeField(phrase.label);
    result.push_back(kField);
    result += escapeField(phrase.content);
  }
  return result;
}

std::string quickPhraseTitle(const QuickPhrase &phrase) {
  if (!trim(phrase.label).empty()) {
    return phrase.label;
  }
  std::string firstLine = phrase.content;
  const auto breakAt = firstLine.find_first_of("\r\n");
  if (breakAt != std::string::npos) {
    firstLine.resize(breakAt);
  }
  firstLine = trim(firstLine);
  const auto chars = utf8Split(firstLine);
  if (chars.size() <= kTitleFallback) {
    return firstLine;
  }
  std::string title;
  for (size_t i = 0; i < kTitleFallback; ++i) {
    title += chars[i];
  }
  return title;
}

std::string cleanQuickPhraseLabel(const std::string &value) {
  std::string result = value;
  for (auto &ch : result) {
    if (ch == '\n' || ch == '\r' || ch == kField) {
      ch = ' ';
    }
  }
  return trim(result);
}

std::string cleanQuickPhraseContent(const std::string &value) {
  std::string result;
  result.reserve(value.size());
  for (size_t i = 0; i < value.size(); ++i) {
    if (value[i] == '\r') {
      result.push_back('\n');
      if (i + 1 < value.size() && value[i + 1] == '\n') {
        ++i;
      }
    } else {
      result.push_back(value[i]);
    }
  }
  return trim(result);
}

}  // namespace zg
