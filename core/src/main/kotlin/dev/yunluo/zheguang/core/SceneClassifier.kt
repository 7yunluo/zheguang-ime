// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale

/** 输入目标所属场景类别，用于按场景调整候选先验、标点、自动空格与中英偏好。 */
enum class InputScene(val code: String) {
    CHAT("chat"),
    CODE_TERMINAL("code_terminal"),
    SEARCH("search"),
    URL_BROWSER("url_browser"),
    EMAIL("email"),
    DOCS_NOTES("docs_notes"),
    SOCIAL("social"),
    NUMERIC_FORM("numeric_form"),
    GENERAL("general"),
    ;

    companion object {
        fun of(code: String?): InputScene =
            entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: GENERAL
    }
}

/** 场景解析后的行为与打分先验配置。 */
data class SceneProfile(
    val scene: InputScene,
    /** 是否倾向默认/优先英文或半角输入（终端、代码编辑器、URL、邮箱等）。 */
    val preferAscii: Boolean,
    /** 是否倾向半角标点。 */
    val preferHalfPunct: Boolean,
    /** 是否允许中文下一词联想。 */
    val allowChinesePrediction: Boolean,
    /** 是否允许候选中自动附加表情。 */
    val allowEmojiAttach: Boolean,
    /** 口语/对话连续表加权系数（1.0 为中性）。 */
    val colloquialWeight: Float,
    /** 书面/正式文本语言模型加权系数（1.0 为中性）。 */
    val formalWeight: Float,
    /** 是否应关闭个性化学习与上下文采集（密码框或显式禁学习标志）。 */
    val suppressLearning: Boolean,
)

/**
 * 纯 Kotlin 跨平台场景分类器：融合 Android `EditorInfo.inputType` / `imeOptions`
 * 与包名/桌面进程名/窗口标题，毫秒级离线判定 8 大典型输入场景。
 *
 * 常量值直接对齐 Android `InputType` 与 `EditorInfo`，不依赖 Android SDK，便于 JVM 单测与桌面复用。
 */
object SceneClassifier {

    // Android InputType masks & classes
    const val TYPE_MASK_CLASS = 0x0000000F
    const val TYPE_MASK_VARIATION = 0x00000FF0
    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_CLASS_PHONE = 0x00000003
    const val TYPE_CLASS_DATETIME = 0x00000004

    // Android InputType text variations
    const val TYPE_TEXT_VARIATION_URI = 0x00000010
    const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
    const val TYPE_TEXT_VARIATION_EMAIL_SUBJECT = 0x00000030
    const val TYPE_TEXT_VARIATION_SHORT_MESSAGE = 0x00000040
    const val TYPE_TEXT_VARIATION_LONG_MESSAGE = 0x00000050
    const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val TYPE_TEXT_VARIATION_WEB_EDIT_TEXT = 0x000000A0
    const val TYPE_TEXT_VARIATION_FILTER = 0x000000B0
    const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000D0
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000E0

    // Android InputType number variation
    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010

    // Android EditorInfo imeOptions
    const val IME_MASK_ACTION = 0x000000FF
    const val IME_ACTION_GO = 0x00000002
    const val IME_ACTION_SEARCH = 0x00000003
    const val IME_ACTION_SEND = 0x00000004
    const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x01000000

    private val CODE_TERMINAL_APPS = setOf(
        "com.termux", "com.github.android", "com.foxdebug.acode", "com.foxdebug.acodefree",
        "com.spck.editor", "com.qamar.ide", "io.github.rosemoe.sora",
        "code", "vscode", "code-insiders", "cursor", "windsurf", "zed",
        "idea64", "idea", "studio64", "pycharm64", "clion64", "goland64", "webstorm64", "rider64",
        "devenv", "xcode", "sublime_text", "notepad++",
        "windowsterminal", "wt", "powershell", "pwsh", "cmd", "mintty", "conhost",
        "wezterm", "wezterm-gui", "alacritty", "kitty", "ghostty", "iterm2", "terminal",
        "gnome-terminal", "konsole", "foot", "tilix", "warp", "hyper", "nvim", "vim",
    )

