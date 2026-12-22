// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.pow

/**
 * 静态联想表：词 → 最常接的 3 个后继词，查询时从 4 字后缀往短回退。
 *
 * 资源 `assoc_zh.tsv.gz` 由 `dict/build_assoc.py` 从词对表生成。
 * 两张表摊平成连续字符池加偏移数组存放，避免 10 万条 `HashMap<String, List<String>>` 常驻三十多兆堆与百万级 GC 对象。
 */
object AssociationTable {

    private const val WORD_RESOURCE = "/assoc_zh.tsv.gz"

    private const val CHAR_RESOURCE = "/assoc_char.tsv.gz"

    /** 4 → 1 字的回退顺序，和后缀长度上限一致。 */
    private const val MAX_SUFFIX = 4

    /** 字符上下文表最多 3 字。 */
    private const val MAX_CHAR_SUFFIX = 3

    /** 摊平后的只读联想表：全部键与后继词存在 5 个原始数组里，按 UTF-16 键序二分查找。 */
    private class FlatTable(
        val keyChars: CharArray,
        val keyOffsets: IntArray,
        val valRowStarts: IntArray,
        val valChars: CharArray,
        val valOffsets: IntArray,
    ) {
        val size: Int get() = keyOffsets.size - 1

        fun isNotEmpty(): Boolean = size > 0

        fun indexOf(query: String, from: Int, len: Int): Int {
            var low = 0
            var high = size - 1
            while (low <= high) {
                val mid = (low + high) ushr 1
                val cmp = compareKey(mid, query, from, len)
                when {
                    cmp < 0 -> low = mid + 1
                    cmp > 0 -> high = mid - 1
                    else -> return mid
                }
            }
            return -1
        }

        fun containsKey(key: String): Boolean = key.isNotEmpty() && indexOf(key, 0, key.length) >= 0

        fun rowContainsValue(row: Int, target: String): Boolean {
            val from = valRowStarts[row]
            val until = valRowStarts[row + 1]
            val targetLen = target.length
            for (i in from until until) {
                val vStart = valOffsets[i]
                val vLen = valOffsets[i + 1] - vStart
                if (vLen != targetLen) continue
                var eq = true
                for (k in 0 until targetLen) {
                    if (valChars[vStart + k] != target[k]) {
                        eq = false
                        break
                    }
                }
                if (eq) return true
            }
            return false
        }

        fun appendRowValues(row: Int, out: MutableList<String>) {
            val from = valRowStarts[row]
            val until = valRowStarts[row + 1]
            for (i in from until until) {
                val vStart = valOffsets[i]
                val vLen = valOffsets[i + 1] - vStart
                out.add(String(valChars, vStart, vLen))
            }
        }

        private fun compareKey(row: Int, query: String, qFrom: Int, qLen: Int): Int {
            val kFrom = keyOffsets[row]
            val kLen = keyOffsets[row + 1] - kFrom
            val common = minOf(kLen, qLen)
            for (i in 0 until common) {
                val diff = keyChars[kFrom + i].code - query[qFrom + i].code
                if (diff != 0) return diff
            }
            return kLen - qLen
        }

        companion object {
            val EMPTY = FlatTable(
                keyChars = CharArray(0),
                keyOffsets = IntArray(1),
                valRowStarts = IntArray(1),
                valChars = CharArray(0),
                valOffsets = IntArray(1),
            )
        }
    }

    private val wordTable: FlatTable by lazy { load(WORD_RESOURCE) }

    private val charTable: FlatTable by lazy { load(CHAR_RESOURCE) }

    /** 表是否加载成功。 */
    val available: Boolean get() = wordTable.isNotEmpty() || charTable.isNotEmpty()

    /** [word] 是否为内置常见标准词。 */
    fun containsWord(word: String): Boolean = wordTable.containsKey(word)

    /** 静态词表里 [next] 是否常接在 [prev] 之后。 */
    fun hasAssociation(prev: String, next: String): Boolean {
        if (prev.isEmpty() || next.isEmpty()) return false
        val row = wordTable.indexOf(prev, 0, prev.length)
        return row >= 0 && wordTable.rowContainsValue(row, next)
    }

    /** 静态词表里紧跟在 2 字词 [prev2] 后的 2 字常见后继词（供语音 LM 搭配召回使用）。 */
    fun twoCharNext(prev2: String, limit: Int = 12): List<String> {
        if (prev2.length != 2 || limit <= 0) return emptyList()
        val row = wordTable.indexOf(prev2, 0, 2)
        if (row < 0) return emptyList()
        val raw = ArrayList<String>(8)
        wordTable.appendRowValues(row, raw)
        val out = ArrayList<String>(minOf(limit, raw.size))
        for (w in raw) {
            if (w.length == 2 && w.all { it in '\u4E00'..'\u9FFF' }) {
                out.add(w)
                if (out.size >= limit) break
            }
        }
        return out
    }

    /** 启动预热：把两张静态联想表读进内存。 */
    fun warm() {
        wordTable
        charTable
    }

