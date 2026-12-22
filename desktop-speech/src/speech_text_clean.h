// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_TEXT_CLEAN_H_
#define ZG_SPEECH_TEXT_CLEAN_H_

#include <string>
#include <string_view>

namespace zg::speech {

/** 1:1 port of SpeechPunctuationMode in SpeechTextClean.kt. */
enum class SpeechPunctuationMode {
  Auto,
  OmitTrailing,
  OmitAll,
  Space,
};

/** Parse voice_punctuation_mode config string ("auto"|"omit_trailing"|"omit_all"|"space"). */
SpeechPunctuationMode parseSpeechPunctuationMode(std::string_view raw);

/** Canonical config string for a SpeechPunctuationMode. */
std::string_view speechPunctuationModeKey(SpeechPunctuationMode mode);

/** Legacy boolean mapping for SpeechPunctuationMode (auto/omit_trailing -> true). */
inline bool speechPunctuationLegacyKeep(SpeechPunctuationMode mode) {
  return mode == SpeechPunctuationMode::Auto ||
         mode == SpeechPunctuationMode::OmitTrailing;
}

/** Map legacy keep_punctuation boolean to SpeechPunctuationMode. */
inline SpeechPunctuationMode speechPunctuationFromLegacyBool(bool keepPunctuation) {
  return keepPunctuation ? SpeechPunctuationMode::Auto : SpeechPunctuationMode::Space;
}

/** 1:1 port of SpeechTextClean.applyVoicePunctuation. */
std::string applySpeechPunctuation(std::string_view text, SpeechPunctuationMode mode);

/** 1:1 port of SpeechTextClean.kt: clean SenseVoice rich tags & nospeech. */
std::string cleanSenseVoice(std::string_view text,
                            std::string_view detectedLanguage = "",
                            bool keepPunctuation = true);

std::string cleanSenseVoice(std::string_view text,
                            std::string_view detectedLanguage,
                            SpeechPunctuationMode punctuationMode);

/** 1:1 port of SpeechTextClean.kt: clean streaming model output. */
std::string cleanStreaming(std::string_view text);

/** Collapse CJK token spaces while preserving English word spacing and punctuation rules. */
std::string normalizeCjkSpacing(std::string_view raw, bool keepPunctuation = true);

std::string normalizeCjkSpacing(std::string_view raw, SpeechPunctuationMode punctuationMode);

/**
 * Rule-based Chinese-to-Arabic number normalization (ITN) for models without built-in ITN
 * (X-ASR streaming/offline, Qwen3-ASR), matching MSIME's conservative voice::numbers rules.
 * Converts unambiguous percentages, years, dates, clock times, decimals, 3+ digit runs,
 * and place-value cardinals while preserving idioms, approximations, and non-numeric phrases.
 */
std::string normalizeChineseNumbers(std::string_view text);

/** Join two speech segments, adding an ASCII space only between English/digit boundaries. */
std::string joinSpeechText(std::string_view prefix, std::string_view segment);

/** Join two speech segments respecting SpeechPunctuationMode (inserts space in Space mode). */
std::string joinSpeechText(std::string_view prefix,
                           std::string_view segment,
                           SpeechPunctuationMode mode);

}  // namespace zg::speech

#endif  // ZG_SPEECH_TEXT_CLEAN_H_
