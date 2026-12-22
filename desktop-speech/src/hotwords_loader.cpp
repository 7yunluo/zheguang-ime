// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "hotwords_loader.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <set>
#include <unordered_map>
#include <unordered_set>

#include "core/english_learned.h"
#include "core/paths.h"
#include "core/quick_phrases.h"
#include "core/text.h"
#include "core/user_words.h"

namespace zg::speech {
namespace {

constexpr const char *kSpPrefix = "\xE2\x96\x81";  // U+2581 '▁'
constexpr int64_t kRecentIncludeWindowSec = 14LL * 24 * 3600;
constexpr int64_t kRecentMaxAgeSec = 90LL * 24 * 3600;

int64_t unixNowSec() {
  return std::chrono::duration_cast<std::chrono::seconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

bool isWsByte(unsigned char c) {
  return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\v';
}

std::string_view trimSv(std::string_view sv) {
  while (!sv.empty() && isWsByte(static_cast<unsigned char>(sv.front()))) sv.remove_prefix(1);
  while (!sv.empty() && isWsByte(static_cast<unsigned char>(sv.back()))) sv.remove_suffix(1);
  return sv;
}

bool isValidHotwordHan(std::string_view word, std::vector<std::string> *outChars = nullptr) {
  const std::string s(word);
  const auto chars = zg::utf8Split(s);
  if (chars.size() < 2 || chars.size() > 6) return false;
  for (const auto &ch : chars) {
    const uint32_t cp = zg::utf8Codepoint(ch);
    if (cp < 0x4E00u || cp > 0x9FFFu) return false;
  }
  if (outChars) *outChars = chars;
  return true;
}

bool isSingleRepeatedAsciiChar(std::string_view sv) {
  if (sv.size() < 2) return false;
  const unsigned char first = static_cast<unsigned char>(sv[0]);
  const unsigned char firstLow =
      (first >= 'A' && first <= 'Z') ? static_cast<unsigned char>(first - 'A' + 'a') : first;
  for (size_t i = 1; i < sv.size(); ++i) {
    const unsigned char c = static_cast<unsigned char>(sv[i]);
    const unsigned char cLow =
        (c >= 'A' && c <= 'Z') ? static_cast<unsigned char>(c - 'A' + 'a') : c;
    if (cLow != firstLow) return false;
  }
  return true;
}

bool isValidHotwordAscii(std::string_view word) {
  if (word.size() < 2 || word.size() > 24) return false;
  for (unsigned char c : word) {
    if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) return false;
  }
  return true;
}

std::string toAsciiLowerStr(std::string_view sv) {
  std::string out;
  out.reserve(sv.size());
  for (unsigned char c : sv) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else {
      out.push_back(static_cast<char>(c));
    }
  }
  return out;
}

bool hasAnyAsciiUpper(std::string_view sv) {
  for (unsigned char c : sv) {
    if (c >= 'A' && c <= 'Z') return true;
  }
  return false;
}

bool isCommonEnglishStopword(const std::string &lower) {
  static const std::unordered_set<std::string> kStop = {
      "the", "and", "for", "that", "this", "with", "what", "from", "have", "are",
      "was", "were", "you", "your", "not", "but", "can", "all", "one", "two",
      "out", "has", "had", "his", "her", "its", "our", "who", "how", "why",
      "when", "where", "will", "would", "could", "should", "just", "like", "about",
      "into", "over", "after", "more", "some", "very", "only", "then", "than",
      "them", "they", "their", "there", "these", "those", "here", "been", "being",
      "does", "did", "doing", "yes", "yeah", "okay", "ok", "now", "new", "see",
      "get", "got", "make", "know", "take", "good", "time", "well", "also", "back",
      "even", "want", "give", "most", "really", "still", "much", "many", "such",
      "each", "other", "which", "any", "too", "let", "say", "way", "use", "used",
      "to", "of", "in", "it", "is", "be", "as", "at", "so", "we", "he", "by",
      "or", "on", "do", "if", "me", "my", "up", "an", "go", "no", "us", "am",
  };
  return kStop.find(lower) != kStop.end();
}

bool isCommonHanFunctionChar(std::string_view ch) {
  static const std::unordered_set<std::string> kFunc = {
      "我", "你", "他", "她", "它", "咱", "这", "那", "谁", "哪", "啥", "么",
      "的", "了", "着", "过", "是", "在", "有", "不", "没",
      "也", "都", "很", "太", "就", "还", "要", "会", "能",
      "把", "被", "给", "让", "和", "跟", "与", "或",
      "吗", "呢", "吧", "啊", "呀", "哦", "嘛", "啦", "哈", "诶", "哎",
      "上", "中", "下", "里", "来", "去", "好", "个", "些",
  };
  return kFunc.find(std::string(ch)) != kFunc.end();
}

bool isHotwordNoiseFunctionChar(std::string_view ch) {
  static const std::unordered_set<std::string> kNoise = {
      "我", "你", "他", "她", "它", "咱", "这", "那", "谁", "哪", "啥", "么",
      "的", "了", "着", "过", "是", "在", "有", "不", "没",
      "也", "都", "很", "太", "就", "还", "要", "会", "能",
      "把", "被", "给", "让", "和", "跟", "与", "或",
      "吗", "呢", "吧", "啊", "呀", "哦", "嘛", "啦", "哈", "诶", "哎",
      "个", "些",
  };
  return kNoise.find(std::string(ch)) != kNoise.end();
}

bool isTwoCharColloquialFragment(std::string_view word) {
  const auto chars = zg::utf8Split(std::string(word));
  if (chars.size() != 2) return false;
  return isHotwordNoiseFunctionChar(chars[0]) || isHotwordNoiseFunctionChar(chars[1]);
}

int parsePositiveInt(std::string_view sv, int fallback) {
  sv = trimSv(sv);
  if (sv.empty()) return fallback;
  int val = 0;
  bool any = false;
  for (unsigned char c : sv) {
    if (c >= '0' && c <= '9') {
      any = true;
      if (val < 100000000) val = val * 10 + (c - '0');
    } else {
      break;
    }
  }
  return (any && val > 0) ? val : fallback;
}

int64_t parsePositiveInt64(std::string_view sv) {
  sv = trimSv(sv);
  int64_t val = 0;
  bool any = false;
  for (unsigned char c : sv) {
    if (c >= '0' && c <= '9') {
      any = true;
      if (val < 900000000000000000LL) val = val * 10 + (c - '0');
    } else {
      break;
    }
  }
  return (any && val > 0) ? val : 0;
}

std::unordered_map<std::string, int64_t> loadLearnedRecentMap(
    const std::filesystem::path &file, int64_t nowSec) {
  std::unordered_map<std::string, int64_t> out;
  std::ifstream in(file, std::ios::binary);
  if (!in) return out;
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const std::string_view trimmed = trimSv(line);
    if (trimmed.empty() || trimmed.front() == '#') continue;
    const size_t tab = trimmed.find('\t');
    if (tab == std::string_view::npos || tab == 0 || tab + 1 >= trimmed.size()) continue;
    const std::string_view word = trimSv(trimmed.substr(0, tab));
    if (word.empty()) continue;
    const int64_t ts = parsePositiveInt64(trimmed.substr(tab + 1));
    if (ts <= 0) continue;
    if (nowSec > 0 && nowSec - ts > kRecentMaxAgeSec) continue;
    const std::string key(word);
    auto it = out.find(key);
    if (it == out.end() || ts > it->second) {
      out[key] = ts;
    }
  }
  return out;
}

