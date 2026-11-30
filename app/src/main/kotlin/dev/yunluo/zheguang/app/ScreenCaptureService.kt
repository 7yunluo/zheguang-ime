// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 单帧截图的内存传递槽（同进程内传递，避免大位图走 Intent/磁盘）。 */
internal object ScreenCaptureStore {
    private val slot = AtomicReference<Bitmap?>(null)

    fun put(bitmap: Bitmap) {
        slot.getAndSet(bitmap)?.recycle()
    }

    fun take(): Bitmap? = slot.getAndSet(null)

    fun clear() {
        slot.getAndSet(null)?.recycle()
    }
}

/**
 * 识屏结果点击「填入输入框」后的暂存文本，回宿主应用时自动写入。
 *
 * 识屏界面在独立的 `:screen` 进程，写入方与读取方（输入法主进程）不共享内存，
 * 所以用 cacheDir 里的一个小文件传递：第一行是时间戳，其余是正文。
 */
internal object PendingScreenTranslateInsert {
    private const val TTL_MS = 20_000L
    private const val FILE_NAME = "pending_screen_translate_insert"

    fun put(context: Context, value: String) {
        if (value.isBlank()) return
        runCatching {
            java.io.File(context.applicationContext.cacheDir, FILE_NAME)
                .writeText("${System.currentTimeMillis()}\n$value")
        }
    }

    fun consume(context: Context): String? {
        val file = java.io.File(context.applicationContext.cacheDir, FILE_NAME)
        if (!file.exists()) return null
        val raw = runCatching { file.readText() }.getOrNull()
        runCatching { file.delete() }
        raw ?: return null
        val split = raw.indexOf('\n')
        if (split <= 0) return null
        val createdAt = raw.substring(0, split).toLongOrNull() ?: return null
        if (System.currentTimeMillis() - createdAt > TTL_MS) return null
        return raw.substring(split + 1).takeIf { it.isNotBlank() }
    }
}

/**
 * 识屏截帧前台服务：
 * - 单次截屏（非悬浮模式）：按 Android 14+ 要求先 `startForeground(mediaProjection)` 取 1 帧后立刻停掉；
 * - 悬浮按键模式下：取完第 1 帧后把 `VirtualDisplay` 的 surface 置空待命（不产生帧消耗），
 *   下次点悬浮按钮直接复用同一会话毫秒级抓帧、无需重复弹窗；关闭悬浮模式时立即释放。
 */
