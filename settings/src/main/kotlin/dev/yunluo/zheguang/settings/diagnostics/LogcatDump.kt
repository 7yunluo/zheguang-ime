// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.diagnostics

/**
 * 跑一条 logcat 命令把输出读回来。边读边只留尾巴，超长或超时都不会把内存撑大。
 */
internal object LogcatDump {

    /** 命令最多跑这么久，卡住就掐掉。 */
    private const val TIMEOUT_MS = 8_000L

    /**
     * 读一遍 logcat。
     *
     * @param args 追加在 `logcat` 后面的参数，按顺序给
     * @param maxChars 最多留多少个字符，超了只留最后这一段
     */
    fun read(args: List<String>, maxChars: Int): String {
        val command = arrayOf("logcat") + args.toTypedArray()
        val process = runCatching { ProcessBuilder(*command).redirectErrorStream(true).start() }.getOrNull()
            ?: return ""
        // 命令卡住时把进程掐掉，读循环跟着结束
        val watchdog = Thread {
            runCatching { Thread.sleep(TIMEOUT_MS) }
            runCatching { process.destroy() }
        }.apply { isDaemon = true; start() }
        var dropped = false
        val text = runCatching {
            val out = StringBuilder()
            process.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(8192)
                while (true) {
                    val read = reader.read(buffer)
                    if (read <= 0) break
                    out.appendRange(buffer, 0, read)
                    if (out.length > maxChars * 2) {
                        out.delete(0, out.length - maxChars)
                        dropped = true
                    }
                }
            }
            out.toString()
        }.getOrDefault("")
        runCatching { process.destroy() }
        watchdog.interrupt()
        val kept = if (text.length <= maxChars) text else text.takeLast(maxChars)
        if (!dropped && kept.length == text.length) return kept
        return "# 日志比上限长（${maxChars / 1000}K 字符），只留了最后一段，更早的已经丢掉\n$kept"
    }
}
