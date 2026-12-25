// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 一条中文词对频次记录（对应 `auto-pairs-zh` 分片）。 */
data class WordPairEntry(val prev: String, val next: String, val count: Int)

/** 一条已学习的英文词及其精确大小写与频次（对应 `auto-en-learned` 分片）。 */
data class EnglishLearnedEntry(val word: String, val count: Int)

/** 一条近期使用字词及其秒级时间戳（对应 `auto-recent` 分片）。 */
data class RecentWordEntry(val word: String, val lastUsedSec: Long)

/**
 * 三路合并用户词库快照。
 *
 * [base] 是上次同步完的版本，[local] 与 [remote] 各自在它上面改过；
 * 只有一侧改动就取那一侧，两侧都改了就按词频增量相加，删词只在另一侧没改时生效。
 *
 * 合并只建一张「键 → 三份词频」的表：词库动辄几万条，先规整成对象列表再互相比对，
 * 几条路各留一份中间结果，低内存机上会直接 OOM。
 */
object SyncMerge {

    /** 三个来源在计数表里的位置。 */
    private const val BASE = 0
    private const val LOCAL = 1
    private const val REMOTE = 2

    /** 没有上次同步记录时把 [base] 传 null，按两侧都改过处理。 */
    fun merge(base: SyncSnapshot?, local: SyncSnapshot, remote: SyncSnapshot): SyncSnapshot =
        SyncSnapshot(
            base = mergeEntries(base?.base.orEmpty(), local.base, remote.base),
            learned = mergeEntries(base?.learned.orEmpty(), local.learned, remote.learned),
            dictionaries = mergeDictionaries(
                base = base?.dictionaries.orEmpty().associateBy { it.id },
                local = local.dictionaries.associateBy { it.id },
                remote = remote.dictionaries.associateBy { it.id },
            ),
        )

    /** 合并三份词条表，结果按拼音、词面排好序。 */
    fun mergeEntries(
        base: Iterable<UserWordEntry>,
        local: Iterable<UserWordEntry>,
        remote: Iterable<UserWordEntry>,
    ): List<UserWordEntry> {
        val counts = HashMap<String, IntArray>()
        collect(base, BASE, counts)
        collect(local, LOCAL, counts)
        collect(remote, REMOTE, counts)
        if (counts.isEmpty()) return emptyList()
        val merged = ArrayList<UserWordEntry>(counts.size)
        for ((key, slots) in counts) {
            val count = mergeCount(
                base = countOrNull(slots[BASE]),
                local = countOrNull(slots[LOCAL]),
                remote = countOrNull(slots[REMOTE]),
            ) ?: continue
            val tab = key.indexOf('\t')
            merged.add(UserWordEntry(key.substring(0, tab), key.substring(tab + 1), count))
        }
        merged.sortWith(compareBy({ it.pinyin }, { it.word }))
        return merged
    }

    /** 三路增量相加合并中文词对（`auto-pairs-zh`）。 */
    fun mergeWordPairs(
        base: Iterable<WordPairEntry>,
        local: Iterable<WordPairEntry>,
        remote: Iterable<WordPairEntry>,
    ): List<WordPairEntry> {
        val bMap = SyncShards.canonicalWordPairs(base).associate { (it.prev to it.next) to it.count }
        val lMap = SyncShards.canonicalWordPairs(local).associate { (it.prev to it.next) to it.count }
        val rMap = SyncShards.canonicalWordPairs(remote).associate { (it.prev to it.next) to it.count }
        val keys = LinkedHashSet<Pair<String, String>>().apply {
            addAll(bMap.keys)
            addAll(lMap.keys)
            addAll(rMap.keys)
        }
        val merged = ArrayList<WordPairEntry>(keys.size)
        for ((prev, next) in keys) {
            val count = mergeCount(bMap[prev to next], lMap[prev to next], rMap[prev to next]) ?: continue
            merged.add(WordPairEntry(prev, next, count))
        }
        return SyncShards.canonicalWordPairs(merged)
    }

    /** 三路增量相加合并英文学习词（`auto-en-learned`，保留精确大小写）。 */
    fun mergeEnglishLearned(
        base: Iterable<EnglishLearnedEntry>,
        local: Iterable<EnglishLearnedEntry>,
        remote: Iterable<EnglishLearnedEntry>,
    ): List<EnglishLearnedEntry> {
        val bMap = SyncShards.canonicalEnglishLearned(base).associate { it.word to it.count }
        val lMap = SyncShards.canonicalEnglishLearned(local).associate { it.word to it.count }
        val rMap = SyncShards.canonicalEnglishLearned(remote).associate { it.word to it.count }
        val keys = LinkedHashSet<String>().apply {
            addAll(bMap.keys)
            addAll(lMap.keys)
            addAll(rMap.keys)
        }
        val merged = ArrayList<EnglishLearnedEntry>(keys.size)
        for (word in keys) {
            val count = mergeCount(bMap[word], lMap[word], rMap[word]) ?: continue
            merged.add(EnglishLearnedEntry(word, count))
        }
        return SyncShards.canonicalEnglishLearned(merged)
    }

