// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WordPairsTest {

    @Test
    fun countsRecordedPairs() {
        val pairs = WordPairs.empty()
        repeat(3) { pairs.record("thank", "you") }
        pairs.record("thank", "god")

        assertEquals(listOf("you", "god"), pairs.candidates("thank"))
    }

    @Test
    fun ignoresEmptyAndSameWord() {
        val pairs = WordPairs.empty()
        pairs.record("", "you")
        pairs.record("the", "")
        pairs.record("the", "the")
        assertTrue(pairs.candidates("the").isEmpty())
        assertTrue(WordPairs.parse(pairs.toText()).candidates("the").isEmpty())
    }

    @Test
    fun sortsByCountAndLimits() {
        val pairs = WordPairs.empty()
        for ((word, count) in listOf("a" to 1, "b" to 5, "c" to 3, "d" to 2)) {
            repeat(count) { pairs.record("the", word) }
        }
        assertEquals(listOf("b", "c", "d", "a"), pairs.candidates("the"))
        assertEquals(3, pairs.candidates("the", limit = 3).size)
    }

    @Test
    fun survivesTextRoundTrip() {
        val pairs = WordPairs.empty()
        repeat(2) { pairs.record("see", "you") }
        pairs.record("see", "it")

        val restored = WordPairs.parse(pairs.toText())
        assertEquals(listOf("you", "it"), restored.candidates("see"))
    }

    @Test
    fun dropsBrokenLines() {
        val restored = WordPairs.parse(
            """
            好	久	3
            坏行
            bad	line	not-a-number
            好	久	0

            """.trimIndent(),
        )
        assertEquals(listOf("久"), restored.candidates("好"))
    }

    @Test
    fun `前缀满了淘汰次数最少的`() {
        val pairs = WordPairs.empty()
        repeat(WordPairs.MAX_PREFIXES) { index -> pairs.record("p$index", "w") }
        repeat(3) { pairs.record("new", "word") }

        assertEquals(listOf("word"), pairs.candidates("new"))
        val restored = WordPairs.parse(pairs.toText())
        assertEquals(listOf("word"), restored.candidates("new"))
        assertEquals(WordPairs.MAX_PREFIXES, pairs.toText().lineSequence().count { it.isNotBlank() })
    }

    @Test
    fun `并发记录与快照不会互相打断`() {
        val pairs = WordPairs.empty()
        val failures = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        val writers = (1..4).map { index ->
            thread {
                runCatching {
                    repeat(500) { pairs.record("p$index", "word") }
                }.onFailure(failures::add)
            }
        }
        val reader = thread {
            runCatching {
                repeat(500) { pairs.toText() }
            }.onFailure(failures::add)
        }
        writers.forEach { it.join() }
        reader.join()

        assertTrue(failures.isEmpty(), failures.toString())
        assertEquals(500, pairs.observations("p1"))
    }

    @Test
    fun `繁体词对按简体记录并合并`() {
        val pairs = WordPairs.empty()
        pairs.record("電腦", "語言")
        pairs.record("电脑", "语言")
        // 两种写法归一成同一个前缀与同一个后继词，次数累加
        assertEquals(2, pairs.observations("電腦"))
        assertEquals(2, pairs.observations("电脑"))
        assertEquals(listOf("语言"), pairs.candidates("電腦"))
    }
}
