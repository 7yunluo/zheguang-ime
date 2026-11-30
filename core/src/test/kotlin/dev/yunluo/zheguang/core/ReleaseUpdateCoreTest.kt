// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseUpdateCoreTest {

    @Test
    fun `semver parses prefixes and compares release vs prerelease`() {
        assertTrue(SemVer.isNewer("v0.15.2", "0.15.1"))
        assertTrue(SemVer.isNewer("v0.15.2", "0.15.2-beta.10"))
        assertTrue(SemVer.isNewer("v0.15.2-beta.10", "0.15.2-beta.2"))
        assertTrue(SemVer.isNewer("android-v0.16.0-rc.1", "0.15.9"))
        assertFalse(SemVer.isNewer("v0.15.1", "0.15.1"))
        assertFalse(SemVer.isNewer("v0.15.1-beta.1", "0.15.1"))
        assertNull(SemVer.parse("not-a-version"))
    }

    @Test
    fun `github host policy enforces https and trusted github domains`() {
        assertTrue(GitHubHostPolicy.isTrustedUrl("https://api.github.com/repos/7yunluo/zheguang-ime/releases"))
        assertTrue(GitHubHostPolicy.isTrustedUrl("https://github.com/7yunluo/zheguang-ime/releases/download/v0.15.1/app.apk"))
        assertTrue(GitHubHostPolicy.isTrustedUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertFalse(GitHubHostPolicy.isTrustedUrl("http://github.com/7yunluo/zheguang-ime/releases"))
        assertFalse(GitHubHostPolicy.isTrustedUrl("https://evil-github.com/app.apk"))
    }

    @Test
    fun `checksum parser extracts digest and checksums txt entries`() {
        val hex = "a".repeat(64)
        assertEquals(hex, ReleaseChecksumParser.parseDigestField("sha256:${hex.uppercase()}"))
        assertNull(ReleaseChecksumParser.parseDigestField("md5:1234"))

        val txt = """
            ${"b".repeat(64)}  ZheGuangSetup-0.15.1.exe
            $hex *./zheguang-android-arm64-v8a-release.apk
        """.trimIndent()
        assertEquals(hex, ReleaseChecksumParser.extractSha256FromText(txt, "zheguang-android-arm64-v8a-release.apk"))
        assertEquals(hex, ReleaseChecksumParser.extractSha256FromText("$hex\n", "any.apk"))
    }

    @Test
    fun `asset matcher prefers device abi then universal and locates checksum`() {
        val assets = listOf(
            ReleaseAssetInfo("zheguang-x86_64-release.apk", "https://github.com/7yunluo/zheguang-ime/releases/download/v1/x64.apk", 10),
            ReleaseAssetInfo("zheguang-arm64-v8a-release.apk", "https://github.com/7yunluo/zheguang-ime/releases/download/v1/arm64.apk", 12),
            ReleaseAssetInfo("zheguang-universal-release.apk", "https://github.com/7yunluo/zheguang-ime/releases/download/v1/uni.apk", 15),
            ReleaseAssetInfo("checksums.txt", "https://github.com/7yunluo/zheguang-ime/releases/download/v1/checksums.txt", 1),
        )
        val pickedArm = ReleaseAssetMatcher.pickAndroidApk(assets, listOf("arm64-v8a", "armeabi-v7a"))
        assertNotNull(pickedArm)
        assertEquals("zheguang-arm64-v8a-release.apk", pickedArm.name)

        val pickedArmv7 = ReleaseAssetMatcher.pickAndroidApk(assets, listOf("armeabi-v7a"))
        assertNotNull(pickedArmv7)
        assertEquals("zheguang-universal-release.apk", pickedArmv7.name)

        val checksum = ReleaseAssetMatcher.pickChecksumAsset(assets, pickedArm.name)
        assertNotNull(checksum)
        assertEquals("checksums.txt", checksum.name)
    }
}
