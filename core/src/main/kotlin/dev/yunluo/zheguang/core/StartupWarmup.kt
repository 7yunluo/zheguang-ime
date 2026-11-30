// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 启动预热跑到哪一步了。 */
data class WarmupState(
    /** 当前阶段的文案，给界面直接显示。 */
    val label: String = "",
    val doneSteps: Int = 0,
    val totalSteps: Int = 0,
    val finished: Boolean = false,
    /** 非空表示这一段失败了，界面给重试。 */
    val failure: String? = null,
    /** 当前这一段自己的完成度（0..1），段内还有细分进度时填。 */
    val subProgress: Float? = null,
) {
    /** 0..1；阶段总数未知时为 null，界面画不确定进度。 */
    val progress: Float?
        get() = if (totalSteps <= 0) {
            null
        } else {
            ((doneSteps + (subProgress ?: 0f)) / totalSteps).coerceIn(0f, 1f)
        }
}

/**
 * 输入法资源预热的实现。
 *
 * 实现放在能碰到引擎的模块里（:engine-rime / :app），由 :app 注册；
 * 设置侧只读状态，不关心具体加载了什么。
 */
interface WarmupRunner {

    /** 当前进度快照。 */
    val snapshot: WarmupState

    /** 开始预热；已经跑过或正在跑就什么都不做。 */
    fun start()

    /** 失败后重新来一遍。 */
    fun retry()

    /** 订阅进度变化，返回反注册函数。 */
    fun observe(listener: (WarmupState) -> Unit): () -> Unit
}

/** 进程内唯一的预热实现：引导页与输入法服务共用同一份加载结果。 */
object StartupWarmup {

    @Volatile
    var runner: WarmupRunner? = null
        private set

    fun install(runner: WarmupRunner) {
        this.runner = runner
    }

    /** 没装实现时当成已经加载完，界面不卡在加载页。 */
    fun snapshot(): WarmupState = runner?.snapshot ?: WarmupState(finished = true)
}
