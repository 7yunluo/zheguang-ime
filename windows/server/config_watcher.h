// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Watches settings.conf for hot-reload (including rapid back-to-back overwrites)
// and preserves non-Linux keys (e.g., skin_*) when saving traditional toggles.

#ifndef ZG_WINDOWS_SERVER_CONFIG_WATCHER_H_
#define ZG_WINDOWS_SERVER_CONFIG_WATCHER_H_

#include <cstdint>
#include <set>
#include <string>
#include <utility>
#include <vector>

#include "core/settings.h"

namespace zg::server {

struct ConfigDiff {
  bool changed = false;
  bool schemaChanged = false;
  bool correctionChanged = false;
  bool fuzzyChanged = false;
  bool grammarChanged = false;
  bool wubiPatchChanged = false;
  bool sentenceGuessChanged = false;
  bool traditionalChanged = false;
  bool emojiChanged = false;
  bool fullShapeChanged = false;
  bool embedPreeditChanged = false;
  bool skinChanged = false;
  bool trayIconChanged = false;
  bool voiceConfigChanged = false;
  bool voiceModelSettingsChanged = false;
  bool voiceModelRevisionChanged = false;
};

class ConfigWatcher {
 public:
  void loadInitial(zg::Settings& outSettings);

  // Checks settings.conf; forceContentCheck=true inspects file bytes even if mtime/size match.
  ConfigDiff reloadIfChanged(zg::Settings& currentSettings, bool forceContentCheck = false);

  bool showTrayIcon() const { return lastShowTrayIcon_; }

  // Updates or inserts arbitrary key=value pairs in settings.conf while preserving extra keys.
  bool saveKeysPreservingExtras(
      const std::vector<std::pair<std::string, std::string>>& updates,
      const zg::Settings& currentSettings);

  // Updates or inserts traditional=<true|false> in settings.conf while preserving extra keys.
  bool saveTraditionalPreservingExtras(bool traditional, const zg::Settings& currentSettings);

 private:
  struct FileStamp {
    bool exists = false;
    uint64_t writeTime = 0;
    uint64_t fileSize = 0;
  };

  static FileStamp readStamp(const std::string& path);
  static std::string extractSkinSignature(const std::string& content);
  static bool extractShowTrayIcon(const std::string& content);
  static std::set<std::string> effectiveFuzzy(const zg::Settings& s);

  FileStamp lastStamp_{};
  std::string lastContent_;
  std::string lastSkinSignature_;
  bool lastShowTrayIcon_ = true;
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_CONFIG_WATCHER_H_
