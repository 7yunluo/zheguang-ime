// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale

/**
 * 自学习的纯英文单词表（保留大小写）。
 *
 * 一行一条 `单词<TAB>次数`，表内按最近使用排在最前；查询时按「整词命中 > 次数 > 最近使用」排序，
 * 同一单词的不同大小写按最高优先级保留一种，避免候选栏重复出现。
 */
object EnglishLearned {

    /** 整份表最多记多少条。 */
    const val MAX_ENTRIES: Int = 2000

    /** 单条最多记到几次。 */
    const val MAX_COUNT: Int = 999

    /** 最小与最大纯英文词长。 */
    const val MIN_LENGTH: Int = 2
    const val MAX_LENGTH: Int = 48

    /** 九键数字码查英文的最短键数（与中英混输表一致）。 */
    const val NINE_MIN_DIGITS: Int = 3

    data class Entry(val word: String, val count: Int)

    /** 是不是可学习的纯英文字母串（2..48 个 ASCII 字母）。 */
    fun isPureEnglish(word: String): Boolean {
        if (word.length !in MIN_LENGTH..MAX_LENGTH) return false
        for (i in 0 until word.length) {
            val ch = word[i]
            if (ch !in 'a'..'z' && ch !in 'A'..'Z') return false
        }
        return true
    }

    /**
     * 是不是安全可学习的技术/实体英文词（如 `GPT-4`, `C++`, `Node.js`, `k8s`, `v2.0`, `user_id`, `5G`, `iPhone16`）。
     *
     * 严格带密钥/哈希/高熵字符串防护：过滤随机密码、长十六进制串、URL、邮箱与异常高数字占比串。
     */
    fun isSafeTechToken(word: String): Boolean {
        if (word.length !in MIN_LENGTH..MAX_TECH_LENGTH) return false
        val first = word[0]
        val last = word[word.lastIndex]
        // 允许像 5G / 4G / 3D 这类 1-2 位数字起头后紧跟字母的短科技词，其余须以字母开头
        val startsWithShortDigitPrefix = first in '0'..'9' && word.length in 2..5 &&
            word.dropWhile { it in '0'..'9' }.let { rest ->
                rest.isNotEmpty() && rest.length >= word.length - 2 && rest.all { it in 'a'..'z' || it in 'A'..'Z' }
            }
        if (first !in 'a'..'z' && first !in 'A'..'Z' && !startsWithShortDigitPrefix) return false
        // 尾字符只允许字母、数字或 '+' / '#'（如 C++、C#）
        if (last !in 'a'..'z' && last !in 'A'..'Z' && last !in '0'..'9' && last != '+' && last != '#') return false

        var letters = 0
        var digits = 0
        var hexChars = 0
        var caseFlips = 0
        var prevUpper: Boolean? = null
        var prevPunct = false
        for (i in 0 until word.length) {
            val ch = word[i]
            val isLower = ch in 'a'..'z'
            val isUpper = ch in 'A'..'Z'
            val isDigit = ch in '0'..'9'
            val isAllowedPunct = ch == '+' || ch == '.' || ch == '#' || ch == '_' || ch == '-'
            if (!isLower && !isUpper && !isDigit && !isAllowedPunct) return false
            if (isAllowedPunct) {
                // 允许 C++ 连续 '+'，其余标点不允许连续出现
                if (prevPunct && ch != '+') return false
                prevPunct = true
                continue
            }
            prevPunct = false
            if (isLower || isUpper) {
                letters++
                if (prevUpper != null && prevUpper != isUpper) caseFlips++
                prevUpper = isUpper
                if (ch in 'a'..'f' || ch in 'A'..'F') hexChars++
            } else if (isDigit) {
                digits++
                hexChars++
            }
        }
        if (letters == 0) return false
        // 拦截 8 位以上纯十六进制串（commit hash / token）
        if (word.length >= 8 && hexChars == word.length && digits >= 2) return false
        // 拦截长度 >= 6 且数字占比过高的随机串/订单号
        if (word.length >= 6 && digits.toDouble() / word.length > 0.55) return false
        // 拦截典型随机密钥（多次大小写跳变 + 多数字）
        if (word.length >= 10 && digits >= 3 && caseFlips >= 3) return false
        // 拦截高熵长串（API Key / Base64 / 密码片段）
        if (word.length >= 16 && shannonEntropy(word) > 3.8) return false
        return true
    }

