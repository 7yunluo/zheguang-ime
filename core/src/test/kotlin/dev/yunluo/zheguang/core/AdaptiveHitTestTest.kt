// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdaptiveHitTestTest {

    private val density = 3f
    private val metrics: KeyboardMetrics = KeyboardMetricsCalculator.compute(
        layout = KeyboardLayouts.qwerty(showToolbar = false),
        widthPx = (411 * density).toInt(),
        heightPx = (240 * density).toInt(),
        density = density,
        posture = DevicePosture.COMPACT,
    )

    private fun keyRect(ch: Char): KeyRect =
        metrics.keys.single { it.spec.action == KeyAction.TEXT && it.spec.text.equals(ch.toString(), ignoreCase = true) }

    @Test
    fun `35 percent outer-edge safety valve protects deliberate center taps on rare letters`() {
        // 即使组字为 "zhon"（下键大概率是 g），只要用户明确点在邻键 h 的中心核内，也绝不能被语言先验抢走
        val h = keyRect('h')
        val cx = (h.left + h.right) * 0.5f
        val cy = (h.top + h.bottom) * 0.5f
        val ctx = AdaptiveHitContext(mode = HitPriorMode.PINYIN_FULL, composing = "zhon")
        val hit = metrics.hitTest(cx, cy, ctx)
        assertEquals("h", hit?.spec?.text?.lowercase())

        // 同样保护生僻键 x/v/z 的中心直击
        for (rare in listOf('x', 'v', 'z')) {
            val r = keyRect(rare)
            val hitRare = metrics.hitTest((r.left + r.right) * 0.5f, (r.top + r.bottom) * 0.5f, ctx)
            assertEquals(rare.toString(), hitRare?.spec?.text?.lowercase())
        }
    }

    @Test
    fun `disabled mode in password URL or code fields falls back to exact static geometry`() {
        val g = keyRect('g')
        val h = keyRect('h')
        // 落在 h 键靠近 g 的左边缘（u = 0.08）
        val x = h.left + h.width * 0.08f
        val y = (h.top + h.bottom) * 0.5f
        val enabledHit = metrics.hitTest(
            x,
            y,
            AdaptiveHitContext(mode = HitPriorMode.PINYIN_FULL, composing = "zhon", disabled = false),
        )
        val disabledHit = metrics.hitTest(
            x,
            y,
            AdaptiveHitContext(mode = HitPriorMode.PINYIN_FULL, composing = "zhon", disabled = true),
        )
        // 开启动态热区时在 "zhon" 后会把偏到 h 左边缘的落点智能救回 g；密码框禁用时忠实返回 h
        assertEquals(g.spec.text.lowercase(), enabledHit?.spec?.text?.lowercase())
        assertEquals(h.spec.text.lowercase(), disabledHit?.spec?.text?.lowercase())
    }

    @Test
    fun `never hijacks non-letter functional keys like space backspace or shift`() {
        val space = metrics.keys.single { it.spec.action == KeyAction.SPACE }
        val backspace = metrics.keys.single { it.spec.action == KeyAction.BACKSPACE }
        val shift = metrics.keys.single { it.spec.action == KeyAction.SHIFT }
        val ctx = AdaptiveHitContext(mode = HitPriorMode.PINYIN_FULL, composing = "zhon")

        assertEquals(KeyAction.SPACE, metrics.hitTest(space.left + 3f, space.top + 3f, ctx)?.spec?.action)
        assertEquals(KeyAction.BACKSPACE, metrics.hitTest(backspace.left + 3f, backspace.top + 3f, ctx)?.spec?.action)
        assertEquals(KeyAction.SHIFT, metrics.hitTest(shift.right - 3f, shift.top + 3f, ctx)?.spec?.action)
    }

    @Test
    fun `Bayesian shrinkage attenuates small sample counts toward zero and converges with samples`() {
        val small = KeyTouchProfile(keyOffsets = mapOf('g' to TouchOffset(dx = 0.25f, dy = 0.15f, samples = 3)))
        val (sDx, _) = small.shrunkOffset('g')
        // 3 / (3 + 15) * 0.25 = 0.0417，大幅向 0 收缩
        assertTrue(sDx < 0.06f, "Expected strong shrinkage for 3 samples, got $sDx")

        val large = KeyTouchProfile(keyOffsets = mapOf('g' to TouchOffset(dx = 0.25f, dy = 0.15f, samples = 120)))
        val (lDx, lDy) = large.shrunkOffset('g')
        // 120 / (120 + 15) * 0.25 ≈ 0.222
        assertTrue(lDx > 0.20f && lDx <= KeyTouchProfile.MAX_OFFSET_RATIO)
        assertTrue(lDy > 0.12f)

        // 极端异常偏移必须安全限幅在 MAX_OFFSET_RATIO 以内
        val extreme = KeyTouchProfile(keyOffsets = mapOf('a' to TouchOffset(dx = 0.90f, dy = -0.90f, samples = 500)))
        val (eDx, eDy) = extreme.shrunkOffset('a')
        assertTrue(abs(eDx) <= KeyTouchProfile.MAX_OFFSET_RATIO + 1e-4f)
        assertTrue(abs(eDy) <= KeyTouchProfile.MAX_OFFSET_RATIO + 1e-4f)
    }

    @Test
    fun `Pinyin and English next-letter priors strongly favor valid continuations`() {
        val afterZhon = AdaptiveHitTest.nextLetterPriors(HitPriorMode.PINYIN_FULL, "zhon")
        assertTrue(afterZhon['g' - 'a'] > afterZhon['h' - 'a'] * 5f, "g should dominate after zhon")
        assertTrue(afterZhon['g' - 'a'] > afterZhon['f' - 'a'] * 5f, "g should dominate over f after zhon")

        val afterZh = AdaptiveHitTest.nextLetterPriors(HitPriorMode.PINYIN_FULL, "zh")
        assertTrue(afterZh['a' - 'a'] > afterZh['x' - 'a'] * 4f)
        assertTrue(afterZh['u' - 'a'] > afterZh['v' - 'a'] * 4f)

        val afterQu = AdaptiveHitTest.nextLetterPriors(HitPriorMode.ENGLISH, "qu")
        assertTrue(afterQu['i' - 'a'] > afterQu['z' - 'a'] * 4f)
        assertTrue(afterQu['e' - 'a'] > afterQu['k' - 'a'] * 3f)

        val afterTh = AdaptiveHitTest.nextLetterPriors(HitPriorMode.ENGLISH, "th")
        assertTrue(afterTh['e' - 'a'] > afterTh['w' - 'a'] * 3f)
    }

    @Test
    fun `builds KeyTouchProfile directly from TypingStats`() {
        val session = TypingStatsSession { "2026-12-25" }
        repeat(30) { session.touch("G", 0.72f, 0.55f) }
        val stats = session.drain().single()
        val profile = KeyTouchProfile.fromStats(stats)
        val (dx, dy) = profile.shrunkOffset('g')
        assertTrue(dx > 0.10f, "Expected positive right drift from stats, got $dx")
        assertTrue(dy > 0.01f, "Expected slight downward drift from stats, got $dy")
    }

    @Test
    fun `synthetic thumb-bias and jitter replay benchmark proves substantial mistype reduction`() {
        // 真实日常中文拼音 + 英文语料回放（1200+ 按键）
        val pinyinTokens = listOf(
            "zhongguo", "jintian", "tianqi", "zhenhao", "women", "yiqi", "chifan", "xiexie",
            "meiwenti", "shuru", "jianpan", "zhineng", "kuaile", "gongzuo", "xuexi", "pengyou",
            "mingtian", "shangwu", "kaihui", "queding", "shijian", "dizhi", "dianhua", "haoma",
            "shouji", "diannao", "chengxu", "kaifa", "ceshi", "wangcheng", "xianzai", "kaishi",
            "zhuyi", "anquan", "yanzhengma", "kuaidi", "danhao", "feichang", "ganxie", "bangzhu",
            "huanying", "shiyong", "zheguang", "shurufa", "tiyan", "liuchang", "zhunque", "gaoxiao",
            "wanshang", "xiuxi", "zaoan", "wanan", "jiayou", "kexue", "jishu", "renmin",
            "shenghuo", "meihao", "weilai", "fazhan", "chuangxin", "sheji", "chanpin", "yonghu",
        )
        val englishTokens = listOf(
            "the", "quick", "brown", "keyboard", "smart", "typing", "should", "always",
            "understand", "your", "fingers", "without", "fighting", "against", "natural", "motion",
            "through", "thoughtful", "context", "prediction", "working", "together", "building", "something",
            "reliable", "people", "enjoy", "every", "single", "morning", "because", "accuracy",
            "matters", "when", "writing", "messages", "quickly", "during", "meetings", "around",
            "world", "design", "quality", "testing", "question", "answer", "between", "different",
            "languages", "smooth", "experience", "mobile", "screen", "touch", "gesture", "helper",
        )

        // 模拟右手拇指打字特征：左半区略向右偏 (+0.21w)，右半区略向左/下偏 (-0.17w, +0.11h) + 高斯指尖抖动
        val leftHalf = setOf('q', 'w', 'e', 'r', 't', 'a', 's', 'd', 'f', 'g', 'z', 'x', 'c', 'v')
        fun trueBias(ch: Char): Pair<Float, Float> =
            if (ch in leftHalf) 0.21f to 0.08f else -0.17f to 0.11f

        val rng = Random(20261225L)

        // 1) 历史校准集：每键采集 40 次带噪落点建立 TypingStats / KeyTouchProfile
        val calibratedOffsets = HashMap<Char, TouchOffset>(26)
        for (ch in 'a'..'z') {
            val (bx, by) = trueBias(ch)
            var sumX = 0f
            var sumY = 0f
            val n = 40
            repeat(n) {
                sumX += (bx + (rng.nextGaussian() * 0.14).toFloat())
                sumY += (by + (rng.nextGaussian() * 0.12).toFloat())
            }
            calibratedOffsets[ch] = TouchOffset(sumX / n, sumY / n, n)
        }
        val profile = KeyTouchProfile(keyOffsets = calibratedOffsets)

        data class BenchScore(var total: Int = 0, var staticHits: Int = 0, var offsetOnlyHits: Int = 0, var lmOnlyHits: Int = 0, var adaptiveHits: Int = 0)

        fun runCorpus(tokens: List<String>, mode: HitPriorMode): BenchScore {
            val score = BenchScore()
            repeat(3) {
                for (token in tokens) {
                    val composing = StringBuilder()
                    for (intended in token) {
                        val rect = keyRect(intended)
                        val (bx, by) = trueBias(intended)
                        val jitterX = (rng.nextGaussian() * 0.23).toFloat()
                        val jitterY = (rng.nextGaussian() * 0.20).toFloat()
                        val tapX = (rect.left + rect.right) * 0.5f + (bx + jitterX) * rect.width
                        val tapY = (rect.top + rect.bottom) * 0.5f + (by + jitterY) * rect.height
                        val prefix = composing.toString()

                        val staticHit = metrics.hitTest(tapX, tapY)?.spec?.text?.lowercase()
                        val offsetOnlyHit = metrics.hitTest(
                            tapX,
                            tapY,
                            AdaptiveHitContext(mode = HitPriorMode.NONE, touchProfile = profile),
                        )?.spec?.text?.lowercase()
                        val lmOnlyHit = metrics.hitTest(
                            tapX,
                            tapY,
                            AdaptiveHitContext(mode = mode, composing = prefix, touchProfile = KeyTouchProfile.EMPTY),
                        )?.spec?.text?.lowercase()
                        val adaptiveHit = metrics.hitTest(
                            tapX,
                            tapY,
                            AdaptiveHitContext(mode = mode, composing = prefix, touchProfile = profile),
                        )?.spec?.text?.lowercase()

                        score.total++
                        val expected = intended.toString()
                        if (staticHit == expected) score.staticHits++
                        if (offsetOnlyHit == expected) score.offsetOnlyHits++
                        if (lmOnlyHit == expected) score.lmOnlyHits++
                        if (adaptiveHit == expected) score.adaptiveHits++

                        composing.append(intended)
                    }
                }
            }
            return score
        }

        val zh = runCorpus(pinyinTokens, HitPriorMode.PINYIN_FULL)
        val en = runCorpus(englishTokens, HitPriorMode.ENGLISH)

        val totalKeys = zh.total + en.total
        val beforeAcc = (zh.staticHits + en.staticHits) * 100.0 / totalKeys
        val offsetAcc = (zh.offsetOnlyHits + en.offsetOnlyHits) * 100.0 / totalKeys
        val lmAcc = (zh.lmOnlyHits + en.lmOnlyHits) * 100.0 / totalKeys
        val afterAcc = (zh.adaptiveHits + en.adaptiveHits) * 100.0 / totalKeys
        val beforeErr = totalKeys - (zh.staticHits + en.staticHits)
        val afterErr = totalKeys - (zh.adaptiveHits + en.adaptiveHits)
        val errReduction = (beforeErr - afterErr) * 100.0 / beforeErr.coerceAtLeast(1)

        println(
            "[AdaptiveHitTest Benchmark] total=$totalKeys | " +
                "ZH: ${"%.2f".format(zh.staticHits * 100.0 / zh.total)}% -> ${"%.2f".format(zh.adaptiveHits * 100.0 / zh.total)}% | " +
                "EN: ${"%.2f".format(en.staticHits * 100.0 / en.total)}% -> ${"%.2f".format(en.adaptiveHits * 100.0 / en.total)}% | " +
                "ALL: static=${"%.2f".format(beforeAcc)}% offsetOnly=${"%.2f".format(offsetAcc)}% " +
                "lmOnly=${"%.2f".format(lmAcc)}% combined=${"%.2f".format(afterAcc)}% " +
                "(mistype reduction=${"%.1f".format(errReduction)}%)",
        )

        assertTrue(totalKeys >= 2000, "Benchmark should replay >= 2000 keystrokes")
        assertTrue(zh.adaptiveHits > zh.staticHits, "Chinese adaptive accuracy must beat static")
        assertTrue(en.adaptiveHits > en.staticHits, "English adaptive accuracy must beat static")
        assertTrue(lmAcc > beforeAcc, "LM prior alone must improve accuracy")
        assertTrue(offsetAcc > beforeAcc, "Personal offset alone must improve accuracy")
        assertTrue(afterAcc > offsetAcc && afterAcc > lmAcc, "Combined MAP must beat each single channel")
        assertTrue(errReduction >= 35.0, "Expected >=35% mistype reduction, got ${"%.1f".format(errReduction)}%")

        // 零偏置精准敲击（无拇指漂移）不得出现精度退化
        var centeredTotal = 0
        var centeredStatic = 0
        var centeredAdaptive = 0
        for (token in pinyinTokens.take(20)) {
            val comp = StringBuilder()
            for (intended in token) {
                val rect = keyRect(intended)
                val x = (rect.left + rect.right) * 0.5f + (rng.nextGaussian() * 0.08).toFloat() * rect.width
                val y = (rect.top + rect.bottom) * 0.5f + (rng.nextGaussian() * 0.08).toFloat() * rect.height
                centeredTotal++
                if (metrics.hitTest(x, y)?.spec?.text?.lowercase() == intended.toString()) centeredStatic++
                if (metrics.hitTest(x, y, AdaptiveHitContext(HitPriorMode.PINYIN_FULL, comp.toString()))?.spec?.text?.lowercase() == intended.toString()) {
                    centeredAdaptive++
                }
                comp.append(intended)
            }
        }
        assertNotNull(centeredTotal)
        assertTrue(centeredAdaptive >= centeredStatic, "No regression allowed on centered taps")
    }
}
