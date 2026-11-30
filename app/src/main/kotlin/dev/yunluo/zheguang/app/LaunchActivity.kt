// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import dev.yunluo.zheguang.settings.OnboardingActivity
import dev.yunluo.zheguang.settings.SettingsActivity
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.settings.needsOnboarding

/**
 * 桌面入口。
 *
 * 只做两件事：装上进程级的资源预热，再按系统状态决定去引导页还是设置首页。
 * 查更新交给 [ZheGuangApp] 的前台回调，冷启动与热启动同一个入口。
 */
class LaunchActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 装上进程级预热，引导页出现时就开始加载输入法资源
        RimeWarmup.install(this)
        route()
    }

    private fun route() {
        val onboarding = needsOnboarding(this)
        // 装完新版本第一次点图标：先到预热页等资源加载完，老用户不用重走启用与选布局
        val warmupOnly = !onboarding && ZgSettings.lastWarmedVersion(this) != BuildConfig.VERSION_CODE
        val target = if (onboarding || warmupOnly) {
            OnboardingActivity::class.java
        } else {
            SettingsActivity::class.java
        }
        // 新任务里清掉旧实例，避免图标连点把页面一层层叠上去
        startActivity(
            Intent(this, target)
                .putExtra(OnboardingActivity.EXTRA_WARMUP_ONLY, warmupOnly)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
        )
        finish()
    }
}
