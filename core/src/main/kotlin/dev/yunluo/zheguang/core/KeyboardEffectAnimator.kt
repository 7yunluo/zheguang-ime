// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 一次键盘背景颜色特效实例。
 */
data class BoardEffectInstance(
    val effect: BoardColorEffect,
    val startTimeMs: Long,
    val originX: Float,
    val originY: Float,
    val colors: IntArray,
    val seed: Int,
) {
    fun progress(nowMs: Long): Float {
        if (effect.durationMs <= 0L) return 1f
        return ((nowMs - startTimeMs).toFloat() / effect.durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun isExpired(nowMs: Long): Boolean =
        effect == BoardColorEffect.NONE || (nowMs - startTimeMs) >= effect.durationMs
}

/**
 * 一次按键颜色特效实例。
 */
data class KeyEffectInstance(
    val effect: KeyColorEffect,
    val keyId: String,
    val startTimeMs: Long,
    val relX: Float,
    val relY: Float,
    val colors: IntArray,
    val seed: Int,
    /** 贴图效果这次要画的贴图，其它效果为 null。 */
    val sticker: EffectSticker? = null,
) {
    fun progress(nowMs: Long): Float {
        if (effect.durationMs <= 0L) return 1f
        return ((nowMs - startTimeMs).toFloat() / effect.durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun isExpired(nowMs: Long): Boolean =
        effect == KeyColorEffect.NONE || (nowMs - startTimeMs) >= effect.durationMs
}

/**
 * 统一管理键盘背景颜色特效、按键颜色特效与按键动作物理弹簧的状态机。
 * 纯 Kotlin 实现，不依赖 Android，供 `:ime-view` 与 `:settings` 实时预览共用。
 */
class KeyboardEffectController {
    var config: KeyboardEffectConfig = KeyboardEffectConfig()

    private val motionStates = HashMap<String, KeyMotionState>()
    private val boardInstances = ArrayList<BoardEffectInstance>()
    private val keyInstances = ArrayList<KeyEffectInstance>()

    private var seedCounter = 0
    private var lastStepTimeMs = 0L

    val activeBoardEffects: List<BoardEffectInstance>
        get() = boardInstances

    val activeKeyEffects: List<KeyEffectInstance>
        get() = keyInstances

    fun motionState(keyId: String): KeyMotionState? = motionStates[keyId]

    /**
     * 触发一次按键按下。
     *
     * @param keyId 按键唯一标识
     * @param keyCenterX 按键中心在画布中的 X 坐标 (px)
     * @param keyCenterY 按键中心在画布中的 Y 坐标 (px)
     * @param touchX 触点在画布中的 X 坐标 (px)
     * @param touchY 触点在画布中的 Y 坐标 (px)
     * @param keyWidth 按键宽度 (px)
     * @param keyHeight 按键高度 (px)
     * @param themePrimary 当前键盘主题主色 (ARGB)
     * @param nowMs 当前时间戳 (ms)
     */
    fun onKeyDown(
        keyId: String,
        keyCenterX: Float,
        keyCenterY: Float,
        touchX: Float,
        touchY: Float,
        keyWidth: Float,
        keyHeight: Float,
        themePrimary: Int,
        nowMs: Long,
    ) {
        if (!config.enabled) return
        val seed = seedCounter++
        val relX = if (keyWidth > 1f) ((touchX - keyCenterX) / (keyWidth * 0.5f)).coerceIn(-1f, 1f) else 0f
        val relY = if (keyHeight > 1f) ((touchY - keyCenterY) / (keyHeight * 0.5f)).coerceIn(-1f, 1f) else 0f

        if (config.motionEffect != KeyMotionEffect.NONE) {
            val state = motionStates.getOrPut(keyId) { KeyMotionState(keyId) }
            state.onPress(config.motionEffect, relX, relY, config.motionIntensity)
        }

        if (config.boardEffect != BoardColorEffect.NONE) {
            val boardColors = config.resolveBoardColors(themePrimary)
            if (boardInstances.size >= MAX_BOARD_INSTANCES) {
                boardInstances.removeAt(0)
            }
            boardInstances.add(
                BoardEffectInstance(
                    effect = config.boardEffect,
                    startTimeMs = nowMs,
                    originX = touchX,
                    originY = touchY,
                    colors = boardColors,
                    seed = seed,
                ),
            )
        }

        if (config.keyEffect != KeyColorEffect.NONE) {
            val keyColors = config.resolveKeyColors(themePrimary)
            // 贴图池按种子轮流取，连按时不会总是同一张
            val sticker = if (config.keyEffect == KeyColorEffect.STICKER) {
                val pool = config.stickerPool()
                pool[seed.mod(pool.size)]
            } else {
                null
            }
            if (keyInstances.size >= MAX_KEY_INSTANCES) {
                keyInstances.removeAt(0)
            }
            keyInstances.add(
                KeyEffectInstance(
                    effect = config.keyEffect,
                    keyId = keyId,
                    startTimeMs = nowMs,
                    relX = relX,
                    relY = relY,
                    colors = keyColors,
                    seed = seed,
                    sticker = sticker,
                ),
            )
        }
    }

    /**
     * 触发按键抬起或取消。
     */
    fun onKeyUp(keyId: String) {
        motionStates[keyId]?.onRelease()
    }

    /**
     * 释放所有正在按下的按键动作状态。
     */
    fun releaseAllKeys() {
        for (state in motionStates.values) {
            if (state.pressed) state.onRelease()
        }
    }

    /**
     * 清空所有正在播放的特效。
     */
    fun clear() {
        motionStates.clear()
        boardInstances.clear()
        keyInstances.clear()
        lastStepTimeMs = 0L
    }

    /**
     * 推进一帧动画并清理已过期实例，返回是否仍有未结束的动画需要继续请求下一帧。
     */
    fun step(nowMs: Long): Boolean {
        val dtSec = if (lastStepTimeMs == 0L) {
            0.016f
        } else {
            ((nowMs - lastStepTimeMs).coerceIn(1L, 32L)) / 1000f
        }
        lastStepTimeMs = nowMs

        boardInstances.removeAll { it.isExpired(nowMs) }
        keyInstances.removeAll { it.isExpired(nowMs) }

        var anyMotionActive = false
        val iterator = motionStates.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val moving = entry.value.step(dtSec)
            if (moving) {
                anyMotionActive = true
            } else if (entry.value.isIdentity) {
                iterator.remove()
            }
        }

        val hasRunningEffects = boardInstances.isNotEmpty() || keyInstances.isNotEmpty() || anyMotionActive
        if (!hasRunningEffects) {
            lastStepTimeMs = 0L
        }
        return hasRunningEffects
    }

    companion object {
        private const val MAX_BOARD_INSTANCES = 18
        private const val MAX_KEY_INSTANCES = 24
    }
}
