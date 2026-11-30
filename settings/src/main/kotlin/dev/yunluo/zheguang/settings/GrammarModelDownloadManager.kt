// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 进程级语法模型后台下载管理器。
 *
 * 独立于设置页 Composable 与 Activity 生命周期，返回上一页或切换应用时保持下载不中断，
 * 再次进入语言模型设置页自动恢复显示当前进度。
 */
internal object GrammarModelDownloadManager {

    data class State(
        val downloadingId: String? = null,
        val progress: Float = 0f,
        val statusText: String = "",
        val revision: Int = 0,
        val message: String? = null,
        val messageSeq: Long = 0L,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var cancelFlag: AtomicBoolean? = null

    fun startDownload(
        context: Context,
        spec: GrammarModelSpec,
        onCompleted: ((GrammarModelSpec) -> Unit)? = null,
    ): Boolean {
        if (_state.value.downloadingId != null) return false

        val app = context.applicationContext
        val flag = AtomicBoolean(false)
        cancelFlag = flag
        _state.update {
            it.copy(
                downloadingId = spec.id.code,
                progress = 0f,
                statusText = "正在连接…",
            )
        }

        scope.launch {
            val res = GrammarModelDownloader.download(app, spec, flag) { p ->
                val pct = (p.fraction * 100).toInt()
                val mbDone = p.downloadedBytes / (1024f * 1024f)
                val mbTotal = p.totalBytes / (1024f * 1024f)
                val status = when (p.phase) {
                    GrammarModelDownloader.Phase.DOWNLOADING -> if (p.totalBytes > 0L) {
                        String.format(
                            Locale.US,
                            "下载中 %d%%（%.1f / %.1f MB，点此暂停）",
                            pct,
                            mbDone,
                            mbTotal,
                        )
                    } else {
                        String.format(Locale.US, "下载中 %.1f MB（点此暂停）", mbDone)
                    }
                    GrammarModelDownloader.Phase.VERIFYING -> "正在校验模型结构…"
                }
                _state.update { cur ->
                    if (cur.downloadingId == spec.id.code) {
                        cur.copy(progress = p.fraction, statusText = status)
                    } else {
                        cur
                    }
                }
            }
            cancelFlag = null
            res.onSuccess {
                onCompleted?.invoke(spec)
            }
            val msg = res.fold(
                onSuccess = { "${spec.name} 下载完成，已自动启用" },
                onFailure = { err ->
                    if (flag.get()) "已暂停下载（保留进度，可断点续传）"
                    else "下载失败：${err.message ?: "请检查网络"}"
                },
            )
            _state.update { cur ->
                cur.copy(
                    downloadingId = null,
                    progress = 0f,
                    statusText = "",
                    revision = cur.revision + 1,
                    message = msg,
                    messageSeq = cur.messageSeq + 1L,
                )
            }
        }
        return true
    }

    fun cancel() {
        cancelFlag?.set(true)
    }

    fun notifyModelChanged() {
        _state.update { it.copy(revision = it.revision + 1) }
    }

    fun clearMessage(seq: Long) {
        _state.update { cur ->
            if (cur.messageSeq == seq) cur.copy(message = null) else cur
        }
    }
}
