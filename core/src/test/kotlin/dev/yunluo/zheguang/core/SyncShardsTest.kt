package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class SyncShardsTest {

    private fun entry(word: String, pinyin: String, count: Int = 1) = UserWordEntry(word, pinyin, count)

    private fun sampleSnapshot() = SyncSnapshot(
        base = listOf(entry("晢珖", "zhe guang", 2), entry("输入法", "shu ru fa", 1)),
        learned = listOf(entry("键盘", "jian pan", 3)),
        dictionaries = listOf(
            SyncDictionary(
                id = "user-sogou",
                title = "我的搜狗词库",
                summary = "导入",
                license = "本地",
                enabled = true,
                entries = listOf(entry("词一", "ci yi", 5), entry("词二", "ci er", 6)),
            ),
        ),
    ).canonical()

    @Test
    fun `单个分片与清单编解码一致且兼容旧版v1整包`() {
        val snapshot = sampleSnapshot()
        val shardBytes = SyncShards.encodeShard(snapshot.base)
        assertEquals(snapshot.base, SyncShards.decodeShard(shardBytes))

        val manifest = SyncShards.manifestOf(snapshot, SyncBundle.Meta(createdAt = 456L, device = "dev", name = "自动同步"))
        val encodedManifest = SyncShards.encodeManifest(manifest)
        val parsed = SyncShards.readAuto(encodedManifest)
        assertIs<SyncShards.AutoReadResult.Sharded>(parsed)
        assertEquals(manifest, parsed.manifest)

        // 旧版 v1 完整包也能被 readAuto 无缝识别并生成分片清单
        val legacyBytes = SyncBundle.toBytes(snapshot, SyncBundle.Meta(createdAt = 456L, device = "dev", name = "自动同步"))
        val legacyParsed = SyncShards.readAuto(legacyBytes)
        assertIs<SyncShards.AutoReadResult.LegacyFull>(legacyParsed)
        assertEquals(manifest.fingerprint(), legacyParsed.manifest.fingerprint())
        assertEquals(snapshot, legacyParsed.contents.snapshot)
    }

    @Test
    fun `两端都未变化时不读任何分片也不上传不写盘`() {
        val snapshot = sampleSnapshot()
        val manifest = SyncShards.manifestOf(snapshot)
        val plan = SyncShards.reconcile(
            baseManifest = manifest,
            localManifest = manifest,
            remoteAuto = SyncShards.AutoReadResult.Sharded(manifest),
            loadBaseShard = { fail("未变化时不该读基线分片：$it") },
            loadLocalShard = { fail("未变化时不该读本地分片：$it") },
            fetchRemoteShard = { fail("未变化时不该下载远端分片：$it") },
        )
        assertFalse(plan.needManifestUpload)
        assertFalse(plan.localDelta.hasChanges)
        assertFalse(plan.needBaseManifestSave)
        assertTrue(plan.shardsToUpload.isEmpty())
        assertEquals(0, plan.downloadedShards)
        assertEquals(0, plan.uploadedShards)
        assertEquals(3, plan.skippedShards)
    }

    @Test
    fun `仅本机学习词变化时只读并上传学习词分片，不碰手动词和导入词库`() {
        val baseSnapshot = sampleSnapshot()
        val localLearned = listOf(entry("键盘", "jian pan", 5), entry("新增词", "xin zeng ci", 1))
        val localSnapshot = baseSnapshot.copy(learned = localLearned).canonical()
        val baseManifest = SyncShards.manifestOf(baseSnapshot)
        val localManifest = SyncShards.manifestOf(localSnapshot)

        val loadedLocalShards = ArrayList<String>()
        val plan = SyncShards.reconcile(
            baseManifest = baseManifest,
            localManifest = localManifest,
            remoteAuto = SyncShards.AutoReadResult.Sharded(baseManifest),
            loadBaseShard = { fail("单侧改动不用读基线分片：$it") },
            loadLocalShard = { shardId ->
                loadedLocalShards.add(shardId)
                when (shardId) {
                    SyncShards.LEARNED_SHARD_ID -> localSnapshot.learned
                    else -> fail("不该读未变化的本地分片：$shardId")
                }
            },
            fetchRemoteShard = { fail("远端未改动不用下载分片：$it") },
        )

        assertEquals(listOf(SyncShards.LEARNED_SHARD_ID), loadedLocalShards)
        assertEquals(setOf(SyncShards.LEARNED_SHARD_ID), plan.shardsToUpload.keys)
        assertEquals(localSnapshot.learned, plan.shardsToUpload[SyncShards.LEARNED_SHARD_ID])
        assertTrue(plan.needManifestUpload)
        // 本机已经是最新的，不需要重写本机任何文件
        assertFalse(plan.localDelta.hasChanges)
        assertEquals(setOf(SyncShards.LEARNED_SHARD_ID), plan.baseShardsToSave.keys)
        assertEquals(0, plan.downloadedShards)
        assertEquals(1, plan.uploadedShards)
        assertEquals(2, plan.skippedShards)
    }

    @Test
    fun `仅远端学习词变化时只下载学习词分片并只更新本机学习词`() {
        val baseSnapshot = sampleSnapshot()
        val remoteLearned = listOf(entry("键盘", "jian pan", 4), entry("远端词", "yuan duan ci", 2))
        val remoteSnapshot = baseSnapshot.copy(learned = remoteLearned).canonical()
        val baseManifest = SyncShards.manifestOf(baseSnapshot)
        val remoteManifest = SyncShards.manifestOf(remoteSnapshot)

        val fetchedShards = ArrayList<String>()
        val plan = SyncShards.reconcile(
            baseManifest = baseManifest,
            localManifest = baseManifest,
            remoteAuto = SyncShards.AutoReadResult.Sharded(remoteManifest),
            loadBaseShard = { fail("单侧改动不用读基线分片：$it") },
            loadLocalShard = { fail("本机未改动不用读本地分片：$it") },
            fetchRemoteShard = { shardId ->
                fetchedShards.add(shardId)
                when (shardId) {
                    SyncShards.LEARNED_SHARD_ID -> remoteSnapshot.learned
                    else -> fail("不该下载未变化的远端分片：$shardId")
                }
            },
        )

        assertEquals(listOf(SyncShards.LEARNED_SHARD_ID), fetchedShards)
        assertFalse(plan.needManifestUpload)
        assertTrue(plan.shardsToUpload.isEmpty())
        assertNull(plan.localDelta.newBase)
        assertEquals(remoteSnapshot.learned, plan.localDelta.newLearned)
        assertFalse(plan.localDelta.dictionariesChanged)
        assertEquals(1, plan.downloadedShards)
        assertEquals(0, plan.uploadedShards)
        assertEquals(2, plan.skippedShards)
    }

    @Test
    fun `双端同时改学习词时只对学习词做三路合并，大词库分片完全不动`() {
        val baseSnapshot = sampleSnapshot()
        val localSnapshot = baseSnapshot.copy(
            learned = listOf(entry("键盘", "jian pan", 5), entry("本机词", "ben ji ci", 1)),
        ).canonical()
        val remoteSnapshot = baseSnapshot.copy(
            learned = listOf(entry("键盘", "jian pan", 7), entry("远端词", "yuan duan ci", 2)),
        ).canonical()

        val plan = SyncShards.reconcile(
            baseManifest = SyncShards.manifestOf(baseSnapshot),
            localManifest = SyncShards.manifestOf(localSnapshot),
            remoteAuto = SyncShards.AutoReadResult.Sharded(SyncShards.manifestOf(remoteSnapshot)),
            loadBaseShard = { shardId ->
                assertEquals(SyncShards.LEARNED_SHARD_ID, shardId)
                baseSnapshot.learned
            },
            loadLocalShard = { shardId ->
                assertEquals(SyncShards.LEARNED_SHARD_ID, shardId)
                localSnapshot.learned
            },
            fetchRemoteShard = { shardId ->
                assertEquals(SyncShards.LEARNED_SHARD_ID, shardId)
                remoteSnapshot.learned
            },
        )

        // base=3, local=5(+2), remote=7(+4) -> 9
        val mergedLearned = plan.localDelta.newLearned ?: fail("应该更新本地学习词")
        assertEquals(9, mergedLearned.first { it.word == "键盘" }.count)
        assertEquals(1, mergedLearned.first { it.word == "本机词" }.count)
        assertEquals(2, mergedLearned.first { it.word == "远端词" }.count)
        assertNull(plan.localDelta.newBase)
        assertFalse(plan.localDelta.dictionariesChanged)
        assertEquals(setOf(SyncShards.LEARNED_SHARD_ID), plan.shardsToUpload.keys)
        assertEquals(1, plan.downloadedShards)
        assertEquals(1, plan.uploadedShards)
        assertEquals(2, plan.skippedShards)
    }

    @Test
    fun `远端只切换导入词库启停时不下载词库词条分片`() {
        val baseSnapshot = sampleSnapshot()
        val remoteSnapshot = baseSnapshot.copy(
            dictionaries = baseSnapshot.dictionaries.map { it.copy(enabled = false) },
        )
        val baseManifest = SyncShards.manifestOf(baseSnapshot)
        val remoteManifest = SyncShards.manifestOf(remoteSnapshot)

        val plan = SyncShards.reconcile(
            baseManifest = baseManifest,
            localManifest = baseManifest,
            remoteAuto = SyncShards.AutoReadResult.Sharded(remoteManifest),
            loadBaseShard = { fail("词条未变不该读基线分片：$it") },
            loadLocalShard = { fail("词条未变不该读本地分片：$it") },
            fetchRemoteShard = { fail("只改元数据不该下载远端词库分片：$it") },
        )

        assertFalse(plan.needManifestUpload)
        assertTrue(plan.localDelta.dictionariesChanged)
        assertTrue(plan.localDelta.updatedDictionaries.isEmpty())
        assertFalse(plan.localDelta.dictionaries.single().enabled)
        assertEquals(0, plan.downloadedShards)
        assertEquals(0, plan.uploadedShards)
        assertEquals(3, plan.skippedShards)
    }

    @Test
    fun `本机删除导入词库且远端未动时直接通知远端删分片而不下载`() {
        val baseSnapshot = sampleSnapshot()
        val localSnapshot = baseSnapshot.copy(dictionaries = emptyList())
        val baseManifest = SyncShards.manifestOf(baseSnapshot)
        val localManifest = SyncShards.manifestOf(localSnapshot)
        val dictShardId = SyncShards.dictShardId("user-sogou")

        val plan = SyncShards.reconcile(
            baseManifest = baseManifest,
            localManifest = localManifest,
            remoteAuto = SyncShards.AutoReadResult.Sharded(baseManifest),
            loadBaseShard = { fail("删词库不该读基线分片：$it") },
            loadLocalShard = { fail("删词库不该读本地分片：$it") },
            fetchRemoteShard = { fail("删词库不该下载远端分片：$it") },
        )

        assertTrue(plan.needManifestUpload)
        assertTrue(plan.mergedManifest.dictionaries.isEmpty())
        assertEquals(setOf(dictShardId), plan.remoteShardsToDelete)
        assertEquals(setOf(dictShardId), plan.baseShardsToDelete)
        assertFalse(plan.localDelta.hasChanges)
    }
}
