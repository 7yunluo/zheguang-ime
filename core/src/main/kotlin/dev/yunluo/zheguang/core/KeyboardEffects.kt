// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 键盘颜色效果（背景特效），参考 Samsung Keys Cafe 的 BoardBlending。
 */
enum class BoardColorEffect(
    val id: String,
    val title: String,
    val durationMs: Long,
) {
    NONE("none", "无", 0L),
    RIPPLE_RING("ripple_ring", "圆环扩散", 1100L),
    BLOB_SPREAD("blob_spread", "柔光扩散", 1500L),
    SPARK("spark", "星火飞散", 1600L),
    SPARK_SPIN("spark_spin", "旋转星火", 1600L),
    FIRE_CRACKER("fire_cracker", "礼花绽放", 1300L),
    PAINT_GUN("paint_gun", "缤纷泼墨", 1400L),
    BLOB("blob", "流光云团", 1500L),
    OUTLINE("outline", "流光边框", 1200L);

    companion object {
        fun fromId(id: String): BoardColorEffect =
            entries.firstOrNull { it.id == id } ?: NONE
    }
}

/**
 * 按键颜色效果（键面特效），参考 Samsung Keys Cafe 的 KeyBlending。
 */
enum class KeyColorEffect(
    val id: String,
    val title: String,
    val durationMs: Long,
) {
    NONE("none", "无", 0L),
    COLOR_FLASH("color_flash", "色彩闪烁", 1000L),
    SPARK_SPIN("spark_spin", "星火旋转", 1200L),
    BLOB("blob", "柔光晕染", 1400L),
    BLOB_SPREAD("blob_spread", "柔光扩散", 1300L),
    OUTLINE("outline", "流光描边", 1200L),
    STICKER("sticker", "趣味贴图", 1500L);

    companion object {
        fun fromId(id: String): KeyColorEffect =
            entries.firstOrNull { it.id == id } ?: NONE
    }
}

/**
 * 按键动作效果（按压物理动画），参考 Samsung Keys Cafe 的 KeyMotion。
 */
enum class KeyMotionEffect(
    val id: String,
    val title: String,
) {
    NONE("none", "无"),
    BOUNCE_UP("bounce_up", "向上跃起"),
    BOUNCE_TOUCH("bounce_touch", "触点弹跳"),
    SPRING_DOWN("spring_down", "缩小回弹"),
    SPRING_UP("spring_up", "放大回弹"),
    TILT("tilt", "摇摆倾斜"),
    ROTATE("rotate", "旋转回弹");

    companion object {
        fun fromId(id: String): KeyMotionEffect =
            entries.firstOrNull { it.id == id } ?: NONE
    }
}

/**
 * 特效颜色来源模式。
 */
object EffectColorMode {
    const val THEME = "theme"
    const val PRESET = "preset"
    const val CUSTOM = "custom"
}

/**
 * 预设多色方案（取自 Keys Cafe 的 4 色特效调色板）。
 */
data class EffectColorPreset(
    val id: String,
    val name: String,
    val colors: IntArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EffectColorPreset) return false
        return id == other.id && name == other.name && colors.contentEquals(other.colors)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + colors.contentHashCode()
        return result
    }
}

/**
 * 内置特效多色方案表。
 */
