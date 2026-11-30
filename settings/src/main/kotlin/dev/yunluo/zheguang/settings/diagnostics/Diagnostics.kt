// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import dev.yunluo.zheguang.core.BuildFlavor
import dev.yunluo.zheguang.core.DiagnosticLog
import dev.yunluo.zheguang.settings.ImeSetup
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.settings.update.AppUpdater
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 诊断报告的几段文字：设备与版本、目录占用、设置项。 */
object Diagnostics {

    /** 崩溃记录与导出压缩包所在的目录名，分别在 filesDir 与 cacheDir 下。 */
    const val DIR = "diagnostics"

    /** 输入法自己的 prefs 名；另一份按折叠形态存键距等值。 */
    private const val SETTINGS_PREFS = "zheguang_settings"
    private const val POSTURE_PREFS = "zheguang_posture"

    /** 键里带这些词的只留键名不给值：口令类。 */
    private val SECRET_KEY_HINTS = listOf("password", "secret", "token", "credential", "auth", "salt")

    /** 键名以这些结尾的只留键名不给值：账号、地址与路径。 */
    private val PRIVATE_KEY_SUFFIXES = listOf("_user", "_url", "_path", "_target")

    /** 键里带这些词的只留键名不给值：服务器配置。 */
    private val PRIVATE_KEY_HINTS = listOf("server", "webdav")

    /** 值超过这么长就截断，免得一份词库设置把报告撑爆。 */
    private const val VALUE_MAX_CHARS = 400

    /** 构建版诊断日志开关的 pref 键：默认关闭，需要导出日志时再打开。 */
    private const val KEY_DIAGNOSTIC_LOG_ENABLED = "diagnostic_log_enabled"

    /**
     * 装上诊断记录与崩溃记录，进程起来调一次。
     *
     * 只有构建版记录：正式版一行都不记，也不装崩溃处理链，还顺手把构建版留下的痕迹删干净。
     */
    fun install(context: Context) {
        if (!isDevBuild(context)) {
            DiagnosticLog.enabled = false
            // 从构建版换成正式版时，上一个包留下的崩溃快照与导出包不该继续躺在盘里
            runCatching { File(context.filesDir, DIR).deleteRecursively() }
            runCatching { File(context.cacheDir, DIR).deleteRecursively() }
            return
        }
        DiagnosticLog.enabled = isLogEnabled(context)
        CrashRecorder.install(context)
        // 原生崩溃不进未捕获异常处理链，起来先把上几次的 crash 缓冲抄一份到 filesDir
        val app = context.applicationContext
        Thread({ CrashSnapshot.capture(app) }, "zg-crash-snapshot").apply { isDaemon = true }.start()
    }

