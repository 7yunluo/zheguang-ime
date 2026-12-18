// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shellapi.h>

#include <atomic>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

#include "core/auto_sync.h"
#include "core/paths.h"
#include "win32_sync_bridge.h"

#define ZG_CHECK(expr)                                                     \
  do {                                                                     \
    if (!(expr)) {                                                         \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr); \
      throw std::runtime_error(#expr);                                     \
    }                                                                      \
  } while (0)

namespace {

std::string selfExeUtf8() {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(nullptr, buf.data(),
                                       static_cast<DWORD>(buf.size()));
    if (n == 0) {
      return {};
    }
    if (n < buf.size() - 1) {
      buf.resize(n);
      break;
    }
    buf.resize(buf.size() * 2);
  }
  return zg::pathToUtf8(std::filesystem::path(buf));
}

struct TempHomeGuard {
  std::filesystem::path root;
  std::wstring prevHome;
  bool hadPrev = false;

  TempHomeGuard() {
    wchar_t tmp[MAX_PATH]{};
    GetTempPathW(MAX_PATH, tmp);
    root = std::filesystem::path(tmp) /
           (L"zg_m5_test_" + std::to_wstring(GetCurrentProcessId()) + L"_" +
            std::to_wstring(GetTickCount64()));
    std::filesystem::create_directories(root / "config");
    std::filesystem::create_directories(root / "user");
    std::filesystem::create_directories(root / "data" / "sync");
    std::filesystem::create_directories(root / "data" / "userdict");

    const DWORD len = GetEnvironmentVariableW(L"ZHEGUANG_HOME", nullptr, 0);
    if (len > 0) {
      hadPrev = true;
      prevHome.resize(len);
      GetEnvironmentVariableW(L"ZHEGUANG_HOME", prevHome.data(), len);
    }
    SetEnvironmentVariableW(L"ZHEGUANG_HOME", root.c_str());
  }

  ~TempHomeGuard() {
    if (hadPrev) {
      SetEnvironmentVariableW(L"ZHEGUANG_HOME", prevHome.c_str());
    } else {
      SetEnvironmentVariableW(L"ZHEGUANG_HOME", nullptr);
    }
    std::error_code ec;
    std::filesystem::remove_all(root, ec);
  }
};

void writeUtf8File(const std::filesystem::path& path, const std::string& content) {
  std::filesystem::create_directories(path.parent_path());
  std::ofstream out(path, std::ios::binary | std::ios::trunc);
  ZG_CHECK(out.is_open());
  out.write(content.data(), static_cast<std::streamsize>(content.size()));
  out.flush();
  ZG_CHECK(out.good());
}

std::string readUtf8File(const std::filesystem::path& path) {
  std::ifstream in(path, std::ios::binary);
  if (!in.is_open()) {
    return {};
  }
  return std::string(std::istreambuf_iterator<char>(in),
                     std::istreambuf_iterator<char>());
}

int runMockSync(const std::filesystem::path& homeRoot) {
  const std::filesystem::path countFile = homeRoot / "mock_sync_count.txt";
  int count = 0;
  {
    const std::string prev = readUtf8File(countFile);
    if (!prev.empty()) {
      count = std::atoi(prev.c_str());
    }
  }
  ++count;
  // Ensure NTFS mtime advances relative to pre-spawn stat.
  Sleep(25);
  writeUtf8File(homeRoot / "data" / "sync" / "state.properties",
                "lastAt=" + std::to_string(count) + "\n");
  writeUtf8File(homeRoot / "user" / "zheguang_synced.txt",
                "# mock\n星河测试\txing he ce shi\t" + std::to_string(count) + "\n");
  writeUtf8File(countFile, std::to_string(count) + "\n");
  return 0;
}

int runMockWatch(const std::filesystem::path& logFile) {
  std::string acc;
  std::string line;
  while (std::getline(std::cin, line)) {
    if (!line.empty() && line.back() == '\r') {
      line.pop_back();
    }
    acc += line;
    acc.push_back('\n');
    writeUtf8File(logFile, acc);
  }
  acc += "EOF\n";
  writeUtf8File(logFile, acc);
  return 0;
}

