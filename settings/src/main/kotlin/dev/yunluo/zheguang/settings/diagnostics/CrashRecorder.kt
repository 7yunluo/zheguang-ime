// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.diagnostics

import android.content.Context
import android.os.Build
import android.os.Process
import dev.yunluo.zheguang.core.DiagnosticLog
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * 未捕获异常的落盘记录：崩溃当场把堆栈与最近的诊断记录写进 filesDir/diagnostics。
 *
 * 用户崩完再回来导出日志就还拿得到，不用连着 adb。
 */
internal object CrashRecorder {

    /** 最多留这么多份，旧的先删。 */
    private const val KEEP = 20

    /** 崩溃时附上最近这么多行诊断记录。 */
    private const val RECENT_LINES = 400

    /** 装在 Application 里，之前装过的处理链接着往下传。 */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            record(app, thread, error)
            previous?.uncaughtException(thread, error) ?: run {
                // 没有前一个处理者就自己结束进程，别带着坏状态接着跑
                Process.killProcess(Process.myPid())
                System.exit(10)
            }
        }
    }

    /** 已经记下的崩溃文件，从旧到新。 */
    fun files(context: Context): List<File> =
        File(context.filesDir, Diagnostics.DIR)
            .listFiles { file -> file.isFile && file.name.startsWith("crash-") }
            ?.sortedBy { it.name }
            .orEmpty()

    /** 写一份崩溃记录；写失败就什么都不做，不能把原来的异常盖掉。 */
    private fun record(context: Context, thread: Thread, error: Throwable) {
        runCatching {
            val file = Diagnostics.crashFile(context)
            file.parentFile?.mkdirs()
            val stack = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
            val recent = DiagnosticLog.recent(RECENT_LINES)
            file.writeText(
                buildString {
                    appendLine("时间 ${Diagnostics.readableTime()}")
                    appendLine("线程 ${thread.name}")
                    appendLine("进程 pid=${Process.myPid()} · Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
                    appendLine("设备 ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine()
                    appendLine("### 堆栈")
                    appendLine(stack)
                    appendLine("### 最近的诊断记录（${recent.size} 行）")
                    recent.forEach(::appendLine)
                },
            )
            trim(context)
        }
    }

    /** 只留最近的几份崩溃记录。 */
    private fun trim(context: Context) {
        val all = files(context)
        if (all.size <= KEEP) return
        all.dropLast(KEEP).forEach { runCatching { it.delete() } }
    }
}
