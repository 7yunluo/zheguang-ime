package dev.yunluo.zheguang.speech

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import dev.yunluo.zheguang.core.SpeechPunctuationMode
import dev.yunluo.zheguang.core.SpeechTextClean
import dev.yunluo.zheguang.core.WavEncoder
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/** 主进程侧的离线语音识别控制器：负责麦克风采集、预启动缓冲、音频焦点与 :asr 进程通信。 */
object SpeechEngineClient {

    enum class State {
        IDLE,
        PREPARING,
        LISTENING,
        FINISHING,
    }

    interface Listener {
        fun onStateChanged(state: State) {}
        fun onAmplitude(level: Float) {}
        fun onPartial(text: String) {}
        fun onFinal(text: String) {}
        fun onError(message: String) {}
        fun onModelMissing() {}
    }

    private const val SAMPLE_RATE = 16_000
    private const val CHUNK_SAMPLES = 1_600 // 100ms
    private const val PRE_START_MAX_CHUNKS = 60 // 6s 环形缓冲，覆盖冷启动加载窗口
    private const val CONNECT_TIMEOUT_MS = 2_500L
    private const val FINISH_TIMEOUT_MS = 15_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectLock = Any()
    private val sessionSeq = AtomicLong(0L)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var remote: ISpeechService? = null

    @Volatile
    private var connection: ServiceConnection? = null

    @Volatile
    private var connectLatch: CountDownLatch? = null

    @Volatile
    private var activeSessionId = -1L

    @Volatile
    private var activeListener: Listener? = null

    @Volatile
    private var currentState = State.IDLE

    @Volatile
    private var lastPartialText = ""

    @Volatile
    private var captureThread: CaptureThread? = null

    @Volatile
    private var preStartThread: CaptureThread? = null

    @Volatile
    private var lastWarmupKey = ""

    @Volatile
    private var activeOnlineConfig: OnlineAsrConfig? = null

    @Volatile
    private var activeOnlineLanguageHint = "auto"

    @Volatile
    private var activePunctuationMode: SpeechPunctuationMode = SpeechPunctuationMode.DEFAULT

    @Volatile
    private var activeTextCorrector: ((String) -> String)? = null

    @Volatile
    private var activeFinalTextCorrector: ((String) -> String)? = null

    @Volatile
    private var activeFinalTextPolisher: ((String, AtomicBoolean, ((HttpURLConnection) -> Unit)?) -> String)? = null

    @Volatile
    private var activeSkipPostPunctuation: Boolean = false

    @Volatile
    private var activeFinishTimeoutMs: Long = FINISH_TIMEOUT_MS

    @Volatile
    private var activePolishCancelFlag: AtomicBoolean? = null

    @Volatile
    private var activePolishConnection: HttpURLConnection? = null

    @Volatile
    private var onlineBuffer: ByteArrayOutputStream? = null

    @Volatile
    private var onlineCancelFlag: AtomicBoolean? = null

    @Volatile
    private var onlineConnection: HttpURLConnection? = null

    private var audioFocusRequest: AudioFocusRequest? = null

    private val finishTimeoutRunnable = Runnable {
        val sid = activeSessionId
        if (sid != -1L && currentState == State.FINISHING) {
            activePolishCancelFlag?.set(true)
            runCatching { activePolishConnection?.disconnect() }
            val fallback = formatOutputText(lastPartialText, activeTextCorrector, activePunctuationMode)
            val listener = activeListener
            clearSession()
            listener?.onFinal(fallback)
        }
    }

    private fun formatOutputText(
        raw: String,
        corrector: ((String) -> String)?,
        punctuationMode: SpeechPunctuationMode,
    ): String {
        if (raw.isEmpty()) return ""
        val corrected = corrector?.invoke(raw) ?: raw
        return SpeechTextClean.applyVoicePunctuation(corrected, punctuationMode)
    }

    private fun formatFinalText(
        raw: String,
        corrector: ((String) -> String)?,
        polisher: ((String, AtomicBoolean, ((HttpURLConnection) -> Unit)?) -> String)?,
        punctuationMode: SpeechPunctuationMode,
        skipPostPunctuation: Boolean,
        cancelFlag: AtomicBoolean,
        onConnectionOpened: ((HttpURLConnection) -> Unit)?,
    ): String {
        if (raw.isEmpty()) return ""
        val corrected = corrector?.invoke(raw) ?: raw
        if (corrected.isEmpty() || cancelFlag.get()) return ""
        val polished = if (polisher != null) {
            polisher.invoke(corrected, cancelFlag, onConnectionOpened)
        } else {
            corrected
        }
        if (cancelFlag.get()) return ""
        return if (skipPostPunctuation) {
            polished
        } else {
            SpeechTextClean.applyVoicePunctuation(polished, punctuationMode)
        }
    }

