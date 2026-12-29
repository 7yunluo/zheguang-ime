// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "ipc_server.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <fcntl.h>
#include <io.h>
#include <sddl.h>
#else
#include <cerrno>
#include <csignal>
#include <poll.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>
#endif

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>

#include "core/han_variant.h"
#include "core/paths.h"
#include "core/settings.h"
#include "hotwords_loader.h"
#include "speech_text_clean.h"
#include "voice_corrector.h"
#include "voice_polish.h"

namespace zg::speech {
namespace {

constexpr const char *kSpeechVersion = "0.1.0";
constexpr size_t kMaxIpcLineBytes = 1024u * 1024u;

int64_t steadyNowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

std::string buildDevicesJsonArray() {
  const auto devices = listCaptureDevices();
  std::string arr = "[";
  for (size_t i = 0; i < devices.size(); ++i) {
    if (i > 0) arr.push_back(',');
    JsonObjectBuilder ob;
    ob.put("name", devices[i].name);
    ob.putBool("is_default", devices[i].isDefault);
    arr += ob.str();
  }
  arr.push_back(']');
  return arr;
}

#ifdef _WIN32
std::string wideToUtf8(const wchar_t *w) {
  if (!w || !*w) return {};
  const int needed = WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
  if (needed <= 1) return {};
  std::string out(static_cast<size_t>(needed - 1), '\0');
  WideCharToMultiByte(CP_UTF8, 0, w, -1, out.data(), needed - 1, nullptr, nullptr);
  return out;
}

std::wstring utf8ToWide(const std::string &s) {
  if (s.empty()) return {};
  const int needed = MultiByteToWideChar(
      CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  if (needed <= 0) return {};
  std::wstring out(static_cast<size_t>(needed), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), out.data(), needed);
  return out;
}

std::wstring currentUserSidWide() {
  HANDLE token = nullptr;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) {
    return L"S-1-5-18";
  }
  DWORD len = 0;
  GetTokenInformation(token, TokenUser, nullptr, 0, &len);
  std::wstring sidStr;
  if (len > 0) {
    std::vector<BYTE> buf(len);
    if (GetTokenInformation(token, TokenUser, buf.data(), len, &len)) {
      const auto *user = reinterpret_cast<const TOKEN_USER *>(buf.data());
      LPWSTR rawSid = nullptr;
      if (ConvertSidToStringSidW(user->User.Sid, &rawSid) && rawSid) {
        sidStr = rawSid;
        LocalFree(rawSid);
      }
    }
  }
  CloseHandle(token);
  return sidStr.empty() ? std::wstring(L"S-1-5-18") : sidStr;
}

DWORD currentSessionId() {
  DWORD sid = 0;
  ProcessIdToSessionId(GetCurrentProcessId(), &sid);
  return sid;
}

struct ScopedPipeSecurity {
  PSECURITY_DESCRIPTOR sd = nullptr;
  SECURITY_ATTRIBUTES sa{};
  bool ok = false;

  bool init(const std::wstring &sddl) {
    ok = (ConvertStringSecurityDescriptorToSecurityDescriptorW(
              sddl.c_str(), SDDL_REVISION_1, &sd, nullptr) != FALSE);
    if (ok) {
      sa.nLength = sizeof(sa);
      sa.lpSecurityDescriptor = sd;
      sa.bInheritHandle = FALSE;
    }
    return ok;
  }

  ~ScopedPipeSecurity() {
    if (sd) LocalFree(sd);
  }
};
#endif

}  // namespace

std::string defaultSpeechPipeName() {
#ifdef _WIN32
  const std::wstring sid = currentUserSidWide();
  const DWORD session = currentSessionId();
  return "\\\\.\\pipe\\ZheGuangSpeech\\" + wideToUtf8(sid.c_str()) + "\\" +
         std::to_string(session);
#else
  const char *runtime = std::getenv("XDG_RUNTIME_DIR");
  const std::string dir = (runtime && *runtime) ? std::string(runtime) : std::string("/tmp");
  return dir + "/zheguang-speech-" + std::to_string(static_cast<unsigned long>(getuid())) + ".sock";
#endif
}

// ---- SpeechIpcSession ----

SpeechIpcSession::SpeechIpcSession(std::string homeDir,
                                   int64_t idleUnloadMs,
                                   EmitLineFn emit)
    : homeDir_(homeDir.empty() ? zg::homeDir() : std::move(homeDir)),
      emit_(std::move(emit)),
      engine_(idleUnloadMs),
      idleTimeoutMs_(idleUnloadMs > 0 ? idleUnloadMs : 0) {
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
}

void SpeechIpcSession::setIdleTimeoutMs(int64_t ms) {
  const int64_t clamped = ms > 0 ? ms : 0;
  idleTimeoutMs_.store(clamped, std::memory_order_release);
  engine_.setIdleUnloadMs(clamped);
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
}

SpeechIpcSession::~SpeechIpcSession() {
  shutdown();
}

void SpeechIpcSession::emitEvent(const std::string &jsonObj) {
  std::lock_guard<std::mutex> lock(emitMutex_);
  if (emit_) emit_(jsonObj);
}

