// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class VoiceLmCorrectorTest {

    private class FakeLexicon : VoiceLmCorrector.Lexicon {
        private val charPy = mapOf(
            '当' to "dang", '我' to "wo", '掌' to "zhang", '涨' to "zhang", '长' to "chang",
            '按' to "an", '暗' to "an", '或' to "huo", '右' to "you", '键' to "jian",
            '你' to "ni", '了' to "le", '消' to "xiao", '息' to "xi", '之' to "zhi", '后' to "hou",
            '同' to "tong", '音' to "yin", '字' to "zi", '的' to "de", '是' to "shi",
            '识' to "shi", '别' to "bie", '上' to "shang", '语' to "yu", '所' to "suo",
            '有' to "you", '输' to "shu", '入' to "ru", '效' to "xiao", '果' to "guo",
            '避' to "bi", '让' to "rang", '必' to "bi", '然' to "ran", '逻' to "luo", '辑' to "ji",
            '就' to "jiu", '晢' to "zhe", '珖' to "guang", '折' to "zhe", '光' to "guang", '法' to "fa",
        )
        private val wordPy = mapOf(
            "长按" to "chang an",
            "识别" to "shi bie",
            "输入" to "shu ru",
            "所有" to "suo you",
            "语音" to "yu yin",
            "语音输入" to "yu yin shu ru",
            "效果" to "xiao guo",
            "暗了" to "an le",
            "消息" to "xiao xi",
            "之后" to "zhi hou",
            "避让" to "bi rang",
            "必然" to "bi ran",
            "逻辑" to "luo ji",
            "右键" to "you jian",
            "同音" to "tong yin",
            "折光" to "zhe guang",
            "输入法" to "shu ru fa",
        )
        private val weights = mapOf(
            "长按" to 2500,
            "识别" to 9800,
            "输入" to 15000,
            "所有" to 127289,
            "语音" to 20000,
            "语音输入" to 900,
            "效果" to 82035,
            "暗了" to 103,
            "消息" to 40000,
            "之后" to 60000,
            "避让" to 461,
            "必然" to 25000,
            "逻辑" to 18000,
            "右键" to 5000,
            "同音" to 3000,
            "折光" to 3000,
            "输入法" to 25000,
        )
        private val bySylChars: Map<String, List<Char>> = charPy.entries
            .groupBy({ it.value }, { it.key })
        private val bySylWords: Map<String, List<VoiceLmCorrector.WeightedWord>> = wordPy.entries
            .filter { it.key.length in 2..3 }
            .groupBy({ it.value }, { VoiceLmCorrector.WeightedWord(it.key, weights[it.key] ?: 0) })
            .mapValues { (_, list) -> list.sortedByDescending { it.weight } }
        private val prefix2 = mapOf("语音" to listOf("输入"))

        override fun charPinyin(ch: Char): String? = charPy[ch]
        override fun exactWordPinyin(word: String): String? = wordPy[word]
        override fun wordWeight(word: String): Int = weights[word] ?: 0
        override fun topCharsForSyllable(syllable: String): List<Char> = bySylChars[syllable].orEmpty()
        override fun topWordsForPinyin(pinyinKey: String): List<VoiceLmCorrector.WeightedWord> =
            bySylWords[pinyinKey].orEmpty()
        override fun fourCharSuffixesForPrefix2(prefix2: String): List<String> = this.prefix2[prefix2].orEmpty()
        override fun assocTwoCharNext(prev2: String, limit: Int): List<String> = emptyList()
        override fun allSyllables(): Collection<String> = bySylChars.keys
    }

    @Test
    fun `修复同音近音与搭配错字同时保护完整标准词与个人专有词`() {
        val scorer: (String, List<String>) -> FloatArray = { _, clauses ->
            FloatArray(clauses.size) { idx ->
                val c = clauses[idx]
                val len = c.length.coerceAtLeast(1).toFloat()
                var sc = -3.0f
                if ("长按" in c) sc += 7.0f / len
                if ("识别" in c) sc += 10.0f / len
                if ("语音输入" in c) sc += 6.0f / len
                if ("必然" in c) sc += 9.0f / len
                if ("折光" in c) sc += 15.0f / len
                sc
            }
        }
        val lm = VoiceLmCorrector(
            lexicon = FakeLexicon(),
            protectedWords = setOf("晢珖"),
            scorer = scorer,
        )

        assertEquals("当我长按或右键", lm.correct("当我掌按或右键"))
        assertEquals("你长按了消息之后", lm.correct("你涨暗了消息之后"))
        assertEquals("同音字的识别上", lm.correct("同音字的是别上"))
        assertEquals("语音输入的效果", lm.correct("语音所有的效果"))
        // 完整标准词「避让」不得被通用模糊音误改为「必然」
        assertEquals("消息避让逻辑", lm.correct("消息避让逻辑"))
        // 个人专有词「晢珖」受保护不得被改回「折光」
        assertEquals("就是晢珖输入法", lm.correct("就是晢珖输入法"))
    }
}