double computePersonalScore(int count, int64_t lastUsedSec, int64_t nowSec) {
  // Clamp slight future clock skew to age = 0 so recent entries still get full warmth.
  const int64_t effectiveNow =
      (lastUsedSec > 0 && nowSec > 0 && lastUsedSec > nowSec && lastUsedSec - nowSec <= 3600)
          ? lastUsedSec
          : nowSec;
  return zg::UserWords::personalScoreOf(count, lastUsedSec, effectiveNow);
}

void readUserDictTabFile(const std::filesystem::path &file,
                         int priority,
                         int minCount,
                         bool fromLearned,
                         const std::unordered_map<std::string, int64_t> *recentMap,
                         int64_t nowSec,
                         std::vector<CollectedUserWord> &out) {
  std::ifstream in(file, std::ios::binary);
  if (!in) return;

  // Deduplicate append-only rows (learned.txt appends updated count rows) by (word, pinyin) -> max count.
  std::vector<CollectedUserWord> local;
  std::unordered_map<std::string, size_t> indexByKey;
  std::string keyBuf;
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const std::string_view trimmed = trimSv(line);
    if (trimmed.empty() || trimmed.front() == '#') continue;
    const size_t t1 = trimmed.find('\t');
    const std::string_view word =
        trimSv(t1 == std::string_view::npos ? trimmed : trimmed.substr(0, t1));
    if (!isValidHotwordHan(word)) continue;
    std::string_view pinyin;
    int count = 1;
    if (t1 != std::string_view::npos) {
      const size_t t2 = trimmed.find('\t', t1 + 1);
      pinyin = trimSv(t2 == std::string_view::npos
                          ? trimmed.substr(t1 + 1)
                          : trimmed.substr(t1 + 1, t2 - t1 - 1));
      if (t2 != std::string_view::npos) {
        count = parsePositiveInt(trimmed.substr(t2 + 1), 1);
      }
    }
    keyBuf.clear();
    keyBuf.append(word.data(), word.size());
    keyBuf.push_back('\t');
    keyBuf.append(pinyin.data(), pinyin.size());
    const auto found = indexByKey.find(keyBuf);
    if (found != indexByKey.end()) {
      if (count > local[found->second].count) {
        local[found->second].count = count;
      }
      continue;
    }
    CollectedUserWord item;
    item.word = std::string(word);
    item.pinyin = std::string(pinyin);
    item.priority = priority;
    item.count = count;
    item.fromLearned = fromLearned;
    indexByKey.emplace(keyBuf, local.size());
    local.push_back(std::move(item));
  }

  for (auto &item : local) {
    int64_t ts = 0;
    if (recentMap) {
      const auto rit = recentMap->find(item.word);
      if (rit != recentMap->end()) ts = rit->second;
    }
    const bool recentlyUsed =
        (ts > 0 && nowSec > 0 && (nowSec - ts <= kRecentIncludeWindowSec));
    if (item.count < minCount && !(fromLearned && recentlyUsed && item.count >= 1)) {
      continue;
    }
    item.lastUsedSec = ts;
    item.personalScore = computePersonalScore(item.count, ts, nowSec);
    out.push_back(std::move(item));
  }
}

