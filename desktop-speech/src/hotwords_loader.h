// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_HOTWORDS_LOADER_H_
#define ZG_SPEECH_HOTWORDS_LOADER_H_

#include <cstddef>
#include <cstdint>
#include <functional>
#include <string>
#include <string_view>
#include <vector>

namespace zg::speech {

/** Shared user dictionary entry collected for both hotwords and voice correction. */
struct CollectedUserWord {
  std::string word;
  std::string pinyin;
  /** 3 = manual user_words.txt, 2 = quick phrase, 1 = learned / imported user dict. */
  int priority = 1;
  int count = 1;
  /** Unix timestamp (seconds) from learned_recent.tsv when available; 0 if unknown. */
  int64_t lastUsedSec = 0;
  /** Unified frequency + recency score (UserWords::personalScoreOf). */
  double personalScore = 0.0;
  /** True for explicitly user-authored entries (user_words.txt & quick phrases); false for bulk learned/imported dicts. */
  bool explicitCustom = false;
  /** True for entries coming from learned.txt (actual typing history in Zheguang). */
  bool fromLearned = false;
};

/** Personal English word collected from <home>/data/userdict/english_learned.tsv. */
struct CollectedEnglishWord {
  std::string word;
  int count = 1;
  size_t recentRank = 0;
  double score = 0.0;
};

/**
 * Collect 2..6 Han user words from <home>/data/userdict/{user_words.txt, learned.txt,
 * learned_recent.tsv, dicts/*.txt} and quick phrases (<home>/data/quick_phrases.txt,
 * <home>/user/quick_phrase_*.txt). Deduplicates append-only learned rows by max count and
 * scores entries with log-frequency + 14-day recency decay.
 */
std::vector<CollectedUserWord> collectUserDictEntries(const std::string &homeDir);

/**
 * Collect high-signal English words (excluding common stopwords) from
 * <home>/data/userdict/english_learned.tsv, ranked by frequency + recency.
 */
std::vector<CollectedEnglishWord> collectLearnedEnglishWords(const std::string &homeDir);

/**
 * Return true if a 3..6 Han phrase can be completely segmented into standard words and
 * common Chinese function/particle chars (e.g. "我之前", "问题不大", "可以呀").
 */
bool isDecomposableCommonHanPhrase(
    std::string_view word,
    const std::function<bool(std::string_view)> &isStandardWord);

/**
 * Extract high-signal session entities (2..6 Han non-standard words + distinctive ASCII
 * technical identifiers) from recent clipboard texts (1:1 with VoiceHotwords.kt).
 */
std::vector<std::string> extractClipboardHotwords(
    const std::vector<std::string> &clipboardTexts,
    size_t maxCount = 12,
    const std::function<bool(std::string_view)> &isStandardWord = {});

/**
 * Build a Whisper/OpenAI-compatible ASR natural-language prompt injecting top hotwords and
 * optional left editor context (1:1 with VoiceHotwords.buildOnlineAsrPrompt).
 */
std::string buildOnlineAsrPrompt(
    const std::vector<std::string> &hotwords,
    std::string_view leftContext = {},
    std::string_view userPrompt = {},
    size_t maxTerms = 20);

/**
 * Deduplicate in priority order (manual > clipboard session > app words > quick phrases >
 * learned > imported, each tier ranked by frequency + recency descending), filter bulk
 * learned/imported dicts to non-standard / non-decomposable custom terms via isStandardWord,
 * interleave top learned English terms when present, cap at maxWords (default 200), and write
 * <home>/data/speech_hotwords.txt (only rewriting when content changes).
 * Returns the path to speech_hotwords.txt (empty if no hotwords).
 */
std::string buildHotwordsFromHome(
    const std::string &homeDir,
    size_t maxWords = 200,
    const std::function<bool(std::string_view)> &isStandardWord = {},
    const std::vector<std::string> &extraSessionWords = {},
    const std::vector<std::string> &extraAppWords = {});

/** Return true if the first 40 lines of tokensPath start with SentencePiece U+2581 ('▁'). */
bool tokensUseSentencePiece(const std::string &tokensPath);

/**
 * Return true if CJK ideographs in tokensPath are encoded as independent SentencePiece
 * word-start tokens (`▁字`) with no bare CJK ideograph tokens (as in X-ASR models).
 */
bool cjkSpelledAsWords(const std::string &tokensPath);

/** Generate ssentencepiece-compatible bpe.vocab in modelDir from tokens.txt (score 0.0). */
std::string prepareBpeVocab(const std::string &tokensPath, const std::string &modelDir);

/**
 * Build newline-separated hotwords string for sherpa-onnx per-stream transducer APIs
 * (SherpaOnnxCreateOnlineStreamWithHotwords / SherpaOnnxCreateOfflineStreamWithHotwords),
 * matching MSIME's transducer_hotword_lines().
 * Sets outModelingUnit to "bpe" when CJK chars are word-start tokens (spacing every CJK char),
 * or "cjkchar" otherwise. Words containing any unknown token are dropped cleanly.
 */
std::string prepareTransducerHotwords(const std::string &tokensPath,
                                      const std::string &rawHotwordsPath,
                                      std::string &outModelingUnit,
                                      size_t maxWords = 200);

/** Generate hotwords.bpe.txt next to rawHotwordsPath for BPE X-ASR models. */
std::string prepareBpeHotwords(const std::string &tokensPath, const std::string &rawHotwordsPath);

/** Generate hotwords.tokenized.txt (`tok1 tok2 ... :1.8`) next to rawHotwordsPath. */
std::string prepareTokenizedHotwords(const std::string &tokensPath,
                                     const std::string &rawHotwordsPath);

/**
 * Build compact comma-separated UTF-8 hotword string for Qwen3-ASR.
 * Kept tightly bounded (default 12 words / 96 bytes, ~35 tokens) so the prompt head stays
 * well below Qwen3-ASR's warning threshold and preserves KV budget for long utterances.
 */
std::string prepareQwen3Hotwords(const std::string &rawHotwordsPath,
                                 size_t maxWords = 12,
                                 size_t maxBytes = 96);

}  // namespace zg::speech

#endif  // ZG_SPEECH_HOTWORDS_LOADER_H_
