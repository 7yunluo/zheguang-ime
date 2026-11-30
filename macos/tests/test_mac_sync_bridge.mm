// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#import <Cocoa/Cocoa.h>
#include <mach-o/dyld.h>
#include <unistd.h>

#include <atomic>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

#include "core/auto_sync.h"
#include "core/paths.h"
#include "sync/mac_sync_bridge.h"

#define ZG_CHECK(expr)                                                     \
  do {                                                                     \
    if (!(expr)) {                                                         \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr); \
      throw std::runtime_error(#expr);                                     \
    }                                                                      \
  } while (0)

namespace {

std::string selfExePath() {
  uint32_t size = 0;
  _NSGetExecutablePath(nullptr, &size);
  if (size == 0) {
    return {};
  }
  std::string buf(size, '\0');
  if (_NSGetExecutablePath(buf.data(), &size) != 0) {
    return {};
  }
  std::error_code ec;
  const std::filesystem::path resolved =
      std::filesystem::weakly_canonical(std::filesystem::path(buf.c_str()), ec);
  return ec ? std::string(buf.c_str()) : resolved.string();
}

struct TempHomeGuard {
  std::filesystem::path root;
  std::string prevHome;
  bool hadPrev = false;

  TempHomeGuard() {
    const char* tmp = std::getenv("TMPDIR");
    const std::filesystem::path base = tmp && *tmp ? std::filesystem::path(tmp)
                                                   : std::filesystem::path("/tmp");
    root = base / ("zg_mac_sync_test_" + std::to_string(getpid()) + "_" +
                   std::to_string(zg::monotonicMs()));
    std::filesystem::create_directories(root / "config");
    std::filesystem::create_directories(root / "user");
    std::filesystem::create_directories(root / "data" / "sync");
    std::filesystem::create_directories(root / "data" / "userdict");

    const char* prev = std::getenv("ZHEGUANG_HOME");
    if (prev != nullptr) {
      hadPrev = true;
      prevHome = prev;
    }
    ::setenv("ZHEGUANG_HOME", root.c_str(), 1);
  }

