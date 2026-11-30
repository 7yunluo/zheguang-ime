// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.UserDictRepository
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 搜狗在线词库：抓分类、下一次、解析、装进我的词库。 */
@RunWith(AndroidJUnit4::class)
class SogouDictionaryTest {

    @Test
    fun 分类与词库列表能抓到() {
        val groups = SogouCatalogClient.groups(refresh = true)
        println("SOGOU[groups] ${groups.size} 组：${groups.take(3).map { "${it.name}(${it.items.size})" }}")
        assertTrue("应抓到分类分组", groups.isNotEmpty())
        val category = groups.first().items.first()
        val page = SogouCatalogClient.dictionaries(category.id, 1)
        println("SOGOU[page] ${category.name} ${page.items.size} 份 / ${page.pages} 页：${page.items.take(3).map { it.name }}")
        assertTrue("应抓到词库", page.items.isNotEmpty())
    }

    @Test
    fun 下载一份装进我的词库() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val page = SogouCatalogClient.dictionaries(437, 1)
        val item = page.items.first { it.name.contains("神奇宝贝") || it.id == 108 }
        val scel = SogouCatalogClient.download(item)
        println("SOGOU[scel] ${scel.name} ${scel.entries.size} 条，前三条=${scel.entries.take(3).map { "${it.word}/${it.syllables.joinToString("'")}" }}")
        assertTrue("应解析出词条", scel.entries.size > 100)

        val repository = UserDictRepository(context.filesDir)
        val dictionary = repository.installDictionary(
            UserDictRepository.DictionaryMeta(
                id = "sogou-${item.id}",
                title = item.name,
                summary = "测试",
                license = "搜狗网友词库",
                source = UserDictRepository.SOURCE_DOWNLOAD,
            ),
            scel.toDictionaryText(),
        )
        println("SOGOU[installed] ${dictionary.title} ${dictionary.count} 词 ${dictionary.bytes} 字节")
        assertTrue("应装进词库", dictionary.count > 100)
        repository.removeDictionary("sogou-${item.id}")
    }
}