    /** 是否为可学习的英文或安全技术词。 */
    fun isLearnableToken(word: String): Boolean = isPureEnglish(word) || isSafeTechToken(word)

    /** 记一次技术词或纯英文词（保留大小写）；仅通过 [isLearnableToken] 校验才收录。 */
    fun recordTechToken(entries: List<Entry>, word: String): List<Entry> {
        val trimmed = word.trim()
        if (!isLearnableToken(trimmed)) return entries
        val old = entries.firstOrNull { it.word == trimmed }
        val count = ((old?.count ?: 0) + 1).coerceAtMost(MAX_COUNT)
        val updated = ArrayList<Entry>(entries.size + 1)
        updated.add(Entry(trimmed, count))
        for (entry in entries) {
            if (entry.word != trimmed) updated.add(entry)
        }
        return trim(updated)
    }

    /** 解析包含纯英文与安全技术词的词表。 */
    fun parseTechTokens(text: String): List<Entry> {
        if (text.isEmpty()) return emptyList()
        val result = ArrayList<Entry>()
        val indexByWord = HashMap<String, Int>()
        for (line in text.lineSequence()) {
            val trimmed = line.trimEnd()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val tab = trimmed.indexOf('\t')
            val word = (if (tab < 0) trimmed else trimmed.substring(0, tab)).trim()
            if (!isLearnableToken(word)) continue
            val count = if (tab < 0) {
                1
            } else {
                trimmed.substring(tab + 1).trim().toIntOrNull()?.coerceIn(1, MAX_COUNT) ?: 1
            }
            val existing = indexByWord[word]
            if (existing != null) {
                if (count > result[existing].count) result[existing] = Entry(word, count)
            } else {
                indexByWord[word] = result.size
                result.add(Entry(word, count))
            }
        }
        return trim(result)
    }

    /** 按前缀或驼峰/缩写子序列（如 `gh` → `GitHub`、`cgpt` → `ChatGPT`）查学过的英文与技术词。 */
    fun matchTechOrAcronym(
        entries: List<Entry>,
        query: String,
        limit: Int = 12,
    ): List<String> {
        if (entries.isEmpty() || query.isEmpty() || limit <= 0) return emptyList()
        val key = query.lowercase(Locale.ROOT)
        val matched = ArrayList<IndexedEntry>()
        for (index in entries.indices) {
            val entry = entries[index]
            val lower = entry.word.lowercase(Locale.ROOT)
            val isPrefix = lower.startsWith(key)
            val isAcronym = !isPrefix && key.length in 2..6 && matchesCamelAcronym(entry.word, key)
            if (isPrefix || isAcronym) {
                // 前缀匹配优先于缩写匹配，利用 count 排序权重
                val effectiveCount = if (isPrefix) entry.count + 10_000 else entry.count
                matched.add(IndexedEntry(entry.word, lower, effectiveCount, index))
            }
        }
        if (matched.isEmpty()) return emptyList()
        matched.sortWith(
            compareByDescending<IndexedEntry> { it.lower == key }
                .thenByDescending { it.count }
                .thenBy { it.order },
        )
        return dedupeLower(matched, limit)
    }

    private fun matchesCamelAcronym(word: String, lowerAbbr: String): Boolean {
        if (word.length <= lowerAbbr.length) return false
        val initials = StringBuilder(8)
        for (i in word.indices) {
            val ch = word[i]
            if (i == 0 || ch in 'A'..'Z' || (i > 0 && word[i - 1] in "_-." && ch.isLetterOrDigit())) {
                initials.append(ch.lowercaseChar())
            }
        }
        val initStr = initials.toString()
        if (initStr.length < 2) return false
        if (initStr.startsWith(lowerAbbr)) return true
        // 也允许首字母后紧跟若干原词字母（如 cgpt -> ChatGPT: c + g + p + t）
        var qi = 0
        for (i in word.indices) {
            if (qi >= lowerAbbr.length) break
            val ch = word[i]
            val boundary = i == 0 || ch in 'A'..'Z' || (i > 0 && word[i - 1] in "_-.")
            if (boundary && ch.lowercaseChar() == lowerAbbr[qi]) {
                qi++
            }
        }
        return qi == lowerAbbr.length
    }

