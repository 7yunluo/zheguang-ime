// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.translate

import android.content.Context
import dev.yunluo.zheguang.core.OnlineTranslateProvider
import dev.yunluo.zheguang.core.TranslateDirection
import dev.yunluo.zheguang.core.TranslateEngineMode
import dev.yunluo.zheguang.core.TranslateHelper
import dev.yunluo.zheguang.core.TranslateLanguage
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 一次翻译调用的运行参数。 */
data class TranslateSessionConfig(
    val mode: TranslateEngineMode,
    val source: TranslateLanguage,
    val target: TranslateLanguage,
    val nativeLanguage: TranslateLanguage = TranslateLanguage.ZH,
    val onlineFallbackToOffline: Boolean = true,
    val onlineProvider: OnlineTranslateProvider = OnlineTranslateProvider.DEFAULT,
    val onlineApiKey: String = "",
    val onlineBaseUrl: String = OnlineTranslateProvider.DEFAULT.defaultUrl,
    val onlineModel: String = OnlineTranslateProvider.DEFAULT.defaultModel,
    val itsAppId: String = "",
    val itsSecret: String = "",
) {
    fun toOnlineConfig(): OnlineTranslateConfig = OnlineTranslateConfig(
        provider = onlineProvider,
        apiKey = onlineApiKey,
        baseUrl = onlineBaseUrl,
        model = onlineModel,
        itsAppId = itsAppId,
        itsSecret = itsSecret,
    )
}

/** 统一翻译回调（在后台线程调用）。 */
interface TranslateListener {
    fun onPartial(text: String)
    fun onDone(text: String, usedOffline: Boolean)
    fun onError(message: String)
}

/** 统一翻译引擎：根据用户设置调度离线（默认）或在线翻译。 */
object TranslateEngine {

    private const val MAX_CHARS = 1000

    private val onlinePool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "zheguang-online-translate").apply { isDaemon = true }
    }

    private val nextRequestId = AtomicInteger(1)
    private val activeHandles = ConcurrentHashMap<Int, RequestHandle>()

    private class RequestHandle(
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        @Volatile var offlineId: Int = -1,
        @Volatile var connection: HttpURLConnection? = null,
    ) {
        fun cancel() {
            cancelled.set(true)
            if (offlineId >= 0) OfflineTranslation.cancel(offlineId)
            runCatching { connection?.disconnect() }
        }
    }

    fun translate(
        context: Context,
        text: String,
        config: TranslateSessionConfig,
        listener: TranslateListener,
    ): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            listener.onDone("", usedOffline = config.mode == TranslateEngineMode.OFFLINE)
            return -1
        }
        if (trimmed.codePointCount(0, trimmed.length) > MAX_CHARS) {
            listener.onError("字数过多（超过 $MAX_CHARS 字），请分段翻译")
            return -1
        }
        if (TranslateHelper.shouldSkipTranslation(trimmed)) {
            listener.onDone(trimmed, usedOffline = config.mode == TranslateEngineMode.OFFLINE)
            return -1
        }
        val direction = TranslateHelper.resolveDirection(
            text = trimmed,
            source = config.source,
            target = config.target,
            nativeLang = config.nativeLanguage,
        )
        if (direction == null) {
            listener.onDone(trimmed, usedOffline = config.mode == TranslateEngineMode.OFFLINE)
            return -1
        }

        val reqId = nextRequestId.getAndIncrement()
        val handle = RequestHandle()
        activeHandles[reqId] = handle

        if (config.mode == TranslateEngineMode.OFFLINE) {
            runOffline(context.applicationContext, reqId, handle, trimmed, direction, listener)
            return reqId
        }

        val onlineConfig = config.toOnlineConfig()
        val app = context.applicationContext
        onlinePool.execute {
            if (handle.cancelled.get()) {
                activeHandles.remove(reqId)
                return@execute
            }
            OnlineTranslateClient.translateBlocking(
                config = onlineConfig,
                text = trimmed,
                direction = direction,
                stream = true,
                cancelled = handle.cancelled,
                onConnectionOpened = { conn -> handle.connection = conn },
                onPartial = { partial ->
                    if (!handle.cancelled.get()) listener.onPartial(partial)
                },
                onDone = { out ->
                    activeHandles.remove(reqId)
                    if (!handle.cancelled.get()) listener.onDone(out, usedOffline = false)
                },
                onError = { failure ->
                    if (handle.cancelled.get()) {
                        activeHandles.remove(reqId)
                        return@translateBlocking
                    }
                    val canFallback = config.onlineFallbackToOffline &&
                        failure.canFallbackOffline &&
                        OfflineTranslation.availability(app, direction) == OfflineAvailability.READY
                    if (canFallback) {
                        runOffline(app, reqId, handle, trimmed, direction, listener)
                    } else {
                        activeHandles.remove(reqId)
                        listener.onError(failure.message)
                    }
                },
            )
        }
        return reqId
    }

    private fun runOffline(
        context: Context,
        reqId: Int,
        handle: RequestHandle,
        text: String,
        direction: TranslateDirection,
        listener: TranslateListener,
    ) {
        val offlineId = OfflineTranslation.translate(
            context = context,
            text = text,
            direction = direction,
            onDone = { out ->
                activeHandles.remove(reqId)
                if (!handle.cancelled.get()) {
                    if (out.isBlank()) listener.onError("离线翻译没有返回结果")
                    else listener.onDone(out.trim(), usedOffline = true)
                }
            },
            onError = { msg ->
                activeHandles.remove(reqId)
                if (!handle.cancelled.get()) listener.onError(msg)
            },
        )
        handle.offlineId = offlineId
        if (offlineId < 0) activeHandles.remove(reqId)
    }

    fun cancel(requestId: Int) {
        if (requestId < 0) return
        activeHandles.remove(requestId)?.cancel()
    }
}
