// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.ChineseAssociation
import dev.yunluo.zheguang.core.PredictionFeedback
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 原生笔画检索引擎、前缀级个人历史与上下文提权单元测试。 */
class StrokeEngineTest {

    private fun sampleEngine(): StrokeEngine = StrokeEngine.fromLines(
        sequenceOf(
            "# char\tcode\tfreq\ttier\tflags",
            "一\th\t35000000\t0\t0",
            "二\thh\t2000000\t0\t0",
            "三\thhh\t2700000\t0\t0",
            "大\thpn\t10800000\t0\t0",
            "在\thpshsh\t19200000\t0\t0",
            "有\thppzhh\t17800000\t0\t0",
            "的\tpszhhpzn\t77000000\t0\t0",
            "人\tpn\t18400000\t0\t0",
            "我\tphshzpn\t29500000\t0\t0",
            "他\tpszsz\t17600000\t0\t0",
            "们\tpsnsz\t15000000\t0\t0",
            "们\tpssnz\t15000000\t0\t1",
            "是\tszhhhshpn\t31400000\t0\t0",
            "中\tszhs\t7680000\t0\t0",
            "口\tszh\t2370000\t0\t0",
            "国\tszhhshnh\t12000000\t0\t0",
            "日\tszhh\t1940000\t0\t0",
            "了\tzs\t28000000\t0\t0",
            "也\tzsz\t9500000\t0\t0",
            "子\tzsh\t8600000\t0\t0",
            "好\tzphzsh\t7260000\t0\t0",
            "那\tzhhpzs\t9900000\t0\t0",
            "乙\tz\t32000\t1\t0",
            "〇\tz\t200\t1\t0",
            "没\tnnhpzzn\t7650000\t0\t0",
            "没\tnnnpzzn\t7650000\t0\t1",
            "法\tnnhhshzn\t2800000\t0\t0",
            "法\tnnnhshzn\t2800000\t0\t1",
            "河\tnnhhszhs\t900000\t0\t0",
            "清\tnnhhhshszhh\t1200000\t0\t0",
            "清\tnnnhhshszhh\t1200000\t0\t1",
            "这\tnhpnnzn\t35290000\t0\t0",
            "这\tnznnhpn\t35290000\t0\t1",
            "谢\tnzpszhhhphsn\t2200000\t0\t0",
            "说\tnznpszhpz\t12000000\t0\t0",
            "方\tnhzp\t3200000\t0\t0",
            "方\tnhpz\t3200000\t0\t1",
            "万\thzp\t1200000\t0\t0",
            "万\thpz\t1200000\t0\t1",
            // Tier-2 扩展 A 生僻字（短码！）
            "㐉\thsz\t1\t2\t0",
            "㓅\tnnhz\t1\t2\t0",
            "㲸\tnnhz\t1\t2\t0",
            "㔾\tzs\t1\t2\t0",
            "㭅\thspnhhh\t1\t2\t0",
            "䀖\tszhhp\t1\t2\t0",
        ),
    )

    @Test
    fun `单按横折首位出高频常用字绝不被乙抢占`() {
        val engine = sampleEngine()
        val z = engine.candidates("z", limit = 10)
        assertTrue(z.isNotEmpty())
        assertEquals("了", z.first(), "单按 z 首选应为高频「了」，实际=$z")
        assertTrue("乙" != z.first(), "乙绝不能抢占单按 z 的首位")
        assertTrue(z.take(5).containsAll(listOf("了", "也", "那", "子")), "z 前排应含高频折起笔常用字：$z")
        // 单按 h 仍由超高频精确字「一」占首位
        assertEquals("一", engine.candidates("h", limit = 5).first())
    }

