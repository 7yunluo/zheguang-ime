// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "sherpa_engine.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <limits>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <dlfcn.h>
#endif

#include "core/han_variant.h"
#include "core/npu_runtime.h"
#include "core/paths.h"
#include "core/sentence_guess_engine.h"
#include "hotwords_loader.h"
#include "sherpa-onnx/c-api/c-api.h"
#include "speech_text_clean.h"

namespace zg::speech {
namespace {

constexpr size_t kXasrStreamingTailSamples = 19200;     // 1.2 s (matching MSIME; avoids 480ms lookahead tail swallow)
constexpr size_t kOfflineFlushTailPadSamples = 4000;    // 0.25 s tail silence pad on abrupt stop/flush
constexpr size_t kXasrMinSamples = 4000;
constexpr size_t kMinOfflineSamples = 1600;
constexpr size_t kMaxSessionAudioSamples = kSherpaSampleRate * 600;  // 10 min safety cap (~38 MB)
constexpr float kMinDigitalPeak = 0.0003f;              // ~ -70 dBFS digital-silence guard (no quiet-mic RMS block)
constexpr uint64_t kDpdfNet2ExpectedSize = 10249356ULL;
constexpr size_t kMaxQueueItems = 1024;

// Model subdirectory names matching SpeechModelCatalog.kt.
constexpr const char *kDirXasrStreaming = "xasr-streaming-zh-en-punct-int8";
constexpr const char *kDirQwen3Asr = "qwen3-asr-0.6B-int8";
constexpr const char *kDirXasr = "xasr-zh-en-punct-int8";
constexpr const char *kDirSenseVoice = "sensevoice-multilingual-int8";
constexpr const char *kDirDpdfNet2 = "denoise-dpdfnet2";

int64_t steadyNowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

bool isFile(const std::filesystem::path &p) {
  std::error_code ec;
  return std::filesystem::is_regular_file(p, ec) && std::filesystem::file_size(p, ec) > 0;
}

bool isDir(const std::filesystem::path &p) {
  std::error_code ec;
  return std::filesystem::is_directory(p, ec);
}

std::string executableDirPath() {
#ifdef _WIN32
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(nullptr, buf.data(), static_cast<DWORD>(buf.size()));
    if (n == 0) return {};
    if (n < buf.size() - 1) {
      buf.resize(n);
      break;
    }
    buf.resize(buf.size() * 2);
  }
  return zg::pathToUtf8(std::filesystem::path(buf).parent_path());
#else
  return {};
#endif
}

std::string findBaseModelFile(const std::string &modelRootDir, const char *filename) {
  namespace fs = std::filesystem;
  const fs::path root = zg::utf8Path(modelRootDir);
  if (isFile(root / "common" / filename)) return zg::pathToUtf8(root / "common" / filename);
  if (isFile(root / filename)) return zg::pathToUtf8(root / filename);
  const std::string exeDir = executableDirPath();
  if (!exeDir.empty()) {
    const fs::path p = zg::utf8Path(exeDir) / "data" / "speech" / filename;
    if (isFile(p)) return zg::pathToUtf8(p);
  }
  return {};
}

std::string fileStamp(const std::string &path) {
  if (path.empty()) return {};
  std::error_code ec;
  const auto p = zg::utf8Path(path);
  if (!std::filesystem::is_regular_file(p, ec)) return {};
  const auto sz = std::filesystem::file_size(p, ec);
  const auto mt = std::filesystem::last_write_time(p, ec).time_since_epoch().count();
  return path + ":" + std::to_string(sz) + ":" + std::to_string(mt);
}

std::string manualDictStamp(const std::string &baseHome) {
  return fileStamp(baseHome + "/data/voice_correction_rules.txt") + "|" +
         fileStamp(baseHome + "/data/userdict/user_words.txt") + "|" +
         fileStamp(zg::phrasesFilePath()) + "|" +
         fileStamp(baseHome + "/data/quick_phrases.txt");
}

std::string historyDictStamp(const std::string &baseHome) {
  return fileStamp(baseHome + "/data/userdict/learned.txt") + "|" +
         fileStamp(baseHome + "/data/userdict/learned_recent.tsv") + "|" +
         fileStamp(baseHome + "/data/userdict/word_pairs_zh.tsv") + "|" +
         fileStamp(baseHome + "/data/userdict/english_learned.tsv") + "|" +
         fileStamp(baseHome + "/data/userdict/dicts.tsv");
}

std::string normalizeProvider(const std::string &raw) {
  return zg::normalizeAcceleratorProvider(raw);
}

int recommendedThreads(const std::string &flavor, int overrideThreads) {
  if (overrideThreads > 0) return std::clamp(overrideThreads, 1, 16);
  const unsigned int hw = std::max(1u, std::thread::hardware_concurrency());
  const int half = static_cast<int>(hw / 2u);
  if (flavor == "qwen3_asr") {
    return std::clamp(half, 2, 4);
  }
  return std::clamp(half, 1, 4);
}

float computePeakAbs(const std::vector<float> &samples) {
  float peak = 0.0f;
  for (float s : samples) {
    const float a = std::fabs(s);
    if (a > peak) peak = a;
  }
  return peak;
}

std::string senseVoiceLanguage(const std::string &rawHint) {
  std::string lower = rawHint;
  for (char &c : lower) {
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  }
  if (lower.rfind("yue", 0) == 0 || lower == "zh-hk" || lower == "zh-mo") {
    return "yue";
  }
  if (lower.rfind("ja", 0) == 0) {
    return "ja";
  }
  if (lower.rfind("ko", 0) == 0) {
    return "ko";
  }
  return "auto";
}

std::string firstNonEmpty(const std::string &a, const std::string &b) {
  return !a.empty() ? a : b;
}

std::string findXasrDecoder(const std::filesystem::path &dir) {
  if (isFile(dir / "decoder-epoch-99-avg-1.int8.onnx")) {
    return zg::pathToUtf8(dir / "decoder-epoch-99-avg-1.int8.onnx");
  }
  if (isFile(dir / "decoder-epoch-99-avg-1.onnx")) {
    return zg::pathToUtf8(dir / "decoder-epoch-99-avg-1.onnx");
  }
  return {};
}

// RAII deleters for sherpa-onnx C API handles.
struct OnlineRecognizerDel {
  void operator()(const SherpaOnnxOnlineRecognizer *p) const {
    if (p) SherpaOnnxDestroyOnlineRecognizer(p);
  }
};
struct OnlineStreamDel {
  void operator()(const SherpaOnnxOnlineStream *p) const {
    if (p) SherpaOnnxDestroyOnlineStream(p);
  }
};
struct OnlineResultDel {
  void operator()(const SherpaOnnxOnlineRecognizerResult *p) const {
    if (p) SherpaOnnxDestroyOnlineRecognizerResult(p);
  }
};
struct OfflineRecognizerDel {
  void operator()(const SherpaOnnxOfflineRecognizer *p) const {
    if (p) SherpaOnnxDestroyOfflineRecognizer(p);
  }
};
struct OfflineStreamDel {
  void operator()(const SherpaOnnxOfflineStream *p) const {
    if (p) SherpaOnnxDestroyOfflineStream(p);
  }
};
struct OfflineResultDel {
  void operator()(const SherpaOnnxOfflineRecognizerResult *p) const {
    if (p) SherpaOnnxDestroyOfflineRecognizerResult(p);
  }
};
struct VadDel {
  void operator()(const SherpaOnnxVoiceActivityDetector *p) const {
    if (p) SherpaOnnxDestroyVoiceActivityDetector(p);
  }
};
struct SpeechSegmentDel {
  void operator()(const SherpaOnnxSpeechSegment *p) const {
    if (p) SherpaOnnxDestroySpeechSegment(p);
  }
};
struct OnlineDenoiserDel {
  void operator()(const SherpaOnnxOnlineSpeechDenoiser *p) const {
    if (p) SherpaOnnxDestroyOnlineSpeechDenoiser(p);
  }
};
struct DenoisedAudioDel {
  void operator()(const SherpaOnnxDenoisedAudio *p) const {
    if (p) SherpaOnnxDestroyDenoisedAudio(p);
  }
};

using OnlineRecognizerPtr = std::unique_ptr<const SherpaOnnxOnlineRecognizer, OnlineRecognizerDel>;
using OnlineStreamPtr = std::unique_ptr<const SherpaOnnxOnlineStream, OnlineStreamDel>;
using OfflineRecognizerPtr = std::unique_ptr<const SherpaOnnxOfflineRecognizer, OfflineRecognizerDel>;
using OfflineStreamPtr = std::unique_ptr<const SherpaOnnxOfflineStream, OfflineStreamDel>;
using VadPtr = std::unique_ptr<const SherpaOnnxVoiceActivityDetector, VadDel>;
using OnlineDenoiserPtr = std::unique_ptr<const SherpaOnnxOnlineSpeechDenoiser, OnlineDenoiserDel>;

std::string makeOfflineRefiner(const std::string &modelRootDir,
                               const std::string &preferredOfflineMode) {
  static const char *const kPriority[] = {"qwen3_asr", "xasr", "sensevoice"};
  if (!preferredOfflineMode.empty() && preferredOfflineMode != "auto" &&
      isModelInstalled(modelRootDir, preferredOfflineMode)) {
    return preferredOfflineMode;
  }
  for (const char *cand : kPriority) {
    if (isModelInstalled(modelRootDir, cand)) return cand;
  }
  return {};
}

}  // namespace

struct SherpaEngine::Handles {
  OnlineRecognizerPtr online;
  OfflineRecognizerPtr offline;
  VadPtr vad;
  OnlineDenoiserPtr denoiser;
};

std::string sherpaVersionString() {
  const char *v = SherpaOnnxGetVersionStr();
  return v ? std::string(v) : std::string{};
}

bool sherpaHasPluginEpV2() {
  using HasPluginFn = int32_t (*)();
#ifdef _WIN32
  HMODULE mod = GetModuleHandleW(L"sherpa-onnx-c-api.dll");
  if (!mod) return false;
  auto fn = reinterpret_cast<HasPluginFn>(GetProcAddress(mod, "SherpaOnnxHasPluginEpV2"));
  return fn != nullptr && fn() != 0;
#else
  auto fn = reinterpret_cast<HasPluginFn>(dlsym(RTLD_DEFAULT, "SherpaOnnxHasPluginEpV2"));
  return fn != nullptr && fn() != 0;
#endif
}

PendingCompilePollAction pollPendingSpeechNpuCompile(PendingCompileState &pending,
                                                     SpeechProviderStatus &status) {
  if (!pending.active()) return PendingCompilePollAction::kNone;
  const zg::npu::CacheManifest m =
      zg::npu::readCacheManifest(pending.cacheDir, pending.cacheKey);
  if (m.status == zg::npu::CacheStatus::Missing) {
    if (m.reason == "context_file_missing") {
      pending.clear();
      status.fallbackReason = "cache_failed";
      return PendingCompilePollAction::kLatchedTerminal;
    }
    return PendingCompilePollAction::kNone;
  }
  if (m.status == zg::npu::CacheStatus::Ready &&
      !m.contextModel.empty() &&
      isFile(zg::utf8Path(m.contextModel))) {
    pending.clear();
    return PendingCompilePollAction::kReloadForNpu;
  }
  pending.clear();
  if (m.status == zg::npu::CacheStatus::SlowerThanCpu) {
    status.fallbackReason = "cache_slower_than_cpu";
  } else {
    status.fallbackReason = "cache_failed";
  }
  return PendingCompilePollAction::kLatchedTerminal;
}

