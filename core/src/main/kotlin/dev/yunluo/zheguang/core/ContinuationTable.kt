// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.exp

/** 对话连续表。每个汉字占 15 位，额外一位区分句首和普通后缀。 */
object ContinuationTable {
    private const val MAX_CONTEXT = 4
    private const val START = 1L shl 60
    private const val CHAR_BITS = 15
    private val probabilities = FloatArray(256) { exp(-it / 20.0).toFloat() }
    private val rows: Rows? by lazy { load() }

    val available: Boolean get() = rows != null

    fun warm() {
        rows
    }

    data class Word(val text: String, val probability: Float)

    /** 旧的单行查询只用最长匹配后缀，保留整词跳过单字回退的行为。 */
    fun candidates(
        text: String,
        limit: Int = 10,
        wholeWordOnly: Boolean = false,
        singleCharLimit: Int = 0,
    ): List<Word> {
        val table = rows ?: return emptyList()
        if (limit <= 0) return emptyList()
        val tail = SessionContext.tailOf(text, MAX_CONTEXT)
        val shortest = if (wholeWordOnly) 2 else 1
        for (length in tail.length downTo shortest) {
            val row = table.find(tail, length)
            if (row < 0) continue
            val cap = if (length == 1 && singleCharLimit > 0) minOf(limit, singleCharLimit) else limit
            return table.entries(row, cap).map { Word(table.word(it), table.probability(it)) }
        }
        return emptyList()
    }

    /**
     * 依次插入更长的后缀和完整句首。稀疏行保留更多短后缀的概率，
     * 其中回退比例为 20 / (20 + 上文出现次数)，建表时已量化。
     */
    fun candidatesCascading(
        text: String,
        limit: Int = 20,
        wholeWordOnly: Boolean = false,
        singleCharLimit: Int = 12,
        sentenceStart: Boolean = true,
    ): List<Word> {
        if (limit <= 0) return emptyList()
        val table = rows ?: return emptyList()
        val tail = SessionContext.tailOf(text, MAX_CONTEXT)
        if (tail.isEmpty() || wholeWordOnly && tail.length == 1) return emptyList()
        val scores = LinkedHashMap<String, Float>()
        fun blend(row: Int, cap: Int) {
            if (row < 0) return
            val backoff = table.backoff(row)
            if (backoff == 0f) scores.clear()
            for (entry in scores.entries) entry.setValue(entry.value * backoff)
            for (index in table.entries(row, cap)) {
                val word = table.word(index)
                scores[word] = (scores[word] ?: 0f) + table.probability(index) * (1f - backoff)
            }
        }
        for (length in 1..tail.length) {
            val cap = if (length == 1 && singleCharLimit > 0) singleCharLimit else Int.MAX_VALUE
            blend(table.find(tail, length), cap)
        }
        if (sentenceStart && tail.length == text.length) {
            blend(table.find(tail, tail.length, START), Int.MAX_VALUE)
        }
        return scores.entries.sortedByDescending { it.value }.take(limit).map { Word(it.key, it.value) }
    }

    /** 直接在连续的二进制列上二分查找，避免为每条搭配创建常驻对象。 */
    private class Rows(
        private val data: ByteBuffer,
        private val count: Int,
        entries: Int,
        words: Int,
    ) {
        private val starts = count * 8
        private val shares = starts + (count + 1) * 4
        private val wordIds = shares + count
        private val scores = wordIds + entries * 2
        private val offsets = scores + entries
        private val text = offsets + (words + 1) * 4

        fun find(tail: String, length: Int, flag: Long = 0L): Int {
            var key = 0L
            for (i in tail.length - length until tail.length) {
                key = (key shl CHAR_BITS) or (tail[i] - '一' + 1).toLong()
            }
            key = key or flag
            var low = 0
            var high = count - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val current = data.getLong(mid * 8)
                when {
                    current < key -> low = mid + 1
                    current > key -> high = mid - 1
                    else -> return mid
                }
            }
            return -1
        }

        fun entries(row: Int, limit: Int): IntRange {
            val first = data.getInt(starts + row * 4)
            val size = data.getInt(starts + (row + 1) * 4) - first
            return first until first + minOf(size, limit)
        }

        fun word(index: Int): String {
            val id = data.getChar(wordIds + index * 2).code
            val first = data.getInt(offsets + id * 4)
            val length = data.getInt(offsets + (id + 1) * 4) - first
            return String(CharArray(length) { data.getChar(text + (first + it) * 2) })
        }

        fun probability(index: Int): Float = probabilities[data.get(scores + index).toInt() and 255]
        fun backoff(row: Int): Float = (data.get(shares + row).toInt() and 255) / 255f
    }

    private fun load(): Rows? {
        val stream = ContinuationTable::class.java.getResourceAsStream("/next_words.bin.gz") ?: return null
        return runCatching {
            stream.use {
                DataInputStream(GZIPInputStream(it, 65536)).use { input ->
                    require(input.readInt() == 0x5A474E31) // ZGN1
                    val count = Integer.reverseBytes(input.readInt())
                    val entries = Integer.reverseBytes(input.readInt())
                    val words = Integer.reverseBytes(input.readInt())
                    val chars = Integer.reverseBytes(input.readInt())
                    require(count in 1..2_000_000 && entries in count..5_000_000)
                    require(words in 1..65536 && chars in words..words * 6)
                    val bytes = ByteArray(count * 13 + entries * 3 + words * 4 + chars * 2 + 8)
                    input.readFully(bytes)
                    require(input.read() == -1)
                    Rows(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), count, entries, words)
                }
            }
        }.getOrNull()
    }
}
