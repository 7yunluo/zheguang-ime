// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.yunluo.zheguang.core.CandidatePaging
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 外接硬件键盘时显示的桌面式候选条：上方预编辑，下方分页候选与右侧按钮。 */
class HardwareCandidateBarView(context: Context) : View(context) {

    /** 点了当前页第几个候选，参数是全局下标。 */
    var onCandidateClick: ((Int) -> Unit)? = null

    /** 长按某条候选，参数是候选下标。 */
    var onCandidateLongClick: ((Int) -> Unit)? = null

    /** 翻页按钮，-1 上一页、+1 下一页。 */
    var onPageClick: ((Int) -> Unit)? = null

    /** 点了语言标签。 */
    var onLanguageClick: (() -> Unit)? = null

    /** 点了切换键盘按钮。 */
    var onKeyboardClick: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var skin: KeyboardSkin = KeyboardSkin.darkGlass()

    private var preedit: CharSequence = ""
    private var items: List<String> = emptyList()
    private var numbered = false
    private var hasMore = false
    private var languageLabel = "中"

    /** 每页起始下标。 */
    private var pages: List<Int> = emptyList()
    private var page = 0
    private var highlight = -1

    /** 每条候选占的宽度（含编号位）。 */
    private var itemWidths: List<Float> = emptyList()

    private var fontScale = 1f

    private val preeditPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val controlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val boardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val boardPath = Path()
    private val boardRect = RectF()
    private val boardRadii = FloatArray(8)
    private val pillRect = RectF()
    private val glyphRect = RectF()
    private val fm = Paint.FontMetrics()

    private val prevRect = RectF()
    private val nextRect = RectF()
    private val languageRect = RectF()
    private val keyboardRect = RectF()

    /** 候选区右边界。 */
    private var candidateRight = 0f

    /** 当前页每条候选的触摸范围。 */
    private val slotBounds = ArrayList<RectF>()

    /** 候选词的文字宽度。 */
    private val textWidths = HashMap<String, Float>()

    /** 编号用的数字宽度。 */
    private var digitWidth = 0f

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var pressed: Target? = null

    /** 浮在光标旁边：四角都圆、带描边和阴影。 */
    private var floating = false
    private var bottomInset = 0

