// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

private const val SETTLE_MS = 120L

private data class InsetValues(val left: Int, val top: Int, val right: Int, val bottom: Int)

private fun WindowInsets.read(density: Density, direction: LayoutDirection) = InsetValues(
    left = getLeft(density, direction),
    top = getTop(density),
    right = getRight(density, direction),
    bottom = getBottom(density),
)

private class StableWindowInsets(private val values: State<InsetValues>) : WindowInsets {
    override fun getLeft(density: Density, layoutDirection: LayoutDirection) = values.value.left
    override fun getTop(density: Density) = values.value.top
    override fun getRight(density: Density, layoutDirection: LayoutDirection) = values.value.right
    override fun getBottom(density: Density) = values.value.bottom
}

/**
 * 软键盘显示与动画期间保持不变的系统栏 inset。
 *
 * 键盘完全收起且数值稳定一小会儿后才跟进 [live]；[resetKey] 变化（旋转、换屏）时按实时值重新起算。
 */
@Composable
internal fun rememberStableInsets(live: WindowInsets, imeOpen: Boolean, resetKey: Any): WindowInsets {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val values = remember(resetKey, density, direction) {
        mutableStateOf(Snapshot.withoutReadObservation { live.read(density, direction) })
    }
    val open = rememberUpdatedState(imeOpen)
    LaunchedEffect(live, resetKey, density, direction) {
        snapshotFlow { if (open.value) null else live.read(density, direction) }
            .distinctUntilChanged()
            .collectLatest { next ->
                if (next == null || next == values.value) return@collectLatest
                delay(SETTLE_MS)
                values.value = next
            }
    }
    return remember(values) { StableWindowInsets(values) }
}

/** 软键盘是否已经开始显示（动画还没出现 inset 时也为真）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberImeTargetVisible(): Boolean = WindowInsets.isImeVisible
