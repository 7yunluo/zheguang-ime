// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KeyboardEffectsTest {

    @Test
    fun `effect enums resolve by id and fallback to NONE`() {
        for (effect in BoardColorEffect.entries) {
            assertEquals(effect, BoardColorEffect.fromId(effect.id))
        }
        assertEquals(BoardColorEffect.NONE, BoardColorEffect.fromId("unknown"))

        for (effect in KeyColorEffect.entries) {
            assertEquals(effect, KeyColorEffect.fromId(effect.id))
        }
        assertEquals(KeyColorEffect.NONE, KeyColorEffect.fromId("unknown"))

        for (effect in KeyMotionEffect.entries) {
            assertEquals(effect, KeyMotionEffect.fromId(effect.id))
        }
        assertEquals(KeyMotionEffect.NONE, KeyMotionEffect.fromId("unknown"))
    }

    @Test
    fun `color presets resolve 4 opaque colors for preset, theme, and custom modes`() {
        val themePrimary = 0xFF3E60C1.toInt()
        val customColor = 0xFFFF4081.toInt()

        val presetColors = EffectColorPresets.resolveColors(
            mode = EffectColorMode.PRESET,
            presetId = "popsicle",
            customColors = listOf(customColor),
            themePrimary = themePrimary,
        )
        assertEquals(4, presetColors.size)
        assertTrue(presetColors.all { (it ushr 24) == 0xFF })

        val themeColors = EffectColorPresets.resolveColors(
            mode = EffectColorMode.THEME,
            presetId = "popsicle",
            customColors = listOf(customColor),
            themePrimary = themePrimary,
        )
        assertEquals(4, themeColors.size)
        assertEquals(themePrimary, themeColors[0])

        val customColors = EffectColorPresets.resolveColors(
            mode = EffectColorMode.CUSTOM,
            presetId = "popsicle",
            customColors = listOf(customColor),
            themePrimary = themePrimary,
        )
        assertEquals(4, customColors.size)
        assertEquals(customColor, customColors[0])
    }

    @Test
    fun `several custom colors are used as picked and survive encoding`() {
        val picked = listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt())
        val palette = EffectColorPresets.resolveColors(EffectColorMode.CUSTOM, "popsicle", picked, 0)
        assertEquals(picked, palette.toList())

        val encoded = EffectColorPresets.encodeCustomColors(picked)
        assertEquals(picked, EffectColorPresets.parseCustomColors(encoded))
        assertEquals(emptyList(), EffectColorPresets.parseCustomColors(""))
        assertEquals(listOf(0xFF112233.toInt()), EffectColorPresets.parseCustomColors("#112233,oops"))

        val five = List(5) { 0xFF000000.toInt() + it }
        assertEquals(EffectColorPresets.MAX_CUSTOM_COLORS, EffectColorPresets.parseCustomColors(
            EffectColorPresets.encodeCustomColors(five) + ",#FFFFFFFF",
        ).size)
    }

    @Test
    fun `controller spawns and expires board, key, and motion effects`() {
        val controller = KeyboardEffectController()
        controller.config = KeyboardEffectConfig(
            enabled = true,
            boardEffect = BoardColorEffect.RIPPLE_RING,
            keyEffect = KeyColorEffect.COLOR_FLASH,
            motionEffect = KeyMotionEffect.BOUNCE_UP,
        )

        controller.onKeyDown(
            keyId = "a",
            keyCenterX = 100f,
            keyCenterY = 100f,
            touchX = 104f,
            touchY = 96f,
            keyWidth = 60f,
            keyHeight = 60f,
            themePrimary = 0xFF3E60C1.toInt(),
            nowMs = 1000L,
        )

        assertEquals(1, controller.activeBoardEffects.size)
        assertEquals(1, controller.activeKeyEffects.size)
        val motion = assertNotNull(controller.motionState("a"))
        assertTrue(motion.pressed)

        // 推进几帧，按键应该向上位移 (translationYDp < 0)
        assertTrue(controller.step(1016L))
        assertTrue(motion.translationYDp.value < -1f)

        // 释放按键并推进足够长时间，所有特效与弹簧应全部收敛完毕
        controller.onKeyUp("a")
        var now = 1032L
        while (now < 4000L) {
            controller.step(now)
            now += 16L
        }
        assertFalse(controller.step(4000L))
        assertTrue(controller.activeBoardEffects.isEmpty())
        assertTrue(controller.activeKeyEffects.isEmpty())
    }

    @Test
    fun `motion intensity scales press amplitude and zero keeps the key still`() {
        val full = KeyMotionState("a").apply { onPress(KeyMotionEffect.SPRING_DOWN) }
        val light = KeyMotionState("a").apply { onPress(KeyMotionEffect.SPRING_DOWN, intensity = 0.4f) }
        assertEquals(0.72f, full.scale.target, 0.001f)
        assertTrue(light.scale.target > full.scale.target)
        assertTrue(light.scale.target < 1f)

        val tiltFull = KeyMotionState("a").apply { onPress(KeyMotionEffect.TILT, relX = 1f) }
        val tiltLight = KeyMotionState("a").apply { onPress(KeyMotionEffect.TILT, relX = 1f, intensity = 0.5f) }
        assertEquals(tiltFull.rotationDeg.target / 2f, tiltLight.rotationDeg.target, 0.001f)

        val still = KeyMotionState("a").apply { onPress(KeyMotionEffect.ROTATE, intensity = 0f) }
        assertEquals(1f, still.scale.target, 0.001f)
        assertEquals(0f, still.rotationDeg.target, 0.001f)
        assertEquals(0f, still.translationYDp.target, 0.001f)
        assertEquals(0f, still.scale.velocity, 0.001f)
    }

    @Test
    fun `controller passes motion intensity into the spring state`() {
        val controller = KeyboardEffectController()
        controller.config = KeyboardEffectConfig(motionEffect = KeyMotionEffect.SPRING_DOWN, motionIntensity = 0.5f)
        controller.onKeyDown("a", 100f, 100f, 100f, 100f, 60f, 60f, 0xFF3E60C1.toInt(), 1000L)
        val motion = assertNotNull(controller.motionState("a"))
        assertEquals(0.86f, motion.scale.target, 0.005f)
    }

    @Test
    fun `sticker pool prefers selection and falls back to a default emoji`() {
        val pool = KeyboardEffectConfig(
            stickerEmojis = listOf("🐱", "🌸"),
            stickerImages = listOf("/tmp/a.png"),
        ).stickerPool()
        assertEquals(3, pool.size)
        assertEquals("🐱", pool[0].emoji)
        assertEquals("/tmp/a.png", pool[2].imagePath)

        val fallback = KeyboardEffectConfig(stickerEmojis = emptyList(), stickerImages = emptyList()).stickerPool()
        assertEquals(1, fallback.size)
        assertNotNull(fallback[0].emoji)
    }

    @Test
    fun `controller attaches a sticker instance for the sticker effect`() {
        val controller = KeyboardEffectController()
        controller.config = KeyboardEffectConfig(
            keyEffect = KeyColorEffect.STICKER,
            stickerEmojis = listOf("🌸"),
        )
        controller.onKeyDown("a", 100f, 100f, 108f, 92f, 60f, 60f, 0xFF3E60C1.toInt(), 1000L)
        val instance = controller.activeKeyEffects.single()
        assertEquals(KeyColorEffect.STICKER, instance.effect)
        assertEquals("🌸", instance.sticker?.emoji)
    }

    @Test
    fun `tilt scatters across the range instead of cycling in order`() {
        val range = 18f
        val tilts = (0 until 24).map { EffectMath.tiltDeg(it, range) }
        assertTrue(tilts.all { it >= -range && it <= range })
        // 相邻种子不能只差一点（那看起来像匀速旋转，不是随机）
        val diffs = tilts.zipWithNext { a, b -> abs(a - b) }
        assertTrue(diffs.count { it > 6f } >= 12, "相邻角度应打散：$diffs")
        assertTrue(tilts.min() < -range * 0.6f && tilts.max() > range * 0.6f)
        // 同一种子两次算出来必须一样，预览与实盘才对得上
        assertEquals(tilts[5], EffectMath.tiltDeg(5, range))
    }
}
