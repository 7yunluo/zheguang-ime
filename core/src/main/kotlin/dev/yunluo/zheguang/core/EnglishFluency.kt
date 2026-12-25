// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale

/**
 * 英文双击空格自动转句号的结果。
 *
 * @param deleteBefore 需要删掉前一个空格的字符数（固定为 1）
 * @param insertText 替换上屏的文本（固定为 `". "`）
 * @param rollback 对应的单次退格回退动作（按退格还原为 `"  "`）
 */
data class DoubleSpacePeriodResult(
    val deleteBefore: Int = 1,
    val insertText: String = ". ",
    val rollback: RollbackAction.DoubleSpacePeriod,
)

/**
 * 英文输入流畅度引擎（纯 Kotlin JVM）：
 * 1. 句首/词首/全大写自动 Shift（智能避开 `Mr. `、`Dr. `、`e.g. `、`i.e. `、`vs. `、`etc. ` 等缩写）；
 * 2. 双击空格自动转句号（默认 500ms 窗口，附带单键退格回退元数据）；
 * 3. 独立 `i` → `I` 及高频缩写智能建议（无歧义缺撇号词排首位，与真实单词冲突的词排第二位不抢首位）。
 */
object EnglishFluency {

    /** 默认双击空格转句号的最大间隔。 */
    const val DOUBLE_SPACE_WINDOW_MS: Long = 500L

    /** 英文「首字母大写」开关的设置键名与默认值（默认关闭）。 */
    const val KEY_ENGLISH_AUTO_CAPITALIZE: String = "english_auto_capitalize"
    const val DEFAULT_ENGLISH_AUTO_CAPITALIZE: Boolean = false

