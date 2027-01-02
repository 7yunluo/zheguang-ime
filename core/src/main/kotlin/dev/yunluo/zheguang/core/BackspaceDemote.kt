// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * 退格后临时把上次选过的首位候选词往后挪 1 位。
 *
 * 底层全部逻辑统一委托给共享 C++20 核心 `zg::demoteCandidates` 与 `zg::BackspaceDemoteTracker`。
 */
object BackspaceDemote {

    /** 连续退格重选同一组词时最多顺延几条，避免无上限累积。 */
    const val MAX_CHAIN = 5

    /** 候选后移的结果：[applied] 为真表示这一轮确实把首位候选往后挪了。 */
    data class Result<T>(val items: List<T>, val applied: Boolean)

    /**
     * 当首位候选命中 [demoted] 时，把它（连同紧跟其后的附属项，如表情）往后挪 1 位，
     * 让第一条不在 [demoted] 里的候选顶到首位；其余候选顺序不变。
     */
    fun <T> demote(
        candidates: List<T>,
        demoted: Collection<String>,
        textOf: (T) -> String,
        isAttached: (T) -> Boolean = { false },
        pinnedSecond: String? = null,
    ): Result<T> {
        if (candidates.size < 2 || demoted.isEmpty()) return Result(candidates, false)
        CoreNative.ensureLoaded()
        val texts = Array(candidates.size) { i -> textOf(candidates[i]) }
        val demotedArr = demoted.toTypedArray()
        val attachedFlags = BooleanArray(candidates.size) { i -> isAttached(candidates[i]) }
        val reorderedIdx = CoreNative.nativeDemoteCandidates(
            candidates = texts,
            demoted = demotedArr,
            attachedFlags = attachedFlags,
            pinnedSecond = pinnedSecond,
        ) ?: return Result(candidates, false)
        val out = ArrayList<T>(reorderedIdx.size)
        for (idx in reorderedIdx) {
            if (idx in candidates.indices) out.add(candidates[idx])
        }
        return Result(out, true)
    }

    /** 字符串候选表的便捷重载。 */
    fun demote(
        candidates: List<String>,
        demoted: Collection<String>,
        isAttached: (String) -> Boolean = { false },
        pinnedSecond: String? = null,
    ): Result<String> = demote(candidates, demoted, { it }, isAttached, pinnedSecond)
}

/**
 * 单次输入会话里「上屏首位词 → 退格删除 → 重打临时后移 + 1-shot 纠偏配对」的状态机。
 *
 * 状态迁移、5 秒回滚窗口、15 秒替换窗口与严格编码兼容校验均由共享 C++20 `zg::BackspaceDemoteTracker` 执行，
 * Kotlin 层只负责在 `triggeredRollback == true` 时回调 JVM 闭包 [onRollback]。
 */
class BackspaceDemoteTracker : AutoCloseable {

    /** 退格删除刚上屏误词并改选新词后产出的持久化纠错学习事件。 */
    data class ReplaceEvent(
        val context: String,
        val code: String,
        val wrongWord: String,
        val rightWord: String,
    )

    private val handle: Long = run {
        CoreNative.ensureLoaded()
        CoreNative.nativeTrackerCreate()
    }
    private val handleLock = ReentrantReadWriteLock()

    @Volatile
    private var closed = false
    private val cleaner = CoreNative.registerCleaner(this, handle, CoreNative::nativeTrackerDestroy)
    private var pendingRollback: (() -> Unit)? = null

