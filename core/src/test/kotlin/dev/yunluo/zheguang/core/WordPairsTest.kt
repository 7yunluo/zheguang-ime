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

    @Test
    fun `后继词满了淘汰低频项而不是永久锁死新词`() {
        val pairs = WordPairs.empty()
        // 先填满 MAX_NEXT 个只出现过 1 次的后继词，其中一个高频词出现 5 次
        repeat(5) { pairs.record("我们", "一起") }
        for (i in 1 until WordPairs.MAX_NEXT) {
            pairs.record("我们", "路人$i")
        }
        // 再输入新搭配「出发」：不应被永久拒绝，高频词「一起」也不应被挤掉
        repeat(3) { pairs.record("我们", "出发") }
        val top = pairs.candidates("我们", limit = 4)
        assertEquals("一起", top[0])
        assertEquals("出发", top[1])
    }

    @Test
    fun `支持 45 天衰减、skip-gram、英文三元回退与中英跨语种词对及回滚`() {
        val pairs = WordPairs.empty()
        val t0 = 1_700_000_000L
        repeat(4) { pairs.record("提交", "PR", nowSec = t0) }
        repeat(2) { pairs.recordSkip("去", "接人", nowSec = t0) }
        repeat(3) { pairs.recordTrigram("looking", "forward", "to", nowSec = t0) }
        pairs.record("forward", "this", nowSec = t0)

        // 中英跨语种保留大小写
        assertEquals(listOf("PR"), pairs.candidates("提交", nowSec = t0))
        // 45 天半衰期衰减
        val w0 = pairs.decayedWeightOf("提交", "PR", nowSec = t0)
        val w45 = pairs.decayedWeightOf("提交", "PR", nowSec = t0 + 45L * 24L * 3600L)
        assertTrue(w45 in (w0 * 0.45)..(w0 * 0.55))

        // skip-gram 与英文 trigram 回退
        assertEquals("接人", pairs.skipCandidates("去", nowSec = t0).first().first)
        val tri = pairs.trigramCandidates("looking", "forward", nowSec = t0)
        assertEquals("to", tri.first().first)
        assertTrue(tri.any { it.first == "this" })

        // TSV 序列化往返保持 skip-gram 与词对
        val restored = WordPairs.parse(pairs.toText(t0), nowSec = t0)
        assertEquals(listOf("PR"), restored.candidates("提交", nowSec = t0))
        assertEquals("接人", restored.skipCandidates("去", nowSec = t0).first().first)

        // 原子回滚
        assertTrue(restored.decrement("提交", "PR", amount = 4.0, nowSec = t0))
        assertTrue(restored.candidates("提交", nowSec = t0).isEmpty())
    }
}
