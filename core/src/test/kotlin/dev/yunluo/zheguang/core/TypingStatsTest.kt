// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TypingStatsTest {

    @Test
    fun `相邻按键间隔超过空闲上限只计入一部分`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key("A", 1_000L)
        session.key("B", 1_300L)
        session.key("C", 6_000L)
        val stats = session.drain().single()
        assertEquals(3, stats.keystrokes)
        assertEquals(300L + TypingStats.IDLE_GAP_MS, stats.typingMs)
        assertEquals(mapOf("A" to 1, "B" to 1, "C" to 1), stats.keyCounts)
    }

    @Test
    fun `关掉今日输入后不记字数速度与按键数但照记按键分布`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key("A", 1_000L, KeyKind.LETTER, trackToday = false)
        session.key("B", 1_300L, KeyKind.DELETE, trackToday = false)
        session.commit("你好", 1_500L, trackWord = false, trackToday = false)
        val stats = session.drain().single()
        assertEquals(0, stats.keystrokes)
        assertEquals(0, stats.deletes)
        assertEquals(0L, stats.typingMs)
        assertEquals(0, stats.committed)
        assertEquals(0, stats.commits)
        assertEquals(mapOf("A" to 1, "B" to 1), stats.keyCounts)
    }

    @Test
    fun `关掉输入分析后不记按键分布与改错但照记今日输入`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key("A", 1_000L, KeyKind.LETTER, trackAnalysis = false)
        session.key("Z", 1_100L, KeyKind.DELETE, trackAnalysis = false)
        session.key("S", 1_200L, KeyKind.LETTER, trackAnalysis = false)
        val stats = session.drain().single()
        assertEquals(3, stats.keystrokes)
        assertEquals(1, stats.deletes)
        assertTrue(stats.keyCounts.isEmpty())
        assertTrue(stats.typos.isEmpty())
    }

    @Test
    fun `两项都关掉时不产生任何批次`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key("A", 1_000L, trackToday = false, trackAnalysis = false)
        session.commit("你好", 1_500L, trackWord = false, trackToday = false)
        assertTrue(session.drain().isEmpty())
    }

    @Test
    fun `单个字母统一大写且空白标签被忽略`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key("a", 1_000L)
        session.key("A", 1_500L)
        session.key("  ", 1_600L)
        val stats = session.drain().single()
        assertEquals(2, stats.keystrokes)
        assertEquals(2, stats.keyCounts["A"])
    }

    @Test
    fun `半角逗号句号并到全角`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key(",", 1_000L)
        session.key("，", 1_500L)
        session.key(".", 2_000L)
        session.key("。", 2_500L)
        val stats = session.drain().single()
        assertEquals(2, stats.keyCounts["，"])
        assertEquals(2, stats.keyCounts["。"])
        assertEquals(2, stats.keyCounts.size)
    }

    @Test
    fun `上屏字数不计空白且统计词频`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.commit("折光", 1_000L)
        session.commit("折光", 2_000L)
        session.commit("hello world", 3_000L)
        session.commit("  ", 4_000L)
        val stats = session.drain().single()
        assertEquals(14, stats.committed)
        assertEquals(null, stats.wordCounts["hello world"])
        assertEquals(2, stats.wordCounts["折光"])
    }

    @Test
    fun `直接上屏只计字数不算词频`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.commit("w", 1_000L, trackWord = false)
        session.commit("折光", 2_000L)
        val stats = session.drain().single()
        assertEquals(3, stats.committed)
        assertEquals(mapOf("折光" to 1), stats.wordCounts)
    }

    @Test
    fun `速度按有效时长换算`() {
        val stats = TypingStats(
            date = "2026-05-01",
            committed = 60,
            keystrokes = 120,
            typingMs = 30_000L,
        )
        assertEquals(120, stats.charsPerMinute)
        assertEquals(0, TypingStats(committed = 3, typingMs = 1_000L).charsPerMinute)
    }

    @Test
    fun `跨零点分成两批`() {
        var day = "2026-05-01"
        val session = TypingStatsSession { day }
        session.key("A", 1_000L)
        day = "2026-05-02"
        session.key("B", 2_000L)
        val drained = session.drain()
        assertEquals(listOf("2026-05-01", "2026-05-02"), drained.map { it.date })
        assertTrue(session.drain().isEmpty())
    }

    @Test
    fun `统计可以累加并按上限裁剪`() {
        val a = TypingStats(
            date = "2026-05-01",
            committed = 2,
            keystrokes = 3,
            typingMs = 100L,
            keyCounts = mapOf("A" to 2, "B" to 1),
            wordCounts = mapOf("好" to 1),
        )
        val b = TypingStats(
            date = "2026-05-01",
            committed = 1,
            keystrokes = 2,
            typingMs = 50L,
            keyCounts = mapOf("A" to 1, "C" to 9),
            wordCounts = mapOf("好" to 4),
        )
        val merged = a.plus(b)
        assertEquals(3, merged.committed)
        assertEquals(5, merged.keystrokes)
        assertEquals(150L, merged.typingMs)
        assertEquals(mapOf("A" to 3, "B" to 1, "C" to 9), merged.keyCounts)
        assertEquals(5, merged.wordCounts["好"])
        assertEquals(listOf("C" to 9, "A" to 3), merged.topKeys(2))

        val trimmed = merged.trimmed(maxKeys = 1, maxWords = 1)
        assertEquals(mapOf("C" to 9), trimmed.keyCounts)
        assertEquals(mapOf("好" to 5), trimmed.wordCounts)
    }

    @Test
    fun `统计文件写入后再读回`() {
        val root = Files.createTempDirectory("typing-stats").toFile()
        val repository = TypingStatsRepository(root)
        repository.merge(
            TypingStats(
                date = "2026-05-01",
                committed = 7,
                keystrokes = 12,
                typingMs = 4_000L,
                keyCounts = mapOf("A" to 5, "空格" to 7),
                wordCounts = mapOf("折光" to 3),
            ),
        )
        repository.merge(
            TypingStats(
                date = "2026-05-01",
                committed = 3,
                keystrokes = 4,
                typingMs = 1_000L,
                keyCounts = mapOf("A" to 1),
                wordCounts = mapOf("折光" to 2),
            ),
        )

        val stats = repository.read("2026-05-01")
        assertEquals(10, stats.committed)
        assertEquals(16, stats.keystrokes)
        assertEquals(5_000L, stats.typingMs)
        assertEquals(6, stats.keyCounts["A"])
        assertEquals(7, stats.keyCounts["空格"])
        assertEquals(5, stats.wordCounts["折光"])
        assertEquals(listOf("2026-05-01"), repository.dates())

        assertTrue(repository.read("2026-05-02").isEmpty)

        repository.clear()
        assertTrue(repository.read("2026-05-01").isEmpty)
    }

    @Test
    fun `按错一个键退格再按另一个键记一次改错`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key("S", 1_000L, KeyKind.LETTER)
        session.key("⌫", 1_200L, KeyKind.DELETE)
        session.key("A", 1_400L, KeyKind.LETTER)
        val stats = session.drain().single()
        assertEquals(mapOf(KeyPair("S", "A") to 1), stats.typos)
        assertEquals(1, stats.deletes)
        assertEquals(3, stats.keystrokes)
    }

    @Test
    fun `连删或重按同一个键不算改错`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key("S", 1_000L, KeyKind.LETTER)
        session.key("D", 1_100L, KeyKind.LETTER)
        session.key("⌫", 1_200L, KeyKind.DELETE)
        session.key("⌫", 1_300L, KeyKind.DELETE)
        session.key("A", 1_400L, KeyKind.LETTER)
        session.key("⌫", 1_500L, KeyKind.DELETE)
        session.key("A", 1_600L, KeyKind.LETTER)
        session.key("⌫", 1_700L, KeyKind.DELETE)
        session.key("空格", 1_800L)
        session.key("Q", 1_900L, KeyKind.LETTER)
        val stats = session.drain().single()
        assertTrue(stats.typos.isEmpty())
        assertEquals(4, stats.deletes)
    }

    @Test
    fun `隔太久或中间上屏过不算改错`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.key("S", 1_000L, KeyKind.LETTER)
        session.key("⌫", 2_000L, KeyKind.DELETE)
        session.key("A", 1_000L + TypingStatsSession.TYPO_WINDOW_MS + 1, KeyKind.LETTER)
        session.key("W", 9_000L, KeyKind.LETTER)
        session.key("⌫", 9_100L, KeyKind.DELETE)
        session.commit("我", 9_200L)
        session.key("E", 9_300L, KeyKind.LETTER)
        val stats = session.drain().single()
        assertTrue(stats.typos.isEmpty())
        assertEquals(1, stats.commits)
    }

    @Test
    fun `落点按键量化并只留最近的一批`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.touch("a", 0f, 1f)
        repeat(TypingStats.STORE_TOUCHES_PER_KEY) { session.touch("A", 0.5f, 0.25f) }
        session.touch("B", 1.4f, -0.2f)
        val stats = session.drain().single()
        val a = stats.touches.getValue("A")
        assertEquals(TypingStats.STORE_TOUCHES_PER_KEY, a.size)
        assertEquals(TouchPoint(50, 25), a.first())
        assertEquals(listOf(TouchPoint(100, 0)), stats.touches["B"])
        val offset = stats.touchOffset("A")!!
        assertEquals(0f, offset.dx, 1e-4f)
        assertEquals(-0.25f, offset.dy, 1e-4f)
    }

    @Test
    fun `平均上屏长度与多天合计`() {
        val a = TypingStats(date = "2026-05-01", committed = 10, commits = 4, keystrokes = 20, deletes = 5)
        val b = TypingStats(date = "2026-05-02", committed = 5, commits = 1, keystrokes = 10, deletes = 1)
        assertEquals(2.5f, a.charsPerCommit)
        assertEquals(0.25f, a.deleteRatio)
        val total = TypingStats.sum(listOf(a, b))
        assertEquals("2026-05-02", total.date)
        assertEquals(15, total.committed)
        assertEquals(5, total.commits)
        assertEquals(6, total.deletes)
        assertEquals(3f, total.charsPerCommit)
    }

    @Test
    fun `新字段写入后再读回且旧文件照常读`() {
        val root = Files.createTempDirectory("typing-stats").toFile()
        val repository = TypingStatsRepository(root)
        val first = TypingStats(
            date = "2026-05-01",
            committed = 3,
            keystrokes = 6,
            deletes = 2,
            commits = 2,
            touches = mapOf("A" to listOf(TouchPoint(10, 90), TouchPoint(50, 50))),
            typos = mapOf(KeyPair("S", "A") to 2),
        )
        repository.merge(first)
        repository.merge(
            first.copy(
                touches = mapOf("A" to List(TypingStats.STORE_TOUCHES_PER_KEY) { TouchPoint(1, 2) }),
                typos = mapOf(KeyPair("S", "A") to 1, KeyPair("ABC", "DEF") to 1),
            ),
        )
        val stats = repository.read("2026-05-01")
        assertEquals(4, stats.deletes)
        assertEquals(4, stats.commits)
        assertEquals(TypingStats.STORE_TOUCHES_PER_KEY, stats.touches.getValue("A").size)
        assertTrue(stats.touches.getValue("A").all { it == TouchPoint(1, 2) })
        assertEquals(listOf(KeyPair("S", "A") to 3, KeyPair("ABC", "DEF") to 1), stats.topTypos())

        java.io.File(root, "2026-04-30.txt").writeText("committed\t5\nkeystrokes\t9\nkey\tA\t9\n")
        val old = repository.read("2026-04-30")
        assertEquals(5, old.committed)
        assertEquals(0, old.deletes)
        assertTrue(old.touches.isEmpty())
    }

    @Test
    fun `速度分档`() {
        assertEquals(TypingSpeedTier.GLIMMER, TypingSpeedTier.of(0))
        assertEquals(TypingSpeedTier.GLIMMER, TypingSpeedTier.of(19))
        assertEquals(TypingSpeedTier.FIREFLY, TypingSpeedTier.of(20))
        assertEquals(TypingSpeedTier.LIGHTNING, TypingSpeedTier.of(89))
        assertEquals(TypingSpeedTier.LIGHTSPEED, TypingSpeedTier.of(500))
        assertEquals(null, TypingSpeedTier.LIGHTSPEED.next)
    }

    @Test
    fun `语音输入计入字数与真实说话耗时换算速度且支持超过24字长句`() {
        val session = TypingStatsSession { "2026-05-01" }
        // 说话 4 秒共 20 字，松手后等云端/润色 3 秒才定稿：时长应按说话的 4 秒计而非 7 秒
        session.voiceStart(1_000L)
        session.voiceStop(5_000L)
        session.voiceCommit("今天天气真好我们下午一起去公园散散步吧！", 8_000L)
        // 第二句说话 6 秒共 30 字（超过 24 字，不能被误当成粘贴截断）
        session.voiceStart(10_000L)
        session.voiceStop(16_000L)
        session.commit(
            "语音输入本身属于真实文字输入所以长句同样需要完整计入今天字数",
            16_300L,
            trackWord = false,
            trackToday = true,
            source = CommitSource.VOICE,
        )
        val stats = session.drain().single()
        assertEquals(50, stats.committed)
        assertEquals(2, stats.commits)
        assertEquals(0, stats.keystrokes)
        assertEquals(10_000L, stats.typingMs)
        assertEquals(300, stats.charsPerMinute)
        assertTrue(stats.wordCounts.isEmpty())
    }

    @Test
    fun `语音输入仅定稿计一次且取消或隐私关闭时不计入统计`() {
        val session = TypingStatsSession { "2026-05-01" }
        // 取消的语音会话不计耗时与字数，也不污染下一轮语音计时
        session.voiceStart(1_000L)
        session.voiceStop(6_000L)
        session.voiceCancel()
        assertTrue(session.drain().isEmpty())

        // 隐私输入框或关闭今日输入时（trackToday=false）不计字数与耗时，同时清空挂起计时
        session.voiceStart(10_000L)
        session.voiceStop(15_000L)
        session.voiceCommit("密码一二三四五六", 15_200L, trackToday = false)
        assertTrue(session.drain().isEmpty())

        // 正常一次定稿后即便误重复提交空串或再次提交，也不会复用旧说话时长
        session.voiceStart(20_000L)
        session.voiceCommit("今天开心吗", 25_000L)
        session.voiceCommit("   ", 26_000L)
        val stats = session.drain().single()
        assertEquals(5, stats.committed)
        assertEquals(1, stats.commits)
        assertEquals(5_000L, stats.typingMs)
        assertEquals(60, stats.charsPerMinute)
    }

    @Test
    fun `语音会话单次耗时受上限保护且支持零起点时间戳`() {
        val session = TypingStatsSession { "2026-05-01" }
        session.voiceStart(0L)
        session.voiceCommit("你好世界", 4_000L)
        val first = session.drain().single()
        assertEquals(4, first.committed)
        assertEquals(4_000L, first.typingMs)

        session.voiceStart(10_000L)
        session.voiceCommit("长句", 10_000L + TypingStatsSession.MAX_VOICE_DURATION_MS + 90_000L)
        val clamped = session.drain().single()
        assertEquals(2, clamped.committed)
        assertEquals(TypingStatsSession.MAX_VOICE_DURATION_MS, clamped.typingMs)
    }

    @Test
    fun `剪贴板粘贴与快捷短语均不计入字数词频与输入时长`() {
        val session = TypingStatsSession { "2026-05-01" }
        // 空会话里粘贴验证码、短句和快捷短语不会创建任何统计批次
        session.commit("482916", 1_000L, trackWord = true, trackToday = true, source = CommitSource.CLIPBOARD_PASTE)
        session.commit("你好世界", 2_000L, trackWord = true, trackToday = true, source = CommitSource.CLIPBOARD_PASTE)
        session.commit("me@example.com", 3_000L, trackWord = true, trackToday = true, source = CommitSource.QUICK_PHRASE)
        assertTrue(session.drain().isEmpty())

        // 粘贴或插入快捷短语后开始真实打字，首键不应把粘贴时刻误算成有效时长，且改错追踪被打断
        session.key("S", 10_000L, KeyKind.LETTER)
        val afterFirstKey = TypingStatsSession { "2026-05-01" }.apply {
            commit("粘贴内容", 1_000L, source = CommitSource.CLIPBOARD_PASTE)
            commit("快捷短语", 1_500L, source = CommitSource.QUICK_PHRASE)
            key("A", 2_000L, KeyKind.LETTER)
        }.drain().single()
        assertEquals(0L, afterFirstKey.typingMs)
        assertEquals(0, afterFirstKey.committed)

        session.key("⌫", 10_200L, KeyKind.DELETE)
        session.commit("短剪贴板", 10_400L, source = CommitSource.CLIPBOARD_PASTE)
        session.commit("快捷短语内容", 10_600L, source = CommitSource.QUICK_PHRASE)
        session.key("A", 10_800L, KeyKind.LETTER)
        session.commit("好", 11_000L, trackWord = true, trackToday = true, source = CommitSource.TYPING)
        val stats = session.drain().single()
        assertEquals(1, stats.committed)
        assertEquals(1, stats.commits)
        assertEquals(mapOf("好" to 1), stats.wordCounts)
        assertEquals(800L, stats.typingMs)
        assertTrue(stats.typos.isEmpty())
    }
}
