// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/word_pairs.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <string_view>
#include <unordered_set>

#include "core/han_variant.h"
#include "core/paths.h"
#include "core/session_topic_cache.h"
#include "core/text.h"

namespace zg {
namespace {

constexpr double kSuffixBackoff = 0.45;
constexpr double kSingleCharBackoff = 0.18;
constexpr double kAssocLengthDecay = 0.52;
constexpr double kAssocRankDecay = 0.72;
constexpr double kSessionHotBoost = 1.5;
constexpr double kSessionHalfLifeMs = 10.0 * 60.0 * 1000.0;
constexpr int64_t kSessionWindowMs = 30LL * 60 * 1000;
constexpr int kConfidenceEvents = 3;
constexpr size_t kFlushBatchThreshold = 8;
constexpr int64_t kFlushIntervalMs = 10LL * 1000;
constexpr double kSecondsPerDay = 86400.0;
constexpr double kMinAliveCount = 0.15;

int64_t steadyMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

int64_t wallNowSec() {
  return std::chrono::duration_cast<std::chrono::seconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

int pureHanLenAny(const std::string &text) {
  if (text.empty()) {
    return -1;
  }
  int count = 0;
  for (const std::string &ch : utf8Split(text)) {
    if (!isHan(utf8Codepoint(ch))) {
      return -1;
    }
    ++count;
  }
  return count;
}

bool isSafeEnglishToken(const std::string &text) {
  if (text.size() < 2 || text.size() > 24) return false;
  const unsigned char first = static_cast<unsigned char>(text.front());
  if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z'))) {
    return false;
  }
  bool hasLower = false;
  bool hasUpper = false;
  size_t digitCount = 0;
  size_t hexLikeCount = 0;
  int caseTransitions = 0;
  int prevCase = 0;  // 1=lower, 2=upper
  std::string lower;
  lower.reserve(text.size());
  for (unsigned char c : text) {
    if (c >= 'a' && c <= 'z') {
      hasLower = true;
      lower.push_back(static_cast<char>(c));
      if (c <= 'f') ++hexLikeCount;
      if (prevCase == 2) ++caseTransitions;
      prevCase = 1;
    } else if (c >= 'A' && c <= 'Z') {
      hasUpper = true;
      lower.push_back(static_cast<char>(c - 'A' + 'a'));
      if (c <= 'F') ++hexLikeCount;
      if (prevCase == 1) ++caseTransitions;
      prevCase = 2;
    } else if (c >= '0' && c <= '9') {
      ++digitCount;
      ++hexLikeCount;
      lower.push_back(static_cast<char>(c));
      prevCase = 0;
    } else if (c == '_' || c == '-' || c == '+' || c == '#' || c == '.') {
      if (c == '_' || c == '-') ++hexLikeCount;
      lower.push_back(static_cast<char>(c));
      prevCase = 0;
    } else {
      return false;
    }
  }
  if (!hasLower && !hasUpper) return false;
  // Reject API key / token prefixes (matches Kotlin EnglishLearned.isSafeTechToken)
  static const char *const kSecretPrefixes[] = {
      "sk-", "pk-", "ghp_", "gho_", "ghu_", "ghs_", "ak_", "api_",
      "eyj", "xox", "akia", "bearer",
  };
  for (const char *pfx : kSecretPrefixes) {
    if (startsWith(lower, pfx)) return false;
  }
  // Reject hex hashes (e.g. a1b2c3d4e5 / deadbeef01)
  if (text.size() >= 8 && digitCount > 0 && hexLikeCount == text.size()) {
    return false;
  }
  // Reject high-entropy password/secret-like tokens (digits + mixed case or many digits)
  if (digitCount >= 4 && text.size() >= 8) return false;
  if (text.size() >= 10 && digitCount > 0 && hasLower && hasUpper) return false;
  if (caseTransitions >= 4) return false;
  return true;
}

bool isIntraClausePunct(const std::string &text) {
  return text == "，" || text == "、" || text == "," || text == "：" ||
         text == ":";
}

bool isFunctionSingleChar(const std::string &word) {
  static const std::unordered_set<std::string> kFunc = {
      "的", "了", "是", "在", "我", "和", "也", "就", "都", "有",
      "不", "一", "这", "那", "吗", "呢", "吧", "啊", "呀", "着",
  };
  return kFunc.count(word) > 0;
}

std::string normalizeToken(const std::string &raw) {
  const std::string cleaned = trim(raw);
  if (cleaned.empty()) return {};
  if (isSafeEnglishToken(cleaned)) {
    return cleaned;
  }
  return HanVariant::instance().loaded()
             ? HanVariant::instance().toSimplified(cleaned)
             : cleaned;
}

std::string joinTailChars(const std::vector<std::string> &chars, size_t count) {
  if (count == 0 || chars.empty()) {
    return {};
  }
  const size_t start = chars.size() > count ? (chars.size() - count) : 0;
  std::string out;
  for (size_t i = start; i < chars.size(); ++i) {
    out += chars[i];
  }
  return out;
}

std::vector<std::string> extractTrailingHanChars(const std::string &text) {
  const auto all = utf8Split(text);
  size_t start = all.size();
  while (start > 0 && isHan(utf8Codepoint(all[start - 1]))) {
    --start;
  }
  return std::vector<std::string>(all.begin() + static_cast<ptrdiff_t>(start),
                                  all.end());
}

std::string extractTrailingAsciiToken(const std::string &text) {
  const std::string trimmed = trim(text);
  if (trimmed.empty()) return {};
  size_t pos = trimmed.size();
  while (pos > 0) {
    const unsigned char c = static_cast<unsigned char>(trimmed[pos - 1]);
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
        (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '+' ||
        c == '#' || c == '.') {
      --pos;
    } else {
      break;
    }
  }
  const std::string tok = trimmed.substr(pos);
  return isSafeEnglishToken(tok) ? tok : std::string();
}

void appendUniqueKey(std::vector<std::string> *keys, const std::string &key) {
  if (key.empty()) {
    return;
  }
  for (const std::string &existing : *keys) {
    if (existing == key) {
      return;
    }
  }
  keys->push_back(key);
}

}  // namespace

WordPairs &WordPairs::instance() {
  static WordPairs pairs;
  return pairs;
}

int64_t WordPairs::resolveNowSec(int64_t nowSec) {
  return nowSec > 0 ? nowSec : wallNowSec();
}

double WordPairs::decayFactor(int64_t lastSec, int64_t nowSec) {
  if (lastSec <= 0 || nowSec <= lastSec) return 1.0;
  const double dtDays = static_cast<double>(nowSec - lastSec) / kSecondsPerDay;
  return std::pow(0.5, dtDays / kDecayHalfLifeDays);
}

void WordPairs::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  userPairsPath_.clear();
  counts_.clear();
  sessionRecent_.clear();
  assocWord_.clear();
  assocChar_.clear();
  activeRecent_.clear();
  activeLastWord_.clear();
  loaded_ = false;
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushMs_ = 0;
}

