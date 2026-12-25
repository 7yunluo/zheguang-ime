// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 智能标点使用的输入语言。 */
enum class PunctLanguage {
    CHINESE,
    ENGLISH,
    JAPANESE,
}

/**
 * 上下文智能标点解析结果。
 *
 * @param text 实际需要上屏的文本（含自动配对时的右半边）
 * @param deleteBefore 上屏前需要先向光标前删除的字符数（如英文逗号收回自动尾空格）
 * @param cursorOffsetFromEnd 上屏后光标从插入文本末尾往回退的字符数（自动配对时为 1）
 * @param skipClosing 仅把光标跳过后面已有的同一个右标点，不再重复插入
 * @param nextQuoteState 本次输入后的引号开合状态
 * @param autoPairedClose 本次自动补出的右半边标点，未配对时为 null
 * @param retractedSpace 是否收回了英文自动尾空格
 * @param keptHalfWidth 是否因数字/URL/版本号/代码上下文而智能保持了半角标点
 * @param rollbackOriginal 若用户紧接退格想撤销智能改写，可回退的原始标点（未改写时为 null）
 */
data class SmartPunctResult(
    val text: String,
    val deleteBefore: Int = 0,
    val cursorOffsetFromEnd: Int = 0,
    val skipClosing: Boolean = false,
    val nextQuoteState: HardwareKeys.QuoteState = HardwareKeys.QuoteState(),
    val autoPairedClose: Char? = null,
    val retractedSpace: Boolean = false,
    val keptHalfWidth: Boolean = false,
    val rollbackOriginal: String? = null,
)

/**
 * 统一软键盘与实体键盘的上下文智能标点引擎。
 *
 * 核心规则：
 * 1. 数字后（`3.14`、`192.168.1.1`、`12:30`、`16:9`、`1,000`）与 ASCII URL/版本号/邮箱/代码记号后
 *    （`https://`、`v1.2`、`foo_bar`、`user@host`、`a/b`），`. , : / -` 智能保持半角；
 * 2. 中文/日文引号按光标前实际未闭合引号个数自动配对开合（`“`/`”`、`‘`/`’`），修复总是出右引号的问题；
 * 3. 中英文与代码模式均支持括号/引号自动补全与跳过右半边；
 * 4. 英文模式下输入 `, . ? ! : ; ) ] }` 时自动收回前一个自动尾空格，避免出现 `"hello ,"`。
 */
object SmartPunctuation {

    /** 英文模式下需要把前面的自动尾空格收回来的标点。 */
    private val RETRACT_SPACE_MARKS: Set<Char> = setOf(',', '.', '?', '!', ':', ';', ')', ']', '}')

    /** 常见 URL 协议前缀（紧接冒号时保持半角 `:`）。 */
    private val URL_SCHEMES: Set<String> = setOf(
        "http", "https", "ftp", "ftps", "ws", "wss", "file", "mailto", "tel", "ssh", "git", "data",
    )

    /** 常见主机/域名起头词（紧接点号时保持半角 `.`）。 */
    private val DOMAIN_HEADS: Set<String> = setOf(
        "www", "m", "api", "cdn", "dev", "docs", "mail", "blog", "app", "git", "github", "localhost",
    )

    /** 全角到对应半角基准字符，用于把软键盘的 `。`、`，`、`：` 纳入统一判断。 */
    private val FULL_TO_ASCII_PROBE: Map<Char, Char> = mapOf(
        '。' to '.',
        '，' to ',',
        '：' to ':',
        '／' to '/',
        '－' to '-',
        '．' to '.',
        '、' to ',',
    )

    /** 数字、URL、版本号、路径、代码记号里应当保持半角的标点。 */
    private val CONTEXT_HALF_WIDTH_CHARS: Set<Char> = setOf('.', ',', ':', '/', '-')

