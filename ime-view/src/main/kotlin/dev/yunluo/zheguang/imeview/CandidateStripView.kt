// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.yunluo.zheguang.core.ColorContrast
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 横向排列的候选药丸，支持选中与点按。 */
class CandidateStripView(context: Context) : View(context) {

    var onCandidateClick: ((Int) -> Unit)? = null

    /** 长按某颗药丸，参数是候选下标。 */
    var onCandidateLongClick: ((Int) -> Unit)? = null

    private val candidates = ArrayList<String>()

    /** 要画纠错角标的候选。 */
    private var marked: Set<String> = emptySet()
    private val badge = CorrectionBadgeDrawable(0xFF8AB4F8.toInt())
    private val badgeArea = Rect()
    private val pills = ArrayList<RectF>()
    private val density = resources.displayMetrics.density
    /** 候选字基准字号 17sp，乘以 [fontScale] 与 [candidateScale] 得到实际字号。 */
    private var fontScale = 1f
    private var candidateScale = 1f
    private val textSizePx: Float
        get() = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            BASE_TEXT_SP * fontScale * candidateScale,
            resources.displayMetrics,
        )

    /** 已经量出来、正在用的字号，跟着药丸高度收过。 */
    private var appliedTextSizePx = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var selectedIndex = 0
    private var pressedIndex = -1
    private var downX = 0f
    private var downY = 0f

    /** 这次按下已经触发过长按，抬手时不再算点击。 */
    private var longPressed = false

    /** 按住不放时触发的长按。 */
    private val longPressRunnable = Runnable {
        val index = pressedIndex
        if (index < 0) return@Runnable
        longPressed = true
        pressedIndex = -1
        invalidate()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onCandidateLongClick?.invoke(index)
    }

    private var textColor = 0xFFEDEDED.toInt()
    private var highlightColor = 0xFF8AB4F8.toInt()
    private var pillColor = 0xFFFFFFFF.toInt()

    private var cornerRadiusDp = 18f

    /** 候选气泡的不透明度：0 为不画，1f 为实心。 */
    private var pillAlpha = 0.08f

    /** 指定的气泡颜色，0 表示按强调色与候选文字色自动取。 */
    private var pillBaseColor = 0

    /** 候选栏底下的实际颜色，用来算气泡里的字。 */
    private var backdrop = 0xFF000000.toInt()

    /** 当前字体，null 表示用默认系统字体。 */
    private var typeface: Typeface? = null

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = textSizePx
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = textSizePx
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** 候选词的文字宽度。 */
    /** 与候选一一对应的注释，空表时按没有注释排版。 */
    private var comments: List<String> = emptyList()

    /** 注释用的画笔：字号比候选小一档、颜色淡一档。 */
    private val commentPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** scrollX=0 时候选条起始的额外留白（跟随键盘左边界，向左滚时可滚进最左边缘）。 */
    private var startInsetPx = 0

    /** 单字候选药丸的最小宽度（dp）；0 表示沿用默认自适应宽度，笔画模式可设为 48dp 增大热区。 */
    private var minSingleCharWidthDp = 0f

    private val textWidths = HashMap<String, Float>()
    private val fmCache = Paint.FontMetrics()

    /** 量墨迹用的临时矩形：字与读音各一份，量宽与绘制共用同一套数字。 */
    private val inkRect = Rect()
    private val commentInkRect = Rect()


    init {
        isClickable = true
    }

    /**
     * 更新候选词；[selected] 小于 0 表示不选中，[marks] 里的候选在右上角画纠错角标，
     * [comments] 是与候选一一对应的注释（手写候选的拼音读音），空串表示这一条不画。
     */
    fun setCandidates(
        values: List<String>,
        selected: Int = 0,
        marks: Set<String> = emptySet(),
        comments: List<String> = emptyList(),
    ) {
        val next = if (values.isEmpty() || selected < 0) -1 else selected.coerceIn(0, values.size - 1)
        val nextComments = if (comments.size == values.size) comments else emptyList()
        if (marked != marks) {
            marked = marks
            invalidate()
        }
        // 内容与选中都没变就不动，保住正在按下的药丸
        if (selectedIndex == next && candidates == values && this.comments == nextComments) return
        candidates.clear()
        candidates.addAll(values)
        this.comments = nextComments
        selectedIndex = next
        pressedIndex = -1
        requestLayout()
        invalidate()
    }

    /** 更新候选配色。 */
    /** 候选药丸的圆角，与键盘皮肤一致。 */
    fun setCornerRadiusDp(value: Float) {
        if (cornerRadiusDp == value) return
        cornerRadiusDp = value
        invalidate()
    }

    fun setColors(text: Int, highlight: Int, pill: Int) {
        if (textColor == text && highlightColor == highlight && pillColor == pill) return
        textColor = text
        highlightColor = highlight
        pillColor = pill
        invalidate()
    }

    /** 键盘字体与字号缩放，候选字跟着键盘走。 */
    fun setFont(typeface: Typeface?, scale: Float) {
        val next = scale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
        if (this.typeface == typeface && fontScale == next) return
        this.typeface = typeface
        fontScale = next
        textPaint.typeface = typeface ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
        boldPaint.typeface = typeface ?: Typeface.create("sans-serif-medium", Typeface.BOLD)
        applyTextSize(height)
        requestLayout()
        invalidate()
    }

    /** 候选字自己的字号缩放，在键盘字号之外再乘一次。 */
    fun setCandidateScale(value: Float) {
        val next = value.coerceIn(MIN_CANDIDATE_SCALE, MAX_CANDIDATE_SCALE)
        if (candidateScale == next) return
        candidateScale = next
        applyTextSize(height)
        requestLayout()
        invalidate()
    }

    /** 候选气泡的不透明度，0 时只剩候选文字。 */
    fun setPillAlpha(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (pillAlpha == next) return
        pillAlpha = next
        invalidate()
    }

    /** 候选栏底下的实际颜色，气泡里的字按它算对比度。 */
    fun setBackdrop(color: Int) {
        val next = (color and 0x00FFFFFF) or (0xFF shl 24)
        if (backdrop == next) return
        backdrop = next
        invalidate()
    }

    /** 指定的候选气泡颜色，0 表示按强调色与候选文字色自动取。 */
    fun setPillColor(color: Int) {
        if (pillBaseColor == color) return
        pillBaseColor = color
        invalidate()
    }

    /** 候选列表起始留白：刚出现时对齐键盘左边界，向左滚动时允许滚到候选栏最左侧。 */
    fun setStartInset(px: Int) {
        val next = px.coerceAtLeast(0)
        if (startInsetPx == next) return
        startInsetPx = next
        requestLayout()
        invalidate()
    }

    /** 设置单字候选药丸最小宽度（dp），0 表示关闭底限。 */
    fun setMinSingleCharWidthDp(dp: Float) {
        val next = dp.coerceAtLeast(0f)
        if (minSingleCharWidthDp == next) return
        minSingleCharWidthDp = next
        requestLayout()
        invalidate()
    }

    /** 按视口高度算出实际字号：不高于药丸，上下各留 [TEXT_PADDING_DP]。 */
    private fun applyTextSize(viewHeight: Int) {
        val pill = pillHeightOf(viewHeight)
        val limit = (pill - dp(TEXT_PADDING_DP * 2)).coerceAtLeast(dp(TEXT_PADDING_DP * 2)).toFloat()
        val size = min(textSizePx, limit)
        if (size == appliedTextSizePx) return
        appliedTextSizePx = size
        textPaint.textSize = size
        boldPaint.textSize = size
        commentPaint.textSize = 0f
        textWidths.clear()
    }

    /** 药丸高度：贴着候选栏上下各留 4dp，最多 42dp。 */
    private fun pillHeightOf(viewHeight: Int): Int =
        min(viewHeight - dp(4), dp(42)).coerceAtLeast(dp(24))

    /** 设置当前选中的候选位置，小于 0 表示不选中。 */
    fun setSelected(index: Int) {
        val next = if (candidates.isEmpty() || index < 0) -1 else index.coerceIn(0, candidates.size - 1)
        if (selectedIndex == next) return
        selectedIndex = next
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            dp(44)
        }
        // 字号要按药丸高度收一遍再量宽度，否则文字会顶出药丸
        applyTextSize(height)
        val gap = dp(6).toFloat()
        var x = dp(2).toFloat() + if (candidates.isEmpty()) 0 else startInsetPx
        var count = 0
        candidates.forEachIndexed { index, candidate ->
            val comment = comments.getOrNull(index).orEmpty()
            val width = if (comment.isEmpty()) {
                val base = textWidthOf(candidate) + dp(28)
                if (minSingleCharWidthDp > 0f && candidate.codePointCount(0, candidate.length) == 1) {
                    max(base, minSingleCharWidthDp * density)
                } else {
                    base
                }
            } else {
                val paint = if (index == selectedIndex) boldPaint else textPaint
                syncCommentPaint()
                inkWidth(paint, candidate, inkRect) +
                    inkWidth(commentPaint, comment, commentInkRect) +
                    dp(COMMENT_GAP_DP + COMMENT_PADDING_DP * 2)
            }
            // 药丸矩形复用，只在候选变多时才新建
            val pill = if (count < pills.size) pills[count] else RectF().also { pills += it }
            pill.set(x, 0f, x + width, height.toFloat())
            x += width + gap
            count++
        }
        if (pills.size > count) pills.subList(count, pills.size).clear()
        setMeasuredDimension(max(x.toInt() + dp(2), suggestedMinimumWidth), height)
    }

    /** 一段文字的墨迹宽度，不含字形自带的左右留白。 */
    private fun inkWidth(paint: Paint, text: String, rect: Rect): Float {
        if (text.isEmpty()) return 0f
        paint.getTextBounds(text, 0, text.length, rect)
        return rect.width().toFloat()
    }

    /** 注释字号跟候选字号联动，比候选小一档。 */
    private fun syncCommentPaint() {
        val size = textPaint.textSize * COMMENT_SCALE
        if (commentPaint.textSize == size) return
        commentPaint.textSize = size
        commentPaint.typeface = textPaint.typeface
    }

    /** 候选词的文字宽度，按词缓存。 */
    private fun textWidthOf(candidate: String): Float {
        textWidths[candidate]?.let { return it }
        if (textWidths.size > MAX_WIDTH_CACHE) textWidths.clear()
        val width = max(textPaint.measureText(candidate), boldPaint.measureText(candidate))
        textWidths[candidate] = width
        return width
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 药丸高度：贴着候选栏上下各留 4dp，最多 42dp
        val pillHeight = pillHeightOf(height).toFloat()
        val top = (height - pillHeight) / 2f
        // 圆角跟键盘按键圆角走，最多到药丸半高（等于完全圆头）
        val radius = min(cornerRadiusDp * density, pillHeight / 2f)
        // 只画落在可视区间里的药丸，候选多时不必全部绘制
        val host = parent as? View
        val visibleLeft = host?.scrollX ?: 0
        val visibleRight = visibleLeft + (host?.width ?: width)
        pills.forEachIndexed { index, pill ->
            if (pill.right < visibleLeft || pill.left > visibleRight) return@forEachIndexed
            rect.set(pill.left, top, pill.right, top + pillHeight)
            val selected = index == selectedIndex
            val pressed = index == pressedIndex
            val strong = selected || pressed

            val fill = CandidatePill.color(
                CandidatePill.base(pillBaseColor, strong, highlightColor, pillColor),
                pillAlpha,
                strong,
            )
            pillPaint.color = fill
            canvas.drawRoundRect(rect, radius, radius, pillPaint)

            val paint = if (selected) boldPaint else textPaint
            val ink = CandidatePill.ink(fill, backdrop, if (strong) highlightColor else textColor)
            paint.color = ink
            paint.getFontMetrics(fmCache)
            val baseline = rect.centerY() - (fmCache.ascent + fmCache.descent) / 2f
            val comment = comments.getOrNull(index).orEmpty()
            if (comment.isEmpty()) {
                canvas.drawText(candidates[index], (rect.left + rect.right) / 2f, baseline, paint)
            } else {
                // 有注释时按「字的墨迹 + 读音的墨迹」排版：字形自带的两侧留白都不算，括号紧贴字
                syncCommentPaint()
                val textInk = inkWidth(paint, candidates[index], inkRect)
                val commentInk = inkWidth(commentPaint, comment, commentInkRect)
                val contentLeft = rect.left + dp(COMMENT_PADDING_DP)
                canvas.drawText(candidates[index], contentLeft - inkRect.left, baseline, paint)
                commentPaint.color = withAlpha(ink, COMMENT_ALPHA)
                canvas.drawText(
                    comment,
                    contentLeft + textInk + dp(COMMENT_GAP_DP) - commentInkRect.left,
                    baseline,
                    commentPaint,
                )
            }
            if (candidates[index] in marked) {
                val size = dp(BADGE_DP)
                val inset = dp(BADGE_INSET_DP)
                badgeArea.set(
                    (rect.right - inset - size).toInt(),
                    (rect.top + inset).toInt(),
                    (rect.right - inset).toInt(),
                    (rect.top + inset + size).toInt(),
                )
                badge.color = withAlpha(highlightColor, 0xD9)
                badge.drawAt(canvas, badgeArea)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                pressedIndex = indexAt(event.x, event.y)
                if (pressedIndex >= 0) {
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
                    if (pressedIndex >= 0) {
                        removeCallbacks(longPressRunnable)
                        pressedIndex = -1
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                val index = indexAt(event.x, event.y)
                if (!longPressed && index >= 0 && index == pressedIndex) {
                    selectedIndex = index
                    performClick()
                    onCandidateClick?.invoke(index)
                }
                pressedIndex = -1
                longPressed = false
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                pressedIndex = -1
                longPressed = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun indexAt(x: Float, y: Float): Int {
        if (y < 0f || y > height) return -1
        return pills.indexOfFirst { x >= it.left && x < it.right }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        /** 纠错角标边长与离药丸边缘的距离。 */
        const val BADGE_DP = 10
        const val BADGE_INSET_DP = 4

        /** 文字宽度缓存的条目上限。 */
        const val MAX_WIDTH_CACHE = 512

        /** 候选字基准字号。 */
        const val BASE_TEXT_SP = 17f

        /** 字号缩放的可调范围。 */
        const val MIN_FONT_SCALE = 0.7f
        const val MAX_FONT_SCALE = 1.6f

        /** 候选字自己那一档缩放的可调范围。 */
        const val MIN_CANDIDATE_SCALE = 0.6f
        const val MAX_CANDIDATE_SCALE = 1.6f

        /** 候选字离药丸上下边缘留的空白。 */
        const val TEXT_PADDING_DP = 4

        /** 注释字号是候选字号的这个比例。 */
        const val COMMENT_SCALE = 0.6f

        /** 注释颜色的透明度。 */
        const val COMMENT_ALPHA = 0xB0

        /** 候选与注释之间的距离。 */
        const val COMMENT_GAP_DP = 1

        /** 带注释的药丸左右各留的空白。 */
        const val COMMENT_PADDING_DP = 10


    }
}

/**
 * 候选气泡的画法。
 *
 * 未选中的候选用候选文字色的淡底，选中与按下的那颗更实一档；
 * 气泡里的字按「气泡叠在候选栏底色上」的实际颜色挑，任何不透明度下都看得清。
 */
object CandidatePill {

    /** 选中与按下那颗相对普通气泡的实心倍数。 */
    const val STRONG_FACTOR = 2f

    /** 气泡底色：设了就用它，没设时选中那颗用 [highlight]、其余用 [normal]。 */
    fun base(custom: Int, strong: Boolean, highlight: Int, normal: Int): Int =
        if (custom != 0) custom else if (strong) highlight else normal

    /** 气泡实际画上去的颜色，[alpha] 为 1f 时实心，0 时不画。 */
    fun color(base: Int, alpha: Float, strong: Boolean): Int {
        val ratio = if (strong) (alpha * STRONG_FACTOR).coerceAtMost(1f) else alpha
        val value = (ratio.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        return (base and 0x00FFFFFF) or (value shl 24)
    }

    /** 气泡里字的颜色：与气泡叠在 [backdrop] 上的实际颜色对比度不够就换成黑或白。 */
    fun ink(pill: Int, backdrop: Int, preferred: Int): Int {
        val ink = ColorContrast.readableOn(ColorContrast.composite(pill, backdrop), preferred)
        return (ink and 0x00FFFFFF) or (preferred and 0xFF000000.toInt())
    }
}
