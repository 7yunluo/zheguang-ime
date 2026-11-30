// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 网页创意工坊导出的主题包要能被 App 原样读进来。 */
class WebThemePackageTest {

    @Test
    fun readsWebExportedTheme() {
        val stream = assertNotNull(javaClass.getResourceAsStream("/web-theme.77ime"))
        val contents = stream.use { ThemePackage.read(it) }
        assertEquals("我的折光主题", contents.name)
        assertEquals("s:qwerty-portrait-light", contents.settings["appearance_main_scope"])
        assertEquals("s:custom", contents.settings["keyboard_color_source"])
        assertEquals("b:true", contents.settings["effects_enabled"])
        assertEquals("s:none", contents.settings["board_color_effect"])
        // 八套配置各自写全，App 不再依赖主主题继承
        val scopes = contents.settings.keys.filter { it.contains('@') }
            .map { it.substringAfter('@') }
            .toSet()
        assertEquals(8, scopes.size)
        assertTrue(scopes.contains("qwerty-portrait-light"))
        assertTrue(scopes.contains("nine-landscape-dark"))
        assertEquals("f:0.85", contents.settings["keyboard_alpha@qwerty-portrait-light"])
        assertEquals("f:0", contents.settings["keyboard_background_image_darken_light@qwerty-portrait-light"])
        assertEquals("s:", contents.settings["keyboard_background_image@qwerty-portrait-light"])
    }
}

/** 带背景图与按键贴图的主题也要能读，素材分类与引用都要对上。 */
class WebThemeAssetsTest {

    @Test
    fun readsWebExportedAssets() {
        val stream = assertNotNull(javaClass.getResourceAsStream("/web-theme-assets.77ime"))
        val contents = stream.use { ThemePackage.read(it) }
        assertEquals("测试主题-极光", contents.name)
        assertTrue(contents.assets.any { it.kind == ThemePackage.AssetKind.BACKGROUND && it.name == "preset_aurora.png" })
        assertTrue(contents.assets.any { it.kind == ThemePackage.AssetKind.KEY_STICKER && it.name == "emoji_2b50.png" })
        val raw = assertNotNull(contents.settings["key_appearances@qwerty-portrait-light"]).removePrefix("s:")
        val appearances = KeyAppearanceCodec.decode(raw)
        assertEquals("emoji_2b50.png", appearances["TEXT:q"]?.stickerFile)
        assertEquals("s:preset_aurora.png", contents.settings["keyboard_background_image@qwerty-portrait-light"])
    }
}