    /** 后面即使跟着空格也不代表新句子起头的常见英文缩写。 */
    private val ABBREVIATIONS: Set<String> = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc",
        "no", "fig", "vol", "approx", "dept", "est", "inc", "ltd", "co",
        "e.g", "i.e", "u.s", "u.k", "a.m", "p.m",
    )

    /** 不会与常见英文单词冲突的无歧义缩写映射：输入这些编码时把正确缩写排到第 1 位。 */
    private val UNAMBIGUOUS_CONTRACTIONS: Map<String, String> = mapOf(
        "i" to "I",
        "im" to "I'm",
        "ive" to "I've",
        "dont" to "don't",
        "cant" to "can't",
        "wont" to "won't",
        "didnt" to "didn't",
        "doesnt" to "doesn't",
        "isnt" to "isn't",
        "arent" to "aren't",
        "wasnt" to "wasn't",
        "werent" to "weren't",
        "havent" to "haven't",
        "hasnt" to "hasn't",
        "hadnt" to "hadn't",
        "wouldnt" to "wouldn't",
        "couldnt" to "couldn't",
        "shouldnt" to "shouldn't",
        "mustnt" to "mustn't",
        "youre" to "you're",
        "youve" to "you've",
        "youll" to "you'll",
        "youd" to "you'd",
        "theyre" to "they're",
        "theyve" to "they've",
        "theyll" to "they'll",
        "theyd" to "they'd",
        "weve" to "we've",
        "hes" to "he's",
        "shes" to "she's",
        "thats" to "that's",
        "whats" to "what's",
        "whos" to "who's",
        "wheres" to "where's",
        "whens" to "when's",
        "heres" to "here's",
        "theres" to "there's",
        "lets" to "let's",
        "aint" to "ain't",
        "oclock" to "o'clock",
    )

    /** 本身也是合法高频英文单词的词：把带撇号缩写放到第 2 位，不抢占原词首位。 */
    private val AMBIGUOUS_CONTRACTIONS: Map<String, String> = mapOf(
        "ill" to "I'll",
        "id" to "I'd",
        "well" to "we'll",
        "were" to "we're",
        "wed" to "we'd",
        "its" to "it's",
        "hell" to "he'll",
        "shell" to "she'll",
        "shed" to "she'd",
    )

    /**
     * 判断当前光标位置是否应当自动激活一次性大写（`ShiftState.ONCE`）。
     *
     * @param beforeCursor 光标前文本
     * @param mode 当前输入框的自动大写策略（来自 [FieldInputPolicy] 或英文默认句首模式）
     * @param enabled 是否开启「首字母大写」开关
     */
    fun shouldAutoCapitalize(
        beforeCursor: String,
        mode: AutoCapMode,
        enabled: Boolean = true,
    ): Boolean = if (!enabled) {
        false
    } else when (mode) {
        AutoCapMode.NONE -> false
        AutoCapMode.CHARACTERS -> true
        AutoCapMode.WORDS -> {
            if (beforeCursor.isEmpty()) true
            else beforeCursor.last().let { it.isWhitespace() || it in "-\"/([{" }
        }
        AutoCapMode.SENTENCES -> isSentenceStart(beforeCursor)
    }

    /** 根据当前输入框策略解析英文自动大写的生效模式；密码、数字、URL/邮箱与终端/代码框一律禁用。 */
    fun resolveEnglishAutoCapMode(fieldDecision: FieldInputDecision): AutoCapMode = when {
        fieldDecision.isPrivate ||
            fieldDecision.disableAdaptiveHitTest ||
            fieldDecision.isUrlOrEmail ||
            fieldDecision.isCodeOrTerminal -> AutoCapMode.NONE
        fieldDecision.autoCapMode != AutoCapMode.NONE -> fieldDecision.autoCapMode
        else -> AutoCapMode.SENTENCES
    }

    /**
     * 综合「首字母大写」开关、输入框策略与光标前文本，判断是否应自动激活英文一次性大写（`ShiftState.ONCE`）。
     *
     * - [enabled] 为 `false` 时始终关闭，不触发自动大写；
     * - [beforeCursor] 为 `null`（输入连接不可读，而非真正的空串 `""`）时返回 `false`，避免误触发；
     * - 密码、数字、URL/邮箱与代码/终端框始终禁用；
     * - 开启时保留智能句首大写（避开 `Mr.`/`Dr.`/`e.g.` 等缩写）及宿主 `EditorInfo` 大写模式。
     */
    fun shouldAutoCapitalizeEnglish(
        beforeCursor: CharSequence?,
        fieldDecision: FieldInputDecision = FieldInputDecision(),
        enabled: Boolean = DEFAULT_ENGLISH_AUTO_CAPITALIZE,
        privateInput: Boolean = false,
    ): Boolean {
        if (!enabled || privateInput) return false
        val mode = resolveEnglishAutoCapMode(fieldDecision)
        if (mode == AutoCapMode.NONE) return false
        val text = beforeCursor?.toString() ?: return false
        return shouldAutoCapitalize(text, mode)
    }

    /** 光标是否处于英文句子开头（空串、换行后、或 `.`/`?`/`!` 加空白之后，排除常见缩写）。 */
    fun isSentenceStart(beforeCursor: String): Boolean {
        if (beforeCursor.isEmpty()) return true
        val trimmed = beforeCursor.trimEnd { it == ' ' || it == '\t' }
        if (trimmed.isEmpty()) return true
        val last = trimmed.last()
        if (last == '\n' || last == '\r') return true
        // 句末标点后必须已经至少敲了一个空格，才自动大写下一句首字母
        if (trimmed.length == beforeCursor.length) return false
        if (last != '.' && last != '?' && last != '!' && last != '。' && last != '？' && last != '！') {
            return false
        }
        if (last == '.') {
            // 排除省略号 `...` 与常见缩写 `Mr. ` / `Dr. ` / `e.g. `
            if (trimmed.endsWith("..")) return false
            val wordBeforeDot = extractWordBeforeDot(trimmed)
            if (wordBeforeDot.isNotEmpty() && wordBeforeDot.lowercase(Locale.ROOT) in ABBREVIATIONS) {
                return false
            }
        }
        return true
    }

    /**
     * 判定本次空格是否应触发「双击空格转句号 `". "`」。
     */
    fun tryDoubleSpacePeriod(
        beforeCursor: String,
        elapsedSincePrevSpaceMs: Long,
        nowMs: Long,
        enabled: Boolean = true,
        windowMs: Long = DOUBLE_SPACE_WINDOW_MS,
    ): DoubleSpacePeriodResult? {
        if (!enabled) return null
        if (elapsedSincePrevSpaceMs !in 1..windowMs) return null
        if (beforeCursor.length < 2 || !beforeCursor.endsWith(' ')) return null
        val prev = beforeCursor[beforeCursor.length - 2]
        // 前面必须是字母、数字或右括号/引号，避免在已有句号、逗号或连打空格时误转
        val validPrev = prev in 'a'..'z' || prev in 'A'..'Z' || prev in '0'..'9' || prev in ")\"']"
        if (!validPrev) return null
        return DoubleSpacePeriodResult(
            deleteBefore = 1,
            insertText = ". ",
            rollback = RollbackAction.DoubleSpacePeriod(
                replacement = ". ",
                originalSpaces = "  ",
                createdAtMs = nowMs,
            ),
        )
    }

    /**
     * 返回针对英文输入串 [input] 的智能缩写/首字母 I 推荐；无命中时返回 null。
     *
     * @return Pair(推荐词, 是否应置顶到第 1 位)
     */
    fun smartSuggestion(input: String): Pair<String, Boolean>? {
        if (input.isEmpty() || input.any { !it.isLetter() }) return null
        val lower = input.lowercase(Locale.ROOT)
        val allUpper = input.length > 1 && input.all { it in 'A'..'Z' }
        val firstUpper = input[0] in 'A'..'Z'

        UNAMBIGUOUS_CONTRACTIONS[lower]?.let { target ->
            return applyCasing(target, allUpper, firstUpper) to true
        }
        AMBIGUOUS_CONTRACTIONS[lower]?.let { target ->
            return applyCasing(target, allUpper, firstUpper) to false
        }
        return null
    }

    /**
     * 把智能缩写与独立 `i` → `I` 建议融入英文候选列表，保留用户原本的输入作为兜底可选。
     */
    fun enhanceCandidates(input: String, candidates: List<String>): List<String> {
        val (suggestion, promoteFirst) = smartSuggestion(input) ?: return candidates
        val out = ArrayList<String>(candidates.size + 1)
        if (promoteFirst) {
            out += suggestion
            for (c in candidates) {
                if (c != suggestion) out += c
            }
            if (input !in out) out += input
        } else {
            if (candidates.isEmpty()) {
                out += input
                out += suggestion
            } else {
                out += candidates[0]
                if (suggestion != candidates[0]) out += suggestion
                for (i in 1 until candidates.size) {
                    val c = candidates[i]
                    if (c != suggestion) out += c
                }
            }
        }
        return out
    }

    private fun applyCasing(target: String, allUpper: Boolean, firstUpper: Boolean): String = when {
        allUpper -> target.uppercase(Locale.ROOT)
        firstUpper -> target.replaceFirstChar { it.uppercaseChar() }
        else -> target
    }

    private fun extractWordBeforeDot(trimmedEndingInDot: String): String {
        val end = trimmedEndingInDot.length - 1
        var start = end
        while (start > 0) {
            val ch = trimmedEndingInDot[start - 1]
            if (ch !in 'a'..'z' && ch !in 'A'..'Z' && ch != '.') break
            start--
        }
        return trimmedEndingInDot.substring(start, end)
    }
}
