// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.handwriting

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** :inference 进程里的手写服务，支持按模式异步预热、按需加载与空闲自动回收。 */
class HandwritingService : Service() {

    private var inference: HandwritingInference? = null
    private val idleHandler = Handler(Looper.getMainLooper())
    private val warmupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "zg-hw-warmup").apply { isDaemon = true }
    }
    private val idleReleaseRunnable = Runnable { releaseInference() }

    private val binder = object : IHandwritingService.Stub() {

        override fun loadModel(): Boolean {
            cancelIdleRelease()
            return shared().loadModel().also { scheduleIdleRelease() }
        }

        override fun warmupMode(mode: String?) {
            cancelIdleRelease()
            val targetMode = mode.orEmpty()
            warmupExecutor.execute {
                runCatching {
                    shared().loadForMode(targetMode)
                }
                scheduleIdleRelease()
            }
        }

        override fun isModelLoaded(): Boolean = synchronized(this@HandwritingService) {
            inference?.isModelLoaded() == true
        }

        override fun unloadModel() {
            cancelIdleRelease()
            releaseInference()
        }

        override fun recognize(
            xs: FloatArray?,
            ys: FloatArray?,
            counts: IntArray?,
            topK: Int,
            mode: String?,
        ): Array<String> {
            cancelIdleRelease()
            if (xs == null || ys == null || counts == null) {
                scheduleIdleRelease()
                return emptyArray()
            }
            return try {
                shared().recognize(xs, ys, counts, topK, mode.orEmpty())
            } finally {
                scheduleIdleRelease()
            }
        }

        override fun learn(
            xs: FloatArray?,
            ys: FloatArray?,
            counts: IntArray?,
            word: String?,
        ): Boolean {
            cancelIdleRelease()
            val current = synchronized(this@HandwritingService) {
                inference?.takeIf { it.isModelLoaded() }
            } ?: return false
            if (xs == null || ys == null || counts == null || word.isNullOrEmpty()) {
                scheduleIdleRelease()
                return false
            }
            return try {
                current.learn(xs, ys, counts, word)
            } finally {
                scheduleIdleRelease()
            }
        }

        override fun forget(word: String?): Boolean {
            cancelIdleRelease()
            val current = synchronized(this@HandwritingService) {
                inference?.takeIf { it.isModelLoaded() }
            } ?: return false
            return try {
                current.forget(word.orEmpty())
            } finally {
                scheduleIdleRelease()
            }
        }

        override fun warmupScreenOcr(): Boolean {
            cancelIdleRelease()
            return try {
                shared().loadForScreenOcr()
            } finally {
                scheduleIdleRelease()
            }
        }

        override fun recognizeScreen(imageFd: ParcelFileDescriptor?): Array<String> {
            cancelIdleRelease()
            if (imageFd == null) {
                scheduleIdleRelease()
                return emptyArray()
            }
            return try {
                val bitmap = readBitmapFromFd(imageFd) ?: return emptyArray()
                val lines = try {
                    shared().recognizeScreen(bitmap)
                } finally {
                    bitmap.recycle()
                }
                val out = ArrayList<String>(lines.size * 7)
                for (line in lines) {
                    out += line.box.left.toString()
                    out += line.box.top.toString()
                    out += line.box.right.toString()
                    out += line.box.bottom.toString()
                    out += line.score.toString()
                    out += if (line.isVertical) "1" else "0"
                    out += line.text
                }
                out.toTypedArray()
            } catch (_: Throwable) {
                emptyArray()
            } finally {
                runCatching { imageFd.close() }
                scheduleIdleRelease()
            }
        }
    }

    private fun readBitmapFromFd(pfd: ParcelFileDescriptor): Bitmap? = runCatching {
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val data = DataInputStream(input)
            val width = data.readInt()
            val height = data.readInt()
            if (width <= 0 || height <= 0 || width > 8192 || height > 8192) return@runCatching null
            val byteCount = width * height * 4
            val pixels = ByteArray(byteCount)
            data.readFully(pixels)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            }
        }
    }.getOrNull()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            cancelIdleRelease()
            releaseInference()
        }
    }

    override fun onDestroy() {
        cancelIdleRelease()
        warmupExecutor.shutdownNow()
        releaseInference()
        super.onDestroy()
    }

    private fun cancelIdleRelease() {
        idleHandler.removeCallbacks(idleReleaseRunnable)
    }

    private fun scheduleIdleRelease() {
        cancelIdleRelease()
        idleHandler.postDelayed(idleReleaseRunnable, IDLE_RELEASE_MS)
    }

    private fun releaseInference() {
        synchronized(this@HandwritingService) {
            inference?.unloadModel()
            inference = null
        }
    }

    /** 拿到（必要时先建）推理实例。 */
    private fun shared(): HandwritingInference = synchronized(this) {
        inference ?: HandwritingInference(applicationContext).also { inference = it }
    }

    private companion object {
        const val IDLE_RELEASE_MS = 300_000L
    }
}
