// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/settings.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#elif defined(__APPLE__)
#include <sys/sysctl.h>
#include <unistd.h>
#endif

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cstdlib>
#include <iomanip>
#include <mutex>
#include <random>
#include <sstream>

#include "core/fuzzy.h"
#include "core/grammar_model.h"
#include "core/paths.h"
#include "core/schema_kind.h"
#include "core/shortcut.h"
#include "core/text.h"

namespace zg {
namespace {

std::string settingsPath() { return settingsFilePath(); }

std::string sanitizeName(const std::string &raw) {
  std::string out = raw;
  out.erase(std::remove(out.begin(), out.end(), '\0'), out.end());
  for (char &ch : out) {
    if (ch == '\t' || ch == '\n' || ch == '\r' ||
        static_cast<unsigned char>(ch) < 0x20) {
      ch = ' ';
    }
  }
  out = trim(out);
  // Truncate to at most 48 UTF-8 code points to match Android & Rust
  size_t codePoints = 0;
  size_t i = 0;
  while (i < out.size() && codePoints < 48) {
    const unsigned char c = static_cast<unsigned char>(out[i]);
    size_t step = 1;
    if ((c & 0xE0) == 0xC0) {
      step = 2;
    } else if ((c & 0xF0) == 0xE0) {
      step = 3;
    } else if ((c & 0xF8) == 0xF0) {
      step = 4;
    }
    if (i + step > out.size()) {
      break;
    }
    i += step;
    ++codePoints;
  }
  if (i < out.size()) {
    out.resize(i);
    out = trim(out);
  }
  return out;
}

std::string toLowerAscii(const std::string &text) {
  std::string out = text;
  for (char &ch : out) {
    if (ch >= 'A' && ch <= 'Z') {
      ch = static_cast<char>(ch - 'A' + 'a');
    }
  }
  return out;
}

bool isPlaceholderHardwareName(const std::string &raw) {
  const std::string cleaned = sanitizeName(raw);
  if (cleaned.empty()) {
    return true;
  }
  const std::string lower = toLowerAscii(cleaned);
  return lower.find("default string") != std::string::npos ||
         lower.find("to be filled") != std::string::npos ||
         lower == "system product name" ||
         lower == "system manufacturer" ||
         lower == "system version" ||
         lower == "base board product name" ||
         lower == "unspecified" ||
         lower == "invalid" ||
         lower == "none" ||
         lower == "not applicable" ||
         lower == "n/a" ||
         lower == "unknown" ||
         lower == "not specified" ||
         lower == "all series" ||
         lower == "oem" ||
         lower == "standard pc" ||
         lower == "0" ||
         lower == "null";
}

#ifdef _WIN32
std::string readBiosRegString(const wchar_t *valueName) {
  wchar_t buf[256] = {};
  DWORD size = sizeof(buf);
  const LSTATUS status = RegGetValueW(
      HKEY_LOCAL_MACHINE, L"HARDWARE\\DESCRIPTION\\System\\BIOS", valueName,
      RRF_RT_REG_SZ, nullptr, buf, &size);
  if (status != ERROR_SUCCESS) {
    return {};
  }
  const int utf8Len = WideCharToMultiByte(CP_UTF8, 0, buf, -1, nullptr, 0,
                                          nullptr, nullptr);
  if (utf8Len <= 1) {
    return {};
  }
  std::string out(static_cast<size_t>(utf8Len - 1), '\0');
  WideCharToMultiByte(CP_UTF8, 0, buf, -1, out.data(), utf8Len - 1, nullptr,
                      nullptr);
  return sanitizeName(out);
}
#endif

bool toBool(const std::string &value, bool fallback) {
  if (value == "true" || value == "1" || value == "yes") {
    return true;
  }
  if (value == "false" || value == "0" || value == "no") {
    return false;
  }
  return fallback;
}

std::string boolText(bool value) { return value ? "true" : "false"; }

std::string escapeConfLine(const std::string &raw) {
  std::string out;
  out.reserve(raw.size());
  for (char ch : raw) {
    if (ch == '\\') {
      out += "\\\\";
    } else if (ch == '\n') {
      out += "\\n";
    } else if (ch == '\r') {
      continue;
    } else {
      out.push_back(ch);
    }
  }
  return out;
}

std::string unescapeConfLine(const std::string &raw) {
  std::string out;
  out.reserve(raw.size());
  for (size_t i = 0; i < raw.size(); ++i) {
    if (raw[i] == '\\' && i + 1 < raw.size()) {
      const char next = raw[i + 1];
      if (next == 'n') {
        out.push_back('\n');
        ++i;
        continue;
      }
      if (next == '\\') {
        out.push_back('\\');
        ++i;
        continue;
      }
    }
    out.push_back(raw[i]);
  }
  return out;
}

std::string normalizeVoiceEngineMode(const std::string &raw) {
  const std::string lower = toLowerAscii(trim(raw));
  if (lower == "xasr_streaming" || lower == "qwen3_asr" ||
      lower == "two_pass" || lower == "xasr" || lower == "sensevoice" ||
      lower == "online_api") {
    return lower;
  }
  return "xasr_streaming";
}

std::string normalizeVoiceOfflineEngineMode(const std::string &raw) {
  const std::string lower = toLowerAscii(trim(raw));
  if (lower.empty() || lower == "auto") {
    return {};
  }
  if (lower == "qwen3_asr" || lower == "xasr" || lower == "sensevoice") {
    return lower;
  }
  return {};
}

std::string normalizeVoiceOnlineFormat(const std::string &raw) {
  const std::string lower = toLowerAscii(trim(raw));
  return lower == "json" ? "json" : "multipart";
}

bool voicePunctuationLegacyKeep(const std::string &mode) {
  return mode != "space" && mode != "omit_all";
}

}  // namespace

bool isValidSwitchBehavior(const std::string &value) {
  return value == "clear" || value == "commit_raw" ||
         value == "commit_composing" || value == "commit_preview";
}

std::string normalizeAcceleratorProvider(const std::string &value) {
  const std::string lower = toLowerAscii(trim(value));
  if (lower == "cpu" || lower == "auto" || lower == "npu" ||
      lower == "vitisai" || lower == "openvino" || lower == "qnn" ||
      lower == "directml" || lower == "cuda" || lower == "coreml") {
    return lower;
  }
  return "cpu";
}

std::string normalizeVoicePunctuationMode(const std::string &value) {
  const std::string lower = toLowerAscii(trim(value));
  if (lower == "auto" || lower == "omit_trailing" ||
      lower == "omit_all" || lower == "space") {
    return lower;
  }
  return "auto";
}

std::string normalizeVoicePolishPreset(const std::string &value) {
  const std::string lower = toLowerAscii(trim(value));
  if (lower == "cleanup" || lower == "faithful" || lower == "zh2en" ||
      lower == "casual" || lower == "custom") {
    return lower;
  }
  return "cleanup";
}

std::string normalizeWubiAutoClear(const std::string &value) {
  const std::string lower = toLowerAscii(trim(value));
  if (lower == "max_length" || lower == "auto" || lower == "manual") {
    return lower;
  }
  return "max_length";
}

std::string normalizeCorrectionStrength(const std::string &value) {
  const std::string lower = toLowerAscii(trim(value));
  if (lower == "never" || lower == "careful" || lower == "standard" ||
      lower == "eager") {
    return lower;
  }
  return "careful";
}

Settings Settings::load() {
  Settings settings;
  const std::string data = readFile(settingsPath());
  if (data.empty()) {
    return settings;
  }
  bool hasVoicePunctuationMode = false;
  bool hasVoiceKeepPunctuation = false;
  for (const auto &line : splitKeepEmpty(data, '\n')) {
    const std::string text = trim(line);
    if (text.empty() || text[0] == '#') {
      continue;
    }
    const size_t eq = text.find('=');
    if (eq == std::string::npos) {
      continue;
    }
    const std::string key = trim(text.substr(0, eq));
    const std::string value = trim(text.substr(eq + 1));
    if (key == "schema") {
      settings.schema = value;
      if (isDoublePinyinSchema(value)) {
        settings.lastDoubleSchema = value;
      } else if (isWubiSchema(value)) {
        settings.lastWubiSchema = value;
      }
    } else if (key == "last_double_schema") {
      if (isDoublePinyinSchema(value)) {
        settings.lastDoubleSchema = value;
      }
    } else if (key == "last_wubi_schema") {
      if (isWubiSchema(value)) {
        settings.lastWubiSchema = value;
      }
    } else if (key == "wubi_auto_select") {
      settings.wubiAutoSelect = toBool(value, settings.wubiAutoSelect);
    } else if (key == "wubi_auto_clear") {
      settings.wubiAutoClear = normalizeWubiAutoClear(value);
    } else if (key == "wubi_code_hint") {
      settings.wubiCodeHint = toBool(value, settings.wubiCodeHint);
    } else if (key == "wubi_user_dict") {
      settings.wubiUserDict = toBool(value, settings.wubiUserDict);
    } else if (key == "wubi_auto_encode") {
      settings.wubiAutoEncode = toBool(value, settings.wubiAutoEncode);
    } else if (key == "wubi_single_char_first") {
      settings.wubiSingleCharFirst =
          toBool(value, settings.wubiSingleCharFirst);
    } else if (key == "wubi_semicolon_select") {
      settings.wubiSemicolonSelect =
          toBool(value, settings.wubiSemicolonSelect);
    } else if (key == "correction") {
      settings.correction = toBool(value, settings.correction);
    } else if (key == "correction_neighbor") {
      settings.neighbor = toBool(value, settings.neighbor);
    } else if (key == "correction_transposition") {
      settings.transposition = toBool(value, settings.transposition);
    } else if (key == "correction_extra") {
      settings.extra = toBool(value, settings.extra);
    } else if (key == "correction_omission") {
      settings.omission = toBool(value, settings.omission);
    } else if (key == "correction_strength") {
      settings.correctionStrength = normalizeCorrectionStrength(value);
    } else if (key == "rare_chars") {
      settings.rareChars = toBool(value, settings.rareChars);
    } else if (key == "mixed_input") {
      settings.mixedInput = toBool(value, settings.mixedInput);
    } else if (key == "quick_phrase_typing") {
      settings.quickPhraseTyping = toBool(value, settings.quickPhraseTyping);
    } else if (key == "pangu_auto_space") {
      settings.panguAutoSpace = toBool(value, settings.panguAutoSpace);
    } else if (key == "full_pinyin_abbrev") {
      settings.fullPinyinAbbrev = toBool(value, settings.fullPinyinAbbrev);
    } else if (key == "double_pinyin_abbrev") {
      settings.doublePinyinAbbrev = toBool(value, settings.doublePinyinAbbrev);
    } else if (key == "capital_english_compose") {
      settings.capitalEnglishCompose =
          toBool(value, settings.capitalEnglishCompose);
    } else if (key == "chinese_punct") {
      settings.chinesePunct = toBool(value, settings.chinesePunct);
    } else if (key == "auto_pair") {
      settings.autoPair = toBool(value, settings.autoPair);
    } else if (key == "traditional") {
      settings.traditional = toBool(value, settings.traditional);
    } else if (key == "emoji") {
      settings.emoji = toBool(value, settings.emoji);
    } else if (key == "full_shape") {
      settings.fullShape = toBool(value, settings.fullShape);
    } else if (key == "blocked_words") {
      settings.blockedWords.clear();
      for (const auto &part : splitKeepEmpty(value, ',')) {
        const std::string word = trim(part);
        if (!word.empty()) {
          settings.blockedWords.push_back(word);
        }
      }
    } else if (key == "delete_candidate_shortcut") {
      settings.deleteCandidateShortcut = normalizeDeleteCandidateShortcut(value);
    } else if (key == "traditional_shortcut") {
      settings.traditionalShortcut = normalizeShortcut(value);
    } else if (key == "ascii_mode_shortcut") {
      settings.asciiModeShortcut = normalizeAsciiModeShortcut(value);
    } else if (key == "full_shape_shortcut") {
      settings.fullShapeShortcut = normalizeShortcut(value);
    } else if (key == "chinese_punct_shortcut") {
      settings.chinesePunctShortcut = normalizeShortcut(value);
    } else if (key == "clipboard_shortcut") {
      settings.clipboardShortcut = normalizeShortcut(value);
    } else if (key == "page_prev_shortcuts") {
      settings.pagePrevShortcuts = normalizePagingShortcutList(value);
    } else if (key == "page_next_shortcuts") {
      settings.pageNextShortcuts = normalizePagingShortcutList(value);
    } else if (key == "fuzzy_enabled") {
      settings.fuzzyEnabled = toBool(value, settings.fuzzyEnabled);
    } else if (key == "fuzzy_rules") {
      settings.fuzzyRules.clear();
      for (const auto &part : splitKeepEmpty(value, ',')) {
        const std::string id = trim(part);
        if (!id.empty()) {
          settings.fuzzyRules.insert(id);
        }
      }
    } else if (key == "grammar_model") {
      settings.grammarModel = grammarModelIdToString(parseGrammarModelId(value));
    } else if (key == "grammar_model_revision") {
      settings.grammarModelRevision = std::strtoll(value.c_str(), nullptr, 10);
    } else if (key == "sentence_guess") {
      settings.sentenceGuess = toBool(value, settings.sentenceGuess);
    } else if (key == "sentence_guess_model_revision") {
      settings.sentenceGuessModelRevision =
          std::strtoll(value.c_str(), nullptr, 10);
    } else if (key == "show_pinyin") {
      settings.showPinyin = toBool(value, settings.showPinyin);
    } else if (key == "embed_preedit") {
      settings.embedPreedit = toBool(value, settings.embedPreedit);
    } else if (key == "switch_behavior") {
      if (isValidSwitchBehavior(value)) {
        settings.switchBehavior = value;
      }
    } else if (key == "page_size") {
      settings.pageSize = std::atoi(value.c_str());
      if (settings.pageSize <= 0 || settings.pageSize > 9) {
        settings.pageSize = 9;
      }
    } else if (key == "candidate_limit") {
      settings.candidateLimit = std::atoi(value.c_str());
      if (settings.candidateLimit < 10) {
        settings.candidateLimit = 10;
      }
    } else if (key == "clipboard_history_enabled") {
      settings.clipboardHistoryEnabled =
          toBool(value, settings.clipboardHistoryEnabled);
    } else if (key == "clipboard_history_limit") {
      settings.clipboardHistoryLimit = std::atoi(value.c_str());
      if (settings.clipboardHistoryLimit < 20) {
        settings.clipboardHistoryLimit = 20;
      } else if (settings.clipboardHistoryLimit > 1000) {
        settings.clipboardHistoryLimit = 1000;
      }
    } else if (key == "typing_today_enabled") {
      settings.typingTodayEnabled = toBool(value, settings.typingTodayEnabled);
    } else if (key == "typing_analysis_enabled") {
      settings.typingAnalysisEnabled =
          toBool(value, settings.typingAnalysisEnabled);
    } else if (key == "typing_words_enabled") {
      settings.typingWordsEnabled = toBool(value, settings.typingWordsEnabled);
    } else if (key == "device_name") {
      settings.deviceName = sanitizeName(value);
    } else if (key == "voice_enabled") {
      settings.voiceEnabled = toBool(value, settings.voiceEnabled);
    } else if (key == "voice_engine_mode") {
      settings.voiceEngineMode = normalizeVoiceEngineMode(value);
    } else if (key == "voice_offline_engine_mode") {
      settings.voiceOfflineEngineMode = normalizeVoiceOfflineEngineMode(value);
    } else if (key == "voice_provider") {
      settings.voiceProvider = normalizeAcceleratorProvider(value);
    } else if (key == "guess_provider") {
      settings.guessProvider = normalizeAcceleratorProvider(value);
    } else if (key == "voice_hold_key") {
      settings.voiceHoldKey = normalizeVoiceHoldKey(value);
    } else if (key == "voice_hold_threshold_ms") {
      const int ms = std::atoi(value.c_str());
      settings.voiceHoldThresholdMs = ms < 200 ? 200 : (ms > 600 ? 600 : ms);
    } else if (key == "voice_mode_shortcut") {
      settings.voiceModeShortcut = normalizeShortcut(value);
    } else if (key == "voice_show_statusbar_mic") {
      settings.voiceShowStatusBarMic =
          toBool(value, settings.voiceShowStatusBarMic);
    } else if (key == "voice_mic_device") {
      settings.voiceMicDevice = value;
    } else if (key == "voice_denoise_enabled") {
      settings.voiceDenoiseEnabled =
          toBool(value, settings.voiceDenoiseEnabled);
    } else if (key == "voice_hotwords_enabled") {
      settings.voiceHotwordsEnabled =
          toBool(value, settings.voiceHotwordsEnabled);
    } else if (key == "voice_keep_model_resident") {
      settings.voiceKeepModelResident =
          toBool(value, settings.voiceKeepModelResident);
    } else if (key == "voice_punctuation_mode") {
      settings.voicePunctuationMode = normalizeVoicePunctuationMode(value);
      hasVoicePunctuationMode = true;
    } else if (key == "voice_keep_punctuation") {
      settings.voiceKeepPunctuation =
          toBool(value, settings.voiceKeepPunctuation);
      hasVoiceKeepPunctuation = true;
    } else if (key == "voice_model_revision") {
      settings.voiceModelRevision = std::strtoll(value.c_str(), nullptr, 10);
    } else if (key == "voice_online_provider") {
      settings.voiceOnlineProvider = value.empty() ? "openai" : toLowerAscii(value);
    } else if (key == "voice_online_api_key") {
      settings.voiceOnlineApiKey = value;
    } else if (key == "voice_online_url") {
      settings.voiceOnlineUrl = value;
    } else if (key == "voice_online_model") {
      settings.voiceOnlineModel = value;
    } else if (key == "voice_online_format") {
      settings.voiceOnlineFormat = normalizeVoiceOnlineFormat(value);
    } else if (key == "voice_online_json_body") {
      settings.voiceOnlineJsonBody = unescapeConfLine(value);
    } else if (key == "voice_online_response_path") {
      settings.voiceOnlineResponsePath = value;
    } else if (key == "voice_online_prompt") {
      settings.voiceOnlinePrompt = unescapeConfLine(value);
    } else if (key == "voice_online_verified_sig") {
      settings.voiceOnlineVerifiedSig = value;
    } else if (key == "voice_polish_enabled") {
      settings.voicePolishEnabled = toBool(value, settings.voicePolishEnabled);
    } else if (key == "voice_polish_provider") {
      settings.voicePolishProvider = toLowerAscii(value);
    } else if (key == "voice_polish_api_key") {
      settings.voicePolishApiKey = value;
    } else if (key == "voice_polish_url") {
      settings.voicePolishUrl = value;
    } else if (key == "voice_polish_model") {
      settings.voicePolishModel = value;
    } else if (key == "voice_polish_preset") {
      settings.voicePolishPreset = normalizeVoicePolishPreset(value);
    } else if (key == "voice_polish_custom_prompt") {
      settings.voicePolishCustomPrompt = unescapeConfLine(value);
    } else if (!key.empty()) {
      auto it = std::find_if(settings.extraEntries.begin(),
                             settings.extraEntries.end(),
                             [&key](const auto &entry) {
                               return entry.first == key;
                             });
      if (it != settings.extraEntries.end()) {
        it->second = value;
      } else {
        settings.extraEntries.emplace_back(key, value);
      }
    }
  }
  if (!hasVoicePunctuationMode && hasVoiceKeepPunctuation) {
    settings.voicePunctuationMode = settings.voiceKeepPunctuation ? "auto" : "space";
  }
  settings.voicePunctuationMode = normalizeVoicePunctuationMode(settings.voicePunctuationMode);
  settings.voiceKeepPunctuation = voicePunctuationLegacyKeep(settings.voicePunctuationMode);
  return settings;
}

std::string Settings::extraValue(const std::string &key) const {
  for (const auto &entry : extraEntries) {
    if (entry.first == key) {
      return entry.second;
    }
  }
  return {};
}

bool Settings::save() const {
  std::string data;
  data += "schema=" + schema + "\n";
  data += "last_double_schema=" + lastDoubleSchema + "\n";
  data += "last_wubi_schema=" +
          (isWubiSchema(lastWubiSchema) ? lastWubiSchema
                                        : std::string("zheguang_wubi86")) +
          "\n";
  data += "wubi_auto_select=" + boolText(wubiAutoSelect) + "\n";
  data += "wubi_auto_clear=" + normalizeWubiAutoClear(wubiAutoClear) + "\n";
  data += "wubi_code_hint=" + boolText(wubiCodeHint) + "\n";
  data += "wubi_user_dict=" + boolText(wubiUserDict) + "\n";
  data += "wubi_auto_encode=" + boolText(wubiAutoEncode) + "\n";
  data += "wubi_single_char_first=" + boolText(wubiSingleCharFirst) + "\n";
  data += "wubi_semicolon_select=" + boolText(wubiSemicolonSelect) + "\n";
  data += "correction=" + boolText(correction) + "\n";
  data += "correction_neighbor=" + boolText(neighbor) + "\n";
  data += "correction_transposition=" + boolText(transposition) + "\n";
  data += "correction_extra=" + boolText(extra) + "\n";
  data += "correction_omission=" + boolText(omission) + "\n";
  data += "correction_strength=" +
          normalizeCorrectionStrength(correctionStrength) + "\n";
  data += "rare_chars=" + boolText(rareChars) + "\n";
  data += "mixed_input=" + boolText(mixedInput) + "\n";
  data += "quick_phrase_typing=" + boolText(quickPhraseTyping) + "\n";
  data += "pangu_auto_space=" + boolText(panguAutoSpace) + "\n";
  data += "full_pinyin_abbrev=" + boolText(fullPinyinAbbrev) + "\n";
  data += "double_pinyin_abbrev=" + boolText(doublePinyinAbbrev) + "\n";
  data += "capital_english_compose=" + boolText(capitalEnglishCompose) + "\n";
  data += "chinese_punct=" + boolText(chinesePunct) + "\n";
  data += "auto_pair=" + boolText(autoPair) + "\n";
  data += "show_pinyin=" + boolText(showPinyin) + "\n";
  data += "embed_preedit=" + boolText(embedPreedit) + "\n";
  data += "switch_behavior=" +
          (isValidSwitchBehavior(switchBehavior) ? switchBehavior : "clear") +
          "\n";
  data += "traditional=" + boolText(traditional) + "\n";
  data += "emoji=" + boolText(emoji) + "\n";
  data += "full_shape=" + boolText(fullShape) + "\n";
  data += "blocked_words=";
  for (size_t i = 0; i < blockedWords.size(); ++i) {
    if (i > 0) {
      data += ",";
    }
    data += blockedWords[i];
  }
  data += "\n";
  data += "delete_candidate_shortcut=" +
          normalizeDeleteCandidateShortcut(deleteCandidateShortcut) + "\n";
  data += "traditional_shortcut=" + normalizeShortcut(traditionalShortcut) + "\n";
  data += "ascii_mode_shortcut=" + normalizeAsciiModeShortcut(asciiModeShortcut) + "\n";
  data += "full_shape_shortcut=" + normalizeShortcut(fullShapeShortcut) + "\n";
  data += "chinese_punct_shortcut=" + normalizeShortcut(chinesePunctShortcut) + "\n";
  data += "clipboard_shortcut=" + normalizeShortcut(clipboardShortcut) + "\n";
  data += "page_prev_shortcuts=" + normalizePagingShortcutList(pagePrevShortcuts) + "\n";
  data += "page_next_shortcuts=" + normalizePagingShortcutList(pageNextShortcuts) + "\n";
  data += "fuzzy_enabled=" + boolText(fuzzyEnabled) + "\n";
  std::string rules;
  for (const auto &id : fuzzyRules) {
    if (!rules.empty()) {
      rules += ",";
    }
    rules += id;
  }
  data += "fuzzy_rules=" + rules + "\n";
  data += "grammar_model=" +
          grammarModelIdToString(parseGrammarModelId(grammarModel)) + "\n";
  data += "grammar_model_revision=" + std::to_string(grammarModelRevision) + "\n";
  data += "sentence_guess=" + boolText(sentenceGuess) + "\n";
  data += "sentence_guess_model_revision=" +
          std::to_string(sentenceGuessModelRevision) + "\n";
  data += "guess_provider=" + normalizeAcceleratorProvider(guessProvider) + "\n";
  data += "page_size=" + std::to_string(pageSize) + "\n";
  data += "candidate_limit=" + std::to_string(candidateLimit) + "\n";
  data += "clipboard_history_enabled=" + boolText(clipboardHistoryEnabled) + "\n";
  const int clampedClipLimit =
      clipboardHistoryLimit < 20 ? 20 : (clipboardHistoryLimit > 1000 ? 1000 : clipboardHistoryLimit);
  data += "clipboard_history_limit=" + std::to_string(clampedClipLimit) + "\n";
  data += "typing_today_enabled=" + boolText(typingTodayEnabled) + "\n";
  data += "typing_analysis_enabled=" + boolText(typingAnalysisEnabled) + "\n";
  data += "typing_words_enabled=" + boolText(typingWordsEnabled) + "\n";
  if (!sanitizeName(deviceName).empty()) {
    data += "device_name=" + sanitizeName(deviceName) + "\n";
  }
  data += "voice_enabled=" + boolText(voiceEnabled) + "\n";
  data += "voice_engine_mode=" + normalizeVoiceEngineMode(voiceEngineMode) + "\n";
  if (!normalizeVoiceOfflineEngineMode(voiceOfflineEngineMode).empty()) {
    data += "voice_offline_engine_mode=" +
            normalizeVoiceOfflineEngineMode(voiceOfflineEngineMode) + "\n";
  }
  data += "voice_provider=" + normalizeAcceleratorProvider(voiceProvider) + "\n";
  data += "voice_hold_key=" + normalizeVoiceHoldKey(voiceHoldKey) + "\n";
  const int clampedHoldMs =
      voiceHoldThresholdMs < 200 ? 200 : (voiceHoldThresholdMs > 600 ? 600 : voiceHoldThresholdMs);
  data += "voice_hold_threshold_ms=" + std::to_string(clampedHoldMs) + "\n";
  data += "voice_mode_shortcut=" + normalizeShortcut(voiceModeShortcut) + "\n";
  data += "voice_show_statusbar_mic=" + boolText(voiceShowStatusBarMic) + "\n";
  if (!voiceMicDevice.empty()) {
    data += "voice_mic_device=" + voiceMicDevice + "\n";
  }
  data += "voice_denoise_enabled=" + boolText(voiceDenoiseEnabled) + "\n";
  data += "voice_hotwords_enabled=" + boolText(voiceHotwordsEnabled) + "\n";
  data += "voice_keep_model_resident=" + boolText(voiceKeepModelResident) + "\n";
  const std::string punctMode = normalizeVoicePunctuationMode(voicePunctuationMode);
  data += "voice_punctuation_mode=" + punctMode + "\n";
  data += "voice_keep_punctuation=" + boolText(voicePunctuationLegacyKeep(punctMode)) + "\n";
  data += "voice_model_revision=" + std::to_string(voiceModelRevision) + "\n";
  data += "voice_online_provider=" +
          (voiceOnlineProvider.empty() ? std::string("openai") : voiceOnlineProvider) + "\n";
  if (!voiceOnlineApiKey.empty()) {
    data += "voice_online_api_key=" + voiceOnlineApiKey + "\n";
  }
  if (!voiceOnlineUrl.empty()) {
    data += "voice_online_url=" + voiceOnlineUrl + "\n";
  }
  if (!voiceOnlineModel.empty()) {
    data += "voice_online_model=" + voiceOnlineModel + "\n";
  }
  data += "voice_online_format=" + normalizeVoiceOnlineFormat(voiceOnlineFormat) + "\n";
  if (!voiceOnlineJsonBody.empty()) {
    data += "voice_online_json_body=" + escapeConfLine(voiceOnlineJsonBody) + "\n";
  }
  if (!voiceOnlineResponsePath.empty()) {
    data += "voice_online_response_path=" + voiceOnlineResponsePath + "\n";
  }
  if (!voiceOnlinePrompt.empty()) {
    data += "voice_online_prompt=" + escapeConfLine(voiceOnlinePrompt) + "\n";
  }
  if (!voiceOnlineVerifiedSig.empty()) {
    data += "voice_online_verified_sig=" + voiceOnlineVerifiedSig + "\n";
  }
  data += "voice_polish_enabled=" + boolText(voicePolishEnabled) + "\n";
  if (!voicePolishProvider.empty()) {
    data += "voice_polish_provider=" + toLowerAscii(trim(voicePolishProvider)) + "\n";
  }
  if (!voicePolishApiKey.empty()) {
    data += "voice_polish_api_key=" + voicePolishApiKey + "\n";
  }
  if (!voicePolishUrl.empty()) {
    data += "voice_polish_url=" + voicePolishUrl + "\n";
  }
  if (!voicePolishModel.empty()) {
    data += "voice_polish_model=" + voicePolishModel + "\n";
  }
  data += "voice_polish_preset=" + normalizeVoicePolishPreset(voicePolishPreset) + "\n";
  if (!voicePolishCustomPrompt.empty()) {
    data += "voice_polish_custom_prompt=" + escapeConfLine(voicePolishCustomPrompt) + "\n";
  }
  for (const auto &entry : extraEntries) {
    if (!entry.first.empty()) {
      data += entry.first + "=" + entry.second + "\n";
    }
  }
  return writeFile(settingsPath(), data);
}

std::string defaultHardwareDeviceName() {
  static const std::string kCachedHardwareName = []() -> std::string {
#ifdef _WIN32
    for (const wchar_t *regKey :
         {L"SystemProductName", L"BaseBoardProduct", L"SystemFamily",
          L"SystemManufacturer", L"BaseBoardManufacturer"}) {
      const std::string val = readBiosRegString(regKey);
      if (!isPlaceholderHardwareName(val)) {
        return val;
      }
    }
    if (const char *comp = std::getenv("COMPUTERNAME")) {
      const std::string val = sanitizeName(comp);
      if (!val.empty()) {
        return val;
      }
    }
    return "Windows PC";
#elif defined(__APPLE__)
    char modelBuf[256] = {};
    size_t modelLen = sizeof(modelBuf);
    if (::sysctlbyname("hw.model", modelBuf, &modelLen, nullptr, 0) == 0 &&
        modelLen > 0) {
      const std::string val = sanitizeName(std::string(modelBuf, modelLen));
      if (!isPlaceholderHardwareName(val)) {
        return val;
      }
    }
    char hostBuf[256] = {};
    if (::gethostname(hostBuf, sizeof(hostBuf) - 1) == 0) {
      const std::string host = sanitizeName(hostBuf);
      if (!host.empty()) {
        return host;
      }
    }
    if (const char *envHost = std::getenv("HOSTNAME")) {
      const std::string val = sanitizeName(envHost);
      if (!val.empty()) {
        return val;
      }
    }
    return "Mac";
#else
    for (const char *path : {
             "/sys/class/dmi/id/product_name",
             "/sys/class/dmi/id/board_name",
             "/sys/devices/virtual/dmi/id/product_name",
             "/sys/devices/virtual/dmi/id/board_name",
             "/sys/class/dmi/id/product_family",
             "/sys/firmware/devicetree/base/model",
             "/sys/class/dmi/id/sys_vendor",
             "/sys/class/dmi/id/board_vendor",
         }) {
      const std::string val = sanitizeName(readFile(path));
      if (!isPlaceholderHardwareName(val)) {
        return val;
      }
    }
    const std::string host = sanitizeName(readFile("/etc/hostname"));
    if (!host.empty()) {
      return host;
    }
    if (const char *envHost = std::getenv("HOSTNAME")) {
      const std::string val = sanitizeName(envHost);
      if (!val.empty()) {
        return val;
      }
    }
    return "Linux PC";
#endif
  }();
  return kCachedHardwareName;
}

std::string effectiveDeviceName(const Settings &settings) {
  const std::string custom = sanitizeName(settings.deviceName);
  return custom.empty() ? defaultHardwareDeviceName() : custom;
}

std::string persistentDeviceId() {
  const std::string idPath = deviceIdFilePath();
  const std::string existing = sanitizeName(readFile(idPath));
  if (!existing.empty()) {
    return existing;
  }
  const std::string clipPath =
      pathToUtf8(utf8Path(userDataDir()) / "sync" / "clipboard.properties");
  const std::string clipData = readFile(clipPath);
  if (!clipData.empty()) {
    for (const auto &line : splitKeepEmpty(clipData, '\n')) {
      const std::string t = trim(line);
      const size_t eq = t.find('=');
      if (eq != std::string::npos && trim(t.substr(0, eq)) == "device_id") {
        const std::string found = sanitizeName(t.substr(eq + 1));
        if (!found.empty()) {
          writeFile(idPath, found + "\n");
          return found;
        }
      }
    }
  }
  static std::mutex fallbackMu;
  static std::string fallbackPath;
  static std::string fallbackId;
  {
    std::lock_guard<std::mutex> lock(fallbackMu);
    if (fallbackPath == idPath && !fallbackId.empty()) {
      writeFile(idPath, fallbackId + "\n");
      return fallbackId;
    }
  }
  uint32_t rnd = 0;
  try {
    std::random_device rd;
    rnd = rd();
  } catch (...) {
    rnd = static_cast<uint32_t>(
        std::chrono::steady_clock::now().time_since_epoch().count());
  }
  const uint64_t nowNs = static_cast<uint64_t>(
      std::chrono::system_clock::now().time_since_epoch().count());
  const uint32_t mixed =
      rnd ^ static_cast<uint32_t>(nowNs) ^ static_cast<uint32_t>(nowNs >> 32);
  std::ostringstream oss;
#ifdef _WIN32
  oss << "win-";
#elif defined(__APPLE__)
  oss << "mac-";
#else
  oss << "linux-";
#endif
  oss << std::hex << std::setfill('0') << std::setw(8) << mixed;
  const std::string generated = oss.str();
  if (!writeFile(idPath, generated + "\n")) {
    std::lock_guard<std::mutex> lock(fallbackMu);
    fallbackPath = idPath;
    fallbackId = generated;
  }
  return generated;
}

}  // namespace zg
