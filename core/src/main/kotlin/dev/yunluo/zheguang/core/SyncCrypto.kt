// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** 从同步密码派生出来的两把钥匙，一把给服务器认证，一把只在客户端加密数据。 */
class SyncKeys(
    val authKey: ByteArray,
    val encryptionKey: ByteArray,
)

/**
 * 同步密码的派生与同步包加密。
 *
 * 服务器只拿得到 [SyncKeys.authKey] 的哈希，[SyncKeys.encryptionKey] 永远不出设备，
 * 所以云端即使被拖库也解不开备份内容。
 */
object SyncCrypto {

    /** PBKDF2 迭代次数。 */
    const val DEFAULT_ITERATIONS = 310_000

    /** 账号派生盐长度。 */
    const val SALT_BYTES = 16

    /** AES-GCM 的 IV 长度。 */
    private const val IV_BYTES = 12

    /** 加密包头的魔数与版本。 */
    private const val MAGIC = "ZGE1"

    private const val AUTH_INFO = "zheguang-sync-auth-v1"
    private const val ENC_INFO = "zheguang-sync-enc-v1"

    private val random = SecureRandom()

    /** 生成一份新的账号派生盐。 */
    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { random.nextBytes(it) }

    /**
     * 用密码与盐派生认证钥匙和数据钥匙。
     *
     * @param iterations 只用于兼容以后调整迭代次数的旧账号
     */
    fun deriveKeys(
        password: String,
        salt: ByteArray,
        iterations: Int = DEFAULT_ITERATIONS,
    ): SyncKeys {
        require(password.isNotEmpty()) { "同步密码不能为空" }
        require(salt.size >= 8) { "同步盐太短" }
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val master = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
        } finally {
            spec.clearPassword()
        }
        val auth = hkdf(master, AUTH_INFO.toByteArray(Charsets.UTF_8), 32)
        val enc = hkdf(master, ENC_INFO.toByteArray(Charsets.UTF_8), 32)
        master.fill(0)
        return SyncKeys(auth, enc)
    }

    /** 加密一段数据，返回 `ZGE1 + IV + 密文与标签`；[aad] 用来绑定备份槽位。 */
    fun encryptData(key: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, iv),
        )
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        val encrypted = cipher.doFinal(plaintext)
        return MAGIC.toByteArray(Charsets.US_ASCII) + iv + encrypted
    }

    /** 解开 [encryptData] 的输出。 */
    fun decryptData(key: ByteArray, payload: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        if (payload.size < 4 + IV_BYTES + 16) throw IllegalArgumentException("加密数据不完整")
        val magic = payload.copyOfRange(0, 4).toString(Charsets.US_ASCII)
        if (magic != MAGIC) throw IllegalArgumentException("加密数据格式不对")
        val iv = payload.copyOfRange(4, 4 + IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, iv),
        )
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(payload, 4 + IV_BYTES, payload.size - 4 - IV_BYTES)
    }

    /** 加密一段文本，给备份名这类小字段用。 */
    fun encryptText(key: ByteArray, text: String): String =
        Base64.getEncoder().withoutPadding()
            .encodeToString(encryptData(key, text.toByteArray(Charsets.UTF_8)))

    /** 解开 [encryptText] 的输出。 */
    fun decryptText(key: ByteArray, encoded: String): String {
        val bytes = Base64.getDecoder().decode(encoded)
        return decryptData(key, bytes).toString(Charsets.UTF_8)
    }

    /** SHA-256 十六进制，给同步状态与备份索引比对用。 */
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /** HKDF-SHA256。 */
    private fun hkdf(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ikm, "HmacSHA256"))
        val output = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            mac.reset()
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val count = minOf(previous.size, length - offset)
            previous.copyInto(output, offset, 0, count)
            offset += count
            counter++
        }
        return output
    }
}
