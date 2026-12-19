// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.animation.ValueAnimator
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.yunluo.zheguang.core.ThemeTokens

/** 输入法视图内的面板容器，负责展开与收起动画。 */
@SuppressLint("ViewConstructor")
class PanelHost(context: Context, theme: ThemeTokens) : LinearLayout(context) {

    private val titleView = TextView(context).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, TITLE_SP)
        setTextColor(theme.keyText)
    }
    private val closeView = TextView(context).apply {
        text = "收起"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, CLOSE_SP)
        setTextColor(theme.keyHint)
        setPadding(dp(12), dp(6), dp(4), dp(6))
        isClickable = true
        setOnClickListener { hide() }
    }
    private val contentView = FrameLayout(context)

    /** 标题与「收起」之间的位置，给面板自带的图标按钮用。 */
    private val actionSlot = FrameLayout(context)

    private var maxHeightPx = 0

    /** 面板圆角，跟键盘背景同一套。 */
    private var cornerRadiusDp = 22f

    /** 面板底部要不要圆角，悬浮键盘四角都圆。 */
    private var bottomRounded = false

    /** 面板标题与「收起」用的键盘字体。 */
    private var textFont = KeyboardFont.Default

    /** 展开进度，0 完全收起、1 完全展开。 */
    private var reveal = 1f
    private var revealAnimator: ValueAnimator? = null

    /** 面板真正收起之后回调，用来恢复被面板挤掉的浮层。 */
    var onHidden: () -> Unit = {}

    var currentKey: String? = null
        private set

    val isPanelVisible: Boolean get() = visibility == VISIBLE

    init {
        orientation = VERTICAL
        visibility = GONE
        isClickable = true
        applyTheme(theme)
        elevation = dp(12).toFloat()

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(12), 0)
        }
        header.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(actionSlot, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        header.addView(closeView)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(42)))

        addView(contentView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** 按展开进度裁剪绘制，动画只改平移不改高度。 */
    override fun draw(canvas: Canvas) {
        if (reveal >= 1f) {
            super.draw(canvas)
            return
        }
        val visible = (height * reveal).toInt()
        if (visible <= 0) return
        val save = canvas.save()
        canvas.clipRect(0, 0, width, visible)
        super.draw(canvas)
        canvas.restoreToCount(save)
    }

    /** 切换面板配色、圆角与标题字体。 */
    fun applyTheme(
        value: ThemeTokens,
        radiusDp: Float = cornerRadiusDp,
        roundBottom: Boolean = bottomRounded,
        font: KeyboardFont = textFont,
    ) {
        cornerRadiusDp = radiusDp
        bottomRounded = roundBottom
        textFont = font
        titleView.setTextColor(value.keyText)
        closeView.setTextColor(value.keyHint)
        font.applyTo(titleView, TITLE_SP)
        font.applyTo(closeView, CLOSE_SP)
        val radius = dp(radiusDp.toInt()).toFloat()
        background = GradientDrawable().apply {
            cornerRadii = if (bottomRounded) {
                floatArrayOf(radius, radius, radius, radius, radius, radius, radius, radius)
            } else {
                floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            setColor((value.keyboardBackground and 0x00FFFFFF) or 0xFF000000.toInt())
        }
    }

    fun updateMaxHeight(px: Int) {
        maxHeightPx = px
        if (isPanelVisible) applyHeight(targetHeight())
    }

    fun show(key: String, title: String, content: View, headerAction: View? = null) {
        currentKey = key
        titleView.text = title
        actionSlot.removeAllViews()
        if (headerAction != null) actionSlot.addView(headerAction)
        contentView.removeAllViews()
        contentView.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        applyHeight(targetHeight())
        revealFromTop()
    }

    /** 从键盘顶边往下展开：高度一次到位，内容平移淡入。 */
    private fun revealFromTop() {
        animate().cancel()
        revealAnimator?.cancel()
        visibility = VISIBLE
        alpha = 0f
        applyReveal(0f)
        revealAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { applyReveal(it.animatedValue as Float) }
            start()
        }
        animate().alpha(1f).setDuration(160L).start()
    }

    /** 收起动画期间触摸直接透传给下层键盘，别拦住用户切完布局后的第一下点击。 */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (currentKey == null) return false
        return super.dispatchTouchEvent(ev)
    }

    fun hide(animated: Boolean = true) {
        currentKey = null
        animate().cancel()
        if (visibility != VISIBLE) return
        revealAnimator?.cancel()
        if (!animated) {
            applyReveal(1f)
            visibility = GONE
            contentView.removeAllViews()
            actionSlot.removeAllViews()
            alpha = 1f
            onHidden()
            return
        }
        revealAnimator = ValueAnimator.ofFloat(reveal, 0f).apply {
            duration = 160L
            interpolator = DecelerateInterpolator()
            addUpdateListener { applyReveal(it.animatedValue as Float) }
            start()
        }
        animate().alpha(0f).setDuration(140L).withEndAction {
            visibility = GONE
            contentView.removeAllViews()
            actionSlot.removeAllViews()
            alpha = 1f
            applyReveal(1f)
            onHidden()
        }.start()
    }

    /** 更新展开进度，内容按未展开高度整体上移后被裁剪。 */
    private fun applyReveal(fraction: Float) {
        reveal = fraction.coerceIn(0f, 1f)
        val offset = -(1f - reveal) * height
        for (index in 0 until childCount) getChildAt(index).translationY = offset
        invalidate()
    }

    /** 直接设定面板高度，只有这里会改 layoutParams。 */
    private fun applyHeight(px: Int) {
        val params: ViewGroup.LayoutParams = layoutParams ?: LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px)
        if (params === layoutParams && params.height == px) return
        params.height = px
        layoutParams = params
    }

    private fun targetHeight(): Int {
        val fallback = (resources.displayMetrics.heightPixels * 0.3f).toInt()
        return maxHeightPx.takeIf { it > 0 } ?: fallback
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {

        /** 标题与「收起」的基准字号。 */
        const val TITLE_SP = 14f
        const val CLOSE_SP = 13f
    }
}
