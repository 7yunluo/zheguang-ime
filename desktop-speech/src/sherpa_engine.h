// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_SHERPA_ENGINE_H_
#define ZG_SPEECH_SHERPA_ENGINE_H_

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "core/npu_runtime.h"
#include "core/settings.h"
#include "speech_text_clean.h"
#include "voice_corrector.h"
#include "voice_polish.h"

struct SherpaOnnxOnlineRecognizer;
struct SherpaOnnxOnlineStream;
struct SherpaOnnxOfflineRecognizer;
struct SherpaOnnxVoiceActivityDetector;
struct SherpaOnnxOnlineSpeechDenoiser;

namespace zg::speech {

inline constexpr int kSherpaSampleRate = 16000;
inline constexpr int kVadWindowSamples = 512;
inline constexpr int64_t kDefaultIdleUnloadMs = 300000;  // 5 minutes

struct SpeechSessionOptions {
  std::string homeDir;
  std::string modelRootDir;
  std::string mode = "xasr_streaming";     // xasr_streaming|qwen3_asr|two_pass|xasr|sensevoice|auto|online_api
  std::string offlineMode;                 // preferred offline model for two_pass (empty = auto)
  std::string provider = "cpu";
  int threadsOverride = 0;                 // 0 = automatic
  bool denoiseEnabled = false;
  bool hotwordsEnabled = true;
  SpeechPunctuationMode punctuationMode = SpeechPunctuationMode::Auto;
  bool keepPunctuation = true;
  bool traditional = false;
  bool hasTraditionalOverride = false;
  std::string languageHint = "auto";
  VoicePolishConfig polishConfig;
  bool hasPolishConfig = false;

  bool isPolishActive() const {
    return polishConfig.enabled && polishConfig.isConfigured();
  }

  SpeechPunctuationMode effectivePunctuationMode() const {
    if (punctuationMode != SpeechPunctuationMode::Auto) return punctuationMode;
    return keepPunctuation ? SpeechPunctuationMode::Auto : SpeechPunctuationMode::Space;
  }
};

struct SpeechCallbacks {
  std::function<void(int64_t sessionId, const std::string &resolvedMode)> onReady;
  std::function<void(int64_t sessionId, const std::string &draftText, const std::string &fullText)> onPartial;
  std::function<void(int64_t sessionId, const std::string &segText, const std::string &fullText)> onSegmentFinal;
  std::function<void(int64_t sessionId, const std::string &tailText, const std::string &fullText)> onFinal;
  std::function<void(int64_t sessionId, const std::string &message)> onError;
};

struct ResolvedModelLayout {
  std::string resolvedMode;
  std::string offlineFlavor;  // "", "qwen3_asr", "xasr", "sensevoice"
  bool useOnline = false;
  bool useOffline = false;
};

/** Inspect installed model directories under modelRootDir and resolve runnable mode. */
ResolvedModelLayout resolveRunnableMode(const std::string &modelRootDir,
                                        const std::string &requestedMode,
                                        const std::string &preferredOfflineMode = "");

/** Return true if the named model directory has its required files on disk. */
bool isModelInstalled(const std::string &modelRootDir, const std::string &modeId);

/** Return sherpa-onnx C API runtime version string. */
std::string sherpaVersionString();

/** Return true if the loaded sherpa-onnx-c-api shared library exports our Plugin EP v2 patch. */
bool sherpaHasPluginEpV2();

/** Snapshot of requested vs active inference provider state for IPC status/warmup telemetry. */
struct SpeechProviderStatus {
  std::string requestedProvider = "cpu";
  std::string activeProvider = "cpu";
  std::string fallbackReason;
  std::string resolvedMode;
  std::string primaryModelPath;
  bool pluginEpSupported = false;
  bool usingPreCompiledContext = false;
};

/** Pure planner output describing how an ASR model should be loaded across CPU / Plugin EP v2. */
struct SpeechExecutionPlan {
  std::string sherpaProviderArg = "cpu";
  std::string primaryModelPath;
  std::string activeProvider = "cpu";
  std::string fallbackReason;
  bool pluginEpSupported = false;
  bool usingPreCompiledContext = false;
  bool shouldTriggerAsyncCompile = false;
  std::string asyncCompileModelPath;
  std::string asyncCompileEpId;
  std::string asyncCompileCacheDir;
  std::string asyncCompileCacheKey;
};

/** Outcome of polling a pending out-of-process NPU compilation manifest. */
enum class PendingCompilePollAction {
  kNone = 0,         // No pending compile or still compiling (Missing)
  kReloadForNpu,     // Manifest is Ready with an existing .ctx.onnx -> reload onto NPU
  kLatchedTerminal,  // Manifest reached Failed / SlowerThanCpu -> latched, stop polling
};

struct PendingCompileState {
  std::string cacheDir;
  std::string cacheKey;