void SpeechIpcSession::emitState(int64_t sessionId, const char *state) {
  JsonObjectBuilder ob;
  ob.put("event", "state");
  if (sessionId >= 0) ob.put("session_id", sessionId);
  ob.put("state", state);
  emitEvent(ob.str());
}

SpeechPunctuationMode SpeechIpcSession::resolvePunctuationModeFromCommand(
    const JsonValue &msg,
    const zg::Settings &settings) {
  if (const auto *v = msg.find("punctuation_mode")) {
    if (v->isString()) {
      const std::string raw = v->asString();
      if (!raw.empty()) {
        return parseSpeechPunctuationMode(raw);
      }
    }
  }
  if (const auto *v = msg.find("keep_punctuation")) {
    return speechPunctuationFromLegacyBool(v->asBool(settings.voiceKeepPunctuation));
  }
  return parseSpeechPunctuationMode(settings.voicePunctuationMode);
}

SpeechSessionOptions SpeechIpcSession::buildOptionsFromCommand(const JsonValue &msg) const {
  const zg::Settings settings = zg::Settings::load();
  SpeechSessionOptions opts;
  opts.homeDir = homeDir_;
  opts.modelRootDir = homeDir_ + "/models/speech";
  opts.mode = msg.find("mode") ? msg.find("mode")->asStringOr(settings.voiceEngineMode)
                               : settings.voiceEngineMode;
  opts.offlineMode = msg.find("offline_mode")
                         ? msg.find("offline_mode")->asStringOr(settings.voiceOfflineEngineMode)
                         : settings.voiceOfflineEngineMode;
  opts.provider = msg.find("provider") ? msg.find("provider")->asStringOr(settings.voiceProvider)
                                       : settings.voiceProvider;
  if (const auto *v = msg.find("threads")) opts.threadsOverride = static_cast<int>(v->asInt(0));
  opts.denoiseEnabled = msg.find("denoise") ? msg.find("denoise")->asBool(settings.voiceDenoiseEnabled)
                                            : settings.voiceDenoiseEnabled;
  if (const auto *v = msg.find("hotwords_enabled")) {
    opts.hotwordsEnabled = v->asBool(settings.voiceHotwordsEnabled);
  } else if (const auto *v2 = msg.find("hotwords")) {
    opts.hotwordsEnabled = v2->asBool(settings.voiceHotwordsEnabled);
  } else {
    opts.hotwordsEnabled = settings.voiceHotwordsEnabled;
  }
  opts.punctuationMode = resolvePunctuationModeFromCommand(msg, settings);
  opts.keepPunctuation = speechPunctuationLegacyKeep(opts.punctuationMode);
  if (const auto *v = msg.find("traditional")) {
    opts.traditional = v->asBool(settings.traditional);
    opts.hasTraditionalOverride = true;
  } else {
    opts.traditional = settings.traditional;
  }
  opts.languageHint = msg.find("language") ? msg.find("language")->asStringOr("auto") : "auto";
  opts.polishConfig = VoicePolishConfig::fromSettings(settings);
  if (const auto *polishObj = msg.find("polish")) {
    opts.polishConfig = VoicePolishConfig::fromJson(*polishObj, opts.polishConfig);
  }
  opts.hasPolishConfig = true;
  return opts;
}

bool SpeechIpcSession::handleLine(const std::string &line) {
  std::string_view sv = line;
  if (sv.size() >= 3 && static_cast<unsigned char>(sv[0]) == 0xEFu &&
      static_cast<unsigned char>(sv[1]) == 0xBBu &&
      static_cast<unsigned char>(sv[2]) == 0xBFu) {
    sv.remove_prefix(3);
  }
  if (sv.empty()) return true;
  lastActivityMs_.store(steadyNowMs(), std::memory_order_release);

  const auto parsed = parseJson(sv);
  if (!parsed.has_value() || !parsed->isObject()) {
    JsonObjectBuilder ob;
    ob.put("event", "error").put("message", "无效的 JSON 指令");
    emitEvent(ob.str());
    return true;
  }

  const auto *cmdVal = parsed->find("cmd");
  const std::string cmd = cmdVal ? cmdVal->asString() : std::string{};

  if (cmd == "ping") {
    JsonObjectBuilder ob;
    ob.put("event", "pong")
        .put("version", kSpeechVersion)
        .put("sherpa_version", sherpaVersionString())
        .putBool("sherpa_plugin_ep_v2", sherpaHasPluginEpV2());
    emitEvent(ob.str());
    return true;
  }
  if (cmd == "status") {
    handleStatus();
    return true;
  }
  if (cmd == "list_devices") {
    JsonObjectBuilder ob;
    ob.put("event", "devices").putRaw("devices", buildDevicesJsonArray());
    emitEvent(ob.str());
    return true;
  }
  if (cmd == "warmup") {
    handleWarmup(*parsed);
    return true;
  }
  if (cmd == "set_idle_timeout") {
    handleSetIdleTimeout(*parsed);
    return true;
  }
  if (cmd == "prewarm") {
    handlePrewarm(*parsed);
    return true;
  }
  if (cmd == "start") {
    handleStart(*parsed);
    return true;
  }
  if (cmd == "stop") {
    handleStop(*parsed);
    return true;
  }
  if (cmd == "cancel") {
    handleCancel(*parsed);
    return true;
  }
  if (cmd == "unload") {
    abortActiveSession(false, -1);
    engine_.unload();
    emitState(-1, "idle");
    return true;
  }
  if (cmd == "shutdown") {
    shutdown();
    emitState(-1, "idle");
    return false;
  }

  JsonObjectBuilder ob;
  ob.put("event", "error").put("message", "未知指令: " + cmd);
  emitEvent(ob.str());
  return true;
}

