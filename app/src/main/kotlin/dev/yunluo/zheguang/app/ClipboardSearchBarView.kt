// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.yunluo.zheguang.core.ClipboardSearch
import dev.yunluo.zheguang.imeview.KeyboardSkin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    private val results = clipboardList(context, 4).apply {
        setPadding(dp(8), dp(4), dp(8), dp(6))
    }
    private val emptyResult = TextView(context).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(16), dp(32), dp(16), dp(16))
        visibility = GONE
    }
    private lateinit var rows: ClipboardRows

    private var suppressTextEvents = false
    private var currentSkin: KeyboardSkin = KeyboardSkin.darkGlass()
    private var appliedSkin: KeyboardSkin? = null
    private var firstHit: ClipEntry? = null
    private var pendingReturn: ((ClipEntry?) -> Unit)? = null
    private var lastItems: List<ClipEntry> = emptyList()
    private var lastQuery: String? = null
    private var searchJob: Job? = null

    // 索引只在搜索期间持有，换记录或关闭时释放。输入下一字时复用已规范化的全文。
    private class SearchEntry(val entry: ClipEntry) {
        val text by lazy {
            (entry.text?.replace('\n', ' ') ?: entry.uri?.lastPathSegment ?: "图片").lowercase()
        }
    }
    private var index: List<SearchEntry> = emptyList()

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
        addView(results, LayoutParams(FILL, 0, 1f))
        addView(emptyResult, LayoutParams(FILL, 0, 1f))

        applySkin(currentSkin)
    }

    fun applySkin(skin: KeyboardSkin) {
        if (appliedSkin == skin) return
        appliedSkin = skin
        currentSkin = skin
        val font = KeyboardFont.of(skin)

        rows = ClipboardRows(
            context, skin.toThemeTokens(), font, compact = true,
            onPick = { callback?.onPickEntry(it) },
            onSplit = {
                callback?.onLongPressEntry(it)
                true
            },
            onDelete = { callback?.onDeleteEntry(it) },
        )
        results.adapter = rows
        emptyResult.setTextColor(skin.keyHint)
        font.applyTo(emptyResult, 13f)
        lastQuery = null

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

    /** 快速按回车时沿用正在进行的全文检索，避免在主线程上再扫描一次。 */
    fun withFirstResult(onReady: (ClipEntry?) -> Unit) {
        if (searchJob?.isActive == true) pendingReturn = onReady else onReady(firstHit)
    }

    fun clearResults() {
        searchJob?.cancel()
        searchJob = null
        lastItems = emptyList()
        lastQuery = null
        pendingReturn = null
        firstHit = null
        index = emptyList()
        rows.submit(emptyList())
    }

    fun renderResults(allItems: List<ClipEntry>, query: String = currentQuery()) {
        val trimmed = query.trim()
        if (lastItems != allItems) {
            lastItems = allItems
            index = emptyList()
        } else if (trimmed == lastQuery) return
        if (trimmed != lastQuery) pendingReturn = null
        lastQuery = trimmed
        searchJob?.cancel()
        searchJob = null
        if (trimmed.isEmpty()) {
            showHits(allItems, trimmed)
            return
        }
        if (index.isEmpty()) index = allItems.map(::SearchEntry)
        val snapshot = index
        if (allItems.sumOf { it.key.length.toLong() } <= INLINE_SEARCH_CHARS) {
            showHits(match(snapshot, trimmed), trimmed)
            return
        }
        // 长文历史在后台检索，旧结果不能被误点或覆盖下一次查询。
        results.visibility = INVISIBLE
        emptyResult.visibility = GONE
        countBadge.text = "…"
        searchJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            val hits = withContext(Dispatchers.Default) {
                match(snapshot, trimmed) { ensureActive() }
            }
            showHits(hits, trimmed)
        }
    }

    private fun match(items: List<SearchEntry>, query: String, checkActive: () -> Unit = {}): List<ClipEntry> =
        ClipboardSearch.rankedItems(
            items, query,
            previewLowerOf = {
                checkActive()
                it.text
            },
            deviceOf = { it.entry.device },
        ).map { it.entry }

    private fun showHits(hits: List<ClipEntry>, query: String) {
        firstHit = hits.firstOrNull()
        val total = lastItems.size
        countBadge.text = if (query.isEmpty()) "$total 条" else "${hits.size}/$total"
        results.visibility = if (hits.isEmpty()) GONE else VISIBLE
        emptyResult.visibility = if (hits.isEmpty()) VISIBLE else GONE
        if (hits.isEmpty()) {
            emptyResult.text = if (total == 0) "剪贴板暂无内容" else "未找到与「$query」匹配的内容"
        }
        val tokens = ClipboardSearch.tokenize(query)
        rows.submit(hits.take(MAX_VISIBLE_RESULTS)) { preview ->
            if (tokens.isEmpty()) preview
            else highlightedText(preview, ClipboardSearch.findHighlightRanges(preview.lowercase(), tokens))
        }
        results.setSelection(0)
        val onReady = pendingReturn
        pendingReturn = null
        onReady?.invoke(firstHit)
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
        private const val INLINE_SEARCH_CHARS = 65_536L
        private const val MAX_VISIBLE_RESULTS = 60
        private const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
