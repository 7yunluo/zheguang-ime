// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "quick_phrases.h"

#include <algorithm>
#include <atomic>
#include <filesystem>
#include <fstream>
#include <limits>
#include <mutex>
#include <system_error>
#include <unordered_map>

#include "core/han_variant.h"
#include "core/paths.h"
#include "core/schema_kind.h"
#include "core/sentence_guess_scorer.h"
#include "core/syllable.h"
#include "core/text.h"

namespace zg {
namespace {

// 名称与内容之间的分隔符。
constexpr char kField = '\t';
// 两条短语之间的分隔符。
constexpr char kItem = '\n';
// 没填名称时最多借用内容开头几个字。
constexpr size_t kTitleFallback = 10;
// 候选栏上一条快捷短语最多显示这么多字（对齐安卓端 QuickPhraseTyping.MAX_DISPLAY_CHARS）。
constexpr size_t kMaxDisplayChars = 24;

struct QuickPhraseLexiconData {
  std::mutex mutex;
  bool loaded = false;
  uint64_t version = 0;
  size_t maxWordLen = 2;
  std::unordered_map<std::string, std::string> chars;
  std::unordered_map<std::string, std::vector<std::string>> words;
};

QuickPhraseLexiconData &quickPhraseLexicon() {
  static QuickPhraseLexiconData data;
  return data;
}

uint64_t currentLexiconVersion() {
  auto &lex = quickPhraseLexicon();
  std::lock_guard<std::mutex> lock(lex.mutex);
  return lex.version;
}

bool isWhitespaceCodepoint(uint32_t cp) {
  return cp == ' ' || cp == '\t' || cp == '\n' || cp == '\r' || cp == '\f' ||
         cp == '\v' || cp == 0x00A0 || cp == 0x3000;
}

bool isAsciiAlnumCp(uint32_t cp) {
  return (cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') ||
         (cp >= '0' && cp <= '9');
}

bool isSkipNonLetterOrDigit(uint32_t cp) {
  if (cp == 0) {
    return true;
  }
  if (cp < 0x80) {
    return !isAsciiAlnumCp(cp);
  }
  if (isWhitespaceCodepoint(cp)) {
    return true;
  }
  // CJK 标点、通用标点与符号、Emoji、变体选择符、全角标点
  if ((cp >= 0x2000 && cp <= 0x2BFF) || (cp >= 0x3000 && cp <= 0x303F) ||
      (cp >= 0xFE00 && cp <= 0xFE6F) || (cp >= 0xFF00 && cp <= 0xFF0F) ||
      (cp >= 0xFF1A && cp <= 0xFF20) || (cp >= 0xFF3B && cp <= 0xFF40) ||
      (cp >= 0xFF5B && cp <= 0xFF65) || (cp >= 0x1F000 && cp <= 0x1FAFF) ||
      (cp >= 0xE0000 && cp <= 0xE007F)) {
    return true;
  }
  return false;
}

uint64_t parseWeight(std::string_view sv) {
  uint64_t w = 0;
  for (char c : sv) {
    if (c >= '0' && c <= '9') {
      w = w * 10u + static_cast<uint64_t>(c - '0');
    } else if (c == '\t' || c == ' ') {
      break;
    } else {
      break;
    }
  }
  return w;
}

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

std::string quickPhraseDisplay(const std::string &text) {
  std::string flat;
  flat.reserve(text.size());
  bool prevSpace = true;
  for (const std::string &ch : utf8Split(text)) {
    const uint32_t cp = utf8Codepoint(ch);
    if (isWhitespaceCodepoint(cp)) {
      if (!prevSpace) {
        flat.push_back(' ');
        prevSpace = true;
      }
    } else {
      flat += ch;
      prevSpace = false;
    }
  }
  while (!flat.empty() && flat.back() == ' ') {
    flat.pop_back();
  }
  const auto chars = utf8Split(flat);
  if (chars.size() <= kMaxDisplayChars) {
    return flat;
  }
  std::string truncated;
  for (size_t i = 0; i < kMaxDisplayChars; ++i) {
    truncated += chars[i];
  }
  truncated += "\xE2\x80\xA6";  // …
  return truncated;
}

bool loadQuickPhraseLexiconFromDictBuffer(std::string_view data) {
  if (data.empty()) {
    return false;
  }
  std::unordered_map<std::string, std::pair<uint64_t, std::string>> bestChars;
  std::unordered_map<std::string, std::pair<uint64_t, std::vector<std::string>>>
      bestWords;
  bestChars.reserve(10000);
  bestWords.reserve(65536);

  size_t pos = 0;
  const size_t n = data.size();
  while (pos < n) {
    size_t end = data.find('\n', pos);
    if (end == std::string_view::npos) {
      end = n;
    }
    std::string_view line = data.substr(pos, end - pos);
    pos = end + 1;
    if (!line.empty() && line.back() == '\r') {
      line.remove_suffix(1);
    }
    if (line.empty() || line[0] == '#' || line == "---" || line == "...") {
      continue;
    }
    const size_t tab1 = line.find('\t');
    if (tab1 == std::string_view::npos || tab1 == 0) {
      continue;
    }
    const size_t tab2 = line.find('\t', tab1 + 1);
    const std::string word(line.substr(0, tab1));
    const std::string_view col1 =
        (tab2 == std::string_view::npos)
            ? line.substr(tab1 + 1)
            : line.substr(tab1 + 1, tab2 - tab1 - 1);
    if (col1.empty()) {
      continue;
    }
    const uint64_t weight =
        (tab2 == std::string_view::npos) ? 0u : parseWeight(line.substr(tab2 + 1));

    const size_t charLen = utf8Length(word);
    if (charLen == 0 || charLen > 8) {
      continue;
    }
    if (charLen == 1) {
      if (col1.find(' ') != std::string_view::npos) {
        continue;
      }
      const std::string syl =
          canonicalFullPinyin(asciiLetters(std::string(col1)));
      if (syl.empty()) {
        continue;
      }
      auto [it, inserted] = bestChars.emplace(word, std::make_pair(weight, syl));
      if (!inserted && weight > it->second.first) {
        it->second = {weight, syl};
      }
    } else {
      std::vector<std::string> syls;
      syls.reserve(charLen);
      size_t sp = 0;
      bool ok = true;
      while (sp < col1.size()) {
        while (sp < col1.size() && col1[sp] == ' ') {
          ++sp;
        }
        if (sp >= col1.size()) {
          break;
        }
        size_t ep = col1.find(' ', sp);
        if (ep == std::string_view::npos) {
          ep = col1.size();
        }
        const std::string syl = canonicalFullPinyin(
            asciiLetters(std::string(col1.substr(sp, ep - sp))));
        sp = ep;
        if (syl.empty()) {
          ok = false;
          break;
        }
        syls.push_back(syl);
      }
      if (!ok || syls.size() != charLen) {
        continue;
      }
      auto [it, inserted] =
          bestWords.emplace(word, std::make_pair(weight, std::move(syls)));
      if (!inserted && weight > it->second.first) {
        it->second = {weight, std::move(syls)};
      }
    }
  }

  if (bestChars.empty()) {
    return false;
  }

  // 与 dict/build_pinyin_lexicon.py 的 DEFAULT_READING_OVERRIDES 保持一致
  bestChars["\xE8\xA1\x8C"] = {std::numeric_limits<uint64_t>::max(), "xing"};   // 行
  bestChars["\xE7\xB3\xBB"] = {std::numeric_limits<uint64_t>::max(), "xi"};     // 系
  bestChars["\xE7\x9B\x9B"] = {std::numeric_limits<uint64_t>::max(), "sheng"};  // 盛
  bestChars["\xE7\x86\x9F"] = {std::numeric_limits<uint64_t>::max(), "shu"};    // 熟

  std::unordered_map<std::string, std::string> chars;
  chars.reserve(bestChars.size());
  for (auto &[ch, val] : bestChars) {
    chars.emplace(ch, std::move(val.second));
  }

  std::unordered_map<std::string, std::vector<std::string>> words;
  words.reserve(bestWords.size() / 8 + 64);
  size_t maxWordLen = 2;
  for (auto &[word, val] : bestWords) {
    const auto splitChars = utf8Split(word);
    if (splitChars.size() != val.second.size()) {
      continue;
    }
    bool sameAsDefaults = true;
    for (size_t i = 0; i < splitChars.size(); ++i) {
      const auto cit = chars.find(splitChars[i]);
      if (cit == chars.end() || cit->second != val.second[i]) {
        sameAsDefaults = false;
        break;
      }
    }
    if (sameAsDefaults) {
      continue;
    }
    maxWordLen = std::max(maxWordLen, splitChars.size());
    words.emplace(word, std::move(val.second));
  }

  auto &lex = quickPhraseLexicon();
  std::lock_guard<std::mutex> lock(lex.mutex);
  lex.chars = std::move(chars);
  lex.words = std::move(words);
  lex.maxWordLen = maxWordLen;
  lex.loaded = true;
  ++lex.version;
  return true;
}

void resetQuickPhraseLexiconForTest() {
  auto &lex = quickPhraseLexicon();
  std::lock_guard<std::mutex> lock(lex.mutex);
  lex.chars.clear();
  lex.words.clear();
  lex.maxWordLen = 2;
  lex.loaded = false;
  ++lex.version;
}

std::string quickPhrasePinyinOfHan(const std::string &han) {
  if (han.empty()) {
    return {};
  }
  const auto &hv = HanVariant::instance();
  const std::string simp = hv.loaded() ? hv.toSimplified(han) : han;
  const auto chars = utf8Split(simp);
  if (chars.empty()) {
    return {};
  }

  auto &lex = quickPhraseLexicon();
  std::lock_guard<std::mutex> lock(lex.mutex);
  if (lex.loaded) {
    if (chars.size() >= 2) {
      if (const auto wit = lex.words.find(simp); wit != lex.words.end()) {
        std::string out;
        for (size_t i = 0; i < wit->second.size(); ++i) {
          if (i > 0) out.push_back(' ');
          out += wit->second[i];
        }
        return out;
      }
    }
    std::vector<std::string> result;
    result.reserve(chars.size());
    size_t idx = 0;
    while (idx < chars.size()) {
      const size_t maxLen = std::min(lex.maxWordLen, chars.size() - idx);
      size_t matched = 0;
      for (size_t len = maxLen; len >= 2; --len) {
        std::string part;
        for (size_t k = 0; k < len; ++k) {
          part += chars[idx + k];
        }
        const auto wit = lex.words.find(part);
        if (wit != lex.words.end()) {
          for (const auto &syl : wit->second) {
            result.push_back(syl);
          }
          matched = len;
          break;
        }
      }
      if (matched > 0) {
        idx += matched;
        continue;
      }
      const auto cit = lex.chars.find(chars[idx]);
      if (cit == lex.chars.end()) {
        return {};
      }
      result.push_back(cit->second);
      ++idx;
    }
    std::string out;
    for (size_t i = 0; i < result.size(); ++i) {
      if (i > 0) out.push_back(' ');
      out += result[i];
    }
    return out;
  }

  // 回退：测试未加载完整词典但加载了 CharReadings 时仍可按单字读音解析
  const auto &readings = CharReadings::instance();
  if (!readings.loaded()) {
    return {};
  }
  std::string out;
  for (size_t i = 0; i < chars.size(); ++i) {
    const auto list = readings.readingsOf(utf8Codepoint(chars[i]));
    if (list.empty()) {
      return {};
    }
    if (i > 0) out.push_back(' ');
    out += list.front();
  }
  return out;
}

std::string quickPhraseCodeOf(const std::string &title,
                              const std::string &schemaId) {
  if (title.empty()) {
    return {};
  }
  struct Token {
    bool isAscii = false;
    std::string text;
  };
  const auto chars = utf8Split(title);
  std::vector<Token> tokens;
  size_t i = 0;
  while (i < chars.size()) {
    const uint32_t cp = utf8Codepoint(chars[i]);
    if (isSkipNonLetterOrDigit(cp)) {
      ++i;
      continue;
    }
    const bool ascii = isAsciiAlnumCp(cp);
    std::string part;
    while (i < chars.size()) {
      const uint32_t cur = utf8Codepoint(chars[i]);
      if (isSkipNonLetterOrDigit(cur) || isAsciiAlnumCp(cur) != ascii) {
        break;
      }
      if (ascii) {
        char c = static_cast<char>(cur);
        if (c >= 'A' && c <= 'Z') {
          c = static_cast<char>(c - 'A' + 'a');
        }
        part.push_back(c);
      } else {
        part += chars[i];
      }
      ++i;
    }
    if (!part.empty()) {
      tokens.push_back({ascii, std::move(part)});
    }
  }
  if (tokens.empty()) {
    return {};
  }

  // 纯五笔：避免劫持 1 码一级简码或超过 4 码；仅放行 2..4 位纯字母缩写，汉字五笔码交由 quick_phrase_wubi86.txt
  if (isPureWubiSchema(schemaId)) {
    if (tokens.size() == 1 && tokens[0].isAscii &&
        tokens[0].text.size() >= 2 && tokens[0].text.size() <= 4) {
      for (char ch : tokens[0].text) {
        if (ch < 'a' || ch > 'z') {
          return {};
        }
      }
      return tokens[0].text;
    }
    return {};
  }

  const bool doublePinyin = isDoublePinyinSchema(schemaId);
  std::string code;
  for (const auto &tok : tokens) {
    if (tok.isAscii) {
      code += tok.text;
      continue;
    }
    const std::string py = quickPhrasePinyinOfHan(tok.text);
    if (py.empty()) {
      return {};
    }
    for (const std::string &syl : split(py, ' ')) {
      const std::string canon = canonicalFullPinyin(syl);
      if (canon.empty()) {
        return {};
      }
      if (doublePinyin) {
        const std::string dp = encodeDoublePinyin(canon, schemaId);
        if (dp.empty()) {
          return {};
        }
        code += dp;
      } else {
        code += canon;
      }
    }
  }
  return code;
}

std::vector<QuickPhraseEntry> indexQuickPhrases(
    const std::vector<QuickPhrase> &phrases, const std::string &schemaId) {
  std::vector<QuickPhraseEntry> entries;
  entries.reserve(phrases.size());
  for (const auto &phrase : phrases) {
    if (phrase.content.empty()) {
      continue;
    }
    const std::string code = quickPhraseCodeOf(phrase.label, schemaId);
    if (code.empty()) {
      continue;
    }
    entries.push_back(
        {code, quickPhraseDisplay(phrase.content), phrase.content});
  }
  return entries;
}

namespace {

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

bool readFileStamp(const std::string &path, bool &exists, int64_t &mtimeTicks,
                   uintmax_t &fileSize) {
  const std::filesystem::path fsPath = utf8Path(path);
  std::error_code ec;
  exists = std::filesystem::is_regular_file(fsPath, ec);
  mtimeTicks = 0;
  fileSize = 0;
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
  return exists;
}

}  // namespace

std::vector<QuickPhraseEntry> matchQuickPhrases(
    const std::vector<QuickPhraseEntry> &entries, const std::string &input) {
  if (entries.empty() || input.empty()) {
    return {};
  }
  const std::string typed = normalizeQuickPhraseCode(input);
  if (typed.empty()) {
    return {};
  }
  std::vector<QuickPhraseEntry> matched;
  for (const auto &entry : entries) {
    if (entry.code == typed) {
      matched.push_back(entry);
    }
  }
  return matched;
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

QuickPhraseLookup &QuickPhraseLookup::instance() {
  static QuickPhraseLookup lookup;
  return lookup;
}

void QuickPhraseLookup::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  tablesBySuffix_.clear();
  phrasesCache_ = PhrasesFileCache{};
  indexBySchema_.clear();
}

void QuickPhraseLookup::reloadTableLocked(TableCache &cache,
                                          const std::string &path) {
  bool exists = false;
  int64_t mtimeTicks = 0;
  uintmax_t fileSize = 0;
  readFileStamp(path, exists, mtimeTicks, fileSize);
  if (cache.path == path && cache.exists == exists &&
      cache.mtimeTicks == mtimeTicks && cache.fileSize == fileSize) {
    return;
  }
  cache.path = path;
  cache.exists = exists;
  cache.mtimeTicks = mtimeTicks;
  cache.fileSize = fileSize;
  cache.codesByWord.clear();
  cache.rows.clear();
  if (!exists) {
    return;
  }
  std::ifstream input(utf8Path(path), std::ios::binary);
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
    cache.rows.push_back({word, code});
    cache.codesByWord[word].insert(code);
    if (hvLoaded) {
      const std::string simp = hv.toSimplified(word);
      if (!simp.empty() && simp != word) {
        cache.codesByWord[simp].insert(code);
      }
    }
  }
}

void QuickPhraseLookup::reloadPhrasesLocked() {
  const std::string path = phrasesFilePath();
  bool exists = false;
  int64_t mtimeTicks = 0;
  uintmax_t fileSize = 0;
  readFileStamp(path, exists, mtimeTicks, fileSize);
  if (phrasesCache_.path == path && phrasesCache_.exists == exists &&
      phrasesCache_.mtimeTicks == mtimeTicks &&
      phrasesCache_.fileSize == fileSize) {
    return;
  }
  phrasesCache_.path = path;
  phrasesCache_.exists = exists;
  phrasesCache_.mtimeTicks = mtimeTicks;
  phrasesCache_.fileSize = fileSize;
  ++phrasesCache_.generation;
  phrasesCache_.phrases.clear();
  phrasesCache_.liveContents.clear();
  indexBySchema_.clear();
  if (!exists) {
    return;
  }
  const std::string raw = readFile(path);
  phrasesCache_.phrases = parseQuickPhrases(raw);
  const auto &hv = HanVariant::instance();
  const bool hvLoaded = hv.loaded();
  for (const auto &p : phrasesCache_.phrases) {
    if (p.content.empty()) {
      continue;
    }
    phrasesCache_.liveContents.insert(p.content);
    if (hvLoaded) {
      const std::string simp = hv.toSimplified(p.content);
      if (!simp.empty()) {
        phrasesCache_.liveContents.insert(simp);
      }
    }
  }
}

const std::vector<QuickPhraseEntry> &QuickPhraseLookup::schemaEntriesLocked(
    const std::string &schemaId) {
  const uint64_t lexGen = currentLexiconVersion();
  auto &slot = indexBySchema_[schemaId];
  if (slot.phrasesGen != phrasesCache_.generation || slot.lexiconGen != lexGen) {
    slot.entries = indexQuickPhrases(phrasesCache_.phrases, schemaId);
    slot.phrasesGen = phrasesCache_.generation;
    slot.lexiconGen = lexGen;
  }
  return slot.entries;
}

bool QuickPhraseLookup::hasAuthoritativePhrasesFile() {
  std::lock_guard<std::mutex> lock(mutex_);
  reloadPhrasesLocked();
  return phrasesCache_.exists;
}

std::vector<QuickPhraseEntry> QuickPhraseLookup::matchForInput(
    const std::string &schemaId, const std::string &input) {
  const std::string typed = normalizeQuickPhraseCode(input);
  if (typed.empty()) {
    return {};
  }
  std::lock_guard<std::mutex> lock(mutex_);
  reloadPhrasesLocked();

  std::vector<QuickPhraseEntry> out;
  std::set<std::string> seenTexts;
  const bool wubi = isWubiSchema(schemaId);

  if (phrasesCache_.exists) {
    const auto &entries = schemaEntriesLocked(schemaId);
    for (const auto &entry : entries) {
      if (entry.code == typed && seenTexts.insert(entry.text).second) {
        out.push_back(entry);
      }
    }
    // 拼音 / 双拼下 phrases.tsv 即权威源，删改零延迟生效；
    // 五笔方案额外补充 quick_phrase_wubi86.txt 的汉字五笔编码（且过滤已从 phrases.tsv 删除的旧词）
    if (wubi) {
      const std::string suffix = schemaTableSuffix(schemaId);
      const std::string path = userDir() + "/quick_phrase_" + suffix + ".txt";
      TableCache &cache = tablesBySuffix_[suffix];
      reloadTableLocked(cache, path);
      const auto &hv = HanVariant::instance();
      const bool hvLoaded = hv.loaded();
      for (const auto &row : cache.rows) {
        if (row.code != typed) {
          continue;
        }
        bool stillAlive = phrasesCache_.liveContents.count(row.word) > 0;
        if (!stillAlive && hvLoaded) {
          stillAlive =
              phrasesCache_.liveContents.count(hv.toSimplified(row.word)) > 0;
        }
        if (!stillAlive) {
          continue;
        }
        if (seenTexts.insert(row.word).second) {
          out.push_back({row.code, quickPhraseDisplay(row.word), row.word});
        }
      }
    }
    return out;
  }

  // 兼容无 phrases.tsv 但存在 user/quick_phrase_<schema>.txt 的场景（如旧配置与集成测试）
  const std::string suffix = schemaTableSuffix(schemaId);
  const std::string path = userDir() + "/quick_phrase_" + suffix + ".txt";
  TableCache &cache = tablesBySuffix_[suffix];
  reloadTableLocked(cache, path);
  for (const auto &row : cache.rows) {
    if (row.code == typed && seenTexts.insert(row.word).second) {
      out.push_back({row.code, quickPhraseDisplay(row.word), row.word});
    }
  }
  return out;
}

bool QuickPhraseLookup::matchesTable(const std::string &schemaId,
                                     const std::string &code,
                                     const std::string &text) {
  const std::string normCode = normalizeQuickPhraseCode(code);
  const std::string cleanText = trim(text);
  if (normCode.empty() || cleanText.empty()) {
    return false;
  }
  const std::string suffix = schemaTableSuffix(schemaId);
  const std::string path = userDir() + "/quick_phrase_" + suffix + ".txt";

  std::lock_guard<std::mutex> lock(mutex_);
  TableCache &cache = tablesBySuffix_[suffix];
  reloadTableLocked(cache, path);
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

bool QuickPhraseLookup::matches(const std::string &schemaId,
                                const std::string &code,
                                const std::string &text) {
  const std::string normCode = normalizeQuickPhraseCode(code);
  const std::string cleanText = trim(text);
  if (normCode.empty() || cleanText.empty()) {
    return false;
  }
  {
    std::lock_guard<std::mutex> lock(mutex_);
    reloadPhrasesLocked();
    if (phrasesCache_.exists) {
      const auto &entries = schemaEntriesLocked(schemaId);
      const auto &hv = HanVariant::instance();
      const bool hvLoaded = hv.loaded();
      const std::string cleanSimp = hvLoaded ? hv.toSimplified(cleanText) : cleanText;
      for (const auto &entry : entries) {
        if (!(entry.code == normCode || startsWith(normCode, entry.code))) {
          continue;
        }
        if (entry.text == text || trim(entry.text) == cleanText ||
            entry.display == cleanText) {
          return true;
        }
        if (hvLoaded && hv.toSimplified(trim(entry.text)) == cleanSimp) {
          return true;
        }
      }
    }
  }
  return matchesTable(schemaId, code, text);
}

}  // namespace zg
