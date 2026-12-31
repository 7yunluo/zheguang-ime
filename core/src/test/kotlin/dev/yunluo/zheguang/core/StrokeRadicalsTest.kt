// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 笔画智能偏旁部首表与步进组字状态机测试。 */
class StrokeRadicalsTest {

    @Test
    fun `部首表非空且所有编码均为合法五笔画码`() {
        assertTrue(StrokeRadicals.all.size >= 30)
        assertEquals(listOf("亻", "氵", "木"), StrokeRadicals.PREVIEW_MARKS)
        val glyphs = StrokeRadicals.all.map { it.glyph }
        assertEquals(glyphs.size, glyphs.distinct().size, "部首字形存在重复")
        for (radical in StrokeRadicals.all) {
            assertTrue(radical.code.length >= 2, "部首编码至少 2 画：${radical.glyph}")
            assertTrue(radical.code.all { it in StrokeKeys.ALPHABET }, "非法主码：${radical.glyph}=${radical.code}")
            for (variant in radical.variants) {
                assertTrue(
                    variant.all { it in StrokeKeys.ALPHABET },
                    "非法变体码：${radical.glyph}=$variant",
                )
            }
            assertEquals(radical.code, radical.allCodes.first())
            assertEquals(radical.allCodes.size, radical.allCodes.distinct().size)
        }
        // 与 stroke_dict.tsv.gz 核验表对齐：心不含 pznn（避免误召回「为」），辶/阝/礻/衤 含完整变体
        assertEquals(listOf("nznn", "znnn", "nnzn"), StrokeRadicals.findByGlyph("心")?.allCodes)
        assertEquals(listOf("nzn", "nzzn"), StrokeRadicals.findByGlyph("辶")?.allCodes)
        assertEquals(listOf("zs", "zzs"), StrokeRadicals.findByGlyph("阝")?.allCodes)
        assertEquals(listOf("nzsn", "nhpsn"), StrokeRadicals.findByGlyph("礻")?.allCodes)
        assertEquals(listOf("nzspn", "nhpspn"), StrokeRadicals.findByGlyph("衤")?.allCodes)
    }

    @Test
    fun `空闲与前缀过滤按高频序返回严格更长的偏旁`() {
        val idle = StrokeRadicals.radicalsForPrefix("", maxResults = 12)
        assertEquals(12, idle.size)
        assertEquals(listOf("亻", "氵", "木", "口"), idle.take(4).map { it.glyph })

        // 打 1 画点（n）应立即筛出 氵 / 讠 / 宀 / 辶 / 门 / 广 / 忄 等点起笔部首
        val afterN = StrokeRadicals.radicalsForPrefix("n", maxResults = 20).map { it.glyph }
        assertTrue(listOf("氵", "讠", "宀", "辶", "门", "忄").all { it in afterN }, "n 后缺高频部首：$afterN")
        assertTrue("亻" !in afterN && "木" !in afterN)

        // 打 2 画点点（nn）进一步聚焦 氵 / 宀 / 忄，不再出现仅 2 画的 讠(nz) / 冫(nh)
        val afterNN = StrokeRadicals.radicalsForPrefix("nn", maxResults = 20).map { it.glyph }
        assertTrue(listOf("氵", "宀", "忄").all { it in afterNN })
        assertTrue("讠" !in afterNN && "冫" !in afterNN)

        // 已打完完整 氵(nnh) 后不再重复返回等长的 氵 本身
        val afterNNH = StrokeRadicals.radicalsForPrefix("nnh", maxResults = 20).map { it.glyph }
        assertTrue("氵" !in afterNNH)

        // 容错变体前缀也能命中：nnn 命中 氵（wait: 长度相等不算严格更长），ns 命中 门(nsz) 与 忄(变体 nsn)
        val afterNS = StrokeRadicals.radicalsForPrefix("ns", maxResults = 20).map { it.glyph }
        assertEquals("门", afterNS.first())
        assertTrue("忄" in afterNS)

        // 通配符前缀匹配：*s 命中 ps(亻) / zs(阝) 等 2+ 画且第 2 画为竖的更长部首
        val afterWildS = StrokeRadicals.radicalsForPrefix("*s", maxResults = 20).map { it.glyph }
        assertTrue("木" in afterWildS && "艹" in afterWildS && "扌" in afterWildS)
        assertTrue("亻" !in afterWildS) // ps 与 *s 等长，不需再补
    }

