// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/english_learned.h"

#include <algorithm>
#include <chrono>
#include <filesystem>
#include <numeric>
#include <sstream>
#include <system_error>
#include <unordered_map>
#include <unordered_set>

#include "core/paths.h"

namespace zg {
namespace {

constexpr int64_t kStampCheckIntervalMs = 1000;

int64_t nowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

std::string trimSpaces(const std::string &text) {
  size_t start = 0;
  while (start < text.size() &&
         (text[start] == ' ' || text[start] == '\t' || text[start] == '\r' ||
          text[start] == '\n')) {
    ++start;
  }
  size_t end = text.size();
  while (end > start &&
         (text[end - 1] == ' ' || text[end - 1] == '\t' ||
          text[end - 1] == '\r' || text[end - 1] == '\n')) {
    --end;
  }
  return text.substr(start, end - start);
}

bool isAsciiLetter(char c) {
  return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
}

std::string toAsciiLower(const std::string &text) {
  std::string out;
  out.reserve(text.size());
  for (char c : text) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else {
      out.push_back(c);
    }
  }
  return out;
}

bool isAllAsciiLetters(const std::string &text) {
  if (text.empty()) {
    return false;
  }
  for (char c : text) {
    if (!isAsciiLetter(c)) {
      return false;
    }
  }
  return true;
}

std::string fileStamp(const std::string &path) {
  if (path.empty()) {
    return {};
  }
  std::error_code ec;
  const auto p = utf8Path(path);
  if (!std::filesystem::is_regular_file(p, ec)) {
    return "missing";
  }
  const auto sz = std::filesystem::file_size(p, ec);
  if (ec) {
    return "missing";
  }
  const auto mtime = std::filesystem::last_write_time(p, ec);
  if (ec) {
    return "missing";
  }
  return std::to_string(sz) + ":" +
         std::to_string(static_cast<long long>(
             std::chrono::duration_cast<std::chrono::milliseconds>(
                 mtime.time_since_epoch())
                 .count()));
}

bool isWordDelimiterSym(uint32_t sym) {
  switch (sym) {
    case ' ':
    case '\t':
    case '\r':
    case '\n':
    case ',':
    case '.':
    case ';':
    case ':':
    case '!':
    case '?':
    case '(':
    case ')':
    case '[':
    case ']':
    case '{':
    case '}':
    case '"':
    case '\'':
    case '/':
    case '<':
    case '>':
    case 0xFF09u:  // Tab
    case 0xFF0Du:  // Return
    case 0xFF8Du:  // KP_Enter
      return true;
    default:
      return false;
  }
}

bool isTokenPoisonerSym(uint32_t sym) {
  return (sym >= '0' && sym <= '9') || sym == '_' || sym == '@' || sym == '-';
}

bool isCamelAcronymMatch(const std::string &word, const std::string &lowerQuery) {
  if (lowerQuery.size() < 2 || word.size() <= lowerQuery.size()) return false;
  std::string acronym;
  for (size_t i = 0; i < word.size(); ++i) {
    const char c = word[i];
    if (i == 0 || (c >= 'A' && c <= 'Z')) {
      acronym.push_back((c >= 'A' && c <= 'Z')
                            ? static_cast<char>(c - 'A' + 'a')
                            : c);
    }
  }
  if (acronym.size() < 2) return false;
  if (acronym == lowerQuery) return true;
  size_t qi = 0;
  for (size_t i = 0; i < word.size() && qi < lowerQuery.size(); ++i) {
    const char low = (word[i] >= 'A' && word[i] <= 'Z')
                         ? static_cast<char>(word[i] - 'A' + 'a')
                         : word[i];
    const bool boundary = (i == 0) || (word[i] >= 'A' && word[i] <= 'Z');
    if (boundary && low == lowerQuery[qi]) {
      ++qi;
    }
  }
  return qi == lowerQuery.size();
}

}  // namespace

EnglishLearned &EnglishLearned::instance() {
  static EnglishLearned inst;
  return inst;
}

bool EnglishLearned::isPureEnglish(const std::string &word) {
  if (word.size() < kMinLength || word.size() > kMaxLength) {
    return false;
  }
  return isAllAsciiLetters(word);
}