    @Test
    fun `前1到2画直出高频常用字且生僻字绝不倒挂`() {
        val engine = sampleEngine()
        val p = engine.candidates("p", limit = 10)
        assertTrue(p.take(5).containsAll(listOf("的", "我", "人", "他", "们")), "p 前 5 应直出高频撇起笔字：$p")
        val nn = engine.candidates("nn", limit = 10)
        assertTrue(nn.take(4).containsAll(listOf("没", "法", "清", "河")), "nn 应直出三点水高频字：$nn")
        assertFalse(nn.take(4).any { it in setOf("㓅", "㲸") }, "扩展 A 不得抢占现代常用字：$nn")
        // 现代常用字全部列完后，精确全码生僻字仍可兜底查到
        val rareExact = engine.candidates("nnhz", limit = 10)
        assertTrue("㓅" in rareExact && "㲸" in rareExact, "精确全码生僻字应可兜底查出：$rareExact")
        // 唯一匹配扩展 A 的全码也能直接查到
        assertEquals(listOf("㭅"), engine.candidates("hspnhhh", limit = 5))
    }

    @Test
    fun `通配符全局按词频排序且支持中间通配与多通配`() {
        val engine = sampleEngine()
        val hStar = engine.candidates("h*", limit = 10)
        assertTrue("在" in hStar.take(5) && "有" in hStar.take(5) && "大" in hStar.take(5), "h* 应按全局词频出高频字：$hStar")
        assertFalse("㐉" in hStar.take(5), "通配符不得让扩展 A 进前排：$hStar")
        // 中间通配
        val middle = engine.candidates("s*h", limit = 10)
        assertTrue("口" in middle && "是" in middle && "中" in middle && "国" in middle, "s*h 应命中 szh*：$middle")
        // 开头通配
        val leadWild = engine.candidates("*szh", limit = 10)
        assertTrue("的" in leadWild, "*szh 应命中 pszhhpzn（的）：$leadWild")
        // 多通配符（4+ 通配触发分支定界）
        val multi = engine.candidates("****", limit = 10)
        assertTrue(multi.isNotEmpty() && "的" in multi.take(5), "**** 应命中全局最高频 4+ 画字：$multi")
    }

    @Test
    fun `多变体部首前缀联合查询与倒插笔容错`() {
        val engine = sampleEngine()
        // 三点水多变体联合查询（nnh + nnn）
        val water = engine.queryWithRadicals(listOf("nnh", "nnn"), suffixCode = "").words
        assertTrue(water.take(4).containsAll(listOf("没", "法", "清", "河")), "氵联合查询应命中全部三点水字：$water")
        // 加后续笔画（氵 + h → 法/清/河）
        val waterH = engine.queryWithRadicals(listOf("nnh", "nnn"), suffixCode = "h").words
        assertTrue("法" in waterH && "清" in waterH && "河" in waterH, "氵+h 应命中法/清/河：$waterH")
        // 倒插笔容错：方 nhpz / 万 hpz / 这先写走之底 nzn
        assertTrue("方" in engine.candidates("nhpz", limit = 5))
        assertTrue("万" in engine.candidates("hpz", limit = 5))
        assertTrue("这" in engine.candidates("nzn", limit = 5))
    }

    @Test
    fun `分页加载与笔画数过滤准确无重复`() {
        val engine = sampleEngine()
        val page1 = engine.query("z", limit = 3, offset = 0)
        val page2 = engine.query("z", limit = 3, offset = 3)
        assertEquals(3, page1.words.size)
        assertTrue(page1.hasMore)
        assertTrue(page1.words.intersect(page2.words.toSet()).isEmpty(), "分页不得重复：p1=${page1.words} p2=${page2.words}")

        val shortOnly = engine.candidates("sz", limit = 10, filter = StrokeCountFilter.UP_TO_5)
        assertTrue(shortOnly.all { engine.strokeCountOf(it) in 1..5 }, "UP_TO_5 应只含 ≤5 画字：$shortOnly")
        assertTrue("口" in shortOnly && "中" in shortOnly && "日" in shortOnly)
        assertFalse("是" in shortOnly || "国" in shortOnly)

        val midOnly = engine.candidates("sz", limit = 10, filter = StrokeCountFilter.SIX_TO_9)
        assertTrue(midOnly.all { engine.strokeCountOf(it) in 6..9 }, "SIX_TO_9 应只含 6~9 画字：$midOnly")
        assertTrue("是" in midOnly && "国" in midOnly)
    }

