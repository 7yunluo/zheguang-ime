package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 输入统计在同步里「被算两遍」的回归测试。
 *
 * 用内存模拟本机、远端（清单 + 分片分开存）和基线，按 SyncController 的顺序跑 reconcile → 上传 → 落盘 → 存基线。
 */
class SyncStatsDoublingTest {

    private class Remote {
        var manifest: SyncManifest? = null
        val statsShards = HashMap<String, List<TypingStats>>()
        val wordShards = HashMap<String, List<UserWordEntry>>()
    }

    private class Device {
        val stats = HashMap<String, TypingStats>()
        var learned: List<UserWordEntry> = emptyList()
        var base: SyncManifest? = null
        val baseStats = HashMap<String, List<TypingStats>>()
        val baseWords = HashMap<String, List<UserWordEntry>>()

        fun type(date: String, committed: Int) {
            val old = stats[date] ?: TypingStats(date = date)
            stats[date] = old.plus(TypingStats(date = date, committed = committed, keystrokes = committed * 2))
        }

        fun month(month: String): List<TypingStats> =
            stats.values.filter { it.date.startsWith("$month-") }.map { it.canonical() }.sortedBy { it.date }

        fun manifest(): SyncManifest {
            val months = stats.keys.map { it.substring(0, 7) }.distinct().sorted().mapNotNull { m ->
                val hash = SyncShards.statsShardHash(month(m))
                if (hash == SyncShards.EMPTY_HASH) null else SyncStatsManifest(m, hash)
            }
            return SyncManifest(
                learnedHash = SyncShards.entriesHash(learned),
                statsMonths = months,
            )
        }

        fun committed(date: String): Int = stats[date]?.committed ?: 0

        /** 换目标：清基线。 */
        fun clearBase() {
            base = null
            baseStats.clear()
            baseWords.clear()
        }

        fun sync(remote: Remote, afterUpload: () -> Unit = {}): SyncShards.ReconcilePlan {
            val local = manifest()
            val plan = SyncShards.reconcile(
                baseManifest = base,
                localManifest = local,
                remoteAuto = remote.manifest?.let { SyncShards.AutoReadResult.Sharded(it) },
                loadBaseShard = { baseWords[it] },
                loadLocalShard = { learned },
                fetchRemoteShard = { remote.wordShards[it] },
                loadBaseStatsShard = { baseStats[it] },
                loadLocalStatsShard = { month(it) },
                fetchRemoteStatsShard = { remote.statsShards[it] },
            )
            if (plan.needManifestUpload) {
                remote.wordShards.putAll(plan.shardsToUpload)
                remote.statsShards.putAll(plan.statsShardsToUpload)
                remote.manifest = plan.mergedManifest
            }
            afterUpload()
            if (plan.localDelta.hasChanges && manifest().fingerprint() != local.fingerprint()) {
                // 与 SyncController 一致：上传过就把基线改成这一轮读到的本机
                if (plan.needManifestUpload) {
                    base = local
                    for (id in SyncShards.activeShardIds(local)) {
                        plan.localStatsShardsRead[id]?.let { baseStats[id] = it }
                        plan.localShardsRead[id]?.let { baseWords[id] = it }
                    }
                }
                return plan
            }
            plan.localDelta.newLearned?.let { learned = it }
            for ((m, days) in plan.localDelta.updatedStatsMonths) {
                stats.keys.removeAll { it.startsWith("$m-") }
                for (day in days) stats[day.date] = day
            }
            for (id in plan.baseShardsToDelete) {
                baseStats.remove(id)
                baseWords.remove(id)
            }
            baseWords.putAll(plan.baseShardsToSave)
            baseStats.putAll(plan.baseStatsShardsToSave)
            base = plan.mergedManifest
            return plan
        }
    }

    private val day = "2026-11-23"

    @Test
    fun `不知道基线时同一天取大不相加`() {
        val local = TypingStats(date = day, committed = 1000, keystrokes = 2000, keyCounts = mapOf("A" to 9))
        val remote = TypingStats(date = day, committed = 800, keystrokes = 2100, keyCounts = mapOf("A" to 7, "B" to 1))
        val merged = TypingStatsSync.mergeDay(null, local, remote, unknownBase = true)!!
        assertEquals(1000, merged.committed)
        assertEquals(2100, merged.keystrokes)
        assertEquals(mapOf("A" to 9, "B" to 1), merged.keyCounts)
    }

