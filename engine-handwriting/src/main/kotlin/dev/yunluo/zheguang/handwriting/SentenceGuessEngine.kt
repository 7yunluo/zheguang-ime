// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.handwriting

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import dev.yunluo.zheguang.core.SentenceGuessModels
import dev.yunluo.zheguang.engine.Correction
import dev.yunluo.zheguang.engine.SentenceGuessRequest
import dev.yunluo.zheguang.engine.SentenceGuessScorer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 主进程侧的「猜你想打」入口：通过 AIDL 与独立 `:inference` 进程通信。
 *
 * 模型未下载、ABI 不支持、推理进程崩溃或超时一律静默返回 null，绝不影响主输入流畅度。
 */
object SentenceGuessEngine {

    private const val ARM64_ABI = "arm64-v8a"
    private const val CONNECT_TIMEOUT_MS = 3_000L
    private const val GUESS_TIMEOUT_MS = 6_000L
    private const val VOICE_LM_TIMEOUT_MS = 350L
    private const val WARMUP_THROTTLE_MS = 5_000L
    internal const val WARM_CONTEXT_SENTINEL = "\u0000__zg_warm__"
    internal const val RIGHT_CONTEXT_SEPARATOR = '\u001E'
    internal const val VOICE_CONTEXT_PREFIX = "\u001Ectx:"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectLock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var remote: ISentenceGuessService? = null

    @Volatile
    private var connection: ServiceConnection? = null

    @Volatile
    private var connectLatch: CountDownLatch? = null

    @Volatile
    private var lastWarmupAtMs = 0L

    @Volatile
    private var cachedInstalledStamp: String = ""

    @Volatile
    private var cachedInstalled: Boolean = false

    fun supportedAbi(): Boolean = Build.SUPPORTED_ABIS.any { it == ARM64_ABI }

    /** 快速检查磁盘上是否已完整安装端侧模型与词表（按文件大小与修改时间缓存校验结果）。 */
    fun isModelInstalled(context: Context): Boolean {
        if (!supportedAbi()) return false
        val app = context.applicationContext
        val dir = File(app.filesDir, SentenceGuessModels.STORAGE_RELATIVE_DIR)
        val qiModel = File(dir, SentenceGuessModels.QIDEBERTA_MODEL_FILE_NAME)
        val qiVocab = File(dir, SentenceGuessModels.QIDEBERTA_VOCAB_FILE_NAME)
        val macModel = File(dir, SentenceGuessModels.MODEL_FILE_NAME)
        val macVocab = File(dir, SentenceGuessModels.VOCAB_FILE_NAME)
        val pair = when {
            qiModel.isFile && qiVocab.isFile -> qiModel to qiVocab
            macModel.isFile && macVocab.isFile -> macModel to macVocab
            else -> null
        }
        if (pair == null) {
            cachedInstalledStamp = ""
            cachedInstalled = false
            return false
        }
        val (model, vocab) = pair
        val stamp = "${model.name}:${model.length()}:${model.lastModified()}:${vocab.length()}:${vocab.lastModified()}"
        if (stamp == cachedInstalledStamp) return cachedInstalled
        val valid = SentenceGuessModels.resolveActiveCscPair(dir) != null
        cachedInstalledStamp = stamp
        cachedInstalled = valid
        return valid
    }

    /** 通知模型文件发生变更（下载完成或删除后调用），清空安装态缓存并按需释放会话。 */
    fun invalidateModelCache() {
        cachedInstalledStamp = ""
        cachedInstalled = false
        remote?.let { target ->
            scope.launch { runCatching { target.unloadModel() } }
        }
    }

    private val rankingBusy = AtomicBoolean()
    private const val RANK_BUDGET_MS = 14L

    @Volatile
    private var rankingReady = false

    fun isRankingReady(): Boolean = rankingReady && remote != null

    @Volatile
    private var lastRankWarmupAt = 0L

    private data class Ranking(
        val context: String,
        val rightContext: String,
        val words: List<String>,
        val scores: FloatArray,
    )
    @Volatile
    private var lastRanking: Ranking? = null

    /** 最近一次重排批次调用的遥测摘要。 */
    data class RankCallMetrics(
        val candidateCount: Int,
        val contextChars: Int,
        val cacheHit: Boolean,
        val status: String,
        val latencyMs: Long,
    )

    @Volatile
    var lastRankMetrics: RankCallMetrics? = null
        private set

