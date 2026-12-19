// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * APK 字节块复用增量补丁（格式 `zgpatch1`）。
 *
 * 原理：APK 中绝大多数大体积静态文件（模型、词库、原生库）在常规版本更新中未发生变化，
 * 补丁仅记录「从本机已装 APK 指定偏移复制」的指令以及变更条目的原始字节，合成出的新版 APK
 * 与发布端已签名文件逐字节完全一致，天然保持 APK v2/v3 签名有效。
 *
 * 二进制格式（小端序）：
 * - 头部（92 字节，未压缩）：
 *   - `0..7`   : 魔数 `"ZGPATCH1"`
 *   - `8..11`  : `flags`（bit 0 = payload 经 zlib 压缩，其余位保留且必须为 0）
 *   - `12..19` : `baseSize`（旧 APK 字节数）
 *   - `20..51` : `baseSha256`（旧 APK 32 字节 SHA-256）
 *   - `52..59` : `targetSize`（目标新 APK 字节数）
 *   - `60..91` : `targetSha256`（目标新 APK 32 字节 SHA-256）
 * - 载荷（从第 92 字节开始，按 `flags` 决定是否 zlib 解压）：
 *   - `0x00` (`OP_EOF`)：结束标记
 *   - `0x01` (`OP_COPY`) + `oldOffset: int64` + `length: int64`：从旧 APK 拷贝一段原始字节
 *   - `0x02` (`OP_LITERAL`) + `length: int64` + `data[length]`：写入一段新字节
 */
object ApkDeltaPatch {

    const val FORMAT_ID: String = "zgpatch1"
    const val HEADER_SIZE: Int = 92
    const val FLAG_ZLIB: Int = 1

    private val MAGIC: ByteArray = "ZGPATCH1".toByteArray(Charsets.US_ASCII)
    private const val KNOWN_FLAGS_MASK: Int = FLAG_ZLIB

    private const val OP_EOF: Int = 0
    private const val OP_COPY: Int = 1
    private const val OP_LITERAL: Int = 2

    private const val IO_BUFFER_SIZE: Int = 64 * 1024
    private const val PROGRESS_STEP_BYTES: Long = 512L * 1024L

    private const val ZIP_EOCD_SIG: Int = 0x06054b50
    private const val ZIP_CD_SIG: Int = 0x02014b50
    private const val ZIP_LFH_SIG: Int = 0x04034b50

    data class Header(
        val flags: Int,
        val baseSize: Long,
        val baseSha256Hex: String,
        val targetSize: Long,
        val targetSha256Hex: String,
    ) {
        val isZlibCompressed: Boolean
            get() = (flags and FLAG_ZLIB) != 0
    }

    data class ApplyResult(
        val targetSize: Long,
        val targetSha256Hex: String,
    )

    /** 读取并校验补丁头部。 */
    fun readHeader(patchFile: File): Header {
        if (!patchFile.isFile) throw IOException("找不到补丁文件")
        FileInputStream(patchFile).use { fis ->
            val raw = ByteArray(HEADER_SIZE)
            readExact(fis, raw, 0, HEADER_SIZE)
            return parseHeader(raw)
        }
    }

    /** 计算文件的小写十六进制 SHA-256。 */
    fun sha256Hex(file: File, checkCancelled: (() -> Unit)? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                checkCancelled?.invoke()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return bytesToHex(digest.digest())
    }