    fun isActive(): Boolean = currentState != State.IDLE

    /** 仅预拉起 `:asr` 推理进程但不加载大模型（几乎不占额外内存，消除首次冷启动拉进程延迟）。 */
    fun prebind(context: Context) {
        if (remote?.asBinder()?.isBinderAlive == true) return
        val app = context.applicationContext
        appContext = app
        Thread {
            connect(app, CONNECT_TIMEOUT_MS)
        }.apply {
            name = "zg-asr-prebind"
            isDaemon = true
            start()
        }
    }

    /** 预热 :asr 进程并加载所选模型（例如切入语音键盘或长按空格触发语音时）。 */
    fun warmup(
        context: Context,
        preferredMode: SpeechEngineMode,
        hotwordsPath: String = "",
        denoiseEnabled: Boolean = true,
        punctuationMode: SpeechPunctuationMode = SpeechPunctuationMode.DEFAULT,
    ) {
        if (preferredMode == SpeechEngineMode.ONLINE_API) return
        val app = context.applicationContext
        appContext = app
        val mode = SpeechModelCatalog.resolveRunnableMode(app, preferredMode) ?: return
        val root = SpeechModelCatalog.rootDir(app).absolutePath
        val stamp = if (hotwordsPath.isBlank()) {
            ""
        } else {
            val f = java.io.File(hotwordsPath)
            if (f.isFile) "${f.length()}:${f.lastModified()}" else ""
        }
        val key = "${mode.code}|$root|$hotwordsPath|$stamp|$denoiseEnabled"
        if (key == lastWarmupKey && remote?.asBinder()?.isBinderAlive == true) return
        lastWarmupKey = key
        Thread {
            val service = connect(app, CONNECT_TIMEOUT_MS) ?: return@Thread
            runCatching { service.prepare(mode.code, root, hotwordsPath, denoiseEnabled, punctuationMode.key) }
                .onFailure { if (lastWarmupKey == key) lastWarmupKey = "" }
        }.apply {
            name = "zg-asr-warmup"
            isDaemon = true
            start()
        }
    }

    /** 长按前预启动麦克风，把最前面 150ms~2s 的语音先放进环形缓冲。 */
    @SuppressLint("MissingPermission")
    fun startPreStart(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (captureThread != null || preStartThread != null) return
        val record = openAudioRecord() ?: return
        val thread = CaptureThread(record, preStartOnly = true).apply { start() }
        preStartThread = thread
    }

    fun cancelPreStart() {
        val pre = preStartThread ?: return
        preStartThread = null
        pre.stopCapture()
    }

