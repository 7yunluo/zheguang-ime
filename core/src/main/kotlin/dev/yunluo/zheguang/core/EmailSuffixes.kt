// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import kotlin.math.pow

/**
 * 光标前刚打出「@」或「@域名片段」时，给出常用邮箱后缀候选，并支持按个人衰减使用频率重排与学习自定义域名。
 *
 * 只认字符串，不依赖 Android 或会话状态。
 */
object EmailSuffixes {

    /** 最多往回看多少个字符。 */
    const val MAX_SCAN = 64

    val DEFAULT_SUFFIXES: List<String> = listOf(
        "qq.com",
        "163.com",
        "gmail.com",
        "outlook.com",
        "126.com",
        "icloud.com",
        "foxmail.com",
        "hotmail.com",
        "sina.com",
        "yeah.net",
        "139.com",
        "189.cn",
        "yahoo.com",
        "live.com",
        "proton.me",
    )

    data class Match(
        val prefix: String,
        val suffixes: List<String>,
    )

    data class Completion(
        val deleteBefore: Int,
        val insertText: String,
    )

    /**
     * 从光标前文本末尾匹配 `@` 与已输入的域名前缀；没匹配到或已经完整命中某个后缀时返回 null。
     */
    fun match(beforeCursor: String, candidates: List<String> = DEFAULT_SUFFIXES): Match? {
        if (beforeCursor.isEmpty() || candidates.isEmpty()) return null
        var at = beforeCursor.length
        while (at > 0 && isDomainChar(beforeCursor[at - 1])) {
            at--
        }
        if (at == 0 || beforeCursor[at - 1] != '@') return null
        if (at >= 2 && beforeCursor[at - 2] == '@') return null
        val prefix = beforeCursor.substring(at)
        val matched = if (prefix.isEmpty()) {
            candidates
        } else {
            candidates.filter {
                it.startsWith(prefix, ignoreCase = true) && !it.equals(prefix, ignoreCase = true)
            }
        }
        if (matched.isEmpty()) return null
        return Match(prefix = prefix, suffixes = matched)
    }

    /** 选中某条后缀后，按已输入前缀计算还需删掉多少前缀再补全。 */
    fun completion(prefix: String, suffix: String): Completion {
        if (prefix.isEmpty()) return Completion(deleteBefore = 0, insertText = suffix)
        if (suffix.startsWith(prefix)) {
            return Completion(deleteBefore = 0, insertText = suffix.substring(prefix.length))
        }
        return Completion(deleteBefore = prefix.length, insertText = suffix)
    }

    /** 校验一个邮箱域名是否合法（例如 `company.io`、`tsinghua.edu.cn`）。 */
    fun isValidDomain(domain: String): Boolean {
        val d = domain.trim().lowercase(Locale.ROOT)
        if (d.length !in 4..64 || '.' !in d) return false
        if (d.startsWith('.') || d.endsWith('.') || d.startsWith('-') || d.endsWith('-')) return false
        val labels = d.split('.')
        if (labels.size < 2 || labels.last().length < 2) return false
        if (!labels.last().all { it in 'a'..'z' }) return false
        return labels.all { label ->
            label.isNotEmpty() &&
                !label.startsWith('-') && !label.endsWith('-') &&
                label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
        }
    }

    /** 从完整邮箱或含邮箱文本中提取末尾合法域名。 */
    fun extractDomainFromEmail(text: String): String? {
        if (text.isBlank()) return null
        val trimmed = text.trim().trimEnd(',', '.', ';', ')', ']', '>', '。', '，')
        val at = trimmed.lastIndexOf('@')
        if (at <= 0 || at + 1 >= trimmed.length) return null
        val local = trimmed.substring(0, at).takeLastWhile {
            it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._+-"
        }
        if (local.isEmpty()) return null
        val domain = trimmed.substring(at + 1).lowercase(Locale.ROOT)
        return domain.takeIf(::isValidDomain)
    }

    private fun isDomainChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '-'
}

/**
 * 自适应个人邮箱后缀记忆：按 60 天半衰期衰减频率重排默认后缀，并自动记住企业/校园等自定义域名。
 */
