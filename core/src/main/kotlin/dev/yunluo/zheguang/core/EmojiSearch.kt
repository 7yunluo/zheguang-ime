// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale

/** 一条带双语/拼音标签的离线表情索引项。 */
data class EmojiEntry(
    val emoji: String,
    val keywords: List<String>,
)

/**
 * 离线双语 Emoji + 颜文字检索与英文内联表情建议引擎（纯 Kotlin JVM）。
 *
 * 支持：
 * 1. 中文词、拼音与英文关键词毫秒级离线搜索（`happy` / `fire` / `开心` / `kaixin` / `哭哭`）；
 * 2. 英文输入模式下按单词精确/前缀推荐表情（`love` → ❤️、`fire` → 🔥、`haha` → 😂）；
 * 3. 人像/手势表情的 5 档 Fitzpatrick 肤色变体生成（供 Emoji 面板长按选择）。
 */
object EmojiSearch {

    private val SKIN_TONE_MODIFIERS: List<String> = listOf(
        "\uD83C\uDFFB", // 🏻
        "\uD83C\uDFFC", // 🏼
        "\uD83C\uDFFD", // 🏽
        "\uD83C\uDFFE", // 🏾
        "\uD83C\uDFFF", // 🏿
    )

    /** 支持 Fitzpatrick 肤色修饰符的常用手势与人物基础表情。 */
    private val SKIN_TONE_BASES: Set<String> = setOf(
        "👋", "🤚", "🖐", "✋", "🖖", "👌", "🤌", "🤏", "✌", "🤞", "🤟", "🤘", "🤙",
        "👈", "👉", "👆", "🖕", "👇", "☝", "👍", "👎", "✊", "👊", "🤛", "🤜",
        "👏", "🙌", "🫶", "👐", "🤲", "🙏", "✍", "💅", "🤳", "💪",
        "👶", "👧", "🧒", "👦", "👩", "🧑", "👨", "👵", "🧓", "👴",
        "👮", "🕵", "💂", "👷", "🤴", "👸", "👼", "🎅", "🤶", "🦸", "🦹", "🧙",
        "💃", "🕺", "🏃", "🚶", "🧎", "🙇", "💁", "🙅", "🙆", "🙋", "🤦", "🤷",
    )