    /**
     * 将补丁应用到 [baseFile]，流式写出逐字节还原的目标 APK 至 [outputFile]。
     *
     * 合成过程中实时计算输出文件的 SHA-256，并在结束时核对字节长度与摘要；
     * 若中途出错或被取消，会自动删除未完成的 [outputFile]。
     */
    fun apply(
        baseFile: File,
        patchFile: File,
        outputFile: File,
        expectedBaseSha256Hex: String? = null,
        expectedTargetSha256Hex: String? = null,
        checkCancelled: (() -> Unit)? = null,
        onProgress: ((written: Long, total: Long) -> Unit)? = null,
    ): ApplyResult {
        if (!baseFile.isFile) throw IOException("找不到本地基准安装包")
        if (!patchFile.isFile) throw IOException("找不到补丁文件")

        var succeeded = false
        try {
            FileInputStream(patchFile).use { patchFis ->
                val rawHeader = ByteArray(HEADER_SIZE)
                readExact(patchFis, rawHeader, 0, HEADER_SIZE)
                val header = parseHeader(rawHeader)

                if (baseFile.length() != header.baseSize) {
                    throw IOException("基准安装包大小不匹配（期望 ${header.baseSize}，实际 ${baseFile.length()}）")
                }
                if (expectedBaseSha256Hex != null &&
                    !header.baseSha256Hex.equals(expectedBaseSha256Hex.trim(), ignoreCase = true)
                ) {
                    throw IOException("补丁基准校验与当前已装版本不匹配")
                }
                if (expectedTargetSha256Hex != null &&
                    !header.targetSha256Hex.equals(expectedTargetSha256Hex.trim(), ignoreCase = true)
                ) {
                    throw IOException("补丁目标校验与清单不一致")
                }

                outputFile.parentFile?.mkdirs()
                val inflater = if (header.isZlibCompressed) Inflater(false) else null
                try {
                    val bufferedPatch = BufferedInputStream(patchFis, IO_BUFFER_SIZE)
                    val payloadIn: InputStream = if (inflater != null) {
                        BufferedInputStream(InflaterInputStream(bufferedPatch, inflater, IO_BUFFER_SIZE), IO_BUFFER_SIZE)
                    } else {
                        bufferedPatch
                    }

                    val digest = MessageDigest.getInstance("SHA-256")
                    val copyBuf = ByteArray(IO_BUFFER_SIZE)
                    val argBuf = ByteArray(16)
                    var written = 0L
                    var lastReported = 0L

                    RandomAccessFile(baseFile, "r").use { baseRaf ->
                        BufferedOutputStream(FileOutputStream(outputFile), IO_BUFFER_SIZE).use { out ->
                            onProgress?.invoke(0L, header.targetSize)
                            var sawEof = false
                            while (true) {
                                checkCancelled?.invoke()
                                val op = payloadIn.read()
                                if (op < 0) throw EOFException("补丁意外结束（缺少结束标记）")
                                when (op) {
                                    OP_EOF -> {
                                        sawEof = true
                                        break
                                    }

                                    OP_COPY -> {
                                        readExact(payloadIn, argBuf, 0, 16)
                                        val oldOffset = readLongLE(argBuf, 0)
                                        val length = readLongLE(argBuf, 8)
                                        if (oldOffset < 0 || length <= 0 || oldOffset > header.baseSize - length) {
                                            throw IOException("补丁复制区间越界（offset=$oldOffset, length=$length）")
                                        }
                                        if (written > header.targetSize - length) {
                                            throw IOException("补丁输出长度超出预期")
                                        }
                                        baseRaf.seek(oldOffset)
                                        var remaining = length
                                        while (remaining > 0L) {
                                            checkCancelled?.invoke()
                                            val want = minOf(remaining, copyBuf.size.toLong()).toInt()
                                            val n = baseRaf.read(copyBuf, 0, want)
                                            if (n < 0) throw EOFException("读取本地基准安装包失败")
                                            out.write(copyBuf, 0, n)
                                            digest.update(copyBuf, 0, n)
                                            remaining -= n
                                            written += n
                                            if (written - lastReported >= PROGRESS_STEP_BYTES) {
                                                lastReported = written
                                                onProgress?.invoke(written, header.targetSize)
                                            }
                                        }
                                    }

                                    OP_LITERAL -> {
                                        readExact(payloadIn, argBuf, 0, 8)
                                        val length = readLongLE(argBuf, 0)
                                        if (length <= 0) {
                                            throw IOException("补丁字面量长度无效（length=$length）")
                                        }
                                        if (written > header.targetSize - length) {
                                            throw IOException("补丁输出长度超出预期")
                                        }
                                        var remaining = length
                                        while (remaining > 0L) {
                                            checkCancelled?.invoke()
                                            val want = minOf(remaining, copyBuf.size.toLong()).toInt()
                                            val n = payloadIn.read(copyBuf, 0, want)
                                            if (n < 0) throw EOFException("补丁数据截断")
                                            out.write(copyBuf, 0, n)
                                            digest.update(copyBuf, 0, n)
                                            remaining -= n
                                            written += n
                                            if (written - lastReported >= PROGRESS_STEP_BYTES) {
                                                lastReported = written
                                                onProgress?.invoke(written, header.targetSize)
                                            }
                                        }
                                    }

                                    else -> throw IOException("未知的补丁指令：0x${op.toString(16)}")
                                }
                            }
                            if (!sawEof || written != header.targetSize) {
                                throw IOException("合成大小不匹配（期望 ${header.targetSize}，实际 $written）")
                            }
                            out.flush()
                        }
                    }

                    val actualSha = bytesToHex(digest.digest())
                    if (actualSha != header.targetSha256Hex) {
                        throw IOException("合成结果校验失败")
                    }
                    onProgress?.invoke(written, header.targetSize)
                    succeeded = true
                    return ApplyResult(targetSize = written, targetSha256Hex = actualSha)
                } finally {
                    inflater?.end()
                }
            }
        } finally {
            if (!succeeded) {
                outputFile.delete()
            }
        }
    }