void readQuickPhraseFile(const std::filesystem::path &file,
                         const std::unordered_map<std::string, int64_t> *recentMap,
                         int64_t nowSec,
                         std::vector<CollectedUserWord> &out) {
  const std::string raw = zg::readFile(zg::pathToUtf8(file));
  if (raw.empty()) return;
  const auto parsed = zg::parseQuickPhrases(raw);
  for (const auto &qp : parsed) {
    const std::string_view content = trimSv(qp.content);
    if (isValidHotwordHan(content)) {
      CollectedUserWord item;
      item.word = std::string(content);
      item.priority = 2;
      item.count = 1;
      if (recentMap) {
        const auto rit = recentMap->find(item.word);
        if (rit != recentMap->end()) item.lastUsedSec = rit->second;
      }
      item.personalScore = computePersonalScore(item.count, item.lastUsedSec, nowSec);
      out.push_back(std::move(item));
    }
  }
}

void readRimeQuickPhraseTable(const std::filesystem::path &file,
                              const std::unordered_map<std::string, int64_t> *recentMap,
                              int64_t nowSec,
                              std::vector<CollectedUserWord> &out) {
  std::ifstream in(file, std::ios::binary);
  if (!in) return;
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const std::string_view trimmed = trimSv(line);
    if (trimmed.empty() || trimmed.front() == '#') continue;
    const size_t t1 = trimmed.find('\t');
    const std::string_view word =
        trimSv(t1 == std::string_view::npos ? trimmed : trimmed.substr(0, t1));
    if (!isValidHotwordHan(word)) continue;
    CollectedUserWord item;
    item.word = std::string(word);
    item.priority = 2;
    item.count = 1;
    if (recentMap) {
      const auto rit = recentMap->find(item.word);
      if (rit != recentMap->end()) item.lastUsedSec = rit->second;
    }
    item.personalScore = computePersonalScore(item.count, item.lastUsedSec, nowSec);
    out.push_back(std::move(item));
  }
}

std::string pathFileStamp(const std::filesystem::path &p) {
  std::error_code ec;
  if (!std::filesystem::is_regular_file(p, ec)) return "-";
  const auto sz = std::filesystem::file_size(p, ec);
  const auto mt = std::filesystem::last_write_time(p, ec).time_since_epoch().count();
  return std::to_string(sz) + "@" + std::to_string(mt);
}

