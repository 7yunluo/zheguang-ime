// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.yunluo.zheguang.core.HandwritingTouch
import dev.yunluo.zheguang.core.InkPoint
import dev.yunluo.zheguang.core.InkStroke
import kotlin.math.hypot

/**
 * 手写画板：把手势采成几笔 [InkStroke] 并画出墨迹。
 *
 * 只做采点、绘制与停笔计时，识别与上屏都在服务层；位置与尺寸由服务给，本视图不参与键位计算。
 *
 * 画板铺满整个键盘时（[targetAt] 非空）触摸先原样转交给同层的兄弟视图，滑过触摸阈值才转成写字：
 * 按一下仍然是那颗键，滑起来才是落笔，笔迹也能画出书写区。
 */
class HandwritingPadView(context: Context) : View(context) {

    /** 抬笔后多久没有新笔迹就回调一次 [onPaused]，毫秒。 */
    var pauseMs: Long = DEFAULT_PAUSE_MS
        set(value) {
            field = value.coerceAtLeast(0L)
        }

    /**
     * 按落指位置决定这一下触摸转交给哪个视图（参数是画板里的坐标）。
     *
     * 返回 null 表示不转交、画板自己吃掉；返回的都是画板的**兄弟视图**，
     * 绝不能是画板的父容器——往父容器里塞一个 DOWN 会把它的触摸目标抢走，画板就再也收不到后续的 MOVE，笔迹直接断掉。
     */
    var targetAt: ((x: Float, y: Float) -> View?)? = null

    /** 这一串手势转交给出去了以后要发往的视图；为 null 表示这一串归画板自己。 */
    private var forwardTarget: View? = null

    /**
     * 不用转交、直接起笔的区域（画板坐标，就是那几行手写占位键）。
     *
     * 点在这里仍然是写出一个点（「丶」），点在外面才是按那颗键。
     */
    var inkRegion: RectF? = null

    /** 键盘那边已经有长按动作在跑（移光标、连删、拖悬浮键盘…）：这时滑动归按键，不抢来写字。 */
    var holdEngaged: (() -> Boolean)? = null

    /**
     * 起笔滑动阈值（px）：画板上还没有墨迹时，手指离落指点滑出这么远才开始生成墨迹。
     *
     * 小于等于 0 时按系统 [touchSlop] 算；键盘手写设为两个键宽，防止打字误触。
     */
    var startSlopPx: Float = 0f
        set(value) {
            field = value.coerceAtLeast(0f)
        }

    /**
     * 按画板坐标查底下是哪颗键（返回键标识对象，空白处返回 null）。
     *
     * 键盘手写用它判断手指是否已滑出至少两个按键。
     */
    var keyAt: ((x: Float, y: Float) -> Any?)? = null

    /**
     * 这一下落指是否允许在滑动达标后转成手写墨迹（参数为落指与当前画板坐标）。
     *
     * 落在可见候选栏或九键音节选择器上的滑动用于滚动列表，不转成手写。
     */
    var canStartInk: ((downX: Float, downY: Float, x: Float, y: Float) -> Boolean)? = null

    /**
     * 有墨迹时（写字过程中占用整个键盘）这一下落指是否直接落笔，不再转交给底下按键。
     *
     * 键盘手写写第一笔后背景变暗、整块键盘进入书写态，后续笔画（含点「丶」与短笔）直接落笔；
     * 退格、空格、回车等功能键仍允许轻点触发（清墨或直接上屏）。
     */
    var directInkWhenActive: ((x: Float, y: Float) -> Boolean)? = null

    /** 有墨或正在写时垫在墨迹下面的压暗底色透明度，0 表示不压暗。 */
    var dimAlpha: Int = DEFAULT_DIM_ALPHA
        set(value) {
            field = value.coerceIn(0, 255)
            invalidate()
        }

    /** 叠字连写模式下开启笔迹定时淡出：抬笔后停留片刻自动渐隐，避免前后字在画板上糊成一团。 */
    var strokeFadeEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 落笔回调，参数是刚开始的这一笔（此刻只有一个点）。 */
    var onStrokeStart: ((InkStroke) -> Unit)? = null

    /** 全部手指离开画板的回调，参数是当前全部笔迹的快照。 */
    var onStrokesIdle: ((List<InkStroke>) -> Unit)? = null

