// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import dev.yunluo.zheguang.handwriting.ScreenOcrEngine
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.translate.ScreenTranslateEngine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 侧边识屏悬浮按键服务：
 * 挂一个可拖动、贴边半隐的悬浮按键在屏幕侧边，在没有输入框/无法呼出键盘的应用里也能随时一键识屏翻译。
 */
class ScreenFloatingService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var windowManager: WindowManager
    private lateinit var buttonContainer: FrameLayout
    private lateinit var iconView: ImageView
    private lateinit var buttonParams: WindowManager.LayoutParams

    private var dismissZoneView: TextView? = null
    private var dismissZoneParams: WindowManager.LayoutParams? = null
    private var snapAnimator: ValueAnimator? = null

    private var translationOverlayView: View? = null
    private var translationController: ScreenTranslateOverlayController? = null

    private var dockedRight = true
    private var yRatio = 0.42f
    private var dragging = false
    private var inDismissZone = false

    private val idleTuckRunnable = Runnable { applyIdleTuck(true) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        isRunning = true
        activeService = this

        ensureNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        dockedRight = ZgSettings.screenFloatingRight(this)
        yRatio = ZgSettings.screenFloatingYRatio(this)
        createOverlayViews()
        scheduleIdleTuck()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopFloatingMode()
            return START_NOT_STICKY
        }
        updateButtonVisibility()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::buttonContainer.isInitialized) return
        val (screenW, screenH) = currentScreenSize()
        val sizePx = buttonSizePx()
        val maxY = (screenH - sizePx - dp(36)).coerceAtLeast(dp(48))
        buttonParams.x = dockedX(screenW, sizePx)
        buttonParams.y = (screenH * yRatio).roundToInt().coerceIn(dp(48), maxY)
        runCatching { windowManager.updateViewLayout(buttonContainer, buttonParams) }
        scheduleIdleTuck()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createOverlayViews() {
        val sizePx = buttonSizePx()
        val (screenW, screenH) = currentScreenSize()
        val maxY = (screenH - sizePx - dp(36)).coerceAtLeast(dp(48))

        iconView = ImageView(this).apply {
            setImageResource(R.drawable.ic_tool_screen_translate)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        buttonContainer = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(228, 28, 28, 34))
                setStroke(dp(1), Color.argb(85, 255, 255, 255))
            }
            elevation = dp(6).toFloat()
            contentDescription = "识屏翻译悬浮键"
            addView(iconView, FrameLayout.LayoutParams(sizePx, sizePx))
        }

        buttonParams = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dockedX(screenW, sizePx)
            y = (screenH * yRatio).roundToInt().coerceIn(dp(48), maxY)
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0

        buttonContainer.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    applyIdleTuck(false)
                    dragging = false
                    inDismissZone = false
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = buttonParams.x
                    startY = buttonParams.y
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        showDismissZone(true)
                    }
                    if (dragging) {
                        val (curW, curH) = currentScreenSize()
                        buttonParams.x = (startX + dx).roundToInt().coerceIn(0, (curW - sizePx).coerceAtLeast(0))
                        buttonParams.y = (startY + dy).roundToInt().coerceIn(dp(24), (curH - sizePx - dp(16)).coerceAtLeast(dp(24)))
                        runCatching { windowManager.updateViewLayout(buttonContainer, buttonParams) }
                        updateDismissHit(event.rawX, event.rawY, curW, curH)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val shouldDismiss = inDismissZone
                        showDismissZone(false)
                        dragging = false
                        inDismissZone = false
                        if (shouldDismiss) {
                            stopFloatingMode()
                        } else {
                            snapToNearestEdge()
                            scheduleIdleTuck()
                        }
                    } else {
                        scheduleIdleTuck()
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            onFloatingButtonTapped()
                        }
                    }
                    true
                }

                else -> false
            }
        }

        runCatching { windowManager.addView(buttonContainer, buttonParams) }
        updateButtonVisibility()
    }

    private fun onFloatingButtonTapped() {
        if (captureInProgress || translatingVisible) return
        ScreenProcess.refreshPrefs(this)
        val useCloudOcr = ZgSettings.screenOcrUseCloud(this)
        if (!useCloudOcr && !ScreenOcrEngine.isAvailable(this)) {
            Toast.makeText(this, "当前设备架构暂不支持本地识屏，可在翻译设置开启云端 OCR", Toast.LENGTH_SHORT).show()
            return
        }
        ScreenProcess.prewarm(this)

        captureInProgress = true
        updateButtonVisibility()

        // 先等 WindowManager 把悬浮按钮从画面隐去再抓帧，避免把自己截进去
        mainHandler.postDelayed({
            val (width, height, densityDpi) = currentDisplayTriple()
            if (ScreenCaptureService.hasLiveProjection()) {
                ScreenCaptureService.captureNextFrame(this, width, height, densityDpi)
            } else {
                launchPermissionWithWatchdog(this)
            }
        }, 70L)
    }

    private fun presentTranslationOverlay() {
        val bitmap = ScreenCaptureStore.take()
        if (bitmap == null || bitmap.isRecycled) {
            captureInProgress = false
            updateButtonVisibility()
            Toast.makeText(this, "未拿到屏幕截图", Toast.LENGTH_SHORT).show()
            return
        }
        dismissTranslationOverlay()
        translatingVisible = true
        captureInProgress = false
        updateButtonVisibility()

        val ctrl = ScreenTranslateOverlayController(this) {
            dismissTranslationOverlay()
        }
        val view = ctrl.createView(bitmap)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        translationController = ctrl
        translationOverlayView = view
        val added = runCatching {
            windowManager.addView(view, lp)
            view.requestApplyInsets()
            view.requestFocus()
            true
        }.getOrDefault(false)
        if (!added) {
            ctrl.destroy()
            translationController = null
            translationOverlayView = null
            translatingVisible = false
            updateButtonVisibility()
        }
    }

    private fun dismissTranslationOverlay() {
        translationOverlayView?.let { v ->
            runCatching { windowManager.removeViewImmediate(v) }
        }
        translationOverlayView = null
        translationController?.destroy()
        translationController = null
        translatingVisible = false
        captureInProgress = false
        updateButtonVisibility()
    }

    private fun snapToNearestEdge() {
        val (screenW, screenH) = currentScreenSize()
        val sizePx = buttonSizePx()
        val center = buttonParams.x + sizePx / 2
        val targetRight = center >= screenW / 2
        val targetX = dockedX(screenW, sizePx, targetRight)
        dockedRight = targetRight
        yRatio = (buttonParams.y.toFloat() / screenH.coerceAtLeast(1)).coerceIn(0.08f, 0.88f)
        ScreenProcess.refreshPrefs(this)
        ZgSettings.setScreenFloatingRight(this, dockedRight)
        ZgSettings.setScreenFloatingYRatio(this, yRatio)

        val fromX = buttonParams.x
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(fromX, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                if (!::buttonContainer.isInitialized) return@addUpdateListener
                buttonParams.x = anim.animatedValue as Int
                runCatching { windowManager.updateViewLayout(buttonContainer, buttonParams) }
            }
            start()
        }
    }

    private fun showDismissZone(show: Boolean) {
        if (show) {
            if (dismissZoneView == null) {
                val label = TextView(this).apply {
                    text = "拖到此处关闭悬浮键"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    gravity = Gravity.CENTER
                    setPadding(dp(18), dp(10), dp(18), dp(10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(20).toFloat()
                        setColor(Color.argb(210, 39, 39, 46))
                        setStroke(dp(1), Color.argb(90, 255, 255, 255))
                    }
                    elevation = dp(8).toFloat()
                }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    y = dp(48)
                }
                dismissZoneView = label
                dismissZoneParams = lp
                runCatching { windowManager.addView(label, lp) }
            }
            dismissZoneView?.visibility = View.VISIBLE
            updateDismissAppearance(false)
        } else {
            dismissZoneView?.visibility = View.GONE
        }
    }

    private fun updateDismissHit(rawX: Float, rawY: Float, screenW: Int, screenH: Int) {
        val hit = rawY >= screenH - dp(128) && abs(rawX - screenW * 0.5f) <= dp(105)
        if (hit != inDismissZone) {
            inDismissZone = hit
            updateDismissAppearance(hit)
        }
    }

    private fun updateDismissAppearance(hovered: Boolean) {
        val view = dismissZoneView ?: return
        view.text = if (hovered) "松手关闭识屏悬浮键" else "拖到此处关闭悬浮键"
        (view.background as? GradientDrawable)?.setColor(
            if (hovered) Color.argb(235, 220, 38, 38) else Color.argb(210, 39, 39, 46),
        )
    }

    private fun scheduleIdleTuck() {
        mainHandler.removeCallbacks(idleTuckRunnable)
        mainHandler.postDelayed(idleTuckRunnable, IDLE_TUCK_DELAY_MS)
    }

    private fun applyIdleTuck(tuck: Boolean) {
        if (!::buttonContainer.isInitialized) return
        mainHandler.removeCallbacks(idleTuckRunnable)
        val shift = if (tuck) (if (dockedRight) dp(12).toFloat() else -dp(12).toFloat()) else 0f
        val alpha = if (tuck) 0.58f else 1f
        buttonContainer.animate()
            .translationX(shift)
            .alpha(alpha)
            .setDuration(180L)
            .start()
    }

    private fun updateButtonVisibility() {
        if (!::buttonContainer.isInitialized) return
        val hidden = captureInProgress || translatingVisible
        buttonContainer.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        if (!hidden) scheduleIdleTuck()
    }

    private fun stopFloatingMode() {
        ScreenCaptureService.stopSession(this)
        stopSelf()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        snapAnimator?.cancel()
        if (activeService === this) activeService = null
        isRunning = false
        captureInProgress = false
        translatingVisible = false
        dismissTranslationOverlay()
        runCatching {
            if (::buttonContainer.isInitialized) windowManager.removeViewImmediate(buttonContainer)
        }
        dismissZoneView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        dismissZoneView = null
        serviceScope.cancel()
        ScreenCaptureService.stopSession(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun dockedX(screenW: Int, sizePx: Int, right: Boolean = dockedRight): Int {
        val margin = dp(6)
        return if (right) (screenW - sizePx - margin).coerceAtLeast(0) else margin
    }

    private fun buttonSizePx(): Int = dp(44)

    private fun currentScreenSize(): Pair<Int, Int> {
        val (w, h, _) = currentDisplayTriple()
        return w to h
    }

    private fun currentDisplayTriple(): Triple<Int, Int, Int> {
        val densityDpi = resources.displayMetrics.densityDpi.coerceAtLeast(160)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return Triple(bounds.width(), bounds.height(), densityDpi)
            }
        }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay?.getRealMetrics(dm)
        val w = dm.widthPixels.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = dm.heightPixels.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        return Triple(w.coerceAtLeast(1), h.coerceAtLeast(1), densityDpi)
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "识屏悬浮按键",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenFloatingService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tool_screen_translate)
            .setContentTitle("识屏悬浮按键已开启")
            .setContentText("点击屏幕侧边按钮即可识别当前画面文字并翻译")
            .addAction(Notification.Action.Builder(null, "关闭悬浮键", stopPi).build())
            .setOngoing(true)
            .build()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val CHANNEL_ID = "zheguang_screen_floating"
        private const val NOTIFICATION_ID = 7703
        private const val ACTION_STOP = "dev.yunluo.zheguang.ACTION_STOP_FLOATING"
        private const val IDLE_TUCK_DELAY_MS = 2_500L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var captureInProgress: Boolean = false

        @Volatile
        private var translatingVisible: Boolean = false

        @Volatile
        private var activeService: ScreenFloatingService? = null

        /**
         * 输入法主进程查悬浮服务是否在跑：服务在 `:screen` 进程，静态变量跨进程看不到，
         * 只能问系统。`getRunningServices` 对自己应用的服务仍然有效。
         */
        @Suppress("DEPRECATION")
        fun isActive(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                ?: return false
            val name = ScreenFloatingService::class.java.name
            return runCatching {
                am.getRunningServices(Int.MAX_VALUE).any {
                    it.service.packageName == context.packageName && it.service.className == name
                }
            }.getOrDefault(false)
        }

        fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

        fun requestOverlayPermission(context: Context) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.fromParts("package", context.packageName, null),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ScreenFloatingService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenFloatingService::class.java))
            ScreenCaptureService.stopSession(context)
        }

        fun setCaptureInProgress(inProgress: Boolean) {
            captureInProgress = inProgress
            activeService?.let { svc ->
                svc.mainHandler.post { svc.updateButtonVisibility() }
            }
        }

        fun setTranslatingVisible(visible: Boolean) {
            translatingVisible = visible
            if (visible) captureInProgress = false
            activeService?.let { svc ->
                svc.mainHandler.post { svc.updateButtonVisibility() }
            }
        }

        /**
         * 直接用 `TYPE_APPLICATION_OVERLAY` 展示翻译结果，完全不走 `startActivity`，
         * 避免切换到别的 App 后被系统「后台弹出界面」(如 HyperOS MIUIOP 10021) 拦截导致按钮消失。
         */
        fun showTranslationOverlay(): Boolean {
            val svc = activeService ?: return false
            svc.mainHandler.post { svc.presentTranslationOverlay() }
            return true
        }

        /**
         * 从后台尝试拉起录屏授权弹窗时加上看门狗：如果被系统拦截（Activity 未在 650ms 内拉起），
         * 立刻恢复悬浮球可见性并提示用户，绝不让按钮隐身卡死。
         */
        fun launchPermissionWithWatchdog(context: Context) {
            val launchedAt = SystemClock.uptimeMillis()
            runCatching { ScreenCapturePermissionActivity.launch(context) }.onFailure {
                setCaptureInProgress(false)
                return
            }
            val svc = activeService ?: return
            svc.mainHandler.postDelayed({
                if (isRunning && captureInProgress && ScreenCapturePermissionActivity.lastCreatedAtMs < launchedAt) {
                    setCaptureInProgress(false)
                    Toast.makeText(
                        svc.applicationContext,
                        "系统拦截了后台弹窗，请开启「后台弹出界面」或回到输入法重开识屏悬浮键",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }, 650L)
        }
    }
}
