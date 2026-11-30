package dev.yunluo.zheguang.speech

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineDolphinModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflinePunctuation
import com.k2fsa.sherpa.onnx.OfflinePunctuationConfig
import com.k2fsa.sherpa.onnx.OfflinePunctuationModelConfig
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
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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
    private var offlineIsDolphin: Boolean = false
    private var punctuation: OfflinePunctuation? = null
    private var denoiser: OnlineSpeechDenoiser? = null
    private var vad: Vad? = null
    private var loadedRoot: String? = null
    private var loadedOnlineKey: String = ""
    private var loadedOfflineKey: String = ""
    private var loadedDenoiserKey: String = ""
    private var loadedPunctuationKey: String = ""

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
            val dolphinDir = File(root, SpeechModelCatalog.MODEL_DOLPHIN)
            val punctFile = File(root, "${SpeechModelCatalog.MODEL_PUNCTUATION}/model.int8.onnx")
            val dpdfFile = File(root, "${SpeechModelCatalog.MODEL_DPDFNET2}/dpdfnet2.onnx")

            val useXasrStreaming = mode == SpeechEngineMode.XASR_STREAMING || mode == SpeechEngineMode.TWO_PASS
            val useXasr = mode == SpeechEngineMode.XASR ||
                (mode == SpeechEngineMode.TWO_PASS && hasModelFiles(xasrDir))
            val useSense = mode == SpeechEngineMode.SENSEVOICE ||
                (mode == SpeechEngineMode.TWO_PASS && !useXasr && hasModelFiles(senseDir))
            val useDolphin = mode == SpeechEngineMode.DOLPHIN ||
                (mode == SpeechEngineMode.TWO_PASS && !useXasr && !useSense && hasModelFiles(dolphinDir))

            val stamp = hotwordsStamp(hotwordsPath)
            val desiredOnlineKey = if (useXasrStreaming) "xasr_stream:$stamp" else ""
            val desiredOfflineKey = when {
                useXasr -> "xasr:$stamp"
                useSense -> "sensevoice"
                useDolphin -> "dolphin"
                else -> ""
            }
            val desiredDenoiserKey = when {
                !denoiseEnabled -> "none"
                dpdfFile.isFile && dpdfFile.length() == 10_249_356L -> "dpdfnet2:${dpdfFile.length()}"
                else -> "gtcrn"
            }
            val desiredPunctKey = if (useDolphin && punctFile.isFile && punctFile.length() > 0L) {
                "punct:${punctFile.length()}"
            } else {
                "none"
            }

            // 按下时（reuseLoaded）：模型已就绪就直接用，热词文件只是更新了也不在此刻重载（要几秒，用户已经在说话）；
            // 新热词留给下次空闲预热时换。
            fun same(a: String, b: String) =
                if (reuseLoaded) a.substringBefore(':') == b.substringBefore(':') else a == b
            if (loadedRoot == rootPath &&
                same(desiredOnlineKey, loadedOnlineKey) &&
                same(desiredOfflineKey, loadedOfflineKey) &&
                desiredDenoiserKey == loadedDenoiserKey &&
                desiredPunctKey == loadedPunctuationKey &&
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
                                minSilenceDuration = 0.55f,
                                minSpeechDuration = 0.12f,
                                windowSize = VAD_WINDOW_SAMPLES,
                                maxSpeechDuration = 12f,
                            ),
                            sampleRate = SAMPLE_RATE,
                            numThreads = 1,
                            provider = "cpu",
                        ),
                    )
                }
                if (desiredOnlineKey != loadedOnlineKey || (useXasrStreaming && onlineRecognizer == null)) {
                    runCatching { onlineRecognizer?.release() }
                    onlineRecognizer = if (useXasrStreaming) {
                        createStreamingXasrRecognizer(xasrStreamingDir, hotwordsPath)
                    } else {
                        null
                    }
                    loadedOnlineKey = desiredOnlineKey
                }
                if (desiredOfflineKey != loadedOfflineKey || (desiredOfflineKey.isNotEmpty() && offlineRecognizer == null)) {
                    runCatching { offlineRecognizer?.release() }
                    offlineRecognizer = null
                    offlineIsXasr = false
                    offlineIsDolphin = false
                    if (useXasr) {
                        offlineRecognizer = createXasrRecognizer(xasrDir, hotwordsPath)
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
                    } else if (useDolphin) {
                        val model = File(dolphinDir, "model.int8.onnx").absolutePath
                        val tokens = File(dolphinDir, "tokens.txt").absolutePath
                        offlineRecognizer = OfflineRecognizer(
                            null,
                            OfflineRecognizerConfig(
                                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                                modelConfig = OfflineModelConfig(
                                    dolphin = OfflineDolphinModelConfig(model = model),
                                    tokens = tokens,
                                    numThreads = 2,
                                    provider = "cpu",
                                ),
                                decodingMethod = "greedy_search",
                            ),
                        )
                        offlineIsDolphin = true
                    }
                    loadedOfflineKey = desiredOfflineKey
                }
                if (desiredPunctKey != loadedPunctuationKey) {
                    runCatching { punctuation?.release() }
                    punctuation = if (desiredPunctKey != "none") {
                        runCatching {
                            OfflinePunctuation(
                                null,
                                OfflinePunctuationConfig(
                                    model = OfflinePunctuationModelConfig(
                                        ctTransformer = punctFile.absolutePath,
                                        numThreads = 1,
                                        provider = "cpu",
                                    ),
                                ),
                            )
                        }.onFailure {
                            Log.w(TAG, "Failed to load OfflinePunctuation", it)
                        }.getOrNull()
                    } else {
                        null
                    }
                    loadedPunctuationKey = desiredPunctKey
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

    /** 加载 X-ASR 480ms 流式 Zipformer Transducer（支持边说边出字、标点与 BPE 热词）。 */
    private fun createStreamingXasrRecognizer(dir: File, hotwordsPath: String): OnlineRecognizer {
        val encoder = File(dir, "encoder.int8.onnx").absolutePath
        val decoder = File(dir, "decoder.onnx").absolutePath
        val joiner = File(dir, "joiner.int8.onnx").absolutePath
        val tokensFile = File(dir, "tokens.txt")
        val transducer = OnlineTransducerModelConfig(encoder = encoder, decoder = decoder, joiner = joiner)
        val bpeVocabFile = if (tokensUseSentencePiece(tokensFile)) prepareBpeVocab(tokensFile, dir) else null
        val preparedHotwords = if (bpeVocabFile != null) {
            prepareBpeHotwords(tokensFile, hotwordsPath)
        } else {
            prepareTokenizedHotwords(tokensFile, hotwordsPath)
        }
        if (preparedHotwords != null) {
            val modelingUnit = if (bpeVocabFile != null) "bpe" else "cjkchar"
            runCatching {
                Log.i(TAG, "Loading X-ASR Streaming ($modelingUnit) with hotwords: ${preparedHotwords.absolutePath}")
                return OnlineRecognizer(
                    null,
                    OnlineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                        modelConfig = OnlineModelConfig(
                            transducer = transducer,
                            tokens = tokensFile.absolutePath,
                            numThreads = 2,
                            provider = "cpu",
                            modelingUnit = modelingUnit,
                            bpeVocab = bpeVocabFile?.absolutePath.orEmpty(),
                        ),
                        endpointConfig = EndpointConfig(),
                        enableEndpoint = false,
                        decodingMethod = "modified_beam_search",
                        maxActivePaths = 4,
                        hotwordsFile = preparedHotwords.absolutePath,
                        hotwordsScore = 1.5f,
                    ),
                )
            }.onFailure {
                Log.w(TAG, "X-ASR Streaming hotwords load failed, fallback to greedy_search", it)
            }
        }
        return OnlineRecognizer(
            null,
            OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = transducer,
                    tokens = tokensFile.absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                ),
                endpointConfig = EndpointConfig(),
                enableEndpoint = false,
                decodingMethod = "greedy_search",
            ),
        )
    }

    /**
     * 加载 X-ASR 离线 Transducer；X-ASR 的 tokens.txt 为 SentencePiece `▁` 词表，
     * 优先基于 tokens.txt 生成 bpe.vocab 并用 modelingUnit="bpe" + modified_beam_search 注入热词；
     * 若没有可用热词则用 greedy_search。
     */
    private fun createXasrRecognizer(dir: File, hotwordsPath: String): OfflineRecognizer {
        val encoder = File(dir, "encoder-epoch-99-avg-1.int8.onnx").absolutePath
        val decoder = File(dir, "decoder-epoch-99-avg-1.onnx").absolutePath
        val joiner = File(dir, "joiner-epoch-99-avg-1.int8.onnx").absolutePath
        val tokensFile = File(dir, "tokens.txt")
        val usesSentencePiece = tokensUseSentencePiece(tokensFile)
        val bpeVocabFile = if (usesSentencePiece) prepareBpeVocab(tokensFile, dir) else null
        val preparedHotwords = if (bpeVocabFile != null) {
            prepareBpeHotwords(tokensFile, hotwordsPath)
        } else {
            prepareTokenizedHotwords(tokensFile, hotwordsPath)
        }
        if (preparedHotwords != null) {
            val modelingUnit = if (bpeVocabFile != null) "bpe" else "cjkchar"
            val hotwordModelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = encoder,
                    decoder = decoder,
                    joiner = joiner,
                ),
                tokens = tokensFile.absolutePath,
                numThreads = 2,
                provider = "cpu",
                modelingUnit = modelingUnit,
                bpeVocab = bpeVocabFile?.absolutePath.orEmpty(),
            )
            runCatching {
                Log.i(TAG, "Loading X-ASR ($modelingUnit) with hotwords: ${preparedHotwords.absolutePath}")
                return OfflineRecognizer(
                    null,
                    OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                        modelConfig = hotwordModelConfig,
                        decodingMethod = "modified_beam_search",
                        maxActivePaths = 4,
                        hotwordsFile = preparedHotwords.absolutePath,
                        hotwordsScore = 1.5f,
                    ),
                )
            }.onFailure {
                Log.w(TAG, "X-ASR hotwords load failed, fallback to greedy_search", it)
            }
        }
        return OfflineRecognizer(
            null,
            OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = encoder,
                        decoder = decoder,
                        joiner = joiner,
                    ),
                    tokens = tokensFile.absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                ),
                decodingMethod = "greedy_search",
            ),
        )
    }

    private fun tokensUseSentencePiece(tokensFile: File): Boolean {
        if (!tokensFile.isFile) return false
        tokensFile.useLines { lines ->
            return lines.take(40).any { it.startsWith("\u2581") }
        }
    }

    /** 从 X-ASR 的 tokens.txt 生成 ssentencepiece 所需的 bpe.vocab（`<piece>\t<score>`）。 */
    private fun prepareBpeVocab(tokensFile: File, dir: File): File? {
        if (!tokensFile.isFile) return null
        val vocabFile = File(dir, "bpe.vocab")
        if (vocabFile.isFile && vocabFile.length() > 0L && vocabFile.lastModified() >= tokensFile.lastModified()) {
            return vocabFile
        }
        val lines = ArrayList<String>(8192)
        val seen = HashSet<String>(8192)
        lines.add("<unk>\t0.0")
        seen.add("<unk>")
        var index = 0
        tokensFile.forEachLine { raw ->
            val piece = raw.substringBefore(' ').trim()
            if (piece.isNotEmpty() && piece != "<blk>" && piece != "<sos/eos>" && seen.add(piece)) {
                lines.add("$piece\t-${index * 0.001f}")
            }
            index++
        }
        if (lines.size <= 1) return null
        val tmp = File(dir, "bpe.vocab.tmp")
        tmp.writeText(lines.joinToString("\n") + "\n")
        if (vocabFile.exists()) vocabFile.delete()
        return if (tmp.renameTo(vocabFile)) vocabFile else null
    }

    /** BPE 模式热词文件：保留原词并附加权重（如 `盐糯 :1.8`），只保留单字均在词表内的词条。 */
    private fun prepareBpeHotwords(tokensFile: File, rawHotwordsPath: String): File? {
        if (rawHotwordsPath.isBlank()) return null
        val rawFile = File(rawHotwordsPath)
        if (!rawFile.isFile || rawFile.length() == 0L || !tokensFile.isFile) return null
        val validTokens = HashSet<String>(8192)
        tokensFile.forEachLine { line ->
            val token = line.substringBefore(' ').trim()
            if (token.isNotEmpty()) validTokens.add(token)
        }
        val lines = ArrayList<String>()
        rawFile.forEachLine { raw ->
            val word = raw.trim()
            if (word.length in 2..6 && word.all { it in '\u4E00'..'\u9FFF' }) {
                val allInVocab = word.all { ch -> "\u2581$ch" in validTokens || ch.toString() in validTokens }
                if (allInVocab) lines.add("$word :1.8")
            }
        }
        if (lines.isEmpty()) return null
        val out = File(rawFile.parentFile, "hotwords.bpe.txt")
        out.writeText(lines.joinToString("\n") + "\n")
        Log.i(TAG, "Prepared ${lines.size} X-ASR BPE hotwords -> ${out.absolutePath}")
        return out
    }

    /** 把用户词库热词按 X-ASR 的 tokens.txt 逐字拆成空格分隔 token（兼容带 `▁` 前缀的 SentencePiece 词表）。 */
    private fun prepareTokenizedHotwords(tokensFile: File, rawHotwordsPath: String): File? {
        if (rawHotwordsPath.isBlank()) return null
        val rawFile = File(rawHotwordsPath)
        if (!rawFile.isFile || rawFile.length() == 0L || !tokensFile.isFile) return null
        val validTokens = HashSet<String>(8192)
        tokensFile.forEachLine { line ->
            val token = line.substringBefore(' ').trim()
            if (token.isNotEmpty()) validTokens.add(token)
        }
        val lines = ArrayList<String>()
        rawFile.forEachLine { raw ->
            val word = raw.trim()
            if (word.length in 2..6 && word.all { it in '\u4E00'..'\u9FFF' }) {
                val mapped = ArrayList<String>(word.length)
                var allMatched = true
                for (ch in word) {
                    val plain = ch.toString()
                    val sp = "\u2581$ch"
                    when {
                        sp in validTokens -> mapped.add(sp)
                        plain in validTokens -> mapped.add(plain)
                        else -> {
                            allMatched = false
                            break
                        }
                    }
                }
                if (allMatched) {
                    lines.add("${mapped.joinToString(" ")} :1.8")
                }
            }
        }
        if (lines.isEmpty()) return null
        val out = File(rawFile.parentFile, "hotwords.tokenized.txt")
        out.writeText(lines.joinToString("\n") + "\n")
        Log.i(TAG, "Prepared ${lines.size} X-ASR hotwords -> ${out.absolutePath}")
        return out
    }

    private fun isReadyFor(mode: SpeechEngineMode): Boolean {
        if (vad == null) return false
        return when (mode) {
            SpeechEngineMode.XASR_STREAMING -> onlineRecognizer != null
            SpeechEngineMode.SENSEVOICE, SpeechEngineMode.XASR, SpeechEngineMode.DOLPHIN -> offlineRecognizer != null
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
        runCatching { punctuation?.release() }
        runCatching { denoiser?.release() }
        runCatching { vad?.release() }
        onlineRecognizer = null
        offlineRecognizer = null
        offlineIsXasr = false
        offlineIsDolphin = false
        punctuation = null
        denoiser = null
        vad = null
        loadedRoot = null
        loadedOnlineKey = ""
        loadedOfflineKey = ""
        loadedDenoiserKey = ""
        loadedPunctuationKey = ""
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
        val vadResidual = FloatArray(VAD_WINDOW_SAMPLES)
        var vadResidualLen = 0
        val tailSamples = ArrayList<Float>(SAMPLE_RATE * 4)
        var committedPrefix = ""
        var lastPartialSent = ""
        var segmentHasSpeech = false

        fun resetSessionState(newSession: Long) {
            runCatching { stream?.release() }
            stream = null
            vadResidualLen = 0
            tailSamples.clear()
            committedPrefix = ""
            lastPartialSent = ""
            segmentHasSpeech = false
            sessionId = newSession
            synchronized(engineLock) {
                denoiser?.reset()
                vad?.reset()
                if (newSession != -1L &&
                    (currentSessionMode == SpeechEngineMode.XASR_STREAMING ||
                        currentSessionMode == SpeechEngineMode.TWO_PASS)
                ) {
                    stream = onlineRecognizer?.createStream("")
                }
            }
        }

        fun joinText(prefix: String, segment: String): String {
            if (prefix.isEmpty()) return segment
            if (segment.isEmpty()) return prefix
            val left = prefix.last()
            val right = segment.first()
            val needSpace = left.code < 128 && right.code < 128 &&
                (left.isLetterOrDigit() || left in ",.?!;:") && right.isLetterOrDigit()
            return if (needSpace) "$prefix $segment" else "$prefix$segment"
        }

        fun computeRms(samples: FloatArray): Float {
            if (samples.isEmpty()) return 0f
            var sum = 0.0
            for (s in samples) sum += s * s
            return kotlin.math.sqrt(sum / samples.size).toFloat()
        }

        fun decodeOfflineSegment(samples: FloatArray): String {
            if (samples.size < 1600) return ""
            val rms = computeRms(samples)
            if (rms < MIN_SPEECH_RMS) {
                Log.d(TAG, "skip quiet segment samples=${samples.size} rms=$rms")
                return ""
            }
            val recognizer = synchronized(engineLock) { offlineRecognizer } ?: return ""
            val isXasr = offlineIsXasr
            val isDolphin = offlineIsDolphin
            val punct = synchronized(engineLock) { punctuation }
            // X-ASR int8 在 < 1440 样本时会 Conv 维度异常，垫零到至少 4000 样本 (0.25s)
            val inputSamples = if (isXasr && samples.size < XASR_MIN_SAMPLES) {
                samples.copyOf(XASR_MIN_SAMPLES)
            } else {
                samples
            }
            val offStream = recognizer.createStream()
            return try {
                offStream.acceptWaveform(inputSamples, SAMPLE_RATE)
                recognizer.decode(offStream)
                val result = recognizer.getResult(offStream)
                var cleaned = if (isXasr) {
                    SpeechTextClean.cleanStreaming(result.text)
                } else {
                    SpeechTextClean.cleanSenseVoice(result.text, result.lang, keepPunctuation = true)
                }
                if (isDolphin && punct != null && cleaned.isNotEmpty()) {
                    cleaned = runCatching { punct.addPunctuation(cleaned) }.getOrDefault(cleaned)
                }
                Log.i(
                    TAG,
                    "offline(${if (isXasr) "xasr" else if (isDolphin) "dolphin" else "sensevoice"}) samples=${samples.size} rms=$rms " +
                        "lang=${result.lang} event=${result.event} raw='${result.text}' clean='$cleaned'",
                )
                cleaned
            } finally {
                offStream.release()
            }
        }

        fun feedVadAndCheckSegments(samples: FloatArray, sid: Long, isTwoPass: Boolean, isOfflineOnly: Boolean) {
            val v = synchronized(engineLock) { vad } ?: return
            var offset = 0
            while (offset < samples.size) {
                val need = VAD_WINDOW_SAMPLES - vadResidualLen
                val take = minOf(need, samples.size - offset)
                System.arraycopy(samples, offset, vadResidual, vadResidualLen, take)
                vadResidualLen += take
                offset += take
                if (vadResidualLen == VAD_WINDOW_SAMPLES) {
                    v.acceptWaveform(vadResidual)
                    if (v.isSpeechDetected()) segmentHasSpeech = true
                    vadResidualLen = 0
                }
            }
            while (!v.empty()) {
                val seg = v.front()
                v.pop()
                if (activeSessionId.get() != sid) continue
                if (isOfflineOnly || isTwoPass) {
                    val refined = decodeOfflineSegment(seg.samples)
                    if (refined.isNotEmpty()) {
                        committedPrefix = joinText(committedPrefix, refined)
                        lastPartialSent = committedPrefix
                        runCatching { currentCallback?.onSegmentFinal(sid, committedPrefix) }
                    }
                    tailSamples.clear()
                    if (isTwoPass) {
                        stream?.let { s ->
                            synchronized(engineLock) { onlineRecognizer?.reset(s) }
                        }
                    }
                } else {
                    val online = synchronized(engineLock) { onlineRecognizer }
                    val s = stream
                    if (online != null && s != null) {
                        val live = SpeechTextClean.cleanStreaming(online.getResult(s).text)
                        if (live.isNotEmpty()) {
                            committedPrefix = joinText(committedPrefix, live)
                            lastPartialSent = committedPrefix
                            runCatching { currentCallback?.onSegmentFinal(sid, committedPrefix) }
                            synchronized(engineLock) { online.reset(s) }
                        }
                    }
                    tailSamples.clear()
                }
                segmentHasSpeech = false
            }
        }

        fun processAudioSamples(samples: FloatArray, sid: Long, mode: SpeechEngineMode, offlineOnly: Boolean) {
            if (samples.isEmpty()) return
            if (offlineOnly || mode == SpeechEngineMode.TWO_PASS) {
                for (f in samples) tailSamples.add(f)
            }
            if (mode == SpeechEngineMode.XASR_STREAMING || mode == SpeechEngineMode.TWO_PASS) {
                val online = synchronized(engineLock) { onlineRecognizer }
                val s = stream
                if (online != null && s != null) {
                    s.acceptWaveform(samples, SAMPLE_RATE)
                    while (online.isReady(s)) online.decode(s)
                    val live = SpeechTextClean.cleanStreaming(online.getResult(s).text)
                    val full = joinText(committedPrefix, live)
                    if (full.isNotEmpty() && full != lastPartialSent && activeSessionId.get() == sid) {
                        lastPartialSent = full
                        runCatching { currentCallback?.onPartial(sid, full) }
                    }
                }
            }
            feedVadAndCheckSegments(
                samples,
                sid,
                isTwoPass = mode == SpeechEngineMode.TWO_PASS,
                isOfflineOnly = offlineOnly,
            )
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
                    val ok = ensureLoaded(cmd.mode, cmd.rootPath, cmd.hotwordsPath, cmd.denoiseEnabled, reuseLoaded = true)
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
                        mode == SpeechEngineMode.XASR ||
                        mode == SpeechEngineMode.DOLPHIN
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
                        mode == SpeechEngineMode.XASR ||
                        mode == SpeechEngineMode.DOLPHIN
                    val cb = currentCallback
                    val flushedDenoiser = synchronized(engineLock) { denoiser }
                        ?.let { d -> runCatching { d.flush().samples }.getOrNull() }
                    if (flushedDenoiser != null && flushedDenoiser.isNotEmpty()) {
                        processAudioSamples(flushedDenoiser, sid, mode, offlineOnly)
                    }
                    synchronized(engineLock) {
                        vad?.let { v ->
                            if (vadResidualLen > 0) {
                                val padded = FloatArray(VAD_WINDOW_SAMPLES)
                                System.arraycopy(vadResidual, 0, padded, 0, vadResidualLen)
                                v.acceptWaveform(padded)
                                vadResidualLen = 0
                            }
                            v.flush()
                        }
                    }
                    if (offlineOnly || mode == SpeechEngineMode.TWO_PASS) {
                        val v = synchronized(engineLock) { vad }
                        var consumedByVad = false
                        if (v != null) {
                            while (!v.empty()) {
                                consumedByVad = true
                                val seg = v.front()
                                v.pop()
                                val refined = decodeOfflineSegment(seg.samples)
                                if (refined.isNotEmpty()) {
                                    committedPrefix = joinText(committedPrefix, refined)
                                }
                            }
                        }
                        if (!consumedByVad && segmentHasSpeech && tailSamples.size >= 1600) {
                            val tailArr = FloatArray(tailSamples.size) { tailSamples[it] }
                            val refined = decodeOfflineSegment(tailArr)
                            if (refined.isNotEmpty()) {
                                committedPrefix = joinText(committedPrefix, refined)
                            }
                        } else if (!consumedByVad) {
                            Log.d(TAG, "no VAD speech detected on finish, tail=${tailSamples.size}")
                        }
                        if (committedPrefix.isEmpty() && mode == SpeechEngineMode.TWO_PASS) {
                            val online = synchronized(engineLock) { onlineRecognizer }
                            val s = stream
                            if (online != null && s != null) {
                                s.acceptWaveform(FloatArray(XASR_STREAMING_TAIL_SAMPLES), SAMPLE_RATE)
                                s.inputFinished()
                                while (online.isReady(s)) online.decode(s)
                                val live = SpeechTextClean.cleanStreaming(online.getResult(s).text)
                                committedPrefix = joinText(committedPrefix, live)
                            }
                        }
                        if (activeSessionId.get() == sid) {
                            activeSessionId.set(-1L)
                            currentCallback = null
                            runCatching { cb?.onFinal(sid, committedPrefix) }
                        }
                    } else {
                        val online = synchronized(engineLock) { onlineRecognizer }
                        val s = stream
                        var resultText = committedPrefix
                        if (online != null && s != null) {
                            s.acceptWaveform(FloatArray(XASR_STREAMING_TAIL_SAMPLES), SAMPLE_RATE)
                            s.inputFinished()
                            while (online.isReady(s)) online.decode(s)
                            val live = SpeechTextClean.cleanStreaming(online.getResult(s).text)
                            resultText = joinText(committedPrefix, live)
                        }
                        if (activeSessionId.get() == sid) {
                            activeSessionId.set(-1L)
                            currentCallback = null
                            runCatching { cb?.onFinal(sid, resultText) }
                        }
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
        const val XASR_STREAMING_TAIL_SAMPLES = 8_000
        const val XASR_MIN_SAMPLES = 4_000
        const val MIN_SPEECH_RMS = 0.004f
        const val IDLE_RELEASE_MS = 300_000L
    }
}
