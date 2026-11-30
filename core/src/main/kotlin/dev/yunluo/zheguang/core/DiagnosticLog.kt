// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * 进程内诊断记录：开关打开时把最近若干行留在内存里，设置页导出日志时一起交出去。
 *
 * 只留内存不落盘，所以每次记一行都没有 IO；崩溃时由设置页的崩溃记录把它抄进文件。
 */
object DiagnosticLog {

    /** 最多留这么多行，超过就丢最早的。 */
    const val CAPACITY = 4000

    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val lock = Any()
    private val lines = ArrayDeque<String>(CAPACITY)

    /** 是否记录，跟设置页的「记录诊断日志」开关走。 */
    @Volatile
    var enabled: Boolean = false

    /** 记一行。关闭时直接返回，调用方负责别把字符串拼出来。 */
    fun note(tag: String, section: String, message: String) {
        if (!enabled) return
        val line = "${LocalTime.now().format(timeFormat)} [$tag] $section $message"
        synchronized(lock) {
            if (lines.size >= CAPACITY) lines.removeFirst()
            lines.addLast(line)
        }
    }

    /** 最近若干行，从早到晚。 */
    fun recent(limit: Int = CAPACITY): List<String> = synchronized(lock) {
        if (limit >= lines.size) lines.toList() else lines.toList().takeLast(limit)
    }

    /** 清空已记录的行。 */
    fun clear() {
        synchronized(lock) { lines.clear() }
    }
}
