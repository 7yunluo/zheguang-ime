// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 退格后临时把上次选过的首位候选词往后挪 1 位。
 *
 * 用户打字快、直接空格/点首位上屏却不是想要的词时，退格重打会把刚退掉的首位词让给下一条候选，
 * 下一次正常上屏、切换输入法或换输入框就自动失效，不改词频也不落盘。
 */
object BackspaceDemote {

    /** 连续退格重选同一组词时最多顺延几条，避免无上限累积。 */
    const val MAX_CHAIN = 5

    /** 候选后移的结果：[applied] 为真表示这一轮确实把首位候选往后挪了。 */
    data class Result<T>(val items: List<T>, val applied: Boolean)

    /**
     * 当首位候选命中 [demoted] 时，把它（连同紧跟其后的附属项，如表情）往后挪 1 位，
     * 让第一条不在 [demoted] 里的候选顶到首位；其余候选顺序不变。
     *
     * [pinnedSecond] 是固定摆在第二位的注入项（如快速打符号的 `←`）：
     * 调整时会先摘出来再放回第二位，不会让符号被顶到首位。
     */
    fun <T> demote(
        candidates: List<T>,
        demoted: Collection<String>,
        textOf: (T) -> String,
        isAttached: (T) -> Boolean = { false },
        pinnedSecond: String? = null,
    ): Result<T> {
        if (candidates.size < 2 || demoted.isEmpty()) return Result(candidates, false)
        val hasPinnedSecond = pinnedSecond != null && textOf(candidates[1]) == pinnedSecond
        val pinnedItem: T? = if (hasPinnedSecond) candidates[1] else null
        val working: List<T> = if (hasPinnedSecond) {
            if (candidates.size < 3) return Result(candidates, false)
            ArrayList<T>(candidates.size - 1).apply {
                add(candidates[0])
                addAll(candidates.subList(2, candidates.size))
            }
        } else {
            candidates
        }
        val demotedSet = if (demoted is Set<String>) demoted else demoted.toHashSet()
        // 把「主候选 + 紧跟在后面的表情」划成一个整体，避免表情脱离原词或被顶到首位
        val units = groupUnits(working, isAttached)
        if (units.size < 2) return Result(candidates, false)
        val headAnchor = textOf(units[0][0])
        if (headAnchor !in demotedSet) return Result(candidates, false)
        // 找到第一个没被退格后移且可替补首位的候选单元，把它提到首位，前面的退格词整体退后 1 位
        val headHanLen = pureHanLength(headAnchor)
        var nextIndex = -1
        var crossedShorterHan = false
        for (index in 1 until units.size) {
            val candidateItem = units[index][0]
            val candidateText = textOf(candidateItem)
            if (headHanLen > 0) {
                val candHanLen = pureHanLength(candidateText)
                if (candHanLen > 0) {
                    if (candHanLen != headHanLen) {
                        if (candHanLen < headHanLen) {
                            crossedShorterHan = true
                        }
                        continue
                    }
                } else if (crossedShorterHan || isAttached(candidateItem)) {
                    continue
                }
            }
            if (candidateText !in demotedSet) {
                nextIndex = index
                break
            }
        }
        if (nextIndex < 0) return Result(candidates, false)
        val reordered = ArrayList<T>(candidates.size)
        reordered.addAll(units[nextIndex])
        for (index in 0 until nextIndex) {
            reordered.addAll(units[index])
        }
        for (index in nextIndex + 1 until units.size) {
            reordered.addAll(units[index])
        }
        if (pinnedItem != null) {
            reordered.add(minOf(1, reordered.size), pinnedItem)
        }
        return Result(reordered, true)
    }

    /** 字符串候选表的便捷重载。 */
    fun demote(
        candidates: List<String>,
        demoted: Collection<String>,
        isAttached: (String) -> Boolean = { false },
        pinnedSecond: String? = null,
    ): Result<String> = demote(candidates, demoted, { it }, isAttached, pinnedSecond)

    private fun <T> groupUnits(
        items: List<T>,
        isAttached: (T) -> Boolean,
    ): List<List<T>> {
        val units = ArrayList<MutableList<T>>(items.size)
        for (item in items) {
            if (isAttached(item) && units.isNotEmpty()) {
                units.last().add(item)
            } else {
                units.add(ArrayList<T>(2).apply { add(item) })
            }
        }
        return units
    }

