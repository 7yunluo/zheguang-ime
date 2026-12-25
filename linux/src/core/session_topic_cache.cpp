// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/session_topic_cache.h"

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cmath>
#include <unordered_set>
#include <utility>

#include "core/han_variant.h"
#include "core/text.h"
#include "core/wordset.h"

namespace zg {
namespace {

int64_t steadyNowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

const std::unordered_set<std::string> &zhStopWords() {
  static const std::unordered_set<std::string> kStop = {
      "我们", "你们", "他们", "她们", "它们", "这个", "那个", "什么", "怎么",
      "为什么", "因为", "所以", "但是", "如果", "可以", "没有", "已经", "一下",
      "一个", "不是", "就是", "还是", "这样", "那样", "这里", "那里", "自己",
      "时候", "知道", "觉得", "应该", "可能", "现在", "然后", "而且", "或者",
      "虽然", "不过", "其实", "比较", "非常", "很多", "一些", "大家", "东西",
      "地方", "事情", "问题", "时间", "今天", "明天", "昨天", "刚才", "已经",
      "进行", "需要", "开始", "使用", "工作", "生活", "不会", "不能", "不要",
      "好的", "是的", "没有", "还有", "只是", "一样", "一直", "一起", "一点",
      "这么", "那么", "哪些", "哪里", "多少", "怎样", "如何", "是否", "或者",
  };
  return kStop;
}

const std::unordered_set<std::string> &enStopWords() {
  static const std::unordered_set<std::string> kStop = {
      "the",  "and",  "for",  "with", "this", "that", "from", "have", "are",
      "was",  "not",  "but",  "you",  "all",  "can",  "her",  "one",  "our",
      "out",  "his",  "has",  "had",  "its",  "who",  "get",  "got",  "let",
      "put",  "may",  "new",  "now",  "old",  "see",  "two",  "way",  "use",
      "will", "just", "like", "into", "over", "also", "back", "then", "than",
      "them", "they", "what", "when", "your", "more", "some", "very", "been",
      "were", "only", "make", "made", "well", "such", "here", "there",
  };
  return kStop;
}

std::string toLowerAscii(const std::string &s) {
  std::string out = s;
  for (char &c : out) {
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  }
  return out;
}

bool isPureAsciiWord(const std::string &s) {
  if (s.size() < 2 || s.size() > 40) return false;
  bool hasLetter = false;
  for (unsigned char c : s) {
    if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
      hasLetter = true;
    } else if ((c >= '0' && c <= '9') || c == '_' || c == '-' || c == '+' ||
               c == '#') {
      continue;
    } else {
      return false;
    }
  }
  return hasLetter;
}

bool isAllCommonHan(const std::string &s) {
  if (s.empty()) return false;
  const auto chars = utf8Split(s);
  if (chars.empty()) return false;
  for (const auto &ch : chars) {
    const uint32_t cp = utf8Codepoint(ch);
    if (cp < 0x4E00 || cp > 0x9FFF) return false;
  }
  return true;
}

std::string toSimp(const std::string &text) {
  if (text.empty()) return {};
  return HanVariant::instance().loaded()
             ? HanVariant::instance().toSimplified(text)
             : text;
}

bool isSentenceStopUtf8(const std::string &ch) {
  return ch == "。" || ch == "！" || ch == "？" || ch == "；" ||
         ch == "\n" || ch == "\r" || ch == "!" || ch == "?";
}

bool isOtpClipboardText(const std::string &text) {
  if (text.empty()) return false;
  const std::string lower = toLowerAscii(text);
  const bool hasCue =
      text.find("验证码") != std::string::npos ||
      text.find("校验码") != std::string::npos ||
      text.find("动态码") != std::string::npos ||
      text.find("动态密码") != std::string::npos ||
      text.find("安全码") != std::string::npos ||
      text.find("动态口令") != std::string::npos ||
      lower.find("verification code") != std::string::npos ||
      lower.find("verify code") != std::string::npos ||
      lower.find("security code") != std::string::npos ||
      lower.find("login code") != std::string::npos ||
      lower.find("passcode") != std::string::npos ||
      lower.find("one-time") != std::string::npos;
  if (!hasCue) return false;
  size_t i = 0;
  while (i < text.size()) {
    const unsigned char ch = static_cast<unsigned char>(text[i]);
    if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z')) {
      const size_t start = i;
      bool hasDigit = false;
      while (i < text.size()) {
        const unsigned char c = static_cast<unsigned char>(text[i]);
        if (c >= '0' && c <= '9') {
          hasDigit = true;
          ++i;
        } else if (c >= 'A' && c <= 'Z') {
          ++i;
        } else {
          break;
        }
      }
      const size_t len = i - start;
      const bool nextIsLower =
          i < text.size() && text[i] >= 'a' && text[i] <= 'z';
      const bool prevIsAlphaNum =
          start > 0 &&
          std::isalnum(static_cast<unsigned char>(text[start - 1])) != 0;
      if (hasDigit && len >= 4 && len <= 8 && !nextIsLower && !prevIsAlphaNum) {
        return true;
      }
    } else {
      ++i;
    }
  }
  return false;
}

}  // namespace