    /** 三路最大时间戳合并近期热词（`auto-recent`）。 */
    fun mergeRecentWords(
        base: Iterable<RecentWordEntry>,
        local: Iterable<RecentWordEntry>,
        remote: Iterable<RecentWordEntry>,
    ): List<RecentWordEntry> {
        val bMap = SyncShards.canonicalRecentWords(base).associate { it.word to it.lastUsedSec }
        val lMap = SyncShards.canonicalRecentWords(local).associate { it.word to it.lastUsedSec }
        val rMap = SyncShards.canonicalRecentWords(remote).associate { it.word to it.lastUsedSec }
        val keys = LinkedHashSet<String>().apply {
            addAll(bMap.keys)
            addAll(lMap.keys)
            addAll(rMap.keys)
        }
        val merged = ArrayList<RecentWordEntry>(keys.size)
        for (word in keys) {
            val b = bMap[word]
            val l = lMap[word]
            val r = rMap[word]
            val winner = when {
                l == r -> l
                l == b -> r
                r == b -> l
                l != null && r != null -> maxOf(l, r)
                l != null -> l
                else -> r
            } ?: continue
            if (winner > 0L) {
                merged.add(RecentWordEntry(word, winner))
            }
        }
        return SyncShards.canonicalRecentWords(merged)
    }

    /** 三路集合合并（用于 `auto-blocked`）。 */
    fun mergeStringSet(
        base: Iterable<String>,
        local: Iterable<String>,
        remote: Iterable<String>,
    ): List<String> {
        val bSet = SyncShards.canonicalBlockedWords(base).toHashSet()
        val lSet = SyncShards.canonicalBlockedWords(local).toHashSet()
        val rSet = SyncShards.canonicalBlockedWords(remote).toHashSet()
        val all = LinkedHashSet<String>().apply {
            addAll(bSet)
            addAll(lSet)
            addAll(rSet)
        }
        val merged = ArrayList<String>(all.size)
        for (item in all) {
            val inB = item in bSet
            val inL = item in lSet
            val inR = item in rSet
            val keep = (inL && inR) || (!inB && (inL || inR))
            if (keep) merged.add(item)
        }
        return SyncShards.canonicalBlockedWords(merged)
    }

    /** 三路集合合并快捷短语（`auto-quick-phrases`）。 */
    fun mergeQuickPhrases(
        base: Iterable<QuickPhrase>,
        local: Iterable<QuickPhrase>,
        remote: Iterable<QuickPhrase>,
    ): List<QuickPhrase> {
        val bSet = SyncShards.canonicalQuickPhrases(base).mapTo(HashSet()) { it.title to it.text }
        val lSet = SyncShards.canonicalQuickPhrases(local).mapTo(HashSet()) { it.title to it.text }
        val rSet = SyncShards.canonicalQuickPhrases(remote).mapTo(HashSet()) { it.title to it.text }
        val all = LinkedHashSet<Pair<String, String>>().apply {
            addAll(bSet)
            addAll(lSet)
            addAll(rSet)
        }
        val merged = ArrayList<QuickPhrase>(all.size)
        for (key in all) {
            val inB = key in bSet
            val inL = key in lSet
            val inR = key in rSet
            val keep = (inL && inR) || (!inB && (inL || inR))
            if (keep) merged.add(QuickPhrase(key.first, key.second))
        }
        return SyncShards.canonicalQuickPhrases(merged)
    }

    /** 按分片 id 调度个人智能分片的三路合并，输入输出均为规整 UTF-8 文本。 */
    fun mergeIntelShardText(shardId: String, base: String, local: String, remote: String): String =
        when (shardId) {
            SyncShards.PAIRS_ZH_SHARD_ID -> SyncShards.formatWordPairs(
                mergeWordPairs(
                    SyncShards.parseWordPairs(base),
                    SyncShards.parseWordPairs(local),
                    SyncShards.parseWordPairs(remote),
                ),
            )
            SyncShards.EN_LEARNED_SHARD_ID -> SyncShards.formatEnglishLearned(
                mergeEnglishLearned(
                    SyncShards.parseEnglishLearned(base),
                    SyncShards.parseEnglishLearned(local),
                    SyncShards.parseEnglishLearned(remote),
                ),
            )
            SyncShards.RECENT_SHARD_ID -> SyncShards.formatRecentWords(
                mergeRecentWords(
                    SyncShards.parseRecentWords(base),
                    SyncShards.parseRecentWords(local),
                    SyncShards.parseRecentWords(remote),
                ),
            )
            SyncShards.BLOCKED_SHARD_ID -> SyncShards.formatBlockedWords(
                mergeStringSet(
                    SyncShards.parseBlockedWords(base),
                    SyncShards.parseBlockedWords(local),
                    SyncShards.parseBlockedWords(remote),
                ),
            )
            SyncShards.QUICK_PHRASES_SHARD_ID -> SyncShards.formatQuickPhrases(
                mergeQuickPhrases(
                    QuickPhrases.decode(base),
                    QuickPhrases.decode(local),
                    QuickPhrases.decode(remote),
                ),
            )
            else -> ""
        }

