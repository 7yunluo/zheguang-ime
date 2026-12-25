package dev.yunluo.zheguang.speech

import android.os.SystemClock
import android.util.Base64
import dev.yunluo.zheguang.core.OnlineAsrPreset
import dev.yunluo.zheguang.core.OnlineAsrRequestFormat
import dev.yunluo.zheguang.core.OnlineAsrResponse
import dev.yunluo.zheguang.core.OnlineAsrTemplate
import dev.yunluo.zheguang.core.SpeechTextClean
import dev.yunluo.zheguang.core.VoiceHotwords
import dev.yunluo.zheguang.core.WavEncoder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** 在线语音识别接口配置。 */
data class OnlineAsrConfig(
    val providerId: String,
    val url: String,
    val apiKey: String,
    val model: String,
    val format: OnlineAsrRequestFormat,
    val jsonBodyTemplate: String,
    val responsePath: String,
    val prompt: String = "",
) {
    /** 用于绑定「检测连接」通过状态的签名（不含 prompt）。 */
    fun signature(): String {
        val raw = listOf(
            providerId.trim(),
            url.trim(),
            apiKey.trim(),
            model.trim(),
            format.code,
            jsonBodyTemplate.trim(),
            responsePath.trim(),
        ).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    fun isConfigured(): Boolean {
        val trimmedUrl = url.trim()
        if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) return false
        val host = runCatching { URI(trimmedUrl).host }.getOrNull()
        if (host.isNullOrBlank()) return false
        val preset = OnlineAsrPreset.of(providerId)
        if (preset.requiresApiKey && apiKey.isBlank()) return false
        if (format == OnlineAsrRequestFormat.JSON) {
            if (jsonBodyTemplate.isBlank()) return false
            if (jsonBodyTemplate.contains("{{model}}") && model.isBlank()) return false
        }
        if (format == OnlineAsrRequestFormat.MULTIPART && model.isBlank()) return false
        return true
    }
}

data class OnlineAsrTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String,
)

/** 在线语音识别 HTTP 客户端（支持 OpenAI Whisper Multipart 表单与自定义 JSON 请求体）。 */
object OnlineAsrClient {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val TEST_TIMEOUT_MS = 15_000

    fun testConnection(config: OnlineAsrConfig): OnlineAsrTestResult {
        if (!config.isConfigured()) {
            return OnlineAsrTestResult(false, 0L, "请先填写完整的接口地址、模型与 API Key")
        }
        val started = SystemClock.elapsedRealtime()
        val wav = WavEncoder.probeSpeechWav()
        val res = execute(
            config = config,
            wavBytes = wav,
            languageHint = "zh",
            timeoutMs = TEST_TIMEOUT_MS,
            allowEmptyResult = true,
        )
        val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
        return res.fold(
            onSuccess = { raw ->
                val preview = SpeechTextClean.cleanSenseVoice(raw).trim()
                val msg = if (preview.isNotEmpty()) {
                    "连接成功（${elapsed}ms）：${preview.take(40)}"
                } else {
                    "连接成功（${elapsed}ms）"
                }
                OnlineAsrTestResult(true, elapsed, msg)
            },
            onFailure = { err ->
                OnlineAsrTestResult(false, elapsed, err.message ?: "连接失败")
            },
        )
    }

    fun transcribe(
        config: OnlineAsrConfig,
        wavBytes: ByteArray,
        languageHint: String,
        cancelFlag: AtomicBoolean? = null,
        onConnectionOpened: ((HttpURLConnection) -> Unit)? = null,
        hotwords: List<String> = emptyList(),
        precedingContext: String = "",
    ): Result<String> {
        if (!config.isConfigured()) {
            return Result.failure(IllegalStateException("在线语音接口未配置完整"))
        }
        val effectivePrompt = if (hotwords.isNotEmpty() || precedingContext.isNotEmpty()) {
            VoiceHotwords.buildOnlineAsrPrompt(
                hotwords = hotwords,
                leftContext = precedingContext,
                userPrompt = config.prompt,
            )
        } else {
            config.prompt
        }
        val effectiveConfig = if (effectivePrompt != config.prompt) {
            config.copy(prompt = effectivePrompt)
        } else {
            config
        }
        return execute(
            config = effectiveConfig,
            wavBytes = wavBytes,
            languageHint = languageHint,
            timeoutMs = READ_TIMEOUT_MS,
            allowEmptyResult = false,
            cancelFlag = cancelFlag,
            onConnectionOpened = onConnectionOpened,
        ).map { raw ->
            val cleaned = SpeechTextClean.cleanSenseVoice(raw)
            if (cleaned.isEmpty()) "" else SpeechTextClean.normalizeChineseNumbers(cleaned)
        }
    }