std::vector<EnglishLearned::Entry> EnglishLearned::parse(
    const std::string &text) {
  std::vector<Entry> result;
  if (text.empty()) {
    return result;
  }
  std::unordered_map<std::string, size_t> indexByWord;
  std::istringstream stream(text);
  std::string line;
  while (std::getline(stream, line)) {
    if (!line.empty() && line.back() == '\r') {
      line.pop_back();
    }
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t tab = line.find('\t');
    const std::string word =
        trimSpaces(tab == std::string::npos ? line : line.substr(0, tab));
    if (!isPureEnglish(word)) {
      continue;
    }
    int count = 1;
    if (tab != std::string::npos) {
      const std::string countStr = trimSpaces(line.substr(tab + 1));
      if (!countStr.empty()) {
        try {
          count = std::clamp(std::stoi(countStr), 1, kMaxCount);
        } catch (...) {
          count = 1;
        }
      }
    }
    const auto found = indexByWord.find(word);
    if (found != indexByWord.end()) {
      if (count > result[found->second].count) {
        result[found->second].count = count;
      }
    } else {
      indexByWord.emplace(word, result.size());
      result.push_back(Entry{word, count});
    }
  }
  trim(&result);
  return result;
}

std::string EnglishLearned::encode(const std::vector<Entry> &entries) {
  std::string out;
  out.reserve(entries.size() * 16);
  for (const auto &entry : entries) {
    out += entry.word;
    out.push_back('\t');
    out += std::to_string(entry.count);
    out.push_back('\n');
  }
  return out;
}

void EnglishLearned::load(const std::string &filePath) {
  std::lock_guard<std::mutex> lock(mutex_);
  filePath_ = filePath;
  loaded_ = false;
  stamp_.clear();
  lastStampCheckMs_ = 0;
  reloadIfChangedLocked(/*force=*/true);
}

void EnglishLearned::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  entries_.clear();
  filePath_.clear();
  stamp_.clear();
  lastStampCheckMs_ = 0;
  loaded_ = false;
}

bool EnglishLearned::learn(const std::string &word, bool persist) {
  const std::string trimmed = trimSpaces(word);
  if (!isPureEnglish(trimmed)) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  if (!filePath_.empty()) {
    reloadIfChangedLocked(/*force=*/false);
  }
  int count = 1;
  std::vector<Entry> updated;
  updated.reserve(entries_.size() + 1);
  for (const auto &entry : entries_) {
    if (entry.word == trimmed) {
      count = std::min(entry.count + 1, kMaxCount);
    }
  }
  updated.push_back(Entry{trimmed, count});
  for (const auto &entry : entries_) {
    if (entry.word != trimmed) {
      updated.push_back(entry);
    }
  }
  trim(&updated);
  entries_ = std::move(updated);
  loaded_ = true;
  if (persist && !filePath_.empty()) {
    saveLocked();
    stamp_ = fileStamp(filePath_);
    lastStampCheckMs_ = nowMs();
  }
  return true;
}

bool EnglishLearned::remove(const std::string &word, bool persist) {
  if (word.empty()) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  if (!filePath_.empty()) {
    reloadIfChangedLocked(/*force=*/false);
  }
  const size_t before = entries_.size();
  entries_.erase(
      std::remove_if(entries_.begin(), entries_.end(),
                     [&](const Entry &e) { return e.word == word; }),
      entries_.end());
  if (entries_.size() == before) {
    return false;
  }
  if (persist && !filePath_.empty()) {
    saveLocked();
    stamp_ = fileStamp(filePath_);
    lastStampCheckMs_ = nowMs();
  }
  return true;
}

bool EnglishLearned::contains(const std::string &word) {
  if (word.empty()) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  if (!filePath_.empty()) {
    reloadIfChangedLocked(/*force=*/false);
  }
  return std::any_of(entries_.begin(), entries_.end(),
                     [&](const Entry &e) { return e.word == word; });
}

