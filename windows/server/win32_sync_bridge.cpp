// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "win32_sync_bridge.h"

#include <cwchar>
#include <utility>
#include <vector>

#include "core/clipboard_history.h"
#include "core/paths.h"
#include "core/session_topic_cache.h"
#include "core/settings.h"

namespace zg::server {
namespace {

std::wstring utf8ToWide(const std::string& utf8) {
  if (utf8.empty()) {
    return {};
  }
  const int needed = MultiByteToWideChar(
      CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), nullptr, 0);
  if (needed <= 0) {
    return {};
  }
  std::wstring wide(static_cast<size_t>(needed), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()),
                      wide.data(), needed);
  return wide;
}

std::string wideToUtf8(const wchar_t* wide, size_t len) {
  if (wide == nullptr || len == 0) {
    return {};
  }
  const int needed = WideCharToMultiByte(
      CP_UTF8, 0, wide, static_cast<int>(len), nullptr, 0, nullptr, nullptr);
  if (needed <= 0) {
    return {};
  }
  std::string out(static_cast<size_t>(needed), '\0');
  WideCharToMultiByte(CP_UTF8, 0, wide, static_cast<int>(len), out.data(),
                      needed, nullptr, nullptr);
  return out;
}

bool writeAllToPipe(HANDLE pipe, const std::string& data) {
  size_t offset = 0;
  while (offset < data.size()) {
    DWORD written = 0;
    const DWORD chunk = static_cast<DWORD>(data.size() - offset);
    if (!WriteFile(pipe, data.data() + offset, chunk, &written, nullptr) ||
        written == 0) {
      return false;
    }
    offset += static_cast<size_t>(written);
  }
  return true;
}

}  // namespace

Win32SyncBridge::Win32SyncBridge() : Win32SyncBridge(Win32SyncBridgeConfig{}) {}

Win32SyncBridge::Win32SyncBridge(Win32SyncBridgeConfig config)
    : config_(std::move(config)) {
  if (!config_.syncBinaryResolver) {
    config_.syncBinaryResolver = []() { return zg::syncBinaryPath(); };
  }
  if (!config_.clockMs) {
    config_.clockMs = []() { return zg::monotonicMs(); };
  }
  if (!config_.readClipboardUtf8) {
    config_.readClipboardUtf8 = [](std::string& outUtf8) {
      return Win32SyncBridge::readWin32ClipboardUtf8(outUtf8);
    };
  }
}

Win32SyncBridge::~Win32SyncBridge() { onShutdown(); }

std::string Win32SyncBridge::encodeBase64(const std::string& input) {
  static constexpr char kTable[] =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  std::string out;
  out.reserve(((input.size() + 2) / 3) * 4);
  const auto* bytes = reinterpret_cast<const unsigned char*>(input.data());
  size_t i = 0;
  while (i + 3 <= input.size()) {
    const uint32_t v = (static_cast<uint32_t>(bytes[i]) << 16) |
                       (static_cast<uint32_t>(bytes[i + 1]) << 8) |
                       static_cast<uint32_t>(bytes[i + 2]);
    out.push_back(kTable[(v >> 18) & 0x3F]);
    out.push_back(kTable[(v >> 12) & 0x3F]);
    out.push_back(kTable[(v >> 6) & 0x3F]);
    out.push_back(kTable[v & 0x3F]);
    i += 3;
  }
  const size_t rem = input.size() - i;
  if (rem == 1) {
    const uint32_t v = static_cast<uint32_t>(bytes[i]) << 16;
    out.push_back(kTable[(v >> 18) & 0x3F]);
    out.push_back(kTable[(v >> 12) & 0x3F]);
    out.push_back('=');
    out.push_back('=');
  } else if (rem == 2) {
    const uint32_t v = (static_cast<uint32_t>(bytes[i]) << 16) |
                       (static_cast<uint32_t>(bytes[i + 1]) << 8);
    out.push_back(kTable[(v >> 18) & 0x3F]);
    out.push_back(kTable[(v >> 12) & 0x3F]);
    out.push_back(kTable[(v >> 6) & 0x3F]);
    out.push_back('=');
  }
  return out;
}

