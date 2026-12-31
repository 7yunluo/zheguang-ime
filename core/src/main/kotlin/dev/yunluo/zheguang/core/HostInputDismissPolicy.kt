// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 判断宿主输入框的点击或光标动作是否应当收起当前展开的面板、下拉菜单与整页视图。
 *
 * 宿主应用在用户点击输入框时可能走 `onViewClicked`、`showSoftInput`（Compose / WebView / Flutter
 * 常见）或仅更新光标选区（`onUpdateSelection`）。这里集中校验防抖窗口与输入法自身编辑的排除规则，
 * 避免面板内插入表情、符号、剪贴板或编辑文本时误收面板。
 */
object HostInputDismissPolicy {

    /** 面板或顶部栏刚展开后，忽略宿主因布局缩放补发的隐式 `showSoftInput` 的窗口。 */
    const val IMPLICIT_SHOW_GUARD_MS = 300L

    /** 面板刚展开后，忽略此前按键残留的延迟选区回调的窗口。 */
    const val OVERLAY_OPEN_GUARD_MS = 400L

    /** 输入法自身向宿主写字或退格后，忽略随之而来的选区变化回调的窗口。 */
    const val OWN_EDIT_GUARD_MS = 500L

    /**
     * 判断 `onShowInputRequested` 是否代表用户在键盘已展开时再次点击了输入框。
     *
     * 显式请求（`SHOW_EXPLICIT`，即常见的 `showSoftInput(view, 0)`）立即放行；
     * 隐式请求需躲开刚展开面板/顶部栏时的窗口缩放抖动。
     */
    fun shouldDismissOnShowInputRequested(
        accepted: Boolean,
        configChange: Boolean,
        inputViewShown: Boolean,
        explicit: Boolean,
        sinceOverlayOpenedMs: Long,
    ): Boolean {
        if (!accepted || configChange || !inputViewShown) return false
        if (explicit) return true
        return sinceOverlayOpenedMs !in 0 until IMPLICIT_SHOW_GUARD_MS
    }

    /**
     * 判断 `onUpdateSelection` 是否代表用户主动点击输入框移动了光标。
     *
     * 仅作为 `onViewClicked` 与 `onShowInputRequested` 未触发时的兜底，
     * 排除未变化、初始同步、输入法自身写字/退格以及组字区末尾刷新。
     */
    fun shouldDismissOnSelectionChange(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        hasDismissibleOverlay: Boolean,
        sinceOverlayOpenedMs: Long,
        sinceHostEditMs: Long,
    ): Boolean {
        if (!hasDismissibleOverlay) return false
        if (oldSelStart < 0 && oldSelEnd < 0) return false
        if (oldSelStart == newSelStart && oldSelEnd == newSelEnd) return false
        if (sinceOverlayOpenedMs in 0 until OVERLAY_OPEN_GUARD_MS) return false
        if (sinceHostEditMs in 0 until OWN_EDIT_GUARD_MS) return false
        if (candidatesStart >= 0 && candidatesEnd > candidatesStart &&
            newSelStart == newSelEnd && newSelEnd == candidatesEnd
        ) {
            return false
        }
        return true
    }
}