void testBase64() {
  using zg::server::Win32SyncBridge;
  ZG_CHECK(Win32SyncBridge::encodeBase64("") == "");
  ZG_CHECK(Win32SyncBridge::encodeBase64("f") == "Zg==");
  ZG_CHECK(Win32SyncBridge::encodeBase64("fo") == "Zm8=");
  ZG_CHECK(Win32SyncBridge::encodeBase64("foo") == "Zm9v");
  ZG_CHECK(Win32SyncBridge::encodeBase64("win-clip-1") == "d2luLWNsaXAtMQ==");
  ZG_CHECK(Win32SyncBridge::encodeBase64("hello-晢珖") == "aGVsbG8t5pmi54+W");
}

void testWin32ClipboardHelper() {
  // Verify CF_DIB-only and CF_UNICODETEXT handling if desktop clipboard is accessible.
  if (!OpenClipboard(nullptr)) {
    return;
  }
  EmptyClipboard();
  BITMAPINFOHEADER bi{};
  bi.biSize = sizeof(bi);
  bi.biWidth = 1;
  bi.biHeight = 1;
  bi.biPlanes = 1;
  bi.biBitCount = 24;
  HGLOBAL hDib = GlobalAlloc(GMEM_MOVEABLE, sizeof(bi) + 4);
  ZG_CHECK(hDib != nullptr);
  void* dibPtr = GlobalLock(hDib);
  ZG_CHECK(dibPtr != nullptr);
  std::memset(dibPtr, 0, sizeof(bi) + 4);
  std::memcpy(dibPtr, &bi, sizeof(bi));
  GlobalUnlock(hDib);
  ZG_CHECK(SetClipboardData(CF_DIB, hDib) != nullptr);
  CloseClipboard();

  std::string text = "sentinel";
  ZG_CHECK(!zg::server::Win32SyncBridge::readWin32ClipboardUtf8(text));
  ZG_CHECK(text.empty());

  const std::wstring wide = L"hello-\u6662\u73d6";
  const size_t bytes = (wide.size() + 1) * sizeof(wchar_t);
  HGLOBAL hUni = GlobalAlloc(GMEM_MOVEABLE, bytes);
  ZG_CHECK(hUni != nullptr);
  void* uniPtr = GlobalLock(hUni);
  ZG_CHECK(uniPtr != nullptr);
  std::memcpy(uniPtr, wide.c_str(), bytes);
  GlobalUnlock(hUni);
  ZG_CHECK(OpenClipboard(nullptr) != FALSE);
  EmptyClipboard();
  ZG_CHECK(SetClipboardData(CF_UNICODETEXT, hUni) != nullptr);
  CloseClipboard();

  ZG_CHECK(zg::server::Win32SyncBridge::readWin32ClipboardUtf8(text));
  ZG_CHECK(text == "hello-晢珖");

  if (OpenClipboard(nullptr)) {
    EmptyClipboard();
    CloseClipboard();
  }
}

void testSyncConfHotReloadAndStartupAutoSync() {
  TempHomeGuard env;
  const std::filesystem::path conf = env.root / "config" / "sync.conf";
  writeUtf8File(conf, "mode=none\nauto=true\nclipboard=false\n");

  std::atomic<int64_t> fakeNow{1000};
  const std::string selfExe = selfExeUtf8();

  zg::server::Win32SyncBridgeConfig cfg;
  cfg.clockMs = [&fakeNow]() { return fakeNow.load(); };
  cfg.syncBinaryResolver = [&selfExe]() { return selfExe; };
  cfg.autoSyncArgs = L"--mock-sync \"" + env.root.wstring() + L"\"";
  cfg.readClipboardUtf8 = [](std::string& out) {
    out.clear();
    return false;
  };

  zg::server::Win32SyncBridge bridge(std::move(cfg));
  bool deploy = false;
  bridge.onTick(false, deploy);
  ZG_CHECK(!deploy);
  ZG_CHECK(bridge.syncSettings().mode == "none");
  ZG_CHECK(!bridge.isAutoSyncRunning());

  // Advance past startup 10s while mode=none: should NOT run.
  fakeNow = 20000;
  bridge.onTick(false, deploy);
  ZG_CHECK(!bridge.isAutoSyncRunning());

  // Hot-reload sync.conf to mode=cloud.
  Sleep(25);
  writeUtf8File(conf, "mode=cloud\nauto=true\nclipboard=false\n");
  fakeNow = 35000;
  bridge.onTick(false, deploy);
  ZG_CHECK(bridge.syncSettings().mode == "cloud");
  ZG_CHECK(bridge.isAutoSyncRunning());

  // Wait for mock-sync child process to exit and verify post-sync deploy trigger.
  bool sawDeploy = false;
  for (int i = 0; i < 100; ++i) {
    Sleep(30);
    fakeNow += 100;
    deploy = false;
    bridge.onTick(false, deploy);
    if (deploy) {
      sawDeploy = true;
      break;
    }
  }
  ZG_CHECK(sawDeploy);
  ZG_CHECK(!bridge.isAutoSyncRunning());
  ZG_CHECK(readUtf8File(env.root / "mock_sync_count.txt") == "1\n");
}

