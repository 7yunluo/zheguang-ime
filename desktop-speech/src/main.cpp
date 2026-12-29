// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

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
#include <shellapi.h>
#endif

#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <iostream>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

#include "audio_capture.h"
#include "core/paths.h"
#include "core/settings.h"
#include "ipc_server.h"
#include "json_util.h"
#include "online_asr.h"
#include "sherpa_engine.h"
#include "speech_text_clean.h"
#include "voice_polish.h"

namespace {

void setHomeEnvIfProvided(const std::string &homeDir) {
  if (homeDir.empty()) return;
#ifdef _WIN32
  const int needed = MultiByteToWideChar(
      CP_UTF8, 0, homeDir.data(), static_cast<int>(homeDir.size()), nullptr, 0);
  if (needed > 0) {
    std::wstring w(static_cast<size_t>(needed), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, homeDir.data(), static_cast<int>(homeDir.size()),
                        w.data(), needed);
    SetEnvironmentVariableW(L"ZHEGUANG_HOME", w.c_str());
  }
#else
  setenv("ZHEGUANG_HOME", homeDir.c_str(), 1);
#endif
}

std::vector<std::string> getUtf8Args(int argc, char **argv) {
#ifdef _WIN32
  (void)argc;
  (void)argv;
  int wargc = 0;
  LPWSTR *wargv = CommandLineToArgvW(GetCommandLineW(), &wargc);
  std::vector<std::string> out;
  if (!wargv) return out;
  out.reserve(static_cast<size_t>(wargc));
  for (int i = 0; i < wargc; ++i) {
    const int needed = WideCharToMultiByte(CP_UTF8, 0, wargv[i], -1, nullptr, 0, nullptr, nullptr);
    if (needed > 1) {
      std::string s(static_cast<size_t>(needed - 1), '\0');
      WideCharToMultiByte(CP_UTF8, 0, wargv[i], -1, s.data(), needed - 1, nullptr, nullptr);
      out.push_back(std::move(s));
    } else {
      out.emplace_back();
    }
  }
  LocalFree(wargv);
  return out;
#else
  std::vector<std::string> out;
  out.reserve(static_cast<size_t>(argc));
  for (int i = 0; i < argc; ++i) out.emplace_back(argv[i]);
  return out;
#endif
}

void writeStdoutLine(const std::string &line) {
  std::fwrite(line.data(), 1, line.size(), stdout);
  std::fputc('\n', stdout);
  std::fflush(stdout);
}

void printUsage() {
  std::fprintf(stderr,
               "Usage:\n"
               "  zheguang-speech --daemon [--pipe <name>] [--home <dir>] [--idle-timeout-sec 300]\n"
               "  zheguang-speech --stdio [--home <dir>]\n"
               "  zheguang-speech --list-devices\n"
               "  zheguang-speech --mic-test [--device <name>] [--duration-ms 5000]\n"
               "  zheguang-speech --test-online [--home <dir>] [--config-stdin]\n"
               "  zheguang-speech --test-polish [--home <dir>] [--config-stdin]\n"
               "  zheguang-speech --transcribe <wav_path> [--mode auto|xasr_streaming|qwen3_asr|two_pass|xasr|sensevoice]\n"
               "                  [--offline-mode <m>] [--home <dir>] [--provider cpu|auto|npu|vitisai|openvino|qnn|directml|cuda|coreml] [--threads N]\n"
               "                  [--denoise|--no-denoise] [--no-hotwords] [--punctuation-mode auto|omit_trailing|omit_all|space]\n"
               "                  [--no-punct] [--traditional] [--polish|--no-polish] [--polish-preset <id>]\n");
}

int cmdListDevices() {
  const auto devices = zg::speech::listCaptureDevices();
  std::string arr = "[";
  for (size_t i = 0; i < devices.size(); ++i) {
    if (i > 0) arr.push_back(',');
    zg::speech::JsonObjectBuilder ob;
    ob.put("name", devices[i].name);
    ob.putBool("is_default", devices[i].isDefault);
    arr += ob.str();
  }
  arr.push_back(']');
  zg::speech::JsonObjectBuilder root;
  root.putRaw("devices", arr);
  writeStdoutLine(root.str());
  return 0;
}

int cmdMicTest(const std::string &device, int durationMs) {
  zg::speech::AudioCapture cap;
  std::string err;
  if (!cap.startPrewarm(device, err)) {
    zg::speech::JsonObjectBuilder ob;
    ob.put("event", "error").put("message", err);
    writeStdoutLine(ob.str());
    return 1;
  }

  std::atomic<bool> stopFlag{false};
  std::thread stdinWatcher([&]() {
    std::string dummy;
    while (std::getline(std::cin, dummy)) {
      if (dummy.find("stop") != std::string::npos || dummy.find("quit") != std::string::npos) {
        break;
      }
    }
    stopFlag.store(true, std::memory_order_release);
  });
  stdinWatcher.detach();

  cap.attachConsumer(
      [](const int16_t *, size_t) {},
      [](float rms) {
        zg::speech::JsonObjectBuilder ob;
        ob.put("event", "amplitude").put("rms", static_cast<double>(rms));
        writeStdoutLine(ob.str());
      });

  const auto start = std::chrono::steady_clock::now();
  while (!stopFlag.load(std::memory_order_acquire)) {
    const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
                             std::chrono::steady_clock::now() - start)
                             .count();
    if (durationMs > 0 && elapsed >= durationMs) break;
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
  }
  cap.stop();
  return 0;
}

