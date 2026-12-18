// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Win32 implementation of ISyncBridge for ZheGuangServer.exe:
// - Background auto_sync (`zheguang-sync.exe sync --no-deploy`) + post-sync deploy trigger
// - Persistent clipboard-watch child (`zheguang-sync.exe clipboard-watch`) + stdin PUSH <base64>

#ifndef ZG_WINDOWS_SERVER_WIN32_SYNC_BRIDGE_H_
#define ZG_WINDOWS_SERVER_WIN32_SYNC_BRIDGE_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <cstdint>
#include <functional>
#include <string>

#include "core/auto_sync.h"
#include "sync_bridge.h"

namespace zg::server {

struct Win32SyncBridgeConfig {
  int64_t autoSyncPollMs = 15 * 1000;
  int64_t autoSyncStartupIdleMs = 10 * 1000;
  int64_t autoSyncTypingIdleMs = 90 * 1000;
  int64_t autoSyncMinGapMs = 5 * 60 * 1000;
  int64_t autoSyncHourlyMs = 60 * 60 * 1000;
  int64_t autoSyncMaxRunMs = 10 * 60 * 1000;
  int64_t clipboardTickMs = 2000;
  int64_t clipboardRestartCooldownMs = 3 * 1000;
  size_t inlinePushMaxBytes = 45 * 1024;
  size_t maxClipboardBytes = 80000;

  std::wstring autoSyncArgs = L"sync --no-deploy";
  std::wstring clipboardWatchArgs = L"clipboard-watch";

  std::function<std::string()> syncBinaryResolver;
  std::function<int64_t()> clockMs;
  std::function<bool(std::string& outUtf8)> readClipboardUtf8;
};

class Win32SyncBridge final : public ISyncBridge {
 public:
  Win32SyncBridge();
  explicit Win32SyncBridge(Win32SyncBridgeConfig config);
  ~Win32SyncBridge() override;

  Win32SyncBridge(const Win32SyncBridge&) = delete;
  Win32SyncBridge& operator=(const Win32SyncBridge&) = delete;

  void onKeyActivity() override;
  void onTick(bool composingAnywhere, bool& outRequestDeploy) override;
  void onClipboardUpdate() override;
  void onShutdown() override;

  static std::string encodeBase64(const std::string& input);
  static bool readWin32ClipboardUtf8(std::string& outUtf8);

  // Inspection helpers for unit tests.
  bool isAutoSyncRunning() const { return autoSyncRunning_; }
  bool isClipboardWatcherRunning() const { return clipboardProc_ != nullptr; }
  const zg::SyncSettings& syncSettings() const { return syncSettings_; }

 private:
  void initializeSyncStateIfNeeded();
  void initializeClipboardIfNeeded();
  int64_t nowMs() const;
  std::string resolveSyncBinary() const;
  bool refreshSyncSettings();
  bool isClipboardHistoryEnabled();

  void checkAutoSyncCompletion(bool& outRequestDeploy);
  void autoSyncTick(bool composingAnywhere, bool& outRequestDeploy);
  void startAutoSync();
  void finishAutoSync(bool& outRequestDeploy);
  void stopAutoSync(bool terminateIfRunning);

  void clipboardTick();
  void ensureClipboardWatcher();
  void signalClipboardPush(const std::string& text);
  void stopClipboardWatcher();
  void reapHandle(HANDLE& proc);
  void waitAndCloseProcess(HANDLE& proc, DWORD timeoutMs);

  static bool spawnHiddenProcess(const std::string& binaryUtf8,
                                 const std::wstring& args,
                                 HANDLE stdinHandle,
                                 HANDLE& outProcess);

  Win32SyncBridgeConfig config_;

  bool syncStateInit_ = false;
  int64_t syncConfMtimeMs_ = 0;
  zg::SyncSettings syncSettings_;
  bool clipSettingsInit_ = false;
  int64_t clipSettingsMtimeMs_ = 0;
  bool clipboardHistoryEnabled_ = true;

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
  HANDLE autoSyncProc_ = nullptr;

  bool clipboardInit_ = false;
  std::string lastClipboard_;
  std::string pendingClipboardPush_;
  int64_t clipboardLastTickMs_ = 0;
  int64_t clipboardLastSpawnMs_ = 0;
  HANDLE clipboardProc_ = nullptr;
  HANDLE clipboardStdinWrite_ = nullptr;
  HANDLE stoppingClipboardProc_ = nullptr;
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_WIN32_SYNC_BRIDGE_H_