    private val entries: List<EmojiEntry> = listOf(
        // 英文高频直觉主表（确保 love→❤️、fire→🔥、haha→😂、ok→👌 等最核心意象稳居前 3）
        EmojiEntry("❤️", listOf("love", "heart", "爱", "爱心", "红心", "喜欢", "爱你", "aixin", "like")),
        EmojiEntry("😂", listOf("haha", "lol", "laugh", "笑哭", "哈哈", "搞笑", "xiaoku", "joy", "tears")),
        EmojiEntry("🔥", listOf("fire", "lit", "hot", "火", "热门", "厉害", "爆", "牛", "huo", "awesome")),
        EmojiEntry("👍", listOf("thumbs", "like", "good", "nice", "yes", "great", "点赞", "赞", "棒", "厉害", "好", "好的", "dianzan", "zan")),

        // 情绪与笑脸
        EmojiEntry("😀", listOf("开心", "笑", "微笑", "高兴", "kaixin", "happy", "smile", "grin", "glad")),
        EmojiEntry("😄", listOf("开心", "大笑", "快乐", "高兴", "kaixin", "happy", "smile", "joy", "haha")),
        EmojiEntry("😁", listOf("嘻嘻", "开心", "露齿笑", "xixi", "happy", "grin", "cheese")),
        EmojiEntry("😆", listOf("哈哈", "大笑", "开心", "haha", "laugh", "xd", "lol")),
        EmojiEntry("😅", listOf("尴尬", "苦笑", "流汗", "汗", "ganga", "sweat", "awkward", "phew")),
        EmojiEntry("🤣", listOf("笑死", "哈哈", "爆笑", "大笑", "xiaosi", "rofl", "lol", "haha", "lmao")),
        EmojiEntry("😂", listOf("笑哭", "哈哈", "搞笑", "xiaoku", "haha", "laugh", "lol", "joy", "tears")),
        EmojiEntry("🙂", listOf("微笑", "呵呵", "嗯", "weixiao", "smile", "ok")),
        EmojiEntry("🙃", listOf("倒笑", "无语", "微笑", "upside", "silly", "sarcasm")),
        EmojiEntry("😉", listOf("眨眼", "懂的", "抛媚眼", "zhayan", "wink")),
        EmojiEntry("😊", listOf("开心", "害羞", "微笑", "谢谢", "kaixin", "happy", "blush", "smile", "warm")),
        EmojiEntry("😇", listOf("天使", "乖", "善良", "tianshi", "angel", "innocent")),
        EmojiEntry("🥰", listOf("爱你", "喜欢", "甜蜜", "幸福", "aini", "love", "adore", "happy")),
        EmojiEntry("😍", listOf("花痴", "喜欢", "爱你", "好看", "huachi", "love", "heart", "crush")),
        EmojiEntry("🤩", listOf("星星眼", "厉害", "哇", "崇拜", "wow", "star", "amazing")),
        EmojiEntry("😘", listOf("亲亲", "么么哒", "飞吻", "qinqin", "kiss", "love", "muah")),
        EmojiEntry("😋", listOf("好吃", "美味", "馋", "haochi", "yum", "yummy", "delicious", "food")),
        EmojiEntry("😜", listOf("调皮", "吐舌", "鬼脸", "tiaopi", "wink", "crazy", "playful")),
        EmojiEntry("🤪", listOf("滑稽", "疯狂", "沙雕", "crazy", "zany", "goofy")),
        EmojiEntry("🤑", listOf("发财", "有钱", "赚钱", "facai", "money", "rich")),
        EmojiEntry("🤗", listOf("抱抱", "拥抱", "温暖", "baobao", "hug", "warm")),
        EmojiEntry("🤭", listOf("偷笑", "捂嘴", "嘿嘿", "touxiao", "giggle", "oops")),
        EmojiEntry("🤫", listOf("嘘", "安静", "保密", "xu", "shh", "quiet", "secret")),
        EmojiEntry("🤔", listOf("思考", "想想", "疑问", "sikao", "think", "thinking", "hmm")),
        EmojiEntry("🫡", listOf("敬礼", "收到", "明白", "jingli", "salute", "roger", "respect")),
        EmojiEntry("😐", listOf("无语", "面无表情", "冷漠", "wuyu", "neutral", "meh")),
        EmojiEntry("😑", listOf("无语", "汗", "呵呵", "wuyu", "expressionless", "blank")),
        EmojiEntry("😏", listOf("得意", "坏笑", "哼", "deyi", "smirk", "sly")),
        EmojiEntry("😒", listOf("无语", "嫌弃", "不爽", "wuyu", "unamused", "meh")),
        EmojiEntry("🙄", listOf("翻白眼", "无语", "白眼", "baiyan", "eyeroll", "whatever")),
        EmojiEntry("😬", listOf("尴尬", "嘶", "咬牙", "ganga", "grimace", "awkward")),
        EmojiEntry("😌", listOf("放心", "舒心", "安逸", "fangxin", "relieved", "calm")),
        EmojiEntry("😔", listOf("失落", "难过", "叹气", "nanguo", "sad", "pensive")),
        EmojiEntry("😴", listOf("睡觉", "晚安", "困", "shuijiao", "wanan", "sleep", "tired", "zzz")),
        EmojiEntry("🥱", listOf("打哈欠", "困", "无聊", "kun", "yawn", "tired", "bored")),
        EmojiEntry("😷", listOf("口罩", "生病", "感冒", "kouzhao", "mask", "sick")),
        EmojiEntry("🤒", listOf("发烧", "生病", "fashao", "sick", "fever")),
        EmojiEntry("🤮", listOf("吐", "恶心", "呕吐", "tu", "vomit", "sick")),
        EmojiEntry("🥵", listOf("热", "好热", "中暑", "re", "hot", "heat")),
        EmojiEntry("🥶", listOf("冷", "好冷", "冻死", "leng", "cold", "freeze")),
        EmojiEntry("🤯", listOf("震撼", "脑洞", "炸裂", "爆炸", "mindblown", "wow", "shock")),
        EmojiEntry("🥳", listOf("庆祝", "派对", "生日", "开心", "qingzhu", "party", "celebrate", "birthday")),
        EmojiEntry("😎", listOf("酷", "墨镜", "帅", "牛", "ku", "cool", "sunglasses", "boss")),
        EmojiEntry("🤓", listOf("学霸", "眼镜", "书呆子", "nerd", "geek", "study")),
        EmojiEntry("🧐", listOf("审视", "仔细", "侦探", "monocle", "inspect")),
        EmojiEntry("😕", listOf("困惑", "纠结", "疑惑", "confused")),
        EmojiEntry("😟", listOf("担心", "忧虑", "danxin", "worried")),
        EmojiEntry("😮", listOf("惊讶", "哇", "哦", "surprised", "wow", "oh")),
        EmojiEntry("😲", listOf("震惊", "惊讶", "惊呆", "zhenjing", "astonished", "shock")),
        EmojiEntry("😳", listOf("脸红", "害羞", "尴尬", "haixiu", "flushed", "shy", "blush")),
        EmojiEntry("🥺", listOf("委屈", "求求", "可怜", "拜托", "weiqu", "pleading", "puppy", "please")),
        EmojiEntry("🥹", listOf("感动", "泪目", "想哭", "gandong", "touched", "tears")),
        EmojiEntry("😢", listOf("哭", "难过", "伤心", "流泪", "ku", "cry", "sad", "tear")),
        EmojiEntry("😭", listOf("大哭", "哭哭", "崩溃", "难过", "kuku", "daku", "cry", "sob", "sad")),
        EmojiEntry("😱", listOf("吓死", "惊恐", "尖叫", "天哪", "xiasi", "scream", "omg", "shock", "fear")),
        EmojiEntry("😓", listOf("流汗", "汗", "累", "han", "sweat", "tired")),
        EmojiEntry("😩", listOf("累", "崩溃", "好累", "lei", "weary", "tired")),
        EmojiEntry("😤", listOf("哼", "生气", "傲娇", "heng", "triumph", "hmph", "angry")),
        EmojiEntry("😡", listOf("生气", "愤怒", "气死", "shengqi", "angry", "mad", "rage")),
        EmojiEntry("😠", listOf("生气", "不满", "shengqi", "angry", "mad")),
        EmojiEntry("🤬", listOf("骂人", "生气", "暴怒", "angry", "curse", "rage")),
        EmojiEntry("😈", listOf("恶魔", "坏笑", "调皮", "devil", "evil")),
        EmojiEntry("💀", listOf("骷髅", "笑死", "完了", "dead", "skull")),
        EmojiEntry("💩", listOf("便便", "屎", "拉屎", "poop")),
        EmojiEntry("🤡", listOf("小丑", "xiaochou", "clown")),
        EmojiEntry("👻", listOf("幽灵", "鬼", "调皮", "ghost")),
        EmojiEntry("🤖", listOf("机器人", "ai", "科技", "robot", "bot", "ai")),
        EmojiEntry("🙈", listOf("捂眼", "没眼看", "害羞", "monkey", "shy", "oops")),
        EmojiEntry("🙉", listOf("捂耳", "不听", "monkey")),
        EmojiEntry("🙊", listOf("捂嘴", "说漏嘴", "monkey", "oops")),

        // 爱心与情绪符号
        EmojiEntry("❤️", listOf("爱", "爱心", "红心", "喜欢", "爱你", "aixin", "love", "heart", "like")),
        EmojiEntry("🧡", listOf("橙心", "爱心", "heart", "love")),
        EmojiEntry("💛", listOf("黄心", "爱心", "heart", "love")),
        EmojiEntry("💚", listOf("绿心", "爱心", "heart", "love")),
        EmojiEntry("💙", listOf("蓝心", "爱心", "heart", "love")),
        EmojiEntry("💜", listOf("紫心", "爱心", "heart", "love")),
        EmojiEntry("🤍", listOf("白心", "爱心", "heart", "love")),
        EmojiEntry("💔", listOf("心碎", "伤心", "难过", "xinsui", "heartbreak", "broken", "sad")),
        EmojiEntry("💕", listOf("爱心", "甜蜜", "love", "hearts")),
        EmojiEntry("💖", listOf("闪亮爱心", "喜欢", "love", "heart", "sparkle")),
        EmojiEntry("💯", listOf("满分", "100", "完美", "绝对", "manfen", "100", "perfect", "hundred")),
        EmojiEntry("💢", listOf("生气", "青筋", "愤怒", "angry", "anger")),
        EmojiEntry("💥", listOf("爆炸", "炸裂", "boom", "explosion")),
        EmojiEntry("💫", listOf("头晕", "星星", "闪耀", "dizzy", "star")),
        EmojiEntry("💦", listOf("汗", "水滴", "出汗", "sweat", "water")),
        EmojiEntry("💤", listOf("睡觉", "晚安", "困", "sleep", "zzz")),

        // 手势与动作
        EmojiEntry("👋", listOf("你好", "挥手", "拜拜", "再见", "nihao", "baibai", "hi", "hello", "bye", "wave")),
        EmojiEntry("👌", listOf("ok", "好的", "可以", "没问题", "haode", "ok", "okay", "nice", "good")),
        EmojiEntry("✌️", listOf("耶", "胜利", "剪刀手", "peace", "victory", "yay")),
        EmojiEntry("🤞", listOf("好运", "祈祷", "保佑", "luck", "fingers")),
        EmojiEntry("🤟", listOf("爱你", "摇滚", "love", "rock")),
        EmojiEntry("👍", listOf("点赞", "赞", "棒", "厉害", "好", "好的", "dianzan", "zan", "thumbs", "like", "good", "nice", "yes", "great")),
        EmojiEntry("👎", listOf("踩", "不好", "差评", "thumbsdown", "bad", "no")),
        EmojiEntry("👊", listOf("拳头", "碰拳", "加油", "fist", "punch", "bro")),
        EmojiEntry("👏", listOf("鼓掌", "拍手", "恭喜", "厉害", "guzhang", "clap", "bravo", "congrats")),
        EmojiEntry("🙌", listOf("欢呼", "太棒了", "万岁", "huanhu", "hooray", "yay", "hands", "celebrate")),
        EmojiEntry("🫶", listOf("比心", "爱你", "感谢", "bixin", "heart", "love")),
        EmojiEntry("🤝", listOf("握手", "合作", "成交", "woshou", "handshake", "deal")),
        EmojiEntry("🙏", listOf("谢谢", "感谢", "拜托", "祈祷", "保佑", "xiexie", "thanks", "thank", "please", "pray", "sorry")),
        EmojiEntry("💪", listOf("加油", "力量", "健身", "强壮", "jiayou", "strong", "muscle", "gym", "fighting")),
        EmojiEntry("👀", listOf("看", "围观", "吃瓜", "盯", "kan", "eyes", "look", "watch")),
        EmojiEntry("🧠", listOf("大脑", "聪明", "思考", "ai", "brain", "smart")),
        EmojiEntry("🤦", listOf("捂脸", "无语", "崩溃", "wulian", "facepalm", "sigh")),
        EmojiEntry("🤷", listOf("摊手", "无奈", "不知道", "tanshou", "shrug", "idk")),
        EmojiEntry("👨‍💻", listOf("程序员", "代码", "开发", "写代码", "code", "dev", "developer", "work", "coding")),

        // 动物与自然
        EmojiEntry("🐶", listOf("狗", "狗狗", "小狗", "旺财", "gou", "dog", "puppy")),
        EmojiEntry("🐱", listOf("猫", "猫猫", "小猫", "喵", "mao", "cat", "kitty", "meow")),
        EmojiEntry("🐭", listOf("鼠", "老鼠", "mouse")),
        EmojiEntry("🐹", listOf("仓鼠", "hamster")),
        EmojiEntry("🐰", listOf("兔", "兔子", "rabbit", "bunny")),
        EmojiEntry("🦊", listOf("狐狸", "fox")),
        EmojiEntry("🐻", listOf("熊", "小熊", "bear")),
        EmojiEntry("🐼", listOf("熊猫", "国宝", "xiongmao", "panda")),
        EmojiEntry("🐨", listOf("考拉", "koala")),
        EmojiEntry("🐯", listOf("虎", "老虎", "tiger")),
        EmojiEntry("🦁", listOf("狮子", "lion")),
        EmojiEntry("🐮", listOf("牛", "牛逼", "cow", "bull")),
        EmojiEntry("🐷", listOf("猪", "小猪", "zhu", "pig")),
        EmojiEntry("🐸", listOf("青蛙", "frog")),
        EmojiEntry("🐵", listOf("猴", "猴子", "monkey")),
        EmojiEntry("🐔", listOf("鸡", "chicken")),
        EmojiEntry("🐧", listOf("企鹅", "penguin")),
        EmojiEntry("🦆", listOf("鸭", "鸭子", "duck")),
        EmojiEntry("🦄", listOf("独角兽", "unicorn")),
        EmojiEntry("🐝", listOf("蜜蜂", "bee")),
        EmojiEntry("🦋", listOf("蝴蝶", "butterfly")),
        EmojiEntry("🐛", listOf("虫子", "bug", "故障", "bug")),
        EmojiEntry("🐟", listOf("鱼", "摸鱼", "moyu", "fish")),
        EmojiEntry("🐳", listOf("鲸鱼", "docker", "whale")),
        EmojiEntry("🐉", listOf("龙", "dragon")),
        EmojiEntry("🌸", listOf("樱花", "花", "春天", "yinghua", "flower", "blossom", "sakura")),
        EmojiEntry("🌹", listOf("玫瑰", "花", "浪漫", "meigui", "rose", "flower", "love")),
        EmojiEntry("🌻", listOf("向日葵", "太阳花", "sunflower")),
        EmojiEntry("🍀", listOf("四叶草", "幸运", "好运", "clover", "luck", "lucky")),
        EmojiEntry("🌵", listOf("仙人掌", "cactus")),

        // 食物与饮品
        EmojiEntry("☕", listOf("咖啡", "提神", "下午茶", "kafei", "coffee", "cafe", "morning")),
        EmojiEntry("🍵", listOf("茶", "喝茶", "绿茶", "cha", "tea")),
        EmojiEntry("🧋", listOf("奶茶", "珍珠奶茶", "naicha", "boba", "tea")),
        EmojiEntry("🍺", listOf("啤酒", "喝酒", "干杯", "pijiu", "beer", "drink")),
        EmojiEntry("🍻", listOf("干杯", "聚餐", "喝酒", "ganbei", "cheers", "beer", "party")),
        EmojiEntry("🍷", listOf("红酒", "葡萄酒", "wine")),
        EmojiEntry("🎂", listOf("生日", "蛋糕", "生日快乐", "shengri", "birthday", "cake")),
        EmojiEntry("🍰", listOf("蛋糕", "甜点", "cake", "dessert")),
        EmojiEntry("🍉", listOf("西瓜", "吃瓜", "chigua", "watermelon")),
        EmojiEntry("🍎", listOf("苹果", "apple")),
        EmojiEntry("🍓", listOf("草莓", "strawberry")),
        EmojiEntry("🍑", listOf("桃子", "peach")),
        EmojiEntry("🍔", listOf("汉堡", "快餐", "burger", "food")),
        EmojiEntry("🍕", listOf("披萨", "pizza", "food")),
        EmojiEntry("🍜", listOf("面", "拉面", "吃面", "noodle", "ramen", "food")),
        EmojiEntry("🍚", listOf("米饭", "吃饭", "干饭", "chifan", "rice", "food")),
        EmojiEntry("🥟", listOf("饺子", "dumpling")),
        EmojiEntry("🍲", listOf("火锅", "huoguo", "hotpot")),
        EmojiEntry("🍗", listOf("鸡腿", "加鸡腿", "chicken", "meat")),
        EmojiEntry("🍦", listOf("冰淇淋", "雪糕", "icecream")),
        EmojiEntry("🍫", listOf("巧克力", "chocolate")),

        // 天气、出行与时间
        EmojiEntry("☀️", listOf("太阳", "晴天", "阳光", "早安", "taiyang", "sun", "sunny", "morning")),
        EmojiEntry("🌙", listOf("月亮", "晚安", "夜晚", "wanan", "moon", "night", "goodnight")),
        EmojiEntry("⭐", listOf("星星", "收藏", "赞", "xingxing", "star")),
        EmojiEntry("🌟", listOf("闪星", "优秀", "star", "shine")),
        EmojiEntry("✨", listOf("闪亮", "星光", "干净", "魔法", "sparkles", "shine", "magic", "new")),
        EmojiEntry("🔥", listOf("火", "热门", "厉害", "爆", "牛", "huo", "fire", "hot", "lit", "awesome")),
        EmojiEntry("⚡", listOf("闪电", "快", "充电", "效率", "shandian", "lightning", "fast", "flash", "zap")),
        EmojiEntry("🌈", listOf("彩虹", "好看", "rainbow")),
        EmojiEntry("☁️", listOf("云", "多云", "云端", "cloud")),
        EmojiEntry("🌧️", listOf("下雨", "雨", "xiayu", "rain")),
        EmojiEntry("❄️", listOf("下雪", "雪", "冷", "xiaxue", "snow", "cold", "winter")),
        EmojiEntry("✈️", listOf("飞机", "出差", "旅行", "feiji", "plane", "flight", "travel")),
        EmojiEntry("🚀", listOf("火箭", "起飞", "发布", "上线", "huojian", "rocket", "launch", "ship", "fast")),
        EmojiEntry("🚗", listOf("汽车", "开车", "打车", "car", "drive")),
        EmojiEntry("🏠", listOf("家", "回家", "房子", "home", "house")),
        EmojiEntry("⏰", listOf("闹钟", "时间", "提醒", "alarm", "time", "clock")),

        // 活动、办公与符号
        EmojiEntry("🎉", listOf("庆祝", "恭喜", "礼花", "太棒了", "生日", "qingzhu", "gongxi", "party", "congrats", "tada", "celebrate")),
        EmojiEntry("🎊", listOf("庆祝", "彩带", "恭喜", "confetti", "celebrate", "party")),
        EmojiEntry("🎁", listOf("礼物", "惊喜", "liwu", "gift", "present")),
        EmojiEntry("🧧", listOf("红包", "发财", "新年", "hongbao", "redpacket")),
        EmojiEntry("🏆", listOf("奖杯", "冠军", "第一", "胜利", "trophy", "win", "winner")),
        EmojiEntry("🎯", listOf("目标", "精准", "命中", "target", "goal", "focus")),
        EmojiEntry("🎮", listOf("游戏", "开黑", "打游戏", "youxi", "game", "gaming")),
        EmojiEntry("🎵", listOf("音乐", "听歌", "yinyue", "music", "song")),
        EmojiEntry("💰", listOf("钱", "发财", "工资", "奖金", "qian", "money", "rich", "salary")),
        EmojiEntry("💡", listOf("灵感", "想法", "主意", "提示", "linggan", "idea", "tip", "bulb")),
        EmojiEntry("📱", listOf("手机", "phone", "mobile")),
        EmojiEntry("💻", listOf("电脑", "办公", "写代码", "laptop", "computer", "work", "code")),
        EmojiEntry("📝", listOf("笔记", "记录", "备忘", "note", "memo", "write")),
        EmojiEntry("📌", listOf("置顶", "图钉", "重点", "pin", "important")),
        EmojiEntry("🔒", listOf("锁", "安全", "密码", "隐私", "lock", "security", "private")),
        EmojiEntry("🔑", listOf("钥匙", "密钥", "关键", "key")),
        EmojiEntry("🔍", listOf("搜索", "查找", "放大镜", "search", "find")),
        EmojiEntry("✅", listOf("完成", "对勾", "通过", "ok", "已办", "wancheng", "done", "check", "yes", "ok", "pass")),
        EmojiEntry("❌", listOf("错误", "叉", "取消", "不行", "fail", "wrong", "no", "cancel", "cross")),
        EmojiEntry("⚠️", listOf("警告", "注意", "小心", "jinggao", "warning", "alert", "caution")),
        EmojiEntry("❓", listOf("问号", "疑问", "问题", "question", "help")),
        EmojiEntry("❗", listOf("感叹号", "重要", "注意", "important", "alert")),
        EmojiEntry("➡️", listOf("箭头", "下一步", "继续", "arrow", "next", "right")),
    )

