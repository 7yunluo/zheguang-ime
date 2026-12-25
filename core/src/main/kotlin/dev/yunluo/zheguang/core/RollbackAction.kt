// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 可由单次退格或候选栏 `[↩ 撤销]` 胶囊一步回退的智能输入动作。
 */
sealed interface RollbackAction {
    val createdAtMs: Long

    /** 候选栏撤销胶囊的短文案。 */
    val pillLabel: String

    /** 按一下退格键是否可以直接回退该动作。 */
    val supportsBackspaceRollback: Boolean

    /** 是否适合在候选栏上展示可见的 `[↩ 撤销]` 胶囊。 */
    val showUndoPill: Boolean

    /** 退格上滑清空了整个输入框。 */
    data class QuickClear(
        val beforeCursor: String,
        val afterCursor: String = "",
        override val createdAtMs: Long,
    ) : RollbackAction {
        override val pillLabel: String = "撤销清空"
        override val supportsBackspaceRollback: Boolean = false
        override val showUndoPill: Boolean = true
    }

    /** 退格左滑快速连删了一段内容。 */
    data class FastDelete(
        val deletedText: String,
        override val createdAtMs: Long,
    ) : RollbackAction {
        override val pillLabel: String = "撤销删除"
        override val supportsBackspaceRollback: Boolean = false
        override val showUndoPill: Boolean = true
    }

    /** 点击「猜你想打」上屏了一整句：单次退格可撤掉整句并还原原组字编码。 */
    data class SentenceGuessCommit(
        val committedText: String,
        val originalComposing: String,
        override val createdAtMs: Long,
    ) : RollbackAction {
        override val pillLabel: String = "撤销预测"
        override val supportsBackspaceRollback: Boolean = true
        override val showUndoPill: Boolean = true
    }

    /** 盘古之白自动插入了中英/数字空格：单次退格只撤回自动空格，不删掉刚打出的词。 */
    data class AutoSpace(
        val committedWord: String,
        val leadingSpaceAdded: Boolean,
        val trailingSpaceAdded: Boolean = false,
        override val createdAtMs: Long,
    ) : RollbackAction {
        override val pillLabel: String = "撤销空格"
        override val supportsBackspaceRollback: Boolean = true
        override val showUndoPill: Boolean = false
    }

    /** 英文双击空格自动转为 `". "`：单次退格还原为两个空格 `"  "`。 */
    data class DoubleSpacePeriod(
        val replacement: String = ". ",
        val originalSpaces: String = "  ",
        override val createdAtMs: Long,
    ) : RollbackAction {
        override val pillLabel: String = "撤销句号"
        override val supportsBackspaceRollback: Boolean = true
        override val showUndoPill: Boolean = false
    }

    /** 智能标点改写（半角保留、自动配对或空格收回）：单次退格可还原为原始标点或成对删掉。 */
    data class AutoPunct(
        val committedText: String,
        val originalText: String,
        val autoPairedClose: Char? = null,
        val retractedSpace: Boolean = false,
        override val createdAtMs: Long,
    ) : RollbackAction {
        override val pillLabel: String = "撤销标点"
        override val supportsBackspaceRollback: Boolean = true
        override val showUndoPill: Boolean = false
    }

    /** 滑行输入自动上屏了一个词：单次退格或点撤销胶囊可整词撤回（含前导空格）。 */
    data class GlideCommit(
        val committedText: String,
        val leadingSpace: Boolean = false,
        override val createdAtMs: Long,
    ) : RollbackAction {
        override val pillLabel: String = "撤销滑行"
        override val supportsBackspaceRollback: Boolean = true
        override val showUndoPill: Boolean = true
    }
}

/**
 * 供输入法服务执行单步撤销的原子指令，避免在服务层散落重复的光标计算逻辑。
 *
 * @param deleteBefore 向光标前删除的字符数
 * @param deleteAfter 向光标后删除的字符数
 * @param insertBeforeCursor 在原位置重新插回光标前的文本
 * @param insertAfterCursor 在原位置重新插回光标后的文本（插完后光标留在两者之间）
 * @param restoreComposing 若非空，把组字区恢复成这段原始编码
 */
data class RollbackInstruction(
    val deleteBefore: Int = 0,
    val deleteAfter: Int = 0,
    val insertBeforeCursor: String = "",
    val insertAfterCursor: String = "",
    val restoreComposing: String = "",
)

/**
 * 统一轻量级智能撤销栈：集中管理清空、左滑连删、猜你想打、自动空格、双击空格句号、智能标点与滑行上屏的回退。
 */
