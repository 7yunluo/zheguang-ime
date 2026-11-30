// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 屏幕坐标系里的整数矩形。 */
data class OcrRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val area: Int get() = width * height
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun union(other: OcrRect): OcrRect = OcrRect(
        left = min(left, other.left),
        top = min(top, other.top),
        right = max(right, other.right),
        bottom = max(bottom, other.bottom),
    )

    fun clamped(maxWidth: Int, maxHeight: Int): OcrRect = OcrRect(
        left = left.coerceIn(0, maxWidth),
        top = top.coerceIn(0, maxHeight),
        right = right.coerceIn(0, maxWidth),
        bottom = bottom.coerceIn(0, maxHeight),
    )
}

/** DBNet 检出的带主轴方向的文本框，供旋转拉平裁剪及坐标映射。 */
data class OcrDetBox(
    val aabb: OcrRect,
    val centerX: Float,
    val centerY: Float,
    /** 沿文本主轴方向的长度（像素）。 */
    val majorLength: Float,
    /** 垂直于主轴方向的厚度（像素）。 */
    val minorLength: Float,
    /** 主轴相对 +X 方向的角度（度），范围 `[-90, 90)`。 */
    val angleDeg: Float,
    /** 主轴更接近竖直方向（`|angleDeg| > 45°` 或竖长正交框）。 */
    val isVertical: Boolean,
)

/** 单行 OCR 识别结果。 */
data class OcrLine(
    val box: OcrRect,
    val text: String,
    val score: Float,
    val isVertical: Boolean = false,
    /** 云端整气泡识别时附带的单列/单行真实字号提示（> 0 时优先用作基准字号）。 */
    val fontSizeHint: Float = 0f,
    /** 云端已将同气泡多列合并时保留的原始子列矩形列表，供精确擦除原文。 */
    val subBoxes: List<OcrRect> = emptyList(),
)

/** 经排版聚类后的自然段落块，作为翻译和原位覆盖绘制的最小单位。 */
data class OcrBlock(
    val box: OcrRect,
    val text: String,
    val lineCount: Int,
    val avgLineHeight: Float,
    val isVertical: Boolean = false,
    /** 组成该段落块的原始单行矩形列表，供精确擦除原文（避免联合外框把相邻气泡涂掉）。 */
    val lineBoxes: List<OcrRect> = listOf(box),
)

/** 解析 PP-OCRv5 字典行，还原 YAML 导出时带上的单/双引号包裹。 */
object OcrDictParser {

    fun unquoteLine(raw: String): String {
        if (raw.length >= 2 && raw.first() == '\'' && raw.last() == '\'') {
            return raw.substring(1, raw.length - 1).replace("''", "'")
        }
        if (raw.length >= 2 && raw.first() == '"' && raw.last() == '"') {
            return raw.substring(1, raw.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }
        return raw
    }

    fun parseDictLines(lines: List<String>): List<String> {
        val body = if (lines.lastOrNull()?.isEmpty() == true) lines.dropLast(1) else lines
        if (body.isEmpty()) return emptyList()
        return listOf("<blank>") + body.map(::unquoteLine)
    }
}

/** 通用 CTC 贪心解码：保留中/日/英/数字/空格/常用符号。 */
object CtcDecoder {

    fun decode(
        probs: FloatArray,
        timeSteps: Int,
        numClasses: Int,
        dict: List<String>,
    ): Pair<String, Float> {
        if (timeSteps <= 0 || numClasses <= 1 || dict.size <= 1) return "" to 0f
        val validClasses = min(numClasses, dict.size)
        val out = StringBuilder()
        var prevClass = 0
        var scoreSum = 0f
        var charCount = 0

        for (t in 0 until timeSteps) {
            val base = t * numClasses
            if (base + validClasses > probs.size) break
            var bestClass = 0
            var bestProb = probs[base]
            for (c in 1 until validClasses) {
                val p = probs[base + c]
                if (p > bestProb) {
                    bestProb = p
                    bestClass = c
                }
            }
            if (bestClass != 0 && bestClass != prevClass) {
                out.append(dict[bestClass])
                scoreSum += bestProb
                charCount++
            }
            prevClass = bestClass
        }

        val text = out.toString().trim()
        val avgScore = if (charCount > 0) scoreSum / charCount else 0f
        return text to avgScore
    }
}

/**
 * DBNet（PP-OCRv5_mobile_det）概率图后处理：
 * 阈值二值化 → 4 邻域连通域扫描 → PCA 主轴旋转框 → Unclip 扩张 → 映射回原图坐标。
 */
object DbNetPostProcess {

