// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.yunluo.zheguang.settings.diagnostics.Diagnostics
import dev.yunluo.zheguang.settings.sync.SyncLaunch
import dev.yunluo.zheguang.settings.update.UpdateLaunch

/**
 * 应用进程入口：装上词库变更的后台重建，并在应用回到前台时查一次更新。
 *
 * 输入法服务与设置页在同一个进程里，键盘弹出来不会走 Activity 生命周期，
 * 所以按「正在 start 的 Activity 从 0 变 1」判前台，弹键盘不算打开应用。
 */
class ZheGuangApp : Application() {

    /** 正在 start 的 Activity 个数。 */
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        // 诊断记录与崩溃记录在这里装一次就够：输入法服务与设置页在同一个进程里
        Diagnostics.install(this)
        // :screen 进程只放识屏翻译，不装词库重建，也不在它的 Activity 起落时查更新 / 同步
        if (ScreenProcess.isScreenProcess(this)) return
        UserDictPhraseBuilder.install(this)
        // 冷启动与从最近任务热启动都要查一遍：冷启动那条也走这里，别在两个地方各查一次
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                if (startedActivities == 1) {
                    UpdateLaunch.checkOnOpen(activity.applicationContext)
                    SyncLaunch.onAppOpened(activity.applicationContext)
                }
            }

            override fun onActivityStopped(activity: Activity) {
                if (startedActivities > 0) startedActivities--
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

            override fun onActivityResumed(activity: Activity) = Unit

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
