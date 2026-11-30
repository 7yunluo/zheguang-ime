// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 搜狗词库站的一个分类。 */
data class SogouCategory(val id: Int, val name: String)

/** 分类分组（城市信息、游戏、科学…）以及组下的分类。 */
data class SogouCategoryGroup(val id: Int, val name: String, val items: List<SogouCategory>)

/** 分类页里的一个词库。 */
data class SogouDictionary(
    val id: Int,
    val name: String,
    val downloads: Int,
    val updated: String,
    val sample: String,
)

/** 分类页的一页：词库列表与总页数。 */
data class SogouDictionaryPage(val items: List<SogouDictionary>, val pages: Int)

/** 搜狗词库站（pinyin.sogou.com/dict）的页面解析。 */
object SogouCatalogParser {

    private val GROUP_TITLE = Regex(
        """<div class=['"]dict_category_list_title[^'"]*['"]>\s*<a href=['"]/dict/cate/index/(\d+)[^'"]*['"][^>]*>([^<]+)</a>""",
    )
    private val CATEGORY_LINK = Regex(
        """<a href=['"]/dict/cate/index/(\d+)[^'"]*['"][^>]*>([^<]{1,20})</a>""",
    )
    private val DICTIONARY_BLOCK = Regex("""class="dict_detail_block""")
    private val DETAIL_ID = Regex("""/dict/detail/index/(\d+)""")
    private val DETAIL_NAME = Regex(
        """<div class=['"]detail_title['"]>\s*<a href=['"]/dict/detail/index/\d+['"][^>]*>([^<]+)</a>""",
    )
    private val DOWNLOADS = Regex("""下载次数：</div>\s*<div class="show_content">\s*(\d+)\s*</div>""")
    private val UPDATED = Regex("""更新时间：</div>\s*<div class="show_content">\s*([0-9-]{6,10})""")
    private val SAMPLE = Regex("""词条样例：</div>\s*<div class="show_content">\s*([^<]{0,200})</div>""")
    private val PAGES = Regex("""/dict/cate/index/\d+/default/(\d+)""")

    /** 首页的分类分组。 */
    fun parseGroups(html: String): List<SogouCategoryGroup> {
        val titles = GROUP_TITLE.findAll(html).toList()
        val groups = ArrayList<SogouCategoryGroup>(titles.size)
        for ((index, title) in titles.withIndex()) {
            val start = title.range.last + 1
            val end = titles.getOrNull(index + 1)?.range?.first ?: html.length
            val block = html.substring(start, minOf(end, html.length))
            val items = CATEGORY_LINK.findAll(block)
                .map { SogouCategory(it.groupValues[1].toInt(), unescape(it.groupValues[2]).trim()) }
                .distinctBy { it.id }
                .toList()
            if (items.isNotEmpty()) {
                groups.add(SogouCategoryGroup(title.groupValues[1].toInt(), unescape(title.groupValues[2]).trim(), items))
            }
        }
        return groups
    }

    /** 分类页的词库列表与总页数。 */
    fun parseDictionaries(html: String): SogouDictionaryPage {
        val starts = DICTIONARY_BLOCK.findAll(html).map { it.range.first }.toList()
        val items = ArrayList<SogouDictionary>(starts.size)
        for ((index, start) in starts.withIndex()) {
            val end = starts.getOrNull(index + 1) ?: html.length
            val block = html.substring(start, end)
            val id = DETAIL_ID.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val name = DETAIL_NAME.find(block)?.groupValues?.get(1)?.let { unescape(it).trim() }
            if (name.isNullOrEmpty()) continue
            items.add(
                SogouDictionary(
                    id = id,
                    name = name,
                    downloads = DOWNLOADS.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                    updated = UPDATED.find(block)?.groupValues?.get(1)?.trim().orEmpty(),
                    sample = SAMPLE.find(block)?.groupValues?.get(1)?.let { unescape(it).trim() }.orEmpty(),
                ),
            )
        }
        val pages = PAGES.findAll(html).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 1
        return SogouDictionaryPage(items, maxOf(pages, 1))
    }

    /** 词库下载地址。 */
    fun downloadUrl(id: Int, name: String): String =
        "https://pinyin.sogou.com/d/dict/download_cell.php?id=$id&name=${encode(name)}"

    /** 分类页地址。 */
    fun categoryUrl(id: Int, page: Int): String =
        if (page <= 1) {
            "https://pinyin.sogou.com/dict/cate/index/$id"
        } else {
            "https://pinyin.sogou.com/dict/cate/index/$id/default/$page"
        }

    /** 首页地址。 */
    const val HOME_URL = "https://pinyin.sogou.com/dict/"

    private fun unescape(text: String): String = text
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")

    /** 百分号编码，与站内链接一致（空格用 %20）。 */
    private fun encode(text: String): String = buildString {
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 0xff
            val plain = value in 'a'.code..'z'.code || value in 'A'.code..'Z'.code ||
                value in '0'.code..'9'.code || value == '-'.code || value == '_'.code ||
                value == '.'.code || value == '~'.code
            if (plain) {
                append(value.toChar())
            } else {
                append('%').append(HEX[value shr 4]).append(HEX[value and 0x0f])
            }
        }
    }

    private const val HEX = "0123456789ABCDEF"
}