void SpeechIpcSession::handleStatus() {
  std::string stateCopy;
  {
    std::lock_guard<std::mutex> lock(stateMutex_);
    stateCopy = stateName_;
  }
  const SpeechProviderStatus st = engine_.providerStatus();
  JsonObjectBuilder ob;
  ob.put("event", "status")
      .put("state", stateCopy)
      .put("mode", st.resolvedMode)
      .put("requested_provider", st.requestedProvider)
      .put("active_provider", st.activeProvider)
      .put("provider_fallback_reason", st.fallbackReason)
      .putBool("sherpa_plugin_ep_v2", st.pluginEpSupported)
      .putBool("using_precompiled_context", st.usingPreCompiledContext)
      .put("sherpa_version", sherpaVersionString());
  emitEvent(ob.str());
}

void SpeechIpcSession::handleWarmup(const JsonValue &msg) {
  if (const auto *v = msg.find("idle_timeout_sec")) {
    const int64_t sec = v->asInt(0);
    setIdleTimeoutMs(sec > 0 ? sec * 1000 : 0);
  }
  const SpeechSessionOptions opts = buildOptionsFromCommand(msg);
  if (opts.mode == "online_api") {
    return;
  }
  // Model-only background warmup: deliberately does NOT open the microphone.
  engine_.warmup(
      opts,
      [this](bool ok, const std::string &modeOrErr) {
        const SpeechProviderStatus st = engine_.providerStatus();
        JsonObjectBuilder ob;
        ob.put("event", "warmup")
            .putBool("ok", ok)
            .put("mode", ok ? modeOrErr : st.resolvedMode)
            .put("requested_provider", st.requestedProvider)
            .put("active_provider", st.activeProvider)
            .put("provider_fallback_reason", st.fallbackReason)
            .putBool("sherpa_plugin_ep_v2", st.pluginEpSupported)
            .putBool("using_precompiled_context", st.usingPreCompiledContext);
        if (!ok) ob.put("message", modeOrErr);
        emitEvent(ob.str());
      },
      /*reuseLoaded=*/false);
}

void SpeechIpcSession::handleSetIdleTimeout(const JsonValue &msg) {
  if (const auto *v = msg.find("idle_timeout_sec")) {
    const int64_t sec = v->asInt(0);
    setIdleTimeoutMs(sec > 0 ? sec * 1000 : 0);
  }
  if (const auto *u = msg.find("unload_now"); u && u->asBool(false)) {
    bool active = false;
    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      active = (activeSessionId_ != -1);
    }
    if (!active) {
      engine_.unload();
    }
  }
}

void SpeechIpcSession::handlePrewarm(const JsonValue &msg) {
  const zg::Settings settings = zg::Settings::load();
  const std::string device =
      msg.find("device") ? msg.find("device")->asStringOr(settings.voiceMicDevice)
                         : settings.voiceMicDevice;
  const SpeechSessionOptions opts = buildOptionsFromCommand(msg);

  // Prewarm microphone ring buffer silently (do not emit errors during short-tap arming).
  std::string micErr;
  {
    std::lock_guard<std::mutex> lock(stateMutex_);
    if (activeSessionId_ == -1) {
      if (capture_.isRunning()) {
        capture_.resetPreStartBuffer();
      }
      (void)capture_.startPrewarm(device, micErr);
    }
  }
  if (opts.mode == "online_api") {
    return;
  }
  // Reuse already-resident models on key-down so hotword/dict churn never stalls press-to-talk.
  engine_.warmup(opts, [](bool, const std::string &) {}, /*reuseLoaded=*/true);
}

