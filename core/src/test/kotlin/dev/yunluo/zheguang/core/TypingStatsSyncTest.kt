package dev.yunluo.zheguang.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypingStatsSyncTest {

    @Test
    fun `无基线时同一天两边都打过字会累加计数`() {
        val local = TypingStats(
            date = "2026-11-16",
            committed = 100,
            keystrokes = 260,
            typingMs = 30_000L,
            keyCounts = mapOf("A" to 20, "SPACE" to 15),
            wordCounts = mapOf("折光" to 5),
            deletes = 10,
            commits = 25,
            touches = mapOf("A" to listOf(TouchPoint(40, 50))),
            typos = mapOf(KeyPair("S", "A") to 2),
        )
        val remote = TypingStats(
            date = "2026-11-16",
            committed = 60,
            keystrokes = 140,
            typingMs = 20_000L,
            keyCounts = mapOf("A" to 10, "E" to 12),
            wordCounts = mapOf("折光" to 3, "输入法" to 2),
            deletes = 4,
            commits = 15,
            touches = mapOf("A" to listOf(TouchPoint(55, 45))),
            typos = mapOf(KeyPair("S", "A") to 1),
        )

        val merged = TypingStatsSync.mergeDay(base = null, local = local, remote = remote)!!
        assertEquals(160, merged.committed)
        assertEquals(400, merged.keystrokes)
        assertEquals(50_000L, merged.typingMs)
        assertEquals(14, merged.deletes)
        assertEquals(40, merged.commits)
        assertEquals(mapOf("A" to 30, "E" to 12, "SPACE" to 15), merged.keyCounts)
        assertEquals(mapOf("折光" to 8, "输入法" to 2), merged.wordCounts)
        assertEquals(mapOf(KeyPair("S", "A") to 3), merged.typos)
        assertEquals(listOf(TouchPoint(40, 50), TouchPoint(55, 45)), merged.touches["A"])
    }

    @Test
    fun `无基线时两侧同一字段相等但整体不同仍会累加`() {
        val local = TypingStats(date = "2026-11-18", committed = 400, keystrokes = 600, typingMs = 30_000L, deletes = 5, commits = 100)
        val remote = TypingStats(date = "2026-11-18", committed = 400, keystrokes = 700, typingMs = 35_000L, deletes = 8, commits = 110)

        val merged = TypingStatsSync.mergeDay(base = null, local = local, remote = remote)!!
        assertEquals(800, merged.committed)
        assertEquals(1300, merged.keystrokes)
        assertEquals(65_000L, merged.typingMs)
        assertEquals(13, merged.deletes)
        assertEquals(210, merged.commits)
    }

    @Test
    fun `有基线时两侧分别继续打字按增量三路合并`() {
        val base = TypingStats(
            date = "2026-11-16",
            committed = 100,
            keystrokes = 250,
            typingMs = 30_000L,
            keyCounts = mapOf("A" to 20),
            wordCounts = mapOf("折光" to 5),
            touches = mapOf("A" to listOf(TouchPoint(40, 50))),
        )
        val local = base.plus(
            TypingStats(
                date = "2026-11-16",
                committed = 30,
                keystrokes = 80,
                typingMs = 10_000L,
                keyCounts = mapOf("A" to 5),
                wordCounts = mapOf("折光" to 2),
                touches = mapOf("A" to listOf(TouchPoint(45, 50))),
            ),
        )
        val remote = base.plus(
            TypingStats(
                date = "2026-11-16",
                committed = 50,
                keystrokes = 120,
                typingMs = 15_000L,
                keyCounts = mapOf("A" to 8, "B" to 6),
                wordCounts = mapOf("折光" to 3, "linux" to 4),
                touches = mapOf("A" to listOf(TouchPoint(55, 55))),
            ),
        )

        val merged = TypingStatsSync.mergeDay(base, local, remote)!!
        assertEquals(180, merged.committed)
        assertEquals(450, merged.keystrokes)
        assertEquals(55_000L, merged.typingMs)
        assertEquals(mapOf("A" to 33, "B" to 6), merged.keyCounts)
        assertEquals(mapOf("折光" to 10, "linux" to 4), merged.wordCounts)
        assertEquals(
            listOf(TouchPoint(40, 50), TouchPoint(45, 50), TouchPoint(55, 55)),
            merged.touches["A"],
        )
    }

    @Test
    fun `一侧清空且另一侧未改时合并结果删掉那一天`() {
        val base = TypingStats(date = "2026-11-16", committed = 50, keystrokes = 120)
        assertNull(TypingStatsSync.mergeDay(base = base, local = null, remote = base))
        assertNull(TypingStatsSync.mergeDay(base = base, local = base, remote = null))
    }

    @Test
    fun `SyncBundle 写入并读回包含输入统计的快照`() {
        val snapshot = SyncSnapshot(
            base = listOf(UserWordEntry("ni'hao", "你好", 10)),
            typingStats = listOf(
                TypingStats(
                    date = "2026-11-15",
                    committed = 80,
                    keystrokes = 200,
                    typingMs = 25_000L,
                    keyCounts = mapOf("N" to 12, "I" to 12),
                    wordCounts = mapOf("你好" to 4),
                ),
                TypingStats(
                    date = "2026-11-16",
                    committed = 40,
                    keystrokes = 90,
                ),
            ),
        )
        val out = ByteArrayOutputStream()
        SyncBundle.write(out, snapshot, SyncBundle.Meta(createdAt = 123L, device = "linux", name = "full"))
        val read = SyncBundle.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(snapshot.canonical(), read.snapshot)
    }

    @Test
    fun `SyncShards 按月分片对账支持跳过未变分片与三路合并当月统计`() {
        val dirLocal = Files.createTempDirectory("stats-local").toFile()
        val dirRemote = Files.createTempDirectory("stats-remote").toFile()
        val dirBase = Files.createTempDirectory("stats-base").toFile()
        try {
            val baseRepo = TypingStatsRepository(dirBase)
            val localRepo = TypingStatsRepository(dirLocal)
            val remoteRepo = TypingStatsRepository(dirRemote)

            val oct = TypingStats(date = "2026-10-20", committed = 100, keystrokes = 250)
            val novBase = TypingStats(date = "2026-11-15", committed = 50, keystrokes = 100)
            val novLocalDelta = TypingStats(date = "2026-11-15", committed = 20, keystrokes = 40)
            val novRemoteDelta = TypingStats(date = "2026-11-15", committed = 30, keystrokes = 60)

            baseRepo.merge(oct)
            baseRepo.merge(novBase)

            localRepo.merge(oct)
            localRepo.merge(novBase)
            localRepo.merge(novLocalDelta)

            remoteRepo.merge(oct)
            remoteRepo.merge(novBase)
            remoteRepo.merge(novRemoteDelta)

            val baseManifest = SyncManifest(statsMonths = baseRepo.syncStatsManifest())
            val localManifest = SyncManifest(statsMonths = localRepo.syncStatsManifest())
            val remoteManifest = SyncManifest(statsMonths = remoteRepo.syncStatsManifest())

            // 验证清单编码解码往返一致
            val decodedRemote = SyncShards.readAuto(SyncShards.encodeManifest(remoteManifest))
            assertEquals(remoteManifest.statsMonths, decodedRemote.manifest.statsMonths)

            val fetchedShards = ArrayList<String>()
            val plan = SyncShards.reconcile(
                baseManifest = baseManifest,
                localManifest = localManifest,
                remoteAuto = decodedRemote,
                loadBaseShard = { null },
                loadLocalShard = { emptyList() },
                fetchRemoteShard = { null },
                loadBaseStatsShard = { shardId ->
                    val month = shardId.removePrefix(SyncShards.STATS_SHARD_PREFIX)
                    baseRepo.readMonth(month)
                },
                loadLocalStatsShard = { month -> localRepo.readMonth(month) },
                fetchRemoteStatsShard = { shardId ->
                    fetchedShards.add(shardId)
                    val month = shardId.removePrefix(SyncShards.STATS_SHARD_PREFIX)
                    remoteRepo.readMonth(month)
                },
            )

            // 10 月未变，不应拉取；只有 11 月拉取并三路合并
            assertEquals(listOf("auto-stats-2026-11"), fetchedShards)
            assertFalse(plan.localDelta.updatedStatsMonths.containsKey("2026-10"))
            val mergedNov = plan.localDelta.updatedStatsMonths["2026-11"]!!.single()
            assertEquals(100, mergedNov.committed)
            assertEquals(200, mergedNov.keystrokes)
            assertTrue(plan.statsShardsToUpload.containsKey("auto-stats-2026-11"))
            assertFalse(plan.statsShardsToUpload.containsKey("auto-stats-2026-10"))
        } finally {
            dirLocal.deleteRecursively()
            dirRemote.deleteRecursively()
            dirBase.deleteRecursively()
        }
    }

    @Test
    fun `按设备输入统计支持落盘序列化、三路合并、重命名迁移与多设备汇总`() {
        val dir = Files.createTempDirectory("stats-devices").toFile()
        try {
            val repo = TypingStatsRepository(dir)
            repo.merge(
                TypingStats(
                    date = "2026-11-24",
                    committed = 120,
                    keystrokes = 300,
                    typingMs = 60_000L,
                    deletes = 10,
                    commits = 35,
                ),
                device = "Xiaomi 18 Fold",
            )
            // 单台设备时 summarizeDevices 只有 1 条
            val single = repo.summarizeDevices("2026-11-24")
            assertEquals(1, single.size)
            assertEquals("Xiaomi 18 Fold", single.single().device)
            assertEquals(120, single.single().selectedDay.committed)
            assertEquals(120, single.single().recentCharsPerMinute)

            // 另一台电脑在同一天输入并三路合并
            val localDay = repo.read("2026-11-24")
            val remoteDay = TypingStats(
                date = "2026-11-24",
                committed = 240,
                keystrokes = 560,
                typingMs = 120_000L,
                deletes = 18,
                commits = 70,
            ).withDevice("B650M AORUS ELITE AX ICE")

            val merged = TypingStatsSync.mergeDay(base = null, local = localDay, remote = remoteDay)!!
            repo.applyMonth("2026-11", listOf(merged))

            val summaries = repo.summarizeDevices("2026-11-24")
            assertEquals(2, summaries.size)
            assertEquals("B650M AORUS ELITE AX ICE", summaries[0].device)
            assertEquals(240, summaries[0].selectedDay.committed)
            assertEquals(120, summaries[0].recentCharsPerMinute)
            assertEquals("Xiaomi 18 Fold", summaries[1].device)
            assertEquals(120, summaries[1].selectedDay.committed)

            // 设备改名后历史记录自动归并到新名字
            repo.renameDevice("Xiaomi 18 Fold", "我的折叠屏")
            val afterRename = repo.summarizeDevices("2026-11-24")
            assertEquals(2, afterRename.size)
            assertEquals(setOf("B650M AORUS ELITE AX ICE", "我的折叠屏"), afterRename.map { it.device }.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `带稳定 deviceId 的设备改名后不会分裂成新设备且支持删除设备`() {
        val dir = Files.createTempDirectory("stats-device-id").toFile()
        try {
            val repo = TypingStatsRepository(dir)
            // 第一天用旧名字落盘（带稳定 deviceId）
            repo.merge(
                TypingStats(date = "2026-11-24", committed = 100, keystrokes = 220, typingMs = 30_000L, commits = 30),
                device = "B650M",
                deviceId = "win-aabbccdd",
            )
            // 另一台手机也落盘
            repo.merge(
                TypingStats(date = "2026-11-24", committed = 80, keystrokes = 180, typingMs = 24_000L, commits = 25),
                device = "Xiaomi 18",
                deviceId = "android-11223344",
            )
            // 第二天同一台电脑改名后继续打字（即使未重命名历史文件，也应归并成同一台设备）
            repo.merge(
                TypingStats(date = "2026-11-25", committed = 150, keystrokes = 310, typingMs = 45_000L, commits = 45),
                device = "书房台式机",
                deviceId = "win-aabbccdd",
            )
            // 同一天里如果残留旧名字先落盘，再以新名字+同 deviceId 落盘，应自动折叠为新名字
            repo.merge(
                TypingStats(date = "2026-11-25", committed = 20, keystrokes = 40, typingMs = 6_000L, commits = 6),
                device = "B650M",
                deviceId = "win-aabbccdd",
            )
            repo.merge(
                TypingStats(date = "2026-11-25", committed = 10, keystrokes = 20, typingMs = 3_000L, commits = 3),
                device = "书房台式机",
                deviceId = "win-aabbccdd",
            )

            val summaries = repo.summarizeDevices(
                selectedDate = "2026-11-25",
                todayDate = "2026-11-25",
                currentDeviceId = "win-aabbccdd",
                currentDeviceName = "书房台式机",
            )
            assertEquals(2, summaries.size)
            assertEquals("书房台式机", summaries[0].device)
            assertEquals("win-aabbccdd", summaries[0].deviceId)
            assertEquals(180, summaries[0].selectedDay.committed)
            assertEquals(280, summaries[0].total.committed)
            assertEquals("Xiaomi 18", summaries[1].device)
            assertEquals("android-11223344", summaries[1].deviceId)
            assertEquals(80, summaries[1].total.committed)

            // 同步三路合并与 unknownBase 合并：同 deviceId 不同名字必须合并成一条，绝不产生幽灵旧设备
            val baseDay = TypingStats(date = "2026-11-25", committed = 100, keystrokes = 200, typingMs = 30_000L, commits = 20)
                .withDevice("B650M", "win-aabbccdd")
            val localDay = TypingStats(date = "2026-11-25", committed = 140, keystrokes = 280, typingMs = 42_000L, commits = 30)
                .withDevice("书房台式机", "win-aabbccdd")
            val remoteDay = TypingStats(date = "2026-11-25", committed = 120, keystrokes = 240, typingMs = 36_000L, commits = 25)
                .withDevice("B650M", "win-aabbccdd")

            val merged3Way = TypingStatsSync.mergeDay(base = baseDay, local = localDay, remote = remoteDay)!!
            assertEquals(1, merged3Way.devices.size)
            assertTrue(merged3Way.devices.containsKey("书房台式机"))
            assertEquals(160, merged3Way.devices["书房台式机"]!!.committed)
            assertEquals("win-aabbccdd", merged3Way.devices["书房台式机"]!!.deviceId)

            val mergedUnknown = TypingStatsSync.mergeDay(base = null, local = localDay, remote = remoteDay, unknownBase = true)!!
            assertEquals(1, mergedUnknown.devices.size)
            assertTrue(mergedUnknown.devices.containsKey("书房台式机"))
            assertEquals(140, mergedUnknown.devices["书房台式机"]!!.committed)

            // 删除手机设备：只移除该设备的分设备统计，不破坏当日总字数，且剩余 1 台设备
            assertTrue(repo.deleteDevice("Xiaomi 18", "android-11223344"))
            val afterDelete = repo.summarizeDevices("2026-11-25", "2026-11-25", "win-aabbccdd", "书房台式机")
            assertEquals(1, afterDelete.size)
            assertEquals("书房台式机", afterDelete[0].device)
            assertEquals(180, repo.read("2026-11-24").committed)
        } finally {
            dir.deleteRecursively()
        }
    }
}
