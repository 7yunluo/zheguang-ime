// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppearanceScopeTest {

    @Test
    fun codePutsLayoutOrientationAndModeInOrder() {
        assertEquals(
            "qwerty-portrait-light",
            AppearanceScope(KeyboardLayoutKind.QWERTY, KeyboardOrientation.PORTRAIT, KeyboardThemeMode.LIGHT).code,
        )
        assertEquals(
            "nine-landscape-dark",
            AppearanceScope(KeyboardLayoutKind.NINE, KeyboardOrientation.LANDSCAPE, KeyboardThemeMode.DARK).code,
        )
    }

    @Test
    fun legacyCodeKeepsTwoParts() {
        assertEquals(
            "qwerty-portrait",
            AppearanceScope(KeyboardLayoutKind.QWERTY, KeyboardOrientation.PORTRAIT, KeyboardThemeMode.DARK).legacyCode,
        )
    }

    @Test
    fun labelUsesLayoutOrientationAndModeLabels() {
        assertEquals(
            "26 键 · 竖屏 · 浅色",
            AppearanceScope(KeyboardLayoutKind.QWERTY, KeyboardOrientation.PORTRAIT, KeyboardThemeMode.LIGHT).label,
        )
        assertEquals(
            "9 键 · 横屏 · 深色",
            AppearanceScope(KeyboardLayoutKind.NINE, KeyboardOrientation.LANDSCAPE, KeyboardThemeMode.DARK).label,
        )
    }

    @Test
    fun allHoldsEightScopesInSwitchOrder() {
        assertEquals(
            listOf(
                "qwerty-portrait-light",
                "qwerty-portrait-dark",
                "qwerty-landscape-light",
                "qwerty-landscape-dark",
                "nine-portrait-light",
                "nine-portrait-dark",
                "nine-landscape-light",
                "nine-landscape-dark",
            ),
            AppearanceScope.all.map { it.code },
        )
    }

    @Test
    fun legacyAllHoldsFourScopes() {
        assertEquals(
            listOf("qwerty-portrait", "qwerty-landscape", "nine-portrait", "nine-landscape"),
            AppearanceScope.legacyAll.map { it.legacyCode },
        )
    }

    @Test
    fun fromCodeReadsBackTheSameScope() {
        val scope = AppearanceScope(KeyboardLayoutKind.NINE, KeyboardOrientation.LANDSCAPE, KeyboardThemeMode.DARK)
        assertEquals(scope, AppearanceScope.fromCode(scope.code))
        assertNull(AppearanceScope.fromCode("qwerty-portrait"))
        assertNull(AppearanceScope.fromCode("qwerty-portrait-blue"))
    }

    @Test
    fun inputLayoutFallsBackToQwerty() {
        assertEquals(KeyboardLayoutKind.NINE, KeyboardLayoutKind.ofInputLayout("nine"))
        assertEquals(KeyboardLayoutKind.NINE, KeyboardLayoutKind.ofInputLayout("stroke"))
        assertEquals(KeyboardLayoutKind.QWERTY, KeyboardLayoutKind.ofInputLayout("qwerty"))
        assertEquals(KeyboardLayoutKind.QWERTY, KeyboardLayoutKind.ofInputLayout("cangjie"))
        assertEquals(KeyboardLayoutKind.QWERTY, KeyboardLayoutKind.ofInputLayout("zhuyin"))
        assertEquals(KeyboardLayoutKind.QWERTY, KeyboardLayoutKind.ofInputLayout("handwriting"))
        assertEquals(KeyboardLayoutKind.QWERTY, KeyboardLayoutKind.ofInputLayout(""))
    }
}
