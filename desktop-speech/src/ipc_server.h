// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_IPC_SERVER_H_
#define ZG_SPEECH_IPC_SERVER_H_

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "audio_capture.h"
#include "json_util.h"
#include "online_asr.h"
#include "sherpa_engine.h"
#include "speech_text_clean.h"
#include "voice_polish.h"

namespace zg::speech {

struct IpcServerConfig {
  std::string homeDir;
  std::string pipeName;        // Empty => OS default secure per-user path
  int idleTimeoutSec = 300;    // 0 => never auto-exit on idle
};

/**
 * Cross-platform JSON-lines IPC session handler shared by Named Pipe, Unix socket, and --stdio.
 *
 * Commands: ping, status, list_devices, warmup, set_idle_timeout, prewarm, start, stop, cancel, unload, shutdown.
 * Events:   pong, status, warmup, devices, ready, state, amplitude, partial, segment_final, final, cancelled, error.
 */
class SpeechIpcSession {
 public:
  using EmitLineFn = std::function<void(const std::string &jsonLine)>;

  SpeechIpcSession(std::string homeDir, int64_t idleUnloadMs, EmitLineFn emit);
  ~SpeechIpcSession();

  SpeechIpcSession(const SpeechIpcSession &) = delete;
  SpeechIpcSession &operator=(const SpeechIpcSession &) = delete;

  /** Process one UTF-8 JSON command line. Returns false if daemon should shut down. */
  bool handleLine(const std::string &line);

  /** Called when client disconnects; releases microphone and cancels any active session. */
  void onClientDisconnected();

  /** Return true if a session is currently active or prewarming. */
  bool isBusy() const;

  /** Return steady-clock ms of the last command or active session activity. */
  int64_t lastActivityMs() const { return lastActivityMs_.load(std::memory_order_acquire); }

  /** Current idle auto-unload/auto-exit timeout in ms (0 => keep daemon & models resident). */
  int64_t idleTimeoutMs() const { return idleTimeoutMs_.load(std::memory_order_acquire); }
  void setIdleTimeoutMs(int64_t ms);

  /** Stop worker threads, release mic, and unload models. */
  void shutdown();

  /** Resolve punctuation mode with priority: msg["punctuation_mode"] -> msg["keep_punctuation"] -> settings. */
  static SpeechPunctuationMode resolvePunctuationModeFromCommand(const JsonValue &msg,
                                                                 const zg::Settings &settings);

 private:
  void emitEvent(const std::string &jsonObj);
  void emitState(int64_t sessionId, const char *state);
  void handleStatus();
  void handleWarmup(const JsonValue &msg);
  void handleSetIdleTimeout(const JsonValue &msg);
  void handlePrewarm(const JsonValue &msg);
  void handleStart(const JsonValue &msg);
  void handleStop(const JsonValue &msg);
  void handleCancel(const JsonValue &msg);
  void abortActiveSession(bool emitCancelled, int64_t targetSid);
  void finishOnlineSession(int64_t sid,
                           OnlineAsrConfig cfg,
                           VoicePolishConfig polishCfg,
                           std::string langHint,
                           SpeechPunctuationMode punctMode,
                           bool traditional,
                           bool hasTradOverride,
                           std::vector<int16_t> pcmSamples,
                           std::shared_ptr<OnlineCancelToken> cancelToken);

  SpeechSessionOptions buildOptionsFromCommand(const JsonValue &msg) const;

  const std::string homeDir_;
  std::mutex emitMutex_;
  EmitLineFn emit_;

  AudioCapture capture_;
  SherpaEngine engine_;

  std::mutex stateMutex_;
  int64_t activeSessionId_ = -1;
  int64_t sessionSeq_ = 0;
  bool activeIsOnline_ = false;
  std::string stateName_ = "idle";
  std::vector<int16_t> onlinePcm_;
  OnlineAsrConfig activeOnlineCfg_;
  VoicePolishConfig activePolishCfg_;
  std::string activeOnlineLang_ = "auto";
  SpeechPunctuationMode activePunctMode_ = SpeechPunctuationMode::Auto;
  bool activeTrad_ = false;
  bool activeHasTradOverride_ = false;
  std::shared_ptr<OnlineCancelToken> onlineCancel_;
  std::thread onlineThread_;
  std::mutex onlineJoinMutex_;

  std::atomic<int64_t> lastActivityMs_{0};
  std::atomic<int64_t> idleTimeoutMs_{0};
};

/** Default per-user secure pipe/socket name for current OS user & session. */
std::string defaultSpeechPipeName();

/** Run interactive JSON-lines IPC loop over stdin/stdout (--stdio). */
int runStdioServer(const IpcServerConfig &config);

/** Run background daemon over Windows Named Pipe or POSIX Unix domain socket (--daemon). */
int runDaemonServer(const IpcServerConfig &config);

}  // namespace zg::speech

#endif  // ZG_SPEECH_IPC_SERVER_H_
