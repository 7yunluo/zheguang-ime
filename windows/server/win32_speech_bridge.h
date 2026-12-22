// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Win32 Named Pipe client & hidden process launcher for zheguang-speech.exe.
// All pipe I/O and process launches run on a dedicated background thread so the
// ZheGuangServer UI / TSF IPC thread is never stalled.

#ifndef ZG_WINDOWS_SERVER_WIN32_SPEECH_BRIDGE_H_
#define ZG_WINDOWS_SERVER_WIN32_SPEECH_BRIDGE_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <atomic>
#include <cstdint>
#include <deque>
#include <functional>
#include <mutex>
#include <string>
#include <thread>

#include "speech_bridge.h"

namespace zg::server {

class Win32SpeechBridge final : public ISpeechBridge {
 public:
  Win32SpeechBridge();
  ~Win32SpeechBridge() override;

  Win32SpeechBridge(const Win32SpeechBridge&) = delete;
  Win32SpeechBridge& operator=(const Win32SpeechBridge&) = delete;

  void setEventCallback(std::function<void(const SpeechEvent&)> cb) override;
  bool warmupModels(const SpeechStartConfig& cfg, int idleTimeoutSec) override;
  void setIdleTimeoutSec(int idleTimeoutSec) override;
  bool prewarm(uint64_t sessionId, const std::string& device) override;
  bool start(const SpeechStartConfig& cfg) override;
  void stop(uint64_t sessionId) override;
  void cancel(uint64_t sessionId) override;
  void unloadModels() override;
  void onShutdown() override;

  static std::string buildCommandJsonForTest(const SpeechStartConfig& cfg);
  static bool parseEventLineForTest(const std::string& line, SpeechEvent& out);

 private:
  struct OutboundCmd {
    std::string jsonLine;
    bool allowSpawn = true;
    uint64_t errorSessionId = 0;
  };

  void ensureWorkerStarted();
  void enqueueCommand(OutboundCmd cmd);
  void workerMain();
  bool ensureConnected(bool allowSpawn, std::string& outError);
  void closePipe();
  bool spawnDaemon(std::string& outError);
  bool writeLineOverlapped(const std::string& line, DWORD timeoutMs);
  void emitEvent(const SpeechEvent& ev);
  void processIncomingLine(const std::string& line);
  static std::wstring buildSpeechPipeName();
  static std::string findSpeechBinaryUtf8();

  std::mutex cbMutex_;
  std::function<void(const SpeechEvent&)> eventCb_;

  std::mutex queueMutex_;
  std::deque<OutboundCmd> outbound_;
  HANDLE wakeEvent_ = nullptr;
  std::atomic<bool> stopping_{false};
  std::thread worker_;
  bool workerStarted_ = false;

  HANDLE pipe_ = INVALID_HANDLE_VALUE;
  HANDLE daemonProcess_ = nullptr;
  std::wstring pipeName_;
  std::atomic<int> daemonIdleTimeoutSec_{0};
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_WIN32_SPEECH_BRIDGE_H_
