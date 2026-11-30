// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.sync

import android.content.Context
import dev.yunluo.zheguang.core.SyncClipboardEntry
import dev.yunluo.zheguang.core.SyncClipboardState
import dev.yunluo.zheguang.core.SyncClipboardTombstone

/** 剪贴板实时同步方式，用来区分长轮询与条件轮询及流量策略。 */
enum class ClipboardLiveMode {
    NONE,
    CLOUD_LONG_POLL,
    WEBDAV_LOCAL,
    WEBDAV_REMOTE,
}

/** 从远端拉取剪贴板状态的结果。 */
data class ClipboardPullResult(
    val remote: SyncClipboardState?,
    val etag: String?,
    val notModified: Boolean,
    val targetKey: String,
)

/** 推送本机剪贴板变更到远端的结果。 */
data class ClipboardPushResult(
    val state: SyncClipboardState,
    val etag: String?,
    val targetKey: String,
)

/**
 * 给 `:app` 用的同步入口。
 *
 * 只做投递与剪贴板远端读写桥接；输入法服务与设置页共用同一个进程级同步器。
 */
object SyncLaunch {

    /** 应用回到前台。 */
    fun onAppOpened(context: Context) {
        SyncController.onAppOpened(context.applicationContext)
    }

    /** 输入法收键盘、这一轮输入结束。 */
    fun onImeClosed(context: Context) {
        SyncController.onImeClosed(context.applicationContext)
    }

    /** 剪贴板同步当前是否可用。 */
    fun isClipboardSyncEnabled(context: Context): Boolean =
        SyncController.isClipboardSyncEnabled(context)

    /** 剪贴板实时同步模式。 */
    fun clipboardLiveMode(context: Context): ClipboardLiveMode =
        SyncController.clipboardLiveMode(context)

    /** 本机的稳定同步设备号。 */
    fun syncDeviceId(context: Context): String =
        SyncController.currentDeviceId(context)

    /** 本机当前生效的设备名称（用户自定义名优先，回落到系统型号名）。 */
    fun syncDeviceName(context: Context): String =
        SyncController.currentDeviceName(context)

    /** 当前同步目标标识，用于判断 ETag 是否还对应同一个远端。 */
    fun clipboardTargetKey(context: Context): String =
        SyncController.clipboardTargetKey(context)

    /** 拉取远端剪贴板最新 1 条（带 ETag 304 跳过）。 */
    suspend fun pullClipboard(context: Context, knownEtag: String?): ClipboardPullResult? =
        SyncController.pullClipboard(context, knownEtag)

    /** 云端长轮询等待剪贴板更新（零正文空等，有更新立即返回）。 */
    suspend fun waitClipboard(
        context: Context,
        knownEtag: String?,
        timeoutSeconds: Int = 30,
    ): ClipboardPullResult? =
        SyncController.waitClipboard(context, knownEtag, timeoutSeconds)

    /** 直接上传剪贴板最新 1 条。 */
    suspend fun pushClipboard(
        context: Context,
        localEntries: List<SyncClipboardEntry>,
        localDeleted: List<SyncClipboardTombstone>,
        cachedRemote: SyncClipboardState? = null,
    ): ClipboardPushResult? =
        SyncController.pushClipboard(context, localEntries, localDeleted, cachedRemote)
}
