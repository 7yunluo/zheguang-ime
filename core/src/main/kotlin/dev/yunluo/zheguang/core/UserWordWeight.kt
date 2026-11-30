// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.ceil
import kotlin.math.exp

/**
 * 用户词写进 rime 用户词典时的权重目标。
 *
 * rime 的候选在同码内按 userdb 里的 dee 排序，而 dee 每次写入只加上增量、
 * 并按两次写入之间的 tick 差指数衰减，所以要让「用得多」真的排前面，
 * 必须按次数算出目标权重再补齐，而不是把次数直接当增量写。
 */
object UserWordWeight {

    /** dee 的软上限：librime 在 dee ≥ 20 之后转指数打分，再高会带偏整句。 */
    const val MAX_DEE = 18.0

    /** 饱和曲线的拐点：次数到这里时目标权重过一半。 */
    const val KNEE = 4.0

    /** 两次写入之间每过这么多 tick，旧权重衰减到 1/e。 */
    const val DECAY_TICKS = 200.0

    /** 按次数给出目标 dee：饱和曲线，次数越多越接近 [MAX_DEE]，但不封死单调。 */
    fun targetDee(count: Int): Double {
        val times = count.coerceAtLeast(1).toDouble()
        return MAX_DEE * times / (times + KNEE)
    }

    /**
     * 补齐到 [target] 需要的写入增量；0 表示当前权重已经够。
     *
     * [dee] 是 db 里记的权重，[deltaTick] 是它写入之后又过去多少 tick，
     * 中间那段按 [DECAY_TICKS] 衰减掉。
     */
    fun deltaFor(target: Double, dee: Double, deltaTick: Int): Int {
        val decayed = dee * exp(-deltaTick.coerceAtLeast(0) / DECAY_TICKS)
        val need = target - decayed
        if (need <= 0.0) return 0
        return ceil(need).toInt()
    }
}