    fun extractBoxes(
        probMap: FloatArray,
        mapWidth: Int,
        mapHeight: Int,
        srcWidth: Int,
        srcHeight: Int,
        contentWidth: Int = mapWidth,
        contentHeight: Int = mapHeight,
        thresh: Float = 0.28f,
        boxThresh: Float = 0.45f,
        unclipRatio: Float = 1.15f,
        minAreaPx: Int = 8,
        minBoxSizePx: Int = 6,
        maxCandidates: Int = 320,
    ): List<OcrRect> = extractDetBoxes(
        probMap = probMap,
        mapWidth = mapWidth,
        mapHeight = mapHeight,
        srcWidth = srcWidth,
        srcHeight = srcHeight,
        contentWidth = contentWidth,
        contentHeight = contentHeight,
        thresh = thresh,
        boxThresh = boxThresh,
        unclipRatio = unclipRatio,
        minAreaPx = minAreaPx,
        minBoxSizePx = minBoxSizePx,
        maxCandidates = maxCandidates,
    ).map { it.aabb }

    fun extractDetBoxes(
        probMap: FloatArray,
        mapWidth: Int,
        mapHeight: Int,
        srcWidth: Int,
        srcHeight: Int,
        contentWidth: Int = mapWidth,
        contentHeight: Int = mapHeight,
        thresh: Float = 0.28f,
        boxThresh: Float = 0.45f,
        unclipRatio: Float = 1.15f,
        minAreaPx: Int = 8,
        minBoxSizePx: Int = 6,
        maxCandidates: Int = 320,
    ): List<OcrDetBox> {
        if (mapWidth <= 0 || mapHeight <= 0 || srcWidth <= 0 || srcHeight <= 0) return emptyList()
        val activeW = contentWidth.coerceIn(1, mapWidth)
        val activeH = contentHeight.coerceIn(1, mapHeight)
        val total = mapWidth * mapHeight
        if (probMap.size < total) return emptyList()

        val visited = BooleanArray(total)
        val queue = IntArray(total)
        val scaleX = srcWidth.toFloat() / activeW.toFloat()
        val scaleY = srcHeight.toFloat() / activeH.toFloat()

        data class RawDet(val box: OcrDetBox, val score: Float)
        val collected = ArrayList<RawDet>(64)

        for (sy in 0 until activeH) {
            val rowBase = sy * mapWidth
            for (sx in 0 until activeW) {
                val startIdx = rowBase + sx
                if (visited[startIdx] || probMap[startIdx] <= thresh) continue

                visited[startIdx] = true
                var head = 0
                var tail = 0
                queue[tail++] = startIdx

                var minX = sx
                var maxX = sx
                var minY = sy
                var maxY = sy
                var area = 0
                var scoreSum = 0f
                var sumX = 0.0
                var sumY = 0.0
                var sumXX = 0.0
                var sumYY = 0.0
                var sumXY = 0.0

                while (head < tail) {
                    val idx = queue[head++]
                    val cy = idx / mapWidth
                    val cx = idx - cy * mapWidth
                    area++
                    scoreSum += probMap[idx]
                    val fx = cx.toDouble()
                    val fy = cy.toDouble()
                    sumX += fx
                    sumY += fy
                    sumXX += fx * fx
                    sumYY += fy * fy
                    sumXY += fx * fy

                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    if (cx > 0) {
                        val n = idx - 1
                        if (!visited[n] && probMap[n] > thresh) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cx + 1 < activeW) {
                        val n = idx + 1
                        if (!visited[n] && probMap[n] > thresh) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy > 0) {
                        val n = idx - mapWidth
                        if (!visited[n] && probMap[n] > thresh) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy + 1 < activeH) {
                        val n = idx + mapWidth
                        if (!visited[n] && probMap[n] > thresh) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }

                if (area < minAreaPx) continue
                val meanScore = scoreSum / area.toFloat()
                if (meanScore < boxThresh) continue

                val bw = (maxX - minX + 1).toFloat()
                val bh = (maxY - minY + 1).toFloat()
                val perimeter = 2f * (bw + bh)
                if (perimeter <= 0f) continue

                val meanX = sumX / area
                val meanY = sumY / area
                val cxx = sumXX / area - meanX * meanX
                val cyy = sumYY / area - meanY * meanY
                val cxy = sumXY / area - meanX * meanY
                val thetaRad = if (abs(cxy) < 1e-6 && abs(cxx - cyy) < 1e-6) {
                    0.0
                } else {
                    0.5 * atan2(2.0 * cxy, cxx - cyy)
                }
                val rawAngleDeg = Math.toDegrees(thetaRad).toFloat()
                val nearHorizontal = abs(rawAngleDeg) <= 5f
                val nearVertical = abs(abs(rawAngleDeg) - 90f) <= 5f

                if (nearHorizontal || nearVertical) {
                    val d = (bw * bh) * unclipRatio / perimeter
                    val isTall = bh > bw * 1.45f
                    val padX = if (isTall) d * 0.72f else d
                    val dyTop = if (isTall) d * 0.85f else d * 0.80f
                    val dyBot = if (isTall) d * 0.85f else d * 0.60f

                    val left = ((minX - padX) * scaleX).roundToInt().coerceIn(0, srcWidth)
                    val top = ((minY - dyTop) * scaleY).roundToInt().coerceIn(0, srcHeight)
                    val right = ((maxX + 1f + padX) * scaleX).roundToInt().coerceIn(0, srcWidth)
                    val bottom = ((maxY + 1f + dyBot) * scaleY).roundToInt().coerceIn(0, srcHeight)
                    val aabb = OcrRect(left, top, right, bottom)
                    if (aabb.width >= minBoxSizePx && aabb.height >= minBoxSizePx) {
                        val major = if (isTall) aabb.height.toFloat() else aabb.width.toFloat()
                        val minor = if (isTall) aabb.width.toFloat() else aabb.height.toFloat()
                        collected += RawDet(
                            OcrDetBox(
                                aabb = aabb,
                                centerX = aabb.centerX,
                                centerY = aabb.centerY,
                                majorLength = major,
                                minorLength = minor,
                                angleDeg = 0f,
                                isVertical = isTall,
                            ),
                            meanScore,
                        )
                    }
                    continue
                }

                // 倾斜文本框：沿 PCA 主轴 (u, v) 投影求紧致旋转矩形并做 Unclip 扩张
                val ux = cos(thetaRad).toFloat()
                val uy = sin(thetaRad).toFloat()
                val vx = -uy
                val vy = ux
                var minU = Float.MAX_VALUE
                var maxU = -Float.MAX_VALUE
                var minV = Float.MAX_VALUE
                var maxV = -Float.MAX_VALUE
                for (k in 0 until tail) {
                    val idx = queue[k]
                    val cy = (idx / mapWidth).toFloat()
                    val cx = (idx - cy * mapWidth)
                    val u = cx * ux + cy * uy
                    val v = cx * vx + cy * vy
                    if (u < minU) minU = u
                    if (u > maxU) maxU = u
                    if (v < minV) minV = v
                    if (v > maxV) maxV = v
                }
                val lenU = (maxU - minU + 1f).coerceAtLeast(1f)
                val lenV = (maxV - minV + 1f).coerceAtLeast(1f)
                val rotPerim = 2f * (lenU + lenV)
                val dRot = (lenU * lenV) * unclipRatio / rotPerim
                val padU = dRot * 0.90f
                val padV = dRot * 0.78f
                val u0 = minU - padU
                val u1 = maxU + 1f + padU
                val v0 = minV - padV
                val v1 = maxV + 1f + padV

                val cu = (u0 + u1) * 0.5f
                val cv = (v0 + v1) * 0.5f
                val cxSrc = (cu * ux + cv * vx) * scaleX
                val cySrc = (cu * uy + cv * vy) * scaleY
                val majorSrc = hypot((u1 - u0) * ux * scaleX, (u1 - u0) * uy * scaleY)
                val minorSrc = hypot((v1 - v0) * vx * scaleX, (v1 - v0) * vy * scaleY)

                val xs = floatArrayOf(
                    (u0 * ux + v0 * vx) * scaleX,
                    (u1 * ux + v0 * vx) * scaleX,
                    (u1 * ux + v1 * vx) * scaleX,
                    (u0 * ux + v1 * vx) * scaleX,
                )
                val ys = floatArrayOf(
                    (u0 * uy + v0 * vy) * scaleY,
                    (u1 * uy + v0 * vy) * scaleY,
                    (u1 * uy + v1 * vy) * scaleY,
                    (u0 * uy + v1 * vy) * scaleY,
                )
                val aabb = OcrRect(
                    left = xs.min().roundToInt().coerceIn(0, srcWidth),
                    top = ys.min().roundToInt().coerceIn(0, srcHeight),
                    right = xs.max().roundToInt().coerceIn(0, srcWidth),
                    bottom = ys.max().roundToInt().coerceIn(0, srcHeight),
                )
                if (aabb.width >= minBoxSizePx && aabb.height >= minBoxSizePx) {
                    val isVert = abs(rawAngleDeg) > 45f && majorSrc > minorSrc * 1.35f
                    collected += RawDet(
                        OcrDetBox(
                            aabb = aabb,
                            centerX = cxSrc,
                            centerY = cySrc,
                            majorLength = majorSrc,
                            minorLength = minorSrc,
                            angleDeg = rawAngleDeg,
                            isVertical = isVert,
                        ),
                        meanScore,
                    )
                }
            }
        }

        if (collected.isEmpty()) return emptyList()
        return collected
            .sortedWith(compareBy<RawDet> { it.box.aabb.top }.thenBy { it.box.aabb.left })
            .take(maxCandidates)
            .map { it.box }
    }
}

/**
 * 将碎裂的 OCR 单行按排版几何聚类成自然段/气泡块：
 * 1. 横排文本：同行左右相近碎片先横拼，再把上下紧邻、水平对齐的多行纵拼成段；
 * 2. 竖排文本（漫画/竖排书籍）：按同一气泡内垂直范围重叠、宽度相近、水平间距紧凑的竖列，
 *    **从右到左**依次合并成一个自然段块。
 */
object OcrLayoutGrouper {