    /**
     * 为两个 APK（ZIP 文件）生成 `zgpatch1` 增量补丁（供单测与工具复用）。
     */
    fun create(
        baseFile: File,
        targetFile: File,
        outputPatchFile: File,
        compress: Boolean = true,
    ): Header {
        if (!baseFile.isFile) throw IOException("找不到旧文件：${baseFile.path}")
        if (!targetFile.isFile) throw IOException("找不到新文件：${targetFile.path}")

        val baseSize = baseFile.length()
        val targetSize = targetFile.length()
        if (targetSize <= 0L) throw IOException("目标文件为空")

        val baseShaBytes = sha256Bytes(baseFile)
        val targetShaBytes = sha256Bytes(targetFile)
        val flags = if (compress) FLAG_ZLIB else 0

        val baseEntries = scanZipEntries(baseFile)
        val targetEntries = scanZipEntries(targetFile).sortedBy { it.headerOffset }

        val baseIndex = HashMap<Pair<Int, Long>, MutableList<ZipEntryRange>>(baseEntries.size)
        for (entry in baseEntries) {
            if (entry.compressSize > 0L) {
                baseIndex.getOrPut(entry.crc to entry.compressSize) { ArrayList() }.add(entry)
            }
        }

        val matches = ArrayList<CopyMatch>()
        RandomAccessFile(baseFile, "r").use { baseRaf ->
            RandomAccessFile(targetFile, "r").use { targetRaf ->
                for (entry in targetEntries) {
                    if (entry.compressSize <= 0L) continue
                    val candidates = baseIndex[entry.crc to entry.compressSize] ?: continue
                    for (cand in candidates) {
                        if (rangesEqual(baseRaf, cand.dataStart, targetRaf, entry.dataStart, entry.compressSize)) {
                            val newHdrLen = entry.dataStart - entry.headerOffset
                            val oldHdrLen = cand.dataStart - cand.headerOffset
                            if (newHdrLen == oldHdrLen &&
                                newHdrLen > 0L &&
                                rangesEqual(baseRaf, cand.headerOffset, targetRaf, entry.headerOffset, newHdrLen)
                            ) {
                                matches.add(CopyMatch(entry.headerOffset, entry.dataEnd, cand.headerOffset))
                            } else {
                                matches.add(CopyMatch(entry.dataStart, entry.dataEnd, cand.dataStart))
                            }
                            break
                        }
                    }
                }
            }
        }

        matches.sortBy { it.newStart }
        val ops = ArrayList<PatchOp>(matches.size * 2 + 2)
        var pos = 0L
        for (m in matches) {
            if (m.newEnd <= pos) continue
            var ns = m.newStart
            var os = m.oldStart
            if (ns < pos) {
                val shift = pos - ns
                ns += shift
                os += shift
            }
            if (ns > pos) {
                ops.add(PatchOp.Literal(pos, ns - pos))
            }
            val len = m.newEnd - ns
            val prev = ops.lastOrNull()
            if (prev is PatchOp.Copy && prev.oldOffset + prev.length == os) {
                ops[ops.lastIndex] = PatchOp.Copy(prev.oldOffset, prev.length + len)
            } else {
                ops.add(PatchOp.Copy(os, len))
            }
            pos = m.newEnd
        }
        if (pos < targetSize) {
            ops.add(PatchOp.Literal(pos, targetSize - pos))
        }

        outputPatchFile.parentFile?.mkdirs()
        FileOutputStream(outputPatchFile).use { fos ->
            val hdr = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            hdr.put(MAGIC)
            hdr.putInt(flags)
            hdr.putLong(baseSize)
            hdr.put(baseShaBytes)
            hdr.putLong(targetSize)
            hdr.put(targetShaBytes)
            fos.write(hdr.array())

            val deflater = if (compress) Deflater(Deflater.DEFAULT_COMPRESSION, false) else null
            try {
                val payloadOut: OutputStream = if (deflater != null) {
                    BufferedOutputStream(DeflaterOutputStream(fos, deflater, IO_BUFFER_SIZE), IO_BUFFER_SIZE)
                } else {
                    BufferedOutputStream(fos, IO_BUFFER_SIZE)
                }
                payloadOut.use { out ->
                    val buf = ByteArray(IO_BUFFER_SIZE)
                    val arg = ByteArray(16)
                    RandomAccessFile(targetFile, "r").use { targetRaf ->
                        for (op in ops) {
                            when (op) {
                                is PatchOp.Copy -> {
                                    out.write(OP_COPY)
                                    writeLongLE(arg, 0, op.oldOffset)
                                    writeLongLE(arg, 8, op.length)
                                    out.write(arg, 0, 16)
                                }

                                is PatchOp.Literal -> {
                                    out.write(OP_LITERAL)
                                    writeLongLE(arg, 0, op.length)
                                    out.write(arg, 0, 8)
                                    targetRaf.seek(op.targetOffset)
                                    var remaining = op.length
                                    while (remaining > 0L) {
                                        val want = minOf(remaining, buf.size.toLong()).toInt()
                                        val n = targetRaf.read(buf, 0, want)
                                        if (n < 0) throw EOFException("读取目标文件失败")
                                        out.write(buf, 0, n)
                                        remaining -= n
                                    }
                                }
                            }
                        }
                    }
                    out.write(OP_EOF)
                    out.flush()
                }
            } finally {
                deflater?.end()
            }
        }

        return Header(
            flags = flags,
            baseSize = baseSize,
            baseSha256Hex = bytesToHex(baseShaBytes),
            targetSize = targetSize,
            targetSha256Hex = bytesToHex(targetShaBytes),
        )
    }

