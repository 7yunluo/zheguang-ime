// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.max
import kotlin.math.min

/** 计算完成的一个按键矩形。 */
data class KeyRect(
    val spec: KeySpec,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
}

/**
 * 一次布局的结果。
 *
 * @param keys 所有按键矩形，坐标相对键盘视图
 * @param candidateBarHeight 顶部候选栏高度
 * @param totalHeight 整个键盘视图高度
 * @param splitGap 中缝宽度，未分体时为 0
 * @param splitCenterPx 中缝中心的 x，未分体时为 0
 * @param hitExpansionPx 按键命中框向四周外扩的最大距离
 * @param isSplit 是否按左右两半排布，中缝被调到 0 时仍为 true
 */
data class KeyboardMetrics(
    val keys: List<KeyRect>,
    val candidateBarHeight: Float,
    val totalHeight: Float,
    val splitGap: Float,
    val splitCenterPx: Float = 0f,
    val hitExpansionPx: Float = 0f,
    val isSplit: Boolean = splitCenterPx > 0f,
) {
    /** 按键原始矩形按相邻键间隙的中线向外扩展后的命中框。 */
    private data class HitBox(
        val key: KeyRect,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        fun contains(x: Float, y: Float): Boolean =
            x >= left && x < right && y >= top && y < bottom
    }

    private val hitBoxes: List<HitBox> by lazy(LazyThreadSafetyMode.NONE) { buildHitBoxes() }

    fun hitTest(x: Float, y: Float): KeyRect? = hitBoxes.firstOrNull { it.contains(x, y) }?.key

    /**
     * 带个人拇指偏移与语言模型先验的动态热区命中判定；[adaptive] 为 null 或禁用时退回静态几何命中。
     */
    fun hitTest(x: Float, y: Float, adaptive: AdaptiveHitContext?): KeyRect? =
        AdaptiveHitTest.hitTest(this, x, y, adaptive)

    private fun buildHitBoxes(): List<HitBox> {
        val expansion = hitExpansionPx.coerceAtLeast(0f)
        return keys.map { key ->
            // 首次落指才建命中区。一次扫描四个方向，避免给每颗键分配多份邻键列表。
            var leftEdge: Float? = null
            var rightEdge: Float? = null
            var upperEdge: Float? = null
            var lowerEdge: Float? = null
            for (other in keys) {
                if (other === key) continue
                if (other.top < key.bottom && other.bottom > key.top) {
                    if (other.right <= key.left && (leftEdge == null || other.right > leftEdge)) {
                        leftEdge = other.right
                    }
                    if (other.left >= key.right && (rightEdge == null || other.left < rightEdge)) {
                        rightEdge = other.left
                    }
                }
                if (other.bottom <= key.top && (upperEdge == null || other.bottom > upperEdge)) {
                    upperEdge = other.bottom
                }
                if (other.top >= key.bottom && (lowerEdge == null || other.top < lowerEdge)) {
                    lowerEdge = other.top
                }
            }
            val left = key.left - horizontalExpansion(expansion, key.left, leftEdge, forward = false)
            val right = key.right + horizontalExpansion(expansion, key.right, rightEdge, forward = true)
            val topSpace = if (upperEdge != null) (key.top - upperEdge) / 2f else key.top - candidateBarHeight
            val bottomSpace = if (lowerEdge != null) (lowerEdge - key.bottom) / 2f else 0f
            val top = key.top - minOf(expansion, topSpace).coerceAtLeast(0f)
            val bottom = key.bottom + minOf(expansion, bottomSpace).coerceAtLeast(0f)
            HitBox(key, left, top, right, bottom)
        }
    }

    private fun horizontalExpansion(
        expansion: Float,
        edge: Float,
        neighborEdge: Float?,
        forward: Boolean,
    ): Float {
        if (neighborEdge == null) return expansion
        val gap = if (forward) neighborEdge - edge else edge - neighborEdge
        return minOf(expansion, gap.coerceAtLeast(0f) / 2f)
    }

    /** 整体水平平移键区，用于把收窄后的键盘放在铺满的背景里。 */
    fun shifted(dx: Float): KeyboardMetrics {
        if (dx == 0f) return this
        return copy(
            keys = keys.map { it.copy(left = it.left + dx, right = it.right + dx) },
            splitCenterPx = if (isSplit) splitCenterPx + dx else 0f,
        )
    }

    /** 某个动作对应的全部按键的并集矩形，用于给盖在上面的浮层定位；没有这个动作时为 null。 */
    fun boundsOf(action: KeyAction): KeyBounds? {
        val matched = keys.filter { it.spec.action == action }
        if (matched.isEmpty()) return null
        return KeyBounds(
            left = matched.minOf { it.left },
            top = matched.minOf { it.top },
            right = matched.maxOf { it.right },
            bottom = matched.maxOf { it.bottom },
        )
    }
}