    private fun isHanCodePoint(cp: Int): Boolean =
        cp in 0x4E00..0x9FFF ||
            cp in 0x3400..0x4DBF ||
            cp in 0xF900..0xFAFF ||
            cp in 0x20000..0x2FA1F ||
            cp in 0x30000..0x3FFFF

    private fun pureHanLength(text: String): Int {
        if (text.isEmpty()) return 0
        var count = 0
        var index = 0
        while (index < text.length) {
            val cp = Character.codePointAt(text, index)
            if (!isHanCodePoint(cp)) return 0
            count++
            index += Character.charCount(cp)
        }
        return count
    }
}

/**
 * 单次输入会话里「上屏首位词 → 退格删除 → 重打临时后移」的状态机。
 *
 * 只驻留内存，不写盘、不改词频；下一次正常上屏、切换输入模式或离开输入框即清空。
 */
class BackspaceDemoteTracker {

    /** 最近一次已上屏但可回滚学习的 1 槽位记录。 */
    data class PendingLearningCommit(
        val word: String,
        val code: String,
        val context: String,
        val wasTopCandidate: Boolean,
        val committedAtMs: Long,
        var remaining: String,
        var trailing: String,
        var rolledBack: Boolean = false,
        val onRollback: (() -> Unit)? = null,
    )

    /** 退格删除刚上屏误词并改选新词后产出的持久化纠错学习事件。 */
    data class ReplaceEvent(
        val context: String,
        val code: String,
        val wrongWord: String,
        val rightWord: String,
    )

    private class DeletedMistake(
        val context: String,
        val code: String,
        val wrongWord: String,
        val deletedAtMs: Long,
    )

    private class Pending(
        val word: String,
        var remaining: String,
        var trailing: String,
        var deleted: String,
        val priorDemoted: List<String>,
    )

    private var pending: Pending? = null
    private var pendingLearning: PendingLearningCommit? = null
    private var lastDeletedMistake: DeletedMistake? = null
    private var demoted: List<String> = emptyList()
    private var appliedInComposition = false

    /** 当前生效中的临时后移词表；非空时只针对这一轮重打生效。 */
    val activeDemoted: List<String> get() = demoted

    /** 上一次以首位上屏了一个候选词；[trailing] 是同一动作里紧跟在后面的标点或空格。 */
    fun onTopCommit(word: String, trailing: String = "") {
        val chain = if (appliedInComposition) demoted else emptyList()
        demoted = emptyList()
        appliedInComposition = false
        pending = if (word.isNotEmpty()) {
            Pending(
                word = word,
                remaining = word,
                trailing = trailing,
                deleted = "",
                priorDemoted = chain,
            )
        } else {
            null
        }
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
        if (wasTopCandidate) {
            onTopCommit(word, trailing)
        } else {
            onNonTopCommit()
        }
        pendingLearning = if (word.isNotEmpty()) {
            PendingLearningCommit(
                word = word,
                code = code,
                context = context,
                wasTopCandidate = wasTopCandidate,
                committedAtMs = nowMs,
                remaining = word,
                trailing = trailing,
                onRollback = onRollback,
            )
        } else {
            null
        }
    }

    /**
     * 消费挂起的「退格删错词 → 重选正确词」配对事件，可直接喂给 [ContextualRegret.recordBackspaceReplace]。
     */
    fun consumeReplaceEvent(
        chosenWord: String,
        code: String,
        context: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): ReplaceEvent? {
        val mistake = lastDeletedMistake ?: return null
        lastDeletedMistake = null
        if (chosenWord.isEmpty() || chosenWord == mistake.wrongWord) return null
        if (nowMs >= mistake.deletedAtMs && nowMs - mistake.deletedAtMs > REPLACE_WINDOW_MS) return null
        val effectiveCode = code.ifEmpty { mistake.code }
        if (mistake.code.isNotEmpty() && code.isNotEmpty() && !codesCompatible(mistake.code, code)) {
            return null
        }
        val effectiveCtx = mistake.context.ifEmpty { context }
        return ReplaceEvent(
            context = effectiveCtx,
            code = effectiveCode,
            wrongWord = mistake.wrongWord,
            rightWord = chosenWord,
        )
    }

    /** 同一动作里紧跟在首位词后面自动补上的尾巴（如英文补空格、标点顺带落屏）。 */
    fun appendTrailing(text: String) {
        if (text.isEmpty()) return
        pending?.let { it.trailing += text }
        pendingLearning?.let { it.trailing += text }
    }

