// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.settings.sync.SyncController
import dev.yunluo.zheguang.settings.sync.SyncEndpoints
import dev.yunluo.zheguang.settings.sync.SyncMode
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 云端账号、命名备份与自动同步串起来跑一遍；测试账号名会打印出来便于清理。 */
@RunWith(AndroidJUnit4::class)
class SyncControllerCloudTest {

    @Test
    fun 云端账号备份同步与恢复() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val username = "controller-test-${UUID.randomUUID().toString().take(8)}"
        println("SYNC[controller] test account=$username")
        ZgSettings.setSyncCloudUrl(context, SyncEndpoints.CLOUD_BASE)
        ZgSettings.setSyncMode(context, SyncMode.CLOUD.id)
        SyncController.registerCloud(context, username, "test-password-123").getOrThrow()

        val repo = UserDictStore.repository(context)
        repo.clearBase()
        repo.clearLearned()
        repo.add("云端同步词", "yun duan tong bu ci", 4)
        val created = SyncController.createBackup(context, "云端测试备份").getOrThrow()
        assertTrue("远端应有一份", created.backup.remote)

        val synced = SyncController.syncNow(context).getOrThrow()
        println("SYNC[controller] sync=$synced")
        val listed = SyncController.listBackups(context).getOrThrow()
        assertTrue(listed.backups.any { it.name == "云端测试备份" && it.remote })

        repo.add("恢复后要消失", "hui fu hou yao xiao shi", 1)
        SyncController.restoreBackup(context, created.backup).getOrThrow()
        assertTrue(repo.userEntries().any { it.word == "云端同步词" })
        assertTrue(repo.userEntries().none { it.word == "恢复后要消失" })

        SyncController.deleteBackup(context, created.backup).getOrThrow()
        SyncController.logoutCloud(context)
        ZgSettings.setSyncMode(context, SyncMode.OFF.id)
        Unit
    }
}
