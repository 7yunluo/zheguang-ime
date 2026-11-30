// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 输入法服务没有 Activity 身份，拉起透明任务栈向系统申请一次录屏截帧授权。
 *
 * 拿到授权后交给 [ScreenCaptureService]：
 * - `prepareOnly = true`：仅建好投影会话待命（开启悬浮键时提前授权，切去别的 App 后点击零弹窗零切栈）；
 * - `prepareOnly = false`：授权后直接抓取一帧并展示译文。
 */
class ScreenCapturePermissionActivity : ComponentActivity() {

    private var prepareOnly = false

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val (width, height, densityDpi) = currentDisplaySize()
            ScreenCaptureService.startCapture(
                context = this,
                resultCode = result.resultCode,
                data = data,
                width = width,
                height = height,
                densityDpi = densityDpi,
                prepareOnly = prepareOnly,
            )
            if (prepareOnly) {
                Toast.makeText(this, "识屏悬浮键已就绪，在任意页面点击即可翻译", Toast.LENGTH_SHORT).show()
            }
        } else {
            ScreenFloatingService.setCaptureInProgress(false)
            Toast.makeText(
                this,
                if (prepareOnly) "未授予录屏权限，点击悬浮键时将再次询问" else "已取消识屏翻译",
                Toast.LENGTH_SHORT,
            ).show()
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastCreatedAtMs = SystemClock.uptimeMillis()
        prepareOnly = intent?.getBooleanExtra(EXTRA_PREPARE_ONLY, false) == true
        ScreenProcess.prewarm(this)
        // 悬浮键已有可用的录屏会话时不用再弹授权
        if (prepareOnly && ScreenCaptureService.hasLiveProjection()) {
            Toast.makeText(this, "识屏悬浮键已开启，点击即可识屏翻译", Toast.LENGTH_SHORT).show()
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            ScreenFloatingService.setCaptureInProgress(false)
            Toast.makeText(this, "当前设备不支持屏幕捕获", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        captureLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun currentDisplaySize(): Triple<Int, Int, Int> {
        val densityDpi = resources.displayMetrics.densityDpi.coerceAtLeast(160)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = wm?.maximumWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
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

    companion object {
        private const val EXTRA_PREPARE_ONLY = "prepare_only"

        @Volatile
        var lastCreatedAtMs: Long = 0L
            private set

        fun launch(context: Context, prepareOnly: Boolean = false) {
            val intent = Intent(context, ScreenCapturePermissionActivity::class.java).apply {
                putExtra(EXTRA_PREPARE_ONLY, prepareOnly)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
            }
            context.startActivity(intent)
        }
    }
}
