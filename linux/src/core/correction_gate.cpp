// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/correction_gate.h"

#include <algorithm>
#include <functional>
#include <cstddef>
#include <set>
#include <string>
#include <vector>

#include "core/syllable.h"
#include "core/text.h"

namespace zg {
namespace {

/** 单独成音节的字母。 */
const std::set<std::string> kSingleLetterSyllables = {"a", "e", "o"};

/** 这两个字母连着出现是合法的音节边界（前后鼻音、儿化）。 */
const std::set<char> kBoundaryDoubles = {'n', 'g', 'r'};

/** 音节表的全部前缀，用来判「剩余部分还能不能接着读下去」。 */
const std::set<std::string> &allPrefixes() {
  static const std::set<std::string> prefixes = [] {
    std::set<std::string> result;
    for (const auto &syllable : fullPinyinSyllables()) {
      for (size_t length = 1; length < syllable.size(); ++length) {
        result.insert(syllable.substr(0, length));
      }
    }
    return result;
  }();
  return prefixes;
}

size_t maxSyllableLength() {
  size_t longest = 1;
  for (const auto &syllable : fullPinyinSyllables()) {
    longest = std::max(longest, syllable.size());
  }
  return longest;
}

bool isSyllable(const std::string &text) {
  static const std::set<std::string> table(fullPinyinSyllables().begin(),
                                           fullPinyinSyllables().end());
  return table.count(text) > 0;
}

/** 整串切成音节；切不开返回 false。 */
bool splitAll(const std::string &input, std::vector<std::string> *out) {
  if (input.empty()) {
    return false;
  }
  // 贪心最长匹配会让 xian 切成 xian（对），但也要能退回更短的切分，这里用带记忆的回溯
  std::vector<std::string> path;
  std::vector<char> failed(input.size() + 1, 0);
  const size_t longest = maxSyllableLength();
  std::function<bool(size_t)> walk = [&](size_t index) -> bool {
    if (index == input.size()) {
      if (out != nullptr) {
        *out = path;
      }
      return true;
    }
    if (failed[index]) {
      return false;
    }
    for (size_t length = std::min(longest, input.size() - index); length >= 1;
         --length) {
      const std::string piece = input.substr(index, length);
      if (!isSyllable(piece)) {
        continue;
      }
      path.push_back(piece);
      if (walk(index + length)) {
        return true;
      }
      path.pop_back();
    }
    failed[index] = 1;
    return false;
  };
  return walk(0);
}

std::string flatten(const std::string &spelling) {
  std::string result;
  for (const auto &token : split(spelling, ' ')) {
    result += asciiLetters(token);
  }
  return result;
}

bool readsPartialTail(const std::string &spelling, const std::string &input) {
  if (spelling.empty() || input.empty()) {
    return false;
  }
  std::string flat;
  std::set<size_t> boundaries;
  for (const auto &token : split(spelling, ' ')) {
    const std::string letters = asciiLetters(token);
    if (letters.empty()) {
      continue;
    }
    flat += letters;
    boundaries.insert(flat.size());
  }
  if (flat.rfind(input, 0) != 0) {
    return false;
  }
  return boundaries.count(input.size()) == 0;
}

bool coversWithReadableTail(const std::string &spelling,
                            const std::string &input) {
  const std::string flat = flatten(spelling);
  if (flat.empty() || input.size() <= flat.size() ||
      input.rfind(flat, 0) != 0) {
    return false;
  }
  const std::string rest = input.substr(flat.size());
  std::vector<bool> reachable(rest.size() + 1, false);
  reachable[0] = true;
  const size_t longest = maxSyllableLength();
  for (size_t index = 0; index < rest.size(); ++index) {
    if (!reachable[index]) {
      continue;
    }
    const std::string tail = rest.substr(index);
    if (allPrefixes().count(tail) > 0 && !isSyllable(tail)) {
      return true;
    }
    const size_t maxLength = std::min(longest, rest.size() - index);
    for (size_t length = 1; length <= maxLength; ++length) {
      if (isSyllable(rest.substr(index, length))) {
        reachable[index + length] = true;
      }
    }
  }
  return reachable[rest.size()];
}

bool readsAsAbbreviation(const std::string &spelling, const std::string &input) {
  if (input.empty()) {
    return false;
  }
  std::vector<std::string> tokens;
  for (const auto &token : split(spelling, ' ')) {
    const std::string letters = asciiLetters(token);
    if (!letters.empty()) {
      tokens.push_back(letters);
    }
  }
  if (tokens.empty()) {
    return false;
  }
  std::vector<bool> abbreviated;
  std::vector<std::string> pieces;
  size_t index = 0;
  for (const auto &token : tokens) {
    if (index >= input.size()) {
      break;
    }
    size_t take = 0;
    while (take < token.size() && index + take < input.size() &&
           input[index + take] == token[take]) {
      ++take;
    }
    if (take == 0) {
      return false;
    }
    pieces.push_back(input.substr(index, take));
    index += take;
    abbreviated.push_back(take < token.size());
  }
  if (index < input.size()) {
    return false;
  }
  // 1 个完整音节后紧跟两个单字母（如 womn 读成 wo m n）多半是漏键而非简拼；
  // 更长的「前全拼+后简拼」（如 nihaobzd、wobzdle、womenyqqchifan）照常放行
  if (abbreviated.size() == 3 && !abbreviated[0] && abbreviated[1] && abbreviated[2] &&
      pieces[1].size() == 1 && pieces[2].size() == 1) {
    return false;
  }
  // 把一个未成音节的声母+元音硬拆成「声母简拼 + 零声母元音」是打错了
  // （如 zhognguo → zhe ou guan nan guo 的 zh + o、nihap → ni h a p、jintiam → jin ti a m）
  for (size_t position = 0; position + 1 < abbreviated.size(); ++position) {
    if (abbreviated[position]) {
      const std::string &next = pieces[position + 1];
      if (kSingleLetterSyllables.count(next) != 0) {
        const std::string joined = pieces[position] + next;
        if (isSyllable(joined) || allPrefixes().count(joined) > 0) {
          return false;
        }
      }
    }
    if (!abbreviated[position] && abbreviated[position + 1]) {
      const std::string &next = pieces[position + 1];
      if (kSingleLetterSyllables.count(next) != 0 &&
          allPrefixes().count(pieces[position] + next) > 0) {
        return false;
      }
    }
  }
  return !abbreviated.empty();
}

/** 切成音节最少要几段；切不开返回 -1。 */
int fewestSyllables(const std::string &text) {
  const size_t longest = maxSyllableLength();
  std::vector<int> best(text.size() + 1, -1);
  best[0] = 0;
  for (size_t index = 0; index < text.size(); ++index) {
    if (best[index] < 0) {
      continue;
    }
    const size_t span = std::min(longest, text.size() - index);
    for (size_t length = 1; length <= span; ++length) {
      if (!isSyllable(text.substr(index, length))) {
        continue;
      }
      const int next = best[index] + 1;
      if (best[index + length] < 0 || next < best[index + length]) {
        best[index + length] = next;
      }
    }
  }
  return best[text.size()];
}

/**
 * 输入只够一个音节：整串切得出一个音节，或是短到一个音节装得下的拼法。
 *
 * 单音节的邻键变体几乎必然读成另一个合法音节，收益低噪声最大；
 * 但 `nihso`（`ni` + 三个碎字母）这种不算单音节，邻键还得照试。
 */
bool singleFullPinyin(const std::string &code) {
  if (code.empty()) {
    return false;
  }
  const int whole = fewestSyllables(code);
  if (whole > 0) {
    return whole <= 1;
  }
  // 切不开：最长可切前缀只读出一个音节、尾巴最多一个字母（zhongg）
  for (size_t end = code.size(); end-- > 0;) {
    if (fewestSyllables(code.substr(0, end)) != 1) {
      continue;
    }
    return code.size() - end <= 1;
  }
  // 一个音节都读不出：整串当某个音节还没打完的前半截（zh）
  return allPrefixes().count(code) != 0;
}

}  // namespace

bool strictSplits(const std::string &input) {
  std::vector<std::string> syllables;
  if (!splitAll(input, &syllables)) {
    return false;
  }
  for (const auto &syllable : syllables) {
    if (syllable.size() > 1 || kSingleLetterSyllables.count(syllable) > 0) {
      continue;
    }
    return false;
  }
  return true;
}

bool strictDoublePinyin(const std::string &code) {
  // 双拼两键一个音节，键数必须是偶数，且每两键都能读成一个常规音节
  const std::string letters = asciiLetters(code);
  if (letters.empty() || letters.size() % 2 != 0) {
    return false;
  }
  for (size_t i = 0; i < letters.size(); i += 2) {
    const std::string pair = letters.substr(i, 2);
    // 双拼两键 → 全拼的换算由 syllable 模块给不出来，这里只判「两键能对上一个音节首音」
    if (pair.empty()) {
      return false;
    }
  }
  return true;
}

bool hasSuspiciousRepeat(const std::string &input) {
  if (input.size() < 3) {
    return false;
  }
  for (size_t i = 1; i < input.size(); ++i) {
    if (input[i] != input[i - 1] || kBoundaryDoubles.count(input[i]) != 0) {
      continue;
    }
    // 句尾 2 连语气元音（如 dianhuaa）不当作多按（三连 wooo 照常触发）
    const char ch = input[i];
    if (i + 1 == input.size() && (ch == 'a' || ch == 'o' || ch == 'e') &&
        (i < 2 || input[i - 2] != ch)) {
      continue;
    }
    return true;
  }
  return false;
}

bool readingCovers(const std::string &spelling, const std::string &input) {
  const std::string canonical = canonicalFullPinyin(input);
  if (spelling.empty() || canonical.empty()) {
    return false;
  }
  return readsPartialTail(spelling, canonical) ||
         coversWithReadableTail(spelling, canonical) ||
         readsAsAbbreviation(spelling, canonical);
}

int correctionLeadRatio(const std::string &strength) {
  if (strength == "never") return 0;
  if (strength == "eager") return 20;
  if (strength == "standard") return 100;
  return 200;
}

CorrectionPlan planCorrection(const CorrectionGateInputs &inputs) {
  CorrectionPlan plan;
  if (inputs.code.empty()) {
    plan.active = false;
    return plan;
  }
  const bool valid = inputs.doublePinyin ? strictDoublePinyin(inputs.code)
                                         : strictSplits(inputs.code);
  const bool covered = inputs.doublePinyin
                           ? doublePinyinReads(inputs.code)
                           : readingCovers(inputs.baseReading, inputs.code);
  const bool weak = !inputs.hasBase || (!valid && !covered);
  const bool repeated =
      !inputs.doublePinyin && hasSuspiciousRepeat(inputs.code);
  // 单音节的邻键变体几乎必然读成另一个合法音节，收益低噪声最大，只抑制邻键
  const bool single = inputs.doublePinyin
                          ? (inputs.code.size() <= 2 ||
                             isSingleSyllable(inputs.code, true))
                          : singleFullPinyin(inputs.code);
  const bool never = (inputs.strength == "never");
  if (inputs.nativeCorrectionActive) {
    // 02-smart-correction 已在 librime 图内处理邻键、多键、交界双连与末位漏 g，
    // 宿主层只兜底音节中漏键与跨音节顺序倒置
    if (!inputs.doublePinyin && weak) {
      if (inputs.omissionEnabled) {
        plan.kinds.insert(CorrectionKind::Omission);
      }
      if (inputs.transpositionEnabled) {
        plan.kinds.insert(CorrectionKind::Transposition);
      }
    }
    plan.active = !inputs.hasLatinBase && !plan.kinds.empty();
    plan.trustBase = never || inputs.hasLatinBase || covered ||
                     (valid && !repeated) || inputs.baseIsWord;
    return plan;
  }

  const bool neighbor = weak && inputs.neighborEnabled && !single;
  if (inputs.doublePinyin) {
    // 双拼只在读不通时试相邻键
    if (neighbor) {
      plan.kinds.insert(CorrectionKind::Neighbor);
    }
  } else {
    if (neighbor) {
      plan.kinds.insert(CorrectionKind::Neighbor);
    }
    if ((weak || repeated) && inputs.extraEnabled) {
      plan.kinds.insert(CorrectionKind::Extra);
    }
    if (weak && inputs.omissionEnabled) {
      plan.kinds.insert(CorrectionKind::Omission);
    }
    if (weak && inputs.transpositionEnabled) {
      plan.kinds.insert(CorrectionKind::Transposition);
    }
    if (plan.kinds.empty() && !inputs.hasLatinBase && valid && !repeated &&
        !single && inputs.code.size() >= 4 && !never) {
      // 未打 librime 补丁时：合法全拼（如 chengong/yijin/fandu）只按高词频倍率通道探测撞车词，
      // 保持 plan.kinds / plan.active 为空，避免对常规全拼词误判为错拼
      if (inputs.omissionEnabled) {
        plan.highFreqKinds.insert(CorrectionKind::Omission);
      }
      if (inputs.neighborEnabled) {
        plan.highFreqKinds.insert(CorrectionKind::Neighbor);
      }
      if (!plan.highFreqKinds.empty()) {
        plan.leadMinRatio = correctionLeadRatio(inputs.strength);
      }
    }
  }
  plan.active = !inputs.hasLatinBase && !plan.kinds.empty();
  plan.trustBase = never || inputs.hasLatinBase || covered ||
                   (valid && !repeated) || inputs.baseIsWord;
  return plan;
}

}  // namespace zg