void SpeechIpcSession::handleStart(const JsonValue &msg) {
  const zg::Settings settings = zg::Settings::load();
  const std::string device =
      msg.find("device") ? msg.find("device")->asStringOr(settings.voiceMicDevice)
                         : settings.voiceMicDevice;
  const SpeechSessionOptions opts = buildOptionsFromCommand(msg);

  // Only abort if another active session is running; preserve prewarmed ring buffer when idle.
  bool hadActive = false;
  {
    std::lock_guard<std::mutex> lock(stateMutex_);
    hadActive = (activeSessionId_ != -1);
  }
  if (hadActive) {
    abortActiveSession(false, -1);
  }

  int64_t sid = 0;
  {
    std::lock_guard<std::mutex> lock(stateMutex_);
    sid = msg.find("session_id") ? msg.find("session_id")->asInt(++sessionSeq_) : (++sessionSeq_);
    if (sid <= 0) sid = ++sessionSeq_;
    activeSessionId_ = sid;
    activeIsOnline_ = (opts.mode == "online_api");
    activePunctMode_ = opts.effectivePunctuationMode();
    activeTrad_ = opts.traditional;
    activeHasTradOverride_ = opts.hasTraditionalOverride;
    activeOnlineLang_ = opts.languageHint;
    onlinePcm_.clear();
    onlineCancel_.reset();
    stateName_ = "preparing";
  }

  if (opts.mode == "online_api") {
    OnlineAsrConfig onlineCfg = OnlineAsrConfig::fromSettings(settings);
    if (const auto *onlineObj = msg.find("online")) {
      onlineCfg = OnlineAsrConfig::fromJson(*onlineObj, onlineCfg);
    }
    if (!onlineCfg.isConfigured()) {
      {
        std::lock_guard<std::mutex> lock(stateMutex_);
        if (activeSessionId_ == sid) {
          activeSessionId_ = -1;
          stateName_ = "idle";
        }
      }
      JsonObjectBuilder ob;
      ob.put("event", "error").put("session_id", sid).put("message", "在线语音接口未配置完整");
      emitEvent(ob.str());
      emitState(sid, "idle");
      return;
    }

    std::string micErr;
    if (!capture_.startPrewarm(device, micErr)) {
      {
        std::lock_guard<std::mutex> lock(stateMutex_);
        if (activeSessionId_ == sid) {
          activeSessionId_ = -1;
          stateName_ = "idle";
        }
      }
      JsonObjectBuilder ob;
      ob.put("event", "error").put("session_id", sid).put("message", micErr);
      emitEvent(ob.str());
      emitState(sid, "idle");
      return;
    }

    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      activeOnlineCfg_ = onlineCfg;
      activePolishCfg_ = opts.polishConfig;
      stateName_ = "listening";
    }
    emitState(sid, "preparing");
    emitState(sid, "listening");

    capture_.attachConsumer(
        [this, sid](const int16_t *samples, size_t count) {
          lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
          std::lock_guard<std::mutex> lock(stateMutex_);
          if (activeSessionId_ == sid && activeIsOnline_) {
            onlinePcm_.insert(onlinePcm_.end(), samples, samples + count);
          }
        },
        [this, sid](float rms) {
          bool active = false;
          {
            std::lock_guard<std::mutex> lock(stateMutex_);
            active = (activeSessionId_ == sid);
          }
          if (active) {
            JsonObjectBuilder ob;
            ob.put("event", "amplitude").put("session_id", sid).put("rms", static_cast<double>(rms));
            emitEvent(ob.str());
          }
        });
    return;
  }

  emitState(sid, "preparing");

  std::string micErr;
  if (!capture_.startPrewarm(device, micErr)) {
    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      if (activeSessionId_ == sid) {
        activeSessionId_ = -1;
        stateName_ = "idle";
      }
    }
    JsonObjectBuilder ob;
    ob.put("event", "error").put("session_id", sid).put("message", micErr);
    emitEvent(ob.str());
    emitState(sid, "idle");
    return;
  }

  SpeechCallbacks cbs;
  cbs.onReady = [this](int64_t readySid, const std::string &resolvedMode) {
    bool active = false;
    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      if (activeSessionId_ == readySid) {
        stateName_ = "listening";
        active = true;
      }
    }
    if (!active) return;
    const SpeechProviderStatus st = engine_.providerStatus();
    JsonObjectBuilder ob;
    ob.put("event", "ready")
        .put("session_id", readySid)
        .put("mode", resolvedMode)
        .put("active_provider", st.activeProvider)
        .put("provider_fallback_reason", st.fallbackReason)
        .putBool("sherpa_plugin_ep_v2", st.pluginEpSupported)
        .putBool("using_precompiled_context", st.usingPreCompiledContext);
    emitEvent(ob.str());
    emitState(readySid, "listening");
  };
  cbs.onPartial = [this](int64_t pSid, const std::string &draftText, const std::string &fullText) {
    JsonObjectBuilder ob;
    ob.put("event", "partial")
        .put("session_id", pSid)
        .put("text", draftText)
        .put("full_text", fullText);
    emitEvent(ob.str());
  };
  cbs.onSegmentFinal = [this](int64_t sSid, const std::string &segText, const std::string &fullText) {
    JsonObjectBuilder ob;
    ob.put("event", "segment_final")
        .put("session_id", sSid)
        .put("text", segText)
        .put("full_text", fullText);
    emitEvent(ob.str());
  };
  cbs.onFinal = [this](int64_t fSid, const std::string &tailText, const std::string &fullText) {
    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      if (activeSessionId_ == fSid) {
        activeSessionId_ = -1;
        stateName_ = "idle";
      }
    }
    JsonObjectBuilder ob;
    ob.put("event", "final")
        .put("session_id", fSid)
        .put("text", tailText)
        .put("full_text", fullText);
    emitEvent(ob.str());
    emitState(fSid, "idle");
  };
  cbs.onError = [this](int64_t eSid, const std::string &message) {
    capture_.stop();
    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      if (activeSessionId_ == eSid) {
        activeSessionId_ = -1;
        stateName_ = "idle";
      }
    }
    JsonObjectBuilder ob;
    ob.put("event", "error").put("session_id", eSid).put("message", message);
    emitEvent(ob.str());
    emitState(eSid, "idle");
  };

  engine_.startSession(sid, opts, std::move(cbs));

  // Drain the pre-start ring buffer immediately into sherpa-onnx worker queue.
  capture_.attachConsumer(
      [this, sid](const int16_t *samples, size_t count) {
        lastActivityMs_.store(steadyNowMs(), std::memory_order_release);
        engine_.feedPcm16(sid, samples, count);
      },
      [this, sid](float rms) {
        bool active = false;
        {
          std::lock_guard<std::mutex> lock(stateMutex_);
          active = (activeSessionId_ == sid);
        }
        if (active) {
          JsonObjectBuilder ob;
          ob.put("event", "amplitude").put("session_id", sid).put("rms", static_cast<double>(rms));
          emitEvent(ob.str());
        }
      });
}

