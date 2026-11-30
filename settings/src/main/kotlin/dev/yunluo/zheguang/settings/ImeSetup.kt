// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/** 晢珖输入法在系统里的启用与选中状态。 */
internal object ImeSetup {

    /** IME 服务类全名；:settings 不依赖 :app，只能按 applicationId 拼出来。 */
    private const val SERVICE_CLASS = "dev.yunluo.zheguang.app.ZheGuangImeService"

    fun component(context: Context): ComponentName =
        ComponentName(context.packageName, SERVICE_CLASS)

    private fun manager(context: Context): InputMethodManager? =
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    /** 是否已出现在系统的可用输入法列表里。 */
    fun isEnabled(context: Context): Boolean {
        val id = component(context)
        val methods = manager(context)?.enabledInputMethodList ?: return false
        return methods.any { it.packageName == id.packageName && it.serviceName == id.className }
    }

    /** 是否是系统当前在用的输入法；读不到系统设置时当作是，别把人挡在引导页。 */
    fun isCurrent(context: Context): Boolean = currentState(context) != false

    /** 系统当前输入法是不是晢珖；读不到系统设置时返回 null。 */
    fun currentState(context: Context): Boolean? {
        val id = component(context)
        val current = currentComponent(context) ?: return null
        return current.packageName == id.packageName && current.className == id.className
    }

    /** 跳过 `<input-method>` 里的短名形式，统一还原成完整组件名再比较。 */
    private fun currentComponent(context: Context): ComponentName? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager(context)?.currentInputMethodInfo?.let { return ComponentName(it.packageName, it.serviceName) }
        }
        val flat = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        ) ?: return null
        return ComponentName.unflattenFromString(flat)
    }

    /** 打开系统的输入法列表页，让用户勾选晢珖。 */
    fun openSystemSettings(context: Context): Boolean =
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess

    /** 弹出系统输入法选择器，让用户切到晢珖。 */
    fun showPicker(context: Context) {
        manager(context)?.showInputMethodPicker()
    }
}

/** 需要把用户送回引导页的条件：引导没走完、晢珖被系统关掉了，或者用户切到了别的输入法。 */
fun needsOnboarding(context: Context): Boolean =
    !ZgSettings.onboardingDone(context) ||
        !ImeSetup.isEnabled(context) ||
        // 读不到当前输入法时不打扰用户，只在明确不是晢珖时回引导页
        ImeSetup.currentState(context) == false
