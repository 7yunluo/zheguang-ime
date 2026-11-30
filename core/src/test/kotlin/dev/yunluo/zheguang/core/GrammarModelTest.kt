// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GrammarModelTest {

    private fun makeHeader(
        format: String = "Rime::Grammar/1.0",
        checksum: Int = 0,
        arraySize: Long = 97_696_512L,
        arrayOffset: Int = 4,
    ): ByteArray {
        val buf = ByteBuffer.allocate(GrammarHeader.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val fmtBytes = format.toByteArray(Charsets.US_ASCII)
        buf.put(fmtBytes, 0, minOf(fmtBytes.size, 32))
        buf.position(32)
        buf.putInt(checksum)
        buf.putInt(arraySize.toInt())
        buf.putInt(arrayOffset)
        return buf.array()
    }

    @Test
    fun `valid wanxiang header passes`() {
        val header = makeHeader(arraySize = 97_696_512L, arrayOffset = 4)
        assertTrue(GrammarHeader.isValid(header, 390_786_092L))
    }

    @Test
    fun `truncated file fails validation`() {
        val header = makeHeader(arraySize = 97_696_512L, arrayOffset = 4)
        assertFalse(GrammarHeader.isValid(header, 390_786_091L))
        assertFalse(GrammarHeader.isValid(header, 1024L))
    }

    @Test
    fun `html error page or wrong magic fails validation`() {
        val html = "<html><body>404 Not Found</body></html>               ".toByteArray(Charsets.US_ASCII)
        assertFalse(GrammarHeader.isValid(html, 400_000_000L))
    }

    @Test
    fun `zero array size or invalid offset fails validation`() {
        assertFalse(GrammarHeader.isValid(makeHeader(arraySize = 0L), 1024L))
        assertFalse(GrammarHeader.isValid(makeHeader(arraySize = 10L, arrayOffset = 0), 1024L))
        assertFalse(GrammarHeader.isValid(makeHeader(arraySize = 10L, arrayOffset = -20), 1024L))
    }

    @Test
    fun `unified patch handles all four fuzzy and grammar combinations`() {
        val base = listOf("erase/^xx$/", "abbrev/^([a-z]).+\$/\$1/")
        val rules = listOf("fuzz/^zh/z/")
        val gram = GrammarModels.WANXIANG_PATCH

        assertNull(FuzzySchema.patch(base, emptyList(), null))

        val fuzzyOnly = FuzzySchema.patch(base, rules, null)
        assertNotNull(fuzzyOnly)
        assertTrue("speller/algebra:" in fuzzyOnly)
        assertTrue("fuzz/^zh/z/" in fuzzyOnly)
        assertFalse("grammar/language:" in fuzzyOnly)

        val grammarOnly = FuzzySchema.patch(emptyList(), emptyList(), gram)
        assertNotNull(grammarOnly)
        assertFalse("speller/algebra:" in grammarOnly)
        assertTrue("grammar/language: wanxiang-lts-zh-hans" in grammarOnly)
        assertTrue("grammar/collocation_max_length: 5" in grammarOnly)
        assertTrue("grammar/collocation_penalty: -14" in grammarOnly)
        assertTrue("grammar/rear_penalty: -18" in grammarOnly)

        val both = FuzzySchema.patch(base, rules, gram)
        assertNotNull(both)
        assertTrue("speller/algebra:" in both)
        assertTrue("fuzz/^zh/z/" in both)
        assertTrue("grammar/language: wanxiang-lts-zh-hans" in both)
        assertFalse("translator/contextual_suggestions:" in both)

        val contextOnly = FuzzySchema.patch(base, emptyList(), null, contextualSuggestions = true)
        assertNotNull(contextOnly)
        assertFalse("speller/algebra:" in contextOnly)
        assertTrue("translator/contextual_suggestions: true" in contextOnly)

        val allThree = FuzzySchema.patch(base, rules, gram, contextualSuggestions = true)
        assertNotNull(allThree)
        assertTrue("fuzz/^zh/z/" in allThree)
        assertTrue("grammar/language: wanxiang-lts-zh-hans" in allThree)
        assertTrue("translator/contextual_suggestions: true" in allThree)
    }

    @Test
    fun `grammar model id falls back to builtin`() {
        assertEquals(GrammarModelId.BUILTIN, GrammarModelId.of(null))
        assertEquals(GrammarModelId.BUILTIN, GrammarModelId.of("unknown"))
        assertEquals(GrammarModelId.WANXIANG_LTS, GrammarModelId.of("wanxiang_lts"))
    }
}