    private data class ZipEntryRange(
        val crc: Int,
        val headerOffset: Long,
        val dataStart: Long,
        val dataEnd: Long,
        val compressSize: Long,
    )

    private data class CopyMatch(
        val newStart: Long,
        val newEnd: Long,
        val oldStart: Long,
    )

    private sealed interface PatchOp {
        data class Copy(val oldOffset: Long, val length: Long) : PatchOp
        data class Literal(val targetOffset: Long, val length: Long) : PatchOp
    }

    private fun scanZipEntries(file: File): List<ZipEntryRange> {
        val fileLen = file.length()
        if (fileLen < 22L) return emptyList()
        RandomAccessFile(file, "r").use { raf ->
            val tailLen = minOf(fileLen, 65557L).toInt()
            val tailStart = fileLen - tailLen
            val tail = ByteArray(tailLen)
            raf.seek(tailStart)
            raf.readFully(tail)

            var eocdIdx = -1
            for (i in tailLen - 22 downTo 0) {
                if (readIntLE(tail, i) == ZIP_EOCD_SIG) {
                    val commentLen = readUShortLE(tail, i + 20)
                    if (i + 22 + commentLen == tailLen) {
                        eocdIdx = i
                        break
                    }
                }
            }
            if (eocdIdx < 0) return emptyList()

            val cdSize = readUIntLE(tail, eocdIdx + 12)
            val cdOffset = readUIntLE(tail, eocdIdx + 16)
            if (cdOffset == 0xFFFF_FFFFL || cdSize == 0xFFFF_FFFFL || cdOffset + cdSize > fileLen) {
                return emptyList()
            }

            val cd = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(cd)

            val result = ArrayList<ZipEntryRange>()
            val lfh = ByteArray(30)
            var p = 0
            while (p + 46 <= cd.size) {
                if (readIntLE(cd, p) != ZIP_CD_SIG) break
                val crc = readIntLE(cd, p + 16)
                val compSize = readUIntLE(cd, p + 20)
                val fnLen = readUShortLE(cd, p + 28)
                val exLen = readUShortLE(cd, p + 30)
                val cmLen = readUShortLE(cd, p + 32)
                val localOff = readUIntLE(cd, p + 42)
                p += 46 + fnLen + exLen + cmLen

                if (localOff + 30L > fileLen) continue
                raf.seek(localOff)
                raf.readFully(lfh)
                if (readIntLE(lfh, 0) != ZIP_LFH_SIG) continue
                val lFnLen = readUShortLE(lfh, 26)
                val lExLen = readUShortLE(lfh, 28)
                val dataStart = localOff + 30L + lFnLen + lExLen
                val dataEnd = dataStart + compSize
                if (dataEnd <= fileLen) {
                    result.add(ZipEntryRange(crc, localOff, dataStart, dataEnd, compSize))
                }
            }
            return result
        }
    }

