// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 滑行轨迹上的一个采样点。 */
data class GlidePoint(
    val x: Float,
    val y: Float,
    val timeMs: Long = 0L,
)

/** 参与滑行解码的一颗实体键。 */
data class GlideKey(
    val code: Char,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
)

/** 轨迹点对某颗键的命中评分；[distance] 按键宽键高归一化，越小越近。 */
data class GlideKeyHit(
    val code: Char,
    val distance: Float,
    val score: Float,
)

/**
 * 轨迹上的一个锚点（起点、终点、转折拐点、停顿点或路过键）。
 *
 * @param x 锚点横坐标
 * @param y 锚点纵坐标
 * @param progress 在整条轨迹弧长上的相对位置（0..1）
 * @param weight 锚点置信度权重（0..1），起止点为 1，拐点/停顿点较高，直线路过键较低
 * @param corner 是否为强锚点（起点、终点、转折拐点或停顿点）
 * @param hits 该锚点周围按距离从近到远排列的候选键
 */
data class GlideAnchor(
    val x: Float,
    val y: Float,
    val progress: Float,
    val weight: Float,
    val corner: Boolean,
    val hits: List<GlideKeyHit>,
) {
    /** 离该锚点最近的主命中键。 */
    val primaryKey: Char? get() = hits.firstOrNull()?.code
}

/** 预处理完成的滑行轨迹特征。 */
data class AnalyzedGlideTrail(
    val points: List<GlidePoint>,
    val resampled: List<GlidePoint>,
    val anchors: List<GlideAnchor>,
    val pathLength: Float,
    val keyWidth: Float,
    val keyHeight: Float,
    val keyCenters: Map<Char, List<GlideKey>>,
) {
    /** 取字符 [code] 离指定坐标最近的一颗实体键中心（兼容分体键盘双 G / 双 V）。 */
    fun closestKey(code: Char, refX: Float, refY: Float): GlideKey? {
        val list = keyCenters[code] ?: return null
        if (list.size == 1) return list[0]
        return list.minByOrNull { hypot(it.centerX - refX, it.centerY - refY) }
    }
}

/**
 * 滑行输入轨迹预处理、拐点提取与几何相似度计算纯函数。
 */
object GlideTrail {

    /** 默认等距重采样点数。 */
    const val DEFAULT_RESAMPLE_COUNT = 24

    /** 每个锚点最多保留几颗候选邻键。 */
    private const val MAX_HITS_PER_ANCHOR = 4

    /** 归一化距离上限（约 1.45 个键距以内的键参与候选）。 */
    private const val MAX_KEY_DISTANCE = 1.45f

    /** 高斯核标准差（按键宽键高归一化）。 */
    private const val GAUSSIAN_SIGMA = 0.58f

    /** 判定为转折拐点的最小方向夹角（弧度，约 40°）。 */
    private const val CORNER_ANGLE_RAD = 0.70f

    /** 强折返拐角（弧度，约 95°）。 */
    private const val SHARP_CORNER_RAD = 1.65f

    /** 判断按键是否可作为滑行输入的起点/路径键（26 键方案含微软双拼 `;` 键）。 */
    fun isGlideKey(spec: KeySpec, nineKey: Boolean = false): Boolean {
        if (spec.action != KeyAction.TEXT || spec.text.length != 1) return false
        val ch = spec.text[0].lowercaseChar()
        return if (nineKey) ch in '2'..'9' else (ch in 'a'..'z' || ch == ';')
    }

    /** 从键盘测量结果中提取 26 键字母键（保留分体键盘双键与微软双拼 `;` 键）。 */
    fun letterKeys(metrics: KeyboardMetrics): List<GlideKey> =
        metrics.keys.mapNotNull { rect ->
            if (rect.spec.action != KeyAction.TEXT || rect.spec.text.length != 1) return@mapNotNull null
            val ch = rect.spec.text[0].lowercaseChar()
            if ((ch !in 'a'..'z' && ch != ';') || rect.width <= 0f || rect.height <= 0f) return@mapNotNull null
            GlideKey(
                code = ch,
                centerX = (rect.left + rect.right) * 0.5f,
                centerY = (rect.top + rect.bottom) * 0.5f,
                width = rect.width,
                height = rect.height,
            )
        }

