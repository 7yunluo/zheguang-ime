// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_ONLINE_ASR_H_
#define ZG_SPEECH_ONLINE_ASR_H_

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

#include "core/settings.h"
#include "json_util.h"

namespace zg::speech {

enum class OnlineAsrRequestFormat {
  kMultipart,
  kJson,
};

std::string_view onlineAsrFormatCode(OnlineAsrRequestFormat fmt);
OnlineAsrRequestFormat parseOnlineAsrFormat(std::string_view code);

/** Built-in JSON body templates matching OnlineAsrJsonBodies in OnlineAsrCore.kt. */
namespace online_asr_bodies {
inline constexpr std::string_view kDashScopeCompatAsr =
    R"({"model":"{{model}}","messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}}]}]})";

inline constexpr std::string_view kDashScopeNativeAsr =
    R"({"model":"{{model}}","input":{"messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}}]}]},"parameters":{"format":"wav"}})";

inline constexpr std::string_view kDashScopeNativeOmni =
    R"({"model":"{{model}}","input":{"messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}},{"type":"text","text":"请准确转写这段音频中的语音内容，只输出转写文本。"}]}]},"parameters":{"format":"wav"}})";

inline constexpr std::string_view kDashScopeCompatOmni =
    R"({"model":"{{model}}","messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}},{"type":"text","text":"请准确转写这段音频中的语音内容，只输出转写文本。"}]}]})";

inline constexpr std::string_view kOpenAiChatAudio =
    R"({"model":"{{model}}","messages":[{"role":"user","content":[{"type":"text","text":"请准确转写这段音频中的语音内容，只输出转写文本。"},{"type":"input_audio","input_audio":{"data":"{{audio_base64}}","format":"wav"}}]}]})";

inline constexpr std::string_view kGeminiGenerateContent =
    R"({"contents":[{"parts":[{"text":"请准确转写这段音频中的语音内容，只输出转写文本。"},{"inline_data":{"mime_type":"audio/wav","data":"{{audio_base64}}"}}]}]})";

inline constexpr std::string_view kCustomDefault =
    R"({"model":"{{model}}","audio":"{{audio_base64}}","language":"{{language}}"})";

bool isBuiltIn(std::string_view body);
}  // namespace online_asr_bodies

struct OnlineAsrPreset {
  const char *id;
  const char *label;
  const char *defaultUrl;
  const char *defaultModel;
  OnlineAsrRequestFormat defaultFormat;
  std::string_view defaultJsonBody;
  const char *defaultResponsePath;
  bool requiresApiKey;
};

const std::vector<OnlineAsrPreset> &allOnlineAsrPresets();
const OnlineAsrPreset &findOnlineAsrPreset(std::string_view id);
bool isPresetDefaultUrl(std::string_view url);
bool isPresetDefaultModel(std::string_view model);

struct OnlineAsrTemplateMatch {
  std::string label;
  OnlineAsrRequestFormat format = OnlineAsrRequestFormat::kMultipart;
  std::string jsonBodyTemplate;
  std::string responsePath;
  std::string suggestedUrl;
  bool replacePresetDefaultUrl = false;
  std::string suggestedModel;
  bool replacePresetDefaultModel = false;

  bool isClearlyMismatched(OnlineAsrRequestFormat currentFormat,
                           std::string_view currentJsonBody,
                           std::string_view currentResponsePath) const;
};

std::optional<OnlineAsrTemplateMatch> matchOnlineAsrTemplate(
    std::string_view model,
    std::string_view url = "");

/** WAV & Base64 helpers (1:1 port of WavEncoder in OnlineAsrCore.kt). */
std::vector<uint8_t> encodeWavPcm16Mono(const uint8_t *pcmBytes,
                                        size_t byteCount,
                                        int sampleRate = 16000);
std::vector<uint8_t> encodeWavPcm16Mono(const int16_t *samples,
                                        size_t sampleCount,
                                        int sampleRate = 16000);
std::vector<uint8_t> silenceWav(int durationMs = 500, int sampleRate = 16000);
std::vector<uint8_t> probeSpeechWav();
std::string base64Encode(const uint8_t *data, size_t len);

/** Template rendering & response parsing (1:1 port of OnlineAsrTemplate & OnlineAsrResponse). */
std::string renderOnlineAsrJsonBody(std::string_view tmpl,
                                    std::string_view model,
                                    std::string_view audioBase64,
                                    std::string_view language,
                                    std::string_view prompt);

bool isEmptySpeechHttp400(int statusCode, std::string_view body);
bool extractTextByPath(std::string_view body,
                       std::string_view path,
                       bool allowEmptyResult,
                       std::string &outText,
                       std::string &outError);
std::string extractErrorMessage(std::string_view body, std::string_view secret = "");
std::string formatHttpError(int statusCode, std::string_view detail);

/** SHA-256 hex digest helper (first 24 chars used for config signature). */
std::string sha256Hex(std::string_view input);

struct OnlineAsrConfig {
  std::string providerId = "openai";
  std::string url = "https://api.openai.com/v1/audio/transcriptions";
  std::string apiKey;
  std::string model = "gpt-4o-mini-transcribe";
  OnlineAsrRequestFormat format = OnlineAsrRequestFormat::kMultipart;
  std::string jsonBodyTemplate;
  std::string responsePath = "text";
  std::string prompt;

  static OnlineAsrConfig fromSettings(const zg::Settings &settings);
  static OnlineAsrConfig fromJson(const JsonValue &obj, const OnlineAsrConfig &fallback = {});

  std::string signature() const;
  bool isConfigured() const;
};

struct OnlineAsrTestResult {
  bool success = false;
  int64_t latencyMs = 0;
  std::string text;
  std::string message;
};

struct OnlineAsrTranscribeResult {
  bool success = false;
  std::string text;
  std::string error;
};

/** Thread-safe cancellation token capable of aborting an in-flight HTTP request. */
class OnlineCancelToken {
 public:
  void cancel();
  bool isCancelled() const { return cancelled_.load(std::memory_order_acquire); }

  void setAbortCallback(std::function<void()> cb);
  void clearAbortCallback();

 private:
  std::atomic<bool> cancelled_{false};
  std::mutex mutex_;
  std::function<void()> abortCb_;
};

struct HttpJsonResponse {
  bool transportOk = false;
  int statusCode = 0;
  std::string body;
  std::string error;
};

/** Cross-platform HTTP GET/POST JSON helper shared by online ASR and AI voice polish. */
HttpJsonResponse httpJsonRequest(
    std::string_view method,
    const std::string &url,
    const std::string &apiKey,
    const std::string &jsonBody,
    uint32_t readTimeoutMs,
    const std::shared_ptr<OnlineCancelToken> &cancelToken = nullptr);

class OnlineAsrClient {
 public:
  static OnlineAsrTestResult testConnection(const OnlineAsrConfig &config);
  static OnlineAsrTranscribeResult transcribe(
      const OnlineAsrConfig &config,
      const std::vector<uint8_t> &wavBytes,
      std::string_view languageHint,
      const std::shared_ptr<OnlineCancelToken> &cancelToken = nullptr);
};

}  // namespace zg::speech

#endif  // ZG_SPEECH_ONLINE_ASR_H_
