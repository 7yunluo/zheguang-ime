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
}
