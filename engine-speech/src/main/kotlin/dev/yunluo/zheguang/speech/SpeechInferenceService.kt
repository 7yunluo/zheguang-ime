package dev.yunluo.zheguang.speech

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserDpdfNetModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dev.yunluo.zheguang.core.SpeechTextClean
import dev.yunluo.zheguang.core.VoiceHotwords
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 跑在独立 `:asr` 进程里的离线语音推理服务。
 *
 * 支持 X-ASR 流式（实时出字 + 标点 + 热词）、X-ASR 离线、SenseVoice（多语带标点）
 * 以及双模型（X-ASR 流式预览 + X-ASR / SenseVoice 定稿），并内置 GTCRN / DPDFNet 前置降噪。
 */
class SpeechInferenceService : Service() {

    private val idleHandler = Handler(Looper.getMainLooper())
    private val engineLock = Any()
    private val workerLock = Any()

    private var onlineRecognizer: OnlineRecognizer? = null
    private var offlineRecognizer: OfflineRecognizer? = null
    private var offlineIsXasr: Boolean = false
    private var denoiser: OnlineSpeechDenoiser? = null
    private var vad: Vad? = null
    private var loadedRoot: String? = null
    private var loadedOnlineKey: String = ""
    private var loadedOfflineKey: String = ""
    private var loadedDenoiserKey: String = ""
    private var loadedOnlineNativeHotwords: Boolean = false
    private var loadedOfflineNativeHotwords: Boolean = false
    private var onlineHotwordsStamp: String = ""
    private var onlineHotwords: String = ""
    private var offlineHotwordsStamp: String = ""
    private var offlineHotwords: String = ""

    private val activeSessionId = AtomicLong(-1L)

    @Volatile
    private var currentCallback: ISpeechCallback? = null

    @Volatile
    private var currentSessionMode: SpeechEngineMode = SpeechEngineMode.DEFAULT

    @Volatile
    private var workerThread: Thread? = null
    private val queue = LinkedBlockingQueue<WorkerCmd>(1024)

    private sealed class WorkerCmd {
        class Warmup(
            val mode: SpeechEngineMode,
            val rootPath: String,
            val hotwordsPath: String,
            val denoiseEnabled: Boolean,
        ) : WorkerCmd()

        class LoadAndStart(
            val sessionId: Long,
            val mode: SpeechEngineMode,
            val rootPath: String,
            val hotwordsPath: String,
            val denoiseEnabled: Boolean,
        ) : WorkerCmd()

        class Audio(val sessionId: Long, val samples: FloatArray) : WorkerCmd()
        class Finish(val sessionId: Long) : WorkerCmd()
        class Cancel(val sessionId: Long) : WorkerCmd()
    }

    private val idleReleaseRunnable = Runnable {
        if (activeSessionId.get() == -1L) {
            releaseAllModels()
        }
    }

