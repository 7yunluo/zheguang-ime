// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale

/**
 * 英文词表，按前缀补全候选并按词频排序。
 *
 * [vocabulary] 保留词频表里的行序（不排序、不去重），英文联想的 bigram 表就用这个行号当 id。
 * 所有词面与词频摊平存入原始数组（5 个数组替代约 19 万个常驻对象），按字典序二分查找。
 */
class EnglishDictionary private constructor(
    private val chars: ByteArray,
    private val starts: IntArray,
    private val frequencies: IntArray,
    private val sortedToVocabId: IntArray,
    private val vocabToSorted: IntArray,
) {

    /** 唯一单词数。 */
    val size: Int get() = frequencies.size

    /** 词频最高的词频值，给打分做归一化用。 */
    val topFrequency: Int = frequencies.maxOrNull() ?: 0

    /** 按词频表原始行序暴露的只读词表视图，不常驻数万个独立 String 对象。 */
    val vocabulary: List<String> = object : AbstractList<String>(), RandomAccess {
        override val size: Int get() = vocabToSorted.size
        override fun get(index: Int): String = wordAt(vocabToSorted[index])
    }

    /** 词在词频表里的行号，取不到时返回 -1。 */
    fun idOf(word: String): Int {
        if (word.isEmpty() || size == 0) return -1
        val key = word.lowercase(Locale.ROOT)
        val index = lowerBound(key)
        return if (index < size && equalsWord(index, key)) sortedToVocabId[index] else -1
    }

    /** 整词命中时返回原词（大小写按词表），否则 null。 */
    fun exact(word: String): String? {
        if (word.isEmpty() || size == 0) return null
        val key = word.lowercase(Locale.ROOT)
        val index = lowerBound(key)
        return if (index < size && equalsWord(index, key)) wordAt(index) else null
    }

    /** 词的词频，取不到时 0。 */
    fun frequencyOf(word: String): Int {
        if (word.isEmpty() || size == 0) return 0
        val key = word.lowercase(Locale.ROOT)
        val index = lowerBound(key)
        return if (index < size && equalsWord(index, key)) frequencies[index] else 0
    }

    /**
     * 取以 [prefix] 开头的单词，按词频从高到低排列。
     *
     * 精确匹配的单词固定排第一，其余候选最多返回 [limit] 条。
     */
    fun candidates(prefix: String, limit: Int = DEFAULT_LIMIT): List<String> {
        if (prefix.isEmpty() || limit <= 0 || size == 0) return emptyList()
        val key = prefix.lowercase(Locale.ROOT)
        var index = lowerBound(key)
        var exactIdx = -1
        // 原始 IntArray 小顶堆，按词频保留最高的 limit 个下标，只对最终结果构造 String
        val heap = IntArray(limit)
        var heapSize = 0
        while (index < size && startsWithWord(index, key)) {
            if (exactIdx < 0 && equalsWord(index, key)) exactIdx = index
            val freq = frequencies[index]
            if (heapSize < limit) {
                heap[heapSize] = index
                siftUp(heap, heapSize)
                heapSize++
            } else if (freq > frequencies[heap[0]]) {
                heap[0] = index
                siftDown(heap, heapSize, 0)
            }
            index++
        }
        if (heapSize == 0) return emptyList()
        // 把前 heapSize 个下标按 (词频降序, 字典序升序即下标升序) 排好
        val picked = heap.copyOf(heapSize)
        sortPicked(picked)
        if (exactIdx < 0) {
            return List(picked.size) { wordAt(picked[it]) }
        }
        val out = ArrayList<String>(minOf(limit, picked.size + 1))
        out.add(wordAt(exactIdx))
        for (idx in picked) {
            if (idx == exactIdx) continue
            if (out.size >= limit) break
            out.add(wordAt(idx))
        }
        return out
    }

    private fun wordAt(index: Int): String {
        val from = starts[index]
        val len = starts[index + 1] - from
        val buf = CharArray(len)
        for (i in 0 until len) buf[i] = (chars[from + i].toInt() and 0xFF).toChar()
        return String(buf)
    }

    private fun compareWord(index: Int, key: String): Int {
        val from = starts[index]
        val len = starts[index + 1] - from
        val keyLen = key.length
        val shared = minOf(len, keyLen)
        for (i in 0 until shared) {
            val diff = (chars[from + i].toInt() and 0xFF) - key[i].code
            if (diff != 0) return diff
        }
        return len - keyLen
    }

    private fun equalsWord(index: Int, key: String): Boolean {
        val from = starts[index]
        val len = starts[index + 1] - from
        if (len != key.length) return false
        for (i in 0 until len) {
            if ((chars[from + i].toInt() and 0xFF) != key[i].code) return false
        }
        return true
    }

    private fun startsWithWord(index: Int, prefix: String): Boolean {
        val from = starts[index]
        val len = starts[index + 1] - from
        val pLen = prefix.length
        if (len < pLen) return false
        for (i in 0 until pLen) {
            if ((chars[from + i].toInt() and 0xFF) != prefix[i].code) return false
        }
        return true
    }

    private fun lowerBound(prefix: String): Int {
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (compareWord(mid, prefix) < 0) low = mid + 1 else high = mid
        }
        return low
    }

    private fun siftUp(heap: IntArray, startPos: Int) {
        var pos = startPos
        val idx = heap[pos]
        val freq = frequencies[idx]
        while (pos > 0) {
            val parent = (pos - 1) ushr 1
            val parentIdx = heap[parent]
            if (freq >= frequencies[parentIdx]) break
            heap[pos] = parentIdx
            pos = parent
        }
        heap[pos] = idx
    }

    private fun siftDown(heap: IntArray, size: Int, startPos: Int) {
        var pos = startPos
        val idx = heap[pos]
        val freq = frequencies[idx]
        val half = size ushr 1
        while (pos < half) {
            var child = (pos shl 1) + 1
            val right = child + 1
            if (right < size && frequencies[heap[right]] < frequencies[heap[child]]) {
                child = right
            }
            if (freq <= frequencies[heap[child]]) break
            heap[pos] = heap[child]
            pos = child
        }
        heap[pos] = idx
    }

    private fun sortPicked(picked: IntArray) {
        for (i in 1 until picked.size) {
            val idx = picked[i]
            val freq = frequencies[idx]
            var j = i - 1
            while (j >= 0) {
                val other = picked[j]
                val otherFreq = frequencies[other]
                if (otherFreq > freq || (otherFreq == freq && other < idx)) break
                picked[j + 1] = other
                j--
            }
            picked[j + 1] = idx
        }
    }

    companion object {
        const val RESOURCE: String = "/english_words.txt"
        const val DEFAULT_LIMIT: Int = 50

        val shared: EnglishDictionary by lazy {
            val stream = EnglishDictionary::class.java.getResourceAsStream(RESOURCE)
                ?: error("缺少英文词表资源 $RESOURCE")
            stream.use { load(it) }
        }

        /** 从 `单词<TAB>词频` 文本加载词表。 */
        fun load(stream: InputStream): EnglishDictionary {
            val freqMap = HashMap<String, Int>(65536)
            val lastIdMap = HashMap<String, Int>(65536)
            val vocabWords = ArrayList<String>(65536)
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { lines ->
                lines.forEach { line ->
                    val text = line.trim()
                    if (text.isEmpty() || text.startsWith("#")) return@forEach
                    val tab = text.indexOf('\t')
                    if (tab <= 0) return@forEach
                    val word = text.substring(0, tab).trim().lowercase(Locale.ROOT)
                    val tab2 = text.indexOf('\t', tab + 1)
                    val freqText = (if (tab2 < 0) text.substring(tab + 1) else text.substring(tab + 1, tab2)).trim()
                    val frequency = freqText.toIntOrNull() ?: return@forEach
                    if (word.isEmpty() || frequency <= 0 || word.any { it !in 'a'..'z' }) return@forEach
                    // 行序就是 bigram 表里的 id，重复行也要占位，不能去重
                    val rowId = vocabWords.size
                    vocabWords.add(word)
                    lastIdMap[word] = rowId
                    val prev = freqMap[word]
                    if (prev == null || frequency > prev) freqMap[word] = frequency
                }
            }
            val sortedWords = freqMap.keys.toTypedArray()
            sortedWords.sort()
            val count = sortedWords.size
            var totalBytes = 0
            for (word in sortedWords) totalBytes += word.length

            val chars = ByteArray(totalBytes)
            val starts = IntArray(count + 1)
            val frequencies = IntArray(count)
            val sortedToVocabId = IntArray(count)
            val wordToSorted = HashMap<String, Int>((count / 0.75f).toInt().coerceAtLeast(16) + 1)

            var pos = 0
            for (i in 0 until count) {
                val word = sortedWords[i]
                starts[i] = pos
                for (k in 0 until word.length) chars[pos++] = word[k].code.toByte()
                frequencies[i] = freqMap[word]!!
                sortedToVocabId[i] = lastIdMap[word]!!
                wordToSorted[word] = i
            }
            starts[count] = pos

            val vocabToSorted = IntArray(vocabWords.size) { rowId -> wordToSorted[vocabWords[rowId]]!! }
            return EnglishDictionary(chars, starts, frequencies, sortedToVocabId, vocabToSorted)
        }
    }
}
