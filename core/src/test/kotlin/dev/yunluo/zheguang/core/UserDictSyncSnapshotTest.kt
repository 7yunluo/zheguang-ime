// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserDictSyncSnapshotTest {

    private fun repository(): UserDictRepository =
        UserDictRepository(Files.createTempDirectory("userdict-sync").toFile())

    @Test
    fun `快照只收用户词库层，恢复后手动词学习词与导入词库都回来`() {
        var rebuilds = 0
        UserDictSync.install(object : UserDictSync.Handler {
            override fun request() {
                rebuilds++
            }
        })
        try {
            val repo = repository()
            repo.add("晢珖", "zhe guang", 2)
            repo.learn("键盘", "jian pan", 3)
            repo.installDictionary(
                UserDictRepository.DictionaryMeta("下载词库", "下载", "随包", "MIT"),
                "下载词\tyi ci\t1\n",
            )
            repo.importUserWords(
                UserDictRepository.DictionaryMeta("用户词库", "我的导入", "从 rime", "本地"),
                listOf(UserWordEntry("词一", "ci yi", 5), UserWordEntry("词二", "ci er", 6)),
            )
            val snapshot = repo.syncSnapshot()
            assertEquals(1, snapshot.base.size)
            assertEquals(1, snapshot.learned.size)
            assertEquals(1, snapshot.dictionaries.size)
            assertEquals("用户词库", snapshot.dictionaries.single().id)

            val before = rebuilds
            repo.restoreSyncSnapshot(
                snapshot.copy(
                    base = listOf(UserWordEntry("晢珖", "zhe guang", 9)),
                    learned = emptyList(),
                    dictionaries = emptyList(),
                ),
            )
            assertEquals(1, repo.baseEntries().size)
            assertEquals(9, repo.baseEntries().single().count)
            assertTrue(repo.learnedEntries().isEmpty())
            assertTrue(repo.importedDictionaries().isEmpty())
            // 下载的词库不受同步恢复影响
            assertEquals(1, repo.dictionaries().count { it.source == UserDictRepository.SOURCE_DOWNLOAD })
            assertTrue(rebuilds > before)
        } finally {
            UserDictSync.install(object : UserDictSync.Handler {
                override fun request() = Unit
            })
        }
    }

    @Test
    fun `增量写回只改学习词时不重建静态短语表也不重读未变词库`() {
        var rebuilds = 0
        var changes = 0
        UserDictSync.install(object : UserDictSync.Handler {
            override fun request() {
                rebuilds++
            }
        })
        UserDictSync.installObserver(object : UserDictSync.Observer {
            override fun onChanged() {
                changes++
            }
        })
        try {
            val repo = repository()
            repo.add("晢珖", "zhe guang", 2)
            repo.learn("键盘", "jian pan", 3)
            repo.importUserWords(
                UserDictRepository.DictionaryMeta("用户词库", "我的导入", "从 rime", "本地"),
                listOf(UserWordEntry("词一", "ci yi", 5)),
            )
            val manifest = repo.syncManifest()
            val staticVersionBefore = repo.staticVersion()
            val rebuildsBefore = rebuilds
            val changesBefore = changes

            repo.applySyncDelta(
                SyncShards.SyncLocalDelta(
                    newLearned = listOf(UserWordEntry("键盘", "jian pan", 6), UserWordEntry("增量", "zeng liang", 1)),
                    dictionaries = manifest.dictionaries,
                    dictionariesChanged = false,
                ),
            )
            assertEquals(rebuildsBefore, rebuilds, "导入词库未变化时不该触发静态短语表重建")
            assertTrue(changes > changesBefore, "学习词变化应通知观察者")
            assertEquals(staticVersionBefore, repo.staticVersion(), "静态层版本戳应保持不变")
            assertEquals(2, repo.learnedEntries().size)
        } finally {
            UserDictSync.install(object : UserDictSync.Handler {
                override fun request() = Unit
            })
            UserDictSync.installObserver(null)
        }
    }
}
