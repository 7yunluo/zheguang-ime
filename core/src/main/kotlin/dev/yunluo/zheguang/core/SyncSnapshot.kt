// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 一份同步快照：手动词、学习词、导入的用户词库与输入统计。
 *
 * 下载与导入的整份词库不在这里，换设备可以重新下载，不进同步包。
 */
data class SyncSnapshot(
    val base: List<UserWordEntry> = emptyList(),
    val learned: List<UserWordEntry> = emptyList(),
    val dictionaries: List<SyncDictionary> = emptyList(),
    val typingStats: List<TypingStats> = emptyList(),
) {

    /** 排序并合并同词条与同日期统计，保证同一份内容写出来永远一样。 */
    fun canonical(): SyncSnapshot = SyncSnapshot(
        base = canonicalEntries(base),
        learned = canonicalEntries(learned),
        dictionaries = dictionaries
            .sortedBy { it.id }
            .distinctBy { it.id }
            .map { it.copy(entries = canonicalEntries(it.entries)) },
        typingStats = canonicalStats(typingStats),
    )

    /** 没有任何词条与统计，手动备份前用来挡住空备份。 */
    fun isEmpty(): Boolean =
        base.isEmpty() &&
            learned.isEmpty() &&
            dictionaries.all { it.entries.isEmpty() } &&
            typingStats.all { it.isBlankForSync }

    companion object {

        /** 同一词与拼音只留一条，按拼音、词面排序。 */
        fun canonicalEntries(entries: Iterable<UserWordEntry>): List<UserWordEntry> =
            UserWords.merge(entries).sortedWith(compareBy({ it.pinyin }, { it.word }))

        /** 同一天只留一条并规整，按日期排序。 */
        fun canonicalStats(days: Iterable<TypingStats>): List<TypingStats> =
            days
                .filter { TypingStatsRepository.DATE_REGEX.matches(it.date) && !it.isBlankForSync }
                .map { it.canonical() }
                .sortedBy { it.date }
                .distinctBy { it.date }
    }
}

/** 快照里的一份导入用户词库。 */
data class SyncDictionary(
    val id: String,
    val title: String,
    val summary: String,
    val license: String,
    val enabled: Boolean,
    val entries: List<UserWordEntry> = emptyList(),
)
