// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.yunluo.zheguang.core.KeyStyleIds
import dev.yunluo.zheguang.imeview.KeyboardSkin
import dev.yunluo.zheguang.imeview.applyToTextView
import dev.yunluo.zheguang.imeview.keySurfaceStyle

/** 九键与数字页左侧的符号条：可以上下滚动，点一下上屏。 */
@SuppressLint("ViewConstructor")
class NinePunctStripView(context: Context) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val scroll = ScrollView(context)
    private val list = LinearLayout(context)
    private var shown: List<String> = emptyList()
    private var skin: KeyboardSkin? = null
    private var visibleCells = DEFAULT_VISIBLE_CELLS

    /** 点中某一项时的回调。 */
    var onPick: (String) -> Unit = {}

    init {
        list.orientation = LinearLayout.VERTICAL
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** 填入符号列表；[visibleCells] 是一屏正好放几个，内容、皮肤与格数都没变时保留已经滚到的位置。 */
    fun bind(items: List<String>, skin: KeyboardSkin, visibleCells: Int = DEFAULT_VISIBLE_CELLS) {
        val cellsChanged = visibleCells != this.visibleCells
        this.visibleCells = visibleCells
        if (items == shown && skin == this.skin && !cellsChanged) return
        // 换主题也要重建，格子里的颜色是建的时候写死的
        val itemsChanged = items != shown
        this.skin = skin
        shown = items
        val gap = (skin.keyGapDp * density).toInt().coerceAtLeast(1)
        list.setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
        fillCells()
        if (itemsChanged) scroll.scrollTo(0, 0)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 布局过程中加子视图不一定排得上，挪到下一帧再按真实高度重排
        if (h != oldh && shown.isNotEmpty()) post { fillCells() }
    }

    /** 一排正好放下 [visibleCells] 个，多出来的靠滚动，不留半截。 */
    private fun fillCells() {
        val current = skin ?: return
        list.removeAllViews()
        val gap = (current.keyGapDp * density).toInt().coerceAtLeast(1)
        val cellHeight = cellHeight(gap)
        for (mark in shown) {
            list.addView(
                cell(mark, current),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, cellHeight).apply {
                    bottomMargin = gap
                },
            )
        }
    }

    /** 取整往上凑，让可视区外的第一格正好落在整格之后，不会露出半截。 */
    private fun cellHeight(gap: Int): Int {
        val pad = gap / 2
        val raw = ((height - pad + visibleCells - 1) / visibleCells) - gap
        return raw.coerceAtLeast(dp(MIN_CELL_DP))
    }

    /** 键面和普通按键一样，使用「九键左列」的逐键外观。 */
    private fun cell(mark: String, skin: KeyboardSkin): TextView =
        TextView(context).apply {
            val style = skin.keySurfaceStyle(KeyStyleIds.QUICK_PUNCT, density)
            text = mark
            skin.applyToTextView(this, 16f)
            gravity = Gravity.CENTER
            isSingleLine = true
            setTextColor(style.textColor)
            background = GradientDrawable().apply {
                cornerRadius = skin.cornerRadiusDp * density
                setColor(if (style.showFill) style.fillColor else Color.TRANSPARENT)
                if (style.showBorder && style.borderWidthPx > 0f && Color.alpha(style.borderColor) > 0) {
                    setStroke(style.borderWidthPx.toInt().coerceAtLeast(1), style.borderColor)
                }
            }
            setOnClickListener { onPick(mark) }
        }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        /** 一屏默认正好放几个。 */
        const val DEFAULT_VISIBLE_CELLS = 4

        /** 键高很小时的下限，避免格子被压成一条线。 */
        private const val MIN_CELL_DP = 26
    }
}
