// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CorrectionCoverageTest {

    @Test
    fun readsPartialTailAcceptsHalfFinishedLastSyllable() {
        assertTrue(CorrectionCoverage.readsPartialTail("yi lu shun feng en", "yilushunfe"))
    }

    @Test
    fun readsPartialTailRejectsUnrelatedInput() {
        assertFalse(CorrectionCoverage.readsPartialTail("ni hao an pai", "nihap"))
    }

    @Test
    fun readsPartialTailRejectsSyllableBoundary() {
        assertFalse(CorrectionCoverage.readsPartialTail("zen me ba ba", "zenmeba"))
        assertFalse(CorrectionCoverage.readsPartialTail("shou dao o", "shoudaoo"))
    }

    @Test
    fun readsPartialTailAcceptsMiddleOfLastSyllable() {
        assertTrue(CorrectionCoverage.readsPartialTail("zen me ba ba", "zenmebab"))
    }

    @Test
    fun coversWithReadableTailAcceptsReadableRemainder() {
        assertTrue(CorrectionCoverage.coversWithReadableTail("ji", "jigo"))
        assertTrue(CorrectionCoverage.coversWithReadableTail("huo", "huodo"))
        assertTrue(CorrectionCoverage.coversWithReadableTail("ni hao", "nihaoma"))
    }

    @Test
    fun coversWithReadableTailRejectsUnreadableRemainder() {
        assertFalse(CorrectionCoverage.coversWithReadableTail("ni hao", "nihap"))
    }

    @Test
    fun coversWithReadableTailOnlyHandlesLongerInput() {
        assertFalse(CorrectionCoverage.coversWithReadableTail("", "jigo"))
        assertFalse(CorrectionCoverage.coversWithReadableTail("ji gou", ""))
        assertFalse(CorrectionCoverage.coversWithReadableTail("ji gou", "jigou"))
        assertFalse(CorrectionCoverage.coversWithReadableTail("ji gou", "jigo"))
        assertFalse(CorrectionCoverage.coversWithReadableTail("huo dong o", "huodo"))
    }

    @Test
    fun partialTailCasesUseFirstCriterion() {
        assertTrue(CorrectionCoverage.readsPartialTail("ji gou", "jigo"))
        assertTrue(CorrectionCoverage.readsPartialTail("huo dong o", "huodo"))
    }

    @Test
    fun readsAsAbbreviationAcceptsInitials() {
        assertTrue(CorrectionCoverage.readsAsAbbreviation("wo ye chi fan", "wychifan"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("wei shen me", "wsm"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("zhe guang shu ru fa", "zg"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("jin tian tian qi ran hou", "jttqrh"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("de ni yao si", "dnysi"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("wo shi", "ws"))
        // 末音节打了一半、或者正好停在音节交界，都算读得通
        assertTrue(CorrectionCoverage.readsAsAbbreviation("wo ye chi fan", "wychif"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("wo ye chi fan", "wychi"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("jin tian tian qi", "jintiantianq"))
        // 前面完整拼音 + 后面简拼的混打照常放行
        assertTrue(CorrectionCoverage.readsAsAbbreviation("ni hao bu zhi dao", "nihaobzd"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("wo bu zhi dao le", "wobzdle"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("wo men yi qi qu chi fan", "womenyqqchifan"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("ni zai gan shen me", "nizaigansm"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("zhe ge zen me ban", "zhegezmban"))
    }

    @Test
    fun readsAsAbbreviationRejectsTypedThenAbbreviated() {
        // 前半截整个打、后半截只剩首字母，是读错了不是简拼
        assertFalse(CorrectionCoverage.readsAsAbbreviation("wo men neng", "womn"))
        assertFalse(CorrectionCoverage.readsAsAbbreviation("ni hui an pai", "nihap"))
        assertFalse(CorrectionCoverage.readsAsAbbreviation("jin ti an mo", "jintiam"))
        // 中间哪一段对不上就不是简拼
        assertFalse(CorrectionCoverage.readsAsAbbreviation("dian hua", "dianhuq"))
        assertFalse(CorrectionCoverage.readsAsAbbreviation("jin tian", "jintain"))
        // 把未成音节的声母+元音硬拆成「声母简拼 + 零声母元音」不是简拼，是打错了
        assertFalse(CorrectionCoverage.readsAsAbbreviation("zhe ou guan nan guo", "zhognguo"))
        assertFalse(CorrectionCoverage.readsAsAbbreviation("gan ou guo nei zuo", "gognzuo"))
        assertFalse(CorrectionCoverage.readsAsAbbreviation("ba er gan niu kui", "begnkui"))
        assertFalse(CorrectionCoverage.readsAsAbbreviation("ren ai guo nei bu", "ragnbu"))
        // 真正的零声母简拼（开头元音或非音节前缀组合）照旧通过
        assertTrue(CorrectionCoverage.readsAsAbbreviation("an quan", "aq"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("ou zhou", "oz"))
        assertTrue(CorrectionCoverage.readsAsAbbreviation("guo jia an quan", "gjaq"))
        assertFalse(CorrectionCoverage.readsAsAbbreviation("ni hao", ""))
        assertFalse(CorrectionCoverage.readsAsAbbreviation("", "nihao"))
    }

    @Test
    fun readsCoversAbbreviationAndPartialTail() {
        assertTrue(CorrectionCoverage.reads("wo ye chi fan", "wychifan"))
        assertTrue(CorrectionCoverage.reads("wo ye chi fan", "wychi"))
        assertTrue(CorrectionCoverage.reads("wei shen me", "wsm"))
        assertTrue(CorrectionCoverage.reads("yi lu shun feng en", "yilushunfe"))
        assertFalse(CorrectionCoverage.reads("wo men neng", "womn"))
        assertFalse(CorrectionCoverage.reads("ni hui an pai", "nihap"))
        assertFalse(CorrectionCoverage.reads("", "nihao"))
        // j/q/x/y 后的 ü 用 v 打，也能对上词库里的 u 读音
        assertTrue(CorrectionCoverage.reads("xue sheng", "xvesh"))
        assertTrue(CorrectionCoverage.reads("xue sheng", "xvesheng"))
        assertTrue(CorrectionCoverage.reads("xue", "xvegao"))
        assertTrue(CorrectionCoverage.reads("ju", "jv"))
    }
}