std::vector<std::string> EnglishLearned::candidates(const std::string &prefix,
                                                    int limit, bool exactOnly) {
  if (prefix.empty() || limit <= 0 || !isAllAsciiLetters(prefix)) {
    return {};
  }
  const std::string key = toAsciiLower(prefix);
  std::lock_guard<std::mutex> lock(mutex_);
  if (!filePath_.empty()) {
    reloadIfChangedLocked(/*force=*/false);
  }
  if (entries_.empty()) {
    return {};
  }
  struct Matched {
    std::string word;
    std::string lower;
    int matchTier = 0;  // 0 = exact, 1 = prefix, 2 = camelCase acronym
    int count = 0;
    size_t order = 0;
  };
  std::vector<Matched> matched;
  for (size_t i = 0; i < entries_.size(); ++i) {
    const auto &entry = entries_[i];
    const std::string lower = toAsciiLower(entry.word);
    if (lower == key) {
      matched.push_back(Matched{entry.word, lower, 0, entry.count, i});
    } else if (!exactOnly && lower.size() >= key.size() &&
               lower.compare(0, key.size(), key) == 0) {
      matched.push_back(Matched{entry.word, lower, 1, entry.count, i});
    } else if (!exactOnly && key.size() >= 2 &&
               isCamelAcronymMatch(entry.word, key)) {
      matched.push_back(Matched{entry.word, lower, 2, entry.count, i});
    }
  }
  if (matched.empty()) {
    return {};
  }
  std::sort(matched.begin(), matched.end(),
            [&](const Matched &a, const Matched &b) {
              if (a.matchTier != b.matchTier) return a.matchTier < b.matchTier;
              if (a.count != b.count) return a.count > b.count;
              return a.order < b.order;
            });
  std::unordered_set<std::string> seenLower;
  std::vector<std::string> out;
  out.reserve(std::min(static_cast<size_t>(limit), matched.size()));
  for (const auto &item : matched) {
    if (seenLower.insert(item.lower).second) {
      out.push_back(item.word);
      if (static_cast<int>(out.size()) >= limit) {
        break;
      }
    }
  }
  return out;
}

void EnglishLearned::reloadIfChangedLocked(bool force) {
  if (filePath_.empty()) {
    return;
  }
  const int64_t now = nowMs();
  if (!force && loaded_ && now - lastStampCheckMs_ < kStampCheckIntervalMs) {
    return;
  }
  lastStampCheckMs_ = now;
  const std::string currentStamp = fileStamp(filePath_);
  if (loaded_ && currentStamp == stamp_) {
    return;
  }
  stamp_ = currentStamp;
  loaded_ = true;
  if (currentStamp == "missing") {
    entries_.clear();
    return;
  }
  entries_ = parse(readFile(filePath_));
}

bool EnglishLearned::saveLocked() const {
  if (filePath_.empty()) {
    return false;
  }
  const std::string content = encode(entries_);
  const std::string tmpPath = filePath_ + ".tmp";
  if (!writeFile(tmpPath, content)) {
    return false;
  }
  std::error_code ec;
  const auto tmp = utf8Path(tmpPath);
  const auto dst = utf8Path(filePath_);
  std::filesystem::rename(tmp, dst, ec);
  if (ec) {
    ec.clear();
    std::filesystem::copy_file(
        tmp, dst, std::filesystem::copy_options::overwrite_existing, ec);
    std::error_code rmEc;
    std::filesystem::remove(tmp, rmEc);
    if (ec) {
      return false;
    }
  }
  return true;
}

void EnglishLearned::trim(std::vector<Entry> *entries) {
  if (entries->size() <= kMaxEntries) {
    return;
  }
  std::vector<size_t> indices(entries->size());
  std::iota(indices.begin(), indices.end(), 0);
  std::sort(indices.begin(), indices.end(), [&](size_t a, size_t b) {
    if ((*entries)[a].count != (*entries)[b].count) {
      return (*entries)[a].count > (*entries)[b].count;
    }
    return a < b;
  });
  indices.resize(kMaxEntries);
  std::sort(indices.begin(), indices.end());
  std::vector<Entry> kept;
  kept.reserve(kMaxEntries);
  for (size_t idx : indices) {
    kept.push_back(std::move((*entries)[idx]));
  }
  *entries = std::move(kept);
}

std::string DirectEnglishTracker::onKeySym(uint32_t sym) {
  if ((sym >= 'a' && sym <= 'z') || (sym >= 'A' && sym <= 'Z')) {
    if (poisoned_) {
      return {};
    }
    if (buffer_.size() >= EnglishLearned::kMaxLength) {
      buffer_.clear();
      poisoned_ = true;
      return {};
    }
    buffer_.push_back(static_cast<char>(sym));
    return {};
  }
  if (isWordDelimiterSym(sym)) {
    return flush();
  }
  if (isTokenPoisonerSym(sym)) {
    buffer_.clear();
    poisoned_ = true;
    return {};
  }
  reset();
  return {};
}