void WordPairs::load(const std::string &userPairsPath,
                     const std::string &assocWordPath,
                     const std::string &assocCharPath) {
  std::unordered_map<std::string, std::vector<std::string>> wordTbl;
  std::unordered_map<std::string, std::vector<std::string>> charTbl;
  if (!assocWordPath.empty()) {
    loadAssocTable(assocWordPath, &wordTbl);
  }
  if (!assocCharPath.empty()) {
    loadAssocTable(assocCharPath, &charTbl);
  }

  std::lock_guard<std::mutex> lock(mutex_);
  userPairsPath_ = userPairsPath;
  counts_.clear();
  if (!userPairsPath.empty()) {
    loadUserPairsLocked(userPairsPath);
  }
  if (!wordTbl.empty()) {
    assocWord_ = std::move(wordTbl);
  }
  if (!charTbl.empty()) {
    assocChar_ = std::move(charTbl);
  }
  loaded_ = true;
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushMs_ = steadyMs();
}

void WordPairs::loadUserPairsLocked(const std::string &path) {
  const std::string data = readTextFile(path);
  if (data.empty()) {
    return;
  }
  const int64_t nowSec = wallNowSec();
  size_t pos = 0;
  const size_t n = data.size();
  while (pos < n) {
    size_t end = data.find('\n', pos);
    if (end == std::string::npos) {
      end = n;
    }
    std::string_view line(data.data() + pos, end - pos);
    pos = end + 1;
    if (!line.empty() && line.back() == '\r') {
      line.remove_suffix(1);
    }
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t t1 = line.find('\t');
    if (t1 == std::string_view::npos) continue;
    const size_t t2 = line.find('\t', t1 + 1);
    if (t2 == std::string_view::npos) continue;
    const size_t t3 = line.find('\t', t2 + 1);

    const std::string prev = normalizeToken(std::string(line.substr(0, t1)));
    const std::string next =
        normalizeToken(std::string(line.substr(t1 + 1, t2 - t1 - 1)));
    if (prev.empty() || next.empty() || prev == next) {
      continue;
    }
    const std::string countStr =
        trim(std::string(t3 == std::string_view::npos
                             ? line.substr(t2 + 1)
                             : line.substr(t2 + 1, t3 - t2 - 1)));
    char *endPtr = nullptr;
    const double count = std::strtod(countStr.c_str(), &endPtr);
    if (endPtr == countStr.c_str() || !std::isfinite(count) || count <= 0.0) {
      continue;
    }
    int64_t lastSec = nowSec;
    if (t3 != std::string_view::npos) {
      const std::string tsStr = trim(std::string(line.substr(t3 + 1)));
      if (!tsStr.empty()) {
        const int64_t parsed = std::strtoll(tsStr.c_str(), nullptr, 10);
        if (parsed > 0) lastSec = parsed;
      }
    }
    const double decayed = count * decayFactor(lastSec, nowSec);
    if (decayed < kMinAliveCount) continue;

    auto &row = counts_[prev];
    if (row.size() < kMaxNext || row.count(next) > 0) {
      auto &entry = row[next];
      entry.count += decayed;
      entry.lastSec = std::max(entry.lastSec, nowSec);
    }
  }
  while (counts_.size() > kMaxPrefixes) {
    evictSmallestPrefixLocked(nowSec);
  }
}

