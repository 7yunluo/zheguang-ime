// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import dev.yunluo.zheguang.core.TranslateDirection
import dev.yunluo.zheguang.core.TranslateEngineMode
import dev.yunluo.zheguang.core.TranslateHelper
import dev.yunluo.zheguang.core.TranslateLanguage
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.translate.OfflineAvailability
import dev.yunluo.zheguang.translate.OfflineTranslation
import dev.yunluo.zheguang.translate.TranslateEngine
import dev.yunluo.zheguang.translate.TranslateListener
import dev.yunluo.zheguang.translate.TranslateModelCatalog
import dev.yunluo.zheguang.translate.TranslateModelDownloadManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 即时翻译栏控制器（对标 CyIME LiveToolBar）：
 * 栏内打字停手 [PAUSE_MS] 后调 [TranslateEngine] 翻译，生成中/完成后通过 `setComposingText`
 * 写入宿主应用输入框；再改字则整段替换，回车定稿并清空栏，点回应用输入框时自动交还焦点。
 */
internal class LiveTranslateController(private val service: ZheGuangImeService) {

    interface Host {
        val isBarOpen: Boolean
        val isBarFocused: Boolean
        fun hostInputConnection(): InputConnection?
        fun barText(): String
        fun setBarText(text: String)
        fun clearBarText() = setBarText("")
        fun onUiStateChanged()
        fun onErrorToast(message: String)
        fun onOpenTranslateSettings()
    }

    var host: Host? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pauseJob: Job? = null
    private var downloadObserverJob: Job? = null
    private var seq = 0
    private var activeRequestId = -1
    private var source = ""
    private var written = ""
    private var doneFor: String? = null
    private var inFlightText: String? = null
    private var pendingFinishWhenDone = false
    private var loading = false
    private var pendingHostReplace = false
    private var errorNotice: String? = null
    private var lastWriteAt = 0L
    private var lastPartialWriteAt = 0L

    val isLoading: Boolean get() = loading
    val currentNotice: String? get() = errorNotice

    fun reset() {
        cancelPending()
        source = ""
        written = ""
        doneFor = null
        inFlightText = null
        pendingFinishWhenDone = false
        loading = false
        pendingHostReplace = false
        errorNotice = null
        lastWriteAt = SystemClock.uptimeMillis()
    }

    fun onTextChanged(text: String) {
        val h = host ?: return
        if (!h.isBarOpen || text == source) return
        source = text
        cancelPending()
        doneFor = null
        errorNotice = null
        if (text.isBlank()) {
            pendingHostReplace = false
            writeToHost("")
            setLoading(false)
            return
        }
        setLoading(false)
        val mine = seq
        pauseJob = service.serviceJobScope.launch {
            delay(PAUSE_MS)
            if (mine == seq) {
                runTranslation(text, mine, finishWhenDone = false)
            }
        }
    }

