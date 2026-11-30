// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

/** 讯飞输入法导出的用户词库。 */
data class XunfeiDictionary(val entries: List<XunfeiEntry>) {

    /** 转成词库文本：`词<TAB>音节 音节<TAB>次数`。 */
    fun toDictionaryText(count: Int = 1): String = buildString {
        for (entry in entries) {
            val pinyin = pinyinOf(entry.word) ?: continue
            append(entry.word).append('\t')
                .append(pinyin).append('\t')
                .append(count).append('\n')
        }
    }

    /** 转成用户词条；非纯中文或纯英文的词条会跳过。 */
    fun toEntries(count: Int = 1): List<UserWordEntry> = entries.mapNotNull { entry ->
        val pinyin = pinyinOf(entry.word) ?: return@mapNotNull null
        UserWordEntry(entry.word, pinyin, count)
    }

    private fun pinyinOf(word: String): String? = when {
        word.all { it in '一'..'鿿' } -> PinyinLexicon.pinyin(word)
        word.all { it in 'a'..'z' || it in 'A'..'Z' } -> word.lowercase()
        else -> null
    }
}

/** 一条讯飞词条：词面与类型（1 为联系人，0 为其它）。 */
data class XunfeiEntry(val word: String, val type: Int)

/**
 * 讯飞输入法 `user_dict.txt` 的解析。
 *
 * 正文一行一条 `词 类型`，类型可省略；导出的 zip 里 `user_dict.txt` 是正文。
 */
object XunfeiParser {

    private const val BODY_MARKER = "###以下为正文内容###"

    private val WHITESPACE = Regex("\\s+")

    /** 正文行最多接受的字符数，防止异常压缩包把内存吃满。 */
    private const val MAX_TEXT_CHARS = 32 * 1024 * 1024

    /** 判断格式时最多看这么多行。 */
    private const val LOOK_LINES = 256

    /** 文本是否像讯飞导出的词库。 */
    fun looksLike(text: String): Boolean =
        looksLike(text.removePrefix("﻿").lineSequence().take(LOOK_LINES).toList())

    /** 文本是否带讯飞的头部标记；只有标记才算，不看词条样式。 */
    fun looksLikeStrict(text: String): Boolean =
        looksLikeStrict(text.removePrefix("﻿").lineSequence().take(LOOK_LINES).toList())

    /** 行列表是否带讯飞的头部标记。 */
    fun looksLikeStrict(lines: List<String>): Boolean =
        lines.any { it.trim() == BODY_MARKER } ||
            lines.any { it.contains("讯飞输入法用户词库") || it.trim() == "#文本编码方式:UTF-8" }

    /** 行列表是否像讯飞导出的词库。 */
    fun looksLike(lines: List<String>): Boolean {
        if (looksLikeStrict(lines)) return true
        return lines.take(128).count { line ->
            parseLine(line)?.let { isWordLike(it.word) } == true
        } >= 8
    }

    /** 解析正文；没有可识别词条时返回空表。 */
    fun parse(text: String): XunfeiDictionary = parse(text.removePrefix("﻿").lineSequence().toList())

    /** 解析正文；没有可识别词条时返回空表。 */
    fun parse(lines: List<String>): XunfeiDictionary {
        val start = lines.indexOfFirst { it.trim() == BODY_MARKER }
        val body = if (start >= 0) lines.drop(start + 1) else lines
        val entries = ArrayList<XunfeiEntry>()
        for (line in body) {
            parseLine(line)?.let { entries.add(it) }
        }
        return XunfeiDictionary(entries)
    }

    /** 从 zip 里取 `user_dict.txt`，没有时再找第一个像讯飞的文本文件。 */
    fun textFromZip(bytes: ByteArray): String? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
                    if (name.equals("user_dict.txt", ignoreCase = true)) {
                        return readLimited(zip)
                    }
                    if (name.endsWith(".txt", ignoreCase = true)) {
                        val text = readLimited(zip)
                        if (looksLike(text)) return text
                    }
                }
                entry = zip.nextEntry
            }
        }
        return null
    }

    /** 一行 `词 类型`；不是词条行时返回 null。 */
    private fun parseLine(line: String): XunfeiEntry? {
        val text = line.trim()
        if (text.isEmpty() || text.startsWith("#")) return null
        val fields = text.split(WHITESPACE)
        val word: String
        val type: Int
        if (fields.size == 1) {
            word = fields[0]
            type = 0
        } else {
            val parsed = fields.last().toIntOrNull() ?: return null
            type = if (parsed in 0..1) parsed else 0
            word = fields.dropLast(1).joinToString(" ")
        }
        if (word.isEmpty() || word.any { it.isWhitespace() }) return null
        return XunfeiEntry(word, type)
    }

    /** 词面是否只含中文或英文字母。 */
    private fun isWordLike(word: String): Boolean =
        word.all { it in '一'..'鿿' || it in 'a'..'z' || it in 'A'..'Z' }

    /** 按字符上限读取一个 zip 条目的文本。 */
    private fun readLimited(input: InputStream): String {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val builder = StringBuilder()
        val buffer = CharArray(8 * 1024)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            if (builder.length + count > MAX_TEXT_CHARS) error("词库文件过大")
            builder.append(buffer, 0, count)
        }
        return builder.toString()
    }
}