void WordPairs::loadAssocTable(
    const std::string &path,
    std::unordered_map<std::string, std::vector<std::string>> *out) {
  const std::string data = readTextFile(path);
  if (data.empty()) {
    return;
  }
  size_t pos = 0;
  const size_t n = data.size();
  while (pos < n) {
    size_t end = data.find('\n', pos);
    if (end == std::string::npos) {
      end = n;
    }
    std::string_view line(data.data() + pos, end - pos);
    pos = end + 1;
    if (!line.empty() && line.back() == '\r') {
      line.remove_suffix(1);
    }
    if (line.empty() || line[0] == '#') {
      continue;
    }
    const size_t tab = line.find('\t');
    if (tab == std::string_view::npos || tab == 0 || tab + 1 >= line.size()) {
      continue;
    }
    std::string key(line.substr(0, tab));
    std::vector<std::string> vals;
    size_t cur = tab + 1;
    while (cur <= line.size()) {
      size_t nextTab = line.find('\t', cur);
      const size_t stop =
          (nextTab == std::string_view::npos) ? line.size() : nextTab;
      if (stop > cur) {
        vals.emplace_back(line.substr(cur, stop - cur));
      }
      if (nextTab == std::string_view::npos) {
        break;
      }
      cur = nextTab + 1;
    }
    if (!vals.empty()) {
      (*out)[std::move(key)] = std::move(vals);
    }
  }
}

