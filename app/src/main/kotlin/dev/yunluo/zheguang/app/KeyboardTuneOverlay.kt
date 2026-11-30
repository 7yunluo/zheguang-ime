// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 键盘调节浮层：描出一块或左右两块键盘区域，用手柄实时调整大小与位置。 */
@SuppressLint("ViewConstructor")
class KeyboardTuneOverlay(
    context: Context,
    accentColor: Int,
    font: KeyboardFont,
    private val callback: Callback,
) : View(context) {

    /** 浮层回传的调节操作。 */
    interface Callback {

        /** 拖动某块的上边缘，正数代表向下拖。 */
        fun onResizeHeight(area: Int, deltaPx: Float)

        /** 拖动某块的宽度手柄，正数代表变宽；分离键盘两块共用同一个比例。 */
        fun onResizeWidth(area: Int, scaleDelta: Float)

        /** 单手模式下拖动内侧宽度手柄，正数代表键盘变宽。 */
        fun onResizeOneHandedWidth(widenDeltaPx: Float) {}

        /** 拖动某块的外侧手柄，正数代表两半外侧的留白变大。 */
        fun onResizeMargin(area: Int, deltaPx: Float)

        /** 拖动方向键，参数为本次手势主导方向上的手指移动距离。 */
        fun onMove(dxPx: Float, dyPx: Float)

        /** 恢复默认大小与位置。 */
        fun onReset()

        /** 结束调节。 */
        fun onDone()
    }

    private enum class Kind { NONE, HEIGHT, WIDTH, MARGIN, MOVE, RESET, DONE }

    private data class Grab(val kind: Kind, val area: Int = 0, val outerLeft: Boolean = true)

    /** 一个可拖动的手柄：种类、所属块、贴哪一侧、矩形。 */
    private data class Handle(
        val kind: Kind,
        val area: Int,
        val outerLeft: Boolean,
        val rect: RectF,
    )

    private val density = resources.displayMetrics.density
    private val areas = ArrayList<RectF>()

    /** 压暗遮罩覆盖的范围，坐标与浮层相同。 */
    private var maskRect: RectF? = null

    /** 盖在键盘背景上的压暗遮罩，只覆盖键盘区域，不碰上方应用区域。 */
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = MASK_COLOR
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2f)
        color = accentColor
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accentColor
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xF2363944.toInt()
    }
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xF23A3D45.toInt()
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        font.typeface?.let { typeface = it }
        textSize = font.sizeOf(dpF(15f))
    }
    private val arrowPath = Path()

    private var grab = Grab(Kind.NONE)

    /** 拖动宽度手柄时使用的参考宽度。 */
    private var grabSpan = 1f
    private var lastX = 0f
    private var lastY = 0f
    private var travelled = 0f
    private var arrowStep: Pair<Float, Float>? = null

    /** 本次手势跟踪的手指，多指时只跟按下那一根。 */
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    /** 拖动方向盘时本次手势的累计位移，用来判断主导方向。 */
    private var dragX = 0f
    private var dragY = 0f

    /** 本次手势的主导方向，未超出阈值前不锁方向。 */
    private var dragAxis = AXIS_NONE

    /** 底部被系统导航栏挡住的高度，按钮要躲开。 */
    private var bottomInset = 0f

    /** 悬浮键盘下中心方向盘自由二维拖动，不锁定单轴。 */
    private var freeMove = false

    /** 非空时进入单手模式宽度调节：true 键盘靠右（手柄在左边），false 键盘靠左（手柄在右边）。 */
    private var oneHandedAlignRight: Boolean? = null

    init {
        isClickable = true
        isFocusable = true
    }

    /** 设置是否允许中心方向盘自由二维拖动（悬浮键盘）。 */
    fun setFreeMove(enabled: Boolean) {
        freeMove = enabled
    }

    /** 设置单手模式宽度调节态；传 null 退出单手调节。 */
    fun setOneHanded(alignRight: Boolean?) {
        if (oneHandedAlignRight == alignRight) return
        oneHandedAlignRight = alignRight
        invalidate()
    }

    /** 设置底部留空，避免按钮压在导航栏上。 */
    fun setBottomInset(px: Float) {
        if (bottomInset == px) return
        bottomInset = px
        invalidate()
    }

    /** 更新键盘区域，坐标为相对浮层的屏幕坐标；一块用于普通键盘，两块用于分离键盘。 */
    fun setAreas(list: List<RectF>) {
        if (list.isEmpty()) return
        if (areas.size == list.size && areas.indices.all { areas[it] == list[it] }) return
        areas.clear()
        areas.addAll(list.map { RectF(it) })
        invalidate()
    }

    /** 设置压暗遮罩覆盖的范围，通常是整块键盘背景；坐标与浮层相同。 */
    fun setMask(rect: RectF) {
        if (maskRect == rect) return
        maskRect = RectF(rect)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (areas.isEmpty()) return
        // 先压暗键盘背景，边框、手柄、方向盘与按钮再画在遮罩之上保持原亮度。
        val mask = maskRect ?: RectF(0f, areas.minOf { it.top }, width.toFloat(), height.toFloat())
        canvas.drawRect(mask, maskPaint)
        val oneHanded = oneHandedAlignRight != null
        areas.forEachIndexed { index, area ->
            canvas.drawRoundRect(area, dpF(12f), dpF(12f), borderPaint)
            if (!oneHanded) {
                val top = topHandle(index)
                canvas.drawRoundRect(top, top.height() / 2f, top.height() / 2f, accentPaint)
                val mark = dpF(5f)
                triangle(canvas, top.centerX(), top.centerY() - dpF(7f), mark, UP)
                triangle(canvas, top.centerX(), top.centerY() + dpF(7f), mark, DOWN)
            }
            sideHandles(index).forEach { handle ->
                drawWidthHandle(canvas, handle.rect, handle.outerLeft, bidirectional = oneHanded)
            }
        }
        if (!oneHanded) drawDisc(canvas)
        drawButton(canvas, resetRect(), "默认")
        drawButton(canvas, doneRect(), "完成")
    }

    private fun drawWidthHandle(
        canvas: Canvas,
        rect: RectF,
        outerLeft: Boolean,
        bidirectional: Boolean = false,
    ) {
        canvas.drawRoundRect(rect, rect.width() / 2f, rect.width() / 2f, accentPaint)
        val mark = dpF(5f)
        if (bidirectional) {
            triangle(canvas, rect.centerX() - dpF(6f), rect.centerY(), mark, LEFT)
            triangle(canvas, rect.centerX() + dpF(6f), rect.centerY(), mark, RIGHT)
            return
        }
        val direction = if (outerLeft) LEFT else RIGHT
        triangle(canvas, rect.centerX() - dpF(6f), rect.centerY(), mark, direction)
        triangle(canvas, rect.centerX() + dpF(6f), rect.centerY(), mark, direction)
    }

    private fun drawDisc(canvas: Canvas) {
        val rect = discRect()
        canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() / 2f, discPaint)
        canvas.drawCircle(rect.centerX(), rect.centerY(), rect.width() / 2f, borderPaint)
        val mark = dpF(9f)
        val gap = dpF(18f)
        triangle(canvas, rect.centerX(), rect.centerY() - gap, mark, UP)
        triangle(canvas, rect.centerX(), rect.centerY() + gap, mark, DOWN)
        if (areas.size <= 1) {
            triangle(canvas, rect.centerX() - gap, rect.centerY(), mark, LEFT)
            triangle(canvas, rect.centerX() + gap, rect.centerY(), mark, RIGHT)
        }
    }

    private fun drawButton(canvas: Canvas, rect: RectF, label: String) {
        canvas.drawRoundRect(rect, dpF(12f), dpF(12f), buttonPaint)
        val metrics = labelPaint.fontMetrics
        val baseline = rect.centerY() - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(label, rect.centerX(), baseline, labelPaint)
    }

    private fun triangle(canvas: Canvas, cx: Float, cy: Float, size: Float, direction: Int) {
        arrowPath.reset()
        when (direction) {
            UP -> {
                arrowPath.moveTo(cx, cy - size)
                arrowPath.lineTo(cx - size, cy + size * 0.8f)
                arrowPath.lineTo(cx + size, cy + size * 0.8f)
            }

            DOWN -> {
                arrowPath.moveTo(cx, cy + size)
                arrowPath.lineTo(cx - size, cy - size * 0.8f)
                arrowPath.lineTo(cx + size, cy - size * 0.8f)
            }

            LEFT -> {
                arrowPath.moveTo(cx - size, cy)
                arrowPath.lineTo(cx + size * 0.8f, cy - size)
                arrowPath.lineTo(cx + size * 0.8f, cy + size)
            }

            else -> {
                arrowPath.moveTo(cx + size, cy)
                arrowPath.lineTo(cx - size * 0.8f, cy - size)
                arrowPath.lineTo(cx - size * 0.8f, cy + size)
            }
        }
        arrowPath.close()
        canvas.drawPath(arrowPath, markPaint)
    }

    private fun topHandle(area: Int): RectF {
        val rect = areas[area]
        val halfWidth = dpF(21f)
        val height = dpF(30f)
        val top = max(rect.top - height / 2f, 0f)
        return RectF(rect.centerX() - halfWidth, top, rect.centerX() + halfWidth, top + height)
    }

    /**
     * 某块区域侧边的手柄。
     *
     * 普通键盘左右两侧各一个宽度手柄；分离键盘每块两个：外侧调边距，内侧调宽度，
     * 内侧手柄上移避开中缝里的方向盘。
     */
    private fun sideHandles(area: Int): List<Handle> {
        val rect = areas[area]
        val width = dpF(34f)
        val height = dpF(36f)
        fun handle(kind: Kind, left: Float, centerY: Float): Handle = Handle(
            kind = kind,
            area = area,
            outerLeft = left <= rect.centerX(),
            rect = RectF(left, centerY - height / 2f, left + width, centerY + height / 2f),
        )
        val leftX = rect.left
        val rightX = rect.right - width
        val centerY = rect.centerY()
        val oneHandedRight = oneHandedAlignRight
        if (oneHandedRight != null) {
            val innerX = if (oneHandedRight) leftX else rightX
            return listOf(handle(Kind.WIDTH, innerX, centerY))
        }
        if (areas.size == 1) {
            return listOf(handle(Kind.WIDTH, leftX, centerY), handle(Kind.WIDTH, rightX, centerY))
        }
        val innerY = centerY - rect.height() * INNER_HANDLE_RISE
        return if (area == 0) {
            listOf(handle(Kind.MARGIN, leftX, centerY), handle(Kind.WIDTH, rightX, innerY))
        } else {
            listOf(handle(Kind.WIDTH, leftX, innerY), handle(Kind.MARGIN, rightX, centerY))
        }
    }

    private fun discRect(): RectF {
        val radius = dpF(36f)
        val left = areas.minOf { it.left }
        val right = areas.maxOf { it.right }
        val top = areas.minOf { it.top }
        val bottom = areas.maxOf { it.bottom }
        val cx = (left + right) / 2f
        val cy = ((top + bottom) / 2f).coerceIn(top + radius, bottom - radius)
        return RectF(cx - radius, cy - radius, cx + radius, cy + radius)
    }

    private fun resetRect(): RectF = bottomButton(-1f)

    private fun doneRect(): RectF = bottomButton(1f)

    private fun bottomButton(side: Float): RectF {
        val areaLeft = areas.minOf { it.left }
        val areaRight = areas.maxOf { it.right }
        val span = (areaRight - areaLeft).coerceAtLeast(1f)
        val gap = dpF(16f)
        val btnWidth = min(dpF(116f), ((span - dpF(20f) - gap) / 2f).coerceAtLeast(dpF(56f)))
        val height = dpF(40f)
        val bottom = areas.maxOf { it.bottom } - bottomInset - dpF(10f)
        val halfGroup = btnWidth + gap / 2f
        val rawCenter = (areaLeft + areaRight) / 2f
        val overlayW = this.width.toFloat()
        val groupCenter = if (overlayW > halfGroup * 2f + dpF(16f)) {
            rawCenter.coerceIn(halfGroup + dpF(8f), overlayW - halfGroup - dpF(8f))
        } else {
            rawCenter
        }
        val centerX = groupCenter + side * (btnWidth / 2f + gap / 2f)
        return RectF(centerX - btnWidth / 2f, bottom - height, centerX + btnWidth / 2f, bottom)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (areas.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                lastX = screenX(event, 0)
                lastY = screenY(event, 0)
                travelled = 0f
                arrowStep = null
                dragX = 0f
                dragY = 0f
                dragAxis = AXIS_NONE
                grab = grabAt(event.x, event.y)
                grabSpan = areas.getOrNull(grab.area)?.width()?.coerceAtLeast(1f) ?: 1f
                if (grab.kind == Kind.MOVE) arrowStep = arrowAt(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return true
                // 用屏幕坐标算位移，拖动中键盘重新居中也不会让增量失真。
                val x = screenX(event, index)
                val y = screenY(event, index)
                val dx = x - lastX
                val dy = y - lastY
                lastX = x
                lastY = y
                travelled += abs(dx) + abs(dy)
                when (grab.kind) {
                    Kind.HEIGHT -> callback.onResizeHeight(grab.area, dy)

                    Kind.WIDTH -> {
                        if (oneHandedAlignRight != null) {
                            val widenDelta = if (grab.outerLeft) -dx else dx
                            callback.onResizeOneHandedWidth(widenDelta)
                        } else {
                            // 参考宽度在按下时固定，拖动中键盘变窄也不会让手感越拖越滑；
                            // 分体键盘只缩单半内侧，位移即单半宽改变量，普通居中键盘两侧同缩故乘 2。
                            val factor = if (areas.size > 1) 1f else 2f
                            val scaleDelta = (if (grab.outerLeft) -factor else factor) * dx / grabSpan
                            callback.onResizeWidth(grab.area, scaleDelta)
                        }
                    }

                    Kind.MARGIN -> {
                        // 往屏幕外侧收变窄，往中间拖变宽。
                        val deltaPx = if (grab.outerLeft) dx else -dx
                        callback.onResizeMargin(grab.area, deltaPx)
                    }

                    Kind.MOVE -> {
                        if (freeMove) {
                            if (travelled > dpF(6f)) arrowStep = null
                            if (dx != 0f || dy != 0f) callback.onMove(dx, dy)
                        } else if (areas.size > 1) {
                            // 分离键盘中心圆盘只调上下位置，横向调节统一交给内外侧滑块。
                            if (travelled > dpF(6f)) arrowStep = null
                            if (dy != 0f) callback.onMove(0f, dy)
                        } else {
                            dragX += dx
                            dragY += dy
                            if (dragAxis == AXIS_NONE && travelled > dpF(6f)) {
                                dragAxis = if (abs(dragX) >= abs(dragY)) AXIS_HORIZONTAL else AXIS_VERTICAL
                            }
                            // 锁定方向后只回传主导方向的位移，斜拖不会同时改两个设置。
                            when (dragAxis) {
                                AXIS_HORIZONTAL -> {
                                    arrowStep = null
                                    callback.onMove(dx, 0f)
                                }

                                AXIS_VERTICAL -> {
                                    arrowStep = null
                                    callback.onMove(0f, dy)
                                }

                                else -> Unit
                            }
                        }
                    }

                    else -> Unit
                }
                return true
            }

            // 多指时只跟按下那一根：别的指头按下不动手，跟踪的手指抬起就结束本次手势。
            MotionEvent.ACTION_POINTER_DOWN -> return true

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointerId) endGrab()
                return true
            }

            MotionEvent.ACTION_UP -> {
                // 抬手点还得在按钮上，按下后滑开再抬手不算点击。
                when (grab.kind) {
                    Kind.RESET -> if (resetRect().contains(event.x, event.y)) callback.onReset()
                    Kind.DONE -> if (doneRect().contains(event.x, event.y)) callback.onDone()
                    Kind.MOVE -> if (travelled <= dpF(6f)) {
                        arrowStep?.let { (ax, ay) -> callback.onMove(ax * dpF(10f), ay * dpF(10f)) }
                    }

                    else -> Unit
                }
                endGrab()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                endGrab()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** 结束本次手势，丢掉抓取状态与跟踪的手指。 */
    private fun endGrab() {
        grab = Grab(Kind.NONE)
        arrowStep = null
        dragAxis = AXIS_NONE
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    private fun grabAt(x: Float, y: Float): Grab {
        if (resetRect().contains(x, y)) return Grab(Kind.RESET)
        if (doneRect().contains(x, y)) return Grab(Kind.DONE)
        val oneHanded = oneHandedAlignRight != null
        areas.indices.forEach { index ->
            if (!oneHanded && topHandle(index).contains(x, y)) return Grab(Kind.HEIGHT, index)
            sideHandles(index).forEach { handle ->
                val hit = if (oneHanded) {
                    RectF(handle.rect).apply { inset(-dpF(8f), -dpF(8f)) }
                } else {
                    handle.rect
                }
                if (hit.contains(x, y)) return Grab(handle.kind, index, handle.outerLeft)
            }
        }
        if (!oneHanded && discRect().contains(x, y)) return Grab(Kind.MOVE)
        return Grab(Kind.NONE)
    }

    /** 方向键上按下的方向，未落在箭头区域时为 null。 */
    private fun arrowAt(x: Float, y: Float): Pair<Float, Float>? {
        val rect = discRect()
        val dx = x - rect.centerX()
        val dy = y - rect.centerY()
        if (areas.size > 1) {
            if (abs(dy) < dpF(6f)) return null
            return if (dy < 0f) 0f to -1f else 0f to 1f
        }
        if (abs(dx) < dpF(6f) && abs(dy) < dpF(6f)) return null
        return if (abs(dx) >= abs(dy)) {
            if (dx < 0f) -1f to 0f else 1f to 0f
        } else {
            if (dy < 0f) 0f to -1f else 0f to 1f
        }
    }

    /** 某根手指的屏幕横坐标：浮层跟键盘一起移动，位移要用屏幕坐标算才不失真。 */
    private fun screenX(event: MotionEvent, index: Int): Float =
        event.getX(index) + (event.rawX - event.getX(0))

    /** 某根手指的屏幕纵坐标。 */
    private fun screenY(event: MotionEvent, index: Int): Float =
        event.getY(index) + (event.rawY - event.getY(0))

    private fun dpF(value: Float): Float = value * density

    private companion object {
        const val UP = 0
        const val DOWN = 1
        const val LEFT = 2
        const val RIGHT = 3

        /** 方向盘手势的主导方向：尚未判定 / 横向 / 纵向。 */
        const val AXIS_NONE = 0
        const val AXIS_HORIZONTAL = 1
        const val AXIS_VERTICAL = 2

        /** 键盘压暗遮罩的半透明黑。 */
        const val MASK_COLOR = 0x66000000

        /** 分离键盘内侧手柄相对垂直中心上移的比例，让开中缝里的方向盘。 */
        const val INNER_HANDLE_RISE = 0.25f
    }
}
