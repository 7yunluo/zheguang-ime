// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import dev.yunluo.zheguang.core.KeyboardBackgroundImage
import kotlin.math.max

/**
 * 键盘整块的底：圆角底色 + 背景图 + 描边。
 *
 * 候选栏与键区是两个视图，背景图必须画在这一层才能铺满整块键盘，
 * 圆角由这里自己裁，省掉上层再套一层 clipToOutline。
 */
class KeyboardSurfaceDrawable : Drawable() {

    /** 底色，带透明度。 */
    var color: Int = Color.TRANSPARENT

    /** 描边颜色与粗细（px）。 */
    var strokeColor: Int = Color.TRANSPARENT
    var strokeWidth: Float = 0f

    /** 四个角的圆角：[左上, 左上, 右上, 右上, 右下, 右下, 左下, 左下]。 */
    var cornerRadii: FloatArray = FloatArray(8)

    /** 背景图、透明度，以及相对键盘面的缩放与偏移。 */
    var image: Drawable? = null
    var imageScale: Float = 1f
    var imageOffsetX: Float = 0f
    var imageOffsetY: Float = 0f
    var imageAlpha: Int = 255

    /** 背景图的压暗程度，往图上盖一层黑。 */
    var darken: Float = 0f

    /** 背景图的高斯模糊程度，0 为不模糊。 */
    var imageBlur: Float = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val imageRect = RectF()
    private var drawableAlpha: Int = 255

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        path.reset()
        rect.set(bounds)
        path.addRoundRect(rect, cornerRadii, Path.Direction.CW)

        val baseAlpha = (Color.alpha(color) * drawableAlpha / 255f).toInt().coerceIn(0, 255)
        if (baseAlpha > 0) {
            paint.style = Paint.Style.FILL
            paint.color = (color and 0x00FFFFFF) or (baseAlpha shl 24)
            canvas.drawPath(path, paint)
        }

        image?.let { drawable ->
            val intrinsicWidth = drawable.intrinsicWidth
            val intrinsicHeight = drawable.intrinsicHeight
            if (intrinsicWidth > 0 && intrinsicHeight > 0) {
                // 基准尺寸按 cover 铺满键盘面，再整体乘缩放；位置收在图片盖满键盘的范围里
                val faceWidth = bounds.width().toFloat()
                val faceHeight = bounds.height().toFloat()
                val fit = KeyboardBackgroundImage(scale = imageScale, offsetX = imageOffsetX, offsetY = imageOffsetY)
                    .coveringBoard(intrinsicWidth.toFloat(), intrinsicHeight.toFloat(), faceWidth, faceHeight)
                val cover = max(faceWidth / intrinsicWidth, faceHeight / intrinsicHeight)
                val targetWidth = (intrinsicWidth * cover * fit.scale).coerceAtLeast(1f)
                val targetHeight = (intrinsicHeight * cover * fit.scale).coerceAtLeast(1f)
                val cx = bounds.left + faceWidth / 2f + fit.offsetX * faceWidth
                val cy = bounds.top + faceHeight / 2f + fit.offsetY * faceHeight
                val save = canvas.save()
                canvas.clipPath(path)
                val alpha = (imageAlpha * drawableAlpha / 255f).toInt().coerceIn(0, 255)
                // 模糊过的图缩过一圈，画到同一个目标矩形上就是同一块画面
                val blurred = (drawable as? BitmapDrawable)?.bitmap?.let { bitmap ->
                    if (imageBlur > 0f) BackgroundBlur.drawable(bitmap, imageBlur) { invalidateSelf() } else null
                }
                if (blurred != null) {
                    imageRect.set(
                        cx - targetWidth / 2f,
                        cy - targetHeight / 2f,
                        cx + targetWidth / 2f,
                        cy + targetHeight / 2f,
                    )
                    imagePaint.alpha = alpha
                    canvas.drawBitmap(blurred, null, imageRect, imagePaint)
                } else {
                    drawable.setAlpha(alpha)
                    drawable.setBounds(
                        (cx - targetWidth / 2f).toInt(),
                        (cy - targetHeight / 2f).toInt(),
                        (cx + targetWidth / 2f).toInt(),
                        (cy + targetHeight / 2f).toInt(),
                    )
                    drawable.draw(canvas)
                }
                canvas.restoreToCount(save)
            }

            // 压暗盖在图片上，不影响键盘底色本身的透明度
            if (darken > 0f) {
                val alpha = (darken.coerceIn(0f, 1f) * drawableAlpha).toInt().coerceIn(0, 255)
                if (alpha > 0) {
                    paint.style = Paint.Style.FILL
                    paint.color = alpha shl 24
                    canvas.drawPath(path, paint)
                }
            }
        }

        if (strokeWidth > 0f && Color.alpha(strokeColor) > 0) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokeWidth
            paint.color = strokeColor
            // 描边压在边界内侧，圆角才不会露到外面
            val inset = strokeWidth / 2f
            rect.set(
                bounds.left + inset,
                bounds.top + inset,
                bounds.right - inset,
                bounds.bottom - inset,
            )
            path.reset()
            path.addRoundRect(rect, cornerRadii, Path.Direction.CW)
            canvas.drawPath(path, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    /** 圆角按上下是否相等分开设，悬浮键盘四个角都圆。 */
    fun setCorners(radius: Float, roundedBottom: Boolean) {
        cornerRadii = if (roundedBottom) {
            floatArrayOf(radius, radius, radius, radius, radius, radius, radius, radius)
        } else {
            floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
        invalidateSelf()
    }
}
