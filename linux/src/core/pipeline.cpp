// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/pipeline.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <set>
#include <string>
#include <system_error>
#include <unordered_map>
#include <utility>
#include <vector>

#include "core/backspace_demote.h"
#include "core/code_weights.h"
#include "core/correction.h"
#include "core/correction_gate.h"
#include "core/english_learned.h"
#include "core/han_variant.h"
#include "core/mixed.h"
#include "core/paths.h"
#include "core/rare_chars.h"
#include "core/sentence_guess_engine.h"
#include "core/sentence_guess_scorer.h"
#include "core/shape.h"
#include "core/syllable.h"
#include "core/symbols.h"
#include "core/user_words.h"
#include "core/word_pairs.h"
#include "core/wordset.h"
#include "core/text.h"

namespace zg {
namespace {

bool g_prepared = false;

// 先查上文搭配，再为词库外的短句补一个同音字。三字以上要求完整组合能在词库中查到。
void appendCompletions(std::vector<std::string> &texts, const Candidates &words,
                       const std::vector<std::string> &syllables, const AssembleOptions &options,
                       size_t limit) {
  const size_t n = syllables.size();
  const auto &dict = WordSet::instance();
  const auto &readings = CharReadings::instance();
  const auto &variants = HanVariant::instance();
  const auto original = texts.front();
  if (n < 2 || n > 6 || options.precedingContext.empty() || texts.size() >= limit ||
      words.front().index < 0 || UserWords::instance().contains(original)) return;

  auto add = [&](const std::string &text) {
    if (texts.size() >= limit || options.blocked.count(text) ||
        std::find(texts.begin(), texts.end(), text) != texts.end()) return;
    const auto display = options.traditional ? variants.toTraditional(text) : text;
    if (options.blocked.count(display)) return;
    for (const auto &item : words) {
      if (item.text == display || item.text == text) return;
    }
    texts.push_back(text);
  };
  const auto matches = WordPairs::instance().evidenceFor(options.precedingContext, {});
  for (const auto &[word, score] : matches) {
    const auto parts = utf8Split(word);
    if (parts.size() != n) continue;
    size_t i = 0;
    while (i < n && dict.hasReading(parts[i], syllables[i])) ++i;
    if (i == n) add(word);
  }
  if (dict.contains(original) || texts.size() >= limit) return;
  const auto chars = utf8Split(original);
  if (chars.size() != n) return;
  const auto locked = computeGuessProtectedMask(chars);
  std::vector<std::vector<std::string>> alternatives;
  for (const auto &syllable : syllables) {
    alternatives.push_back(readings.topCharsForSyllable(syllable, 6));
  }
  for (size_t rank = 0; rank < 6 && texts.size() < limit; ++rank) {
    for (size_t i = 0; i < n && texts.size() < limit; ++i) {
      if (locked[i] || rank >= alternatives[i].size()) continue;
      const auto &ch = alternatives[i][rank];
      if (ch == chars[i]) continue;
      std::string text;
      for (size_t j = 0; j < n; ++j) text += j == i ? ch : chars[j];
      if (n > 2 && !dict.contains(text)) continue;
      add(text);
    }
  }
}

// 原候选保留 Rime 下标。新补出的整句沿用完整读音，走直接上屏路径。
void rankHomophones(Candidates &words, const std::string &code, const std::string &schema,
                    const AssembleOptions &options, const std::set<std::string> &pinned) {
  if (code.size() < 2 || words.empty()) return;
  const auto &first = words.front();
  if (first.comment.empty() || first.corrected || pinned.count(first.text)) return;
  const auto syllables = split(first.comment, ' ');
  const size_t length = syllables.size();
  if (length == 0 || length > kGuessMaxCandidateChars ||
      (length < 3 && options.precedingContext.empty())) return;
  std::string encoded;
  for (const auto &syl : syllables) {
    if (syl.empty()) return;
    encoded += options.doublePinyin ? encodeDoublePinyin(syl, schema) : syl;
  }
  if (encoded != code) return;

  std::vector<size_t> slots;
  std::vector<std::string> texts;
  const auto &variants = HanVariant::instance();
  const size_t limit = std::clamp<size_t>(64 / length, 2, 8);
  for (size_t i = 0; i < std::min<size_t>(words.size(), 24) && slots.size() < limit; ++i) {
    const auto &item = words[i];
    if (pinned.count(item.text)) break;
    if (item.corrected || item.rare || item.comment != first.comment ||
        hanCount(item.text) != static_cast<int>(length) || utf8Length(item.text) != length) {
      if (i == 0) return;
      continue;
    }
    slots.push_back(i);
    texts.push_back(variants.toSimplified(item.text));
  }
  const size_t nativeCount = slots.size();
  if (nativeCount == 0) return;
  if (pinned.empty()) appendCompletions(texts, words, syllables, options, limit);
  if (texts.size() < 2) return;
  auto scores = OnnxSentenceGuessRunner::rankCandidates(options.precedingContext, texts);
  if (scores.size() != texts.size()) return;
  for (float score : scores) {
    if (!std::isfinite(score)) return;
  }
  if (texts.size() > nativeCount) {
    const auto boundary = scores.begin() + nativeCount;
    const auto best = std::max_element(boundary, scores.end());
    const float original = *std::max_element(scores.begin(), boundary);
    // 补词缺少引擎词频支持，必须明显胜过所有原候选，且自身得分足够高。
    if (*best >= -6.5f && (*best - original) * length > 2.0f) {
      const auto &text = texts[static_cast<size_t>(best - scores.begin())];
      const auto display = options.traditional ? variants.toTraditional(text) : text;
      words.insert(words.begin(), Candidate{display, first.comment});
      return;
    }
  }

  // 与 Android CandidateReranker 一致。首选稳定时再排二、三位，换首选时保留原首选作备选。
  const bool hasContext = !options.precedingContext.empty();
  const size_t positions = hasContext ? std::min<size_t>(3, slots.size() - 1) : 1;
  for (size_t pos = 0; pos < positions; ++pos) {
    size_t best = pos;
    float lead = hasContext ? 0.65f : 1.6f;
    const float penalty = pos == 0 && hasContext ? 0.25f : 0.35f;
    for (size_t i = pos + 1; i < slots.size(); ++i) {
      const size_t distance = pos == 0 && length == 1 ? std::min<size_t>(i, 4) : i - pos;
      const float gain = (scores[i] - scores[pos]) * length - penalty * distance;
      if (gain > lead) {
        best = i;
        lead = gain;
      }
    }
    if (best == pos) continue;
    for (size_t i = best; i > pos; --i) {
      std::swap(words[slots[i]], words[slots[i - 1]]);
      std::swap(scores[i], scores[i - 1]);
    }
    if (pos == 0) break;
  }
}

std::string baseReadingOf(const Candidates &raw) {
  if (raw.empty()) {
    return {};
  }
  const Candidates words = splitEmoji(raw).words;
  // 拉丁候选与自定义短语表候选没有拼音拼写，跳过它们取第一条带拼写的中文候选读音
  for (const auto &item : words) {
    if (!isLatinText(item.text) && !item.comment.empty()) {
      return item.comment;
    }
  }
  return words.empty() ? raw.front().comment : words.front().comment;
}

bool hasLatinBase(const Candidates &raw) {
  for (const auto &item : raw) {
    bool allLatin = !item.text.empty();
    for (const auto &ch : utf8Split(item.text)) {
      const uint32_t cp = utf8Codepoint(ch);
      if (!isLatinAlpha(cp)) {
        allLatin = false;
        break;
      }
    }
    if (allLatin) {
      return true;
    }
  }
  return false;
}

/** 输入是否只含一段连续字母（没有分隔符把多段字母隔开）。 */
bool hasOnlySingleLetterGroup(const std::string &input) {
  bool inLetters = false;
  bool ended = false;
  for (char ch : input) {
    const bool isLetter = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
    if (isLetter) {
      if (ended) {
        return false;
      }
      inLetters = true;
    } else if (inLetters) {
      ended = true;
    }
  }
  return inLetters;
}

/** 生僻字候选接在最后：整段追加，已出现过的词不重复。 */
void appendRareChars(Candidates *items, const std::string &input,
                     bool doublePinyin, const std::string &schemaId) {
  std::vector<std::string> syllables;
  if (doublePinyin) {
    if (!isSingleSyllable(input, true)) {
      return;
    }
    // 微软双拼用 `;` 表示 ing，需保留 `;` 再按当前双拼方案解成全拼音节
    std::string code;
    for (char ch : input) {
      if (ch >= 'A' && ch <= 'Z') {
        code.push_back(static_cast<char>(ch - 'A' + 'a'));
      } else if ((ch >= 'a' && ch <= 'z') || ch == ';') {
        code.push_back(ch);
      }
    }
    if (code.size() != 2) {
      return;
    }
    for (const auto &syl : doublePinyinSyllablesOf(code, schemaId)) {
      syllables.push_back(canonicalFullPinyin(syl));
    }
  } else {
    const std::string syllable = canonicalFullPinyin(asciiLetters(input));
    if (syllable.empty()) {
      return;
    }
    // 兼容生僻字表里存在但常规音节表未收的音节（如 nun / hng）
    if (isSingleSyllable(input, false) ||
        (hasOnlySingleLetterGroup(input) &&
         RareChars::instance().hasSyllable(syllable))) {
      syllables.push_back(syllable);
    }
  }
  if (syllables.empty()) {
    return;
  }
  std::set<std::string> seen;
  for (const auto &item : *items) {
    seen.insert(item.text);
  }
  for (const auto &syllable : syllables) {
    for (const auto &ch : RareChars::instance().charsOf(syllable)) {
      if (!seen.insert(ch).second) {
        continue;
      }
      Candidate candidate;
      candidate.text = ch;
      candidate.index = -1;
      candidate.rare = true;
      items->push_back(std::move(candidate));
    }
  }
}

/** 整串编码读完没有：全拼按严格音节切，双拼按两键一个音节的键数算。 */
bool codeComplete(const std::string &input, bool doublePinyin) {
  const std::string letters = asciiLetters(input);
  if (letters.empty()) {
    return false;
  }
  if (doublePinyin) {
    return letters.size() % 2 == 0;
  }
  return strictPinyinSplits(letters);
}

/** 符号候选摆在第二位：第一位留给引擎自己的首选，已经在候选里就不动。 */
Candidates insertSymbol(Candidates items, const std::string &symbol) {
  if (symbol.empty()) {
    return items;
  }
  for (const auto &item : items) {
    if (item.text == symbol) {
      return items;
    }
  }
  Candidate candidate;
  candidate.text = symbol;
  candidate.index = -1;
  const auto at = items.empty() ? items.begin() : items.begin() + 1;
  items.insert(at, std::move(candidate));
  return items;
}

// 以常用三字结尾或句内搭配和词典的共同证据调整末字。
// 例如「看自己 + 吧」有搭配且「自己吧」成词，「一把」则保留量词。
std::string preferredEnding(const std::vector<std::string> &chars,
                            const std::string &syllable) {
  const auto &dict = WordSet::instance();
  const auto &original = chars.back();
  const auto common = CharReadings::instance().topCharsForSyllable(syllable, 1);
  if (common.empty() || common.front() == original ||
      dict.weightOf(common.front()) <= dict.weightOf(original)) {
    return {};
  }
  const size_t n = chars.size();
  const std::string suffix = chars[n - 3] + chars[n - 2];
  const int endingWeight = dict.weightOf(suffix + common.front());
  if (!endingWeight || dict.contains(chars[n - 2] + original)) {
    return {};
  }
  const auto evidence = WordPairs::instance().evidenceFor(chars[n - 4] + suffix, {});
  const bool knownEnding = endingWeight >= 300 && !dict.contains(suffix + original);
  if ((knownEnding || evidence.count(common.front())) && !evidence.count(original)) {
    return common.front();
  }
  return {};
}

// 双拼整句中的低频词也可能是合法邻键误打。只放行同首字、同声母、
// 仅韵母键相邻且词频显著占优的一个替换，保留原句供选择。
bool correctRarePair(std::vector<std::string> &chars,
                     std::vector<std::string> &syllables,
                     const std::string &code, const std::string &schema,
                     int ratio) {
  const auto &dict = WordSet::instance();
  const auto &readings = CharReadings::instance();
  const auto protectedMask = computeGuessProtectedMask(chars);
  for (size_t i = 1; i + 1 < chars.size(); ++i) {
    if (protectedMask[i - 1] || protectedMask[i]) continue;
    const std::string pair = chars[i - 1] + chars[i];
    const int weight = dict.weightOf(pair);
    if (weight <= 0 || weight >= 300 || UserWords::instance().contains(pair) ||
        dict.contains(chars[i] + chars[i + 1])) {
      continue;
    }
    // 等到右文能够支持分词再纠正，避免仅凭「明天」的高词频改掉「明廷的历史」。
    const bool rightWord = i + 2 < chars.size() &&
        dict.weightOf(chars[i + 1] + chars[i + 2]) >= 1000;
    const auto minWeight = static_cast<uint64_t>(std::max(10000, weight * ratio));
    std::string bestChar;
    std::string bestSyllable;
    uint64_t bestWeight = 0;
    std::string altCode = code.substr(2 * i, 2);
    for (char key : neighborKeys(code[2 * i + 1])) {
      altCode[1] = key;
      for (const auto &alt : doublePinyinSyllablesOf(altCode, schema)) {
        const auto words = readings.wordsForSyllables(syllables[i - 1] + " " + alt, 1);
        if (words.empty() || words.front().weight < minWeight ||
            words.front().weight <= bestWeight) continue;
        const auto &word = words.front().word;
        if (!startsWith(word, chars[i - 1]) || word == pair) continue;
        if (!rightWord && !dict.contains(word + chars[i + 1])) continue;
        bestChar = word.substr(chars[i - 1].size());
        bestSyllable = alt;
        bestWeight = words.front().weight;
      }
    }
    if (!bestChar.empty()) {
      chars[i] = bestChar;
      syllables[i] = bestSyllable;
      return true;
    }
  }
  return false;
}

// 两个常用词只差一个同音字时，保留一条用户反复选过的读法作为备选。
// 在整句上替换一个字，原句的下标与其他位置的选字均沿用引擎结果。
void addLearnedAlternative(Candidates &words, const std::vector<std::string> &chars,
                           const std::vector<std::string> &syllables) {
  const auto &users = UserWords::instance();
  const auto &dict = WordSet::instance();
  const auto locked = computeGuessProtectedMask(chars);
  for (size_t i = 1; i < chars.size(); ++i) {
    if (locked[i - 1] && locked[i]) continue;
    const auto original = chars[i - 1] + chars[i];
    const int weight = dict.weightOf(original);
    if (weight < 300) continue;
    const auto key = syllables[i - 1] + " " + syllables[i];
    for (const auto &alt : CharReadings::instance().wordsForSyllables(key)) {
      if (alt.word == original || alt.weight * 4 < static_cast<uint64_t>(weight) ||
          !users.hasRepeatedSelection(alt.word, key)) continue;
      const auto pair = utf8Split(alt.word);
      const bool changeFirst = pair[0] != chars[i - 1];
      const bool changeLast = pair[1] != chars[i];
      if (changeFirst == changeLast || locked[changeFirst ? i - 1 : i]) continue;
      std::string text;
      for (size_t j = 0; j < chars.size(); ++j) {
        if (j == i - 1) text += alt.word;
        else if (j != i) text += chars[j];
      }
      if (std::none_of(words.begin(), words.end(), [&](const Candidate &item) {
            return item.text == text;
          })) {
        words.insert(words.begin() + 1, Candidate{text, words.front().comment});
      }
      return;
    }
  }
}

void refineSentence(Candidates &words, const std::string &code,
                    const AssembleOptions &options) {
  if (words.empty() || !options.priorityWords.empty() ||
      !CharReadings::instance().loaded()) return;
  const auto &top = words.front();
  if (top.corrected || top.comment.empty() || top.index < 0) return;
  auto syllables = split(top.comment, ' ');
  if (syllables.size() < 4 || syllables.size() > kGuessMaxCandidateChars ||
      hanCount(top.text) != static_cast<int>(syllables.size())) return;
  const auto &variants = HanVariant::instance();
  const std::string simplified = variants.toSimplified(top.text);
  auto chars = utf8Split(simplified);
  if (chars.size() != syllables.size() || WordSet::instance().contains(simplified) ||
      UserWords::instance().contains(simplified)) return;

  // 排除简拼、末音节未打完、模糊音与部分覆盖的候选。
  std::string encoded;
  for (const auto &syl : syllables) {
    encoded += options.doublePinyin ? encodeDoublePinyin(syl, options.schema) : syl;
  }
  if (encoded != code || (options.doublePinyin && code.size() != 2 * chars.size())) return;

  const auto ending = preferredEnding(chars, syllables.back());
  if (!ending.empty()) chars.back() = ending;
  const int ratio = correctionLeadRatio(options.correctionStrength);
  const bool corrected = options.doublePinyin && options.correction && options.neighbor &&
      ratio > 0 && correctRarePair(chars, syllables, code, options.schema, ratio);
  if (!corrected && ending.empty()) {
    if (simplified == top.text) addLearnedAlternative(words, chars, syllables);
    return;
  }

  Candidate candidate;
  candidate.corrected = corrected;
  for (size_t i = 0; i < chars.size(); ++i) {
    candidate.text += chars[i];
    if (i) candidate.comment += ' ';
    candidate.comment += syllables[i];
  }
  if (simplified != top.text) candidate.text = variants.toTraditional(candidate.text);
  if (candidate.text == top.text) return;
  const auto hit = std::find_if(words.begin(), words.end(), [&](const Candidate &item) {
    return item.text == candidate.text;
  });
  if (hit != words.end()) {
    std::rotate(words.begin(), hit, hit + 1);
  } else {
    words.insert(words.begin(), std::move(candidate));
  }
}

// 同步表和置顶索引都可能重放一次误选。仅在末字打断常用词、同音原句
// 可以补回完整词时，让原句先出；历史记录仍在候选中供再次选择。
void preferCompleteEnding(Candidates &words, int expected) {
  if (expected < 4 || words.size() < 2 || !words.front().comment.empty()) return;
  const auto &dict = WordSet::instance();
  const auto &users = UserWords::instance();
  const auto &text = words.front().text;
  if (dict.contains(text) || !users.contains(text)) return;
  const auto chars = utf8Split(text);
  if (chars.size() != static_cast<size_t>(expected)) return;
  const auto &last = chars.back();
  const auto &previous = chars[chars.size() - 2];
  if (dict.contains(previous + last)) return;
  const auto prefix = text.substr(0, text.size() - last.size());
  for (auto it = words.begin() + 1; it != words.end(); ++it) {
    if (it->corrected || it->comment.empty() || !startsWith(it->text, prefix) ||
        utf8Length(it->text) != chars.size() || !users.isOneOffSentence(text, it->comment)) {
      continue;
    }
    const auto ending = previous + it->text.substr(prefix.size());
    if (dict.weightOf(ending) >= 300 &&
        dict.weightOf(chars[chars.size() - 3] + ending) >= 300) {
      std::rotate(words.begin(), it, it + 1);
      return;
    }
  }
}

/** 变体编码的罚分：越小越可信；比最少音节多出来的音节再加一档。 */
double variantPenalty(CorrectionKind kind, const std::string &code,
                      int fewestSyllables, bool doublePinyin) {
  double penalty = 2.0;
  switch (kind) {
    case CorrectionKind::Transposition:
      penalty = 1.5;
      break;
    case CorrectionKind::Neighbor:
      penalty = 1.8;
      break;
    case CorrectionKind::Extra:
      penalty = 2.0;
      break;
    case CorrectionKind::Omission:
      penalty = 2.4;
      break;
  }
  const int syllables = expectedSyllables(code, doublePinyin);
  if (syllables > fewestSyllables) {
    penalty += 0.4 * (syllables - fewestSyllables);
  }
  return penalty;
}

/** 按这次该试的错法探测变体，收进来的词标上来源编码与罚分。 */
Candidates correctionCandidates(const std::string &input,
                                const AssembleOptions &options,
                                const CorrectionPlan &plan,
                                const ProbeFn &probe,
                                const std::set<std::string> &seen,
                                int minWeight = 0,
                                std::string *bestCode = nullptr) {
  struct Bucket {
    double penalty;
    std::string code;
    Candidates items;
  };
  std::vector<Bucket> collected;
  CorrectionOptions correction;
  correction.neighbor = options.neighbor;
  correction.transposition = options.transposition;
  correction.extra = options.extra;
  correction.omission = options.omission;
  correction.doublePinyin = options.doublePinyin;
  std::set<std::string> known = seen;
  const auto variants = correctionVariants(input, correction);
  int fewestSyllables = expectedSyllables(input, options.doublePinyin);
  for (const auto &variant : variants) {
    const int syllables = expectedSyllables(variant.code, options.doublePinyin);
    if (syllables < fewestSyllables) {
      fewestSyllables = syllables;
    }
  }
  const CodeWeights &weights = CodeWeights::instance();
  for (const auto &variant : variants) {
    if (plan.kinds.count(variant.kind) == 0) {
      continue;
    }
    if (minWeight > 0 && weights.weightOf(variant.code) < minWeight) {
      continue;
    }
    Candidates bucket;
    for (auto candidate : probe(variant.code)) {
      // 表情候选不能冒到纠错结果的前面，交给挂载那一步处理
      if (isEmoji(candidate.text)) {
        continue;
      }
      candidate.comment = "纠:" + variant.code;
      candidate.index = -1;
      if (!known.insert(candidate.text).second) {
        continue;
      }
      bucket.push_back(std::move(candidate));
    }
    if (!bucket.empty()) {
      collected.push_back(
          {variantPenalty(variant.kind, variant.code, fewestSyllables,
                          options.doublePinyin),
           variant.code, std::move(bucket)});
    }
  }
  // 罚分小的变体排在前面，同分保持生成顺序
  std::stable_sort(collected.begin(), collected.end(),
                   [](const Bucket &left, const Bucket &right) {
                     return left.penalty < right.penalty;
                   });
  if (bestCode != nullptr && !collected.empty()) {
    *bestCode = collected.front().code;
  }
  Candidates result;
  for (auto &entry : collected) {
    for (auto &candidate : entry.items) {
      result.push_back(std::move(candidate));
    }
  }
  return result;
}

}  // namespace

void preparePipeline(const std::string &dataDir, const std::string &sharedDir) {
  if (g_prepared) {
    return;
  }
  g_prepared = true;
  OnnxSentenceGuessRunner::loadBundledReranker(sharedDir);
  // 每张表单独找：用户目录缺哪张就回落系统目录那张（旧安装缺 symbol_names.tsv，
  // 以前整套都按用户目录读，符号名一个也加载不上，逗号、句号、上下左右打不出符号）
  HanVariant::instance().load(dataFile(dataDir, "han_t2s.tsv.gz"),
                              dataFile(dataDir, "han_s2t.tsv.gz"));
  RareChars::instance().load(dataFile(dataDir, "rare_chars.tsv.gz"));
  if (!SymbolNames::instance().load(dataFile(dataDir, "symbol_names.tsv"))) {
    std::fprintf(stderr, "晢珖：找不到符号名表 symbol_names.tsv，快速打符号不可用\n");
  }
  // 词库文件只读一次磁盘，共享正文依次构建词表与读音词频表
  const std::string dictData =
      readTextFile(sharedDir + "/zheguang_pinyin_26.dict.yaml");
  WordSet::instance().loadFromBuffer(dictData);
  CodeWeights::instance().loadFromBuffer(dictData);
  CharReadings::instance().loadFromDictBuffer(dictData);
  // 用户词库（手动词 / 学习词 / 导入的用户词库）用于候选置顶
  const std::string userDict = homeDir() +
#ifdef _WIN32
      "\\data\\userdict";
#else
      "/data/userdict";
#endif
  std::error_code ec;
  const std::string resolvedUserDict =
      (dataDir == systemDataDir() &&
       !std::filesystem::exists(utf8Path(dataDir + "/userdict"), ec))
          ? userDict
          : (dataDir + "/userdict");
  UserWords::instance().load(resolvedUserDict);
  EnglishLearned::instance().load(resolvedUserDict + "/english_learned.tsv");
  WordPairs::instance().load(resolvedUserDict + "/word_pairs_zh.tsv",
                             dataFile(dataDir, "assoc_zh.tsv.gz"),
                             dataFile(dataDir, "assoc_char.tsv.gz"));
  EnglishDict::instance().load(sharedDir + "/mixed/en.txt");
}

int expectedSyllables(const std::string &input, bool doublePinyin) {
  return doublePinyin ? doublePinyinSyllableCount(input)
                      : fullPinyinSyllableCount(input);
}

Candidates assemble(const Candidates &raw, const std::string &input,
                    const AssembleOptions &options, const ProbeFn &probe) {
  // 快速打符号：编码整串是英文名，或编码打完且候选最前面几条是汉字符号名
  std::string symbol = SymbolNames::instance().forInput(input);
  if (symbol.empty() && codeComplete(input, options.doublePinyin)) {
    symbol = SymbolNames::instance().forCandidates(raw);
  }
  EmojiSplit split = splitEmoji(raw);
  Candidates words = std::move(split.words);
  // 拉丁候选不参与长度裁剪与纠错，单独摘出来按输入摆位置
  Candidates latin;
  {
    Candidates texts;
    texts.reserve(words.size());
    Candidates rawLatin;
    splitLatinCandidates(words, &texts, &rawLatin);
    words = std::move(texts);
    if (options.mixed && !options.learnedEnglish.empty()) {
      std::set<std::string> seenCodes;
      latin.reserve(options.learnedEnglish.size() + rawLatin.size());
      for (const auto &word : options.learnedEnglish) {
        const std::string code = englishCode(word);
        if (!code.empty() && seenCodes.insert(code).second) {
          Candidate item;
          item.text = word;
          item.index = -1;
          latin.push_back(std::move(item));
        }
      }
      for (auto &item : rawLatin) {
        if (hanCount(item.text) == 0) {
          const std::string code = englishCode(item.text);
          if (!code.empty() && seenCodes.count(code) > 0) {
            continue;
          }
        }
        latin.push_back(std::move(item));
      }
    } else {
      latin = std::move(rawLatin);
    }
  }
  // 记录引擎未经长度裁剪的原首选：全拼下若原首选是整串组句（如 nihso -> 你还是哦），
  // 经 shapeByLength 挪走后露出来的残缺前缀词（你还是）不能算「原输入是现成词」，否则纠错会被误关
  const std::string rawTopWord =
      words.empty() ? std::string() : words.front().text;
  const int expected = expectedSyllables(input, options.doublePinyin);
  words = shapeByLength(std::move(words), expected);
  const std::string activeCode =
      options.uncommittedInput.empty() ? input : options.uncommittedInput;
  const int activeExpected =
      expectedSyllables(activeCode, options.doublePinyin);
  // 全拼合法多音节且首选已是词典现成整词时，剔除内核纠错混入的异音组句碎片，并最多保留 1 条词典整词纠错置于同音整词后
  if (options.hasNativeCorrection && !options.doublePinyin &&
      activeExpected >= 2 && words.size() > 1 && WordSet::instance().loaded()) {
    const std::string activeLetters = asciiLetters(activeCode);
    const std::string firstSimp =
        HanVariant::instance().toSimplified(words.front().text);
    if (!words.front().corrected && strictPinyinSplits(activeLetters) &&
        static_cast<int>(utf8Length(words.front().text)) == activeExpected &&
        WordSet::instance().contains(firstSimp)) {
      Candidates exactHead;
      Candidates rest;
      Candidate backupCorr;
      bool hasBackup = false;
      bool stillInExactHead = true;
      exactHead.reserve(words.size());
      for (auto &item : words) {
        if (item.corrected) {
          if (!hasBackup &&
              static_cast<int>(utf8Length(item.text)) == activeExpected &&
              WordSet::instance().contains(
                  HanVariant::instance().toSimplified(item.text))) {
            backupCorr = std::move(item);
            hasBackup = true;
          }
          continue;
        }
        if (stillInExactHead &&
            static_cast<int>(utf8Length(item.text)) == activeExpected) {
          exactHead.push_back(std::move(item));
        } else {
          stillInExactHead = false;
          rest.push_back(std::move(item));
        }
      }
      words.clear();
      for (auto &item : exactHead) {
        words.push_back(std::move(item));
      }
      if (hasBackup) {
        words.push_back(std::move(backupCorr));
      }
      for (auto &item : rest) {
        words.push_back(std::move(item));
      }
    }
  }
  std::set<std::string> userWordSet(options.priorityWords.begin(),
                                    options.priorityWords.end());
  for (const auto &entry : options.learnedCandidates) {
    userWordSet.insert(entry.word);
  }
  // script_translator 恒带拼写注释；当本轮候选里有拼写注释时，无注释的中文候选来自 custom_phrase / zheguang_synced
  bool anyComment = false;
  for (const auto &item : words) {
    if (!item.comment.empty()) {
      anyComment = true;
      break;
    }
  }
  if (anyComment) {
    for (const auto &item : words) {
      if (item.comment.empty()) {
        userWordSet.insert(item.text);
      }
    }
  }
  words = trimNativeCandidates(std::move(words), activeExpected, userWordSet);
  // 生僻字后置在这里不做：rime 的权重排序已经把它们排在后面，
  // 再按常用字表切一遍会把含生僻字的用户词（自定义短语）也推进末尾

  if (options.correction && !input.empty()) {
    CorrectionGateInputs inputs;
    inputs.code = asciiLetters(input);
    inputs.baseReading = baseReadingOf(raw);
    inputs.hasBase = !raw.empty();
    // 打的是英文单词（候选里有拉丁词或命中自学习英文词、输入又读不成拼音）时这条输入不纠错
    inputs.hasLatinBase =
        options.mixed && !options.mixedPinyinValid &&
        (hasLatinBase(raw) || !options.learnedEnglish.empty());
    // 全拼下原首选是词库里的现成词时，原候选可信（组句拼出来的不算，与 Android 端 baseIsWord 一致）
    inputs.baseIsWord = !options.doublePinyin && !rawTopWord.empty() &&
                        WordSet::instance().contains(rawTopWord);
    inputs.doublePinyin = options.doublePinyin;
    inputs.neighborEnabled = options.neighbor;
    inputs.transpositionEnabled = options.transposition;
    inputs.extraEnabled = options.extra;
    inputs.omissionEnabled = options.omission;
    inputs.strength = options.correctionStrength.empty() ? std::string("careful")
                                                       : options.correctionStrength;
    inputs.nativeCorrectionActive = options.hasNativeCorrection;
    const CorrectionPlan plan = planCorrection(inputs);
    const bool highFreqMode =
        !plan.active && !plan.highFreqKinds.empty() &&
        CodeWeights::instance().loaded();
    if (plan.active || highFreqMode) {
      CorrectionPlan effectivePlan = plan;
      if (highFreqMode) {
        effectivePlan.kinds = plan.highFreqKinds;
      }
      const int baseWeight = highFreqMode
                                 ? std::max(CodeWeights::kMinWeight,
                                            CodeWeights::instance().weightOf(inputs.code))
                                 : 0;
      const int minWeight = highFreqMode ? baseWeight * 20 : 0;
      const bool trust =
          effectivePlan.trustBase ||
          (inputs.strength == "never" && !words.empty());
      std::string bestCode;
      std::set<std::string> seen;
      if (trust) {
        for (const auto &item : words) {
          seen.insert(item.text);
        }
      }
      Candidates corrections = correctionCandidates(
          input, options, effectivePlan, probe, seen, minWeight, &bestCode);
      const bool promoteHighFreq =
          highFreqMode &&
          !corrections.empty() &&
          effectivePlan.leadMinRatio > 0 &&
          !words.empty() &&
          userWordSet.count(words.front().text) == 0 &&
          CodeWeights::instance().weightOf(bestCode) >=
              static_cast<int>(static_cast<int64_t>(baseWeight) *
                               effectivePlan.leadMinRatio);
      if (trust && !promoteHighFreq) {
        words.insert(words.end(), corrections.begin(), corrections.end());
      } else {
        Candidates merged;
        std::set<std::string> added;
        for (auto &candidate : corrections) {
          if (added.insert(candidate.text).second) {
            merged.push_back(std::move(candidate));
          }
        }
        for (auto &candidate : words) {
          if (added.insert(candidate.text).second) {
            merged.push_back(std::move(candidate));
          }
        }
        words = std::move(merged);
      }
    }
  }

  refineSentence(words, activeCode, options);

  MixedOptions mixedOptions;
  mixedOptions.enabled = options.mixed;
  mixedOptions.pinyinValid = options.mixedPinyinValid;
  mixedOptions.learnedWords.insert(options.learnedEnglish.begin(),
                                   options.learnedEnglish.end());
  words = placeMixed(words, latin, input, mixedOptions);

  const std::string effectiveSchema =
      !options.schema.empty()
          ? options.schema
          : (options.doublePinyin ? "zheguang_flypy" : "zheguang_pinyin");
  const std::vector<std::string> sentenceWords =
      UserWords::instance().sentenceWordsFor(
          activeCode, effectiveSchema, options.fuzzyRules, words, probe);

  // 自动学习词按永久累计次数软前移（保留原始第 1 位，最高前移至第 2 位）；
  // 手动用户词与常用字词参组整句继续强置顶，原候选里的同名让位
  if (!options.learnedCandidates.empty()) {
    std::vector<LearnedCandidate> learned;
    learned.reserve(options.learnedCandidates.size());
    for (const auto &entry : options.learnedCandidates) {
      if (candidateFitsLength(entry.word, expected)) {
        learned.push_back(entry);
      }
    }
    words = rankWithLearnedBoost(std::move(words), learned);
  }
  if (!options.priorityWords.empty() || !sentenceWords.empty()) {
    // 字数比输入音节数还多的词不置顶，否则会顶掉长度裁剪的结果
    std::vector<std::string> pinned;
    pinned.reserve(options.priorityWords.size() + sentenceWords.size());
    std::set<std::string> addedPinned;
    for (const std::string &word : options.priorityWords) {
      if (candidateFitsLength(word, expected) &&
          addedPinned.insert(word).second) {
        pinned.push_back(word);
      }
    }
    for (const std::string &word : sentenceWords) {
      if (candidateFitsLength(word, expected) &&
          addedPinned.insert(word).second) {
        pinned.push_back(word);
      }
    }
    words = promote(std::move(words), pinned);
    preferCompleteEnding(words, activeExpected);
  }

  if (options.rareChars) {
    appendRareChars(&words, input, options.doublePinyin, effectiveSchema);
  }
  if (!options.blocked.empty()) {
    words = filterBlocked(std::move(words), options.blocked,
                          [](const std::string &text) {
                            return HanVariant::instance().toSimplified(text);
                          });
  }
  userWordSet.insert(sentenceWords.begin(), sentenceWords.end());
  rankHomophones(words, activeCode, effectiveSchema, options, userWordSet);
  words = attachEmoji(std::move(words), split.emojiByWord);
  if (!options.demoted.empty()) {
    words = demoteCandidates(std::move(words), options.demoted,
                             options.demotedApplied);
  } else if (options.demotedApplied != nullptr) {
    *options.demotedApplied = false;
  }
  return insertGuessCandidate(insertSymbol(std::move(words), symbol),
                              options.guessCandidate);
}

Candidates insertGuessCandidate(Candidates items, const std::string &guess) {
  if (guess.empty() || items.empty()) {
    return items;
  }
  if (items.front().text == guess) {
    return items;
  }
  Candidates out;
  out.reserve(items.size() + 1);
  out.push_back(std::move(items[0]));
  Candidate candidate;
  candidate.text = guess;
  candidate.comment = "预测";
  candidate.index = -1;
  candidate.guessed = true;
  out.push_back(std::move(candidate));
  for (size_t i = 1; i < items.size(); ++i) {
    if (items[i].text == guess) {
      continue;
    }
    out.push_back(std::move(items[i]));
  }
  return out;
}

}  // namespace zg