bool Win32SyncBridge::readWin32ClipboardUtf8(std::string& outUtf8) {
  outUtf8.clear();
  if (!IsClipboardFormatAvailable(CF_UNICODETEXT)) {
    return false;
  }
  static const UINT kFmtExcludeMonitor =
      RegisterClipboardFormatW(L"ExcludeClipboardContentFromMonitorProcessing");
  static const UINT kFmtIgnoreViewer =
      RegisterClipboardFormatW(L"Clipboard Viewer Ignore");
  static const UINT kFmtCanIncludeHistory =
      RegisterClipboardFormatW(L"CanIncludeInClipboardHistory");
  static const UINT kFmtInternalReapply =
      RegisterClipboardFormatW(L"ZheGuangHistoryReapply");
  if ((kFmtExcludeMonitor != 0 && IsClipboardFormatAvailable(kFmtExcludeMonitor)) ||
      (kFmtIgnoreViewer != 0 && IsClipboardFormatAvailable(kFmtIgnoreViewer)) ||
      (kFmtInternalReapply != 0 && IsClipboardFormatAvailable(kFmtInternalReapply))) {
    return false;
  }
  // Keep retry tightly bounded so the server's main IPC thread cannot stall long if another
  // process holds the clipboard, while still tolerating brief post-CloseClipboard contention
  // with Windows Clipboard History (cbdhsvc) or other listeners.
  bool opened = false;
  for (int attempt = 0; attempt < 5; ++attempt) {
    if (OpenClipboard(nullptr)) {
      opened = true;
      break;
    }
    if (attempt < 4) {
      Sleep(4);
    }
  }
  if (!opened) {
    return false;
  }
  if (kFmtCanIncludeHistory != 0 && IsClipboardFormatAvailable(kFmtCanIncludeHistory)) {
    HANDLE hFlag = GetClipboardData(kFmtCanIncludeHistory);
    if (hFlag != nullptr && GlobalSize(hFlag) >= sizeof(DWORD)) {
      const auto* flagPtr = static_cast<const DWORD*>(GlobalLock(hFlag));
      const bool blocked = (flagPtr != nullptr && *flagPtr == 0);
      if (flagPtr != nullptr) {
        GlobalUnlock(hFlag);
      }
      if (blocked) {
        CloseClipboard();
        return false;
      }
    }
  }
  bool ok = false;
  HANDLE hData = GetClipboardData(CF_UNICODETEXT);
  if (hData != nullptr) {
    const SIZE_T maxBytes = GlobalSize(hData);
    const auto* wide = static_cast<const wchar_t*>(GlobalLock(hData));
    if (wide != nullptr) {
      if (maxBytes >= sizeof(wchar_t)) {
        const size_t maxChars = maxBytes / sizeof(wchar_t);
        const size_t len = wcsnlen(wide, maxChars);
        outUtf8 = wideToUtf8(wide, len);
        ok = true;
      }
      GlobalUnlock(hData);
    }
  }
  CloseClipboard();
  return ok;
}

int64_t Win32SyncBridge::nowMs() const { return config_.clockMs(); }

std::string Win32SyncBridge::resolveSyncBinary() const {
  return config_.syncBinaryResolver();
}

bool Win32SyncBridge::refreshSyncSettings() {
  const int64_t mtime = zg::newestChangeMs({zg::syncConfigFilePath()});
  if (syncStateInit_ && mtime == syncConfMtimeMs_) {
    return false;
  }
  syncConfMtimeMs_ = mtime;
  syncSettings_ = zg::loadSyncSettings();
  return true;
}

bool Win32SyncBridge::isClipboardHistoryEnabled() {
  const int64_t mtime = zg::newestChangeMs({zg::settingsFilePath()});
  if (!clipSettingsInit_ || mtime != clipSettingsMtimeMs_) {
    clipSettingsInit_ = true;
    clipSettingsMtimeMs_ = mtime;
    clipboardHistoryEnabled_ = zg::Settings::load().clipboardHistoryEnabled;
  }
  return clipboardHistoryEnabled_;
}

