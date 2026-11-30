// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.animation.DecelerateInterpolator
import dev.yunluo.zheguang.imeview.KeyboardSkin

/** 长按语言键弹出的垂直语言滑块。 */
@SuppressLint("ViewConstructor")
class LanguagePickerView(context: Context) : View(context) {

    /** 滑块里的一种语言。 */
    data class Item(val code: String, val label: String, val shortLabel: String)

    /** 手指换选到另一种语言时触发。 */
    var onSelectionChanged: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val itemHeightPx = ITEM_DP * density
    private val paddingPx = PADDING_DP * density
    private val trackX = TRACK_X_DP * density
    private val textX = TEXT_X_DP * density
    private val rect = RectF()
    private var items: List<Item> = emptyList()
    private var selected = 0
    private var skin: KeyboardSkin? = null
    private var fontScale = 1f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = DEFAULT_NAME_TYPEFACE
    }
    private val shortPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = DEFAULT_SHORT_TYPEFACE
    }

    init {
        elevation = 10f * density
        contentDescription = "选择语言"
        setWillNotDraw(false)
    }

    /** 填入语言列表、当前语言与皮肤。 */
    fun bind(items: List<Item>, selectedCode: String, skin: KeyboardSkin) {
        this.items = items
        this.skin = skin
        fontScale = skin.fontScale
        // 没设键盘字体时保留各自的中黑/常规字形
        val typeface = skin.typeface()
        namePaint.typeface = typeface ?: DEFAULT_NAME_TYPEFACE
        shortPaint.typeface = typeface ?: DEFAULT_SHORT_TYPEFACE
        selected = items.indexOfFirst { it.code == selectedCode }.coerceAtLeast(0)
        background = GradientDrawable().apply {
            cornerRadius = skin.cornerRadiusDp * density
            setColor(skin.popupBackground)
            if (android.graphics.Color.alpha(skin.keyStroke) > 0) {
                setStroke((1f * density).toInt().coerceAtLeast(1), skin.keyStroke)
            }
        }
        invalidate()
    }

    /** 滑块宽度，所有语言共用一列。 */
    fun desiredWidth(): Int = (WIDTH_DP * density).toInt()

    /** 语言越多滑块越高。 */
    fun desiredHeight(itemCount: Int): Int =
        ((PADDING_DP * 2f + ITEM_DP * itemCount) * density).toInt()

    /** 当前选中的语言代码。 */
    fun selectedCode(): String? = items.getOrNull(selected)?.code

    /** 手指落在滑块内的纵向坐标，换选最近的一项。 */
    fun updateSelectionAt(y: Float) {
        if (items.isEmpty()) return
        if (y < 0f) {
            select(0)
            return
        }
        // 手指还没滑进滑块时保持当前语言，不要直接跳到最下面一项
        if (y > height) return
        val index = ((y - paddingPx) / itemHeightPx).toInt().coerceIn(0, items.lastIndex)
        select(index)
    }

    /** 播放展开动画。 */
    fun showAnimated() {
        animate().cancel()
        alpha = 0f
        translationY = 8f * density
        scaleY = 0.92f
        post {
            if (visibility != VISIBLE) return@post
            pivotY = height.toFloat()
            animate()
                .alpha(1f)
                .translationY(0f)
                .scaleY(1f)
                .setDuration(140L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    /** 收起滑块。 */
    fun dismiss(animated: Boolean) {
        if (visibility != VISIBLE) return
        animate().cancel()
        if (!animated) {
            visibility = GONE
            alpha = 1f
            translationY = 0f
            scaleY = 1f
            return
        }
        animate()
            .alpha(0f)
            .translationY(6f * density)
            .scaleY(0.94f)
            .setDuration(100L)
            .withEndAction { visibility = GONE }
            .start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val currentSkin = skin ?: return
        if (items.isEmpty() || height <= 0) return
        val rowHeight = (height - paddingPx * 2f) / items.size
        val firstCenter = paddingPx + rowHeight / 2f
        val lastCenter = paddingPx + rowHeight * (items.size - 0.5f)
        trackPaint.color = withAlpha(currentSkin.keyHint, 0x55)
        canvas.drawLine(trackX, firstCenter, trackX, lastCenter, trackPaint)

        for (index in items.indices) {
            val centerY = paddingPx + rowHeight * (index + 0.5f)
            val active = index == selected
            if (active) {
                highlightPaint.color = withAlpha(currentSkin.candidateHighlight, 0x24)
                rect.set(
                    textX - 8f * density,
                    centerY - rowHeight / 2f + 3f * density,
                    width - 8f * density,
                    centerY + rowHeight / 2f - 3f * density,
                )
                canvas.drawRoundRect(rect, 9f * density, 9f * density, highlightPaint)
            }

            dotPaint.color = if (active) {
                withAlpha(currentSkin.candidateHighlight, 0x40)
            } else {
                withAlpha(currentSkin.keyHint, 0xAA)
            }
            canvas.drawCircle(trackX, centerY, if (active) 8f * density else 3f * density, dotPaint)
            if (active) {
                dotPaint.color = currentSkin.candidateHighlight
                canvas.drawCircle(trackX, centerY, 4f * density, dotPaint)
            }

            namePaint.textSize = 15f * density * fontScale
            namePaint.color = if (active) currentSkin.candidateHighlight else currentSkin.popupText
            shortPaint.textSize = 10f * density * fontScale
            shortPaint.color = if (active) currentSkin.candidateHighlight else currentSkin.keyHint
            val metrics = namePaint.fontMetrics
            val baseline = centerY - (metrics.ascent + metrics.descent) / 2f
            canvas.drawText(items[index].label, textX, baseline, namePaint)
            canvas.drawText(items[index].shortLabel, width - 12f * density, baseline, shortPaint)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun select(index: Int) {
        if (index == selected) return
        selected = index
        invalidate()
        onSelectionChanged?.invoke()
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private companion object {
        const val WIDTH_DP = 148f
        const val ITEM_DP = 44f
        const val PADDING_DP = 6f
        const val TRACK_X_DP = 20f
        const val TEXT_X_DP = 38f

        /** 没设键盘字体时的语言名与简称字形。 */
        val DEFAULT_NAME_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val DEFAULT_SHORT_TYPEFACE: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
}