    private val CHAT_APPS = setOf(
        "com.tencent.mm", "com.tencent.mobileqq", "com.tencent.tim", "com.tencent.wework",
        "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram",
        "com.whatsapp", "com.slack", "com.discord", "com.ss.android.lark", "com.larksuite.suite",
        "com.alibaba.android.rimet", "jp.naver.line.android", "org.thoughtcrime.securesms",
        "com.facebook.orca", "com.viber.voip",
        "wechat", "weixin", "qq", "tim", "wxwork", "telegram", "whatsapp",
        "slack", "discord", "feishu", "lark", "dingtalk", "messages", "signal",
    )

    private val SOCIAL_APPS = setOf(
        "com.xingin.xhs", "com.sina.weibo", "tv.danmaku.bili", "com.bilibili.app.in",
        "com.zhihu.android", "com.ss.android.ugc.aweme", "com.smile.gifmaker",
        "com.twitter.android", "com.reddit.frontpage", "com.instagram.android",
        "com.douban.frodo", "com.coolapk.market", "com.baidu.tieba",
        "xiaohongshu", "weibo", "bilibili", "zhihu", "douyin", "tieba",
    )

    private val EMAIL_APPS = setOf(
        "com.google.android.gm", "com.microsoft.office.outlook", "com.tencent.androidqqmail",
        "com.netease.mail", "com.netease.mobimail", "com.readdle.spark", "com.fsck.k9",
        "com.apple.mail", "com.samsung.android.email.provider",
        "outlook", "thunderbird", "foxmail", "mail", "spark", "mailspring",
    )

    private val DOCS_NOTES_APPS = setOf(
        "md.obsidian", "notion.id", "cn.wps.moffice_eng", "com.microsoft.office.word",
        "com.microsoft.office.onenote", "com.google.android.apps.docs",
        "com.google.android.keep", "com.evernote", "com.flomoapp.flomo",
        "com.logseq.app", "com.yinxiang", "com.miui.notes", "com.coloros.note",
        "com.huawei.notepad", "com.samsung.android.app.notes",
        "obsidian", "notion", "winword", "word", "wps", "typora", "logseq", "onenote",
        "notepad", "notes", "pages", "soffice", "libreoffice", "ulysses", "bear", "craft",
    )

