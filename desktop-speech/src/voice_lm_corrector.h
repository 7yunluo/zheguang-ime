// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_VOICE_LM_CORRECTOR_H_
#define ZG_SPEECH_VOICE_LM_CORRECTOR_H_

#include <functional>
#include <memory>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

#include "voice_corrector.h"

namespace zg::speech {

/**
 * Neural causal-LM homophone / near-homophone post-corrector for finalized ASR clauses.
 *
 * Uses the bundled 25M Chinese causal Transformer (`lm_step.ort` via OnnxSentenceGuessRunner)
 * to repair genuine acoustic homophone / near-homophone errors (e.g. `掌按 -> 长按`,
 * `涨暗 -> 长按`, `语音所有 -> 语音输入`, `是别 -> 识别`, `以经 -> 已经`) while preserving:
 * - intact standard dictionary words (no generic fuzzy drift like `避让 -> 必然`),
 * - protected personal/manual/contact words (`晢珖`, `盐糯`, `面捕`, etc.), and
 * - low latency via bounded sliding windows (~3-10 ms per clause, finalized segments only).
 */
class VoiceLmCorrector {
 public:
  using ScoreBatchFn = std::function<std::vector<float>(
      const std::string &context, const std::vector<std::string> &clauses)>;
  using InVocabFn = std::function<bool(const std::string &text)>;

  VoiceLmCorrector() = default;
  VoiceLmCorrector(std::shared_ptr<const VoiceDictLexicon> lexicon,
                   std::shared_ptr<const VoicePersonalWordPairs> personalPairs,
                   std::unordered_set<std::string> protectedWords,
                   ScoreBatchFn scorer,
                   InVocabFn inVocab = {});

  bool available() const {
    return lexicon_ != nullptr && !lexicon_->empty() && static_cast<bool>(scorer_);
  }

  /** Acoustic confusion cost between two Mandarin pinyin syllables (0.0 = exact, 9.9 = unrelated). */
  static float acousticCost(std::string_view a, std::string_view b);

  /** Looser acoustic cost used ONLY for collocation-backed phonetic recall (e.g. 语音所有 -> 语音输入). */
  static float pairLooseAcousticCost(std::string_view a, std::string_view b);

  /** Repair finalized ASR text across all Han runs (>= 3 chars), keeping punctuation & non-Han intact. */
  std::string correct(std::string_view text, std::string_view initialContext = {}) const;

 private:
  struct BaselineSpan {
    size_t start = 0;
    size_t end = 0;
    uint32_t weight = 0;
  };

  struct ProposalMeta {
    float cost = 0.0f;
    int edits = 0;
    uint32_t origWeight = 0;
    uint32_t candWeight = 0;
    bool collocated = false;
    bool confusionSet = false;
    bool pronounConfusion = false;
    bool fourCharIdiom = false;
  };

  void buildNearSyllableMap();
  std::vector<BaselineSpan> segmentBaseline(const std::vector<std::string> &chars) const;
  std::vector<std::string> resolveSyllables(const std::vector<std::string> &chars,
                                            const std::vector<BaselineSpan> &spans) const;
  std::string repairWindow(const std::vector<std::string> &chars,
                           const std::string &context) const;
  std::string repairRun(const std::vector<std::string> &chars,
                        const std::string &context) const;

  std::shared_ptr<const VoiceDictLexicon> lexicon_;
  std::shared_ptr<const VoicePersonalWordPairs> personalPairs_;
  std::unordered_set<std::string> protectedWords_;
  ScoreBatchFn scorer_;
  InVocabFn inVocab_;
  std::unordered_map<std::string, std::vector<std::pair<std::string, float>>> nearMap_;
};

}  // namespace zg::speech

#endif  // ZG_SPEECH_VOICE_LM_CORRECTOR_H_
