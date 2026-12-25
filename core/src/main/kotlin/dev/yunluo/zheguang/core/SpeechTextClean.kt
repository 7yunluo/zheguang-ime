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
        val pass3 = tightenSpokenAcronyms(pass2)
        return applyVoicePunctuation(pass3, punctuationMode)
    }

    private val SPOKEN_TECH_ACRONYMS: List<Pair<String, String>> = listOf(
        "g p t 4 o" to "GPT4o",
        "g p t 4" to "GPT4",
        "g p t 5" to "GPT5",
        "v s code" to "VSCode",
        "h t m l" to "HTML",
        "j s o n" to "JSON",
        "g p t" to "GPT",
        "a p i" to "API",
        "c p u" to "CPU",
        "g p u" to "GPU",
        "i o s" to "iOS",
        "u s b" to "USB",
        "p d f" to "PDF",
        "s q l" to "SQL",
        "l l m" to "LLM",
        "a s r" to "ASR",
        "o c r" to "OCR",
        "c s s" to "CSS",
        "u r l" to "URL",
        "s d k" to "SDK",
        "i d e" to "IDE",
        "c l i" to "CLI",
        "g u i" to "GUI",
        "m c p" to "MCP",
        "r a g" to "RAG",
        "v p n" to "VPN",
        "s s h" to "SSH",
        "p r" to "PR",
    )

    /** 收紧口语拼读的字母/数字技术缩写（如 `g p t 4 o -> GPT4o`、`v s code -> VSCode`、`a p i -> API`）。 */
    private fun tightenSpokenAcronyms(text: String): String {
        if (text.length < 3 || !text.contains(' ')) return text
        var out: StringBuilder? = null
        var copied = 0
        var i = 0
        val n = text.length
        while (i < n) {
            if (!isAsciiAlphaNum(text[i])) {
                i++
                continue
            }
            val leftOk = i == 0 || !isAsciiAlphaNum(text[i - 1])
            if (leftOk) {
                var matchedPat: String? = null
                var matchedRepl: String? = null
                for ((pat, repl) in SPOKEN_TECH_ACRONYMS) {
                    if (i + pat.length > n) continue
                    if (!text.regionMatches(i, pat, 0, pat.length, ignoreCase = true)) continue
                    val end = i + pat.length
                    val rightOk = end >= n || !isAsciiAlphaNum(text[end])
                    if (!rightOk) continue
                    // 2 字母小写 `p r` 仅在周边存在中文或原本全大写时收紧，避免误伤纯英文片段
                    if (pat == "p r" && text[i] == 'p' && !hasNearbyCjk(text, i, end)) continue
                    matchedPat = pat
                    matchedRepl = repl
                    break
                }
                if (matchedPat != null && matchedRepl != null) {
                    val sb = out ?: StringBuilder(n).also { out = it }
                    sb.append(text, copied, i).append(matchedRepl)
                    i += matchedPat.length
                    copied = i
                    continue
                }
            }
            i++
        }
        val afterKnown = out?.append(text, copied, n)?.toString() ?: text
        // 收紧形如 `GPT 4 o` / `GPT 4` 中已合并的大写缩写后紧跟的散落单数字+单字母尾缀（如 `4 o` -> `4o`）
        return Regex("(?<![A-Za-z0-9])([A-Z]{2,6})\\s+(\\d)\\s+([A-Za-z])(?![A-Za-z0-9])")
            .replace(afterKnown) { m -> "${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}" }
    }

    private fun hasNearbyCjk(text: String, start: Int, end: Int): Boolean {
        val lo = (start - 3).coerceAtLeast(0)
        val hi = (end + 3).coerceAtMost(text.length)
        for (idx in lo until hi) {
            if (idx in start until end) continue
            if (isCjk(text[idx])) return true
        }
        return false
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
        "九九归一", "百分之百", "百分百", "七零八落", "七零八碎", "零七八碎", "二八年华",
        "一百单八", "一千零一夜", "一心一意", "三心二意", "一举两得", "一石二鸟",
        "一干二净", "一清二楚", "一分为二", "三番五次", "三长两短", "四面八方",
        "五湖四海", "五花八门", "六神无主", "七上八下", "七嘴八舌", "八仙过海",
        "九牛一毛", "十拿九稳", "千方百计", "千山万水", "千辛万苦", "万无一失",
        "万众一心", "成千上万", "半斤八两", "独一无二", "举一反三", "一模一样",
        "一如既往",
    )
    private val TIMES_OF_DAY = listOf(
        "凌晨", "早上", "早晨", "上午", "中午", "下午", "傍晚", "晚上", "夜里",
        "半夜", "今晚", "明早", "明晚",
    )
    private val SCORE_PREFIXES = listOf(
        "评分", "打分", "得分", "均分", "总分", "满分", "考了", "得了", "成绩",
        "扣了", "加了", "差了", "评价",
    )
    private val CLOCK_TRAILING_CUES = listOf(
        "开会", "出发", "开始", "结束", "起床", "睡觉", "下班", "上班", "直播",
        "发车", "起飞", "准时", "左右", "之前", "之后", "见", "到", "走", "前", "后",
    )
    private val VERSION_DECIMAL_PREFIXES = listOf(
        "版本号", "版本", "安卓", "鸿蒙", "系统", "内核", "更新到", "升级到", "升到",
        "评分", "打分", "得分", "均分", "总分", "满分", "考了", "得了", "分数",
        "权重", "阈值", "系数", "比例", "倍率", "直径", "半径", "面积", "身高",
        "体重", "体温", "股价", "汇率", "利率", "指数", "v", "V",
    )
    private val WEEKDAY_PREFIXES = listOf("周", "星期", "礼拜")
    private val DECIMAL_UNITS = listOf(
        "万", "亿", "元", "块", "角", "毛", "米", "公里", "千米", "厘米", "毫米",
        "公斤", "千克", "克", "斤", "吨", "升", "毫升", "度", "秒", "倍", "寸",
        "英寸", "分", "折",
    )
    private val MEASURES = listOf(
        "个", "人", "位", "名", "次", "遍", "天", "年", "月", "日", "号", "岁",
        "分钟", "秒", "小时", "元", "块", "米", "公里", "千米", "厘米", "毫米",
        "斤", "公斤", "千克", "克", "吨", "升", "毫升", "度", "折", "倍", "寸",
        "英寸", "件", "条", "张", "本", "页", "家", "款", "台", "辆", "届", "期",
        "章", "节", "层", "楼", "点", "份", "杯", "盒", "瓶", "箱", "包", "分",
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

    private fun cnDigitOrYaoOf(c: Char): Long? = if (c == '幺') 1L else cnDigitOf(c)

    private fun numeralEnd(s: String, start: Int): Int {
        var e = start
        while (e < s.length && isCnNumeral(s[e])) e++
        return e
    }

    private fun digitOrYaoEnd(s: String, start: Int): Int {
        var e = start
        while (e < s.length && cnDigitOrYaoOf(s[e]) != null) e++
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

    private fun matchCnPercent(s: String, start: Int, suffix: String = "%"): CnNumMatch? {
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
        val written = if (frac != null) "$value.$frac$suffix" else "$value$suffix"
        return CnNumMatch(end, written)
    }

    private fun matchCnNegative(s: String, start: Int): CnNumMatch? {
        // 1. 零下五度 / 零下十五度 / 零下三点五度
        if (s.regionMatches(start, "零下", 0, 2)) {
            val numStart = start + 2
            val runEnd = numeralEnd(s, numStart)
            if (runEnd == numStart) return null
            val whole = cnCardinalValue(s, numStart, runEnd) ?: return null
            var end = runEnd
            var frac: String? = null
            if (s.getOrNull(end) == '点') {
                val fracEnd = digitEnd(s, end + 1)
                val f = cnDigitString(s, end + 1, fracEnd)
                if (!f.isNullOrEmpty()) {
                    end = fracEnd
                    frac = f
                }
            }
            val unit = startsWithAny(s, end, listOf("摄氏度", "℃", "度")) ?: return null
            val numStr = if (frac != null) "$whole.$frac" else whole.toString()
            return CnNumMatch(end + unit.length, "零下$numStr$unit")
        }
        // 2. 负十 / 负三点五 / 负十五度 / 负一楼 / 负百分之五
        if (s[start] != '负') return null
        val numStart = start + 1
        if (s.regionMatches(numStart, "百分之", 0, 3)) {
            val pct = matchCnPercent(s, numStart) ?: return null
            if (!pct.written.endsWith("%")) return null
            return CnNumMatch(pct.end, "-${pct.written}")
        }
        val runEnd = numeralEnd(s, numStart)
        if (runEnd == numStart) return null
        val whole = cnCardinalValue(s, numStart, runEnd) ?: return null
        var end = runEnd
        var frac: String? = null
        if (s.getOrNull(end) == '点') {
            val fracEnd = digitEnd(s, end + 1)
            val f = cnDigitString(s, end + 1, fracEnd)
            if (!f.isNullOrEmpty()) {
                end = fracEnd
                frac = f
            }
        }
        val after = s.getOrNull(end)
        val hasMeasure = startsWithAny(s, end, MEASURES) != null
        val validSingle = frac != null || whole >= 10L || hasMeasure ||
            after == null || !isCjkIdeograph(after)
        if (!validSingle) return null
        val numStr = if (frac != null) "$whole.$frac" else whole.toString()
        return CnNumMatch(end, "-$numStr")
    }

    private fun matchCnFraction(s: String, start: Int, runEnd: Int): CnNumMatch? {
        if (!s.regionMatches(runEnd, "分之", 0, 2)) return null
        val denom = cnCardinalValue(s, start, runEnd) ?: return null
        if (denom !in 2L..10000L) return null
        val numStart = runEnd + 2
        val numEnd = numeralEnd(s, numStart)
        if (numEnd == numStart) return null
        val after = s.getOrNull(numEnd)
        if (after == '几' || after == '多' || after == '来') return null
        val numer = cnCardinalValue(s, numStart, numEnd) ?: return null
        if (numer !in 1L..denom) return null
        return CnNumMatch(numEnd, "$numer/$denom")
    }

    private fun matchCnRatio(s: String, start: Int, runEnd: Int): CnNumMatch? {
        if (s.getOrNull(runEnd) != '比') return null
        val before = s.getOrNull(start - 1)
        if (before == '几' || before == '数') return null
        val rightStart = runEnd + 1
        val rightEnd = numeralEnd(s, rightStart)
        if (rightEnd == rightStart) return null
        val after = s.getOrNull(rightEnd)
        if (after == '几' || after == '多' || after == '来' || after == '较' || after == '如') return null
        val leftVal = cnCardinalValue(s, start, runEnd) ?: return null
        val rightVal = cnCardinalValue(s, rightStart, rightEnd) ?: return null
        if (leftVal !in 1L..10000L || rightVal !in 1L..10000L) return null
        return CnNumMatch(rightEnd, "$leftVal:$rightVal")
    }

    private fun matchCnDiscount(s: String, start: Int, runEnd: Int): CnNumMatch? {
        if (s.getOrNull(runEnd) != '折') return null
        val afterZhe = s.getOrNull(runEnd + 1)
        if (afterZhe != null && afterZhe in "扣光腾叠断磨损旧返射") return null
        val len = runEnd - start
        if (len == 2) {
            val d1 = cnDigitOf(s[start])
            val d2 = cnDigitOf(s[start + 1])
            if (d1 != null && d2 != null && d1 in 1L..9L && d2 in 1L..9L && s[start] != '两' && s[start + 1] != '两') {
                return CnNumMatch(runEnd + 1, "${d1}${d2}折")
            }
        }
        if (len == 1) {
            val d = cnDigitOf(s[start])
            val before = s.getOrNull(start - 1)
            if (d != null && d in 1L..9L && s[start] != '两' && (d >= 2L || before == '打' || before == '享')) {
                return CnNumMatch(runEnd + 1, "${d}折")
            }
        }
        return null
    }

    private fun matchCnRange(s: String, start: Int, runEnd: Int): CnNumMatch? {
        val before = s.getOrNull(start - 1)
        if (before == '几' || before == '数') return null
        // 支持整数或小数范围：十到二十个 / 五至十天 / 三点五到四点五米
        var leftEnd = runEnd
        var leftStr: String? = null
        val leftWhole = cnCardinalValue(s, start, runEnd) ?: return null
        if (s.getOrNull(leftEnd) == '点') {
            val fracEnd = digitEnd(s, leftEnd + 1)
            val f = cnDigitString(s, leftEnd + 1, fracEnd)
            if (!f.isNullOrEmpty()) {
                leftStr = "$leftWhole.$f"
                leftEnd = fracEnd
            }
        }
        if (leftStr == null) leftStr = leftWhole.toString()

        val sep = s.getOrNull(leftEnd)
        if (sep != '到' && sep != '至') return null
        val rightStart = leftEnd + 1
        val rightRunEnd = numeralEnd(s, rightStart)
        if (rightRunEnd == rightStart) return null
        val rightWhole = cnCardinalValue(s, rightStart, rightRunEnd) ?: return null
        var rightEnd = rightRunEnd
        var rightStr: String? = null
        if (s.getOrNull(rightEnd) == '点') {
            val fracEnd = digitEnd(s, rightEnd + 1)
            val f = cnDigitString(s, rightEnd + 1, fracEnd)
            if (!f.isNullOrEmpty()) {
                rightStr = "$rightWhole.$f"
                rightEnd = fracEnd
            }
        }
        if (rightStr == null) rightStr = rightWhole.toString()

        val hasMeasure = startsWithAny(s, rightEnd, MEASURES) != null ||
            startsWithAny(s, rightEnd, DECIMAL_UNITS) != null
        val hasDecimal = leftStr.contains('.') || rightStr.contains('.')
        if (!hasMeasure && !hasDecimal && leftWhole < 10L && rightWhole < 10L) return null
        if (rightWhole < leftWhole && !hasDecimal) return null
        return CnNumMatch(rightEnd, "$leftStr$sep$rightStr")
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
            val minStr = if (padded && minute < 10L) "0$minute" else minute.toString()
            if (s.getOrNull(minEnd) == '分' && !s.regionMatches(minEnd, "分钟", 0, 2)) {
                if (minLen == 1 && s[afterPoint] == '十' && !afterTimeOfDay) return null
                // 无时间上下文且非零补位时，「八点五分」按小数评分(8.5分)处理而非时钟
                if (!afterTimeOfDay && !padded && minute < 10L) return null
                return CnNumMatch(minEnd + 1, "${hour}点${minStr}分")
            }
            // 口语省略「分」的时钟（如「下午三点十五开会」「早上八点零五出发」）
            val hasCue = afterTimeOfDay || startsWithAny(s, minEnd, CLOCK_TRAILING_CUES) != null
            if (hasCue && (padded || minute >= 10L) &&
                s.getOrNull(minEnd) != '点' &&
                startsWithAny(s, minEnd, DECIMAL_UNITS) == null
            ) {
                return CnNumMatch(minEnd, "${hour}点$minStr")
            }
            return null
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
        if (endsWithAny(s, start, SCORE_PREFIXES)) return null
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
        val hasVersionPrefix = endsWithAny(s, start, VERSION_DECIMAL_PREFIXES) ||
            (start > 0 && (isAsciiUpper(s[start - 1]) || isAsciiLower(s[start - 1])))
        if (hasVersionPrefix) {
            // 支持版本号与模型小数（版本三点二 -> 3.2、Python三点十二 -> 3.12、二点零点一 -> 2.0.1）
            val sb = StringBuilder()
            sb.append(whole)
            var cur = runEnd
            var parts = 0
            while (s.getOrNull(cur) == '点') {
                val segStart = cur + 1
                val segEnd = numeralEnd(s, segStart)
                if (segEnd == segStart) break
                val partStr = cnDigitString(s, segStart, segEnd)
                    ?: cnCardinalValue(s, segStart, segEnd)?.toString()
                    ?: break
                sb.append('.').append(partStr)
                cur = segEnd
                parts++
            }
            if (parts > 0) return CnNumMatch(cur, sb.toString())
        }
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
        val yaoEnd = digitOrYaoEnd(s, start)
        val effectiveEnd = maxOf(runEnd, yaoEnd)
        val len = effectiveEnd - start
        if (len < 3) return null
        var hasYao = false
        var standardDigits = 0
        val sb = StringBuilder(len)
        for (i in start until effectiveEnd) {
            val ch = s[i]
            if (ch == '两') return null
            val d = cnDigitOrYaoOf(ch) ?: return null
            if (ch == '幺') hasYao = true else standardDigits++
            sb.append(('0'.code + (d % 10).toInt()).toChar())
        }
        if (hasYao && standardDigits < 2) return null
        if (len == 4 && s[start] == s[start + 1] && s[start + 2] == s[start + 3]) return null
        return CnNumMatch(effectiveEnd, sb.toString())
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
                val found = matchCnPercent(text, index, "%")
                if (found != null) {
                    out.append(found.written)
                    index = found.end
                    continue
                }
            }
            if (text.regionMatches(index, "千分之", 0, 3)) {
                val found = matchCnPercent(text, index, "‰")
                if (found != null) {
                    out.append(found.written)
                    index = found.end
                    continue
                }
            }
            if (text[index] == '负' || text.regionMatches(index, "零下", 0, 2)) {
                val found = matchCnNegative(text, index)
                if (found != null) {
                    out.append(found.written)
                    index = found.end
                    continue
                }
            }
            if (text[index] == '幺') {
                val found = matchCnDigitRun(text, index, index)
                if (found != null) {
                    out.append(found.written)
                    index = found.end
                    continue
                }
                out.append(text[index])
                index++
                continue
            }
            if (!isCnNumeral(text[index])) {
                out.append(text[index])
                index++
                continue
            }
            val runEnd = numeralEnd(text, index)
            val found = matchCnFraction(text, index, runEnd)
                ?: matchCnYear(text, index, runEnd)
                ?: matchCnDate(text, index, runEnd)
                ?: matchCnClock(text, index, runEnd)
                ?: matchCnRange(text, index, runEnd)
                ?: matchCnRatio(text, index, runEnd)
                ?: matchCnDiscount(text, index, runEnd)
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
