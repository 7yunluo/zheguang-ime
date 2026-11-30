// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenTranslateCodecTest {

    @Test
    fun `filter skips numbers urls and text already in target language`() {
        assertFalse(ScreenTranslateFilter.needsTranslation("17:25", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateFilter.needsTranslation("85%", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateFilter.needsTranslation("https://example.com", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateFilter.needsTranslation("显示与亮度", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateFilter.needsTranslation("打开 Wi-Fi 设置", TranslateLanguage.ZH))

        assertTrue(ScreenTranslateFilter.needsTranslation("Display & Brightness", TranslateLanguage.ZH))
        assertTrue(ScreenTranslateFilter.needsTranslation("今日はいい天気ですね", TranslateLanguage.ZH))
        assertTrue(ScreenTranslateFilter.needsTranslation("显示与亮度", TranslateLanguage.EN))
        assertFalse(ScreenTranslateFilter.needsTranslation("Display Settings", TranslateLanguage.EN))
        assertTrue(ScreenTranslateFilter.needsTranslation("今天天气真好", TranslateLanguage.JA))
        assertFalse(ScreenTranslateFilter.needsTranslation("設定を開く", TranslateLanguage.JA))
        // 已移除繁体中文支持：传入 ZH_HANT 会回落到简体中文；含下划线的中文也不应被当作代码变量跳过
        assertEquals(TranslateLanguage.ZH, ScreenTranslateFilter.sanitizeTarget(TranslateLanguage.ZH_HANT))
        assertTrue(ScreenTranslateFilter.needsTranslation("任务_01", TranslateLanguage.EN))
        // 编号 / 版权徽标 / OCR 残留单字母应跳过，避免在翻译阶段空转重试
        assertFalse(ScreenTranslateFilter.needsTranslation("CT/51-a21'CT/51-s83'", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateFilter.needsTranslation("© HYPERGRYPH", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateFilter.needsTranslation("e.", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateFilter.needsTranslation("Lyw!", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateFilter.needsTranslation("kcw", TranslateLanguage.ZH))
        assertTrue(ScreenTranslateFilter.needsTranslation("Why?", TranslateLanguage.ZH))
    }

    @Test
    fun `filterBatch skips comic SFX and stray kana fragments while keeping dialogue`() {
        val blocks = listOf(
            OcrBlock(OcrRect(0, 0, 50, 50), "そ", 1, 50f, isVertical = false), // 残片单假名 -> 跳过
            OcrBlock(OcrRect(0, 0, 90, 260), "無理言うな", 1, 54f, isVertical = true), // 正文 -> 保留
            OcrBlock(OcrRect(0, 0, 58, 184), "そうね...", 1, 58f, isVertical = true), // 正常小字纯假名对白 -> 保留
            OcrBlock(OcrRect(0, 0, 120, 200), "いろいろ", 1, 50f, isVertical = true), // 正常副词 -> 保留
            OcrBlock(OcrRect(0, 0, 120, 210), "あむ...", 1, 117f, isVertical = true), // 大字拟声词 -> 跳过
            OcrBlock(OcrRect(0, 0, 180, 205), "れろ", 1, 205f, isVertical = false), // 大字拟声词 -> 跳过
            OcrBlock(OcrRect(0, 0, 80, 160), "ドキッ", 1, 55f, isVertical = true), // 片假名促音 SFX -> 跳过
            OcrBlock(OcrRect(0, 0, 80, 200), "ザワザワ", 1, 52f, isVertical = true), // 片假名叠词 SFX -> 跳过
        )
        val flags = ScreenTranslateFilter.filterBatch(blocks, TranslateLanguage.ZH)
        assertEquals(listOf(false, true, true, true, false, false, false, false), flags)
    }

    @Test
    fun `parseAll accepts markdown list variations and multiline continuations`() {
        val raw = """
            - [0] First line
            **[1]**: Second line
            continues here
            [ 2 ]：Third line
        """.trimIndent()
        val parsed = ScreenTranslateCodec.parseAll(raw)
        assertEquals("First line", parsed[0])
        assertEquals("Second line\ncontinues here", parsed[1])
        assertEquals("Third line", parsed[2])
    }

    @Test
    fun `needsLanguageRetry detects untranslated echo and residual scripts`() {
        assertTrue(ScreenTranslateCodec.needsLanguageRetry("任务编号", "Task 编号", TranslateLanguage.EN))
        assertFalse(ScreenTranslateCodec.needsLanguageRetry("任务编号 CT/51", "Task No. CT/51", TranslateLanguage.EN))
        assertTrue(ScreenTranslateCodec.needsLanguageRetry("Display Settings", "Display Settings", TranslateLanguage.ZH))
        assertTrue(ScreenTranslateCodec.needsLanguageRetry("いい天気", "いい天気", TranslateLanguage.ZH))
        assertFalse(ScreenTranslateCodec.needsLanguageRetry("Display Settings", "显示设置", TranslateLanguage.ZH))
        assertTrue(ScreenTranslateCodec.needsLanguageRetry("今天天气真好", "今天天气真好", TranslateLanguage.JA))
        // 转成繁体中文或半中文半假名时也必须判定未译成日文
        assertTrue(ScreenTranslateCodec.needsLanguageRetry("陈又忘了写任务报生号今年九次了", "陳又忘写了任務報生號今年九次了", TranslateLanguage.JA))
        assertTrue(ScreenTranslateCodec.needsLanguageRetry("这下热能池的代码迭代又要延期了", "这下热能池のコードイテレーション又要延期した", TranslateLanguage.JA))
        assertFalse(ScreenTranslateCodec.needsLanguageRetry("今天天气真好", "今日はいい天気ですね", TranslateLanguage.JA))
        // 纯日语常用汉字短词与含「機能/時間/難しい/話す/開く」等日语新字体的自然译文不应误判重译
        assertFalse(ScreenTranslateCodec.needsLanguageRetry("屏幕共享中", "画面共有中", TranslateLanguage.JA))
        assertFalse(ScreenTranslateCodec.needsLanguageRetry("未分类", "未分類", TranslateLanguage.JA))
        assertFalse(
            ScreenTranslateCodec.needsLanguageRetry(
                "我觉得一款输入法不仅要打字好用，还要有实用功能。",
                "入力ソフトは使いやすさだけでなく、実用的な機能も必要だと思います。",
                TranslateLanguage.JA,
            ),
        )
    }

    @Test
    fun `stream parser emits lines incrementally as newlines arrive`() {
        val parser = ScreenTranslateStreamParser()
        // 第一条尚未换行，不提前释放残片
        assertTrue(parser.feedPartial("[0] 你").isEmpty())
        // 第一条换行且第二条正在吐字：立即吐出第 0 条
        val first = parser.feedPartial("[0] 你好\n[1] 世")
        assertEquals(mapOf(0 to "你好"), first)
        // 流结束时补吐最后一条，并还原 \n
        val tail = parser.finish("[0] 你好\n[1] 世界\\n再见")
        assertEquals(mapOf(1 to "世界\n再见"), tail)
    }

    @Test
    fun `chunkItems respects char and count limits`() {
        val items = (0 until 5).map { ScreenTranslateItem(it, "a".repeat(60)) }
        val batches = ScreenTranslateCodec.chunkItems(items, maxCharsPerBatch = 160, maxItemsPerBatch = 3)
        assertEquals(3, batches.size)
        assertEquals(listOf(0, 1), batches[0].map { it.id })
        assertEquals(listOf(2, 3), batches[1].map { it.id })
        assertEquals(listOf(4), batches[2].map { it.id })
    }
}
