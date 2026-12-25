// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.speech

import android.os.SystemClock
import android.util.Log
import dev.yunluo.zheguang.core.VoicePolishPolicy
import dev.yunluo.zheguang.core.VoicePolishPreset
import dev.yunluo.zheguang.core.VoicePolishProvider
import java.net.HttpURLConnection
import java.net.URI
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/** Android 侧 AI 语音润色配置。 */
data class VoicePolishConfig(
    val enabled: Boolean = false,
    val provider: VoicePolishProvider = VoicePolishProvider.DEFAULT,
    val apiKey: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val preset: VoicePolishPreset = VoicePolishPreset.DEFAULT,
    val customPrompt: String = "",
) {
    fun effectiveApiKey(): String = apiKey.trim()

    fun effectiveBaseUrl(): String =
        baseUrl.trim().ifEmpty { provider.defaultUrl }.trimEnd('/')

    fun effectiveModel(): String =
        model.trim().ifEmpty { provider.defaultModel }

    fun effectiveSystemPrompt(): String =
        VoicePolishPolicy.resolveSystemPrompt(preset, customPrompt)

    fun isConfigured(): Boolean {
        val url = effectiveBaseUrl()
        val validScheme = url.startsWith("http://") || url.startsWith("https://")
        if (!validScheme) return false
        if (provider.requiresApiKey && effectiveApiKey().isBlank()) return false
        if (effectiveModel().isBlank()) return false
        return true
    }

    fun endpointKey(): String = "${effectiveBaseUrl()}|${effectiveModel()}"
}

data class VoicePolishTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String,
)

/** OpenAI 兼容 Chat Completions 语音润色客户端（同步阻塞，必须在后台线程调用；失败自动回退原文）。 */
object VoicePolishClient {

    private const val TAG = "ZgVoicePolish"
    private const val CONNECT_TIMEOUT_MS = 6_000

    private val noTemperatureEndpoints = Collections.synchronizedSet(HashSet<String>())
    private val noThinkingOffEndpoints = Collections.synchronizedSet(HashSet<String>())
    private val noMaxTokensEndpoints = Collections.synchronizedSet(HashSet<String>())

    /** 润色语音定稿文本；跳过/未配置/取消/网络失败/输出未通过护栏时直接返回原文本。 */
    fun polish(
        config: VoicePolishConfig,
        text: String,
        cancelFlag: AtomicBoolean? = null,
        onConnectionOpened: ((HttpURLConnection) -> Unit)? = null,
        protectedTerms: List<String> = emptyList(),
        precedingContext: String = "",
    ): String {
        if (!config.enabled || !config.isConfigured()) return text
        if (VoicePolishPolicy.shouldSkip(text, config.preset)) return text
        if (cancelFlag?.get() == true) return text

        val started = SystemClock.elapsedRealtime()
        val result = requestOnce(
            config = config,
            text = text,
            readTimeoutMs = VoicePolishPolicy.estimateReadTimeoutMs(text.length),
            cancelFlag = cancelFlag,
            onConnectionOpened = onConnectionOpened,
            allowRetry = true,
            protectedTerms = protectedTerms,
            precedingContext = precedingContext,
        )
        return result.fold(
            onSuccess = { polished ->
                val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
                if (polished != text) {
                    Log.i(TAG, "voice polished (${elapsed}ms): '$text' -> '$polished'")
                }
                polished
            },
            onFailure = { err ->
                Log.w(TAG, "voice polish fallback to ASR text: ${err.message}")
                text
            },
        )
    }

    /** 设置页「测试连接」：发送一条带口吃的测试句，验证鉴权、模型与返回链路。 */
    fun testConnection(config: VoicePolishConfig): VoicePolishTestResult {
        if (!config.isConfigured()) {
            return VoicePolishTestResult(
                success = false,
                latencyMs = 0L,
                message = "请先填写完整的接口地址、模型与 API 密钥",
            )
        }
        val started = SystemClock.elapsedRealtime()
        val sample = "就是那个 嗯 今天测试一下语音润色功能"
        val res = requestOnce(
            config = config.copy(enabled = true),
            text = sample,
            readTimeoutMs = 12_000,
            cancelFlag = null,
            onConnectionOpened = null,
            allowRetry = true,
        )
        val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
        return res.fold(
            onSuccess = { out ->
                VoicePolishTestResult(true, elapsed, "连接成功（${elapsed}ms）：$out")
            },
            onFailure = { err ->
                VoicePolishTestResult(false, elapsed, err.message ?: "连接失败")
            },
        )
    }