    /**
     * 判断当前标点 [raw] 在光标前上下文 [beforeCursor] 下是否应保持半角。
     *
     * 既兼容 ASCII 标点（`.` `,` `:` `/` `-`），也兼容软键盘在中文模式下直接发出的 `。` `，` `：`。
     */
    fun shouldKeepHalfWidth(raw: Char, beforeCursor: String): Boolean {
        val ascii = FULL_TO_ASCII_PROBE[raw] ?: raw
        if (ascii !in CONTEXT_HALF_WIDTH_CHARS) return false
        if (beforeCursor.isEmpty()) return false
        val last = beforeCursor.last()

        // 1. 紧跟数字：3.14 / 192.168.1.1 / 12:30 / 16:9 / 2026-12-25 / 1,000
        if (last in '0'..'9') {
            // 中文序数/日期句尾（如「第3」后跟句号不是小数）只在用户发中文句号且前面是「第」时保守处理；
            // 一般数字后 . , : / - 一律保持半角。
            if (raw == '。' && beforeCursor.length >= 2 && beforeCursor[beforeCursor.length - 2] == '第') {
                return false
            }
            return true
        }

        // 2. 紧跟 URL/路径斜杠或冒号本身：https://、a/b、::
        if (ascii == '/' && (last == ':' || last == '/')) return true
        if (ascii == ':' && last == ':') return true

        // 提取光标前紧邻的 ASCII 记号（连续可见非空白 ASCII）
        val token = trailingAsciiToken(beforeCursor)
        if (token.isEmpty()) return false

        return when (ascii) {
            '/' -> isAsciiPathOrUrlToken(token)
            '-' -> isAsciiCodeOrFlagToken(token)
            ':' -> isColonHalfWidthToken(token)
            '.' -> isDotHalfWidthToken(token, raw == '.', beforeCursor)
            ',' -> isCommaHalfWidthToken(token, beforeCursor)
            else -> false
        }
    }

    /** 根据光标前文本推断当前未闭合引号状态；光标前没有任何引号时沿用 [fallback]。 */
    fun inferQuoteState(
        beforeCursor: String,
        fallback: HardwareKeys.QuoteState = HardwareKeys.QuoteState(),
    ): HardwareKeys.QuoteState {
        if (beforeCursor.isEmpty()) return fallback
        var doubleOpen = false
        var singleOpen = false
        var sawDouble = false
        var sawSingle = false
        for (ch in beforeCursor) {
            when (ch) {
                '“' -> {
                    doubleOpen = true
                    sawDouble = true
                }
                '”' -> {
                    doubleOpen = false
                    sawDouble = true
                }
                '‘' -> {
                    singleOpen = true
                    sawSingle = true
                }
                '’' -> {
                    singleOpen = false
                    sawSingle = true
                }
            }
        }
        return HardwareKeys.QuoteState(
            double = if (sawDouble) doubleOpen else fallback.double,
            single = if (sawSingle) singleOpen else fallback.single,
        )
    }