    @SuppressLint("MissingPermission")
    fun startListening(
        context: Context,
        preferredMode: SpeechEngineMode,
        languageHint: String = "auto",
        hotwordsPath: String = "",
        denoiseEnabled: Boolean = true,
        punctuationMode: SpeechPunctuationMode = SpeechPunctuationMode.DEFAULT,
        onlineConfig: OnlineAsrConfig? = null,
        textCorrector: ((String) -> String)? = null,
        finalTextCorrector: ((String) -> String)? = null,
        finalTextPolisher: ((String, AtomicBoolean, ((HttpURLConnection) -> Unit)?) -> String)? = null,
        skipPostPunctuation: Boolean = false,
        finishTimeoutMs: Long = FINISH_TIMEOUT_MS,
        listener: Listener,
    ) {
        val app = context.applicationContext
        appContext = app
        if (preferredMode == SpeechEngineMode.ONLINE_API) {
            if (onlineConfig == null || !onlineConfig.isConfigured()) {
                cancelPreStart()
                listener.onModelMissing()
                return
            }
            abandonCurrentSessionInternal()
            val sid = sessionSeq.incrementAndGet()
            activeSessionId = sid
            activeListener = listener
            lastPartialText = ""
            activeOnlineConfig = onlineConfig
            activeOnlineLanguageHint = languageHint
            activePunctuationMode = punctuationMode
            activeTextCorrector = textCorrector
            activeFinalTextCorrector = finalTextCorrector ?: textCorrector
            activeFinalTextPolisher = finalTextPolisher
            activeSkipPostPunctuation = skipPostPunctuation
            activeFinishTimeoutMs = finishTimeoutMs.coerceAtLeast(FINISH_TIMEOUT_MS)
            val pcmBuf = ByteArrayOutputStream(SAMPLE_RATE * 2 * 4)
            onlineBuffer = pcmBuf

            val adoptedPre = preStartThread
            preStartThread = null
            val thread = if (adoptedPre != null && adoptedPre.isAlive) {
                adoptedPre.promoteToSession(sid)
                adoptedPre
            } else {
                adoptedPre?.stopCapture()
                val record = openAudioRecord()
                if (record == null) {
                    clearSession()
                    listener.onError("无法打开麦克风，请检查系统权限或占用情况")
                    return
                }
                CaptureThread(record, preStartOnly = false, sessionId = sid).apply { start() }
            }
            captureThread = thread
            thread.attachOnlineBuffer(pcmBuf, sid)
            acquireAudioFocus(app)
            notifyState(State.LISTENING)
            return
        }

        val runnableMode = SpeechModelCatalog.resolveRunnableMode(app, preferredMode)
        if (runnableMode == null) {
            cancelPreStart()
            listener.onModelMissing()
            return
        }

        // 若上次还在收尾，直接放弃旧会话并开启新会话
        abandonCurrentSessionInternal()

        val sid = sessionSeq.incrementAndGet()
        activeSessionId = sid
        activeListener = listener
        lastPartialText = ""
        activePunctuationMode = punctuationMode
        activeTextCorrector = textCorrector
        activeFinalTextCorrector = finalTextCorrector ?: textCorrector
        activeFinalTextPolisher = finalTextPolisher
        activeSkipPostPunctuation = skipPostPunctuation
        activeFinishTimeoutMs = finishTimeoutMs.coerceAtLeast(FINISH_TIMEOUT_MS)

        val adoptedPre = preStartThread
        preStartThread = null
        val thread = if (adoptedPre != null && adoptedPre.isAlive) {
            adoptedPre.promoteToSession(sid)
            adoptedPre
        } else {
            adoptedPre?.stopCapture()
            val record = openAudioRecord()
            if (record == null) {
                clearSession()
                listener.onError("无法打开麦克风，请检查系统权限或占用情况")
                return
            }
            CaptureThread(record, preStartOnly = false, sessionId = sid).apply { start() }
        }
        captureThread = thread
        acquireAudioFocus(app)
        notifyState(State.PREPARING)

        val rootPath = SpeechModelCatalog.rootDir(app).absolutePath
        Thread {
            val service = connect(app, CONNECT_TIMEOUT_MS)
            if (service == null) {
                if (activeSessionId == sid) {
                    stopAudioOnly()
                    clearSession()
                    mainHandler.post { listener.onError("语音推理进程连接超时") }
                }
                return@Thread
            }
            if (activeSessionId != sid) return@Thread

            val callback = object : ISpeechCallback.Stub() {
                override fun onPartial(sessionId: Long, text: String?) {
                    if (activeSessionId != sessionId || text.isNullOrEmpty()) return
                    lastPartialText = text
                    val formatted = formatOutputText(text, textCorrector, punctuationMode)
                    mainHandler.post {
                        if (activeSessionId == sessionId) listener.onPartial(formatted)
                    }
                }

                override fun onSegmentFinal(sessionId: Long, text: String?) {
                    if (activeSessionId != sessionId || text.isNullOrEmpty()) return
                    lastPartialText = text
                    val formatted = formatOutputText(text, finalTextCorrector ?: textCorrector, punctuationMode)
                    mainHandler.post {
                        if (activeSessionId == sessionId) listener.onPartial(formatted)
                    }
                }

                override fun onFinal(sessionId: Long, text: String?) {
                    if (activeSessionId != sessionId) return
                    val rawText = text.orEmpty()
                    val polisher = activeFinalTextPolisher
                    val skipPunct = activeSkipPostPunctuation
                    if (polisher == null || rawText.isEmpty()) {
                        val finalText = formatOutputText(rawText, finalTextCorrector ?: textCorrector, punctuationMode)
                        mainHandler.post {
                            if (activeSessionId != sessionId) return@post
                            clearSession()
                            listener.onFinal(finalText)
                        }
                        return
                    }
                    // 在独立后台线程执行定稿纠错与 AI 润色，避免阻塞 :asr Binder 线程
                    val cancelFlag = AtomicBoolean(false)
                    activePolishCancelFlag = cancelFlag
                    Thread {
                        val finalText = formatFinalText(
                            raw = rawText,
                            corrector = finalTextCorrector ?: textCorrector,
                            polisher = polisher,
                            punctuationMode = punctuationMode,
                            skipPostPunctuation = skipPunct,
                            cancelFlag = cancelFlag,
                            onConnectionOpened = { conn -> activePolishConnection = conn },
                        )
                        mainHandler.post {
                            if (activeSessionId != sessionId || cancelFlag.get()) return@post
                            clearSession()
                            listener.onFinal(finalText)
                        }
                    }.apply {
                        name = "zg-asr-polish"
                        isDaemon = true
                        start()
                    }
                }

                override fun onError(sessionId: Long, message: String?) {
                    if (activeSessionId != sessionId) return
                    val msg = message ?: "语音识别失败"
                    mainHandler.post {
                        if (activeSessionId != sessionId) return@post
                        stopAudioOnly()
                        clearSession()
                        listener.onError(msg)
                    }
                }
            }

            val started = runCatching {
                service.startSession(
                    sid,
                    runnableMode.code,
                    rootPath,
                    languageHint,
                    hotwordsPath,
                    denoiseEnabled,
                    punctuationMode.key,
                    callback,
                )
            }.getOrDefault(false)

            if (!started) {
                if (activeSessionId == sid) {
                    stopAudioOnly()
                    clearSession()
                    mainHandler.post { listener.onError("语音引擎启动失败") }
                }
                return@Thread
            }

            if (activeSessionId != sid) {
                runCatching { service.cancelSession(sid) }
                return@Thread
            }

            // 挂上推理服务后立即把预启动阶段缓存的 PCM 喂进去
            thread.attachService(service, sid)
            mainHandler.post {
                if (activeSessionId == sid && currentState == State.PREPARING) {
                    notifyState(State.LISTENING)
                }
            }
        }.apply {
            name = "zg-asr-start"
            isDaemon = true
            start()
        }
    }

