// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.math.abs

/**
 * 持久化 1-Shot 纠错记忆与上下文悔恨表：
 *
 * 底层全部逻辑（衰减、淘汰、脏条目守卫、净增益计算、纯规则重排与 TSV 序列化）统一委托给共享 C++20 核心
 * `zg::ContextualRegret`，保证桌面端与 Android 行为完全一致。
 */
class ContextualRegret private constructor(
    private val handle: Long,
) : AutoCloseable {

    private val handleLock = ReentrantReadWriteLock()

    @Volatile
    private var closed = false
    private val cleaner =
        CoreNative.registerCleaner(this, handle, CoreNative::nativeRegretDestroy)

    val nativeHandle: Long
        get() = if (closed) 0L else handle

    /** 在读锁与可达性栅栏保护下安全访问原生句柄，防止并发 close() 或 GC 提前释放。 */
    fun <R> withNativeHandle(defaultValue: R, block: (Long) -> R): R {
        val lock = handleLock.readLock()
        lock.lock()
        return try {
            if (closed) defaultValue else block(handle)
        } finally {
            lock.unlock()
            CoreNative.keepAlive(this)
        }
    }

    override fun close() {
        val lock = handleLock.writeLock()
        lock.lock()
        try {
            if (closed) return
            closed = true
            cleaner()
        } finally {
            lock.unlock()
        }
    }

    /** 记录「退格替换」强反馈：在 [context] 与输入码 [code] 下把刚上屏的 [wrongWord] 删掉并改选了 [rightWord]。 */
    fun recordBackspaceReplace(
        context: String,
        code: String,
        wrongWord: String,
        rightWord: String,
        nowSec: Long = currentUnixSec(),
    ) {
        withNativeHandle(Unit) { h ->
            CoreNative.nativeRegretRecordBackspaceReplace(
                handle = h,
                context = context,
                code = code,
                wrongWord = wrongWord,
                rightWord = rightWord,
                nowSec = nowSec,
            )
        }
    }

    /** 记录「跳过首位」温和反馈：用户未采纳首位 [skippedTop1]，主动选中了同码候选 [chosenWord]。 */
    fun recordSkipTop1(
        context: String,
        code: String,
        skippedTop1: String,
        chosenWord: String,
        nowSec: Long = currentUnixSec(),
    ) {
        withNativeHandle(Unit) { h ->
            CoreNative.nativeRegretRecordSkipTop1(
                handle = h,
                context = context,
                code = code,
                skippedTop1 = skippedTop1,
                chosenWord = chosenWord,
                nowSec = nowSec,
            )
        }
    }

    /** 用户主动点选了某个词：立刻清除该词在当前上下文与全局编码下的悔恨值（宽容复位）。 */
    fun recordIntentionalPick(
        context: String,
        code: String,
        word: String,
        nowSec: Long = currentUnixSec(),
    ) {
        withNativeHandle(Unit) { h ->
            CoreNative.nativeRegretRecordIntentionalPick(
                handle = h,
                context = context,
                code = code,
                word = word,
                nowSec = nowSec,
            )
        }
    }

    /** 删除指定词在全部上下文与编码下的悔恨/增益记录（长按删词/屏蔽词时调用）。 */
    fun removeWord(word: String): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return false
        return withNativeHandle(false) { h -> CoreNative.nativeRegretRemoveWord(h, trimmed) }
    }

    /** 计算某条候选在 `(context, code)` 下的净加减分（未涉及的编码与词严格返回 `0f`）。 */
    fun netDelta(
        context: String,
        code: String,
        word: String,
        nowSec: Long = currentUnixSec(),
    ): Float = withNativeHandle(0f) { h -> CoreNative.nativeRegretNetDelta(h, context, code, word, nowSec) }

    /** 批量构造候选表的 `extraBoosts` 映射（只含非零项）。 */
    fun buildExtraBoosts(
        context: String,
        code: String,
        candidates: Collection<String>,
        nowSec: Long = currentUnixSec(),
    ): Map<String, Float> {
        if (candidates.isEmpty() || code.isEmpty()) return emptyMap()
        val arr = candidates.toTypedArray()
        val vals = withNativeHandle(FloatArray(0)) { h ->
            CoreNative.nativeRegretBuildExtraBoosts(h, context, code, arr, nowSec)
        }
        if (vals.size < arr.size) return emptyMap()
        var out: HashMap<String, Float>? = null
        for (i in arr.indices) {
            val v = vals[i]
            if (abs(v) > 1e-4f) {
                val map = out ?: HashMap<String, Float>(4).also { out = it }
                map[arr[i]] = v
            }
        }
        return out ?: emptyMap()
    }

    /** 纯规则重排兜底（不依赖神经模型），委托共享 C++20 `ContextualRegret::rerank`。 */
    fun rerank(
        context: String,
        code: String,
        candidates: List<String>,
        nowSec: Long = currentUnixSec(),
        eligibleForReorder: ((String) -> Boolean)? = null,
        canSwapTop1: ((top: String, challenger: String, spread: Double) -> Boolean)? = null,
    ): List<String> {
        if (candidates.size < 2) return candidates
        val arr = candidates.toTypedArray()
        val eligibleFlags = eligibleForReorder?.let { pred ->
            BooleanArray(arr.size) { idx -> pred(arr[idx]) }
        }
        val swapCb = canSwapTop1?.let { fn ->
            CoreNative.RegretSwapCallback { top, challenger, spread -> fn(top, challenger, spread) }
        }
        return withNativeHandle(candidates) { h ->
            CoreNative.nativeRegretRerank(
                handle = h,
                context = context,
                code = code,
                candidates = arr,
                nowSec = nowSec,
                eligibleFlags = eligibleFlags,
                swapCallback = swapCb,
            ).asList()
        }
    }

    fun size(): Int = withNativeHandle(0) { h -> CoreNative.nativeRegretSize(h) }

    fun isEmpty(): Boolean = size() == 0

    fun clear() = withNativeHandle(Unit) { h -> CoreNative.nativeRegretClear(h) }

    /** TSV 落盘：`ctx2\tcode\tword\tregret\tboost\tlastSec`。 */
    fun toText(nowSec: Long = currentUnixSec()): String =
        withNativeHandle("") { h -> CoreNative.nativeRegretToText(h, nowSec) }

    companion object {
        const val MAX_ENTRIES = 4_000
        const val HALF_LIFE_SEC = 21.0 * 24.0 * 3600.0
        const val MAX_AGE_SEC = 90L * 24L * 3600L

        const val BACKSPACE_REGRET = 2.2
        const val BACKSPACE_BOOST = 2.2
        const val GLOBAL_BACKSPACE_REGRET = 1.4
        const val GLOBAL_BACKSPACE_BOOST = 1.4

        const val SKIP_REGRET = 0.10
        const val SKIP_BOOST = 0.35
        const val GLOBAL_SKIP_REGRET = 0.0
        const val GLOBAL_SKIP_BOOST = 0.0

        /** 跨读音或无上文场景下允许改换第 1 位的显式退格悔恨最小净差门槛。 */
        const val EXPLICIT_BACKSPACE_SWAP_THRESHOLD = 1.5

        fun empty(): ContextualRegret {
            CoreNative.ensureCharReadingsLoaded()
            return ContextualRegret(CoreNative.nativeRegretCreate())
        }

        fun parse(text: String, nowSec: Long = currentUnixSec()): ContextualRegret {
            val instance = empty()
            if (text.isNotBlank()) {
                instance.withNativeHandle(Unit) { h ->
                    CoreNative.nativeRegretParseFromText(h, text, nowSec)
                }
            }
            return instance
        }

        /** 提取最多末尾 2 个简体汉字（或末尾 ASCII 词）作为紧凑上下文键。 */
        fun extractCtx2(context: String): String {
            if (context.isBlank()) return ""
            val simp = HanVariant.toSimplified(context.trim())
            val hanTail = simp.takeLastWhile { it in '\u4E00'..'\u9FFF' }
            if (hanTail.isNotEmpty()) return hanTail.takeLast(2)
            val asciiTail = simp.takeLastWhile { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
            return asciiTail.lowercase(Locale.ROOT).takeLast(12)
        }

        private fun currentUnixSec(): Long = System.currentTimeMillis() / 1000L
    }
}
