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
#include <unordered_set>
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
#include "core/quick_phrases.h"
#include "core/rare_chars.h"
#include "core/schema_kind.h"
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
                    const std::unordered_map<std::string, int> &learnedCountByWord,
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
    const auto learnedIt = learnedCountByWord.find(item.text);
    const bool isLearned = learnedIt != learnedCountByWord.end();
    const int learnedCount = isLearned ? std::max(1, learnedIt->second) : 0;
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
    const bool isSingleChar = utf8Length(simp) == 1;
    const uint64_t maxWeight =
        dictLoaded ? static_cast<uint64_t>(std::max(0, dict.weightOf(simp))) : 0;
    // 单字候选严格使用分读音词频权重（如 哪@ne=3 而非 哪@na=54439），避免多音字主读音词频污染罕见读音
    const uint64_t weight =
        (dictLoaded && isSingleChar && !normalizedSpelling.empty() &&
         normalizedSpelling.find('\'') == std::string::npos)
            ? static_cast<uint64_t>(
                  std::max(0, dict.weightOfReading(simp, normalizedSpelling)))
            : maxWeight;
    const bool exists = dictLoaded && (dict.contains(simp) || maxWeight > 0);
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
    item.userLearnedCount = learnedCount;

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
    ev.userLearnedCount = learnedCount;
    ev.readingWeight = weight;
    ev.maxWordWeight = maxWeight;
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