class AdaptiveEmailSuffixes private constructor(
    private val usage: LinkedHashMap<String, DomainStat> = LinkedHashMap(),
) {

    private class DomainStat(
        var weight: Double,
        var lastSec: Long,
    )

    private val lock = Any()

    /** 记录用户选用或输入了一个邮箱域名（同时兼容默认域名与自定义域名）。 */
    fun recordDomain(domain: String, nowSec: Long = currentUnixSec()): Boolean {
        val norm = domain.trim().lowercase(Locale.ROOT)
        if (!EmailSuffixes.isValidDomain(norm)) return false
        synchronized(lock) {
            val existing = usage[norm]
            if (existing == null) {
                usage[norm] = DomainStat(1.0, nowSec)
            } else {
                existing.weight = (existing.weight * decayFactor(existing.lastSec, nowSec) + 1.0).coerceAtMost(MAX_WEIGHT)
                existing.lastSec = nowSec
            }
            evictIfNeededLocked(nowSec)
        }
        return true
    }

    /** 从完整上屏的邮箱字符串自动提取并记录域名。 */
    fun recordFromEmail(text: String, nowSec: Long = currentUnixSec()): Boolean {
        val domain = EmailSuffixes.extractDomainFromEmail(text) ?: return false
        return recordDomain(domain, nowSec)
    }

    /** 按个人衰减频率降序排好常用域名，其余未用过的默认域名紧随其后。 */
    fun orderedSuffixes(nowSec: Long = currentUnixSec()): List<String> {
        val rankedPersonal = synchronized(lock) {
            usage.entries
                .mapNotNull { (domain, stat) ->
                    val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
                    if (eff >= MIN_EFFECTIVE_WEIGHT) domain to eff else null
                }
                .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
                .map { it.first }
        }
        if (rankedPersonal.isEmpty()) return EmailSuffixes.DEFAULT_SUFFIXES
        val seen = LinkedHashSet<String>(rankedPersonal.size + EmailSuffixes.DEFAULT_SUFFIXES.size)
        seen.addAll(rankedPersonal)
        seen.addAll(EmailSuffixes.DEFAULT_SUFFIXES)
        return seen.toList()
    }

    /** 使用个人重排后的候选表执行 `@` 后缀匹配。 */
    fun match(beforeCursor: String, nowSec: Long = currentUnixSec()): EmailSuffixes.Match? =
        EmailSuffixes.match(beforeCursor, orderedSuffixes(nowSec))

    /** 持久化为 TSV：`domain\tweight\tlastSec`。 */
    fun toText(nowSec: Long = currentUnixSec()): String = synchronized(lock) {
        buildString(usage.size * 24) {
            for ((domain, stat) in usage) {
                val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
                if (eff < MIN_EFFECTIVE_WEIGHT) continue
                append(domain).append('\t')
                    .append(String.format(Locale.US, "%.4f", eff)).append('\t')
                    .append(if (nowSec > 0L) nowSec else stat.lastSec)
                    .append('\n')
            }
        }
    }

    private fun evictIfNeededLocked(nowSec: Long) {
        if (usage.size <= MAX_CUSTOM_DOMAINS) return
        val victims = usage.entries
            .sortedBy { it.value.weight * decayFactor(it.value.lastSec, nowSec) }
            .take(usage.size - MAX_CUSTOM_DOMAINS)
            .map { it.key }
        for (v in victims) usage.remove(v)
    }

    companion object {
        const val HALF_LIFE_SEC = 60.0 * 24.0 * 3600.0
        const val MAX_AGE_SEC = 365L * 24L * 3600L
        const val MAX_CUSTOM_DOMAINS = 64
        private const val MAX_WEIGHT = 500.0
        private const val MIN_EFFECTIVE_WEIGHT = 0.05

        fun empty(): AdaptiveEmailSuffixes = AdaptiveEmailSuffixes()

        fun parse(text: String, nowSec: Long = currentUnixSec()): AdaptiveEmailSuffixes {
            val map = LinkedHashMap<String, DomainStat>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val fields = line.split('\t')
                if (fields.size < 2) continue
                val domain = fields[0].trim().lowercase(Locale.ROOT)
                if (!EmailSuffixes.isValidDomain(domain)) continue
                val weight = fields[1].trim().toDoubleOrNull() ?: continue
                val lastSec = fields.getOrNull(2)?.trim()?.toLongOrNull() ?: nowSec
                if (weight <= 0.0 || lastSec <= 0L) continue
                val eff = weight * decayFactor(lastSec, nowSec)
                if (eff < MIN_EFFECTIVE_WEIGHT) continue
                map[domain] = DomainStat(weight.coerceAtMost(MAX_WEIGHT), lastSec)
            }
            val instance = AdaptiveEmailSuffixes(map)
            synchronized(instance.lock) { instance.evictIfNeededLocked(nowSec) }
            return instance
        }

        private fun decayFactor(lastSec: Long, nowSec: Long): Double {
            if (lastSec <= 0L || nowSec <= 0L || nowSec <= lastSec) return 1.0
            val age = nowSec - lastSec
            if (age > MAX_AGE_SEC) return 0.0
            return 0.5.pow(age.toDouble() / HALF_LIFE_SEC)
        }

        private fun currentUnixSec(): Long = System.currentTimeMillis() / 1000L
    }
}
