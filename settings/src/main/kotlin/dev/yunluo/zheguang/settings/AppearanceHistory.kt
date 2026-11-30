// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 外观页与特效页的撤销重做。
 *
 * 两边各记一份：外观页的撤销不会把特效页改过的退回去，反过来也一样。改一处就存一版，最多留 [MAX_STEPS] 步。
 */
internal class AppearanceHistory private constructor(private val matches: (String) -> Boolean) {

    /** 这一版记下来的状态，末尾那个就是当前值。 */
    private val states = ArrayList<Map<String, Any?>>()
    private var cursor = -1

    /** 现在能不能撤销。 */
    var canUndo by mutableStateOf(false)
        private set

    /** 现在能不能重做。 */
    var canRedo by mutableStateOf(false)
        private set

    /** 打开设置页时把当前状态当成第一版。 */
    @Synchronized
    fun reset(context: Context) {
        states.clear()
        states.add(snapshot(context))
        cursor = 0
        sync()
    }

    /** 有改动就压一版，内容和当前版一样就跳过。 */
    @Synchronized
    fun commit(context: Context) {
        if (states.isEmpty()) {
            reset(context)
            return
        }
        val snap = snapshot(context)
        if (snap == states[cursor]) return
        // 撤销过之后又改了东西，原来那条重做链就作废
        while (states.size > cursor + 1) states.removeAt(states.lastIndex)
        states.add(snap)
        cursor = states.lastIndex
        while (states.size > MAX_STEPS + 1) {
            states.removeAt(0)
            cursor--
        }
        sync()
    }

    /** 退一版，没得退返回 false。 */
    fun undo(context: Context): Boolean = move(context, -1)

    /** 进一版，没得进返回 false。 */
    fun redo(context: Context): Boolean = move(context, 1)

    @Synchronized
    private fun move(context: Context, delta: Int): Boolean {
        if (states.isEmpty()) return false
        val target = cursor + delta
        if (target < 0 || target > states.lastIndex) return false
        cursor = target
        restore(context, states[target])
        sync()
        return true
    }

    /** 按下标换一版，只写值不一样的那些键。 */
    private fun restore(context: Context, target: Map<String, Any?>) {
        val current = snapshot(context)
        val prefs = ZgSettings.sharedPreferences(context)
        val editor = prefs.edit()
        (current.keys - target.keys).forEach { key -> editor.remove(key) }
        target.forEach { (key, value) ->
            if (current[key] == value) return@forEach
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        editor.apply()
        KeyboardLookSkins.clearBackgroundImage()
    }

    private fun snapshot(context: Context): Map<String, Any?> {
        val result = LinkedHashMap<String, Any?>()
        ZgSettings.sharedPreferences(context).all.forEach { (key, value) ->
            if (value != null && matches(key)) result[key] = value
        }
        return result
    }

    private fun sync() {
        canUndo = states.isNotEmpty() && cursor > 0
        canRedo = states.isNotEmpty() && cursor < states.lastIndex
    }

    companion object {

        /** 最多留多少步。 */
        private const val MAX_STEPS = 30

        /** 外观页那一路：外观键、主题模式与配色、编辑区排布。 */
        val look: AppearanceHistory = AppearanceHistory(::isLookKey)

        /** 特效页那一路：只有特效键。 */
        val effects: AppearanceHistory = AppearanceHistory(::isEffectKey)

        private val effectKeys: Set<String> by lazy { ZgSettingsKeys.EFFECT_KEYS.toSet() }

        private val lookKeys: Set<String> by lazy {
            (
                ZgSettingsKeys.ALL_SCOPED_APPEARANCE_KEYS +
                    ZgSettingsKeys.ALL_LEGACY_APPEARANCE_KEYS +
                    listOf(
                        ZgSettingsKeys.THEME_MODE,
                        ZgSettingsKeys.APPEARANCE_MAIN_SCOPE,
                        ZgSettingsKeys.KEYBOARD_COLOR_SOURCE,
                        ZgSettingsKeys.KEYBOARD_SEED_COLOR,
                    )
                ).toSet()
        }

        /** 这个键算不算外观与特效的改动，挂监听时用它过滤。 */
        fun tracks(key: String): Boolean = isLookKey(key) || isEffectKey(key)

        private fun isEffectKey(key: String): Boolean = key.substringBefore('@') in effectKeys

        private fun isLookKey(key: String): Boolean =
            !isEffectKey(key) && (key in lookKeys || key.startsWith(ZgSettingsKeys.EDIT_ROW_PREFIX))
    }
}
