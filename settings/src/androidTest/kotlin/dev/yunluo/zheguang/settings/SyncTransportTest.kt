// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.yunluo.zheguang.core.SyncCrypto
import dev.yunluo.zheguang.settings.sync.CloudClient
import dev.yunluo.zheguang.settings.sync.SyncEndpoints
import dev.yunluo.zheguang.settings.sync.WebDavClient
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 同步传输层：真实 WebDAV 与云端服务各跑一遍上传、列表、下载、删除。 */
@RunWith(AndroidJUnit4::class)
class SyncTransportTest {

    @Test
    fun webdav读写与列目录() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        val baseUrl = args.getString("webdavUrl") ?: return
        val username = args.getString("webdavUser") ?: return
        val password = args.getString("webdavPassword") ?: return
        val client = WebDavClient(
            baseUrl = baseUrl,
            username = username,
            password = password,
            rootPath = "/zheguang-test-${UUID.randomUUID().toString().take(8)}",
        )
        client.ensureRoot()
        val payload = "晢珖同步测试".toByteArray()
        client.put("hello.txt", payload)
        assertArrayEquals(payload, client.get("hello.txt"))
        client.ensureDirectory("backups")
        client.put("backups/manual.txt", payload)
        assertArrayEquals(payload, client.get("backups/manual.txt"))
        val entries = client.list()
        assertTrue(entries.any { it.name == "hello.txt" && !it.directory })
        client.delete("hello.txt")
        client.delete("backups/manual.txt")
        assertTrue(client.get("hello.txt") == null)
    }

    @Test
    fun 云端注册上传列表下载与删除() {
        val client = CloudClient(SyncEndpoints.CLOUD_BASE)
        val username = "android-test-${UUID.randomUUID().toString().take(8)}"
        val salt = SyncCrypto.newSalt()
        val authKey = ByteArray(32) { it.toByte() }
        val encKey = ByteArray(32) { (it + 1).toByte() }
        val token = client.register(username, Base64.getEncoder().encodeToString(salt), authKey)
        println("SYNC[cloud] test account=$username")
        assertTrue(client.login(username, authKey).isNotEmpty())

        val payload = SyncCrypto.encryptData(encKey, "云端同步测试".toByteArray())
        val name = SyncCrypto.encryptText(encKey, "测试备份")
        client.upload(token, "test-backup", "manual", name, payload)
        val meta = client.list(token).first { it.id == "test-backup" }
        assertEquals("manual", meta.slot)
        assertArrayEquals(payload, client.download(token, "test-backup"))
        client.delete(token, "test-backup")
        assertTrue(client.list(token).none { it.id == "test-backup" })
    }
}
