// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VoiceDisfluencyCleanTest {

    @Test
    fun `移除句首与句中犹豫填充词同时保护实义用法和句尾语气词`() {
        val r1 = VoiceDisfluencyClean.clean("嗯，那个，今天下午开会")
        assertEquals("今天下午开会", r1.text)
        assertTrue(r1.repaired)
        assertTrue(r1.removedFillers >= 2)

        val r2 = VoiceDisfluencyClean.clean("今天，嗯，天气真不错")
        assertEquals("今天，天气真不错", r2.text)
        assertTrue(r2.repaired)

        val r3 = VoiceDisfluencyClean.clean("就是说，我们先改一下配置")
        assertEquals("我们先改一下配置", r3.text)
        assertTrue(r3.repaired)

        val r4 = VoiceDisfluencyClean.clean("明天，那个，然后呢，下午三点见吧")
        assertEquals("明天，下午三点见吧", r4.text)
        assertTrue(r4.repaired)

        val r5 = VoiceDisfluencyClean.clean("其实呢，这个方案挺合适的")
        assertEquals("这个方案挺合适的", r5.text)
        assertTrue(r5.repaired)

        // 严格保护实义「那个」「就是」「然后呢」以及单独的「嗯。」与句尾语气词
        for (safe in listOf(
            "那个人很有耐心",
            "那个方案我觉得不错",
            "就是它害我加班",
            "嗯。",
            "好的吧",
            "真的吗呢",
            "然后呢？",
        )) {
            val res = VoiceDisfluencyClean.clean(safe)
            assertEquals(safe, res.text, "不应误删正常语义：$safe")
            assertFalse(res.repaired)
        }
    }

    @Test
    fun `折叠结巴重复同时严格保护 AA、AABB 与 ABAB 合法叠词`() {
        val s1 = VoiceDisfluencyClean.clean("我想我想去吃饭")
        assertEquals("我想去吃饭", s1.text)
        assertTrue(s1.repaired)

        val s2 = VoiceDisfluencyClean.clean("这个这个方案可以")
        assertEquals("这个方案可以", s2.text)
        assertTrue(s2.repaired)

        val s3 = VoiceDisfluencyClean.clean("我我我觉得没问题")
        assertEquals("我觉得没问题", s3.text)
        assertTrue(s3.repaired)

        val s4 = VoiceDisfluencyClean.clean("我们，我们一起出发")
        assertEquals("我们一起出发", s4.text)
        assertTrue(s4.repaired)

        for (redup in listOf(
            "慢慢走别着急",
            "看看书好好学习",
            "试试看天天向上",
            "刚刚好往往如此",
            "大家开开心心高高兴兴",
            "咱们商量商量研究研究",
            "妈妈谢谢你哈哈",
        )) {
            val res = VoiceDisfluencyClean.clean(redup)
            assertEquals(redup, res.text, "不应误删合法叠词：$redup")
            assertFalse(res.repaired)
        }
    }

    @Test
    fun `保守自我纠正状态机修复时间数量与实体改口并免疫正常否定句`() {
        val c1 = VoiceDisfluencyClean.clean("明天，不对，后天三点半")
        assertEquals("后天三点半", c1.text)
        assertTrue(c1.repaired)
        assertEquals(1, c1.selfRepairs)

        val c2 = VoiceDisfluencyClean.clean("买三个，不是，五个")
        assertEquals("买五个", c2.text)
        assertTrue(c2.repaired)

        val c3 = VoiceDisfluencyClean.clean("发给张三，改成李四")
        assertEquals("发给李四", c3.text)
        assertTrue(c3.repaired)

        val c4 = VoiceDisfluencyClean.clean("下午3点，说错了，4点半开会")
        assertEquals("下午4点半开会", c4.text)
        assertTrue(c4.repaired)

        val c5 = VoiceDisfluencyClean.clean("明天开会，改成后天")
        assertEquals("后天开会", c5.text)
        assertTrue(c5.repaired)

        val c6 = VoiceDisfluencyClean.clean("用微信，不对，用飞书发给他")
        assertEquals("用飞书发给他", c6.text)
        assertTrue(c6.repaired)

        // 正常否定句 / 含「不对」「不是」「改成」的合法句子必须 100% 原样不动
        for (normal in listOf(
            "这不是我的错",
            "不是我的错",
            "今天感觉不太对劲",
            "我觉得他不对劲",
            "他不是老师",
            "改成这样不太好",
            "我不是那个意思",
            "这不对吧",
        )) {
            val res = VoiceDisfluencyClean.clean(normal)
            assertEquals(normal, res.text, "不应误改正常语句：$normal")
            assertFalse(res.repaired)
        }
    }
}
