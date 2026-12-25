// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale

/** 即时翻译的引擎模式。 */
enum class TranslateEngineMode(val code: String, val label: String, val summary: String) {
    OFFLINE(
        code = "offline",
        label = "离线翻译",
        summary = "端侧 Mozilla 本地模型（多语种离线互译），无需联网",
    ),
    ONLINE(
        code = "online",
        label = "在线翻译",
        summary = "通过大模型或机器翻译接口流式翻译，支持多语种",
    ),
    ;

    companion object {
        val DEFAULT: TranslateEngineMode =
            if (EditionConfig.TRANSLATE_DEFAULT_ONLINE) ONLINE else OFFLINE

        fun of(code: String?): TranslateEngineMode = entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

/** 在线翻译服务商预设。 */
enum class OnlineTranslateProvider(
    val id: String,
    val label: String,
    val defaultUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean,
    /** 模型由接口自己报（拿密钥查 /models），上游换模型不用改 App。 */
    val autoModel: Boolean = false,
) {
    BUILTIN(
        id = EditionConfig.BUILTIN_TRANSLATE_ID,
        label = EditionConfig.BUILTIN_TRANSLATE_LABEL,
        defaultUrl = EditionConfig.BUILTIN_TRANSLATE_URL,
        defaultModel = "",
        requiresApiKey = true,
        autoModel = true,
    ),
    OPENAI(
        id = "openai",
        label = "OpenAI",
        defaultUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        requiresApiKey = true,
    ),
    DEEPSEEK(
        id = "deepseek",
        label = "DeepSeek",
        defaultUrl = "https://api.deepseek.com/v1",
        defaultModel = "deepseek-chat",
        requiresApiKey = true,
    ),
    SILICONFLOW(
        id = "siliconflow",
        label = "硅基流动 SiliconFlow",
        defaultUrl = "https://api.siliconflow.cn/v1",
        defaultModel = "Qwen/Qwen2.5-7B-Instruct",
        requiresApiKey = true,
    ),
    SPARK_X2(
        id = "spark_x2",
        label = "讯飞星火 X2",
        defaultUrl = "https://spark-api-open.xf-yun.com/x2",
        defaultModel = "spark-x",
        requiresApiKey = true,
    ),
    IFLYTEK_ITS(
        id = "iflytek_its",
        label = "讯飞机器翻译",
        defaultUrl = "https://itrans.xf-yun.com/v1/its",
        defaultModel = "",
        requiresApiKey = true,
    ),
    CUSTOM(
        id = "custom",
        label = "自定义 OpenAI 兼容接口",
        defaultUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        requiresApiKey = false,
    ),
    ;

    val isAvailable: Boolean
        get() = this != BUILTIN || (EditionConfig.BUILTIN_TRANSLATE_ID.isNotEmpty() && EditionConfig.BUILTIN_TRANSLATE_URL.isNotEmpty())

    val isBuiltIn: Boolean
        get() = this == BUILTIN && isAvailable

    companion object {
        val available: List<OnlineTranslateProvider>
            get() = entries.filter { it.isAvailable }

        val DEFAULT: OnlineTranslateProvider
            get() = if (BUILTIN.isAvailable) BUILTIN else OPENAI

        fun of(id: String?): OnlineTranslateProvider =
            available.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** 这个服务商的内置密钥，没有内置就是空串。 */
fun OnlineTranslateProvider.builtInApiKey(): String =
    if (isBuiltIn) EditionConfig.revealBuiltInTranslateKey() else ""

/** 语种文字系统分组，用于自动检测模式下歧义拉丁/西里尔/阿拉伯文向目标语种归并。 */
enum class TranslateScript {
    NONE,
    HAN,
    LATIN,
    JAPANESE,
    KOREAN,
    CYRILLIC,
    ARABIC,
    THAI,
    DEVANAGARI,
    GREEK,
    HEBREW,
    BENGALI,
    TAMIL,
    TELUGU,
    KANNADA,
    MALAYALAM,
    GUJARATI,
}

/** 翻译支持语种（对齐 Mozilla Firefox Translations 全量 58 种双向语言）。 */
enum class TranslateLanguage(
    val code: String,
    val label: String,
    val chip: String,
    val script: TranslateScript = TranslateScript.LATIN,
    val popular: Boolean = false,
) {
    AUTO("auto", "自动检测", "自动", TranslateScript.NONE, popular = true),
    ZH("zh", "简体中文", "中", TranslateScript.HAN, popular = true),
    EN("en", "英文", "EN", TranslateScript.LATIN, popular = true),
    JA("ja", "日文", "日", TranslateScript.JAPANESE, popular = true),
    KO("ko", "韩文", "韩", TranslateScript.KOREAN, popular = true),
    ZH_HANT("zh-Hant", "繁体中文", "繁", TranslateScript.HAN, popular = true),
    FR("fr", "法文", "法", TranslateScript.LATIN, popular = true),
    DE("de", "德文", "德", TranslateScript.LATIN, popular = true),
    ES("es", "西班牙文", "西", TranslateScript.LATIN, popular = true),
    RU("ru", "俄文", "俄", TranslateScript.CYRILLIC, popular = true),
    PT("pt", "葡萄牙文", "葡", TranslateScript.LATIN, popular = true),
    IT("it", "意大利文", "意", TranslateScript.LATIN, popular = true),
    AR("ar", "阿拉伯文", "阿", TranslateScript.ARABIC, popular = true),
    TH("th", "泰文", "泰", TranslateScript.THAI, popular = true),
    VI("vi", "越南文", "越", TranslateScript.LATIN, popular = true),
    ID("id", "印尼文", "印尼", TranslateScript.LATIN, popular = true),
    MS("ms", "马来文", "马来", TranslateScript.LATIN, popular = true),
    HI("hi", "印地文", "印地", TranslateScript.DEVANAGARI, popular = true),
    NL("nl", "荷兰文", "荷", TranslateScript.LATIN, popular = true),
    PL("pl", "波兰文", "波", TranslateScript.LATIN, popular = true),
    TR("tr", "土耳其文", "土", TranslateScript.LATIN, popular = true),
    UK("uk", "乌克兰文", "乌", TranslateScript.CYRILLIC, popular = true),
    AF("af", "南非荷兰文", "AF", TranslateScript.LATIN),
    AZ("az", "阿塞拜疆文", "AZ", TranslateScript.LATIN),
    BE("be", "白俄罗斯文", "BE", TranslateScript.CYRILLIC),
    BG("bg", "保加利亚文", "BG", TranslateScript.CYRILLIC),
    BN("bn", "孟加拉文", "BN", TranslateScript.BENGALI),
    BS("bs", "波斯尼亚文", "BS", TranslateScript.LATIN),
    CA("ca", "加泰罗尼亚文", "CA", TranslateScript.LATIN),
    CS("cs", "捷克文", "CS", TranslateScript.LATIN),
    DA("da", "丹麦文", "DA", TranslateScript.LATIN),
    EL("el", "希腊文", "EL", TranslateScript.GREEK),
    ET("et", "爱沙尼亚文", "ET", TranslateScript.LATIN),
    EU("eu", "巴斯克文", "EU", TranslateScript.LATIN),
    FA("fa", "波斯文", "FA", TranslateScript.ARABIC),
    FI("fi", "芬兰文", "FI", TranslateScript.LATIN),
    GL("gl", "加利西亚文", "GL", TranslateScript.LATIN),
    GU("gu", "古吉拉特文", "GU", TranslateScript.GUJARATI),
    HE("he", "希伯来文", "HE", TranslateScript.HEBREW),
    HR("hr", "克罗地亚文", "HR", TranslateScript.LATIN),
    HU("hu", "匈牙利文", "HU", TranslateScript.LATIN),
    IS("is", "冰岛文", "IS", TranslateScript.LATIN),
    KN("kn", "卡纳达文", "KN", TranslateScript.KANNADA),
    LT("lt", "立陶宛文", "LT", TranslateScript.LATIN),
    LV("lv", "拉脱维亚文", "LV", TranslateScript.LATIN),
    ML("ml", "马拉雅拉姆文", "ML", TranslateScript.MALAYALAM),
    MR("mr", "马拉地文", "MR", TranslateScript.DEVANAGARI),
    NB("nb", "挪威语（书面）", "NB", TranslateScript.LATIN),
    RO("ro", "罗马尼亚文", "RO", TranslateScript.LATIN),
    SK("sk", "斯洛伐克文", "SK", TranslateScript.LATIN),
    SL("sl", "斯洛文尼亚文", "SL", TranslateScript.LATIN),
    SQ("sq", "阿尔巴尼亚文", "SQ", TranslateScript.LATIN),
    SR("sr", "塞尔维亚文", "SR", TranslateScript.CYRILLIC),
    SV("sv", "瑞典文", "SV", TranslateScript.LATIN),
    TA("ta", "泰米尔文", "TA", TranslateScript.TAMIL),
    TE("te", "泰卢固文", "TE", TranslateScript.TELUGU),
    TL("tl", "他加禄文（菲律宾）", "TL", TranslateScript.LATIN),
    UG("ug", "维吾尔文", "UG", TranslateScript.ARABIC),
    UR("ur", "乌尔都文", "UR", TranslateScript.ARABIC),
    ;

    /** 除去英语与自动检测外，是否需要以英语中转互译。 */
    val isOfflinePartner: Boolean get() = this != AUTO && this != EN

    companion object {
        val sourceOptions: List<TranslateLanguage> = entries
        val targetOptions: List<TranslateLanguage> = entries.filter { it != AUTO }
        val offlinePartners: List<TranslateLanguage> = entries.filter { it.isOfflinePartner }

        fun sourceOf(code: String?): TranslateLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: AUTO

        fun targetOf(code: String?): TranslateLanguage =
            targetOptions.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: EN

        fun ofCode(code: String?): TranslateLanguage? =
            targetOptions.firstOrNull { it.code.equals(code, ignoreCase = true) }
    }
}

/** 解析后的单次翻译方向。 */
data class TranslateDirection(
    val from: TranslateLanguage,
    val to: TranslateLanguage,
)

/** 翻译相关的纯逻辑工具函数。 */
object TranslateHelper {

    private val CLEAN_PREFIXES = listOf(
        "译文：",
        "译文:",
        "翻译：",
        "翻译:",
        "Translation:",
        "translation:",
    )

    private val HAN_CHAR = Regex("[\\u3400-\\u9fff]")
    private val HAN_RUN = Regex("[\\u3400-\\u9fff]+")
    private val HAN_GLOSS = Regex("([\\u3400-\\u9fff]+)\\s*[（(]([^（）()]+)[)）]")
    private val DUPLICATE_ARTICLE = Regex("(?i)\\b(the|a|an)\\s+(the|a|an)\\b")
    private val DANGLING_ARTICLE = Regex(
        "(?i)\\b(the|a|an)\\s+(?=(was|were|is|are|am|do|does|did|has|have|had|will|would|can|could|should)\\b)",
    )

    private val REASONING_TAGS = listOf("think", "thinking", "reasoning", "analysis")
    private val REASONING_BLOCK = Regex(
        "<(think|thinking|reasoning|analysis)\\b[^>]*>[\\s\\S]*?</\\1\\s*>",
        RegexOption.IGNORE_CASE,
    )
    private val REASONING_OPEN = Regex(
        "<(think|thinking|reasoning|analysis)\\b[^>]*>[\\s\\S]*$",
        RegexOption.IGNORE_CASE,
    )
    private val REASONING_TAG = Regex(
        "</?(think|thinking|reasoning|analysis)\\b[^>]*>",
        RegexOption.IGNORE_CASE,
    )

    /** 标签还没收尾（流式里正好断在 `<think` 上）。 */
    private val REASONING_OPEN_PARTIAL = Regex(
        "<(think|thinking|reasoning|analysis)[^>]*$",
        RegexOption.IGNORE_CASE,
    )

    private val OUTER_QUOTES = listOf(
        "\"" to "\"",
        "“" to "”",
        "「" to "」",
        "『" to "』",
        "'" to "'",
    )

    private val EMAIL_REGEX = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    private val URL_REGEX = Regex("^(?:https?|ftp|mailto)://\\S+$|^www\\.\\S+$", RegexOption.IGNORE_CASE)
    private val MENTION_REGEX = Regex("^@[A-Za-z0-9_.-]+$")
    private val PATH_REGEX = Regex("^(?:/|~[/\\\\]|\\.\\.?[/\\\\]|[A-Za-z]:[/\\\\])\\S*$")
    private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** 整段属于纯数字/符号、网址、邮箱、@提及、路径、UUID 或单段行内代码时无需翻译，直接原样保留。 */
    fun shouldSkipTranslation(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        var hasLetter = false
        var i = 0
        while (i < trimmed.length) {
            val cp = Character.codePointAt(trimmed, i)
            if (Character.isLetter(cp)) {
                hasLetter = true
                break
            }
            i += Character.charCount(cp)
        }
        if (!hasLetter) return true
        if (trimmed.startsWith("`") && trimmed.endsWith("`") && trimmed.length >= 2 &&
            !trimmed.contains('\n') && trimmed.indexOf('`', 1) == trimmed.length - 1
        ) {
            return true
        }
        if (trimmed.any { it.isWhitespace() }) return false
        return URL_REGEX.matches(trimmed) ||
            EMAIL_REGEX.matches(trimmed) ||
            MENTION_REGEX.matches(trimmed) ||
            PATH_REGEX.matches(trimmed) ||
            UUID_REGEX.matches(trimmed) ||
            trimmed.contains('_')
    }

    /** 离线 NMT 占位符保护结果（屏蔽句子内嵌 URL/邮箱/行内代码/@提及/格式占位符，译后无损还原）。 */
    data class MaskedText(
        val masked: String,
        val placeholders: List<String>,
    )

    private val INLINE_NON_TRANSLATABLE = Regex(
        "`[^`\\n]+`" +
            "|(?:https?|ftp|mailto)://[^\\s\\u3000<>()\\[\\]\"'“”‘’]+" +
            "|\\bwww\\.[^\\s\\u3000<>()\\[\\]\"'“”‘’]+" +
            "|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}" +
            "|(?<![A-Za-z0-9_])@[A-Za-z0-9_.-]+" +
            "|\\$\\{[A-Za-z_][A-Za-z0-9_.]*\\}" +
            "|\\{[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*\\}" +
            "|%(?:\\d+\\$)?[-+# 0,(]*\\d*(?:\\.\\d+)?[diouxXeEfFgGaAcspn]",
        RegexOption.IGNORE_CASE,
    )

    /** 将长句内嵌的网址、邮箱、行内代码、@提及与格式占位符替换为 NMT 安全的哨兵 token。 */
    fun maskNonTranslatable(text: String): MaskedText {
        if (text.isEmpty()) return MaskedText(text, emptyList())
        val placeholders = ArrayList<String>()
        val masked = INLINE_NON_TRANSLATABLE.replace(text) { m ->
            val idx = placeholders.size
            placeholders.add(m.value)
            "ZXQ${idx}X"
        }
        return MaskedText(masked, placeholders)
    }

    /** 将 [maskNonTranslatable] 替换出的哨兵 token 还原为原样片段（容忍 NMT 改写大小写或插空格）。 */
    fun restoreNonTranslatable(text: String, placeholders: List<String>): String {
        if (text.isEmpty() || placeholders.isEmpty()) return text
        var out = text
        for (i in placeholders.indices) {
            val tokenRegex = Regex("(?i)ZXQ\\s*$i\\s*X")
            out = tokenRegex.replace(out) { Regex.escapeReplacement(placeholders[i]) }
        }
        return out
    }

    /** 按全句各文字系统频次统计判断原文语种（避免单字夹杂如「我的の手机」被误判为日文/韩文）。 */
    fun detectLanguageCode(text: String): String {
        var han = 0
        var kana = 0
        var hangul = 0
        var latin = 0
        var cyrillic = 0
        var ukrainian = 0
        var arabic = 0
        var vietnamese = 0
        var thai = 0
        var hebrew = 0
        var greek = 0
        var devanagari = 0
        var bengali = 0
        var gujarati = 0
        var tamil = 0
        var telugu = 0
        var kannada = 0
        var malayalam = 0
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            i += Character.charCount(cp)
            when {
                cp in 0xAC00..0xD7A3 || cp in 0x1100..0x11FF || cp in 0x3130..0x318F -> hangul++
                cp in 0x3040..0x30FF || cp in 0xFF66..0xFF9F -> kana++
                cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x20000..0x2EBFF -> han++
                cp in 0x0E00..0x0E7F -> thai++
                cp in 0x0590..0x05FF -> hebrew++
                cp in 0x0370..0x03FF || cp in 0x1F00..0x1FFF -> greek++
                cp in 0x0900..0x097F -> devanagari++
                cp in 0x0980..0x09FF -> bengali++
                cp in 0x0A80..0x0AFF -> gujarati++
                cp in 0x0B80..0x0BFF -> tamil++
                cp in 0x0C00..0x0C7F -> telugu++
                cp in 0x0C80..0x0CFF -> kannada++
                cp in 0x0D00..0x0D7F -> malayalam++
                cp in 0x0600..0x06FF || cp in 0x0750..0x077F || cp in 0x08A0..0x08FF -> arabic++
                cp == 0x0404 || cp == 0x0454 || cp == 0x0406 || cp == 0x0456 ||
                    cp == 0x0407 || cp == 0x0457 || cp == 0x0490 || cp == 0x0491 -> {
                    cyrillic++
                    ukrainian++
                }
                cp in 0x0400..0x04FF || cp in 0x0500..0x052F -> cyrillic++
                cp == 0x0110 || cp == 0x0111 || cp == 0x01A0 || cp == 0x01A1 ||
                    cp == 0x01AF || cp == 0x01B0 || cp in 0x1EA0..0x1EF9 -> {
                    vietnamese++
                    latin++
                }
                cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code || cp in 0x00C0..0x024F -> latin++
            }
        }
        // 日文：出现假名且非极少数装饰夹杂（如「我的の手机」4 汉字 + 1 假名 -> 中文；「行く」1+1 -> 日文）
        if (kana > 0 && (han == 0 || kana * 3 >= han || kana >= 2)) {
            if (kana + han >= hangul) return TranslateLanguage.JA.code
        }
        // 韩文：谚文显著多于汉字夹杂
        if (hangul > 0 && (han == 0 || hangul * 2 >= han)) {
            return TranslateLanguage.KO.code
        }
        val otherScripts = listOf(
            TranslateLanguage.TH.code to thai,
            TranslateLanguage.HE.code to hebrew,
            TranslateLanguage.EL.code to greek,
            TranslateLanguage.HI.code to devanagari,
            TranslateLanguage.BN.code to bengali,
            TranslateLanguage.GU.code to gujarati,
            TranslateLanguage.TA.code to tamil,
            TranslateLanguage.TE.code to telugu,
            TranslateLanguage.KN.code to kannada,
            TranslateLanguage.ML.code to malayalam,
            TranslateLanguage.AR.code to arabic,
            (if (ukrainian > 0) TranslateLanguage.UK.code else TranslateLanguage.RU.code) to cyrillic,
        )
        val topOther = otherScripts.maxByOrNull { it.second }
        if (topOther != null && topOther.second > 0 && topOther.second >= han && topOther.second >= hangul) {
            return topOther.first
        }
        if (han > 0 && (latin == 0 || han * 3 >= latin)) {
            return TranslateLanguage.ZH.code
        }
        if (hangul > 0) return TranslateLanguage.KO.code
        if (kana > 0) return TranslateLanguage.JA.code
        if (vietnamese > 0) return TranslateLanguage.VI.code
        if (han > 0) return TranslateLanguage.ZH.code
        return TranslateLanguage.EN.code
    }

    /** 根据源语言、目标语言与母语计算实际翻译方向；源与目标相同时返回 null（原样保留）。 */
    fun resolveDirection(
        text: String,
        source: TranslateLanguage,
        target: TranslateLanguage,
        nativeLang: TranslateLanguage = TranslateLanguage.ZH,
    ): TranslateDirection? {
        if (source != TranslateLanguage.AUTO) {
            if (source == target) return null
            return TranslateDirection(source, target)
        }
        val other = otherLanguage(target, nativeLang)
        val detected = detectLanguageCode(text)
        if (detected == nativeLang.code) {
            return TranslateDirection(nativeLang, other)
        }
        val detectedLang = TranslateLanguage.ofCode(detected) ?: TranslateLanguage.EN
        if (detectedLang == nativeLang) return null
        val effectiveSource = if (other != nativeLang && detectedLang.script == other.script) {
            other
        } else {
            detectedLang
        }
        val to = if (effectiveSource == other) nativeLang else other
        if (effectiveSource == to) return null
        return TranslateDirection(effectiveSource, to)
    }

    /** 自动互译模式下与母语配对的另一侧语种。 */
    fun otherLanguage(
        target: TranslateLanguage,
        nativeLang: TranslateLanguage = TranslateLanguage.ZH,
    ): TranslateLanguage {
        if (target != TranslateLanguage.AUTO && target != nativeLang) return target
        return if (nativeLang == TranslateLanguage.ZH) TranslateLanguage.EN else TranslateLanguage.ZH
    }

    /** 把任意方向拆解成 1 段（直译 en<->X）或 2 段（经英文中转 A->en->B）离线模型方向。 */
    fun offlineLegs(direction: TranslateDirection): List<TranslateDirection> =
        offlineLegs(direction.from, direction.to)

    fun offlineLegs(from: TranslateLanguage, to: TranslateLanguage): List<TranslateDirection> {
        if (from == TranslateLanguage.AUTO || to == TranslateLanguage.AUTO || from == to) {
            return emptyList()
        }
        if (from == TranslateLanguage.EN || to == TranslateLanguage.EN) {
            return listOf(TranslateDirection(from, to))
        }
        return listOf(
            TranslateDirection(from, TranslateLanguage.EN),
            TranslateDirection(TranslateLanguage.EN, to),
        )
    }

    /** 当前源/目标设置是否受端侧离线模型支持（全部 58 种语言均可直译或经英文中转互译）。 */
    fun isOfflinePairSupported(
        source: TranslateLanguage,
        target: TranslateLanguage,
        nativeLang: TranslateLanguage = TranslateLanguage.ZH,
    ): Boolean {
        if (source != TranslateLanguage.AUTO && source == target) return false
        return target != TranslateLanguage.AUTO || source != TranslateLanguage.AUTO
    }

    /** 离线模式在当前设置下需要检查/下载的底层单向模型列表（含英文中转与去重）。 */
    fun requiredOfflineDirections(
        source: TranslateLanguage,
        target: TranslateLanguage,
        nativeLang: TranslateLanguage = TranslateLanguage.ZH,
    ): List<TranslateDirection> {
        if (!isOfflinePairSupported(source, target, nativeLang)) return emptyList()
        val pairs = if (source == TranslateLanguage.AUTO) {
            val other = otherLanguage(target, nativeLang)
            listOf(
                TranslateDirection(nativeLang, other),
                TranslateDirection(other, nativeLang),
            )
        } else {
            listOf(TranslateDirection(source, target))
        }
        val legs = LinkedHashSet<TranslateDirection>()
        pairs.forEach { pair -> legs.addAll(offlineLegs(pair)) }
        return legs.toList()
    }

    /** 目标语言不用汉字，译文里却还留着汉字：说明没译干净，要重译。 */
    fun hasResidualHan(text: String, target: TranslateLanguage): Boolean {
        if (text.isEmpty()) return false
        val targetUsesHan = target.script == TranslateScript.HAN ||
            target.script == TranslateScript.JAPANESE ||
            target.script == TranslateScript.KOREAN
        return !targetUsesHan && HAN_CHAR.containsMatchIn(text)
    }

    /** 译文里还在的原文词，按出现顺序去重，方便点名让模型重译。 */
    fun residualHanWords(text: String, limit: Int = 6): List<String> {
        val out = LinkedHashSet<String>()
        for (m in HAN_RUN.findAll(text)) {
            out.add(m.value)
            if (out.size >= limit) break
        }
        return out.toList()
    }

    /** 兜底清残留汉字：「老板娘 (the lady)」只留括号里的译文，剩下光秃秃的汉字去掉。 */
    fun unwrapHanGlosses(text: String): String {
        var s = HAN_GLOSS.replace(text) { m -> m.groupValues[2].trim() }
        s = HAN_RUN.replace(s, "")
        // 「the 老板娘 (the lady)」接起来会变成「the the lady」，重复的冠词去一个
        s = DUPLICATE_ARTICLE.replace(s) { m -> m.groupValues[2] }
        // 汉字删掉后可能剩一个孤零零的冠词（the was flipping），连它一起去掉
        s = DANGLING_ARTICLE.replace(s, "")
        s = s.replace(Regex("[ \\t]{2,}"), " ")
        s = s.replace(Regex("\\s+([,.!?;:])")) { m -> m.groupValues[1] }
        // 汉字正好落在标点前，删完可能留下「,.」这种连写
        s = s.replace(Regex("([,;:])\\s*([.!?])")) { m -> m.groupValues[2] }
        s = s.replace(Regex("([,;:])\\s*([,;:])")) { m -> m.groupValues[1] }
        return s.trim()
    }

    /**
     * 剔除模型漏出来的思考内容：完整的 `<think>…</think>` 段、只剩闭合标签时标签前面那段推理、
     * 以及没闭合的思考段与残留标签。原文里真正含 `<` 的普通文本原样保留。
     */
    fun stripReasoning(raw: String): String {
        if (raw.indexOf('<') < 0) return raw
        var s = REASONING_BLOCK.replace(raw, "")
        for (tag in REASONING_TAGS) {
            val close = "</$tag>"
            val at = s.lowercase(Locale.ROOT).lastIndexOf(close)
            if (at < 0) continue
            val tail = s.substring(at + close.length)
            // 闭合标签后面还有译文，说明标签前那段是没吐干净的推理，整段丢掉
            s = if (tail.isNotBlank()) tail else s.removeRange(at, at + close.length)
        }
        s = REASONING_OPEN_PARTIAL.replace(s, "")
        s = REASONING_OPEN.replace(s, "")
        return dropPartialTagTail(REASONING_TAG.replace(s, ""))
    }

    /** 结尾只剩半个标签名（`<thi`）时把它去掉，别让半截标签闪出来。 */
    private fun dropPartialTagTail(text: String): String {
        val lt = text.lastIndexOf('<')
        if (lt < 0) return text
        val fragment = text.substring(lt + 1).lowercase(Locale.ROOT)
        if (fragment.contains('>')) return text
        val name = fragment.removePrefix("/")
        if (name.isEmpty() || REASONING_TAGS.any { it.startsWith(name) }) return text.substring(0, lt)
        return text
    }

    /** 清理大模型输出可能附带的代码块外壳、「译文：」前缀与整段引号；原文自带的代码块或整段引号予以保留。 */
    fun cleanLlmOutput(raw: String, source: String = ""): String {
        var s = stripReasoning(raw).trim()
        val srcTrimmed = source.trim()
        val sourceHasFence = srcTrimmed.startsWith("```") && srcTrimmed.endsWith("```")
        if (!sourceHasFence && s.startsWith("```") && s.endsWith("```")) {
            s = s.replace(Regex("^```[\\w-]*\\s*"), "").replace(Regex("\\s*```$"), "").trim()
        }
        for (prefix in CLEAN_PREFIXES) {
            if (s.startsWith(prefix)) {
                s = s.removePrefix(prefix).trim()
            }
        }
        for ((open, close) in OUTER_QUOTES) {
            val sourceHasQuote = srcTrimmed.length > open.length + close.length &&
                srcTrimmed.startsWith(open) && srcTrimmed.endsWith(close)
            if (!sourceHasQuote && s.length > open.length + close.length && s.startsWith(open) && s.endsWith(close)) {
                val inner = s.substring(open.length, s.length - close.length)
                if (!inner.contains(open) && !inner.contains(close)) {
                    s = inner.trim()
                }
            }
        }
        return s
    }

    /** 流式吐字阶段的增量清理：去掉推理标签、开头的代码块围栏与「译文：」前缀，避免写入宿主输入框时先闪出前缀再跳变。 */
    fun cleanPartialLlmOutput(raw: String, source: String = ""): String {
        var s = stripReasoning(raw).trimStart()
        val srcTrimmed = source.trim()
        val sourceHasFence = srcTrimmed.startsWith("```")
        if (!sourceHasFence && s.startsWith("```")) {
            val nl = s.indexOf('\n')
            if (nl < 0) return ""
            s = s.substring(nl + 1).trimStart()
            if (s.endsWith("```")) {
                s = s.removeSuffix("```").trimEnd()
            }
        }
        for (prefix in CLEAN_PREFIXES) {
            if (s.startsWith(prefix)) {
                s = s.removePrefix(prefix).trimStart()
            }
        }
        return s.trimEnd()
    }

    /** 错误提示里遮蔽密钥，避免泄露到界面。 */
    fun maskSecrets(message: String, apiKey: String): String {
        var out = message
        val key = apiKey.trim()
        if (key.length >= 6) {
            out = out.replace(key, "***")
        }
        out = out.replace(Regex("(?<![A-Za-z0-9_])sk-[A-Za-z0-9_-]+"), "sk-***")
        return out
    }

    /** 按输入提示词长度估算合理的 max_tokens 上限，防止小模型退化死循环无限吐字。 */
    fun estimateMaxTokens(userMessageLength: Int): Int =
        (userMessageLength * 2 + 256).coerceIn(512, 4096)

    /**
     * 检测并截断流式输出末尾的退化重复循环（如 `...abcabcabc...`）：
     * 未触发循环返回 `null`；命中循环返回保留首轮内容、去掉后续重复尾巴的文本。
     * 注意即使截断时正好落在循环切片半途，后缀在任意周期 `p` 上仍等价于某轮旋转前缀的连续重复。
     */
    fun trimRepetitionLoop(text: String, source: String = ""): String? {
        if (text.length < 48) return null
        val windowLen = minOf(text.length, 900)
        val tailOffset = text.length - windowLen
        val tail = text.substring(tailOffset)
        val n = tail.length
        val maxPeriod = minOf(180, n / 3)
        for (p in 1..maxPeriod) {
            val minRepeats = when {
                p <= 5 -> maxOf(12, (48 + p - 1) / p)
                p <= 15 -> maxOf(5, (48 + p - 1) / p)
                else -> maxOf(3, (60 + p - 1) / p)
            }
            if (p * minRepeats > n) continue
            val patStart = n - p
            var repeats = 1
            while (n - (repeats + 1) * p >= 0) {
                val candStart = n - (repeats + 1) * p
                if (!tail.regionMatches(candStart, tail, patStart, p)) break
                repeats++
            }
            if (repeats < minRepeats) continue
            val unit = tail.substring(patStart)
            // 若原文里本来就带大量相同字符/分隔线（如 `====` 超过 40 个），不当成模型死循环
            if (source.isNotEmpty() && source.contains(unit.repeat(minOf(repeats, 4)))) continue
            // 保留到第一轮重复结束（去掉后面 repeats - 1 份重复），清理多余空白换行
            val keepEnd = tailOffset + n - (repeats - 1) * p
            return text.substring(0, keepEnd).trimEnd()
        }
        return null
    }
}
