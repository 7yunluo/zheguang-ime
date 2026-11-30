// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 页面可用宽度达到这条线时改成左右双栏。 */
internal val TWO_PANE_MIN_WIDTH: Dp = 680.dp

/** 双栏之间的间距。 */
internal val TWO_PANE_GAP: Dp = 4.dp

/** 页面可用宽度是否够排左右双栏。 */
internal fun isTwoPane(contentWidth: Dp): Boolean = contentWidth >= TWO_PANE_MIN_WIDTH
