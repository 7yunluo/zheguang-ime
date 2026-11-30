// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.util.Base64
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 同步密码的本地保管。
 *
 * 用 Android Keystore 里的 AES 钥匙加密后写到 `noBackupFilesDir`：
 * 系统备份不会带走密文，换机后需要重新输入密码，但密文也不会跟着旧钥匙一起坏掉。
 */
internal object SyncSecrets {

    /** WebDAV 密码在保管文件里的键。 */
    const val WEBDAV_PASSWORD = "webdav_password"

    /** 云端账号密码在保管文件里的键。 */
    const val CLOUD_PASSWORD = "cloud_password"

    private const val ALIAS = "zheguang_sync_secrets_v1"
    private const val FILE = "sync/credentials.properties"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private val lock = Any()

    /** 读一条密码；没存过或解不开时返回 null。 */
    fun get(context: Context, key: String): String? = synchronized(lock) {
        val properties = load(context) ?: return null
        val encoded = properties.getProperty(key) ?: return null
        runCatching {
            val payload = Base64.getDecoder().decode(encoded)
            if (payload.size < IV_BYTES + 16) return null
            val iv = payload.copyOfRange(0, IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(payload, IV_BYTES, payload.size - IV_BYTES)
            plain.toString(Charsets.UTF_8)
        }.getOrElse {
            // 钥匙被系统清掉或换了机：删掉坏值，让用户重新输入；清理失败也不能让设置页崩
            properties.remove(key)
            runCatching { store(context, properties) }
            null
        }
    }

    /** 写一条密码。 */
    fun put(context: Context, key: String, value: String) = synchronized(lock) {
        val properties = load(context) ?: Properties()
        if (value.isEmpty()) {
            properties.remove(key)
        } else {
            // Android Keystore 的 GCM 要求 IV 由它自己生成，加密后再把 IV 一起存下来
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val payload = iv + encrypted
            properties.setProperty(key, Base64.getEncoder().encodeToString(payload))
        }
        store(context, properties)
    }

    /** 删一条密码。 */
    fun remove(context: Context, key: String) {
        synchronized(lock) {
            val properties = load(context) ?: return@synchronized
            properties.remove(key)
            store(context, properties)
        }
    }

    private fun file(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, FILE)

    private fun load(context: Context): Properties? {
        val file = file(context)
        if (!file.isFile) return null
        return runCatching {
            Properties().apply { file.inputStream().use { load(it) } }
        }.getOrNull()
    }

    private fun store(context: Context, properties: Properties) {
        val file = file(context)
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.outputStream().use { properties.store(it, null) }
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
