// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/pipeline.h"

#include <algorithm>
#include <cstdio>
#include <set>
#include <string>
#include <system_error>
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

  // 用户词置顶与常用字词参组整句：命中当前编码的用户词或拼出的整句提到最前，原候选里的同名让位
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
  }

  // 桌面端静默推测：不在上屏后弹额外候选框，仅在敲击下一词时按上文词对与搭配表静默提权匹配候选
  if (options.contextReorder &&
      (!options.precedingContext.empty() || !options.precedingWord.empty())) {
    std::set<std::string> protectedPinned = userWordSet;
    for (const std::string &sw : sentenceWords) {
      protectedPinned.insert(sw);
    }
    const bool validFull =
        !options.doublePinyin && strictPinyinSplits(asciiLetters(activeCode));
    words = WordPairs::instance().silentReorder(
        std::move(words), activeExpected, validFull, protectedPinned,
        options.precedingContext, options.precedingWord);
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
  words = attachEmoji(std::move(words), split.emojiByWord);
  if (!options.demoted.empty()) {
    words = demoteCandidates(std::move(words), options.demoted,
                             options.demotedApplied);
  } else if (options.demotedApplied != nullptr) {
    *options.demotedApplied = false;
  }
  return insertSymbol(std::move(words), symbol);
}

}  // namespace zg