void WordPairs::evictSmallestPrefixLocked(int64_t nowWallSec) {
  if (counts_.empty()) {
    return;
  }
  auto victim = counts_.end();
  double bestSum = 0.0;
  for (auto it = counts_.begin(); it != counts_.end(); ++it) {
    double sum = 0.0;
    for (const auto &kv : it->second) {
      sum += kv.second.count * decayFactor(kv.second.lastSec, nowWallSec);
    }
    if (victim == counts_.end() || sum < bestSum) {
      victim = it;
      bestSum = sum;
    }
  }
  if (victim != counts_.end()) {
    counts_.erase(victim);
  }
}

void WordPairs::recordLocked(const std::string &fromKey,
                             const std::string &nextKey,
                             int64_t nowSteadyMs,
                             int64_t nowWallSec) {
  if (fromKey.empty() || nextKey.empty() || fromKey == nextKey) {
    return;
  }
  if (counts_.find(fromKey) == counts_.end() &&
      counts_.size() >= kMaxPrefixes) {
    evictSmallestPrefixLocked(nowWallSec);
  }
  auto &row = counts_[fromKey];
  if (row.size() >= kMaxNext && row.find(nextKey) == row.end()) {
    auto victim = row.begin();
    double minVal = victim->second.count *
                    decayFactor(victim->second.lastSec, nowWallSec);
    for (auto it = row.begin(); it != row.end(); ++it) {
      const double v =
          it->second.count * decayFactor(it->second.lastSec, nowWallSec);
      if (v < minVal) {
        victim = it;
        minVal = v;
      }
    }
    if (victim != row.end()) {
      const std::string victimKey = victim->first;
      if (minVal > 1.0) {
        for (auto &kv : row) {
          const double decayed =
              kv.second.count * decayFactor(kv.second.lastSec, nowWallSec);
          kv.second.count = std::max(1.0, decayed - 1.0);
          kv.second.lastSec = nowWallSec;
        }
      }
      row.erase(victimKey);
    }
  }
  auto &entry = row[nextKey];
  if (entry.lastSec > 0) {
    entry.count =
        entry.count * decayFactor(entry.lastSec, nowWallSec) + 1.0;
  } else {
    entry.count = 1.0;
  }
  entry.lastSec = nowWallSec;

  auto &sRow = sessionRecent_[fromKey];
  sRow[nextKey] = nowSteadyMs;
  if (sRow.size() > kMaxNext) {
    auto oldest = sRow.begin();
    for (auto it = sRow.begin(); it != sRow.end(); ++it) {
      if (it->second < oldest->second) {
        oldest = it;
      }
    }
    if (oldest != sRow.end()) {
      sRow.erase(oldest);
    }
  }
  if (sessionRecent_.size() > 256) {
    sessionRecent_.erase(sessionRecent_.begin());
  }
  dirty_ = true;
  ++pendingWrites_;
}

bool WordPairs::record(const std::string &previous, const std::string &word,
                       int64_t nowSec) {
  const std::string from = normalizeToken(previous);
  const std::string next = normalizeToken(word);
  if (from.empty() || next.empty() || from == next) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  recordLocked(from, next, steadyMs(), resolveNowSec(nowSec));
  return true;
}