void Win32SyncBridge::initializeSyncStateIfNeeded() {
  if (syncStateInit_) {
    return;
  }
  const int64_t now = nowMs();
  autoSyncStartupMs_ = now;
  autoSyncTickLastMs_ = now;
  autoSyncTablesMs_ = zg::newestChangeMs(zg::rimeTablePaths());
  autoSyncChangeMs_ = zg::newestChangeMs(zg::autoSyncWatchPaths());
  autoSyncPending_ = true;
  refreshSyncSettings();
  syncStateInit_ = true;
}

void Win32SyncBridge::initializeClipboardIfNeeded() {
  if (clipboardInit_) {
    return;
  }
  std::string current;
  if (config_.readClipboardUtf8(current)) {
    lastClipboard_ = std::move(current);
  } else {
    lastClipboard_.clear();
  }
  clipboardInit_ = true;
  if (syncSettings_.clipboard && syncSettings_.mode != "none") {
    ensureClipboardWatcher();
  }
}

void Win32SyncBridge::onKeyActivity() { autoSyncLastKeyMs_ = nowMs(); }

void Win32SyncBridge::onTick(bool composingAnywhere, bool& outRequestDeploy) {
  outRequestDeploy = false;
  initializeSyncStateIfNeeded();
  const int64_t now = nowMs();

  checkAutoSyncCompletion(outRequestDeploy);

  const bool startupDue =
      autoSyncLastRunMs_ == 0 && autoSyncLastKeyMs_ == 0 && !autoSyncRunning_ &&
      now - autoSyncStartupMs_ >= config_.autoSyncStartupIdleMs &&
      now - autoSyncTickLastMs_ >= config_.autoSyncStartupIdleMs;
  if (startupDue || now - autoSyncTickLastMs_ >= config_.autoSyncPollMs) {
    autoSyncTickLastMs_ = now;
    autoSyncTick(composingAnywhere, outRequestDeploy);
  }

  if (!clipboardInit_ || now - clipboardLastTickMs_ >= config_.clipboardTickMs) {
    clipboardLastTickMs_ = now;
    clipboardTick();
  }
}

void Win32SyncBridge::onClipboardUpdate() {
  initializeSyncStateIfNeeded();
  const bool confChanged = refreshSyncSettings();
  const bool syncEnabled = syncSettings_.clipboard && syncSettings_.mode != "none";
  const bool historyEnabled = isClipboardHistoryEnabled();
  if (!syncEnabled) {
    pendingClipboardPush_.clear();
    stopClipboardWatcher();
  } else {
    if (confChanged && clipboardProc_ != nullptr) {
      clipboardLastSpawnMs_ = 0;
      stopClipboardWatcher();
    }
    ensureClipboardWatcher();
  }
  if (!syncEnabled && !historyEnabled) {
    clipboardInit_ = false;
    return;
  }
  if (!clipboardInit_) {
    clipboardInit_ = true;
  }

  std::string current;
  if (!config_.readClipboardUtf8(current)) {
    // Non-text format (e.g. CF_DIB) or sensitive/inaccessible: ignore without recording or pushing.
    lastClipboard_.clear();
    return;
  }
  if (current == lastClipboard_) {
    return;
  }
  lastClipboard_ = current;
  if (!current.empty() && current.size() <= config_.maxClipboardBytes) {
    zg::SessionTopicCache::instance().seedFromClipboard(current, /*privateInput=*/false);
    if (historyEnabled) {
      zg::recordLocalClipboardText(current);
    }
    if (syncEnabled) {
      signalClipboardPush(current);
    }
  }
}

void Win32SyncBridge::onShutdown() {
  pendingClipboardPush_.clear();
  if (clipboardStdinWrite_ != nullptr) {
    CloseHandle(clipboardStdinWrite_);
    clipboardStdinWrite_ = nullptr;
  }
  waitAndCloseProcess(clipboardProc_, 1500);
  waitAndCloseProcess(stoppingClipboardProc_, 1500);
  stopAutoSync(/*terminateIfRunning=*/true);
}

