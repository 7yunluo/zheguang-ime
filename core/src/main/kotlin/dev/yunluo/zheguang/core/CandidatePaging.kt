// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 按候选宽度把候选列表切成若干页。 */
object CandidatePaging {

    /**
     * 算出每一页的起始下标。
     *
     * 每页按顺序尽量装满，宽度连同相邻两条之间的 [itemGap] 不超出 [available]，也不超过 [maxPerPage] 条；
     * 单条比 [available] 还宽时独占一页。
     */
    fun paginate(widths: List<Float>, available: Float, maxPerPage: Int, itemGap: Float = 0f): List<Int> {
        if (widths.isEmpty()) return emptyList()
        val limit = maxPerPage.coerceAtLeast(1)
        if (available <= 0f) return widths.indices.toList()
        val starts = ArrayList<Int>()
        var start = 0
        while (start < widths.size) {
            starts += start
            var used = 0f
            var count = 0
            while (start + count < widths.size && count < limit) {
                val next = used + widths[start + count] + if (count > 0) itemGap else 0f
                if (count > 0 && next > available) break
                used = next
                count++
            }
            start += count.coerceAtLeast(1)
        }
        return starts
    }

    /** 全局下标落在第几页。 */
    fun pageOf(starts: List<Int>, index: Int): Int {
        if (starts.isEmpty()) return 0
        var page = 0
        for (i in starts.indices) {
            if (starts[i] <= index) page = i else break
        }
        return page
    }

    /** 第 [page] 页有多少条，[total] 是候选总数。 */
    fun pageSize(starts: List<Int>, page: Int, total: Int): Int {
        if (starts.isEmpty()) return 0
        val current = page.coerceIn(0, starts.size - 1)
        val start = starts[current].coerceIn(0, total)
        val end = if (current + 1 < starts.size) starts[current + 1].coerceIn(start, total) else total
        return (end - start).coerceAtLeast(0)
    }
}
