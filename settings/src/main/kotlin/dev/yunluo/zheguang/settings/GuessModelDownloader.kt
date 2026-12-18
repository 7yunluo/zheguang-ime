// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.OnnxHeaderValidator
import dev.yunluo.zheguang.core.SentenceGuessModels
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** 下载可选的整句预测模型和词表。 */
internal object GuessModelDownloader {

    enum class Phase { DOWNLOADING_VOCAB, DOWNLOADING_MODEL, VERIFYING }

    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val phase: Phase,
    ) {
        val fraction: Float
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    fun download(
        context: Context,
        cancelled: AtomicBoolean,
        onProgress: (Progress) -> Unit,
    ): Result<Unit> = runCatching {
        val dir = GuessModelCatalog.rootDir(context)
        dir.mkdirs()
        val vocabTarget = GuessModelCatalog.vocabFile(context)
        val vocabPart = GuessModelCatalog.vocabPartFile(context)
        val modelTarget = GuessModelCatalog.modelFile(context)
        val modelPart = GuessModelCatalog.modelPartFile(context)
        if (GuessModelCatalog.isInstalled(context)) return@runCatching
        val existingModelPart = modelPart.length()
        val available = GuessModelCatalog.availableStorageBytes(context)
        val neededExtra = (SentenceGuessModels.REQUIRED_FREE_BYTES - existingModelPart)
            .coerceAtLeast(32L * 1024 * 1024)
        if (available < neededExtra) {
            val needMb = (neededExtra / (1024 * 1024)).coerceAtLeast(1L)
            error("存储空间不足，至少需要约 $needMb MB 可用空间")
        }

        val plannedTotal = SentenceGuessModels.MODEL_APPROX_BYTES
        if (!BertVocab.isValidFile(vocabTarget)) {
            onProgress(Progress(0L, plannedTotal, Phase.DOWNLOADING_VOCAB))
            downloadWithMirrors(
                urls = SentenceGuessModels.VOCAB_URLS,
                part = vocabPart,
                target = vocabTarget,
                approxBytes = SentenceGuessModels.VOCAB_APPROX_BYTES,
                cancelled = cancelled,
                validator = { BertVocab.isValidFile(it) },
                onBytes = { _, _ -> },
            )
        }

        if (!OnnxHeaderValidator.isValidFile(modelTarget)) {
            downloadWithMirrors(
                urls = SentenceGuessModels.MODEL_URLS,
                part = modelPart,
                target = modelTarget,
                approxBytes = SentenceGuessModels.MODEL_APPROX_BYTES,
                cancelled = cancelled,
                validator = { OnnxHeaderValidator.isValidFile(it) },
                onBytes = { done, total ->
                    val cscTotal = maxOf(
                        if (total > 0L) total else SentenceGuessModels.MODEL_APPROX_BYTES,
                        done,
                    )
                    onProgress(Progress(done, cscTotal, Phase.DOWNLOADING_MODEL))
                },
                onVerifying = { done, total ->
                    val cscTotal = maxOf(total, done)
                    onProgress(Progress(done, cscTotal, Phase.VERIFYING))
                },
            )
        }
    }

    private fun downloadWithMirrors(
        urls: List<String>,
        part: File,
        target: File,
        approxBytes: Long,
        cancelled: AtomicBoolean,
        validator: (File) -> Boolean,
        onBytes: (downloaded: Long, total: Long) -> Unit,
        onVerifying: ((downloaded: Long, total: Long) -> Unit)? = null,
    ) {
        var lastError: Throwable? = null
        var ok = false
        for (url in urls) {
            if (cancelled.get()) error("已暂停下载")
            try {
                val expectedTotal = downloadSingle(url, part, cancelled, onBytes = onBytes)
                onVerifying?.invoke(part.length(), if (expectedTotal > 0L) expectedTotal else approxBytes)
                if (expectedTotal > 0L && part.length() != expectedTotal) {
                    part.delete()
                    error("文件大小不完整（${part.length()} / $expectedTotal）")
                }
                if (!validator(part)) {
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
        if (!ok) throw (lastError ?: IllegalStateException("下载模型失败"))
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