int cmdTestOnline(const std::string &homeDir, bool configFromStdin) {
  setHomeEnvIfProvided(homeDir);
  const zg::Settings settings = zg::Settings::load();
  zg::speech::OnlineAsrConfig cfg = zg::speech::OnlineAsrConfig::fromSettings(settings);

  if (configFromStdin) {
    std::ostringstream ss;
    ss << std::cin.rdbuf();
    const std::string raw = ss.str();
    if (!raw.empty()) {
      const auto parsed = zg::speech::parseJson(raw);
      if (parsed.has_value() && parsed->isObject()) {
        cfg = zg::speech::OnlineAsrConfig::fromJson(*parsed, cfg);
      }
    }
  }

  const auto res = zg::speech::OnlineAsrClient::testConnection(cfg);
  zg::speech::JsonObjectBuilder ob;
  ob.putBool("ok", res.success)
      .put("latency_ms", res.latencyMs)
      .put("text", res.text)
      .put("message", res.message);
  writeStdoutLine(ob.str());
  return res.success ? 0 : 1;
}

int cmdTestPolish(const std::string &homeDir, bool configFromStdin) {
  setHomeEnvIfProvided(homeDir);
  const zg::Settings settings = zg::Settings::load();
  zg::speech::VoicePolishConfig cfg = zg::speech::VoicePolishConfig::fromSettings(settings);

  if (configFromStdin) {
    std::ostringstream ss;
    ss << std::cin.rdbuf();
    const std::string raw = ss.str();
    if (!raw.empty()) {
      const auto parsed = zg::speech::parseJson(raw);
      if (parsed.has_value() && parsed->isObject()) {
        cfg = zg::speech::VoicePolishConfig::fromJson(*parsed, cfg);
      }
    }
  }

  const auto res = zg::speech::VoicePolishClient::testConnection(cfg);
  zg::speech::JsonObjectBuilder ob;
  ob.putBool("ok", res.success)
      .put("latency_ms", res.latencyMs)
      .put("text", res.text)
      .put("message", res.message);
  writeStdoutLine(ob.str());
  return res.success ? 0 : 1;
}

int cmdTranscribe(const std::string &wavPath,
                  const zg::speech::SpeechSessionOptions &opts) {
  setHomeEnvIfProvided(opts.homeDir);

  std::vector<float> samples;
  std::string err;
  if (!zg::speech::decodeWavFileToMono16k(wavPath, samples, err)) {
    std::fprintf(stderr, "Error: %s\n", err.c_str());
    return 1;
  }
  const double audioDurationSec =
      static_cast<double>(samples.size()) / static_cast<double>(zg::speech::kSherpaSampleRate);

  zg::speech::SherpaEngine engine(0);
  std::string text;
  std::string resolvedMode;
  const auto started = std::chrono::steady_clock::now();
  const bool ok = engine.transcribeSamples(samples, opts, text, resolvedMode, err);
  const double elapsedSec =
      std::chrono::duration<double>(std::chrono::steady_clock::now() - started).count();
  if (!ok) {
    std::fprintf(stderr, "Error: %s\n", err.c_str());
    return 1;
  }

  const double rtf = audioDurationSec > 0.0 ? (elapsedSec / audioDurationSec) : 0.0;
  const auto st = engine.providerStatus();
  std::fprintf(stdout, "%s\n", text.c_str());
  std::fprintf(stdout, "mode=%s provider=%s", resolvedMode.c_str(), st.activeProvider.c_str());
  if (!st.fallbackReason.empty()) {
    std::fprintf(stdout, " fallback=%s", st.fallbackReason.c_str());
  }
  std::fprintf(stdout, " audio=%.3fs elapsed=%.3fs rtf=%.4f\n",
               audioDurationSec, elapsedSec, rtf);
  std::fflush(stdout);
  return 0;
}

}  // namespace

