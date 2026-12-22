// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Abstract bridge between ServerEngine and the out-of-process zheguang-speech daemon.
// Allows deterministic unit testing via mock implementations without spawning processes.

#ifndef ZG_WINDOWS_SERVER_SPEECH_BRIDGE_H_
#define ZG_WINDOWS_SERVER_SPEECH_BRIDGE_H_

#include <cstdint>
#include <functional>
#include <string>

namespace zg::server {

enum class SpeechEventKind {
  Ready,
  State,
  Amplitude,
  Partial,
  SegmentFinal,
  Final,
  Cancelled,
  Error,
};

struct SpeechEvent {
  SpeechEventKind kind = SpeechEventKind::State;
  uint64_t sessionId = 0;
  std::string text;      // partial / segment_final / final remaining tail / state / error msg
  std::string fullText;  // full_text for Final
  std::string code;      // resolved_mode or error code
  float rms = 0.0f;
};

struct SpeechStartConfig {
  uint64_t sessionId = 0;
  std::string mode = "xasr_streaming";
  std::string offlineMode;
  std::string provider = "cpu";
  std::string device;
  bool denoise = false;
  std::string punctuationMode = "auto";
  bool keepPunctuation = true;
  bool traditional = false;
  bool hotwordsEnabled = true;
  std::string correctionRules;

  // Online ASR fields
  std::string onlineProvider = "openai";
  std::string onlineApiKey;
  std::string onlineUrl;
  std::string onlineModel;
  std::string onlineFormat = "multipart";
  std::string onlineJsonBody;
  std::string onlineResponsePath = "text";
  std::string onlinePrompt;
};

class ISpeechBridge {
 public:
  virtual ~ISpeechBridge() = default;

  virtual void setEventCallback(std::function<void(const SpeechEvent&)> cb) = 0;
  virtual bool warmupModels(const SpeechStartConfig& /*cfg*/, int /*idleTimeoutSec*/) {
    return false;
  }
  virtual void setIdleTimeoutSec(int /*idleTimeoutSec*/) {}
  virtual bool prewarm(uint64_t sessionId, const std::string& device) = 0;
  virtual bool start(const SpeechStartConfig& cfg) = 0;
  virtual void stop(uint64_t sessionId) = 0;
  virtual void cancel(uint64_t sessionId) = 0;
  virtual void unloadModels() = 0;
  virtual void onShutdown() = 0;
};

class NullSpeechBridge final : public ISpeechBridge {
 public:
  void setEventCallback(std::function<void(const SpeechEvent&)>) override {}
  bool prewarm(uint64_t, const std::string&) override { return false; }
  bool start(const SpeechStartConfig&) override { return false; }
  void stop(uint64_t) override {}
  void cancel(uint64_t) override {}
  void unloadModels() override {}
  void onShutdown() override {}
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_SPEECH_BRIDGE_H_