/** 一块矩形区域，坐标相对键盘视图。 */
data class KeyBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** 分体键盘的手动调节。 */
data class SplitTuning(
    /** 中缝宽度，未指定时按设备铰链推算。 */
    val gapPx: Float? = null,
    /** 左右两半共用的宽度比例，两块同时等比变化。 */
    val scale: Float = 1f,
    /** 两半外侧相对屏幕边缘的额外留白，左右相等。 */
    val marginPx: Float = 0f,
)

/** 把布局声明换算成像素矩形。 */
object KeyboardMetricsCalculator {

    /** 顶部候选栏高度。 */
    const val CANDIDATE_BAR_DP = 50f

    /** 行间距。 */
    const val ROW_GAP_DP = 8f

    /** 工具条行高。 */
    const val TOOLBAR_HEIGHT_DP = CANDIDATE_BAR_DP - ROW_GAP_DP

    /** 工具条 / 候选栏与第一行按键之间的间距。 */
    const val TOP_BLOCK_GAP_DP = 2f

    /** 按键命中框向四周外扩的最大距离。 */
    const val HIT_EXPANSION_DP = 12f

    /** 同一行相邻按键的默认左右间距。 */
    const val DEFAULT_KEY_GAP_DP = 3f

    private const val SIDE_PADDING_DP = 4f
    private const val MIN_SPLIT_GAP_DP = 56f
    private const val HINGE_PADDING_DP = 12f
    private const val SPLIT_MIN_WIDTH_DP = 600f
    private const val MIN_HALF_SCALE = 0.5f

    /** 中缝切换键：边长按中缝宽度的比例取，并夹在这个区间里。 */
    private const val GAP_KEY_RATIO = 0.78f
    private const val GAP_KEY_MIN_DP = 26f
    private const val GAP_KEY_MAX_DP = 46f

    /** 行内对齐方向。 */
    private const val ALIGN_START = 0
    private const val ALIGN_END = 1
    private const val ALIGN_CENTER = 2

