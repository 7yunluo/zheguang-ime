// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.content.Context
import android.graphics.Outline
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import dev.yunluo.zheguang.core.DevicePosture
import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyStyleIds
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardMetrics
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.KeyboardSpec
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 设置页里的真键盘预览：按真实键盘尺寸排版，再整体缩放到本视图宽度。
 *
 * 里面是真正的 [KeyboardView]，字体、贴图、边框、背景图位置和输入法里一模一样。
 */
class KeyboardPreviewView(context: Context) : FrameLayout(context) {

    /** 高亮成「已选中」的键位标识，键是 [KeyStyleIds.of] 的结果。 */
    var selectedKeyIds: Set<String> = emptySet()
        set(value) {
            if (field == value) return
            field = value
            keyboardView.selectedKeyIds = value
        }

    /** 非空时进入选键模式：点按只回调键位标识，不出字也不弹气泡。 */
    var onKeyPicked: ((String) -> Unit)? = null

    private val surface = FrameLayout(context)
    private val keyboardView = KeyboardView(context)
    private val surfaceDrawable = KeyboardSurfaceDrawable()
    private val density = resources.displayMetrics.density

    private var metrics: KeyboardMetrics? = null

    /** 真实键盘宽度，视图按它和自身宽度的比例整体缩放。 */
    private var realWidthPx = 1

    /** 键盘底部为导航栏留的高度，截图当缩略图时不算这一段。 */
    var bottomInsetPx = 0
        private set

    /** 缩放比例：真实键盘等比放进本视图里。 */
    private var scaleFactor = 1f

    /** 缩放后的键盘在本视图里居中留下的左边距与上边距。 */
    private var contentLeft = 0f
    private var contentTop = 0f

    /** 已经挂上过的贴图文件名，变了才清键盘里的贴图缓存。 */
    private var stickerSignature = ""

    /** 键盘背景的圆角（px）。 */
    private var cornerRadiusPx = 0f

    /** 上一次排版用的参数，没变就不重算布局。 */
    private var layoutSignature: Any? = null

    /** 上一次套用的皮肤（背景图位置参数归零后），没变就不重设皮肤。 */
    private var skinSignature: KeyboardSkin? = null

