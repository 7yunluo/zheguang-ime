// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EnglishDictionaryTest {

    private fun dictionary(text: String) = EnglishDictionary.load(
        ByteArrayInputStream(text.trimIndent().toByteArray()),
    )

    @Test
    fun `bundled dictionary loads`() {
        val dict = EnglishDictionary.shared
        assertTrue(dict.size > 40_000)
        assertEquals("the", dict.candidates("the").first())
    }

    @Test
    fun `prefix candidates follow frequency`() {
        val dict = dictionary(
            """
            hello	100
            help	80
            hell	60
            world	50
            """,
        )
        assertEquals(listOf("hello", "help", "hell"), dict.candidates("hel"))
    }

    @Test
    fun `exact match ranks first`() {
        val dict = dictionary(
            """
            help	10
            helper	100
            helpful	90
            """,
        )
        assertEquals(listOf("help", "helper"), dict.candidates("help", limit = 2))
    }

    @Test
    fun `invalid rows and case are normalized`() {
        val dict = dictionary(
            """
            Hello	10
            hello	20
            don't	30
            123	40
            """,
        )
        assertEquals(1, dict.size)
        assertEquals(listOf("hello"), dict.candidates("HEL"))
    }
}
