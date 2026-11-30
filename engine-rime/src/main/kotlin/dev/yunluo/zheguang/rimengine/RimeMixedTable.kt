// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.os.SystemClock
import android.util.Log
import dev.yunluo.zheguang.engine.MixedWordCodes
import java.io.File

/**
 * 中英混输表（英文单词 + 中英混词）的生成与写盘。
 *
 * 从随包 `mixed/` 读词条，按各方案编成 rime 的 stabledb 文本表写进 user 目录；只碰文件、不建会话。
 */
object RimeMixedTable {

    private const val TAG = "ZheGuangRime"

    /** 生成格式版本，改了表的写法就抬它，旧表会按新格式重写。 */
    private const val FORMAT = 3

    /** 随包的词条文件。 */
    private const val ENGLISH_ASSET = "mixed/en.txt"
    private const val MIXED_ASSET = "mixed/cn_en.txt"

    /** 一份表：文件名、收哪类词条、按哪个方案编码。 */
    private class Table(
        val file: String,
        val english: Boolean,
        val scheme: MixedWordCodes.Scheme,
    )

    /**
     * 要写的表。英文码与双拼无关，四个 26 键方案共用一份；混词要按方案编码，各写一份。
     */
    private val TABLES: List<Table> = listOf(
        Table("mixed_en.txt", english = true, MixedWordCodes.Scheme.FULL),
        Table("mixed_en_t9.txt", english = true, MixedWordCodes.Scheme.NINE),
        Table("mixed_pinyin.txt", english = false, MixedWordCodes.Scheme.FULL),
        Table("mixed_flypy.txt", english = false, MixedWordCodes.Scheme.XIAOHE),
        Table("mixed_ziranma.txt", english = false, MixedWordCodes.Scheme.ZIRANMA),
        Table("mixed_microsoft.txt", english = false, MixedWordCodes.Scheme.MICROSOFT),
        Table("mixed_t9.txt", english = false, MixedWordCodes.Scheme.NINE),
    )

    /** 某个方案在 user 目录里会读到的中英混输表文件名（用于页缓存预读）。 */
    internal fun filesFor(schema: String): List<String> = when (schema) {
        "zheguang_pinyin" -> listOf("mixed_en.txt", "mixed_pinyin.txt")
        "zheguang_flypy" -> listOf("mixed_en.txt", "mixed_flypy.txt")
        "zheguang_ziranma" -> listOf("mixed_en.txt", "mixed_ziranma.txt")
        "zheguang_microsoft" -> listOf("mixed_en.txt", "mixed_microsoft.txt")
        "zheguang_t9" -> listOf("mixed_en_t9.txt", "mixed_t9.txt")
        else -> emptyList()
    }

    /**
     * 重写全部混合表，返回是否真的写了盘；签名没变时整批跳过。
     *
     * 随包词条读不到（配置副本不全）时不写，下次建引擎再试。
     */
    fun sync(userDataDir: File, sharedDataDir: File): Boolean {
        val signature = signatureOf()
        if (upToDate(userDataDir, signature)) return false
        val english = readEntries(sharedDataDir, ENGLISH_ASSET)
        val mixed = readEntries(sharedDataDir, MIXED_ASSET)
        if (english.isEmpty() || mixed.isEmpty()) {
            Log.w(TAG, "混合词条缺失（英文 ${english.size} 条、混词 ${mixed.size} 条），跳过写表")
            return false
        }
        val startedAt = SystemClock.elapsedRealtime()
        return runCatching {
            var wrote = false
            for (table in TABLES) {
                val content = table(table, if (table.english) english else mixed)
                wrote = writeFile(userDataDir, table.file, content) || wrote
                runCatching { File(userDataDir, "${table.file}.hash").writeText(signature) }
            }
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            Log.i(TAG, "mixed tables 英文 ${english.size} 条、混词 ${mixed.size} 条 ${if (wrote) "写入" else "无变化"} ${elapsed}ms")
            wrote
        }.getOrElse { error ->
            Log.w(TAG, "生成中英混输表失败", error)
            false
        }
    }

    /** 盘上所有表是不是这个签名写的。 */
    private fun upToDate(userDataDir: File, signature: String): Boolean =
        TABLES.all { table ->
            val file = File(userDataDir, table.file)
            val stamp = File(userDataDir, "${table.file}.hash")
            file.isFile && stamp.isFile &&
                runCatching { stamp.readText() == signature }.getOrDefault(false)
        }

    /** 签名跟着表格式与随包配置版本走。 */
    private fun signatureOf(): String = "$FORMAT:${RimeAssets.VERSION}"

    /** 读随包的一份词条；读不到时返回空表。 */
    private fun readEntries(sharedDataDir: File, asset: String): List<MixedWordCodes.Entry> {
        val file = File(sharedDataDir, asset)
        return runCatching {
            if (asset == ENGLISH_ASSET) {
                MixedWordCodes.parseEnglish(file.readText())
            } else {
                MixedWordCodes.parseMixed(file.readText())
            }
        }.onFailure { Log.w(TAG, "读不到混输词条：$file", it) }
            .getOrDefault(emptyList())
    }

    /** 一份表：整码行加上补全行（英文才有），同一编码的候选按权重从高到低排。 */
    private fun table(table: Table, entries: List<MixedWordCodes.Entry>): String {
        val rows = MixedWordCodes.rows(entries, table.scheme)
        val kept = if (table.english && table.scheme != MixedWordCodes.Scheme.NINE) {
            rows + MixedWordCodes.completionRows(rows)
        } else {
            rows
        }
        val sorted = kept.sortedWith(
            compareBy<MixedWordCodes.Row> { it.code }.thenByDescending { it.weight }.thenBy { it.text },
        )
        return buildString(sorted.size * 16) {
            appendHeader(table.file)
            for (row in sorted) {
                append(row.text).append('\t').append(row.code).append('\t').append(row.weight).append('\n')
            }
        }
    }

    private fun StringBuilder.appendHeader(name: String) {
        append("# Rime table\n")
        append("#@/db_name ").append(name).append('\n')
        append("#@/db_type tabledb\n")
    }

    private fun writeFile(userDataDir: File, name: String, content: String): Boolean {
        val file = File(userDataDir, name)
        if (file.isFile && file.readText() == content) return false
        val temp = File(userDataDir, "$name.tmp")
        temp.writeText(content, Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
        return true
    }
}