SpeechExecutionPlan planSpeechProviderExecution(
    const std::string &requestedProvider,
    const std::string &cpuModelPath,
    const std::string &npuModelPath,
    bool pluginEpSupported,
    const std::string &cpuSubmodelsCsv,
    const std::string &cacheDirOverride,
    const std::vector<zg::npu::EpPluginInfo> *pluginsOverride,
    const std::string *driverVersionOverride,
    bool supportsStaticNpuChunks) {
  SpeechExecutionPlan plan;
  plan.pluginEpSupported = pluginEpSupported;
  plan.primaryModelPath =
      (!cpuModelPath.empty() && isFile(zg::utf8Path(cpuModelPath))) ? cpuModelPath : npuModelPath;
  const std::string req = normalizeProvider(requestedProvider);
  if (req == "cpu") {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    return plan;
  }

  if (req == "coreml") {
#ifdef __APPLE__
    plan.activeProvider = "coreml";
    plan.sherpaProviderArg = "coreml";
    return plan;
#else
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = "ep_not_found";
    return plan;
#endif
  }

  if (req == "cuda") {
    // CUDA is a built-in sherpa-onnx provider; session.cc checks GetAvailableProviders()
    // and falls back safely to CPU if CUDA EP is unavailable.
    plan.activeProvider = "cuda";
    plan.sherpaProviderArg = "cuda";
    return plan;
  }

  // Offline variable-frame models (Qwen3-ASR, SenseVoice, offline X-ASR) feed arbitrary frame
  // lengths directly to ORT without a static-shape chunking/padding adapter, which fails on
  // static-shape NPU models. Keep them on CPU with an explicit fallback reason.
  if (!supportsStaticNpuChunks) {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = "dynamic_frames_unsupported_on_npu";
    return plan;
  }

  // Crash guard: NEVER pass raw "qnn" (or Plugin EP requests) to an unpatched sherpa-onnx DLL.
  // Stock sherpa-onnx calls _Exit(-1) when provider="qnn" without SHERPA_ONNX_ENABLE_QNN.
  if (!pluginEpSupported) {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = (req == "qnn") ? "qnn_native_unavailable" : "sherpa_no_plugin_ep";
    return plan;
  }

  const auto plugins = pluginsOverride ? *pluginsOverride : zg::npu::discoverEpPlugins();
  const auto epOpt = plugins.empty() ? std::nullopt : zg::npu::selectEpPlugin(req, plugins);
  if (!epOpt.has_value()) {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = "ep_not_found";
    return plan;
  }

  const std::string candidatePath =
      (!npuModelPath.empty() && isFile(zg::utf8Path(npuModelPath))) ? npuModelPath : cpuModelPath;
  if (candidatePath.empty() || !isFile(zg::utf8Path(candidatePath))) {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = "missing_file";
    return plan;
  }

  const zg::npu::ModelInspection insp = zg::npu::inspectOnnxModelForNpu(candidatePath);
  if (!insp.valid) {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = insp.reason.empty() ? "invalid_file" : insp.reason;
    return plan;
  }

  const std::string cacheDir =
      cacheDirOverride.empty() ? zg::npu::npuCacheDir() : cacheDirOverride;
  std::vector<std::pair<std::string, std::string>> extraOpts;
  if (!cpuSubmodelsCsv.empty()) {
    extraOpts.emplace_back("cpu_submodels", cpuSubmodelsCsv);
  }

  // Case A: Model is already an ORT EPContext (.ctx.onnx) file.
  if (insp.format == zg::npu::ModelFormat::OnnxPreCompiledContext) {
    const std::string cfgPath = zg::npu::writeSherpaPluginEpConfig(
        *epOpt, cacheDir, /*contextModelPath=*/"", /*enableContext=*/false, extraOpts);
    if (cfgPath.empty()) {
      plan.activeProvider = "cpu";
      plan.sherpaProviderArg = "cpu";
      plan.fallbackReason = "config_write_failed";
      return plan;
    }
    plan.primaryModelPath = candidatePath;
    plan.sherpaProviderArg = "plugin:" + cfgPath;
    plan.activeProvider = epOpt->id;
    plan.usingPreCompiledContext = true;
    plan.fallbackReason.clear();
    return plan;
  }

  // Case B: Incompatible graph (e.g., DynamicQuantizeLinear INT8 or unsupported dynamic shapes).
  if (!insp.npuCompatible) {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = insp.reason.empty() ? "model_dynamic_int8" : insp.reason;
    return plan;
  }

  // Case C: NPU-compatible ONNX model (static QDQ INT8 or static Float) -> check verified cache.
  const std::string driverVer = driverVersionOverride
                                    ? *driverVersionOverride
                                    : zg::npu::detectHardwareNpu().driverVersion;
  const std::string cacheKey = zg::npu::computeModelCacheKey(candidatePath, *epOpt, driverVer);
  const zg::npu::CacheManifest manifest = zg::npu::readCacheManifest(cacheDir, cacheKey);

  if (manifest.status == zg::npu::CacheStatus::Ready &&
      !manifest.contextModel.empty() &&
      isFile(zg::utf8Path(manifest.contextModel))) {
    const std::string cfgPath = zg::npu::writeSherpaPluginEpConfig(
        *epOpt, cacheDir, /*contextModelPath=*/"", /*enableContext=*/false, extraOpts);
    if (cfgPath.empty()) {
      plan.activeProvider = "cpu";
      plan.sherpaProviderArg = "cpu";
      plan.fallbackReason = "config_write_failed";
      return plan;
    }
    plan.primaryModelPath = manifest.contextModel;
    plan.sherpaProviderArg = "plugin:" + cfgPath;
    plan.activeProvider = epOpt->id;
    plan.usingPreCompiledContext = true;
    plan.fallbackReason.clear();
    return plan;
  }

  if (manifest.status == zg::npu::CacheStatus::Failed) {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = "cache_failed";
    return plan;
  }
  if (manifest.status == zg::npu::CacheStatus::SlowerThanCpu) {
    plan.activeProvider = "cpu";
    plan.sherpaProviderArg = "cpu";
    plan.fallbackReason = "cache_slower_than_cpu";
    return plan;
  }

  // Missing cache: trigger isolated out-of-process compilation and stay on CPU for now.
  plan.activeProvider = "cpu";
  plan.sherpaProviderArg = "cpu";
  plan.fallbackReason = "cache_compiling";
  plan.shouldTriggerAsyncCompile = true;
  plan.asyncCompileModelPath = candidatePath;
  plan.asyncCompileEpId = epOpt->id;
  plan.asyncCompileCacheDir = cacheDir;
  plan.asyncCompileCacheKey = cacheKey;
  return plan;
}

int64_t localVadSegmentStart(const float *audio,
                             size_t count,
                             int64_t audioStart,
                             int64_t vadStart,
                             int64_t earliest) {
  constexpr int64_t kOnsetFrame = kSherpaSampleRate / 100;       // 160 samples (10 ms)
  constexpr int64_t kOnsetLookback = kSherpaSampleRate * 3;      // 48000 samples (3.0 s)
  constexpr int64_t kOnsetGap = kSherpaSampleRate / 4;           // 4000 samples (0.25 s)
  constexpr int64_t kOnsetPreRoll = kSherpaSampleRate * 3 / 10;  // 4800 samples (0.30 s)
  constexpr float kOnsetRise = 4.0f;                             // +12 dB above noise floor
  constexpr float kOnsetFloor = 1e-5f;                           // -100 dBFS floor

  if (!audio || count == 0) return vadStart;
  const int64_t audioEnd = audioStart + static_cast<int64_t>(count);
  const int64_t lower = std::max({earliest, audioStart, vadStart - kOnsetLookback});
  if (lower >= vadStart || vadStart > audioEnd) return vadStart;

  auto frameRms = [&](int64_t at) -> float {
    double energy = 0.0;
    for (int64_t i = at; i < at + kOnsetFrame; ++i) {
      const double sample = audio[static_cast<size_t>(i - audioStart)];
      energy += sample * sample;
    }
    return static_cast<float>(std::sqrt(energy / static_cast<double>(kOnsetFrame)));
  };

  std::vector<float> levels;
  levels.reserve(count / static_cast<size_t>(kOnsetFrame));
  for (int64_t at = audioStart; at + kOnsetFrame <= audioEnd; at += kOnsetFrame) {
    levels.push_back(frameRms(at));
  }
  float noiseFloor = kOnsetFloor;
  if (!levels.empty()) {
    const auto nth = levels.begin() + static_cast<std::ptrdiff_t>(levels.size() / 10);
    std::nth_element(levels.begin(), nth, levels.end());
    noiseFloor = std::max(noiseFloor, *nth);
  }
  const float speech = noiseFloor * kOnsetRise;
  int64_t onset = vadStart;
  int64_t gap = 0;
  for (int64_t at = vadStart - kOnsetFrame; at >= lower; at -= kOnsetFrame) {
    if (frameRms(at) > speech) {
      onset = at;
      gap = 0;
    } else if ((gap += kOnsetFrame) > kOnsetGap) {
      break;
    }
  }
  return std::max(lower, onset - kOnsetPreRoll);
}

namespace {

/**
 * Find the midpoint of the lowest-energy 100 ms RMS window inside [searchBegin, searchEnd]
 * so long utterances exceeding maxSpanSamples split cleanly at breath/clause valleys
 * instead of hard-chopping mid-syllable.
 */
int64_t findMinEnergyValley(const float *audio,
                            size_t count,
                            int64_t searchBegin,
                            int64_t searchEnd) {
  constexpr int64_t kWin = kSherpaSampleRate / 10;  // 1600 samples (100 ms)
  constexpr int64_t kHop = kSherpaSampleRate / 50;  // 320 samples (20 ms)
  const int64_t total = static_cast<int64_t>(count);
  const int64_t lo = std::clamp<int64_t>(searchBegin, 0, total);
  const int64_t hi = std::clamp<int64_t>(searchEnd, lo, total);
  if (hi - lo <= kWin) return hi;

  double bestEnergy = std::numeric_limits<double>::infinity();
  int64_t bestMid = hi;
  for (int64_t pos = lo; pos + kWin <= hi; pos += kHop) {
    double energy = 0.0;
    for (int64_t i = pos; i < pos + kWin; ++i) {
      const double s = audio[static_cast<size_t>(i)];
      energy += s * s;
    }
    if (energy < bestEnergy) {
      bestEnergy = energy;
      bestMid = pos + kWin / 2;
    }
  }
  return bestMid;
}

void appendSplitByValley(const float *audio,
                         size_t count,
                         int64_t begin,
                         int64_t end,
                         int64_t maxSpanSamples,
                         std::vector<AudioSpan> &out) {
  if (end <= begin) return;
  if (maxSpanSamples <= 0 || (end - begin) <= maxSpanSamples) {
    out.push_back(AudioSpan{begin, end});
    return;
  }
  constexpr int64_t kValleyWindow = kSherpaSampleRate * 4;  // trailing 4.0 s
  int64_t cur = begin;
  while (end - cur > maxSpanSamples) {
    const int64_t limit = cur + maxSpanSamples;
    const int64_t minAdvance = cur + std::max<int64_t>(kSherpaSampleRate, maxSpanSamples / 2);
    const int64_t searchLo = std::max(minAdvance, limit - kValleyWindow);
    int64_t splitAt = findMinEnergyValley(audio, count, searchLo, limit);
    if (splitAt <= cur || splitAt > limit) splitAt = limit;
    out.push_back(AudioSpan{cur, splitAt});
    cur = splitAt;
  }
  if (end > cur) {
    out.push_back(AudioSpan{cur, end});
  }
}

}  // namespace

std::vector<AudioSpan> planOfflineDecodeSpans(const float *audio,
                                              size_t count,
                                              const std::vector<AudioSpan> &vadSegments,
                                              int64_t maxSpanSamples) {
  std::vector<AudioSpan> merged;
  if (!audio || count == 0 || vadSegments.empty()) return merged;

  const int64_t totalSamples = static_cast<int64_t>(count);

  // Coalesce contiguous/near-contiguous VAD segments (gap <= 100 ms) caused by Silero VAD's
  // max_speech_duration hard-chop so long continuous speech splits at a real pause valley.
  constexpr int64_t kContiguousGap = kSherpaSampleRate / 10;  // 100 ms
  std::vector<AudioSpan> blocks;
  blocks.reserve(vadSegments.size());
  for (const auto &raw : vadSegments) {
    const int64_t segStart = std::clamp<int64_t>(raw.begin, 0, totalSamples);
    const int64_t segEnd = std::clamp<int64_t>(raw.end, segStart, totalSamples);
    if (segEnd <= segStart) continue;
    if (!blocks.empty() && segStart - blocks.back().end <= kContiguousGap) {
      blocks.back().end = std::max(blocks.back().end, segEnd);
    } else {
      blocks.push_back(AudioSpan{segStart, segEnd});
    }
  }

  int64_t prevSpanEnd = 0;
  for (const auto &blk : blocks) {
    if (!merged.empty() &&
        (maxSpanSamples <= 0 || (blk.end - merged.back().begin) <= maxSpanSamples)) {
      // Adjacent segment fits inside the offline model's context budget: keep one continuous clip.
      merged.back().end = blk.end;
      prevSpanEnd = blk.end;
      continue;
    }

    const int64_t onsetBegin =
        localVadSegmentStart(audio, count, 0, blk.begin, prevSpanEnd);
    appendSplitByValley(audio, count, onsetBegin, blk.end, maxSpanSamples, merged);
    prevSpanEnd = blk.end;
  }
  return merged;
}

bool isModelInstalled(const std::string &modelRootDir, const std::string &modeId) {
  namespace fs = std::filesystem;
  const fs::path root = zg::utf8Path(modelRootDir);
  if (modeId == "xasr_streaming") {
    const fs::path d = root / kDirXasrStreaming;
    return (isFile(d / "encoder.int8.onnx") || isFile(d / "encoder.npu.qdq.onnx")) &&
           isFile(d / "decoder.onnx") &&
           isFile(d / "joiner.int8.onnx") && isFile(d / "tokens.txt");
  }
  if (modeId == "qwen3_asr") {
    const fs::path d = root / kDirQwen3Asr;
    return (isFile(d / "conv_frontend.onnx") || isFile(d / "conv_frontend.npu.qdq.onnx")) &&
           (isFile(d / "encoder.int8.onnx") || isFile(d / "encoder.npu.qdq.onnx")) &&
           (isFile(d / "decoder.int8.onnx") || isFile(d / "decoder.npu.qdq.onnx")) &&
           isDir(d / "tokenizer");
  }
  if (modeId == "xasr") {
    const fs::path d = root / kDirXasr;
    return (isFile(d / "encoder-epoch-99-avg-1.int8.onnx") ||
            isFile(d / "encoder-epoch-99-avg-1.npu.qdq.onnx") ||
            isFile(d / "encoder.npu.qdq.onnx")) &&
           !findXasrDecoder(d).empty() &&
           isFile(d / "joiner-epoch-99-avg-1.int8.onnx") && isFile(d / "tokens.txt");
  }
  if (modeId == "sensevoice") {
    const fs::path d = root / kDirSenseVoice;
    return (isFile(d / "model.int8.onnx") || isFile(d / "model.npu.qdq.onnx")) &&
           isFile(d / "tokens.txt");
  }
  return false;
}

ResolvedModelLayout resolveRunnableMode(const std::string &modelRootDir,
                                        const std::string &requestedMode,
                                        const std::string &preferredOfflineMode) {
  ResolvedModelLayout out;
  const bool hasStreaming = isModelInstalled(modelRootDir, "xasr_streaming");
  const std::string offlineCand = makeOfflineRefiner(modelRootDir, preferredOfflineMode);

  if (requestedMode == "online_api") {
    out.resolvedMode = "online_api";
    return out;
  }

  if (requestedMode == "two_pass") {
    if (hasStreaming && !offlineCand.empty()) {
      out.resolvedMode = "two_pass";
      out.useOnline = true;
      out.useOffline = true;
      out.offlineFlavor = offlineCand;
      return out;
    }
    if (hasStreaming) {
      out.resolvedMode = "xasr_streaming";
      out.useOnline = true;
      return out;
    }
    if (!offlineCand.empty()) {
      out.resolvedMode = offlineCand;
      out.useOffline = true;
      out.offlineFlavor = offlineCand;
      return out;
    }
    return out;
  }

  if (requestedMode == "auto") {
    if (hasStreaming && !offlineCand.empty()) {
      out.resolvedMode = "two_pass";
      out.useOnline = true;
      out.useOffline = true;
      out.offlineFlavor = offlineCand;
      return out;
    }
    if (!offlineCand.empty()) {
      out.resolvedMode = offlineCand;
      out.useOffline = true;
      out.offlineFlavor = offlineCand;
      return out;
    }
    if (hasStreaming) {
      out.resolvedMode = "xasr_streaming";
      out.useOnline = true;
      return out;
    }
    return out;
  }

  if (isModelInstalled(modelRootDir, requestedMode)) {
    out.resolvedMode = requestedMode;
    if (requestedMode == "xasr_streaming") {
      out.useOnline = true;
    } else {
      out.useOffline = true;
      out.offlineFlavor = requestedMode;
    }
    return out;
  }

  // Fallback priority order when requested model isn't installed.
  static const char *const kFallbackOrder[] = {
      "xasr_streaming", "qwen3_asr", "xasr", "sensevoice"};
  for (const char *cand : kFallbackOrder) {
    if (isModelInstalled(modelRootDir, cand)) {
      out.resolvedMode = cand;
      if (std::string(cand) == "xasr_streaming") {
        out.useOnline = true;
      } else {
        out.useOffline = true;
        out.offlineFlavor = cand;
      }
      return out;
    }
  }
  return out;
}

