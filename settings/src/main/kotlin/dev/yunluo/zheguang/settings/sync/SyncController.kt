// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.sync

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateUtils
import dev.yunluo.zheguang.core.ClipboardSync
import dev.yunluo.zheguang.core.SyncBundle
import dev.yunluo.zheguang.core.SyncClipboardEntry
import dev.yunluo.zheguang.core.SyncClipboardState
import dev.yunluo.zheguang.core.SyncClipboardTombstone
import dev.yunluo.zheguang.core.SyncCrypto
import dev.yunluo.zheguang.core.SyncKeys
import dev.yunluo.zheguang.core.SyncManifest
import dev.yunluo.zheguang.core.SyncShards
import dev.yunluo.zheguang.core.SyncSnapshot
import dev.yunluo.zheguang.core.TypingStats
import dev.yunluo.zheguang.core.TypingStatsRepository
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserWordEntry
import dev.yunluo.zheguang.settings.TypingStatsStore
import dev.yunluo.zheguang.settings.UserDictStore
import dev.yunluo.zheguang.settings.ZgSettings
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 同步当前状态。 */
internal sealed interface SyncState {
    data object Idle : SyncState
    data object Syncing : SyncState
    data class Success(val at: Long, val message: String) : SyncState
    data class Failed(val message: String) : SyncState
}

/** 一份可恢复的备份；[local] 与 [remote] 表示它在哪几处存在。 */
internal data class BackupInfo(
    val id: String,
    val name: String,
    val createdAt: Long,
    val bytes: Long,
    val local: Boolean,
    val remote: Boolean,
)

/** 新建备份的结果；远端失败时 [warning] 说明只落在本机。 */
internal data class BackupOutcome(
    val backup: BackupInfo,
    val warning: String? = null,
)

/** 备份列表；远端暂时连不上时仍返回本机列表。 */
internal data class BackupListResult(
    val backups: List<BackupInfo>,
    val warning: String? = null,
)

private data class WebDavConfig(
    val url: String,
    val user: String,
    val password: String,
    val path: String,
) {
    val usable: Boolean get() = url.isNotBlank() && user.isNotBlank() && password.isNotBlank()
}

private data class CloudConfig(
    val url: String,
    val user: String,
    val password: String,
    val salt: String,
) {
    val usable: Boolean get() = url.isNotBlank() && user.isNotBlank() && password.isNotBlank()
}

private data class CloudSession(
    val client: CloudClient,
    val token: String,
    val keys: SyncKeys,
)

private data class RemoteBackup(
    val id: String,
    val name: String,
    val createdAt: Long,
    val bytes: Long,
)

/**
 * 词库同步的总调度。
 *
 * 自动同步由 App 回到前台、输入法收键盘触发；手动备份、恢复、账号登录都从这里走。
 * 网络、打包、加解密全部在 IO 线程，进程级 scope 不随输入法服务销毁。
 */
internal object SyncController {

    private const val AUTO_MIN_INTERVAL_MS = 60_000L
    private const val AUTO_DEBOUNCE_MS = 1_500L
    private const val CLOUD_PASSWORD_MIN = 8

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val clipboardMutex = Mutex()
    private val autoLock = Any()
    private var autoJob: Job? = null

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state

    private val repoLock = Any()
    private var repoInstance: UserDictRepository? = null
    @Volatile
    private var keyCache: CachedKeys? = null
    private val sessionLock = Any()
    private var sessionCache: CachedSession? = null

    private data class CachedKeys(
        val user: String,
        val salt: String,
        val passwordHash: String,
        val keys: SyncKeys,
    )

    private data class CachedSession(
        val url: String,
        val user: String,
        val passwordHash: String,
        val token: String,
        val keys: SyncKeys,
    )

    /* ---------------- 触发 ---------------- */

    /** 清掉页面上一次同步的状态；切换同步方式时用。 */
    fun resetState() {
        _state.value = SyncState.Idle
    }

    /** App 回到前台。 */
    fun onAppOpened(context: Context) = requestAuto(context)

    /** 输入法收键盘。 */
    fun onImeClosed(context: Context) = requestAuto(context)

