// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.update

import dev.yunluo.zheguang.core.ApkDeltaPatch
import dev.yunluo.zheguang.core.GitHubHostPolicy
import dev.yunluo.zheguang.core.ReleaseAssetInfo
import dev.yunluo.zheguang.core.ReleaseAssetMatcher
import dev.yunluo.zheguang.core.ReleaseChecksumParser
import dev.yunluo.zheguang.core.SemVer
import org.json.JSONArray
import org.json.JSONObject

/** 针对某个已安装基线版本的增量补丁信息。 */
internal data class UpdatePatch(
    val format: String,
    val fromVersionCode: Int,
    val fromVersionName: String,
    val fromSha256: String,
    val name: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
)

/** 某个更新通道下的可安装版本信息。 */
internal data class UpdateRelease(
    val versionName: String,
    val versionCode: Int,
    /** 发布时写进去的更新说明。 */
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val sha256: String,
    val htmlUrl: String = "",
    val fromGitHub: Boolean = false,
    /** 清单中声明的可用增量补丁列表。 */
    val patches: List<UpdatePatch> = emptyList(),
    /** 与当前本机已装 APK 匹配上的增量补丁；为空时走全量下载。 */
    val matchedPatch: UpdatePatch? = null,
) {
    /** 本次预计需要下载的字节数：命中增量补丁时按补丁体积算，否则按全量包算。 */
    val downloadSizeBytes: Long
        get() = matchedPatch?.sizeBytes ?: sizeBytes

    val isIncremental: Boolean
        get() = matchedPatch != null

    /** 用于忽略与红点提示的稳定正整数标识。 */
    fun noticeKey(): Int =
        if (versionCode > 0) versionCode
        else (versionName.hashCode() and 0x7FFF_FFFF).coerceAtLeast(1)
}

/**
 * 解析签名更新清单（自用注入模式）。
 *
 * 清单是 `{"signed": "<正文原样>", "sig": "<签名>"}` 两段：签名对正文逐字节验，字段缺一个、
 * 签名对不上、或字段看着不对，整份都不认。
 */
internal object UpdateManifest {

    private val sha256 = Regex("""^[0-9a-f]{64}$""")

    fun parse(text: String): UpdateRelease? = runCatching {
        if (!UpdateEndpoints.usesManifestServer) return null
        val wrapper = JSONObject(text)
        val signed = wrapper.getString("signed")
        if (!UpdateSigning.verifyManifest(signed, wrapper.getString("sig"))) return null
        val root = JSONObject(signed)
        val apk = root.getJSONObject("apk")
        val url = apk.getString("url")
        if (!url.startsWith(UpdateEndpoints.manifestBase)) return null
        val size = apk.getLong("size")
        if (size <= 0) return null
        val hash = apk.optString("sha256").lowercase()
        if (!sha256.matches(hash)) return null
        val code = root.getInt("versionCode")
        if (code <= 0) return null
        val patches = parsePatches(
            array = root.optJSONArray("patches"),
            targetVersionCode = code,
            fullApkSize = size,
        )
        UpdateRelease(
            versionName = root.getString("versionName"),
            versionCode = code,
            notes = root.optString("notes"),
            apkName = apk.optString("name").ifBlank { url.substringAfterLast('/') },
            apkUrl = url,
            sizeBytes = size,
            sha256 = hash,
            patches = patches,
        )
    }.getOrNull()

