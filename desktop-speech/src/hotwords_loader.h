// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_HOTWORDS_LOADER_H_
#define ZG_SPEECH_HOTWORDS_LOADER_H_

#include <cstddef>
#include <functional>
#include <string>
#include <string_view>
#include <vector>

namespace zg::speech {

/** Shared user dictionary entry collected for both hotwords and voice correction. */
struct CollectedUserWord {
  std::string word;
  std::string pinyin;
  /** 3 = manual user_words.txt, 2 = quick phrase or imported user dict, 1 = learned (count >= 3). */
  int priority = 1;
  int count = 1;
  /** True for explicitly user-authored entries (user_words.txt & quick phrases); false for bulk learned/imported dicts. */
  bool explicitCustom = false;
};

/**
 * Collect 2..6 Han user words from <home>/data/userdict/{user_words.txt, learned.txt, dicts/*.txt}
 * and quick phrases (<home>/data/quick_phrases.txt, <home>/user/quick_phrase_*.txt).
 */
std::vector<CollectedUserWord> collectUserDictEntries(const std::string &homeDir);

/**
 * Deduplicate in priority order (manual > quick phrases > learned count>=3 > imported,
 * each tier sorted by frequency descending), filter to 2..6 pure Han chars, optionally
 * skip common base-lexicon words from bulk learned/imported dicts via isStandardWord,
 * cap at maxWords (default 200), and write <home>/data/speech_hotwords.txt (only rewriting
 * when content changes). Returns the path to speech_hotwords.txt (empty if no hotwords).
 */
std::string buildHotwordsFromHome(
    const std::string &homeDir,
    size_t maxWords = 200,
    const std::function<bool(std::string_view)> &isStandardWord = {});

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
 * Kept tightly bounded (default 16 words / 120 bytes, < 50 tokens) so the prompt head stays
 * well below Qwen3-ASR's 64-token warning threshold and 512-token max_total_len budget.
 */
std::string prepareQwen3Hotwords(const std::string &rawHotwordsPath,
                                 size_t maxWords = 16,
                                 size_t maxBytes = 120);

}  // namespace zg::speech

#endif  // ZG_SPEECH_HOTWORDS_LOADER_H_
