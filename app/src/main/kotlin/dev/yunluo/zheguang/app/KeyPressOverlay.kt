// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import dev.yunluo.zheguang.core.KeyRect

/** 绘制手势按键的按下高亮。 */
@SuppressLint("ViewConstructor")
class KeyPressOverlay(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var visible = false

    var cornerRadius: Float = 10f * resources.displayMetrics.density
        set(value) {
            field = value
            invalidate()
        }

    var color: Int = 0x5CFFFFFF
        set(value) {
            field = value
            invalidate()
        }

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(key: KeyRect?) {
        visible = key != null
        if (key != null) {
            rect.set(key.left, key.top, key.right, key.bottom)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!visible) return
        paint.color = color
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
    }
}