    /** 非首位候选上屏、直接插字、联想/短语上屏：本轮重打已结束，清空全部临时状态。 */
    fun onNonTopCommit() {
        pending = null
        pendingLearning = null
        demoted = emptyList()
        appliedInComposition = false
    }

    /** 开始或继续新的组字输入：不再等退格刚上屏的词，但保留已经触发的临时后移与待配对纠错记录。 */
    fun onComposingInput() {
        pending = null
        pendingLearning = null
        appliedInComposition = false
    }

    /** 只放下对刚上屏词的退格监听，不动已经触发的临时后移。 */
    fun clearPending() {
        pending = null
        pendingLearning = null
    }

    /**
     * 编辑器里刚删掉了一段确切文字（单次退格、重出候选删字、左滑连删都走这里）。
     *
     * @return 是否命中了刚上屏首位词本身（只删掉末尾标点/空格、或删的是别处文字时返回 false）
     */
    fun onBackspaceDeleted(deletedText: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (deletedText.isEmpty()) return false
        advancePendingLearningDelete(deletedText, nowMs)
        val current = pending ?: return false
        var tail = deletedText
        // 先扣掉紧跟在首位词后面的尾巴（标点 / 空格）
        while (current.trailing.isNotEmpty() && tail.isNotEmpty()) {
            when {
                current.trailing.endsWith(tail) -> {
                    current.trailing = current.trailing.dropLast(tail.length)
                    tail = ""
                }
                tail.endsWith(current.trailing) -> {
                    tail = tail.dropLast(current.trailing.length)
                    current.trailing = ""
                }
                else -> {
                    pending = null
                    return false
                }
            }
        }
        if (tail.isEmpty()) return false
        // 再扣词本身：允许单字逐删，也允许左滑连删一次删掉整词或连带前面几个字
        when {
            current.remaining.endsWith(tail) -> {
                current.remaining = current.remaining.dropLast(tail.length)
                current.deleted = tail + current.deleted
            }
            tail.endsWith(current.remaining) -> {
                current.deleted = current.remaining + current.deleted
                current.remaining = ""
            }
            else -> {
                pending = null
                return false
            }
        }
        activateFrom(current)
        return true
    }

    /**
     * 编辑器不给周围文本时的退格兜底：按码点个数从末尾往回扣。
     *
     * @return 是否扣到了刚上屏首位词本身
     */
    fun onBackspaceChars(count: Int = 1, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (count <= 0) return false
        advancePendingLearningChars(count, nowMs)
        val current = pending ?: return false
        var left = count
        if (current.trailing.isNotEmpty()) {
            val (rest, removed) = dropLastCodePoints(current.trailing, left)
            current.trailing = rest
            left -= removed
        }
        if (left <= 0) return false
        val (rest, removedText) = takeDroppedLastCodePoints(current.remaining, left)
        if (removedText.isEmpty()) return false
        current.remaining = rest
        current.deleted = removedText + current.deleted
        activateFrom(current)
        return true
    }

    /** 整词删除（如桌面端 Ctrl+Backspace）：直接把刚上屏的首位词整条视作已退掉。 */
    fun onBackspaceWholeWord(nowMs: Long = System.currentTimeMillis()): Boolean {
        pendingLearning?.let { pl ->
            triggerRollbackAndMistake(pl, nowMs)
            pendingLearning = null
        }
        val current = pending ?: return false
        current.trailing = ""
        current.deleted = current.remaining + current.deleted
        current.remaining = ""
        activateFrom(current)
        return true
    }

    /**
     * 给这一轮候选应用临时后移，并记下本轮是否真的触发了调位。
     *
     * [extraDemoted] 用于退格逐字重出候选时，把当前正重放的那一个单字也临时后移；
     * 它不参与「连续首位失误」的链式顺延，以免把单字污染到下一轮整词上。
     */
    fun apply(
        candidates: List<String>,
        isAttached: (String) -> Boolean = { false },
        pinnedSecond: String? = null,
        extraDemoted: String? = null,
    ): List<String> {
        val primary = BackspaceDemote.demote(candidates, demoted, isAttached, pinnedSecond)
        appliedInComposition = primary.applied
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
        val primary = BackspaceDemote.demote(candidates, demoted, isAttached, pinnedSecond)
        if (primary.applied || extraDemoted.isNullOrEmpty()) return primary.items
        return BackspaceDemote.demote(candidates, listOf(extraDemoted), isAttached, pinnedSecond).items
    }