bool WordPairs::onCommittedText(const std::string &committedText,
                                int64_t nowSec) {
  const std::string cleaned = trim(committedText);
  if (cleaned.empty()) {
    clearActiveContext();
    return false;
  }
  // 句内逗号/顿号/冒号：保留跨分句 activeRecent_，仅清空相邻词 activeLastWord_
  if (isIntraClausePunct(cleaned)) {
    std::lock_guard<std::mutex> lock(mutex_);
    activeLastWord_.clear();
    return false;
  }

  const int64_t wall = resolveNowSec(nowSec);
  const int64_t nowMs = steadyMs();

  // 安全英文/技术词：学习 中→英 转移，保留 activeRecent_ 并更新 activeLastWord_
  if (isSafeEnglishToken(cleaned)) {
    std::lock_guard<std::mutex> lock(mutex_);
    std::vector<std::string> keys;
    if (!activeLastWord_.empty()) {
      appendUniqueKey(&keys, activeLastWord_);
    }
    if (!activeRecent_.empty()) {
      const auto recentChars = utf8Split(activeRecent_);
      const size_t maxSuf = std::min<size_t>(2, recentChars.size());
      for (size_t len = 1; len <= maxSuf; ++len) {
        appendUniqueKey(&keys, joinTailChars(recentChars, len));
      }
    }
    for (const auto &key : keys) {
      recordLocked(key, cleaned, nowMs, wall);
    }
    activeLastWord_ = cleaned;
    return !keys.empty();
  }

  const int length = pureHanLenAny(cleaned);
  if (length <= 0) {
    clearActiveContext();
    return false;
  }
  const std::string simpWord = HanVariant::instance().loaded()
                                   ? HanVariant::instance().toSimplified(cleaned)
                                   : cleaned;
  std::lock_guard<std::mutex> lock(mutex_);
  // 长句保留在最近上文中，下一次预测仍能读到句尾，但整句不作为一个后继词入库。
  if (static_cast<size_t>(length) > kMaxWordChars) {
    activeRecent_ =
        joinTailChars(utf8Split(activeRecent_ + simpWord), kMaxRecentChars);
    activeLastWord_.clear();
    return false;
  }
  std::vector<std::string> keys;
  const auto addKeysOf = [&keys](const std::string &ctx) {
    if (ctx.empty()) return;
    if (isSafeEnglishToken(ctx)) {
      appendUniqueKey(&keys, ctx);
      return;
    }
    const auto chars = utf8Split(ctx);
    if (chars.empty()) return;
    if (chars.size() <= kMaxWordChars) {
      appendUniqueKey(&keys, ctx);
    }
    const size_t maxSuf =
        std::min(kMaxSuffix, chars.size() > 0 ? chars.size() - 1 : 0);
    for (size_t len = 2; len <= maxSuf; ++len) {
      appendUniqueKey(&keys, joinTailChars(chars, len));
    }
  };

  if (!activeRecent_.empty()) {
    const auto recentChars = utf8Split(activeRecent_);
    addKeysOf(joinTailChars(recentChars, kMaxSuffix));
  }
  if (!activeLastWord_.empty()) {
    addKeysOf(activeLastWord_);
  }

  for (const std::string &key : keys) {
    recordLocked(key, simpWord, nowMs, wall);
  }

  activeRecent_ =
      joinTailChars(utf8Split(activeRecent_ + simpWord), kMaxRecentChars);
  activeLastWord_ = simpWord;
  return !keys.empty();
}

void WordPairs::clearActiveContext() {
  std::lock_guard<std::mutex> lock(mutex_);
  activeRecent_.clear();
  activeLastWord_.clear();
}

std::string WordPairs::activeRecentContext() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return activeRecent_;
}

std::string WordPairs::activeLastWord() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return activeLastWord_;
}

bool WordPairs::hasPendingFlush() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return dirty_ && !userPairsPath_.empty();
}