    private fun shannonEntropy(text: String): Double {
        if (text.isEmpty()) return 0.0
        val counts = IntArray(128)
        var total = 0
        for (ch in text) {
            val code = ch.code
            if (code < 128) {
                counts[code]++
                total++
            }
        }
        if (total <= 1) return 0.0
        var h = 0.0
        val invTotal = 1.0 / total
        for (c in counts) {
            if (c > 0) {
                val p = c * invTotal
                h -= p * (kotlin.math.ln(p) / kotlin.math.ln(2.0))
            }
        }
        return h
    }

    private const val MAX_TECH_LENGTH: Int = 32

    /** 解析 `单词<TAB>次数`，非法行跳过，同名（含大小写）保留首条位置并取较大次数。 */
    fun parse(text: String): List<Entry> {
        if (text.isEmpty()) return emptyList()
        val result = ArrayList<Entry>()
        val indexByWord = HashMap<String, Int>()
        for (line in text.lineSequence()) {
            val trimmed = line.trimEnd()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val tab = trimmed.indexOf('\t')
            val word = (if (tab < 0) trimmed else trimmed.substring(0, tab)).trim()
            if (!isPureEnglish(word)) continue
            val count = if (tab < 0) {
                1
            } else {
                trimmed.substring(tab + 1).trim().toIntOrNull()?.coerceIn(1, MAX_COUNT) ?: 1
            }
            val existing = indexByWord[word]
            if (existing != null) {
                if (count > result[existing].count) {
                    result[existing] = Entry(word, count)
                }
            } else {
                indexByWord[word] = result.size
                result.add(Entry(word, count))
            }
        }
        return trim(result)
    }

    /** 编回文本，保持表内顺序（最近使用的在前）。 */
    fun encode(entries: List<Entry>): String = buildString(entries.size * 16) {
        for (entry in entries) {
            append(entry.word).append('\t').append(entry.count).append('\n')
        }
    }

    /** 记一次：精确词面挪到最前、次数加一，超出上限按次数淘汰。 */
    fun record(entries: List<Entry>, word: String): List<Entry> {
        val trimmed = word.trim()
        if (!isPureEnglish(trimmed)) return entries
        val old = entries.firstOrNull { it.word == trimmed }
        val count = ((old?.count ?: 0) + 1).coerceAtMost(MAX_COUNT)
        val updated = ArrayList<Entry>(entries.size + 1)
        updated.add(Entry(trimmed, count))
        for (entry in entries) {
            if (entry.word != trimmed) updated.add(entry)
        }
        return trim(updated)
    }

    /** 从表里移除精确词面；不在表里时原样返回。 */
    fun remove(entries: List<Entry>, word: String): List<Entry> {
        if (word.isEmpty() || entries.none { it.word == word }) return entries
        return entries.filterNot { it.word == word }
    }

    /** 表里有没有这个精确词面。 */
    fun contains(entries: List<Entry>, word: String): Boolean =
        word.isNotEmpty() && entries.any { it.word == word }

    /**
     * 按前缀（忽略大小写）取学过的英文词。
     *
     * 排序：整词命中优先，其次次数从高到低，再次最近使用优先；同一小写词只留最高优先级的大小写形式。
     */
    fun candidates(
        entries: List<Entry>,
        prefix: String,
        limit: Int = 20,
        exactOnly: Boolean = false,
    ): List<String> {
        if (entries.isEmpty() || prefix.isEmpty() || limit <= 0) return emptyList()
        val key = asciiLowerOrNull(prefix) ?: return emptyList()
        val matched = ArrayList<IndexedEntry>()
        for (index in entries.indices) {
            val entry = entries[index]
            val lower = entry.word.lowercase(Locale.ROOT)
            val hit = if (exactOnly) lower == key else lower.startsWith(key)
            if (hit) matched.add(IndexedEntry(entry.word, lower, entry.count, index))
        }
        if (matched.isEmpty()) return emptyList()
        matched.sortWith(
            compareByDescending<IndexedEntry> { it.lower == key }
                .thenByDescending { it.count }
                .thenBy { it.order },
        )
        return dedupeLower(matched, limit)
    }

