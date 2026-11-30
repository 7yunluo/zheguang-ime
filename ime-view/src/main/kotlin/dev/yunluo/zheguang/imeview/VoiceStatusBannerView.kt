package dev.yunluo.zheguang.imeview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.max

/**
 * 任意键盘长按空格进入语音时，覆盖在顶部候选/工具条位置的实时状态横幅。
 *
 * 展示麦克风状态、实时音量波形、取消提示以及当前识别片段。
 */
class VoiceStatusBannerView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val pillRect = RectF()
    private val barRect = RectF()

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f * density
    }

    private var skin: KeyboardSkin = KeyboardSkin.darkGlass()
    private var statusText: String = "正在聆听 · 上滑取消"
    private var previewText: String = ""
    private var cancelPending = false
    private var finishing = false
    private var smoothed = 0f
    private val waveHistory = FloatArray(WAVE_BARS) { 0.15f }
    private var waveCursor = 0

    private val micDrawable: Drawable? =
        ContextCompat.getDrawable(context, R.drawable.ic_mic)?.mutate()

    fun applySkin(newSkin: KeyboardSkin) {
        if (skin == newSkin) return
        skin = newSkin
        invalidate()
    }

    fun updateState(
        status: String,
        preview: String = "",
        cancel: Boolean = false,
        finishing: Boolean = false,
    ) {
        this.statusText = status
        this.previewText = preview
        this.cancelPending = cancel
        this.finishing = finishing
        invalidate()
    }

    fun setAmplitude(level: Float) {
        smoothed = smoothed * 0.45f + level.coerceIn(0f, 1f) * 0.55f
        waveHistory[waveCursor] = max(0.15f, smoothed)
        waveCursor = (waveCursor + 1) % WAVE_BARS
        if (!finishing && !cancelPending) invalidate()
    }

    fun reset() {
        statusText = "正在聆听 · 上滑取消"
        previewText = ""
        cancelPending = false
        finishing = false
        smoothed = 0f
        waveHistory.fill(0.15f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val padH = 10f * density
        val padV = 6f * density
        pillRect.set(padH, padV, width - padH, height - padV)

        val bg = if (cancelPending) 0xFFD93025.toInt() else skin.accentKey
        val fg = if (ColorUtils.calculateLuminance(bg) < 0.45) Color.WHITE else 0xFF1A1A1A.toInt()

        pillPaint.color = bg
        val radius = pillRect.height() * 0.5f
        canvas.drawRoundRect(pillRect, radius, radius, pillPaint)

        var cursorX = pillRect.left + 14f * density
        val centerY = pillRect.centerY()

        val iconSize = (18f * density).toInt()
        micDrawable?.let { icon ->
            icon.setTint(fg)
            icon.setBounds(
                cursorX.toInt(),
                (centerY - iconSize * 0.5f).toInt(),
                (cursorX + iconSize).toInt(),
                (centerY + iconSize * 0.5f).toInt(),
            )
            icon.draw(canvas)
        }
        cursorX += iconSize + 10f * density

        if (!cancelPending && !finishing) {
            val barW = 2.5f * density
            val barGap = 2.5f * density
            val maxH = (pillRect.height() * 0.55f).coerceAtLeast(10f * density)
            wavePaint.color = ColorUtils.setAlphaComponent(fg, 230)
            for (i in 0 until WAVE_BARS) {
                val sample = waveHistory[(waveCursor + i) % WAVE_BARS]
                val h = (3f * density + sample * maxH).coerceAtMost(maxH)
                barRect.set(cursorX, centerY - h * 0.5f, cursorX + barW, centerY + h * 0.5f)
                canvas.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, wavePaint)
                cursorX += barW + barGap
            }
            cursorX += 8f * density
        }

        val display = if (previewText.isNotEmpty() && !cancelPending) {
            previewText
        } else {
            statusText
        }
        val availableWidth = (pillRect.right - 14f * density - cursorX).coerceAtLeast(1f)
        textPaint.color = fg
        textPaint.textSize = (13.5f * skin.fontScale.coerceIn(0.85f, 1.2f)) * density
        textPaint.typeface = skin.typeface()
        val ellipsized = TextUtils.ellipsize(display, android.text.TextPaint(textPaint), availableWidth, TextUtils.TruncateAt.START)
        val fm = textPaint.fontMetrics
        val baseline = centerY - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(ellipsized, 0, ellipsized.length, cursorX, baseline, textPaint)
    }

    private companion object {
        const val WAVE_BARS = 7
    }
}