void testAutoSyncTypingIdleAndMinGap() {
  TempHomeGuard env;
  const std::filesystem::path conf = env.root / "config" / "sync.conf";
  writeUtf8File(conf, "mode=cloud\nauto=true\nclipboard=false\n");

  std::atomic<int64_t> fakeNow{1000};
  const std::string selfExe = selfExeUtf8();

  zg::server::Win32SyncBridgeConfig cfg;
  cfg.clockMs = [&fakeNow]() { return fakeNow.load(); };
  cfg.syncBinaryResolver = [&selfExe]() { return selfExe; };
  cfg.autoSyncArgs = L"--mock-sync \"" + env.root.wstring() + L"\"";
  cfg.readClipboardUtf8 = [](std::string& out) {
    out.clear();
    return false;
  };

  zg::server::Win32SyncBridge bridge(std::move(cfg));
  bool deploy = false;
  bridge.onTick(false, deploy);

  // User types at t=5000 -> switches idle threshold from 10s startup to 90s typing idle.
  fakeNow = 5000;
  bridge.onKeyActivity();

  // At t=16000 (11s after key), must NOT run because 90s typing idle hasn't elapsed.
  fakeNow = 16000;
  bridge.onTick(false, deploy);
  ZG_CHECK(!bridge.isAutoSyncRunning());

  // At t=96000 (91s after key), MUST run.
  fakeNow = 96000;
  bridge.onTick(false, deploy);
  ZG_CHECK(bridge.isAutoSyncRunning());

  for (int i = 0; i < 100 && bridge.isAutoSyncRunning(); ++i) {
    Sleep(30);
    fakeNow += 100;
    bridge.onTick(false, deploy);
  }
  ZG_CHECK(!bridge.isAutoSyncRunning());
  ZG_CHECK(readUtf8File(env.root / "mock_sync_count.txt") == "1\n");

  // Mutate userdict 20s later; minGap (5m = 300s) must prevent immediate re-run.
  Sleep(25);
  writeUtf8File(env.root / "data" / "userdict" / "learned.txt", "新词\txin ci\t1\n");
  fakeNow = 200000;  // 104s after lastRun (96s), >90s idle, but <300s minGap.
  bridge.onTick(false, deploy);
  ZG_CHECK(!bridge.isAutoSyncRunning());

  // Past 5m minGap (96000 + 300000 = 396000): MUST run second sync.
  fakeNow = 400000;
  bridge.onTick(false, deploy);
  ZG_CHECK(bridge.isAutoSyncRunning());
  for (int i = 0; i < 100 && bridge.isAutoSyncRunning(); ++i) {
    Sleep(30);
    fakeNow += 100;
    bridge.onTick(false, deploy);
  }
  ZG_CHECK(readUtf8File(env.root / "mock_sync_count.txt") == "2\n");
}

