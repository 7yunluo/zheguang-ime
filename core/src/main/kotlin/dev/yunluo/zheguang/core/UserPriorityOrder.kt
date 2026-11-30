// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 候选栏里用户词的置顶顺序：次数为主，本会话刚学过的加一档。
 *
 * rime 那边按 userdb 的权重排，这里是应用层把命中同一编码的词自己排一遍的那一份。
 */
object UserPriorityOrder {

    /** 刚学过的词额外加的分，够压过学了两三次的老词。 */
    const val RECENT_BONUS = 3

    /** 多久之内学过算「刚学过」。 */
    const val RECENT_WINDOW_MS = 30 * 60_000L

    /** 一条词的排序分：次数，加上近期加成。 */
    fun score(entry: UserWordEntry, learnedAt: Map<String, Long>, now: Long): Int {
        val recent = learnedAt[entry.word] ?: return entry.count
        return if (now - recent <= RECENT_WINDOW_MS) entry.count + RECENT_BONUS else entry.count
    }

    /** 按分数从高到低排；分数一样时次数多的在前，再一样精确读音优先，其余保持输入顺序。 */
    fun order(
        entries: List<UserWordEntry>,
        learnedAt: Map<String, Long>,
        now: Long,
        exactWords: Set<String> = emptySet(),
    ): List<UserWordEntry> = entries.sortedWith(
        compareByDescending<UserWordEntry> { score(it, learnedAt, now) }
            .thenByDescending { it.count }
            .thenByDescending { it.word in exactWords },
    )
}
