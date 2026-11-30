// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.update

import android.content.Context
import dev.yunluo.zheguang.settings.ZgSettings

/** 键盘工具栏的更新提示：红点状态与弹出键盘时的快速检查。 */
object UpdateNotice {

    /** 开关打开，并且最近一次检查到的版本比现在装的新、也没被忽略。 */
    fun shouldShow(context: Context): Boolean {
        val app = context.applicationContext
        if (!ZgSettings.updateNoticeEnabled(app)) return false
        val code = ZgSettings.updateNoticeCode(app)
        if (code <= 0 || code == ZgSettings.ignoredUpdateCode(app)) return false
        return if (UpdateEndpoints.usesManifestServer) {
            code > AppUpdater.installedVersionCode(app)
        } else {
            true
        }
    }

    /** 键盘弹出时快速检查一次；[onFinished] 在后台线程回调。 */
    fun checkOnKeyboardShown(context: Context, onFinished: () -> Unit) {
        val app = context.applicationContext
        if (!ZgSettings.updateNoticeEnabled(app)) return
        AppUpdater.check(app, manual = false, onFinished = onFinished)
    }
}