    @Test
    fun `云端和 WebDAV 来回切换统计不翻倍`() {
        val webdav = Remote()
        val cloud = Remote()
        val phone = Device()

        phone.type(day, 800)
        phone.sync(webdav)
        assertEquals(800, phone.committed(day))

        // 切到云端（清基线），云端是空的
        phone.clearBase()
        phone.sync(cloud)
        phone.type(day, 200)
        phone.sync(cloud)
        assertEquals(1000, phone.committed(day))

        // 切回 WebDAV：WebDAV 上还是 800，本机 1000，以前会合成 1800
        repeat(3) {
            phone.clearBase()
            phone.sync(webdav)
            assertEquals(1000, phone.committed(day))
            phone.clearBase()
            phone.sync(cloud)
            assertEquals(1000, phone.committed(day))
        }
        assertEquals(1000, webdav.statsShards.values.flatten().single().committed)
        assertEquals(1000, cloud.statsShards.values.flatten().single().committed)
    }

    @Test
    fun `有基线时新的一天两台设备各打各的仍然相加`() {
        val remote = Remote()
        val a = Device()
        val b = Device()
        a.type("2026-11-22", 10)
        a.sync(remote)
        b.sync(remote)
        a.type(day, 100)
        b.type(day, 50)
        a.sync(remote)
        b.sync(remote)
        a.sync(remote)
        assertEquals(150, a.committed(day))
        assertEquals(150, b.committed(day))
    }

    @Test
    fun `上传之后本机又有新输入不会把这轮增量再加一遍`() {
        val remote = Remote()
        val a = Device()
        val b = Device()
        a.type(day, 100)
        a.sync(remote)
        b.sync(remote)

        a.type(day, 30)
        b.type(day, 20)
        b.sync(remote) // 远端 120
        // a 合并出 150 并上传，落盘前又打了 5 个字
        a.sync(remote) { a.type(day, 5) }
        assertEquals(135, a.committed(day))
        a.sync(remote)
        assertEquals(155, a.committed(day))
        b.sync(remote)
        assertEquals(155, b.committed(day))
    }

    @Test
    fun `分片传上去了清单没传上去时不重复累加`() {
        val remote = Remote()
        val a = Device()
        val b = Device()
        a.type(day, 100)
        a.sync(remote)
        b.sync(remote)

        b.type(day, 20)
        b.sync(remote) // 远端 120
        a.type(day, 30)
        // a 的这一轮：分片（150）传上去了，清单没传上去就断网
        val local = a.manifest()
        val plan = SyncShards.reconcile(
            baseManifest = a.base,
            localManifest = local,
            remoteAuto = SyncShards.AutoReadResult.Sharded(remote.manifest!!),
            loadBaseShard = { a.baseWords[it] },
            loadLocalShard = { a.learned },
            fetchRemoteShard = { remote.wordShards[it] },
            loadBaseStatsShard = { a.baseStats[it] },
            loadLocalStatsShard = { a.month(it) },
            fetchRemoteStatsShard = { remote.statsShards[it] },
        )
        remote.statsShards.putAll(plan.statsShardsToUpload)
        assertEquals(150, remote.statsShards.values.flatten().single().committed)

        // 下一轮：清单还是 120 的哈希，分片已经是 150；以前会合成 100 + 30 + 50 = 180
        a.sync(remote)
        assertEquals(150, a.committed(day))
        b.sync(remote)
        assertEquals(150, b.committed(day))
    }

    @Test
    fun `基线清单在但基线分片丢了时取大不相加`() {
        val remote = Remote()
        val a = Device()
        a.type(day, 100)
        a.sync(remote)
        a.type(day, 10)
        remote.statsShards["${SyncShards.STATS_SHARD_PREFIX}2026-11"] =
            listOf(TypingStats(date = day, committed = 105, keystrokes = 210))
        remote.manifest = remote.manifest!!.copy(
            statsMonths = listOf(
                SyncStatsManifest(
                    "2026-11",
                    SyncShards.statsShardHash(listOf(TypingStats(date = day, committed = 105, keystrokes = 210))),
                ),
            ),
        )
        a.baseStats.clear()
        a.sync(remote)
        assertEquals(110, a.committed(day))
    }

    @Test
    fun `词库分片和清单对不上时词频不重复累加`() {
        val remote = Remote()
        val a = Device()
        val b = Device()
        a.learned = listOf(UserWordEntry("折光", "zhe guang", 10))
        a.sync(remote)
        b.sync(remote)
        b.learned = listOf(UserWordEntry("折光", "zhe guang", 12))
        b.sync(remote)
        a.learned = listOf(UserWordEntry("折光", "zhe guang", 13))
        // 远端分片被换成了合并结果 15，清单没跟上
        remote.wordShards[SyncShards.LEARNED_SHARD_ID] = listOf(UserWordEntry("折光", "zhe guang", 15))
        a.sync(remote)
        assertEquals(15, a.learned.single().count)
        assertTrue(remote.manifest!!.learnedHash == SyncShards.entriesHash(a.learned))
    }
}