    fun warmupRanking(context: Context) {
        if (!supportedAbi()) return
        appContext = context.applicationContext
        if (rankingReady && remote != null && SystemClock.elapsedRealtime() - lastRankWarmupAt < WARMUP_THROTTLE_MS) return
        if (!rankingBusy.compareAndSet(false, true)) return
        lastRankWarmupAt = SystemClock.elapsedRealtime()
        scope.launch {
            try {
                rankingReady = runCatching { connect(CONNECT_TIMEOUT_MS)?.warmupRanking() == true }
                    .getOrDefault(false)
            } finally {
                rankingBusy.set(false)
            }
        }
    }

    /**
     * 提交新词后的低优先级异步 KV-Cache 预热：利用两次按键间的手指移动时间提前算好左侧上下文，
     * 让下一轮组字首键命中 `newCtx == 0` 极速路径；若推理通道正忙则直接放弃，绝不阻塞输入。
     */
    fun warmContext(context: String) {
        if (context.isEmpty() || !supportedAbi()) return
        val target = remote ?: return
        if (!rankingReady) return
        if (!rankingBusy.compareAndSet(false, true)) return
        scope.launch {
            try {
                runCatching { target.rank(context, arrayOf(WARM_CONTEXT_SENTINEL)) }
            } finally {
                rankingBusy.set(false)
            }
        }
    }

    /** 候选栏与展开面板共用同一批结果；可选传入 [rightContext] 启用句中双向填词重排。 */
    fun rank(
        context: String,
        words: List<String>,
        rightContext: String = "",
        budgetMs: Long = RANK_BUDGET_MS,
    ): FloatArray? {
        lastRanking?.let {
            if (it.context == context && it.rightContext == rightContext && it.words == words) {
                lastRankMetrics = RankCallMetrics(words.size, context.length, cacheHit = true, status = "cache_hit", latencyMs = 0L)
                return it.scores
            }
        }
        val scores = scoreBatch(context, words, rightContext, budgetMs)
        if (scores != null) lastRanking = Ranking(context, rightContext, words, scores)
        return scores
    }

    /** 联想在后台调用，复用同一推理会话，避免覆盖组字候选栏的缓存。 */
    fun scoreBatch(
        context: String,
        words: List<String>,
        rightContext: String = "",
        budgetMs: Long = RANK_BUDGET_MS,
    ): FloatArray? {
        val started = SystemClock.elapsedRealtime()
        val target = remote
        if (target == null || !rankingReady) {
            appContext?.let(::warmupRanking)
            lastRankMetrics = RankCallMetrics(words.size, context.length, cacheHit = false, status = "unavailable", latencyMs = SystemClock.elapsedRealtime() - started)
            return null
        }
        if (!rankingBusy.compareAndSet(false, true)) {
            lastRankMetrics = RankCallMetrics(words.size, context.length, cacheHit = false, status = "busy", latencyMs = SystemClock.elapsedRealtime() - started)
            return null
        }
        val wireContext = if (rightContext.isEmpty()) context else "$context$RIGHT_CONTEXT_SEPARATOR$rightContext"
        val pending = CompletableFuture<FloatArray?>()
        scope.launch {
            try {
                val scores = runCatching { target.rank(wireContext, words.toTypedArray()) }.getOrNull()
                pending.complete(scores?.takeIf { it.size == words.size })
            } finally {
                rankingBusy.set(false)
            }
        }
        val result = try {
            pending.get(budgetMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            lastRankMetrics = RankCallMetrics(words.size, context.length, cacheHit = false, status = "timeout", latencyMs = SystemClock.elapsedRealtime() - started)
            return null
        } catch (_: Throwable) {
            lastRankMetrics = RankCallMetrics(words.size, context.length, cacheHit = false, status = "invalid", latencyMs = SystemClock.elapsedRealtime() - started)
            return null
        }
        val status = if (result != null && result.size == words.size && result.all { it.isFinite() }) "ok" else "invalid"
        lastRankMetrics = RankCallMetrics(words.size, context.length, cacheHit = false, status = status, latencyMs = SystemClock.elapsedRealtime() - started)
        return if (status == "ok") result else null
    }

    fun clearRanking() {
        lastRanking = null
    }

    /**
     * 在后台线程调用随包因果语言模型（`lm_step.ort`）对语音定稿文本执行同音/近音纠错。
     * 不依赖可选 CSC 大模型；超时、不可用或异常时静默返回原文。
     */
    fun correctVoiceText(
        context: Context,
        text: String,
        protectedWords: Set<String> = emptySet(),
        personalPairs: List<String> = emptyList(),
        timeoutMs: Long = VOICE_LM_TIMEOUT_MS,
        initialContext: String = "",
    ): String {
        if (text.length < 3 || !supportedAbi()) return text
        appContext = context.applicationContext
        val protList = ArrayList<String>(minOf(protectedWords.size, 256) + 1)
        if (initialContext.isNotEmpty()) {
            protList.add("$VOICE_CONTEXT_PREFIX${initialContext.takeLast(48)}")
        }
        if (protectedWords.isNotEmpty()) {
            for (word in protectedWords) {
                if (protList.size >= 257) break
                protList.add(word)
            }
        }
        val protArr = if (protList.isEmpty()) emptyArray() else protList.toTypedArray()
        val pairArr = if (personalPairs.isEmpty()) emptyArray() else personalPairs.take(128).toTypedArray()
        val pending = CompletableFuture<String>()
        scope.launch {
            try {
                val target = remote ?: connect(minOf(timeoutMs, CONNECT_TIMEOUT_MS))
                val out = if (target != null) {
                    runCatching { target.correctVoiceText(text, protArr, pairArr) }.getOrNull()
                } else {
                    null
                }
                pending.complete(out?.takeIf { it.isNotEmpty() } ?: text)
            } catch (_: Throwable) {
                pending.complete(text)
            }
        }
        return try {
            pending.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            text
        }
    }

    /** 后台预热端侧模型会话（受节流窗口保护，不阻塞主线程）。 */
    fun warmup(context: Context) {
        appContext = context.applicationContext
        if (!supportedAbi()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastWarmupAtMs < WARMUP_THROTTLE_MS) return
        lastWarmupAtMs = now
        scope.launch {
            if (!isModelInstalled(context)) return@launch
            val target = connect(CONNECT_TIMEOUT_MS) ?: return@launch
            runCatching { target.warmup() }
        }
    }

    /** 释放远端模型并断开绑定。 */
    fun release() {
        clearRanking()
        rankingReady = false
        dropConnection()
    }

    /** 在 IO 线程执行一次整句猜测，返回猜测后的整句；无更优结果或不可用时返回 null。 */
    suspend fun guess(
        context: Context,
        request: SentenceGuessRequest,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
    ): String? {
        appContext = context.applicationContext
        if (!supportedAbi()) return null
        if (!SentenceGuessScorer.shouldTrigger(request.rawInput, request.candidate, request.inputKind)) {
            return null
        }
        return withContext(Dispatchers.IO) {
            if (!isModelInstalled(context)) return@withContext null
            val target = connect(CONNECT_TIMEOUT_MS) ?: return@withContext null
            val encodedNeighbors = if (neighbors.isEmpty()) "" else Correction.encodeNeighbors(neighbors)
            val protectedArr = if (request.protectedWords.isEmpty()) {
                emptyArray()
            } else {
                request.protectedWords.take(64).toTypedArray()
            }
            val result = withTimeoutOrNull(GUESS_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    callGuess(target, request, encodedNeighbors, protectedArr)
                }
            }
            result?.takeIf { it.isNotEmpty() && it != request.candidate }
        }
    }

