// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 英文联想表：每个词后面最常接的几个词与概率。
 *
 * 数据由 `dict/build_en_bigram.py` 生成，词的 id 就是 `english_words.txt` 的行号，
 * 所以跟着 [EnglishDictionary] 一起用；资源缺失或与词表对不上时 [shared] 为 null，联想退回只看本机词对。
 */
class EnglishBigram private constructor(
    private val dictionary: EnglishDictionary,
    private val offsets: IntArray,
    private val data: ByteArray,
    private val dataStart: Int,
) {

    /** 表里一共多少条词对。 */
    val entryCount: Int get() = offsets.lastOrNull() ?: 0

    /** [word] 后面最常接的几个词，按概率降序；[limit] <= 0 表示全部。 */
    fun nextWords(word: String, limit: Int = DEFAULT_LIMIT): List<Pair<String, Float>> {
        val id = dictionary.idOf(word)
        if (id < 0 || id + 1 >= offsets.size) return emptyList()
        val from = offsets[id]
        val to = offsets[id + 1]
        if (to <= from) return emptyList()
        val count = if (limit <= 0) to - from else minOf(limit, to - from)
        val words = ArrayList<Pair<String, Float>>(count)
        for (index in from until from + count) {
            val at = dataStart + index * ENTRY_BYTES
            if (at < 0 || at + ENTRY_BYTES > data.size) break
            val nextId = (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8)
            val quantized = data[at + 2].toInt() and 0xFF
            val next = dictionary.vocabulary.getOrNull(nextId) ?: continue
            words.add(next to logProbability(quantized))
        }
        return words
    }

    companion object {
        const val RESOURCE: String = "/en_bigram.bin"
        const val DEFAULT_LIMIT: Int = 5

        /** u8 量化的下限：q = 0 对应的 log 概率，与 `build_en_bigram.py` 的 `LOG_MIN` 一致。 */
        const val LOG_MIN: Float = -11f

        private const val ENTRY_BYTES = 3
        private const val HEADER_BYTES = 14
        private const val MAGIC = "ZGEB"
        private const val VERSION = 1

        /** 随包联想表；资源缺失或与词表版本不一致时为 null。 */
        val shared: EnglishBigram? by lazy {
            runCatching {
                val stream = EnglishBigram::class.java.getResourceAsStream(RESOURCE) ?: return@runCatching null
                parse(stream.use { it.readBytes() }, EnglishDictionary.shared)
            }.getOrNull()
        }

        /** 解析一份联想表；表头不对或与 [dictionary] 的词表不一致时返回 null。 */
        internal fun parse(bytes: ByteArray, dictionary: EnglishDictionary): EnglishBigram? {
            if (bytes.size < HEADER_BYTES) return null
            if (String(bytes, 0, 4, Charsets.US_ASCII) != MAGIC) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if ((bytes[4].toInt() and 0xFF) != VERSION) return null
            val count = buffer.getInt(6)
            val hash = buffer.getInt(10)
            if (count != dictionary.vocabulary.size) return null
            if (hash != vocabularyHash(dictionary.vocabulary)) return null
            val offsetsSize = (count + 1) * 4
            if (bytes.size < HEADER_BYTES + offsetsSize) return null
            val offsets = IntArray(count + 1) { buffer.getInt(HEADER_BYTES + it * 4) }
            return EnglishBigram(dictionary, offsets, bytes, HEADER_BYTES + offsetsSize)
        }

        /** 词表内容的 FNV-1a，与 `build_en_bigram.py` 的 `vocab_hash` 一致。 */
        private fun vocabularyHash(words: List<String>): Int {
            var value = 0x811C9DC5.toInt()
            for (word in words) {
                for (byte in word.toByteArray(Charsets.UTF_8)) {
                    value = (value xor (byte.toInt() and 0xFF)) * 0x01000193
                }
                value = (value xor 0x0A) * 0x01000193
            }
            return value
        }

        /** u8 换回 log 概率：255 → 0（概率 1），0 → [LOG_MIN]。 */
        private fun logProbability(quantized: Int): Float =
            LOG_MIN * (1f - quantized / 255f)
    }
}
