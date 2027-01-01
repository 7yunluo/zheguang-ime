// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs

/**
 * 候选栏里用户词的准入与排序：
 * - 核心数值规则（首位资格判定、系统先验、不完整前缀支配、平滑对数几率效用、余温与个人分）
 *   全部委托共享 C++20 `core-native/src/shape.cpp`，与桌面端共用单一真源；
 * - 30 分钟热槽支持 `word\tpinyin` 复合键（防止 `na -> 哪` 污染 `ne -> 哪`），同时兼容旧 `word` 键调用。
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

    /** 判断词条是否应写入 Rime 整句组词词典（`user_words_script`）。 */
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

    /** 持久化余温加分上限与 7 天半衰期（90 天外清理）。 */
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

    /** 判断一条学习候选是否有资格抢占候选第 1 位（委托共享 C++20 `zg::canClaimTopSlot`）。 */
    fun canClaimTopSlot(
        count: Int,
        recentAt: Long,
        score: Double,
        inSystemCandidates: Boolean,
        incompletePrefix: Boolean = false,
    ): Boolean {
        CoreNative.ensureLoaded()
        return CoreNative.nativeCanClaimTopSlot(
            count = count,
            recentAt = recentAt,
            score = score,
            inSystemCandidates = inSystemCandidates,
            incompletePrefix = incompletePrefix,
        )
    }

    /** 系统词频/位次先验分（委托共享 C++20 `zg::systemPriorScore`）。 */
    fun systemPrior(systemWeight: Long, systemRank: Int): Double {
        CoreNative.ensureLoaded()
        return CoreNative.nativeSystemPriorScore(systemWeight, systemRank)
    }

    /** 判断不完整前缀上某条系统内学习词是否以压倒性的纯长期累计次数胜过系统首选。 */
    fun canDominateIncompletePrefixTopSlot(
        candSystemWeight: Long,
        candSystemRank: Int,
        candCount: Int,
        topSystemWeight: Long,
        topCount: Int,
    ): Boolean {
        CoreNative.ensureLoaded()
        return CoreNative.nativeCanDominateIncompletePrefixTopSlot(
            candSystemWeight = candSystemWeight,
            candSystemRank = candSystemRank,
            candCount = candCount,
            topSystemWeight = topSystemWeight,
            topCount = topCount,
        )
    }

    /** 个人先验与系统词典权重的平滑对数几率效用函数（委托共享 C++20 `zg::combinedPersonalUtility`）。 */
    fun combinedUtility(
        systemWeight: Long,
        systemRank: Int,
        personalCount: Int,
        recentAt: Long = 0L,
        personalScore: Double = 0.0,
        incompletePrefix: Boolean = false,
    ): Double {
        CoreNative.ensureLoaded()
        return CoreNative.nativeCombinedPersonalUtility(
            systemWeight = systemWeight,
            systemRank = systemRank,
            personalCount = personalCount,
            recentAt = recentAt,
            personalScore = personalScore,
            incompletePrefix = incompletePrefix,
        )
    }

    /** 判断一条用户词是否参与候选栏的永久个人排序。 */
    fun shouldApplyPersonalBoost(entry: UserWordEntry, isManual: Boolean): Boolean =
        entry.word.isNotEmpty() && (isManual || entry.count > 0)

    /** 按永久选中次数计算饱和加分，不随时间衰减（委托共享 C++20 `zg::permanentLearnedBoost`）。 */
    fun permanentBoost(count: Int): Double {
        CoreNative.ensureLoaded()
        return CoreNative.nativePermanentLearnedBoost(count)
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

    /** 构造按读音隔离的 30 分钟热槽键（`word\tpinyin`）。 */
    fun recentKey(word: String, pinyin: String): String =
        if (pinyin.isEmpty()) word else "$word\t$pinyin"

    /** 窗口内有效近期时间戳（按 `word` 查）；不在窗口内返回 0。 */
    fun activeRecentAt(word: String, learnedAt: Map<String, Long>, now: Long): Long {
        if (learnedAt.isEmpty() || now <= 0L) return 0L
        val at = learnedAt[word] ?: return 0L
        val age = now - at
        return if (age in 0L..RECENT_WINDOW_MS) at else 0L
    }

    /**
     * 窗口内有效近期时间戳（优先按 `word\tpinyin` 读音隔离键查找，防止 `na -> 哪` 污染 `ne -> 哪`；
     * 若表中存的是旧 `word` 键则回退兼容）。
     */
    fun activeRecentAt(
        word: String,
        pinyin: String,
        learnedAt: Map<String, Long>,
        now: Long,
    ): Long {
        if (learnedAt.isEmpty() || now <= 0L) return 0L
        val at = if (pinyin.isNotEmpty()) {
            learnedAt["$word\t$pinyin"] ?: learnedAt[word]
        } else {
            learnedAt[word]
        } ?: return 0L
        val age = now - at
        return if (age in 0L..RECENT_WINDOW_MS) at else 0L
    }

    /** 持久化余温加分（委托共享 C++20 `zg::warmBonusScore`）。 */
    fun warmBonus(lastUsedSec: Long, nowSec: Long): Double {
        CoreNative.ensureLoaded()
        return CoreNative.nativeWarmBonusScore(lastUsedSec, nowSec)
    }

    /** 对数词频 + 7 天半衰期余温的长期个人排序分（委托共享 C++20 `zg::personalPriorityScore`）。 */
    fun personalScore(count: Int, lastUsedSec: Long = 0L, nowSec: Long = 0L): Double {
        CoreNative.ensureLoaded()
        return CoreNative.nativePersonalPriorityScore(count, lastUsedSec, nowSec)
    }

    /**
     * 按「对数词频 + 7 天余温」降序排列用户词（严格保护第 1 位长期高频词），
     * 30 分钟内刚选中的词降级为第 2 位热槽（不压过更强的第 1 位），同分时按累计次数、精确读音与近期时间排序。
     *
     * [allowWarmBoost] 可选回调：对多音字罕见读音（如 `哪@ne`、`没@mo`）返回 false，
     * 阻止 2 列 `learned_recent.tsv` 产生的跨读音余温加分污染罕见读法。
     */
    fun order(
        entries: List<UserWordEntry>,
        exactWords: Set<String> = emptySet(),
        learnedAt: Map<String, Long> = emptyMap(),
        now: Long = 0L,
        lastUsedSec: Map<String, Long> = emptyMap(),
        nowSec: Long = 0L,
        allowWarmBoost: ((UserWordEntry) -> Boolean)? = null,
    ): List<UserWordEntry> {
        if (entries.size < 2) return entries
        fun entryWarmSec(entry: UserWordEntry): Long {
            if (allowWarmBoost != null && !allowWarmBoost(entry)) return 0L
            return lastUsedSec[entry.word] ?: 0L
        }
        val sorted = entries.sortedWith(
            Comparator { a, b ->
                val scoreA = personalScore(a.count, entryWarmSec(a), nowSec)
                val scoreB = personalScore(b.count, entryWarmSec(b), nowSec)
                if (abs(scoreA - scoreB) > SCORE_EPSILON) return@Comparator scoreB.compareTo(scoreA)
                if (a.count != b.count) return@Comparator b.count.compareTo(a.count)
                val exactA = a.word in exactWords
                val exactB = b.word in exactWords
                if (exactA != exactB) return@Comparator if (exactA) -1 else 1
                val recA = activeRecentAt(a.word, a.pinyin, learnedAt, now)
                val recB = activeRecentAt(b.word, b.pinyin, learnedAt, now)
                if (recA != recB) return@Comparator recB.compareTo(recA)
                0
            },
        )
        if (learnedAt.isEmpty() || now <= 0L) return sorted
        val recentTail = ArrayList<Pair<UserWordEntry, Long>>()
        val restTail = ArrayList<UserWordEntry>(sorted.size - 1)
        for (i in 1 until sorted.size) {
            val entry = sorted[i]
            val rec = activeRecentAt(entry.word, entry.pinyin, learnedAt, now)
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

    /** 下拉候选面板「单字」模式的排序：严格按用户输入次数降序，支持 `word\tpinyin` 近期键。 */
    fun orderSingleChars(
        entries: List<UserWordEntry>,
        learnedAt: Map<String, Long>,
        exactWords: Set<String> = emptySet(),
    ): List<UserWordEntry> = entries.sortedWith(
        compareByDescending<UserWordEntry> { it.count }
            .thenByDescending { it.word in exactWords }
            .thenByDescending {
                learnedAt["${it.word}\t${it.pinyin}"] ?: learnedAt[it.word] ?: Long.MIN_VALUE
            },
    )
}
