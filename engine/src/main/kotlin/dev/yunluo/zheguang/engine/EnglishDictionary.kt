// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import kotlin.math.ln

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
     * 惰性构建的 1-delete SymSpell 索引（覆盖词频最高的 [SYMSPELL_MAX_WORDS] 个词），
     * 用于 <0.5ms 恢复 edit-1 拼写错字（漏字、多字、替换与相邻转置）。
     */
    private val symSpellDeletes: Map<String, IntArray> by lazy { buildSymSpellIndex() }

    /**
     * 取以 [prefix] 开头的单词，按词频从高到低排列；
     * 自动支持常见缩写展开（如 `dont`→`don't`、`im`→`I'm`、`i`→`I`）及 edit-1 拼写纠错恢复。
     *
     * 精确匹配的单词或高优先缩写排在最前，其余候选最多返回 [limit] 条。
     */
    fun candidates(
        prefix: String,
        limit: Int = DEFAULT_LIMIT,
        includeTypos: Boolean = true,
    ): List<String> {
        if (prefix.isEmpty() || limit <= 0 || size == 0) return emptyList()
        val key = prefix.lowercase(Locale.ROOT)
        val contraction = contractionFor(key)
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
        val picked = if (heapSize > 0) heap.copyOf(heapSize).also { sortPicked(it) } else IntArray(0)
        val out = ArrayList<String>(limit)
        val seen = HashSet<String>(limit * 2)
        fun addWord(word: String) {
            if (out.size < limit && seen.add(word)) out.add(word)
        }

        // 1. 缩写优先：无歧义缩写（如 dont→don't、im→I'm、i→I）置顶；
        //    与常见实词重名（如 its/lets）时若存在精确词，实词与缩写占据前两位。
        var promoteTypoBeforeRareExact = false
        val typoSuggestions = if (includeTypos && contraction == null && key.length >= 2 &&
            key.all { it in 'a'..'z' }
        ) {
            if (exactIdx < 0) {
                if (picked.isEmpty()) {
                    suggestTypos(key, limit = minOf(limit, 5))
                } else if (key.length >= 4) {
                    val bestPrefixFreq = frequencies[picked[0]]
                    suggestTypos(key, limit = 2).filter { frequencyOf(it) > bestPrefixFreq.toLong() * 20L }
                } else if (key.length == 3) {
                    val bestPrefixFreq = frequencies[picked[0]]
                    suggestTypos(key, limit = 2).filter {
                        it.length == 3 && frequencyOf(it) > bestPrefixFreq.toLong() * 50L
                    }
                } else {
                    emptyList()
                }
            } else if (key.length >= 4 && topFrequency >= 500 && frequencies[exactIdx] < topFrequency / 500) {
                // 精确命中为极冷僻词（如 helo）但存在高词频 edit-1 纠错词（如 hello）时，同时给出高频纠错词
                val exactFreq = frequencies[exactIdx].toLong().coerceAtLeast(1L)
                val strong = suggestTypos(key, limit = 2).filter { frequencyOf(it) > exactFreq * 50L }
                if (strong.isNotEmpty() && frequencyOf(strong.first()) > exactFreq * 150L) {
                    promoteTypoBeforeRareExact = true
                }
                strong
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        if (contraction != null) {
            val keepExactFirst = exactIdx >= 0 && key in AMBIGUOUS_CONTRACTION_KEYS
            if (keepExactFirst) {
                addWord(wordAt(exactIdx))
                addWord(contraction)
            } else {
                addWord(contraction)
                if (exactIdx >= 0) addWord(wordAt(exactIdx))
            }
        } else if (promoteTypoBeforeRareExact) {
            for (typo in typoSuggestions) addWord(typo)
            if (exactIdx >= 0) addWord(wordAt(exactIdx))
        } else {
            if (exactIdx >= 0) addWord(wordAt(exactIdx))
            for (typo in typoSuggestions) addWord(typo)
        }

        for (idx in picked) {
            if (out.size >= limit) break
            addWord(wordAt(idx))
        }
        return out
    }

    /**
     * 基于 1-delete SymSpell 索引 + O(L) 相邻转置的极速 edit-1 拼写纠错。
     *
     * 覆盖：`teh→the`、`recieve→receive`、`definately→definitely`、`becuase→because`、
     * `helol→hello`、`wprld→world`、`helo→hello`、`helllo→hello` 等常见拼写错误。
     */
    fun suggestTypos(input: String, limit: Int = 5): List<String> {
        if (limit <= 0 || size == 0 || input.length < 2) return emptyList()
        val key = input.lowercase(Locale.ROOT)
        if (key.any { it !in 'a'..'z' }) return emptyList()

        val bestCost = HashMap<Int, Double>(16)
        fun record(wordIdx: Int, cost: Double) {
            if (wordIdx < 0 || wordIdx >= size) return
            val prev = bestCost[wordIdx]
            if (prev == null || cost < prev) bestCost[wordIdx] = cost
        }

        val neighbors = Correction.defaultNeighbors

        // 1. O(L) 相邻字符转置（teh→the、recieve→receive、becuase→because、helol→hello）
        val buf = key.toCharArray()
        for (i in 0 until buf.lastIndex) {
            if (buf[i] == buf[i + 1]) continue
            val tmp = buf[i]
            buf[i] = buf[i + 1]
            buf[i + 1] = tmp
            val idx = exactIndex(String(buf))
            if (idx >= 0) record(idx, 0.85)
            buf[i + 1] = buf[i]
            buf[i] = tmp
        }

        // 2. 直接在 SymSpell 索引里查 key：命中比 key 多 1 个字母的漏打词（如 helo→hello、tomorow→tomorrow）
        val deletes = symSpellDeletes
        deletes[key]?.let { matches ->
            for (idx in matches) {
                val cand = wordAt(idx)
                val missingDoubled = isSingleDoubledDiff(key, cand)
                record(idx, if (missingDoubled) 0.95 else 1.20)
            }
        }

        // 3. 删去 key 的每个位置：
        //    (3a) 直接命中词表 -> 多打 1 个字母（helllo→hello、thee→the）；
        //    (3b) 命中 SymSpell 索引 -> 等长替换 1 个字母（definately→definitely、wprld→world、hwllo→hello）。
        val n = key.length
        for (i in 0 until n) {
            val del = if (i == 0) {
                key.substring(1)
            } else if (i == n - 1) {
                key.substring(0, n - 1)
            } else {
                key.substring(0, i) + key.substring(i + 1)
            }
            if (del.length >= 2) {
                val extraIdx = exactIndex(del)
                if (extraIdx >= 0) {
                    val isDoubled = (i > 0 && key[i] == key[i - 1]) || (i + 1 < n && key[i] == key[i + 1])
                    record(extraIdx, if (isDoubled) 0.90 else 1.22)
                }
            }
            deletes[del]?.let { matches ->
                for (idx in matches) {
                    val candLen = starts[idx + 1] - starts[idx]
                    if (candLen != n) continue
                    val from = starts[idx]
                    var diffPos = -1
                    var diffCount = 0
                    for (p in 0 until n) {
                        val c = (chars[from + p].toInt() and 0xFF).toChar()
                        if (c != key[p]) {
                            diffPos = p
                            diffCount++
                            if (diffCount > 1) break
                        }
                    }
                    if (diffCount != 1) continue
                    val targetChar = (chars[from + diffPos].toInt() and 0xFF).toChar()
                    val typedChar = key[diffPos]
                    val isAdjacentKey = targetChar in neighbors[typedChar].orEmpty()
                    val cost = if (isAdjacentKey) 1.00 else 1.30
                    record(idx, cost)
                }
            }
        }

        if (bestCost.isEmpty()) return emptyList()
        val firstChar = key[0]
        return bestCost.entries
            .map { (idx, editCost) ->
                val sameStart = (chars[starts[idx]].toInt() and 0xFF).toChar() == firstChar
                val effectiveCost = if (sameStart) editCost - 0.15 else editCost
                val score = ln(1.0 + frequencies[idx].toDouble()) - effectiveCost * 2.4
                idx to score
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { wordAt(it.first) }
    }

    private fun exactIndex(key: String): Int {
        if (key.isEmpty() || size == 0) return -1
        val idx = lowerBound(key)
        return if (idx < size && equalsWord(idx, key)) idx else -1
    }

    /** 判定 [longer] 是否只是把 [shorter] 里的某个字母叠写了一次（如 helo → hello）。 */
    private fun isSingleDoubledDiff(shorter: String, longer: String): Boolean {
        if (longer.length != shorter.length + 1) return false
        var i = 0
        var j = 0
        var skipped = false
        while (i < shorter.length && j < longer.length) {
            if (shorter[i] == longer[j]) {
                i++
                j++
            } else if (!skipped) {
                val matchesPrev = j > 0 && longer[j] == longer[j - 1]
                val matchesNext = j + 1 < longer.length && longer[j] == longer[j + 1]
                if (!matchesPrev && !matchesNext) return false
                skipped = true
                j++
            } else {
                return false
            }
        }
        return true
    }

    private fun buildSymSpellIndex(): Map<String, IntArray> {
        if (size == 0) return emptyMap()
        val order = IntArray(size) { it }
        // 取词频最高的 SYMSPELL_MAX_WORDS 个词建立 1-delete 索引
        val topIndices = if (size <= SYMSPELL_MAX_WORDS) {
            order.sortedByDescending { frequencies[it] }
        } else {
            val heap = IntArray(SYMSPELL_MAX_WORDS)
            var hSize = 0
            for (i in 0 until size) {
                val len = starts[i + 1] - starts[i]
                if (len !in 2..20) continue
                if (hSize < SYMSPELL_MAX_WORDS) {
                    heap[hSize] = i
                    siftUp(heap, hSize)
                    hSize++
                } else if (frequencies[i] > frequencies[heap[0]]) {
                    heap[0] = i
                    siftDown(heap, hSize, 0)
                }
            }
            heap.copyOf(hSize).sortedByDescending { frequencies[it] }
        }

        val buckets = HashMap<String, MutableList<Int>>(topIndices.size * 4)
        for (wordIdx in topIndices) {
            val len = starts[wordIdx + 1] - starts[wordIdx]
            if (len !in 2..20) continue
            val word = wordAt(wordIdx)
            for (i in 0 until len) {
                // 连续同字母只生成一次 delete 键
                if (i > 0 && word[i] == word[i - 1]) continue
                val del = if (i == 0) {
                    word.substring(1)
                } else if (i == len - 1) {
                    word.substring(0, len - 1)
                } else {
                    word.substring(0, i) + word.substring(i + 1)
                }
                val list = buckets.getOrPut(del) { ArrayList(2) }
                if (list.size < SYMSPELL_BUCKET_CAP) {
                    list.add(wordIdx)
                }
            }
        }
        val compact = HashMap<String, IntArray>(buckets.size)
        for ((k, v) in buckets) {
            compact[k] = v.toIntArray()
        }
        return compact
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
        private const val SYMSPELL_MAX_WORDS: Int = 25_000
        private const val SYMSPELL_BUCKET_CAP: Int = 6

        /** 常用无撇号英文缩写到标准写法的映射（含独立 `i` → `I`）。 */
        val CONTRACTIONS: Map<String, String> = mapOf(
            "i" to "I",
            "im" to "I'm",
            "ive" to "I've",
            "ill" to "I'll",
            "id" to "I'd",
            "dont" to "don't",
            "cant" to "can't",
            "wont" to "won't",
            "its" to "it's",
            "youre" to "you're",
            "youve" to "you've",
            "youll" to "you'll",
            "youd" to "you'd",
            "thats" to "that's",
            "didnt" to "didn't",
            "doesnt" to "doesn't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "werent" to "weren't",
            "hasnt" to "hasn't",
            "havent" to "haven't",
            "hadnt" to "hadn't",
            "wouldnt" to "wouldn't",
            "couldnt" to "couldn't",
            "shouldnt" to "shouldn't",
            "weve" to "we've",
            "theyre" to "they're",
            "theyve" to "they've",
            "theyll" to "they'll",
            "theyd" to "they'd",
            "hes" to "he's",
            "shes" to "she's",
            "whats" to "what's",
            "whos" to "who's",
            "wheres" to "where's",
            "heres" to "here's",
            "theres" to "there's",
            "lets" to "let's",
            "wouldve" to "would've",
            "couldve" to "could've",
            "shouldve" to "should've",
            "mustnt" to "mustn't",
            "neednt" to "needn't",
            "aint" to "ain't",
            "oclock" to "o'clock",
        )

        /** 本身也是高频独立实词的缩写键（精确词排第 1、缩写紧随第 2，两者都在前排）。 */
        private val AMBIGUOUS_CONTRACTION_KEYS: Set<String> = setOf("its", "lets")

        /** 查询输入对应的英文缩写标准写法（不区分大小写，无匹配时返回 null）。 */
        fun contractionFor(input: String): String? =
            if (input.isEmpty()) null else CONTRACTIONS[input.lowercase(Locale.ROOT)]

        val shared: EnglishDictionary by lazy {
            val stream = EnglishDictionary::class.java.getResourceAsStream(RESOURCE)
                ?: error("缺少英文词表资源 $RESOURCE")
            stream.use { load(it) }
        }

        /** 从 `单词<TAB>词频` 文本加载词表。 */
        fun load(stream: InputStream): EnglishDictionary {
            class Word(var frequency: Int, var lastId: Int, var sortedIndex: Int = 0)
            val entries = HashMap<String, Word>(65536)
            val vocabWords = ArrayList<Word>(65536)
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
                    val entry = entries.getOrPut(word) { Word(frequency, rowId) }
                    entry.lastId = rowId
                    entry.frequency = maxOf(entry.frequency, frequency)
                    vocabWords.add(entry)
                }
            }
            val sortedWords = entries.keys.toTypedArray()
            sortedWords.sort()
            val count = sortedWords.size
            var totalBytes = 0
            for (word in sortedWords) totalBytes += word.length

            val chars = ByteArray(totalBytes)
            val starts = IntArray(count + 1)
            val frequencies = IntArray(count)
            val sortedToVocabId = IntArray(count)

            var pos = 0
            for (i in 0 until count) {
                val word = sortedWords[i]
                starts[i] = pos
                for (k in 0 until word.length) chars[pos++] = word[k].code.toByte()
                val entry = entries.getValue(word)
                frequencies[i] = entry.frequency
                sortedToVocabId[i] = entry.lastId
                entry.sortedIndex = i
            }
            starts[count] = pos

            val vocabToSorted = IntArray(vocabWords.size) { rowId -> vocabWords[rowId].sortedIndex }
            return EnglishDictionary(chars, starts, frequencies, sortedToVocabId, vocabToSorted)
        }
    }
}
