// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.yunluo.zheguang.core.OnlineTranslateProvider
import dev.yunluo.zheguang.core.TranslateEngineMode
import dev.yunluo.zheguang.core.TranslateLanguage
import dev.yunluo.zheguang.imeview.KeyboardSkin

/**
 * 键盘顶部的即时翻译栏（48dp）：
 * `[离线/在线]` `[源语言 ⇄ 目标语言 / 下载]` `[译全文图标]` `[输入框 + loading + 清空]` `[识屏]` `[×]`
 */
@SuppressLint("ViewConstructor")
internal class TranslateBarView(context: Context) : LinearLayout(context) {

    interface Callback {
        fun onFocusRequested()
        fun onTextChanged(text: String)
        fun onModeClick(anchor: View)
        fun onSourceClick(anchor: View)
        fun onTargetClick(anchor: View)
        fun onSwapClick()
        fun onTranslateAllClick()
        fun onDownloadClick()
        fun onClearClick()
        fun onScreenTranslateClick()
        fun onCloseClick()
    }

    var callback: Callback? = null

    private val modeChip = pillTextView(11f)
    private val downloadChip = pillTextView(11f).apply {
        text = "下载"
        visibility = GONE
    }
    private val sourceChip = pillTextView(12f)
    private val swapButton = TextView(context).apply {
        text = "⇄"
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        isClickable = true
        setPadding(dp(2), 0, dp(2), 0)
    }
    private val targetChip = pillTextView(12f)
    private val translateAllButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_translate_all)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = "一键翻译当前输入框所有文本"
        isClickable = true
        setPadding(dp(6), dp(6), dp(6), dp(6))
    }

    private val inputContainer = FrameLayout(context)

    /** 输入框右端的 loading 与清空，两者一起占住输入框的内侧留白。 */
    private val inputTrailing = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
    }

    val editText: EditText = EditText(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        isSingleLine = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(0, 0, dp(8), 0)
        showSoftInputOnFocus = false
        imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION or EditorInfo.IME_ACTION_DONE
        setOnClickListener { callback?.onFocusRequested() }
        onFocusChangeListener = OnFocusChangeListener { _, hasFocus ->
            if (hasFocus) callback?.onFocusRequested()
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString().orEmpty()
                updateClearChipVisibility(text)
                if (!suppressTextEvents) {
                    callback?.onTextChanged(text)
                }
            }
        })
    }

    private val loadingIndicator = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
        visibility = GONE
        isIndeterminate = true
    }

    private val clearChip = pillTextView(11f).apply {
        text = "清空"
        contentDescription = "清空翻译内容"
        setPadding(dp(7), 0, dp(7), 0)
        visibility = GONE
    }
    private val screenButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_tool_screen_translate)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = "识屏翻译"
        isClickable = true
        setPadding(dp(4), dp(6), dp(4), dp(6))
    }
    private val closeButton = CloseGlyphButton(context)

    private var suppressTextEvents = false
    private var currentSkin: KeyboardSkin = KeyboardSkin.darkGlass()
    private var appliedSkin: KeyboardSkin? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        setPadding(dp(6), dp(6), dp(6), dp(6))

        modeChip.setOnClickListener { callback?.onModeClick(modeChip) }
        downloadChip.setOnClickListener { callback?.onDownloadClick() }
        sourceChip.setOnClickListener { callback?.onSourceClick(sourceChip) }
        swapButton.setOnClickListener { callback?.onSwapClick() }
        targetChip.setOnClickListener { callback?.onTargetClick(targetChip) }
        translateAllButton.setOnClickListener { callback?.onTranslateAllClick() }
        clearChip.setOnClickListener { callback?.onClearClick() }
        screenButton.setOnClickListener { callback?.onScreenTranslateClick() }
        closeButton.setOnClickListener { callback?.onCloseClick() }

        addView(modeChip, LayoutParams(WRAP, dp(34)).apply { marginEnd = dp(4) })
        addView(downloadChip, LayoutParams(WRAP, dp(34)).apply { marginEnd = dp(4) })
        addView(sourceChip, LayoutParams(WRAP, dp(34)))
        addView(swapButton, LayoutParams(dp(20), dp(34)))
        addView(targetChip, LayoutParams(WRAP, dp(34)).apply { marginEnd = dp(4) })
        addView(translateAllButton, LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(5) })

        inputTrailing.addView(
            loadingIndicator,
            LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) },
        )
        inputTrailing.addView(clearChip, LayoutParams(WRAP, dp(26)))

        inputContainer.addView(
            editText,
            FrameLayout.LayoutParams(FILL, FILL),
        )
        inputContainer.addView(
            inputTrailing,
            FrameLayout.LayoutParams(WRAP, WRAP, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = dp(6)
            },
        )
        addView(inputContainer, LayoutParams(0, dp(36), 1f))
        addView(screenButton, LayoutParams(dp(32), dp(34)).apply { marginStart = dp(4) })
        addView(closeButton, LayoutParams(dp(34), dp(34)).apply { marginStart = dp(2) })

        applySkin(currentSkin)
    }

    fun applySkin(skin: KeyboardSkin) {
        if (appliedSkin == skin) return
        appliedSkin = skin
        currentSkin = skin
        val font = KeyboardFont.of(skin)
        val pillBg = ColorUtils.setAlphaComponent(skin.keyBackground, 220)
        val inputBg = ColorUtils.setAlphaComponent(skin.keyBackground, 145)
        val accentBg = ColorUtils.setAlphaComponent(skin.candidateHighlight, 46)

        modeChip.background = rounded(accentBg, 17)
        modeChip.setTextColor(skin.candidateHighlight)
        font.applyTo(modeChip, 11f)

        downloadChip.background = rounded(skin.candidateHighlight, 17)
        downloadChip.setTextColor(bestTextOn(skin.candidateHighlight))
        font.applyTo(downloadChip, 11f)

        sourceChip.background = rounded(pillBg, 17)
        sourceChip.setTextColor(skin.keyText)
        font.applyTo(sourceChip, 12f)

        targetChip.background = rounded(pillBg, 17)
        targetChip.setTextColor(skin.keyText)
        font.applyTo(targetChip, 12f)

        translateAllButton.background = rounded(accentBg, 17)
        translateAllButton.imageTintList = android.content.res.ColorStateList.valueOf(skin.candidateHighlight)

        clearChip.background = rounded(ColorUtils.setAlphaComponent(skin.keyHint, 46), 13)
        clearChip.setTextColor(skin.keyText)
        font.applyTo(clearChip, 11f)

        swapButton.setTextColor(skin.keyHint)

        inputContainer.background = rounded(inputBg, 18)
        inputContainer.setPadding(dp(12), 0, dp(8), 0)
        editText.setTextColor(skin.keyText)
        editText.setHintTextColor(ColorUtils.setAlphaComponent(skin.keyHint, 175))
        font.applyTo(editText, 15f)

        loadingIndicator.indeterminateTintList = android.content.res.ColorStateList.valueOf(skin.candidateHighlight)
        screenButton.imageTintList = android.content.res.ColorStateList.valueOf(skin.keyHint)
        closeButton.tintColor = skin.keyHint
        closeButton.invalidate()
    }

    fun render(
        mode: TranslateEngineMode,
        provider: OnlineTranslateProvider,
        source: TranslateLanguage,
        target: TranslateLanguage,
        focused: Boolean,
        loading: Boolean,
        showDownload: Boolean,
        hint: String,
    ) {
        // 在线时把标签换成具体内置服务商（若存在），离线永远是「离线」
        modeChip.text = when {
            mode == TranslateEngineMode.OFFLINE -> "离线"
            provider.isBuiltIn -> provider.label
            else -> "在线"
        }
        downloadChip.visibility = if (showDownload) VISIBLE else GONE
        sourceChip.text = source.chip
        targetChip.text = target.chip
        editText.isCursorVisible = focused
        if (editText.hint?.toString() != hint) {
            editText.hint = hint
        }
        loadingIndicator.visibility = if (loading) VISIBLE else GONE
        translateAllButton.isEnabled = !loading
        translateAllButton.alpha = if (loading) 0.55f else 1f
        updateClearChipVisibility(currentText())
    }

    fun setBarText(text: String) {
        if (editText.text?.toString() == text) {
            updateClearChipVisibility(text)
            return
        }
        suppressTextEvents = true
        editText.setText(text)
        editText.setSelection(text.length)
        suppressTextEvents = false
        updateClearChipVisibility(text)
    }

    fun currentText(): String = editText.text?.toString().orEmpty()

    private fun updateClearChipVisibility(text: String) {
        clearChip.visibility = if (text.isNotEmpty()) VISIBLE else GONE
        updateInputTrailing()
    }

    /** 输入框右端的留白按里面到底摆着哪些东西来让：只有 loading / 只有清空 / 两个都有。 */
    private fun updateInputTrailing() {
        val clearVisible = clearChip.visibility == VISIBLE
        val loadingVisible = loadingIndicator.visibility == VISIBLE
        inputTrailing.visibility = if (clearVisible || loadingVisible) VISIBLE else GONE
        val reserve = when {
            clearVisible && loadingVisible -> dp(68)
            clearVisible -> dp(46)
            loadingVisible -> dp(28)
            else -> dp(8)
        }
        editText.setPadding(0, 0, reserve, 0)
    }

    private fun pillTextView(sp: Float): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isClickable = true
        setPadding(dp(8), 0, dp(8), 0)
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun bestTextOn(bg: Int): Int =
        if (ColorUtils.calculateLuminance(bg) > 0.45) Color.BLACK else Color.WHITE

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private class CloseGlyphButton(context: Context) : View(context) {
        var tintColor: Int = Color.GRAY
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.8f * resources.displayMetrics.density
        }

        init {
            isClickable = true
            contentDescription = "关闭翻译栏"
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = tintColor
            val cx = width / 2f
            val cy = height / 2f
            val r = 6.2f * resources.displayMetrics.density
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, paint)
            canvas.drawLine(cx - r, cy + r, cx + r, cy - r, paint)
        }
    }

    companion object {
        const val BAR_HEIGHT_DP = 48
        private const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}

