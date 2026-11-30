// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.util.Log
import dev.yunluo.zheguang.core.DiagnosticLog

/** 键面触摸诊断日志，开关由 app 层设置。 */
object ViewTrace {

    private const val TAG = "ZgTouch"

    /** 编译期 TRACE 构建才往 logcat 写。 */
    @JvmField
    var enabled: Boolean = false

    /** 写一条触摸日志：开着诊断记录时进进程内记录，TRACE 构建另外写 logcat。 */
    fun on(section: String, message: () -> String) {
        if (!enabled && !DiagnosticLog.enabled) return
        val text = message()
        DiagnosticLog.note(TAG, section, text)
        if (enabled) Log.i(TAG, "$section $text")
    }
}
