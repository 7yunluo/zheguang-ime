// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.yunluo.zheguang.core.ClipboardSearch
import dev.yunluo.zheguang.core.ClipboardSearchHit
import dev.yunluo.zheguang.imeview.KeyboardSkin

/**
 * 键盘顶部的剪贴板实时搜索区（168dp = 44dp 搜索输入行 + 124dp 可滚动匹配列表）：
 * 展开时下方保持哲光软键盘可见，击键通过 `targetInputConnection()` 直接送往内置 [editText]，
 * 支持中文拼音/双拼/九键/英文/手写/语音/实体键盘实时过滤并高亮命中词，点击结果立刻插入宿主输入框。
 */
@SuppressLint("ViewConstructor")
internal class ClipboardSearchBarView(context: Context) : LinearLayout(context) {

    interface Callback {
        fun onFocusRequested()
        fun onQueryChanged(query: String)
        fun onBackToListClick()
        fun onClearClick()
        fun onCloseClick()
        fun onPickEntry(entry: ClipEntry)
        fun onLongPressEntry(entry: ClipEntry)
        fun onDeleteEntry(entry: ClipEntry)
    }

    var callback: Callback? = null

    private val backButton = BackGlyphButton(context).apply {
        setOnClickListener { callback?.onBackToListClick() }
    }
    private val searchIcon = SearchGlyphView(context)

