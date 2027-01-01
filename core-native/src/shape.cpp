// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/shape.h"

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

double permanentLearnedBoost(int count) {
  const double times = static_cast<double>(std::max(1, count));
  return kLearnedBoostMax * times / (times + kLearnedBoostPivot);
}

bool canClaimTopSlot(int count, int64_t recentAt, double score,
                     bool inSystemCandidates, bool incompletePrefix) {
  if (incompletePrefix) {
    return inSystemCandidates && count >= kIncompletePrefixDominateMinCount;
  }
  if (!inSystemCandidates) {
    // 完整编码下，系统外 OOV 词需达到重复确认（>=2）、近期刚学（recentAt>0）或强得分才允许接管第 1 位，
    // 防止单次偶发导入错词（count==1 && recentAt==0）劫持非空系统首选。
    return count >= kOneOffGuardMinCount || recentAt > 0 ||
           score >= kOneOffTop1ScoreThreshold;
  }
  if (count >= kOneOffGuardMinCount) {
    return true;
  }
  return score >= kOneOffTop1ScoreThreshold;
}

double systemPriorScore(int64_t systemWeight, int systemRank) {
  if (systemWeight > 0) {
    return std::log1p(static_cast<double>(systemWeight)) * 0.55;
  }
  if (systemRank >= 0) {
    return std::max(0.0,
                    4.5 - std::log1p(static_cast<double>(systemRank)) * 1.15);
  }
  return 0.0;
}

bool canDominateIncompletePrefixTopSlot(int64_t candSystemWeight,
                                        int candSystemRank, int candCount,
                                        int64_t topSystemWeight, int topCount) {
  if (candCount < kIncompletePrefixDominateMinCount) return false;
  if (topCount > 0 && candCount < topCount * kIncompletePrefixDominateRatio) {
    return false;
  }
  const double topSysPrior = systemPriorScore(topSystemWeight, 0);
  const double candSysPrior =
      systemPriorScore(candSystemWeight, candSystemRank);
  const double topPure =
      topSysPrior + (topCount > 0 ? std::log1p(static_cast<double>(topCount)) : 0.0);
  const double candPure =
      candSysPrior + std::log1p(static_cast<double>(candCount));
  const double margin = (topCount > 0) ? kIncompletePrefixLearnedTopMargin
                                       : kIncompletePrefixUnlearnedTopMargin;
  return candPure > topPure + margin;
}

double combinedPersonalUtility(int64_t systemWeight, int systemRank,
                               int personalCount, int64_t recentAt,
                               double personalScore, bool incompletePrefix) {
  const double sysPrior = systemPriorScore(systemWeight, systemRank);
  const int times = std::max(0, personalCount);
  if (times == 0 && recentAt <= 0 && personalScore <= 0.0) return sysPrior;
  const double effScore =
      personalScore > 0.0 ? personalScore
                          : std::log1p(static_cast<double>(times));
  const double confidence =
      times > 0 ? static_cast<double>(times) / static_cast<double>(times + 1)
                : 0.5;
  const bool isOov = (systemWeight <= 0 && systemRank < 0);
  const double recencyBonus =
      (recentAt > 0 && !(incompletePrefix && isOov)) ? kRecentUtilityBonus : 0.0;
  const double establishedBonus =
      (times >= kOneOffGuardMinCount && !(incompletePrefix && isOov))
          ? kEstablishedUtilityBonus
          : 0.0;
  const double personalUtility =
      effScore * 1.35 * confidence + recencyBonus + establishedBonus;
  return sysPrior + personalUtility;
}

double warmBonusScore(int64_t lastUsedSec, int64_t nowSec) {
  if (lastUsedSec <= 0 || nowSec <= 0) return 0.0;
  const int64_t age = nowSec - lastUsedSec;
  if (age < 0 || age > kWarmMaxAgeSecShared) return 0.0;
  return kWarmBoostMaxShared *
         std::pow(0.5, static_cast<double>(age) / kWarmHalfLifeSecShared);
}

double personalPriorityScore(int count, int64_t lastUsedSec, int64_t nowSec) {
  return std::log1p(static_cast<double>(std::max(0, count))) +
         warmBonusScore(lastUsedSec, nowSec);
}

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