std::vector<std::filesystem::path> importedUserDictFiles(const std::filesystem::path &root) {
  namespace fs = std::filesystem;
  std::vector<fs::path> files;
  std::set<std::string> userDictIds;
  bool hasManifest = false;
  {
    std::ifstream manifest(root / "dicts.tsv");
    if (manifest) {
      hasManifest = true;
      std::string line;
      while (std::getline(manifest, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        const auto fields = zg::split(line, '\t');
        if (fields.size() >= 5 && fields[4] == "user") {
          userDictIds.insert(fields[0]);
        }
      }
    }
  }
  std::error_code ec;
  const fs::path dictsDir = root / "dicts";
  if (fs::is_directory(dictsDir, ec)) {
    for (const auto &entry : fs::directory_iterator(dictsDir, ec)) {
      if (!entry.is_regular_file(ec) || entry.path().extension() != ".txt") continue;
      const std::string id = zg::pathToUtf8(entry.path().stem());
      if (hasManifest && userDictIds.count(id) == 0) continue;
      files.push_back(entry.path());
    }
    std::sort(files.begin(), files.end());
  }
  return files;
}

std::vector<CollectedUserWord> loadImportedUserDictEntriesCached(
    const std::filesystem::path &userdictRoot) {
  const auto files = importedUserDictFiles(userdictRoot);
  if (files.empty()) return {};

  std::string stamp = zg::pathToUtf8(userdictRoot) + "|" + pathFileStamp(userdictRoot / "dicts.tsv");
  for (const auto &f : files) {
    stamp += "|";
    stamp += zg::pathToUtf8(f.filename());
    stamp += ":";
    stamp += pathFileStamp(f);
  }

  static std::mutex cacheMu;
  static std::string cachedStamp;
  static std::vector<CollectedUserWord> cachedEntries;
  {
    std::lock_guard<std::mutex> lock(cacheMu);
    if (cachedStamp == stamp) {
      return cachedEntries;
    }
  }

  std::vector<CollectedUserWord> parsed;
  for (const auto &f : files) {
    readUserDictTabFile(f, /*priority=*/1, /*minCount=*/1, /*fromLearned=*/false, nullptr, 0, parsed);
  }

  {
    std::lock_guard<std::mutex> lock(cacheMu);
    cachedStamp = stamp;
    cachedEntries = parsed;
  }
  return parsed;
}

std::unordered_set<std::string> loadValidTokens(const std::string &tokensPath) {
  std::unordered_set<std::string> valid;
  std::ifstream in(zg::utf8Path(tokensPath), std::ios::binary);
  if (!in) return valid;
  valid.reserve(8192);
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const size_t sp = line.find(' ');
    const std::string_view tok = trimSv(sp == std::string::npos ? std::string_view(line)
                                                                : std::string_view(line).substr(0, sp));
    if (!tok.empty()) valid.emplace(tok);
  }
  return valid;
}

bool cjkSpelledAsWordsFromSet(const std::unordered_set<std::string> &tokens) {
  bool spelled = false;
  for (const auto &token : tokens) {
    if (token.size() == 3) {
      const unsigned char lead = static_cast<unsigned char>(token[0]);
      if (lead >= 0xE4u && lead <= 0xE9u) {
        return false;
      }
    }
    if (!spelled && token.size() == 6 && token.compare(0, 3, kSpPrefix) == 0) {
      const unsigned char lead = static_cast<unsigned char>(token[3]);
      if (lead >= 0xE4u && lead <= 0xE9u) {
        spelled = true;
      }
    }
  }
  return spelled;
}

bool canEncodeBpeAsciiWord(std::string_view word, const std::unordered_set<std::string> &tokens) {
  if (!isValidHotwordAscii(word) || tokens.empty()) return false;
  // SentencePiece prepends '▁' (3 UTF-8 bytes) to word-initial ASCII tokens.
  std::string piece;
  piece.reserve(3 + word.size());
  piece.append(kSpPrefix, 3);
  piece.append(word.data(), word.size());
  const size_t n = piece.size();
  std::vector<bool> dp(n + 1, false);
  dp[0] = true;
  for (size_t i = 0; i < n; ++i) {
    if (!dp[i]) continue;
    // Step by valid UTF-8 byte boundary (offset 0 has 3-byte '▁'; remaining bytes are 1-byte ASCII).
    const size_t minStep = (i == 0) ? 3 : 1;
    for (size_t len = minStep; i + len <= n; ++len) {
      if (tokens.find(piece.substr(i, len)) != tokens.end()) {
        dp[i + len] = true;
      }
    }
  }
  return dp[n];
}

void sortTierByScoreDesc(std::vector<CollectedUserWord> &vec, size_t startIdx) {
  if (startIdx >= vec.size()) return;
  std::stable_sort(vec.begin() + static_cast<ptrdiff_t>(startIdx), vec.end(),
                   [](const CollectedUserWord &a, const CollectedUserWord &b) {
                     if (std::fabs(a.personalScore - b.personalScore) > 1e-9) {
                       return a.personalScore > b.personalScore;
                     }
                     return a.count > b.count;
                   });
}

}  // namespace

bool isDecomposableCommonHanPhrase(
    std::string_view word,
    const std::function<bool(std::string_view)> &isStandardWord) {
  if (!isStandardWord || word.empty()) return false;
  const auto chars = zg::utf8Split(std::string(word));
  const size_t n = chars.size();
  if (n < 3 || n > 6) return false;
  std::vector<bool> dp(n + 1, false);
  dp[0] = true;
  for (size_t i = 0; i < n; ++i) {
    if (!dp[i]) continue;
    if (isCommonHanFunctionChar(chars[i])) {
      dp[i + 1] = true;
    }
    std::string sub = chars[i];
    for (size_t j = i + 1; j < n; ++j) {
      sub += chars[j];
      if (isStandardWord(sub)) {
        dp[j + 1] = true;
      }
    }
  }
  return dp[n];
}