    /** 松手停止录音并等待最终定稿（有超时兜底）。 */
    fun stopListening() {
        val sid = activeSessionId
        if (sid == -1L) {
            cancelPreStart()
            return
        }
        if (currentState == State.FINISHING) return

        val onlineConfig = activeOnlineConfig
        if (onlineConfig != null) {
            val pcmBuf = onlineBuffer
            val langHint = activeOnlineLanguageHint
            val punctMode = activePunctuationMode
            val corrector = activeFinalTextCorrector ?: activeTextCorrector
            val polisher = activeFinalTextPolisher
            val skipPunct = activeSkipPostPunctuation
            val listener = activeListener
            val cancelFlag = AtomicBoolean(false)
            onlineCancelFlag = cancelFlag
            activePolishCancelFlag = cancelFlag
            stopAudioOnly()
            notifyState(State.FINISHING)
            Thread {
                val pcm = pcmBuf?.let { synchronized(it) { it.toByteArray() } } ?: ByteArray(0)
                if (pcm.size < 1600) {
                    mainHandler.post {
                        if (activeSessionId == sid) {
                            clearSession()
                            listener?.onFinal("")
                        }
                    }
                    return@Thread
                }
                val wav = WavEncoder.encodePcm16Mono(pcm, SAMPLE_RATE)
                val res = OnlineAsrClient.transcribe(
                    config = onlineConfig,
                    wavBytes = wav,
                    languageHint = langHint,
                    cancelFlag = cancelFlag,
                    onConnectionOpened = { conn -> onlineConnection = conn },
                )
                val finalFormatted = res.map { text ->
                    formatFinalText(
                        raw = text,
                        corrector = corrector,
                        polisher = polisher,
                        punctuationMode = punctMode,
                        skipPostPunctuation = skipPunct,
                        cancelFlag = cancelFlag,
                        onConnectionOpened = { conn -> activePolishConnection = conn },
                    )
                }
                mainHandler.post {
                    if (activeSessionId != sid || cancelFlag.get()) return@post
                    clearSession()
                    finalFormatted.onSuccess { text ->
                        listener?.onFinal(text)
                    }.onFailure { err ->
                        listener?.onError(err.message ?: "在线语音识别失败")
                    }
                }
            }.apply {
                name = "zg-asr-online"
                isDaemon = true
                start()
            }
            return
        }

        stopAudioOnly()
        notifyState(State.FINISHING)
        mainHandler.removeCallbacks(finishTimeoutRunnable)
        mainHandler.postDelayed(finishTimeoutRunnable, activeFinishTimeoutMs)

        val service = remote
        if (service == null) {
            val fallback = formatOutputText(lastPartialText, activeTextCorrector, activePunctuationMode)
            val listener = activeListener
            clearSession()
            listener?.onFinal(fallback)
            return
        }
        Thread {
            val finished = runCatching {
                service.finishSession(sid)
            }.getOrDefault(false)
            if (!finished) {
                mainHandler.post {
                    if (activeSessionId == sid) {
                        val fallback = formatOutputText(lastPartialText, activeTextCorrector, activePunctuationMode)
                        val listener = activeListener
                        clearSession()
                        listener?.onFinal(fallback)
                    }
                }
            }
        }.apply {
            name = "zg-asr-finish"
            isDaemon = true
            start()
        }
    }