SherpaEngine::SherpaEngine(int64_t idleUnloadMs)
    : handles_(std::make_unique<Handles>()),
      idleUnloadMs_(idleUnloadMs) {
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
  providerStatus_.pluginEpSupported = sherpaHasPluginEpV2();
}

SpeechProviderStatus SherpaEngine::providerStatus() const {
  PendingCompileState pendingCopy;
  SpeechProviderStatus st;
  {
    std::lock_guard<std::mutex> lock(statusMutex_);
    st = providerStatus_;
    pendingCopy = pendingCompile_;
  }
  if (pendingCopy.active()) {
    SpeechProviderStatus polled = st;
    PendingCompileState nextPending = pendingCopy;
    const auto action = pollPendingSpeechNpuCompile(nextPending, polled);
    if (action == PendingCompilePollAction::kReloadForNpu) {
      bool wakeWorker = false;
      {
        std::lock_guard<std::mutex> lock(statusMutex_);
        if (pendingCompile_.cacheDir == pendingCopy.cacheDir &&
            pendingCompile_.cacheKey == pendingCopy.cacheKey) {
          pendingCompile_.clear();
          pendingNpuReloadReady_.store(true, std::memory_order_release);
          wakeWorker = true;
        }
        st = providerStatus_;
      }
      if (wakeWorker) {
        queueCv_.notify_one();
      }
    } else if (action == PendingCompilePollAction::kLatchedTerminal) {
      std::lock_guard<std::mutex> lock(statusMutex_);
      if (pendingCompile_.cacheDir == pendingCopy.cacheDir &&
          pendingCompile_.cacheKey == pendingCopy.cacheKey) {
        pendingCompile_.clear();
        pendingNpuReloadReady_.store(false, std::memory_order_release);
        if (onlineProviderStatus_.fallbackReason == "cache_compiling") {
          onlineProviderStatus_.fallbackReason = polled.fallbackReason;
        }
        if (providerStatus_.fallbackReason == "cache_compiling") {
          providerStatus_.fallbackReason = polled.fallbackReason;
        }
      }
      st = providerStatus_;
    }
  }
  return st;
}

SherpaEngine::~SherpaEngine() {
  shutdown();
}

void SherpaEngine::ensureWorkerStarted() {
  if (workerThread_.joinable()) return;
  stopWorker_.store(false, std::memory_order_release);
  workerThread_ = std::thread(&SherpaEngine::workerLoop, this);
}

void SherpaEngine::warmup(const SpeechSessionOptions &opts,
                          std::function<void(bool ok, const std::string &modeOrErr)> done,
                          bool reuseLoaded) {
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
  std::lock_guard<std::mutex> lock(queueMutex_);
  ensureWorkerStarted();
  WorkerCmd cmd;
  cmd.type = WorkerCmd::Type::kWarmup;
  cmd.opts = opts;
  cmd.warmupDone = std::move(done);
  cmd.reuseLoaded = reuseLoaded;
  if (queue_.size() >= kMaxQueueItems) queue_.pop_front();
  queue_.push_back(std::move(cmd));
  queueCv_.notify_one();
}

void SherpaEngine::setIdleUnloadMs(int64_t idleUnloadMs) {
  idleUnloadMs_.store(idleUnloadMs > 0 ? idleUnloadMs : 0, std::memory_order_release);
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
  queueCv_.notify_one();
}

bool SherpaEngine::startSession(int64_t sessionId,
                                const SpeechSessionOptions &opts,
                                SpeechCallbacks callbacks) {
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
  std::lock_guard<std::mutex> lock(queueMutex_);
  ensureWorkerStarted();
  // Drop stale audio/commands when a new session begins.
  queue_.clear();
  activeSessionId_.store(sessionId, std::memory_order_release);
  WorkerCmd cmd;
  cmd.type = WorkerCmd::Type::kStart;
  cmd.sessionId = sessionId;
  cmd.opts = opts;
  cmd.callbacks = std::move(callbacks);
  queue_.push_back(std::move(cmd));
  queueCv_.notify_one();
  return true;
}

void SherpaEngine::feedPcm16(int64_t sessionId, const int16_t *samples, size_t count) {
  if (!samples || count == 0) return;
  if (activeSessionId_.load(std::memory_order_acquire) != sessionId) return;
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);

  std::vector<float> floats(count);
  for (size_t i = 0; i < count; ++i) {
    floats[i] = static_cast<float>(samples[i]) / 32768.0f;
  }

  std::lock_guard<std::mutex> lock(queueMutex_);
  if (activeSessionId_.load(std::memory_order_acquire) != sessionId) return;
  if (queue_.size() >= kMaxQueueItems) {
    queue_.pop_front();
  }
  WorkerCmd cmd;
  cmd.type = WorkerCmd::Type::kAudio;
  cmd.sessionId = sessionId;
  cmd.samples = std::move(floats);
  queue_.push_back(std::move(cmd));
  queueCv_.notify_one();
}

bool SherpaEngine::finishSession(int64_t sessionId) {
  if (activeSessionId_.load(std::memory_order_acquire) != sessionId) return false;
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
  std::lock_guard<std::mutex> lock(queueMutex_);
  if (activeSessionId_.load(std::memory_order_acquire) != sessionId) return false;
  WorkerCmd cmd;
  cmd.type = WorkerCmd::Type::kFinish;
  cmd.sessionId = sessionId;
  queue_.push_back(std::move(cmd));
  queueCv_.notify_one();
  return true;
}

void SherpaEngine::cancelActivePolish() {
  std::shared_ptr<OnlineCancelToken> tok;
  {
    std::lock_guard<std::mutex> lock(polishCancelMutex_);
    tok = activePolishCancel_;
  }
  if (tok) tok->cancel();
}

void SherpaEngine::cancelSession(int64_t sessionId) {
  if (activeSessionId_.load(std::memory_order_acquire) == sessionId) {
    activeSessionId_.store(-1, std::memory_order_release);
  }
  cancelActivePolish();
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
  std::lock_guard<std::mutex> lock(queueMutex_);
  queue_.clear();
  WorkerCmd cmd;
  cmd.type = WorkerCmd::Type::kCancel;
  cmd.sessionId = sessionId;
  queue_.push_back(std::move(cmd));
  queueCv_.notify_one();
}

void SherpaEngine::unload() {
  activeSessionId_.store(-1, std::memory_order_release);
  cancelActivePolish();
  {
    std::lock_guard<std::mutex> lock(queueMutex_);
    queue_.clear();
    if (workerThread_.joinable()) {
      WorkerCmd cmd;
      cmd.type = WorkerCmd::Type::kUnload;
      queue_.push_back(std::move(cmd));
      queueCv_.notify_one();
      return;
    }
  }
  std::lock_guard<std::mutex> lock(engineMutex_);
  releaseAllModelsLocked();
}

void SherpaEngine::shutdown() {
  activeSessionId_.store(-1, std::memory_order_release);
  cancelActivePolish();
  {
    std::lock_guard<std::mutex> lock(queueMutex_);
    stopWorker_.store(true, std::memory_order_release);
    queue_.clear();
    queueCv_.notify_all();
  }
  if (workerThread_.joinable()) {
    workerThread_.join();
  }
  std::lock_guard<std::mutex> lock(engineMutex_);
  releaseAllModelsLocked();
}

void SherpaEngine::releaseAllModelsLocked() {
  handles_->online.reset();
  handles_->offline.reset();
  handles_->denoiser.reset();
  handles_->vad.reset();
  zg::OnnxSentenceGuessRunner::unloadBundledReranker();
  loadedRoot_.clear();
  loadedOnlineKey_.clear();
  loadedOfflineKey_.clear();
  loadedDenoiserKey_.clear();
  loadedProvider_.clear();
  loadedThreadsOverride_ = 0;
  loadedVadMaxSpeechSec_ = 0.0f;
  loadedOnlineNativeHotwords_ = false;
  loadedOfflineNativeHotwords_ = false;
  loadedOfflineFlavor_.clear();
  loadedResolvedMode_.clear();
  loadedCorrectorKey_.clear();
  loadedManualStamp_.clear();
  lastDictRefreshMs_ = 0;
  pendingQwenHotwordsReload_ = false;
  hotwordsInputStamp_.clear();
  activeHotwordsPath_.clear();
  activeQwenHotwords_.clear();
  onlineHotwordsSource_.clear();
  onlineHotwords_.clear();
  offlineHotwordsSource_.clear();
  offlineHotwords_.clear();
  {
    std::lock_guard<std::mutex> lock(statusMutex_);
    providerStatus_ = SpeechProviderStatus{};
    providerStatus_.pluginEpSupported = sherpaHasPluginEpV2();
    onlineProviderStatus_ = SpeechProviderStatus{};
    offlineProviderStatus_ = SpeechProviderStatus{};
    pendingCompile_.clear();
    pendingNpuReloadReady_.store(false, std::memory_order_release);
  }
}

void SherpaEngine::resetSessionStateLocked(int64_t /*newSid*/) {
  if (handles_->denoiser) SherpaOnnxOnlineSpeechDenoiserReset(handles_->denoiser.get());
  if (handles_->vad) SherpaOnnxVoiceActivityDetectorReset(handles_->vad.get());
}