    init {
        isClickable = true
        applyPadding()
        applyFont()
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, skin.boardCornerRadiusDp * density)
            }
        }
    }

    /** 底部留给导航栏的空白，候选内容画在它上面。 */
    fun setBottomInset(px: Int) {
        if (bottomInset == px) return
        bottomInset = px
        applyPadding()
    }

    /** 切换贴底与悬浮两种样子。 */
    fun setFloating(value: Boolean) {
        if (floating == value) return
        floating = value
        elevation = if (value) FLOAT_ELEVATION_DP * density else 0f
        invalidateOutline()
        invalidate()
    }

    /** 只留语言与键盘两个按钮的小条，悬浮时没有候选用。 */
    private var compact = false

    fun setCompact(value: Boolean) {
        if (compact == value) return
        compact = value
        pressed = null
        requestLayout()
        updateGeometry()
        invalidate()
    }

    /** 小条要多宽才放得下两个按钮。 */
    fun compactWidthPx(): Int {
        val languageWidth = max(dpPx(LANGUAGE_WIDTH_DP), controlPaint.measureText(languageLabel) + dpPx(14f))
        return (paddingLeft + paddingRight + languageWidth + dpPx(CONTROL_GAP_DP) + dpPx(KEYBOARD_WIDTH_DP)).toInt() + 1
    }

    /** 预编辑那一行的高度，小条没有这一行。 */
    private fun preeditRowPx(): Float = if (compact) 0f else dpPx(PREEDIT_ROW_DP)

    /** 按当前样子量出来的整条高度，含内边距。 */
    fun desiredHeightPx(): Int {
        val content = if (compact) dpPx(CANDIDATE_ROW_DP) else dpPx(HEIGHT_DP)
        return content.toInt() + paddingTop + paddingBottom
    }

    private fun applyPadding() {
        val horizontal = dp(PADDING_DP.toInt())
        val vertical = dp(PADDING_VERTICAL_DP.toInt())
        setPadding(horizontal, vertical, horizontal, vertical + bottomInset)
    }

    /** 换皮肤，配色与字体一起更新。 */
    fun setSkin(skin: KeyboardSkin) {
        if (this.skin == skin) return
        this.skin = skin
        applyFont()
        updateGeometry()
        invalidateOutline()
        invalidate()
    }

    /**
     * 绑定预编辑与候选；[keepPage] 为真时留在当前页与当前高亮，
     * [highlightFirst] 决定新绑的一行是否把第一条画成默认选中。
     */
    fun bind(
        preedit: CharSequence,
        items: List<String>,
        numbered: Boolean,
        hasMore: Boolean,
        keepPage: Boolean,
        highlightFirst: Boolean = numbered,
    ) {
        val oldStart = pages.getOrElse(page) { 0 }
        val oldHighlight = highlight
        this.preedit = preedit
        this.items = items
        this.numbered = numbered
        this.hasMore = hasMore
        pressed = null
        updateGeometry()
        if (keepPage && numbered) {
            highlight = when {
                items.isEmpty() -> -1
                oldHighlight < 0 -> oldStart.coerceIn(0, items.size - 1)
                else -> oldHighlight.coerceIn(0, items.size - 1)
            }
            page = if (highlight < 0) 0 else CandidatePaging.pageOf(pages, highlight)
        } else {
            page = 0
            highlight = if (items.isEmpty() || !highlightFirst) -1 else 0
        }
        invalidate()
    }

    /** 语言按钮上显示的文字。 */
    fun setLanguageLabel(label: String) {
        if (languageLabel == label) return
        languageLabel = label
        updateGeometry()
        invalidate()
    }

    /** 当前高亮的全局下标，没有候选时为 -1。 */
    val highlightIndex: Int get() = highlight

    /** 高亮某条候选，并跳到它所在的页。 */
    fun setHighlight(index: Int) {
        highlight = if (items.isEmpty()) -1 else index.coerceIn(0, items.size - 1)
        page = if (highlight < 0) 0 else CandidatePaging.pageOf(pages, highlight)
        invalidate()
    }

    /** 高亮上下移动，可跨页；移不动时返回 false。 */
    fun moveHighlight(delta: Int): Boolean {
        if (items.isEmpty() || delta == 0) return false
        val next = highlight + delta
        if (next < 0 || next >= items.size) return false
        highlight = next
        page = CandidatePaging.pageOf(pages, next)
        invalidate()
        return true
    }

    /** 翻页，翻成功后高亮落在新页第一条；翻不动时返回 false。 */
    fun pageBy(delta: Int): Boolean {
        if (pages.isEmpty() || delta == 0) return false
        val next = page + delta
        if (next < 0 || next >= pages.size) return false
        page = next
        if (numbered) highlight = pages[next]
        invalidate()
        return true
    }

    /** 当前页第 [slot] 条候选的全局下标，超出范围返回 -1。 */
    fun indexForSlot(slot: Int): Int {
        if (pages.isEmpty() || slot < 0 || slot >= currentPageSize) return -1
        return pages[page] + slot
    }

    /** 当前页的候选条数。 */
    val currentPageSize: Int
        get() = if (pages.isEmpty()) 0 else CandidatePaging.pageSize(pages, page, items.size)

    /** 是否停在最后一页。 */
    fun isLastPage(): Boolean = pages.isEmpty() || page >= pages.size - 1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> suggestedMinimumWidth
            else -> MeasureSpec.getSize(widthMeasureSpec)
        }
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            desiredHeightPx()
        }
        setMeasuredDimension(width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometry()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawBoard(canvas)
        updateSlots()
        drawPreedit(canvas)
        drawCandidates(canvas)
        drawControls(canvas)
    }

    /** 键盘整块底色，只圆上边两角。 */
    private fun drawBoard(canvas: Canvas) {
        boardRect.set(0f, 0f, width.toFloat(), height.toFloat())
        val radius = skin.boardCornerRadiusDp * density
        val bottomRadius = if (floating) radius else 0f
        boardRadii[0] = radius
        boardRadii[1] = radius
        boardRadii[2] = radius
        boardRadii[3] = radius
        boardRadii[4] = bottomRadius
        boardRadii[5] = bottomRadius
        boardRadii[6] = bottomRadius
        boardRadii[7] = bottomRadius
        boardPath.reset()
        boardPath.addRoundRect(boardRect, boardRadii, Path.Direction.CW)
        boardPaint.style = Paint.Style.FILL
        boardPaint.color = opaque(skin.keyboardBackground)
        canvas.drawPath(boardPath, boardPaint)

        val line = if (Color.alpha(skin.splitLine) == 0) skin.keyStroke else skin.splitLine
        if (floating) {
            if (Color.alpha(line) > 0) {
                dividerPaint.style = Paint.Style.STROKE
                dividerPaint.color = line
                dividerPaint.strokeWidth = density
                boardRect.inset(density / 2f, density / 2f)
                canvas.drawRoundRect(boardRect, radius, radius, dividerPaint)
            }
            return
        }
        if (Color.alpha(line) > 0) {
            dividerPaint.style = Paint.Style.FILL
            dividerPaint.color = line
            dividerPaint.strokeWidth = 1f
            val y = paddingTop / 2f
            canvas.drawLine(paddingLeft.toFloat(), y, width - paddingRight.toFloat(), y, dividerPaint)
        }
    }

    /** 组字串，太长时保留末尾；包含笔画符号时走统一矢量绘制，确保零豆腐块。 */
    private fun drawPreedit(canvas: Canvas) {
        if (preedit.isEmpty()) return
        val centerY = paddingTop + dpPx(PREEDIT_ROW_DP) / 2f
        val limit = (candidateRight - paddingLeft).coerceAtLeast(0f)
        val text = tailFitted(preedit, preeditPaint, limit)
        if (text.isEmpty()) return
        val color = if (Color.alpha(skin.candidateText) == 0) skin.keyText else skin.candidateText
        preeditPaint.color = color
        val hasStrokeSymbol = text.any { StrokeGlyphRenderer.isStrokeSymbol(it) }
        if (!hasStrokeSymbol) {
            canvas.drawText(text, paddingLeft.toFloat(), baseline(preeditPaint, centerY), preeditPaint)
            return
        }
        val textBaseline = baseline(preeditPaint, centerY)
        val strokeAdvance = preeditPaint.textSize * 0.98f
        val glyphSize = preeditPaint.textSize * 0.90f
        var x = paddingLeft.toFloat()
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            if (StrokeGlyphRenderer.isStrokeSymbol(ch)) {
                StrokeGlyphRenderer.drawStroke(
                    canvas = canvas,
                    strokeOrCode = ch,
                    cx = x + strokeAdvance / 2f,
                    cy = centerY,
                    sizePx = glyphSize,
                    color = color,
                    strokeScale = 0.96f,
                )
                x += strokeAdvance
                index++
            } else {
                val end = text.offsetByCodePoints(index, 1)
                canvas.drawText(text, index, end, x, textBaseline, preeditPaint)
                x += preeditPaint.measureText(text, index, end)
                index = end
            }
        }
    }

    /** 当前页的候选，编号加词，选中的画药丸底。 */
    private fun drawCandidates(canvas: Canvas) {
        val count = min(slotBounds.size, currentPageSize)
        if (count == 0) return
        val radiusMax = dpPx(CANDIDATE_ROW_DP) / 2f
        val radius = min(skin.cornerRadiusDp * density, radiusMax)
        canvas.save()
        canvas.clipRect(
            paddingLeft.toFloat(),
            paddingTop + preeditRowPx(),
            candidateRight,
            paddingTop + preeditRowPx() + dpPx(CANDIDATE_ROW_DP),
        )
        for (slot in 0 until count) {
            val bounds = slotBounds[slot]
            val global = pages[page] + slot
            val word = items.getOrNull(global) ?: continue
            val isHighlight = global == highlight
            val isPressed = (pressed as? Target.Slot)?.index == slot

            pillRect.set(bounds.left, bounds.top + dpPx(2f), bounds.right, bounds.bottom - dpPx(2f))
            val strong = isHighlight || isPressed
            val fill = CandidatePill.color(
                CandidatePill.base(
                    skin.candidatePillColor,
                    strong,
                    skin.candidateHighlight,
                    skin.candidateText,
                ),
                skin.candidatePillAlpha,
                strong,
            )
            pillPaint.color = fill
            if (Color.alpha(fill) > 0) {
                canvas.drawRoundRect(pillRect, radius, radius, pillPaint)
            }

            val centerY = pillRect.centerY()
            // 气泡实到一定程度时字与编号跟着换成看得清的颜色
            val board = skin.effectiveBackdrop
            val inkColor = CandidatePill.ink(
                fill,
                board,
                if (strong) skin.candidateHighlight else skin.candidateText,
            )
            var x = pillRect.left + dpPx(ITEM_PADDING_DP) / 2f
            if (numbered) {
                numberPaint.color = if (strong) {
                    inkColor
                } else {
                    CandidatePill.ink(fill, board, withAlpha(skin.candidateText, 0x99))
                }
                canvas.drawText((slot + 1).toString(), x, baseline(numberPaint, centerY), numberPaint)
                x += digitWidth + dpPx(NUMBER_GAP_DP)
            }
            val paint = if (isHighlight) boldPaint else wordPaint
            paint.color = inkColor
            canvas.drawText(word, x, baseline(paint, centerY), paint)
        }
        canvas.restore()
    }

    /** 右侧翻页箭头、语言与切换键盘按钮。 */
    private fun drawControls(canvas: Canvas) {
        if (!compact) {
            drawArrow(canvas, prevRect, LEFT_ARROW, page > 0)
            drawArrow(canvas, nextRect, RIGHT_ARROW, !isLastPage() || hasMore)
        }

        val labelPressed = pressed == Target.Language
        val labelColor = if (labelPressed) skin.candidateHighlight else withAlpha(skin.candidateText, 0xD9)
        controlPaint.color = labelColor
        canvas.drawText(
            languageLabel,
            languageRect.centerX(),
            baseline(controlPaint, languageRect.centerY()),
            controlPaint,
        )

        drawKeyboardGlyph(canvas)
    }

    private fun drawArrow(canvas: Canvas, bounds: RectF, glyph: String, enabled: Boolean) {
        val pressedNow = when (glyph) {
            LEFT_ARROW -> pressed == Target.Prev
            else -> pressed == Target.Next
        }
        controlPaint.color = when {
            pressedNow -> skin.candidateHighlight
            enabled -> withAlpha(skin.candidateText, 0xCC)
            else -> withAlpha(skin.candidateText, 0x33)
        }
        canvas.drawText(glyph, bounds.centerX(), baseline(controlPaint, bounds.centerY()), controlPaint)
    }

    /** 切换键盘的小图标。 */
    private fun drawKeyboardGlyph(canvas: Canvas) {
        val cx = keyboardRect.centerX()
        val cy = keyboardRect.centerY()
        val w = dpPx(19f)
        val h = dpPx(13f)
        glyphRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        glyphPaint.color = if (pressed == Target.Keyboard) {
            skin.candidateHighlight
        } else {
            withAlpha(skin.candidateText, 0xD9)
        }
        canvas.drawRoundRect(glyphRect, dpPx(3f), dpPx(3f), glyphPaint)
        val rowY = glyphRect.top + h * 0.42f
        canvas.drawLine(glyphRect.left + dpPx(3f), rowY, glyphRect.right - dpPx(3f), rowY, glyphPaint)
        val spaceY = glyphRect.top + h * 0.72f
        canvas.drawLine(glyphRect.left + dpPx(6f), spaceY, glyphRect.right - dpPx(6f), spaceY, glyphPaint)
    }

    /** 按当前宽度算出右侧按钮位置、候选区宽度与分页。 */
    private fun updateGeometry() {
        val viewWidth = if (width > 0) width else resources.displayMetrics.widthPixels
        val row2Center = paddingTop + preeditRowPx() + dpPx(CANDIDATE_ROW_DP) / 2f
        val half = dpPx(CONTROL_HEIGHT_DP) / 2f
        val gap = dpPx(CONTROL_GAP_DP)
        val arrowWidth = dpPx(ARROW_WIDTH_DP)
        val languageWidth = max(dpPx(LANGUAGE_WIDTH_DP), controlPaint.measureText(languageLabel) + dpPx(14f))
        val keyboardWidth = dpPx(KEYBOARD_WIDTH_DP)

        var right = (viewWidth - paddingRight).toFloat()
        keyboardRect.set(right - keyboardWidth, row2Center - half, right, row2Center + half)
        right = keyboardRect.left - gap
        languageRect.set(right - languageWidth, row2Center - half, right, row2Center + half)
        right = languageRect.left - gap
        nextRect.set(right - arrowWidth, row2Center - half, right, row2Center + half)
        right = nextRect.left
        prevRect.set(right - arrowWidth, row2Center - half, right, row2Center + half)
        candidateRight = prevRect.left - gap

        itemWidths = items.map { word ->
            var value = textWidthOf(word) + dpPx(ITEM_PADDING_DP)
            if (numbered) value += digitWidth + dpPx(NUMBER_GAP_DP)
            value
        }
        val available = (candidateRight - paddingLeft).coerceAtLeast(0f)
        pages = CandidatePaging.paginate(itemWidths, available, MAX_PER_PAGE, dpPx(ITEM_GAP_DP))
        page = if (pages.isEmpty()) 0 else page.coerceIn(0, pages.size - 1)
        highlight = if (items.isEmpty() || highlight < 0) -1 else highlight.coerceAtMost(items.size - 1)
        // 重新分页后跟着高亮所在的页走，屏幕上始终看得见键盘选中的那条
        if (highlight >= 0 && pages.isNotEmpty()) page = CandidatePaging.pageOf(pages, highlight)
    }

    /** 当前页每条候选的触摸范围。 */
    private fun updateSlots() {
        val top = paddingTop + preeditRowPx()
        val bottom = top + dpPx(CANDIDATE_ROW_DP)
        var x = paddingLeft.toFloat()
        var count = 0
        for (slot in 0 until currentPageSize) {
            val width = itemWidths.getOrNull(pages[page] + slot) ?: break
            if (count > 0 && x + width > candidateRight + 0.5f) break
            val bounds = if (count < slotBounds.size) slotBounds[count] else RectF().also { slotBounds += it }
            bounds.set(x, top, min(x + width, candidateRight), bottom)
            x += width + dpPx(ITEM_GAP_DP)
            count++
        }
        if (slotBounds.size > count) slotBounds.subList(count, slotBounds.size).clear()
    }

    /** 候选词宽度，按词缓存。 */
    private fun textWidthOf(word: String): Float {
        textWidths[word]?.let { return it }
        if (textWidths.size > MAX_WIDTH_CACHE) textWidths.clear()
        val width = max(wordPaint.measureText(word), boldPaint.measureText(word))
        textWidths[word] = width
        return width
    }

    /** 字体与字号跟着键盘走。 */
    private fun applyFont() {
        fontScale = skin.fontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
        val family = skin.typeface()
        preeditPaint.typeface = family
        wordPaint.typeface = family
        numberPaint.typeface = family
        controlPaint.typeface = family
        boldPaint.typeface = family ?: Typeface.create("sans-serif-medium", Typeface.BOLD)
        // 候选字再乘一档自己的缩放，最高不超过候选行
        val candidateSp = min(CANDIDATE_TEXT_SP * fontScale * skin.candidateTextScale, CANDIDATE_ROW_DP - 8f)
        preeditPaint.textSize = sp(PREEDIT_TEXT_SP * fontScale)
        wordPaint.textSize = sp(candidateSp)
        numberPaint.textSize = sp(NUMBER_TEXT_SP * fontScale)
        controlPaint.textSize = sp(CONTROL_TEXT_SP * fontScale)
        boldPaint.textSize = sp(candidateSp)
        textWidths.clear()
        digitWidth = ('0'..'9').maxOf { numberPaint.measureText(it.toString()) }
    }

    /** 组字串太长时截掉开头，保留末尾。 */
    private fun tailFitted(text: CharSequence, paint: Paint, maxWidth: Float): String {
        val full = text.toString()
        if (full.isEmpty()) return full
        if (paint.measureText(full) <= maxWidth) return full
        val room = maxWidth - paint.measureText(ELLIPSIS)
        if (room <= 0f) return ELLIPSIS
        var start = full.length
        while (start > 0) {
            val previous = full.offsetByCodePoints(start, -1)
            if (paint.measureText(full, previous, full.length) > room) break
            start = previous
        }
        return ELLIPSIS + full.substring(start)
    }

    private fun baseline(paint: Paint, centerY: Float): Float {
        paint.getFontMetrics(fm)
        return centerY - (fm.ascent + fm.descent) / 2f
    }

    /** 这次按下已经触发过长按，抬手时不再算点击。 */
    private var longPressed = false

    /** 按住候选不放时触发长按删除。 */
    private val longPressRunnable = Runnable {
        val target = pressed
        pressed = null
        invalidate()
        if (target is Target.Slot) {
            longPressed = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            indexForSlot(target.index).takeIf { it >= 0 }?.let { onCandidateLongClick?.invoke(it) }
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                pressed = targetAt(event.x, event.y)
                if (pressed != null) {
                    longPressed = false
                    removeCallbacks(longPressRunnable)
                    postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                    invalidate()
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop) {
                    if (pressed != null) {
                        removeCallbacks(longPressRunnable)
                        pressed = null
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                val downTarget = pressed
                val target = targetAt(event.x, event.y)
                pressed = null
                if (!longPressed && target != null && target == downTarget) {
                    performClick()
                    fire(target)
                }
                longPressed = false
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                pressed = null
                longPressed = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun fire(target: Target) {
        when (target) {
            is Target.Slot -> indexForSlot(target.index).takeIf { it >= 0 }?.let { onCandidateClick?.invoke(it) }
            Target.Prev -> onPageClick?.invoke(-1)
            Target.Next -> onPageClick?.invoke(1)
            Target.Language -> onLanguageClick?.invoke()
            Target.Keyboard -> onKeyboardClick?.invoke()
        }
    }

    /** 手指下面的按钮或候选。 */
    private fun targetAt(x: Float, y: Float): Target? {
        if (!compact && prevRect.contains(x, y)) return Target.Prev
        if (!compact && nextRect.contains(x, y)) return Target.Next
        if (languageRect.contains(x, y)) return Target.Language
        if (keyboardRect.contains(x, y)) return Target.Keyboard
        updateSlots()
        for (slot in slotBounds.indices) {
            if (slotBounds[slot].contains(x, y)) return Target.Slot(slot)
        }
        return null
    }

    private fun opaque(color: Int): Int = (color and 0x00FFFFFF) or (255 shl 24)

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    private fun dpPx(value: Float): Float = value * density

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    /** 按下目标：候选槽位或右侧四个按钮。 */
    private sealed interface Target {
        data class Slot(val index: Int) : Target
        data object Prev : Target
        data object Next : Target
        data object Language : Target
        data object Keyboard : Target
    }

    companion object {
        /** 内容高度，不含上下内边距。 */
        const val HEIGHT_DP = 56f

        /** 单页最多几条候选。 */
        const val MAX_PER_PAGE = 9

        private const val PADDING_DP = 12f
        private const val PADDING_VERTICAL_DP = 4f
        private const val FLOAT_ELEVATION_DP = 6f
        private const val PREEDIT_ROW_DP = 22f
        private const val CANDIDATE_ROW_DP = 34f
        private const val PREEDIT_TEXT_SP = 14f
        private const val CANDIDATE_TEXT_SP = 17f
        private const val NUMBER_TEXT_SP = 12f
        private const val CONTROL_TEXT_SP = 15f
        private const val ITEM_PADDING_DP = 24f
        private const val NUMBER_GAP_DP = 3f
        private const val ITEM_GAP_DP = 4f
        private const val CONTROL_GAP_DP = 4f
        private const val CONTROL_HEIGHT_DP = 28f
        private const val ARROW_WIDTH_DP = 22f
        private const val LANGUAGE_WIDTH_DP = 32f
        private const val KEYBOARD_WIDTH_DP = 32f
        private const val LEFT_ARROW = "‹"
        private const val RIGHT_ARROW = "›"
        private const val ELLIPSIS = "…"
        private const val MIN_FONT_SCALE = 0.7f
        private const val MAX_FONT_SCALE = 1.6f
        private const val MAX_WIDTH_CACHE = 512
    }
}
