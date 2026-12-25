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
import android.view.ViewConfiguration
import dev.yunluo.zheguang.core.ClipboardIntent
import dev.yunluo.zheguang.core.ColorContrast
import dev.yunluo.zheguang.core.PasteSuggestionLayout
import dev.yunluo.zheguang.core.PasteSuggestionTarget
import java.text.BreakIterator
import kotlin.math.max
import kotlin.math.min

/**
 * 工具栏中间的智能建议胶囊：
 * - 普通/云端剪贴板建议（剪贴板/云朵图标 + 内容预览，点一下粘贴）；
 * - 带意图角标的智能剪贴板卡片（如 `[验证码] 482916`、`[链接]`、`[电话]`、`[单号]`）；
 * - 当智能提取结果与原始剪贴板全文不同时，在主胶囊右侧展示「完整粘贴」按钮。
 *
 * 与候选药丸同一套配色与圆角，整体居中显示，右端带收起叉。
 */
class PasteSuggestionView(context: Context) : View(context) {

    /** 建议胶囊左侧前置图标样式。 */
    enum class IconKind {
        CLIPBOARD,
        CLOUD,
    }

    /** 点按胶囊主体，把建议内容粘贴进去。 */
    var onPaste: (() -> Unit)? = null

    /** 点按右侧「完整粘贴」按钮，把剪贴板原始全文粘贴进去。 */
    var onFullPaste: (() -> Unit)? = null

