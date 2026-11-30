package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class SpeechTextCleanTest {

    @Test
    fun `清理 SenseVoice 富文本标签和 nospeech`() {
        assertEquals("", SpeechTextClean.cleanSenseVoice("<|nospeech|>", "<|nospeech|>"))
        assertEquals(
            "今天天气不错！",
            SpeechTextClean.cleanSenseVoice("<|zh|><|NEUTRAL|><|Speech|><|withitn|>今 天 天 气 不 错 ！"),
        )
    }

    @Test
    fun `保留英文单词空格同时合并汉字 token 空格`() {
        assertEquals(
            "hello world 你好世界",
            SpeechTextClean.cleanStreaming("hello world 你 好 世 界"),
        )
        assertEquals(
            "我买了2个 iPhone 16",
            SpeechTextClean.cleanStreaming("我 买 了 2 个 iPhone 16"),
        )
    }
}
