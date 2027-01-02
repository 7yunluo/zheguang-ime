// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/contextual_regret.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <set>
#include <sstream>
#include <vector>

#include "core/fuzzy_rules.h"
#include "core/han_variant.h"
#include "core/syllable.h"
#include "core/text.h"
#include "core/utf8_path.h"
#include "core/wordset.h"

namespace zg {
namespace {

constexpr float kMaxComponent = 8.0f;
constexpr float kMinAliveSignal = 0.02f;
constexpr float kGlobalMixWeight = 0.55f;
constexpr double kSecondsPerDay = 86400.0;
constexpr size_t kFlushBatch = 6;
constexpr int64_t kFlushIntervalSec = 10;

int64_t wallNowSec() {
  return std::chrono::duration_cast<std::chrono::seconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

size_t editDistance(const std::string &a, const std::string &b) {
  const size_t n = a.size();
  const size_t m = b.size();
  if (n == 0) return m;
  if (m == 0) return n;
  std::vector<size_t> prev(m + 1), cur(m + 1);
  for (size_t j = 0; j <= m; ++j) prev[j] = j;
  for (size_t i = 1; i <= n; ++i) {
    cur[0] = i;
    for (size_t j = 1; j <= m; ++j) {
      const size_t cost = (a[i - 1] == b[j - 1]) ? 0 : 1;
      cur[j] = std::min({prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost});
    }
    prev.swap(cur);
  }
  return prev[m];
}

std::string formatFloat4(float v) {
  char buf[32];
  std::snprintf(buf, sizeof(buf), "%.4f", static_cast<double>(v));
  return std::string(buf);
}

bool hasAsciiDigit(const std::string &s) {
  for (char c : s) {
    if (c >= '0' && c <= '9') return true;
  }
  return false;
}

bool isPureHanWord(const std::vector<std::string> &chars) {
  if (chars.empty()) return false;
  for (const auto &ch : chars) {
    if (!isHan(utf8Codepoint(ch))) return false;
  }
  return true;
}

const std::set<std::string> &allFuzzyRuleIds() {
  static const std::set<std::string> kIds = [] {
    std::set<std::string> s;
    for (const auto &g : fuzzyGroups()) {
      s.insert(g.id);
    }
    s.insert("f_hu");
    s.insert("v_u");
    return s;
  }();
  return kIds;
}

struct FallbackCharReadingsStore {
  mutable std::mutex mutex;
  std::unordered_map<std::string, std::vector<std::string>> readings;
  bool loaded = false;
};

FallbackCharReadingsStore &fallbackCharReadingsStore() {
  static FallbackCharReadingsStore store;
  return store;
}

}  // namespace

ContextualRegret &ContextualRegret::instance() {
  static ContextualRegret inst;
  return inst;
}

int64_t ContextualRegret::resolveNowSec(int64_t nowSec) {
  return nowSec > 0 ? nowSec : wallNowSec();
}

std::string ContextualRegret::normalizeCtx2(const std::string &context) {
  const std::string trimmed = trim(context);
  if (trimmed.empty()) return {};
  const std::string simp = HanVariant::instance().loaded()
                               ? HanVariant::instance().toSimplified(trimmed)
                               : trimmed;
  const auto chars = utf8Split(simp);
  std::vector<std::string> hanTail;
  hanTail.reserve(2);
  for (size_t i = chars.size(); i > 0 && hanTail.size() < 2; --i) {
    const uint32_t cp = utf8Codepoint(chars[i - 1]);
    if (cp >= 0x4E00 && cp <= 0x9FFF) {
      hanTail.push_back(chars[i - 1]);
    } else {
      break;
    }
  }
  if (!hanTail.empty()) {
    std::string out;
    for (size_t i = hanTail.size(); i > 0; --i) out += hanTail[i - 1];
    return out;
  }
  // 兼容 Android extractCtx2：无汉字尾巴时保留末尾最多 12 个 ASCII 字母数字
  std::string asciiTail;
  for (size_t i = simp.size(); i > 0 && asciiTail.size() < 12; --i) {
    const char c = simp[i - 1];
    if (c >= 'A' && c <= 'Z') {
      asciiTail.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
      asciiTail.push_back(c);
    } else {
      break;
    }
  }
  std::reverse(asciiTail.begin(), asciiTail.end());
  return asciiTail;
}

std::string ContextualRegret::normalizeCode(const std::string &code) {
  std::string out;
  out.reserve(code.size());
  for (char c : code) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == ';') {
      out.push_back(c);
    }
  }
  return out;
}

