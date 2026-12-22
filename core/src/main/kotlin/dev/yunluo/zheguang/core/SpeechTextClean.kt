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

    private fun isCjk(c: Char): Boolean =
        c in '\u3040'..'\u30ff' || c in '\u3400'..'\u9fff' || c in '\uF900'..'\uFAFF'

    private fun isCjkIdeograph(c: Char): Boolean =
        c in '\u3400'..'\u9fff' || c in '\uF900'..'\uFAFF'

    private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'
    private fun isAsciiUpper(c: Char): Boolean = c in 'A'..'Z'
    private fun isAsciiLower(c: Char): Boolean = c in 'a'..'z'
    private fun isAsciiAlphaNum(c: Char): Boolean = isAsciiDigit(c) || isAsciiUpper(c) || isAsciiLower(c)

    private fun isSingleCapital(s: String, idx: Int): Boolean {
        if (idx !in s.indices || !isAsciiUpper(s[idx])) return false
        val leftOk = idx == 0 || s[idx - 1].isWhitespace() || s[idx - 1].code >= 128
        val rightOk = idx + 1 >= s.length || s[idx + 1].isWhitespace() || s[idx + 1].code >= 128
        return leftOk && rightOk
    }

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

    /** 清洗流式模型（如 X-ASR）的文本输出。 */
    fun cleanStreaming(text: String): String =
        normalizeCjkSpacing(text, SpeechPunctuationMode.AUTO)

    /** 合并 CJK token 间的空格、保留英文单词间距并整理标点周围空白。 */
    fun normalizeCjkSpacing(raw: String, keepPunctuation: Boolean = true): String =
        normalizeCjkSpacing(raw, SpeechPunctuationMode.fromLegacyKeepPunctuation(keepPunctuation))

    /** 合并 CJK token 间的空格、保留英文单词间距、整理全角标点与缩写间距，并按四态标点模式处理。 */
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
        val pass1 = punctSpaceBeforeRegex.replace(collapsed, "$1")
        val pass2 = buildString(pass1.length + 8) {
            var k = 0
            while (k < pass1.length) {
                val c = pass1[k]
                if (c == ' ' && k > 0 && k + 1 < pass1.length &&
                    isSingleCapital(pass1, k - 1) && isSingleCapital(pass1, k + 1)
                ) {
                    k++
                    continue
                }
                if ((c == '.' || c == '?' || c == '!' || c == ',') && isNotEmpty()) {
                    val afterCjk = isCjkIdeograph(last())
                    val isLeadingDecimal = c == '.' && k + 1 < pass1.length && isAsciiDigit(pass1[k + 1])
                    if (afterCjk && !isLeadingDecimal) {
                        append(
                            when (c) {
                                '.' -> '。'
                                '?' -> '？'
                                '!' -> '！'
                                else -> '，'
                            },
                        )
                        while (k + 1 < pass1.length && pass1[k + 1].isWhitespace()) k++
                        k++
                        continue
                    }
                    val betweenSentences = c != ',' && isAsciiLower(last()) &&
                        k + 1 < pass1.length && isAsciiUpper(pass1[k + 1])
                    if (betweenSentences) {
                        append(c).append(' ')
                        k++
                        continue
                    }
                }
                append(c)
                if (c in "，。？！、；：") {
                    while (k + 1 < pass1.length && pass1[k + 1].isWhitespace()) k++
                }
                k++
            }
        }.trim()
        return applyVoicePunctuation(pass2, punctuationMode)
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
        val before = text.getOrNull(idx - 1)
        val after = text.getOrNull(idx + 1)
        if (c == '.') {
            if (after != null && isAsciiDigit(after)) return true
            if (before != null && after != null && isAsciiAlphaNum(before) && isAsciiAlphaNum(after)) return true
            return false
        }
        if (c == ',' || c == ':' || c == '：') {
            return before != null && after != null && isAsciiDigit(before) && isAsciiDigit(after)
        }
        return false
    }

    private fun isTrailingPunct(c: Char): Boolean =
        c in "。？！；：，、.?!;:,"

    private fun isSpeechPunct(c: Char): Boolean =
        c in "，。？！、；：“”‘’（）【】《》,.?!;:\"'()[]"

    /** 拼接多段语音结果，保持中英文与标点间距规则一致。 */
    fun joinSpeechText(
        prefix: String,
        segment: String,
        mode: SpeechPunctuationMode = SpeechPunctuationMode.AUTO,
    ): String {
        if (prefix.isEmpty()) return segment
        if (segment.isEmpty()) return prefix
        val left = prefix.last()
        val right = segment.first()
        val leftPunct = left in ",.?!;:"
        var needSpace = left.code < 128 && right.code < 128 &&
            (isAsciiAlphaNum(left) || leftPunct) && isAsciiAlphaNum(right)
        if (mode == SpeechPunctuationMode.SPACE && !left.isWhitespace() && !right.isWhitespace()) {
            needSpace = true
        }
        return if (needSpace) "$prefix $segment" else "$prefix$segment"
    }

    // ---- 中文口语数字反归一化（ITN，与桌面端 / MSIME voice::numbers 对齐） ----

    private val KEEP_AS_WRITTEN = listOf(
        "二百五", "一五一十", "十全十美", "五十步笑百步", "三十而立", "四十不惑",
        "十万火急", "十万八千里", "七十二变", "三十六计", "十八般", "十有八九",
        "九九归一", "百分之百", "七零八落", "七零八碎", "零七八碎", "二八年华",
        "一百单八", "一千零一夜",
    )
    private val TIMES_OF_DAY = listOf(
        "凌晨", "早上", "早晨", "上午", "中午", "下午", "傍晚", "晚上", "夜里",
        "半夜", "今晚", "明早", "明晚",
    )
    private val WEEKDAY_PREFIXES = listOf("周", "星期", "礼拜")
    private val DECIMAL_UNITS = listOf(
        "万", "亿", "元", "块", "角", "毛", "米", "公里", "千米", "厘米", "毫米",
        "公斤", "千克", "克", "斤", "吨", "升", "毫升", "度", "秒", "倍", "寸",
        "英寸", "分",
    )
    private val MEASURES = listOf(
        "个", "人", "位", "名", "次", "遍", "天", "年", "月", "日", "号", "岁",
        "分钟", "秒", "小时", "元", "块", "米", "公里", "斤", "公斤", "件", "条",
        "张", "本", "页", "家", "款", "台", "辆", "届", "期", "章", "节", "层",
        "楼", "点",
    )

    private fun cnDigitOf(c: Char): Long? = when (c) {
        '零', '〇' -> 0L
        '一' -> 1L
        '二', '两' -> 2L
        '三' -> 3L
        '四' -> 4L
        '五' -> 5L
        '六' -> 6L
        '七' -> 7L
        '八' -> 8L
        '九' -> 9L
        else -> null
    }

    private fun cnPlaceOf(c: Char): Long? = when (c) {
        '十' -> 10L
        '百' -> 100L
        '千' -> 1000L
        else -> null
    }

    private fun isCnNumeral(c: Char): Boolean =
        cnDigitOf(c) != null || cnPlaceOf(c) != null || c == '万' || c == '亿'

    private fun numeralEnd(s: String, start: Int): Int {
        var e = start
        while (e < s.length && isCnNumeral(s[e])) e++
        return e
    }

    private fun digitEnd(s: String, start: Int): Int {
        var e = start
        while (e < s.length && cnDigitOf(s[e]) != null) e++
        return e
    }

    private fun cnDigitString(s: String, start: Int, end: Int): String? {
        if (start >= end) return null
        val sb = StringBuilder(end - start)
        for (i in start until end) {
            val d = cnDigitOf(s[i]) ?: return null
            sb.append(('0'.code + (d % 10).toInt()).toChar())
        }
        return sb.toString()
    }

    private fun cnSectionValue(s: String, start: Int, end: Int): Long? {
        if (start >= end) return null
        var total = 0L
        var pending: Long? = null
        var lastPlace = 10000L
        var zeroAfterPlace = false
        for (idx in start until end) {
            val c = s[idx]
            val place = cnPlaceOf(c)
            if (place != null) {
                if (place >= lastPlace) return null
                val count = when {
                    pending != null -> pending.also { pending = null }
                    place == 10L && idx == start -> 1L
                    else -> return null
                }
                total += count * place
                lastPlace = place
                zeroAfterPlace = false
            } else {
                val d = cnDigitOf(c) ?: return null
                if (pending != null) return null
                if (d == 0L) {
                    if (zeroAfterPlace || lastPlace == 10000L) return null
                    zeroAfterPlace = true
                } else {
                    pending = d
                }
            }
        }
        val p = pending ?: return if (zeroAfterPlace) null else total
        return when {
            lastPlace == 10000L -> p
            zeroAfterPlace || lastPlace == 10L -> total + p
            else -> total + p * (lastPlace / 10L)
        }
    }

    private fun cnCardinalValue(s: String, start: Int, end: Int): Long? {
        if (start >= end) return null
        if (end - start == 1 && cnDigitOf(s[start]) == 0L) return 0L
        for ((unitChar, unitVal) in listOf('亿' to 100_000_000L, '万' to 10_000L)) {
            var split = -1
            for (i in start until end) {
                if (s[i] == unitChar) {
                    split = i
                    break
                }
            }
            if (split >= 0) {
                for (i in (split + 1) until end) {
                    if (s[i] == unitChar) return null
                }
                val high = cnCardinalValue(s, start, split) ?: return null
                if (high == 0L) return null
                val restLen = end - (split + 1)
                val low = when {
                    restLen == 0 -> 0L
                    restLen == 1 && (cnDigitOf(s[split + 1]) ?: 0L) > 0L ->
                        cnDigitOf(s[split + 1])!! * (unitVal / 10L)
                    s[split + 1] == '零' -> cnCardinalValue(s, split + 2, end) ?: return null
                    else -> cnCardinalValue(s, split + 1, end) ?: return null
                }
                if (low >= unitVal) return null
                if (high > (Long.MAX_VALUE - low) / unitVal) return null
                return high * unitVal + low
            }
        }
        return cnSectionValue(s, start, end)
    }

    private fun cnCardinalWritten(s: String, start: Int, end: Int): String? {
        val value = cnCardinalValue(s, start, end) ?: return null
        if (end > start + 1) {
            val last = s[end - 1]
            if (last == '万' || last == '亿') {
                var bodyHasBig = false
                for (i in start until end - 1) {
                    if (s[i] == '万' || s[i] == '亿') {
                        bodyHasBig = true
                        break
                    }
                }
                if (!bodyHasBig) {
                    val bodyVal = cnCardinalValue(s, start, end - 1)
                    if (bodyVal != null) return "$bodyVal$last"
                }
            }
        }
        return value.toString()
    }

    private data class CnNumMatch(val end: Int, val written: String)

    private fun endsWithAny(s: String, end: Int, list: List<String>): Boolean =
        list.any { pat -> end >= pat.length && s.regionMatches(end - pat.length, pat, 0, pat.length) }

    private fun startsWithAny(s: String, idx: Int, list: List<String>): String? =
        list.firstOrNull { pat -> s.regionMatches(idx, pat, 0, pat.length) }

    private fun matchCnPercent(s: String, start: Int): CnNumMatch? {
        val numStart = start + 3
        val runEnd = numeralEnd(s, numStart)
        if (runEnd == numStart) return null
        fun keepOrig(end: Int) = CnNumMatch(end, s.substring(start, end))
        var end = runEnd
        var frac: String? = null
        if (s.getOrNull(end) == '点') {
            val fracEnd = numeralEnd(s, end + 1)
            val f = cnDigitString(s, end + 1, fracEnd)
            if (f.isNullOrEmpty()) return keepOrig(fracEnd)
            end = fracEnd
            frac = f
        }
        val after = s.getOrNull(end)
        if (after == '几' || after == '多' || after == '来') return keepOrig(end + 1)
        val value = cnCardinalValue(s, numStart, runEnd) ?: return keepOrig(end)
        val written = if (frac != null) "$value.$frac%" else "$value%"
        return CnNumMatch(end, written)
    }

    private fun matchCnYear(s: String, start: Int, runEnd: Int): CnNumMatch? {
        val len = runEnd - start
        if (len !in 2..4) return null
        for (i in start until runEnd) if (s[i] == '两') return null
        if (len == 2) {
            val a = cnDigitOf(s[start])
            val b = cnDigitOf(s[start + 1])
            if (a != null && b != null && b == a + 1L) return null
        }
        val digits = cnDigitString(s, start, runEnd) ?: return null
        val afterYear = s.getOrNull(runEnd) == '年' && !s.regionMatches(runEnd, "年级", 0, 2)
        val decade = len == 2 && (s.getOrNull(runEnd) == '后' || s.regionMatches(runEnd, "年代", 0, 2))
        return if (afterYear || decade) CnNumMatch(runEnd, digits) else null
    }

    private fun matchCnDate(s: String, start: Int, runEnd: Int): CnNumMatch? {
        val month = cnCardinalValue(s, start, runEnd) ?: return null
        if (s.getOrNull(runEnd) != '月' || month !in 1L..12L) return null
        val dayStart = runEnd + 1
        val dayEnd = numeralEnd(s, dayStart)
        val day = cnCardinalValue(s, dayStart, dayEnd) ?: return null
        if (day !in 1L..31L) return null
        val mark = s.getOrNull(dayEnd)
        if (mark != '日' && mark != '号') return null
        return CnNumMatch(dayEnd + 1, "${month}月${day}$mark")
    }

    private fun matchCnClockSuffix(s: String, afterPoint: Int, hour: Long, afterTimeOfDay: Boolean): CnNumMatch? {
        val minEnd = numeralEnd(s, afterPoint)
        if (minEnd > afterPoint) {
            val minLen = minEnd - afterPoint
            val padded = minLen > 1 && s[afterPoint] == '零'
            val minute = cnCardinalValue(s, if (padded) afterPoint + 1 else afterPoint, minEnd) ?: return null
            if (minute >= 60L) return null
            if (s.getOrNull(minEnd) != '分' || s.regionMatches(minEnd, "分钟", 0, 2)) return null
            if (minLen == 1 && s[afterPoint] == '十' && !afterTimeOfDay) return null
            val minStr = if (padded && minute < 10L) "0$minute" else minute.toString()
            return CnNumMatch(minEnd + 1, "${hour}点${minStr}分")
        }
        val mark = s.getOrNull(afterPoint)
        if (mark == '半' || mark == '整') {
            if (hour == 1L && !afterTimeOfDay) return null
            return CnNumMatch(afterPoint + 1, "${hour}点$mark")
        }
        if (afterTimeOfDay) return CnNumMatch(afterPoint, "${hour}点")
        return null
    }

    private fun matchCnClock(s: String, start: Int, runEnd: Int): CnNumMatch? {
        if (s.getOrNull(runEnd) != '点') return null
        val first = s[start]
        val weekday = runEnd > start + 1 && first in "一二三四五六" && endsWithAny(s, start, WEEKDAY_PREFIXES)
        val hourStart = start + if (weekday) 1 else 0
        val hour = cnCardinalValue(s, hourStart, runEnd) ?: return null
        if (hour > 24L) return null
        val afterTimeOfDay = weekday || endsWithAny(s, start, TIMES_OF_DAY)
        val found = matchCnClockSuffix(s, runEnd + 1, hour, afterTimeOfDay) ?: return null
        return if (weekday) found.copy(written = "$first${found.written}") else found
    }

    private fun matchCnDecimal(s: String, start: Int, runEnd: Int): CnNumMatch? {
        val whole = cnCardinalValue(s, start, runEnd) ?: return null
        if (s.getOrNull(runEnd) != '点') return null
        val fracEnd = digitEnd(s, runEnd + 1)
        val frac = cnDigitString(s, runEnd + 1, fracEnd) ?: return null
        if (frac.isEmpty()) return null
        var unit = startsWithAny(s, fracEnd, DECIMAL_UNITS)
        if (unit == "分" && s.regionMatches(fracEnd, "分之", 0, 2)) unit = null
        if (unit == null && s[start] != '零') return null
        val out = "$whole.$frac"
        return if (unit == "万" || unit == "亿") {
            CnNumMatch(fracEnd + 1, "$out$unit")
        } else {
            CnNumMatch(fracEnd, out)
        }
    }

    private fun matchCnDigitRun(s: String, start: Int, runEnd: Int): CnNumMatch? {
        val len = runEnd - start
        if (len < 3) return null
        for (i in start until runEnd) if (s[i] == '两') return null
        if (len == 4 && s[start] == s[start + 1] && s[start + 2] == s[start + 3]) return null
        val digits = cnDigitString(s, start, runEnd) ?: return null
        return CnNumMatch(runEnd, digits)
    }

    private fun matchCnCardinal(s: String, start: Int, runEnd: Int): CnNumMatch? {
        var hasPlaceOrBig = false
        for (i in start until runEnd) {
            if (cnPlaceOf(s[i]) != null || s[i] == '万' || s[i] == '亿') {
                hasPlaceOrBig = true
                break
            }
        }
        if (!hasPlaceOrBig) return null
        val before = s.getOrNull(start - 1)
        val after = s.getOrNull(runEnd)
        if (before == '几' || before == '数' || after == '几' || after == '来') return null
        val len = runEnd - start
        val teens = s[start] == '十' && len <= 2
        if (teens && startsWithAny(s, runEnd, MEASURES) == null && before != '第') return null
        if (after == '度' || after == '块' || after == '元') {
            val tailStart = runEnd + 1
            val tailEnd = numeralEnd(s, tailStart)
            val tailLen = tailEnd - tailStart
            val spokenFrac = when {
                tailLen == 2 && s[tailStart] == '零' -> (cnDigitOf(s[tailStart + 1]) ?: 0L) > 0L
                tailLen == 1 -> (cnDigitOf(s[tailStart]) ?: 0L) in 2L..9L
                else -> false
            }
            if (spokenFrac && startsWithAny(s, tailEnd, MEASURES) == null) return null
        }
        val written = cnCardinalWritten(s, start, runEnd) ?: return null
        return CnNumMatch(runEnd, written)
    }

    /** 将语音转写中的中文口语数字转为阿拉伯数字（保留成语、约数与口语化小额写法）。 */
    fun normalizeChineseNumbers(text: String): String {
        if (text.isEmpty()) return ""
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val kept = startsWithAny(text, index, KEEP_AS_WRITTEN)
            if (kept != null) {
                val endsWithNum = isCnNumeral(kept.last())
                val nextIsNum = text.getOrNull(index + kept.length)?.let(::isCnNumeral) == true
                if (!endsWithNum || !nextIsNum) {
                    out.append(kept)
                    index += kept.length
                    continue
                }
            }
            if (text.regionMatches(index, "百分之", 0, 3)) {
                val found = matchCnPercent(text, index)
                if (found != null) {
                    out.append(found.written)
                    index = found.end
                    continue
                }
            }
            if (!isCnNumeral(text[index])) {
                out.append(text[index])
                index++
                continue
            }
            val runEnd = numeralEnd(text, index)
            val found = matchCnYear(text, index, runEnd)
                ?: matchCnDate(text, index, runEnd)
                ?: matchCnClock(text, index, runEnd)
                ?: matchCnDecimal(text, index, runEnd)
                ?: matchCnDigitRun(text, index, runEnd)
                ?: matchCnCardinal(text, index, runEnd)
            if (found != null) {
                out.append(found.written)
                index = found.end
            } else {
                out.append(text, index, runEnd)
                index = runEnd
            }
        }
        return out.toString()
    }
}