// 长句与四字短语（4-20 字非词典整句）同音神经 LM 消歧：
// 在严格保持原读音（0 编辑代价）的前提下，先对 >=6 字整句做单趟前缀链逐字惊奇度扫描，
// 围绕高惊奇度位置与汉语结构模式（A不AB / A没AB / A了AB / A一A / AA、易混功能字、
// 2/3 字同音词、高惊奇度单字及跨边界 2+2 / 1+2+1 重切分）按配额构造候选，
// 用随包 ONNX 神经语言模型做最多 2-3 轮贪心精修，并将胜出句置入槽位 #1（保留原句于槽位 #2）。
void refineLongSentenceWithLm(Candidates &words,
                              const std::vector<std::string> &initChars,
                              const std::vector<std::string> &syllables,
                              const AssembleOptions &options) {
  if (words.empty() || initChars.size() < 4 ||
      initChars.size() > static_cast<size_t>(kGuessMaxCandidateChars) ||
      syllables.size() != initChars.size() ||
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
  auto joinSlice = [](const std::vector<std::string> &v, size_t start, size_t len) {
    std::string out;
    for (size_t i = start; i < start + len && i < v.size(); ++i) out += v[i];
    return out;
  };

  const std::string initStr = joinVec(initChars);
  if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(initStr)) {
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

  // 小容量线程局部缓存：同一输入在翻页/预编辑刷新时零延迟复用，避免重复 ONNX 推理
  struct RefineCacheEntry {
    std::string key;
    std::string result;
  };
  static thread_local std::vector<RefineCacheEntry> s_cache;
  std::string cacheKey;
  if (options.blocked.empty()) {
    cacheKey.reserve(rerankerContext.size() + rightCtx.size() + initStr.size() +
                     top.comment.size() + 8);
    cacheKey += rerankerContext;
    cacheKey.push_back('\x1e');
    cacheKey += rightCtx;
    cacheKey.push_back('\x1e');
    cacheKey += initStr;
    cacheKey.push_back('\x1e');
    cacheKey += top.comment;
    for (const auto &entry : s_cache) {
      if (entry.key == cacheKey) {
        if (entry.result == initStr) return;
        const std::string display =
            (initStr != top.text && variants.loaded())
                ? variants.toTraditional(entry.result)
                : entry.result;
        if (display == top.text) return;
        const auto hit = std::find_if(words.begin(), words.end(),
                                      [&](const Candidate &item) {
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
        return;
      }
    }
  }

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
  auto particleForSyllable = [](const std::string &syl) -> const char * {
    if (syl == "bu") return "不";
    if (syl == "mei") return "没";
    if (syl == "yi") return "一";
    if (syl == "le") return "了";
    return nullptr;
  };
  auto isConfusableLead = [](const std::string &ch) {
    return ch == "在" || ch == "再" || ch == "那" || ch == "哪";
  };

  auto isBuCollisionTail = [](const std::string &ch) {
    return ch == "部" || ch == "步" || ch == "补" || ch == "布" ||
           ch == "捕" || ch == "埠";
  };

  struct Proposal {
    std::string text;
    float suspScore = 0.0f;
    uint64_t candWeight = 0;
    uint64_t origSpanWeight = 0;
    bool pronounOnly = false;
    bool structural = false;
    bool breaksDict3 = false;
    float structBonus = 0.0f;
    bool orphanRescue = false;
  };

  const size_t n = initChars.size();
  std::vector<std::string> curChars = initChars;
  std::string cur = initStr;

  // 若 Rime 同读音 N-best 中已有显著更通顺的整句（且无纠错），先以它作为精修起点
  {
    std::vector<std::string> seedCands;
    seedCands.push_back(cur);
    const size_t scanN = std::min<size_t>(words.size(), 8);
    for (size_t i = 1; i < scanN && seedCands.size() < 6; ++i) {
      const auto &item = words[i];
      if (item.corrected || item.rare || item.comment != top.comment) continue;
      if (hanCount(item.text) != static_cast<int>(n)) continue;
      const std::string simp = variants.loaded() ? variants.toSimplified(item.text) : item.text;
      if (simp == cur || utf8Length(simp) != n) continue;
      if (options.blocked.count(item.text) > 0 || options.blocked.count(simp) > 0) continue;
      if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(simp)) continue;
      if (std::find(seedCands.begin(), seedCands.end(), simp) == seedCands.end()) {
        seedCands.push_back(simp);
      }
    }
    if (seedCands.size() >= 2) {
      const auto sc = OnnxSentenceGuessRunner::rankOrdinaryCandidates(
          rerankerContext, seedCands, nullptr, nullptr, rightCtx);
      if (sc.size() == seedCands.size() && std::isfinite(sc[0])) {
        size_t bestI = 0;
        float bestS = sc[0] * static_cast<float>(n);
        const float leadBase = (n >= 5) ? 0.85f : 1.15f;
        for (size_t idx = 1; idx < sc.size(); ++idx) {
          if (!std::isfinite(sc[idx])) continue;
          const float candS = sc[idx] * static_cast<float>(n);
          if (candS - bestS > leadBase + 0.35f * static_cast<float>(idx)) {
            bestS = candS;
            bestI = idx;
          }
        }
        if (bestI > 0) {
          cur = seedCands[bestI];
          curChars = utf8Split(cur);
        }
      }
    }
  }

  const int maxRounds = (n >= 8) ? 3 : 2;
  bool scoredCleanly = false;
  bool scorerFailed = false;
  for (int round = 0; round < maxRounds; ++round) {
    // 1) 单趟前缀链逐字惊奇度扫描（前缀树节点数与单句打分完全相同，仅需 ~2-3ms）
    std::vector<float> lp(n, -6.0f);
    std::vector<bool> hot(n, false);
    float baseTotal = 0.0f;
    bool hasBaseTotal = false;

    if (n >= 6) {
      std::vector<std::string> prefixes;
      prefixes.reserve(n);
      std::string acc;
      for (size_t k = 0; k < n; ++k) {
        acc += curChars[k];
        prefixes.push_back(acc);
      }
      const auto psc = OnnxSentenceGuessRunner::rankOrdinaryCandidates(
          rerankerContext, prefixes, nullptr, nullptr, "");
      if (psc.size() == n && std::isfinite(psc.back())) {
        scoredCleanly = true;
        float prev = 0.0f;
        for (size_t k = 0; k < n; ++k) {
          const float tot = psc[k] * static_cast<float>(k + 1);
          lp[k] = tot - prev;
          prev = tot;
        }
        if (rightCtx.empty()) {
          baseTotal = psc.back() * static_cast<float>(n);
          hasBaseTotal = true;
        }
        std::vector<size_t> byLp(n);
        for (size_t i = 0; i < n; ++i) byLp[i] = i;
        std::sort(byLp.begin(), byLp.end(),
                  [&](size_t a, size_t b) { return lp[a] < lp[b]; });
        const size_t topHot = std::min<size_t>(5, n);
        for (size_t k = 0; k < topHot; ++k) hot[byLp[k]] = true;
        for (size_t i = 0; i < n; ++i) {
          if (lp[i] <= -5.5f) hot[i] = true;
          if (i + 1 < n && lp[i + 1] <= -6.5f) {
            hot[i] = true;
            hot[i + 1] = true;
          }
        }
      } else {
        std::fill(hot.begin(), hot.end(), true);
      }
    } else {
      std::fill(hot.begin(), hot.end(), true);
    }

    // 检测词边界处的极端高惊奇孤字（如「完全不同+顺」中「顺」lp=-10.2 且与左右邻字均不成词）
    auto isStrandedOrphan = [&](size_t pos) -> bool {
      if (pos >= n || lp[pos] > -9.2f) return false;
      if (pos > 0 && dict.weightOf(curChars[pos - 1] + curChars[pos]) >= 100) {
        return false;
      }
      if (pos + 1 < n &&
          dict.weightOf(curChars[pos] + curChars[pos + 1]) >= 100) {
        return false;
      }
      if (pos >= 2 && dict.weightOf(joinSlice(curChars, pos - 2, 3)) >= 200) {
        return false;
      }
      if (pos >= 1 && pos + 1 < n &&
          dict.weightOf(joinSlice(curChars, pos - 1, 3)) >= 200) {
        return false;
      }
      if (pos + 2 < n && dict.weightOf(joinSlice(curChars, pos, 3)) >= 200) {
        return false;
      }
      return true;
    };

    // 选择性保护：锁定 4+ 字词典词（高频恒锁，低频无极端惊奇峰时锁定如「堵在路上」；
    // 若紧邻词尾/词首出现极端惊奇孤字，放开贴边单字以便跨界重切如「完全不同顺 -> 完全不通顺」）
    // 与稳固 3 字词（如「冰美式 / 连接池」），同时放行低权误切 3 字词（如「大堡礁」310）
    // 与「在/再/那/哪」开头的 3 字搭配（如「在过去」）
    std::vector<bool> locked(n, false);
    for (size_t i = 0; i < n; ++i) {
      const size_t maxLen = std::min<size_t>(8, n - i);
      for (size_t len = 4; len <= maxLen; ++len) {
        const int w4 = dict.weightOf(joinSlice(curChars, i, len));
        bool shouldLock = (w4 >= 1000);
        if (!shouldLock && w4 >= 50) {
          float worst = 0.0f;
          for (size_t k = i; k < i + len; ++k) worst = std::min(worst, lp[k]);
          shouldLock = (worst > -8.5f);
        }
        if (shouldLock) {
          const bool rightOrphan = (i + len < n) && isStrandedOrphan(i + len);
          const bool leftOrphan = (i > 0) && isStrandedOrphan(i - 1);
          for (size_t k = i; k < i + len; ++k) {
            if (rightOrphan && k + 1 == i + len) continue;
            if (leftOrphan && k == i) continue;
            locked[k] = true;
          }
        }
      }
      if (i + 3 <= n) {
        const int w3 = dict.weightOf(joinSlice(curChars, i, 3));
        if (w3 >= 800 && !isConfusableLead(curChars[i])) {
          for (size_t k = i; k < i + 3; ++k) locked[k] = true;
        } else if (w3 >= 400 && !isConfusableLead(curChars[i])) {
          float worst = 0.0f;
          const size_t endChk = std::min(n, i + 4);
          for (size_t k = i; k < endChk; ++k) worst = std::min(worst, lp[k]);
          if (worst > -8.5f) {
            for (size_t k = i; k < i + 3; ++k) locked[k] = true;
          }
        }
      }
    }

    auto maxTouchingWeight = [&](size_t start, size_t len) -> uint64_t {
      uint64_t mx = 0;
      if (len == 2) {
        mx = std::max<uint64_t>(
            mx, static_cast<uint64_t>(
                    std::max(0, dict.weightOf(curChars[start] + curChars[start + 1]))));
      } else if (len == 3) {
        mx = std::max<uint64_t>(
            mx, static_cast<uint64_t>(
                    std::max(0, dict.weightOf(joinSlice(curChars, start, 3)))));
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

    auto breaksDict3 = [&](size_t start, size_t len,
                           const std::vector<std::string> &nextChars) -> bool {
      if (n < 3) return false;
      const size_t sMin = (start >= 2) ? (start - 2) : 0;
      const size_t sMax = std::min(n - 3, start + len - 1);
      for (size_t s = sMin; s <= sMax; ++s) {
        if (dict.weightOf(joinSlice(curChars, s, 3)) >= 300 &&
            dict.weightOf(joinSlice(nextChars, s, 3)) < 200) {
          return true;
        }
      }
      return false;
    };

    auto spanSusp = [&](size_t start, size_t len) -> float {
      float mn = 0.0f;
      for (size_t k = start; k < start + len && k < n; ++k) {
        mn = std::min(mn, lp[k]);
      }
      if (start + len < n) {
        mn = std::min(mn, lp[start + len] + 0.8f);
      }
      return mn;
    };

    std::vector<Proposal> bStruct, bConf, bWord2, bChar1, bReseg;
    auto pushIfValid = [&](std::vector<Proposal> &bucket, std::string text,
                           float susp, uint64_t candW, uint64_t origW,
                           bool pronoun, bool structural, bool breaks3,
                           float structBonus = 0.0f,
                           bool orphanRescue = false) {
      if (text == cur || options.blocked.count(text) > 0) return;
      bucket.push_back(Proposal{std::move(text), susp, candW, origW, pronoun,
                                structural, breaks3, structBonus,
                                orphanRescue});
    };

    // 2.1 汉语重叠/正反问结构模式：A不AB / A没AB / A了AB / A不A得B / A一A / A不A / AA
    for (size_t i = 0; i + 2 < n; ++i) {
      if (syllables[i] != syllables[i + 2]) continue;
      const char *mid = particleForSyllable(syllables[i + 1]);
      if (mid == nullptr) continue;
      const std::string midStr(mid);
      const bool isPolar = (midStr == "不" || midStr == "没");
      if (i + 3 < n) {
        const std::string origLeft2 = curChars[i] + curChars[i + 1];
        const std::string origRight2 = curChars[i + 2] + curChars[i + 3];
        const uint64_t origAbW =
            static_cast<uint64_t>(std::max(0, dict.weightOf(origRight2)));
        const bool isBuCollision =
            midStr == "不" && isBuCollisionTail(curChars[i + 1]) &&
            origLeft2 != origRight2;
        const std::string k2 = syllables[i + 2] + " " + syllables[i + 3];
        for (const auto &w2 : readings.wordsForSyllables(k2, 6)) {
          if (w2.weight < 200) continue;
          const auto w2c = utf8Split(w2.word);
          if (w2c.size() != 2) continue;
          if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(w2.word)) continue;
          std::vector<std::string> next = curChars;
          next[i] = w2c[0];
          next[i + 1] = midStr;
          next[i + 2] = w2c[0];
          next[i + 3] = w2c[1];
          // 校正因果 LM 对书面词「X部/X补 + AB」及「A不A + 孤字」的结构偏置
          float bonus = 0.0f;
          if (isPolar) {
            if (isBuCollision && w2.weight >= 1000) {
              // 异字 X部+AB（如 面部免费 / 西部希望 / 餐补参与）的书面偏置更强，
              // 与同字真词（如 内部内容 / 面部面霜）拉开安全间隔
              bonus += (curChars[i] != w2c[0]) ? 4.0f : 2.8f;
            } else if (curChars[i + 1] == midStr) {
              if (w2.weight >= 1000 && w2.weight > origAbW * 3) {
                const double ratio = std::log(
                    (static_cast<double>(w2.weight) + 50.0) /
                    (static_cast<double>(origAbW) + 50.0));
                bonus += static_cast<float>(std::clamp(0.60 * ratio, 0.0, 4.2));
              } else if (curChars[i] != curChars[i + 2] &&
                         origRight2 == w2.word &&
                         dict.weightOf(origLeft2) < 300) {
                bonus += 1.2f;
              }
            }
            const double abPrior =
                std::log((static_cast<double>(w2.weight) + 50.0) / 1000.0);
            bonus += static_cast<float>(std::clamp(0.40 * abPrior, -0.6, 0.8));
          }
          pushIfValid(bStruct, joinVec(next), -20.0f, w2.weight, origAbW, false,
                      true, false, bonus);
        }
      }
      // 可能补语正反问：A不A得B（如 做不做得完 / 吃不吃得完 / 看不看得见 / 来不来得及）
      if (midStr == "不" && i + 4 < n && syllables[i + 3] == "de") {
        std::vector<std::string> verbs;
        verbs.push_back(curChars[i + 2]);
        if (curChars[i] != curChars[i + 2]) {
          verbs.push_back(curChars[i]);
        }
        if (OnnxSentenceGuessRunner::isTextInRerankerVocab("得")) {
          const auto tails = readings.topCharsForSyllable(syllables[i + 4], 4);
          for (const auto &verb : verbs) {
            if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(verb)) continue;
            for (const auto &tailCh : tails) {
              if (dict.weightOf(tailCh) < 500) continue;
              if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(tailCh)) continue;
              std::vector<std::string> next = curChars;
              next[i] = verb;
              next[i + 1] = midStr;
              next[i + 2] = verb;
              next[i + 3] = "得";
              next[i + 4] = tailCh;
              const uint64_t tw =
                  static_cast<uint64_t>(std::max(500, dict.weightOf(tailCh)));
              pushIfValid(bStruct, joinVec(next), -19.0f, tw, 0, false, true,
                          false, 0.3f);
            }
          }
        }
      }
      if (curChars[i] != curChars[i + 2]) {
        for (const std::string &rep : {curChars[i + 2], curChars[i]}) {
          if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(rep)) continue;
          std::vector<std::string> next = curChars;
          next[i] = rep;
          next[i + 1] = midStr;
          next[i + 2] = rep;
          const uint64_t rw = static_cast<uint64_t>(std::max(500, dict.weightOf(rep)));
          pushIfValid(bStruct, joinVec(next), -18.0f, rw, 0, false, true, false);
        }
      }
    }
    for (size_t i = 0; i + 1 < n; ++i) {
      if (syllables[i] == syllables[i + 1] && curChars[i] != curChars[i + 1]) {
        for (const std::string &rep : {curChars[i], curChars[i + 1]}) {
          if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(rep)) continue;
          std::vector<std::string> next = curChars;
          next[i] = rep;
          next[i + 1] = rep;
          const uint64_t rw =
              static_cast<uint64_t>(std::max(500, dict.weightOf(rep + rep)));
          pushIfValid(bStruct, joinVec(next), -15.0f, rw, 0, false, true, false);
        }
      }
    }

    // 极通顺长句快速短路：无结构触发且全句最差字惊奇度 > -6.0（且无高惊奇易混词）时直接结束
    if (round == 0 && n >= 6 && hasBaseTotal && bStruct.empty()) {
      float worstLp = 0.0f;
      bool hotConf = false;
      for (size_t i = 0; i < n; ++i) {
        worstLp = std::min(worstLp, lp[i]);
        if (lp[i] <= -4.2f) {
          for (const auto &grp : kConfusionGroups) {
            if (std::find(grp.begin(), grp.end(), curChars[i]) != grp.end()) {
              hotConf = true;
              break;
            }
          }
        }
      }
      if (worstLp > -6.0f && !hotConf) break;
    }

    // 2.2 易混同音功能字替换
    for (size_t i = 0; i < n; ++i) {
      if (locked[i]) continue;
      for (const auto &grp : kConfusionGroups) {
        if (std::find(grp.begin(), grp.end(), curChars[i]) == grp.end()) continue;
        const bool isPron = isPronounChar(curChars[i]);
        const uint64_t origW = maxTouchingWeight(i, 1);
        const float sp = spanSusp(i, 1) + (isPron ? 5.0f : 0.0f);
        for (const auto &alt : grp) {
          if (alt == curChars[i]) continue;
          if (!dict.hasReading(alt, syllables[i]) ||
              !OnnxSentenceGuessRunner::isTextInRerankerVocab(alt)) {
            continue;
          }
          std::vector<std::string> next = curChars;
          next[i] = alt;
          pushIfValid(bConf, joinVec(next), sp, 5000, origW, isPron, false,
                      breaksDict3(i, 1, next));
        }
      }
    }

    // 2.3 2 字 / 3 字同音词典竞争替换（热点跨度深查前 8，普通跨度查前 3）
    for (size_t i = 0; i + 1 < n; ++i) {
      if (locked[i] && locked[i + 1]) continue;
      const bool isHot = hot[i] || hot[i + 1];
      const std::string orig2 = curChars[i] + curChars[i + 1];
      const uint64_t orig2W = static_cast<uint64_t>(std::max(0, dict.weightOf(orig2)));
      const size_t lim = isHot ? 8 : 3;
      const float sp = spanSusp(i, 2) + (isHot ? 0.0f : 4.0f);
      const std::string key = syllables[i] + " " + syllables[i + 1];
      for (const auto &alt : readings.wordsForSyllables(key, lim)) {
        if (alt.word == orig2 || alt.weight < 100) continue;
        if (!isHot && orig2W >= 200000 && alt.weight < 300) continue;
        const auto altChars = utf8Split(alt.word);
        if (altChars.size() != 2) continue;
        if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(alt.word)) continue;
        std::vector<std::string> next = curChars;
        next[i] = altChars[0];
        next[i + 1] = altChars[1];
        uint64_t touchW = orig2W;
        if (i > 0) {
          const uint64_t lw = static_cast<uint64_t>(
              std::max(0, dict.weightOf(curChars[i - 1] + curChars[i])));
          const int nextLw = dict.weightOf(next[i - 1] + next[i]);
          if (nextLw < 300) touchW = std::max(touchW, lw);
        }
        if (i + 2 < n) {
          const uint64_t rw = static_cast<uint64_t>(
              std::max(0, dict.weightOf(curChars[i + 1] + curChars[i + 2])));
          const int nextRw = dict.weightOf(next[i + 1] + next[i + 2]);
          if (nextRw < 300) touchW = std::max(touchW, rw);
        }
        const bool breaks3 = breaksDict3(i, 2, next);
        const bool rescue =
            orig2W == 0 && touchW == 0 && alt.weight >= 300 && !breaks3 &&
            (isStrandedOrphan(i) || isStrandedOrphan(i + 1));
        pushIfValid(bWord2, joinVec(next), sp, alt.weight, touchW, false, false,
                    breaks3, 0.0f, rescue);
      }
    }
    for (size_t i = 0; i + 2 < n; ++i) {
      if (!(hot[i] || hot[i + 1] || hot[i + 2])) continue;
      if (locked[i] && locked[i + 1] && locked[i + 2]) continue;
      const std::string orig3 = joinSlice(curChars, i, 3);
      const uint64_t orig3W =
          static_cast<uint64_t>(std::max(0, dict.weightOf(orig3)));
      const std::string key =
          syllables[i] + " " + syllables[i + 1] + " " + syllables[i + 2];
      const float sp = spanSusp(i, 3) - 1.0f;
      for (const auto &alt : readings.wordsForSyllables(key, 3)) {
        if (alt.word == orig3 || alt.weight < 200) continue;
        const auto altChars = utf8Split(alt.word);
        if (altChars.size() != 3) continue;
        if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(alt.word)) continue;
        std::vector<std::string> next = curChars;
        next[i] = altChars[0];
        next[i + 1] = altChars[1];
        next[i + 2] = altChars[2];
        const bool leftSafe =
            i == 0 || dict.weightOf(curChars[i - 1] + curChars[i]) < 300 ||
            dict.weightOf(next[i - 1] + next[i]) >= 300 ||
            (i >= 2 && dict.weightOf(curChars[i - 2] + curChars[i - 1]) >= 300);
        const bool rightSafe =
            i + 3 >= n || dict.weightOf(curChars[i + 2] + curChars[i + 3]) < 300 ||
            dict.weightOf(next[i + 2] + next[i + 3]) >= 300 ||
            (i + 4 < n && dict.weightOf(curChars[i + 3] + curChars[i + 4]) >= 300);
        const bool rescue =
            orig3W == 0 && leftSafe && rightSafe && alt.weight >= 300 &&
            (isStrandedOrphan(i) || isStrandedOrphan(i + 1) ||
             isStrandedOrphan(i + 2));
        pushIfValid(bWord2, joinVec(next), sp, alt.weight,
                    rescue ? 0 : maxTouchingWeight(i, 3), false, false, false,
                    0.0f, rescue);
      }
    }

    // 2.4 单字同音替换（热点位置深查前 7，每位置最多贡献 4 条，防止单一热点吃满配额）
    auto readingMatchedWeight = [&](const std::string &w,
                                    const std::string &sylKey) -> int {
      for (const auto &entry : readings.wordsForSyllables(sylKey, 10)) {
        if (entry.word == w) return static_cast<int>(entry.weight);
      }
      return 0;
    };
    for (size_t i = 0; i < n; ++i) {
      if (locked[i]) continue;
      const bool isHot = hot[i];
      const uint64_t origTouch = maxTouchingWeight(i, 1);
      const uint64_t origChW = static_cast<uint64_t>(std::max(0, dict.weightOf(curChars[i])));
      const float sp = spanSusp(i, 1);
      const auto topChars = readings.topCharsForSyllable(syllables[i], isHot ? 7 : 4);
      size_t addedAtPos = 0;
      for (size_t rank = 0; rank < topChars.size(); ++rank) {
        const auto &ch = topChars[rank];
        if (ch == curChars[i]) continue;
        // 保护已成形的 A不AB / A没AB 词尾（如 退不退货），严禁高词频孤字（如 或）砸碎词典词 AB
        if (i >= 3 && curChars[i - 3] == curChars[i - 1] &&
            (curChars[i - 2] == "不" || curChars[i - 2] == "没") &&
            dict.weightOf(curChars[i - 1] + curChars[i]) >= 200) {
          const int newAbW = readingMatchedWeight(
              curChars[i - 1] + ch, syllables[i - 1] + " " + syllables[i]);
          if (newAbW < 200) continue;
        }
        // 拦截多音字跨读音假朋友：若替换后与相邻字拼出高频词典词（如 du zai 下「都在」42624），
        // 但该词典词并不具备当前输入的双音节读音，则严禁让语言模型按另一读音（dou zai）误评分
        bool polyphoneTrap = false;
        uint64_t bestW = 0;
        bool formed3 = false;
        if (i >= 1) {
          const std::string w2s = curChars[i - 1] + ch;
          const int rw =
              readingMatchedWeight(w2s, syllables[i - 1] + " " + syllables[i]);
          if (rw >= 300) {
            bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(rw));
          } else if (rw == 0 && dict.weightOf(w2s) >= 1000) {
            polyphoneTrap = true;
          }
        }
        if (!polyphoneTrap && i + 1 < n) {
          const std::string w2s = ch + curChars[i + 1];
          const int rw =
              readingMatchedWeight(w2s, syllables[i] + " " + syllables[i + 1]);
          if (rw >= 300) {
            bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(rw));
          } else if (rw == 0 && dict.weightOf(w2s) >= 1000) {
            polyphoneTrap = true;
          }
        }
        if (polyphoneTrap) continue;
        if (i >= 2) {
          const int w3 = readingMatchedWeight(
              curChars[i - 2] + curChars[i - 1] + ch,
              syllables[i - 2] + " " + syllables[i - 1] + " " + syllables[i]);
          if (w3 >= 200) {
            bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(w3));
            formed3 = true;
          }
        }
        if (i >= 1 && i + 1 < n) {
          const int w3 = readingMatchedWeight(
              curChars[i - 1] + ch + curChars[i + 1],
              syllables[i - 1] + " " + syllables[i] + " " + syllables[i + 1]);
          if (w3 >= 200) {
            bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(w3));
            formed3 = true;
          }
        }
        if (i + 2 < n) {
          const int w3 = readingMatchedWeight(
              ch + curChars[i + 1] + curChars[i + 2],
              syllables[i] + " " + syllables[i + 1] + " " + syllables[i + 2]);
          if (w3 >= 200) {
            bestW = std::max<uint64_t>(bestW, static_cast<uint64_t>(w3));
            formed3 = true;
          }
        }
        if (bestW == 0) {
          const int chW = dict.weightOf(ch);
          if (isHot && chW >= 800) {
            bestW = static_cast<uint64_t>(chW);
          } else if (rank < 2 && chW >= 5000) {
            bestW = static_cast<uint64_t>(chW);
          } else {
            continue;
          }
        }
        if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(ch)) continue;
        std::vector<std::string> next = curChars;
        next[i] = ch;
        const uint64_t effOrigW =
            formed3 ? 0 : (origTouch >= 300 ? origTouch : origChW);
        // 同一位置按顺位轻度递增 susp，使多个高惊奇位置的 top-2 都能公平进入批处理
        const float effSusp = sp + static_cast<float>(addedAtPos) * 0.85f -
                              (formed3 ? 2.0f : 0.0f) + (isHot ? 0.0f : 4.0f);
        pushIfValid(bChar1, joinVec(next), effSusp, bestW, effOrigW, false, false,
                    breaksDict3(i, 1, next));
        if (++addedAtPos >= 4) break;
      }
    }

    // 2.5 极高惊奇度 4 字跨界重切分（2+2 如「大堡礁本->打包脚本」、1+2+1 如「剑三试听->减三十挺」）
    for (size_t i = 0; i + 3 < n; ++i) {
      if (locked[i] || locked[i + 1] || locked[i + 2] || locked[i + 3]) continue;
      float sp4 = 0.0f;
      for (size_t k = i; k < i + 4; ++k) sp4 = std::min(sp4, lp[k]);
      if (sp4 > -8.5f) continue;
      const std::string cur4 = joinSlice(curChars, i, 4);
      const auto lefts =
          readings.wordsForSyllables(syllables[i] + " " + syllables[i + 1], 2);
      const auto rights =
          readings.wordsForSyllables(syllables[i + 2] + " " + syllables[i + 3], 2);
      for (const auto &lw : lefts) {
        if (lw.weight < 300) continue;
        const auto lc = utf8Split(lw.word);
        if (lc.size() != 2 || !OnnxSentenceGuessRunner::isTextInRerankerVocab(lw.word)) continue;
        for (const auto &rw : rights) {
          if (rw.weight < 300 || lw.word + rw.word == cur4) continue;
          const auto rc = utf8Split(rw.word);
          if (rc.size() != 2 || !OnnxSentenceGuessRunner::isTextInRerankerVocab(rw.word)) continue;
          std::vector<std::string> next = curChars;
          next[i] = lc[0];
          next[i + 1] = lc[1];
          next[i + 2] = rc[0];
          next[i + 3] = rc[1];
          pushIfValid(bReseg, joinVec(next), sp4, std::min(lw.weight, rw.weight),
                      maxTouchingWeight(i, 4), false, false, false);
        }
      }
      const auto mids =
          readings.wordsForSyllables(syllables[i + 1] + " " + syllables[i + 2], 1);
      if (!mids.empty() && mids[0].weight >= 2000 &&
          mids[0].word != (curChars[i + 1] + curChars[i + 2]) &&
          OnnxSentenceGuessRunner::isTextInRerankerVocab(mids[0].word)) {
        const auto mc = utf8Split(mids[0].word);
        if (mc.size() == 2) {
          const auto c0s = readings.topCharsForSyllable(syllables[i], 4);
          const auto c3s = readings.topCharsForSyllable(syllables[i + 3], 2);
          for (const auto &c0 : c0s) {
            if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(c0)) continue;
            for (const auto &c3 : c3s) {
              if (!OnnxSentenceGuessRunner::isTextInRerankerVocab(c3)) continue;
              if (c0 + mids[0].word + c3 == cur4) continue;
              std::vector<std::string> next = curChars;
              next[i] = c0;
              next[i + 1] = mc[0];
              next[i + 2] = mc[1];
              next[i + 3] = c3;
              pushIfValid(bReseg, joinVec(next), sp4 + 1.5f, mids[0].weight,
                          maxTouchingWeight(i, 4), false, false, false);
            }
          }
        }
      }
      // 1+3（如 显示一下 -> 先+试一下）与 3+1 跨边界词典重切分
      const auto right3s = readings.wordsForSyllables(
          syllables[i + 1] + " " + syllables[i + 2] + " " + syllables[i + 3], 2);
      for (const auto &w3 : right3s) {
        if (w3.weight < 300 || !OnnxSentenceGuessRunner::isTextInRerankerVocab(w3.word)) continue;
        const auto w3c = utf8Split(w3.word);
        if (w3c.size() != 3) continue;
        for (const auto &c0 : readings.topCharsForSyllable(syllables[i], 3)) {
          if (dict.weightOf(c0) < 1000 || !OnnxSentenceGuessRunner::isTextInRerankerVocab(c0)) continue;
          if (c0 + w3.word == cur4) continue;
          std::vector<std::string> next = curChars;
          next[i] = c0;
          next[i + 1] = w3c[0];
          next[i + 2] = w3c[1];
          next[i + 3] = w3c[2];
          pushIfValid(bReseg, joinVec(next), sp4 + 0.5f, w3.weight,
                      maxTouchingWeight(i, 4), false, false, false);
        }
      }
      const auto left3s = readings.wordsForSyllables(
          syllables[i] + " " + syllables[i + 1] + " " + syllables[i + 2], 2);
      for (const auto &w3 : left3s) {
        if (w3.weight < 300 || !OnnxSentenceGuessRunner::isTextInRerankerVocab(w3.word)) continue;
        const auto w3c = utf8Split(w3.word);
        if (w3c.size() != 3) continue;
        for (const auto &c3 : readings.topCharsForSyllable(syllables[i + 3], 3)) {
          if (dict.weightOf(c3) < 1000 || !OnnxSentenceGuessRunner::isTextInRerankerVocab(c3)) continue;
          if (w3.word + c3 == cur4) continue;
          std::vector<std::string> next = curChars;
          next[i] = w3c[0];
          next[i + 1] = w3c[1];
          next[i + 2] = w3c[2];
          next[i + 3] = c3;
          pushIfValid(bReseg, joinVec(next), sp4 + 0.5f, w3.weight,
                      maxTouchingWeight(i, 4), false, false, false);
        }
      }
    }

    // 3) 按家族配额均衡合并候选（上限 32 条），防止单一类别挤占掉关键修复候选
    constexpr size_t kMaxBatchProposals = 32;
    std::vector<Proposal> ranked;
    ranked.reserve(kMaxBatchProposals);
    std::unordered_set<std::string> seenTexts;
    seenTexts.reserve(64);
    auto cmpProp = [](const Proposal &a, const Proposal &b) {
      if (std::fabs(a.suspScore - b.suspScore) > 1e-4f) {
        return a.suspScore < b.suspScore;
      }
      if (a.candWeight != b.candWeight) return a.candWeight > b.candWeight;
      return a.text < b.text;
    };
    auto takeFrom = [&](std::vector<Proposal> &bucket, size_t cap) {
      if (bucket.empty() || cap == 0 || ranked.size() >= kMaxBatchProposals) return;
      std::sort(bucket.begin(), bucket.end(), cmpProp);
      size_t added = 0;
      for (const auto &item : bucket) {
        if (added >= cap || ranked.size() >= kMaxBatchProposals) break;
        if (seenTexts.insert(item.text).second) {
          ranked.push_back(item);
          ++added;
        }
      }
    };
    takeFrom(bStruct, 6);
    takeFrom(bConf, 6);
    takeFrom(bReseg, 6);
    takeFrom(bWord2, 14);
    takeFrom(bChar1, 12);
    if (ranked.size() < kMaxBatchProposals) {
      takeFrom(bWord2, kMaxBatchProposals - ranked.size());
      takeFrom(bChar1, kMaxBatchProposals - ranked.size());
      takeFrom(bReseg, kMaxBatchProposals - ranked.size());
      takeFrom(bConf, kMaxBatchProposals - ranked.size());
    }
    if (ranked.empty()) break;

    std::vector<std::string> batch;
    batch.reserve((hasBaseTotal ? 0 : 1) + ranked.size());
    if (!hasBaseTotal) batch.push_back(cur);
    for (const auto &p : ranked) batch.push_back(p.text);

    const auto scores = OnnxSentenceGuessRunner::rankOrdinaryCandidates(
        rerankerContext, batch, nullptr, nullptr, rightCtx);
    if (scores.size() != batch.size()) {
      scorerFailed = true;
      break;
    }
    size_t scoreOffset = 0;
    if (!hasBaseTotal) {
      if (!std::isfinite(scores[0])) {
        scorerFailed = true;
        break;
      }
      baseTotal = scores[0] * static_cast<float>(n);
      scoreOffset = 1;
    }
    scoredCleanly = true;

    size_t bestIdx = ranked.size();
    float bestEff = 0.0f;
    float bestRawDelta = 0.0f;
    for (size_t i = 0; i < ranked.size(); ++i) {
      const float sc = scores[scoreOffset + i];
      if (!std::isfinite(sc)) continue;
      const auto &p = ranked[i];
      const float delta = sc * static_cast<float>(n) - baseTotal;
      float freqAdj = 0.0f;
      if (!p.structural && p.candWeight > 0) {
        if (p.origSpanWeight > 0) {
          const double ratio = std::log((static_cast<double>(p.origSpanWeight) + 50.0) /
                                        (static_cast<double>(p.candWeight) + 50.0));
          if (ratio > 0.0) {
            freqAdj = -0.25f * static_cast<float>(std::min(3.0, ratio));
          } else {
            freqAdj = -0.20f * static_cast<float>(std::max(-2.0, ratio));
          }
        } else {
          // 替换非词片段（如「大堡礁本 -> 打包脚本 / 打爆脚本」）时，对词频更高的词典词给轻微先验偏置
          const double prior = std::log((static_cast<double>(p.candWeight) + 50.0) / 800.0);
          freqAdj = static_cast<float>(std::clamp(prior * 0.15, -0.35, 0.35));
          if (p.orphanRescue && freqAdj < 0.0f) freqAdj = 0.0f;
        }
      }
      const float effDelta =
          delta + freqAdj + p.structBonus - (p.breaksDict3 ? 2.0f : 0.0f);
      float minDelta = 1.9f;
      if (p.structural) {
        minDelta = 0.8f;
      } else if (p.pronounOnly && rerankerContext.empty()) {
        minDelta = 4.2f;
      } else if (p.orphanRescue && delta >= 0.10f) {
        // 词边界极端孤字救援（如 完全不同+顺 -> 完全+不通+通顺）：
        // 原跨度完全不成词、孤字惊奇度 <= -9.2 且替换后两侧均成词，模型自身亦偏好替换句
        minDelta = 0.10f;
      } else if (p.suspScore <= -9.2f && p.candWeight >= 500 &&
                 p.origSpanWeight == 0) {
        // 极端语义崩塌且原跨度不成词、替换后成词（如 不同顺 -> 不通顺）
        minDelta = 0.8f;
      } else if (p.suspScore <= -9.2f && p.candWeight >= 500 &&
                 p.origSpanWeight < 5000) {
        // 极端语义崩塌且非超高频原词（如 调高亮度 -> 调高两度）
        minDelta = 1.0f;
      } else if (p.suspScore <= -8.8f && p.candWeight >= 500) {
        // 极端语义崩塌处避免对高频原词双重叠加惩罚（如 下午可能由于 -> 下午可能有雨）
        minDelta = 1.6f;
      } else if (p.origSpanWeight >= 5000) {
        minDelta = 2.4f;
      }
      if (effDelta >= minDelta && effDelta > bestEff) {
        bestEff = effDelta;
        bestRawDelta = delta;
        bestIdx = i;
      }
    }
    if (bestIdx >= ranked.size()) break;
    const bool wonStructural = ranked[bestIdx].structural;
    cur = ranked[bestIdx].text;
    curChars = utf8Split(cur);
    if (wonStructural && n == 4) break;
    if (bestRawDelta < 1.8f && bestEff < 2.2f) break;
  }

  if (!cacheKey.empty() && scoredCleanly && !scorerFailed) {
    if (s_cache.size() >= 32) s_cache.erase(s_cache.begin());
    s_cache.push_back(RefineCacheEntry{std::move(cacheKey), cur});
  }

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
    refineLongSentenceWithLm(words, chars, syllables, options);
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
  if (candidate.text != top.text) {
    const auto hit = std::find_if(words.begin(), words.end(), [&](const Candidate &item) {
      return item.text == candidate.text;
    });
    if (hit != words.end()) {
      std::rotate(words.begin(), hit, hit + 1);
    } else {
      words.insert(words.begin(), std::move(candidate));
    }
  }
  if (!corrected) {
    refineLongSentenceWithLm(words, chars, syllables, options);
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
  loadQuickPhraseLexiconFromDictBuffer(dictData);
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

namespace {

// 五笔重码常混排不同字数（如 办理 与 输），退格临时后移允许跨字数顺延，
// 同时把「主候选 + 紧跟表情」保持为整体，避免表情脱离原词或被顶到首位。
Candidates demoteWubiCandidates(Candidates items,
                                const std::vector<std::string> &demoted,
                                bool *applied) {
  if (applied != nullptr) {
    *applied = false;
  }
  if (items.size() < 2 || demoted.empty()) {
    return items;
  }
  std::set<std::string> demotedSet(demoted.begin(), demoted.end());
  std::vector<Candidates> units;
  units.reserve(items.size());
  for (auto &item : items) {
    if (isEmoji(item.text) && !units.empty()) {
      units.back().push_back(std::move(item));
    } else {
      Candidates unit;
      unit.push_back(std::move(item));
      units.push_back(std::move(unit));
    }
  }
  auto flatten = [&]() {
    Candidates out;
    out.reserve(items.size());
    for (auto &unit : units) {
      for (auto &cand : unit) {
        out.push_back(std::move(cand));
      }
    }
    return out;
  };
  if (units.size() < 2 || demotedSet.count(units[0][0].text) == 0) {
    return flatten();
  }
  size_t nextIndex = units.size();
  for (size_t i = 1; i < units.size(); ++i) {
    const std::string &candidateText = units[i][0].text;
    if (isEmoji(candidateText)) {
      continue;
    }
    if (demotedSet.count(candidateText) == 0) {
      nextIndex = i;
      break;
    }
  }
  if (nextIndex >= units.size()) {
    return flatten();
  }
  Candidates reordered;
  reordered.reserve(items.size());
  for (auto &cand : units[nextIndex]) {
    reordered.push_back(std::move(cand));
  }
  for (size_t i = 0; i < nextIndex; ++i) {
    for (auto &cand : units[i]) {
      reordered.push_back(std::move(cand));
    }
  }
  for (size_t i = nextIndex + 1; i < units.size(); ++i) {
    for (auto &cand : units[i]) {
      reordered.push_back(std::move(cand));
    }
  }
  if (applied != nullptr) {
    *applied = true;
  }
  return reordered;
}

Candidates stripRimeQuickPhraseCandidates(Candidates items,
                                          const std::string &schemaId,
                                          const std::string &code) {
  if (items.empty() || code.empty()) {
    return items;
  }
  const auto &hv = HanVariant::instance();
  const bool hvLoaded = hv.loaded();
  const auto &users = UserWords::instance();
  auto &lookup = QuickPhraseLookup::instance();
  Candidates kept;
  kept.reserve(items.size());
  for (auto &item : items) {
    if (item.index >= 0 && item.comment.empty() &&
        lookup.matchesTable(schemaId, code, item.text)) {
      const std::string simp =
          hvLoaded ? hv.toSimplified(item.text) : item.text;
      if (!users.contains(item.text) && !users.contains(simp)) {
        continue;
      }
    }
    kept.push_back(std::move(item));
  }
  return kept;
}

Candidates withQuickPhrases(Candidates ordered,
                            const std::vector<QuickPhraseEntry> &phrases) {
  if (phrases.empty()) {
    return ordered;
  }
  const auto &hv = HanVariant::instance();
  const bool hvLoaded = hv.loaded();
  std::set<std::string> shown;
  Candidates out;
  out.reserve(phrases.size() + ordered.size());
  for (const auto &phrase : phrases) {
    if (phrase.text.empty()) {
      continue;
    }
    const std::string display =
        phrase.display.empty() ? quickPhraseDisplay(phrase.text) : phrase.display;
    if (display.empty()) {
      continue;
    }
    shown.insert(display);
    shown.insert(phrase.text);
    if (hvLoaded) {
      const std::string simp = hv.toSimplified(phrase.text);
      if (!simp.empty()) {
        shown.insert(simp);
      }
      const std::string trad = hv.toTraditional(phrase.text);
      if (!trad.empty()) {
        shown.insert(trad);
      }
    }
    Candidate cand;
    cand.text = display;
    cand.commitText = phrase.text;
    cand.index = -1;
    cand.source = CandidateSource::QuickPhrase;
    out.push_back(std::move(cand));
  }
  for (auto &item : ordered) {
    if (shown.count(item.text) > 0) {
      continue;
    }
    out.push_back(std::move(item));
  }
  return out;
}

}  // namespace

Candidates assembleWubi(const Candidates &raw, const std::string &input,
                        const AssembleOptions &options) {
  const std::string effectiveSchema =
      options.schema.empty() ? std::string("zheguang_wubi86") : options.schema;
  const std::string activeCode =
      options.uncommittedInput.empty() ? input : options.uncommittedInput;
  EmojiSplit split = splitEmoji(raw);
  Candidates words = std::move(split.words);
  if (options.stripRimeQuickPhrases) {
    words = stripRimeQuickPhraseCandidates(std::move(words), effectiveSchema,
                                           activeCode);
  }
  if (!options.blocked.empty()) {
    words = filterBlocked(std::move(words), options.blocked,
                          [](const std::string &text) {
                            return HanVariant::instance().toSimplified(text);
                          });
  }
  words = attachEmoji(std::move(words), split.emojiByWord);
  if (options.quickPhraseTyping && !options.quickPhrases.empty()) {
    words = withQuickPhrases(std::move(words), options.quickPhrases);
  }
  if (!options.demoted.empty()) {
    words = demoteWubiCandidates(std::move(words), options.demoted,
                                 options.demotedApplied);
  } else if (options.demotedApplied != nullptr) {
    *options.demotedApplied = false;
  }

  const bool isPrivateScope =
      options.privateInput ||
      AppSceneClassifier::isPrivateScope(options.inputScopeFlags);
  bool hasNonAlpha = false;
  for (char ch : input) {
    if (!((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z'))) {
      hasNonAlpha = true;
      break;
    }
  }
  if (options.enableSmartHelpers && !isPrivateScope &&
      (hasNonAlpha || input.size() > 4)) {
    std::vector<std::string> topTexts;
    if (input.size() <= 10) {
      const size_t nTop = std::min<size_t>(3, words.size());
      for (size_t i = 0; i < nTop; ++i) {
        topTexts.push_back(words[i].text);
      }
    }
    const auto helpers = collectSmartHelperCandidates(
        input, options.editorContext, topTexts, options.nowEpochSec);
    if (!helpers.empty()) {
      std::set<std::string> present;
      for (const auto &c : words) {
        present.insert(c.text);
      }
      size_t insertPos = words.empty() ? 0 : 1;
      size_t insertedCount = 0;
      for (const auto &h : helpers) {
        if (insertedCount >= 2) {
          break;
        }
        if (h.text.empty() || !present.insert(h.text).second) {
          continue;
        }
        Candidate cand;
        cand.text = h.text;
        cand.comment = h.label;
        cand.index = -1;
        cand.source = CandidateSource::QuickPhrase;
        words.insert(words.begin() + static_cast<ptrdiff_t>(insertPos),
                     std::move(cand));
        ++insertPos;
        ++insertedCount;
      }
    }
  }

  if (options.rerankTraceOut != nullptr) {
    RerankTrace tr;
    tr.rerankKind = "wubi";
    tr.candidateCount = words.size();
    tr.modelResult = "skipped";
    *options.rerankTraceOut = tr;
  }
  if (options.evidencesOut != nullptr) {
    options.evidencesOut->clear();
    options.evidencesOut->reserve(words.size());
    for (size_t i = 0; i < words.size(); ++i) {
      const auto &item = words[i];
      CandidateEvidence ev;
      ev.text = item.text;
      ev.spelling = item.comment;
      ev.originalIndex = item.index >= 0 ? item.index : static_cast<int>(i);
      ev.source = item.source;
      ev.coversWholeInput = item.coversWholeInput;
      ev.corrected = item.corrected;
      ev.trustedDictionaryHit = item.trustedDictionaryHit;
      ev.dictionaryWeight = item.dictionaryWeight;
      ev.userPinned = item.userPinned;
      ev.userLearned = item.userLearned;
      ev.userLearnedCount = item.userLearnedCount;
      ev.completion = item.completion;
      options.evidencesOut->push_back(std::move(ev));
    }
  }
  return words;
}

Candidates assemble(const Candidates &raw, const std::string &input,
                    const AssembleOptions &options, const ProbeFn &probe) {
  if (isWubiSchema(options.schema)) {
    return assembleWubi(raw, input, options);
  }
  // 快速打符号：编码整串是英文名，或编码打完且候选最前面几条是汉字符号名
  std::string symbol = SymbolNames::instance().forInput(input);
  if (symbol.empty() && codeComplete(input, options.doublePinyin)) {
    symbol = SymbolNames::instance().forCandidates(raw);
  }
  const std::string effectiveSchema =
      !options.schema.empty()
          ? options.schema
          : (options.doublePinyin ? "zheguang_flypy" : "zheguang_pinyin");
  const std::string activeCodeForStrip =
      options.uncommittedInput.empty() ? input : options.uncommittedInput;
  EmojiSplit split = splitEmoji(raw);
  Candidates words = std::move(split.words);
  if (options.stripRimeQuickPhrases) {
    words = stripRimeQuickPhraseCandidates(std::move(words), effectiveSchema,
                                           activeCodeForStrip);
  }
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
  // 全拼合法多音节且首选无纠错并完整覆盖输入时：
  // - 词典现成整词：剔除内核纠错异音碎片，最多保留 1 条词典整词纠错置于同音整词后；
  // - 4+ 字合法整句（如 canbucanyu / xintongxuemingtian...）：剔除所有非整串短碎片纠错（如「烦不烦 / 数据目录」）
  //   及非词典整句纠错噪声（如「腹直肌的提前来权限 / 全英满了 / 三十分钟 / 连接处」），保护干净整句不被误纠污染。
  if (options.hasNativeCorrection && !options.doublePinyin &&
      activeExpected >= 2 && words.size() > 1 && WordSet::instance().loaded()) {
    const std::string activeLetters = asciiLetters(activeCode);
    const std::string firstSimp =
        HanVariant::instance().toSimplified(words.front().text);
    const bool exactFullTop =
        !words.front().corrected && strictPinyinSplits(activeLetters) &&
        static_cast<int>(utf8Length(words.front().text)) == activeExpected;
    if (exactFullTop && WordSet::instance().contains(firstSimp)) {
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
    } else if (exactFullTop && activeExpected >= 4) {
      // 合法 4+ 字完整全拼整句：剔除部分音节纠错碎片（如 canbucanyu 的「烦不烦」、shujuk... 的「数据目录」），
      // 仅在同长度精确整句之后保留最多 4 条覆盖完整编码的整句纠错（供重排门控按字均困惑度降幅放行真实长句错字如
      // 「谢谢你的帮助 / 我一会儿发给你」，并由门控拦截「数据库连接处 / 买一份 / 三十分钟」等轻微误纠）
      Candidates exactHead;
      Candidates rest;
      Candidates backupCorrs;
      bool stillInExactHead = true;
      exactHead.reserve(words.size());
      for (auto &item : words) {
        if (item.corrected) {
          if (backupCorrs.size() < 4 &&
              item.correctedConsumed == static_cast<int>(activeLetters.size())) {
            backupCorrs.push_back(std::move(item));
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
      if (!exactHead.empty() || !rest.empty()) {
        words.clear();
        for (auto &item : exactHead) words.push_back(std::move(item));
        for (auto &item : backupCorrs) words.push_back(std::move(item));
        for (auto &item : rest) words.push_back(std::move(item));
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
  mergedLearned.reserve(options.learnedCandidates.size());
  for (const auto &entry : options.learnedCandidates) {
    if (candidateFitsLength(entry.word, expected)) {
      mergedLearned.push_back(entry);
    }
  }
  if (!mergedLearned.empty()) {
    LearnedRankOptions rankOpts;
    rankOpts.incompletePrefix = isIncompletePrefix;
    // 单字候选按当前音节读音取系统权重，与 Android systemWeightForCandidate 及 rankHomophones 对齐，
    // 防止多音字主读音词频（如 哪@na=54439）在 rankWithLearnedBoost 阶段污染罕见读音（哪@ne=3）
    std::unordered_map<std::string, std::string> singleCharReading;
    std::string fallbackSingleSyl;
    if (WordSet::instance().loaded()) {
      const auto &dict = WordSet::instance();
      const auto &variants = HanVariant::instance();
      singleCharReading.reserve(words.size() * 2);
      for (const auto &item : words) {
        const std::string simp =
            variants.loaded() ? variants.toSimplified(item.text) : item.text;
        if (utf8Length(simp) != 1 || item.comment.empty()) continue;
        const std::string sp = normalizeCandidateSpelling(item.comment);
        if (!sp.empty() && sp.find('\'') == std::string::npos) {
          singleCharReading.emplace(item.text, sp);
          if (fallbackSingleSyl.empty() && expected == 1) {
            fallbackSingleSyl = sp;
          }
        }
      }
      if (fallbackSingleSyl.empty() && !options.doublePinyin && expected == 1 &&
          !activeCode.empty()) {
        const std::string letters = asciiLetters(activeCode);
        if (strictSplits(letters)) {
          fallbackSingleSyl = canonicalFullPinyin(letters);
        }
      }
      rankOpts.systemWeightOf = [&dict, &variants, &singleCharReading,
                                 &fallbackSingleSyl](const std::string &word) -> int64_t {
        const std::string simp =
            variants.loaded() ? variants.toSimplified(word) : word;
        if (utf8Length(simp) == 1) {
          const auto it = singleCharReading.find(word);
          const std::string &syl =
              (it != singleCharReading.end()) ? it->second : fallbackSingleSyl;
          if (!syl.empty()) {
            return static_cast<int64_t>(
                std::max(0, dict.weightOfReading(simp, syl)));
          }
        }
        return static_cast<int64_t>(std::max(0, dict.weightOf(simp)));
      };
    }
    words = rankWithLearnedBoost(std::move(words), mergedLearned, rankOpts);
  }
  // 应用专属词走第 2 位软前移（对齐 Android BarCandidates.kt promoteToSecondSlot），绝不伪装成学习词劫持第 1 位
  if (!isPrivateScope && !options.noPersonalized && !options.appId.empty() &&
      !activeCode.empty() && !isIncompletePrefix) {
    std::vector<std::string> softPriority;
    for (const auto &appWord :
         AppWords::instance().candidatesFor(options.appId, activeCode, 2)) {
      if (candidateFitsLength(appWord, expected)) {
        const std::string display =
            (options.traditional && HanVariant::instance().loaded())
                ? HanVariant::instance().toTraditional(appWord)
                : appWord;
        softPriority.push_back(display);
      }
    }
    if (!softPriority.empty()) {
      words = promoteToSecondSlot(std::move(words), softPriority);
    }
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
  std::unordered_map<std::string, int> learnedCountByWord;
  learnedCountByWord.reserve(options.learnedCandidates.size() * 2);
  for (const auto &entry : options.learnedCandidates) {
    auto &cnt = learnedCountByWord[entry.word];
    cnt = std::max(cnt, std::max(1, entry.count));
  }
  rankHomophones(words, activeCode, effectiveSchema, options, userWordSet,
                 strictPinnedSet, learnedCountByWord, quickPhraseSet,
                 options.rerankTraceOut);
  words = attachEmoji(std::move(words), split.emojiByWord);
  if (options.quickPhraseTyping && !options.quickPhrases.empty()) {
    words = withQuickPhrases(std::move(words), options.quickPhrases);
  }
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
      ev.userLearnedCount = item.userLearnedCount;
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