    @Test
    fun `上下文提权让语境匹配字直跃首位`() {
        val engine = sampleEngine()
        val withoutCtx = engine.candidates("sz", limit = 5)
        assertEquals("是", withoutCtx.first())
        // 模拟上文「中」对「国」的上下文提权
        val withCtx = engine.candidates("sz", limit = 5, contextBoosts = mapOf('国' to 4.2f))
        assertEquals("国", withCtx.first(), "上文「中」+ sz 应将「国」直推首位：$withCtx")

        // 真实 StrokeContextBooster 集成验证（依赖 core 随包连续/联想表）
        val boostsZhong = StrokeContextBooster.build("中")
        assertTrue((boostsZhong['国'] ?: 0f) > 1.5f, "StrokeContextBooster('中') 应强提权「国」：$boostsZhong")
        val boostsWo = StrokeContextBooster.build("我")
        assertTrue((boostsWo['们'] ?: 0f) > 1.5f, "StrokeContextBooster('我') 应强提权「们」：$boostsWo")
    }

    @Test
    fun `前缀个人自学习支持稳步提权且防止单次误选劫持首位`() {
        val engine = sampleEngine()
        val history = StrokeUserHistory.empty()
        val nowSec = 1_700_000_000L

        // 单次偶发选中低频字「河」：不应把「没」从 nn 首位劫持掉
        history.record("河", nowSec)
        val afterOnce = engine.candidates("nn", limit = 5, personalHistory = history, nowSec = nowSec)
        assertEquals("没", afterOnce.first(), "单次误选不得劫持 nn 首位「没」：$afterOnce")

        // 多次稳定选中「河」（10 次）：在 nnh 前缀下可顺利跃居前排
        repeat(9) { history.record("河", nowSec + it) }
        val afterMany = engine.candidates("nnh", limit = 5, personalHistory = history, nowSec = nowSec + 10)
        assertTrue(afterMany.indexOf("河") <= 1, "高频个人字在 3 画前缀下应跃至前 2：$afterMany")

        // 序列化与反序列化往返一致 + forget 生效
        val restored = StrokeUserHistory.parse(history.serialize())
        assertEquals(10, restored.countOf("河"))
        assertTrue(restored.decrement("河"))
        assertEquals(9, restored.countOf("河"))
        assertTrue(restored.forget("河"))
        assertEquals(0, restored.countOf("河"))

        // 5 秒退格撤销：单次记录减至 0 后彻底移除条目
        val undoHist = StrokeUserHistory.empty()
        undoHist.record("清", nowSec)
        assertEquals(1, undoHist.countOf("清"))
        assertTrue(undoHist.decrement("清"))
        assertEquals(0, undoHist.countOf("清"))
        assertTrue(undoHist.isEmpty())
    }

