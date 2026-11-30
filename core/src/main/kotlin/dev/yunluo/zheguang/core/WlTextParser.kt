// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 各家输入法导出的纯文本词库。
 *
 * 一行一条，把行里的汉字串与拼音串配对；认不出合法拼音时按词面用 [PinyinLexicon] 补。
 * 覆盖搜狗拼音 txt（`'ni'hao 你好`）、QQ 拼音（`ni'hao 你好 123`）、百度手机与 Mac
 * （`你好 ni|hao 100`、`百度输入法(bai|du) 2`）、谷歌拼音（`你好 100ni hao`）、
 * 紫光（`你好<TAB>ni'hao<TAB>100`）、新浪与极点（`nihao 你好`）、FIT（`ni'hao,你好`）、
 * 拼音加加（`你ni好hao`）与只有词面的词表。
 */
object WlTextParser {

    /** 单行最多接受的字符数。 */
    private const val MAX_LINE = 400

    /** 判断格式时最多看这么多行。 */
    private const val LOOK_LINES = 256

    /** 判断格式时至少要有这么多行解析成功。 */
    private const val MIN_HITS = 3

    /** 没有拼音时，词面最多这么多字。 */
    private const val MAX_BARE_WORD = 8

    private val HAN = Regex("[一-鿿]+")

    private val LETTERS = Regex("[A-Za-züÜ']+")

    private val NUMBER = Regex("\\d{1,7}")

    /** 汉字与拼音交替的写法（拼音加加）。 */
    private val INTERLEAVED = Regex("^[一-鿿A-Za-züÜ']+$")

    /** 合法音节，字母单音节给英文用。 */
    private val SYLLABLES: Set<String> = Syllables.ALL.toHashSet() + ('a'..'z').map { it.toString() }

    /** 行列表是否像这类词库。 */
    fun looksLike(lines: List<String>): Boolean {
        val sample = lines.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(LOOK_LINES).toList()
        if (sample.isEmpty()) return false
        val need = minOf(MIN_HITS, sample.size)
        val parsed = sample.filter { parseLine(it) != null }
        if (parsed.size < need || parsed.size * 2 < sample.size) return false
        // 带拼音或次数的行占多数时直接认
        if (parsed.count { hasCode(it) } * 2 >= parsed.size) return true
        // 否则只当纯词表：每行都得是一个短词，长句与带标点的行不算
        return parsed.size == sample.size && parsed.all { isShortWord(it) }
    }

    /** 行里除汉字外还有字母或数字。 */
    private fun hasCode(line: String): Boolean =
        line.any { it in 'a'..'z' || it in 'A'..'Z' || it.isDigit() }

    /** 整行就是一个不超过八字的词。 */
    private fun isShortWord(line: String): Boolean =
        line.length <= MAX_BARE_WORD && line.all { it in '一'..'鿿' }

    /** 解析整份文本；认不出任何一条时返回空表。 */
    fun parse(lines: List<String>): List<UserWordEntry> =
        lines.mapNotNull { parseLine(it) }

    /** 解析一行；不是词条行时返回 null。 */
    fun parseLine(raw: String): UserWordEntry? {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("---")) return null
        if (line.length > MAX_LINE) return null
        if (line.contains(':') && !line.contains('\t')) return null

        val runs = HAN.findAll(line).map { it.value }.toList()
        if (runs.isEmpty()) return null
        val word = when {
            runs.size > 1 && runs.all { it.length == 1 } && INTERLEAVED.matches(line) -> runs.joinToString("")
            else -> runs.maxByOrNull { it.length } ?: return null
        }
        if (word.isEmpty()) return null

        val rest = line.replace(word, " ")
        val count = NUMBER.findAll(rest)
            .mapNotNull { it.value.toIntOrNull() }
            .firstOrNull { it in 1..UserWords.MAX_COUNT } ?: 1
        val syllables = LETTERS.findAll(rest)
            .flatMap { it.value.lowercase().split('\'', '|').asSequence() }
            .filter { it.isNotEmpty() }
            .toList()

        val pinyin = when {
            syllables.size == word.length && syllables.all { it in SYLLABLES } ->
                syllables.joinToString(" ")
            // 没有可用拼音时按词面反查，只认短词，免得把整行文字当词条
            word.length <= MAX_BARE_WORD -> PinyinLexicon.pinyin(word)
            else -> null
        } ?: return null
        return UserWordEntry(word, pinyin, count)
    }
}