/**
 * 挂在 IME root 上的轻量级选项浮层，用于即时翻译栏里选模式/源语言/目标语言/去设置。
 * 不使用 PopupWindow，避免输入法窗口内焦点或层级问题。
 */
internal class TranslateOptionOverlay(context: Context) : FrameLayout(context) {

    data class Option(
        val id: String,
        val label: String,
        val selected: Boolean = false,
    )

    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        elevation = 12f * resources.displayMetrics.density
    }

    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isFocusable = false
        isFocusableInTouchMode = false
        addView(list, LayoutParams(FILL, WRAP))
    }

    private var currentSkin: KeyboardSkin = KeyboardSkin.darkGlass()
    private var onPick: ((Option) -> Unit)? = null

    init {
        visibility = GONE
        isClickable = true
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { dismiss() }
        card.setPadding(dp(6), dp(6), dp(6), dp(6))
        card.addView(scroll, LinearLayout.LayoutParams(FILL, WRAP))
        addView(card, LayoutParams(WRAP, WRAP))
    }

    fun show(
        skin: KeyboardSkin,
        anchor: View,
        rootView: View,
        options: List<Option>,
        onSelect: (Option) -> Unit,
    ) {
        currentSkin = skin
        onPick = onSelect
        val font = KeyboardFont.of(skin)

        card.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(skin.popupBackground)
            if (Color.alpha(skin.keyStroke) > 0) {
                setStroke(dp(1).coerceAtLeast(1), skin.keyStroke)
            }
        }

        list.removeAllViews()
        var selectedView: View? = null
        options.forEach { option ->
            val row = TextView(context).apply {
                text = if (option.selected) "✓  ${option.label}" else option.label
                font.applyTo(this, 13.5f)
                setTextColor(if (option.selected) skin.candidateHighlight else skin.popupText)
                setPadding(dp(14), dp(10), dp(16), dp(10))
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                isClickable = true
                isFocusable = false
                isFocusableInTouchMode = false
                if (option.selected) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(ColorUtils.setAlphaComponent(skin.candidateHighlight, 30))
                    }
                }
                setOnClickListener {
                    val callback = onPick
                    dismiss()
                    callback?.invoke(option)
                }
            }
            if (option.selected) selectedView = row
            list.addView(row, LinearLayout.LayoutParams(FILL, WRAP))
        }

        val anchorLoc = IntArray(2)
        val rootLoc = IntArray(2)
        anchor.getLocationInWindow(anchorLoc)
        rootView.getLocationInWindow(rootLoc)

        val relLeft = anchorLoc[0] - rootLoc[0]
        val relTop = anchorLoc[1] - rootLoc[1]
        val relBottom = relTop + anchor.height + dp(4)

        val minWidth = dp(148)
        val maxWidth = (rootView.width - dp(16)).coerceAtLeast(minWidth)
        val maxHeight = minOf(dp(256), (rootView.height * 0.65f).toInt()).coerceAtLeast(dp(120))
        card.measure(
            MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST),
        )
        val cardW = card.measuredWidth.coerceIn(minWidth, maxWidth)
        val cardH = card.measuredHeight.coerceAtMost(maxHeight)
        val maxLeft = (rootView.width - cardW - dp(8)).coerceAtLeast(dp(4))
        val spaceBelow = rootView.height - relBottom - dp(4)
        val spaceAbove = relTop - dp(8)
        val rawTop = if (spaceBelow >= cardH || spaceBelow >= spaceAbove) {
            relBottom
        } else {
            relTop - dp(4) - cardH
        }
        val maxTop = (rootView.height - cardH - dp(8)).coerceAtLeast(dp(4))

        (card.layoutParams as LayoutParams).apply {
            width = cardW
            height = cardH
            leftMargin = relLeft.coerceIn(dp(4), maxLeft)
            topMargin = rawTop.coerceIn(dp(4), maxTop)
        }
        scroll.scrollTo(0, 0)
        visibility = VISIBLE
        bringToFront()
        requestLayout()
        val targetRow = selectedView
        scroll.post {
            if (targetRow != null && targetRow.bottom > cardH) {
                scroll.scrollTo(0, (targetRow.top - dp(40)).coerceAtLeast(0))
            } else {
                scroll.scrollTo(0, 0)
            }
        }
    }

    fun dismiss() {
        visibility = GONE
        onPick = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