    fun groupLines(lines: List<OcrLine>): List<OcrBlock> {
        val valid = lines.filter { !it.box.isEmpty && it.text.isNotBlank() }
        if (valid.isEmpty()) return emptyList()

        val horizontal = valid
            .filter { !it.isVertical }
            .sortedWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })
        val vertical = valid
            .filter { it.isVertical }
            .sortedWith(compareByDescending<OcrLine> { it.box.centerX }.thenBy { it.box.top })

        val hBlocks = if (horizontal.isNotEmpty()) {
            groupHorizontal(horizontal).sortedWith(compareBy<OcrBlock> { it.box.top }.thenBy { it.box.left })
        } else {
            emptyList()
        }
        val vBlocks = if (vertical.isNotEmpty()) {
            groupVerticalRightToLeft(vertical).sortedWith(compareBy<OcrBlock> { it.box.top }.thenByDescending { it.box.centerX })
        } else {
            emptyList()
        }
        val out = ArrayList<OcrBlock>(hBlocks.size + vBlocks.size)
        var hi = 0
        var vi = 0
        while (hi < hBlocks.size && vi < vBlocks.size) {
            if (hBlocks[hi].box.top <= vBlocks[vi].box.top) {
                out += hBlocks[hi++]
            } else {
                out += vBlocks[vi++]
            }
        }
        while (hi < hBlocks.size) out += hBlocks[hi++]
        while (vi < vBlocks.size) out += vBlocks[vi++]
        return out
    }