    /** 停笔回调，参数是当前全部笔迹的快照。 */
    var onPaused: ((List<InkStroke>) -> Unit)? = null

    /** 画板上有没有墨迹。 */
    val hasInk: Boolean get() = drafts.any { it.points.isNotEmpty() }

    /** 画板上有没有正在淡出的旧字残影。 */
    val hasFadingInk: Boolean get() = fadingStrokes.isNotEmpty()

    /** 正有手指按在画板上（这一笔还没抬起来）。 */
    val isWriting: Boolean get() = drafts.any { it.active }

    /** 当前全部笔迹的只读快照，按落笔顺序。 */
    val strokes: List<InkStroke>
        get() = drafts.filter { it.points.isNotEmpty() }.map { InkStroke(it.points.toList()) }

    private val density = resources.displayMetrics.density

    /** 相邻采样点的最小间距，比它近的点当作重复坐标丢掉。 */
    private val minStepPx = MIN_STEP_DP * density

    /** 滑出多远才算写字，比它近的一律当点击转交给键盘。 */
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    /** 画板落在转交目标坐标系里的偏移，转交时整串事件平移过去。 */
    private var offsetX = 0f
    private var offsetY = 0f

    /** 这一串手势已经判定成写字：后面的触摸只收笔，不再转交。 */
    private var inkGesture = false

    /** 正在把事件交出去：转交的那一下不能再落回自己头上。 */
    private var forwarding = false

    /** 压暗层当前的渐进量，0 是不压暗、1 是压到满。 */
    private var dimProgress = 0f
    private var dimAnimator: ValueAnimator? = null

    /** 键盘本体的圆角，压暗层与墨迹都按它裁。 */
    private var boardRadiusPx = 0f
    private var boardRoundedBottom = false
    private val boardPath = Path()
    private val boardRect = RectF()
    private val boardRadii = FloatArray(8)
    private var boardPathW = -1
    private var boardPathH = -1
    private var boardPathRadius = -1f
    private var boardPathRoundedBottom = false

