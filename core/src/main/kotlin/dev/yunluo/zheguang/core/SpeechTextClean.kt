package dev.yunluo.zheguang.core

/**
 * 语音标点处理模式（四选一）。
 */
enum class SpeechPunctuationMode(
    val key: String,
    val label: String,
    val summary: String,
) {
    AUTO(
        key = "auto",
        label = "智能添加标点",
        summary = "保留识别模型生成的句中与句末标点",
    ),
    OMIT_TRAILING(
        key = "omit_trailing",
        label = "句末不加标点",
        summary = "保留句中标点，自动去掉文本末尾的句末与停顿标点",
    ),
    OMIT_ALL(
        key = "omit_all",
        label = "省略所有标点",
        summary = "移除语音标点（保留数字小数点与千分位），不补空格",
    ),
    SPACE(
        key = "space",
        label = "空格代替标点",
        summary = "将语音标点替换为空格并折叠多余空白（保留数字小数点与千分位）",
    ),
    ;

    /** 向旧版客户端回写 `voice_keep_punctuation` 时的兼容映射。 */
    val legacyKeepPunctuation: Boolean
        get() = this == AUTO || this == OMIT_TRAILING

    companion object {
        val DEFAULT: SpeechPunctuationMode = AUTO

        fun fromKey(raw: String?): SpeechPunctuationMode =
            when (raw?.trim()?.lowercase()) {
                "auto" -> AUTO
                "omit_trailing" -> OMIT_TRAILING
                "omit_all" -> OMIT_ALL
                "space" -> SPACE
                else -> DEFAULT
            }

        fun fromLegacyKeepPunctuation(keepPunctuation: Boolean): SpeechPunctuationMode =
            if (keepPunctuation) AUTO else SPACE
    }
}

/**
 * 语音识别输出文本的纯函数清洗。
 *
 * 1. SenseVoice 会带出 `<|zh|>`, `<|NEUTRAL|>`, `<|Speech|>`, `<|withitn|>` 等富文本标签，
 *    出现 `<|nospeech|>` 时整段视作空结果。
 * 2. SenseVoice 的汉字/日文 token 之间可能带空格，这里只合并 CJK 相邻或 CJK 与数字之间的 token 空格，
 *    保留英文单词之间的空格。
 * 3. Paraformer 流式模型也会出现汉字之间的多余空格，统一清理；同时保留数字小数点/千分位格式。
 */
object SpeechTextClean {

    private val richTagRegex = Regex("<\\|[^|]+\\|>")
    private val whitespaceRegex = Regex("\\s+")
    private val punctSpaceBeforeRegex = Regex("\\s+([，。？！、；：,.?!;:])")
    private val cjkPunctSpaceAfterRegex = Regex("([，。？！、；：])\\s+")

    private fun isCjk(c: Char): Boolean =
        c in '\u3040'..'\u30ff' || c in '\u3400'..'\u9fff'

    private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

    /** 清洗 SenseVoice 富文本输出（支持保留或去掉标点）。 */
    fun cleanSenseVoice(
        text: String,
        detectedLanguage: String = "",
        keepPunctuation: Boolean = true,
    ): String = cleanSenseVoice(
        text = text,
        detectedLanguage = detectedLanguage,
        punctuationMode = SpeechPunctuationMode.fromLegacyKeepPunctuation(keepPunctuation),
    )

    /** 清洗 SenseVoice 富文本输出（按四态标点模式处理）。 */
    fun cleanSenseVoice(
        text: String,
        detectedLanguage: String,
        punctuationMode: SpeechPunctuationMode,
    ): String {
        val langTag = detectedLanguage.removePrefix("<|").removeSuffix("|>")
        if (langTag.equals("nospeech", ignoreCase = true) ||
            text.contains("<|nospeech|>", ignoreCase = true)
        ) {
            return ""
        }
        val plain = richTagRegex.replace(text, "")
        return normalizeCjkSpacing(plain, punctuationMode)
    }

    /** 清洗流式模型（如 Paraformer）的文本输出。 */
    fun cleanStreaming(text: String): String =
        normalizeCjkSpacing(text, SpeechPunctuationMode.AUTO)

    /** 合并 CJK token 间的空格、保留英文单词间距并整理标点周围空白。 */
    fun normalizeCjkSpacing(raw: String, keepPunctuation: Boolean = true): String =
        normalizeCjkSpacing(raw, SpeechPunctuationMode.fromLegacyKeepPunctuation(keepPunctuation))

    /** 合并 CJK token 间的空格、保留英文单词间距，并按四态标点模式处理。 */
    fun normalizeCjkSpacing(raw: String, punctuationMode: SpeechPunctuationMode): String {
        if (raw.isBlank()) return ""
        val collapsed = buildString(raw.length) {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (!c.isWhitespace()) {
                    append(c)
                    i++
                    continue
                }
                var next = i + 1
                while (next < raw.length && raw[next].isWhitespace()) next++
                val left = lastOrNull()
                val right = raw.getOrNull(next)
                val tokenSpace = left != null && right != null && (
                    (isCjk(left) && (isCjk(right) || isAsciiDigit(right))) ||
                        (isAsciiDigit(left) && isCjk(right))
                    )
                if (!tokenSpace && isNotEmpty() && right != null) append(' ')
                i = next
            }
        }
        var normalized = punctSpaceBeforeRegex.replace(collapsed, "$1")
        normalized = cjkPunctSpaceAfterRegex.replace(normalized, "$1").trim()
        return applyVoicePunctuation(normalized, punctuationMode)
    }

    /** 按四态语音标点模式对已完成 ASR/补标点/纠错的文本做最终标点处理。 */
    fun applyVoicePunctuation(text: String, mode: SpeechPunctuationMode): String {
        if (text.isEmpty()) return ""
        return when (mode) {
            SpeechPunctuationMode.AUTO -> text
            SpeechPunctuationMode.OMIT_TRAILING -> {
                var end = text.length
                while (end > 0 && (text[end - 1].isWhitespace() || isTrailingPunct(text[end - 1]))) {
                    end--
                }
                text.substring(0, end)
            }
            SpeechPunctuationMode.OMIT_ALL -> {
                val stripped = buildString(text.length) {
                    text.forEachIndexed { idx, c ->
                        if (!isSpeechPunct(c) || isProtectedNumericPunct(text, idx)) {
                            append(c)
                        }
                    }
                }
                whitespaceRegex.replace(stripped, " ").trim()
            }
            SpeechPunctuationMode.SPACE -> {
                val stripped = buildString(text.length) {
                    text.forEachIndexed { idx, c ->
                        if (!isSpeechPunct(c) || isProtectedNumericPunct(text, idx)) {
                            append(c)
                        } else {
                            append(' ')
                        }
                    }
                }
                whitespaceRegex.replace(stripped, " ").trim()
            }
        }
    }

    private fun isProtectedNumericPunct(text: String, idx: Int): Boolean {
        val c = text[idx]
        val after = text.getOrNull(idx + 1)
        if (c == '.') {
            return after != null && isAsciiDigit(after)
        }
        if (c == ',') {
            val before = text.getOrNull(idx - 1)
            return before != null && after != null && isAsciiDigit(before) && isAsciiDigit(after)
        }
        return false
    }

    private fun isTrailingPunct(c: Char): Boolean =
        c in "。？！；：，、.?!;:,"

    private fun isSpeechPunct(c: Char): Boolean =
        c in "，。？！、；：“”‘’（）【】《》,.?!;:\"'()[]"
}