std::vector<CollectedUserWord> collectUserDictEntries(const std::string &homeDir) {
  namespace fs = std::filesystem;
  const fs::path home = zg::utf8Path(homeDir.empty() ? zg::homeDir() : homeDir);
  const fs::path userdictRoot = home / "data" / "userdict";
  const int64_t nowSec = unixNowSec();
  const auto recentMap = loadLearnedRecentMap(userdictRoot / "learned_recent.tsv", nowSec);

  std::vector<CollectedUserWord> result;
  std::error_code ec;

  // 1. Manual user words (highest priority = 3), frequency + recency descending.
  const size_t manualStart = result.size();
  readUserDictTabFile(userdictRoot / "user_words.txt", 3, 1, false, &recentMap, nowSec, result);
  for (size_t i = manualStart; i < result.size(); ++i) result[i].explicitCustom = true;
  sortTierByScoreDesc(result, manualStart);

  // 2. Quick phrases (priority = 2, explicitly user-authored).
  const size_t qpStart = result.size();
  readQuickPhraseFile(home / "data" / "quick_phrases.txt", &recentMap, nowSec, result);
  const fs::path userDir = home / "user";
  if (fs::is_directory(userDir, ec)) {
    std::vector<fs::path> qpFiles;
    for (const auto &entry : fs::directory_iterator(userDir, ec)) {
      if (!entry.is_regular_file(ec)) continue;
      const std::string name = zg::pathToUtf8(entry.path().filename());
      if (name.rfind("quick_phrase_", 0) == 0 && entry.path().extension() == ".txt") {
        qpFiles.push_back(entry.path());
      }
    }
    std::sort(qpFiles.begin(), qpFiles.end());
    for (const auto &f : qpFiles) readRimeQuickPhraseTable(f, &recentMap, nowSec, result);
  }
  for (size_t i = qpStart; i < result.size(); ++i) result[i].explicitCustom = true;

  // 3. Learned typing history (count >= 3, or count >= 1 within 14-day recent window),
  // ranked by UserWords::personalScoreOf(count, lastUsedSec, nowSec) descending.
  const size_t learnedStart = result.size();
  readUserDictTabFile(userdictRoot / "learned.txt", 1, 3, true, &recentMap, nowSec, result);
  sortTierByScoreDesc(result, learnedStart);

  // 4. Imported user dicts (same bulk priority = 1 as learned so huge imported userdbs
  // never outrank or block the user's own typing history), ranked by frequency + recency.
  const size_t importedStart = result.size();
  auto imported = loadImportedUserDictEntriesCached(userdictRoot);
  for (auto &item : imported) {
    const auto rit = recentMap.find(item.word);
    if (rit != recentMap.end()) {
      item.lastUsedSec = rit->second;
    }
    item.personalScore = computePersonalScore(item.count, item.lastUsedSec, nowSec);
    result.push_back(std::move(item));
  }
  sortTierByScoreDesc(result, importedStart);

  return result;
}

std::vector<CollectedEnglishWord> collectLearnedEnglishWords(const std::string &homeDir) {
  namespace fs = std::filesystem;
  const fs::path home = zg::utf8Path(homeDir.empty() ? zg::homeDir() : homeDir);
  const fs::path file = home / "data" / "userdict" / "english_learned.tsv";
  const std::string raw = zg::readFile(zg::pathToUtf8(file));
  if (raw.empty()) return {};

  const auto parsed = zg::EnglishLearned::parse(raw);
  if (parsed.empty()) return {};

  // english_learned.tsv stores entries in most-recently-used order (index 0 = latest).
  // Deduplicate case-insensitively keeping the highest-count (then most-recent) casing.
  std::unordered_map<std::string, CollectedEnglishWord> bestByLower;
  for (size_t i = 0; i < parsed.size(); ++i) {
    const auto &e = parsed[i];
    if (!isValidHotwordAscii(e.word)) continue;
    const std::string lower = toAsciiLowerStr(e.word);
    if (isCommonEnglishStopword(lower)) continue;
    const bool distinctiveCase = hasAnyAsciiUpper(e.word);
    // Skip 2-letter all-lowercase noise (e.g. "xx", "ha") and repeated-char placeholders ("xxx"),
    // while keeping uppercase acronyms ("AI", "PR", "UI", "VR").
    if (e.word.size() == 2 && !distinctiveCase) continue;
    if (isSingleRepeatedAsciiChar(e.word) && !distinctiveCase) continue;
    if (e.count < 2 && !(i < 15 && distinctiveCase && e.word.size() >= 3)) continue;

    const double recency = 2.5 * std::exp(-static_cast<double>(i) / 25.0);
    const double caseBonus = distinctiveCase ? 0.6 : 0.0;
    const double score = std::log1p(static_cast<double>(e.count)) + recency + caseBonus;

    auto it = bestByLower.find(lower);
    if (it == bestByLower.end()) {
      bestByLower.emplace(lower, CollectedEnglishWord{e.word, e.count, i, score});
    } else if (e.count > it->second.count ||
               (e.count == it->second.count && i < it->second.recentRank)) {
      it->second.word = e.word;
      it->second.count = e.count;
      it->second.recentRank = std::min(it->second.recentRank, i);
      it->second.score = std::max(it->second.score, score);
    }
  }

  std::vector<CollectedEnglishWord> out;
  out.reserve(bestByLower.size());
  for (auto &kv : bestByLower) {
    out.push_back(std::move(kv.second));
  }
  std::stable_sort(out.begin(), out.end(),
                   [](const CollectedEnglishWord &a, const CollectedEnglishWord &b) {
                     if (std::fabs(a.score - b.score) > 1e-9) return a.score > b.score;
                     if (a.count != b.count) return a.count > b.count;
                     return a.recentRank < b.recentRank;
                   });
  return out;
}