    fun compute(
        layout: KeyboardSpec,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        posture: DevicePosture,
        fold: FoldGeometry? = null,
        bottomInsetPx: Int = 0,
        topBarPx: Int = 0,
        splitTuning: SplitTuning? = null,
        keyGapDp: Float = DEFAULT_KEY_GAP_DP,
    ): KeyboardMetrics {
        val bar = topBarPx.toFloat()
        val side = SIDE_PADDING_DP * density
        val keyGap = keyGapDp.coerceAtLeast(0f) * density
        val rowGap = ROW_GAP_DP * density
        val rows = layout.rows.size.coerceAtLeast(1)
        val weights = if (layout.rowWeights.size == rows) layout.rowWeights else List(rows) { 1f }
        val rowSplits = if (layout.rowSplits.size == rows) layout.rowSplits else List(rows) { true }
        val rowSplitAfter = if (layout.rowSplitAfter.size == rows) layout.rowSplitAfter else List(rows) { 0 }
        val hasToolbar = layout.rows.firstOrNull()?.takeIf { it.isNotEmpty() }?.all { it.isTool } == true
        val toolbarPx = if (hasToolbar) TOOLBAR_HEIGHT_DP * density else 0f
        val topGap = TOP_BLOCK_GAP_DP * density
        val gaps = gapsAfter(rows, hasToolbar, bar > 0f, rowGap, topGap)
        val weightedRows = if (hasToolbar) 1 until rows else 0 until rows
        val fixed = fixedRowDp(layout, rows)
        val scalableRows = weightedRows.filter { fixed[it] <= 0f }
        val fixedPx = weightedRows.sumOf { max(fixed[it], 0f).toDouble() }.toFloat() * density
        val totalWeight = scalableRows.sumOf { weights[it].toDouble() }.toFloat().coerceAtLeast(0.01f)
        val available = (heightPx - bar - gaps - toolbarPx - fixedPx).coerceAtLeast(0f)
        val rowHeights = weights.mapIndexed { index, weight ->
            when {
                hasToolbar && index == 0 -> toolbarPx
                fixed[index] > 0f -> fixed[index] * density
                else -> max(available * weight / totalWeight, 24f * density)
            }
        }
        val totalHeight = bar + gaps + rowHeights.sum() + bottomInsetPx

        val split = shouldSplit(posture, widthPx, density)
        val tuning = splitTuning ?: SplitTuning()
        val splitGap = if (!split) {
            0f
        } else {
            tuning.gapPx ?: hingeGap(fold, density)
        }
        val halfScale = tuning.scale.coerceIn(MIN_HALF_SCALE, 1f)
        val margin = tuning.marginPx.coerceAtLeast(0f)
        val width = widthPx.toFloat()
        val center = (fold?.hingeCenterXPx ?: (width / 2f)).coerceIn(width * 0.3f, width * 0.7f)

        // 所有普通行共用一个字母键宽，短行靠居中留白，不再各自按区间铺满。
        val fullUnit = (width - side * 2f - (layout.unitWidth - 1f) * keyGap) / layout.unitWidth
        // 分体时半区要放下最宽的一行：键数取最多的、权重和取最大的，保证各半键宽一致。
        var halfCount = 1f
        var halfWeight = 1f
        layout.rows.forEachIndexed { index, row ->
            if (!rowSplits[index]) return@forEachIndexed
            val (left, right) = splitRow(row, rowSplitAfter[index])
            halfCount = maxOf(halfCount, maxOf(left.size, right.size).toFloat())
            halfWeight = maxOf(
                halfWeight,
                maxOf(left.sumOf { it.weight.toDouble() }, right.sumOf { it.weight.toDouble() }).toFloat(),
            )
        }
        val halfZone = (center - splitGap / 2f - (side + margin)).coerceAtLeast(1f)
        val halfUnit = (halfZone - (halfCount - 1f) * keyGap) / halfWeight
        val baseUnit = if (split) halfUnit else fullUnit
        val keys = ArrayList<KeyRect>()
        var rowTop = bar + if (bar > 0f) topGap else rowGap
        // 非工具条那几行的上下边界，中缝里那颗切换键按它垂直居中
        var contentTop = 0f
        var contentBottom = 0f
        var contentSeen = false
        layout.rows.forEachIndexed { index, row ->
            val rowHeight = rowHeights[index]
            val top = rowTop
            val bottom = top + rowHeight
            rowTop = bottom + if (hasToolbar && index == 0) topGap else rowGap
            if (row.none { it.isTool }) {
                if (!contentSeen) {
                    contentTop = top
                    contentSeen = true
                }
                contentBottom = bottom
            }
            if (split && rowSplits[index]) {
                val (leftKeys, rightKeys) = splitRow(row, rowSplitAfter[index])
                val leftEnd = center - splitGap / 2f
                val rightStart = center + splitGap / 2f
                // 外侧贴屏幕边距，内侧按 halfScale 向外侧收窄，各行在收窄后的半区内保持对齐。
                val outer = side + margin
                val leftScaledEnd = outer + (leftEnd - outer).coerceAtLeast(0f) * halfScale
                val rightScaledStart = width - outer - (width - outer - rightStart).coerceAtLeast(0f) * halfScale
                val unit = ((halfZone * halfScale - (halfCount - 1f) * keyGap) / halfWeight).coerceAtLeast(1f)
                val rowFull = row.sumOf { it.weight.toDouble() } >= layout.unitWidth - 0.01
                // 纯功能键的底行铺满收窄后的半区，空格这类键的内侧与其余行对齐。
                if (row.none { it.action == KeyAction.TEXT }) {
                    val leftFill = fillUnit(leftKeys, leftScaledEnd - outer, keyGap)
                    val rightFill = fillUnit(rightKeys, width - outer - rightScaledStart, keyGap)
                    keys += placeFixed(leftKeys, outer, leftScaledEnd, keyGap, top, bottom, leftFill, ALIGN_END)
                    keys += placeFixed(rightKeys, rightScaledStart, width - outer, keyGap, top, bottom, rightFill, ALIGN_START)
                    return@forEachIndexed
                }
                keys += placeFixed(
                    leftKeys,
                    outer,
                    leftScaledEnd,
                    keyGap,
                    top,
                    bottom,
                    unit,
                    if (rowFull) ALIGN_START else ALIGN_END,
                )
                keys += placeFixed(
                    rightKeys,
                    rightScaledStart,
                    width - outer,
                    keyGap,
                    top,
                    bottom,
                    unit,
                    if (rowFull) ALIGN_END else ALIGN_START,
                )
            } else if (row.all { it.isTool }) {
                keys += placeEven(row, side, width - side, keyGap, top, bottom)
            } else {
                // 不参与分体的行仍跟主键盘的外边距对齐，避免数字页等页面铺满整屏。
                val outer = if (split) side + tuning.marginPx else side
                val weight = row.sumOf { it.weight.toDouble() }.toFloat()
                val hasLetters = row.any { it.action == KeyAction.TEXT }
                keys += when {
                    // 满行（整行权重正好一个跨度）按权重铺满贴边，短行用统一键宽居中
                    !hasLetters || weight >= layout.unitWidth - 0.01f ->
                        placeUnits(row, outer, width - outer, keyGap, top, bottom, layout.unitWidth)

                    else -> placeFixed(row, outer, width - outer, keyGap, top, bottom, fullUnit)
                }
            }
        }

        // 中缝里那颗切换键：宽度跟着中缝走，垂直居中在键区上
        if (split && layout.gapKey != null && contentSeen) {
            val size = (splitGap * GAP_KEY_RATIO)
                .coerceIn(GAP_KEY_MIN_DP * density, GAP_KEY_MAX_DP * density)
            val top = contentTop + (contentBottom - contentTop - size) / 2f
            keys += KeyRect(layout.gapKey, center - size / 2f, top, center + size / 2f, top + size)
        }

        return KeyboardMetrics(
            keys = keys,
            candidateBarHeight = bar,
            totalHeight = totalHeight,
            splitGap = if (split) splitGap else 0f,
            isSplit = split,
            splitCenterPx = if (split) center else 0f,
            hitExpansionPx = HIT_EXPANSION_DP * density,
        )
    }