    private val BROWSER_APPS = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.canary",
        "com.microsoft.emmx", "org.mozilla.firefox", "com.brave.browser",
        "com.opera.browser", "mark.via.gp", "mark.via", "com.quark.browser",
        "com.UCMobile", "com.tencent.mtt", "com.sec.android.app.sbrowser",
        "chrome", "msedge", "edge", "firefox", "brave", "opera", "vivaldi", "arc", "safari", "chromium",
    )

    private val CODE_TITLE_HINTS = listOf(
        ".kt", ".java", ".cpp", ".cc", ".h", ".hpp", ".rs", ".py", ".ts", ".tsx",
        ".js", ".jsx", ".go", ".sh", ".ps1", ".yaml", ".json", ".toml", ".sql",
        "visual studio code", "intellij", "android studio", "powershell", "terminal", "bash", "zsh",
    )

    /** 判断是否是隐私/密码输入框。 */
    fun isPrivateInput(inputType: Int, imeOptions: Int = 0): Boolean {
        if ((imeOptions and IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return true
        val cls = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        return when (cls) {
            TYPE_CLASS_TEXT -> variation == TYPE_TEXT_VARIATION_PASSWORD ||
                variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == TYPE_TEXT_VARIATION_WEB_PASSWORD
            TYPE_CLASS_NUMBER -> variation == TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** 根据输入类型、动作按钮、应用标识与可选窗口标题解析场景及行为先验。 */
    fun classify(
        packageOrAppId: String? = null,
        inputType: Int = 0,
        imeOptions: Int = 0,
        windowTitle: String? = null,
    ): SceneProfile {
        val suppressLearning = isPrivateInput(inputType, imeOptions)
        val scene = detectScene(packageOrAppId, inputType, imeOptions, windowTitle)
        return profileFor(scene, suppressLearning)
    }

    /** 仅返回场景枚举（无隐私标志）。 */
    fun detectScene(
        packageOrAppId: String? = null,
        inputType: Int = 0,
        imeOptions: Int = 0,
        windowTitle: String? = null,
    ): InputScene {
        val cls = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        val action = imeOptions and IME_MASK_ACTION
        val appNorm = normalizeAppId(packageOrAppId)

        // 1. 强字段类型优先（数字/电话/日期、URI、邮箱、搜索）
        if (cls == TYPE_CLASS_NUMBER || cls == TYPE_CLASS_PHONE || cls == TYPE_CLASS_DATETIME) {
            return InputScene.NUMERIC_FORM
        }
        if (cls == TYPE_CLASS_TEXT) {
            when (variation) {
                TYPE_TEXT_VARIATION_URI -> return InputScene.URL_BROWSER
                TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> return InputScene.EMAIL
                TYPE_TEXT_VARIATION_FILTER -> return InputScene.SEARCH
            }
        }
        if (action == IME_ACTION_SEARCH) return InputScene.SEARCH
        if (action == IME_ACTION_GO && appNorm in BROWSER_APPS) return InputScene.URL_BROWSER

        // 2. 应用包名 / 桌面进程名匹配
        if (appNorm.isNotEmpty()) {
            when {
                matchesAppSet(appNorm, CODE_TERMINAL_APPS) -> return InputScene.CODE_TERMINAL
                matchesAppSet(appNorm, CHAT_APPS) -> return InputScene.CHAT
                matchesAppSet(appNorm, EMAIL_APPS) -> return InputScene.EMAIL
                matchesAppSet(appNorm, DOCS_NOTES_APPS) -> return InputScene.DOCS_NOTES
                matchesAppSet(appNorm, SOCIAL_APPS) -> return InputScene.SOCIAL
                matchesAppSet(appNorm, BROWSER_APPS) -> {
                    // 浏览器内网页表单按网页输入框或搜索区分；地址栏/未指定归为 URL_BROWSER
                    return if (cls == TYPE_CLASS_TEXT && variation == TYPE_TEXT_VARIATION_WEB_EDIT_TEXT) {
                        InputScene.GENERAL
                    } else {
                        InputScene.URL_BROWSER
                    }
                }
            }
        }

        // 3. 次级文本 variation / IME 动作启发式
        if (cls == TYPE_CLASS_TEXT) {
            when (variation) {
                TYPE_TEXT_VARIATION_EMAIL_SUBJECT -> return InputScene.EMAIL
                TYPE_TEXT_VARIATION_SHORT_MESSAGE -> return InputScene.CHAT
                TYPE_TEXT_VARIATION_LONG_MESSAGE -> return InputScene.DOCS_NOTES
            }
        }
        if (action == IME_ACTION_SEND) return InputScene.CHAT

        // 4. 桌面窗口标题轻量提示（仅内存瞬时判定，不落盘不记录）
        if (!windowTitle.isNullOrBlank()) {
            val lowerTitle = windowTitle.lowercase(Locale.ROOT)
            if (CODE_TITLE_HINTS.any { lowerTitle.contains(it) }) {
                return InputScene.CODE_TERMINAL
            }
        }

        return InputScene.GENERAL
    }

    /** 按场景生成标准先验配置。 */
    fun profileFor(scene: InputScene, suppressLearning: Boolean = false): SceneProfile = when (scene) {
        InputScene.CHAT -> SceneProfile(
            scene = scene,
            preferAscii = false,
            preferHalfPunct = false,
            allowChinesePrediction = !suppressLearning,
            allowEmojiAttach = true,
            colloquialWeight = 1.18f,
            formalWeight = 0.92f,
            suppressLearning = suppressLearning,
        )
        InputScene.CODE_TERMINAL -> SceneProfile(
            scene = scene,
            preferAscii = true,
            preferHalfPunct = true,
            allowChinesePrediction = false,
            allowEmojiAttach = false,
            colloquialWeight = 0.70f,
            formalWeight = 1.05f,
            suppressLearning = suppressLearning,
        )
        InputScene.SEARCH -> SceneProfile(
            scene = scene,
            preferAscii = false,
            preferHalfPunct = false,
            allowChinesePrediction = !suppressLearning,
            allowEmojiAttach = false,
            colloquialWeight = 0.90f,
            formalWeight = 1.05f,
            suppressLearning = suppressLearning,
        )
        InputScene.URL_BROWSER -> SceneProfile(
            scene = scene,
            preferAscii = true,
            preferHalfPunct = true,
            allowChinesePrediction = false,
            allowEmojiAttach = false,
            colloquialWeight = 0.75f,
            formalWeight = 1.0f,
            suppressLearning = suppressLearning,
        )
        InputScene.EMAIL -> SceneProfile(
            scene = scene,
            preferAscii = true,
            preferHalfPunct = true,
            allowChinesePrediction = false,
            allowEmojiAttach = false,
            colloquialWeight = 0.80f,
            formalWeight = 1.20f,
            suppressLearning = suppressLearning,
        )
        InputScene.DOCS_NOTES -> SceneProfile(
            scene = scene,
            preferAscii = false,
            preferHalfPunct = false,
            allowChinesePrediction = !suppressLearning,
            allowEmojiAttach = false,
            colloquialWeight = 0.85f,
            formalWeight = 1.22f,
            suppressLearning = suppressLearning,
        )
        InputScene.SOCIAL -> SceneProfile(
            scene = scene,
            preferAscii = false,
            preferHalfPunct = false,
            allowChinesePrediction = !suppressLearning,
            allowEmojiAttach = true,
            colloquialWeight = 1.15f,
            formalWeight = 0.95f,
            suppressLearning = suppressLearning,
        )
        InputScene.NUMERIC_FORM -> SceneProfile(
            scene = scene,
            preferAscii = true,
            preferHalfPunct = true,
            allowChinesePrediction = false,
            allowEmojiAttach = false,
            colloquialWeight = 0.50f,
            formalWeight = 1.0f,
            suppressLearning = suppressLearning,
        )
        InputScene.GENERAL -> SceneProfile(
            scene = scene,
            preferAscii = false,
            preferHalfPunct = false,
            allowChinesePrediction = !suppressLearning,
            allowEmojiAttach = true,
            colloquialWeight = 1.0f,
            formalWeight = 1.0f,
            suppressLearning = suppressLearning,
        )
    }

    /** 规整包名或桌面可执行文件名（去路径与 `.exe` 后缀并转小写）。 */
    fun normalizeAppId(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val trimmed = raw.trim()
        val slash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        var name = if (slash >= 0) trimmed.substring(slash + 1) else trimmed
        name = name.lowercase(Locale.ROOT)
        if (name.endsWith(".exe")) name = name.dropLast(4)
        if (name.endsWith(".app")) name = name.dropLast(4)
        return name
    }

    private fun matchesAppSet(normalized: String, table: Set<String>): Boolean {
        if (normalized in table) return true
        // 兼容反向域名 bundle id（如 com.microsoft.vscode -> vscode）
        val lastDot = normalized.lastIndexOf('.')
        if (lastDot > 0 && lastDot + 1 < normalized.length) {
            if (normalized.substring(lastDot + 1) in table) return true
        }
        return false
    }
}
