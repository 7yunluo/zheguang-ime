// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.yunluo.zheguang.core.ToolMenuLayout
import dev.yunluo.zheguang.imeview.KeyboardSkin
import dev.yunluo.zheguang.imeview.applyToTextView

/** 工具页与键盘选择页共用的圆形入口网格。 */
@SuppressLint("ViewConstructor")
internal class PanelEntryGrid(
    context: Context,
    private val skin: KeyboardSkin,
    /** 紧凑排布：圆更小、行更紧，定制工具栏那种要挤下更多行的地方用。 */
    private val compact: Boolean = false,
) : LinearLayout(context) {

    /** 网格里的一个入口。 */
    data class Entry(
        val id: String,
        val label: String,
        val iconRes: Int = 0,
        val selected: Boolean = false,
        /** 圆形入口里显示的文字，非空时替代图标。 */
        val circleText: String = "",
    )

    /** 点击入口时触发，带上入口圆心的窗口坐标。 */
    var onEntryClick: (Entry, Int, Int) -> Unit = { _, _, _ -> }

    private val grid = LinearLayout(context).apply { orientation = VERTICAL }
    private var entries: List<Entry> = emptyList()
    private var columns = 0

    /** id 到格子视图，飞回动画要拿它的位置。 */
    private val cells = HashMap<String, View>()

    init {
        orientation = VERTICAL
        // 入口贴着面板顶部往下排，多出来的高度留在底部
        gravity = Gravity.TOP
        setPadding(dp(12), dp(4), dp(12), dp(12))
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** 填入入口并按当前宽度重排。 */
    fun submit(items: List<Entry>) {
        entries = items
        rebuild()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val available = w - paddingLeft - paddingRight
        val next = ToolMenuLayout.columnsFor(available, resources.displayMetrics.density)
        if (next != columns) {
            columns = next
            // 布局过程中不能直接改子视图，推迟到下一帧
            post { rebuild() }
        }
    }

    /** 某个入口在窗口里的中心点，找不到时返回 false。 */
    fun windowCenterOf(id: String, out: IntArray): Boolean {
        val cell = cells[id] ?: return false
        if (cell.width <= 0) return false
        val location = IntArray(2)
        cell.getLocationInWindow(location)
        out[0] = location[0] + cell.width / 2
        out[1] = location[1] + cell.height / 2
        return true
    }

    private fun rebuild() {
        grid.removeAllViews()
        cells.clear()
        if (columns <= 0) return
        entries.chunked(columns).forEachIndexed { rowIndex, rowEntries ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (index in 0 until columns) {
                val entry = rowEntries.getOrNull(index)
                // 末行不满时用空位占住，保持列对齐
                val cell = if (entry == null) {
                    View(context)
                } else {
                    buildEntry(entry).also { cells[entry.id] = it }
                }
                row.addView(cell, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            grid.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = if (rowIndex == 0) 0 else dp(rowGapDp())
                },
            )
        }
    }

    private fun buildEntry(entry: Entry): View {
        val entryView = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            isFocusable = true
        }
        val circle = FrameLayout(context).apply {
            background = panelCircleBackground(
                context = context,
                normalColor = skin.panelCardColor(),
                pressedColor = skin.panelCardPressedColor(),
                strokeColor = if (entry.selected) skin.candidateHighlight else skin.keyStroke,
            )
            // 点击落在整个格子上，圆形底要跟着父级的按下态变色
            isDuplicateParentStateEnabled = true
        }
        if (entry.circleText.isNotEmpty()) {
            circle.addView(
                TextView(context).apply {
                    text = entry.circleText
                    skin.applyToTextView(this, if (compact) CIRCLE_TEXT_COMPACT_SP else CIRCLE_TEXT_SP)
                    setTextColor(if (entry.selected) skin.candidateHighlight else skin.keyText)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                ),
            )
        } else {
            circle.addView(
                ImageView(context).apply {
                    setImageResource(entry.iconRes)
                    panelTint(if (entry.selected) skin.candidateHighlight else skin.toolIcon)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(dp(iconDp()), dp(iconDp()), Gravity.CENTER),
            )
        }
        entryView.setOnClickListener {
            val location = IntArray(2)
            circle.getLocationInWindow(location)
            onEntryClick(entry, location[0] + circle.width / 2, location[1] + circle.height / 2)
        }
        entryView.addView(circle, LayoutParams(dp(circleDp()), dp(circleDp())))
        entryView.addView(
            TextView(context).apply {
                text = entry.label
                skin.applyToTextView(this, if (compact) LABEL_COMPACT_SP else LABEL_SP)
                setTextColor(if (entry.selected) skin.candidateHighlight else skin.keyText)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(if (compact) LABEL_GAP_COMPACT_DP else LABEL_GAP_DP)
            },
        )
        return entryView
    }

    private fun dp(value: Int): Int = context.panelDp(value)

    private fun circleDp(): Int = if (compact) CIRCLE_COMPACT_DP else CIRCLE_DP

    private fun iconDp(): Int = if (compact) CIRCLE_ICON_COMPACT_DP else CIRCLE_ICON_DP

    private fun rowGapDp(): Int = if (compact) ROW_GAP_COMPACT_DP else ROW_GAP_DP

    private companion object {
        /** 圆形入口直径。 */
        const val CIRCLE_DP = 56
        const val CIRCLE_COMPACT_DP = 44

        /** 圆内图标大小。 */
        const val CIRCLE_ICON_DP = 24
        const val CIRCLE_ICON_COMPACT_DP = 20

        /** 圆内文字字号。 */
        const val CIRCLE_TEXT_SP = 24f
        const val CIRCLE_TEXT_COMPACT_SP = 18f

        /** 圆内文字的标签字号。 */
        const val LABEL_SP = 11f
        const val LABEL_COMPACT_SP = 10f

        /** 圆形与文字的间距。 */
        const val LABEL_GAP_DP = 8
        const val LABEL_GAP_COMPACT_DP = 5

        /** 行间距。 */
        const val ROW_GAP_DP = 18
        const val ROW_GAP_COMPACT_DP = 12
    }
}
