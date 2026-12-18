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
            val key3Way = DeviceKey("书房台式机", "win-aabbccdd")
            assertTrue(merged3Way.devices.containsKey(key3Way))
            assertEquals(160, merged3Way.devices[key3Way]!!.committed)
            assertEquals("win-aabbccdd", merged3Way.devices[key3Way]!!.deviceId)

            val mergedUnknown = TypingStatsSync.mergeDay(base = null, local = localDay, remote = remoteDay, unknownBase = true)!!
            assertEquals(1, mergedUnknown.devices.size)
            assertTrue(mergedUnknown.devices.containsKey(key3Way))
            assertEquals(140, mergedUnknown.devices[key3Way]!!.committed)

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

    @Test
    fun `同名不同 deviceId 设备删一不删全、改名不串号且未知基线合并去重`() {
        val dir = Files.createTempDirectory("stats-dup-devices").toFile()
        try {
            val repo = TypingStatsRepository(dir)
            // 同一天里三台同名设备（两台不同 ID + 一台旧无 ID）
            repo.merge(
                TypingStats(date = "2026-12-17", committed = 200, keystrokes = 400, typingMs = 40_000L, commits = 40),
                device = "B650M AORUS ELITE AX ICE",
                deviceId = "win-11111111",
            )
            repo.merge(
                TypingStats(date = "2026-12-17", committed = 100, keystrokes = 200, typingMs = 20_000L, commits = 20),
                device = "B650M AORUS ELITE AX ICE",
                deviceId = "win-22222222",
            )
            repo.merge(
                TypingStats(date = "2026-12-17", committed = 50, keystrokes = 100, typingMs = 10_000L, commits = 10),
                device = "B650M AORUS ELITE AX ICE",
                deviceId = "",
            )
            // 另一天有第三个同名 ID
            repo.merge(
                TypingStats(date = "2026-12-18", committed = 80, keystrokes = 160, typingMs = 16_000L, commits = 16),
                device = "B650M AORUS ELITE AX ICE",
                deviceId = "win-33333333",
            )

            assertEquals(3, repo.read("2026-12-17").devices.size)
            assertEquals(4, repo.summarizeDevices("2026-12-18", "2026-12-18", "win-11111111", "B650M AORUS ELITE AX ICE").size)

            // 删掉 win-22222222，只删这一个，其余三个同名设备完整保留
            assertTrue(repo.deleteDevice("B650M AORUS ELITE AX ICE", "win-22222222"))
            val afterDel1 = repo.summarizeDevices("2026-12-18", "2026-12-18", "win-11111111", "B650M AORUS ELITE AX ICE")
            assertEquals(3, afterDel1.size)
            assertTrue(afterDel1.any { it.deviceId == "win-11111111" && it.total.committed == 200 })
            assertFalse(afterDel1.any { it.deviceId == "win-22222222" })
            assertTrue(afterDel1.any { it.deviceId == "win-33333333" && it.total.committed == 80 })
            assertTrue(afterDel1.any { it.deviceId.isEmpty() && it.total.committed == 50 })

            // 删掉空 ID 旧记录，只删空 ID，不碰带 ID 的同名设备
            assertTrue(repo.deleteDevice("B650M AORUS ELITE AX ICE", ""))
            val afterDelLegacy = repo.summarizeDevices("2026-12-18", "2026-12-18", "win-11111111", "B650M AORUS ELITE AX ICE")
            assertEquals(2, afterDelLegacy.size)

            // 重命名 win-11111111，绝不误改同名 win-33333333
            repo.renameDevice("B650M AORUS ELITE AX ICE", "书房台式机", "win-11111111")
            val afterRename = repo.summarizeDevices("2026-12-18", "2026-12-18", "win-11111111", "书房台式机")
            assertEquals(2, afterRename.size)
            assertTrue(afterRename.any { it.deviceId == "win-11111111" && it.device == "书房台式机" && it.total.committed == 200 })
            assertTrue(afterRename.any { it.deviceId == "win-33333333" && it.device == "B650M AORUS ELITE AX ICE" && it.total.committed == 80 })

            // syncOwnDeviceName 只改匹配 deviceId 的条目
            assertTrue(repo.syncOwnDeviceName("win-11111111", "主力工作站"))
            assertTrue(repo.read("2026-12-17").devices.containsKey(DeviceKey("主力工作站", "win-11111111")))
            assertTrue(repo.read("2026-12-18").devices.containsKey(DeviceKey("B650M AORUS ELITE AX ICE", "win-33333333")))

            // unknownBase 合并：本地改名并补齐 deviceId、远端仍是旧名无 ID 且计数完全一致时，应去重不复制
            val renamedWithId = TypingStats(date = "2026-12-10", committed = 500, keystrokes = 1000, typingMs = 300_000L, deletes = 10, commits = 100)
                .withDevice("书房台式机", "win-11111111")
            val legacyNoId = TypingStats(date = "2026-12-10", committed = 500, keystrokes = 1000, typingMs = 300_000L, deletes = 10, commits = 100)
                .withDevice("B650M AORUS ELITE AX ICE", "")
            val deduped = TypingStatsSync.mergeDay(null, renamedWithId, legacyNoId, unknownBase = true)!!
            assertEquals(1, deduped.devices.size)
            assertTrue(deduped.devices.containsKey(DeviceKey("书房台式机", "win-11111111")))

            // unknownBase 整月合并：同月较新日期已改名，旧日期字数相等时也跟随采用新名
            val oldDayLocal = TypingStats(date = "2026-12-10", committed = 500, keystrokes = 1000, typingMs = 300_000L, deletes = 10, commits = 100)
                .withDevice("B650M AORUS ELITE AX ICE", "win-11111111")
            val newerDayRemote = TypingStats(date = "2026-12-18", committed = 120, keystrokes = 240, typingMs = 40_000L, deletes = 2, commits = 24)
                .withDevice("书房台式机", "win-11111111")
            val mergedMonth = TypingStatsSync.mergeMonth(
                base = emptyList(),
                local = listOf(oldDayLocal),
                remote = listOf(renamedWithId, newerDayRemote),
                unknownBase = true,
            )
            assertEquals(2, mergedMonth.size)
            assertTrue(mergedMonth[0].devices.containsKey(DeviceKey("书房台式机", "win-11111111")))
        } finally {
            dir.deleteRecursively()
        }
    }
}
