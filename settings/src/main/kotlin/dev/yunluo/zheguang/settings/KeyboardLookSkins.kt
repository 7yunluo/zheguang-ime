// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import dev.yunluo.zheguang.core.KeyboardFonts
import dev.yunluo.zheguang.core.KeyboardLook
import dev.yunluo.zheguang.core.KeyboardOrientation
import dev.yunluo.zheguang.core.ThemeTokens
import dev.yunluo.zheguang.imeview.KeyboardSkin
import dev.yunluo.zheguang.imeview.toKeyboardSkin
import java.io.File

/**
 * 按当前设置构建键盘皮肤。
 *
 * 输入法与设置页的预览都走这一处，背景图、按键贴图与导入的字体各自缓存一份。
 */
object KeyboardLookSkins {

    /** 字体缓存的条目数。 */
    private const val CACHE_SIZE = 6

    /** 贴图与工具栏自定义图标共用的缓存条目数（工具栏最多 7 颗，再留给按键贴图）。 */
    private const val STICKER_CACHE_SIZE = 24

    /** 缓存里表示这个文件读不出来。 */
    private val missing = Any()

    /** 背景图缓存按字节计价，上限取堆的八分之一并夹在 8–32MB 之间。 */
    private val backgroundCache = object : LruCache<String, Any>(
        (Runtime.getRuntime().maxMemory() / 8).toInt().coerceIn(8 shl 20, 32 shl 20),
    ) {
        override fun sizeOf(key: String, value: Any): Int =
            (value as? BitmapDrawable)?.bitmap?.byteCount ?: 1
    }
    private val typefaceCache = LruCache<String, Any>(CACHE_SIZE)
    private val stickerCache = LruCache<String, Any>(STICKER_CACHE_SIZE)

    /** 按当前设置构建完整皮肤：配色、底色不透明度、圆角、按键样式、背景图与字体。 */
    fun skin(
        context: Context,
        dark: Boolean = KeyboardPalettes.isDark(context),
        orientation: KeyboardOrientation = ZgSettings.backgroundOrientation(context),
    ): KeyboardSkin {
        val look = ZgSettings.keyboardLook(context)
        val image = look.backgrounds[orientation]
        return buildSkin(context, dark, look, orientation, background(context, image.fileName))
    }

    /** 用外面已经解好的背景图构建皮肤，设置页在 IO 线程先解大图时用。 */
    fun skin(
        context: Context,
        dark: Boolean,
        backgroundImage: Drawable?,
        orientation: KeyboardOrientation = ZgSettings.backgroundOrientation(context),
    ): KeyboardSkin =
        buildSkin(context, dark, ZgSettings.keyboardLook(context), orientation, backgroundImage)

    /** 用指定的外观、底色不透明度与圆角构建皮肤，设置页预览拖动中的临时值走这里。 */
    fun skin(
        context: Context,
        dark: Boolean,
        backgroundImage: Drawable?,
        look: KeyboardLook,
        boardAlpha: Float,
        cornerRadiusDp: Float,
        boardCornerRadiusDp: Float,
        orientation: KeyboardOrientation = ZgSettings.backgroundOrientation(context),
    ): KeyboardSkin = buildSkin(
        context,
        dark,
        look,
        orientation,
        backgroundImage,
        boardAlpha,
        cornerRadiusDp,
        boardCornerRadiusDp,
    )

    /** 连键盘配色一起指定，导入主题前按主题文件里的配色给每套配置画缩略图。 */
    fun skin(
        context: Context,
        dark: Boolean,
        backgroundImage: Drawable?,
        look: KeyboardLook,
        boardAlpha: Float,
        cornerRadiusDp: Float,
        boardCornerRadiusDp: Float,
        orientation: KeyboardOrientation,
        tokens: ThemeTokens,
        toolbarBackgroundImage: Drawable? = null,
    ): KeyboardSkin = buildSkin(
        context,
        dark,
        look,
        orientation,
        backgroundImage,
        boardAlpha,
        cornerRadiusDp,
        boardCornerRadiusDp,
        tokens,
        toolbarBackgroundImage,
    )

