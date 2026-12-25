package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class SpeechTextCleanTest {

    @Test
    fun `清理 SenseVoice 富文本标签和 nospeech`() {
        assertEquals("", SpeechTextClean.cleanSenseVoice("<|nospeech|>", "<|nospeech|>"))
        assertEquals(
            "今天天气不错！",
            SpeechTextClean.cleanSenseVoice("<|zh|><|NEUTRAL|><|Speech|><|withitn|>今 天 天 气 不 错 ！"),
        )
    }

    @Test
    fun `保留英文单词空格同时合并汉字 token 空格`() {
        assertEquals(
            "hello world 你好世界",
            SpeechTextClean.cleanStreaming("hello world 你 好 世 界"),
        )
        assertEquals(
            "我买了2个 iPhone 16",
            SpeechTextClean.cleanStreaming("我 买 了 2 个 iPhone 16"),
        )
    }

    @Test
    fun `SpeechPunctuationMode 键值解析与旧键映射`() {
        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromKey(null))
        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromKey(""))
        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromKey("auto"))
        assertEquals(SpeechPunctuationMode.OMIT_TRAILING, SpeechPunctuationMode.fromKey(" OMIT_TRAILING "))
        assertEquals(SpeechPunctuationMode.OMIT_ALL, SpeechPunctuationMode.fromKey("omit_all"))
        assertEquals(SpeechPunctuationMode.SPACE, SpeechPunctuationMode.fromKey("space"))
        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromKey("unknown"))

        assertEquals(SpeechPunctuationMode.AUTO, SpeechPunctuationMode.fromLegacyKeepPunctuation(true))
        assertEquals(SpeechPunctuationMode.SPACE, SpeechPunctuationMode.fromLegacyKeepPunctuation(false))
    }

    @Test
    fun `四态语音标点处理覆盖中英混排、数字与边界输入`() {
        // 1. AUTO 原样保留
        assertEquals("你好，世界！", SpeechTextClean.applyVoicePunctuation("你好，世界！", SpeechPunctuationMode.AUTO))

        // 2. OMIT_TRAILING 保留句中标点，剥离末尾连续句末/停顿标点与尾部空白
        assertEquals("你好，世界", SpeechTextClean.applyVoicePunctuation("你好，世界！", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("你好", SpeechTextClean.applyVoicePunctuation("你好？！  ", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("Hello, world", SpeechTextClean.applyVoicePunctuation("Hello, world! ", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("价格是3.14", SpeechTextClean.applyVoicePunctuation("价格是3.14。", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("你好", SpeechTextClean.applyVoicePunctuation("你好，。？！；：、", SpeechPunctuationMode.OMIT_TRAILING))

        // 3. OMIT_ALL 移除标点不补空格，保护小数点/千分位/前导小数点，保留英文词间距
        assertEquals("你好世界", SpeechTextClean.applyVoicePunctuation("你好，世界！", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("Hello world How are you", SpeechTextClean.applyVoicePunctuation("Hello, world! How are you?", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("价格是3.14和1,000元谢谢", SpeechTextClean.applyVoicePunctuation("价格是3.14和1,000元，谢谢！", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("花了$.99和.25美元", SpeechTextClean.applyVoicePunctuation("花了$.99和.25美元。", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("你好测试", SpeechTextClean.applyVoicePunctuation("“你好”（测试）", SpeechPunctuationMode.OMIT_ALL))

        // 4. SPACE 空格代替标点并折叠多余空白，保护小数点/千分位/前导小数点
        assertEquals("你好 世界", SpeechTextClean.applyVoicePunctuation("你好，世界！", SpeechPunctuationMode.SPACE))
        assertEquals("你好", SpeechTextClean.applyVoicePunctuation("你好？！", SpeechPunctuationMode.SPACE))
        assertEquals("Hello world How are you", SpeechTextClean.applyVoicePunctuation("Hello, world! How are you?", SpeechPunctuationMode.SPACE))
        assertEquals("价格是3.14和1,000元 谢谢", SpeechTextClean.applyVoicePunctuation("价格是3.14和1,000元，谢谢！", SpeechPunctuationMode.SPACE))
        assertEquals("花了$.99和.25美元", SpeechTextClean.applyVoicePunctuation("花了$.99和.25美元。", SpeechPunctuationMode.SPACE))
        assertEquals("你好 测试", SpeechTextClean.applyVoicePunctuation("“你好”（测试）", SpeechPunctuationMode.SPACE))

        // 5. 空字符串与纯标点输入
        for (mode in SpeechPunctuationMode.entries) {
            assertEquals("", SpeechTextClean.applyVoicePunctuation("", mode))
        }
        assertEquals("", SpeechTextClean.applyVoicePunctuation("，。？！", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("，。？！", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("，。？！", SpeechPunctuationMode.SPACE))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("   ", SpeechPunctuationMode.OMIT_TRAILING))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("   ", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("", SpeechTextClean.applyVoicePunctuation("   ", SpeechPunctuationMode.SPACE))

        // 6. normalizeCjkSpacing 兼容旧布尔参数与四态重载
        assertEquals(
            "价格是3.14和1,000元 谢谢",
            SpeechTextClean.normalizeCjkSpacing("价 格 是 3.14 和 1,000 元， 谢 谢！", keepPunctuation = false),
        )
        assertEquals(
            "价格是3.14和1,000元谢谢",
            SpeechTextClean.normalizeCjkSpacing("价 格 是 3.14 和 1,000 元， 谢 谢！", SpeechPunctuationMode.OMIT_ALL),
        )
        assertEquals(
            "价格是3.14和1,000元，谢谢",
            SpeechTextClean.normalizeCjkSpacing("价 格 是 3.14 和 1,000 元， 谢 谢！", SpeechPunctuationMode.OMIT_TRAILING),
        )

        // 7. MSIME 风格整理：缩写收紧、中文后半角标点转全角、英文句间补空格、时间与域名保护
        assertEquals("提一个 PR", SpeechTextClean.normalizeCjkSpacing("提 一 个 P R", true))
        assertEquals("今天是星期三。", SpeechTextClean.normalizeCjkSpacing("今天是星期三.", true))
        assertEquals("真的吗？", SpeechTextClean.normalizeCjkSpacing("真的吗?", true))
        assertEquals("monday. Today", SpeechTextClean.normalizeCjkSpacing("monday.Today", true))
        assertEquals("10:30开会", SpeechTextClean.applyVoicePunctuation("10:30开会。", SpeechPunctuationMode.OMIT_ALL))
        assertEquals("访问example.com下载v1.2", SpeechTextClean.applyVoicePunctuation("访问example.com，下载v1.2。", SpeechPunctuationMode.OMIT_ALL))
    }

    @Test
    fun `中文口语数字反归一化覆盖百分比日期时间小数与成语保护`() {
        assertEquals("今年增长了12.5%", SpeechTextClean.normalizeChineseNumbers("今年增长了百分之十二点五"))
        assertEquals("百分之百确定", SpeechTextClean.normalizeChineseNumbers("百分之百确定"))
        assertEquals("2026年第三季度", SpeechTextClean.normalizeChineseNumbers("二零二六年第三季度"))
        assertEquals("3月15日", SpeechTextClean.normalizeChineseNumbers("三月十五日"))
        assertEquals("明天上午10点半开会", SpeechTextClean.normalizeChineseNumbers("明天上午十点半开会"))
        assertEquals("下周二10点半开会", SpeechTextClean.normalizeChineseNumbers("下周二十点半开会"))
        assertEquals("星期三点菜", SpeechTextClean.normalizeChineseNumbers("星期三点菜"))
        assertEquals("重量0.5公斤", SpeechTextClean.normalizeChineseNumbers("重量零点五公斤"))
        assertEquals("编号12345", SpeechTextClean.normalizeChineseNumbers("编号一二三四五"))
        assertEquals("预算25000元", SpeechTextClean.normalizeChineseNumbers("预算两万五千元"))
        assertEquals("一举两得", SpeechTextClean.normalizeChineseNumbers("一举两得"))
        assertEquals("两个人", SpeechTextClean.normalizeChineseNumbers("两个人"))
    }

    @Test
    fun `口语数字 ITN 进阶边界：温度负数分数比例折扣版本幺字范围与缩写收紧`() {
        // 温度/负数/新增量词
        assertEquals("今天15度", SpeechTextClean.normalizeChineseNumbers("今天十五度"))
        assertEquals("零下5度很冷", SpeechTextClean.normalizeChineseNumbers("零下五度很冷"))
        assertEquals("温度降到-10", SpeechTextClean.normalizeChineseNumbers("温度降到负十"))
        assertEquals("差值-3.5", SpeechTextClean.normalizeChineseNumbers("差值负三点五"))
        assertEquals("全场85折", SpeechTextClean.normalizeChineseNumbers("全场八五折"))
        assertEquals("会员7.5折", SpeechTextClean.normalizeChineseNumbers("会员七点五折"))

        // 评分小数 vs 口语省略「分」的时钟消歧
        assertEquals("豆瓣评分8.5分", SpeechTextClean.normalizeChineseNumbers("豆瓣评分八点五分"))
        assertEquals("下午3点15开会", SpeechTextClean.normalizeChineseNumbers("下午三点十五开会"))
        assertEquals("早上8点05出发", SpeechTextClean.normalizeChineseNumbers("早上八点零五出发"))

        // 版本号与模型小数
        assertEquals("升级到版本3.2", SpeechTextClean.normalizeChineseNumbers("升级到版本三点二"))
        assertEquals("升级到版本2.0.1", SpeechTextClean.normalizeChineseNumbers("升级到版本二点零点一"))
        assertEquals("用了GPT4.5", SpeechTextClean.normalizeChineseNumbers("用了GPT四点五"))
        assertEquals("安装Python3.12", SpeechTextClean.normalizeChineseNumbers("安装Python三点十二"))

        // 分数、千分比、比例与一致范围
        assertEquals("大约2/3的人同意", SpeechTextClean.normalizeChineseNumbers("大约三分之二的人同意"))
        assertEquals("千分比3‰", SpeechTextClean.normalizeChineseNumbers("千分比千分之三"))
        assertEquals("屏幕比例16:9", SpeechTextClean.normalizeChineseNumbers("屏幕比例十六比九"))
        assertEquals("比分3:2获胜", SpeechTextClean.normalizeChineseNumbers("比分三比二获胜"))
        assertEquals("准备10到20个", SpeechTextClean.normalizeChineseNumbers("准备十到二十个"))
        assertEquals("大概5到10天", SpeechTextClean.normalizeChineseNumbers("大概五到十天"))

        // 口语「幺」在 3 位以上数字串中转 1，非数字词原样保留
        assertEquals("手机号13800138000", SpeechTextClean.normalizeChineseNumbers("手机号幺三八零零幺三八零零零"))
        assertEquals("拨打10086", SpeechTextClean.normalizeChineseNumbers("拨打幺零零八六"))
        assertEquals("别出幺蛾子", SpeechTextClean.normalizeChineseNumbers("别出幺蛾子"))

        // 成语保护
        assertEquals("一心一意做产品", SpeechTextClean.normalizeChineseNumbers("一心一意做产品"))
        assertEquals("百分百支持", SpeechTextClean.normalizeChineseNumbers("百分百支持"))
        assertEquals("不要三心二意", SpeechTextClean.normalizeChineseNumbers("不要三心二意"))

        // 小写与字母数字混排技术缩写收紧
        assertEquals("我在 VSCode 里调 GPT4o 的 API", SpeechTextClean.cleanStreaming("我在 v s code 里调 g p t 4 o 的 a p i"))
        assertEquals("I saw a dog", SpeechTextClean.cleanStreaming("I saw a dog"))
    }
}