    /**
     * 全部学过的英文词及次数（按小写去重，保留最高优先级大小写），供英文滑行解码使用。
     */
    fun candidatesWithCounts(
        entries: List<Entry>,
        limit: Int = MAX_ENTRIES,
    ): List<Pair<String, Int>> {
        if (entries.isEmpty() || limit <= 0) return emptyList()
        val indexed = List(entries.size) { idx ->
            val e = entries[idx]
            IndexedEntry(e.word, e.word.lowercase(Locale.ROOT), e.count, idx)
        }
        val sorted = indexed.sortedWith(
            compareByDescending<IndexedEntry> { it.count }.thenBy { it.order },
        )
        val seen = HashSet<String>(minOf(sorted.size, limit))
        val out = ArrayList<Pair<String, Int>>(minOf(sorted.size, limit))
        for (item in sorted) {
            if (seen.add(item.lower)) {
                out.add(item.word to item.count)
                if (out.size >= limit) break
            }
        }
        return out
    }

    /** 九键数字码整码匹配学过的英文词（至少 3 位数字）。 */
    fun nineKeyCandidates(
        entries: List<Entry>,
        digits: String,
        limit: Int = 8,
    ): List<String> {
        if (entries.isEmpty() || digits.length < NINE_MIN_DIGITS || limit <= 0) return emptyList()
        if (!NineKeyDigits.isDigits(digits)) return emptyList()
        val matched = ArrayList<IndexedEntry>()
        for (index in entries.indices) {
            val entry = entries[index]
            if (entry.word.length != digits.length) continue
            val lower = entry.word.lowercase(Locale.ROOT)
            if (NineKeyDigits.digitsOf(lower) == digits) {
                matched.add(IndexedEntry(entry.word, lower, entry.count, index))
            }
        }
        if (matched.isEmpty()) return emptyList()
        matched.sortWith(
            compareByDescending<IndexedEntry> { it.count }.thenBy { it.order },
        )
        return dedupeLower(matched, limit)
    }

    /**
     * 英文单词模式合并「学过的词 + 静态词表」，并按当前输入的大小写做转换。
     *
     * 顺序：学过的整词命中 > 静态词表整词命中（词面不同时一并保留，便于需要小写时点选）>
     * 学过的前缀补全 > 静态词表前缀补全（后两者按小写去重，保留学过的大小写）。
     */
    fun mergeWordModeCandidates(
        input: String,
        learned: List<String>,
        staticMatches: List<String>,
        limit: Int,
    ): List<String> {
        if (input.isEmpty() || limit <= 0) return emptyList()
        val lowerInput = input.lowercase(Locale.ROOT)
        val out = ArrayList<String>(minOf(limit, learned.size + staticMatches.size + 1))
        val seenExact = HashSet<String>()
        val seenLower = HashSet<String>()

        fun addExact(word: String) {
            if (out.size >= limit) return
            if (seenExact.add(word)) {
                out.add(word)
                seenLower.add(word.lowercase(Locale.ROOT))
            }
        }

        fun addPrefix(word: String) {
            if (out.size >= limit) return
            val lower = word.lowercase(Locale.ROOT)
            if (seenLower.add(lower)) {
                seenExact.add(word)
                out.add(word)
            }
        }

        for (word in learned) {
            if (word.lowercase(Locale.ROOT) == lowerInput) addExact(word)
        }
        for (word in staticMatches) {
            if (word.lowercase(Locale.ROOT) == lowerInput) addExact(word)
        }
        for (word in learned) {
            if (word.lowercase(Locale.ROOT) != lowerInput) addPrefix(word)
        }
        for (word in staticMatches) {
            if (word.lowercase(Locale.ROOT) != lowerInput) addPrefix(word)
        }

        val words = if (out.isEmpty()) listOf(input) else out
        return when {
            input.length > 1 && input.all { it.isUpperCase() } -> words.map { it.uppercase(Locale.ROOT) }
            input.firstOrNull()?.isUpperCase() == true ->
                words.map { it.replaceFirstChar { char -> char.titlecase(Locale.ROOT) } }
            else -> words
        }
    }