namespace {

OnlineRecognizerPtr createStreamingXasrWithFallback(const std::filesystem::path &dir,
                                                    bool enableEndpoint,
                                                    bool enableHotwords,
                                                    const std::string &provider,
                                                    int threads,
                                                    bool &outNativeHotwords,
                                                    SpeechProviderStatus &outStatus,
                                                    PendingCompileState &outPending) {
  outNativeHotwords = false;
  outPending.clear();
  const std::string cpuEncoder = zg::pathToUtf8(dir / "encoder.int8.onnx");
  const std::string npuEncoder = zg::pathToUtf8(dir / "encoder.npu.qdq.onnx");
  const std::string decoder = zg::pathToUtf8(dir / "decoder.onnx");
  const std::string joiner = zg::pathToUtf8(dir / "joiner.int8.onnx");
  const std::string tokens = zg::pathToUtf8(dir / "tokens.txt");
  const bool usesSp = tokensUseSentencePiece(tokens);
  const bool spacedCjk = cjkSpelledAsWords(tokens);
  const std::string bpeVocab =
      (usesSp || spacedCjk) ? prepareBpeVocab(tokens, zg::pathToUtf8(dir)) : std::string{};
  const std::string modelingUnit = spacedCjk ? "bpe" : (!bpeVocab.empty() ? "bpe" : "cjkchar");
  const bool canUseNativeHw = enableHotwords && (!spacedCjk || !bpeVocab.empty());

  const SpeechExecutionPlan plan = planSpeechProviderExecution(
      provider, cpuEncoder, npuEncoder, sherpaHasPluginEpV2(), "decoder,joiner",
      /*cacheDirOverride=*/"", /*pluginsOverride=*/nullptr, /*driverVersionOverride=*/nullptr,
      /*supportsStaticNpuChunks=*/true);
  outStatus.requestedProvider = provider;
  outStatus.activeProvider = plan.activeProvider;
  outStatus.fallbackReason = plan.fallbackReason;
  outStatus.primaryModelPath = plan.primaryModelPath;
  outStatus.pluginEpSupported = plan.pluginEpSupported;
  outStatus.usingPreCompiledContext = plan.usingPreCompiledContext;
  if (plan.shouldTriggerAsyncCompile) {
    if (zg::npu::launchAsyncCompileWorker(
            plan.asyncCompileModelPath, plan.asyncCompileEpId, plan.asyncCompileCacheDir)) {
      outPending.cacheDir = plan.asyncCompileCacheDir;
      outPending.cacheKey = plan.asyncCompileCacheKey;
    } else {
      outStatus.fallbackReason = "compile_spawn_failed";
    }
  }

  auto tryCreate = [&](const std::string &encPath, const std::string &prov,
                       bool withHotwords) -> OnlineRecognizerPtr {
    if (encPath.empty() || !isFile(zg::utf8Path(encPath))) return nullptr;
    SherpaOnnxOnlineRecognizerConfig cfg{};
    cfg.feat_config.sample_rate = kSherpaSampleRate;
    cfg.feat_config.feature_dim = 80;
    cfg.model_config.transducer.encoder = encPath.c_str();
    cfg.model_config.transducer.decoder = decoder.c_str();
    cfg.model_config.transducer.joiner = joiner.c_str();
    cfg.model_config.tokens = tokens.c_str();
    cfg.model_config.num_threads = threads;
    cfg.model_config.provider = prov.c_str();
    cfg.model_config.model_type = "zipformer2";
    cfg.enable_endpoint = enableEndpoint ? 1 : 0;
    cfg.rule1_min_trailing_silence = 2.4f;
    cfg.rule2_min_trailing_silence = 1.0f;
    cfg.rule3_min_utterance_length = 20.0f;

    if (withHotwords) {
      cfg.model_config.modeling_unit = modelingUnit.c_str();
      if (!bpeVocab.empty()) cfg.model_config.bpe_vocab = bpeVocab.c_str();
      cfg.decoding_method = "modified_beam_search";
      cfg.max_active_paths = 4;
      cfg.hotwords_score = 1.5f;
    } else {
      cfg.decoding_method = "greedy_search";
    }
    return OnlineRecognizerPtr(SherpaOnnxCreateOnlineRecognizer(&cfg));
  };

  auto attemptProvider = [&](const std::string &encPath,
                             const std::string &prov) -> OnlineRecognizerPtr {
    if (canUseNativeHw) {
      if (auto r = tryCreate(encPath, prov, true)) {
        outNativeHotwords = true;
        return r;
      }
      std::fprintf(stderr,
                   "[zg-speech] X-ASR streaming modified_beam_search failed (provider=%s), retrying greedy_search\n",
                   prov.c_str());
    }
    outNativeHotwords = false;
    return tryCreate(encPath, prov, false);
  };

  if (auto r = attemptProvider(plan.primaryModelPath, plan.sherpaProviderArg)) return r;
  if (plan.sherpaProviderArg != "cpu" || plan.primaryModelPath != cpuEncoder) {
    std::fprintf(stderr, "[zg-speech] X-ASR streaming provider=%s failed, falling back to cpu\n",
                 plan.activeProvider.c_str());
    outStatus.activeProvider = "cpu";
    outStatus.fallbackReason = "session_create_failed";
    outStatus.primaryModelPath = isFile(zg::utf8Path(cpuEncoder)) ? cpuEncoder : npuEncoder;
    outStatus.usingPreCompiledContext = false;
    outPending.clear();
    return attemptProvider(outStatus.primaryModelPath, "cpu");
  }
  return nullptr;
}

OfflineRecognizerPtr createOfflineXasrWithFallback(const std::filesystem::path &dir,
                                                   const std::string &provider,
                                                   int threads,
                                                   bool &outNativeHotwords,
                                                   SpeechProviderStatus &outStatus) {
  outNativeHotwords = false;
  const std::string cpuEncoder = zg::pathToUtf8(dir / "encoder-epoch-99-avg-1.int8.onnx");
  const std::string npuEncoder =
      isFile(dir / "encoder-epoch-99-avg-1.npu.qdq.onnx")
          ? zg::pathToUtf8(dir / "encoder-epoch-99-avg-1.npu.qdq.onnx")
          : zg::pathToUtf8(dir / "encoder.npu.qdq.onnx");
  const std::string decoder = findXasrDecoder(dir);
  const std::string joiner = zg::pathToUtf8(dir / "joiner-epoch-99-avg-1.int8.onnx");
  const std::string tokens = zg::pathToUtf8(dir / "tokens.txt");
  const bool usesSp = tokensUseSentencePiece(tokens);
  const bool spacedCjk = cjkSpelledAsWords(tokens);
  const std::string bpeVocab =
      (usesSp || spacedCjk) ? prepareBpeVocab(tokens, zg::pathToUtf8(dir)) : std::string{};
  const std::string modelingUnit = spacedCjk ? "bpe" : (!bpeVocab.empty() ? "bpe" : "cjkchar");
  const bool canUseNativeHw = (!spacedCjk || !bpeVocab.empty());

  const SpeechExecutionPlan plan = planSpeechProviderExecution(
      provider, cpuEncoder, npuEncoder, sherpaHasPluginEpV2(), "",
      /*cacheDirOverride=*/"", /*pluginsOverride=*/nullptr, /*driverVersionOverride=*/nullptr,
      /*supportsStaticNpuChunks=*/false);
  outStatus.requestedProvider = provider;
  outStatus.activeProvider = plan.activeProvider;
  outStatus.fallbackReason = plan.fallbackReason;
  outStatus.primaryModelPath = plan.primaryModelPath;
  outStatus.pluginEpSupported = plan.pluginEpSupported;
  outStatus.usingPreCompiledContext = plan.usingPreCompiledContext;

  auto tryCreate = [&](const std::string &encPath, const std::string &prov,
                       bool withBpe, bool beam) -> OfflineRecognizerPtr {
    if (encPath.empty() || !isFile(zg::utf8Path(encPath))) return nullptr;
    SherpaOnnxOfflineRecognizerConfig cfg{};
    cfg.feat_config.sample_rate = kSherpaSampleRate;
    cfg.feat_config.feature_dim = 80;
    cfg.model_config.transducer.encoder = encPath.c_str();
    cfg.model_config.transducer.decoder = decoder.c_str();
    cfg.model_config.transducer.joiner = joiner.c_str();
    cfg.model_config.tokens = tokens.c_str();
    cfg.model_config.num_threads = threads;
    cfg.model_config.provider = prov.c_str();
    cfg.model_config.model_type = "transducer";

    if (withBpe) {
      cfg.model_config.modeling_unit = modelingUnit.c_str();
      if (!bpeVocab.empty()) cfg.model_config.bpe_vocab = bpeVocab.c_str();
    }
    if (beam) {
      // Offline encoder runs once per segment; wide beam (16) improves accuracy at negligible cost.
      cfg.decoding_method = "modified_beam_search";
      cfg.max_active_paths = 16;
      cfg.hotwords_score = 1.5f;
    } else {
      cfg.decoding_method = "greedy_search";
    }
    return OfflineRecognizerPtr(SherpaOnnxCreateOfflineRecognizer(&cfg));
  };

  auto attemptProvider = [&](const std::string &encPath,
                             const std::string &prov) -> OfflineRecognizerPtr {
    if (canUseNativeHw) {
      if (auto r = tryCreate(encPath, prov, true, true)) {
        outNativeHotwords = true;
        return r;
      }
      std::fprintf(stderr,
                   "[zg-speech] X-ASR offline bpe beam failed (provider=%s), retrying beam without bpe\n",
                   prov.c_str());
    }
    outNativeHotwords = false;
    if (auto r = tryCreate(encPath, prov, false, true)) return r;
    return tryCreate(encPath, prov, false, false);
  };

  if (auto r = attemptProvider(plan.primaryModelPath, plan.sherpaProviderArg)) return r;
  if (plan.sherpaProviderArg != "cpu" || plan.primaryModelPath != cpuEncoder) {
    std::fprintf(stderr, "[zg-speech] X-ASR offline provider=%s failed, falling back to cpu\n",
                 plan.activeProvider.c_str());
    outStatus.activeProvider = "cpu";
    outStatus.fallbackReason = "session_create_failed";
    outStatus.primaryModelPath = isFile(zg::utf8Path(cpuEncoder)) ? cpuEncoder : npuEncoder;
    outStatus.usingPreCompiledContext = false;
    return attemptProvider(outStatus.primaryModelPath, "cpu");
  }
  return nullptr;
}

OfflineRecognizerPtr createQwen3WithFallback(const std::filesystem::path &dir,
                                             const std::string &hotwordsCsv,
                                             const std::string &provider,
                                             int threads,
                                             SpeechProviderStatus &outStatus) {
  const std::string cpuConv = zg::pathToUtf8(dir / "conv_frontend.onnx");
  const std::string npuConv = zg::pathToUtf8(dir / "conv_frontend.npu.qdq.onnx");
  const std::string cpuEnc = zg::pathToUtf8(dir / "encoder.int8.onnx");
  const std::string npuEnc = zg::pathToUtf8(dir / "encoder.npu.qdq.onnx");
  const std::string cpuDec = zg::pathToUtf8(dir / "decoder.int8.onnx");
  const std::string npuDec = zg::pathToUtf8(dir / "decoder.npu.qdq.onnx");
  const std::string tok = zg::pathToUtf8(dir / "tokenizer");

  const bool hasPlugin = sherpaHasPluginEpV2();
  const SpeechExecutionPlan plan = planSpeechProviderExecution(
      provider, cpuEnc, npuEnc, hasPlugin, "",
      /*cacheDirOverride=*/"", /*pluginsOverride=*/nullptr, /*driverVersionOverride=*/nullptr,
      /*supportsStaticNpuChunks=*/false);

  const std::string effConv = isFile(zg::utf8Path(cpuConv)) ? cpuConv : npuConv;
  const std::string effEnc = plan.primaryModelPath;
  const std::string effDec = isFile(zg::utf8Path(cpuDec)) ? cpuDec : npuDec;
  const std::string effProv = plan.sherpaProviderArg;
  outStatus.requestedProvider = provider;
  outStatus.pluginEpSupported = hasPlugin;
  outStatus.activeProvider = plan.activeProvider;
  outStatus.fallbackReason = plan.fallbackReason;
  outStatus.primaryModelPath = effEnc;
  outStatus.usingPreCompiledContext = plan.usingPreCompiledContext;

  auto tryCreate = [&](const std::string &convPath, const std::string &encPath,
                       const std::string &decPath, const std::string &prov) -> OfflineRecognizerPtr {
    if (convPath.empty() || encPath.empty() || decPath.empty()) return nullptr;
    SherpaOnnxOfflineRecognizerConfig cfg{};
    cfg.feat_config.sample_rate = kSherpaSampleRate;
    cfg.feat_config.feature_dim = 80;
    cfg.model_config.qwen3_asr.conv_frontend = convPath.c_str();
    cfg.model_config.qwen3_asr.encoder = encPath.c_str();
    cfg.model_config.qwen3_asr.decoder = decPath.c_str();
    cfg.model_config.qwen3_asr.tokenizer = tok.c_str();
    cfg.model_config.qwen3_asr.max_total_len = 512;
    cfg.model_config.qwen3_asr.max_new_tokens = 256;
    cfg.model_config.qwen3_asr.temperature = 0.0f;
    cfg.model_config.qwen3_asr.top_p = 1.0f;
    cfg.model_config.qwen3_asr.seed = 0;
    if (!hotwordsCsv.empty()) {
      cfg.model_config.qwen3_asr.hotwords = hotwordsCsv.c_str();
    }
    cfg.model_config.num_threads = threads;
    cfg.model_config.provider = prov.c_str();
    cfg.decoding_method = "greedy_search";
    return OfflineRecognizerPtr(SherpaOnnxCreateOfflineRecognizer(&cfg));
  };

  if (auto r = tryCreate(effConv, effEnc, effDec, effProv)) return r;
  if (effProv != "cpu") {
    std::fprintf(stderr, "[zg-speech] Qwen3-ASR provider=%s failed, falling back to cpu\n",
                 outStatus.activeProvider.c_str());
    outStatus.activeProvider = "cpu";
    outStatus.fallbackReason = "session_create_failed";
    outStatus.primaryModelPath = isFile(zg::utf8Path(cpuEnc)) ? cpuEnc : npuEnc;
    outStatus.usingPreCompiledContext = false;
    return tryCreate(isFile(zg::utf8Path(cpuConv)) ? cpuConv : npuConv,
                     outStatus.primaryModelPath,
                     isFile(zg::utf8Path(cpuDec)) ? cpuDec : npuDec, "cpu");
  }
  return nullptr;
}

OfflineRecognizerPtr createSenseVoiceWithFallback(const std::filesystem::path &dir,
                                                  const std::string &language,
                                                  const std::string &provider,
                                                  int threads,
                                                  SpeechProviderStatus &outStatus) {
  const std::string cpuModel = zg::pathToUtf8(dir / "model.int8.onnx");
  const std::string npuModel = zg::pathToUtf8(dir / "model.npu.qdq.onnx");
  const std::string tokens = zg::pathToUtf8(dir / "tokens.txt");
  const std::string lang = language.empty() ? std::string("auto") : language;

  const SpeechExecutionPlan plan = planSpeechProviderExecution(
      provider, cpuModel, npuModel, sherpaHasPluginEpV2(), "",
      /*cacheDirOverride=*/"", /*pluginsOverride=*/nullptr, /*driverVersionOverride=*/nullptr,
      /*supportsStaticNpuChunks=*/false);
  outStatus.requestedProvider = provider;
  outStatus.activeProvider = plan.activeProvider;
  outStatus.fallbackReason = plan.fallbackReason;
  outStatus.primaryModelPath = plan.primaryModelPath;
  outStatus.pluginEpSupported = plan.pluginEpSupported;
  outStatus.usingPreCompiledContext = plan.usingPreCompiledContext;

  auto tryCreate = [&](const std::string &modelPath,
                       const std::string &prov) -> OfflineRecognizerPtr {
    if (modelPath.empty() || !isFile(zg::utf8Path(modelPath))) return nullptr;
    SherpaOnnxOfflineRecognizerConfig cfg{};
    cfg.feat_config.sample_rate = kSherpaSampleRate;
    cfg.feat_config.feature_dim = 80;
    cfg.model_config.sense_voice.model = modelPath.c_str();
    cfg.model_config.sense_voice.language = lang.c_str();
    cfg.model_config.sense_voice.use_itn = 1;
    cfg.model_config.tokens = tokens.c_str();
    cfg.model_config.num_threads = threads;
    cfg.model_config.provider = prov.c_str();
    cfg.decoding_method = "greedy_search";
    return OfflineRecognizerPtr(SherpaOnnxCreateOfflineRecognizer(&cfg));
  };

  if (auto r = tryCreate(plan.primaryModelPath, plan.sherpaProviderArg)) return r;
  if (plan.sherpaProviderArg != "cpu" || plan.primaryModelPath != cpuModel) {
    std::fprintf(stderr, "[zg-speech] SenseVoice provider=%s failed, falling back to cpu\n",
                 plan.activeProvider.c_str());
    outStatus.activeProvider = "cpu";
    outStatus.fallbackReason = "session_create_failed";
    outStatus.primaryModelPath = isFile(zg::utf8Path(cpuModel)) ? cpuModel : npuModel;
    outStatus.usingPreCompiledContext = false;
    return tryCreate(outStatus.primaryModelPath, "cpu");
  }
  return nullptr;
}

OnlineDenoiserPtr loadDenoiser(const std::string &key,
                               const std::string &dpdfPath,
                               const std::string &gtcrnPath) {
  if (key == "none") return nullptr;
  SherpaOnnxOnlineSpeechDenoiserConfig cfg{};
  cfg.model.num_threads = 1;
  cfg.model.provider = "cpu";
  if (key.rfind("dpdfnet2:", 0) == 0 && !dpdfPath.empty()) {
    cfg.model.dpdfnet.model = dpdfPath.c_str();
  } else if (!gtcrnPath.empty()) {
    cfg.model.gtcrn.model = gtcrnPath.c_str();
  } else {
    return nullptr;
  }
  OnlineDenoiserPtr d(SherpaOnnxCreateOnlineSpeechDenoiser(&cfg));
  if (!d) return nullptr;
  if (SherpaOnnxOnlineSpeechDenoiserGetSampleRate(d.get()) != kSherpaSampleRate) {
    std::fprintf(stderr, "[zg-speech] unexpected denoiser sample rate, disabling denoiser\n");
    return nullptr;
  }
  return d;
}

VadPtr loadVad(const std::string &vadPath, float maxSpeechDurationSec) {
  if (vadPath.empty()) return nullptr;
  SherpaOnnxVadModelConfig cfg{};
  cfg.silero_vad.model = vadPath.c_str();
  cfg.silero_vad.threshold = 0.50f;
  cfg.silero_vad.min_silence_duration = 0.50f;
  cfg.silero_vad.min_speech_duration = 0.25f;
  cfg.silero_vad.window_size = kVadWindowSamples;
  cfg.silero_vad.max_speech_duration = maxSpeechDurationSec;
  cfg.sample_rate = kSherpaSampleRate;
  cfg.num_threads = 1;
  cfg.provider = "cpu";
  return VadPtr(SherpaOnnxCreateVoiceActivityDetector(&cfg, 60.0f));
}

}  // namespace

