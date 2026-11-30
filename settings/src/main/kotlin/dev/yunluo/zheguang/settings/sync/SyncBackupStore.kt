// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.sync

import android.content.Context
import dev.yunluo.zheguang.core.SyncBundle
import dev.yunluo.zheguang.core.SyncManifest
import dev.yunluo.zheguang.core.SyncShards
import dev.yunluo.zheguang.core.SyncSnapshot
import dev.yunluo.zheguang.core.TypingStats
import dev.yunluo.zheguang.core.TypingStatsRepository
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserWordEntry
import java.io.File
import kotlin.random.Random

/** 本机的一份命名备份。 */
internal data class LocalBackup(
    val id: String,
    val name: String,
    val createdAt: Long,
    val bytes: Long,
)

/**
 * 本机备份与三路合并基线的存放。
 *
 * 备份与基线都在应用私有目录，云端/WebDAV 上另存一份密文或明文包；
 * 手动备份即使没开同步也照样落在本机。
 */
internal object SyncBackupStore {

    private const val DIR = "sync"
    private const val BACKUPS = "backups"
    private const val SHARDS = "shards"
    private const val INDEX = "backups.tsv"
    private const val BASE = "base.zgsync"
    private const val MAX_NAME = 60

    fun localBackups(context: Context): List<LocalBackup> {
        val dir = backupsDir(context)
        val byId = LinkedHashMap<String, LocalBackup>()
        val index = indexFile(context)
        if (index.isFile) {
            index.readLines().forEach { line ->
                val fields = line.split('\t')
                if (fields.size < 4) return@forEach
                val id = fields[0]
                val file = File(dir, "$id.zgsync")
                if (!file.isFile) return@forEach
                byId[id] = LocalBackup(
                    id = id,
                    name = fields[3].ifBlank { "未命名备份" },
                    createdAt = fields[1].toLongOrNull() ?: file.lastModified(),
                    bytes = fields[2].toLongOrNull() ?: file.length(),
                )
            }
        }
        // 索引丢了也能从文件里把备份找回来
        dir.listFiles()?.filter { it.isFile && it.name.endsWith(".zgsync") }?.forEach { file ->
            val id = file.name.removeSuffix(".zgsync")
            if (byId.containsKey(id)) return@forEach
            val meta = runCatching {
                file.inputStream().use { SyncBundle.read(it).meta }
            }.getOrNull()
            byId[id] = LocalBackup(
                id = id,
                name = meta?.name?.ifBlank { null } ?: id,
                createdAt = meta?.createdAt ?: file.lastModified(),
                bytes = file.length(),
            )
        }
        return byId.values.sortedByDescending { it.createdAt }
    }

    fun save(context: Context, name: String, snapshot: SyncSnapshot, device: String): LocalBackup {
        val dir = backupsDir(context).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val id = "b$now-${Random.nextInt(0, 1_000_000).toString(36)}"
        val cleanName = cleanName(name)
        val bytes = SyncBundle.toBytes(
            snapshot,
            SyncBundle.Meta(createdAt = now, device = device, name = cleanName),
        )
        write(File(dir, "$id.zgsync"), bytes)
        val entry = LocalBackup(id, cleanName, now, bytes.size.toLong())
        val entries = localBackups(context).filterNot { it.id == id } + entry
        writeIndex(context, entries)
        return entry
    }

    fun read(context: Context, id: String): SyncBundle.Contents? {
        val file = file(context, id)
        if (!file.isFile) return null
        return file.inputStream().use { SyncBundle.read(it) }
    }

    fun delete(context: Context, id: String) {
        file(context, id).delete()
        writeIndex(context, localBackups(context).filterNot { it.id == id })
    }

    fun file(context: Context, id: String): File = File(backupsDir(context), "$id.zgsync")

    fun hasBase(context: Context): Boolean = baseFile(context).isFile

