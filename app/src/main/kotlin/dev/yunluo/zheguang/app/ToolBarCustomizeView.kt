// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.yunluo.zheguang.core.KeyIcon
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.ToolBarShortcuts
import dev.yunluo.zheguang.imeview.KeyIconRes
import dev.yunluo.zheguang.imeview.KeyboardSkin
import dev.yunluo.zheguang.settings.KeyboardLookSkins
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 定制候选区工具栏：上面一行就是工具栏本身（两端固定的「工具」与「收起」，中间可拖动换位、
 * 点右上角 × 撤回），下面是可以加进去的入口网格，点一个就摆到工具栏末尾。
 */
@SuppressLint("ViewConstructor")
internal class ToolBarCustomizeView(
    context: Context,
    private val skin: KeyboardSkin,
    private val font: KeyboardFont,
    private val toolState: ToolBarShortcuts.State,
    /** 工具栏最左边那颗用不用应用封面图标。 */
    private val appIcon: Boolean,
    ids: List<String>,
    private val callback: Callback,
) : FrameLayout(context) {

    /** 定制面板的回调。 */
    interface Callback {

        /** 入口列表变了，调用方负责存盘并重排键盘。 */
        fun onToolsChanged(ids: List<String>)

        /** 这个操作做不了，给一句提示。 */
        fun onReject(message: String)
    }

    private var tools: List<String> = ToolBarShortcuts.normalize(ids)

    private val strip = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val grid = PanelEntryGrid(context, skin, compact = true).apply {
        onEntryClick = { entry, _, _ -> addTool(entry.id) }
    }

    /** 拖动中的入口序号，-1 表示没在拖。 */
    private var dragIndex = -1

    /** 按下时的窗口横坐标。 */
    private var downX = 0f

    /** 已经越过触摸阈值、真的在拖了。 */
    private var dragging = false

    init {
        setPadding(panelDp(12), panelDp(4), panelDp(12), panelDp(8))
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, panelDp(STRIP_DP)))
        content.addView(
            TextView(context).apply {
                text = "拖动换位置，点 × 收回"
                setTextColor(skin.keyHint)
                font.applyTo(this, HINT_SP)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = panelDp(6)
                bottomMargin = panelDp(2)
            },
        )
        content.addView(
            ScrollView(context).apply {
                isFillViewport = true
                addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f),
        )
        addView(content, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rebind()
    }

    /** 按当前入口列表重画工具栏那一行与下面的网格。 */
    private fun rebind() {
        strip.removeAllViews()
        // 两端固定的两个不算可拖动入口
        strip.addView(
            fixedCell(ToolBarShortcuts.MENU, if (appIcon) KeyIcon.APP else KeyIcon.GRID, "工具"),
            LinearLayout.LayoutParams(0, MATCH_PARENT, 1f),
        )
        tools.forEachIndexed { index, id ->
            strip.addView(
                toolCell(id, index),
                LinearLayout.LayoutParams(0, MATCH_PARENT, 1f),
            )
        }
        strip.addView(
            fixedCell(ToolBarShortcuts.HIDE, KeyIcon.HIDE, "收起"),
            LinearLayout.LayoutParams(0, MATCH_PARENT, 1f),
        )
        grid.submit(
            ToolBarShortcuts.all.map { shortcut ->
                val icon = ToolBarShortcuts.iconOf(shortcut.id, toolState)
                val cellLabel = ToolBarShortcuts.cellLabelOf(shortcut.id, toolState)
                PanelEntryGrid.Entry(
                    id = shortcut.id,
                    label = ToolBarShortcuts.labelOf(shortcut.id, toolState),
                    iconRes = KeyIconRes.of(icon),
                    selected = shortcut.id in tools,
                    circleText = if (icon == null) cellLabel.take(1) else "",
                )
            },
        )
    }

    /** 可拖动的工具：圆形键底，图标居中，右上角一颗 ×。 */
    private fun toolCell(id: String, index: Int): View {
        ToolBarShortcuts.find(id) ?: return View(context)
        val icon = ToolBarShortcuts.iconOf(id, toolState)
        val cellLabel = ToolBarShortcuts.cellLabelOf(id, toolState)
        val ring = circleCell()
        val isText = KeyIconRes.of(icon) == 0
        ring.addView(
            iconView(id, icon, cellLabel),
            if (isText) {
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                )
            } else {
                FrameLayout.LayoutParams(panelDp(ICON_DP), panelDp(ICON_DP), Gravity.CENTER)
            },
        )
        // 叉摆在圆的右上角里面一点，整颗都在圆内，不会被裁
        val close = closeBadge()
        ring.addView(
            close,
            FrameLayout.LayoutParams(panelDp(CLOSE_DP), panelDp(CLOSE_DP), Gravity.TOP or Gravity.END).apply {
                topMargin = panelDp(CLOSE_MARGIN_DP)
                marginEnd = panelDp(CLOSE_MARGIN_DP)
            },
        )
        val cell = wrapCell(ring)
        cell.setOnTouchListener { view, event -> handleDrag(index, view, event) }
        close.setOnClickListener { removeTool(id, cell) }
        return cell
    }

    /** 两端固定的那两个：内置应用图标直接显示透明圆图不套圆环底，其余保持同样的圆底。 */
    private fun fixedCell(toolId: String, icon: KeyIcon, label: String): View {
        val ring = if (icon == KeyIcon.APP) FrameLayout(context) else circleCell()
        val iconSize = if (icon == KeyIcon.APP) RING_DP else ICON_DP
        ring.addView(
            iconView(toolId, icon, label).apply { alpha = 0.35f },
            FrameLayout.LayoutParams(panelDp(iconSize), panelDp(iconSize), Gravity.CENTER),
        )
        return wrapCell(ring)
    }

    /** 键底那个圆，跟真键盘的工具条一样是圆形的。 */
    private fun circleCell(): FrameLayout = FrameLayout(context).apply {
        background = circleDrawable(context, skin.panelCardColor(), skin.keyStroke)
    }

    /** 外面等宽的格子，圆居中；拖动时整格跟手，圆跟着走。 */
    private fun wrapCell(ring: View): FrameLayout = FrameLayout(context).apply {
        isClickable = true
        addView(
            ring,
            FrameLayout.LayoutParams(panelDp(RING_DP), panelDp(RING_DP), Gravity.CENTER),
        )
    }

    /** 图标格：这里只画工具原本的图标（不用用户在外观里换的图），没有就画短标签。 */
    private fun iconView(toolId: String, icon: KeyIcon?, label: String): View {
        val effectiveIcon = icon
        val res = KeyIconRes.of(effectiveIcon)
        if (res != 0) {
            return ImageView(context).apply {
                setImageResource(res)
                // 应用封面图标本身带颜色，不跟着主题图标色
                if (effectiveIcon != KeyIcon.APP) panelTint(skin.toolIcon)
                scaleType = if (effectiveIcon == KeyIcon.APP) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        return TextView(context).apply {
            text = label
            setTextColor(skin.toolIcon)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            font.applyTo(this, if (label.length == 1) 15f else 11f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    /** 撤回按钮：强调色小圆里一个叉。 */
    private fun closeBadge(): View = FrameLayout(context).apply {
        isClickable = true
        background = circleDrawable(context, skin.candidateHighlight, skin.candidateHighlight)
        addView(
            TextView(context).apply {
                text = "×"
                setTextColor(skin.keyboardBackground)
                gravity = Gravity.CENTER
                includeFontPadding = false
                font.applyTo(this, CLOSE_SP)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER),
        )
    }

    /** 格子横向拖动：抬手时按拖过的格数算落到第几个。 */
    @SuppressLint("ClickableViewAccessibility")
    private fun handleDrag(index: Int, view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragIndex = index
                downX = event.rawX
                dragging = false
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragIndex != index) return false
                val dx = event.rawX - downX
                if (!dragging && abs(dx) > TOUCH_SLOP_DP * resources.displayMetrics.density) {
                    dragging = true
                    view.elevation = panelDp(6).toFloat()
                    view.alpha = 0.9f
                }
                if (dragging) {
                    // 跟手但不出这一行：左右各夹到行首与行尾
                    view.translationX = dx.coerceIn(
                        -view.left.toFloat(),
                        (strip.width - view.right).toFloat(),
                    )
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragIndex != index) return false
                dragIndex = -1
                val wasDragging = dragging
                dragging = false
                view.translationX = 0f
                view.elevation = 0f
                view.alpha = 1f
                if (!wasDragging) return true
                val step = cellStep()
                val target = index + (event.rawX - downX) / step
                applyMove(index, target.roundToInt())
                return true
            }
        }
        return false
    }

    /** 每个格子占的宽度，用来把拖动距离换成格数。 */
    private fun cellStep(): Float = strip.width.toFloat() / strip.childCount.coerceAtLeast(1)

    private fun applyMove(from: Int, to: Int) {
        val next = ToolBarShortcuts.move(tools, from, to)
        if (next == tools) return
        tools = next
        callback.onToolsChanged(tools)
        rebind()
    }

    /** 网格里点一个入口：已经在上面就提示，摆满了也提示，否则加到末尾。 */
    private fun addTool(id: String) {
        if (id in tools) {
            callback.onReject("这个已经摆上了")
            return
        }
        if (tools.size >= ToolBarShortcuts.MAX_TOOLS) {
            callback.onReject("工具栏最多放 ${ToolBarShortcuts.MAX_TOOLS} 个")
            return
        }
        val next = ToolBarShortcuts.add(tools, id)
        if (next == tools) return
        tools = next
        callback.onToolsChanged(tools)
        rebind()
    }

    /** 点 × 撤回：图标先飞回下面的网格，再从工具栏里拿掉。 */
    private fun removeTool(id: String, cell: View) {
        val ghost = flightGhost(id, cell)
        tools = ToolBarShortcuts.remove(tools, id)
        callback.onToolsChanged(tools)
        rebind()
        if (ghost != null) post { flyToGrid(ghost, id) }
    }

    /** 按撤回那一格的图标做一个盖在面板上的临时视图，位置对齐原格子。 */
    private fun flightGhost(id: String, cell: View): View? {
        ToolBarShortcuts.find(id) ?: return null
        if (cell.width <= 0) return null
        val icon = ToolBarShortcuts.iconOf(id, toolState)
        val cellLabel = ToolBarShortcuts.cellLabelOf(id, toolState)
        val start = IntArray(2)
        cell.getLocationInWindow(start)
        val mine = IntArray(2)
        getLocationInWindow(mine)
        val isText = KeyIconRes.of(icon) == 0
        val size = panelDp(if (isText) RING_DP else ICON_DP)
        val ghost = iconView(id, icon, cellLabel).apply { alpha = 0.95f }
        addView(ghost, LayoutParams(size, size))
        ghost.x = start[0] - mine[0] + cell.width / 2f - size / 2f
        ghost.y = start[1] - mine[1] + cell.height / 2f - size / 2f
        return ghost
    }

    /** 让临时图标缩着挪到网格里那一格的位置。 */
    private fun flyToGrid(ghost: View, id: String) {
        val target = IntArray(2)
        val known = grid.windowCenterOf(id, target)
        val mine = IntArray(2)
        getLocationInWindow(mine)
        val endX: Float
        val endY: Float
        if (known) {
            endX = target[0] - mine[0] - ghost.width / 2f
            endY = target[1] - mine[1] - ghost.height / 2f
        } else {
            endX = ghost.x
            endY = (grid.top + grid.height / 2f) - ghost.height / 2f
        }
        ghost.animate()
            .x(endX)
            .y(endY)
            .scaleX(0.45f)
            .scaleY(0.45f)
            .alpha(0.15f)
            .setDuration(FLY_MS)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { removeView(ghost) }
            .start()
    }

    private fun panelDp(value: Int): Int = context.panelDp(value)

    private companion object {
        /** 工具栏那一行的高度，跟键盘上的工具条一致。 */
        val STRIP_DP = KeyboardMetricsCalculator.TOOLBAR_HEIGHT_DP.toInt()

        /** 格子里图标的边长。 */
        const val ICON_DP = 18

        /** 撤回叉的直径。 */
        const val CLOSE_DP = 14

        /** 撤回叉离圆边的距离。 */
        const val CLOSE_MARGIN_DP = 0

        /** 撤回叉里叉号的字号。 */
        const val CLOSE_SP = 9f

        /** 提示文字的字号。 */
        const val HINT_SP = 11f

        /** 圆形键底的直径，比工具条矮一圈，留出边距。 */
        val RING_DP = STRIP_DP - 6

        /** 拖动前要越过的距离。 */
        const val TOUCH_SLOP_DP = 6f

        /** 图标飞回的时长。 */
        const val FLY_MS = 260L
    }
}
