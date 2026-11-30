// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * Rime 词库文件的生成。
 *
 * 输出 `*.dict.yaml`：YAML 头加正文 `词<TAB>紧凑全拼<TAB>次数`，可以直接给 Rime 系输入法当词库部署。
 */
object RimeDictExport {

    /** 词库名，写进 YAML 头的 name。 */
    const val NAME = "zheguang_user"

    /** 建议的导出文件名。 */
    const val FILE_NAME = "zheguang_user.dict.yaml"

    /** 生成整份词库文本。 */
    fun build(entries: Iterable<UserWordEntry>, name: String = NAME): String = buildString {
        appendLine("# Rime dictionary")
        appendLine("---")
        appendLine("name: $name")
        appendLine("version: \"1.0\"")
        appendLine("sort: by_weight")
        appendLine("columns:")
        appendLine("  - text")
        appendLine("  - code")
        appendLine("  - weight")
        appendLine("...")
        for (entry in UserWords.merge(entries)) {
            // 音节之间不留空格：Rime 的自定义短语表会把空格码按首音节单独命中
            val code = entry.pinyin.replace(" ", "")
            if (code.isEmpty()) continue
            appendLine("${entry.word}\t$code\t${entry.count}")
        }
    }
}