    /** 读取本地三路合并基线清单；若磁盘上仍是旧版 v1 整包基线，读取时自动拆成 v2 分片。 */
    fun loadBaseManifest(context: Context): SyncManifest? {
        val file = baseFile(context)
        if (!file.isFile) return null
        val auto = runCatching { file.inputStream().use(SyncShards::readAuto) }.getOrNull()
            ?: return null
        return when (auto) {
            is SyncShards.AutoReadResult.Sharded -> auto.manifest
            is SyncShards.AutoReadResult.LegacyFull -> {
                saveBase(context, auto.contents.snapshot, auto.manifest.meta.device)
                auto.manifest
            }
        }
    }

    /** 按需读取单个基线分片（只有双端同时改了同一个分片时才会调）。 */
    fun loadBaseShard(context: Context, shardId: String): List<UserWordEntry>? {
        val file = shardFile(context, shardId)
        if (!file.isFile) return null
        return runCatching { SyncShards.decodeShard(file.readBytes()) }.getOrNull()
    }

    /** 按需读取单个月份的输入统计基线分片。 */
    fun loadBaseStatsShard(context: Context, shardId: String): List<TypingStats>? {
        val file = shardFile(context, shardId)
        if (!file.isFile) return null
        return runCatching { SyncShards.decodeStatsShard(file.readBytes()) }.getOrNull()
    }

    /** 按增量计划更新基线：未变的分片文件原样不动。 */
    fun applyBaseDelta(context: Context, plan: SyncShards.ReconcilePlan) {
        val dir = shardsDir(context).apply { mkdirs() }
        for (shardId in plan.baseShardsToDelete) {
            File(dir, SyncShards.shardFileName(shardId)).delete()
        }
        for ((shardId, entries) in plan.baseShardsToSave) {
            write(File(dir, SyncShards.shardFileName(shardId)), SyncShards.encodeCanonicalShard(entries))
        }
        for ((shardId, days) in plan.baseStatsShardsToSave) {
            write(File(dir, SyncShards.shardFileName(shardId)), SyncShards.encodeStatsShard(days))
        }
        if (plan.needBaseManifestSave || !hasBase(context)) {
            write(baseFile(context), SyncShards.encodeManifest(plan.mergedManifest))
        }
    }

    /** 用完整快照覆盖基线（恢复命名备份或迁移旧版基线时用）。 */
    fun saveBase(context: Context, snapshot: SyncSnapshot, device: String) {
        val canonical = snapshot.canonical()
        val meta = SyncBundle.Meta(device = device, name = "自动同步基线")
        val manifest = SyncShards.manifestOf(canonical, meta)
        val dir = shardsDir(context)
        dir.deleteRecursively()
        dir.mkdirs()
        if (canonical.base.isNotEmpty()) {
            write(shardFile(context, SyncShards.BASE_SHARD_ID), SyncShards.encodeCanonicalShard(canonical.base))
        }
        if (canonical.learned.isNotEmpty()) {
            write(shardFile(context, SyncShards.LEARNED_SHARD_ID), SyncShards.encodeCanonicalShard(canonical.learned))
        }
        for (dict in canonical.dictionaries) {
            if (dict.entries.isNotEmpty()) {
                write(
                    shardFile(context, SyncShards.dictShardId(dict.id)),
                    SyncShards.encodeCanonicalShard(dict.entries),
                )
            }
        }
        for ((month, days) in canonical.typingStats.groupBy { it.date.substring(0, 7) }) {
            if (days.isNotEmpty()) {
                write(
                    shardFile(context, SyncShards.statsShardId(month)),
                    SyncShards.encodeStatsShard(days),
                )
            }
        }
        write(baseFile(context), SyncShards.encodeManifest(manifest))
    }

    /** 强制推送后按仓库里的当前分片保存基线。 */
    fun saveBaseFromRepo(
        context: Context,
        repo: UserDictRepository,
        statsRepo: TypingStatsRepository,
        manifest: SyncManifest,
    ) {
        val dir = shardsDir(context)
        dir.deleteRecursively()
        dir.mkdirs()
        for (shardId in SyncShards.activeShardIds(manifest)) {
            if (SyncShards.isStatsShardId(shardId)) {
                val month = shardId.removePrefix(SyncShards.STATS_SHARD_PREFIX)
                val days = statsRepo.readMonth(month)
                if (days.isNotEmpty()) {
                    write(shardFile(context, shardId), SyncShards.encodeStatsShard(days))
                }
            } else {
                val entries = repo.readSyncShard(shardId)
                if (entries.isNotEmpty()) {
                    write(shardFile(context, shardId), SyncShards.encodeCanonicalShard(entries))
                }
            }
        }
        write(baseFile(context), SyncShards.encodeManifest(manifest))
    }

