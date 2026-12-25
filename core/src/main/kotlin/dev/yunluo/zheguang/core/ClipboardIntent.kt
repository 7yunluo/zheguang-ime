// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 剪贴板文本识别出的意图分类。 */
enum class ClipboardIntentKind(val badge: String) {
    /** 短信/登录/安全验证码（4–8 位），2 分钟短生命周期建议且不入话题记忆；允许剪贴板历史与跨设备云同步。 */
    OTP("验证码"),

    /** 网址链接。 */
    URL("链接"),

    /** 邮箱地址。 */
    EMAIL("邮箱"),

    /** 会议号（腾讯会议 / 飞书会议 / 钉钉会议 / Zoom / Teams）。 */
    MEETING("会议"),

    /** 电话/手机号。 */
    PHONE("电话"),

    /** 快递/物流单号。 */
    TRACKING("单号"),

    /** 普通文本。 */
    PLAIN(""),
}

/**
 * 剪贴板意图解析结果。
 *
 * @param kind 识别出的意图类型
 * @param primaryText 推荐一键粘贴的核心内容（如提取出的 6 位验证码、纯 URL、纯手机号或快递单号）
 * @param rawText 剪贴板原始全文
 * @param badge 展示在建议胶囊左侧的短标签（空串表示不画角标）
 * @param sensitive 是否属于短生命周期/不入话题记忆的敏感建议（验证码或系统标记 `EXTRA_IS_SENSITIVE`；仅系统 `EXTRA_IS_SENSITIVE` 才跳过剪贴板历史与云同步）
 * @param ttlMs 该建议的有效期（毫秒），超时后自动隐藏不再打扰
 * @param extracted 是否从更长文本中提取出了子片段（为 true 时建议同时保留全文备用能力）
 */
data class ClipboardIntentResult(
    val kind: ClipboardIntentKind,
    val primaryText: String,
    val rawText: String,
    val badge: String = kind.badge,
    val sensitive: Boolean = false,
    val ttlMs: Long = ClipboardIntent.NORMAL_TTL_MS,
    val extracted: Boolean = primaryText != rawText.trim(),
) {
    /** 原始全文非空且去除首尾空白后与建议粘贴内容不同时，在右侧展示「完整粘贴」。 */
    val hasFullPaste: Boolean
        get() = ClipboardIntent.hasFullPasteOption(primaryText, rawText)

    /** 当前时刻 [nowMs] 下该建议是否已过期；[copyStampMs] <= 0 时不按时间作废。 */
    fun isExpired(copyStampMs: Long, nowMs: Long): Boolean =
        ClipboardIntent.isExpired(ttlMs, copyStampMs, nowMs)
}

/** 待展示的一条剪贴板快捷粘贴建议（本地、云端与敏感剪贴板共用）。 */
data class ClipboardPasteSuggestion(
    val text: String,
    val stamp: Long,
    val fromCloud: Boolean = false,
    /** 仅系统标记 `EXTRA_IS_SENSITIVE` 的敏感内容为 true（不写 prefs、不入历史、不上云）。 */
    val sensitive: Boolean = false,
    val badge: String = "",
    val ttlMs: Long = ClipboardIntent.NORMAL_TTL_MS,
    val rawText: String = text,
) {
    /** 提取后的粘贴内容与剪贴板原始全文不同时，右侧展示「完整粘贴」。 */
    val hasFullPaste: Boolean
        get() = ClipboardIntent.hasFullPasteOption(text, rawText)

    /**
     * 解析点按主建议或「完整粘贴」时应提交的内容与来源（恒为 [CommitSource.CLIPBOARD_PASTE]）。
     */
    fun resolveCommit(full: Boolean = false): ClipboardPasteCommit {
        val useFull = full && rawText.isNotBlank()
        return ClipboardPasteCommit(
            text = if (useFull) rawText else text,
            rawText = rawText,
            stamp = stamp,
            fromCloud = fromCloud,
            sensitive = sensitive,
            isFullPaste = full && hasFullPaste,
            source = CommitSource.CLIPBOARD_PASTE,
        )
    }

    companion object {
        fun fromIntent(
            intent: ClipboardIntentResult,
            stamp: Long,
            fromCloud: Boolean = false,
            sensitive: Boolean = false,
            rawText: String = intent.rawText,
        ): ClipboardPasteSuggestion = ClipboardPasteSuggestion(
            text = intent.primaryText,
            stamp = stamp,
            fromCloud = fromCloud,
            sensitive = sensitive,
            badge = intent.badge,
            ttlMs = intent.ttlMs,
            rawText = rawText,
        )
    }
}

