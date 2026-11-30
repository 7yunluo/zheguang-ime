// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 识屏翻译的筛选、分批打包与 SSE 流式解析工具。
 *
 * 当前版本聚焦中 / 日 / 英 / 数字 / 常用符号的屏幕识别与翻译。
 */
object ScreenTranslateFilter {

    val SUPPORTED_TARGETS: List<TranslateLanguage> = listOf(
        TranslateLanguage.ZH,
        TranslateLanguage.EN,
        TranslateLanguage.JA,
    )

    fun sanitizeTarget(target: TranslateLanguage): TranslateLanguage =
        if (target in SUPPORTED_TARGETS) target else TranslateLanguage.ZH

    /**
     * 判断识别出的段落块是否需要送去翻译：
     * - 纯数字/时间/符号/网址/路径/邮箱等直接跳过（保留原画面）；
     * - 已经属于目标语言的文本块直接跳过（如目标中文时保留中文 UI 控件）。
     */
    fun needsTranslation(text: String, target: TranslateLanguage): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false

        val counts = countScripts(trimmed)
        if (counts.han == 0 && counts.kana == 0 && counts.latin == 0) return false
        // URL / 邮箱 / 路径 / 纯 ASCII 标识符跳过；含中日汉字或假名时不走英文标识符过滤，避免把带 `_` 的 OCR 文本漏翻
        if (counts.han == 0 && counts.kana == 0) {
            if (TranslateHelper.shouldSkipTranslation(trimmed)) return false
            if (!hasTranslatableWord(trimmed)) return false
        }