    @Test
    fun `空闲点部首与一步退格撤销整个部首`() {
        val state = StrokeCompositionState()
        val water = StrokeRadicals.findByGlyph("氵")!!

        assertTrue(state.isEmpty)
        assertEquals("nnh", state.applyRadical(water))
        assertEquals("nnh", state.code)
        assertEquals("氵", state.displayText())
        assertEquals(water, state.activeRadical)
        assertEquals(listOf("nnh", "nnn"), state.activeRadicalCodes)
        assertEquals("", state.suffixAfterRadical)
        assertEquals(listOf("nnh", "nnn"), state.queryCodes())

        // 续打 1 画横，再打 1 画折笔
        assertTrue(state.appendStroke('h'))
        assertTrue(state.appendStroke('z'))
        assertEquals("nnhhz", state.code)
        assertEquals("氵一㇜", state.displayText())
        assertEquals("氵一ㄥ", state.displayText(StrokeKeys.FALLBACK_HZ_CHAR))
        assertEquals(listOf("nnh", "nnn"), state.activeRadicalCodes)
        assertEquals("hz", state.suffixAfterRadical)
        assertEquals(listOf("nnhhz", "nnnhz"), state.queryCodes())

        // 退格 1 次删 z，再退 1 次删 h，第 3 次一键撤销整个 氵（无需按 3 次退格）
        assertTrue(state.backspace())
        assertEquals("nnhh", state.code)
        assertEquals("氵一", state.displayText())

        assertTrue(state.backspace())
        assertEquals("nnh", state.code)
        assertEquals("氵", state.displayText())

        assertTrue(state.backspace())
        assertTrue(state.isEmpty)
        assertEquals("", state.code)
        assertEquals("", state.displayText())
        assertNull(state.activeRadical)
        assertEquals(emptyList(), state.activeRadicalCodes)
        assertFalse(state.backspace())
    }

    @Test
    fun `前缀补全语义不重复拼接且退格精确退回补全前状态`() {
        val state = StrokeCompositionState()
        val water = StrokeRadicals.findByGlyph("氵")!!

        // 用户先手动打 1 画点 n，再点左侧过滤出的 氵(nnh)
        state.appendStroke('n')
        assertEquals("n", state.code)
        assertEquals("丶", state.displayText())

        assertEquals("nnh", state.applyRadical(water))
        // 必须是 nnh（补全前缀），绝不是 nnnh！
        assertEquals("nnh", state.code)
        assertEquals("氵", state.displayText())
        assertEquals(listOf("nnh", "nnn"), state.activeRadicalCodes)

        // 退格 1 次：精确退回补全前的 n（丶）
        assertTrue(state.backspace())
        assertEquals("n", state.code)
        assertEquals("丶", state.displayText())
        assertNull(state.activeRadical)

        // 再退格 1 次：清空
        assertTrue(state.backspace())
        assertTrue(state.isEmpty)
    }

    @Test
    fun `续接次级部件与连续前缀补全均可逐步撤销`() {
        val state = StrokeCompositionState()
        val water = StrokeRadicals.findByGlyph("氵")!!
        val mouth = StrokeRadicals.findByGlyph("口")!!

        // 氵 + 口（续接次级部件，用于如「河/海/活」等左+右结构）
        state.applyRadical(water)
        state.applyRadical(mouth)
        assertEquals("nnhszh", state.code)
        assertEquals("氵口", state.displayText())
        assertEquals(listOf("nnh", "nnn"), state.activeRadicalCodes)
        assertEquals("szh", state.suffixAfterRadical)
        assertEquals(listOf("nnhszh", "nnnszh"), state.queryCodes())

        // 退格 1 次撤掉整个 口
        assertTrue(state.backspace())
        assertEquals("nnh", state.code)
        assertEquals("氵", state.displayText())

        // 连续两次前缀补全：h -> 土(hsh) -> 走(hshshpn)
        state.clear()
        val earth = StrokeRadicals.findByGlyph("土")!!
        val walk = StrokeRadicals.findByGlyph("走")!!
        state.appendStroke('h')
        state.applyRadical(earth)
        assertEquals("hsh", state.code)
        assertEquals("土", state.displayText())

        state.applyRadical(walk)
        assertEquals("hshshpn", state.code)
        assertEquals("走", state.displayText())

        assertTrue(state.backspace())
        assertEquals("hsh", state.code)
        assertEquals("土", state.displayText())

        assertTrue(state.backspace())
        assertEquals("h", state.code)
        assertEquals("一", state.displayText())
    }

    @Test
    fun `非法字符被忽略且支持从纯编码同步恢复`() {
        val state = StrokeCompositionState()
        assertFalse(state.appendStroke('a'))
        assertFalse(state.appendStroke('1'))
        assertTrue(state.isEmpty)

        state.resetFromRawCode("hs*z")
        assertEquals("hs*z", state.code)
        assertEquals("一丨*㇜", state.displayText())
        assertNull(state.activeRadical)
        assertEquals(listOf("hs*z"), state.queryCodes())
    }
}