    private val inputContainer = FrameLayout(context)
    private val inputTrailing = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val countBadge = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(6), 0, dp(6), 0)
    }
    private val clearChip = TextView(context).apply {
        text = "清空"
        contentDescription = "清空搜索词"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        gravity = Gravity.CENTER
        maxLines = 1
        isClickable = true
        setPadding(dp(7), 0, dp(7), 0)
        visibility = GONE
        setOnClickListener { callback?.onClearClick() }
    }

    val editText: EditText = EditText(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        isSingleLine = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        hint = "搜索剪贴板（空格分隔多词）"
        showSoftInputOnFocus = false
        imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION or EditorInfo.IME_ACTION_SEARCH
        setOnClickListener { callback?.onFocusRequested() }
        onFocusChangeListener = OnFocusChangeListener { _, hasFocus ->
            if (hasFocus) callback?.onFocusRequested()
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                updateClearChipVisibility(query)
                if (!suppressTextEvents) {
                    callback?.onQueryChanged(query)
                }
            }
        })
    }

    private val closeButton = CloseGlyphButton(context).apply {
        setOnClickListener { callback?.onCloseClick() }
    }

    private val divider = View(context)

    private val resultList = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(8), dp(4), dp(8), dp(6))
    }

    private val resultScroll = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = true
        isFocusable = false
        isFocusableInTouchMode = false
        addView(resultList, FrameLayout.LayoutParams(FILL, WRAP))
    }

    private var suppressTextEvents = false
    private var currentSkin: KeyboardSkin = KeyboardSkin.darkGlass()
    private var appliedSkin: KeyboardSkin? = null
    private var latestHits: List<ClipboardSearchHit<ClipEntry>> = emptyList()

    init {
        orientation = VERTICAL
        isClickable = true

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(5), dp(6), dp(5))
        }

        inputTrailing.addView(countBadge, LayoutParams(WRAP, dp(24)).apply { marginEnd = dp(4) })
        inputTrailing.addView(clearChip, LayoutParams(WRAP, dp(24)))

        inputContainer.addView(
            searchIcon,
            FrameLayout.LayoutParams(dp(18), dp(18), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(10)
            },
        )
        inputContainer.addView(editText, FrameLayout.LayoutParams(FILL, FILL))
        inputContainer.addView(
            inputTrailing,
            FrameLayout.LayoutParams(WRAP, WRAP, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = dp(6)
            },
        )

        topRow.addView(backButton, LayoutParams(dp(32), dp(34)).apply { marginEnd = dp(4) })
        topRow.addView(inputContainer, LayoutParams(0, dp(34), 1f))
        topRow.addView(closeButton, LayoutParams(dp(32), dp(34)).apply { marginStart = dp(4) })

        addView(topRow, LayoutParams(FILL, dp(TOP_ROW_HEIGHT_DP)))
        addView(divider, LayoutParams(FILL, dp(1).coerceAtLeast(1)))
        addView(resultScroll, LayoutParams(FILL, 0, 1f))

        applySkin(currentSkin)
    }

    fun applySkin(skin: KeyboardSkin) {
        if (appliedSkin == skin) return
        appliedSkin = skin
        currentSkin = skin
        val font = KeyboardFont.of(skin)

        val inputBg = ColorUtils.setAlphaComponent(skin.keyBackground, 175)
        inputContainer.background = rounded(inputBg, 17)
        editText.setTextColor(skin.keyText)
        editText.setHintTextColor(ColorUtils.setAlphaComponent(skin.keyHint, 180))
        font.applyTo(editText, 14.5f)

        countBadge.setTextColor(skin.keyHint)
        font.applyTo(countBadge, 11f)

        clearChip.background = rounded(ColorUtils.setAlphaComponent(skin.keyHint, 46), 12)
        clearChip.setTextColor(skin.keyText)
        font.applyTo(clearChip, 11f)

        backButton.tintColor = skin.keyText
        backButton.invalidate()
        searchIcon.tintColor = skin.keyHint
        searchIcon.invalidate()
        closeButton.tintColor = skin.keyHint
        closeButton.invalidate()

        divider.setBackgroundColor(ColorUtils.setAlphaComponent(skin.keyHint, 36))
        updateInputPadding()
    }

    fun setFocusedVisual(focused: Boolean) {
        editText.isCursorVisible = focused
    }

    fun setQuery(query: String) {
        if (editText.text?.toString() == query) {
            updateClearChipVisibility(query)
            return
        }
        suppressTextEvents = true
        editText.setText(query)
        editText.setSelection(query.length)
        suppressTextEvents = false
        updateClearChipVisibility(query)
    }

    fun currentQuery(): String = editText.text?.toString().orEmpty()

    fun firstResult(): ClipEntry? = latestHits.firstOrNull()?.item

    /** 按当前查询词过滤并重绘结果列表。 */
    fun renderResults(allItems: List<ClipEntry>, query: String = currentQuery()) {
        val hits = ClipboardSearch.search(
            items = allItems,
            query = query,
            previewOf = { previewOf(it) },
            deviceOf = { it.device },
        )
        latestHits = hits
        val trimmed = query.trim()
        countBadge.text = if (trimmed.isEmpty()) {
            "${allItems.size} 条"
        } else {
            "${hits.size}/${allItems.size}"
        }
        updateInputPadding()

        resultList.removeAllViews()
        val font = KeyboardFont.of(currentSkin)
        if (allItems.isEmpty()) {
            resultList.addView(emptyMessage("剪贴板暂无内容", font))
            return
        }
        if (hits.isEmpty()) {
            resultList.addView(emptyMessage("未找到与「$trimmed」匹配的内容", font))
            return
        }

        val maxShow = hits.size.coerceAtMost(MAX_VISIBLE_RESULTS)
        for (index in 0 until maxShow) {
            val hit = hits[index]
            resultList.addView(
                buildResultRow(hit, font),
                LayoutParams(FILL, WRAP).apply {
                    if (index > 0) topMargin = dp(4)
                },
            )
        }
        resultScroll.scrollTo(0, 0)
    }

    private fun buildResultRow(hit: ClipboardSearchHit<ClipEntry>, font: KeyboardFont): View {
        val entry = hit.item
        val rowBg = ColorUtils.setAlphaComponent(currentSkin.keyBackground, 200)
        val pressedBg = ColorUtils.setAlphaComponent(currentSkin.keyPressed, 235)
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(7), dp(4), dp(7))
            background = panelStateBackground(context, rowBg, pressedBg, 10, Color.TRANSPARENT)
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            setOnClickListener { callback?.onPickEntry(entry) }
            setOnLongClickListener {
                if (entry.text != null) {
                    callback?.onLongPressEntry(entry)
                    true
                } else {
                    false
                }
            }
        }

        if (entry.fromCloud) {
            val badge = ImageView(context).apply {
                setImageResource(R.drawable.ic_tool_cloud)
                scaleType = ImageView.ScaleType.FIT_CENTER
                imageTintList = ColorStateList.valueOf(currentSkin.candidateHighlight)
                contentDescription = "来自云端"
                background = rounded(ColorUtils.setAlphaComponent(currentSkin.keyPressed, 210), 7)
                setPadding(dp(5), dp(3), dp(5), dp(3))
            }
            row.addView(badge, LayoutParams(dp(26), dp(22)))
        } else {
            val badge = TextView(context).apply {
                text = if (entry.isImage) "图" else "文"
                font.applyTo(this, 11f)
                setTextColor(currentSkin.keyText)
                gravity = Gravity.CENTER
                background = rounded(ColorUtils.setAlphaComponent(currentSkin.keyPressed, 210), 7)
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }
            row.addView(badge, LayoutParams(WRAP, WRAP))
        }

        val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), 0, dp(4), 0)
        }

        val preview = previewOf(entry)
        val previewView = TextView(context).apply {
            text = highlightedText(preview, hit.matchRanges)
            font.applyTo(this, 13.5f)
            setTextColor(currentSkin.keyText)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(previewView, LayoutParams(FILL, WRAP))

        if (entry.fromCloud && entry.device.isNotBlank()) {
            val metaView = TextView(context).apply {
                text = "来自 ${entry.device}"
                font.applyTo(this, 10.5f)
                setTextColor(currentSkin.keyHint)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(1), 0, 0)
            }
            textCol.addView(metaView, LayoutParams(FILL, WRAP))
        }

        row.addView(textCol, LayoutParams(0, WRAP, 1f))

        val delBtn = CloseGlyphButton(context).apply {
            tintColor = currentSkin.keyHint
            contentDescription = "删除这条记录"
            isFocusable = false
            isFocusableInTouchMode = false
            setOnClickListener { callback?.onDeleteEntry(entry) }
        }
        row.addView(delBtn, LayoutParams(dp(28), dp(28)))
        return row
    }

    private fun highlightedText(
        preview: String,
        ranges: List<dev.yunluo.zheguang.core.ClipboardMatchRange>,
    ): CharSequence {
        if (ranges.isEmpty()) return preview
        val span = SpannableString(preview)
        val hlColor = currentSkin.candidateHighlight
        val hlBg = ColorUtils.setAlphaComponent(hlColor, 42)
        for (range in ranges) {
            val s = range.start.coerceIn(0, preview.length)
            val e = range.endExclusive.coerceIn(s, preview.length)
            if (e > s) {
                span.setSpan(BackgroundColorSpan(hlBg), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                span.setSpan(ForegroundColorSpan(hlColor), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                span.setSpan(StyleSpan(Typeface.BOLD), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return span
    }

    private fun emptyMessage(message: String, font: KeyboardFont): View = TextView(context).apply {
        text = message
        font.applyTo(this, 13f)
        setTextColor(currentSkin.keyHint)
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(28), dp(16), dp(16))
    }

    private fun previewOf(entry: ClipEntry): String =
        entry.text?.replace('\n', ' ')
            ?: entry.uri?.lastPathSegment
            ?: "图片"

    private fun updateClearChipVisibility(query: String) {
        clearChip.visibility = if (query.isNotEmpty()) VISIBLE else GONE
        updateInputPadding()
    }

    private fun updateInputPadding() {
        val clearVisible = clearChip.visibility == VISIBLE
        val endReserve = if (clearVisible) dp(98) else dp(56)
        editText.setPadding(dp(32), 0, endReserve, 0)
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private class SearchGlyphView(context: Context) : View(context) {
        var tintColor: Int = Color.GRAY
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.7f * resources.displayMetrics.density
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = tintColor
            val d = resources.displayMetrics.density
            val cx = width * 0.44f
            val cy = height * 0.44f
            val r = 4.6f * d
            canvas.drawCircle(cx, cy, r, paint)
            val offset = r * 0.72f
            canvas.drawLine(cx + offset, cy + offset, width * 0.84f, height * 0.84f, paint)
        }
    }

    private class BackGlyphButton(context: Context) : View(context) {
        var tintColor: Int = Color.GRAY
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 1.8f * resources.displayMetrics.density
        }

        init {
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            contentDescription = "返回剪贴板列表"
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = tintColor
            val d = resources.displayMetrics.density
            val cx = width / 2f
            val cy = height / 2f
            val half = 5.2f * d
            canvas.drawLine(cx + half * 0.35f, cy - half, cx - half * 0.65f, cy, paint)
            canvas.drawLine(cx - half * 0.65f, cy, cx + half * 0.35f, cy + half, paint)
        }
    }

    private class CloseGlyphButton(context: Context) : View(context) {
        var tintColor: Int = Color.GRAY
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.7f * resources.displayMetrics.density
        }

        init {
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            contentDescription = "关闭搜索"
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = tintColor
            val cx = width / 2f
            val cy = height / 2f
            val r = 5.4f * resources.displayMetrics.density
            canvas.drawLine(cx - r, cy - r, cx + r, cy + r, paint)
            canvas.drawLine(cx - r, cy + r, cx + r, cy - r, paint)
        }
    }

    companion object {
        const val TOP_ROW_HEIGHT_DP = 44
        const val RESULT_HEIGHT_DP = 124
        const val TOTAL_HEIGHT_DP = TOP_ROW_HEIGHT_DP + RESULT_HEIGHT_DP
        private const val MAX_VISIBLE_RESULTS = 60
        private const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