SessionTopicCache::SessionTopicCache(TopicBoostConfig cfg) : cfg_(cfg) {}

SessionTopicCache &SessionTopicCache::instance() {
  static SessionTopicCache cache;
  return cache;
}

int64_t SessionTopicCache::resolveNowMs(int64_t nowMs) {
  return nowMs > 0 ? nowMs : steadyNowMs();
}

void SessionTopicCache::reset() {
  std::lock_guard<std::mutex> lock(mutex_);
  entries_.clear();
}

void SessionTopicCache::onSentenceBoundary(int64_t nowMs) {
  const int64_t now = resolveNowMs(nowMs);
  std::lock_guard<std::mutex> lock(mutex_);
  for (auto it = entries_.begin(); it != entries_.end();) {
    it->second.strength *= cfg_.sentenceDecay;
    if (decayedStrengthLocked(it->second, now) < 0.05) {
      it = entries_.erase(it);
    } else {
      ++it;
    }
  }
}

double SessionTopicCache::idfWeightOf(const std::string &key, bool isAscii) {
  if (isAscii) {
    const std::string low = toLowerAscii(key);
    if (low.size() < 2 || enStopWords().count(low) > 0) return 0.0;
    // Tech tokens / mixed-case / acronyms get high distinctiveness.
    bool hasUpperOrDigit = false;
    for (char c : key) {
      if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '+' ||
          c == '#') {
        hasUpperOrDigit = true;
        break;
      }
    }
    return hasUpperOrDigit ? 1.25 : 0.95;
  }
  const size_t len = utf8Length(key);
  if (len < 2 || len > 8) return 0.0;
  if (zhStopWords().count(key) > 0) return 0.0;

  const auto &dict = WordSet::instance();
  if (!dict.loaded()) {
    // 词典未加载（单测环境）时按词长赋予合理 IDF 权重
    return len >= 3 ? 1.15 : 0.90;
  }
  const int w = dict.weightOf(key);
  if (w <= 0) {
    // OOV / 专名 / 人名 / 项目名
    return 1.35;
  }
  if (w >= 300000) {
    return 0.15;
  }
  if (w >= 80000) {
    return 0.35;
  }
  if (w >= 15000) {
    return 0.68;
  }
  if (w >= 2000) {
    return 0.95;
  }
  return 1.20;
}

double SessionTopicCache::decayedStrengthLocked(const Entry &e,
                                                int64_t now) const {
  if (e.strength <= 0.0) return 0.0;
  const int64_t dt = std::max<int64_t>(0, now - e.lastMs);
  if (e.fromClipboard && cfg_.clipboardTtlMs > 0 && dt > cfg_.clipboardTtlMs) {
    // 超过剪贴板窗口后继续以普通会话半衰期自然衰减，但失去剪贴板额外加成
    const double base =
        e.strength *
        std::pow(0.5, static_cast<double>(dt) /
                          static_cast<double>(std::max<int64_t>(1, cfg_.halfLifeMs)));
    return base * 0.5;
  }
  const double half = static_cast<double>(std::max<int64_t>(1, cfg_.halfLifeMs));
  double s = e.strength * std::pow(0.5, static_cast<double>(dt) / half);
  if (e.fromClipboard) {
    s *= 1.35;
  }
  return s;
}

void SessionTopicCache::addTokenLocked(const std::string &key,
                                       const std::string &display,
                                       double weight,
                                       bool fromClipboard,
                                       bool isAscii,
                                       int64_t now) {
  if (key.empty() || weight <= 0.0) return;
  const std::string mapKey = isAscii ? toLowerAscii(key) : key;
  const double idf = idfWeightOf(isAscii ? display : key, isAscii);
  if (idf <= 0.0) return;

  auto &entry = entries_[mapKey];
  const double existing =
      entry.lastMs > 0 ? decayedStrengthLocked(entry, now) : 0.0;
  entry.strength = std::min(6.0, existing + weight * idf);
  entry.lastMs = now;
  entry.fromClipboard = entry.fromClipboard || fromClipboard;
  entry.isAscii = isAscii;
  if (entry.display.empty() || !isAscii || display != mapKey) {
    entry.display = display;
  }
}

