// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.CandidateOrder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 验证方案里的 `simplifier@emoji` 能按词补表情，开关能关掉。 */
@RunWith(AndroidJUnit4::class)
class RimeEmojiDiagTest {

    private fun isEmoji(text: String): Boolean =
        text.isNotEmpty() &&
            text.codePoints().anyMatch { it in 0x1F000..0x1FAFF || it in 0x2190..0x2BFF } &&
            text.codePoints().allMatch {
                it == 0xFE0F || it == 0x200D || it == 0x20E3 ||
                    it in 0x1F000..0x1FAFF || it in 0x2190..0x2BFF
            }

    @Test
    fun emojiCandidates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null")
        assertTrue(engine.switchSchema("zheguang_pinyin"))

        engine.setEmojiEnabled(true)
        for (input in listOf("m", "mi", "n", "shu", "mianbao", "mao", "meiguo", "shi")) {
            val list = engine.candidates(input)
            val hit = list.indexOfFirst { it.contains("㊙") }
            println("EMOJI[$input] n=${list.size} hit㊙=$hit head=${list.take(12)}")
            if (hit >= 0) println("EMOJI[$input] around=${list.drop(maxOf(0, hit - 3)).take(6)}")
        }
        val shu = engine.candidates("shu")
        assertTrue("shu 应该出表情候选：$shu", shu.any { isEmoji(it) })

        engine.setEmojiEnabled(false)
        val without = engine.candidates("shu")
        println("EMOJI[shu, off] = ${without.take(10)}")
        assertFalse("关掉开关后不该有表情：$without", without.any { isEmoji(it) })
        println("EMOJI done")
    }

    /**
     * 表里所有表情都必须被 `CandidateOrder.isEmoji` 认出来。
     *
     * 漏一个的后果是它被当成普通候选参与长度排序——带变体选择符或 tag 字符的表情码点多，
     * 会被顶到候选第一位（真机上出过 `m` → ㊙️）。
     */
    @Test
    fun everyEmojiTokenIsRecognized() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var checked = 0
        val missed = mutableSetOf<String>()
        // others.txt 是可选的补充表，随包没有时跳过
        for (name in listOf("emoji.txt", "others.txt")) {
            val opened = runCatching { context.assets.open("rime/opencc/$name") }.getOrNull() ?: continue
            opened.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.startsWith("#") || !line.contains('\t')) return@forEach
                    val fields = line.split('\t')
                    if (fields.size < 2) return@forEach
                    val word = fields[0].trim()
                    if (CandidateOrder.isEmoji(word)) missed.add("词:$word")
                    for (token in fields[1].trim().split(' ').drop(1)) {
                        if (token.isEmpty()) continue
                        // others.txt 里还有 久→𠘨 这种生僻字替换和颜文字，这些本来就不是表情
                        val hasHan = token.codePoints().anyMatch { it in 0x3400..0x9FFF || it in 0x20000..0x3FFFF }
                        if (hasHan) continue
                        val keycapToken = token.codePoints().anyMatch { it == 0x20E3 }
                        val hasAscii = token.codePoints().anyMatch { it in 0x20..0x7E }
                        if (hasAscii && !keycapToken) continue
                        val looksEmoji = token.codePoints().anyMatch {
                            it in 0x1F000..0x1FAFF || it in 0x2190..0x2BFF || it == 0xFE0F
                        }
                        if (!looksEmoji) continue
                        checked++
                        if (!CandidateOrder.isEmoji(token)) missed.add(token)
                    }
                }
            }
        }
        println("EMOJI[audit] checked=$checked missed=${missed.size} ${missed.take(10)}")
        org.junit.Assert.assertEquals("有表情没被认出来：$missed", 0, missed.size)
        assertTrue("扫描到的表情太少：$checked", checked > 1000)
    }
}