    private fun buildSkin(
        context: Context,
        dark: Boolean,
        look: KeyboardLook,
        orientation: KeyboardOrientation,
        backgroundImage: Drawable?,
        boardAlpha: Float = ZgSettings.keyboardAlpha(context),
        cornerRadiusDp: Float = ZgSettings.keyCornerRadius(context),
        boardCornerRadiusDp: Float = ZgSettings.keyboardCornerRadius(context),
        tokens: ThemeTokens = KeyboardPalettes.tokens(context, dark),
        toolbarBackgroundImage: Drawable? = null,
    ): KeyboardSkin {
        val image = look.backgrounds[orientation]
        val toolbarBgDrawable = toolbarBackgroundImage ?: background(context, look.toolbarBgImage)
        val base = tokens.toKeyboardSkin()
            .withBoardAlpha(boardAlpha)
            .copy(
                cornerRadiusDp = cornerRadiusDp,
                boardCornerRadiusDp = boardCornerRadiusDp,
                keyFillColor = look.keyFillColor,
                keyFillAlpha = look.keyFillAlpha,
                keyBorderColor = look.keyBorderColor,
                keyBorderAlpha = look.keyBorderAlpha,
                keyBorderWidthDp = look.keyBorderWidthDp,
                keyShadowEnabled = look.keyShadowEnabled,
                appearances = look.keyAppearances,
                backgroundImage = backgroundImage,
                backgroundImageAlpha = (image.alpha * 255f).toInt().coerceIn(0, 255),
                backgroundImageScale = image.scale,
                backgroundImageOffsetX = image.offsetX,
                backgroundImageOffsetY = image.offsetY,
                backgroundImageDarken = image.darken,
                backgroundImageBlur = image.blur,
                fontFamily = look.fontFamily,
                // 只有选了「自选字体」才用导入的字体文件，否则内置字体永远切不过去
                customTypeface = if (look.fontFamily == KeyboardFonts.CUSTOM) {
                    customTypeface(context, look.fontFile)
                } else {
                    null
                },
                fontScale = look.fontScale,
                candidatePillAlpha = look.candidatePillAlpha,
                candidatePillColor = look.candidatePillColor,
                candidateTextScale = look.candidateTextScale,
                fontColor = look.fontColor,
                toolbarBgColor = look.toolbarBgColor,
                toolbarBgAlpha = look.toolbarBgAlpha,
                toolbarBackgroundImage = toolbarBgDrawable,
                toolbarBgImageAlpha = look.toolbarBgImageAlpha,
                toolbarBgImageScale = look.toolbarBgImageScale,
                toolbarBgImageOffsetX = look.toolbarBgImageOffsetX,
                toolbarBgImageOffsetY = look.toolbarBgImageOffsetY,
                toolbarIconCornerRatio = look.toolbarIconCornerRatio,
                toolbarIconScale = look.toolbarIconScale,
                toolbarIconBorderColor = look.toolbarIconBorderColor,
                toolbarIconBorderWidthDp = look.toolbarIconBorderWidthDp,
                toolbarIcons = look.toolbarIcons,
            )
        // 设了文字颜色就整块换上，副标签沿用皮肤原本的不透明度
        return if (look.fontColor == 0) {
            base
        } else {
            base.copy(
                keyText = look.fontColor.withAlphaOf(base.keyText),
                keyHint = look.fontColor.withAlphaOf(base.keyHint),
                candidateText = look.fontColor.withAlphaOf(base.candidateText),
            )
        }
    }

    /** 只换成给定的颜色，不透明度沿用 [original]。 */
    private fun Int.withAlphaOf(original: Int): Int = (this and 0x00FFFFFF) or (original and 0xFF000000.toInt())

    /** 按键贴图。 */
    fun sticker(context: Context, name: String): Drawable? {
        val file = ZgSettings.keyStickerImageFile(context, name) ?: return null
        return bitmapDrawable(context, file, stickerCache, maxDimensionPx = 0)
    }

    /** 键盘背景图的位图，设置页可以在 IO 线程先取。 */
    fun background(context: Context, name: String): BitmapDrawable? {
        if (name.isEmpty()) return null
        val file = File(ZgSettings.keyBackgroundImageDir(context), name)
        if (!file.isFile) return null
        val metrics = context.resources.displayMetrics
        val maxSide = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1080)
        return bitmapDrawable(context, file, backgroundCache, maxDimensionPx = maxSide)
    }

    /** 丢掉背景图缓存，换图或移除背景图时调用。 */
    fun clearBackgroundImage() {
        backgroundCache.evictAll()
    }

    /** 导入的字体文件。 */
    private fun customTypeface(context: Context, fileName: String): Typeface? {
        if (fileName.isEmpty()) return null
        val file = File(ZgSettings.fontDir(context), fileName)
        if (!file.isFile) return null
        val key = cacheKey(file)
        typefaceCache.get(key)?.let { return it as? Typeface }
        val typeface = runCatching { Typeface.createFromFile(file) }.getOrNull()
        typefaceCache.put(key, typeface ?: missing)
        return typeface
    }

    /** 解码图片并与缓存里取到的同一份共用；超大图按 2 的幂降采样。 */
    private fun bitmapDrawable(
        context: Context,
        file: File,
        cache: LruCache<String, Any>,
        maxDimensionPx: Int,
    ): BitmapDrawable? {
        val key = cacheKey(file)
        cache.get(key)?.let { return it as? BitmapDrawable }
        val options = BitmapFactory.Options()
        if (maxDimensionPx > 0) {
            options.inJustDecodeBounds = true
            runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }
            var sample = 1
            val longest = maxOf(options.outWidth, options.outHeight)
            val shortest = minOf(options.outWidth, options.outHeight)
            if (longest > 0 && shortest > 0) {
                while (longest / sample > maxDimensionPx && shortest / (sample * 2) >= 1) {
                    sample *= 2
                }
            }
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
        }
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
        val drawable = bitmap?.let { BitmapDrawable(context.resources, it) }
        cache.put(key, drawable ?: missing)
        return drawable
    }

    /** 缓存键：文件名加修改时间。 */
    private fun cacheKey(file: File): String = "${file.name}@${file.lastModified()}"
}
