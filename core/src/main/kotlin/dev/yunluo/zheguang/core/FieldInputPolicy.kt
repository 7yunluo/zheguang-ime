// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 依据输入框类型自动切换的临时页面。 */
enum class FieldPageOverride {
    NONE,
    NUMBER_PAD,
}

/** 依据输入框类型自动施加的临时语言（不覆盖用户持久化的全局语言偏好）。 */
enum class TransientLanguage {
    NONE,
    ENGLISH,
}

/** 输入框右下角动作键的语义，对应 Android `EditorInfo.IME_ACTION_*`。 */
enum class EnterAction(val icon: KeyIcon, val label: String) {
    RETURN(KeyIcon.RETURN, "回车"),
    SEARCH(KeyIcon.SEARCH, "搜索"),
    SEND(KeyIcon.SEND, "发送"),
    NEXT(KeyIcon.NEXT, "下一项"),
    DONE(KeyIcon.DONE, "完成"),
    GO(KeyIcon.GO, "前往"),
}

/** 英文输入时的自动首字母大写模式。 */
enum class AutoCapMode {
    NONE,
    SENTENCES,
    WORDS,
    CHARACTERS,
}

/**
 * 针对单个输入框的综合交互策略。
 *
 * 所有临时覆盖（如数字页、临时英文）仅对当前输入框生效，切回普通输入框后自动恢复用户原本语言与页面。
 */
data class FieldInputDecision(
    val pageOverride: FieldPageOverride = FieldPageOverride.NONE,
    val transientLanguage: TransientLanguage = TransientLanguage.NONE,
    val effectiveLanguage: String = "zh",
    val enterAction: EnterAction = EnterAction.RETURN,
    val autoCapMode: AutoCapMode = AutoCapMode.NONE,
    val isPrivate: Boolean = false,
    val disableLearning: Boolean = false,
    val disableAutoSpace: Boolean = false,
    val disableAdaptiveHitTest: Boolean = false,
    val isUrlOrEmail: Boolean = false,
    val isCodeOrTerminal: Boolean = false,
)

/**
 * 输入框类型与宿主应用感知策略（纯 Kotlin JVM，复用 Android `InputType` / `EditorInfo` 标准位掩码）。
 */
object FieldInputPolicy {

    // Android InputType 标准掩码与常量（与 android.text.InputType 保持逐位一致）
    const val TYPE_MASK_CLASS = 0x0000000F
    const val TYPE_MASK_VARIATION = 0x00000FF0
    const val TYPE_MASK_FLAGS = 0x00FFF000

    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_CLASS_PHONE = 0x00000003
    const val TYPE_CLASS_DATETIME = 0x00000004

    const val TYPE_TEXT_VARIATION_URI = 0x00000010
    const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
    const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000D0
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000E0
    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010

    const val TYPE_TEXT_FLAG_CAP_CHARACTERS = 0x00001000
    const val TYPE_TEXT_FLAG_CAP_WORDS = 0x00002000
    const val TYPE_TEXT_FLAG_CAP_SENTENCES = 0x00004000
    const val TYPE_TEXT_FLAG_MULTI_LINE = 0x00020000
    const val TYPE_TEXT_FLAG_IME_MULTI_LINE = 0x00040000

    // Android EditorInfo.imeOptions 标准掩码与常量
    const val IME_MASK_ACTION = 0x000000FF
    const val IME_ACTION_GO = 0x00000002
    const val IME_ACTION_SEARCH = 0x00000003
    const val IME_ACTION_SEND = 0x00000004
    const val IME_ACTION_NEXT = 0x00000005
    const val IME_ACTION_DONE = 0x00000006
    const val IME_FLAG_NO_ENTER_ACTION = 0x40000000
    const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x01000000

    /** 常见终端、SSH 与代码编辑器包名前缀：未手动记忆时默认倾向英文并关闭自动空格与动态热区。 */
    private val CODE_OR_TERMINAL_PACKAGES: Set<String> = setOf(
        "com.termux",
        "com.foxdebug.acode",
        "com.foxdebug.acodefree",
        "io.spck",
        "com.rhmsoft.code",
        "com.sonelli.juicessh",
        "com.server.auditor.ssh.client",
        "org.connectbot",
        "com.aide.ui",
        "com.itsaky.androidide",
        "org.qpython",
        "ru.iiec.pydroid3",
    )

