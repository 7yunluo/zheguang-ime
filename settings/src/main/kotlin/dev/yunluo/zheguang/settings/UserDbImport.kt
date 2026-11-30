// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.net.Uri
import com.github.luben.zstd.ZstdInputStream
import dev.yunluo.zheguang.core.RimeUserDb
import dev.yunluo.zheguang.core.TarArchive
import dev.yunluo.zheguang.core.UserWordEntry
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader

/**
 * rime userdb 的导入：导出文本、tar 备份包、tar.zst 备份包。
 *
 * 备份包里是一个或多个 `<方案>.userdb/` 目录，只按文件后缀取 `*.ldb` 与 `*.log`，
 * 目录名与实际方案对不对得上都不影响。
 */
internal object UserDbImport {

    /** zstd 帧头。 */
    private val ZSTD_MAGIC = byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte())

    /** zip 文件头。 */
    private val ZIP_MAGIC = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)

    /** 解压后的文本最多这么多字节。 */
    private const val MAX_TEXT_BYTES = 32 * 1024 * 1024

    /** 读文件里的 userdb 词条；不是 userdb 时返回 null。 */
    fun read(context: Context, uri: Uri): List<UserWordEntry>? {
        val raw = context.contentResolver.openInputStream(uri) ?: error("无法读取所选文件")
        raw.use {
            val stream = BufferedInputStream(raw)
            val head = peek(stream, TarArchive.HEADER_SIZE)
            if (startsWith(head, ZSTD_MAGIC)) {
                // use 收尾：ZstdInputStream 的 native 解压上下文要 close 才释放
                BufferedInputStream(ZstdInputStream(stream)).use { archive ->
                    if (!TarArchive.looksLike(peek(archive, TarArchive.HEADER_SIZE))) {
                        val text = LimitedStream(archive, MAX_TEXT_BYTES)
                        // 解压出来既不是 tar 也不是 userdb 文本时就到此为止，别再让上层把压缩字节当纯文本读一遍
                        return textEntries(readLimited(InputStreamReader(text, Charsets.UTF_8)))
                            ?: error("压缩包里没有可导入的词库")
                    }
                    return archiveEntries(archive)
                }
            }
            if (TarArchive.looksLike(head)) return archiveEntries(stream)
            // zip 是讯飞的词库，别再当文本读一遍
            if (startsWith(head, ZIP_MAGIC)) return null
            return textEntries(readLimited(InputStreamReader(LimitedStream(stream, MAX_TEXT_BYTES), Charsets.UTF_8)))
        }
    }

    /** 导出文本；不是 userdb 文本时返回 null。 */
    private fun textEntries(text: String): List<UserWordEntry>? {
        if (!RimeUserDb.looksLikeText(text)) return null
        return RimeUserDb.parseText(text).ifEmpty { error("userdb 里没有可导入的词条") }
    }

    /** 从 tar 里取 userdb 目录，或者直接放的导出文本。 */
    private fun archiveEntries(input: InputStream): List<UserWordEntry> {
        val reader = RimeUserDb.Reader()
        val texts = ArrayList<ByteArray>()
        val logs = ArrayList<RimeUserDb.File>()
        var members = 0
        // 边读边解析：包里只有当前这个成员的内容留在内存
        TarArchive.forEachMember(input, keep = ::isUserDbMember) { member ->
            members++
            when {
                member.name.endsWith(".userdb.txt", true) -> texts += member.bytes
                // 写日志里的删除记录必须最后生效，包里的成员顺序靠不住
                member.name.endsWith(".log", true) -> logs += RimeUserDb.File(member.name, member.bytes)
                else -> reader.add(RimeUserDb.File(member.name, member.bytes))
            }
        }
        if (members == 0) error("压缩包里没有 userdb 备份")
        for (log in logs) reader.add(log)
        val entries = ArrayList(reader.entries())
        for (text in texts) entries += RimeUserDb.parseText(String(text, Charsets.UTF_8))
        if (entries.isEmpty()) error("userdb 里没有可导入的词条")
        return entries
    }

    /** 备份包里只要 leveldb 文件与导出的 userdb 文本。 */
    private fun isUserDbMember(name: String): Boolean =
        name.endsWith(".ldb", true) || name.endsWith(".sst", true) ||
            name.endsWith(".log", true) || name.endsWith(".userdb.txt", true)

    /** 看一眼文件头，再把流的位置退回去。 */
    private fun peek(input: BufferedInputStream, count: Int): ByteArray {
        input.mark(count)
        val head = ByteArray(count)
        var read = 0
        while (read < count) {
            val current = input.read(head, read, count - read)
            if (current <= 0) break
            read += current
        }
        input.reset()
        return head.copyOf(read)
    }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        return prefix.indices.all { bytes[it] == prefix[it] }
    }
}

/** 读到上限就直接报错的流，用来挡住解压炸弹。 */
private class LimitedStream(input: InputStream, private val limit: Int) : FilterInputStream(input) {

    private var read = 0

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) tally(1)
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, length)
        if (count > 0) tally(count)
        return count
    }

    private fun tally(count: Int) {
        read += count
        if (read > limit) error("词库文件过大")
    }
}
