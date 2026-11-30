// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 在线词库下载。 */
internal object DictionaryDownloader {

    private const val MAX_BYTES = 32 * 1024 * 1024
    private const val TIMEOUT_MS = 30_000

    /** 依次尝试目录里的下载地址，返回文件文本。 */
    fun download(dict: DownloadableDictionary, onProgress: (Float) -> Unit): String {
        var lastError: Exception? = null
        for (url in dict.urls) {
            try {
                return download(url, onProgress)
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw lastError ?: IOException("没有可用的下载地址")
    }

    /** 下载二进制内容（细胞词库是 `.scel`）。 */
    fun bytes(url: String, onProgress: (Float) -> Unit = {}): ByteArray = request(url, onProgress)

    /** 下载文本内容。 */
    fun download(url: String, onProgress: (Float) -> Unit): String =
        request(url, onProgress).toString(Charsets.UTF_8)

    private fun request(url: String, onProgress: (Float) -> Unit): ByteArray {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            requestMethod = "GET"
            setRequestProperty("User-Agent", "ZheGuangIME")
            instanceFollowRedirects = true
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("下载失败：HTTP $code")
            val total = connection.contentLengthLong.takeIf { it > 0 }
            // 声明长度只用来给缓冲定容，超出上限时按上限预分配
            val capacity = minOf(total ?: 0L, MAX_BYTES.toLong()).toInt().coerceAtLeast(64 * 1024)
            val output = ByteArrayOutputStream(capacity)
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                var readTotal = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    readTotal += count
                    if (readTotal > MAX_BYTES) throw IOException("词库文件过大")
                    output.write(buffer, 0, count)
                    if (total != null) onProgress((readTotal.toFloat() / total).coerceIn(0f, 1f))
                }
            }
            onProgress(1f)
            return output.toByteArray()
        } finally {
            connection.disconnect()
        }
    }
}
