// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 长按退格连删的速度，用两次删除之间的间隔表示。 */
object BackspaceSpeed {

    /** 连删间隔，越小删得越快。 */
    const val MIN_INTERVAL_MS = 30
    const val MAX_INTERVAL_MS = 200
    const val DEFAULT_INTERVAL_MS = 90

    /** 首次触发连删的最短等待时间，不早于系统长按阈值。 */
    const val MIN_REPEAT_DELAY_MS = 500L
    const val MIN_RESTORE_INTERVAL_MS = 16L
    const val MAX_RESTORE_INTERVAL_MS = 500L

    fun clamp(millis: Int): Int = millis.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    /** 首次连删等待时长：取系统长按阈值与保底时长的较大值，避免轻点慢一点就误删两个字。 */
    fun repeatDelayMs(longPressTimeoutMs: Long): Long = maxOf(MIN_REPEAT_DELAY_MS, longPressTimeoutMs)

    /** 键盘重排恢复退格指针时，按是否已开始连删计算下一次触发延时。 */
    fun restoreRepeatDelayMs(
        fired: Boolean,
        downAtMs: Long,
        nowMs: Long,
        initialDelayMs: Long,
        repeatIntervalMs: Long,
    ): Long = if (fired) {
        repeatIntervalMs.coerceIn(MIN_RESTORE_INTERVAL_MS, MAX_RESTORE_INTERVAL_MS)
    } else {
        (downAtMs + initialDelayMs - nowMs).coerceAtLeast(0L)
    }

    /** 每秒删几个字，设置页的滑条与演示动画按这个显示。 */
    fun charsPerSecond(millis: Int): Float = 1000f / clamp(millis)

    /** 每秒几个字换算回间隔。 */
    fun intervalOf(charsPerSecond: Float): Int =
        clamp((1000f / charsPerSecond.coerceIn(1f, 100f)).toInt())
}

/** 范围删除回读校验的三态结果。 */
enum class DeleteVerifyResult {
    /** 确认光标前内容或光标位置已缩短。 */
    DELETED,
    /** 确认光标前内容与位置都没动（编辑器忽略了范围删除）。 */
    UNCHANGED,
    /** 窗口饱和且周期重复或读不到回读结果，无法确定。 */
    UNKNOWN,
}

/**
 * 退格范围删除后的回读校验。
 *
 * `before` 尽量多读 `count` 个字符形成不对称窗口；遇到窗口饱和且内容周期重复（如一长串相同字符）时，
 * 必须配合删前删后的光标位置 `caretBefore` / `caretAfter` 判定，避免把「已删除」误判成「没删动」而重复删除。
 */
object BackspaceDeleteCheck {

    /**
     * 删前内容在「窗口饱和且删除前后尾部完全一致」时，仅靠内容对比分不出删没删动，需要读光标位置兜底。
     */
    fun needsCaretCheck(before: String, count: Int, afterWindow: Int): Boolean {
        if (count <= 0 || afterWindow <= 0 || before.length < afterWindow + count) return false
        val expected = before.dropLast(count).takeLast(afterWindow)
        val unchanged = before.takeLast(afterWindow)
        return expected == unchanged
    }

    /** 校验 `deleteSurroundingText(count, 0)` 是否生效。 */
    fun verify(
        before: String,
        after: String?,
        count: Int,
        afterWindow: Int,
        caretBefore: Int? = null,
        caretAfter: Int? = null,
    ): DeleteVerifyResult {
        if (count <= 0 || before.isEmpty() || afterWindow <= 0) return DeleteVerifyResult.UNCHANGED
        val unchanged = before.takeLast(afterWindow)
        if (caretBefore != null && caretAfter != null) {
            if (caretAfter < caretBefore) return DeleteVerifyResult.DELETED
            if (caretAfter == caretBefore) {
                return if (after != null && after != unchanged) {
                    DeleteVerifyResult.DELETED
                } else {
                    DeleteVerifyResult.UNCHANGED
                }
            }
        }
        if (after == null) return DeleteVerifyResult.UNKNOWN
        val expected = before.dropLast(count).takeLast(afterWindow)
        if (before.length >= afterWindow + count && expected == unchanged) {
            return if (after == expected) DeleteVerifyResult.UNKNOWN else DeleteVerifyResult.DELETED
        }
        return when (after) {
            expected -> DeleteVerifyResult.DELETED
            unchanged -> DeleteVerifyResult.UNCHANGED
            else -> DeleteVerifyResult.DELETED
        }
    }
}

/** 退格重出候选：退格删掉刚上屏的最后一个字，重放这个字自己的候选。 */
object BackspaceRecall {

    /** 重出候选的一步：上屏过的那个字，与它那个音节的编码。 */
    data class Step(val text: String, val code: String)

    /** 这一下退格该不该接管：刚上屏的那个字正好在光标前。 */
    fun takesOver(textBeforeCursor: String?, committed: String): Boolean =
        committed.isNotEmpty() && textBeforeCursor != null && textBeforeCursor.endsWith(committed)

    /**
     * 逐字重出候选的步数：一个字一步、配它那个音节的编码，最后一个字排在最前面。
     *
     * 字的个数与音节个数对不上（编不出逐字读音）、或某个音节编不出码时返回空表，退回普通退格。
     */
    fun steps(word: String, syllables: List<String>, codeOf: (String) -> String): List<Step> {
        if (word.isEmpty() || word.length != syllables.size) return emptyList()
        val steps = ArrayList<Step>(word.length)
        for (index in word.indices) {
            val code = codeOf(syllables[index])
            if (code.isEmpty()) return emptyList()
            steps.add(Step(word[index].toString(), code))
        }
        return steps.asReversed()
    }
}

/** 退格键左滑快速删除：手指滑多远换成删几个单位。 */
object BackspaceSwipe {

    /** 多滑这么远多删一个单位，英文一个词、中文一个字。 */
    const val STEP_DP = 10f

    /** 一次左滑最多算这么多单位。 */
    const val MAX_UNITS = 120

    /**
     * 左滑 [dxPx]（往左是负数）累计到第几个单位，[thresholdPx] 之内不算滑动。
     *
     * @return 0 表示还没滑够，不算删除
     */
    fun units(dxPx: Float, thresholdPx: Float, stepPx: Float): Int {
        if (stepPx <= 0f) return 0
        val travel = -dxPx - thresholdPx
        if (travel < 0f) return 0
        return (1 + (travel / stepPx).toInt()).coerceAtMost(MAX_UNITS)
    }

    /** 扣除这一次按压已经删掉的 [alreadyDeleted] 个单位后，左滑还应额外补删的累计单位数。 */
    fun extraUnits(dxPx: Float, thresholdPx: Float, stepPx: Float, alreadyDeleted: Int): Int =
        (units(dxPx, thresholdPx, stepPx) - alreadyDeleted.coerceAtLeast(0)).coerceAtLeast(0)
}
