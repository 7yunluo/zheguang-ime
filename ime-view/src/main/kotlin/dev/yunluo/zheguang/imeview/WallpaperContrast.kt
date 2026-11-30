// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import dev.yunluo.zheguang.core.ColorContrast
import dev.yunluo.zheguang.core.KeyboardBackgroundImage
import java.util.WeakHashMap

/**
 * 让直接压在背景图上的前景色跟着图的明暗走。
 *
 * 背景图会盖住键盘底色，工具条图标、候选药丸与文字、半透明键面的字都落在图上；
 * 按工具条那一条与键区各自的平均色挑对比度够的颜色，浅色图配深色皮肤时不再看不见。
 *
 * @param faceWidthPx 键盘面宽度（px），传 0 时按整张图取平均
 * @param faceHeightPx 键盘面高度（px），传 0 时按整张图取平均
 */
fun KeyboardSkin.adaptedToWallpaper(faceWidthPx: Float = 0f, faceHeightPx: Float = 0f): KeyboardSkin {
    val board = (keyboardBackground and 0x00FFFFFF) or (0xFF shl 24)
    val bitmap = (backgroundImage as? BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
    val toolbarBitmap = (toolbarBackgroundImage as? BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
    val hasCustomToolbarBg = toolbarBgColor != 0 || toolbarBitmap != null
    if (bitmap == null && !hasCustomToolbarBg) {
        return if (backdropColor != 0) this else copy(backdropColor = board, candidateBackdropColor = board)
    }
    val measurable = faceWidthPx > 0f && faceHeightPx > 0f
    val bandBottom = if (measurable) faceHeightPx * TOP_BAND_FRACTION else 0f
    val topBackdrop = if (bitmap != null) {
        val samples = wallpaperSamples(bitmap)
        regionColor(
            samples = samples,
            region = if (measurable) {
                imageRegion(bitmap, faceWidthPx, faceHeightPx, 0f, 0f, faceWidthPx, bandBottom)
            } else {
                FULL_IMAGE
            },
        ).darkened(backgroundImageDarken).over(backgroundImageAlpha, board)
    } else {
        board
    }
    val keyBackdrop = if (bitmap != null) {
        val samples = wallpaperSamples(bitmap)
        regionColor(
            samples = samples,
            region = if (measurable) {
                imageRegion(bitmap, faceWidthPx, faceHeightPx, 0f, bandBottom, faceWidthPx, faceHeightPx)
            } else {
                FULL_IMAGE
            },
        ).darkened(backgroundImageDarken).over(backgroundImageAlpha, board)
    } else {
        board
    }
    var toolbarBackdrop = topBackdrop
    if (toolbarBgColor != 0) {
        val alpha = (Color.alpha(toolbarBgColor) * toolbarBgAlpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        toolbarBackdrop = ColorContrast.composite((toolbarBgColor and 0x00FFFFFF) or (alpha shl 24), toolbarBackdrop)
    }
    if (toolbarBitmap != null) {
        val toolbarRegion = if (measurable) {
            KeyboardBackgroundImage(
                scale = toolbarBgImageScale,
                offsetX = toolbarBgImageOffsetX,
                offsetY = toolbarBgImageOffsetY,
            ).visibleRegion(
                imageWidth = toolbarBitmap.width.toFloat(),
                imageHeight = toolbarBitmap.height.toFloat(),
                faceWidth = faceWidthPx,
                faceHeight = bandBottom,
                left = 0f,
                top = 0f,
                right = faceWidthPx,
                bottom = bandBottom,
            )
        } else {
            FULL_IMAGE
        }
        val avg = regionColor(wallpaperSamples(toolbarBitmap), toolbarRegion)
        val alpha = (toolbarBgImageAlpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        toolbarBackdrop = avg.over(alpha, toolbarBackdrop)
    }
    val foreground = ColorContrast.readableOn(topBackdrop, candidateText)
    val toolForeground = ColorContrast.readableOn(toolbarBackdrop, candidateText)
    // 现有候选文字已经够清楚时保持设置里的配色，不够才换成黑或白
    val flip = foreground != candidateText
    val toolFlip = toolForeground != candidateText
    // 键面半透明时，键面上的字要按键底叠在背景图上的实际颜色来挑
    val keySurface = ColorContrast.composite(keyBackground, keyBackdrop)
    return copy(
        backdropColor = keyBackdrop,
        candidateBackdropColor = topBackdrop,
        toolIcon = if (toolFlip) toolForeground.withAlphaOf(toolIcon) else toolIcon,
        // 自己选了文字颜色就以它为准，不再按图反色
        candidateText = if (flip && !hasCustomFontColor) foreground.withAlphaOf(candidateText) else candidateText,
        candidateHighlight = ColorContrast.accentOn(topBackdrop, candidateHighlight),
        splitLine = if (flip) foreground.withAlphaOf(splitLine) else splitLine,
        keyText = if (hasCustomFontColor) keyText else ColorContrast.readableOn(keySurface, keyText).withAlphaOf(keyText),
        keyHint = if (hasCustomFontColor) keyHint else ColorContrast.readableOn(keySurface, keyHint).withAlphaOf(keyHint),
    )
}

/** 背景图的缩略取样，按位图缓存。 */
private val wallpaperSamplesCache = WeakHashMap<Bitmap, WallpaperSamples>()

/** 取样分辨率，够判断明暗又不必读整张大图。 */
private const val SAMPLE_SIZE = 64

/** 工具条与候选栏占键盘面高度的比例。 */
private const val TOP_BAND_FRACTION = 0.16f

/** 一块区域内的取样格数。 */
private const val REGION_STEPS = 12

/** 整张图的归一化区域。 */
private val FULL_IMAGE = floatArrayOf(0f, 0f, 1f, 1f)

/** 一张图的缩略像素与尺寸。 */
private class WallpaperSamples(val width: Int, val height: Int, val pixels: IntArray)

private fun wallpaperSamples(bitmap: Bitmap): WallpaperSamples {
    synchronized(wallpaperSamplesCache) { wallpaperSamplesCache[bitmap]?.let { return it } }
    val scaled = Bitmap.createScaledBitmap(bitmap, SAMPLE_SIZE, SAMPLE_SIZE, false)
    val pixels = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
    scaled.getPixels(pixels, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
    if (scaled !== bitmap) scaled.recycle()
    val samples = WallpaperSamples(SAMPLE_SIZE, SAMPLE_SIZE, pixels)
    synchronized(wallpaperSamplesCache) { wallpaperSamplesCache[bitmap] = samples }
    return samples
}

/** 归一化区域 [left, top, right, bottom] 的平均颜色，带平均不透明度。 */
private fun regionColor(samples: WallpaperSamples, region: FloatArray): Int {
    var red = 0L
    var green = 0L
    var blue = 0L
    var alpha = 0L
    repeat(REGION_STEPS) { row ->
        repeat(REGION_STEPS) { column ->
            val u = region[0] + (region[2] - region[0]) * (column + 0.5f) / REGION_STEPS
            val v = region[1] + (region[3] - region[1]) * (row + 0.5f) / REGION_STEPS
            val x = (u * samples.width).toInt().coerceIn(0, samples.width - 1)
            val y = (v * samples.height).toInt().coerceIn(0, samples.height - 1)
            val pixel = samples.pixels[y * samples.width + x]
            val a = Color.alpha(pixel).toLong()
            red += Color.red(pixel) * a
            green += Color.green(pixel) * a
            blue += Color.blue(pixel) * a
            alpha += a
        }
    }
    return if (alpha == 0L) {
        Color.TRANSPARENT
    } else {
        Color.argb(
            (alpha / (REGION_STEPS * REGION_STEPS)).toInt(),
            (red / alpha).toInt(),
            (green / alpha).toInt(),
            (blue / alpha).toInt(),
        )
    }
}

/** 键盘面上的一块矩形落在原图里的归一化区域。 */
private fun KeyboardSkin.imageRegion(
    bitmap: Bitmap,
    faceWidth: Float,
    faceHeight: Float,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
): FloatArray = KeyboardBackgroundImage(
    scale = backgroundImageScale,
    offsetX = backgroundImageOffsetX,
    offsetY = backgroundImageOffsetY,
).visibleRegion(
    imageWidth = bitmap.width.toFloat(),
    imageHeight = bitmap.height.toFloat(),
    faceWidth = faceWidth,
    faceHeight = faceHeight,
    left = left,
    top = top,
    right = right,
    bottom = bottom,
)

/** 把平均颜色按图片不透明度叠到键盘底色上。 */
private fun Int.over(imageAlpha: Int, backdrop: Int): Int {
    val opacity = (Color.alpha(this) * imageAlpha.coerceIn(0, 255) / 255).coerceIn(0, 255)
    return ColorContrast.composite((this and 0x00FFFFFF) or (opacity shl 24), backdrop)
}

/** 按比例压暗颜色，不透明度不变。 */
private fun Int.darkened(amount: Float): Int {
    if (amount <= 0f) return this
    val keep = 1f - amount.coerceIn(0f, 1f)
    fun channel(shift: Int): Int = (((this shr shift) and 0xFF) * keep).toInt().coerceIn(0, 255)
    return (this and 0xFF000000.toInt()) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/** 只换成给定的前景色，不透明度沿用 [original]。 */
private fun Int.withAlphaOf(original: Int): Int =
    (this and 0x00FFFFFF) or (original and 0xFF000000.toInt())