    /** 判断输入框是否为密码/隐私框。 */
    fun isPrivateInputType(inputType: Int): Boolean {
        val variation = inputType and TYPE_MASK_VARIATION
        return when (inputType and TYPE_MASK_CLASS) {
            TYPE_CLASS_TEXT ->
                variation == TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == TYPE_TEXT_VARIATION_WEB_PASSWORD
            TYPE_CLASS_NUMBER -> variation == TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** 判断宿主包名是否属于常见终端或代码编辑器。 */
    fun isCodeOrTerminalPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val pkg = packageName.trim().lowercase()
        if (pkg in CODE_OR_TERMINAL_PACKAGES) return true
        return pkg.contains(".termux") || pkg.endsWith(".terminal") || pkg.endsWith(".codeeditor")
    }

    /** 解析右下角动作键的图标与文案。 */
    fun resolveEnterAction(imeOptions: Int, inputType: Int = 0): EnterAction {
        if ((imeOptions and IME_FLAG_NO_ENTER_ACTION) != 0) return EnterAction.RETURN
        val multiline = (inputType and TYPE_MASK_CLASS) == TYPE_CLASS_TEXT &&
            ((inputType and TYPE_TEXT_FLAG_MULTI_LINE) != 0 || (inputType and TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0)
        return when (imeOptions and IME_MASK_ACTION) {
            IME_ACTION_SEARCH -> EnterAction.SEARCH
            IME_ACTION_SEND -> EnterAction.SEND
            IME_ACTION_NEXT -> EnterAction.NEXT
            IME_ACTION_DONE -> EnterAction.DONE
            IME_ACTION_GO -> EnterAction.GO
            else -> if (multiline) EnterAction.RETURN else EnterAction.RETURN
        }
    }

    /**
     * 综合计算当前输入框的临时页面、临时语言、动作键、自动大写及安全关闭项。
     *
     * 注意：此决策永远只读 [userLanguage]，不会修改或覆盖用户的全局语言偏好。
     */
    fun resolve(
        inputType: Int,
        imeOptions: Int,
        packageName: String?,
        userLanguage: String,
        rememberedAppLanguage: String? = null,
        enableAppLanguageMemory: Boolean = true,
    ): FieldInputDecision {
        val inputClass = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        val isPrivate = isPrivateInputType(inputType)
        val noPersonalized = (imeOptions and IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val isNumeric = inputClass == TYPE_CLASS_NUMBER ||
            inputClass == TYPE_CLASS_PHONE ||
            inputClass == TYPE_CLASS_DATETIME
        val isUrlOrEmail = inputClass == TYPE_CLASS_TEXT && (
            variation == TYPE_TEXT_VARIATION_URI ||
                variation == TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            )
        val isCode = isCodeOrTerminalPackage(packageName)

        val pageOverride = if (isNumeric) FieldPageOverride.NUMBER_PAD else FieldPageOverride.NONE
        val transientLanguage = when {
            isPrivate || isNumeric || isUrlOrEmail -> TransientLanguage.ENGLISH
            else -> TransientLanguage.NONE
        }

        val effectiveLanguage = when {
            transientLanguage == TransientLanguage.ENGLISH -> "en"
            enableAppLanguageMemory && !rememberedAppLanguage.isNullOrBlank() -> rememberedAppLanguage
            isCode -> "en"
            else -> userLanguage
        }

        val disableSensitiveTransforms = isPrivate || isNumeric || isUrlOrEmail || isCode
        val autoCapMode = resolveAutoCapMode(
            inputType = inputType,
            disabled = disableSensitiveTransforms,
        )

        return FieldInputDecision(
            pageOverride = pageOverride,
            transientLanguage = transientLanguage,
            effectiveLanguage = effectiveLanguage,
            enterAction = resolveEnterAction(imeOptions, inputType),
            autoCapMode = autoCapMode,
            isPrivate = isPrivate,
            disableLearning = isPrivate || noPersonalized,
            disableAutoSpace = disableSensitiveTransforms,
            disableAdaptiveHitTest = disableSensitiveTransforms,
            isUrlOrEmail = isUrlOrEmail,
            isCodeOrTerminal = isCode,
        )
    }

    private fun resolveAutoCapMode(inputType: Int, disabled: Boolean): AutoCapMode {
        if (disabled) return AutoCapMode.NONE
        if ((inputType and TYPE_MASK_CLASS) != TYPE_CLASS_TEXT) return AutoCapMode.NONE
        return when {
            (inputType and TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0 -> AutoCapMode.CHARACTERS
            (inputType and TYPE_TEXT_FLAG_CAP_WORDS) != 0 -> AutoCapMode.WORDS
            (inputType and TYPE_TEXT_FLAG_CAP_SENTENCES) != 0 -> AutoCapMode.SENTENCES
            else -> AutoCapMode.NONE
        }
    }
}

/**
 * 按宿主应用记住用户手动切过的语言（如终端保持英文、微信保持中文），带容量上限与 TSV 持久化。
 *
 * 临时覆盖（密码/URL/邮箱/数字框）不应调用 [remember]，以免污染该应用的正常记忆。
 */
class AppLanguageMemory(private val maxApps: Int = DEFAULT_MAX_APPS) {

    private val entries = LinkedHashMap<String, String>(32, 0.75f, true)

    @Synchronized
    fun get(packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null
        return entries[packageName.trim()]
    }

    @Synchronized
    fun remember(packageName: String?, languageCode: String) {
        if (packageName.isNullOrBlank() || languageCode.isBlank()) return
        val key = packageName.trim()
        entries[key] = languageCode.trim()
        while (entries.size > maxApps) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }

    @Synchronized
    fun remove(packageName: String?) {
        if (packageName.isNullOrBlank()) return
        entries.remove(packageName.trim())
    }

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun encode(): String = entries.entries.joinToString("\n") { "${it.key}\t${it.value}" }

    companion object {
        const val DEFAULT_MAX_APPS = 100

        fun decode(raw: String, maxApps: Int = DEFAULT_MAX_APPS): AppLanguageMemory {
            val memory = AppLanguageMemory(maxApps)
            raw.lineSequence().forEach { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) return@forEach
                val pkg = line.substring(0, tab).trim()
                val lang = line.substring(tab + 1).trim()
                if (pkg.isNotEmpty() && lang.isNotEmpty()) {
                    memory.remember(pkg, lang)
                }
            }
            return memory
        }
    }
}