    /** 选键模式里按下时的落点与命中的键位。 */
    private var downX = 0f
    private var downY = 0f
    private var downKeyId: String? = null
    private var canceled = true

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** 顶部两个圆角、底部直角的轮廓，和输入法里键盘背景一致。 */
    private val topCornerOutline = object : ViewOutlineProvider() {
        private val path = Path()
        private val rect = RectF()

        override fun getOutline(view: View, outline: Outline) {
            val radius = cornerRadiusPx
            if (radius <= 0f) {
                outline.setRect(0, 0, view.width, view.height)
                return
            }
            // 往下多画一个圆角高，让底部保持直角
            path.reset()
            rect.set(0f, 0f, view.width.toFloat(), view.height + radius)
            path.addRoundRect(
                rect,
                floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f),
                Path.Direction.CW,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                outline.setPath(path)
            } else {
                @Suppress("DEPRECATION")
                outline.setConvexPath(path)
            }
        }
    }

    init {
        surface.background = surfaceDrawable
        surface.pivotX = 0f
        surface.pivotY = 0f
        surface.clipToOutline = true
        surface.outlineProvider = topCornerOutline
        surface.addView(keyboardView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(surface, LayoutParams(realWidthPx, 0))
    }

    /**
     * 按当前皮肤重新排版预览。
     *
     * @param realWidthPx 真实键盘宽度（一般是屏幕宽）
     * @param keyHeightDp 真实键盘的键高
     * @param stickerProvider 按文件名取按键贴图
     * @param punctMarks 九键左列标点条要画的标点
     * @param bottomInsetPx 键盘底部的导航留白
     * @param keyGapDp 同一行相邻按键的左右间距
     */
    fun bind(
        layout: KeyboardSpec,
        skin: KeyboardSkin,
        effectConfig: KeyboardEffectConfig,
        realWidthPx: Int,
        keyHeightDp: Float,
        stickerProvider: (String) -> Drawable?,
        punctMarks: List<String> = emptyList(),
        bottomInsetPx: Int = 0,
        keyGapDp: Float = KeyboardMetricsCalculator.DEFAULT_KEY_GAP_DP,
    ) {
        keyboardView.stickerProvider = stickerProvider
        keyboardView.punctMarks = punctMarks
        val layoutKey = listOf(layout, realWidthPx, keyHeightDp, bottomInsetPx, keyGapDp)
        if (metrics == null || layoutKey != layoutSignature) {
            layoutSignature = layoutKey
            relayout(layout, realWidthPx, keyHeightDp, bottomInsetPx, keyGapDp)
        }
        // 背景图的位置、大小、透明度走轻量入口，拖动时不重设整套皮肤
        val shown = skin.adaptedToWallpaper(realWidthPx.toFloat(), metrics?.totalHeight ?: 0f)
        val skinKey = shown.copy(
            backgroundImageScale = 0f,
            backgroundImageOffsetX = 0f,
            backgroundImageOffsetY = 0f,
            backgroundImageAlpha = 0,
            backgroundImageDarken = 0f,
            backgroundImageBlur = 0f,
            backdropColor = 0,
        )
        if (skinKey != skinSignature) {
            skinSignature = skinKey
            applySkin(shown, effectConfig)
        } else {
            keyboardView.setEffectConfig(effectConfig)
        }
        bindBackground(
            scale = skin.backgroundImageScale,
            offsetX = skin.backgroundImageOffsetX,
            offsetY = skin.backgroundImageOffsetY,
            alpha = skin.backgroundImageAlpha / 255f,
            darken = skin.backgroundImageDarken,
            blur = skin.backgroundImageBlur,
        )
    }

    /** 按真实键盘尺寸重算布局。 */
    private fun relayout(
        layout: KeyboardSpec,
        realWidthPx: Int,
        keyHeightDp: Float,
        bottomInsetPx: Int,
        keyGapDp: Float,
    ) {
        val width = realWidthPx.coerceAtLeast(1)
        this.realWidthPx = width
        this.bottomInsetPx = bottomInsetPx
        // 待机键盘：顶部没有候选栏
        val contentHeight = KeyboardMetricsCalculator.contentHeightPx(
            layout = layout,
            keyHeightDp = keyHeightDp,
            density = density,
            topBarDp = 0f,
        )
        val value = KeyboardMetricsCalculator.compute(
            layout = layout,
            widthPx = width,
            heightPx = contentHeight,
            density = density,
            posture = DevicePosture.COMPACT,
            bottomInsetPx = bottomInsetPx,
            keyGapDp = keyGapDp,
        )
        metrics = value
        keyboardView.setMetrics(value, animate = false)
        (surface.layoutParams as LayoutParams).apply {
            this.width = width
            height = value.totalHeight.toInt()
        }
        requestLayout()
        invalidate()
    }

    /** 换上新皮肤：键盘背景交给 surface，键区保持透明。 */
    private fun applySkin(skin: KeyboardSkin, effectConfig: KeyboardEffectConfig) {
        val radius = skin.boardCornerRadiusDp * density
        cornerRadiusPx = radius
        surfaceDrawable.color = skin.keyboardBackground
        surfaceDrawable.strokeColor = skin.keyStroke
        surfaceDrawable.strokeWidth = 1f * density
        surfaceDrawable.setCorners(radius, roundedBottom = false)
        surfaceDrawable.image = skin.backgroundImage
        surfaceDrawable.darken = skin.backgroundImageDarken
        surfaceDrawable.imageBlur = skin.backgroundImageBlur
        surfaceDrawable.invalidateSelf()
        surface.clipToOutline = radius > 0f
        surface.invalidateOutline()

        val stickers = (
            skin.appearances.values.map { it.stickerFile } +
                skin.toolbarIcons.values
            )
            .filter { it.isNotEmpty() }
            .sorted()
            .joinToString(",")
        if (stickers != stickerSignature) {
            stickerSignature = stickers
            keyboardView.clearStickerCache()
        }
        keyboardView.setSkin(
            skin.copy(
                keyboardBackground = 0x00000000,
                candidateBarBackground = 0x00000000,
                backgroundImage = null,
            ),
        )
        keyboardView.setEffectConfig(effectConfig)
        keyboardView.selectedKeyIds = selectedKeyIds
    }

    /** 只换背景图的缩放、偏移、不透明度、压暗与模糊，拖动时每帧走这条路。 */
    fun bindBackground(
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        alpha: Float,
        darken: Float,
        blur: Float = 0f,
    ) {
        val nextAlpha = (alpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        val nextDarken = darken.coerceIn(0f, 1f)
        val nextBlur = blur.coerceIn(0f, 1f)
        if (surfaceDrawable.imageScale == scale &&
            surfaceDrawable.imageOffsetX == offsetX &&
            surfaceDrawable.imageOffsetY == offsetY &&
            surfaceDrawable.imageAlpha == nextAlpha &&
            surfaceDrawable.darken == nextDarken &&
            surfaceDrawable.imageBlur == nextBlur
        ) {
            return
        }
        surfaceDrawable.imageScale = scale
        surfaceDrawable.imageOffsetX = offsetX
        surfaceDrawable.imageOffsetY = offsetY
        surfaceDrawable.imageAlpha = nextAlpha
        surfaceDrawable.darken = nextDarken
        surfaceDrawable.imageBlur = nextBlur
        surfaceDrawable.invalidateSelf()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val realWidth = realWidthPx.coerceAtLeast(1).toFloat()
        val realHeight = metrics?.totalHeight ?: (240f * density)
        val byWidth = if (width > 0) width / realWidth else 1f
        // 给了固定高度就按「适应边框」等比放进去，否则按宽度铺满
        val exactHeight = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        val height = if (exactHeight) MeasureSpec.getSize(heightMeasureSpec) else (realHeight * byWidth).roundToInt()
        scaleFactor = if (exactHeight && height > 0) min(byWidth, height / realHeight) else byWidth
        contentLeft = (width - realWidth * scaleFactor) / 2f
        contentTop = (height - realHeight * scaleFactor) / 2f
        surface.scaleX = scaleFactor
        surface.scaleY = scaleFactor
        // surface 按真实键盘像素尺寸测量，等比缩放只靠 scaleX / scaleY
        surface.measure(
            MeasureSpec.makeMeasureSpec(realWidth.toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(realHeight.toInt().coerceAtLeast(1), MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val x = contentLeft.roundToInt()
        val y = contentTop.roundToInt()
        surface.layout(x, y, x + surface.measuredWidth, y + surface.measuredHeight)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = onKeyPicked != null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val pick = onKeyPicked ?: return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downKeyId = keyIdAt(event.x, event.y)
                canceled = downKeyId == null
            }

            MotionEvent.ACTION_MOVE -> {
                if (!canceled && movedBeyondSlop(event.x, event.y)) canceled = true
            }

            MotionEvent.ACTION_UP -> {
                val id = downKeyId
                // 抬手落在另一个键上、或者中间拖过头，都当没点过
                if (!canceled && id != null && (keyIdAt(event.x, event.y) == id || !movedBeyondSlop(event.x, event.y))) {
                    pick(id)
                }
                downKeyId = null
            }

            MotionEvent.ACTION_CANCEL -> {
                canceled = true
                downKeyId = null
            }
        }
        return true
    }

    /** 视图坐标命中的可定制键位标识，工具条与手写占位键返回 null。 */
    fun keyIdAt(x: Float, y: Float): String? {
        val scale = if (scaleFactor > 0f) scaleFactor else 1f
        val spec = metrics?.hitTest((x - contentLeft) / scale, (y - contentTop) / scale)?.spec ?: return null
        if (spec.isTool || spec.action == KeyAction.HANDWRITING || spec.action == KeyAction.VOICE_PAD) return null
        return KeyStyleIds.of(spec)
    }

    /** 指定键位在本视图坐标里的矩形，找不到返回 null。 */
    fun keyBounds(styleId: String): RectF? {
        val scale = if (scaleFactor > 0f) scaleFactor else 1f
        val key = metrics?.keys
            ?.firstOrNull {
                !it.spec.isTool && it.spec.action != KeyAction.HANDWRITING &&
                    it.spec.action != KeyAction.VOICE_PAD && KeyStyleIds.of(it.spec) == styleId
            }
            ?: return null
        return RectF(
            contentLeft + key.left * scale,
            contentTop + key.top * scale,
            contentLeft + key.right * scale,
            contentTop + key.bottom * scale,
        )
    }

    /** 手指离开按下位置超没超过触摸阈值。 */
    private fun movedBeyondSlop(x: Float, y: Float): Boolean =
        hypot(x - downX, y - downY) > touchSlop
}
