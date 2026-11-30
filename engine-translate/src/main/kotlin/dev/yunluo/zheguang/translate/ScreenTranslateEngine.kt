// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.translate

import android.content.Context
import android.util.Log
import dev.yunluo.zheguang.core.OcrBlock
import dev.yunluo.zheguang.core.OnlineTranslateProvider
import dev.yunluo.zheguang.core.ScreenTranslateCodec
import dev.yunluo.zheguang.core.ScreenTranslateFilter
import dev.yunluo.zheguang.core.ScreenTranslateItem
import dev.yunluo.zheguang.core.ScreenTranslateStreamParser
import dev.yunluo.zheguang.core.TranslateDirection
import dev.yunluo.zheguang.core.TranslateHelper
import dev.yunluo.zheguang.core.TranslateLanguage
import java.net.HttpURLConnection
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 识屏批量翻译回调（在后台线程触发，UI 需自行切主线程）。 */
interface ScreenTranslateListener {
    fun onBlockTranslated(blockIndex: Int, translatedText: String)
    fun onDone(usedOffline: Boolean)
    fun onError(message: String)
}

/**
 * 识屏批量翻译调度器：
 * 本地 OCR 拿到各段落文本后，使用已配置的 OpenAI 兼容在线 AI（或内置在线预设）
 * 以 `[id] 译文` SSE 流式批处理返回，边吐字边贴回原图；未配置或断网时回落本地离线模型。
 */
object ScreenTranslateEngine {