    /**
     * 解析一次标点输入，统一处理半角上下文保留、平衡引号、自动配对、跳过右标点与英文空格收回。
     *
     * @param raw 按键或快捷手势送来的原始标点串
     * @param language 当前输入语言
     * @param beforeCursor 光标前的已有文本（建议取最近 64 字符）
     * @param afterCursor 光标后的已有文本（至少 1 字符，用于跳过重复右标点）
     * @param quoteState 上一次记录的引号开合状态
     * @param autoPair 是否启用标点自动配对
     * @param englishAutoPair 英文/代码模式下是否启用括号与对称引号自动配对
     * @param hasAutoTrailingSpace 光标前末尾的空格是否由英文自动补空格产生（或允许收回）
     * @param desktopExtras 是否应用实体键盘中文扩展映射（`\`→`、`、`^`→`……`、`_`→`——`、`$`→`￥`、`` ` ``→`·`）
     */
    fun resolve(
        raw: String,
        language: PunctLanguage,
        beforeCursor: String = "",
        afterCursor: String = "",
        quoteState: HardwareKeys.QuoteState = HardwareKeys.QuoteState(),
        autoPair: Boolean = true,
        englishAutoPair: Boolean = true,
        hasAutoTrailingSpace: Boolean = false,
        desktopExtras: Boolean = false,
    ): SmartPunctResult {
        if (raw.isEmpty()) return SmartPunctResult(text = "", nextQuoteState = quoteState)

        val chineseLike = language != PunctLanguage.ENGLISH
        val japanese = language == PunctLanguage.JAPANESE
        val effectiveQuotes = if (chineseLike) inferQuoteState(beforeCursor, quoteState) else quoteState

        // 1. 英文模式：收回词尾自动空格（"hello " + "," → "hello,"）
        val shouldRetractSpace = !chineseLike &&
            hasAutoTrailingSpace &&
            raw.length == 1 &&
            raw[0] in RETRACT_SPACE_MARKS &&
            beforeCursor.endsWith(' ') &&
            beforeCursor.length >= 2 &&
            !beforeCursor[beforeCursor.length - 2].isWhitespace()
        val effectiveBefore = if (shouldRetractSpace) beforeCursor.dropLast(1) else beforeCursor
        val deleteBefore = if (shouldRetractSpace) 1 else 0

        // 2. 决定转换后的基础标点文本
        var nextQuoteState = effectiveQuotes
        var keptHalfWidth = false
        var rollbackOriginal: String? = null

        val converted: String = if (raw.length == 1) {
            val ch = raw[0]
            when {
                // 中日文下上下文要求保持半角（3.14、12:30、https://、v1.2、foo_bar、user@host、a/b）
                chineseLike && shouldKeepHalfWidth(ch, effectiveBefore) -> {
                    keptHalfWidth = true
                    val half = (FULL_TO_ASCII_PROBE[ch] ?: ch).toString()
                    val full = Punctuation.convert(half, chinese = !japanese, japanese = japanese)
                    if (full != half) rollbackOriginal = full
                    half
                }
                // 中日文下智能平衡双引号
                chineseLike && ch == '"' -> {
                    val out = if (effectiveQuotes.double) "”" else "“"
                    nextQuoteState = effectiveQuotes.copy(double = !effectiveQuotes.double)
                    out
                }
                // 中日文下智能平衡单引号
                chineseLike && ch == '\'' -> {
                    val out = if (effectiveQuotes.single) "’" else "‘"
                    nextQuoteState = effectiveQuotes.copy(single = !effectiveQuotes.single)
                    out
                }
                // 实体键盘中文特有标点（\ ^ _ $ ` { }）
                chineseLike && !japanese && desktopExtras && ch in DESKTOP_CHINESE_EXTRAS -> {
                    DESKTOP_CHINESE_EXTRAS.getValue(ch)
                }
                else -> Punctuation.convert(raw, chinese = language == PunctLanguage.CHINESE, japanese = japanese)
            }
        } else {
            Punctuation.convert(raw, chinese = language == PunctLanguage.CHINESE, japanese = japanese)
        }

        // 3. 自动配对开关：中文默认走 autoPair，英文/代码走 autoPair && englishAutoPair
        val pairingActive = autoPair && (chineseLike || englishAutoPair)
        val includeSymQuotes = !chineseLike && englishAutoPair

        // 4. 光标后紧跟着相同的右标点：跳过而非重复插入
        if (pairingActive &&
            converted.length == 1 &&
            afterCursor.isNotEmpty() &&
            afterCursor[0] == converted[0] &&
            PunctuationPairs.isClosing(converted, includeSymmetricQuotes = includeSymQuotes)
        ) {
            // 对称引号在打开态时不误跳，只在闭合或明确右半边时跳
            val isSym = converted[0] == '"' || converted[0] == '\'' || converted[0] == '`'
            val shouldSkip = if (!isSym) {
                true
            } else {
                PunctuationPairs.closingOf(converted, includeSymmetricQuotes = true, beforeCursor = effectiveBefore) == null
            }
            if (shouldSkip) {
                return SmartPunctResult(
                    text = "",
                    deleteBefore = deleteBefore,
                    skipClosing = true,
                    nextQuoteState = nextQuoteState,
                    retractedSpace = shouldRetractSpace,
                    keptHalfWidth = keptHalfWidth,
                )
            }
        }

        // 5. 自动补全右半边标点，光标居中
        if (pairingActive) {
            val close = PunctuationPairs.closingOf(
                converted,
                includeSymmetricQuotes = includeSymQuotes,
                beforeCursor = effectiveBefore,
            )
            if (close != null) {
                // 若通过自动配对补出了中文双/单引号（“” / ‘’），引号本身已成对闭合
                val pairedQuoteState = when (converted) {
                    "“" -> nextQuoteState.copy(double = false)
                    "‘" -> nextQuoteState.copy(single = false)
                    else -> nextQuoteState
                }
                return SmartPunctResult(
                    text = converted + close,
                    deleteBefore = deleteBefore,
                    cursorOffsetFromEnd = 1,
                    nextQuoteState = pairedQuoteState,
                    autoPairedClose = close,
                    retractedSpace = shouldRetractSpace,
                    keptHalfWidth = keptHalfWidth,
                    rollbackOriginal = rollbackOriginal,
                )
            }
        }

        return SmartPunctResult(
            text = converted,
            deleteBefore = deleteBefore,
            nextQuoteState = nextQuoteState,
            retractedSpace = shouldRetractSpace,
            keptHalfWidth = keptHalfWidth,
            rollbackOriginal = rollbackOriginal,
        )
    }