    /** 读取宿主当前输入框里的全部文本（含光标前后与当前选区）。 */
    fun readHostAllText(ic: InputConnection): String {
        val fromCursor = buildString {
            append(runCatching { ic.getTextBeforeCursor(HOST_TEXT_LIMIT, 0) }.getOrNull()?.toString().orEmpty())
            append(runCatching { ic.getSelectedText(0) }.getOrNull()?.toString().orEmpty())
            append(runCatching { ic.getTextAfterCursor(HOST_TEXT_LIMIT, 0) }.getOrNull()?.toString().orEmpty())
        }
        val fromExtracted = runCatching { ic.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
            ?.takeIf { it.startOffset == 0 && it.text != null }
            ?.text?.toString().orEmpty()
        return if (fromExtracted.length > fromCursor.length) fromExtracted else fromCursor
    }

    fun canStartTranslation(toastWhenOfflineMissing: Boolean = false): Boolean {
        val h = host ?: return false
        val config = ZgSettings.translateSessionConfig(service)
        if (config.mode == TranslateEngineMode.ONLINE && !config.toOnlineConfig().isConfigured()) {
            val msg = "请先在翻译设置配置在线接口"
            errorNotice = msg
            setLoading(false)
            h.onErrorToast(msg)
            h.onOpenTranslateSettings()
            return false
        }
        if (config.mode == TranslateEngineMode.OFFLINE && isOfflineModelMissing()) {
            val msg = "请先点左侧「下载」获取离线翻译模型"
            errorNotice = msg
            setLoading(false)
            if (toastWhenOfflineMissing) h.onErrorToast(msg)
            h.onUiStateChanged()
            return false
        }
        return true
    }

    /** 一键翻译宿主输入框中的所有文本：译文首段返回后再整段替换原内容，失败不丢字。 */
    fun translateHostAll(hostText: String) {
        val h = host ?: return
        if (!h.isBarOpen || hostText.isBlank()) return
        if (!canStartTranslation(toastWhenOfflineMissing = true)) return
        cancelPending()
        doneFor = null
        errorNotice = null
        pendingHostReplace = true
        source = hostText
        h.setBarText(hostText)
        runTranslation(hostText, seq, finishWhenDone = false)
    }

    fun retranslate() {
        val h = host ?: return
        if (!h.isBarOpen || !h.isBarFocused) return
        cancelPending()
        doneFor = null
        errorNotice = null
        val text = h.barText()
        source = text
        if (text.isNotBlank()) {
            runTranslation(text, seq, finishWhenDone = false)
        } else {
            setLoading(false)
        }
    }

    /** 回车：当前句译完则定稿并清空栏，正在译这句则等它译完立刻定稿，否则立即触发翻译并在完成后定稿。 */
    fun finish() {
        val h = host ?: return
        if (!h.isBarOpen) return
        val text = h.barText()
        source = text
        if (text.isBlank()) return
        if (doneFor == text && !loading) {
            settle()
            return
        }
        if (loading && activeRequestId >= 0 && inFlightText == text) {
            pendingFinishWhenDone = true
            return
        }
        cancelPending()
        runTranslation(text, seq, finishWhenDone = true)
    }

    /** 用户点回宿主应用输入框：已译完的定稿清空栏，未译完的撤回半截译文并保留原文。 */
    fun leave() {
        val h = host ?: return
        if (!h.isBarOpen) return
        val text = h.barText()
        val done = text.isNotBlank() && doneFor == text && !loading
        cancelPending()
        setLoading(false)
        pendingHostReplace = false
        if (written.isNotEmpty()) {
            val ic = h.hostInputConnection()
            if (done) ic?.finishComposingText() else ic?.setComposingText("", 1)
        }
        written = ""
        doneFor = null
        source = ""
        if (done) h.clearBarText()
    }

    /** 用户点回翻译栏：若栏内有字则重新/继续翻译到当前光标位置。 */
    fun enter() {
        val h = host ?: return
        if (!h.isBarOpen) return
        lastWriteAt = SystemClock.uptimeMillis()
        val text = h.barText()
        if (text.isNotBlank()) {
            source = ""
            onTextChanged(text)
        }
    }

    /** 清空翻译栏内容并撤回已写入宿主输入框的半截/当前译文。 */
    fun clear() {
        val h = host ?: return
        if (!h.isBarOpen) return
        cancelPending()
        doneFor = null
        pendingHostReplace = false
        errorNotice = null
        source = ""
        writeToHost("")
        h.clearBarText()
        setLoading(false)
    }

    /** 关闭翻译栏：默认定稿已写入的译文；换框时不再去碰新输入框的连接。 */
    fun close(commitWritten: Boolean = true, touchHost: Boolean = true) {
        downloadObserverJob?.cancel()
        downloadObserverJob = null
        cancelPending()
        if (touchHost && written.isNotEmpty()) {
            val ic = host?.hostInputConnection()
            if (commitWritten) ic?.finishComposingText() else ic?.setComposingText("", 1)
        }
        written = ""
        source = ""
        doneFor = null
        inFlightText = null
        pendingFinishWhenDone = false
        loading = false
        pendingHostReplace = false
        errorNotice = null
    }

    fun userMovedHostCaret(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ): Boolean {
        val h = host ?: return false
        if (!h.isBarOpen || !h.isBarFocused) return false
        return liveCaretMovedByUser(
            oldSelStart = oldSelStart,
            oldSelEnd = oldSelEnd,
            newSelStart = newSelStart,
            newSelEnd = newSelEnd,
            candidatesStart = candidatesStart,
            candidatesEnd = candidatesEnd,
            wroteComposing = written.isNotEmpty(),
            sinceLastWriteMs = SystemClock.uptimeMillis() - lastWriteAt,
        )
    }

    fun isOfflineModelMissing(): Boolean {
        val config = ZgSettings.translateSessionConfig(service)
        if (config.mode != TranslateEngineMode.OFFLINE) return false
        val required = TranslateHelper.requiredOfflineDirections(config.source, config.target, config.nativeLanguage)
        if (required.isEmpty()) return false
        return required.any { dir ->
            val avail = OfflineTranslation.availability(service, dir)
            avail == OfflineAvailability.MISSING
        }
    }

    fun downloadMissingOfflineModels() {
        val config = ZgSettings.translateSessionConfig(service)
        val required = TranslateHelper.requiredOfflineDirections(config.source, config.target, config.nativeLanguage)
        val specs = TranslateModelCatalog.specsFor(required)
        if (specs.isEmpty()) return
        errorNotice = null
        val started = TranslateModelDownloadManager.startDownloadBatch(service, specs) {
            mainHandler.post {
                if (host?.isBarOpen == true) {
                    errorNotice = null
                    retranslate()
                }
            }
        }
        if (started || TranslateModelDownloadManager.state.value.downloadingId != null) {
            observeDownloadState()
        }
    }

    private fun observeDownloadState() {
        if (downloadObserverJob?.isActive == true) return
        downloadObserverJob = service.serviceJobScope.launch {
            var lastMsgSeq = TranslateModelDownloadManager.state.value.messageSeq
            TranslateModelDownloadManager.state.collect { dl ->
                val msg = if (dl.messageSeq != lastMsgSeq) {
                    lastMsgSeq = dl.messageSeq
                    dl.message
                } else {
                    null
                }
                val seq = dl.messageSeq
                val done = dl.downloadingId == null
                mainHandler.post {
                    if (!msg.isNullOrBlank()) {
                        errorNotice = if (msg.startsWith("下载失败")) msg else null
                        host?.onErrorToast(msg)
                        TranslateModelDownloadManager.clearMessage(seq)
                    }
                    if (host?.isBarOpen == true) host?.onUiStateChanged()
                }
                if (done && msg != null) {
                    downloadObserverJob?.cancel()
                }
            }
        }
    }

    fun buildHint(): String {
        errorNotice?.let { if (it.isNotBlank()) return it }
        val config = ZgSettings.translateSessionConfig(service)
        val dl = TranslateModelDownloadManager.state.value
        if (dl.downloadingId != null && dl.downloadingId!!.startsWith("translate-")) {
            val pct = (dl.progress * 100).toInt().coerceIn(0, 100)
            return "离线模型下载中 $pct%…"
        }
        if (config.mode == TranslateEngineMode.OFFLINE) {
            if (!TranslateHelper.isOfflinePairSupported(config.source, config.target, config.nativeLanguage)) {
                return "源语言与目标语言相同"
            }
            val required = TranslateHelper.requiredOfflineDirections(config.source, config.target, config.nativeLanguage)
            val avail = required.map { OfflineTranslation.availability(service, it) }
            if (avail.any { it == OfflineAvailability.UNSUPPORTED_CPU }) {
                return "当前架构不支持离线模型，请点左「离线」切到在线"
            }
            val missingSpecs = TranslateModelCatalog.specsFor(required)
                .filterNot { TranslateModelCatalog.isInstalled(service, it) }
            if (missingSpecs.isNotEmpty()) {
                val mb = TranslateModelCatalog.formatSizeMb(missingSpecs.sumOf { it.totalBytes })
                return "需下载 ${missingSpecs.size} 个离线包（$mb）：点左侧「下载」"
            }
        } else if (!config.toOnlineConfig().isConfigured()) {
            return "请先在翻译设置填写 API 密钥"
        }
        val modeTag = if (config.mode == TranslateEngineMode.OFFLINE) "离线" else "在线"
        return if (config.source == TranslateLanguage.AUTO) {
            val other = TranslateHelper.otherLanguage(config.target, config.nativeLanguage)
            "打字，停一下${config.nativeLanguage.label}与${other.label}互译（$modeTag）"
        } else {
            "打字，停一下译成${config.target.label}（$modeTag）"
        }
    }

    private fun runTranslation(text: String, mine: Int, finishWhenDone: Boolean) {
        if (!canStartTranslation()) return
        val config = ZgSettings.translateSessionConfig(service)

        inFlightText = text
        pendingFinishWhenDone = finishWhenDone
        setLoading(true)
        lastPartialWriteAt = 0L
        activeRequestId = TranslateEngine.translate(
            context = service,
            text = text,
            config = config,
            listener = object : TranslateListener {
                override fun onPartial(text: String) {
                    mainHandler.post {
                        if (mine != seq || host?.isBarOpen != true || host?.isBarFocused != true) return@post
                        if (pendingHostReplace && text.isEmpty()) return@post
                        val now = SystemClock.uptimeMillis()
                        if (now - lastPartialWriteAt < PARTIAL_THROTTLE_MS) return@post
                        lastPartialWriteAt = now
                        writeResultToHost(text)
                    }
                }

                override fun onDone(text: String, usedOffline: Boolean) {
                    mainHandler.post {
                        if (mine != seq || host?.isBarOpen != true || host?.isBarFocused != true) return@post
                        val shouldFinish = finishWhenDone || pendingFinishWhenDone
                        activeRequestId = -1
                        inFlightText = null
                        pendingFinishWhenDone = false
                        errorNotice = null
                        setLoading(false)
                        if (text.isNotEmpty() || !pendingHostReplace) {
                            writeResultToHost(text)
                        } else {
                            pendingHostReplace = false
                        }
                        if (text.isNotEmpty()) {
                            doneFor = this@LiveTranslateController.source
                            if (shouldFinish) settle()
                        }
                    }
                }

                override fun onError(message: String) {
                    mainHandler.post {
                        if (mine != seq || host?.isBarOpen != true || host?.isBarFocused != true) return@post
                        activeRequestId = -1
                        inFlightText = null
                        pendingFinishWhenDone = false
                        errorNotice = message
                        setLoading(false)
                        if (pendingHostReplace) {
                            pendingHostReplace = false
                        } else {
                            writeToHost("")
                        }
                        host?.onErrorToast(message)
                    }
                }
            },
        )
    }

    private fun settle() {
        val h = host ?: return
        if (written.isNotEmpty()) host?.hostInputConnection()?.finishComposingText()
        written = ""
        doneFor = null
        source = ""
        pendingHostReplace = false
        h.clearBarText()
        h.onUiStateChanged()
    }

    private fun writeResultToHost(text: String) {
        if (pendingHostReplace) {
            pendingHostReplace = false
            replaceHostAllWithComposing(text)
        } else {
            writeToHost(text)
        }
    }

    /** 删掉宿主输入框原有的全部文本，并把译文以组字形式写回。 */
    private fun replaceHostAllWithComposing(text: String) {
        val ic = host?.hostInputConnection() ?: return
        lastWriteAt = SystemClock.uptimeMillis()
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            if (!ic.getSelectedText(0).isNullOrEmpty()) {
                ic.commitText("", 1)
            }
            val beforeLen = runCatching { ic.getTextBeforeCursor(HOST_TEXT_LIMIT, 0)?.length }.getOrNull() ?: 0
            val afterLen = runCatching { ic.getTextAfterCursor(HOST_TEXT_LIMIT, 0)?.length }.getOrNull() ?: 0
            if (beforeLen > 0 || afterLen > 0) {
                ic.deleteSurroundingText(beforeLen, afterLen)
            }
            val stillHasText = !runCatching { ic.getTextBeforeCursor(1, 0) }.getOrNull().isNullOrEmpty() ||
                !runCatching { ic.getTextAfterCursor(1, 0) }.getOrNull().isNullOrEmpty()
            if (stillHasText) {
                val extracted = runCatching { ic.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
                val totalLen = extracted?.text?.length ?: (beforeLen + afterLen)
                if ((totalLen > 0 && runCatching { ic.setSelection(0, totalLen) }.getOrDefault(false)) ||
                    runCatching { ic.performContextMenuAction(android.R.id.selectAll) }.getOrDefault(false)
                ) {
                    ic.commitText("", 1)
                }
            }
            lastWriteAt = SystemClock.uptimeMillis()
            ic.setComposingText(text, 1)
            written = text
        } finally {
            ic.endBatchEdit()
            lastWriteAt = SystemClock.uptimeMillis()
        }
    }

    /**
     * 只用 `setComposingText` 换字，不按记下的位置去删（对齐 CyIME LiveToolBar）：
     * 用户挪了光标、或应用自己把这段定下了，宁可多出一段，也不删错别的字。
     */
    private fun writeToHost(text: String) {
        if (text == written) return
        val ic = host?.hostInputConnection() ?: return
        lastWriteAt = SystemClock.uptimeMillis()
        ic.setComposingText(text, 1)
        written = text
    }

    private fun setLoading(value: Boolean) {
        loading = value
        host?.onUiStateChanged()
    }

    private fun cancelPending() {
        pauseJob?.cancel()
        pauseJob = null
        inFlightText = null
        pendingFinishWhenDone = false
        if (activeRequestId >= 0) {
            TranslateEngine.cancel(activeRequestId)
            activeRequestId = -1
        }
        seq++
    }

    companion object {
        const val OWN_WRITE_MS = 500L
        const val PAUSE_MS = 600L
        private const val PARTIAL_THROTTLE_MS = 150L
        private const val HOST_TEXT_LIMIT = 8000

        fun liveCaretMovedByUser(
            oldSelStart: Int,
            oldSelEnd: Int,
            newSelStart: Int,
            newSelEnd: Int,
            candidatesStart: Int,
            candidatesEnd: Int,
            wroteComposing: Boolean,
            sinceLastWriteMs: Long,
        ): Boolean {
            if (oldSelStart == newSelStart && oldSelEnd == newSelEnd) return false
            if (sinceLastWriteMs in 0 until OWN_WRITE_MS) return false
            if (wroteComposing && candidatesStart >= 0 && newSelStart == newSelEnd && newSelEnd == candidatesEnd) return false
            return true
        }
    }
}
