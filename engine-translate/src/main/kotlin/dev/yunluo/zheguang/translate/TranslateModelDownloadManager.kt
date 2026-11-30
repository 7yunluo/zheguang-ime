// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.translate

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

/** 进程级离线翻译模型后台下载管理器。 */
object TranslateModelDownloadManager {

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
        spec: TranslateModelSpec,
        onCompleted: ((TranslateModelSpec) -> Unit)? = null,
    ): Boolean = startDownloadBatch(context, listOf(spec), onAllCompleted = {
        onCompleted?.invoke(spec)
    })

    /** 按顺序下载多个方向模型（例如互译时同时补齐中译英与英译中）。 */
    fun startDownloadBatch(
        context: Context,
        specs: List<TranslateModelSpec>,
        onAllCompleted: (() -> Unit)? = null,
    ): Boolean {
        val pending = specs.filterNot { TranslateModelCatalog.isInstalled(context, it) }
        if (pending.isEmpty()) {
            onAllCompleted?.invoke()
            return false
        }
        if (_state.value.downloadingId != null) return false

        val app = context.applicationContext
        val flag = AtomicBoolean(false)
        cancelFlag = flag
        val first = pending.first()
        _state.update {
            it.copy(
                downloadingId = first.id,
                progress = 0f,
                statusText = "正在连接…",
            )
        }

        scope.launch {
            var lastSuccess: TranslateModelSpec? = null
            var failure: Throwable? = null
            for (spec in pending) {
                if (flag.get()) {
                    failure = IllegalStateException("已取消下载")
                    break
                }
                _state.update { it.copy(downloadingId = spec.id, progress = 0f, statusText = "准备下载 ${spec.name}…") }
                val res = TranslateModelDownloader.download(app, spec, flag) { p ->
                    val pct = (p.fraction * 100).toInt()
                    val mbDone = p.downloadedBytes / (1024f * 1024f)
                    val mbTotal = p.totalBytes / (1024f * 1024f)
                    val status = when (p.phase) {
                        TranslateModelDownloader.Phase.DOWNLOADING -> if (p.totalBytes > 0L) {
                            String.format(Locale.US, "下载中 %d%%（%.1f / %.1f MB）", pct, mbDone, mbTotal)
                        } else {
                            String.format(Locale.US, "下载中 %.1f MB", mbDone)
                        }
                        TranslateModelDownloader.Phase.VERIFYING -> "正在校验完整性…"
                    }
                    _state.update { cur ->
                        if (cur.downloadingId == spec.id) cur.copy(progress = p.fraction, statusText = status) else cur
                    }
                }
                if (res.isFailure) {
                    failure = res.exceptionOrNull()
                    break
                }
                lastSuccess = spec
            }
            cancelFlag = null
            val msg = if (failure == null) {
                onAllCompleted?.invoke()
                if (pending.size > 1) "离线翻译模型下载完成" else "${lastSuccess?.name ?: "模型"} 下载完成"
            } else {
                if (flag.get()) "已暂停下载（支持断点续传）"
                else "下载失败：${failure.message ?: "请检查网络"}"
            }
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

    fun notifyModelDeleted() {
        _state.update { it.copy(revision = it.revision + 1) }
    }

    fun clearMessage(seq: Long) {
        _state.update { cur ->
            if (cur.messageSeq == seq) cur.copy(message = null) else cur
        }
    }
}