    private fun groupHorizontal(sorted: List<OcrLine>): List<OcrBlock> {
        // Step 1: 先把同一水平线上的相邻碎片拼成完整视觉行
        val visualLines = mergeSameRowFragments(sorted)

        // Step 2: 纵向把属于同一段落的行聚成块
        val blocks = ArrayList<MutableList<OcrLine>>(visualLines.size)
        for (line in visualLines) {
            val target = findBestBlockFor(line, blocks)
            if (target != null) {
                target += line
            } else {
                blocks += mutableListOf(line)
            }
        }

        return blocks.map { group ->
            var box = group[0].box
            var heightSum = 0f
            val lineBoxes = ArrayList<OcrRect>(group.size)
            val text = StringBuilder()
            for (i in group.indices) {
                val item = group[i]
                box = box.union(item.box)
                heightSum += if (item.fontSizeHint > 0f) item.fontSizeHint else item.box.height.toFloat()
                if (item.subBoxes.isNotEmpty()) lineBoxes.addAll(item.subBoxes) else lineBoxes += item.box
                if (i == 0) {
                    text.append(item.text.trim())
                } else {
                    appendWrapped(text, item.text.trim())
                }
            }
            OcrBlock(
                box = box,
                text = text.toString().trim(),
                lineCount = lineBoxes.size,
                avgLineHeight = heightSum / group.size,
                isVertical = false,
                lineBoxes = lineBoxes,
            )
        }
    }

