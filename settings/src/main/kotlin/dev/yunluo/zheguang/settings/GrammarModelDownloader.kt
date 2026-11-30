// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 大型语法模型流式下载器：
 * - 固定 64 KB 缓冲区流式落盘，下载过程恒定内存占用；
 * - 下载前检查剩余空间，避免写满内部存储导致 SQLite / leveldb 异常；
 * - 支持 HTTP Range 断点续传、多镜像回退与暂停取消；
 * - 下载完先核对 Content-Length 与 44 字节 `.gram` 二进制头结构，再原子替换正式文件。
 */
internal object GrammarModelDownloader {

    enum class Phase { DOWNLOADING, VERIFYING }

    data class Progress(
        val modelId: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val phase: Phase = Phase.DOWNLOADING,
    ) {
        val fraction: Float
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    fun download(
        context: Context,
        spec: GrammarModelSpec,
        cancelled: AtomicBoolean,
        onProgress: (Progress) -> Unit,
    ): Result<Unit> = runCatching {
        val target = GrammarModelCatalog.modelFile(context, spec.id)
            ?: error("不支持的模型：${spec.id.code}")
        val part = GrammarModelCatalog.partFile(context, spec.id)
            ?: error("不支持的模型：${spec.id.code}")
        target.parentFile?.mkdirs()

        val existingPart = if (part.isFile) part.length() else 0L
        val available = GrammarModelCatalog.availableStorageBytes(context)
        val neededExtra = (spec.requiredFreeBytes - existingPart).coerceAtLeast(64L * 1024 * 1024)
        if (available < neededExtra) {
            val needMb = (neededExtra / (1024 * 1024)).coerceAtLeast(1L)
            error("存储空间不足，至少需要约 $needMb MB 可用空间")
        }

        // 已有断点续传分片时优先走支持 HTTP Range 的镜像，全新下载优先走国内镜像
        val candidates = if (existingPart > 0L) spec.rangeUrls else spec.urls
        var lastError: Throwable? = null
        var ok = false
        for (url in candidates) {
            if (cancelled.get()) error("已暂停下载")
            try {
                val expectedTotal = downloadSingle(url, part, cancelled) { current, contentLen ->
                    val effectiveTotal = maxOf(
                        if (contentLen > 0L) contentLen else spec.approxBytes,
                        current,
                    )
                    onProgress(
                        Progress(
                            modelId = spec.id.code,
                            downloadedBytes = current,
                            totalBytes = effectiveTotal,
                            phase = Phase.DOWNLOADING,
                        ),
                    )
                }
                onProgress(
                    Progress(
                        modelId = spec.id.code,
                        downloadedBytes = part.length(),
                        totalBytes = maxOf(expectedTotal, part.length()),
                        phase = Phase.VERIFYING,
                    ),
                )
                if (expectedTotal > 0L && part.length() != expectedTotal) {
                    part.delete()
                    error("文件大小不完整（${part.length()} / $expectedTotal）")
                }
                if (!GrammarModelCatalog.isValidFile(part)) {
                    part.delete()
                    error("模型文件结构校验失败，已清理损坏缓存")
                }
                if (target.exists()) target.delete()
                check(part.renameTo(target)) { "保存模型文件失败" }
                ok = true
                break
            } catch (t: Throwable) {
                lastError = t
                if (cancelled.get()) throw t
            }
        }
        if (!ok) throw (lastError ?: IllegalStateException("下载 ${spec.name} 失败"))
    }

    private fun downloadSingle(
        rawUrl: String,
        dest: File,
        cancelled: AtomicBoolean,
        allowRetryReset: Boolean = true,
        onBytes: (downloaded: Long, contentLength: Long) -> Unit,
    ): Long {
        val existingBytes = if (dest.isFile) dest.length() else 0L
        var url = rawUrl
        var redirects = 0
        var conn: HttpURLConnection
        while (true) {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "ZheGuangIME/1.0")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                }
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                check(!location.isNullOrBlank() && redirects++ < 8) { "重定向失败 ($code)" }
                url = URL(URL(url), location).toString()
                continue
            }
            if (code == 416 && existingBytes > 0L) {
                val contentRange = conn.getHeaderField("Content-Range")
                conn.disconnect()
                val remoteTotal = parseContentRangeTotal(contentRange)
                if (remoteTotal > 0L && existingBytes == remoteTotal) {
                    onBytes(existingBytes, remoteTotal)
                    return remoteTotal
                }
                dest.delete()
                if (allowRetryReset) {
                    return downloadSingle(rawUrl, dest, cancelled, allowRetryReset = false, onBytes = onBytes)
                }
                error("HTTP 416: $url")
            }
            check(code in 200..299) { "HTTP $code: $url" }
            break
        }
        try {
            val isResume = conn.responseCode == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            val contentLength = conn.contentLengthLong
            val totalExpected = if (isResume) {
                val rangeTotal = parseContentRangeTotal(conn.getHeaderField("Content-Range"))
                when {
                    rangeTotal > 0L -> rangeTotal
                    contentLength > 0L -> existingBytes + contentLength
                    else -> -1L
                }
            } else {
                contentLength
            }
            dest.parentFile?.mkdirs()
            if (isResume) {
                onBytes(existingBytes, totalExpected)
            }
            conn.inputStream.use { input ->
                FileOutputStream(dest, isResume).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var total = if (isResume) existingBytes else 0L
                    var lastReport = total
                    while (true) {
                        if (cancelled.get()) error("已暂停下载")
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        total += n
                        if (total - lastReport >= 256 * 1024) {
                            lastReport = total
                            onBytes(total, totalExpected)
                        }
                    }
                    onBytes(total, totalExpected)
                }
            }
            return totalExpected
        } finally {
            conn.disconnect()
        }
    }

    private fun parseContentRangeTotal(header: String?): Long {
        if (header.isNullOrBlank()) return -1L
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash + 1 >= header.length) return -1L
        return header.substring(slash + 1).trim().toLongOrNull() ?: -1L
    }
}
