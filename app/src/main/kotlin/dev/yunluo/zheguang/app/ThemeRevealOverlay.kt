// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** 主题切换时盖在旧界面上的快照层，按圆形开孔露出下面的新主题。 */
internal class ThemeRevealOverlay(context: Context, private val snapshot: Bitmap) : View(context) {

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val hole = Path()

    var centerX = 0f
    var centerY = 0f

    var radius = 0f
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        hole.reset()
        hole.addCircle(centerX, centerY, radius, Path.Direction.CW)
        canvas.clipOutPath(hole)
        canvas.drawBitmap(snapshot, 0f, 0f, paint)
    }
}
