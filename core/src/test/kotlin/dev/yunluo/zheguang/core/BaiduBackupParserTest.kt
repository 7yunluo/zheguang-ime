// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BaiduBackupParserTest {

    /** 一份最小备份：`<cnword>` 段两条词，末尾 `<enword>`。 */
    private val sample: ByteArray = (
        "fffe596a454f72396a594672396c5946354c49592d6c7271713642000a00" +
            "55347137367a595762724971597735314959624e35386a4877357a71595635715f595671725f59333272364f6a3272715f6a" +
            "2d71355f594432725f71593272315f6a324e355f59485635724f5956726a7459715343000a00" +
            "6f575959597a5957777239716a4535713959624e72746a48457239716a58726a366a326c7236596f32725f71595672675f59" +
            "567135725971567274355971717142000a00" +
            "596a454e72396a594672396c5946354c49592d6c7271713642000a00"
        ).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun parsesBackup() {
        val entries = BaiduBackupParser.parseOrNull(sample)
        assertEquals(2, entries?.size)
        assertEquals("曾毅", entries?.get(0)?.word)
        assertEquals("zeng yi", entries?.get(0)?.pinyin)
        assertEquals(2, entries?.get(0)?.count)
        assertEquals("键盘", entries?.get(1)?.word)
        assertEquals("jian pan", entries?.get(1)?.pinyin)
        assertEquals(7, entries?.get(1)?.count)
    }

    @Test
    fun rejectsOtherFiles() {
        assertNull(BaiduBackupParser.parseOrNull("你好\tni hao\t1\n".toByteArray()))
        assertNull(BaiduBackupParser.parseOrNull(ByteArray(64)))
    }
}