std::string ContextualRegret::normalizeWord(const std::string &word) {
  const std::string cleaned = trim(word);
  if (cleaned.empty()) return {};
  return HanVariant::instance().loaded()
             ? HanVariant::instance().toSimplified(cleaned)
             : cleaned;
}

std::string ContextualRegret::makeKey(const std::string &ctx2,
                                      const std::string &code,
                                      const std::string &word) {
  std::string key;
  key.reserve(ctx2.size() + code.size() + word.size() + 2);
  key += ctx2;
  key.push_back('\x1f');
  key += code;
  key.push_back('\x1f');
  key += word;
  return key;
}

float ContextualRegret::decayFactor(int64_t lastSec, int64_t nowSec) {
  if (lastSec <= 0 || nowSec <= 0 || nowSec <= lastSec) return 1.0f;
  const int64_t age = nowSec - lastSec;
  if (age > kMaxAgeSec) return 0.0f;
  const double dtDays = static_cast<double>(age) / kSecondsPerDay;
  return static_cast<float>(std::pow(0.5, dtDays / kHalfLifeDays));
}

bool ContextualRegret::loadFallbackCharReadings(std::string_view tsvData) {
  if (tsvData.empty()) return false;
  std::unordered_map<std::string, std::vector<std::string>> parsed;
  parsed.reserve(12000);
  size_t pos = 0;
  const size_t n = tsvData.size();
  while (pos < n) {
    size_t end = tsvData.find('\n', pos);
    if (end == std::string_view::npos) end = n;
    std::string_view line = tsvData.substr(pos, end - pos);
    pos = end + 1;
    if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
    const size_t tab = line.find('\t');
    if (tab == std::string_view::npos || tab == 0 || tab + 1 >= line.size()) {
      continue;
    }
    const std::string ch(line.substr(0, tab));
    if (utf8Length(ch) != 1) continue;
    const std::string_view rhs = line.substr(tab + 1);
    auto &vec = parsed[ch];
    size_t start = 0;
    while (start < rhs.size()) {
      size_t comma = rhs.find(',', start);
      if (comma == std::string_view::npos) comma = rhs.size();
      const std::string syl =
          canonicalFullPinyin(asciiLetters(std::string(rhs.substr(start, comma - start))));
      if (!syl.empty() &&
          std::find(vec.begin(), vec.end(), syl) == vec.end()) {
        vec.push_back(syl);
      }
      start = comma + 1;
    }
    if (vec.empty()) parsed.erase(ch);
  }
  if (parsed.empty()) return false;
  auto &store = fallbackCharReadingsStore();
  std::lock_guard<std::mutex> lock(store.mutex);
  store.readings = std::move(parsed);
  store.loaded = true;
  return true;
}

bool ContextualRegret::hasFallbackCharReadings() {
  const auto &store = fallbackCharReadingsStore();
  std::lock_guard<std::mutex> lock(store.mutex);
  return store.loaded;
}

