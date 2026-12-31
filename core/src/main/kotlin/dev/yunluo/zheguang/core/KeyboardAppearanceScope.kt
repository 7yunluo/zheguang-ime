// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 键盘外观的深浅色版本。
 *
 * @param code 存进设置的后缀
 * @param label 展示名
 */
enum class KeyboardThemeMode(val code: String, val label: String) {
    /** 浅色。 */
    LIGHT("light", "浅色"),

    /** 深色。 */
    DARK("dark", "深色");

    companion object {

        /** 按当前是不是深色取版本。 */
        fun ofDark(dark: Boolean): KeyboardThemeMode = if (dark) DARK else LIGHT

        /** 按设置后缀取版本，认不出来按浅色处理。 */
        fun ofCode(value: String): KeyboardThemeMode =
            entries.firstOrNull { it.code == value } ?: LIGHT
    }
}

/**
 * 键盘布局的两种外观配置：26 键与 9 键。
 *
 * @param code 存进设置的后缀与 `input_layout` 的取值
 * @param label 展示名
 */
enum class KeyboardLayoutKind(val code: String, val label: String) {
    /** 26 键（全拼与三种双拼共用一套外观）。 */
    QWERTY("qwerty", "26 键"),

    /** 9 键（九键与笔画共用一套九宫格外观与编辑区）。 */
    NINE("nine", "9 键");

    companion object {

        /** 按 `input_layout` 的取值取布局；九键与笔画走九键那套，其余按 26 键处理。 */
        fun ofInputLayout(value: String): KeyboardLayoutKind = when (value) {
            NINE.code, "stroke" -> NINE
            else -> QWERTY
        }
    }
}

/**
 * 一套外观配置的标识：键盘布局 × 朝向 × 深浅色。
 *
 * @param layout 键盘布局
 * @param orientation 朝向
 * @param mode 深浅色版本
 */
data class AppearanceScope(
    val layout: KeyboardLayoutKind = KeyboardLayoutKind.QWERTY,
    val orientation: KeyboardOrientation = KeyboardOrientation.PORTRAIT,
    val mode: KeyboardThemeMode = KeyboardThemeMode.LIGHT,
) {
    /** 存进设置的后缀，形如 `qwerty-portrait-light`。 */
    val code: String get() = "$legacyCode-${mode.code}"

    /** 旧版不带深浅色的后缀，形如 `qwerty-portrait`。 */
    val legacyCode: String get() = "${layout.code}-${orientation.name.lowercase()}"

    /** 展示名，形如 `26 键 · 竖屏 · 浅色`。 */
    val label: String get() = "${layout.label} · ${orientation.label} · ${mode.label}"

    companion object {

        /** 全部八套配置，顺序为布局、朝向、深浅色。 */
        val all: List<AppearanceScope> = KeyboardLayoutKind.entries.flatMap { layout ->
            KeyboardOrientation.entries.flatMap { orientation ->
                KeyboardThemeMode.entries.map { mode -> AppearanceScope(layout, orientation, mode) }
            }
        }

        /** 旧版四套配置的标识，用来读写不带深浅色的旧键。 */
        val legacyAll: List<AppearanceScope> = KeyboardLayoutKind.entries.flatMap { layout ->
            KeyboardOrientation.entries.map { orientation -> AppearanceScope(layout, orientation) }
        }

        /** 按新的三段的 code 还原，格式不对返回 null。 */
        fun fromCode(code: String): AppearanceScope? {
            val parts = code.split('-')
            if (parts.size != 3) return null
            val layout = KeyboardLayoutKind.entries.firstOrNull { it.code == parts[0] } ?: return null
            val orientation = KeyboardOrientation.entries.firstOrNull { it.name.lowercase() == parts[1] } ?: return null
            val mode = KeyboardThemeMode.entries.firstOrNull { it.code == parts[2] } ?: return null
            return AppearanceScope(layout, orientation, mode)
        }
    }
}

/**
 * 复制外观时可以选择的内容分段，对应外观页的各个分段。
 */
enum class AppearanceCopyPart(val label: String) {
    /** 整体里除配色以外的那部分，也就是按键气泡。 */
    GENERAL("整体"),

    /** 底板圆角与底色、当前配置的背景图。 */
    BACKGROUND("背景"),

    /** 按键圆角与左右间距、按键阴影、键底、边框、候选气泡、逐键覆盖。 */
    KEYS("按键"),

    /** 工具栏背景（颜色与图片）、工具栏图标图片、形状、大小与边框。 */
    TOOLBAR("工具栏"),

    /** 逐键贴图及它的位置、大小、旋转、透明度。 */
    STICKER("贴图"),

    /** 字体、文字颜色与字号（含候选字大小）。 */
    FONT("文字"),

    /** 键盘颜色、按键颜色、按键动作与贴图池这些特效设置。 */
    EFFECTS("特效"),
}
