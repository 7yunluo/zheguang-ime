// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.InputStream

/**
 * tar 包的顺序读取（ustar、GNU 长名与 pax 扩展头）。
 *
 * rime userdb 的备份包就是一个 tar，里面是一个或多个 `<方案>.userdb/` 目录。
 */
object TarArchive {

    /** 包里的一个普通文件。 */
    class Member(val name: String, val bytes: ByteArray)

    /** 头部长度。 */
    const val HEADER_SIZE = 512

    /** 校验和字段的位置与长度。 */
    private const val CHECKSUM_OFFSET = 148
    private const val CHECKSUM_LENGTH = 8

    /** 名字、内容长度、类型标志、ustar 标志。 */
    private const val NAME_OFFSET = 0
    private const val NAME_LENGTH = 100
    private const val SIZE_OFFSET = 124
    private const val SIZE_LENGTH = 12
    private const val TYPE_OFFSET = 156
    private const val MAGIC_OFFSET = 257
    private const val PREFIX_OFFSET = 345
    private const val PREFIX_LENGTH = 155

    /** 解压后最多读这么多字节，防止异常压缩包把内存吃满。 */
    private const val MAX_BYTES = 512 * 1024 * 1024

    /** 单个成员最多这么多字节。 */
    private const val MAX_MEMBER_BYTES = 256 * 1024 * 1024

    /** 长文件名与 pax 扩展头最多这么多字节。 */
    private const val MAX_NAME_BYTES = 64 * 1024

    /** 头部是否像 tar：校验和对得上，或者带 ustar 标志。 */
    fun looksLike(header: ByteArray): Boolean {
        if (header.size < HEADER_SIZE) return false
        if (header.all { it == 0.toByte() }) return false
        if (checksumMatches(header)) return true
        val magic = String(header, MAGIC_OFFSET, 5, Charsets.US_ASCII)
        return magic == "ustar"
    }

    /** 读包里的全部普通文件。 */
    fun members(input: InputStream, limit: Int = MAX_BYTES): List<Member> {
        val result = ArrayList<Member>()
        forEachMember(input, limit) { result.add(it) }
        return result
    }

    /**
     * 逐个读包里的普通文件，字节交给 [onMember] 用完就丢。
     *
     * [keep] 返回 false 的成员直接跳过、不分配字节，包整体不必留在内存里。
     */
    fun forEachMember(
        input: InputStream,
        limit: Int = MAX_BYTES,
        keep: (String) -> Boolean = { true },
        onMember: (Member) -> Unit,
    ) {
        var longName: String? = null
        var paxName: String? = null
        var paxSize: Long? = null
        var total = 0L
        while (true) {
            val header = ByteArray(HEADER_SIZE)
            val headerBytes = readHeader(input, header)
            if (headerBytes == 0) break
            if (headerBytes < HEADER_SIZE) error("压缩包不完整")
            if (header.all { it == 0.toByte() }) break
            val size = sizeOf(header)
            if (size < 0) error("tar 头部无法识别")
            if (size > MAX_MEMBER_BYTES) error("文件过大")
            total += HEADER_SIZE + size + padding(size)
            if (total > limit) error("压缩包过大")
            val type = header[TYPE_OFFSET].toInt().toChar()
            when (type) {
                // GNU 长文件名，作用于后面的那一个成员
                'L' -> {
                    if (size > MAX_NAME_BYTES) error("文件名过长")
                    val bytes = readBody(input, size)
                    longName = String(bytes, Charsets.UTF_8).trimEnd('\u0000', '\n').ifEmpty { null }
                    skip(input, padding(size))
                }
                // pax 扩展头：局部头（x）的 path / size 覆盖后面的那一个成员
                'x', 'g' -> {
                    if (size > MAX_NAME_BYTES) error("扩展头过长")
                    val overrides = paxOverrides(readBody(input, size))
                    skip(input, padding(size))
                    // 全局头（g）在备份包里只用来写 comment，path / size 套到后续所有成员上会串味
                    if (type == 'x') {
                        paxName = overrides.first
                        paxSize = overrides.second
                    }
                }
                '0', '\u0000', '7' -> {
                    val name = paxName ?: longName ?: nameOf(header)
                    val length = paxSize ?: size
                    longName = null
                    paxName = null
                    paxSize = null
                    if (length < 0 || length > MAX_MEMBER_BYTES) error("文件过大")
                    total += length - size
                    if (total > limit) error("压缩包过大")
                    if (!keep(name)) {
                        skip(input, length + padding(length))
                        continue
                    }
                    onMember(Member(name, readBody(input, length)))
                    skip(input, padding(length))
                }
                else -> {
                    longName = null
                    paxName = null
                    paxSize = null
                    skip(input, size + padding(size))
                }
            }
        }
    }

