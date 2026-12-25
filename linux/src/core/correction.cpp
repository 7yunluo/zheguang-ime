// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "correction.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdio>
#include <map>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

#include "core/code_weights.h"
#include "core/syllable.h"

namespace zg {
namespace {

// 一次纠错最多试几个变体，以及每种错法最多出几个。
constexpr size_t kProbeLimit = 12;
constexpr size_t kPerKindLimit = 8;

// 各类变体的罚分，越小越可信。
constexpr double kNeighborPenalty = 1.8;
constexpr double kNeighborStep = 0.2;
constexpr double kTranspositionPenalty = 1.5;
constexpr double kExtraDoubledPenalty = 1.7;
constexpr double kExtraNeighborPenalty = 2.0;
constexpr double kOmissionPenalty = 2.4;
// 变体每比最少音节的那条多一个音节加的罚分。
constexpr double kExtraSyllablePenalty = 0.4;
// 查到一条候选之后，罚分比它多出这个数的变体不再探测。
// 必须盖得住漏键（2.4）：0.5 时邻键 1.8 一有结果，漏键一次都不会被查。
constexpr double kProbePenaltySpread = 1.0;

// 相邻键的距离上限，按键宽键高归一化。
constexpr double kNeighborDistance = 1.2;

const char *const kQwertyRows[] = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
const double kQwertyRowOffsets[] = {0.0, 0.25, 0.75};

std::string effectiveDoublePinyinSchema(const std::string &schema) {
  if (schema == "zheguang_ziranma" || schema == "zheguang_microsoft" ||
      schema == "zheguang_flypy") {
    return schema;
  }
  return "zheguang_flypy";
}

bool isMicrosoftSchema(const std::string &schema) {
  return effectiveDoublePinyinSchema(schema) == "zheguang_microsoft";
}

std::vector<std::string> splitSpaces(const std::string &text) {
  std::vector<std::string> out;
  std::string token;
  for (char ch : text) {
    if (ch == ' ') {
      if (!token.empty()) {
        out.push_back(token);
        token.clear();
      }
      continue;
    }
    token.push_back(ch);
  }
  if (!token.empty()) {
    out.push_back(token);
  }
  return out;
}

// 引擎接受的音节表：常规音节加词库里出现的非常用音节。
const std::vector<std::string> &allSyllables() {
  static const std::vector<std::string> list = [] {
    const std::string text =
        "a ai an ang ao ba bai ban bang "
        "bao bei ben beng bi bian biao bie bin "
        "bing bo bu ca cai can cang cao ce "
        "cen ceng cha chai chan chang chao che chen "
        "cheng chi chong chou chu chua chuai chuan chuang "
        "chui chun chuo ci cong cou cu cuan cui "
        "cun cuo da dai dan dang dao de dei "
        "deng di dia dian diao die ding diu dong "
        "dou du duan dui dun duo e ei en "
        "eng er fa fan fang fei fen feng fo "
        "fou fu ga gai gan gang gao ge gei "
        "gen geng gong gou gu gua guai guan guang "
        "gui gun guo ha hai han hang hao he "
        "hei hen heng hm hong hou hu hua huai "
        "huan huang hui hun huo ji jia jian jiang "
        "jiao jie jin jing jiong jiu ju juan jue "
        "jun ka kai kan kang kao ke ken keng "
        "kong kou ku kua kuai kuan kuang kui kun "
        "kuo la lai lan lang lao le lei leng "
        "li lia lian liang liao lie lin ling liu "
        "lo long lou lu luan lue lun luo lv "
        "m ma mai man mang mao me mei men "
        "meng mi mian miao mie min ming miu mo "
        "mou mu n na nai nan nang nao ne "
        "nei nen neng ng ni nian niang niao nie "
        "nin ning niu nong nou nu nuan nue nuo "
        "nv o ou pa pai pan pang pao pei "
        "pen peng pi pian piao pie pin ping po "
        "pou pu qi qia qian qiang qiao qie qin "
        "qing qiong qiu qu quan que qun ran rang "
        "rao re ren reng ri rong rou ru ruan "
        "rui run ruo sa sai san sang sao se "
        "sen seng sha shai shan shang shao she shei "
        "shen sheng shi shou shu shua shuai shuan shuang "
        "shui shun shuo si song sou su suan sui "
        "sun suo ta tai tan tang tao te teng "
        "ti tian tiao tie ting tong tou tu tuan "
        "tui tun tuo wa wai wan wang wei wen "
        "weng wo wu xi xia xian xiang xiao xie "
        "xin xing xiong xiu xu xuan xue xun ya "
        "yan yang yao ye yi yin ying yo yong "
        "you yu yuan yue yun za zai zan zang "
        "zao ze zei zen zeng zha zhai zhan zhang "
        "zhao zhe zhei zhen zheng zhi zhong zhou zhu "
        "zhua zhuai zhuan zhuang zhui zhun zhuo zi zong "
        "zou zu zuan zui zun zuo "
        "lve nve biang cei rua den fiao kei tei";
    return splitSpaces(text);
  }();
  return list;
}

const std::unordered_set<std::string> &syllableSet() {
  static const std::unordered_set<std::string> set = [] {
    const std::vector<std::string> &list = fullPinyinSyllables();
    return std::unordered_set<std::string>(list.begin(), list.end());
  }();
  return set;
}

size_t maxSyllableLength() {
  static const size_t maxLen = [] {
    size_t length = 0;
    for (const std::string &syllable : fullPinyinSyllables()) {
      length = std::max(length, syllable.size());
    }
    return length;
  }();
  return maxLen;
}

// 单独成音节的字母，其余单字母切分当成乱码。
bool isSingleLetterSyllable(const std::string &syllable) {
  return syllable == "a" || syllable == "e" || syllable == "o";
}

// 音节能否被合起来的全部前缀，用来判剩余部分读不读得下去。
const std::unordered_set<std::string> &syllablePrefixes() {
  static const std::unordered_set<std::string> set = [] {
    std::unordered_set<std::string> out;
    for (const std::string &syllable : fullPinyinSyllables()) {
      for (size_t length = 1; length < syllable.size(); ++length) {
        out.insert(syllable.substr(0, length));
      }
    }
    return out;
  }();
  return set;
}

// 一种音节切分：覆盖最长可切前缀的音节，以及切不动的剩余输入。
struct Split {
  std::vector<std::string> syllables;
  std::string rest;
};

// 回溯匹配、优先取长音节，前面匹配错了会退回来重切。
Split splitBySyllables(const std::string &input) {
  Split result;
  const std::unordered_set<std::string> &set = syllableSet();
  const size_t maxLength = maxSyllableLength();
  const size_t size = input.size();
  std::vector<bool> reachable(size + 1, false);
  reachable[0] = true;
  for (size_t index = 0; index < size; ++index) {
    if (!reachable[index]) {
      continue;
    }
    const size_t span = std::min(maxLength, size - index);
    for (size_t length = 1; length <= span; ++length) {
      if (set.count(input.substr(index, length)) != 0) {
        reachable[index + length] = true;
      }
    }
  }
  // 最长可切前缀的末尾位置
  size_t end = size;
  while (end > 0 && !reachable[end]) {
    --end;
  }
  std::vector<bool> can(end + 1, false);
  std::vector<size_t> take(end + 1, 0);
  can[end] = true;
  for (size_t index = end; index-- > 0;) {
    const size_t span = std::min(maxLength, end - index);
    for (size_t length = span; length >= 1; --length) {
      if (!can[index + length]) {
        continue;
      }
      if (set.count(input.substr(index, length)) == 0) {
        continue;
      }
      can[index] = true;
      take[index] = length;
      break;
    }
  }
  size_t index = 0;
  while (take[index] != 0) {
    result.syllables.push_back(input.substr(index, take[index]));
    index += take[index];
  }
  result.rest = input.substr(end);
  return result;
}

// 严格意义上的音节：两个字母以上，或者 a / e / o 这三个单字母音节。
bool isStrictSyllable(const std::string &text) {
  return syllableSet().count(text) != 0 &&
         (text.size() > 1 || isSingleLetterSyllable(text));
}

// 音节挖掉一个位置后的「左 \1 右」→ 那一位能补的字母。
const std::unordered_map<std::string, std::string> &holeTable() {
  static const auto table = [] {
    std::unordered_map<std::string, std::string> out;
    for (const std::string &syllable : fullPinyinSyllables()) {
      if (syllable.size() < 2 && !isSingleLetterSyllable(syllable)) {
        continue;
      }
      for (size_t index = 0; index < syllable.size(); ++index) {
        const std::string key = syllable.substr(0, index) + '\x01' +
                                syllable.substr(index + 1);
        std::string &letters = out[key];
        if (letters.find(syllable[index]) == std::string::npos) {
          letters.push_back(syllable[index]);
        }
      }
    }
    return out;
  }();
  return table;
}

// 输入的前后缀可达表：插一个字母的候选只看它两侧各能不能切干净，不用整串重切。
struct SplitReach {
  explicit SplitReach(const std::string &input)
      : size(input.size()), prefix(size + 1, false), suffix(size + 1, false) {
    const size_t longest = maxSyllableLength();
    prefix[0] = true;
    for (size_t start = 0; start < size; ++start) {
      if (!prefix[start]) {
        continue;
      }
      const size_t span = std::min(longest, size - start);
      for (size_t length = 1; length <= span; ++length) {
        if (isStrictSyllable(input.substr(start, length))) {
          prefix[start + length] = true;
        }
      }
    }
    suffix[size] = true;
    for (size_t start = size; start-- > 0;) {
      const size_t span = std::min(longest, size - start);
      for (size_t length = 1; length <= span; ++length) {
        if (isStrictSyllable(input.substr(start, length)) && suffix[start + length]) {
          suffix[start] = true;
          break;
        }
      }
    }
  }

