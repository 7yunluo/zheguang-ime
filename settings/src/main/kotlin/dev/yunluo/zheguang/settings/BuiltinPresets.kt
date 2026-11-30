// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.EffectColorPresets
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.KeyboardThemeMode
import dev.yunluo.zheguang.core.ThemePackage
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * 网页创意工坊同步过来的基础主题预设。
 *
 * 每一套都可以直接套用或导出成 `.77ime` 主题文件；背景图在本地按需生成并缓存。
 */
internal object BuiltinPresets {

    enum class BackgroundKind {
        GRADIENT,
        STARS,
    }

    data class BackgroundSpec(
        val kind: BackgroundKind,
        val colors: List<Int>,
        val scale: Float = 1f,
        val alpha: Float = 1f,
        val darken: Float? = null,
        val blur: Float = 0f,
    )

    data class LookSpec(
        val keyboardAlpha: Float = ZgSettings.DEFAULT_KEYBOARD_ALPHA,
        val keyCornerRadius: Float = 12f,
        val keyboardCornerRadius: Float = 12f,
        val keyGapDp: Float = KeyboardMetricsCalculator.DEFAULT_KEY_GAP_DP,
        val keyFillColor: Int = 0,
        val keyFillAlpha: Float = 1f,
        val keyBorderColor: Int = 0,
        val keyBorderAlpha: Float = 1f,
        val keyBorderWidthDp: Float = 1f,
        val keyShadowEnabled: Boolean = true,
        val fontColor: Int = 0,
        val candidatePillAlpha: Float = ZgSettings.DEFAULT_CANDIDATE_PILL_ALPHA,
        val candidatePillColor: Int = 0,
        val candidateTextScale: Float = 1f,
    )

    data class EffectsSpec(
        val enabled: Boolean = true,
        val boardEffect: String = "none",
        val boardColorMode: String = "preset",
        val boardColorPreset: String = "popsicle",
        val boardEffectScale: Float = 1f,
        val keyEffect: String = "none",
        val keyColorMode: String = "preset",
        val keyColorPreset: String = "sunrise",
        val motionEffect: String = "none",
        val motionIntensity: Float = 1f,
        val stickerEmojis: List<String> = listOf("⭐", "✨", "💫"),
        val stickerScale: Float = 1f,
    )

    data class Preset(
        val id: String,
        val name: String,
        val description: String,
        val seedColor: Int,
        val background: BackgroundSpec? = null,
        val look: LookSpec = LookSpec(),
        val effects: EffectsSpec = EffectsSpec(),
    )

