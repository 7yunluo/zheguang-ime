// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import dev.yunluo.zheguang.core.ColorContrast

/** 候选栏：横向滚动的候选药丸，最右侧是展开全部候选的箭头。 */
class CandidateBarView @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val strip = CandidateStripView(context)

    private val scroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = false
        overScrollMode = OVER_SCROLL_NEVER
        setOnScrollChangeListener { _, _, _, _, _ ->
            // 滚动时重画候选条，让「只画可视区间」的裁剪跟着滚动位置更新
            strip.invalidate()
            // 快滑到已绑定的末尾时向服务要下一档候选
            if (!isBinding) maybeLoadMore(userScrolled = true)
        }
    }

    private val moreButton = CandidateMoreButton(context).apply {
        setOnClickListener {
            if (cross) onDismissSuggestion?.invoke() else onExpandRequested?.invoke()
        }
    }

    /** 剪贴板建议 / 撤销胶囊占整个工具栏时显示的居中标签。 */
    private val suggestionView = PasteSuggestionView(context).apply {
        visibility = View.GONE
        onPaste = {
            val undo = activeUndoCallback
            if (undo != null) {
                activeUndoCallback = null
                activeUndoDismiss = null
                undo()
            } else {
                onPasteRequested?.invoke()
            }
        }
        onDismiss = {
            val dismissUndo = activeUndoDismiss
            if (activeUndoCallback != null) {
                activeUndoCallback = null
                activeUndoDismiss = null
                visibility = View.GONE
                dismissUndo?.invoke() ?: onDismissSuggestion?.invoke()
            } else {
                onDismissSuggestion?.invoke()
            }
        }
    }

    /** 当前是否正在展示撤销胶囊及其动作回调。 */
    private var activeUndoCallback: (() -> Unit)? = null
    private var activeUndoDismiss: (() -> Unit)? = null

    /** 内联填充气泡（系统密码管理器给的视图）居中摆放的容器。 */
    private val inlineSlot = FrameLayout(context).apply { visibility = View.GONE }

    private val inlineRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
    }

    /** 最近一次绑定的气泡视图，同一批不重复挂。 */
    private var inlineBound: List<View> = emptyList()

    /** 内联填充气泡右端的收起叉，和剪贴板建议那颗一样。 */
    private val inlineClose = CandidateMoreButton(context).apply {
        cross = true
        contentDescription = "收起自动填充建议"
        setOnClickListener { onDismissInline?.invoke() }
    }

    private var skin = KeyboardSkin.darkGlass()
    private var candidates: List<String> = emptyList()

    /** 已经向服务要过下一档，等 bind 到新候选再放开。 */
    private var awaitingMore = false

    /** 当前这一行候选背后是否还能继续向服务加载更多。 */
    private var hasMore = false

    /** bind 内同步调整 scrollTo 时忽略滚动回调，避免用旧宽度误触发加载。 */
    private var isBinding = false

    var onCandidateSelected: ((String) -> Unit)? = null

    /** 长按候选气泡，参数是候选词。 */
    var onCandidateLongPress: ((String) -> Unit)? = null

    /** 点击最右侧按钮：组字时展开全部候选，联想行是收起联想。 */
    var onExpandRequested: (() -> Unit)? = null

    /** 滑到已绑定候选的末尾，要求追加下一档。 */
    var onLoadMore: (() -> Unit)? = null

    /** 点了居中的剪贴板建议。 */
    var onPasteRequested: (() -> Unit)? = null

    /** 点了最右侧的叉，收起剪贴板建议。 */
    var onDismissSuggestion: (() -> Unit)? = null

    /** 点了内联填充气泡右端的叉，收起自动填充建议。 */
    var onDismissInline: (() -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(BASE_PADDING_LEFT_DP), 0, dp(BASE_PADDING_RIGHT_DP), 0)
        scroller.addView(strip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        addView(scroller, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        // 建议视图铺满整行，收起用的叉由它自己画在最右端
        addView(suggestionView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // 内联填充气泡整行居中，收起叉跟着气泡一起居中排在它右边
        inlineSlot.addView(
            inlineRow,
            FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.CENTER
            },
        )
        addView(inlineSlot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(moreButton, LayoutParams(dp(MORE_WIDTH_DP), LayoutParams.MATCH_PARENT))
        strip.onCandidateClick = { index ->
            val word = candidates.getOrNull(index)
            if (word != null) onCandidateSelected?.invoke(word)
        }
        strip.onCandidateLongClick = { index ->
            val word = candidates.getOrNull(index)
            if (word != null) onCandidateLongPress?.invoke(word)
        }
        applySkinBackground()
    }

    /**
     * 绑定候选词；[keepScroll] 为真时留在当前滚动位置（候选栏刚加读了一档），
     * [marks] 里的候选画纠错角标，[fade] 为真时新候选淡入，
     * [selected] 小于 0 表示不画默认选中，[dismissButton] 为真时右端画收起用的叉。
     */
    /**
     * 绑定一行候选。
     *
     * [comments] 是与候选一一对应的注释（手写候选的拼音读音），长度不一致时当作没有注释。
     */
    fun bind(
        candidates: List<String>,
        textColor: Int,
        highlight: Int,
        keepScroll: Boolean = false,
        marks: Set<String> = emptySet(),
        fade: Boolean = false,
        selected: Int = 0,
        dismissButton: Boolean = false,
        comments: List<String> = emptyList(),
        hasMore: Boolean = false,
    ) {
        val scrollX = scroller.scrollX
        val previousCount = this.candidates.size
        activeUndoCallback = null
        activeUndoDismiss = null
        this.candidates = candidates
        this.hasMore = hasMore
        awaitingMore = false
        strip.setColors(textColor, highlight, textColor)
        strip.setCandidates(candidates, selected, marks, comments)
        moreButton.color = withAlpha(textColor, 0xCC)
        moreButton.cross = dismissButton
        moreButton.visibility = if (candidates.isEmpty()) View.GONE else View.VISIBLE
        scroller.visibility = View.VISIBLE
        suggestionView.visibility = View.GONE
        hideInline()
        isBinding = true
        try {
            scroller.scrollTo(if (keepScroll) scrollX else 0, 0)
        } finally {
            isBinding = false
        }
        strip.animate().cancel()
        if (fade && candidates.isNotEmpty()) {
            strip.alpha = FADE_FROM_ALPHA
            strip.animate().alpha(1f).setDuration(FADE_MS).start()
        } else {
            strip.alpha = 1f
        }
        if (hasMore && candidates.isNotEmpty() && (!keepScroll || candidates.size > previousCount)) {
            post { maybeLoadMore(userScrolled = false) }
        }
    }

    private fun maybeLoadMore(userScrolled: Boolean) {
        if (!hasMore || awaitingMore || candidates.isEmpty() || scroller.width <= 0) return
        val shouldLoad = if (userScrolled) {
            strip.width - (scroller.scrollX + scroller.width) <= dp(LOAD_MORE_MARGIN_DP)
        } else {
            // 未滚动时仅在候选不足一屏、用户无法触发滚动时才补一档
            strip.width <= scroller.width
        }
        if (shouldLoad) {
            awaitingMore = true
            onLoadMore?.invoke()
        }
    }

    /**
     * 把剪贴板建议居中显示，右端留一个叉用来收起；
     * [fromCloud] 为真时显示云朵图标，[badge] 非空时显示意图短标签（如 `验证码`、`链接`、`电话`、`单号`）。
     */
    fun bindSuggestion(
        text: String,
        textColor: Int,
        fromCloud: Boolean = false,
        badge: String = "",
    ) {
        activeUndoCallback = null
        activeUndoDismiss = null
        hasMore = false
        awaitingMore = false
        candidates = emptyList()
        strip.setCandidates(emptyList())
        scroller.visibility = View.GONE
        moreButton.visibility = View.GONE
        hideInline()
        suggestionView.visibility = View.VISIBLE
        suggestionView.setColors(textColor, skin.cornerRadiusDp, skin.candidateHighlight)
        suggestionView.bind(text, fromCloud, badge)
    }

    /**
     * 在候选栏居中展示可见的 `[↩ 撤销]` 胶囊（如清空输入框、左滑连删、误触预测后一键撤回）。
     */
    fun showUndoPill(
        label: String,
        onUndo: () -> Unit,
        onDismiss: (() -> Unit)? = null,
    ) {
        if (label.isEmpty()) {
            hideUndoPill()
            return
        }
        activeUndoCallback = onUndo
        activeUndoDismiss = onDismiss
        hasMore = false
        awaitingMore = false
        candidates = emptyList()
        strip.setCandidates(emptyList())
        scroller.visibility = View.GONE
        moreButton.visibility = View.GONE
        hideInline()
        suggestionView.visibility = View.VISIBLE
        suggestionView.setColors(skin.candidateText, skin.cornerRadiusDp, skin.candidateHighlight)
        suggestionView.bindUndo(label)
    }

    /** 收起当前撤销胶囊。 */
    fun hideUndoPill() {
        if (activeUndoCallback == null) return
        activeUndoCallback = null
        activeUndoDismiss = null
        suggestionView.visibility = View.GONE
    }

    /** 当前是否正在展示撤销胶囊。 */
    val isUndoPillVisible: Boolean
        get() = activeUndoCallback != null && suggestionView.visibility == View.VISIBLE

    /**
     * 把系统内联填充气泡（密码管理器给的视图）居中摆到整行上，候选与展开箭头一起收起。
     *
     * 视图由调用方保管，这里只负责挂上；[views] 与上次同一批时不动。
     */
    fun bindInline(views: List<View>) {
        if (views.isEmpty()) {
            hideInline()
            return
        }
        activeUndoCallback = null
        activeUndoDismiss = null
        hasMore = false
        awaitingMore = false
        candidates = emptyList()
        strip.setCandidates(emptyList())
        scroller.visibility = View.GONE
        moreButton.visibility = View.GONE
        suggestionView.visibility = View.GONE
        // 同一批视图不重挂：重挂会重建远端 surface，能省就省（末尾那颗叉也算一个子视图）
        if (views !== inlineBound || inlineRow.childCount != views.size + 1) {
            inlineBound = views
            inlineRow.removeAllViews()
            views.forEachIndexed { index, view ->
                val params = view.layoutParams
                inlineRow.addView(
                    view,
                    LayoutParams(
                        params?.width ?: LayoutParams.WRAP_CONTENT,
                        params?.height ?: LayoutParams.WRAP_CONTENT,
                    ).apply { rightMargin = if (index == views.lastIndex) 0 else dp(INLINE_CHIP_GAP_DP) },
                )
            }
            if (inlineClose.parent == null) {
                inlineRow.addView(
                    inlineClose,
                    LayoutParams(dp(MORE_WIDTH_DP), LayoutParams.MATCH_PARENT).apply {
                        leftMargin = dp(INLINE_CLOSE_GAP_DP)
                    },
                )
            }
        }
        inlineSlot.visibility = View.VISIBLE
    }

    /** 收起内联填充气泡：只把容器藏起来，视图留在树上，远端 surface 按 isShown 自己收。 */
    fun hideInline() {
        if (inlineSlot.visibility == View.GONE) return
        inlineSlot.visibility = View.GONE
    }

    /** 真正丢掉内联填充气泡的视图，服务不再持有这一批时用。 */
    fun releaseInline() {
        inlineRow.removeAllViews()
        inlineSlot.visibility = View.GONE
        inlineBound = emptyList()
    }

    /** 选中候选栏里的某一项。 */
    fun select(index: Int) {
        strip.setSelected(index)
    }

    /**
     * 按键盘水平调节结果调整候选栏留白：
     * [leftPx] 为不可滚入的左侧安全留白（如横屏刘海），[startInsetPx] 为候选起始留白（向左滚动时可滚到最左边缘），
     * [rightPx] 为右侧留白。
     */
    fun setHorizontalInsets(leftPx: Int, rightPx: Int, startInsetPx: Int = 0) {
        val left = dp(BASE_PADDING_LEFT_DP) + leftPx.coerceAtLeast(0)
        val right = dp(BASE_PADDING_RIGHT_DP) + rightPx.coerceAtLeast(0)
        val start = startInsetPx.coerceAtLeast(0)
        if (paddingLeft != left || paddingRight != right) {
            setPadding(left, paddingTop, right, paddingBottom)
        }
        strip.setStartInset(start)
        for (view in arrayOf(suggestionView, inlineSlot)) {
            val params = view.layoutParams as? LayoutParams ?: continue
            if (params.leftMargin != start) {
                params.leftMargin = start
                view.layoutParams = params
            }
        }
    }

    /** 应用候选栏皮肤。 */
    fun setSkin(value: KeyboardSkin) {
        if (skin == value) return
        skin = value
        applySkinBackground()
        strip.setColors(value.candidateText, value.candidateHighlight, value.candidateText)
        strip.setCornerRadiusDp(value.cornerRadiusDp)
        strip.setFont(value.typeface(), value.fontScale)
        strip.setCandidateScale(value.candidateTextScale)
        strip.setPillAlpha(value.candidatePillAlpha)
        strip.setPillColor(value.candidatePillColor)
        moreButton.color = withAlpha(value.candidateText, 0xCC)
        inlineClose.color = withAlpha(value.candidateText, 0xCC)
        suggestionView.setColors(value.candidateText, value.cornerRadiusDp, value.candidateHighlight)
        suggestionView.setFont(value.typeface(), value.fontScale)
    }

    private fun applySkinBackground() {
        val drawColor = if (Color.alpha(skin.candidateBarBackground) == 0) {
            skin.keyboardBackground
        } else {
            skin.candidateBarBackground
        }
        // 栏底可能是透明的，气泡里的字要按它背后实际可见的颜色算对比度
        val contrastBackdrop = if (Color.alpha(drawColor) == 0) {
            skin.effectiveCandidateBackdrop
        } else {
            ColorContrast.composite(drawColor, skin.effectiveCandidateBackdrop)
        }
        strip.setBackdrop(contrastBackdrop)
        val top = skin.cornerRadiusDp * resources.displayMetrics.density
        background = GradientDrawable().apply {
            cornerRadii = floatArrayOf(top, top, top, top, 0f, 0f, 0f, 0f)
            setColor(drawColor)
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** 展开箭头。 */
    private class CandidateMoreButton(context: Context) : View(context) {

        var color: Int = 0xFFEDEDED.toInt()
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        /** 展开用箭头，收起剪贴板建议用叉。 */
        var cross: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        init {
            isClickable = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val centerX = width / 2f
            val centerY = height / 2f
            val half = 5f * density
            val depth = 3.5f * density
            path.reset()
            if (cross) {
                path.moveTo(centerX - half, centerY - half)
                path.lineTo(centerX + half, centerY + half)
                path.moveTo(centerX + half, centerY - half)
                path.lineTo(centerX - half, centerY + half)
            } else {
                path.moveTo(centerX - half, centerY - depth / 2f)
                path.lineTo(centerX, centerY + depth / 2f)
                path.lineTo(centerX + half, centerY - depth / 2f)
            }
            paint.color = color
            canvas.drawPath(path, paint)
        }
    }

    private companion object {
        const val BASE_PADDING_LEFT_DP = 6
        const val BASE_PADDING_RIGHT_DP = 4
        const val MORE_WIDTH_DP = 30

        /** 后台补完的候选从这个透明度淡入。 */
        const val FADE_FROM_ALPHA = 0.35f
        const val FADE_MS = 160L

        /** 离末尾还有这么远就开始要下一档，滑动时不等到底。 */
        const val LOAD_MORE_MARGIN_DP = 240

        /** 内联填充气泡之间的间距。 */
        const val INLINE_CHIP_GAP_DP = 6

        /** 气泡与右端收起叉之间的间距。 */
        const val INLINE_CLOSE_GAP_DP = 4
    }
}
