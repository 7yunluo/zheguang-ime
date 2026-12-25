// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale

/** 一个颜文字分类。 */
data class KaomojiCategory(
    val id: String,
    val title: String,
    val items: List<String>,
)

/** 单条带中英/拼音关键词标注的颜文字记录。 */
data class KaomojiEntry(
    val text: String,
    val categoryId: String,
    val keywords: List<String>,
)

/**
 * 精选离线颜文字（Kaomoji）分类库与关键词检索。
 *
 * 既可供 Emoji 面板新增「颜文字」分组，也可供中英文打字时内联情感匹配（如 `kaixin` / `happy` / `哭哭` / `摊手`）。
 */
object KaomojiCatalog {

    private val entries: List<KaomojiEntry> = listOf(
        // 开心 / 卖萌
        KaomojiEntry("(ﾉ◕ヮ◕)ﾉ*:･ﾟ✧", "happy", listOf("开心", "高兴", "快乐", "撒花", "kaixin", "happy", "yay", "joy", "sparkles")),
        KaomojiEntry("٩(˃̶͈̀௰˂̶͈́)و", "happy", listOf("开心", "耶", "加油", "高兴", "kaixin", "happy", "yay", "cheer")),
        KaomojiEntry("(๑•̀ㅂ•́)و✧", "happy", listOf("加油", "冲", "棒", "必胜", "jiayou", "fighting", "go", "nice")),
        KaomojiEntry("ヽ(✿ﾟ▽ﾟ)ノ", "happy", listOf("开心", "欢迎", "撒花", "耶", "kaixin", "happy", "welcome")),
        KaomojiEntry("(≧▽≦)", "happy", listOf("开心", "哈哈", "笑", "kaixin", "haha", "laugh", "happy", "smile")),
        KaomojiEntry("(●'◡'●)", "happy", listOf("微笑", "开心", "可爱", "weixiao", "smile", "cute", "happy")),
        KaomojiEntry("ヾ(≧▽≦*)o", "happy", listOf("哈哈", "大笑", "激动", "haha", "excited", "happy")),
        KaomojiEntry("(*^▽^*)", "happy", listOf("笑", "开心", "smile", "happy", "glad")),
        KaomojiEntry("♪(´▽｀)", "happy", listOf("音乐", "开心", "哼歌", "music", "happy", "sing")),
        KaomojiEntry("(｡•̀ᴗ-)✧", "happy", listOf("眨眼", "ok", "搞定", "wink", "nice", "good")),

        // 害羞 / 撒娇
        KaomojiEntry("(⁄ ⁄•⁄ω⁄•⁄ ⁄)", "shy", listOf("害羞", "脸红", "不好意思", "haixiu", "shy", "blush")),
        KaomojiEntry("(*/ω＼*)", "shy", listOf("害羞", "捂脸", "不好意思", "haixiu", "wulian", "shy", "blush")),
        KaomojiEntry("(๑´ㅂ`๑)", "shy", listOf("卖萌", "可爱", "嘿嘿", "keai", "cute", "shy")),
        KaomojiEntry("(つ∀｀*)", "shy", listOf("害羞", "偷笑", "shy", "giggle")),
        KaomojiEntry("(｡･ω･｡)ﾉ♡", "shy", listOf("比心", "可爱", "贴贴", "cute", "love", "shy")),

        // 爱意 / 抱抱
        KaomojiEntry("(づ￣ 3￣)づ", "love", listOf("亲亲", "么么哒", "抱抱", "爱", "qinqin", "baobao", "kiss", "hug", "love")),
        KaomojiEntry("(｡♥‿♥｡)", "love", listOf("喜欢", "爱你", "爱心", "花痴", "xihuan", "aini", "love", "heart")),
        KaomojiEntry("(♡˙︶˙♡)", "love", listOf("爱", "喜欢", "心动", "love", "heart", "sweet")),
        KaomojiEntry("ヽ(愛´∀｀愛)ノ", "love", listOf("爱", "喜欢", "表白", "love", "heart")),
        KaomojiEntry("(つ´ω`)つ", "love", listOf("抱抱", "求抱抱", "摸摸", "baobao", "hug")),

        // 哭泣 / 委屈
        KaomojiEntry("o(╥﹏╥)o", "cry", listOf("哭", "哭哭", "大哭", "委屈", "难过", "kuku", "ku", "cry", "sad", "sob")),
        KaomojiEntry("(╥_╥)", "cry", listOf("哭", "难过", "流泪", "ku", "cry", "sad")),
        KaomojiEntry("(ಥ﹏ಥ)", "cry", listOf("感动", "哭", "泪目", "cry", "tears", "touched")),
        KaomojiEntry("(T_T)", "cry", listOf("哭", "伤心", "难过", "cry", "sad", "sorry")),
        KaomojiEntry("(｡•́︿•̀｡)", "cry", listOf("委屈", "难过", "不开心", "weiqu", "sad", "pout")),
        KaomojiEntry("(っ˘̩╭╮˘̩)っ", "cry", listOf("委屈", "求安慰", "难过", "sad", "cry", "comfort")),

        // 生气 / 掀桌
        KaomojiEntry("(╬▔皿▔)╯", "angry", listOf("生气", "愤怒", "气死", "shengqi", "angry", "mad", "rage")),
        KaomojiEntry("(╯°□°）╯︵ ┻━┻", "angry", listOf("掀桌", "生气", "崩溃", "抓狂", "xianzhuo", "angry", "tableflip", "rage")),
        KaomojiEntry("(`へ´*)ノ", "angry", listOf("哼", "生气", "不理你", "heng", "angry", "hmph")),
        KaomojiEntry("(눈_눈)", "angry", listOf("嫌弃", "白眼", "无语", "angry", "glare", "stare")),
        KaomojiEntry("┬─┬ノ( º _ ºノ)", "angry", listOf("冷静", "放桌", "别气", "calm", "unflip")),

        // 摊手 / 无语 / 疑问
        KaomojiEntry("""¯\_(ツ)_/¯""", "shrug", listOf("摊手", "无奈", "随便", "不知道", "tanshou", "shrug", "whatever", "idk")),
        KaomojiEntry("╮(╯▽╰)╭", "shrug", listOf("摊手", "无奈", "没办法", "tanshou", "wunai", "shrug", "sigh")),
        KaomojiEntry("(ー_ー)!!", "shrug", listOf("无语", "汗", "尴尬", "wuyu", "sweat", "awkward")),
        KaomojiEntry("(￣_,￣ )", "shrug", listOf("冷漠", "无语", "呵呵", "wuyu", "meh", "blank")),
        KaomojiEntry("(⊙_⊙)?", "shrug", listOf("疑问", "问号", "啥", "不懂", "yiwen", "what", "confused", "question")),
        KaomojiEntry("(・_・;)", "shrug", listOf("尴尬", "汗", "冷汗", "awkward", "nervous")),

        // 惊讶 / 震惊
        KaomojiEntry("Σ(っ °Д °;)っ", "shock", listOf("震惊", "吓一跳", "惊讶", "惊", "zhenjing", "shock", "omg", "surprised")),
        KaomojiEntry("(°ロ°)!", "shock", listOf("惊讶", "天哪", "卧槽", "shock", "wow", "omg")),
        KaomojiEntry("(⊙o⊙)", "shock", listOf("惊讶", "呆", "惊", "surprised", "wow")),
        KaomojiEntry("(ΩДΩ)", "shock", listOf("震惊", "崩溃", "惊呆", "shock", "omg")),

        // 动物 / 猫猫
        KaomojiEntry("(=^･ω･^=)", "animal", listOf("猫", "猫猫", "喵", "小猫", "mao", "miao", "cat", "kitty", "meow")),
        KaomojiEntry("ฅ^•ﻌ•^ฅ", "animal", listOf("猫", "喵", "猫爪", "可爱", "cat", "meow", "paw")),
        KaomojiEntry("(=・ω・=)", "animal", listOf("猫", "呆萌", "乖巧", "cat", "cute")),
        KaomojiEntry("ʕ•ᴥ•ʔ", "animal", listOf("熊", "小熊", "可爱", "xiong", "bear", "cute")),
        KaomojiEntry("(´・ω・｀)", "animal", listOf("小狗", "可怜", "呆萌", "dog", "puppy", "cute")),
        KaomojiEntry("(❍ᴥ❍ʋ)", "animal", listOf("狗", "狗狗", "汪", "gou", "dog", "puppy")),

        // 晚安 / 睡觉 / 摸鱼
        KaomojiEntry("(￣o￣) . z Z", "sleep", listOf("晚安", "睡觉", "困", "睡了", "wanan", "shuijiao", "sleep", "tired", "goodnight")),
        KaomojiEntry("(¦3[▓▓]", "sleep", listOf("睡觉", "躺平", "晚安", "被窝", "shuijiao", "tangping", "sleep", "bed")),
        KaomojiEntry("(-_-) zzz", "sleep", listOf("睡觉", "困", "无聊", "sleep", "zzz", "tired")),
        KaomojiEntry("(:3[▓▓]", "sleep", listOf("躺平", "摸鱼", "晚安", "sleep", "relax")),

        // 庆祝 / 感谢 / 告别
        KaomojiEntry("٩(ˊᗜˋ*)و", "cheer", listOf("庆祝", "太棒了", "好耶", "加油", "haoye", "cheer", "party", "awesome")),
        KaomojiEntry("ヾ(◍°∇°◍)ﾉﾞ", "cheer", listOf("谢谢", "感谢", "开心", "xiexie", "thanks", "thank", "yay")),
        KaomojiEntry("( ^_^ )/~~", "cheer", listOf("拜拜", "再见", "挥手", "baibai", "zaijian", "bye", "wave")),
        KaomojiEntry("(｡･ω･)ﾉﾞ", "cheer", listOf("你好", "嗨", "打招呼", "nihao", "hi", "hello", "wave")),
        KaomojiEntry("m(_ _)m", "cheer", listOf("抱歉", "对不起", "拜托", "谢谢", "duibuqi", "sorry", "please", "bow")),
    )

