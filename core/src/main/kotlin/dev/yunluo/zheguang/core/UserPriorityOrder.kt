// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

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

    /** 近期选词窗口（30 分钟）：刚打过的字词优先前移至第 2 位，过期后平滑回落到对数词频+余温排序。 */
    const val RECENT_WINDOW_MS = 30 * 60_000L

    /** 持久化余温加分上限与 14 天半衰期（90 天外清理，确保刚打过的冷门字退下第 2 位后数周内仍留在首页中前段）。 */
    const val WARM_BOOST_MAX = 4.0
    const val WARM_HALF_LIFE_SEC = 14.0 * 24.0 * 3600.0
    const val WARM_MAX_AGE_SEC = 90L * 24L * 3600L
    private const val SCORE_EPSILON = 1e-9

    /**
     * 判断一条用户词是否参与候选栏的永久个人加分。
     * 手动词走强置顶；自动学习的词与单字都参与永久个人排序（第 1 位仍受保护，单字不会篡改系统首选）。
     */
    fun shouldApplyPersonalBoost(entry: UserWordEntry, isManual: Boolean): Boolean =
        entry.word.isNotEmpty() && (isManual || entry.count > 0)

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

    /** 窗口内有效近期时间戳；不在窗口内返回 0。 */
    fun activeRecentAt(word: String, learnedAt: Map<String, Long>, now: Long): Long {
        if (learnedAt.isEmpty() || now <= 0L) return 0L
        val at = learnedAt[word] ?: return 0L
        val age = now - at
        return if (age in 0L..RECENT_WINDOW_MS) at else 0L
    }

    /** 持久化余温加分：按 14 天半衰期平滑衰减，超出 90 天或无记录返回 0。 */
    fun warmBonus(lastUsedSec: Long, nowSec: Long): Double {
        if (lastUsedSec <= 0L || nowSec <= 0L) return 0.0
        val age = nowSec - lastUsedSec
        if (age < 0L || age > WARM_MAX_AGE_SEC) return 0.0
        return WARM_BOOST_MAX * 0.5.pow(age.toDouble() / WARM_HALF_LIFE_SEC)
    }

    /** 对数词频 + 14 天半衰期余温的长期个人排序分。 */
    fun personalScore(count: Int, lastUsedSec: Long = 0L, nowSec: Long = 0L): Double =
        ln(1.0 + count.coerceAtLeast(0).toDouble()) + warmBonus(lastUsedSec, nowSec)

    /** 近期选词优先（按最近时间降序），其后按「对数词频 + 14 天余温」降序；同分时按累计次数与精确读音排序。 */
    fun order(
        entries: List<UserWordEntry>,
        exactWords: Set<String> = emptySet(),
        learnedAt: Map<String, Long> = emptyMap(),
        now: Long = 0L,
        lastUsedSec: Map<String, Long> = emptyMap(),
        nowSec: Long = 0L,
    ): List<UserWordEntry> = entries.sortedWith(
        Comparator { a, b ->
            val recA = activeRecentAt(a.word, learnedAt, now)
            val recB = activeRecentAt(b.word, learnedAt, now)
            if ((recA > 0L) != (recB > 0L)) return@Comparator if (recA > 0L) -1 else 1
            if (recA != recB) return@Comparator recB.compareTo(recA)
            val scoreA = personalScore(a.count, lastUsedSec[a.word] ?: 0L, nowSec)
            val scoreB = personalScore(b.count, lastUsedSec[b.word] ?: 0L, nowSec)
            if (abs(scoreA - scoreB) > SCORE_EPSILON) return@Comparator scoreB.compareTo(scoreA)
            if (a.count != b.count) return@Comparator b.count.compareTo(a.count)
            val exactA = a.word in exactWords
            val exactB = b.word in exactWords
            if (exactA != exactB) return@Comparator if (exactA) -1 else 1
            0
        },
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