    /** 从键盘测量结果中提取九键拼音的 2..9 数字键。 */
    fun nineKeys(metrics: KeyboardMetrics): List<GlideKey> =
        metrics.keys.mapNotNull { rect ->
            if (rect.spec.action != KeyAction.TEXT || rect.spec.text.length != 1) return@mapNotNull null
            val ch = rect.spec.text[0]
            if (ch !in '2'..'9' || rect.width <= 0f || rect.height <= 0f) return@mapNotNull null
            GlideKey(
                code = ch,
                centerX = (rect.left + rect.right) * 0.5f,
                centerY = (rect.top + rect.bottom) * 0.5f,
                width = rect.width,
                height = rect.height,
            )
        }

    /**
     * 分析原始触摸轨迹，输出去噪点列、等距重采样点列以及关键锚点序列。
     *
     * 轨迹太短（不足以跨键）或没有有效键位时返回 null。
     */
    fun analyze(
        rawPoints: List<GlidePoint>,
        keys: List<GlideKey>,
        resampleCount: Int = DEFAULT_RESAMPLE_COUNT,
    ): AnalyzedGlideTrail? {
        if (rawPoints.size < 2 || keys.isEmpty()) return null
        val avgWidth = keys.map { it.width }.average().toFloat().coerceAtLeast(1f)
        val avgHeight = keys.map { it.height }.average().toFloat().coerceAtLeast(1f)
        val minStep = min(avgWidth, avgHeight) * 0.08f

        // 1. 滤除间距过小的抖动点，保留首尾
        val filtered = ArrayList<GlidePoint>(rawPoints.size)
        filtered.add(rawPoints.first())
        for (i in 1 until rawPoints.lastIndex) {
            val prev = filtered.last()
            val pt = rawPoints[i]
            if (hypot(pt.x - prev.x, pt.y - prev.y) >= minStep) {
                filtered.add(pt)
            }
        }
        val lastRaw = rawPoints.last()
        if (hypot(lastRaw.x - filtered.last().x, lastRaw.y - filtered.last().y) > 0.5f || filtered.size == 1) {
            filtered.add(lastRaw)
        } else {
            filtered[filtered.lastIndex] = lastRaw
        }
        if (filtered.size < 2) return null

        // 2. 累计弧长，过短轨迹不视为滑行
        val cumulative = FloatArray(filtered.size)
        for (i in 1 until filtered.size) {
            val dx = filtered[i].x - filtered[i - 1].x
            val dy = filtered[i].y - filtered[i - 1].y
            cumulative[i] = cumulative[i - 1] + hypot(dx, dy)
        }
        val totalLength = cumulative.last()
        if (totalLength < min(avgWidth, avgHeight) * 0.55f) return null

        // 3. 等距重采样，确保点密度均匀，方便拐角检测与折线对比
        val stepDense = min(avgWidth, avgHeight) * 0.22f
        val denseCount = (totalLength / stepDense).toInt().coerceIn(8, 96)
        val dense = resampleByArcLength(filtered, cumulative, denseCount)
        val resampled = resampleByArcLength(filtered, cumulative, resampleCount.coerceAtLeast(8))

        // 4. 检测每个加密采样点处的局部转折角与速度停顿
        val cornerWeights = detectCornerWeights(dense, avgWidth, avgHeight)
        val dwellWeights = detectDwellWeights(dense)

        // 5. 生成原始锚点并合并连续命中同一主按键的采样段
        val rawAnchors = ArrayList<GlideAnchor>(dense.size)
        for (i in dense.indices) {
            val pt = dense[i]
            val hits = findKeyHits(pt.x, pt.y, keys)
            if (hits.isEmpty()) continue
            val isEndpoint = i == 0 || i == dense.lastIndex
            val cWeight = cornerWeights[i]
            val dWeight = dwellWeights[i]
            val isCorner = isEndpoint || cWeight >= 0.72f || dWeight >= 0.72f
            val weight = when {
                isEndpoint -> 1.0f
                isCorner -> max(cWeight, dWeight).coerceIn(0.75f, 0.98f)
                else -> (hits.first().score * 0.45f).coerceIn(0.22f, 0.45f)
            }
            val progress = if (dense.size > 1) i.toFloat() / (dense.size - 1).toFloat() else 0f
            rawAnchors.add(
                GlideAnchor(
                    x = pt.x,
                    y = pt.y,
                    progress = progress,
                    weight = weight,
                    corner = isCorner,
                    hits = hits,
                ),
            )
        }
        if (rawAnchors.isEmpty()) return null

        val mergedAnchors = mergeConsecutiveAnchors(rawAnchors)
        if (mergedAnchors.isEmpty()) return null

        val keyCenters = keys.groupBy { it.code }
        return AnalyzedGlideTrail(
            points = filtered,
            resampled = resampled,
            anchors = mergedAnchors,
            pathLength = totalLength,
            keyWidth = avgWidth,
            keyHeight = avgHeight,
            keyCenters = keyCenters,
        )
    }

