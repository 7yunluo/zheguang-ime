// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

/** 一份外部词库文件的识别结果。 */
data class WordListFile(
    /** 格式名，给界面摘要用。 */
    val format: String,
    /** 词条该进用户词库还是词库。 */
    val asUserWords: Boolean,
    val entries: List<UserWordEntry>,
)

/**
 * 外部词库文件的格式识别。
 *
 * 先按二进制魔数认包裹与私有格式，再按编码解出文本走文本族解析；
 * 认不出时返回 null，让上层报错，不会把乱码塞进词库。
 */
object DictionarySniffer {

    /** 单个 zip 成员最多读这么多字节。 */
    private const val MAX_MEMBER_BYTES = 32 * 1024 * 1024

    /** 一个包里最多看这么多成员。 */
    private const val MAX_MEMBERS = 8

    private val ZIP_MAGIC = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)

    /** 识别并解析一份词库文件。 */
    fun sniff(bytes: ByteArray, name: String): WordListFile? {
        if (bytes.isEmpty()) return null
        packaged(bytes)?.let { return it }
        binary(bytes)?.let { return it }
        val text = TextCodec.decode(bytes) ?: return null
        return fromText(text)
    }

    /** 把解出来的文本按已知文本格式解析。 */
    fun fromText(text: String): WordListFile? {
        val body = text.removePrefix("﻿")
        val lines = body.lineSequence().toList()
        MsDctxParser.parseOrNull(body)?.let { entries ->
            if (entries.isNotEmpty()) return WordListFile("微软拼音词库", true, entries)
        }
        if (RimeUserDb.looksLikeText(body)) {
            val entries = RimeUserDb.parseText(body)
            if (entries.isNotEmpty()) return WordListFile("rime 用户词", true, entries)
        }
        if (XunfeiParser.looksLikeStrict(lines)) {
            val entries = XunfeiParser.parse(lines).toEntries()
            if (entries.isNotEmpty()) return WordListFile("讯飞用户词库", true, entries)
        }
        val structured = UserWords.parseAuto(body)
        if (structured.isNotEmpty()) return WordListFile("词表", true, structured)
        if (WlTextParser.looksLike(lines)) {
            val loose = WlTextParser.parse(lines)
            if (loose.isNotEmpty()) return WordListFile("词库文本", true, loose)
        }
        return null
    }

    /** 压缩包：逐个成员再嗅探一遍。 */
    private fun packaged(bytes: ByteArray): WordListFile? {
        if (!bytes.startsWith(ZIP_MAGIC)) return null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var count = 0
            while (count < MAX_MEMBERS) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                count += 1
                val data = readLimited(zip) ?: break
                if (data.isEmpty()) continue
                binary(data)?.let { return it }
                TextCodec.decode(data)?.let { text ->
                    fromText(text)?.let { return it }
                }
            }
        }
        return null
    }

    /** 二进制私有格式。 */
    private fun binary(bytes: ByteArray): WordListFile? {
        val backup = SogouBackupParser.parseOrNull(bytes)
        if (backup != null && backup.entries.isNotEmpty()) {
            return WordListFile("搜狗词库备份", true, backup.toEntries())
        }
        val ziguang = ZiGuangUwlParser.parseOrNull(bytes)
        if (ziguang != null && ziguang.isNotEmpty()) {
            return WordListFile("紫光拼音词库", false, ziguang)
        }
        val jidian = JidianMbParser.parseOrNull(bytes)
        if (jidian != null && jidian.isNotEmpty()) {
            return WordListFile("极点五笔词库", false, jidian)
        }
        val gboard = GboardParser.parseOrNull(bytes)
        if (gboard != null && gboard.isNotEmpty()) {
            return WordListFile("Gboard 用户词典", true, gboard)
        }
        val bcd = BaiduBcdParser.parseOrNull(bytes)
        if (bcd != null && bcd.isNotEmpty()) {
            return WordListFile("百度分类词库", false, bcd)
        }
        val microsoft = MsUdlParser.parseOrNull(bytes)
        if (microsoft != null && microsoft.isNotEmpty()) {
            return WordListFile("微软自定义短语", true, microsoft)
        }
        val selfStudy = MsSelfStudyParser.parseOrNull(bytes)
        if (selfStudy != null && selfStudy.isNotEmpty()) {
            return WordListFile("微软拼音自学习词库", true, selfStudy)
        }
        val baidu = BaiduBackupParser.parseOrNull(bytes)
        if (baidu != null && baidu.isNotEmpty()) {
            return WordListFile("百度拼音备份", true, baidu)
        }
        val qpyd = QqQpydParser.parseOrNull(bytes)
        if (qpyd != null && qpyd.isNotEmpty()) {
            return WordListFile("QQ 分类词库", false, qpyd)
        }
        val scel = ScelParser.parseOrNull(bytes)
        if (scel != null && scel.entries.isNotEmpty()) {
            val entries = scel.entries.mapNotNull { entry ->
                if (entry.word.isEmpty() || entry.syllables.isEmpty()) return@mapNotNull null
                UserWordEntry(entry.word, entry.syllables.joinToString(" "), 1)
            }
            // 文件头第 4、5 字节是应用标识：搜狗写 `44 43`（CS），QQ 的 `.qcel` 不是
            val sogou = bytes.size > 6 &&
                (bytes[4].toInt() and 0xff) == 0x44 && (bytes[5].toInt() and 0xff) == 0x43
            if (entries.isNotEmpty()) return WordListFile(if (sogou) "搜狗细胞词库" else "QQ 细胞词库", false, entries)
        }
        return null
    }

    /** 读一个 zip 成员，超过上限时返回 null。 */
    private fun readLimited(zip: ZipInputStream): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            if (output.size() + read > MAX_MEMBER_BYTES) return null
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        return prefix.indices.all { this[it] == prefix[it] }
    }
}

