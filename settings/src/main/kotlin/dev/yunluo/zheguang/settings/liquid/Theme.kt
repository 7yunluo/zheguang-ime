// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.liquid

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 当前主题是不是深色，按背景亮度判断。 */
@Composable
@ReadOnlyComposable
internal fun isInDarkTheme(): Boolean = MiuixTheme.colorScheme.background.luminance() < 0.5f
