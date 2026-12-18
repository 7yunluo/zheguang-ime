// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/word_pairs.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <string_view>

#include "core/han_variant.h"
#include "core/paths.h"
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
constexpr size_t kMaxWholeWordWindow = 16;
constexpr double kMinLeadMargin = 0.06;
constexpr double kPinnedEvidence = 1e6;

int64_t steadyMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

bool isPureHanWord(const std::string &text, size_t *outLen = nullptr) {
  if (text.empty()) {
    return false;
  }
  const auto chars = utf8Split(text);
  if (chars.empty() || chars.size() > WordPairs::kMaxWordChars) {
    return false;
  }
  for (const std::string &ch : chars) {
    if (!isHan(utf8Codepoint(ch))) {
      return false;
    }
  }
  if (outLen != nullptr) {
    *outLen = chars.size();
  }
  return true;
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
  const auto &hv = HanVariant::instance();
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
    if (t1 == std::string_view::npos) {
      continue;
    }
    const size_t t2 = line.find('\t', t1 + 1);
    if (t2 == std::string_view::npos) {
      continue;
    }
    const std::string prev =
        hv.toSimplified(trim(std::string(line.substr(0, t1))));
    const std::string next =
        hv.toSimplified(trim(std::string(line.substr(t1 + 1, t2 - t1 - 1))));
    if (prev.empty() || next.empty() || prev == next) {
      continue;
    }
    int count = 0;
    for (size_t k = t2 + 1; k < line.size(); ++k) {
      const char ch = line[k];
      if (ch >= '0' && ch <= '9') {
        if (count < 10000000) {
          count = count * 10 + (ch - '0');
        }
      } else if (ch != ' ' && ch != '\t') {
        count = 0;
        break;
      }
    }
    if (count <= 0) {
      continue;
    }
    auto &row = counts_[prev];
    if (row.size() < kMaxNext || row.count(next) > 0) {
      row[next] += count;
    }
  }
  while (counts_.size() > kMaxPrefixes) {
    evictSmallestPrefixLocked();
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

void WordPairs::evictSmallestPrefixLocked() {
  if (counts_.empty()) {
    return;
  }
  auto victim = counts_.end();
  int bestSum = 0;
  for (auto it = counts_.begin(); it != counts_.end(); ++it) {
    int sum = 0;
    for (const auto &kv : it->second) {
      sum += kv.second;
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

void WordPairs::recordLocked(const std::string &simpFrom,
                             const std::string &simpNext,
                             int64_t now) {
  if (simpFrom.empty() || simpNext.empty() || simpFrom == simpNext) {
    return;
  }
  if (counts_.find(simpFrom) == counts_.end() &&
      counts_.size() >= kMaxPrefixes) {
    evictSmallestPrefixLocked();
  }
  auto &row = counts_[simpFrom];
  if (row.size() >= kMaxNext && row.find(simpNext) == row.end()) {
    auto victim = row.begin();
    for (auto it = row.begin(); it != row.end(); ++it) {
      if (it->second < victim->second) {
        victim = it;
      }
    }
    if (victim != row.end()) {
      const std::string victimKey = victim->first;
      const int minVal = victim->second;
      if (minVal > 1) {
        for (auto &kv : row) {
          kv.second = std::max(1, kv.second - 1);
        }
      }
      row.erase(victimKey);
    }
  }
  row[simpNext] += 1;

  auto &sRow = sessionRecent_[simpFrom];
  sRow[simpNext] = now;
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

bool WordPairs::record(const std::string &previous, const std::string &word) {
  const auto &hv = HanVariant::instance();
  const std::string from = hv.toSimplified(trim(previous));
  const std::string next = hv.toSimplified(trim(word));
  if (from.empty() || next.empty() || from == next) {
    return false;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  recordLocked(from, next, steadyMs());
  return true;
}

bool WordPairs::onCommittedText(const std::string &committedText) {
  const std::string cleaned = trim(committedText);
  if (!isPureHanWord(cleaned)) {
    std::lock_guard<std::mutex> lock(mutex_);
    activeRecent_.clear();
    activeLastWord_.clear();
    return false;
  }
  const std::string simpWord = HanVariant::instance().toSimplified(cleaned);
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<std::string> keys;
  const auto addKeysOf = [&keys](const std::string &ctx) {
    if (ctx.empty()) {
      return;
    }
    const auto chars = utf8Split(ctx);
    if (chars.empty()) {
      return;
    }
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

  const int64_t now = steadyMs();
  for (const std::string &key : keys) {
    recordLocked(key, simpWord, now);
  }

  std::vector<std::string> combined = utf8Split(activeRecent_);
  for (const std::string &ch : utf8Split(simpWord)) {
    combined.push_back(ch);
  }
  activeRecent_ = joinTailChars(combined, kMaxRecentChars);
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
    targetPath = userPairsPath_;
    struct RankedRow {
      int total;
      std::string prefix;
      std::vector<std::pair<std::string, int>> nexts;
    };
    std::vector<RankedRow> ranked;
    ranked.reserve(counts_.size());
    for (const auto &entry : counts_) {
      int sum = 0;
      std::vector<std::pair<std::string, int>> nexts(entry.second.begin(),
                                                     entry.second.end());
      for (const auto &kv : nexts) {
        sum += kv.second;
      }
      std::sort(nexts.begin(), nexts.end(),
                [](const auto &a, const auto &b) {
                  if (a.second != b.second) return a.second > b.second;
                  return a.first < b.first;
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
      for (const auto &kv : ranked[i].nexts) {
        serialized += ranked[i].prefix;
        serialized.push_back('\t');
        serialized += kv.first;
        serialized.push_back('\t');
        serialized += std::to_string(kv.second);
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

int WordPairs::observations(const std::string &previous) const {
  const std::string key = HanVariant::instance().toSimplified(trim(previous));
  if (key.empty()) {
    return 0;
  }
  std::lock_guard<std::mutex> lock(mutex_);
  const auto found = counts_.find(key);
  if (found == counts_.end()) {
    return 0;
  }
  int sum = 0;
  for (const auto &kv : found->second) {
    sum += kv.second;
  }
  return sum;
}

std::vector<std::pair<std::string, int>> WordPairs::candidatesWithCounts(
    const std::string &previous, size_t limit) const {
  const std::string key = HanVariant::instance().toSimplified(trim(previous));
  if (key.empty() || limit == 0) {
    return {};
  }
  std::lock_guard<std::mutex> lock(mutex_);
  const auto found = counts_.find(key);
  if (found == counts_.end()) {
    return {};
  }
  std::vector<std::pair<std::string, int>> items(found->second.begin(),
                                                 found->second.end());
  std::sort(items.begin(), items.end(), [](const auto &a, const auto &b) {
    if (a.second != b.second) return a.second > b.second;
    return a.first < b.first;
  });
  if (items.size() > limit) {
    items.resize(limit);
  }
  return items;
}

std::unordered_map<std::string, double> WordPairs::evidenceFor(
    const std::string &recentContext,
    const std::string &lastWord,
    size_t limit) const {
  std::unordered_map<std::string, double> scores;
  if (limit == 0 || (recentContext.empty() && lastWord.empty())) {
    return scores;
  }
  const auto &hv = HanVariant::instance();
  std::vector<std::string> contexts;
  if (!recentContext.empty()) {
    const auto tail = extractTrailingHanChars(hv.toSimplified(recentContext));
    if (!tail.empty()) {
      appendUniqueKey(&contexts, joinTailChars(tail, 6));
    }
  }
  if (!lastWord.empty()) {
    const auto tail = extractTrailingHanChars(hv.toSimplified(lastWord));
    if (!tail.empty()) {
      appendUniqueKey(&contexts, joinTailChars(tail, kMaxWordChars));
    }
  }
  if (contexts.empty()) {
    return scores;
  }

  const int64_t now = steadyMs();
  std::lock_guard<std::mutex> lock(mutex_);
  for (size_t ctxIdx = 0; ctxIdx < contexts.size(); ++ctxIdx) {
    const double ctxDecay = (ctxIdx == 0) ? 1.0 : std::pow(0.6, static_cast<double>(ctxIdx));
    const auto chars = utf8Split(contexts[ctxIdx]);
    if (chars.empty()) {
      continue;
    }

    // 1. 个人自学习级联回退 + 本会话热启动
    std::vector<std::pair<std::string, size_t>> personalKeys;
    personalKeys.emplace_back(contexts[ctxIdx], chars.size());
    const size_t maxSuf = std::min(kMaxSuffix, chars.size() > 0 ? chars.size() - 1 : 0);
    for (size_t len = maxSuf; len >= 1; --len) {
      personalKeys.emplace_back(joinTailChars(chars, len), len);
      if (len == 1) break;
    }
    int matchedPersonalLen = -1;
    for (const auto &[key, len] : personalKeys) {
      const auto rowIt = counts_.find(key);
      if (rowIt == counts_.end() || rowIt->second.empty()) {
        continue;
      }
      int total = 0;
      for (const auto &kv : rowIt->second) {
        total += kv.second;
      }
      if (total <= 0) {
        continue;
      }
      if (matchedPersonalLen < 0) {
        matchedPersonalLen = static_cast<int>(len);
      }
      const int dropped = std::max(0, matchedPersonalLen - static_cast<int>(len));
      const double backoff =
          (len == 1 && chars.size() > 1)
              ? (kSingleCharBackoff *
                 std::pow(kSuffixBackoff, std::max(0, dropped - 1)))
              : std::pow(kSuffixBackoff, dropped);
      const double confidence =
          std::min(1.0, static_cast<double>(total) / kConfidenceEvents);
      const auto sRowIt = sessionRecent_.find(key);
      for (const auto &[word, count] : rowIt->second) {
        double effCount = static_cast<double>(count);
        double effTotal = static_cast<double>(total);
        if (sRowIt != sessionRecent_.end()) {
          const auto tIt = sRowIt->second.find(word);
          if (tIt != sRowIt->second.end() && now >= tIt->second &&
              (now - tIt->second) <= kSessionWindowMs) {
            const double boost =
                kSessionHotBoost *
                std::pow(0.5, static_cast<double>(now - tIt->second) /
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
          const double s = 0.55 * lenFactor *
                           std::pow(kAssocRankDecay, static_cast<double>(idx)) *
                           ctxDecay;
          auto &cur = scores[wIt->second[idx]];
          if (s > cur) {
            cur = s;
          }
        }
      }
      if (cIt != assocChar_.end()) {
        for (size_t idx = 0; idx < cIt->second.size() && idx < limit; ++idx) {
          const double s = 0.45 * lenFactor *
                           std::pow(kAssocRankDecay, static_cast<double>(idx)) *
                           ctxDecay;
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

Candidates WordPairs::silentReorder(
    Candidates items,
    int activeExpected,
    bool validFullPinyin,
    const std::set<std::string> &pinnedWords,
    const std::string &recentContext,
    const std::string &lastWord) const {
  if (items.size() < 2 || (recentContext.empty() && lastWord.empty())) {
    return items;
  }
  const auto evidence = evidenceFor(recentContext, lastWord, 16);
  if (evidence.empty()) {
    return items;
  }
  const auto &hv = HanVariant::instance();
  const auto scoreOf = [&](const std::string &word, bool includePinned) -> double {
    if (includePinned && pinnedWords.count(word) > 0) {
      return kPinnedEvidence;
    }
    const auto direct = evidence.find(word);
    if (direct != evidence.end()) {
      return direct->second;
    }
    const std::string simp = hv.toSimplified(word);
    if (simp != word) {
      if (includePinned && pinnedWords.count(simp) > 0) {
        return kPinnedEvidence;
      }
      const auto hit = evidence.find(simp);
      if (hit != evidence.end()) {
        return hit->second;
      }
    }
    return 0.0;
  };

  // 1. 同拼写注释（同音词）组内静默调序：仅在非纠错且拼写一致的槽位内交换，不影响部分选字吃键数
  std::unordered_map<std::string, std::vector<size_t>> groups;
  std::vector<std::string> groupOrder;
  for (size_t i = 0; i < items.size(); ++i) {
    if (items[i].corrected || items[i].comment.empty()) {
      continue;
    }
    auto &vec = groups[items[i].comment];
    if (vec.empty()) {
      groupOrder.push_back(items[i].comment);
    }
    vec.push_back(i);
  }
  Candidates out = items;
  for (const std::string &key : groupOrder) {
    const auto &slots = groups[key];
    if (slots.size() < 2) {
      continue;
    }
    bool anyPositive = false;
    for (const size_t idx : slots) {
      if (scoreOf(items[idx].text, false) > 0.0) {
        anyPositive = true;
        break;
      }
    }
    if (!anyPositive) {
      continue;
    }
    std::vector<size_t> ordered = slots;
    std::stable_sort(ordered.begin(), ordered.end(),
                     [&](size_t left, size_t right) {
                       return scoreOf(items[left].text, true) >
                              scoreOf(items[right].text, true);
                     });
    for (size_t pos = 0; pos < slots.size(); ++pos) {
      out[slots[pos]] = items[ordered[pos]];
    }
  }

  // 2. 多音节整词（含简拼首字母，如「人工智能」后敲 fz -> 发展）首段同字数跨读音静默提权
  if (activeExpected >= 2) {
    size_t start = 0;
    while (start < out.size() &&
           (pinnedWords.count(out[start].text) > 0 ||
            pinnedWords.count(hv.toSimplified(out[start].text)) > 0)) {
      ++start;
    }
    const size_t limit = std::min(out.size(), start + kMaxWholeWordWindow);
    size_t end = start;
    while (end < limit && !out[end].corrected &&
           pureHanLenAny(out[end].text) == activeExpected) {
      ++end;
    }
    if (end - start >= 2) {
      const double minEvidence = validFullPinyin ? 0.22 : 0.12;
      const double leadScore = scoreOf(out[start].text, false);
      bool hasStronger = false;
      for (size_t idx = start + 1; idx < end; ++idx) {
        const double s = scoreOf(out[idx].text, false);
        if (s >= minEvidence && s > leadScore + kMinLeadMargin) {
          hasStronger = true;
          break;
        }
      }
      if (hasStronger) {
        std::vector<size_t> boosted;
        std::vector<size_t> rest;
        for (size_t idx = start; idx < end; ++idx) {
          if (scoreOf(out[idx].text, false) >= minEvidence) {
            boosted.push_back(idx);
          } else {
            rest.push_back(idx);
          }
        }
        std::stable_sort(boosted.begin(), boosted.end(),
                         [&](size_t left, size_t right) {
                           return scoreOf(out[left].text, false) >
                                  scoreOf(out[right].text, false);
                         });
        Candidates snapshot(out.begin() + static_cast<ptrdiff_t>(start),
                            out.begin() + static_cast<ptrdiff_t>(end));
        size_t cursor = start;
        for (const size_t idx : boosted) {
          out[cursor++] = snapshot[idx - start];
        }
        for (const size_t idx : rest) {
          out[cursor++] = snapshot[idx - start];
        }
      }
    }
  }
  return out;
}

}  // namespace zg
