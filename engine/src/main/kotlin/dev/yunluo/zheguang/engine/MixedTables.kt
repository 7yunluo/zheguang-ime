// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 构建和手机端补表共用同一套 stabledb 格式与排序规则。 */
object MixedTables {
    /** 随包的词条文件。 */
    private const val ENGLISH_ASSET = "mixed/en.txt"
    private const val MIXED_ASSET = "mixed/cn_en.txt"

    /** 一份表：文件名、收哪类词条、按哪个方案编码。 */
    class Table(
        val file: String,
        val english: Boolean,
        val scheme: MixedWordCodes.Scheme,
    )

    /**
     * 要写的表。英文码与双拼无关，四个 26 键方案共用一份；混词要按方案编码，各写一份。
     */
    val tables: List<Table> = listOf(
        Table("mixed_en.txt", english = true, MixedWordCodes.Scheme.FULL),
        Table("mixed_en_t9.txt", english = true, MixedWordCodes.Scheme.NINE),
        Table("mixed_pinyin.txt", english = false, MixedWordCodes.Scheme.FULL),
        Table("mixed_flypy.txt", english = false, MixedWordCodes.Scheme.XIAOHE),
        Table("mixed_ziranma.txt", english = false, MixedWordCodes.Scheme.ZIRANMA),
        Table("mixed_microsoft.txt", english = false, MixedWordCodes.Scheme.MICROSOFT),
        Table("mixed_t9.txt", english = false, MixedWordCodes.Scheme.NINE),
    )

    /** 构建时预编译随包词表。 */
    @JvmStatic
    fun main(args: Array<String>) {
        val output = File(args[1])
        output.mkdirs()
        generate(File(args[0]), output, tables)
    }

    fun generate(shared: File, output: File, required: List<Table>) {
        val english by lazy { MixedWordCodes.parseEnglish(File(shared, ENGLISH_ASSET).readText()) }
        val mixed by lazy { MixedWordCodes.parseMixed(File(shared, MIXED_ASSET).readText()) }
        for (table in required) {
            val entries = if (table.english) english else mixed
            check(entries.isNotEmpty()) { "缺少混输词条 ${table.file}" }
            writeTable(output, table, entries)
        }
    }

    /** 一份表：整码行加上补全行（英文才有），同一编码的候选按权重从高到低排。 */
    private fun writeTable(userDataDir: File, table: Table, entries: List<MixedWordCodes.Entry>) {
        val rows = MixedWordCodes.rows(entries, table.scheme).toMutableList()
        if (table.english && table.scheme != MixedWordCodes.Scheme.NINE) {
            rows.addAll(MixedWordCodes.completionRows(rows))
        }
        rows.sortWith(compareBy<MixedWordCodes.Row> { it.code }.thenByDescending { it.weight }.thenBy { it.text })
        val target = File(userDataDir, table.file)
        val temp = File(userDataDir, "${table.file}.tmp")
        try {
            temp.bufferedWriter(bufferSize = 64 * 1024).use { writer ->
                writer.write("# Rime table\n#@/db_name ${table.file}\n#@/db_type tabledb\n")
                for (row in rows) {
                    writer.append(row.text).append('\t').append(row.code).append('\t')
                        .append(row.weight.toString()).append('\n')
                }
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }
}
