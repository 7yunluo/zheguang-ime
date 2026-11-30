// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.net.URI
import java.util.Locale

/** 语义化版本号（支持可选 `v` / 平台前缀与预发布标签，如 `v0.15.1`、`android-v0.16.0-beta.2`）。 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<PreReleasePart> = emptyList(),
) : Comparable<SemVer> {

    sealed interface PreReleasePart : Comparable<PreReleasePart> {
        data class Numeric(val value: Long) : PreReleasePart {
            override fun compareTo(other: PreReleasePart): Int = when (other) {
                is Numeric -> value.compareTo(other.value)
                is Text -> -1 // SemVer 规定数字段优先级低于字母段
            }
        }

        data class Text(val value: String) : PreReleasePart {
            override fun compareTo(other: PreReleasePart): Int = when (other) {
                is Numeric -> 1
                is Text -> value.compareTo(other.value)
            }
        }
    }

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (preRelease.isEmpty() && other.preRelease.isEmpty()) return 0
        if (preRelease.isEmpty()) return 1 // 正式版高于同号预发布版
        if (other.preRelease.isEmpty()) return -1
        val count = maxOf(preRelease.size, other.preRelease.size)
        for (i in 0 until count) {
            val a = preRelease.getOrNull(i) ?: return -1
            val b = other.preRelease.getOrNull(i) ?: return 1
            val cmp = a.compareTo(b)
            if (cmp != 0) return cmp
        }
        return 0
    }

    companion object {
        private val PATTERN = Regex("""^(?:[a-zA-Z]+-)?[vV]?(\d+)\.(\d+)(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""")

        fun parse(raw: String): SemVer? {
            val trimmed = raw.trim()
            val match = PATTERN.matchEntire(trimmed) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            val preRaw = match.groupValues[4]
            val preParts = if (preRaw.isEmpty()) {
                emptyList()
            } else {
                preRaw.split('.').filter { it.isNotEmpty() }.map { token ->
                    token.toLongOrNull()?.let { PreReleasePart.Numeric(it) }
                        ?: PreReleasePart.Text(token)
                }
            }
            return SemVer(major, minor, patch, preParts)
        }

        fun isNewer(candidate: String, installed: String): Boolean {
            val candVer = parse(candidate) ?: return false
            val instVer = parse(installed) ?: return false
            return candVer > instVer
        }
    }
}

/** GitHub Releases 下载与接口 URL 白名单校验（防恶意重定向）。 */
object GitHubHostPolicy {
    fun isTrustedUrl(url: String): Boolean {
        val uri = runCatching { URI.create(url.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "github.com" ||
            host == "api.github.com" ||
            host.endsWith(".github.com") ||
            host.endsWith(".githubusercontent.com")
    }
}

/** 解析 Release 校验字段与 `.sha256` / `checksums.txt` 文本。 */
object ReleaseChecksumParser {
    private val HEX_64 = Regex("""^[0-9a-f]{64}$""")
    private val LINE_HASH = Regex("""^\s*([0-9a-fA-F]{64})\s+\*?(\S+)\s*$""")

    fun parseDigestField(digest: String?): String? {
        val raw = digest?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val hex = raw.removePrefix("sha256:").removePrefix("SHA256:").lowercase(Locale.ROOT)
        return hex.takeIf { HEX_64.matches(it) }
    }

    fun extractSha256FromText(text: String, assetName: String): String? {
        val targetBase = assetName.substringAfterLast('/')
        var singleHashCandidate: String? = null
        val nonBlankLines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (nonBlankLines.size == 1 && HEX_64.matches(nonBlankLines[0].lowercase(Locale.ROOT))) {
            return nonBlankLines[0].lowercase(Locale.ROOT)
        }
        for (line in nonBlankLines) {
            val m = LINE_HASH.matchEntire(line) ?: continue
            val hash = m.groupValues[1].lowercase(Locale.ROOT)
            val file = m.groupValues[2].removePrefix("./").substringAfterLast('/')
            if (file.equals(targetBase, ignoreCase = true)) {
                return hash
            }
            if (singleHashCandidate == null) singleHashCandidate = hash
        }
        return if (nonBlankLines.size == 1) singleHashCandidate else null
    }
}

/** GitHub Release 资产条目（纯数据模型，供匹配逻辑单测）。 */
data class ReleaseAssetInfo(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val digest: String? = null,
)

/** 按平台架构匹配 GitHub Release 产物与校验文件。 */
object ReleaseAssetMatcher {

    private val KNOWN_ANDROID_ABI_TOKENS = listOf(
        "arm64-v8a" to listOf("arm64-v8a", "arm64", "aarch64"),
        "armeabi-v7a" to listOf("armeabi-v7a", "armeabi", "armv7"),
        "x86_64" to listOf("x86_64", "x64", "amd64"),
        "x86" to listOf("x86"),
    )

    fun pickAndroidApk(assets: List<ReleaseAssetInfo>, supportedAbis: List<String>): ReleaseAssetInfo? {
        val apks = assets.filter {
            it.name.lowercase(Locale.ROOT).endsWith(".apk") &&
                GitHubHostPolicy.isTrustedUrl(it.downloadUrl)
        }
        if (apks.isEmpty()) return null

        val normalizedAbis = supportedAbis.map { it.lowercase(Locale.ROOT) }
        var best: ReleaseAssetInfo? = null
        var bestScore = Int.MIN_VALUE

        for (asset in apks) {
            val lower = asset.name.lowercase(Locale.ROOT)
            val matchedAbiIdx = normalizedAbis.indexOfFirst { abi ->
                val tokens = KNOWN_ANDROID_ABI_TOKENS.firstOrNull { it.first == abi }?.second ?: listOf(abi)
                tokens.any { token -> hasAbiToken(lower, token) }
            }
            val anyKnownAbi = KNOWN_ANDROID_ABI_TOKENS.any { (_, tokens) ->
                tokens.any { token -> hasAbiToken(lower, token) }
            }
            if (anyKnownAbi && matchedAbiIdx < 0) {
                continue
            }
            var score = when {
                matchedAbiIdx >= 0 -> 1000 - matchedAbiIdx * 50
                lower.contains("universal") -> 500
                else -> 400
            }
            if (lower.contains("release")) score += 20
            if (lower.contains("debug")) score -= 30
            if (score > bestScore) {
                bestScore = score
                best = asset
            }
        }
        return best
    }

    fun pickChecksumAsset(assets: List<ReleaseAssetInfo>, targetAssetName: String): ReleaseAssetInfo? {
        val trusted = assets.filter { GitHubHostPolicy.isTrustedUrl(it.downloadUrl) }
        val exactNames = listOf(
            "$targetAssetName.sha256",
            "$targetAssetName.sha256sum",
        )
        for (name in exactNames) {
            trusted.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it }
        }
        val genericNames = listOf("checksums.txt", "sha256sums.txt", "sha256sums")
        for (name in genericNames) {
            trusted.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    private fun hasAbiToken(lowerName: String, token: String): Boolean {
        if (token == "x86" && lowerName.contains("x86_64")) {
            val stripped = lowerName.replace("x86_64", "")
            return Regex("""(^|[-_.])x86($|[-_.])""").containsMatchIn(stripped)
        }
        return Regex("""(^|[-_.])""" + Regex.escape(token) + """($|[-_.])""").containsMatchIn(lowerName)
    }
}
