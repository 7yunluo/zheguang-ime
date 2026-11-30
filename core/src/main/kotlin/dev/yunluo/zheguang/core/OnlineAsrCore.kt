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
        defaultJsonBody = """{"model":"{{model}}","messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}}]}]}""",
        defaultResponsePath = "choices[0].message.content",
        requiresApiKey = true,
    ),
    CUSTOM(
        id = "custom",
        label = "自定义接口",
        defaultUrl = "",
        defaultModel = "",
        defaultFormat = OnlineAsrRequestFormat.MULTIPART,
        defaultJsonBody = """{"model":"{{model}}","audio":"{{audio_base64}}","language":"{{language}}"}""",
        defaultResponsePath = "text",
        requiresApiKey = false,
    ),
    ;

    companion object {
        val DEFAULT = OPENAI

        fun of(id: String?): OnlineAsrPreset = entries.firstOrNull { it.id == id } ?: DEFAULT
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

    /** 生成用于连接检测的静音 WAV。 */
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
