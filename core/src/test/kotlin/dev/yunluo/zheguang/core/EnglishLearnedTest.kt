// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnglishLearnedTest {

    @Test
    fun `isPureEnglish accepts pure ASCII letters of length 2 to 48 only`() {
        assertTrue(EnglishLearned.isPureEnglish("AI"))
        assertTrue(EnglishLearned.isPureEnglish("Antigravity"))
        assertTrue(EnglishLearned.isPureEnglish("iPhone"))
        assertTrue(EnglishLearned.isPureEnglish("a".repeat(48)))
        assertFalse(EnglishLearned.isPureEnglish(""))
        assertFalse(EnglishLearned.isPureEnglish("a"))
        assertFalse(EnglishLearned.isPureEnglish("a".repeat(49)))
        assertFalse(EnglishLearned.isPureEnglish("GPT4"))
        assertFalse(EnglishLearned.isPureEnglish("don't"))
        assertFalse(EnglishLearned.isPureEnglish("foo_bar"))
        assertFalse(EnglishLearned.isPureEnglish("看go"))
    }

    @Test
    fun `record preserves case and ranks by exact match then count then recency`() {
        var entries = emptyList<EnglishLearned.Entry>()
        entries = EnglishLearned.record(entries, "Antigravity")
        entries = EnglishLearned.record(entries, "antigram")
        entries = EnglishLearned.record(entries, "Antigravity")
        entries = EnglishLearned.record(entries, "anti")

        assertEquals(listOf("anti", "Antigravity", "antigram"), EnglishLearned.candidates(entries, "anti"))
        assertEquals(listOf("Antigravity", "antigram"), EnglishLearned.candidates(entries, "antig"))
        assertEquals(listOf("Antigravity"), EnglishLearned.candidates(entries, "ANTIGRAV"))
    }

    @Test
    fun `deduplicates casing by higher count then recency`() {
        var entries = emptyList<EnglishLearned.Entry>()
        entries = EnglishLearned.record(entries, "Hello")
        assertEquals(listOf("Hello"), EnglishLearned.candidates(entries, "hel"))

        // 同次数时最近打过的小写 hello 胜出
        entries = EnglishLearned.record(entries, "hello")
        assertEquals(listOf("hello"), EnglishLearned.candidates(entries, "hel"))

        // 再打两次 Hello，次数胜出
        entries = EnglishLearned.record(entries, "Hello")
        entries = EnglishLearned.record(entries, "Hello")
        assertEquals(listOf("Hello"), EnglishLearned.candidates(entries, "hel"))
    }

    @Test
    fun `parse and encode roundtrip cleanly and skip invalid lines`() {
        val raw = """
            # comment
            Antigravity	3
            iPhone	2
            bad123	5
            a	10
            ZheGuang
        """.trimIndent()
        val parsed = EnglishLearned.parse(raw)
        assertEquals(
            listOf(
                EnglishLearned.Entry("Antigravity", 3),
                EnglishLearned.Entry("iPhone", 2),
                EnglishLearned.Entry("ZheGuang", 1),
            ),
            parsed,
        )
        assertEquals(parsed, EnglishLearned.parse(EnglishLearned.encode(parsed)))
    }

    @Test
    fun `remove deletes exact word and nineKeyCandidates matches T9 digits`() {
        var entries = emptyList<EnglishLearned.Entry>()
        entries = EnglishLearned.record(entries, "GitHub")
        entries = EnglishLearned.record(entries, "AI")
        assertTrue(EnglishLearned.contains(entries, "GitHub"))
        // github -> 448482
        assertEquals(listOf("GitHub"), EnglishLearned.nineKeyCandidates(entries, "448482"))
        // 不足 3 位数字不出
        assertEquals(emptyList(), EnglishLearned.nineKeyCandidates(entries, "24"))

        entries = EnglishLearned.remove(entries, "GitHub")
        assertFalse(EnglishLearned.contains(entries, "GitHub"))
        assertEquals(emptyList(), EnglishLearned.nineKeyCandidates(entries, "448482"))
    }

    @Test
    fun `mergeWordModeCandidates puts learned first and preserves case`() {
        // 前缀补全：学过的词排在静态词表前面，按小写去重
        assertEquals(
            listOf("Antigravity", "antidote", "antique"),
            EnglishLearned.mergeWordModeCandidates(
                input = "anti",
                learned = listOf("Antigravity"),
                staticMatches = listOf("antidote", "antigravity", "antique"),
                limit = 10,
            ),
        )
        // 整词命中：学过的大小写排第一，静态小写保留在第二方便需要小写时选
        assertEquals(
            listOf("iPhone", "iphone", "iphones"),
            EnglishLearned.mergeWordModeCandidates(
                input = "iphone",
                learned = listOf("iPhone"),
                staticMatches = listOf("iphone", "iphones"),
                limit = 10,
            ),
        )
        // 全大写输入跟着转大写
        assertEquals(
            listOf("ANTIGRAVITY"),
            EnglishLearned.mergeWordModeCandidates(
                input = "ANTI",
                learned = listOf("Antigravity"),
                staticMatches = emptyList(),
                limit = 10,
            ),
        )
        // 首字母大写保留词内大小写
        assertEquals(
            listOf("GitHub"),
            EnglishLearned.mergeWordModeCandidates(
                input = "Gith",
                learned = listOf("GitHub"),
                staticMatches = emptyList(),
                limit = 10,
            ),
        )
    }

    @Test
    fun `DirectTracker handles Shift leading letter, letter mode, and poisons identifiers`() {
        val tracker = EnglishLearned.DirectTracker()
        // 中文下先按 Shift+A，再打 ntigravity 按回车
        assertNull(tracker.onText("A"))
        assertEquals("Antigravity", tracker.consumeWithRaw("ntigravity"))

        // 英文字母模式逐键上屏遇空格结算
        assertNull(tracker.onText("Z"))
        assertNull(tracker.onText("h"))
        assertNull(tracker.onText("e"))
        assertNull(tracker.onText("G"))
        assertNull(tracker.onText("u"))
        assertNull(tracker.onText("a"))
        assertNull(tracker.onText("n"))
        assertNull(tracker.onText("g"))
        assertEquals("ZheGuang", tracker.onText(" "))

        // 带数字或下划线的标识符不拆出来误学
        assertNull(tracker.onText("f"))
        assertNull(tracker.onText("o"))
        assertNull(tracker.onText("o"))
        assertNull(tracker.onText("1"))
        assertNull(tracker.onText(" "))

        assertNull(tracker.onText("b"))
        assertNull(tracker.onText("a"))
        assertNull(tracker.onText("r"))
        assertNull(tracker.onText("_"))
        assertNull(tracker.onText("x"))
        assertNull(tracker.onText(" "))

        // 退格支持
        assertNull(tracker.onText("A"))
        assertNull(tracker.onText("P"))
        assertNull(tracker.onText("X"))
        tracker.onBackspace()
        assertNull(tracker.onText("I"))
        assertEquals("API", tracker.flush())
    }

    @Test
    fun `isSafeTechToken 接纳常见技术词并拦截密钥哈希，matchTechOrAcronym 支持缩写召回`() {
        for (valid in listOf("GPT-4", "C++", "C#", "Node.js", "k8s", "v2.0", "user_id", "5G", "iPhone16", "gRPC")) {
            assertTrue(EnglishLearned.isSafeTechToken(valid), "应接受技术词: $valid")
        }
        for (secret in listOf("a1b2c3d4e5f6", "sk" + "-9xK2mP7qL4nR8vW1zA3bC5dE", "Ab3Cd5Ef7Gh9", "order12345678", "999999", "foo..bar")) {
            assertFalse(EnglishLearned.isSafeTechToken(secret), "应拦截疑似密钥/哈希/非法串: $secret")
        }

        var entries = emptyList<EnglishLearned.Entry>()
        entries = EnglishLearned.recordTechToken(entries, "GitHub")
        entries = EnglishLearned.recordTechToken(entries, "ChatGPT")
        entries = EnglishLearned.recordTechToken(entries, "GPT-4")
        assertTrue("GitHub" in EnglishLearned.matchTechOrAcronym(entries, "gh"))
        assertTrue("ChatGPT" in EnglishLearned.matchTechOrAcronym(entries, "cgpt"))
        assertEquals(listOf("GPT-4"), EnglishLearned.matchTechOrAcronym(entries, "gpt-"))
    }
}
