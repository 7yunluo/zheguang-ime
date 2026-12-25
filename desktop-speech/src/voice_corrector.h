// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_VOICE_CORRECTOR_H_
#define ZG_SPEECH_VOICE_CORRECTOR_H_

#include <cstdint>
#include <memory>
#include <optional>
#include <set>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

#include "core/settings.h"

namespace zg::speech {

/**
 * 1:1 port of VoiceCorrectionRules in VoiceCorrector.kt.
 *
 * - Supports `->`, `→`, `=`, `\t`, or first whitespace separator.
 * - Left-to-right single pass, longest match first, no chaining (A->B, B->C).
 * - ASCII alphanumeric entries enforce whole-word boundaries and case-insensitive match.
 */
class VoiceCorrectionRules {
 public:
  static std::optional<std::pair<std::string, std::string>> parseLine(std::string_view line);
  static VoiceCorrectionRules parse(std::string_view rulesText);
  static VoiceCorrectionRules loadFromFile(const std::string &path);

  size_t size() const { return size_; }
  bool empty() const { return size_ == 0; }

  std::string apply(std::string_view text) const;

 private:
  struct Entry {
    std::vector<uint32_t> wrongCps;
    std::string right;
    bool hasAsciiAlphaNum = false;
  };

  bool matchesAt(const std::vector<uint32_t> &textCps, size_t at, const Entry &entry) const;

  static uint64_t prefixKey(uint32_t a, uint32_t b);

  std::unordered_map<uint64_t, std::vector<Entry>> byPrefix_;
  std::unordered_map<uint32_t, Entry> single_;
  size_t size_ = 0;
};

/**
 * Lightweight lexicon providing char/word pinyin lookup, standard word membership,
 * and static word-to-word association evidence without loading RimeEngine.
 */
class VoiceDictLexicon {
 public:
  static std::shared_ptr<VoiceDictLexicon> loadFromFiles(
      const std::string &dictYamlPath,
      const std::string &pinyinLexiconPath = {},
      const std::string &assocZhPath = {});

  /**
   * Process-wide cached loader for immutable base dictionaries (dict.yaml, pinyin_lexicon,
   * assoc_zh), avoiding redundant disk decompression when refreshing user history/dicts.
   */
  static std::shared_ptr<const VoiceDictLexicon> loadCachedFromFiles(
      const std::string &dictYamlPath,
      const std::string &pinyinLexiconPath = {},
      const std::string &assocZhPath = {});

  struct WeightedWord {
    std::string word;
    uint32_t weight = 0;
  };

  void addPinyin(std::string_view word, std::string_view pinyin, uint32_t weight = 0);
  void addStandardWord(std::string_view word);
  void addAssociation(std::string_view prev, std::string_view next);

  std::string pinyinOf(std::string_view word) const;
  std::string exactWordPinyin(std::string_view word) const;
  bool isStandardWord(std::string_view word) const;
  uint32_t wordWeight(std::string_view word) const;
  bool hasAssociation(std::string_view prev, std::string_view next) const;

  /** Reverse lookup helpers for neural LM homophone post-correction. */
  const std::vector<std::string> &topCharsForSyllable(const std::string &syllable) const;
  const std::vector<WeightedWord> &topWordsForPinyin(const std::string &pinyinKey) const;
  const std::vector<std::string> &fourCharSuffixesForPrefix2(const std::string &prefix2) const;
  std::vector<std::string> assocTwoCharNext(const std::string &prev2, size_t limit = 12) const;
  const std::vector<std::string> &allSyllables() const { return allSyllables_; }

  bool empty() const {
    return charPinyin_.empty() && wordPinyin_.empty() && standardWords_.empty();
  }

 private:
  void insertCharForSyllable(const std::string &syllable, const std::string &ch, uint32_t weight);
  void insertWordForPinyin(const std::string &pinyinKey, const std::string &word, uint32_t weight,
                           size_t cap);
  void insertPrefix2Suffix2(const std::string &prefix2, const std::string &suffix2,
                            uint32_t weight);

  std::unordered_map<uint32_t, std::pair<std::string, uint32_t>> charPinyin_;
  std::unordered_map<std::string, std::pair<std::string, uint32_t>> wordPinyin_;
  std::unordered_set<std::string> standardWords_;
  std::unordered_set<std::string> assocWords_;
  std::unordered_map<std::string, std::unordered_set<std::string>> assocPairs_;

  std::unordered_map<std::string, std::vector<WeightedWord>> sylToCharsWeighted_;
  std::unordered_map<std::string, std::vector<std::string>> sylToChars_;
  std::unordered_map<std::string, std::vector<WeightedWord>> sylToWords_;
  std::unordered_map<std::string, std::vector<WeightedWord>> prefix2ToSuffix2Weighted_;
  std::unordered_map<std::string, std::vector<std::string>> prefix2ToSuffix2_;
  std::vector<std::string> allSyllables_;
};

/**
 * Lightweight personal bigram history loaded from <home>/data/userdict/word_pairs_zh.tsv.
 * Kept strictly separate from VoiceDictLexicon::standardWords_ so personal pairs boost
 * context-aware homophone selection without marking custom words as standard lexicon words.
 */
class VoicePersonalWordPairs {
 public:
  static std::shared_ptr<VoicePersonalWordPairs> loadFromFile(const std::string &path);

