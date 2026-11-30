// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.yunluo.zheguang.core.ColorContrast
import dev.yunluo.zheguang.core.SymbolCatalog
import dev.yunluo.zheguang.imeview.KeyboardSkin
import dev.yunluo.zheguang.imeview.applyToTextView

/** 符页：左侧分类栏 + 右侧符号网格，两边都能上下滚。 */
@SuppressLint("ViewConstructor")
class PunctuationView(
    context: Context,
    private val skin: KeyboardSkin,
    /** 页面背后背景图的实际颜色，0 表示没有背景图。 */
    private val wallpaperBackdrop: Int = 0,
    /** 「常用」里已经记下的用过的符号，新的在前。 */
    recents: List<String> = emptyList(),
    private val callback: Callback,
) : LinearLayout(context) {

    /** 符页回调。 */
    interface Callback {

        /** 输入一个符号。 */
        fun onSymbol(text: String)

        /** 返回键盘。 */
        fun onBack()

        /** 锁定状态变化。 */
        fun onLockChanged(locked: Boolean)
    }

    private data class Page(val id: String, val title: String, val symbols: List<String>)

    private val glyphPaint = Paint()

    /** 本机字体画得出来的分类，侧栏只列这些。 */
    private val pages: List<Page> = SymbolCatalog.categories
        .map { Page(it.id, it.title, it.symbols.filter(::hasGlyph)) }
        .filter { it.id == SymbolCatalog.COMMON_ID || it.symbols.isNotEmpty() }

    private val recent = recents.toMutableList()

    private val categoryButtons = ArrayList<TextView>()
    private val grid = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(GRID_PADDING_DP), dp(GRID_PADDING_DP), dp(GRID_PADDING_DP), dp(GRID_PADDING_DP))
    }
    private val gridScroll = ScrollView(context).apply {
        isFillViewport = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private lateinit var lockButton: LinearLayout
    private lateinit var lockIcon: ImageView
    private lateinit var lockLabel: TextView
    private var pageIndex = 0

    /** 网格一行几格，按页面宽度定。 */
    private var columns = MIN_COLUMNS

    var isLocked: Boolean = false
        private set

    init {
        orientation = HORIZONTAL
        setPadding(dp(SIDE_PADDING_DP), dp(SIDE_PADDING_DP), dp(SIDE_PADDING_DP), dp(SIDE_PADDING_DP))
        addView(buildSidebar(), LayoutParams(dp(SIDEBAR_WIDTH_DP), LayoutParams.MATCH_PARENT))
        addView(
            gridScroll,
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(SIDEBAR_GAP_DP) },
        )
        selectPage(0)
        applyLockState()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val next = columnsFor(gridWidth(w))
        if (next != columns) {
            columns = next
            // 布局过程中不能直接改子视图，推迟到下一帧重建网格。
            post { buildSymbols() }
        }
    }

    /** 符号网格能用的宽度：去掉左右内边距、分类栏与它和网格之间的间距。 */
    private fun gridWidth(totalWidth: Int): Int =
        totalWidth - dp(SIDE_PADDING_DP) * 2 - dp(SIDEBAR_WIDTH_DP) - dp(SIDEBAR_GAP_DP)

    /** 按网格宽度定列数：格子不窄过 [MIN_CELL_WIDTH_DP]，最少四列、最多六列。 */
    private fun columnsFor(width: Int): Int {
        val minCell = dp(MIN_CELL_WIDTH_DP)
        for (count in MAX_COLUMNS downTo MIN_COLUMNS) {
            val available = width - dp(GRID_PADDING_DP) * 2 - dp(CELL_GAP_DP) * (count - 1)
            if (available / count >= minCell) return count
        }
        return MIN_COLUMNS
    }

    /** 左栏：可滚动的分类列表，下面固定锁定与返回。 */
    private fun buildSidebar(): View {
        val column = LinearLayout(context).apply { orientation = VERTICAL }
        val list = LinearLayout(context).apply { orientation = VERTICAL }
        pages.forEachIndexed { index, page ->
            val button = TextView(context).apply {
                text = page.title
                skin.applyToTextView(this, 13f)
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { selectPage(index) }
            }
            categoryButtons += button
            list.addView(
                button,
                LayoutParams(LayoutParams.MATCH_PARENT, dp(CATEGORY_HEIGHT_DP)).apply {
                    bottomMargin = dp(4)
                },
            )
        }
        column.addView(
            ScrollView(context).apply {
                isFillViewport = false
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            },
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f),
        )

        lockButton = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { toggleLock() }
        }
        lockIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_tool_lock_open)
            panelTint(skin.toolIcon)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        lockButton.addView(lockIcon, LayoutParams(dp(20), dp(20)))
        lockLabel = TextView(context).apply {
            text = "锁定"
            skin.applyToTextView(this, 10f)
            setTextColor(skin.keyHint)
            gravity = Gravity.CENTER
        }
        lockButton.addView(lockLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        column.addView(lockButton, LayoutParams(LayoutParams.MATCH_PARENT, dp(FOOT_HEIGHT_DP)).apply {
            topMargin = dp(4)
        })

        val back = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = panelStateBackground(
                context = context,
                normalColor = skin.panelCardColor(),
                pressedColor = skin.panelCardPressedColor(),
                radiusDp = skin.cornerRadiusDp.toInt(),
                strokeColor = skin.keyStroke,
            )
            isClickable = true
            setOnClickListener { callback.onBack() }
        }
        val backIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_tool_arrow_back)
            panelTint(skin.toolIcon)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        back.addView(backIcon, LayoutParams(dp(16), dp(16)))
        back.addView(TextView(context).apply {
            text = "返回"
            skin.applyToTextView(this, 11f)
            setTextColor(skin.keyText)
            gravity = Gravity.CENTER
        })
        column.addView(back, LayoutParams(LayoutParams.MATCH_PARENT, dp(FOOT_HEIGHT_DP)).apply {
            topMargin = dp(4)
        })
        return column
    }

    private fun selectPage(index: Int) {
        pageIndex = index
        applyCategorySelection()
        buildSymbols()
        gridScroll.scrollTo(0, 0)
    }

    private fun applyCategorySelection() {
        categoryButtons.forEachIndexed { index, button ->
            val active = index == pageIndex
            button.background = if (active) {
                roundedDrawable(context, skin.keyPressed, 10, skin.keyStroke)
            } else {
                null
            }
            button.setTextColor(if (active) onPressed(skin.keyText) else onWallpaper(skin.keyHint))
        }
    }

    /** 文字直接压在背景图上时的颜色。 */
    private fun onWallpaper(preferred: Int): Int =
        if (wallpaperBackdrop == 0) preferred else ColorContrast.readableOn(wallpaperBackdrop, preferred)

    /** 文字压在按下色块上时的颜色。 */
    private fun onPressed(preferred: Int): Int =
        if (wallpaperBackdrop == 0) {
            preferred
        } else {
            ColorContrast.readableOn(ColorContrast.composite(skin.keyPressed, wallpaperBackdrop), preferred)
        }

    /** 当前分类的符号；「常用」是用过的排在前面，后面补默认列表。 */
    private fun symbolsOf(index: Int): List<String> {
        val page = pages[index]
        if (page.id != SymbolCatalog.COMMON_ID) return page.symbols
        val used = recent.filter(::hasGlyph)
        val recommended = SymbolCatalog.defaults.filter { it !in used && hasGlyph(it) }
        return used + recommended
    }

    private fun buildSymbols() {
        grid.removeAllViews()
        val symbols = symbolsOf(pageIndex)
        symbols.chunked(columns).forEachIndexed { rowIndex, rowSymbols ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            rowSymbols.forEachIndexed { index, symbol ->
                row.addView(
                    buildSymbolCell(symbol),
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        marginStart = if (index == 0) 0 else dp(CELL_GAP_DP)
                    },
                )
            }
            repeat(columns - rowSymbols.size) {
                row.addView(
                    View(context),
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(CELL_GAP_DP) },
                )
            }
            grid.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, dp(ROW_HEIGHT_DP)).apply {
                    topMargin = if (rowIndex == 0) 0 else dp(CELL_GAP_DP)
                },
            )
        }
    }

    private fun buildSymbolCell(symbol: String): View = TextView(context).apply {
        text = symbol
        skin.applyToTextView(this, SYMBOL_TEXT_SP)
        setTextColor(skin.keyText)
        gravity = Gravity.CENTER
        background = panelStateBackground(
            context = context,
            normalColor = skin.panelCardColor(),
            pressedColor = skin.panelCardPressedColor(),
            radiusDp = skin.cornerRadiusDp.toInt(),
            strokeColor = skin.keyStroke,
        )
        isClickable = true
        setOnClickListener {
            rememberUsed(symbol)
            callback.onSymbol(symbol)
        }
    }

    /** 把刚用过的符号放到「常用」最前，锁定状态下当场刷新这一页。 */
    private fun rememberUsed(symbol: String) {
        val next = SymbolCatalog.rememberRecent(recent, symbol)
        recent.clear()
        recent.addAll(next)
        if (isLocked && pages[pageIndex].id == SymbolCatalog.COMMON_ID) post { buildSymbols() }
    }

    /** 本机字体有没有这个符号的字形。 */
    private fun hasGlyph(symbol: String): Boolean = symbol.all { glyphPaint.hasGlyph(it.toString()) }

    private fun toggleLock() {
        isLocked = !isLocked
        applyLockState()
        callback.onLockChanged(isLocked)
    }

    private fun applyLockState() {
        lockIcon.setImageResource(if (isLocked) R.drawable.ic_tool_lock else R.drawable.ic_tool_lock_open)
        lockIcon.panelTint(if (isLocked) onPressed(skin.toolIcon) else onWallpaper(skin.toolIcon))
        lockLabel.text = if (isLocked) "已锁定" else "锁定"
        lockLabel.setTextColor(if (isLocked) onPressed(skin.keyText) else onWallpaper(skin.keyHint))
        lockButton.background = if (isLocked) {
            roundedDrawable(context, skin.keyPressed, 12, skin.keyStroke)
        } else {
            null
        }
    }

    private fun dp(value: Int): Int = context.panelDp(value)

    private companion object {

        /** 页面左右与上下内边距。 */
        const val SIDE_PADDING_DP = 6

        /** 分类栏与符号网格之间的间距。 */
        const val SIDEBAR_GAP_DP = 6

        /** 网格四周的内边距。 */
        const val GRID_PADDING_DP = 2

        /** 分类栏宽度。 */
        const val SIDEBAR_WIDTH_DP = 66

        /** 每格分类按钮的高度。 */
        const val CATEGORY_HEIGHT_DP = 44

        /** 锁定与返回按钮的高度。 */
        const val FOOT_HEIGHT_DP = 46

        /** 列数按页面宽度在 [MIN_COLUMNS]–[MAX_COLUMNS] 之间取，格子不窄过 [MIN_CELL_WIDTH_DP]。 */
        const val MIN_COLUMNS = 4
        const val MAX_COLUMNS = 6

        /** 一格只放一个符号，比候选格窄也算得开。 */
        const val MIN_CELL_WIDTH_DP = 72

        /** 符号之间的间距，行与行之间也用它。 */
        const val CELL_GAP_DP = 4

        /** 符号网格一行的高度。 */
        const val ROW_HEIGHT_DP = 46

        /** 符号字号。 */
        const val SYMBOL_TEXT_SP = 20f
    }
}
