// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.PinyinLexicon
import dev.yunluo.zheguang.core.UserWordEntry

/** 一条落到 rime 文本表里的行。 */
data class RimeRow(val word: String, val code: String, val weight: Int)

/** 一个词在四个拼音方案下的码（全拼 + 三个双拼），表里每个码各写一行。 */
fun codesFor(syllables: List<String>): List<String> {
    val codes = LinkedHashSet<String>()
    codes.add(RimeCodes.full(syllables))
    for (scheme in RimeCodes.Scheme.entries) {
        codes.add(RimeCodes.double(syllables, scheme))
    }
    return codes.filter { it.isNotEmpty() }
}

/** 解析好的词条：词面与音节。 */
data class ResolvedWord(val word: String, val syllables: List<String>, val weight: Int)

/** 解析结果：能写表的词条与推不出拼音的条数。 */
data class ResolvedWords(val words: List<ResolvedWord>, val skipped: Int)

/**
 * rime 文本表（`TableDb` / `StableDb`）的生成。
 *
 * 行格式是 `词<TAB>码<TAB>权重`，权重写整数字次，与 Android 侧 `RimePhraseTable` 一致。
 */
object RimeTables {

    /** 一行能装下的最大权重。 */
    private const val MAX_WEIGHT = 9_999_999

    /** 一批词条解析成能写表的形状；拼音缺失时用 `:core` 的拼音表推。 */
    fun resolve(entries: Iterable<UserWordEntry>): ResolvedWords {
        val words = ArrayList<ResolvedWord>()
        var skipped = 0
        for (entry in entries) {
            val word = cleanWord(entry.word)
            val syllables = word?.let { syllablesOf(it, entry.pinyin) }
            if (word == null || syllables == null) {
                skipped++
                continue
            }
            words.add(ResolvedWord(word, syllables, entry.count.coerceIn(1, MAX_WEIGHT)))
        }
        return ResolvedWords(words, skipped)
    }

    /** 自定义短语表（`custom_phrase`）的行：各方案码加首字母简拼。 */
    fun phraseRows(words: List<ResolvedWord>): List<RimeRow> {
        val rows = ArrayList<RimeRow>(words.size * 4)
        for (item in words) {
            // 码必须连写：带 ' 分隔的码在 stabledb 表里匹配不到
            val full = RimeCodes.full(item.syllables)
            for (code in codesFor(item.syllables)) {
                rows.add(RimeRow(item.word, code, item.weight))
            }
            // 简拼不写进表：双拼方案里根本没有简拼，写了会混进候选

        }
        return rows
    }

    /** 用户词表（`user_words` 的 stabledb）的行：各方案的整码。 */
    fun userRows(words: List<ResolvedWord>): List<RimeRow> =
        words.flatMap { item ->
            codesFor(item.syllables).map { code -> RimeRow(item.word, code, item.weight) }
        }

    /**
     * 一份表的全文：表头加按编码排好的行。
     *
     * 表头两行是 `#@` + 键 + **制表符** + 值（用空格会被 rime 的 `TsvReader` 判成 invalid metadata
     * 整行丢掉）；`dbName` 不带 `.txt`，对应 `<用户目录>/<dbName>.txt`。
     */
    fun text(dbName: String, rows: List<RimeRow>): String {
        val sorted = rows.sortedWith(compareBy({ it.code }, { it.word }, { it.weight }))
        return buildString(sorted.size * 16 + 64) {
            append("# Rime table\n")
            append("#@db_name\t").append(dbName).append('\n')
            append("#@db_type\ttabledb\n")
            for (row in sorted) {
                append(row.word).append('\t').append(row.code).append('\t').append(row.weight).append('\n')
            }
        }
    }

    /** 一个词的音节；拼音缺省时查拼音表，推不出来返回 null。 */
    fun syllablesOf(word: String, pinyin: String = ""): List<String>? {
        val text = entry(word, pinyin) ?: return null
        val syllables = RimeCodes.syllables(text.pinyin)
        if (syllables.isEmpty()) return null
        // 带字母的词（中英混输）照原样当编码用，纯中文词要求每个音节都读得出来
        if (text.word.none { it.code < 0x80 } && !RimeCodes.validSyllables(syllables)) return null
        return syllables
    }

    /** 词面规整加拼音补齐。 */
    private fun entry(word: String, pinyin: String): UserWordEntry? {
        val clean = cleanWord(word) ?: return null
        val resolved = pinyin.trim().ifEmpty { PinyinLexicon.pinyin(clean) ?: return null }
        return UserWordEntry(clean, resolved, 1)
    }

    /** 词面去掉制表符与换行并归一成简体，空的返回 null。 */
    fun cleanWord(word: String): String? {
        val clean = word.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
        if (clean.isEmpty()) return null
        return HanVariant.toSimplified(clean).ifEmpty { null }
    }
}