  bool active() const { return !cacheDir.empty() && !cacheKey.empty(); }
  void clear() {
    cacheDir.clear();
    cacheKey.clear();
  }
};

/**
 * Poll a pending async NPU compile manifest and transition state cleanly.
 * - Missing: keeps pending state active and returns kNone.
 * - Ready (with existing contextModel file): clears pending state and returns kReloadForNpu.
 * - Failed / SlowerThanCpu (or Ready with missing contextModel): clears pending state,
 *   updates status.fallbackReason, and returns kLatchedTerminal.
 */
PendingCompilePollAction pollPendingSpeechNpuCompile(PendingCompileState &pending,
                                                     SpeechProviderStatus &status);

/**
 * Resolve execution provider & model path for a desktop-speech ASR model.
 * Guarantees:
 * - Built-in "cpu", "cuda", and "coreml" (macOS) are handled directly without Plugin EP lookup.
 * - Variable-frame offline models (supportsStaticNpuChunks == false) stay on CPU with
 *   fallbackReason = "dynamic_frames_unsupported_on_npu" when an NPU / Plugin EP is requested.
 * - Never passes raw "qnn" to an unpatched sherpa-onnx DLL (prevents _Exit(-1) crashes).
 * - Never loads DynamicQuantizeLinear INT8 or unverified dynamic models on NPU.
 * - Uses pre-compiled EPContext (.ctx.onnx) when ready; otherwise schedules isolated async compile
 *   and runs safely on CPU in the meantime.
 */
SpeechExecutionPlan planSpeechProviderExecution(
    const std::string &requestedProvider,
    const std::string &cpuModelPath,
    const std::string &npuModelPath,
    bool pluginEpSupported,
    const std::string &cpuSubmodelsCsv = "",
    const std::string &cacheDirOverride = "",
    const std::vector<zg::npu::EpPluginInfo> *pluginsOverride = nullptr,
    const std::string *driverVersionOverride = nullptr,
    bool supportsStaticNpuChunks = true);

/**
 * Look back from Silero VAD's segment start into the rolling audio history to recover
 * quiet/soft speech onsets (10 ms RMS frames, +12 dB above 10th-percentile noise floor,
 * up to 3.0 s lookback, max 0.25 s gap, +0.30 s pre-roll), clamped to earliest to avoid
 * overlapping the previous segment. Ported from MSIME local_vad_segment_start().
 */
int64_t localVadSegmentStart(const float *audio,
                             size_t count,
                             int64_t audioStart,
                             int64_t vadStart,
                             int64_t earliest);

/** Half-open sample span [begin, end) within a 16 kHz mono buffer. */
struct AudioSpan {
  int64_t begin = 0;
  int64_t end = 0;
};

/**
 * Merge Silero VAD segments of a completed utterance into maximal-context offline decode
 * spans (up to maxSpanSamples each) with onset lookback and zero overlap. Normal utterances
 * fitting within maxSpanSamples become ONE continuous clip so mid-sentence thinking pauses
 * are never chopped before refine.
 */
std::vector<AudioSpan> planOfflineDecodeSpans(const float *audio,
                                              size_t count,
                                              const std::vector<AudioSpan> &vadSegments,
                                              int64_t maxSpanSamples);

/**
 * Thread-safe single-worker wrapper around sherpa-onnx C API v1.13.8.
 * Supports X-ASR streaming, Qwen3-ASR, Two-Pass, X-ASR offline, SenseVoice,
 * DPDFNet2 / GTCRN pre-ASR denoising, Silero VAD, VoiceCorrector, and 5-minute idle model unloading.
 */
class SherpaEngine {
 public:
  explicit SherpaEngine(int64_t idleUnloadMs = kDefaultIdleUnloadMs);
  ~SherpaEngine();

  SherpaEngine(const SherpaEngine &) = delete;
  SherpaEngine &operator=(const SherpaEngine &) = delete;

  /** Preload models asynchronously on the worker thread. */
  void warmup(const SpeechSessionOptions &opts,
              std::function<void(bool ok, const std::string &modeOrErr)> done = nullptr,
              bool reuseLoaded = false);

  /** Update idle model-unload timeout (ms). 0 disables automatic idle unload (keep resident). */
  void setIdleUnloadMs(int64_t idleUnloadMs);
  int64_t idleUnloadMs() const { return idleUnloadMs_.load(std::memory_order_acquire); }

  /** Start a recognition session (serialized on the single worker thread). */
  bool startSession(int64_t sessionId,
                    const SpeechSessionOptions &opts,
                    SpeechCallbacks callbacks);

  /** Feed int16 PCM samples (16 kHz mono) to the active session. */
  void feedPcm16(int64_t sessionId, const int16_t *samples, size_t count);

  /** Finish the active session and emit final(tailText, fullText). */
  bool finishSession(int64_t sessionId);

  /** Cancel the active session and discard buffered audio. */
  void cancelSession(int64_t sessionId);

