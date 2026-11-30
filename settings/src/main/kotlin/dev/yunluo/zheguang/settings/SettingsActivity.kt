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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 打开设置页时可选的二级页面。 */
object SettingsIntents {
    const val EXTRA_PAGE = "settings_page"
    const val PAGE_MULTILINGUAL = "multilingual"
    const val PAGE_FEEDBACK = "feedback"

    /** 直接打开快捷短语页，输入法面板上的「编辑」用。 */
    const val PAGE_QUICK_PHRASE = "quick_phrase"

    /** 直接打开语音输入页，下载离线语音模型或配置长按空格语音。 */
    const val PAGE_VOICE = "voice"

    /** 直接打开即时翻译设置页，切换离线/在线模式、下载模型或配置在线接口。 */
    const val PAGE_TRANSLATE = "translate"

    /** 直接打开外观页，导入主题后用。 */
    const val EXTRA_OPEN_APPEARANCE = "open_appearance"
}

/** 应用启动设置页。 */
class SettingsActivity : ComponentActivity() {

    private var initialPage by mutableStateOf<SettingsPage?>(null)

    /** 每收到一次「打开外观页」就加一。 */
    private var appearanceRequest by mutableIntStateOf(0)

    /** 已经把人送去引导页了，别在同一次启动里再送一趟。 */
    private var routingToOnboarding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.setBackgroundDrawable(
            ColorDrawable(if (isDarkNow()) Color.BLACK else Color.WHITE),
        )
        initialPage = pageFromIntent(intent)
        if (intent?.getBooleanExtra(SettingsIntents.EXTRA_OPEN_APPEARANCE, false) == true) appearanceRequest++
        setContent { SettingsScreen(initialPage = initialPage, appearanceRequest = appearanceRequest) }
    }

    override fun onStart() {
        super.onStart()
        // 回到前台就复查一次输入法状态：热启动不会重建 Activity，
        // 输入法被关掉或切走以后没人把用户送回引导页
        routeToOnboardingIfNeeded()
    }

    /** 输入法已经不是晢珖就回引导页；引导页自己会复查，所以这里只判设置页这一层。 */
    private fun routeToOnboardingIfNeeded() {
        if (routingToOnboarding || !needsOnboarding(this)) return
        routingToOnboarding = true
        startActivity(
            Intent(this, OnboardingActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
        )
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        initialPage = pageFromIntent(intent)
        if (intent.getBooleanExtra(SettingsIntents.EXTRA_OPEN_APPEARANCE, false)) appearanceRequest++
    }

    private fun pageFromIntent(intent: Intent?): SettingsPage? =
        when (intent?.getStringExtra(SettingsIntents.EXTRA_PAGE)) {
            SettingsIntents.PAGE_MULTILINGUAL -> SettingsPage.MULTILINGUAL
            SettingsIntents.PAGE_FEEDBACK -> SettingsPage.FEEDBACK
            SettingsIntents.PAGE_QUICK_PHRASE -> SettingsPage.QUICK_PHRASE
            SettingsIntents.PAGE_VOICE -> SettingsPage.VOICE
            SettingsIntents.PAGE_TRANSLATE -> SettingsPage.TRANSLATE
            else -> null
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