void testClipboardPipePushAndEofShutdown() {
  TempHomeGuard env;
  const std::filesystem::path conf = env.root / "config" / "sync.conf";
  writeUtf8File(conf, "mode=cloud\nauto=false\nclipboard=true\n");
  const std::filesystem::path logFile = env.root / "watch_log.txt";

  std::atomic<int64_t> fakeNow{1000};
  std::string clipText = "initial-clip";
  bool clipAvailable = true;
  const std::string selfExe = selfExeUtf8();

  zg::server::Win32SyncBridgeConfig cfg;
  cfg.clockMs = [&fakeNow]() { return fakeNow.load(); };
  cfg.syncBinaryResolver = [&selfExe]() { return selfExe; };
  cfg.clipboardWatchArgs = L"--mock-watch \"" + logFile.wstring() + L"\"";
  cfg.readClipboardUtf8 = [&clipText, &clipAvailable](std::string& out) {
    if (!clipAvailable) {
      out.clear();
      return false;
    }
    out = clipText;
    return true;
  };

  zg::server::Win32SyncBridge bridge(std::move(cfg));
  bool deploy = false;
  bridge.onTick(false, deploy);
  ZG_CHECK(bridge.isClipboardWatcherRunning());

  // Initial clipboard must NOT be pushed on startup.
  Sleep(50);
  ZG_CHECK(readUtf8File(logFile).empty());

  // Non-text CF_DIB update must be ignored without error or PUSH.
  clipAvailable = false;
  bridge.onClipboardUpdate();
  Sleep(40);
  ZG_CHECK(readUtf8File(logFile).empty());

  // Oversized text (>80000 bytes) must be ignored.
  clipAvailable = true;
  clipText = std::string(80001, 'A');
  bridge.onClipboardUpdate();
  Sleep(40);
  ZG_CHECK(readUtf8File(logFile).empty());

  // Valid UTF-8 clipboard updates -> PUSH <base64>\n.
  clipText = "win-clip-1";
  bridge.onClipboardUpdate();
  // Duplicate update -> skipped.
  bridge.onClipboardUpdate();

  clipText = "hello-晢珖";
  bridge.onClipboardUpdate();

  // Close pipe on shutdown -> mock-watch must observe EOF and exit cleanly.
  bridge.onShutdown();
  ZG_CHECK(!bridge.isClipboardWatcherRunning());

  const std::string log = readUtf8File(logFile);
  ZG_CHECK(log == "PUSH d2luLWNsaXAtMQ==\nPUSH aGVsbG8t5pmi54+W\nEOF\n");

  // Also verify local clipboard history persistence wrote both entries.
  const std::string histJson = readUtf8File(env.root / "data" / "clipboard" / "history.json");
  ZG_CHECK(histJson.find("win-clip-1") != std::string::npos);
  ZG_CHECK(histJson.find("hello-晢珖") != std::string::npos);
}

void testClipboardHistoryDisabledSkipsRecording() {
  TempHomeGuard env;
  writeUtf8File(env.root / "config" / "settings.conf", "clipboard_history_enabled=false\n");
  writeUtf8File(env.root / "config" / "sync.conf", "mode=none\nclipboard=false\n");

  int64_t fakeNow = 1000;
  bool readCalled = false;
  zg::server::Win32SyncBridgeConfig cfg;
  cfg.clockMs = [&fakeNow]() { return fakeNow; };
  cfg.readClipboardUtf8 = [&readCalled](std::string& out) {
    readCalled = true;
    out = "secret-not-recorded";
    return true;
  };

  zg::server::Win32SyncBridge bridge(std::move(cfg));
  bool deploy = false;
  bridge.onTick(/*composingAnywhere=*/false, deploy);
  bridge.onClipboardUpdate();
  ZG_CHECK(!readCalled);
  ZG_CHECK(readUtf8File(env.root / "data" / "clipboard" / "history.json").empty());

  // Re-enabling local clipboard history resumes recording on next update.
  fakeNow += 5000;
  writeUtf8File(env.root / "config" / "settings.conf", "clipboard_history_enabled=true\n");
  // Ensure mtime advances beyond filesystem timestamp granularity.
  Sleep(25);
  writeUtf8File(env.root / "config" / "settings.conf",
                "clipboard_history_enabled=true\nclipboard_history_limit=50\n");
  bridge.onClipboardUpdate();
  ZG_CHECK(readCalled);
  const std::string histJson = readUtf8File(env.root / "data" / "clipboard" / "history.json");
  ZG_CHECK(histJson.find("secret-not-recorded") != std::string::npos);
  bridge.onShutdown();
}

}  // namespace

int main() {
  int argc = 0;
  LPWSTR* argv = CommandLineToArgvW(GetCommandLineW(), &argc);
  if (argv != nullptr && argc >= 3) {
    const std::wstring mode = argv[1];
    const std::filesystem::path argPath(argv[2]);
    LocalFree(argv);
    if (mode == L"--mock-sync") {
      return runMockSync(argPath);
    }
    if (mode == L"--mock-watch") {
      return runMockWatch(argPath);
    }
  } else if (argv != nullptr) {
    LocalFree(argv);
  }

  try {
    testBase64();
    testWin32ClipboardHelper();
    testSyncConfHotReloadAndStartupAutoSync();
    testAutoSyncTypingIdleAndMinGap();
    testClipboardPipePushAndEofShutdown();
    testClipboardHistoryDisabledSkipsRecording();
    std::printf("PASS test_m5_sync_bridge\n");
    return 0;
  } catch (const std::exception& e) {
    std::fprintf(stderr, "test_m5_sync_bridge exception: %s\n", e.what());
    return 1;
  }
}
