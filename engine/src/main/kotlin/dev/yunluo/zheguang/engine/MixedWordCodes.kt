// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

/**
 * 中英混输词条的解析与编码换算。
 *
 * 词条来自随包的 `mixed/en.txt` 与 `mixed/cn_en.txt`，解析成 [Entry] 之后按方案编出 rime 表的编码。
 */
object MixedWordCodes {

    /** 编码要用的输入方案。 */
    enum class Scheme { FULL, XIAOHE, ZIRANMA, MICROSOFT, NINE }

    /** 词条里的一块：[pinyin] 为真时是拼音音节，否则是一段拉丁字母。 */
    class Block(val text: String, val pinyin: Boolean)

    /** 一条词条：上屏文本、权重与块序列。 */
    class Entry(val text: String, val weight: Int, val blocks: List<Block>)

    /** 表里的一行：词面、编码、权重，以及是不是纯英文词（补全行只从英文词生成）。 */
    data class Row(val text: String, val code: String, val weight: Int, val english: Boolean)

    /** 混词没有词频来源，统一用这个权重。 */
    const val MIXED_WEIGHT: Int = 100

    /** 九键收英文词的最小编码长度：更短的数字码容易撞上中文音节。 */
    const val NINE_MIN_ENGLISH: Int = 3

    /** 解析 `词<TAB>权重`；拉丁字母块的文本是小写化的编码本身。 */
    fun parseEnglish(text: String): List<Entry> {
        val entries = ArrayList<Entry>()
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val fields = trimmed.split('\t')
            if (fields.size < 2) return@forEach
            val word = fields[0].trim()
            val weight = fields[1].trim().toIntOrNull() ?: return@forEach
            if (word.isEmpty()) return@forEach
            val code = englishCode(word)
            if (code.length < 2) return@forEach
            entries.add(Entry(word, weight, listOf(Block(code, pinyin = false))))
        }
        return entries
    }

    /** 解析 `词<TAB>块 块 …<TAB>块类型[<TAB>权重]`；类型串与块数对不上的行跳过。 */
    fun parseMixed(text: String): List<Entry> {
        val entries = ArrayList<Entry>()
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val fields = trimmed.split('\t')
            if (fields.size < 3) return@forEach
            val word = fields[0].trim()
            val blocks = fields[1].trim().split(' ').filter { it.isNotEmpty() }
            val kinds = fields[2].trim()
            if (word.isEmpty() || blocks.isEmpty() || kinds.length != blocks.size) return@forEach
            val weight = fields.getOrNull(3)?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: MIXED_WEIGHT
            val parsed = blocks.mapIndexed { index, block -> Block(block, kinds[index] == 'p') }
            entries.add(Entry(word, weight, parsed))
        }
        return entries
    }

    /** 一条词条在 [scheme] 下的编码；这个方案收不了它时返回 null。 */
    fun code(entry: Entry, scheme: Scheme): String? = when (scheme) {
        Scheme.FULL -> joinFull(entry)
        Scheme.XIAOHE -> joinDouble(entry, DoublePinyinScheme.XIAOHE)
        Scheme.ZIRANMA -> joinDouble(entry, DoublePinyinScheme.ZIRANMA)
        Scheme.MICROSOFT -> joinDouble(entry, DoublePinyinScheme.MICROSOFT)
        Scheme.NINE -> nineDigits(entry)
    }

    /** 一个方案要写进表的行；这个方案收不了的词条跳过。 */
    fun rows(entries: List<Entry>, scheme: Scheme): List<Row> = entries.mapNotNull { entry ->
        val code = code(entry, scheme) ?: return@mapNotNull null
        val english = entry.blocks.size == 1 && !entry.blocks[0].pinyin
        Row(entry.text, code, entry.weight, english)
    }

    /**
     * 补全行：给每个比整码短的前缀各写一条整码行，只取该前缀下权重最高的 [top] 条。
     *
     * 补全候选在 rime 里按词面字母序出、不看权重，写成前缀的整码行后才会按权重排；
     * 整码行仍由 [rows] 提供，所以打完整词一定还有候选。九键不做补全。
     */
    fun completionRows(
        rows: List<Row>,
        top: Int = MixedCandidates.COMPLETION_LIMIT,
        minKeys: Int = MixedCandidates.COMPLETION_MIN_KEYS,
    ): List<Row> {
        if (top == 0) return emptyList()
        // 先按权重排一次，每个前缀只保存已取数量。后续命中满额的前缀无需留住整桶词。
        val ordered = rows.filter { it.english && it.code.length > minKeys }
            .sortedWith(compareByDescending<Row> { it.weight }.thenBy { it.text })
        val counts = HashMap<String, Int>()
        val result = ArrayList<Row>()
        for (row in ordered) {
            for (length in minKeys until row.code.length) {
                val prefix = row.code.substring(0, length)
                val count = counts[prefix] ?: 0
                if (count >= top) continue
                counts[prefix] = count + 1
                result.add(row.copy(code = prefix))
            }
        }
        return result
    }

    /** 全拼：各块直接连写。 */
    private fun joinFull(entry: Entry): String? = entry.blocks.joinToString("") { it.text.lowercase() }

    /** 双拼：拼音块走双拼编码，拉丁字母块原样留下。 */
    private fun joinDouble(entry: Entry, scheme: DoublePinyinScheme): String? = buildString {
        for (block in entry.blocks) {
            if (block.pinyin) {
                append(DoublePinyin.encodeSyllable(block.text.lowercase(), scheme))
            } else {
                append(block.text.lowercase())
            }
        }
    }

    /** 九键：全拼编码逐字母转数字，英文词要求编码够长。 */
    private fun nineDigits(entry: Entry): String? {
        val full = joinFull(entry) ?: return null
        val english = entry.blocks.size == 1 && !entry.blocks[0].pinyin
        if (english && full.length < NINE_MIN_ENGLISH) return null
        return NineKeySyllables.code(full).ifEmpty { null }
    }

    /**
     * 英文/技术词面的编码：转小写后保留 `a-z`；含 ASCII 字母的词同时保留 `0-9`
     *（如 `k8s` → `k8s`、`GPT-4` → `gpt4`、`5G` → `5g`、`H264` → `h264`、`Node.js` → `nodejs`、`C++` → `cpp`、`C#` → `csharp`）。
     */
    fun englishCode(word: String): String {
        val trimmed = word.trim()
        if (trimmed.equals("c++", ignoreCase = true)) return "cpp"
        if (trimmed.equals("c#", ignoreCase = true)) return "csharp"
        var hasLetter = false
        for (char in trimmed) {
            if (char in 'a'..'z' || char in 'A'..'Z') {
                hasLetter = true
                break
            }
        }
        if (!hasLetter) return ""
        return buildString(trimmed.length) {
            for (char in trimmed) {
                val lower = char.lowercaseChar()
                if (lower in 'a'..'z' || lower in '0'..'9') append(lower)
            }
        }
    }

    /** 是否为含字母与数字的纯拉丁技术词（如 `k8s`、`5G`、`GPT4`、`MP4`、`H264`、`Vue3`）。 */
    fun isAlnumTechToken(word: String): Boolean {
        if (word.isEmpty() || CandidateOrder.hasHan(word)) return false
        var hasLetter = false
        var hasDigit = false
        for (char in word) {
            when {
                char in 'a'..'z' || char in 'A'..'Z' -> hasLetter = true
                char in '0'..'9' -> hasDigit = true
            }
        }
        return hasLetter && hasDigit
    }

    /**
     * 提取驼峰 / 帕斯卡 / 分隔符词的首字母缩写，供 `gh`→`GitHub`、`ts`→`TypeScript`、
     * `rv`→`RecyclerView`、`gubi`→`getUserById` 子序列匹配使用。
     */
    fun camelAcronym(word: String): String {
        if (word.length < 2 || CandidateOrder.hasHan(word)) return ""
        val sb = StringBuilder(8)
        var prevLower = false
        var prevSep = true
        for (i in word.indices) {
            val ch = word[i]
            when {
                ch in 'A'..'Z' -> {
                    val nextLower = i + 1 < word.length && word[i + 1] in 'a'..'z'
                    if (prevSep || prevLower || nextLower) {
                        sb.append(ch.lowercaseChar())
                    }
                    prevLower = false
                    prevSep = false
                }
                ch in 'a'..'z' -> {
                    if (prevSep) sb.append(ch)
                    prevLower = true
                    prevSep = false
                }
                ch in '0'..'9' -> {
                    sb.append(ch)
                    prevLower = false
                    prevSep = false
                }
                else -> {
                    prevLower = false
                    prevSep = true
                }
            }
        }
        return sb.toString()
    }
}