    private fun callGuess(
        target: ISentenceGuessService,
        request: SentenceGuessRequest,
        encodedNeighbors: String,
        protectedWords: Array<String>,
    ): String? = try {
        target.guess(
            request.candidate,
            request.rawInput,
            request.reading,
            request.precedingContext,
            request.inputKind.code,
            request.doublePinyinScheme.name,
            request.traditional,
            encodedNeighbors,
            protectedWords,
        )
    } catch (_: DeadObjectException) {
        dropConnection()
        null
    } catch (_: RemoteException) {
        null
    } catch (_: Throwable) {
        null
    }

    private fun connect(timeoutMs: Long): ISentenceGuessService? {
        remote?.let { return it }
        val latch = synchronized(connectLock) {
            remote?.let { return it }
            connectLatch ?: startBind()
        } ?: return null
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
        return remote
    }

    private fun startBind(): CountDownLatch? {
        val context = appContext ?: return null
        connection?.let { stale -> runCatching { context.unbindService(stale) } }
        connection = null
        val latch = CountDownLatch(1)
        connectLatch = latch
        val attached = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                remote = binder?.let { ISentenceGuessService.Stub.asInterface(it) }
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                dropConnection()
            }

            override fun onBindingDied(name: ComponentName?) {
                dropConnection()
            }

            override fun onNullBinding(name: ComponentName?) {
                latch.countDown()
            }
        }
        val bound = runCatching {
            context.bindService(
                Intent(context, SentenceGuessService::class.java),
                attached,
                Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (!bound) {
            connectLatch = null
            return null
        }
        connection = attached
        return latch
    }

    private fun dropConnection() {
        synchronized(connectLock) {
            val context = appContext
            val stale = connection
            connection = null
            connectLatch = null
            rankingReady = false
            remote = null
            if (context != null && stale != null) runCatching { context.unbindService(stale) }
        }
    }
}
