// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import dev.yunluo.zheguang.core.GitHubHostPolicy
import dev.yunluo.zheguang.core.SemVer
import dev.yunluo.zheguang.settings.ZgSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** 应用内更新的当前状态，设置页的条目与弹窗都读它。 */
internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val latest: String?) : UpdateState
    data class Available(val release: UpdateRelease) : UpdateState
    data class Downloading(val release: UpdateRelease, val downloaded: Long, val total: Long) : UpdateState
    data class Ready(val release: UpdateRelease, val file: File) : UpdateState
    data class Failed(
        val message: String,
        val release: UpdateRelease?,
        val openUrl: String? = null,
    ) : UpdateState
}

/**
 * 检查更新与下载安装包：开源版从 GitHub Releases 检查与下载，自用版读签名清单；下载后按 sha256 与签名校验再交给系统安装程序。
 *
 * Android 不允许普通应用静默安装，最后一步始终是用户在系统界面里点「安装」。
 */
internal object AppUpdater {

    /** 自动检查最短间隔。 */
    private const val CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000

    /** 下载前至少留出的空间余量。 */
    private const val SPACE_MARGIN = 64L * 1024 * 1024

    private const val TIMEOUT_MS = 15_000

    /** 清单本身只有几百字节，超过这个数就当拿到的不是清单。 */
    private const val MAX_MANIFEST_BYTES = 256 * 1024

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /** 当前选中的通道。 */
    fun channel(context: Context): UpdateChannel = UpdateChannel.of(ZgSettings.updateChannel(context))

    fun setChannel(context: Context, channel: UpdateChannel) {
        ZgSettings.setUpdateChannel(context, channel.id)
        check(context, manual = false)
    }

    /** 打开设置时调用：清掉装过的旧包，离上次检查超过 6 小时才去查。 */
    fun checkIfDue(context: Context) {
        val app = context.applicationContext
        scope.launch { cleanupInstalled(app) }
        val elapsed = System.currentTimeMillis() - ZgSettings.updateLastCheckMs(app)
        if (elapsed in 0 until CHECK_INTERVAL_MS) return
        check(app, manual = false)
    }

    /** 从桌面打开应用时调用：不管 6 小时的节流，这次一律去查一遍。 */
    fun checkOnOpen(context: Context) {
        val app = context.applicationContext
        scope.launch { cleanupInstalled(app) }
        check(app, manual = false)
    }

    /** 查当前通道有没有新版本。自动检查失败保持原状态，手动检查把原因显示出来。 */
    fun check(context: Context, manual: Boolean = true, onFinished: (() -> Unit)? = null) {
        val running = job
        if (running?.isActive == true) {
            if (onFinished != null) running.invokeOnCompletion { onFinished() }
            return
        }
        val app = context.applicationContext
        job = scope.launch {
            if (manual) _state.value = UpdateState.Checking
            try {
                val release = fetchRelease(app, channel(app))
                ZgSettings.setUpdateLastCheckMs(app, System.currentTimeMillis())
                val newer = release?.takeIf { isNewer(app, it) }
                ZgSettings.setUpdateNoticeCode(app, newer?.noticeKey() ?: 0)
                _state.value = if (newer != null) UpdateState.Available(newer) else UpdateState.UpToDate(release?.versionName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) _state.value = UpdateState.Failed(failureText(e), null)
                else ZgSettings.setUpdateLastCheckMs(app, System.currentTimeMillis())
            } finally {
                onFinished?.invoke()
            }
        }
    }

    private fun isNewer(context: Context, release: UpdateRelease): Boolean =
        if (release.fromGitHub) {
            SemVer.isNewer(release.versionName, installedVersionName(context))
        } else {
            release.versionCode > installedVersionCode(context)
        }

    /** 有可用更新且没被忽略时返回它，供设置页弹窗。 */
    fun pendingPrompt(context: Context): UpdateRelease? {
        val release = (_state.value as? UpdateState.Available)?.release ?: return null
        return release.takeIf { it.noticeKey() != ZgSettings.ignoredUpdateCode(context) }
    }

    /** 忽略这一版：之后自动检查不再为它弹窗，换新版本照旧提示。 */
    fun ignore(context: Context, release: UpdateRelease) {
        ZgSettings.setIgnoredUpdateCode(context, release.noticeKey())
    }