void DirectEnglishTracker::onBackspace() {
  if (poisoned_) {
    poisoned_ = false;
    buffer_.clear();
    return;
  }
  if (!buffer_.empty()) {
    buffer_.pop_back();
  }
}

std::string DirectEnglishTracker::flush() {
  std::string out;
  if (!poisoned_ && EnglishLearned::isPureEnglish(buffer_)) {
    out = buffer_;
  }
  reset();
  return out;
}

std::string DirectEnglishTracker::consumeWithRaw(const std::string &raw) {
  std::string combined;
  if (!poisoned_ && !buffer_.empty() && isAllAsciiLetters(raw)) {
    combined = buffer_ + raw;
  } else {
    combined = raw;
  }
  reset();
  return EnglishLearned::isPureEnglish(combined) ? combined : std::string();
}

void DirectEnglishTracker::reset() {
  buffer_.clear();
  poisoned_ = false;
}

namespace {

bool isAsciiUpper(char c) { return c >= 'A' && c <= 'Z'; }

bool hasInnerAsciiUpper(const std::string &word) {
  for (size_t i = 1; i < word.size(); ++i) {
    if (isAsciiUpper(word[i])) {
      return true;
    }
  }
  return false;
}

bool isAllAsciiUpper(const std::string &word) {
  if (word.empty()) {
    return false;
  }
  for (char c : word) {
    if (!isAsciiUpper(c)) {
      return false;
    }
  }
  return true;
}

std::string toAsciiUpper(const std::string &word) {
  std::string out = word;
  for (char &c : out) {
    if (c >= 'a' && c <= 'z') {
      c = static_cast<char>(c - 'a' + 'A');
    }
  }
  return out;
}

std::string applyTypedCase(const std::string &word, const std::string &typed,
                           bool fromLearned) {
  if (word.empty() || typed.empty()) {
    return word;
  }
  if (typed.size() > 1 && isAllAsciiUpper(typed)) {
    return toAsciiUpper(word);
  }
  if (hasInnerAsciiUpper(typed)) {
    if (fromLearned && hasInnerAsciiUpper(word)) {
      return word;
    }
    const std::string lowerWord = toAsciiLower(word);
    const std::string lowerTyped = toAsciiLower(typed);
    if (lowerWord.size() >= lowerTyped.size() &&
        lowerWord.compare(0, lowerTyped.size(), lowerTyped) == 0) {
      std::string out = word;
      for (size_t i = 0; i < typed.size(); ++i) {
        out[i] = typed[i];
      }
      return out;
    }
  }
  if (isAsciiUpper(typed[0])) {
    std::string out = word;
    if (out[0] >= 'a' && out[0] <= 'z') {
      out[0] = static_cast<char>(out[0] - 'a' + 'A');
    }
    return out;
  }
  return word;
}

}  // namespace

EnglishDict &EnglishDict::instance() {
  static EnglishDict inst;
  return inst;
}

void EnglishDict::load(const std::string &filePath) {
  loadFromText(readFile(filePath));
}

void EnglishDict::loadFromText(const std::string &text) {
  std::unordered_map<std::string, Item> byLower;
  if (!text.empty()) {
    std::istringstream stream(text);
    std::string line;
    while (std::getline(stream, line)) {
      if (!line.empty() && line.back() == '\r') {
        line.pop_back();
      }
      if (line.empty() || line[0] == '#') {
        continue;
      }
      const size_t tab = line.find('\t');
      if (tab == std::string::npos) {
        continue;
      }
      const std::string word = trimSpaces(line.substr(0, tab));
      if (!EnglishLearned::isPureEnglish(word)) {
        continue;
      }
      int weight = 1;
      const std::string wStr = trimSpaces(line.substr(tab + 1));
      if (!wStr.empty()) {
        try {
          weight = std::max(1, std::stoi(wStr));
        } catch (...) {
          weight = 1;
        }
      }
      const std::string lower = toAsciiLower(word);
      auto found = byLower.find(lower);
      if (found == byLower.end() || weight > found->second.weight) {
        byLower[lower] = Item{lower, word, weight};
      }
    }
  }
  std::vector<Item> sorted;
  sorted.reserve(byLower.size());
  for (auto &kv : byLower) {
    sorted.push_back(std::move(kv.second));
  }
  std::sort(sorted.begin(), sorted.end(),
            [](const Item &a, const Item &b) { return a.lower < b.lower; });
  std::lock_guard<std::mutex> lock(mutex_);
  items_ = std::move(sorted);
}

