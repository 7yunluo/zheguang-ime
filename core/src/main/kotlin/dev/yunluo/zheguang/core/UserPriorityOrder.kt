// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/**
 * 候选栏里用户词的准入与排序：
 * - 用户词（含单字、自动学习词与导入词库）优先于系统词典候选，可竞争首位；
 * - 手动词继续最优先置顶，其余用户词按近期热槽、对数词频+余温与累计次数排序；
 * - Rime 用户词典仍使用渐进门槛，避免一次选词就改变引擎底层权重。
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

    /**
     * 判断词条是否应写入 Rime 整句组词词典（`user_words_script`）。
     *
     * 与桌面端 `enable_user_dict: false` + 仅词典外多字用户词参组策略对齐：
     * - 显式手动词始终允许参组；
     * - 自动学习的单字与系统词典已有词（如「想喝 / 超市 / 一站」）绝不写入 `user_words_script`，
     *   避免在 Rime `Poet::MakeSentences` 中以高 userdb 权重碾压系统同音词（如「想和」）并挤出整句候选；
     *   它们的单码排序仍由 `user_words_<schema>` 与 `UserPriorityIndex` 正常负责；
     * - 词典外自造多字词（如专名「李织烟 / 晢珖」）累计稳定选中后写入，支持自然参组整句。
     */
    fun canComposeInScriptDict(
        entry: UserWordEntry,
        manual: Boolean,
        inSystemDict: Boolean,
    ): Boolean {
        if (manual) return true
        val chars = entry.word.codePointCount(0, entry.word.length)
        if (chars < 2 || inSystemDict) return false
        return entry.count >= SYSTEM_WORD_PROMOTE_COUNT
    }

    /** 短时间内连续主动选中同一系统已有词 2 次即可提前写入强权重的时间窗口（5 分钟）。 */
    const val SHORT_REPEAT_WINDOW_MS = 5 * 60_000L

    /** 近期选词窗口（30 分钟）：刚打过的字词优先前移至第 2 位，过期后平滑回落到对数词频+余温排序。 */
    const val RECENT_WINDOW_MS = 30 * 60_000L

    /** 持久化余温加分上限与 7 天半衰期（90 天外清理，避免大词频差距因余温倒挂，同时新学冷门字仍留在第 2/3 位）。 */
    const val WARM_BOOST_MAX = 1.5
    const val WARM_HALF_LIFE_SEC = 7.0 * 24.0 * 3600.0
    const val WARM_MAX_AGE_SEC = 90L * 24L * 3600L

    /** 系统已有词仅凭非近期历史学习升至第 1 位所需的最低稳定选词次数（1 次偶发误选落第 2 位）。 */
    const val ONE_OFF_GUARD_MIN_COUNT = 2

    /** 偶发 1 次词在具备强余温/上下文分时破格竞争第 1 位的最低得分门槛。 */
    const val ONE_OFF_TOP1_SCORE_THRESHOLD = 2.5

    /** 30 分钟近期热槽在效用计算中的有界加分（仅用于次选位排序，不可劫持第 1 位）。 */
    const val RECENT_UTILITY_BONUS = 0.75

    /** 累计达到稳定选词门槛后的平滑加分。 */
    const val ESTABLISHED_UTILITY_BONUS = 1.2

    /** 不完整前缀（如小鹤 3 键 `uih`）上超越高频系统首选所需的最低长期累计次数。 */
    const val INCOMPLETE_PREFIX_DOMINATE_MIN_COUNT = 20

    /** 不完整前缀上超越已有用户次数的系统首选所需的最低次数倍数。 */
    const val INCOMPLETE_PREFIX_DOMINATE_RATIO = 4

    /** 不完整前缀上超越未学习系统首选所需的纯长期效用领先边际。 */
    const val INCOMPLETE_PREFIX_UNLEARNED_TOP_MARGIN = 3.5

    /** 不完整前缀上超越已学习系统首选所需的纯长期效用领先边际。 */
    const val INCOMPLETE_PREFIX_LEARNED_TOP_MARGIN = 1.5

    private const val SCORE_EPSILON = 1e-9

    /**
     * 判断一条学习候选是否有资格抢占候选第 1 位（否则降落到第 2 位，防止单次偶发误选或 30 分钟热槽劫持系统首选）。
     *
     * 规则：
     * - 不完整前缀（如 3 键双拼 `uih`）绝不允许词典外 OOV 词或低次/热槽词抢占第 1 位，须达到 [INCOMPLETE_PREFIX_DOMINATE_MIN_COUNT]；
     * - 完整编码下，词典外新造词（不在原系统候选中）或累计选中达到 [ONE_OFF_GUARD_MIN_COUNT]（≥2 次）可竞争首位；
     * - 30 分钟近期热槽已降级至第 2 位，不再单独赋予第 1 位抢占资格。
     */
    fun canClaimTopSlot(
        count: Int,
        recentAt: Long,
        score: Double,
        inSystemCandidates: Boolean,
        incompletePrefix: Boolean = false,
    ): Boolean {
        if (incompletePrefix) {
            return inSystemCandidates && count >= INCOMPLETE_PREFIX_DOMINATE_MIN_COUNT
        }
        if (!inSystemCandidates) return true
        if (count >= ONE_OFF_GUARD_MIN_COUNT) return true
        return score >= ONE_OFF_TOP1_SCORE_THRESHOLD
    }

    /** 系统词频/位次先验分：有词典权重时按 `0.55 * ln(1 + weight)`，词典外 OOV（`rank < 0`）严格返回 `0.0`。 */
    fun systemPrior(systemWeight: Long, systemRank: Int): Double = when {
        systemWeight > 0L -> ln(1.0 + systemWeight.toDouble()) * 0.55
        systemRank >= 0 -> (4.5 - ln(1.0 + systemRank.toDouble()) * 1.15).coerceAtLeast(0.0)
        else -> 0.0
    }

    /**
     * 判断不完整前缀（如 `uih`）上某条系统内学习词是否以压倒性的纯长期累计次数胜过系统首选，
     * 严格忽略 30 分钟热槽与余温加分，保护用户首位肌肉记忆。
     */
    fun canDominateIncompletePrefixTopSlot(
        candSystemWeight: Long,
        candSystemRank: Int,
        candCount: Int,
        topSystemWeight: Long,
        topCount: Int,
    ): Boolean {
        if (candCount < INCOMPLETE_PREFIX_DOMINATE_MIN_COUNT) return false
        if (topCount > 0 && candCount < topCount * INCOMPLETE_PREFIX_DOMINATE_RATIO) return false
        val topSysPrior = systemPrior(topSystemWeight, systemRank = 0)
        val candSysPrior = systemPrior(candSystemWeight, systemRank = candSystemRank)
        val topPure = topSysPrior + if (topCount > 0) ln(1.0 + topCount.toDouble()) else 0.0
        val candPure = candSysPrior + ln(1.0 + candCount.toDouble())
        val margin = if (topCount > 0) INCOMPLETE_PREFIX_LEARNED_TOP_MARGIN else INCOMPLETE_PREFIX_UNLEARNED_TOP_MARGIN
        return candPure > topPure + margin
    }

    /**
     * 个人先验与系统词典权重的平滑对数几率效用函数，用于统一度量个人词与系统候选的相对胜率。
     *
     * - `count == 1` 按置信度系数 `n / (n + 1) = 0.5` 衰减，避免盖过超高频系统词；
     * - 近期热槽改为有界加分 [RECENT_UTILITY_BONUS]（不用于夺取第 1 位）；
     * - 不完整前缀上的词典外 OOV 词不享有热槽与稳定词快车道，须按真实个人次数与系统词公平竞争。
     */
    fun combinedUtility(
        systemWeight: Long,
        systemRank: Int,
        personalCount: Int,
        recentAt: Long = 0L,
        personalScore: Double = 0.0,
        incompletePrefix: Boolean = false,
    ): Double {
        val sysPrior = systemPrior(systemWeight, systemRank)
        val times = personalCount.coerceAtLeast(0)
        if (times == 0 && recentAt <= 0L && personalScore <= 0.0) return sysPrior
        val effScore = if (personalScore > 0.0) personalScore else ln(1.0 + times.toDouble())
        val confidence = if (times > 0) times.toDouble() / (times + 1.0) else 0.5
        val isOov = systemWeight <= 0L && systemRank < 0
        val recencyBonus = if (recentAt > 0L && !(incompletePrefix && isOov)) RECENT_UTILITY_BONUS else 0.0
        val establishedBonus = if (times >= ONE_OFF_GUARD_MIN_COUNT && !(incompletePrefix && isOov)) {
            ESTABLISHED_UTILITY_BONUS
        } else {
            0.0
        }
        val personalUtility = effScore * 1.35 * confidence + recencyBonus + establishedBonus
        return sysPrior + personalUtility
    }

    /**
     * 判断一条用户词是否参与候选栏的永久个人排序。
     * 手动词走最优先强置顶；自动学习与导入的词和单字均优先于系统词典参与竞争。
     */
    fun shouldApplyPersonalBoost(entry: UserWordEntry, isManual: Boolean): Boolean =
        entry.word.isNotEmpty() && (isManual || entry.count > 0)

    /** 按永久选中次数计算饱和加分，不随时间衰减。 */
    fun permanentBoost(count: Int): Double {
        val times = count.coerceAtLeast(1).toDouble()
        return LEARNED_BOOST_MAX * times / (times + LEARNED_BOOST_PIVOT)
    }

    /** 判断词条是否可以写入 Rime 的强权重层（单字与多字词统一规则）。 */
    fun shouldPromote(
        entry: UserWordEntry,
        isManual: Boolean,
        inSystemDict: Boolean,
        recentBurst: Boolean = false,
    ): Boolean {
        if (isManual) return true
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

    /** 持久化余温加分：按 7 天半衰期平滑衰减，超出 90 天或无记录返回 0。 */
    fun warmBonus(lastUsedSec: Long, nowSec: Long): Double {
        if (lastUsedSec <= 0L || nowSec <= 0L) return 0.0
        val age = nowSec - lastUsedSec
        if (age < 0L || age > WARM_MAX_AGE_SEC) return 0.0
        return WARM_BOOST_MAX * 0.5.pow(age.toDouble() / WARM_HALF_LIFE_SEC)
    }

    /** 对数词频 + 7 天半衰期余温的长期个人排序分。 */
    fun personalScore(count: Int, lastUsedSec: Long = 0L, nowSec: Long = 0L): Double =
        ln(1.0 + count.coerceAtLeast(0).toDouble()) + warmBonus(lastUsedSec, nowSec)

    /**
     * 按「对数词频 + 7 天余温」降序排列用户词（严格保护第 1 位长期高频词），
     * 30 分钟内刚选中的词降级为第 2 位热槽（不压过更强的第 1 位），同分时按累计次数、精确读音与近期时间排序。
     */
    fun order(
        entries: List<UserWordEntry>,
        exactWords: Set<String> = emptySet(),
        learnedAt: Map<String, Long> = emptyMap(),
        now: Long = 0L,
        lastUsedSec: Map<String, Long> = emptyMap(),
        nowSec: Long = 0L,
    ): List<UserWordEntry> {
        if (entries.size < 2) return entries
        val sorted = entries.sortedWith(
            Comparator { a, b ->
                val scoreA = personalScore(a.count, lastUsedSec[a.word] ?: 0L, nowSec)
                val scoreB = personalScore(b.count, lastUsedSec[b.word] ?: 0L, nowSec)
                if (abs(scoreA - scoreB) > SCORE_EPSILON) return@Comparator scoreB.compareTo(scoreA)
                if (a.count != b.count) return@Comparator b.count.compareTo(a.count)
                val exactA = a.word in exactWords
                val exactB = b.word in exactWords
                if (exactA != exactB) return@Comparator if (exactA) -1 else 1
                val recA = activeRecentAt(a.word, learnedAt, now)
                val recB = activeRecentAt(b.word, learnedAt, now)
                if (recA != recB) return@Comparator recB.compareTo(recA)
                0
            },
        )
        if (learnedAt.isEmpty() || now <= 0L) return sorted
        val recentTail = ArrayList<Pair<UserWordEntry, Long>>()
        val restTail = ArrayList<UserWordEntry>(sorted.size - 1)
        for (i in 1 until sorted.size) {
            val entry = sorted[i]
            val rec = activeRecentAt(entry.word, learnedAt, now)
            if (rec > 0L) {
                recentTail.add(entry to rec)
            } else {
                restTail.add(entry)
            }
        }
        if (recentTail.isEmpty()) return sorted
        recentTail.sortByDescending { it.second }
        return ArrayList<UserWordEntry>(sorted.size).apply {
            add(sorted[0])
            for ((entry, _) in recentTail) add(entry)
            addAll(restTail)
        }
    }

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