    val all: List<Preset> = listOf(
        Preset(
            id = "qingci",
            name = "青瓷听雨",
            description = "温润的玉青色，安静耐看",
            seedColor = 0xff26a69a.toInt(),
            look = LookSpec(
                keyboardAlpha = 0.9f,
                keyCornerRadius = 14f,
                keyboardCornerRadius = 18f,
                keyGapDp = 3f,
                keyFillAlpha = 0.9f,
                keyBorderAlpha = 0.65f,
                keyBorderWidthDp = 1f,
                candidatePillAlpha = 0.1f,
                candidateTextScale = 1f,
            ),
            effects = EffectsSpec(
                boardEffect = "blob_spread",
                boardColorMode = "theme",
                keyEffect = "blob",
                keyColorMode = "theme",
                motionEffect = "spring_down",
                motionIntensity = 0.8f,
                boardEffectScale = 0.9f,
            ),
        ),
        Preset(
            id = "moye",
            name = "墨夜流金",
            description = "深色键盘上的一束金色流光",
            seedColor = 0xffd4af37.toInt(),
            background = BackgroundSpec(
                kind = BackgroundKind.GRADIENT,
                colors = listOf(0xff0d0d10.toInt(), 0xff1a1712.toInt(), 0xff2a2114.toInt()),
                alpha = 0.9f,
                darken = 0.15f,
            ),
            look = LookSpec(
                keyboardAlpha = 0.88f,
                keyCornerRadius = 10f,
                keyboardCornerRadius = 16f,
                keyGapDp = 2f,
                keyFillAlpha = 0.78f,
                keyBorderColor = 0x66d4af37,
                keyBorderAlpha = 0.55f,
                keyBorderWidthDp = 1f,
                keyShadowEnabled = true,
                candidatePillAlpha = 0.12f,
                candidatePillColor = 0xffd4af37.toInt(),
            ),
            effects = EffectsSpec(
                boardEffect = "spark",
                boardColorMode = "preset",
                boardColorPreset = "sunrise",
                keyEffect = "outline",
                keyColorMode = "preset",
                keyColorPreset = "sunset2",
                motionEffect = "tilt",
                motionIntensity = 0.7f,
                boardEffectScale = 0.85f,
            ),
        ),
        Preset(
            id = "sakura",
            name = "樱见",
            description = "春日限定的柔粉渐变",
            seedColor = 0xffec407a.toInt(),
            background = BackgroundSpec(
                kind = BackgroundKind.GRADIENT,
                colors = listOf(0xffffe4ec.toInt(), 0xfff8bbd0.toInt(), 0xfff48fb1.toInt()),
                alpha = 0.7f,
            ),
            look = LookSpec(
                keyboardAlpha = 0.78f,
                keyCornerRadius = 18f,
                keyboardCornerRadius = 24f,
                keyGapDp = 4f,
                keyFillAlpha = 0.82f,
                keyBorderAlpha = 0.5f,
                keyBorderColor = 0x40ffffff,
                candidatePillAlpha = 0.16f,
                candidateTextScale = 1.05f,
            ),
            effects = EffectsSpec(
                boardEffect = "blob",
                boardColorMode = "preset",
                boardColorPreset = "petal",
                keyEffect = "color_flash",
                keyColorMode = "preset",
                keyColorPreset = "cranberry",
                motionEffect = "bounce_touch",
                motionIntensity = 0.9f,
                boardEffectScale = 1.1f,
            ),
        ),
        Preset(
            id = "aurora",
            name = "极光漫游",
            description = "星野与极光一起落在键盘上",
            seedColor = 0xff625ad8.toInt(),
            background = BackgroundSpec(
                kind = BackgroundKind.STARS,
                colors = listOf(0xff0b1026.toInt(), 0xff1b2350.toInt(), 0xff3a1c71.toInt()),
                alpha = 0.92f,
                darken = 0.1f,
            ),
            look = LookSpec(
                keyboardAlpha = 0.72f,
                keyCornerRadius = 16f,
                keyboardCornerRadius = 22f,
                keyGapDp = 3f,
                keyFillAlpha = 0.62f,
                keyBorderColor = 0x66a5b4fc,
                keyBorderAlpha = 0.65f,
                keyShadowEnabled = false,
                candidatePillAlpha = 0.18f,
                candidatePillColor = 0xffa5b4fc.toInt(),
                candidateTextScale = 1.02f,
            ),
            effects = EffectsSpec(
                boardEffect = "paint_gun",
                boardColorMode = "preset",
                boardColorPreset = "scales",
                keyEffect = "spark_spin",
                keyColorMode = "preset",
                keyColorPreset = "pink_la",
                motionEffect = "rotate",
                motionIntensity = 0.75f,
                boardEffectScale = 1.2f,
            ),
        ),
        Preset(
            id = "latte",
            name = "燕麦拿铁",
            description = "奶油底色与暖棕文字，像一杯热拿铁",
            seedColor = 0xff8d6e63.toInt(),
            background = BackgroundSpec(
                kind = BackgroundKind.GRADIENT,
                colors = listOf(0xfff6f0e8.toInt(), 0xffead9c8.toInt(), 0xffd8bda6.toInt()),
                alpha = 0.8f,
            ),
            look = LookSpec(
                keyboardAlpha = 0.86f,
                keyCornerRadius = 20f,
                keyboardCornerRadius = 26f,
                keyGapDp = 4f,
                keyFillColor = 0xfffffaf4.toInt(),
                keyFillAlpha = 0.8f,
                keyBorderColor = 0x33a1887f,
                keyBorderAlpha = 0.55f,
                keyShadowEnabled = false,
                fontColor = 0xff4e342e.toInt(),
                candidatePillAlpha = 0.12f,
                candidatePillColor = 0xffd7b899.toInt(),
            ),
            effects = EffectsSpec(
                boardEffect = "blob",
                boardColorMode = "preset",
                boardColorPreset = "periwinkle",
                keyEffect = "blob",
                keyColorMode = "theme",
                motionEffect = "spring_down",
                motionIntensity = 0.65f,
                boardEffectScale = 0.9f,
            ),
        ),
        Preset(
            id = "neon",
            name = "霓虹脉冲",
            description = "紫黑霓虹，按下就是一次脉冲",
            seedColor = 0xff7827e6.toInt(),
            background = BackgroundSpec(
                kind = BackgroundKind.GRADIENT,
                colors = listOf(0xff12002b.toInt(), 0xff31005e.toInt(), 0xff6a00a8.toInt()),
                alpha = 0.9f,
                darken = 0.1f,
            ),
            look = LookSpec(
                keyboardAlpha = 0.76f,
                keyCornerRadius = 14f,
                keyboardCornerRadius = 20f,
                keyGapDp = 2f,
                keyFillAlpha = 0.55f,
                keyBorderColor = 0xaa7827e6.toInt(),
                keyBorderAlpha = 0.8f,
                keyBorderWidthDp = 1.5f,
                keyShadowEnabled = false,
                fontColor = 0xfff3e8ff.toInt(),
                candidatePillAlpha = 0.22f,
                candidatePillColor = 0xffaa4ff6.toInt(),
            ),
            effects = EffectsSpec(
                boardEffect = "outline",
                boardColorMode = "preset",
                boardColorPreset = "pink_la",
                keyEffect = "outline",
                keyColorMode = "preset",
                keyColorPreset = "pink_la",
                motionEffect = "rotate",
                motionIntensity = 1f,
                boardEffectScale = 1f,
            ),
        ),
        Preset(
            id = "mint",
            name = "薄荷汽水",
            description = "清透的薄荷绿，适合夏天",
            seedColor = 0xff00bcd4.toInt(),
            background = BackgroundSpec(
                kind = BackgroundKind.GRADIENT,
                colors = listOf(0xffe0f7fa.toInt(), 0xffb2ebf2.toInt(), 0xff80deea.toInt()),
                alpha = 0.75f,
            ),
            look = LookSpec(
                keyboardAlpha = 0.8f,
                keyCornerRadius = 16f,
                keyboardCornerRadius = 22f,
                keyGapDp = 3f,
                keyFillAlpha = 0.75f,
                keyBorderAlpha = 0.45f,
                candidatePillAlpha = 0.14f,
                candidatePillColor = 0xff4dd0e1.toInt(),
            ),
            effects = EffectsSpec(
                boardEffect = "ripple_ring",
                boardColorMode = "preset",
                boardColorPreset = "caribbean",
                keyEffect = "blob_spread",
                keyColorMode = "preset",
                keyColorPreset = "kiwi",
                motionEffect = "bounce_touch",
                motionIntensity = 1.1f,
                boardEffectScale = 1.05f,
            ),
        ),
        Preset(
            id = "peach",
            name = "蜜桃气泡",
            description = "暖橘与星星贴图，甜度刚好",
            seedColor = 0xffff7043.toInt(),
            background = BackgroundSpec(
                kind = BackgroundKind.GRADIENT,
                colors = listOf(0xfffff3e0.toInt(), 0xffffe0b2.toInt(), 0xffffcc80.toInt()),
                alpha = 0.75f,
            ),
            look = LookSpec(
                keyboardAlpha = 0.82f,
                keyCornerRadius = 18f,
                keyboardCornerRadius = 22f,
                keyGapDp = 4f,
                keyFillAlpha = 0.78f,
                keyBorderAlpha = 0.5f,
                keyBorderColor = 0x33ff7043,
                candidatePillAlpha = 0.16f,
                candidatePillColor = 0xffffab91.toInt(),
            ),
            effects = EffectsSpec(
                boardEffect = "spark",
                boardColorMode = "preset",
                boardColorPreset = "sunset2",
                keyEffect = "sticker",
                keyColorMode = "theme",
                motionEffect = "bounce_up",
                motionIntensity = 0.9f,
                stickerEmojis = listOf("🍑", "✨", "⭐"),
                stickerScale = 1f,
                boardEffectScale = 0.95f,
            ),
        ),
    )