class RollbackStack(
    private val maxDepth: Int = DEFAULT_MAX_DEPTH,
    private val pillTtlMs: Long = DEFAULT_PILL_TTL_MS,
) {
    private val stack = ArrayDeque<RollbackAction>()

    val isEmpty: Boolean get() = stack.isEmpty()
    val size: Int get() = stack.size

    /**
     * 压入一条可撤销动作；连续的 [RollbackAction.FastDelete] 合并成一条以便一次全撤回。
     */
    fun push(action: RollbackAction) {
        if (action is RollbackAction.FastDelete) {
            if (action.deletedText.isEmpty()) return
            val top = stack.lastOrNull()
            if (top is RollbackAction.FastDelete &&
                action.createdAtMs - top.createdAtMs <= FAST_DELETE_MERGE_MS
            ) {
                stack.removeLast()
                stack.addLast(
                    RollbackAction.FastDelete(
                        deletedText = (action.deletedText + top.deletedText).takeLast(MAX_UNDO_CHARS),
                        createdAtMs = action.createdAtMs,
                    ),
                )
                return
            }
        }
        if (action is RollbackAction.QuickClear && action.beforeCursor.isEmpty() && action.afterCursor.isEmpty()) {
            return
        }
        stack.addLast(action)
        while (stack.size > maxDepth) {
            stack.removeFirst()
        }
    }

    /** 查看栈顶动作（不弹出）。 */
    fun peek(): RollbackAction? = stack.lastOrNull()

    /**
     * 当前是否应在候选栏显示可见的 `[↩ 撤销]` 胶囊；超时或栈顶不展示胶囊时返回 null。
     */
    fun activePill(nowMs: Long): RollbackAction? {
        val top = stack.lastOrNull() ?: return null
        if (!top.showUndoPill) return null
        if (isPillExpired(top, nowMs)) return null
        return top
    }

    /** 当前撤销胶囊应显示的短文案（无有效胶囊时返回 null）。 */
    fun activePillLabel(nowMs: Long): String? = activePill(nowMs)?.pillLabel

    /** 点击 `[↩ 撤销]` 胶囊：弹出栈顶可执行动作并返回对应撤销指令。 */
    fun popForUndoPill(nowMs: Long): Pair<RollbackAction, RollbackInstruction>? {
        val top = activePill(nowMs) ?: return null
        stack.removeLast()
        return top to instructionOf(top)
    }

    /** 紧接按退格键时尝试接管为智能回退（仅弹出支持单次退格回退且未超时的动作）。 */
    fun popForBackspace(nowMs: Long): Pair<RollbackAction, RollbackInstruction>? {
        val top = stack.lastOrNull() ?: return null
        if (!top.supportsBackspaceRollback) return null
        if (nowMs - top.createdAtMs > BACKSPACE_ROLLBACK_TTL_MS) {
            stack.removeLast()
            return null
        }
        stack.removeLast()
        return top to instructionOf(top)
    }

    /** 清空撤销栈（切换输入框、手动移动光标或用户继续打字时调用）。 */
    fun clear() = stack.clear()

    private fun isPillExpired(action: RollbackAction, nowMs: Long): Boolean =
        nowMs > action.createdAtMs && (nowMs - action.createdAtMs) > pillTtlMs

    companion object {
        const val DEFAULT_MAX_DEPTH = 8
        const val DEFAULT_PILL_TTL_MS = 6_000L
        const val BACKSPACE_ROLLBACK_TTL_MS = 10_000L
        const val FAST_DELETE_MERGE_MS = 1_500L
        const val MAX_UNDO_CHARS = 4096

        /** 把具体 [RollbackAction] 翻译成标准的编辑指令。 */
        fun instructionOf(action: RollbackAction): RollbackInstruction = when (action) {
            is RollbackAction.QuickClear -> RollbackInstruction(
                insertBeforeCursor = action.beforeCursor,
                insertAfterCursor = action.afterCursor,
            )

            is RollbackAction.FastDelete -> RollbackInstruction(
                insertBeforeCursor = action.deletedText,
            )

            is RollbackAction.SentenceGuessCommit -> RollbackInstruction(
                deleteBefore = action.committedText.length,
                restoreComposing = action.originalComposing,
            )

            is RollbackAction.AutoSpace -> when {
                action.trailingSpaceAdded && !action.leadingSpaceAdded -> RollbackInstruction(
                    deleteBefore = 1,
                )
                action.leadingSpaceAdded && !action.trailingSpaceAdded -> RollbackInstruction(
                    deleteBefore = action.committedWord.length + 1,
                    insertBeforeCursor = action.committedWord,
                )
                action.leadingSpaceAdded && action.trailingSpaceAdded -> RollbackInstruction(
                    deleteBefore = action.committedWord.length + 2,
                    insertBeforeCursor = action.committedWord,
                )
                else -> RollbackInstruction()
            }

            is RollbackAction.DoubleSpacePeriod -> RollbackInstruction(
                deleteBefore = action.replacement.length,
                insertBeforeCursor = action.originalSpaces,
            )

            is RollbackAction.AutoPunct -> when {
                action.autoPairedClose != null -> RollbackInstruction(
                    deleteBefore = 1,
                    deleteAfter = 1,
                )
                action.retractedSpace -> RollbackInstruction(
                    deleteBefore = action.committedText.length,
                    insertBeforeCursor = " " + action.originalText,
                )
                else -> RollbackInstruction(
                    deleteBefore = action.committedText.length,
                    insertBeforeCursor = action.originalText,
                )
            }

            is RollbackAction.GlideCommit -> RollbackInstruction(
                deleteBefore = action.committedText.length + if (action.leadingSpace) 1 else 0,
            )
        }
    }
}
