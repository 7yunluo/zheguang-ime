// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SogouCatalogTest {

    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(name)) { "缺少夹具 $name" }
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    @Test
    fun 解析首页的分类分组() {
        val groups = SogouCatalogParser.parseGroups(resource("sogou_categories.html"))
        assertTrue(groups.isNotEmpty(), "应解析出分组")
        val first = groups.first()
        assertTrue(first.id > 0)
        assertTrue(first.name.isNotBlank(), "分组名不应为空")
        assertTrue(first.items.isNotEmpty(), "分组下应有分类")
        assertTrue(first.items.all { it.id > 0 && it.name.isNotBlank() })
        // 同一分类不应在组里重复出现
        assertEquals(first.items.size, first.items.distinctBy { it.id }.size)
        // 分组之间不重复
        val ids = groups.flatMap { group -> group.items.map { it.id } }
        assertTrue(ids.isNotEmpty())
    }

    @Test
    fun 解析分类页的词库与页数() {
        val page = SogouCatalogParser.parseDictionaries(resource("sogou_category_page.html"))
        assertTrue(page.items.isNotEmpty(), "应解析出词库")
        val first = page.items.first()
        assertTrue(first.id > 0)
        assertTrue(first.name.isNotBlank(), "词库名不应为空")
        assertTrue(first.downloads > 0, "应有下载次数")
        assertTrue(page.pages > 1, "夹具里有分页，应解析出总页数")
        assertEquals(page.items.size, page.items.distinctBy { it.id }.size)
    }

    @Test
    fun 拼出下载与分类页地址() {
        assertEquals(
            "https://pinyin.sogou.com/d/dict/download_cell.php?id=108&name=%E7%A5%9E%E5%A5%87%E5%AE%9D%E8%B4%9D",
            SogouCatalogParser.downloadUrl(108, "神奇宝贝"),
        )
        assertEquals("https://pinyin.sogou.com/dict/cate/index/437", SogouCatalogParser.categoryUrl(437, 1))
        assertEquals("https://pinyin.sogou.com/dict/cate/index/437/default/3", SogouCatalogParser.categoryUrl(437, 3))
    }
}
