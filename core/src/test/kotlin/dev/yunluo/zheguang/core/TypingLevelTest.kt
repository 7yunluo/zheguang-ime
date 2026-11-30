// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypingLevelTest {

    @Test
    fun `没打过字从第一级零进度起步`() {
        val progress = TypingLevel.of(0)
        assertEquals(TypingLevel.entries.first(), progress.level)
        assertEquals(1, progress.level.number)
        assertEquals(0, progress.intoLevel)
        assertEquals(TypingLevel.entries[1], progress.next)
        assertEquals(0f, progress.progress)
    }

    @Test
    fun `刚够门槛就升到下一级`() {
        val target = TypingLevel.entries[7]
        val progress = TypingLevel.of(target.startChars)
        assertEquals(target, progress.level)
        assertEquals(0, progress.intoLevel)
        assertEquals(target.next!!.startChars - target.startChars, progress.span)
        assertEquals(progress.span, progress.toNext)
    }

    @Test
    fun `差一个字就停在上一级且只剩一个字`() {
        val target = TypingLevel.entries[10]
        val progress = TypingLevel.of(target.startChars - 1)
        assertEquals(TypingLevel.entries[9], progress.level)
        assertEquals(1, progress.toNext)
        assertTrue(progress.progress < 1f)
    }

    @Test
    fun `进度按这一级的跨度算`() {
        val target = TypingLevel.entries[12]
        val span = target.next!!.startChars - target.startChars
        val progress = TypingLevel.of(target.startChars + span / 2)
        assertEquals(target, progress.level)
        assertEquals(0.5f, progress.progress, 0.01f)
    }

    @Test
    fun `满级后进度停在满格`() {
        val progress = TypingLevel.of(TypingLevel.highest.startChars * 3)
        assertEquals(TypingLevel.highest, progress.level)
        assertTrue(progress.isMax)
        assertNull(progress.next)
        assertEquals(1f, progress.progress)
        assertEquals(0, progress.toNext)
    }

    @Test
    fun `等级门槛逐级抬高且每一级涨得比上一级多`() {
        val starts = TypingLevel.entries.map { it.startChars }
        assertEquals(starts.sorted(), starts)
        assertEquals(starts.distinct().size, starts.size)
        assertEquals(0, starts.first())
        val steps = starts.zipWithNext { a, b -> b - a }
        steps.zipWithNext { a, b -> assertTrue(b > a, "升级所需字数要一级比一级多：$steps") }
    }

    @Test
    fun `等级数够多且满级不至于一年就打穿`() {
        assertTrue(TypingLevel.entries.size >= 40)
        assertTrue(TypingLevel.highest.startChars >= 1_500_000)
    }

    @Test
    fun `一万四的字数只到五级上下`() {
        val number = TypingLevel.of(14_495).level.number
        assertTrue(number in 4..6, "一万四该是四到六级，实际 $number")
    }

    @Test
    fun `第二级就得实打实打上几百字`() {
        assertTrue(TypingLevel.charsFor(2) >= 500, "第二级门槛太低：${TypingLevel.charsFor(2)}")
    }

    @Test
    fun `累计字数跨天求和`() {
        val root = Files.createTempDirectory("typing-level").toFile()
        try {
            val repository = TypingStatsRepository(root)
            repository.merge(TypingStats(date = "2026-05-01", committed = 120, keystrokes = 300))
            repository.merge(TypingStats(date = "2026-05-02", committed = 80, keystrokes = 200))
            assertEquals(200, repository.totalCommitted())
        } finally {
            root.deleteRecursively()
        }
    }
}
