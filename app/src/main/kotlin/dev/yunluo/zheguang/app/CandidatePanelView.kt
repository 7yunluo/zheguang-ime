// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.yunluo.zheguang.imeview.CandidatePill
import dev.yunluo.zheguang.imeview.CorrectionBadgeDrawable
import dev.yunluo.zheguang.imeview.KeyboardSkin
import dev.yunluo.zheguang.imeview.applyToTextView

/** 候选面板上可执行的操作。 */
enum class CandidateAction { BACK, BACKSPACE, RETRY, TOGGLE_INPUT, TOGGLE_SINGLE_CHAR }

/** 全部候选面板：顶部一行操作条，可选筛选条，下面是候选网格（常规四到六格，紧凑单字模式五到六格）。 */
@SuppressLint("ViewConstructor")
class CandidatePanelView(
    context: Context,
    private val skin: KeyboardSkin,
    candidates: List<String>,
    input: CharSequence,
    private val bottomRounded: Boolean = false,
    /** 要画纠错角标的候选。 */
    correctionMarks: Set<String> = emptySet(),
    /** 单字模式列的单字候选。 */
    singleChars: List<String> = emptyList(),
    /** 打开时只列单字。 */
    singleCharMode: Boolean = false,
    /** 能不能开单字模式；英文、日语、字形（笔画/仓颉）下不显示这个按钮。 */
    singleCharAvailable: Boolean = true,
    /** 单字为主的紧凑网格（如笔画模式：最多 6 列、单屏多展约 50% 候选）。 */
    private val compactGrid: Boolean = false,
    /** 可选筛选标签（如笔画数筛选：["全部", "≤5画", "6-9画", "10+画"]）；空表时不显示。 */
    filterTabs: List<String> = emptyList(),
    /** 当前选中的筛选标签下标。 */
    selectedFilterIndex: Int = 0,
    /** 切换筛选标签回调。 */
    private val onFilterSelected: (Int) -> Unit = {},
    private val onAction: (CandidateAction) -> Unit,
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val grid = LinearLayout(context)
    private val scroll = ScrollView(context)
    private val inputLabel = TextView(context)
    private val singleButton: TextView
    private val filterRow = LinearLayout(context)

    private var allCandidates: List<String> = candidates
    private var singleCandidates: List<String> = singleChars
    private var singleMode: Boolean = singleCharMode
    private var inputText: CharSequence = input
    private var marks: Set<String> = correctionMarks
    private var currentFilterTabs: List<String> = filterTabs
    private var currentFilterIndex: Int = selectedFilterIndex

    private val gridMarginDp: Int get() = if (compactGrid) COMPACT_GRID_MARGIN_DP else GRID_MARGIN_DP
    private val cellGapDp: Int get() = if (compactGrid) COMPACT_CELL_GAP_DP else CELL_GAP_DP
    private val minCellWidthDp: Int get() = if (compactGrid) COMPACT_MIN_CELL_WIDTH_DP else MIN_CELL_WIDTH_DP
    private val minColumns: Int get() = if (compactGrid) COMPACT_MIN_COLUMNS else MIN_COLUMNS
    private val maxColumns: Int get() = if (compactGrid) COMPACT_MAX_COLUMNS else MAX_COLUMNS

    private var cellWidth = 0
    private var columns = minColumns
    private var pendingRows: List<List<Pair<String, Int>>> = emptyList()
    private var renderedRows = 0

    init {
        val radius = skin.boardCornerRadiusDp * density
        background = GradientDrawable().apply {
            cornerRadii = if (bottomRounded) {
                floatArrayOf(radius, radius, radius, radius, radius, radius, radius, radius)
            } else {
                floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            setColor(skin.keyboardBackground)
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), 0)
        }
        inputLabel.apply {
            text = inputText
            skin.applyToTextView(this, 14f)
            setTextColor(skin.keyHint)
            maxLines = 1
        }
        header.addView(inputLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        singleButton = TextView(context).apply {
            setText("单字")
            skin.applyToTextView(this, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { onAction(CandidateAction.TOGGLE_SINGLE_CHAR) }
            visibility = if (singleCharAvailable) View.VISIBLE else View.GONE
        }
        header.addView(singleButton)
        header.addView(toolButton("退格") { onAction(CandidateAction.BACKSPACE) })
        header.addView(toolButton("重输") { onAction(CandidateAction.RETRY) })
        header.addView(toolButton("收起") { onAction(CandidateAction.BACK) })
        styleSingleButton()
        addView(
            header,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(HEADER_DP), Gravity.TOP),
        )

        filterRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(gridMarginDp), 0, dp(gridMarginDp), dp(4))
        }
        addView(
            filterRow,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(FILTER_BAR_DP), Gravity.TOP).apply {
                topMargin = dp(HEADER_DP)
            },
        )

        grid.orientation = LinearLayout.VERTICAL
        scroll.isVerticalScrollBarEnabled = true
        scroll.clipToPadding = false
        scroll.setPadding(dp(gridMarginDp), 0, dp(gridMarginDp), dp(gridMarginDp))
        scroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            maybeAppendMoreRows(scrollY)
        }
        scroll.addView(
            grid,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        addView(
            scroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.TOP).apply {
                topMargin = dp(HEADER_DP + if (currentFilterTabs.isEmpty()) 0 else FILTER_BAR_DP)
            },
        )
        rebuildFilterRow()
    }

    private fun toolButton(text: String, onClick: () -> Unit): TextView = TextView(context).apply {
        setText(text)
        skin.applyToTextView(this, 13f)
        gravity = Gravity.CENTER
        setTextColor(skin.keyHint)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        setOnClickListener { onClick() }
    }

    /** 单字模式按钮：打开时画成实心药丸，关着只有一行字。 */
    private fun styleSingleButton() {
        if (!singleMode) {
            singleButton.background = null
            singleButton.setTextColor(skin.keyHint)
            return
        }
        val fill = CandidatePill.color(
            CandidatePill.base(skin.candidatePillColor, true, skin.candidateHighlight, skin.candidateText),
            skin.candidatePillAlpha,
            strong = true,
        )
        singleButton.background = GradientDrawable().apply {
            cornerRadius = skin.cornerRadiusDp * density
            setColor(fill)
        }
        singleButton.setTextColor(CandidatePill.ink(fill, skin.effectiveBackdrop, skin.candidateHighlight))
    }

    /** 重建或刷新顶部的笔画数等筛选胶囊行。 */
    private fun rebuildFilterRow() {
        filterRow.removeAllViews()
        val hasFilters = currentFilterTabs.isNotEmpty()
        filterRow.visibility = if (hasFilters) View.VISIBLE else View.GONE
        (scroll.layoutParams as? LayoutParams)?.let { params ->
            val targetTop = dp(HEADER_DP + if (hasFilters) FILTER_BAR_DP else 0)
            if (params.topMargin != targetTop) {
                params.topMargin = targetTop
                scroll.layoutParams = params
            }
        }
        if (!hasFilters) return
        val activeFill = CandidatePill.color(
            CandidatePill.base(skin.candidatePillColor, true, skin.candidateHighlight, skin.candidateText),
            skin.candidatePillAlpha,
            strong = true,
        )
        val activeInk = CandidatePill.ink(activeFill, skin.effectiveBackdrop, skin.candidateHighlight)
        val tabGap = dp(6)
        currentFilterTabs.forEachIndexed { index, title ->
            val selected = index == currentFilterIndex
            val tab = TextView(context).apply {
                text = title
                skin.applyToTextView(this, 12.5f)
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(if (selected) activeInk else skin.keyHint)
                background = GradientDrawable().apply {
                    cornerRadius = skin.cornerRadiusDp * density
                    setColor(if (selected) activeFill else skin.keyBackground)
                }
                setOnClickListener {
                    if (index != currentFilterIndex) {
                        currentFilterIndex = index
                        rebuildFilterRow()
                        onFilterSelected(index)
                    }
                }
            }
            filterRow.addView(
                tab,
                LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    if (index > 0) marginStart = tabGap
                },
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val nextColumns = columnsFor(w)
        val available = (w - dp(gridMarginDp) * 2 - dp(cellGapDp) * (nextColumns + 1)).coerceAtLeast(0)
        val nextWidth = available / nextColumns
        if (nextColumns != columns || nextWidth != cellWidth) {
            columns = nextColumns
            cellWidth = nextWidth
            // 布局过程中不能直接改子视图，推迟到下一帧重建网格。
            post { populate() }
        }
    }

    /** 按面板宽度定列数：格子不窄过 [minCellWidthDp]，在 [minColumns]–[maxColumns] 之间取。 */
    private fun columnsFor(width: Int): Int {
        val minCell = dp(minCellWidthDp)
        for (count in maxColumns downTo minColumns) {
            val available = width - dp(gridMarginDp) * 2 - dp(cellGapDp) * (count + 1)
            if (available / count >= minCell) return count
        }
        return minColumns
    }

    /** 原地换一批候选与编码，不重建视图。 */
    fun update(
        newCandidates: List<String>,
        newSingleChars: List<String>,
        newInput: CharSequence,
        newMarks: Set<String>,
        singleChar: Boolean,
        newFilterTabs: List<String> = currentFilterTabs,
        newSelectedFilter: Int = currentFilterIndex,
    ) {
        allCandidates = newCandidates
        singleCandidates = newSingleChars
        inputText = newInput
        marks = newMarks
        singleMode = singleChar
        val filtersChanged = newFilterTabs != currentFilterTabs || newSelectedFilter != currentFilterIndex
        currentFilterTabs = newFilterTabs
        currentFilterIndex = newSelectedFilter
        inputLabel.text = newInput
        styleSingleButton()
        if (filtersChanged) rebuildFilterRow()
        populate()
    }

    private fun populate() {
        grid.removeAllViews()
        pendingRows = emptyList()
        renderedRows = 0
        val shown = if (singleMode) singleCandidates else allCandidates
        if (cellWidth <= 0) return
        if (shown.isEmpty()) {
            val emptyMessage = when {
                singleMode -> "这个音节没有单字候选"
                currentFilterTabs.isNotEmpty() && currentFilterIndex > 0 -> "该笔画区间暂无候选"
                else -> "没有候选"
            }
            grid.addView(
                TextView(context).apply {
                    text = emptyMessage
                    skin.applyToTextView(this, 14f)
                    setTextColor(skin.keyHint)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(24), 0, 0)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            return
        }
        val paint = TextView(context).apply {
            skin.applyToTextView(this, candidateBaseSizeSp())
        }.paint
        val padding = dp(CELL_PADDING_DP) * 2

        // 先按文字宽度算每个候选要占几格，再按行排：一格放不下就横向合并，
        // 但一行最多 columns 格，合并到满行还放不下的文字末尾省略。
        val rows = ArrayList<List<Pair<String, Int>>>()
        var current = ArrayList<Pair<String, Int>>()
        var used = 0
        for (word in shown) {
            val span = spanFor(word, paint, padding)
            if (used + span > columns && current.isNotEmpty()) {
                rows.add(current)
                current = ArrayList()
                used = 0
            }
            current.add(word to span)
            used += span
        }
        if (current.isNotEmpty()) rows.add(current)

        pendingRows = rows
        appendRows(INITIAL_ROWS)
        scroll.scrollTo(0, 0)
        // 大屏面板首屏高度可能已经接近尾部，布局完补查一次是否需要续铺
        post { maybeAppendMoreRows(scroll.scrollY) }
    }

    /** 按需追加一批行视图，避免大音节全量生僻字一次构建上千个格子造成卡顿。 */
    private fun appendRows(count: Int) {
        if (renderedRows >= pendingRows.size || count <= 0) return
        val halfGap = dp(cellGapDp / 2)
        val end = (renderedRows + count).coerceAtMost(pendingRows.size)
        for (rowIndex in renderedRows until end) {
            val row = pendingRows[rowIndex]
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            var filled = 0
            for ((colIndex, entry) in row.withIndex()) {
                val (word, span) = entry
                line.addView(
                    chip(word, rowIndex == 0 && colIndex == 0),
                    LinearLayout.LayoutParams(0, dp(CELL_HEIGHT_DP), span.toFloat()).apply {
                        setMargins(halfGap, halfGap, halfGap, halfGap)
                    },
                )
                filled += span
            }
            // 补齐到整行，保证每行列宽一致
            if (filled < columns) {
                line.addView(
                    View(context),
                    LinearLayout.LayoutParams(0, dp(CELL_HEIGHT_DP), (columns - filled).toFloat()).apply {
                        setMargins(halfGap, halfGap, halfGap, halfGap)
                    },
                )
            }
            grid.addView(
                line,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        renderedRows = end
    }

    private fun maybeAppendMoreRows(scrollY: Int) {
        if (renderedRows >= pendingRows.size || scroll.height <= 0) return
        if (grid.height - (scrollY + scroll.height) <= dp(LOAD_AHEAD_DP)) {
            appendRows(BATCH_ROWS)
        }
    }

    /** 这个词要占几格：按文字宽度四舍五入到整格，最多占满一行。 */
    private fun spanFor(word: String, paint: android.graphics.Paint, padding: Int): Int {
        val width = paint.measureText(word) + padding
        val span = kotlin.math.ceil(width / cellWidth.toFloat()).toInt()
        return span.coerceIn(1, columns)
    }

    private fun chip(word: String, highlight: Boolean): View {
        val fill = if (highlight) {
            CandidatePill.color(
                CandidatePill.base(skin.candidatePillColor, true, skin.candidateHighlight, skin.candidateText),
                skin.candidatePillAlpha,
                strong = true,
            )
        } else {
            skin.keyBackground
        }
        val backdrop = skin.effectiveBackdrop
        val label = TextView(context).apply {
            text = word
            skin.applyToTextView(this, candidateBaseSizeSp())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(CELL_PADDING_DP), 0, dp(CELL_PADDING_DP), 0)
            setTextColor(
                if (highlight) {
                    CandidatePill.ink(fill, backdrop, skin.candidateHighlight)
                } else {
                    skin.keyText
                },
            )
        }
        return FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = skin.cornerRadiusDp * density
                setColor(fill)
            }
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            if (word in marks) {
                val badge = View(context).apply {
                    background = CorrectionBadgeDrawable(withAlpha(skin.candidateHighlight, 0xD9))
                }
                addView(
                    badge,
                    LayoutParams(dp(BADGE_DP), dp(BADGE_DP), Gravity.TOP or Gravity.END).apply {
                        setMargins(0, dp(BADGE_INSET_DP), dp(BADGE_INSET_DP), 0)
                    },
                )
            }
            setOnClickListener { onCandidate(word) }
        }
    }

    /** 候选字字号：跟键盘字号走，再乘一档自己的缩放，最高不超过格子高度。 */
    private fun candidateBaseSizeSp(): Float {
        val scale = skin.fontScale.coerceAtLeast(0.1f)
        val size = kotlin.math.min(TEXT_SIZE_SP * scale * skin.candidateTextScale, CELL_HEIGHT_DP - 8f)
        return size / scale
    }

    /** 点击候选时的回调。 */
    var onCandidate: (String) -> Unit = {}

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        /** 列数按面板宽度在 [MIN_COLUMNS]–[MAX_COLUMNS] 之间取，格子不窄过 [MIN_CELL_WIDTH_DP]。 */
        const val MIN_COLUMNS = 4
        const val MAX_COLUMNS = 6
        const val MIN_CELL_WIDTH_DP = 88
        const val CELL_GAP_DP = 8
        const val GRID_MARGIN_DP = 16

        /** 紧凑单字网格参数（笔画模式：常规 360dp+ 手机即可铺 6 列）。 */
        const val COMPACT_MIN_COLUMNS = 5
        const val COMPACT_MAX_COLUMNS = 6
        const val COMPACT_MIN_CELL_WIDTH_DP = 48
        const val COMPACT_CELL_GAP_DP = 6
        const val COMPACT_GRID_MARGIN_DP = 12

        const val CELL_HEIGHT_DP = 48
        const val HEADER_DP = 42
        const val FILTER_BAR_DP = 34
        const val CORNER_DP = 22
        const val TEXT_SIZE_SP = 18f
        const val CELL_PADDING_DP = 6
        const val BADGE_DP = 11
        const val BADGE_INSET_DP = 5
        /** 展开面板首次渲染的行数，其余行随滚动分批追加。 */
        const val INITIAL_ROWS = 24
        const val BATCH_ROWS = 20
        const val LOAD_AHEAD_DP = 240
    }
}
