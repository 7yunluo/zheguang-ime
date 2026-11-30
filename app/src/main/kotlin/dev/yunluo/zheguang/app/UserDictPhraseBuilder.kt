// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import android.util.Log
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserDictSync
import dev.yunluo.zheguang.rimengine.RimePhraseTable
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 词库改完后在后台把 rime 的自定义短语表建好。
 *
 * 只生成文件、不建会话：几十万条词的重建摊到这里，打字时 setCustomPhrases 只剩重载会话。
 */
internal object UserDictPhraseBuilder : UserDictSync.Handler {

    private const val TAG = "ZheGuangPhrase"

    /** 攒了几次请求；合并成一次重建就够。 */
    private val requested = AtomicInteger(0)

    private val running = AtomicBoolean(false)

    /** 已完成的重建次数；回调必须等到请求之后启动并完成一次重建。 */
    private val builtGeneration = AtomicInteger(0)

    /** 已启动的重建次数；用来区分请求之前已经在跑的旧 build。 */
    private val buildStartGeneration = AtomicInteger(0)

    /** 连续重建失败次数；短时间重试几次后放弃本轮回调。 */
    private val buildFailures = AtomicInteger(0)

    private class PendingCallback(
        val startGeneration: Int,
        val builtGeneration: Int,
        val action: () -> Unit,
    )

    /** 等这次重建完成后要执行的回调（例如清空学习词后重载会话）。 */
    private val doneCallbacks = CopyOnWriteArrayList<PendingCallback>()

    @Volatile
    private var context: Context? = null

    /** 装上实现；应用入口与输入法服务各装一次，装同一个对象没副作用。 */
    fun install(context: Context) {
        this.context = context.applicationContext
        UserDictSync.install(this)
        RimeLearnedReset.install(context)
    }

    override fun request() = request(null)

    override fun request(onDone: (() -> Unit)?) {
        if (context == null) {
            onDone?.invoke()
            return
        }
        if (onDone != null) {
            doneCallbacks.add(
                PendingCallback(buildStartGeneration.get(), builtGeneration.get(), onDone),
            )
        }
        requested.incrementAndGet()
        start()
    }

    private fun start() {
        if (!running.compareAndSet(false, true)) return
        UserDictSync.notifyRebuild(true)
        Thread({ drain() }, "zheguang-phrase").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** 一直重建到没有新请求为止，跑的过程中来的请求不会丢。 */
    private fun drain() {
        try {
            while (true) {
                var failed = false
                while (requested.getAndSet(0) > 0) {
                    val current = context
                    if (current == null) {
                        requested.set(0)
                        failed = true
                        break
                    }
                    buildStartGeneration.incrementAndGet()
                    val result = runCatching { build(current) }
                    if (result.isSuccess) {
                        buildFailures.set(0)
                        builtGeneration.incrementAndGet()
                    } else {
                        failed = true
                        Log.w(TAG, "重建自定义短语表失败", result.exceptionOrNull())
                    }
                }
                if (failed) {
                    // 重建失败时重试几次；仍失败才放弃本轮回调，避免 reset 先于新表生效
                    if (buildFailures.incrementAndGet() <= 2) {
                        runCatching { Thread.sleep(3_000) }
                        requested.incrementAndGet()
                    } else {
                        buildFailures.set(0)
                        doneCallbacks.clear()
                        Log.w(TAG, "重建自定义短语表连续失败，放弃本轮完成回调")
                    }
                    break
                }
                val started = buildStartGeneration.get()
                val built = builtGeneration.get()
                val ready = doneCallbacks.filter {
                    it.startGeneration < started && it.builtGeneration < built
                }
                if (ready.isEmpty()) {
                    if (requested.get() > 0) continue
                    break
                }
                for (callback in ready) {
                    doneCallbacks.remove(callback)
                    runCatching { callback.action() }
                        .onFailure { Log.w(TAG, "短语表完成回调失败", it) }
                }
            }
        } finally {
            running.set(false)
            // 还有请求就接着跑，否则这一轮算结束
            if (requested.get() > 0 || doneCallbacks.isNotEmpty()) {
                start()
            } else {
                UserDictSync.notifyRebuild(false)
            }
        }
    }

    /** 只建当前方案那一份表，其余方案切过去时按需补，省得改一条词就写五份。 */
    private fun build(context: Context): Boolean {
        val repository = UserDictRepository.shared(File(context.filesDir, "userdict"))
        val schema = RimeBoot.schema(context)
        // 粤拼方案里没有自定义短语翻译器，建出来也是空表
        if (schema == "zheguang_jyutping") return true
        val started = System.currentTimeMillis()
        // 静态层没变时直接按指纹跳过，真要写盘时流式归并写出、不在堆里拼大字符串
        val wrote = RimePhraseTable.buildStreaming(context, schema, repository.staticVersion()) { emit ->
            repository.forEachStaticEntry(emit)
        }
        ZgTrace.on("userdict") {
            "后台重建短语表 $schema 写入=$wrote ${System.currentTimeMillis() - started}ms"
        }
        return true
    }
}
