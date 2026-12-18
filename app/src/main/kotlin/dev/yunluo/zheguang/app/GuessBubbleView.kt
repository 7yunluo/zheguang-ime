// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import dev.yunluo.zheguang.core.ThemeTokens
import dev.yunluo.zheguang.imeview.KeyboardSkin

/**
 * 手机端「智能预测」右上角悬浮气泡：
 *
 * 与左侧 [PreeditBubbleView] 同排对齐在键盘顶边预留区最右侧，前缀为大脑描线图标，点击即可整句上屏。
 */
class GuessBubbleView(context: Context) : TextView(context) {

    private val density = resources.displayMetrics.density
    private val brainIcon = BrainOutlineDrawable()
    private var badgeColor: Int = 0
    private var bodyColor: Int = 0
    private var currentGuess: String = ""

    init {
        setPadding((9 * density).toInt(), 0, (10 * density).toInt(), 0)
        compoundDrawablePadding = (4.5f * density).toInt()
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isClickable = true
        isFocusable = false
        visibility = View.GONE
        clipToOutline = true
    }

    /** 跟随当前皮肤与圆角更新气泡外观。 */
    fun applyStyle(tokens: ThemeTokens, skin: KeyboardSkin, cornerRadiusPx: Float) {
        badgeColor = tokens.candidateHighlight
        bodyColor = tokens.keyText
        typeface = skin.typeface()
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f * skin.fontScale)
        setTextColor(bodyColor)
        val iconPx = (15.5f * skin.fontScale * density).toInt().coerceIn(
            (13 * density).toInt(),
            (22 * density).toInt(),
        )
        brainIcon.setStrokeColor(badgeColor)
        brainIcon.setBounds(0, 0, iconPx, iconPx)
        setCompoundDrawablesRelative(brainIcon, null, null, null)
        background = GradientDrawable().apply {
            cornerRadius = cornerRadiusPx
            setColor((tokens.keyBackground and 0x00FFFFFF) or 0xFF000000.toInt())
            // 使用主题强调色做浅描边，一眼区分于左侧预编辑拼音胶囊
            val strokeColor = (tokens.candidateHighlight and 0x00FFFFFF) or 0x7A000000
            setStroke((1.1f * density).toInt().coerceAtLeast(1), strokeColor)
        }
        if (currentGuess.isNotEmpty()) {
            renderGuess(currentGuess)
        }
        invalidateOutline()
    }

    /** 展示一条预测整句，带轻淡入动效。 */
    fun showGuess(text: String) {
        if (text.isEmpty()) {
            hideGuess()
            return
        }
        val wasHidden = visibility != View.VISIBLE
        currentGuess = text
        renderGuess(text)
        contentDescription = "智能预测：$text"
        visibility = View.VISIBLE
        animate().cancel()
        if (wasHidden) {
            alpha = 0f
            animate().alpha(1f).setDuration(FADE_IN_MS).start()
        } else {
            alpha = 1f
        }
    }

    /** 收起预测气泡。 */
    fun hideGuess() {
        animate().cancel()
        currentGuess = ""
        text = ""
        alpha = 1f
        visibility = View.GONE
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> alpha = PRESSED_ALPHA
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> alpha = 1f
        }
        return super.onTouchEvent(event)
    }

    private fun renderGuess(guess: String) {
        setTextColor(bodyColor)
        text = guess
    }

    /** 24×24 规范坐标的大脑描线矢量图标，与桌面端和设置页统一。 */
    private class BrainOutlineDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path().apply {
            // 中缝
            moveTo(12.0f, 5.5f)
            lineTo(12.0f, 18.2f)
            // 左半球
            moveTo(12.0f, 5.5f)
            cubicTo(12.0f, 3.3f, 9.0f, 2.5f, 7.2f, 4.0f)
            cubicTo(5.8f, 4.0f, 4.5f, 5.3f, 4.8f, 7.0f)
            cubicTo(3.0f, 7.7f, 2.4f, 10.2f, 3.8f, 12.0f)
            cubicTo(2.5f, 13.7f, 3.3f, 16.5f, 5.4f, 17.0f)
            cubicTo(5.6f, 19.3f, 8.0f, 20.6f, 10.2f, 19.8f)
            cubicTo(11.2f, 19.5f, 12.0f, 18.8f, 12.0f, 18.0f)
            // 右半球
            moveTo(12.0f, 5.5f)
            cubicTo(12.0f, 3.3f, 15.0f, 2.5f, 16.8f, 4.0f)
            cubicTo(18.2f, 4.0f, 19.5f, 5.3f, 19.2f, 7.0f)
            cubicTo(21.0f, 7.7f, 21.6f, 10.2f, 20.2f, 12.0f)
            cubicTo(21.5f, 13.7f, 20.7f, 16.5f, 18.6f, 17.0f)
            cubicTo(18.4f, 19.3f, 16.0f, 20.6f, 13.8f, 19.8f)
            cubicTo(12.8f, 19.5f, 12.0f, 18.8f, 12.0f, 18.0f)
            // 脑沟回描线
            moveTo(12.0f, 9.2f)
            cubicTo(10.2f, 9.2f, 9.0f, 8.2f, 8.4f, 6.8f)
            moveTo(6.2f, 12.5f)
            cubicTo(7.8f, 12.5f, 9.0f, 13.5f, 9.2f, 15.2f)
            moveTo(12.0f, 9.2f)
            cubicTo(13.8f, 9.2f, 15.0f, 8.2f, 15.6f, 6.8f)
            moveTo(17.8f, 12.5f)
            cubicTo(16.2f, 12.5f, 15.0f, 13.5f, 14.8f, 15.2f)
        }

        fun setStrokeColor(color: Int) {
            paint.color = color
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val size = minOf(b.width(), b.height()).toFloat()
            if (size <= 0.5f) return
            val scale = size / 24f
            val ox = b.left + (b.width() - size) * 0.5f
            val oy = b.top + (b.height() - size) * 0.5f
            paint.strokeWidth = 1.85f
            canvas.save()
            canvas.translate(ox, oy)
            canvas.scale(scale, scale)
            canvas.drawPath(path, paint)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private companion object {
        const val FADE_IN_MS = 120L
        const val PRESSED_ALPHA = 0.72f
    }
}