    /**
     * 离线双语搜索 Emoji（可选附带匹配的颜文字），支持中文、拼音、英文的精确/前缀/子串匹配。
     */
    fun search(
        query: String,
        includeKaomoji: Boolean = true,
        limit: Int = 16,
    ): List<String> {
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
                3 -> exact += entry.emoji
                2 -> prefix += entry.emoji
                1 -> contains += entry.emoji
            }
        }

        val result = ArrayList<String>(limit)
        val emojiBudget = if (includeKaomoji) (limit * 3 / 4).coerceAtLeast(1) else limit
        for (bucket in listOf(exact, prefix, contains)) {
            for (item in bucket) {
                if (result.size >= emojiBudget) break
                result += item
            }
            if (result.size >= emojiBudget) break
        }
        if (includeKaomoji && result.size < limit) {
            val kaomojis = KaomojiCatalog.search(q, limit = limit - result.size)
            for (k in kaomojis) {
                if (result.size >= limit) break
                result += k
            }
        }
        return result
    }

    /**
     * 英文输入模式下的内联表情建议：仅在精确命中（或长度 >= 4 的强前缀命中）时返回，避免打普通短词满屏表情。
     */
    fun forEnglishWord(word: String, limit: Int = 3): List<String> {
        val q = word.trim().lowercase(Locale.ROOT)
        if (q.length < 2 || limit <= 0 || q.any { it !in 'a'..'z' }) return emptyList()
        val exact = LinkedHashSet<String>(limit)
        val prefix = LinkedHashSet<String>(limit)
        for (entry in entries) {
            for (kw in entry.keywords) {
                if (kw.any { it !in 'a'..'z' && it !in 'A'..'Z' }) continue
                val k = kw.lowercase(Locale.ROOT)
                if (k == q) {
                    exact += entry.emoji
                    break
                } else if (q.length >= 4 && k.startsWith(q)) {
                    prefix += entry.emoji
                }
            }
        }
        val out = ArrayList<String>(limit)
        for (e in exact) {
            if (out.size >= limit) return out
            out += e
        }
        if (out.isEmpty()) {
            for (e in prefix) {
                if (out.size >= limit) return out
                out += e
            }
        }
        return out
    }

    /**
     * 返回某个手势/人物表情的 6 档肤色列表（原版 + 5 档 Fitzpatrick 肤色）；不支持肤色变体时返回空表。
     */
    fun skinToneVariants(emoji: String): List<String> {
        val base = stripVariationAndSkinTone(emoji)
        if (base !in SKIN_TONE_BASES) return emptyList()
        return listOf(emoji) + SKIN_TONE_MODIFIERS.map { base + it }
    }

    private fun stripVariationAndSkinTone(emoji: String): String {
        val sb = StringBuilder(emoji.length)
        var i = 0
        while (i < emoji.length) {
            val cp = Character.codePointAt(emoji, i)
            val count = Character.charCount(cp)
            if (cp != 0xFE0F && cp !in 0x1F3FB..0x1F3FF) {
                sb.append(emoji, i, i + count)
            }
            i += count
        }
        return sb.toString()
    }
}