/** 剪贴板快捷建议触发粘贴后的提交指令。 */
data class ClipboardPasteCommit(
    val text: String,
    val rawText: String,
    val stamp: Long,
    val fromCloud: Boolean,
    val sensitive: Boolean,
    val isFullPaste: Boolean,
    val source: CommitSource = CommitSource.CLIPBOARD_PASTE,
)

/**
 * 剪贴板建议槽位状态机（纯 Kotlin，便于跨模块复核粘贴/完整粘贴/收起生命周期）。
 */
class ClipboardPasteSlot {
    var active: ClipboardPasteSuggestion? = null
        private set

    fun show(suggestion: ClipboardPasteSuggestion?) {
        active = suggestion
    }

    fun dismiss(): ClipboardPasteSuggestion? {
        val current = active ?: return null
        active = null
        return current
    }

    /** 触发主建议粘贴或右侧「完整粘贴」并自动收起当前建议。 */
    fun commit(full: Boolean = false): ClipboardPasteCommit? {
        val current = active ?: return null
        active = null
        return current.resolveCommit(full = full)
    }
}

/**
 * 剪贴板智能意图提取器（纯 Kotlin，无 Android 依赖）。
 *
 * 识别优先级：验证码 (OTP) > 网址 (URL) > 快递单号 (Tracking) > 电话号码 (Phone) > 普通文本 (Plain)。
 */
object ClipboardIntent {

    /** 验证码/敏感内容建议有效期：2 分钟。 */
    const val OTP_TTL_MS: Long = 2 * 60_000L

    /** 普通剪贴板建议有效期：5 分钟。 */
    const val NORMAL_TTL_MS: Long = 5 * 60_000L

    /** 右侧完整粘贴按钮文案。 */
    const val FULL_PASTE_LABEL: String = "完整粘贴"

    /** 判断是否应在建议栏右侧提供「完整粘贴」：原始全文非空且去首尾空白后与建议文本不同。 */
    fun hasFullPasteOption(pasteText: String, rawText: String): Boolean =
        rawText.isNotBlank() && rawText.trim() != pasteText.trim()

    /** 参与正则扫描的最大长度，避免超长文章卡顿。 */
    private const val MAX_SCAN_LENGTH = 512

    // 中文与英文验证码关键词
    private val OTP_CUE_REGEX = Regex(
        "(验证码|校验码|动态码|动态密码|安全码|确认码|动态口令|认证码|登录码|短信码|随机码|激活码|" +
            "verification\\s+code|verify\\s+code|security\\s+code|auth(?:entication)?\\s+code|" +
            "login\\s+code|one[-\\s]?time\\s+(?:code|passcode|password)|passcode|\\botp\\b|\\bpin\\s+code\\b|\\bcode\\b)",
        RegexOption.IGNORE_CASE,
    )

    // 紧跟关键词后的 4–8 位数字或全大写字母数字验证码
    private val OTP_AFTER_CUE = Regex(
        """^[\s:：为是,，、\[\]【】()（）"'“”]*([0-9]{4,8}|(?=[A-Z0-9]{4,8}\b)(?=[A-Z0-9]*[0-9])[A-Z0-9]{4,8})(?![0-9A-Za-z])""",
    )

    // 关键词之前紧邻的 4–8 位纯数字验证码（如「482916 is your verification code」或「482916（验证码）」）
    private val OTP_BEFORE_CUE = Regex(
        """(?<![0-9A-Za-z])([0-9]{4,8})[\s:：,，\[\]【】()（）"'“”]*(?:is\s+your\s+|为您的?|是您的?)?$""",
        RegexOption.IGNORE_CASE,
    )

