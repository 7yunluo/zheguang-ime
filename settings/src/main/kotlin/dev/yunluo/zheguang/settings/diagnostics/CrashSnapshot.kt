// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.diagnostics

import android.content.Context
import java.io.File

/**
 * 原生崩溃的落盘快照：进程一起来先把上几次的 crash 缓冲存一份。
 *
 * 原生崩溃（SIGSEGV / SIGABRT）走不到未捕获异常处理器，只在 logcat 的 crash 缓冲里留堆栈，
 * 而那个缓冲会翻页。这里每次启动抄一份，用户晚几天导出也还看得到。
 */
internal object CrashSnapshot {

    /** 快照文件名，落在 filesDir/diagnostics 下。 */
    const val FILE = "logcat-crash.txt"

    /** 快照最多留这么多字符，crash 缓冲本来就不大。 */
    private const val MAX_CHARS = 512_000

    /** 抄一份 crash 缓冲；内容没变就不重写。 */
    fun capture(context: Context) {
        val text = LogcatDump.read(listOf("-d", "-b", "crash", "-v", "threadtime"), MAX_CHARS)
        if (text.isBlank()) return
        val file = file(context)
        runCatching {
            file.parentFile?.mkdirs()
            if (file.isFile && file.readText() == text) return
            file.writeText(text)
        }
    }

    /** 已经存下的快照，没有就是 null。 */
    fun file(context: Context): File = File(File(context.filesDir, Diagnostics.DIR), FILE)
}
