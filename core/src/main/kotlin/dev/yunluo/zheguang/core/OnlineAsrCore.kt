package dev.yunluo.zheguang.core

import java.io.ByteArrayOutputStream

/** 在线语音识别请求体格式。 */
enum class OnlineAsrRequestFormat(val code: String, val label: String) {
    MULTIPART("multipart", "Multipart 表单（OpenAI Whisper 兼容）"),
    JSON("json", "JSON 请求体（Base64 音频）"),
    ;

    companion object {
        fun of(code: String?): OnlineAsrRequestFormat =
            entries.firstOrNull { it.code == code } ?: MULTIPART
    }
}

/** 在线语音识别 JSON 请求体模板常量。 */
object OnlineAsrJsonBodies {
    const val DASHSCOPE_COMPAT_ASR =
        """{"model":"{{model}}","messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}}]}]}"""

    const val DASHSCOPE_NATIVE_ASR =
        """{"model":"{{model}}","input":{"messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}}]}]},"parameters":{"format":"wav"}}"""

    const val DASHSCOPE_NATIVE_OMNI =
        """{"model":"{{model}}","input":{"messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}},{"type":"text","text":"请准确转写这段音频中的语音内容，只输出转写文本。"}]}]},"parameters":{"format":"wav"}}"""

    const val DASHSCOPE_COMPAT_OMNI =
        """{"model":"{{model}}","messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}},{"type":"text","text":"请准确转写这段音频中的语音内容，只输出转写文本。"}]}]}"""

    const val OPENAI_CHAT_AUDIO =
        """{"model":"{{model}}","messages":[{"role":"user","content":[{"type":"text","text":"请准确转写这段音频中的语音内容，只输出转写文本。"},{"type":"input_audio","input_audio":{"data":"{{audio_base64}}","format":"wav"}}]}]}"""

    const val GEMINI_GENERATE_CONTENT =
        """{"contents":[{"parts":[{"text":"请准确转写这段音频中的语音内容，只输出转写文本。"},{"inline_data":{"mime_type":"audio/wav","data":"{{audio_base64}}"}}]}]}"""

    const val CUSTOM_DEFAULT =
        """{"model":"{{model}}","audio":"{{audio_base64}}","language":"{{language}}"}"""

    val allBuiltIn: Set<String> = setOf(
        DASHSCOPE_COMPAT_ASR,
        DASHSCOPE_NATIVE_ASR,
        DASHSCOPE_NATIVE_OMNI,
        DASHSCOPE_COMPAT_OMNI,
        OPENAI_CHAT_AUDIO,
        GEMINI_GENERATE_CONTENT,
        CUSTOM_DEFAULT,
    )
}