    private const val TAG = "ZgScreenTranslate"
    private const val MAX_SINGLE_ITEM_FALLBACKS = 12

    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "zheguang-screen-translate").apply { isDaemon = true }
    }

    private val nextRequestId = AtomicInteger(1)
    private val activeHandles = ConcurrentHashMap<Int, Handle>()

    private class Handle(
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val connections: MutableList<HttpURLConnection> = Collections.synchronizedList(ArrayList()),
    ) {
        fun cancel() {
            cancelled.set(true)
            synchronized(connections) {
                connections.forEach { conn -> runCatching { conn.disconnect() } }
                connections.clear()
            }
        }
    }

    /** 选择用于识屏批处理的在线配置：用户已配好可用对话接口时优先使用，否则使用编译期内置预设（若存在），均无时返回 null 走本地离线。 */
    fun resolveOnlineConfig(sessionConfig: TranslateSessionConfig): OnlineTranslateConfig? {
        val current = sessionConfig.toOnlineConfig()
        val usableLlm = current.provider != OnlineTranslateProvider.IFLYTEK_ITS && current.isConfigured()
        if (usableLlm) return current
        val builtin = OnlineTranslateProvider.BUILTIN
        if (!builtin.isAvailable) return null
        return OnlineTranslateConfig(
            provider = builtin,
            apiKey = "",
            baseUrl = builtin.defaultUrl,
            model = builtin.defaultModel,
        )
    }

    /** 并行预热自动模型 `/models` 缓存，与本地截屏和 OCR 重叠执行。 */
    fun prewarmModel(sessionConfig: TranslateSessionConfig) {
        val online = resolveOnlineConfig(sessionConfig) ?: return
        if (!online.provider.autoModel) return
        pool.execute { OnlineModelResolver.resolve(online) }
    }

    fun translateBlocks(
        context: Context,
        blocks: List<OcrBlock>,
        targetLanguage: TranslateLanguage,
        sessionConfig: TranslateSessionConfig,
        listener: ScreenTranslateListener,
    ): Int {
        val target = ScreenTranslateFilter.sanitizeTarget(targetLanguage)
        val pending = ArrayList<ScreenTranslateItem>()
        blocks.forEachIndexed { idx, block ->
            val need = ScreenTranslateFilter.needsTranslation(block.text, target)
            if (need) {
                pending += ScreenTranslateItem(idx, block.text)
            } else {
                Log.d(TAG, "skip[$idx] target=${target.code} text=${block.text.replace('\n', ' ')}")
            }
        }
        Log.i(TAG, "start target=${target.code} total=${blocks.size} pending=${pending.size}")
        if (pending.isEmpty()) {
            listener.onDone(usedOffline = false)
            return -1
        }

        val reqId = nextRequestId.getAndIncrement()
        val handle = Handle()
        activeHandles[reqId] = handle
        val app = context.applicationContext
        val onlineConfig = resolveOnlineConfig(sessionConfig)
        val batches = ScreenTranslateCodec.chunkItems(pending)
        val sourceById = pending.associate { it.id to it.text }

        pool.execute {
            try {
                var usedOffline = false
                var lastError: String? = null
                val remainingForOffline = ArrayList<ScreenTranslateItem>()
                val validDeliveredIds = HashSet<Int>()
                val fallbackTexts = HashMap<Int, String>()

                fun handleParsedChunk(map: Map<Int, String>, tagPrefix: String) {
                    for ((id, text) in map) {
                        val src = sourceById[id] ?: continue
                        if (!ScreenTranslateCodec.needsLanguageRetry(src, text, target)) {
                            if (validDeliveredIds.add(id) || fallbackTexts[id] != text) {
                                fallbackTexts.remove(id)
                                Log.d(TAG, "$tagPrefix ok[$id] '${src.replace('\n', ' ')}' -> '${text.replace('\n', ' ')}'")
                                listener.onBlockTranslated(id, text)
                            }
                        } else {
                            fallbackTexts[id] = text
                            Log.w(TAG, "$tagPrefix reject[$id] target=${target.code} '${src.replace('\n', ' ')}' -> '${text.replace('\n', ' ')}'")
                        }
                    }
                }

                if (onlineConfig == null) {
                    remainingForOffline += pending
                } else {
                    for ((batchIdx, batch) in batches.withIndex()) {
                        if (handle.cancelled.get()) break
                        val parser = ScreenTranslateStreamParser()
                        var batchFailure: OnlineTranslateFailure? = null
                        val userPrompt = ScreenTranslateCodec.buildUserPrompt(batch, target)

                        OnlineTranslateClient.chatPromptBlocking(
                            config = onlineConfig,
                            systemPrompt = ScreenTranslateCodec.SYSTEM_PROMPT,
                            userMessage = userPrompt,
                            stream = true,
                            temperatureOverride = 0.2,
                            cancelled = handle.cancelled,
                            onConnectionOpened = { conn -> handle.connections.add(conn) },
                            onAccumulated = { full ->
                                if (!handle.cancelled.get()) {
                                    handleParsedChunk(parser.feedPartial(full), "b$batchIdx")
                                }
                            },
                            onDone = { finalFull ->
                                if (!handle.cancelled.get()) {
                                    handleParsedChunk(parser.finish(finalFull), "b$batchIdx")
                                }
                            },
                            onError = { failure ->
                                batchFailure = failure
                            },
                        )

                        val failure = batchFailure
                        if (failure != null && !handle.cancelled.get()) {
                            Log.e(TAG, "b$batchIdx failed: ${failure.message}")
                            if (sessionConfig.onlineFallbackToOffline && failure.canFallbackOffline) {
                                remainingForOffline += batch.filter { it.id !in validDeliveredIds }
                                continue
                            } else {
                                lastError = failure.message
                                break
                            }
                        }

                        // 若首轮整批全部失败且条目 >= 4（常见于小参数模型批量指令失灵），直接走单条补译，省去整批重译白等一轮
                        val missingAfterFirst = batch.filter { it.id !in validDeliveredIds }
                        val skipBatchRetry = batch.size >= 4 && missingAfterFirst.size == batch.size
                        if (missingAfterFirst.isNotEmpty() && !skipBatchRetry && !handle.cancelled.get()) {
                            Log.w(TAG, "b$batchIdx missing/invalid=${missingAfterFirst.map { it.id }}, retrying batch")
                            val retryParser = ScreenTranslateStreamParser()
                            var retryFailure: OnlineTranslateFailure? = null
                            val retryPrompt = ScreenTranslateCodec.buildUserPrompt(
                                items = missingAfterFirst,
                                target = target,
                                retryHint = "Previous attempt copied source lines or used the wrong language. Translate EVERY item completely into ${target.label} now; never repeat the original text.",
                            )
                            OnlineTranslateClient.chatPromptBlocking(
                                config = onlineConfig,
                                systemPrompt = ScreenTranslateCodec.SYSTEM_PROMPT,
                                userMessage = retryPrompt,
                                stream = true,
                                temperatureOverride = 0.0,
                                cancelled = handle.cancelled,
                                onConnectionOpened = { conn -> handle.connections.add(conn) },
                                onAccumulated = { full ->
                                    if (!handle.cancelled.get()) {
                                        handleParsedChunk(retryParser.feedPartial(full), "b${batchIdx}r")
                                    }
                                },
                                onDone = { finalFull ->
                                    if (!handle.cancelled.get()) {
                                        handleParsedChunk(retryParser.finish(finalFull), "b${batchIdx}r")
                                    }
                                },
                                onError = { f -> retryFailure = f },
                            )
                            if (retryFailure != null) {
                                Log.w(TAG, "b$batchIdx retry failed: ${retryFailure.message}")
                            }
                        }

                        // 仍有极少数倔强条目没译对时，走单条直译（明确源语种 + 若仍回显原语则强制提示词再译一轮）
                        val stillMissing = batch.filter { it.id !in validDeliveredIds }
                        if (stillMissing.isNotEmpty() && !handle.cancelled.get()) {
                            Log.w(TAG, "b$batchIdx single-item fallback for=${stillMissing.map { it.id }}")
                            for (item in stillMissing.take(MAX_SINGLE_ITEM_FALLBACKS)) {
                                if (handle.cancelled.get()) break
                                val detectedSource = TranslateLanguage.ofCode(TranslateHelper.detectLanguageCode(item.text))
                                    ?: TranslateLanguage.AUTO
                                var singleOut: String? = null
                                if (target == TranslateLanguage.JA) {
                                    OnlineTranslateClient.chatPromptBlocking(
                                        config = onlineConfig,
                                        systemPrompt = "You are a precise translator. Output ONLY natural Japanese using hiragana, katakana, and standard Japanese kanji. Never output Chinese or explanations.",
                                        userMessage = "Translate to natural Japanese (日本語に翻訳のみ出力):\n${item.text}",
                                        stream = false,
                                        temperatureOverride = 0.0,
                                        cancelled = handle.cancelled,
                                        onConnectionOpened = { conn -> handle.connections.add(conn) },
                                        onAccumulated = {},
                                        onDone = { out -> singleOut = out.trim() },
                                        onError = { f -> Log.w(TAG, "single-ja[${item.id}] err=${f.message}") },
                                    )
                                } else {
                                    OnlineTranslateClient.translateBlocking(
                                        config = onlineConfig,
                                        text = item.text,
                                        direction = TranslateDirection(detectedSource, target),
                                        stream = false,
                                        cancelled = handle.cancelled,
                                        onConnectionOpened = { conn -> handle.connections.add(conn) },
                                        onPartial = {},
                                        onDone = { out -> singleOut = out },
                                        onError = { f -> Log.w(TAG, "single[${item.id}] err=${f.message}") },
                                    )
                                    val firstCand = singleOut?.trim().orEmpty()
                                    if (!handle.cancelled.get() &&
                                        (firstCand.isEmpty() || ScreenTranslateCodec.needsLanguageRetry(item.text, firstCand, target))
                                    ) {
                                        // 通用提示词仍原样回显（多见于带 OCR 噪点的竖排日文漫画）时，用无“原样保留”特例的强制翻译提示词再译一次
                                        val srcDesc = if (detectedSource != TranslateLanguage.AUTO) detectedSource.label else "source language"
                                        val dstDesc = when (target) {
                                            TranslateLanguage.ZH -> "Simplified Chinese (简体中文), with ZERO Japanese hiragana/katakana"
                                            TranslateLanguage.EN -> "natural English, with ZERO Chinese or Japanese characters"
                                            else -> target.label
                                        }
                                        OnlineTranslateClient.chatPromptBlocking(
                                            config = onlineConfig,
                                            systemPrompt = "You are a comic and UI OCR translator. The input snippet may contain minor OCR noise or stray punctuation. Infer its intended meaning and output ONLY the natural translation in $dstDesc. NEVER echo the input text unchanged or add commentary.",
                                            userMessage = "Translate from $srcDesc into $dstDesc:\n${item.text}",
                                            stream = false,
                                            temperatureOverride = 0.2,
                                            cancelled = handle.cancelled,
                                            onConnectionOpened = { conn -> handle.connections.add(conn) },
                                            onAccumulated = {},
                                            onDone = { out -> singleOut = TranslateHelper.cleanLlmOutput(out, item.text) },
                                            onError = { f -> Log.w(TAG, "single-force[${item.id}] err=${f.message}") },
                                        )
                                    }
                                }
                                val candidate = singleOut?.trim().orEmpty()
                                if (candidate.isNotEmpty() && !handle.cancelled.get()) {
                                    val stillBad = ScreenTranslateCodec.needsLanguageRetry(item.text, candidate, target)
                                    if (!stillBad || !fallbackTexts.containsKey(item.id)) {
                                        if (!stillBad) {
                                            validDeliveredIds.add(item.id)
                                            fallbackTexts.remove(item.id)
                                            Log.i(TAG, "single ok[${item.id}] -> '${candidate.replace('\n', ' ')}'")
                                            listener.onBlockTranslated(item.id, candidate)
                                        } else {
                                            fallbackTexts[item.id] = candidate
                                            Log.w(TAG, "single still-bad[${item.id}] -> '${candidate.replace('\n', ' ')}'")
                                        }
                                    }
                                }
                            }
                        }

                        // 兜底：若仍未通过校验但有部分译文，至少交出已有文本，不让画面留白
                        if (!handle.cancelled.get()) {
                            for (item in batch) {
                                if (item.id !in validDeliveredIds) {
                                    val salvaged = fallbackTexts.remove(item.id)
                                    if (!salvaged.isNullOrBlank()) {
                                        validDeliveredIds.add(item.id)
                                        Log.w(TAG, "salvaged[${item.id}] -> '${salvaged.replace('\n', ' ')}'")
                                        listener.onBlockTranslated(item.id, salvaged)
                                    }
                                }
                            }
                        }
                    }
                }

                if (!handle.cancelled.get() && remainingForOffline.isNotEmpty()) {
                    val doneCount = OfflineTranslation.translateBatchBlocking(
                        context = app,
                        items = remainingForOffline.map { it.id to it.text },
                        target = target,
                        cancelled = handle.cancelled,
                        onItemDone = { id, text -> listener.onBlockTranslated(id, text) },
                    )
                    if (doneCount > 0) {
                        usedOffline = true
                    } else if (lastError == null) {
                        lastError = if (onlineConfig == null) {
                            "未配置在线翻译接口，且未下载对应离线翻译模型"
                        } else {
                            "网络不可用，且未下载对应离线翻译模型"
                        }
                    }
                }

                if (!handle.cancelled.get()) {
                    val err = lastError
                    Log.i(TAG, "finish delivered=${validDeliveredIds.size}/${pending.size} err=$err usedOffline=$usedOffline")
                    if (err != null) listener.onError(err) else listener.onDone(usedOffline)
                }
            } finally {
                activeHandles.remove(reqId)
            }
        }
        return reqId
    }

    fun cancel(requestId: Int) {
        if (requestId < 0) return
        activeHandles.remove(requestId)?.cancel()
    }
}