    /** 按布局行数和权重计算键盘内容高度，不含底部导航栏留白。 */
    fun contentHeightPx(
        layout: KeyboardSpec,
        keyHeightDp: Float,
        density: Float,
        topBarDp: Float = 0f,
    ): Int {
        val rows = layout.rows.size.coerceAtLeast(1)
        val weights = if (layout.rowWeights.size == rows) layout.rowWeights else List(rows) { 1f }
        val hasToolbar = layout.rows.firstOrNull()?.takeIf { it.isNotEmpty() }?.all { it.isTool } == true
        val contentRows = (if (hasToolbar) 1 else 0) until rows
        val fixed = fixedRowDp(layout, rows)
        val fixedDp = contentRows.sumOf { max(fixed[it], 0f).toDouble() }.toFloat()
        val contentWeight = contentRows.filter { fixed[it] <= 0f }
            .sumOf { weights[it].toDouble() }.toFloat()
        val gaps = gapsAfter(rows, hasToolbar, topBarDp > 0f, ROW_GAP_DP, TOP_BLOCK_GAP_DP)
        val totalDp = gaps + topBarDp + fixedDp +
            (if (hasToolbar) TOOLBAR_HEIGHT_DP else 0f) + keyHeightDp * contentWeight
        return (totalDp * density).toInt()
    }