    @Test
    fun `前缀选字记忆无需写满全码即生效且个人词对与已点联想词双路反哺组字`() {
        val engine = StrokeEngine.shared
        val nowSec = 1_700_000_000L

        // 1. 2 画前缀 sz 显式选中 8 画字「国」（isExact=false），重启恢复后再次敲 sz 立刻跃居首位
        val history = StrokeUserHistory.empty()
        repeat(2) { history.record("国", nowSec + it) }
        val restoredHistory = StrokeUserHistory.parse(history.serialize())
        val baseSz = engine.candidates("sz", limit = 5)
        assertEquals("是", baseSz.first())
        val learnedSz = engine.candidates(
            code = "sz",
            limit = 5,
            personalHistory = restoredHistory,
            exactCodeCounts = mapOf("国" to 2),
            nowSec = nowSec + 5,
        )
        assertEquals("国", learnedSz.first(), "2 画前缀选字记忆应让「国」立刻跃居 sz 首位：$learnedSz")

        // 2. 个人词对（ChineseAssociation 概率标度 (0,1] + observations）反哺组字上下文：
        // 用户连打两次「张→伟」，重启恢复后打「张」+ 2 画 ps 时「伟」直跃首位
        val assoc = ChineseAssociation.empty()
        val nowMs = System.currentTimeMillis()
        val nowSecLive = nowMs / 1000L
        repeat(2) { assoc.recordAll("张", "张", "伟", nowMs = nowMs) }
        val restoredAssoc = ChineseAssociation.parse(assoc.toText())
        val personalCtx = StrokeContextBooster.build(
            leftContext = "张",
            personalBigram = { ctx, lim -> restoredAssoc.cascadingScores(ctx, lim) },
            personalObservations = { ctx -> restoredAssoc.observations(ctx) },
        )
        val afterZhang = engine.candidates("ps", limit = 5, contextBoosts = personalCtx)
        assertEquals("伟", afterZhang.first(), "高置信个人词对 张→伟 应让「伟」在 ps 下直跃首位：$afterZhang")

        // 3. 已点击过的联想词（PredictionFeedback.clickedWords）反哺组字上下文：
        // 用户点过「中→午」，重启恢复后打「中」+ 2 画 ph 时「午」直跃首位
        val fb = PredictionFeedback.empty()
        fb.recordShown("中", listOf("国", "午"), nowSec = nowSecLive)
        repeat(2) { fb.recordClick("中", "午", nowSec = nowSecLive) }
        val restoredFb = PredictionFeedback.parse(fb.toText(nowSecLive), nowSec = nowSecLive)
        val clickedCtx = StrokeContextBooster.build(
            leftContext = "中",
            clickedPredictions = { ctx, lim -> restoredFb.clickedWords(ctx, lim, nowSec = nowSecLive) },
        )
        val afterZhongPh = engine.candidates("ph", limit = 5, contextBoosts = clickedCtx)
        assertEquals("午", afterZhongPh.first(), "已点联想词 中→午 应反哺组字让「午」在 ph 下直跃首位：$afterZhongPh")

        // 4. 隐私/关闭学习隔离：无个人历史与上下文时回归纯净冷启动基线
        assertEquals(baseSz, engine.candidates("sz", limit = 5))
    }

    @Test
    fun `次级续接部件推荐返回有效高频部件`() {
        val engine = sampleEngine()
        val next = engine.suggestContinuationComponents(
            prefixCodes = listOf("nnh", "nnn"),
            components = StrokeEngine.DEFAULT_CONTINUATION_COMPONENTS,
            limit = 6,
        )
        val symbols = next.map { it.symbol }
        assertTrue("可" in symbols || "去" in symbols || "青" in symbols, "氵后应推荐可/去/青等有效部件：$symbols")
    }

