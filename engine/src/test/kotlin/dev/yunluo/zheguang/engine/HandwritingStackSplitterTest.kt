// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.InkPoint
import dev.yunluo.zheguang.core.InkStroke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class HandwritingStackSplitterTest {

    private fun stroke(startMs: Long, durationMs: Long = 40L, vararg pts: Pair<Float, Float>): InkStroke {
        val count = pts.size.coerceAtLeast(1)
        return InkStroke(
            pts.mapIndexed { index, (x, y) ->
                val t = if (count == 1) startMs else startMs + durationMs * index / (count - 1)
                InkPoint(x, y, t)
            },
        )
    }

    private fun candidates(vararg pairs: Pair<String, Float>) =
        pairs.map { (text, score) -> HandwritingCandidate(text, score) }

    /** 按「起止笔画」查预设候选的模型，并用唯一 y/x 标记或索引表来区分区间。 */
    private class RangeFakeModel(
        private val indexOf: Map<InkStroke, Int>,
        private val answers: Map<Pair<Int, Int>, List<HandwritingCandidate>>,
        private val fallback: List<HandwritingCandidate> = listOf(HandwritingCandidate("乱", 0.05f)),
    ) {
        var calls = 0

        suspend fun probe(batch: List<InkStroke>): List<HandwritingCandidate> {
            calls++
            if (batch.isEmpty()) return emptyList()
            val start = indexOf.getValue(batch.first())
            val end = indexOf.getValue(batch.last()) + 1
            return answers[start to end] ?: fallback
        }
    }

    private fun modelFor(
        strokes: List<InkStroke>,
        answers: Map<Pair<Int, Int>, List<HandwritingCandidate>>,
        fallback: List<HandwritingCandidate> = candidates("乱" to 0.05f),
    ): RangeFakeModel {
        val map = HashMap<InkStroke, Int>(strokes.size)
        strokes.forEachIndexed { idx, s -> map[s] = idx }
        return RangeFakeModel(map, answers, fallback)
    }

    // region 防误触测试：绝不能在错误时机分字

    @Test
    fun `never splits left-right radical character like 好 even with pause and jump`() = runBlocking {
        // 「女」在左 [10..48, 15..85]，「子」在右 [52..90, 15..85]；女写完停 280ms 跳回右上方写子前两笔
        val strokes = listOf(
            stroke(1000L, 40L, 28f to 20f, 16f to 55f, 45f to 80f), // 𡿨
            stroke(1120L, 40L, 42f to 35f, 14f to 85f),              // 丿
            stroke(1240L, 40L, 10f to 45f, 48f to 40f),              // 一（收在右下/中右）
            stroke(1560L, 40L, 54f to 20f, 86f to 20f, 70f to 40f),  // 子第1笔 乛（停 280ms 且向上跳）
            stroke(1680L, 40L, 70f to 40f, 70f to 85f, 60f to 78f),  // 子第2笔 亅
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 5) to candidates("妇" to 0.14f), // 写到一半，整段分还很低
                (0 to 3) to candidates("女" to 0.92f),
                (3 to 5) to candidates("了" to 0.88f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.14f, probe = model::probe)
        assertNull(split, "左右结构写完左偏旁停顿并跳回右上方时绝不能切")
        assertEquals(0, model.calls, "左右不重叠应在几何阶段直接拦截，不应浪费推理")
    }

    @Test
    fun `never splits top-bottom character like 章 or 想 even with pause`() = runBlocking {
        // 「立」在上 [20..80, 10..42]，「早」在下 [20..80, 48..92]，中间停 300ms
        val strokes = listOf(
            stroke(1000L, 30L, 50f to 10f, 52f to 20f),
            stroke(1100L, 30L, 22f to 22f, 78f to 22f),
            stroke(1200L, 30L, 35f to 24f, 40f to 40f),
            stroke(1300L, 30L, 65f to 24f, 60f to 40f),
            stroke(1400L, 30L, 20f to 42f, 80f to 42f),
            // 停顿 300ms 写下半「早」前两笔
            stroke(1730L, 30L, 25f to 48f, 25f to 70f),
            stroke(1830L, 30L, 25f to 48f, 75f to 48f, 75f to 70f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 7) to candidates("章" to 0.16f),
                (0 to 5) to candidates("立" to 0.94f),
                (5 to 7) to candidates("口" to 0.55f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.16f, probe = model::probe)
        assertNull(split, "上下结构在纵向不重叠，绝不能拆")
        assertEquals(0, model.calls)
    }

    @Test
    fun `never splits enclosure character like 问 mid-writing`() = runBlocking {
        // 「门」外框 [10..90, 10..90] 3 笔，停 240ms 后往中间写「口」前 2 笔 [35..65, 38..68]
        val strokes = listOf(
            stroke(1000L, 30L, 22f to 12f, 28f to 22f),
            stroke(1100L, 30L, 14f to 26f, 14f to 88f),
            stroke(1200L, 30L, 34f to 16f, 86f to 16f, 86f to 88f),
            // 停 240ms 且向上跳进框中间
            stroke(1470L, 30L, 36f to 40f, 36f to 66f),
            stroke(1570L, 30L, 36f to 40f, 64f to 40f, 64f to 66f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 5) to candidates("问" to 0.12f),
                (0 to 3) to candidates("门" to 0.94f),
                (3 to 5) to candidates("厂" to 0.72f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.12f, probe = model::probe)
        assertNull(split, "半包围外框里写小内芯前两笔时绝不能把外框切出去")
    }

    @Test
    fun `never splits completed enclosure character like 问 or 因 when whole scores well`() = runBlocking {
        val strokes = listOf(
            stroke(1000L, 30L, 22f to 12f, 28f to 22f),
            stroke(1100L, 30L, 14f to 26f, 14f to 88f),
            stroke(1200L, 30L, 34f to 16f, 86f to 16f, 86f to 88f),
            stroke(1600L, 30L, 36f to 40f, 36f to 66f),
            stroke(1700L, 30L, 36f to 40f, 64f to 40f, 64f to 66f),
            stroke(1800L, 30L, 36f to 66f, 64f to 66f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 6) to candidates("问" to 0.88f),
                (0 to 3) to candidates("门" to 0.94f),
                (3 to 6) to candidates("口" to 0.95f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.88f, probe = model::probe)
        assertNull(split, "合并后本身是高分字时绝不拆")
        assertEquals(0, model.calls)
    }

    @Test
    fun `never splits single-stroke prefix characters like 百 or 白 or 千`() = runBlocking {
        // 「百」= 顶部「一」（1笔）+ 下方「白」（5笔），哪怕「一」后停顿 300ms 且全字暂低分也不拆
        val strokes = listOf(
            stroke(1000L, 30L, 15f to 20f, 85f to 20f),
            stroke(1330L, 30L, 50f to 22f, 42f to 36f),
            stroke(1430L, 30L, 24f to 36f, 24f to 88f),
            stroke(1530L, 30L, 24f to 36f, 76f to 36f, 76f to 88f),
            stroke(1630L, 30L, 24f to 62f, 76f to 62f),
            stroke(1730L, 30L, 24f to 88f, 76f to 88f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 6) to candidates("百" to 0.25f),
                (0 to 1) to candidates("一" to 0.96f),
                (1 to 6) to candidates("白" to 0.95f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.25f, probe = model::probe)
        assertNull(split, "1笔前缀如一/丿/丨绝不能单独切出去")
    }

    @Test
    fun `never splits single-stroke suffix like 旦 or 太 or 玉`() = runBlocking {
        // 「旦」= 「日」（4笔）+ 底部「一」（1笔），就算「日」写完停 350ms、整字暂低分也不拆
        val strokes = listOf(
            stroke(1000L, 30L, 24f to 16f, 24f to 70f),
            stroke(1100L, 30L, 24f to 16f, 76f to 16f, 76f to 70f),
            stroke(1200L, 30L, 24f to 43f, 76f to 43f),
            stroke(1300L, 30L, 24f to 70f, 76f to 70f),
            stroke(1680L, 30L, 14f to 85f, 86f to 85f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 5) to candidates("旦" to 0.28f),
                (0 to 4) to candidates("日" to 0.95f),
                (4 to 5) to candidates("一" to 0.96f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.28f, probe = model::probe)
        assertNull(split, "末尾只有1笔时绝不能把末笔切出去")
    }

    @Test
    fun `never splits slow steady single character with uniform stroke gaps`() = runBlocking {
        // 慢写单字：每笔都匀速停 260ms，同区域重叠书写，但节奏稳定没有任何异常换字停顿或大幅回跳
        val strokes = listOf(
            stroke(1000L, 40L, 20f to 20f, 80f to 20f),
            stroke(1300L, 40L, 50f to 20f, 50f to 85f),
            stroke(1600L, 40L, 25f to 45f, 75f to 45f),
            stroke(1900L, 40L, 22f to 65f, 78f to 65f),
            stroke(2200L, 40L, 18f to 85f, 82f to 85f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 5) to candidates("某" to 0.18f),
                (0 to 2) to candidates("十" to 0.92f),
                (2 to 5) to candidates("三" to 0.90f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.18f, probe = model::probe)
        assertNull(split, "匀速慢写的单字在没有节奏突增也没有起笔回跳时不该被拆分")
    }

    @Test
    fun `never splits overlapping strokes when combined character scores above threshold`() = runBlocking {
        // 「王」= 「二」+「丨」+「一」或「口」+「日」：合并后本来就是高分单字，绝不能切
        val strokes = listOf(
            stroke(1000L, 30L, 20f to 20f, 80f to 20f),
            stroke(1100L, 30L, 25f to 50f, 75f to 50f),
            stroke(1450L, 30L, 50f to 20f, 50f to 85f),
            stroke(1550L, 30L, 15f to 85f, 85f to 85f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 4) to candidates("王" to 0.91f),
                (0 to 2) to candidates("二" to 0.93f),
                (2 to 4) to candidates("土" to 0.70f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.91f, probe = model::probe)
        assertNull(split)
    }

    @Test
    fun `never splits rapid continuous stroke flow without pause or jump back`() = runBlocking {
        // 连续 80ms 间隔且顺着从上往下写（无向上回跳），绝不拆
        val strokes = listOf(
            stroke(1000L, 30L, 20f to 20f, 80f to 25f),
            stroke(1110L, 30L, 30f to 35f, 70f to 40f),
            stroke(1220L, 30L, 25f to 50f, 75f to 55f),
            stroke(1330L, 30L, 20f to 75f, 80f to 85f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 4) to candidates("乱" to 0.10f),
                (0 to 2) to candidates("二" to 0.90f),
                (2 to 4) to candidates("二" to 0.90f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.10f, probe = model::probe)
        assertNull(split, "80ms 顺手连续书写没有停顿也没有回跳时不该拆")
        assertEquals(0, model.calls)
    }

    @Test
    fun `never splits when split halves are weak or do not clearly beat whole`() = runBlocking {
        // 整段 0.30 分，即使有叠写与停顿，但后半段只有 0.40 分，未明显拉高时不切
        val strokes = listOf(
            stroke(1000L, 30L, 20f to 20f, 80f to 80f),
            stroke(1100L, 30L, 80f to 20f, 20f to 85f),
            stroke(1420L, 30L, 25f to 25f, 75f to 25f),
            stroke(1520L, 30L, 50f to 25f, 50f to 85f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 4) to candidates("义" to 0.30f),
                (0 to 2) to candidates("乂" to 0.65f),
                (2 to 4) to candidates("十" to 0.40f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.30f, probe = model::probe)
        assertNull(split, "两半中较低一方未能明显超越整段时不该勉强切")
    }

    // endregion

    // region 真叠字测试：同一位置连续写字必须准确切出

    @Test
    fun `splits two stacked characters written in same box with moderate pause`() = runBlocking {
        // 先在 [15..85, 15..85] 写「大」(3笔)，停 240ms 后在同一位置叠写「小」(3笔)
        val strokes = listOf(
            // 大
            stroke(1000L, 30L, 20f to 35f, 80f to 35f),
            stroke(1100L, 30L, 50f to 15f, 20f to 85f),
            stroke(1200L, 30L, 48f to 45f, 85f to 85f),
            // 停 240ms 跳回顶部写「小」
            stroke(1470L, 30L, 50f to 18f, 50f to 82f),
            stroke(1570L, 30L, 30f to 42f, 18f to 68f),
            stroke(1670L, 30L, 70f to 42f, 84f to 68f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 6) to candidates("乱" to 0.08f),
                (0 to 3) to candidates("大" to 0.91f),
                (3 to 6) to candidates("小" to 0.89f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.08f, probe = model::probe)
        assertNotNull(split)
        assertEquals(3, split.splitAt)
        assertEquals("大", split.prefixCandidates.first().text)
    }

    @Test
    fun `splits fast stacked characters via jump-back signal even at 120ms gap`() = runBlocking {
        // 写得飞快，字间只停了 120ms，但最后一笔从右下角(85,88)直接跳回左上角(22,18)叠写下一字
        val strokes = listOf(
            // 三
            stroke(1000L, 30L, 25f to 22f, 75f to 22f),
            stroke(1090L, 30L, 28f to 52f, 72f to 52f),
            stroke(1180L, 30L, 18f to 85f, 85f to 88f),
            // 仅停 120ms，从 (85,88) 跳回 (22,18) 叠写「王」前两笔
            stroke(1330L, 30L, 22f to 18f, 78f to 18f),
            stroke(1420L, 30L, 50f to 18f, 50f to 84f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 5) to candidates("乱" to 0.06f),
                (0 to 3) to candidates("三" to 0.92f),
                (3 to 5) to candidates("干" to 0.68f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.06f, probe = model::probe)
        assertNotNull(split)
        assertEquals(3, split.splitAt)
        assertEquals("三", split.prefixCandidates.first().text)
    }

    @Test
    fun `splitChain separates three stacked characters in one batch`() = runBlocking {
        // 连续叠写 3 个字：「十」(2笔) + 「大」(3笔) + 「小」(3笔)
        val strokes = listOf(
            // 十 [0..2)
            stroke(1000L, 30L, 18f to 48f, 82f to 48f),
            stroke(1100L, 30L, 50f to 15f, 50f to 88f),
            // 大 [2..5)
            stroke(1380L, 30L, 20f to 36f, 82f to 36f),
            stroke(1480L, 30L, 50f to 16f, 18f to 86f),
            stroke(1580L, 30L, 48f to 45f, 84f to 86f),
            // 小 [5..8)
            stroke(1880L, 30L, 50f to 16f, 50f to 85f),
            stroke(1980L, 30L, 30f to 42f, 18f to 68f),
            stroke(2080L, 30L, 70f to 42f, 85f to 68f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 8) to candidates("乱" to 0.03f),
                (0 to 5) to candidates("乱" to 0.07f),
                (2 to 8) to candidates("乱" to 0.06f),
                (0 to 2) to candidates("十" to 0.94f),
                (2 to 5) to candidates("大" to 0.91f),
                (5 to 8) to candidates("小" to 0.89f),
            ),
        )
        val segments = HandwritingStackSplitter().splitChain(strokes, probe = model::probe)
        assertEquals(3, segments.size)
        assertEquals(listOf(2, 3, 3), segments.map { it.size })
    }

    @Test
    fun `scale invariance holds across phone and tablet canvas sizes`() = runBlocking {
        val base = listOf(
            stroke(1000L, 30L, 20f to 35f, 80f to 35f),
            stroke(1100L, 30L, 50f to 15f, 20f to 85f),
            stroke(1200L, 30L, 48f to 45f, 85f to 85f),
            stroke(1480L, 30L, 50f to 18f, 50f to 82f),
            stroke(1580L, 30L, 30f to 42f, 18f to 68f),
            stroke(1680L, 30L, 70f to 42f, 84f to 68f),
        )
        val scaled = base.map { s ->
            InkStroke(s.points.map { p -> p.copy(x = p.x * 10f, y = p.y * 10f) })
        }
        val model = modelFor(
            scaled,
            mapOf(
                (0 to 6) to candidates("乱" to 0.08f),
                (0 to 3) to candidates("大" to 0.91f),
                (3 to 6) to candidates("小" to 0.89f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(scaled, wholeScore = 0.08f, probe = model::probe)
        assertNotNull(split)
        assertEquals(3, split.splitAt)
    }

    @Test
    fun `slow writer triggers split only when pause exceeds internal rhythm`() = runBlocking {
        // 字内每笔本来就慢（间隔 280ms），字间停 520ms 才切；停 300ms 不切
        val slowNotSplit = listOf(
            stroke(1000L, 30L, 20f to 35f, 80f to 35f),
            stroke(1310L, 30L, 50f to 15f, 50f to 85f),
            // 只隔 300ms 且没有大幅回跳（从 50,85 到 45,65 只有小幅上移）
            stroke(1640L, 30L, 45f to 65f, 20f to 85f),
            stroke(1950L, 30L, 50f to 45f, 85f to 85f),
        )
        val modelNo = modelFor(
            slowNotSplit,
            mapOf(
                (0 to 4) to candidates("乱" to 0.12f),
                (0 to 2) to candidates("十" to 0.90f),
                (2 to 4) to candidates("人" to 0.85f),
            ),
        )
        assertNull(
            HandwritingStackSplitter().findSplit(slowNotSplit, wholeScore = 0.12f, probe = modelNo::probe),
            "跟字内节奏相当的 300ms 间隔不该当成换字停顿",
        )

        val slowWithPause = listOf(
            stroke(1000L, 30L, 20f to 35f, 80f to 35f),
            stroke(1310L, 30L, 50f to 15f, 50f to 85f),
            // 明显停顿 550ms
            stroke(1890L, 30L, 45f to 65f, 20f to 85f),
            stroke(2200L, 30L, 50f to 45f, 85f to 85f),
        )
        val modelYes = modelFor(
            slowWithPause,
            mapOf(
                (0 to 4) to candidates("乱" to 0.12f),
                (0 to 2) to candidates("十" to 0.90f),
                (2 to 4) to candidates("人" to 0.85f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(slowWithPause, wholeScore = 0.12f, probe = modelYes::probe)
        assertNotNull(split)
        assertEquals(2, split.splitAt)
    }

    @Test
    fun `splits real-world stacked 好 and 吗 even when whole fusion keeps 好 around 0_45`() = runBlocking {
        // 复现真机数据：5 笔「好」+「吗」叠在同一区域，FUSION 仍把整段打到 0.45 左右的「好」
        val strokes = listOf(
            // 好 (s0..s4)
            stroke(1000L, 273L, 822f to 190f, 874f to 601f),
            stroke(1417L, 129L, 886f to 353f, 729f to 518f),
            stroke(1693L, 124L, 659f to 337f, 954f to 292f),
            stroke(1997L, 351L, 935f to 213f, 1124f to 535f),
            stroke(2470L, 129L, 904f to 390f, 1269f to 363f),
            // 吗前 3 笔「口」(s5..s7)
            stroke(3471L, 126L, 680f to 283f, 712f to 451f),
            stroke(3766L, 244L, 728f to 250f, 914f to 430f),
            stroke(4172L, 126L, 750f to 423f, 907f to 381f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 8) to candidates("好" to 0.45f),
                (0 to 5) to candidates("好" to 0.90f),
                (5 to 8) to candidates("口" to 0.88f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.45f, probe = model::probe)
        assertNotNull(split, "5 笔好叠写口时不应被当成外框或整字拦住")
        assertEquals(5, split.splitAt)
        assertEquals("好", split.prefixCandidates.first().text)
    }

    @Test
    fun `early split cuts first char after 2 overlapping strokes of complex second char`() = runBlocking {
        // 先写「天」（4笔，高分），停 260ms 后叠写复杂字「爽」的前 2 笔：右半自身尚未成字，但整段时序分已崩跌
        val strokes = listOf(
            // 天
            stroke(1000L, 30L, 599f to 173f, 947f to 230f),
            stroke(1140L, 30L, 572f to 303f, 901f to 325f),
            stroke(1280L, 30L, 773f to 195f, 609f to 439f),
            stroke(1420L, 30L, 737f to 362f, 919f to 526f),
            // 停 260ms 叠写「爽」前 2 笔
            stroke(1710L, 30L, 550f to 161f, 669f to 588f),
            stroke(1850L, 30L, 683f to 325f, 496f to 486f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 6) to candidates("乱" to 0.07f),
                (0 to 4) to candidates("天" to 0.88f),
                (4 to 6) to candidates("厂" to 0.14f), // 复杂字前2笔还认不成一个字
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.07f, probe = model::probe)
        assertNotNull(split, "复杂第二字刚起手 2 笔导致前字序列分崩跌时应尽早切出前字并淡出")
        assertEquals(4, split.splitAt)
        assertEquals("天", split.prefixCandidates.first().text)
    }

    @Test
    fun `never splits inside left-right 好 even after next overlapping char starts on the left`() = runBlocking {
        // 复现真机 Block 3：女(s0..s2) + 子(s3..s4) + 下一字第1笔在左侧(s5)，不能在 s2/s3 间把「女」误切出去
        val strokes = listOf(
            // 女 [446..863]
            stroke(1000L, 40L, 689f to 135f, 774f to 581f),
            stroke(1150L, 40L, 777f to 283f, 484f to 452f),
            stroke(1260L, 40L, 446f to 347f, 857f to 257f),
            // 子 [779..1347]（与女几乎不重叠，gap=107ms）
            stroke(1407L, 40L, 831f to 243f, 797f to 504f),
            stroke(1520L, 40L, 779f to 388f, 1347f to 396f),
            // 下一字第 1 笔落在左侧 [586..666]，停 347ms
            stroke(1907L, 40L, 586f to 159f, 638f to 535f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 6) to candidates("如" to 0.24f),
                (0 to 3) to candidates("不" to 0.72f),
                (3 to 6) to candidates("加" to 0.60f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.24f, probe = model::probe)
        assertNull(split, "第 2 字第 1 笔跳回左侧时绝不能反向把第 1 个合体字的左偏旁切走")
    }

    @Test
    fun `splits immediately at stroke 2 of second char when whole drops to 0_30 after 427ms pause`() = runBlocking {
        // 复现真机我+是：前字「我」高分完成，停顿 427ms 后叠写「是」前两笔，时序分跌到 0.30 应立刻切出「我」
        val strokes = listOf(
            // 我 (6 笔)
            stroke(1000L, 40L, 760f to 180f, 560f to 240f),
            stroke(1150L, 40L, 520f to 310f, 880f to 290f),
            stroke(1290L, 40L, 690f to 210f, 690f to 520f),
            stroke(1430L, 40L, 520f to 420f, 760f to 350f),
            stroke(1570L, 40L, 780f to 170f, 920f to 520f),
            stroke(1710L, 40L, 910f to 320f, 750f to 490f),
            // 停顿 427ms 后叠写「是」前两笔
            stroke(2177L, 40L, 640f to 200f, 650f to 340f),
            stroke(2320L, 40L, 640f to 200f, 840f to 200f, 840f to 340f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 8) to candidates("我" to 0.30f),
                (0 to 6) to candidates("我" to 0.88f),
                (6 to 8) to candidates("厂" to 0.20f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(strokes, wholeScore = 0.30f, probe = model::probe)
        assertNotNull(split, "长停顿叠写第 2 字第 2 笔导致整段跌到 0.30 时应立即切出前字")
        assertEquals(6, split.splitAt)
        assertEquals("我", split.prefixCandidates.first().text)
    }

    @Test
    fun `splits at stroke 2 of second char even when whole still reports first char at 0_87`() = runBlocking {
        // 复现真机 你(7笔) + 好(前2笔)：序列模型仍报 whole=你(0.87)，但因与前字同名且分没涨，在写第2字第2笔时前字就开始淡出
        val strokes = listOf(
            // 你 (7 笔，前字 0.92)
            stroke(1000L, 40L, 580f to 160f, 430f to 360f),
            stroke(1140L, 40L, 560f to 250f, 560f to 550f),
            stroke(1280L, 40L, 690f to 130f, 590f to 290f),
            stroke(1420L, 40L, 630f to 220f, 920f to 340f),
            stroke(1560L, 40L, 760f to 260f, 750f to 580f),
            stroke(1700L, 40L, 720f to 390f, 600f to 470f),
            stroke(1840L, 40L, 840f to 400f, 960f to 580f),
            // 停顿 250ms 并回跳叠写「好」前两笔
            stroke(2130L, 40L, 680f to 170f, 750f to 520f),
            stroke(2280L, 40L, 760f to 300f, 610f to 450f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 9) to candidates("你" to 0.87f),
                (0 to 7) to candidates("你" to 0.92f),
                (7 to 9) to candidates("女" to 0.35f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(
            strokes,
            wholeScore = 0.87f,
            wholeText = "你",
            probe = model::probe,
        )
        assertNotNull(split, "写第 2 字前 2 笔时哪怕序列仍保留第 1 字高分，也应把第 1 字切出并开始淡出")
        assertEquals(7, split.splitAt)
        assertEquals("你", split.prefixCandidates.first().text)
    }

    @Test
    fun `never splits single char when adding strokes boosts same character confidence`() = runBlocking {
        // 同名但加了笔画后置信度明显升高（如「我」补完后 0.72 -> 0.94），说明还在完善同一个字，绝不能拆
        val strokes = listOf(
            stroke(1000L, 40L, 760f to 180f, 560f to 240f),
            stroke(1150L, 40L, 520f to 310f, 880f to 290f),
            stroke(1290L, 40L, 690f to 210f, 690f to 520f),
            stroke(1430L, 40L, 520f to 420f, 760f to 350f),
            stroke(1750L, 40L, 780f to 170f, 920f to 520f),
            stroke(1890L, 40L, 910f to 320f, 750f to 490f),
        )
        val model = modelFor(
            strokes,
            mapOf(
                (0 to 6) to candidates("我" to 0.94f),
                (0 to 4) to candidates("我" to 0.72f),
                (4 to 6) to candidates("戈" to 0.45f),
            ),
        )
        val split = HandwritingStackSplitter().findSplit(
            strokes,
            wholeScore = 0.94f,
            wholeText = "我",
            probe = model::probe,
        )
        assertNull(split, "加笔后同字置信度明显提升时说明还在写同一个字，不能误拆")
    }

    // endregion
}