bool WordPairs::flush(bool force) {
  std::string targetPath;
  std::string serialized;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!dirty_ || userPairsPath_.empty()) {
      return false;
    }
    const int64_t now = steadyMs();
    if (!force && pendingWrites_ < kFlushBatchThreshold &&
        lastFlushMs_ != 0 && (now - lastFlushMs_) < kFlushIntervalMs) {
      return false;
    }
    const int64_t nowSec = wallNowSec();
    targetPath = userPairsPath_;
    struct RankedItem {
      std::string word;
      int count;
      int64_t lastSec;
    };
    struct RankedRow {
      int total;
      std::string prefix;
      std::vector<RankedItem> nexts;
    };
    std::vector<RankedRow> ranked;
    ranked.reserve(counts_.size());
    for (const auto &entry : counts_) {
      int sum = 0;
      std::vector<RankedItem> nexts;
      for (const auto &kv : entry.second) {
        const double decayed =
            kv.second.count * decayFactor(kv.second.lastSec, nowSec);
        if (decayed < kMinAliveCount) continue;
        const int rounded = std::max(1, static_cast<int>(std::llround(decayed)));
        sum += rounded;
        nexts.push_back({kv.first, rounded, kv.second.lastSec});
      }
      if (nexts.empty()) continue;
      std::sort(nexts.begin(), nexts.end(),
                [](const RankedItem &a, const RankedItem &b) {
                  if (a.count != b.count) return a.count > b.count;
                  return a.word < b.word;
                });
      ranked.push_back(RankedRow{sum, entry.first, std::move(nexts)});
    }
    std::sort(ranked.begin(), ranked.end(),
              [](const RankedRow &a, const RankedRow &b) {
                if (a.total != b.total) return a.total > b.total;
                return a.prefix < b.prefix;
              });
    const size_t keep = std::min(kMaxPrefixes, ranked.size());
    for (size_t i = 0; i < keep; ++i) {
      for (const auto &item : ranked[i].nexts) {
        serialized += ranked[i].prefix;
        serialized.push_back('\t');
        serialized += item.word;
        serialized.push_back('\t');
        serialized += std::to_string(item.count);
        serialized.push_back('\t');
        serialized += std::to_string(item.lastSec > 0 ? item.lastSec : nowSec);
        serialized.push_back('\n');
      }
    }
    dirty_ = false;
    pendingWrites_ = 0;
    lastFlushMs_ = now;
  }

  namespace fs = std::filesystem;
  std::error_code ec;
  const fs::path dst = utf8Path(targetPath);
  fs::create_directories(dst.parent_path(), ec);
  const fs::path tmp = utf8Path(targetPath + ".tmp");
  {
    std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
    if (!out) {
      return false;
    }
    out.write(serialized.data(), static_cast<std::streamsize>(serialized.size()));
    out.flush();
    if (!out) {
      return false;
    }
  }
  fs::rename(tmp, dst, ec);
  if (ec) {
    ec.clear();
    fs::copy_file(tmp, dst, fs::copy_options::overwrite_existing, ec);
    std::error_code rmEc;
    fs::remove(tmp, rmEc);
    return !ec;
  }
  return true;
}

int WordPairs::observations(const std::string &previous, int64_t nowSec) const {
  const std::string key = normalizeToken(previous);
  if (key.empty()) {
    return 0;
  }
  const int64_t wall = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  const auto found = counts_.find(key);
  if (found == counts_.end()) {
    return 0;
  }
  double sum = 0.0;
  for (const auto &kv : found->second) {
    const double d = kv.second.count * decayFactor(kv.second.lastSec, wall);
    if (d >= kMinAliveCount) sum += d;
  }
  return static_cast<int>(std::llround(sum));
}

std::vector<std::pair<std::string, int>> WordPairs::candidatesWithCounts(
    const std::string &previous, size_t limit, int64_t nowSec) const {
  const std::string key = normalizeToken(previous);
  if (key.empty() || limit == 0) {
    return {};
  }
  const int64_t wall = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  const auto found = counts_.find(key);
  if (found == counts_.end()) {
    return {};
  }
  std::vector<std::pair<std::string, double>> raw;
  raw.reserve(found->second.size());
  for (const auto &kv : found->second) {
    const double d = kv.second.count * decayFactor(kv.second.lastSec, wall);
    if (d >= kMinAliveCount) {
      raw.emplace_back(kv.first, d);
    }
  }
  std::sort(raw.begin(), raw.end(), [](const auto &a, const auto &b) {
    if (std::fabs(a.second - b.second) > 1e-6) return a.second > b.second;
    return a.first < b.first;
  });
  std::vector<std::pair<std::string, int>> items;
  const size_t n = std::min(limit, raw.size());
  items.reserve(n);
  for (size_t i = 0; i < n; ++i) {
    items.emplace_back(raw[i].first,
                       std::max(1, static_cast<int>(std::llround(raw[i].second))));
  }
  return items;
}

