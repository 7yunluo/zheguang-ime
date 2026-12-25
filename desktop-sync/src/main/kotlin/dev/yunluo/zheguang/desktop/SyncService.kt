// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.SyncBundle
import dev.yunluo.zheguang.core.SyncCrypto
import dev.yunluo.zheguang.core.SyncKeys
import dev.yunluo.zheguang.core.SyncManifest
import dev.yunluo.zheguang.core.SyncShards
import dev.yunluo.zheguang.core.SyncSnapshot
import dev.yunluo.zheguang.core.TypingStats
import dev.yunluo.zheguang.core.TypingStatsRepository
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserWordEntry
import java.io.IOException
import java.nio.file.Files
import java.util.Base64

/**
 * 用户词库与输入统计的分片级增量三路合并同步。
 *
 * 手动词、学习词、导入的用户词库与按月输入统计各自分片；未变化的分片不拉取、不合并、不上传、不写盘。
 */
internal class SyncService(
    private val config: SyncConfig,
    private val repo: UserDictRepository,
    private val statsRepo: TypingStatsRepository,
    private val state: SyncStateStore,
    private val out: (String) -> Unit,
    private val deploy: Boolean = true,
) {

    private val autoFile = "auto.zgsync"
    private val autoAad = "auto".toByteArray(Charsets.UTF_8)
    private var cachedKeys: CachedKeys? = null

    private data class CachedKeys(
        val target: String,
        val salt: String,
        val passwordHash: String,
        val keys: SyncKeys,
    )

    /** 跑一轮同步，返回退出码。 */
    fun run(): Int {
        if (config.mode == SyncMode.NONE) {
            out("同步模式是 none，先在 ${Paths.syncConfigFile()} 里配好 webdav 或 cloud")
            return 1
        }
        val target = config.targetKey()
        if (state.baseTarget != target) {
            clearBase()
            state.reset(target)
            out("远端换成 $target，旧基线已清空")
        }
        out("同步前先收 rime 自己学的词")
        val imported = RimeBridge.importFromRime(repo, out)

        runCatching { statsRepo.syncOwnDeviceName(Paths.persistentDeviceId(), Workspace.deviceName()) }

        val intelRepo = PersonalIntelRepository(Paths.userDictRoot(), Paths.dataDir(), Paths.configDir())
        val localManifest = intelRepo.withManifestHashes(
            repo.syncManifest(meta()).copy(statsMonths = statsRepo.syncStatsManifest()),
        )
        val baseManifest = loadBaseManifest()
        var nextRemoteHash = ""
        val plan = when (config.mode) {
            SyncMode.WEBDAV -> syncWebDav(intelRepo, baseManifest, localManifest)
            SyncMode.CLOUD -> {
                val (cloudPlan, remoteHash) = syncCloud(intelRepo, baseManifest, localManifest)
                nextRemoteHash = remoteHash
                cloudPlan
            }
            SyncMode.NONE -> return 1
        }

        val uploaded = plan.needManifestUpload
        val restoredWords = plan.localDelta.newBase != null ||
            plan.localDelta.newLearned != null ||
            plan.localDelta.dictionariesChanged
        val restored = plan.localDelta.hasChanges
        if (restoredWords) {
            repo.applySyncDelta(plan.localDelta)
        }
        for ((month, days) in plan.localDelta.updatedStatsMonths) {
            statsRepo.applyMonth(month, days)
        }
        val quickPhrasesChanged = intelRepo.applySyncDelta(plan.localDelta)
        applyBaseDelta(plan)

        val summary = when {
            uploaded && restored -> "已合并本机与远端的词库和统计"
            uploaded -> "已把变更分片推送到远端"
            restored -> "已从远端拉取变更分片"
            else -> "已是最新"
        }
        state.record(target, System.currentTimeMillis(), summary, nextRemoteHash)
        out("分片：下载 ${plan.downloadedShards} 份、上传 ${plan.uploadedShards} 份、未变跳过 ${plan.skippedShards} 份")
        out(summary)

        if (imported > 0 || restoredWords || quickPhrasesChanged || !rimeTablesExist()) {
            out("同步后重写 rime 表")
            RimeBridge.export(repo, out)
            if (deploy) {
                RimeBridge.deploy(config.cliPath, out)
            } else {
                out("词表已写好，部署交给输入法自己")
            }
        } else {
            out("本机词库没有变化，跳过重写 rime 表")
        }
        return 0
    }

    private fun rimeTablesExist(): Boolean =
        Files.isRegularFile(Paths.userDir().resolve(RimeBridge.PHRASE_FILE)) &&
            Files.isRegularFile(Paths.userDir().resolve(RimeBridge.USER_WORDS_FILE))

    /* ---------------- 远端分片对账 ---------------- */

    private fun syncWebDav(
        intelRepo: PersonalIntelRepository,
        baseManifest: SyncManifest?,
        localManifest: SyncManifest,
    ): SyncShards.ReconcilePlan {
        val client = webDav()
        client.ensureRoot()
        val listing = client.list("")
        out("WebDAV 目录 ${config.webdavPath.trim('/')} 可访问，列到 ${listing.size} 项")
        val existingShards = listing
            .filter { !it.directory && it.name.endsWith(".${SyncShards.SHARD_EXTENSION}") }
            .mapTo(HashSet()) { it.name.removeSuffix(".${SyncShards.SHARD_EXTENSION}") }
        val remoteAuto = client.get(autoFile)?.let { bytes ->
            runCatching { SyncShards.readAuto(bytes) }
                .getOrElse { throw IOException("WebDAV 上的自动同步包损坏") }
        }
        val plan = SyncShards.reconcile(
            baseManifest = baseManifest,
            localManifest = localManifest,
            remoteAuto = remoteAuto,
            meta = meta(),
            existingRemoteShardIds = existingShards,
            loadBaseShard = ::loadBaseShard,
            loadLocalShard = repo::readSyncShard,
            fetchRemoteShard = { shardId ->
                client.get(SyncShards.shardFileName(shardId))?.let { raw ->
                    runCatching { SyncShards.decodeShard(raw) }
                        .getOrElse { throw IOException("WebDAV 上的词库分片损坏：$shardId") }
                }
            },
            loadBaseStatsShard = ::loadBaseStatsShard,
            loadLocalStatsShard = statsRepo::readMonth,
            fetchRemoteStatsShard = { shardId ->
                client.get(SyncShards.shardFileName(shardId))?.let { raw ->
                    runCatching { SyncShards.decodeStatsShard(raw) }
                        .getOrElse { throw IOException("WebDAV 上的输入统计分片损坏：$shardId") }
                }
            },
            loadBaseIntelShard = ::loadBaseIntelShard,
            loadLocalIntelShard = intelRepo::readSyncShardText,
            fetchRemoteIntelShard = { shardId ->
                client.get(SyncShards.shardFileName(shardId))?.let { raw ->
                    runCatching { SyncShards.decodeIntelShard(shardId, raw) }
                        .getOrElse { throw IOException("WebDAV 上的个人智能分片损坏：$shardId") }
                }
            },
        )
        if (plan.needManifestUpload) {
            for ((shardId, entries) in plan.shardsToUpload) {
                client.put(SyncShards.shardFileName(shardId), SyncShards.encodeCanonicalShard(entries))
            }
            for ((shardId, days) in plan.statsShardsToUpload) {
                client.put(SyncShards.shardFileName(shardId), SyncShards.encodeStatsShard(days))
            }
            for ((shardId, text) in plan.intelShardsToUpload) {
                client.put(SyncShards.shardFileName(shardId), SyncShards.encodeIntelShard(text))
            }
            client.put(autoFile, SyncShards.encodeManifest(plan.mergedManifest))
            for (shardId in plan.remoteShardsToDelete) {
                runCatching { client.delete(SyncShards.shardFileName(shardId)) }
            }
        }
        return plan
    }

    private fun syncCloud(
        intelRepo: PersonalIntelRepository,
        baseManifest: SyncManifest?,
        localManifest: SyncManifest,
    ): Pair<SyncShards.ReconcilePlan, String> {
        val metas = withCloudSession { it.client.list(it.token) }
        val existingIds = metas.mapTo(HashSet()) { it.id }
        val auto = metas.firstOrNull { it.id == AUTO_ID }
        val remoteAuto = when {
            auto == null -> null
            baseManifest != null &&
                auto.sha256.isNotEmpty() &&
                state.lastRemoteHash == "${baseManifest.fingerprint()}|${auto.sha256}" &&
                SyncShards.activeShardIds(baseManifest).all { it in existingIds } ->
                SyncShards.AutoReadResult.Sharded(baseManifest)
            else -> {
                val (encrypted, keys) = withCloudSession { it.client.download(it.token, auto.id) to it.keys }
                val plain = runCatching {
                    SyncCrypto.decryptData(keys.encryptionKey, encrypted, autoAad)
                }.getOrElse { throw IOException("云端自动同步包损坏或密码不对") }
                runCatching { SyncShards.readAuto(plain) }
                    .getOrElse { throw IOException("云端自动同步包损坏或密码不对") }
            }
        }
        val plan = SyncShards.reconcile(
            baseManifest = baseManifest,
            localManifest = localManifest,
            remoteAuto = remoteAuto,
            meta = meta(),
            existingRemoteShardIds = existingIds,
            loadBaseShard = ::loadBaseShard,
            loadLocalShard = repo::readSyncShard,
            fetchRemoteShard = { shardId ->
                val result = withCloudSession { s ->
                    s.client.downloadOrNull(s.token, shardId)?.let { it to s.keys }
                }
                result?.let { (encrypted, keys) ->
                    val plain = runCatching {
                        SyncCrypto.decryptData(
                            keys.encryptionKey,
                            encrypted,
                            shardId.toByteArray(Charsets.UTF_8),
                        )
                    }.getOrElse { throw IOException("云端词库分片解密失败：$shardId") }
                    runCatching { SyncShards.decodeShard(plain) }
                        .getOrElse { throw IOException("云端词库分片损坏：$shardId") }
                }
            },
            loadBaseStatsShard = ::loadBaseStatsShard,
            loadLocalStatsShard = statsRepo::readMonth,
            fetchRemoteStatsShard = { shardId ->
                val result = withCloudSession { s ->
                    s.client.downloadOrNull(s.token, shardId)?.let { it to s.keys }
                }
                result?.let { (encrypted, keys) ->
                    val plain = runCatching {
                        SyncCrypto.decryptData(
                            keys.encryptionKey,
                            encrypted,
                            shardId.toByteArray(Charsets.UTF_8),
                        )
                    }.getOrElse { throw IOException("云端输入统计分片解密失败：$shardId") }
                    runCatching { SyncShards.decodeStatsShard(plain) }
                        .getOrElse { throw IOException("云端输入统计分片损坏：$shardId") }
                }
            },
            loadBaseIntelShard = ::loadBaseIntelShard,
            loadLocalIntelShard = intelRepo::readSyncShardText,
            fetchRemoteIntelShard = { shardId ->
                val result = withCloudSession { s ->
                    s.client.downloadOrNull(s.token, shardId)?.let { it to s.keys }
                }
                result?.let { (encrypted, keys) ->
                    val plain = runCatching {
                        SyncCrypto.decryptData(
                            keys.encryptionKey,
                            encrypted,
                            shardId.toByteArray(Charsets.UTF_8),
                        )
                    }.getOrElse { throw IOException("云端个人智能分片解密失败：$shardId") }
                    runCatching { SyncShards.decodeIntelShard(shardId, plain) }
                        .getOrElse { throw IOException("云端个人智能分片损坏：$shardId") }
                }
            },
        )
        var remoteHash = if (auto != null && auto.sha256.isNotEmpty()) {
            "${plan.mergedHash}|${auto.sha256}"
        } else {
            plan.mergedHash
        }
        if (plan.needManifestUpload) {
            val uploadedSha = withCloudSession { session ->
                val shardName = SyncCrypto.encryptText(session.keys.encryptionKey, "桌面端自动同步分片")
                for ((shardId, entries) in plan.shardsToUpload) {
                    val bytes = SyncShards.encodeCanonicalShard(entries)
                    val encrypted = SyncCrypto.encryptData(
                        session.keys.encryptionKey,
                        bytes,
                        shardId.toByteArray(Charsets.UTF_8),
                    )
                    session.client.upload(session.token, shardId, AUTO_ID, shardName, encrypted)
                }
                for ((shardId, days) in plan.statsShardsToUpload) {
                    val bytes = SyncShards.encodeStatsShard(days)
                    val encrypted = SyncCrypto.encryptData(
                        session.keys.encryptionKey,
                        bytes,
                        shardId.toByteArray(Charsets.UTF_8),
                    )
                    session.client.upload(session.token, shardId, AUTO_ID, shardName, encrypted)
                }
                for ((shardId, text) in plan.intelShardsToUpload) {
                    val bytes = SyncShards.encodeIntelShard(text)
                    val encrypted = SyncCrypto.encryptData(
                        session.keys.encryptionKey,
                        bytes,
                        shardId.toByteArray(Charsets.UTF_8),
                    )
                    session.client.upload(session.token, shardId, AUTO_ID, shardName, encrypted)
                }
                val manifestBytes = SyncShards.encodeManifest(plan.mergedManifest)
                val encryptedManifest = SyncCrypto.encryptData(session.keys.encryptionKey, manifestBytes, autoAad)
                val name = SyncCrypto.encryptText(session.keys.encryptionKey, "桌面端自动同步")
                session.client.upload(session.token, AUTO_ID, AUTO_ID, name, encryptedManifest)
                for (shardId in plan.remoteShardsToDelete) {
                    runCatching { session.client.delete(session.token, shardId) }
                }
                SyncCrypto.sha256Hex(encryptedManifest)
            }
            remoteHash = "${plan.mergedHash}|$uploadedSha"
        }
        return plan to remoteHash
    }

    private fun webDav(): WebDavClient = WebDavClient(
        baseUrl = config.webdavUrl,
        username = config.webdavUser,
        password = config.password,
        rootPath = config.webdavPath,
        timeoutSeconds = config.timeoutSeconds,
    )

    private inline fun <T> withCloudSession(block: (CloudSession) -> T): T {
        val first = cloudSession(forceRelogin = false)
        return try {
            block(first)
        } catch (e: CloudHttpException) {
            if (e.code != 401) throw e
            val fresh = cloudSession(forceRelogin = true)
            block(fresh)
        }
    }

    /** 登录云端并复用 token 与派生盐；账号不存在时先注册。 */
    private fun cloudSession(forceRelogin: Boolean = false): CloudSession {
        val user = config.cloudUser.trim()
        if (user.isEmpty()) throw IOException("sync.conf 里没填 cloud_user")
        val password = config.password
        if (password.isEmpty()) {
            throw IOException("sync.conf 里没填 cloud_password（也可以设环境变量 ZHEGUANG_SYNC_PASSWORD）")
        }
        val client = CloudClient(config.cloudUrl, config.timeoutSeconds)
        val target = config.targetKey()
        val sessionFile = Paths.cloudSessionFile()
        val saved = if (Files.isRegularFile(sessionFile)) {
            runCatching {
                HashMap<String, String>().apply {
                    Files.readAllLines(sessionFile, Charsets.UTF_8).forEach { line ->
                        val eq = line.indexOf('=')
                        if (eq > 0) put(line.take(eq).trim(), line.substring(eq + 1))
                    }
                }
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        val cachedTarget = saved["target"].orEmpty()
        var saltText = if (cachedTarget == target) saved["salt"].orEmpty() else ""
        var token = if (!forceRelogin && cachedTarget == target) saved["token"].orEmpty() else ""
        var registered = false
        if (saltText.isBlank()) {
            saltText = client.prelogin(user).orEmpty()
            if (saltText.isBlank()) {
                val fresh = SyncCrypto.newSalt()
                val keys = SyncCrypto.deriveKeys(password, fresh)
                val freshToken = client.register(
                    username = user,
                    kdfSalt = Base64.getEncoder().encodeToString(fresh),
                    authKey = keys.authKey,
                )
                saltText = Base64.getEncoder().encodeToString(fresh)
                token = freshToken
                registered = true
                out("云端账号 $user 不存在，已注册")
            }
        }
        val saltBytes = Base64.getDecoder().decode(saltText)
        val passHash = SyncCrypto.sha256Hex(password.toByteArray(Charsets.UTF_8))
        val cached = cachedKeys
        val keys = if (cached != null && cached.target == target && cached.salt == saltText && cached.passwordHash == passHash) {
            cached.keys
        } else {
            SyncCrypto.deriveKeys(password, saltBytes).also {
                cachedKeys = CachedKeys(target, saltText, passHash, it)
            }
        }
        if (token.isBlank()) {
            token = client.login(user, keys.authKey)
        }
        if (registered || forceRelogin || saved["target"] != target || saved["salt"] != saltText || saved["token"] != token) {
            val content = buildString {
                appendLine("target=$target")
                appendLine("salt=$saltText")
                appendLine("token=$token")
            }
            Paths.writeText(sessionFile, content, "rw-------")
        }
        return CloudSession(client, token, keys)
    }

    private fun meta(): SyncBundle.Meta =
        SyncBundle.Meta(device = Workspace.deviceName(), name = "桌面端自动同步")

    /* ---------------- 基线 ---------------- */

    private fun loadBaseManifest(): SyncManifest? {
        val file = Paths.baseBundle()
        if (!Files.isRegularFile(file)) return null
        val auto = runCatching { SyncShards.readAuto(Files.readAllBytes(file)) }
            .getOrElse {
                out("基线文件读不出来，按没有基线处理")
                return null
            }
        return when (auto) {
            is SyncShards.AutoReadResult.Sharded -> auto.manifest
            is SyncShards.AutoReadResult.LegacyFull -> {
                saveLegacyBaseAsShards(auto.contents.snapshot, auto.manifest)
                auto.manifest
            }
        }
    }

    private fun loadBaseShard(shardId: String): List<UserWordEntry>? {
        val file = Paths.shardFile(shardId)
        if (!Files.isRegularFile(file)) return null
        return runCatching { SyncShards.decodeShard(Files.readAllBytes(file)) }.getOrNull()
    }

    private fun loadBaseStatsShard(shardId: String): List<TypingStats>? {
        val file = Paths.shardFile(shardId)
        if (!Files.isRegularFile(file)) return null
        return runCatching { SyncShards.decodeStatsShard(Files.readAllBytes(file)) }.getOrNull()
    }

    private fun loadBaseIntelShard(shardId: String): String? {
        val file = Paths.shardFile(shardId)
        if (!Files.isRegularFile(file)) return null
        return runCatching { SyncShards.decodeIntelShard(shardId, Files.readAllBytes(file)) }.getOrNull()
    }

    private fun applyBaseDelta(plan: SyncShards.ReconcilePlan) {
        Paths.ensureDir(Paths.syncDir())
        Paths.ensureDir(Paths.shardsDir())
        for (shardId in plan.baseShardsToDelete) {
            Files.deleteIfExists(Paths.shardFile(shardId))
        }
        for ((shardId, entries) in plan.baseShardsToSave) {
            Files.write(Paths.shardFile(shardId), SyncShards.encodeCanonicalShard(entries))
        }
        for ((shardId, days) in plan.baseStatsShardsToSave) {
            Files.write(Paths.shardFile(shardId), SyncShards.encodeStatsShard(days))
        }
        for ((shardId, text) in plan.baseIntelShardsToSave) {
            Files.write(Paths.shardFile(shardId), SyncShards.encodeIntelShard(text))
        }
        if (plan.needBaseManifestSave || !Files.isRegularFile(Paths.baseBundle())) {
            Files.write(Paths.baseBundle(), SyncShards.encodeManifest(plan.mergedManifest))
        }
    }

    private fun saveLegacyBaseAsShards(snapshot: SyncSnapshot, manifest: SyncManifest) {
        clearBase()
        Paths.ensureDir(Paths.syncDir())
        Paths.ensureDir(Paths.shardsDir())
        val canonical = snapshot.canonical()
        if (canonical.base.isNotEmpty()) {
            Files.write(Paths.shardFile(SyncShards.BASE_SHARD_ID), SyncShards.encodeCanonicalShard(canonical.base))
        }
        if (canonical.learned.isNotEmpty()) {
            Files.write(Paths.shardFile(SyncShards.LEARNED_SHARD_ID), SyncShards.encodeCanonicalShard(canonical.learned))
        }
        for (dict in canonical.dictionaries) {
            if (dict.entries.isNotEmpty()) {
                Files.write(
                    Paths.shardFile(SyncShards.dictShardId(dict.id)),
                    SyncShards.encodeCanonicalShard(dict.entries),
                )
            }
        }
        for ((month, days) in canonical.typingStats.groupBy { it.date.substring(0, 7) }) {
            if (days.isNotEmpty()) {
                Files.write(
                    Paths.shardFile(SyncShards.statsShardId(month)),
                    SyncShards.encodeStatsShard(days),
                )
            }
        }
        Files.write(Paths.baseBundle(), SyncShards.encodeManifest(manifest))
    }

    private fun clearBase() {
        Files.deleteIfExists(Paths.baseBundle())
        val shards = Paths.shardsDir().toFile()
        if (shards.exists()) shards.deleteRecursively()
    }

    /** 一次登录会话。 */
    private class CloudSession(
        val client: CloudClient,
        val token: String,
        val keys: SyncKeys,
    )

    private companion object {
        /** 自动同步固定用这个备份 id。 */
        const val AUTO_ID = "auto"
    }
}
