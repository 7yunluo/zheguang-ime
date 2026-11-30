// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.sync

import dev.yunluo.zheguang.core.EditionConfig

/** 云端同步的默认入口与标识。开源版默认无固定服务器，需用户填写自建服务地址。 */
object SyncEndpoints {

    /** 预置云端同步服务根地址（开源版为空串）。 */
    val CLOUD_BASE: String
        get() = EditionConfig.CLOUD_SYNC_URL

    /** 云端服务显示名称。 */
    val CLOUD_BRAND: String
        get() = EditionConfig.CLOUD_SYNC_BRAND.ifBlank { "自建云同步" }

    /** 是否使用编译期预置的固定云端地址。 */
    val HAS_FIXED_CLOUD: Boolean
        get() = CLOUD_BASE.isNotBlank()

    /** 云端同步的自动备份 id。 */
    const val AUTO_BACKUP_ID = "auto"

    /** 本地备份的自动同步文件名。 */
    const val AUTO_FILE = "auto.zgsync"

    /** WebDAV 上的手动备份索引。 */
    const val WEBDAV_INDEX = "backups.tsv"
}
