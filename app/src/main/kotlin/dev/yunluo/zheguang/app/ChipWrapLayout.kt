// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.view.ViewGroup

/** 子视图按各自宽度排成行，一行放不下就换行。 */
class ChipWrapLayout(context: Context) : ViewGroup(context) {

    private val rowGap = context.panelDp(ROW_GAP_DP)
    private val columnGap = context.panelDp(COLUMN_GAP_DP)

    /** 落在哪个子视图上，没压到任何一个时是 -1。 */
    fun indexAt(x: Float, y: Float): Int {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility != VISIBLE) continue
            if (x >= child.left && x <= child.right && y >= child.top && y <= child.bottom) return index
        }
        return -1
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = availableWidth(MeasureSpec.getSize(widthMeasureSpec))
        val childWidth = MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST)
        val childHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var x = 0
        var rowHeight = 0
        var usedHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            child.measure(childWidth, childHeight)
            if (x > 0 && x + child.measuredWidth > available) {
                usedHeight += rowHeight + rowGap
                x = 0
                rowHeight = 0
            }
            x += child.measuredWidth + columnGap
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
        usedHeight += rowHeight
        setMeasuredDimension(
            resolveSize(available + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(usedHeight + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val available = availableWidth(r - l)
        var x = paddingLeft
        var y = paddingTop
        var rowHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == GONE) continue
            if (x > paddingLeft && x - paddingLeft + child.measuredWidth > available) {
                x = paddingLeft
                y += rowHeight + rowGap
                rowHeight = 0
            }
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            x += child.measuredWidth + columnGap
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
    }

    private fun availableWidth(total: Int): Int =
        (total - paddingLeft - paddingRight).coerceAtLeast(1)

    private companion object {

        /** 行间距与词格间距。 */
        const val ROW_GAP_DP = 4
        const val COLUMN_GAP_DP = 2
    }
}
