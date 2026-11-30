// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.util.Log
import dev.yunluo.zheguang.core.DiagnosticLog
import dev.yunluo.zheguang.imeview.ViewTrace

/**
 * 输入会话诊断日志。
 *
 * TRACE 构建里同时写 logcat，抓取方式：`adb logcat -s ZgTrace:V ZgTouch:V`；
 * 用户开着设置里的「记录诊断日志」时只进进程内记录，由「导出应用日志」打包出去。
 */
object ZgTrace {

    /** 日志 tag。 */
    const val TAG = "ZgTrace"

    /** 当前进程是否往 logcat 输出诊断日志，取编译期开关。 */
    val enabled: Boolean = BuildConfig.TRACE

    /** 同步键面触摸日志的开关。 */
    fun install() {
        ViewTrace.enabled = enabled
    }

    /** 写一条诊断日志，两个开关都关着时连字符串拼接都不发生。 */
    inline fun on(section: String, message: () -> String) {
        if (!enabled && !DiagnosticLog.enabled) return
        val text = message()
        DiagnosticLog.note(TAG, section, text)
        if (enabled) Log.i(TAG, "$section $text")
    }
}