    private fun isDeepSeekHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "api.deepseek.com" || host.endsWith(".deepseek.com")
    }

    private fun requestOnce(
        config: VoicePolishConfig,
        text: String,
        readTimeoutMs: Int,
        cancelFlag: AtomicBoolean?,
        onConnectionOpened: ((HttpURLConnection) -> Unit)?,
        allowRetry: Boolean,
        protectedTerms: List<String> = emptyList(),
        precedingContext: String = "",
    ): Result<String> {
        var conn: HttpURLConnection? = null
        try {
            if (cancelFlag?.get() == true) return Result.failure(IllegalStateException("已取消"))
            val url = VoicePolishPolicy.resolveChatCompletionsUrl(config.effectiveBaseUrl())
            if (url.isEmpty()) return Result.failure(IllegalStateException("接口地址为空"))
            val model = config.effectiveModel()
            if (model.isBlank()) return Result.failure(IllegalStateException("模型名称为空"))

            val endpointKey = "${config.effectiveBaseUrl()}|$model"
            val includeTemp = !noTemperatureEndpoints.contains(endpointKey)
            val includeThinkingOff = !noThinkingOffEndpoints.contains(endpointKey)
            val includeMaxTokens = !noMaxTokensEndpoints.contains(endpointKey)
            val isDeepSeek = isDeepSeekHost(url)

            val payload = JSONObject().apply {
                put("model", model)
                put("stream", false)
                put(
                    "messages",
                    JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", config.effectiveSystemPrompt()))
                        put(
                            JSONObject().put("role", "user").put(
                                "content",
                                VoicePolishPolicy.buildUserMessage(text, protectedTerms, precedingContext),
                            ),
                        )
                    },
                )
                if (includeMaxTokens) {
                    put("max_tokens", VoicePolishPolicy.estimateMaxTokens(text.length, config.preset))
                }
                if (includeThinkingOff) {
                    if (isDeepSeek) {
                        put("thinking", JSONObject().put("type", "disabled"))
                    } else {
                        put("enable_thinking", false)
                        put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
                    }
                }
                if (includeTemp) {
                    put("temperature", 0.05)
                }
            }

            conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doInput = true
                doOutput = true
                useCaches = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                val key = config.effectiveApiKey()
                if (key.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $key")
                }
            }
            onConnectionOpened?.invoke(conn)
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (cancelFlag?.get() == true) return Result.failure(IllegalStateException("已取消"))

            val status = conn.responseCode
            if (status !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (allowRetry && (status == 400 || status == 404 || status == 422)) {
                    val lowerErr = errBody.lowercase()
                    var retryable = false
                    if (includeThinkingOff && (
                            lowerErr.contains("thinking") ||
                                lowerErr.contains("chat_template_kwargs") ||
                                lowerErr.contains("extra_forbidden") ||
                                lowerErr.contains("unknown field") ||
                                lowerErr.contains("unrecognized")
                            )
                    ) {
                        noThinkingOffEndpoints.add(endpointKey)
                        retryable = true
                    }
                    if (includeTemp && lowerErr.contains("temperature")) {
                        noTemperatureEndpoints.add(endpointKey)
                        retryable = true
                    }
                    if (includeMaxTokens && lowerErr.contains("max_tokens")) {
                        noMaxTokensEndpoints.add(endpointKey)
                        retryable = true
                    }
                    if (retryable) {
                        conn.disconnect()
                        conn = null
                        return requestOnce(
                            config = config,
                            text = text,
                            readTimeoutMs = readTimeoutMs,
                            cancelFlag = cancelFlag,
                            onConnectionOpened = onConnectionOpened,
                            allowRetry = false,
                            protectedTerms = protectedTerms,
                            precedingContext = precedingContext,
                        )
                    }
                }
                return Result.failure(IllegalStateException(formatHttpError(status, errBody, config.effectiveApiKey())))
            }

            val respBody = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(respBody)
            if (root.has("error") && !root.isNull("error")) {
                return Result.failure(IllegalStateException(formatHttpError(status, respBody, config.effectiveApiKey())))
            }
            val choice = root.optJSONArray("choices")?.optJSONObject(0)
                ?: return Result.failure(IllegalStateException("接口未返回润色结果"))
            val finishReason = choice.optString("finish_reason", "")
            val rawContent = choice.optJSONObject("message")?.optString("content").orEmpty()
            val cleaned = VoicePolishPolicy.sanitizeAndValidate(
                rawOutput = rawContent,
                originalText = text,
                finishReason = finishReason,
                preset = config.preset,
            ) ?: return Result.failure(IllegalStateException("润色输出未通过安全校验"))
            return Result.success(cleaned)
        } catch (t: Throwable) {
            return Result.failure(IllegalStateException(maskSecret(t.message ?: t.javaClass.simpleName, config.effectiveApiKey())))
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun maskSecret(text: String, secret: String): String {
        val s = secret.trim()
        return if (s.length >= 6) text.replace(s, "***") else text
    }

    private fun formatHttpError(status: Int, body: String, secret: String): String {
        val snippet = runCatching {
            val obj = JSONObject(body.trim())
            val errObj = obj.optJSONObject("error")
            errObj?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
                ?: obj.optString("detail").takeIf { it.isNotBlank() }
                ?: ""
        }.getOrDefault("").let { maskSecret(it, secret).take(100) }
        return when (status) {
            401, 403 -> if (snippet.isEmpty()) "认证失败（HTTP $status），请检查 API 密钥" else "认证失败（HTTP $status）：$snippet"
            404 -> if (snippet.isEmpty()) "接口地址或模型不存在（HTTP 404）" else "接口地址或模型不存在（HTTP 404）：$snippet"
            429 -> "请求过于频繁或额度不足（HTTP 429）"
            else -> if (snippet.isEmpty()) "请求失败（HTTP $status）" else "请求失败（HTTP $status）：$snippet"
        }
    }
}
