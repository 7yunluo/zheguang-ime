// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "sync/mac_sync_bridge.h"

#import <Cocoa/Cocoa.h>

#include <cerrno>
#include <csignal>
#include <fcntl.h>
#include <spawn.h>
#include <sys/wait.h>
#include <unistd.h>
#include <utility>
#include <vector>

extern char** environ;

namespace zg::macos {
namespace {

bool writeAllNonBlocking(int fd, const std::string& data) {
  size_t offset = 0;
  while (offset < data.size()) {
    const ssize_t written = ::write(fd, data.data() + offset, data.size() - offset);
    if (written > 0) {
      offset += static_cast<size_t>(written);
      continue;
    }
    if (written < 0 && errno == EINTR) {
      continue;
    }
    return false;
  }
  return true;
}

}  // namespace

MacSyncBridge::MacSyncBridge() : MacSyncBridge(MacSyncBridgeConfig{}) {}

MacSyncBridge::MacSyncBridge(MacSyncBridgeConfig config) : config_(std::move(config)) {
  if (!config_.syncBinaryResolver) {
    config_.syncBinaryResolver = []() { return zg::syncBinaryPath(); };
  }
  if (!config_.clockMs) {
    config_.clockMs = []() { return zg::monotonicMs(); };
  }
  if (!config_.pollClipboardUtf8) {
    config_.pollClipboardUtf8 = [](int64_t& inOutChangeCount, bool& outChanged,
                                   std::string& outUtf8) {
      return MacSyncBridge::pollMacClipboardUtf8(inOutChangeCount, outChanged, outUtf8);
    };
  }
}

MacSyncBridge::~MacSyncBridge() { onShutdown(); }

std::string MacSyncBridge::encodeBase64(const std::string& input) {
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

bool MacSyncBridge::pollMacClipboardUtf8(int64_t& inOutChangeCount,
                                         bool& outChanged,
                                         std::string& outUtf8) {
  @autoreleasepool {
    outChanged = false;
    outUtf8.clear();
    NSPasteboard* pb = NSPasteboard.generalPasteboard;
    if (!pb) {
      return false;
    }
    const int64_t count = static_cast<int64_t>(pb.changeCount);
    if (inOutChangeCount >= 0 && count == inOutChangeCount) {
      return false;
    }
    inOutChangeCount = count;
    outChanged = true;

    NSArray<NSPasteboardType>* types = pb.types;
    if (types && [types containsObject:@"org.nspasteboard.ConcealedType"]) {
      return false;
    }
    NSString* str = [pb stringForType:NSPasteboardTypeString];
    if (!str || str.length == 0) {
      return false;
    }
    const char* utf8 = str.UTF8String;
    if (!utf8) {
      return false;
    }
    outUtf8.assign(utf8);
    return true;
  }
}

int64_t MacSyncBridge::nowMs() const { return config_.clockMs(); }

std::string MacSyncBridge::resolveSyncBinary() const { return config_.syncBinaryResolver(); }

bool MacSyncBridge::refreshSyncSettings() {
  const int64_t mtime = zg::newestChangeMs({zg::syncConfigFilePath()});
  if (syncStateInit_ && mtime == syncConfMtimeMs_) {
    return false;
  }
  syncConfMtimeMs_ = mtime;
  syncSettings_ = zg::loadSyncSettings();
  const bool needBg =
      config_.manageAppActivity && syncSettings_.mode != "none" &&
      (syncSettings_.clipboard || syncSettings_.enabled);
  updateBackgroundActivity(needBg);
  return true;
}

void MacSyncBridge::updateBackgroundActivity(bool needed) {
  @autoreleasepool {
    if (needed && bgActivityToken_ == nullptr) {
      // Prevent macOS App Nap from throttling timers and child network I/O when
      // ZheGuang.app sits in the background with no visible candidate window.
      id<NSObject> token = [NSProcessInfo.processInfo
          beginActivityWithOptions:NSActivityUserInitiatedAllowingIdleSystemSleep
                            reason:@"ZheGuang background clipboard and dictionary sync"];
      if (token) {
        bgActivityToken_ = const_cast<void*>(CFBridgingRetain(token));
      }
    } else if (!needed && bgActivityToken_ != nullptr) {
      id<NSObject> token = CFBridgingRelease(bgActivityToken_);
      bgActivityToken_ = nullptr;
      if (token) {
        [NSProcessInfo.processInfo endActivity:token];
      }
    }
  }
}

void MacSyncBridge::initializeSyncStateIfNeeded() {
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

void MacSyncBridge::initializeClipboardIfNeeded() {
  if (clipboardInit_) {
    return;
  }
  bool changed = false;
  std::string current;
  if (config_.pollClipboardUtf8(clipboardChangeCount_, changed, current)) {
    lastClipboard_ = std::move(current);
  } else {
    lastClipboard_.clear();
  }
  clipboardInit_ = true;
  ensureClipboardWatcher();
}

void MacSyncBridge::onKeyActivity() { autoSyncLastKeyMs_ = nowMs(); }

void MacSyncBridge::onTick(bool composingAnywhere, bool& outRequestDeploy) {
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

void MacSyncBridge::onClipboardUpdate() {
  initializeSyncStateIfNeeded();
  const bool confChanged = refreshSyncSettings();
  if (!syncSettings_.clipboard || syncSettings_.mode == "none") {
    clipboardInit_ = false;
    clipboardChangeCount_ = -1;
    pendingClipboardPush_.clear();
    stopClipboardWatcher();
    return;
  }
  if (confChanged && clipboardPid_ > 0) {
    clipboardLastSpawnMs_ = 0;
    stopClipboardWatcher();
  }
  if (!clipboardInit_) {
    clipboardInit_ = true;
    ensureClipboardWatcher();
  }

  bool changed = false;
  std::string current;
  const bool ok = config_.pollClipboardUtf8(clipboardChangeCount_, changed, current);
  if (!changed) {
    return;
  }
  if (!ok) {
    lastClipboard_.clear();
    return;
  }
  if (current == lastClipboard_) {
    return;
  }
  lastClipboard_ = current;
  if (!current.empty() && current.size() <= config_.maxClipboardBytes) {
    signalClipboardPush(current);
  }
}

void MacSyncBridge::onShutdown() {
  updateBackgroundActivity(false);
  pendingClipboardPush_.clear();
  if (clipboardStdinWriteFd_ >= 0) {
    ::close(clipboardStdinWriteFd_);
    clipboardStdinWriteFd_ = -1;
  }
  waitAndClosePid(clipboardPid_, 1500);
  waitAndClosePid(stoppingClipboardPid_, 1500);
  stopAutoSync(/*terminateIfRunning=*/true);
}

void MacSyncBridge::checkAutoSyncCompletion(bool& outRequestDeploy) {
  if (!autoSyncRunning_) {
    return;
  }
  if (autoSyncPid_ <= 0) {
    autoSyncRunning_ = false;
    finishAutoSync(outRequestDeploy);
    return;
  }
  int status = 0;
  const pid_t ended = ::waitpid(autoSyncPid_, &status, WNOHANG);
  if (ended == autoSyncPid_ || (ended < 0 && errno == ECHILD)) {
    autoSyncPid_ = -1;
    autoSyncRunning_ = false;
    finishAutoSync(outRequestDeploy);
    return;
  }
  if (nowMs() - autoSyncStartedMs_ >= config_.autoSyncMaxRunMs) {
    stopAutoSync(/*terminateIfRunning=*/true);
  }
}

void MacSyncBridge::autoSyncTick(bool composingAnywhere, bool& outRequestDeploy) {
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

void MacSyncBridge::startAutoSync() {
  const std::string binary = resolveSyncBinary();
  if (binary.empty()) {
    return;
  }
  autoSyncTablesMs_ = zg::newestChangeMs(zg::rimeTablePaths());
  autoSyncStateMs_ = zg::newestChangeMs({zg::syncStateFilePath()});

  pid_t pid = -1;
  int unusedFd = -1;
  if (!spawnChildProcess(binary, config_.autoSyncArgs, /*attachStdinPipe=*/false, pid, unusedFd)) {
    return;
  }
  autoSyncPid_ = pid;
  autoSyncRunning_ = true;
  autoSyncPending_ = false;
  autoSyncStartedMs_ = nowMs();
  autoSyncLastRunMs_ = autoSyncStartedMs_;
}

void MacSyncBridge::finishAutoSync(bool& outRequestDeploy) {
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

void MacSyncBridge::stopAutoSync(bool terminateIfRunning) {
  if (autoSyncPid_ > 0) {
    if (terminateIfRunning) {
      waitAndClosePid(autoSyncPid_, 0);
    } else {
      reapPid(autoSyncPid_);
    }
  }
  autoSyncRunning_ = false;
}

void MacSyncBridge::clipboardTick() {
  reapPid(stoppingClipboardPid_);
  if (clipboardPid_ > 0) {
    int status = 0;
    const pid_t ended = ::waitpid(clipboardPid_, &status, WNOHANG);
    if (ended == clipboardPid_ || (ended < 0 && errno == ECHILD)) {
      clipboardPid_ = -1;
      if (clipboardStdinWriteFd_ >= 0) {
        ::close(clipboardStdinWriteFd_);
        clipboardStdinWriteFd_ = -1;
      }
    }
  }

  const bool confChanged = refreshSyncSettings();
  if (!syncSettings_.clipboard || syncSettings_.mode == "none") {
    clipboardInit_ = false;
    clipboardChangeCount_ = -1;
    pendingClipboardPush_.clear();
    stopClipboardWatcher();
    return;
  }
  if (confChanged && clipboardPid_ > 0) {
    clipboardLastSpawnMs_ = 0;
    stopClipboardWatcher();
  }

  if (!clipboardInit_) {
    initializeClipboardIfNeeded();
    return;
  }

  ensureClipboardWatcher();
  if (!pendingClipboardPush_.empty() && clipboardStdinWriteFd_ >= 0) {
    const std::string queued = std::move(pendingClipboardPush_);
    pendingClipboardPush_.clear();
    signalClipboardPush(queued);
  }

  bool changed = false;
  std::string current;
  const bool ok = config_.pollClipboardUtf8(clipboardChangeCount_, changed, current);
  if (!changed) {
    return;
  }
  if (!ok) {
    lastClipboard_.clear();
    return;
  }
  if (current != lastClipboard_) {
    lastClipboard_ = current;
    if (!current.empty() && current.size() <= config_.maxClipboardBytes) {
      signalClipboardPush(current);
    }
  }
}

void MacSyncBridge::ensureClipboardWatcher() {
  if (clipboardPid_ > 0 && clipboardStdinWriteFd_ >= 0) {
    return;
  }
  reapPid(stoppingClipboardPid_);
  if (stoppingClipboardPid_ > 0) {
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

  clipboardLastSpawnMs_ = now;
  pid_t pid = -1;
  int writeFd = -1;
  if (!spawnChildProcess(binary, config_.clipboardWatchArgs, /*attachStdinPipe=*/true, pid,
                         writeFd)) {
    return;
  }
  clipboardPid_ = pid;
  clipboardStdinWriteFd_ = writeFd;
}

void MacSyncBridge::signalClipboardPush(const std::string& text) {
  ensureClipboardWatcher();
  if (clipboardStdinWriteFd_ < 0) {
    pendingClipboardPush_ = text;
    return;
  }
  const std::string cmd =
      text.size() <= config_.inlinePushMaxBytes
          ? ("PUSH " + encodeBase64(text) + "\n")
          : std::string("PUSH\n");
  if (!writeAllNonBlocking(clipboardStdinWriteFd_, cmd)) {
    stopClipboardWatcher();
    pendingClipboardPush_ = text;
  }
}

void MacSyncBridge::stopClipboardWatcher() {
  if (clipboardStdinWriteFd_ >= 0) {
    ::close(clipboardStdinWriteFd_);
    clipboardStdinWriteFd_ = -1;
  }
  if (clipboardPid_ > 0) {
    int status = 0;
    const pid_t ended = ::waitpid(clipboardPid_, &status, WNOHANG);
    if (ended == clipboardPid_ || (ended < 0 && errno == ECHILD)) {
      clipboardPid_ = -1;
    } else {
      waitAndClosePid(stoppingClipboardPid_, 500);
      stoppingClipboardPid_ = clipboardPid_;
      clipboardPid_ = -1;
    }
  }
}

void MacSyncBridge::reapPid(pid_t& pid) {
  if (pid <= 0) {
    return;
  }
  int status = 0;
  const pid_t ended = ::waitpid(pid, &status, WNOHANG);
  if (ended == pid || (ended < 0 && errno == ECHILD)) {
    pid = -1;
  }
}

void MacSyncBridge::waitAndClosePid(pid_t& pid, int timeoutMs) {
  if (pid <= 0) {
    return;
  }
  int status = 0;
  const int steps = timeoutMs / 10;
  for (int i = 0; i <= steps; ++i) {
    const pid_t ended = ::waitpid(pid, &status, WNOHANG);
    if (ended == pid || (ended < 0 && errno == ECHILD)) {
      pid = -1;
      return;
    }
    if (i < steps) {
      ::usleep(10000);
    }
  }
  ::kill(pid, SIGTERM);
  for (int i = 0; i < 50; ++i) {
    const pid_t ended = ::waitpid(pid, &status, WNOHANG);
    if (ended == pid || (ended < 0 && errno == ECHILD)) {
      pid = -1;
      return;
    }
    ::usleep(10000);
  }
  ::kill(pid, SIGKILL);
  (void)::waitpid(pid, &status, 0);
  pid = -1;
}

bool MacSyncBridge::spawnChildProcess(const std::string& binary,
                                      const std::vector<std::string>& args,
                                      bool attachStdinPipe,
                                      pid_t& outPid,
                                      int& outStdinWriteFd) {
  outPid = -1;
  outStdinWriteFd = -1;
  if (binary.empty()) {
    return false;
  }

  int stdinFds[2] = {-1, -1};
  if (attachStdinPipe && ::pipe(stdinFds) != 0) {
    return false;
  }

  posix_spawn_file_actions_t actions;
  if (posix_spawn_file_actions_init(&actions) != 0) {
    if (attachStdinPipe) {
      ::close(stdinFds[0]);
      ::close(stdinFds[1]);
    }
    return false;
  }

  posix_spawnattr_t attr;
  if (posix_spawnattr_init(&attr) != 0) {
    posix_spawn_file_actions_destroy(&actions);
    if (attachStdinPipe) {
      ::close(stdinFds[0]);
      ::close(stdinFds[1]);
    }
    return false;
  }
  (void)posix_spawnattr_setflags(&attr, POSIX_SPAWN_CLOEXEC_DEFAULT);

  if (attachStdinPipe) {
    (void)posix_spawn_file_actions_adddup2(&actions, stdinFds[0], STDIN_FILENO);
    (void)posix_spawn_file_actions_addclose(&actions, stdinFds[0]);
    (void)posix_spawn_file_actions_addclose(&actions, stdinFds[1]);
  } else {
    (void)posix_spawn_file_actions_addopen(&actions, STDIN_FILENO, "/dev/null", O_RDONLY, 0);
  }
  (void)posix_spawn_file_actions_addopen(&actions, STDOUT_FILENO, "/dev/null", O_WRONLY, 0);
  (void)posix_spawn_file_actions_addopen(&actions, STDERR_FILENO, "/dev/null", O_WRONLY, 0);

  std::vector<std::string> argStorage;
  argStorage.reserve(1 + args.size());
  argStorage.push_back(binary);
  for (const std::string& a : args) {
    argStorage.push_back(a);
  }
  std::vector<char*> argv;
  argv.reserve(argStorage.size() + 1);
  for (std::string& s : argStorage) {
    argv.push_back(s.data());
  }
  argv.push_back(nullptr);

  pid_t pid = -1;
  const int rc = ::posix_spawn(&pid, binary.c_str(), &actions, &attr, argv.data(), environ);

  posix_spawnattr_destroy(&attr);
  posix_spawn_file_actions_destroy(&actions);

  if (attachStdinPipe) {
    ::close(stdinFds[0]);
  }
  if (rc != 0 || pid <= 0) {
    if (attachStdinPipe) {
      ::close(stdinFds[1]);
    }
    return false;
  }

  if (attachStdinPipe) {
    (void)::fcntl(stdinFds[1], F_SETFD, FD_CLOEXEC);
    (void)::fcntl(stdinFds[1], F_SETNOSIGPIPE, 1);
    const int flags = ::fcntl(stdinFds[1], F_GETFL, 0);
    if (flags >= 0) {
      (void)::fcntl(stdinFds[1], F_SETFL, flags | O_NONBLOCK);
    }
    outStdinWriteFd = stdinFds[1];
  }
  outPid = pid;
  return true;
}

}  // namespace zg::macos