void Win32SyncBridge::checkAutoSyncCompletion(bool& outRequestDeploy) {
  if (!autoSyncRunning_) {
    return;
  }
  if (autoSyncProc_ == nullptr) {
    autoSyncRunning_ = false;
    finishAutoSync(outRequestDeploy);
    return;
  }
  const DWORD waitRes = WaitForSingleObject(autoSyncProc_, 0);
  if (waitRes == WAIT_OBJECT_0) {
    CloseHandle(autoSyncProc_);
    autoSyncProc_ = nullptr;
    autoSyncRunning_ = false;
    finishAutoSync(outRequestDeploy);
    return;
  }
  if (nowMs() - autoSyncStartedMs_ >= config_.autoSyncMaxRunMs) {
    stopAutoSync(/*terminateIfRunning=*/true);
  }
}

void Win32SyncBridge::autoSyncTick(bool composingAnywhere,
                                   bool& outRequestDeploy) {
  checkAutoSyncCompletion(outRequestDeploy);
  if (autoSyncRunning_) {
    return;
  }

  refreshSyncSettings();
  if (!syncSettings_.enabled || syncSettings_.mode == "none") {
    autoSyncPending_ = false;
    return;
  }

  const int64_t changed = zg::newestChangeMs(zg::autoSyncWatchPaths());
  if (changed != autoSyncChangeMs_) {
    autoSyncChangeMs_ = changed;
    autoSyncPending_ = true;
  }

  zg::AutoSyncInputs inputs;
  inputs.nowMs = nowMs();
  inputs.lastKeyMs = autoSyncLastKeyMs_;
  inputs.lastRunMs = autoSyncLastRunMs_;
  inputs.startupMs = autoSyncStartupMs_;
  inputs.pending = autoSyncPending_;
  // Keep 90s idle after typing or prior runs; evaluate initial startup pull at 10s.
  inputs.idleMs = (autoSyncLastRunMs_ == 0 && autoSyncLastKeyMs_ == 0)
                      ? config_.autoSyncStartupIdleMs
                      : config_.autoSyncTypingIdleMs;
  inputs.minGapMs = config_.autoSyncMinGapMs;
  inputs.hourlyMs = config_.autoSyncHourlyMs;

  if (!zg::autoSyncDue(inputs) || composingAnywhere) {
    return;
  }
  startAutoSync();
}

void Win32SyncBridge::startAutoSync() {
  const std::string binary = resolveSyncBinary();
  if (binary.empty()) {
    return;
  }
  autoSyncTablesMs_ = zg::newestChangeMs(zg::rimeTablePaths());
  autoSyncStateMs_ = zg::newestChangeMs({zg::syncStateFilePath()});

  HANDLE proc = nullptr;
  if (!spawnHiddenProcess(binary, config_.autoSyncArgs, nullptr, proc)) {
    return;
  }
  autoSyncProc_ = proc;
  autoSyncRunning_ = true;
  autoSyncPending_ = false;
  autoSyncStartedMs_ = nowMs();
  autoSyncLastRunMs_ = autoSyncStartedMs_;
}

void Win32SyncBridge::finishAutoSync(bool& outRequestDeploy) {
  const int64_t stateMtime = zg::newestChangeMs({zg::syncStateFilePath()});
  if (stateMtime == 0 || stateMtime == autoSyncStateMs_) {
    return;
  }
  autoSyncStateMs_ = stateMtime;
  const int64_t tablesMtime = zg::newestChangeMs(zg::rimeTablePaths());
  if (tablesMtime == autoSyncTablesMs_) {
    return;
  }
  autoSyncTablesMs_ = tablesMtime;
  outRequestDeploy = true;
}

void Win32SyncBridge::stopAutoSync(bool terminateIfRunning) {
  if (autoSyncProc_ != nullptr) {
    if (terminateIfRunning && WaitForSingleObject(autoSyncProc_, 0) != WAIT_OBJECT_0) {
      TerminateProcess(autoSyncProc_, 1);
      WaitForSingleObject(autoSyncProc_, 500);
    }
    CloseHandle(autoSyncProc_);
    autoSyncProc_ = nullptr;
  }
  autoSyncRunning_ = false;
}

