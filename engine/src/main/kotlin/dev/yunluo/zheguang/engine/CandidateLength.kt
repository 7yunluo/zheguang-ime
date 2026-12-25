// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

/**
 * 按输入对应的音节数限制候选长度。
 *
 * 候选字数不超过输入音节数；短的候选保留，只是排在长候选后面。
 */
object CandidateLength {

    /** 全拼音节数，末尾还没打完的音节也计一个。 */
    fun fullPinyin(input: String): Int {
        val text = input.trim().lowercase()
        if (text.isEmpty()) return 0
        if (!text.contains(PreeditText.SEPARATOR)) return autoCount(text)
        var total = 0
        for (group in text.split(PreeditText.SEPARATOR)) {
            val normalized = group.filter { it in 'a'..'z' }
            if (normalized.isEmpty()) continue
            total += autoCount(normalized)
        }
        return total
    }

    /**
     * 全拼候选字数上限：允许简拼中的裸双字母声母 `zh`/`ch`/`sh` 展开为 2 个单字母声母，
     * 避免 `smsh`（什么时候）、`zsh`（这时候）、`chg`、`shz`、`zhc` 等 4/3 字简拼被错当超长词流放。
     */
    fun fullPinyinMax(input: String): Int {
        val text = input.trim().lowercase()
        if (text.isEmpty()) return 0
        if (!text.contains(PreeditText.SEPARATOR)) return autoMaxCount(text)
        var total = 0
        for (group in text.split(PreeditText.SEPARATOR)) {
            val normalized = group.filter { it in 'a'..'z' }
            if (normalized.isEmpty()) continue
            total += autoMaxCount(normalized)
        }
        return total
    }

    /** 全拼合法音节数区间（最小标准切分数 .. 含简拼双字母声母展开的最大音节数）。 */
    fun fullPinyinRange(input: String): IntRange {
        val minCount = fullPinyin(input)
        if (minCount <= 0) return 0..0
        val maxCount = fullPinyinMax(input).coerceAtLeast(minCount)
        return minCount..maxCount
    }

    /** 双拼音节数，末尾还没打完的音节也计一个。 */
    fun doublePinyin(input: String): Int {
        val text = input.trim().lowercase()
        if (text.isEmpty()) return 0
        if (text.contains(PreeditText.SEPARATOR)) {
            return text.split(PreeditText.SEPARATOR).filter { it.isNotEmpty() }.sumOf { group ->
                val keys = group.count { it in 'a'..'z' || it == ';' }
                ((keys + 1) / 2).coerceAtLeast(1)
            }
        }
        val keys = text.count { it in 'a'..'z' || it == ';' }
        return ((keys + 1) / 2).coerceAtLeast(1)
    }

    /**
     * 双拼候选字数上限：
     * - 当 [allowDoublePinyinAbbrev] 为假（默认）或输入可完整解析为当前双拼方案的合法音节对
     *   （允许末尾单声母）时，保持标准 `(keys + 1) / 2`；
     * - 当 [allowDoublePinyinAbbrev] 为真且输入无法按标准双拼音节对解析（如双拼简拼 `udyx`→`稍等一下`、
     *   `utjk`→`身体健康`）时，允许候选字数上限放宽到按键数 `keys`，防止 3–5 字双拼简拼词被错当超长词流放。
     */
    fun doublePinyinMax(
        input: String,
        scheme: DoublePinyinScheme? = null,
        allowDoublePinyinAbbrev: Boolean = false,
    ): Int {
        val text = input.trim().lowercase()
        if (text.isEmpty()) return 0
        val base = doublePinyin(text)
        if (!allowDoublePinyinAbbrev) return base
        val clean = buildString(text.length) {
            for (ch in text) {
                if (ch in 'a'..'z' || ch == ';') append(ch)
            }
        }
        if (clean.length < 3) return base
        val validFullDouble = if (scheme != null) {
            isValidDoublePinyinPrefix(clean, scheme)
        } else {
            DoublePinyinScheme.entries.any { isValidDoublePinyinPrefix(clean, it) }
        }
        return if (validFullDouble) base else maxOf(base, clean.length)
    }

    /** 双拼合法音节数区间（标准双拼音节数 .. 简拼放宽上限）。 */
    fun doublePinyinRange(
        input: String,
        scheme: DoublePinyinScheme? = null,
        allowDoublePinyinAbbrev: Boolean = false,
    ): IntRange {
        val minCount = doublePinyin(input)
        if (minCount <= 0) return 0..0
        val maxCount = doublePinyinMax(input, scheme, allowDoublePinyinAbbrev).coerceAtLeast(minCount)
        return minCount..maxCount
    }

    private fun isValidDoublePinyinPrefix(clean: String, scheme: DoublePinyinScheme): Boolean {
        val allowSemi = scheme == DoublePinyinScheme.MICROSOFT
        for (ch in clean) {
            if (ch !in 'a'..'z' && !(allowSemi && ch == ';')) return false
        }
        val pairs = clean.length / 2
        for (i in 0 until pairs) {
            val pair = clean.substring(i * 2, i * 2 + 2)
            if (DoublePinyin.syllablesOf(pair, scheme).isEmpty()) return false
        }
        return true
    }

    /** 纯基本区汉字词的字数；空串或含非汉字字符时返回 -1（不参与长度裁剪）。 */
    fun hanCount(word: String): Int {
        if (word.isEmpty()) return -1
        var han = 0
        for (char in word) {
            if (char in '一'..'鿿') {
                han++
            } else {
                return -1
            }
        }
        return han
    }

    /** 候选字数是否不超过输入音节数；含非汉字的候选不参与裁剪。 */
    fun matches(word: String, expected: Int): Boolean {
        if (expected <= 0 || word.isEmpty()) return true
        val han = hanCount(word)
        return han < 0 || han <= expected
    }

    /** 只保留字数不超过输入音节数的候选。 */
    fun filter(candidates: List<String>, expected: Int): List<String> =
        if (expected <= 0) candidates else candidates.filter { matches(it, expected) }

    /** 按气泡里的音节切分统计音节数，末尾半个音节也计一个。 */
    private fun autoCount(input: String): Int =
        PreeditText.fullPinyin(input)
            .split(PreeditText.SEPARATOR)
            .count { it.isNotEmpty() }
            .coerceAtLeast(1)

    /** 统计包含 `zh`/`ch`/`sh` 简拼二义性展开后的最大可能音节数。 */
    private fun autoMaxCount(input: String): Int {
        val tokens = PreeditText.fullPinyin(input)
            .split(PreeditText.SEPARATOR)
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return 1
        var total = 0
        for (token in tokens) {
            total += if (PreeditText.isBareDigraphInitial(token)) 2 else 1
        }
        return total.coerceAtLeast(1)
    }
}
