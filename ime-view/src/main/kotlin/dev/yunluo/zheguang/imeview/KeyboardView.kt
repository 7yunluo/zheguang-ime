// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import dev.yunluo.zheguang.core.AdaptiveHitContext
import dev.yunluo.zheguang.core.BackspaceSpeed
import dev.yunluo.zheguang.core.BackspaceSwipe
import dev.yunluo.zheguang.core.GlidePoint
import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyBubbleCell
import dev.yunluo.zheguang.core.KeyBubbleKind
import dev.yunluo.zheguang.core.KeyBubbles
import dev.yunluo.zheguang.core.KeyIcon
import dev.yunluo.zheguang.core.KeyFlick
import dev.yunluo.zheguang.core.KeyMotionEffect
import dev.yunluo.zheguang.core.KeyMotionState
import dev.yunluo.zheguang.core.KeyAppearance
import dev.yunluo.zheguang.core.KeyRect
import dev.yunluo.zheguang.core.KeySpec
import dev.yunluo.zheguang.core.KeyStyleIds
import dev.yunluo.zheguang.core.isStroke
import dev.yunluo.zheguang.core.KeyboardBackgroundImage
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardEffectController
import dev.yunluo.zheguang.core.KeyboardMetrics
import dev.yunluo.zheguang.core.ThemeTokens
import dev.yunluo.zheguang.core.ToolBarShortcuts
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 键盘键区，负责绘制、触摸分发与按键特效。 */
class KeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** 按键事件回调。 */
    interface KeyListener {
        fun onKey(spec: KeySpec)
        fun onKeyReleased(spec: KeySpec) {}
        fun onKeyFlick(spec: KeySpec, direction: KeyFlick) {}

        /** 退格键向左滑，清空当前预编辑。 */
        fun onClearPreedit() {}

        /** 退格键左滑快速删除，[steps] 是这一次新滑出来的字数。 */
        fun onBackspaceFastDelete(steps: Int) {}
    }

    var listener: KeyListener? = null

    /** 手指按下的瞬间回调，音效与震动挂这里（抬手才提交的 flick 键也靠它拿即时反馈）。 */
    var onPressFeedback: ((KeySpec) -> Unit)? = null

    /** 手指按下时的落点，参数是按下的键与落点在键内的相对位置（0..1）。 */
    var onKeyTouch: ((KeyRect, Float, Float) -> Unit)? = null

    /** 手指按下时相对键中心的归一化偏移 `(dx, dy)`（范围约 -0.5..+0.5），供自适应热区在线更新用。 */
    var onKeyTouchOffset: ((KeyRect, Float, Float) -> Unit)? = null

    /** 动态热区命中上下文提供器；为 null 时走纯静态几何命中。 */
    var adaptiveHitContextProvider: (() -> AdaptiveHitContext?)? = null

    /** 按下按键时在键上方弹出字符气泡。 */
    var keyPreviewEnabled: Boolean = true
        set(value) {
            field = value
            if (!value) clearKeyPreviews()
        }

    /** 退格键左滑清空组字。 */
    var backspaceClearPreeditEnabled: Boolean = true

    /** 退格键左滑快速删除：按滑动距离连续删。 */
    var backspaceFastDeleteEnabled: Boolean = true

    /** 组字气泡里有没有内容，有内容时左滑按清空组字处理。 */
    var preeditContentProvider: (() -> Boolean)? = null

    /** 长按退格连删的间隔，毫秒。 */
    var backspaceRepeatIntervalMs: Long = BackspaceSpeed.DEFAULT_INTERVAL_MS.toLong()

    /** 长按退格连删一路删到输入框；关掉后长按只把组字删完就停手。 */
    var backspaceContinuousDelete: Boolean = false

    /** 按住退格上滑清空整个输入框、下滑撤销。 */
    var backspaceQuickClear: Boolean = false

    /** 上滑 / 下滑触发快速清空要滑过几个键高。 */
    var quickClearRatio: Float = 1f

    /**
     * 所有键都等抬手才提交（手写全键盘用）。
     *
     * 手写画板铺满整个键盘时触摸先经过画板，滑动起来要把这一下按键作废，
     * 按下就提交的键提前打出一个字符就收不回来了。
     */
    var deferKeyCommit: Boolean = false

    /** 退格的按住连删已经在跑：手写画板据此把滑动让回按键。 */
    val repeatDeleting: Boolean get() = repeatPointerId != null

    /** 退格正被按住（还没抬手）：候选栏可见性重排要让到这一下松手之后。 */
    fun backspaceHeld(): Boolean = pointers.values.any { it.key.spec.action == KeyAction.BACKSPACE }

    /** 长按气泡里选中的一格。 */
    var onBubbleChoice: ((KeySpec, KeyBubbleCell) -> Unit)? = null

    /** 当前皮肤。 */
    var skin: KeyboardSkin = KeyboardSkin.darkGlass()
        private set

    /** 特效总开关。 */
    var effectsEnabled: Boolean = true
        set(value) {
            field = value
            if (!value) resetEffects()
            invalidate()
        }

    /** 逐项特效开关。 */
    var effectOptions: KeyEffectOptions = KeyEffectOptions()
        private set

    /** 个性化键盘颜色/按键颜色/按键动作特效配置。 */
    var effectConfig: KeyboardEffectConfig = KeyboardEffectConfig()
        private set

    private val effectController = KeyboardEffectController()
    private val effectRenderer = KeyboardEffectRenderer()
    private val boardEffectRect = RectF()
    private val keyEffectRect = RectF()
    private val previewRect = RectF()
    private val fmCache = Paint.FontMetrics()

    /** 抬手时按下的那个键的上一帧重绘区域。 */
    private val pointerDirty = Rect()

    /** 每个键的特效标识，下标与当前布局的键一一对应。 */
    private var keyIds: Array<String> = emptyArray()

    /** 每个键的外观标识，用来查逐键定制的边框、底色与贴图。 */
    private var keyStyleIds: Array<String> = emptyArray()

    /** 贴图文件名的解析回调，由输入法服务挂上去。 */
    var stickerProvider: ((String) -> Drawable?)? = null

    /** 需要高亮成「已选中」的键位标识，键是 KeyStyleIds.of 的结果。 */
    var selectedKeyIds: Set<String> = emptySet()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 九键左列标点条要画的标点，按占位键出现顺序取；空表时不画这一列。 */
    var punctMarks: List<String> = emptyList()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 标点占位键换成文本键后的声明，按标点缓存。 */
    private val punctSpecs = HashMap<String, KeySpec>()
    private val keyIdSpecs = ArrayList<KeySpec>()
    private var keyIdSplit = false
    private var keyIdSplitCenter = 0f

    /** 按对象身份查特效标识，供外部手势控制器传来的键使用。 */
    private val keyIdByRect = IdentityHashMap<KeyRect, String>()

    /** 语言键「中/英」的排版结果，按按键声明缓存。 */
    private val languageLabels = HashMap<KeySpec, LanguageLabelCache>()

    /** 上一帧是否还有按键动作变换在播，用于跳过不需要的动作查询。 */
    private var motionCarried = false

    /** 外部手势控制器（如 26 键/空格/符滑动控制器）托管的按下指针。 */
    private val externalPointers = LinkedHashMap<Int, ExternalPointer>()

    /** 按下指示气泡，按 pointerId 挂。 */
    private val keyPreviews = LinkedHashMap<Int, KeyPreview>()

    /** 当前打开的长按选择气泡。 */
    private var longPressChoice: LongPressChoice? = null

    /** 快捷标点的提示气泡。 */
    private var flickBubble: FlickBubble? = null

    private var targetMetrics: KeyboardMetrics? = null
    private var liveMetrics: KeyboardMetrics? = null
    private var morphAnimator: ValueAnimator? = null

    /** 动画期间复用的键位列表。 */
    private val tweenKeys = ArrayList<KeyRect>()

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    /** 没设自定义字体时的三套默认字体。 */
    private val defaultTextTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val defaultHintTypeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val defaultPopupTypeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

    /** 退格键左滑多远算清空预编辑。 */
    private val clearPreeditSlop = max(24f * density, touchSlop * 1.5f)

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backgroundImagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val backgroundImageRect = RectF()
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val flickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glideArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glideArrowPath = Path()
    private val glideTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glideTrailPoints = ArrayList<GlidePoint>(64)
    private var glideTrailReleaseAtMs = 0L

    /** 移光标遮罩的不透明度，0 为完全不显示。 */
    private var cursorGlideAlpha = 0f
    private var cursorGlideTarget = 0f
    private var cursorGlideAnimator: ValueAnimator? = null

    /** 上一次移动光标的方向：-1 左、1 右、0 没有。 */
    private var glideArrowFocus = 0
    private var glideFocusAtMs = 0L
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val rect = RectF()
    private val path = Path()
    private val stickerPath = Path()
    private val stickerOverhang = RectF()

    /** 贴图 Drawable 缓存，按文件名存。 */
    private val stickerCache = HashMap<String, Drawable>()

    private val pointers = LinkedHashMap<Int, PointerState>()
    private val pressVisuals = LinkedHashMap<Int, PressVisual>()
    private val ripples = ArrayList<Ripple>()

    private val handler = Handler(Looper.getMainLooper())
    /** 长按连删时问一句「还有字可删吗」；返回 false 就不给反馈。 */
    var repeatHasContentProvider: (() -> Boolean)? = null
    private var repeatRunnable: Runnable? = null
    private var repeatPointerId: Int? = null

    private val repeatDelayMs: Long
        get() = BackspaceSpeed.repeatDelayMs(ViewConfiguration.getLongPressTimeout().toLong())

    /** 这一次按住退格时组字气泡里有内容：关掉「连续删除」时，连删删到气泡空掉就停手。 */
    private var repeatStartedWithPreedit = false

    private val keyIcons: Map<KeyIcon, Drawable?> by lazy {
        KeyIcon.values().associateWith { icon ->
            val res = KeyIconRes.of(icon)
            if (res == 0) null else loadIcon(res)
        }
    }

    private val spaceMicIcon: Drawable? by lazy { loadIcon(R.drawable.ic_mic) }

    /** 开启长按空格语音输入时，在空格键横条上方叠一个灰色麦克风提示图标。 */
    var spaceVoiceBadgeEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private class PointerState(
        val pointerId: Int,
        val key: KeyRect,
        val keyId: String,
        val downX: Float,
        val downY: Float,
        val flickEnabled: Boolean,
        val deferred: Boolean,
        val metrics: KeyboardMetrics,
        /** 按下那一刻的时间，重排后按它算长按还差多久。 */
        val downAt: Long = SystemClock.uptimeMillis(),
    ) {
        var moved = false
        var inside = true
        var cancelled = false
        var longPressed = false
        var flick: KeyFlick? = null

        /** 这次 flick 留在抬手时才提交（退格清空 / 撤销），气泡能一直显示到松手。 */
        var flickOnRelease = false

        /** 判定出 flick 时的手指纵坐标，用来量反方向撤回的距离。 */
        var flickLockY = 0f
        var preeditCleared = false

        /** 这一下左滑清空组字，不连续删除。 */
        var clearPreeditOnly = false

        /** 左滑快速删除已经滑出来的字数。 */
        var fastDeleteUnits = 0

        /** 按住连删已经删过至少一下。 */
        var repeatFired = false
        var longPressRunnable: Runnable? = null

        /** 布局重排后把进行中的手势与状态迁到新键位上，不丢 `clearPreeditOnly` 等标记。 */
        fun rebind(newKey: KeyRect, newKeyId: String, newMetrics: KeyboardMetrics): PointerState =
            PointerState(
                pointerId = pointerId,
                key = newKey,
                keyId = newKeyId,
                downX = downX,
                downY = downY,
                flickEnabled = flickEnabled,
                deferred = deferred,
                metrics = newMetrics,
                downAt = downAt,
            ).also { copy ->
                copy.moved = moved
                copy.inside = inside
                copy.cancelled = cancelled
                copy.longPressed = longPressed
                copy.flick = flick
                copy.flickOnRelease = flickOnRelease
                copy.flickLockY = flickLockY
                copy.preeditCleared = preeditCleared
                copy.clearPreeditOnly = clearPreeditOnly
                copy.fastDeleteUnits = fastDeleteUnits
                copy.repeatFired = repeatFired
            }
    }

    /** 外部手势控制器托管的按下指针。 */
    private class ExternalPointer(val keyId: String)

    private class PressVisual(
        val key: KeyRect,
        val downX: Float,
        val downY: Float,
    ) {
        var progress = 0f
        var released = false
        var animator: ValueAnimator? = null

        /** 上一帧重绘过的区域。 */
        val dirty = Rect()
    }

    private class Ripple(
        val key: KeyRect,
        val x: Float,
        val y: Float,
    ) {
        var progress = 0f
        var animator: ValueAnimator? = null

        /** 上一帧重绘过的区域。 */
        val dirty = Rect()
    }

    /** 键上方弹出的字符指示气泡。 */
    private class KeyPreview(val key: KeyRect, val label: String) {
        var progress = 0f
        var animator: ValueAnimator? = null

        /** 上一帧重绘过的区域。 */
        val dirty = Rect()
    }

    /** 语言键的排版缓存，键宽变化时重算宽度。 */
    private class LanguageLabelCache(val texts: List<String>, val activeIndex: Int) {
        var width = Float.NaN
        var widths = FloatArray(0)
        var total = 0f
        var activeSize = 0f
    }

    /** 长按弹出的选择气泡，格子已按槽位排好。 */
    private class LongPressChoice(
        val pointerId: Int,
        val key: KeyRect,
        val cells: List<KeyBubbleCell>,
        var slot: Int,
        val left: Float,
        val top: Float,
        val cellWidth: Float,
        val height: Float,
    )

    /** 快捷标点的提示气泡，只有一格，位置固定。 */
    private class FlickBubble(
        val pointerId: Int,
        val cells: List<KeyBubbleCell>,
        val left: Float,
        val top: Float,
        val width: Float,
    )

    /** 切换皮肤。 */
    fun setSkin(value: KeyboardSkin) {
        if (skin == value) return
        skin = value
        languageLabels.clear()
        applySkinFont()
        resetEffects()
        invalidate()
    }

    /** 贴图换过以后清缓存，重新按文件名解析 Drawable。 */
    fun clearStickerCache() {
        stickerCache.clear()
        invalidate()
    }

    /** 键面字体跟着皮肤走，没设就回落默认字体。 */
    private fun applySkinFont() {
        val typeface = skin.typeface()
        textPaint.typeface = typeface ?: defaultTextTypeface
        hintPaint.typeface = typeface ?: defaultHintTypeface
        popupTextPaint.typeface = typeface ?: defaultPopupTypeface
    }

    /** 按文件名取贴图，取不到就返回 null。 */
    private fun stickerDrawable(name: String): Drawable? {
        stickerCache[name]?.let { return it }
        val drawable = stickerProvider?.invoke(name) ?: return null
        stickerCache[name] = drawable
        return drawable
    }

    /** 切换配色，同时套用默认皮肤参数。 */
    fun setTheme(value: ThemeTokens) {
        setSkin(value.toKeyboardSkin())
    }

    /** 设置逐项特效开关。 */
    fun setEffectOptions(value: KeyEffectOptions) {
        if (effectOptions == value) return
        effectOptions = value
        if (!effectsEnabled) resetEffects()
        invalidate()
    }

    /** 设置键盘颜色特效、按键颜色特效与按键动作特效。 */
    fun setEffectConfig(value: KeyboardEffectConfig) {
        if (effectConfig == value) return
        effectConfig = value
        effectController.config = value
        if (!value.enabled) {
            effectController.clear()
        }
        invalidate()
    }

    /** 供外部手势控制器（26 键/空格/符号滑动）通知按下，触发同样的按键高亮与特效。 */
    fun onExternalKeyDown(pointerId: Int, key: KeyRect, x: Float, y: Float) {
        notifyKeyTouch(key, x, y)
        val keyId = keyIdOf(key)
        externalPointers[pointerId] = ExternalPointer(keyId)
        triggerKeyEffectDown(key, x, y, keyId)
        startKeyPreview(pointerId, key)
        // 按下动画与内部状态机那边同一套，手势控制器接管的键看起来才和别的键一样
        runCatching { startPressVisual(pointerId, key, x, y) }
        invalidate()
    }

    private fun notifyKeyTouch(key: KeyRect, x: Float, y: Float) {
        if (key.width <= 0f || key.height <= 0f) return
        val fx = (x - key.left) / key.width
        val fy = (y - key.top) / key.height
        onKeyTouch?.invoke(key, fx, fy)
        onKeyTouchOffset?.invoke(key, fx - 0.5f, fy - 0.5f)
    }

    /** 供外部手势控制器通知移动或高亮切换。 */
    fun onExternalKeyMove(pointerId: Int, key: KeyRect?, x: Float, y: Float) {
        val prev = externalPointers[pointerId]
        val nextId = if (key != null) keyIdOf(key) else null
        if (prev != null && nextId != null && prev.keyId == nextId) return
        if (prev == null && key == null) return
        if (prev != null) {
            triggerKeyEffectUp(prev.keyId)
        }
        if (key != null && nextId != null) {
            externalPointers[pointerId] = ExternalPointer(nextId)
            triggerKeyEffectDown(key, x, y, nextId)
        } else {
            externalPointers.remove(pointerId)
        }
        invalidate()
    }

    /** 供外部手势控制器通知抬手或取消。 */
    fun onExternalKeyUp(pointerId: Int) {
        clearFlickBubble(pointerId)
        releaseVisual(pointerId)
        val prev = externalPointers.remove(pointerId)
        if (prev != null) {
            triggerKeyEffectUp(prev.keyId)
        }
        releaseKeyPreview(pointerId)
        invalidate()
    }

    /** 取消视图内部所有进行中的按键（不提交字符、停掉退格连删与高亮），供双指移光标等接管手势时调用。 */
    fun cancelActivePointers() {
        if (pointers.isEmpty()) return
        pointers.keys.toList().forEach { finishPointer(it, commit = false) }
    }

    /**
     * 弹出长按选择气泡：大写、快捷标点、小写。
     *
     * 默认选中快捷标点，被选中的格子压在键的正上方；贴边时整块气泡夹回屏内，
     * 格子顺序跟着转，保证选中的那格仍在手指下面。
     *
     * @return 这个键没有可选项时返回 false
     */
    fun beginLongPressChoice(pointerId: Int, key: KeyRect): Boolean {
        val cells = KeyBubbles.longPress(key.spec)
        if (cells.isEmpty()) return false
        releaseKeyPreview(pointerId)

        val margin = 6f * density
        // 尺寸固定，各键盘、各行都一样大
        val cellWidth = min(40f * density, (width - margin * 2f) / cells.size)
        val bubbleWidth = cellWidth * cells.size
        val keyCenter = (key.left + key.right) / 2f
        val left = (keyCenter - bubbleWidth / 2f)
            .coerceIn(margin, max(width - margin - bubbleWidth, margin))
        val anchorSlot = ((keyCenter - left) / cellWidth - 0.5f).roundToInt()
            .coerceIn(0, cells.size - 1)

        val defaultIndex = KeyBubbles.defaultIndex(cells)
        val rest = cells.filterIndexed { index, _ -> index != defaultIndex }
        var next = 0
        val order = ArrayList<KeyBubbleCell>(cells.size)
        for (slot in cells.indices) {
            order += if (slot == anchorSlot) cells[defaultIndex] else rest[next++]
        }

        val gap = 4f * density
        val height = 46f * density
        val top = (key.top - gap - height).coerceAtLeast(2f * density)

        longPressChoice = LongPressChoice(
            pointerId = pointerId,
            key = key,
            cells = order,
            slot = anchorSlot,
            left = left,
            top = top,
            cellWidth = cellWidth,
            height = height,
        )
        invalidate()
        return true
    }

    /** 长按气泡跟着手指横向移动换选。 */
    fun dragLongPressChoice(pointerId: Int, x: Float) {
        val choice = longPressChoice ?: return
        if (choice.pointerId != pointerId) return
        val slot = ((x - choice.left) / choice.cellWidth).toInt().coerceIn(0, choice.cells.size - 1)
        if (slot == choice.slot) return
        choice.slot = slot
        invalidate()
    }

    /** 抬手结束长按气泡；commit 为 true 时把选中的内容交给 onBubbleChoice。 */
    fun finishLongPressChoice(pointerId: Int, commit: Boolean): Boolean {
        val choice = longPressChoice ?: return false
        if (choice.pointerId != pointerId) return false
        longPressChoice = null
        invalidate()
        if (!commit) return true
        val cell = choice.cells.getOrNull(choice.slot) ?: return true
        onBubbleChoice?.invoke(choice.key.spec, cell)
        return true
    }

    /** 取消长按气泡，不提交任何内容。 */
    fun cancelLongPressChoice(pointerId: Int) {
        val choice = longPressChoice ?: return
        if (choice.pointerId != pointerId) return
        longPressChoice = null
        invalidate()
    }

    /** 识别到快捷标点时弹出提示气泡，内容就是将要上屏的标点，位置与长按气泡一致。 */
    fun showFlickBubble(
        pointerId: Int,
        key: KeyRect,
        text: String,
        widthDp: Float = FLICK_BUBBLE_WIDTH_DP,
    ) {
        if (text.isEmpty()) return
        releaseKeyPreview(pointerId)
        // 与长按气泡同一套尺寸和定位：居中于键、压在键的上方
        val margin = 6f * density
        val cellWidth = min(widthDp * density, width - margin * 2f)
        val height = FLICK_BUBBLE_HEIGHT_DP * density
        val keyCenter = (key.left + key.right) / 2f
        val left = (keyCenter - cellWidth / 2f)
            .coerceIn(margin, max(width - margin - cellWidth, margin))
        val gap = 4f * density
        val top = (key.top - gap - height).coerceAtLeast(2f * density)
        flickBubble = FlickBubble(
            pointerId,
            listOf(KeyBubbleCell(KeyBubbleKind.PUNCTUATION, text)),
            left,
            top,
            cellWidth,
        )
        invalidate()
    }

    /** 收起标点气泡。 */
    fun clearFlickBubble(pointerId: Int) {
        val bubble = flickBubble ?: return
        if (bubble.pointerId != pointerId) return
        flickBubble = null
        invalidate()
    }

    /** 按键的特效标识，优先查预生成表。 */
    private fun keyIdOf(key: KeyRect): String {
        keyIdByRect[key]?.let { return it }
        val metrics = liveMetrics ?: targetMetrics
        return effectIdOf(key, metrics?.isSplit == true, metrics?.splitCenterPx ?: 0f)
    }

    private fun effectIdOf(key: KeyRect, isSplit: Boolean, splitCenterPx: Float): String {
        val side = if (isSplit && key.left >= splitCenterPx) "R" else "L"
        val token = key.spec.text.lowercase().ifEmpty { key.spec.label }
        return "${key.spec.action.name}:$token:$side"
    }

    /** 按下标取特效标识，键声明表对不上时才现算。 */
    private fun keyIdAt(index: Int, key: KeyRect): String =
        if (index >= 0 && index < keyIds.size) keyIds[index] else keyIdOf(key)

    /** 按下标取外观标识，键声明表对不上时才现算。 */
    private fun keyStyleIdAt(index: Int, key: KeyRect): String =
        if (index >= 0 && index < keyStyleIds.size) keyStyleIds[index] else KeyStyleIds.of(key.spec)

    /** 按当前布局重建特效标识表，键声明没变时直接复用。 */
    private fun rebuildKeyIds(metrics: KeyboardMetrics) {
        val keys = metrics.keys
        val same = keyIds.size == keys.size &&
            keyIdSpecs.size == keys.size &&
            keyIdSplit == metrics.isSplit &&
            keyIdSplitCenter == metrics.splitCenterPx &&
            keys.indices.all { keyIdSpecs[it] === keys[it].spec }
        if (!same) {
            keyIdSpecs.clear()
            val ids = Array(keys.size) { "" }
            val styleIds = Array(keys.size) { "" }
            for (index in keys.indices) {
                keyIdSpecs += keys[index].spec
                ids[index] = effectIdOf(keys[index], metrics.isSplit, metrics.splitCenterPx)
                styleIds[index] = KeyStyleIds.of(keys[index].spec)
            }
            keyIds = ids
            keyStyleIds = styleIds
            keyIdSplit = metrics.isSplit
            keyIdSplitCenter = metrics.splitCenterPx
        }
        keyIdByRect.clear()
        for (index in keys.indices) {
            keyIdByRect[keys[index]] = keyIds[index]
        }
    }

    private fun triggerKeyEffectDown(key: KeyRect, x: Float, y: Float, keyId: String) {
        // 工具条与两种占位键没有键面，不触发按键特效
        if (key.spec.isTool || key.spec.action == KeyAction.QUICK_PUNCT ||
            key.spec.action == KeyAction.HANDWRITING || key.spec.action == KeyAction.VOICE_PAD
        ) {
            return
        }
        if (!effectsEnabled || !effectConfig.enabled) return
        val cx = (key.left + key.right) * 0.5f
        val cy = (key.top + key.bottom) * 0.5f
        val tx = x.coerceIn(key.left, key.right)
        val ty = y.coerceIn(key.top, key.bottom)
        effectController.onKeyDown(
            keyId = keyId,
            keyCenterX = cx,
            keyCenterY = cy,
            touchX = tx,
            touchY = ty,
            keyWidth = key.width,
            keyHeight = key.height,
            themePrimary = skin.candidateHighlight,
            nowMs = SystemClock.uptimeMillis(),
        )
    }

    private fun triggerKeyEffectUp(keyId: String) {
        effectController.onKeyUp(keyId)
    }

    /** 更新键盘布局，animate 为 false 时立即跳到位。 */
    fun setMetrics(value: KeyboardMetrics, animate: Boolean = true) {
        val previous = targetMetrics
        if (previous === value && (animate || morphAnimator == null)) return
        // 只有 label / active 变化、矩形完全没变时不必重排也不必起动画，更不要打断进行中的按压
        if (previous != null && sameGeometry(previous, value)) {
            // 上一次 morph 还没跑完，它结束时会把旧布局写回 liveMetrics
            morphAnimator?.cancel()
            morphAnimator = null
            targetMetrics = value
            liveMetrics = value
            rebuildKeyIds(value)
            languageLabels.clear()
            invalidate()
            return
        }
        // 按住连删的退格要在重排之后接着删下去，先把这颗指针记下来
        val repeatHold = captureRepeatHold()
        targetMetrics = value
        rebuildKeyIds(value)
        languageLabels.clear()
        resetPressState()
        morphAnimator?.cancel()
        morphAnimator = null
        if (animate && previous != null && canTween(previous, value)) {
            liveMetrics = previous
            startMorph(previous, value)
        } else {
            liveMetrics = value
        }
        restoreRepeatHold(repeatHold, value)
        requestLayout()
        invalidate()
    }

    /** 重排前记下的连删指针状态。 */
    private class RepeatHold(val state: PointerState)

    /** 正在连删的那颗退格指针；没有连删、手指已经滑开或正在判外滑手势时返回 null。 */
    private fun captureRepeatHold(): RepeatHold? {
        val pointerId = repeatPointerId ?: return null
        val state = pointers[pointerId] ?: return null
        if (state.key.spec.action != KeyAction.BACKSPACE) return null
        if (state.moved || state.cancelled || state.flick != null || state.flickOnRelease) return null
        return RepeatHold(state)
    }

    /** 把连删接着装回去：新布局下手指仍落在退格键上就继续删，落不到就收手。 */
    private fun restoreRepeatHold(hold: RepeatHold?, metrics: KeyboardMetrics) {
        if (hold == null) return
        val key = metrics.hitTest(hold.state.downX, hold.state.downY) ?: return
        if (key.spec.action != KeyAction.BACKSPACE) return
        val state = hold.state.rebind(key, keyIdOf(key), metrics)
        pointers[state.pointerId] = state
        runCatching { startPressVisual(state.pointerId, key, state.downX, state.downY) }
        // 已经连删过的按连删间隔接着删；还没到长按的轻点只补上剩下的长按时长，重排不会让它变成连删
        val delayMs = BackspaceSpeed.restoreRepeatDelayMs(
            fired = state.repeatFired,
            downAtMs = state.downAt,
            nowMs = SystemClock.uptimeMillis(),
            initialDelayMs = repeatDelayMs,
            repeatIntervalMs = backspaceRepeatIntervalMs,
        )
        startRepeat(state.pointerId, key.spec, delayMs)
    }

    /** 两套布局的键矩形与整体尺寸是否完全一致。 */
    private fun sameGeometry(a: KeyboardMetrics, b: KeyboardMetrics): Boolean {
        if (a.keys.size != b.keys.size) return false
        if (a.totalHeight != b.totalHeight) return false
        if (a.candidateBarHeight != b.candidateBarHeight) return false
        if (a.splitGap != b.splitGap) return false
        if (a.splitCenterPx != b.splitCenterPx) return false
        if (a.hitExpansionPx != b.hitExpansionPx) return false
        for (index in a.keys.indices) {
            val x = a.keys[index]
            val y = b.keys[index]
            if (x.left != y.left || x.top != y.top || x.right != y.right || x.bottom != y.bottom) return false
        }
        return true
    }

    /** 当前目标布局。 */
    fun currentMetrics(): KeyboardMetrics? = targetMetrics

    private fun canTween(from: KeyboardMetrics, to: KeyboardMetrics): Boolean {
        if (from.keys.size != to.keys.size) return false
        return from.keys.indices.all { from.keys[it].spec.action == to.keys[it].spec.action }
    }

    private fun startMorph(from: KeyboardMetrics, to: KeyboardMetrics) {
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MORPH_DURATION_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { animation ->
                val fraction = animation.animatedValue as Float
                liveMetrics = interpolateMetrics(from, to, fraction)
                invalidate()
            }
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                liveMetrics = to
                invalidate()
            }
        })
        morphAnimator = animator
        animator.start()
    }

    private fun interpolateMetrics(from: KeyboardMetrics, to: KeyboardMetrics, fraction: Float): KeyboardMetrics {
        val count = to.keys.size
        // 键位列表在动画期间复用；有手指按着时另起一份，避免改动命中测试用的数据
        val reuse = pointers.isEmpty() && externalPointers.isEmpty()
        val keys: ArrayList<KeyRect>
        if (reuse) {
            if (tweenKeys.size != count) {
                tweenKeys.clear()
                for (index in 0 until count) tweenKeys += to.keys[index]
            }
            keys = tweenKeys
        } else {
            keys = ArrayList<KeyRect>(count)
        }
        for (index in 0 until count) {
            val start = from.keys[index]
            val target = to.keys[index]
            val frame = KeyRect(
                target.spec,
                lerp(start.left, target.left, fraction),
                lerp(start.top, target.top, fraction),
                lerp(start.right, target.right, fraction),
                lerp(start.bottom, target.bottom, fraction),
            )
            if (index < keys.size) keys[index] = frame else keys += frame
        }
        return KeyboardMetrics(
            keys = keys,
            candidateBarHeight = lerp(from.candidateBarHeight, to.candidateBarHeight, fraction),
            totalHeight = lerp(from.totalHeight, to.totalHeight, fraction),
            splitGap = lerp(from.splitGap, to.splitGap, fraction),
            splitCenterPx = lerp(from.splitCenterPx, to.splitCenterPx, fraction),
            hitExpansionPx = lerp(from.hitExpansionPx, to.hitExpansionPx, fraction),
            isSplit = to.isSplit,
        )
    }

    private fun lerp(from: Float, to: Float, fraction: Float): Float = from + (to - from) * fraction

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val metricsHeight = (liveMetrics?.totalHeight ?: targetMetrics?.totalHeight ?: (280 * density)).toInt()
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            max(metricsHeight, MeasureSpec.getSize(heightMeasureSpec))
        } else {
            metricsHeight
        }
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = liveMetrics ?: return
        val nowMs = SystemClock.uptimeMillis()
        val keepAnimating = effectController.step(nowMs)
        drawSkinBackground(canvas)
        val radius = skin.cornerRadiusDp * density

        if (effectController.activeBoardEffects.isNotEmpty()) {
            // 覆盖从顶部工具栏/候选栏 (0f) 到底部导航留白/抬高区域 (height) 的整块键盘背景
            boardEffectRect.set(0f, 0f, width.toFloat(), height.toFloat())
            effectRenderer.drawBoardEffects(
                canvas = canvas,
                instances = effectController.activeBoardEffects,
                boardRect = boardEffectRect,
                cornerRadiusPx = skin.boardCornerRadiusDp * density,
                density = density,
                nowMs = nowMs,
                scale = effectConfig.boardEffectScale,
            )
        }

        drawToolbarBackground(canvas, current)

        // 没有按键动作特效时跳过动作状态查询，也不用走第二趟绘制
        val motionActive = effectConfig.motionEffect != KeyMotionEffect.NONE || motionCarried

        // 先画静止键，再画正在做动作变换的按键，保证放大/跃起/摇摆的键始终浮在邻键之上
        var hasMovingKeys = false
        var punctSlot = 0
        for (i in current.keys.indices) {
            val key = current.keys[i]
            when {
                // 手写 / 语音占位区由盖在上面的独立视图绘制，这里不画，也不占标点条的槽位
                key.spec.action == KeyAction.HANDWRITING || key.spec.action == KeyAction.VOICE_PAD -> Unit

                key.spec.action == KeyAction.QUICK_PUNCT -> {
                    drawPunctSlot(canvas, key, radius, punctSlot)
                    punctSlot++
                }

                key.spec.isTool -> drawToolKey(canvas, key, i)
                else -> {
                    val motion = if (motionActive) effectController.motionState(keyIdAt(i, key)) else null
                    if (motion != null && !motion.isIdentity) {
                        hasMovingKeys = true
                    } else {
                        drawKey(canvas, key, radius, nowMs, i, motion)
                    }
                }
            }
        }
        motionCarried = hasMovingKeys
        if (hasMovingKeys) {
            for (i in current.keys.indices) {
                val key = current.keys[i]
                if (!key.spec.isTool && key.spec.action != KeyAction.QUICK_PUNCT &&
                    key.spec.action != KeyAction.HANDWRITING && key.spec.action != KeyAction.VOICE_PAD
                ) {
                    val motion = effectController.motionState(keyIdAt(i, key))
                    if (motion != null && !motion.isIdentity) {
                        drawKey(canvas, key, radius, nowMs, i, motion)
                    }
                }
            }
        }

        drawRipples(canvas)
        drawFlickIndicators(canvas)
        drawPopups(canvas)
        drawLongPressChoice(canvas)
        drawFlickBubble(canvas)
        val trailActive = drawGlideTrail(canvas, nowMs)
        drawCursorGlide(canvas)
        if (keepAnimating || cursorGlideAlpha > 0f || trailActive) {
            postInvalidateOnAnimation()
        }
    }

    /** 更新正在滑行的手指轨迹点列。 */
    fun updateGlideTrail(points: List<GlidePoint>) {
        glideTrailPoints.clear()
        glideTrailPoints.addAll(points)
        glideTrailReleaseAtMs = 0L
        invalidate()
    }

    /** 手指抬起后让滑行彗星尾迹渐隐收尾。 */
    fun finishGlideTrail() {
        if (glideTrailPoints.isEmpty()) return
        glideTrailReleaseAtMs = SystemClock.uptimeMillis()
        invalidate()
    }

    /** 立即清除滑行轨迹。 */
    fun clearGlideTrail() {
        if (glideTrailPoints.isEmpty() && glideTrailReleaseAtMs == 0L) return
        glideTrailPoints.clear()
        glideTrailReleaseAtMs = 0L
        invalidate()
    }

    private fun drawGlideTrail(canvas: Canvas, nowMs: Long): Boolean {
        if (glideTrailPoints.size < 2) {
            if (glideTrailReleaseAtMs > 0L) {
                glideTrailPoints.clear()
                glideTrailReleaseAtMs = 0L
            }
            return false
        }
        val releaseElapsed = if (glideTrailReleaseAtMs > 0L) {
            (nowMs - glideTrailReleaseAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        if (glideTrailReleaseAtMs > 0L && releaseElapsed >= GLIDE_TRAIL_RELEASE_FADE_MS) {
            glideTrailPoints.clear()
            glideTrailReleaseAtMs = 0L
            return false
        }
        val releaseFactor = if (glideTrailReleaseAtMs > 0L) {
            1f - releaseElapsed.toFloat() / GLIDE_TRAIL_RELEASE_FADE_MS.toFloat()
        } else {
            1f
        }
        val baseColor = when {
            Color.alpha(skin.accentKey) >= 120 -> skin.accentKey
            Color.alpha(skin.candidateHighlight) >= 80 -> skin.candidateHighlight
            else -> skin.keyText
        }
        val tailWindowMs = GLIDE_TRAIL_TAIL_MS
        val latestMs = glideTrailPoints.last().timeMs
        val maxStroke = 7.5f * density
        val minStroke = 1.6f * density
        val startIdx = (glideTrailPoints.size - 48).coerceAtLeast(0)
        val spanCount = (glideTrailPoints.size - 1 - startIdx).coerceAtLeast(1)
        var drawn = false
        for (i in startIdx until glideTrailPoints.lastIndex) {
            val a = glideTrailPoints[i]
            val b = glideTrailPoints[i + 1]
            val ageMs = if (latestMs > 0L && b.timeMs > 0L) {
                (latestMs - b.timeMs).coerceAtLeast(0L)
            } else {
                0L
            }
            if (ageMs > tailWindowMs) continue
            val timeFactor = 1f - ageMs.toFloat() / tailWindowMs.toFloat()
            val indexFactor = (i - startIdx + 1).toFloat() / spanCount.toFloat()
            val progress = (timeFactor * 0.65f + indexFactor * 0.35f).coerceIn(0f, 1f)
            val alpha = (progress * releaseFactor * 215f).toInt().coerceIn(0, 255)
            if (alpha <= 4) continue
            glideTrailPaint.color = withAlpha(baseColor, alpha)
            glideTrailPaint.strokeWidth = minStroke + (maxStroke - minStroke) * progress
            canvas.drawLine(a.x, a.y, b.x, b.y, glideTrailPaint)
            drawn = true
        }
        return drawn || glideTrailReleaseAtMs > 0L
    }

    /** 长按空格进入移光标模式时淡出键盘内容，只留键位轮廓与左右箭头。 */
    fun setCursorGlide(on: Boolean) {
        val target = if (on) 1f else 0f
        if (cursorGlideTarget == target) return
        cursorGlideTarget = target
        if (!on) glideArrowFocus = 0
        cursorGlideAnimator?.cancel()
        val animator = ValueAnimator.ofFloat(cursorGlideAlpha, target).apply {
            duration = CURSOR_GLIDE_FADE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                cursorGlideAlpha = it.animatedValue as Float
                invalidate()
            }
        }
        cursorGlideAnimator = animator
        animator.start()
    }

    /** 移光标往哪边走了，亮那一侧的箭头；-1 左，1 右。 */
    fun setCursorGlideFocus(direction: Int) {
        glideArrowFocus = if (direction < 0) -1 else 1
        glideFocusAtMs = SystemClock.uptimeMillis()
        invalidate()
    }

    private fun drawCursorGlide(canvas: Canvas) {
        val alpha = cursorGlideAlpha
        if (alpha <= 0f) return
        val current = liveMetrics ?: return

        // 整板压暗：工具条、候选行与底部留白一起
        backgroundPaint.color =
            withAlpha(Color.BLACK, (alpha * GLIDE_SCRIM_ALPHA * 255f).toInt().coerceIn(0, 255))
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)

        val row = cursorGlideRow(current) ?: return
        val left = row.minByOrNull { it.left } ?: return
        val right = row.maxByOrNull { it.right } ?: return
        val now = SystemClock.uptimeMillis()
        val pulse = (sin(now.toDouble() / GLIDE_PULSE_MS * 2.0 * Math.PI) + 1.0).toFloat() / 2f
        val focused = if (now - glideFocusAtMs < GLIDE_FOCUS_HOLD_MS) glideArrowFocus else 0
        drawChevrons(canvas, left, pointingLeft = true, highlighted = focused < 0, pulse = pulse)
        drawChevrons(canvas, right, pointingLeft = false, highlighted = focused > 0, pulse = pulse)
    }

    /** 在键中间画两段指向左右的 V 形箭头，高亮的一侧更亮更粗、还往外让一点。 */
    private fun drawChevrons(canvas: Canvas, key: KeyRect, pointingLeft: Boolean, highlighted: Boolean, pulse: Float) {
        val cx = (key.left + key.right) / 2f
        val cy = (key.top + key.bottom) / 2f
        val arm = (key.right - key.left) * 0.10f
        val half = (key.bottom - key.top) * 0.20f
        val direction = if (pointingLeft) -1f else 1f
        val shift = if (highlighted) 2.5f * density else 0f
        glideArrowPath.reset()
        for (offset in GLIDE_CHEVRON_OFFSETS) {
            val tipX = cx + direction * (arm * offset + shift)
            val backX = tipX - direction * arm
            glideArrowPath.moveTo(backX, cy - half)
            glideArrowPath.lineTo(tipX, cy)
            glideArrowPath.lineTo(backX, cy + half)
        }

        val strokeWidth = (if (highlighted) 3.4f else 2.0f) * density
        val strength = if (highlighted) 0.95f + 0.05f * pulse else 0.26f + 0.08f * pulse
        glideArrowPaint.color =
            withAlpha(Color.WHITE, (cursorGlideAlpha * strength * 255f).toInt().coerceIn(0, 255))
        glideArrowPaint.strokeWidth = strokeWidth
        canvas.drawPath(glideArrowPath, glideArrowPaint)
    }

    /** 移光标箭头的落点行：字母区（排除工具条、编辑区与手写占位区）的中间一行。 */
    private fun cursorGlideRow(metrics: KeyboardMetrics): List<KeyRect>? {
        val rows = ArrayList<MutableList<KeyRect>>()
        for (key in metrics.keys.sortedWith(compareBy({ it.top }, { it.left }))) {
            val last = rows.lastOrNull()
            if (last != null && abs(last[0].top - key.top) < 1f) last += key else rows += mutableListOf(key)
        }
        val letters = rows.filter { row ->
            row.none {
                it.spec.isTool || it.spec.action == KeyAction.SPACE || it.spec.action == KeyAction.SEND ||
                    it.spec.action == KeyAction.HANDWRITING || it.spec.action == KeyAction.VOICE_PAD
            }
        }
        return letters.getOrNull(letters.size / 2)
    }

    private fun drawSkinBackground(canvas: Canvas) {
        // 顶部圆角由外层 surface 的 clipToOutline 负责裁切
        if (Color.alpha(skin.keyboardBackground) > 0) {
            backgroundPaint.color = skin.keyboardBackground
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
        }
        // 背景图：基准按 cover 铺满键盘面，再整体乘缩放，居中后按设置里的偏移平移
        skin.backgroundImage?.let { image ->
            val intrinsicWidth = image.intrinsicWidth
            val intrinsicHeight = image.intrinsicHeight
            if (intrinsicWidth > 0 && intrinsicHeight > 0) {
                val faceWidth = width.toFloat()
                val faceHeight = height.toFloat()
                val fit = KeyboardBackgroundImage(
                    scale = skin.backgroundImageScale,
                    offsetX = skin.backgroundImageOffsetX,
                    offsetY = skin.backgroundImageOffsetY,
                ).coveringBoard(intrinsicWidth.toFloat(), intrinsicHeight.toFloat(), faceWidth, faceHeight)
                val cover = max(faceWidth / intrinsicWidth, faceHeight / intrinsicHeight)
                val targetWidth = (intrinsicWidth * cover * fit.scale).coerceAtLeast(1f)
                val targetHeight = (intrinsicHeight * cover * fit.scale).coerceAtLeast(1f)
                val cx = faceWidth / 2f + fit.offsetX * faceWidth
                val cy = faceHeight / 2f + fit.offsetY * faceHeight
                val blurred = (image as? BitmapDrawable)?.bitmap?.let { bitmap ->
                    if (skin.backgroundImageBlur > 0f) {
                        BackgroundBlur.drawable(bitmap, skin.backgroundImageBlur) { postInvalidateOnAnimation() }
                    } else {
                        null
                    }
                }
                if (blurred != null) {
                    backgroundImagePaint.alpha = skin.backgroundImageAlpha
                    backgroundImageRect.set(
                        cx - targetWidth / 2f,
                        cy - targetHeight / 2f,
                        cx + targetWidth / 2f,
                        cy + targetHeight / 2f,
                    )
                    canvas.drawBitmap(blurred, null, backgroundImageRect, backgroundImagePaint)
                } else {
                    image.setAlpha(skin.backgroundImageAlpha)
                    image.setBounds(
                        (cx - targetWidth / 2f).toInt(),
                        (cy - targetHeight / 2f).toInt(),
                        (cx + targetWidth / 2f).toInt(),
                        (cy + targetHeight / 2f).toInt(),
                    )
                    image.draw(canvas)
                }
            }
        }
        // 压暗盖在背景图上，不影响键盘底色本身的透明度
        if (skin.backgroundImage != null && skin.backgroundImageDarken > 0f) {
            val alpha = (skin.backgroundImageDarken.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
            if (alpha > 0) {
                backgroundPaint.color = alpha shl 24
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
            }
        }
        if (Color.alpha(skin.splitLine) > 0) {
            backgroundPaint.color = skin.splitLine
            canvas.drawRect(0f, 0f, width.toFloat(), 1f * density, backgroundPaint)
        }
    }

    private fun drawKey(
        canvas: Canvas,
        key: KeyRect,
        radius: Float,
        nowMs: Long,
        index: Int,
        motion: KeyMotionState?,
    ) {
        val inset = skin.keyGapDp * density / 2f
        val left = key.left + inset
        val top = key.top + inset
        val right = key.right - inset
        val bottom = key.bottom - inset
        if (right - left <= 0f || bottom - top <= 0f) return

        val progress = pressProgress(key)
        val effectId = keyIdAt(index, key)
        // 逐键定制：边框、底色与贴图
        val styleId = keyStyleIdAt(index, key)
        val look = skin.appearanceOf(styleId)
        val selected = selectedKeyIds.isNotEmpty() && styleId in selectedKeyIds
        val pressed = isKeyPressed(effectId)
        val active = max(progress, if (pressed) 1f else 0f)
        val animatedPress = effectsEnabled && effectOptions.pressAnimation &&
            (!effectConfig.enabled || effectConfig.motionEffect == KeyMotionEffect.NONE)
        val scale = if (animatedPress) 1f - 0.035f * progress else 1f
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        val isAccent = key.spec.action == KeyAction.SEND
        val corner = min(radius, min(right - left, bottom - top) * 0.32f)

        canvas.save()
        if (motion != null && !motion.isIdentity) {
            canvas.translate(
                motion.translationXDp.value * density,
                motion.translationYDp.value * density,
            )
            if (abs(motion.rotationDeg.value) > 0.01f) {
                canvas.rotate(motion.rotationDeg.value, cx, cy)
            }
            canvas.scale(motion.scale.value, motion.scale.value, cx, cy)
        } else {
            canvas.scale(scale, scale, cx, cy)
        }

        val customFill = if (look != null && look.hasFill) look else null
        // 真正画上去的键底色：逐键色优先，没设色就用全局色
        val fillColor = when {
            customFill != null -> customFill.fillColor.takeIf { it != 0 }
                ?.let { withAlpha(it, customFill.fillAlpha) }
                ?: withAlpha(
                    skin.effectiveKeyFill,
                    skin.effectiveKeyFillAlpha * customFill.fillAlpha,
                )

            isAccent -> skin.accentKey
            else -> withAlpha(skin.effectiveKeyFill, skin.effectiveKeyFillAlpha)
        }
        val customizedFill = customFill != null || (!isAccent && skin.keyFillColor != 0)
        if (skin.showKeyBackground || isAccent || customFill != null) {
            // 键底不透明度为 0 或关掉按键阴影时都不画投影
            if (skin.showKeyBackground && skin.keyShadowEnabled && Color.alpha(fillColor) > 0) {
                shadowPaint.color = keyShadowColor()
                rect.set(left, top + 2f * density, right, bottom + 2f * density)
                canvas.drawRoundRect(rect, corner, corner, shadowPaint)
            }
            keyPaint.color = fillColor
            rect.set(left, top, right, bottom)
            canvas.drawRoundRect(rect, corner, corner, keyPaint)
        }
        // 键底是自定义色或半透明时，文字与图标按叠在背景上的实际观感色反色
        val paintedFill = when {
            customizedFill || (!isAccent && Color.alpha(fillColor) < 255) ->
                over(fillColor, skin.effectiveBackdrop)

            else -> null
        }
        val glyphColor = when {
            // 自己选了文字颜色就照它画，不再按键底反色
            skin.hasCustomFontColor -> withAlpha(skin.fontColor, Color.alpha(skin.keyText))
            paintedFill != null -> contrastColor(paintedFill)
            isAccent -> contrastColor(skin.accentKey)
            else -> skin.keyText
        }
        val hintColor = when {
            skin.hasCustomFontColor -> withAlpha(skin.fontColor, HINT_ALPHA)
            paintedFill != null -> withAlpha(glyphColor, HINT_ALPHA)
            else -> skin.keyHint
        }
        // 键底换成自定义色后，强调色也改用反色，免得浅底上还压浅蓝
        val accentGlyph = if (customizedFill) glyphColor else skin.candidateHighlight

        if (active > 0f) {
            val pressedColor = if (isAccent) skin.accentKeyPressed else skin.keyPressed
            keyPaint.color = if (isAccent) {
                blendArgb(skin.accentKey, pressedColor, active)
            } else {
                pressedColor
            }
            if (!isAccent) keyPaint.alpha = (Color.alpha(pressedColor) * active).toInt()
            if (skin.showKeyBackground || isAccent || Color.alpha(pressedColor) > 0) {
                rect.set(left, top, right, bottom)
                canvas.drawRoundRect(rect, corner, corner, keyPaint)
            }
        }

        if (effectController.activeKeyEffects.isNotEmpty()) {
            keyEffectRect.set(left, top, right, bottom)
            effectRenderer.drawKeyEffects(
                canvas = canvas,
                instances = effectController.activeKeyEffects,
                keyId = effectId,
                keyRect = keyEffectRect,
                cornerRadiusPx = corner,
                density = density,
                nowMs = nowMs,
                stickerScale = effectConfig.stickerScale,
            )
        }

        val borderWidthPx: Float
        val borderColor: Int
        if (look != null && look.hasBorder) {
            borderWidthPx = look.borderWidthDp * density
            borderColor = if (look.borderColor != 0) {
                withAlpha(look.borderColor, look.borderAlpha)
            } else {
                withAlpha(skin.effectiveKeyStroke, skin.effectiveKeyBorderAlpha * look.borderAlpha)
            }
        } else {
            borderWidthPx = skin.effectiveKeyBorderWidthDp * density
            borderColor = withAlpha(skin.effectiveKeyStroke, skin.effectiveKeyBorderAlpha)
        }
        // 不画键底的皮肤（如极简透明）默认不出边框，单独设了边框色才画
        val showBorder = skin.showKeyBackground || skin.keyBorderColor != 0 || look?.hasBorder == true
        if (showBorder && borderWidthPx > 0f && Color.alpha(borderColor) > 0) {
            val half = borderWidthPx / 2f
            strokePaint.color = borderColor
            strokePaint.strokeWidth = borderWidthPx
            rect.set(left + half, top + half, right - half, bottom - half)
            canvas.drawRoundRect(rect, corner, corner, strokePaint)
        }

        if (key.spec.active) {
            keyPaint.color = (skin.accentKey and 0x00FFFFFF) or (0x55 shl 24)
            rect.set(left, top, right, bottom)
            canvas.drawRoundRect(rect, corner, corner, keyPaint)
        }
        val icon = keyIcons[key.spec.icon]
        if (key.spec.action == KeyAction.SPACE) {
            drawSpaceBar(canvas, left, top, right, bottom, glyphColor)
        } else if (key.spec.icon?.isStroke == true) {
            val hinted = key.spec.hint.isNotEmpty()
            val shiftY = if (!hinted) 0f else if (key.spec.hintAtBottom) -2f * density else 2f * density
            val glyphSize = scaledTextSize(22f * density, min(right - left, bottom - top) * 0.56f)
            StrokeGlyphRenderer.drawIcon(
                canvas = canvas,
                icon = key.spec.icon,
                cx = (left + right) / 2f,
                cy = (top + bottom) / 2f + shiftY,
                sizePx = glyphSize,
                color = glyphColor,
            )
            drawHint(canvas, key.spec, left, top, right, bottom, hintColor)
        } else if (icon != null && key.spec.action != KeyAction.TEXT) {
            // 图标键也能带副标签（Shift 的滑动分词），有副标签时图标缩一点往反方向让
            val hinted = key.spec.hint.isNotEmpty()
            drawKeyIcon(
                canvas, icon, left, top, right, bottom, glyphColor,
                compact = hinted,
                shiftY = if (!hinted) 0f else if (key.spec.hintAtBottom) -2f * density else 2f * density,
            )
            drawHint(canvas, key.spec, left, top, right, bottom, hintColor)
        } else {
            drawLabel(
                canvas = canvas,
                spec = key.spec,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                labelColor = glyphColor,
                hintColor = hintColor,
                accentColor = accentGlyph,
                isAccent = isAccent,
            )
            if (key.spec.badgeIcon != null) {
                drawKeyBadge(canvas, key.spec, left, top, right, bottom, glyphColor, hintColor)
            }
        }
        if (key.spec.noticeDot) drawNoticeDot(canvas, left, top, right, bottom)
        // 贴图盖在键面、边框与文字之上，像真正贴上去的一层
        if (look != null && look.hasSticker) {
            drawKeySticker(canvas, look, key, index, left, top, right, bottom, corner)
        }
        if (selected) {
            val borderInset = if (showBorder && Color.alpha(borderColor) > 0) borderWidthPx else 0f
            drawSelection(canvas, left, top, right, bottom, corner, borderInset + SELECTION_GAP_DP * density)
        }
        canvas.restore()
    }

    /** 选键模式下给选中的键压一层淡色并描一圈强调色。 */
    private fun drawSelection(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        corner: Float,
        inset: Float,
    ) {
        keyPaint.color = (skin.candidateHighlight and 0x00FFFFFF) or (SELECTION_TINT_ALPHA shl 24)
        rect.set(left, top, right, bottom)
        canvas.drawRoundRect(rect, corner, corner, keyPaint)
        val ringWidth = SELECTION_RING_DP * density
        val offset = (inset + ringWidth / 2f).coerceAtMost(min(right - left, bottom - top) / 4f)
        val ringCorner = (corner - offset).coerceAtLeast(0f)
        strokePaint.color = skin.candidateHighlight
        strokePaint.strokeWidth = ringWidth
        rect.set(left + offset, top + offset, right - offset, bottom - offset)
        canvas.drawRoundRect(rect, ringCorner, ringCorner, strokePaint)
    }

    /** 按键背景贴图：等比缩放、可旋转、按中心点摆放，允许少量越出键面。 */
    private fun drawKeySticker(
        canvas: Canvas,
        look: KeyAppearance,
        key: KeyRect,
        index: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        corner: Float,
    ) {
        val drawable = stickerDrawable(look.stickerFile) ?: return
        val keyWidth = right - left
        val keyHeight = bottom - top
        if (keyWidth <= 0f || keyHeight <= 0f) return
        val intrinsicWidth = drawable.intrinsicWidth
        val intrinsicHeight = drawable.intrinsicHeight
        val ratio = if (intrinsicWidth > 0 && intrinsicHeight > 0) {
            intrinsicHeight.toFloat() / intrinsicWidth
        } else {
            1f
        }
        val targetWidth = (min(keyWidth, keyHeight) * look.stickerScale).coerceAtLeast(1f)
        val targetHeight = (targetWidth * ratio).coerceAtLeast(1f)
        val cx = left + keyWidth * look.stickerCenterX
        val cy = top + keyHeight * look.stickerCenterY

        computeStickerOverhang(key, index, skin.keyGapDp * density / 2f, stickerOverhang)
        // 贴图裁剪框不跟随键面圆角，避免同一位置在不同键上被切得不一样
        val clipCorner = 0f
        canvas.save()
        stickerPath.reset()
        rect.set(
            left - stickerOverhang.left,
            top - stickerOverhang.top,
            right + stickerOverhang.right,
            bottom + stickerOverhang.bottom,
        )
        stickerPath.addRoundRect(rect, clipCorner, clipCorner, Path.Direction.CW)
        canvas.clipPath(stickerPath)
        canvas.rotate(look.stickerRotation, cx, cy)
        drawable.setAlpha((look.stickerAlpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255))
        drawable.setBounds(
            (cx - targetWidth / 2f).toInt(),
            (cy - targetHeight / 2f).toInt(),
            (cx + targetWidth / 2f).toInt(),
            (cy + targetHeight / 2f).toInt(),
        )
        drawable.draw(canvas)
        canvas.restore()
    }

    /** 计算贴图四边允许越出的距离：到相邻键面前留一点余量，外沿用固定值。 */
    private fun computeStickerOverhang(key: KeyRect, index: Int, faceInset: Float, out: RectF) {
        val clearance = STICKER_NEIGHBOR_CLEARANCE_DP * density
        val cap = STICKER_MAX_OVERHANG_DP * density
        var left = STICKER_EDGE_OVERHANG_DP * density
        var top = STICKER_EDGE_OVERHANG_DP * density
        var right = STICKER_EDGE_OVERHANG_DP * density
        var bottom = STICKER_EDGE_OVERHANG_DP * density
        var leftGap = Float.MAX_VALUE
        var topGap = Float.MAX_VALUE
        var rightGap = Float.MAX_VALUE
        var bottomGap = Float.MAX_VALUE
        val metrics = liveMetrics
        if (metrics != null) {
            metrics.keys.forEachIndexed { otherIndex, other ->
                if (otherIndex == index) return@forEachIndexed
                if (min(key.bottom, other.bottom) - max(key.top, other.top) > 0f) {
                    if (other.right <= key.left) {
                        leftGap = min(leftGap, key.left - other.right + faceInset * 2f)
                    } else if (other.left >= key.right) {
                        rightGap = min(rightGap, other.left - key.right + faceInset * 2f)
                    }
                }
                if (min(key.right, other.right) - max(key.left, other.left) > 0f) {
                    if (other.bottom <= key.top) {
                        topGap = min(topGap, key.top - other.bottom + faceInset * 2f)
                    } else if (other.top >= key.bottom) {
                        bottomGap = min(bottomGap, other.top - key.bottom + faceInset * 2f)
                    }
                }
            }
        }
        if (leftGap != Float.MAX_VALUE) left = (leftGap - clearance).coerceIn(0f, cap)
        if (topGap != Float.MAX_VALUE) top = (topGap - clearance).coerceIn(0f, cap)
        if (rightGap != Float.MAX_VALUE) right = (rightGap - clearance).coerceIn(0f, cap)
        if (bottomGap != Float.MAX_VALUE) bottom = (bottomGap - clearance).coerceIn(0f, cap)
        out.set(left, top, right, bottom)
    }

    /** 换成指定不透明度。 */
    private fun withAlpha(color: Int, alpha: Float): Int {
        val scaled = (Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (scaled shl 24)
    }

    /**
     * 按键盘字号缩放算实际字号。
     *
     * @param basePx 基准字号（px）
     * @param limitPx 默认缩放下的可用宽度上限（px）
     */
    private fun scaledTextSize(basePx: Float, limitPx: Float): Float =
        min(min(basePx, limitPx) * skin.fontScale, limitPx * MAX_FONT_SCALE)

    /** 工具栏背景：自定义背景颜色与背景图片铺在工具条那一行底下。 */
    private fun drawToolbarBackground(canvas: Canvas, metrics: KeyboardMetrics) {
        var toolbarBottom = 0f
        for (i in metrics.keys.indices) {
            val k = metrics.keys[i]
            if (k.spec.isTool && k.bottom > toolbarBottom) {
                toolbarBottom = k.bottom
            }
        }
        if (toolbarBottom <= 0f) return
        val bgColor = if (skin.toolbarBgColor != 0) withAlpha(skin.toolbarBgColor, skin.toolbarBgAlpha) else 0
        val bgImage = skin.toolbarBackgroundImage
        val bgImageAlpha = (skin.toolbarBgImageAlpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        if (Color.alpha(bgColor) <= 0 && (bgImage == null || bgImageAlpha <= 0)) return

        val boardRadius = skin.boardCornerRadiusDp.coerceAtLeast(0f) * density
        val fw = width.toFloat()
        val fh = toolbarBottom
        canvas.save()
        if (boardRadius > 0f) {
            stickerPath.reset()
            rect.set(0f, 0f, fw, fh)
            stickerPath.addRoundRect(
                rect,
                floatArrayOf(boardRadius, boardRadius, boardRadius, boardRadius, 0f, 0f, 0f, 0f),
                Path.Direction.CW,
            )
            canvas.clipPath(stickerPath)
        } else {
            canvas.clipRect(0f, 0f, fw, fh)
        }
        if (Color.alpha(bgColor) > 0) {
            backgroundPaint.color = bgColor
            canvas.drawRect(0f, 0f, fw, fh, backgroundPaint)
        }
        if (bgImage != null && bgImageAlpha > 0) {
            val iw = bgImage.intrinsicWidth
            val ih = bgImage.intrinsicHeight
            if (iw > 0 && ih > 0) {
                val fit = KeyboardBackgroundImage(
                    scale = skin.toolbarBgImageScale,
                    offsetX = skin.toolbarBgImageOffsetX,
                    offsetY = skin.toolbarBgImageOffsetY,
                ).coveringBoard(iw.toFloat(), ih.toFloat(), fw, fh)
                val cover = max(fw / iw, fh / ih)
                val tw = (iw * cover * fit.scale).coerceAtLeast(1f)
                val th = (ih * cover * fit.scale).coerceAtLeast(1f)
                val cx = fw / 2f + fit.offsetX * fw
                val cy = fh / 2f + fit.offsetY * fh
                bgImage.alpha = bgImageAlpha
                bgImage.setBounds(
                    (cx - tw / 2f).toInt(),
                    (cy - th / 2f).toInt(),
                    (cx + tw / 2f).toInt(),
                    (cy + th / 2f).toInt(),
                )
                bgImage.draw(canvas)
            }
        }
        canvas.restore()
    }

    private fun drawToolKey(canvas: Canvas, key: KeyRect, index: Int) {
        val progress = pressProgress(key)
        val pressed = isKeyPressed(keyIdAt(index, key))
        val active = max(progress, if (pressed) 1f else 0f)
        val available = min(key.width, key.height)
        val cx = (key.left + key.right) / 2f
        val cy = (key.top + key.bottom) / 2f
        val iconScale = skin.toolbarIconScale.coerceIn(0.5f, 1.6f)
        val cornerRatio = skin.toolbarIconCornerRatio.coerceIn(0f, 1f)
        val toolId = ToolBarShortcuts.idOf(key.spec)
        val customIconName = if (toolId.isNotEmpty()) skin.toolbarIcons[toolId].orEmpty() else ""
        val forceGrid = customIconName == ToolBarShortcuts.BUILTIN_GRID
        val customDrawable = if (!forceGrid && customIconName.isNotEmpty()) {
            stickerDrawable(customIconName)
        } else {
            null
        }
        val appIcon = !forceGrid && customDrawable == null && key.spec.icon == KeyIcon.APP
        val imageDrawable = customDrawable ?: if (appIcon) keyIcons[KeyIcon.APP] else null
        val boxHalf = min(TOOL_APP_RADIUS_DP * density * iconScale, available * 0.46f) * (1f - 0.08f * progress)
        val corner = boxHalf * cornerRatio

        val borderWidthPx = skin.toolbarIconBorderWidthDp.coerceAtLeast(0f) * density
        val borderColor = if (skin.toolbarIconBorderColor != 0) {
            skin.toolbarIconBorderColor
        } else {
            withAlpha(skin.effectiveKeyStroke, skin.effectiveKeyBorderAlpha)
        }

        if (imageDrawable != null) {
            rect.set(cx - boxHalf, cy - boxHalf, cx + boxHalf, cy + boxHalf)
            if (appIcon) {
                // 内置图标是透明底圆形图：不套方框、不画外描边，直接显示完整圆形
                canvas.save()
                stickerPath.reset()
                stickerPath.addOval(rect, Path.Direction.CW)
                canvas.clipPath(stickerPath)
                imageDrawable.setBounds(
                    (cx - boxHalf).toInt(),
                    (cy - boxHalf).toInt(),
                    (cx + boxHalf).toInt(),
                    (cy + boxHalf).toInt(),
                )
                imageDrawable.setTintList(null)
                imageDrawable.draw(canvas)
                if (active > 0f) {
                    keyPaint.color = TOOL_APP_PRESSED_SCRIM
                    keyPaint.alpha = (TOOL_APP_PRESSED_SCRIM_ALPHA * active).toInt().coerceIn(0, 255)
                    canvas.drawOval(rect, keyPaint)
                }
                canvas.restore()
            } else {
                // 自选图片图标：按「圆到方」裁切并居中铺满，外面套一圈可调颜色与粗细的描边
                canvas.save()
                stickerPath.reset()
                stickerPath.addRoundRect(rect, corner, corner, Path.Direction.CW)
                canvas.clipPath(stickerPath)
                val iw = imageDrawable.intrinsicWidth
                val ih = imageDrawable.intrinsicHeight
                val boxSize = boxHalf * 2f
                if (iw > 0 && ih > 0) {
                    val cover = max(boxSize / iw, boxSize / ih)
                    val tw = (iw * cover).coerceAtLeast(1f)
                    val th = (ih * cover).coerceAtLeast(1f)
                    imageDrawable.setBounds(
                        (cx - tw / 2f).toInt(),
                        (cy - th / 2f).toInt(),
                        (cx + tw / 2f).toInt(),
                        (cy + th / 2f).toInt(),
                    )
                } else {
                    imageDrawable.setBounds(
                        (cx - boxHalf).toInt(),
                        (cy - boxHalf).toInt(),
                        (cx + boxHalf).toInt(),
                        (cy + boxHalf).toInt(),
                    )
                }
                imageDrawable.setTintList(null)
                imageDrawable.draw(canvas)
                // 按下整颗压暗一层，别把图案盖掉
                if (active > 0f) {
                    keyPaint.color = TOOL_APP_PRESSED_SCRIM
                    keyPaint.alpha = (TOOL_APP_PRESSED_SCRIM_ALPHA * active).toInt().coerceIn(0, 255)
                    canvas.drawRect(rect, keyPaint)
                }
                canvas.restore()

                if (borderWidthPx > 0f && Color.alpha(borderColor) > 0) {
                    strokePaint.color = borderColor
                    strokePaint.strokeWidth = borderWidthPx
                    val expand = borderWidthPx / 2f
                    rect.set(cx - boxHalf - expand, cy - boxHalf - expand, cx + boxHalf + expand, cy + boxHalf + expand)
                    canvas.drawRoundRect(rect, corner + expand, corner + expand, strokePaint)
                }
            }
        } else {
            val pressHalf = min(18f * density * iconScale, available * 0.46f) * (1f - 0.08f * progress)
            val pressCorner = pressHalf * cornerRatio
            if (active > 0f) {
                keyPaint.color = skin.keyPressed
                keyPaint.alpha = (Color.alpha(skin.keyPressed) * active).toInt()
                rect.set(cx - pressHalf, cy - pressHalf, cx + pressHalf, cy + pressHalf)
                canvas.drawRoundRect(rect, pressCorner, pressCorner, keyPaint)
            }
            val customBorder = skin.toolbarIconBorderColor != 0 || skin.toolbarIconBorderWidthDp != 1f
            val icon = keyIcons[if (forceGrid) KeyIcon.GRID else key.spec.icon]
            if (icon != null) {
                val maxIcon = if (customBorder && borderWidthPx > 0f) boxHalf * 1.32f else available * 0.85f
                val size = min(22f * density * iconScale, maxIcon)
                icon.setBounds(
                    (cx - size / 2f).toInt(),
                    (cy - size / 2f).toInt(),
                    (cx + size / 2f).toInt(),
                    (cy + size / 2f).toInt(),
                )
                icon.setTint(if (key.spec.active) skin.candidateHighlight else skin.toolIcon)
                icon.draw(canvas)
            } else {
                textPaint.color = if (key.spec.active) skin.candidateHighlight else skin.toolIcon
                val singleChar = key.spec.label.length == 1
                val baseSp = if (singleChar) 17f else 13f
                val maxRatio = if (singleChar) 0.72f else 0.65f
                textPaint.textSize = scaledTextSize(baseSp * density * iconScale, available * maxRatio)
                textPaint.getFontMetrics(fmCache)
                canvas.drawText(key.spec.label, cx, cy - (fmCache.ascent + fmCache.descent) / 2f, textPaint)
            }
            if (customBorder && borderWidthPx > 0f && Color.alpha(borderColor) > 0) {
                strokePaint.color = borderColor
                strokePaint.strokeWidth = borderWidthPx
                val expand = borderWidthPx / 2f
                rect.set(cx - boxHalf - expand, cy - boxHalf - expand, cx + boxHalf + expand, cy + boxHalf + expand)
                canvas.drawRoundRect(rect, corner + expand, corner + expand, strokePaint)
            }
        }
        if (key.spec.noticeDot) drawNoticeDot(canvas, key.left, key.top, key.right, key.bottom)
    }

    /** 九键左列标点条的占位键：按顺序画出标点，样式跟普通键一致。 */
    private fun drawPunctSlot(canvas: Canvas, key: KeyRect, radius: Float, slot: Int) {
        val mark = punctMarks.getOrNull(slot) ?: return
        val spec = punctSpecs.getOrPut(mark) { KeySpec(KeyAction.QUICK_PUNCT, mark, text = mark) }
        drawKey(
            canvas = canvas,
            key = KeyRect(spec, key.left, key.top, key.right, key.bottom),
            radius = radius,
            nowMs = SystemClock.uptimeMillis(),
            index = -1,
            motion = null,
        )
    }

    /** 空格键画一条下划线代替文字。 */
    private fun drawSpaceBar(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        color: Int,
    ) {
        val keyH = bottom - top
        val barWidth = minOf((right - left) * 0.22f, 34f * density)
        val barHeight = 1.8f * density
        val cx = (left + right) / 2f
        val midY = (top + bottom) / 2f
        val mic = if (spaceVoiceBadgeEnabled) spaceMicIcon else null
        if (mic != null && keyH > 0f) {
            val iconSize = minOf(keyH * 0.34f, 15f * density)
            val iconCenterY = midY - keyH * 0.14f
            val half = iconSize / 2f
            val mutedColor = (color and 0x00FFFFFF) or ((Color.alpha(color) * 125 / 255) shl 24)
            mic.setTint(mutedColor)
            mic.setBounds(
                (cx - half).toInt(),
                (iconCenterY - half).toInt(),
                (cx + half).toInt(),
                (iconCenterY + half).toInt(),
            )
            mic.draw(canvas)
        }
        val cy = if (mic != null) midY + keyH * 0.20f else midY + keyH * 0.12f
        keyPaint.color = color
        keyPaint.alpha = 255
        rect.set(cx - barWidth / 2f, cy - barHeight / 2f, cx + barWidth / 2f, cy + barHeight / 2f)
        canvas.drawRoundRect(rect, barHeight / 2f, barHeight / 2f, keyPaint)
    }

    private fun drawKeyIcon(
        canvas: Canvas,
        icon: Drawable,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        tint: Int,
        compact: Boolean = false,
        shiftY: Float = 0f,
    ) {
        val size = if (compact) {
            min(20f * density, min(right - left, bottom - top) * 0.42f)
        } else {
            min(24f * density, min(right - left, bottom - top) * 0.5f)
        }
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f + shiftY
        icon.setBounds(
            (cx - size / 2f).toInt(),
            (cy - size / 2f).toInt(),
            (cx + size / 2f).toInt(),
            (cy + size / 2f).toInt(),
        )
        icon.setTint(tint)
        icon.draw(canvas)
    }

    /** 键面右上角的提示红点。 */
    private fun drawNoticeDot(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val radius = min(3f * density, min(right - left, bottom - top) * 0.12f)
        if (radius <= 0f) return
        popupPaint.style = Paint.Style.FILL
        popupPaint.color = 0xFFFF3B30.toInt()
        canvas.drawCircle(
            right - radius - 4f * density,
            top + radius + 4f * density,
            radius,
            popupPaint,
        )
    }

    /** 键面顶部的小角标，关闭态用灰色，点亮态换成主色图标。 */
    private fun drawKeyBadge(
        canvas: Canvas,
        spec: KeySpec,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        labelColor: Int,
        hintColor: Int,
    ) {
        // 语言键的地球角标贴右上角，不画胶囊底
        if (spec.action == KeyAction.LANGUAGE && spec.badgeIcon == KeyIcon.LANGUAGE) {
            val languageIcon = keyIcons[KeyIcon.LANGUAGE] ?: return
            val iconSize = min(10f * density, min(right - left, bottom - top) * 0.26f)
            if (iconSize <= 0f) return
            val iconLeft = right - 4f * density - iconSize
            val iconTop = top + 4f * density
            languageIcon.setBounds(
                iconLeft.toInt(),
                iconTop.toInt(),
                (iconLeft + iconSize).toInt(),
                (iconTop + iconSize).toInt(),
            )
            languageIcon.setTint(hintColor)
            languageIcon.draw(canvas)
            return
        }
        val icon = keyIcons[
            if (spec.badgeActive) KeyIcon.DICTIONARY_OPEN else spec.badgeIcon ?: return
        ] ?: return
        val iconSize = min(11f * density, min(right - left, bottom - top) * 0.3f)
        if (iconSize <= 0f) return
        val badgeWidth = iconSize + 3f * density
        val badgeHeight = iconSize + 2f * density
        val cx = (left + right) / 2f
        val badgeTop = top + 6f * density
        val corner = 2.5f * density
        popupPaint.style = Paint.Style.FILL
        popupPaint.color = if (spec.badgeActive) {
            withAlpha(skin.candidateHighlight, 0x30)
        } else {
            withAlpha(labelColor, 0x14)
        }
        rect.set(cx - badgeWidth / 2f, badgeTop, cx + badgeWidth / 2f, badgeTop + badgeHeight)
        canvas.drawRoundRect(rect, corner, corner, popupPaint)

        val iconTop = badgeTop + (badgeHeight - iconSize) / 2f
        icon.setBounds(
            (cx - iconSize / 2f).toInt(),
            iconTop.toInt(),
            (cx + iconSize / 2f).toInt(),
            (iconTop + iconSize).toInt(),
        )
        icon.setTint(if (spec.badgeActive) skin.candidateHighlight else hintColor)
        icon.draw(canvas)
    }

    private fun drawLabel(
        canvas: Canvas,
        spec: KeySpec,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        labelColor: Int,
        hintColor: Int,
        accentColor: Int,
        isAccent: Boolean,
    ) {
        // 语言键单独画：单语言只显示当前语言，双语言模式高亮当前语言
        if (spec.action == KeyAction.LANGUAGE) {
            drawLanguageLabel(canvas, spec, left, top, right, bottom, labelColor, hintColor, accentColor)
            return
        }
        val baseDp = when {
            isAccent -> 15f
            spec.action == KeyAction.SPACE -> 14f
            spec.label.length > 1 -> 16f
            else -> 21f
        }
        textPaint.textSize = scaledTextSize(baseDp * density, (right - left) * 0.56f)
        textPaint.color = labelColor
        val centerY = (top + bottom) / 2f
        textPaint.getFontMetrics(fmCache)
        // 有下滑内容的提示画在右下角，主字往上让一点；其余在右上角，主字往下让
        val offset = when {
            spec.hint.isEmpty() -> 0f
            spec.hintAtBottom -> -2f * density
            else -> 2f * density
        }
        // 全角逗号句号的字形落在字身框左下角，按字身框居中会看着偏左
        val punctuationShift = when (spec.label) {
            "，", "。", "、" -> textPaint.textSize * 0.25f
            else -> 0f
        }
        canvas.drawText(
            spec.label,
            (left + right) / 2f + punctuationShift,
            centerY - (fmCache.ascent + fmCache.descent) / 2f + offset,
            textPaint,
        )

        drawHint(canvas, spec, left, top, right, bottom, hintColor)
    }

    /** 键面副标签：下滑内容画在右下角，其余画在右上角。 */
    private fun drawHint(
        canvas: Canvas,
        spec: KeySpec,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        hintColor: Int,
    ) {
        if (spec.hint.isEmpty()) return
        hintPaint.textSize = scaledTextSize(10f * density, (right - left) * 0.32f)
        hintPaint.color = hintColor
        val hintY = if (spec.hintAtBottom) bottom - 5f * density else top + 12f * density
        canvas.drawText(spec.hint, right - 5f * density, hintY, hintPaint)
    }

    /** 副标签落在键的下半截：只有下滑内容、没有上滑内容。 */
    private val KeySpec.hintAtBottom: Boolean
        get() = (swipeDown.isNotEmpty() || swipeDownAction != null) &&
            swipeUp.isEmpty() && swipeUpAction == null

    /** 语言键：单语言时只画当前语言，双语言模式画「中/英」并点亮当前语言。 */
    private fun drawLanguageLabel(
        canvas: Canvas,
        spec: KeySpec,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        labelColor: Int,
        hintColor: Int,
        accentColor: Int,
    ) {
        val cache = languageLabels.getOrPut(spec) { buildLanguageLabel(spec) }
        val texts = cache.texts
        if (texts.isEmpty()) return
        val width = right - left
        if (texts.size == 1) {
            textPaint.textSize = scaledTextSize(20f * density, width * 0.5f)
            textPaint.color = labelColor
            textPaint.getFontMetrics(fmCache)
            val baseline = (top + bottom) / 2f - (fmCache.ascent + fmCache.descent) / 2f
            canvas.drawText(texts[0], (left + right) / 2f, baseline, textPaint)
            return
        }

        val activeSize = scaledTextSize(15f * density, width * 0.30f)
        val inactiveSize = activeSize * 0.64f
        val gap = 1f * density
        // 只在键宽或字号变化时重新量字宽
        if (cache.width != width || cache.activeSize != activeSize || cache.widths.size != texts.size) {
            val widths = FloatArray(texts.size)
            for (index in texts.indices) {
                val partIndex = if (index % 2 == 0) index / 2 else -1
                textPaint.textSize = if (partIndex == cache.activeIndex) activeSize else inactiveSize
                widths[index] = textPaint.measureText(texts[index])
            }
            cache.width = width
            cache.activeSize = activeSize
            cache.widths = widths
            cache.total = widths.sum() + gap * (texts.size - 1)
        }
        textPaint.textSize = cache.activeSize
        textPaint.getFontMetrics(fmCache)
        val baseline = (top + bottom) / 2f - (fmCache.ascent + fmCache.descent) / 2f
        var x = (left + right) / 2f - cache.total / 2f
        for (index in texts.indices) {
            val partIndex = if (index % 2 == 0) index / 2 else -1
            textPaint.textSize = if (partIndex == cache.activeIndex) activeSize else inactiveSize
            textPaint.color = if (partIndex == cache.activeIndex) accentColor else hintColor
            canvas.drawText(texts[index], x + cache.widths[index] / 2f, baseline, textPaint)
            x += cache.widths[index] + gap
        }
    }

    /** 语言键要画的文字，按按键声明算一次。 */
    private fun buildLanguageLabel(spec: KeySpec): LanguageLabelCache {
        val parts = spec.label.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return LanguageLabelCache(emptyList(), -1)
        val activeIndex = parts.indexOfFirst { languageCodeOfLabel(it) == spec.languageCode }
        if (parts.size == 1) return LanguageLabelCache(parts, activeIndex)
        val texts = ArrayList<String>(parts.size * 2 - 1)
        parts.forEachIndexed { index, part ->
            if (index > 0) texts += "/"
            texts += part
        }
        return LanguageLabelCache(texts, activeIndex)
    }

    /** 语言键「中/英」里的短标签对应的语言代码。 */
    private fun languageCodeOfLabel(label: String): String = when (label) {
        "中" -> "zh"
        "英", "EN" -> "en"
        "日", "JP" -> "ja"
        "粵", "YUE" -> "yue"
        else -> ""
    }

    private fun drawRipples(canvas: Canvas) {
        if (!effectsEnabled || !effectOptions.ripple) return
        ripples.forEach { ripple ->
            val key = ripple.key
            val inset = skin.keyGapDp * density / 2f
            val left = key.left + inset
            val top = key.top + inset
            val right = key.right - inset
            val bottom = key.bottom - inset
            if (right - left <= 0f || bottom - top <= 0f) return@forEach
            canvas.save()
            canvas.clipRect(left, top, right, bottom)
            val alpha = ((1f - ripple.progress) * 170f).toInt().coerceIn(0, 255)
            ripplePaint.color = withAlpha(skin.candidateHighlight, alpha)
            ripplePaint.strokeWidth = 2f * density
            val maxRadius = hypot(right - left, bottom - top) * 0.62f
            canvas.drawCircle(ripple.x, ripple.y, maxRadius * ripple.progress, ripplePaint)
            canvas.restore()
        }
    }

    private fun drawFlickIndicators(canvas: Canvas) {
        if (!effectsEnabled || !effectOptions.flickIndicator) return
        pointers.values.forEach { state ->
            val direction = state.flick ?: return@forEach
            // 退格上滑清空 / 下滑撤销靠气泡提示，键面上不再叠箭头
            if (state.key.spec.action == KeyAction.BACKSPACE) return@forEach
            val key = state.key
            val up = direction == KeyFlick.UP
            val cx = (key.left + key.right) / 2f
            val cy = if (up) key.top + key.height * 0.30f else key.bottom - key.height * 0.30f
            val size = min(key.width, key.height) * 0.16f
            val sign = if (up) -1f else 1f

            flickPaint.color = skin.candidateHighlight
            flickPaint.strokeWidth = 2f * density
            flickPaint.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(cx, cy - sign * size, cx, cy + sign * size, flickPaint)

            path.reset()
            path.moveTo(cx - size * 0.8f, cy + sign * size * 0.2f)
            path.lineTo(cx, cy + sign * size)
            path.lineTo(cx + size * 0.8f, cy + sign * size * 0.2f)
            path.close()
            flickPaint.style = Paint.Style.FILL
            canvas.drawPath(path, flickPaint)
            flickPaint.style = Paint.Style.STROKE
        }
    }

    /** 按下气泡的位置与尺寸，绘制与重绘区域共用。 */
    private fun previewBounds(key: KeyRect, out: RectF) {
        val gap = 5f * density
        // 尺寸固定，不跟键大小时大时小
        val previewWidth = 40f * density
        val previewHeight = 46f * density
        val half = previewWidth / 2f
        val minCx = min(half + 4f * density, width / 2f)
        val maxCx = max(width - half - 4f * density, width / 2f)
        val cx = ((key.left + key.right) / 2f).coerceIn(minCx, maxCx)
        val top = (key.top - gap - previewHeight).coerceAtLeast(2f * density)
        out.set(cx - half, top, cx + half, top + previewHeight)
    }

    private fun drawPopups(canvas: Canvas) {
        if (!keyPreviewEnabled) return
        keyPreviews.values.forEach { preview ->
            val progress = preview.progress
            if (progress <= 0.05f) return@forEach

            val key = preview.key
            previewBounds(key, previewRect)
            val previewHeight = previewRect.height()
            val cx = previewRect.centerX()
            val top = previewRect.top
            val half = previewRect.width() / 2f

            val corner = min(skin.cornerRadiusDp * density, previewHeight / 2f)
            val scale = 0.82f + 0.18f * progress
            canvas.save()
            canvas.scale(scale, scale, cx, top + previewHeight)

            popupPaint.color = skin.popupBackground
            rect.set(cx - half, top, cx + half, top + previewHeight)
            canvas.drawRoundRect(rect, corner, corner, popupPaint)

            popupPaint.style = Paint.Style.STROKE
            popupPaint.color = withAlpha(skin.keyText, 0x26)
            popupPaint.strokeWidth = 1f * density
            canvas.drawRoundRect(rect, corner, corner, popupPaint)
            popupPaint.style = Paint.Style.FILL

            val strokeIcon = preview.key.spec.icon?.takeIf { it.isStroke }
            if (strokeIcon != null) {
                val glyphSize = scaledTextSize(
                    previewHeight * 0.54f,
                    previewRect.width() * 0.62f,
                )
                StrokeGlyphRenderer.drawIcon(
                    canvas = canvas,
                    icon = strokeIcon,
                    cx = cx,
                    cy = top + previewHeight / 2f,
                    sizePx = glyphSize,
                    color = skin.popupText,
                )
            } else {
                popupTextPaint.color = skin.popupText
                val charCount = preview.label.length.coerceAtLeast(1)
                popupTextPaint.textSize = if (charCount > 1) {
                    scaledTextSize(
                        previewHeight * 0.38f,
                        previewRect.width() * 0.78f / charCount,
                    )
                } else {
                    scaledTextSize(
                        previewHeight * 0.52f,
                        previewRect.width() * 0.45f,
                    )
                }
                popupTextPaint.getFontMetrics(fmCache)
                canvas.drawText(
                    preview.label,
                    cx,
                    top + previewHeight / 2f - (fmCache.ascent + fmCache.descent) / 2f,
                    popupTextPaint,
                )
            }
            canvas.restore()
        }
    }

    /** 长按选择气泡：整块圆角底板 + 三格内容，选中的一格用主色块高亮。 */
    private fun drawLongPressChoice(canvas: Canvas) {
        val choice = longPressChoice ?: return
        drawChoiceBubble(
            canvas,
            choice.left,
            choice.top,
            choice.cellWidth,
            choice.height,
            choice.cells,
            choice.slot,
        )
    }

    /** 快捷标点的提示气泡：与长按气泡同一套底板，只有一格且高亮。 */
    private fun drawFlickBubble(canvas: Canvas) {
        val bubble = flickBubble ?: return
        drawChoiceBubble(
            canvas,
            bubble.left,
            bubble.top,
            bubble.width,
            FLICK_BUBBLE_HEIGHT_DP * density,
            bubble.cells,
            0,
        )
    }

    /** 气泡底板与格子，长按选择与快捷标点提示共用。 */
    private fun drawChoiceBubble(
        canvas: Canvas,
        left: Float,
        top: Float,
        cellWidth: Float,
        height: Float,
        cells: List<KeyBubbleCell>,
        slot: Int,
    ) {
        val bottom = top + height
        val right = left + cellWidth * cells.size
        val baseCorner = min(skin.cornerRadiusDp * density, height / 2f)

        popupPaint.color = skin.popupBackground
        rect.set(left, top, right, bottom)
        canvas.drawRoundRect(rect, baseCorner, baseCorner, popupPaint)

        popupPaint.style = Paint.Style.STROKE
        popupPaint.color = withAlpha(skin.keyText, 0x26)
        popupPaint.strokeWidth = 1f * density
        canvas.drawRoundRect(rect, baseCorner, baseCorner, popupPaint)
        popupPaint.style = Paint.Style.FILL

        // 一格多字（退格的「清空 / 撤销」）按字数摊开，字面占比与单字格一致
        val longest = cells.maxOfOrNull { it.text.length }?.coerceAtLeast(1) ?: 1
        popupTextPaint.textSize = scaledTextSize(
            cellWidth * 0.5f / longest,
            height * 0.5f,
        )
        popupTextPaint.getFontMetrics(fmCache)
        val baseline = top + height / 2f - (fmCache.ascent + fmCache.descent) / 2f
        cells.forEachIndexed { index, cell ->
            val cellLeft = left + index * cellWidth
            val cellCenter = cellLeft + cellWidth / 2f
            if (index == slot) {
                val inset = 3f * density
                rect.set(cellLeft + inset, top + inset, cellLeft + cellWidth - inset, bottom - inset)
                val corner = min(skin.cornerRadiusDp * density, rect.height() / 2f)
                popupPaint.color = skin.candidateHighlight
                canvas.drawRoundRect(rect, corner, corner, popupPaint)
                popupTextPaint.color = highlightTextColor(skin.candidateHighlight)
            } else {
                popupTextPaint.color = skin.popupText
            }
            canvas.drawText(cell.text, cellCenter, baseline, popupTextPaint)
        }
    }

    /** 高亮块上的文字颜色，浅色块用深字。 */
    private fun highlightTextColor(color: Int): Int {
        val luminance = (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f
        return if (luminance > 0.62f) 0xFF1B1D21.toInt() else Color.WHITE
    }

    private fun pressProgress(key: KeyRect): Float {
        var value = 0f
        pressVisuals.values.forEach { visual ->
            if (visual.key === key && visual.progress > value) value = visual.progress
        }
        return value
    }

    private fun isKeyPressed(effectId: String): Boolean =
        pointers.values.any { it.keyId == effectId && !it.cancelled && it.flick == null } ||
            externalPointers.values.any { it.keyId == effectId }

    /** 只重绘给定区域：跟上一帧的区域合并成一块后外扩一圈刷掉。 */
    private fun invalidateArea(left: Float, top: Float, right: Float, bottom: Float, dirty: Rect) {
        val pad = DIRTY_PAD_DP * density
        val l = (left - pad).toInt()
        val t = (top - pad).toInt()
        val r = (right + pad).toInt()
        val b = (bottom + pad).toInt()
        if (dirty.isEmpty) {
            dirty.set(l, t, r, b)
            invalidate(l, t, r, b)
            return
        }
        invalidate(
            min(l, dirty.left),
            min(t, dirty.top),
            max(r, dirty.right),
            max(b, dirty.bottom),
        )
        dirty.set(l, t, r, b)
    }

    /** 重绘一个按键的范围。 */
    private fun invalidateKeyArea(key: KeyRect, dirty: Rect) {
        invalidateArea(key.left, key.top, key.right, key.bottom, dirty)
    }

    /** 重绘按键气泡与它下面的按键。 */
    private fun invalidatePreviewArea(key: KeyRect, dirty: Rect) {
        previewBounds(key, previewRect)
        invalidateArea(
            min(key.left, previewRect.left),
            min(key.top, previewRect.top),
            max(key.right, previewRect.right),
            max(key.bottom, previewRect.bottom),
            dirty,
        )
    }

    /** 按下时给有字符的键挂一个指示气泡。 */
    private fun startKeyPreview(pointerId: Int, key: KeyRect) {
        if (!keyPreviewEnabled) return
        // 占位键没有键面，气泡弹出来只会盖住独立视图
        if (key.spec.action == KeyAction.HANDWRITING || key.spec.action == KeyAction.VOICE_PAD) return
        val label = KeyBubbles.preview(key.spec) ?: return
        val preview = KeyPreview(key, label)
        keyPreviews[pointerId] = preview
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 70L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { animation ->
                preview.progress = animation.animatedValue as Float
                invalidatePreviewArea(preview.key, preview.dirty)
            }
        }
        preview.animator = animator
        animator.start()
    }

    private fun releaseKeyPreview(pointerId: Int) {
        val preview = keyPreviews.remove(pointerId) ?: return
        preview.animator?.cancel()
        invalidatePreviewArea(preview.key, preview.dirty)
    }

    private fun clearKeyPreviews() {
        val previews = keyPreviews.values.toList()
        keyPreviews.clear()
        previews.forEach {
            it.animator?.cancel()
            invalidatePreviewArea(it.key, it.dirty)
        }
    }

    private fun startPressVisual(pointerId: Int, key: KeyRect, x: Float, y: Float) {
        if (!effectsEnabled) return
        if (!effectOptions.pressAnimation && !effectOptions.keyPopup) return
        val visual = PressVisual(key, x, y)
        pressVisuals[pointerId] = visual
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 70L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { animation ->
                visual.progress = animation.animatedValue as Float
                invalidateKeyArea(visual.key, visual.dirty)
            }
        }
        visual.animator = animator
        animator.start()
    }

    private fun releaseVisual(pointerId: Int) {
        val visual = pressVisuals[pointerId] ?: return
        if (visual.released) return
        visual.released = true
        visual.animator?.cancel()
        val animator = ValueAnimator.ofFloat(visual.progress, 0f).apply {
            duration = 90L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                visual.progress = animation.animatedValue as Float
                invalidateKeyArea(visual.key, visual.dirty)
            }
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (pressVisuals[pointerId] === visual) pressVisuals.remove(pointerId)
                invalidateKeyArea(visual.key, visual.dirty)
            }
        })
        visual.animator = animator
        animator.start()
    }

    private fun startRipple(key: KeyRect, x: Float, y: Float) {
        if (!effectsEnabled || !effectOptions.ripple) return
        // 占位键没有键面，涟漪画出来只会落在独立视图上
        if (key.spec.action == KeyAction.HANDWRITING || key.spec.action == KeyAction.VOICE_PAD) return
        val ripple = Ripple(key, x, y)
        ripples += ripple
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = effectOptions.rippleDurationMs.coerceIn(80L, 600L)
            interpolator = LinearInterpolator()
            addUpdateListener { animation ->
                ripple.progress = animation.animatedValue as Float
                invalidateKeyArea(ripple.key, ripple.dirty)
            }
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                ripples.remove(ripple)
                invalidateKeyArea(ripple.key, ripple.dirty)
            }
        })
        ripple.animator = animator
        animator.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val current = liveMetrics ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                handlePointerDown(event, event.actionIndex, current)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                handleMove(event)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                finishPointer(event.getPointerId(event.actionIndex), commit = true)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                pointers.keys.toList().forEach { finishPointer(it, commit = false) }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handlePointerDown(event: MotionEvent, index: Int, current: KeyboardMetrics) {
        val pointerId = event.getPointerId(index)
        val x = event.getX(index)
        val y = event.getY(index)
        val key = current.hitTest(x, y, adaptiveHitContextProvider?.invoke())
        if (key == null) {
            ViewTrace.on("key") { "按下没有落在键上 $x,$y" }
            return
        }
        // 占位区只是给手写画板 / 语音键让位，这里不接这颗指针，也不给任何按键反馈
        if (key.spec.action == KeyAction.HANDWRITING || key.spec.action == KeyAction.VOICE_PAD) return
        val backspace = key.spec.action == KeyAction.BACKSPACE
        // 开了快速清空时退格键认上下滑；没开时仍然是普通键，按下立刻删一个字
        val quickClear = backspace && backspaceQuickClear
        // 退格的上下滑由 handleMove 按一个键高单独判定，不能进通用 flick 分支；手写全键盘延后提交时也不走内部 flick
        val flickEnabled = !backspace && !deferKeyCommit &&
            (!key.spec.isTool && (key.spec.swipeUp.isNotEmpty() || key.spec.swipeDown.isNotEmpty() ||
                key.spec.swipeUpAction != null || key.spec.swipeDownAction != null))
        val keyId = keyIdOf(key)
        val state = PointerState(
            pointerId,
            key,
            keyId,
            x,
            y,
            flickEnabled,
            deferred = deferKeyCommit || (if (backspace) quickClear else flickEnabled),
            metrics = current,
        )
        // 按下时组字气泡有内容、且开着「清空预编辑」，这一下左滑清空组字
        val preeditShown = preeditContentProvider?.invoke() == true
        state.clearPreeditOnly = backspace && backspaceClearPreeditEnabled && preeditShown
        // 按住开始时气泡里有内容，这一串连删就只管把组字删完（关掉「连续删除」时）
        repeatStartedWithPreedit = backspace && preeditShown
        pointers[pointerId] = state
        pointerDirty.setEmpty()

        onPressFeedback?.invoke(key.spec)
        notifyKeyTouch(key, x, y)
        triggerKeyEffectDown(key, x, y, keyId)

        if (!state.deferred) {
            listener?.onKey(key.spec)
        }
        // 抬手才删的退格同样要能按住连删，第一次删除落在长按延迟之后
        if (pointers[pointerId] === state && backspace) {
            startRepeat(pointerId, key.spec)
        }
        if (pointers[pointerId] !== state) {
            invalidate()
            return
        }

        runCatching { startPressVisual(pointerId, key, x, y) }
        runCatching { startRipple(key, x, y) }
        runCatching { startKeyPreview(pointerId, key) }
        scheduleLongPress(state)
        invalidate()
    }

    private fun handleMove(event: MotionEvent) {
        for (index in 0 until event.pointerCount) {
            val pointerId = event.getPointerId(index)
            val state = pointers[pointerId] ?: continue
            if (state.flick != null) {
                // 退格的清空 / 撤销按反方向滑回同样距离撤回，气泡一起收起
                if (state.flickOnRelease) {
                    val y = event.getY(index)
                    val reverse = when (state.flick) {
                        KeyFlick.UP -> y - state.flickLockY
                        KeyFlick.DOWN -> state.flickLockY - y
                        else -> 0f
                    }
                    if (reverse >= state.key.height * quickClearRatio) {
                        state.flick = null
                        state.flickOnRelease = false
                        clearFlickBubble(pointerId)
                        invalidate()
                    }
                }
                continue
            }
            val x = event.getX(index)
            val y = event.getY(index)
            val dx = x - state.downX
            val dy = y - state.downY

            if (!state.moved && hypot(dx, dy) > touchSlop) {
                state.moved = true
                cancelLongPress(state)
            }

            // 退格上滑清空输入框、下滑撤销：按一个键高的距离判，比普通上滑更严格
            if (state.key.spec.action == KeyAction.BACKSPACE && backspaceQuickClear &&
                !state.cancelled && state.flick == null &&
                abs(dy) >= state.key.height * quickClearRatio && abs(dy) > abs(dx)
            ) {
                val direction = if (dy < 0f) KeyFlick.UP else KeyFlick.DOWN
                state.flick = direction
                state.moved = true
                cancelLongPress(state)
                stopRepeat()
                releaseVisual(pointerId)
                releaseKeyPreview(pointerId)
                triggerKeyEffectUp(state.keyId)
                // 清空与撤销要改输入框，等抬手再执行，气泡全程留着
                state.flickOnRelease = true
                state.flickLockY = y
                showFlickBubble(
                    pointerId,
                    state.key,
                    KeyBubbles.backspaceSwipe(direction),
                    widthDp = BACKSPACE_BUBBLE_WIDTH_DP,
                )
                invalidate()
                continue
            }

            // 退格左滑：清空组字，或者按滑动距离连续删
            if (state.key.spec.action == KeyAction.BACKSPACE && !state.cancelled &&
                state.flick == null && abs(dx) >= abs(dy)
            ) {
                if (state.clearPreeditOnly) {
                    if (!state.preeditCleared && dx < -clearPreeditSlop) {
                        state.preeditCleared = true
                        cancelLongPress(state)
                        releaseVisual(pointerId)
                        triggerKeyEffectUp(state.keyId)
                        if (repeatPointerId == pointerId) stopRepeat()
                        runCatching { listener?.onClearPreedit() }
                        invalidate()
                    }
                    continue
                }
                // 关掉快速删除后，横向滑动不再连续删
                if (backspaceFastDeleteEnabled) {
                    val stepPx = BackspaceSwipe.STEP_DP * density
                    val totalUnits = BackspaceSwipe.units(dx, clearPreeditSlop, stepPx)
                    if (totalUnits > 0 && repeatPointerId == pointerId) stopRepeat()
                    val baseline = if (state.deferred && !state.repeatFired) 0 else 1
                    val extra = BackspaceSwipe.extraUnits(dx, clearPreeditSlop, stepPx, baseline)
                    if (extra > state.fastDeleteUnits) {
                        val steps = extra - state.fastDeleteUnits
                        state.fastDeleteUnits = extra
                        state.moved = true
                        cancelLongPress(state)
                        stopRepeat()
                        runCatching { listener?.onBackspaceFastDelete(steps) }
                        invalidate()
                    }
                    continue
                }
            }

            if (state.flickEnabled && !state.cancelled && !state.longPressed &&
                abs(dy) > touchSlop && abs(dy) >= abs(dx) * 1.15f
            ) {
                state.flick = if (dy < 0f) KeyFlick.UP else KeyFlick.DOWN
                cancelLongPress(state)
                runCatching { listener?.onKeyFlick(state.key.spec, state.flick!!) }
                releaseVisual(pointerId)
                releaseKeyPreview(pointerId)
                triggerKeyEffectUp(state.keyId)
                invalidate()
                continue
            }

            // 退格上滑要滑过一个键高，途中手指一定会先离开键面，这种竖向滑动不能在这里取消
            val verticalFlickPending = state.key.spec.action == KeyAction.BACKSPACE &&
                backspaceQuickClear && abs(dy) > abs(dx)
            if (state.metrics.hitTest(x, y) != state.key && !state.cancelled && !verticalFlickPending) {
                ViewTrace.on("key") { "滑出键外，取消 ${state.key.spec.label}" }
                state.cancelled = true
                state.inside = false
                cancelLongPress(state)
                releaseVisual(pointerId)
                releaseKeyPreview(pointerId)
                triggerKeyEffectUp(state.keyId)
                if (repeatPointerId == pointerId) stopRepeat()
                invalidate()
            }
        }
    }

    private fun finishPointer(pointerId: Int, commit: Boolean) {
        // 指针摘得比抬手补的那一下晚：那一下删除可能要求重排布局，
        // 提前摘掉的话服务会以为「已经松手」，退格这一拍就得当场动几何
        val state = pointers[pointerId]
        if (state == null) {
            ViewTrace.on("key") { "抬手时指针状态已不存在，按键丢失" }
            return
        }
        cancelLongPress(state)
        clearFlickBubble(pointerId)
        if (repeatPointerId == pointerId) stopRepeat()
        triggerKeyEffectUp(state.keyId)

        val flick = state.flick
        if (flick != null && state.flickOnRelease) {
            // 气泡跟着手势走完，松手这一刻才真正清空 / 撤销
            if (commit) runCatching { listener?.onKeyFlick(state.key.spec, flick) }
        } else if (flick == null && !state.cancelled) {
            // 已经滑出动作（左滑清空、左滑连删）或已经连删过的手指数过就不用再补一次点击
            val swiped = state.preeditCleared || state.fastDeleteUnits > 0 || state.repeatFired
            if (!swiped) {
                if (commit && state.deferred) listener?.onKey(state.key.spec)
                listener?.onKeyReleased(state.key.spec)
            }
        }
        pointers.remove(pointerId)
        releaseVisual(pointerId)
        releaseKeyPreview(pointerId)
        if (pointers.isEmpty()) stopRepeat()
        // 只重绘这个键，整屏的其它内容不受抬手影响
        invalidateKeyArea(state.key, pointerDirty)
    }

    private fun scheduleLongPress(state: PointerState) {
        val runnable = Runnable {
            if (pointers[state.pointerId] === state && !state.moved) {
                state.longPressed = true
                invalidate()
            }
        }
        state.longPressRunnable = runnable
        handler.postDelayed(runnable, ViewConfiguration.getLongPressTimeout().toLong())
    }

    private fun cancelLongPress(state: PointerState) {
        state.longPressRunnable?.let { handler.removeCallbacks(it) }
        state.longPressRunnable = null
    }

    private fun resetPressState() {
        if (pointers.isNotEmpty()) {
            ViewTrace.on("key") { "重建布局，清掉进行中的按键 ${pointers.keys.toList()}" }
        }
        pointers.values.forEach { cancelLongPress(it) }
        pointers.clear()
        externalPointers.clear()
        effectController.releaseAllKeys()
        stopRepeat()
        resetEffects()
    }

    private fun resetEffects() {
        val visuals = pressVisuals.values.toList()
        pressVisuals.clear()
        visuals.forEach { it.animator?.cancel() }
        val activeRipples = ripples.toList()
        ripples.clear()
        activeRipples.forEach { it.animator?.cancel() }
        clearKeyPreviews()
        longPressChoice = null
        flickBubble = null
        invalidate()
    }

    /** 装上按住连删；[delayMs] 是第一次删除等多久，重排后接着删时用连删间隔。 */
    private fun startRepeat(pointerId: Int, spec: KeySpec, delayMs: Long = repeatDelayMs) {
        if (pointers[pointerId] == null) return
        stopRepeat()
        repeatPointerId = pointerId
        val runnable = object : Runnable {
            override fun run() {
                // 重建布局会 resetPressState → stopRepeat，这时不能再自己续期，
                // 否则退格会一直重复下去，表现为「退格完之后打不出字」。
                if (repeatRunnable !== this || repeatPointerId != pointerId) return
                // 这个指针已经不在内部状态里（抬手事件被外部手势监听器吞掉）就收手
                if (pointers[pointerId] == null) {
                    stopRepeat()
                    return
                }
                // 关掉「连续删除」：长按只把组字删完，气泡空了就停手，不接着删输入框里的字
                if (!backspaceContinuousDelete && repeatStartedWithPreedit &&
                    preeditContentProvider?.invoke() != true
                ) {
                    stopRepeat()
                    return
                }
                // 连删每删一下都给一次反馈（音效 + 震动）
                pointers[pointerId]?.repeatFired = true
                // 已经没字可删了就不再震动/发声（删除本身照走，空删无副作用）
                if (repeatHasContentProvider?.invoke() != false) onPressFeedback?.invoke(spec)
                listener?.onKey(spec)
                if (repeatRunnable === this && repeatPointerId == pointerId) {
                    handler.postDelayed(this, backspaceRepeatIntervalMs.coerceIn(16L, 500L))
                }
            }
        }
        repeatRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun stopRepeat() {
        repeatRunnable?.let { handler.removeCallbacks(it) }
        repeatRunnable = null
        repeatPointerId = null
    }

    override fun onDetachedFromWindow() {
        morphAnimator?.cancel()
        morphAnimator = null
        cursorGlideAnimator?.cancel()
        cursorGlideAnimator = null
        cursorGlideAlpha = 0f
        cursorGlideTarget = 0f
        glideTrailPoints.clear()
        glideTrailReleaseAtMs = 0L
        resetPressState()
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun loadIcon(resId: Int): Drawable? =
        ContextCompat.getDrawable(context, resId)?.mutate()

    private fun keyShadowColor(): Int =
        if (isDark(skin.keyText)) 0x1A000000 else 0x33000000

    private fun isDark(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b < 128f
    }

    private fun contrastColor(color: Int): Int =
        if (isDark(color)) 0xFFFFFFFF.toInt() else 0xFF1B1D21.toInt()

    /** 把半透明颜色叠到底色上，得到实际画出来的观感色。 */
    private fun over(src: Int, dst: Int): Int {
        val sa = Color.alpha(src) / 255f
        val inv = 1f - sa
        return Color.argb(
            255,
            (Color.red(src) * sa + Color.red(dst) * inv).toInt().coerceIn(0, 255),
            (Color.green(src) * sa + Color.green(dst) * inv).toInt().coerceIn(0, 255),
            (Color.blue(src) * sa + Color.blue(dst) * inv).toInt().coerceIn(0, 255),
        )
    }

    private fun blendArgb(from: Int, to: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t).toInt()
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt()
        return Color.argb(a, r, g, b)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private companion object {
        const val MORPH_DURATION_MS = 140L

        /** 移光标遮罩淡入淡出的时长。 */
        const val CURSOR_GLIDE_FADE_MS = 160L

        /** 滑行轨迹彗星尾迹保留的时长。 */
        const val GLIDE_TRAIL_TAIL_MS = 280L

        /** 滑行抬手后彗星尾迹渐隐消失的时长。 */
        const val GLIDE_TRAIL_RELEASE_FADE_MS = 150L

        /** 移光标遮罩压暗的强度，1f 为全黑。 */
        const val GLIDE_SCRIM_ALPHA = 0.6f

        /** 箭头呼吸一个来回的时长。 */
        const val GLIDE_PULSE_MS = 900.0

        /** 移动停下后箭头保持高亮的时长。 */
        const val GLIDE_FOCUS_HOLD_MS = 460L

        /** 两侧箭头里两段 V 形相对键宽的位置。 */
        val GLIDE_CHEVRON_OFFSETS = floatArrayOf(0.15f, 1.35f)

        /** 局部重绘区域在键位外扩的余量。 */
        const val DIRTY_PAD_DP = 8f

        /** 选中键的描边粗细。 */
        const val SELECTION_RING_DP = 2f

        /** 选中框与按键边框之间的留白。 */
        const val SELECTION_GAP_DP = 2f

        /** 工具条里应用封面图标的半径上限。 */
        const val TOOL_APP_RADIUS_DP = 15f

        /** 应用封面图标外面那圈描边的粗细。 */
        const val TOOL_APP_RING_WIDTH_DP = 0.8f

        /** 应用封面图标按下时压上去的暗色与强度。 */
        val TOOL_APP_PRESSED_SCRIM = 0xFF000000.toInt()

        const val TOOL_APP_PRESSED_SCRIM_ALPHA = 0x66

        /** 选中键的底色不透明度。 */
        const val SELECTION_TINT_ALPHA = 0x2E

        /** 字号缩放的上限，用来放宽文字宽度的可用上限。 */
        const val MAX_FONT_SCALE = 1.5f

        /** 键底换了自定义色后，上滑提示相对反色的不透明度。 */
        const val HINT_ALPHA = 0.55f

        /** 快捷标点提示气泡的宽度。 */
        const val FLICK_BUBBLE_WIDTH_DP = 40f

        /** 退格「清空 / 撤销」气泡的宽度，两个字要放得下。 */
        const val BACKSPACE_BUBBLE_WIDTH_DP = 64f

        /** 快捷标点提示气泡的高度。 */
        const val FLICK_BUBBLE_HEIGHT_DP = 46f

        /** 按键贴图最多越出键面的距离。 */
        const val STICKER_MAX_OVERHANG_DP = 24f

        /** 按键贴图在键盘外沿可以越出的距离。 */
        const val STICKER_EDGE_OVERHANG_DP = 8f

        /** 按键贴图与相邻键面之间保留的最小距离。 */
        const val STICKER_NEIGHBOR_CLEARANCE_DP = 0.25f
    }
}