object EffectColorPresets {
    val presets: List<EffectColorPreset> = listOf(
        EffectColorPreset(
            id = "sunrise",
            name = "朝霞",
            colors = intArrayOf(
                0xFF5F236B.toInt(),
                0xFFBE375F.toInt(),
                0xFFED8554.toInt(),
                0xFFF5E86D.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "popsicle",
            name = "冰棒",
            colors = intArrayOf(
                0xFFF3533A.toInt(),
                0xFFFA9F42.toInt(),
                0xFF8AD879.toInt(),
                0xFF5ACFC9.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "caribbean",
            name = "加勒比海",
            colors = intArrayOf(
                0xFF53D2DC.toInt(),
                0xFF3196E2.toInt(),
                0xFFFF826C.toInt(),
                0xFFFFC05F.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "pink_la",
            name = "霓虹紫",
            colors = intArrayOf(
                0xFF7827E6.toInt(),
                0xFF8D39EC.toInt(),
                0xFFAA4FF6.toInt(),
                0xFFEA89FC.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "sunset2",
            name = "落日",
            colors = intArrayOf(
                0xFFC848B9.toInt(),
                0xFFF962A7.toInt(),
                0xFFFD836D.toInt(),
                0xFFFFBA69.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "scales",
            name = "极光",
            colors = intArrayOf(
                0xFF7339AB.toInt(),
                0xFF625AD8.toInt(),
                0xFF1F9CE4.toInt(),
                0xFF88F4FF.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "cranberry",
            name = "蔓越莓",
            colors = intArrayOf(
                0xFFDD4470.toInt(),
                0xFFFE72A9.toInt(),
                0xFFFFC872.toInt(),
                0xFFFCE48F.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "kiwi",
            name = "奇异果",
            colors = intArrayOf(
                0xFF028174.toInt(),
                0xFF0AB68B.toInt(),
                0xFF92DE8B.toInt(),
                0xFFFFE3B3.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "petal",
            name = "花瓣",
            colors = intArrayOf(
                0xFFEF534F.toInt(),
                0xFFFB7E96.toInt(),
                0xFFFFA4B6.toInt(),
                0xFFFFCDD2.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "amphibian",
            name = "深海蓝",
            colors = intArrayOf(
                0xFF3E54D3.toInt(),
                0xFF4F80E2.toInt(),
                0xFF15CDCA.toInt(),
                0xFF4FE0B6.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "periwinkle",
            name = "马卡龙",
            colors = intArrayOf(
                0xFF9A9CEA.toInt(),
                0xFFA2B9EE.toInt(),
                0xFFA2DCEE.toInt(),
                0xFFADEEE2.toInt(),
            ),
        ),
        EffectColorPreset(
            id = "velvet",
            name = "星云丝绒",
            colors = intArrayOf(
                0xFF313866.toInt(),
                0xFF50409A.toInt(),
                0xFF964EC2.toInt(),
                0xFFFF7BBF.toInt(),
            ),
        ),
    )

    val defaultBoardPresetId: String = "popsicle"
    val defaultKeyPresetId: String = "sunrise"

    fun byId(id: String): EffectColorPreset =
        presets.firstOrNull { it.id == id } ?: presets.first()

    /** 自选颜色最多几种。 */
    const val MAX_CUSTOM_COLORS = 4

    /** 自选颜色的默认值：键盘颜色效果、按键颜色效果各一种。 */
    const val DEFAULT_BOARD_CUSTOM_COLOR: Int = 0xFF7827E6.toInt()
    const val DEFAULT_KEY_CUSTOM_COLOR: Int = 0xFFFA9F42.toInt()

    /**
     * 根据颜色来源模式、预设 ID、自选颜色与当前主题主色解析出调色板。
     * 自选只有一种颜色时由它衍生出 4 色，两种以上就按选的颜色原样用。
     */
    fun resolveColors(
        mode: String,
        presetId: String,
        customColors: List<Int>,
        themePrimary: Int,
    ): IntArray = when (mode) {
        EffectColorMode.THEME -> buildMonochromaticPalette(themePrimary)
        EffectColorMode.CUSTOM -> customPalette(customColors, themePrimary)
        else -> byId(presetId).colors
    }

    /** 自选颜色对应的调色板。 */
    fun customPalette(customColors: List<Int>, fallback: Int): IntArray {
        val colors = customColors.take(MAX_CUSTOM_COLORS).map { it or (0xFF shl 24) }
        return when (colors.size) {
            0 -> buildMonochromaticPalette(fallback)
            1 -> buildMonochromaticPalette(colors[0])
            else -> colors.toIntArray()
        }
    }

    /** 自选颜色存成一行：`#AARRGGBB` 用逗号隔开。 */
    fun encodeCustomColors(colors: List<Int>): String =
        colors.take(MAX_CUSTOM_COLORS).joinToString(",") { "#%08X".format(it or (0xFF shl 24)) }

    /** 读回自选颜色，坏掉的项跳过，最多 [MAX_CUSTOM_COLORS] 种。 */
    fun parseCustomColors(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',')
            .mapNotNull { item ->
                item.trim().removePrefix("#").takeIf { it.length == 6 || it.length == 8 }
                    ?.toLongOrNull(16)
                    ?.let { (it.toInt()) or (0xFF shl 24) }
            }
            .take(MAX_CUSTOM_COLORS)
    }

    /**
     * 从单个种子色生成 4 个明度/色相微调的渐变伙伴色，保证多粒子特效同样层次分明。
     */
    fun buildMonochromaticPalette(seed: Int): IntArray {
        val base = seed or (0xFF shl 24)
        return intArrayOf(
            base,
            shiftColor(base, lightnessDelta = 0.14f, hueShiftDeg = 16f),
            shiftColor(base, lightnessDelta = -0.10f, hueShiftDeg = -16f),
            shiftColor(base, lightnessDelta = 0.24f, hueShiftDeg = 28f),
        )
    }

    private fun shiftColor(argb: Int, lightnessDelta: Float, hueShiftDeg: Float): Int {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        var h = 0f
        var s = 0f
        val l = (max + min) * 0.5f
        val d = max - min
        if (d > 1e-4f) {
            s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
            h = when (max) {
                r -> (g - b) / d + (if (g < b) 6f else 0f)
                g -> (b - r) / d + 2f
                else -> (r - g) / d + 4f
            } / 6f
        }
        val newH = ((h + hueShiftDeg / 360f) % 1f + 1f) % 1f
        val newL = (l + lightnessDelta).coerceIn(0.22f, 0.88f)
        val newS = s.coerceAtLeast(0.55f)
        return hslToArgb(newH, newS, newL)
    }

    private fun hslToArgb(h: Float, s: Float, l: Float): Int {
        val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
        val p = 2f * l - q
        fun hue2rgb(tRaw: Float): Float {
            var t = tRaw
            if (t < 0f) t += 1f
            if (t > 1f) t -= 1f
            if (t < 1f / 6f) return p + (q - p) * 6f * t
            if (t < 1f / 2f) return q
            if (t < 2f / 3f) return p + (q - p) * (2f / 3f - t) * 6f
            return p
        }
        val r = (hue2rgb(h + 1f / 3f) * 255f).toInt().coerceIn(0, 255)
        val g = (hue2rgb(h) * 255f).toInt().coerceIn(0, 255)
        val b = (hue2rgb(h - 1f / 3f) * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/**
 * 一次按键贴图：内置 emoji 或用户自选图片，二者取其一。
 */
data class EffectSticker(
    val emoji: String? = null,
    val imagePath: String? = null,
) {
    fun isEmpty(): Boolean = emoji.isNullOrEmpty() && imagePath.isNullOrEmpty()
}

/**
 * 贴图效果的预设 emoji 库。
 */
object EffectStickerPresets {
    /** 预设 emoji，一行排成一个选择格。 */
    val emojis: List<String> = listOf(
        "⭐", "✨", "🌟", "💫", "🌙", "⚡", "🌈", "❄️",
        "❤️", "💖", "💕", "🔥", "🐱", "🐶", "🐰", "🦄",
    )

    /** 没选过贴图时默认放进贴图池的 emoji。 */
    val defaultSelection: List<String> = listOf("⭐", "✨", "💫")
}

/**
 * 完整的键盘特效配置，供 `:settings` 预览与 `:ime-view` 实盘绘制共用。
 */
data class KeyboardEffectConfig(
    val enabled: Boolean = true,
    val boardEffect: BoardColorEffect = BoardColorEffect.NONE,
    val boardColorMode: String = EffectColorMode.PRESET,
    val boardColorPreset: String = EffectColorPresets.defaultBoardPresetId,
    val boardCustomColors: List<Int> = listOf(EffectColorPresets.DEFAULT_BOARD_CUSTOM_COLOR),
    /** 键盘颜色效果的大小范围，1f 为基准。 */
    val boardEffectScale: Float = 1f,
    val keyEffect: KeyColorEffect = KeyColorEffect.NONE,
    val keyColorMode: String = EffectColorMode.PRESET,
    val keyColorPreset: String = EffectColorPresets.defaultKeyPresetId,
    val keyCustomColors: List<Int> = listOf(EffectColorPresets.DEFAULT_KEY_CUSTOM_COLOR),
    /** 按键动作效果的运动程度，1f 为基准。 */
    val motionIntensity: Float = 1f,
    val motionEffect: KeyMotionEffect = KeyMotionEffect.NONE,
    /** 贴图池里选中的预设 emoji。 */
    val stickerEmojis: List<String> = EffectStickerPresets.defaultSelection,
    /** 贴图池里自选图片的绝对路径。 */
    val stickerImages: List<String> = emptyList(),
    /** 贴图大小，1f 为基准。 */
    val stickerScale: Float = 1f,
) {
    fun hasAnyActiveEffect(): Boolean =
        enabled && (boardEffect != BoardColorEffect.NONE ||
            keyEffect != KeyColorEffect.NONE ||
            motionEffect != KeyMotionEffect.NONE)

    fun resolveBoardColors(themePrimary: Int): IntArray =
        EffectColorPresets.resolveColors(boardColorMode, boardColorPreset, boardCustomColors, themePrimary)

    fun resolveKeyColors(themePrimary: Int): IntArray =
        EffectColorPresets.resolveColors(keyColorMode, keyColorPreset, keyCustomColors, themePrimary)

    /**
     * 贴图池：选中的 emoji 在前、自选图片在后；池子空了回落到默认 emoji。
     */
    fun stickerPool(): List<EffectSticker> {
        val pool = ArrayList<EffectSticker>(stickerEmojis.size + stickerImages.size)
        for (emoji in stickerEmojis) {
            if (emoji.isNotEmpty()) pool.add(EffectSticker(emoji = emoji))
        }
        for (path in stickerImages) {
            if (path.isNotEmpty()) pool.add(EffectSticker(imagePath = path))
        }
        return pool.ifEmpty { listOf(EffectSticker(emoji = EffectStickerPresets.defaultSelection.first())) }
    }

    companion object {
        /** 运动程度滑块的下限与上限。 */
        const val MIN_MOTION_INTENSITY = 0.2f
        const val MAX_MOTION_INTENSITY = 1.5f

        /** 效果大小滑块的下限与上限。 */
        const val MIN_BOARD_EFFECT_SCALE = 0.35f
        const val MAX_BOARD_EFFECT_SCALE = 1.6f

        /** 贴图大小滑块的下限与上限。 */
        const val MIN_STICKER_SCALE = 0.4f
        const val MAX_STICKER_SCALE = 1.6f
    }
}

/**
 * 单个弹簧自由度（二阶欠阻尼胡克弹簧，参考 Keys Cafe 的 SpringAnimation 参数）。
 */
class DampedSpring(
    var value: Float = 0f,
    var target: Float = 0f,
    var velocity: Float = 0f,
) {
    fun reset(initial: Float) {
        value = initial
        target = initial
        velocity = 0f
    }

    /**
     * 推进弹簧物理步长 [dtSec] 秒，返回是否仍在运动。
     */
    fun step(
        dtSec: Float,
        stiffness: Float = 1500f,
        dampingRatio: Float = 0.45f,
    ): Boolean {
        val dt = dtSec.coerceIn(0.001f, 0.032f)
        // 半隐式欧拉分 2 子步积分，保证高刚度 (stiffness=1500) 下稳定不发散
        val subSteps = 2
        val subDt = dt / subSteps
        val c = 2f * dampingRatio * sqrt(stiffness)
        for (i in 0 until subSteps) {
            val displacement = value - target
            val accel = -stiffness * displacement - c * velocity
            velocity += accel * subDt
            value += velocity * subDt
        }
        val settled = abs(value - target) < 0.002f && abs(velocity) < 0.02f
        if (settled) {
            value = target
            velocity = 0f
        }
        return !settled
    }
}

/**
 * 单个按键的动作特效变换状态（缩放、位移 dp、旋转角度）。
 */
class KeyMotionState(val keyId: String) {
    val scale = DampedSpring(1f, 1f)
    val translationXDp = DampedSpring(0f, 0f)
    val translationYDp = DampedSpring(0f, 0f)
    val rotationDeg = DampedSpring(0f, 0f)

    var pressed: Boolean = false
        private set
    var effect: KeyMotionEffect = KeyMotionEffect.NONE
        private set

    /**
     * 触发一次按下。
     *
     * @param intensity 运动程度，1f 为基准；越小于 1 位移/缩放/旋转与初速度按比例减轻。
     */
    fun onPress(
        motion: KeyMotionEffect,
        relX: Float = 0f,
        relY: Float = 0f,
        intensity: Float = 1f,
    ) {
        effect = motion
        pressed = true
        val k = intensity.coerceIn(0f, 2f)
        val nx = relX.coerceIn(-1f, 1f)
        val ny = relY.coerceIn(-1f, 1f)
        when (motion) {
            KeyMotionEffect.NONE -> {
                scale.target = 1f
                translationXDp.target = 0f
                translationYDp.target = 0f
                rotationDeg.target = 0f
            }

            KeyMotionEffect.BOUNCE_UP -> {
                scale.target = 1f + 0.03f * k
                translationXDp.target = 0f
                translationYDp.target = -16f * k
                rotationDeg.target = 0f
                // 给初速度，保证极短促点击也能弹出明显跃起弧线
                if (translationYDp.velocity > -120f * k) translationYDp.velocity = -260f * k
            }

            KeyMotionEffect.BOUNCE_TOUCH -> {
                val pushX = (if (abs(nx) < 0.08f) 4.5f else -nx * 9f) * k
                val pushY = (if (abs(ny) < 0.08f) 4.5f else -ny * 9f) * k
                scale.target = 1f - 0.07f * k
                translationXDp.target = pushX
                translationYDp.target = pushY
                rotationDeg.target = nx * 6f * k
                translationXDp.velocity = pushX * 22f
                translationYDp.velocity = pushY * 22f
            }

            KeyMotionEffect.SPRING_DOWN -> {
                scale.target = 1f - 0.28f * k
                translationXDp.target = 0f
                translationYDp.target = 0f
                rotationDeg.target = 0f
                if (scale.velocity > -3f * k) scale.velocity = -6.5f * k
            }

            KeyMotionEffect.SPRING_UP -> {
                scale.target = 1f + 0.26f * k
                translationXDp.target = 0f
                translationYDp.target = 0f
                rotationDeg.target = 0f
                if (scale.velocity < 3f * k) scale.velocity = 6.5f * k
            }

            KeyMotionEffect.TILT -> {
                val sign = if (nx < -0.05f) -1f else 1f
                scale.target = 1f + 0.02f * k
                translationXDp.target = 0f
                translationYDp.target = -8f * k
                rotationDeg.target = sign * 11f * k
                translationYDp.velocity = -160f * k
                rotationDeg.velocity = sign * 280f * k
            }

            KeyMotionEffect.ROTATE -> {
                val sign = if (nx < -0.05f) -1f else 1f
                scale.target = 1f - 0.16f * k
                translationXDp.target = 0f
                translationYDp.target = -4f * k
                rotationDeg.target = sign * 24f * k
                scale.velocity = -4f * k
                rotationDeg.velocity = sign * 420f * k
            }
        }
    }

    fun onRelease() {
        pressed = false
        scale.target = 1f
        translationXDp.target = 0f
        translationYDp.target = 0f
        rotationDeg.target = 0f
    }

    /**
     * 推进物理帧，返回是否仍需下一帧重绘。
     */
    fun step(dtSec: Float): Boolean {
        val damping = when (effect) {
            KeyMotionEffect.TILT -> 0.22f
            KeyMotionEffect.ROTATE -> 0.32f
            else -> 0.44f
        }
        val stiffness = 1500f
        val s1 = scale.step(dtSec, stiffness, damping)
        val s2 = translationXDp.step(dtSec, stiffness, damping)
        val s3 = translationYDp.step(dtSec, stiffness, damping)
        val s4 = rotationDeg.step(dtSec, stiffness, damping)
        return pressed || s1 || s2 || s3 || s4
    }

    val isIdentity: Boolean
        get() = !pressed &&
            abs(scale.value - 1f) < 0.002f &&
            abs(translationXDp.value) < 0.02f &&
            abs(translationYDp.value) < 0.02f &&
            abs(rotationDeg.value) < 0.02f
}

/**
 * 缓动与色彩插值纯函数工具。
 */
object EffectMath {
    fun decelerate(t: Float): Float {
        val x = 1f - t.coerceIn(0f, 1f)
        return 1f - x * x
    }

    fun easeOutCubic(t: Float): Float {
        val x = 1f - t.coerceIn(0f, 1f)
        return 1f - x * x * x
    }

    /**
     * 按下特效的随机倾斜角度，落在 ±[rangeDeg] 内。
     *
     * 用种子的散列当随机源，同一颗种子在实盘与预览里算出同一个角度。
     */
    fun tiltDeg(seed: Int, rangeDeg: Float): Float {
        var x = seed * -0x61c88647
        x = x xor (x ushr 16)
        x *= -0x7a143595
        x = x xor (x ushr 13)
        x *= -0x3d4d51cb
        x = x xor (x ushr 16)
        val unit = (x and 0x7FFFFFFF).toFloat() / 0x7FFFFFFF.toFloat()
        return (unit * 2f - 1f) * rangeDeg
    }

    fun withAlpha(color: Int, alphaFraction: Float): Int {
        val baseAlpha = (color ushr 24) and 0xFF
        val a = (baseAlpha * alphaFraction.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    fun degToRad(deg: Float): Float = (deg * (PI / 180.0)).toFloat()
}