    // 兜底：同句中独立 4–8 位纯数字（需避开年份/金额/时长/手机号）
    private val STANDALONE_DIGITS = Regex("""(?<![0-9A-Za-z\-/:.])([0-9]{4,8})(?![0-9A-Za-z])""")

    // 裸 4–8 位数字（系统标记敏感时直接判为 OTP）
    private val BARE_OTP_DIGITS = Regex("""^[0-9]{4,8}$""")

    // URL 提取
    private val URL_REGEX = Regex(
        """https?://[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+""",
        RegexOption.IGNORE_CASE,
    )

    // 邮箱地址提取
    private val EMAIL_REGEX = Regex(
        """(?<![A-Za-z0-9._%+\-/])([A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,24})(?![A-Za-z0-9._%+\-])""",
    )

    // 会议号关键词与 9–11 位会议号提取（支持空格/横线分组，如 824-519-3042 / 123 456 789）
    private val MEETING_CUE_REGEX = Regex(
        "(会议号|会议\\s*ID|会议码|腾讯会议|飞书会议|钉钉会议|Zoom|Teams|Meeting\\s*ID|Room\\s*ID)",
        RegexOption.IGNORE_CASE,
    )
    private val MEETING_CODE_REGEX = Regex(
        """(?<![0-9])([0-9]{3}(?:[\s\-]?[0-9]{3,4}){2})(?![0-9])""",
    )

