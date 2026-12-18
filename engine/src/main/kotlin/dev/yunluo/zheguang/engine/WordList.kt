// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

/** 只读的词表，判断一串字是不是词表里的词。 */
class WordList private constructor(
    private val chars: CharArray,
    private val starts: IntArray,
) {

    /** 词数。 */
    val size: Int get() = starts.size - 1

    /** [word] 是否在词表里。 */
    operator fun contains(word: String): Boolean = indexOf(word) >= 0

    internal fun indexOf(word: String): Int {
        var low = 0
        var high = size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val order = compareAt(middle, word)
            when {
                order < 0 -> low = middle + 1
                order > 0 -> high = middle - 1
                else -> return middle
            }
        }
        return -1
    }

    private fun compareAt(index: Int, word: String): Int {
        val start = starts[index]
        val length = starts[index + 1] - start
        val shared = minOf(length, word.length)
        for (offset in 0 until shared) {
            val difference = chars[start + offset] - word[offset]
            if (difference != 0) return difference
        }
        return length - word.length
    }

    /** 按下标取词，供需要遍历的包装集合使用。 */
    fun wordAt(index: Int): String {
        val start = starts[index]
        return String(chars, start, starts[index + 1] - start)
    }

    companion object {
        /** 空词表。 */
        val EMPTY = WordList(CharArray(0), IntArray(1))

        /** 由一组词建表，重复的词只留一个；用数组排序去重替代 TreeSet，大幅降低构建峰值内存。 */
        fun of(words: Sequence<String>): WordList {
            val collected = ArrayList<String>()
            for (word in words) {
                if (word.isNotEmpty()) collected.add(word)
            }
            return fromMutableList(collected)
        }

        /** 由已收集的可变列表就地排序去重并摊平建表，省去一次额外拷贝。 */
        fun fromMutableList(words: MutableList<String>): WordList {
            if (words.isEmpty()) return EMPTY
            words.sort()
            var unique = 0
            var totalChars = 0
            var prev: String? = null
            for (i in 0 until words.size) {
                val word = words[i]
                if (word.isEmpty() || word == prev) continue
                words[unique++] = word
                totalChars += word.length
                prev = word
            }
            if (unique == 0) return EMPTY
            val starts = IntArray(unique + 1)
            val chars = CharArray(totalChars)
            var position = 0
            for (index in 0 until unique) {
                val word = words[index]
                starts[index] = position
                word.toCharArray(chars, position)
                position += word.length
            }
            starts[unique] = position
            return WordList(chars, starts)
        }

        /** 读 rime 词典正文（`...` 之后每行 `词<TAB>编码<TAB>词频`），只收两个字以上的词。 */
        fun fromRimeDict(lines: Sequence<String>): WordList {
            var body = false
            val words = lines.mapNotNull { line ->
                if (!body) {
                    if (line.trim() == "...") body = true
                    return@mapNotNull null
                }
                if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
                val word = line.substringBefore('\t')
                word.takeIf { it.length >= 2 && it != line }
            }
            return of(words)
        }
    }
}