/** 把外部文件的字节解成文本；看着不是文本时返回 null。 */
internal object TextCodec {

    /** 前这么多字节用来判断编码。 */
    private const val SAMPLE = 4096

    /** 控制字符占比上限。 */
    private const val MAX_CONTROL_RATIO = 0.02f

    fun decode(bytes: ByteArray): String? {
        if (bytes.size < 2) return null
        val sample = bytes.copyOf(minOf(bytes.size, SAMPLE))
        val text = when {
            sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte() ->
                decodeWith(bytes, 2, Charsets.UTF_16LE)
            sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte() ->
                decodeWith(bytes, 2, Charsets.UTF_16BE)
            sample.size > 3 && sample[0] == 0xEF.toByte() && sample[1] == 0xBB.toByte() &&
                sample[2] == 0xBF.toByte() -> decodeWith(bytes, 3, Charsets.UTF_8)
            looksUtf16(sample) -> decodeWith(bytes, 0, Charsets.UTF_16LE)
            else -> decodeWith(bytes, 0, Charsets.UTF_8)
                ?: decodeWith(bytes, 0, Charset.forName("GBK"))
        } ?: return null
        return if (looksTextual(text)) text else null
    }

    /** 偶数位上大量 0 字节说明是 UTF-16LE 的 ASCII 文本。 */
    private fun looksUtf16(sample: ByteArray): Boolean {
        if (sample.size < 16 || sample.size % 2 != 0) return false
        var zeros = 0
        var total = 0
        var index = 1
        while (index < sample.size) {
            if (sample[index] == 0.toByte()) zeros += 1
            total += 1
            index += 2
        }
        return total > 0 && zeros.toFloat() / total > 0.4f
    }

    private fun decodeWith(bytes: ByteArray, offset: Int, charset: Charset): String? {
        if (offset >= bytes.size) return null
        return runCatching {
            charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
                .toString()
        }.getOrNull()
    }

    /** 文本里控制字符与替换字符不能太多。 */
    private fun looksTextual(text: String): Boolean {
        if (text.isEmpty()) return false
        var control = 0
        for (char in text) {
            if (char == '�') return false
            if (char == '\n' || char == '\r' || char == '\t') continue
            if (char.code < 0x20 || char.code == 0x7F) control += 1
        }
        return control.toFloat() / text.length <= MAX_CONTROL_RATIO
    }
}
