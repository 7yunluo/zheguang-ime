// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppWordsTest {

    @Test
    fun `同一应用里常打的词排在前面`() {
        val words = AppWords.empty()
        words.record("com.tencent.mm", "收到")
        words.record("com.tencent.mm", "收到")
        words.record("com.tencent.mm", "好的")
        assertEquals(listOf("收到", "好的"), words.top("com.tencent.mm"))
    }

    @Test
    fun `不同应用互不影响`() {
        val words = AppWords.empty()
        words.record("com.tencent.mm", "收到")
        words.record("com.taobao.taobao", "发货")
        assertEquals(listOf("发货"), words.top("com.taobao.taobao"))
    }

    @Test
    fun `落盘后能读回来`() {
        val words = AppWords.empty()
        words.record("com.tencent.mm", "收到")
        val restored = AppWords.parse(words.toText())
        assertEquals(listOf("收到"), restored.top("com.tencent.mm"))
    }

    @Test
    fun `词满后仍能记录新词`() {
        val words = AppWords.empty()
        repeat(AppWords.MAX_WORDS) { index ->
            words.record("com.test", "词" + ('一'.code + index).toChar())
        }
        words.record("com.test", "新词")
        assertTrue(words.top("com.test", AppWords.MAX_WORDS).contains("新词"))
    }

    @Test
    fun `应用满后仍能记录新应用`() {
        val words = AppWords.empty()
        repeat(AppWords.MAX_APPS) { index -> words.record("com.test.$index", "收到") }
        words.record("com.test.new", "发货")
        assertEquals(listOf("发货"), words.top("com.test.new"))
    }

    @Test
    fun `超长词不记录`() {
        val words = AppWords.empty()
        words.record("com.test", "中".repeat(TypingStats.MAX_WORD_LENGTH + 1))
        assertTrue(words.top("com.test", AppWords.MAX_WORDS).isEmpty())
    }

    @Test
    fun `读取超出上限的词表时裁到上限`() {
        val text = buildString {
            repeat(AppWords.MAX_APPS + 1) { index -> append("com.test.$index\t收到\t1\n") }
        }
        val words = AppWords.parse(text)
        assertEquals(AppWords.MAX_APPS, words.toText().lineSequence().count { it.isNotBlank() })
    }

    @Test
    fun `繁体词按简体记录并合并`() {
        val words = AppWords.empty()
        words.record("com.test", "電腦")
        words.record("com.test", "电脑")
        assertEquals(listOf("电脑"), words.top("com.test"))
    }
}
