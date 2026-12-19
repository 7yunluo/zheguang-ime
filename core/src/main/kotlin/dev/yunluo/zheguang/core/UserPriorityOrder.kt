// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 候选栏里用户词的准入与排序：
 * - 单字锁定系统首槽（仅手动词允许强置顶，自动学习单字保护系统首选）；
 * - 多字词把累计选中次数转换成永久的饱和加分；
 * - Rime 用户词典仍使用渐进门槛，避免一次选词就改变引擎的原始首选。
 */
object UserPriorityOrder {

    /** 自动学习词的永久加分上限，按原始候选名次分计算。 */
    const val LEARNED_BOOST_MAX = 4.0

    /** 永久加分的饱和拐点，次数到这里时加分达到上限的一半。 */
    const val LEARNED_BOOST_PIVOT = 2.0

    /** 系统词库已有多字词写入 Rime 强权重与组句层所需的累计主动选择次数门槛。 */
    const val SYSTEM_WORD_PROMOTE_COUNT = 3

    /** 手动词直接参组，自动学习的多字片段需稳定选中后再影响其他整句。 */
    fun canCompose(entry: UserWordEntry, manual: Boolean): Boolean =
        manual || entry.word.codePointCount(0, entry.word.length) == 1 ||
            entry.count >= SYSTEM_WORD_PROMOTE_COUNT

    /** 短时间内连续主动选中同一系统已有词 2 次即可提前写入强权重的时间窗口（5 分钟）。 */
    const val SHORT_REPEAT_WINDOW_MS = 5 * 60_000L

    /**
     * 判断一条用户词是否参与候选栏的永久个人加分。
     * 自动学习单字继续保护系统首选，手动单字仍可走强置顶路径。
     */
    fun shouldApplyPersonalBoost(entry: UserWordEntry, isManual: Boolean): Boolean =
        isManual || entry.word.codePointCount(0, entry.word.length) >= 2

    /** 按永久选中次数计算饱和加分，不随时间衰减。 */
    fun permanentBoost(count: Int): Double {
        val times = count.coerceAtLeast(1).toDouble()
        return LEARNED_BOOST_MAX * times / (times + LEARNED_BOOST_PIVOT)
    }

    /** 判断词条是否可以写入 Rime 的强权重层。 */
    fun shouldPromote(
        entry: UserWordEntry,
        isManual: Boolean,
        inSystemDict: Boolean,
        recentBurst: Boolean = false,
    ): Boolean {
        if (isManual) return true
        val charCount = entry.word.codePointCount(0, entry.word.length)
        if (charCount <= 1) return false
        if (!inSystemDict) return true
        return entry.count >= SYSTEM_WORD_PROMOTE_COUNT || recentBurst
    }

    /** 按永久累计次数从高到低排；次数一样时精确读音优先，其余保持输入顺序。 */
    fun order(
        entries: List<UserWordEntry>,
        exactWords: Set<String> = emptySet(),
    ): List<UserWordEntry> = entries.sortedWith(
        compareByDescending<UserWordEntry> { it.count }
            .thenByDescending { it.word in exactWords },
    )

    /**
     * 下拉候选面板「单字」模式的排序：严格按用户输入次数降序，
     * 次数相同时精确读音优先，再相同时按最近一次选中时间降序（其余保持输入顺序）。
     */
    fun orderSingleChars(
        entries: List<UserWordEntry>,
        learnedAt: Map<String, Long>,
        exactWords: Set<String> = emptySet(),
    ): List<UserWordEntry> = entries.sortedWith(
        compareByDescending<UserWordEntry> { it.count }
            .thenByDescending { it.word in exactWords }
            .thenByDescending { learnedAt[it.word] ?: Long.MIN_VALUE },
    )
}