    /** 构建版是否开启了诊断日志记录；正式版永远为 false。 */
    fun isLogEnabled(context: Context): Boolean {
        if (!isDevBuild(context)) return false
        return context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DIAGNOSTIC_LOG_ENABLED, false)
    }

    /** 开关构建版诊断日志记录，并立即同步内存开关。 */
    fun setLogEnabled(context: Context, enabled: Boolean) {
        if (!isDevBuild(context)) return
        context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DIAGNOSTIC_LOG_ENABLED, enabled)
            .apply()
        DiagnosticLog.enabled = enabled
        if (!enabled) DiagnosticLog.clear()
    }

    /** 是不是构建版：本机调试包，或者版本名带 `-dev.` 的构建版。 */
    fun isDevBuild(context: Context): Boolean =
        BuildFlavor.isDev(isDebuggable(context), AppUpdater.installedVersionName(context))

    /** 文件名用的时间戳。 */
    internal fun timestamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    /** 给人看的时间戳。 */
    internal fun readableTime(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    /** 设备、系统、内存与安装状态。 */
    internal fun environment(context: Context): String = buildString {
        appendLine("时间 ${readableTime()}")
        appendLine("版本 ${AppUpdater.installedVersionName(context)} (${AppUpdater.installedVersionCode(context)}) · 通道 ${AppUpdater.channel(context).label}")
        appendLine("包名 ${context.packageName}")
        appendLine("构建 调试=${isDebuggable(context)}")
        appendLine("设备 ${Build.MANUFACTURER} ${Build.BRAND} ${Build.MODEL}（${Build.DEVICE} / ${Build.PRODUCT} / ${Build.HARDWARE}）")
        appendLine("系统 Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）· 补丁 ${Build.VERSION.SECURITY_PATCH} · ${Build.DISPLAY}")
        appendLine("ABI ${Build.SUPPORTED_ABIS.joinToString(" ")}")
        appendLine("进程 pid=${Process.myPid()} 64位=${Process.is64Bit()} 开机 ${SystemClock.elapsedRealtime() / 1000}s")
        append(resources(context))
        appendLine()
        append(ime(context))
        appendLine()
        append(memory(context))
        appendLine()
        append(storage(context))
    }

    /** 屏幕与无障碍相关的资源状态。 */
    private fun resources(context: Context): String {
        val metrics = context.resources.displayMetrics
        val config = context.resources.configuration
        val orientation = if (config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) "横屏" else "竖屏"
        return "屏幕 ${metrics.widthPixels}×${metrics.heightPixels}px · ${metrics.densityDpi}dpi · $orientation · " +
            "smallestWidth ${config.smallestScreenWidthDp}dp · 字号比例 ${"%.2f".format(config.fontScale)}"
    }

    /** 输入法有没有启用、是不是当前输入法。 */
    private fun ime(context: Context): String {
        val enabled = runCatching { ImeSetup.isEnabled(context) }.getOrDefault(false)
        val current = runCatching { ImeSetup.isCurrent(context) }.getOrDefault(false)
        return "输入法 已启用=$enabled 当前=$current"
    }

    /** 内存现状：系统剩余、本进程堆用量。 */
    private fun memory(context: Context): String {
        val runtime = Runtime.getRuntime()
        val heapUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
        val heapMaxMb = runtime.maxMemory() / (1024 * 1024)
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        if (manager == null) return "内存 堆 $heapUsedMb/$heapMaxMb MB"
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return "内存 堆 $heapUsedMb/$heapMaxMb MB · 系统可用 ${info.availMem / (1024 * 1024)}MB / " +
            "${info.totalMem / (1024 * 1024)}MB · 低内存=${info.lowMemory} · 低内存设备=${manager.isLowRamDevice}"
    }

    /** filesDir 下各目录的大小，看部署产物与词库是不是异常。 */
    private fun storage(context: Context): String = buildString {
        appendLine("目录")
        appendLine("  filesDir ${sizeOf(context.filesDir)}")
        listOf("rime", "rime/shared", "rime/user", "dicts", "userdict", DIR).forEach { name ->
            appendLine("  $name ${sizeOf(File(context.filesDir, name))}")
        }
        append("  缓存 ${sizeOf(context.cacheDir)}")
    }

    /** 两份 prefs 的全部键值；带密码、令牌的键只留键名。 */
    internal fun settings(context: Context): String = buildString {
        appendLine("# zheguang_settings")
        appendPrefs(ZgSettings.sharedPreferences(context).all)
        appendLine()
        appendLine("# $POSTURE_PREFS")
        appendPrefs(context.getSharedPreferences(POSTURE_PREFS, Context.MODE_PRIVATE).all)
    }

    /** 按 key 排序把一份 prefs 全部写出来。 */
    private fun StringBuilder.appendPrefs(all: Map<String, *>) {
        all.entries.sortedBy { it.key }.forEach { (key, value) ->
            val secret = SECRET_KEY_HINTS.any { hint -> key.contains(hint, ignoreCase = true) } ||
                PRIVATE_KEY_HINTS.any { hint -> key.contains(hint, ignoreCase = true) } ||
                PRIVATE_KEY_SUFFIXES.any { suffix -> key.endsWith(suffix, ignoreCase = true) }
            val text = when {
                secret -> "（已隐藏）"
                value is String -> value.take(VALUE_MAX_CHARS).replace("\n", "\\n")
                value is Set<*> -> value.joinToString(",").take(VALUE_MAX_CHARS)
                else -> value.toString().take(VALUE_MAX_CHARS)
            }
            appendLine("$key = $text")
        }
    }

    private fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** 目录占多大；不存在就是 0。 */
    private fun sizeOf(file: File?): String {
        if (file == null || !file.exists()) return "不存在"
        var bytes = 0L
        var files = 0
        file.walkTopDown().forEach { entry ->
            if (entry.isFile) {
                bytes += entry.length()
                files++
            }
        }
        return "${bytes / 1024}KB / $files 个文件"
    }

    /** 一个目录里文件的清单，崩溃包里用它看部署产物在不在。 */
    internal fun listing(dir: File): String = buildString {
        if (!dir.isDirectory) {
            append("（目录不存在）")
            return@buildString
        }
        dir.listFiles()?.sortedBy { it.name }?.forEach { entry ->
            appendLine("${entry.name}\t${if (entry.isDirectory) "<目录>" else "${entry.length()}B"}")
        }
    }

    /** 未捕获异常的记录文件名。 */
    internal fun crashFile(context: Context): File = File(File(context.filesDir, DIR), "crash-${timestamp()}.txt")

    /** 报告开头那段：设备环境与这份报告里有什么。 */
    internal fun header(context: Context): String = buildString {
        appendLine("### 环境")
        appendLine(environment(context))
        appendLine()
        appendLine("### 导出的内容说明")
        appendLine("本报告由「设置 › 其他 › 导出应用日志」生成，只含设备与版本信息、设置项取值、诊断记录与崩溃堆栈。")
        append("词库文件与输入内容不打包，设置里的密码与令牌已隐藏。")
    }
}