    /**
     * 计算轨迹与候选键中心序列的几何误差（越小越相似）。
     *
     * 同时融合绝对位置误差（Location Channel）与归一化形状误差（Shape Channel）。
     */
    fun polylineError(
        trail: AnalyzedGlideTrail,
        idealCenters: List<Pair<Float, Float>>,
    ): Float {
        if (idealCenters.isEmpty() || trail.resampled.isEmpty()) return 100f
        val n = trail.resampled.size
        val idealResampled = resamplePairs(idealCenters, n)

        var locationSum = 0f
        val invW = 1f / trail.keyWidth.coerceAtLeast(1f)
        val invH = 1f / trail.keyHeight.coerceAtLeast(1f)
        for (i in 0 until n) {
            val tp = trail.resampled[i]
            val ip = idealResampled[i]
            val dx = (tp.x - ip.first) * invW
            val dy = (tp.y - ip.second) * invH
            locationSum += hypot(dx, dy)
        }
        val locationError = locationSum / n

        val shapeError = normalizedShapeError(trail.resampled, idealResampled, trail.keyWidth)
        return locationError * 0.68f + shapeError * 0.32f
    }

    /** 评估轨迹点 (x, y) 周围最近的候选键及高斯得分。 */
    fun findKeyHits(
        x: Float,
        y: Float,
        keys: List<GlideKey>,
        maxHits: Int = MAX_HITS_PER_ANCHOR,
    ): List<GlideKeyHit> {
        val bestByCode = HashMap<Char, GlideKeyHit>(8)
        val invTwoSigmaSq = 1f / (2f * GAUSSIAN_SIGMA * GAUSSIAN_SIGMA)
        for (key in keys) {
            val dx = (x - key.centerX) / key.width.coerceAtLeast(1f)
            val dy = (y - key.centerY) / key.height.coerceAtLeast(1f)
            val dist = hypot(dx, dy)
            if (dist > MAX_KEY_DISTANCE) continue
            val prev = bestByCode[key.code]
            if (prev == null || dist < prev.distance) {
                val score = exp(-dist * dist * invTwoSigmaSq)
                bestByCode[key.code] = GlideKeyHit(key.code, dist, score)
            }
        }
        if (bestByCode.isEmpty()) {
            // 落在键缝边缘稍远处时，兜底取离手指最近的一颗键
            val nearest = keys.minByOrNull { key ->
                val dx = (x - key.centerX) / key.width.coerceAtLeast(1f)
                val dy = (y - key.centerY) / key.height.coerceAtLeast(1f)
                hypot(dx, dy)
            } ?: return emptyList()
            val dx = (x - nearest.centerX) / nearest.width.coerceAtLeast(1f)
            val dy = (y - nearest.centerY) / nearest.height.coerceAtLeast(1f)
            val dist = hypot(dx, dy)
            val score = exp(-dist * dist * invTwoSigmaSq)
            return listOf(GlideKeyHit(nearest.code, dist, score))
        }
        return bestByCode.values
            .sortedBy { it.distance }
            .take(maxHits)
    }

