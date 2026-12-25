// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.translate

import android.content.Context
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.TranslateDirection
import dev.yunluo.zheguang.core.TranslateHelper
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 离线翻译状态。 */
enum class OfflineAvailability {
    READY,
    MISSING,
    DOWNLOADING,
    UNSUPPORTED_CPU,
    UNSUPPORTED_PAIR,
}

/**
 * 端侧离线翻译引擎管理器：
 * - 单线程串行执行
 * - 支持直译（en<->X）与经英文两段中转（A->en->B）
 * - 最多缓存 2 个最近使用的模型句柄（方便中转），空闲 60 秒自动释放全部 mmap 内存
 */
object OfflineTranslation {

    private const val IDLE_CLOSE_MS = 60_000L
    private const val MAX_CACHED_ENGINES = 2

    private val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "zheguang-offline-translate").apply { isDaemon = true }
    }

    private val cachedEngines = object : LinkedHashMap<String, Long>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean {
            if (size <= MAX_CACHED_ENGINES) return false
            destroyHandle(eldest.value)
            return true
        }
    }

    private var idleClose: ScheduledFuture<*>? = null

    private val nextId = AtomicInteger(1)
    @Volatile
    private var newestId = -1
    @Volatile
    private var cancelledId = -1

    fun availability(context: Context, direction: TranslateDirection?): OfflineAvailability {
        if (!OfflineTranslatorNative.load()) return OfflineAvailability.UNSUPPORTED_CPU
        if (direction == null) return OfflineAvailability.UNSUPPORTED_PAIR
        val legs = TranslateHelper.offlineLegs(direction)
        if (legs.isEmpty()) return OfflineAvailability.UNSUPPORTED_PAIR
        val specs = legs.map { TranslateModelCatalog.specFor(it) ?: return OfflineAvailability.UNSUPPORTED_PAIR }
        val downloadingId = TranslateModelDownloadManager.state.value.downloadingId
        if (specs.any { downloadingId == it.id }) return OfflineAvailability.DOWNLOADING
        if (specs.any { !TranslateModelCatalog.isInstalled(context, it) }) return OfflineAvailability.MISSING
        return OfflineAvailability.READY
    }

    fun translate(
        context: Context,
        text: String,
        direction: TranslateDirection,
        onDone: (String) -> Unit,
        onError: (String) -> Unit,
    ): Int {
        if (!OfflineTranslatorNative.load()) {
            onError("当前设备架构不支持离线翻译")
            return -1
        }
        val legs = TranslateHelper.offlineLegs(direction)
        val specs = legs.mapNotNull { TranslateModelCatalog.specFor(it) }
        if (legs.isEmpty() || specs.size != legs.size) {
            onError("离线模型暂不支持 ${direction.from.label} → ${direction.to.label}")
            return -1
        }
        val missing = specs.filterNot { TranslateModelCatalog.isInstalled(context, it) }
        if (missing.isNotEmpty()) {
            onError("需先下载离线模型：${missing.joinToString("、") { it.name }}")
            return -1
        }

        val id = nextId.getAndIncrement()
        newestId = id
        val app = context.applicationContext
        worker.execute {
            // 只翻译最新的一句：排队期间有新输入就跳过旧句
            if (id != newestId || id == cancelledId) return@execute
            idleClose?.cancel(false)
            val result = runCatching {
                val masked = TranslateHelper.maskNonTranslatable(text)
                var current = masked.masked
                for ((index, spec) in specs.withIndex()) {
                    if (index > 0 && (id != newestId || id == cancelledId)) {
                        return@runCatching null
                    }
                    val handle = engineFor(app, spec)
                    current = OfflineTranslatorNative.nativeTranslate(handle, current)
                    if (current.isEmpty()) break
                }
                if (current.isEmpty()) current
                else TranslateHelper.restoreNonTranslatable(current, masked.placeholders)
            }
            idleClose = worker.schedule({ closeAllEngines() }, IDLE_CLOSE_MS, TimeUnit.MILLISECONDS)
            if (id == cancelledId) return@execute
            result.onSuccess { translated ->
                if (translated != null && id != cancelledId) {
                    onDone(translated)
                }
            }.onFailure { err ->
                closeAllEngines()
                onError("离线翻译出错：${err.message ?: err.javaClass.simpleName}")
            }
        }
        return id
    }

    /**
     * 批量顺序翻译一组文本块（供识屏翻译离线兜底用），不走防抖抢占丢弃旧项。
     */
    fun translateBatchBlocking(
        context: Context,
        items: List<Pair<Int, String>>,
        target: dev.yunluo.zheguang.core.TranslateLanguage,
        cancelled: java.util.concurrent.atomic.AtomicBoolean,
        onItemDone: (Int, String) -> Unit,
    ): Int {
        if (!OfflineTranslatorNative.load()) return 0
        val app = context.applicationContext
        var translatedCount = 0
        val latch = java.util.concurrent.CountDownLatch(1)
        worker.execute {
            try {
                idleClose?.cancel(false)
                for ((id, text) in items) {
                    if (cancelled.get()) break
                    val detectedCode = TranslateHelper.detectLanguageCode(text)
                    val detectedLang = dev.yunluo.zheguang.core.TranslateLanguage.ofCode(detectedCode)
                        ?: dev.yunluo.zheguang.core.TranslateLanguage.EN
                    if (detectedLang == target) continue
                    val normalizedTarget = if (target == dev.yunluo.zheguang.core.TranslateLanguage.ZH_HANT) {
                        dev.yunluo.zheguang.core.TranslateLanguage.ZH
                    } else {
                        target
                    }
                    if (detectedLang == normalizedTarget) continue
                    val direction = TranslateDirection(detectedLang, normalizedTarget)
                    val legs = TranslateHelper.offlineLegs(direction)
                    val specs = legs.mapNotNull { TranslateModelCatalog.specFor(it) }
                    if (legs.isEmpty() || specs.size != legs.size) continue
                    if (specs.any { !TranslateModelCatalog.isInstalled(app, it) }) continue
                    val masked = TranslateHelper.maskNonTranslatable(text)
                    var current = masked.masked
                    val ok = runCatching {
                        for (spec in specs) {
                            if (cancelled.get()) break
                            val handle = engineFor(app, spec)
                            current = OfflineTranslatorNative.nativeTranslate(handle, current)
                            if (current.isEmpty()) break
                        }
                    }.isSuccess
                    if (ok && current.isNotBlank() && !cancelled.get()) {
                        var restored = TranslateHelper.restoreNonTranslatable(current, masked.placeholders).trim()
                        if (target == dev.yunluo.zheguang.core.TranslateLanguage.ZH_HANT) {
                            HanVariant.warm()
                            restored = HanVariant.toTraditional(restored)
                        }
                        onItemDone(id, restored)
                        translatedCount++
                    }
                }
                idleClose = worker.schedule({ closeAllEngines() }, IDLE_CLOSE_MS, TimeUnit.MILLISECONDS)
            } finally {
                latch.countDown()
            }
        }
        latch.await()
        return translatedCount
    }

    fun cancel(id: Int) {
        if (id >= 0) cancelledId = id
    }

    fun closeIfUsing(modelId: String) {
        worker.execute {
            val handle = cachedEngines.remove(modelId)
            if (handle != null) destroyHandle(handle)
        }
    }

    private fun engineFor(context: Context, spec: TranslateModelSpec): Long {
        cachedEngines[spec.id]?.let { existing ->
            if (existing != 0L) return existing
            cachedEngines.remove(spec.id)
        }
        val dir = TranslateModelCatalog.modelDir(context, spec.id)
        fun path(fileName: String): String =
            if (fileName.isEmpty()) "" else File(dir, fileName).absolutePath
        val handle = OfflineTranslatorNative.nativeCreate(
            path(spec.modelFile),
            path(spec.sourceVocabFile),
            path(spec.targetVocabFile),
            path(spec.shortlistFile),
        )
        cachedEngines[spec.id] = handle
        return handle
    }

    private fun closeAllEngines() {
        cachedEngines.values.forEach(::destroyHandle)
        cachedEngines.clear()
    }

    private fun destroyHandle(handle: Long) {
        if (handle != 0L) {
            runCatching { OfflineTranslatorNative.nativeDestroy(handle) }
        }
    }
}
