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
            '跑' to "pao", '得' to "de", '地' to "de", '很' to "hen", '快' to "kuai",
            '在' to "zai", '再' to "zai", '去' to "qu", '一' to "yi", '次' to "ci",
            '做' to "zuo", '作' to "zuo", '好' to "hao", '他' to "ta", '她' to "ta", '它' to "ta",
            '那' to "na", '哪' to "na", '因' to "yin", '应' to "ying", '为' to "wei", '工' to "gong",
            '莫' to "mo", '名' to "ming", '奇' to "qi", '其' to "qi", '妙' to "miao",
            '不' to "bu", '可' to "ke", '思' to "si", '意' to "yi", '议' to "yi",
            '今' to "jin", '天' to "tian", '欢' to "huan", '缓' to "huan", '存' to "cun",
            '清' to "qing", '理' to "li", '下' to "xia",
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
            "很快" to "hen kuai",
            "一次" to "yi ci",
            "很好" to "hen hao",
            "因为" to "yin wei",
            "工作" to "gong zuo",
            "莫名" to "mo ming",
            "奇妙" to "qi miao",
            "莫名其妙" to "mo ming qi miao",
            "不可思议" to "bu ke si yi",
            "缓存" to "huan cun",
            "清理" to "qing li",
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
            "很快" to 50000,
            "一次" to 80000,
            "很好" to 60000,
            "因为" to 90000,
            "工作" to 90000,
            "莫名" to 5000,
            "奇妙" to 4000,
            "莫名其妙" to 12000,
            "不可思议" to 15000,
            "缓存" to 8000,
            "清理" to 12000,
        )
        private val bySylChars: Map<String, List<Char>> = charPy.entries
            .groupBy({ it.value }, { it.key })
        private val bySylWords: Map<String, List<VoiceLmCorrector.WeightedWord>> = wordPy.entries
            .filter { it.key.length in 2..4 }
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

    @Test
    fun `真实词表 OOV 回归：含生僻字珖的子句绝不中止整窗纠错`() {
        // 读取随包真实 rerank-vocab.json 验证「珖」确为词表外字符
        val vocabFile = java.io.File("../engine-handwriting/src/main/assets/rerank/rerank-vocab.json")
        val vocabJson = if (vocabFile.isFile) vocabFile.readText(Charsets.UTF_8) else ""
        val inRealVocab: (String) -> Boolean = if (vocabJson.isNotEmpty()) {
            { s -> s.all { ch -> vocabJson.contains("\"$ch\"") } }
        } else {
            { s -> !s.contains('珖') }
        }
        kotlin.test.assertFalse(inRealVocab("珖"), "预期「珖」不在 rerank-vocab 中")
        kotlin.test.assertTrue(inRealVocab("识别"))

        val scorer: (String, List<String>) -> FloatArray = { _, clauses ->
            FloatArray(clauses.size) { idx ->
                val c = clauses[idx]
                val len = c.length.coerceAtLeast(1).toFloat()
                var sc = -3.0f
                if ("识别" in c) sc += 10.0f / len
                if ("折光" in c) sc += 15.0f / len
                sc
            }
        }
        val lm = VoiceLmCorrector(
            lexicon = FakeLexicon(),
            protectedWords = setOf("晢珖"),
            scorer = scorer,
            inVocab = inRealVocab,
        )
        // 旧版因整窗 !inVocab("就是晢珖输入法的是别上") 直接跳过，「是别」无法修复；新版仅保护「珖」并修复同窗内「是别」->「识别」
        assertEquals("就是晢珖输入法的识别上", lm.correct("就是晢珖输入法的是别上"))
    }

    @Test
    fun `支持左侧编辑框上文、高频功能易混字及四字成语纠错`() {
        val scorer: (String, List<String>) -> FloatArray = { ctx, clauses ->
            FloatArray(clauses.size) { idx ->
                val c = clauses[idx]
                val len = c.length.coerceAtLeast(1).toFloat()
                var sc = -3.0f
                if ("跑得很快" in c) sc += 8.0f / len
                if ("再去一次" in c) sc += 8.0f / len
                if ("做得很好" in c) sc += 8.0f / len
                if ("他去哪了" in c) sc += 8.0f / len
                if ("莫名其妙" in c) sc += 10.0f / len
                if ("不可思议" in c) sc += 10.0f / len
                // 仅当收到左上下文「帮我把代码里的」时，句首「缓存清理一下」才大幅胜出
                if (ctx.endsWith("帮我把代码里的") && c.startsWith("缓存")) sc += 9.0f / len
                // 刻意给高频词微弱扰动，验证不会误改「因为」「工作」
                if ("应为" in c) sc += 4.0f / len
                if ("工做" in c) sc += 4.0f / len
                sc
            }
        }
        val lm = VoiceLmCorrector(lexicon = FakeLexicon(), scorer = scorer)

        assertEquals("他跑得很快", lm.correct("他跑的很快"))
        assertEquals("明天再去一次", lm.correct("明天在去一次"))
        assertEquals("他做得很好", lm.correct("他做的很好"))
        assertEquals("他去哪了", lm.correct("他去那了"))
        assertEquals("真是莫名其妙", lm.correct("真是莫名奇妙"))
        assertEquals("太不可思议了", lm.correct("太不可思意了"))
        // 完整高频词不得被易混字集合误伤
        assertEquals("因为工作很快", lm.correct("因为工作很快"))
        // 左上下文生效：无上文不改，有上文时修复句首「欢存 -> 缓存」
        assertEquals("欢存清理一下", lm.correct("欢存清理一下", initialContext = ""))
        assertEquals("缓存清理一下", lm.correct("欢存清理一下", initialContext = "帮我把代码里的"))
    }
}
