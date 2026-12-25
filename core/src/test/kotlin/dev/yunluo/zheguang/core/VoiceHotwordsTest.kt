package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VoiceHotwordsTest {

    @Test
    fun `热词构建融合近期热度、过滤口语短语并交错编排英文专有词`() {
        val nowSec = 1_800_000_000L
        val isStd: (String) -> Boolean = { w ->
            w in setOf("之前", "问题", "不大", "可以", "折光", "输入法")
        }

        assertTrue(VoiceHotwords.isDecomposableCommonHanPhrase("我之前", isStd))
        assertTrue(VoiceHotwords.isDecomposableCommonHanPhrase("问题不大", isStd))
        assertTrue(VoiceHotwords.isDecomposableCommonHanPhrase("可以呀", isStd))
        assertFalse(VoiceHotwords.isDecomposableCommonHanPhrase("康复新液", isStd))
        assertFalse(VoiceHotwords.isDecomposableCommonHanPhrase("晢珖", isStd))

        val words = VoiceHotwords.buildHotwordsList(
            contactNames = listOf("陈骁"),
            manualEntries = listOf(UserWordEntry("盐糯", "yan nuo", 2)),
            quickPhrases = listOf("收到谢谢"),
            learnedEntries = listOf(
                UserWordEntry("旧高频", "jiu gao pin", 20),
                UserWordEntry("康复新液", "kang fu xin ye", 1),
                UserWordEntry("我之前", "wo zhi qian", 50),
                UserWordEntry("问题不大", "wen ti bu da", 40),
                UserWordEntry("可以呀", "ke yi ya", 35),
                UserWordEntry("晢珖", "zhe guang", 131),
                UserWordEntry("折光", "zhe guang", 6),
            ),
            importedEntries = listOf(
                UserWordEntry("面捕", "mian bu", 53),
            ),
            lastUsedSec = mapOf(
                "康复新液" to nowSec - 60L,
                "晢珖" to nowSec - 120L,
            ),
            englishEntries = listOf(
                EnglishLearned.Entry("what", 25),
                EnglishLearned.Entry("xx", 10),
                EnglishLearned.Entry("refine", 6),
                EnglishLearned.Entry("Windows", 32),
                EnglishLearned.Entry("GPT", 18),
                EnglishLearned.Entry("msime", 5),
            ),
            nowSec = nowSec,
            maxWords = 200,
            isStandardWord = isStd,
        )

        assertEquals("陈骁", words[0])
        assertEquals("盐糯", words[1])
        assertEquals("收到谢谢", words[2])
        assertTrue("晢珖" in words)
        assertTrue("康复新液" in words)
        assertTrue(words.indexOf("晢珖") < words.indexOf("旧高频"))
        assertTrue(words.indexOf("康复新液") < words.indexOf("旧高频"))
        assertFalse("我之前" in words)
        assertFalse("问题不大" in words)
        assertFalse("可以呀" in words)
        assertFalse("折光" in words)
        assertTrue("Windows" in words)
        assertTrue("GPT" in words)
        assertTrue("refine" in words)
        assertTrue("msime" in words)
        assertFalse("what" in words)
        assertFalse("xx" in words)
    }

    @Test
    fun `X-ASR BPE 词表均分零分且热词同时支持拆字中文与可编码英文`() {
        val tokenLines = buildList {
            add("<blk> 0")
            add("<sos/eos> 1")
            add("\u2581 2")
            add("\u2581盐 3")
            add("\u2581糯 4")
            var id = 10
            for (c in 'a'..'z') add("$c ${id++}")
            for (c in 'A'..'Z') add("$c ${id++}")
        }
        val vocab = VoiceHotwords.prepareBpeVocabLines(tokenLines.asSequence())
        assertTrue(vocab.none { it.startsWith("<unk>\t") })
        assertEquals("<blk>\t0.0", vocab.first())
        assertTrue("\u2581盐\t0.0" in vocab)

        val validTokens = tokenLines.map { it.substringBefore(' ') }.toSet()
        assertTrue(VoiceHotwords.cjkSpelledAsWords(validTokens))
        val prepared = VoiceHotwords.prepareTransducerHotwords(
            validTokens = validTokens,
            rawWords = sequenceOf("盐糯", "晢珖", "Windows", "GPT"),
            maxWords = 200,
        )
        assertEquals("bpe", prepared.modelingUnit)
        assertEquals("盐 糯\nWindows\nGPT\n", prepared.hotwords)
        assertEquals(3, prepared.count)
    }

    @Test
    fun `起音回溯与整句分段合并保留句中停顿上下文`() {
        val sr = VoiceHotwords.SAMPLE_RATE
        // 1. 轻声起音在 VAD 起点前 1.0s：回溯并加 0.30s 前摇
        val audio = FloatArray(sr * 5) { 0.0005f }
        for (i in (sr * 2) until (sr * 3)) audio[i] = 0.005f
        for (i in (sr * 3) until audio.size) audio[i] = 0.2f
        assertEquals(sr * 2 - 4800, VoiceHotwords.localVadSegmentStart(audio, sr * 3, 0))
        // 钳制到 earliest 防止重叠
        assertEquals(35_000, VoiceHotwords.localVadSegmentStart(audio, sr * 3, 35_000))

        // 2. 两段语音加句中 1s 停顿总长 14s <= 28s：合并为单一连续整句
        val longAudio = FloatArray(sr * 30) { 0.0005f }
        for (i in (sr * 1) until (sr * 6)) longAudio[i] = 0.1f
        for (i in (sr * 7) until (sr * 14)) longAudio[i] = 0.1f
        for (i in (sr * 15) until (sr * 22)) longAudio[i] = 0.1f
        for (i in (sr * 23) until (sr * 29)) longAudio[i] = 0.1f

        val mergedOne = VoiceHotwords.planOfflineDecodeSpans(
            audio = longAudio,
            vadSegments = listOf(VoiceHotwords.AudioSpan(sr * 1, sr * 6), VoiceHotwords.AudioSpan(sr * 7, sr * 14)),
            maxSpanSamples = sr * 28,
        )
        assertEquals(1, mergedOne.size)
        assertEquals(sr - 4800, mergedOne[0].begin)
        assertEquals(sr * 14, mergedOne[0].end)

        // 超出上限时贪心打包为互不重叠的最大上下文段
        val packedTwo = VoiceHotwords.planOfflineDecodeSpans(
            audio = longAudio,
            vadSegments = listOf(
                VoiceHotwords.AudioSpan(sr * 1, sr * 6),
                VoiceHotwords.AudioSpan(sr * 7, sr * 14),
                VoiceHotwords.AudioSpan(sr * 15, sr * 22),
                VoiceHotwords.AudioSpan(sr * 23, sr * 29),
            ),
            maxSpanSamples = sr * 18,
        )
        assertEquals(2, packedTwo.size)
        assertTrue(packedTwo[1].begin >= packedTwo[0].end)
        assertTrue(packedTwo[0].end - packedTwo[0].begin <= sr * 18)
        assertTrue(packedTwo[1].end - packedTwo[1].begin <= sr * 18)

        // 3. 批量热词自动过滤两字口语虚词噪声（无了/装吧/翻我/坏诶）
        assertTrue(VoiceHotwords.isTwoCharColloquialFragment("无了"))
        assertTrue(VoiceHotwords.isTwoCharColloquialFragment("装吧"))
        assertTrue(VoiceHotwords.isTwoCharColloquialFragment("翻我"))
        assertTrue(VoiceHotwords.isTwoCharColloquialFragment("坏诶"))
        assertFalse(VoiceHotwords.isTwoCharColloquialFragment("晢珖"))
        assertFalse(VoiceHotwords.isTwoCharColloquialFragment("面捕"))

        // 4. 35s 长连续语音被 Silero VAD 在 28.5s 硬切时，按 26.2s 真实换气停顿谷底切分且零丢帧
        val continuous = FloatArray(sr * 35) { 0.12f }
        for (i in 0 until sr / 2) continuous[i] = 0.0005f
        for (i in (sr * 26 + 1600) until (sr * 26 + 4800)) continuous[i] = 0.0004f
        val valley = VoiceHotwords.planOfflineDecodeSpans(
            audio = continuous,
            vadSegments = listOf(
                VoiceHotwords.AudioSpan(sr / 2, sr * 28 + 8000),
                VoiceHotwords.AudioSpan(sr * 28 + 8000, sr * 35),
            ),
            maxSpanSamples = sr * 28,
        )
        assertEquals(2, valley.size)
        assertEquals(valley[0].end, valley[1].begin)
        assertTrue(valley[0].end in (sr * 26 + 1600)..(sr * 26 + 4800))
        assertEquals(sr * 35, valley[1].end)
        assertTrue(valley[0].end - valley[0].begin <= sr * 28)
        assertTrue(valley[1].end - valley[1].begin <= sr * 28)
    }

    @Test
    fun `剪贴板会话热词、应用常用词与在线 ASR 自动提示词构造`() {
        val isStd: (String) -> Boolean = { w -> w in setOf("今天", "天气", "不错", "看看", "联系") }
        val clip = VoiceHotwords.extractClipboardHotwords(
            clipboardTexts = listOf(
                "今天天气不错，请联系晢珖或看 https://example.com/test 和 VSCode 及 FastMCP",
            ),
            isStandardWord = isStd,
        )
        assertTrue("晢珖" in clip)
        assertTrue("VSCode" in clip)
        assertTrue("FastMCP" in clip)
        assertFalse("今天" in clip)
        assertFalse("联系" in clip)

        val words = VoiceHotwords.buildHotwordsList(
            contactNames = listOf("陈骁"),
            clipboardWords = listOf("晢珖", "FastMCP"),
            appWords = listOf("面捕", "今天"),
            learnedEntries = listOf(UserWordEntry("旧词库", "jiu ci ku", 5)),
            isStandardWord = isStd,
        )
        assertEquals("陈骁", words[0])
        assertEquals("晢珖", words[1])
        assertEquals("面捕", words[2])
        assertTrue("FastMCP" in words)
        assertFalse("今天" in words)

        val prompt = VoiceHotwords.buildOnlineAsrPrompt(
            hotwords = listOf("晢珖", "陈骁", "VSCode"),
            leftContext = "帮我把刚才的代码发给",
        )
        assertTrue(prompt.contains("晢珖"))
        assertTrue(prompt.contains("陈骁"))
        assertTrue(prompt.contains("帮我把刚才的代码发给"))

        // 用户已写自定义 prompt 时完整保留
        val custom = VoiceHotwords.buildOnlineAsrPrompt(
            hotwords = listOf("晢珖"),
            userPrompt = "医学术语转写",
        )
        assertTrue(custom.startsWith("医学术语转写"))
    }
}