    /**
     * [text] 后面最可能接的几个词。
     *
     * 从长后缀往短回退；同一长度先词表后字符表（精确词上下文更可信），用长上下文优先。
     */
    fun candidates(text: String, limit: Int = 3): List<String> {
        val key = text.trim()
        if (key.isEmpty() || limit <= 0) return emptyList()
        val result = ArrayList<String>(limit * 2)
        val totalLen = key.length
        for (length in minOf(MAX_SUFFIX, totalLen) downTo 1) {
            val start = totalLen - length
            val wordRow = wordTable.indexOf(key, start, length)
            if (wordRow >= 0) wordTable.appendRowValues(wordRow, result)
            if (length <= MAX_CHAR_SUFFIX) {
                val charRow = charTable.indexOf(key, start, length)
                if (charRow >= 0) charTable.appendRowValues(charRow, result)
            }
            if (result.isNotEmpty()) break
        }
        return result.distinct().take(limit)
    }

    private const val CASCADE_LENGTH_DECAY = 0.52
    private const val CASCADE_RANK_DECAY = 0.72
    private const val CHAR_TABLE_FACTOR = 0.82

    /**
     * 级联后缀回退查询：合并 4→1 字词表与字符表的常用搭配，长后缀与词表精确命中权重更高，
     * 突破单行仅 3 个词的限制以补齐高质量固定搭配。
     */
    fun candidatesCascading(text: String, limit: Int = 16): List<Pair<String, Double>> {
        val key = text.trim()
        if (key.isEmpty() || limit <= 0) return emptyList()
        val scores = LinkedHashMap<String, Double>(limit * 2)
        val totalLen = key.length
        var matchedLongest = -1
        val rowBuffer = ArrayList<String>(8)

        for (length in minOf(MAX_SUFFIX, totalLen) downTo 1) {
            val start = totalLen - length
            val wordRow = wordTable.indexOf(key, start, length)
            val charRow = if (length <= MAX_CHAR_SUFFIX) charTable.indexOf(key, start, length) else -1
            if (wordRow < 0 && charRow < 0) continue

            if (matchedLongest < 0) matchedLongest = length
            val lenFactor = CASCADE_LENGTH_DECAY.pow((matchedLongest - length).coerceAtLeast(0))

            if (wordRow >= 0) {
                rowBuffer.clear()
                wordTable.appendRowValues(wordRow, rowBuffer)
                for ((idx, word) in rowBuffer.withIndex()) {
                    val s = lenFactor * CASCADE_RANK_DECAY.pow(idx)
                    if (s > (scores[word] ?: 0.0)) scores[word] = s
                }
            }
            if (charRow >= 0) {
                rowBuffer.clear()
                charTable.appendRowValues(charRow, rowBuffer)
                for ((idx, word) in rowBuffer.withIndex()) {
                    val s = lenFactor * CHAR_TABLE_FACTOR * CASCADE_RANK_DECAY.pow(idx)
                    if (s > (scores[word] ?: 0.0)) scores[word] = s
                }
            }
            if (scores.size >= limit && length <= 2) break
        }
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key to it.value }
    }

    private fun load(resource: String): FlatTable {
        val stream: InputStream = AssociationTable::class.java.getResourceAsStream(resource)
            ?: return FlatTable.EMPTY
        // 先用行序临时缓冲收齐键值（键覆盖语义与 HashMap 一致），排好序后一次摊平进 5 个原始数组
        val rawMap = HashMap<String, String>(16384)
        try {
            stream.use { raw ->
                GZIPInputStream(raw, 1 shl 16).bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val tab = line.indexOf('\t')
                        if (tab <= 0) continue
                        val key = line.substring(0, tab)
                        val rest = line.substring(tab + 1)
                        rawMap[key] = rest
                    }
                }
            }
        } catch (_: Throwable) {
            return FlatTable.EMPTY
        }
        if (rawMap.isEmpty()) return FlatTable.EMPTY
        val sortedKeys = rawMap.keys.toTypedArray()
        sortedKeys.sort()

        val rowCount = sortedKeys.size
        var totalKeyChars = 0
        var totalValCount = 0
        var totalValChars = 0
        for (key in sortedKeys) {
            totalKeyChars += key.length
            val rest = rawMap[key]!!
            var pos = 0
            val len = rest.length
            while (pos <= len) {
                val next = rest.indexOf('\t', pos)
                val end = if (next < 0) len else next
                if (end > pos) {
                    totalValCount++
                    totalValChars += (end - pos)
                }
                if (next < 0) break
                pos = next + 1
            }
        }

        val keyChars = CharArray(totalKeyChars)
        val keyOffsets = IntArray(rowCount + 1)
        val valRowStarts = IntArray(rowCount + 1)
        val valChars = CharArray(totalValChars)
        val valOffsets = IntArray(totalValCount + 1)

        var kCharPos = 0
        var vCount = 0
        var vCharPos = 0
        for (row in 0 until rowCount) {
            val key = sortedKeys[row]
            keyOffsets[row] = kCharPos
            key.toCharArray(keyChars, kCharPos)
            kCharPos += key.length

            valRowStarts[row] = vCount
            val rest = rawMap[key]!!
            var pos = 0
            val len = rest.length
            while (pos <= len) {
                val next = rest.indexOf('\t', pos)
                val end = if (next < 0) len else next
                if (end > pos) {
                    valOffsets[vCount] = vCharPos
                    rest.toCharArray(valChars, vCharPos, pos, end)
                    vCharPos += (end - pos)
                    vCount++
                }
                if (next < 0) break
                pos = next + 1
            }
        }
        keyOffsets[rowCount] = kCharPos
        valRowStarts[rowCount] = vCount
        valOffsets[vCount] = vCharPos

        return FlatTable(
            keyChars = keyChars,
            keyOffsets = keyOffsets,
            valRowStarts = valRowStarts,
            valChars = valChars,
            valOffsets = valOffsets,
        )
    }
}
