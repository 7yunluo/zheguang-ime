// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.ClipboardSync
import dev.yunluo.zheguang.core.SyncClipboardEntry
import dev.yunluo.zheguang.core.SyncClipboardState
import dev.yunluo.zheguang.core.SyncCrypto
import dev.yunluo.zheguang.core.SyncKeys
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * 桌面端剪贴板同步：把电脑复制推到 WebDAV / 云端服务，或从远端拉最新 1 条写入系统剪贴板。
 */
internal class ClipboardSyncService(
    private val config: SyncConfig,
    private val out: (String) -> Unit,
) {

    private data class LocalState(
        var deviceId: String = "",
        var targetKey: String = "",
        var etag: String = "",
        var lastClipboardHash: String = "",
        var lastCloudHash: String = "",
        var lastCloudTime: Long = 0L,
        var tokenTarget: String = "",
        var token: String = "",
        var salt: String = "",
    )

    private data class CachedKeys(
        val target: String,
        val salt: String,
        val passwordHash: String,
        val keys: SyncKeys,
    )

    private val stateFile: Path = Paths.clipboardStateFile()
    private val localFile: Path = Paths.clipboardLocalFile()
    private val remoteFile: Path = Paths.clipboardRemoteFile()
    private val stateLock = Any()
    private val workLock = ReentrantLock()
    private val clientLock = Any()
    private var cachedCloudKey: String = ""
    private var cachedCloudClient: CloudClient? = null
    private var cachedDavKey: String = ""
    private var cachedDavClient: WebDavClient? = null
    private var cachedKeys: CachedKeys? = null

    /** 把本机剪贴板文字（参数或系统剪贴板）推到远端；与上次相同则直接跳过。 */
    fun push(textOverride: String?, cfg: SyncConfig = config): Int {
        if (!cfg.clipboardSync || cfg.mode == SyncMode.NONE) return 0
        if (!isConfigured(cfg)) return 0
        val text = (textOverride ?: readSystemClipboard()).orEmpty()
        if (text.isEmpty() || text.length > ClipboardSync.MAX_TEXT_CHARS) return 0
        val hash = ClipboardSync.keyHash(text)
        val target = cfg.targetKey()
        val encoded: ByteArray
        val mergedState: SyncClipboardState
        synchronized(stateLock) {
            val state = loadState()
            if (state.targetKey != target) {
                resetRemoteCacheLocked(state, target)
            }
            if (state.targetKey == target && state.lastClipboardHash == hash) {
                return 0
            }
            val now = System.currentTimeMillis()
            val existing = loadLocalEntries()
            val cachedRemote = loadRemoteState()
            mergedState = ClipboardSync.merge(
                localEntries = existing + SyncClipboardEntry(
                    text = text,
                    mime = "text/plain",
                    time = now,
                    device = state.deviceId,
                ),
                localDeleted = cachedRemote?.deleted.orEmpty(),
                remote = cachedRemote,
                now = now,
            )
            saveLocalEntries(mergedState.entries)
            saveRemoteState(mergedState)
            encoded = ClipboardSync.encode(mergedState)
        }
        val newEtag = when (cfg.mode) {
            SyncMode.WEBDAV -> {
                val client = webDavClient(cfg)
                client.ensureRoot()
                client.put(ClipboardSync.FILE_NAME, encoded)
            }
            SyncMode.CLOUD -> uploadCloud(cfg, encoded)
            SyncMode.NONE -> return 0
        }
        synchronized(stateLock) {
            val state = loadState()
            state.targetKey = target
            state.etag = newEtag
            state.lastClipboardHash = hash
            saveState(state)
        }
        out("已上传剪贴板（${mergedState.entries.size} 条）")
        return 0
    }

    /** 拉取远端最新 1 条其他设备复制的记录，若有更新则写入系统剪贴板。 */
    fun pull(cfg: SyncConfig = config): Int {
        if (!cfg.clipboardSync || cfg.mode == SyncMode.NONE) return 0
        if (!isConfigured(cfg)) return 0
        val knownEtag = synchronized(stateLock) {
            val state = loadState()
            val target = cfg.targetKey()
            if (state.targetKey != target) {
                resetRemoteCacheLocked(state, target)
                saveState(state)
            }
            state.etag.ifBlank { null }
        }
        val (remote, newEtag) = when (cfg.mode) {
            SyncMode.WEBDAV -> pullWebDav(cfg, knownEtag)
            SyncMode.CLOUD -> pullCloud(cfg, knownEtag)
            SyncMode.NONE -> return 0
        }
        applyPulledState(cfg, remote, newEtag)
        return 0
    }

    /**
     * 常驻监听模式：供 fcitx5 插件单进程长期运行，省掉重复起 JVM 与网络流量。
     *
     * - 云端同步：长轮询 `/api/v1/clipboard/wait`（无更新 204 零正文流量，有更新几十毫秒即拉下）；
     * - WebDAV：条件 `If-None-Match`（304 零正文流量），局域网 1.5s / 公网 5s；
     * - stdin 收到 `PUSH` 或 `PUSH <base64>` 时立刻推一次，stdin 遇到 EOF（插件关闭或关掉开关）毫秒级退出。
     */
    fun watch(): Int {
        val running = AtomicBoolean(true)
        val pushRequested = AtomicBoolean(false)
        val pushTextOverride = AtomicReference<String?>(null)
        val pauseWaitForPush = AtomicBoolean(false)
        val waitingCloud = AtomicBoolean(false)
        val activeWaitClient = AtomicReference<CloudClient?>(null)
        val watchThread = Thread.currentThread()

        val pushLock = ReentrantLock()
        val pushCondition = pushLock.newCondition()
        val resumeCondition = pushLock.newCondition()

        val stdinThread = thread(isDaemon = true, name = "clipboard-stdin") {
            runCatching {
                BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8)).use { reader ->
                    while (running.get()) {
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed == "PUSH") {
                            pushTextOverride.set(null)
                            pushRequested.set(true)
                            pushLock.withLock { pushCondition.signalAll() }
                        } else if (trimmed.startsWith("PUSH ")) {
                            val b64 = trimmed.removePrefix("PUSH ").trim()
                            val decoded = runCatching {
                                Base64.getDecoder().decode(b64).toString(Charsets.UTF_8)
                            }.getOrNull()
                            if (decoded != null) {
                                pushTextOverride.set(decoded)
                                pushRequested.set(true)
                                pushLock.withLock { pushCondition.signalAll() }
                            }
                        }
                    }
                }
            }
            running.set(false)
            activeWaitClient.get()?.cancelWait()
            watchThread.interrupt()
            pushLock.withLock {
                pushCondition.signalAll()
                resumeCondition.signalAll()
            }
        }

        val pushThread = thread(isDaemon = true, name = "clipboard-push") {
            while (running.get()) {
                pushLock.withLock {
                    while (running.get() && !pushRequested.get()) {
                        pushCondition.await(1, TimeUnit.SECONDS)
                    }
                }
                if (!running.get()) break
                if (pushRequested.getAndSet(false)) {
                    val text = pushTextOverride.getAndSet(null)
                    pauseWaitForPush.set(true)
                    if (waitingCloud.get()) {
                        activeWaitClient.get()?.cancelWait()
                    }
                    try {
                        workLock.withLock {
                            runCatching {
                                val cfg = Workspace.config()
                                SyncLock.acquireBlocking("clipboard.lock")?.use { push(text, cfg) }
                            }.onFailure {
                                out("剪贴板推送失败：${it.message}")
                            }
                        }
                    } finally {
                        pauseWaitForPush.set(false)
                        pushLock.withLock { resumeCondition.signalAll() }
                    }
                }
            }
        }

        var backoffMs = 2_000L
        while (running.get()) {
            if (pauseWaitForPush.get()) {
                pushLock.withLock {
                    while (running.get() && pauseWaitForPush.get()) {
                        resumeCondition.await(200, TimeUnit.MILLISECONDS)
                    }
                }
                continue
            }
            val cfg = runCatching { Workspace.config() }.getOrDefault(config)
            if (!cfg.clipboardSync || cfg.mode == SyncMode.NONE || !isConfigured(cfg)) {
                Thread.sleep(2_000L)
                continue
            }
            try {
                when (cfg.mode) {
                    SyncMode.CLOUD -> {
                        val knownEtag = synchronized(stateLock) {
                            val state = loadState()
                            val target = cfg.targetKey()
                            if (state.targetKey != target) {
                                resetRemoteCacheLocked(state, target)
                                saveState(state)
                            }
                            state.etag.ifBlank { null }
                        }
                        val client = cloudClient(cfg)
                        activeWaitClient.set(client)
                        waitingCloud.set(true)
                        val (remote, newEtag) = try {
                            waitCloud(cfg, client, knownEtag, timeoutSeconds = 30)
                        } finally {
                            waitingCloud.set(false)
                            activeWaitClient.compareAndSet(client, null)
                        }
                        if (running.get() && !pauseWaitForPush.get()) {
                            workLock.withLock {
                                SyncLock.acquireBlocking("clipboard.lock")?.use {
                                    applyPulledState(cfg, remote, newEtag)
                                }
                            }
                        }
                        backoffMs = 2_000L
                    }
                    SyncMode.WEBDAV -> {
                        workLock.withLock {
                            SyncLock.acquireBlocking("clipboard.lock")?.use { pull(cfg) }
                        }
                        backoffMs = 2_000L
                        val interval = if (WebDavClient.isLocalAddress(cfg.webdavUrl)) 1_500L else 5_000L
                        Thread.sleep(interval)
                    }
                    SyncMode.NONE -> Thread.sleep(2_000L)
                }
            } catch (_: InterruptedException) {
                if (!running.get()) break
                // 推送前主动打断挂起等待：清空中断标记，让推送先跑完
                Thread.interrupted()
            } catch (e: Exception) {
                if (!running.get()) break
                out("剪贴板同步暂不可用：${e.message}")
                Thread.sleep(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
        running.set(false)
        activeWaitClient.get()?.cancelWait()
        pushLock.withLock {
            pushCondition.signalAll()
            resumeCondition.signalAll()
        }
        stdinThread.join(500L)
        pushThread.join(500L)
        return 0
    }

    private fun applyPulledState(
        cfg: SyncConfig,
        remote: SyncClipboardState?,
        newEtag: String?,
    ) {
        var textToWrite: String? = null
        var fromDevice = ""
        synchronized(stateLock) {
            val state = loadState()
            val target = cfg.targetKey()
            if (state.targetKey != target) {
                resetRemoteCacheLocked(state, target)
            }
            if (newEtag != null && newEtag != state.etag) {
                state.etag = newEtag
            }
            if (remote != null) {
                saveRemoteState(remote)
                val deletedMap = remote.deleted.associate { it.keyHash to it.deletedAt }
                // 一次只接收其他设备最新的一条
                val item = remote.entries
                    .asSequence()
                    .filter { it.device.isNotBlank() && it.device != state.deviceId }
                    .filter { entry ->
                        val removedAt = deletedMap[ClipboardSync.keyHash(entry.text)]
                        removedAt == null || entry.time > removedAt
                    }
                    .maxByOrNull { it.time }
                if (item != null && item.text.isNotEmpty() && item.text.length <= ClipboardSync.MAX_TEXT_CHARS) {
                    val hash = ClipboardSync.keyHash(item.text)
                    val newer = hash != state.lastCloudHash || item.time > state.lastCloudTime
                    if (newer) {
                        state.lastCloudHash = hash
                        state.lastCloudTime = item.time
                        if (hash != state.lastClipboardHash) {
                            state.lastClipboardHash = hash
                            val merged = ClipboardSync.merge(
                                localEntries = loadLocalEntries() + item,
                                localDeleted = remote.deleted,
                                remote = remote,
                                now = System.currentTimeMillis(),
                            )
                            saveLocalEntries(merged.entries)
                            textToWrite = item.text
                            fromDevice = item.device
                        }
                    }
                }
            }
            saveState(state)
        }
        textToWrite?.let { text ->
            writeSystemClipboard(text)
            out("已写入系统剪贴板（来自 $fromDevice）")
        }
    }

    private fun isConfigured(cfg: SyncConfig): Boolean = when (cfg.mode) {
        SyncMode.NONE -> false
        SyncMode.WEBDAV -> cfg.webdavUrl.isNotBlank() && cfg.webdavUser.isNotBlank() && cfg.password.isNotBlank()
        SyncMode.CLOUD -> cfg.cloudUser.isNotBlank() && cfg.password.isNotBlank()
    }

    private fun cloudClient(cfg: SyncConfig): CloudClient = synchronized(clientLock) {
        val key = "${cfg.cloudUrl}|${cfg.timeoutSeconds}"
        val existing = cachedCloudClient
        if (existing != null && cachedCloudKey == key) return existing
        CloudClient(cfg.cloudUrl, cfg.timeoutSeconds).also {
            cachedCloudKey = key
            cachedCloudClient = it
        }
    }

    private fun webDavClient(cfg: SyncConfig): WebDavClient = synchronized(clientLock) {
        val key = "${cfg.webdavUrl}|${cfg.webdavUser}|${cfg.password}|${cfg.webdavPath}|${cfg.timeoutSeconds}"
        val existing = cachedDavClient
        if (existing != null && cachedDavKey == key) return existing
        WebDavClient(
            cfg.webdavUrl,
            cfg.webdavUser,
            cfg.password,
            cfg.webdavPath,
            cfg.timeoutSeconds,
        ).also {
            cachedDavKey = key
            cachedDavClient = it
        }
    }

    private fun pullWebDav(cfg: SyncConfig, knownEtag: String?): Pair<SyncClipboardState?, String?> {
        val client = webDavClient(cfg)
        return when (val got = client.getIfChanged(ClipboardSync.FILE_NAME, knownEtag)) {
            DavConditionalGet.NotModified, DavConditionalGet.NotFound -> null to knownEtag
            is DavConditionalGet.Hit -> {
                val tag = got.etag.ifBlank { "sha256:${SyncCrypto.sha256Hex(got.bytes)}" }
                if (tag == knownEtag) return null to tag
                val decoded = runCatching { ClipboardSync.decode(got.bytes) }.getOrNull()
                decoded to tag
            }
        }
    }

    private fun pullCloud(cfg: SyncConfig, knownEtag: String?): Pair<SyncClipboardState?, String?> {
        val client = cloudClient(cfg)
        val (keys, token) = ensureCloudAuth(cfg, client, forceRelogin = false)
        val download = try {
            client.downloadIfChanged(token, ClipboardSync.CLOUD_ID, knownEtag)
        } catch (e: CloudHttpException) {
            if (e.code != 401) throw e
            val (freshKeys, freshToken) = ensureCloudAuth(cfg, client, forceRelogin = true)
            return decodeCloudDownload(
                freshKeys,
                client.downloadIfChanged(freshToken, ClipboardSync.CLOUD_ID, knownEtag),
            )
        }
        return decodeCloudDownload(keys, download)
    }

    private fun waitCloud(
        cfg: SyncConfig,
        client: CloudClient,
        knownEtag: String?,
        timeoutSeconds: Int,
    ): Pair<SyncClipboardState?, String?> {
        val (keys, token) = ensureCloudAuth(cfg, client, forceRelogin = false)
        val download = try {
            client.waitClipboard(token, knownEtag, timeoutSeconds)
        } catch (e: CloudHttpException) {
            if (e.code != 401) throw e
            val (freshKeys, freshToken) = ensureCloudAuth(cfg, client, forceRelogin = true)
            return decodeCloudDownload(
                freshKeys,
                client.waitClipboard(freshToken, knownEtag, timeoutSeconds),
            )
        }
        return decodeCloudDownload(keys, download)
    }

    private fun decodeCloudDownload(
        keys: SyncKeys,
        download: CloudConditionalDownload,
    ): Pair<SyncClipboardState?, String?> = when (download) {
        CloudConditionalDownload.NotModified, CloudConditionalDownload.NotFound -> null to null
        is CloudConditionalDownload.Hit -> {
            val plain = runCatching {
                SyncCrypto.decryptData(
                    keys.encryptionKey,
                    download.bytes,
                    ClipboardSync.CLOUD_ID.toByteArray(Charsets.UTF_8),
                )
            }.getOrElse { throw IOException("云端剪贴板包解密失败或密码不对") }
            val state = ClipboardSync.decode(plain)
            val sha = download.sha256.ifBlank { SyncCrypto.sha256Hex(download.bytes) }
            state to sha
        }
    }

    private fun uploadCloud(cfg: SyncConfig, encoded: ByteArray): String {
        val client = cloudClient(cfg)
        val (keys, token) = ensureCloudAuth(cfg, client, forceRelogin = false)
        val encrypted = SyncCrypto.encryptData(
            keys.encryptionKey,
            encoded,
            ClipboardSync.CLOUD_ID.toByteArray(Charsets.UTF_8),
        )
        val encryptedName = SyncCrypto.encryptText(keys.encryptionKey, "剪贴板同步")
        try {
            client.upload(
                token = token,
                id = ClipboardSync.CLOUD_ID,
                slot = ClipboardSync.CLOUD_SLOT,
                encryptedName = encryptedName,
                bytes = encrypted,
            )
        } catch (e: CloudHttpException) {
            if (e.code != 401) throw e
            val (_, freshToken) = ensureCloudAuth(cfg, client, forceRelogin = true)
            client.upload(
                token = freshToken,
                id = ClipboardSync.CLOUD_ID,
                slot = ClipboardSync.CLOUD_SLOT,
                encryptedName = encryptedName,
                bytes = encrypted,
            )
        }
        return SyncCrypto.sha256Hex(encrypted)
    }

    private fun ensureCloudAuth(
        cfg: SyncConfig,
        client: CloudClient,
        forceRelogin: Boolean,
    ): Pair<SyncKeys, String> {
        val target = cfg.targetKey()
        val snapshot = synchronized(stateLock) { loadState() }
        var registeredToken: String? = null
        val saltText = if (snapshot.tokenTarget == target && snapshot.salt.isNotBlank()) {
            snapshot.salt
        } else {
            client.prelogin(cfg.cloudUser) ?: run {
                val freshSalt = SyncCrypto.newSalt()
                val freshKeys = SyncCrypto.deriveKeys(cfg.password, freshSalt)
                val saltB64 = Base64.getEncoder().encodeToString(freshSalt)
                registeredToken = client.register(
                    username = cfg.cloudUser,
                    kdfSalt = saltB64,
                    authKey = freshKeys.authKey,
                )
                saltB64
            }
        }
        val passHash = SyncCrypto.sha256Hex(cfg.password.toByteArray(Charsets.UTF_8))
        val keys = synchronized(clientLock) {
            val cached = cachedKeys
            if (cached != null && cached.target == target && cached.salt == saltText && cached.passwordHash == passHash) {
                cached.keys
            } else {
                val salt = Base64.getDecoder().decode(saltText)
                SyncCrypto.deriveKeys(cfg.password, salt).also {
                    cachedKeys = CachedKeys(target, saltText, passHash, it)
                }
            }
        }
        if (registeredToken == null && !forceRelogin && snapshot.tokenTarget == target && snapshot.token.isNotBlank()) {
            if (snapshot.salt != saltText) {
                synchronized(stateLock) {
                    val fresh = loadState()
                    fresh.tokenTarget = target
                    fresh.salt = saltText
                    saveState(fresh)
                }
            }
            return keys to snapshot.token
        }
        val token = registeredToken ?: client.login(cfg.cloudUser, keys.authKey)
        synchronized(stateLock) {
            val fresh = loadState()
            fresh.tokenTarget = target
            fresh.token = token
            fresh.salt = saltText
            saveState(fresh)
        }
        return keys to token
    }

    private fun resetRemoteCacheLocked(state: LocalState, newTarget: String) {
        state.targetKey = newTarget
        state.etag = ""
        state.lastCloudHash = ""
        state.lastCloudTime = 0L
        runCatching { Files.deleteIfExists(remoteFile) }
    }

    private fun loadState(): LocalState {
        val state = LocalState()
        if (Files.isRegularFile(stateFile)) {
            runCatching {
                val values = HashMap<String, String>()
                Files.readAllLines(stateFile, Charsets.UTF_8).forEach { line ->
                    val index = line.indexOf('=')
                    if (index > 0) values[line.take(index).trim()] = line.substring(index + 1)
                }
                state.deviceId = values["device_id"].orEmpty()
                state.targetKey = values["target_key"].orEmpty()
                state.etag = values["etag"].orEmpty()
                state.lastClipboardHash = values["last_clipboard_hash"].orEmpty()
                state.lastCloudHash = values["last_cloud_hash"].orEmpty()
                state.lastCloudTime = values["last_cloud_time"]?.toLongOrNull() ?: 0L
                state.tokenTarget = values["token_target"].orEmpty()
                state.token = values["token"].orEmpty()
                state.salt = values["salt"].orEmpty()
            }
        }
        if (state.deviceId.isBlank()) {
            state.deviceId = Paths.persistentDeviceId()
            saveState(state)
        } else {
            val idFile = Paths.deviceIdFile()
            val hasShared = Files.isRegularFile(idFile) &&
                runCatching { Files.readString(idFile, Charsets.UTF_8).trim().isNotEmpty() }.getOrDefault(false)
            if (!hasShared) {
                runCatching { Paths.writeText(idFile, "${state.deviceId.trim()}\n") }
            }
        }
        return state
    }

    private fun saveState(state: LocalState) {
        val text = buildString {
            appendLine("device_id=${state.deviceId}")
            appendLine("target_key=${state.targetKey}")
            appendLine("etag=${state.etag}")
            appendLine("last_clipboard_hash=${state.lastClipboardHash}")
            appendLine("last_cloud_hash=${state.lastCloudHash}")
            appendLine("last_cloud_time=${state.lastCloudTime}")
            appendLine("token_target=${state.tokenTarget}")
            appendLine("token=${state.token}")
            appendLine("salt=${state.salt}")
        }
        Paths.writeText(stateFile, text, "rw-------")
    }

    private fun loadLocalEntries(): List<SyncClipboardEntry> {
        if (!Files.isRegularFile(localFile)) return emptyList()
        return runCatching {
            ClipboardSync.decode(Files.readAllBytes(localFile)).entries
        }.getOrDefault(emptyList())
    }

    private fun saveLocalEntries(entries: List<SyncClipboardEntry>) {
        writeAtomicClip(localFile, ClipboardSync.encode(SyncClipboardState(entries = entries.take(ClipboardSync.MAX_ENTRIES))))
    }

    private fun loadRemoteState(): SyncClipboardState? {
        if (!Files.isRegularFile(remoteFile)) return null
        return runCatching {
            ClipboardSync.decode(Files.readAllBytes(remoteFile))
        }.getOrNull()
    }

    private fun saveRemoteState(state: SyncClipboardState) {
        writeAtomicClip(remoteFile, ClipboardSync.encode(state))
    }

    private fun writeAtomicClip(target: Path, encoded: ByteArray) {
        Paths.ensureDir(target.parent)
        val temp = Files.createTempFile(target.parent, target.fileName.toString(), ".tmp")
        Files.write(temp, encoded)
        runCatching { Paths.setMode(temp, "rw-------") }
        Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    private fun readSystemClipboard(): String? {
        if (Paths.isWindows) return readWindowsClipboard()
        val candidates = clipboardReadCommands()
        for (cmd in candidates) {
            val result = runCatching {
                val process = ProcessBuilder(cmd)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                val bytes = process.inputStream.readBytes()
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    return@runCatching null
                }
                if (process.exitValue() == 0) bytes.toString(Charsets.UTF_8) else null
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    private fun writeSystemClipboard(text: String) {
        if (Paths.isWindows) {
            writeWindowsClipboard(text)
            return
        }
        val candidates = clipboardWriteCommands()
        if (candidates.isEmpty()) throw IOException("找不到 wl-copy / xclip / xsel，无法写入系统剪贴板")
        val bytes = text.toByteArray(Charsets.UTF_8)
        for (cmd in candidates) {
            val ok = runCatching {
                val process = ProcessBuilder(cmd)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                process.outputStream.use { it.write(bytes) }
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    return@runCatching false
                }
                process.exitValue() == 0
            }.getOrDefault(false)
            if (ok) return
        }
        throw IOException("写入系统剪贴板失败")
    }

    private fun readWindowsClipboard(): String? {
        val clipboard = try {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard
        } catch (_: java.awt.HeadlessException) {
            return null
        } catch (_: Exception) {
            return null
        }
        repeat(4) { attempt ->
            try {
                val contents = clipboard.getContents(null) ?: return null
                if (!contents.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.stringFlavor)) {
                    return null
                }
                return contents.getTransferData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
            } catch (_: IllegalStateException) {
                if (attempt < 3) Thread.sleep(15L)
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    private fun writeWindowsClipboard(text: String) {
        val clipboard = try {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard
        } catch (e: java.awt.HeadlessException) {
            throw IOException("当前会话无桌面环境，无法写入系统剪贴板", e)
        } catch (e: Exception) {
            throw IOException("无法访问系统剪贴板：${e.message}", e)
        }
        val selection = java.awt.datatransfer.StringSelection(text)
        var lastError: IllegalStateException? = null
        repeat(5) { attempt ->
            try {
                clipboard.setContents(selection, null)
                return
            } catch (e: IllegalStateException) {
                lastError = e
                if (attempt < 4) Thread.sleep(20L)
            }
        }
        throw IOException("写入系统剪贴板失败：${lastError?.message ?: "剪贴板被占用"}", lastError)
    }

    private fun clipboardReadCommands(): List<List<String>> {
        val list = ArrayList<List<String>>()
        if (!System.getenv("WAYLAND_DISPLAY").isNullOrBlank()) {
            list.add(listOf("wl-paste", "-n"))
        }
        if (!System.getenv("DISPLAY").isNullOrBlank()) {
            list.add(listOf("xclip", "-o", "-selection", "clipboard"))
            list.add(listOf("xsel", "--clipboard", "--output"))
        }
        return list
    }

    private fun clipboardWriteCommands(): List<List<String>> {
        val list = ArrayList<List<String>>()
        if (!System.getenv("WAYLAND_DISPLAY").isNullOrBlank()) {
            list.add(listOf("wl-copy"))
        }
        if (!System.getenv("DISPLAY").isNullOrBlank()) {
            list.add(listOf("xclip", "-selection", "clipboard"))
            list.add(listOf("xsel", "--clipboard", "--input"))
        }
        return list
    }
}
