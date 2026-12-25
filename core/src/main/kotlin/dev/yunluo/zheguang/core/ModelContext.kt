// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 模型上下文提取器：为 MSIME 重排器提取最多 64 字的多从句左侧上下文（保留句内 `，`/`、` 边界，
 * 遇句末标点截断）与最多 4 字右侧上下文（双向句中插字打分），并提供 16 字步进 KV-Cache 窗口对齐算法。
 */
object ModelContext {

    const val RERANKER_MAX_CHARS = SentenceGuessModels.RERANKER_MAX_CONTEXT_CHARS
    const val CSC_MAX_CHARS = SentenceGuessModels.MAX_CONTEXT_CHARS
    const val RIGHT_CONTEXT_MAX_CHARS = 4
    const val KV_CACHE_STRIDE = 16

    private fun isSentenceStop(ch: Char): Boolean =
        ch == '。' || ch == '！' || ch == '？' || ch == '；' ||
            ch == '\n' || ch == '\r' || ch == '.' || ch == '!' || ch == '?' || ch == ';'

    private fun isIntraClausePunct(ch: Char): Boolean =
        ch == '，' || ch == '、' || ch == '：' || ch == ','

    /** 从编辑器光标前文本截取末尾同一句内的原始片段（遇句末标点截断，不丢弃句内逗号/顿号或繁体字形）。 */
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
     * 为 MSIME 重排器提取末尾最多 [maxChars] 个简体有效字符（遇句末标点截断）。
     *
     * 默认保留句内逗号与顿号（`，`/`、`，均为 MSIME 词表高频词元），防止「明天不，去北京」被误合并为「明天不去北京」。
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
        preserveIntraClausePunct: Boolean = true,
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
        var prevWasPunct = false
        for (i in simplified.length - 1 downTo 0) {
            val raw = simplified[i]
            val mapped = if (raw == ',') '，' else raw
            val acceptHan = BertVocab.isCommonHan(mapped)
            val acceptPunct = preserveIntraClausePunct && isIntraClausePunct(mapped) && !prevWasPunct
            if (!acceptHan && !acceptPunct) continue
            if (isKnownChar != null && !isKnownChar(mapped)) continue
            sb.append(mapped)
            prevWasPunct = acceptPunct
            if (sb.length >= maxChars) break
        }
        return sb.reverse().toString().trimStart { isIntraClausePunct(it) }
    }

    /**
     * 提取光标右侧紧邻的最多 [maxChars]（默认 4）个简体常见汉字，供 MSIME 双向填词重排使用。
     *
     * 若光标后紧跟标点、空白、非汉字或处于隐私/禁学习模式，返回空串。
     */
    fun extractRightContext(
        textAfterCursor: CharSequence?,
        maxChars: Int = RIGHT_CONTEXT_MAX_CHARS,
        privateInput: Boolean = false,
        noPersonalizedLearning: Boolean = false,
        isKnownChar: ((Char) -> Boolean)? = null,
    ): String {
        if (privateInput || noPersonalizedLearning || textAfterCursor.isNullOrEmpty() || maxChars <= 0) {
            return ""
        }
        val scanLimit = minOf(textAfterCursor.length, maxChars * 2)
        val raw = textAfterCursor.subSequence(0, scanLimit).toString()
        val simplified = HanVariant.toSimplified(raw)
        val sb = StringBuilder(maxChars)
        for (ch in simplified) {
            if (!BertVocab.isCommonHan(ch)) break
            if (isKnownChar != null && !isKnownChar(ch)) break
            sb.append(ch)
            if (sb.length >= maxChars) break
        }
        return sb.toString()
    }

    /**
     * 步进式 KV-Cache 上下文窗口对齐（16 字步进淘汰）：
     *
     * 当连续打字使左侧上文达到/超过 [maxCtx]（64 字）时，避免每多打 1-2 字就整体左移导致前缀完全失配（5× 延迟抖动）。
     * - 若已有缓存前缀 [cachedContext] 且它出现在最新上文尾部 `[0 .. maxCtx]` 窗口内，则保持该锚点不动，
     *   仅在末尾追加新字直到触顶 [maxCtx]（连续 16 字 100% 命中 KV-Cache）；
     * - 一旦超出 [maxCtx]，一次性从头部淘汰 [stride]（16 字），将新锚点定在末尾 `maxCtx - stride`（48 字），
     *   为接下来的 16 次上屏留足零重算空间。
     */
    fun resolveStridedContext(
        contextSimplified: String,
        cachedContext: String?,
        maxCtx: Int = RERANKER_MAX_CHARS,
        stride: Int = KV_CACHE_STRIDE,
    ): String {
        if (contextSimplified.isEmpty() || maxCtx <= 0) return ""
        val effStride = stride.coerceIn(1, maxOf(1, maxCtx / 2))
        val anchorLen = (maxCtx - effStride).coerceAtLeast(1)

        if (!cachedContext.isNullOrEmpty()) {
            // 1. 精确命中或原地向前追加且未超上限
            if (contextSimplified.startsWith(cachedContext) && contextSimplified.length <= maxCtx) {
                return contextSimplified
            }
            // 2. 调用方已把上文截断到 maxCtx 滑动窗口：在当前窗口内寻找既有缓存锚点，只要剩余长度 <= maxCtx 就复用！
            val anchorPos = contextSimplified.lastIndexOf(cachedContext)
            if (anchorPos >= 0) {
                val aligned = contextSimplified.substring(anchorPos)
                if (aligned.length <= maxCtx) {
                    return aligned
                }
            }
            // 3. 退格缩回同一前缀的一部分
            if (cachedContext.startsWith(contextSimplified) && contextSimplified.length <= maxCtx) {
                return contextSimplified
            }
        }

        // 未命中或溢出：超长或刚好满窗时按 anchorLen (48) 起锚，留出 16 字免重算缓冲区
        return when {
            contextSimplified.length >= maxCtx -> contextSimplified.substring(contextSimplified.length - anchorLen)
            else -> contextSimplified
        }
    }
}