void SherpaEngine::updateCombinedProviderStatusLocked(bool useOnline,
                                                      bool useOffline,
                                                      const std::string &requestedProvider,
                                                      const std::string &resolvedMode) {
  std::lock_guard<std::mutex> lock(statusMutex_);
  SpeechProviderStatus effective = providerStatus_;
  if (useOnline && useOffline) {
    if (offlineProviderStatus_.activeProvider != "cpu" &&
        onlineProviderStatus_.activeProvider == "cpu") {
      effective = offlineProviderStatus_;
    } else {
      effective = onlineProviderStatus_;
    }
  } else if (useOnline) {
    effective = onlineProviderStatus_;
  } else if (useOffline) {
    effective = offlineProviderStatus_;
  }
  effective.requestedProvider = requestedProvider;
  effective.resolvedMode = resolvedMode;
  effective.pluginEpSupported = sherpaHasPluginEpV2();
  providerStatus_ = std::move(effective);
}

bool SherpaEngine::ensureLoadedLocked(const SpeechSessionOptions &opts,
                                      bool reuseLoaded,
                                      std::string &outResolvedMode,
                                      std::string &outError) {
  outResolvedMode.clear();
  outError.clear();

  const std::string baseHome = opts.homeDir.empty() ? zg::homeDir() : opts.homeDir;
  const std::string rootPath =
      opts.modelRootDir.empty() ? (baseHome + "/models/speech") : opts.modelRootDir;
  const std::string provider = normalizeProvider(opts.provider);

  if (!loadedRoot_.empty() &&
      (loadedRoot_ != rootPath || loadedProvider_ != provider ||
       loadedThreadsOverride_ != opts.threadsOverride)) {
    releaseAllModelsLocked();
  }

  const auto layout = resolveRunnableMode(rootPath, opts.mode, opts.offlineMode);
  if (layout.resolvedMode.empty() || layout.resolvedMode == "online_api") {
    outError = "未找到可用的离线语音模型，请先在设置中下载模型";
    return false;
  }

  namespace fs = std::filesystem;
  const fs::path root = zg::utf8Path(rootPath);
  const std::string vadPath = findBaseModelFile(rootPath, "silero_vad.onnx");
  const std::string gtcrnPath = findBaseModelFile(rootPath, "gtcrn_simple.onnx");
  const fs::path dpdfPathObj = root / kDirDpdfNet2 / "dpdfnet2.onnx";
  std::error_code ec;
  const bool hasDpdf = isFile(dpdfPathObj) &&
                       fs::file_size(dpdfPathObj, ec) == kDpdfNet2ExpectedSize;

  // Refresh VoiceCorrector first so its standard-word lexicon can filter common stop words
  // out of bulk learned/imported dicts when building ASR hotwords.
  // Static base dictionaries & imported user dicts are cached in memory, so refreshing on
  // typing history changes is lightweight and never reloads ONNX models on kStart.
  const std::string manualStamp = manualDictStamp(baseHome);
  const std::string histStamp = historyDictStamp(baseHome);
  const std::string combinedDictStamp = manualStamp + "|" + histStamp;
  const std::string correctorKey =
      baseHome + "|" + combinedDictStamp + "|" + (opts.traditional ? "T" : "F");
  const int64_t nowMs = steadyNowMs();
  const bool manualChanged = (manualStamp != loadedManualStamp_);
  const bool historyStale =
      (correctorKey != loadedCorrectorKey_) &&
      (!reuseLoaded || manualChanged || lastDictRefreshMs_ == 0 ||
       (nowMs - lastDictRefreshMs_) >= 10000);
  if (loadedCorrectorKey_.empty() || historyStale) {
    if (correctorKey != loadedCorrectorKey_) {
      const zg::Settings settings = zg::Settings::load();
      corrector_ = VoiceCorrector::loadFromHome(
          baseHome, settings, opts.traditional, opts.hasTraditionalOverride);
      loadedCorrectorKey_ = correctorKey;
      loadedManualStamp_ = manualStamp;
      lastDictRefreshMs_ = nowMs;
    }
  } else if (opts.hasTraditionalOverride) {
    corrector_.setTraditional(opts.traditional);
  }

  // Hotwords update on warmup, manual edits, or throttled typing-history updates.
  // Transducer hotwords apply per-stream (zero model reload); Qwen3-ASR hotword reloads are
  // deferred to idle background refresh so pressing the voice hotkey never stalls.
  std::string hotwordsPath;
  if (opts.hotwordsEnabled) {
    const bool shouldRebuildHotwords =
        activeHotwordsPath_.empty() ||
        (combinedDictStamp != hotwordsInputStamp_ &&
         (!reuseLoaded || manualChanged || historyStale));
    if (!shouldRebuildHotwords) {
      hotwordsPath = activeHotwordsPath_;
    } else {
      hotwordsPath = buildHotwordsFromHome(
          baseHome, 200,
          [this](std::string_view w) { return corrector_.isStandardWord(w); });
      hotwordsInputStamp_ = combinedDictStamp;
      activeHotwordsPath_ = hotwordsPath;
      if (!reuseLoaded) {
        activeQwenHotwords_.clear();
        pendingQwenHotwordsReload_ = false;
      } else if (!hotwordsPath.empty() && !activeQwenHotwords_.empty()) {
        const std::string freshQwen = prepareQwen3Hotwords(hotwordsPath);
        if (freshQwen != activeQwenHotwords_) {
          pendingQwenHotwordsReload_ = true;
        }
      }
    }
  }
  const std::string hwStamp = opts.hotwordsEnabled ? fileStamp(hotwordsPath) : std::string{};
  // Enable native endpointing for both pure streaming and two-pass live preview so long
  // recordings keep updating smoothly without reloading when switching between the two modes.
  const bool onlineEnableEndpoint = layout.useOnline;

  // Transducer recognizers receive hotwords per-stream, so only endpointing & beam mode
  // belong in the recognizer key (editing userdict never forces a transducer reload).
  const std::string desiredOnlineKey =
      layout.useOnline
          ? (std::string("xasr_stream_") + (onlineEnableEndpoint ? "ep1_" : "ep0_") +
             (opts.hotwordsEnabled ? "hw1" : "hw0"))
          : std::string{};

  std::string qwenHotwordsCsv;
  std::string senseVoiceLang;
  std::string desiredOfflineKey;
  if (layout.useOffline) {
    if (layout.offlineFlavor == "qwen3_asr") {
      if (opts.hotwordsEnabled && !hotwordsPath.empty()) {
        if (!reuseLoaded || activeQwenHotwords_.empty()) {
          activeQwenHotwords_ = prepareQwen3Hotwords(hotwordsPath);
        }
        qwenHotwordsCsv = activeQwenHotwords_;
      }
      desiredOfflineKey = "qwen3_asr:" + qwenHotwordsCsv;
    } else if (layout.offlineFlavor == "xasr") {
      desiredOfflineKey = "xasr";
    } else if (layout.offlineFlavor == "sensevoice") {
      senseVoiceLang = senseVoiceLanguage(opts.languageHint);
      desiredOfflineKey = "sensevoice:" + senseVoiceLang;
    } else {
      desiredOfflineKey = layout.offlineFlavor;
    }
  }

  const float desiredVadMaxSpeechSec =
      layout.useOffline ? ((layout.offlineFlavor == "qwen3_asr") ? 18.0f : 28.0f) : 0.0f;

  std::string desiredDenoiserKey = "none";
  if (opts.denoiseEnabled) {
    if (hasDpdf) {
      desiredDenoiserKey = "dpdfnet2:" + std::to_string(kDpdfNet2ExpectedSize);
    } else if (!gtcrnPath.empty()) {
      desiredDenoiserKey = "gtcrn";
    }
  }

  const SpeechPunctuationMode punctMode = opts.effectivePunctuationMode();

  // Refresh per-stream transducer hotwords (fast string prep; never reloads recognizers).
  // Cap transducer per-stream hotwords at 120 to keep beam search focused and avoid acoustic distortion.
  if (layout.useOnline) {
    if (opts.hotwordsEnabled && !hotwordsPath.empty()) {
      if (onlineHotwordsSource_ != hwStamp) {
        std::string unit;
        onlineHotwords_ = prepareTransducerHotwords(
            zg::pathToUtf8(root / kDirXasrStreaming / "tokens.txt"), hotwordsPath, unit, 120);
        onlineHotwordsSource_ = hwStamp;
      }
    } else {
      onlineHotwords_.clear();
      onlineHotwordsSource_.clear();
    }
  }
  if (layout.useOffline && layout.offlineFlavor == "xasr") {
    if (opts.hotwordsEnabled && !hotwordsPath.empty()) {
      if (offlineHotwordsSource_ != hwStamp) {
        std::string unit;
        offlineHotwords_ = prepareTransducerHotwords(
            zg::pathToUtf8(root / kDirXasr / "tokens.txt"), hotwordsPath, unit, 120);
        offlineHotwordsSource_ = hwStamp;
      }
    } else {
      offlineHotwords_.clear();
      offlineHotwordsSource_.clear();
    }
  }

  bool forceOnlineReloadForNpu = false;
  if (layout.useOnline && handles_->online != nullptr) {
    if (pendingNpuReloadReady_.exchange(false, std::memory_order_acq_rel)) {
      forceOnlineReloadForNpu = true;
      std::lock_guard<std::mutex> lock(statusMutex_);
      pendingCompile_.clear();
    } else {
      PendingCompileState pendingCopy;
      SpeechProviderStatus onlineCopy;
      {
        std::lock_guard<std::mutex> lock(statusMutex_);
        pendingCopy = pendingCompile_;
        onlineCopy = onlineProviderStatus_;
      }
      if (pendingCopy.active()) {
        const auto action = pollPendingSpeechNpuCompile(pendingCopy, onlineCopy);
        if (action == PendingCompilePollAction::kReloadForNpu) {
          forceOnlineReloadForNpu = true;
          std::lock_guard<std::mutex> lock(statusMutex_);
          pendingCompile_.clear();
        } else if (action == PendingCompilePollAction::kLatchedTerminal) {
          {
            std::lock_guard<std::mutex> lock(statusMutex_);
            pendingCompile_.clear();
            onlineProviderStatus_.fallbackReason = onlineCopy.fallbackReason;
          }
          updateCombinedProviderStatusLocked(
              layout.useOnline, layout.useOffline, provider, layout.resolvedMode);
        }
      }
    }
  }

  const bool vadReady =
      !layout.useOffline ||
      (handles_->vad != nullptr && loadedVadMaxSpeechSec_ == desiredVadMaxSpeechSec);
  const bool modelsReady =
      vadReady &&
      (!layout.useOnline || handles_->online != nullptr) &&
      (!layout.useOffline || handles_->offline != nullptr);

  if (!forceOnlineReloadForNpu &&
      loadedRoot_ == rootPath && loadedProvider_ == provider &&
      loadedThreadsOverride_ == opts.threadsOverride &&
      desiredOnlineKey == loadedOnlineKey_ &&
      desiredOfflineKey == loadedOfflineKey_ &&
      desiredDenoiserKey == loadedDenoiserKey_ &&
      modelsReady) {
    lastLoadedOpts_ = opts;
    loadedPunctMode_ = punctMode;
    outResolvedMode = layout.resolvedMode;
    return true;
  }

  if (desiredDenoiserKey != loadedDenoiserKey_) {
    handles_->denoiser = loadDenoiser(
        desiredDenoiserKey, hasDpdf ? zg::pathToUtf8(dpdfPathObj) : std::string{}, gtcrnPath);
    loadedDenoiserKey_ = desiredDenoiserKey;
  }

  if (layout.useOffline && (!handles_->vad || loadedVadMaxSpeechSec_ != desiredVadMaxSpeechSec)) {
    handles_->vad.reset();
    loadedVadMaxSpeechSec_ = 0.0f;
    if (vadPath.empty()) {
      outError = "缺少 Silero VAD 模型文件（silero_vad.onnx）";
      releaseAllModelsLocked();
      return false;
    }
    handles_->vad = loadVad(vadPath, desiredVadMaxSpeechSec);
    if (!handles_->vad) {
      outError = "初始化 Silero VAD 失败";
      releaseAllModelsLocked();
      return false;
    }
    loadedVadMaxSpeechSec_ = desiredVadMaxSpeechSec;
  }

  SpeechProviderStatus onlineStatus;
  SpeechProviderStatus offlineStatus;
  bool updatedOnlineStatus = false;
  bool updatedOfflineStatus = false;

  if (forceOnlineReloadForNpu ||
      desiredOnlineKey != loadedOnlineKey_ || (layout.useOnline && !handles_->online)) {
    handles_->online.reset();
    loadedOnlineNativeHotwords_ = false;
    PendingCompileState nextPending;
    if (layout.useOnline) {
      handles_->online = createStreamingXasrWithFallback(
          root / kDirXasrStreaming, onlineEnableEndpoint, opts.hotwordsEnabled, provider,
          recommendedThreads("xasr_streaming", opts.threadsOverride),
          loadedOnlineNativeHotwords_, onlineStatus, nextPending);
      updatedOnlineStatus = true;
      if (!handles_->online) {
        outError = "加载 X-ASR 流式模型失败";
        releaseAllModelsLocked();
        return false;
      }
    }
    {
      std::lock_guard<std::mutex> lock(statusMutex_);
      pendingCompile_ = std::move(nextPending);
      pendingNpuReloadReady_.store(false, std::memory_order_release);
      if (updatedOnlineStatus) {
        onlineProviderStatus_ = onlineStatus;
      } else {
        onlineProviderStatus_ = SpeechProviderStatus{};
      }
    }
    loadedOnlineKey_ = desiredOnlineKey;
  }

  if (desiredOfflineKey != loadedOfflineKey_ || (layout.useOffline && !handles_->offline)) {
    handles_->offline.reset();
    loadedOfflineFlavor_.clear();
    loadedOfflineNativeHotwords_ = false;
    if (layout.useOffline) {
      const int thr = recommendedThreads(layout.offlineFlavor, opts.threadsOverride);
      if (layout.offlineFlavor == "qwen3_asr") {
        handles_->offline = createQwen3WithFallback(
            root / kDirQwen3Asr, qwenHotwordsCsv, provider, thr, offlineStatus);
      } else if (layout.offlineFlavor == "xasr") {
        handles_->offline = createOfflineXasrWithFallback(
            root / kDirXasr, provider, thr, loadedOfflineNativeHotwords_, offlineStatus);
      } else if (layout.offlineFlavor == "sensevoice") {
        handles_->offline = createSenseVoiceWithFallback(
            root / kDirSenseVoice, senseVoiceLang, provider, thr, offlineStatus);
      }
      updatedOfflineStatus = true;
      if (!handles_->offline) {
        outError = "加载离线语音模型失败：" + layout.offlineFlavor;
        releaseAllModelsLocked();
        return false;
      }
      loadedOfflineFlavor_ = layout.offlineFlavor;
    }
    {
      std::lock_guard<std::mutex> lock(statusMutex_);
      if (updatedOfflineStatus) {
        offlineProviderStatus_ = offlineStatus;
      } else {
        offlineProviderStatus_ = SpeechProviderStatus{};
      }
    }
    loadedOfflineKey_ = desiredOfflineKey;
  }

  updateCombinedProviderStatusLocked(
      layout.useOnline, layout.useOffline, provider, layout.resolvedMode);

  lastLoadedOpts_ = opts;
  loadedRoot_ = rootPath;
  loadedProvider_ = provider;
  loadedThreadsOverride_ = opts.threadsOverride;
  loadedResolvedMode_ = layout.resolvedMode;
  loadedPunctMode_ = punctMode;
  outResolvedMode = layout.resolvedMode;
  return true;
}

