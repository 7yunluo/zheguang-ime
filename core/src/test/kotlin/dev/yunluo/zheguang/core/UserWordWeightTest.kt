// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserWordWeightTest {

    @Test
    fun `次数越多目标权重越大`() {
        var last = 0.0
        for (count in listOf(1, 2, 3, 5, 10, 30, 100, 300)) {
            val target = UserWordWeight.targetDee(count)
            assertTrue(target > last, "次数 $count 的目标权重没有涨：$target")
            last = target
        }
        // 饱和：再加十倍次数也只涨一点点
        assertTrue(UserWordWeight.targetDee(3000) - UserWordWeight.targetDee(300) < 0.5)
    }

    @Test
    fun `目标权重封顶在线性区里`() {
        assertTrue(UserWordWeight.targetDee(1_000_000) < UserWordWeight.MAX_DEE)
        assertTrue(UserWordWeight.targetDee(1_000_000) > 17.9)
        // 只学过一两次的词也要有像样的权重，否则跟没学一样
        assertTrue(UserWordWeight.targetDee(1) >= 3.0)
    }

    @Test
    fun `刚写完不用再补`() {
        assertEquals(0, UserWordWeight.deltaFor(12.0, 12.0, 0))
        assertEquals(0, UserWordWeight.deltaFor(12.0, 20.0, 0))
    }

    @Test
    fun `衰减之后要补回差额`() {
        // 200 tick 之后旧权重只剩 1/e，要补的量接近满额
        val delta = UserWordWeight.deltaFor(12.0, 12.0, 200)
        assertTrue(delta >= 7 && delta <= 8, "补的量不对：$delta")
        // 衰减很久时按目标全额补
        assertEquals(12, UserWordWeight.deltaFor(12.0, 12.0, 5_000))
    }

    @Test
    fun `补上的增量把权重拉回目标`() {
        val target = UserWordWeight.targetDee(20)
        val decayed = 3.0 * kotlin.math.exp(-400.0 / UserWordWeight.DECAY_TICKS)
        val delta = UserWordWeight.deltaFor(target, 3.0, 400)
        assertEquals(target, decayed + delta, 1.0)
    }
}
