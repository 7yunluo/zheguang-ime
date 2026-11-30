package dev.yunluo.zheguang.core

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

    /** 清洗 SenseVoice 富文本输出（支持保留或去掉标点）。 */
    fun cleanSenseVoice(
        text: String,
        detectedLanguage: String = "",
        keepPunctuation: Boolean = true,
    ): String {
        val langTag = detectedLanguage.removePrefix("<|").removeSuffix("|>")
        if (langTag.equals("nospeech", ignoreCase = true) ||
            text.contains("<|nospeech|>", ignoreCase = true)
        ) {
            return ""
        }
        val plain = richTagRegex.replace(text, "")
        return normalizeCjkSpacing(plain, keepPunctuation)
    }

    /** 清洗流式模型（如 Paraformer）的文本输出。 */
    fun cleanStreaming(text: String): String = normalizeCjkSpacing(text, keepPunctuation = true)

    /** 合并 CJK token 间的空格、保留英文单词间距并整理标点周围空白。 */
    fun normalizeCjkSpacing(raw: String, keepPunctuation: Boolean = true): String {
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
                    (isCjk(left) && (isCjk(right) || right.isDigit())) ||
                        (left.isDigit() && isCjk(right))
                    )
                if (!tokenSpace && isNotEmpty() && right != null) append(' ')
                i = next
            }
        }
        val cleaned = if (keepPunctuation) {
            var out = punctSpaceBeforeRegex.replace(collapsed, "$1")
            out = cjkPunctSpaceAfterRegex.replace(out, "$1")
            out
        } else {
            val stripped = buildString(collapsed.length) {
                collapsed.forEachIndexed { idx, c ->
                    if (!isSpeechPunct(c)) {
                        append(c)
                    } else {
                        val before = collapsed.getOrNull(idx - 1)
                        val after = collapsed.getOrNull(idx + 1)
                        val keepNumericDot = (c == '.' || c == ',') &&
                            before?.isDigit() == true && after?.isDigit() == true
                        append(if (keepNumericDot) c else ' ')
                    }
                }
            }
            whitespaceRegex.replace(stripped, " ")
        }
        return cleaned.trim()
    }

    private fun isSpeechPunct(c: Char): Boolean =
        c in "，。？！、；：“”‘’（）【】《》,.?!;:\"'()[]"
}
