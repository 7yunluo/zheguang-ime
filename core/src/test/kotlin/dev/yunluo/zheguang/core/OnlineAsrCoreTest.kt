package dev.yunluo.zheguang.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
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
}
