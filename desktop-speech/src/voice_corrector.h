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

  void addPinyin(std::string_view word, std::string_view pinyin, uint32_t weight = 0);
  void addStandardWord(std::string_view word);
  void addAssociation(std::string_view prev, std::string_view next);

  std::string pinyinOf(std::string_view word) const;
  bool isStandardWord(std::string_view word) const;
  uint32_t wordWeight(std::string_view word) const;
  bool hasAssociation(std::string_view prev, std::string_view next) const;

  bool empty() const {
    return charPinyin_.empty() && wordPinyin_.empty() && standardWords_.empty();
  }

 private:
  std::unordered_map<uint32_t, std::pair<std::string, uint32_t>> charPinyin_;
  std::unordered_map<std::string, std::pair<std::string, uint32_t>> wordPinyin_;
  std::unordered_set<std::string> standardWords_;
  std::unordered_set<std::string> assocWords_;
  std::unordered_map<std::string, std::unordered_set<std::string>> assocPairs_;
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
  std::string correct(std::string_view text) const;

 private:
  struct WordStat {
    int maxPriority = 0;
    int maxCount = 0;
    double maxPersonalScore = 0.0;
    bool fromLearned = false;
  };

  std::string correctHanRun(const std::vector<uint32_t> &runCps) const;
  std::vector<std::string> runSyllables(const std::vector<uint32_t> &runCps,
                                        const std::string &runUtf8) const;
  bool isStandardWord(const std::string &word) const;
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
  std::set<std::string> fuzzyIds_;
  std::shared_ptr<const VoiceDictLexicon> lexicon_;
  std::shared_ptr<const VoicePersonalWordPairs> personalPairs_;
  size_t maxWordLength_ = 2;
};

/**
 * Full voice post-processing pipeline:
 * 1) VoiceDictCorrector (user dict & typing history homophone/fuzzy/bigram correction)
 * 2) English preferred-casing restoration from english_learned.tsv
 * 3) VoiceCorrectionRules (explicit user replacement rules)
 * 4) Optional Simplified -> Traditional conversion via zg::HanVariant when enabled
 */
class VoiceCorrector {
 public:
  VoiceCorrector() = default;
  VoiceCorrector(VoiceDictCorrector dictCorrector,
                 VoiceCorrectionRules rules,
                 bool traditional = false,
                 std::unordered_map<std::string, std::string> englishCaseMap = {});

  static VoiceCorrector loadFromHome(const std::string &homeDir,
                                     const zg::Settings &settings,
                                     bool traditionalOverride,
                                     bool useOverride);

  void setTraditional(bool traditional) { traditional_ = traditional; }
  void setEnglishCaseMap(std::unordered_map<std::string, std::string> englishCaseMap) {
    englishCaseMap_ = std::move(englishCaseMap);
  }
  bool isStandardWord(std::string_view word) const {
    return dictCorrector_.isStandardWord(word);
  }
  std::string apply(std::string_view text) const;

 private:
  std::string applyEnglishCasing(std::string_view text) const;

  VoiceDictCorrector dictCorrector_;
  VoiceCorrectionRules rules_;
  bool traditional_ = false;
  std::unordered_map<std::string, std::string> englishCaseMap_;
};

}  // namespace zg::speech

#endif  // ZG_SPEECH_VOICE_CORRECTOR_H_
