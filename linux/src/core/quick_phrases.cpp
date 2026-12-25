// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "quick_phrases.h"

#include <filesystem>
#include <fstream>
#include <system_error>

#include "core/han_variant.h"
#include "core/paths.h"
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

std::string stripQuickPhraseParts(
    const std::string &committed,
    const std::vector<std::string> &pickedQuickPhrases) {
  if (committed.empty() || pickedQuickPhrases.empty()) {
    return committed;
  }
  std::string remaining = committed;
  size_t searchFrom = 0;
  for (const auto &part : pickedQuickPhrases) {
    if (part.empty()) {
      continue;
    }
    const size_t pos = remaining.find(part, searchFrom);
    if (pos != std::string::npos) {
      remaining.erase(pos, part.size());
      searchFrom = pos;
    }
  }
  return remaining;
}

namespace {

std::string schemaSuffixOf(const std::string &schemaId) {
  if (schemaId == "zheguang_flypy") {
    return "flypy";
  }
  if (schemaId == "zheguang_ziranma") {
    return "ziranma";
  }
  if (schemaId == "zheguang_microsoft") {
    return "microsoft";
  }
  return "pinyin";
}

std::string normalizeQuickPhraseCode(const std::string &raw) {
  std::string out;
  out.reserve(raw.size());
  for (unsigned char byte : raw) {
    char ch = static_cast<char>(byte);
    if (ch == ' ' || ch == '\t' || ch == '\'' || ch == '\r' || ch == '\n') {
      continue;
    }
    if (ch >= 'A' && ch <= 'Z') {
      ch = static_cast<char>(ch - 'A' + 'a');
    }
    out.push_back(ch);
  }
  return out;
}

bool codeMatchesTable(const std::set<std::string> &tableCodes,
                      const std::string &normInput) {
  for (const auto &entryCode : tableCodes) {
    if (entryCode == normInput || startsWith(normInput, entryCode)) {
      return true;
    }
  }
  return false;
}

}  // namespace

QuickPhraseLookup &QuickPhraseLookup::instance() {
  static QuickPhraseLookup lookup;
  return lookup;
}

void QuickPhraseLookup::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  tablesBySuffix_.clear();
}

void QuickPhraseLookup::reloadLocked(TableCache &cache,
                                     const std::string &path) {
  const std::filesystem::path fsPath = utf8Path(path);
  std::error_code ec;
  const bool exists = std::filesystem::is_regular_file(fsPath, ec);
  int64_t mtimeTicks = 0;
  uintmax_t fileSize = 0;
  if (exists && !ec) {
    const auto ft = std::filesystem::last_write_time(fsPath, ec);
    if (!ec) {
      mtimeTicks = static_cast<int64_t>(ft.time_since_epoch().count());
    }
    ec.clear();
    const auto sz = std::filesystem::file_size(fsPath, ec);
    if (!ec) {
      fileSize = sz;
    }
  }
  if (cache.path == path && cache.exists == exists &&
      cache.mtimeTicks == mtimeTicks && cache.fileSize == fileSize) {
    return;
  }
  cache.path = path;
  cache.exists = exists;
  cache.mtimeTicks = mtimeTicks;
  cache.fileSize = fileSize;
  cache.codesByWord.clear();
  if (!exists) {
    return;
  }
  std::ifstream input(fsPath, std::ios::binary);
  if (!input) {
    return;
  }
  const auto &hv = HanVariant::instance();
  const bool hvLoaded = hv.loaded();
  std::string line;
  while (std::getline(input, line)) {
    if (!line.empty() && line.back() == '\r') {
      line.pop_back();
    }
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t tab1 = line.find('\t');
    if (tab1 == std::string::npos || tab1 == 0) {
      continue;
    }
    const size_t tab2 = line.find('\t', tab1 + 1);
    const std::string word = trim(line.substr(0, tab1));
    const std::string code = normalizeQuickPhraseCode(
        tab2 == std::string::npos ? line.substr(tab1 + 1)
                                  : line.substr(tab1 + 1, tab2 - tab1 - 1));
    if (word.empty() || code.empty()) {
      continue;
    }
    cache.codesByWord[word].insert(code);
    if (hvLoaded) {
      const std::string simp = hv.toSimplified(word);
      if (!simp.empty() && simp != word) {
        cache.codesByWord[simp].insert(code);
      }
    }
  }
}

bool QuickPhraseLookup::matches(const std::string &schemaId,
                                const std::string &code,
                                const std::string &text) {
  const std::string normCode = normalizeQuickPhraseCode(code);
  const std::string cleanText = trim(text);
  if (normCode.empty() || cleanText.empty()) {
    return false;
  }
  const std::string suffix = schemaSuffixOf(schemaId);
  const std::string path = userDir() + "/quick_phrase_" + suffix + ".txt";

  std::lock_guard<std::mutex> lock(mutex_);
  TableCache &cache = tablesBySuffix_[suffix];
  reloadLocked(cache, path);
  if (cache.codesByWord.empty()) {
    return false;
  }
  if (const auto it = cache.codesByWord.find(cleanText);
      it != cache.codesByWord.end() &&
      codeMatchesTable(it->second, normCode)) {
    return true;
  }
  const auto &hv = HanVariant::instance();
  if (hv.loaded()) {
    const std::string simp = hv.toSimplified(cleanText);
    if (!simp.empty() && simp != cleanText) {
      if (const auto it = cache.codesByWord.find(simp);
          it != cache.codesByWord.end() &&
          codeMatchesTable(it->second, normCode)) {
        return true;
      }
    }
  }
  return false;
}

}  // namespace zg
