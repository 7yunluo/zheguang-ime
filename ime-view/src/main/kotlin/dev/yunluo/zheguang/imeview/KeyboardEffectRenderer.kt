// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import dev.yunluo.zheguang.core.BoardColorEffect
import dev.yunluo.zheguang.core.BoardEffectInstance
import dev.yunluo.zheguang.core.EffectMath
import dev.yunluo.zheguang.core.KeyColorEffect
import dev.yunluo.zheguang.core.KeyEffectInstance
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 键盘颜色特效与按键颜色特效的 Canvas 渲染器，供 [KeyboardView] 与预览视图使用。
 */
class KeyboardEffectRenderer {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tempRect = RectF()
    private val clipPath = Path()
    private val shaderMatrix = Matrix()

    /** 贴图用的画笔：emoji 走文字，自选图片走位图。 */
    private val stickerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }

    /** 自选贴图的位图缓存，按文件路径存。 */
    private val stickerBitmaps = HashMap<String, Bitmap?>()

    /** 单位径向渐变缓存：圆心在原点、半径 1，绘制时只改 localMatrix。 */
    private val radialFade15 = HashMap<Int, RadialGradient>()
    private val radialFade10 = HashMap<Int, RadialGradient>()
    private val radialEven = HashMap<Int, RadialGradient>()
    private val radialDual = HashMap<Long, RadialGradient>()

    /** 四色旋转渐变的缓存，按调色板内容复用。 */
    private var boardSweepColors: IntArray? = null
    private var boardSweepShader: SweepGradient? = null
    private var keySweepColors: IntArray? = null
    private var keySweepShader: SweepGradient? = null

    /** 单位径向渐变，颜色按色标渐隐。 */
    private fun unitRadial(
        cache: HashMap<Int, RadialGradient>,
        color: Int,
        stops: FloatArray,
    ): RadialGradient = cache.getOrPut(color) {
        RadialGradient(
            0f,
            0f,
            1f,
            intArrayOf(color or 0xFF000000.toInt(), color and 0x00FFFFFF),
            stops,
            Shader.TileMode.CLAMP,
        )
    }

    /** 双色单位径向渐变，圆心最亮、中间过渡到第二色、边缘全透明。 */
    private fun dualRadial(c1: Int, c2: Int): RadialGradient {
        val key = (c1.toLong() shl 32) or (c2.toLong() and 0xFFFFFFFFL)
        return radialDual.getOrPut(key) {
            RadialGradient(
                0f,
                0f,
                1f,
                intArrayOf(withAlpha(c1, 199), withAlpha(c2, 133), c2 and 0x00FFFFFF),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    /** 键盘背景的流光边框渐变，按调色板内容复用。 */
    private fun sweepForBoard(colors: IntArray): SweepGradient {
        val cachedColors = boardSweepColors
        val cached = boardSweepShader
        if (cached != null && cachedColors != null && cachedColors.contentEquals(colors)) return cached
        val ring = IntArray(5) { withAlpha(colors[it % colors.size], BOARD_EDGE_ALPHAS[it % 4]) }
        val shader = SweepGradient(0f, 0f, ring, floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f))
        boardSweepColors = colors.copyOf()
        boardSweepShader = shader
        return shader
    }

    /** 按键的流光描边渐变，按调色板内容复用。 */
    private fun sweepForKey(colors: IntArray): SweepGradient {
        val cachedColors = keySweepColors
        val cached = keySweepShader
        if (cached != null && cachedColors != null && cachedColors.contentEquals(colors)) return cached
        val ring = IntArray(5) { withAlpha(colors[it % colors.size], KEY_EDGE_ALPHAS[it % 4]) }
        val shader = SweepGradient(0f, 0f, ring, null)
        keySweepColors = colors.copyOf()
        keySweepShader = shader
        return shader
    }

    /** 把单位渐变缩放到目标半径并平移到圆心。 */
    private fun placeUnitShader(shader: Shader, cx: Float, cy: Float, radius: Float) {
        shaderMatrix.setScale(radius, radius)
        shaderMatrix.postTranslate(cx, cy)
        shader.setLocalMatrix(shaderMatrix)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /**
     * 在键盘背景层（按键下方）绘制所有活动的 [BoardEffectInstance]。
     *
     * @param scale 效果大小范围，1f 为基准；半径、位移与笔触按比例整体缩放。
     */
    fun drawBoardEffects(
        canvas: Canvas,
        instances: List<BoardEffectInstance>,
        boardRect: RectF,
        cornerRadiusPx: Float,
        density: Float,
        nowMs: Long,
        scale: Float = 1f,
    ) {
        if (instances.isEmpty()) return
        val s = scale.coerceIn(0.05f, 3f)
        val saveCount = canvas.save()
        if (cornerRadiusPx > 0f) {
            clipPath.reset()
            // 与键盘 surface 的 topCornerOutline 一致：顶部双圆角，底部直角直达最底下区域
            clipPath.addRoundRect(
                boardRect,
                floatArrayOf(
                    cornerRadiusPx,
                    cornerRadiusPx,
                    cornerRadiusPx,
                    cornerRadiusPx,
                    0f,
                    0f,
                    0f,
                    0f,
                ),
                Path.Direction.CW,
            )
            canvas.clipPath(clipPath)
        } else {
            canvas.clipRect(boardRect)
        }
        for (i in instances.indices) {
            val ins = instances[i]
            val p = ins.progress(nowMs)
            if (p >= 1f) continue
            when (ins.effect) {
                BoardColorEffect.NONE -> Unit
                BoardColorEffect.RIPPLE_RING -> drawBoardRippleRing(canvas, ins, p, density, s)
                BoardColorEffect.BLOB_SPREAD -> drawBoardBlobSpread(canvas, ins, p, density, s)
                BoardColorEffect.SPARK -> drawBoardSpark(canvas, ins, p, density, spin = false, scale = s)
                BoardColorEffect.SPARK_SPIN -> drawBoardSpark(canvas, ins, p, density, spin = true, scale = s)
                BoardColorEffect.FIRE_CRACKER -> drawBoardFireCracker(canvas, ins, p, density, s)
                BoardColorEffect.PAINT_GUN -> drawBoardPaintGun(canvas, ins, p, density, s)
                BoardColorEffect.BLOB -> drawBoardAmbientBlob(canvas, ins, p, density, s)
                BoardColorEffect.OUTLINE -> drawBoardOutline(canvas, ins, boardRect, cornerRadiusPx, p, density, s)
            }
        }
        fillPaint.shader = null
        fillPaint.alpha = 255
        strokePaint.shader = null
        strokePaint.alpha = 255
        glowPaint.shader = null
        glowPaint.alpha = 255
        canvas.restoreToCount(saveCount)
    }

    /**
     * 在单个按键内部绘制该按键上活动的 [KeyEffectInstance]。
     * 调用前画布已应用该按键的 [dev.yunluo.zheguang.core.KeyMotionState] 几何变换。
     *
     * @param stickerScale 贴图大小，1f 为基准。
     */
    fun drawKeyEffects(
        canvas: Canvas,
        instances: List<KeyEffectInstance>,
        keyId: String,
        keyRect: RectF,
        cornerRadiusPx: Float,
        density: Float,
        nowMs: Long,
        stickerScale: Float = 1f,
    ) {
        var hasMatching = false
        for (i in instances.indices) {
            if (instances[i].keyId == keyId) {
                hasMatching = true
                break
            }
        }
        if (!hasMatching) return

        val saveCount = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(keyRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
        canvas.clipPath(clipPath)

        for (i in instances.indices) {
            val ins = instances[i]
            if (ins.keyId != keyId) continue
            val p = ins.progress(nowMs)
            if (p >= 1f) continue
            val touchX = keyRect.centerX() + ins.relX * keyRect.width() * 0.35f
            val touchY = keyRect.centerY() + ins.relY * keyRect.height() * 0.35f
            when (ins.effect) {
                KeyColorEffect.NONE -> Unit
                KeyColorEffect.COLOR_FLASH -> drawKeyColorFlash(canvas, ins, keyRect, cornerRadiusPx, p)
                KeyColorEffect.SPARK_SPIN -> drawKeySparkSpin(canvas, ins, keyRect, cornerRadiusPx, touchX, touchY, p, density)
                KeyColorEffect.BLOB -> drawKeyBlob(canvas, ins, keyRect, touchX, touchY, p, density)
                KeyColorEffect.BLOB_SPREAD -> drawKeyBlobSpread(canvas, ins, keyRect, touchX, touchY, p)
                KeyColorEffect.OUTLINE -> drawKeyOutline(canvas, ins, keyRect, cornerRadiusPx, p, density)
                KeyColorEffect.STICKER -> drawKeySticker(
                    canvas = canvas,
                    ins = ins,
                    keyRect = keyRect,
                    touchX = touchX,
                    touchY = touchY,
                    p = p,
                    density = density,
                    scale = stickerScale,
                )
            }
        }
        fillPaint.shader = null
        fillPaint.alpha = 255
        strokePaint.shader = null
        strokePaint.alpha = 255
        glowPaint.shader = null
        glowPaint.alpha = 255
        canvas.restoreToCount(saveCount)
    }

    private fun drawBoardRippleRing(
        canvas: Canvas,
        ins: BoardEffectInstance,
        p: Float,
        density: Float,
        scale: Float,
    ) {
        val colors = ins.colors
        val c1 = colors[ins.seed.mod(colors.size)]
        val c2 = colors[(ins.seed + 1).mod(colors.size)]

        val t1 = EffectMath.easeOutCubic(p)
        val r1 = (12f + 135f * t1) * density * scale
        val w1 = (14f * (1f - t1) + 1.5f) * density * scale
        strokePaint.shader = null
        strokePaint.strokeWidth = w1
        strokePaint.color = EffectMath.withAlpha(c1, (1f - p) * 0.72f)
        canvas.drawCircle(ins.originX, ins.originY, r1, strokePaint)

        if (p > 0.08f) {
            val p2 = ((p - 0.08f) / 0.92f).coerceIn(0f, 1f)
            val t2 = EffectMath.easeOutCubic(p2)
            val r2 = (8f + 102f * t2) * density * scale
            val w2 = (10f * (1f - t2) + 1.2f) * density * scale
            strokePaint.strokeWidth = w2
            strokePaint.color = EffectMath.withAlpha(c2, (1f - p2) * 0.58f)
            canvas.drawCircle(ins.originX, ins.originY, r2, strokePaint)
        }
    }

    private fun drawBoardBlobSpread(
        canvas: Canvas,
        ins: BoardEffectInstance,
        p: Float,
        density: Float,
        scale: Float,
    ) {
        val colors = ins.colors
        val ease = EffectMath.easeOutCubic(p)
        val fade = (1f - p).coerceIn(0f, 1f)
        fillPaint.color = 0xFFFFFFFF.toInt()
        for (i in 0 until 3) {
            val baseDeg = ins.seed * 47f + i * 120f + sin((p * PI * 2.0 + i).toFloat()) * 24f
            val rad = EffectMath.degToRad(baseDeg)
            val dist = ease * 78f * density * scale
            val cx = ins.originX + cos(rad) * dist
            val cy = ins.originY + sin(rad) * dist
            val radius = (28f + 34f * sin((p * PI).toFloat())) * density * scale
            if (radius <= 1f) continue
            val color = colors[(ins.seed + i).mod(colors.size)]
            val shader = unitRadial(radialFade15, color, FADE_FROM_15)
            fillPaint.shader = shader
            fillPaint.alpha = (fade * 0.70f * 255f).toInt().coerceIn(0, 255)
            placeUnitShader(shader, cx, cy, radius)
            canvas.drawCircle(cx, cy, radius, fillPaint)
        }
        fillPaint.shader = null
        fillPaint.alpha = 255
    }

    private fun drawBoardSpark(
        canvas: Canvas,
        ins: BoardEffectInstance,
        p: Float,
        density: Float,
        spin: Boolean,
        scale: Float,
    ) {
        val colors = ins.colors
        val ease = EffectMath.easeOutCubic(p)
        val fade = (1f - p * p).coerceIn(0f, 1f)
        val envelope = sin((p * PI).toFloat()).coerceAtLeast(0.12f)
        fillPaint.shader = null
        for (i in 0 until 5) {
            val angleDeg = ins.seed * 33f + i * 72f + if (spin) ease * 150f else 0f
            val rad = EffectMath.degToRad(angleDeg)
            val dist = (10f + ease * 76f) * density * scale
            val cx = ins.originX + cos(rad) * dist
            val cy = ins.originY + sin(rad) * dist
            val halfSize = (8.5f * envelope + 2.5f * (1f - p)) * density * scale
            val corner = halfSize * 0.38f
            val color = colors[(ins.seed + i).mod(colors.size)]
            fillPaint.color = EffectMath.withAlpha(color, fade * 0.85f)

            val s = canvas.save()
            canvas.translate(cx, cy)
            if (spin) {
                canvas.rotate(angleDeg + p * 320f)
            } else {
                canvas.rotate(angleDeg + 45f)
                val flipX = cos((p * PI * 2.5).toFloat()).coerceIn(-1f, 1f)
                canvas.scale(if (kotlin.math.abs(flipX) < 0.18f) 0.18f else flipX, 1f)
            }
            tempRect.set(-halfSize, -halfSize, halfSize, halfSize)
            canvas.drawRoundRect(tempRect, corner, corner, fillPaint)
            canvas.restoreToCount(s)
        }
    }

    private fun drawBoardFireCracker(
        canvas: Canvas,
        ins: BoardEffectInstance,
        p: Float,
        density: Float,
        scale: Float,
    ) {
        val colors = ins.colors
        val ease = EffectMath.easeOutCubic(p)
        val fade = (1f - p).coerceIn(0f, 1f)

        // 中心光晕
        if (p < 0.55f) {
            val haloP = (p / 0.55f).coerceIn(0f, 1f)
            val haloR = (14f + 42f * EffectMath.decelerate(haloP)) * density * scale
            val haloColor = colors[ins.seed.mod(colors.size)]
            fillPaint.color = 0xFFFFFFFF.toInt()
            val shader = unitRadial(radialEven, haloColor, FADE_FROM_0)
            fillPaint.shader = shader
            fillPaint.alpha = ((1f - haloP) * 0.55f * 255f).toInt().coerceIn(0, 255)
            placeUnitShader(shader, ins.originX, ins.originY, haloR)
            canvas.drawCircle(ins.originX, ins.originY, haloR, fillPaint)
            fillPaint.shader = null
            fillPaint.alpha = 255
        }

        // 12 道放射礼花流光与火花点
        val gravityY = p * p * 16f * density * scale
        strokePaint.shader = null
        for (i in 0 until 12) {
            val angleDeg = i * 30f + (ins.seed % 7) * 5f
            val rad = EffectMath.degToRad(angleDeg)
            val maxDist = (if (i % 2 == 0) 84f else 58f) * scale
            val headDist = ease * maxDist * density
            val tailDist = (ease * maxDist * (0.35f + 0.55f * p)) * density
            val x1 = ins.originX + cos(rad) * tailDist
            val y1 = ins.originY + sin(rad) * tailDist + gravityY * 0.6f
            val x2 = ins.originX + cos(rad) * headDist
            val y2 = ins.originY + sin(rad) * headDist + gravityY
            val color = colors[(ins.seed + i).mod(colors.size)]
            strokePaint.strokeWidth = (3.2f * (1f - p * 0.5f)) * density * scale
            strokePaint.color = EffectMath.withAlpha(color, fade * 0.88f)
            canvas.drawLine(x1, y1, x2, y2, strokePaint)

            fillPaint.color = EffectMath.withAlpha(color, fade * 0.92f)
            canvas.drawCircle(x2, y2, (2.6f * (1f - p * 0.4f)) * density * scale, fillPaint)
        }
    }

    private fun drawBoardPaintGun(
        canvas: Canvas,
        ins: BoardEffectInstance,
        p: Float,
        density: Float,
        scale: Float,
    ) {
        val colors = ins.colors
        val pop = (p / 0.22f).coerceIn(0f, 1f)
        val spread = EffectMath.easeOutCubic(pop)
        val fade = if (p < 0.45f) 1f else ((1f - p) / 0.55f).coerceIn(0f, 1f)
        fillPaint.shader = null

        // 中心主墨点
        val mainColor = colors[ins.seed.mod(colors.size)]
        fillPaint.color = EffectMath.withAlpha(mainColor, fade * 0.62f)
        val mainR = (16f * spread) * density * scale
        canvas.drawCircle(ins.originX, ins.originY, mainR, fillPaint)

        // 四周飞溅的 9 颗大小水滴
        for (i in 0 until 9) {
            val hash = (ins.seed * 31 + i * 97) and 0x7FFFFFFF
            val angleDeg = i * 40f + (hash % 25) - 12f
            val rad = EffectMath.degToRad(angleDeg)
            val targetDist = (24f + (hash % 48)) * density * scale
            val dist = targetDist * spread + (p * 6f * density * scale)
            val dropR = (4.5f + (hash % 7)) * (1f - p * 0.25f) * density * scale
            val cx = ins.originX + cos(rad) * dist
            val cy = ins.originY + sin(rad) * dist
            val color = colors[(ins.seed + i + 1).mod(colors.size)]
            fillPaint.color = EffectMath.withAlpha(color, fade * 0.78f)
            canvas.drawCircle(cx, cy, dropR, fillPaint)
        }
    }

    private fun drawBoardAmbientBlob(
        canvas: Canvas,
        ins: BoardEffectInstance,
        p: Float,
        density: Float,
        scale: Float,
    ) {
        val colors = ins.colors
        val fade = sin((p * PI).toFloat()).coerceIn(0f, 1f)
        fillPaint.color = 0xFFFFFFFF.toInt()
        for (i in 0 until 4) {
            val angle = EffectMath.degToRad(ins.seed * 53f + i * 90f + p * 75f)
            val orbit = (18f + 32f * p) * density * scale
            val cx = ins.originX + cos(angle) * orbit
            val cy = ins.originY + sin(angle) * orbit * 0.7f
            val r = (52f + 18f * i) * density * scale
            val color = colors[(ins.seed + i).mod(colors.size)]
            val shader = unitRadial(radialFade10, color, FADE_FROM_10)
            fillPaint.shader = shader
            fillPaint.alpha = (fade * 0.55f * 255f).toInt().coerceIn(0, 255)
            placeUnitShader(shader, cx, cy, r)
            canvas.drawCircle(cx, cy, r, fillPaint)
        }
        fillPaint.shader = null
        fillPaint.alpha = 255
    }

    private fun drawBoardOutline(
        canvas: Canvas,
        ins: BoardEffectInstance,
        boardRect: RectF,
        cornerRadiusPx: Float,
        p: Float,
        density: Float,
        scale: Float,
    ) {
        val colors = ins.colors
        val fade = (1f - p).coerceIn(0f, 1f)
        // 渐变颜色固定不带淡出，淡出全压在 paint 的 alpha 上
        val fadeAlpha = fade * fade
        val sweep = sweepForBoard(colors)
        shaderMatrix.reset()
        shaderMatrix.postRotate(p * 360f + ins.seed * 45f)
        shaderMatrix.postTranslate(boardRect.centerX(), boardRect.centerY())
        sweep.setLocalMatrix(shaderMatrix)

        // 边框贴着键盘四边，大小只体现在内外偏移与笔触粗细上
        val inset = 3f * density * scale
        tempRect.set(
            boardRect.left + inset,
            boardRect.top + inset,
            boardRect.right - inset,
            boardRect.bottom - inset,
        )
        val r = (cornerRadiusPx - inset).coerceAtLeast(4f * density)

        glowPaint.shader = sweep
        glowPaint.strokeWidth = 9f * density * scale
        glowPaint.alpha = (fadeAlpha * 110f).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(tempRect, r, r, glowPaint)

        strokePaint.shader = sweep
        strokePaint.strokeWidth = 3.2f * density * scale
        strokePaint.alpha = (fadeAlpha * 245f).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(tempRect, r, r, strokePaint)
    }

    private fun drawKeyColorFlash(
        canvas: Canvas,
        ins: KeyEffectInstance,
        keyRect: RectF,
        cornerRadiusPx: Float,
        p: Float,
    ) {
        val color = ins.colors[ins.seed.mod(ins.colors.size)]
        val alpha = (1f - EffectMath.decelerate(p)) * 0.76f
        fillPaint.shader = null
        fillPaint.color = EffectMath.withAlpha(color, alpha)
        canvas.drawRoundRect(keyRect, cornerRadiusPx, cornerRadiusPx, fillPaint)
    }

    private fun drawKeySparkSpin(
        canvas: Canvas,
        ins: KeyEffectInstance,
        keyRect: RectF,
        cornerRadiusPx: Float,
        touchX: Float,
        touchY: Float,
        p: Float,
        density: Float,
    ) {
        val colors = ins.colors
        val fade = (1f - p).coerceIn(0f, 1f)
        val bgColor = colors[ins.seed.mod(colors.size)]
        fillPaint.shader = null
        fillPaint.color = EffectMath.withAlpha(bgColor, fade * 0.32f)
        canvas.drawRoundRect(keyRect, cornerRadiusPx, cornerRadiusPx, fillPaint)

        val maxRadius = minOf(keyRect.width(), keyRect.height()) * 0.42f
        val ease = EffectMath.easeOutCubic(p)
        for (i in 0 until 3) {
            val angleDeg = ins.seed * 40f + i * 120f + ease * 140f
            val rad = EffectMath.degToRad(angleDeg)
            val dist = ease * maxRadius
            val cx = touchX + cos(rad) * dist
            val cy = touchY + sin(rad) * dist
            val half = (4.8f * (1f - p * 0.45f)) * density
            val c = colors[(ins.seed + i + 1).mod(colors.size)]
            fillPaint.color = EffectMath.withAlpha(c, fade * 0.90f)
            val s = canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(angleDeg + p * 260f)
            tempRect.set(-half, -half, half, half)
            canvas.drawRoundRect(tempRect, half * 0.35f, half * 0.35f, fillPaint)
            canvas.restoreToCount(s)
        }
    }

    private fun drawKeyBlob(
        canvas: Canvas,
        ins: KeyEffectInstance,
        keyRect: RectF,
        touchX: Float,
        touchY: Float,
        p: Float,
        density: Float,
    ) {
        val colors = ins.colors
        val fade = (1f - p * p).coerceIn(0f, 1f)
        val baseR = maxOf(keyRect.width(), keyRect.height()) * 0.58f
        fillPaint.color = 0xFFFFFFFF.toInt()
        for (i in 0 until 3) {
            val angle = EffectMath.degToRad(ins.seed * 60f + i * 120f + p * 110f)
            val drift = 10f * density * sin((p * PI).toFloat())
            val cx = touchX + cos(angle) * drift
            val cy = touchY + sin(angle) * drift
            val color = colors[(ins.seed + i).mod(colors.size)]
            val shader = unitRadial(radialFade10, color, FADE_FROM_10)
            fillPaint.shader = shader
            fillPaint.alpha = (fade * 0.65f * 255f).toInt().coerceIn(0, 255)
            placeUnitShader(shader, cx, cy, baseR)
            canvas.drawCircle(cx, cy, baseR, fillPaint)
        }
        fillPaint.shader = null
        fillPaint.alpha = 255
    }

    private fun drawKeyBlobSpread(
        canvas: Canvas,
        ins: KeyEffectInstance,
        keyRect: RectF,
        touchX: Float,
        touchY: Float,
        p: Float,
    ) {
        val colors = ins.colors
        val c1 = colors[ins.seed.mod(colors.size)]
        val c2 = colors[(ins.seed + 1).mod(colors.size)]
        val maxR = hypot(keyRect.width().toDouble(), keyRect.height().toDouble()).toFloat() * 0.85f
        val r = (maxR * EffectMath.easeOutCubic(p)).coerceAtLeast(4f)
        val fade = (1f - p).coerceIn(0f, 1f)
        fillPaint.color = 0xFFFFFFFF.toInt()
        val shader = dualRadial(c1, c2)
        fillPaint.shader = shader
        fillPaint.alpha = (fade * 255f).toInt().coerceIn(0, 255)
        placeUnitShader(shader, touchX, touchY, r)
        canvas.drawCircle(touchX, touchY, r, fillPaint)
        fillPaint.shader = null
        fillPaint.alpha = 255
    }

    private fun drawKeyOutline(
        canvas: Canvas,
        ins: KeyEffectInstance,
        keyRect: RectF,
        cornerRadiusPx: Float,
        p: Float,
        density: Float,
    ) {
        val colors = ins.colors
        val fade = (1f - p).coerceIn(0f, 1f)
        // 渐变颜色固定不带淡出，淡出全压在 paint 的 alpha 上
        val fadeAlpha = fade * fade
        val sweep = sweepForKey(colors)
        shaderMatrix.reset()
        shaderMatrix.postRotate(p * 360f + ins.seed * 50f)
        shaderMatrix.postTranslate(keyRect.centerX(), keyRect.centerY())
        sweep.setLocalMatrix(shaderMatrix)

        val inset = 1.5f * density
        tempRect.set(
            keyRect.left + inset,
            keyRect.top + inset,
            keyRect.right - inset,
            keyRect.bottom - inset,
        )
        val r = (cornerRadiusPx - inset).coerceAtLeast(2f * density)

        glowPaint.shader = sweep
        glowPaint.strokeWidth = 5.5f * density
        glowPaint.alpha = (fadeAlpha * 120f).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(tempRect, r, r, glowPaint)

        strokePaint.shader = sweep
        strokePaint.strokeWidth = 2.4f * density
        strokePaint.alpha = (fadeAlpha * 250f).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(tempRect, r, r, strokePaint)
    }

    /**
     * 贴图效果：在触点位置弹入一张 emoji 或自选图片，背后垫一层同色调淡光。
     */
    private fun drawKeySticker(
        canvas: Canvas,
        ins: KeyEffectInstance,
        keyRect: RectF,
        touchX: Float,
        touchY: Float,
        p: Float,
        density: Float,
        scale: Float = 1f,
    ) {
        val sticker = ins.sticker ?: return
        if (sticker.isEmpty()) return

        // 弹入带一点过冲，后半程淡出
        val pop = if (p < 0.18f) {
            0.55f + 0.55f * (p / 0.18f)
        } else {
            1.10f - 0.14f * ((p - 0.18f) / 0.82f)
        }
        val fade = if (p < 0.62f) 1f else ((1f - p) / 0.38f).coerceIn(0f, 1f)
        val tiltDeg = EffectMath.tiltDeg(ins.seed, 18f)
        val base = minOf(keyRect.width(), keyRect.height()) * 0.66f * scale.coerceIn(0.1f, 2.5f)
        val size = base * pop

        val glowColor = ins.colors[ins.seed.mod(ins.colors.size)]
        val glowRadius = size * 0.62f
        if (glowRadius > 1f) {
            val shader = unitRadial(radialEven, glowColor, FADE_FROM_0)
            fillPaint.shader = shader
            fillPaint.alpha = (fade * 0.45f * 255f).toInt().coerceIn(0, 255)
            placeUnitShader(shader, touchX, touchY, glowRadius)
            canvas.drawCircle(touchX, touchY, glowRadius, fillPaint)
            fillPaint.shader = null
            fillPaint.alpha = 255
        }

        val saveCount = canvas.save()
        canvas.translate(touchX, touchY)
        canvas.rotate(tiltDeg)
        val emoji = sticker.emoji
        val imagePath = sticker.imagePath
        if (!emoji.isNullOrEmpty()) {
            stickerPaint.alpha = (fade * 255f).toInt().coerceIn(0, 255)
            stickerPaint.textSize = size
            val fm = stickerPaint.fontMetrics
            canvas.drawText(emoji, 0f, -(fm.ascent + fm.descent) * 0.5f, stickerPaint)
        } else if (!imagePath.isNullOrEmpty()) {
            val bitmap = stickerBitmap(imagePath)
            if (bitmap != null && bitmap.height > 0) {
                // 按原图比例塞进 size 见方的框里
                val aspect = bitmap.width.toFloat() / bitmap.height.toFloat()
                val halfW = if (aspect >= 1f) size * 0.5f else size * 0.5f * aspect
                val halfH = if (aspect >= 1f) size * 0.5f / aspect else size * 0.5f
                tempRect.set(-halfW, -halfH, halfW, halfH)
                stickerPaint.alpha = (fade * 255f).toInt().coerceIn(0, 255)
                canvas.drawBitmap(bitmap, null, tempRect, stickerPaint)
            }
        }
        canvas.restoreToCount(saveCount)
        stickerPaint.alpha = 255
    }

    /** 自选贴图的位图，首次用到时按最长边 256px 采样解码。 */
    private fun stickerBitmap(path: String): Bitmap? = stickerBitmaps.getOrPut(path) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / sample > STICKER_TARGET_PX ||
                bounds.outHeight / sample > STICKER_TARGET_PX
            ) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    private companion object {
        /** 径向渐变的色标，起点越靠后，亮心越集中。 */
        val FADE_FROM_0 = floatArrayOf(0f, 1f)
        val FADE_FROM_10 = floatArrayOf(0.1f, 1f)
        val FADE_FROM_15 = floatArrayOf(0.15f, 1f)

        /** 四色流光边框各角的相对不透明度，整体淡出由 paint 的 alpha 控制。 */
        val BOARD_EDGE_ALPHAS = intArrayOf(242, 242, 51, 242)
        val KEY_EDGE_ALPHAS = intArrayOf(242, 242, 63, 242)

        /** 自选贴图解压时的目标边长。 */
        const val STICKER_TARGET_PX = 256
    }
}
