// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.handwriting

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SentenceGuessInferenceConfigTest {

    @Test
    fun resolveIntraOpThreadsScalesAndClampsAcrossCoreCounts() {
        assertEquals(2, SentenceGuessInference.resolveIntraOpThreads(0))
        assertEquals(2, SentenceGuessInference.resolveIntraOpThreads(1))
        assertEquals(2, SentenceGuessInference.resolveIntraOpThreads(2))
        assertEquals(2, SentenceGuessInference.resolveIntraOpThreads(4))
        assertEquals(3, SentenceGuessInference.resolveIntraOpThreads(6))
        assertEquals(4, SentenceGuessInference.resolveIntraOpThreads(8))
        assertEquals(4, SentenceGuessInference.resolveIntraOpThreads(10))
        assertEquals(4, SentenceGuessInference.resolveIntraOpThreads(12))
        assertEquals(4, SentenceGuessInference.resolveIntraOpThreads(16))
    }

    @Test
    fun cpuSessionConfigEnablesArenaAndBoundedSpinningWithoutBf16Fastmath() {
        assertTrue(SentenceGuessInference.CPU_ARENA_ALLOCATOR_ENABLED)
        assertEquals(1, SentenceGuessInference.INTER_OP_THREADS)
        val entries = SentenceGuessInference.CPU_SESSION_CONFIG_ENTRIES
        assertEquals("1", entries["session.intra_op.allow_spinning"])
        assertEquals("1", entries["session.force_spinning_stop"])
        assertEquals("500", entries["session.intra_op.spin_duration_us"])
        assertEquals("0", entries["session.inter_op.allow_spinning"])
        assertFalse("mlas.enable_gemm_fastmath_arm64_bfloat16" in entries)
    }
}