void SherpaEngine::refreshIdlePersonalDictsLocked(int64_t idleMs) {
  if (loadedRoot_.empty()) return;
  const SpeechSessionOptions &opts = lastLoadedOpts_;
  const std::string baseHome = opts.homeDir.empty() ? zg::homeDir() : opts.homeDir;
  const std::string manualStamp = manualDictStamp(baseHome);
  const std::string histStamp = historyDictStamp(baseHome);
  const std::string combinedDictStamp = manualStamp + "|" + histStamp;
  const std::string correctorKey =
      baseHome + "|" + combinedDictStamp + "|" + (opts.traditional ? "T" : "F");

  const bool dictChanged = (correctorKey != loadedCorrectorKey_);
  const bool hwChanged = opts.hotwordsEnabled && (combinedDictStamp != hotwordsInputStamp_);
  const bool qwenReadyToReload =
      pendingQwenHotwordsReload_ && idleMs >= 60000 &&
      loadedOfflineFlavor_ == "qwen3_asr" && handles_->offline != nullptr;
  if (!dictChanged && !hwChanged && !qwenReadyToReload) return;

  if (dictChanged) {
    const zg::Settings settings = zg::Settings::load();
    corrector_ = VoiceCorrector::loadFromHome(
        baseHome, settings, opts.traditional, opts.hasTraditionalOverride);
    loadedCorrectorKey_ = correctorKey;
    loadedManualStamp_ = manualStamp;
    lastDictRefreshMs_ = steadyNowMs();
  }

  namespace fs = std::filesystem;
  const fs::path root = zg::utf8Path(loadedRoot_);
  if (hwChanged) {
    activeHotwordsPath_ = buildHotwordsFromHome(
        baseHome, 200,
        [this](std::string_view w) { return corrector_.isStandardWord(w); });
    hotwordsInputStamp_ = combinedDictStamp;
    const std::string hwStamp = fileStamp(activeHotwordsPath_);
    if (handles_->online && !activeHotwordsPath_.empty() && onlineHotwordsSource_ != hwStamp) {
      std::string unit;
      onlineHotwords_ = prepareTransducerHotwords(
          zg::pathToUtf8(root / kDirXasrStreaming / "tokens.txt"), activeHotwordsPath_, unit, 120);
      onlineHotwordsSource_ = hwStamp;
    }
    if (loadedOfflineFlavor_ == "xasr" && handles_->offline &&
        !activeHotwordsPath_.empty() && offlineHotwordsSource_ != hwStamp) {
      std::string unit;
      offlineHotwords_ = prepareTransducerHotwords(
          zg::pathToUtf8(root / kDirXasr / "tokens.txt"), activeHotwordsPath_, unit, 120);
      offlineHotwordsSource_ = hwStamp;
    }
    if (loadedOfflineFlavor_ == "qwen3_asr" && !activeHotwordsPath_.empty()) {
      const std::string freshQwen = prepareQwen3Hotwords(activeHotwordsPath_);
      if (freshQwen != activeQwenHotwords_) {
        pendingQwenHotwordsReload_ = true;
      }
    }
  }

  if (pendingQwenHotwordsReload_ && idleMs >= 60000 &&
      loadedOfflineFlavor_ == "qwen3_asr" && handles_->offline != nullptr &&
      opts.hotwordsEnabled && !activeHotwordsPath_.empty()) {
    const std::string freshQwen = prepareQwen3Hotwords(activeHotwordsPath_);
    pendingQwenHotwordsReload_ = false;
    if (freshQwen != activeQwenHotwords_) {
      const int thr = recommendedThreads("qwen3_asr", loadedThreadsOverride_);
      SpeechProviderStatus reloadStatus;
      if (auto reloaded = createQwen3WithFallback(
              root / kDirQwen3Asr, freshQwen, loadedProvider_, thr, reloadStatus)) {
        handles_->offline = std::move(reloaded);
        activeQwenHotwords_ = freshQwen;
        loadedOfflineKey_ = "qwen3_asr:" + freshQwen;
        {
          std::lock_guard<std::mutex> lock(statusMutex_);
          offlineProviderStatus_ = std::move(reloadStatus);
        }
        updateCombinedProviderStatusLocked(
            handles_->online != nullptr, true, loadedProvider_, loadedResolvedMode_);
      }
    }
  }
}

const SherpaOnnxOnlineStream *SherpaEngine::createOnlineStreamLocked(
    const SpeechSessionOptions &opts) const {
  if (!handles_->online) return nullptr;
  if (loadedOnlineNativeHotwords_ && opts.hotwordsEnabled && !onlineHotwords_.empty()) {
    if (const auto *s = SherpaOnnxCreateOnlineStreamWithHotwords(
            handles_->online.get(), onlineHotwords_.c_str())) {
      return s;
    }
  }
  return SherpaOnnxCreateOnlineStream(handles_->online.get());
}

std::string SherpaEngine::postProcessText(const std::string &rawText,
                                          const std::string &langTag,
                                          bool isStreamingOrXasrOrQwen,
                                          const SpeechSessionOptions &opts,
                                          bool isFinal,
                                          bool applyPunctuation) const {
  if (rawText.empty()) return {};
  const SpeechPunctuationMode punctMode = opts.effectivePunctuationMode();
  std::string cleaned = isStreamingOrXasrOrQwen
                            ? normalizeCjkSpacing(rawText, true)
                            : cleanSenseVoice(rawText, langTag, true);
  if (cleaned.empty()) return {};
  if (isStreamingOrXasrOrQwen) {
    cleaned = normalizeChineseNumbers(cleaned);
  }
  cleaned = corrector_.apply(cleaned, isFinal);
  if (!applyPunctuation) return cleaned;
  return applySpeechPunctuation(cleaned, punctMode);
}

std::string SherpaEngine::applyFinalPolishIfEnabled(
    const std::string &text,
    const SpeechSessionOptions &opts,
    const std::shared_ptr<OnlineCancelToken> &cancelToken) const {
  if (text.empty()) return {};
  const SpeechPunctuationMode punctMode = opts.effectivePunctuationMode();
  if (!opts.isPolishActive()) {
    return applySpeechPunctuation(text, punctMode);
  }
  std::string input = text;
  if (opts.traditional && zg::HanVariant::instance().loaded()) {
    input = zg::HanVariant::instance().toSimplified(input);
  }
  std::string polished = VoicePolishClient::polish(opts.polishConfig, input, cancelToken);
  if (cancelToken && cancelToken->isCancelled()) return {};
  if (opts.polishConfig.isZh2En()) {
    return polished;
  }
  if (opts.traditional && zg::HanVariant::instance().loaded()) {
    polished = zg::HanVariant::instance().toTraditional(polished);
  }
  return applySpeechPunctuation(polished, punctMode);
}

std::string SherpaEngine::decodeOfflineSegmentLocked(const std::vector<float> &samples,
                                                     const SpeechSessionOptions &opts,
                                                     bool applyPunctuation) {
  if (!handles_->offline || samples.size() < kMinOfflineSamples) return {};
  if (computePeakAbs(samples) < kMinDigitalPeak) return {};

  const bool isXasr = (loadedOfflineFlavor_ == "xasr");
  const bool isSenseVoice = (loadedOfflineFlavor_ == "sensevoice");

  std::vector<float> padded;
  const float *inputPtr = samples.data();
  size_t inputLen = samples.size();
  if (isXasr && samples.size() < kXasrMinSamples) {
    padded.assign(kXasrMinSamples, 0.0f);
    std::copy(samples.begin(), samples.end(), padded.begin());
    inputPtr = padded.data();
    inputLen = padded.size();
  }

  OfflineStreamPtr offStream;
  if (isXasr && loadedOfflineNativeHotwords_ && opts.hotwordsEnabled && !offlineHotwords_.empty()) {
    offStream.reset(SherpaOnnxCreateOfflineStreamWithHotwords(
        handles_->offline.get(), offlineHotwords_.c_str()));
  }
  if (!offStream) {
    offStream.reset(SherpaOnnxCreateOfflineStream(handles_->offline.get()));
  }
  if (!offStream) return {};
  SherpaOnnxAcceptWaveformOffline(offStream.get(), kSherpaSampleRate, inputPtr,
                                  static_cast<int32_t>(inputLen));
  SherpaOnnxDecodeOfflineStream(handles_->offline.get(), offStream.get());
  std::unique_ptr<const SherpaOnnxOfflineRecognizerResult, OfflineResultDel> result(
      SherpaOnnxGetOfflineStreamResult(offStream.get()));
  if (!result || !result->text) return {};

  const std::string rawText = result->text;
  const std::string lang = result->lang ? result->lang : "";
  return postProcessText(rawText, lang, !isSenseVoice, opts, /*isFinal=*/true, applyPunctuation);
}