    private fun rangesEqual(
        a: RandomAccessFile,
        aOff: Long,
        b: RandomAccessFile,
        bOff: Long,
        length: Long,
    ): Boolean {
        val bufA = ByteArray(minOf(length, IO_BUFFER_SIZE.toLong()).toInt())
        val bufB = ByteArray(bufA.size)
        a.seek(aOff)
        b.seek(bOff)
        var remaining = length
        while (remaining > 0L) {
            val want = minOf(remaining, bufA.size.toLong()).toInt()
            a.readFully(bufA, 0, want)
            b.readFully(bufB, 0, want)
            for (i in 0 until want) {
                if (bufA[i] != bufB[i]) return false
            }
            remaining -= want
        }
        return true
    }

    private fun parseHeader(raw: ByteArray): Header {
        if (raw.size != HEADER_SIZE) throw IOException("补丁头部长度无效")
        for (i in MAGIC.indices) {
            if (raw[i] != MAGIC[i]) throw IOException("补丁格式标识无效")
        }
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        bb.position(8)
        val flags = bb.int
        if ((flags and KNOWN_FLAGS_MASK.inv()) != 0) {
            throw IOException("不支持的补丁标记：0x${flags.toString(16)}")
        }
        val baseSize = bb.long
        val baseSha = ByteArray(32).also { bb.get(it) }
        val targetSize = bb.long
        val targetSha = ByteArray(32).also { bb.get(it) }
        if (baseSize < 0L || targetSize <= 0L) {
            throw IOException("补丁头部文件长度无效")
        }
        return Header(
            flags = flags,
            baseSize = baseSize,
            baseSha256Hex = bytesToHex(baseSha),
            targetSize = targetSize,
            targetSha256Hex = bytesToHex(targetSha),
        )
    }

    private fun sha256Bytes(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest()
    }

    private fun readExact(input: InputStream, dest: ByteArray, offset: Int, length: Int) {
        var pos = 0
        while (pos < length) {
            val n = input.read(dest, offset + pos, length - pos)
            if (n < 0) throw EOFException("补丁流提前结束")
            pos += n
        }
    }

    private fun readUShortLE(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    private fun readIntLE(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)

    private fun readUIntLE(buf: ByteArray, off: Int): Long = readIntLE(buf, off).toLong() and 0xFFFF_FFFFL

    private fun readLongLE(buf: ByteArray, off: Int): Long =
        (buf[off].toLong() and 0xFFL) or
            ((buf[off + 1].toLong() and 0xFFL) shl 8) or
            ((buf[off + 2].toLong() and 0xFFL) shl 16) or
            ((buf[off + 3].toLong() and 0xFFL) shl 24) or
            ((buf[off + 4].toLong() and 0xFFL) shl 32) or
            ((buf[off + 5].toLong() and 0xFFL) shl 40) or
            ((buf[off + 6].toLong() and 0xFFL) shl 48) or
            ((buf[off + 7].toLong() and 0xFFL) shl 56)

    private fun writeLongLE(buf: ByteArray, off: Int, value: Long) {
        for (i in 0 until 8) {
            buf[off + i] = ((value ushr (i * 8)) and 0xFFL).toByte()
        }
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hex = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars).lowercase(Locale.ROOT)
    }
}