Candidates rankWithLearnedBoost(Candidates items,
                                const std::vector<LearnedCandidate> &learned,
                                const LearnedRankOptions &options) {
  if (learned.empty()) {
    return items;
  }
  struct LearnedInfo {
    std::string word;
    int count = 0;
    int64_t recentAt = 0;
    double score = 0.0;
    bool exactMatch = true;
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
    const bool isExact = entry.exactMatch && !options.incompletePrefix;
    auto [it, inserted] = posByWord.emplace(entry.word, uniqueLearned.size());
    if (inserted) {
      uniqueLearned.push_back(LearnedInfo{entry.word, entry.count,
                                          entry.recentAt, eff, isExact, i});
    } else {
      auto &dst = uniqueLearned[it->second];
      if (entry.count > dst.count) {
        dst.count = entry.count;
      }
      if (entry.recentAt > dst.recentAt) {
        dst.recentAt = entry.recentAt;
      }
      if (eff > dst.score) {
        dst.score = eff;
      }
      dst.exactMatch = dst.exactMatch || isExact;
    }
  }
  if (uniqueLearned.empty()) {
    return items;
  }
  // 长期排序主序严格按 score -> count -> recentAt(仅同分打破) -> order，不再用 30 分钟热槽无条件压死高频词
  std::stable_sort(uniqueLearned.begin(), uniqueLearned.end(),
                   [](const LearnedInfo &a, const LearnedInfo &b) {
                     if (std::fabs(a.score - b.score) > 1e-9) {
                       return a.score > b.score;
                     }
                     if (a.count != b.count) {
                       return a.count > b.count;
                     }
                     if (a.recentAt != b.recentAt) {
                       return a.recentAt > b.recentAt;
                     }
                     return a.order < b.order;
                   });
  if (items.empty()) {
    Candidates result;
    result.reserve(uniqueLearned.size());
    for (const auto &entry : uniqueLearned) {
      Candidate c;
      c.text = entry.word;
      result.push_back(std::move(c));
    }
    return result;
  }

  std::unordered_map<std::string, size_t> itemIndexByWord;
  itemIndexByWord.reserve(items.size());
  for (size_t i = 0; i < items.size(); ++i) {
    itemIndexByWord.emplace(items[i].text, i);
  }

  const auto &dict = WordSet::instance();
  const bool hasSystemWeights =
      static_cast<bool>(options.systemWeightOf) || dict.loaded();
  const auto sysWeightOf = [&](const std::string &word) -> int64_t {
    if (options.systemWeightOf) {
      return std::max<int64_t>(0, options.systemWeightOf(word));
    }
    if (!dict.loaded()) {
      return 0;
    }
    const std::string simp =
        HanVariant::instance().loaded()
            ? HanVariant::instance().toSimplified(word)
            : word;
    return static_cast<int64_t>(std::max(0, dict.weightOf(simp)));
  };

  auto emitWord = [&](const std::string &word, Candidates &out,
                      std::vector<bool> &taken, std::set<std::string> &seen) {
    if (!seen.insert(word).second) {
      return;
    }
    const auto found = itemIndexByWord.find(word);
    if (found != itemIndexByWord.end() && !taken[found->second]) {
      taken[found->second] = true;
      out.push_back(std::move(items[found->second]));
    } else {
      Candidate c;
      c.text = word;
      out.push_back(std::move(c));
    }
  };

  // 查找唯一一个完整编码命中的 30 分钟热槽词（仅放第 2 位，绝不抢占第 1 位，残缺前缀不启用热槽）
  auto findHotSlotWord = [&](const std::string &top1Word) -> std::string {
    std::string bestWord;
    int64_t bestRecent = 0;
    for (const auto &entry : uniqueLearned) {
      if (entry.word == top1Word) continue;
      if (!entry.exactMatch || options.incompletePrefix) continue;
      if (entry.recentAt > bestRecent) {
        bestRecent = entry.recentAt;
        bestWord = entry.word;
      }
    }
    return bestWord;
  };

  // 残缺前缀下学习词接管第 1 位所需的最低纯长期次数与倍率门槛
  constexpr int kPrefixTop1MinCount = 20;
  constexpr int kPrefixTop1CountRatio = 4;
  constexpr double kPrefixTop1Margin = 2.0;

  if (!hasSystemWeights) {
    // 词典未加载且未注入权重时的无词典退化路径（仍强制第 2 位热槽、OOV 单次保护与残缺前缀首位保护）
    const std::string topWord = items[0].text;
    const LearnedInfo *topLearned = nullptr;
    for (const auto &e : uniqueLearned) {
      if (e.word == topWord) {
        topLearned = &e;
        break;
      }
    }
    const int topCount = topLearned ? topLearned->count : 0;

    std::vector<const LearnedInfo *> leadLearned;
    std::vector<const LearnedInfo *> softLearned;
    for (const auto &entry : uniqueLearned) {
      const bool inItems = itemIndexByWord.count(entry.word) > 0;
      const bool isPrefix = options.incompletePrefix || !entry.exactMatch;
      bool canLead = false;
      if (entry.word == topWord) {
        canLead = true;
      } else if (isPrefix) {
        canLead = inItems && entry.count >= kPrefixTop1MinCount &&
                  (topCount == 0 ||
                   entry.count >= topCount * kPrefixTop1CountRatio);
      } else {
        canLead = canClaimTopSlot(entry.count, entry.recentAt, entry.score,
                                  inItems, /*incompletePrefix=*/false);
      }
      if (canLead) {
        leadLearned.push_back(&entry);
      } else {
        softLearned.push_back(&entry);
      }
    }

    Candidates result;
    result.reserve(items.size() + uniqueLearned.size());
    std::vector<bool> taken(items.size(), false);
    std::set<std::string> seen;

    // 1) 槽位 #1：高长期分守擂词，无则保留原系统首位
    if (!leadLearned.empty()) {
      emitWord(leadLearned.front()->word, result, taken, seen);
    } else {
      emitWord(topWord, result, taken, seen);
    }
    // 2) 槽位 #2：完整编码 30 分钟热槽（不越过槽位 #1）
    const std::string hotWord =
        result.empty() ? std::string() : findHotSlotWord(result.front().text);
    if (!hotWord.empty()) {
      emitWord(hotWord, result, taken, seen);
    }
    // 3) 其余高分学习词与软前移词
    for (size_t i = 1; i < leadLearned.size(); ++i) {
      emitWord(leadLearned[i]->word, result, taken, seen);
    }
    for (const auto *entry : softLearned) {
      emitWord(entry->word, result, taken, seen);
    }
    for (size_t i = 0; i < items.size(); ++i) {
      if (!taken[i] && seen.insert(items[i].text).second) {
        result.push_back(std::move(items[i]));
      }
    }
    return result;
  }

  // 平滑对数几率效用融合路径：未学高频系统词与学习词在同一效用标尺下公平竞争
  const auto systemPrior = [&](int64_t weight, size_t rank,
                               bool inSystem) -> double {
    if (weight > 0) {
      return 0.55 * std::log1p(static_cast<double>(weight));
    }
    if (inSystem) {
      return std::max(0.0, 4.5 - 1.0 * std::log1p(static_cast<double>(rank)));
    }
    return 0.0;
  };
  const auto personalUtility = [&](const LearnedInfo &e,
                                   bool isPrefix) -> double {
    const double c = static_cast<double>(std::max(0, e.count));
    if (isPrefix) {
      // 残缺前缀严格只认长期累计次数（禁用余温与热槽加权）
      if (c <= 0.0) return 0.0;
      return 1.0 * std::log1p(c) * (c / (c + 2.0));
    }
    if (c <= 0.0 && e.score <= 0.0) return 0.0;
    const double eff = e.score > 0.0 ? e.score : std::log1p(c);
    const double conf = (c > 0.0) ? (c / (c + 1.0)) : 0.5;
    const double established =
        (e.count >= kOneOffGuardMinCount) ? kEstablishedUtilityBonus : 0.0;
    return 1.35 * eff * conf + established;
  };

  const std::string topWord = items[0].text;
  const int64_t topWeight = sysWeightOf(topWord);
  const LearnedInfo *topLearned = nullptr;
  for (const auto &e : uniqueLearned) {
    if (e.word == topWord) {
      topLearned = &e;
      break;
    }
  }
  const int topCount = topLearned ? topLearned->count : 0;
  const bool topIsPrefix =
      options.incompletePrefix || (topLearned != nullptr && !topLearned->exactMatch);
  const double topSysPrior = systemPrior(topWeight, 0, true);
  const double topPersUtil =
      topLearned != nullptr ? personalUtility(*topLearned, topIsPrefix) : 0.0;
  const double topUtility = topSysPrior + topPersUtil;

  struct ScoredLearned {
    const LearnedInfo *info = nullptr;
    double utility = 0.0;
    size_t wordLen = 0;
    bool isPrefix = false;
  };

  std::vector<ScoredLearned> aboveTop;
  std::vector<ScoredLearned> belowTop;
  aboveTop.reserve(uniqueLearned.size());
  belowTop.reserve(uniqueLearned.size());

  for (const auto &entry : uniqueLearned) {
    if (entry.word == topWord) continue;
    const auto found = itemIndexByWord.find(entry.word);
    const bool inItems = found != itemIndexByWord.end();
    const size_t origRank = inItems ? found->second : items.size();
    const int64_t w = sysWeightOf(entry.word);
    const bool isOov = !inItems && w <= 0;
    const bool isPrefix = options.incompletePrefix || !entry.exactMatch;
    const double sysPrior = systemPrior(w, origRank, inItems);
    const double persUtil = personalUtility(entry, isPrefix);
    const double util = sysPrior + persUtil;

    bool canBeatTop = false;
    if (isPrefix) {
      // 残缺前缀首位保护：绝不走 OOV 快道/热槽/余温，仅在长期次数压倒性占优时放行
      if (inItems) {
        if (w < topWeight || (topWeight > 0 && w <= 0)) {
          canBeatTop = entry.count >= kPrefixTop1MinCount &&
                       (topCount == 0 ||
                        entry.count >= topCount * kPrefixTop1CountRatio) &&
                       util > topUtility + kPrefixTop1Margin;
        } else {
          canBeatTop = entry.count >= 2 &&
                       (topCount == 0 || entry.count > topCount) &&
                       util > topUtility + 0.5;
        }
      }
    } else if (isOov) {
      // 完整编码下用户自造新词（如全拼 zheguang -> 晢珖、uihv -> 是会(cnt>=2)）：
      // 必须具备重复确认（count >= 2）、本会话近期刚学（recentAt > 0）或强得分（>= 2.5），
      // 严禁 count == 1 且非近期的导入误词（如「星标钱也」）无条件劫持非空系统首位。
      const bool confirmedOov =
          entry.count >= kOneOffGuardMinCount || entry.recentAt > 0 ||
          entry.score >= kOneOffTop1ScoreThreshold;
      canBeatTop = confirmedOov &&
                   ((topCount == 0) ||
                    (entry.count > topCount && persUtil > topPersUtil));
    } else if (!inItems) {
      canBeatTop = entry.count >= 2 && util > topUtility;
    } else {
      canBeatTop = (entry.count >= 2 || entry.score >= 2.5) && util > topUtility;
    }

    ScoredLearned scored{&entry, util, utf8Length(entry.word), isPrefix};
    if (canBeatTop) {
      aboveTop.push_back(scored);
    } else {
      belowTop.push_back(scored);
    }
  }

  const auto byUtilityDesc = [](const ScoredLearned &a,
                                const ScoredLearned &b) {
    if (std::fabs(a.utility - b.utility) > 1e-9) {
      return a.utility > b.utility;
    }
    if (a.info->count != b.info->count) {
      return a.info->count > b.info->count;
    }
    if (a.info->recentAt != b.info->recentAt) {
      return a.info->recentAt > b.info->recentAt;
    }
    return a.info->order < b.info->order;
  };
  std::stable_sort(aboveTop.begin(), aboveTop.end(), byUtilityDesc);
  std::stable_sort(belowTop.begin(), belowTop.end(), byUtilityDesc);

  Candidates result;
  result.reserve(items.size() + uniqueLearned.size());
  std::vector<bool> taken(items.size(), false);
  std::set<std::string> seen;

  // 1) 槽位 #1：若存在真正胜出守擂词的学习词则领跑，否则牢牢保住原系统第 1 位
  if (!aboveTop.empty()) {
    emitWord(aboveTop.front().info->word, result, taken, seen);
  } else {
    emitWord(topWord, result, taken, seen);
  }

  // 2) 槽位 #2：完整编码 30 分钟热槽（绝不夺走第 1 位，残缺前缀禁用）
  const std::string hotWord =
      result.empty() ? std::string() : findHotSlotWord(result.front().text);
  if (!hotWord.empty()) {
    emitWord(hotWord, result, taken, seen);
  }

  // 3) 其余高于原首位的学习词，以及原系统首位自身
  for (size_t i = 1; i < aboveTop.size(); ++i) {
    emitWord(aboveTop[i].info->word, result, taken, seen);
  }
  emitWord(topWord, result, taken, seen);

  // 4) 剩余未学系统词与 belowTop 学习词按效用双指针稳定归并：
  //    保持系统词之间原有相对顺序不变，避免单字尾词错位，也防止低次 OOV 词抢在常见系统词前面
  std::set<std::string> belowWords;
  for (const auto &entry : belowTop) {
    if (seen.count(entry.info->word) == 0) {
      belowWords.insert(entry.info->word);
    }
  }
  struct SysSlot {
    size_t idx = 0;
    double utility = 0.0;
    size_t wordLen = 0;
  };
  std::vector<SysSlot> remainingSys;
  remainingSys.reserve(items.size());
  for (size_t i = 0; i < items.size(); ++i) {
    if (taken[i] || seen.count(items[i].text) > 0 ||
        belowWords.count(items[i].text) > 0) {
      continue;
    }
    const int64_t w = sysWeightOf(items[i].text);
    remainingSys.push_back(SysSlot{
        i, systemPrior(w, i, true), utf8Length(items[i].text)});
  }

  size_t bi = 0;
  size_t si = 0;
  while (bi < belowTop.size() || si < remainingSys.size()) {
    while (bi < belowTop.size() && seen.count(belowTop[bi].info->word) > 0) {
      ++bi;
    }
    if (bi >= belowTop.size()) {
      const size_t idx = remainingSys[si++].idx;
      if (!taken[idx] && seen.insert(items[idx].text).second) {
        taken[idx] = true;
        result.push_back(std::move(items[idx]));
      }
      continue;
    }
    if (si >= remainingSys.size()) {
      emitWord(belowTop[bi++].info->word, result, taken, seen);
      continue;
    }
    const auto &b = belowTop[bi];
    const auto &s = remainingSys[si];
    // 系统词已退到更短字长（如双拼 uih 末尾的单字「是/时」）时，等长学习词排在单字尾之前
    if ((b.wordLen > 0 && s.wordLen > 0 && s.wordLen < b.wordLen) ||
        b.utility >= s.utility) {
      emitWord(b.info->word, result, taken, seen);
      ++bi;
    } else {
      const size_t idx = s.idx;
      ++si;
      if (!taken[idx] && seen.insert(items[idx].text).second) {
        taken[idx] = true;
        result.push_back(std::move(items[idx]));
      }
    }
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
      Candidate c;
      c.text = word;
      result.push_back(std::move(c));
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

Candidates promoteToSecondSlot(
    Candidates items, const std::vector<std::string> &softPriorityWords) {
  if (softPriorityWords.empty() || items.size() < 2) {
    return items;
  }
  std::vector<bool> taken(items.size(), false);
  std::set<std::string> seen;
  taken[0] = true;
  seen.insert(items[0].text);

  Candidates promoted;
  promoted.reserve(softPriorityWords.size());
  for (const auto &word : softPriorityWords) {
    if (word.empty() || !seen.insert(word).second) {
      continue;
    }
    size_t hit = items.size();
    for (size_t i = 1; i < items.size(); ++i) {
      if (!taken[i] && items[i].text == word) {
        hit = i;
        break;
      }
    }
    if (hit < items.size()) {
      taken[hit] = true;
      promoted.push_back(std::move(items[hit]));
    } else {
      Candidate c;
      c.text = word;
      promoted.push_back(std::move(c));
    }
  }
  if (promoted.empty()) {
    return items;
  }

  Candidates result;
  result.reserve(items.size() + promoted.size());
  result.push_back(std::move(items[0]));
  for (auto &c : promoted) {
    result.push_back(std::move(c));
  }
  for (size_t i = 1; i < items.size(); ++i) {
    if (!taken[i]) {
      result.push_back(std::move(items[i]));
    }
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