std::string buildHotwordsFromHome(
    const std::string &homeDir,
    size_t maxWords,
    const std::function<bool(std::string_view)> &isStandardWord) {
  if (maxWords == 0) return {};
  const std::string baseHome = homeDir.empty() ? zg::homeDir() : homeDir;
  const auto entries = collectUserDictEntries(baseHome);
  const auto engEntries = collectLearnedEnglishWords(baseHome);
  if (entries.empty() && engEntries.empty()) return {};

  std::vector<std::string> hanWords;
  hanWords.reserve(std::min(entries.size(), maxWords));
  std::unordered_set<std::string> seen;
  for (const auto &e : entries) {
    if (!e.explicitCustom) {
      if (isTwoCharColloquialFragment(e.word)) {
        continue;
      }
      if (isStandardWord &&
          (isStandardWord(e.word) || isDecomposableCommonHanPhrase(e.word, isStandardWord))) {
        continue;
      }
    }
    if (!seen.insert(e.word).second) continue;
    hanWords.push_back(e.word);
    if (hanWords.size() >= maxWords) break;
  }

  std::vector<std::string> engWords;
  const size_t maxEnglish =
      hanWords.empty() ? maxWords : (maxWords >= 8 ? std::min<size_t>(24, maxWords / 4) : 0);
  engWords.reserve(std::min(engEntries.size(), maxEnglish));
  for (const auto &e : engEntries) {
    if (engWords.size() >= maxEnglish) break;
    if (seen.insert(e.word).second) {
      engWords.push_back(e.word);
    }
  }

  // Interleave top English terms right after the top 9 Han hotwords so Qwen3-ASR's compact
  // top-12 prompt gets both top Chinese personal terms and top English tech/domain terms,
  // while X-ASR's 200-word list keeps up to 176 Han + 24 English words.
  std::vector<std::string> words;
  words.reserve(std::min(maxWords, hanWords.size() + engWords.size()));
  const size_t headHan = std::min<size_t>(9, hanWords.size());
  const size_t headEng = std::min<size_t>(3, engWords.size());
  const size_t tailEngBudget = std::min(engWords.size() - headEng,
                                        maxWords > headHan + headEng ? maxWords - headHan - headEng : 0);
  const size_t maxTotalHan = (maxWords > headEng + tailEngBudget) ? (maxWords - headEng - tailEngBudget) : 0;

  for (size_t i = 0; i < headHan && words.size() < maxWords; ++i) {
    words.push_back(hanWords[i]);
  }
  for (size_t i = 0; i < headEng && words.size() < maxWords; ++i) {
    words.push_back(engWords[i]);
  }
  for (size_t i = headHan; i < hanWords.size() && i < maxTotalHan && words.size() < maxWords; ++i) {
    words.push_back(hanWords[i]);
  }
  for (size_t i = headEng; i < engWords.size() && words.size() < maxWords; ++i) {
    words.push_back(engWords[i]);
  }
  for (size_t i = std::max(headHan, maxTotalHan); i < hanWords.size() && words.size() < maxWords; ++i) {
    words.push_back(hanWords[i]);
  }

  if (words.empty()) return {};

  std::string content;
  for (const auto &w : words) {
    content += w;
    content.push_back('\n');
  }

  const std::string outPath = baseHome + "/data/speech_hotwords.txt";
  std::error_code ec;
  if (std::filesystem::is_regular_file(zg::utf8Path(outPath), ec)) {
    if (zg::readFile(outPath) == content) {
      return outPath;
    }
  }
  if (!zg::writeFile(outPath, content)) {
    return {};
  }
  return outPath;
}

