// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.UserWordEntry
import dev.yunluo.zheguang.settings.sync.SyncController
import dev.yunluo.zheguang.settings.sync.SyncMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 本机备份与恢复：不碰网络，验证快照、命名备份与恢复后的词条。 */
@RunWith(AndroidJUnit4::class)
class SyncControllerLocalTest {

    @Test
    fun 命名备份能新建列出并恢复() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ZgSettings.setSyncMode(context, SyncMode.OFF.id)
        val repo = UserDictStore.repository(context)
        repo.clearBase()
        repo.clearLearned()
        repo.add("晢珖同步", "zhe guang tong bu", 3)

        val created = SyncController.createBackup(context, "测试备份").getOrThrow()
        assertTrue(created.backup.local)
        val listed = SyncController.listBackups(context).getOrThrow()
        assertTrue(listed.backups.any { it.id == created.backup.id && it.name == "测试备份" })

        repo.add("恢复后要消失", "hui fu hou yao xiao shi", 1)
        SyncController.restoreBackup(context, created.backup).getOrThrow()
        val words = repo.userEntries().map(UserWordEntry::word)
        assertTrue(words.contains("晢珖同步"))
        assertTrue(!words.contains("恢复后要消失"))

        // 恢复前自动备份也在列表里
        assertTrue(SyncController.listBackups(context).getOrThrow().backups.any { it.name == "恢复前自动备份" })
        SyncController.deleteBackup(context, created.backup).getOrThrow()
        Unit
    }
}
