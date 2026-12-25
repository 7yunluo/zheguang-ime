// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_SPEECH_VOICE_POLISH_H_
#define ZG_SPEECH_VOICE_POLISH_H_

#include <cstdint>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

#include "core/settings.h"
#include "json_util.h"
#include "online_asr.h"

namespace zg::speech {

/** AI 语音润色云端服务商预设（与 Android VoicePolishCore.kt 1:1 对齐）。 */
struct VoicePolishProviderInfo {
  std::string id;
  std::string label;
  std::string defaultUrl;
  std::string defaultModel;
  bool requiresApiKey = true;
};

/** 返回可用的 AI 润色云端服务商列表。 */
const std::vector<VoicePolishProviderInfo> &allVoicePolishProviders();
const VoicePolishProviderInfo &defaultVoicePolishProvider();
const VoicePolishProviderInfo &findVoicePolishProvider(std::string_view id);

/** AI 语音润色风格预设。 */
struct VoicePolishPresetInfo {
  const char *id;
  const char *label;
  const char *summary;
  const char *systemPrompt;
};

const std::vector<VoicePolishPresetInfo> &allVoicePolishPresets();
const VoicePolishPresetInfo &findVoicePolishPreset(std::string_view id);

/** 语音润色请求构造与安全护栏（纯函数，双端 1:1 对齐）。 */
struct VoicePolishPolicy {
  static bool shouldSkip(std::string_view text, std::string_view presetId);
  static std::string resolveSystemPrompt(std::string_view presetId,
                                         std::string_view customPrompt);
  static std::string buildUserMessage(
      std::string_view text,
      const std::vector<std::string> &protectedTerms = {},
      std::string_view precedingContext = {});
  static uint32_t estimateReadTimeoutMs(size_t textCodepointLen);
  static int estimateMaxTokens(size_t textCodepointLen, std::string_view presetId);
  static std::string resolveChatCompletionsUrl(std::string_view baseOrFullUrl);
  static std::optional<std::string> sanitizeAndValidate(
      std::string_view rawOutput,
      std::string_view originalText,
      std::string_view finishReason,
      std::string_view presetId);
  static size_t utf8CodepointLength(std::string_view text);
};

struct VoicePolishConfig {
  bool enabled = false;
  std::string providerId;
  std::string apiKey;
  std::string baseUrl;
  std::string model;
  std::string presetId = "cleanup";
  std::string customPrompt;

  static VoicePolishConfig fromSettings(const zg::Settings &settings);
  static VoicePolishConfig fromJson(const JsonValue &obj, const VoicePolishConfig &fallback = {});

  const VoicePolishProviderInfo &provider() const;
  std::string effectiveApiKey() const;
  std::string effectiveBaseUrl() const;
  std::string effectiveModel() const;
  std::string effectiveSystemPrompt() const;
  bool isConfigured() const;
  bool isZh2En() const;
};

struct VoicePolishTestResult {
  bool success = false;
  int64_t latencyMs = 0;
  std::string text;
  std::string message;
};

class VoicePolishClient {
 public:
  /** 润色语音定稿文本；跳过/未配置/取消/网络失败/输出未通过护栏时直接返回原文本。 */
  static std::string polish(
      const VoicePolishConfig &config,
      const std::string &text,
      const std::shared_ptr<OnlineCancelToken> &cancelToken = nullptr,
      const std::vector<std::string> &protectedTerms = {},
      std::string_view precedingContext = {});

  /** 测试润色接口连接与模型返回。 */
  static VoicePolishTestResult testConnection(
      const VoicePolishConfig &config,
      const std::shared_ptr<OnlineCancelToken> &cancelToken = nullptr);
};

}  // namespace zg::speech

#endif  // ZG_SPEECH_VOICE_POLISH_H_