    private val binder = object : ISpeechService.Stub() {
        override fun prepare(
            modeCode: String?,
            modelRootDir: String?,
            hotwordsPath: String?,
            denoiseEnabled: Boolean,
            punctuationMode: String?,
        ): Boolean {
            val mode = SpeechEngineMode.of(modeCode)
            val root = modelRootDir ?: return false
            if (activeSessionId.get() != -1L) return true
            ensureWorkerStarted()
            queue.offer(WorkerCmd.Warmup(mode, root, hotwordsPath.orEmpty(), denoiseEnabled))
            return true
        }

        override fun startSession(
            sessionId: Long,
            modeCode: String?,
            modelRootDir: String?,
            languageHint: String?,
            hotwordsPath: String?,
            denoiseEnabled: Boolean,
            punctuationMode: String?,
            callback: ISpeechCallback?,
        ): Boolean {
            cancelIdleRelease()
            val mode = SpeechEngineMode.of(modeCode)
            val root = modelRootDir ?: return false
            if (callback == null) return false
            queue.clear()
            activeSessionId.set(sessionId)
            currentCallback = callback
            currentSessionMode = mode
            ensureWorkerStarted()
            queue.offer(WorkerCmd.LoadAndStart(sessionId, mode, root, hotwordsPath.orEmpty(), denoiseEnabled))
            return true
        }

        override fun feedAudio(sessionId: Long, pcm: ByteArray?) {
            if (pcm == null || pcm.size < 2) return
            if (activeSessionId.get() != sessionId) return
            val count = pcm.size / 2
            val floats = FloatArray(count) { i ->
                val lo = pcm[i * 2].toInt() and 0xFF
                val hi = pcm[i * 2 + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort()
                sample / 32768f
            }
            if (!queue.offer(WorkerCmd.Audio(sessionId, floats))) {
                queue.poll()
                queue.offer(WorkerCmd.Audio(sessionId, floats))
            }
        }

        override fun finishSession(sessionId: Long): Boolean {
            if (activeSessionId.get() != sessionId) return false
            if (!queue.offer(WorkerCmd.Finish(sessionId))) {
                queue.clear()
                queue.offer(WorkerCmd.Finish(sessionId))
            }
            return true
        }

        override fun cancelSession(sessionId: Long) {
            if (activeSessionId.get() == sessionId) {
                activeSessionId.set(-1L)
                currentCallback = null
                queue.clear()
                queue.offer(WorkerCmd.Cancel(sessionId))
                scheduleIdleRelease()
            }
        }

        override fun releaseEngine() {
            activeSessionId.set(-1L)
            currentCallback = null
            queue.clear()
            releaseAllModels()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (activeSessionId.get() == -1L && level >= TRIM_MEMORY_BACKGROUND) {
            Log.i(TAG, "TrimMemory level=$level, releasing idle speech models")
            releaseAllModels()
        }
    }

    override fun onDestroy() {
        cancelIdleRelease()
        synchronized(workerLock) {
            workerThread?.interrupt()
            workerThread = null
        }
        releaseAllModels()
        super.onDestroy()
    }

    private fun cancelIdleRelease() {
        idleHandler.removeCallbacks(idleReleaseRunnable)
    }

    private fun scheduleIdleRelease() {
        cancelIdleRelease()
        idleHandler.postDelayed(idleReleaseRunnable, IDLE_RELEASE_MS)
    }

    private fun hotwordsStamp(hotwordsPath: String): String {
        if (hotwordsPath.isBlank()) return ""
        val f = File(hotwordsPath)
        return if (f.isFile) "${f.absolutePath}:${f.length()}:${f.lastModified()}" else ""
    }

    private fun ensureLoaded(
        mode: SpeechEngineMode,
        rootPath: String,
        hotwordsPath: String,
        denoiseEnabled: Boolean,
        reuseLoaded: Boolean = false,
    ): Boolean =
        synchronized(engineLock) {
            if (loadedRoot != null && loadedRoot != rootPath) {
                releaseAllModelsLocked()
            }
            val root = File(rootPath)
            val xasrStreamingDir = File(root, SpeechModelCatalog.MODEL_XASR_STREAMING)
            val xasrDir = File(root, SpeechModelCatalog.MODEL_XASR)
            val senseDir = File(root, SpeechModelCatalog.MODEL_SENSEVOICE)
            val dpdfFile = File(root, "${SpeechModelCatalog.MODEL_DPDFNET2}/dpdfnet2.onnx")

            val useXasrStreaming = mode == SpeechEngineMode.XASR_STREAMING || mode == SpeechEngineMode.TWO_PASS
            val useXasr = mode == SpeechEngineMode.XASR ||
                (mode == SpeechEngineMode.TWO_PASS && hasModelFiles(xasrDir))
            val useSense = mode == SpeechEngineMode.SENSEVOICE ||
                (mode == SpeechEngineMode.TWO_PASS && !useXasr && hasModelFiles(senseDir))

            val stamp = hotwordsStamp(hotwordsPath)
            // Transducer 识别器通过 per-stream 热词注入，热词内容更新不再触发 130 MB 模型重载。
            val desiredOnlineKey = if (useXasrStreaming) "xasr_stream_ep1_hw1" else ""
            val desiredOfflineKey = when {
                useXasr -> "xasr"
                useSense -> "sensevoice"
                else -> ""
            }
            val desiredDenoiserKey = when {
                !denoiseEnabled -> "none"
                dpdfFile.isFile && dpdfFile.length() == 10_249_356L -> "dpdfnet2:${dpdfFile.length()}"
                else -> "gtcrn"
            }

            if (useXasrStreaming) {
                refreshStreamHotwordsLocked(
                    tokensFile = File(xasrStreamingDir, "tokens.txt"),
                    hotwordsPath = hotwordsPath,
                    stamp = stamp,
                    isOnline = true,
                )
            }
            if (useXasr) {
                refreshStreamHotwordsLocked(
                    tokensFile = File(xasrDir, "tokens.txt"),
                    hotwordsPath = hotwordsPath,
                    stamp = stamp,
                    isOnline = false,
                )
            }

            if (loadedRoot == rootPath &&
                desiredOnlineKey == loadedOnlineKey &&
                desiredOfflineKey == loadedOfflineKey &&
                desiredDenoiserKey == loadedDenoiserKey &&
                isReadyFor(mode)
            ) {
                return@synchronized true
            }

            return@synchronized runCatching {
                if (desiredDenoiserKey != loadedDenoiserKey) {
                    runCatching { denoiser?.release() }
                    denoiser = loadDenoiser(desiredDenoiserKey, dpdfFile)
                    loadedDenoiserKey = desiredDenoiserKey
                }
                if (vad == null) {
                    vad = Vad(
                        assets,
                        VadModelConfig(
                            sileroVadModelConfig = SileroVadModelConfig(
                                model = "speech/silero_vad.onnx",
                                threshold = 0.50f,
                                minSilenceDuration = 0.50f,
                                minSpeechDuration = 0.25f,
                                windowSize = VAD_WINDOW_SAMPLES,
                                maxSpeechDuration = MAX_OFFLINE_SPEECH_SEC.toFloat(),
                            ),
                            sampleRate = SAMPLE_RATE,
                            numThreads = 1,
                            provider = "cpu",
                        ),
                    )
                }
                if (desiredOnlineKey != loadedOnlineKey || (useXasrStreaming && onlineRecognizer == null)) {
                    runCatching { onlineRecognizer?.release() }
                    loadedOnlineNativeHotwords = false
                    onlineRecognizer = if (useXasrStreaming) {
                        createStreamingXasrRecognizer(xasrStreamingDir)
                    } else {
                        null
                    }
                    loadedOnlineKey = desiredOnlineKey
                }
                if (desiredOfflineKey != loadedOfflineKey || (desiredOfflineKey.isNotEmpty() && offlineRecognizer == null)) {
                    runCatching { offlineRecognizer?.release() }
                    offlineRecognizer = null
                    offlineIsXasr = false
                    loadedOfflineNativeHotwords = false
                    if (useXasr) {
                        offlineRecognizer = createXasrRecognizer(xasrDir)
                        offlineIsXasr = true
                    } else if (useSense) {
                        val model = File(senseDir, "model.int8.onnx").absolutePath
                        val tokens = File(senseDir, "tokens.txt").absolutePath
                        offlineRecognizer = OfflineRecognizer(
                            null,
                            OfflineRecognizerConfig(
                                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                                modelConfig = OfflineModelConfig(
                                    senseVoice = OfflineSenseVoiceModelConfig(
                                        model = model,
                                        language = "auto",
                                        useInverseTextNormalization = true,
                                    ),
                                    tokens = tokens,
                                    numThreads = 2,
                                    provider = "cpu",
                                ),
                                decodingMethod = "greedy_search",
                            ),
                        )
                    }
                    loadedOfflineKey = desiredOfflineKey
                }
                loadedRoot = rootPath
                isReadyFor(mode)
            }.getOrElse {
                Log.e(TAG, "Failed to load speech engine mode=$mode", it)
                releaseAllModelsLocked()
                false
            }
        }

    private fun loadDenoiser(key: String, dpdfFile: File): OnlineSpeechDenoiser? {
        if (key == "none") return null
        return runCatching {
            val instance = if (key.startsWith("dpdfnet2:") && dpdfFile.isFile) {
                Log.i(TAG, "Loading pre-ASR denoiser: DPDFNet 2")
                OnlineSpeechDenoiser(
                    null,
                    OnlineSpeechDenoiserConfig(
                        model = OfflineSpeechDenoiserModelConfig(
                            dpdfnet = OfflineSpeechDenoiserDpdfNetModelConfig(model = dpdfFile.absolutePath),
                            numThreads = 1,
                            provider = "cpu",
                        ),
                    ),
                )
            } else {
                Log.i(TAG, "Loading pre-ASR denoiser: GTCRN (bundled)")
                OnlineSpeechDenoiser(
                    assets,
                    OnlineSpeechDenoiserConfig(
                        model = OfflineSpeechDenoiserModelConfig(
                            gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(model = "speech/gtcrn_simple.onnx"),
                            numThreads = 1,
                            provider = "cpu",
                        ),
                    ),
                )
            }
            if (instance.sampleRate != SAMPLE_RATE) {
                Log.w(TAG, "Unexpected denoiser sampleRate=${instance.sampleRate}, disabling denoiser")
                instance.release()
                null
            } else {
                instance
            }
        }.onFailure {
            Log.w(TAG, "Failed to initialize pre-ASR denoiser ($key), falling back to raw mic audio", it)
        }.getOrNull()
    }

    private fun hasModelFiles(dir: File): Boolean =
        File(dir, "tokens.txt").isFile &&
            (File(dir, "model.int8.onnx").isFile ||
                File(dir, "encoder.int8.onnx").isFile ||
                File(dir, "encoder-epoch-99-avg-1.int8.onnx").isFile)

    /** 加载 X-ASR 480ms 流式 Zipformer Transducer（原生端点检测 + per-stream BPE 热词）。 */
    private fun createStreamingXasrRecognizer(dir: File): OnlineRecognizer {
        val encoder = File(dir, "encoder.int8.onnx").absolutePath
        val decoder = File(dir, "decoder.onnx").absolutePath
        val joiner = File(dir, "joiner.int8.onnx").absolutePath
        val tokensFile = File(dir, "tokens.txt")
        val transducer = OnlineTransducerModelConfig(encoder = encoder, decoder = decoder, joiner = joiner)
        val validTokens = loadValidTokens(tokensFile)
        val usesSp = tokensUseSentencePiece(tokensFile)
        val spacedCjk = VoiceHotwords.cjkSpelledAsWords(validTokens)
        val bpeVocabFile = if (usesSp || spacedCjk) prepareBpeVocab(tokensFile, dir) else null
        val modelingUnit = if (spacedCjk || bpeVocabFile != null) "bpe" else "cjkchar"
        val canUseNativeHw = !spacedCjk || bpeVocabFile != null
        val endpointCfg = EndpointConfig(
            rule1 = EndpointRule(mustContainNonSilence = false, minTrailingSilence = 2.4f, minUtteranceLength = 0.0f),
            rule2 = EndpointRule(mustContainNonSilence = true, minTrailingSilence = 1.0f, minUtteranceLength = 0.0f),
            rule3 = EndpointRule(mustContainNonSilence = false, minTrailingSilence = 0.0f, minUtteranceLength = 20.0f),
        )
        if (canUseNativeHw) {
            runCatching {
                Log.i(TAG, "Loading X-ASR Streaming ($modelingUnit) with per-stream hotwords")
                val rec = OnlineRecognizer(
                    null,
                    OnlineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                        modelConfig = OnlineModelConfig(
                            transducer = transducer,
                            tokens = tokensFile.absolutePath,
                            numThreads = 2,
                            provider = "cpu",
                            modelType = "zipformer2",
                            modelingUnit = modelingUnit,
                            bpeVocab = bpeVocabFile?.absolutePath.orEmpty(),
                        ),
                        endpointConfig = endpointCfg,
                        enableEndpoint = true,
                        decodingMethod = "modified_beam_search",
                        maxActivePaths = 4,
                        hotwordsScore = 2.0f,
                    ),
                )
                loadedOnlineNativeHotwords = true
                return rec
            }.onFailure {
                Log.w(TAG, "X-ASR Streaming modified_beam_search failed, fallback to greedy_search", it)
            }
        }
        loadedOnlineNativeHotwords = false
        return OnlineRecognizer(
            null,
            OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = transducer,
                    tokens = tokensFile.absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    modelType = "zipformer2",
                ),
                endpointConfig = endpointCfg,
                enableEndpoint = true,
                decodingMethod = "greedy_search",
            ),
        )
    }

    /**
     * 加载 X-ASR 离线 Transducer；通过 per-stream 热词（`createStream(hotwords)`）注入热词，
     * 避免词库更新时重复加载模型，并使用更宽 beam（8）提升精校准确率。
     */
    private fun createXasrRecognizer(dir: File): OfflineRecognizer {
        val encoder = File(dir, "encoder-epoch-99-avg-1.int8.onnx").absolutePath
        val decoder = File(dir, "decoder-epoch-99-avg-1.onnx").absolutePath
        val joiner = File(dir, "joiner-epoch-99-avg-1.int8.onnx").absolutePath
        val tokensFile = File(dir, "tokens.txt")
        val validTokens = loadValidTokens(tokensFile)
        val usesSp = tokensUseSentencePiece(tokensFile)
        val spacedCjk = VoiceHotwords.cjkSpelledAsWords(validTokens)
        val bpeVocabFile = if (usesSp || spacedCjk) prepareBpeVocab(tokensFile, dir) else null
        val modelingUnit = if (spacedCjk || bpeVocabFile != null) "bpe" else "cjkchar"
        val canUseNativeHw = !spacedCjk || bpeVocabFile != null
        val transducer = OfflineTransducerModelConfig(
            encoder = encoder,
            decoder = decoder,
            joiner = joiner,
        )
        if (canUseNativeHw) {
            runCatching {
                Log.i(TAG, "Loading X-ASR offline ($modelingUnit) with per-stream hotwords")
                val rec = OfflineRecognizer(
                    null,
                    OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                        modelConfig = OfflineModelConfig(
                            transducer = transducer,
                            tokens = tokensFile.absolutePath,
                            numThreads = 2,
                            provider = "cpu",
                            modelType = "transducer",
                            modelingUnit = modelingUnit,
                            bpeVocab = bpeVocabFile?.absolutePath.orEmpty(),
                        ),
                        decodingMethod = "modified_beam_search",
                        maxActivePaths = 8,
                        hotwordsScore = 2.0f,
                    ),
                )
                loadedOfflineNativeHotwords = true
                return rec
            }.onFailure {
                Log.w(TAG, "X-ASR offline bpe beam failed, fallback to greedy_search", it)
            }
        }
        loadedOfflineNativeHotwords = false
        return OfflineRecognizer(
            null,
            OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    transducer = transducer,
                    tokens = tokensFile.absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    modelType = "transducer",
                ),
                decodingMethod = "greedy_search",
            ),
        )
    }

    private fun loadValidTokens(tokensFile: File): Set<String> {
        if (!tokensFile.isFile) return emptySet()
        val valid = HashSet<String>(8192)
        tokensFile.forEachLine(Charsets.UTF_8) { line ->
            val tok = line.substringBefore(' ').trim()
            if (tok.isNotEmpty()) valid.add(tok)
        }
        return valid
    }

    private fun refreshStreamHotwordsLocked(
        tokensFile: File,
        hotwordsPath: String,
        stamp: String,
        isOnline: Boolean,
    ) {
        val currentStamp = if (isOnline) onlineHotwordsStamp else offlineHotwordsStamp
        if (stamp == currentStamp) return
        val prepared = if (hotwordsPath.isBlank() || !tokensFile.isFile) {
            ""
        } else {
            val rawFile = File(hotwordsPath)
            if (!rawFile.isFile || rawFile.length() == 0L) {
                ""
            } else {
                val validTokens = loadValidTokens(tokensFile)
                rawFile.useLines(Charsets.UTF_8) { lines ->
                    VoiceHotwords.prepareTransducerHotwords(validTokens, lines, maxWords = 200).hotwords
                }
            }
        }
        if (isOnline) {
            onlineHotwords = prepared
            onlineHotwordsStamp = stamp
        } else {
            offlineHotwords = prepared
            offlineHotwordsStamp = stamp
        }
    }

    private fun tokensUseSentencePiece(tokensFile: File): Boolean {
        if (!tokensFile.isFile) return false
        tokensFile.useLines(Charsets.UTF_8) { lines ->
            return lines.take(40).any { it.startsWith("\u2581") }
        }
    }

    /** 从 X-ASR 的 tokens.txt 生成均匀 0.0 分数的 bpe.vocab（自动重建旧版含 `<unk>\t0.0` 的损坏词表）。 */
    private fun prepareBpeVocab(tokensFile: File, dir: File): File? {
        if (!tokensFile.isFile) return null
        val vocabFile = File(dir, "bpe.vocab")
        if (vocabFile.isFile && vocabFile.length() > 0L && vocabFile.lastModified() >= tokensFile.lastModified()) {
            val firstLine = runCatching {
                vocabFile.bufferedReader(Charsets.UTF_8).use { it.readLine().orEmpty() }
            }.getOrDefault("")
            if (!firstLine.startsWith("<unk>\t")) {
                return vocabFile
            }
        }
        val lines = tokensFile.useLines(Charsets.UTF_8) { VoiceHotwords.prepareBpeVocabLines(it) }
        if (lines.isEmpty()) return null
        val tmp = File(dir, "bpe.vocab.tmp")
        tmp.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
        if (vocabFile.exists()) vocabFile.delete()
        return if (tmp.renameTo(vocabFile)) vocabFile else null
    }

    private fun isReadyFor(mode: SpeechEngineMode): Boolean {
        if (vad == null) return false
        return when (mode) {
            SpeechEngineMode.XASR_STREAMING -> onlineRecognizer != null
            SpeechEngineMode.SENSEVOICE, SpeechEngineMode.XASR -> offlineRecognizer != null
            SpeechEngineMode.TWO_PASS -> onlineRecognizer != null && offlineRecognizer != null
            SpeechEngineMode.ONLINE_API -> false
        }
    }

    private fun releaseAllModels() = synchronized(engineLock) {
        releaseAllModelsLocked()
    }

    private fun releaseAllModelsLocked() {
        runCatching { onlineRecognizer?.release() }
        runCatching { offlineRecognizer?.release() }
        runCatching { denoiser?.release() }
        runCatching { vad?.release() }
        onlineRecognizer = null
        offlineRecognizer = null
        offlineIsXasr = false
        denoiser = null
        vad = null
        loadedRoot = null
        loadedOnlineKey = ""
        loadedOfflineKey = ""
        loadedDenoiserKey = ""
        loadedOnlineNativeHotwords = false
        loadedOfflineNativeHotwords = false
        onlineHotwordsStamp = ""
        onlineHotwords = ""
        offlineHotwordsStamp = ""
        offlineHotwords = ""
    }

    /**
     * 必须串行：prepare / startSession 来自不同 Binder 线程，长按空格时几乎同时到达。
     * 旧写法先 start() 再赋值 workerThread，竞态下会起出两个 worker 抢同一个队列，
     * 各自的会话状态互不相通——一个收 LoadAndStart，另一个收 Audio 并因 sessionId 不符把音频丢掉，
     * 表现为录音正常但识别结果为空（日志只剩 "no VAD speech detected"）。
     */
    private fun ensureWorkerStarted() {
        synchronized(workerLock) {
            if (workerThread?.isAlive == true) return
            workerThread = Thread(::workerLoop, "zg-asr-worker").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun workerLoop() {
        var sessionId = -1L
        var stream: OnlineStream? = null
        val sessionChunks = ArrayList<FloatArray>(128)
        var sessionAudioLen = 0
        var committedPrefix = ""       // 纯流式模式已定稿前缀
        var onlinePreviewPrefix = ""   // 双模型模式未定稿流式预览前缀（不句中切段精校）
        var lastPartialSent = ""

        fun resetSessionState(newSession: Long) {
            runCatching { stream?.release() }
            stream = null
            sessionChunks.clear()
            sessionAudioLen = 0
            committedPrefix = ""
            onlinePreviewPrefix = ""
            lastPartialSent = ""
            sessionId = newSession
            synchronized(engineLock) {
                denoiser?.reset()
                vad?.reset()
                if (newSession != -1L &&
                    (currentSessionMode == SpeechEngineMode.XASR_STREAMING ||
                        currentSessionMode == SpeechEngineMode.TWO_PASS)
                ) {
                    val hw = if (loadedOnlineNativeHotwords) onlineHotwords else ""
                    stream = runCatching { onlineRecognizer?.createStream(hw) }.getOrNull()
                        ?: onlineRecognizer?.createStream("")
                }
            }
        }

        fun joinText(prefix: String, segment: String): String =
            SpeechTextClean.joinSpeechText(prefix, segment)

        fun cleanXasrText(raw: String): String {
            val cleaned = SpeechTextClean.cleanStreaming(raw)
            return if (cleaned.isEmpty()) "" else SpeechTextClean.normalizeChineseNumbers(cleaned)
        }

        fun computePeakAbs(samples: FloatArray): Float {
            var peak = 0f
            for (s in samples) {
                val a = abs(s)
                if (a > peak) peak = a
            }
            return peak
        }

        fun flattenSessionAudio(): FloatArray {
            if (sessionAudioLen <= 0) return FloatArray(0)
            val out = FloatArray(sessionAudioLen)
            var pos = 0
            for (chunk in sessionChunks) {
                val n = minOf(chunk.size, sessionAudioLen - pos)
                if (n <= 0) break
                System.arraycopy(chunk, 0, out, pos, n)
                pos += n
            }
            return out
        }

        fun decodeOfflineSegment(samples: FloatArray): String {
            if (samples.size < MIN_OFFLINE_SAMPLES) return ""
            if (computePeakAbs(samples) < MIN_DIGITAL_PEAK) {
                Log.d(TAG, "skip digital-silence segment samples=${samples.size}")
                return ""
            }
            val recognizer = synchronized(engineLock) { offlineRecognizer } ?: return ""
            val isXasr = offlineIsXasr
            val hw = synchronized(engineLock) {
                if (isXasr && loadedOfflineNativeHotwords) offlineHotwords else ""
            }
            // X-ASR int8 在 < 1440 样本时会 Conv 维度异常，垫零到至少 4000 样本 (0.25s)
            val inputSamples = if (isXasr && samples.size < XASR_MIN_SAMPLES) {
                samples.copyOf(XASR_MIN_SAMPLES)
            } else {
                samples
            }
            val offStream = if (hw.isNotEmpty()) {
                runCatching { recognizer.createStream(hw) }.getOrNull() ?: recognizer.createStream()
            } else {
                recognizer.createStream()
            }
            return try {
                offStream.acceptWaveform(inputSamples, SAMPLE_RATE)
                recognizer.decode(offStream)
                val result = recognizer.getResult(offStream)
                val cleaned = if (isXasr) {
                    cleanXasrText(result.text)
                } else {
                    SpeechTextClean.cleanSenseVoice(result.text, result.lang, keepPunctuation = true)
                }
                Log.i(
                    TAG,
                    "offline(${if (isXasr) "xasr" else "sensevoice"}) samples=${samples.size} " +
                        "lang=${result.lang} event=${result.event} raw='${result.text}' clean='$cleaned'",
                )
                cleaned
            } finally {
                offStream.release()
            }
        }

        fun decodeOnlineTail(flushTail: Boolean): String {
            val online = synchronized(engineLock) { onlineRecognizer } ?: return ""
            val s = stream ?: return ""
            if (flushTail) {
                s.acceptWaveform(FloatArray(XASR_STREAMING_TAIL_SAMPLES), SAMPLE_RATE)
                s.inputFinished()
                while (online.isReady(s)) online.decode(s)
            }
            return cleanXasrText(online.getResult(s).text)
        }

        /** 整句结束后用 Silero VAD + 起音回溯 + 最大上下文合并（单段至多 28s）做整句精校。 */
        fun refineCompletedAudio(audio: FloatArray, allowUnsegmentedFallback: Boolean): String {
            if (audio.size < MIN_OFFLINE_SAMPLES || computePeakAbs(audio) < MIN_DIGITAL_PEAK) return ""
            val v = synchronized(engineLock) { vad }
            if (v == null) {
                return decodeOfflineSegment(audio.copyOf(audio.size + OFFLINE_FLUSH_TAIL_PAD_SAMPLES))
            }
            val rawVadSegments = ArrayList<VoiceHotwords.AudioSpan>()
            var vadEverDetected = false
            synchronized(engineLock) {
                v.reset()
                var off = 0
                val winBuf = FloatArray(VAD_WINDOW_SAMPLES)
                fun drainMeta() {
                    while (!v.empty()) {
                        val seg = v.front()
                        v.pop()
                        if (seg.samples.isNotEmpty()) {
                            rawVadSegments.add(VoiceHotwords.AudioSpan(seg.start, seg.start + seg.samples.size))
                        }
                    }
                }
                while (off < audio.size) {
                    val rem = audio.size - off
                    if (rem >= VAD_WINDOW_SAMPLES) {
                        System.arraycopy(audio, off, winBuf, 0, VAD_WINDOW_SAMPLES)
                        v.acceptWaveform(winBuf)
                        off += VAD_WINDOW_SAMPLES
                    } else {
                        winBuf.fill(0f)
                        System.arraycopy(audio, off, winBuf, 0, rem)
                        v.acceptWaveform(winBuf)
                        off = audio.size
                    }
                    if (v.isSpeechDetected()) vadEverDetected = true
                    drainMeta()
                }
                v.flush()
                drainMeta()
            }

            val maxSpanSamples = MAX_OFFLINE_SPEECH_SEC * SAMPLE_RATE
            val spans = VoiceHotwords.planOfflineDecodeSpans(audio, rawVadSegments, maxSpanSamples)
            if (spans.isEmpty()) {
                if (!vadEverDetected && !allowUnsegmentedFallback) {
                    Log.d(TAG, "no VAD speech detected on finish, audio=${audio.size}")
                    return ""
                }
                val len = minOf(audio.size, maxSpanSamples)
                val clip = FloatArray(len + OFFLINE_FLUSH_TAIL_PAD_SAMPLES)
                System.arraycopy(audio, 0, clip, 0, len)
                return decodeOfflineSegment(clip)
            }

            var refined = ""
            for (idx in spans.indices) {
                val sp = spans[idx]
                if (sp.end <= sp.begin) continue
                val spanLen = sp.end - sp.begin
                val tailPad = if (idx == spans.lastIndex) OFFLINE_FLUSH_TAIL_PAD_SAMPLES else 0
                val clip = FloatArray(spanLen + tailPad)
                System.arraycopy(audio, sp.begin, clip, 0, spanLen)
                val text = decodeOfflineSegment(clip)
                if (text.isNotEmpty()) {
                    refined = joinText(refined, text)
                }
            }
            return refined
        }

        fun processAudioSamples(samples: FloatArray, sid: Long, mode: SpeechEngineMode, offlineOnly: Boolean) {
            if (samples.isEmpty()) return
            val isTwoPass = mode == SpeechEngineMode.TWO_PASS
            val isPureStreaming = mode == SpeechEngineMode.XASR_STREAMING

            // 离线/双模型模式缓存完整音频，松手后再整句精校，避免句中停顿切碎上下文。
            if (!isPureStreaming) {
                val room = MAX_SESSION_AUDIO_SAMPLES - sessionAudioLen
                if (room > 0) {
                    val keep = minOf(room, samples.size)
                    sessionChunks.add(if (keep == samples.size) samples else samples.copyOf(keep))
                    sessionAudioLen += keep
                }
                if (offlineOnly) return
            }

            val online = synchronized(engineLock) { onlineRecognizer } ?: return
            val s = stream ?: return
            var live = ""
            var hitEndpoint = false
            synchronized(engineLock) {
                s.acceptWaveform(samples, SAMPLE_RATE)
                while (online.isReady(s)) online.decode(s)
                live = cleanXasrText(online.getResult(s).text)
                if (online.isEndpoint(s)) {
                    hitEndpoint = true
                    online.reset(s)
                }
            }
            if (activeSessionId.get() != sid) return

            if (isPureStreaming) {
                if (hitEndpoint) {
                    if (live.isNotEmpty()) {
                        committedPrefix = joinText(committedPrefix, live)
                        lastPartialSent = committedPrefix
                        runCatching { currentCallback?.onSegmentFinal(sid, committedPrefix) }
                    }
                } else if (live.isNotEmpty()) {
                    val full = joinText(committedPrefix, live)
                    if (full != lastPartialSent) {
                        lastPartialSent = full
                        runCatching { currentCallback?.onPartial(sid, full) }
                    }
                }
                return
            }

            // TWO_PASS：流式结果仅作整句实时预览，不在句中切段提交精校
            if (hitEndpoint) {
                if (live.isNotEmpty()) {
                    onlinePreviewPrefix = joinText(onlinePreviewPrefix, live)
                    if (onlinePreviewPrefix != lastPartialSent) {
                        lastPartialSent = onlinePreviewPrefix
                        runCatching { currentCallback?.onPartial(sid, onlinePreviewPrefix) }
                    }
                }
            } else if (live.isNotEmpty()) {
                val fullPreview = joinText(onlinePreviewPrefix, live)
                if (fullPreview != lastPartialSent) {
                    lastPartialSent = fullPreview
                    runCatching { currentCallback?.onPartial(sid, fullPreview) }
                }
            }
        }

        while (!Thread.currentThread().isInterrupted) {
            val cmd = try {
                queue.poll(500, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            } ?: continue

            when (cmd) {
                is WorkerCmd.Warmup -> {
                    if (activeSessionId.get() == -1L) {
                        ensureLoaded(cmd.mode, cmd.rootPath, cmd.hotwordsPath, cmd.denoiseEnabled)
                        scheduleIdleRelease()
                    }
                }

                is WorkerCmd.LoadAndStart -> {
                    if (activeSessionId.get() != cmd.sessionId) continue
                    val ok = ensureLoaded(
                        cmd.mode,
                        cmd.rootPath,
                        cmd.hotwordsPath,
                        cmd.denoiseEnabled,
                        reuseLoaded = true,
                    )
                    if (!ok) {
                        if (activeSessionId.get() == cmd.sessionId) {
                            val cb = currentCallback
                            activeSessionId.set(-1L)
                            currentCallback = null
                            runCatching { cb?.onError(cmd.sessionId, "语音模型未下载或加载失败") }
                            scheduleIdleRelease()
                        }
                        resetSessionState(-1L)
                    } else if (activeSessionId.get() == cmd.sessionId) {
                        resetSessionState(cmd.sessionId)
                    }
                }

                is WorkerCmd.Cancel -> {
                    if (cmd.sessionId == sessionId) {
                        resetSessionState(-1L)
                    }
                }

                is WorkerCmd.Audio -> {
                    if (activeSessionId.get() != cmd.sessionId || sessionId != cmd.sessionId) continue
                    val mode = currentSessionMode
                    val offlineOnly = mode == SpeechEngineMode.SENSEVOICE ||
                        mode == SpeechEngineMode.XASR
                    val procSamples = synchronized(engineLock) { denoiser }
                        ?.let { d -> runCatching { d.run(cmd.samples, SAMPLE_RATE).samples }.getOrNull() }
                        ?: cmd.samples
                    processAudioSamples(procSamples, cmd.sessionId, mode, offlineOnly)
                }

                is WorkerCmd.Finish -> {
                    val sid = cmd.sessionId
                    if (sessionId != sid) continue
                    val mode = currentSessionMode
                    val offlineOnly = mode == SpeechEngineMode.SENSEVOICE ||
                        mode == SpeechEngineMode.XASR
                    val isPureStreaming = mode == SpeechEngineMode.XASR_STREAMING
                    val cb = currentCallback
                    val flushedDenoiser = synchronized(engineLock) { denoiser }
                        ?.let { d -> runCatching { d.flush().samples }.getOrNull() }
                    if (flushedDenoiser != null && flushedDenoiser.isNotEmpty()) {
                        processAudioSamples(flushedDenoiser, sid, mode, offlineOnly)
                    }

                    val finalText = if (isPureStreaming) {
                        val tail = decodeOnlineTail(flushTail = true)
                        joinText(committedPrefix, tail)
                    } else {
                        val streamingFallback = if (mode == SpeechEngineMode.TWO_PASS) {
                            val tail = decodeOnlineTail(flushTail = true)
                            joinText(onlinePreviewPrefix, tail)
                        } else {
                            ""
                        }
                        val audio = flattenSessionAudio()
                        val refined = refineCompletedAudio(
                            audio = audio,
                            allowUnsegmentedFallback = streamingFallback.isNotEmpty(),
                        )
                        if (refined.isEmpty() && mode == SpeechEngineMode.TWO_PASS) {
                            streamingFallback
                        } else {
                            refined
                        }
                    }

                    if (activeSessionId.get() == sid) {
                        activeSessionId.set(-1L)
                        currentCallback = null
                        runCatching { cb?.onFinal(sid, finalText) }
                    }
                    resetSessionState(-1L)
                    scheduleIdleRelease()
                }
            }
        }
        resetSessionState(-1L)
    }

    private companion object {
        const val TAG = "ZgSpeech"
        const val SAMPLE_RATE = 16_000
        const val VAD_WINDOW_SAMPLES = 512
        const val XASR_STREAMING_TAIL_SAMPLES = 19_200     // 1.2s，防止 480ms 前瞻窗口吞尾字
        const val OFFLINE_FLUSH_TAIL_PAD_SAMPLES = 4_000   // 0.25s，松手截尾保护
        const val XASR_MIN_SAMPLES = 4_000
        const val MIN_OFFLINE_SAMPLES = 1_600
        const val MAX_OFFLINE_SPEECH_SEC = 28
        const val MAX_SESSION_AUDIO_SAMPLES = SAMPLE_RATE * 600
        const val MIN_DIGITAL_PEAK = 0.0003f               // -70 dBFS 纯静音保护，不再按 RMS 误杀轻声
        const val IDLE_RELEASE_MS = 300_000L
    }
}
