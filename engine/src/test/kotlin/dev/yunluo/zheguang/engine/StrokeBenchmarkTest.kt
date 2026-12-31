// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.StrokeCompositionState
import dev.yunluo.zheguang.core.StrokeRadicals
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 笔画输入法独立量化基准评测与阶段 3 硬门禁测试。
 *
 * 直接驱动真实 [StrokeEngine]、[StrokeContextBooster]、[StrokeUserHistory] 与 [StrokeRadicals]，
 * 以独立字频表 `/hanzi_frequency.tsv.gz` 逐项验证效率、生僻字倒挂清零、容错、通配符、上下文提权、
 * 部首省键增益、分页与过滤正确性、并发安全及性能红线。
 *
 * 运行时传入 `-Dstroke.eval.dump=<路径>` 可同步导出 JSON 供 `eval/eval_stroke.py --engine-json` 交叉校核。
 */
class StrokeBenchmarkTest {

    private data class FreqChar(val char: String, val weight: Int, val rank: Int)

    private fun loadHanziFrequency(): List<FreqChar> {
        val stream = StrokeBenchmarkTest::class.java.getResourceAsStream("/hanzi_frequency.tsv.gz")
            ?: error("缺少资源 /hanzi_frequency.tsv.gz")
        val raw = ArrayList<Pair<String, Int>>(8500)
        stream.use { s ->
            GZIPInputStream(s).use { gz ->
                BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).useLines { lines ->
                    for (line in lines) {
                        val tab = line.indexOf('\t')
                        if (tab <= 0) continue
                        val ch = line.substring(0, tab)
                        if (ch.codePointCount(0, ch.length) != 1) continue
                        val w = line.substring(tab + 1).trim().toIntOrNull() ?: continue
                        raw.add(ch to w)
                    }
                }
            }
        }
        raw.sortWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
        return raw.mapIndexed { idx, (ch, w) -> FreqChar(ch, w, idx + 1) }
    }

    private fun isExtOrSupp(word: String): Boolean {
        if (word.isEmpty()) return false
        val cp = word.codePointAt(0)
        return cp in 0x3400..0x4DBF || cp >= 0x20000
    }

    private fun classify(word: String, freqRank: Map<String, Int>): String {
        if (isExtOrSupp(word)) return "ext_a"
        val r = freqRank[word]
        return when {
            r != null && r <= 3500 -> "top3500"
            r != null && r <= 6500 -> "mid"
            else -> "rare"
        }
    }

    private fun strokesNeeded(
        engine: StrokeEngine,
        ch: String,
        code: String,
        topK: Int,
        cache: MutableMap<String, List<String>>,
    ): Int? {
        for (len in 1..code.length) {
            val prefix = code.substring(0, len)
            val cands = cache.getOrPut(prefix) { engine.candidates(prefix, limit = 32) }
            val limit = minOf(topK, cands.size)
            for (i in 0 until limit) {
                if (cands[i] == ch) return len
            }
        }
        return null
    }

    @Test
    fun `全量效率与生僻字倒挂及红线硬门禁`() {
        val engine = StrokeEngine.shared
        assertTrue(engine.isAvailable, "StrokeEngine 应成功加载 /stroke_dict.tsv.gz")

        val hf = loadHanziFrequency()
        val freqRank = HashMap<String, Int>(hf.size * 2)
        val freqWeight = HashMap<String, Int>(hf.size * 2)
        for (item in hf) {
            freqRank[item.char] = item.rank
            freqWeight[item.char] = item.weight
        }

        // 1. Top-3500 覆盖率、必补回字与全 BMP 20,992 零漏字硬门禁
        val top3500 = hf.take(3500)
        val covered3500 = top3500.count { engine.containsChar(it.char) }
        val covPct = 100.0 * covered3500 / top3500.size
        assertTrue(covPct >= 99.9, "Top-3500 覆盖率 $covPct% ($covered3500/3500) < 99.9%")
        for (ch in listOf("乾", "於", "徵", "夥", "吒")) {
            assertTrue(engine.containsChar(ch), "缺失必补回字：$ch")
        }
        var bmpCovered = 0
        for (cp in 0x4E00..0x9FFF) {
            if (engine.containsChar(cp.toChar().toString())) bmpCovered++
        }
        assertTrue(bmpCovered >= 20_992, "全 BMP 汉字覆盖不足：$bmpCovered < 20992")
        for (ch in BMP_22_PROBES) {
            assertTrue(engine.containsChar(ch), "全 BMP/粤语/繁体抽检字缺失：$ch")
        }

        // 2. 单键红线：z 不得由 乙/〇 霸占首位，h 首选 一
        val queryCache = HashMap<String, List<String>>(16384)
        val zTop10 = engine.candidates("z", limit = 10)
        assertTrue(zTop10.isNotEmpty())
        assertTrue(zTop10.first() != "乙" && zTop10.first() != "〇", "单按 z 首位被抢占：$zTop10")
        assertEquals("一", engine.candidates("h", limit = 5).first())

        // 3. Top-500 / Top-1500 / Top-3500 效率指标
        data class TierMetrics(
            val n: Int,
            val t1Avg: Double,
            val t1Fw: Double,
            val t1Le4Pct: Double,
            val t1MissPct: Double,
            val t5Avg: Double,
            val t5Fw: Double,
            val t5Le4Pct: Double,
            val t5MissPct: Double,
            val t9Avg: Double,
            val t9Fw: Double,
            val t9Le4Pct: Double,
            val t9MissPct: Double,
        )

        fun evalTier(n: Int): TierMetrics {
            val chars = hf.take(n).filter { engine.canonicalCodeOf(it.char) != null }
            val wSum = chars.sumOf { it.weight.toDouble() }
            fun evalK(k: Int): DoubleArray {
                var sumNeed = 0.0
                var sumFw = 0.0
                var le4 = 0
                var miss = 0
                for (item in chars) {
                    val code = engine.canonicalCodeOf(item.char)!!
                    val nd = strokesNeeded(engine, item.char, code, k, queryCache)
                    val eff = if (nd == null) {
                        miss++
                        code.length
                    } else {
                        nd
                    }
                    sumNeed += eff
                    sumFw += item.weight.toDouble() * eff
                    if (eff <= 4) le4++
                }
                val cnt = chars.size.toDouble()
                return doubleArrayOf(
                    round2(sumNeed / cnt),
                    round2(sumFw / wSum),
                    round1(100.0 * le4 / cnt),
                    round2(100.0 * miss / cnt),
                )
            }
            val k1 = evalK(1)
            val k5 = evalK(5)
            val k9 = evalK(9)
            return TierMetrics(
                n = chars.size,
                t1Avg = k1[0], t1Fw = k1[1], t1Le4Pct = k1[2], t1MissPct = k1[3],
                t5Avg = k5[0], t5Fw = k5[1], t5Le4Pct = k5[2], t5MissPct = k5[3],
                t9Avg = k9[0], t9Fw = k9[1], t9Le4Pct = k9[2], t9MissPct = k9[3],
            )
        }

        val m500 = evalTier(500)
        val m1500 = evalTier(1500)
        val m3500 = evalTier(3500)

        assertTrue(m500.t1Fw <= 3.9, "Top-500 频次加权 Top-1 = ${m500.t1Fw} > 3.9")
        assertTrue(m500.t5Fw <= 2.5, "Top-500 频次加权 Top-5 = ${m500.t5Fw} > 2.5")
        assertTrue(m500.t9Fw <= 2.1, "Top-500 频次加权 Top-9 = ${m500.t9Fw} > 2.1")
        assertTrue(m500.t5Avg <= 3.6, "Top-500 无权均画 Top-5 = ${m500.t5Avg} > 3.6")

        assertTrue(m1500.t5Fw <= 2.8, "Top-1500 频次加权 Top-5 = ${m1500.t5Fw} > 2.8")
        assertTrue(m1500.t9Fw <= 2.4, "Top-1500 频次加权 Top-9 = ${m1500.t9Fw} > 2.4")
        assertTrue(m1500.t5Le4Pct >= 52.0, "Top-1500 Top-5 ≤4画占比 = ${m1500.t5Le4Pct}% < 52%")
        assertTrue(m1500.t9Le4Pct >= 68.0, "Top-1500 Top-9 ≤4画占比 = ${m1500.t9Le4Pct}% < 68%")

        assertTrue(m3500.t5Fw <= 3.0, "Top-3500 频次加权 Top-5 = ${m3500.t5Fw} > 3.0")
        assertTrue(m3500.t5Avg <= 5.2, "Top-3500 无权均画 Top-5 = ${m3500.t5Avg} > 5.2")
        assertTrue(m3500.t9MissPct <= 0.5, "Top-3500 全码未进 Top-9 = ${m3500.t9MissPct}% > 0.5%")

        // 4. 全量 1~5 画前缀生僻/Ext-A 倒挂率 ≤ 0.5%
        val prefixCommon = HashMap<String, MutableSet<String>>(4096)
        for (item in top3500) {
            if (isExtOrSupp(item.char)) continue
            val code = engine.canonicalCodeOf(item.char) ?: continue
            val maxL = minOf(code.length, 5)
            for (len in 1..maxL) {
                prefixCommon.getOrPut(code.substring(0, len)) { HashSet() }.add(item.char)
            }
        }
        val invEligible = IntArray(6)
        val invPct = DoubleArray(6)
        for (plen in 1..5) {
            val allP = prefixCommon.entries.filter { it.key.length == plen && it.value.isNotEmpty() }
            var invCount = 0
            for ((prefix, availSet) in allP) {
                val top10 = queryCache.getOrPut(prefix) { engine.candidates(prefix, limit = 32) }.take(10)
                val seenCommon = top10.count { classify(it, freqRank) == "top3500" }
                val unshown = (availSet.size - seenCommon).coerceAtLeast(0)
                var hasInv = false
                for (i in top10.indices) {
                    val cls = classify(top10[i], freqRank)
                    if (cls == "rare" || cls == "ext_a") {
                        val laterCommon = (i + 1 until top10.size).any { classify(top10[it], freqRank) == "top3500" }
                        if (laterCommon || unshown > 0) {
                            hasInv = true
                            break
                        }
                    }
                }
                if (hasInv) invCount++
            }
            invEligible[plen] = allP.size
            invPct[plen] = round2(100.0 * invCount / maxOf(1, allP.size))
            assertTrue(invPct[plen] <= 0.5, "${plen}画前缀倒挂率 = ${invPct[plen]}% ($invCount/${allP.size}) > 0.5%")
        }

        // 5. 30 个典型前缀 Top-10 扩展 A 数量 = 0
        var sample30ExtA = 0
        val sample30Top10 = LinkedHashMap<String, String>()
        for (pfx in SAMPLE_30_PREFIXES) {
            val top10 = queryCache.getOrPut(pfx) { engine.candidates(pfx, limit = 32) }.take(10)
            sample30Top10[pfx] = top10.joinToString("")
            val extCnt = top10.count { isExtOrSupp(it) }
            sample30ExtA += extCnt
            assertEquals(0, extCnt, "典型前缀 $pfx Top-10 出现扩展 A：$top10")
        }

        // 6. 21 难字红线
        val hard21Json = LinkedHashMap<String, Map<String, Any?>>()
        for (ch in HARD_21_TARGETS) {
            val code = assertNotNull(engine.canonicalCodeOf(ch), "21 难字缺失：$ch")
            val t1 = strokesNeeded(engine, ch, code, 1, queryCache)
            val t5 = strokesNeeded(engine, ch, code, 5, queryCache)
            val t9 = strokesNeeded(engine, ch, code, 9, queryCache)
            hard21Json[ch] = mapOf("code" to code, "len" to code.length, "t1" to t1, "t5" to t5, "t9" to t9)
            when (ch) {
                in ULTRA_HIGH_2_STROKE_T5 -> assertTrue(t5 != null && t5 <= 2, "超高频字「$ch」进 Top-5 需 $t5 画 (>2)")
                in HIGH_3_STROKE_T5 -> assertTrue(t5 != null && t5 <= 3, "高频字「$ch」进 Top-5 需 $t5 画 (>3)")
                in MEDIUM_4_STROKE_T5 -> assertTrue(t5 != null && t5 <= 4, "高频难字「$ch」进 Top-5 需 $t5 画 (>4)")
            }
            assertTrue(t9 != null, "21 难字「$ch」全码未进 Top-9")
        }

        // 7. 20 例倒插笔容错探针 ≥ 85%
        var variantHit9 = 0
        val variantMisses = ArrayList<String>()
        for ((ch, wrongCode) in VARIANT_20_PROBES) {
            val top9 = engine.candidates(wrongCode, limit = 9)
            if (ch in top9) {
                variantHit9++
            } else {
                variantMisses.add("$ch($wrongCode->${top9.take(5).joinToString("")})")
            }
        }
        val variantPct = round1(100.0 * variantHit9 / VARIANT_20_PROBES.size)
        assertTrue(variantPct >= 85.0, "倒插笔容错 Top-9 命中率 $variantPct% ($variantHit9/20) < 85%: $variantMisses")

        // 8. 通配符探针（0 Ext-A、≥90% 一级常用字 + 多通配压力安全）
        var wcExtA = 0
        var wcCommon = 0
        var wcSlots = 0
        val wcSamples = LinkedHashMap<String, String>()
        for (pat in WILDCARD_PROBES) {
            val top10 = engine.candidates(pat, limit = 10)
            assertTrue(top10.isNotEmpty(), "通配符 $pat 不应返回空")
            wcSamples[pat] = top10.joinToString("")
            wcSlots += top10.size
            wcExtA += top10.count { isExtOrSupp(it) }
            wcCommon += top10.count { classify(it, freqRank) == "top3500" }
        }
        val wcCommonPct = round1(100.0 * wcCommon / maxOf(1, wcSlots))
        assertEquals(0, wcExtA, "通配符 Top-10 不得含 Ext-A：$wcSamples")
        assertTrue(wcCommonPct >= 90.0, "通配符 Top-10 一级常用字占比 $wcCommonPct% < 90%：$wcSamples")
        // 极端多通配符不崩溃不超时
        for (stressPat in listOf("*", "**", "***", "****", "*****", "h***s", "*z*p*")) {
            val res = engine.candidates(stressPat, limit = 10)
            assertTrue(res.isNotEmpty(), "多通配符 $stressPat 应返回非空候选")
            assertEquals(0, res.count { isExtOrSupp(it) }, "多通配符 $stressPat Top-10 不得含 Ext-A：$res")
        }

        // 9. #1 归位、防截胡与「嘅」双笔顺零污染硬门禁
        val anchorMisses = ArrayList<String>()
        for ((ch, code) in CANONICAL_9_ANCHORS) {
            val top5 = engine.candidates(code, limit = 5)
            if (top5.firstOrNull() != ch) {
                anchorMisses.add("$ch($code->${top5.take(3).joinToString("")})")
            }
        }
        assertTrue(anchorMisses.isEmpty(), "9 大高频规范全码锚点未全居 #1：$anchorMisses")

        val midMisses = ArrayList<String>()
        for ((ch, pfx) in MID_12_ANTIHIIJACK_PROBES) {
            val top5 = engine.candidates(pfx, limit = 5)
            if (top5.firstOrNull() != ch) {
                midMisses.add("$ch($pfx->${top5.take(3).joinToString("")})")
            }
        }
        assertTrue(midMisses.isEmpty(), "12 组中间态防截胡探针未全居 #1：$midMisses")

        var t3500ExactT1 = 0
        var t3500ExactT2 = 0
        var t3500VariantBeats = 0
        var t3500UnfinishedBeats = 0
        for (item in top3500) {
            val code = engine.canonicalCodeOf(item.char) ?: continue
            val res = engine.query(code, limit = 5).candidates
            if (res.isEmpty()) continue
            val winner = res[0]
            if (winner.text == item.char) {
                t3500ExactT1++
            } else {
                if (res.size >= 2 && res[1].text == item.char) t3500ExactT2++
                when {
                    winner.isExact && winner.isVariant -> t3500VariantBeats++
                    !winner.isExact -> t3500UnfinishedBeats++
                }
            }
        }
        assertTrue(
            t3500VariantBeats <= 2,
            "Top-3500 规范全码被变体反杀数 $t3500VariantBeats > 2 (exact#1=$t3500ExactT1, #2=$t3500ExactT2, unfinishedBeats=$t3500UnfinishedBeats)",
        )

        val ge12IsTop1 = engine.candidates("szhzhhznhzpz", limit = 5).firstOrNull() == "嘅"
        val ge14InTop5 = "嘅" in engine.candidates("szhpszhhpzhzpz", limit = 5)
        val ge8InTop9 = "嘅" in engine.candidates("szhzhhzn", limit = 9)
        val geShortPolluted = listOf("s", "sz", "szh", "szhz").any { "嘅" in engine.candidates(it, limit = 10) } ||
            ("嘅" in engine.candidates("szhzh", limit = 5))
        assertTrue(ge12IsTop1, "「嘅」12 画规范全码未排 #1")
        assertTrue(ge14InTop5, "「嘅」14 画港台变体码未进 Top-5")
        assertTrue(ge8InTop9, "「嘅」第 8 画前缀未进 Top-9")
        assertFalse(geShortPolluted, "「嘅」污染了 1~4 画 Top-10 或 5 画 Top-5")

        // 可选导出 JSON 供 eval/eval_stroke.py --engine-json 交叉校核
        val dumpPath = System.getProperty("stroke.eval.dump") ?: System.getenv("STROKE_EVAL_DUMP")
        if (!dumpPath.isNullOrBlank()) {
            val json = buildEvalJson(
                m500 = mapOf(
                    "n" to m500.n, "t1_avg" to m500.t1Avg, "t1_fw" to m500.t1Fw, "t1_le4_pct" to m500.t1Le4Pct, "t1_miss_pct" to m500.t1MissPct,
                    "t5_avg" to m500.t5Avg, "t5_fw" to m500.t5Fw, "t5_le4_pct" to m500.t5Le4Pct, "t5_miss_pct" to m500.t5MissPct,
                    "t9_avg" to m500.t9Avg, "t9_fw" to m500.t9Fw, "t9_le4_pct" to m500.t9Le4Pct, "t9_miss_pct" to m500.t9MissPct,
                ),
                m1500 = mapOf(
                    "n" to m1500.n, "t1_avg" to m1500.t1Avg, "t1_fw" to m1500.t1Fw, "t1_le4_pct" to m1500.t1Le4Pct, "t1_miss_pct" to m1500.t1MissPct,
                    "t5_avg" to m1500.t5Avg, "t5_fw" to m1500.t5Fw, "t5_le4_pct" to m1500.t5Le4Pct, "t5_miss_pct" to m1500.t5MissPct,
                    "t9_avg" to m1500.t9Avg, "t9_fw" to m1500.t9Fw, "t9_le4_pct" to m1500.t9Le4Pct, "t9_miss_pct" to m1500.t9MissPct,
                ),
                m3500 = mapOf(
                    "n" to m3500.n, "t1_avg" to m3500.t1Avg, "t1_fw" to m3500.t1Fw, "t1_le4_pct" to m3500.t1Le4Pct, "t1_miss_pct" to m3500.t1MissPct,
                    "t5_avg" to m3500.t5Avg, "t5_fw" to m3500.t5Fw, "t5_le4_pct" to m3500.t5Le4Pct, "t5_miss_pct" to m3500.t5MissPct,
                    "t9_avg" to m3500.t9Avg, "t9_fw" to m3500.t9Fw, "t9_le4_pct" to m3500.t9Le4Pct, "t9_miss_pct" to m3500.t9MissPct,
                ),
                prefixes = mapOf(
                    "len1_eligible" to invEligible[1], "len1_inv_pct" to invPct[1],
                    "len2_eligible" to invEligible[2], "len2_inv_pct" to invPct[2],
                    "len3_eligible" to invEligible[3], "len3_inv_pct" to invPct[3],
                    "len4_eligible" to invEligible[4], "len4_inv_pct" to invPct[4],
                    "len5_eligible" to invEligible[5], "len5_inv_pct" to invPct[5],
                    "sample30_exta_count" to sample30ExtA,
                    "z_top10" to sample30Top10["z"].orEmpty(),
                    "ps_top10" to sample30Top10["ps"].orEmpty(),
                    "sz_top10" to sample30Top10["sz"].orEmpty(),
                    "nn_top10" to sample30Top10["nn"].orEmpty(),
                    "nnz_top10" to sample30Top10["nnz"].orEmpty(),
                ),
                hard21 = hard21Json,
                variants20 = mapOf(
                    "hit9" to variantHit9,
                    "total" to VARIANT_20_PROBES.size,
                    "pct" to variantPct,
                    "misses" to variantMisses,
                ),
                wildcards = mapOf(
                    "exta_count" to wcExtA,
                    "common_pct" to wcCommonPct,
                    "samples" to wcSamples,
                ),
                placement = mapOf(
                    "bmp_covered" to bmpCovered,
                    "anchors9_hit" to (CANONICAL_9_ANCHORS.size - anchorMisses.size),
                    "anchors9_total" to CANONICAL_9_ANCHORS.size,
                    "anchors9_misses" to anchorMisses,
                    "mid12_hit" to (MID_12_ANTIHIIJACK_PROBES.size - midMisses.size),
                    "mid12_total" to MID_12_ANTIHIIJACK_PROBES.size,
                    "mid12_misses" to midMisses,
                    "top3500_exact_t1" to t3500ExactT1,
                    "top3500_exact_t2" to t3500ExactT2,
                    "top3500_variant_beats_canon" to t3500VariantBeats,
                    "top3500_unfinished_beats_canon" to t3500UnfinishedBeats,
                    "ge_12_is_top1" to ge12IsTop1,
                    "ge_14_in_top5" to ge14InTop5,
                    "ge_8_in_top9" to ge8InTop9,
                    "ge_short_polluted" to geShortPolluted,
                ),
            )
            val file = File(dumpPath)
            file.parentFile?.mkdirs()
            file.writeText(json, Charsets.UTF_8)
        }
    }

    @Test
    fun `上下文提权独立24组词对Top1提升远超15pp`() {
        val engine = StrokeEngine.shared
        StrokeContextBooster.warm()
        // 24 组独立高频双字/词对（覆盖日常对话、数字/时间、科技、办公）
        val probes = listOf(
            Triple("中", "sz", "国"),
            Triple("谢", "nz", "谢"),
            Triple("我", "ps", "们"),
            Triple("不", "sz", "是"),
            Triple("今", "hh", "天"),
            Triple("明", "hh", "天"),
            Triple("手", "hs", "机"),
            Triple("电", "nz", "话"),
            Triple("电", "pz", "脑"),
            Triple("朋", "hp", "友"),
            Triple("时", "ns", "间"),
            Triple("问", "sz", "题"),
            Triple("工", "ps", "作"),
            Triple("学", "zn", "习"),
            Triple("喜", "zp", "欢"),
            Triple("知", "np", "道"),
            Triple("老", "sp", "师"),
            Triple("同", "nn", "学"),
            Triple("高", "ns", "兴"),
            Triple("方", "ps", "便"),
            Triple("没", "hp", "有"),
            Triple("如", "sz", "果"),
            Triple("可", "zn", "以"),
            Triple("什", "pz", "么"),
        )
        var baseTop1 = 0
        var ctxTop1 = 0
        var ctxTop3 = 0
        for ((ctx, code, target) in probes) {
            val base = engine.candidates(code, limit = 5)
            val boosts = StrokeContextBooster.build(ctx)
            val boosted = engine.candidates(code, limit = 5, contextBoosts = boosts)
            if (base.firstOrNull() == target) baseTop1++
            if (boosted.firstOrNull() == target) ctxTop1++
            if (target in boosted.take(3)) ctxTop3++
        }
        val baseRate = 100.0 * baseTop1 / probes.size
        val ctxRate = 100.0 * ctxTop1 / probes.size
        val gainPp = ctxRate - baseRate
        assertTrue(
            gainPp >= 15.0,
            "上下文提权 Top-1 增益不足：base=${baseTop1}/${probes.size}(${round1(baseRate)}%) -> ctx=${ctxTop1}/${probes.size}(${round1(ctxRate)}%), gain=+${round1(gainPp)}pp, Top-3=$ctxTop3/${probes.size}",
        )
        assertTrue(ctxTop3 >= 20, "上下文提权 Top-3 命中偏低：$ctxTop3/${probes.size}")
    }

    @Test
    fun `部首快捷栏在Top1500偏旁字子集上平均省键达到1点5键以上且退格栈无误`() {
        val engine = StrokeEngine.shared
        val hf = loadHanziFrequency().take(1500)
        // 只挑 ≥3 画部首或任意覆盖该字前缀且能省键的 Top-36 部首，评估点击 1 次部首 + 补笔画 vs 纯笔画进 Top-5 的按键数
        val queryCache = HashMap<String, List<String>>(4096)
        var eligible = 0
        var pureKeysSum = 0
        var radicalKeysSum = 0

        for (item in hf) {
            val code = engine.canonicalCodeOf(item.char) ?: continue
            // 找最长能作为前缀匹配的 Top-36 内置部首（至少 3 画部首才有明显省键价值，且匹配前缀）
            val matchedRadical = StrokeRadicals.all
                .filter { rad -> rad.code.length >= 3 && code.startsWith(rad.code) }
                .maxByOrNull { it.code.length }
                ?: continue
            val pureNeed = strokesNeeded(engine, item.char, code, 5, queryCache) ?: code.length
            // 模拟：点 1 次部首（1 键）后看是否已进 Top-5，否则逐画补后缀
            var radNeed = 1 + (code.length - matchedRadical.code.length)
            for (extra in 0..(code.length - matchedRadical.code.length)) {
                val suffix = code.substring(matchedRadical.code.length, matchedRadical.code.length + extra)
                val cands = engine.queryWithRadicals(matchedRadical.allCodes, suffixCode = suffix, limit = 5).words
                if (item.char in cands) {
                    radNeed = 1 + extra
                    break
                }
            }
            eligible++
            pureKeysSum += pureNeed
            radicalKeysSum += radNeed
        }
        assertTrue(eligible >= 400, "Top-1500 中匹配 3+ 画高频部首的样本数过少：$eligible")
        val pureAvg = pureKeysSum.toDouble() / eligible
        val radAvg = radicalKeysSum.toDouble() / eligible
        val saved = pureAvg - radAvg
        assertTrue(
            saved >= 1.5,
            "部首快捷栏平均省键不足 1.5 键：pure=${round2(pureAvg)} -> radical=${round2(radAvg)}, saved=${round2(saved)} (n=$eligible)",
        )

        // 验证 StrokeCompositionState 步进撤销栈与引擎多变体部首查询一致性
        val state = StrokeCompositionState()
        val water = assertNotNull(StrokeRadicals.findByGlyph("氵"))
        assertTrue(state.appendStroke('n'))
        assertEquals("nnh", state.applyRadical(water))
        assertEquals("氵", state.displayText())
        assertTrue("没" in engine.queryWithRadicals(state.activeRadicalCodes, state.suffixAfterRadical, limit = 5).words)
        assertTrue(state.backspace())
        assertEquals("n", state.code)
        assertEquals("丶", state.displayText())
    }

    @Test
    fun `分页一致性与笔画数过滤精确性及边界输入健壮性`() {
        val engine = StrokeEngine.shared

        // 1. 深度分页（跨越浅层缓存阈值 160）无重复、无遗漏、顺序完全一致
        for (pfx in listOf("h", "sz", "ps", "nnh")) {
            val full200 = engine.query(pfx, limit = 200, offset = 0).words
            assertTrue(full200.size >= 50, "前缀 $pfx 应有充足候选：${full200.size}")
            val paged = ArrayList<String>(200)
            var off = 0
            while (paged.size < full200.size) {
                val page = engine.query(pfx, limit = 25, offset = off)
                if (page.words.isEmpty()) break
                paged.addAll(page.words)
                off += page.words.size
                if (!page.hasMore) break
            }
            assertEquals(full200.size, full200.toSet().size, "全量查询存在重复字：$pfx")
            assertEquals(full200, paged.take(full200.size), "分页拼接结果与一次性查询不一致：$pfx")
        }

        // 2. StrokeCountFilter 四个档位严格匹配
        for (filter in StrokeCountFilter.entries) {
            val res = engine.candidates("h", limit = 60, filter = filter)
            assertTrue(res.isNotEmpty(), "过滤档位 $filter 在 h 下不应为空")
            for (ch in res) {
                val cnt = engine.strokeCountOf(ch)
                assertTrue(filter.matches(cnt), "字「$ch」规范画数 $cnt 不符合过滤档位 $filter")
            }
        }

        // 3. 边界输入（空串、非法字符、超长串、负偏移、超大偏移）绝不抛异常
        assertTrue(engine.candidates("").isEmpty())
        assertTrue(engine.candidates("abc123!@#").isEmpty())
        assertTrue(engine.candidates("h".repeat(60)).isEmpty())
        assertTrue(engine.query("h", limit = 0).words.isEmpty())
        assertTrue(engine.query("h", limit = 10, offset = -1).words.isEmpty())
        assertTrue(engine.query("h", limit = 10, offset = 999_999).words.isEmpty())
    }

    @Test
    fun `并发读取安全性与P99延迟及冷加载性能门禁`() {
        // 1. 稳态加载 < 50ms
        var bestLoadMs = Double.MAX_VALUE
        repeat(4) {
            val t0 = System.nanoTime()
            val fresh = StrokeEngine.fromResource()
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            assertTrue(fresh.isAvailable)
            if (ms < bestLoadMs) bestLoadMs = ms
        }
        assertTrue(bestLoadMs < 50.0, "稳态加载耗时 ${round2(bestLoadMs)}ms >= 50ms")

        // 2. 混合查询压测（常规前缀 + 通配符 + 部首多变体 + 上下文提权）P99 < 2ms
        val engine = StrokeEngine.shared
        StrokeContextBooster.warm()
        val ctxBoosts = StrokeContextBooster.build("中国")
        val queries = SAMPLE_30_PREFIXES + WILDCARD_PROBES + listOf("nhpnn", "pszhhp", "hspnszh", "szhhhsh")
        // 预热
        for (q in queries) engine.candidates(q, limit = 32, contextBoosts = ctxBoosts)

        val latenciesNs = ArrayList<Long>(queries.size * 12)
        repeat(12) {
            for (q in queries) {
                val t0 = System.nanoTime()
                engine.candidates(q, limit = 32, contextBoosts = ctxBoosts)
                latenciesNs.add(System.nanoTime() - t0)
            }
            val t1 = System.nanoTime()
            engine.queryWithRadicals(listOf("nnh", "nnn"), suffixCode = "p", limit = 32, contextBoosts = ctxBoosts)
            latenciesNs.add(System.nanoTime() - t1)
        }
        latenciesNs.sort()
        val p50Ms = latenciesNs[latenciesNs.size / 2] / 1_000_000.0
        val p99Ms = latenciesNs[(latenciesNs.size * 99) / 100] / 1_000_000.0
        assertTrue(p99Ms < 2.0, "混合压测 P99=${round2(p99Ms)}ms (P50=${round2(p50Ms)}ms) >= 2.0ms")

        // 3. 8 线程并发读取零异常且结果一致
        val expected = SAMPLE_30_PREFIXES.associateWith { engine.candidates(it, limit = 20) }
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 8).map { tid ->
                Callable {
                    repeat(60) { step ->
                        val pfx = SAMPLE_30_PREFIXES[(tid + step) % SAMPLE_30_PREFIXES.size]
                        val actual = engine.candidates(pfx, limit = 20)
                        assertEquals(expected[pfx], actual, "并发读取结果不一致：$pfx")
                    }
                    true
                }
            }
            for (future in pool.invokeAll(tasks)) {
                assertTrue(future.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun round1(v: Double): Double = round(v * 10.0) / 10.0
    private fun round2(v: Double): Double = round(v * 100.0) / 100.0

    private fun buildEvalJson(
        m500: Map<String, Any>,
        m1500: Map<String, Any>,
        m3500: Map<String, Any>,
        prefixes: Map<String, Any>,
        hard21: Map<String, Map<String, Any?>>,
        variants20: Map<String, Any>,
        wildcards: Map<String, Any>,
        placement: Map<String, Any>,
    ): String {
        fun esc(s: String): String = buildString(s.length + 2) {
            append('"')
            for (ch in s) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    else -> append(ch)
                }
            }
            append('"')
        }
        fun toJson(v: Any?): String = when (v) {
            null -> "null"
            is Number, is Boolean -> v.toString()
            is String -> esc(v)
            is List<*> -> v.joinToString(",", "[", "]") { toJson(it) }
            is Map<*, *> -> v.entries.joinToString(",", "{", "}") { (k, value) -> "${esc(k.toString())}:${toJson(value)}" }
            else -> esc(v.toString())
        }
        val root = mapOf(
            "tiers" to mapOf("top500" to m500, "top1500" to m1500, "top3500" to m3500),
            "prefixes" to prefixes,
            "hard21" to hard21,
            "variants20" to variants20,
            "wildcards" to wildcards,
            "placement" to placement,
        )
        return toJson(root)
    }

    private companion object {
        val BMP_22_PROBES = listOf(
            "嘅", "佢", "喺", "咗", "咁", "啲", "嘢", "哋", "嗰", "嚟", "諗",
            "啱", "噃", "喎", "囉", "妳", "臺", "灣", "麼", "為", "説", "國",
        )
        val CANONICAL_9_ANCHORS = listOf(
            "口" to "szh", "木" to "hspn", "月" to "pzhh", "飞" to "zpn", "几" to "pz",
            "反" to "hpzn", "五" to "hszh", "队" to "zspn", "公" to "pnzn",
        )
        val MID_12_ANTIHIIJACK_PROBES = listOf(
            "他" to "pszs", "去" to "hshz", "起" to "hshs", "成" to "hpzz",
            "阿" to "zshs", "哪" to "szhzh", "经" to "zzhz", "连" to "hzhsn",
            "更" to "hszhh", "两" to "hszp", "们" to "pssn", "以" to "znp",
        )
        val SAMPLE_30_PREFIXES = listOf(
            "h", "s", "p", "n", "z",
            "hh", "hs", "hp", "hn", "hz",
            "ps", "sp", "nz", "nn", "sz",
            "hhh", "hsp", "pzh", "nnz", "psz", "szh", "nhp", "phs",
            "hspn", "szhh", "pszh", "nnhp",
            "pszhh", "szhhh", "phshz",
        )
        val HARD_21_TARGETS = listOf(
            "的", "是", "我", "你", "他", "这", "国", "为", "说", "就", "会",
            "都", "没", "看", "想", "谢", "数", "藏", "赢", "餐", "警",
        )
        val ULTRA_HIGH_2_STROKE_T5 = setOf("的", "是", "我", "这", "说", "就", "没", "他")
        val HIGH_3_STROKE_T5 = setOf("你", "会", "看", "想", "为")
        val MEDIUM_4_STROKE_T5 = setOf("都", "谢", "数", "赢", "餐")
        val VARIANT_20_PROBES = listOf(
            "万" to "hpn", "方" to "nhpz", "火" to "npnn", "力" to "pz", "义" to "pnn",
            "为" to "pznn", "必" to "nnpzn", "长" to "hpzn", "片" to "pzhz", "出" to "szssz",
            "车" to "hzhz", "花" to "shhpsz", "草" to "shhszhhhs", "快" to "nsnzhpn", "情" to "nsnhhshszhh",
            "里" to "szhhshh", "重" to "phszhhshh", "区" to "hzpn", "医" to "hzpnhpnn", "母" to "zzhhn",
        )
        val WILDCARD_PROBES = listOf("h*", "h*s", "p*z", "sz*h", "h**", "*szh")
    }
}