    private val categoryMeta: List<Pair<String, String>> = listOf(
        "happy" to "开心",
        "shy" to "害羞",
        "love" to "爱意",
        "cry" to "哭泣",
        "angry" to "生气",
        "shrug" to "摊手",
        "shock" to "惊讶",
        "animal" to "动物",
        "sleep" to "晚安",
        "cheer" to "打招呼",
    )

    /** 按分类整理好的颜文字列表（供面板分组渲染）。 */
    val categories: List<KaomojiCategory> by lazy {
        val grouped = entries.groupBy { it.categoryId }
        categoryMeta.mapNotNull { (id, title) ->
            val items = grouped[id]?.map { it.text }.orEmpty()
            if (items.isEmpty()) null else KaomojiCategory(id, title, items)
        }
    }

    /** 全部颜文字平铺列表。 */
    val all: List<String> by lazy { entries.map { it.text } }

    /**
     * 按中英文/拼音关键词检索颜文字：精确命中优先，其次前缀命中，再次子串命中。
     */
    fun search(query: String, limit: Int = 8): List<String> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty() || limit <= 0) return emptyList()
        val exact = LinkedHashSet<String>()
        val prefix = LinkedHashSet<String>()
        val contains = LinkedHashSet<String>()
        for (entry in entries) {
            var bestTier = 0
            for (kw in entry.keywords) {
                val k = kw.lowercase(Locale.ROOT)
                when {
                    k == q -> {
                        bestTier = 3
                        break
                    }
                    k.startsWith(q) && q.length >= 2 -> if (bestTier < 2) bestTier = 2
                    k.contains(q) && q.length >= 2 -> if (bestTier < 1) bestTier = 1
                }
            }
            when (bestTier) {
                3 -> exact += entry.text
                2 -> prefix += entry.text
                1 -> contains += entry.text
            }
        }
        val merged = ArrayList<String>(limit)
        for (bucket in listOf(exact, prefix, contains)) {
            for (item in bucket) {
                if (merged.size >= limit) return merged
                merged += item
            }
        }
        return merged
    }

    /**
     * 针对当前组字编码或前几条中文候选，给出最匹配的颜文字（供内联建议）。
     */
    fun forInput(
        input: String,
        topCandidates: List<String> = emptyList(),
        limit: Int = 3,
    ): List<String> {
        if (limit <= 0) return emptyList()
        val out = LinkedHashSet<String>(limit)
        val clean = input.trim().replace("'", "")
        if (clean.length >= 2) {
            for (item in search(clean, limit)) {
                out += item
                if (out.size >= limit) return out.toList()
            }
        }
        for (cand in topCandidates.take(4)) {
            for (item in search(cand, limit)) {
                out += item
                if (out.size >= limit) return out.toList()
            }
        }
        return out.toList()
    }
}
