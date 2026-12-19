// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ApkDeltaPatchTest {

    @Test
    fun roundTripSyntheticApkWithLargeUnchangedEntriesAndSigningBlock() {
        val dir = Files.createTempDirectory("zgpatch-test").toFile()
        try {
            val rnd = Random(42)
            val modelBytes = ByteArray(1_200_000).also { rnd.nextBytes(it) }
            val dictBytes = ByteArray(600_000).also { rnd.nextBytes(it) }
            val oldDex = ByteArray(40_000).also { rnd.nextBytes(it) }
            val newDex = ByteArray(42_000).also { rnd.nextBytes(it) }
            val addedRes = "new-resource-payload".repeat(200).toByteArray()

            val oldApk = File(dir, "old.apk")
            val newApk = File(dir, "new.apk")
            writeFakeSignedApk(
                file = oldApk,
                entries = linkedMapOf(
                    "assets/rerank/lm_step.ort" to modelBytes,
                    "assets/rime/dict.bin" to dictBytes,
                    "classes.dex" to oldDex,
                ),
                signingBlock = ByteArray(4096) { 0x11 },
            )
            writeFakeSignedApk(
                file = newApk,
                entries = linkedMapOf(
                    "assets/rime/dict.bin" to dictBytes,
                    "classes.dex" to newDex,
                    "assets/rerank/lm_step.ort" to modelBytes,
                    "res/extra.txt" to addedRes,
                ),
                signingBlock = ByteArray(4096) { 0x22 },
            )

            val patchFile = File(dir, "update.zgpatch")
            val header = ApkDeltaPatch.create(oldApk, newApk, patchFile, compress = true)
            assertTrue(header.isZlibCompressed)
            assertEquals(oldApk.length(), header.baseSize)
            assertEquals(newApk.length(), header.targetSize)
            // 1.8 MB 不变资源全部被 COPY 复用，补丁应当远小于完整包
            assertTrue(
                patchFile.length() < 120_000,
                "patch should be tiny, was ${patchFile.length()} vs full ${newApk.length()}",
            )

            val outApk = File(dir, "reconstructed.apk")
            val progress = mutableListOf<Long>()
            val result = ApkDeltaPatch.apply(
                baseFile = oldApk,
                patchFile = patchFile,
                outputFile = outApk,
                expectedBaseSha256Hex = header.baseSha256Hex,
                expectedTargetSha256Hex = header.targetSha256Hex,
                onProgress = { written, total ->
                    assertEquals(newApk.length(), total)
                    progress += written
                },
            )

            assertEquals(newApk.length(), result.targetSize)
            assertEquals(header.targetSha256Hex, result.targetSha256Hex)
            assertContentEquals(newApk.readBytes(), outApk.readBytes())
            assertTrue(progress.first() == 0L && progress.last() == newApk.length())
            assertTrue(progress.zipWithNext().all { (a, b) -> a <= b })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun roundTripUncompressedAndNonZipFallback() {
        val dir = Files.createTempDirectory("zgpatch-raw").toFile()
        try {
            val oldFile = File(dir, "old.bin").apply { writeBytes(ByteArray(2048) { (it % 251).toByte() }) }
            val newFile = File(dir, "new.bin").apply { writeBytes(ByteArray(3000) { ((it * 7) % 251).toByte() }) }
            val patchFile = File(dir, "raw.zgpatch")

            val header = ApkDeltaPatch.create(oldFile, newFile, patchFile, compress = false)
            assertFalse(header.isZlibCompressed)

            val outFile = File(dir, "out.bin")
            val res = ApkDeltaPatch.apply(oldFile, patchFile, outFile)
            assertEquals(newFile.length(), res.targetSize)
            assertContentEquals(newFile.readBytes(), outFile.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsCorruptedBaseOrHeaderMismatchAndCleansOutput() {
        val dir = Files.createTempDirectory("zgpatch-err").toFile()
        try {
            val rnd = Random(7)
            val shared = ByteArray(100_000).also { rnd.nextBytes(it) }
            val oldApk = File(dir, "old.apk")
            val newApk = File(dir, "new.apk")
            writeFakeSignedApk(oldApk, linkedMapOf("assets/a.bin" to shared, "classes.dex" to byteArrayOf(1, 2, 3)), ByteArray(64))
            writeFakeSignedApk(newApk, linkedMapOf("assets/a.bin" to shared, "classes.dex" to byteArrayOf(4, 5, 6)), ByteArray(64))

            val patchFile = File(dir, "p.zgpatch")
            val header = ApkDeltaPatch.create(oldApk, newApk, patchFile)

            // 1. 预期基准摘要不一致
            val out1 = File(dir, "out1.apk")
            assertFailsWith<IOException> {
                ApkDeltaPatch.apply(oldApk, patchFile, out1, expectedBaseSha256Hex = "0".repeat(64))
            }
            assertFalse(out1.exists())

            // 2. 预期目标摘要不一致
            val out2 = File(dir, "out2.apk")
            assertFailsWith<IOException> {
                ApkDeltaPatch.apply(oldApk, patchFile, out2, expectedTargetSha256Hex = "f".repeat(64))
            }
            assertFalse(out2.exists())

            // 3. 基准文件同长度但内容被篡改：合成后目标 SHA-256 必须拦下并删掉残留文件
            val tamperedBase = File(dir, "tampered.apk").apply {
                val bytes = oldApk.readBytes()
                bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0xFF).toByte()
                writeBytes(bytes)
            }
            val out3 = File(dir, "out3.apk")
            assertFailsWith<IOException> {
                ApkDeltaPatch.apply(tamperedBase, patchFile, out3)
            }
            assertFalse(out3.exists())

            // 4. 截断补丁
            val truncated = File(dir, "trunc.zgpatch").apply {
                val raw = patchFile.readBytes()
                writeBytes(raw.copyOf(raw.size / 2))
            }
            val out4 = File(dir, "out4.apk")
            assertFailsWith<IOException> {
                ApkDeltaPatch.apply(oldApk, truncated, out4)
            }
            assertFalse(out4.exists())

            // 5. 未知标记位
            val badFlags = File(dir, "badflags.zgpatch").apply {
                val raw = patchFile.readBytes()
                raw[8] = 0x04
                writeBytes(raw)
            }
            assertFailsWith<IOException> {
                ApkDeltaPatch.readHeader(badFlags)
            }

            // 6. 取消回调中断时必须清理输出文件
            val out5 = File(dir, "out5.apk")
            assertFailsWith<IllegalStateException> {
                var calls = 0
                ApkDeltaPatch.apply(
                    baseFile = oldApk,
                    patchFile = patchFile,
                    outputFile = out5,
                    expectedBaseSha256Hex = header.baseSha256Hex,
                    checkCancelled = {
                        if (++calls >= 2) throw IllegalStateException("cancelled")
                    },
                )
            }
            assertFalse(out5.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsOutOfBoundsCopyInstruction() {
        val dir = Files.createTempDirectory("zgpatch-oob").toFile()
        try {
            val baseFile = File(dir, "base.bin").apply { writeBytes(ByteArray(128) { 1 }) }
            val baseSha = hexToBytes(ApkDeltaPatch.sha256Hex(baseFile))
            val fakeTargetSha = ByteArray(32) { 2 }

            val patchFile = File(dir, "oob.zgpatch")
            val payload = ByteArrayOutputStream().apply {
                // OP_COPY offset=100, length=64 (100+64 > 128)
                write(1)
                val bb = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                bb.putLong(100L)
                bb.putLong(64L)
                write(bb.array())
                write(0)
            }.toByteArray()

            val hdr = ByteBuffer.allocate(ApkDeltaPatch.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("ZGPATCH1".toByteArray(Charsets.US_ASCII))
                putInt(0) // raw
                putLong(128L)
                put(baseSha)
                putLong(64L)
                put(fakeTargetSha)
            }.array()
            patchFile.writeBytes(hdr + payload)

            val out = File(dir, "out.bin")
            assertFailsWith<IOException> {
                ApkDeltaPatch.apply(baseFile, patchFile, out)
            }
            assertFalse(out.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 构造带模拟 APK v2 签名块（插在 Central Directory 之前并修正 EOCD 偏移）的伪 APK。 */
    private fun writeFakeSignedApk(
        file: File,
        entries: Map<String, ByteArray>,
        signingBlock: ByteArray,
    ) {
        val rawZip = ByteArrayOutputStream()
        ZipOutputStream(rawZip).use { zos ->
            for ((name, data) in entries) {
                val entry = ZipEntry(name).apply { time = 0L }
                zos.putNextEntry(entry)
                zos.write(data)
                zos.closeEntry()
            }
        }
        val zipBytes = rawZip.toByteArray()
        // 找到 EOCD（文件尾 22 字节，无注释）
        val eocdPos = zipBytes.size - 22
        val bb = ByteBuffer.wrap(zipBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x06054b50, bb.getInt(eocdPos))
        val cdOffset = bb.getInt(eocdPos + 16)
        // 在 Central Directory 之前插入模拟 APK Signing Block，并把 EOCD 的 cdOffset 后移
        val beforeCd = zipBytes.copyOfRange(0, cdOffset)
        val cdAndEocd = zipBytes.copyOfRange(cdOffset, zipBytes.size)
        val newEocdPos = cdAndEocd.size - 22
        ByteBuffer.wrap(cdAndEocd).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(newEocdPos + 16, cdOffset + signingBlock.size)
        file.writeBytes(beforeCd + signingBlock + cdAndEocd)
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