    /** 把一份词条折进计数表，同一份里重复的键取较大词频。 */
    private fun collect(entries: Iterable<UserWordEntry>, slot: Int, into: HashMap<String, IntArray>) {
        for (entry in entries) {
            val key = UserWords.canonicalKey(entry) ?: continue
            val count = entry.count.coerceIn(1, UserWords.MAX_COUNT)
            val slots = into[key]
            if (slots == null) {
                into[key] = IntArray(3).also { it[slot] = count }
            } else if (count > slots[slot]) {
                slots[slot] = count
            }
        }
    }

    /** 0 表示这一侧没有这个词。 */
    private fun countOrNull(value: Int): Int? = if (value > 0) value else null

    /**
     * 一条词频的三路合并结果；null 表示这条该删掉。
     *
     * 一侧删掉、另一侧没动时按删除；两侧都改过就把相对 base 的增量相加。
     */
    private fun mergeCount(base: Int?, local: Int?, remote: Int?): Int? {
        if (local == remote) return local
        if (local == base) return remote
        if (remote == base) return local
        if (local == null && remote == null) return null
        if (local == null) return remote
        if (remote == null) return local
        // 第一次同步没有基线，两台设备各自的词频不能直接相加，取大的那个
        if (base == null) return maxOf(local, remote)
        val total = base.toLong() +
            (local - base).coerceAtLeast(0) +
            (remote - base).coerceAtLeast(0)
        return total.coerceIn(1, UserWords.MAX_COUNT.toLong()).toInt()
    }

    private fun mergeDictionaries(
        base: Map<String, SyncDictionary>,
        local: Map<String, SyncDictionary>,
        remote: Map<String, SyncDictionary>,
    ): List<SyncDictionary> {
        val ids = LinkedHashSet<String>()
        ids.addAll(base.keys)
        ids.addAll(local.keys)
        ids.addAll(remote.keys)
        val result = ArrayList<SyncDictionary>(ids.size)
        for (id in ids) {
            val b = base[id]
            val l = local[id]
            val r = remote[id]
            when {
                // 两边都有：词条三路合并，元数据取改过的那一侧
                l != null && r != null -> {
                    val entries = mergeEntries(
                        base = b?.entries.orEmpty(),
                        local = l.entries,
                        remote = r.entries,
                    )
                    val template = when {
                        l.metaEquals(b) && !r.metaEquals(b) -> r
                        else -> l
                    }
                    result.add(
                        template.copy(
                            entries = entries,
                            enabled = mergeEnabled(b?.enabled, l.enabled, r.enabled),
                        ),
                    )
                }

                // 只有本地有：base 里没动过就是远端删了，否则本地新增/改过，保留
                l != null -> {
                    if (sameAsBase(l, b)) continue
                    result.add(l)
                }

                // 只有远端有：同理
                r != null -> {
                    if (sameAsBase(r, b)) continue
                    result.add(r)
                }
            }
        }
        return result
    }

    private fun mergeEnabled(base: Boolean?, local: Boolean, remote: Boolean): Boolean = when {
        local == remote -> local
        local == base -> remote
        remote == base -> local
        else -> local
    }

    /** 这一份与基线一模一样（元数据与词条都没变）。 */
    private fun sameAsBase(side: SyncDictionary, base: SyncDictionary?): Boolean =
        base != null && side.metaEquals(base) && countsOf(side.entries) == countsOf(base.entries)

    /** 词条折成「键 → 词频」，只比内容，不建词条对象。 */
    private fun countsOf(entries: Iterable<UserWordEntry>): HashMap<String, Int> {
        val map = HashMap<String, Int>()
        for (entry in entries) {
            val key = UserWords.canonicalKey(entry) ?: continue
            val count = entry.count.coerceIn(1, UserWords.MAX_COUNT)
            val old = map[key]
            if (old == null || count > old) map[key] = count
        }
        return map
    }

    /** 只比元数据，不看词条。 */
    private fun SyncDictionary.metaEquals(other: SyncDictionary?): Boolean =
        other != null &&
            title == other.title &&
            summary == other.summary &&
            license == other.license &&
            enabled == other.enabled
}
