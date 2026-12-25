// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmartPunctuationTest {

    @Test
    fun `keeps half-width punctuation after digits for decimals ip time ratio and dates`() {
        // 软键盘全角标点与实体键盘半角标点均智能保半角
        assertEquals(".", SmartPunctuation.resolve(".", PunctLanguage.CHINESE, beforeCursor = "3").text)
        assertEquals(".", SmartPunctuation.resolve("。", PunctLanguage.CHINESE, beforeCursor = "3").text)
        assertEquals(".", SmartPunctuation.resolve("。", PunctLanguage.CHINESE, beforeCursor = "192.168.1").text)
        assertEquals(":", SmartPunctuation.resolve(":", PunctLanguage.CHINESE, beforeCursor = "12").text)
        assertEquals(":", SmartPunctuation.resolve("：", PunctLanguage.CHINESE, beforeCursor = "16").text)
        assertEquals(",", SmartPunctuation.resolve(",", PunctLanguage.CHINESE, beforeCursor = "1").text)
        assertEquals("-", SmartPunctuation.resolve("-", PunctLanguage.CHINESE, beforeCursor = "2026").text)
        assertEquals("/", SmartPunctuation.resolve("/", PunctLanguage.CHINESE, beforeCursor = "2026").text)

        val dotResult = SmartPunctuation.resolve("。", PunctLanguage.CHINESE, beforeCursor = "3")
        assertTrue(dotResult.keptHalfWidth)
        assertEquals("。", dotResult.rollbackOriginal)
    }

    @Test
    fun `keeps half-width punctuation inside URLs versions code identifiers and emails`() {
        assertEquals(":", SmartPunctuation.resolve(":", PunctLanguage.CHINESE, beforeCursor = "https").text)
        assertEquals(":", SmartPunctuation.resolve("：", PunctLanguage.CHINESE, beforeCursor = "http").text)
        assertEquals("/", SmartPunctuation.resolve("/", PunctLanguage.CHINESE, beforeCursor = "https:").text)
        assertEquals("/", SmartPunctuation.resolve("/", PunctLanguage.CHINESE, beforeCursor = "https:/").text)
        assertEquals(".", SmartPunctuation.resolve(".", PunctLanguage.CHINESE, beforeCursor = "https://github").text)
        assertEquals(".", SmartPunctuation.resolve("。", PunctLanguage.CHINESE, beforeCursor = "v1").text)
        assertEquals(".", SmartPunctuation.resolve(".", PunctLanguage.CHINESE, beforeCursor = "foo_bar").text)
        assertEquals(":", SmartPunctuation.resolve(":", PunctLanguage.CHINESE, beforeCursor = "foo_bar").text)
        assertEquals(".", SmartPunctuation.resolve("。", PunctLanguage.CHINESE, beforeCursor = "user@host").text)
        assertEquals("/", SmartPunctuation.resolve("/", PunctLanguage.CHINESE, beforeCursor = "a").text)
        assertEquals(".", SmartPunctuation.resolve(".", PunctLanguage.CHINESE, beforeCursor = "a/b").text)
        assertEquals(".", SmartPunctuation.resolve(".", PunctLanguage.CHINESE, beforeCursor = "www").text)
        // 纯英文无前置汉字时逗号保半角，中文句子里的英文词后逗号保全角
        assertEquals(",", SmartPunctuation.resolve(",", PunctLanguage.CHINESE, beforeCursor = "hello").text)
        assertEquals(",", SmartPunctuation.resolve("，", PunctLanguage.CHINESE, beforeCursor = "hello world").text)
    }

    @Test
    fun `preserves full-width Chinese punctuation in normal Chinese prose`() {
        assertEquals("。", SmartPunctuation.resolve(".", PunctLanguage.CHINESE, beforeCursor = "今天天气真好").text)
        assertEquals("，", SmartPunctuation.resolve(",", PunctLanguage.CHINESE, beforeCursor = "你好").text)
        assertEquals("：", SmartPunctuation.resolve(":", PunctLanguage.CHINESE, beforeCursor = "时间").text)
        assertEquals("，", SmartPunctuation.resolve(",", PunctLanguage.CHINESE, beforeCursor = "我用了Python").text)
        assertEquals("。", SmartPunctuation.resolve("。", PunctLanguage.CHINESE, beforeCursor = "我用了Python").text)
        assertEquals("？", SmartPunctuation.resolve("?", PunctLanguage.CHINESE, beforeCursor = "3").text)
        assertEquals("。", SmartPunctuation.resolve("。", PunctLanguage.CHINESE, beforeCursor = "第3").text)
    }

    @Test
    fun `balances Chinese quotes from cursor context instead of always emitting closing quote`() {
        // 无自动配对时按光标前未闭合引号数量决定开/合
        val open1 = SmartPunctuation.resolve("\"", PunctLanguage.CHINESE, beforeCursor = "他说", autoPair = false)
        assertEquals("“", open1.text)
        assertTrue(open1.nextQuoteState.double)

        val close1 = SmartPunctuation.resolve("\"", PunctLanguage.CHINESE, beforeCursor = "他说“你好", autoPair = false)
        assertEquals("”", close1.text)
        assertFalse(close1.nextQuoteState.double)

        val open2 = SmartPunctuation.resolve("\"", PunctLanguage.CHINESE, beforeCursor = "他说“你好”，又说", autoPair = false)
        assertEquals("“", open2.text)

        val singleOpen = SmartPunctuation.resolve("'", PunctLanguage.CHINESE, beforeCursor = "所谓", autoPair = false)
        assertEquals("‘", singleOpen.text)
        val singleClose = SmartPunctuation.resolve("'", PunctLanguage.CHINESE, beforeCursor = "所谓‘重点", autoPair = false)
        assertEquals("’", singleClose.text)
    }

    @Test
    fun `supports auto-pairing in Chinese and English code while protecting contractions`() {
        val cnParen = SmartPunctuation.resolve("(", PunctLanguage.CHINESE, beforeCursor = "说明", autoPair = true)
        assertEquals("（）", cnParen.text)
        assertEquals(1, cnParen.cursorOffsetFromEnd)
        assertEquals('）', cnParen.autoPairedClose)

        val enParen = SmartPunctuation.resolve("(", PunctLanguage.ENGLISH, beforeCursor = "foo", autoPair = true, englishAutoPair = true)
        assertEquals("()", enParen.text)
        assertEquals(1, enParen.cursorOffsetFromEnd)

        val enBrace = SmartPunctuation.resolve("{", PunctLanguage.ENGLISH, beforeCursor = "if (x) ", autoPair = true, englishAutoPair = true)
        assertEquals("{}", enBrace.text)
        assertEquals('}', enBrace.autoPairedClose)

        val enQuote = SmartPunctuation.resolve("\"", PunctLanguage.ENGLISH, beforeCursor = "msg = ", autoPair = true, englishAutoPair = true)
        assertEquals("\"\"", enQuote.text)
        assertEquals('"', enQuote.autoPairedClose)

        // 缩写 don't 绝不自动补出双单引号 don''t
        val apostrophe = SmartPunctuation.resolve("'", PunctLanguage.ENGLISH, beforeCursor = "don", autoPair = true, englishAutoPair = true)
        assertEquals("'", apostrophe.text)
        assertNull(apostrophe.autoPairedClose)
        assertEquals(0, apostrophe.cursorOffsetFromEnd)
    }

    @Test
    fun `skips already-present closing bracket and detects empty pair for backspace`() {
        val skip = SmartPunctuation.resolve(")", PunctLanguage.CHINESE, beforeCursor = "（内容", afterCursor = "）", autoPair = true)
        assertTrue(skip.skipClosing)
        assertEquals("", skip.text)

        val skipEn = SmartPunctuation.resolve(")", PunctLanguage.ENGLISH, beforeCursor = "foo(x", afterCursor = ")", autoPair = true, englishAutoPair = true)
        assertTrue(skipEn.skipClosing)

        assertTrue(SmartPunctuation.shouldDeleteEmptyPair("（", "）"))
        assertTrue(SmartPunctuation.shouldDeleteEmptyPair("前文“", "”后文"))
        assertTrue(SmartPunctuation.shouldDeleteEmptyPair("foo(", ")"))
        assertTrue(SmartPunctuation.shouldDeleteEmptyPair("x = \"", "\""))
        assertFalse(SmartPunctuation.shouldDeleteEmptyPair("（内容", "）"))
        assertFalse(SmartPunctuation.shouldDeleteEmptyPair("（", "】"))
    }

    @Test
    fun `retracts English auto trailing space before closing and separating punctuation`() {
        for (mark in listOf(",", ".", "?", "!", ":", ";", ")", "]")) {
            val res = SmartPunctuation.resolve(
                raw = mark,
                language = PunctLanguage.ENGLISH,
                beforeCursor = "hello ",
                hasAutoTrailingSpace = true,
                autoPair = false,
            )
            assertEquals(1, res.deleteBefore, "mark $mark should retract space")
            assertEquals(mark, res.text)
            assertTrue(res.retractedSpace)
        }
        // 非自动尾空格时不收回
        val manual = SmartPunctuation.resolve(",", PunctLanguage.ENGLISH, beforeCursor = "hello ", hasAutoTrailingSpace = false)
        assertEquals(0, manual.deleteBefore)
        assertFalse(manual.retractedSpace)
    }

    @Test
    fun `hardware context-aware overload keeps URL and version punctuation half-width`() {
        val q = HardwareKeys.QuoteState()
        assertEquals(":", HardwareKeys.punctuation(':', false, "https", q).first)
        assertEquals(".", HardwareKeys.punctuation('.', false, "v1", q).first)
        assertEquals(".", HardwareKeys.punctuation('.', false, "192.168.1", q).first)
        assertEquals("，", HardwareKeys.punctuation(',', false, "你好", q).first)
        assertEquals("“", HardwareKeys.punctuation('"', false, "他说", q).first)
        assertEquals("”", HardwareKeys.punctuation('"', false, "他说“对", q).first)
    }
}