    // 常见快递公司带前缀单号（顺丰/圆通/极兔/京东/申通/中通/德邦/EMS 等）
    private val PREFIXED_TRACKING_REGEX = Regex(
        """(?<![A-Za-z0-9])((?:SF|YT|JT|JD[A-Z]?|STO|ZTO|YTO|YD|DPK|EMS|KK|TB|FX|TT|HTKY)[0-9]{10,16})(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE,
    )

    // 快递语义关键词 + 10–18 位数字单号
    private val TRACKING_CUE_REGEX = Regex(
        "(单号|快递|运单|物流|顺丰|中通|圆通|韵达|申通|极兔|京东物流|邮政|EMS|tracking)",
        RegexOption.IGNORE_CASE,
    )
    private val NUMERIC_TRACKING_REGEX = Regex("""(?<![0-9])([0-9]{10,18})(?![0-9])""")

    // 中国大陆手机号（支持 +86、空格、短横线分隔）、座机与 400/800 客服电话
    private val CN_MOBILE_REGEX = Regex("""(?<![0-9])(?:\+?86[\s\-]?)?(1[3-9][0-9][\s\-]?[0-9]{4}[\s\-]?[0-9]{4})(?![0-9])""")
    private val CN_LANDLINE_REGEX = Regex("""(?<![0-9])(0[0-9]{2,3}-[0-9]{7,8})(?![0-9])""")
    private val SERVICE_PHONE_REGEX = Regex("""(?<![0-9])((?:400|800)-?[0-9]{3}-?[0-9]{4})(?![0-9])""")

    /** 判断某条记录在给定时间下是否已超过 [ttlMs]。 */
    fun isExpired(ttlMs: Long, copyStampMs: Long, nowMs: Long): Boolean {
        if (copyStampMs <= 0L || nowMs <= copyStampMs || ttlMs <= 0L) return false
        return (nowMs - copyStampMs) > ttlMs
    }

    /**
     * 解析剪贴板文本意图并校验 TTL；空文本或已过期时返回 null。
     *
     * @param text 剪贴板文本
     * @param nowMs 当前系统毫秒时间戳
     * @param copyStampMs 复制时间戳（<=0 表示未知，不触发过期）
     * @param isSystemSensitive 系统剪贴板是否带 `EXTRA_IS_SENSITIVE` 标记
     */
    fun extract(
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        copyStampMs: Long = nowMs,
        isSystemSensitive: Boolean = false,
    ): ClipboardIntentResult? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        val scanned = if (trimmed.length > MAX_SCAN_LENGTH) trimmed.substring(0, MAX_SCAN_LENGTH) else trimmed

        // 1. 验证码（OTP）：最高优先级，2 分钟 TTL，标记 sensitive（用于跳过话题记忆与短周期展示；允许剪贴板复制与云同步）
        val otp = extractOtp(scanned, isSystemSensitive)
        if (otp != null) {
            if (isExpired(OTP_TTL_MS, copyStampMs, nowMs)) return null
            return ClipboardIntentResult(
                kind = ClipboardIntentKind.OTP,
                primaryText = otp,
                rawText = text,
                badge = ClipboardIntentKind.OTP.badge,
                sensitive = true,
                ttlMs = OTP_TTL_MS,
                extracted = otp != trimmed,
            )
        }

        // 系统标记敏感但不是典型验证码：仍走短生命周期敏感普通提示
        if (isSystemSensitive) {
            if (isExpired(OTP_TTL_MS, copyStampMs, nowMs)) return null
            return ClipboardIntentResult(
                kind = ClipboardIntentKind.PLAIN,
                primaryText = trimmed,
                rawText = text,
                badge = "",
                sensitive = true,
                ttlMs = OTP_TTL_MS,
                extracted = false,
            )
        }

        // 非敏感内容统一 5 分钟 TTL
        if (isExpired(NORMAL_TTL_MS, copyStampMs, nowMs)) return null

        // 2. 会议号（放在 URL/电话/单号之前，避免 9-11 位会议号被误拆成手机号或单号）
        val meeting = extractMeeting(scanned)
        if (meeting != null) {
            return ClipboardIntentResult(
                kind = ClipboardIntentKind.MEETING,
                primaryText = meeting,
                rawText = text,
                badge = ClipboardIntentKind.MEETING.badge,
                sensitive = false,
                ttlMs = NORMAL_TTL_MS,
                extracted = meeting != trimmed,
            )
        }

        // 3. 网址 URL
        val url = extractUrl(scanned)
        if (url != null) {
            return ClipboardIntentResult(
                kind = ClipboardIntentKind.URL,
                primaryText = url,
                rawText = text,
                badge = ClipboardIntentKind.URL.badge,
                sensitive = false,
                ttlMs = NORMAL_TTL_MS,
                extracted = url != trimmed,
            )
        }

        // 4. 邮箱地址
        val email = extractEmail(scanned)
        if (email != null) {
            return ClipboardIntentResult(
                kind = ClipboardIntentKind.EMAIL,
                primaryText = email,
                rawText = text,
                badge = ClipboardIntentKind.EMAIL.badge,
                sensitive = false,
                ttlMs = NORMAL_TTL_MS,
                extracted = email != trimmed,
            )
        }

        // 5. 快递单号（放在电话之前，避免含 11 位数字的长单号被误拆成手机号）
        val tracking = extractTracking(scanned)
        if (tracking != null) {
            return ClipboardIntentResult(
                kind = ClipboardIntentKind.TRACKING,
                primaryText = tracking,
                rawText = text,
                badge = ClipboardIntentKind.TRACKING.badge,
                sensitive = false,
                ttlMs = NORMAL_TTL_MS,
                extracted = tracking != trimmed,
            )
        }

        // 4. 电话号码
        val phone = extractPhone(scanned)
        if (phone != null) {
            return ClipboardIntentResult(
                kind = ClipboardIntentKind.PHONE,
                primaryText = phone,
                rawText = text,
                badge = ClipboardIntentKind.PHONE.badge,
                sensitive = false,
                ttlMs = NORMAL_TTL_MS,
                extracted = phone != trimmed,
            )
        }

        // 5. 普通文本
        return ClipboardIntentResult(
            kind = ClipboardIntentKind.PLAIN,
            primaryText = trimmed,
            rawText = text,
            badge = "",
            sensitive = false,
            ttlMs = NORMAL_TTL_MS,
            extracted = false,
        )
    }

    /** 提取验证码：支持中文/英文短信、紧跟在关键词前后或同句中独立 4–8 位码。 */
    fun extractOtp(text: String, isSystemSensitive: Boolean = false): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (isSystemSensitive && BARE_OTP_DIGITS.matches(trimmed)) return trimmed

        val cueMatch = OTP_CUE_REGEX.find(trimmed) ?: return null

        // 1) 紧跟关键词之后（最常见：「您的验证码是482916」「code: 739104」）
        val tail = trimmed.substring(cueMatch.range.last + 1)
        OTP_AFTER_CUE.find(tail)?.groupValues?.getOrNull(1)?.let { code ->
            if (!isFalsePositiveOtp(trimmed, cueMatch.range.last + 1 + tail.indexOf(code), code)) {
                return code
            }
        }

        // 2) 紧贴关键词之前（如「482916 is your verification code」「482916为本次验证码」）
        val head = trimmed.substring(0, cueMatch.range.first)
        OTP_BEFORE_CUE.find(head)?.groupValues?.getOrNull(1)?.let { code ->
            return code
        }

        // 3) 兜底：在关键词前后 48 字符窗口内寻找最贴近的 4–8 位纯数字，排除年份/金额/时长
        val winStart = (cueMatch.range.first - 32).coerceAtLeast(0)
        val winEnd = (cueMatch.range.last + 48).coerceAtMost(trimmed.length)
        val window = trimmed.substring(winStart, winEnd)
        val cueCenter = cueMatch.range.first - winStart
        val candidates = STANDALONE_DIGITS.findAll(window)
            .map { m -> m.groupValues[1] to (winStart + m.range.first) }
            .filter { (code, absStart) -> !isFalsePositiveOtp(trimmed, absStart, code) }
            .toList()
        if (candidates.isEmpty()) return null
        return candidates.minByOrNull { (_, absStart) ->
            kotlin.math.abs((absStart - winStart) - cueCenter)
        }?.first
    }

    private fun isFalsePositiveOtp(fullText: String, startIndex: Int, code: String): Boolean {
        val endIndex = startIndex + code.length
        val after = fullText.getOrNull(endIndex)
        // 排除年份/金额/时长/人数（如 2026年、5000元、300秒、5分钟）
        if (after != null && after in "年月日时分秒元块万亿千%") return true
        // 排除常见四位年份（19xx / 20xx）
        if (code.length == 4 && (code.startsWith("19") || code.startsWith("20"))) {
            val prev = fullText.getOrNull(startIndex - 1)
            if (after == '-' || after == '/' || prev == '-' || prev == '/') return true
        }
        return false
    }

    /** 提取第一条 URL，并剥离句末可能误吞的标点。 */
    fun extractUrl(text: String): String? {
        val match = URL_REGEX.find(text) ?: return null
        var url = match.value
        while (url.isNotEmpty() && url.last() in ".,;:!?)】）】>\"'") {
            // 保留成对括号（例如 Wikipedia URL 中的 `_(programming)`）
            if (url.last() == ')' && url.count { it == '(' } >= url.count { it == ')' }) break
            url = url.dropLast(1)
        }
        return url.takeIf { it.length >= 10 && it.contains('.') }
    }

    /** 提取第一条邮箱地址。 */
    fun extractEmail(text: String): String? =
        EMAIL_REGEX.find(text)?.groupValues?.getOrNull(1)

    /** 提取会议号（需带会议关键词，规范输出 9–11 位纯数字）。 */
    fun extractMeeting(text: String): String? {
        if (!MEETING_CUE_REGEX.containsMatchIn(text)) return null
        for (m in MEETING_CODE_REGEX.findAll(text)) {
            val digits = m.groupValues[1].filter { it in '0'..'9' }
            if (digits.length in 9..11) return digits
        }
        return null
    }

    /** 提取快递单号。 */
    fun extractTracking(text: String): String? {
        PREFIXED_TRACKING_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { return it.uppercase() }
        if (!TRACKING_CUE_REGEX.containsMatchIn(text)) return null
        return NUMERIC_TRACKING_REGEX.find(text)?.groupValues?.getOrNull(1)
    }

    /** 提取手机号或固定/客服电话（手机号规范去除空格与短横线）。 */
    fun extractPhone(text: String): String? {
        CN_MOBILE_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { raw ->
            val digits = raw.filter { it in '0'..'9' }
            if (digits.length == 11) return digits
        }
        SERVICE_PHONE_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { return it }
        CN_LANDLINE_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }
}
