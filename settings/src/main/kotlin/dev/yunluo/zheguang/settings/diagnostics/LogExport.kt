// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.diagnostics

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dev.yunluo.zheguang.core.DiagnosticLog
import dev.yunluo.zheguang.settings.update.AppUpdater
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 打包结果。 */
internal sealed interface LogExportResult {
    data class Ok(val file: File) : LogExportResult
    data class Failed(val message: String) : LogExportResult
}

/**
 * 导出诊断日志：设备与版本、设置项、崩溃记录、诊断记录与最近 logcat 打成一个 zip。
 *
 * 打包在读 logcat，别在主线程调；导出的包直接交给系统分享。
 */
internal object LogExport {

    /** zip 落在 cacheDir 下的目录名，FileProvider 按它放行。 */
    const val DIR = Diagnostics.DIR

    /** logcat 最多留这么多个字符，超了只留最后这一段。 */
    private const val LOGCAT_MAX_CHARS = 4_000_000

    /** logcat 行首的时间戳，用来算导出日志覆盖的时间范围。 */
    private val STAMP = Regex("""^\d\d-\d\d \d\d:\d\d:\d\d(\.\d+)?""")

    /** 打一个 zip 出来。 */
    fun build(context: Context): LogExportResult {
        val dir = File(context.cacheDir, DIR)
        val prepared = runCatching { dir.mkdirs() || dir.isDirectory }.getOrDefault(false)
        if (!prepared) return LogExportResult.Failed("创建不了导出目录")
        // 上一次导出的包留着没用，顺手清掉
        dir.listFiles { file -> file.name.endsWith(".zip") }?.forEach { runCatching { it.delete() } }
        val name = "zheguang-log-${AppUpdater.installedVersionCode(context)}-${Diagnostics.timestamp()}.zip"
        val target = File(dir, name)
        val logText = logcat()
        return runCatching {
            ZipOutputStream(target.outputStream().buffered()).use { zip ->
                put(zip, "报告.txt", report(context, logText))
                put(zip, "设置.txt", Diagnostics.settings(context))
                put(zip, "诊断记录.txt", DiagnosticLog.recent().ifEmpty { listOf(nothingRecorded()) }.joinToString("\n"))
                put(zip, "logcat.txt", logText)
                put(zip, "部署产物.txt", Diagnostics.listing(File(context.filesDir, "rime/user")))
                runCatching { CrashSnapshot.file(context).readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
                    put(zip, "原生崩溃.txt", it)
                }
                CrashRecorder.files(context).forEach { crash ->
                    put(zip, "崩溃/${crash.name}", runCatching { crash.readText() }.getOrDefault("（读不出来）"))
                }
            }
            LogExportResult.Ok(target)
        }.getOrElse { LogExportResult.Failed(it.message ?: it::class.java.simpleName) }
    }

    /** 把 zip 交给系统分享；分享不出去时返回一句提示，成功返回 null。 */
    fun share(context: Context, file: File): String? {
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return "日志已存到 ${file.absolutePath}，但分享不了"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "晢珖诊断日志")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "导出应用日志")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return runCatching {
            context.startActivity(chooser)
            null
        }.getOrElse { "日志已存到 ${file.absolutePath}，但分享不了" }
    }

    /** 报告正文：环境、崩溃文件清单、诊断记录与 logcat 的覆盖范围。 */
    private fun report(context: Context, logText: String): String = buildString {
        appendLine(Diagnostics.header(context))
        appendLine()
        val crashes = CrashRecorder.files(context)
        appendLine("### 崩溃记录 ${crashes.size} 份（Java 层未捕获异常）")
        if (crashes.isEmpty()) {
            // 原生崩溃（SIGSEGV / SIGABRT）不进这里，系统只在 logcat 里留堆栈
            appendLine("没有捕获到 Java 层崩溃；原生崩溃看下面的快照与 logcat.txt 里的 `Fatal signal`。")
        } else {
            crashes.forEach { appendLine("- ${it.name}") }
        }
        appendLine()
        val lines = DiagnosticLog.recent()
        appendLine("### 诊断记录 ${lines.size} 行${if (lines.isEmpty()) "（这段时间没弹过键盘）" else ""}")
        appendLine()
        val native = runCatching { CrashSnapshot.file(context).readText() }.getOrNull().orEmpty()
        if (native.isNotBlank()) {
            val crashes = native.lineSequence().count { it.contains("Fatal signal") }
            appendLine("### 原生崩溃快照 记录了 $crashes 次（见 原生崩溃.txt，进程启动时抄的 crash 缓冲）")
        }
        appendLine("### logcat ${logRange(logText)}")
        appendLine("搜 `Fatal signal` 找原生崩溃，搜 `ANR in` 找卡死。")
    }

    /** logcat 那一段的行数与覆盖的时间范围。 */
    private fun logRange(text: String): String {
        val stamps = text.lineSequence().mapNotNull { line -> STAMP.find(line)?.value }.toList()
        if (stamps.isEmpty()) return "（空）"
        return "${stamps.size} 行 · ${stamps.first()} → ${stamps.last()}"
    }

    /** 这段时间没记下任何东西时给一句说明，免得像日志丢了。 */
    private fun nothingRecorded(): String =
        "（这段时间没有诊断记录：进程刚起来，或者还没弹过键盘。复现一遍问题再导出，这里就有内容了。）"

    /** 本进程的 logcat；系统只放行本应用自己的条目。 */
    private fun logcat(): String {
        val dump = LogcatDump.read(listOf("-d", "-v", "threadtime"), LOGCAT_MAX_CHARS)
        return buildString {
            appendLine("### logcat（threadtime，main + system + crash）")
            appendLine("# Android 4.1 起应用只能读到自己的日志，别的应用与系统条目不会出现")
            append(dump.ifBlank { "（空的）" })
        }
    }

    /** 往 zip 里塞一个文本文件。 */
    private fun put(zip: ZipOutputStream, entry: String, text: String) {
        zip.putNextEntry(ZipEntry(entry))
        zip.write(text.toByteArray())
        zip.closeEntry()
    }
}