    /** 解析可选的增量补丁列表；单条格式异常只跳过该条，不影响全量更新。 */
    private fun parsePatches(
        array: JSONArray?,
        targetVersionCode: Int,
        fullApkSize: Long,
    ): List<UpdatePatch> {
        if (array == null || array.length() == 0) return emptyList()
        val result = ArrayList<UpdatePatch>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val patch = runCatching {
                val format = item.optString("format").trim().lowercase()
                if (format != ApkDeltaPatch.FORMAT_ID) return@runCatching null
                val fromCode = item.optInt("fromVersionCode", 0)
                if (fromCode <= 0 || fromCode >= targetVersionCode) return@runCatching null
                val fromSha = item.optString("fromSha256").trim().lowercase()
                if (!sha256.matches(fromSha)) return@runCatching null
                val patchUrl = item.optString("url").trim()
                if (!patchUrl.startsWith(UpdateEndpoints.manifestBase)) return@runCatching null
                val patchSize = item.optLong("size", 0L)
                if (patchSize <= 0L || patchSize >= fullApkSize) return@runCatching null
                val patchSha = item.optString("sha256").trim().lowercase()
                if (!sha256.matches(patchSha)) return@runCatching null
                val patchName = item.optString("name").trim().ifBlank { patchUrl.substringAfterLast('/') }
                val fromVersionName = item.optString("fromVersionName").trim()
                UpdatePatch(
                    format = format,
                    fromVersionCode = fromCode,
                    fromVersionName = fromVersionName,
                    fromSha256 = fromSha,
                    name = patchName,
                    url = patchUrl,
                    sizeBytes = patchSize,
                    sha256 = patchSha,
                )
            }.getOrNull()
            if (patch != null) result += patch
        }
        return result
    }
}

/** 解析 GitHub Releases API 返回的列表并按通道与设备架构选出最新安装包。 */
internal object GitHubReleaseParser {

    fun parse(
        jsonArrayText: String,
        channel: UpdateChannel,
        supportedAbis: List<String>,
        fetchChecksumText: ((String) -> String?)? = null,
    ): UpdateRelease? = runCatching {
        val array = JSONArray(jsonArrayText)
        var bestVersion: SemVer? = null
        var bestRelease: UpdateRelease? = null
        var bestAssets: List<ReleaseAssetInfo> = emptyList()
        var bestPickedAsset: ReleaseAssetInfo? = null

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue
            val prerelease = obj.optBoolean("prerelease", false)
            if (channel == UpdateChannel.STABLE && prerelease) continue

            val tagName = obj.optString("tag_name").trim()
            val semVer = SemVer.parse(tagName) ?: continue

            val assetsJson = obj.optJSONArray("assets") ?: continue
            val assets = ArrayList<ReleaseAssetInfo>(assetsJson.length())
            for (j in 0 until assetsJson.length()) {
                val a = assetsJson.optJSONObject(j) ?: continue
                val name = a.optString("name").trim()
                val downloadUrl = a.optString("browser_download_url").trim()
                val size = a.optLong("size", 0L)
                val digest = a.optString("digest").trim().ifEmpty { null }
                if (name.isNotEmpty() && downloadUrl.isNotEmpty()) {
                    assets += ReleaseAssetInfo(name, downloadUrl, size, digest)
                }
            }
            val apkAsset = ReleaseAssetMatcher.pickAndroidApk(assets, supportedAbis) ?: continue
            if (apkAsset.sizeBytes <= 0 || !GitHubHostPolicy.isTrustedUrl(apkAsset.downloadUrl)) continue

            if (bestVersion == null || semVer > bestVersion) {
                bestVersion = semVer
                bestAssets = assets
                bestPickedAsset = apkAsset
                val htmlUrl = obj.optString("html_url").trim().let {
                    if (GitHubHostPolicy.isTrustedUrl(it)) it else UpdateEndpoints.GITHUB_RELEASES_WEB
                }
                val displayVersion = tagName.removePrefix("android-").removePrefix("v").removePrefix("V")
                bestRelease = UpdateRelease(
                    versionName = displayVersion,
                    versionCode = 0,
                    notes = obj.optString("body"),
                    apkName = apkAsset.name,
                    apkUrl = apkAsset.downloadUrl,
                    sizeBytes = apkAsset.sizeBytes,
                    sha256 = ReleaseChecksumParser.parseDigestField(apkAsset.digest).orEmpty(),
                    htmlUrl = htmlUrl,
                    fromGitHub = true,
                )
            }
        }

        val selected = bestRelease ?: return null
        if (selected.sha256.isNotEmpty() || fetchChecksumText == null) return selected
        val picked = bestPickedAsset ?: return selected
        val checksumAsset = ReleaseAssetMatcher.pickChecksumAsset(bestAssets, picked.name) ?: return selected
        val text = runCatching { fetchChecksumText(checksumAsset.downloadUrl) }.getOrNull() ?: return selected
        val parsedSha = ReleaseChecksumParser.extractSha256FromText(text, picked.name).orEmpty()
        selected.copy(sha256 = parsedSha)
    }.getOrNull()
}