void SpeechIpcSession::handleStop(const JsonValue &msg) {
  int64_t sid = -1;
  bool isOnline = false;
  OnlineAsrConfig cfg;
  VoicePolishConfig polishCfg;
  std::string lang;
  SpeechPunctuationMode punctMode = SpeechPunctuationMode::Auto;
  bool trad = false;
  bool hasTradOverride = false;
  std::vector<int16_t> pcm;
  std::shared_ptr<OnlineCancelToken> token;

  {
    std::lock_guard<std::mutex> lock(stateMutex_);
    sid = activeSessionId_;
    if (sid == -1) return;
    if (const auto *reqSid = msg.find("session_id")) {
      if (reqSid->asInt(sid) != sid) return;
    }
    if (stateName_ == "finishing") return;
    stateName_ = "finishing";
    isOnline = activeIsOnline_;
    if (isOnline) {
      cfg = activeOnlineCfg_;
      polishCfg = activePolishCfg_;
      lang = activeOnlineLang_;
      punctMode = activePunctMode_;
      trad = activeTrad_;
      hasTradOverride = activeHasTradOverride_;
      token = std::make_shared<OnlineCancelToken>();
      onlineCancel_ = token;
    }
  }

  // Stop microphone and flush any buffered final 0..50 ms tail BEFORE finishing/swapping.
  capture_.stop(/*flushFinal=*/true);
  emitState(sid, "finishing");

  if (isOnline) {
    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      pcm.swap(onlinePcm_);
    }
    std::lock_guard<std::mutex> joinLock(onlineJoinMutex_);
    if (onlineThread_.joinable()) onlineThread_.join();
    onlineThread_ = std::thread(
        &SpeechIpcSession::finishOnlineSession, this, sid, std::move(cfg), std::move(polishCfg),
        std::move(lang), punctMode, trad, hasTradOverride, std::move(pcm), std::move(token));
    return;
  }

  if (!engine_.finishSession(sid)) {
    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      if (activeSessionId_ == sid) {
        activeSessionId_ = -1;
        stateName_ = "idle";
      }
    }
    JsonObjectBuilder ob;
    ob.put("event", "final").put("session_id", sid).put("text", "").put("full_text", "");
    emitEvent(ob.str());
    emitState(sid, "idle");
  }
}