int main(int argc, char **argv) {
#ifdef _WIN32
  SetConsoleOutputCP(CP_UTF8);
  SetConsoleCP(CP_UTF8);
  _setmode(_fileno(stdout), _O_BINARY);
#endif

  const auto args = getUtf8Args(argc, argv);
  if (args.size() <= 1) {
    printUsage();
    return 1;
  }

  bool modeDaemon = false;
  bool modeStdio = false;
  bool modeListDevices = false;
  bool modeMicTest = false;
  bool modeTestOnline = false;
  bool modeTestPolish = false;
  bool modeTranscribe = false;
  bool configFromStdin = false;
  int polishOverride = -1;  // -1 = follow settings, 0 = force off, 1 = force on
  std::string polishPresetOverride;

  std::string pipeName;
  std::string homeDir;
  std::string deviceName;
  std::string wavPath;
  int idleTimeoutSec = 300;
  int micDurationMs = 5000;

  zg::speech::SpeechSessionOptions transOpts;
  transOpts.mode = "auto";

  for (size_t i = 1; i < args.size(); ++i) {
    const std::string &a = args[i];
    auto needNext = [&](std::string &dest) -> bool {
      if (i + 1 >= args.size()) {
        std::fprintf(stderr, "Missing value for %s\n", a.c_str());
        return false;
      }
      dest = args[++i];
      return true;
    };

    if (a == "--daemon") {
      modeDaemon = true;
    } else if (a == "--stdio") {
      modeStdio = true;
    } else if (a == "--list-devices") {
      modeListDevices = true;
    } else if (a == "--mic-test") {
      modeMicTest = true;
    } else if (a == "--test-online") {
      modeTestOnline = true;
    } else if (a == "--test-polish") {
      modeTestPolish = true;
    } else if (a == "--config-stdin") {
      configFromStdin = true;
    } else if (a == "--pipe") {
      if (!needNext(pipeName)) return 1;
    } else if (a == "--home") {
      if (!needNext(homeDir)) return 1;
    } else if (a == "--idle-timeout-sec") {
      std::string val;
      if (!needNext(val)) return 1;
      idleTimeoutSec = std::max(0, std::atoi(val.c_str()));
    } else if (a == "--device") {
      if (!needNext(deviceName)) return 1;
    } else if (a == "--duration-ms") {
      std::string val;
      if (!needNext(val)) return 1;
      micDurationMs = std::max(0, std::atoi(val.c_str()));
    } else if (a == "--transcribe") {
      modeTranscribe = true;
      if (!needNext(wavPath)) return 1;
    } else if (a == "--mode") {
      if (!needNext(transOpts.mode)) return 1;
    } else if (a == "--offline-mode") {
      if (!needNext(transOpts.offlineMode)) return 1;
    } else if (a == "--provider") {
      if (!needNext(transOpts.provider)) return 1;
    } else if (a == "--threads") {
      std::string val;
      if (!needNext(val)) return 1;
      transOpts.threadsOverride = std::max(0, std::atoi(val.c_str()));
    } else if (a == "--denoise") {
      transOpts.denoiseEnabled = true;
    } else if (a == "--no-denoise") {
      transOpts.denoiseEnabled = false;
    } else if (a == "--no-hotwords") {
      transOpts.hotwordsEnabled = false;
    } else if (a == "--punctuation-mode") {
      std::string val;
      if (!needNext(val)) return 1;
      transOpts.punctuationMode = zg::speech::parseSpeechPunctuationMode(val);
      transOpts.keepPunctuation =
          zg::speech::speechPunctuationLegacyKeep(transOpts.punctuationMode);
    } else if (a == "--no-punct") {
      transOpts.punctuationMode = zg::speech::SpeechPunctuationMode::Space;
      transOpts.keepPunctuation = false;
    } else if (a == "--traditional") {
      transOpts.traditional = true;
      transOpts.hasTraditionalOverride = true;
    } else if (a == "--polish") {
      polishOverride = 1;
    } else if (a == "--no-polish") {
      polishOverride = 0;
    } else if (a == "--polish-preset") {
      if (!needNext(polishPresetOverride)) return 1;
    } else if (a == "-h" || a == "--help") {
      printUsage();
      return 0;
    } else {
      std::fprintf(stderr, "Unknown option: %s\n", a.c_str());
      printUsage();
      return 1;
    }
  }

  setHomeEnvIfProvided(homeDir);
  if (homeDir.empty()) homeDir = zg::homeDir();

  if (modeListDevices) return cmdListDevices();
  if (modeMicTest) return cmdMicTest(deviceName, micDurationMs);
  if (modeTestOnline) return cmdTestOnline(homeDir, configFromStdin);
  if (modeTestPolish) return cmdTestPolish(homeDir, configFromStdin);
  if (modeTranscribe) {
    transOpts.homeDir = homeDir;
    transOpts.modelRootDir = homeDir + "/models/speech";
    const zg::Settings settings = zg::Settings::load();
    transOpts.polishConfig = zg::speech::VoicePolishConfig::fromSettings(settings);
    if (polishOverride == 0) transOpts.polishConfig.enabled = false;
    if (polishOverride == 1) transOpts.polishConfig.enabled = true;
    if (!polishPresetOverride.empty()) {
      transOpts.polishConfig.presetId = zg::normalizeVoicePolishPreset(polishPresetOverride);
    }
    transOpts.hasPolishConfig = true;
    return cmdTranscribe(wavPath, transOpts);
  }
  if (modeStdio) {
    zg::speech::IpcServerConfig cfg;
    cfg.homeDir = homeDir;
    cfg.idleTimeoutSec = idleTimeoutSec;
    return zg::speech::runStdioServer(cfg);
  }
  if (modeDaemon) {
    zg::speech::IpcServerConfig cfg;
    cfg.homeDir = homeDir;
    cfg.pipeName = pipeName;
    cfg.idleTimeoutSec = idleTimeoutSec;
    return zg::speech::runDaemonServer(cfg);
  }

  printUsage();
  return 1;
}