    private inline fun <R> withHandle(defaultValue: R, block: (Long) -> R): R {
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
            pendingRollback = null
            cleaner()
        } finally {
            lock.unlock()
        }
    }

    /** 当前生效中的临时后移词表；非空时只针对这一轮重打生效。 */
    val activeDemoted: List<String>
        get() = withHandle(emptyList()) { h -> CoreNative.nativeTrackerActiveDemoted(h).asList() }

    /** 上一次以首位上屏了一个候选词；[trailing] 是同一动作里紧跟在后面的标点或空格。 */
    fun onTopCommit(word: String, trailing: String = "") {
        withHandle(Unit) { h -> CoreNative.nativeTrackerOnTopCommit(h, word, trailing) }
    }

    /**
     * 记录可原子回滚的 1 槽位上屏学习：若用户在 [ROLLBACK_WINDOW_MS]（5 秒）内立即退格删掉刚上屏的词，
     * 自动触发 [onRollback] 撤销错误写入的词对/应用词/学习词，并登记待配对的 [ReplaceEvent]。
     */
    fun onCommitWithRollback(
        word: String,
        code: String,
        context: String,
        wasTopCandidate: Boolean,
        trailing: String = "",
        nowMs: Long = System.currentTimeMillis(),
        onRollback: (() -> Unit)? = null,
    ) {
        withHandle(Unit) { h ->
            pendingRollback = if (word.isNotEmpty()) onRollback else null
            CoreNative.nativeTrackerOnCommitWithRollback(
                handle = h,
                word = word,
                code = code,
                context = context,
                wasTopCandidate = wasTopCandidate,
                trailing = trailing,
                nowMs = nowMs,
            )
        }
    }

    /** 消费挂起的「退格删错词 → 重选正确词」配对事件，可直接喂给 [ContextualRegret.recordBackspaceReplace]。 */
    fun consumeReplaceEvent(
        chosenWord: String,
        code: String,
        context: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): ReplaceEvent? {
        val raw = withHandle<Array<String>?>(null) { h ->
            CoreNative.nativeTrackerConsumeReplaceEvent(
                handle = h,
                chosenWord = chosenWord,
                code = code,
                context = context,
                nowMs = nowMs,
            )
        } ?: return null
        if (raw.size < 4) return null
        return ReplaceEvent(
            context = raw[0],
            code = raw[1],
            wrongWord = raw[2],
            rightWord = raw[3],
        )
    }

    /** 同一动作里紧跟在首位词后面自动补上的尾巴（如英文补空格、标点顺带落屏）。 */
    fun appendTrailing(text: String) {
        if (text.isEmpty()) return
        withHandle(Unit) { h -> CoreNative.nativeTrackerAppendTrailing(h, text) }
    }

    /** 非首位候选上屏、直接插字、联想/短语上屏：本轮重打已结束，清空全部临时状态。 */
    fun onNonTopCommit() {
        withHandle(Unit) { h ->
            pendingRollback = null
            CoreNative.nativeTrackerOnNonTopCommit(h)
        }
    }

    /** 开始或继续新的组字输入：不再等退格刚上屏的词，但保留已经触发的临时后移与待配对纠错记录。 */
    fun onComposingInput() {
        withHandle(Unit) { h ->
            pendingRollback = null
            CoreNative.nativeTrackerOnComposingInput(h)
        }
    }

    /** 只放下对刚上屏词的退格监听，不动已经触发的临时后移。 */
    fun clearPending() {
        withHandle(Unit) { h ->
            pendingRollback = null
            CoreNative.nativeTrackerClearPending(h)
        }
    }

    /** 编辑器里刚删掉了一段确切文字（单次退格、重出候选删字、左滑连删都走这里）。 */
    fun onBackspaceDeleted(deletedText: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (deletedText.isEmpty()) return false
        var cbToInvoke: (() -> Unit)? = null
        val bits = withHandle(0) { h ->
            val b = CoreNative.nativeTrackerOnBackspaceDeleted(h, deletedText, nowMs)
            if ((b and 2) != 0) {
                cbToInvoke = pendingRollback
                pendingRollback = null
            }
            b
        }
        cbToInvoke?.invoke()
        return (bits and 1) != 0
    }

    /** 编辑器不给周围文本时的退格兜底：按码点个数从末尾往回扣。 */
    fun onBackspaceChars(count: Int = 1, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (count <= 0) return false
        var cbToInvoke: (() -> Unit)? = null
        val bits = withHandle(0) { h ->
            val b = CoreNative.nativeTrackerOnBackspaceChars(h, count, nowMs)
            if ((b and 2) != 0) {
                cbToInvoke = pendingRollback
                pendingRollback = null
            }
            b
        }
        cbToInvoke?.invoke()
        return (bits and 1) != 0
    }

    /** 整词删除（如桌面端 Ctrl+Backspace）：直接把刚上屏的首位词整条视作已退掉。 */
    fun onBackspaceWholeWord(nowMs: Long = System.currentTimeMillis()): Boolean {
        var cbToInvoke: (() -> Unit)? = null
        val bits = withHandle(0) { h ->
            val b = CoreNative.nativeTrackerOnBackspaceWholeWord(h, nowMs)
            if ((b and 2) != 0) {
                cbToInvoke = pendingRollback
                pendingRollback = null
            }
            b
        }
        cbToInvoke?.invoke()
        return (bits and 1) != 0
    }

    /** 给这一轮候选应用临时后移，并记下本轮是否真的触发了调位。 */
    fun apply(
        candidates: List<String>,
        isAttached: (String) -> Boolean = { false },
        pinnedSecond: String? = null,
        extraDemoted: String? = null,
    ): List<String> {
        val primary = BackspaceDemote.demote(candidates, activeDemoted, isAttached, pinnedSecond)
        withHandle(Unit) { h -> CoreNative.nativeTrackerSetApplied(h, primary.applied) }
        if (primary.applied || extraDemoted.isNullOrEmpty()) return primary.items
        return BackspaceDemote.demote(candidates, listOf(extraDemoted), isAttached, pinnedSecond).items
    }

    /** 只按当前临时后移规则重排候选，不改动内部状态（供全部候选面板对齐顺序用）。 */
    fun preview(
        candidates: List<String>,
        isAttached: (String) -> Boolean = { false },
        pinnedSecond: String? = null,
        extraDemoted: String? = null,
    ): List<String> {
        val primary = BackspaceDemote.demote(candidates, activeDemoted, isAttached, pinnedSecond)
        if (primary.applied || extraDemoted.isNullOrEmpty()) return primary.items
        return BackspaceDemote.demote(candidates, listOf(extraDemoted), isAttached, pinnedSecond).items
    }

    /** 清空全部状态（切输入法、换输入框、收键盘、手动挪光标时调）。 */
    fun reset() {
        withHandle(Unit) { h ->
            pendingRollback = null
            CoreNative.nativeTrackerReset(h)
        }
    }

    companion object {
        /** 刚上屏后允许自动回滚误学习记录的时间窗口（5 秒）。 */
        const val ROLLBACK_WINDOW_MS = 5_000L

        /** 退格删除误词后等待用户重选新词以写入持久悔恨表的时间窗口（15 秒）。 */
        const val REPLACE_WINDOW_MS = 15_000L
    }
}