void EnglishDict::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  items_.clear();
}

std::vector<std::string> EnglishDict::prefixMatches(const std::string &prefix,
                                                    int limit) const {
  if (prefix.empty() || limit <= 0 || !isAllAsciiLetters(prefix)) {
    return {};
  }
  const std::string key = toAsciiLower(prefix);
  std::lock_guard<std::mutex> lock(mutex_);
  if (items_.empty()) {
    return {};
  }
  auto it = std::lower_bound(
      items_.begin(), items_.end(), key,
      [](const Item &item, const std::string &k) { return item.lower < k; });
  std::vector<const Item *> hits;
  for (; it != items_.end(); ++it) {
    if (it->lower.size() < key.size() ||
        it->lower.compare(0, key.size(), key) != 0) {
      break;
    }
    hits.push_back(&(*it));
  }
  if (hits.empty()) {
    return {};
  }
  const size_t keep = std::min(static_cast<size_t>(limit), hits.size());
  std::partial_sort(hits.begin(), hits.begin() + static_cast<std::ptrdiff_t>(keep),
                    hits.end(), [&](const Item *a, const Item *b) {
                      const bool aExact = (a->lower == key);
                      const bool bExact = (b->lower == key);
                      if (aExact != bExact) return aExact;
                      if (a->weight != b->weight) return a->weight > b->weight;
                      return a->lower < b->lower;
                    });
  std::vector<std::string> out;
  out.reserve(keep);
  for (size_t i = 0; i < keep; ++i) {
    out.push_back(hits[i]->word);
  }
  return out;
}

Candidates englishWordCandidates(const std::string &typed, int limit) {
  if (typed.empty() || limit <= 0) {
    return {};
  }
  const std::string lowerTyped = toAsciiLower(typed);
  const std::vector<std::string> learned =
      EnglishLearned::instance().candidates(typed, limit);
  const std::vector<std::string> dict =
      EnglishDict::instance().prefixMatches(typed, limit);

  Candidates out;
  out.reserve(static_cast<size_t>(limit));
  std::unordered_set<std::string> seenExact;
  std::unordered_set<std::string> seenLower;

  auto pushCandidate = [&](const std::string &text, bool allowSameLower) {
    if (static_cast<int>(out.size()) >= limit || text.empty()) {
      return;
    }
    const std::string lower = toAsciiLower(text);
    if (allowSameLower) {
      if (!seenExact.insert(text).second) return;
      seenLower.insert(lower);
    } else {
      if (!seenLower.insert(lower).second) return;
      seenExact.insert(text);
    }
    Candidate cand;
    cand.text = text;
    cand.index = -1;
    out.push_back(std::move(cand));
  };

  // 单字母（如 Shift+A）：原字母摆第一位，方便按空格直接上屏单字母，其余按词频补全
  if (typed.size() == 1) {
    pushCandidate(typed, /*allowSameLower=*/true);
  }
  // 1. 自学习整词命中优先
  for (const auto &word : learned) {
    if (toAsciiLower(word) == lowerTyped) {
      pushCandidate(applyTypedCase(word, typed, /*fromLearned=*/true),
                    /*allowSameLower=*/true);
    }
  }
  // 2. 静态词表整词命中
  for (const auto &word : dict) {
    if (toAsciiLower(word) == lowerTyped) {
      pushCandidate(applyTypedCase(word, typed, /*fromLearned=*/false),
                    /*allowSameLower=*/true);
    }
  }
  // 3. 自学习前缀补全
  for (const auto &word : learned) {
    if (toAsciiLower(word) != lowerTyped) {
      pushCandidate(applyTypedCase(word, typed, /*fromLearned=*/true),
                    /*allowSameLower=*/false);
    }
  }
  // 4. 静态词表前缀补全
  for (const auto &word : dict) {
    if (toAsciiLower(word) != lowerTyped) {
      pushCandidate(applyTypedCase(word, typed, /*fromLearned=*/false),
                    /*allowSameLower=*/false);
    }
  }
  if (out.empty()) {
    pushCandidate(typed, /*allowSameLower=*/true);
  }
  return out;
}

}  // namespace zg