    private fun execute(
        config: OnlineAsrConfig,
        wavBytes: ByteArray,
        languageHint: String,
        timeoutMs: Int,
        allowEmptyResult: Boolean,
        cancelFlag: AtomicBoolean? = null,
        onConnectionOpened: ((HttpURLConnection) -> Unit)? = null,
    ): Result<String> {
        var conn: HttpURLConnection? = null
        return runCatching {
            if (cancelFlag?.get() == true) error("已取消")
            val endpoint = URI(config.url.trim()).toURL()
            conn = (endpoint.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doInput = true
                doOutput = true
                useCaches = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
                if (config.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                }
            }
            onConnectionOpened?.invoke(conn)

            val lang = normalizeLanguage(languageHint)
            when (config.format) {
                OnlineAsrRequestFormat.MULTIPART -> writeMultipartBody(conn, config, wavBytes, lang)
                OnlineAsrRequestFormat.JSON -> writeJsonBody(conn, config, wavBytes, lang)
            }

            if (cancelFlag?.get() == true) error("已取消")
            val code = conn.responseCode
            val stream = if (code in 200..299) {
                conn.inputStream
            } else {
                conn.errorStream ?: runCatching { conn.inputStream }.getOrNull()
            }
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                if (OnlineAsrResponse.isEmptySpeechHttp400(code, body)) {
                    return@runCatching ""
                }
                val detail = OnlineAsrResponse.extractErrorMessage(body, config.apiKey)
                error(OnlineAsrResponse.formatHttpError(code, detail))
            }

            extractTextByPath(body, config.responsePath, allowEmptyResult)
        }.also {
            runCatching { conn?.disconnect() }
        }
    }

    private fun writeMultipartBody(
        conn: HttpURLConnection,
        config: OnlineAsrConfig,
        wavBytes: ByteArray,
        language: String,
    ) {
        val boundary = "----ZgBoundary${UUID.randomUUID().toString().replace("-", "")}"
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

        val bodyBytes = ByteArrayOutputStream(wavBytes.size + 1024).apply {
            DataOutputStream(this).use { out ->
                fun writeField(name: String, value: String) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
                    out.write(value.toByteArray(Charsets.UTF_8))
                    out.writeBytes("\r\n")
                }

                if (config.model.isNotBlank()) {
                    writeField("model", config.model.trim())
                }
                if (language.isNotEmpty()) {
                    writeField("language", language)
                }
                if (config.prompt.isNotBlank()) {
                    writeField("prompt", config.prompt.trim())
                }
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n")
                out.writeBytes("Content-Type: audio/wav\r\n\r\n")
                out.write(wavBytes)
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }
        }.toByteArray()

        conn.setFixedLengthStreamingMode(bodyBytes.size)
        conn.outputStream.use { it.write(bodyBytes) }
    }

    private fun writeJsonBody(
        conn: HttpURLConnection,
        config: OnlineAsrConfig,
        wavBytes: ByteArray,
        language: String,
    ) {
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        val audioBase64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val rendered = OnlineAsrTemplate.renderJsonBody(
            template = config.jsonBodyTemplate,
            model = config.model.trim(),
            audioBase64 = audioBase64,
            language = language,
            prompt = config.prompt.trim(),
        )
        val bytes = rendered.toByteArray(Charsets.UTF_8)
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
    }

    private fun normalizeLanguage(hint: String): String = when (hint.lowercase()) {
        "zh", "yue" -> "zh"
        "en" -> "en"
        "ja" -> "ja"
        else -> ""
    }

    internal fun extractTextByPath(
        body: String,
        path: String,
        allowEmptyResult: Boolean,
    ): String = OnlineAsrResponse.extractTextByPath(body, path, allowEmptyResult)
}
