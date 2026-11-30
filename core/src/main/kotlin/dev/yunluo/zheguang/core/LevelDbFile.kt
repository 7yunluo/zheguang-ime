// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayOutputStream

/**
 * leveldb 文件的读：`*.ldb` 表文件与 `*.log` 写日志。
 *
 * 只读，不回压缩、不解锁，够把 rime userdb 里的键值取出来。
 */
object LevelDbFile {

    /** 一条键值；[deleted] 只会出现在写日志里。 */
    class Item(val key: ByteArray, val value: ByteArray, val deleted: Boolean = false)

    /** 表文件尾部的长度。 */
    private const val FOOTER_SIZE = 48

    /** 块尾一个压缩类型字节加四个校验字节。 */
    private const val TRAILER_SIZE = 5

    /** 写日志按 32KB 分块。 */
    private const val LOG_BLOCK_SIZE = 32 * 1024

    /** 写日志记录头：四个校验字节、两个长度字节、一个类型字节。 */
    private const val LOG_HEADER_SIZE = 7

    /** 单个块解压后最多这么多字节。 */
    private const val MAX_BLOCK_BYTES = 16 * 1024 * 1024

    /** 一块解压后的最大膨胀倍数。 */
    private const val MAX_BLOCK_RATIO = 64

    /** 一份文件最多给出这么多条。 */
    private const val MAX_ITEMS = 1 shl 20

    /** 读一份 `*.ldb` 表文件。 */
    fun table(bytes: ByteArray): List<Item> {
        if (bytes.size < FOOTER_SIZE) return emptyList()
        val footer = Bytes(bytes, bytes.size - FOOTER_SIZE)
        footer.varint()
        footer.varint()
        val indexOffset = footer.varint()
        val indexSize = footer.varint()
        val index = block(bytes, indexOffset, indexSize) ?: return emptyList()
        val result = ArrayList<Item>()
        val handles = HashSet<Long>()
        for (handle in index) {
            val cursor = Bytes(handle.value, 0)
            val offset = cursor.varint()
            val size = cursor.varint()
            if (!handles.add(offset * 31 + size)) continue
            val data = block(bytes, offset, size) ?: continue
            result.addAll(data)
            if (result.size > MAX_ITEMS) break
        }
        return result
    }

    /** 读一份 `*.log` 写日志，按写入顺序给出。 */
    fun log(bytes: ByteArray): List<Item> {
        val result = ArrayList<Item>()
        var joined: ByteArrayOutputStream? = null
        var position = 0
        while (position + LOG_HEADER_SIZE <= bytes.size) {
            val left = LOG_BLOCK_SIZE - position % LOG_BLOCK_SIZE
            if (left < LOG_HEADER_SIZE) {
                position += left
                continue
            }
            val length = (bytes[position + 4].toInt() and 0xff) or
                ((bytes[position + 5].toInt() and 0xff) shl 8)
            val type = bytes[position + 6].toInt() and 0xff
            if (type == 0) {
                position += left
                continue
            }
            val start = position + LOG_HEADER_SIZE
            val end = start + length
            if (end > bytes.size) break
            val payload = bytes.copyOfRange(start, end)
            when (type) {
                1 -> batch(payload, result)
                2 -> joined = if (payload.size > MAX_BLOCK_BYTES) {
                    null
                } else {
                    ByteArrayOutputStream().apply { write(payload) }
                }
                3 -> joined = appendFragment(joined, payload)
                4 -> {
                    val chain = appendFragment(joined, payload)
                    joined = null
                    if (chain != null) batch(chain.toByteArray(), result)
                }
            }
            position = end
        }
        return result
    }

    /** 把一段分片接到链上；超过上限就整条链丢弃。 */
    private fun appendFragment(joined: ByteArrayOutputStream?, payload: ByteArray): ByteArrayOutputStream? {
        if (joined == null) return null
        if (joined.size().toLong() + payload.size > MAX_BLOCK_BYTES) return null
        joined.write(payload)
        return joined
    }

    /** 读一个块；空块、越界或压缩方式不认识时返回 null。 */
    private fun block(bytes: ByteArray, offset: Long, size: Long): List<Item>? {
        if (offset < 0 || size <= 0 || size > MAX_BLOCK_BYTES) return null
        if (offset + size + TRAILER_SIZE > bytes.size) return null
        val start = offset.toInt()
        val length = size.toInt()
        val raw = bytes.copyOfRange(start, start + length)
        return when (bytes[start + length].toInt() and 0xff) {
            0 -> entries(raw)
            1 -> snappy(raw)?.let { entries(it) }
            else -> null
        }
    }

