// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.update

import dev.yunluo.zheguang.core.EditionConfig

/**
 * 更新通道：开源版读取 GitHub Releases（正式版 / 预览版），自用版可读取编译期注入的清单服务器（正式版 / 构建版）。
 */
internal enum class UpdateChannel(val id: String) {
    STABLE("stable"),
    BUILD("build"),
    ;

    val label: String
        get() = when (this) {
            STABLE -> "正式版"
            BUILD -> if (UpdateEndpoints.usesManifestServer) "构建版" else "预览版"
        }

    val summary: String
        get() = when (this) {
            STABLE -> "发布新版本号时才更新"
            BUILD -> if (UpdateEndpoints.usesManifestServer) {
                "每次构建都更新，尝鲜用"
            } else {
                "包含预发布版本（Beta / RC），尝鲜用"
            }
        }

    companion object {
        fun of(id: String?): UpdateChannel = entries.firstOrNull { it.id == id } ?: STABLE
    }
}

/** 更新源配置：开源版默认对接 GitHub Releases，自用版由编译期注入清单服务地址。 */
internal object UpdateEndpoints {
    val manifestBase: String
        get() = EditionConfig.UPDATE_MANIFEST_BASE_URL

    val usesManifestServer: Boolean
        get() = manifestBase.isNotBlank()

    val GITHUB_RELEASES_API: String
        get() = "https://api.github.com/repos/${EditionConfig.GITHUB_REPO}/releases?per_page=10"

    val GITHUB_RELEASES_WEB: String
        get() = "https://github.com/${EditionConfig.GITHUB_REPO}/releases"

    fun manifest(channel: UpdateChannel): String = "$manifestBase${channel.id}.json"
}