        return when (sanitizeTarget(target)) {
            TranslateLanguage.ZH -> {
                if (counts.kana > 0) return true
                if (counts.latin == 0) return false
                if (counts.han == 0) return true
                // 中英混排时，英文占主导才整块译过去（如 "Click 确认 to continue"），纯中文夹英文缩写如 "打开 Wi-Fi 设置" 保留
                counts.latin > counts.han * 2
            }

            TranslateLanguage.EN -> counts.han > 0 || counts.kana > 0

            TranslateLanguage.JA -> {
                if (counts.kana > 0) {
                    counts.latin > (counts.han + counts.kana) * 2
                } else {
                    counts.han > 0 || counts.latin > 0
                }
            }

            else -> true
        }
    }

    internal data class ScriptCounts(val han: Int, val kana: Int, val latin: Int)

    private val WORD_TOKEN = Regex("[A-Za-z\\u00C0-\\u024F]{2,}")
    private val SHORT_Y_WORDS = setOf("why", "try", "sky", "fly", "cry", "dry", "shy", "gym", "spy", "fry", "pry", "sly", "ply", "wry", "my", "by")

    private fun isPlausibleEnglishWord(word: String): Boolean =
        word.any { ch ->
            val low = ch.lowercaseChar()
            low == 'a' || low == 'e' || low == 'i' || low == 'o' || low == 'u' || ch.code > 0x7F
        } || word.lowercase() in SHORT_Y_WORDS

    /** 纯拉丁/符号串是否包含真正可译的英文单词（排除 `CT/51-a21` 编号、`© BRAND` 版权标及漫画拟声词误检如 `Lyw!`、`kcw`）。 */
    internal fun hasTranslatableWord(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.startsWith("©") || trimmed.startsWith("®") || trimmed.startsWith("™")) {
            val hasLower = trimmed.any { it in 'a'..'z' }
            if (!hasLower) return false
        }
        val words = WORD_TOKEN.findAll(trimmed).map { it.value }.toList()
        if (words.isEmpty()) return false
        // 至少包含一个 >= 3 字母的像样英文词（或两词以上且非纯编码短串），且不能全被数字/斜杠紧贴
        val hasLongWord = words.any { it.length >= 3 && isPlausibleEnglishWord(it) }
        if (!hasLongWord && words.size < 2) return false
        // 像 `CT/51-a21'CT/51-s83'` 所有字母段都 <= 2 字符且含大量 `/` `-` 数字，直接视为编号跳过
        val hasRealWord = words.any { w ->
            w.length >= 3 && isPlausibleEnglishWord(w) && (w.any { it in 'a'..'z' } || words.size >= 2)
        }
        return hasRealWord || (words.count { it.length >= 2 && isPlausibleEnglishWord(it) } >= 2 && !trimmed.contains('/'))
    }

    /**
     * 整页批量识屏过滤：在单块语言判断的基础上，结合整页正文基准字号过滤日漫大字拟声词（SFX）与残缺单假名碎片。
     * 手动框选单区时不走此批量规则，保留用户主动指定任意拟声词翻译的权利。
     */
    fun filterBatch(blocks: List<OcrBlock>, target: TranslateLanguage): List<Boolean> {
        if (blocks.isEmpty()) return emptyList()
        val baseFlags = blocks.map { needsTranslation(it.text, target) }
        val bodyBaseline = computeBodyBaseline(blocks)
        return BooleanArray(blocks.size) { i ->
            baseFlags[i] && !isComicSfxOrNoise(blocks[i], bodyBaseline)
        }.toList()
    }

    private fun computeBodyBaseline(blocks: List<OcrBlock>): Float? {
        val samples = ArrayList<Float>(blocks.size)
        for (b in blocks) {
            if (b.avgLineHeight <= 0f) continue
            val c = countScripts(b.text)
            if (c.han >= 2 || c.han + c.kana >= 5 || c.latin >= 10) {
                samples += b.avgLineHeight
            }
        }
        if (samples.isEmpty()) return null
        samples.sort()
        return samples[(samples.size * 40) / 100]
    }

    private fun isComicSfxOrNoise(block: OcrBlock, bodyBaseline: Float?): Boolean {
        val text = block.text.trim()
        val counts = countScripts(text)
        if (counts.han > 0 || counts.latin > 0 || counts.kana == 0) return false

        val kana = StringBuilder(text.length)
        var hiraganaCount = 0
        var katakanaCount = 0
        var hasExclaimOrQuestion = false
        for (ch in text) {
            when (ch) {
                '！', '!', '？', '?' -> hasExclaimOrQuestion = true
                in '\u3041'..'\u3096' -> {
                    kana.append(ch)
                    hiraganaCount++
                }
                in '\u30A1'..'\u30FA' -> {
                    kana.append(ch)
                    katakanaCount++
                }
            }
        }
        val pureKana = kana.toString()
        // 1. 单个无标点残片假名（如画面顶端截断的 "そ"）
        if (pureKana.length <= 1 && !hasExclaimOrQuestion) return true

        // 2. 相对整页正文明显放大的纯假名拟声词（如 "あむ...", "ちゅ..", "れろ", "ぷは..", "うわあ", "おち"）
        if (bodyBaseline != null && pureKana.length <= 6 && block.avgLineHeight >= bodyBaseline * 1.48f) {
            return true
        }

        val hasQuestion = '?' in text || '？' in text
        if (hasQuestion) return false

        // 3. 纯片假名且以促音 "ッ" 结尾的 SFX（如 "ドキッ", "ビクッ", "ザワッ", "ニコッ"）
        if (hiraganaCount == 0 && katakanaCount >= 3 && pureKana.endsWith('ッ')) {
            return true
        }

        // 4. 叠词/重复音效词（如 "ゴゴゴ", "ドキドキ", "ザワザワ"；平假名叠词仅在偏大字号下跳过，避开 "いろいろ" 等正常副词）
        if (pureKana.length >= 2) {
            val allSame = pureKana.all { it == pureKana[0] }
            if (allSame && (hiraganaCount == 0 || (bodyBaseline != null && block.avgLineHeight >= bodyBaseline * 1.15f))) {
                return true
            }
            if (pureKana.length in 4..8 && pureKana.length % 2 == 0) {
                val half = pureKana.length / 2
                if (pureKana.substring(0, half) == pureKana.substring(half)) {
                    if (hiraganaCount == 0 || (bodyBaseline != null && block.avgLineHeight >= bodyBaseline * 1.15f)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    internal fun countScripts(text: String): ScriptCounts {
        var hanCount = 0
        var kanaCount = 0
        var latinCount = 0
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            i += Character.charCount(cp)
            when {
                cp in 0x3040..0x30FF || cp in 0xFF66..0xFF9F -> kanaCount++
                cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x20000..0x2EBFF -> hanCount++
                cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code ||
                    cp in 0x00C0..0x024F -> latinCount++
            }
        }
        return ScriptCounts(hanCount, kanaCount, latinCount)
    }
}

/** 识屏批量翻译条目，[id] 对应画面上的文本块索引。 */
data class ScreenTranslateItem(
    val id: Int,
    val text: String,
)

/**
 * 识屏批量编码与增量行解析：
 * 用 `[0] 原文` 的行标记格式发给大模型，SSE 流式每吐完一行就能立刻把对应块的译文贴回屏幕。
 */
object ScreenTranslateCodec {

    const val DEFAULT_MAX_CHARS_PER_BATCH = 1200
    const val DEFAULT_MAX_ITEMS_PER_BATCH = 10

    val SYSTEM_PROMPT: String = listOf(
        "You are a precise screen OCR translator. The user gives multiple text blocks extracted from one screenshot, one per line prefixed with `[id] `.",
        "Rules:",
        "1. Keep every `[id] ` prefix strictly intact, one output line per input line. Never merge, split, drop, or reorder any `[id]`.",
        "2. Output ONLY `[id] <translated text>` lines. No explanations, markdown lists, code fences, or <think> tags.",
        "3. Preserve internal `\\n` line break markers where appropriate.",
        "4. ALWAYS translate every block completely into the requested target language. OCR snippets (especially vertical comics/manga) may contain minor recognition noise or stray punctuation/digits — infer the intended meaning and translate it naturally. NEVER copy or echo source-language text verbatim.",
    ).joinToString("\n")

    private fun targetDescriptor(target: TranslateLanguage): String = when (ScreenTranslateFilter.sanitizeTarget(target)) {
        TranslateLanguage.ZH -> "Simplified Chinese (简体中文)"
        TranslateLanguage.EN -> "English"
        TranslateLanguage.JA -> "natural Japanese using hiragana, katakana, and standard Japanese kanji (日本語)"
        else -> target.label
    }

    fun buildUserPrompt(
        items: List<ScreenTranslateItem>,
        target: TranslateLanguage,
        retryHint: String = "",
    ): String {
        val sanitized = ScreenTranslateFilter.sanitizeTarget(target)
        val desc = targetDescriptor(sanitized)
        val body = encodeItems(items)
        val totalCounts = items.fold(ScreenTranslateFilter.ScriptCounts(0, 0, 0)) { acc, item ->
            val c = ScreenTranslateFilter.countScripts(item.text)
            ScreenTranslateFilter.ScriptCounts(acc.han + c.han, acc.kana + c.kana, acc.latin + c.latin)
        }
        val sourceHint = when {
            sanitized == TranslateLanguage.ZH && totalCounts.kana > 0 ->
                "The input includes Japanese text (日本語). Do NOT leave hiragana or katakana; translate every line completely into idiomatic Simplified Chinese (简体中文)."
            sanitized == TranslateLanguage.ZH ->
                "Translate every non-Chinese line completely into idiomatic Simplified Chinese (简体中文)."
            sanitized == TranslateLanguage.JA ->
                "Translate into natural Japanese (日本語に翻訳し、中国語・簡体字・繁体字のまま残さず、必ずひらがな・カタカナを使って自然に翻訳すること)."
            sanitized == TranslateLanguage.EN ->
                "Translate completely into natural English without leaving Chinese or Japanese characters."
            else -> ""
        }
        val retryPart = if (retryHint.isNotBlank()) " CRITICAL RETRY: $retryHint" else ""
        return "Translate every numbered `[id]` line below into $desc. $sourceHint$retryPart Keep `[id] ` prefixes unchanged:\n$body"
    }

    fun encodeItems(items: List<ScreenTranslateItem>): String =
        items.joinToString("\n") { item ->
            val singleLine = item.text
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace("\n", "\\n")
            "[${item.id}] $singleLine"
        }

    fun chunkItems(
        items: List<ScreenTranslateItem>,
        maxCharsPerBatch: Int = DEFAULT_MAX_CHARS_PER_BATCH,
        maxItemsPerBatch: Int = DEFAULT_MAX_ITEMS_PER_BATCH,
    ): List<List<ScreenTranslateItem>> {
        if (items.isEmpty()) return emptyList()
        val batches = ArrayList<List<ScreenTranslateItem>>()
        var current = ArrayList<ScreenTranslateItem>()
        var currentChars = 0

        for (item in items) {
            val itemCost = item.text.length + 12
            if (current.isNotEmpty() &&
                (current.size >= maxItemsPerBatch || currentChars + itemCost > maxCharsPerBatch)
            ) {
                batches += current
                current = ArrayList()
                currentChars = 0
            }
            current += item
            currentChars += itemCost
        }
        if (current.isNotEmpty()) batches += current
        return batches
    }

    // 容错匹配模型偶发输出的 `- [3] ` / `**[3]** ` / `[3]: ` 格式
    private val LINE_PATTERN = Regex("^(?:[-*•]\\s+|\\*{1,2})?\\[\\s*(\\d+)\\s*\\](?:\\*{1,2})?(?:\\s*[:：])?\\s*(.*)$")

    fun parseLine(rawLine: String): Pair<Int, String>? {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) return null
        val match = LINE_PATTERN.matchEntire(trimmed) ?: return null
        val id = match.groupValues[1].toIntOrNull() ?: return null
        val text = match.groupValues[2]
            .replace("\\n", "\n")
            .trim()
        return id to text
    }

    fun parseAll(rawOutput: String): Map<Int, String> {
        val cleaned = TranslateHelper.stripReasoning(rawOutput)
        val out = LinkedHashMap<Int, String>()
        var activeId: Int? = null
        val activeBuf = StringBuilder()

        fun flushActive() {
            val id = activeId ?: return
            val text = activeBuf.toString().trim()
            if (text.isNotEmpty()) out[id] = text
            activeId = null
            activeBuf.setLength(0)
        }

        for (line in cleaned.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed == "```") continue
            val parsed = parseLine(trimmed)
            if (parsed != null) {
                flushActive()
                activeId = parsed.first
                activeBuf.append(parsed.second)
            } else if (activeId != null) {
                val cont = trimmed.replace("\\n", "\n")
                if (activeBuf.isNotEmpty()) activeBuf.append('\n')
                activeBuf.append(cont)
            }
        }
        flushActive()
        return out
    }

    /**
     * 校验批处理返回的译文是否真正译成了目标语种：
     * 用于拦截「原样回显外语」或「译成英文后仍残留中/日文汉字假名」的漏翻情况。
     */
    fun needsLanguageRetry(
        source: String,
        translated: String,
        target: TranslateLanguage,
    ): Boolean {
        val src = source.trim()
        val dst = translated.trim()
        if (dst.isEmpty()) return true
        val srcCounts = ScreenTranslateFilter.countScripts(src)
        val dstCounts = ScreenTranslateFilter.countScripts(dst)
        val sanitized = ScreenTranslateFilter.sanitizeTarget(target)

        return when (sanitized) {
            TranslateLanguage.EN -> {
                if (dstCounts.han > 0 || dstCounts.kana > 0) return true
                dstCounts.latin == 0 && (srcCounts.han + srcCounts.kana) >= 2
            }

            TranslateLanguage.ZH -> {
                if (dstCounts.kana > 0) return true
                if (srcCounts.kana > 0 && dst == src) return true
                srcCounts.han == 0 && srcCounts.latin >= 4 &&
                    ScreenTranslateFilter.hasTranslatableWord(src) && dstCounts.han == 0
            }

            TranslateLanguage.JA -> {
                if (dst == src && srcCounts.kana == 0) return true
                // 仅包含中文独用简/繁体字时说明仍残留未翻译的中文或错转成繁体中文
                if (srcCounts.han >= 2 && containsNonJapaneseChineseChar(dst)) return true
                // 较长中文/英文整句译成日文几乎必然带助词或活用假名；允许「画面共有中」「未分類」等短名词术语纯汉字通过
                val longSrc = srcCounts.han >= 7 || srcCounts.latin >= 6
                if (longSrc && srcCounts.kana == 0 && dstCounts.kana == 0) return true
                false
            }

            else -> false
        }
    }

    // 仅现代中文常用、而现代日语常用汉字表不使用的典型简/繁体字（绝不能放入「機・話・時・難・認・問・説・開・関・進・過・様・現・種・網・誰・個・電・熱」等日语常用汉字）
    private const val NON_JA_CHINESE_CHARS =
        "这们个吗呢为对给让还过进时开关听觉话请问谢认识该错难种样现经应虽热电脑网页码么谁" +
            "這們嗎讓經對覺關聽體學國會實點戰單與專區應腦廣號寫麼誰"

    private fun containsNonJapaneseChineseChar(text: String): Boolean {
        for (ch in text) {
            if (NON_JA_CHINESE_CHARS.indexOf(ch) >= 0) return true
        }
        return false
    }
}

/**
 * SSE 增量解析器：每次传入当前累积的完整输出文本，只返回**新完成**的 `[id] 译文`。
 * 只要出现下一行换行，就说明上一行已经完整吐出，可立即刷新屏幕上的对应文本块。
 */
class ScreenTranslateStreamParser {

    private var committedLineCount = 0
    private val emitted = HashMap<Int, String>()

    fun feedPartial(fullAccumulatedText: String): Map<Int, String> {
        val stripped = TranslateHelper.stripReasoning(fullAccumulatedText)
        val lines = stripped.split('\n')
        // 最后一行可能还在流式吐字中，只处理已换行收尾的 lines[0 until lines.size - 1]
        val completeLimit = (lines.size - 1).coerceAtLeast(0)
        if (completeLimit <= committedLineCount) return emptyMap()

        val newlyCompleted = LinkedHashMap<Int, String>()
        for (i in committedLineCount until completeLimit) {
            val parsed = ScreenTranslateCodec.parseLine(lines[i]) ?: continue
            if (parsed.second.isNotEmpty() && emitted[parsed.first] != parsed.second) {
                emitted[parsed.first] = parsed.second
                newlyCompleted[parsed.first] = parsed.second
            }
        }
        committedLineCount = completeLimit
        return newlyCompleted
    }

    fun finish(finalFullText: String): Map<Int, String> {
        val all = ScreenTranslateCodec.parseAll(finalFullText)
        val missingOrUpdated = LinkedHashMap<Int, String>()
        for ((id, text) in all) {
            if (emitted[id] != text) {
                emitted[id] = text
                missingOrUpdated[id] = text
            }
        }
        return missingOrUpdated
    }
}
