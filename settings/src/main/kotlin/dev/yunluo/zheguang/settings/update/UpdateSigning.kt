// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.update

import android.util.Base64
import dev.yunluo.zheguang.core.EditionConfig
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * 更新验签材料：自用清单模式从编译期注入读取公钥与证书指纹；开源版走 GitHub Releases HTTPS + 本机包签名对比，不内置私人公钥或证书 pin。
 */
internal object UpdateSigning {

    private val manifestPublicKey: String
        get() = EditionConfig.UPDATE_MANIFEST_PUBLIC_KEY

    val APK_CERT_SHA256: Set<String>
        get() = EditionConfig.UPDATE_APK_CERT_SHA256
            .trim()
            .lowercase()
            .takeIf { it.isNotEmpty() }
            ?.let(::setOf)
            ?: emptySet()

    /** 清单签名：对 signed 原文的 UTF-8 字节做 RSA-SHA256 验签。 */
    fun verifyManifest(signed: String, signature: String): Boolean {
        val rawPub = manifestPublicKey.trim()
        if (rawPub.isEmpty()) return false
        return runCatching {
            val keyBytes = Base64.decode(rawPub, Base64.NO_WRAP)
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
            Signature.getInstance("SHA256withRSA").run {
                initVerify(key)
                update(signed.toByteArray(Charsets.UTF_8))
                verify(Base64.decode(signature, Base64.NO_WRAP))
            }
        }.getOrDefault(false)
    }

    /** 签名证书的 SHA-256。 */
    fun certDigest(encoded: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it) }
}
