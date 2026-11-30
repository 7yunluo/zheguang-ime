// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.app.Application
import android.content.Context
import android.os.Build
import dev.yunluo.zheguang.handwriting.ScreenOcrEngine
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.translate.ScreenTranslateEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 识屏翻译 / 截图相关组件（悬浮键、授权页、截帧服务、结果页）都跑在独立的 `:screen` 进程里，
 * OCR 模型、翻译模型与整屏位图的内存不再挤占输入法主进程。
 *
 * 跨进程的两个注意点：
 * - 静态变量互相看不到：输入法侧问悬浮键是否在跑用 [ScreenFloatingService.isActive]，
 *   「填入输入框」的暂存文本走 cacheDir 文件（见 [PendingScreenTranslateInsert]）；
 * - SharedPreferences 各进程各有一份内存缓存：进入 `:screen` 的每个入口都先 [refreshPrefs]，
 *   否则设置页里刚改的 OCR / 翻译选项这里读到的是旧值。
 */
internal object ScreenProcess {
    private const val PREFS_NAME = "zheguang_settings"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun isScreenProcess(app: Application): Boolean {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            return false
        }
        return name != null && name.endsWith(":screen")
    }

    /** 让本进程缓存的设置与磁盘对齐（`MODE_MULTI_PROCESS` 的取用会检查文件是否被别的进程改过）。 */
    @Suppress("DEPRECATION")
    fun refreshPrefs(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_MULTI_PROCESS)
    }

    /** 提前加载 OCR 与翻译模型，点下识屏时不用再等。 */
    fun prewarm(context: Context) {
        val app = context.applicationContext
        refreshPrefs(app)
        val useCloudOcr = ZgSettings.screenOcrUseCloud(app)
        ScreenTranslateEngine.prewarmModel(ZgSettings.translateSessionConfig(app))
        if (!useCloudOcr) {
            scope.launch { ScreenOcrEngine.warmup(app) }
        }
    }
}