/** 常用在线语音识别服务商预设。 */
enum class OnlineAsrPreset(
    val id: String,
    val label: String,
    val defaultUrl: String,
    val defaultModel: String,
    val defaultFormat: OnlineAsrRequestFormat,
    val defaultJsonBody: String,
    val defaultResponsePath: String,
    val requiresApiKey: Boolean,
) {
    OPENAI(
        id = "openai",
        label = "OpenAI",
        defaultUrl = "https://api.openai.com/v1/audio/transcriptions",
        defaultModel = "gpt-4o-mini-transcribe",
        defaultFormat = OnlineAsrRequestFormat.MULTIPART,
        defaultJsonBody = "",
        defaultResponsePath = "text",
        requiresApiKey = true,
    ),
    GROQ(
        id = "groq",
        label = "Groq",
        defaultUrl = "https://api.groq.com/openai/v1/audio/transcriptions",
        defaultModel = "whisper-large-v3-turbo",
        defaultFormat = OnlineAsrRequestFormat.MULTIPART,
        defaultJsonBody = "",
        defaultResponsePath = "text",
        requiresApiKey = true,
    ),
    SILICONFLOW(
        id = "siliconflow",
        label = "硅基流动 SiliconFlow",
        defaultUrl = "https://api.siliconflow.cn/v1/audio/transcriptions",
        defaultModel = "FunAudioLLM/SenseVoiceSmall",
        defaultFormat = OnlineAsrRequestFormat.MULTIPART,
        defaultJsonBody = "",
        defaultResponsePath = "text",
        requiresApiKey = true,
    ),
    DASHSCOPE(
        id = "dashscope",
        label = "阿里百炼 DashScope",
        defaultUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
        defaultModel = "qwen3-asr-flash",
        defaultFormat = OnlineAsrRequestFormat.JSON,
        defaultJsonBody = OnlineAsrJsonBodies.DASHSCOPE_COMPAT_ASR,
        defaultResponsePath = "choices[0].message.content",
        requiresApiKey = true,
    ),
    QWEN_TOKEN_PLAN(
        id = "qwen_token_plan",
        label = "千问 Token Plan",
        defaultUrl = "https://token-plan.maas.qianwenaiapi.com/api/v1/services/aigc/multimodal-generation/generation",
        defaultModel = "qwen-audio-3.0-asr-flash",
        defaultFormat = OnlineAsrRequestFormat.JSON,
        defaultJsonBody = OnlineAsrJsonBodies.DASHSCOPE_NATIVE_ASR,
        defaultResponsePath = "text",
        requiresApiKey = true,
    ),
    CUSTOM(
        id = "custom",
        label = "自定义接口",
        defaultUrl = "",
        defaultModel = "",
        defaultFormat = OnlineAsrRequestFormat.MULTIPART,
        defaultJsonBody = OnlineAsrJsonBodies.CUSTOM_DEFAULT,
        defaultResponsePath = "text",
        requiresApiKey = false,
    ),
    ;

    companion object {
        val DEFAULT = OPENAI

        fun of(id: String?): OnlineAsrPreset = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** 根据模型名称与接口地址推导出的推荐请求模板。 */
data class OnlineAsrTemplateMatch(
    val label: String,
    val format: OnlineAsrRequestFormat,
    val jsonBodyTemplate: String,
    val responsePath: String,
    val suggestedUrl: String? = null,
    val replacePresetDefaultUrl: Boolean = false,
    val suggestedModel: String? = null,
    val replacePresetDefaultModel: Boolean = false,
) {
    /** 当前已存模板是否与推荐模板明显冲突（避免误伤用户对同一协议手工追加的可选参数）。 */
    fun isClearlyMismatched(
        currentFormat: OnlineAsrRequestFormat,
        currentJsonBody: String,
        currentResponsePath: String,
    ): Boolean {
        if (format != currentFormat) return true
        if (responsePath.trim() != currentResponsePath.trim()) return true
        if (format == OnlineAsrRequestFormat.JSON) {
            val trimmedBody = currentJsonBody.trim()
            if (trimmedBody.isEmpty()) return true
            if (trimmedBody != jsonBodyTemplate.trim() && trimmedBody in OnlineAsrJsonBodies.allBuiltIn) {
                return true
            }
        }
        return false
    }
}

/** 按模型名称与接口地址自动匹配对应的在线语音请求格式、JSON 模板与响应路径。 */
object OnlineAsrModelTemplates {

    private val presetDefaultUrls: Set<String> =
        OnlineAsrPreset.entries.mapNotNull { it.defaultUrl.trim().takeIf(String::isNotEmpty) }.toSet()

    private val presetDefaultModels: Set<String> =
        OnlineAsrPreset.entries.mapNotNull { it.defaultModel.trim().takeIf(String::isNotEmpty) }.toSet()

    fun isPresetDefaultUrl(url: String): Boolean = url.trim() in presetDefaultUrls

    fun isPresetDefaultModel(model: String): Boolean = model.trim() in presetDefaultModels

    fun match(model: String, url: String = ""): OnlineAsrTemplateMatch? {
        val m = model.trim().lowercase()
        val u = url.trim().lowercase()
        val isTokenPlanHost = u.contains("token-plan.maas.")
        val isNativeMultimodalUrl = u.contains("/multimodal-generation/generation")
        val isTranscriptionsUrl = u.endsWith("/audio/transcriptions") ||
            u.endsWith("/audio/translations") ||
            u.contains("/audio/transcriptions?") ||
            u.contains("/audio/translations?")
        val isChatCompletionsUrl = u.endsWith("/chat/completions") || u.contains("/chat/completions?")
        val isGeminiNativeUrl = u.contains("generativelanguage.googleapis.com") || u.contains(":generatecontent")

        // 1. 千问 Token Plan / 原生多模态 ASR 模型（如 qwen-audio-3.0-asr-flash）
        if (m.startsWith("qwen-audio-3") || (m.contains("qwen-audio") && m.contains("asr"))) {
            val respPath = if (isNativeMultimodalUrl && u.contains("aliyuncs.com") && !isTokenPlanHost) {
                "output.choices[0].message.content"
            } else {
                "text"
            }
            return OnlineAsrTemplateMatch(
                label = "千问原生多模态 ASR",
                format = OnlineAsrRequestFormat.JSON,
                jsonBodyTemplate = OnlineAsrJsonBodies.DASHSCOPE_NATIVE_ASR,
                responsePath = respPath,
                suggestedUrl = OnlineAsrPreset.QWEN_TOKEN_PLAN.defaultUrl,
                replacePresetDefaultUrl = true,
            )
        }

        // 2. 阿里百炼 Qwen3-ASR / Qwen-ASR 系列
        if (m.startsWith("qwen3-asr") || m.startsWith("qwen-asr") || m.contains("/qwen3-asr") || m.contains("/qwen-asr")) {
            return when {
                isTranscriptionsUrl -> OnlineAsrTemplateMatch(
                    label = "OpenAI Whisper 表单",
                    format = OnlineAsrRequestFormat.MULTIPART,
                    jsonBodyTemplate = "",
                    responsePath = "text",
                )
                isNativeMultimodalUrl || isTokenPlanHost -> OnlineAsrTemplateMatch(
                    label = if (isTokenPlanHost) "千问 Token Plan 原生多模态" else "千问原生多模态 ASR",
                    format = OnlineAsrRequestFormat.JSON,
                    jsonBodyTemplate = OnlineAsrJsonBodies.DASHSCOPE_NATIVE_ASR,
                    responsePath = if (isTokenPlanHost) "text" else "output.choices[0].message.content",
                    suggestedModel = if (isTokenPlanHost) OnlineAsrPreset.QWEN_TOKEN_PLAN.defaultModel else null,
                    replacePresetDefaultModel = isTokenPlanHost,
                )
                else -> OnlineAsrTemplateMatch(
                    label = "阿里百炼兼容 Chat 模式",
                    format = OnlineAsrRequestFormat.JSON,
                    jsonBodyTemplate = OnlineAsrJsonBodies.DASHSCOPE_COMPAT_ASR,
                    responsePath = "choices[0].message.content",
                    suggestedUrl = OnlineAsrPreset.DASHSCOPE.defaultUrl,
                    replacePresetDefaultUrl = false,
                )
            }
        }

        // 3. Qwen Omni / Qwen2-Audio 通用音频多模态模型
        if (m.contains("qwen") && (m.contains("omni") || m.contains("qwen2-audio") || m.contains("qwen-audio"))) {
            return if (isNativeMultimodalUrl || isTokenPlanHost) {
                OnlineAsrTemplateMatch(
                    label = "千问原生多模态转写",
                    format = OnlineAsrRequestFormat.JSON,
                    jsonBodyTemplate = OnlineAsrJsonBodies.DASHSCOPE_NATIVE_OMNI,
                    responsePath = if (isTokenPlanHost) "text" else "output.choices[0].message.content",
                )
            } else {
                OnlineAsrTemplateMatch(
                    label = "千问多模态 Chat 转写",
                    format = OnlineAsrRequestFormat.JSON,
                    jsonBodyTemplate = OnlineAsrJsonBodies.DASHSCOPE_COMPAT_OMNI,
                    responsePath = "choices[0].message.content",
                )
            }
        }

        // 4. OpenAI Chat Audio 模型（gpt-4o-audio-preview / gpt-4o-mini-audio-preview / gpt-audio）
        if ((m.contains("gpt-4o") && m.contains("audio")) || m.startsWith("gpt-audio") || m.contains("/gpt-audio")) {
            return OnlineAsrTemplateMatch(
                label = "OpenAI Chat Audio",
                format = OnlineAsrRequestFormat.JSON,
                jsonBodyTemplate = OnlineAsrJsonBodies.OPENAI_CHAT_AUDIO,
                responsePath = "choices[0].message.content",
            )
        }

        // 5. Gemini 多模态模型或 Google 原生 generateContent 接口
        if (isGeminiNativeUrl) {
            return OnlineAsrTemplateMatch(
                label = "Gemini 原生接口",
                format = OnlineAsrRequestFormat.JSON,
                jsonBodyTemplate = OnlineAsrJsonBodies.GEMINI_GENERATE_CONTENT,
                responsePath = "candidates[0].content.parts[0].text",
            )
        }
        if (m.startsWith("gemini-") || m.contains("/gemini-")) {
            return OnlineAsrTemplateMatch(
                label = "OpenAI 兼容多模态音频",
                format = OnlineAsrRequestFormat.JSON,
                jsonBodyTemplate = OnlineAsrJsonBodies.OPENAI_CHAT_AUDIO,
                responsePath = "choices[0].message.content",
            )
        }

        // 6. 标准 OpenAI Whisper Multipart 表单模型
        if (isMultipartAsrModel(m)) {
            return OnlineAsrTemplateMatch(
                label = "OpenAI Whisper 表单",
                format = OnlineAsrRequestFormat.MULTIPART,
                jsonBodyTemplate = "",
                responsePath = "text",
            )
        }

        // 7. 未识别模型名时按接口地址路径兜底匹配
        return when {
            isNativeMultimodalUrl || isTokenPlanHost -> OnlineAsrTemplateMatch(
                label = if (isTokenPlanHost) "千问 Token Plan 原生多模态" else "千问原生多模态 ASR",
                format = OnlineAsrRequestFormat.JSON,
                jsonBodyTemplate = OnlineAsrJsonBodies.DASHSCOPE_NATIVE_ASR,
                responsePath = if (isTokenPlanHost) "text" else "output.choices[0].message.content",
                suggestedModel = if (isTokenPlanHost) OnlineAsrPreset.QWEN_TOKEN_PLAN.defaultModel else null,
                replacePresetDefaultModel = isTokenPlanHost,
            )
            isTranscriptionsUrl -> OnlineAsrTemplateMatch(
                label = "OpenAI Whisper 表单",
                format = OnlineAsrRequestFormat.MULTIPART,
                jsonBodyTemplate = "",
                responsePath = "text",
            )
            isChatCompletionsUrl -> OnlineAsrTemplateMatch(
                label = "Chat Completions 多模态音频",
                format = OnlineAsrRequestFormat.JSON,
                jsonBodyTemplate = OnlineAsrJsonBodies.DASHSCOPE_COMPAT_ASR,
                responsePath = "choices[0].message.content",
            )
            else -> null
        }
    }

    private fun isMultipartAsrModel(lowerModel: String): Boolean {
        if (lowerModel.isEmpty()) return false
        return lowerModel.contains("whisper") ||
            lowerModel.contains("transcribe") ||
            lowerModel.contains("sensevoice") ||
            lowerModel.contains("telespeech") ||
            lowerModel.contains("paraformer") ||
            lowerModel.contains("glm-asr") ||
            lowerModel.contains("voxtral") ||
            lowerModel.contains("fun-asr") ||
            lowerModel.contains("funasr")
    }
}

/** PCM16 单声道音频转标准 RIFF/WAVE 字节数组。 */
object WavEncoder {

    fun encodePcm16Mono(pcm: ByteArray, sampleRate: Int = 16_000): ByteArray {
        val dataLen = pcm.size and 1.inv()
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val totalDataLen = 36 + dataLen

        val out = ByteArrayOutputStream(44 + dataLen)
        out.writeAscii("RIFF")
        out.writeIntLE(totalDataLen)
        out.writeAscii("WAVE")
        out.writeAscii("fmt ")
        out.writeIntLE(16) // PCM subchunk size
        out.writeShortLE(1) // PCM format
        out.writeShortLE(channels)
        out.writeIntLE(sampleRate)
        out.writeIntLE(byteRate)
        out.writeShortLE(blockAlign)
        out.writeShortLE(bitsPerSample)
        out.writeAscii("data")
        out.writeIntLE(dataLen)
        if (dataLen > 0) {
            out.write(pcm, 0, dataLen)
        }
        return out.toByteArray()
    }

    private const val PROBE_SPEECH_RESOURCE = "/asr_probe.wav"

    private val cachedProbeSpeechWav: ByteArray by lazy {
        val bytes = WavEncoder::class.java.getResourceAsStream(PROBE_SPEECH_RESOURCE)?.use { it.readBytes() }
        if (bytes != null && bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()
        ) {
            bytes
        } else {
            silenceWav(durationMs = 1000, sampleRate = 16_000)
        }
    }

    /** 返回用于连接检测的真实短语音 WAV（16 kHz 单声道 PCM16），避免拒收纯静音的 ASR 接口误报 400。 */
    fun probeSpeechWav(): ByteArray = cachedProbeSpeechWav.copyOf()

    /** 生成静音 WAV（用于单测或占位）。 */
    fun silenceWav(durationMs: Int = 500, sampleRate: Int = 16_000): ByteArray {
        val samples = (sampleRate * durationMs.coerceAtLeast(100)) / 1000
        return encodePcm16Mono(ByteArray(samples * 2), sampleRate)
    }

    private fun ByteArrayOutputStream.writeAscii(s: String) {
        for (ch in s) write(ch.code)
    }

    private fun ByteArrayOutputStream.writeIntLE(v: Int) {
        write(v and 0xFF)
        write((v ushr 8) and 0xFF)
        write((v ushr 16) and 0xFF)
        write((v ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeShortLE(v: Int) {
        write(v and 0xFF)
        write((v ushr 8) and 0xFF)
    }
}

/** 渲染自定义 JSON 请求体模板，保证占位符替换后的 JSON 字符串合法。 */
object OnlineAsrTemplate {

    fun renderJsonBody(
        template: String,
        model: String,
        audioBase64: String,
        language: String,
        prompt: String,
    ): String {
        return template
            .replace("{{model}}", escapeJson(model))
            .replace("{{audio_base64}}", escapeJson(audioBase64))
            .replace("{{language}}", escapeJson(language))
            .replace("{{prompt}}", escapeJson(prompt))
    }

    fun escapeJson(value: String): String {
        if (value.isEmpty()) return ""
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }
}

/** JSON 路径令牌，支持 `a.b[0].c` 形式。 */
sealed interface JsonPathToken {
    data class Key(val name: String) : JsonPathToken
    data class Index(val index: Int) : JsonPathToken
}

object JsonPathParser {

    fun parse(path: String): List<JsonPathToken> {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return emptyList()
        val tokens = mutableListOf<JsonPathToken>()
        var i = 0
        val keyBuf = StringBuilder()

        fun flushKey() {
            if (keyBuf.isNotEmpty()) {
                tokens += JsonPathToken.Key(keyBuf.toString())
                keyBuf.setLength(0)
            }
        }

        while (i < trimmed.length) {
            when (val ch = trimmed[i]) {
                '.' -> {
                    flushKey()
                    i++
                }
                '[' -> {
                    flushKey()
                    val close = trimmed.indexOf(']', i + 1)
                    if (close < 0) {
                        keyBuf.append(trimmed.substring(i))
                        break
                    }
                    val idxText = trimmed.substring(i + 1, close).trim()
                    val idx = idxText.toIntOrNull()
                    if (idx != null && idx >= 0) {
                        tokens += JsonPathToken.Index(idx)
                    } else if (idxText.isNotEmpty()) {
                        tokens += JsonPathToken.Key(idxText.removeSurrounding("\"").removeSurrounding("'"))
                    }
                    i = close + 1
                }
                else -> {
                    keyBuf.append(ch)
                    i++
                }
            }
        }
        flushKey()
        return tokens
    }
}

/** 在线语音识别响应解析、无语音 400 兼容与错误文案提取。 */
object OnlineAsrResponse {

    private val ERROR_KEYS = setOf(
        "error",
        "err",
        "errcode",
        "err_code",
        "error_code",
        "code",
        "message",
        "msg",
        "detail",
        "errors",
    )

    /**
     * 部分网关（如千问 Token Plan 的 qwen-audio-3.0-asr-flash）在音频不含语音时返回 HTTP 400，
     * 响应体为空转写骨架（例如 `{"sentence":{"text":"","words":[],"sentence_end":false},"text":"","request_id":"..."}`），
     * 不含任何错误字段。此时应视为空识别结果而非请求故障，同时绝不放过真正的 400 参数/格式错误。
     */
    fun isEmptySpeechHttp400(statusCode: Int, body: String): Boolean {
        if (statusCode != 400) return false
        val root = MiniJson.parse(body.trim()) as? Map<*, *> ?: return false
        if (root.isEmpty()) return false
        if (hasErrorField(root)) return false

        val topText = root["text"] as? String
        val sentence = root["sentence"] as? Map<*, *>
        val sentenceText = sentence?.get("text") as? String
        val sentenceWords = sentence?.get("words") as? List<*>
        val requestId = root["request_id"] as? String
        val topWords = root["words"] as? List<*>

        if (topText == "" && (sentenceText == "" || !requestId.isNullOrBlank() || topWords?.isEmpty() == true)) {
            return true
        }
        if (sentenceText == "" && sentenceWords?.isEmpty() == true) {
            return true
        }
        val output = root["output"] as? Map<*, *>
        if (output != null && !hasErrorField(output)) {
            if (output["text"] == "") return true
            val choices = output["choices"] as? List<*>
            val firstChoice = choices?.firstOrNull() as? Map<*, *>
            val message = firstChoice?.get("message") as? Map<*, *>
            val content = message?.get("content")
            if (content == "" || (content is List<*> && content.isEmpty())) return true
        }
        return false
    }

    fun extractTextByPath(
        body: String,
        path: String,
        allowEmptyResult: Boolean,
    ): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) {
            if (allowEmptyResult) return ""
            error("服务端返回空响应")
        }
        val tokens = JsonPathParser.parse(path)
        if (tokens.isEmpty()) return trimmed

        val root = MiniJson.parse(trimmed)
        if (root == null) {
            if (allowEmptyResult) return trimmed
            error("响应不是有效的 JSON 格式")
        }

        var cur: Any? = root
        for (token in tokens) {
            cur = when (token) {
                is JsonPathToken.Key -> (cur as? Map<*, *>)?.get(token.name)
                is JsonPathToken.Index -> (cur as? List<*>)?.getOrNull(token.index)
            }
            if (cur == null || cur === MiniJson.NullValue) {
                error("响应解析失败：未找到路径 ${path.trim()}")
            }
        }
        return formatExtractedValue(cur)
    }

    fun extractErrorMessage(body: String, secret: String = ""): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return ""
        val root = MiniJson.parse(trimmed) as? Map<*, *>
        val raw = if (root == null) {
            if (trimmed.startsWith("<")) "" else trimmed.lineSequence().firstOrNull().orEmpty()
        } else {
            val errObj = root["error"] as? Map<*, *>
            stringField(errObj, "message")
                .ifBlank { stringField(errObj, "code") }
                .ifBlank { stringField(root, "error") }
                .ifBlank { stringField(root, "message") }
                .ifBlank { stringField(root, "msg") }
                .ifBlank { stringField(root, "detail") }
                .ifBlank { stringField(root, "code") }
        }
        val singleLine = raw.lineSequence().firstOrNull().orEmpty().trim()
        val masked = maskSecret(singleLine, secret)
        return masked.take(120)
    }

    fun formatHttpError(statusCode: Int, detail: String): String = when (statusCode) {
        401, 403 -> "认证失败（HTTP $statusCode）${if (detail.isNotEmpty()) "：$detail" else "，请检查 API Key"}"
        404 -> "接口地址或模型不存在（HTTP 404）${if (detail.isNotEmpty()) "：$detail" else "，请检查请求 URL 与模型名称"}"
        429 -> "请求过于频繁或额度不足（HTTP 429）${if (detail.isNotEmpty()) "：$detail" else ""}"
        else -> "请求失败（HTTP $statusCode）${if (detail.isNotEmpty()) "：$detail" else ""}"
    }

    private fun hasErrorField(map: Map<*, *>): Boolean {
        for (key in ERROR_KEYS) {
            if (!map.containsKey(key)) continue
            val value = map[key]
            if (value == null || value === MiniJson.NullValue) continue
            when (value) {
                is String -> if (value.isNotBlank()) return true
                is Number -> if (value.toDouble() != 0.0) return true
                is Boolean -> if (value) return true
                is Collection<*> -> if (value.isNotEmpty()) return true
                is Map<*, *> -> if (value.isNotEmpty()) return true
                else -> return true
            }
        }
        return false
    }

    private fun formatExtractedValue(value: Any?): String = when (value) {
        null, MiniJson.NullValue -> ""
        is String -> value
        is List<*> -> {
            if (value.isEmpty()) {
                ""
            } else {
                val parts = buildList {
                    for (item in value) {
                        when (item) {
                            is String -> if (item.isNotEmpty()) add(item)
                            is Map<*, *> -> (item["text"] as? String)?.takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }
                }
                if (parts.isNotEmpty()) parts.joinToString("") else value.toString()
            }
        }
        is Map<*, *> -> (value["text"] as? String) ?: value.toString()
        else -> value.toString()
    }

    private fun stringField(map: Map<*, *>?, key: String): String {
        val value = map?.get(key) ?: return ""
        return when (value) {
            is String -> value.trim()
            is Number -> value.toString()
            else -> ""
        }
    }

    private fun maskSecret(text: String, secret: String): String {
        val trimmedSecret = secret.trim()
        if (text.isEmpty() || trimmedSecret.length < 6) return text
        return text.replace(trimmedSecret, "***")
    }
}

/** 轻量无依赖 JSON 解析器（供 :core 单测与在线 ASR 响应解析共用）。 */
private object MiniJson {

    object NullValue

    private const val MAX_DEPTH = 64

    fun parse(input: String): Any? {
        if (input.isEmpty()) return null
        val parser = Parser(input)
        val value = parser.parseValue(0) ?: return null
        parser.skipWhitespace()
        return if (parser.isAtEnd()) value else null
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length) {
                when (s[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) return null
            skipWhitespace()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", NullValue)
                '-', in '0'..'9' -> parseNumber()
                else -> null
            }
        }

        private fun parseObject(depth: Int): Map<String, Any?>? {
            pos++ // '{'
            skipWhitespace()
            val out = LinkedHashMap<String, Any?>()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return out
            }
            while (pos < s.length) {
                skipWhitespace()
                if (pos >= s.length || s[pos] != '"') return null
                val key = parseString() ?: return null
                skipWhitespace()
                if (pos >= s.length || s[pos] != ':') return null
                pos++
                val value = parseValue(depth) ?: return null
                out[key] = value
                skipWhitespace()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return out
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseArray(depth: Int): List<Any?>? {
            pos++ // '['
            skipWhitespace()
            val out = ArrayList<Any?>()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return out
            }
            while (pos < s.length) {
                val value = parseValue(depth) ?: return null
                out.add(value)
                skipWhitespace()
                if (pos >= s.length) return null
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return out
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseString(): String? {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) return null
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) return null
                                val code = s.substring(pos, pos + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) return null
                        sb.append(ch)
                    }
                }
            }
            return null
        }

        private fun parseLiteral(literal: String, result: Any): Any? {
            if (!s.startsWith(literal, pos)) return null
            pos += literal.length
            return result
        }

        private fun parseNumber(): Number? {
            val start = pos
            if (pos < s.length && s[pos] == '-') pos++
            if (pos >= s.length) return null
            if (s[pos] == '0') {
                pos++
            } else if (s[pos] in '1'..'9') {
                while (pos < s.length && s[pos] in '0'..'9') pos++
            } else {
                return null
            }
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                if (pos >= s.length || s[pos] !in '0'..'9') return null
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= s.length || s[pos] !in '0'..'9') return null
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull()
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()
            }
        }
    }
}
