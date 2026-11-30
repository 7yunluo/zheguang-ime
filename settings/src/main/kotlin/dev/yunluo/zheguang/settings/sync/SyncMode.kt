// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.sync

import dev.yunluo.zheguang.settings.ZgSettingsKeys

/** 词库同步方式。 */
enum class SyncMode(val id: String, val label: String) {
    OFF(ZgSettingsKeys.SYNC_MODE_OFF, "不同步"),
    WEBDAV(ZgSettingsKeys.SYNC_MODE_WEBDAV, "WebDAV"),
    CLOUD(ZgSettingsKeys.SYNC_MODE_CLOUD, "云端"),
    ;

    companion object {
        fun of(id: String?): SyncMode = entries.firstOrNull { it.id == id } ?: OFF
    }
}
