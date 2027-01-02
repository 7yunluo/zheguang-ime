// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * 按应用记本机打过的词（支持中/英与技术词、30 天半衰期衰减、编码索引与 PMI/Lift 门控）：
 *
 * 底层逻辑已统一委托给共享 C++20 核心 `zg::AppWords`（`AppIdPolicy::PreserveRaw` 保留 Android 包名），
 * 仅在 Kotlin 侧补充 Android 词表的拼音与声母推导及 12 字纯汉字上限校验。
 */
class AppWords private constructor(
    private val handle: Long,
) : AutoCloseable {

    private val handleLock = ReentrantReadWriteLock()

    @Volatile
    private var closed = false
    private val cleaner = CoreNative.registerCleaner(this, handle, CoreNative::nativeAppWordsDestroy)

    data class ScoredAppWord(
        val word: String,
        val effectiveCount: Double,
        val lift: Double,
        val boost: Float,
    )

    private inline fun <R> withHandle(defaultValue: R, block: (Long) -> R): R {
        val lock = handleLock.readLock()
        lock.lock()
        return try {
            if (closed) defaultValue else block(handle)
        } finally {
            lock.unlock()
            CoreNative.keepAlive(this)
        }
    }

    override fun close() {
        val lock = handleLock.writeLock()
        lock.lock()
        try {
            if (closed) return
            closed = true
            cleaner()
        } finally {
            lock.unlock()
        }
    }

    /** 记一次上屏（向后兼容旧签名，自动推导编码）；支持纯汉字多字词与安全英文/技术词。 */
    fun record(packageName: String?, word: String) {
        recordWithCode(packageName, word, explicitCode = null, nowSec = currentUnixSec())
    }

    /** 记一次带可选编码与时间戳的上屏。 */
    fun recordWithCode(
        packageName: String?,
        word: String,
        explicitCode: String? = null,
        nowSec: Long = currentUnixSec(),
    ) {
        if (packageName.isNullOrBlank()) return
        val normalized = normalizeWordForAndroid(word) ?: return
        val resolvedCode = normalizeCode(explicitCode) ?: deriveCode(normalized)
        val initials = if (isPureHan(normalized)) initialsOfPinyin(normalized) else ""
        withHandle(Unit) { h ->
            CoreNative.nativeAppWordsRecord(
                handle = h,
                appId = packageName.trim(),
                word = normalized,
                code = resolvedCode,
                nowSec = nowSec,
                initialsCode = initials,
            )
        }
    }

    /** 原子回滚误上屏词（配合 [BackspaceDemoteTracker] 防止误词污染应用词频）。 */
    fun decrement(
        packageName: String?,
        word: String,
        amount: Double = 1.0,
        nowSec: Long = currentUnixSec(),
    ): Boolean {
        if (packageName.isNullOrBlank() || amount <= 0.0) return false
        val normalized = normalizeWordForAndroid(word) ?: return false
        return withHandle(false) { h ->
            CoreNative.nativeAppWordsDecrement(
                handle = h,
                appId = packageName.trim(),
                word = normalized,
                amount = amount,
                nowSec = nowSec,
            )
        }
    }

    /** 从所有应用中清除指定词（长按删词/屏蔽词时调用，防止旧应用词残留复活）。 */
    fun removeWord(word: String): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return false
        return withHandle(false) { h -> CoreNative.nativeAppWordsRemoveWord(h, trimmed) }
    }

    /** 这个应用里最常打的几个词，从多到少；[minCount] 用于过滤只偶然打过一两次的词。 */
    fun top(
        packageName: String?,
        limit: Int = MAX_CANDIDATES,
        minCount: Int = 1,
        nowSec: Long = currentUnixSec(),
    ): List<String> {
        if (packageName.isNullOrBlank() || limit <= 0) return emptyList()
        return withHandle(emptyList()) { h ->
            CoreNative.nativeAppWordsTop(
                handle = h,
                appId = packageName.trim(),
                limit = limit,
                minCount = minCount.coerceAtLeast(1),
                nowSec = nowSec,
            ).asList()
        }
    }

    /**
     * 按当前输入编码（全拼、简拼首字母或英文前缀）召回当前应用的专属高区分度词，
     * 通过 PMI/Lift 门控（`lift > MIN_LIFT && effCount >= MIN_CODE_PROMOTE_COUNT`）排除跨应用泛化词。
     */
    fun lookupByCode(
        packageName: String?,
        code: String,
        limit: Int = 6,
        minCount: Double = MIN_CODE_PROMOTE_COUNT,
        minLift: Double = MIN_LIFT,
        nowSec: Long = currentUnixSec(),
    ): List<ScoredAppWord> {
        if (packageName.isNullOrBlank() || limit <= 0) return emptyList()
        val queryCode = normalizeCode(code) ?: return emptyList()
        val outCounts = DoubleArray(limit)
        val outLifts = DoubleArray(limit)
        val outBoosts = FloatArray(limit)
        val words = withHandle(emptyArray()) { h ->
            CoreNative.nativeAppWordsLookupByCode(
                handle = h,
                appId = packageName.trim(),
                code = queryCode,
                limit = limit,
                minCount = minCount,
                minLift = minLift,
                nowSec = nowSec,
                outCounts = outCounts,
                outLifts = outLifts,
                outBoosts = outBoosts,
            )
        }
        if (words.isEmpty()) return emptyList()
        return List(words.size) { i ->
            ScoredAppWord(
                word = words[i],
                effectiveCount = outCounts[i],
                lift = outLifts[i],
                boost = outBoosts[i],
            )
        }
    }

    /** 计算某词在当前应用下的 PMI/Lift 区分度（供 `CandidateReranker` extraBoosts 注入）。 */
    fun boostFor(
        packageName: String?,
        word: String,
        minCount: Double = MIN_CODE_PROMOTE_COUNT,
        minLift: Double = MIN_LIFT,
        nowSec: Long = currentUnixSec(),
    ): Float {
        if (packageName.isNullOrBlank()) return 0f
        val norm = normalizeWordForAndroid(word) ?: return 0f
        return withHandle(0f) { h ->
            CoreNative.nativeAppWordsBoostFor(
                handle = h,
                appId = packageName.trim(),
                word = norm,
                nowSec = nowSec,
                minCount = minCount,
                minLift = minLift,
            )
        }
    }

    /** 落盘文本（保持前 3 列兼容旧格式，并附带时间戳与编码）。 */
    fun toText(nowSec: Long = currentUnixSec()): String =
        withHandle("") { h -> CoreNative.nativeAppWordsToText(h, nowSec) }

    companion object {
        const val MAX_APPS = 200
        const val MAX_WORDS = 500
        const val MAX_CANDIDATES = 2
        const val MIN_PROMOTE_COUNT = 3
        const val MIN_CODE_PROMOTE_COUNT = 2.0
        const val MIN_LIFT = 0.7
        const val HALF_LIFE_SEC = 30.0 * 24.0 * 3600.0
        const val MAX_AGE_SEC = 180L * 24L * 3600L

        fun empty(): AppWords {
            CoreNative.ensureLoaded()
            return AppWords(CoreNative.nativeAppWordsCreate(preserveRawAppId = true))
        }

        fun parse(text: String, nowSec: Long = currentUnixSec()): AppWords {
            val instance = empty()
            if (text.isBlank()) return instance
            // 对缺少编码列的旧 3/4 列 TSV 补齐拼音与声母编码，并过滤超出 Android 长度限制的纯汉字词
            val enriched = buildString(text.length + 64) {
                for (line in text.lineSequence()) {
                    if (line.isBlank() || line.startsWith("#")) continue
                    val fields = line.split('\t')
                    if (fields.size < 3) continue
                    val pkg = fields[0].trim()
                    val word = normalizeWordForAndroid(fields[1]) ?: continue
                    val weight = fields[2].trim()
                    val lastSec = fields.getOrNull(3)?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: nowSec
                    val explicitCode = fields.getOrNull(4)?.trim()
                    val code = normalizeCode(explicitCode) ?: deriveCode(word)
                    val initials = fields.getOrNull(5)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: if (isPureHan(word)) initialsOfPinyin(word) else ""
                    append(pkg).append('\t')
                        .append(word).append('\t')
                        .append(weight).append('\t')
                        .append(lastSec).append('\t')
                        .append(code)
                    if (initials.isNotEmpty()) {
                        append('\t').append(initials)
                    }
                    append('\n')
                }
            }
            instance.withHandle(Unit) { h ->
                CoreNative.nativeAppWordsParseFromText(h, enriched, nowSec)
            }
            return instance
        }

        private fun normalizeWordForAndroid(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (isPureHan(trimmed)) {
                val simp = HanVariant.toSimplified(trimmed)
                return simp.takeIf { it.length in 2..TypingStats.MAX_WORD_LENGTH }
            }
            return trimmed.takeIf { EnglishLearned.isLearnableToken(it) }
        }

        private fun isPureHan(word: String): Boolean =
            word.isNotEmpty() && word.all { it in '\u4E00'..'\u9FFF' }

        private fun normalizeCode(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                val lower = ch.lowercaseChar()
                if (lower in 'a'..'z' || lower in '0'..'9' || lower == ';') sb.append(lower)
            }
            return sb.toString().ifEmpty { null }
        }

        private fun deriveCode(word: String): String {
            if (!isPureHan(word)) return word.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }
            val pinyin = runCatching { PinyinLexicon.pinyin(word) }.getOrNull() ?: return ""
            return pinyin.replace(" ", "").lowercase(Locale.ROOT)
        }

        private fun initialsOfPinyin(word: String): String {
            val pinyin = runCatching { PinyinLexicon.pinyin(word) }.getOrNull() ?: return ""
            val parts = pinyin.split(' ').filter { it.isNotEmpty() }
            if (parts.size < 2) return ""
            val sb = StringBuilder(parts.size)
            for (p in parts) sb.append(p[0].lowercaseChar())
            return sb.toString()
        }

        private fun currentUnixSec(): Long = System.currentTimeMillis() / 1000L
    }
}
