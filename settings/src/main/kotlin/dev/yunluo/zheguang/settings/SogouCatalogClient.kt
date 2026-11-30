// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import dev.yunluo.zheguang.core.ScelDictionary
import dev.yunluo.zheguang.core.ScelParser
import dev.yunluo.zheguang.core.SogouCatalogParser
import dev.yunluo.zheguang.core.SogouCategoryGroup
import dev.yunluo.zheguang.core.SogouDictionary
import dev.yunluo.zheguang.core.SogouDictionaryPage

/** 搜狗词库站（pinyin.sogou.com/dict）的抓取与解析。 */
internal object SogouCatalogClient {

    private var groups: List<SogouCategoryGroup>? = null
    private val pages = HashMap<Pair<Int, Int>, SogouDictionaryPage>()

    /** 首页的分类分组；[refresh] 为真时重新抓。 */
    @Synchronized
    fun groups(refresh: Boolean = false): List<SogouCategoryGroup> {
        if (!refresh) groups?.let { return it }
        val html = fetcher.text(SogouCatalogParser.HOME_URL)
        val parsed = SogouCatalogParser.parseGroups(html)
        check(parsed.isNotEmpty()) { "分类页解析失败" }
        groups = parsed
        pages.clear()
        return parsed
    }

    /** 某个分类第 [page] 页的词库。 */
    @Synchronized
    fun dictionaries(categoryId: Int, page: Int): SogouDictionaryPage {
        pages[categoryId to page]?.let { return it }
        val html = fetcher.text(SogouCatalogParser.categoryUrl(categoryId, page))
        val parsed = SogouCatalogParser.parseDictionaries(html)
        pages[categoryId to page] = parsed
        return parsed
    }

    /** 下载并解析一份细胞词库。 */
    fun download(dictionary: SogouDictionary, onProgress: (Float) -> Unit = {}): ScelDictionary {
        val bytes = fetcher.bytes(SogouCatalogParser.downloadUrl(dictionary.id, dictionary.name), onProgress)
        return ScelParser.parse(bytes)
    }

    /** 换掉底层抓取实现，供测试注入。 */
    var fetcher: Fetcher = HttpFetcher

    /** 抓取网页与文件。 */
    interface Fetcher {
        fun text(url: String): String
        fun bytes(url: String, onProgress: (Float) -> Unit): ByteArray
    }

    private object HttpFetcher : Fetcher {
        override fun text(url: String): String = DictionaryDownloader.download(url) {}

        override fun bytes(url: String, onProgress: (Float) -> Unit): ByteArray =
            DictionaryDownloader.bytes(url, onProgress)
    }
}
