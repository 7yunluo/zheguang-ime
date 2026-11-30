package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VoiceLayoutTest {

    @Test
    fun `语音键盘只占两行内容高度且左右对称`() {
        val voice = KeyboardLayouts.voice(showToolbar = true)
        val qwerty = KeyboardLayouts.qwerty(showToolbar = true)
        assertEquals(3, voice.rows.size)
        assertEquals(listOf(false, false, false), voice.rowSplits)

        val voiceHeight = KeyboardMetricsCalculator.contentHeightPx(voice, 52f, 3f)
        val qwertyHeight = KeyboardMetricsCalculator.contentHeightPx(qwerty, 52f, 3f)
        assertTrue(voiceHeight < qwertyHeight)

        val metrics = KeyboardMetricsCalculator.compute(
            layout = voice,
            widthPx = 1080,
            heightPx = voiceHeight,
            density = 3f,
            posture = DevicePosture.COMPACT,
        )
        val pad = assertNotNull(metrics.boundsOf(KeyAction.VOICE_PAD))
        val numpad = assertNotNull(metrics.boundsOf(KeyAction.NUMPAD))
        val comma = assertNotNull(metrics.boundsOf(KeyAction.COMMA))
        val backspace = assertNotNull(metrics.boundsOf(KeyAction.BACKSPACE))
        val send = assertNotNull(metrics.boundsOf(KeyAction.SEND))

        // 语音键跨两行，顶对齐第一内容行、底对齐第二内容行
        assertEquals(numpad.top, pad.top, 0.5f)
        assertEquals(comma.bottom, pad.bottom, 0.5f)
        assertEquals(backspace.top, pad.top, 0.5f)
        assertEquals(send.bottom, pad.bottom, 0.5f)
        // 中间语音键居中
        assertTrue(pad.left > numpad.right)
        assertTrue(pad.right < backspace.left)
    }

    @Test
    fun `标点页空格键使用 SPACE 动作以支持长按`() {
        val punct = KeyboardLayouts.punctuation()
        assertTrue(punct.rows.flatten().any { it.action == KeyAction.SPACE })
    }
}