    /** 每个指针从落指到现在的采样点，判定成滑动时整段搬成第一笔（按落指顺序）。 */
    private val pending = LinkedHashMap<Int, ArrayList<InkPoint>>()

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
        strokeWidth = DEFAULT_INK_WIDTH_DP * density
    }

    /** 单点与短笔迹画的圆点，填充色与墨迹一致。 */
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    /** 写字时垫在墨迹下面、盖住整块画板的压暗层。 */
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }

    /** 淡出中的旧字笔迹与圆点画笔。 */
    private val fadeInkPaint = Paint(inkPaint)
    private val fadeDotPaint = Paint(dotPaint)

    /** 全部笔迹，落笔顺序；抬笔后仍留在这里，清空与撤销才移除。 */
    private val drafts = ArrayList<StrokeDraft>()

    /** 已切出并正在渐隐的旧字笔迹，按单笔各自接续透明度，只用来画残影，不参与任何识别。 */
    private val fadingStrokes = ArrayList<FadingStroke>()

    private val pauseRunnable = Runnable { onPaused?.invoke(strokes) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val x = event.getX(index)
                val y = event.getY(index)
                val direct = inkGesture || inInkRegion(x, y) || (hasInk && directInkWhenActive?.invoke(x, y) == true)
                val target = if (direct) null else targetAt?.invoke(x, y)
                if (direct || target == null) {
                    inkGesture = true
                    beginStroke(event, index)
                } else {
                    forwardTarget = target
                    rememberDown(event, index)
                    forward(event)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (inkGesture) {
                    appendPoints(event)
                } else if (forwardTarget != null) {
                    rememberMove(event)
                    if (crossedSlop()) startInkGesture(event) else forward(event)
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (inkGesture) {
                    endStroke(event.getPointerId(event.actionIndex))
                    // 最后一根手指抬起：这一串手势结束，下一串重新从「先看是不是滑动」开始
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        inkGesture = false
                        pending.clear()
                    }
                } else if (forwardTarget != null) {
                    pending.remove(event.getPointerId(event.actionIndex))
                    forward(event)
                    // 最后一根手指抬起，这一串转交到此为止
                    if (event.actionMasked == MotionEvent.ACTION_UP) forwardTarget = null
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (inkGesture) {
                    endAllStrokes()
                } else {
                    forward(event)
                    resetGesture()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** 设置墨迹颜色与粗细（px）。 */
    fun setInk(color: Int, widthPx: Float) {
        val strokeW = widthPx.coerceAtLeast(1f)
        if (inkPaint.color == color && inkPaint.strokeWidth == strokeW) return
        inkPaint.color = color
        inkPaint.strokeWidth = strokeW
        dotPaint.color = color
        fadeInkPaint.color = color
        fadeInkPaint.strokeWidth = strokeW
        fadeDotPaint.color = color
        invalidate()
    }

    /** 按键盘本体的圆角裁画板：顶部双圆角，悬浮键盘四个角都圆。 */
    fun setBoardCorners(radiusPx: Float, roundedBottom: Boolean) {
        val radius = radiusPx.coerceAtLeast(0f)
        if (boardRadiusPx == radius && boardRoundedBottom == roundedBottom) return
        boardRadiusPx = radius
        boardRoundedBottom = roundedBottom
        invalidate()
    }

    /** 清空全部笔迹；[keepFading] 为真时保留已在渐隐中的旧字残影让它自然退完。 */
    fun clearInk(keepFading: Boolean = false) {
        cancelPending()
        drafts.clear()
        if (!keepFading) fadingStrokes.clear()
        animateDim(0f)
        invalidate()
    }

    /** 把前 [count] 笔已切出的旧字移入渐隐层淡出，保留后面的新字笔迹。 */
    fun fadeOutPrefix(count: Int) {
        if (count <= 0 || drafts.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        val take = count.coerceAtMost(drafts.size)
        val strokeW = inkPaint.strokeWidth
        for (index in 0 until take) {
            val draft = drafts[index]
            if (draft.points.isEmpty()) continue
            // 定时淡出已启动时，逐笔按当下真实透明度接续渐隐，避免整字统一拉回造成「闪烁一下」
            val currentAlpha = if (strokeFadeEnabled) draftAlphaFraction(draft, now) else FADE_START_ALPHA
            if (currentAlpha <= 0.01f) continue
            val durationMs = if (strokeFadeEnabled && draft.endMs > 0L) {
                val untilGone = draft.endMs + STROKE_FADE_HOLD_MS + STROKE_FADE_DURATION_MS - now
                if (untilGone <= 0L) continue
                untilGone.coerceAtMost(FADE_SPLIT_MAX_MS)
            } else {
                FADE_DURATION_MS
            }
            val cached = ensureDraftGeometry(draft, strokeW)
            fadingStrokes += FadingStroke(
                stroke = CachedStroke(cached.isDot, cached.dotX, cached.dotY, Path(cached.path)),
                startMs = now,
                startAlpha = currentAlpha,
                durationMs = durationMs,
            )
        }
        drafts.subList(0, take).clear()
        if (!hasInk) {
            cancelPending()
            animateDim(0f)
        }
        invalidate()
    }

    /** 撤掉最后一笔已抬起的笔迹，没有可撤的返回 false。 */
    fun undoLastStroke(): Boolean {
        cancelPending()
        val index = drafts.indexOfLast { it.points.isNotEmpty() && !it.active }
        if (index < 0) return false
        drafts.removeAt(index)
        if (!hasInk) animateDim(0f)
        invalidate()
        return true
    }

    /** 取消还没触发的停笔回调。 */
    fun cancelPending() {
        removeCallbacks(pauseRunnable)
    }

    override fun onDetachedFromWindow() {
        cancelPending()
        resetGesture()
        fadingStrokes.clear()
        dimAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // 画板收起来时丢掉进行中的触摸状态，再露出来时从「先看是不是滑动」重新开始
        if (visibility != VISIBLE) {
            resetGesture()
            fadingStrokes.clear()
        }
    }

    /** 这一串手势作废：不清墨迹，只把转交与收笔的中间状态收干净。 */
    private fun resetGesture() {
        inkGesture = false
        forwardTarget = null
        pending.clear()
        // 手指被系统打断时不会再有抬手，草稿留着 active 会让画板一直以为在写、把整块键盘屏蔽掉
        val now = SystemClock.uptimeMillis()
        drafts.forEach {
            if (it.active) {
                it.active = false
                if (it.endMs <= 0L) it.endMs = now
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val dim = (dimAlpha * dimProgress).toInt()
        if (drafts.isEmpty() && fadingStrokes.isEmpty() && dim <= 0) return
        val saved = canvas.save()
        // 跟键盘本体同一个圆角轮廓，别把压暗层与墨迹糊到圆角外面
        canvas.clipPath(boardOutline())
        if (dim > 0) {
            dimPaint.color = Color.argb(dim, 0, 0, 0)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        }
        val now = SystemClock.uptimeMillis()
        val fadingAnimating = drawFadingStrokes(canvas, now)
        val draftsAnimating = drawActiveDrafts(canvas, now)
        if (fadingAnimating || draftsAnimating) postInvalidateOnAnimation()
        canvas.restoreToCount(saved)
    }

    /** 画出正在渐隐的旧字残影，退完即移除；返回是否还需要继续排下一帧动画。 */
    private fun drawFadingStrokes(canvas: Canvas, now: Long): Boolean {
        if (fadingStrokes.isEmpty()) return false
        val baseAlpha = Color.alpha(inkPaint.color)
        val iterator = fadingStrokes.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val elapsed = (now - entry.startMs).coerceAtLeast(0L)
            if (elapsed >= entry.durationMs) {
                iterator.remove()
                continue
            }
            val fraction = 1f - elapsed.toFloat() / entry.durationMs
            val alpha = (baseAlpha * entry.startAlpha * fraction).toInt().coerceIn(0, 255)
            if (alpha > 0) {
                fadeInkPaint.alpha = alpha
                fadeDotPaint.alpha = alpha
                drawCachedStroke(canvas, entry.stroke, fadeInkPaint, fadeDotPaint)
            }
        }
        return fadingStrokes.isNotEmpty()
    }

    /** 画出当前字（叠字连写开启时各笔按抬笔时间定时渐隐）；返回是否还有笔画正在淡出。 */
    private fun drawActiveDrafts(canvas: Canvas, now: Long): Boolean {
        if (!strokeFadeEnabled) {
            for (draft in drafts) drawDraft(canvas, draft, inkPaint, dotPaint)
            return false
        }
        var animating = false
        val baseAlpha = Color.alpha(inkPaint.color)
        for (draft in drafts) {
            val fraction = draftAlphaFraction(draft, now)
            if (!draft.active && draft.endMs > 0L && fraction > 0f) animating = true
            if (fraction <= 0f) continue
            if (fraction >= 0.999f) {
                drawDraft(canvas, draft, inkPaint, dotPaint)
            } else {
                val alpha = (baseAlpha * fraction).toInt().coerceIn(0, 255)
                if (alpha > 0) {
                    fadeInkPaint.alpha = alpha
                    fadeDotPaint.alpha = alpha
                    drawDraft(canvas, draft, fadeInkPaint, fadeDotPaint)
                }
            }
        }
        return animating
    }

    private fun draftAlphaFraction(draft: StrokeDraft, nowMs: Long): Float {
        if (!strokeFadeEnabled || draft.active || draft.endMs <= 0L) return 1f
        val elapsed = (nowMs - draft.endMs).coerceAtLeast(0L)
        if (elapsed <= STROKE_FADE_HOLD_MS) return 1f
        val fadeElapsed = elapsed - STROKE_FADE_HOLD_MS
        if (fadeElapsed >= STROKE_FADE_DURATION_MS) return 0f
        return 1f - fadeElapsed.toFloat() / STROKE_FADE_DURATION_MS
    }

    /** 画板的可见轮廓：顶部双圆角，悬浮键盘四个角都圆。 */
    private fun boardOutline(): Path {
        val radius = boardRadiusPx.coerceIn(0f, minOf(width, height) / 2f)
        if (boardPathW == width &&
            boardPathH == height &&
            boardPathRadius == radius &&
            boardPathRoundedBottom == boardRoundedBottom
        ) {
            return boardPath
        }
        boardPathW = width
        boardPathH = height
        boardPathRadius = radius
        boardPathRoundedBottom = boardRoundedBottom
        boardPath.reset()
        if (radius <= 0f) {
            boardPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            return boardPath
        }
        val bottom = if (boardRoundedBottom) radius else 0f
        boardRect.set(0f, 0f, width.toFloat(), height.toFloat())
        boardRadii[0] = radius
        boardRadii[1] = radius
        boardRadii[2] = radius
        boardRadii[3] = radius
        boardRadii[4] = bottom
        boardRadii[5] = bottom
        boardRadii[6] = bottom
        boardRadii[7] = bottom
        boardPath.addRoundRect(boardRect, boardRadii, Path.Direction.CW)
        return boardPath
    }

    /** 压暗层的渐入渐出：开始写时淡进来，落字清墨后淡回去。 */
    private fun animateDim(target: Float) {
        val start = dimProgress
        if (start == target) return
        dimAnimator?.cancel()
        val animator = ValueAnimator.ofFloat(start, target).apply {
            duration = DIM_FADE_MS
            addUpdateListener { animation ->
                dimProgress = animation.animatedValue as Float
                invalidate()
            }
        }
        dimAnimator = animator
        animator.start()
    }

    /** 落笔：先撤掉待触发的停笔计时，再通知这一笔开始。 */
    private fun beginStroke(event: MotionEvent, index: Int) {
        cancelPending()
        animateDim(1f)
        val pointerId = event.getPointerId(index)
        val draft = drafts.lastOrNull { it.pointerId == pointerId && it.active }
        if (draft != null) {
            draft.active = false
            if (draft.endMs <= 0L) draft.endMs = SystemClock.uptimeMillis()
        }
        val started = StrokeDraft(pointerId)
        drafts += started
        recordPoint(
            started.points,
            event.getX(index),
            event.getY(index),
            event.eventTime,
            event.getPressure(index),
        )
        invalidate()
        onStrokeStart?.invoke(InkStroke(started.points.toList()))
    }

    /** 移动：每帧先回放历史采样点，再收当前这一个。 */
    private fun appendPoints(event: MotionEvent) {
        for (index in 0 until event.pointerCount) {
            val draft = drafts.lastOrNull { it.pointerId == event.getPointerId(index) && it.active } ?: continue
            for (step in 0 until event.historySize) {
                recordPoint(
                    draft.points,
                    event.getHistoricalX(index, step),
                    event.getHistoricalY(index, step),
                    event.getHistoricalEventTime(step),
                    event.getHistoricalPressure(index, step),
                )
            }
            recordPoint(
                draft.points,
                event.getX(index),
                event.getY(index),
                event.eventTime,
                event.getPressure(index),
            )
        }
        invalidate()
    }

    /** 记下落指位置，顺便按转交目标换算一次坐标偏移。 */
    private fun rememberDown(event: MotionEvent, index: Int) {
        computeOffset()
        pending[event.getPointerId(index)] = arrayListOf(
            InkPoint(event.getX(index), event.getY(index), event.eventTime, event.getPressure(index)),
        )
    }
    /** 记下移动途中的采样点（含这一帧的历史点），判定成滑动时笔迹才不会缺开头那一截。 */
    private fun rememberMove(event: MotionEvent) {
        for (index in 0 until event.pointerCount) {
            val points = pending[event.getPointerId(index)] ?: continue
            for (step in 0 until event.historySize) {
                recordPoint(
                    points,
                    event.getHistoricalX(index, step),
                    event.getHistoricalY(index, step),
                    event.getHistoricalEventTime(step),
                    event.getHistoricalPressure(index, step),
                )
            }
            recordPoint(points, event.getX(index), event.getY(index), event.eventTime, event.getPressure(index))
        }
    }

    /** 有没有哪根手指已经离落指处超过触摸阈值；键盘那边已经开始长按动作时不算。 */
    private fun crossedSlop(): Boolean {
        if (holdEngaged?.invoke() == true) return false
        // 已经在写字中（画板上有墨迹）时，在退格/空格等功能键上滑过普通 touchSlop 即落笔；
        // 还没起笔时按 startSlopPx（至少两个键）判，防止打字误触
        val slop = if (hasInk || startSlopPx <= 0f) touchSlop else startSlopPx
        val lookup = if (!hasInk && startSlopPx > touchSlop) keyAt else null
        return pending.values.any { points ->
            val first = points.firstOrNull() ?: return@any false
            val last = points.last()
            if (canStartInk?.invoke(first.x, first.y, last.x, last.y) == false) return@any false
            HandwritingTouch.crossedStartThreshold(
                points = points,
                slopPx = slop,
                keyAt = lookup,
            )
        }
    }

    /** 这一下是不是落在直接起笔的书写区里。 */
    private fun inInkRegion(x: Float, y: Float): Boolean = inkRegion?.contains(x, y) == true

    /**
     * 判定成滑动：这一下按键作废，按下以来走过的采样点整段搬成第一笔。
     *
     * 键盘在落指那一刻就已经收下了这一下（按键反馈也跟着亮了），这里补一个取消，
     * 否则抬手时还会再打出一个字符。
     */
    private fun startInkGesture(event: MotionEvent) {
        inkGesture = true
        cancelPending()
        animateDim(1f)
        // 这一下按键作废：画板替键盘按住了那颗键，不取消的话抬手还会再打出一个字符
        forwardTarget?.let { sendTo(it, event, MotionEvent.ACTION_CANCEL) }
        forwardTarget = null
        var started: StrokeDraft? = null
        for ((pointerId, points) in pending) {
            // 只搬真动过的手指：另一只手压着不动时不该在键盘上留下一颗点
            if (points.size < 2) continue
            val draft = StrokeDraft(pointerId)
            draft.points.addAll(points)
            drafts += draft
            started = draft
        }
        pending.clear()
        invalidate()
        started?.let { onStrokeStart?.invoke(InkStroke(it.points.toList())) }
    }

    /** 把这一下触摸原样转交给同层视图：按一下仍然是那颗键。 */
    private fun forward(event: MotionEvent) {
        forwardTarget?.let { sendTo(it, event, event.actionMasked) }
    }

    /** 复制一份事件平移进目标坐标再交出去，原事件留给系统回收。 */
    private fun sendTo(target: View, event: MotionEvent, action: Int) {
        val copy = MotionEvent.obtain(event)
        copy.offsetLocation(offsetX, offsetY)
        if (action != event.actionMasked) copy.action = action
        forwarding = true
        try {
            target.dispatchTouchEvent(copy)
        } finally {
            forwarding = false
            copy.recycle()
        }
    }

    /** 两个视图在同一个窗口里，坐标偏移就是左上角之差。 */
    private fun computeOffset() {
        val target = forwardTarget ?: return
        val mine = IntArray(2)
        val theirs = IntArray(2)
        getLocationInWindow(mine)
        target.getLocationInWindow(theirs)
        offsetX = (mine[0] - theirs[0]).toFloat()
        offsetY = (mine[1] - theirs[1]).toFloat()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // 转交出去的这一下由兄弟视图接，别再转回自己形成死循环
        if (forwarding) return false
        return super.dispatchTouchEvent(event)
    }

    /** 抬笔：这一笔留在画板上，全部手指都离开后先通知一笔写完，再开始算停笔。 */
    private fun endStroke(pointerId: Int) {
        val draft = drafts.lastOrNull { it.pointerId == pointerId && it.active } ?: return
        draft.active = false
        draft.endMs = SystemClock.uptimeMillis()
        if (drafts.none { it.active }) {
            if (hasInk) onStrokesIdle?.invoke(strokes)
            schedulePause()
        }
        invalidate()
    }

    /** 手势被取消：结束全部指针上的笔迹。 */
    private fun endAllStrokes() {
        val now = SystemClock.uptimeMillis()
        drafts.forEach {
            if (it.active) {
                it.active = false
                if (it.endMs <= 0L) it.endMs = now
            }
        }
        inkGesture = false
        pending.clear()
        if (hasInk) schedulePause() else cancelPending()
        invalidate()
    }

    private fun schedulePause() {
        cancelPending()
        if (!hasInk) return
        postDelayed(pauseRunnable, pauseMs)
    }

    /** 收一个采样点：出界的点丢掉，与上一点重合的丢掉。 */
    private fun recordPoint(target: MutableList<InkPoint>, x: Float, y: Float, timeMs: Long, pressure: Float) {
        if (x < 0f || y < 0f || x > width || y > height) return
        val last = target.lastOrNull()
        if (last != null && hypot(x - last.x, y - last.y) < minStepPx) return
        target += InkPoint(x, y, if (timeMs > 0L) timeMs else SystemClock.uptimeMillis(), pressure)
    }

    private fun drawDraft(
        canvas: Canvas,
        draft: StrokeDraft,
        strokePaint: Paint,
        pointPaint: Paint,
    ) {
        if (draft.points.isEmpty()) return
        val cached = ensureDraftGeometry(draft, strokePaint.strokeWidth)
        drawCachedStroke(canvas, cached, strokePaint, pointPaint)
    }

    private fun drawCachedStroke(
        canvas: Canvas,
        stroke: CachedStroke,
        strokePaint: Paint,
        pointPaint: Paint,
    ) {
        if (stroke.isDot) {
            canvas.drawCircle(stroke.dotX, stroke.dotY, strokePaint.strokeWidth / 2f, pointPaint)
        } else {
            canvas.drawPath(stroke.path, strokePaint)
        }
    }

    /** 按采样点重建或复用贝塞尔路径：已抬笔且线宽未变时零开销直接画。 */
    private fun ensureDraftGeometry(draft: StrokeDraft, strokeWidth: Float): CachedStroke {
        val cached = draft.geometry
        val points = draft.points
        if (draft.cachedPointCount == points.size && draft.cachedWidth == strokeWidth) {
            return cached
        }
        val first = points.first()
        val thresholdSq = strokeWidth * strokeWidth
        var isDot = true
        for (point in points) {
            val dx = point.x - first.x
            val dy = point.y - first.y
            if (dx * dx + dy * dy >= thresholdSq) {
                isDot = false
                break
            }
        }
        cached.isDot = isDot
        cached.dotX = first.x
        cached.dotY = first.y
        cached.path.reset()
        if (!isDot) {
            cached.path.moveTo(first.x, first.y)
            for (index in 1 until points.size - 1) {
                val current = points[index]
                val next = points[index + 1]
                cached.path.quadTo(current.x, current.y, (current.x + next.x) / 2f, (current.y + next.y) / 2f)
            }
            val last = points.last()
            cached.path.lineTo(last.x, last.y)
        }
        draft.cachedPointCount = points.size
        draft.cachedWidth = strokeWidth
        return cached
    }

    private class CachedStroke(
        var isDot: Boolean = false,
        var dotX: Float = 0f,
        var dotY: Float = 0f,
        val path: Path = Path(),
    )

    /** 一笔已切出、正在渐隐的旧字笔迹（预建好 Path 与各自起始透明度，动画帧零重算）。 */
    private class FadingStroke(
        val stroke: CachedStroke,
        val startMs: Long,
        val startAlpha: Float,
        val durationMs: Long,
    )

    /** 一笔的草稿，active 表示还有手指压在这个指针上。 */
    private class StrokeDraft(val pointerId: Int) {
        val points = ArrayList<InkPoint>()
        var active = true
        var endMs = 0L
        val geometry = CachedStroke()
        var cachedPointCount = -1
        var cachedWidth = -1f
    }

    private companion object {
        /** 默认停笔判定时长。 */
        const val DEFAULT_PAUSE_MS = 500L

        /** 默认墨迹粗细（dp）。 */
        const val DEFAULT_INK_WIDTH_DP = 3.5f

        /** 重复坐标过滤的最小间距（dp）。 */
        const val MIN_STEP_DP = 0.5f

        /** 写字时盖住整个键盘的压暗层（黑 20%）。 */
        const val DEFAULT_DIM_ALPHA = 51

        /** 压暗层的渐入渐出时长，毫秒。 */
        const val DIM_FADE_MS = 120L

        /** 叠字切出旧字后，残影起始不透明度比例与淡出时长。 */
        const val FADE_START_ALPHA = 0.45f
        const val FADE_DURATION_MS = 650L
        const val FADE_SPLIT_MAX_MS = 900L

        /** 叠字模式定时淡出：抬笔后保持实色片刻，再平稳渐隐至消失。 */
        const val STROKE_FADE_HOLD_MS = 550L
        const val STROKE_FADE_DURATION_MS = 1800L
    }
}