class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var lastWidth = 0
    private var lastHeight = 0
    private var lastDensityDpi = 320
    private var currentPrepareOnly = false
    private val captured = AtomicBoolean(false)

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post { teardownAll(errorMessage = null) }
        }
    }

    private val firstCaptureTimeoutRunnable = Runnable {
        if (captured.compareAndSet(false, true)) {
            teardownAll(errorMessage = "截取屏幕超时，请重试")
            ScreenFloatingService.setCaptureInProgress(false)
        }
    }

    private val reuseCaptureTimeoutRunnable = Runnable {
        if (captured.compareAndSet(false, true)) {
            val w = lastWidth
            val h = lastHeight
            val dpi = lastDensityDpi
            teardownAll(errorMessage = null)
            // 某些系统版本或仅单应用授权切换后复用超时：自动退回重新拉起授权一次
            if (ScreenFloatingService.isRunning && w > 0 && h > 0) {
                ScreenFloatingService.launchPermissionWithWatchdog(applicationContext)
            } else {
                ScreenFloatingService.setCaptureInProgress(false)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SESSION -> {
                teardownAll(errorMessage = null)
                return START_NOT_STICKY
            }

            ACTION_CAPTURE_REUSE -> {
                val width = intent.getIntExtra(EXTRA_WIDTH, 0)
                val height = intent.getIntExtra(EXTRA_HEIGHT, 0)
                val densityDpi = intent.getIntExtra(EXTRA_DENSITY_DPI, 320)
                currentPrepareOnly = false
                if (width <= 0 || height <= 0 || !tryReuseCapture(width, height, densityDpi)) {
                    teardownAll(errorMessage = null)
                    ScreenFloatingService.launchPermissionWithWatchdog(applicationContext)
                }
                return START_NOT_STICKY
            }
        }

        ensureNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA)
        }
        val width = intent?.getIntExtra(EXTRA_WIDTH, 0) ?: 0
        val height = intent?.getIntExtra(EXTRA_HEIGHT, 0) ?: 0
        val densityDpi = intent?.getIntExtra(EXTRA_DENSITY_DPI, 320) ?: 320
        val prepareOnly = intent?.getBooleanExtra(EXTRA_PREPARE_ONLY, false) == true
        currentPrepareOnly = prepareOnly

        if (resultCode != Activity.RESULT_OK || data == null || width <= 0 || height <= 0) {
            teardownAll(errorMessage = "未获得屏幕捕获授权")
            ScreenFloatingService.setCaptureInProgress(false)
            return START_NOT_STICKY
        }

        // 等系统录屏授权弹窗与悬浮键退场后再抓第一帧
        mainHandler.postDelayed({
            beginVirtualDisplay(resultCode, data, width, height, densityDpi, prepareOnly)
        }, if (prepareOnly) 60L else CAPTURE_DELAY_MS)
        return START_NOT_STICKY
    }

    private fun beginVirtualDisplay(
        resultCode: Int,
        data: Intent,
        width: Int,
        height: Int,
        densityDpi: Int,
        prepareOnly: Boolean,
    ) {
        try {
            teardownProjectionOnly()
            val manager = getSystemService(MediaProjectionManager::class.java)
            val projection = manager?.getMediaProjection(resultCode, data)
            if (projection == null) {
                teardownAll("无法启动屏幕捕获")
                ScreenFloatingService.setCaptureInProgress(false)
                return
            }
            mediaProjection = projection
            lastWidth = width
            lastHeight = height
            lastDensityDpi = densityDpi
            captured.set(prepareOnly)

            val bgHandler = ensureCaptureHandler()
            projection.registerCallback(projectionCallback, bgHandler)
            val reader = if (prepareOnly) null else attachImageReader(width, height, bgHandler)
            virtualDisplay = projection.createVirtualDisplay(
                "ZheGuangScreenTranslate",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface,
                null,
                bgHandler,
            )
            activeInstance = this
            if (prepareOnly) {
                ScreenFloatingService.setCaptureInProgress(false)
            } else {
                mainHandler.postDelayed(firstCaptureTimeoutRunnable, CAPTURE_TIMEOUT_MS)
            }
        } catch (_: Throwable) {
            teardownAll("屏幕捕获被系统拒绝")
            ScreenFloatingService.setCaptureInProgress(false)
        }
    }

    private fun tryReuseCapture(width: Int, height: Int, densityDpi: Int): Boolean {
        val projection = mediaProjection ?: return false
        val vd = virtualDisplay ?: return false
        val bgHandler = captureHandler ?: return false
        return try {
            lastWidth = width
            lastHeight = height
            lastDensityDpi = densityDpi
            captured.set(false)
            vd.resize(width, height, densityDpi)
            val reader = attachImageReader(width, height, bgHandler)
            vd.setSurface(reader.surface)
            // 确保注册状态仍有效
            projection.hashCode()
            mainHandler.postDelayed(reuseCaptureTimeoutRunnable, REUSE_TIMEOUT_MS)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun attachImageReader(width: Int, height: Int, bgHandler: Handler): ImageReader {
        runCatching {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            if (captured.get()) return@setOnImageAvailableListener
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                if (!captured.compareAndSet(false, true)) return@setOnImageAvailableListener
                val bitmap = imageToBitmap(image, width, height)
                mainHandler.post {
                    mainHandler.removeCallbacks(firstCaptureTimeoutRunnable)
                    mainHandler.removeCallbacks(reuseCaptureTimeoutRunnable)
                    if (bitmap != null) {
                        ScreenCaptureStore.put(bitmap)
                        if (ScreenFloatingService.isRunning) {
                            parkProjection()
                            if (!ScreenFloatingService.showTranslationOverlay()) {
                                ScreenTranslateActivity.launch(applicationContext)
                            }
                        } else {
                            teardownAll(errorMessage = null)
                            ScreenTranslateActivity.launch(applicationContext)
                        }
                    } else {
                        teardownAll(errorMessage = "屏幕图像读取失败")
                        ScreenFloatingService.setCaptureInProgress(false)
                    }
                }
            } finally {
                image.close()
            }
        }, bgHandler)
        return reader
    }

    private fun ensureCaptureHandler(): Handler {
        captureHandler?.let { return it }
        val thread = HandlerThread("zg-screen-capture").apply { start() }
        captureThread = thread
        return Handler(thread.looper).also { captureHandler = it }
    }

    /** 悬浮模式下把 VirtualDisplay 挂空 surface 暂停出帧，保留投影会话供下次点击复用。 */
    private fun parkProjection() {
        runCatching { virtualDisplay?.setSurface(null) }
        runCatching {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        }
        imageReader = null
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || rowStride <= 0) return null
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        val raw = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(buffer)
        if (paddedWidth == width) return raw
        val cropped = Bitmap.createBitmap(raw, 0, 0, width, height)
        raw.recycle()
        return cropped
    }

    private fun teardownProjectionOnly() {
        mainHandler.removeCallbacks(firstCaptureTimeoutRunnable)
        mainHandler.removeCallbacks(reuseCaptureTimeoutRunnable)
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null
    }

    private fun teardownAll(errorMessage: String?) {
        if (activeInstance === this) activeInstance = null
        teardownProjectionOnly()
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
        if (!errorMessage.isNullOrBlank()) {
            Toast.makeText(applicationContext, errorMessage, Toast.LENGTH_SHORT).show()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        teardownProjectionOnly()
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "识屏翻译",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tool_screen_translate)
            .setContentTitle("识屏翻译通道已就绪")
            .setOngoing(true)
            .build()

    companion object {
        private const val CHANNEL_ID = "zheguang_screen_capture"
        private const val NOTIFICATION_ID = 7702
        private const val CAPTURE_DELAY_MS = 220L
        private const val CAPTURE_TIMEOUT_MS = 3_500L
        private const val REUSE_TIMEOUT_MS = 750L

        private const val ACTION_CAPTURE_REUSE = "dev.yunluo.zheguang.ACTION_CAPTURE_REUSE"
        private const val ACTION_STOP_SESSION = "dev.yunluo.zheguang.ACTION_STOP_CAPTURE"

        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_DATA = "data"
        private const val EXTRA_WIDTH = "width"
        private const val EXTRA_HEIGHT = "height"
        private const val EXTRA_DENSITY_DPI = "density_dpi"
        private const val EXTRA_PREPARE_ONLY = "prepare_only"

        @Volatile
        private var activeInstance: ScreenCaptureService? = null

        fun hasLiveProjection(): Boolean {
            val inst = activeInstance ?: return false
            return inst.mediaProjection != null && inst.virtualDisplay != null
        }

        fun startCapture(
            context: Context,
            resultCode: Int,
            data: Intent,
            width: Int,
            height: Int,
            densityDpi: Int,
            prepareOnly: Boolean = false,
        ) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
                putExtra(EXTRA_WIDTH, width)
                putExtra(EXTRA_HEIGHT, height)
                putExtra(EXTRA_DENSITY_DPI, densityDpi)
                putExtra(EXTRA_PREPARE_ONLY, prepareOnly)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun captureNextFrame(
            context: Context,
            width: Int,
            height: Int,
            densityDpi: Int,
        ) {
            if (!hasLiveProjection()) {
                ScreenCapturePermissionActivity.launch(context)
                return
            }
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_CAPTURE_REUSE
                putExtra(EXTRA_WIDTH, width)
                putExtra(EXTRA_HEIGHT, height)
                putExtra(EXTRA_DENSITY_DPI, densityDpi)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopSession(context: Context) {
            if (activeInstance == null) return
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_STOP_SESSION
            }
            runCatching { context.startService(intent) }
        }
    }
}
