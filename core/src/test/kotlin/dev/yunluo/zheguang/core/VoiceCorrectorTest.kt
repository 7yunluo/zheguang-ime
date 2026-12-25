package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class VoiceCorrectorTest {

    @Test
    fun `基于个人词库纠正同音人名而不破坏正常句子`() {
        val dict = VoiceDictCorrector.build(
            targets = listOf(
                VoiceDictCorrector.Target("张伟", "zhang wei", VoiceDictCorrector.PRIORITY_MANUAL, 1),
                VoiceDictCorrector.Target("陈骁", "chen xiao", VoiceDictCorrector.PRIORITY_MANUAL, 1),
                VoiceDictCorrector.Target("遮光输入法", "zhe guang shu ru fa", VoiceDictCorrector.PRIORITY_IMPORTED, 1),
            ),
        )
        assertEquals("明天找张伟开会", dict.correct("明天找章伟开会"))
        assertEquals("请把文件发给陈骁，谢谢！", dict.correct("请把文件发给陈晓，谢谢！"))
        assertEquals("我在用遮光输入法打字", dict.correct("我在用哲光输入法打字"))
        assertEquals("今天天气真好", dict.correct("今天天气真好"))
    }

    @Test
    fun `模糊音纠错支持前后鼻音和平翘舌且尊重保护词`() {
        val dict = VoiceDictCorrector.build(
            targets = listOf(
                VoiceDictCorrector.Target("陈功", "chen gong", VoiceDictCorrector.PRIORITY_MANUAL, 1),
                VoiceDictCorrector.Target("林敏", "lin min", VoiceDictCorrector.PRIORITY_MANUAL, 1),
            ),
            fuzzyIds = setOf("eng_en", "ing_in", "n_l"),
            protectedWords = setOf("成功"),
        )
        // 「陈工」与「成公」不是保护词，可由模糊音纠正
        assertEquals("联系林敏", dict.correct("联系宁名"))
        // 「成功」在保护词里，模糊音不误改
        assertEquals("祝你成功", dict.correct("祝你成功"))
    }

    @Test
    fun `整句通顺度优先：绝不跨词边界把这里是输入法语音误改成历史和发语音`() {
        val dict = VoiceDictCorrector.build(
            targets = listOf(
                // 即使词库里有高优先级常见词「历史」「发语音」与手动专有名词「晢珖」
                VoiceDictCorrector.Target("历史", "li shi", VoiceDictCorrector.PRIORITY_MANUAL, 20),
                VoiceDictCorrector.Target("发语音", "fa yu yin", VoiceDictCorrector.PRIORITY_MANUAL, 10),
                VoiceDictCorrector.Target("晢珖", "zhe guang", VoiceDictCorrector.PRIORITY_MANUAL, 5),
            ),
            fuzzyIds = setOf("zh_z", "ch_c", "sh_s", "n_l", "ang_an", "eng_en", "ing_in"),
        )
        // 「这里」「输入法」「语音」「测试」都是完整词，绝不能跨词界拆成「这历史」「发语音」；
        // 但孤立同音段「折光」对齐词边界，可以正确纠偏为手动词「晢珖」。
        assertEquals("这里是晢珖输入法语音测试", dict.correct("这里是折光输入法语音测试"))
        assertEquals("这里是语音输入测试", dict.correct("这里是语音输入测试"))
        assertEquals("今天历史课去发语音", dict.correct("今天历史课去发语音"))
    }

    @Test
    fun `显式纠错规则支持英文边界与不连环替换`() {
        val rules = VoiceCorrectionRules.parse(
            """
            陈效 -> 陈骁
            cat = Cat
            A -> B
            B -> C
            """.trimIndent(),
        )
        assertEquals("请找陈骁", rules.apply("请找陈效"))
        assertEquals("Cat in category", rules.apply("cat in category"))
        assertEquals("B and C", rules.apply("A and B"))
    }

    @Test
    fun `联系人人名提取与同音优先纠偏`() {
        val names = ContactNameExtractor.extractChineseNames(
            listOf(
                "张伟（公司同事）",
                "01 李敏 - 产品",
                "Alice 王芳 13800138000",
                "张伟",
                "Bob",
                "李",
                "某部门超级无敌长备注名字",
            ),
        )
        assertEquals(listOf("张伟", "李敏", "王芳"), names)

        val dict = VoiceDictCorrector.build(
            targets = listOf(
                VoiceDictCorrector.Target("张微", "zhang wei", VoiceDictCorrector.PRIORITY_MANUAL, 10),
                VoiceDictCorrector.Target("张伟", "", VoiceDictCorrector.PRIORITY_CONTACT, 1),
            ),
        )
        // 同音候选冲突时，通讯录联系人「张伟」优先于普通词库「张微」
        assertEquals("找张伟开会", dict.correct("找章伟开会"))
    }

    @Test
    fun `个人上下词搭配消歧、高频个人专有词纠偏与词频保护`() {
        val assoc = ChineseAssociation.empty()
        repeat(5) { assoc.record("联系", "张微") }
        repeat(5) { assoc.record("找", "张伟") }
        repeat(3) { assoc.record("的", "面捕") }

        val weights = mapOf(
            "折光" to 3000,
            "有利" to 6611,
            "有理" to 1220,
            "明明" to 12311,
            "棉布" to 355,
        )
        val dict = VoiceDictCorrector.build(
            targets = listOf(
                VoiceDictCorrector.Target("晢珖", "zhe guang", VoiceDictCorrector.PRIORITY_LEARNED, 131, 8.8, true),
                VoiceDictCorrector.Target("折光", "zhe guang", VoiceDictCorrector.PRIORITY_LEARNED, 6, 1.9, true),
                VoiceDictCorrector.Target("由里", "you li", VoiceDictCorrector.PRIORITY_LEARNED, 60, 7.2, true),
                VoiceDictCorrector.Target("鸣鸣", "ming ming", VoiceDictCorrector.PRIORITY_LEARNED, 25, 6.8, true),
                VoiceDictCorrector.Target("历史", "li shi", VoiceDictCorrector.PRIORITY_LEARNED, 200, 9.2, true),
                VoiceDictCorrector.Target("张伟", "zhang wei", VoiceDictCorrector.PRIORITY_LEARNED, 10, 2.4, true),
                VoiceDictCorrector.Target("张微", "zhang wei", VoiceDictCorrector.PRIORITY_LEARNED, 10, 2.4, true),
                VoiceDictCorrector.Target("面捕", "mian bu", VoiceDictCorrector.PRIORITY_LEARNED, 4, 1.6, true),
            ),
            fuzzyIds = setOf("zh_z", "ch_c", "sh_s", "n_l", "ang_an", "eng_en", "ing_in"),
            personalBigrams = { prev, next -> assoc.pairCount(prev, next) },
            wordWeight = { w -> weights[w] ?: 0 },
        )

        // 高频非标准个人词可修正同音中频标准词，即使词库里也曾出现低频「折光」
        assertEquals("用晢珖输入法", dict.correct("用折光输入法"))
        // 高频日常标准词与未达强门槛的中频标准词绝不误改
        assertEquals("明明就是", dict.correct("明明就是"))
        assertEquals("有利", dict.correct("有利"))
        assertEquals("有理", dict.correct("有理"))
        assertEquals("理事会", dict.correct("理事会"))
        // 同音多候选按个人上下词搭配上下文消歧
        assertEquals("联系张微", dict.correct("联系章伟"))
        assertEquals("找张伟", dict.correct("找章伟"))
        // 个人二元搭配命中的上下文下自动纠偏
        assertEquals("的面捕", dict.correct("的棉布"))
    }

    @Test
    fun `自学习英文大小写还原避开路径域名且显式规则优先`() {
        val caseMap = VoiceCorrector.buildEnglishCaseMap(
            listOf(
                EnglishLearned.Entry("Windows", 32),
                EnglishLearned.Entry("GPT", 18),
                EnglishLearned.Entry("What", 20), // 常见停用词跳过
                EnglishLearned.Entry("Abc", 2),   // 次数不足 3 跳过
            ),
        )
        val vc = VoiceCorrector(
            dictCorrector = VoiceDictCorrector.EMPTY,
            rules = VoiceCorrectionRules.parse("msime -> MSIME\n"),
            englishCaseMap = caseMap,
        )
        assertEquals(
            "我在 Windows 上用 GPT 和 MSIME，看 windows.exe 和 example.com，what about abc",
            vc.apply("我在 windows 上用 gpt 和 msime，看 windows.exe 和 example.com，what about abc"),
        )
    }

    @Test
    fun `绝不跨词边界破坏情况直接识别并正确修复折光输入法`() {
        val weights = mapOf(
            "现在" to 80_000,
            "情况" to 71_116,
            "菜单" to 12_000,
            "直接" to 162_145,
            "整个" to 40_000,
            "图片" to 30_000,
            "盖住" to 1_200,
            "同音" to 3_000,
            "识别" to 9_800,
            "别上" to 75,
            "矿石" to 772,
            "绘制" to 4_443,
            "结巴" to 349,
            "折光" to 3_000,
            "输入法" to 25_000,
            "折光输入法" to 1_500,
        )
        val dict = VoiceDictCorrector.build(
            targets = listOf(
                VoiceDictCorrector.Target("的轻", "de qing", VoiceDictCorrector.PRIORITY_LEARNED, 1, 0.7, false),
                VoiceDictCorrector.Target("矿石", "kuang shi", VoiceDictCorrector.PRIORITY_LEARNED, 4, 1.6, true),
                VoiceDictCorrector.Target("绘制", "hui zhi", VoiceDictCorrector.PRIORITY_LEARNED, 17, 2.9, true),
                VoiceDictCorrector.Target("结巴", "jie ba", VoiceDictCorrector.PRIORITY_LEARNED, 1, 0.7, false),
                VoiceDictCorrector.Target("的是", "de shi", VoiceDictCorrector.PRIORITY_LEARNED, 26, 3.3, false),
                VoiceDictCorrector.Target("晢珖", "zhe guang", VoiceDictCorrector.PRIORITY_LEARNED, 131, 8.8, true),
                VoiceDictCorrector.Target("晢珖输入法", "zhe guang shu ru fa", VoiceDictCorrector.PRIORITY_LEARNED, 7, 4.1, true),
            ),
            fuzzyIds = setOf("zh_z", "ch_c", "sh_s", "n_l", "ang_an", "eng_en", "ing_in"),
            wordWeight = { w -> weights[w] ?: 0 },
        )
        assertEquals("现在的情况是菜单", dict.correct("现在的情况是菜单"))
        assertEquals("菜单会直接把整个图片盖住", dict.correct("菜单会直接把整个图片盖住"))
        assertEquals("同音字的识别上可能会有问题", dict.correct("同音字的识别上可能会有问题"))
        assertEquals("就是晢珖输入法的语音", dict.correct("就是折光输入法的语音"))
    }

    @Test
    fun `支持光标前上文消歧句首同音词与语音后编辑隐式学习`() {
        val assoc = ChineseAssociation.empty()
        repeat(5) { assoc.record("联系", "张微") }
        repeat(5) { assoc.record("找", "张伟") }
        val dict = VoiceDictCorrector.build(
            targets = listOf(
                VoiceDictCorrector.Target("张伟", "zhang wei", VoiceDictCorrector.PRIORITY_LEARNED, 10, 2.4, true),
                VoiceDictCorrector.Target("张微", "zhang wei", VoiceDictCorrector.PRIORITY_LEARNED, 10, 2.4, true),
            ),
            personalBigrams = { prev, next -> assoc.pairCount(prev, next) },
        )
        val vc = VoiceCorrector(dict)
        // 句首「章伟」依赖光标前上文「联系」消歧为「张微」，依赖「找」消歧为「张伟」
        assertEquals("张微开会", vc.apply("章伟开会", initialContext = "请帮我联系"))
        assertEquals("张伟开会", vc.apply("章伟开会", initialContext = "今天去找"))

        // 语音后编辑隐式学习：等长同音/近音编辑两次即晋升为规则，无关改写不误学
        val pyMap = mapOf(
            "折" to "zhe", "光" to "guang", "晢" to "zhe", "珖" to "guang",
            "陈" to "chen", "晓" to "xiao", "骁" to "xiao",
            "苹" to "ping", "果" to "guo", "香" to "xiang", "蕉" to "jiao",
        )
        val learner = PostVoiceEditLearner(promoteThreshold = 2) { w -> pyMap[w] }
        val obs1 = learner.recordPostVoiceEdit("我在用折光输入法", "我在用晢珖输入法")
        kotlin.test.assertNotNull(obs1)
        assertEquals("折光", obs1.wrong)
        assertEquals("晢珖", obs1.right)
        assertEquals(1, obs1.count)
        kotlin.test.assertFalse(obs1.shouldPromote)

        val obs2 = learner.recordPostVoiceEdit("试试折光语音", "试试晢珖语音")
        kotlin.test.assertNotNull(obs2)
        assertEquals(2, obs2.count)
        kotlin.test.assertTrue(obs2.shouldPromote)
        assertEquals("折光 -> 晢珖", obs2.formatRuleLine())
        assertEquals(listOf("折光" to "晢珖"), learner.promotedRules())

        // 读音毫不相干的内容改写（苹果 -> 香蕉）不得误学
        kotlin.test.assertNull(learner.recordPostVoiceEdit("我买苹果", "我买香蕉"))
    }
}