std::unordered_map<std::string, double> WordPairs::evidenceFor(
    const std::string &recentContext,
    const std::string &lastWord,
    size_t limit,
    int64_t nowSec) const {
  std::unordered_map<std::string, double> scores;
  if (limit == 0 || (recentContext.empty() && lastWord.empty())) {
    return scores;
  }
  const auto &hv = HanVariant::instance();
  std::vector<std::string> contexts;
  if (!recentContext.empty()) {
    const std::string asciiTail = extractTrailingAsciiToken(recentContext);
    if (!asciiTail.empty()) {
      appendUniqueKey(&contexts, asciiTail);
    }
    const std::string simp =
        hv.loaded() ? hv.toSimplified(recentContext) : recentContext;
    const auto tail = extractTrailingHanChars(simp);
    if (!tail.empty()) {
      appendUniqueKey(&contexts, joinTailChars(tail, 6));
    }
  }
  if (!lastWord.empty()) {
    if (isSafeEnglishToken(trim(lastWord))) {
      appendUniqueKey(&contexts, trim(lastWord));
    } else {
      const std::string simp =
          hv.loaded() ? hv.toSimplified(lastWord) : lastWord;
      const auto tail = extractTrailingHanChars(simp);
      if (!tail.empty()) {
        appendUniqueKey(&contexts, joinTailChars(tail, kMaxWordChars));
      }
    }
  }
  if (contexts.empty()) {
    return scores;
  }

  const int64_t nowMs = steadyMs();
  const int64_t wall = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  for (size_t ctxIdx = 0; ctxIdx < contexts.size(); ++ctxIdx) {
    const double ctxDecay =
        (ctxIdx == 0) ? 1.0 : std::pow(0.6, static_cast<double>(ctxIdx));
    const bool asciiCtx = isSafeEnglishToken(contexts[ctxIdx]);

    // 1. 个人自学习级联回退（45 天半衰期衰减）+ 本会话热启动
    std::vector<std::pair<std::string, size_t>> personalKeys;
    if (asciiCtx) {
      personalKeys.emplace_back(contexts[ctxIdx], 2);
    } else {
      const auto chars = utf8Split(contexts[ctxIdx]);
      if (chars.empty()) continue;
      personalKeys.emplace_back(contexts[ctxIdx], chars.size());
      const size_t maxSuf =
          std::min(kMaxSuffix, chars.size() > 0 ? chars.size() - 1 : 0);
      for (size_t len = maxSuf; len >= 1; --len) {
        personalKeys.emplace_back(joinTailChars(chars, len), len);
        if (len == 1) break;
      }
    }
    int matchedPersonalLen = -1;
    for (const auto &[key, len] : personalKeys) {
      const auto rowIt = counts_.find(key);
      if (rowIt == counts_.end() || rowIt->second.empty()) {
        continue;
      }
      double total = 0.0;
      for (const auto &kv : rowIt->second) {
        const double d = kv.second.count * decayFactor(kv.second.lastSec, wall);
        if (d >= kMinAliveCount) total += d;
      }
      if (total <= 0.0) {
        continue;
      }
      if (matchedPersonalLen < 0) {
        matchedPersonalLen = static_cast<int>(len);
      }
      const int dropped =
          std::max(0, matchedPersonalLen - static_cast<int>(len));
      const double backoff =
          (!asciiCtx && len == 1 && utf8Length(contexts[ctxIdx]) > 1)
              ? (kSingleCharBackoff *
                 std::pow(kSuffixBackoff, std::max(0, dropped - 1)))
              : std::pow(kSuffixBackoff, dropped);
      const double confidence =
          std::min(1.0, total / static_cast<double>(kConfidenceEvents));
      const auto sRowIt = sessionRecent_.find(key);
      for (const auto &[word, entry] : rowIt->second) {
        const double decayed = entry.count * decayFactor(entry.lastSec, wall);
        if (decayed < kMinAliveCount) continue;
        double effCount = decayed;
        double effTotal = total;
        if (sRowIt != sessionRecent_.end()) {
          const auto tIt = sRowIt->second.find(word);
          if (tIt != sRowIt->second.end() && nowMs >= tIt->second &&
              (nowMs - tIt->second) <= kSessionWindowMs) {
            const double boost =
                kSessionHotBoost *
                std::pow(0.5, static_cast<double>(nowMs - tIt->second) /
                                  kSessionHalfLifeMs);
            effCount += boost;
            effTotal += boost;
          }
        }
        const double s =
            (effCount / effTotal) * 1.35 * confidence * backoff * ctxDecay;
        auto &cur = scores[word];
        if (s > cur) {
          cur = s;
        }
      }
    }

    if (asciiCtx) continue;
    const auto chars = utf8Split(contexts[ctxIdx]);
    // 2. 随包静态词表（assoc_zh）与字符表（assoc_char）级联搭配
    int matchedAssocLen = -1;
    for (size_t len = std::min(kMaxSuffix, chars.size()); len >= 1; --len) {
      const std::string key = joinTailChars(chars, len);
      const auto wIt = assocWord_.find(key);
      const auto cIt = (len <= 3) ? assocChar_.find(key) : assocChar_.end();
      if (wIt == assocWord_.end() && cIt == assocChar_.end()) {
        if (len == 1) break;
        continue;
      }
      if (matchedAssocLen < 0) {
        matchedAssocLen = static_cast<int>(len);
      }
      const int dropped = std::max(0, matchedAssocLen - static_cast<int>(len));
      const double lenFactor = std::pow(kAssocLengthDecay, dropped);
      if (wIt != assocWord_.end()) {
        for (size_t idx = 0; idx < wIt->second.size() && idx < limit; ++idx) {
          const double s =
              0.55 * lenFactor *
              std::pow(kAssocRankDecay, static_cast<double>(idx)) * ctxDecay;
          auto &cur = scores[wIt->second[idx]];
          if (s > cur) {
            cur = s;
          }
        }
      }
      if (cIt != assocChar_.end()) {
        for (size_t idx = 0; idx < cIt->second.size() && idx < limit; ++idx) {
          const double s =
              0.45 * lenFactor *
              std::pow(kAssocRankDecay, static_cast<double>(idx)) * ctxDecay;
          auto &cur = scores[cIt->second[idx]];
          if (s > cur) {
            cur = s;
          }
        }
      }
      if (len == 1) break;
    }
  }
  return scores;
}