    private fun fetchRelease(context: Context, channel: UpdateChannel): UpdateRelease? {
        if (!UpdateEndpoints.usesManifestServer) {
            return fetchGitHubRelease(context, channel)
        }
        // 清单每次都现取，加个时间戳绕开中间层的缓存
        val url = "${UpdateEndpoints.manifest(channel)}?t=${System.currentTimeMillis()}"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            requestMethod = "GET"
            setRequestProperty("User-Agent", "ZheGuangIME/${installedVersionName(context)}")
            instanceFollowRedirects = true
        }
        try {
            val code = connection.responseCode
            // 重定向之后也要还在配置服务器上
            if (!connection.url.toString().startsWith(UpdateEndpoints.manifestBase)) throw IOException("清单被指向了别处")
            // 这个通道还没发过任何版本
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (code !in 200..299) throw IOException("HTTP $code")
            val text = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > MAX_MANIFEST_BYTES) throw IOException("清单太大")
                }
                output.toString("UTF-8")
            }
            return UpdateManifest.parse(text) ?: throw IOException("清单格式不对")
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchGitHubRelease(context: Context, channel: UpdateChannel): UpdateRelease? {
        val text = fetchTrustedGitHubText(
            url = UpdateEndpoints.GITHUB_RELEASES_API,
            userAgent = "ZheGuangIME/${installedVersionName(context)}",
            accept = "application/vnd.github+json",
            maxBytes = 1024 * 1024,
        ) ?: return null
        return GitHubReleaseParser.parse(
            jsonArrayText = text,
            channel = channel,
            supportedAbis = Build.SUPPORTED_ABIS.toList(),
            fetchChecksumText = { checksumUrl ->
                fetchTrustedGitHubText(
                    url = checksumUrl,
                    userAgent = "ZheGuangIME/${installedVersionName(context)}",
                    accept = "text/plain",
                    maxBytes = MAX_MANIFEST_BYTES,
                )
            },
        )
    }

    private fun fetchTrustedGitHubText(
        url: String,
        userAgent: String,
        accept: String,
        maxBytes: Int,
    ): String? {
        if (!GitHubHostPolicy.isTrustedUrl(url)) throw IOException("更新地址不是受信任的 GitHub 域名")
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            requestMethod = "GET"
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", accept)
            instanceFollowRedirects = true
        }
        try {
            val code = connection.responseCode
            if (!GitHubHostPolicy.isTrustedUrl(connection.url.toString())) {
                throw IOException("更新请求被重定向到非 GitHub 域名")
            }
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (code == HttpURLConnection.HTTP_FORBIDDEN || code == 429) {
                throw IOException("GitHub API 请求频率受限，请稍后再试")
            }
            if (code !in 200..299) throw IOException("HTTP $code")
            return connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > maxBytes) throw IOException("响应内容太大")
                }
                output.toString("UTF-8")
            }
        } finally {
            connection.disconnect()
        }
    }

    // 缓存目录：不进备份，空间紧张时系统可以清掉，大不了重新下载
    private fun updatesDir(context: Context) = File(context.cacheDir, "updates")

    /** 下载安装包；断了下一次接着已下载的部分续传。 */
    fun download(context: Context, release: UpdateRelease) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        job = scope.launch {
            val dir = updatesDir(app).apply { mkdirs() }
            val name = "zheguang-${release.noticeKey()}.apk"
            dir.listFiles()?.forEach { if (it.name != name && it.name != "$name.part") it.delete() }
            val target = File(dir, name)
            val partial = File(dir, "$name.part")
            try {
                if (!(target.isFile && target.length() == release.sizeBytes && digestMatches(target, release.sha256))) {
                    target.delete()
                    val needed = release.sizeBytes - partial.length().coerceAtMost(release.sizeBytes) + SPACE_MARGIN
                    if (needed > 0 && dir.usableSpace in 0 until needed) throw IOException("空间不够")
                    if (release.sizeBytes > 0 && partial.length() > release.sizeBytes) partial.delete()
                    fetchApk(release, partial)
                    if (release.sizeBytes > 0 && partial.length() != release.sizeBytes) throw IOException("下载不完整")
                    if (!digestMatches(partial, release.sha256)) {
                        partial.delete()
                        throw IOException("校验失败")
                    }
                    if (!partial.renameTo(target)) throw IOException("无法保存安装包")
                }
                when (val result = verifyApk(app, target, release)) {
                    ApkVerifyResult.Ok -> _state.value = UpdateState.Ready(release, target)
                    is ApkVerifyResult.Rejected -> {
                        target.delete()
                        _state.value = UpdateState.Failed(result.message, release, result.openUrl)
                    }
                }
            } catch (e: CancellationException) {
                _state.value = UpdateState.Available(release)
                throw e
            } catch (e: Exception) {
                _state.value = UpdateState.Failed(failureText(e), release)
            }
        }
    }

    fun cancelDownload() {
        val current = _state.value
        job?.cancel()
        if (current is UpdateState.Downloading) _state.value = UpdateState.Available(current.release)
    }

    private suspend fun fetchApk(release: UpdateRelease, partial: File) {
        if (release.fromGitHub && !GitHubHostPolicy.isTrustedUrl(release.apkUrl)) {
            throw IOException("安装包地址不是受信任的 GitHub 域名")
        }
        val offset = if (partial.isFile) partial.length() else 0L
        val connection = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = 60_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "ZheGuangIME")
            if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
            instanceFollowRedirects = true
        }
        try {
            val code = connection.responseCode
            val finalUrl = connection.url.toString()
            if (release.fromGitHub) {
                if (!GitHubHostPolicy.isTrustedUrl(finalUrl)) throw IOException("安装包被指向了非 GitHub 域名")
            } else {
                if (!finalUrl.startsWith(UpdateEndpoints.manifestBase)) throw IOException("安装包被指向了别处")
            }
            if (code == HttpURLConnection.HTTP_NOT_FOUND) throw IOException("服务器上找不到这个安装包")
            if (code !in 200..299) throw IOException("HTTP $code")
            // 服务器不认续传时从头写
            val append = offset > 0 && code == HttpURLConnection.HTTP_PARTIAL
            var downloaded = if (append) offset else 0L
            val total = release.sizeBytes.takeIf { it > 0 }
                ?: connection.contentLengthLong.takeIf { it > 0 }?.plus(downloaded) ?: -1L
            _state.value = UpdateState.Downloading(release, downloaded, total)
            var lastReport = 0L
            // 取协程上下文要在这里取：下面两层 use 的 lambda 不是挂起函数
            val context = currentCoroutineContext()
            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        context.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0 && downloaded > total) throw IOException("下载内容超出预期")
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 200) {
                            lastReport = now
                            _state.value = UpdateState.Downloading(release, downloaded, total)
                        }
                    }
                }
            }
            _state.value = UpdateState.Downloading(release, downloaded, total)
        } finally {
            connection.disconnect()
        }
    }

    private fun digestMatches(file: File, sha256: String): Boolean {
        if (sha256.isBlank()) return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    private sealed interface ApkVerifyResult {
        data object Ok : ApkVerifyResult
        data class Rejected(val message: String, val openUrl: String? = null) : ApkVerifyResult
    }

    /** 装之前先自己看一遍：是这个包名、满足证书策略、比现在装的新、签名与已装的一致。 */
    private fun verifyApk(context: Context, apk: File, release: UpdateRelease): ApkVerifyResult {
        val archive = archiveInfo(context, apk)
            ?: return ApkVerifyResult.Rejected("下载的安装包打不开，请重新下载")
        if (archive.packageName != context.packageName) {
            return ApkVerifyResult.Rejected("下载的文件不是晢珖安装包")
        }
        val pinCerts = UpdateSigning.APK_CERT_SHA256
        if (pinCerts.isNotEmpty()) {
            val certs = signatures(archive)?.map { UpdateSigning.certDigest(it.toByteArray()) }?.toSet()
            if (certs != null && certs != pinCerts) {
                return ApkVerifyResult.Rejected("安装包不是发布用的密钥签的，拒绝安装")
            }
        }
        if (!release.fromGitHub && PackageInfoCompat.getLongVersionCode(archive) <= installedVersionCode(context)) {
            return ApkVerifyResult.Rejected("下载的安装包不比现在装的新")
        }
        if (release.fromGitHub) {
            val apkVer = archive.versionName?.trim().orEmpty()
            val installedVer = installedVersionName(context).trim()
            if (apkVer.isNotEmpty() && SemVer.parse(apkVer) != null && SemVer.parse(installedVer) != null &&
                !SemVer.isNewer(apkVer, installedVer)
            ) {
                return ApkVerifyResult.Rejected("下载的安装包不比现在装的新")
            }
        }
        val newSigners = signers(archive)
        // 已装那一份也要带上请求签名的 flag，否则 signingInfo 是空的、这一比较永远被跳过
        val oldSigners = installedInfo(context, signingFlags())?.let { signers(it) }
        // 个别系统读不出已装应用的签名时交给系统安装程序把关
        if (newSigners != null && oldSigners != null && newSigners != oldSigners) {
            return ApkVerifyResult.Rejected(
                message = "安装包签名与当前已安装版本不一致（例如自编译版本），请前往 GitHub Releases 页面手动处理",
                openUrl = release.htmlUrl.ifBlank { UpdateEndpoints.GITHUB_RELEASES_WEB },
            )
        }
        return ApkVerifyResult.Ok
    }

    /** 交给系统安装程序；文件没了或还没允许安装未知应用时返回 false。 */
    fun install(context: Context, file: File): Boolean {
        if (!file.isFile) {
            _state.value = UpdateState.Failed("安装包已经不在缓存里了，请重新下载", null)
            return false
        }
        // 只把下载目录里的文件交出去，别的一律不装
        val inside = runCatching { file.canonicalFile.parentFile == updatesDir(context).canonicalFile }
            .getOrDefault(false)
        if (!inside) {
            _state.value = UpdateState.Failed("安装包不在下载目录里，拒绝安装", null)
            return false
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return false
        }
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return false
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** 装上新版后，下载目录里旧的或已失效的安装包都删掉。 */
    private fun cleanupInstalled(context: Context) {
        if (!UpdateEndpoints.usesManifestServer) {
            val activeNotice = ZgSettings.updateNoticeCode(context)
            updatesDir(context).listFiles()?.forEach { file ->
                val key = Regex("""^zheguang-(\d+)\.apk""").find(file.name)?.groupValues?.get(1)?.toIntOrNull()
                if (activeNotice <= 0 || key != activeNotice) file.delete()
            }
            return
        }
        val installed = installedVersionCode(context)
        updatesDir(context).listFiles()?.forEach { file ->
            val code = Regex("""^zheguang-(\d+)\.apk""").find(file.name)?.groupValues?.get(1)?.toLongOrNull()
            if (code == null || code <= installed) file.delete()
        }
    }

    /** 读 APK 的包信息；同时要旧签名字段，个别 ROM 只回填其中一种。 */
    private fun archiveInfo(context: Context, apk: File): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        } else {
            @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(
                    apk.path,
                    PackageManager.PackageInfoFlags.of(flags.toLong()),
                )
            } else {
                @Suppress("DEPRECATION") context.packageManager.getPackageArchiveInfo(apk.path, flags)
            }
        }.getOrNull()
    }

    /** 包里带的签名证书。 */
    private fun signatures(info: PackageInfo?): Array<Signature>? {
        if (info == null) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        @Suppress("DEPRECATION")
        val legacy = info.signatures
        return legacy?.takeIf { it.isNotEmpty() }
    }

    private fun signers(info: PackageInfo?): Set<String>? =
        signatures(info)?.map { it.toCharsString() }?.toSet()

    /** 读签名要用的 flag：API 28 起要 GET_SIGNING_CERTIFICATES，同时带上旧字段兼容部分 ROM。 */
    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        } else {
            @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        }

    private fun installedInfo(context: Context, flags: Int = 0): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, flags)
        }
    }.getOrNull()

    /** 现在装着的交付序号，读不到时按 0 算。 */
    fun installedVersionCode(context: Context): Long =
        installedInfo(context)?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0L

    /** 现在装着的版本名。 */
    fun installedVersionName(context: Context): String = installedInfo(context)?.versionName.orEmpty()

    private fun failureText(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        val text = chain.joinToString(" ") { it.message.orEmpty() }
        return when {
            chain.any { it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.SocketTimeoutException } ->
                "连不上更新服务器，请检查网络后重试"
            "空间不够" in text || "No space left" in text -> "存储空间不够，清理一些后重试"
            "校验失败" in text || "下载不完整" in text -> "下载的安装包不完整，请重试"
            "找不到这个安装包" in text -> "服务器上找不到这个安装包，可能刚被清理掉了"
            else -> "更新失败：${chain.firstNotNullOfOrNull { it.message } ?: "未知原因"}"
        }
    }
}
