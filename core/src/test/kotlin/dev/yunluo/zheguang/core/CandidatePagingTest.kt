// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CandidatePagingTest {

    @Test
    fun `empty list has no page`() {
        assertEquals(emptyList(), CandidatePaging.paginate(emptyList(), available = 400f, maxPerPage = 9))
    }

    @Test
    fun `everything fitting stays on one page`() {
        val widths = List(5) { 40f }
        assertEquals(listOf(0), CandidatePaging.paginate(widths, available = 300f, maxPerPage = 9))
    }

    @Test
    fun `width splits pages`() {
        val widths = List(5) { 10f }
        assertEquals(listOf(0, 3), CandidatePaging.paginate(widths, available = 35f, maxPerPage = 9))
    }

    @Test
    fun `max per page splits pages`() {
        val widths = List(7) { 1f }
        assertEquals(listOf(0, 3, 6), CandidatePaging.paginate(widths, available = 100f, maxPerPage = 3))
    }

    @Test
    fun `max per page is at least one`() {
        val widths = List(3) { 1f }
        assertEquals(listOf(0, 1, 2), CandidatePaging.paginate(widths, available = 100f, maxPerPage = 0))
    }

    @Test
    fun `oversize item takes a page of its own`() {
        val widths = listOf(50f, 10f, 10f)
        assertEquals(listOf(0, 1), CandidatePaging.paginate(widths, available = 30f, maxPerPage = 9))
    }

    @Test
    fun `zero available width puts one item per page`() {
        val widths = List(3) { 10f }
        assertEquals(listOf(0, 1, 2), CandidatePaging.paginate(widths, available = 0f, maxPerPage = 9))
    }

    @Test
    fun `page of a global index`() {
        val starts = listOf(0, 3, 6)
        assertEquals(0, CandidatePaging.pageOf(starts, 0))
        assertEquals(0, CandidatePaging.pageOf(starts, 2))
        assertEquals(1, CandidatePaging.pageOf(starts, 3))
        assertEquals(1, CandidatePaging.pageOf(starts, 5))
        assertEquals(2, CandidatePaging.pageOf(starts, 6))
        assertEquals(2, CandidatePaging.pageOf(starts, 99))
        assertEquals(0, CandidatePaging.pageOf(starts, -1))
    }

    @Test
    fun `page of an index without pages`() {
        assertEquals(0, CandidatePaging.pageOf(emptyList(), 4))
    }

    @Test
    fun `page size stops at the next page and at the total`() {
        val starts = listOf(0, 3, 6)
        assertEquals(3, CandidatePaging.pageSize(starts, 0, 7))
        assertEquals(3, CandidatePaging.pageSize(starts, 1, 7))
        assertEquals(1, CandidatePaging.pageSize(starts, 2, 7))
        assertEquals(0, CandidatePaging.pageSize(emptyList(), 0, 7))
    }

    @Test
    fun `page size clamps out of range pages`() {
        val starts = listOf(0, 3, 6)
        assertEquals(3, CandidatePaging.pageSize(starts, -2, 7))
        assertEquals(1, CandidatePaging.pageSize(starts, 9, 7))
        assertEquals(0, CandidatePaging.pageSize(starts, 0, 0))
    }

    @Test
    fun `every item belongs to exactly one page`() {
        val widths = listOf(30f, 12f, 48f, 8f, 8f, 26f, 5f)
        val starts = CandidatePaging.paginate(widths, available = 60f, maxPerPage = 4)
        assertEquals(0, starts.first())
        val covered = starts.indices.sumOf { CandidatePaging.pageSize(starts, it, widths.size) }
        assertEquals(widths.size, covered)
        starts.zipWithNext().forEach { (a, b) -> assertTrue(b > a) }
    }

    @Test
    fun `gap between items counts toward page width`() {
        val widths = List(5) { 51f }
        assertEquals(listOf(0), CandidatePaging.paginate(widths, available = 267f, maxPerPage = 9))
        assertEquals(listOf(0, 4), CandidatePaging.paginate(widths, available = 267f, maxPerPage = 9, itemGap = 4f))
    }
}