bool ContextualRegret::isPlausibleCodeForWord(const std::string &code,
                                              const std::string &word,
                                              const WordSet *wordSet) {
  const std::string normCode = normalizeCode(code);
  const std::string normWord = normalizeWord(word);
  if (normCode.empty() || normWord.empty()) return false;

  const auto chars = utf8Split(normWord);
  if (!isPureHanWord(chars)) {
    // 非纯汉字（英文/混输/测试占位词）只校验非空即可
    return true;
  }
  const size_t len = chars.size();
  // 基本长度护栏（无论词典是否加载都生效）：每字 1..6 键
  if (normCode.size() < len || normCode.size() > len * 6) {
    return false;
  }
  // 九键数字编码放行（已通过长度护栏）
  if (hasAsciiDigit(normCode)) {
    return true;
  }

  const WordSet *dict = (wordSet != nullptr) ? wordSet : &WordSet::instance();
  const bool useWordSet = (dict != nullptr && dict->loaded());

  std::vector<std::vector<std::string>> charReadings(len);
  if (useWordSet) {
    for (size_t i = 0; i < len; ++i) {
      charReadings[i] = dict->readingsOf(chars[i]);
      // 含生僻字/OOV 汉字时保守放行，避免误伤专名自造词（如「晢珖」）
      if (charReadings[i].empty()) {
        return true;
      }
    }
  } else {
    const auto &store = fallbackCharReadingsStore();
    std::lock_guard<std::mutex> lock(store.mutex);
    if (!store.loaded) {
      return true;
    }
    for (size_t i = 0; i < len; ++i) {
      const auto it = store.readings.find(chars[i]);
      if (it == store.readings.end() || it->second.empty()) {
        return true;
      }
      charReadings[i] = it->second;
    }
  }

  static const char *const kDoubleSchemas[3] = {
      "zheguang_flypy", "zheguang_ziranma", "zheguang_microsoft"};

  if (len == 1) {
    const auto &fuzzyIds = allFuzzyRuleIds();
    for (const auto &r : charReadings[0]) {
      if (r == normCode) return true;
      if (normCode.size() == 1 && !r.empty() && r[0] == normCode[0]) {
        return true;
      }
      if (normCode.size() >= 2 && r.size() >= 2 &&
          editDistance(r, normCode) <= 1) {
        return true;
      }
      for (const char *schema : kDoubleSchemas) {
        const std::string dp = encodeDoublePinyin(r, schema);
        if (dp.empty()) continue;
        if (dp == normCode) return true;
        if (normCode.size() == 1 && dp[0] == normCode[0]) return true;
        if (normCode.size() == 2 && dp.size() == 2 &&
            (dp[0] == normCode[0] || dp[1] == normCode[1])) {
          return true;
        }
      }
      // 兼容声母 + 韵母复合模糊音（如 zh_z + ang_an 下 zhang <-> zan、vh <-> zj）
      for (const auto &alt : fuzzyAlternativeReadings(r, fuzzyIds)) {
        if (alt == normCode) return true;
        for (const char *schema : kDoubleSchemas) {
          const std::string dp = encodeDoublePinyin(alt, schema);
          if (!dp.empty() && dp == normCode) return true;
        }
      }
    }
    return false;
  }

  // 多字词：(1) 纯首字母简拼（长度恰好等于字数）：每字首字母或双拼声母键必须命中
  if (normCode.size() == len) {
    bool fullAbbrevOk = true;
    for (size_t i = 0; i < len && fullAbbrevOk; ++i) {
      bool matched = false;
      for (const auto &r : charReadings[i]) {
        if (!r.empty() && r[0] == normCode[i]) {
          matched = true;
          break;
        }
      }
      if (!matched) fullAbbrevOk = false;
    }
    if (fullAbbrevOk) return true;
    for (const char *schema : kDoubleSchemas) {
      bool dpAbbrevOk = true;
      for (size_t i = 0; i < len && dpAbbrevOk; ++i) {
        bool matched = false;
        for (const auto &r : charReadings[i]) {
          const std::string dp = encodeDoublePinyin(r, schema);
          if (!dp.empty() && dp[0] == normCode[i]) {
            matched = true;
            break;
          }
        }
        if (!matched) dpAbbrevOk = false;
      }
      if (dpAbbrevOk) return true;
    }
    return false;
  }

  // (2) 双拼完整/残缺前缀匹配（允许 1..L/2 个模糊音或邻键差异，拒绝完全无关跨码如 anvl vs 上传）
  if (normCode.size() >= 2 * len - 1 && normCode.size() <= 2 * len + 1) {
    const size_t maxDpDist = std::max<size_t>(1, len / 2);
    for (const char *schema : kDoubleSchemas) {
      std::string bestDp;
      bestDp.reserve(len * 2);
      size_t sharedSyllables = 0;
      bool schemaOk = true;
      for (size_t i = 0; i < len; ++i) {
        const size_t pos = i * 2;
        const std::string target =
            pos < normCode.size()
                ? normCode.substr(pos, std::min<size_t>(2, normCode.size() - pos))
                : std::string();
        std::string bestPair;
        size_t bestScore = 100;
        for (const auto &r : charReadings[i]) {
          const std::string dp = encodeDoublePinyin(r, schema);
          if (dp.size() != 2) continue;
          const size_t d = editDistance(dp, target);
          if (bestPair.empty() || d < bestScore) {
            bestPair = dp;
            bestScore = d;
          }
        }
        if (bestPair.empty()) {
          schemaOk = false;
          break;
        }
        if (!target.empty() &&
            (bestPair == target ||
             (target.size() == 1 && bestPair[0] == target[0]) ||
             (target.size() == 2 &&
              (bestPair[0] == target[0] || bestPair[1] == target[1])))) {
          ++sharedSyllables;
        }
        bestDp += bestPair;
      }
      if (schemaOk && sharedSyllables > 0) {
        // 残缺末键（如 uih vs uihz）比较前缀，完整码比较全串
        const size_t cmpLen = std::min(bestDp.size(), normCode.size());
        const size_t dist =
            (normCode.size() == 2 * len - 1)
                ? editDistance(bestDp.substr(0, cmpLen), normCode)
                : editDistance(bestDp, normCode);
        if (dist <= maxDpDist) return true;
      }
    }
  }

  // (3) 全拼 / 混合简拼 / 纠错匹配：构造最贴近 normCode 的读音串并检查编辑距离
  if (normCode.find(';') == std::string::npos) {
    // 对多音字字数 <= 6 直接逐字贪心匹配前缀，避免组合爆炸
    size_t cursor = 0;
    std::string bestFull;
    bestFull.reserve(len * 4);
    size_t matchedStarts = 0;
    for (size_t i = 0; i < len; ++i) {
      std::string pick = charReadings[i].front();
      size_t bestLocal = 100;
      size_t advance = pick.size();
      for (const auto &r : charReadings[i]) {
        if (cursor < normCode.size()) {
          const size_t take = std::min(r.size(), normCode.size() - cursor);
          const std::string slice = normCode.substr(cursor, take);
          const size_t d = editDistance(r, slice);
          if (d < bestLocal) {
            bestLocal = d;
            pick = r;
            advance = take;
          }
          // 简拼单字母匹配
          if (!r.empty() && normCode[cursor] == r[0] &&
              normCode.size() < len * 3) {
            if (bestLocal > 1) {
              bestLocal = 1;
              pick = r.substr(0, 1);
              advance = 1;
            }
          }
        }
      }
      if (cursor < normCode.size() && !pick.empty() &&
          normCode[cursor] == pick[0]) {
        ++matchedStarts;
      }
      bestFull += pick;
      cursor = std::min(normCode.size(), cursor + advance);
    }
    const size_t fullDist = editDistance(bestFull, normCode);
    const size_t maxFullDist = std::max<size_t>(2, normCode.size() / 3);
    if (matchedStarts > 0 && fullDist <= maxFullDist) {
      return true;
    }
  }

  return false;
}