    /** 按累计弧长将点列等距重采样为 [count] 个点。 */
    private fun resampleByArcLength(
        points: List<GlidePoint>,
        cumulative: FloatArray,
        count: Int,
    ): List<GlidePoint> {
        if (count <= 1 || points.size < 2) return listOf(points.first())
        val total = cumulative.last()
        if (total <= 1e-4f) return List(count) { points.first() }
        val result = ArrayList<GlidePoint>(count)
        result.add(points.first())
        var segIndex = 0
        for (k in 1 until count - 1) {
            val targetDist = total * k / (count - 1)
            while (segIndex + 1 < cumulative.lastIndex && cumulative[segIndex + 1] < targetDist) {
                segIndex++
            }
            val startDist = cumulative[segIndex]
            val endDist = cumulative[segIndex + 1]
            val span = (endDist - startDist).coerceAtLeast(1e-5f)
            val t = ((targetDist - startDist) / span).coerceIn(0f, 1f)
            val a = points[segIndex]
            val b = points[segIndex + 1]
            val time = if (a.timeMs > 0L && b.timeMs >= a.timeMs) {
                a.timeMs + ((b.timeMs - a.timeMs) * t).toLong()
            } else {
                0L
            }
            result.add(
                GlidePoint(
                    x = a.x + (b.x - a.x) * t,
                    y = a.y + (b.y - a.y) * t,
                    timeMs = time,
                ),
            )
        }
        result.add(points.last())
        return result
    }

