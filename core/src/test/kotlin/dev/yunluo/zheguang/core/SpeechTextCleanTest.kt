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

    @Test
    fun `SpeechPunctuationMode 键值解析与旧键映射`() {
        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromKey(null))
        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromKey(""))
        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromKey("auto"))
        assertEquals(SpeechPunctuationMode.OMIT_TRAILING, SpeechPunctuationMode.fromKey(" OMIT_TRAILING "))
        assertEquals(SpeechPunctuationMode.OMIT_ALL, SpeechPunctuationMode.fromKey("omit_all"))
        assertEquals(SpeechPunctuationMode.SPACE, SpeechPunctuationMode.fromKey("space"))
        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromKey("unknown"))

        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromLegacyKeepPunctuation(true))
        assertEquals(SpeechPunctuationMode.SPACE, SpeechPunctuationMode.fromLegacyKeepPunctuation(false))
    }

    @Test
    fun `四态语音标点处理覆盖中英混排、数字与边界输入`() {
        // 1. AUTO 原样保留
        assertEquals("你好，世界！", SpeechTextClean.applyVoicePunctuation("你好，世界！", SpeechPunctuationMode.AUTO))

        // 2. OMIT_TRAILING 保留句中标点，剥离末尾连续句末/停顿标点与尾部空白
        assertEquals("你好，世界", SpeechTextClean.applyVoicePunctuation("你好，世界！", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("你好", SpeechTextClean.applyVoicePunctuation("你好？！  ", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("Hello, world", SpeechTextClean.applyVoicePunctuation("Hello, world! ", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("价格是3.14", SpeechTextClean.applyVoicePunctuation("价格是3.14。", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("你好", SpeechTextClean.applyVoicePunctuation("你好，。？！；：、", SpeechPunctuationMode.OMIT_TRAILING))

        // 3. OMIT_ALL 移除标点不补空格，保护小数点/千分位/前导小数点，保留英文词间距
        assertEquals("你好世界", SpeechTextClean.applyVoicePunctuation("你好，世界！", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("Hello world How are you", SpeechTextClean.applyVoicePunctuation("Hello, world! How are you?", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("价格是3.14和1,000元谢谢", SpeechTextClean.applyVoicePunctuation("价格是3.14和1,000元，谢谢！", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("花了$.99和.25美元", SpeechTextClean.applyVoicePunctuation("花了$.99和.25美元。", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("你好测试", SpeechTextClean.applyVoicePunctuation("“你好”（测试）", SpeechPunctuationMode.OMIT_ALL))

        // 4. SPACE 空格代替标点并折叠多余空白，保护小数点/千分位/前导小数点
        assertEquals("你好 世界", SpeechTextClean.applyVoicePunctuation("你好，世界！", SpeechPunctuationMode.SPACE))
        assertEquals("你好", SpeechTextClean.applyVoicePunctuation("你好？！", SpeechPunctuationMode.SPACE))
        assertEquals("Hello world How are you", SpeechTextClean.applyVoicePunctuation("Hello, world! How are you?", SpeechPunctuationMode.SPACE))
        assertEquals("价格是3.14和1,000元 谢谢", SpeechTextClean.applyVoicePunctuation("价格是3.14和1,000元，谢谢！", SpeechPunctuationMode.SPACE))
        assertEquals("花了$.99和.25美元", SpeechTextClean.applyVoicePunctuation("花了$.99和.25美元。", SpeechPunctuationMode.SPACE))
        assertEquals("你好 测试", SpeechTextClean.applyVoicePunctuation("“你好”（测试）", SpeechPunctuationMode.SPACE))

        // 5. 空字符串与纯标点输入
        for (mode in SpeechPunctuationMode.entries) {
            assertEquals("", SpeechTextClean.applyVoicePunctuation("", mode))
        }
        assertEquals("", SpeechTextClean.applyVoicePunctuation("，。？！", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("，。？！", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("，。？！", SpeechPunctuationMode.SPACE))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("   ", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("   ", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("   ", SpeechPunctuationMode.SPACE))

        // 6. normalizeCjkSpacing 兼容旧布尔参数与四态重载
        assertEquals(
            "价格是3.14和1,000元 谢谢",
            SpeechTextClean.normalizeCjkSpacing("价 格 是 3.14 和 1,000 元， 谢 谢！", keepPunctuation = false),
        )
        assertEquals(
            "价格是3.14和1,000元谢谢",
            SpeechTextClean.normalizeCjkSpacing("价 格 是 3.14 和 1,000 元， 谢 谢！", SpeechPunctuationMode.OMIT_ALL),
        )
        assertEquals(
            "价格是3.14和1,000元，谢谢",
            SpeechTextClean.normalizeCjkSpacing("价 格 是 3.14 和 1,000 元， 谢 谢！", SpeechPunctuationMode.OMIT_TRAILING),
        )
    }
}
