// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import dev.yunluo.zheguang.core.KeyboardBackgroundImage
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 键盘背景图的高斯模糊：三趟方框模糊近似，在后台线程算好再交给绘制用。
 *
 * 模糊在缩小过的图（[WORK_WIDTH]）上做，画的时候再放大；半径按图宽取比例，
 * 所以真机、设置页预览与缩略图同一份模糊量看起来一致。
 */
object BackgroundBlur {

    /** 参与模糊的图最多缩到这么宽。 */
    private const val WORK_WIDTH = 640

    /** 缓存的字节上限：一张缩过的图约 1–4MB，来回拖滑条时够放几张。 */
    private const val CACHE_BYTES = 16 shl 20

    /** 方框模糊的趟数，三趟已经足够接近高斯。 */
    private const val PASSES = 3

    private class Entry(val source: WeakReference<Bitmap>, val blurred: Bitmap)

    /** 缩过的原图，滑条拖动时反复用，省掉每格都重缩一遍大图。 */
    private class Small(val source: WeakReference<Bitmap>, val bitmap: Bitmap)

    /** 一次模糊要算的东西。 */
    private class Plan(val key: String, val workWidth: Int, val radius: Int)

    private val cache = object : LruCache<String, Entry>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Entry): Int = value.blurred.byteCount
    }
    private val smallCache = LruCache<String, Small>(2)
    private val inFlight: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "keyboard-background-blur").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 最近要求的那一档，拖动滑条时只算它，排队的旧值直接跳过。 */
    @Volatile
    private var latestKey: String? = null

    /** 最近算好的一张，精确值还没好时先拿它顶着画，免得拖动滑条时闪一下原图。 */
    @Volatile
    private var last: Entry? = null

    /**
     * 绘制用：能画的模糊图；这一档还没算好时先给同一张图上一次的模糊，都没有返回 null。
     *
     * 需要新值时顺手排一次后台计算，算好回主线程调 [onReady]。
     *
     * @param source 背景图原位图
     * @param blur 模糊程度，0..1
     */
    fun drawable(source: Bitmap, blur: Float, onReady: () -> Unit): Bitmap? {
        val plan = plan(source, blur) ?: return null
        cache.get(plan.key)?.let { entry ->
            if (entry.source.get() === source) return entry.blurred
        }
        enqueue(plan, source, onReady, force = false)
        last?.let { entry ->
            if (entry.source.get() === source) return entry.blurred
        }
        return null
    }

    /** 预热：排一份模糊图进缓存，不参与「只算最新一档」的取舍。 */
    fun prewarm(source: Bitmap, blur: Float) {
        val plan = plan(source, blur) ?: return
        cache.get(plan.key)?.let { entry ->
            if (entry.source.get() === source) return
        }
        enqueue(plan, source, {}, force = true)
    }

    private fun enqueue(plan: Plan, source: Bitmap, onReady: () -> Unit, force: Boolean) {
        if (!force) latestKey = plan.key
        if (!inFlight.add(plan.key)) return
        executor.execute {
            try {
                if (!force && latestKey != plan.key) return@execute
                // 解不出来（硬件位图、已回收、内存不足）就当没模糊，别让绘制炸掉
                val small = runCatching { downscaled(source, plan.workWidth) }.getOrNull() ?: return@execute
                val blurred = runCatching { boxBlur(small, plan.radius, PASSES) }.getOrNull() ?: return@execute
                // 密度跟着原图，BitmapDrawable 算内在尺寸的口径才和原图一致
                blurred.density = source.density
                val entry = Entry(WeakReference(source), blurred)
                cache.put(plan.key, entry)
                last = entry
                if (!force) mainHandler.post(onReady)
            } finally {
                inFlight.remove(plan.key)
            }
        }
    }

    /** 这次模糊要算的工作宽与半径，不需要模糊时返回 null。 */
    private fun plan(source: Bitmap, blur: Float): Plan? {
        if (blur <= 0f || source.width <= 0 || source.height <= 0) return null
        val workWidth = min(source.width, WORK_WIDTH)
        val radius = KeyboardBackgroundImage(blur = blur).blurRadiusPx(workWidth.toFloat()).roundToInt()
        if (radius < 1) return null
        return Plan("${System.identityHashCode(source)}@$workWidth#$radius", workWidth, radius)
    }

    /** 等比缩到 [workWidth] 宽，同一张图与同一宽度只缩一次。 */
    private fun downscaled(source: Bitmap, workWidth: Int): Bitmap {
        val key = "${System.identityHashCode(source)}@$workWidth"
        smallCache.get(key)?.let { small ->
            if (small.source.get() === source) return small.bitmap
        }
        val height = max(1, (source.height * (workWidth.toFloat() / source.width)).roundToInt())
        val small = Bitmap.createScaledBitmap(source, workWidth, height, true)
        smallCache.put(key, Small(WeakReference(source), small))
        return small
    }

    /** 三趟方框模糊，结果是一张新的 ARGB_8888 图。 */
    private fun boxBlur(source: Bitmap, radius: Int, passes: Int): Bitmap {
        val width = source.width
        val height = source.height
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)
        val temp = IntArray(pixels.size)
        // 带透明区的图要先预乘：否则透明像素的 RGB 是 0，会把边界糊出一圈黑
        premultiply(pixels)
        repeat(passes) {
            blurRows(pixels, temp, width, height, radius)
            blurColumns(temp, pixels, width, height, radius)
        }
        unpremultiply(pixels)
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** 颜色通道乘上自身 alpha。 */
    private fun premultiply(pixels: IntArray) {
        for (index in pixels.indices) {
            val color = pixels[index]
            val alpha = color ushr 24
            if (alpha == 255) continue
            pixels[index] = (alpha shl 24) or
                ((((color shr 16) and 0xFF) * alpha / 255) shl 16) or
                ((((color shr 8) and 0xFF) * alpha / 255) shl 8) or
                ((color and 0xFF) * alpha / 255)
        }
    }

    /** 模糊完之后把颜色通道除回去。 */
    private fun unpremultiply(pixels: IntArray) {
        for (index in pixels.indices) {
            val color = pixels[index]
            val alpha = color ushr 24
            if (alpha == 255) continue
            if (alpha == 0) {
                pixels[index] = 0
                continue
            }
            val red = (((color shr 16) and 0xFF) * 255 / alpha).coerceAtMost(255)
            val green = (((color shr 8) and 0xFF) * 255 / alpha).coerceAtMost(255)
            val blue = ((color and 0xFF) * 255 / alpha).coerceAtMost(255)
            pixels[index] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
        }
    }

    /** 横向一趟，越界的点按边缘像素算。 */
    private fun blurRows(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
        val div = radius * 2 + 1
        for (y in 0 until height) {
            val row = y * width
            var a = 0
            var r = 0
            var g = 0
            var b = 0
            for (i in -radius..radius) {
                val c = src[row + i.coerceIn(0, width - 1)]
                a += c ushr 24
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
            }
            for (x in 0 until width) {
                dst[row + x] = (a / div shl 24) or (r / div shl 16) or (g / div shl 8) or (b / div)
                val out = src[row + (x - radius).coerceIn(0, width - 1)]
                val enter = src[row + (x + radius + 1).coerceIn(0, width - 1)]
                a += (enter ushr 24) - (out ushr 24)
                r += ((enter shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                g += ((enter shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                b += (enter and 0xFF) - (out and 0xFF)
            }
        }
    }

    /** 纵向一趟，越界的点按边缘像素算。 */
    private fun blurColumns(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
        val div = radius * 2 + 1
        for (x in 0 until width) {
            var a = 0
            var r = 0
            var g = 0
            var b = 0
            for (i in -radius..radius) {
                val c = src[i.coerceIn(0, height - 1) * width + x]
                a += c ushr 24
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
            }
            for (y in 0 until height) {
                dst[y * width + x] = (a / div shl 24) or (r / div shl 16) or (g / div shl 8) or (b / div)
                val out = src[(y - radius).coerceIn(0, height - 1) * width + x]
                val enter = src[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                a += (enter ushr 24) - (out ushr 24)
                r += ((enter shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                g += ((enter shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                b += (enter and 0xFF) - (out and 0xFF)
            }
        }
    }
}