    /** 清空全部状态（切输入法、换输入框、收键盘、手动挪光标时调）。 */
    fun reset() {
        pending = null
        pendingLearning = null
        lastDeletedMistake = null
        demoted = emptyList()
        appliedInComposition = false
    }

    private fun advancePendingLearningDelete(deletedText: String, nowMs: Long) {
        val pl = pendingLearning ?: return
        var tail = deletedText
        while (pl.trailing.isNotEmpty() && tail.isNotEmpty()) {
            when {
                pl.trailing.endsWith(tail) -> {
                    pl.trailing = pl.trailing.dropLast(tail.length)
                    tail = ""
                }
                tail.endsWith(pl.trailing) -> {
                    tail = tail.dropLast(pl.trailing.length)
                    pl.trailing = ""
                }
                else -> {
                    pendingLearning = null
                    return
                }
            }
        }
        if (tail.isEmpty()) return
        when {
            pl.remaining.endsWith(tail) -> pl.remaining = pl.remaining.dropLast(tail.length)
            tail.endsWith(pl.remaining) -> pl.remaining = ""
            else -> {
                pendingLearning = null
                return
            }
        }
        if (pl.remaining.isEmpty()) {
            triggerRollbackAndMistake(pl, nowMs)
            pendingLearning = null
        }
    }

    private fun advancePendingLearningChars(count: Int, nowMs: Long) {
        val pl = pendingLearning ?: return
        var left = count
        if (pl.trailing.isNotEmpty()) {
            val (rest, removed) = dropLastCodePoints(pl.trailing, left)
            pl.trailing = rest
            left -= removed
        }
        if (left <= 0) return
        val (rest, removedText) = takeDroppedLastCodePoints(pl.remaining, left)
        if (removedText.isEmpty()) return
        pl.remaining = rest
        if (pl.remaining.isEmpty()) {
            triggerRollbackAndMistake(pl, nowMs)
            pendingLearning = null
        }
    }

    private fun triggerRollbackAndMistake(pl: PendingLearningCommit, nowMs: Long) {
        if (!pl.rolledBack && (nowMs < pl.committedAtMs || nowMs - pl.committedAtMs <= ROLLBACK_WINDOW_MS)) {
            pl.rolledBack = true
            pl.onRollback?.invoke()
        }
        if (pl.wasTopCandidate) {
            lastDeletedMistake = DeletedMistake(
                context = pl.context,
                code = pl.code,
                wrongWord = pl.word,
                deletedAtMs = nowMs,
            )
        }
    }

    private fun codesCompatible(a: String, b: String): Boolean {
        val ca = a.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == ';' }
        val cb = b.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == ';' }
        if (ca.isEmpty() || cb.isEmpty()) return true
        return ca == cb || ca.endsWith(cb) || cb.endsWith(ca)
    }

    companion object {
        /** 刚上屏后允许自动回滚误学习记录的时间窗口（5 秒）。 */
        const val ROLLBACK_WINDOW_MS = 5_000L

        /** 退格删除误词后等待用户重选新词以写入持久悔恨表的时间窗口（15 秒）。 */
        const val REPLACE_WINDOW_MS = 15_000L
    }

    private fun activateFrom(current: Pending) {
        appliedInComposition = false
        if (current.remaining.isEmpty()) {
            demoted = appendUnique(current.priorDemoted, current.word)
            pending = null
        } else if (current.deleted.isNotEmpty()) {
            demoted = listOf(current.deleted)
        }
    }

    private fun appendUnique(base: List<String>, word: String): List<String> {
        val result = ArrayList<String>(base.size + 1)
        for (item in base) {
            if (item != word) result.add(item)
        }
        result.add(word)
        return if (result.size > BackspaceDemote.MAX_CHAIN) {
            result.subList(result.size - BackspaceDemote.MAX_CHAIN, result.size).toList()
        } else {
            result
        }
    }

    private fun dropLastCodePoints(text: String, count: Int): Pair<String, Int> {
        var end = text.length
        var dropped = 0
        while (end > 0 && dropped < count) {
            val cp = Character.codePointBefore(text, end)
            end -= Character.charCount(cp)
            dropped++
        }
        return text.substring(0, end) to dropped
    }

    private fun takeDroppedLastCodePoints(text: String, count: Int): Pair<String, String> {
        var end = text.length
        var dropped = 0
        while (end > 0 && dropped < count) {
            val cp = Character.codePointBefore(text, end)
            end -= Character.charCount(cp)
            dropped++
        }
        return text.substring(0, end) to text.substring(end)
    }
}
