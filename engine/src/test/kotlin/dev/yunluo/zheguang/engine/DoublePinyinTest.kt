// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DoublePinyinTest {

    @Test
    fun encodesCommonWords() {
        assertEquals("nihc", DoublePinyin.encode(listOf("ni", "hao"), DoublePinyinScheme.XIAOHE))
        assertEquals("nihk", DoublePinyin.encode(listOf("ni", "hao"), DoublePinyinScheme.ZIRANMA))
        assertEquals("nihk", DoublePinyin.encode(listOf("ni", "hao"), DoublePinyinScheme.MICROSOFT))

        assertEquals("womf", DoublePinyin.encode(listOf("wo", "men"), DoublePinyinScheme.XIAOHE))
        assertEquals("womf", DoublePinyin.encode(listOf("wo", "men"), DoublePinyinScheme.ZIRANMA))
        assertEquals("womf", DoublePinyin.encode(listOf("wo", "men"), DoublePinyinScheme.MICROSOFT))

        assertEquals("mktm", DoublePinyin.encode(listOf("ming", "tian"), DoublePinyinScheme.XIAOHE))
        assertEquals("mytm", DoublePinyin.encode(listOf("ming", "tian"), DoublePinyinScheme.ZIRANMA))
        assertEquals("m;tm", DoublePinyin.encode(listOf("ming", "tian"), DoublePinyinScheme.MICROSOFT))
    }

    @Test
    fun encodesZeroInitialSyllables() {
        assertEquals("aa", DoublePinyin.encode(listOf("a"), DoublePinyinScheme.XIAOHE))
        assertEquals("an", DoublePinyin.encode(listOf("an"), DoublePinyinScheme.XIAOHE))
        assertEquals("ah", DoublePinyin.encode(listOf("ang"), DoublePinyinScheme.XIAOHE))
        assertEquals("oj", DoublePinyin.encode(listOf("an"), DoublePinyinScheme.MICROSOFT))
    }

    @Test
    fun decodesEverySyllable() {
        for (scheme in DoublePinyinScheme.entries) {
            for (syllable in Syllables.ALL) {
                val code = DoublePinyin.encodeSyllable(syllable, scheme)
                if (code.length != 2) continue
                val decoded = DoublePinyin.decode(code, scheme, 64)
                assertTrue(
                    decoded.any { syllable in it.syllables },
                    "方案 $scheme 无法解回 $syllable（$code）",
                )
            }
        }
    }

    /**
     * 方案能接受的码（`dp_codes_<方案>.txt`，由方案 algebra 生成）解码器都要解得出。
     *
     * 夹具是「方案说能打的码」的全文，编码器漏一个写法就会在这里红。
     */
    @Test
    fun decodesEverySchemaCode() {
        for (scheme in DoublePinyinScheme.entries) {
            val name = scheme.name.lowercase()
            val codes = javaClass.getResourceAsStream("/dp_codes_$name.txt")
                ?.bufferedReader()
                ?.readLines()
                .orEmpty()
                .filter { it.isNotBlank() && !it.startsWith("#") }
            assertTrue(codes.size > 300, "方案 $scheme 的码表只有 ${codes.size} 条")
            for (code in codes) {
                val decoded = DoublePinyin.decode(code, scheme, 64)
                assertTrue(
                    decoded.any { !it.partial },
                    "方案 $scheme 解不出码 $code",
                )
            }
        }
    }

    @Test
    fun decodesUmlautWrittenWithV() {
        // j/q/x/y 后的 ü 两种写法都写进了方案，解码要把 v 那份也收
        val cases = mapOf(
            "jv" to "ju", "qv" to "qu", "xv" to "xu", "yv" to "yu",
        )
        for (scheme in DoublePinyinScheme.entries) {
            for ((code, syllable) in cases) {
                val written = when (scheme) {
                    DoublePinyinScheme.XIAOHE, DoublePinyinScheme.ZIRANMA -> code
                    DoublePinyinScheme.MICROSOFT -> code[0] + "y"
                }
                assertTrue(DoublePinyin.isValid(written, scheme), "方案 $scheme 不认 $written")
                assertTrue(
                    DoublePinyin.decode(written, scheme, 8).any { syllable in it.syllables },
                    "方案 $scheme 解不出 $written",
                )
            }
        }
    }

    @Test
    fun readsCountsPartialTailsAsReadable() {
        // 一个键就是一个音节的声母，解不出完整音节也是正常打字态
        assertTrue(DoublePinyin.reads("j", DoublePinyinScheme.XIAOHE))
        assertTrue(DoublePinyin.reads("jv", DoublePinyinScheme.XIAOHE))
        assertTrue(DoublePinyin.reads("nih", DoublePinyinScheme.XIAOHE))
        // 一个音节都解不出的才是打歪了
        assertFalse(DoublePinyin.reads("ab", DoublePinyinScheme.XIAOHE))
        assertFalse(DoublePinyin.reads("", DoublePinyinScheme.XIAOHE))
        assertEquals(1, DoublePinyin.syllableCount("j", DoublePinyinScheme.XIAOHE))
        assertEquals(1, DoublePinyin.syllableCount("jv", DoublePinyinScheme.XIAOHE))
        assertEquals(2, DoublePinyin.syllableCount("nihc", DoublePinyinScheme.XIAOHE))
    }
}