    @Test
    fun `真实随包词库加载覆盖与核心门禁全达标`() {
        val loadStartNs = System.nanoTime()
        val engine = StrokeEngine.fromResource()
        val coldLoadMs = (System.nanoTime() - loadStartNs) / 1_000_000.0
        assertTrue(engine.isAvailable, "真实 stroke_dict.tsv.gz 应加载成功")
        assertTrue(engine.size >= 14_000, "真实词库唯一字数偏少：${engine.size}")
        assertTrue(coldLoadMs < 400.0, "JVM 首次冷加载过慢：${coldLoadMs}ms")
        // 连续稳态重载（排除 JVM 首次类加载与 JIT 开销）必须 < 50ms
        var minReloadMs = Double.MAX_VALUE
        repeat(3) {
            val t0 = System.nanoTime()
            val reloaded = StrokeEngine.fromResource()
            val dt = (System.nanoTime() - t0) / 1_000_000.0
            assertEquals(engine.size, reloaded.size)
            if (dt < minReloadMs) minReloadMs = dt
        }
        assertTrue(minReloadMs < 50.0, "真实词库稳态加载应 < 50ms，实际最佳=${minReloadMs}ms")

        // 1. 单按 z 绝不被 乙/〇 抢占首位，且 h 首选为 一
        val zTop10 = engine.candidates("z", limit = 10)
        assertTrue(zTop10.first() != "乙" && zTop10.first() != "〇", "z 首位不应为乙/〇：$zTop10")
        assertTrue(zTop10.take(6).any { it in setOf("了", "也", "以", "好", "那", "子", "对") }, "z 前排应为高频常用字：$zTop10")
        assertEquals("一", engine.candidates("h", limit = 5).first())

        // 2. 繁转简恢复字覆盖
        for (ch in listOf("乾", "於", "徵", "夥", "吒")) {
            assertTrue(engine.containsChar(ch), "应收录恢复字：$ch")
        }

        // 3. 30 个典型前缀 Top-10 扩展 A 清零
        val sample30 = listOf(
            "h", "s", "p", "n", "z",
            "hh", "hs", "hp", "hn", "hz",
            "ps", "sp", "nz", "nn", "sz",
            "hhh", "hsp", "pzh", "nnz", "psz", "szh", "nhp", "phs",
            "hspn", "szhh", "pszh", "nnhp",
            "pszhh", "szhhh", "phshz",
        )
        for (pfx in sample30) {
            val top10 = engine.candidates(pfx, limit = 10)
            assertTrue(top10.isNotEmpty(), "前缀 $pfx 不应为空")
            val extA = top10.filter { it.codePointAt(0) in 0x3400..0x4DBF }
            assertTrue(extA.isEmpty(), "前缀 $pfx Top-10 不得出现扩展 A：$extA (top10=$top10)")
        }

        // 4. 21 难字效率红线
        fun strokesToTop5(ch: String): Int {
            val code = engine.canonicalCodeOf(ch) ?: error("缺字：$ch")
            for (k in 1..code.length) {
                if (ch in engine.candidates(code.substring(0, k), limit = 5)) return k
            }
            return code.length + 1
        }
        for (ch in listOf("的", "是", "我", "这", "说", "就", "没", "他")) {
            val k = strokesToTop5(ch)
            assertTrue(k <= 2, "超高频字「$ch」应 ≤2 画进 Top-5，实际=$k")
        }
        for (ch in listOf("你", "会", "看", "想", "为")) {
            val k = strokesToTop5(ch)
            assertTrue(k <= 3, "高频字「$ch」应 ≤3 画进 Top-5，实际=$k")
        }
        for (ch in listOf("都", "谢", "数", "赢", "餐")) {
            val k = strokesToTop5(ch)
            assertTrue(k <= 4, "难字「$ch」应 ≤4 画进 Top-5，实际=$k")
        }

        // 5. 20 例倒插笔容错探针（≥85% 进 Top-9）
        val variantProbes = listOf(
            "万" to "hpn", "方" to "nhpz", "火" to "npnn", "力" to "pz", "义" to "pnn",
            "为" to "pznn", "必" to "nnpzn", "长" to "hpzn", "片" to "pzhz", "出" to "szssz",
            "车" to "hzhz", "花" to "shhpsz", "草" to "shhszhhhs", "快" to "nsnzhpn", "情" to "nsnhhshszhh",
            "里" to "szhhshh", "重" to "phszhhshh", "区" to "hzpn", "医" to "hzpnhpnn", "母" to "zzhhn",
        )
        val variantHits = variantProbes.count { (ch, code) -> ch in engine.candidates(code, limit = 9) }
        assertTrue(variantHits >= 17, "倒插笔容错 Top-9 命中率需 ≥85%(17/20)，实际=$variantHits/20")

        // 6. 通配符探针（0 扩展 A 且高频命中）
        for (wild in listOf("h*", "h*s", "p*z", "sz*h", "h**", "*szh")) {
            val top10 = engine.candidates(wild, limit = 10)
            assertTrue(top10.isNotEmpty(), "通配符 $wild 不应为空")
            val extA = top10.filter { it.codePointAt(0) in 0x3400..0x4DBF }
            assertTrue(extA.isEmpty(), "通配符 $wild Top-10 不得含扩展 A：$extA")
        }
        val szStarH = engine.candidates("sz*h", limit = 5)
        assertTrue(szStarH.any { it in setOf("日", "目", "中", "国", "是", "口", "时", "里") }, "sz*h 前 5 应含高频目标：$szStarH")

        // 7. 真实上下文提权（中+sz→国、谢+nz→谢、不+sz→是、手+hs→机、电+nz→话、问+sz→题、工+ps→作、没+hp→有、时+ns→间、我+ps→的/们、如+sz→是/果）
        assertEquals("国", engine.candidates("sz", limit = 5, contextBoosts = StrokeContextBooster.build("中")).first())
        assertEquals("谢", engine.candidates("nz", limit = 5, contextBoosts = StrokeContextBooster.build("谢")).first())
        assertEquals("是", engine.candidates("sz", limit = 5, contextBoosts = StrokeContextBooster.build("不")).first())
        assertEquals("机", engine.candidates("hs", limit = 5, contextBoosts = StrokeContextBooster.build("手")).first())
        assertEquals("话", engine.candidates("nz", limit = 5, contextBoosts = StrokeContextBooster.build("电")).first())
        assertEquals("题", engine.candidates("sz", limit = 5, contextBoosts = StrokeContextBooster.build("问")).first())
        assertEquals("作", engine.candidates("ps", limit = 5, contextBoosts = StrokeContextBooster.build("工")).first())
        assertEquals("有", engine.candidates("hp", limit = 5, contextBoosts = StrokeContextBooster.build("没")).first())
        assertEquals("间", engine.candidates("ns", limit = 5, contextBoosts = StrokeContextBooster.build("时")).first())
        assertTrue(
            "们" in engine.candidates("ps", limit = 2, contextBoosts = StrokeContextBooster.build("我")),
            "我+ps 前2应包含「们」：${engine.candidates("ps", limit = 5, contextBoosts = StrokeContextBooster.build("我"))}",
        )
        assertTrue(
            "果" in engine.candidates("sz", limit = 2, contextBoosts = StrokeContextBooster.build("如")),
            "如+sz 前2应包含「果」：${engine.candidates("sz", limit = 5, contextBoosts = StrokeContextBooster.build("如"))}",
        )
        // 辶先写变体部首前缀（nzn / nzzn）能快速出高频辶字
        val zhouTop10 = engine.queryWithRadicals(listOf("nzn", "nzzn"), limit = 10).words
        assertTrue(zhouTop10.count { it in setOf("这", "过", "还", "进", "道", "通", "连", "送", "远", "近") } >= 3, "辶先写部首前缀应出高频辶字：$zhouTop10")

        // 8. P99 延迟压测（< 2ms）
        val benchQueries = sample30 + listOf("h*", "sz*h", "h**", "*szh", "nhpnn", "pszhhp", "hspnszh")
        // 预热
        for (q in benchQueries) engine.candidates(q, limit = 32)
        val latenciesNs = ArrayList<Long>(benchQueries.size * 10)
        repeat(10) {
            for (q in benchQueries) {
                val t0 = System.nanoTime()
                engine.candidates(q, limit = 32)
                latenciesNs.add(System.nanoTime() - t0)
            }
        }
        latenciesNs.sort()
        val p99Ms = latenciesNs[(latenciesNs.size * 99) / 100] / 1_000_000.0
        assertTrue(p99Ms < 2.0, "真实词库查询 P99 延迟超标：${p99Ms}ms")
    }