    private val backgroundCache = ConcurrentHashMap<String, ByteArray>()

    /** 把基础预设转成与 `.77ime` 完全一致的包内容，八套配置写全。 */
    fun toContents(preset: Preset): ThemePackage.Contents {
        val mainScope = AppearanceScope()
        val settings = LinkedHashMap<String, String>()
        settings[ZgSettingsKeys.THEME_MODE] = "s:${ZgSettings.THEME_SYSTEM}"
        settings[ZgSettingsKeys.APPEARANCE_MAIN_SCOPE] = "s:${mainScope.code}"
        settings[ZgSettingsKeys.KEYBOARD_COLOR_SOURCE] = "s:${ZgSettings.COLOR_SOURCE_CUSTOM}"
        settings[ZgSettingsKeys.KEYBOARD_SEED_COLOR] = "i:${preset.seedColor}"

        val look = preset.look
        val bg = preset.background
        val bgName = if (bg != null) "preset_${preset.id}.png" else ""
        AppearanceScope.all.forEach { scope ->
            fun put(key: String, value: String) {
                settings[ZgSettingsKeys.scopedKey(key, scope)] = value
            }
            put(ZgSettingsKeys.KEY_PREVIEW_ENABLED, "b:true")
            put(ZgSettingsKeys.KEYBOARD_ALPHA, "f:${look.keyboardAlpha}")
            put(ZgSettingsKeys.KEYBOARD_CORNER_RADIUS, "f:${look.keyboardCornerRadius}")
            put(ZgSettingsKeys.KEY_CORNER_RADIUS, "f:${look.keyCornerRadius}")
            put(ZgSettingsKeys.KEY_GAP_DP, "f:${look.keyGapDp}")
            put(ZgSettingsKeys.KEY_FILL_COLOR, "i:${look.keyFillColor}")
            put(ZgSettingsKeys.KEY_FILL_ALPHA, "f:${look.keyFillAlpha}")
            put(ZgSettingsKeys.KEY_BORDER_COLOR, "i:${look.keyBorderColor}")
            put(ZgSettingsKeys.KEY_BORDER_ALPHA, "f:${look.keyBorderAlpha}")
            put(ZgSettingsKeys.KEY_BORDER_WIDTH_DP, "f:${look.keyBorderWidthDp}")
            put(ZgSettingsKeys.KEY_SHADOW_ENABLED, "b:${look.keyShadowEnabled}")
            put(ZgSettingsKeys.KEYBOARD_FONT_FAMILY, "s:system")
            put(ZgSettingsKeys.KEYBOARD_FONT_FILE, "s:")
            put(ZgSettingsKeys.KEYBOARD_FONT_SCALE, "f:1.0")
            put(ZgSettingsKeys.KEYBOARD_FONT_COLOR, "i:${look.fontColor}")
            put(ZgSettingsKeys.CANDIDATE_PILL_ALPHA, "f:${look.candidatePillAlpha}")
            put(ZgSettingsKeys.CANDIDATE_PILL_COLOR, "i:${look.candidatePillColor}")
            put(ZgSettingsKeys.CANDIDATE_TEXT_SCALE, "f:${look.candidateTextScale}")

            if (bg != null) {
                put(ZgSettingsKeys.KEY_BACKGROUND_IMAGE, "s:$bgName")
                put(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_SCALE, "f:${bg.scale}")
                put(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_OFFSET_X, "f:0.0")
                put(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_OFFSET_Y, "f:0.0")
                put(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_ALPHA, "f:${bg.alpha}")
                val darkenKey = if (scope.mode == KeyboardThemeMode.DARK) {
                    ZgSettingsKeys.KEY_BACKGROUND_IMAGE_DARKEN
                } else {
                    ZgSettingsKeys.KEY_BACKGROUND_IMAGE_DARKEN_LIGHT
                }
                val darken = bg.darken ?: if (scope.mode == KeyboardThemeMode.DARK) 0.35f else 0f
                put(darkenKey, "f:$darken")
                put(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_BLUR, "f:${bg.blur}")
            } else {
                put(ZgSettingsKeys.KEY_BACKGROUND_IMAGE, "s:")
            }
        }

        val effects = preset.effects
        fun putEffect(key: String, value: String) {
            settings[ZgSettingsKeys.scopedKey(key, mainScope)] = value
        }
        val boardCustomColor = 0xff7827e6.toInt()
        val keyCustomColor = 0xfffa9f42.toInt()
        putEffect(ZgSettingsKeys.EFFECTS_ENABLED, "b:${effects.enabled}")
        putEffect(ZgSettingsKeys.BOARD_COLOR_EFFECT, "s:${effects.boardEffect}")
        putEffect(ZgSettingsKeys.BOARD_EFFECT_COLOR_MODE, "s:${effects.boardColorMode}")
        putEffect(ZgSettingsKeys.BOARD_EFFECT_COLOR_PRESET, "s:${effects.boardColorPreset}")
        putEffect(
            ZgSettingsKeys.BOARD_EFFECT_CUSTOM_COLORS,
            "s:${EffectColorPresets.encodeCustomColors(listOf(boardCustomColor))}",
        )
        putEffect(ZgSettingsKeys.BOARD_EFFECT_CUSTOM_COLOR, "i:$boardCustomColor")
        putEffect(ZgSettingsKeys.BOARD_EFFECT_SCALE, "f:${effects.boardEffectScale}")
        putEffect(ZgSettingsKeys.KEY_COLOR_EFFECT, "s:${effects.keyEffect}")
        putEffect(ZgSettingsKeys.KEY_EFFECT_COLOR_MODE, "s:${effects.keyColorMode}")
        putEffect(ZgSettingsKeys.KEY_EFFECT_COLOR_PRESET, "s:${effects.keyColorPreset}")
        putEffect(
            ZgSettingsKeys.KEY_EFFECT_CUSTOM_COLORS,
            "s:${EffectColorPresets.encodeCustomColors(listOf(keyCustomColor))}",
        )
        putEffect(ZgSettingsKeys.KEY_EFFECT_CUSTOM_COLOR, "i:$keyCustomColor")
        putEffect(ZgSettingsKeys.KEY_MOTION_EFFECT, "s:${effects.motionEffect}")
        putEffect(ZgSettingsKeys.KEY_MOTION_INTENSITY, "f:${effects.motionIntensity}")
        putEffect(ZgSettingsKeys.KEY_STICKER_EMOJIS, "s:${effects.stickerEmojis.joinToString("\n")}")
        putEffect(ZgSettingsKeys.KEY_STICKER_IMAGES, "s:")
        putEffect(ZgSettingsKeys.KEY_STICKER_SCALE, "f:${effects.stickerScale}")

        val assets = if (bg != null) {
            val bytes = backgroundCache.getOrPut(preset.id) { generateBackgroundPng(bg) }
            listOf(ThemePackage.Asset(ThemePackage.AssetKind.BACKGROUND, bgName, bytes))
        } else {
            emptyList()
        }
        return ThemePackage.Contents(
            name = preset.name,
            settings = settings,
            assets = assets,
        )
    }