void Win32SyncBridge::clipboardTick() {
  reapHandle(stoppingClipboardProc_);
  if (clipboardProc_ != nullptr &&
      WaitForSingleObject(clipboardProc_, 0) == WAIT_OBJECT_0) {
    CloseHandle(clipboardProc_);
    clipboardProc_ = nullptr;
    if (clipboardStdinWrite_ != nullptr) {
      CloseHandle(clipboardStdinWrite_);
      clipboardStdinWrite_ = nullptr;
    }
  }

  const bool confChanged = refreshSyncSettings();
  const bool syncEnabled = syncSettings_.clipboard && syncSettings_.mode != "none";
  const bool historyEnabled = isClipboardHistoryEnabled();
  if (!syncEnabled) {
    pendingClipboardPush_.clear();
    stopClipboardWatcher();
  } else if (confChanged && clipboardProc_ != nullptr) {
    clipboardLastSpawnMs_ = 0;
    stopClipboardWatcher();
  }
  if (!syncEnabled && !historyEnabled) {
    clipboardInit_ = false;
    return;
  }

  if (!clipboardInit_) {
    initializeClipboardIfNeeded();
    return;
  }

  if (syncEnabled) {
    ensureClipboardWatcher();
    if (!pendingClipboardPush_.empty() && clipboardStdinWrite_ != nullptr) {
      const std::string queued = std::move(pendingClipboardPush_);
      pendingClipboardPush_.clear();
      signalClipboardPush(queued);
    }
  }

  std::string current;
  if (!config_.readClipboardUtf8(current)) {
    lastClipboard_.clear();
    return;
  }
  if (current != lastClipboard_) {
    lastClipboard_ = current;
    if (!current.empty() && current.size() <= config_.maxClipboardBytes) {
      if (historyEnabled) {
        zg::recordLocalClipboardText(current);
      }
      if (syncEnabled) {
        signalClipboardPush(current);
      }
    }
  }
}

void Win32SyncBridge::ensureClipboardWatcher() {
  if (clipboardProc_ != nullptr && clipboardStdinWrite_ != nullptr) {
    return;
  }
  reapHandle(stoppingClipboardProc_);
  if (stoppingClipboardProc_ != nullptr) {
    return;
  }
  const int64_t now = nowMs();
  if (clipboardLastSpawnMs_ > 0 &&
      now - clipboardLastSpawnMs_ < config_.clipboardRestartCooldownMs) {
    return;
  }
  const std::string binary = resolveSyncBinary();
  if (binary.empty()) {
    return;
  }

  SECURITY_ATTRIBUTES sa{};
  sa.nLength = sizeof(sa);
  sa.bInheritHandle = TRUE;
  HANDLE hRead = nullptr;
  HANDLE hWrite = nullptr;
  if (!CreatePipe(&hRead, &hWrite, &sa, 0)) {
    return;
  }
  // Parent write end must NOT be inherited so closing it triggers EOF in child.
  if (!SetHandleInformation(hWrite, HANDLE_FLAG_INHERIT, 0)) {
    CloseHandle(hRead);
    CloseHandle(hWrite);
    return;
  }

  clipboardLastSpawnMs_ = now;
  HANDLE proc = nullptr;
  const bool started =
      spawnHiddenProcess(binary, config_.clipboardWatchArgs, hRead, proc);
  CloseHandle(hRead);
  if (!started) {
    CloseHandle(hWrite);
    return;
  }
  clipboardProc_ = proc;
  clipboardStdinWrite_ = hWrite;
}

void Win32SyncBridge::signalClipboardPush(const std::string& text) {
  ensureClipboardWatcher();
  if (clipboardStdinWrite_ == nullptr) {
    pendingClipboardPush_ = text;
    return;
  }
  const std::string cmd =
      text.size() <= config_.inlinePushMaxBytes
          ? ("PUSH " + encodeBase64(text) + "\n")
          : std::string("PUSH\n");
  if (!writeAllToPipe(clipboardStdinWrite_, cmd)) {
    stopClipboardWatcher();
    pendingClipboardPush_ = text;
  }
}

void Win32SyncBridge::stopClipboardWatcher() {
  if (clipboardStdinWrite_ != nullptr) {
    CloseHandle(clipboardStdinWrite_);
    clipboardStdinWrite_ = nullptr;
  }
  if (clipboardProc_ != nullptr) {
    if (WaitForSingleObject(clipboardProc_, 0) == WAIT_OBJECT_0) {
      CloseHandle(clipboardProc_);
    } else {
      waitAndCloseProcess(stoppingClipboardProc_, 500);
      stoppingClipboardProc_ = clipboardProc_;
    }
    clipboardProc_ = nullptr;
  }
}