    /**
     * 合并结果已经传上远端、本机却因为又有新输入没能落盘时，把基线改成「这一轮读到的本机」。
     *
     * 远端此刻 = 合并结果（含本机这一轮的全部增量），本机 = 这一轮读到的 + 之后新打的。
     * 以这一轮读到的本机做基线，下一轮的「远端 − 基线」正好是别的设备的增量、「本机 − 基线」正好是新打的字，
     * 不多不少；留着旧基线则会把本机这轮的增量再加一遍（统计翻倍、词频虚涨）。
     * 本机哈希与旧基线相同的分片原样保留旧基线文件；哪个分片缺原文就整个清掉基线，下一轮按不知道基线合并。
     */
    fun saveLocalAsBase(
        context: Context,
        oldBase: SyncManifest?,
        localManifest: SyncManifest,
        plan: SyncShards.ReconcilePlan,
    ) {
        val active = SyncShards.activeShardIds(localManifest)
        val oldHashes = oldBase?.let(::shardHashes).orEmpty()
        val localHashes = shardHashes(localManifest)
        val toWrite = LinkedHashMap<String, ByteArray>()
        for (shardId in active) {
            if (oldHashes[shardId] == localHashes[shardId] && shardFile(context, shardId).isFile) continue
            val bytes = if (SyncShards.isStatsShardId(shardId)) {
                plan.localStatsShardsRead[shardId]?.let(SyncShards::encodeStatsShard)
            } else {
                plan.localShardsRead[shardId]?.let(SyncShards::encodeCanonicalShard)
            }
            if (bytes == null) {
                clearBase(context)
                return
            }
            toWrite[shardId] = bytes
        }
        val dir = shardsDir(context)
        dir.mkdirs()
        for (file in dir.listFiles().orEmpty()) {
            val id = file.name.removeSuffix(".${SyncShards.SHARD_EXTENSION}")
            if (id !in active) file.delete()
        }
        for ((shardId, bytes) in toWrite) {
            write(shardFile(context, shardId), bytes)
        }
        write(baseFile(context), SyncShards.encodeManifest(localManifest))
    }

    private fun shardHashes(manifest: SyncManifest): Map<String, String> = buildMap {
        put(SyncShards.BASE_SHARD_ID, manifest.baseHash)
        put(SyncShards.LEARNED_SHARD_ID, manifest.learnedHash)
        for (dict in manifest.dictionaries) put(SyncShards.dictShardId(dict.id), dict.entriesHash)
        for (stat in manifest.statsMonths) put(SyncShards.statsShardId(stat.month), stat.hash)
    }

    /** 清掉合并基线，换账号或退出登录时用。 */
    fun clearBase(context: Context) {
        baseFile(context).delete()
        shardsDir(context).deleteRecursively()
    }

    private fun baseFile(context: Context): File = File(File(context.filesDir, DIR), BASE)

    private fun shardsDir(context: Context): File = File(File(context.filesDir, DIR), SHARDS)

    private fun shardFile(context: Context, shardId: String): File =
        File(shardsDir(context), SyncShards.shardFileName(shardId))

    private fun backupsDir(context: Context): File = File(File(context.filesDir, DIR), BACKUPS)

    private fun indexFile(context: Context): File = File(File(context.filesDir, DIR), INDEX)

    private fun writeIndex(context: Context, entries: List<LocalBackup>) {
        val text = buildString {
            for (entry in entries.sortedByDescending { it.createdAt }) {
                append(entry.id).append('\t')
                append(entry.createdAt).append('\t')
                append(entry.bytes).append('\t')
                append(entry.name).append('\n')
            }
        }
        write(indexFile(context), text.toByteArray(Charsets.UTF_8))
    }

    private fun cleanName(name: String): String =
        name.trim().replace('\t', ' ').replace('\n', ' ').ifBlank { "词库备份" }.take(MAX_NAME)

    private fun write(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }
}
