// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.QuickPhrase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QuickPhraseTypingTest {

    private val phrases = listOf(
        QuickPhrase("公司", "晢珖输入法工作室"),
        QuickPhrase("qq", "123456789"),
        QuickPhrase("", "没有名字的短语"),
        QuickPhrase("邮箱", "abc@example.com\n第二行"),
    )

    @Test
    fun fullPinyinMatchesWholeName() {
        val entries = QuickPhraseTyping.index(phrases, QuickPhraseTyping.CodeMode.Full)
        assertEquals(listOf("晢珖输入法工作室"), QuickPhraseTyping.match(entries, "gongsi").map { it.text })
        // 音节分隔符不参与比对
        assertEquals(listOf("晢珖输入法工作室"), QuickPhraseTyping.match(entries, "gong'si").map { it.text })
        // 只打了一半不算
        assertTrue(QuickPhraseTyping.match(entries, "gong").isEmpty())
        // 名字是英文字母的原样比对
        assertEquals(listOf("123456789"), QuickPhraseTyping.match(entries, "QQ").map { it.text })
    }

    @Test
    fun doublePinyinUsesSchemeCode() {
        val entries = QuickPhraseTyping.index(
            phrases,
            QuickPhraseTyping.CodeMode.Double(DoublePinyinScheme.XIAOHE),
        )
        assertEquals(listOf("晢珖输入法工作室"), QuickPhraseTyping.match(entries, "gssi").map { it.text })
        // 双拼下打全拼不算命中
        assertTrue(QuickPhraseTyping.match(entries, "gongsi").isEmpty())
    }

    @Test
    fun nineKeyMatchesDigits() {
        val entries = QuickPhraseTyping.index(phrases, QuickPhraseTyping.CodeMode.Nine)
        assertEquals(listOf("晢珖输入法工作室"), QuickPhraseTyping.match(entries, "466474").map { it.text })
    }

    @Test
    fun candidateTextIsContentWithSingleLinePreview() {
        val entries = QuickPhraseTyping.index(phrases, QuickPhraseTyping.CodeMode.Full)
        val entry = QuickPhraseTyping.match(entries, "youxiang").single()
        // 候选栏上一行显示，上屏仍是带换行的完整内容
        assertEquals("abc@example.com 第二行", entry.display)
        assertEquals("abc@example.com\n第二行", entry.text)
    }

    @Test
    fun longContentIsTruncatedOnScreenOnly() {
        val text = "一".repeat(40)
        val entry = QuickPhraseTyping.index(
            listOf(QuickPhrase("长", text)),
            QuickPhraseTyping.CodeMode.Full,
        ).single()
        assertEquals(25, entry.display.length)
        assertTrue(entry.display.endsWith("…"))
        assertEquals(text, entry.text)
    }

    @Test
    fun namelessOrUnreadablePhrasesAreSkipped() {
        val entries = QuickPhraseTyping.index(
            listOf(QuickPhrase("", "没有名字"), QuickPhrase("🙂", "表情名"), QuickPhrase("有", "有的")),
            QuickPhraseTyping.CodeMode.Full,
        )
        assertEquals(listOf("有的"), entries.map { it.text })
    }
}