  void addPair(std::string_view prev, std::string_view next, int count = 1);
  int countOf(std::string_view prev, std::string_view next) const;
  std::vector<std::string> topTwoCharNext(std::string_view prev,
                                          int minCount = 2,
                                          size_t limit = 8) const;
  bool empty() const { return pairs_.empty(); }

 private:
  std::unordered_map<std::string, std::unordered_map<std::string, int>> pairs_;
};

/** 1:1 port of ContactNameExtractor in VoiceCorrector.kt. */
namespace contact_name_extractor {
std::string extractSingle(std::string_view rawName);
std::vector<std::string> extractChineseNames(const std::vector<std::string> &rawNames,
                                             size_t limit = 300);
}  // namespace contact_name_extractor

/** Default fuzzy rules applied to voice correction when user fuzzy pinyin is disabled. */
const std::set<std::string> &defaultVoiceFuzzyIds();

/**
 * 1:1 port of VoiceDictCorrector in VoiceCorrector.kt, extended with personal typing
 * history (frequency + recency + word_pairs_zh.tsv bigrams) and multi-candidate DP.
 *
 * Uses dynamic programming over 2..6 Han character spans to prefer whole standard/protected
 * words and only repair homophonic/fuzzy user-dictionary words cleanly at word boundaries.
 */
class VoiceDictCorrector {
 public:
  static constexpr int kPriorityLearned = 1;
  static constexpr int kPriorityImported = 2;
  static constexpr int kPriorityManual = 3;
  static constexpr int kPriorityContact = 4;

  struct Target {
    std::string word;
    std::string pinyin;
    int priority = kPriorityLearned;
    int count = 1;
    double personalScore = 0.0;
    bool fromLearned = false;
  };

  static std::string normalizeFuzzySyllable(std::string_view syllable,
                                            const std::set<std::string> &fuzzyIds);

  static VoiceDictCorrector build(
      const std::vector<Target> &targets,
      const std::set<std::string> &fuzzyIds = {},
      const std::unordered_set<std::string> &protectedWords = {},
      std::shared_ptr<const VoiceDictLexicon> lexicon = nullptr,
      std::shared_ptr<const VoicePersonalWordPairs> personalPairs = nullptr);

  bool empty() const { return exactIndex_.empty(); }
  bool isStandardWord(std::string_view word) const {
    return lexicon_ && lexicon_->isStandardWord(word);
  }
  const std::unordered_set<std::string> &personalProtectedWords() const {
    return personalProtectedWords_;
  }
  const std::shared_ptr<const VoiceDictLexicon> &lexicon() const { return lexicon_; }
  const std::shared_ptr<const VoicePersonalWordPairs> &personalPairs() const {
    return personalPairs_;
  }
  std::string correct(std::string_view text, std::string_view prevWord = {}) const;

 private:
  struct WordStat {
    int maxPriority = 0;
    int maxCount = 0;
    double maxPersonalScore = 0.0;
    bool fromLearned = false;
  };

  struct BaselineSpan {
    size_t start = 0;
    size_t end = 0;
    uint32_t weight = 0;
    bool isProtected = false;
  };

  std::string correctHanRun(const std::vector<uint32_t> &runCps,
                            std::string_view leadingPrevWord = {}) const;
  std::vector<BaselineSpan> computeBaselineSpans(
      const std::vector<uint32_t> &runCps,
      std::string_view leadingPrevWord = {}) const;
  bool crossesIntactBaselineWord(const std::vector<BaselineSpan> &spans,
                                 size_t start,
                                 size_t end) const;
  std::vector<std::string> runSyllables(const std::vector<uint32_t> &runCps,
                                        const std::string &runUtf8,
                                        const std::vector<BaselineSpan> &baseSpans) const;
  bool isStandardWord(const std::string &word) const;
  uint32_t wordWeightOf(const std::string &word) const;
  float keepWordScore(const std::string &word, size_t len, bool inProt) const;
  bool hasAssociation(const std::string &prev, const std::string &next) const;
  int personalAssocCount(const std::string &prev, const std::string &next) const;
  float associationBonus(const std::string &prev, const std::string &next) const;
  std::optional<float> replacementScore(const std::string &slice, size_t sliceLen,
                                        const Target &target, bool fuzzy,
                                        const std::string &prevToken) const;

