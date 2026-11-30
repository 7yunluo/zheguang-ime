// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.TextView

/** 预编辑胶囊：在文字里多画一条编辑光标。 */
class PreeditBubbleView(context: Context) : TextView(context) {

    private val density = resources.displayMetrics.density
    private val caretWidth = CARET_WIDTH_DP * density
    private val caretPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var caretShown = true

    private val blink = object : Runnable {
        override fun run() {
            if (caretIndex < 0) return
            caretShown = !caretShown
            invalidate()
            postDelayed(this, BLINK_MS)
        }
    }

    /** 光标在显示文字里的位置；-1 表示不编辑、不画光标。 */
    var caretIndex: Int = -1
        set(value) {
            if (field == value) return
            field = value
            caretShown = true
            removeCallbacks(blink)
            if (value >= 0) postDelayed(blink, BLINK_MS)
            invalidate()
        }

    /** 光标颜色。 */
    var caretColor: Int = 0
        set(value) {
            if (field == value) return
            field = value
            caretPaint.color = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val at = caretIndex
        if (at < 0 || !caretShown) return
        val layout = layout ?: return
        val pos = at.coerceIn(0, layout.text.length)
        val line = layout.getLineForOffset(pos)
        // 光标画在加宽的字距中间，左右都留出同样的空隙
        val gap = paint.textSize * paint.letterSpacing / 2f
        val half = caretWidth / 2f
        // 光标贴着字走，贴边时夹进胶囊里面
        val center = (totalPaddingLeft + layout.getPrimaryHorizontal(pos) - gap)
            .coerceIn(paddingLeft + half, width - paddingRight - half)
        val top = totalPaddingTop + layout.getLineTop(line) + CARET_PADDING_DP * density
        val bottom = totalPaddingTop + layout.getLineBottom(line) - CARET_PADDING_DP * density
        if (bottom <= top) return
        canvas.drawRoundRect(center - half, top, center + half, bottom, half, half, caretPaint)
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(blink)
        super.onDetachedFromWindow()
    }

    private companion object {
        /** 光标闪烁的间隔。 */
        const val BLINK_MS = 480L

        /** 光标宽度，与胶囊上下留出的空隙。 */
        const val CARET_WIDTH_DP = 2.5f
        const val CARET_PADDING_DP = 2.5f
    }
}
