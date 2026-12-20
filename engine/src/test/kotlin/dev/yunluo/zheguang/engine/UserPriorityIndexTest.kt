// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.UserWordEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserPriorityIndexTest {

    @Test
    fun `空索引与基本多码查询`() {
        assertTrue(UserPriorityIndex.EMPTY.lookup("zheguang").isEmpty())

        val entries = listOf(
            UserWordEntry("晢珖", "zhe guang", 10),
            UserWordEntry("遮光", "zhe guang", 5),
            UserWordEntry("中国", "zhong guo", 20),
        )
        val index = UserPriorityIndex.build(entries) { UserWordCode.fullCodes(it.pinyin) }

        val zg = index.lookup("zheguang")
        assertEquals(setOf("晢珖", "遮光"), zg.map { it.word }.toSet())
        // 末音节单声母码也能命中
        assertEquals(setOf("晢珖", "遮光"), index.lookup("zheg").map { it.word }.toSet())
        assertEquals(listOf("中国"), index.lookup("zhongg").map { it.word })
        assertTrue(index.lookup("meiyou").isEmpty())
    }

    @Test
    fun `会话增量不倒挂高词频且支持增删重学`() {
        val entries = listOf(
            UserWordEntry("晢珖", "zhe guang", 50),
            UserWordEntry("行", "xing", 10),
            UserWordEntry("行", "hang", 8),
        )
        val extras = listOf(
            // 词频低于基础词库：不得倒挂降回 1
            UserWordEntry("晢珖", "zhe guang", 1),
            // 新词直接合并进来
            UserWordEntry("输入法", "shu ru fa", 2),
        )
        val index = UserPriorityIndex.build(entries, extras) { UserWordCode.fullCodes(it.pinyin) }

        assertEquals(50, index.lookup("zheguang").single().count)
        assertEquals(2, index.lookup("shurufa").single().count)

        // 增量学词抬高词频，旧条不重复出现
        index.upsert(UserWordEntry("晢珖", "zhe guang", 51))
        val updated = index.lookup("zheguang")
        assertEquals(1, updated.size)
        assertEquals(51, updated.single().count)

        // 删词会隐藏该词面的所有读音；删后重学某个读音只恢复重学的那个读音
        index.removeWord("行")
        assertTrue(index.lookup("xing").isEmpty())
        assertTrue(index.lookup("hang").isEmpty())
        index.upsert(UserWordEntry("行", "xing", 1))
        assertEquals(listOf(UserWordEntry("行", "xing", 1)), index.lookup("xing"))
        assertTrue(index.lookup("hang").isEmpty())
    }

    @Test
    fun `空基础词库建出的索引仍能承接会话内首次学词`() {
        val index = UserPriorityIndex.build(emptyList(), emptyList()) {
            UserWordCode.fullCodes(it.pinyin)
        }
        assertTrue(index.lookup("yubagu").isEmpty())
        index.upsert(UserWordEntry("鱼八股", "yu ba gu", 1))
        assertEquals(listOf("鱼八股"), index.lookup("yubagu").map { it.word })
        // 共享 EMPTY 不会被污染
        assertTrue(UserPriorityIndex.EMPTY.lookup("yubagu").isEmpty())
    }

    @Test
    fun `大规模词条排序与查询全部精确命中`() {
        val count = 30_000
        val entries = ArrayList<UserWordEntry>(count)
        for (i in 0 until count) {
            val a = ('a'.code + (i / 1000) % 26).toChar()
            val b = ('a'.code + (i / 40) % 26).toChar()
            val c = ('a'.code + i % 26).toChar()
            entries.add(UserWordEntry("词$i", "$a$b $c", i + 1))
        }
        val index = UserPriorityIndex.build(entries) { listOf(it.pinyin.replace(" ", ""), it.pinyin.substringBefore(' ')) }
        assertEquals(count * 2, index.indexedCodeCount)

        for (sample in listOf(0, 123, 9999, 29999)) {
            val entry = entries[sample]
            val fullCode = entry.pinyin.replace(" ", "")
            val hits = index.lookup(fullCode)
            assertTrue(hits.any { it.word == entry.word && it.count == entry.count }, "未命中 $entry")
        }
    }
}