    /** 检测每个重采样点处的方向转角，返回 0..1 的拐点置信度。 */
    private fun detectCornerWeights(
        dense: List<GlidePoint>,
        keyWidth: Float,
        keyHeight: Float,
    ): FloatArray {
        val n = dense.size
        val weights = FloatArray(n)
        if (n < 3) return weights
        val rawAngles = FloatArray(n)
        val minArm = min(keyWidth, keyHeight) * 0.52f
        for (i in 1 until n - 1) {
            var prevIdx = i - 1
            while (prevIdx > 0 && hypot(dense[i].x - dense[prevIdx].x, dense[i].y - dense[prevIdx].y) < minArm) {
                prevIdx--
            }
            var nextIdx = i + 1
            while (nextIdx < n - 1 && hypot(dense[nextIdx].x - dense[i].x, dense[nextIdx].y - dense[i].y) < minArm) {
                nextIdx++
            }
            val v1x = dense[i].x - dense[prevIdx].x
            val v1y = dense[i].y - dense[prevIdx].y
            val v2x = dense[nextIdx].x - dense[i].x
            val v2y = dense[nextIdx].y - dense[i].y
            val len1 = hypot(v1x, v1y)
            val len2 = hypot(v2x, v2y)
            if (len1 < 1e-3f || len2 < 1e-3f) continue
            val cosTheta = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1f, 1f)
            rawAngles[i] = acos(cosTheta)
        }
        // 非极大值抑制：只保留局部转角峰值点作为拐点
        for (i in 1 until n - 1) {
            val angle = rawAngles[i]
            if (angle < CORNER_ANGLE_RAD) continue
            if (angle >= rawAngles[i - 1] && angle >= rawAngles[i + 1]) {
                val norm = ((angle - CORNER_ANGLE_RAD) / (SHARP_CORNER_RAD - CORNER_ANGLE_RAD)).coerceIn(0f, 1f)
                weights[i] = 0.78f + 0.20f * norm
            }
        }
        return weights
    }

    /** 检测手指在某处明显减速停顿的局部极值点。 */
    private fun detectDwellWeights(dense: List<GlidePoint>): FloatArray {
        val n = dense.size
        val weights = FloatArray(n)
        if (n < 5) return weights
        val totalTime = dense.last().timeMs - dense.first().timeMs
        if (totalTime <= 40L) return weights
        val dt = LongArray(n)
        for (i in 1 until n - 1) {
            dt[i] = (dense[i + 1].timeMs - dense[i - 1].timeMs).coerceAtLeast(0L)
        }
        val avgDt = dt.slice(1 until n - 1).average()
        if (avgDt <= 1.0) return weights
        for (i in 2 until n - 2) {
            val cur = dt[i].toDouble()
            if (cur >= avgDt * 1.85 && cur >= dt[i - 1] && cur >= dt[i + 1]) {
                weights[i] = 0.78f
            }
        }
        return weights
    }

    /**
     * 合并连续落在同一颗主按键上的采样锚点。
     *
     * 起点和终点固定保留在两端；中间段合并时保留是否经过拐点、最大权重以及离该键中心最近的位置。
     */
    private fun mergeConsecutiveAnchors(raw: List<GlideAnchor>): List<GlideAnchor> {
        if (raw.size <= 1) return raw
        val merged = ArrayList<GlideAnchor>(raw.size)
        var index = 0
        while (index < raw.size) {
            val first = raw[index]
            val key = first.primaryKey
            var end = index + 1
            while (end < raw.size && raw[end].primaryKey == key) {
                end++
            }
            val group = raw.subList(index, end)
            val touchesStart = index == 0
            val touchesEnd = end == raw.size
            if (touchesStart && touchesEnd && group.size >= 2) {
                // 整条轨迹首尾都在同一个键上但中间没滑出别的键：保留首尾两个锚点
                merged.add(group.first().copy(weight = 1.0f, corner = true))
                merged.add(group.last().copy(weight = 1.0f, corner = true))
            } else {
                val chosen = when {
                    touchesStart -> group.first()
                    touchesEnd -> group.last()
                    else -> group.maxByOrNull { anchor ->
                        (if (anchor.corner) 10f else 0f) + anchor.weight + (anchor.hits.firstOrNull()?.score ?: 0f)
                    }!!
                }
                val isCorner = touchesStart || touchesEnd || group.any { it.corner }
                val maxWeight = if (touchesStart || touchesEnd) 1.0f else group.maxOf { it.weight }
                merged.add(chosen.copy(weight = maxWeight, corner = isCorner))
            }
            index = end
        }
        return merged
    }

    /** 把理想折线坐标点列按弧长等距重采样为 [count] 个点。 */
    private fun resamplePairs(
        points: List<Pair<Float, Float>>,
        count: Int,
    ): List<Pair<Float, Float>> {
        if (points.isEmpty()) return emptyList()
        if (points.size == 1 || count <= 1) return List(count) { points.first() }
        val cumulative = FloatArray(points.size)
        for (i in 1 until points.size) {
            val dx = points[i].first - points[i - 1].first
            val dy = points[i].second - points[i - 1].second
            cumulative[i] = cumulative[i - 1] + hypot(dx, dy)
        }
        val total = cumulative.last()
        if (total <= 1e-4f) return List(count) { points.first() }
        val result = ArrayList<Pair<Float, Float>>(count)
        result.add(points.first())
        var segIndex = 0
        for (k in 1 until count - 1) {
            val targetDist = total * k / (count - 1)
            while (segIndex + 1 < cumulative.lastIndex && cumulative[segIndex + 1] < targetDist) {
                segIndex++
            }
            val startDist = cumulative[segIndex]
            val endDist = cumulative[segIndex + 1]
            val span = (endDist - startDist).coerceAtLeast(1e-5f)
            val t = ((targetDist - startDist) / span).coerceIn(0f, 1f)
            val a = points[segIndex]
            val b = points[segIndex + 1]
            result.add((a.first + (b.first - a.first) * t) to (a.second + (b.second - a.second) * t))
        }
        result.add(points.last())
        return result
    }

    /**
     * 形状通道误差：将实测轨迹与理想折线各自中心化并按最大跨度等比例缩放后，求平均点距。
     */
    private fun normalizedShapeError(
        actual: List<GlidePoint>,
        ideal: List<Pair<Float, Float>>,
        keyWidth: Float,
    ): Float {
        val n = min(actual.size, ideal.size)
        if (n <= 0) return 0f
        var axMean = 0f
        var ayMean = 0f
        var ixMean = 0f
        var iyMean = 0f
        for (i in 0 until n) {
            axMean += actual[i].x
            ayMean += actual[i].y
            ixMean += ideal[i].first
            iyMean += ideal[i].second
        }
        axMean /= n
        ayMean /= n
        ixMean /= n
        iyMean /= n

        val minScale = keyWidth.coerceAtLeast(1f)
        var aSpan = minScale
        var iSpan = minScale
        for (i in 0 until n) {
            aSpan = max(aSpan, hypot(actual[i].x - axMean, actual[i].y - ayMean))
            iSpan = max(iSpan, hypot(ideal[i].first - ixMean, ideal[i].second - iyMean))
        }
        var sum = 0f
        for (i in 0 until n) {
            val ax = (actual[i].x - axMean) / aSpan
            val ay = (actual[i].y - ayMean) / aSpan
            val ix = (ideal[i].first - ixMean) / iSpan
            val iy = (ideal[i].second - iyMean) / iSpan
            sum += hypot(ax - ix, ay - iy)
        }
        return sum / n
    }
}