void SherpaEngine::workerLoop() {
  int64_t currentSid = -1;
  SpeechSessionOptions currentOpts;
  SpeechCallbacks currentCbs;
  std::string currentMode;
  OnlineStreamPtr onlineStream;
  std::vector<float> sessionAudio;
  std::string committedPrefix;         // Committed segments (pure xasr_streaming without polish)
  std::string onlinePreviewPrefix;     // Uncommitted multi-endpoint preview prefix (two_pass or streaming+polish)
  std::string onlinePreviewRawPrefix;  // Unstripped punctuated prefix fed to AI polish on kFinish
  std::string lastDraftSent;
  int64_t lastIdleDictCheckMs = steadyNowMs();
  int64_t lastPendingNpuPollMs = steadyNowMs();

  auto resetState = [&](int64_t newSid) {
    onlineStream.reset();
    sessionAudio.clear();
    committedPrefix.clear();
    onlinePreviewPrefix.clear();
    onlinePreviewRawPrefix.clear();
    lastDraftSent.clear();
    currentSid = newSid;
    std::lock_guard<std::mutex> lock(engineMutex_);
    resetSessionStateLocked(newSid);
    if (newSid != -1 && (currentMode == "xasr_streaming" || currentMode == "two_pass") &&
        handles_->online) {
      onlineStream.reset(createOnlineStreamLocked(currentOpts));
    }
  };

  auto decodeOnlineText = [&](bool flushTail, bool applyPunctuation = true) -> std::string {
    std::lock_guard<std::mutex> lock(engineMutex_);
    if (!handles_->online || !onlineStream) return {};
    if (flushTail) {
      std::vector<float> zeros(kXasrStreamingTailSamples, 0.0f);
      SherpaOnnxOnlineStreamAcceptWaveform(onlineStream.get(), kSherpaSampleRate,
                                           zeros.data(), static_cast<int32_t>(zeros.size()));
      SherpaOnnxOnlineStreamInputFinished(onlineStream.get());
      while (SherpaOnnxIsOnlineStreamReady(handles_->online.get(), onlineStream.get())) {
        SherpaOnnxDecodeOnlineStream(handles_->online.get(), onlineStream.get());
      }
    }
    std::unique_ptr<const SherpaOnnxOnlineRecognizerResult, OnlineResultDel> res(
        SherpaOnnxGetOnlineStreamResult(handles_->online.get(), onlineStream.get()));
    if (!res || !res->text) return {};
    return postProcessText(res->text, "", true, currentOpts, /*isFinal=*/flushTail, applyPunctuation);
  };

  // Run whole-utterance offline refine on the completed sessionAudio buffer.
  // Normal utterances within maxSpeechSec are refined as ONE continuous clip (no mid-sentence cut).
  auto refineCompletedAudioLocked = [&](const std::vector<float> &audio,
                                        const SpeechSessionOptions &opts,
                                        bool allowUnsegmentedFallback,
                                        bool applyPunctuation) -> std::string {
    if (!handles_->offline || audio.size() < kMinOfflineSamples) return {};
    if (computePeakAbs(audio) < kMinDigitalPeak) return {};

    const SpeechPunctuationMode punctMode = opts.effectivePunctuationMode();
    const SpeechPunctuationMode joinMode = applyPunctuation ? punctMode : SpeechPunctuationMode::Auto;
    const int64_t maxSpanSamples =
        loadedVadMaxSpeechSec_ > 0.0f
            ? static_cast<int64_t>(loadedVadMaxSpeechSec_) * kSherpaSampleRate
            : static_cast<int64_t>(28) * kSherpaSampleRate;

    if (!handles_->vad) {
      std::vector<float> buf = audio;
      buf.insert(buf.end(), kOfflineFlushTailPadSamples, 0.0f);
      return decodeOfflineSegmentLocked(buf, opts, applyPunctuation);
    }

    SherpaOnnxVoiceActivityDetectorReset(handles_->vad.get());
    std::vector<AudioSpan> rawVadSegments;
    bool vadEverDetected = false;

    auto drainVadMeta = [&]() {
      while (!SherpaOnnxVoiceActivityDetectorEmpty(handles_->vad.get())) {
        std::unique_ptr<const SherpaOnnxSpeechSegment, SpeechSegmentDel> seg(
            SherpaOnnxVoiceActivityDetectorFront(handles_->vad.get()));
        SherpaOnnxVoiceActivityDetectorPop(handles_->vad.get());
        if (seg && seg->n > 0) {
          rawVadSegments.push_back(AudioSpan{
              static_cast<int64_t>(seg->start),
              static_cast<int64_t>(seg->start) + static_cast<int64_t>(seg->n)});
        }
      }
    };

    size_t off = 0;
    while (off < audio.size()) {
      const size_t rem = audio.size() - off;
      if (rem >= static_cast<size_t>(kVadWindowSamples)) {
        SherpaOnnxVoiceActivityDetectorAcceptWaveform(
            handles_->vad.get(), audio.data() + off, kVadWindowSamples);
        off += static_cast<size_t>(kVadWindowSamples);
      } else {
        std::vector<float> padded(kVadWindowSamples, 0.0f);
        std::copy_n(audio.data() + off, rem, padded.data());
        SherpaOnnxVoiceActivityDetectorAcceptWaveform(
            handles_->vad.get(), padded.data(), kVadWindowSamples);
        off = audio.size();
      }
      if (SherpaOnnxVoiceActivityDetectorDetected(handles_->vad.get())) {
        vadEverDetected = true;
      }
      drainVadMeta();
    }
    SherpaOnnxVoiceActivityDetectorFlush(handles_->vad.get());
    drainVadMeta();

    const auto spans = planOfflineDecodeSpans(
        audio.data(), audio.size(), rawVadSegments, maxSpanSamples);

    if (spans.empty()) {
      if (!vadEverDetected && !allowUnsegmentedFallback) return {};
      // Recover short/soft utterance that fell below Silero VAD's min_speech_duration.
      const size_t len = std::min(audio.size(), static_cast<size_t>(maxSpanSamples));
      std::vector<float> buf(audio.begin(), audio.begin() + static_cast<std::ptrdiff_t>(len));
      buf.insert(buf.end(), kOfflineFlushTailPadSamples, 0.0f);
      return decodeOfflineSegmentLocked(buf, opts, applyPunctuation);
    }

    std::string refined;
    for (size_t i = 0; i < spans.size(); ++i) {
      const auto &sp = spans[i];
      if (sp.end <= sp.begin) continue;
      const bool isLast = (i + 1 == spans.size());
      const size_t spanLen = static_cast<size_t>(sp.end - sp.begin);
      const size_t tailPad = isLast ? kOfflineFlushTailPadSamples : 0;
      std::vector<float> clip;
      clip.reserve(spanLen + tailPad);
      clip.insert(clip.end(),
                  audio.begin() + static_cast<std::ptrdiff_t>(sp.begin),
                  audio.begin() + static_cast<std::ptrdiff_t>(sp.end));
      if (tailPad > 0) {
        clip.insert(clip.end(), tailPad, 0.0f);
      }
      const std::string text = decodeOfflineSegmentLocked(clip, opts, applyPunctuation);
      if (!text.empty()) {
        refined = joinSpeechText(refined, text, joinMode);
      }
    }
    return refined;
  };

  auto processSamples = [&](const std::vector<float> &samples, int64_t sid) {
    if (samples.empty()) return;
    const SpeechPunctuationMode punctMode = currentOpts.effectivePunctuationMode();
    const bool isTwoPass = (currentMode == "two_pass");
    const bool isPureStreaming = (currentMode == "xasr_streaming");
    const bool deferCommitForPolish = isPureStreaming && currentOpts.isPolishActive();

    // In offline / two_pass modes, buffer the full utterance cleanly and defer offline refine
    // to kFinish so mid-sentence thinking pauses never chop context or stall live preview.
    if (!isPureStreaming) {
      if (sessionAudio.size() < kMaxSessionAudioSamples) {
        const size_t room = kMaxSessionAudioSamples - sessionAudio.size();
        const size_t keep = std::min(room, samples.size());
        sessionAudio.insert(sessionAudio.end(), samples.begin(),
                            samples.begin() + static_cast<std::ptrdiff_t>(keep));
      }
      if (!isTwoPass) {
        return;
      }
    }

    // Streaming X-ASR decode (live commit in pure xasr_streaming unless AI polish is enabled;
    // full uncommitted preview in two_pass and xasr_streaming+polish).
    std::string live;
    std::string liveRawForPolish;
    bool hitEndpoint = false;
    {
      std::lock_guard<std::mutex> lock(engineMutex_);
      if (handles_->online && onlineStream) {
        SherpaOnnxOnlineStreamAcceptWaveform(onlineStream.get(), kSherpaSampleRate,
                                             samples.data(), static_cast<int32_t>(samples.size()));
        while (SherpaOnnxIsOnlineStreamReady(handles_->online.get(), onlineStream.get())) {
          SherpaOnnxDecodeOnlineStream(handles_->online.get(), onlineStream.get());
        }
        std::unique_ptr<const SherpaOnnxOnlineRecognizerResult, OnlineResultDel> res(
            SherpaOnnxGetOnlineStreamResult(handles_->online.get(), onlineStream.get()));
        const bool ep = SherpaOnnxOnlineStreamIsEndpoint(handles_->online.get(), onlineStream.get()) != 0;
        if (res && res->text) {
          const bool runFinalPass = isPureStreaming && ep;
          live = postProcessText(res->text, "", true, currentOpts, runFinalPass, /*applyPunctuation=*/true);
          if ((deferCommitForPolish || (isTwoPass && currentOpts.isPolishActive())) && ep) {
            liveRawForPolish = postProcessText(res->text, "", true, currentOpts, /*isFinal=*/true, /*applyPunctuation=*/false);
          }
        }
        if (ep) {
          hitEndpoint = true;
          SherpaOnnxOnlineStreamReset(handles_->online.get(), onlineStream.get());
        }
      }
    }
    if (activeSessionId_.load(std::memory_order_acquire) != sid) return;

    if (isPureStreaming && !deferCommitForPolish) {
      if (hitEndpoint) {
        if (!live.empty()) {
          const std::string nextCommitted = joinSpeechText(committedPrefix, live, punctMode);
          const std::string segDelta = nextCommitted.substr(committedPrefix.size());
          committedPrefix = nextCommitted;
          lastDraftSent.clear();
          if (currentCbs.onSegmentFinal) {
            currentCbs.onSegmentFinal(sid, segDelta, committedPrefix);
          }
        } else {
          lastDraftSent.clear();
        }
      } else if (!live.empty() && live != lastDraftSent) {
        lastDraftSent = live;
        const std::string full = joinSpeechText(committedPrefix, live, punctMode);
        if (currentCbs.onPartial) currentCbs.onPartial(sid, live, full);
      }
      return;
    }

    // two_pass or xasr_streaming+polish: keep the entire utterance as live preview until kFinish.
    if (hitEndpoint) {
      if (!liveRawForPolish.empty()) {
        onlinePreviewRawPrefix = joinSpeechText(onlinePreviewRawPrefix, liveRawForPolish, SpeechPunctuationMode::Auto);
      }
      if (!live.empty()) {
        onlinePreviewPrefix = joinSpeechText(onlinePreviewPrefix, live, punctMode);
        if (onlinePreviewPrefix != lastDraftSent) {
          lastDraftSent = onlinePreviewPrefix;
          if (currentCbs.onPartial) {
            currentCbs.onPartial(sid, onlinePreviewPrefix, onlinePreviewPrefix);
          }
        }
      }
    } else if (!live.empty()) {
      const std::string fullPreview = joinSpeechText(onlinePreviewPrefix, live, punctMode);
      if (fullPreview != lastDraftSent) {
        lastDraftSent = fullPreview;
        if (currentCbs.onPartial) currentCbs.onPartial(sid, fullPreview, fullPreview);
      }
    }
  };

  for (;;) {
    WorkerCmd cmd;
    bool hasCmd = false;
    {
      std::unique_lock<std::mutex> lock(queueMutex_);
      queueCv_.wait_for(lock, std::chrono::milliseconds(500), [&]() {
        return stopWorker_.load(std::memory_order_acquire) || !queue_.empty() ||
               (pendingNpuReloadReady_.load(std::memory_order_acquire) &&
                activeSessionId_.load(std::memory_order_acquire) == -1 &&
                currentSid == -1);
      });
      if (stopWorker_.load(std::memory_order_acquire)) break;
      if (!queue_.empty()) {
        cmd = std::move(queue_.front());
        queue_.pop_front();
        hasCmd = true;
      }
    }

    if (!hasCmd) {
      const int64_t now = steadyNowMs();
      const int64_t idle = now - lastActivityMs_.load(std::memory_order_acquire);
      const int64_t idleLimitMs = idleUnloadMs_.load(std::memory_order_acquire);
      if (activeSessionId_.load(std::memory_order_acquire) == -1 && currentSid == -1) {
        if (idleLimitMs > 0 && idle >= idleLimitMs) {
          std::lock_guard<std::mutex> lock(engineMutex_);
          if (handles_->online || handles_->offline || handles_->vad || handles_->denoiser) {
            releaseAllModelsLocked();
          }
        } else {
          if (pendingNpuReloadReady_.load(std::memory_order_acquire) ||
              (now - lastPendingNpuPollMs >= 2000)) {
            lastPendingNpuPollMs = now;
            bool shouldEnsureReload = pendingNpuReloadReady_.load(std::memory_order_acquire);
            if (!shouldEnsureReload) {
              PendingCompileState pendingCopy;
              SpeechProviderStatus onlineCopy;
              {
                std::lock_guard<std::mutex> lock(statusMutex_);
                pendingCopy = pendingCompile_;
                onlineCopy = onlineProviderStatus_;
              }
              if (pendingCopy.active()) {
                const auto action = pollPendingSpeechNpuCompile(pendingCopy, onlineCopy);
                if (action == PendingCompilePollAction::kReloadForNpu) {
                  shouldEnsureReload = true;
                  std::lock_guard<std::mutex> lock(statusMutex_);
                  pendingCompile_.clear();
                  pendingNpuReloadReady_.store(true, std::memory_order_release);
                } else if (action == PendingCompilePollAction::kLatchedTerminal) {
                  std::lock_guard<std::mutex> lock(engineMutex_);
                  {
                    std::lock_guard<std::mutex> slock(statusMutex_);
                    pendingCompile_.clear();
                    pendingNpuReloadReady_.store(false, std::memory_order_release);
                    onlineProviderStatus_.fallbackReason = onlineCopy.fallbackReason;
                  }
                  if (!loadedRoot_.empty()) {
                    updateCombinedProviderStatusLocked(
                        handles_->online != nullptr, handles_->offline != nullptr,
                        loadedProvider_, loadedResolvedMode_);
                  }
                }
              }
            }
            if (shouldEnsureReload) {
              std::lock_guard<std::mutex> lock(engineMutex_);
              if (!loadedRoot_.empty() && handles_->online != nullptr) {
                std::string dummyMode;
                std::string dummyErr;
                (void)ensureLoadedLocked(lastLoadedOpts_, /*reuseLoaded=*/true, dummyMode, dummyErr);
              }
              pendingNpuReloadReady_.store(false, std::memory_order_release);
            }
          }
          if (now - lastIdleDictCheckMs >= 20000) {
            lastIdleDictCheckMs = now;
            std::lock_guard<std::mutex> lock(engineMutex_);
            refreshIdlePersonalDictsLocked(idle);
          }
        }
      }
      continue;
    }

    lastActivityMs_.store(steadyNowMs(), std::memory_order_release);

    switch (cmd.type) {
      case WorkerCmd::Type::kWarmup: {
        if (activeSessionId_.load(std::memory_order_acquire) == -1) {
          std::string resolved;
          std::string err;
          bool ok = false;
          {
            std::lock_guard<std::mutex> lock(engineMutex_);
            ok = ensureLoadedLocked(cmd.opts, cmd.reuseLoaded, resolved, err);
          }
          if (cmd.warmupDone) cmd.warmupDone(ok, ok ? resolved : err);
        }
        break;
      }

      case WorkerCmd::Type::kStart: {
        if (activeSessionId_.load(std::memory_order_acquire) != cmd.sessionId) break;
        std::string resolved;
        std::string err;
        bool ok = false;
        {
          std::lock_guard<std::mutex> lock(engineMutex_);
          ok = ensureLoadedLocked(cmd.opts, true, resolved, err);
        }
        if (!ok) {
          if (activeSessionId_.load(std::memory_order_acquire) == cmd.sessionId) {
            activeSessionId_.store(-1, std::memory_order_release);
            if (cmd.callbacks.onError) {
              cmd.callbacks.onError(cmd.sessionId, firstNonEmpty(err, "语音模型未下载或加载失败"));
            }
          }
          currentCbs = {};
          resetState(-1);
        } else if (activeSessionId_.load(std::memory_order_acquire) == cmd.sessionId) {
          currentOpts = cmd.opts;
          currentCbs = std::move(cmd.callbacks);
          currentMode = resolved;
          resetState(cmd.sessionId);
          if (currentCbs.onReady) currentCbs.onReady(cmd.sessionId, currentMode);
        }
        break;
      }

      case WorkerCmd::Type::kCancel: {
        if (cmd.sessionId == currentSid) {
          currentCbs = {};
          resetState(-1);
        }
        break;
      }

      case WorkerCmd::Type::kUnload: {
        currentCbs = {};
        resetState(-1);
        std::lock_guard<std::mutex> lock(engineMutex_);
        releaseAllModelsLocked();
        break;
      }

      case WorkerCmd::Type::kAudio: {
        if (activeSessionId_.load(std::memory_order_acquire) != cmd.sessionId ||
            currentSid != cmd.sessionId) {
          break;
        }
        std::vector<float> proc;
        bool denoised = false;
        {
          std::lock_guard<std::mutex> lock(engineMutex_);
          if (handles_->denoiser && !cmd.samples.empty()) {
            std::unique_ptr<const SherpaOnnxDenoisedAudio, DenoisedAudioDel> out(
                SherpaOnnxOnlineSpeechDenoiserRun(
                    handles_->denoiser.get(), cmd.samples.data(),
                    static_cast<int32_t>(cmd.samples.size()), kSherpaSampleRate));
            if (out && out->samples && out->n > 0) {
              proc.assign(out->samples, out->samples + out->n);
              denoised = true;
            } else {
              // Online denoiser may buffer before returning output.
              denoised = true;
            }
          }
        }
        processSamples(denoised ? proc : cmd.samples, cmd.sessionId);
        break;
      }

      case WorkerCmd::Type::kFinish: {
        const int64_t sid = cmd.sessionId;
        if (currentSid != sid) break;
        const SpeechPunctuationMode punctMode = currentOpts.effectivePunctuationMode();
        const bool isTwoPass = (currentMode == "two_pass");
        const bool isPureStreaming = (currentMode == "xasr_streaming");
        const bool polishActive = currentOpts.isPolishActive();

        std::vector<float> flushedDenoiser;
        {
          std::lock_guard<std::mutex> lock(engineMutex_);
          if (handles_->denoiser) {
            std::unique_ptr<const SherpaOnnxDenoisedAudio, DenoisedAudioDel> out(
                SherpaOnnxOnlineSpeechDenoiserFlush(handles_->denoiser.get()));
            if (out && out->samples && out->n > 0) {
              flushedDenoiser.assign(out->samples, out->samples + out->n);
            }
          }
        }
        if (!flushedDenoiser.empty()) {
          processSamples(flushedDenoiser, sid);
        }

        std::string tailText;
        if (isPureStreaming) {
          if (polishActive) {
            const std::string rawTail = decodeOnlineText(true, /*applyPunctuation=*/false);
            tailText = joinSpeechText(onlinePreviewRawPrefix, rawTail, SpeechPunctuationMode::Auto);
          } else {
            tailText = decodeOnlineText(true, /*applyPunctuation=*/true);
          }
        } else {
          // Whole-utterance offline refine on the completed recording (no mid-sentence cut).
          std::string streamingFallback;
          if (isTwoPass) {
            const std::string onlineTail = decodeOnlineText(true, /*applyPunctuation=*/!polishActive);
            streamingFallback = joinSpeechText(
                polishActive ? onlinePreviewRawPrefix : onlinePreviewPrefix,
                onlineTail,
                polishActive ? SpeechPunctuationMode::Auto : punctMode);
          }
          {
            std::lock_guard<std::mutex> lock(engineMutex_);
            tailText = refineCompletedAudioLocked(
                sessionAudio, currentOpts,
                /*allowUnsegmentedFallback=*/!streamingFallback.empty(),
                /*applyPunctuation=*/!polishActive);
          }
          if (tailText.empty() && isTwoPass) {
            tailText = streamingFallback;
          }
        }

        if (polishActive && !tailText.empty() &&
            activeSessionId_.load(std::memory_order_acquire) == sid) {
          auto polishToken = std::make_shared<OnlineCancelToken>();
          {
            std::lock_guard<std::mutex> lock(polishCancelMutex_);
            activePolishCancel_ = polishToken;
          }
          tailText = applyFinalPolishIfEnabled(tailText, currentOpts, polishToken);
          {
            std::lock_guard<std::mutex> lock(polishCancelMutex_);
            if (activePolishCancel_ == polishToken) activePolishCancel_.reset();
          }
          if (polishToken->isCancelled()) {
            currentCbs = {};
            resetState(-1);
            break;
          }
        }

        const std::string fullText = joinSpeechText(committedPrefix, tailText, punctMode);
        const std::string finalDelta = fullText.substr(committedPrefix.size());
        if (activeSessionId_.load(std::memory_order_acquire) == sid) {
          activeSessionId_.store(-1, std::memory_order_release);
          auto cb = currentCbs.onFinal;
          currentCbs = {};
          if (cb) cb(sid, finalDelta, fullText);
        } else {
          currentCbs = {};
        }
        resetState(-1);
        break;
      }
    }
  }

  currentCbs = {};
  resetState(-1);
}

