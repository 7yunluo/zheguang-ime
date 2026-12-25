// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import java.text.BreakIterator
import kotlin.math.min

/**
 * 工具栏中间的智能建议胶囊：
 * - 普通/云端剪贴板建议（剪贴板/云朵图标 + 内容预览，点一下粘贴）；
 * - 带意图角标的智能剪贴板卡片（如 `[验证码] 482916`、`[链接]`、`[电话]`、`[单号]`）；
 * - 撤销胶囊模式（`↩ 撤销清空` / `↩ 撤销删除` / `↩ 撤销预测`）。
 *
 * 与候选药丸同一套配色与圆角，整体居中显示，右端带收起叉。
 */
class PasteSuggestionView(context: Context) : View(context) {

    /** 建议胶囊左侧前置图标样式。 */
    enum class IconKind {
        CLIPBOARD,
        CLOUD,
        UNDO,
    }

    /** 点按胶囊主体（粘贴或撤销）。 */
    var onPaste: (() -> Unit)? = null

    /** 点右端的叉，收起建议。 */
    var onDismiss: (() -> Unit)? = null

    private val density = resources.displayMetrics.density

    /** 候选内容的字号缩放，跟键盘字号一起变。 */
    private var fontScale = 1f
    private val textSizePx: Float
        get() = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            BASE_TEXT_SP * fontScale,
            resources.displayMetrics,
        )
    private val badgeTextSizePx: Float
        get() = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            BADGE_TEXT_SP * fontScale,
            resources.displayMetrics,
        )

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = textSizePx
        textAlign = Paint.Align.LEFT
        typeface = DEFAULT_TYPEFACE
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = badgeTextSizePx
        textAlign = Paint.Align.CENTER
        typeface = DEFAULT_TYPEFACE
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val chip = RectF()
    private val badgeRect = RectF()
    private val iconBody = RectF()
    private val iconClip = RectF()

    private var text: String = ""
    private var badge: String = ""
    private var iconKind: IconKind = IconKind.CLIPBOARD
    private var textColor: Int = 0xFFEDEDED.toInt()
    private var accentColor: Int = 0xFF8AB4F8.toInt()
    private var cornerRadiusDp: Float = 18f

    /** 当前字体，null 表示用默认系统字体。 */
    private var typeface: Typeface? = null

    private var lastTouchX = 0f

    init {
        isClickable = true
        setOnClickListener {
            // 右端那条留给叉，其余地方都是主动作（粘贴或撤销）
            if (lastTouchX >= width - dp(CROSS_HIT_DP)) onDismiss?.invoke() else onPaste?.invoke()
        }
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) lastTouchX = event.x
            false
        }
    }

    /**
     * 绑定要粘贴的内容预览，空串表示没有建议；[fromCloud] 为真时图标画成云朵，
     * [badge] 非空时在文字左侧渲染意图短标签（如 `验证码`、`链接`、`电话`、`单号`）。
     */
    fun bind(value: String, fromCloud: Boolean = false, badge: String = "") {
        val nextIcon = if (fromCloud) IconKind.CLOUD else IconKind.CLIPBOARD
        if (text == value && this.badge == badge && iconKind == nextIcon) return
        text = value
        this.badge = badge
        iconKind = nextIcon
        contentDescription = if (badge.isNotEmpty()) "$badge：$value" else value
        invalidate()
    }

    /** 绑定撤销胶囊（左端绘制 `↩` 撤销箭头，右端保留收起叉）。 */
    fun bindUndo(label: String) {
        if (text == label && badge.isEmpty() && iconKind == IconKind.UNDO) return
        text = label
        badge = ""
        iconKind = IconKind.UNDO
        contentDescription = label
        invalidate()
    }

    /** 跟随候选栏配色与圆角。 */
    fun setColors(color: Int, cornerRadius: Float, accent: Int = color) {
        if (textColor == color && cornerRadiusDp == cornerRadius && accentColor == accent) return
        textColor = color
        accentColor = accent
        cornerRadiusDp = cornerRadius
        invalidate()
    }

    /** 键盘字体与字号缩放，建议文字跟着键盘走。 */
    fun setFont(value: Typeface?, scale: Float) {
        val next = scale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
        if (typeface == value && fontScale == next) return
        typeface = value
        fontScale = next
        textPaint.typeface = value ?: DEFAULT_TYPEFACE
        textPaint.textSize = textSizePx
        badgeTextPaint.typeface = value ?: DEFAULT_TYPEFACE
        badgeTextPaint.textSize = badgeTextSizePx
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (text.isEmpty() || width == 0 || height == 0) return
        val iconSize = dp(16).toFloat()
        val iconGap = dp(8).toFloat()
        val padH = dp(14).toFloat()
        val pillHeight = min(height - dp(4), dp(42)).coerceAtLeast(dp(24)).toFloat()

        val hasBadge = badge.isNotEmpty()
        val badgePadH = dp(7).toFloat()
        val badgeGap = dp(7).toFloat()
        val badgeWidth = if (hasBadge) badgeTextPaint.measureText(badge) + badgePadH * 2f else 0f
        val leadWidth = if (hasBadge) badgeWidth + badgeGap else iconSize + iconGap

        // 气泡在整行居中，两侧让开叉的触摸区，气泡边缘不压到叉上
        val chipWidth = min(
            padH * 2f + leadWidth + textPaint.measureText(text),
            (width - dp(CROSS_HIT_DP * 2)).coerceAtLeast(dp(64)).toFloat(),
        )
        val left = (width - chipWidth) / 2f
        val top = (height - pillHeight) / 2f
        chip.set(left, top, left + chipWidth, top + pillHeight)
        val radius = min(cornerRadiusDp * density, pillHeight / 2f)
        val pillTint = if (iconKind == IconKind.UNDO || hasBadge) accentColor else textColor
        shapePaint.color = withAlpha(pillTint, if (iconKind == IconKind.UNDO) 0x1E else 0x14)
        canvas.drawRoundRect(chip, radius, radius, shapePaint)

        val textStartX = if (hasBadge) {
            val badgeH = min(pillHeight - dp(10).toFloat(), dp(22).toFloat()).coerceAtLeast(dp(16).toFloat())
            val badgeTop = top + (pillHeight - badgeH) / 2f
            val badgeLeft = left + padH
            badgeRect.set(badgeLeft, badgeTop, badgeLeft + badgeWidth, badgeTop + badgeH)
            shapePaint.color = withAlpha(accentColor, 0x2E)
            canvas.drawRoundRect(badgeRect, badgeH / 2f, badgeH / 2f, shapePaint)
            badgeTextPaint.color = accentColor
            val badgeBaseline = badgeRect.centerY() - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
            canvas.drawText(badge, badgeRect.centerX(), badgeBaseline, badgeTextPaint)
            badgeRect.right + badgeGap
        } else {
            val boxLeft = left + padH
            val boxTop = top + (pillHeight - iconSize) / 2f
            when (iconKind) {
                IconKind.CLOUD -> drawCloudIcon(canvas, boxLeft, boxTop, iconSize)
                IconKind.UNDO -> drawUndoIcon(canvas, boxLeft, boxTop, iconSize)
                IconKind.CLIPBOARD -> drawClipboardIcon(canvas, left + padH, top, pillHeight, iconSize)
            }
            boxLeft + iconSize + iconGap
        }

        textPaint.color = if (iconKind == IconKind.UNDO) accentColor else textColor
        val available = (chip.right - padH - textStartX).coerceAtLeast(0f)
        val baseline = chip.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(ellipsize(text, available), textStartX, baseline, textPaint)

        // 右端的叉，位置跟着键盘宽度走
        val crossX = width - dp(CROSS_EDGE_DP).toFloat()
        val crossY = height / 2f
        val half = dp(5).toFloat()
        iconPaint.color = withAlpha(textColor, 0xCC)
        path.reset()
        path.moveTo(crossX - half, crossY - half)
        path.lineTo(crossX + half, crossY + half)
        path.moveTo(crossX + half, crossY - half)
        path.lineTo(crossX - half, crossY + half)
        canvas.drawPath(path, iconPaint)
    }

    private fun drawClipboardIcon(canvas: Canvas, x: Float, pillTop: Float, pillHeight: Float, iconSize: Float) {
        val iconH = dp(16).toFloat()
        val iconW = dp(13).toFloat()
        val boxLeft = x + (iconSize - iconW) / 2f
        val iconTop = pillTop + (pillHeight - iconH) / 2f + dp(1).toFloat()
        iconBody.set(boxLeft, iconTop + dp(2.5f), boxLeft + iconW, iconTop + iconH)
        shapePaint.color = withAlpha(textColor, 0x2E)
        canvas.drawRoundRect(iconBody, dp(2.5f).toFloat(), dp(2.5f).toFloat(), shapePaint)
        iconPaint.color = withAlpha(textColor, 0xCC)
        canvas.drawRoundRect(iconBody, dp(2.5f).toFloat(), dp(2.5f).toFloat(), iconPaint)
        // 夹子压在板子上边，实心
        clipPaint.color = withAlpha(textColor, 0xE6)
        iconClip.set(
            boxLeft + iconW / 2f - dp(3.5f).toFloat(),
            iconTop,
            boxLeft + iconW / 2f + dp(3.5f).toFloat(),
            iconTop + dp(5).toFloat(),
        )
        canvas.drawRoundRect(iconClip, dp(1.5f).toFloat(), dp(1.5f).toFloat(), clipPaint)

        // 板子上的两条内容线
        clipPaint.color = withAlpha(textColor, 0x80)
        val lineLeft = boxLeft + dp(3).toFloat()
        val lineRight = boxLeft + iconW - dp(3).toFloat()
        val lineHeight = dp(1.3f).toFloat()
        canvas.drawRoundRect(
            RectF(lineLeft, iconTop + dp(7.5f), lineRight, iconTop + dp(7.5f) + lineHeight),
            lineHeight / 2f,
            lineHeight / 2f,
            clipPaint,
        )
        canvas.drawRoundRect(
            RectF(lineLeft, iconTop + dp(11f), lineRight, iconTop + dp(11f) + lineHeight),
            lineHeight / 2f,
            lineHeight / 2f,
            clipPaint,
        )
    }

    /** 画 `↩` 撤销箭头矢量图标。 */
    private fun drawUndoIcon(canvas: Canvas, x: Float, y: Float, size: Float) {
        fun px(nx: Float) = x + nx * size
        fun py(ny: Float) = y + ny * size
        path.reset()
        path.moveTo(px(0.38f), py(0.22f))
        path.lineTo(px(0.14f), py(0.45f))
        path.lineTo(px(0.38f), py(0.68f))
        path.moveTo(px(0.16f), py(0.45f))
        path.lineTo(px(0.62f), py(0.45f))
        path.cubicTo(px(0.84f), py(0.45f), px(0.90f), py(0.60f), px(0.84f), py(0.76f))
        path.cubicTo(px(0.80f), py(0.84f), px(0.70f), py(0.86f), px(0.56f), py(0.86f))
        iconPaint.color = accentColor
        canvas.drawPath(path, iconPaint)
    }

    /** 画云朵图标（与剪贴板图标同套淡填充 + 线框风格）。 */
    private fun drawCloudIcon(canvas: Canvas, x: Float, y: Float, size: Float) {
        fun px(nx: Float) = x + nx * size
        fun py(ny: Float) = y + ny * size
        path.reset()
        path.moveTo(px(0.26f), py(0.78f))
        path.lineTo(px(0.77f), py(0.78f))
        path.cubicTo(px(0.90f), py(0.78f), px(0.96f), py(0.69f), px(0.96f), py(0.59f))
        path.cubicTo(px(0.96f), py(0.49f), px(0.88f), py(0.41f), px(0.77f), py(0.41f))
        path.cubicTo(px(0.74f), py(0.25f), px(0.60f), py(0.17f), px(0.46f), py(0.20f))
        path.cubicTo(px(0.34f), py(0.22f), px(0.26f), py(0.31f), px(0.25f), py(0.42f))
        path.cubicTo(px(0.12f), py(0.43f), px(0.04f), py(0.51f), px(0.04f), py(0.61f))
        path.cubicTo(px(0.04f), py(0.71f), px(0.13f), py(0.78f), px(0.26f), py(0.78f))
        path.close()
        shapePaint.color = withAlpha(textColor, 0x2E)
        canvas.drawPath(path, shapePaint)
        iconPaint.color = withAlpha(textColor, 0xCC)
        canvas.drawPath(path, iconPaint)
    }

    /** 放不下时按字素簇边界截断再加省略号。 */
    private fun ellipsize(value: String, maxWidth: Float): String {
        if (maxWidth <= 0f) return ""
        if (textPaint.measureText(value) <= maxWidth) return value
        val ellipsis = "…"
        val boundaries = BreakIterator.getCharacterInstance()
        boundaries.setText(value)
        var end = boundaries.preceding(value.length)
        while (end > 0) {
            val candidate = value.take(end) + ellipsis
            if (textPaint.measureText(candidate) <= maxWidth) return candidate
            end = boundaries.preceding(end)
        }
        return ellipsis
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun dp(value: Float): Int = (value * density).toInt()

    private companion object {
        /** 叉的中心离右边多远。 */
        const val CROSS_EDGE_DP = 18

        /** 右端留给叉的触摸宽度，气泡也按它让出两侧。 */
        const val CROSS_HIT_DP = 24

        /** 建议文字的基准字号。 */
        const val BASE_TEXT_SP = 17f

        /** 意图角标短标签的基准字号。 */
        const val BADGE_TEXT_SP = 12f

        /** 字号缩放的可调范围。 */
        const val MIN_FONT_SCALE = 0.7f
        const val MAX_FONT_SCALE = 1.5f

        /** 没设自定义字体时的默认字体。 */
        val DEFAULT_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