void SpeechIpcSession::finishOnlineSession(int64_t sid,
                                           OnlineAsrConfig cfg,
                                           VoicePolishConfig polishCfg,
                                           std::string langHint,
                                           SpeechPunctuationMode punctMode,
                                           bool traditional,
                                           bool hasTradOverride,
                                           std::vector<int16_t> pcmSamples,
                                           std::shared_ptr<OnlineCancelToken> cancelToken) {
  if (pcmSamples.size() < 800) {
    bool emit = false;
    {
      std::lock_guard<std::mutex> lock(stateMutex_);
      if (activeSessionId_ == sid && (!cancelToken || !cancelToken->isCancelled())) {
        activeSessionId_ = -1;
        stateName_ = "idle";
        onlineCancel_.reset();
        emit = true;
      }
    }
    if (emit) {
      JsonObjectBuilder ob;
      ob.put("event", "final").put("session_id", sid).put("text", "").put("full_text", "");
      emitEvent(ob.str());
      emitState(sid, "idle");
    }
    return;
  }

  // Auto-populate OnlineAsrConfig.prompt with top user hotwords when user left prompt blank.
  if (cfg.prompt.empty()) {
    const std::string baseHome = homeDir_.empty() ? zg::homeDir() : homeDir_;
    const std::string hwPath = baseHome + "/data/speech_hotwords.txt";
    std::ifstream hwIn(zg::utf8Path(hwPath), std::ios::binary);
    if (hwIn) {
      std::vector<std::string> hotwords;
      std::string line;
      while (hotwords.size() < 20 && std::getline(hwIn, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (!line.empty()) hotwords.push_back(line);
      }
      if (!hotwords.empty()) {
        cfg.prompt = buildOnlineAsrPrompt(hotwords);
      }
    }
  }

  const auto wav = encodeWavPcm16Mono(pcmSamples.data(), pcmSamples.size(), kAudioSampleRate);
  const auto res = OnlineAsrClient::transcribe(cfg, wav, langHint, cancelToken);

  std::string finalText;
  if (res.success && (!cancelToken || !cancelToken->isCancelled())) {
    std::string text = normalizeCjkSpacing(res.text, true);
    if (!text.empty()) {
      text = normalizeChineseNumbers(text);
      const zg::Settings settings = zg::Settings::load();
      const bool effTraditional = hasTradOverride ? traditional : settings.traditional;
      const auto corrector = VoiceCorrector::loadFromHome(
          homeDir_, settings, traditional, hasTradOverride);
      text = corrector.apply(text, /*isFinal=*/true);
      if (polishCfg.enabled && polishCfg.isConfigured()) {
        std::string polishInput = text;
        if (effTraditional && zg::HanVariant::instance().loaded()) {
          polishInput = zg::HanVariant::instance().toSimplified(polishInput);
        }
        std::vector<std::string> protectedTerms;
        for (const auto &w : corrector.personalProtectedWords()) {
          if (polishInput.find(w) != std::string::npos) {
            protectedTerms.push_back(w);
            if (protectedTerms.size() >= 15) break;
          }
        }
        text = VoicePolishClient::polish(polishCfg, polishInput, cancelToken, protectedTerms);
        if (!polishCfg.isZh2En()) {
          if (effTraditional && zg::HanVariant::instance().loaded()) {
            text = zg::HanVariant::instance().toTraditional(text);
          }
          text = applySpeechPunctuation(text, punctMode);
        }
      } else {
        text = applySpeechPunctuation(text, punctMode);
      }
    }
    finalText = std::move(text);
  }

  bool emit = false;
  {
    std::lock_guard<std::mutex> lock(stateMutex_);
    if (activeSessionId_ == sid && (!cancelToken || !cancelToken->isCancelled())) {
      activeSessionId_ = -1;
      stateName_ = "idle";
      onlineCancel_.reset();
      emit = true;
    }
  }
  if (!emit) return;

  if (res.success) {
    JsonObjectBuilder ob;
    ob.put("event", "final").put("session_id", sid).put("text", finalText).put("full_text", finalText);
    emitEvent(ob.str());
  } else {
    JsonObjectBuilder ob;
    ob.put("event", "error").put("session_id", sid).put("message", res.error);
    emitEvent(ob.str());
  }
  emitState(sid, "idle");
}

void SpeechIpcSession::handleCancel(const JsonValue &msg) {
  int64_t reqSid = -1;
  if (const auto *v = msg.find("session_id")) reqSid = v->asInt(-1);
  abortActiveSession(true, reqSid);
}

void SpeechIpcSession::abortActiveSession(bool emitCancelled, int64_t targetSid) {
  int64_t sid = -1;
  std::shared_ptr<OnlineCancelToken> cancelToken;
  {
    std::lock_guard<std::mutex> lock(stateMutex_);
    if (targetSid != -1 && activeSessionId_ != -1 && activeSessionId_ != targetSid) {
      return;
    }
    sid = activeSessionId_;
    activeSessionId_ = -1;
    stateName_ = "idle";
    cancelToken = std::move(onlineCancel_);
    onlineCancel_.reset();
    onlinePcm_.clear();
  }
  if (cancelToken) cancelToken->cancel();
  capture_.stop();
  if (sid != -1) {
    engine_.cancelSession(sid);
    if (emitCancelled) {
      JsonObjectBuilder ob;
      ob.put("event", "cancelled").put("session_id", sid);
      emitEvent(ob.str());
      emitState(sid, "idle");
    }
  }
}

void SpeechIpcSession::onClientDisconnected() {
  abortActiveSession(false, -1);
}

bool SpeechIpcSession::isBusy() const {
  return engine_.hasActiveSession() || capture_.isRunning();
}

void SpeechIpcSession::shutdown() {
  abortActiveSession(false, -1);
  {
    std::lock_guard<std::mutex> joinLock(onlineJoinMutex_);
    if (onlineThread_.joinable()) onlineThread_.join();
  }
  engine_.shutdown();
}

// ---- --stdio transport ----

int runStdioServer(const IpcServerConfig &config) {
#ifdef _WIN32
  _setmode(_fileno(stdin), _O_BINARY);
  _setmode(_fileno(stdout), _O_BINARY);
#endif

  SpeechIpcSession session(config.homeDir,
                           static_cast<int64_t>(config.idleTimeoutSec) * 1000,
                           [](const std::string &jsonObj) {
                             std::fwrite(jsonObj.data(), 1, jsonObj.size(), stdout);
                             std::fputc('\n', stdout);
                             std::fflush(stdout);
                           });

  std::string line;
  while (std::getline(std::cin, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.size() > kMaxIpcLineBytes) {
      line.clear();
      continue;
    }
    if (!session.handleLine(line)) {
      break;
    }
  }
  session.shutdown();
  return 0;
}

// ---- --daemon transport ----

#ifdef _WIN32
namespace {

bool writePipeLine(HANDLE pipe, const std::string &jsonObj) {
  std::string wire = jsonObj;
  wire.push_back('\n');
  HANDLE ev = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  if (!ev) return false;
  size_t sent = 0;
  bool ok = true;
  while (sent < wire.size()) {
    ResetEvent(ev);
    OVERLAPPED ov{};
    ov.hEvent = ev;
    DWORD written = 0;
    const DWORD chunk = static_cast<DWORD>(std::min<size_t>(wire.size() - sent, 65536));
    if (!WriteFile(pipe, wire.data() + sent, chunk, &written, &ov)) {
      const DWORD err = GetLastError();
      if (err != ERROR_IO_PENDING) {
        ok = false;
        break;
      }
      const DWORD wr = WaitForSingleObject(ev, 5000);
      if (wr != WAIT_OBJECT_0) {
        CancelIoEx(pipe, &ov);
        DWORD dummy = 0;
        GetOverlappedResult(pipe, &ov, &dummy, TRUE);
        ok = false;
        break;
      }
      if (!GetOverlappedResult(pipe, &ov, &written, FALSE)) {
        ok = false;
        break;
      }
    }
    if (written == 0) {
      ok = false;
      break;
    }
    sent += written;
  }
  CloseHandle(ev);
  return ok;
}

}  // namespace

int runDaemonServer(const IpcServerConfig &config) {
  const std::string pipeNameUtf8 =
      config.pipeName.empty() ? defaultSpeechPipeName() : config.pipeName;
  const std::wstring pipeNameW = utf8ToWide(pipeNameUtf8);
  const std::wstring sid = currentUserSidWide();
  const std::wstring sddl =
      L"D:(A;;GA;;;SY)(A;;GA;;;BA)(A;;GA;;;OW)(A;;GA;;;" + sid + L")";

  ScopedPipeSecurity sec;
  sec.init(sddl);

  const int64_t idleTimeoutMs =
      config.idleTimeoutSec > 0 ? static_cast<int64_t>(config.idleTimeoutSec) * 1000 : 0;

  std::mutex pipeMutex;
  HANDLE activePipe = INVALID_HANDLE_VALUE;
  std::atomic<bool> stopDaemon{false};

  SpeechIpcSession session(config.homeDir, idleTimeoutMs, [&](const std::string &jsonObj) {
    std::lock_guard<std::mutex> lock(pipeMutex);
    if (activePipe != INVALID_HANDLE_VALUE) {
      writePipeLine(activePipe, jsonObj);
    }
  });

  HANDLE ioEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  if (!ioEvent) return 1;

  while (!stopDaemon.load(std::memory_order_acquire)) {
    HANDLE pipe = CreateNamedPipeW(
        pipeNameW.c_str(),
        PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED,
        PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
        1,
        65536,
        65536,
        0,
        sec.ok ? &sec.sa : nullptr);
    if (pipe == INVALID_HANDLE_VALUE) {
      std::fprintf(stderr, "[zg-speech] CreateNamedPipeW failed: %lu\n",
                   static_cast<unsigned long>(GetLastError()));
      CloseHandle(ioEvent);
      return 1;
    }

    // Wait for client connection with periodic idle-timeout checks.
    ResetEvent(ioEvent);
    OVERLAPPED connOv{};
    connOv.hEvent = ioEvent;
    bool connected = false;
    if (ConnectNamedPipe(pipe, &connOv)) {
      connected = true;
    } else {
      const DWORD err = GetLastError();
      if (err == ERROR_PIPE_CONNECTED) {
        connected = true;
      } else if (err == ERROR_IO_PENDING) {
        for (;;) {
          const DWORD wr = WaitForSingleObject(ioEvent, 1000);
          if (wr == WAIT_OBJECT_0) {
            DWORD dummy = 0;
            connected = (GetOverlappedResult(pipe, &connOv, &dummy, FALSE) != FALSE);
            break;
          }
          const int64_t curIdleMs = session.idleTimeoutMs();
          if (curIdleMs > 0 && !session.isBusy() &&
              (steadyNowMs() - session.lastActivityMs()) >= curIdleMs) {
            CancelIoEx(pipe, &connOv);
            DWORD dummy = 0;
            GetOverlappedResult(pipe, &connOv, &dummy, TRUE);
            stopDaemon.store(true, std::memory_order_release);
            break;
          }
        }
      }
    }

    if (!connected) {
      CloseHandle(pipe);
      continue;
    }

    {
      std::lock_guard<std::mutex> lock(pipeMutex);
      activePipe = pipe;
    }

    std::string accum;
    accum.reserve(4096);
    char readBuf[4096];

    while (!stopDaemon.load(std::memory_order_acquire)) {
      ResetEvent(ioEvent);
      OVERLAPPED readOv{};
      readOv.hEvent = ioEvent;
      DWORD got = 0;
      BOOL ok = ReadFile(pipe, readBuf, sizeof(readBuf), &got, &readOv);
      if (!ok) {
        const DWORD err = GetLastError();
        if (err == ERROR_IO_PENDING) {
          bool done = false;
          for (;;) {
            const DWORD wr = WaitForSingleObject(ioEvent, 1000);
            if (wr == WAIT_OBJECT_0) {
              ok = GetOverlappedResult(pipe, &readOv, &got, FALSE);
              done = true;
              break;
            }
            const int64_t curIdleMs = session.idleTimeoutMs();
            if (curIdleMs > 0 && !session.isBusy() &&
                (steadyNowMs() - session.lastActivityMs()) >= curIdleMs) {
              CancelIoEx(pipe, &readOv);
              DWORD dummy = 0;
              GetOverlappedResult(pipe, &readOv, &dummy, TRUE);
              stopDaemon.store(true, std::memory_order_release);
              break;
            }
          }
          if (!done || !ok) break;
        } else {
          break;
        }
      }
      if (got == 0) break;

      accum.append(readBuf, got);
      if (accum.size() > kMaxIpcLineBytes) {
        accum.clear();
        continue;
      }

      size_t nl = std::string::npos;
      while ((nl = accum.find('\n')) != std::string::npos) {
        std::string line = accum.substr(0, nl);
        accum.erase(0, nl + 1);
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (!line.empty() && !session.handleLine(line)) {
          stopDaemon.store(true, std::memory_order_release);
          break;
        }
      }
    }

    session.onClientDisconnected();
    {
      std::lock_guard<std::mutex> lock(pipeMutex);
      activePipe = INVALID_HANDLE_VALUE;
    }
    FlushFileBuffers(pipe);
    DisconnectNamedPipe(pipe);
    CloseHandle(pipe);
  }

  CloseHandle(ioEvent);
  session.shutdown();
  return 0;
}
#else
int runDaemonServer(const IpcServerConfig &config) {
  std::signal(SIGPIPE, SIG_IGN);
  const std::string sockPath =
      config.pipeName.empty() ? defaultSpeechPipeName() : config.pipeName;
  if (sockPath.size() >= sizeof(sockaddr_un::sun_path)) {
    std::fprintf(stderr, "[zg-speech] socket path too long: %s\n", sockPath.c_str());
    return 1;
  }

  unlink(sockPath.c_str());
  const int listenFd = socket(AF_UNIX, SOCK_STREAM, 0);
  if (listenFd < 0) return 1;

  sockaddr_un addr{};
  addr.sun_family = AF_UNIX;
  std::strncpy(addr.sun_path, sockPath.c_str(), sizeof(addr.sun_path) - 1);
  if (bind(listenFd, reinterpret_cast<sockaddr *>(&addr), sizeof(addr)) != 0) {
    close(listenFd);
    return 1;
  }
  chmod(sockPath.c_str(), 0600);
  if (listen(listenFd, 2) != 0) {
    close(listenFd);
    unlink(sockPath.c_str());
    return 1;
  }

  const int64_t idleTimeoutMs =
      config.idleTimeoutSec > 0 ? static_cast<int64_t>(config.idleTimeoutSec) * 1000 : 0;

  std::mutex fdMutex;
  int clientFd = -1;
  std::atomic<bool> stopDaemon{false};

  SpeechIpcSession session(config.homeDir, idleTimeoutMs, [&](const std::string &jsonObj) {
    std::lock_guard<std::mutex> lock(fdMutex);
    if (clientFd >= 0) {
      std::string wire = jsonObj + "\n";
      size_t sent = 0;
      while (sent < wire.size()) {
        const ssize_t n = send(clientFd, wire.data() + sent, wire.size() - sent, MSG_NOSIGNAL);
        if (n <= 0) break;
        sent += static_cast<size_t>(n);
      }
    }
  });

  while (!stopDaemon.load(std::memory_order_acquire)) {
    pollfd pfd{};
    pfd.fd = listenFd;
    pfd.events = POLLIN;
    const int pr = poll(&pfd, 1, 1000);
    if (pr < 0) {
      if (errno == EINTR) continue;
      break;
    }
    if (pr == 0) {
      const int64_t curIdleMs = session.idleTimeoutMs();
      if (curIdleMs > 0 && !session.isBusy() &&
          (steadyNowMs() - session.lastActivityMs()) >= curIdleMs) {
        break;
      }
      continue;
    }
    const int fd = accept(listenFd, nullptr, nullptr);
    if (fd < 0) continue;
    {
      std::lock_guard<std::mutex> lock(fdMutex);
      clientFd = fd;
    }

    std::string accum;
    char buf[4096];
    while (!stopDaemon.load(std::memory_order_acquire)) {
      pollfd cpfd{};
      cpfd.fd = fd;
      cpfd.events = POLLIN;
      const int cr = poll(&cpfd, 1, 1000);
      if (cr < 0) {
        if (errno == EINTR) continue;
        break;
      }
      if (cr == 0) {
        const int64_t curIdleMs = session.idleTimeoutMs();
        if (curIdleMs > 0 && !session.isBusy() &&
            (steadyNowMs() - session.lastActivityMs()) >= curIdleMs) {
          stopDaemon.store(true, std::memory_order_release);
          break;
        }
        continue;
      }
      const ssize_t n = recv(fd, buf, sizeof(buf), 0);
      if (n <= 0) break;
      accum.append(buf, static_cast<size_t>(n));
      if (accum.size() > kMaxIpcLineBytes) {
        accum.clear();
        continue;
      }
      size_t nl = std::string::npos;
      while ((nl = accum.find('\n')) != std::string::npos) {
        std::string line = accum.substr(0, nl);
        accum.erase(0, nl + 1);
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (!line.empty() && !session.handleLine(line)) {
          stopDaemon.store(true, std::memory_order_release);
          break;
        }
      }
    }

    session.onClientDisconnected();
    {
      std::lock_guard<std::mutex> lock(fdMutex);
      clientFd = -1;
    }
    close(fd);
  }

  close(listenFd);
  unlink(sockPath.c_str());
  session.shutdown();
  return 0;
}
#endif

}  // namespace zg::speech
