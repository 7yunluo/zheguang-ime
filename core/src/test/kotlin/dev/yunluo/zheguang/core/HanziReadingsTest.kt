// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HanziReadingsTest {

    @Test
    fun `single character lists every reading with tones`() {
        assertEquals("(cháng,zhǎng)", HanziReadings.commentOf("长"))
        assertEquals("(hǎo,hào)", HanziReadings.commentOf("好"))
    }

    @Test
    fun `readings are capped so the bar does not blow up`() {
        // 行 在 pinyin-data 里有五个读音，注释只列前三个，表里留着全部给声调过滤用
        assertEquals("(háng,xíng,héng)", HanziReadings.commentOf("行"))
        assertTrue(HanziReadings.readingsOf('行').size > 3)
    }

    @Test
    fun `character with one reading has no comma`() {
        assertEquals("(nǐ)", HanziReadings.commentOf("你"))
    }

    @Test
    fun `words are not annotated`() {
        assertEquals("", HanziReadings.commentOf("你好"))
        assertEquals("", HanziReadings.commentOf("不好"))
    }

    @Test
    fun `unknown text has no comment`() {
        assertEquals("", HanziReadings.commentOf(""))
        assertEquals("", HanziReadings.commentOf("A"))
    }

    @Test
    fun `readings come back with the common one first`() {
        assertEquals("cháng", HanziReadings.readingsOf('长').first())
        assertTrue(HanziReadings.readingsOf('长').contains("zhǎng"))
        assertTrue(HanziReadings.available)
    }
}
