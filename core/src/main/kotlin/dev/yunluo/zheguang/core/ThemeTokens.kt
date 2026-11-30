// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 键盘配色。 */
data class ThemeTokens(
    val keyboardBackground: Int,
    val keyBackground: Int,
    val keyPressed: Int,
    val keyHint: Int,
    val keyText: Int,
    val candidateBarBackground: Int,
    val candidateText: Int,
    val candidateHighlight: Int,
    val splitLine: Int,
    val accentKey: Int,
    val accentKeyPressed: Int,
    val keyStroke: Int,
    val toolIcon: Int,
) {
    companion object {
        fun dark(): ThemeTokens = ThemeTokens(
            keyboardBackground = 0xF21B1B1D.toInt(),
            keyBackground = 0x2EFFFFFF,
            keyPressed = 0x5CFFFFFF,
            keyHint = 0x8AFFFFFF.toInt(),
            keyText = 0xFFFFFFFF.toInt(),
            candidateBarBackground = 0x00000000,
            candidateText = 0xFFEDEDED.toInt(),
            candidateHighlight = 0xFF8AB4F8.toInt(),
            splitLine = 0x1AFFFFFF,
            accentKey = 0xFF3D7EFF.toInt(),
            accentKeyPressed = 0xFF6B9BFF.toInt(),
            keyStroke = 0x1FFFFFFF,
            toolIcon = 0xCCFFFFFF.toInt(),
        )

        fun light(): ThemeTokens = ThemeTokens(
            keyboardBackground = 0xF2F2F3F5.toInt(),
            keyBackground = 0xFFFFFFFF.toInt(),
            keyPressed = 0xFFD8DBE1.toInt(),
            keyHint = 0xFF7A7F87.toInt(),
            keyText = 0xFF1B1D21.toInt(),
            candidateBarBackground = 0x00000000,
            candidateText = 0xFF1B1D21.toInt(),
            candidateHighlight = 0xFF1A73E8.toInt(),
            splitLine = 0x14000000,
            accentKey = 0xFF3D7EFF.toInt(),
            accentKeyPressed = 0xFF6B9BFF.toInt(),
            keyStroke = 0x14000000,
            toolIcon = 0xDD1B1D21.toInt(),
        )
    }
}
