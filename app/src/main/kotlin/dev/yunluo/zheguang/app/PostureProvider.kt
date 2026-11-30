// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import dev.yunluo.zheguang.core.DevicePosture
import dev.yunluo.zheguang.core.DeviceSnapshot
import dev.yunluo.zheguang.core.FoldGeometry
import kotlinx.coroutines.flow.Flow

/** 读取折叠屏姿态与铰链几何。 */
class PostureProvider(private val context: Context) {

    fun windowLayouts(): Flow<WindowLayoutInfo> =
        WindowInfoTracker.getOrCreate(context).windowLayoutInfo(context)

    fun snapshot(
        info: WindowLayoutInfo?,
        widthPx: Int,
        heightPx: Int,
        density: Float,
    ): DeviceSnapshot {
        val feature = info?.displayFeatures?.filterIsInstance<FoldingFeature>()?.firstOrNull()
        val widthDp = widthPx / density
        val posture = when {
            feature == null -> if (widthDp >= 600f) DevicePosture.EXPANDED_FLAT else DevicePosture.COMPACT
            feature.state == FoldingFeature.State.FLAT ->
                if (widthDp >= 600f) DevicePosture.EXPANDED_FLAT else DevicePosture.COMPACT
            feature.state == FoldingFeature.State.HALF_OPENED &&
                feature.orientation == FoldingFeature.Orientation.VERTICAL -> DevicePosture.HALF_OPENED_BOOK
            feature.state == FoldingFeature.State.HALF_OPENED -> DevicePosture.TABLE_TOP
            else -> DevicePosture.TENT
        }
        val fold = feature?.let {
            FoldGeometry(
                hingeWidthPx = if (it.orientation == FoldingFeature.Orientation.VERTICAL) {
                    it.bounds.width()
                } else {
                    it.bounds.height()
                },
                hingeCenterXPx = it.bounds.centerX().toFloat(),
                isSeparating = it.isSeparating,
            )
        }
        return DeviceSnapshot(posture, widthPx, heightPx, density, fold)
    }
}
