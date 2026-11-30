// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.min

/** 纠错候选的角标：一块斜放的橡皮，左下是橡皮头，下面一条擦痕。 */
class CorrectionBadgeDrawable(color: Int) : Drawable() {

    var color: Int = color
        set(value) {
            if (field == value) return
            field = value
            invalidateSelf()
        }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val body = RectF()
    private val tip = RectF()

    override fun draw(canvas: Canvas) {
        drawAt(canvas, bounds)
    }

    /** 画在 [area] 里，候选条这种自绘视图直接调。 */
    fun drawAt(canvas: Canvas, area: Rect) {
        val size = min(area.width(), area.height()).toFloat()
        if (size <= 0f) return
        val stroke = size * 0.11f
        strokePaint.strokeWidth = stroke
        strokePaint.color = color
        fillPaint.color = color

        val centerX = area.exactCenterX()
        val centerY = area.exactCenterY() - size * 0.08f
        val halfWidth = size * 0.4f
        val halfHeight = size * 0.19f
        val radius = halfHeight * 0.45f
        body.set(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
        tip.set(body.left, body.top, body.left + halfWidth * 0.8f, body.bottom)

        canvas.save()
        canvas.rotate(-45f, centerX, centerY)
        canvas.drawRoundRect(tip, radius, radius, fillPaint)
        canvas.drawRoundRect(body, radius, radius, strokePaint)
        canvas.restore()

        val baseline = area.bottom - stroke / 2f
        canvas.drawLine(centerX - size * 0.05f, baseline, area.right - stroke / 2f, baseline, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        fillPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
