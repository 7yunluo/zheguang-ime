// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * Rime 用户词典（userdb）导出文本的生成。
 *
 * 输出 `*.userdb.txt`：`# Rime user dictionary` 头加正文 `编码<TAB>词<TAB>c=次数 d=权重 t=时间`，
 * 与 [RimeUserDb] 读的备份文本同一种格式，能导回本 App，也是 Rime 桌面端用户词典管理的备份格式。
 */
object RimeUserDbExport {

    /** 建议的导出文件名。 */
    const val FILE_NAME = "zheguang_user.userdb.txt"

    /** 生成整份导出文本。 */
    fun build(
        entries: Iterable<UserWordEntry>,
        dbName: String = "${RimeDictExport.NAME}.userdb",
        timestampSeconds: Long = System.currentTimeMillis() / 1000,
    ): String = buildString {
        appendLine("# Rime user dictionary")
        appendLine("#@/db_name $dbName")
        appendLine("#@/db_type userdb")
        appendLine("#@/tick 1")
        for (entry in UserWords.merge(entries)) {
            // 编码不留空格：音节之间带空格的码在 Rime 里会被首音节单独命中
            val code = entry.pinyin.replace(" ", "")
            if (code.isEmpty()) continue
            appendLine("$code\t${entry.word}\tc=${entry.count} d=1.0 t=$timestampSeconds")
        }
    }
}
