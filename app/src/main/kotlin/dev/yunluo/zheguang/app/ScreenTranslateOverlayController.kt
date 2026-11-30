// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.hypot
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.yunluo.zheguang.core.OcrBlock
import dev.yunluo.zheguang.core.OcrRect
import dev.yunluo.zheguang.core.ScreenTranslateFilter
import dev.yunluo.zheguang.core.TranslateLanguage
import dev.yunluo.zheguang.handwriting.ScreenOcrEngine
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.translate.ScreenTranslateEngine
import dev.yunluo.zheguang.translate.ScreenTranslateListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 识屏翻译全屏结果视图控制器：
 * 同时供 [ScreenTranslateActivity]（单次跳转）与 [ScreenFloatingService]（直接以悬浮窗展示，绕过后台弹 Activity 限制）复用。
 */
internal class ScreenTranslateOverlayController(
    private val context: Context,
    private val onClose: () -> Unit,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ocrJob: Job? = null
    private var translateRequestId = -1
    private var translateSeq = 0
    private var destroyed = false

    private var capturedBitmap: Bitmap? = null
    private var recognizedBlocks: List<OcrBlock> = emptyList()
    private var targetLanguage: TranslateLanguage = ScreenTranslateFilter.sanitizeTarget(
        TranslateLanguage.targetOf(ZgSettings.screenTranslateTargetLang(context)),
    )

    private lateinit var rootView: FrameLayout
    private lateinit var overlayView: ScreenTranslateOverlayView
    private lateinit var topBar: DraggableBarLayout
    private lateinit var expandChip: TextView
    private lateinit var expandedControls: List<View>
    private lateinit var targetChip: TextView
    private lateinit var compareChip: TextView
    private lateinit var selectChip: TextView
    private lateinit var retryChip: TextView
    private lateinit var copyAllChip: TextView
    private var topBarCollapsed = false
    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0
    private lateinit var statusPill: LinearLayout
    private lateinit var statusSpinner: ProgressBar
    private lateinit var statusLabel: TextView
    private lateinit var detailCard: LinearLayout
    private lateinit var detailSourceText: TextView
    private lateinit var detailTargetText: TextView
    private var selectedBlockText: String = ""
    private var selectedTranslatedText: String = ""

    fun createView(bitmap: Bitmap): View {
        capturedBitmap = bitmap
        val root = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    when {
                        overlayView.isSelectionMode() -> setSelectionMode(false)
                        detailCard.visibility == View.VISIBLE -> {
                            detailCard.visibility = View.GONE
                            overlayView.setSelectedBlock(-1)
                        }
                        else -> onClose()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        rootView = root

        overlayView = ScreenTranslateOverlayView(context).apply {
            onBlockSelected = { entry ->
                if (entry == null) {
                    detailCard.visibility = View.GONE
                } else {
                    showBlockDetail(entry)
                }
            }
            onRegionSelected = { region ->
                // 保持在框选模式并继续高亮，支持连续多次框选不同小字气泡；点“框选中”或按返回键退出
                runRegionOcrAndTranslate(region)
            }
        }
        root.addView(
            overlayView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val dragGrip = TextView(context).apply {
            text = "⋮"
            setTextColor(Color.argb(145, 228, 228, 231))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(2), 0, dp(4), 0)
        }
        val closeBtn = pillButton("关闭", accent = false) { onClose() }
        targetChip = pillButton("", accent = false) { cycleTargetLanguage() }.apply {
            (background as? GradientDrawable)?.apply {
                setColor(Color.argb(120, 37, 99, 235))
                setStroke(dp(1), Color.argb(140, 96, 165, 250))
            }
            setTextColor(Color.WHITE)
        }
        compareChip = pillButton("原图", accent = false) { toggleOriginal() }
        selectChip = pillButton("框选", accent = false) { setSelectionMode(!overlayView.isSelectionMode()) }
        retryChip = pillButton("重试", accent = false) { retryAll() }
        copyAllChip = pillButton("复制", accent = false) { copyAllTranslations() }
        val collapseChip = pillButton("▴", accent = false) { setTopBarCollapsed(true) }.apply {
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        expandChip = pillButton("工具 ▾", accent = false) { setTopBarCollapsed(false) }.apply {
            visibility = View.GONE
        }
        expandedControls = listOf(dragGrip, closeBtn, targetChip, compareChip, selectChip, retryChip, copyAllChip, collapseChip)

        topBar = DraggableBarLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.argb(222, 24, 24, 28))
                setStroke(dp(1), Color.argb(45, 255, 255, 255))
            }
            elevation = dp(8).toFloat()
            addView(dragGrip, rowItemParams(marginEndDp = 2))
            addView(closeBtn, rowItemParams(marginEndDp = 4))
            addView(targetChip, rowItemParams(marginEndDp = 4))
            addView(compareChip, rowItemParams(marginEndDp = 4))
            addView(selectChip, rowItemParams(marginEndDp = 4))
            addView(retryChip, rowItemParams(marginEndDp = 4))
            addView(copyAllChip, rowItemParams(marginEndDp = 4))
            addView(collapseChip, rowItemParams(marginEndDp = 0))
            addView(expandChip, rowItemParams(marginEndDp = 0))
        }
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ),
        )

        statusSpinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
        }
        statusLabel = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(8), 0, 0, 0)
        }
        statusPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.argb(200, 24, 24, 28))
            }
            addView(statusSpinner, LinearLayout.LayoutParams(dp(16), dp(16)))
            addView(statusLabel)
        }
        root.addView(
            statusPill,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ),
        )

        detailSourceText = TextView(context).apply {
            setTextColor(Color.argb(190, 228, 228, 231))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        detailTargetText = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setPadding(0, dp(6), 0, dp(10))
        }
        val detailCopyBtn = pillButton("复制译文", accent = false) {
            val copyVal = selectedTranslatedText.ifBlank { selectedBlockText }
            copyToClipboard(copyVal, "已复制")
        }
        val detailInsertBtn = pillButton("填入输入框", accent = true) {
            val insertVal = selectedTranslatedText.ifBlank { selectedBlockText }
            if (insertVal.isNotBlank()) {
                PendingScreenTranslateInsert.put(context, insertVal)
                copyToClipboard(insertVal, "已准备填入，并已复制")
                onClose()
            }
        }
        val detailActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(detailCopyBtn, rowItemParams(marginEndDp = 8))
            addView(detailInsertBtn, rowItemParams(marginEndDp = 0))
        }
        val detailScroll = ScrollView(context).apply {
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(detailSourceText)
                    addView(detailTargetText)
                },
            )
        }
        detailCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.argb(236, 28, 28, 34))
                setStroke(dp(1), Color.argb(60, 255, 255, 255))
            }
            elevation = dp(10).toFloat()
            addView(
                detailScroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { weight = 1f },
            )
            addView(detailActions)
        }
        root.addView(
            detailCard,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ).apply {
                leftMargin = dp(14)
                rightMargin = dp(14)
                bottomMargin = dp(18)
            },
        )

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            insetLeft = sys.left
            insetTop = sys.top
            insetRight = sys.right
            insetBottom = sys.bottom
            (topBar.layoutParams as FrameLayout.LayoutParams).topMargin = sys.top + dp(10)
            (statusPill.layoutParams as FrameLayout.LayoutParams).topMargin = sys.top + dp(62)
            (detailCard.layoutParams as FrameLayout.LayoutParams).bottomMargin = sys.bottom + dp(16)
            topBar.requestLayout()
            statusPill.requestLayout()
            detailCard.requestLayout()
            topBar.post { clampTopBarTranslation() }
            insets
        }

        overlayView.setScreenshot(bitmap)
        updateTargetLabel()
        startOcrAndTranslate(bitmap)
        return root
    }

    private fun activeCloudOcrUrl(): String? = ZgSettings.activeScreenOcrCloudUrl(context)

    private fun startOcrAndTranslate(bitmap: Bitmap) {
        val cloudUrl = activeCloudOcrUrl()
        setStatus(
            loading = true,
            text = if (cloudUrl != null) "正在用云端高精度识别屏幕文字…" else "正在本地识别屏幕文字…",
        )
        val sessionConfig = ZgSettings.translateSessionConfig(context)
        ScreenTranslateEngine.prewarmModel(sessionConfig)
        ScreenOcrEngine.prewarmCloud(cloudUrl)

        ocrJob?.cancel()
        ocrJob = scope.launch {
            val blocks = withContext(Dispatchers.IO) {
                ScreenOcrEngine.recognizeBlocks(context.applicationContext, bitmap, cloudUrl)
            }
            if (destroyed) return@launch
            recognizedBlocks = blocks
            Log.i(
                "ZgScreenTranslate",
                "ocr blocks=${blocks.size} size=${bitmap.width}x${bitmap.height} " +
                    blocks.mapIndexed { i, b -> "[$i](${if (b.isVertical) "V" else "H"}:${b.box.left},${b.box.top}-${b.box.right},${b.box.bottom})=${b.text.replace('\n', ' ')}" }
                        .joinToString(" | "),
            )
            if (blocks.isEmpty()) {
                setStatus(loading = false, text = "未在当前画面识别到文字")
                return@launch
            }
            runBatchTranslation()
        }
    }

    private fun runBatchTranslation() {
        ScreenTranslateEngine.cancel(translateRequestId)
        val blocks = recognizedBlocks
        if (blocks.isEmpty()) return

        val needsTranslate = ScreenTranslateFilter.filterBatch(blocks, targetLanguage)
        if (overlayView.currentEntries().size != blocks.size) {
            overlayView.setBlocks(blocks, needsTranslate)
        } else {
            overlayView.clearTranslations(needsTranslate)
        }

        if (needsTranslate.none { it }) {
            setStatus(loading = false, text = "画面文字已是${targetLanguage.label}")
            return
        }

        val sessionConfig = ZgSettings.translateSessionConfig(context)
        val onlineProvider = ScreenTranslateEngine.resolveOnlineConfig(sessionConfig)?.provider
        setStatus(loading = true, text = onlineProvider?.let { "正在用${it.label}翻译…" } ?: "正在用离线模型翻译…")

        val reqSeq = ++translateSeq
        translateRequestId = ScreenTranslateEngine.translateBlocks(
            context = context.applicationContext,
            blocks = blocks,
            targetLanguage = targetLanguage,
            sessionConfig = sessionConfig,
            listener = object : ScreenTranslateListener {
                override fun onBlockTranslated(blockIndex: Int, translatedText: String) {
                    rootView.post {
                        if (!destroyed && reqSeq == translateSeq) {
                            overlayView.updateTranslation(blockIndex, translatedText)
                        }
                    }
                }

                override fun onDone(usedOffline: Boolean) {
                    rootView.post {
                        if (!destroyed && reqSeq == translateSeq) {
                            statusPill.visibility = View.GONE
                        }
                    }
                }

                override fun onError(message: String) {
                    rootView.post {
                        if (!destroyed && reqSeq == translateSeq) {
                            setStatus(loading = false, text = message)
                        }
                    }
                }
            },
        )
    }

    private fun setSelectionMode(enabled: Boolean) {
        if (overlayView.isSelectionMode() == enabled) return
        overlayView.setSelectionMode(enabled)
        updateSelectionChip(enabled)
        detailCard.visibility = View.GONE
        if (enabled) {
            setStatus(loading = false, text = "拖动框选需要放大重识的区域（可连续框选）")
        } else if (statusLabel.text.startsWith("拖动框选") || statusLabel.text.startsWith("可继续拖动框选")) {
            statusPill.visibility = View.GONE
        }
    }

    private fun updateSelectionChip(active: Boolean) {
        selectChip.text = if (active) "框选中" else "框选"
        (selectChip.background as? GradientDrawable)?.apply {
            setColor(if (active) Color.rgb(37, 99, 235) else Color.argb(45, 255, 255, 255))
            if (active) setStroke(dp(1), Color.rgb(147, 197, 253)) else setStroke(0, 0)
        }
        selectChip.setTextColor(if (active) Color.WHITE else Color.rgb(228, 228, 231))
        updateExpandChipStyle()
    }

    private fun setTopBarCollapsed(collapsed: Boolean) {
        if (topBarCollapsed == collapsed) return
        topBarCollapsed = collapsed
        val expandedVis = if (collapsed) View.GONE else View.VISIBLE
        expandedControls.forEach { it.visibility = expandedVis }
        expandChip.visibility = if (collapsed) View.VISIBLE else View.GONE
        updateExpandChipStyle()
        topBar.post { clampTopBarTranslation() }
    }

    private fun updateExpandChipStyle() {
        val activeSel = overlayView.isSelectionMode()
        expandChip.text = if (activeSel) "框选中 ▾" else "工具 ▾"
        (expandChip.background as? GradientDrawable)?.apply {
            setColor(if (activeSel) Color.rgb(37, 99, 235) else Color.argb(55, 255, 255, 255))
            if (activeSel) setStroke(dp(1), Color.rgb(147, 197, 253)) else setStroke(0, 0)
        }
        expandChip.setTextColor(Color.WHITE)
    }

    private fun clampTopBarTranslation() {
        if (!::rootView.isInitialized || rootView.width <= 0 || topBar.width <= 0) return
        val margin = dp(6).toFloat()
        val minTx = (insetLeft + margin) - topBar.left
        val maxTx = (rootView.width - insetRight - margin - topBar.width) - topBar.left
        val minTy = (insetTop + margin) - topBar.top
        val maxTy = (rootView.height - insetBottom - margin - topBar.height) - topBar.top
        if (maxTx >= minTx) {
            topBar.translationX = topBar.translationX.coerceIn(minTx, maxTx)
        }
        if (maxTy >= minTy) {
            topBar.translationY = topBar.translationY.coerceIn(minTy, maxTy)
        }
    }

    private fun retryAll() {
        val bmp = capturedBitmap ?: return
        if (bmp.isRecycled) return
        ScreenTranslateEngine.cancel(translateRequestId)
        ocrJob?.cancel()
        setSelectionMode(false)
        detailCard.visibility = View.GONE
        recognizedBlocks = emptyList()
        overlayView.setBlocks(emptyList(), emptyList())
        if (overlayView.isShowingOriginal()) {
            overlayView.setShowOriginal(false)
            updateCompareChip(false)
        }
        startOcrAndTranslate(bmp)
    }

    private fun runRegionOcrAndTranslate(region: OcrRect) {
        val bmp = capturedBitmap ?: return
        if (bmp.isRecycled) return
        detailCard.visibility = View.GONE
        if (overlayView.isShowingOriginal()) {
            overlayView.setShowOriginal(false)
            updateCompareChip(false)
        }
        setStatus(loading = true, text = "正在放大识别框选区域…")
        val sessionConfig = ZgSettings.translateSessionConfig(context)
        ScreenTranslateEngine.prewarmModel(sessionConfig)

        val cloudUrl = activeCloudOcrUrl()
        ocrJob?.cancel()
        ocrJob = scope.launch {
            val regionBlocks = withContext(Dispatchers.IO) {
                ScreenOcrEngine.recognizeRegionBlocks(context.applicationContext, bmp, region, cloudUrl)
            }
            if (destroyed) return@launch
            if (regionBlocks.isEmpty()) {
                setStatus(loading = false, text = "框选区域未识别到文字，可放大些再试")
                return@launch
            }
            val needsFlags = regionBlocks.map {
                ScreenTranslateFilter.needsTranslation(it.text, targetLanguage)
            }
            val added = overlayView.mergeRegionBlocks(regionBlocks, needsFlags, region)
            recognizedBlocks = overlayView.currentEntries().map { it.block }
            if (added.isEmpty()) {
                statusPill.visibility = View.GONE
                return@launch
            }
            val onlineProvider = ScreenTranslateEngine.resolveOnlineConfig(sessionConfig)?.provider
            setStatus(loading = true, text = onlineProvider?.let { "正在用${it.label}翻译选区…" } ?: "正在用离线模型翻译选区…")
            ScreenTranslateEngine.cancel(translateRequestId)
            val reqSeq = ++translateSeq
            translateRequestId = ScreenTranslateEngine.translateBlocks(
                context = context.applicationContext,
                blocks = added.map { it.second },
                targetLanguage = targetLanguage,
                sessionConfig = sessionConfig,
                listener = object : ScreenTranslateListener {
                    override fun onBlockTranslated(blockIndex: Int, translatedText: String) {
                        val targetEntryIdx = added.getOrNull(blockIndex)?.first ?: return
                        rootView.post {
                            if (!destroyed && reqSeq == translateSeq) {
                                overlayView.updateTranslation(targetEntryIdx, translatedText)
                            }
                        }
                    }

                    override fun onDone(usedOffline: Boolean) {
                        rootView.post {
                            if (!destroyed && reqSeq == translateSeq) {
                                if (overlayView.isSelectionMode()) {
                                    setStatus(loading = false, text = "可继续拖动框选，或点「框选中」退出")
                                } else {
                                    statusPill.visibility = View.GONE
                                }
                            }
                        }
                    }

                    override fun onError(message: String) {
                        rootView.post {
                            if (!destroyed && reqSeq == translateSeq) setStatus(loading = false, text = message)
                        }
                    }
                },
            )
        }
    }

    private fun cycleTargetLanguage() {
        setSelectionMode(false)
        val supported = ScreenTranslateFilter.SUPPORTED_TARGETS
        val idx = supported.indexOf(targetLanguage)
        targetLanguage = supported[(idx + 1) % supported.size]
        ZgSettings.setScreenTranslateTargetLang(context, targetLanguage.code)
        updateTargetLabel()
        detailCard.visibility = View.GONE
        if (overlayView.isShowingOriginal()) {
            overlayView.setShowOriginal(false)
            updateCompareChip(false)
        }
        runBatchTranslation()
    }

    private fun toggleOriginal() {
        setSelectionMode(false)
        val next = !overlayView.isShowingOriginal()
        overlayView.setShowOriginal(next)
        updateCompareChip(next)
    }

    private fun updateCompareChip(showingOriginal: Boolean) {
        compareChip.text = if (showingOriginal) "译文" else "原图"
        (compareChip.background as? GradientDrawable)?.setColor(
            if (showingOriginal) Color.argb(170, 59, 130, 246) else Color.argb(45, 255, 255, 255),
        )
        compareChip.setTextColor(if (showingOriginal) Color.WHITE else Color.rgb(228, 228, 231))
    }

    private fun copyAllTranslations() {
        val entries = overlayView.currentEntries()
        if (entries.isEmpty()) {
            Toast.makeText(context, "暂无可复制的文字", Toast.LENGTH_SHORT).show()
            return
        }
        val text = entries.joinToString("\n") { entry ->
            entry.translatedText?.takeIf { it.isNotBlank() } ?: entry.block.text
        }
        copyToClipboard(text, "已复制全部文本")
    }

    private fun showBlockDetail(entry: ScreenTranslateOverlayView.BlockEntry) {
        selectedBlockText = entry.block.text
        selectedTranslatedText = entry.translatedText.orEmpty()
        detailSourceText.text = selectedBlockText
        detailTargetText.text = selectedTranslatedText.ifBlank { "（该块保留原文）" }
        detailCard.visibility = View.VISIBLE
    }

    private fun copyToClipboard(text: String, toastText: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText("识屏翻译", text))
        Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
    }

    private fun updateTargetLabel() {
        targetChip.text = "译→${targetLanguage.chip}"
    }

    private fun setStatus(loading: Boolean, text: String) {
        statusPill.visibility = View.VISIBLE
        statusSpinner.visibility = if (loading) View.VISIBLE else View.GONE
        statusLabel.text = text
    }

    private fun pillButton(label: String, accent: Boolean, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextColor(if (accent) Color.WHITE else Color.rgb(228, 228, 231))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (accent) Color.rgb(37, 99, 235) else Color.argb(45, 255, 255, 255))
            }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun rowItemParams(marginEndDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(marginEndDp) }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private inner class DraggableBarLayout(context: Context) : LinearLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var downRawX = 0f
        private var downRawY = 0f
        private var startTx = 0f
        private var startTy = 0f
        private var dragging = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startTx = translationX
                    startTy = translationY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        dragging = true
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
            }
            return dragging
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTx = translationX
                    startTy = translationY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        translationX = startTx + dx
                        translationY = startTy + dy
                        clampTopBarTranslation()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    fun destroy() {
        destroyed = true
        ScreenTranslateEngine.cancel(translateRequestId)
        ocrJob?.cancel()
        scope.cancel()
        capturedBitmap?.recycle()
        capturedBitmap = null
    }
}