void SessionTopicCache::ingestTextLocked(const std::string &text,
                                         double baseWeight,
                                         bool fromClipboard,
                                         int64_t now) {
  if (text.empty()) return;
  const std::string simp = toSimp(text);
  const auto chars = utf8Split(simp);

  std::vector<std::string> hanRun;
  std::string asciiRun;

  const auto flushHan = [&]() {
    if (hanRun.size() < 2) {
      hanRun.clear();
      return;
    }
    const auto &dict = WordSet::instance();
    const bool dictLoaded = dict.loaded();
    if (hanRun.size() <= 8) {
      std::string whole;
      for (const auto &c : hanRun) whole += c;
      if (!dictLoaded || hanRun.size() <= 4 || dict.contains(whole)) {
        addTokenLocked(whole, whole, baseWeight, fromClipboard, false, now);
      }
    }
    // 对长汉字片段做贪心词典切词（含 2..4 字实体提取）
    if (hanRun.size() > 2) {
      size_t i = 0;
      while (i < hanRun.size()) {
        size_t matchedLen = 0;
        std::string matchedWord;
        const size_t maxL = std::min<size_t>(6, hanRun.size() - i);
        if (dictLoaded) {
          for (size_t l = maxL; l >= 2; --l) {
            std::string sub;
            for (size_t k = 0; k < l; ++k) sub += hanRun[i + k];
            if (dict.contains(sub)) {
              matchedLen = l;
              matchedWord = std::move(sub);
              break;
            }
          }
        }
        if (matchedLen >= 2) {
          addTokenLocked(matchedWord, matchedWord, baseWeight * 0.85,
                         fromClipboard, false, now);
          i += matchedLen;
        } else {
          // 词典未命中时保留连续 2-3 字可能的专名片段（仅限短串或剪贴板/编辑上下文）
          if (!dictLoaded && i + 2 <= hanRun.size() && hanRun.size() <= 12) {
            std::string sub = hanRun[i] + hanRun[i + 1];
            addTokenLocked(sub, sub, baseWeight * 0.65, fromClipboard, false, now);
            i += 2;
          } else {
            ++i;
          }
        }
      }
      // 独立扫描 4 字机构/地名/实体复合词（如「瑞金医院」「浦东机场」「北京大学」），
      // 无论词典是否加载或贪心切分如何对齐，均完整保留 4 字复合专名
      if (hanRun.size() >= 4) {
        static const std::unordered_set<std::string> kOrgSuffix2 = {
            "医院", "大学", "学院", "公司", "集团", "银行", "机场", "公园",
            "广场", "中心", "车站", "地铁", "大厦", "酒店", "小学", "中学",
            "官网", "系统", "平台", "社区", "花园", "科技", "网络", "软件",
        };
        for (size_t p = 2; p + 2 <= hanRun.size(); ++p) {
          const std::string suf2 = hanRun[p] + hanRun[p + 1];
          if (kOrgSuffix2.count(suf2) == 0) continue;
          const std::string pre2 = hanRun[p - 2] + hanRun[p - 1];
          if (zhStopWords().count(pre2) > 0) continue;
          const std::string compound4 = pre2 + suf2;
          addTokenLocked(compound4, compound4, baseWeight * 0.95,
                         fromClipboard, false, now);
        }
      }
    }
    hanRun.clear();
  };

  const auto flushAscii = [&]() {
    if (isPureAsciiWord(asciiRun)) {
      addTokenLocked(asciiRun, asciiRun, baseWeight, fromClipboard, true, now);
    }
    asciiRun.clear();
  };

  for (const auto &ch : chars) {
    const uint32_t cp = utf8Codepoint(ch);
    if (cp >= 0x4E00 && cp <= 0x9FFF) {
      flushAscii();
      hanRun.push_back(ch);
    } else if (ch.size() == 1 &&
               ((ch[0] >= 'a' && ch[0] <= 'z') ||
                (ch[0] >= 'A' && ch[0] <= 'Z') ||
                (ch[0] >= '0' && ch[0] <= '9') ||
                ch[0] == '_' || ch[0] == '+' || ch[0] == '#')) {
      flushHan();
      asciiRun.push_back(ch[0]);
    } else {
      flushHan();
      flushAscii();
      if (!fromClipboard && isSentenceStopUtf8(ch)) {
        // 遇到句末标点只温和衰减，绝不清空
        for (auto &kv : entries_) {
          kv.second.strength *= cfg_.sentenceDecay;
        }
      }
    }
  }
  flushHan();
  flushAscii();
  pruneLocked(now);
}