    private fun requestAuto(context: Context) {
        val app = context.applicationContext
        val mode = SyncMode.of(ZgSettings.syncMode(app))
        if (mode == SyncMode.OFF) return
        val ready = when (mode) {
            SyncMode.OFF -> false
            SyncMode.WEBDAV -> webDavConfig(app).let { it.usable && hasWebDavPermission(app, it) }
            SyncMode.CLOUD -> cloudConfig(app).usable
        }
        if (!ready) return
        synchronized(autoLock) {
            if (autoJob?.isActive == true) return
            autoJob = scope.launch {
                delay(AUTO_DEBOUNCE_MS)
                try {
                    syncInternal(app, manual = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 自动同步失败只在设置页显示，不打扰正在打的字
                    _state.value = SyncState.Failed(e.messageOrType())
                }
            }
        }
    }

    /* ---------------- 手动操作 ---------------- */

    /** 立即同步一次。 */
    suspend fun syncNow(context: Context): Result<String> = runCatching {
        syncInternal(context.applicationContext, manual = true)
    }

    /** 新建一份命名备份；本机一定有一份，配了同步时再传远端。 */
    suspend fun createBackup(context: Context, name: String): Result<BackupOutcome> = runCatching {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                guardOom("词库太大，这次备份没做成") {
                    val app = context.applicationContext
                    val repo = repository(app)
                    val statsRepo = TypingStatsStore.repository(app)
                    val snapshot = repo.syncSnapshot().copy(typingStats = statsRepo.readAll())
                    if (snapshot.isEmpty()) throw IOException("当前用户词库和输入统计都是空的，先打几个字再来备份")
                    val local = SyncBackupStore.save(app, name, snapshot, currentDeviceName(app))
                    var warning: String? = null
                    val mode = SyncMode.of(ZgSettings.syncMode(app))
                    val webdav = webDavConfig(app)
                    val cloud = cloudConfig(app)
                    if (mode == SyncMode.WEBDAV) {
                        if (!webdav.usable) {
                            warning = "WebDAV 还没配置好，这次只备份在本机"
                        } else {
                            warning = runCatching {
                                requireWebDavPermission(app, webdav)
                                uploadWebDavBackup(app, webdav, local.id, local.name, local.createdAt, snapshot)
                            }.exceptionOrNull()?.let { "本机已备份，WebDAV 上传失败：${it.messageOrType()}" }
                        }
                    } else if (mode == SyncMode.CLOUD) {
                        if (!cloud.usable) {
                            warning = "云端还没登录，这次只备份在本机"
                        } else {
                            warning = runCatching {
                                uploadCloudBackup(app, cloud, local.id, local.name, local.createdAt, snapshot)
                            }.exceptionOrNull()?.let { "本机已备份，云端上传失败：${it.messageOrType()}" }
                        }
                    }
                    val remote = mode != SyncMode.OFF && warning == null
                    BackupOutcome(
                        backup = BackupInfo(local.id, local.name, local.createdAt, local.bytes, local = true, remote = remote),
                        warning = warning,
                    )
                }
            }
        }
    }

    /** 列出本机与远端备份。远端连不上时只返回本机并带一句警告。 */
    suspend fun listBackups(context: Context): Result<BackupListResult> = runCatching {
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val local = SyncBackupStore.localBackups(app).associateBy { it.id }
            val remote = LinkedHashMap<String, RemoteBackup>()
            var warning: String? = null
            when (SyncMode.of(ZgSettings.syncMode(app))) {
                SyncMode.OFF -> Unit
                SyncMode.WEBDAV -> {
                    val config = webDavConfig(app)
                    if (config.usable) {
                        runCatching {
                            requireWebDavPermission(app, config)
                            remote += webDavBackups(config).associateBy { it.id }
                        }
                            .onFailure { warning = "WebDAV 列表读取失败：${it.messageOrType()}" }
                    }
                }
                SyncMode.CLOUD -> {
                    val config = cloudConfig(app)
                    if (config.usable) {
                        runCatching { remote += cloudBackups(app, config).associateBy { it.id } }
                            .onFailure { warning = "云端列表读取失败：${it.messageOrType()}" }
                    }
                }
            }
            val ids = LinkedHashSet<String>()
            ids.addAll(local.keys)
            ids.addAll(remote.keys)
            val backups = ids.mapNotNull { id ->
                val l = local[id]
                val r = remote[id]
                val template = l?.let { it } ?: r ?: return@mapNotNull null
                BackupInfo(
                    id = id,
                    name = l?.name ?: r?.name.orEmpty().ifBlank { id },
                    createdAt = l?.createdAt ?: r?.createdAt ?: 0L,
                    bytes = l?.bytes ?: r?.bytes ?: 0L,
                    local = l != null,
                    remote = r != null,
                )
            }.sortedByDescending { it.createdAt }
            BackupListResult(backups, warning)
        }
    }

    /** 从选中的备份恢复；恢复前会先在本机存一份当前状态。 */
    suspend fun restoreBackup(context: Context, info: BackupInfo): Result<String> = runCatching {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                guardOom("词库太大，这次恢复没做成") {
                    val app = context.applicationContext
                    val repo = repository(app)
                    val statsRepo = TypingStatsStore.repository(app)
                    val contents = readBackup(app, info)
                    val current = repo.syncSnapshot().copy(typingStats = statsRepo.readAll())
                    if (!current.isEmpty()) {
                        SyncBackupStore.save(app, "恢复前自动备份", current, currentDeviceName(app))
                    }
                    repo.restoreSyncSnapshot(contents.snapshot)
                    // 没带统计的旧备份只恢复词库，统计保持本机现状；否则基线和推上去的副本里统计都是空的，
                    // 别的设备下一轮会把自己的统计当成「被删了」清掉
                    val restored = if (contents.snapshot.typingStats.isNotEmpty()) {
                        statsRepo.replaceAll(contents.snapshot.typingStats)
                        contents.snapshot
                    } else {
                        contents.snapshot.copy(typingStats = current.typingStats)
                    }
                    SyncBackupStore.saveBase(app, restored, currentDeviceName(app))
                    val fromDevice = contents.meta.device.trim()
                    if (fromDevice.isNotEmpty()) {
                        ZgSettings.setSyncLastDevice(app, fromDevice)
                    }
                    // 恢复后把这一版推成自动同步副本；没配好或推失败就留标记，下次同步强制覆盖远端
                    ZgSettings.setSyncForcePush(app, true)
                    val mode = SyncMode.of(ZgSettings.syncMode(app))
                    if (mode != SyncMode.OFF && runCatching { pushAuto(app, restored) }.getOrDefault(false)) {
                        ZgSettings.setSyncForcePush(app, false)
                        val target = targetKey(mode, app)
                        if (target.isNotEmpty()) ZgSettings.setSyncBaseTarget(app, target)
                        ZgSettings.setSyncLastLocalHash(app, "")
                        ZgSettings.setSyncLastRemoteHash(app, "")
                    }
                    val name = contents.meta.name.ifBlank { info.name }
                    "已恢复「$name」"
                }
            }
        }
    }

    /** 删除本机与远端的那一份备份。 */
    suspend fun deleteBackup(context: Context, info: BackupInfo): Result<String> = runCatching {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val app = context.applicationContext
                if (info.local) SyncBackupStore.delete(app, info.id)
                if (info.remote) {
                    when (SyncMode.of(ZgSettings.syncMode(app))) {
                        SyncMode.WEBDAV -> {
                            val config = webDavConfig(app)
                            if (config.usable) {
                                requireWebDavPermission(app, config)
                                val client = WebDavClient(config.url, config.user, config.password, config.path)
                                client.ensureRoot()
                                client.delete("backups/${safeId(info.id)}.zgsync")
                                writeWebDavIndex(client, webDavBackups(config).filterNot { it.id == info.id })
                            }
                        }
                        SyncMode.CLOUD -> {
                            val config = cloudConfig(app)
                            if (config.usable) {
                                withCloudSession(app, config) { session ->
                                    session.client.delete(session.token, safeId(info.id))
                                }
                            }
                        }
                        SyncMode.OFF -> Unit
                    }
                }
                "已删除备份"
            }
        }
    }

    /* ---------------- WebDAV 与云端配置 ---------------- */

    /** 测 WebDAV 能不能登录并列出目录。 */
    suspend fun testWebDav(context: Context): Result<String> = runCatching {
        withContext(Dispatchers.IO) {
            val config = webDavConfig(context.applicationContext)
            if (!config.usable) throw IOException("先填服务器、用户名和密码")
            requireWebDavPermission(context.applicationContext, config)
            val client = WebDavClient(config.url, config.user, config.password, config.path)
            client.ensureRoot()
            val entries = client.list()
            "连接成功，目录里有 ${entries.size} 项"
        }
    }

    /** 注册云端账号；成功后保存账号与密码，供自动同步使用。 */
    suspend fun registerCloud(context: Context, username: String, password: String): Result<String> = runCatching {
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            validateAccount(username, password)
            val config = cloudConfig(app)
            if (config.url.isBlank()) throw IOException("请先填写云端服务器地址")
            requireCloudPermission(app, config.url)
            val client = CloudClient(config.url)
            val salt = SyncCrypto.newSalt()
            val keys = SyncCrypto.deriveKeys(password, salt)
            val token = client.register(username.trim(), base64(salt), keys.authKey)
            ZgSettings.setSyncCloudUser(app, username.trim())
            ZgSettings.setSyncCloudSalt(app, base64(salt))
            SyncSecrets.put(app, SyncSecrets.CLOUD_PASSWORD, password)
            val hash = passwordHash(password)
            keyCache = CachedKeys(username.trim(), base64(salt), hash, keys)
            synchronized(sessionLock) {
                sessionCache = CachedSession(config.url, username.trim(), hash, token, keys)
            }
            "注册成功，已登录 ${username.trim()}"
        }
    }

    /** 登录云端账号。新设备没有本地盐时先向服务器取。 */
    suspend fun loginCloud(context: Context, username: String, password: String): Result<String> = runCatching {
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            validateAccount(username, password)
            val config = cloudConfig(app)
            if (config.url.isBlank()) throw IOException("请先填写云端服务器地址")
            requireCloudPermission(app, config.url)
            val client = CloudClient(config.url)
            val name = username.trim()
            val storedSalt = config.salt.takeIf {
                it.isNotBlank() && ZgSettings.syncCloudUser(app).trim() == name
            }
            val saltText = storedSalt ?: client.prelogin(name)
                ?: throw IOException("这个账号还没注册过")
            val salt = runCatching { java.util.Base64.getDecoder().decode(saltText) }
                .getOrElse { throw IOException("账号派生盐损坏") }
            val keys = SyncCrypto.deriveKeys(password, salt)
            val token = client.login(name, keys.authKey)
            ZgSettings.setSyncCloudUser(app, name)
            ZgSettings.setSyncCloudSalt(app, saltText)
            SyncSecrets.put(app, SyncSecrets.CLOUD_PASSWORD, password)
            val hash = passwordHash(password)
            keyCache = CachedKeys(name, saltText, hash, keys)
            synchronized(sessionLock) {
                sessionCache = CachedSession(config.url, name, hash, token, keys)
            }
            "登录成功，账号 $name"
        }
    }

    /** 退出云端账号；已有的云端备份不删。 */
    fun logoutCloud(context: Context) {
        val app = context.applicationContext
        synchronized(autoLock) {
            autoJob?.cancel()
            autoJob = null
        }
        SyncSecrets.remove(app, SyncSecrets.CLOUD_PASSWORD)
        ZgSettings.setSyncCloudSalt(app, "")
        keyCache = null
        synchronized(sessionLock) { sessionCache = null }
        SyncBackupStore.clearBase(app)
        ZgSettings.setSyncForcePush(app, false)
        ZgSettings.setSyncBaseTarget(app, "")
        ZgSettings.setSyncLastDevice(app, "")
        ZgSettings.setSyncClipboardLastDevice(app, "")
        ZgSettings.setSyncClipboardLastAt(app, 0L)
    }

    /** 云端是否已经保存了可用的账号密码。 */
    fun cloudLoggedIn(context: Context): Boolean {
        val config = cloudConfig(context.applicationContext)
        return config.usable
    }

    /** 「其他」分组里同步入口的摘要。 */
    fun summary(context: Context): String {
        val app = context.applicationContext
        val mode = SyncMode.of(ZgSettings.syncMode(app))
        if (mode == SyncMode.OFF) return "WebDAV / 云端 / 本机多份备份"
        val last = ZgSettings.syncLastAt(app)
        val lastDevice = ZgSettings.syncLastDevice(app)
        val suffix = if (last > 0) {
            val timeStr = DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                .toString()
            if (lastDevice.isNotBlank()) "$timeStr · 来自 $lastDevice" else timeStr
        } else {
            "还没同步"
        }
        return "${mode.label} · $suffix"
    }

    /* ---------------- 核心同步 ---------------- */

    private fun targetKey(mode: SyncMode, context: Context): String = when (mode) {
        SyncMode.WEBDAV -> {
            val config = webDavConfig(context)
            "webdav|${config.url.trimEnd('/')}|${config.path.trim('/')}|${config.user}"
        }
        SyncMode.CLOUD -> {
            val config = cloudConfig(context)
            "cloud|${config.url.trimEnd('/')}|${config.user}"
        }
        SyncMode.OFF -> ""
    }

    private suspend fun syncInternal(context: Context, manual: Boolean): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val mode = SyncMode.of(ZgSettings.syncMode(app))
        if (mode == SyncMode.OFF) return@withContext "同步未开启"
        mutex.withLock {
            val target = targetKey(mode, app)
            if (target.isNotEmpty() && ZgSettings.syncBaseTarget(app) != target) {
                // 换 WebDAV 路径 / 换账号 / 换模式时旧基线不能再拿来合并新远端
                SyncBackupStore.clearBase(app)
                ZgSettings.setSyncBaseTarget(app, target)
                ZgSettings.setSyncLastLocalHash(app, "")
                ZgSettings.setSyncLastRemoteHash(app, "")
                ZgSettings.setSyncLastAt(app, 0L)
                ZgSettings.setSyncLastAttempt(app, 0L)
                ZgSettings.setSyncLastDevice(app, "")
                ZgSettings.setSyncClipboardLastDevice(app, "")
                ZgSettings.setSyncClipboardLastAt(app, 0L)
            }
            val now = System.currentTimeMillis()
            val lastAt = maxOf(ZgSettings.syncLastAt(app), ZgSettings.syncLastAttempt(app))
            if (!manual && now - lastAt < AUTO_MIN_INTERVAL_MS) {
                return@withLock "刚刚同步过"
            }
            ZgSettings.setSyncLastAttempt(app, now)
            _state.value = SyncState.Syncing
            val forcePush = ZgSettings.syncForcePush(app)
            try {
                val repo = repository(app)
                val statsRepo = TypingStatsStore.repository(app)
                runCatching { statsRepo.syncOwnDeviceName(deviceId(app), currentDeviceName(app)) }
                val localManifest = repo.syncManifest(autoMeta(app))
                    .copy(statsMonths = statsRepo.syncStatsManifest())
                val localHash = localManifest.fingerprint()
                val result = when (mode) {
                    SyncMode.WEBDAV -> syncWebDav(app, repo, statsRepo, localManifest, localHash, forcePush)
                    SyncMode.CLOUD -> syncCloud(app, repo, statsRepo, localManifest, localHash, forcePush)
                    SyncMode.OFF -> "同步未开启"
                }
                if (forcePush) ZgSettings.setSyncForcePush(app, false)
                ZgSettings.setSyncLastAt(app, System.currentTimeMillis())
                ZgSettings.setSyncLastResult(app, result)
                _state.value = SyncState.Success(System.currentTimeMillis(), result)
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = SyncState.Failed(e.messageOrType())
                throw e
            } catch (e: OutOfMemoryError) {
                // 词库特别大时合并可能吃满堆。这种时候宁可这一次不同步，也不能把输入法进程带走；
                // 抛出时中间结构已经解开，堆马上能收回来
                val message = "词库太大，这次同步没做成"
                _state.value = SyncState.Failed(message)
                throw IOException(message)
            }
        }
    }

    private inline fun <T> guardOom(message: String, block: () -> T): T = try {
        block()
    } catch (_: OutOfMemoryError) {
        throw IOException(message)
    }

    private fun syncWebDav(
        context: Context,
        repo: UserDictRepository,
        statsRepo: TypingStatsRepository,
        localManifest: SyncManifest,
        localHash: String,
        forcePush: Boolean,
    ): String {
        val config = webDavConfig(context)
        if (!config.usable) throw IOException("请先在同步设置里填好 WebDAV")
        requireWebDavPermission(context, config)
        val client = WebDavClient(config.url, config.user, config.password, config.path)
        client.ensureRoot()
        if (forcePush) {
            for (shardId in SyncShards.activeShardIds(localManifest)) {
                val payload = if (SyncShards.isStatsShardId(shardId)) {
                    val month = shardId.removePrefix(SyncShards.STATS_SHARD_PREFIX)
                    SyncShards.encodeStatsShard(statsRepo.readMonth(month))
                } else {
                    SyncShards.encodeCanonicalShard(repo.readSyncShard(shardId))
                }
                client.put(SyncShards.shardFileName(shardId), payload)
            }
            client.put(SyncEndpoints.AUTO_FILE, SyncShards.encodeManifest(localManifest))
            recordForcePush(context, repo, statsRepo, localManifest, localHash, localHash)
            return "已把恢复后的词库与统计推送到 WebDAV"
        }
        val baseManifest = SyncBackupStore.loadBaseManifest(context)
        val existingRemoteShardIds = runCatching {
            client.list("")
                .filter { !it.directory && it.name.endsWith(".${SyncShards.SHARD_EXTENSION}") }
                .mapTo(HashSet()) { it.name.removeSuffix(".${SyncShards.SHARD_EXTENSION}") }
        }.getOrNull()
        val remoteAuto = client.get(SyncEndpoints.AUTO_FILE)?.let { bytes ->
            runCatching { SyncShards.readAuto(bytes) }
                .getOrElse { throw IOException("WebDAV 上的自动同步包损坏") }
        }
        val plan = SyncShards.reconcile(
            baseManifest = baseManifest,
            localManifest = localManifest,
            remoteAuto = remoteAuto,
            meta = autoMeta(context),
            existingRemoteShardIds = existingRemoteShardIds,
            loadBaseShard = { shardId -> SyncBackupStore.loadBaseShard(context, shardId) },
            loadLocalShard = { shardId -> repo.readSyncShard(shardId) },
            fetchRemoteShard = { shardId ->
                client.get(SyncShards.shardFileName(shardId))?.let { raw ->
                    runCatching { SyncShards.decodeShard(raw) }
                        .getOrElse { throw IOException("WebDAV 上的词库分片损坏：$shardId") }
                }
            },
            loadBaseStatsShard = { shardId -> SyncBackupStore.loadBaseStatsShard(context, shardId) },
            loadLocalStatsShard = { month -> statsRepo.readMonth(month) },
            fetchRemoteStatsShard = { shardId ->
                client.get(SyncShards.shardFileName(shardId))?.let { raw ->
                    runCatching { SyncShards.decodeStatsShard(raw) }
                        .getOrElse { throw IOException("WebDAV 上的输入统计分片损坏：$shardId") }
                }
            },
        )
        return applyReconcilePlan(
            context = context,
            mode = SyncMode.WEBDAV,
            repo = repo,
            statsRepo = statsRepo,
            baseManifest = baseManifest,
            localManifest = localManifest,
            localHash = localHash,
            plan = plan,
            remoteDevice = remoteAuto?.manifest?.meta?.device.orEmpty().trim(),
            uploadChanges = {
                for ((shardId, entries) in plan.shardsToUpload) {
                    client.put(SyncShards.shardFileName(shardId), SyncShards.encodeCanonicalShard(entries))
                }
                for ((shardId, days) in plan.statsShardsToUpload) {
                    client.put(SyncShards.shardFileName(shardId), SyncShards.encodeStatsShard(days))
                }
                client.put(SyncEndpoints.AUTO_FILE, SyncShards.encodeManifest(plan.mergedManifest))
                for (shardId in plan.remoteShardsToDelete) {
                    runCatching { client.delete(SyncShards.shardFileName(shardId)) }
                }
                plan.mergedHash
            },
            remoteHashIfUnchanged = plan.mergedHash,
        )
    }

    private fun syncCloud(
        context: Context,
        repo: UserDictRepository,
        statsRepo: TypingStatsRepository,
        localManifest: SyncManifest,
        localHash: String,
        forcePush: Boolean,
    ): String {
        val config = cloudConfig(context)
        if (!config.usable) throw IOException("请先登录云端账号")
        if (forcePush) {
            val sha = withCloudSession(context, config) { session ->
                for (shardId in SyncShards.activeShardIds(localManifest)) {
                    if (SyncShards.isStatsShardId(shardId)) {
                        val month = shardId.removePrefix(SyncShards.STATS_SHARD_PREFIX)
                        uploadCloudStatsShard(session, shardId, statsRepo.readMonth(month))
                    } else {
                        uploadCloudShard(session, shardId, repo.readSyncShard(shardId))
                    }
                }
                uploadCloudManifest(session, localManifest)
            }
            recordForcePush(context, repo, statsRepo, localManifest, localHash, "$localHash|$sha")
            return "已把恢复后的词库与统计推送到云端"
        }
        val baseManifest = SyncBackupStore.loadBaseManifest(context)
        val metas = withCloudSession(context, config) { it.client.list(it.token) }
        val existingIds = metas.mapTo(HashSet()) { it.id }
        val auto = metas.firstOrNull { it.id == SyncEndpoints.AUTO_BACKUP_ID }
        val remoteAuto = when {
            auto == null -> null
            // 云端列表带了密文 sha256，与上次同步完的远端完全一致且分片都在时连清单都不用下载
            baseManifest != null &&
                auto.sha256.isNotEmpty() &&
                ZgSettings.syncLastRemoteHash(context) == "${baseManifest.fingerprint()}|${auto.sha256}" &&
                SyncShards.activeShardIds(baseManifest).all { it in existingIds } ->
                SyncShards.AutoReadResult.Sharded(baseManifest)
            else -> {
                val (bytes, keys) = withCloudSession(context, config) { session ->
                    session.client.download(session.token, auto.id) to session.keys
                }
                val plain = runCatching {
                    SyncCrypto.decryptData(keys.encryptionKey, bytes, "auto".toByteArray())
                }.getOrElse { throw IOException("云端自动同步包损坏或密码不对") }
                runCatching { SyncShards.readAuto(plain) }
                    .getOrElse { throw IOException("云端自动同步包损坏或密码不对") }
            }
        }
        val plan = SyncShards.reconcile(
            baseManifest = baseManifest,
            localManifest = localManifest,
            remoteAuto = remoteAuto,
            meta = autoMeta(context),
            existingRemoteShardIds = existingIds,
            loadBaseShard = { shardId -> SyncBackupStore.loadBaseShard(context, shardId) },
            loadLocalShard = { shardId -> repo.readSyncShard(shardId) },
            fetchRemoteShard = { shardId ->
                val result = withCloudSession(context, config) { session ->
                    session.client.downloadOrNull(session.token, shardId)?.let { it to session.keys }
                }
                result?.let { (encrypted, keys) ->
                    val plain = runCatching {
                        SyncCrypto.decryptData(keys.encryptionKey, encrypted, shardId.toByteArray())
                    }.getOrElse { throw IOException("云端词库分片解密失败：$shardId") }
                    runCatching { SyncShards.decodeShard(plain) }
                        .getOrElse { throw IOException("云端词库分片损坏：$shardId") }
                }
            },
            loadBaseStatsShard = { shardId -> SyncBackupStore.loadBaseStatsShard(context, shardId) },
            loadLocalStatsShard = { month -> statsRepo.readMonth(month) },
            fetchRemoteStatsShard = { shardId ->
                val result = withCloudSession(context, config) { session ->
                    session.client.downloadOrNull(session.token, shardId)?.let { it to session.keys }
                }
                result?.let { (encrypted, keys) ->
                    val plain = runCatching {
                        SyncCrypto.decryptData(keys.encryptionKey, encrypted, shardId.toByteArray())
                    }.getOrElse { throw IOException("云端输入统计分片解密失败：$shardId") }
                    runCatching { SyncShards.decodeStatsShard(plain) }
                        .getOrElse { throw IOException("云端输入统计分片损坏：$shardId") }
                }
            },
        )
        val unchangedRemoteHash = if (auto != null && auto.sha256.isNotEmpty()) {
            "${plan.mergedHash}|${auto.sha256}"
        } else {
            plan.mergedHash
        }
        return applyReconcilePlan(
            context = context,
            mode = SyncMode.CLOUD,
            repo = repo,
            statsRepo = statsRepo,
            baseManifest = baseManifest,
            localManifest = localManifest,
            localHash = localHash,
            plan = plan,
            remoteDevice = remoteAuto?.manifest?.meta?.device.orEmpty().trim(),
            uploadChanges = {
                withCloudSession(context, config) { session ->
                    for ((shardId, entries) in plan.shardsToUpload) {
                        uploadCloudShard(session, shardId, entries)
                    }
                    for ((shardId, days) in plan.statsShardsToUpload) {
                        uploadCloudStatsShard(session, shardId, days)
                    }
                    val sha = uploadCloudManifest(session, plan.mergedManifest)
                    for (shardId in plan.remoteShardsToDelete) {
                        runCatching { session.client.delete(session.token, shardId) }
                    }
                    "${plan.mergedHash}|$sha"
                }
            },
            remoteHashIfUnchanged = unchangedRemoteHash,
        )
    }

    private fun recordForcePush(
        context: Context,
        repo: UserDictRepository,
        statsRepo: TypingStatsRepository,
        manifest: SyncManifest,
        localHash: String,
        remoteHash: String,
    ) {
        SyncBackupStore.saveBaseFromRepo(context, repo, statsRepo, manifest)
        ZgSettings.setSyncLastLocalHash(context, localHash)
        ZgSettings.setSyncLastRemoteHash(context, remoteHash)
        ZgSettings.setSyncLastRemoteAt(context, System.currentTimeMillis())
        ZgSettings.setSyncLastDevice(context, currentDeviceName(context))
    }

    private fun applyReconcilePlan(
        context: Context,
        mode: SyncMode,
        repo: UserDictRepository,
        statsRepo: TypingStatsRepository,
        baseManifest: SyncManifest?,
        localManifest: SyncManifest,
        localHash: String,
        plan: SyncShards.ReconcilePlan,
        remoteDevice: String,
        uploadChanges: () -> String,
        remoteHashIfUnchanged: String,
    ): String {
        val expectedTarget = targetKey(mode, context)
        fun configChanged(): Boolean {
            val currentMode = SyncMode.of(ZgSettings.syncMode(context))
            if (currentMode != mode) return true
            if (targetKey(mode, context) != expectedTarget) return true
            if (ZgSettings.syncBaseTarget(context) != expectedTarget) return true
            if (mode == SyncMode.CLOUD && !cloudConfig(context).usable) return true
            return false
        }
        if (configChanged()) return "同步配置已变更"
        var uploaded = false
        val remoteHash = if (plan.needManifestUpload) {
            uploaded = true
            uploadChanges()
        } else {
            remoteHashIfUnchanged
        }
        if (configChanged()) return "同步配置已变更"
        if (plan.localDelta.hasChanges) {
            // 网络请求期间输入法可能又学了新词或记了新统计；本地变了就先不覆盖，下一次再合并。
            // 比对与落盘都在统计写锁里做，免得比完、写之前输入法又记了一笔、随后被整月覆盖掉
            val applied = statsRepo.locked {
                val freshHash = repo.syncManifest()
                    .copy(statsMonths = statsRepo.syncStatsManifest())
                    .fingerprint()
                if (freshHash != localHash) {
                    false
                } else {
                    repo.applySyncDelta(plan.localDelta)
                    for ((month, days) in plan.localDelta.updatedStatsMonths) {
                        statsRepo.applyMonth(month, days)
                    }
                    true
                }
            }
            if (!applied) {
                if (uploaded) {
                    // 远端已经是合并结果、本机却没落盘：基线既不能推进成合并结果（会把未落盘的远端词条当成
                    // 「本机删除」），也不能留旧的（远端已含本机这轮增量，下次会再加一遍）。改成这一轮读到的本机
                    SyncBackupStore.saveLocalAsBase(context, baseManifest, localManifest, plan)
                    ZgSettings.setSyncLastLocalHash(context, "")
                    ZgSettings.setSyncLastRemoteHash(context, "")
                }
                return "本机有新输入，稍后自动重试"
            }
            // 手机端暂未接入个人智能分片，合并清单里会透传保留远端哈希；这里记下不含智能分片的本地指纹。
            val savedLocalHash = plan.mergedManifest.copy(
                pairsZhHash = SyncShards.EMPTY_HASH,
                enLearnedHash = SyncShards.EMPTY_HASH,
                recentHash = SyncShards.EMPTY_HASH,
                blockedHash = SyncShards.EMPTY_HASH,
                quickPhrasesHash = SyncShards.EMPTY_HASH,
            ).fingerprint()
            ZgSettings.setSyncLastLocalHash(context, savedLocalHash)
        } else {
            ZgSettings.setSyncLastLocalHash(context, localHash)
        }
        SyncBackupStore.applyBaseDelta(context, plan)
        ZgSettings.setSyncLastRemoteHash(context, remoteHash)
        ZgSettings.setSyncLastRemoteAt(context, System.currentTimeMillis())
        val myDevice = currentDeviceName(context)
        val sourceDevice = when {
            plan.localDelta.hasChanges && remoteDevice.isNotBlank() -> remoteDevice
            !uploaded && remoteDevice.isNotBlank() -> remoteDevice
            else -> myDevice
        }
        ZgSettings.setSyncLastDevice(context, sourceDevice)
        return syncSummary(mode, uploaded, changedLocal = plan.localDelta.hasChanges, remoteDevice = remoteDevice)
    }

    private fun syncSummary(mode: SyncMode, uploaded: Boolean, changedLocal: Boolean, remoteDevice: String): String {
        val fromSuffix = if (remoteDevice.isNotBlank()) "（来自 $remoteDevice）" else ""
        return when (mode) {
            SyncMode.WEBDAV -> when {
                uploaded && changedLocal -> "已合并本机与 WebDAV 上的词库和统计$fromSuffix"
                uploaded -> "已上传到 WebDAV"
                changedLocal -> "已从 WebDAV 恢复到最新词库和统计$fromSuffix"
                else -> "已是最新$fromSuffix"
            }
            SyncMode.CLOUD -> when {
                uploaded && changedLocal -> "已合并本机与云端的词库和统计$fromSuffix"
                uploaded -> "已上传到云端"
                changedLocal -> "已从云端恢复到最新词库和统计$fromSuffix"
                else -> "已是最新$fromSuffix"
            }
            SyncMode.OFF -> "已是最新"
        }
    }

    private fun uploadCloudShard(session: CloudSession, shardId: String, entries: List<UserWordEntry>) {
        val bytes = SyncShards.encodeCanonicalShard(entries)
        uploadCloudEncryptedShard(session, shardId, bytes)
    }

    private fun uploadCloudStatsShard(session: CloudSession, shardId: String, days: List<TypingStats>) {
        val bytes = SyncShards.encodeStatsShard(days)
        uploadCloudEncryptedShard(session, shardId, bytes)
    }

    private fun uploadCloudEncryptedShard(session: CloudSession, shardId: String, bytes: ByteArray) {
        val encrypted = SyncCrypto.encryptData(session.keys.encryptionKey, bytes, shardId.toByteArray())
        val name = SyncCrypto.encryptText(session.keys.encryptionKey, "自动同步分片")
        session.client.upload(
            token = session.token,
            id = shardId,
            slot = SyncEndpoints.AUTO_BACKUP_ID,
            encryptedName = name,
            bytes = encrypted,
        )
    }

    private fun uploadCloudManifest(session: CloudSession, manifest: SyncManifest): String {
        val bytes = SyncShards.encodeManifest(manifest)
        val encrypted = SyncCrypto.encryptData(session.keys.encryptionKey, bytes, "auto".toByteArray())
        val name = SyncCrypto.encryptText(session.keys.encryptionKey, "自动同步")
        session.client.upload(
            token = session.token,
            id = SyncEndpoints.AUTO_BACKUP_ID,
            slot = SyncEndpoints.AUTO_BACKUP_ID,
            encryptedName = name,
            bytes = encrypted,
        )
        return SyncCrypto.sha256Hex(encrypted)
    }

    private fun pushSnapshotToCloud(context: Context, session: CloudSession, snapshot: SyncSnapshot) {
        val canonical = snapshot.canonical()
        val manifest = SyncShards.manifestOf(canonical, autoMeta(context))
        if (canonical.base.isNotEmpty()) {
            uploadCloudShard(session, SyncShards.BASE_SHARD_ID, canonical.base)
        }
        if (canonical.learned.isNotEmpty()) {
            uploadCloudShard(session, SyncShards.LEARNED_SHARD_ID, canonical.learned)
        }
        for (dict in canonical.dictionaries) {
            if (dict.entries.isNotEmpty()) {
                uploadCloudShard(session, SyncShards.dictShardId(dict.id), dict.entries)
            }
        }
        for ((month, days) in canonical.typingStats.groupBy { it.date.substring(0, 7) }) {
            if (days.isNotEmpty()) {
                uploadCloudStatsShard(session, SyncShards.statsShardId(month), days)
            }
        }
        uploadCloudManifest(session, manifest)
    }

    private fun pushSnapshotToWebDav(context: Context, client: WebDavClient, snapshot: SyncSnapshot) {
        val canonical = snapshot.canonical()
        val manifest = SyncShards.manifestOf(canonical, autoMeta(context))
        if (canonical.base.isNotEmpty()) {
            client.put(SyncShards.shardFileName(SyncShards.BASE_SHARD_ID), SyncShards.encodeCanonicalShard(canonical.base))
        }
        if (canonical.learned.isNotEmpty()) {
            client.put(SyncShards.shardFileName(SyncShards.LEARNED_SHARD_ID), SyncShards.encodeCanonicalShard(canonical.learned))
        }
        for (dict in canonical.dictionaries) {
            if (dict.entries.isNotEmpty()) {
                client.put(
                    SyncShards.shardFileName(SyncShards.dictShardId(dict.id)),
                    SyncShards.encodeCanonicalShard(dict.entries),
                )
            }
        }
        for ((month, days) in canonical.typingStats.groupBy { it.date.substring(0, 7) }) {
            if (days.isNotEmpty()) {
                client.put(
                    SyncShards.shardFileName(SyncShards.statsShardId(month)),
                    SyncShards.encodeStatsShard(days),
                )
            }
        }
        client.put(SyncEndpoints.AUTO_FILE, SyncShards.encodeManifest(manifest))
    }

    /** 恢复后把当前快照推成远端自动同步副本；没配置好或失败留给下次自动同步重试。 */
    private fun pushAuto(context: Context, snapshot: SyncSnapshot): Boolean {
        return when (SyncMode.of(ZgSettings.syncMode(context))) {
            SyncMode.WEBDAV -> {
                val config = webDavConfig(context)
                if (!config.usable) return false
                requireWebDavPermission(context, config)
                val client = WebDavClient(config.url, config.user, config.password, config.path)
                client.ensureRoot()
                pushSnapshotToWebDav(context, client, snapshot)
                true
            }
            SyncMode.CLOUD -> {
                val config = cloudConfig(context)
                if (!config.usable) return false
                withCloudSession(context, config) { session ->
                    pushSnapshotToCloud(context, session, snapshot)
                }
                true
            }
            SyncMode.OFF -> false
        }
    }

    /* ---------------- 备份读写 ---------------- */

    private fun readBackup(context: Context, info: BackupInfo): SyncBundle.Contents {
        if (info.local) {
            SyncBackupStore.read(context, safeId(info.id))?.let { return it }
        }
        val mode = SyncMode.of(ZgSettings.syncMode(context))
        return when (mode) {
            SyncMode.WEBDAV -> {
                val config = webDavConfig(context)
                if (!config.usable) throw IOException("备份只在本机，且本机文件不见了")
                requireWebDavPermission(context, config)
                val client = WebDavClient(config.url, config.user, config.password, config.path)
                client.ensureRoot()
                val bytes = client.get("backups/${safeId(info.id)}.zgsync")
                    ?: throw IOException("WebDAV 上找不到这份备份")
                SyncBundle.read(ByteArrayInputStream(bytes))
            }
            SyncMode.CLOUD -> {
                val config = cloudConfig(context)
                if (!config.usable) throw IOException("备份只在本机，且本机文件不见了")
                val id = safeId(info.id)
                val (bytes, keys) = withCloudSession(context, config) { session ->
                    session.client.download(session.token, id) to session.keys
                }
                val plain = runCatching {
                    SyncCrypto.decryptData(keys.encryptionKey, bytes, id.toByteArray())
                }.getOrElse {
                    SyncCrypto.decryptData(keys.encryptionKey, bytes, "auto".toByteArray())
                }
                SyncBundle.read(ByteArrayInputStream(plain))
            }
            SyncMode.OFF -> throw IOException("本机找不到这份备份")
        }
    }

    private fun uploadWebDavBackup(
        context: Context,
        config: WebDavConfig,
        id: String,
        name: String,
        createdAt: Long,
        snapshot: SyncSnapshot,
    ) {
        val client = WebDavClient(config.url, config.user, config.password, config.path)
        client.ensureRoot()
        client.ensureDirectory("backups")
        val bytes = SyncBundle.toBytes(
            snapshot,
            SyncBundle.Meta(createdAt = createdAt, device = currentDeviceName(context), name = name),
        )
        val path = "backups/${safeId(id)}.zgsync"
        client.put(path, bytes)
        val index = webDavBackups(config).filterNot { it.id == id } +
            RemoteBackup(id, name, createdAt, bytes.size.toLong())
        writeWebDavIndex(client, index)
    }

    private fun uploadCloudBackup(
        context: Context,
        config: CloudConfig,
        id: String,
        name: String,
        createdAt: Long,
        snapshot: SyncSnapshot,
    ) {
        val bytes = SyncBundle.toBytes(
            snapshot,
            SyncBundle.Meta(createdAt = createdAt, device = currentDeviceName(context), name = name),
        )
        withCloudSession(context, config) { session ->
            val encrypted = SyncCrypto.encryptData(session.keys.encryptionKey, bytes, id.toByteArray())
            val encryptedName = SyncCrypto.encryptText(session.keys.encryptionKey, name)
            session.client.upload(session.token, safeId(id), "manual", encryptedName, encrypted)
        }
    }

    private fun webDavBackups(config: WebDavConfig): List<RemoteBackup> {
        val client = WebDavClient(config.url, config.user, config.password, config.path)
        client.ensureRoot()
        val index = client.get(SyncEndpoints.WEBDAV_INDEX)
        if (index != null) {
            return index.toString(Charsets.UTF_8).lineSequence().mapNotNull { line ->
                val fields = line.split('\t')
                if (fields.size < 4) return@mapNotNull null
                val id = safeIdOrNull(fields[0]) ?: return@mapNotNull null
                RemoteBackup(
                    id = id,
                    name = fields[3].ifBlank { id },
                    createdAt = fields[1].toLongOrNull() ?: 0L,
                    bytes = fields[2].toLongOrNull() ?: 0L,
                )
            }.toList()
        }
        return runCatching {
            client.list("backups").filter { !it.directory && it.name.endsWith(".zgsync") }.map {
                val id = it.name.removeSuffix(".zgsync")
                if (safeIdOrNull(id) == null) return@map null
                RemoteBackup(id, id, it.lastModifiedMs, it.bytes)
            }.filterNotNull()
        }.getOrDefault(emptyList())
    }

    private fun writeWebDavIndex(client: WebDavClient, entries: List<RemoteBackup>) {
        val text = buildString {
            for (entry in entries.sortedByDescending { it.createdAt }) {
                append(entry.id).append('\t')
                append(entry.createdAt).append('\t')
                append(entry.bytes).append('\t')
                append(entry.name.replace('\t', ' ').replace('\n', ' ')).append('\n')
            }
        }
        client.put(SyncEndpoints.WEBDAV_INDEX, text.toByteArray(Charsets.UTF_8))
    }

    private fun cloudBackups(context: Context, config: CloudConfig): List<RemoteBackup> =
        withCloudSession(context, config) { session ->
            session.client.list(session.token).mapNotNull { meta ->
                if (meta.slot != "manual" || meta.id.startsWith("auto-")) return@mapNotNull null
                val id = safeIdOrNull(meta.id) ?: return@mapNotNull null
                val name = runCatching {
                    SyncCrypto.decryptText(session.keys.encryptionKey, meta.name)
                }.getOrDefault(meta.name.ifBlank { id })
                RemoteBackup(id, name, meta.createdAt, meta.size)
            }
        }

    /* ---------------- 剪贴板同步 ---------------- */

    /** 当前是否开启且配置好了剪贴板同步。 */
    fun isClipboardSyncEnabled(context: Context): Boolean {
        val app = context.applicationContext
        if (!ZgSettings.syncClipboardEnabled(app)) return false
        return when (SyncMode.of(ZgSettings.syncMode(app))) {
            SyncMode.OFF -> false
            SyncMode.WEBDAV -> webDavConfig(app).usable
            SyncMode.CLOUD -> cloudConfig(app).usable
        }
    }

    /** 当前剪贴板同步适用的实时方式。 */
    fun clipboardLiveMode(context: Context): ClipboardLiveMode {
        val app = context.applicationContext
        if (!ZgSettings.syncClipboardEnabled(app)) return ClipboardLiveMode.NONE
        return when (SyncMode.of(ZgSettings.syncMode(app))) {
            SyncMode.OFF -> ClipboardLiveMode.NONE
            SyncMode.CLOUD -> if (cloudConfig(app).usable) ClipboardLiveMode.CLOUD_LONG_POLL else ClipboardLiveMode.NONE
            SyncMode.WEBDAV -> {
                val config = webDavConfig(app)
                if (!config.usable || !hasWebDavPermission(app, config)) {
                    ClipboardLiveMode.NONE
                } else if (WebDavClient.isLocalAddress(config.url)) {
                    ClipboardLiveMode.WEBDAV_LOCAL
                } else {
                    ClipboardLiveMode.WEBDAV_REMOTE
                }
            }
        }
    }

    /** 长轮询等待云端剪贴板变化；超时无变化返回 notModified=true（零正文流量）。 */
    suspend fun waitClipboard(
        context: Context,
        knownEtag: String?,
        timeoutSeconds: Int = 30,
    ): ClipboardPullResult? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!ZgSettings.syncClipboardEnabled(app)) return@withContext null
        if (SyncMode.of(ZgSettings.syncMode(app)) != SyncMode.CLOUD) return@withContext null
        val config = cloudConfig(app)
        if (!config.usable) return@withContext null
        val target = targetKey(SyncMode.CLOUD, app)
        // 不占 clipboardMutex，避免 30s 等待期间把本机上传卡住
        var activeSession = cloudSession(app, config, forceRelogin = false)
        val download = try {
            activeSession.client.waitClipboard(activeSession.token, knownEtag, timeoutSeconds)
        } catch (error: CloudHttpException) {
            if (error.code != 401) throw error
            synchronized(sessionLock) { sessionCache = null }
            activeSession = cloudSession(app, config, forceRelogin = true)
            activeSession.client.waitClipboard(activeSession.token, knownEtag, timeoutSeconds)
        }
        decodeCloudDownload(activeSession.keys, target, knownEtag, download)
    }

    /** 当前剪贴板同步目标标识，切换账号/服务器/方式时用于失效旧 ETag。 */
    fun clipboardTargetKey(context: Context): String {
        val app = context.applicationContext
        return targetKey(SyncMode.of(ZgSettings.syncMode(app)), app)
    }

    /** 对外暴露稳定的本机同步设备号。 */
    fun currentDeviceId(context: Context): String = deviceId(context.applicationContext)

    /** 对外暴露本机当前生效的设备名称（用户自定义名优先，回落系统型号名）。 */
    fun currentDeviceName(context: Context): String = ZgSettings.deviceName(context.applicationContext)

    /**
     * 拉取远端剪贴板状态；若远端未变化则 [ClipboardPullResult.notModified] 为 true。
     *
     * 没开启、未配置或无局域网权限时返回 null，不弹错误打扰输入。
     */
    suspend fun pullClipboard(context: Context, knownEtag: String?): ClipboardPullResult? =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            if (!ZgSettings.syncClipboardEnabled(app)) return@withContext null
            val mode = SyncMode.of(ZgSettings.syncMode(app))
            if (mode == SyncMode.OFF) return@withContext null
            val target = targetKey(mode, app)
            clipboardMutex.withLock {
                when (mode) {
                    SyncMode.OFF -> null
                    SyncMode.WEBDAV -> pullWebDavClipboard(app, target, knownEtag)
                    SyncMode.CLOUD -> pullCloudClipboard(app, target, knownEtag)
                }
            }
        }

    /**
     * 直接把本机最新 1 条（含删除墓碑）整理后覆盖上传到远端，不再先拉一次远端。
     */
    suspend fun pushClipboard(
        context: Context,
        localEntries: List<SyncClipboardEntry>,
        localDeleted: List<SyncClipboardTombstone>,
        cachedRemote: SyncClipboardState? = null,
    ): ClipboardPushResult? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!ZgSettings.syncClipboardEnabled(app)) return@withContext null
        val mode = SyncMode.of(ZgSettings.syncMode(app))
        if (mode == SyncMode.OFF) return@withContext null
        val target = targetKey(mode, app)
        clipboardMutex.withLock {
            when (mode) {
                SyncMode.OFF -> null
                SyncMode.WEBDAV -> pushWebDavClipboard(app, target, localEntries, localDeleted, cachedRemote)
                SyncMode.CLOUD -> pushCloudClipboard(app, target, localEntries, localDeleted, cachedRemote)
            }
        }
    }

    private fun pullWebDavClipboard(context: Context, target: String, knownEtag: String?): ClipboardPullResult? {
        val config = webDavConfig(context)
        if (!config.usable || !hasWebDavPermission(context, config)) return null
        val client = WebDavClient(config.url, config.user, config.password, config.path)
        return when (val got = client.getIfChanged(ClipboardSync.FILE_NAME, knownEtag)) {
            DavConditionalGet.NotModified ->
                ClipboardPullResult(remote = null, etag = knownEtag, notModified = true, targetKey = target)
            DavConditionalGet.NotFound ->
                ClipboardPullResult(remote = SyncClipboardState(), etag = null, notModified = false, targetKey = target)
            is DavConditionalGet.Hit -> {
                val tag = got.etag.ifBlank { "sha256:${SyncCrypto.sha256Hex(got.bytes)}" }
                if (tag == knownEtag) {
                    return ClipboardPullResult(remote = null, etag = tag, notModified = true, targetKey = target)
                }
                val state = ClipboardSync.decode(got.bytes)
                ClipboardPullResult(remote = state, etag = tag, notModified = false, targetKey = target)
            }
        }
    }

    private fun pushWebDavClipboard(
        context: Context,
        target: String,
        localEntries: List<SyncClipboardEntry>,
        localDeleted: List<SyncClipboardTombstone>,
        cachedRemote: SyncClipboardState?,
    ): ClipboardPushResult? {
        val config = webDavConfig(context)
        if (!config.usable || !hasWebDavPermission(context, config)) return null
        val client = WebDavClient(config.url, config.user, config.password, config.path)
        client.ensureRoot()
        val state = ClipboardSync.merge(localEntries, localDeleted, remote = cachedRemote)
        val encoded = ClipboardSync.encode(state)
        val putEtag = client.put(ClipboardSync.FILE_NAME, encoded)
        return ClipboardPushResult(state = state, etag = putEtag.ifBlank { null }, targetKey = target)
    }

    private fun pullCloudClipboard(context: Context, target: String, knownEtag: String?): ClipboardPullResult? {
        val config = cloudConfig(context)
        if (!config.usable) return null
        return withCloudSession(context, config) { session ->
            val download = session.client.downloadIfChanged(session.token, ClipboardSync.CLOUD_ID, knownEtag)
            decodeCloudDownload(session.keys, target, knownEtag, download)
        }
    }

    private fun decodeCloudDownload(
        keys: SyncKeys,
        target: String,
        knownEtag: String?,
        download: CloudConditionalDownload,
    ): ClipboardPullResult = when (download) {
        CloudConditionalDownload.NotModified ->
            ClipboardPullResult(remote = null, etag = knownEtag, notModified = true, targetKey = target)
        CloudConditionalDownload.NotFound ->
            ClipboardPullResult(remote = SyncClipboardState(), etag = null, notModified = false, targetKey = target)
        is CloudConditionalDownload.Hit -> {
            val plain = SyncCrypto.decryptData(
                keys.encryptionKey,
                download.bytes,
                ClipboardSync.CLOUD_ID.toByteArray(),
            )
            val state = ClipboardSync.decode(plain)
            ClipboardPullResult(
                remote = state,
                etag = download.sha256.ifBlank { SyncCrypto.sha256Hex(download.bytes) },
                notModified = false,
                targetKey = target,
            )
        }
    }

    private fun pushCloudClipboard(
        context: Context,
        target: String,
        localEntries: List<SyncClipboardEntry>,
        localDeleted: List<SyncClipboardTombstone>,
        cachedRemote: SyncClipboardState?,
    ): ClipboardPushResult? {
        val config = cloudConfig(context)
        if (!config.usable) return null
        return withCloudSession(context, config) { session ->
            val state = ClipboardSync.merge(localEntries, localDeleted, remote = cachedRemote)
            val encoded = ClipboardSync.encode(state)
            val encrypted = SyncCrypto.encryptData(
                session.keys.encryptionKey,
                encoded,
                ClipboardSync.CLOUD_ID.toByteArray(),
            )
            val encryptedName = SyncCrypto.encryptText(session.keys.encryptionKey, "剪贴板同步")
            session.client.upload(
                token = session.token,
                id = ClipboardSync.CLOUD_ID,
                slot = ClipboardSync.CLOUD_SLOT,
                encryptedName = encryptedName,
                bytes = encrypted,
            )
            ClipboardPushResult(
                state = state,
                etag = SyncCrypto.sha256Hex(encrypted),
                targetKey = target,
            )
        }
    }

    /* ---------------- 配置与钥匙 ---------------- */

    private fun hasLocalNetworkPermission(context: Context, url: String): Boolean {
        if (Build.VERSION.SDK_INT < 36 || !WebDavClient.isLocalAddress(url)) return true
        return context.checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun hasWebDavPermission(context: Context, config: WebDavConfig): Boolean =
        hasLocalNetworkPermission(context, config.url)

    /** Android 16 起局域网地址需要本地网络权限，没授权时给一句能看懂的提示。 */
    private fun requireWebDavPermission(context: Context, config: WebDavConfig) {
        if (!hasWebDavPermission(context, config)) {
            throw IOException("请先在同步设置里授予「本地网络」权限")
        }
    }

    private fun requireCloudPermission(context: Context, url: String) {
        if (!hasLocalNetworkPermission(context, url)) {
            throw IOException("请先在同步设置里授予「本地网络」权限")
        }
    }

    private fun webDavConfig(context: Context): WebDavConfig = WebDavConfig(
        url = ZgSettings.syncWebDavUrl(context).trim(),
        user = ZgSettings.syncWebDavUser(context).trim(),
        password = SyncSecrets.get(context, SyncSecrets.WEBDAV_PASSWORD).orEmpty(),
        path = ZgSettings.syncWebDavPath(context).trim(),
    )

    private fun cloudConfig(context: Context): CloudConfig = CloudConfig(
        url = ZgSettings.syncCloudUrl(context).trim().ifEmpty { SyncEndpoints.CLOUD_BASE },
        user = ZgSettings.syncCloudUser(context).trim(),
        password = SyncSecrets.get(context, SyncSecrets.CLOUD_PASSWORD).orEmpty(),
        salt = ZgSettings.syncCloudSalt(context).trim(),
    )

    private fun cloudSession(context: Context, config: CloudConfig, forceRelogin: Boolean = false): CloudSession {
        if (!config.usable) throw IOException("请先配置服务器地址并登录云端账号")
        requireCloudPermission(context, config.url)
        val client = CloudClient(config.url)
        val saltText = config.salt.ifBlank {
            client.prelogin(config.user) ?: throw IOException("这个账号还没注册过")
        }
        val salt = runCatching { java.util.Base64.getDecoder().decode(saltText) }
            .getOrElse { throw IOException("账号派生盐损坏") }
        val hash = passwordHash(config.password)
        val cached = keyCache
        val keys = if (cached != null && cached.user == config.user && cached.salt == saltText && cached.passwordHash == hash) {
            cached.keys
        } else {
            SyncCrypto.deriveKeys(config.password, salt).also {
                keyCache = CachedKeys(config.user, saltText, hash, it)
            }
        }
        if (ZgSettings.syncCloudSalt(context) != saltText) ZgSettings.setSyncCloudSalt(context, saltText)
        val token = if (!forceRelogin) {
            synchronized(sessionLock) {
                sessionCache?.takeIf {
                    it.url == config.url && it.user == config.user && it.passwordHash == hash
                }?.token
            }
        } else {
            null
        } ?: client.login(config.user, keys.authKey).also { freshToken ->
            synchronized(sessionLock) {
                sessionCache = CachedSession(config.url, config.user, hash, freshToken, keys)
            }
        }
        return CloudSession(client, token, keys)
    }

    private inline fun <T> withCloudSession(
        context: Context,
        config: CloudConfig,
        block: (CloudSession) -> T,
    ): T {
        val first = cloudSession(context, config, forceRelogin = false)
        return try {
            block(first)
        } catch (error: CloudHttpException) {
            if (error.code != 401) throw error
            synchronized(sessionLock) { sessionCache = null }
            val fresh = cloudSession(context, config, forceRelogin = true)
            block(fresh)
        }
    }

    private fun passwordHash(password: String): String =
        SyncCrypto.sha256Hex(password.toByteArray(Charsets.UTF_8))

    private fun validateAccount(username: String, password: String) {
        if (username.trim().isEmpty()) throw IOException("账号不能为空")
        if (username.trim().length > 64) throw IOException("账号太长")
        if (password.length < CLOUD_PASSWORD_MIN) throw IOException("密码至少 $CLOUD_PASSWORD_MIN 位")
    }

    private fun repository(context: Context): UserDictRepository = synchronized(repoLock) {
        repoInstance ?: UserDictStore.repository(context).also { repoInstance = it }
    }

    private fun deviceId(context: Context): String = ZgSettings.deviceId(context)

    private fun autoMeta(context: Context): SyncBundle.Meta =
        SyncBundle.Meta(device = currentDeviceName(context), name = "自动同步")

    private fun safeId(id: String): String =
        safeIdOrNull(id) ?: throw IOException("备份 id 不合法")

    private fun safeIdOrNull(id: String): String? =
        id.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) }

    private fun base64(bytes: ByteArray): String =
        java.util.Base64.getEncoder().encodeToString(bytes)

    private fun Throwable.messageOrType(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
}