    /** 读一个头部，返回实际读到的字节数；0 表示包已经读完。 */
    private fun readHeader(input: InputStream, header: ByteArray): Int {
        var read = 0
        while (read < header.size) {
            val count = input.read(header, read, header.size - read)
            if (count < 0) break
            read += count
        }
        return read
    }

    /** 读满一个成员的内容；流提前结束说明包不完整。 */
    private fun readBody(input: InputStream, size: Long): ByteArray {
        val bytes = ByteArray(size.toInt())
        if (!readFully(input, bytes)) error("压缩包不完整")
        return bytes
    }

    /** pax 扩展头里的 `path` 与 `size`；每条记录是「长度 key=value」。 */
    private fun paxOverrides(bytes: ByteArray): Pair<String?, Long?> {
        var name: String? = null
        var size: Long? = null
        var cursor = 0
        while (cursor < bytes.size) {
            var space = cursor
            while (space < bytes.size && bytes[space] != ' '.code.toByte()) space++
            if (space >= bytes.size) break
            val length = String(bytes, cursor, space - cursor, Charsets.US_ASCII).toIntOrNull() ?: break
            if (length <= 0 || cursor + length > bytes.size) break
            val end = cursor + length
            val record = String(bytes, space + 1, (end - space - 1).coerceAtLeast(0), Charsets.UTF_8)
                .trimEnd('\n')
            val equals = record.indexOf('=')
            if (equals > 0) {
                when (record.substring(0, equals)) {
                    "path" -> name = record.substring(equals + 1)
                    "size" -> size = record.substring(equals + 1).toLongOrNull()
                }
            }
            cursor = end
        }
        return name to size
    }

    /** 头部里的内容长度：八进制，或者 GNU 的二进制写法。 */
    private fun sizeOf(header: ByteArray): Long {
        if (header[SIZE_OFFSET].toInt() and 0x80 != 0) return base256(header)
        val text = String(header, SIZE_OFFSET, SIZE_LENGTH, Charsets.US_ASCII)
            .trim { it == ' ' || it == '\u0000' }
        return if (text.isEmpty()) 0 else text.toLongOrNull(8) ?: -1
    }

    /** GNU tar 的二进制长度：首字节最高两位是标志位，不参与数值。 */
    private fun base256(header: ByteArray): Long {
        val negative = header[SIZE_OFFSET].toInt() and 0x40 != 0
        var value = header[SIZE_OFFSET].toLong() and 0x3f
        for (index in SIZE_OFFSET + 1 until SIZE_OFFSET + SIZE_LENGTH) {
            if (value > (Long.MAX_VALUE shr 8)) return -1
            value = (value shl 8) or (header[index].toLong() and 0xff)
        }
        return if (negative) -value else value
    }

    /** 头部里的文件名，长名字走 prefix 字段。 */
    private fun nameOf(header: ByteArray): String {
        val name = String(header, NAME_OFFSET, NAME_LENGTH, Charsets.UTF_8)
            .substringBefore('\u0000')
            .trimEnd()
        val prefix = String(header, PREFIX_OFFSET, PREFIX_LENGTH, Charsets.UTF_8)
            .substringBefore('\u0000')
            .trim()
        if (prefix.isEmpty()) return name
        if (name.startsWith("/")) return name
        return "$prefix/$name"
    }

    /** 校验和：把校验和字段当空格算一遍。 */
    private fun checksumMatches(header: ByteArray): Boolean {
        val stored = String(header, CHECKSUM_OFFSET, CHECKSUM_LENGTH, Charsets.US_ASCII)
            .trim { it == ' ' || it == '\u0000' }
            .toLongOrNull(8) ?: return false
        var sum = 0L
        for (index in header.indices) {
            sum += if (index in CHECKSUM_OFFSET until CHECKSUM_OFFSET + CHECKSUM_LENGTH) {
                ' '.code
            } else {
                header[index].toInt() and 0xff
            }
        }
        return sum == stored
    }

    /** 内容要补齐到 512 字节。 */
    private fun padding(size: Long): Long = (HEADER_SIZE - size % HEADER_SIZE) % HEADER_SIZE

    /** 读满整段；流提前结束返回 false。 */
    private fun readFully(input: InputStream, target: ByteArray): Boolean {
        var read = 0
        while (read < target.size) {
            val count = input.read(target, read, target.size - read)
            if (count < 0) return false
            read += count
        }
        return true
    }

    private fun skip(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) {
                if (input.read() < 0) return
                left -= 1
            } else {
                left -= skipped
            }
        }
    }
}
