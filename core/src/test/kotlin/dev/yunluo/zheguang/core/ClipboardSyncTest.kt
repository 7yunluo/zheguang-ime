// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ClipboardSyncTest {

    @Test
    fun `encode and decode roundtrip preserves multiline tabs backslashes and tombstones`() {
        val state = SyncClipboardState(
            entries = listOf(
                SyncClipboardEntry(
                    text = "第一行\n第二行\t带制表符\\反斜杠\r\n结尾 😀",
                    mime = "text/plain",
                    time = 1_700_000_000_123L,
                    device = "android-a1",
                ),
                SyncClipboardEntry(
                    text = "https://example.com/?a=1&b=2",
                    mime = "text/html",
                    time = 1_700_000_000_000L,
                    device = "android-b2",
                ),
            ),
            deleted = listOf(
                SyncClipboardTombstone(
                    keyHash = ClipboardSync.keyHash("old secret"),
                    deletedAt = 1_699_999_000_000L,
                ),
            ),
        )
        val encoded = ClipboardSync.encode(state)
        val decoded = ClipboardSync.decode(encoded)
        assertEquals(state, decoded)
    }

    @Test
    fun `merge caps remote history to latest single entry`() {
        val remote = SyncClipboardState(
            entries = (1..3).map { i ->
                SyncClipboardEntry(text = "remote-$i", time = 1000L + i, device = "dev-a")
            },
        )
        val local = listOf(
            SyncClipboardEntry(text = "local-new", time = 2000L, device = "dev-b"),
            SyncClipboardEntry(text = "remote-2", time = 1500L, device = "dev-b"),
        )
        val merged = ClipboardSync.merge(local, emptyList(), remote, now = 2500L)
        assertEquals(ClipboardSync.MAX_ENTRIES, merged.entries.size)
        assertEquals("local-new", merged.entries[0].text)
        assertEquals(2000L, merged.entries[0].time)
    }

    @Test
    fun `merge blocks deleted items until recopied with newer timestamp`() {
        val hash = ClipboardSync.keyHash("验证码 8899")
        val remote = SyncClipboardState(
            entries = listOf(
                SyncClipboardEntry(text = "验证码 8899", time = 1000L, device = "dev-a"),
            ),
        )
        val afterDelete = ClipboardSync.merge(
            localEntries = emptyList(),
            localDeleted = listOf(SyncClipboardTombstone(hash, deletedAt = 1500L)),
            remote = remote,
            now = 2000L,
        )
        assertTrue(afterDelete.entries.isEmpty())
        assertEquals(1, afterDelete.deleted.size)

        // 之后在别的设备重新复制同一文本（time > deletedAt），应重新出现
        val afterRecopy = ClipboardSync.merge(
            localEntries = listOf(SyncClipboardEntry(text = "验证码 8899", time = 3000L, device = "dev-a")),
            localDeleted = emptyList(),
            remote = afterDelete,
            now = 3500L,
        )
        assertEquals(1, afterRecopy.entries.size)
        assertEquals(3000L, afterRecopy.entries[0].time)
    }

    @Test
    fun `merge prunes expired tombstones and caps tombstone count`() {
        val now = 100_000_000_000L
        val expired = SyncClipboardTombstone("expired", now - ClipboardSync.TOMBSTONE_TTL_MS - 1L)
        val fresh = (1..40).map { i ->
            SyncClipboardTombstone("hash-$i", now - i * 1000L)
        }
        val merged = ClipboardSync.merge(emptyList(), fresh + expired, null, now = now)
        assertEquals(ClipboardSync.MAX_TOMBSTONES, merged.deleted.size)
        assertTrue(merged.deleted.none { it.keyHash == "expired" })
    }

    @Test
    fun `decode rejects empty or corrupted bytes`() {
        assertThrows(IllegalArgumentException::class.java) {
            ClipboardSync.decode(ByteArray(0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ClipboardSync.decode("not gzip".toByteArray())
        }
    }

    @Test
    fun `encode and decode preserves optional deviceName`() {
        val state = SyncClipboardState(
            entries = listOf(
                SyncClipboardEntry(
                    text = "来自折叠屏的剪贴板",
                    mime = "text/plain",
                    time = 1_700_000_000_500L,
                    device = "android-a1",
                    deviceName = "Xiaomi 18 Fold",
                ),
            ),
        )
        val decoded = ClipboardSync.decode(ClipboardSync.encode(state))
        assertEquals(state, decoded)
        assertEquals("Xiaomi 18 Fold", decoded.entries.single().displayDevice)
    }
}
