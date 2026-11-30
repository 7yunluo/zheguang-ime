// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import dev.yunluo.zheguang.core.DevicePosture
import dev.yunluo.zheguang.settings.ZgSettings
import kotlin.math.roundToInt

/** 连续拖动反馈相对按键震动的强度。 */
private const val STEP_DAMPING = 0.8f

/** 按键音效与震动反馈。 */
class FeedbackController(
    private val context: Context,
    private val settings: PostureSettings,
) {

    /** 震动档位：普通按键、长按，以及拖动过程中比按键轻两成的连续反馈。 */
    private enum class HapticKind(val damping: Float) {
        TAP(1f),
        LONG_PRESS(1f),

        /** 左滑连删、长按空格移光标这类「划一格」的反馈，跟按键区分开。 */
        STEP(STEP_DAMPING),
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    /** 震动器是否可用，构造时查一次。 */
    private val hasVibrator: Boolean = vibrator?.hasVibrator() == true

    /** 震动器认不认组合原语；不认的机子发组合会被直接丢掉（真机上就是完全没震动）。 */
    private val supportsClickPrimitive: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK) == true

    /** 当前形态的反馈参数缓存，由 [refresh] 或按键时形态变化更新。 */
    private var tuningPosture: DevicePosture? = null
    private var tuning: PostureTuning = PostureTuning()

    /** 按键前不再做系统设置 IPC，开键盘时读一次。 */
    private var soundEffectsEnabled = true
    private var hapticEnabled = false
    private var hapticFollowSystem = true
    private var hapticStrength = 1f
    private var tapEffect: VibrationEffect? = null
    private var longPressEffect: VibrationEffect? = null
    private var stepEffect: VibrationEffect? = null

    private val soundPool = SoundPool.Builder()
        .setMaxStreams(4)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()

    private var clickSoundId = 0
    private var clickSoundLoaded = false

    init {
        soundPool.setOnLoadCompleteListener { _, _, status ->
            clickSoundLoaded = status == 0
        }
        clickSoundId = soundPool.load(context, R.raw.key_click, 1)
    }

    /** 按形态重新读取反馈参数。 */
    fun refresh(posture: DevicePosture) {
        tuningPosture = posture
        tuning = settings.get(posture)
        soundEffectsEnabled = systemSoundEnabled()
        hapticEnabled = ZgSettings.hapticEnabled(context)
        hapticFollowSystem = ZgSettings.hapticFollowSystem(context)
        hapticStrength = ZgSettings.hapticStrength(context)
        tapEffect = null
        longPressEffect = null
        stepEffect = null
    }

    /** 普通按键反馈。 */
    fun keyPress(posture: DevicePosture, view: View?) {
        playClick(tuningFor(posture))
        vibrate(HapticKind.TAP, view)
    }

    /** 长按进入光标模式时的反馈。 */
    fun longPress(posture: DevicePosture, view: View?) {
        playClick(tuningFor(posture))
        vibrate(HapticKind.LONG_PRESS, view)
    }

    /** 取当前形态的反馈参数，形态变了才重读。 */
    private fun tuningFor(posture: DevicePosture): PostureTuning {
        if (tuningPosture != posture) refresh(posture)
        return tuning
    }

    /** 候选词、音节、标点条这类点击的震动反馈，不发声。 */
    fun pick(view: View?) {
        vibrate(HapticKind.TAP, view)
    }

    /** 拖动一格的反馈（左滑连删、长按空格移光标），比按键轻两成。 */
    fun step(view: View?) {
        vibrate(HapticKind.STEP, view)
    }

    fun release() {
        soundPool.release()
    }

    private fun playClick(tuning: PostureTuning) {
        if (!ZgSettings.soundEnabled(context) || tuning.soundVolume <= 0) return
        if (!soundEffectsEnabled) return
        val volume = (tuning.soundVolume / 100f).coerceIn(0f, 1f)
        val played = clickSoundLoaded && clickSoundId != 0 &&
            soundPool.play(clickSoundId, volume, volume, 1, 0, 1f) != 0
        if (!played) {
            runCatching { audioManager.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, volume) }
        }
    }

    /**
     * 跟随系统时借系统的触感通道（KEYBOARD_TAP / USAGE_TOUCH），手感和系统输入法一致；
     * 自定义强度时用系统的 click 原语按比例缩放，别自己拼时长，拼出来会「嗡嗡」地散。
     *
     * 减弱档（[HapticKind.STEP]）优先借系统的轻触常量：很多机子的震动器不认组合原语
     * （`capabilities` 里没有 `COMPOSE_EFFECTS`），自己发会被系统直接丢掉、一点手感都没有。
     */
    private fun vibrate(kind: HapticKind, view: View?) {
        if (!hapticEnabled) return
        val followSystem = hapticFollowSystem
        if (followSystem && view != null) {
            val constants = when (kind) {
                HapticKind.LONG_PRESS -> intArrayOf(HapticFeedbackConstants.LONG_PRESS)
                // 轻拍一格：先走系统的时间轴轻触，不行再试文本选择柄，最后才自己发
                HapticKind.STEP -> intArrayOf(
                    HapticFeedbackConstants.CLOCK_TICK,
                    HapticFeedbackConstants.TEXT_HANDLE_MOVE,
                )
                HapticKind.TAP -> intArrayOf(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            for (constant in constants) {
                if (view.performHapticFeedback(constant)) return
            }
        }
        if (!hasVibrator) return
        val vibration = vibrator ?: return
        // 跟随系统时用满强度，剩下交给系统的触感强度去缩放
        val strength = (if (followSystem) 1f else hapticStrength) * kind.damping
        if (strength <= 0f) return
        // 不用 USAGE_TOUCH：系统触感总开关关掉时，带这个属性的震动会被直接丢掉
        val effect = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && supportsClickPrimitive -> {
                val cached = when (kind) {
                    HapticKind.TAP -> tapEffect
                    HapticKind.LONG_PRESS -> longPressEffect
                    HapticKind.STEP -> stepEffect
                }
                cached ?: buildComposition(kind, strength).also {
                    when (kind) {
                        HapticKind.TAP -> tapEffect = it
                        HapticKind.LONG_PRESS -> longPressEffect = it
                        HapticKind.STEP -> stepEffect = it
                    }
                }
            }
            // 没有组合原语就退回预置效果（缩放不了强度，但至少响）或带振幅的单次震动
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && kind.damping >= 1f -> buildPredefined(kind)
            else -> buildOneShot(kind, strength)
        }
        runCatching { vibration.vibrate(effect) }
            .onFailure { Log.w("ZgFeedback", "haptic failed", it) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun buildComposition(kind: HapticKind, strength: Float): VibrationEffect =
        VibrationEffect.startComposition()
            .addPrimitive(
                VibrationEffect.Composition.PRIMITIVE_CLICK,
                strength.coerceIn(0f, 1f),
                if (kind == HapticKind.LONG_PRESS) LONG_PRESS_DELAY_MS else 0,
            )
            .compose()

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun buildPredefined(kind: HapticKind): VibrationEffect = VibrationEffect.createPredefined(
        if (kind == HapticKind.LONG_PRESS) {
            VibrationEffect.EFFECT_HEAVY_CLICK
        } else {
            VibrationEffect.EFFECT_CLICK
        },
    )

    private fun buildOneShot(kind: HapticKind, strength: Float): VibrationEffect = VibrationEffect.createOneShot(
        if (kind == HapticKind.LONG_PRESS) LONG_PRESS_MS else TAP_MS,
        (strength.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(1, 255),
    )

    private fun systemSoundEnabled(): Boolean =
        Settings.System.getInt(context.contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0

    private companion object {
        /** 长按震动比按键晚一点。 */
        const val LONG_PRESS_DELAY_MS = 12

        /** Android 9 及以下的兜底时长。 */
        const val TAP_MS = 8L
        const val LONG_PRESS_MS = 18L
    }
}
