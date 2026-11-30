package dev.yunluo.zheguang.app

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/**
 * 语音识别实时上屏处理器：只修订仍在光标前且内容完全匹配的本句尾部。
 *
 * 若用户在语音过程中手动移动光标、选中文字或修改输入框，立即冻结已上屏前缀，
 * 避免覆盖用户编辑的内容。
 */
internal class StreamingVoiceText {

    private var previousResult = ""
    private var visibleTail = ""
    private var frozenPrefix = ""
    private var ownedCursor: Int? = null

    fun reset() {
        previousResult = ""
        visibleTail = ""
        frozenPrefix = ""
        ownedCursor = null
    }

    fun update(ic: InputConnection, text: String) {
        if (text.isEmpty() && visibleTail.isEmpty()) return

        val extracted = runCatching { ic.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
        val cursor = extracted?.takeIf { it.startOffset >= 0 && it.selectionEnd >= 0 }
            ?.let { it.startOffset + it.selectionEnd }

        val selection = runCatching { ic.getSelectedText(0) }.getOrNull()
        if (!selection.isNullOrEmpty()) {
            frozenPrefix = text
            ownedCursor = null
            visibleTail = ""
            previousResult = text
            return
        }

        if (visibleTail.isNotEmpty() && (
                (ownedCursor != null && cursor != null && cursor != ownedCursor) ||
                    runCatching { ic.getTextBeforeCursor(visibleTail.length, 0)?.toString() }.getOrNull() != visibleTail
                )
        ) {
            frozenPrefix = previousResult
            ownedCursor = null
            visibleTail = ""
        }

        val next = when {
            frozenPrefix.isEmpty() -> text
            text.startsWith(frozenPrefix) -> text.removePrefix(frozenPrefix)
            else -> {
                frozenPrefix = text
                previousResult = text
                visibleTail = ""
                ownedCursor = null
                return
            }
        }

        if (next != visibleTail) {
            ic.beginBatchEdit()
            try {
                ic.finishComposingText()
                if (next.startsWith(visibleTail)) {
                    val added = next.removePrefix(visibleTail)
                    if (added.isNotEmpty()) ic.commitText(added, 1)
                } else {
                    if (visibleTail.isNotEmpty()) ic.deleteSurroundingText(visibleTail.length, 0)
                    if (next.isNotEmpty()) ic.commitText(next, 1)
                }
            } finally {
                ic.endBatchEdit()
            }
            ownedCursor = cursor?.let { it + next.length - visibleTail.length }
            visibleTail = next
        }
        previousResult = text
    }
}