    /** 竖排文本按「从右到左」聚成漫画气泡/竖排段落块。 */
    private fun groupVerticalRightToLeft(sortedRtl: List<OcrLine>): List<OcrBlock> {
        val columns = mergeSameColumnFragments(sortedRtl)
        val bubbles = ArrayList<MutableList<OcrLine>>(columns.size)
        for (col in columns) {
            val target = findBestVerticalBubbleFor(col, bubbles)
            if (target != null) {
                target += col
            } else {
                bubbles += mutableListOf(col)
            }
        }
        return bubbles.map { group ->
            // 气泡内按从右到左顺序拼接
            val rtlGroup = group.sortedByDescending { it.box.centerX }
            var box = rtlGroup[0].box
            var charSizeSum = 0f
            val lineBoxes = ArrayList<OcrRect>(rtlGroup.size)
            val text = StringBuilder()
            for (i in rtlGroup.indices) {
                val item = rtlGroup[i]
                box = box.union(item.box)
                charSizeSum += if (item.fontSizeHint > 0f) item.fontSizeHint else item.box.width.toFloat()
                if (item.subBoxes.isNotEmpty()) lineBoxes.addAll(item.subBoxes) else lineBoxes += item.box
                if (i == 0) {
                    text.append(item.text.trim())
                } else {
                    appendWrapped(text, item.text.trim())
                }
            }
            OcrBlock(
                box = box,
                text = text.toString().trim(),
                lineCount = lineBoxes.size,
                avgLineHeight = charSizeSum / rtlGroup.size,
                isVertical = true,
                lineBoxes = lineBoxes,
            )
        }
    }

    /** 同一竖列被空白截断成上下两段时先纵向合并。 */
    private fun mergeSameColumnFragments(sorted: List<OcrLine>): List<OcrLine> {
        val byTop = sorted.sortedWith(compareBy<OcrLine> { it.box.top }.thenByDescending { it.box.centerX })
        val used = BooleanArray(byTop.size)
        val merged = ArrayList<OcrLine>(byTop.size)
        for (i in byTop.indices) {
            if (used[i]) continue
            used[i] = true
            var cur = byTop[i]
            while (true) {
                var bestIdx = -1
                var bestGap = Int.MAX_VALUE
                for (j in byTop.indices) {
                    if (used[j]) continue
                    val cand = byTop[j]
                    val minW = min(cur.box.width, cand.box.width).toFloat().coerceAtLeast(1f)
                    val maxW = max(cur.box.width, cand.box.width).toFloat().coerceAtLeast(1f)
                    if (maxW / minW > 1.45f) continue
                    val xOverlap = min(cur.box.right, cand.box.right) - max(cur.box.left, cand.box.left)
                    if (xOverlap < minW * 0.5f && abs(cur.box.centerX - cand.box.centerX) > minW * 0.35f) continue
                    val gap = cand.box.top - cur.box.bottom
                    if (gap in (-minW.roundToInt() / 2)..(maxW * 0.9f).roundToInt() && gap < bestGap) {
                        bestGap = gap
                        bestIdx = j
                    }
                }
                if (bestIdx < 0) break
                used[bestIdx] = true
                val next = byTop[bestIdx]
                val sb = StringBuilder(cur.text.trim())
                appendWrapped(sb, next.text.trim())
                cur = OcrLine(
                    box = cur.box.union(next.box),
                    text = sb.toString(),
                    score = min(cur.score, next.score),
                    isVertical = true,
                )
            }
            merged += cur
        }
        return merged.sortedWith(compareByDescending<OcrLine> { it.box.centerX }.thenBy { it.box.top })
    }

