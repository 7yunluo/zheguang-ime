// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 长按退格连删的速度，用两次删除之间的间隔表示。 */
object BackspaceSpeed {

    /** 连删间隔，越小删得越快。 */
    const val MIN_INTERVAL_MS = 30
    const val MAX_INTERVAL_MS = 200
    const val DEFAULT_INTERVAL_MS = 90

    fun clamp(millis: Int): Int = millis.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    /** 每秒删几个字，设置页的滑条与演示动画按这个显示。 */
    fun charsPerSecond(millis: Int): Float = 1000f / clamp(millis)

    /** 每秒几个字换算回间隔。 */
    fun intervalOf(charsPerSecond: Float): Int =
        clamp((1000f / charsPerSecond.coerceIn(1f, 100f)).toInt())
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
}
