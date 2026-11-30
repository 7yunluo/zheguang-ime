// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import dev.yunluo.zheguang.core.DevicePosture

/** 震动模式。 */
enum class HapticMode {
    OFF,
    SYSTEM,
    CUSTOM,
}

/** 单个形态下的键高、键距与反馈参数。 */
data class PostureTuning(
    val keyHeightDp: Float = 42f,
    val keyGapDp: Float = 6f,
    val soundEnabled: Boolean = true,
    val soundVolume: Int = 60,
    val hapticMode: HapticMode = HapticMode.SYSTEM,
    val hapticStrength: Int = 128,
)

/** 按折叠形态保存的键盘设置。 */
class PostureSettings(context: Context) {

    private val prefs = context.getSharedPreferences("zheguang_posture", Context.MODE_PRIVATE)

    fun get(posture: DevicePosture): PostureTuning {
        val key = keyOf(posture)
        val defaults = defaults(posture)
        return PostureTuning(
            keyHeightDp = prefs.getFloat("${key}_key_height", defaults.keyHeightDp),
            keyGapDp = prefs.getFloat("${key}_key_gap", defaults.keyGapDp),
            soundEnabled = prefs.getBoolean("${key}_sound_enabled", defaults.soundEnabled),
            soundVolume = prefs.getInt("${key}_sound_volume", defaults.soundVolume),
            hapticMode = runCatching {
                HapticMode.valueOf(prefs.getString("${key}_haptic_mode", defaults.hapticMode.name)!!)
            }.getOrDefault(defaults.hapticMode),
            hapticStrength = prefs.getInt("${key}_haptic_strength", defaults.hapticStrength),
        )
    }

    fun put(posture: DevicePosture, tuning: PostureTuning) {
        val key = keyOf(posture)
        prefs.edit()
            .putFloat("${key}_key_height", tuning.keyHeightDp)
            .putFloat("${key}_key_gap", tuning.keyGapDp)
            .putBoolean("${key}_sound_enabled", tuning.soundEnabled)
            .putInt("${key}_sound_volume", tuning.soundVolume)
            .putString("${key}_haptic_mode", tuning.hapticMode.name)
            .putInt("${key}_haptic_strength", tuning.hapticStrength)
            .apply()
    }

    companion object {
        /** 设置页可编辑的四种形态。 */
        val editablePostures = listOf(
            DevicePosture.COMPACT,
            DevicePosture.EXPANDED_FLAT,
            DevicePosture.HALF_OPENED_BOOK,
            DevicePosture.TABLE_TOP,
        )

        /** 设置页显示名。 */
        fun label(posture: DevicePosture): String = when (posture) {
            DevicePosture.COMPACT -> "外屏 / 窄屏"
            DevicePosture.EXPANDED_FLAT -> "内屏展平"
            DevicePosture.HALF_OPENED_BOOK -> "半折 · 书本"
            DevicePosture.TABLE_TOP -> "半折 · 桌面"
            DevicePosture.TENT -> "帐篷态"
        }

        /** 帐篷态沿用展平态的参数。 */
        fun keyOf(posture: DevicePosture): String =
            if (posture == DevicePosture.TENT) DevicePosture.EXPANDED_FLAT.name else posture.name

        fun defaults(posture: DevicePosture): PostureTuning = when (posture) {
            DevicePosture.COMPACT -> PostureTuning(keyHeightDp = 42f)
            DevicePosture.EXPANDED_FLAT -> PostureTuning(keyHeightDp = 44f)
            DevicePosture.HALF_OPENED_BOOK -> PostureTuning(keyHeightDp = 42f)
            DevicePosture.TABLE_TOP -> PostureTuning(keyHeightDp = 38f)
            DevicePosture.TENT -> PostureTuning(keyHeightDp = 44f)
        }
    }
}
