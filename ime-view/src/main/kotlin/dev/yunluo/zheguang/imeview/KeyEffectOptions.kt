// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

/**
 * 按键特效开关。
 *
 * @param pressAnimation 按下缩放与下沉
 * @param keyPopup 按键上方浮动预览
 * @param ripple 按下波纹圆环
 * @param flickIndicator 滑动方向的箭头提示
 * @param rippleDurationMs 波纹时长
 */
data class KeyEffectOptions(
    val pressAnimation: Boolean = true,
    val keyPopup: Boolean = true,
    val ripple: Boolean = true,
    val flickIndicator: Boolean = true,
    val rippleDurationMs: Long = 200L,
)
