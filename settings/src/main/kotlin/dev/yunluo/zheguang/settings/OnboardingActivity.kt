// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/**
 * 引导页：启用输入法 → 选输入方式 → 等资源加载。
 *
 * 桌面入口由 :app 的 LaunchActivity 路由到这儿，走完再回设置首页。
 */
class OnboardingActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.setBackgroundDrawable(ColorDrawable(if (isDarkNow()) Color.BLACK else Color.WHITE))
        setContent {
            OnboardingScreen(
                onFinish = ::openSettings,
                warmupOnly = intent?.getBooleanExtra(EXTRA_WARMUP_ONLY, false) == true,
            )
        }
    }

    /** 走完引导：设置页可能已经在栈里，清掉它之上再复用同一个实例。 */
    private fun openSettings() {
        startActivity(
            Intent(this, SettingsActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
        )
        finish()
    }

    companion object {
        /** 只是更新后跑一次预热，不重走启用与选布局。 */
        const val EXTRA_WARMUP_ONLY = "dev.yunluo.zheguang.extra.WARMUP_ONLY"
    }

    private fun isDarkNow(): Boolean = when (ZgSettings.themeMode(this)) {
        ZgSettings.THEME_DARK -> true
        ZgSettings.THEME_LIGHT -> false
        else -> {
            val mode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            mode == Configuration.UI_MODE_NIGHT_YES
        }
    }
}