    private fun findBestVerticalBubbleFor(
        col: OcrLine,
        bubbles: List<MutableList<OcrLine>>,
    ): MutableList<OcrLine>? {
        var best: MutableList<OcrLine>? = null
        var bestGap = Float.MAX_VALUE
        for (bubble in bubbles) {
            // 取最左侧（上一个）竖列比较水平距离
            val prevBox = bubble.last().box
            val curBox = col.box
            val minW = min(prevBox.width, curBox.width).toFloat().coerceAtLeast(1f)
            val maxW = max(prevBox.width, curBox.width).toFloat().coerceAtLeast(1f)
            if (maxW / minW > 1.6f) continue

            // 从右到左排布：prevBox 在右，curBox 在左
            val hGap = (prevBox.left - curBox.right).toFloat()
            if (hGap < -minW * 0.35f || hGap > maxW * 1.15f) continue

            val yOverlap = min(prevBox.bottom, curBox.bottom) - max(prevBox.top, curBox.top)
            val minH = min(prevBox.height, curBox.height).toFloat().coerceAtLeast(1f)
            val topAligned = abs(curBox.top - prevBox.top) <= maxW * 1.8f
            val sameBubble = yOverlap >= minH * 0.30f || (yOverlap > 0 && topAligned)
            if (!sameBubble) continue

            if (hGap < bestGap) {
                bestGap = hGap
                best = bubble
            }
        }
        return best
    }

    private fun mergeSameRowFragments(sorted: List<OcrLine>): List<OcrLine> {
        val used = BooleanArray(sorted.size)
        val merged = ArrayList<OcrLine>(sorted.size)
        for (i in sorted.indices) {
            if (used[i]) continue
            used[i] = true
            var cur = sorted[i]
            while (true) {
                var bestIdx = -1
                var bestGap = Int.MAX_VALUE
                for (j in sorted.indices) {
                    if (used[j]) continue
                    val cand = sorted[j]
                    if (!isSameVisualRow(cur.box, cand.box)) continue
                    val gap = cand.box.left - cur.box.right
                    val maxH = max(cur.box.height, cand.box.height)
                    // 仅合并紧邻碎片（间距不超过 1.1 倍行高），避免把双栏/并排按钮错误合并
                    if (gap in (-maxH / 2)..(maxH * 1.1f).roundToInt() && gap < bestGap) {
                        bestGap = gap
                        bestIdx = j
                    }
                }
                if (bestIdx < 0) break
                used[bestIdx] = true
                val next = sorted[bestIdx]
                val joined = joinHorizontal(cur.text, next.text)
                cur = OcrLine(
                    box = cur.box.union(next.box),
                    text = joined,
                    score = min(cur.score, next.score),
                )
            }
            merged += cur
        }
        return merged.sortedWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })
    }

    private fun isSameVisualRow(a: OcrRect, b: OcrRect): Boolean {
        val minH = min(a.height, b.height).toFloat().coerceAtLeast(1f)
        val maxH = max(a.height, b.height).toFloat().coerceAtLeast(1f)
        if (maxH / minH > 1.45f) return false
        val yOverlap = min(a.bottom, b.bottom) - max(a.top, b.top)
        return yOverlap >= minH * 0.5f || abs(a.centerY - b.centerY) <= minH * 0.35f
    }

    private fun findBestBlockFor(
        line: OcrLine,
        blocks: List<MutableList<OcrLine>>,
    ): MutableList<OcrLine>? {
        var best: MutableList<OcrLine>? = null
        var bestGap = Float.MAX_VALUE
        for (block in blocks) {
            val last = block.last()
            val prevBox = last.box
            val curBox = line.box
            val minH = min(prevBox.height, curBox.height).toFloat().coerceAtLeast(1f)
            val maxH = max(prevBox.height, curBox.height).toFloat().coerceAtLeast(1f)
            if (maxH / minH > 1.4f) continue

            val vGap = (curBox.top - prevBox.bottom).toFloat()
            if (vGap < -minH * 0.35f || vGap > maxH * 0.85f) continue

            // 必须有足够的水平重合或明确的左对齐/居中对齐（同列段落）
            val hOverlap = min(prevBox.right, curBox.right) - max(prevBox.left, curBox.left)
            val minW = min(prevBox.width, curBox.width).toFloat().coerceAtLeast(1f)
            val leftAligned = abs(curBox.left - prevBox.left) <= maxH * 1.5f
            val centerAligned = abs(curBox.centerX - prevBox.centerX) <= maxH * 1.5f
            val sameColumn = hOverlap >= minW * 0.35f ||
                (hOverlap > 0 && (leftAligned || centerAligned))
            if (!sameColumn) continue

            if (vGap < bestGap) {
                bestGap = vGap
                best = block
            }
        }
        return best
    }

    private fun joinHorizontal(leftText: String, rightText: String): String {
        val a = leftText.trimEnd()
        val b = rightText.trimStart()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        val lastCp = Character.codePointBefore(a, a.length)
        val firstCp = Character.codePointAt(b, 0)
        return if (isCjkOrKana(lastCp) && isCjkOrKana(firstCp)) "$a$b" else "$a $b"
    }

    private fun appendWrapped(sb: StringBuilder, nextLine: String) {
        if (nextLine.isEmpty()) return
        if (sb.isEmpty()) {
            sb.append(nextLine)
            return
        }
        val lastCp = Character.codePointBefore(sb, sb.length)
        val firstCp = Character.codePointAt(nextLine, 0)
        if (isCjkOrKana(lastCp) || isCjkOrKana(firstCp)) {
            sb.append(nextLine)
        } else {
            sb.append(' ').append(nextLine)
        }
    }

    private fun isCjkOrKana(cp: Int): Boolean =
        cp in 0x4E00..0x9FFF ||
            cp in 0x3400..0x4DBF ||
            cp in 0x3040..0x30FF ||
            cp in 0xFF66..0xFF9F ||
            cp in 0x3000..0x303F ||
            cp in 0xFF00..0xFFEF
}