    /**
     * 追踪不经组字直接上屏的 ASCII 字母流（英文字母模式、中文模式下 Shift 首字母等），
     * 在遇到词尾分隔符或与紧随的 raw 组字拼接时吐出完整的纯英文词。
     *
     * 遇到数字、下划线或 `@` 视为标识符/邮箱片段，整段作废直到下一个词边界，避免把 `foo123` 学成 `foo`。
     */
    class DirectTracker {
        private val buffer = StringBuilder()
        private var poisoned = false

        fun onText(text: String): String? {
            if (text.isEmpty()) return null
            if (text.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                if (poisoned) return null
                if (buffer.length + text.length > MAX_LENGTH) {
                    buffer.setLength(0)
                    poisoned = true
                    return null
                }
                buffer.append(text)
                return null
            }
            if (text.length == 1 && isWordDelimiter(text[0])) {
                return flush()
            }
            if (text.length == 1 && isTokenPoisoner(text[0])) {
                buffer.setLength(0)
                poisoned = true
                return null
            }
            reset()
            return null
        }

        fun onBackspace() {
            if (poisoned) {
                poisoned = false
                buffer.setLength(0)
                return
            }
            if (buffer.isNotEmpty()) {
                buffer.deleteCharAt(buffer.length - 1)
            }
        }

        fun flush(): String? {
            val word = if (!poisoned && isPureEnglish(buffer.toString())) buffer.toString() else null
            reset()
            return word
        }

        /** 把未组字的前导字母（如中文下先按 Shift+A）与紧接着按原文上屏的编码拼成完整英文词。 */
        fun consumeWithRaw(raw: String): String? {
            val combined = if (!poisoned && buffer.isNotEmpty() && raw.isNotEmpty() &&
                raw.all { it in 'a'..'z' || it in 'A'..'Z' }
            ) {
                buffer.toString() + raw
            } else {
                raw
            }
            reset()
            return combined.takeIf { isPureEnglish(it) }
        }

        fun reset() {
            buffer.setLength(0)
            poisoned = false
        }

        companion object {
            fun isWordDelimiter(ch: Char): Boolean =
                ch.isWhitespace() || ch in ",.;:!?()[]{}\"'/<>"

            fun isTokenPoisoner(ch: Char): Boolean =
                ch in '0'..'9' || ch == '_' || ch == '@' || ch == '-'
        }
    }

    private data class IndexedEntry(
        val word: String,
        val lower: String,
        val count: Int,
        val order: Int,
    )

    private fun dedupeLower(sorted: List<IndexedEntry>, limit: Int): List<String> {
        val seen = HashSet<String>(minOf(sorted.size, limit))
        val out = ArrayList<String>(minOf(sorted.size, limit))
        for (item in sorted) {
            if (seen.add(item.lower)) {
                out.add(item.word)
                if (out.size >= limit) break
            }
        }
        return out
    }

    private fun asciiLowerOrNull(text: String): String? {
        val sb = StringBuilder(text.length)
        for (i in 0 until text.length) {
            val ch = text[i]
            when (ch) {
                in 'a'..'z' -> sb.append(ch)
                in 'A'..'Z' -> sb.append((ch.code - 'A'.code + 'a'.code).toChar())
                else -> return null
            }
        }
        return sb.toString()
    }

    private fun trim(entries: List<Entry>): List<Entry> {
        if (entries.size <= MAX_ENTRIES) return entries
        val keep = entries.withIndex()
            .sortedWith(compareByDescending<IndexedValue<Entry>> { it.value.count }.thenBy { it.index })
            .take(MAX_ENTRIES)
            .mapTo(HashSet(MAX_ENTRIES)) { it.index }
        return entries.filterIndexed { index, _ -> index in keep }
    }
}
