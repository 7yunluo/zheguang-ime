// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.pow

/**
 * 联想底表：1–4 字上下文 → 最常接的几个词，带条件概率。
 *
 * 资源 `assoc_cont.tsv.gz` 由 `dict/build_continuation.py` 生成，每行 `上下文<TAB>后继词<TAB>概率`，
 * 按上下文排序。表摊平成字符串池加偏移数组存放，逐条建成对象要多占几十兆堆。
 */
object ContinuationTable {

    private const val RESOURCE = "/assoc_cont.tsv.gz"

    /** 上下文最长几个字，与生成脚本的 `MAX_CONTEXT` 一致。 */
    private const val MAX_CONTEXT = 4

    /** 后继词最长几个字，超过的当脏数据丢掉。 */
    private const val MAX_WORD = 6

    /** 整个上下文表的摊平存储。 */
    private class Rows(
        val contextPool: CharArray,
        val contextOffset: IntArray,
        val start: IntArray,
        val text: CharArray,
        /** 低 6 位存词长（≤ 6），高 26 位存 [text] 偏移（支持 6700 万字符），省掉整张 ShortArray。 */
        val span: IntArray,
        /** 条件概率（0..1）按 16 位无符号定点数存储，精度 ~1.5e-5，省掉一半 FloatArray。 */
        val probability: ShortArray,
    ) {
        val rowCount: Int get() = contextOffset.size - 1
        fun wordAt(index: Int): String {
            val packed = span[index]
            return String(text, packed ushr LENGTH_BITS, packed and LENGTH_MASK)
        }
        fun probabilityAt(index: Int): Float = (probability[index].toInt() and 0xFFFF) / PROB_SCALE
    }

    private const val LENGTH_BITS = 6
    private const val LENGTH_MASK = (1 shl LENGTH_BITS) - 1
    private const val MAX_POOL_OFFSET = (1 shl (32 - LENGTH_BITS)) - 1
    private const val PROB_SCALE = 65535f

    private val rows: Rows? by lazy { load() }

    /** 表是否加载成功。 */
    val available: Boolean get() = rows != null

    /** 启动预热：把联想底表读进内存。 */
    fun warm() {
        rows
    }

    /** 一条联想候选：词面与它在上下文下的条件概率。 */
    data class Word(val text: String, val probability: Float)

    /**
     * [text] 后面最可能接的几个词。
     *
     * 取末尾那串汉字，按 4→1 字后缀回退；[wholeWordOnly] 为真时跳过 1 字回退行——
     * 上屏的是整词，接下来只接下一个词，不再把它补成以它开头的长词。
     */
    fun candidates(
        text: String,
        limit: Int = 10,
        wholeWordOnly: Boolean = false,
        singleCharLimit: Int = 0,
    ): List<Word> {
        val table = rows ?: return emptyList()
        if (limit <= 0) return emptyList()
        var tailStart = text.length
        while (tailStart > 0 && text[tailStart - 1] in '一'..'鿿') tailStart--
        val tailLen = text.length - tailStart
        if (tailLen == 0) return emptyList()
        val longest = minOf(MAX_CONTEXT, tailLen)
        val shortest = if (wholeWordOnly) 2 else 1
        for (length in longest downTo shortest) {
            val row = table.indexOf(text, text.length - length, length)
            if (row < 0) continue
            val first = table.start[row]
            val count = table.start[row + 1] - first
            if (count <= 0) continue
            // 单字上文歧义最大，只回退到 1 个字的那一行少给几条，免得整行都是噪声
            val cap = if (length == 1 && singleCharLimit > 0) minOf(limit, singleCharLimit) else limit
            val result = ArrayList<Word>(minOf(cap, count))
            for (index in first until first + count) {
                result.add(Word(table.wordAt(index), table.probabilityAt(index)))
                if (result.size >= cap) break
            }
            if (result.isNotEmpty()) return result
        }
        return emptyList()
    }

    /** Stupid-Backoff 回退系数（Brants et al. 2007 推荐区间 ~0.4）。 */
    private const val STUPID_BACKOFF = 0.42f

    /** 整词上文在多字后缀候选不足时回退到 1 字后缀的保守折减系数。 */
    private const val WHOLE_WORD_SINGLE_CHAR_BACKOFF = 0.08f