  size_t size;
  std::vector<bool> prefix;
  std::vector<bool> suffix;
};

// 26 键标准排布（含微软双拼 `;` 键位）的距离与相邻键表。
const std::unordered_map<char, std::vector<std::pair<char, double>>> &
neighborDistanceTable() {
  static const auto table = [] {
    struct Position {
      char letter;
      double row;
      double column;
    };
    std::vector<Position> positions;
    for (size_t row = 0; row < 3; ++row) {
      const std::string letters = kQwertyRows[row];
      for (size_t index = 0; index < letters.size(); ++index) {
        positions.push_back({letters[index], static_cast<double>(row),
                             static_cast<double>(index) + kQwertyRowOffsets[row]});
      }
    }
    // 微软双拼 `;` 位于中排 `l` 右侧
    positions.push_back({';', 1.0, 9.0 + kQwertyRowOffsets[1]});

    std::unordered_map<char, std::vector<std::pair<char, double>>> out;
    for (const Position &origin : positions) {
      std::vector<std::pair<double, char>> near;
      for (const Position &other : positions) {
        if (other.letter == origin.letter) continue;
        // 仅 a-z 的普通邻键列表不把 `;` 混入非微软场景；`;` 自身邻键照常记录
        if (origin.letter != ';' && other.letter == ';') continue;
        const double distance = std::hypot(std::fabs(other.row - origin.row),
                                           std::fabs(other.column - origin.column));
        if (distance <= kNeighborDistance) {
          near.emplace_back(distance, other.letter);
        }
      }
      std::stable_sort(near.begin(), near.end(),
                       [](const auto &a, const auto &b) { return a.first < b.first; });
      std::vector<std::pair<char, double>> items;
      items.reserve(near.size());
      for (const auto &item : near) {
        items.emplace_back(item.second, item.first);
      }
      out.emplace(origin.letter, std::move(items));
    }
    return out;
  }();
  return table;
}

const std::unordered_map<char, std::vector<char>> &neighborTable() {
  static const auto table = [] {
    std::unordered_map<char, std::vector<char>> out;
    for (const auto &[ch, list] : neighborDistanceTable()) {
      std::vector<char> letters;
      letters.reserve(list.size());
      for (const auto &p : list) letters.push_back(p.first);
      out.emplace(ch, std::move(letters));
    }
    return out;
  }();
  return table;
}

bool validCodeKeys(const std::string &input, bool doublePinyin,
                   const std::string &schema) {
  const bool allowSemi = doublePinyin && isMicrosoftSchema(schema);
  for (char ch : input) {
    if ((ch >= 'a' && ch <= 'z') || (allowSemi && ch == ';')) {
      continue;
    }
    return false;
  }
  return !input.empty();
}

// 按指定双拼方案（小鹤 / 自然码 / 微软双拼，微软保留 `;`）判整串双拼码合法性。
bool doublePinyinValid(const std::string &input, const std::string &schema) {
  const std::string effSchema = effectiveDoublePinyinSchema(schema);
  const bool allowSemi = (effSchema == "zheguang_microsoft");
  std::string codes;
  codes.reserve(input.size());
  for (char ch : input) {
    if ((ch >= 'a' && ch <= 'z') || (allowSemi && ch == ';')) {
      codes.push_back(ch);
    }
  }
  if (codes.size() < 2 || codes.size() % 2 != 0) {
    return false;
  }
  for (size_t index = 0; index < codes.size(); index += 2) {
    if (doublePinyinSyllablesOf(codes.substr(index, 2), effSchema).empty()) {
      return false;
    }
  }
  return true;
}

// 变体编码是否值得探测：全拼要求严格音节切分，双拼按当前双拼方案判合法性。
bool variantValid(const std::string &code, bool doublePinyin,
                  const std::string &schema) {
  return doublePinyin ? doublePinyinValid(code, schema)
                      : strictPinyinSplits(code);
}

// 把双拼变体映射为估算词频：将各两键对解码为代表全拼音节并查 CodeWeights。
int estimatedVariantWeight(const std::string &code, bool doublePinyin,
                           const std::string &schema) {
  const CodeWeights &weights = CodeWeights::instance();
  if (!weights.loaded()) return 0;
  if (!doublePinyin) {
    return weights.weightOf(code);
  }
  const std::string effSchema = effectiveDoublePinyinSchema(schema);
  if (code.size() < 2 || code.size() % 2 != 0) return 0;
  // 对双拼最多 4 音节尝试首候选全拼拼接查权重，快速估频
  std::string joined;
  for (size_t i = 0; i < code.size(); i += 2) {
    const auto syls = doublePinyinSyllablesOf(code.substr(i, 2), effSchema);
    if (syls.empty()) return 0;
    joined += syls.front();
  }
  return weights.weightOf(joined);
}

// 一条变体编码、它的来路、罚分与估频。
struct ScoredVariant {
  std::string code;
  CorrectionKind kind;
  double penalty;
  int fillness = 0;
};

// 按「命中词频 - 编辑代价」在截断之前统一重排单类变体，避免靠后的低频碎片把高频真词挤掉。
std::vector<ScoredVariant> rankAndTrimKind(std::vector<ScoredVariant> items,
                                           size_t limit,
                                           bool doublePinyin,
                                           const std::string &schema) {
  if (items.size() <= limit) return items;
  std::vector<double> score(items.size(), 0.0);
  std::vector<int> weight(items.size(), 0);
  for (size_t i = 0; i < items.size(); ++i) {
    weight[i] = estimatedVariantWeight(items[i].code, doublePinyin, schema);
    const double freqBonus =
        weight[i] > 0 ? std::log10(static_cast<double>(weight[i]) + 10.0) : -2.0;
    score[i] = freqBonus - 0.65 * items[i].penalty;
  }
  std::vector<size_t> order(items.size());
  for (size_t i = 0; i < order.size(); ++i) order[i] = i;
  std::stable_sort(order.begin(), order.end(), [&](size_t a, size_t b) {
    if ((weight[a] > 0) != (weight[b] > 0)) return weight[a] > 0;
    if (std::fabs(score[a] - score[b]) > 1e-6) return score[a] > score[b];
    if (weight[a] != weight[b]) return weight[a] > weight[b];
    if (items[a].fillness != items[b].fillness) {
      return items[a].fillness > items[b].fillness;
    }
    return items[a].penalty < items[b].penalty;
  });
  std::vector<ScoredVariant> out;
  out.reserve(limit);
  for (size_t i = 0; i < limit; ++i) {
    out.push_back(std::move(items[order[i]]));
  }
  return out;
}

// 相邻键变体：生成全部合法邻键替换，按词频 - 距离代价排序后再截断。
std::vector<ScoredVariant> adjacentVariants(const std::string &input, size_t limit,
                                            bool doublePinyin,
                                            const std::string &schema) {
  std::vector<ScoredVariant> result;
  if (input.size() < 2 || !validCodeKeys(input, doublePinyin, schema)) {
    return result;
  }
  const bool msSchema = doublePinyin && isMicrosoftSchema(schema);
  const auto &distTable = neighborDistanceTable();
  std::unordered_set<std::string> seen;
  for (size_t index = input.size(); index-- > 0;) {
    const auto found = distTable.find(input[index]);
    if (found == distTable.end()) {
      continue;
    }
    std::vector<std::pair<char, double>> alternates = found->second;
    // 微软双拼中 `l`/`p`/`o` 紧邻 `;`，补入 `;` 作为合法邻键
    if (msSchema && (input[index] == 'l' || input[index] == 'p')) {
      alternates.emplace_back(';', input[index] == 'l' ? 1.0 : 1.03);
    }
    // 全拼前后鼻音连击误按（如 zhonnguo -> zhongguo / gonnzuo -> gongzuo / chenngong -> chenggong）：
    // `nn` 中后一个 `n` 误击替代了 `ng` 的 `g`
    if (!doublePinyin && input[index] == 'n' && index > 0 &&
        input[index - 1] == 'n') {
      alternates.emplace_back('g', 0.95);
    }
    int rank = 0;
    for (const auto &[alternate, dist] : alternates) {
      std::string text = input;
      text[index] = alternate;
      if (!seen.insert(text).second) {
        continue;
      }
      if (!variantValid(text, doublePinyin, schema)) {
        continue;
      }
      const double distPen = std::clamp((dist - 0.9) * 0.4, 0.0, 0.35);
      result.push_back(
          {text, CorrectionKind::Neighbor,
           kNeighborPenalty + kNeighborStep * rank + distPen, 0});
      ++rank;
    }
  }
  return rankAndTrimKind(std::move(result), limit, doublePinyin, schema);
}

// 顺序纠错：相邻两个字母打反，生成全部合法变体后按词频 - 代价排序再截断。
std::vector<ScoredVariant> transpositionVariants(const std::string &input, size_t limit,
                                                 bool doublePinyin,
                                                 const std::string &schema) {
  std::vector<ScoredVariant> result;
  if (input.size() < 3 || !validCodeKeys(input, doublePinyin, schema)) {
    return result;
  }
  std::unordered_set<std::string> seen;
  for (size_t index = input.size() - 1; index-- > 0;) {
    if (input[index] == input[index + 1]) {
      continue;
    }
    std::string text = input;
    std::swap(text[index], text[index + 1]);
    if (!seen.insert(text).second) {
      continue;
    }
    if (!variantValid(text, doublePinyin, schema)) {
      continue;
    }
    result.push_back({text, CorrectionKind::Transposition, kTranspositionPenalty, 0});
  }
  return rankAndTrimKind(std::move(result), limit, doublePinyin, schema);
}

// 多键纠错：删掉「像多按的那一个」（支持全拼与双拼叠键/邻键多按）。
// 禁止删末尾非同键重复字符（保护 shangh/fangf/jintianh）及句尾两连语气元音（保护 dianhuaa）。
std::vector<ScoredVariant> extraVariants(const std::string &input, size_t limit,
                                         bool doublePinyin,
                                         const std::string &schema) {
  std::vector<ScoredVariant> result;
  if (input.size() < 3 || !validCodeKeys(input, doublePinyin, schema)) {
    return result;
  }
  std::unordered_set<std::string> seen;
  for (size_t index = input.size(); index-- > 0;) {
    const char extra = input[index];
    const char before = (index > 0) ? input[index - 1] : '\0';
    const char after = (index + 1 < input.size()) ? input[index + 1] : '\0';
    const bool isFirst = (index == 0);
    const bool isLast = (index + 1 == input.size());
    const bool doubled =
        (before != '\0' && extra == before) || (after != '\0' && extra == after);
    // 首键仅允许叠键塌缩（如 nnihc -> nihc），避免删掉合法首声母
    if (isFirst && !(after != '\0' && extra == after)) {
      continue;
    }
    if (isLast) {
      if (before == '\0' || extra != before) {
        continue;
      }
      const bool twoTailVowel =
          !doublePinyin && (extra == 'a' || extra == 'o' || extra == 'e') &&
          !(index >= 2 && input[index - 2] == extra);
      if (twoTailVowel) {
        continue;
      }
    } else if (!isFirst) {
      if (!doublePinyin && index + 2 == input.size() && after == extra &&
          (extra == 'a' || extra == 'o' || extra == 'e') &&
          before != extra) {
        continue;
      }
      const bool nearLeft = before != '\0' && isNeighborLetter(before, extra);
      const bool nearRight = after != '\0' && isNeighborLetter(after, extra);
      if (!doubled && !nearLeft && !nearRight) {
        continue;
      }
    }
    // 同一个键连着按三下时，删哪一个都一样，只留最靠后的一次
    if (before != '\0' && extra == before && after != '\0' && after == extra) {
      continue;
    }
    const std::string text = input.substr(0, index) + input.substr(index + 1);
    if (!seen.insert(text).second) {
      continue;
    }
    if (!variantValid(text, doublePinyin, schema)) {
      continue;
    }
    result.push_back(
        {text, CorrectionKind::Extra,
         doubled ? kExtraDoubledPenalty : kExtraNeighborPenalty, 0});
  }
  return rankAndTrimKind(std::move(result), limit, doublePinyin, schema);
}

// 漏键纠错：少打一个字母。走「音节挖洞」的反查表，叠键漏打、词尾漏 g、跨音节补字母都是同一条规则。
std::vector<ScoredVariant> omissionVariants(const std::string &input, size_t limit,
                                            bool doublePinyin,
                                            const std::string &schema) {
  std::vector<ScoredVariant> result;
  // 漏键按全拼音节表判，双拼码不在这条路上（门禁也只给全拼开漏键）
  if (doublePinyin || input.size() < 2 || !validCodeKeys(input, false, schema)) {
    return result;
  }
  const SplitReach reach(input);
  const auto &holes = holeTable();
  const size_t longest = maxSyllableLength();
  std::unordered_set<std::string> seen;
  for (size_t position = input.size() + 1; position-- > 0;) {
    const size_t chunkStart = position > longest - 1 ? position - (longest - 1) : 0;
    for (size_t start = chunkStart; start <= position; ++start) {
      if (!reach.prefix[start]) {
        continue;
      }
      const size_t chunkEnd = std::min(input.size(), position + longest - 1);
      for (size_t end = chunkEnd + 1; end-- > position;) {
        if (end < input.size() && !reach.suffix[end]) {
          continue;
        }
        const std::string key = input.substr(start, position - start) + '\x01' +
                                input.substr(position, end - position);
        const auto found = holes.find(key);
        if (found == holes.end()) {
          continue;
        }
        for (char letter : found->second) {
          std::string text = input;
          text.insert(text.begin() + static_cast<std::ptrdiff_t>(position), letter);
          if (!seen.insert(text).second) {
            continue;
          }
          result.push_back(
              {text, CorrectionKind::Omission, kOmissionPenalty,
               static_cast<int>(position - start + end - position)});
        }
      }
    }
  }
  return rankAndTrimKind(std::move(result), limit, false, schema);
}

// 编码的音节数，纠错变体按它排先后；切不开时按键数算。
int syllableCountOf(const std::string &code, bool doublePinyin,
                    const std::string &schema) {
  if (doublePinyin) {
    if (doublePinyinValid(code, schema)) {
      return static_cast<int>(code.size() / 2);
    }
    return static_cast<int>(code.size());
  }
  const Split split = splitBySyllables(code);
  if (!split.syllables.empty() && split.rest.empty()) {
    return static_cast<int>(split.syllables.size());
  }
  return static_cast<int>(code.size());
}

// 按开启的种类汇总变体，去重后按「词频 - 编辑代价」排好取前几条，
// 同时保证顺序/多键/漏键的高优结果不会被弱邻键变体完全遮蔽。
std::vector<ScoredVariant> collectedVariants(const std::string &input,
                                             const CorrectionOptions &options) {
  std::vector<ScoredVariant> collected;
  auto append = [&collected](const std::vector<ScoredVariant> &more) {
    collected.insert(collected.end(), more.begin(), more.end());
  };
  // 优先收集顺序/多键/漏键，避免同码去重时被高罚分邻键先占名额
  if (options.transposition) {
    append(transpositionVariants(input, kPerKindLimit, options.doublePinyin,
                                 options.schema));
  }
  if (options.extra) {
    append(extraVariants(input, kPerKindLimit, options.doublePinyin,
                         options.schema));
  }
  if (options.omission) {
    append(omissionVariants(input, kPerKindLimit, options.doublePinyin,
                            options.schema));
  }
  if (options.neighbor) {
    append(adjacentVariants(input, kPerKindLimit, options.doublePinyin,
                            options.schema));
  }
  // 同一个码保留罚分最低的那条
  std::vector<ScoredVariant> unique;
  std::unordered_map<std::string, size_t> seenIdx;
  for (const ScoredVariant &variant : collected) {
    if (variant.code == input) {
      continue;
    }
    auto it = seenIdx.find(variant.code);
    if (it == seenIdx.end()) {
      seenIdx.emplace(variant.code, unique.size());
      unique.push_back(variant);
    } else if (variant.penalty < unique[it->second].penalty) {
      unique[it->second] = variant;
    }
  }
  if (unique.empty()) {
    return unique;
  }
  std::vector<int> counts;
  counts.reserve(unique.size());
  int fewest = 0;
  for (size_t index = 0; index < unique.size(); ++index) {
    const int count =
        syllableCountOf(unique[index].code, options.doublePinyin, options.schema);
    counts.push_back(count);
    fewest = index == 0 ? count : std::min(fewest, count);
  }
  for (size_t index = 0; index < unique.size(); ++index) {
    unique[index].penalty += kExtraSyllablePenalty * (counts[index] - fewest);
  }
  std::vector<int> weight(unique.size());
  std::vector<double> combinedScore(unique.size());
  for (size_t index = 0; index < unique.size(); ++index) {
    weight[index] = estimatedVariantWeight(unique[index].code,
                                           options.doublePinyin, options.schema);
    const double logW =
        weight[index] > 0
            ? std::log10(static_cast<double>(weight[index]) + 10.0)
            : 0.0;
    combinedScore[index] = logW - 0.55 * unique[index].penalty;
  }
  std::vector<size_t> order(unique.size());
  for (size_t index = 0; index < order.size(); ++index) {
    order[index] = index;
  }
  std::stable_sort(order.begin(), order.end(), [&](size_t a, size_t b) {
    if ((weight[a] > 0) != (weight[b] > 0)) {
      return weight[a] > 0;
    }
    if (weight[a] > 0 && weight[b] > 0) {
      if (std::fabs(combinedScore[a] - combinedScore[b]) > 1e-6) {
        return combinedScore[a] > combinedScore[b];
      }
      if (weight[a] != weight[b]) return weight[a] > weight[b];
    }
    return unique[a].penalty < unique[b].penalty;
  });
  std::vector<ScoredVariant> sorted;
  sorted.reserve(std::min(unique.size(), kProbeLimit));
  for (size_t index : order) {
    if (sorted.size() >= kProbeLimit) {
      break;
    }
    sorted.push_back(unique[index]);
  }
  return sorted;
}

// 读音里的音节，只留小写字母。
std::vector<std::string> spellingTokens(const std::string &spelling) {
  std::vector<std::string> tokens;
  std::string token;
  auto flush = [&tokens, &token] {
    if (!token.empty()) {
      tokens.push_back(token);
      token.clear();
    }
  };
  for (char ch : spelling) {
    if (ch >= 'a' && ch <= 'z') {
      token.push_back(ch);
      continue;
    }
    flush();
  }
  flush();
  return tokens;
}

std::string flattenSpelling(const std::string &spelling) {
  std::string flat;
  for (const std::string &token : spellingTokens(spelling)) {
    flat += token;
  }
  return flat;
}

bool startsWithText(const std::string &text, const std::string &prefix) {
  return text.size() >= prefix.size() && text.compare(0, prefix.size(), prefix) == 0;
}

// 读数把输入读成末音节只打了一半。
bool readsPartialTail(const std::string &spelling, const std::string &input) {
  if (spelling.empty() || input.empty()) {
    return false;
  }
  std::string flat;
  std::unordered_set<size_t> boundaries;
  for (const std::string &token : spellingTokens(spelling)) {
    flat += token;
    boundaries.insert(flat.size());
  }
  if (!startsWithText(flat, input)) {
    return false;
  }
  return boundaries.count(input.size()) == 0;
}

// 读音读完后，输入剩余部分还能按音节读下去。
bool coversWithReadableTail(const std::string &spelling, const std::string &input) {
  const std::string flat = flattenSpelling(spelling);
  if (flat.empty() || input.size() <= flat.size() || !startsWithText(input, flat)) {
    return false;
  }
  const std::string rest = input.substr(flat.size());
  const std::unordered_set<std::string> &syllables = syllableSet();
  const std::unordered_set<std::string> &prefixes = syllablePrefixes();
  std::vector<bool> reachable(rest.size() + 1, false);
  reachable[0] = true;
  for (size_t index = 0; index < rest.size(); ++index) {
    if (!reachable[index]) {
      continue;
    }
    const std::string tail = rest.substr(index);
    if (prefixes.count(tail) != 0 && syllables.count(tail) == 0) {
      return true;
    }
    const size_t span = std::min(maxSyllableLength(), rest.size() - index);
    for (size_t length = 1; length <= span; ++length) {
      if (syllables.count(rest.substr(index, length)) != 0) {
        reachable[index + length] = true;
      }
    }
  }
  return reachable[rest.size()];
}

// 输入是读音的简拼：前面几个音节取首字母、后面整个打。
bool readsAsAbbreviation(const std::string &spelling, const std::string &input) {
  if (input.empty()) {
    return false;
  }
  const std::vector<std::string> tokens = spellingTokens(spelling);
  if (tokens.empty()) {
    return false;
  }
  // 每个音节取能对上的最长一段，记下这一段是不是整个音节
  std::vector<bool> abbreviated;
  std::vector<std::string> pieces;
  size_t index = 0;
  for (const std::string &token : tokens) {
    if (index >= input.size()) {
      break;
    }
    size_t take = 0;
    while (take < token.size() && index + take < input.size() && input[index + take] == token[take]) {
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
  bool hasFullSyllable = false;
  for (bool abbr : abbreviated) {
    if (!abbr) {
      hasFullSyllable = true;
      break;
    }
  }
  if (hasFullSyllable) {
    for (size_t position = 0; position + 1 < abbreviated.size(); ++position) {
      if (!abbreviated[position] || !abbreviated[position + 1]) continue;
      const std::string &left = pieces[position];
      const std::string &right = pieces[position + 1];
      if (left.size() <= 2 && right.size() == 1 &&
          (right[0] == 'n' || right[0] == 'g')) {
        for (char v : {'a', 'e', 'i', 'o', 'u'}) {
          if (syllableSet().count(left + v + right) != 0) {
            return false;
          }
        }
      }
    }
  }
  // 把一个未成音节的声母+元音硬拆成「声母简拼 + 零声母元音」是打错了
  // （如 zhognguo → zhe ou guan nan guo 的 zh + o、nihap → ni h a p、jintiam → jin ti a m）
  for (size_t position = 0; position + 1 < abbreviated.size(); ++position) {
    if (abbreviated[position]) {
      const std::string &next = pieces[position + 1];
      if (isSingleLetterSyllable(next)) {
        const std::string joined = pieces[position] + next;
        if (syllableSet().count(joined) != 0 || syllablePrefixes().count(joined) != 0) {
          return false;
        }
      }
    }
    if (!abbreviated[position] && abbreviated[position + 1]) {
      const std::string &next = pieces[position + 1];
      if (isSingleLetterSyllable(next) &&
          syllablePrefixes().count(pieces[position] + next) != 0) {
        return false;
      }
    }
  }
  return !abbreviated.empty();
}

}  // namespace

const std::vector<char> &neighborKeys(char key) {
  static const std::vector<char> empty;
  const auto &table = neighborTable();
  const auto found = table.find(key);
  return found == table.end() ? empty : found->second;
}

bool isNeighborLetter(char before, char after) {
  const auto &keys = neighborKeys(before);
  return std::find(keys.begin(), keys.end(), after) != keys.end();
}

double neighborDistancePenalty(char before, char after) {
  if (before == after) return 0.0;
  const auto &table = neighborDistanceTable();
  const auto it = table.find(before);
  if (it == table.end()) return 2.0;
  for (const auto &[ch, dist] : it->second) {
    if (ch == after) {
      return std::clamp(dist, 0.5, 1.25);
    }
  }
  return 2.0;
}

bool splitsAsPinyin(const std::string &input) {
  if (input.empty()) {
    return false;
  }
  return splitBySyllables(input).rest.empty();
}

bool strictPinyinSplits(const std::string &input) {
  if (input.empty()) {
    return false;
  }
  const Split split = splitBySyllables(input);
  if (!split.rest.empty()) {
    return false;
  }
  for (const std::string &syllable : split.syllables) {
    if (syllable.size() > 1 || isSingleLetterSyllable(syllable)) {
      continue;
    }
    return false;
  }
  return true;
}

bool spellingReads(const std::string &spelling, const std::string &input) {
  if (spelling.empty() || input.empty()) {
    return false;
  }
  return readsPartialTail(spelling, input) || coversWithReadableTail(spelling, input) ||
         readsAsAbbreviation(spelling, input);
}

std::vector<CorrectionVariant> correctionVariants(const std::string &input,
                                                  const CorrectionOptions &options) {
  std::vector<CorrectionVariant> out;
  for (const ScoredVariant &variant : collectedVariants(input, options)) {
    out.push_back({variant.code, variant.kind});
  }
  return out;
}

Candidates applyCorrection(const Candidates &original, const std::string &input,
                           const CorrectionOptions &options,
                           const std::function<Candidates(const std::string &code)> &probe) {
  Candidates merged = original;
  std::unordered_set<std::string> seen;
  for (const Candidate &candidate : original) {
    if (!candidate.text.empty()) {
      seen.insert(candidate.text);
    }
  }
  if (!static_cast<bool>(probe)) {
    return merged;
  }
  std::map<std::string, Candidates> cache;
  bool found = false;
  double best = 0.0;
  for (const ScoredVariant &variant : collectedVariants(input, options)) {
    if (found && variant.penalty > best + kProbePenaltySpread) {
      break;
    }
    Candidates list;
    const auto cached = cache.find(variant.code);
    if (cached != cache.end()) {
      list = cached->second;
    } else {
      list = probe(variant.code);
      cache.emplace(variant.code, list);  // 空结果也存下来，避免同一个码再探一次
    }
    if (list.empty()) {
      continue;
    }
    if (!found) {
      found = true;
      best = variant.penalty;
    }
    for (const Candidate &item : list) {
      if (item.text.empty() || !seen.insert(item.text).second) {
        continue;
      }
      Candidate candidate;
      candidate.text = item.text;
      candidate.comment = "纠:" + variant.code;
      candidate.index = -1;
      candidate.rare = false;
      merged.push_back(std::move(candidate));
    }
  }
  return merged;
}

std::string encodeNeighbors(bool unreadableOnly) {
  const auto &table = neighborTable();
  std::string out = unreadableOnly ? "~|" : "";
  bool first = true;
  for (char ch = 'a'; ch <= 'z'; ++ch) {
    const auto found = table.find(ch);
    if (found == table.end() || found->second.empty()) {
      continue;
    }
    if (!first) {
      out.push_back('|');
    }
    first = false;
    out.push_back(ch);
    out.push_back(':');
    for (char near : found->second) {
      out.push_back(near);
    }
  }
  return out;
}

std::string encodeWeightedNeighbors(bool unreadableOnly) {
  const auto &table = neighborDistanceTable();
  std::string out = unreadableOnly ? "~|" : "";
  bool first = true;
  auto emitKey = [&](char ch) {
    const auto found = table.find(ch);
    if (found == table.end() || found->second.empty()) return;
    if (!first) out.push_back('|');
    first = false;
    out.push_back(ch);
    out.push_back(':');
    bool firstNear = true;
    for (const auto &[near, dist] : found->second) {
      if (!firstNear) out.push_back(',');
      firstNear = false;
      char buf[16];
      std::snprintf(buf, sizeof(buf), "%c=%.2f", near, dist);
      out += buf;
    }
  };
  for (char ch = 'a'; ch <= 'z'; ++ch) emitKey(ch);
  emitKey(';');
  return out;
}

}  // namespace zg