bool SherpaEngine::transcribeSamples(const std::vector<float> &samples,
                                     const SpeechSessionOptions &opts,
                                     std::string &outText,
                                     std::string &outResolvedMode,
                                     std::string &outError) {
  outText.clear();
  outResolvedMode.clear();
  outError.clear();

  if (samples.empty()) {
    return true;
  }

  std::lock_guard<std::mutex> lock(engineMutex_);
  if (!ensureLoadedLocked(opts, false, outResolvedMode, outError)) {
    return false;
  }
  resetSessionStateLocked(-1);
  const SpeechPunctuationMode punctMode = opts.effectivePunctuationMode();
  const bool polishActive = opts.isPolishActive();
  const SpeechPunctuationMode joinMode = polishActive ? SpeechPunctuationMode::Auto : punctMode;

  std::vector<float> procSamples;
  if (handles_->denoiser) {
    SherpaOnnxOnlineSpeechDenoiserReset(handles_->denoiser.get());
    constexpr size_t kStep = 800;
    for (size_t off = 0; off < samples.size(); off += kStep) {
      const size_t n = std::min(kStep, samples.size() - off);
      std::unique_ptr<const SherpaOnnxDenoisedAudio, DenoisedAudioDel> out(
          SherpaOnnxOnlineSpeechDenoiserRun(handles_->denoiser.get(), samples.data() + off,
                                            static_cast<int32_t>(n), kSherpaSampleRate));
      if (out && out->samples && out->n > 0) {
        procSamples.insert(procSamples.end(), out->samples, out->samples + out->n);
      }
    }
    std::unique_ptr<const SherpaOnnxDenoisedAudio, DenoisedAudioDel> fl(
        SherpaOnnxOnlineSpeechDenoiserFlush(handles_->denoiser.get()));
    if (fl && fl->samples && fl->n > 0) {
      procSamples.insert(procSamples.end(), fl->samples, fl->samples + fl->n);
    }
  } else {
    procSamples = samples;
  }

  auto decodeOnlineAll = [&]() -> std::string {
    OnlineStreamPtr stream(createOnlineStreamLocked(opts));
    if (!stream) return {};
    std::string combined;
    constexpr size_t kStep = 800;
    for (size_t off = 0; off < procSamples.size(); off += kStep) {
      const size_t n = std::min(kStep, procSamples.size() - off);
      SherpaOnnxOnlineStreamAcceptWaveform(stream.get(), kSherpaSampleRate,
                                           procSamples.data() + off, static_cast<int32_t>(n));
      while (SherpaOnnxIsOnlineStreamReady(handles_->online.get(), stream.get())) {
        SherpaOnnxDecodeOnlineStream(handles_->online.get(), stream.get());
      }
      if (outResolvedMode == "xasr_streaming" &&
          SherpaOnnxOnlineStreamIsEndpoint(handles_->online.get(), stream.get())) {
        std::unique_ptr<const SherpaOnnxOnlineRecognizerResult, OnlineResultDel> res(
            SherpaOnnxGetOnlineStreamResult(handles_->online.get(), stream.get()));
        if (res && res->text) {
          const std::string seg = postProcessText(res->text, "", true, opts, /*isFinal=*/true, !polishActive);
          if (!seg.empty()) combined = joinSpeechText(combined, seg, joinMode);
        }
        SherpaOnnxOnlineStreamReset(handles_->online.get(), stream.get());
      }
    }
    std::vector<float> zeros(kXasrStreamingTailSamples, 0.0f);
    SherpaOnnxOnlineStreamAcceptWaveform(stream.get(), kSherpaSampleRate,
                                         zeros.data(), static_cast<int32_t>(zeros.size()));
    SherpaOnnxOnlineStreamInputFinished(stream.get());
    while (SherpaOnnxIsOnlineStreamReady(handles_->online.get(), stream.get())) {
      SherpaOnnxDecodeOnlineStream(handles_->online.get(), stream.get());
    }
    std::unique_ptr<const SherpaOnnxOnlineRecognizerResult, OnlineResultDel> res(
        SherpaOnnxGetOnlineStreamResult(handles_->online.get(), stream.get()));
    if (res && res->text) {
      const std::string tail = postProcessText(res->text, "", true, opts, /*isFinal=*/true, !polishActive);
      if (!tail.empty()) combined = joinSpeechText(combined, tail, joinMode);
    }
    return combined;
  };

  if (outResolvedMode == "xasr_streaming") {
    if (!handles_->online) {
      outError = "流式识别模型未就绪";
      return false;
    }
    outText = decodeOnlineAll();
    if (polishActive && !outText.empty()) {
      outText = applyFinalPolishIfEnabled(outText, opts, nullptr);
    }
    return true;
  }

  // Offline or two-pass offline refiner via whole-utterance span merging + fallback.
  if (handles_->vad) {
    SherpaOnnxVoiceActivityDetectorReset(handles_->vad.get());
    std::vector<AudioSpan> rawVadSegments;

    auto drainVadMeta = [&]() {
      while (!SherpaOnnxVoiceActivityDetectorEmpty(handles_->vad.get())) {
        std::unique_ptr<const SherpaOnnxSpeechSegment, SpeechSegmentDel> seg(
            SherpaOnnxVoiceActivityDetectorFront(handles_->vad.get()));
        SherpaOnnxVoiceActivityDetectorPop(handles_->vad.get());
        if (seg && seg->n > 0) {
          rawVadSegments.push_back(AudioSpan{
              static_cast<int64_t>(seg->start),
              static_cast<int64_t>(seg->start) + static_cast<int64_t>(seg->n)});
        }
      }
    };

    size_t off = 0;
    while (off < procSamples.size()) {
      const size_t rem = procSamples.size() - off;
      if (rem >= static_cast<size_t>(kVadWindowSamples)) {
        SherpaOnnxVoiceActivityDetectorAcceptWaveform(
            handles_->vad.get(), procSamples.data() + off, kVadWindowSamples);
        off += static_cast<size_t>(kVadWindowSamples);
      } else {
        std::vector<float> padded(kVadWindowSamples, 0.0f);
        std::copy_n(procSamples.data() + off, rem, padded.data());
        SherpaOnnxVoiceActivityDetectorAcceptWaveform(
            handles_->vad.get(), padded.data(), kVadWindowSamples);
        off = procSamples.size();
      }
      drainVadMeta();
    }
    SherpaOnnxVoiceActivityDetectorFlush(handles_->vad.get());
    drainVadMeta();

    const int64_t maxSpanSamples =
        loadedVadMaxSpeechSec_ > 0.0f
            ? static_cast<int64_t>(loadedVadMaxSpeechSec_) * kSherpaSampleRate
            : static_cast<int64_t>(28) * kSherpaSampleRate;
    const auto spans = planOfflineDecodeSpans(
        procSamples.data(), procSamples.size(), rawVadSegments, maxSpanSamples);

    if (spans.empty()) {
      std::vector<float> fallbackBuf = procSamples;
      fallbackBuf.insert(fallbackBuf.end(), kOfflineFlushTailPadSamples, 0.0f);
      outText = decodeOfflineSegmentLocked(fallbackBuf, opts, !polishActive);
    } else {
      for (size_t i = 0; i < spans.size(); ++i) {
        const auto &sp = spans[i];
        if (sp.end <= sp.begin) continue;
        const bool isLast = (i + 1 == spans.size());
        const size_t spanLen = static_cast<size_t>(sp.end - sp.begin);
        const size_t tailPad = isLast ? kOfflineFlushTailPadSamples : 0;
        std::vector<float> clip;
        clip.reserve(spanLen + tailPad);
        clip.insert(clip.end(),
                    procSamples.begin() + static_cast<std::ptrdiff_t>(sp.begin),
                    procSamples.begin() + static_cast<std::ptrdiff_t>(sp.end));
        if (tailPad > 0) {
          clip.insert(clip.end(), tailPad, 0.0f);
        }
        const std::string text = decodeOfflineSegmentLocked(clip, opts, !polishActive);
        if (!text.empty()) outText = joinSpeechText(outText, text, joinMode);
      }
    }
    if (outText.empty() && outResolvedMode == "two_pass" && handles_->online) {
      outText = decodeOnlineAll();
    }
  } else {
    std::vector<float> fallbackBuf = procSamples;
    fallbackBuf.insert(fallbackBuf.end(), kOfflineFlushTailPadSamples, 0.0f);
    outText = decodeOfflineSegmentLocked(fallbackBuf, opts, !polishActive);
  }
  if (polishActive && !outText.empty()) {
    outText = applyFinalPolishIfEnabled(outText, opts, nullptr);
  }
  return true;
}

}  // namespace zg::speech
