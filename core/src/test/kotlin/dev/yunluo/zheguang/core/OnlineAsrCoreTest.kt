package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OnlineAsrCoreTest {

    @Test
    fun wavHeaderMatchesPcm16Mono() {
        val pcm = ByteArray(320) { (it and 0xFF).toByte() }
        val wav = WavEncoder.encodePcm16Mono(pcm, 16_000)
        assertEquals(44 + 320, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test
    fun silenceWavHasExpectedDuration() {
        val wav = WavEncoder.silenceWav(durationMs = 500, sampleRate = 16_000)
        assertEquals(44 + 16_000, wav.size)
    }

    @Test
    fun probeSpeechWavIsNonSilentReal16kPcm() {
        val wav = WavEncoder.probeSpeechWav()
        assertTrue(wav.size > 44 + 32_000, "探测音频应至少 1 秒（16kHz PCM16）")
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val channels = (wav[22].toInt() and 0xFF) or ((wav[23].toInt() and 0xFF) shl 8)
        val sampleRate = (wav[24].toInt() and 0xFF) or
            ((wav[25].toInt() and 0xFF) shl 8) or
            ((wav[26].toInt() and 0xFF) shl 16) or
            ((wav[27].toInt() and 0xFF) shl 24)
        val bitsPerSample = (wav[34].toInt() and 0xFF) or ((wav[35].toInt() and 0xFF) shl 8)
        assertEquals(1, channels)
        assertEquals(16_000, sampleRate)
        assertEquals(16, bitsPerSample)

        val sampleCount = (wav.size - 44) / 2
        var sumSq = 0.0
        var peak = 0
        for (i in 0 until sampleCount) {
            val lo = wav[44 + i * 2].toInt() and 0xFF
            val hi = wav[44 + i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toInt()
            val norm = sample / 32768.0
            sumSq += norm * norm
            peak = maxOf(peak, abs(sample))
        }
        val rms = sqrt(sumSq / sampleCount)
        assertTrue(rms > 0.05, "探测音频不应为纯静音，实际 RMS=$rms")
        assertTrue(peak > 10_000, "探测音频应含清晰语音波形，实际 peak=$peak")
    }

    @Test
    fun templateEscapesJsonSpecialCharacters() {
        val rendered = OnlineAsrTemplate.renderJsonBody(
            template = """{"model":"{{model}}","prompt":"{{prompt}}","audio":"{{audio_base64}}"}""",
            model = "qwen3-asr",
            audioBase64 = "QUJD",
            language = "zh",
            prompt = "张伟\n\"测试\"",
        )
        assertTrue(rendered.contains(""""model":"qwen3-asr""""))
        assertTrue(rendered.contains(""""prompt":"张伟\n\"测试\"""""))
        assertTrue(rendered.contains(""""audio":"QUJD""""))
    }

    @Test
    fun jsonPathParsesDotsAndArrayIndices() {
        val tokens = JsonPathParser.parse("choices[0].message.content")
        assertEquals(
            listOf(
                JsonPathToken.Key("choices"),
                JsonPathToken.Index(0),
                JsonPathToken.Key("message"),
                JsonPathToken.Key("content"),
            ),
            tokens,
        )
    }

    @Test
    fun detectsTokenPlanEmptySpeechHttp400WithoutMaskingRealErrors() {
        val tokenPlanSilence = """{"sentence":{"text":"","words":[],"sentence_end":false},"text":"","request_id":"req-123"}"""
        assertTrue(OnlineAsrResponse.isEmptySpeechHttp400(400, tokenPlanSilence))
        assertFalse(OnlineAsrResponse.isEmptySpeechHttp400(401, tokenPlanSilence))
        assertFalse(OnlineAsrResponse.isEmptySpeechHttp400(404, tokenPlanSilence))

        val dashScopeEmptyOutput = """{"output":{"choices":[{"message":{"content":[]}}]},"request_id":"req-456"}"""
        assertTrue(OnlineAsrResponse.isEmptySpeechHttp400(400, dashScopeEmptyOutput))

        val realDashScopeError = """{"code":"InvalidParameter","message":"Missing model","request_id":"req-789"}"""
        assertFalse(OnlineAsrResponse.isEmptySpeechHttp400(400, realDashScopeError))

        val realOpenAiError = """{"error":{"message":"Invalid audio file","type":"invalid_request_error"}}"""
        assertFalse(OnlineAsrResponse.isEmptySpeechHttp400(400, realOpenAiError))

        val errorWithEmptyText = """{"text":"","error":{"message":"Bad request"}}"""
        assertFalse(OnlineAsrResponse.isEmptySpeechHttp400(400, errorWithEmptyText))

        assertFalse(OnlineAsrResponse.isEmptySpeechHttp400(400, "{}"))
        assertFalse(OnlineAsrResponse.isEmptySpeechHttp400(400, "Bad Request"))
        assertFalse(OnlineAsrResponse.isEmptySpeechHttp400(400, ""))
    }

    @Test
    fun extractsTextFromWhisperChatAndMultimodalResponses() {
        assertEquals(
            "开放时间",
            OnlineAsrResponse.extractTextByPath("""{"text":"\u5f00\u653e\u65f6\u95f4"}""", "text", allowEmptyResult = false),
        )
        assertEquals(
            "开放时间",
            OnlineAsrResponse.extractTextByPath(
                """{"choices":[{"message":{"content":"开放时间"}}]}""",
                "choices[0].message.content",
                allowEmptyResult = false,
            ),
        )
        val multimodalBody = """{"output":{"choices":[{"message":{"content":[{"text":"开放"},{"text":"时间"}]}}]}}"""
        assertEquals(
            "开放",
            OnlineAsrResponse.extractTextByPath(multimodalBody, "output.choices[0].message.content[0].text", allowEmptyResult = false),
        )
        assertEquals(
            "开放时间",
            OnlineAsrResponse.extractTextByPath(multimodalBody, "output.choices[0].message.content", allowEmptyResult = false),
        )
        assertEquals(
            "",
            OnlineAsrResponse.extractTextByPath(
                """{"output":{"choices":[{"message":{"content":[]}}]}}""",
                "output.choices[0].message.content",
                allowEmptyResult = true,
            ),
        )
        assertThrows(IllegalStateException::class.java) {
            OnlineAsrResponse.extractTextByPath("""{"text":"ok"}""", "choices[0].message.content", allowEmptyResult = true)
        }
    }

    @Test
    fun extractsAndFormatsHttpErrorsIncluding404ModelDetail() {
        val notFoundDetail = OnlineAsrResponse.extractErrorMessage(
            """{"code":"ModelNotExist","message":"Model not exist"}""",
            secret = "sk-sp-secret123",
        )
        assertEquals("Model not exist", notFoundDetail)
        assertEquals(
            "接口地址或模型不存在（HTTP 404）：Model not exist",
            OnlineAsrResponse.formatHttpError(404, notFoundDetail),
        )

        val stringErr = OnlineAsrResponse.extractErrorMessage(
            """{"error":"invalid_api_key sk-sp-secret123"}""",
            secret = "sk-sp-secret123",
        )
        assertEquals("invalid_api_key ***", stringErr)
    }

    @Test
    fun matchesTemplatesByModelNameAndEndpointUrl() {
        // 千问 Token Plan 预设与模型自动匹配
        val tokenPlanPreset = OnlineAsrPreset.of("qwen_token_plan")
        assertEquals(OnlineAsrPreset.QWEN_TOKEN_PLAN, tokenPlanPreset)
        assertEquals("qwen-audio-3.0-asr-flash", tokenPlanPreset.defaultModel)
        assertEquals("text", tokenPlanPreset.defaultResponsePath)
        assertEquals(OnlineAsrJsonBodies.DASHSCOPE_NATIVE_ASR, tokenPlanPreset.defaultJsonBody)

        val tokenPlanMatch = OnlineAsrModelTemplates.match(
            model = "qwen-audio-3.0-asr-flash",
            url = OnlineAsrPreset.DASHSCOPE.defaultUrl,
        )
        assertNotNull(tokenPlanMatch)
        assertEquals(OnlineAsrRequestFormat.JSON, tokenPlanMatch!!.format)
        assertEquals(OnlineAsrJsonBodies.DASHSCOPE_NATIVE_ASR, tokenPlanMatch.jsonBodyTemplate)
        assertEquals("text", tokenPlanMatch.responsePath)
        assertEquals(OnlineAsrPreset.QWEN_TOKEN_PLAN.defaultUrl, tokenPlanMatch.suggestedUrl)
        assertTrue(tokenPlanMatch.replacePresetDefaultUrl)

        // 旧兼容模板与 qwen-audio-3.0-asr-flash 冲突会被识别，手工加可选参数的同协议模板不会误报
        assertTrue(
            tokenPlanMatch.isClearlyMismatched(
                currentFormat = OnlineAsrRequestFormat.JSON,
                currentJsonBody = OnlineAsrJsonBodies.DASHSCOPE_COMPAT_ASR,
                currentResponsePath = "choices[0].message.content",
            ),
        )
        assertFalse(
            tokenPlanMatch.isClearlyMismatched(
                currentFormat = OnlineAsrRequestFormat.JSON,
                currentJsonBody = """{"model":"{{model}}","input":{"messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}}]}]},"parameters":{"format":"wav","asr_options":{"enable_itn":true}}}""",
                currentResponsePath = "text",
            ),
        )

        // qwen3-asr-flash 按接口路径区分兼容 Chat / 原生多模态 / Whisper 表单
        val qwen3Compat = OnlineAsrModelTemplates.match("qwen3-asr-flash", OnlineAsrPreset.DASHSCOPE.defaultUrl)!!
        assertEquals(OnlineAsrRequestFormat.JSON, qwen3Compat.format)
        assertEquals(OnlineAsrJsonBodies.DASHSCOPE_COMPAT_ASR, qwen3Compat.jsonBodyTemplate)
        assertEquals("choices[0].message.content", qwen3Compat.responsePath)

        val qwen3Multipart = OnlineAsrModelTemplates.match(
            "qwen3-asr-flash",
            "https://dashscope.aliyuncs.com/compatible-mode/v1/audio/transcriptions",
        )!!
        assertEquals(OnlineAsrRequestFormat.MULTIPART, qwen3Multipart.format)
        assertEquals("text", qwen3Multipart.responsePath)

        val qwen3DashNative = OnlineAsrModelTemplates.match(
            "qwen3-asr-flash",
            "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation",
        )!!
        assertEquals(OnlineAsrJsonBodies.DASHSCOPE_NATIVE_ASR, qwen3DashNative.jsonBodyTemplate)
        assertEquals("output.choices[0].message.content", qwen3DashNative.responsePath)

        // 粘贴 Token Plan URL 时，即使原模型仍是 qwen3-asr-flash 也能建议切到 qwen-audio-3.0-asr-flash
        val pastedTokenPlanUrl = OnlineAsrModelTemplates.match(
            "qwen3-asr-flash",
            OnlineAsrPreset.QWEN_TOKEN_PLAN.defaultUrl,
        )!!
        assertEquals("qwen-audio-3.0-asr-flash", pastedTokenPlanUrl.suggestedModel)
        assertTrue(pastedTokenPlanUrl.replacePresetDefaultModel)
        assertEquals("text", pastedTokenPlanUrl.responsePath)

        // Whisper / SenseVoice / OpenAI Chat Audio / Gemini / 自定义模型
        assertEquals(
            OnlineAsrRequestFormat.MULTIPART,
            OnlineAsrModelTemplates.match("whisper-large-v3-turbo", "")!!.format,
        )
        assertEquals(
            OnlineAsrRequestFormat.MULTIPART,
            OnlineAsrModelTemplates.match("FunAudioLLM/SenseVoiceSmall", "")!!.format,
        )
        assertEquals(
            OnlineAsrJsonBodies.OPENAI_CHAT_AUDIO,
            OnlineAsrModelTemplates.match("gpt-4o-mini-audio-preview", "")!!.jsonBodyTemplate,
        )
        assertEquals(
            OnlineAsrJsonBodies.GEMINI_GENERATE_CONTENT,
            OnlineAsrModelTemplates.match(
                "gemini-2.5-flash",
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            )!!.jsonBodyTemplate,
        )
        assertNull(OnlineAsrModelTemplates.match("my-private-asr-v1", "https://asr.internal.local/recognize"))
    }
}