    @Test
    fun `高频规范全码锚点稳居首位且中间态杜绝低频与变体截胡`() {
        val engine = StrokeEngine.shared

        // 1. 9 大高频规范全码锚点必须 9/9 居 #1（不再被倒插笔变体或未写完长字压成 #2）
        val canonicalAnchors = listOf(
            "口" to "szh",
            "木" to "hspn",
            "月" to "pzhh",
            "飞" to "zpn",
            "几" to "pz",
            "反" to "hpzn",
            "五" to "hszh",
            "队" to "zspn",
            "公" to "pnzn",
        )
        for ((ch, code) in canonicalAnchors) {
            val top5 = engine.candidates(code, limit = 5)
            assertEquals(ch, top5.first(), "规范全码 $code 首选应为「$ch」，实际=$top5")
        }
        // 容错变体仍紧跟在规范全码之后（不破坏倒插笔可用性；pz 下规范全码 几/儿 排在变体 力 前）
        assertEquals("不", engine.candidates("hspn", limit = 5)[1])
        assertEquals("比", engine.candidates("pzhh", limit = 5)[1])
        val pzTop5 = engine.candidates("pz", limit = 5)
        assertEquals("儿", pzTop5[1], "pz 第二位应为同码规范字「儿」，实际=$pzTop5")
        assertTrue("力" in engine.candidates("pz", limit = 9), "pz 前 9 应保留倒插笔容错字「力」")

        // 2. 中间态不再被极低频/倒插笔变体短字截胡（卍>阿, 叼>哪, 匹>成, 币>他, 艹>起, 扎>去, 孔>经, 仆>们, 扑>连, 巨>更, 牙>两, 飞>以）
        val midAntiHijackProbes = listOf(
            "他" to "pszs",
            "去" to "hshz",
            "起" to "hshs",
            "成" to "hpzz",
            "阿" to "zshs",
            "哪" to "szhzh",
            "经" to "zzhz",
            "连" to "hzhsn",
            "更" to "hszhh",
            "两" to "hszp",
            "们" to "pssn",
            "以" to "znp",
        )
        for ((target, prefix) in midAntiHijackProbes) {
            val top5 = engine.candidates(prefix, limit = 5)
            assertEquals(target, top5.first(), "中间态前缀 $prefix 首选应为「$target」，实际=$top5")
        }

        // 3. 长余画上下文提权不得反超单画超高频精确字「一」或完整 3 画高频精确字「之」
        val afterWomenH = engine.candidates("h", limit = 5, contextBoosts = StrokeContextBooster.build("错我们"))
        assertEquals("一", afterWomenH.first(), "上文「错我们」+ h 首选仍应为「一」，实际=$afterWomenH")
        val afterGengxinNzn = engine.candidates("nzn", limit = 5, contextBoosts = StrokeContextBooster.build("件更新"))
        assertEquals("之", afterGengxinNzn.first(), "上文「件更新」+ nzn 首选应为「之」，实际=$afterGengxinNzn")

        // 4. 全 BMP 零漏字与高频粤语字「嘅」12/14 画双笔顺覆盖，且绝不污染 1~5 画普通话前缀
        assertTrue(engine.size >= 27_000, "全 BMP 词库唯一字数应 ≥ 27,000，实际=${engine.size}")
        for (ch in listOf("嘅", "佢", "喺", "咗", "咁", "啲", "嘢", "哋", "嗰", "嚟", "諗", "啱", "噃", "喎", "囉", "妳", "臺", "灣", "麼", "為", "説", "國")) {
            assertTrue(engine.containsChar(ch), "全 BMP 词库应收录「$ch」")
        }
        assertEquals("嘅", engine.candidates("szhzhhznhzpz", limit = 5).first(), "12 画规范码应首位直出「嘅」")
        assertTrue("嘅" in engine.candidates("szhpszhhpzhzpz", limit = 5), "14 画港台笔顺应命中「嘅」")
        assertTrue("嘅" in engine.candidates("szhzhhzn", limit = 9), "「嘅」写到第 8 画应已进入前 9")
        for (shortPfx in listOf("s", "sz", "szh", "szhz")) {
            assertFalse("嘅" in engine.candidates(shortPfx, limit = 10), "1~4 画前缀 $shortPfx 不得被「嘅」污染")
        }
        assertFalse("嘅" in engine.candidates("szhzh", limit = 5), "5 画前缀 szhzh 前 5 不得被「嘅」挤占")
    }
}