bool tokensUseSentencePiece(const std::string &tokensPath) {
  std::ifstream in(zg::utf8Path(tokensPath), std::ios::binary);
  if (!in) return false;
  std::string line;
  for (int i = 0; i < 40 && std::getline(in, line); ++i) {
    if (line.size() >= 3 && line.compare(0, 3, kSpPrefix) == 0) {
      return true;
    }
  }
  return false;
}

bool cjkSpelledAsWords(const std::string &tokensPath) {
  const auto validTokens = loadValidTokens(tokensPath);
  if (validTokens.empty()) return false;
  return cjkSpelledAsWordsFromSet(validTokens);
}

std::string prepareBpeVocab(const std::string &tokensPath, const std::string &modelDir) {
  namespace fs = std::filesystem;
  std::error_code ec;
  const fs::path tokPath = zg::utf8Path(tokensPath);
  if (!fs::is_regular_file(tokPath, ec)) return {};

  const fs::path vocabPath = zg::utf8Path(modelDir) / "bpe.vocab";
  if (fs::is_regular_file(vocabPath, ec) && fs::file_size(vocabPath, ec) > 0 &&
      fs::last_write_time(vocabPath, ec) >= fs::last_write_time(tokPath, ec)) {
    // Regenerate legacy buggy bpe.vocab files that put `<unk>\t0.0` ahead of negative token scores.
    std::ifstream check(vocabPath, std::ios::binary);
    std::string firstLine;
    if (check && std::getline(check, firstLine) && firstLine.rfind("<unk>\t", 0) != 0) {
      return zg::pathToUtf8(vocabPath);
    }
  }

  std::ifstream in(tokPath, std::ios::binary);
  if (!in) return {};

  // Match MSIME's x-asr-zh-en-bpe.vocab: every piece from tokens.txt at uniform score 0.0,
  // with no artificial <unk> entry outscoring valid pieces during SentencePiece Viterbi encoding.
  std::string out;
  out.reserve(65536);
  std::unordered_set<std::string> seen;
  seen.reserve(8192);

  size_t lineCount = 0;
  std::string line;
  while (std::getline(in, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    const size_t sp = line.find(' ');
    const std::string_view piece = trimSv(sp == std::string::npos ? std::string_view(line)
                                                                  : std::string_view(line).substr(0, sp));
    if (!piece.empty()) {
      std::string pieceStr(piece);
      if (seen.insert(pieceStr).second) {
        out += pieceStr;
        out += "\t0.0\n";
        ++lineCount;
      }
    }
  }
  if (lineCount == 0) return {};
  const std::string outPath = zg::pathToUtf8(vocabPath);
  return zg::writeFile(outPath, out) ? outPath : std::string{};
}

std::string prepareTransducerHotwords(const std::string &tokensPath,
                                      const std::string &rawHotwordsPath,
                                      std::string &outModelingUnit,
                                      size_t maxWords) {
  outModelingUnit = "cjkchar";
  if (tokensPath.empty() || rawHotwordsPath.empty() || maxWords == 0) return {};
  std::error_code ec;
  const std::filesystem::path rawPath = zg::utf8Path(rawHotwordsPath);
  if (!std::filesystem::is_regular_file(rawPath, ec) ||
      !std::filesystem::is_regular_file(zg::utf8Path(tokensPath), ec)) {
    return {};
  }
  const auto validTokens = loadValidTokens(tokensPath);
  if (validTokens.empty()) return {};

  const bool spacedCjk = cjkSpelledAsWordsFromSet(validTokens);
  outModelingUnit = spacedCjk ? "bpe" : "cjkchar";

  std::ifstream in(rawPath, std::ios::binary);
  if (!in) return {};
  std::string joined;
  std::string line;
  std::vector<std::string> chars;
  size_t kept = 0;
  while (kept < maxWords && std::getline(in, line)) {
    const std::string_view word = trimSv(line);
    if (isValidHotwordHan(word, &chars)) {
      bool usable = true;
      for (const auto &ch : chars) {
        if (spacedCjk) {
          if (validTokens.find(std::string(kSpPrefix) + ch) == validTokens.end()) {
            usable = false;
            break;
          }
        } else {
          if (validTokens.find(ch) == validTokens.end()) {
            usable = false;
            break;
          }
        }
      }
      if (!usable) continue;
      if (spacedCjk) {
        for (size_t i = 0; i < chars.size(); ++i) {
          if (i > 0) joined.push_back(' ');
          joined += chars[i];
        }
      } else {
        joined.append(word);
      }
      joined.push_back('\n');
      ++kept;
    } else if (spacedCjk && canEncodeBpeAsciiWord(word, validTokens)) {
      joined.append(word);
      joined.push_back('\n');
      ++kept;
    }
  }
  return joined;
}

std::string prepareBpeHotwords(const std::string &tokensPath, const std::string &rawHotwordsPath) {
  if (tokensPath.empty() || rawHotwordsPath.empty()) return {};
  std::error_code ec;
  const std::filesystem::path rawPath = zg::utf8Path(rawHotwordsPath);
  if (!std::filesystem::is_regular_file(rawPath, ec) ||
      !std::filesystem::is_regular_file(zg::utf8Path(tokensPath), ec)) {
    return {};
  }
  const auto validTokens = loadValidTokens(tokensPath);
  if (validTokens.empty()) return {};
  const bool spacedCjk = cjkSpelledAsWordsFromSet(validTokens);

  std::ifstream in(rawPath, std::ios::binary);
  if (!in) return {};
  std::string content;
  std::string line;
  std::vector<std::string> chars;
  size_t kept = 0;
  while (kept < 200 && std::getline(in, line)) {
    const std::string_view word = trimSv(line);
    if (!isValidHotwordHan(word, &chars)) continue;
    bool allInVocab = true;
    for (const auto &ch : chars) {
      if (spacedCjk) {
        if (validTokens.find(std::string(kSpPrefix) + ch) == validTokens.end()) {
          allInVocab = false;
          break;
        }
      } else if (validTokens.find(std::string(kSpPrefix) + ch) == validTokens.end() &&
                 validTokens.find(ch) == validTokens.end()) {
        allInVocab = false;
        break;
      }
    }
    if (allInVocab) {
      if (spacedCjk) {
        for (size_t i = 0; i < chars.size(); ++i) {
          if (i > 0) content.push_back(' ');
          content += chars[i];
        }
      } else {
        content.append(word);
      }
      content += " :1.8\n";
      ++kept;
    }
  }
  if (content.empty()) return {};
  const std::string outPath = zg::pathToUtf8(rawPath.parent_path() / "hotwords.bpe.txt");
  return zg::writeFile(outPath, content) ? outPath : std::string{};
}

std::string prepareTokenizedHotwords(const std::string &tokensPath,
                                     const std::string &rawHotwordsPath) {
  if (tokensPath.empty() || rawHotwordsPath.empty()) return {};
  std::error_code ec;
  const std::filesystem::path rawPath = zg::utf8Path(rawHotwordsPath);
  if (!std::filesystem::is_regular_file(rawPath, ec) ||
      !std::filesystem::is_regular_file(zg::utf8Path(tokensPath), ec)) {
    return {};
  }
  const auto validTokens = loadValidTokens(tokensPath);
  if (validTokens.empty()) return {};

  std::ifstream in(rawPath, std::ios::binary);
  if (!in) return {};
  std::string content;
  std::string line;
  std::vector<std::string> chars;
  std::vector<std::string> mapped;
  while (std::getline(in, line)) {
    const std::string_view word = trimSv(line);
    if (!isValidHotwordHan(word, &chars)) continue;
    mapped.clear();
    bool allMatched = true;
    for (const auto &ch : chars) {
      const std::string sp = std::string(kSpPrefix) + ch;
      if (validTokens.find(sp) != validTokens.end()) {
        mapped.push_back(sp);
      } else if (validTokens.find(ch) != validTokens.end()) {
        mapped.push_back(ch);
      } else {
        allMatched = false;
        break;
      }
    }
    if (allMatched && !mapped.empty()) {
      for (size_t i = 0; i < mapped.size(); ++i) {
        if (i > 0) content.push_back(' ');
        content += mapped[i];
      }
      content += " :1.8\n";
    }
  }
  if (content.empty()) return {};
  const std::string outPath = zg::pathToUtf8(rawPath.parent_path() / "hotwords.tokenized.txt");
  return zg::writeFile(outPath, content) ? outPath : std::string{};
}

std::string prepareQwen3Hotwords(const std::string &rawHotwordsPath,
                                 size_t maxWords,
                                 size_t maxBytes) {
  if (rawHotwordsPath.empty() || maxWords == 0 || maxBytes == 0) return {};
  std::ifstream in(zg::utf8Path(rawHotwordsPath), std::ios::binary);
  if (!in) return {};

  std::string out;
  size_t count = 0;
  std::string line;
  while (count < maxWords && std::getline(in, line)) {
    const std::string_view word = trimSv(line);
    if (word.empty()) continue;
    const size_t needed = (out.empty() ? 0 : 1) + word.size();
    if (out.size() + needed > maxBytes) break;
    if (!out.empty()) out.push_back(',');
    out.append(word);
    ++count;
  }
  return out;
}

}  // namespace zg::speech
