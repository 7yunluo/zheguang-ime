// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import dev.yunluo.zheguang.core.OcrBlock
import dev.yunluo.zheguang.core.OcrRect
import dev.yunluo.zheguang.core.OcrSlotLayout
import dev.yunluo.zheguang.core.OcrSlotRect
import dev.yunluo.zheguang.core.VerticalTextTypesetter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 识屏翻译画布：铺底冻结的截图，在每个识别并翻译完成的段落块上
 * 采样周边背景色擦除原文字，再自适应字号绘制译文，并支持点击单块对照/复制/回填。
 */
@SuppressLint("ViewConstructor")
internal class ScreenTranslateOverlayView(context: Context) : View(context) {

    data class BlockEntry(
        val index: Int,
        val block: OcrBlock,
        val bgColor: Int,
        val textColor: Int,
        var translatedText: String? = null,
        var needsTranslate: Boolean = true,
        var cachedWidthPx: Int = -1,
        var cachedHeightPx: Int = -1,
        var cachedLayout: StaticLayout? = null,
        var cachedVerticalPlan: VerticalTextTypesetter.VerticalLayoutPlan? = null,
        var resolvedSlot: RectF = RectF(),
        var drawRect: RectF = RectF(),
    )

    var onBlockSelected: ((BlockEntry?) -> Unit)? = null
    var onRegionSelected: ((OcrRect) -> Unit)? = null

    private var screenshot: Bitmap? = null
    private val entries = ArrayList<BlockEntry>()
    private var showOriginal = false
    private var selectionMode = false
    private val selectionRect = RectF()
    private var hasActiveDrag = false
    private var selectedIndex = -1

