// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "shape.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <unordered_map>
#include <utility>

#include "core/han_variant.h"
#include "core/text.h"
#include "core/wordset.h"

namespace zg {
namespace {

// 汉字基本区，长度裁剪只把这一段算作汉字。
constexpr uint32_t kCjkMin = 0x4E00;
constexpr uint32_t kCjkMax = 0x9FFF;
// 汉字扩展区 A。
constexpr uint32_t kExtAMin = 0x3400;
constexpr uint32_t kExtAMax = 0x4DBF;
// 汉字扩展区 B 及以后，都在 BMP 之外。
constexpr uint32_t kExtBMin = 0x20000;
constexpr uint32_t kExtBMax = 0x3FFFF;

// 表情判据用到的码点。
constexpr uint32_t kVariationSelector = 0xFE0F;
constexpr uint32_t kZeroWidthJoiner = 0x200D;
constexpr uint32_t kKeycap = 0x20E3;
constexpr uint32_t kTagMin = 0xE0020;
constexpr uint32_t kTagMax = 0xE007F;

/** 生僻判断用的汉字区间：基本区、扩展区 A、扩展区 B 及以后。 */
bool isHanWide(uint32_t codepoint) {
  return (codepoint >= kCjkMin && codepoint <= kCjkMax) ||
         (codepoint >= kExtAMin && codepoint <= kExtAMax) ||
         (codepoint >= kExtBMin && codepoint <= kExtBMax);
}

/** 用户词命中，按词面精确比对；简体归一由调用方在外层做。 */
bool isUserWord(const std::string &word, const std::set<std::string> &userWords) {
  return !userWords.empty() && userWords.count(word) > 0;
}

/** 候选里每个汉字都在常用字表里；非汉字不参与判断，空词算常用。 */
bool isCommonWord(const std::string &word, const std::set<std::string> &common) {
  if (word.empty()) {
    return true;
  }
  for (const auto &ch : utf8Split(word)) {
    const uint32_t codepoint = utf8Codepoint(ch);
    if (!isHanWide(codepoint)) {
      continue;
    }
    // 常用字表只有 BMP 的字，扩展区汉字一律当生僻
    if (codepoint > kCjkMax || common.count(ch) == 0) {
      return false;
    }
  }
  return true;
}

}  // namespace

bool candidateFitsLength(const std::string &text, int expectedSyllables) {
  if (expectedSyllables <= 0 || text.empty()) {
    return true;
  }
  int han = 0;
  for (const auto &ch : utf8Split(text)) {
    const uint32_t codepoint = utf8Codepoint(ch);
    if (codepoint >= kCjkMin && codepoint <= kCjkMax) {
      ++han;
    } else {
      // 标点、字母、emoji、扩展区汉字都不参与裁剪
      return true;
    }
  }
  return han <= expectedSyllables;
}

Candidates shapeByLength(Candidates items, int expectedSyllables) {
  if (expectedSyllables <= 0) {
    return items;
  }
  std::vector<size_t> inside;
  std::vector<size_t> over;
  inside.reserve(items.size());
  for (size_t i = 0; i < items.size(); ++i) {
    if (candidateFitsLength(items[i].text, expectedSyllables)) {
      inside.push_back(i);
    } else {
      over.push_back(i);
    }
  }
  // 不超长的太少说明裁剪不可信，原样返回
  if (static_cast<int>(inside.size()) < kMinShaped) {
    return items;
  }
  inside.insert(inside.end(), over.begin(), over.end());
  Candidates result;
  result.reserve(items.size());
  for (const size_t index : inside) {
    result.push_back(std::move(items[index]));
  }
  return result;
}

int shapedCount(const Candidates &items, int expectedSyllables) {
  if (expectedSyllables <= 0) {
    return static_cast<int>(items.size());
  }
  int count = 0;
  for (const auto &item : items) {
    if (candidateFitsLength(item.text, expectedSyllables)) {
      ++count;
    }
  }
  return count;
}

bool isEmoji(const std::string &text) {
  if (text.empty()) {
    return false;
  }
  const auto chars = utf8Split(text);
  // 第一趟只看汉字、变体选择符与键帽：有汉字一定不是表情
  bool hasVariation = false;
  bool hasKeycap = false;
  for (const auto &ch : chars) {
    const uint32_t codepoint = utf8Codepoint(ch);
    if (codepoint >= kCjkMin && codepoint <= kCjkMax) {
      return false;
    }
    if (codepoint == kVariationSelector) {
      hasVariation = true;
    } else if (codepoint == kKeycap) {
      hasKeycap = true;
    }
  }
  // 带变体选择符的一定是表情写法
  if (hasVariation) {
    return true;
  }
  bool sawEmoji = false;
  for (const auto &ch : chars) {
    const uint32_t codepoint = utf8Codepoint(ch);
    if (codepoint == kZeroWidthJoiner || codepoint == kKeycap) {
      continue;
    }
    if (codepoint >= kTagMin && codepoint <= kTagMax) {
      continue;
    }
    if ((codepoint >= 0x1F000 && codepoint <= 0x1FAFF) ||
        (codepoint >= 0x2190 && codepoint <= 0x2BFF)) {
      sawEmoji = true;
      continue;
    }
    // © ® ‼ ⁉ ™ ℹ 〰 〽 ㊗ ㊙
    if (codepoint == 0x00A9 || codepoint == 0x00AE || codepoint == 0x203C ||
        codepoint == 0x2049 || codepoint == 0x2122 || codepoint == 0x2139 ||
        codepoint == 0x3030 || codepoint == 0x303D || codepoint == 0x3297 ||
        codepoint == 0x3299) {
      sawEmoji = true;
      continue;
    }
    // 键帽里的基数符号（1️⃣ 的 1、#️⃣ 的 #）
    if (hasKeycap && ((codepoint >= 0x30 && codepoint <= 0x39) || codepoint == 0x23 ||
                      codepoint == 0x2A)) {
      continue;
    }
    return false;
  }
  return sawEmoji;
}

EmojiSplit splitEmoji(const Candidates &items) {
  EmojiSplit result;
  result.words.reserve(items.size());
  for (const auto &item : items) {
    if (!isEmoji(item.text)) {
      result.words.push_back(item);
      continue;
    }
    // 表情永远跟在它那个词后面；前面没有词就丢掉
    if (result.words.empty()) {
      continue;
    }
    result.emojiByWord.emplace(result.words.back().text, item);
  }
  return result;
}

Candidates attachEmoji(Candidates items, const std::map<std::string, Candidate> &emojiByWord) {
  if (emojiByWord.empty()) {
    return items;
  }
  Candidates result;
  result.reserve(items.size() + 1);
  bool attached = false;
  for (auto &item : items) {
    const std::string text = item.text;
    result.push_back(std::move(item));
    if (attached) {
      continue;
    }
    const auto found = emojiByWord.find(text);
    if (found == emojiByWord.end()) {
      continue;
    }
    result.push_back(found->second);
    attached = true;
  }
  return result;
}

Candidates partitionRare(Candidates items, const std::set<std::string> &commonChars,
                         const std::set<std::string> &userWords) {
  if (commonChars.empty() || items.size() < 2) {
    return items;
  }
  std::vector<size_t> commonIndex;
  std::vector<size_t> rareIndex;
  commonIndex.reserve(items.size());
  for (size_t i = 0; i < items.size(); ++i) {
    const std::string &text = items[i].text;
    if (isUserWord(text, userWords) || isCommonWord(text, commonChars)) {
      commonIndex.push_back(i);
    } else {
      rareIndex.push_back(i);
    }
  }
  if (rareIndex.empty()) {
    return items;
  }
  commonIndex.insert(commonIndex.end(), rareIndex.begin(), rareIndex.end());
  Candidates result;
  result.reserve(items.size());
  for (const size_t index : commonIndex) {
    result.push_back(std::move(items[index]));
  }
  return result;
}

double permanentLearnedBoost(int count) {
  const double times = static_cast<double>(std::max(1, count));
  return kLearnedBoostMax * times / (times + kLearnedBoostPivot);
}

Candidates rankWithLearnedBoost(Candidates items,
                                const std::vector<LearnedCandidate> &learned) {
  if (learned.empty()) {
    return items;
  }
  struct LearnedInfo {
    std::string word;
    int count = 0;
    int64_t recentAt = 0;
    double score = 0.0;
    size_t order = 0;
  };
  const auto effectiveScore = [](int count, double score) -> double {
    return score > 0.0 ? score
                       : std::log1p(static_cast<double>(std::max(0, count)));
  };
  std::unordered_map<std::string, size_t> posByWord;
  posByWord.reserve(learned.size());
  std::vector<LearnedInfo> uniqueLearned;
  uniqueLearned.reserve(learned.size());
  for (size_t i = 0; i < learned.size(); ++i) {
    const auto &entry = learned[i];
    if (entry.word.empty()) continue;
    const double eff = effectiveScore(entry.count, entry.score);
    auto [it, inserted] = posByWord.emplace(entry.word, uniqueLearned.size());
    if (inserted) {
      uniqueLearned.push_back(
          LearnedInfo{entry.word, entry.count, entry.recentAt, eff, i});
    } else {
      if (entry.count > uniqueLearned[it->second].count) {
        uniqueLearned[it->second].count = entry.count;
      }
      if (entry.recentAt > uniqueLearned[it->second].recentAt) {
        uniqueLearned[it->second].recentAt = entry.recentAt;
      }
      if (eff > uniqueLearned[it->second].score) {
        uniqueLearned[it->second].score = eff;
      }
    }
  }
  if (uniqueLearned.empty()) {
    return items;
  }
  std::stable_sort(uniqueLearned.begin(), uniqueLearned.end(),
                   [](const LearnedInfo &a, const LearnedInfo &b) {
                     if ((a.recentAt > 0) != (b.recentAt > 0)) {
                       return a.recentAt > 0;
                     }
                     if (a.recentAt != b.recentAt) {
                       return a.recentAt > b.recentAt;
                     }
                     if (std::fabs(a.score - b.score) > 1e-9) {
                       return a.score > b.score;
                     }
                     if (a.count != b.count) {
                       return a.count > b.count;
                     }
                     return a.order < b.order;
                   });
  if (items.empty()) {
    Candidates result;
    result.reserve(uniqueLearned.size());
    for (const auto &entry : uniqueLearned) {
      result.push_back(Candidate{entry.word, std::string(), -1, false});
    }
    return result;
  }

  std::unordered_map<std::string, size_t> itemIndexByWord;
  itemIndexByWord.reserve(items.size());
  for (size_t i = 0; i < items.size(); ++i) {
    itemIndexByWord.emplace(items[i].text, i);
  }

  // 平滑效用排序：当系统词典已加载且学习词属于词典既有词时，
  // 防止 1 次偶发误点（count==1 且无近期加权/高分）劫持系统第 1 位（平滑安放到第 2 位）；
  // 词典外新词（OOV，如 晢珖）或累计 >= 2 次、有近期点击/显式高分的词照常竞争第 1 位。
  auto canLeadTopSlot = [&](const LearnedInfo &entry) -> bool {
    const auto found = itemIndexByWord.find(entry.word);
    if (found == itemIndexByWord.end() || found->second == 0) {
      return true;
    }
    if (entry.count >= 2 || entry.recentAt > 0 || entry.score >= 1.05) {
      return true;
    }
    const auto &dict = WordSet::instance();
    if (!dict.loaded()) {
      return true;
    }
    const std::string simp =
        HanVariant::instance().loaded()
            ? HanVariant::instance().toSimplified(entry.word)
            : entry.word;
    return !dict.contains(simp);
  };

  std::vector<LearnedInfo> leadLearned;
  std::vector<LearnedInfo> softLearned;
  for (auto &entry : uniqueLearned) {
    if (canLeadTopSlot(entry)) {
      leadLearned.push_back(std::move(entry));
    } else {
      softLearned.push_back(std::move(entry));
    }
  }

  Candidates result;
  result.reserve(items.size() + leadLearned.size() + softLearned.size());
  std::vector<bool> taken(items.size(), false);
  std::set<std::string> seen;

  auto appendLearned = [&](const LearnedInfo &entry) {
    if (!seen.insert(entry.word).second) {
      return;
    }
    const auto found = itemIndexByWord.find(entry.word);
    if (found != itemIndexByWord.end() && !taken[found->second]) {
      taken[found->second] = true;
      result.push_back(std::move(items[found->second]));
    } else {
      result.push_back(Candidate{entry.word, std::string(), -1, false});
    }
  };

  for (const auto &entry : leadLearned) {
    appendLearned(entry);
  }
  // 若无强置首学习词，先把原系统首选锚定在槽位 1，再把 1 次轻触学习词放到槽位 2
  if (result.empty() && !items.empty() && !taken[0]) {
    taken[0] = true;
    seen.insert(items[0].text);
    result.push_back(std::move(items[0]));
  }
  for (const auto &entry : softLearned) {
    appendLearned(entry);
  }

  for (size_t i = 0; i < items.size(); ++i) {
    if (taken[i]) {
      continue;
    }
    if (!seen.insert(items[i].text).second) {
      continue;
    }
    result.push_back(std::move(items[i]));
  }
  return result;
}

Candidates promote(Candidates items, const std::vector<std::string> &priorityWords) {
  if (priorityWords.empty()) {
    return items;
  }
  Candidates result;
  result.reserve(items.size() + priorityWords.size());
  std::vector<bool> taken(items.size(), false);
  std::set<std::string> seen;
  for (const auto &word : priorityWords) {
    size_t hit = items.size();
    for (size_t i = 0; i < items.size(); ++i) {
      if (!taken[i] && items[i].text == word) {
        hit = i;
        break;
      }
    }
    // 候选里已有的词整条搬过来，index 跟着走；没有才补一条注入候选
    if (hit < items.size()) {
      taken[hit] = true;
      seen.insert(word);
      if (items[hit].comment.find("\xe2\x98\xaf") != std::string::npos) {
        items[hit].comment.clear();
      }
      result.push_back(std::move(items[hit]));
    } else if (seen.insert(word).second) {
      result.push_back(Candidate{word, std::string(), -1, false});
    }
  }
  for (size_t i = 0; i < items.size(); ++i) {
    if (taken[i]) {
      continue;
    }
    if (!seen.insert(items[i].text).second) {
      continue;
    }
    result.push_back(std::move(items[i]));
  }
  return result;
}

Candidates filterBlocked(Candidates items, const std::set<std::string> &blocked,
                         const std::function<std::string(const std::string &)> &toSimplified) {
  if (blocked.empty()) {
    return items;
  }
  Candidates result;
  result.reserve(items.size());
  for (auto &item : items) {
    if (blocked.count(item.text) > 0) {
      continue;
    }
    if (toSimplified && blocked.count(toSimplified(item.text)) > 0) {
      continue;
    }
    result.push_back(std::move(item));
  }
  return result;
}

Candidates trimNativeCandidates(Candidates items, int /*expectedSyllables*/,
                                const std::set<std::string> & /*userWords*/) {
  return items;
}

}  // namespace zg