  std::unordered_map<std::string, std::vector<Target>> exactIndex_;
  std::unordered_map<std::string, std::vector<Target>> fuzzyIndex_;
  std::unordered_map<std::string, WordStat> wordStats_;
  std::unordered_set<std::string> protectedWords_;
  std::unordered_set<std::string> personalProtectedWords_;
  std::set<std::string> fuzzyIds_;
  std::shared_ptr<const VoiceDictLexicon> lexicon_;
  std::shared_ptr<const VoicePersonalWordPairs> personalPairs_;
  size_t maxWordLength_ = 2;
};

class VoiceLmCorrector;

/**
 * Full voice post-processing pipeline:
 * 1) Simplified normalization (T->S) when traditional == false
 * 2) VoiceDictCorrector (user dict & typing history homophone/fuzzy/bigram correction)
 * 3) VoiceLmCorrector (bundled causal LM homophone post-correction, finalized segments only)
 * 4) English preferred-casing restoration from english_learned.tsv
 * 5) VoiceCorrectionRules (explicit user replacement rules)
 * 6) Optional Simplified -> Traditional conversion via zg::HanVariant when enabled
 */
class VoiceCorrector {
 public:
  VoiceCorrector() = default;
  VoiceCorrector(VoiceDictCorrector dictCorrector,
                 VoiceCorrectionRules rules,
                 bool traditional = false,
                 std::unordered_map<std::string, std::string> englishCaseMap = {},
                 std::shared_ptr<const VoiceLmCorrector> lmCorrector = nullptr);

  static VoiceCorrector loadFromHome(const std::string &homeDir,
                                     const zg::Settings &settings,
                                     bool traditionalOverride,
                                     bool useOverride);

  void setTraditional(bool traditional) { traditional_ = traditional; }
  void setEnglishCaseMap(std::unordered_map<std::string, std::string> englishCaseMap) {
    englishCaseMap_ = std::move(englishCaseMap);
  }
  void setLmCorrector(std::shared_ptr<const VoiceLmCorrector> lmCorrector) {
    lmCorrector_ = std::move(lmCorrector);
  }
  bool isStandardWord(std::string_view word) const {
    return dictCorrector_.isStandardWord(word);
  }
  const std::unordered_set<std::string> &personalProtectedWords() const {
    return dictCorrector_.personalProtectedWords();
  }
  std::string apply(std::string_view text,
                    bool isFinal = false,
                    std::string_view initialContext = {}) const;

 private:
  static std::string extractTrailingHanWord(std::string_view context);
  std::string applyEnglishCasing(std::string_view text) const;

  VoiceDictCorrector dictCorrector_;
  VoiceCorrectionRules rules_;
  bool traditional_ = false;
  std::unordered_map<std::string, std::string> englishCaseMap_;
  std::shared_ptr<const VoiceLmCorrector> lmCorrector_;
};

/**
 * 语音后编辑隐式学习器（与 Android VoiceCorrector.kt 1:1 对齐）：
 * 跟踪用户把语音上屏后的 2~4 字片段 W 改写为等长同音/近音（每音节声学代价 <= 0.45）新词 R，
 * 达到阈值后自动晋升为可写入 voice_correction_rules.txt 的显式纠错规则。
 */
struct VoiceEditObservation {
  std::string wrong;
  std::string right;
  float acousticCost = 0.0f;
  int count = 0;
  bool shouldPromote = false;

  std::string formatRuleLine() const { return wrong + " -> " + right; }
};

class PostVoiceEditLearner {
 public:
  static constexpr int kDefaultPromoteThreshold = 2;
  static constexpr size_t kDefaultMaxTracked = 128;

  explicit PostVoiceEditLearner(std::shared_ptr<const VoiceDictLexicon> lexicon,
                                int promoteThreshold = kDefaultPromoteThreshold,
                                size_t maxTrackedPairs = kDefaultMaxTracked);

  std::optional<VoiceEditObservation> recordPostVoiceEdit(std::string_view originalVoiceText,
                                                          std::string_view editedText);
  std::optional<VoiceEditObservation> observePair(std::string_view wrong,
                                                  std::string_view right);

  std::vector<std::pair<std::string, std::string>> promotedRules() const;
  std::string formatPromotedRulesText() const;

 private:
  std::optional<float> phoneticDistance(const std::vector<uint32_t> &wrongCps,
                                        const std::vector<uint32_t> &rightCps,
                                        const std::string &wrongUtf8,
                                        const std::string &rightUtf8) const;
  std::vector<std::string> resolveWordSyllables(const std::vector<uint32_t> &cps,
                                                const std::string &wordUtf8) const;

  std::shared_ptr<const VoiceDictLexicon> lexicon_;
  int promoteThreshold_ = kDefaultPromoteThreshold;
  size_t maxTrackedPairs_ = kDefaultMaxTracked;
  std::vector<std::string> lruOrder_;
  std::unordered_map<std::string, int> counts_;
  std::vector<std::pair<std::string, std::string>> promoted_;
  std::unordered_set<std::string> promotedKeys_;
};

}  // namespace zg::speech

#endif  // ZG_SPEECH_VOICE_CORRECTOR_H_
