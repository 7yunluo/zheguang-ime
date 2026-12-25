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

#include "core/app_scene.h"
#include "core/backspace_demote.h"
#include "core/code_weights.h"
#include "core/contextual_regret.h"
#include "core/correction.h"
#include "core/correction_gate.h"
#include "core/english_learned.h"
#include "core/han_variant.h"
#include "core/mixed.h"
#include "core/paths.h"
#include "core/rare_chars.h"
#include "core/sentence_guess_engine.h"
#include "core/sentence_guess_scorer.h"
#include "core/session_topic_cache.h"
#include "core/shape.h"
#include "core/smart_helpers.h"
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
                       const std::vector<std::string> &syllables,
                       const std::string &effectiveContext,
                       const AssembleOptions &options,
                       size_t limit, bool collocationOnly = false) {
  const size_t n = syllables.size();
  const auto &dict = WordSet::instance();
  const auto &readings = CharReadings::instance();
  const auto &variants = HanVariant::instance();
  const auto original = texts.front();
  if (n < 2 || n > 6 || effectiveContext.empty() || texts.size() >= limit ||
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
  const std::string simpCtx =
      variants.loaded() ? variants.toSimplified(effectiveContext)
                        : effectiveContext;
  const auto matches = WordPairs::instance().evidenceFor(simpCtx, {});
  for (const auto &[word, score] : matches) {
    const auto parts = utf8Split(word);
    if (parts.size() != n) continue;
    size_t i = 0;
    while (i < n && dict.hasReading(parts[i], syllables[i])) ++i;
    if (i == n) add(word);
  }
  if (collocationOnly || dict.contains(original) || texts.size() >= limit) return;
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

// 原候选保留 Rime 下标。统一装配证据并走跨平台一致的门控与重排路径。
void rankHomophones(Candidates &words, const std::string &code,
                    const std::string &schema, const AssembleOptions &options,
                    const std::set<std::string> &currentPinnedSet,
                    const std::set<std::string> &strictPinnedSet,
                    const std::set<std::string> &learnedSet,
                    const std::set<std::string> &quickPhraseSet,
                    RerankTrace *traceOut) {
  if (words.empty()) return;
  const auto &dict = WordSet::instance();
  const auto &variants = HanVariant::instance();
  const bool dictLoaded = dict.loaded();

  CandidateEvidenceList evidences;
  evidences.reserve(words.size());
  std::string expectedReading;
  for (size_t i = 0; i < words.size(); ++i) {
    auto &item = words[i];
    const bool isQuick = quickPhraseSet.count(item.text) > 0;
    const bool isLearned = learnedSet.count(item.text) > 0;
    const bool isPinned =
        (options.rerankMode == RerankMode::CurrentMsime)
            ? (currentPinnedSet.count(item.text) > 0)
            : (strictPinnedSet.count(item.text) > 0);
    const bool corrComment = startsWith(item.comment, "纠:");
    const std::string rawSpelling = (isQuick || corrComment) ? std::string() : item.comment;
    const std::string normalizedSpelling = normalizeCandidateSpelling(rawSpelling);
    if (expectedReading.empty() && !isQuick && !normalizedSpelling.empty()) {
      expectedReading = normalizedSpelling;
    }
    const bool covers =
        !isQuick && code.size() >= 2 &&
        candidateCoversWholeInput(item.text, normalizedSpelling, code,
                                  options.doublePinyin, schema,
                                  item.corrected, item.correctedConsumed, {},
                                  options.enableAbbreviation);
    const std::string simp =
        variants.loaded() ? variants.toSimplified(item.text) : item.text;
    const uint64_t weight =
        dictLoaded ? static_cast<uint64_t>(std::max(0, dict.weightOf(simp))) : 0;
    const bool exists = dictLoaded && (dict.contains(simp) || weight > 0);
    const bool trusted =
        isTrustedDictionaryHit(item.text, covers, item.corrected, item.completion,
                               exists, weight);
    CandidateSource src = CandidateSource::RimeLattice;
    if (isQuick) {
      src = CandidateSource::QuickPhrase;
    } else if (isPinned && strictPinnedSet.count(item.text) > 0) {
      src = CandidateSource::UserPinned;
    } else if (item.corrected) {
      src = CandidateSource::RimeCorrected;
    } else if (isLearned) {
      src = CandidateSource::UserLearned;
    } else if (exists) {
      src = CandidateSource::RimeDictionary;
    }
    item.source = src;
    item.coversWholeInput = covers;
    item.trustedDictionaryHit = trusted;
    item.dictionaryWeight = weight;
    item.userPinned = isPinned;
    item.userLearned = isLearned;

    CandidateEvidence ev;
    ev.text = item.text;
    ev.spelling = normalizedSpelling;
    ev.originalIndex = item.index >= 0 ? item.index : static_cast<int>(i);
    ev.source = src;
    ev.coversWholeInput = covers;
    ev.corrected = item.corrected;
    ev.trustedDictionaryHit = trusted;
    ev.dictionaryWeight = weight;
    ev.userPinned = isPinned;
    ev.userLearned = isLearned;
    ev.completion = item.completion;
    evidences.push_back(std::move(ev));
  }

  if (code.size() < 2) {
    if (traceOut != nullptr) {
      RerankTrace tr;
      tr.rerankKind = "composition";
      tr.candidateCount = evidences.size();
      tr.modelResult = "skipped";
      *traceOut = tr;
    }
    return;
  }

  const bool isPrivate =
      options.privateInput ||
      AppSceneClassifier::isPrivateScope(options.inputScopeFlags);
  const std::string rerankerContext = extractContextForReranker(
      options.editorContext, options.precedingContext, options.pickedText,
      isPrivate, options.noPersonalized);
  const std::string rightCtx = extractRightContextForReranker(
      options.rightContext, isPrivate, options.noPersonalized);

  // 拆开环境主题/应用词增益（仅限完整编码且上下文同读音消歧）与显式退格纠偏增益（允许 1-shot 空上文纠偏）
  const bool completeCode = isCompleteCode(code, options.doublePinyin);
  std::unordered_map<std::string, float> ambientBoosts = options.extraBoosts;
  std::unordered_map<std::string, float> explicitRegretBoosts;
  if (!isPrivate && !options.noPersonalized && completeCode) {
    const auto &topicCache = SessionTopicCache::instance();
    const auto &regret = ContextualRegret::instance();
    const auto &appWords = AppWords::instance();
    const size_t boostScan = std::min<size_t>(24, words.size());
    for (size_t i = 0; i < boostScan; ++i) {
      const std::string &w = words[i].text;
      float ambient = topicCache.boostFor(w);
      if (!options.appId.empty()) {
        ambient += appWords.boostFor(options.appId, w);
      }
      if (std::fabs(ambient) > 1e-4f) {
        ambientBoosts[w] += ambient;
      }
      const float regDelta = regret.netDelta(rerankerContext, code, w);
      if (std::fabs(regDelta) > 1e-4f) {
        explicitRegretBoosts[w] += regDelta;
      }
    }
  }

  const auto &first = words.front();
  const auto syllables = split(first.comment, ' ');
  const size_t length = syllables.size();
  const size_t maxLimit =
      length > 0 ? std::clamp<size_t>(64 / length, 2, kRerankerMaxPool) : 0;
  CandidateCompletionFn completionFn;
  if (!rerankerContext.empty() && length >= 2 && length <= 6 &&
      !first.corrected && !first.comment.empty()) {
    completionFn = [&](size_t cap, bool collocationOnly) -> std::vector<std::string> {
      if (cap == 0 || maxLimit == 0) return {};
      std::vector<std::string> seed;
      seed.push_back(variants.loaded() ? variants.toSimplified(first.text)
                                       : first.text);
      for (size_t i = 1; i < words.size() && seed.size() < maxLimit; ++i) {
        if (words[i].comment == first.comment && !words[i].corrected &&
            !words[i].rare) {
          seed.push_back(variants.loaded() ? variants.toSimplified(words[i].text)
                                           : words[i].text);
        }
      }
      const size_t baseSize = seed.size();
      const size_t targetSize = std::min(maxLimit, baseSize + cap);
      appendCompletions(seed, words, syllables, rerankerContext, options,
                        targetSize, collocationOnly);
      if (seed.size() <= baseSize) return {};
      return std::vector<std::string>(
          seed.begin() + static_cast<ptrdiff_t>(baseSize), seed.end());
    };
  }

  const bool useCustom = static_cast<bool>(options.customRerankerFn);
  const CandidateScoreFn scoreFn =
      useCustom
          ? options.customRerankerFn
          : CandidateScoreFn([rightCtx](const std::string &ctx,
                                        const std::vector<std::string> &texts) {
              return OnnxSentenceGuessRunner::rankOrdinaryCandidates(
                  ctx, texts, nullptr, nullptr, rightCtx);
            });
  const std::function<bool(const std::string &)> inVocab =
      useCustom
          ? std::function<bool(const std::string &)>{}
          : std::function<bool(const std::string &)>(
                [](const std::string &ch) {
                  return OnnxSentenceGuessRunner::isTextInRerankerVocab(ch);
                });

  // 纯单字母简拼（如全拼 smys / wsmn、双拼 udyx / utjk）无上下文时优先保住 Rime 词频首选，
  // 仅在有上下文时启用跨读音简拼消歧；完整拼音/双拼长句仍照常启用无上文 N-best 重排
  const bool isPurePinyinAbbrev =
      options.enableAbbreviation && length >= 2 && code.size() <= length;
  const bool allowCross =
      (options.rerankMode == RerankMode::CoordinatedV2) &&
      (!isPurePinyinAbbrev || !rerankerContext.empty());
  const bool allowZeroCtx =
      options.allowZeroContextNBest && !isPurePinyinAbbrev;
  const RerankTrace trace = rerankCandidatesWithGate(
      words, evidences, rerankerContext, expectedReading, options.rerankMode,
      scoreFn, /*protectedWords=*/{}, inVocab, completionFn,
      options.traditional, allowCross, allowZeroCtx, ambientBoosts,
      explicitRegretBoosts);
  if (traceOut != nullptr) {
    *traceOut = trace;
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

// 长句（5-20 字非词典整句）同音神经 LM 消歧：在严格保持原读音（0 编辑代价）的前提下，
// 针对 2 字词替换、1 字同音成词（含 3 字词如「早餐店 / 连接池」）与高频易混功能字（在/再、做/作等），
// 用随包 ONNX 神经语言模型做最多 2 轮贪心精修，并将胜出句置入槽位 #1（保留原句于槽位 #2）。
void refineLongSentenceWithLm(Candidates &words,
                              const std::vector<std::string> &initChars,
                              const std::vector<std::string> &syllables,
                              const AssembleOptions &options) {
  if (words.empty() || initChars.size() < 5 ||
      initChars.size() > static_cast<size_t>(kGuessMaxCandidateChars) ||
      options.customRerankerFn ||
      options.rerankMode == RerankMode::BaselineRime ||
      options.rerankMode == RerankMode::MsimeOff ||
      !OnnxSentenceGuessRunner::isBundledRerankerLoaded() ||
      !WordSet::instance().loaded() || !CharReadings::instance().loaded()) {
    return;
  }
  const auto &dict = WordSet::instance();
  const auto &readings = CharReadings::instance();
  const auto &variants = HanVariant::instance();
  const auto &top = words.front();

  auto joinVec = [](const std::vector<std::string> &v) {
    std::string out;
    for (const auto &s : v) out += s;
    return out;
  };

  std::vector<std::string> curChars = initChars;
  std::string cur = joinVec(curChars);
  if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(cur)) {
    return;
  }

  const bool isPrivate =
      options.privateInput ||
      AppSceneClassifier::isPrivateScope(options.inputScopeFlags);
  const std::string rerankerContext = extractContextForReranker(
      options.editorContext, options.precedingContext, options.pickedText,
      isPrivate, options.noPersonalized);
  const std::string rightCtx = extractRightContextForReranker(
      options.rightContext, isPrivate, options.noPersonalized);

  static const std::vector<std::vector<std::string>> kConfusionGroups = {
      {"在", "再"},       {"做", "作"},       {"他", "她", "它"},
      {"像", "向"},       {"已", "以"},       {"的", "得", "地"},
      {"那", "哪"},       {"须", "需"},       {"带", "代"},
      {"因", "应"},       {"进", "近"},       {"常", "长"},
      {"清", "轻"},       {"响", "想"},       {"站", "战"},
      {"坐", "座"},
  };
  auto isPronounChar = [](const std::string &ch) {
    return ch == "他" || ch == "她" || ch == "它";
  };

  struct Proposal {
    std::string text;
    int priority = 3;
    uint64_t candWeight = 0;
    uint64_t origSpanWeight = 0;
    bool pronounOnly = false;
  };

  const size_t n = curChars.size();
  for (int round = 0; round < 2; ++round) {
    const auto locked = computeGuessProtectedMask(curChars);
    std::unordered_map<std::string, Proposal> propMap;

    auto addProposal = [&](std::string text, int priority, uint64_t candW,
                           uint64_t origW, bool pronounOnly) {
      if (text == cur || options.blocked.count(text) > 0) return;
      auto it = propMap.find(text);
      if (it == propMap.end() || priority < it->second.priority ||
          (priority == it->second.priority && candW > it->second.candWeight)) {
        const std::string key = text;
        propMap[key] =
            Proposal{std::move(text), priority, candW, origW, pronounOnly};
      }
    };

    auto maxTouchingWeight = [&](size_t start, size_t len) -> uint64_t {
      uint64_t mx = 0;
      if (len == 2) {
        mx = std::max<uint64_t>(
            mx, static_cast<uint64_t>(
                    std::max(0, dict.weightOf(curChars[start] + curChars[start + 1]))));
      }
      if (start > 0) {
        mx = std::max<uint64_t>(
            mx, static_cast<uint64_t>(
                    std::max(0, dict.weightOf(curChars[start - 1] + curChars[start]))));
      }
      if (start + len < n) {
        mx = std::max<uint64_t>(
            mx, static_cast<uint64_t>(std::max(
                    0, dict.weightOf(curChars[start + len - 1] + curChars[start + len]))));
      }
      return mx;
    };

    // 1. 易混同音功能字替换（严格要求与原读音完全一致）
    for (size_t i = 0; i < n; ++i) {
      if (locked[i]) continue;
      for (const auto &grp : kConfusionGroups) {
        if (std::find(grp.begin(), grp.end(), curChars[i]) == grp.end()) continue;
        const bool isPron = isPronounChar(curChars[i]);
        const uint64_t origW = maxTouchingWeight(i, 1);
        for (const auto &alt : grp) {
          if (alt == curChars[i]) continue;
          if (!dict.hasReading(alt, syllables[i]) ||
              !OnnxSentenceGuessRunner::isTextInRerankerVocab(alt)) {
            continue;
          }
          std::vector<std::string> next = curChars;
          next[i] = alt;
          addProposal(joinVec(next), isPron ? 3 : 1, 5000, origW, isPron);
        }
      }
    }

    // 2. 2 字同音词典竞争替换（如 喝水<->和水、由于<->有雨、房价<->放假、一站<->驿站、超市<->超时）
    for (size_t i = 0; i + 1 < n; ++i) {
      if (locked[i] && locked[i + 1]) continue;
      const std::string orig2 = curChars[i] + curChars[i + 1];
      const uint64_t orig2W = static_cast<uint64_t>(std::max(0, dict.weightOf(orig2)));
      const std::string key = syllables[i] + " " + syllables[i + 1];
      for (const auto &alt : readings.wordsForSyllables(key, 4)) {
        if (alt.word == orig2 || alt.weight < 100) continue;
        if (orig2W >= 200000 && alt.weight < 300) continue;
        const auto altChars = utf8Split(alt.word);
        if (altChars.size() != 2) continue;
        if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(alt.word)) continue;
        std::vector<std::string> next = curChars;
        next[i] = altChars[0];
        next[i + 1] = altChars[1];
        const uint64_t touchW = std::max(orig2W, maxTouchingWeight(i, 2));
        addProposal(joinVec(next), 1, alt.weight, touchW, false);
      }
    }

    // 3. 单字同音替换：能与相邻字拼出 2 字或 3 字词典词（如 早餐店 / 连接池 / 穿件 / 听到响），
    //    以及高词频单字直替（如 方便面喝水->方便面和水、说由于->说有雨），由神经 LM 严苛门槛裁决
    for (size_t i = 0; i < n; ++i) {
      if (locked[i]) continue;
      const uint64_t origW = maxTouchingWeight(i, 1);
      const auto topChars = readings.topCharsForSyllable(syllables[i], 6);
      for (size_t rank = 0; rank < topChars.size(); ++rank) {
        const auto &ch = topChars[rank];
        if (ch == curChars[i]) continue;
        uint64_t bestW = 0;
        bool formed3 = false;
        if (i >= 2) {
          const int w3 = dict.weightOf(curChars[i - 2] + curChars[i - 1] + ch);
          if (w3 >= 200) {
            bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(w3));
            formed3 = true;
          }
        }
        if (i >= 1 && i + 1 < n) {
          const int w3 = dict.weightOf(curChars[i - 1] + ch + curChars[i + 1]);
          if (w3 >= 200) {
            bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(w3));
            formed3 = true;
          }
        }
        if (i + 2 < n) {
          const int w3 = dict.weightOf(ch + curChars[i + 1] + curChars[i + 2]);
          if (w3 >= 200) {
            bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(w3));
            formed3 = true;
          }
        }
        if (i >= 1) {
          const int w2 = dict.weightOf(curChars[i - 1] + ch);
          if (w2 >= 300) bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(w2));
        }
        if (i + 1 < n) {
          const int w2 = dict.weightOf(ch + curChars[i + 1]);
          if (w2 >= 300) bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(w2));
        }
        bool bareTopChar = false;
        if (bestW == 0) {
          const int chW = dict.weightOf(ch);
          if (rank < 2 && chW >= 5000) {
            bestW = static_cast<uint64_t>(chW);
            bareTopChar = true;
          } else {
            continue;
          }
        }
        if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(ch)) continue;
        std::vector<std::string> next = curChars;
        next[i] = ch;
        const int prio = formed3 ? 1 : (bareTopChar ? 3 : 2);
        const uint64_t spanW = formed3 ? 0 : (bareTopChar ? std::max<uint64_t>(origW, 10000) : origW);
        addProposal(joinVec(next), prio, bestW, spanW, false);
      }
    }

    if (propMap.empty()) break;
    std::vector<Proposal> ranked;
    ranked.reserve(propMap.size());
    for (auto &kv : propMap) ranked.push_back(std::move(kv.second));
    std::sort(ranked.begin(), ranked.end(), [](const Proposal &a, const Proposal &b) {
      if (a.priority != b.priority) return a.priority < b.priority;
      if (a.candWeight != b.candWeight) return a.candWeight > b.candWeight;
      return a.text < b.text;
    });
    if (ranked.size() > 24) ranked.resize(24);

    std::vector<std::string> batch;
    batch.reserve(1 + ranked.size());
    batch.push_back(cur);
    for (const auto &p : ranked) batch.push_back(p.text);

    const auto scores = OnnxSentenceGuessRunner::rankOrdinaryCandidates(
        rerankerContext, batch, nullptr, nullptr, rightCtx);
    if (scores.size() != batch.size() || !std::isfinite(scores[0])) break;

    const float baseTotal = scores[0] * static_cast<float>(n);
    size_t bestIdx = ranked.size();
    float bestDelta = 0.0f;
    for (size_t i = 0; i < ranked.size(); ++i) {
      if (!std::isfinite(scores[i + 1])) continue;
      const auto &p = ranked[i];
      const float delta = scores[i + 1] * static_cast<float>(n) - baseTotal;
      float minDelta = (p.origSpanWeight >= 5000) ? 2.6f : 2.0f;
      if (p.pronounOnly && rerankerContext.empty()) {
        minDelta = 4.2f;
      }
      if (delta >= minDelta && delta > bestDelta) {
        bestDelta = delta;
        bestIdx = i;
      }
    }
    if (bestIdx >= ranked.size()) break;
    cur = ranked[bestIdx].text;
    curChars = utf8Split(cur);
    if (bestDelta < 2.5f) break;
  }

  const std::string initStr = joinVec(initChars);
  if (cur == initStr) return;

  const std::string display =
      (initStr != top.text && variants.loaded()) ? variants.toTraditional(cur) : cur;
  if (display == top.text || options.blocked.count(display) > 0) return;

  const auto hit = std::find_if(words.begin(), words.end(), [&](const Candidate &item) {
    return item.text == display;
  });
  if (hit != words.end()) {
    std::rotate(words.begin(), hit, hit + 1);
  } else {
    Candidate cand;
    cand.text = display;
    cand.comment = top.comment;
    cand.index = -1;
    words.insert(words.begin(), std::move(cand));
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
    if (syllables.size() >= 5) {
      refineLongSentenceWithLm(words, chars, syllables, options);
    }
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

/** 按这次该试的错法探测变体，按「词频 - 编辑代价」排序，避免弱单字邻键遮蔽高频顺序/多键/漏键真词。 */
Candidates correctionCandidates(const std::string &input,
                                const AssembleOptions &options,
                                const CorrectionPlan &plan,
                                const ProbeFn &probe,
                                const std::set<std::string> &seen,
                                int minWeight = 0,
                                std::string *bestCode = nullptr) {
  struct Bucket {
    int weight = 0;
    double score = 0.0;
    double penalty = 0.0;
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
  correction.schema = options.schema;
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
    const int codeW = weights.weightOf(variant.code);
    if (minWeight > 0 && codeW < minWeight) {
      continue;
    }
    Candidates bucket;
    for (auto candidate : probe(variant.code)) {
      // 表情候选不能冒到纠错结果的前面，交给挂载那一步处理
      if (isEmoji(candidate.text)) {
        continue;
      }
      candidate.comment = "纠:" + variant.code;
      candidate.corrected = true;
      candidate.index = -1;
      if (!known.insert(candidate.text).second) {
        continue;
      }
      bucket.push_back(std::move(candidate));
    }
    if (!bucket.empty()) {
      const double pen = variantPenalty(variant.kind, variant.code,
                                        fewestSyllables, options.doublePinyin);
      int bestItemWeight = codeW;
      if (WordSet::instance().loaded()) {
        const int varExpected = expectedSyllables(variant.code, options.doublePinyin);
        for (const auto &cand : bucket) {
          if (varExpected > 1 &&
              static_cast<int>(utf8Length(cand.text)) < varExpected) {
            continue;
          }
          const std::string simp =
              HanVariant::instance().loaded()
                  ? HanVariant::instance().toSimplified(cand.text)
                  : cand.text;
          bestItemWeight =
              std::max(bestItemWeight, WordSet::instance().weightOf(simp));
        }
      }
      const double logW =
          bestItemWeight > 0
              ? std::log10(static_cast<double>(bestItemWeight) + 10.0)
              : 0.0;
      const double score = logW - 0.65 * pen;
      collected.push_back(
          {bestItemWeight, score, pen, variant.code, std::move(bucket)});
    }
  }
  // 命中高词频词典词优先，其次按「词频 - 编辑代价」综合排序，消除弱邻键遮蔽
  std::stable_sort(collected.begin(), collected.end(),
                   [](const Bucket &left, const Bucket &right) {
                     if ((left.weight > 0) != (right.weight > 0)) {
                       return left.weight > 0;
                     }
                     if (left.weight > 0 && right.weight > 0 &&
                         std::fabs(left.score - right.score) > 1e-6) {
                       return left.score > right.score;
                     }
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
  ContextualRegret::instance().load(resolvedUserDict + "/contextual_regret.tsv");
  AppModeMemory::instance().load(resolvedUserDict + "/app_modes.tsv");
  AppWords::instance().load(resolvedUserDict + "/app_words.tsv");
  EmailDomainMemory::instance().load(resolvedUserDict + "/email_domains.tsv");
  EnglishDict::instance().load(sharedDir + "/mixed/en.txt");
}

int expectedSyllables(const std::string &input, bool doublePinyin) {
  return doublePinyin ? doublePinyinSyllableCount(input)
                      : fullPinyinSyllableCount(input);
}

bool isCompleteCode(const std::string &input, bool doublePinyin) {
  return codeComplete(input, doublePinyin);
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
  const std::string effectiveSchema =
      !options.schema.empty()
          ? options.schema
          : (options.doublePinyin ? "zheguang_flypy" : "zheguang_pinyin");
  // 记录引擎未经长度裁剪的原首选：全拼下若原首选是整串组句（如 nihso -> 你还是哦），
  // 经 shapeByLength 挪走后露出来的残缺前缀词（你还是）不能算「原输入是现成词」，否则纠错会被误关
  const std::string rawTopWord =
      words.empty() ? std::string() : words.front().text;
  const int expected = expectedSyllables(input, options.doublePinyin);
  int shapeExpected = expected;
  if (options.doublePinyin && options.enableAbbreviation && !input.empty() &&
      !words.empty() && !readsDoublePinyin(input, effectiveSchema)) {
    // 双拼启用首字母简拼（如 udyx -> 稍等一下、utjk -> 身体健康）时，
    // 键数即最大音节数，放宽裁剪上限以免把简拼命中挤到末尾
    const std::string cleanDp =
        cleanRawCodeForGate(input, true, effectiveSchema);
    const int keyLen = static_cast<int>(cleanDp.size());
    const int topHan = hanCount(words.front().text);
    if (topHan > expected && topHan <= keyLen) {
      shapeExpected = keyLen;
    }
  }
  words = shapeByLength(std::move(words), shapeExpected);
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
  std::set<std::string> quickPhraseSet;
  if (anyComment) {
    for (const auto &item : words) {
      if (item.comment.empty()) {
        userWordSet.insert(item.text);
        if (!item.corrected && !item.rare) {
          quickPhraseSet.insert(item.text);
        }
      }
    }
  }
  words = trimNativeCandidates(std::move(words), activeExpected, userWordSet);
  // 生僻字后置在这里不做：rime 的权重排序已经把它们排在后面，
  // 再按常用字表切一遍会把含生僻字的用户词（自定义短语）也推进末尾

  // 全拼原生图内纠错已产生高频词典整词（如 xihuna -> 喜欢、zhonfguo -> 中国、pengyiu -> 朋友），
  // 而当前首选只是非词典拼凑词（西湖那 / 中过 / 碰有）或低频误纠词时，按词频优先把高频词典纠错词提至首位。
  if (options.correction && options.hasNativeCorrection && !options.doublePinyin &&
      options.correctionStrength != "never" && !words.empty() &&
      WordSet::instance().loaded()) {
    const std::string cleanCode =
        cleanRawCodeForGate(input, false, effectiveSchema);
    const std::string topSimp =
        HanVariant::instance().loaded()
            ? HanVariant::instance().toSimplified(words.front().text)
            : words.front().text;
    const int topDictW = WordSet::instance().weightOf(topSimp);
    const bool topIsProtectedExact =
        !words.front().corrected &&
        (userWordSet.count(words.front().text) > 0 ||
         WordSet::instance().contains(topSimp) ||
         (CodeWeights::instance().loaded() &&
          CodeWeights::instance().weightOf(cleanCode) > 0));
    if (!topIsProtectedExact && !cleanCode.empty()) {
      const int baseFloor =
          words.front().corrected
              ? std::max(2000, topDictW * 3)
              : std::max(5000, correctionLeadRatio(options.correctionStrength) * 20);
      std::vector<size_t> promoIdx;
      for (size_t i = 1; i < words.size(); ++i) {
        const auto &item = words[i];
        if (!item.corrected ||
            item.correctedConsumed != static_cast<int>(cleanCode.size())) {
          continue;
        }
        const std::string simp =
            HanVariant::instance().loaded()
                ? HanVariant::instance().toSimplified(item.text)
                : item.text;
        if (WordSet::instance().contains(simp) &&
            WordSet::instance().weightOf(simp) >= baseFloor) {
          promoIdx.push_back(i);
        }
      }
      if (!promoIdx.empty()) {
        std::stable_sort(promoIdx.begin(), promoIdx.end(), [&](size_t a, size_t b) {
          const std::string sa = HanVariant::instance().loaded()
                                     ? HanVariant::instance().toSimplified(words[a].text)
                                     : words[a].text;
          const std::string sb = HanVariant::instance().loaded()
                                     ? HanVariant::instance().toSimplified(words[b].text)
                                     : words[b].text;
          return WordSet::instance().weightOf(sa) > WordSet::instance().weightOf(sb);
        });
        std::set<size_t> moved(promoIdx.begin(), promoIdx.end());
        Candidates reordered;
        reordered.reserve(words.size());
        for (size_t idx : promoIdx) {
          reordered.push_back(std::move(words[idx]));
        }
        for (size_t i = 0; i < words.size(); ++i) {
          if (moved.count(i) == 0) {
            reordered.push_back(std::move(words[i]));
          }
        }
        words = std::move(reordered);
      }
    }
  }

  // 全拼末位多余单字母韵母 e / o（如 xianzaie / shijiano / meiwentie）：
  // 启用 4-best 整句生成后，Rime 会把「现在饿/恶/呃/额」排满前 4 槽而把高频 N-1 音节词典前缀「现在」挤到第 5 位以后；
  // 保留槽位 #1 不动（零伤干净整句），把高频词典前缀提至槽位 #2 兼顾纠错前 5 召回。
  if (options.correction && !options.doublePinyin && activeExpected >= 3 &&
      words.size() >= 3 && WordSet::instance().loaded()) {
    const std::string cleanCode =
        cleanRawCodeForGate(activeCode, false, effectiveSchema);
    const char lastCh = cleanCode.empty() ? '\0' : cleanCode.back();
    if (cleanCode.size() >= 5 && (lastCh == 'e' || lastCh == 'o') &&
        !words.front().corrected && !words.front().comment.empty()) {
      const std::string topSimp =
          HanVariant::instance().loaded()
              ? HanVariant::instance().toSimplified(words.front().text)
              : words.front().text;
      const bool endsWithTailSyl =
          (lastCh == 'e' && words.front().comment.size() >= 2 &&
           words.front().comment.compare(words.front().comment.size() - 2, 2, " e") == 0) ||
          (lastCh == 'o' && words.front().comment.size() >= 2 &&
           words.front().comment.compare(words.front().comment.size() - 2, 2, " o") == 0);
      if (endsWithTailSyl && userWordSet.count(words.front().text) == 0 &&
          !WordSet::instance().contains(topSimp)) {
        const std::string prefixCode = cleanCode.substr(0, cleanCode.size() - 1);
        size_t bestIdx = 0;
        int bestW = 0;
        const size_t scanLim = std::min<size_t>(words.size(), 16);
        for (size_t i = 2; i < scanLim; ++i) {
          const auto &item = words[i];
          if (item.corrected || item.comment.empty()) continue;
          if (!candidateCoversWholeInput(item.text,
                                         normalizeCandidateSpelling(item.comment),
                                         prefixCode, false, effectiveSchema, false, -1)) {
            continue;
          }
          const std::string simp =
              HanVariant::instance().loaded()
                  ? HanVariant::instance().toSimplified(item.text)
                  : item.text;
          const int w = WordSet::instance().weightOf(simp);
          if (WordSet::instance().contains(simp) && w >= 10000 && w > bestW) {
            bestW = w;
            bestIdx = i;
          }
        }
        if (bestIdx >= 2) {
          Candidate picked = std::move(words[bestIdx]);
          words.erase(words.begin() + static_cast<ptrdiff_t>(bestIdx));
          words.insert(words.begin() + 1, std::move(picked));
        }
      }
    }
  }

  if (options.correction && !input.empty() && static_cast<bool>(probe)) {
    CorrectionGateInputs inputs;
    inputs.code = cleanRawCodeForGate(input, options.doublePinyin, effectiveSchema);
    inputs.baseReading = baseReadingOf(raw);
    inputs.hasBase = !raw.empty();
    // 打的是英文单词（候选里有拉丁词或命中自学习英文词、输入又读不成拼音）时这条输入不纠错
    inputs.hasLatinBase =
        options.mixed && !options.mixedPinyinValid &&
        (hasLatinBase(raw) || !options.learnedEnglish.empty());
    // 原首选是词库里的现成词时，原候选可信（含双拼首字母简拼命中完整词典词，如 udyx -> 稍等一下）
    const std::string rawTopSimp =
        (!rawTopWord.empty() && HanVariant::instance().loaded())
            ? HanVariant::instance().toSimplified(rawTopWord)
            : rawTopWord;
    const bool dpAbbrevWord =
        options.doublePinyin && options.enableAbbreviation &&
        !options.mixedPinyinValid &&
        !rawTopSimp.empty() && WordSet::instance().contains(rawTopSimp) &&
        hanCount(rawTopSimp) == static_cast<int>(inputs.code.size());
    inputs.baseIsWord =
        (!rawTopSimp.empty() && WordSet::instance().contains(rawTopSimp) &&
         (!options.doublePinyin || dpAbbrevWord ||
          hanCount(rawTopSimp) == expected));
    inputs.doublePinyin = options.doublePinyin;
    inputs.schema = effectiveSchema;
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
        (options.doublePinyin ? WordSet::instance().loaded()
                              : CodeWeights::instance().loaded());
    if (plan.active || highFreqMode) {
      CorrectionPlan effectivePlan = plan;
      if (highFreqMode) {
        effectivePlan.kinds = plan.highFreqKinds;
      }
      const int baseWeight =
          (highFreqMode && !options.doublePinyin)
              ? std::max(CodeWeights::kMinWeight,
                         CodeWeights::instance().weightOf(inputs.code))
              : 0;
      const int minWeight =
          (highFreqMode && !options.doublePinyin &&
           (inputs.baseIsWord || !WordSet::instance().loaded()))
              ? baseWeight * 20
              : 0;
      const bool trust =
          effectivePlan.trustBase ||
          (inputs.strength == "never" && !words.empty());
      std::string bestCode;
      std::set<std::string> seen;
      if (trust && !highFreqMode) {
        for (const auto &item : words) {
          seen.insert(item.text);
        }
      }
      Candidates corrections = correctionCandidates(
          input, options, effectivePlan, probe, seen, minWeight, &bestCode);
      bool promoteHighFreq = false;
      bool insertHighFreqSlot2 = false;
      if (highFreqMode && !corrections.empty() && effectivePlan.leadMinRatio > 0 &&
          !words.empty() && userWordSet.count(words.front().text) == 0) {
        const std::string corrTopSimp =
            HanVariant::instance().loaded()
                ? HanVariant::instance().toSimplified(corrections.front().text)
                : corrections.front().text;
        const int corrWordW =
            WordSet::instance().loaded() ? WordSet::instance().weightOf(corrTopSimp) : 0;
        const bool corrIsDict =
            WordSet::instance().loaded() && WordSet::instance().contains(corrTopSimp);
        if (options.doublePinyin) {
          const int baseWordW = std::max(
              1, WordSet::instance().weightOf(rawTopSimp));
          promoteHighFreq =
              corrIsDict &&
              corrWordW >= std::max(5000, baseWordW * effectivePlan.leadMinRatio);
        } else if (inputs.baseIsWord || !WordSet::instance().loaded()) {
          promoteHighFreq =
              CodeWeights::instance().weightOf(bestCode) >=
              static_cast<int>(static_cast<int64_t>(baseWeight) *
                               effectivePlan.leadMinRatio);
        } else {
          // 伪合法非词典输入（如 woxihun / xianai / pengou / pengyuo / woshihuan）：
          // 仅允许词典真词（WordSet 命中）按高频门槛晋升，避免误改干净长句
          const int corrBestW =
              std::max(CodeWeights::instance().weightOf(bestCode), corrWordW);
          const bool reducesSyllables =
              !bestCode.empty() &&
              expectedSyllables(bestCode, false) < expectedSyllables(inputs.code, false);
          const int promoFloor = reducesSyllables ? 5000 : 10000;
          if (corrIsDict &&
              corrBestW >= std::max(promoFloor,
                                    static_cast<int>(static_cast<int64_t>(baseWeight) *
                                                     effectivePlan.leadMinRatio))) {
            promoteHighFreq = true;
          } else if (corrIsDict && corrWordW >= 5000) {
            insertHighFreqSlot2 = true;
          }
        }
      }
      // 防止低权兜底纠错（如 Omission 拼凑出的 0 权碎片「重负哦 / 碰一步」）反压原生图内纠错已找回的高频词典词（中国 / 朋友）
      bool effectiveTrust = trust;
      if (!effectiveTrust && !promoteHighFreq && !words.empty() &&
          !corrections.empty() && WordSet::instance().loaded()) {
        int bestExistingDictW = 0;
        const size_t checkN = std::min<size_t>(12, words.size());
        for (size_t i = 0; i < checkN; ++i) {
          const auto &w = words[i];
          const bool fullCov =
              (w.corrected && w.correctedConsumed == static_cast<int>(inputs.code.size())) ||
              (!w.corrected && !w.comment.empty() &&
               candidateCoversWholeInput(w.text, normalizeCandidateSpelling(w.comment),
                                         inputs.code, options.doublePinyin,
                                         effectiveSchema, false, -1));
          if (!fullCov) continue;
          const std::string simp =
              HanVariant::instance().loaded()
                  ? HanVariant::instance().toSimplified(w.text)
                  : w.text;
          if (WordSet::instance().contains(simp)) {
            bestExistingDictW = std::max(bestExistingDictW, WordSet::instance().weightOf(simp));
          }
        }
        int bestCorrDictW = 0;
        for (const auto &c : corrections) {
          if (startsWith(c.comment, "纠:")) {
            const std::string corrCode = c.comment.substr(4);
            const int varExp = expectedSyllables(corrCode, options.doublePinyin);
            if (varExp > 1 && static_cast<int>(utf8Length(c.text)) < varExp) {
              continue;
            }
          }
          const std::string simp =
              HanVariant::instance().loaded()
                  ? HanVariant::instance().toSimplified(c.text)
                  : c.text;
          if (WordSet::instance().contains(simp)) {
            bestCorrDictW = std::max(bestCorrDictW, WordSet::instance().weightOf(simp));
          }
        }
        if (bestExistingDictW >= 2000 && bestExistingDictW >= bestCorrDictW) {
          effectiveTrust = true;
        }
      }
      if (effectiveTrust && !promoteHighFreq) {
        std::set<std::string> existing;
        for (const auto &w : words) existing.insert(w.text);
        if (insertHighFreqSlot2 && !words.empty()) {
          size_t insertPos = 1;
          size_t lifted = 0;
          for (auto &c : corrections) {
            if (!existing.insert(c.text).second) continue;
            const std::string simp =
                HanVariant::instance().loaded()
                    ? HanVariant::instance().toSimplified(c.text)
                    : c.text;
            if (lifted < 2 && WordSet::instance().loaded() &&
                WordSet::instance().contains(simp) &&
                WordSet::instance().weightOf(simp) >= 5000) {
              words.insert(words.begin() + static_cast<ptrdiff_t>(insertPos),
                           std::move(c));
              ++insertPos;
              ++lifted;
            } else {
              words.push_back(std::move(c));
            }
          }
        } else if (!highFreqMode || !WordSet::instance().loaded()) {
          for (auto &c : corrections) {
            if (existing.insert(c.text).second) {
              words.push_back(std::move(c));
            }
          }
        } else {
          // 合法输入的高词频倍率探测未达晋升门槛时，仅保留词典真词兜底，避免把非词典噪声碎片挂到合法句尾
          for (auto &c : corrections) {
            const std::string simp =
                HanVariant::instance().loaded()
                    ? HanVariant::instance().toSimplified(c.text)
                    : c.text;
            if (WordSet::instance().contains(simp) &&
                existing.insert(c.text).second) {
              words.push_back(std::move(c));
            }
          }
        }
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
  mixedOptions.doublePinyin = options.doublePinyin;
  mixedOptions.schema = effectiveSchema;
  mixedOptions.scene =
      AppSceneClassifier::classify(options.appId, options.inputScopeFlags);
  if (!words.empty() && !words.front().corrected && WordSet::instance().loaded()) {
    const std::string topSimp =
        HanVariant::instance().loaded()
            ? HanVariant::instance().toSimplified(words.front().text)
            : words.front().text;
    const uint64_t w =
        static_cast<uint64_t>(std::max(0, WordSet::instance().weightOf(topSimp)));
    mixedOptions.cnTopWeight = w;
    const bool whole =
        !words.front().comment.empty() &&
        candidateCoversWholeInput(words.front().text,
                                  normalizeCandidateSpelling(words.front().comment),
                                  activeCode, options.doublePinyin,
                                  effectiveSchema, false, -1);
    mixedOptions.hasWholeDictHit =
        whole && (WordSet::instance().contains(topSimp) || w > 0);
  }
  words = placeMixed(words, latin, input, mixedOptions);

  const std::vector<std::string> sentenceWords =
      UserWords::instance().sentenceWordsFor(
          activeCode, effectiveSchema, options.fuzzyRules, words, probe);

  // 用户词（含自动学习词、导入用户词库、应用专属词及单字）经平滑对数几率效用排序；
  // 残缺前缀（如双拼 3 键 uih、全拼残前缀 shih）严禁靠热槽/余温/OOV/应用词劫持首位；
  // 手动用户词与常用字词参组整句继续最优先置顶，原候选里的同名让位
  const bool isPrivateScope =
      options.privateInput ||
      AppSceneClassifier::isPrivateScope(options.inputScopeFlags);
  const bool isIncompletePrefix =
      !activeCode.empty() && !codeComplete(activeCode, options.doublePinyin);
  std::vector<LearnedCandidate> mergedLearned;
  mergedLearned.reserve(options.learnedCandidates.size() + 4);
  for (const auto &entry : options.learnedCandidates) {
    if (candidateFitsLength(entry.word, expected)) {
      mergedLearned.push_back(entry);
    }
  }
  if (!isPrivateScope && !options.noPersonalized && !options.appId.empty() &&
      !activeCode.empty() && !isIncompletePrefix) {
    for (const auto &appWord :
         AppWords::instance().candidatesFor(options.appId, activeCode, 2)) {
      if (candidateFitsLength(appWord, expected)) {
        const std::string display =
            (options.traditional && HanVariant::instance().loaded())
                ? HanVariant::instance().toTraditional(appWord)
                : appWord;
        mergedLearned.push_back(LearnedCandidate{display, 1, 0, 0.85, true});
      }
    }
  }
  if (!mergedLearned.empty()) {
    LearnedRankOptions rankOpts;
    rankOpts.incompletePrefix = isIncompletePrefix;
    words = rankWithLearnedBoost(std::move(words), mergedLearned, rankOpts);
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
  std::set<std::string> strictPinnedSet(options.priorityWords.begin(),
                                        options.priorityWords.end());
  strictPinnedSet.insert(sentenceWords.begin(), sentenceWords.end());
  std::set<std::string> learnedSet;
  for (const auto &entry : options.learnedCandidates) {
    learnedSet.insert(entry.word);
  }
  rankHomophones(words, activeCode, effectiveSchema, options, userWordSet,
                 strictPinnedSet, learnedSet, quickPhraseSet,
                 options.rerankTraceOut);
  words = attachEmoji(std::move(words), split.emojiByWord);
  if (!options.demoted.empty()) {
    words = demoteCandidates(std::move(words), options.demoted,
                             options.demotedApplied);
  } else if (options.demotedApplied != nullptr) {
    *options.demotedApplied = false;
  }
  Candidates finalWords =
      insertGuessCandidate(insertSymbol(std::move(words), symbol),
                           options.guessCandidate);

  // 智能助手候选（算式求值 / 日期时间 / 大写金额 / 单位进制 / 邮箱后缀）：
  // 永远放在槽位 #2/#3，绝不抢占槽位 #1（仅当原候选为空时才占首位）
  if (options.enableSmartHelpers && !isPrivateScope) {
    std::vector<std::string> topTexts;
    if (input.size() <= 10) {
      const size_t nTop = std::min<size_t>(3, finalWords.size());
      for (size_t i = 0; i < nTop; ++i) {
        topTexts.push_back(finalWords[i].text);
      }
    }
    const auto helpers = collectSmartHelperCandidates(
        input, options.editorContext, topTexts, options.nowEpochSec);
    if (!helpers.empty()) {
      std::set<std::string> present;
      for (const auto &c : finalWords) present.insert(c.text);
      size_t insertPos = finalWords.empty() ? 0 : 1;
      size_t insertedCount = 0;
      for (const auto &h : helpers) {
        if (insertedCount >= 2) break;
        if (h.text.empty() || !present.insert(h.text).second) continue;
        Candidate cand;
        cand.text = h.text;
        cand.comment = h.label;
        cand.index = -1;
        cand.source = CandidateSource::QuickPhrase;
        finalWords.insert(finalWords.begin() + static_cast<ptrdiff_t>(insertPos),
                          std::move(cand));
        ++insertPos;
        ++insertedCount;
      }
    }
  }
  if (options.evidencesOut != nullptr) {
    options.evidencesOut->clear();
    options.evidencesOut->reserve(finalWords.size());
    for (size_t i = 0; i < finalWords.size(); ++i) {
      const auto &item = finalWords[i];
      CandidateEvidence ev;
      ev.text = item.text;
      ev.spelling =
          startsWith(item.comment, "纠:") ? std::string() : normalizeCandidateSpelling(item.comment);
      ev.originalIndex = item.index >= 0 ? item.index : static_cast<int>(i);
      ev.source = item.source;
      ev.coversWholeInput = item.coversWholeInput;
      ev.corrected = item.corrected;
      ev.trustedDictionaryHit = item.trustedDictionaryHit;
      ev.dictionaryWeight = item.dictionaryWeight;
      ev.userPinned = item.userPinned;
      ev.userLearned = item.userLearned;
      ev.completion = item.completion;
      options.evidencesOut->push_back(std::move(ev));
    }
  }
  return finalWords;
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
  candidate.source = CandidateSource::MacBert;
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
