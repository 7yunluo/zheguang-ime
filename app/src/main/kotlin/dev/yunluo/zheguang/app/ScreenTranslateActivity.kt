// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge

/**
 * 识屏翻译全屏页（从翻译栏直接单次触发、未开侧边悬浮键时使用）。
 */
class ScreenTranslateActivity : ComponentActivity() {

    private var controller: ScreenTranslateOverlayController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        val bitmap = ScreenCaptureStore.take()
        if (bitmap == null || bitmap.isRecycled) {
            Toast.makeText(this, "未拿到屏幕截图", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        ScreenFloatingService.setTranslatingVisible(true)
        val ctrl = ScreenTranslateOverlayController(this) { finish() }
        controller = ctrl
        setContentView(ctrl.createView(bitmap))
    }

    override fun onStart() {
        super.onStart()
        ScreenFloatingService.setTranslatingVisible(true)
    }

    override fun onStop() {
        ScreenFloatingService.setTranslatingVisible(false)
        super.onStop()
    }

    override fun onDestroy() {
        ScreenFloatingService.setTranslatingVisible(false)
        ScreenFloatingService.setCaptureInProgress(false)
        controller?.destroy()
        controller = null
        ScreenCaptureStore.clear()
        super.onDestroy()
    }

    companion object {
        fun launch(context: Context) {
            val intent = Intent(context, ScreenTranslateActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION,
                )
            }
            context.startActivity(intent)
        }
    }
}