void ContextualRegret::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  path_.clear();
  entries_.clear();
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushSec_ = 0;
}

void ContextualRegret::clear() {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!entries_.empty()) {
    entries_.clear();
    dirty_ = true;
    ++pendingWrites_;
  }
}

bool ContextualRegret::removeWord(const std::string &word) {
  const std::string norm = normalizeWord(word);
  if (norm.empty()) return false;
  const std::string trimmed = trim(word);
  std::lock_guard<std::mutex> lock(mutex_);
  bool removed = false;
  for (auto it = entries_.begin(); it != entries_.end();) {
    if (it->second.word == norm || it->second.word == trimmed) {
      it = entries_.erase(it);
      removed = true;
    } else {
      ++it;
    }
  }
  if (removed) {
    dirty_ = true;
    ++pendingWrites_;
  }
  return removed;
}

void ContextualRegret::parseFromText(const std::string &text,
                                     int64_t nowSec,
                                     const WordSet *wordSet) {
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  entries_.clear();
  dirty_ = false;
  pendingWrites_ = 0;
  lastFlushSec_ = now;
  if (text.empty()) return;

  std::istringstream iss(text);
  std::string line;
  while (std::getline(iss, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#') continue;
    const auto fields = splitKeepEmpty(line, '\t');
    if (fields.size() < 6) continue;
    const std::string ctx2 = normalizeCtx2(fields[0]);
    const std::string code = normalizeCode(fields[1]);
    const std::string word = normalizeWord(fields[2]);
    if (code.empty() || word.empty()) continue;
    if (!isPlausibleCodeForWord(code, word, wordSet)) continue;
    const float regret = std::strtof(fields[3].c_str(), nullptr);
    const float boost = std::strtof(fields[4].c_str(), nullptr);
    const int64_t lastSec = std::strtoll(fields[5].c_str(), nullptr, 10);
    if (!std::isfinite(regret) || !std::isfinite(boost) || lastSec <= 0) {
      continue;
    }
    const float df = decayFactor(lastSec, now);
    if (df <= 0.0f) continue;
    if (regret * df < kMinAliveSignal && boost * df < kMinAliveSignal) {
      continue;
    }
    RegretEntry e;
    e.ctx2 = ctx2;
    e.code = code;
    e.word = word;
    e.regret = std::clamp(regret, 0.0f, kMaxComponent);
    e.boost = std::clamp(boost, 0.0f, kMaxComponent);
    e.lastSec = lastSec;
    entries_[makeKey(ctx2, code, word)] = std::move(e);
  }
  pruneLocked(now);
}

void ContextualRegret::load(const std::string &path) {
  {
    std::lock_guard<std::mutex> lock(mutex_);
    path_ = path;
  }
  if (path.empty()) {
    parseFromText({}, 0, nullptr);
    return;
  }
  const std::string text = readTextFile(path);
  parseFromText(text, 0, nullptr);
}

std::string ContextualRegret::toText(int64_t nowSec) const {
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<const RegretEntry *> rows;
  rows.reserve(entries_.size());
  for (const auto &kv : entries_) rows.push_back(&kv.second);
  std::sort(rows.begin(), rows.end(), [](const RegretEntry *a, const RegretEntry *b) {
    if (a->lastSec != b->lastSec) return a->lastSec > b->lastSec;
    if (a->code != b->code) return a->code < b->code;
    return a->word < b->word;
  });
  std::ostringstream oss;
  for (const RegretEntry *e : rows) {
    const float df = decayFactor(e->lastSec, now);
    if (df <= 0.0f) continue;
    const float r = e->regret * df;
    const float b = e->boost * df;
    if (r < kMinAliveSignal && b < kMinAliveSignal) continue;
    oss << e->ctx2 << '\t' << e->code << '\t' << e->word << '\t'
        << formatFloat4(r) << '\t' << formatFloat4(b) << '\t'
        << (now > 0 ? now : e->lastSec) << '\n';
  }
  return oss.str();
}

bool ContextualRegret::flush(bool force) {
  std::string targetPath;
  std::string payload;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!dirty_ || path_.empty()) return false;
    const int64_t now = wallNowSec();
    if (!force && pendingWrites_ < kFlushBatch &&
        (now - lastFlushSec_) < kFlushIntervalSec) {
      return false;
    }
    pruneLocked(now);
    targetPath = path_;
    std::vector<const RegretEntry *> rows;
    rows.reserve(entries_.size());
    for (const auto &kv : entries_) rows.push_back(&kv.second);
    std::sort(rows.begin(), rows.end(), [](const RegretEntry *a, const RegretEntry *b) {
      if (a->lastSec != b->lastSec) return a->lastSec > b->lastSec;
      if (a->code != b->code) return a->code < b->code;
      return a->word < b->word;
    });
    std::ostringstream oss;
    oss << "# ctx2\tcode\tword\tregret\tboost\tlast_sec\n";
    for (const RegretEntry *e : rows) {
      const float df = decayFactor(e->lastSec, now);
      if (df <= 0.0f) continue;
      const float r = e->regret * df;
      const float b = e->boost * df;
      if (r < kMinAliveSignal && b < kMinAliveSignal) continue;
      oss << e->ctx2 << '\t' << e->code << '\t' << e->word << '\t'
          << formatFloat4(r) << '\t' << formatFloat4(b) << '\t' << now << '\n';
    }
    payload = oss.str();
    dirty_ = false;
    pendingWrites_ = 0;
    lastFlushSec_ = now;
  }

  namespace fs = std::filesystem;
  std::error_code ec;
  const fs::path dst = utf8Path(targetPath);
  if (!dst.parent_path().empty()) {
    fs::create_directories(dst.parent_path(), ec);
  }
  const fs::path tmp = utf8Path(targetPath + ".tmp");
  {
    std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    out.write(payload.data(), static_cast<std::streamsize>(payload.size()));
    out.flush();
    if (!out) return false;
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

void ContextualRegret::applyDeltaLocked(const std::string &ctx2,
                                        const std::string &code,
                                        const std::string &word,
                                        float addRegret,
                                        float addBoost,
                                        float decayBoostFactor,
                                        bool clearRegret,
                                        int64_t nowSec) {
  if (code.empty() || word.empty()) return;
  const std::string key = makeKey(ctx2, code, word);
  auto it = entries_.find(key);
  if (it == entries_.end()) {
    const float r = clearRegret ? 0.0f : std::clamp(addRegret, 0.0f, kMaxComponent);
    const float b = std::clamp(addBoost, 0.0f, kMaxComponent);
    if (r >= kMinAliveSignal || b >= kMinAliveSignal) {
      entries_.emplace(key, RegretEntry{ctx2, code, word, r, b, nowSec});
      dirty_ = true;
      ++pendingWrites_;
    }
    return;
  }
  auto &e = it->second;
  const float df = decayFactor(e.lastSec, nowSec);
  const float nextRegret =
      clearRegret ? 0.0f : std::clamp(e.regret * df + addRegret, 0.0f, kMaxComponent);
  const float nextBoost =
      std::clamp(e.boost * df * decayBoostFactor + addBoost, 0.0f, kMaxComponent);
  if (nextRegret < kMinAliveSignal && nextBoost < kMinAliveSignal) {
    entries_.erase(it);
  } else {
    e.regret = nextRegret;
    e.boost = nextBoost;
    e.lastSec = nowSec;
  }
  dirty_ = true;
  ++pendingWrites_;
}

void ContextualRegret::pruneLocked(int64_t nowSec) {
  if (entries_.size() <= kMaxEntries) return;
  std::vector<std::pair<float, std::string>> ranked;
  ranked.reserve(entries_.size());
  for (const auto &kv : entries_) {
    const float df = decayFactor(kv.second.lastSec, nowSec);
    const float mag = (kv.second.regret + kv.second.boost) * df;
    ranked.emplace_back(mag, kv.first);
  }
  std::sort(ranked.begin(), ranked.end(),
            [](const auto &a, const auto &b) { return a.first > b.first; });
  for (size_t i = kMaxEntries; i < ranked.size(); ++i) {
    entries_.erase(ranked[i].second);
  }
}

void ContextualRegret::recordBackspaceReplace(const std::string &context,
                                              const std::string &code,
                                              const std::string &wrong,
                                              const std::string &right,
                                              int64_t nowSec,
                                              const WordSet *wordSet) {
  const std::string c = normalizeCode(code);
  const std::string w = normalizeWord(wrong);
  const std::string r = normalizeWord(right);
  if (c.empty() || w.empty() || r.empty() || w == r) return;
  if (!isPlausibleCodeForWord(c, w, wordSet) ||
      !isPlausibleCodeForWord(c, r, wordSet)) {
    return;
  }
  const std::string ctx2 = normalizeCtx2(context);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  if (!ctx2.empty()) {
    applyDeltaLocked(ctx2, c, w, kBackspaceRegret, 0.0f, 0.25f, false, now);
    applyDeltaLocked(ctx2, c, r, 0.0f, kBackspaceBoost, 1.0f, true, now);
  }
  // 全局编码级混淆记录：即便上下文略变也能立即免疫，同时保留局部上下文更高权重
  applyDeltaLocked("", c, w, kGlobalBackspaceRegret, 0.0f, 0.5f, false, now);
  applyDeltaLocked("", c, r, 0.0f, kGlobalBackspaceBoost, 1.0f, true, now);
  pruneLocked(now);
}

void ContextualRegret::recordSkipTop1(const std::string &context,
                                      const std::string &code,
                                      const std::string &skippedTop1,
                                      const std::string &chosen,
                                      int64_t nowSec,
                                      const WordSet *wordSet) {
  const std::string c = normalizeCode(code);
  const std::string s = normalizeWord(skippedTop1);
  const std::string ch = normalizeWord(chosen);
  if (c.empty() || s.empty() || ch.empty() || s == ch) return;
  const std::string ctx2 = normalizeCtx2(context);
  // 跳过首选仅作温和的上下文消歧微调，绝不写空上下文/全局记录，避免单次选 #2 导致跨周全局首位劫持
  if (ctx2.empty()) return;
  if (!isPlausibleCodeForWord(c, s, wordSet) ||
      !isPlausibleCodeForWord(c, ch, wordSet)) {
    return;
  }
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  applyDeltaLocked(ctx2, c, s, kSkipRegret, 0.0f, 0.85f, false, now);
  applyDeltaLocked(ctx2, c, ch, 0.0f, kSkipBoost, 1.0f, true, now);
  pruneLocked(now);
}

void ContextualRegret::recordIntentionalPick(const std::string &context,
                                             const std::string &code,
                                             const std::string &word,
                                             int64_t nowSec) {
  const std::string c = normalizeCode(code);
  const std::string w = normalizeWord(word);
  if (c.empty() || w.empty()) return;
  const std::string ctx2 = normalizeCtx2(context);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  auto clearRegret = [&](const std::string &kCtx) {
    auto it = entries_.find(makeKey(kCtx, c, w));
    if (it == entries_.end()) return;
    const float df = decayFactor(it->second.lastSec, now);
    it->second.regret = 0.0f;
    it->second.boost = std::clamp(it->second.boost * df, 0.0f, kMaxComponent);
    it->second.lastSec = now;
    if (it->second.boost < kMinAliveSignal) {
      entries_.erase(it);
    }
    dirty_ = true;
    ++pendingWrites_;
  };
  if (!ctx2.empty()) clearRegret(ctx2);
  clearRegret("");
}

float ContextualRegret::netDelta(const std::string &context,
                                 const std::string &code,
                                 const std::string &word,
                                 int64_t nowSec) const {
  const std::string c = normalizeCode(code);
  const std::string w = normalizeWord(word);
  if (c.empty() || w.empty()) return 0.0f;
  const std::string ctx2 = normalizeCtx2(context);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);

  auto queryKey = [&](const std::string &kCtx) -> float {
    const auto it = entries_.find(makeKey(kCtx, c, w));
    if (it == entries_.end()) return 0.0f;
    const float df = decayFactor(it->second.lastSec, now);
    if (df <= 0.0f) return 0.0f;
    return (it->second.boost - it->second.regret) * df;
  };

  float delta = 0.0f;
  if (!ctx2.empty()) {
    const float ctxDelta = queryKey(ctx2);
    const float globalDelta = queryKey("");
    delta = ctxDelta + kGlobalMixWeight * globalDelta;
  } else {
    delta = queryKey("");
  }
  return std::clamp(delta, -kMaxNetDelta, kMaxNetDelta);
}

