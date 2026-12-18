package dev.yunluo.zheguang.imeview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.max
import kotlin.math.min

/**
 * 精简两行语音键盘中间的大语音键视图。
 *
 * 覆盖在 [KeyAction.VOICE_PAD] 占位区上，支持纯按住说话（按下开始、松手识别、上滑取消），
 * 并在按住期间实时绘制音量波形。键底透明度、描边、圆角、投影、间距与反色规则与 [KeyboardView] 保持一致。
 */
class VoicePadView(context: Context) : View(context) {

    enum class Phase {
        IDLE,
        PREPARING,
        LISTENING,
        FINISHING,
    }

    var onHoldStart: (() -> Unit)? = null
    var onHoldStop: (() -> Unit)? = null
    var onHoldCancel: (() -> Unit)? = null
    var onCancelStateChanged: ((Boolean) -> Unit)? = null
    var onMissingModelTap: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val rect = RectF()
    private val barRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private var skin: KeyboardSkin = KeyboardSkin.darkGlass()
    private var phase: Phase = Phase.IDLE
    private var cancelPending = false
    private var modelReady = false
    private var onlineMode = false
    private var amplitude = 0f
    private var smoothed = 0f
    private val waveHistory = FloatArray(WAVE_BARS) { 0.12f }
    private var waveCursor = 0

    private var pressed = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downY = 0f

