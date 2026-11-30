// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 重建学习词库：备份写出来、学习词不动、实现方被通知一次。 */
class UserDictRebuildTest {

    private fun repository(): UserDictRepository {
        val root = Files.createTempDirectory("zg-udb-rebuild").toFile()
        return UserDictRepository(root)
    }

    private fun installCounter(): IntArray {
        val counter = IntArray(1)
        UserDictSync.installLearnedRebuild(object : UserDictSync.LearnedRebuild {
            override fun rebuildLearnedUserDb() {
                counter[0]++
            }
        })
        return counter
    }

    @Test
    fun rebuildBacksUpLearnedWords() {
        val repository = repository()
        repository.learn("测试", "ce shi", 3)
        val counter = installCounter()
        val backup = repository.rebuildLearned()
        assertNotNull(backup)
        val text = backup.readText()
        assertTrue(text.contains("测试"), "备份里应该有学习词：$text")
        assertTrue(text.contains("ce shi"), "备份里应该有拼音：$text")
        assertEquals(1, counter[0])
        // 重建只清 rime 侧的镜像，学习词本身一条不动
        assertEquals(listOf("测试"), repository.learnedEntries().map { it.word })
    }

    @Test
    fun rebuildWithoutLearnedWordsStillRuns() {
        val repository = repository()
        val counter = installCounter()
        assertNull(repository.rebuildLearned())
        assertEquals(1, counter[0])
    }
}
