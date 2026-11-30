// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 设备姿态。 */
enum class DevicePosture {
    /** 外屏或普通直板机。 */
    COMPACT,

    /** 内屏展平。 */
    EXPANDED_FLAT,

    /** 竖向铰链半折，像书一样。 */
    HALF_OPENED_BOOK,

    /** 横向铰链半折，像笔记本。 */
    TABLE_TOP,

    /** 帐篷态或无法识别的折叠形态。 */
    TENT,
}

/**
 * 折叠屏几何信息。
 *
 * @param hingeWidthPx 铰链或折痕占据的宽度
 * @param hingeCenterXPx 铰链中心在窗口坐标系里的 x
 * @param isSeparating 折痕是否把窗口分成两块
 */
data class FoldGeometry(
    val hingeWidthPx: Int = 0,
    val hingeCenterXPx: Float? = null,
    val isSeparating: Boolean = false,
)

/** 当前窗口与设备的快照。 */
data class DeviceSnapshot(
    val posture: DevicePosture,
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val fold: FoldGeometry? = null,
)
