// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/syllable.h"

#include "core/text.h"

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <limits>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

namespace zg {
namespace {

// 《汉语拼音音节表》的 411 个常规音节。
const char *const kBaseSyllables[] = {
    "a", "ai", "an", "ang", "ao", "ba", "bai", "ban",
    "bang", "bao", "bei", "ben", "beng", "bi", "bian", "biao",
    "bie", "bin", "bing", "bo", "bu", "ca", "cai", "can",
    "cang", "cao", "ce", "cen", "ceng", "cha", "chai", "chan",
    "chang", "chao", "che", "chen", "cheng", "chi", "chong", "chou",
    "chu", "chua", "chuai", "chuan", "chuang", "chui", "chun", "chuo",
    "ci", "cong", "cou", "cu", "cuan", "cui", "cun", "cuo",
    "da", "dai", "dan", "dang", "dao", "de", "dei", "deng",
    "di", "dia", "dian", "diao", "die", "ding", "diu", "dong",
    "dou", "du", "duan", "dui", "dun", "duo", "e", "ei",
    "en", "eng", "er", "fa", "fan", "fang", "fei", "fen",
    "feng", "fo", "fou", "fu", "ga", "gai", "gan", "gang",
    "gao", "ge", "gei", "gen", "geng", "gong", "gou", "gu",
    "gua", "guai", "guan", "guang", "gui", "gun", "guo", "ha",
    "hai", "han", "hang", "hao", "he", "hei", "hen", "heng",
    "hm", "hong", "hou", "hu", "hua", "huai", "huan", "huang",
    "hui", "hun", "huo", "ji", "jia", "jian", "jiang", "jiao",
    "jie", "jin", "jing", "jiong", "jiu", "ju", "juan", "jue",
    "jun", "ka", "kai", "kan", "kang", "kao", "ke", "ken",
    "keng", "kong", "kou", "ku", "kua", "kuai", "kuan", "kuang",
    "kui", "kun", "kuo", "la", "lai", "lan", "lang", "lao",
    "le", "lei", "leng", "li", "lia", "lian", "liang", "liao",
    "lie", "lin", "ling", "liu", "lo", "long", "lou", "lu",
    "luan", "lue", "lun", "luo", "lv", "m", "ma", "mai",
    "man", "mang", "mao", "me", "mei", "men", "meng", "mi",
    "mian", "miao", "mie", "min", "ming", "miu", "mo", "mou",
    "mu", "n", "na", "nai", "nan", "nang", "nao", "ne",
    "nei", "nen", "neng", "ng", "ni", "nian", "niang", "niao",
    "nie", "nin", "ning", "niu", "nong", "nou", "nu", "nuan",
    "nue", "nuo", "nv", "o", "ou", "pa", "pai", "pan",
    "pang", "pao", "pei", "pen", "peng", "pi", "pian", "piao",
    "pie", "pin", "ping", "po", "pou", "pu", "qi", "qia",
    "qian", "qiang", "qiao", "qie", "qin", "qing", "qiong", "qiu",
    "qu", "quan", "que", "qun", "ran", "rang", "rao", "re",
    "ren", "reng", "ri", "rong", "rou", "ru", "ruan", "rui",
    "run", "ruo", "sa", "sai", "san", "sang", "sao", "se",
    "sen", "seng", "sha", "shai", "shan", "shang", "shao", "she",
    "shei", "shen", "sheng", "shi", "shou", "shu", "shua", "shuai",
    "shuan", "shuang", "shui", "shun", "shuo", "si", "song", "sou",
    "su", "suan", "sui", "sun", "suo", "ta", "tai", "tan",
    "tang", "tao", "te", "teng", "ti", "tian", "tiao", "tie",
    "ting", "tong", "tou", "tu", "tuan", "tui", "tun", "tuo",
    "wa", "wai", "wan", "wang", "wei", "wen", "weng", "wo",
    "wu", "xi", "xia", "xian", "xiang", "xiao", "xie", "xin",
    "xing", "xiong", "xiu", "xu", "xuan", "xue", "xun", "ya",
    "yan", "yang", "yao", "ye", "yi", "yin", "ying", "yo",
    "yong", "you", "yu", "yuan", "yue", "yun", "za", "zai",
    "zan", "zang", "zao", "ze", "zei", "zen", "zeng", "zha",
    "zhai", "zhan", "zhang", "zhao", "zhe", "zhei", "zhen", "zheng",
    "zhi", "zhong", "zhou", "zhu", "zhua", "zhuai", "zhuan", "zhuang",
    "zhui", "zhun", "zhuo", "zi", "zong", "zou", "zu", "zuan",
    "zui", "zun", "zuo",
};

// 词库里出现的非常用音节，以及 lve/nve 这种 lue/nue 的异拼。
const char *const kExtraSyllables[] = {
    "biang", "cei", "den", "fiao", "kei", "lve", "nve", "rua", "tei",
};

// 26 键全拼下 j/q/x/y 后的 ü 用 v 代替的兼容拼法。
const char *const kFullPinyinVVariants[] = {
    "jv", "jvan", "jve", "jvn",
    "qv", "qvan", "qve", "qvn",
    "xv", "xvan", "xve", "xvn",
    "yv", "yvan", "yve", "yvn",
};

// 音节分隔符。
constexpr char kSeparator = '\'';

// 双拼方案。
enum class Scheme { kXiaohe, kZiranma, kMicrosoft };

std::vector<std::string> toVector(const char *const *items, size_t count) {
  return std::vector<std::string>(items, items + count);
}

std::vector<std::string> concat(const std::vector<std::string> &head,
                                const std::vector<std::string> &tail) {
  std::vector<std::string> out = head;
  out.insert(out.end(), tail.begin(), tail.end());
  return out;
}

// 常规音节表。
const std::vector<std::string> &baseTable() {
  static const std::vector<std::string> table =
      toVector(kBaseSyllables, sizeof(kBaseSyllables) / sizeof(kBaseSyllables[0]));
  return table;
}

// 非常用音节。
const std::vector<std::string> &extraTable() {
  static const std::vector<std::string> table =
      toVector(kExtraSyllables, sizeof(kExtraSyllables) / sizeof(kExtraSyllables[0]));
  return table;
}

// 判音节合法与切分实际用的音节集合（含双拼编码用的基础与异拼表）。
const std::vector<std::string> &engineTable() {
  static const std::vector<std::string> table = concat(baseTable(), extraTable());
  return table;
}

// 26 键全拼切分与合法性用的音节集合（含 j/q/x/y+v）。
const std::vector<std::string> &fullPinyinTable() {
  static const std::vector<std::string> table = concat(
      engineTable(),
      toVector(kFullPinyinVVariants,
               sizeof(kFullPinyinVVariants) / sizeof(kFullPinyinVVariants[0])));
  return table;
}

// 音节集合、所有音节前缀、最长音节长度。
struct SyllableIndex {
  std::unordered_set<std::string> all;
  std::unordered_set<std::string> prefixes;
  // 普通话全拼分词用的真实音节集合（排除词库里不存在的 m / n / ng / hm）。
  std::unordered_set<std::string> fullPinyin;
  // 长度至少为 2 的音节真前缀（末尾半截音节，如 zhon / do / be / ten）。
  std::unordered_set<std::string> trailingPrefixes;
  size_t maxLength = 0;
};

bool isExcludedFullPinyin(const std::string &syllable) {
  return syllable == "m" || syllable == "n" || syllable == "ng" || syllable == "hm";
}

SyllableIndex buildIndex() {
  SyllableIndex index;
  for (const std::string &syllable : fullPinyinTable()) {
    index.all.insert(syllable);
    index.maxLength = std::max(index.maxLength, syllable.size());
    for (size_t length = 1; length <= syllable.size(); ++length) {
      index.prefixes.insert(syllable.substr(0, length));
    }
    if (!isExcludedFullPinyin(syllable)) {
      index.fullPinyin.insert(syllable);
    }
  }
  for (const std::string &syllable : index.fullPinyin) {
    for (size_t length = 2; length < syllable.size(); ++length) {
      const std::string prefix = syllable.substr(0, length);
      if (index.fullPinyin.count(prefix) == 0) {
        index.trailingPrefixes.insert(prefix);
      }
    }
  }
  return index;
}

const SyllableIndex &syllableIndex() {
  static const SyllableIndex index = buildIndex();
  return index;
}

bool isLowerKey(char c) { return c >= 'a' && c <= 'z'; }

bool isCodeKey(char c) { return isLowerKey(c) || c == ';'; }

std::string lowerAscii(const std::string &text) {
  std::string out = text;
  for (char &c : out) {
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  }
  return out;
}

std::string trimAscii(const std::string &text) {
  const char *const kWs = " \t\n\r\f\v";
  const size_t begin = text.find_first_not_of(kWs);
  if (begin == std::string::npos) return std::string();
  const size_t end = text.find_last_not_of(kWs);
  return text.substr(begin, end - begin + 1);
}

// 键数换算成音节数：两个键一个音节，至少算一个。
int unitsOfKeys(int keys) { return std::max(1, (keys + 1) / 2); }

int countKeyChars(const std::string &text) {
  int count = 0;
  for (char c : text) {
    if (isCodeKey(c)) ++count;
  }
  return count;
}

// 反向动态规划切分一段不含分隔符的全拼（与 Android 端 PreeditText.FullPinyinSplitter 一致）。
std::vector<std::string> fullPinyinSegment(const std::string &input) {
  if (input.empty()) return {};
  if (input.size() < 2) return {input};
  constexpr uint64_t kRawBit = uint64_t{1} << 45;
  constexpr uint64_t kNonFullBit = uint64_t{1} << 30;
  constexpr uint64_t kTokenBit = uint64_t{1} << 15;
  constexpr uint64_t kFullCost = kTokenBit;
  constexpr uint64_t kNonFullBase = kNonFullBit + kTokenBit;
  constexpr uint64_t kDigraphCost = kNonFullBase + 2;
  constexpr uint64_t kSingleInitialCost = kNonFullBase + 1;
  constexpr uint64_t kRawCost = kRawBit + kNonFullBase + 1;
  constexpr uint64_t kInf = std::numeric_limits<uint64_t>::max();

  const SyllableIndex &index = syllableIndex();
  const std::string lower = lowerAscii(input);
  const size_t n = lower.size();
  std::vector<uint64_t> dp(n + 1, 0);
  std::vector<size_t> take(n + 1, 1);

  for (size_t i = n; i-- > 0;) {
    uint64_t bestCost = kInf;
    size_t bestLen = 1;
    const size_t maxTake = std::min(index.maxLength, n - i);
    for (size_t length = maxTake; length >= 1; --length) {
      const size_t end = i + length;
      uint64_t tokenCost = kInf;
      if (length == 1) {
        const char ch = lower[i];
        if (ch == 'a' || ch == 'e' || ch == 'o') {
          tokenCost = kFullCost;
        } else if (ch >= 'a' && ch <= 'z' && ch != 'i' && ch != 'u' && ch != 'v') {
          tokenCost = kSingleInitialCost;
        } else {
          tokenCost = kRawCost;
        }
      } else {
        const std::string token = lower.substr(i, length);
        if (index.fullPinyin.count(token) != 0) {
          tokenCost = kFullCost;
        } else if (length == 2 && (token == "zh" || token == "ch" || token == "sh")) {
          tokenCost = kDigraphCost;
        } else if (end == n && index.trailingPrefixes.count(token) != 0) {
          tokenCost = kNonFullBase + static_cast<uint64_t>(length);
        }
      }
      if (tokenCost == kInf) continue;
      const uint64_t candidate = tokenCost + dp[end];
      if (candidate < bestCost) {
        bestCost = candidate;
        bestLen = length;
      }
    }
    dp[i] = bestCost;
    take[i] = bestLen;
  }

  std::vector<std::string> parts;
  size_t pos = 0;
  while (pos < n) {
    parts.push_back(input.substr(pos, take[pos]));
    pos += take[pos];
  }
  return parts;
}

// 气泡里的音节切分数，末尾半个音节也算一个。
int autoCount(const std::string &input) {
  return std::max(1, static_cast<int>(splitFullPinyin(input).size()));
}

// 声母表，按长度优先匹配。
const char *const kInitials[] = {
    "zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h",
    "j", "q", "x", "r", "z", "c", "s", "y", "w",
};

// 零声母音节。
const char *const kZeroInitials[] = {
    "a", "ai", "an", "ang", "ao", "e", "ei", "en", "eng", "er",
    "o", "ou", "m", "n", "ng", "hm",
};

// 双拼的声母键。
struct InitialKey {
  const char *initial;
  const char *key;
};

const InitialKey kInitialKeys[] = {
    {"zh", "v"},
    {"ch", "i"},
    {"sh", "u"},
};

// 一种双拼方案的韵母到键。
struct SchemeTable {
  Scheme scheme;
  std::vector<std::pair<std::string, std::string>> finals;
};

const std::vector<SchemeTable> &schemeTables() {
  static const std::vector<SchemeTable> tables = {
      {Scheme::kXiaohe,
       {{"a", "a"}, {"o", "o"}, {"e", "e"},
        {"ai", "d"}, {"ei", "w"}, {"ao", "c"}, {"ou", "z"},
        {"an", "j"}, {"en", "f"}, {"ang", "h"}, {"eng", "g"}, {"er", "r"},
        {"i", "i"}, {"ia", "x"}, {"ie", "p"}, {"iao", "n"}, {"iu", "q"},
        {"ian", "m"}, {"in", "b"}, {"iang", "l"}, {"ing", "k"}, {"iong", "s"},
        {"u", "u"}, {"ua", "x"}, {"uo", "o"}, {"uai", "k"}, {"ui", "v"},
        {"uan", "r"}, {"un", "y"}, {"uang", "l"}, {"ong", "s"},
        {"v", "v"}, {"ue", "t"}, {"ve", "t"}}},
      {Scheme::kZiranma,
       {{"a", "a"}, {"o", "o"}, {"e", "e"},
        {"ai", "l"}, {"ei", "z"}, {"ao", "k"}, {"ou", "b"},
        {"an", "j"}, {"en", "f"}, {"ang", "h"}, {"eng", "g"}, {"er", "r"},
        {"i", "i"}, {"ia", "w"}, {"ie", "x"}, {"iao", "c"}, {"iu", "q"},
        {"ian", "m"}, {"in", "n"}, {"iang", "d"}, {"ing", "y"}, {"iong", "s"},
        {"u", "u"}, {"ua", "w"}, {"uo", "o"}, {"uai", "y"}, {"ui", "v"},
        {"uan", "r"}, {"un", "p"}, {"uang", "d"}, {"ong", "s"},
        {"v", "v"}, {"ue", "t"}, {"ve", "t"}}},
      {Scheme::kMicrosoft,
       {{"a", "a"}, {"o", "o"}, {"e", "e"},
        {"ai", "l"}, {"ei", "z"}, {"ao", "k"}, {"ou", "b"},
        {"an", "j"}, {"en", "f"}, {"ang", "h"}, {"eng", "g"}, {"er", "r"},
        {"i", "i"}, {"ia", "w"}, {"ie", "x"}, {"iao", "c"}, {"iu", "q"},
        {"ian", "m"}, {"in", "n"}, {"iang", "d"}, {"ing", ";"}, {"iong", "s"},
        {"u", "u"}, {"ua", "w"}, {"uo", "o"}, {"uai", "y"}, {"ui", "v"},
        {"uan", "r"}, {"un", "p"}, {"uang", "d"}, {"ong", "s"},
        {"v", "y"}, {"ue", "t"}, {"ve", "t"}}},
  };
  return tables;
}

bool isZeroInitial(const std::string &syllable) {
  for (const char *zero : kZeroInitials) {
    if (syllable == zero) return true;
  }
  return false;
}

// 拆分声母与韵母；零声母音节返回空声母。
std::pair<std::string, std::string> splitSyllable(const std::string &syllable) {
  if (isZeroInitial(syllable)) return {"", syllable};
  for (const char *initial : kInitials) {
    const std::string head(initial);
    if (syllable.size() > head.size() && syllable.compare(0, head.size(), head) == 0) {
      return {head, syllable.substr(head.size())};
    }
  }
  return {"", syllable};
}

std::string initialKeyOf(const std::string &initial) {
  for (const InitialKey &entry : kInitialKeys) {
    if (initial == entry.initial) return entry.key;
  }
  return initial;
}

// 把一个音节编成双拼码。
std::string encodeSyllable(const std::string &syllable, const SchemeTable &table) {
  const std::pair<std::string, std::string> parts = splitSyllable(syllable);
  const std::string &initial = parts.first;
  const std::string &final = parts.second;
  std::string finalKey;
  for (const std::pair<std::string, std::string> &entry : table.finals) {
    if (final == entry.first) {
      finalKey = entry.second;
      break;
    }
  }
  const std::string &tail = finalKey.empty() ? final : finalKey;
  if (!initial.empty()) return initialKeyOf(initial) + tail;
  if (table.scheme == Scheme::kMicrosoft) return "o" + tail;
  if (final.size() == 1) return final + final;
  if (final.size() == 2) return final;
  return final.substr(0, 1) + (finalKey.empty() ? final.substr(1) : finalKey);
}

// rime 的 derive/^([jqxy])u$/$1v/ 让 ju/qu/xu/yu 多出一个派生成码（微软方案落在 y 上）。
bool derivedUToSyllable(const std::string &syllable) {
  if (syllable.size() != 2 || syllable[1] != 'u') return false;
  const char head = syllable[0];
  return head == 'j' || head == 'q' || head == 'x' || head == 'y';
}

// 各方案的双拼码到音节的反查表。
const std::vector<std::unordered_map<std::string, std::vector<std::string>>> &codeTables() {
  static const std::vector<std::unordered_map<std::string, std::vector<std::string>>> tables = [] {
    std::vector<std::unordered_map<std::string, std::vector<std::string>>> built;
    for (const SchemeTable &table : schemeTables()) {
      std::unordered_map<std::string, std::vector<std::string>> map;
      for (const std::string &syllable : engineTable()) {
        const std::string code = encodeSyllable(syllable, table);
        if (code.size() == 2) map[code].push_back(syllable);
        // 派生成码：ju / jv 这类两个码都算这个音节
        if (!derivedUToSyllable(syllable)) continue;
        const std::string derived =
            encodeSyllable(std::string(1, syllable[0]) + "v", table);
        if (derived.size() != 2 || derived == code) continue;
        std::vector<std::string> &bucket = map[derived];
        if (std::find(bucket.begin(), bucket.end(), syllable) == bucket.end()) {
          bucket.push_back(syllable);
        }
      }
      built.push_back(map);
    }
    return built;
  }();
  return tables;
}

// 所有双拼码的首键，用来判「只打了一键还想接着读」。
const std::unordered_set<char> &codeFirstKeys() {
  static const std::unordered_set<char> keys = [] {
    std::unordered_set<char> out;
    for (const auto &table : codeTables()) {
      for (const auto &entry : table) {
        if (!entry.first.empty()) out.insert(entry.first[0]);
      }
    }
    return out;
  }();
  return keys;
}

// 两键双拼码能不能解成音节。
bool decodesToSyllable(const std::string &code) {
  for (const auto &table : codeTables()) {
    if (table.count(code) != 0) return true;
  }
  return false;
}

// 双拼方案对应的 rime schema id。
std::string schemaIdOf(Scheme scheme) {
  switch (scheme) {
    case Scheme::kXiaohe:
      return "zheguang_flypy";
    case Scheme::kZiranma:
      return "zheguang_ziranma";
    case Scheme::kMicrosoft:
      return "zheguang_microsoft";
  }
  return {};
}

}  // namespace

bool isValidSyllable(const std::string &syllable) {
  return syllableIndex().all.count(syllable) != 0;
}

const std::vector<std::string> &allSyllables() { return baseTable(); }

const std::vector<std::string> &fullPinyinSyllables() { return fullPinyinTable(); }

namespace {

bool isAsciiVowel(char c) {
  const char lower = (c >= 'A' && c <= 'Z') ? static_cast<char>(c - 'A' + 'a') : c;
  return lower == 'a' || lower == 'e' || lower == 'i' || lower == 'o' ||
         lower == 'u' || lower == 'v';
}

// 判断 lue/nue 之后是否构成独立音节边界（排除 lu+ei、lu+en、lu+er 等跨音节误判）。
bool isCanonicalUeBoundary(const std::string &input, size_t after) {
  if (after >= input.size()) return true;
  const char next = (input[after] >= 'A' && input[after] <= 'Z')
                        ? static_cast<char>(input[after] - 'A' + 'a')
                        : input[after];
  if (next == 'i') return false;
  if (next == 'n' || next == 'r') {
    return after + 1 < input.size() && isAsciiVowel(input[after + 1]);
  }
  return true;
}

}  // namespace

std::string canonicalFullPinyin(const std::string &input) {
  if (input.size() < 2) {
    return input;
  }
  std::string out;
  out.reserve(input.size());
  for (size_t i = 0; i < input.size(); ++i) {
    const char ch = input[i];
    if (i + 1 < input.size() &&
        (ch == 'j' || ch == 'q' || ch == 'x' || ch == 'y' ||
         ch == 'J' || ch == 'Q' || ch == 'X' || ch == 'Y') &&
        (input[i + 1] == 'v' || input[i + 1] == 'V')) {
      out.push_back(ch);
      out.push_back(input[i + 1] == 'V' ? 'U' : 'u');
      ++i;
      continue;
    }
    if (i + 2 < input.size() &&
        (ch == 'l' || ch == 'n' || ch == 'L' || ch == 'N') &&
        (input[i + 1] == 'u' || input[i + 1] == 'U') &&
        (input[i + 2] == 'e' || input[i + 2] == 'E') &&
        isCanonicalUeBoundary(input, i + 3)) {
      out.push_back(ch);
      out.push_back(input[i + 1] == 'U' ? 'V' : 'v');
      out.push_back(input[i + 2]);
      i += 2;
      continue;
    }
    out.push_back(ch);
  }
  return out;
}

std::string normalizePinyin(const std::string &input) {
  std::string out;
  out.reserve(input.size());
  for (char c : input) {
    if (c >= 'A' && c <= 'Z') {
      out.push_back(static_cast<char>(c - 'A' + 'a'));
    } else if (c >= 'a' && c <= 'z') {
      out.push_back(c);
    }
  }
  return out;
}

std::vector<std::string> splitFullPinyin(const std::string &input) {
  if (input.find(kSeparator) == std::string::npos) return fullPinyinSegment(input);
  std::vector<std::string> parts;
  for (const std::string &group : splitKeepEmpty(input, kSeparator)) {
    if (group.empty()) continue;
    const std::vector<std::string> chunk = fullPinyinSegment(group);
    parts.insert(parts.end(), chunk.begin(), chunk.end());
  }
  return parts;
}

int fullPinyinSyllableCount(const std::string &input) {
  const std::string text = lowerAscii(trimAscii(input));
  if (text.empty()) return 0;
  if (text.find(kSeparator) == std::string::npos) return autoCount(text);
  int total = 0;
  for (const std::string &group : splitKeepEmpty(text, kSeparator)) {
    std::string normalized;
    for (char c : group) {
      if (isLowerKey(c)) normalized.push_back(c);
    }
    if (normalized.empty()) continue;
    total += autoCount(normalized);
  }
  return total;
}

int doublePinyinSyllableCount(const std::string &input) {
  const std::string text = lowerAscii(trimAscii(input));
  if (text.empty()) return 0;
  if (text.find(kSeparator) != std::string::npos) {
    int total = 0;
    for (const std::string &group : splitKeepEmpty(text, kSeparator)) {
      if (group.empty()) continue;
      total += unitsOfKeys(countKeyChars(group));
    }
    return total;
  }
  return unitsOfKeys(countKeyChars(text));
}

bool isSingleSyllable(const std::string &input, bool doublePinyin) {
  if (!doublePinyin) {
    const std::vector<std::string> parts = splitFullPinyin(input);
    return parts.size() == 1 && isValidSyllable(parts[0]);
  }
  std::string code;
  for (char c : lowerAscii(input)) {
    if (isCodeKey(c)) code.push_back(c);
  }
  return code.size() == 2 && decodesToSyllable(code);
}

bool isPinyinInitial(const std::string &text) {
  if (text.empty()) {
    return false;
  }
  for (const char *initial : kInitials) {
    if (text == initial) {
      return true;
    }
  }
  return false;
}

std::string syllableInitial(const std::string &syllable) {
  return splitSyllable(lowerAscii(trimAscii(syllable))).first;
}

bool isSyllablePrefix(const std::string &text) {
  return !text.empty() && syllableIndex().prefixes.count(text) != 0;
}

std::string encodeDoublePinyin(const std::string &syllable,
                               const std::string &schemaId) {
  for (const SchemeTable &table : schemeTables()) {
    if (schemaIdOf(table.scheme) == schemaId) {
      return encodeSyllable(syllable, table);
    }
  }
  return {};
}

std::vector<std::string> doublePinyinSyllablesOf(const std::string &code,
                                                 const std::string &schemaId) {
  const std::vector<std::unordered_map<std::string, std::vector<std::string>>>
      &tables = codeTables();
  size_t index = 0;
  for (const SchemeTable &table : schemeTables()) {
    if (schemaIdOf(table.scheme) == schemaId) {
      const auto found = tables[index].find(lowerAscii(code));
      if (found == tables[index].end()) return {};
      return found->second;
    }
    ++index;
  }
  return {};
}

std::vector<std::vector<std::string>> fullPinyinSegmentations(
    const std::string &input, size_t limit) {
  if (input.empty() || limit == 0) return {};
  const SyllableIndex &index = syllableIndex();
  const size_t size = input.size();
  std::vector<char> canEnd(size + 1, 0);
  canEnd[size] = 1;
  for (size_t at = size; at-- > 0;) {
    const size_t maxLen = std::min(index.maxLength, size - at);
    for (size_t len = 1; len <= maxLen; ++len) {
      if (canEnd[at + len] && index.all.count(input.substr(at, len)) != 0) {
        canEnd[at] = 1;
        break;
      }
    }
  }
  if (!canEnd[0]) return {};
  std::vector<std::vector<std::string>> out;
  std::vector<std::string> current;
  auto dfs = [&](auto &self, size_t at) -> void {
    if (out.size() >= limit) return;
    if (at == size) {
      out.push_back(current);
      return;
    }
    const size_t maxLen = std::min(index.maxLength, size - at);
    for (size_t len = maxLen; len >= 1; --len) {
      if (out.size() >= limit) return;
      if (!canEnd[at + len]) continue;
      const std::string part = input.substr(at, len);
      if (index.all.count(part) == 0) continue;
      current.push_back(part);
      self(self, at + len);
      current.pop_back();
    }
  };
  dfs(dfs, 0);
  return out;
}

bool readsDoublePinyin(const std::string &input, const std::string &schemaId) {
  const std::vector<std::unordered_map<std::string, std::vector<std::string>>>
      &tables = codeTables();
  size_t found = tables.size();
  size_t index = 0;
  for (const SchemeTable &table : schemeTables()) {
    if (schemaIdOf(table.scheme) == schemaId) {
      found = index;
      break;
    }
    ++index;
  }
  if (found == tables.size()) {
    return false;
  }
  const auto &map = tables[found];
  const std::string text = lowerAscii(trimAscii(input));
  if (text.empty()) {
    return false;
  }
  bool any = false;
  for (const std::string &group : splitKeepEmpty(text, kSeparator)) {
    std::string code;
    for (char c : group) {
      if (isCodeKey(c)) code.push_back(c);
    }
    if (code.empty()) {
      continue;
    }
    // 半个音节的尾巴按读不通算
    if (code.size() % 2 != 0) {
      return false;
    }
    for (size_t at = 0; at < code.size(); at += 2) {
      if (map.count(code.substr(at, 2)) == 0) {
        return false;
      }
    }
    any = true;
  }
  return any;
}

bool doublePinyinReads(const std::string &input) {
  std::string code;
  for (char c : lowerAscii(input)) {
    if (isCodeKey(c)) code.push_back(c);
  }
  if (code.empty()) {
    return false;
  }
  // 末尾那半个音节不算错，只看前面成对的部分
  if (code.size() == 1) {
    return codeFirstKeys().count(code[0]) != 0;
  }
  const size_t paired = code.size() % 2 == 0 ? code.size() : code.size() - 1;
  for (size_t at = 0; at < paired; at += 2) {
    if (!decodesToSyllable(code.substr(at, 2))) {
      return false;
    }
  }
  return true;
}

namespace {

std::string formatAsciiCodeChunk(const std::string &chunk, bool doublePinyin) {
  if (chunk.empty()) {
    return {};
  }
  const bool trailingSep = chunk.back() == '\'' || chunk.back() == ' ';
  std::vector<std::string> rawParts;
  std::string current;
  for (char c : chunk) {
    if (c == '\'' || c == ' ') {
      if (!current.empty()) {
        rawParts.push_back(std::move(current));
        current.clear();
      }
    } else {
      current.push_back(c);
    }
  }
  if (!current.empty()) {
    rawParts.push_back(std::move(current));
  }
  std::vector<std::string> parts;
  for (const std::string &part : rawParts) {
    if (doublePinyin) {
      if (part.size() <= 2) {
        parts.push_back(part);
      } else {
        for (size_t i = 0; i < part.size(); i += 2) {
          parts.push_back(part.substr(i, std::min<size_t>(2, part.size() - i)));
        }
      }
    } else {
      const std::string lower = lowerAscii(part);
      if (lower.size() <= 1) {
        parts.push_back(part);
      } else {
        const auto split = splitFullPinyin(lower);
        if (split.size() > 1) {
          size_t offset = 0;
          for (const auto &syl : split) {
            parts.push_back(part.substr(offset, std::min(syl.size(), part.size() - offset)));
            offset += syl.size();
          }
          if (offset < part.size()) {
            parts.push_back(part.substr(offset));
          }
        } else {
          parts.push_back(part);
        }
      }
    }
  }
  std::string out;
  for (size_t i = 0; i < parts.size(); ++i) {
    if (i > 0) {
      out.push_back('\'');
    }
    out += parts[i];
  }
  if (trailingSep && !out.empty() && out.back() != '\'') {
    out.push_back('\'');
  }
  return out;
}

}  // namespace

std::string formatPreedit(const std::string &rimePreedit,
                          const std::string &input, bool doublePinyin,
                          bool latinMode) {
  if (latinMode) {
    std::string out;
    out.reserve(input.size());
    for (char c : input) {
      if (c != '\'' && c != ' ') {
        out.push_back(c);
      }
    }
    return out;
  }
  const std::string &source = rimePreedit.empty() ? input : rimePreedit;
  if (source.empty()) {
    return {};
  }
  const size_t prefixEnd = selectedPreeditEnd(source);
  if (prefixEnd == 0) {
    return formatAsciiCodeChunk(source, doublePinyin);
  }
  return source.substr(0, prefixEnd) +
         formatAsciiCodeChunk(source.substr(prefixEnd), doublePinyin);
}

std::string formatWubiPreedit(const std::string &rimePreedit,
                              const std::string &input) {
  return rimePreedit.empty() ? input : rimePreedit;
}

bool strictSplits(const std::string &input) {
  if (input.empty()) {
    return false;
  }
  static const std::unordered_set<std::string> kFullSet = [] {
    std::unordered_set<std::string> s;
    for (const auto &syl : fullPinyinSyllables()) {
      s.insert(syl);
    }
    return s;
  }();
  static const size_t kMaxLen = [] {
    size_t m = 1;
    for (const auto &syl : fullPinyinSyllables()) {
      m = std::max(m, syl.size());
    }
    return m;
  }();
  std::vector<char> dp(input.size() + 1, 0);
  dp[0] = 1;
  for (size_t i = 0; i < input.size(); ++i) {
    if (!dp[i]) continue;
    const size_t maxSpan = std::min(kMaxLen, input.size() - i);
    for (size_t len = 1; len <= maxSpan; ++len) {
      const std::string piece = input.substr(i, len);
      if (len == 1 && piece != "a" && piece != "e" && piece != "o") {
        continue;
      }
      if (kFullSet.count(piece) > 0) {
        dp[i + len] = 1;
      }
    }
  }
  return dp[input.size()] != 0;
}

std::string nineKeyCode(const std::string &syllable) {
  static constexpr char kMap[26] = {
      '2', '2', '2',       // a b c
      '3', '3', '3',       // d e f
      '4', '4', '4',       // g h i
      '5', '5', '5',       // j k l
      '6', '6', '6',       // m n o
      '7', '7', '7', '7',  // p q r s
      '8', '8', '8',       // t u v
      '9', '9', '9', '9',  // w x y z
  };
  std::string out;
  out.reserve(syllable.size());
  for (char raw : syllable) {
    char c = raw;
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    if (c >= 'a' && c <= 'z') {
      out.push_back(kMap[c - 'a']);
    }
  }
  return out;
}

std::string nineKeyDigits(const std::vector<std::string> &syllables) {
  std::string out;
  for (const auto &syl : syllables) {
    const std::string digits = nineKeyCode(syl);
    if (digits.empty()) return {};
    out += digits;
  }
  return out;
}

}  // namespace zg