    /** 取消本次语音输入，直接丢弃已缓冲或已识别的文字。 */
    fun cancelListening() {
        cancelPreStart()
        val sid = activeSessionId
        abandonCurrentSessionInternal()
        if (sid != -1L) {
            val service = remote
            Thread {
                runCatching { service?.cancelSession(sid) }
            }.start()
        }
    }

    fun release() {
        cancelListening()
        lastWarmupKey = ""
        val app = appContext
        val conn = connection
        connection = null
        remote = null
        if (app != null && conn != null) {
            runCatching { app.unbindService(conn) }
        }
    }

    private fun abandonCurrentSessionInternal() {
        mainHandler.removeCallbacks(finishTimeoutRunnable)
        onlineCancelFlag?.set(true)
        activePolishCancelFlag?.set(true)
        runCatching { onlineConnection?.disconnect() }
        runCatching { activePolishConnection?.disconnect() }
        stopAudioOnly()
        clearSession()
    }

    private fun stopAudioOnly() {
        captureThread?.stopCapture()
        captureThread = null
        releaseAudioFocus()
    }

    private fun clearSession() {
        mainHandler.removeCallbacks(finishTimeoutRunnable)
        val listener = activeListener
        activeSessionId = -1L
        activeListener = null
        lastPartialText = ""
        activeOnlineConfig = null
        activeOnlineLanguageHint = "auto"
        activePunctuationMode = SpeechPunctuationMode.DEFAULT
        activeTextCorrector = null
        activeFinalTextCorrector = null
        activeFinalTextPolisher = null
        activeSkipPostPunctuation = false
        activeFinishTimeoutMs = FINISH_TIMEOUT_MS
        activePolishCancelFlag = null
        activePolishConnection = null
        onlineBuffer = null
        onlineCancelFlag = null
        onlineConnection = null
        // 会话结束后仍要把 IDLE 交给原来的监听者，界面靠它收尾
        currentState = State.IDLE
        dispatchState(listener, State.IDLE)
    }

    private fun notifyState(state: State) {
        currentState = state
        dispatchState(activeListener, state)
    }

