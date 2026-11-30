package dev.yunluo.zheguang.speech

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/** 离线语音模型下载器：支持散文件与 .tar.bz2 压缩包下载、HTTP Range 断点续传、SHA-256 校验、镜像回退与取消。 */
object SpeechModelDownloader {

    enum class Phase { DOWNLOADING, VERIFYING, EXTRACTING }

    data class Progress(
        val modelId: String,
        val fileIndex: Int,
        val fileCount: Int,
        val fileName: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val phase: Phase = Phase.DOWNLOADING,
    ) {
        val fraction: Float
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    fun download(
        context: Context,
        spec: SpeechModelSpec,
        cancelled: AtomicBoolean,
        onProgress: (Progress) -> Unit,
    ): Result<Unit> = runCatching {
        val dir = SpeechModelCatalog.modelDir(context, spec.id)
        dir.mkdirs()

        if (spec.archiveUrls.isNotEmpty()) {
            downloadAndExtractArchive(spec, dir, cancelled, onProgress)
            return@runCatching
        }

        val totalBytes = spec.files.sumOf { it.expectedBytes }
        var finishedBytes = 0L

        spec.files.forEachIndexed { index, fileSpec ->
            if (cancelled.get()) error("已取消下载")
            val target = File(dir, fileSpec.fileName)
            val alreadyReady = target.isFile && target.length() > 0L &&
                (fileSpec.expectedBytes <= 0L || target.length() == fileSpec.expectedBytes) &&
                (fileSpec.sha256.isEmpty() || sha256(target) == fileSpec.sha256)
            if (alreadyReady) {
                finishedBytes += if (fileSpec.expectedBytes > 0L) fileSpec.expectedBytes else target.length()
                onProgress(
                    Progress(
                        modelId = spec.id,
                        fileIndex = index + 1,
                        fileCount = spec.files.size,
                        fileName = fileSpec.fileName,
                        downloadedBytes = finishedBytes,
                        totalBytes = maxOf(totalBytes, finishedBytes),
                    ),
                )
                return@forEachIndexed
            }

            val part = File(dir, "${fileSpec.fileName}.part")
            var lastError: Throwable? = null
            var ok = false
            for (url in fileSpec.urls) {
                if (cancelled.get()) error("已取消下载")
                try {
                    downloadSingle(url, part, cancelled) { currentFileBytes, contentLength ->
                        val effectiveTotal = if (totalBytes > 0L) {
                            totalBytes
                        } else {
                            (finishedBytes + maxOf(contentLength, currentFileBytes)).coerceAtLeast(1L)
                        }
                        val done = (finishedBytes + currentFileBytes).coerceAtMost(effectiveTotal)
                        onProgress(
                            Progress(
                                modelId = spec.id,
                                fileIndex = index + 1,
                                fileCount = spec.files.size,
                                fileName = fileSpec.fileName,
                                downloadedBytes = done,
                                totalBytes = effectiveTotal,
                                phase = Phase.DOWNLOADING,
                            ),
                        )
                    }
                    onProgress(
                        Progress(
                            modelId = spec.id,
                            fileIndex = index + 1,
                            fileCount = spec.files.size,
                            fileName = fileSpec.fileName,
                            downloadedBytes = (finishedBytes + part.length()).coerceAtMost(maxOf(totalBytes, finishedBytes + part.length())),
                            totalBytes = maxOf(totalBytes, finishedBytes + part.length()),
                            phase = Phase.VERIFYING,
                        ),
                    )
                    if (fileSpec.sha256.isNotEmpty()) {
                        val actualHash = sha256(part)
                        if (actualHash != fileSpec.sha256) {
                            part.delete()
                            error("文件 ${fileSpec.fileName} 校验失败")
                        }
                    }
                    if (target.exists()) target.delete()
                    check(part.renameTo(target)) { "保存 ${fileSpec.fileName} 失败" }
                    ok = true
                    break
                } catch (t: Throwable) {
                    lastError = t
                    if (cancelled.get()) throw t
                }
            }
            if (!ok) throw (lastError ?: IllegalStateException("下载 ${fileSpec.fileName} 失败"))
            finishedBytes += if (fileSpec.expectedBytes > 0L) fileSpec.expectedBytes else target.length()
        }
    }

    private fun downloadAndExtractArchive(
        spec: SpeechModelSpec,
        dir: File,
        cancelled: AtomicBoolean,
        onProgress: (Progress) -> Unit,
    ) {
        val archivePart = File(dir, "${spec.id}.tar.bz2.part")
        var lastError: Throwable? = null
        var downloaded = false
        var actualTotalBytes = spec.archiveExpectedBytes
        for (url in spec.archiveUrls) {
            if (cancelled.get()) error("已取消下载")
            try {
                downloadSingle(url, archivePart, cancelled) { currentBytes, contentLength ->
                    val total = maxOf(
                        if (contentLength > 0L) contentLength else spec.archiveExpectedBytes,
                        currentBytes,
                    )
                    actualTotalBytes = total
                    onProgress(
                        Progress(
                            modelId = spec.id,
                            fileIndex = 1,
                            fileCount = 1,
                            fileName = spec.name,
                            downloadedBytes = currentBytes,
                            totalBytes = total,
                            phase = Phase.DOWNLOADING,
                        ),
                    )
                }
                onProgress(
                    Progress(
                        modelId = spec.id,
                        fileIndex = 1,
                        fileCount = 1,
                        fileName = spec.name,
                        downloadedBytes = archivePart.length(),
                        totalBytes = maxOf(actualTotalBytes, archivePart.length()),
                        phase = Phase.VERIFYING,
                    ),
                )
                if (spec.archiveSha256.isNotEmpty()) {
                    val actual = sha256(archivePart)
                    if (actual != spec.archiveSha256) {
                        archivePart.delete()
                        error("压缩包校验失败")
                    }
                }
                downloaded = true
                break
            } catch (t: Throwable) {
                lastError = t
                if (cancelled.get()) throw t
            }
        }
        if (!downloaded) throw (lastError ?: IllegalStateException("下载模型压缩包失败"))

        val expectedNames = spec.files.map { it.fileName }.toSet()
        val extractTotal = spec.files.sumOf { it.expectedBytes }.coerceAtLeast(1L)
        var extractedTotal = 0L
        var lastExtractReport = 0L
        try {
            TarArchiveInputStream(
                BZip2CompressorInputStream(BufferedInputStream(archivePart.inputStream(), 64 * 1024)),
            ).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (cancelled.get()) error("已取消下载")
                    if (!entry.isDirectory) {
                        val baseName = entry.name.substringAfterLast('/')
                        if (baseName in expectedNames) {
                            onProgress(
                                Progress(
                                    modelId = spec.id,
                                    fileIndex = 1,
                                    fileCount = 1,
                                    fileName = baseName,
                                    downloadedBytes = extractedTotal.coerceAtMost(extractTotal),
                                    totalBytes = extractTotal,
                                    phase = Phase.EXTRACTING,
                                ),
                            )
                            val outFile = File(dir, baseName)
                            val tmpFile = File(dir, "$baseName.tmp")
                            tmpFile.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (cancelled.get()) error("已取消下载")
                                    val n = tar.read(buf)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                    extractedTotal += n
                                    if (extractedTotal - lastExtractReport >= 512 * 1024) {
                                        lastExtractReport = extractedTotal
                                        onProgress(
                                            Progress(
                                                modelId = spec.id,
                                                fileIndex = 1,
                                                fileCount = 1,
                                                fileName = baseName,
                                                downloadedBytes = extractedTotal.coerceAtMost(extractTotal),
                                                totalBytes = extractTotal,
                                                phase = Phase.EXTRACTING,
                                            ),
                                        )
                                    }
                                }
                            }
                            if (outFile.exists()) outFile.delete()
                            check(tmpFile.renameTo(outFile)) { "解压 $baseName 失败" }
                        }
                    }
                    entry = tar.nextEntry
                }
            }
            for (fileSpec in spec.files) {
                val f = File(dir, fileSpec.fileName)
                check(f.isFile && f.length() > 0L) { "压缩包内缺少 ${fileSpec.fileName}" }
            }
        } finally {
            archivePart.delete()
        }
    }

    private fun downloadSingle(
        rawUrl: String,
        dest: File,
        cancelled: AtomicBoolean,
        onBytes: (downloaded: Long, contentLength: Long) -> Unit,
    ) {
        downloadSingleInternal(rawUrl, dest, cancelled, allowRetryReset = true, onBytes = onBytes)
    }

    private fun downloadSingleInternal(
        rawUrl: String,
        dest: File,
        cancelled: AtomicBoolean,
        allowRetryReset: Boolean,
        onBytes: (downloaded: Long, contentLength: Long) -> Unit,
    ) {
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
                    return
                }
                dest.delete()
                if (allowRetryReset) {
                    downloadSingleInternal(rawUrl, dest, cancelled, allowRetryReset = false, onBytes = onBytes)
                    return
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
                        if (cancelled.get()) error("已取消下载")
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        total += n
                        if (total - lastReport >= 128 * 1024) {
                            lastReport = total
                            onBytes(total, totalExpected)
                        }
                    }
                    onBytes(total, totalExpected)
                }
            }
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

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
