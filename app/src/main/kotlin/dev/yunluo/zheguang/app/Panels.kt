// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.yunluo.zheguang.core.ThemeTokens
import kotlin.math.abs

/** 文本编辑面板的动作。 */
enum class TextEditAction(val label: String = "") {
    CURSOR_UP,
    CURSOR_DOWN,
    CURSOR_LEFT,
    CURSOR_RIGHT,
    LINE_START,
    LINE_END,
    TOGGLE_SELECT,
    SELECT_ALL("全选"),
    COPY("复制"),
    CUT("剪切"),
    PASTE("粘贴"),
    BACKSPACE,
    UNDO("撤销"),
}

/** 文本编辑面板里自绘的线框图标。 */
enum class EditGlyph { UP, DOWN, LEFT, RIGHT, LINE_START, LINE_END, UNDO, CLOSE, BACKSPACE }

/** 横向分类标签。 */
class SectionTabs(
    context: Context,
    private val theme: ThemeTokens,
    private val font: KeyboardFont,
    titles: List<String>,
    private val onSelect: (Int) -> Unit,
) : HorizontalScrollView(context) {

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
    }
    private val tabs = ArrayList<TextView>()
    private var selected = 0

    init {
        isHorizontalScrollBarEnabled = false
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        titles.forEachIndexed { index, title ->
            val tab = TextView(context).apply {
                text = title
                font.applyTo(this, 13f)
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(6), dp(14), dp(6))
                isClickable = true
                setOnClickListener { select(index) }
            }
            tabs += tab
            row.addView(tab, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4)
            })
        }
        applySelection()
    }

    fun select(index: Int) {
        if (index == selected) return
        selected = index
        applySelection()
        onSelect(index)
    }

    private fun applySelection() {
        tabs.forEachIndexed { index, tab ->
            val active = index == selected
            tab.setTextColor(if (active) theme.candidateHighlight else theme.keyHint)
            tab.background = if (active) {
                rounded(theme.keyPressed, 9)
            } else {
                null
            }
        }
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/** 剪贴板面板：最近记录列表，支持顶部进入搜索与长按文字记录进入拆分选词。 */
class ClipboardPanelView(
    context: Context,
    private val theme: ThemeTokens,
    private val font: KeyboardFont,
    private val repository: ClipboardRepository,
    private val onPick: (ClipEntry) -> Unit,
    private val onInsertText: (String) -> Unit,
    private val onStep: () -> Unit,
    private val onOpenSearch: () -> Unit = {},
    initialSplitKey: String? = null,
) : LinearLayout(context) {

    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, dp(8))
    }
    private val footer = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2), 0, 0, dp(6))
        visibility = GONE
    }
    private val footerToggle = actionLink("全选") { toggleAllPicked() }
    private val insertButton = TextView(context).apply {
        font.applyTo(this, 14f)
        gravity = Gravity.CENTER
        setPadding(dp(20), 0, dp(20), 0)
        isClickable = true
        setOnClickListener { insertPicked() }
    }
    private val refreshListener: () -> Unit = { refresh() }

    /** 正在拆分选词的那条记录，null 表示普通的记录列表。 */
    private var splitKey: String? = null
    private var pieces: List<ClipPiece> = emptyList()
    private val picked = LinkedHashSet<Int>()
    private val chips = ArrayList<TextView>()

    /** 拖动选词：按下的那个词、按下点、拖动前的选择、是否从选中的词起拖（反向取消）与是否真的拖开了。 */
    private var dragAnchor = -1
    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragRemove = false
    private val dragBase = LinkedHashSet<Int>()
    private var dragMoved = false
    private val dragSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** 上一次震过的气泡，同一个气泡不重复震。 */
    private var stepIndex = -1

    /** 长按进拆分选词之后，抬手那一下不再当作点击插入。 */
    private var clickGuardUntil = 0L

    init {
        orientation = VERTICAL
        // 底部导航栏的留白由 PanelHost 统一让开
        setPadding(dp(12), dp(4), dp(12), 0)
        val scroll = ScrollView(context).apply { isFillViewport = true }
        scroll.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        footer.addView(footerToggle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        footer.addView(View(context), LayoutParams(0, dp(1), 1f))
        footer.addView(insertButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(BUTTON_HEIGHT_DP)))
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        repository.addChangeListener(refreshListener)
        repository.capture()
        repository.syncFromCloud(force = true)
        if (initialSplitKey != null) {
            val target = repository.items.firstOrNull { it.key == initialSplitKey }
            if (target != null) enterSplit(target)
        }
        refresh()
    }

    fun refresh() {
        list.removeAllViews()
        chips.clear()
        val items = repository.items
        val splitEntry = splitKey?.let { key -> items.firstOrNull { it.key == key } }
        if (splitEntry != null) {
            buildSplit()
            return
        }
        leaveSplit()
        buildList(items)
    }

    private fun buildList(items: List<ClipEntry>) {
        if (items.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "剪贴板暂无内容\n复制文字或图片后会出现在这里"
                font.applyTo(this, 14f)
                setTextColor(theme.keyHint)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(36), dp(16), dp(16))
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            return
        }
        list.addView(searchEntryBar(), LayoutParams(LayoutParams.MATCH_PARENT, dp(36)).apply {
            bottomMargin = dp(4)
        })
        list.addView(listHeader(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        items.forEach { entry ->
            list.addView(buildEntry(entry), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
        }
    }

    /** 列表顶部搜索入口条：点击展开键盘上方搜索浮区，用哲光键盘实时检索剪贴板。 */
    private fun searchEntryBar(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(12), 0)
        background = panelStateBackground(
            context,
            ColorUtils.setAlphaComponent(theme.keyBackground, 210),
            theme.keyPressed,
            18,
            Color.TRANSPARENT,
        )
        isClickable = true
        contentDescription = "搜索剪贴板"
        setOnClickListener { onOpenSearch() }
        addView(object : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = 1.7f * resources.displayMetrics.density
                color = theme.keyHint
            }
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val d = resources.displayMetrics.density
                val cx = width * 0.44f
                val cy = height * 0.44f
                val r = 4.6f * d
                canvas.drawCircle(cx, cy, r, p)
                val off = r * 0.72f
                canvas.drawLine(cx + off, cy + off, width * 0.84f, height * 0.84f, p)
            }
        }, LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) })
        addView(TextView(context).apply {
            text = "搜索剪贴板…"
            font.applyTo(this, 13.5f)
            setTextColor(theme.keyHint)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    /** 记录列表顶上那行：左边提示可以长按拆分，右边是「清空记录」。 */
    private fun listHeader(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply {
            text = "长按一条记录可以拆分选词"
            font.applyTo(this, 12f)
            setTextColor(theme.keyHint)
            setPadding(dp(8), dp(2), dp(8), dp(6))
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            actionLink("清空记录") { repository.clearHistory() },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private fun buildEntry(entry: ClipEntry): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(9), dp(6), dp(9))
            background = panelStateBackground(
                context,
                theme.keyBackground,
                theme.keyPressed,
                CARD_RADIUS_DP,
                Color.TRANSPARENT,
            )
            isClickable = true
            setOnClickListener {
                if (SystemClock.elapsedRealtime() >= clickGuardUntil) onPick(entry)
            }
            setOnLongClickListener { entry.text != null && enterSplit(entry) }
        }
        if (entry.fromCloud) {
            val badge = ImageView(context).apply {
                setImageResource(R.drawable.ic_tool_cloud)
                scaleType = ImageView.ScaleType.FIT_CENTER
                panelTint(theme.candidateHighlight)
                contentDescription = "来自云端"
                background = rounded(theme.keyPressed, 8)
                setPadding(dp(6), dp(4), dp(6), dp(4))
            }
            row.addView(badge, LayoutParams(dp(CLOUD_BADGE_WIDTH_DP), dp(CLOUD_BADGE_HEIGHT_DP)))
        } else {
            val badge = TextView(context).apply {
                text = if (entry.isImage) "图" else "文"
                font.applyTo(this, 12f)
                setTextColor(theme.keyText)
                gravity = Gravity.CENTER
                background = rounded(theme.keyPressed, 8)
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
            row.addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
        }
        val preview = TextView(context).apply {
            val label = entry.text?.replace('\n', ' ')
                ?: entry.uri?.lastPathSegment ?: "图片"
            text = label
            font.applyTo(this, 14f)
            setTextColor(theme.keyText)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (entry.fromCloud && entry.device.isNotBlank()) {
            val sourceView = TextView(context).apply {
                text = "来自 ${entry.device}"
                font.applyTo(this, 11f)
                setTextColor(theme.keyHint)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            }
            textCol.addView(sourceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        row.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(removeButton(entry), LayoutParams(dp(DELETE_BOX_DP), dp(DELETE_BOX_DP)))
        return row
    }

    /** 行尾那个叉：删掉这一条记录。 */
    private fun removeButton(entry: ClipEntry): View =
        EditGlyphButton(context, EditGlyph.CLOSE, theme.keyHint, DELETE_BOX_DP).apply {
            isClickable = true
            contentDescription = "删除这条记录"
            background = panelStateBackground(
                context,
                Color.TRANSPARENT,
                theme.keyPressed,
                CARD_RADIUS_DP,
                Color.TRANSPARENT,
            )
            setOnClickListener { repository.deleteEntry(entry) }
        }

    /** 长按一条文字记录：拆成词，滑动或点选挑出要插入的部分。 */
    private fun enterSplit(entry: ClipEntry): Boolean {
        val text = entry.text ?: return false
        val split = ClipWords.split(text)
        // 只切得出一段就没有可挑的，不切模式
        if (split.size < 2) return false
        pieces = split
        picked.clear()
        splitKey = entry.key
        clickGuardUntil = SystemClock.elapsedRealtime() + CLICK_GUARD_MS
        refresh()
        return true
    }

    private fun buildSplit() {
        list.addView(splitHintRow(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val wrap = ChipWrapLayout(context).apply {
            setPadding(dp(2), dp(2), dp(2), dp(10))
            setOnTouchListener { view, event -> onChipTouch(view, event) }
        }
        pieces.forEach { piece ->
            val chip = TextView(context).apply {
                text = piece.text
                font.applyTo(this, 15f)
                setPadding(dp(9), dp(6), dp(9), dp(6))
            }
            chips += chip
            wrap.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        list.addView(wrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        footer.visibility = VISIBLE
        applyPicked()
    }

    /** 词格区触摸：拖动跨词连选（从选中的词起拖就是取消这一段），点一下切换单个。 */
    private fun onChipTouch(view: View, event: MotionEvent): Boolean {
        val wrap = view as? ChipWrapLayout ?: return false
        val index = wrap.indexAt(event.x, event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragAnchor = index
                dragDownX = event.x
                dragDownY = event.y
                dragRemove = index >= 0 && index in picked
                dragBase.clear()
                dragMoved = false
                stepIndex = index
                return index >= 0
            }

            MotionEvent.ACTION_MOVE -> {
                val anchor = dragAnchor
                if (anchor < 0) return false
                if (!dragMoved) {
                    val dx = event.x - dragDownX
                    val dy = event.y - dragDownY
                    // 竖着拖是滚列表，只有横向拖才算选词
                    if (abs(dy) > abs(dx) && abs(dy) > dragSlop) {
                        dragAnchor = -1
                        return false
                    }
                    if (abs(dx) > dragSlop) {
                        dragBase.addAll(picked)
                        dragMoved = true
                        wrap.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (dragMoved && index >= 0) {
                    picked.clear()
                    picked.addAll(dragBase)
                    val from = minOf(anchor, index)
                    val to = maxOf(anchor, index)
                    for (slot in from..to) {
                        if (dragRemove) picked -= slot else picked += slot
                    }
                    applyPicked()
                    // 每路过一个新气泡震一下
                    if (index != stepIndex) {
                        stepIndex = index
                        onStep()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val anchor = dragAnchor
                dragAnchor = -1
                if (anchor >= 0 && !dragMoved && event.actionMasked == MotionEvent.ACTION_UP) {
                    togglePicked(anchor)
                    onStep()
                }
                dragBase.clear()
                dragRemove = false
                dragMoved = false
                stepIndex = -1
                wrap.parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return false
    }

    /** 拆开的正文上面那行说明与「退出」。 */
    private fun splitHintRow(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2), dp(2), 0, dp(4))
        addView(TextView(context).apply {
            text = "拆分选词 · 滑动或点选，挑出要插入的部分"
            font.applyTo(this, 12f)
            setTextColor(theme.keyHint)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            actionLink("退出") {
                leaveSplit()
                refresh()
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private fun togglePicked(index: Int) {
        if (!picked.remove(index)) picked += index
        applyPicked()
    }

    private fun toggleAllPicked() {
        if (picked.isEmpty()) {
            pieces.indices.forEach { picked += it }
        } else {
            picked.clear()
        }
        applyPicked()
    }

    /** 把挑出来的词按原文顺序拼起来上屏，退回记录列表。 */
    private fun insertPicked() {
        if (picked.isEmpty()) return
        val text = ClipWords.join(pieces, picked)
        leaveSplit()
        refresh()
        if (text.isNotEmpty()) onInsertText(text)
    }

    private fun leaveSplit() {
        splitKey = null
        pieces = emptyList()
        picked.clear()
        chips.clear()
        footer.visibility = GONE
    }

    /** 按选中情况刷新词格与底部按钮，拖动时每一帧都会调，所以状态没变的格子不重画。 */
    private fun applyPicked() {
        chips.forEachIndexed { index, chip ->
            val active = index in picked
            // tag 记着这个气泡已经画成的状态，新建的气泡没有 tag，第一遍一定会画
            if (chip.tag == active) return@forEachIndexed
            chip.tag = active
            paintChip(chip, active)
        }
        footerToggle.text = if (picked.isEmpty()) "全选" else "清空"
        insertButton.text = if (picked.isEmpty()) "插入" else "插入 ${picked.size}"
        insertButton.isClickable = picked.isNotEmpty()
        insertButton.setTextColor(if (picked.isEmpty()) theme.keyHint else inkOn(theme.candidateHighlight))
        insertButton.background = if (picked.isEmpty()) insertedIdleBackground else insertActiveBackground
    }

    /** 一个词格的字色与底：选中是强调色，没选中是键面字色压淡。 */
    private fun paintChip(chip: TextView, active: Boolean) {
        chip.setTextColor(if (active) theme.candidateHighlight else theme.keyText)
        val fill = if (active) {
            ColorUtils.setAlphaComponent(theme.candidateHighlight, PICKED_ALPHA)
        } else {
            ColorUtils.setAlphaComponent(theme.keyText, CHIP_ALPHA)
        }
        chip.background = rounded(fill, CHIP_RADIUS_DP)
    }

    /** 底部按钮两种底色，一次建好反复用。 */
    private val insertedIdleBackground by lazy {
        panelStateBackground(context, theme.keyBackground, theme.keyPressed, CHIP_RADIUS_DP, Color.TRANSPARENT)
    }
    private val insertActiveBackground by lazy {
        panelStateBackground(context, theme.candidateHighlight, theme.keyPressed, CHIP_RADIUS_DP, Color.TRANSPARENT)
    }

    /** 底色上用什么字色：按底色明暗挑黑或白。 */
    private fun inkOn(color: Int): Int {
        val luma = (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f
        return if (luma < 0.5f) Color.WHITE else INK_DARK
    }

    private fun actionLink(text: String, onClick: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        font.applyTo(this, 12f)
        setTextColor(theme.candidateHighlight)
        setPadding(dp(8), dp(2), dp(8), dp(6))
        isClickable = true
        setOnClickListener { onClick() }
    }

    override fun onDetachedFromWindow() {
        repository.removeChangeListener(refreshListener)
        super.onDetachedFromWindow()
    }

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {

        /** 记录卡片与词格圆角、词格底色与选中底色透明度、底部按钮高度、叉的点击框。 */
        const val CARD_RADIUS_DP = 10
        const val CHIP_RADIUS_DP = 8
        const val CHIP_ALPHA = 0x14
        const val PICKED_ALPHA = 0x40
        const val BUTTON_HEIGHT_DP = 34
        const val DELETE_BOX_DP = 30
        const val CLOUD_BADGE_WIDTH_DP = 28
        const val CLOUD_BADGE_HEIGHT_DP = 24

        /** 长按之后多久内的点击不算点击。 */
        const val CLICK_GUARD_MS = 400L

        /** 浅色强调底色上的字色。 */
        const val INK_DARK = 0xFF101114.toInt()
    }
}

/** 线框图标按钮，图标按格子短边缩放、最大 22dp；[squareDp] 给没有权重的格子一个默认尺寸。 */
@SuppressLint("ViewConstructor")
class EditGlyphButton(
    context: Context,
    private val glyph: EditGlyph,
    inkColor: Int,
    private val squareDp: Int = 0,
) : View(context) {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = inkColor
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val square = (squareDp * resources.displayMetrics.density).toInt()
        setMeasuredDimension(resolveSize(square, widthMeasureSpec), resolveSize(square, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(minOf(width, height).toFloat() * 0.6f, MAX_GLYPH_DP * resources.displayMetrics.density)
        if (size <= 0f) return
        // 描边宽度写在 24 单位坐标系里，跟着画布的缩放一起变
        stroke.strokeWidth = GLYPH_STROKE
        canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        canvas.scale(size / BOX, size / BOX)
        canvas.drawPath(glyphPath(Path()), stroke)
        canvas.restore()
    }

    /** 24 单位坐标系里的图标路径。 */
    private fun glyphPath(path: Path): Path {
        when (glyph) {
            EditGlyph.UP -> {
                path.moveTo(12f, 19f)
                path.lineTo(12f, 5f)
                path.moveTo(7f, 10f)
                path.lineTo(12f, 5f)
                path.lineTo(17f, 10f)
            }

            EditGlyph.DOWN -> {
                path.moveTo(12f, 5f)
                path.lineTo(12f, 19f)
                path.moveTo(7f, 14f)
                path.lineTo(12f, 19f)
                path.lineTo(17f, 14f)
            }

            EditGlyph.LEFT -> {
                path.moveTo(19f, 12f)
                path.lineTo(5f, 12f)
                path.moveTo(10f, 7f)
                path.lineTo(5f, 12f)
                path.lineTo(10f, 17f)
            }

            EditGlyph.RIGHT -> {
                path.moveTo(5f, 12f)
                path.lineTo(19f, 12f)
                path.moveTo(14f, 7f)
                path.lineTo(19f, 12f)
                path.lineTo(14f, 17f)
            }

            EditGlyph.LINE_START -> {
                path.moveTo(6f, 5f)
                path.lineTo(6f, 19f)
                path.moveTo(20f, 12f)
                path.lineTo(11f, 12f)
                path.moveTo(15.5f, 7.5f)
                path.lineTo(11f, 12f)
                path.lineTo(15.5f, 16.5f)
            }

            EditGlyph.LINE_END -> {
                path.moveTo(18f, 5f)
                path.lineTo(18f, 19f)
                path.moveTo(4f, 12f)
                path.lineTo(13f, 12f)
                path.moveTo(8.5f, 7.5f)
                path.lineTo(13f, 12f)
                path.lineTo(8.5f, 16.5f)
            }

            EditGlyph.UNDO -> {
                path.moveTo(9.5f, 6.5f)
                path.lineTo(4.5f, 11.5f)
                path.lineTo(9.5f, 16.5f)
                path.moveTo(4.5f, 11.5f)
                path.cubicTo(13f, 11.5f, 19.5f, 12.5f, 19.5f, 18.5f)
            }

            EditGlyph.CLOSE -> {
                path.moveTo(7f, 7f)
                path.lineTo(17f, 17f)
                path.moveTo(17f, 7f)
                path.lineTo(7f, 17f)
            }

            EditGlyph.BACKSPACE -> {
                // 朝左的删除键外框，里面一个叉
                path.moveTo(9f, 5.5f)
                path.lineTo(20f, 5.5f)
                path.lineTo(20f, 18.5f)
                path.lineTo(9f, 18.5f)
                path.lineTo(3f, 12f)
                path.close()
                path.moveTo(12f, 9.5f)
                path.lineTo(16.5f, 14.5f)
                path.moveTo(16.5f, 9.5f)
                path.lineTo(12f, 14.5f)
            }
        }
        return path
    }

    private companion object {

        /** 图标坐标系边长、描边宽度与最大显示尺寸。 */
        const val BOX = 24f
        const val GLYPH_STROKE = 2f
        const val MAX_GLYPH_DP = 22f
    }
}

/** 文本编辑面板：光标方向盘、选区与剪贴板动作。 */
@SuppressLint("ViewConstructor")
class TextEditPanelView(
    context: Context,
    private val theme: ThemeTokens,
    private val font: KeyboardFont,
    private val onAction: (TextEditAction) -> Unit,
) : LinearLayout(context) {

    /** 中间那颗「开始选择 / 结束选择」。 */
    private val selectCell = labelCell("开始选择", SELECT_SP, filled = false).apply {
        setOnClickListener { onAction(TextEditAction.TOGGLE_SELECT) }
    }
    private val copyCell = labelCell("复制", LABEL_SP).apply {
        setOnClickListener { onAction(TextEditAction.COPY) }
    }
    private val cutCell = labelCell("剪切", LABEL_SP).apply {
        setOnClickListener { onAction(TextEditAction.CUT) }
    }
    private val pasteCell = labelCell("粘贴", LABEL_SP).apply {
        setOnClickListener { onAction(TextEditAction.PASTE) }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(10), 0, dp(10), dp(10))
        setSelecting(false)
        setSelectionActive(false)
        val body = LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(directionPad(), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(actionColumn(), LayoutParams(dp(ACTION_COLUMN_DP), LayoutParams.MATCH_PARENT))
        }
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** 有选区时复制、剪切才可用。 */
    fun setSelectionActive(active: Boolean) {
        listOf(copyCell, cutCell).forEach { cell ->
            cell.isEnabled = active
            cell.alpha = if (active) 1f else DISABLED_ALPHA
        }
    }

    /** 选择模式里中间那颗按钮换成「结束选择」，描边换成强调色。 */
    fun setSelecting(selecting: Boolean) {
        selectCell.text = if (selecting) "结束选择" else "开始选择"
        selectCell.background = selectBorder(selecting)
    }

    /** 上、下两颗箭头围着中间的选择按钮，下面接一排行首 / 全选 / 行尾。 */
    private fun directionPad(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        background = roundedDrawable(context, theme.keyBackground, PAD_RADIUS_DP, Color.TRANSPARENT)
        addView(arrowRow(EditGlyph.UP, TextEditAction.CURSOR_UP), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(selectRow(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(arrowRow(EditGlyph.DOWN, TextEditAction.CURSOR_DOWN), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(divider(), LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
        addView(edgeRow(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.1f))
    }

    /** 单独一颗箭头：左右各让出一栏，让它的点击区跟左右箭头一样宽。 */
    private fun arrowRow(glyph: EditGlyph, action: TextEditAction): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(View(context), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(iconCell(glyph, action), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(View(context), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    private fun selectRow(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(iconCell(EditGlyph.LEFT, TextEditAction.CURSOR_LEFT), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        // 中间也占一栏，按钮自己带边距，窄键盘上跟着收
        addView(FrameLayout(context).apply {
            addView(selectCell, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(SELECT_HEIGHT_DP), Gravity.CENTER).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            })
        }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(iconCell(EditGlyph.RIGHT, TextEditAction.CURSOR_RIGHT), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    private fun edgeRow(): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(iconCell(EditGlyph.LINE_START, TextEditAction.LINE_START), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(divider(), LayoutParams(dp(1), LayoutParams.MATCH_PARENT))
        addView(labelCell("全选", LABEL_SP, filled = false).apply {
            setOnClickListener { onAction(TextEditAction.SELECT_ALL) }
        }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.4f))
        addView(divider(), LayoutParams(dp(1), LayoutParams.MATCH_PARENT))
        addView(iconCell(EditGlyph.LINE_END, TextEditAction.LINE_END), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    /** 右侧竖排：退格、复制、剪切、粘贴。 */
    private fun actionColumn(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(6), 0, 0, 0)
        addView(
            iconResCell(R.drawable.ic_tool_backspace, TextEditAction.BACKSPACE),
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f),
        )
        listOf(copyCell, cutCell, pasteCell).forEach { cell ->
            addView(cell, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(6) })
        }
    }

    private fun iconCell(glyph: EditGlyph, action: TextEditAction): View =
        EditGlyphButton(context, glyph, theme.keyText).apply {
            isClickable = true
            setOnClickListener { onAction(action) }
            background = panelStateBackground(context, Color.TRANSPARENT, theme.keyPressed, CELL_RADIUS_DP, Color.TRANSPARENT)
        }

    /** 键面带底色的矢量图标格子。 */
    private fun iconResCell(iconRes: Int, action: TextEditAction): View = ImageView(context).apply {
        setImageResource(iconRes)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(14), dp(14), dp(14), dp(14))
        panelTint(theme.keyText)
        isClickable = true
        setOnClickListener { onAction(action) }
        background = panelStateBackground(context, theme.keyBackground, theme.keyPressed, CELL_RADIUS_DP, Color.TRANSPARENT)
    }

    private fun labelCell(text: String, sizeSp: Float, filled: Boolean = true): TextView = TextView(context).apply {
        this.text = text
        font.applyTo(this, sizeSp)
        gravity = Gravity.CENTER
        setTextColor(theme.keyText)
        isClickable = true
        background = panelStateBackground(
            context,
            if (filled) theme.keyBackground else Color.TRANSPARENT,
            theme.keyPressed,
            CELL_RADIUS_DP,
            Color.TRANSPARENT,
        )
    }

    private fun selectBorder(active: Boolean) = panelStateBackground(
        context,
        Color.TRANSPARENT,
        theme.keyPressed,
        CELL_RADIUS_DP,
        if (active) theme.candidateHighlight else theme.keyStroke,
    )

    private fun divider(): View = View(context).apply { setBackgroundColor(theme.splitLine) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {

        /** 面板字号、格子与圆角尺寸。 */
        const val LABEL_SP = 14f
        const val SELECT_SP = 13f
        const val CELL_RADIUS_DP = 12
        const val PAD_RADIUS_DP = 16
        const val ACTION_COLUMN_DP = 76
        const val SELECT_HEIGHT_DP = 44

        /** 复制、剪切不可用时的淡化程度。 */
        const val DISABLED_ALPHA = 0.4f
    }
}

/** Emoji 面板，第一个分类是最近用过的。 */
class EmojiPanelView(
    context: Context,
    private val theme: ThemeTokens,
    private val font: KeyboardFont,
    recents: List<String>,
    private val onPick: (String) -> Unit,
    private val onBackspace: () -> Unit = {},
) : LinearLayout(context) {

    private val scroll = ScrollView(context).apply { isFillViewport = false }
    private val grid = GridLayout(context).apply {
        columnCount = COLUMNS
        setPadding(dp(2), dp(2), dp(2), dp(8))
    }
    private val emptyHint = TextView(context).apply {
        text = "用过的表情会出现在这里"
        font.applyTo(this, 13f)
        setTextColor(theme.keyHint)
        setPadding(dp(8), dp(16), dp(8), dp(8))
        visibility = GONE
    }

    /** 所有格子共用的点击，表情存在格子的 tag 里。 */
    private val cellClick = View.OnClickListener { cell -> (cell.tag as? String)?.let { pick(it) } }

    private val cells = ArrayList<TextView>()
    private val tabs: SectionTabs
    private val recent = ArrayList(recents)
    private var current = 0

    /** 当前分类的全部表情。 */
    private var items: List<String> = emptyList()

    init {
        orientation = VERTICAL
        setPadding(dp(8), 0, dp(8), dp(4))
        val titles = listOf(RECENT_TITLE) + EmojiCatalog.categories.map { it.first }
        tabs = SectionTabs(context, theme, font, titles) { showCategory(it) }
        // 分类标签在左、退格固定在右上角：拇指够得着，也不会随标签横向滚走
        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(tabs, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(backspaceButton(), LayoutParams(dp(BACKSPACE_DP), dp(BACKSPACE_DP)))
        }
        addView(topRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(emptyHint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        scroll.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // 滚到接近底部时补建下一批格子
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> appendBatch() }
        showCategory(0)
    }

    /** 右上角的退格：点一下删一个，按住连续删。 */
    @SuppressLint("ClickableViewAccessibility")
    private fun backspaceButton(): View =
        EditGlyphButton(context, EditGlyph.BACKSPACE, theme.keyText, BACKSPACE_DP).apply {
            isClickable = true
            contentDescription = "退格"
            background = panelStateBackground(
                context,
                Color.TRANSPARENT,
                theme.keyPressed,
                CELL_RADIUS_DP,
                Color.TRANSPARENT,
            )
            val repeat = object : Runnable {
                override fun run() {
                    onBackspace()
                    postDelayed(this, REPEAT_INTERVAL_MS)
                }
            }
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        view.isPressed = true
                        onBackspace()
                        view.postDelayed(repeat, REPEAT_DELAY_MS)
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.isPressed = false
                        view.removeCallbacks(repeat)
                    }
                }
                true
            }
        }

    private fun showCategory(index: Int) {
        current = index
        items = if (index == 0) recent else EmojiCatalog.categories[index - 1].second
        scroll.scrollTo(0, 0)
        val empty = items.isEmpty()
        emptyHint.visibility = if (empty) VISIBLE else GONE
        grid.visibility = if (empty) GONE else VISIBLE
        if (empty) return
        ensureCells(minOf(items.size, INITIAL_ROWS * COLUMNS))
        bindCells()
    }

    /** 建出前 count 个格子，复用已有的。 */
    private fun ensureCells(count: Int) {
        while (cells.size < count) {
            val index = cells.size
            val cell = TextView(context).apply {
                font.applyTo(this, 24f)
                gravity = Gravity.CENTER
                setOnClickListener(cellClick)
            }
            cells += cell
            grid.addView(cell, GridLayout.LayoutParams().apply {
                width = 0
                height = dp(CELL_HEIGHT_DP)
                rowSpec = GridLayout.spec(index / COLUMNS)
                columnSpec = GridLayout.spec(index % COLUMNS, 1f)
            })
        }
    }

    /** 把当前分类的表情写进格子，最后一行不足的空位留着占格，多出来的格子收起。 */
    private fun bindCells() {
        // 空位不占格子的话，GridLayout 会把最后一行剩下的项拉宽
        val kept = ((items.size + COLUMNS - 1) / COLUMNS) * COLUMNS
        for (index in cells.indices) {
            val cell = cells[index]
            val item = items.getOrNull(index)
            cell.text = item.orEmpty()
            cell.tag = item
            cell.isClickable = item != null
            cell.visibility = if (index < kept) VISIBLE else GONE
        }
    }

    /** 补建下一批格子。 */
    private fun appendBatch() {
        if (grid.visibility != VISIBLE || cells.size >= items.size) return
        ensureCells(minOf(items.size, cells.size + BATCH_ROWS * COLUMNS))
        bindCells()
    }

    private fun pick(emoji: String) {
        onPick(emoji)
        recent.remove(emoji)
        recent.add(0, emoji)
        while (recent.size > MAX_RECENT) recent.removeAt(recent.size - 1)
        if (current == 0) showCategory(0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val RECENT_TITLE = "最近"
        const val MAX_RECENT = 48

        /** 网格列数、首屏行数、每次追加的行数与格子高度。 */
        const val COLUMNS = 8
        const val INITIAL_ROWS = 10
        const val BATCH_ROWS = 6
        const val CELL_HEIGHT_DP = 44

        /** 退格按钮边长，按住后的首次重复延迟与重复间隔。 */
        const val BACKSPACE_DP = 40
        const val CELL_RADIUS_DP = 12
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 60L
    }
}