/** 浮点屏幕坐标矩形（纯 JVM，供译文排布去重与单元测试使用）。 */
data class OcrSlotRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val area: Float get() = width * height
}

/**
 * 译文排版槽位解算器：
 * 1. 对窄竖排气泡优先向“无邻居的空白一侧”适度拓宽（避免盲目居中撑进相邻气泡）；
 * 2. 对对角相邻或重叠的段落外框，按最小穿透轴对称压缩退让并留出安全间距，防止彼此覆盖。
 */
object OcrSlotLayout {

    data class SlotInput(
        val base: OcrSlotRect,
        val isVertical: Boolean,
    )

    fun resolveSlots(
        inputs: List<SlotInput>,
        bounds: OcrSlotRect,
        minVerticalWidth: Float,
        gap: Float,
        minWidthFloor: Float,
        minHeightFloor: Float,
    ): List<OcrSlotRect> {
        val n = inputs.size
        if (n == 0) return emptyList()

        val rects = Array(n) { i ->
            val r = inputs[i].base
            val l = r.left.coerceIn(bounds.left, (bounds.right - 1f).coerceAtLeast(bounds.left))
            val t = r.top.coerceIn(bounds.top, (bounds.bottom - 1f).coerceAtLeast(bounds.top))
            val ri = r.right.coerceIn(l + 1f, bounds.right.coerceAtLeast(l + 1f))
            val b = r.bottom.coerceIn(t + 1f, bounds.bottom.coerceAtLeast(t + 1f))
            OcrSlotRect(l, t, ri, b)
        }

        // 1. 竖排窄气泡向左右空闲侧拓宽
        for (i in 0 until n) {
            if (!inputs[i].isVertical) continue
            val cur = rects[i]
            if (cur.width >= minVerticalWidth) continue

            var leftLimit = bounds.left
            var rightLimit = bounds.right
            for (j in 0 until n) {
                if (i == j) continue
                val other = rects[j]
                val yOverlap = min(cur.bottom + gap, other.bottom) - max(cur.top - gap, other.top)
                if (yOverlap <= 0f) continue
                if (other.centerX < cur.centerX) {
                    leftLimit = max(leftLimit, other.right + gap)
                } else {
                    rightLimit = min(rightLimit, other.left - gap)
                }
            }
            val availLeft = (cur.left - leftLimit).coerceAtLeast(0f)
            val availRight = (rightLimit - cur.right).coerceAtLeast(0f)
            val grant = min(minVerticalWidth - cur.width, availLeft + availRight)
            if (grant > 0f) {
                var expLeft = min(availLeft, grant * 0.5f)
                val expRight = min(availRight, grant - expLeft)
                expLeft += min(availLeft - expLeft, grant - expLeft - expRight)
                rects[i] = OcrSlotRect(
                    left = cur.left - expLeft,
                    top = cur.top,
                    right = cur.right + expRight,
                    bottom = cur.bottom,
                )
            }
        }

        // 2. 迭代消解两两交叉/贴边重叠（保留不低于下限的可读尺寸）
        val minWidths = FloatArray(n) { i ->
            val origW = inputs[i].base.width
            min(rects[i].width, max(minWidthFloor, origW * 0.58f))
        }
        val minHeights = FloatArray(n) { i ->
            val origH = inputs[i].base.height
            min(rects[i].height, max(minHeightFloor, origH * 0.58f))
        }

        repeat(4) {
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    val ri = rects[i]
                    val rj = rects[j]
                    val ix = min(ri.right, rj.right) - max(ri.left, rj.left)
                    val iy = min(ri.bottom, rj.bottom) - max(ri.top, rj.top)
                    if (ix + gap <= 0f || iy + gap <= 0f) continue

                    // 若其中一方几乎完全被另一方包含（极少见嵌套块），跳过以免撕裂外框
                    val smallerArea = min(ri.area, rj.area)
                    val largerArea = max(ri.area, rj.area)
                    val innerW = min(ri.width, rj.width)
                    val innerH = min(ri.height, rj.height)
                    if (smallerArea < largerArea * 0.35f && ix >= innerW * 0.85f && iy >= innerH * 0.85f) {
                        continue
                    }

                    if (ix <= iy) {
                        val lIdx = if (inputs[i].base.centerX < inputs[j].base.centerX ||
                            (inputs[i].base.centerX == inputs[j].base.centerX && i < j)
                        ) {
                            i
                        } else {
                            j
                        }
                        val rIdx = if (lIdx == i) j else i
                        val leftRect = rects[lIdx]
                        val rightRect = rects[rIdx]
                        val needX = (leftRect.right + gap - rightRect.left).coerceAtLeast(0f)
                        if (needX <= 0f) continue
                        val slackL = (leftRect.width - minWidths[lIdx]).coerceAtLeast(0f)
                        val slackR = (rightRect.width - minWidths[rIdx]).coerceAtLeast(0f)
                        val take = min(needX, slackL + slackR)
                        if (take > 0f) {
                            var trimL = min(slackL, take * 0.5f)
                            val trimR = min(slackR, take - trimL)
                            trimL += min(slackL - trimL, take - trimL - trimR)
                            rects[lIdx] = leftRect.copy(right = leftRect.right - trimL)
                            rects[rIdx] = rightRect.copy(left = rightRect.left + trimR)
                        }
                    } else {
                        val tIdx = if (inputs[i].base.centerY < inputs[j].base.centerY ||
                            (inputs[i].base.centerY == inputs[j].base.centerY && i < j)
                        ) {
                            i
                        } else {
                            j
                        }
                        val bIdx = if (tIdx == i) j else i
                        val topRect = rects[tIdx]
                        val bottomRect = rects[bIdx]
                        val needY = (topRect.bottom + gap - bottomRect.top).coerceAtLeast(0f)
                        if (needY <= 0f) continue
                        val slackT = (topRect.height - minHeights[tIdx]).coerceAtLeast(0f)
                        val slackB = (bottomRect.height - minHeights[bIdx]).coerceAtLeast(0f)
                        val take = min(needY, slackT + slackB)
                        if (take > 0f) {
                            var trimT = min(slackT, take * 0.5f)
                            val trimB = min(slackB, take - trimT)
                            trimT += min(slackT - trimT, take - trimT - trimB)
                            rects[tIdx] = topRect.copy(bottom = topRect.bottom - trimT)
                            rects[bIdx] = bottomRect.copy(top = bottomRect.top + trimB)
                        }
                    }
                }
            }
        }
        return rects.toList()
    }
}

