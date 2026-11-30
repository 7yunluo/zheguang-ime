// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AnalyzedGlideTrail
import dev.yunluo.zheguang.core.DevicePosture
import dev.yunluo.zheguang.core.GlideKey
import dev.yunluo.zheguang.core.GlidePoint
import dev.yunluo.zheguang.core.GlideTrail
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GlideDecodersTest {

    private val qwertyKeys: List<GlideKey> by lazy {
        val metrics = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.qwerty(showToolbar = false),
            widthPx = 1080,
            heightPx = 840,
            density = 3f,
            posture = DevicePosture.COMPACT,
        )
        GlideTrail.letterKeys(metrics)
    }

    private val nineKeys: List<GlideKey> by lazy {
        val metrics = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.nineKey(showToolbar = false),
            widthPx = 1080,
            heightPx = 840,
            density = 3f,
            posture = DevicePosture.COMPACT,
        )
        GlideTrail.nineKeys(metrics)
    }

    private fun trailFor(keys: List<GlideKey>, sequence: String, jitterPx: Float = 0f): AnalyzedGlideTrail {
        val collapsed = EnglishGlideDecoder.collapseRepeats(sequence)
        val byChar = keys.associateBy { it.code }
        val waypoints = collapsed.map { byChar.getValue(it) }
        val points = ArrayList<GlidePoint>()
        var time = 100L
        for (i in 0 until waypoints.lastIndex) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            val steps = 10
            for (s in 0 until steps) {
                val t = s.toFloat() / steps
                val offset = kotlin.math.sin(Math.PI * t).toFloat() * jitterPx
                points.add(
                    GlidePoint(
                        x = a.centerX + (b.centerX - a.centerX) * t + offset,
                        y = a.centerY + (b.centerY - a.centerY) * t - offset * 0.5f,
                        timeMs = time,
                    ),
                )
                time += 12L
            }
        }
        val last = waypoints.last()
        points.add(GlidePoint(last.centerX, last.centerY, time))
        return assertNotNull(GlideTrail.analyze(points, keys))
    }

    @Test
    fun `EnglishGlideDecoder decodes single and double-letter words accurately`() {
        val dict = EnglishDictionary.shared

        val worldTrail = trailFor(qwertyKeys, "world", jitterPx = 4f)
        val worldCands = EnglishGlideDecoder.decode(worldTrail, dict)
        assertTrue(worldCands.isNotEmpty())
        assertEquals("world", worldCands.first(), "world 应排第一，实际: $worldCands")

        // hello 含双字母 ll，滑行轨迹等价于 helo
        val helloTrail = trailFor(qwertyKeys, "hello", jitterPx = 4f)
        val helloCands = EnglishGlideDecoder.decode(helloTrail, dict)
        assertTrue("hello" in helloCands.take(2), "hello 应在前两名，实际: $helloCands")

        val aboutTrail = trailFor(qwertyKeys, "about", jitterPx = 4f)
        val aboutCands = EnglishGlideDecoder.decode(aboutTrail, dict)
        assertEquals("about", aboutCands.first(), "about 应排第一，实际: $aboutCands")
    }

    @Test
    fun `PinyinGlideDecoder decodes single and multi-syllable full pinyin`() {
        val weights = mapOf(
            "zhong" to 120_000,
            "women" to 470_000,
            "zhongguo" to 380_000,
            "nihao" to 260_000,
            "xianzai" to 310_000,
        )

        val zhongTrail = trailFor(qwertyKeys, "zhong", jitterPx = 3f)
        val zhongVariants = PinyinGlideDecoder.decode(zhongTrail, weightOf = { weights[it] ?: 0 })
        assertTrue(zhongVariants.isNotEmpty())
        assertEquals("zhong", zhongVariants.first().input, "zhong 应排第一: $zhongVariants")

        val womenTrail = trailFor(qwertyKeys, "women", jitterPx = 3f)
        val womenVariants = PinyinGlideDecoder.decode(womenTrail, weightOf = { weights[it] ?: 0 })
        assertTrue(womenVariants.isNotEmpty())
        assertEquals("women", womenVariants.first().input, "women 应排第一: $womenVariants")

        // zhongguo 跨音节同字母叠键 g+g，轨迹只经过 g 一次
        val zgTrail = trailFor(qwertyKeys, "zhongguo", jitterPx = 3f)
        val zgVariants = PinyinGlideDecoder.decode(zgTrail, weightOf = { weights[it] ?: 0 })
        assertTrue("zhongguo" in zgVariants.take(2).map { it.input }, "zhongguo 应在前两名: $zgVariants")

        // 即使词频表未加载（weightOf 全返回 0），纯靠几何 + SyllableBigram 也能准确解码
        val nihaoTrail = trailFor(qwertyKeys, "nihao", jitterPx = 3f)
        val nihaoNoWeight = PinyinGlideDecoder.decode(nihaoTrail)
        assertEquals("nihao", nihaoNoWeight.first().input, "无词频表时 nihao 应排第一: $nihaoNoWeight")

        // 实时滑行中的未完成音节前缀（如滑到 woshiq，末尾 q 是未打完音节的声母）
        val woshiWeights = mapOf("woshi" to 320_000)
        val woshiqTrail = trailFor(qwertyKeys, "woshiq", jitterPx = 3f)
        val woshiqVariants = PinyinGlideDecoder.decode(woshiqTrail, weightOf = { woshiWeights[it] ?: 0 })
        assertEquals("woshiq", woshiqVariants.first().input, "实时滑到 q 时应保留未完前缀 woshiq: $woshiqVariants")

        // 多词长句连续滑行（今天天气如何 jintian + tianqi + ruhe）
        val sentenceWeights = mapOf(
            "jintian" to 420_000,
            "tianqi" to 310_000,
            "ruhe" to 280_000,
        )
        val sentenceTrail = trailFor(qwertyKeys, "jintiantianqiruhe", jitterPx = 2f)
        val sentenceVariants = PinyinGlideDecoder.decode(sentenceTrail, weightOf = { sentenceWeights[it] ?: 0 })
        assertTrue(
            "jintiantianqiruhe" in sentenceVariants.take(2).map { it.input },
            "长句滑行应解出 jintiantianqiruhe: $sentenceVariants",
        )
    }

    @Test
    fun `DoublePinyinGlideDecoder decodes Xiaohe and Ziranma schemes`() {
        val weights = mapOf(
            "women" to 470_000,
            "zhongguo" to 380_000,
            "chifan" to 150_000,
        )
        // 小鹤双拼：women -> womf, zhongguo -> vsgo, chifan -> iifj (含同键双击 ii)
        val womfTrail = trailFor(qwertyKeys, "womf", jitterPx = 3f)
        val womfVariants = DoublePinyinGlideDecoder.decode(
            womfTrail,
            DoublePinyinScheme.XIAOHE,
            weightOf = { weights[it] ?: 0 },
        )
        assertTrue(womfVariants.isNotEmpty())
        assertEquals("womf", womfVariants.first().input, "womf 应排第一: $womfVariants")

        val iifjTrail = trailFor(qwertyKeys, "iifj", jitterPx = 3f)
        val iifjVariants = DoublePinyinGlideDecoder.decode(
            iifjTrail,
            DoublePinyinScheme.XIAOHE,
            weightOf = { weights[it] ?: 0 },
        )
        assertTrue("iifj" in iifjVariants.take(2).map { it.input }, "iifj(吃饭) 应被解码出: $iifjVariants")

        // 自然码双拼：zhongguo -> vsgo
        val vsgoTrail = trailFor(qwertyKeys, "vsgo", jitterPx = 3f)
        val vsgoVariants = DoublePinyinGlideDecoder.decode(
            vsgoTrail,
            DoublePinyinScheme.ZIRANMA,
            weightOf = { weights[it] ?: 0 },
        )
        assertEquals("vsgo", vsgoVariants.first().input, "自然码 vsgo 应排第一: $vsgoVariants")
    }

    @Test
    fun `NineKeyGlideDecoder decodes 9-key digit sequences with internal and boundary repeats`() {
        val weights = mapOf(
            "zhong" to 120_000,
            "women" to 470_000,
            "nihao" to 260_000,
        )
        // zhong -> 94664 (内部 66 同键)
        val zhongTrail = trailFor(nineKeys, "94664", jitterPx = 3f)
        val zhongVariants = NineKeyGlideDecoder.decode(zhongTrail, weightOf = { weights[it] ?: 0 })
        assertTrue("94664" in zhongVariants.take(2).map { it.input }, "94664(zhong) 应在前两名: $zhongVariants")

        // women -> 96636 (跨音节 6+6 同键)
        val womenTrail = trailFor(nineKeys, "96636", jitterPx = 3f)
        val womenVariants = NineKeyGlideDecoder.decode(womenTrail, weightOf = { weights[it] ?: 0 })
        assertTrue("96636" in womenVariants.take(2).map { it.input }, "96636(women) 应在前两名: $womenVariants")

        // nihao -> 64426 (跨音节 4+4 同键)
        val nihaoTrail = trailFor(nineKeys, "64426", jitterPx = 3f)
        val nihaoVariants = NineKeyGlideDecoder.decode(nihaoTrail, weightOf = { weights[it] ?: 0 })
        assertTrue("64426" in nihaoVariants.take(2).map { it.input }, "64426(nihao) 应在前两名: $nihaoVariants")
    }

    @Test
    fun `EnglishGlideDecoder decodes learned OOV words and preserves learned case`() {
        val dict = EnglishDictionary.shared
        val learned = listOf("ZheGuang" to 3, "iPhone" to 2)

        // ZheGuang 不在静态英文词表里，学过之后滑行应命中并保留大小写
        val zgTrail = trailFor(qwertyKeys, "zheguang", jitterPx = 3f)
        val zgCands = EnglishGlideDecoder.decode(zgTrail, dict, learnedWords = learned)
        assertEquals("ZheGuang", zgCands.firstOrNull(), "ZheGuang 应排第一，实际: $zgCands")

        // iPhone 在静态词表里是小写 iphone，学过之后应保留大小写 iPhone
        val iphoneTrail = trailFor(qwertyKeys, "iphone", jitterPx = 3f)
        val iphoneCands = EnglishGlideDecoder.decode(iphoneTrail, dict, learnedWords = learned)
        assertTrue("iPhone" in iphoneCands.take(2), "iPhone 应在前两名，实际: $iphoneCands")
    }
}
