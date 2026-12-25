// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.UserWordEntry

/**
 * 紧凑的用户词置顶编码索引。
 *
 * 基础词条（导入词库可能有几十万条）只保存按 64 位编码哈希排序的平行原始数组 `(hashes, indices)`，
 * 不再为每个编码桶常驻 `String`、`HashMap$Node` 与 `List` 包装对象；
 * 查桶时二分定位再回调 [codesOf] 复核精确编码，保证零哈希误报。
 * 会话内新学到的词与删除操作走极小的增量覆盖表与删除集，避免在主线程扫描整张表。
 */
class UserPriorityIndex private constructor(
    private val entries: List<UserWordEntry>,
    private val hashes: LongArray,
    private val indices: IntArray,
    private val codesOf: (UserWordEntry) -> List<String>,
) {

    /** 会话内新增或更新词频的词条覆盖表（按编码分桶），体量极小。 */
    private var overlay: HashMap<String, ArrayList<UserWordEntry>>? = null

    /** 被 [overlay] 替代的基础词条键（`词\t拼音`），查桶时跳过基础数组里的旧词频。 */
    private var overriddenKeys: HashSet<String>? = null

    /** 会话内已删除的词面，只屏蔽基础数组里的条目，不影响删后重新写入 [overlay] 的词。 */
    private var removedWords: HashSet<String>? = null

    /** 索引里的基础编码条目数（调试与单测用）。 */
    val indexedCodeCount: Int get() = hashes.size

    /** 按编码查出所有命中的用户词条目。 */
    fun lookup(code: String): List<UserWordEntry> {
        if (code.isEmpty()) return emptyList()
        val extra = overlay?.get(code)
        if (hashes.isEmpty()) {
            return if (extra.isNullOrEmpty()) emptyList() else ArrayList(extra)
        }
        val target = hash64(code)
        var pos = lowerBound(target)
        var result: ArrayList<UserWordEntry>? = null
        var single: UserWordEntry? = null
        val removed = removedWords
        val overridden = overriddenKeys
        var lastEntryIndex = -1
        while (pos < hashes.size && hashes[pos] == target) {
            val entryIndex = indices[pos]
            pos++
            if (entryIndex == lastEntryIndex) continue
            lastEntryIndex = entryIndex
            val entry = entries[entryIndex]
            if (removed != null && entry.word in removed) continue
            if (overridden != null && "${entry.word}\t${entry.pinyin}" in overridden) continue
            if (code !in codesOf(entry)) continue
            if (result != null) {
                result.add(entry)
            } else if (single == null) {
                single = entry
            } else {
                result = ArrayList<UserWordEntry>(4).apply {
                    add(single)
                    add(entry)
                }
            }
        }
        if (extra.isNullOrEmpty()) {
            return when {
                result != null -> result
                single != null -> listOf(single)
                else -> emptyList()
            }
        }
        val combined = result ?: ArrayList<UserWordEntry>(extra.size + if (single != null) 1 else 0).apply {
            if (single != null) add(single)
        }
        combined.addAll(extra)
        return combined
    }

    /**
     * 判断 [codes] 对应的编码桶（含完整码与末音节声母前缀桶，如 `uihz` + `uih`）中是否存在其他竞争用户词。
     *
     * 第一个编码按精确桶查竞争；后续前缀桶在指定 [prefixWordLength] > 0 时匹配同字长竞争词，
     * 从而在次选词（如 `适合`）存在后，打完整码或前缀码确认首选词（如 `时候`）也能记录真实用户次数。
     */
    fun hasCompetingWord(
        codes: List<String>,
        currentWord: String,
        prefixWordLength: Int = 0,
    ): Boolean {
        if (codes.isEmpty() || currentWord.isEmpty()) return false
        for (index in codes.indices) {
            val code = codes[index]
            if (code.isEmpty()) continue
            val bucket = lookup(code)
            if (bucket.isEmpty()) continue
            val hit = if (index == 0 || prefixWordLength <= 0) {
                bucket.any { it.word != currentWord }
            } else {
                bucket.any { it.word != currentWord && it.word.length == prefixWordLength }
            }
            if (hit) return true
        }
        return false
    }

    /** 增量新增或更新一条用户词；只改小覆盖表，不碰底层数组。 */
    fun upsert(entry: UserWordEntry) {
        val codes = codesOf(entry)
        if (codes.isEmpty()) return
        val map = overlay ?: HashMap<String, ArrayList<UserWordEntry>>().also { overlay = it }
        val keys = overriddenKeys ?: HashSet<String>().also { overriddenKeys = it }
        keys.add("${entry.word}\t${entry.pinyin}")
        for (code in codes) {
            if (code.isEmpty()) continue
            val bucket = map.getOrPut(code) { ArrayList(2) }
            val existing = bucket.indexOfFirst { it.word == entry.word && it.pinyin == entry.pinyin }
            if (existing >= 0) {
                bucket[existing] = entry
            } else {
                bucket.add(entry)
            }
        }
    }

    /** 增量删除某个词面的全部条目；基础数组走 O(1) 删除集，只清理极小的覆盖表。 */
    fun removeWord(word: String) {
        if (word.isEmpty()) return
        (removedWords ?: HashSet<String>().also { removedWords = it }).add(word)
        val map = overlay ?: return
        val iterator = map.entries.iterator()
        while (iterator.hasNext()) {
            val bucket = iterator.next().value
            bucket.removeAll { it.word == word }
            if (bucket.isEmpty()) iterator.remove()
        }
    }

    private fun lowerBound(target: Long): Int {
        var low = 0
        var high = hashes.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (hashes[mid] < target) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        return low
    }

    companion object {
        /** 空索引。 */
        val EMPTY: UserPriorityIndex = UserPriorityIndex(
            entries = emptyList(),
            hashes = LongArray(0),
            indices = IntArray(0),
            codesOf = { emptyList() },
        )

        /**
         * 为 [entries] 构建紧凑索引，并合并 [sessionExtras] 中的本会话新增/更新词条。
         *
         * 切模式清空旧索引期间学到的条目可能从 1 起记，合并时不会把基础词库里原本更高的词频倒挂降回去。
         */
        fun build(
            entries: List<UserWordEntry>,
            sessionExtras: List<UserWordEntry> = emptyList(),
            codesOf: (UserWordEntry) -> List<String>,
        ): UserPriorityIndex {
            if (entries.isEmpty()) {
                val emptyBase = UserPriorityIndex(emptyList(), LongArray(0), IntArray(0), codesOf)
                for (extra in sessionExtras) emptyBase.upsert(extra)
                return emptyBase
            }
            var capacity = (entries.size * 2).coerceAtLeast(16)
            var hashes = LongArray(capacity)
            var indices = IntArray(capacity)
            var size = 0
            for (entryIndex in entries.indices) {
                val codes = codesOf(entries[entryIndex])
                for (code in codes) {
                    if (code.isEmpty()) continue
                    if (size == capacity) {
                        val grown = capacity + (capacity ushr 1).coerceAtLeast(16)
                        hashes = hashes.copyOf(grown)
                        indices = indices.copyOf(grown)
                        capacity = grown
                    }
                    hashes[size] = hash64(code)
                    indices[size] = entryIndex
                    size++
                }
            }
            val finalHashes = if (size == capacity) hashes else hashes.copyOf(size)
            val finalIndices = if (size == capacity) indices else indices.copyOf(size)
            if (size > 1) sortPairs(finalHashes, finalIndices, size)
            val index = UserPriorityIndex(entries, finalHashes, finalIndices, codesOf)
            for (extra in sessionExtras) {
                val probeCode = codesOf(extra).firstOrNull { it.isNotEmpty() } ?: continue
                val existing = index.lookup(probeCode)
                    .firstOrNull { it.word == extra.word && it.pinyin == extra.pinyin }
                if (existing == null || extra.count > existing.count) {
                    index.upsert(extra)
                }
            }
            return index
        }

        /** FNV-1a 64 位哈希加一轮 SplitMix64 混合，零对象分配。 */
        internal fun hash64(code: String): Long {
            var h = -0x340d631b7bdddcdbL
            for (i in 0 until code.length) {
                h = h xor code[i].code.toLong()
                h *= 0x100000001b3L
            }
            h = (h xor (h ushr 30)) * -0x40a7b892e31b1a47L
            h = (h xor (h ushr 27)) * -0x6b2fb644ecceee15L
            return h xor (h ushr 31)
        }

        /** 迭代式三数取中快排 + 小段插入排序，就地按 `(hash, index)` 升序排平行数组，零堆分配。 */
        private fun sortPairs(hashes: LongArray, indices: IntArray, size: Int) {
            val stackLeft = IntArray(64)
            val stackRight = IntArray(64)
            var top = 0
            stackLeft[0] = 0
            stackRight[0] = size - 1
            while (top >= 0) {
                var left = stackLeft[top]
                var right = stackRight[top]
                top--
                while (right - left > 16) {
                    val mid = (left + right) ushr 1
                    if (less(hashes, indices, mid, left)) swap(hashes, indices, left, mid)
                    if (less(hashes, indices, right, left)) swap(hashes, indices, left, right)
                    if (less(hashes, indices, right, mid)) swap(hashes, indices, mid, right)
                    val pivotHash = hashes[mid]
                    val pivotIdx = indices[mid]
                    var i = left
                    var j = right
                    while (i <= j) {
                        while (hashes[i] < pivotHash || (hashes[i] == pivotHash && indices[i] < pivotIdx)) i++
                        while (hashes[j] > pivotHash || (hashes[j] == pivotHash && indices[j] > pivotIdx)) j--
                        if (i <= j) {
                            swap(hashes, indices, i, j)
                            i++
                            j--
                        }
                    }
                    // 较长半段压栈，较短半段就地继续，栈深度严格受限于 O(log N)
                    if (j - left < right - i) {
                        if (i < right) {
                            top++
                            stackLeft[top] = i
                            stackRight[top] = right
                        }
                        right = j
                    } else {
                        if (left < j) {
                            top++
                            stackLeft[top] = left
                            stackRight[top] = j
                        }
                        left = i
                    }
                }
                // 小段插入排序
                for (i in left + 1..right) {
                    val keyHash = hashes[i]
                    val keyIdx = indices[i]
                    var j = i - 1
                    while (j >= left && (hashes[j] > keyHash || (hashes[j] == keyHash && indices[j] > keyIdx))) {
                        hashes[j + 1] = hashes[j]
                        indices[j + 1] = indices[j]
                        j--
                    }
                    hashes[j + 1] = keyHash
                    indices[j + 1] = keyIdx
                }
            }
        }

        private fun less(hashes: LongArray, indices: IntArray, a: Int, b: Int): Boolean {
            val ha = hashes[a]
            val hb = hashes[b]
            return ha < hb || (ha == hb && indices[a] < indices[b])
        }

        private fun swap(hashes: LongArray, indices: IntArray, a: Int, b: Int) {
            val th = hashes[a]
            hashes[a] = hashes[b]
            hashes[b] = th
            val ti = indices[a]
            indices[a] = indices[b]
            indices[b] = ti
        }
    }
}