    private fun generateBackgroundPng(
        spec: BackgroundSpec,
        width: Int = 1600,
        height: Int = 1000,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val colors = spec.colors.toIntArray()
        val positions = FloatArray(colors.size) { index ->
            index.toFloat() / maxOf(1, colors.size - 1)
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                colors,
                positions,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        if (spec.kind == BackgroundKind.STARS) {
            var seed = 0x77L
            fun nextRandom(): Float {
                seed = (seed * 1664525L + 1013904223L) and 0xffffffffL
                return seed.toFloat() / 0xffffffffL.toFloat()
            }

            val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            repeat(420) {
                val x = nextRandom() * width
                val y = nextRandom() * height
                val radius = nextRandom().pow(3) * 3f + 0.5f
                val alpha = ((0.25f + nextRandom() * 0.75f) * 255f).toInt().coerceIn(0, 255)
                starPaint.color = Color.argb(alpha, 255, 255, 255)
                canvas.drawCircle(x, y, radius, starPaint)
            }
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            repeat(18) {
                val x = nextRandom() * width
                val y = nextRandom() * height
                val radius = 20f + nextRandom() * 60f
                glowPaint.shader = RadialGradient(
                    x,
                    y,
                    radius,
                    Color.argb(77, 255, 255, 255),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(x - radius, y - radius, x + radius, y + radius, glowPaint)
            }
        }

        return try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