    private val micDrawable: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_mic)?.mutate()

    fun applySkin(newSkin: KeyboardSkin) {
        if (skin == newSkin) return
        skin = newSkin
        invalidate()
    }

    fun setModelReady(ready: Boolean, onlineMode: Boolean = false) {
        if (modelReady == ready && this.onlineMode == onlineMode) return
        modelReady = ready
        this.onlineMode = onlineMode
        invalidate()
    }

    fun setPhase(newPhase: Phase) {
        if (phase == newPhase) return
        phase = newPhase
        if (newPhase == Phase.IDLE) {
            cancelPending = false
            amplitude = 0f
            smoothed = 0f
            waveHistory.fill(0.12f)
        }
        invalidate()
    }

    fun setAmplitude(level: Float) {
        amplitude = level.coerceIn(0f, 1f)
        smoothed = smoothed * 0.45f + amplitude * 0.55f
        waveHistory[waveCursor] = max(0.12f, smoothed)
        waveCursor = (waveCursor + 1) % WAVE_BARS
        if (phase == Phase.LISTENING || phase == Phase.PREPARING) {
            invalidate()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                downY = event.getY(0)
                pressed = true
                cancelPending = false
                if (!modelReady) {
                    invalidate()
                    return true
                }
                onHoldStart?.invoke()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!pressed) return false
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                if (!modelReady) return true
                val dy = downY - event.getY(idx)
                val cancelThreshold = max(height * 0.65f, 44f * density)
                val nextCancel = dy >= cancelThreshold
                if (nextCancel != cancelPending) {
                    cancelPending = nextCancel
                    onCancelStateChanged?.invoke(cancelPending)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!pressed) return false
                pressed = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                if (!modelReady) {
                    val idx = event.actionIndex
                    val y = event.getY(idx)
                    val x = event.getX(idx)
                    if (x in 0f..width.toFloat() && y in 0f..height.toFloat()) {
                        onMissingModelTap?.invoke()
                    }
                    invalidate()
                    return true
                }
                if (cancelPending) {
                    cancelPending = false
                    onHoldCancel?.invoke()
                } else {
                    onHoldStop?.invoke()
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (!pressed) return false
                pressed = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                cancelPending = false
                if (modelReady) onHoldCancel?.invoke()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val inset = skin.keyGapDp * density / 2f
        val left = inset
        val top = inset
        val right = width - inset
        val bottom = height - inset
        val cardW = right - left
        val cardH = bottom - top
        if (cardW <= 0f || cardH <= 0f) return

        val corner = min(skin.cornerRadiusDp * density, min(cardW, cardH) * 0.32f)
        val active = phase == Phase.LISTENING || phase == Phase.PREPARING
        val cx = (left + right) * 0.5f
        val cy = (top + bottom) * 0.5f

        canvas.save()
        if (pressed && !active && !cancelPending) {
            canvas.scale(0.965f, 0.965f, cx, cy)
        }

        val fillColor = when {
            cancelPending -> 0xFFD93025.toInt()
            active -> skin.accentKey
            else -> withAlpha(skin.effectiveKeyFill, skin.effectiveKeyFillAlpha)
        }
        val customizedFill = !active && !cancelPending && skin.keyFillColor != 0
        if (skin.showKeyBackground || active || cancelPending) {
            if (skin.showKeyBackground && skin.keyShadowEnabled && Color.alpha(fillColor) > 0 &&
                !active && !cancelPending
            ) {
                shadowPaint.color = if (isDark(skin.keyText)) 0x1A000000 else 0x33000000
                rect.set(left, top + 2f * density, right, bottom + 2f * density)
                canvas.drawRoundRect(rect, corner, corner, shadowPaint)
            }
            fillPaint.color = fillColor
            rect.set(left, top, right, bottom)
            canvas.drawRoundRect(rect, corner, corner, fillPaint)
        }

        if (pressed && !active && !cancelPending &&
            (skin.showKeyBackground || Color.alpha(skin.keyPressed) > 0)
        ) {
            fillPaint.color = skin.keyPressed
            rect.set(left, top, right, bottom)
            canvas.drawRoundRect(rect, corner, corner, fillPaint)
        }

        val borderWidthPx = skin.effectiveKeyBorderWidthDp * density
        val borderColor = withAlpha(skin.effectiveKeyStroke, skin.effectiveKeyBorderAlpha)
        val showBorder = (skin.showKeyBackground || skin.keyBorderColor != 0) &&
            borderWidthPx > 0f && Color.alpha(borderColor) > 0 && !active && !cancelPending
        if (showBorder) {
            val half = borderWidthPx * 0.5f
            strokePaint.strokeWidth = borderWidthPx
            strokePaint.color = borderColor
            rect.set(left + half, top + half, right - half, bottom - half)
            canvas.drawRoundRect(rect, corner, corner, strokePaint)
        }

        val paintedFill = when {
            active || cancelPending -> null
            customizedFill || Color.alpha(fillColor) < 255 -> over(fillColor, skin.effectiveBackdrop)
            else -> null
        }
        val fg = when {
            cancelPending || active -> contrastColor(fillColor)
            skin.hasCustomFontColor -> withAlpha(skin.fontColor, Color.alpha(skin.keyText))
            paintedFill != null -> contrastColor(paintedFill)
            else -> skin.keyText
        }

        if (active && !cancelPending) {
            val barWidth = 3.5f * density
            val barGap = 4f * density
            val totalWaveW = WAVE_BARS * barWidth + (WAVE_BARS - 1) * barGap
            var bx = cx - totalWaveW * 0.5f
            val maxBarH = (cardH * 0.34f).coerceIn(14f * density, 30f * density)
            val waveCenterY = cy - 9f * density
            wavePaint.color = ColorUtils.setAlphaComponent(fg, 230)
            for (i in 0 until WAVE_BARS) {
                val sample = waveHistory[(waveCursor + i) % WAVE_BARS]
                val barH = (4f * density + sample * maxBarH).coerceAtMost(maxBarH)
                barRect.set(bx, waveCenterY - barH * 0.5f, bx + barWidth, waveCenterY + barH * 0.5f)
                canvas.drawRoundRect(barRect, barWidth * 0.5f, barWidth * 0.5f, wavePaint)
                bx += barWidth + barGap
            }
        } else {
            val iconSize = (26f * density).toInt()
            val iconTop = (cy - iconSize * 0.72f).toInt()
            micDrawable?.let { icon ->
                icon.setTint(fg)
                icon.setBounds(
                    (cx - iconSize * 0.5f).toInt(),
                    iconTop,
                    (cx + iconSize * 0.5f).toInt(),
                    iconTop + iconSize,
                )
                icon.draw(canvas)
            }
        }

        val label = when {
            !modelReady -> if (onlineMode) "点此配置在线语音" else "点此下载语音模型"
            cancelPending -> "松手取消"
            phase == Phase.PREPARING -> "正在准备…"
            phase == Phase.LISTENING -> "松手识别 · 上滑取消"
            phase == Phase.FINISHING -> "识别中…"
            else -> "按住说话"
        }
        textPaint.color = ColorUtils.setAlphaComponent(fg, if (active || cancelPending) 245 else 210)
        textPaint.textSize = (12.5f * skin.fontScale.coerceIn(0.85f, 1.2f)) * density
        textPaint.typeface = skin.typeface()
        val labelY = cy + 20f * density
        canvas.drawText(label, cx, labelY, textPaint)
        canvas.restore()
    }

    private fun isDark(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b < 128f
    }

    private fun contrastColor(color: Int): Int =
        if (isDark(color)) 0xFFFFFFFF.toInt() else 0xFF1B1D21.toInt()

    private fun over(src: Int, dst: Int): Int {
        val sa = Color.alpha(src) / 255f
        val inv = 1f - sa
        return Color.argb(
            255,
            (Color.red(src) * sa + Color.red(dst) * inv).toInt().coerceIn(0, 255),
            (Color.green(src) * sa + Color.green(dst) * inv).toInt().coerceIn(0, 255),
            (Color.blue(src) * sa + Color.blue(dst) * inv).toInt().coerceIn(0, 255),
        )
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val scaled = (Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (scaled shl 24)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private companion object {
        const val WAVE_BARS = 11
    }
}