  ~TempHomeGuard() {
    if (hadPrev) {
      ::setenv("ZHEGUANG_HOME", prevHome.c_str(), 1);
    } else {
      ::unsetenv("ZHEGUANG_HOME");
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
  return std::string(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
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
  ::usleep(25000);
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
  using zg::macos::MacSyncBridge;
  ZG_CHECK(MacSyncBridge::encodeBase64("") == "");
  ZG_CHECK(MacSyncBridge::encodeBase64("f") == "Zg==");
  ZG_CHECK(MacSyncBridge::encodeBase64("fo") == "Zm8=");
  ZG_CHECK(MacSyncBridge::encodeBase64("foo") == "Zm9v");
  ZG_CHECK(MacSyncBridge::encodeBase64("mac-clip-1") == "bWFjLWNsaXAtMQ==");
  ZG_CHECK(MacSyncBridge::encodeBase64("hello-晢珖") == "aGVsbG8t5pmi54+W");
}

void testSyncConfHotReloadAndBackgroundActivity() {
  TempHomeGuard env;
  const std::filesystem::path conf = env.root / "config" / "sync.conf";
  writeUtf8File(conf, "mode=none\nauto=true\nclipboard=false\n");

  std::atomic<int64_t> fakeNow{1000};
  const std::string selfExe = selfExePath();
  ZG_CHECK(!selfExe.empty());

  zg::macos::MacSyncBridgeConfig cfg;
  cfg.clockMs = [&fakeNow]() { return fakeNow.load(); };
  cfg.syncBinaryResolver = [&selfExe]() { return selfExe; };
  cfg.autoSyncArgs = {"--mock-sync", env.root.string()};
  cfg.pollClipboardUtf8 = [](int64_t&, bool& outChanged, std::string& out) {
    outChanged = false;
    out.clear();
    return false;
  };

  zg::macos::MacSyncBridge bridge(std::move(cfg));
  bool deploy = false;
  bridge.onTick(false, deploy);
  ZG_CHECK(!deploy);
  ZG_CHECK(bridge.syncSettings().mode == "none");
  ZG_CHECK(!bridge.isAutoSyncRunning());
  ZG_CHECK(!bridge.hasBackgroundActivity());

  fakeNow = 20000;
  bridge.onTick(false, deploy);
  ZG_CHECK(!bridge.isAutoSyncRunning());

  // Hot-reload sync.conf to mode=cloud -> starts auto-sync + acquires App Nap assertion.
  ::usleep(25000);
  writeUtf8File(conf, "mode=cloud\nauto=true\nclipboard=false\n");
  fakeNow = 35000;
  bridge.onTick(false, deploy);
  ZG_CHECK(bridge.syncSettings().mode == "cloud");
  ZG_CHECK(bridge.hasBackgroundActivity());
  ZG_CHECK(bridge.isAutoSyncRunning());

  bool sawDeploy = false;
  for (int i = 0; i < 100; ++i) {
    ::usleep(30000);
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

  bridge.onShutdown();
  ZG_CHECK(!bridge.hasBackgroundActivity());
}

void testClipboardIndependentFromAutoAndComposing() {
  TempHomeGuard env;
  const std::filesystem::path conf = env.root / "config" / "sync.conf";
  writeUtf8File(conf, "mode=cloud\nauto=false\nclipboard=true\n");
  const std::filesystem::path logFile = env.root / "watch_log.txt";

  std::atomic<int64_t> fakeNow{1000};
  int64_t pasteboardVersion = 1;
  std::string clipText = "initial-clip";
  bool clipAvailable = true;
  const std::string selfExe = selfExePath();

  zg::macos::MacSyncBridgeConfig cfg;
  cfg.clockMs = [&fakeNow]() { return fakeNow.load(); };
  cfg.syncBinaryResolver = [&selfExe]() { return selfExe; };
  cfg.clipboardWatchArgs = {"--mock-watch", logFile.string()};
  cfg.pollClipboardUtf8 = [&pasteboardVersion, &clipText, &clipAvailable](
                              int64_t& inOutChangeCount, bool& outChanged, std::string& out) {
    if (inOutChangeCount == pasteboardVersion) {
      outChanged = false;
      out.clear();
      return false;
    }
    inOutChangeCount = pasteboardVersion;
    outChanged = true;
    if (!clipAvailable) {
      out.clear();
      return false;
    }
    out = clipText;
    return true;
  };

  zg::macos::MacSyncBridge bridge(std::move(cfg));
  bool deploy = false;
  // Even with composingAnywhere=true and auto=false, clipboard-watch + App Nap activity must run.
  bridge.onTick(/*composingAnywhere=*/true, deploy);
  ZG_CHECK(bridge.isClipboardWatcherRunning());
  ZG_CHECK(bridge.hasBackgroundActivity());

  // Initial clipboard must NOT be pushed on startup.
  ::usleep(50000);
  ZG_CHECK(readUtf8File(logFile).empty());

  // Non-text / concealed update must be ignored without pushing.
  ++pasteboardVersion;
  clipAvailable = false;
  fakeNow += 600;
  bridge.onTick(true, deploy);
  ::usleep(40000);
  ZG_CHECK(readUtf8File(logFile).empty());

  // Oversized text (>80000 bytes) must be ignored.
  ++pasteboardVersion;
  clipAvailable = true;
  clipText = std::string(80001, 'A');
  fakeNow += 600;
  bridge.onTick(true, deploy);
  ::usleep(40000);
  ZG_CHECK(readUtf8File(logFile).empty());

  // Valid UTF-8 clipboard updates -> PUSH <base64>\n.
  ++pasteboardVersion;
  clipText = "mac-clip-1";
  fakeNow += 600;
  bridge.onTick(true, deploy);

  // Version bump with identical text -> skipped.
  ++pasteboardVersion;
  fakeNow += 600;
  bridge.onTick(false, deploy);

  // Chinese UTF-8 text.
  ++pasteboardVersion;
  clipText = "hello-晢珖";
  fakeNow += 600;
  bridge.onTick(false, deploy);

  // Large text (>45KB, <=80KB) -> falls back to PUSH\n.
  ++pasteboardVersion;
  clipText = std::string(50000, 'B');
  fakeNow += 600;
  bridge.onTick(false, deploy);

  // Disabling clipboard in sync.conf stops watcher cleanly (EOF) and releases App Nap activity.
  ::usleep(50000);
  writeUtf8File(conf, "mode=cloud\nauto=false\nclipboard=false\n");
  fakeNow += 600;
  bridge.onTick(false, deploy);
  for (int i = 0; i < 50 && bridge.isClipboardWatcherRunning(); ++i) {
    ::usleep(20000);
    fakeNow += 600;
    bridge.onTick(false, deploy);
  }
  ZG_CHECK(!bridge.isClipboardWatcherRunning());
  ZG_CHECK(!bridge.hasBackgroundActivity());

  // Wait briefly for mock-watch to flush EOF.
  for (int i = 0; i < 40; ++i) {
    if (readUtf8File(logFile).find("EOF\n") != std::string::npos) {
      break;
    }
    ::usleep(20000);
  }
  const std::string log = readUtf8File(logFile);
  ZG_CHECK(log == "PUSH bWFjLWNsaXAtMQ==\nPUSH aGVsbG8t5pmi54+W\nPUSH\nEOF\n");

  bridge.onShutdown();
}

}  // namespace

int main(int argc, char* argv[]) {
  std::signal(SIGPIPE, SIG_IGN);
  if (argc >= 3) {
    const std::string mode = argv[1];
    const std::filesystem::path argPath(argv[2]);
    if (mode == "--mock-sync") {
      return runMockSync(argPath);
    }
    if (mode == "--mock-watch") {
      return runMockWatch(argPath);
    }
  }

  try {
    testBase64();
    testSyncConfHotReloadAndBackgroundActivity();
    testClipboardIndependentFromAutoAndComposing();
    std::printf("PASS test_mac_sync_bridge\n");
    return 0;
  } catch (const std::exception& e) {
    std::fprintf(stderr, "test_mac_sync_bridge exception: %s\n", e.what());
    return 1;
  }
}