    /** 块内的键值：前缀压缩 + 尾部重启点数组与数量。 */
    private fun entries(block: ByteArray): List<Item> {
        if (block.size < 4) return emptyList()
        val restarts = fixed32(block, block.size - 4)
        if (restarts < 0 || restarts.toLong() * 4 > block.size - 4) return emptyList()
        val end = block.size - 4 - restarts * 4
        val result = ArrayList<Item>()
        val cursor = Bytes(block, 0)
        var key = ByteArray(0)
        var keyBytes = 0
        while (cursor.position < end) {
            if (result.size > block.size / 3 || keyBytes > block.size * 8) break
            val from = cursor.position
            val shared = cursor.varint()
            val unshared = cursor.varint()
            val valueLength = cursor.varint()
            if (shared < 0 || unshared < 0 || valueLength < 0) break
            if (shared > key.size || cursor.position + unshared + valueLength > block.size) break
            val merged = ByteArray((shared + unshared).toInt())
            key.copyInto(merged, 0, 0, shared.toInt())
            block.copyInto(merged, shared.toInt(), cursor.position, cursor.position + unshared.toInt())
            cursor.position += unshared.toInt()
            key = merged
            keyBytes += merged.size
            val value = block.copyOfRange(cursor.position, cursor.position + valueLength.toInt())
            cursor.position += valueLength.toInt()
            result.add(Item(key, value))
            if (cursor.position <= from) break
        }
        return result
    }

    /** 写日志里的一段批量写：序号八字节、条数四字节，之后逐条 put / delete。 */
    private fun batch(bytes: ByteArray, out: MutableList<Item>) {
        if (bytes.size < 12) return
        val cursor = Bytes(bytes, 12)
        while (cursor.position < bytes.size) {
            val tag = bytes[cursor.position].toInt() and 0xff
            cursor.position++
            val keyLength = cursor.varint()
            if (keyLength < 0 || cursor.position + keyLength > bytes.size) return
            val key = bytes.copyOfRange(cursor.position, cursor.position + keyLength.toInt())
            cursor.position += keyLength.toInt()
            if (tag != 1) {
                out.add(Item(key, ByteArray(0), deleted = true))
                continue
            }
            if (cursor.position >= bytes.size) return
            val valueLength = cursor.varint()
            if (valueLength < 0 || cursor.position + valueLength > bytes.size) return
            val value = bytes.copyOfRange(cursor.position, cursor.position + valueLength.toInt())
            cursor.position += valueLength.toInt()
            out.add(Item(key, value))
        }
    }

    /** 解一个 snappy 块。 */
    internal fun snappy(source: ByteArray): ByteArray? {
        val header = Bytes(source, 0)
        val length = header.varint()
        if (length < 0 || length > MAX_BLOCK_BYTES) return null
        if (length > source.size.toLong() * MAX_BLOCK_RATIO + 1024) return null
        val out = ByteArray(length.toInt())
        var written = 0
        var position = header.position
        while (position < source.size && written < out.size) {
            val tag = source[position].toInt() and 0xff
            position++
            when (tag and 3) {
                0 -> {
                    var run = tag ushr 2
                    if (run >= 60) {
                        val extra = run - 59
                        var value = 0
                        for (index in 0 until extra) {
                            if (position >= source.size) return null
                            value = value or ((source[position].toInt() and 0xff) shl (8 * index))
                            position++
                        }
                        run = value
                    }
                    run += 1
                    if (position + run > source.size || written + run > out.size) return null
                    source.copyInto(out, written, position, position + run)
                    position += run
                    written += run
                }
                else -> {
                    val (copied, offset) = when (tag and 3) {
                        1 -> {
                            if (position >= source.size) return null
                            val run = ((tag ushr 2) and 0x7) + 4
                            val distance = ((tag ushr 5) shl 8) or (source[position].toInt() and 0xff)
                            position++
                            run to distance
                        }
                        2 -> {
                            if (position + 2 > source.size) return null
                            val run = (tag ushr 2) + 1
                            val distance = (source[position].toInt() and 0xff) or
                                ((source[position + 1].toInt() and 0xff) shl 8)
                            position += 2
                            run to distance
                        }
                        else -> {
                            if (position + 4 > source.size) return null
                            val run = (tag ushr 2) + 1
                            val distance = (source[position].toInt() and 0xff) or
                                ((source[position + 1].toInt() and 0xff) shl 8) or
                                ((source[position + 2].toInt() and 0xff) shl 16) or
                                ((source[position + 3].toInt() and 0xff) shl 24)
                            position += 4
                            run to distance
                        }
                    }
                    if (offset <= 0 || offset > written || written + copied > out.size) return null
                    for (index in 0 until copied) {
                        out[written + index] = out[written - offset + index]
                    }
                    written += copied
                }
            }
        }
        return if (written == out.size) out else null
    }

    private fun fixed32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    /** 顺序读字节的小游标。 */
    private class Bytes(val data: ByteArray, var position: Int) {

        /** 读一个变长整数。 */
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (position < data.size && shift < 64) {
                val value = data[position].toInt() and 0xff
                position++
                result = result or ((value and 0x7f).toLong() shl shift)
                if (value < 0x80) return result
                shift += 7
            }
            return result
        }
    }
}