    /** 点右端的叉，收起建议。 */
    var onDismiss: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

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
    private val fullPasteTextSizePx: Float
        get() = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            FULL_PASTE_TEXT_SP * fontScale.coerceIn(FULL_PASTE_MIN_FONT_SCALE, FULL_PASTE_MAX_FONT_SCALE),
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
    private val fullPasteTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = fullPasteTextSizePx
        textAlign = Paint.Align.CENTER
        typeface = DEFAULT_TYPEFACE
    }
    private val fullPasteStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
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
    private val fullPasteRect = RectF()
    private val strokeRect = RectF()
    private val iconBody = RectF()
    private val iconClip = RectF()

    private var text: String = ""
    private var badge: String = ""
    private var showFullPaste: Boolean = false
    private var iconKind: IconKind = IconKind.CLIPBOARD
    private var textColor: Int = 0xFFEDEDED.toInt()
    private var accentColor: Int = 0xFF8AB4F8.toInt()
    private var backdrop: Int = 0xFF1B1B1D.toInt()
    private var cornerRadiusDp: Float = 18f

    /** 当前字体，null 表示用默认系统字体。 */
    private var typeface: Typeface? = null

    private var pressedTarget: PasteSuggestionTarget = PasteSuggestionTarget.NONE
    private var handlingTouchUp: Boolean = false

    init {
        isClickable = true
    }

    /**
     * 绑定要粘贴的内容预览，空串表示没有建议；[fromCloud] 为真时图标画成云朵，
     * [badge] 非空时在文字左侧渲染意图短标签（如 `验证码`、`链接`、`电话`、`单号`），
     * [showFullPaste] 为真时在主胶囊右侧展示「完整粘贴」按钮。
     */
    fun bind(
        value: String,
        fromCloud: Boolean = false,
        badge: String = "",
        showFullPaste: Boolean = false,
    ) {
        val nextIcon = if (fromCloud) IconKind.CLOUD else IconKind.CLIPBOARD
        if (text == value && this.badge == badge && iconKind == nextIcon && this.showFullPaste == showFullPaste) {
            return
        }
        text = value
        this.badge = badge
        iconKind = nextIcon
        this.showFullPaste = showFullPaste
        pressedTarget = PasteSuggestionTarget.NONE
        contentDescription = buildString {
            if (badge.isNotEmpty()) append("$badge：")
            append(value)
            if (showFullPaste) append("，右侧可${ClipboardIntent.FULL_PASTE_LABEL}")
        }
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

    /** 候选栏背后实际可见的不透明背景色，用来在浅色/深色/自定义壁纸主题下校对对比度。 */
    fun setBackdrop(color: Int) {
        val opaque = (color and 0x00FFFFFF) or (0xFF shl 24)
        if (backdrop == opaque) return
        backdrop = opaque
        invalidate()
    }

    /** 键盘字体与字号缩放，建议文字跟着键盘走。 */
    fun setFont(value: Typeface?, scale: Float) {
        val next = scale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
        if (typeface == value && fontScale == next) return
        typeface = value
        fontScale = next
        val resolvedTypeface = value ?: DEFAULT_TYPEFACE
        textPaint.typeface = resolvedTypeface
        textPaint.textSize = textSizePx
        badgeTextPaint.typeface = resolvedTypeface
        badgeTextPaint.textSize = badgeTextSizePx
        fullPasteTextPaint.typeface = resolvedTypeface
        fullPasteTextPaint.textSize = fullPasteTextSizePx
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || text.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val layout = computeLayout() ?: return false
                val target = layout.hitTest(event.x)
                if (pressedTarget != target) {
                    pressedTarget = target
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedTarget != PasteSuggestionTarget.NONE) {
                    val outsideY = event.y < -touchSlop || event.y > height + touchSlop
                    val current = if (outsideY) {
                        PasteSuggestionTarget.NONE
                    } else {
                        computeLayout()?.hitTest(event.x) ?: PasteSuggestionTarget.NONE
                    }
                    if (current != pressedTarget) {
                        pressedTarget = PasteSuggestionTarget.NONE
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (pressedTarget != PasteSuggestionTarget.NONE) {
                    pressedTarget = PasteSuggestionTarget.NONE
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val target = pressedTarget
                pressedTarget = PasteSuggestionTarget.NONE
                if (target != PasteSuggestionTarget.NONE) {
                    invalidate()
                    handlingTouchUp = true
                    try {
                        performClick()
                    } finally {
                        handlingTouchUp = false
                    }
                    when (target) {
                        PasteSuggestionTarget.PRIMARY_PASTE -> onPaste?.invoke()
                        PasteSuggestionTarget.FULL_PASTE -> onFullPaste?.invoke()
                        PasteSuggestionTarget.DISMISS -> onDismiss?.invoke()
                        PasteSuggestionTarget.NONE -> Unit
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        val handled = super.performClick()
        if (!handlingTouchUp && text.isNotEmpty()) {
            onPaste?.invoke()
            return true
        }
        return handled
    }

    private fun computePillHeight(): Float =
        min(height - dp(4), dp(42)).coerceAtLeast(dp(24)).toFloat()

    private fun syncFullPasteTextSize(pillHeight: Float) {
        val maxSize = (pillHeight - dp(8)).coerceAtLeast(dp(10).toFloat())
        val targetSize = min(fullPasteTextSizePx, maxSize)
        if (fullPasteTextPaint.textSize != targetSize) {
            fullPasteTextPaint.textSize = targetSize
        }
    }

    private fun computeLayout(): PasteSuggestionLayout? {
        if (text.isEmpty() || width <= 0 || height <= 0) return null
        val pillHeight = computePillHeight()
        syncFullPasteTextSize(pillHeight)
        val padH = dp(if (showFullPaste) DUAL_PAD_H_DP else SINGLE_PAD_H_DP).toFloat()
        val hasBadge = badge.isNotEmpty()
        val leadWidth = if (hasBadge) {
            badgeTextPaint.measureText(badge) + dp(BADGE_PAD_H_DP) * 2f + dp(BADGE_GAP_DP)
        } else {
            dp(ICON_SIZE_DP).toFloat() + dp(ICON_GAP_DP)
        }
        val desiredPrimaryWidth = padH * 2f + leadWidth + textPaint.measureText(text)
        val fullPasteWidth = if (showFullPaste) {
            max(
                fullPasteTextPaint.measureText(ClipboardIntent.FULL_PASTE_LABEL) + dp(FULL_PASTE_PAD_H_DP) * 2f,
                dp(FULL_PASTE_MIN_WIDTH_DP).toFloat(),
            )
        } else {
            0f
        }
        return PasteSuggestionLayout.compute(
            totalWidth = width.toFloat(),
            desiredPrimaryWidth = desiredPrimaryWidth,
            minPrimaryWidth = dp(MIN_CHIP_WIDTH_DP).toFloat(),
            showFullPaste = showFullPaste,
            fullPasteWidth = fullPasteWidth,
            actionGap = dp(ACTION_GAP_DP).toFloat(),
            sideMargin = dp(SIDE_MARGIN_DP).toFloat(),
            crossEdge = dp(CROSS_EDGE_DP).toFloat(),
            crossHitWidth = dp(CROSS_HIT_DP).toFloat(),
            crossGap = dp(CROSS_GAP_DP).toFloat(),
            primaryTouchSlack = dp(PRIMARY_TOUCH_SLACK_DP).toFloat(),
            fullPasteRightTouchSlack = dp(FULL_PASTE_RIGHT_TOUCH_SLACK_DP).toFloat(),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = computeLayout() ?: return
        val iconSize = dp(ICON_SIZE_DP).toFloat()
        val iconGap = dp(ICON_GAP_DP).toFloat()
        val padH = dp(if (showFullPaste) DUAL_PAD_H_DP else SINGLE_PAD_H_DP).toFloat()
        val pillHeight = computePillHeight()
        val top = (height - pillHeight) / 2f
        val radius = min(cornerRadiusDp * density, pillHeight / 2f)
        val hasBadge = badge.isNotEmpty()
        val badgePadH = dp(BADGE_PAD_H_DP).toFloat()
        val badgeGap = dp(BADGE_GAP_DP).toFloat()
        val badgeWidth = if (hasBadge) badgeTextPaint.measureText(badge) + badgePadH * 2f else 0f
        val opaqueText = opaque(textColor)
        val opaqueAccent = opaque(accentColor)

        if (layout.primarySpan.width > 0f) {
            val left = layout.primarySpan.left
            chip.set(left, top, layout.primarySpan.right, top + pillHeight)
            val pillTint = if (hasBadge) accentColor else textColor
            val primaryAlpha = if (pressedTarget == PasteSuggestionTarget.PRIMARY_PASTE) 0x28 else 0x14
            val primaryFill = withAlpha(pillTint, primaryAlpha)
            shapePaint.color = primaryFill
            canvas.drawRoundRect(chip, radius, radius, shapePaint)

            val primarySurface = ColorContrast.composite(primaryFill, backdrop)
            val readablePrimaryText = ColorContrast.readableOn(primarySurface, opaqueText)

            canvas.save()
            canvas.clipRect(chip)
            val textStartX = if (hasBadge) {
                val badgeH = min(pillHeight - dp(10).toFloat(), dp(22).toFloat()).coerceAtLeast(dp(16).toFloat())
                val badgeTop = top + (pillHeight - badgeH) / 2f
                val badgeLeft = left + padH
                badgeRect.set(badgeLeft, badgeTop, badgeLeft + badgeWidth, badgeTop + badgeH)
                val badgeFill = withAlpha(accentColor, 0x2E)
                shapePaint.color = badgeFill
                canvas.drawRoundRect(badgeRect, badgeH / 2f, badgeH / 2f, shapePaint)
                val badgeSurface = ColorContrast.composite(badgeFill, primarySurface)
                badgeTextPaint.color = ColorContrast.accentOn(badgeSurface, opaqueAccent)
                val badgeBaseline = badgeRect.centerY() - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
                canvas.drawText(badge, badgeRect.centerX(), badgeBaseline, badgeTextPaint)
                badgeRect.right + badgeGap
            } else {
                val boxLeft = left + padH
                val boxTop = top + (pillHeight - iconSize) / 2f
                when (iconKind) {
                    IconKind.CLOUD -> drawCloudIcon(canvas, boxLeft, boxTop, iconSize, readablePrimaryText)
                    IconKind.CLIPBOARD -> drawClipboardIcon(canvas, boxLeft, top, pillHeight, iconSize, readablePrimaryText)
                }
                boxLeft + iconSize + iconGap
            }

            textPaint.color = readablePrimaryText
            val available = (chip.right - padH - textStartX).coerceAtLeast(0f)
            val baseline = chip.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(ellipsize(text, available), textStartX, baseline, textPaint)
            canvas.restore()
        }

        val fullSpan = layout.fullPasteSpan
        val readableOnBackdrop = ColorContrast.readableOn(backdrop, opaqueText)
        if (showFullPaste && fullSpan != null && fullSpan.width > 0f) {
            fullPasteRect.set(fullSpan.left, top, fullSpan.right, top + pillHeight)
            val fullPressed = pressedTarget == PasteSuggestionTarget.FULL_PASTE
            val buttonFill = withAlpha(readableOnBackdrop, if (fullPressed) 0x30 else 0x18)
            shapePaint.color = buttonFill
            canvas.drawRoundRect(fullPasteRect, radius, radius, shapePaint)

            val halfStroke = fullPasteStrokePaint.strokeWidth / 2f
            strokeRect.set(
                fullPasteRect.left + halfStroke,
                fullPasteRect.top + halfStroke,
                fullPasteRect.right - halfStroke,
                fullPasteRect.bottom - halfStroke,
            )
            val strokeRadius = (radius - halfStroke).coerceAtLeast(0f)
            fullPasteStrokePaint.color = withAlpha(readableOnBackdrop, if (fullPressed) 0x58 else 0x32)
            canvas.drawRoundRect(strokeRect, strokeRadius, strokeRadius, fullPasteStrokePaint)

            val buttonSurface = ColorContrast.composite(buttonFill, backdrop)
            fullPasteTextPaint.color = ColorContrast.readableOn(buttonSurface, opaqueText)
            val buttonBaseline =
                fullPasteRect.centerY() - (fullPasteTextPaint.descent() + fullPasteTextPaint.ascent()) / 2f
            canvas.drawText(
                ClipboardIntent.FULL_PASTE_LABEL,
                fullPasteRect.centerX(),
                buttonBaseline,
                fullPasteTextPaint,
            )
        }

        // 右端的叉，位置跟着键盘宽度走
        val crossX = layout.crossCenterX
        val crossY = height / 2f
        if (pressedTarget == PasteSuggestionTarget.DISMISS) {
            shapePaint.color = withAlpha(readableOnBackdrop, 0x20)
            canvas.drawCircle(crossX, crossY, dp(13).toFloat(), shapePaint)
        }
        val half = dp(5).toFloat()
        iconPaint.color = withAlpha(readableOnBackdrop, 0xCC)
        path.reset()
        path.moveTo(crossX - half, crossY - half)
        path.lineTo(crossX + half, crossY + half)
        path.moveTo(crossX + half, crossY - half)
        path.lineTo(crossX - half, crossY + half)
        canvas.drawPath(path, iconPaint)
    }

    private fun drawClipboardIcon(
        canvas: Canvas,
        x: Float,
        pillTop: Float,
        pillHeight: Float,
        iconSize: Float,
        tintColor: Int,
    ) {
        val iconH = dp(16).toFloat()
        val iconW = dp(13).toFloat()
        val boxLeft = x + (iconSize - iconW) / 2f
        val iconTop = pillTop + (pillHeight - iconH) / 2f + dp(1).toFloat()
        iconBody.set(boxLeft, iconTop + dp(2.5f), boxLeft + iconW, iconTop + iconH)
        shapePaint.color = withAlpha(tintColor, 0x2E)
        canvas.drawRoundRect(iconBody, dp(2.5f).toFloat(), dp(2.5f).toFloat(), shapePaint)
        iconPaint.color = withAlpha(tintColor, 0xCC)
        canvas.drawRoundRect(iconBody, dp(2.5f).toFloat(), dp(2.5f).toFloat(), iconPaint)
        // 夹子压在板子上边，实心
        clipPaint.color = withAlpha(tintColor, 0xE6)
        iconClip.set(
            boxLeft + iconW / 2f - dp(3.5f).toFloat(),
            iconTop,
            boxLeft + iconW / 2f + dp(3.5f).toFloat(),
            iconTop + dp(5).toFloat(),
        )
        canvas.drawRoundRect(iconClip, dp(1.5f).toFloat(), dp(1.5f).toFloat(), clipPaint)

        // 板子上的两条内容线
        clipPaint.color = withAlpha(tintColor, 0x80)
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

    /** 画云朵图标（与剪贴板图标同套淡填充 + 线框风格）。 */
    private fun drawCloudIcon(canvas: Canvas, x: Float, y: Float, size: Float, tintColor: Int) {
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
        shapePaint.color = withAlpha(tintColor, 0x2E)
        canvas.drawPath(path, shapePaint)
        iconPaint.color = withAlpha(tintColor, 0xCC)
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

    private fun opaque(color: Int): Int = (color and 0x00FFFFFF) or (0xFF shl 24)

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun dp(value: Float): Int = (value * density).toInt()

    private companion object {
        const val ICON_SIZE_DP = 16
        const val ICON_GAP_DP = 8
        const val BADGE_PAD_H_DP = 7
        const val BADGE_GAP_DP = 7

        /** 单胶囊与双按钮态下主胶囊的左右内边距。 */
        const val SINGLE_PAD_H_DP = 14
        const val DUAL_PAD_H_DP = 12

        /** 主胶囊最小宽度，避免窄屏完全塌陷。 */
        const val MIN_CHIP_WIDTH_DP = 64

        /** 主建议胶囊与右侧「完整粘贴」按钮之间的间距。 */
        const val ACTION_GAP_DP = 6

        /** 双按钮态下左侧留白。 */
        const val SIDE_MARGIN_DP = 4

        /** 「完整粘贴」按钮水平内边距与最小宽度。 */
        const val FULL_PASTE_PAD_H_DP = 10
        const val FULL_PASTE_MIN_WIDTH_DP = 56

        /** 叉的中心离右边多远。 */
        const val CROSS_EDGE_DP = 16

        /** 右端留给叉的触摸宽度。 */
        const val CROSS_HIT_DP = 32

        /** 「完整粘贴」按钮右边缘与收起叉触摸区之间的视觉间隔。 */
        const val CROSS_GAP_DP = 4

        /** 主胶囊左侧与「完整粘贴」右侧的触摸容差。 */
        const val PRIMARY_TOUCH_SLACK_DP = 12
        const val FULL_PASTE_RIGHT_TOUCH_SLACK_DP = 8

        /** 建议文字的基准字号。 */
        const val BASE_TEXT_SP = 17f

        /** 意图角标短标签的基准字号。 */
        const val BADGE_TEXT_SP = 12f

        /** 右侧「完整粘贴」按钮的基准字号与字号缩放上下限。 */
        const val FULL_PASTE_TEXT_SP = 13f
        const val FULL_PASTE_MIN_FONT_SCALE = 0.85f
        const val FULL_PASTE_MAX_FONT_SCALE = 1.25f

        /** 字号缩放的可调范围。 */
        const val MIN_FONT_SCALE = 0.7f
        const val MAX_FONT_SCALE = 1.5f

        /** 没设自定义字体时的默认字体。 */
        val DEFAULT_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