/**
 * 识屏云端 OCR 服务商预设：
 * 开源版默认仅提供自定义 OCR 接口；私有注入版可附带内置云端预设。
 */
enum class CloudOcrProvider(
    val id: String,
    val label: String,
    val autoModel: Boolean = false,
) {
    BUILTIN(
        id = EditionConfig.BUILTIN_OCR_ID,
        label = EditionConfig.BUILTIN_OCR_LABEL,
        autoModel = true,
    ),
    CUSTOM(
        id = "custom",
        label = "自定义 OCR 接口",
    ),
    ;

    val isAvailable: Boolean
        get() = this != BUILTIN || EditionConfig.BUILTIN_OCR_ID.isNotEmpty()

    val isBuiltIn: Boolean
        get() = this == BUILTIN && isAvailable

    fun builtInUrl(): String =
        if (isBuiltIn) EditionConfig.revealBuiltInOcrUrl() else ""

    companion object {
        val available: List<CloudOcrProvider>
            get() = entries.filter { it.isAvailable }

        val DEFAULT: CloudOcrProvider
            get() = if (BUILTIN.isAvailable) BUILTIN else CUSTOM

        fun of(id: String?): CloudOcrProvider =
            available.firstOrNull { it.id == id } ?: DEFAULT
    }
}