    /**
     * 内容行里随键高变化的权重和。
     *
     * 工具条与 [KeyboardSpec.rowFixedDp] 大于 0 的行不计入，拖动调节键盘高度时按它把像素换算成键高。
     */
    fun scalableContentWeight(layout: KeyboardSpec): Float {
        val rows = layout.rows.size.coerceAtLeast(1)
        val weights = if (layout.rowWeights.size == rows) layout.rowWeights else List(rows) { 1f }
        val hasToolbar = layout.rows.firstOrNull()?.takeIf { it.isNotEmpty() }?.all { it.isTool } == true
        val contentRows = (if (hasToolbar) 1 else 0) until rows
        val fixed = fixedRowDp(layout, rows)
        return contentRows.filter { fixed[it] <= 0f }
            .sumOf { weights[it].toDouble() }.toFloat().coerceAtLeast(0.01f)
    }

    /** 每行的固定高度（dp），没声明或为 0 的行随键高变化。 */
    private fun fixedRowDp(layout: KeyboardSpec, rows: Int): List<Float> =
        if (layout.rowFixedDp.size == rows) layout.rowFixedDp else List(rows) { 0f }

    /**
     * 各行之外的垂直间距总和。
     *
     * 顶部栏（候选栏或工具条）与第一行按键之间比普通行间距更紧，
     * 两种状态都收同样的量，键盘总高和第一行按键的位置才不会随组字跳变。
     */
    private fun gapsAfter(
        rows: Int,
        hasToolbar: Boolean,
        hasBar: Boolean,
        rowGap: Float,
        topGap: Float,
    ): Float {
        val leading = if (hasBar) topGap else rowGap
        val afterToolbar = if (hasToolbar) topGap else rowGap
        return leading + rowGap * (rows - 1) + afterToolbar
    }

    /** 当前姿态与宽度下是否分体。 */
    fun shouldSplit(posture: DevicePosture, widthPx: Int, density: Float): Boolean {
        if (posture == DevicePosture.COMPACT) return false
        return widthPx >= SPLIT_MIN_WIDTH_DP * density
    }

    private fun hingeGap(fold: FoldGeometry?, density: Float): Float {
        val hinge = fold?.hingeWidthPx ?: 0
        return if (hinge > 0) hinge + 2f * HINGE_PADDING_DP * density else MIN_SPLIT_GAP_DP * density
    }

    /** 按指定键数或行宽把一行切成左右两半；空格键跨中线时拆成两个半宽空格。 */
    private fun splitRow(row: List<KeySpec>, splitAfter: Int): Pair<List<KeySpec>, List<KeySpec>> {
        if (row.size < 2) return row to emptyList()
        val index = (if (splitAfter in 1 until row.size) splitAfter else autoSplitIndex(row))
            .coerceIn(1, row.size - 1)
        val boundary = row[index]
        val left: List<KeySpec>
        val right: List<KeySpec>
        if (boundary.action == KeyAction.SPACE && boundary.weight >= 2f) {
            val half = boundary.copy(weight = boundary.weight / 2f)
            left = row.subList(0, index) + half
            right = listOf(half) + row.subList(index + 1, row.size)
        } else {
            left = row.subList(0, index)
            right = row.subList(index, row.size)
        }
        return mirrorDuplicates(left, right)
    }