void Win32SyncBridge::reapHandle(HANDLE& proc) {
  if (proc != nullptr && WaitForSingleObject(proc, 0) == WAIT_OBJECT_0) {
    CloseHandle(proc);
    proc = nullptr;
  }
}

void Win32SyncBridge::waitAndCloseProcess(HANDLE& proc, DWORD timeoutMs) {
  if (proc == nullptr) {
    return;
  }
  if (WaitForSingleObject(proc, timeoutMs) != WAIT_OBJECT_0) {
    TerminateProcess(proc, 1);
    WaitForSingleObject(proc, 500);
  }
  CloseHandle(proc);
  proc = nullptr;
}

bool Win32SyncBridge::spawnHiddenProcess(const std::string& binaryUtf8,
                                         const std::wstring& args,
                                         HANDLE stdinHandle,
                                         HANDLE& outProcess) {
  outProcess = nullptr;
  const std::wstring wideBinary = utf8ToWide(binaryUtf8);
  if (wideBinary.empty()) {
    return false;
  }
  std::wstring cmdLine = L"\"" + wideBinary + L"\"";
  if (!args.empty()) {
    cmdLine.push_back(L' ');
    cmdLine += args;
  }

  SECURITY_ATTRIBUTES sa{};
  sa.nLength = sizeof(sa);
  sa.bInheritHandle = TRUE;
  HANDLE hNul = CreateFileW(
      L"NUL", GENERIC_READ | GENERIC_WRITE,
      FILE_SHARE_READ | FILE_SHARE_WRITE, &sa, OPEN_EXISTING,
      FILE_ATTRIBUTE_NORMAL, nullptr);

  HANDLE effectiveStdin = (stdinHandle != nullptr) ? stdinHandle : hNul;
  HANDLE inheritList[2]{};
  DWORD inheritCount = 0;
  if (effectiveStdin != nullptr) {
    inheritList[inheritCount++] = effectiveStdin;
  }
  if (hNul != nullptr && hNul != effectiveStdin) {
    inheritList[inheritCount++] = hNul;
  }

  STARTUPINFOEXW siEx{};
  siEx.StartupInfo.cb = sizeof(siEx);
  siEx.StartupInfo.dwFlags = STARTF_USESHOWWINDOW | STARTF_USESTDHANDLES;
  siEx.StartupInfo.wShowWindow = SW_HIDE;
  siEx.StartupInfo.hStdInput = effectiveStdin;
  siEx.StartupInfo.hStdOutput = hNul;
  siEx.StartupInfo.hStdError = hNul;

  std::vector<uint8_t> attrBuf;
  bool hasAttrList = false;
  if (inheritCount > 0) {
    SIZE_T attrSize = 0;
    InitializeProcThreadAttributeList(nullptr, 1, 0, &attrSize);
    if (attrSize > 0) {
      attrBuf.resize(attrSize);
      auto* attrList =
          reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(attrBuf.data());
      if (InitializeProcThreadAttributeList(attrList, 1, 0, &attrSize) &&
          UpdateProcThreadAttribute(
              attrList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, inheritList,
              inheritCount * sizeof(HANDLE), nullptr, nullptr)) {
        siEx.lpAttributeList = attrList;
        hasAttrList = true;
      }
    }
  }

  PROCESS_INFORMATION pi{};
  const DWORD flags =
      CREATE_NO_WINDOW | (hasAttrList ? EXTENDED_STARTUPINFO_PRESENT : 0);
  const BOOL ok = CreateProcessW(
      nullptr, cmdLine.data(), nullptr, nullptr, TRUE, flags, nullptr, nullptr,
      &siEx.StartupInfo, &pi);

  if (hasAttrList) {
    DeleteProcThreadAttributeList(siEx.lpAttributeList);
  }
  if (hNul != nullptr) {
    CloseHandle(hNul);
  }
  if (!ok) {
    return false;
  }
  CloseHandle(pi.hThread);
  outProcess = pi.hProcess;
  return true;
}

}  // namespace zg::server
