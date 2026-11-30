// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WordListTest {

    @Test
    fun findsExactWordsOnly() {
        val words = WordList.of(sequenceOf("今天", "明天", "你好", "今天", "今天下午"))
        assertEquals(4, words.size)
        assertTrue("今天" in words)
        assertTrue("今天下午" in words)
        assertTrue("你好" in words)
        assertFalse("今" in words)
        assertFalse("今天下" in words)
        assertFalse("进提案吗" in words)
        assertFalse("" in words)
        assertFalse("你" in WordList.EMPTY)
    }

    @Test
    fun readsRimeDictBody() {
        val dict = """
            # Rime dictionary
            ---
            name: test
            ...
            我	wo	100
            今天	jin tian	50
            你好	ni hao	40
            # 注释
        """.trimIndent().lineSequence()
        val words = WordList.fromRimeDict(dict)
        assertEquals(2, words.size)
        assertTrue("今天" in words)
        assertTrue("你好" in words)
        assertFalse("name: test" in words)
    }
}
