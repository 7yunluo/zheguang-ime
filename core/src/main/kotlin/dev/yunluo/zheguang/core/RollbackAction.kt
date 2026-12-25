// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 可由单次退格键无感一步回退的智能输入动作。
 */
sealed interface RollbackAction {
    val createdAtMs: Long

    /** 点击「猜你想打」上屏了一整句：单次退格可撤掉整句并还原原组字编码。 */
    data class SentenceGuessCommit(
        val committedText: String,
        val originalComposing: String,
        override val createdAtMs: Long,
    ) : RollbackAction

    /** 盘古之白自动插入了中英/数字空格：单次退格只撤回自动空格，不删掉刚打出的词。 */
    data class AutoSpace(
        val committedWord: String,
        val leadingSpaceAdded: Boolean,
        val trailingSpaceAdded: Boolean = false,
        val internalSpacesAdded: Int = 0,
        val trailingSpaceAfterCursor: Boolean = false,
        override val createdAtMs: Long,
    ) : RollbackAction

    /** 英文双击空格自动转为 `". "`：单次退格还原为两个空格 `"  "`。 */
    data class DoubleSpacePeriod(
        val replacement: String = ". ",
        val originalSpaces: String = "  ",
        override val createdAtMs: Long,
    ) : RollbackAction

    /** 智能标点改写（半角保留、自动配对或空格收回）：单次退格可还原为原始标点或成对删掉。 */
    data class AutoPunct(
        val committedText: String,
        val originalText: String,
        val autoPairedClose: Char? = null,
        val retractedSpace: Boolean = false,
        override val createdAtMs: Long,
    ) : RollbackAction

    /** 滑行输入自动上屏了一个词：单次退格可整词撤回（含前导或尾随空格）。 */
    data class GlideCommit(
        val committedText: String,
        val leadingSpace: Boolean = false,
        val trailingSpace: Boolean = false,
        override val createdAtMs: Long,
    ) : RollbackAction
}

/**
 * 供输入法服务执行单步退格回退的原子指令，避免在服务层散落重复的光标计算逻辑。
 *
 * @param deleteBefore 向光标前删除的字符数
 * @param deleteAfter 向光标后删除的字符数
 * @param insertBeforeCursor 在原位置重新插回光标前的文本
 * @param restoreComposing 若非空，把组字区恢复成这段原始编码
 */
data class RollbackInstruction(
    val deleteBefore: Int = 0,
    val deleteAfter: Int = 0,
    val insertBeforeCursor: String = "",
    val restoreComposing: String = "",
)

/**
 * 统一轻量级智能退格回退栈：集中管理猜你想打、自动空格、双击空格句号、智能标点与滑行上屏的单键退格回退。
 */
class RollbackStack(
    private val maxDepth: Int = DEFAULT_MAX_DEPTH,
    private val backspaceTtlMs: Long = BACKSPACE_ROLLBACK_TTL_MS,
) {
    private val stack = ArrayDeque<RollbackAction>()

    val isEmpty: Boolean get() = stack.isEmpty()
    val size: Int get() = stack.size

    /** 压入一条可单键退格回退的智能动作。 */
    fun push(action: RollbackAction) {
        stack.addLast(action)
        while (stack.size > maxDepth) {
            stack.removeFirst()
        }
    }

    /** 查看栈顶动作（不弹出）。 */
    fun peek(): RollbackAction? = stack.lastOrNull()

    /** 紧接按退格键时尝试接管为智能回退（仅弹出未超时的栈顶动作）。 */
    fun popForBackspace(nowMs: Long): Pair<RollbackAction, RollbackInstruction>? {
        val top = stack.lastOrNull() ?: return null
        if (nowMs > top.createdAtMs && nowMs - top.createdAtMs > backspaceTtlMs) {
            stack.removeLast()
            return null
        }
        stack.removeLast()
        return top to instructionOf(top)
    }

    /** 清空撤销栈（切换输入框、手动移动光标或用户继续打字时调用）。 */
    fun clear() = stack.clear()

    companion object {
        const val DEFAULT_MAX_DEPTH = 8
        const val BACKSPACE_ROLLBACK_TTL_MS = 10_000L

        /** 把具体 [RollbackAction] 翻译成标准的编辑指令。 */
        fun instructionOf(action: RollbackAction): RollbackInstruction = when (action) {
            is RollbackAction.SentenceGuessCommit -> RollbackInstruction(
                deleteBefore = action.committedText.length,
                restoreComposing = action.originalComposing,
            )

            is RollbackAction.AutoSpace -> when {
                action.trailingSpaceAfterCursor -> {
                    val deleteBefore = if (action.leadingSpaceAdded || action.internalSpacesAdded > 0) {
                        action.committedWord.length + action.internalSpacesAdded +
                            (if (action.leadingSpaceAdded) 1 else 0)
                    } else {
                        0
                    }
                    RollbackInstruction(
                        deleteBefore = deleteBefore,
                        deleteAfter = if (action.trailingSpaceAdded) 1 else 0,
                        insertBeforeCursor = if (deleteBefore > 0) action.committedWord else "",
                    )
                }
                action.internalSpacesAdded > 0 -> RollbackInstruction(
                    deleteBefore = action.committedWord.length +
                        action.internalSpacesAdded +
                        (if (action.leadingSpaceAdded) 1 else 0) +
                        (if (action.trailingSpaceAdded) 1 else 0),
                    insertBeforeCursor = action.committedWord,
                )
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
                deleteBefore = action.committedText.length +
                    (if (action.leadingSpace) 1 else 0) +
                    (if (action.trailingSpace) 1 else 0),
            )
        }
    }
}