void SessionTopicCache::pruneLocked(int64_t now) {
  if (entries_.size() <= cfg_.maxEntries) return;
  std::vector<std::pair<double, std::string>> scored;
  scored.reserve(entries_.size());
  for (const auto &kv : entries_) {
    scored.emplace_back(decayedStrengthLocked(kv.second, now), kv.first);
  }
  std::sort(scored.begin(), scored.end(),
            [](const auto &a, const auto &b) { return a.first > b.first; });
  for (size_t i = cfg_.maxEntries; i < scored.size(); ++i) {
    entries_.erase(scored[i].second);
  }
}

void SessionTopicCache::recordCommitted(const std::string &text, int64_t nowMs) {
  const std::string cleaned = trim(text);
  if (cleaned.empty()) return;
  const int64_t now = resolveNowMs(nowMs);
  std::lock_guard<std::mutex> lock(mutex_);
  // 单标点句末触发温和衰减，不清空缓存
  if (utf8Length(cleaned) == 1 && isSentenceStopUtf8(cleaned)) {
    for (auto &kv : entries_) {
      kv.second.strength *= cfg_.sentenceDecay;
    }
    return;
  }
  ingestTextLocked(cleaned, 1.0, false, now);
}

void SessionTopicCache::seedFromEditor(const std::string &beforeText,
                                       const std::string &afterText,
                                       bool privateInput,
                                       int64_t nowMs) {
  if (privateInput) return;
  if (beforeText.empty() && afterText.empty()) return;
  const int64_t now = resolveNowMs(nowMs);
  std::lock_guard<std::mutex> lock(mutex_);
  if (!beforeText.empty()) {
    ingestTextLocked(beforeText, 0.75, false, now);
  }
  if (!afterText.empty()) {
    ingestTextLocked(afterText, 0.65, false, now);
  }
}

void SessionTopicCache::seedFromClipboard(const std::string &clipText,
                                          bool privateInput,
                                          int64_t nowMs) {
  if (privateInput || clipText.empty()) return;
  // 限制剪贴板扫描上限，按 UTF-8 字符边界截断（绝不截断多字节汉字）
  size_t limit = std::min<size_t>(clipText.size(), 1024);
  if (limit < clipText.size()) {
    while (limit > 0 &&
           (static_cast<unsigned char>(clipText[limit]) & 0xC0u) == 0x80u) {
      --limit;
    }
  }
  const std::string clipped = clipText.substr(0, limit);
  // 验证码允许剪贴板复制与跨设备云同步，但不注入打字话题缓存，避免污染联想与实体加权
  if (isOtpClipboardText(clipped)) return;
  const int64_t now = resolveNowMs(nowMs);
  std::lock_guard<std::mutex> lock(mutex_);
  ingestTextLocked(clipped, 1.25, true, now);
}

float SessionTopicCache::boostFor(const std::string &word, int64_t nowMs) const {
  if (word.empty()) return 0.0f;
  const int64_t now = resolveNowMs(nowMs);
  const bool ascii = isPureAsciiWord(word);
  const std::string key = ascii ? toLowerAscii(word) : toSimp(word);
  if (!ascii && !isAllCommonHan(key)) return 0.0f;

  std::lock_guard<std::mutex> lock(mutex_);
  const auto it = entries_.find(key);
  if (it == entries_.end()) return 0.0f;
  const double raw = decayedStrengthLocked(it->second, now);
  if (raw <= 0.05) return 0.0f;
  // 对数饱和压缩到 [0, cfg_.maxBoost]，避免高频重复过度压制上下文语义
  const double boost = std::log1p(raw) * 1.15;
  return static_cast<float>(std::clamp(boost, 0.0, static_cast<double>(cfg_.maxBoost)));
}

std::unordered_map<std::string, float> SessionTopicCache::boostMap(
    const std::vector<std::string> &candidates,
    int64_t nowMs) const {
  std::unordered_map<std::string, float> out;
  if (candidates.empty()) return out;
  const int64_t now = resolveNowMs(nowMs);
  for (const auto &cand : candidates) {
    const float b = boostFor(cand, now);
    if (b > 0.0f) {
      out[cand] = b;
    }
  }
  return out;
}

std::vector<std::string> SessionTopicCache::topEntities(size_t limit,
                                                        int64_t nowMs) const {
  if (limit == 0) return {};
  const int64_t now = resolveNowMs(nowMs);
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<std::pair<double, std::string>> ranked;
  ranked.reserve(entries_.size());
  for (const auto &kv : entries_) {
    const double s = decayedStrengthLocked(kv.second, now);
    if (s >= 0.15) {
      ranked.emplace_back(s, kv.second.display.empty() ? kv.first
                                                       : kv.second.display);
    }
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

size_t SessionTopicCache::size() const {
  std::lock_guard<std::mutex> lock(mutex_);
  return entries_.size();
}

}  // namespace zg