    private fun dispatchState(listener: Listener?, state: State) {
        if (listener == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listener.onStateChanged(state)
        } else {
            mainHandler.post { listener.onStateChanged(state) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openAudioRecord(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return null
        val bufSize = maxOf(minBuf * 2, CHUNK_SAMPLES * 2 * 4)
        return runCatching {
            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize,
            )
            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                rec.startRecording()
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec else {
                    rec.release()
                    null
                }
            } else {
                rec.release()
                null
            }
        }.getOrNull()
    }

    private fun acquireAudioFocus(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .build()
        audioFocusRequest = req
        runCatching { am.requestAudioFocus(req) }
    }

    private fun releaseAudioFocus() {
        val req = audioFocusRequest ?: return
        audioFocusRequest = null
        val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
    }

    private fun connect(context: Context, timeoutMs: Long): ISpeechService? {
        remote?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        val latch: CountDownLatch
        synchronized(connectLock) {
            remote?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
            val existing = connectLatch
            if (existing != null) {
                latch = existing
            } else {
                latch = CountDownLatch(1)
                connectLatch = latch
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        remote = ISpeechService.Stub.asInterface(service)
                        connectLatch?.countDown()
                        connectLatch = null
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        lastWarmupKey = ""
                        remote = null
                    }
                }
                connection = conn
                val intent = Intent(context, SpeechInferenceService::class.java)
                val bound = runCatching {
                    context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
                }.getOrDefault(false)
                if (!bound) {
                    connection = null
                    connectLatch = null
                    latch.countDown()
                }
            }
        }
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        return remote?.takeIf { it.asBinder().isBinderAlive }
    }

    private class CaptureThread(
        private val record: AudioRecord,
        preStartOnly: Boolean,
        @Volatile private var sessionId: Long = -1L,
    ) : Thread("zg-asr-capture") {

        private val running = AtomicBoolean(true)
        private val ring = ArrayDeque<ByteArray>(PRE_START_MAX_CHUNKS)
        private val ringLock = Any()

        @Volatile
        private var preStart = preStartOnly

        @Volatile
        private var service: ISpeechService? = null

        @Volatile
        private var serviceSessionId = -1L

        @Volatile
        private var onlineOut: ByteArrayOutputStream? = null

        @Volatile
        private var onlineSessionId = -1L

        init {
            isDaemon = true
        }

        fun promoteToSession(newSessionId: Long) {
            synchronized(ringLock) {
                sessionId = newSessionId
                preStart = false
            }
        }

        fun attachOnlineBuffer(buf: ByteArrayOutputStream, sid: Long) {
            synchronized(ringLock) {
                if (!running.get() || sessionId != sid) return
                synchronized(buf) {
                    while (ring.isNotEmpty()) {
                        val chunk = ring.removeFirst()
                        buf.write(chunk)
                    }
                }
                onlineOut = buf
                onlineSessionId = sid
            }
        }

        fun attachService(target: ISpeechService, sid: Long) {
            synchronized(ringLock) {
                if (!running.get() || sessionId != sid) return
                while (ring.isNotEmpty()) {
                    val chunk = ring.removeFirst()
                    runCatching { target.feedAudio(sid, chunk) }
                }
                service = target
                serviceSessionId = sid
            }
        }

        fun stopCapture() {
            running.set(false)
            runCatching { record.stop() }
        }

        override fun run() {
            val buf = ByteArray(CHUNK_SAMPLES * 2)
            var lastAmpAt = 0L
            try {
                while (running.get()) {
                    val read = record.read(buf, 0, buf.size)
                    if (read <= 0) {
                        if (read < 0) break
                        continue
                    }
                    val evenRead = read and 1.inv()
                    if (evenRead <= 0) continue
                    val chunk = buf.copyOf(evenRead)
                    val target = service
                    val sid = serviceSessionId
                    val out = onlineOut
                    val osid = onlineSessionId
                    if (out != null && osid == sessionId && osid != -1L) {
                        synchronized(out) { out.write(chunk) }
                    } else if (target != null && sid == sessionId && sid != -1L) {
                        runCatching { target.feedAudio(sid, chunk) }
                    } else {
                        synchronized(ringLock) {
                            if (ring.size >= PRE_START_MAX_CHUNKS) ring.removeFirst()
                            ring.addLast(chunk)
                        }
                    }

                    if (!preStart) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastAmpAt >= 50L) {
                            lastAmpAt = now
                            val level = computeRms(chunk)
                            val listener = activeListener
                            val currentSid = sessionId
                            if (listener != null && activeSessionId == currentSid) {
                                mainHandler.post {
                                    if (activeSessionId == currentSid) listener.onAmplitude(level)
                                }
                            }
                        }
                    }
                }
            } finally {
                runCatching { record.stop() }
                runCatching { record.release() }
            }
        }

        private fun computeRms(pcm: ByteArray): Float {
            val count = pcm.size / 2
            if (count <= 0) return 0f
            var sum = 0.0
            for (i in 0 until count) {
                val lo = pcm[i * 2].toInt() and 0xFF
                val hi = pcm[i * 2 + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort()
                val n = sample / 32768.0
                sum += n * n
            }
            val rms = sqrt(sum / count).toFloat()
            return (rms * 5f).coerceIn(0f, 1f)
        }
    }
}
