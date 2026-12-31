package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    @Test
    fun `v2_1 可选个人智能分片兼容旧版v2清单且编解码哈希与Rust一致`() {
        val baseManifest = SyncShards.manifestOf(sampleSnapshot())
        val v2Fp = baseManifest.fingerprint()

        // 未启用个人智能分片时，清单指纹与 v2 完全一致，且不包含 app_words 或剪贴板
        val decodedV2 = assertIs<SyncShards.AutoReadResult.Sharded>(
            SyncShards.readAuto(SyncShards.encodeManifest(baseManifest)),
        ).manifest
        assertEquals(v2Fp, decodedV2.fingerprint())
        assertEquals(SyncShards.EMPTY_HASH, decodedV2.pairsZhHash)

        // Android word_pairs/zh.tsv 与桌面端 word_pairs_zh.tsv 映射到同一规范分片 id
        assertEquals(SyncShards.PAIRS_ZH_SHARD_ID, SyncShards.normalizePairsZhRelativePath("word_pairs/zh.tsv"))
        assertEquals(SyncShards.PAIRS_ZH_SHARD_ID, SyncShards.normalizePairsZhRelativePath("word_pairs_zh.tsv"))
        assertNull(SyncShards.normalizePairsZhRelativePath("app_words/code.tsv"))

        // 与 Rust desktop-sync-rs 完全一致的规范文本哈希
        val pairs = listOf(WordPairEntry("我们", "一起", 4))
        val en = listOf(EnglishLearnedEntry("GitHub", 3))
        val recent = listOf(RecentWordEntry("晢珖", 1_700_000_500L))
        val blocked = listOf("错别字")
        val phrases = listOf(QuickPhrase("yx", "hello@example.com"))

        assertEquals(
            SyncCrypto.sha256Hex("我们\t一起\t4\n".toByteArray(Charsets.UTF_8)),
            SyncShards.wordPairsHash(pairs),
        )
        assertEquals(
            SyncCrypto.sha256Hex("GitHub\t3\n".toByteArray(Charsets.UTF_8)),
            SyncShards.englishLearnedHash(en),
        )

        val v21 = baseManifest.copy(
            pairsZhHash = SyncShards.wordPairsHash(pairs),
            enLearnedHash = SyncShards.englishLearnedHash(en),
            recentHash = SyncShards.recentWordsHash(recent),
            blockedHash = SyncShards.blockedWordsHash(blocked),
            quickPhrasesHash = SyncShards.quickPhrasesHash(phrases),
        )
        val roundtrip = assertIs<SyncShards.AutoReadResult.Sharded>(
            SyncShards.readAuto(SyncShards.encodeManifest(v21)),
        ).manifest
        assertEquals(v21, roundtrip)
        assertEquals(v21.fingerprint(), roundtrip.fingerprint())
        assertTrue(SyncShards.INTEL_SHARD_IDS.all { it in SyncShards.activeShardIds(roundtrip) })

        // GZIP 个人智能分片编解码往返一致
        val gzPairs = SyncShards.encodeIntelShard(SyncShards.formatWordPairs(pairs))
        assertEquals(SyncShards.formatWordPairs(pairs), SyncShards.decodeIntelShard(SyncShards.PAIRS_ZH_SHARD_ID, gzPairs))
    }

    @Test
    fun `v2_1 个人智能分片增量对账跳过未变更分片并三路合并并发改动`() {
        val basePairs = SyncShards.formatWordPairs(listOf(WordPairEntry("我们", "一起", 3)))
        val baseEn = SyncShards.formatEnglishLearned(listOf(EnglishLearnedEntry("GitHub", 2)))
        val localEn = SyncShards.formatEnglishLearned(listOf(EnglishLearnedEntry("GitHub", 4), EnglishLearnedEntry("Rust", 2)))
        val remoteEn = SyncShards.formatEnglishLearned(listOf(EnglishLearnedEntry("GitHub", 5), EnglishLearnedEntry("Kotlin", 3)))
        val remoteRecent = SyncShards.formatRecentWords(listOf(RecentWordEntry("晢珖", 1_700_001_000L)))

        val baseM = SyncManifest(
            pairsZhHash = SyncShards.intelShardHash(SyncShards.PAIRS_ZH_SHARD_ID, basePairs),
            enLearnedHash = SyncShards.intelShardHash(SyncShards.EN_LEARNED_SHARD_ID, baseEn),
        )
        val localM = baseM.copy(
            enLearnedHash = SyncShards.intelShardHash(SyncShards.EN_LEARNED_SHARD_ID, localEn),
        )
        val remoteM = baseM.copy(
            enLearnedHash = SyncShards.intelShardHash(SyncShards.EN_LEARNED_SHARD_ID, remoteEn),
            recentHash = SyncShards.intelShardHash(SyncShards.RECENT_SHARD_ID, remoteRecent),
        )

        val fetched = ArrayList<String>()
        val plan = SyncShards.reconcile(
            baseManifest = baseM,
            localManifest = localM,
            remoteAuto = SyncShards.AutoReadResult.Sharded(remoteM),
            loadBaseShard = { fail("未变更词库分片不应读取") },
            loadLocalShard = { fail("未变更词库分片不应读取") },
            fetchRemoteShard = { fail("未变更词库分片不应下载") },
            loadBaseIntelShard = { id ->
                assertEquals(SyncShards.EN_LEARNED_SHARD_ID, id)
                baseEn
            },
            loadLocalIntelShard = { id ->
                assertEquals(SyncShards.EN_LEARNED_SHARD_ID, id)
                localEn
            },
            fetchRemoteIntelShard = { id ->
                fetched.add(id)
                when (id) {
                    SyncShards.EN_LEARNED_SHARD_ID -> remoteEn
                    SyncShards.RECENT_SHARD_ID -> remoteRecent
                    else -> fail("不该下载未变化的智能分片：$id")
                }
            },
        )

        assertFalse(SyncShards.PAIRS_ZH_SHARD_ID in fetched)
        assertTrue(plan.needManifestUpload)
        assertNull(plan.localDelta.newPairsZh)
        assertEquals(
            listOf(
                EnglishLearnedEntry("GitHub", 7),
                EnglishLearnedEntry("Kotlin", 3),
                EnglishLearnedEntry("Rust", 2),
            ),
            plan.localDelta.newEnLearned,
        )
        assertEquals(listOf(RecentWordEntry("晢珖", 1_700_001_000L)), plan.localDelta.newRecent)
        assertEquals(setOf(SyncShards.EN_LEARNED_SHARD_ID), plan.intelShardsToUpload.keys)
    }

    @Test
    fun `未接入个人智能分片时透传保留远端哈希不报错不误删`() {
        val pairsHash = SyncShards.wordPairsHash(listOf(WordPairEntry("我们", "一起", 4)))
        val enHash = SyncShards.englishLearnedHash(listOf(EnglishLearnedEntry("GitHub", 3)))
        val recentHash = SyncShards.recentWordsHash(listOf(RecentWordEntry("晢珖", 1_700_000_500L)))
        val blockedHash = SyncShards.blockedWordsHash(listOf("错别字"))
        val phrasesHash = SyncShards.quickPhrasesHash(listOf(QuickPhrase("yx", "hello@example.com")))
        val baseEntries = listOf(entry("晢珖", "zhe guang", 2))
        val baseEntriesHash = SyncShards.entriesHash(baseEntries)
        val localBaseEntries = listOf(entry("晢珖", "zhe guang", 3))
        val localBaseHash = SyncShards.entriesHash(localBaseEntries)

        val remoteM = SyncManifest(
            baseHash = baseEntriesHash,
            pairsZhHash = pairsHash,
            enLearnedHash = enHash,
            recentHash = recentHash,
            blockedHash = blockedHash,
            quickPhrasesHash = phrasesHash,
        )

        // 1. 首次同步（无基线，本机无智能分片回调）：不报错、不上传、不删远端、保留全部远端智能分片哈希
        val localUnchanged = SyncManifest(baseHash = baseEntriesHash)
        val planNoChange = SyncShards.reconcile(
            baseManifest = null,
            localManifest = localUnchanged,
            remoteAuto = SyncShards.AutoReadResult.Sharded(remoteM),
            loadBaseShard = { null },
            loadLocalShard = { baseEntries },
            fetchRemoteShard = { fail("未变更词库分片不应下载") },
        )
        assertFalse(planNoChange.needManifestUpload)
        assertTrue(planNoChange.intelShardsToUpload.isEmpty())
        assertTrue(planNoChange.remoteShardsToDelete.isEmpty())
        assertFalse(planNoChange.localDelta.hasChanges)
        assertEquals(pairsHash, planNoChange.mergedManifest.pairsZhHash)
        assertEquals(enHash, planNoChange.mergedManifest.enLearnedHash)
        assertEquals(recentHash, planNoChange.mergedManifest.recentHash)
        assertEquals(blockedHash, planNoChange.mergedManifest.blockedHash)
        assertEquals(phrasesHash, planNoChange.mergedManifest.quickPhrasesHash)

        // 2. 已有基线（bHash == rHash 且 lHash == EMPTY_HASH）且普通词库有本地更新：
        //    不应误删远端智能分片，上传的新清单必须继续保留远端智能分片哈希
        val localChanged = SyncManifest(baseHash = localBaseHash)
        val planLocalChange = SyncShards.reconcile(
            baseManifest = remoteM,
            localManifest = localChanged,
            remoteAuto = SyncShards.AutoReadResult.Sharded(remoteM),
            loadBaseShard = { baseEntries },
            loadLocalShard = { localBaseEntries },
            fetchRemoteShard = { fail("仅本地变更时不应下载") },
        )
        assertTrue(planLocalChange.needManifestUpload)
        assertTrue(planLocalChange.intelShardsToUpload.isEmpty())
        assertTrue(planLocalChange.remoteShardsToDelete.isEmpty())
        assertTrue(planLocalChange.baseShardsToDelete.isEmpty())
        assertEquals(pairsHash, planLocalChange.mergedManifest.pairsZhHash)
        assertEquals(enHash, planLocalChange.mergedManifest.enLearnedHash)
        assertEquals(recentHash, planLocalChange.mergedManifest.recentHash)
        assertEquals(blockedHash, planLocalChange.mergedManifest.blockedHash)
        assertEquals(phrasesHash, planLocalChange.mergedManifest.quickPhrasesHash)

        // 3. 已接入智能分片（显式传入 fetchRemoteIntelShard）但远端文件确实缺失时，仍应抛出异常
        val err = assertFailsWith<SyncBundleException> {
            SyncShards.reconcile(
                baseManifest = null,
                localManifest = localUnchanged,
                remoteAuto = SyncShards.AutoReadResult.Sharded(remoteM),
                loadBaseShard = { null },
                loadLocalShard = { baseEntries },
                fetchRemoteShard = { fail("未变更词库分片不应下载") },
                fetchRemoteIntelShard = { null },
            )
        }
        assertTrue(err.message.orEmpty().contains("远端缺少个人智能分片"))
    }
}
