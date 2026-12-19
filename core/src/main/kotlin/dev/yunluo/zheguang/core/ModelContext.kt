// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 模型上下文提取器：为 MSIME 重排器提取最多 64 个简体汉字的同句上下文，
 * 与 `SessionContext.tailOf`（16 字融合表查表键）和 `SentenceGuessScorer.extractTrailingContext`
 * （16 字 MacBERT 编码窗口）保持职责分离。
 */
object ModelContext {

    const val RERANKER_MAX_CHARS = SentenceGuessModels.RERANKER_MAX_CONTEXT_CHARS
    const val CSC_MAX_CHARS = SentenceGuessModels.MAX_CONTEXT_CHARS

    private fun isSentenceStop(ch: Char): Boolean =
        ch == '。' || ch == '！' || ch == '？' || ch == '；' ||
            ch == '\n' || ch == '\r' || ch == '.' || ch == '!' || ch == '?' || ch == ';'

    /** 从编辑器光标前文本截取末尾同一从句内的原始片段（遇句末标点截断，不丢弃中间标点或繁体字形）。 */
    fun extractRawTail(before: CharSequence?, maxChars: Int = 128): String {
        if (before.isNullOrEmpty() || maxChars <= 0) return ""
        var start = before.length
        var kept = 0
        while (start > 0 && kept < maxChars) {
            if (isSentenceStop(before[start - 1])) break
            start--
            kept++
        }
        return before.subSequence(start, before.length).toString().trim()
    }

    /** 合并两段可能首尾重叠的文本（如编辑器已有前文与本会话连续上屏文本）。 */
    fun mergeOverlapping(left: String, right: String): String {
        if (left.isEmpty()) return right
        if (right.isEmpty()) return left
        if (left.endsWith(right)) return left
        if (right.endsWith(left) || right.startsWith(left)) return right
        val maxOverlap = minOf(left.length, right.length)
        for (len in maxOverlap downTo 1) {
            if (left.regionMatches(left.length - len, right, 0, len)) {
                return left + right.substring(len)
            }
        }
        return left + right
    }

    /**
     * 为 MSIME 重排器提取末尾最多 [maxChars] 个简体常见汉字（遇句末标点截断）。
     * 私密输入或禁个性化学习时返回空串。
     */
    fun extractForReranker(
        editorContext: String?,
        recentChinese: String?,
        pickedText: String? = null,
        privateInput: Boolean = false,
        noPersonalizedLearning: Boolean = false,
        maxChars: Int = RERANKER_MAX_CHARS,
        isKnownChar: ((Char) -> Boolean)? = null,
    ): String {
        if (privateInput || noPersonalizedLearning || maxChars <= 0) return ""
        var merged = mergeOverlapping(editorContext.orEmpty(), recentChinese.orEmpty())
        val picked = pickedText.orEmpty()
        if (picked.isNotEmpty()) {
            merged = mergeOverlapping(merged, picked)
        }
        if (merged.isEmpty()) return ""
        var start = merged.length
        while (start > 0) {
            if (isSentenceStop(merged[start - 1])) break
            start--
        }
        val slice = merged.substring(start).trim()
        if (slice.isEmpty()) return ""
        val simplified = HanVariant.toSimplified(slice)
        val sb = StringBuilder(minOf(simplified.length, maxChars))
        for (i in simplified.length - 1 downTo 0) {
            val ch = simplified[i]
            if (!BertVocab.isCommonHan(ch)) continue
            if (isKnownChar != null && !isKnownChar(ch)) continue
            sb.append(ch)
            if (sb.length >= maxChars) break
        }
        return sb.reverse().toString()
    }
}