    /**
     * 级联 Stupid-Backoff 查询：从 4 字后缀平滑回退合并至短后缀，兼顾长上文精准度与候选丰富度。
     *
     * `assoc_cont.tsv.gz` 单行最多只有 6 个词（常仅 2–4 个）；级联回退让精确长后缀的高概率词稳居前列，
     * 同时由 3/2 字后缀补齐第 5–20 个合理续写词，避免预测栏词数匮乏。
     */
    fun candidatesCascading(
        text: String,
        limit: Int = 20,
        wholeWordOnly: Boolean = false,
        singleCharLimit: Int = 12,
    ): List<Word> {
        val table = rows ?: return emptyList()
        if (limit <= 0) return emptyList()
        var tailStart = text.length
        while (tailStart > 0 && text[tailStart - 1] in '一'..'鿿') tailStart--
        val tailLen = text.length - tailStart
        if (tailLen == 0) return emptyList()
        val longest = minOf(MAX_CONTEXT, tailLen)
        val bestByWord = LinkedHashMap<String, Float>(limit * 2)
        var matchedLongest = -1

        for (length in longest downTo 1) {
            if (length == 1 && wholeWordOnly) {
                // 整词上文：仅当 2–4 字后缀合计不足以撑满首屏时，才用极低权重从末字补尾槽候选
                if (longest < 2 || bestByWord.size >= 8) break
            }
            val row = table.indexOf(text, text.length - length, length)
            if (row < 0) continue
            val first = table.start[row]
            val count = table.start[row + 1] - first
            if (count <= 0) continue

            if (matchedLongest < 0) matchedLongest = length
            val dropped = (matchedLongest - length).coerceAtLeast(0)
            val backoff = if (length == 1 && wholeWordOnly) {
                WHOLE_WORD_SINGLE_CHAR_BACKOFF
            } else {
                STUPID_BACKOFF.pow(dropped)
            }
            val rowCap = if (length == 1 && singleCharLimit > 0) minOf(limit, singleCharLimit) else limit
            var takenInRow = 0
            for (index in first until first + count) {
                val word = table.wordAt(index)
                val prob = table.probabilityAt(index) * backoff
                val prev = bestByWord[word]
                if (prev == null || prob > prev) {
                    bestByWord[word] = prob
                }
                takenInRow++
                if (takenInRow >= rowCap) break
            }
            if (bestByWord.size >= limit && length <= 2) break
        }
        if (bestByWord.isEmpty()) return emptyList()
        return bestByWord.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { Word(it.key, it.value) }
    }

