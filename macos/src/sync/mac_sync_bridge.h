// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// macOS background sync bridge:
// - Background auto_sync (`zheguang-sync sync --no-deploy`) + post-sync deploy trigger
// - Persistent clipboard-watch child (`zheguang-sync clipboard-watch`) + stdin PUSH <base64>
// - NSProcessInfo background activity assertion to prevent App Nap timer throttling

#ifndef ZG_MACOS_SYNC_MAC_SYNC_BRIDGE_H_
#define ZG_MACOS_SYNC_MAC_SYNC_BRIDGE_H_

#include <sys/types.h>

#include <cstddef>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "core/auto_sync.h"
#include "sync_bridge.h"

namespace zg::macos {

struct MacSyncBridgeConfig {
  int64_t autoSyncPollMs = 15 * 1000;
  int64_t autoSyncStartupIdleMs = 10 * 1000;
  int64_t autoSyncTypingIdleMs = 90 * 1000;
  int64_t autoSyncMinGapMs = 5 * 60 * 1000;
  int64_t autoSyncHourlyMs = 60 * 60 * 1000;
  int64_t autoSyncMaxRunMs = 10 * 60 * 1000;
  int64_t clipboardTickMs = 500;
  int64_t clipboardRestartCooldownMs = 3 * 1000;
  size_t inlinePushMaxBytes = 45 * 1024;
  size_t maxClipboardBytes = 80000;

  std::vector<std::string> autoSyncArgs = {"sync", "--no-deploy"};
  std::vector<std::string> clipboardWatchArgs = {"clipboard-watch"};

  std::function<std::string()> syncBinaryResolver;
  std::function<int64_t()> clockMs;
  std::function<bool(int64_t& inOutChangeCount, bool& outChanged, std::string& outUtf8)>
      pollClipboardUtf8;
  bool manageAppActivity = true;
};

class MacSyncBridge final : public zg::server::ISyncBridge {
 public:
  MacSyncBridge();
  explicit MacSyncBridge(MacSyncBridgeConfig config);
  ~MacSyncBridge() override;

  MacSyncBridge(const MacSyncBridge&) = delete;
  MacSyncBridge& operator=(const MacSyncBridge&) = delete;

  void onKeyActivity() override;
  void onTick(bool composingAnywhere, bool& outRequestDeploy) override;
  void onClipboardUpdate() override;
  void onShutdown() override;

  static std::string encodeBase64(const std::string& input);
  static bool pollMacClipboardUtf8(int64_t& inOutChangeCount,
                                   bool& outChanged,
                                   std::string& outUtf8);

  // Inspection helpers for unit tests.
  bool isAutoSyncRunning() const { return autoSyncRunning_; }
  bool isClipboardWatcherRunning() const { return clipboardPid_ > 0; }
  bool hasBackgroundActivity() const { return bgActivityToken_ != nullptr; }
  const zg::SyncSettings& syncSettings() const { return syncSettings_; }

 private:
  void initializeSyncStateIfNeeded();
  void initializeClipboardIfNeeded();
  int64_t nowMs() const;
  std::string resolveSyncBinary() const;
  bool refreshSyncSettings();
  bool isClipboardHistoryEnabled();
  void updateBackgroundActivity(bool needed);

  void checkAutoSyncCompletion(bool& outRequestDeploy);
  void autoSyncTick(bool composingAnywhere, bool& outRequestDeploy);
  void startAutoSync();
  void finishAutoSync(bool& outRequestDeploy);
  void stopAutoSync(bool terminateIfRunning);

  void clipboardTick();
  void ensureClipboardWatcher();
  void signalClipboardPush(const std::string& text);
  void stopClipboardWatcher();
  void reapPid(pid_t& pid);
  void waitAndClosePid(pid_t& pid, int timeoutMs);

  static bool spawnChildProcess(const std::string& binary,
                                const std::vector<std::string>& args,
                                bool attachStdinPipe,
                                pid_t& outPid,
                                int& outStdinWriteFd);

  MacSyncBridgeConfig config_;

  bool syncStateInit_ = false;
  int64_t syncConfMtimeMs_ = 0;
  zg::SyncSettings syncSettings_;
  bool clipSettingsInit_ = false;
  int64_t clipSettingsMtimeMs_ = 0;
  bool clipboardHistoryEnabled_ = true;
  void* bgActivityToken_ = nullptr;

  bool autoSyncRunning_ = false;
  bool autoSyncPending_ = false;
  int64_t autoSyncStartupMs_ = 0;
  int64_t autoSyncLastKeyMs_ = 0;
  int64_t autoSyncLastRunMs_ = 0;
  int64_t autoSyncStartedMs_ = 0;
  int64_t autoSyncChangeMs_ = 0;
  int64_t autoSyncTablesMs_ = 0;
  int64_t autoSyncStateMs_ = 0;
  int64_t autoSyncTickLastMs_ = 0;
  pid_t autoSyncPid_ = -1;

  bool clipboardInit_ = false;
  int64_t clipboardChangeCount_ = -1;
  std::string lastClipboard_;
  std::string pendingClipboardPush_;
  int64_t clipboardLastTickMs_ = 0;
  int64_t clipboardLastSpawnMs_ = 0;
  pid_t clipboardPid_ = -1;
  int clipboardStdinWriteFd_ = -1;
  pid_t stoppingClipboardPid_ = -1;
};

}  // namespace zg::macos

#endif  // ZG_MACOS_SYNC_MAC_SYNC_BRIDGE_H_