std::unordered_map<std::string, float> ContextualRegret::buildExtraBoosts(
    const std::string &context,
    const std::string &code,
    const std::vector<std::string> &candidates,
    int64_t nowSec) const {
  std::unordered_map<std::string, float> out;
  if (candidates.empty()) return out;
  const std::string c = normalizeCode(code);
  if (c.empty()) return out;
  const std::string ctx2 = normalizeCtx2(context);
  const int64_t now = resolveNowSec(nowSec);
  std::lock_guard<std::mutex> lock(mutex_);
  if (entries_.empty()) return out;

  auto queryKey = [&](const std::string &kCtx, const std::string &w) -> float {
    const auto it = entries_.find(makeKey(kCtx, c, w));
    if (it == entries_.end()) return 0.0f;
    const float df = decayFactor(it->second.lastSec, now);
    if (df <= 0.0f) return 0.0f;
    return (it->second.boost - it->second.regret) * df;
  };

  for (const auto &cand : candidates) {
    const std::string w = normalizeWord(cand);
    if (w.empty()) continue;
    const float localDelta = ctx2.empty() ? 0.0f : queryKey(ctx2, w);
    const float globalRaw = queryKey("", w);
    const float total = std::clamp(
        ctx2.empty() ? globalRaw : (localDelta + kGlobalMixWeight * globalRaw),
        -kMaxNetDelta, kMaxNetDelta);
    if (std::fabs(total) > 1e-4f) {
      out[cand] = total;
    }
  }
  return out;
}

