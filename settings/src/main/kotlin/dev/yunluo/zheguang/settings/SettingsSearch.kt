// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import dev.yunluo.zheguang.core.FuzzyMatch

/**
 * 能搜到的一条设置项。
 *
 * @param page 点它要打开的页面，null 表示就留在设置首页（首页上的开关与信息行）
 * @param group 所在分组标题
 * @param title 行标题
 * @param description 行下面那句说明，搜索时也能查到
 * @param keywords 别名与相关词，搜索时一起比
 */
internal data class SettingsEntry(
    val page: SettingsPage?,
    val group: String,
    val title: String,
    val description: String = "",
    val keywords: List<String> = emptyList(),
) {
    /** 结果行下面那行小字：在哪一页的哪个分组。 */
    fun path(): String = if (page == null) "设置 › $group" else "${page.title} › $group"
}

/** 设置项索引与模糊搜索。 */
internal object SettingsSearch {

    /** 全部可搜设置项，按设置页里的顺序排。 */
    val entries: List<SettingsEntry> by lazy {
        homeEntries + keyboardEntries + inputEntries + dictionaryEntries + otherEntries
    }

    /** 首页的分类入口与个性化、其他两组。 */
    private val homeEntries = listOf(
        SettingsEntry(
            SettingsPage.KEYBOARD, "输入", "键盘",
            "布局与方案、按键行为、手写、实体键盘与多语言",
            listOf("布局", "方案", "实体键盘", "手写", "多语言", "按键", "标点"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "输入", "输入",
            "智能纠错、模糊音、简拼、联想与剪贴板",
            listOf("智能输入", "纠错", "模糊音", "简拼", "联想", "剪贴板", "emoji", "生僻字"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY, "输入", "词库",
            "用户词库、学习词、导入与下载的词库",
            listOf("用户词库", "导入", "下载", "学习", "屏蔽"),
        ),
        SettingsEntry(
            SettingsPage.FEEDBACK, "个性化", "音效与震动",
            "按键音效与震动反馈的强度",
            listOf("按键音", "震动", "触感", "音量"),
        ),
        SettingsEntry(
            null, "个性化", "液态玻璃",
            "导航栏、返回键与开关使用液态玻璃质感",
            listOf("玻璃", "底栏", "导航栏", "返回键", "搜索框"),
        ),
        SettingsEntry(
            SettingsPage.SYNC, "其他", "同步",
            "不同步、本地 WebDAV 或${dev.yunluo.zheguang.settings.sync.SyncEndpoints.CLOUD_BRAND}",
            listOf("云", "WebDAV", "备份", "词库同步", dev.yunluo.zheguang.settings.sync.SyncEndpoints.CLOUD_BRAND),
        ),
        SettingsEntry(
            null, "其他", "更新通道",
            "正式版发布新版本号时才更新，预览/构建版包含抢先体验改动",
            listOf("正式版", "预览版", "构建版", "更新"),
        ),
        SettingsEntry(
            null, "其他", "检查更新",
            "查服务器上有没有新版本，回到前台也会自动查",
            listOf("版本", "升级", "下载安装"),
        ),
        SettingsEntry(
            null, "其他", "更新提示",
            "在键盘工具栏图标上显示小红点，弹出键盘时快速检查更新",
            listOf("小红点", "提示", "更新"),
        ),
        SettingsEntry(null, "其他", "版本", "当前装的是哪个版本号", listOf("版本号")),
        SettingsEntry(
            null, "其他", "开源许可",
            "用到的开源项目与各自的协议",
            listOf("许可", "开源", "协议", "GPL", "Apache"),
        ),
    )

    /** 键盘页及其二级页（多语言、快捷标点、退格、手写）。 */
    private val keyboardEntries = listOf(
        SettingsEntry(
            SettingsPage.MULTILINGUAL, "语言", "多语言",
            "中文、English、日本語、粵語",
            listOf("语言", "中日英粤", "English", "日本語", "粵語", "粤语", "繁体"),
        ),
        SettingsEntry(SettingsPage.MULTILINGUAL, "已启用语言", "中文", "中文键盘", listOf("简体", "繁体", "汉字")),
        SettingsEntry(SettingsPage.MULTILINGUAL, "已启用语言", "English", "英文键盘", listOf("英文", "english", "英语")),
        SettingsEntry(SettingsPage.MULTILINGUAL, "已启用语言", "日本語", "日语全键罗马音", listOf("日语", "日本語", "罗马音", "jaroomaji")),
        SettingsEntry(
            SettingsPage.MULTILINGUAL, "已启用语言", "粵語", "粤拼全键，香港语言学学会粤拼方案",
            listOf("粤语", "粵語", "粤拼", "jyutping", "cantonese", "广东话"),
        ),
        SettingsEntry(SettingsPage.MULTILINGUAL, "切换方式", "语言键切换", "语言键按列表循环，或只在前两种语言之间互切", listOf("语言键", "切换", "循环")),
        SettingsEntry(
            SettingsPage.KEYBOARD, "输入方式", "键盘布局",
            "全拼、小鹤、自然码、微软、9 键 T9、笔画、仓颉、注音、手写与语音，左右滑动切换",
            listOf("26 键", "9 键 T9", "笔画", "仓颉", "注音", "手写", "九键", "输入方式", "滑动"),
        ),
        SettingsEntry(
            SettingsPage.KEYBOARD, "输入方式", "双拼方案",
            "小鹤、自然码或微软，选一个就切回 26 键",
            listOf("小鹤", "自然码", "微软", "全拼", "双拼"),
        ),
        SettingsEntry(
            SettingsPage.KEYBOARD, "按键", "移动光标",
            "长按空格拖动、键盘滑动或双指在键盘区左右滑动",
            listOf("光标", "空格", "滑动", "双指"),
        ),
        SettingsEntry(
            SettingsPage.KEYBOARD, "按键", "长按空格语音输入",
            "任意键盘长按空格说话，与长按空格移光标互斥",
            listOf("语音", "空格", "长按", "麦克风"),
        ),
        SettingsEntry(
            SettingsPage.VOICE, "离线语音模型", "离线语音模型",
            "下载 X-ASR（流式/离线）、SenseVoice 或强力降噪模型",
            listOf("语音", "离线", "SenseVoice", "X-ASR", "降噪", "GTCRN", "DPDFNet", "模型", "下载"),
        ),
        SettingsEntry(
            SettingsPage.VOICE, "交互入口", "自定义纠错词表与联系人",
            "读取通讯录人名或填写「错词 -> 正词」，优先替换人名与专有词",
            listOf("语音纠错", "联系人", "通讯录", "人名", "同音", "热词", "词库"),
        ),
        SettingsEntry(
            SettingsPage.VOICE, "AI 语音润色", "AI 语音润色",
            "识别定稿后用大模型去口吃、补标点、纠正口误与改口，支持多种预设风格与自定义接口",
            listOf("AI", "语音润色", "润色", "大模型", "口误", "改口", "标点", "OpenAI", "DeepSeek", "翻译"),
        ),
        SettingsEntry(
            SettingsPage.TRANSLATE, "即时翻译", "即时翻译",
            "键盘上方翻译栏，支持离线翻译与多种在线翻译接口",
            listOf("翻译", "即时翻译", "离线翻译", "在线翻译", "中英", "OpenAI", "DeepSeek", "讯飞"),
        ),
        SettingsEntry(
            SettingsPage.BACKSPACE, "按键", "退格",
            "长按连删、左滑清预编辑或连删、上滑清空输入框",
            listOf("删除", "连删", "快速删除", "清空输入框", "撤销"),
        ),
        SettingsEntry(
            SettingsPage.BACKSPACE, "长按退格", "删除速度",
            "按住退格每秒删几个字",
            listOf("长按", "连删", "速度"),
        ),
        SettingsEntry(
            SettingsPage.BACKSPACE, "长按退格", "连续删除",
            "关掉后长按只把组字删完就停手，不会再接着删输入框里的字",
            listOf("长按", "连删", "连续删除", "组字", "输入框"),
        ),
        SettingsEntry(
            SettingsPage.BACKSPACE, "左滑", "清空预编辑区域",
            "组字时左滑清掉整段正在组字的编码",
            listOf("预编辑", "组字", "左滑"),
        ),
        SettingsEntry(
            SettingsPage.BACKSPACE, "左滑", "快速删除",
            "按滑动距离连续删，英文一个词、中文一个字",
            listOf("左滑", "连删", "快速删除"),
        ),
        SettingsEntry(
            SettingsPage.BACKSPACE, "快速清空输入框", "上滑清空 / 下滑撤销",
            "按住退格上滑清空整个输入框，下滑把刚清掉的内容放回去",
            listOf("清空", "撤销", "上滑", "下滑"),
        ),
        SettingsEntry(
            SettingsPage.BACKSPACE, "重出候选", "退格时重新生成候选词",
            "上屏后按退格逐字删，并重放这个字自己的候选",
            listOf("退格", "重出候选", "逐字"),
        ),
        SettingsEntry(
            SettingsPage.KEYBOARD, "按键", "Shift 键分词",
            "组字时把 Shift 换成「分词」，关掉后改成在 Shift 上滑动分词",
            listOf("分词", "分隔符", "shift"),
        ),
        SettingsEntry(
            SettingsPage.KEYBOARD, "按键", "首字母大写",
            "英文输入句首时自动大写首字母",
            listOf("大写", "首字母", "自动大写", "英文", "shift", "句首"),
        ),
        SettingsEntry(
            SettingsPage.PUNCTUATION, "标点", "快捷标点",
            "26 键上滑或下滑标点、九键标点条与数字页符号条",
            listOf("标点", "符号", "上滑", "下滑", "成对符号"),
        ),
        SettingsEntry(
            SettingsPage.PUNCTUATION, "标点自动补全", "成对符号自动补全",
            "打左半边自动补右半边，光标停在中间",
            listOf("成对", "括号", "引号", "补全"),
        ),
        SettingsEntry(
            SettingsPage.PUNCTUATION, "26 键 · 字母键", "触发距离",
            "竖直滑动多远才触发标点，反向撤回用同一距离",
            listOf("触发距离", "滑动", "标点"),
        ),
        SettingsEntry(
            SettingsPage.PUNCTUATION, "9 键 · 左侧标点条", "9 键 · 左侧标点条",
            "九键左边那一条常用标点，可以增删和排序",
            listOf("九键", "标点条", "符号"),
        ),
        SettingsEntry(
            SettingsPage.PUNCTUATION, "123 页 · 左侧符号条", "123 页 · 左侧符号条",
            "数字页左列的数学常用符号",
            listOf("数字页", "符号条", "数学", "算式"),
        ),
        SettingsEntry(
            SettingsPage.HANDWRITING, "手写", "手写",
            "停笔多久出候选、边写边显示与全键盘书写",
            listOf("手写识别", "边写边显示", "笔迹", "画板"),
        ),
        SettingsEntry(
            SettingsPage.HANDWRITING, "识别", "停笔时长",
            "笔停多久之后出候选",
            listOf("停笔", "手写"),
        ),
        SettingsEntry(
            SettingsPage.HANDWRITING, "识别", "键盘手写",
            "在普通键盘上直接滑动手写，至少滑出两个键起笔，与滑动触发的功能互斥",
            listOf("手写", "键盘手写", "滑动手写"),
        ),
        SettingsEntry(
            SettingsPage.HANDWRITING, "识别", "全键盘书写",
            "整个键盘都是书写区，滑起来才是写字，按一下仍然是那颗键",
            listOf("手写", "全键盘", "书写"),
        ),
        SettingsEntry(
            SettingsPage.HANDWRITING, "识别", "叠字连写",
            "在同一位置连续叠写多个字，写新字时前一个字自动淡出并上屏",
            listOf("手写", "叠字", "叠写", "连写"),
        ),
        SettingsEntry(
            SettingsPage.HANDWRITING, "识别", "边写边显示",
            "每写一笔就显示当前认到的字，停笔后才落字",
            listOf("手写", "预览", "边写边显示"),
        ),
        SettingsEntry(
            SettingsPage.HANDWRITING, "识别", "标拼音读音",
            "候选后面标出读音，多音字用逗号隔开",
            listOf("手写", "读音", "拼音"),
        ),
        SettingsEntry(
            SettingsPage.KEYBOARD, "实体键盘", "只显示候选栏",
            "接上实体键盘时收起屏幕键盘，只留一条桌面式候选栏",
            listOf("实体键盘", "硬件键盘", "候选栏", "外接键盘"),
        ),
        SettingsEntry(
            SettingsPage.KEYBOARD, "实体键盘", "候选栏跟随光标",
            "候选栏浮在正在输入的文字旁边，不占应用底部空间",
            listOf("实体键盘", "悬浮", "跟随光标"),
        ),
        SettingsEntry(SettingsPage.KEYBOARD, "当前状态", "正在使用", "现在用的是哪套布局与方案", listOf("当前", "布局", "状态")),
    )

    /** 输入页及其二级页（智能纠错、模糊音）。 */
    private val inputEntries = listOf(
        SettingsEntry(
            SettingsPage.CORRECTION, "智能输入", "智能纠错",
            "纠正打错的拼音",
            listOf("纠错", "打错", "邻键", "漏键", "顺序"),
        ),
        SettingsEntry(
            SettingsPage.CORRECTION, "智能纠错", "启用智能纠错",
            "总开关，关掉后下面几种都不生效",
            listOf("纠错", "开关"),
        ),
        SettingsEntry(
            SettingsPage.CORRECTION, "纠错种类", "邻键纠错",
            "纠正按偏到旁边的键",
            listOf("邻键", "纠错"),
        ),
        SettingsEntry(
            SettingsPage.CORRECTION, "纠错种类", "顺序纠错",
            "纠正相邻两个字母打反",
            listOf("顺序", "打反", "纠错"),
        ),
        SettingsEntry(
            SettingsPage.CORRECTION, "纠错种类", "多键纠错",
            "纠正多打出一个字母",
            listOf("多键", "多按", "纠错"),
        ),
        SettingsEntry(
            SettingsPage.CORRECTION, "纠错种类", "漏键纠错",
            "纠正少打一个字母",
            listOf("漏键", "少打", "纠错"),
        ),
        SettingsEntry(
            SettingsPage.FUZZY, "智能输入", "模糊音",
            "zh/z、ch/c、sh/s、n/l、f/h、r/l 与前后鼻音",
            listOf("模糊音", "zh z", "ch c", "sh s", "n l", "f h", "r l", "an ang", "en eng", "in ing", "ian iang", "uan uang"),
        ),
        SettingsEntry(
            SettingsPage.FUZZY, "模糊音", "启用模糊音",
            "总开关，开着的几组规则才生效",
            listOf("模糊音", "开关"),
        ),
        SettingsEntry(
            SettingsPage.GRAMMAR_MODEL, "智能输入", "语言模型",
            "切换内置墨奇模型或可选下载万象 LTS 大模型",
            listOf("语言模型", "语法模型", "万象", "大模型", "墨奇", "整句", "预测", "gram", "可选下载"),
        ),
        SettingsEntry(
            SettingsPage.SENTENCE_GUESS, "智能输入", "智能预测",
            "停顿时由端侧离线模型预测可能想打的整句，独立于智能纠错",
            listOf("智能预测", "猜你想打", "错句", "错别字", "语义纠错", "整句纠错", "模型", "onnx", "macbert", "二号位", "气泡"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "智能输入", "Emoji 候选",
            "在候选词中显示适合的 emoji",
            listOf("emoji", "表情", "颜文字"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "智能输入", "简拼输入",
            "允许只输入声母匹配词组，全拼默认开启、双拼默认关闭",
            listOf("简拼", "声母", "首字母", "缩写", "全拼简拼", "双拼简拼"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "智能输入", "中英混输",
            "拼音里直接出英文单词",
            listOf("混输", "英文", "补全", "字母", "english"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "智能输入", "中英数字自动空格",
            "中文模式下在中英文或数字之间自动插入半角空格，按退格可撤回",
            listOf("自动空格", "空格", "盘古", "盘古化", "盘古之白", "中英", "数字", "混排"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "智能输入", "生僻字候选",
            "候选最后补上这个音节的生僻字",
            listOf("生僻字", "罕用字", "冷僻"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "智能输入", "算式计算",
            "数字页打算式，候选栏直接出结果",
            listOf("算式", "计算", "数字页", "加减", "乘除"),
        ),
        SettingsEntry(
            SettingsPage.QUICK_PHRASE, "快捷输入", "快捷短语",
            "常用短语存成卡片，点一下直接上屏；也能打名字出内容",
            listOf("短语", "模板", "常用语", "快捷输入", "打名字"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "联想", "中文联想",
            "打完一个词接着猜下一个词",
            listOf("联想", "下一词", "预测"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "联想", "英文联想",
            "英文输入时也给出上一词的常见后继",
            listOf("联想", "下一词", "英文"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "联想", "空格选择联想词",
            "联想行在第一位时，空格直接上屏那个词",
            listOf("空格", "联想", "上屏"),
        ),
        SettingsEntry(
            SettingsPage.INPUT, "剪贴板", "历史保留条数",
            "剪贴板历史最多留多少条",
            listOf("剪贴板", "历史", "条数", "复制"),
        ),
    )

    /** 词库页、用户词库页与同步页。 */
    private val dictionaryEntries = listOf(
        SettingsEntry(
            SettingsPage.DICTIONARY, "学习", "学习输入",
            "用过的词自动记进用户词库，打进候选最前面",
            listOf("学习", "自学习", "学习词"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY_USER, "用户词库", "用户词库",
            "手动词、学习词与导入的用户词库都在这里",
            listOf("用户词", "手动词", "学习词", "导入", "词频"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY_BLOCKED, "用户词库", "已屏蔽词",
            "长按删掉的词，在这里恢复",
            listOf("屏蔽", "删词", "恢复", "不再出现"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY, "添加", "导入词库",
            "词表、搜狗 / 百度 / 讯飞等输入法的词库备份，自动识别格式",
            listOf("导入", "词表", "用户词库备份", "搜狗", "百度", "讯飞", "scel"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY_DOWNLOAD, "添加", "下载常用词库",
            "从服务器挑几份现成的分类词库装上",
            listOf("下载词库", "分类词库", "搜狗"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY_SOGOU, "更多", "搜狗词库",
            "按分类浏览搜狗的词库并安装",
            listOf("搜狗", "分类", "下载"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY, "维护", "导出词库",
            "导成晢珖词表、Rime 词库或 Rime 用户词典",
            listOf("导出", "rdict", "userdb", "词表", "备份"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY, "维护", "重建学习词库",
            "学习词先备份成词表，再清掉 rime 侧并整份重推",
            listOf("重建", "学习词", "维护", "重推"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY, "维护", "清空手动词库",
            "手动添加的词全部删除，学习词与词库保留",
            listOf("清空", "手动词", "删除"),
        ),
        SettingsEntry(
            SettingsPage.DICTIONARY, "维护", "清空学过的词",
            "自动记下的词与 rime 的选词记录全部删除",
            listOf("清空", "学习词", "删除"),
        ),
        SettingsEntry(
            SettingsPage.SYNC, "同步方式", "同步方式",
            "不同步、本地 WebDAV 或${dev.yunluo.zheguang.settings.sync.SyncEndpoints.CLOUD_BRAND}",
            listOf("不同步", "WebDAV", "云端", dev.yunluo.zheguang.settings.sync.SyncEndpoints.CLOUD_BRAND, "同步"),
        ),
        SettingsEntry(
            SettingsPage.SYNC, "同步状态", "立即同步",
            "马上把用户词库与远端合并一次",
            listOf("同步", "马上", "手动同步"),
        ),
        SettingsEntry(
            SettingsPage.SYNC, "词库备份", "词库备份",
            "在本机存几份命名的词库快照，随时恢复",
            listOf("备份", "恢复", "快照"),
        ),
    )

    /** 统计、外观与特效的入口。 */
    private val otherEntries = listOf(
        SettingsEntry(
            SettingsPage.STATS_TODAY, "输入统计", "今日输入",
            "今天打了多少字、多快，按设备统计各端打字速度与字数",
            listOf("统计", "速度", "字数", "热力图", "每日", "按设备统计", "设备名称", "设备名"),
        ),
        SettingsEntry(
            SettingsPage.STATS_ANALYSIS, "输入统计", "输入分析",
            "按键落点、常见改错与按键排行",
            listOf("统计", "落点", "改错", "按键", "分析"),
        ),
        SettingsEntry(
            SettingsPage.STATS_WORDS, "输入统计", "输入词可视化",
            "今天、近 7 天与近 30 天的词云和高频词排行",
            listOf("统计", "词云", "输入词", "高频词", "词频"),
        ),
        SettingsEntry(
            null, "外观", "键盘外观",
            "背景图、工具栏与图标、贴图、字体、圆角与候选气泡",
            listOf("外观", "主题", "背景图", "工具栏", "图标", "头像", "七七", "贴图", "字体", "圆角", "透明度", "77ime"),
        ),
        SettingsEntry(
            null, "外观", "键面特效",
            "按键动作弹簧与键面颜色特效",
            listOf("特效", "动画", "粒子", "贴图", "弹簧"),
        ),
    )

    private val index by lazy {
        entries.map { entry -> entry to entryTexts(entry).map(FuzzyMatch::normalize) }
    }

    /** 按模糊匹配打分排序，一条都没命中时返回空。 */
    fun search(query: String, limit: Int = MAX_RESULTS): List<SettingsEntry> {
        if (query.isBlank()) return emptyList()
        val normalized = FuzzyMatch.normalize(query)
        val scored = index.mapNotNull { (entry, texts) ->
            val score = FuzzyMatch.bestScoreNormalized(normalized, texts)
            if (score > 0) entry to score else null
        }
        return scored.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    /** 一条都没搜到时给的近似项，按编辑距离从近到远。 */
    fun suggestions(query: String, limit: Int = MAX_SUGGESTIONS): List<SettingsEntry> {
        if (query.isBlank()) return emptyList()
        val allowed = FuzzyMatch.maxDistanceFor(query) + 1
        val normalized = FuzzyMatch.normalize(query)
        val scored = index.mapNotNull { (entry, texts) ->
            // 长度差就是编辑距离的下界，长说明和长粘贴无需逐字比较。
            var distance = allowed + 1
            for (text in texts) {
                if (kotlin.math.abs(text.length - normalized.length) >= distance) continue
                distance = minOf(distance, FuzzyMatch.distanceNormalized(normalized, text))
                if (distance == 0) break
            }
            if (distance <= allowed) entry to distance else null
        }
        return scored.sortedBy { it.second }.take(limit).map { it.first }
    }

    /** 一条设置项参与匹配的文本：标题、说明、分组、所在页名与别名。 */
    private fun entryTexts(entry: SettingsEntry): List<String> = buildList {
        add(entry.title)
        add(entry.description)
        add(entry.group)
        entry.page?.let { add(it.title) }
        addAll(entry.keywords)
    }

    /** 一次搜索最多摆几条结果。 */
    const val MAX_RESULTS = 8

    /** 一条都没有时摆几条「你要找的是不是」。 */
    const val MAX_SUGGESTIONS = 3
}
