// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "config_watcher.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <sys/stat.h>
#endif

#include <sstream>

#include "core/fuzzy.h"
#include "core/paths.h"
#include "core/text.h"

namespace zg::server {

ConfigWatcher::FileStamp ConfigWatcher::readStamp(const std::string& path) {
  FileStamp stamp;
#ifdef _WIN32
  WIN32_FILE_ATTRIBUTE_DATA data{};
  const std::filesystem::path fsPath = zg::utf8Path(path);
  if (!GetFileAttributesExW(fsPath.c_str(), GetFileExInfoStandard, &data)) {
    return stamp;
  }
  stamp.exists = true;
  stamp.writeTime = (static_cast<uint64_t>(data.ftLastWriteTime.dwHighDateTime) << 32) |
                    static_cast<uint64_t>(data.ftLastWriteTime.dwLowDateTime);
  stamp.fileSize = (static_cast<uint64_t>(data.nFileSizeHigh) << 32) |
                   static_cast<uint64_t>(data.nFileSizeLow);
#else
  struct stat st {};
  if (::stat(path.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) {
    return stamp;
  }
  stamp.exists = true;
#ifdef __APPLE__
  stamp.writeTime = static_cast<uint64_t>(st.st_mtimespec.tv_sec) * 1000000000ULL +
                    static_cast<uint64_t>(st.st_mtimespec.tv_nsec);
#else
  stamp.writeTime = static_cast<uint64_t>(st.st_mtim.tv_sec) * 1000000000ULL +
                    static_cast<uint64_t>(st.st_mtim.tv_nsec);
#endif
  stamp.fileSize = static_cast<uint64_t>(st.st_size);
#endif
  return stamp;
}

std::string ConfigWatcher::extractSkinSignature(const std::string& content) {
  std::string sig;
  for (const auto& line : zg::splitKeepEmpty(content, '\n')) {
    const std::string t = zg::trim(line);
    if (t.rfind("skin_", 0) == 0 || t.rfind("embed_preedit=", 0) == 0) {
      sig += t;
      sig.push_back('\n');
    }
  }
  return sig;
}

bool ConfigWatcher::extractShowTrayIcon(const std::string& content) {
  bool show = true;
  for (const auto& line : zg::splitKeepEmpty(content, '\n')) {
    const std::string t = zg::trim(line);
    if (t.empty() || t[0] == '#') {
      continue;
    }
    const size_t eq = t.find('=');
    if (eq == std::string::npos) {
      continue;
    }
    if (zg::trim(t.substr(0, eq)) != "show_tray_icon") {
      continue;
    }
    std::string val = zg::trim(t.substr(eq + 1));
    for (char& ch : val) {
      if (ch >= 'A' && ch <= 'Z') {
        ch = static_cast<char>(ch - 'A' + 'a');
      }
    }
    if (val == "false" || val == "0" || val == "no" || val == "off") {
      show = false;
    } else if (val == "true" || val == "1" || val == "yes" || val == "on") {
      show = true;
    }
  }
  return show;
}

std::set<std::string> ConfigWatcher::effectiveFuzzy(const zg::Settings& s) {
  return s.fuzzyEnabled ? zg::normalizeFuzzyIds(s.fuzzyRules) : std::set<std::string>{};
}

void ConfigWatcher::loadInitial(zg::Settings& outSettings) {
  const std::string path = zg::settingsFilePath();
  lastStamp_ = readStamp(path);
  lastContent_ = lastStamp_.exists ? zg::readFile(path) : std::string();
  lastSkinSignature_ = extractSkinSignature(lastContent_);
  lastShowTrayIcon_ = extractShowTrayIcon(lastContent_);
  outSettings = zg::Settings::load();
}

ConfigDiff ConfigWatcher::reloadIfChanged(zg::Settings& currentSettings, bool forceContentCheck) {
  ConfigDiff diff;
  const std::string path = zg::settingsFilePath();
  const FileStamp stamp = readStamp(path);

  const bool metaChanged = (stamp.exists != lastStamp_.exists) ||
                           (stamp.writeTime != lastStamp_.writeTime) ||
                           (stamp.fileSize != lastStamp_.fileSize);
  if (!metaChanged && !forceContentCheck) {
    return diff;
  }

  std::string content;
  if (stamp.exists) {
    content = zg::readFile(path);
    // Avoid reacting to a mid-write empty read when fileSize > 0
    if (content.empty() && stamp.fileSize > 0) {
      return diff;
    }
  }

  if (!metaChanged && content == lastContent_) {
    return diff;
  }
  if (metaChanged && stamp.exists && content == lastContent_ &&
      lastStamp_.exists == stamp.exists) {
    lastStamp_ = stamp;
    return diff;
  }

  const zg::Settings previous = currentSettings;
  const zg::Settings loaded = zg::Settings::load();
  const std::string newSkinSig = extractSkinSignature(content);
  const bool newShowTrayIcon = extractShowTrayIcon(content);

  diff.changed = true;
  diff.schemaChanged = (loaded.schema != previous.schema);
  diff.correctionChanged =
      (loaded.correction != previous.correction) ||
      (loaded.neighbor != previous.neighbor) ||
      (loaded.transposition != previous.transposition) ||
      (loaded.extra != previous.extra) ||
      (loaded.omission != previous.omission) ||
      (loaded.correctionStrength != previous.correctionStrength);
  diff.fuzzyChanged = (effectiveFuzzy(loaded) != effectiveFuzzy(previous));
  diff.grammarChanged = (loaded.grammarModel != previous.grammarModel) ||
                        (loaded.grammarModelRevision != previous.grammarModelRevision);
  diff.wubiPatchChanged =
      (loaded.wubiAutoSelect != previous.wubiAutoSelect) ||
      (loaded.wubiAutoClear != previous.wubiAutoClear) ||
      (loaded.wubiUserDict != previous.wubiUserDict) ||
      (loaded.wubiAutoEncode != previous.wubiAutoEncode) ||
      (loaded.wubiSingleCharFirst != previous.wubiSingleCharFirst);
  diff.sentenceGuessChanged =
      (loaded.sentenceGuess != previous.sentenceGuess) ||
      (loaded.sentenceGuessModelRevision != previous.sentenceGuessModelRevision) ||
      (loaded.guessProvider != previous.guessProvider);
  diff.traditionalChanged = (loaded.traditional != previous.traditional);
  diff.emojiChanged = (loaded.emoji != previous.emoji);
  diff.fullShapeChanged = (loaded.fullShape != previous.fullShape);
  diff.embedPreeditChanged = (loaded.embedPreedit != previous.embedPreedit);
  diff.skinChanged = (newSkinSig != lastSkinSignature_);
  diff.trayIconChanged = (newShowTrayIcon != lastShowTrayIcon_);
  diff.voiceModelRevisionChanged =
      (loaded.voiceModelRevision != previous.voiceModelRevision);
  diff.voiceModelSettingsChanged =
      diff.voiceModelRevisionChanged ||
      (loaded.voiceEnabled != previous.voiceEnabled) ||
      (loaded.voiceKeepModelResident != previous.voiceKeepModelResident) ||
      (loaded.voiceEngineMode != previous.voiceEngineMode) ||
      (loaded.voiceOfflineEngineMode != previous.voiceOfflineEngineMode) ||
      (loaded.voiceProvider != previous.voiceProvider) ||
      (loaded.voiceDenoiseEnabled != previous.voiceDenoiseEnabled) ||
      (loaded.voiceHotwordsEnabled != previous.voiceHotwordsEnabled);
  diff.voiceConfigChanged =
      diff.voiceModelSettingsChanged ||
      (loaded.voiceHoldKey != previous.voiceHoldKey) ||
      (loaded.voiceHoldThresholdMs != previous.voiceHoldThresholdMs) ||
      (loaded.voiceModeShortcut != previous.voiceModeShortcut) ||
      (loaded.voiceShowStatusBarMic != previous.voiceShowStatusBarMic) ||
      (loaded.voiceMicDevice != previous.voiceMicDevice) ||
      (loaded.voicePunctuationMode != previous.voicePunctuationMode) ||
      (loaded.voiceKeepPunctuation != previous.voiceKeepPunctuation);

  currentSettings = loaded;
  lastStamp_ = stamp;
  lastContent_ = std::move(content);
  lastSkinSignature_ = newSkinSig;
  lastShowTrayIcon_ = newShowTrayIcon;
  return diff;
}

bool ConfigWatcher::saveKeysPreservingExtras(
    const std::vector<std::pair<std::string, std::string>>& updates,
    const zg::Settings& currentSettings) {
  const std::string path = zg::settingsFilePath();
  const std::string existing = zg::readFile(path);

  bool ok = false;
  if (existing.empty()) {
    ok = currentSettings.save();
  } else {
    std::vector<std::string> lines = zg::splitKeepEmpty(existing, '\n');
    if (!lines.empty() && lines.back().empty() && existing.back() == '\n') {
      lines.pop_back();
    }
    std::vector<bool> replaced(updates.size(), false);
    for (auto& line : lines) {
      std::string raw = line;
      if (!raw.empty() && raw.back() == '\r') {
        raw.pop_back();
      }
      const std::string trimmed = zg::trim(raw);
      if (trimmed.empty() || trimmed[0] == '#') {
        continue;
      }
      const size_t eq = trimmed.find('=');
      if (eq == std::string::npos) {
        continue;
      }
      const std::string key = zg::trim(trimmed.substr(0, eq));
      for (size_t i = 0; i < updates.size(); ++i) {
        if (key == updates[i].first) {
          line = updates[i].first + "=" + updates[i].second;
          replaced[i] = true;
          break;
        }
      }
    }
    for (size_t i = 0; i < updates.size(); ++i) {
      if (!replaced[i]) {
        lines.push_back(updates[i].first + "=" + updates[i].second);
      }
    }
    std::ostringstream out;
    for (const auto& l : lines) {
      std::string clean = l;
      if (!clean.empty() && clean.back() == '\r') {
        clean.pop_back();
      }
      out << clean << "\n";
    }
    ok = zg::writeFile(path, out.str());
  }

  if (ok) {
    lastStamp_ = readStamp(path);
    lastContent_ = zg::readFile(path);
    lastSkinSignature_ = extractSkinSignature(lastContent_);
    lastShowTrayIcon_ = extractShowTrayIcon(lastContent_);
  }
  return ok;
}

bool ConfigWatcher::saveTraditionalPreservingExtras(bool traditional,
                                                   const zg::Settings& currentSettings) {
  zg::Settings copy = currentSettings;
  copy.traditional = traditional;
  return saveKeysPreservingExtras(
      {{"traditional", traditional ? "true" : "false"}}, copy);
}

}  // namespace zg::server