std::vector<std::string> WordPairs::predictNext(const std::string &context,
                                                size_t limit,
                                                int64_t nowSec) const {
  if (limit == 0) return {};
  std::string ctx = context;
  std::string lastW;
  if (ctx.empty()) {
    std::lock_guard<std::mutex> lock(mutex_);
    ctx = activeRecent_;
    lastW = activeLastWord_;
  }
  if (ctx.empty() && lastW.empty()) return {};

  auto ev = evidenceFor(ctx, lastW, limit * 3, nowSec);
  if (ev.empty()) return {};

  std::vector<std::pair<double, std::string>> ranked;
  ranked.reserve(ev.size());
  for (const auto &[word, baseScore] : ev) {
    if (word.empty()) continue;
    double score = baseScore;
    // 抑制高频单字虚词垄断首屏联想
    if (utf8Length(word) == 1 && isFunctionSingleChar(word)) {
      score *= 0.45;
    } else if (utf8Length(word) >= 2) {
      score *= 1.12;
    }
    // 融合跨句主题缓存增益
    const float topicBoost = SessionTopicCache::instance().boostFor(word);
    if (topicBoost > 0.0f) {
      score += static_cast<double>(topicBoost) * 0.25;
    }
    ranked.emplace_back(score, word);
  }
  std::sort(ranked.begin(), ranked.end(), [](const auto &a, const auto &b) {
    if (std::fabs(a.first - b.first) > 1e-6) return a.first > b.first;
    return a.second < b.second;
  });

  std::vector<std::string> out;
  const size_t n = std::min(limit, ranked.size());
  out.reserve(n);
  for (size_t i = 0; i < n; ++i) {
    out.push_back(std::move(ranked[i].second));
  }
  return out;
}

}  // namespace zg