std::vector<std::string> ContextualRegret::rerank(
    const std::string &context,
    const std::string &code,
    const std::vector<std::string> &candidates,
    int64_t nowSec,
    const std::function<bool(const std::string &)> &eligibleForReorder,
    const std::function<bool(const std::string &, const std::string &, double)>
        &canSwapTop1) const {
  if (candidates.size() < 2) return candidates;
  const std::string &topWord = candidates.front();
  if (eligibleForReorder && !eligibleForReorder(topWord)) return candidates;
  const auto boosts = buildExtraBoosts(context, code, candidates, nowSec);
  if (boosts.empty()) return candidates;

  std::vector<size_t> eligibleIndices;
  eligibleIndices.reserve(candidates.size());
  for (size_t i = 0; i < candidates.size(); ++i) {
    if (!eligibleForReorder || eligibleForReorder(candidates[i])) {
      eligibleIndices.push_back(i);
    }
  }
  if (eligibleIndices.size() < 2) return candidates;

  auto boostOf = [&](const std::string &w) -> double {
    const auto it = boosts.find(w);
    return it == boosts.end() ? 0.0 : static_cast<double>(it->second);
  };
  const double topDelta = boostOf(topWord);
  struct Item {
    std::string word;
    double score;
    size_t origIdx;
  };
  std::vector<Item> scored;
  scored.reserve(eligibleIndices.size());
  for (size_t idx : eligibleIndices) {
    const std::string &w = candidates[idx];
    scored.push_back(
        Item{w, -0.45 * static_cast<double>(idx) + boostOf(w), idx});
  }
  std::vector<Item> sorted = scored;
  std::stable_sort(sorted.begin(), sorted.end(), [](const Item &a, const Item &b) {
    if (std::fabs(a.score - b.score) > 1e-12) return a.score > b.score;
    return a.origIdx < b.origIdx;
  });

  std::vector<Item> finalOrder = sorted;
  if (canSwapTop1 && sorted.front().word != topWord) {
    const Item &topItem = scored.front();
    size_t winnerIdx = sorted.size();
    for (size_t i = 0; i < sorted.size(); ++i) {
      const auto &item = sorted[i];
      if (item.word == topWord ||
          (item.score > topItem.score &&
           canSwapTop1(topWord, item.word, boostOf(item.word) - topDelta))) {
        winnerIdx = i;
        break;
      }
    }
    const Item winner = (winnerIdx < sorted.size()) ? sorted[winnerIdx] : topItem;
    if (winner.origIdx != sorted.front().origIdx) {
      finalOrder.clear();
      finalOrder.reserve(sorted.size());
      finalOrder.push_back(winner);
      for (const auto &item : sorted) {
        if (item.origIdx != winner.origIdx) finalOrder.push_back(item);
      }
    }
  }

  std::vector<std::string> out = candidates;
  for (size_t pos = 0; pos < eligibleIndices.size(); ++pos) {
    out[eligibleIndices[pos]] = finalOrder[pos].word;
  }
  return out;
}

size_t ContextualRegret::size() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return entries_.size();
}

bool ContextualRegret::empty() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return entries_.empty();
}

}  // namespace zg