    private val imageRect = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dimPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.argb(95, 0, 0, 0)
    }
    private val pendingStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * resources.displayMetrics.density
        color = Color.argb(120, 96, 165, 250)
    }
    private val selectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
        color = Color.rgb(59, 130, 246)
    }
    private val selectionStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * resources.displayMetrics.density
        color = Color.rgb(96, 165, 250)
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val boundsRect = Rect()

    private val minTextSizePx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        9.0f,
        resources.displayMetrics,
    )
    private val padPx = 2f * resources.displayMetrics.density
    private val linePadPx = 1.2f * resources.displayMetrics.density
    private val slotGapPx = padPx * 2f + 3f * resources.displayMetrics.density
    private val cornerPx = 4f * resources.displayMetrics.density
    private val minVerticalBoxW = 54f * resources.displayMetrics.density
    private val minSlotW = 36f * resources.displayMetrics.density
    private val minSlotH = 18f * resources.displayMetrics.density
    private var slotsDirty = true

    private var downX = 0f
    private var downY = 0f

    fun setScreenshot(bitmap: Bitmap) {
        screenshot = bitmap
        entries.clear()
        selectedIndex = -1
        slotsDirty = true
        updateImageRect()
        invalidate()
    }

    fun setBlocks(blocks: List<OcrBlock>, needsTranslateFlags: List<Boolean>) {
        val bmp = screenshot
        entries.clear()
        selectedIndex = -1
        slotsDirty = true
        for (i in blocks.indices) {
            val block = blocks[i]
            val bg = if (bmp != null && !bmp.isRecycled) sampleBackgroundColor(bmp, block.box) else Color.WHITE
            val fg = if (ColorUtils.calculateLuminance(bg) > 0.45) Color.rgb(24, 24, 27) else Color.rgb(244, 244, 245)
            entries += BlockEntry(
                index = i,
                block = block,
                bgColor = bg,
                textColor = fg,
                needsTranslate = needsTranslateFlags.getOrElse(i) { true },
            )
        }
        invalidate()
    }

    fun clearTranslations(needsTranslateFlags: List<Boolean>) {
        for (i in entries.indices) {
            val e = entries[i]
            e.translatedText = null
            e.needsTranslate = needsTranslateFlags.getOrElse(i) { true }
            e.cachedLayout = null
            e.cachedVerticalPlan = null
            e.cachedWidthPx = -1
            e.cachedHeightPx = -1
        }
        invalidate()
    }

    fun updateTranslation(index: Int, translated: String) {
        val entry = entries.getOrNull(index) ?: return
        entry.translatedText = translated
        entry.cachedLayout = null
        entry.cachedVerticalPlan = null
        entry.cachedWidthPx = -1
        entry.cachedHeightPx = -1
        invalidate()
    }

    fun setShowOriginal(original: Boolean) {
        if (showOriginal == original) return
        showOriginal = original
        invalidate()
    }

    fun isShowingOriginal(): Boolean = showOriginal

    fun setSelectionMode(enabled: Boolean) {
        if (selectionMode == enabled) return
        selectionMode = enabled
        hasActiveDrag = false
        selectionRect.setEmpty()
        invalidate()
    }

    fun isSelectionMode(): Boolean = selectionMode

    /**
     * 把手动框选出的局部块合并到当前画面列表，移除被新框覆盖的旧识别项，
     * 返回重新编号后需要发起翻译的新块列表 `(index, OcrBlock)`。
     */
    fun mergeRegionBlocks(
        newBlocks: List<OcrBlock>,
        needsTranslateFlags: List<Boolean>,
        region: OcrRect,
    ): List<Pair<Int, OcrBlock>> {
        val bmp = screenshot
        val kept = entries.filterNot { existing ->
            val b = existing.block.box
            val centerInside = b.centerX >= region.left && b.centerX <= region.right &&
                b.centerY >= region.top && b.centerY <= region.bottom
            if (centerInside) return@filterNot true
            val ix = (min(b.right, region.right) - max(b.left, region.left)).coerceAtLeast(0)
            val iy = (min(b.bottom, region.bottom) - max(b.top, region.top)).coerceAtLeast(0)
            val inter = ix * iy
            b.area > 0 && inter >= b.area * 0.45f
        }
        entries.clear()
        kept.forEachIndexed { idx, entry ->
            entries += entry.copy(
                index = idx,
                cachedLayout = null,
                cachedVerticalPlan = null,
                cachedWidthPx = -1,
                cachedHeightPx = -1,
                resolvedSlot = RectF(),
                drawRect = RectF(),
            )
        }
        val addedForTranslate = ArrayList<Pair<Int, OcrBlock>>()
        for (i in newBlocks.indices) {
            val block = newBlocks[i]
            val idx = entries.size
            val bg = if (bmp != null && !bmp.isRecycled) sampleBackgroundColor(bmp, block.box) else Color.WHITE
            val fg = if (ColorUtils.calculateLuminance(bg) > 0.45) Color.rgb(24, 24, 27) else Color.rgb(244, 244, 245)
            val needs = needsTranslateFlags.getOrElse(i) { true }
            entries += BlockEntry(
                index = idx,
                block = block,
                bgColor = bg,
                textColor = fg,
                needsTranslate = needs,
            )
            if (needs) addedForTranslate += idx to block
        }
        slotsDirty = true
        selectedIndex = -1
        invalidate()
        return addedForTranslate
    }

    fun setSelectedBlock(index: Int) {
        selectedIndex = index
        invalidate()
    }

    fun currentEntries(): List<BlockEntry> = entries

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateImageRect()
        slotsDirty = true
        entries.forEach {
            it.cachedLayout = null
            it.cachedVerticalPlan = null
            it.cachedWidthPx = -1
            it.cachedHeightPx = -1
        }
    }

    private fun updateImageRect() {
        val bmp = screenshot ?: return
        if (width <= 0 || height <= 0 || bmp.width <= 0 || bmp.height <= 0) return
        val scale = min(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val left = (width - drawW) * 0.5f
        val top = (height - drawH) * 0.5f
        imageRect.set(left, top, left + drawW, top + drawH)
    }

    private fun ensureSlotsResolved(scaleX: Float, scaleY: Float) {
        if (!slotsDirty || entries.isEmpty()) return
        val inputs = entries.map { entry ->
            val b = entry.block.box
            OcrSlotLayout.SlotInput(
                base = OcrSlotRect(
                    left = imageRect.left + b.left * scaleX,
                    top = imageRect.top + b.top * scaleY,
                    right = imageRect.left + b.right * scaleX,
                    bottom = imageRect.top + b.bottom * scaleY,
                ),
                isVertical = entry.block.isVertical,
            )
        }
        val bounds = OcrSlotRect(imageRect.left, imageRect.top, imageRect.right, imageRect.bottom)
        val resolved = OcrSlotLayout.resolveSlots(
            inputs = inputs,
            bounds = bounds,
            minVerticalWidth = minVerticalBoxW,
            gap = slotGapPx,
            minWidthFloor = minSlotW,
            minHeightFloor = minSlotH,
        )
        for (i in entries.indices) {
            val s = resolved[i]
            entries[i].resolvedSlot.set(s.left, s.top, s.right, s.bottom)
        }
        slotsDirty = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = screenshot ?: return
        if (bmp.isRecycled || imageRect.isEmpty) return

        canvas.drawBitmap(bmp, null, imageRect, bitmapPaint)
        if (showOriginal) return

        val scaleX = imageRect.width() / bmp.width.toFloat()
        val scaleY = imageRect.height() / bmp.height.toFloat()
        ensureSlotsResolved(scaleX, scaleY)

        data class PreparedDraw(
            val entry: BlockEntry,
            val horizontalLayout: StaticLayout? = null,
            val verticalPlan: VerticalTextTypesetter.VerticalLayoutPlan? = null,
            val textX: Float = 0f,
            val textY: Float = 0f,
            val vRight: Float = 0f,
            val vTop: Float = 0f,
        )
        val prepared = ArrayList<PreparedDraw>(entries.size)

        for (entry in entries) {
            val translated = entry.translatedText
            val slot = entry.resolvedSlot
            val b = entry.block.box
            if (translated.isNullOrBlank()) {
                entry.drawRect.set(
                    imageRect.left + b.left * scaleX,
                    imageRect.top + b.top * scaleY,
                    imageRect.left + b.right * scaleX,
                    imageRect.top + b.bottom * scaleY,
                )
                if (entry.needsTranslate) {
                    canvas.drawRoundRect(entry.drawRect, cornerPx, cornerPx, pendingStrokePaint)
                }
                continue
            }

            if (VerticalTextTypesetter.shouldRenderVertical(translated, entry.block.isVertical)) {
                val origRect = OcrSlotRect(
                    left = imageRect.left + b.left * scaleX,
                    top = imageRect.top + b.top * scaleY,
                    right = imageRect.left + b.right * scaleX,
                    bottom = imageRect.top + b.bottom * scaleY,
                )
                val slotRect = OcrSlotRect(slot.left, slot.top, slot.right, slot.bottom)
                val plan = obtainVerticalPlan(
                    entry = entry,
                    text = translated,
                    maxW = max(12f, slot.width()),
                    maxH = max(16f, slot.height()),
                    scaleX = scaleX,
                )
                val placed = VerticalTextTypesetter.placeInSlot(plan, origRect, slotRect)
                val clampedRight = placed.right.coerceIn(
                    (imageRect.left + placed.width).coerceAtMost(imageRect.right),
                    imageRect.right,
                )
                val clampedLeft = (clampedRight - placed.width).coerceAtLeast(imageRect.left)
                val clampedTop = placed.top.coerceIn(
                    imageRect.top,
                    (imageRect.bottom - placed.height).coerceAtLeast(imageRect.top),
                )
                val clampedBottom = (clampedTop + placed.height).coerceAtMost(imageRect.bottom)
                entry.drawRect.set(
                    (clampedLeft - padPx).coerceAtLeast(imageRect.left),
                    (clampedTop - padPx).coerceAtLeast(imageRect.top),
                    (clampedRight + padPx).coerceAtMost(imageRect.right),
                    (clampedBottom + padPx).coerceAtMost(imageRect.bottom),
                )
                prepared += PreparedDraw(
                    entry = entry,
                    verticalPlan = plan,
                    vRight = clampedRight,
                    vTop = clampedTop,
                )
                continue
            }

            var boxW = max(12f, slot.width())
            val boxH = max(12f, slot.height())
            if (entry.block.lineCount == 1 && !entry.block.isVertical) {
                val origPx = max(minTextSizePx, entry.block.avgLineHeight * scaleY * 0.94f)
                val singleW = measureTextWidth(translated, origPx)
                if (singleW > boxW) {
                    val rightLimit = availableRightForHorizontal(entry, slot)
                    boxW = min(rightLimit - slot.left, max(boxW, singleW)).coerceAtLeast(boxW)
                }
            }
            val layout = obtainLayout(entry, translated, boxW, boxH, scaleY)
            var maxLineW = 0f
            for (r in 0 until layout.lineCount) {
                maxLineW = max(maxLineW, layout.getLineWidth(r))
            }
            val neededW = max(boxW, maxLineW)
            val neededH = max(boxH, layout.height.toFloat())

            val textTopOffset = (boxH - layout.height) * 0.5f
            val textY = (slot.top + textTopOffset).coerceIn(
                imageRect.top + 1f,
                (imageRect.bottom - layout.height - 1f).coerceAtLeast(imageRect.top + 1f),
            )
            val rectLeft = (slot.left - padPx).coerceAtLeast(imageRect.left)
            val rectTop = min(slot.top - padPx, textY - 1f).coerceAtLeast(imageRect.top)
            val rectRight = (slot.left + neededW + padPx).coerceAtMost(imageRect.right)
            val rectBottom = max(slot.top + neededH + padPx, textY + layout.height + 1f).coerceAtMost(imageRect.bottom)
            entry.drawRect.set(rectLeft, rectTop, rectRight, rectBottom)

            prepared += PreparedDraw(
                entry = entry,
                horizontalLayout = layout,
                textX = slot.left,
                textY = textY,
            )
        }

        // Pass 1：先用原始单行框（带微小内边距）精确擦除原文，保证相邻气泡修剪边缘不残余旧字
        val tempLineRect = RectF()
        for (item in prepared) {
            fillPaint.color = item.entry.bgColor
            for (lb in item.entry.block.lineBoxes) {
                tempLineRect.set(
                    (imageRect.left + lb.left * scaleX - linePadPx).coerceAtLeast(imageRect.left),
                    (imageRect.top + lb.top * scaleY - linePadPx).coerceAtLeast(imageRect.top),
                    (imageRect.left + lb.right * scaleX + linePadPx).coerceAtMost(imageRect.right),
                    (imageRect.top + lb.bottom * scaleY + linePadPx).coerceAtMost(imageRect.bottom),
                )
                canvas.drawRoundRect(tempLineRect, cornerPx, cornerPx, fillPaint)
            }
        }

        // Pass 2：再统一铺设已退让消重后的译文底框，确保不会盖掉任何已绘制的译文字母
        for (item in prepared) {
            fillPaint.color = item.entry.bgColor
            canvas.drawRoundRect(item.entry.drawRect, cornerPx, cornerPx, fillPaint)
            if (item.entry.index == selectedIndex) {
                canvas.drawRoundRect(item.entry.drawRect, cornerPx, cornerPx, selectedStrokePaint)
            }
        }

        // Pass 3：最后统一绘制全部译文文字
        for (item in prepared) {
            val vPlan = item.verticalPlan
            if (vPlan != null) {
                drawVerticalPlan(canvas, vPlan, item.entry.textColor, item.vRight, item.vTop)
            } else {
                val hLayout = item.horizontalLayout ?: continue
                canvas.save()
                canvas.translate(item.textX, item.textY)
                hLayout.draw(canvas)
                canvas.restore()
            }
        }

        if (selectionMode) {
            canvas.drawRect(imageRect, dimPaint)
            if (hasActiveDrag && !selectionRect.isEmpty) {
                canvas.save()
                canvas.clipRect(selectionRect)
                canvas.drawBitmap(bmp, null, imageRect, bitmapPaint)
                canvas.restore()
                canvas.drawRect(selectionRect, selectionStrokePaint)
            }
        }
    }

    private fun measureTextWidth(text: String, textSizePx: Float): Float {
        textPaint.textSize = textSizePx
        return text.lineSequence().maxOfOrNull { textPaint.measureText(it) } ?: 0f
    }

    private fun availableRightForHorizontal(entry: BlockEntry, slot: RectF): Float {
        var rightLimit = imageRect.right
        for (other in entries) {
            if (other.index == entry.index) continue
            val o = other.resolvedSlot
            if (o.isEmpty) continue
            val yOverlap = min(slot.bottom + slotGapPx, o.bottom) - max(slot.top - slotGapPx, o.top)
            if (yOverlap > 0f && o.left >= slot.right - 2f) {
                rightLimit = min(rightLimit, o.left - slotGapPx)
            }
        }
        return max(slot.right, rightLimit)
    }

    private fun obtainLayout(
        entry: BlockEntry,
        text: String,
        boxW: Float,
        boxH: Float,
        scaleY: Float,
    ): StaticLayout {
        val availW = max(24, boxW.roundToInt())
        val availH = max(16, boxH.roundToInt())
        val existing = entry.cachedLayout
        if (existing != null && entry.cachedWidthPx == availW && entry.cachedHeightPx == availH) return existing

        val targetOrigSize = max(minTextSizePx, entry.block.avgLineHeight * scaleY * 0.94f)
        val softFloor = max(minTextSizePx, targetOrigSize * 0.72f)
        var size = targetOrigSize
        var layout = buildStaticLayout(text, availW, size, entry.textColor)

        fun fits(candidate: StaticLayout, heightLimit: Float): Boolean {
            if (candidate.height > heightLimit) return false
            for (r in 0 until candidate.lineCount) {
                if (candidate.getLineWidth(r) > availW + 1f) return false
            }
            return true
        }

        val strictLimit = max(boxH + size * 0.28f, boxH * 1.10f)
        while (size > softFloor + 0.3f && !fits(layout, strictLimit)) {
            size = (size * 0.90f).coerceAtLeast(softFloor)
            layout = buildStaticLayout(text, availW, size, entry.textColor)
        }
        val relaxedLimit = max(boxH + size * 0.35f, boxH * 1.24f)
        while (size > minTextSizePx + 0.3f && !fits(layout, relaxedLimit)) {
            size = (size * 0.90f).coerceAtLeast(minTextSizePx)
            layout = buildStaticLayout(text, availW, size, entry.textColor)
        }
        entry.cachedWidthPx = availW
        entry.cachedHeightPx = availH
        entry.cachedLayout = layout
        return layout
    }

    private fun buildStaticLayout(
        text: String,
        widthPx: Int,
        textSizePx: Float,
        color: Int,
    ): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSizePx
            this.color = color
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.0f)
            .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL)
            .build()
    }

    private fun obtainVerticalPlan(
        entry: BlockEntry,
        text: String,
        maxW: Float,
        maxH: Float,
        scaleX: Float,
    ): VerticalTextTypesetter.VerticalLayoutPlan {
        val availW = max(12, maxW.roundToInt())
        val availH = max(16, maxH.roundToInt())
        val existing = entry.cachedVerticalPlan
        if (existing != null && entry.cachedWidthPx == availW && entry.cachedHeightPx == availH) return existing

        val targetOrigSize = max(minTextSizePx, entry.block.avgLineHeight * scaleX * 0.94f)
        val plan = VerticalTextTypesetter.layout(
            text = text,
            targetSizePx = targetOrigSize,
            minSizePx = minTextSizePx,
            maxWidthPx = availW.toFloat(),
            maxHeightPx = availH.toFloat(),
            measureRunWidth = { run, sizePx ->
                textPaint.textSize = sizePx
                textPaint.measureText(run)
            },
        )
        entry.cachedWidthPx = availW
        entry.cachedHeightPx = availH
        entry.cachedVerticalPlan = plan
        return plan
    }

    private fun drawVerticalPlan(
        canvas: Canvas,
        plan: VerticalTextTypesetter.VerticalLayoutPlan,
        color: Int,
        rightX: Float,
        topY: Float,
    ) {
        if (plan.columns.isEmpty()) return
        val oldAlign = textPaint.textAlign
        val oldSize = textPaint.textSize
        textPaint.color = color
        val colHalfW = plan.colWidthPx * 0.5f

        for (col in plan.columns) {
            val colCenterX = rightX - col.offsetFromRightPx - colHalfW
            for (g in col.glyphs) {
                val tok = g.token
                if (tok.kind == VerticalTextTypesetter.TokenKind.SPACE ||
                    tok.kind == VerticalTextTypesetter.TokenKind.LINE_BREAK
                ) {
                    continue
                }
                val cellCenterY = topY + g.yTopPx + g.advancePx * 0.5f
                textPaint.textSize = plan.textSizePx
                when (tok.kind) {
                    VerticalTextTypesetter.TokenKind.UPRIGHT -> {
                        textPaint.textAlign = Paint.Align.CENTER
                        val fm = textPaint.fontMetrics
                        canvas.drawText(tok.text, colCenterX, cellCenterY - (fm.ascent + fm.descent) * 0.5f, textPaint)
                    }
                    VerticalTextTypesetter.TokenKind.CORNER_PUNCT -> {
                        textPaint.textAlign = Paint.Align.LEFT
                        textPaint.getTextBounds(tok.text, 0, tok.text.length, boundsRect)
                        val targetX = colCenterX + plan.textSizePx * 0.22f
                        val targetY = cellCenterY - plan.textSizePx * 0.20f
                        if (!boundsRect.isEmpty) {
                            canvas.drawText(
                                tok.text,
                                targetX - boundsRect.exactCenterX(),
                                targetY - boundsRect.exactCenterY(),
                                textPaint,
                            )
                        } else {
                            textPaint.textAlign = Paint.Align.CENTER
                            val fm = textPaint.fontMetrics
                            canvas.drawText(tok.text, targetX, targetY - (fm.ascent + fm.descent) * 0.5f, textPaint)
                        }
                    }
                    VerticalTextTypesetter.TokenKind.ROTATE_90 -> {
                        textPaint.textAlign = Paint.Align.LEFT
                        textPaint.getTextBounds(tok.text, 0, tok.text.length, boundsRect)
                        canvas.save()
                        canvas.translate(colCenterX, cellCenterY)
                        canvas.rotate(90f)
                        if (!boundsRect.isEmpty) {
                            canvas.drawText(tok.text, -boundsRect.exactCenterX(), -boundsRect.exactCenterY(), textPaint)
                        } else {
                            textPaint.textAlign = Paint.Align.CENTER
                            val fm = textPaint.fontMetrics
                            canvas.drawText(tok.text, 0f, -(fm.ascent + fm.descent) * 0.5f, textPaint)
                        }
                        canvas.restore()
                    }
                    VerticalTextTypesetter.TokenKind.TATE_CHU_YOKO -> {
                        textPaint.textAlign = Paint.Align.CENTER
                        var subSize = plan.textSizePx * 0.78f
                        textPaint.textSize = subSize
                        val w = textPaint.measureText(tok.text)
                        val maxAllowed = plan.colWidthPx * 0.94f
                        if (w > maxAllowed && w > 0f) {
                            subSize *= maxAllowed / w
                            textPaint.textSize = subSize
                        }
                        val fm = textPaint.fontMetrics
                        canvas.drawText(tok.text, colCenterX, cellCenterY - (fm.ascent + fm.descent) * 0.5f, textPaint)
                    }
                    VerticalTextTypesetter.TokenKind.SIDEWAYS_RUN -> {
                        textPaint.textAlign = Paint.Align.CENTER
                        val fm = textPaint.fontMetrics
                        canvas.save()
                        canvas.translate(colCenterX, cellCenterY)
                        canvas.rotate(90f)
                        canvas.drawText(tok.text, 0f, -(fm.ascent + fm.descent) * 0.5f, textPaint)
                        canvas.restore()
                    }
                    VerticalTextTypesetter.TokenKind.SPACE,
                    VerticalTextTypesetter.TokenKind.LINE_BREAK -> Unit
                }
            }
        }
        textPaint.textAlign = oldAlign
        textPaint.textSize = oldSize
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selectionMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x.coerceIn(imageRect.left, imageRect.right)
                    downY = event.y.coerceIn(imageRect.top, imageRect.bottom)
                    hasActiveDrag = true
                    selectionRect.set(downX, downY, downX, downY)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val curX = event.x.coerceIn(imageRect.left, imageRect.right)
                    val curY = event.y.coerceIn(imageRect.top, imageRect.bottom)
                    selectionRect.set(
                        min(downX, curX),
                        min(downY, curY),
                        max(downX, curX),
                        max(downY, curY),
                    )
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val curX = event.x.coerceIn(imageRect.left, imageRect.right)
                    val curY = event.y.coerceIn(imageRect.top, imageRect.bottom)
                    selectionRect.set(
                        min(downX, curX),
                        min(downY, curY),
                        max(downX, curX),
                        max(downY, curY),
                    )
                    val minDragPx = 18f * resources.displayMetrics.density
                    val bmp = screenshot
                    if (event.actionMasked == MotionEvent.ACTION_UP &&
                        bmp != null && !bmp.isRecycled && !imageRect.isEmpty &&
                        selectionRect.width() >= minDragPx && selectionRect.height() >= minDragPx
                    ) {
                        val left = (((selectionRect.left - imageRect.left) / imageRect.width()) * bmp.width)
                            .roundToInt().coerceIn(0, bmp.width)
                        val top = (((selectionRect.top - imageRect.top) / imageRect.height()) * bmp.height)
                            .roundToInt().coerceIn(0, bmp.height)
                        val right = (((selectionRect.right - imageRect.left) / imageRect.width()) * bmp.width)
                            .roundToInt().coerceIn(0, bmp.width)
                        val bottom = (((selectionRect.bottom - imageRect.top) / imageRect.height()) * bmp.height)
                            .roundToInt().coerceIn(0, bmp.height)
                        hasActiveDrag = false
                        selectionRect.setEmpty()
                        invalidate()
                        onRegionSelected?.invoke(OcrRect(left, top, right, bottom))
                    } else {
                        hasActiveDrag = false
                        selectionRect.setEmpty()
                        invalidate()
                    }
                    return true
                }
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (dx * dx + dy * dy <= 24f * 24f * resources.displayMetrics.density * resources.displayMetrics.density) {
                    val hit = findEntryAt(event.x, event.y)
                    if (hit != null) {
                        selectedIndex = hit.index
                        invalidate()
                        onBlockSelected?.invoke(hit)
                        return true
                    } else if (selectedIndex >= 0) {
                        selectedIndex = -1
                        invalidate()
                        onBlockSelected?.invoke(null)
                    }
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun findEntryAt(x: Float, y: Float): BlockEntry? {
        for (i in entries.indices.reversed()) {
            val e = entries[i]
            if (e.drawRect.contains(x, y)) return e
        }
        return null
    }

    /** 在文本框四边外缘采样 12 点取亮度中位数像素颜色，保证深浅色界面贴字都不违和。 */
    private fun sampleBackgroundColor(bmp: Bitmap, box: OcrRect): Int {
        val w = bmp.width
        val h = bmp.height
        val pad = 3
        val sx0 = (box.left - pad).coerceIn(0, w - 1)
        val sx1 = (box.right + pad).coerceIn(0, w - 1)
        val sy0 = (box.top - pad).coerceIn(0, h - 1)
        val sy1 = (box.bottom + pad).coerceIn(0, h - 1)
        val midX = ((box.left + box.right) / 2).coerceIn(0, w - 1)
        val midY = ((box.top + box.bottom) / 2).coerceIn(0, h - 1)
        val q1X = (box.left + box.width / 4).coerceIn(0, w - 1)
        val q3X = (box.left + (box.width * 3) / 4).coerceIn(0, w - 1)

        val samples = listOf(
            bmp.getPixel(sx0, sy0),
            bmp.getPixel(q1X, sy0),
            bmp.getPixel(midX, sy0),
            bmp.getPixel(q3X, sy0),
            bmp.getPixel(sx1, sy0),
            bmp.getPixel(sx0, midY),
            bmp.getPixel(sx1, midY),
            bmp.getPixel(sx0, sy1),
            bmp.getPixel(q1X, sy1),
            bmp.getPixel(midX, sy1),
            bmp.getPixel(q3X, sy1),
            bmp.getPixel(sx1, sy1),
        ).sortedBy { ColorUtils.calculateLuminance(it) }
        val median = samples[samples.size / 2]
        return Color.rgb(Color.red(median), Color.green(median), Color.blue(median))
    }
}
