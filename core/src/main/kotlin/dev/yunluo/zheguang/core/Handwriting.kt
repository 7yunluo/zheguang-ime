// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.min

/** 笔迹上的一个采样点，坐标是手写区的局部像素。 */
data class InkPoint(
    val x: Float,
    val y: Float,
    /** 墙钟毫秒，只用来算笔画之间的停顿。 */
    val timeMs: Long,
    /** 压感，手指恒为 1。 */
    val pressure: Float = 1f,
)

/** 一笔：落笔到抬笔之间的采样点，至少一个点（单点也算一笔）。 */
data class InkStroke(val points: List<InkPoint>) {

    val isEmpty: Boolean get() = points.isEmpty()

    val startTimeMs: Long get() = points.firstOrNull()?.timeMs ?: 0L

    val endTimeMs: Long get() = points.lastOrNull()?.timeMs ?: 0L
}

/** 一段笔迹的外接矩形。 */
data class InkBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** 手写识别引擎模式。 */
enum class HandwritingEngineMode(
    val code: String,
    val label: String,
    val summary: String,
) {
    FUSION(
        code = "fusion",
        label = "双模融合（推荐）",
        summary = "融合 OchwPro 轨迹与 PP-OCRv5 图像识别，兼顾连笔、倒插笔、生僻字与多字连写",
    ),
    PPOCRV5(
        code = "ppocrv5",
        label = "PP-OCRv5 图像识别",
        summary = "内置 1.5 万字图像模型，完全无视笔顺与倒插笔，原生支持一行多字连写",
    ),
    OCHWPRO(
        code = "ochwpro",
        label = "OchwPro 轨迹识别",
        summary = "内置轻量笔迹序列模型，极速省电，配合生僻字模板与空间笔顺重排",
    ),
    ;

    companion object {
        val DEFAULT = FUSION

        fun of(code: String?): HandwritingEngineMode =
            entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

/** 渲染给图像手写模型（PP-OCRv5）的 NCHW 张量：`[1, 3, height, width]`，取值 `[-1, 1]`。 */
data class HandwritingImage(
    val width: Int,
    val height: Int,
    val tensor: FloatArray,
)

/**
 * 笔迹的处理：重采样、归一化成模型输入、按停顿分组。
 *
 * 重采样与归一化的口径必须和识别模型一致，改动会影响识别率。
 */
object HandwritingInk {

    /** 每笔默认取的点数。 */
    const val SAMPLE_PER_STROKE = 8

    /** 连笔时单笔允许多取到的点数上限。 */
    const val MAX_POINTS_CURSIVE = 40

    /** 超过这么多拐点的笔按连笔处理，多取点。 */
    const val CURSIVE_CORNERS = 5

    /** 模型输入的固定步数与每步特征数（归一化 x、归一化 y、dx、dy、落笔标志）。 */
    const val FIXED_LEN = 200
    const val FEATURE_DIM = 5

    /** 连笔每多这么多个拐点多给一轮采样点。 */
    private const val CORNERS_PER_SAMPLES = 4

    /** 拐点容差按整段笔迹最长边的这个比例算。 */
    private const val CORNER_TOLERANCE = 0.05f

    /** 一条笔迹最多保留的笔数，防止长时间连写把笔画表撑爆。 */
    const val MAX_STROKES = 64

    /** 图像手写模型的固定输入高度、上下留白、左右留白与笔画半径。 */
    const val IMAGE_HEIGHT = 48
    const val IMAGE_PAD = 6
    const val IMAGE_SIDE_PAD = 16
    const val IMAGE_MIN_WIDTH = 64
    const val IMAGE_MAX_WIDTH = 640
    const val IMAGE_STROKE_RADIUS = 1.15f

    /** 全部笔迹的外接矩形。 */
    fun boundsOf(strokes: List<InkStroke>): InkBounds? {
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        var found = false
        for (stroke in strokes) {
            for (point in stroke.points) {
                found = true
                left = min(left, point.x)
                top = min(top, point.y)
                right = max(right, point.x)
                bottom = max(bottom, point.y)
            }
        }
        return if (found) InkBounds(left, top, right, bottom) else null
    }

    /** 按外侧矩形把整段笔迹归一化，宽高各自拉满到 [0,1]（与模型训练口径一致）。 */
    fun normalizePoint(point: InkPoint, bounds: InkBounds): Pair<Float, Float> {
        val dx = bounds.width.coerceAtLeast(1f)
        val dy = bounds.height.coerceAtLeast(1f)
        val nx = (point.x - bounds.left) / dx
        val ny = (point.y - bounds.top) / dy
        return nx to ny
    }

    /** 每笔按下标均匀取点（与训练数据的采样顺序一致）；点数不够的原样保留。 */
    fun resample(stroke: InkStroke, target: Int): List<InkPoint> {
        val points = stroke.points
        if (points.size <= target || target < 2) return points
        val step = (points.size - 1).toFloat() / (target - 1)
        return (0 until target).map { index ->
            points[(index * step).roundToInt().coerceIn(0, points.lastIndex)]
        }
    }

    /** Douglas-Peucker 保留的点数（含两端），偏离首尾连线超过 [eps] 的点算拐点。 */
    fun cornerCount(stroke: InkStroke, eps: Float): Int {
        val points = stroke.points
        if (points.size < 3) return points.size
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.lastIndex)
        while (stack.isNotEmpty()) {
            val (from, to) = stack.removeLast()
            if (to - from < 2) continue
            val ax = points[from].x
            val ay = points[from].y
            val vx = points[to].x - ax
            val vy = points[to].y - ay
            val length = kotlin.math.hypot(vx, vy).takeIf { it > 0f } ?: 1f
            var farthest = -1f
            var at = -1
            for (index in from + 1 until to) {
                val distance = kotlin.math.abs(
                    vx * (points[index].y - ay) - vy * (points[index].x - ax),
                ) / length
                if (distance > farthest) {
                    farthest = distance
                    at = index
                }
            }
            if (farthest > eps) {
                keep[at] = true
                stack.addLast(from to at)
                stack.addLast(at to to)
            }
        }
        return keep.count { it }
    }

    /** 每笔取多少点：拐点多（连笔）就多取，最多 [MAX_POINTS_CURSIVE]，否则 [SAMPLE_PER_STROKE]。 */
    fun sampleTargetFor(stroke: InkStroke, inkSize: Float): Int {
        val corners = cornerCount(stroke, CORNER_TOLERANCE * inkSize.coerceAtLeast(1f))
        if (corners <= CURSIVE_CORNERS) return SAMPLE_PER_STROKE
        val groups = (corners - 1 + CORNERS_PER_SAMPLES - 1) / CORNERS_PER_SAMPLES
        return min(MAX_POINTS_CURSIVE, SAMPLE_PER_STROKE * groups)
    }

    /** 整段笔迹重采样；总点数超过模型固定步数时退回每笔 [SAMPLE_PER_STROKE] 点。 */
    fun simplify(strokes: List<InkStroke>): List<List<InkPoint>> {
        val usable = strokes.filter { !it.isEmpty }
        val bounds = boundsOf(usable)
        val size = maxOf(bounds?.width ?: 0f, bounds?.height ?: 0f)
        val detailed = usable.map { resample(it, sampleTargetFor(it, size)) }
        if (detailed.sumOf { it.size } <= FIXED_LEN) return detailed
        return usable.map { resample(it, SAMPLE_PER_STROKE) }
    }

    /**
     * 把笔迹摊平成模型输入：固定 [FIXED_LEN] 步 × [FEATURE_DIM] 特征。
     *
     * 每步是「归一化 x、归一化 y、dx、dy、落笔标志」，每笔最后一点的落笔标志为 0，
     * dx/dy 跨笔连续（不按笔归零），不足的步数补 0。
     */
    fun features(strokes: List<InkStroke>): FloatArray {
        val buffer = FloatArray(FIXED_LEN * FEATURE_DIM)
        val bounds = boundsOf(strokes) ?: return buffer
        val simplified = simplify(strokes)
        var step = 0
        var previousX = 0f
        var previousY = 0f
        for (points in simplified) {
            for ((pointIndex, point) in points.withIndex()) {
                if (step >= FIXED_LEN) return buffer
                val (nx, ny) = normalizePoint(point, bounds)
                val offset = step * FEATURE_DIM
                buffer[offset] = nx
                buffer[offset + 1] = ny
                val isFirstPoint = step == 0
                buffer[offset + 2] = if (isFirstPoint) 0f else nx - previousX
                buffer[offset + 3] = if (isFirstPoint) 0f else ny - previousY
                buffer[offset + 4] = if (pointIndex == points.size - 1) 0f else 1f
                previousX = nx
                previousY = ny
                step++
            }
        }
        return buffer
    }

    /** 有效步数，配合 [features] 生成 mask。 */
    fun validSteps(strokes: List<InkStroke>): Int =
        simplify(strokes).sumOf { it.size }.coerceAtMost(FIXED_LEN)

    /** 模型输入的有效长度掩码，1 表示这一步有笔迹。 */
    fun mask(strokes: List<InkStroke>): ByteArray {
        val valid = validSteps(strokes)
        return ByteArray(FIXED_LEN) { index -> if (index < valid) 1 else 0 }
    }

    /**
     * 按停顿把笔迹分组：相邻两笔的间隔不小于 [pauseMs] 就另起一组。
     *
     * 单字识别只用最后一组，多字连写按组切段。
     */
    fun groupByPause(strokes: List<InkStroke>, pauseMs: Long): List<List<InkStroke>> {
        if (strokes.isEmpty()) return emptyList()
        val threshold = pauseMs.coerceAtLeast(0L)
        val groups = ArrayList<List<InkStroke>>()
        var current = ArrayList<InkStroke>()
        var previousEnd = Long.MIN_VALUE
        for (stroke in strokes) {
            val gap = if (previousEnd == Long.MIN_VALUE) 0L else stroke.startTimeMs - previousEnd
            if (current.isNotEmpty() && gap >= threshold) {
                groups += current
                current = ArrayList()
            }
            current += stroke
            previousEnd = stroke.endTimeMs
        }
        if (current.isNotEmpty()) groups += current
        return groups
    }

    /** 笔迹是不是空的一笔都没有。 */
    fun isEmpty(strokes: List<InkStroke>): Boolean = strokes.all { it.isEmpty }

    /**
     * 把笔迹抗锯齿光栅化成图像模型（PP-OCRv5）吃的 `[3, height, width]` 浮点张量。
     *
     * 只看落成图像的字形，完全不受笔画先后与单笔方向影响；多字横写时宽度自适应拉长。
     */
    fun renderImage(
        strokes: List<InkStroke>,
        height: Int = IMAGE_HEIGHT,
        pad: Int = IMAGE_PAD,
        radius: Float = IMAGE_STROKE_RADIUS,
    ): HandwritingImage? {
        val usable = strokes.filter { !it.isEmpty }
        val bounds = boundsOf(usable) ?: return null
        val w = bounds.width.coerceAtLeast(1f)
        val h = bounds.height.coerceAtLeast(1f)
        val usableH = (height - 2 * pad).coerceAtLeast(1).toFloat()
        val rawScale = if (w / h < 1.3f) usableH / max(h, w) else usableH / h
        val outW = ( (w * rawScale).roundToInt() + 2 * IMAGE_SIDE_PAD )
            .coerceIn(IMAGE_MIN_WIDTH, IMAGE_MAX_WIDTH)
        val maxUsableW = (outW - 2 * IMAGE_SIDE_PAD).coerceAtLeast(1).toFloat()
        val scale = min(rawScale, maxUsableW / w)
        val ox = (outW - w * scale) * 0.5f
        val oy = (height - h * scale) * 0.5f
        val planeSize = height * outW
        val ink = FloatArray(planeSize)
        val reach = radius + 1.5f
        for (stroke in usable) {
            val pts = stroke.points
            if (pts.size == 1) {
                val ax = (pts[0].x - bounds.left) * scale + ox
                val ay = (pts[0].y - bounds.top) * scale + oy
                rasterizeSegment(ink, outW, height, ax, ay, ax, ay, radius, reach)
                continue
            }
            for (i in 0 until pts.size - 1) {
                val ax = (pts[i].x - bounds.left) * scale + ox
                val ay = (pts[i].y - bounds.top) * scale + oy
                val bx = (pts[i + 1].x - bounds.left) * scale + ox
                val by = (pts[i + 1].y - bounds.top) * scale + oy
                rasterizeSegment(ink, outW, height, ax, ay, bx, by, radius, reach)
            }
        }
        val tensor = FloatArray(3 * planeSize)
        for (i in 0 until planeSize) {
            val v = 1f - 2f * ink[i]
            tensor[i] = v
            tensor[planeSize + i] = v
            tensor[2 * planeSize + i] = v
        }
        return HandwritingImage(width = outW, height = height, tensor = tensor)
    }

    private fun rasterizeSegment(
        ink: FloatArray,
        width: Int,
        height: Int,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        radius: Float,
        reach: Float,
    ) {
        val xMin = max(0, (min(ax, bx) - reach).toInt())
        val xMax = min(width - 1, (max(ax, bx) + reach).toInt())
        val yMin = max(0, (min(ay, by) - reach).toInt())
        val yMax = min(height - 1, (max(ay, by) + reach).toInt())
        val vx = bx - ax
        val vy = by - ay
        val l2 = vx * vx + vy * vy
        for (py in yMin..yMax) {
            val cy = py + 0.5f
            val rowOffset = py * width
            for (px in xMin..xMax) {
                val cx = px + 0.5f
                val dist = if (l2 <= 1e-6f) {
                    kotlin.math.hypot(cx - ax, cy - ay)
                } else {
                    val t = (((cx - ax) * vx + (cy - ay) * vy) / l2).coerceIn(0f, 1f)
                    kotlin.math.hypot(cx - (ax + t * vx), cy - (ay + t * vy))
                }
                val alpha = (radius + 0.5f - dist).coerceIn(0f, 1f)
                if (alpha > ink[rowOffset + px]) {
                    ink[rowOffset + px] = alpha
                }
            }
        }
    }
}

/**
 * 键盘手写的起笔阈值判定。
 *
 * 在按键上滑动开始手写时，必须「至少滑出两个键」才开始生成墨迹，防止日常打字与擦过邻键误触。
 */
object HandwritingTouch {

    /** 滑进第三个键（已滑出两个键）时要求的最低距离占双键阈值的比例（约 1.5 个键宽，防三键交界角点微抖）。 */
    const val MIN_THREE_KEY_DISTANCE_RATIO = 0.75f

    /**
     * 判断采样点序列 [points] 是否已经达到起笔阈值。
     *
     * - [keyAt] 为空（如独立手写键盘）时，只看离落指点的最远距离是否超过 [slopPx]；
     * - [keyAt] 非空（键盘手写，[slopPx] 为两个标准键宽）时：
     *   1. 若轨迹依次经过了至少 3 个不同的键（即滑出了落指键与第二个键、进入了第三个键），
     *      且最远距离不小于 `slopPx * MIN_THREE_KEY_DISTANCE_RATIO`，立即起笔；
     *   2. 在超宽单键（如空格、九键格）或滑出边界时，最远距离达到 [slopPx]（两个键宽）即起笔。
     */
    fun crossedStartThreshold(
        points: List<InkPoint>,
        slopPx: Float,
        keyAt: ((x: Float, y: Float) -> Any?)? = null,
    ): Boolean {
        val first = points.firstOrNull() ?: return false
        var maxDist = 0f
        for (point in points) {
            val d = kotlin.math.hypot(point.x - first.x, point.y - first.y)
            if (d > maxDist) maxDist = d
        }
        if (keyAt == null) return maxDist > slopPx
        if (maxDist >= slopPx) return true
        if (maxDist < slopPx * MIN_THREE_KEY_DISTANCE_RATIO) return false

        var firstKey: Any? = null
        var secondKey: Any? = null
        for (point in points) {
            val key = keyAt(point.x, point.y) ?: continue
            if (firstKey == null) {
                firstKey = key
            } else if (secondKey == null) {
                if (key != firstKey) secondKey = key
            } else if (key != firstKey && key != secondKey) {
                return true
            }
        }
        return false
    }
}

