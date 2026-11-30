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

    /** 候选字数是否不超过输入音节数；含非汉字的候选不参与裁剪。 */
    fun matches(word: String, expected: Int): Boolean {
        if (expected <= 0 || word.isEmpty()) return true
        var han = 0
        for (char in word) {
            if (char in '一'..'鿿') {
                han++
            } else {
                return true
            }
        }
        return han <= expected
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
}