    /** 自动分体点：按行宽权重找中线。 */
    private fun autoSplitIndex(row: List<KeySpec>): Int {
        val total = row.sumOf { it.weight.toDouble() }
        if (row.all { it.weight == row.first().weight }) {
            return (row.size + 1) / 2
        }
        var acc = 0.0
        var index = 0
        while (index < row.size && acc + row[index].weight <= total / 2.0) {
            acc += row[index].weight
            index++
        }
        return index
    }

    /** 把标了分体复制的键补到另一半的内侧。 */
    private fun mirrorDuplicates(
        left: List<KeySpec>,
        right: List<KeySpec>,
    ): Pair<List<KeySpec>, List<KeySpec>> {
        val leftMirrors = left.filter { it.splitDuplicate }
        val rightMirrors = right.filter { it.splitDuplicate }
        val newRight = if (leftMirrors.isEmpty()) {
            right
        } else {
            leftMirrors.map { it.copy(splitDuplicate = false) } + right
        }
        val newLeft = if (rightMirrors.isEmpty()) {
            left
        } else {
            left + rightMirrors.map { it.copy(splitDuplicate = false) }
        }
        return newLeft to newRight
    }



    /** 一行铺满某个区间时每个单位宽度的值。 */
    private fun fillUnit(keys: List<KeySpec>, zone: Float, gap: Float): Float {
        if (keys.isEmpty()) return 0f
        val weight = keys.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(0.01f)
        return ((zone - (keys.size - 1) * gap) / weight).coerceAtLeast(1f)
    }

    /** 按统一字母键宽排布，整行在区间内居中。 */
    private fun placeFixed(
        keys: List<KeySpec>,
        left: Float,
        right: Float,
        gap: Float,
        top: Float,
        bottom: Float,
        unit: Float,
        align: Int = ALIGN_CENTER,
    ): List<KeyRect> {
        if (keys.isEmpty()) return emptyList()
        val span = keys.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(0.01f)
        // 区间放不下时整体等比压缩，保证不越界也不互相压叠。
        val fitUnit = ((right - left - (keys.size - 1) * gap) / span).coerceAtLeast(1f)
        val letterUnit = minOf(unit, fitUnit)
        val total = span * letterUnit + (keys.size - 1) * gap
        val slack = (right - left - total).coerceAtLeast(0f)
        val offset = when (align) {
            ALIGN_START -> 0f
            ALIGN_END -> slack
            else -> slack / 2f
        }
        var x = left + offset
        return keys.map { spec ->
            val width = spec.weight * letterUnit
            KeyRect(spec, x, top, x + width, bottom).also { x += width + gap }
        }
    }

    /** 按等宽单位排布：行内键宽一致，键数不足时整行居中。 */    private fun placeUnits(
        keys: List<KeySpec>,
        left: Float,
        right: Float,
        gap: Float,
        top: Float,
        bottom: Float,
        units: Float,
    ): List<KeyRect> {
        if (keys.isEmpty()) return emptyList()
        val totalWeight = keys.sumOf { it.weight.toDouble() }.toFloat()
        val spanUnits = max(units, totalWeight)
        val gapCount = (keys.size - 1).toFloat()
        val unit = (right - left - gapCount * gap) / spanUnits
        var x = left + (spanUnits - totalWeight) * (unit + gap) / 2f
        return keys.map { spec ->
            val width = spec.weight * unit
            KeyRect(spec, x, top, x + width, bottom).also { x += width + gap }
        }
    }

    /** 工具条按可用宽度均分。 */
    private fun placeEven(
        keys: List<KeySpec>,
        left: Float,
        right: Float,
        gap: Float,
        top: Float,
        bottom: Float,
    ): List<KeyRect> {
        if (keys.isEmpty()) return emptyList()
        val width = (right - left - gap * (keys.size - 1)) / keys.size
        var x = left
        return keys.map { spec ->
            KeyRect(spec, x, top, x + width, bottom).also { x += width + gap }
        }
    }

}
