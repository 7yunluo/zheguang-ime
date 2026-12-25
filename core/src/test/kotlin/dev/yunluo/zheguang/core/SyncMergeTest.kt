// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncMergeTest {

    private fun entry(word: String, pinyin: String, count: Int) = UserWordEntry(word, pinyin, count)

    private fun snapshot(
        base: List<UserWordEntry> = emptyList(),
        learned: List<UserWordEntry> = emptyList(),
        dictionaries: List<SyncDictionary> = emptyList(),
    ) = SyncSnapshot(base, learned, dictionaries)

    private fun SyncSnapshot.countOf(word: String): Int? =
        (base + learned).firstOrNull { it.word == word }?.count

    @Test
    fun `一侧新增与另一侧新增都保留`() {
        val base = snapshot(base = listOf(entry("晢珖", "zhe guang", 2)))
        val local = snapshot(base = listOf(entry("晢珖", "zhe guang", 2), entry("键盘", "jian pan", 1)))
        val remote = snapshot(base = listOf(entry("晢珖", "zhe guang", 2), entry("同步", "tong bu", 1)))
        val merged = SyncMerge.merge(base, local, remote)
        assertEquals(3, merged.base.size)
        assertEquals(1, merged.countOf("键盘"))
        assertEquals(1, merged.countOf("同步"))
    }

    @Test
    fun `两侧都加词频时按增量相加`() {
        val base = snapshot(base = listOf(entry("晢珖", "zhe guang", 2)))
        val local = snapshot(base = listOf(entry("晢珖", "zhe guang", 4)))
        val remote = snapshot(base = listOf(entry("晢珖", "zhe guang", 5)))
        assertEquals(7, SyncMerge.merge(base, local, remote).countOf("晢珖"))
    }

    @Test
    fun `一侧删除另一侧没动时删除生效`() {
        val base = snapshot(base = listOf(entry("晢珖", "zhe guang", 2), entry("输入法", "shu ru fa", 3)))
        val local = snapshot(base = listOf(entry("晢珖", "zhe guang", 2), entry("输入法", "shu ru fa", 3)))
        val remote = snapshot(base = listOf(entry("晢珖", "zhe guang", 2)))
        assertNull(SyncMerge.merge(base, local, remote).countOf("输入法"))
    }

    @Test
    fun `一侧删除另一侧改过时保留改过的`() {
        val base = snapshot(base = listOf(entry("输入法", "shu ru fa", 3)))
        val local = snapshot()
        val remote = snapshot(base = listOf(entry("输入法", "shu ru fa", 6)))
        assertEquals(6, SyncMerge.merge(base, local, remote).countOf("输入法"))
    }

    @Test
    fun `没有基线时按两侧合并，冲突取较大词频`() {
        val local = snapshot(base = listOf(entry("晢珖", "zhe guang", 2)))
        val remote = snapshot(base = listOf(entry("晢珖", "zhe guang", 5), entry("同步", "tong bu", 1)))
        val merged = SyncMerge.merge(null, local, remote)
        assertEquals(5, merged.countOf("晢珖"))
        assertEquals(1, merged.countOf("同步"))
    }

    @Test
    fun `导入的用户词库按 id 合并`() {
        val base = snapshot(
            dictionaries = listOf(
                SyncDictionary("user-a", "A", "导入", "本地", true, listOf(entry("词一", "ci yi", 1))),
            ),
        )
        val local = snapshot(
            dictionaries = listOf(
                SyncDictionary("user-a", "A", "导入", "本地", true, listOf(entry("词一", "ci yi", 2))),
                SyncDictionary("user-b", "B", "导入", "本地", true, listOf(entry("词二", "ci er", 1))),
            ),
        )
        val remote = snapshot(
            dictionaries = listOf(
                SyncDictionary("user-a", "A", "导入", "本地", false, listOf(entry("词一", "ci yi", 3))),
            ),
        )
        val merged = SyncMerge.merge(base, local, remote)
        assertEquals(listOf("user-a", "user-b"), merged.dictionaries.map { it.id })
        val a = merged.dictionaries.first { it.id == "user-a" }
        assertEquals(contractCount(2, 3), a.entries.single().count)
        assertFalse(a.enabled)
    }

    /** base 1，local 2，remote 3 → 1 + 1 + 2 = 4。 */
    /** 真实词库有几万条：合并只许建一张计数表，堆里不能堆起几份中间列表。 */
    @Test
    fun `几万条词三路合并不会吃光内存`() {
        val size = 60_000
        fun words(prefix: String) =
            List(size) { index -> entry("$prefix$index", "pin yin", 1 + index % 5) }
        val base = snapshot(base = words("a"))
        val local = snapshot(base = words("a"))
        val remote = snapshot(base = words("a"))
        val startedAt = System.nanoTime()
        val merged = SyncMerge.merge(base, local, remote)
        val costMs = (System.nanoTime() - startedAt) / 1_000_000
        assertEquals(size, merged.base.size)
        assertEquals(5, merged.countOf("a4"))
        // 老实现每条词要经过四五份对象与列表，这个量级在真机上会 OOM；给个宽松上限兜住回归
        assertTrue(costMs < 5_000, "合并 6 万条用了 ${costMs}ms")
    }

    private fun contractCount(local: Int, remote: Int): Int = 1 + (local - 1) + (remote - 1)

    @Test
    fun `v2_1 五类个人智能分片三路合并语义正确`() {
        // 1. auto-pairs-zh: delta-sum merge + deletion propagation
        val pairsMerged = SyncMerge.mergeWordPairs(
            base = listOf(WordPairEntry("我们", "一起", 3), WordPairEntry("今天", "天气", 2)),
            local = listOf(WordPairEntry("我们", "一起", 5), WordPairEntry("今天", "天气", 2), WordPairEntry("开始", "工作", 1)),
            remote = listOf(WordPairEntry("我们", "一起", 6), WordPairEntry("晚上", "散步", 4)),
        )
        assertEquals(
            listOf(
                WordPairEntry("开始", "工作", 1),
                WordPairEntry("我们", "一起", 8),
                WordPairEntry("晚上", "散步", 4),
            ),
            pairsMerged,
        )

        // 2. auto-en-learned: delta-sum merge preserving exact casing
        val enMerged = SyncMerge.mergeEnglishLearned(
            base = listOf(EnglishLearnedEntry("GitHub", 2)),
            local = listOf(EnglishLearnedEntry("GitHub", 4), EnglishLearnedEntry("ZheGuang", 1)),
            remote = listOf(EnglishLearnedEntry("GitHub", 5), EnglishLearnedEntry("github", 2)),
        )
        assertEquals(
            listOf(
                EnglishLearnedEntry("GitHub", 7),
                EnglishLearnedEntry("ZheGuang", 1),
                EnglishLearnedEntry("github", 2),
            ),
            enMerged,
        )

        // 3. auto-recent: max-timestamp merge + deletion propagation
        val recentMerged = SyncMerge.mergeRecentWords(
            base = listOf(RecentWordEntry("旧词", 1000L), RecentWordEntry("热词", 2000L)),
            local = listOf(RecentWordEntry("旧词", 1000L), RecentWordEntry("热词", 2500L), RecentWordEntry("本地新词", 3000L)),
            remote = listOf(RecentWordEntry("热词", 2900L), RecentWordEntry("远端新词", 2800L)),
        )
        assertEquals(
            listOf(
                RecentWordEntry("本地新词", 3000L),
                RecentWordEntry("热词", 2900L),
                RecentWordEntry("远端新词", 2800L),
            ),
            recentMerged,
        )

        // 4. auto-blocked: 3-way set merge
        val blockedMerged = SyncMerge.mergeStringSet(
            base = listOf("旧屏蔽", "保留屏蔽"),
            local = listOf("保留屏蔽", "本地屏蔽"),
            remote = listOf("旧屏蔽", "保留屏蔽", "远端屏蔽"),
        )
        assertEquals(listOf("保留屏蔽", "本地屏蔽", "远端屏蔽"), blockedMerged)

        // 5. auto-quick-phrases: 3-way set merge preserving multiline content
        val phrasesMerged = SyncMerge.mergeQuickPhrases(
            base = listOf(QuickPhrase("old", "drop me")),
            local = listOf(QuickPhrase("sig", "Line1\nLine2")),
            remote = listOf(QuickPhrase("old", "drop me"), QuickPhrase("yx", "me@example.com")),
        )
        assertEquals(
            listOf(
                QuickPhrase("sig", "Line1\nLine2"),
                QuickPhrase("yx", "me@example.com"),
            ),
            phrasesMerged,
        )
    }
}