    /** 退格时检查是否应成对删除光标两侧的空配对标点（如 `（|）`、`“|”`、`(|)`）。 */
    fun shouldDeleteEmptyPair(beforeCursor: String, afterCursor: String): Boolean =
        PunctuationPairs.isEmptyPairAtCursor(beforeCursor, afterCursor)

    private val DESKTOP_CHINESE_EXTRAS: Map<Char, String> = mapOf(
        '\\' to "、",
        '^' to "……",
        '_' to "——",
        '$' to "￥",
        '`' to "·",
        '{' to "｛",
        '}' to "｝",
    )

    private fun trailingAsciiToken(beforeCursor: String): String {
        var start = beforeCursor.length
        while (start > 0) {
            val ch = beforeCursor[start - 1]
            if (ch.code !in 0x21..0x7E) break
            start--
        }
        return beforeCursor.substring(start)
    }

    private fun isColonHalfWidthToken(token: String): Boolean {
        val lower = token.lowercase()
        if (lower in URL_SCHEMES) return true
        // Windows 盘符 C: 或 URL/端口/键值代码记号（localhost: / foo_bar: / http://host:）
        if (token.length == 1 && token[0] in 'A'..'Z') return true
        if (lower == "localhost") return true
        if (token.any { it == '_' || it == '/' || it == '@' || it == '.' || it == ':' }) return true
        return false
    }

    private fun isDotHalfWidthToken(token: String, rawIsAsciiDot: Boolean, beforeCursor: String): Boolean {
        val lower = token.lowercase()
        // 含数字的版本号/编号（v1.2, es6.0, utf8.）
        if (token.any { it in '0'..'9' }) return true
        // 已经处于 URL/邮箱/代码标识符/路径/域名上下文中（foo_bar. / user@host. / a/b. / a.b. / https://x.）
        if (token.any { it == '_' || it == '@' || it == '/' || it == '.' || it == ':' || it == '-' }) return true
        // 常见域名起头词（www. / github. / api. / localhost.）
        if (lower in DOMAIN_HEADS) return true
        // 实体键盘或快捷手势发出的半角 `.`：紧跟纯 ASCII 字母且整句前面没有中文正文（如 `example.com`、`a.b`）
        if (rawIsAsciiDot && token.all { it in 'a'..'z' || it in 'A'..'Z' }) {
            val prefixBeforeToken = beforeCursor.dropLast(token.length).trimEnd()
            val precededByHan = prefixBeforeToken.lastOrNull()?.let(::isHanChar) == true
            if (!precededByHan || token.length == 1) return true
        }
        return false
    }

    private fun isCommaHalfWidthToken(token: String, beforeCursor: String): Boolean {
        // 代码/标识符上下文（foo_bar, / a.b, / user@host,）保持半角
        if (token.any { it == '_' || it == '@' || it == '/' || it == ':' }) return true
        // 纯英文上下文（光标前整句不含汉字，如 `hello,`、`hello world,`）保持半角；
        // 中文句子中嵌入英文词（如「我用了Python，」）保持全角
        if (token.last().let { it in 'a'..'z' || it in 'A'..'Z' }) {
            val hasPrecedingHan = beforeCursor.any(::isHanChar)
            if (!hasPrecedingHan) return true
        }
        return false
    }

    private fun isAsciiPathOrUrlToken(token: String): Boolean {
        // a/b、src/main、https://、v1/v2 等任意 ASCII 字母/数字/路径字符后的 `/` 均保持半角
        return token.last().let { it.isLetterOrDigit() || it in "_.:-~" }
    }

    private fun isAsciiCodeOrFlagToken(token: String): Boolean {
        // foo-bar、--flag、utf-8、a-b 等 ASCII 记号后的 `-` 保持半角
        return token.last().let { it.isLetterOrDigit() || it in "_-./" }
    }

    private fun isHanChar(ch: Char): Boolean =
        ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' || ch in '\uF900'..'\uFAFF'
}
