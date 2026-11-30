// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnglishBigramTest {

    private val dictionary = EnglishDictionary.load(
        """
        the	1000
        thank	500
        you	900
        your	300
        """.trimIndent().byteInputStream(),
    )

    /** 按 `build_en_bigram.py` 的格式拼一份小表：[rows] 是「前词 id → (后继 id, 量化概率)」。 */
    private fun table(rows: Map<Int, List<Pair<Int, Int>>>, count: Int = dictionary.vocabulary.size): ByteArray {
        val offsets = IntArray(count + 1)
        var position = 0
        for (index in 0 until count) {
            offsets[index] = position
            position += rows[index]?.size ?: 0
        }
        offsets[count] = position
        val out = ByteArrayOutputStream()
        out.write("ZGEB".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(1, 0))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(count).array())
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(hash()).array())
        for (offset in offsets) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(offset).array())
        }
        for (index in 0 until count) {
            for ((next, quantized) in rows[index].orEmpty()) {
                out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(next.toShort()).array())
                out.write(quantized)
            }
        }
        return out.toByteArray()
    }

    /** 与 Kotlin 侧 vocabularyHash 相同的算法，测试里自己算一份当表头。 */
    private fun hash(): Int {
        var value = 0x811C9DC5.toInt()
        for (word in dictionary.vocabulary) {
            for (byte in word.toByteArray(Charsets.UTF_8)) value = (value xor (byte.toInt() and 0xFF)) * 0x01000193
            value = (value xor 0x0A) * 0x01000193
        }
        return value
    }

    @Test
    fun readsRowsInOrderWithProbability() {
        val thank = dictionary.idOf("thank")
        val you = dictionary.idOf("you")
        val your = dictionary.idOf("your")
        val bigram = assertNotNull(
            EnglishBigram.parse(table(mapOf(thank to listOf(you to 255, your to 128))), dictionary),
        )
        val next = bigram.nextWords("thank")
        assertEquals(listOf("you", "your"), next.map { it.first })
        assertEquals(0f, next[0].second, 0.001f)
        assertTrue(next[1].second < -5f, "低量化值要落在 log 概率的低分段：${next[1]}")
    }

    @Test
    fun limitCutsTheRow() {
        val thank = dictionary.idOf("thank")
        val bigram = assertNotNull(
            EnglishBigram.parse(
                table(mapOf(thank to listOf(dictionary.idOf("you") to 255, dictionary.idOf("your") to 200))),
                dictionary,
            ),
        )
        assertEquals(listOf("you"), bigram.nextWords("thank", limit = 1).map { it.first })
    }

    @Test
    fun unknownWordHasNoRow() {
        val bigram = assertNotNull(EnglishBigram.parse(table(emptyMap()), dictionary))
        assertTrue(bigram.nextWords("nope").isEmpty())
        assertEquals(0, bigram.entryCount)
    }

    @Test
    fun rejectsTableBuiltForAnotherVocabulary() {
        val bytes = table(mapOf(dictionary.idOf("thank") to listOf(dictionary.idOf("you") to 255)))
        val other = EnglishDictionary.load("hello\t10\n".byteInputStream())
        assertNull(EnglishBigram.parse(bytes, other), "词表对不上时应拒绝加载")
        assertNull(EnglishBigram.parse(ByteArray(4), dictionary), "表头不全时应拒绝加载")
    }

    @Test
    fun shippedTableIsUsable() {
        val bigram = assertNotNull(EnglishBigram.shared, "随包的 en_bigram.bin 应能加载")
        assertTrue(bigram.entryCount > 50_000, "词对太少：${bigram.entryCount}")
        assertTrue(bigram.nextWords("thank").any { it.first == "you" }, "thank 后面应该有 you")
        assertTrue(bigram.nextWords("how").any { it.first == "to" }, "how 后面应该有 to")
        assertTrue(bigram.nextWords("i").isNotEmpty(), "i 后面应该有候选")
    }
}
