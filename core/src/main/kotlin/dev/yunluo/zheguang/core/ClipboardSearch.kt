// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale

/** 搜索命中在预览文本中的高亮区间 `[start, endExclusive)`。 */
data class ClipboardMatchRange(
    val start: Int,
    val endExclusive: Int,
)

/** 单条剪贴板搜索命中结果。 */
data class ClipboardSearchHit<T>(
    val item: T,
    val matchRanges: List<ClipboardMatchRange>,
    val tier: Int,
)

/**
 * 剪贴板跨端一致的纯函数搜索实现：
 * - 按空白拆分为多个关键词，大小写不敏感 AND 匹配；
 * - 可匹配正文文本、来源设备名与附加检索文本（如图片名）；
 * - 排序：完整短语命中正文 > 全部分词命中正文 > 结合来源设备命中，同级保持原有时间倒序；
 * - 返回合并后的正文高亮区间，供界面直接高亮。
 */
object ClipboardSearch {

    private val WHITESPACE = Regex("\\s+")

    /** 拆分并规范化查询关键词（去首尾空白、转小写、去重保序）。 */
    fun tokenize(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>()
        for (part in trimmed.split(WHITESPACE)) {
            if (part.isNotEmpty()) {
                seen += part.lowercase(Locale.ROOT)
            }
        }
        return seen.toList()
    }

    /**
     * 对剪贴板条目列表执行搜索。
     *
     * @param previewOf 界面实际展示的单行/预览文本（用于计算高亮区间，通常把换行替换为空格）
     * @param deviceOf 条目来源设备名称（本地为空或设备名，云端为来源设备名）
     */
    fun <T> search(
        items: List<T>,
        query: String,
        previewOf: (T) -> String,
        deviceOf: (T) -> String = { "" },
    ): List<ClipboardSearchHit<T>> {
        val tokens = tokenize(query)
        return rank(items, query, tokens, { previewOf(it).lowercase(Locale.ROOT) }, deviceOf) { item, text, tier ->
            ClipboardSearchHit(item, findHighlightRanges(text, tokens), tier)
        }
    }

    /** 滚动列表只对可见行计算高亮，正文由调用方缓存为小写。 */
    fun <T> rankedItems(
        items: List<T>,
        query: String,
        previewLowerOf: (T) -> String,
        deviceOf: (T) -> String,
    ): List<T> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return items
        return rank(items, query, tokens, previewLowerOf, deviceOf) { item, _, _ -> item }
    }

    private inline fun <T, R> rank(
        items: List<T>,
        query: String,
        tokens: List<String>,
        previewLowerOf: (T) -> String,
        deviceOf: (T) -> String,
        hit: (T, String, Int) -> R,
    ): List<R> {
        if (tokens.isEmpty()) return items.map { hit(it, "", 0) }
        val phrase = query.trim().lowercase(Locale.ROOT)
        val exact = ArrayList<R>()
        val words = ArrayList<R>()
        val devices = ArrayList<R>()
        nextItem@ for (item in items) {
            val text = previewLowerOf(item)
            if (text.contains(phrase)) {
                exact += hit(item, text, 0)
                continue
            }
            var device: String? = null
            for (token in tokens) {
                if (token == phrase || !text.contains(token)) {
                    if (device == null) device = deviceOf(item).trim().lowercase(Locale.ROOT)
                    if (!device.contains(token)) continue@nextItem
                }
            }
            if (device == null) words += hit(item, text, 1)
            else devices += hit(item, text, 2)
        }
        // 各组按原顺序追加，保留同级记录的时间顺序。
        exact.addAll(words)
        exact.addAll(devices)
        return exact
    }

    /** 计算所有命中 token 在文本中的区间并合并重叠或相邻区间。 */
    fun findHighlightRanges(textLower: String, tokensLower: List<String>): List<ClipboardMatchRange> {
        if (textLower.isEmpty() || tokensLower.isEmpty()) return emptyList()
        val raw = ArrayList<ClipboardMatchRange>()
        for (token in tokensLower) {
            if (token.isEmpty()) continue
            var startIndex = 0
            while (startIndex < textLower.length) {
                val found = textLower.indexOf(token, startIndex)
                if (found < 0) break
                val end = found + token.length
                raw += ClipboardMatchRange(found, end)
                startIndex = found + 1
            }
        }
        if (raw.isEmpty()) return emptyList()
        raw.sortWith(compareBy<ClipboardMatchRange> { it.start }.thenBy { it.endExclusive })
        val merged = ArrayList<ClipboardMatchRange>(raw.size)
        var cur = raw[0]
        for (i in 1 until raw.size) {
            val next = raw[i]
            if (next.start <= cur.endExclusive) {
                if (next.endExclusive > cur.endExclusive) {
                    cur = ClipboardMatchRange(cur.start, next.endExclusive)
                }
            } else {
                merged += cur
                cur = next
            }
        }
        merged += cur
        return merged
    }
}
