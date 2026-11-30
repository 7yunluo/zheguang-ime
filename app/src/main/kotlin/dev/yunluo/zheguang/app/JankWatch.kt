// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.view.Choreographer
import dev.yunluo.zheguang.core.DiagnosticLog

/**
 * 帧间隔监视：诊断记录打开时盯着输入法窗口的帧，记下卡过的那些。
 *
 * 只在键盘显示期间跑，关掉诊断记录就一点开销都没有。
 */
object JankWatch {

    private const val TAG = "ZgTrace"

    /** 超过这个间隔算一次卡顿。 */
    private const val SLOW_FRAME_MS = 100L

    private var running = false
    private var lastFrameAt = 0L

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val now = frameTimeNanos / 1_000_000
            val last = lastFrameAt
            lastFrameAt = now
            if (last > 0) {
                val gap = now - last
                if (gap >= SLOW_FRAME_MS) DiagnosticLog.note(TAG, "jank", "帧间隔 ${gap}ms")
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** 开始盯着帧；诊断记录关着时什么都不做。 */
    fun start() {
        if (running || !DiagnosticLog.enabled) return
        running = true
        lastFrameAt = 0L
        Choreographer.getInstance().postFrameCallback(callback)
    }

    /** 停止监视。 */
    fun stop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(callback)
    }
}
