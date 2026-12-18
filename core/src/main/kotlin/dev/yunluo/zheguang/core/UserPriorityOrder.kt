// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.pow

/**
 * 候选栏里用户词的置顶准入与排序：
 * - 单字锁定系统首槽（仅手动词允许置顶，自动学习单字不抢首选，保护肌肉记忆）；
 * - 词库外自造新词首次拼成即可置顶；
 * - 系统已有词采用渐进门槛（累计主动选满 3 次，或 5 分钟内连续主动选 2 次）；
 * - 近期加成采用 5 分钟半衰期的平滑指数衰减，替代 30 分钟硬阶跃。
 */
object UserPriorityOrder {

    /** 刚学过的词在零时刻的最高近期加成，平滑指数衰减。 */
    const val RECENT_MAX_BONUS = 2.5

    /** 兼容旧常量语义的整数参考档位。 */
    const val RECENT_BONUS = 3

    /** 近期加成的指数半衰期（5 分钟）。 */
    const val RECENT_HALF_LIFE_MS = 5 * 60_000.0

    /** 超过该窗口后近期加成归零（30 分钟）。 */
    const val RECENT_WINDOW_MS = 30 * 60_000L

    /** 系统词库已有多字词进入置顶队列所需的累计主动选择次数门槛。 */
    const val SYSTEM_WORD_PROMOTE_COUNT = 3

    /** 手动词直接参组，自动学习的多字片段需稳定选中后再影响其他整句。 */
    fun canCompose(entry: UserWordEntry, manual: Boolean): Boolean =
        manual || entry.word.codePointCount(0, entry.word.length) == 1 ||
            entry.count >= SYSTEM_WORD_PROMOTE_COUNT

    /** 短时间内连续主动选中同一系统已有词 2 次即可临时置顶的时间窗口（5 分钟）。 */
    const val SHORT_REPEAT_WINDOW_MS = 5 * 60_000L

    /**
     * 判断词条是否具备应用层候选首槽置顶资格：
     * 1. 手动词与导入的用户词库词（[isManual] = true）：始终可置顶；
     * 2. 自动学习的单字：不参与置顶抢位，保持系统单字首选绝对稳定；
     * 3. 词库外自造新词（[inSystemDict] = false）：首次拼成即可置顶；
     * 4. 系统词库已有多字词：需累计选满 [SYSTEM_WORD_PROMOTE_COUNT] 次，或处于短期连续改选窗口（[recentBurst]）。
     */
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

    /** 一条词在 [now] 时刻的平滑近期加成（超出窗口或未记录时为 0）。 */
    fun recencyBonus(word: String, learnedAt: Map<String, Long>, now: Long): Double {
        val recent = learnedAt[word] ?: return 0.0
        val age = now - recent
        if (age < 0L || age > RECENT_WINDOW_MS) return 0.0
        return RECENT_MAX_BONUS * 0.5.pow(age.toDouble() / RECENT_HALF_LIFE_MS)
    }

    /** 一条词的连续排序分：累计次数 + 指数衰减近期加成。 */
    fun scoreValue(entry: UserWordEntry, learnedAt: Map<String, Long>, now: Long): Double =
        entry.count.toDouble() + recencyBonus(entry.word, learnedAt, now)

    /** 按分数从高到低排；分数一样时次数多的在前，再一样精确读音优先，其余保持输入顺序。 */
    fun order(
        entries: List<UserWordEntry>,
        learnedAt: Map<String, Long>,
        now: Long,
        exactWords: Set<String> = emptySet(),
    ): List<UserWordEntry> = entries.sortedWith(
        compareByDescending<UserWordEntry> { scoreValue(it, learnedAt, now) }
            .thenByDescending { it.count }
            .thenByDescending { it.word in exactWords },
    )
}
