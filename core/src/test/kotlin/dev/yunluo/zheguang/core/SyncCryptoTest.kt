// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncCryptoTest {

    @Test
    fun `同一密码与盐派生结果稳定，错误密码不同`() {
        val salt = ByteArray(16) { it.toByte() }
        val first = SyncCrypto.deriveKeys("七七的同步密码", salt, iterations = 2_000)
        val second = SyncCrypto.deriveKeys("七七的同步密码", salt, iterations = 2_000)
        assertContentEquals(first.authKey, second.authKey)
        assertContentEquals(first.encryptionKey, second.encryptionKey)
        assertFalse(first.authKey.contentEquals(first.encryptionKey))

        val wrong = SyncCrypto.deriveKeys("另一个密码", salt, iterations = 2_000)
        assertFalse(first.authKey.contentEquals(wrong.authKey))
    }

    @Test
    fun `加密后能解回来，改一个字节就失败`() {
        val keys = SyncCrypto.deriveKeys("password", ByteArray(16) { 7 }, iterations = 2_000)
        val plain = "晢珖输入法".toByteArray()
        val encrypted = SyncCrypto.encryptData(keys.encryptionKey, plain)
        assertContentEquals(plain, SyncCrypto.decryptData(keys.encryptionKey, encrypted))

        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex] = (tampered.last() + 1).toByte()
        assertFailsWith<Exception> { SyncCrypto.decryptData(keys.encryptionKey, tampered) }
    }

    @Test
    fun `备份名加密后不是明文`() {
        val keys = SyncCrypto.deriveKeys("password", ByteArray(16) { 3 }, iterations = 2_000)
        val encoded = SyncCrypto.encryptText(keys.encryptionKey, "我的词库备份")
        assertFalse(encoded.contains("词库"))
        assertEquals("我的词库备份", SyncCrypto.decryptText(keys.encryptionKey, encoded))
    }


    @Test
    fun `AAD 绑定不同的备份槽位`() {
        val keys = SyncCrypto.deriveKeys("password", ByteArray(16) { 4 }, iterations = 2_000)
        val plain = "auto".toByteArray()
        val encrypted = SyncCrypto.encryptData(keys.encryptionKey, plain, "auto".toByteArray())
        assertContentEquals(plain, SyncCrypto.decryptData(keys.encryptionKey, encrypted, "auto".toByteArray()))
        assertFailsWith<Exception> {
            SyncCrypto.decryptData(keys.encryptionKey, encrypted, "manual".toByteArray())
        }
    }

    @Test
    fun `sha256 输出固定长度`() {
        assertTrue(SyncCrypto.sha256Hex(byteArrayOf(1, 2, 3)).matches(Regex("[0-9a-f]{64}")))
    }
}