    private fun Rows.indexOf(query: String, qFrom: Int, qLen: Int): Int {
        var low = 0
        var high = rowCount - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val cmp = compareContext(mid, query, qFrom, qLen)
            when {
                cmp < 0 -> low = mid + 1
                cmp > 0 -> high = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    private fun Rows.compareContext(row: Int, query: String, qFrom: Int, qLen: Int): Int {
        val cFrom = contextOffset[row]
        val cLen = contextOffset[row + 1] - cFrom
        val common = minOf(cLen, qLen)
        for (i in 0 until common) {
            val diff = contextPool[cFrom + i].code - query[qFrom + i].code
            if (diff != 0) return diff
        }
        return cLen - qLen
    }

    /**
     * 读表：先把整份解压成一个字符缓冲，再逐字节扫过去。
     *
     * 逐行 `split('\t')` 会为每行留下三个短字符串，几十万行下来光是 GC 就要几百毫秒，
     * 所以这里改成在字符缓冲上手动切列。
     */
    private fun load(): Rows? {
        val stream: InputStream = ContinuationTable::class.java.getResourceAsStream(RESOURCE)
            ?: return null

        var contextPool = CharArray(1 shl 17)
        var contextPoolSize = 0
        var contextOffset = IntArray(1 shl 12)
        var contextCount = 0
        var start = IntArray(1 shl 12)
        // start[row] 是这一行的第一条，第一行从 0 起
        var startSize = 1
        var pool = CharArray(1 shl 18)
        var poolSize = 0
        var span = IntArray(1 shl 12)
        var probability = ShortArray(1 shl 12)
        var filled = 0

        try {
            // 流式滑窗读 64K 字符，避免把解压后的整张 ~30MB 表先拷进一个大 CharArray
            var chars = CharArray(1 shl 16)
            var buffered = 0
            GZIPInputStream(stream, 1 shl 16).reader(Charsets.UTF_8).use { reader ->
                var eof = false
                while (!eof) {
                    if (buffered == chars.size) {
                        chars = chars.copyOf(chars.size * 2)
                    }
                    val read = reader.read(chars, buffered, chars.size - buffered)
                    val total = if (read < 0) {
                        eof = true
                        buffered
                    } else {
                        buffered + read
                    }
                    var pos = 0
                    while (pos < total) {
                        var lineEnd = pos
                        while (lineEnd < total && chars[lineEnd] != '\n') lineEnd++
                        if (lineEnd == total && !eof) break
                        // 三列：上下文、词、概率
                        var first = pos
                        while (first < lineEnd && chars[first] != '\t') first++
                        var second = first + 1
                        while (second < lineEnd && chars[second] != '\t') second++
                        if (first < lineEnd && second < lineEnd) {
                            val contextStart = pos
                            val contextEnd = first
                            val contextLen = contextEnd - contextStart
                            val prevStart = if (contextCount > 0) contextOffset[contextCount - 1] else 0
                            val same = contextCount > 0 && matchesRange(
                                chars, contextStart, contextLen,
                                contextPool, prevStart, contextPoolSize - prevStart,
                            )
                            if (!same) {
                                if (contextCount > 0) {
                                    // 换上下文就在这里另起一行
                                    if (startSize == start.size) start = start.copyOf(start.size * 2)
                                    start[startSize] = filled
                                    startSize++
                                }
                                while (contextPoolSize + contextLen > contextPool.size) {
                                    contextPool = contextPool.copyOf(contextPool.size * 2)
                                }
                                if (contextCount + 1 >= contextOffset.size) {
                                    contextOffset = contextOffset.copyOf(contextOffset.size * 2)
                                }
                                chars.copyInto(contextPool, contextPoolSize, contextStart, contextEnd)
                                contextPoolSize += contextLen
                                contextCount++
                                contextOffset[contextCount] = contextPoolSize
                            }
                            val wordLength = second - first - 1
                            if (wordLength in 1..MAX_WORD && poolSize <= MAX_POOL_OFFSET) {
                                while (poolSize + wordLength > pool.size) {
                                    val grown = CharArray(pool.size * 2)
                                    pool.copyInto(grown)
                                    pool = grown
                                }
                                if (filled == span.size) {
                                    val grown = filled * 2
                                    span = span.copyOf(grown)
                                    probability = probability.copyOf(grown)
                                }
                                chars.copyInto(pool, poolSize, first + 1, second)
                                span[filled] = (poolSize shl LENGTH_BITS) or wordLength
                                val prob = parseProbability(chars, second + 1, lineEnd).coerceIn(0f, 1f)
                                probability[filled] = (prob * PROB_SCALE + 0.5f).toInt().toShort()
                                poolSize += wordLength
                                filled++
                            }
                        }
                        pos = lineEnd + 1
                    }
                    buffered = if (pos < total) {
                        val remaining = total - pos
                        if (pos > 0) chars.copyInto(chars, 0, pos, total)
                        remaining
                    } else {
                        0
                    }
                }
            }
        } catch (_: Throwable) {
            return null
        }
        if (contextCount == 0) return null
        if (startSize == start.size) start = start.copyOf(start.size * 2)
        start[startSize] = filled
        startSize++
        return Rows(
            contextPool = contextPool.copyOf(contextPoolSize),
            contextOffset = contextOffset.copyOf(contextCount + 1),
            start = start.copyOf(startSize),
            text = pool.copyOf(poolSize),
            span = span.copyOf(filled),
            probability = probability.copyOf(filled),
        )
    }

    /** 两个字符数组区间是否完全相等。 */
    private fun matchesRange(
        a: CharArray,
        aFrom: Int,
        aLen: Int,
        b: CharArray,
        bFrom: Int,
        bLen: Int,
    ): Boolean {
        if (aLen != bLen) return false
        for (i in 0 until aLen) {
            if (a[aFrom + i] != b[bFrom + i]) return false
        }
        return true
    }

    /** 解析 `0.123456` 这种定点小数，不建字符串。 */
    private fun parseProbability(chars: CharArray, from: Int, until: Int): Float {
        var value = 0.0
        var scale = 0.1
        var afterPoint = false
        for (index in from until until) {
            val c = chars[index]
            if (c == '.') {
                afterPoint = true
                continue
            }
            if (c !in '0'..'9') continue
            val digit = c - '0'
            if (afterPoint) {
                value += digit * scale
                scale *= 0.1
            } else {
                value = value * 10 + digit
            }
        }
        return value.toFloat()
    }

}
