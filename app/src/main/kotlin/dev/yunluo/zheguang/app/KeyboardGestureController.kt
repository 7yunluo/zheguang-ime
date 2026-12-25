// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.yunluo.zheguang.core.CursorMoveMode
import dev.yunluo.zheguang.core.GlidePoint
import dev.yunluo.zheguang.core.GlideTrail
import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyBubbles
import dev.yunluo.zheguang.core.KeyFlick
import dev.yunluo.zheguang.core.KeyRect
import dev.yunluo.zheguang.core.KeySpec
import dev.yunluo.zheguang.core.KeyboardMetrics
import dev.yunluo.zheguang.core.QuickPunctuation
import dev.yunluo.zheguang.imeview.KeyboardView
import dev.yunluo.zheguang.imeview.ViewTrace
import kotlin.math.abs

/**
 * 移光标（长按空格后拖、键盘上直接左右滑，或双指在键盘区左右滑）、回车长按换行、英文逗号长按切单词模式、
 * 语言键长按打开语言滑块、字母键长按选大写/标点/小写与上/下滑手势、
 * 悬浮键盘长按工具条整体拖动。
 */
class KeyboardGestureController(
    context: Context,
    private val keyboardView: KeyboardView,
    private val callback: Callback,
) : View.OnTouchListener {

    interface Callback {
        fun onKeyTap(spec: KeySpec)
        fun onFlickKey(spec: KeySpec, direction: KeyFlick)
        fun onCursorStart()
        fun onCursorStep(direction: Int)
        fun onCursorEnd()
        fun onEnterNewLine()
        fun onHighlight(key: KeyRect?)

        /** 长按工具条能否开始移动悬浮键盘。 */
        fun onFloatingDragStart(): Boolean

        /** 移动悬浮键盘的距离，单位像素。 */
        fun onFloatingDrag(dxPx: Float, dyPx: Float)

        fun onSpaceVoicePreStart() {}
        fun onSpaceVoiceCancelPreStart() {}
        fun onSpaceVoiceStart() {}
        fun onSpaceVoiceCancelState(cancelPending: Boolean) {}
        fun onSpaceVoiceStop() {}
        fun onSpaceVoiceCancel() {}

        /** 滑行输入开始（手指滑出起滑键）。 */
        fun onGlideTypingStart() {}

        /** 滑行输入过程中实时回调采样轨迹与键盘布局。 */
        fun onGlideTypingMove(points: List<GlidePoint>, metrics: KeyboardMetrics) {}

        /** 滑行输入抬手完成，回调采样轨迹与按下时的键盘布局。 */
        fun onGlideTyping(points: List<GlidePoint>, metrics: KeyboardMetrics) {}

        /** 滑行输入被取消。 */
        fun onGlideTypingCancel() {}
    }

    /** 长按带字典角标的逗号键时触发。 */
    var onCommaLongPress: (() -> Unit)? = null

    /** 长按语言键时打开语言滑块。 */
    var onLanguagePickerOpen: ((KeyRect) -> Unit)? = null

    /** 语言滑块打开后拖动选择语言。 */
    var onLanguagePickerDrag: ((Float, Float) -> Unit)? = null

    /** 语言滑块抬手确认。 */
    var onLanguagePickerCommit: (() -> Unit)? = null

    /** 语言滑块取消。 */
    var onLanguagePickerCancel: (() -> Unit)? = null

    /** 落指相对键中心的归一化偏移 `(dx, dy)` 回调（-0.5..+0.5），供在线统计或热区校准挂接。 */
    var onTouchOffset: ((KeyRect, Float, Float) -> Unit)? = null

    /** 快捷标点气泡里显示的文字，按当前语言转换后的上屏内容。 */
    var flickBubbleText: ((KeySpec, KeyFlick) -> String)? = null

    /** 上滑 / 下滑要滑过几个键高才触发，反向撤回也按同一个距离。 */
    var flickRatio: Float = QuickPunctuation.FLICK_RATIO_DEFAULT

    /** 移动光标的方式：长按空格、键盘上直接滑、双指左右滑、关掉。 */
    var cursorMoveMode: CursorMoveMode = CursorMoveMode.DEFAULT

    /** 长按空格触发语音输入（与长按空格移光标互斥）。 */
    var spaceVoiceEnabled: Boolean = false

    /** 是否启用需要通过滑动触发的按键手势（键盘手写或滑行输入开启时关闭，两者互斥）。 */
    var swipeGesturesEnabled: Boolean = true

    /** 是否开启滑行输入。 */
    var glideTypingEnabled: Boolean = false

    /** 当前是否为九键拼音布局（九键下在 2..9 键上滑行，否则在 a..z 字母键上滑行）。 */
    var glideNineKeyMode: Boolean = false

    private class PointerState(
        val id: Int,
        val key: KeyRect,
        val downX: Float,
        val downY: Float,
        var lastStepX: Float,
        /** 按下那一刻的布局，用来判手指有没有滑出这颗键。 */
        val metrics: KeyboardMetrics? = null,
    ) {
        var longPressActive = false

        /** 光标模式里是否真的走过光标，决定抬手要不要补提交空格。 */
        var cursorMoved = false

        /** 这一下按下的键已经作废，改成在键盘上拖光标。 */
        var cursorSwipe = false
        var enterLongPressed = false
        var commaLongPressed = false
        var languagePickerActive = false
        var choiceActive = false
        var flickDirection: KeyFlick? = null

        /** 判定出上滑 / 下滑时的手指纵坐标，用来量反向撤回的距离。 */
        var flickLockY = 0f
        var moved = false

        /** 手指已经离开这颗键，抬手不再上屏。 */
        var cancelled = false

        /** 按在工具条上，用来拖动悬浮键盘。 */
        var toolDrag = false
        var toolDragActive = false
        var lastRawX = 0f
        var lastRawY = 0f

        /** 长按空格语音状态。 */
        var spaceVoiceActive = false
        var spaceVoiceCancelPending = false
        var spacePreStarted = false

        /** 这颗键允许作为滑行输入的起点。 */
        var canGlide = false

        /** 已经滑出起滑阈值、进入滑行输入态。 */
        var gliding = false
        val glidePoints = ArrayList<GlidePoint>(64)
        var lastGlideDecodeX = 0f
        var lastGlideDecodeY = 0f
        var lastGlideDecodeKey: KeyRect? = null
        var lastGlideDecodeAtMs = 0L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val cursorStepPx = 24f * density

    /** 横向滑多远算「在键盘上滑着移光标」：按近一个键宽算，点按与快速连打时的抖动都不会被当成滑动。 */
    private val swipeStartPx = kotlin.math.max(touchSlop * 3.5f, 28f * density)

    /** 双指横向滑动触发移光标的平均位移阈值。 */
    private val twoFingerSwipeStartPx = kotlin.math.max(touchSlop * 1.5f, 14f * density)

    /** 双指横向滑动时每根手指各自至少要走的距离，防止一指不动一指滑动误触。 */
    private val twoFingerSwipeEachPx = kotlin.math.max(touchSlop * 0.75f, 8f * density)
    private val spaceLongPressMs = 300L
    private val spaceVoicePreStartMs = 150L
    private val enterLongPressMs = 400L
    private val choiceLongPressMs = 500L

    /** 长按工具条多久后可以拖动悬浮键盘。 */
    private val toolDragPressMs = 260L

    private val states = LinkedHashMap<Int, PointerState>()
    private val longPressRunnables = HashMap<Int, Runnable>()
    private val preStartRunnables = HashMap<Int, Runnable>()

    /** 落在键与键之间（分体键盘中缝、边缘留白）的指针：只用来拖光标，不涉及任何一颗键。 */
    private class GapPointer(
        val id: Int,
        val downX: Float,
        val downY: Float,
        var lastStepX: Float,
    ) {
        var cursorSwipe = false
    }

    private val gapPointers = LinkedHashMap<Int, GapPointer>()

    /** 拖光标期间按下、直接作废的指针：只收着不动，抬手就丢掉，连按下反馈都不给。 */
    private val swallowedPointers = HashSet<Int>()

    /** 双指移光标追踪的单根指针，记录双指同时落下那一刻的起点与当前位置。 */
    private class TwoFingerPointer(
        val id: Int,
        var startX: Float,
        var startY: Float,
        var x: Float,
        var y: Float,
    )

    private val twoFingerPointers = LinkedHashMap<Int, TwoFingerPointer>()
    private var twoFingerCursorActive = false
    private var twoFingerLastStepX = 0f

    /**
     * 已经有指针进了长按动作（移光标、语言滑块、拖动悬浮键盘、回车换行、长按气泡）。
     *
     * 手写全键盘靠它区分「按一下 / 长按」和「滑起来写字」：长按动作一旦开始，后面的滑动归按键。
     */
    val longPressEngaged: Boolean
        get() = twoFingerCursorActive || states.values.any {
            it.longPressActive || it.languagePickerActive || it.toolDragActive ||
                it.choiceActive || it.enterLongPressed || it.commaLongPressed || it.cursorSwipe
        }

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                // 另一根手指正在拖光标：这一下按键直接作废，不给高亮与音效，免得「有反馈没字符」
                if (anyCursorSwipe()) {
                    swallowedPointers += event.getPointerId(index)
                    return true
                }
                val metrics = keyboardView.currentMetrics()
                val downX = event.getX(index)
                val downY = event.getY(index)
                val key = metrics?.hitTest(downX, downY, keyboardView.adaptiveHitContextProvider?.invoke())
                if (key != null && key.width > 0f && key.height > 0f) {
                    onTouchOffset?.invoke(
                        key,
                        (downX - (key.left + key.right) * 0.5f) / key.width,
                        (downY - (key.top + key.bottom) * 0.5f) / key.height,
                    )
                }
                if (cursorMoveMode == CursorMoveMode.TWO_FINGER && !hasExclusiveGesture() &&
                    isInKeyboardArea(metrics, key, downY)
                ) {
                    val pointerId = event.getPointerId(index)
                    twoFingerPointers[pointerId] = TwoFingerPointer(pointerId, downX, downY, downX, downY)
                    if (twoFingerPointers.size == 2) {
                        // 从第二根手指落下的位置重新起算两指位移，避免第一根手指先抖动造成误判
                        twoFingerPointers.values.forEach {
                            it.startX = it.x
                            it.startY = it.y
                        }
                    }
                }
                if (key != null && key.spec.isTool && callback.onFloatingDragStart()) {
                    val state = PointerState(
                        id = event.getPointerId(index),
                        key = key,
                        downX = event.getX(index),
                        downY = event.getY(index),
                        lastStepX = event.getX(index),
                        metrics = metrics,
                    ).apply {
                        toolDrag = true
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                    }
                    states[state.id] = state
                    keyboardView.onExternalKeyDown(state.id, key, state.downX, state.downY)
                    callback.onHighlight(key)
                    keyboardView.onPressFeedback?.invoke(key.spec)
                    postToolDragPress(state)
                    return true
                }
                if (key == null) {
                    // 键盘滑动移光标时，键与键之间（分体中缝、边缘留白）也能滑着移光标；语音触发期间不检测
                    if (swipeGesturesEnabled && cursorMoveMode == CursorMoveMode.SWIPE &&
                        !anyCursorSwipe() && !anySpaceVoiceActive()
                    ) {
                        val id = event.getPointerId(index)
                        gapPointers[id] = GapPointer(
                            id = id,
                            downX = event.getX(index),
                            downY = event.getY(index),
                            lastStepX = event.getX(index),
                        )
                        return true
                    }
                    ViewTrace.on("gesture") { "按下没有落在键上 ${event.getX(index)},${event.getY(index)}" }
                    return false
                }
                if (!isHandled(key.spec)) {
                    // 不归控制器接管的键交给 KeyboardView 自己的指针状态机
                    return false
                }
                val state = PointerState(
                    id = event.getPointerId(index),
                    key = key,
                    downX = event.getX(index),
                    downY = event.getY(index),
                    lastStepX = event.getX(index),
                    metrics = metrics,
                ).apply {
                    if (glideTypingEnabled && GlideTrail.isGlideKey(key.spec, glideNineKeyMode)) {
                        canGlide = true
                        glidePoints.add(GlidePoint(downX, downY, event.eventTime))
                    }
                }
                states[state.id] = state
                keyboardView.onExternalKeyDown(state.id, key, state.downX, state.downY)
                callback.onHighlight(key)
                keyboardView.onPressFeedback?.invoke(key.spec)
                when (key.spec.action) {
                    // 长按空格：优先看移光标模式，否则按开关决定是否长按空格语音
                    KeyAction.SPACE -> {
                        if (cursorMoveMode == CursorMoveMode.SPACE) {
                            postLongPress(state, spaceLongPressMs)
                        } else if (spaceVoiceEnabled) {
                            postSpaceVoicePreStart(state)
                            postLongPress(state, spaceLongPressMs)
                        }
                    }
                    KeyAction.ENTER, KeyAction.SEND -> postLongPress(state, enterLongPressMs)
                    // 符号键没有长按动作，按下只等抬手时当普通点击提交
                    KeyAction.SYMBOLS -> Unit
                    else -> postLongPress(state, choiceLongPressMs)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (twoFingerPointers.isNotEmpty()) {
                    for (index in 0 until event.pointerCount) {
                        val p = twoFingerPointers[event.getPointerId(index)] ?: continue
                        p.x = event.getX(index)
                        p.y = event.getY(index)
                    }
                    if (twoFingerCursorActive) {
                        moveTwoFingerCursor()
                        return true
                    }
                    if (cursorMoveMode == CursorMoveMode.TWO_FINGER && twoFingerPointers.size >= 2 &&
                        !hasExclusiveGesture()
                    ) {
                        val iter = twoFingerPointers.values.iterator()
                        val p1 = iter.next()
                        val p2 = iter.next()
                        if (CursorMoveMode.startsTwoFingerSwipe(
                                dx1 = p1.x - p1.startX,
                                dy1 = p1.y - p1.startY,
                                dx2 = p2.x - p2.startX,
                                dy2 = p2.y - p2.startY,
                                minAvgPx = twoFingerSwipeStartPx,
                                minEachPx = twoFingerSwipeEachPx,
                            )
                        ) {
                            beginTwoFingerCursor()
                            return true
                        }
                    }
                }
                if (states.isEmpty() && gapPointers.isEmpty() && swallowedPointers.isEmpty()) return false
                // 一根手指都不归控制器管时放行，别让内部键的滑动（滑出取消、左滑清组字）断掉
                var owned = false
                for (index in 0 until event.pointerCount) {
                    val id = event.getPointerId(index)
                    if (states.containsKey(id) || gapPointers.containsKey(id) || swallowedPointers.contains(id)) {
                        owned = true
                        break
                    }
                }
                if (!owned) return false
                for (index in 0 until event.pointerCount) {
                    val id = event.getPointerId(index)
                    if (swallowedPointers.contains(id)) continue
                    val gap = gapPointers[id]
                    if (gap != null) {
                        updateGap(gap, event.getX(index), event.getY(index))
                        continue
                    }
                    val state = states[id] ?: continue
                    if (state.cancelled) continue
                    if (state.toolDrag) {
                        if (!state.toolDragActive) {
                            if (distance(state, event.getX(index), event.getY(index)) > touchSlop) {
                                cancelLongPress(state.id)
                            }
                            continue
                        }
                        // 多指时 raw 坐标只有第一根手指准，只跟单指拖
                        if (event.pointerCount == 1) {
                            val dx = event.rawX - state.lastRawX
                            val dy = event.rawY - state.lastRawY
                            if (dx != 0f || dy != 0f) {
                                state.lastRawX = event.rawX
                                state.lastRawY = event.rawY
                                callback.onFloatingDrag(dx, dy)
                            }
                        }
                        continue
                    }
                    if (state.canGlide) {
                        for (h in 0 until event.historySize) {
                            recordGlideSample(
                                state,
                                event.getHistoricalX(index, h),
                                event.getHistoricalY(index, h),
                                event.getHistoricalEventTime(h),
                            )
                        }
                        recordGlideSample(state, event.getX(index), event.getY(index), event.eventTime)
                    }
                    update(state, event.getX(index), event.getY(index))
                }
                // 同一个 MOVE 里的内部指针（退格、Shift、九键数字）也要走键盘自己的状态机，
                // 它只认自己 map 里的指针，不会重复处理控制器接管的那些
                keyboardView.onTouchEvent(event)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                twoFingerPointers.remove(pointerId)
                if (twoFingerCursorActive) {
                    swallowedPointers.remove(pointerId)
                    states.remove(pointerId)
                    if (event.actionMasked == MotionEvent.ACTION_UP || twoFingerPointers.isEmpty()) {
                        endTwoFingerCursor()
                    } else {
                        // 抬起一根手指时重定锚点，避免从双指中点切到单指坐标时跳格
                        twoFingerLastStepX = twoFingerAnchorX()
                    }
                    return true
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    twoFingerPointers.clear()
                }
                if (states.isEmpty() && gapPointers.isEmpty() && swallowedPointers.isEmpty()) return false
                if (swallowedPointers.remove(pointerId)) return true
                val gap = gapPointers.remove(pointerId)
                if (gap != null) {
                    if (gap.cursorSwipe) {
                        keyboardView.setCursorGlide(false)
                        callback.onCursorEnd()
                    }
                    return true
                }
                // 不是控制器接管的指针，抬手要放行给 KeyboardView，否则它停不掉按住重复
                val state = states.remove(pointerId) ?: return false
                keyboardView.onExternalKeyUp(state.id)
                if (state.toolDrag) {
                    cancelLongPress(state.id)
                    // 没进入拖动就当普通点击，工具条照常响应；被移光标作废掉的不再上屏
                    if (!state.toolDragActive && !state.cancelled) callback.onKeyTap(state.key.spec)
                    callback.onHighlight(states.values.lastOrNull()?.key)
                    return true
                }
                finish(state)
                callback.onHighlight(states.values.lastOrNull()?.key)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                val hadTwoFinger = twoFingerCursorActive
                if (hadTwoFinger) endTwoFingerCursor()
                twoFingerPointers.clear()
                if (!hadTwoFinger && states.isEmpty() && gapPointers.isEmpty() && swallowedPointers.isEmpty()) {
                    return false
                }
                // 内部指针（退格、Shift、九键数字）也要收到这次取消
                keyboardView.onTouchEvent(event)
                states.keys.forEach {
                    cancelLongPress(it)
                    val st = states[it]
                    if (st?.languagePickerActive == true) onLanguagePickerCancel?.invoke()
                    if (st?.spaceVoiceActive == true) {
                        callback.onSpaceVoiceCancel()
                    } else {
                        if (st?.spacePreStarted == true) callback.onSpaceVoiceCancelPreStart()
                        if (st?.longPressActive == true || st?.cursorSwipe == true) {
                            keyboardView.setCursorGlide(false)
                            callback.onCursorEnd()
                        }
                    }
                    keyboardView.cancelLongPressChoice(it)
                    keyboardView.onExternalKeyUp(it)
                }
                val hadGliding = states.values.any { it.gliding }
                states.clear()
                keyboardView.clearGlideTrail()
                if (hadGliding) callback.onGlideTypingCancel()
                gapPointers.values.forEach {
                    if (it.cursorSwipe) {
                        keyboardView.setCursorGlide(false)
                        callback.onCursorEnd()
                    }
                }
                gapPointers.clear()
                swallowedPointers.clear()
                callback.onHighlight(null)
                return true
            }
        }
        return false
    }

    private fun update(state: PointerState, x: Float, y: Float) {
        // 这一下点击已经作废，剩下的滑动不再判手势
        if (state.cancelled) return
        // 语言滑块打开后，手指上下滑动只用来换选语言
        if (state.languagePickerActive) {
            onLanguagePickerDrag?.invoke(x, y)
            return
        }
        // 长按气泡打开后横向拖动只用来换选，不再判 flick
        if (state.choiceActive) {
            keyboardView.dragLongPressChoice(state.id, x)
            return
        }
        // 长按空格已触发语音：只认上滑取消，禁止再切入横移移光标或其他滑动手势
        if (state.spaceVoiceActive) {
            val cancel = (state.downY - y) >= kotlin.math.max(state.key.height * 0.9f, 44f * density)
            if (cancel != state.spaceVoiceCancelPending) {
                state.spaceVoiceCancelPending = cancel
                callback.onSpaceVoiceCancelState(cancel)
            }
            return
        }
        // 已经在拖光标：后面的滑动全交给它
        if (state.cursorSwipe) {
            moveCursorBy(state, x)
            return
        }
        if (state.gliding) {
            keyboardView.updateGlideTrail(state.glidePoints)
            val metrics = state.metrics ?: keyboardView.currentMetrics()
            if (metrics != null) {
                val curKey = metrics.hitTest(x, y)
                val nowMs = android.os.SystemClock.uptimeMillis()
                val elapsed = nowMs - state.lastGlideDecodeAtMs
                val movedFromLast = kotlin.math.hypot(x - state.lastGlideDecodeX, y - state.lastGlideDecodeY)
                if ((curKey != state.lastGlideDecodeKey && elapsed >= 16L) ||
                    (movedFromLast >= state.key.width * 0.35f && elapsed >= 32L)
                ) {
                    state.lastGlideDecodeX = x
                    state.lastGlideDecodeY = y
                    state.lastGlideDecodeKey = curKey
                    state.lastGlideDecodeAtMs = nowMs
                    callback.onGlideTypingMove(state.glidePoints.toList(), metrics)
                }
            }
            return
        }
        if (state.canGlide && !state.longPressActive) {
            val movedDist = distance(state, x, y)
            if (movedDist > touchSlop) {
                cancelLongPress(state.id)
                state.moved = true
            }
            val metrics = state.metrics ?: keyboardView.currentMetrics()
            val minKeySpan = state.key.width.coerceAtMost(state.key.height) * 0.65f
            if (movedDist >= minKeySpan &&
                metrics != null &&
                metrics.hitTest(x, y) != state.key &&
                states.values.none { it.gliding } &&
                !(cursorMoveMode == CursorMoveMode.TWO_FINGER && twoFingerPointers.size >= 2)
            ) {
                state.gliding = true
                state.lastGlideDecodeX = x
                state.lastGlideDecodeY = y
                state.lastGlideDecodeKey = metrics.hitTest(x, y)
                state.lastGlideDecodeAtMs = android.os.SystemClock.uptimeMillis()
                cancelLongPress(state.id)
                keyboardView.onExternalKeyUp(state.id)
                states.values.filter { it !== state }.forEach { abortPointer(it) }
                callback.onHighlight(null)
                keyboardView.updateGlideTrail(state.glidePoints)
                callback.onGlideTypingStart()
                callback.onGlideTypingMove(state.glidePoints.toList(), metrics)
                return
            }
        }
        // 键盘上直接滑：横向滑过阈值就把这一下按键作废，改成移光标；长按语音已触发时禁用横移检测
        if (swipeGesturesEnabled && cursorMoveMode == CursorMoveMode.SWIPE && state.flickDirection == null &&
            !state.longPressActive && !anySpaceVoiceActive() && startsCursorSwipe(state, x, y)
        ) {
            // 已经有一根手指在拖光标：这一下直接作废，两指一起拖会走成两倍速
            if (anyCursorSwipe()) {
                abortPointer(state)
                return
            }
            beginCursorSwipe(state, x)
            moveCursorBy(state, x)
            return
        }
        val action = state.key.spec.action
        val spec = state.key.spec
        if (action == KeyAction.SPACE) {
            if (state.longPressActive) {
                moveCursorBy(state, x)
            } else if (distance(state, x, y) > touchSlop) {
                cancelLongPress(state.id)
                if (state.spacePreStarted) {
                    state.spacePreStarted = false
                    callback.onSpaceVoiceCancelPreStart()
                }
                state.moved = true
            }
        } else if (!swipeGesturesEnabled || (!spec.hasFlick && (action == KeyAction.SYMBOLS || action == KeyAction.ENTER ||
                action == KeyAction.SEND || action == KeyAction.COMMA))
        ) {
            if (distance(state, x, y) > touchSlop) {
                cancelLongPress(state.id)
                state.moved = true
            }
        } else {
            val dx = x - state.downX
            val dy = y - state.downY
            // 手指一滑动就不该再弹长按气泡，否则边滑边按满时长会打出标点
            if (distance(state, x, y) > touchSlop) cancelLongPress(state.id)
            // 触发后往反方向滑同样的距离，撤销这次快捷标点
            if (state.flickDirection != null) {
                val reverse = when (state.flickDirection) {
                    KeyFlick.UP -> y - state.flickLockY
                    KeyFlick.DOWN -> state.flickLockY - y
                    else -> 0f
                }
                if (reverse >= state.key.height * flickRatio) {
                    state.flickDirection = null
                    keyboardView.clearFlickBubble(state.id)
                }
                return
            }
            // 一次按下只定一次方向，回摆后不再改判；该方向没有上滑内容时不算滑动
            if (abs(dy) >= state.key.height * flickRatio && abs(dy) > abs(dx)) {
                state.flickDirection = when {
                    dy < 0f && spec.flicksUp -> KeyFlick.UP
                    dy > 0f && spec.flicksDown -> KeyFlick.DOWN
                    else -> null
                }
                state.flickDirection?.let { direction ->
                    state.moved = true
                    state.flickLockY = y
                    cancelLongPress(state.id)
                    keyboardView.showFlickBubble(
                        state.id,
                        state.key,
                        flickBubbleText?.invoke(state.key.spec, direction).orEmpty(),
                    )
                }
            } else if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                state.moved = true
            }
        }
        cancelIfLeftKey(state, x, y)
    }

    /**
     * 手指滑出这颗键就作废这一下点击。
     *
     * 只对长按要弹可选项的键生效（九键字母、笔画键上的数字）：它们按下不能先上屏，
     * 想长按却滑开时抬手不该再多打一个字符。
     * 26 键字母与空格 / 回车 / 逗号仍按抬手一律提交，那条路是为修丢字定下来的。
     */
    private fun cancelIfLeftKey(state: PointerState, x: Float, y: Float) {
        if (state.longPressActive || state.flickDirection != null || state.canGlide) return
        if (swipeGesturesEnabled || glideTypingEnabled) {
            if (state.key.spec.longPressOptions.isEmpty()) return
            val spec = state.key.spec
            val dy = y - state.downY
            // 这个方向的上滑 / 下滑要滑过一个键高才成立，途中离开键面不算滑走
            val pendingFlick = swipeGesturesEnabled && (if (dy < 0f) spec.flicksUp else spec.flicksDown)
            if (pendingFlick && abs(dy) > abs(x - state.downX)) return
        } else {
            // 键盘手写开启时：滑出当前键且移动超过一个键宽，先把这颗键的按下态与气泡收掉，
            // 免得还没滑够两键起笔就松手时误打出按下那颗键
            if (distance(state, x, y) < state.key.width.coerceAtMost(state.key.height)) return
        }
        val metrics = state.metrics ?: keyboardView.currentMetrics() ?: return
        if (metrics.hitTest(x, y) == state.key) return
        state.cancelled = true
        cancelLongPress(state.id)
        keyboardView.onExternalKeyMove(state.id, null, x, y)
        if (!swipeGesturesEnabled && !glideTypingEnabled) {
            keyboardView.onExternalKeyUp(state.id)
            callback.onHighlight(states.values.lastOrNull { !it.cancelled }?.key)
        }
    }

    private fun finish(state: PointerState) {
        cancelLongPress(state.id)
        if (state.gliding) {
            keyboardView.finishGlideTrail()
            val metrics = state.metrics ?: keyboardView.currentMetrics()
            if (metrics != null) {
                callback.onGlideTyping(state.glidePoints.toList(), metrics)
            }
            return
        }
        // 滑出键面的那一下已经作废
        if (state.cancelled) return
        // 这一下是拖光标：按键本身不上屏
        if (state.cursorSwipe) {
            keyboardView.setCursorGlide(false)
            callback.onCursorEnd()
            return
        }
        if (state.languagePickerActive) {
            onLanguagePickerCommit?.invoke()
            return
        }
        val spec = state.key.spec
        val flick = state.flickDirection
        if (flick != null) {
            deliverFlick(spec, flick)
            return
        }
        if (state.choiceActive) {
            // 气泡被重排清掉时补一次点击，不让这颗键彻底没有输出
            if (!keyboardView.finishLongPressChoice(state.id, commit = true)) callback.onKeyTap(spec)
            return
        }
        when (spec.action) {
            KeyAction.SPACE -> {
                if (state.spaceVoiceActive) {
                    if (state.spaceVoiceCancelPending) {
                        callback.onSpaceVoiceCancel()
                    } else {
                        callback.onSpaceVoiceStop()
                    }
                } else {
                    if (state.spacePreStarted) {
                        state.spacePreStarted = false
                        callback.onSpaceVoiceCancelPreStart()
                    }
                    if (state.longPressActive) {
                        keyboardView.setCursorGlide(false)
                        callback.onCursorEnd()
                        // 按住够久但光标一步没动，这次按下本来就是空格
                        if (!state.cursorMoved) callback.onKeyTap(spec)
                    } else {
                        callback.onKeyTap(spec)
                    }
                }
            }

            KeyAction.ENTER, KeyAction.SEND -> if (!state.enterLongPressed) callback.onKeyTap(spec)
            KeyAction.COMMA -> if (!state.commaLongPressed) callback.onKeyTap(spec)
            else -> callback.onKeyTap(spec)
        }
    }

    private fun moveCursorBy(state: PointerState, x: Float) {
        val steps = ((x - state.lastStepX) / cursorStepPx).toInt()
        if (steps == 0) return
        state.cursorMoved = true
        val direction = if (steps > 0) 1 else -1
        repeat(abs(steps).coerceAtMost(12)) { callback.onCursorStep(direction) }
        state.lastStepX += steps * cursorStepPx
        keyboardView.setCursorGlideFocus(direction)
    }

    /** 横向滑得比竖着多、也滑过一段距离，这一下就当「在键盘上滑着移光标」。 */
    private fun startsCursorSwipe(state: PointerState, x: Float, y: Float): Boolean =
        startsCursorSwipe(state.downX, state.downY, x, y)

    private fun startsCursorSwipe(downX: Float, downY: Float, x: Float, y: Float): Boolean {
        val dx = x - downX
        val dy = y - downY
        return abs(dx) > swipeStartPx && abs(dx) >= abs(dy) * 1.2f
    }

    /** 有没有指针已经在拖光标：有了就不再起第二份，免得两指一起滑走成两倍速。 */
    private fun anyCursorSwipe(): Boolean =
        twoFingerCursorActive || gapPointers.values.any { it.cursorSwipe } || states.values.any { it.cursorSwipe }

    /** 是否有指针正在长按空格语音输入：语音触发后禁用键盘横移移光标检测，避免状态条卡住。 */
    private fun anySpaceVoiceActive(): Boolean = states.values.any { it.spaceVoiceActive }

    /** 已有独占手势在跑（长按移光标/语音/语言滑块/气泡/拖悬浮键盘/滑行输入）时，双指滑动不再抢占。 */
    private fun hasExclusiveGesture(): Boolean =
        states.values.any {
            it.longPressActive || it.languagePickerActive || it.toolDragActive ||
                it.choiceActive || it.spaceVoiceActive || it.gliding
        }

    /** 落点在键盘区（排除顶部工具栏与全屏手写/语音占位区），包含键与键之间的缝隙。 */
    private fun isInKeyboardArea(metrics: KeyboardMetrics?, key: KeyRect?, y: Float): Boolean {
        if (key != null) {
            return !key.spec.isTool &&
                key.spec.action != KeyAction.HANDWRITING &&
                key.spec.action != KeyAction.VOICE_PAD
        }
        if (metrics == null) return false
        val toolBottom = metrics.keys.filter { it.spec.isTool }.maxOfOrNull { it.bottom } ?: 0f
        return y >= toolBottom
    }

    /** 双指移光标的参考横坐标：取追踪中指针的平均横坐标。 */
    private fun twoFingerAnchorX(): Float {
        if (twoFingerPointers.isEmpty()) return twoFingerLastStepX
        var sum = 0f
        var count = 0
        twoFingerPointers.values.forEach {
            sum += it.x
            count++
        }
        return sum / count
    }

    /** 双指在键盘区横向滑动达标：作废当前所有按键，切入移光标遮罩。 */
    private fun beginTwoFingerCursor() {
        twoFingerCursorActive = true
        twoFingerLastStepX = twoFingerAnchorX()
        states.values.forEach { abortPointer(it) }
        gapPointers.clear()
        keyboardView.cancelActivePointers()
        callback.onHighlight(null)
        keyboardView.setCursorGlide(true)
        callback.onCursorStart()
    }

    private fun moveTwoFingerCursor() {
        val x = twoFingerAnchorX()
        val steps = ((x - twoFingerLastStepX) / cursorStepPx).toInt()
        if (steps == 0) return
        val direction = if (steps > 0) 1 else -1
        repeat(abs(steps).coerceAtMost(12)) { callback.onCursorStep(direction) }
        twoFingerLastStepX += steps * cursorStepPx
        keyboardView.setCursorGlideFocus(direction)
    }

    private fun endTwoFingerCursor() {
        twoFingerCursorActive = false
        twoFingerPointers.clear()
        swallowedPointers.clear()
        states.clear()
        gapPointers.clear()
        keyboardView.setCursorGlide(false)
        callback.onCursorEnd()
        callback.onHighlight(null)
    }

    /** 空白处的指针：横向滑起来就把这一下当成拖光标，点一下什么都不做。 */
    private fun updateGap(gap: GapPointer, x: Float, y: Float) {
        if (!gap.cursorSwipe) {
            if (!startsCursorSwipe(gap.downX, gap.downY, x, y) || anyCursorSwipe() || anySpaceVoiceActive()) return
            gap.cursorSwipe = true
            gap.lastStepX = x
            states.values.forEach { abortPointer(it) }
            keyboardView.setCursorGlide(true)
            callback.onCursorStart()
        }
        val steps = ((x - gap.lastStepX) / cursorStepPx).toInt()
        if (steps == 0) return
        val direction = if (steps > 0) 1 else -1
        repeat(abs(steps).coerceAtMost(12)) { callback.onCursorStep(direction) }
        gap.lastStepX += steps * cursorStepPx
        keyboardView.setCursorGlideFocus(direction)
    }

    /**
     * 这一下按键作废，改成在键盘上拖光标。
     *
     * 按键的高亮气泡收掉、抬手指不提交；同一时刻按着的别的键一起作废，
     * 免得拖光标途中又打出一个字。
     */
    private fun beginCursorSwipe(state: PointerState, x: Float) {
        state.cursorSwipe = true
        state.cursorMoved = true
        // 从判出来的这一刻起算，前半段滑过的距离不再补成好几格
        state.lastStepX = x
        cancelLongPress(state.id)
        keyboardView.onExternalKeyUp(state.id)
        states.values.filter { it !== state }.forEach { abortPointer(it) }
        keyboardView.setCursorGlide(true)
        callback.onCursorStart()
    }

    /** 把这一下按键彻底作废：长按动作、气泡与高亮一起收尾，抬手也不再提交。 */
    private fun abortPointer(state: PointerState) {
        state.cancelled = true
        cancelLongPress(state.id)
        if (state.languagePickerActive) onLanguagePickerCancel?.invoke()
        if (state.spaceVoiceActive) {
            callback.onSpaceVoiceCancel()
        } else {
            if (state.spacePreStarted) {
                state.spacePreStarted = false
                callback.onSpaceVoiceCancelPreStart()
            }
            if (state.longPressActive) {
                keyboardView.setCursorGlide(false)
                callback.onCursorEnd()
            }
        }
        keyboardView.cancelLongPressChoice(state.id)
        keyboardView.onExternalKeyUp(state.id)
    }

    private fun postSpaceVoicePreStart(state: PointerState) {
        val runnable = Runnable {
            if (states[state.id] !== state || state.cancelled || state.moved) return@Runnable
            state.spacePreStarted = true
            callback.onSpaceVoicePreStart()
        }
        preStartRunnables[state.id] = runnable
        handler.postDelayed(runnable, spaceVoicePreStartMs)
    }

    private fun postLongPress(state: PointerState, delayMs: Long) {
        val runnable = Runnable {
            if (states[state.id] !== state) return@Runnable
            state.moved = true
            when (state.key.spec.action) {
                KeyAction.SPACE -> {
                    if (spaceVoiceEnabled && cursorMoveMode != CursorMoveMode.SPACE) {
                        state.spaceVoiceActive = true
                        state.longPressActive = true
                        callback.onSpaceVoiceStart()
                    } else {
                        state.longPressActive = true
                        keyboardView.setCursorGlide(true)
                        callback.onCursorStart()
                    }
                }

                KeyAction.ENTER, KeyAction.SEND -> {
                    state.enterLongPressed = true
                    callback.onEnterNewLine()
                    showLongPressHint(state)
                }

                KeyAction.COMMA -> {
                    state.commaLongPressed = true
                    onCommaLongPress?.invoke()
                }

                KeyAction.LANGUAGE -> {
                    state.languagePickerActive = true
                    onLanguagePickerOpen?.invoke(state.key)
                }

                else -> {
                    if (keyboardView.beginLongPressChoice(state.id, state.key)) {
                        state.choiceActive = true
                    }
                }
            }
        }
        longPressRunnables[state.id] = runnable
        handler.postDelayed(runnable, delayMs)
    }

    /** 长按已经生效时弹一枚气泡，抬手由 `onExternalKeyUp` 清掉。 */
    private fun showLongPressHint(state: PointerState) {
        val text = KeyBubbles.longPressHint(state.key.spec) ?: return
        keyboardView.showFlickBubble(state.id, state.key, text)
    }

    private fun postToolDragPress(state: PointerState) {
        val runnable = Runnable {
            if (states[state.id] !== state) return@Runnable
            state.moved = true
            state.toolDragActive = true
        }
        longPressRunnables[state.id] = runnable
        handler.postDelayed(runnable, toolDragPressMs)
    }

    private fun recordGlideSample(state: PointerState, x: Float, y: Float, timeMs: Long) {
        val last = state.glidePoints.lastOrNull()
        if (last != null) {
            val dx = x - last.x
            val dy = y - last.y
            if (dx * dx + dy * dy < (1.8f * density) * (1.8f * density)) return
        }
        state.glidePoints.add(GlidePoint(x, y, timeMs))
    }

    private fun distance(state: PointerState, x: Float, y: Float): Float {
        val dx = x - state.downX
        val dy = y - state.downY
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun isHandled(spec: KeySpec): Boolean {
        // 退格的三条手势（连删、清组字、上滑清空）与手写 / 语音占位键都在独立状态机里，不能抢过来
        if (spec.action == KeyAction.BACKSPACE || spec.action == KeyAction.HANDWRITING ||
            spec.action == KeyAction.VOICE_PAD
        ) {
            return false
        }
        if (glideTypingEnabled && GlideTrail.isGlideKey(spec, glideNineKeyMode)) return true
        // 键盘滑动移光标时每一颗键都要能滑起来，所以这时的按键一律等抬手才提交
        if (swipeGesturesEnabled && cursorMoveMode == CursorMoveMode.SWIPE) return true
        return when (spec.action) {
            KeyAction.SPACE, KeyAction.SYMBOLS, KeyAction.ENTER, KeyAction.SEND, KeyAction.LANGUAGE -> true
            KeyAction.COMMA -> spec.badgeIcon != null || (swipeGesturesEnabled && spec.hasFlick)
            // 有长按可选项或大小写长按气泡的键也要接管：按下不能先上屏，
            // 否则长按弹出的气泡晚了一步，已经多打了一个字符
            else -> (swipeGesturesEnabled && spec.hasFlick) ||
                spec.longPressOptions.isNotEmpty() ||
                KeyBubbles.longPress(spec).isNotEmpty()
        }
    }

    /** 这颗键上滑或下滑有东西可给。 */
    private val KeySpec.hasFlick: Boolean
        get() = flicksUp || flicksDown

    /** 上滑有内容：文本或动作。 */
    private val KeySpec.flicksUp: Boolean
        get() = swipeUp.isNotEmpty() || swipeUpAction != null

    /** 下滑有内容：文本或动作。 */
    private val KeySpec.flicksDown: Boolean
        get() = swipeDown.isNotEmpty() || swipeDownAction != null

    /** 手势触发后交给服务：有动作就走动作，否则提交那段文本。 */
    private fun deliverFlick(spec: KeySpec, direction: KeyFlick) {
        val action = if (direction == KeyFlick.UP) spec.swipeUpAction else spec.swipeDownAction
        if (action != null) {
            callback.onKeyTap(spec.copy(action = action))
            return
        }
        callback.onFlickKey(spec, direction)
    }

    private fun cancelLongPress(pointerId: Int) {
        longPressRunnables.remove(pointerId)?.let { handler.removeCallbacks(it) }
        preStartRunnables.remove(pointerId)?.let { handler.removeCallbacks(it) }
    }
}
