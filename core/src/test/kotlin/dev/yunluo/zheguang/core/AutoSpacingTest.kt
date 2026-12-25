// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoSpacingTest {

    @Test
    fun `adds Pangu spacing between Han and ASCII words or digits`() {
        val step1 = AutoSpacing.plan(beforeCursor = "我用", inserting = "GitHub")
        assertEquals(" GitHub", step1.text)
        assertTrue(step1.leadingSpaceAdded)
        assertFalse(step1.trailingSpaceAdded)

        val step2 = AutoSpacing.plan(beforeCursor = "我用 GitHub", inserting = "写了")
        assertEquals(" 写了", step2.text)
        assertTrue(step2.leadingSpaceAdded)

        val step3 = AutoSpacing.plan(beforeCursor = "我用 GitHub 写了", inserting = "3")
        assertEquals(" 3", step3.text)

        val step4 = AutoSpacing.plan(beforeCursor = "我用 GitHub 写了 3", inserting = "个")
        assertEquals(" 个", step4.text)

        val step5 = AutoSpacing.plan(beforeCursor = "我用 GitHub 写了 3 个", inserting = "PR")
        assertEquals(" PR", step5.text)

        assertEquals("我用 GitHub 写了 3 个 PR", AutoSpacing.formatText("我用GitHub写了3个PR"))
    }

    @Test
    fun `inserts trailing space when inserting between Han and existing ASCII after cursor`() {
        val mid = AutoSpacing.plan(beforeCursor = "使用", inserting = "Kotlin", afterCursor = "开发")
        assertEquals(" Kotlin ", mid.text)
        assertTrue(mid.leadingSpaceAdded)
        assertTrue(mid.trailingSpaceAdded)
    }

    @Test
    fun `skips spacing around punctuation units currency and Chinese ordinals`() {
        assertEquals("100%", AutoSpacing.formatText("100%"))
        assertEquals("3℃", AutoSpacing.formatText("3℃"))
        assertEquals("99.5℉", AutoSpacing.formatText("99.5℉"))
        assertEquals("90°", AutoSpacing.formatText("90°"))
        assertEquals("第1个", AutoSpacing.formatText("第1个"))
        assertEquals("第3天", AutoSpacing.formatText("第3天"))
        assertEquals("初1", AutoSpacing.formatText("初1"))
        assertEquals("周3", AutoSpacing.formatText("周3"))
        assertEquals("星期5", AutoSpacing.formatText("星期5"))
        assertEquals("2026年12月25日", AutoSpacing.formatText("2026年12月25日"))
        assertEquals("花了 50元", AutoSpacing.formatText("花了50元"))
        assertEquals("你好，GitHub！", AutoSpacing.formatText("你好，GitHub！"))
        assertEquals("（Kotlin）", AutoSpacing.formatText("（Kotlin）"))
    }

    @Test
    fun `respects enabled flag and disabled scenes like code URL password`() {
        val disabled = AutoSpacing.plan("我用", "GitHub", enabled = false)
        assertEquals("GitHub", disabled.text)
        assertFalse(disabled.anySpaceAdded)

        val disabledMid = AutoSpacing.plan("使用", "Kotlin", afterCursor = "开发", enabled = false)
        assertEquals("Kotlin", disabledMid.text)
        assertFalse(disabledMid.leadingSpaceAdded)
        assertFalse(disabledMid.trailingSpaceAdded)
        assertFalse(disabledMid.anySpaceAdded)
        assertEquals("我用GitHub写了3个PR", AutoSpacing.formatText("我用GitHub写了3个PR", enabled = false))

        val sceneOff = AutoSpacing.plan("密码", "abc123", enabled = true, sceneDisabled = true)
        assertEquals("abc123", sceneOff.text)
        assertFalse(sceneOff.anySpaceAdded)
    }

    @Test
    fun `formats internal CN-EN and CN-digit boundaries inside plan`() {
        val mixed1 = AutoSpacing.plan(beforeCursor = "", inserting = "写Python")
        assertEquals("写 Python", mixed1.text)
        assertFalse(mixed1.leadingSpaceAdded)
        assertFalse(mixed1.trailingSpaceAdded)
        assertEquals(1, mixed1.internalSpacesAdded)
        assertTrue(mixed1.anySpaceAdded)

        val mixed2 = AutoSpacing.plan(beforeCursor = "我想", inserting = "打开GitHub", afterCursor = "看看")
        assertEquals("打开 GitHub ", mixed2.text)
        assertFalse(mixed2.leadingSpaceAdded)
        assertTrue(mixed2.trailingSpaceAdded)
        assertEquals(1, mixed2.internalSpacesAdded)

        val mixed3 = AutoSpacing.plan(beforeCursor = "", inserting = "买3个苹果")
        assertEquals("买 3 个苹果", mixed3.text)
        assertEquals(2, mixed3.internalSpacesAdded)

        val voice = AutoSpacing.plan(beforeCursor = "你好", inserting = "pangu功能很好用")
        assertEquals(" pangu 功能很好用", voice.text)
        assertTrue(voice.leadingSpaceAdded)
        assertEquals(1, voice.internalSpacesAdded)
    }

    @Test
    fun `handles live bidirectional flows across English direct digits raw Enter and mid-sentence`() {
        // 1. 你好 -> pangu -> 的 => 你好 pangu 的（左右双向都有空格）
        var doc = ""
        doc += AutoSpacing.plan(beforeCursor = doc, inserting = "你好").text
        doc += AutoSpacing.plan(beforeCursor = doc, inserting = "pangu").text
        doc += AutoSpacing.plan(beforeCursor = doc, inserting = "的").text
        assertEquals("你好 pangu 的", doc)

        // 2. 你好 -> 逐位直接敲数字 1 2 3 -> 个 => 你好 123 个
        doc = "你好"
        for (digit in listOf("1", "2", "3")) {
            doc += AutoSpacing.plan(beforeCursor = doc, inserting = digit).text
        }
        doc += AutoSpacing.plan(beforeCursor = doc, inserting = "个").text
        assertEquals("你好 123 个", doc)

        // 3. 你好 -> 英文直出逐字母 a b c -> 中文 世界 => 你好 abc 世界
        doc = "你好"
        for (letter in listOf("a", "b", "c")) {
            doc += AutoSpacing.plan(beforeCursor = doc, inserting = letter).text
        }
        doc += AutoSpacing.plan(beforeCursor = doc, inserting = "世界").text
        assertEquals("你好 abc 世界", doc)

        // 4. 句中插入 你好|世界 + GitHub => 你好 GitHub 世界
        val midWord = AutoSpacing.plan(beforeCursor = "你好", inserting = "GitHub", afterCursor = "世界")
        assertEquals(" GitHub ", midWord.text)
        assertEquals("你好 GitHub 世界", "你好" + midWord.text + "世界")

        // 5. 句中逐位插数字 你好|世界 + 1 2 3（光标停在尾空格前）=> 你好 123 世界
        var left = "你好"
        var right = "世界"
        for (digit in listOf("1", "2", "3")) {
            val plan = AutoSpacing.plan(beforeCursor = left, inserting = digit, afterCursor = right)
            if (plan.trailingSpaceAdded && digit.length == 1) {
                left += plan.text.dropLast(1)
                right = " $right"
            } else {
                left += plan.text
            }
        }
        assertEquals("你好 123 世界", left + right)
    }

    @Test
    fun `preserves cross-boundary ordinals dates URLs paths versions emails and never double-spaces`() {
        // 跨提交边界的序数与日期
        assertEquals("1个", AutoSpacing.plan(beforeCursor = "第", inserting = "1个").text)
        assertEquals("12月25日", AutoSpacing.plan(beforeCursor = "2026年", inserting = "12月25日").text)
        assertEquals("15分", AutoSpacing.plan(beforeCursor = "3点", inserting = "15分").text)
        assertEquals("3点15分", AutoSpacing.plan(beforeCursor = "", inserting = "3点15分").text)

        // URL、路径、版本号与邮箱不被破坏，且绝不出现双空格
        assertEquals("https://github.com/a/b", AutoSpacing.formatText("https://github.com/a/b"))
        assertEquals("https://example.com/文档2026", AutoSpacing.formatText("https://example.com/文档2026"))
        assertEquals("C:\\Users\\文档1", AutoSpacing.formatText("C:\\Users\\文档1"))
        assertEquals("/home/文档2026", AutoSpacing.formatText("/home/文档2026"))
        assertEquals("a@b.com", AutoSpacing.formatText("a@b.com"))
        assertEquals("v1.2.3", AutoSpacing.formatText("v1.2.3"))
        assertEquals("￥100", AutoSpacing.formatText("￥100"))
        assertEquals("$50", AutoSpacing.formatText("$50"))
        assertEquals("5‰", AutoSpacing.formatText("5‰"))

        val noDouble = AutoSpacing.plan(beforeCursor = "你好 ", inserting = "pangu", afterCursor = " 的")
        assertEquals("pangu", noDouble.text)
        assertFalse(noDouble.anySpaceAdded)
    }
}
