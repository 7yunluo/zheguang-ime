// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.update

import android.content.Context

/** 给 `:app` 用的入口：桌面图标打开应用时查一次更新。 */
object UpdateLaunch {

    /** 每次打开应用都查一遍，查到新版本由设置页的弹窗提示。 */
    fun checkOnOpen(context: Context) {
        AppUpdater.checkOnOpen(context.applicationContext)
    }
}