  /** Unload all sherpa-onnx models immediately. */
  void unload();

  /** Stop the background worker thread and release all models. */
  void shutdown();

  /** Return true if a session is currently active. */
  bool hasActiveSession() const { return activeSessionId_.load(std::memory_order_acquire) != -1; }

  /** Return steady clock timestamp (ms) of the last worker activity. */
  int64_t lastActivityMs() const { return lastActivityMs_.load(std::memory_order_acquire); }

  /** Return snapshot of active execution provider & fallback reason (thread-safe). */
  SpeechProviderStatus providerStatus() const;

  /**
   * Synchronous one-shot transcription for CLI `--transcribe`.
   * Returns false on model/load failure with message in outError.
   */
  bool transcribeSamples(const std::vector<float> &samples,
                         const SpeechSessionOptions &opts,
                         std::string &outText,
                         std::string &outResolvedMode,
                         std::string &outError);

 private:
  struct WorkerCmd {
    enum class Type { kWarmup, kStart, kAudio, kFinish, kCancel, kUnload };
    Type type = Type::kWarmup;
    int64_t sessionId = -1;
    SpeechSessionOptions opts;
    SpeechCallbacks callbacks;
    std::vector<float> samples;
    std::function<void(bool, const std::string &)> warmupDone;
    bool reuseLoaded = false;
  };

  struct Handles;
  std::unique_ptr<Handles> handles_;

  void ensureWorkerStarted();
  void workerLoop();
  void resetSessionStateLocked(int64_t newSid);
  void releaseAllModelsLocked();

  bool ensureLoadedLocked(const SpeechSessionOptions &opts,
                          bool reuseLoaded,
                          std::string &outResolvedMode,
                          std::string &outError);
  void refreshIdlePersonalDictsLocked(int64_t idleMs);
  void updateCombinedProviderStatusLocked(bool useOnline,
                                          bool useOffline,
                                          const std::string &requestedProvider,
                                          const std::string &resolvedMode);

  std::string postProcessText(const std::string &rawText,
                              const std::string &langTag,
                              bool isStreamingOrXasrOrQwen,
                              const SpeechSessionOptions &opts,
                              bool isFinal,
                              bool applyPunctuation = true) const;

  std::string decodeOfflineSegmentLocked(const std::vector<float> &samples,
                                         const SpeechSessionOptions &opts,
                                         bool applyPunctuation = true);
  const SherpaOnnxOnlineStream *createOnlineStreamLocked(const SpeechSessionOptions &opts) const;
  void cancelActivePolish();
  std::string applyFinalPolishIfEnabled(
      const std::string &text,
      const SpeechSessionOptions &opts,
      const std::shared_ptr<OnlineCancelToken> &cancelToken) const;

  std::mutex engineMutex_;
  VoiceCorrector corrector_;
  SpeechSessionOptions lastLoadedOpts_;
  std::string loadedRoot_;
  std::string loadedOnlineKey_;
  std::string loadedOfflineKey_;
  std::string loadedDenoiserKey_;
  std::string loadedProvider_;
  int loadedThreadsOverride_ = 0;
  float loadedVadMaxSpeechSec_ = 0.0f;
  bool loadedOnlineNativeHotwords_ = false;
  bool loadedOfflineNativeHotwords_ = false;
  std::string loadedOfflineFlavor_;
  std::string loadedResolvedMode_;
  std::string loadedCorrectorKey_;
  std::string loadedManualStamp_;
  int64_t lastDictRefreshMs_ = 0;
  bool pendingQwenHotwordsReload_ = false;
  std::string hotwordsInputStamp_;
  std::string activeHotwordsPath_;
  std::string activeQwenHotwords_;
  std::string onlineHotwordsSource_;
  std::string onlineHotwords_;
  std::string offlineHotwordsSource_;
  std::string offlineHotwords_;
  SpeechPunctuationMode loadedPunctMode_ = SpeechPunctuationMode::Auto;

  std::mutex queueMutex_;
  mutable std::condition_variable queueCv_;
  std::deque<WorkerCmd> queue_;
  std::atomic<bool> stopWorker_{false};
  std::thread workerThread_;

  std::atomic<int64_t> activeSessionId_{-1};
  std::atomic<int64_t> lastActivityMs_{0};
  std::atomic<int64_t> idleUnloadMs_{kDefaultIdleUnloadMs};

  mutable std::mutex statusMutex_;
  mutable SpeechProviderStatus providerStatus_;
  mutable SpeechProviderStatus onlineProviderStatus_;
  mutable SpeechProviderStatus offlineProviderStatus_;
  mutable PendingCompileState pendingCompile_;
  mutable std::atomic<bool> pendingNpuReloadReady_{false};

  std::mutex polishCancelMutex_;
  std::shared_ptr<OnlineCancelToken> activePolishCancel_;
};

}  // namespace zg::speech

#endif  // ZG_SPEECH_SHERPA_ENGINE_H_
