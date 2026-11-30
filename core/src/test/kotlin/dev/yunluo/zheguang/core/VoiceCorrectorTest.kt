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
}
