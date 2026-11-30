// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

/**
 * 最小的 JSON 编解码。
 *
 * 云端同步接口的请求体只有几个字符串字段，响应也只有对象、数组、字符串与数字，
 * 为这点用法引一个库不划算，这里自己解。
 */
object Json {

    /** 只含字符串字段的对象。 */
    fun objectOf(vararg pairs: Pair<String, String>): String = buildString {
        append('{')
        pairs.forEachIndexed { index, (key, value) ->
            if (index > 0) append(',')
            append(quote(key)).append(':').append(quote(value))
        }
        append('}')
    }

    /** 字符串转义加引号。 */
    fun quote(text: String): String = buildString(text.length + 2) {
        append('"')
        for (char in text) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 0x20) append("\\u%04x".format(char.code)) else append(char)
            }
        }
        append('"')
    }

    /** 解析一段 JSON；不合法时抛 [IllegalArgumentException]。 */
    fun parse(text: String): Any? = Parser(text).parseAll()

    /** 递归下降解析。 */
    private class Parser(private val text: String) {

        private var index = 0

        fun parseAll(): Any? {
            val value = readValue()
            skipWhitespace()
            if (index != text.length) throw IllegalArgumentException("JSON 里还有多余内容")
            return value
        }

        private fun readValue(): Any? {
            skipWhitespace()
            if (index >= text.length) throw IllegalArgumentException("JSON 提前结束")
            return when (val char = text[index]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> if (char == '-' || char.isDigit()) readNumber() else {
                    throw IllegalArgumentException("JSON 里出现意外字符：$char")
                }
            }
        }

        private fun readObject(): Map<String, Any?> {
            index++ // {
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (index < text.length && text[index] == '}') {
                index++
                return result
            }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                result[key] = readValue()
                skipWhitespace()
                if (index >= text.length) throw IllegalArgumentException("JSON 对象没有结束")
                when (text[index]) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return result
                    }
                    else -> throw IllegalArgumentException("JSON 对象里出现意外字符")
                }
            }
        }

        private fun readArray(): List<Any?> {
            index++ // [
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (index < text.length && text[index] == ']') {
                index++
                return result
            }
            while (true) {
                result.add(readValue())
                skipWhitespace()
                if (index >= text.length) throw IllegalArgumentException("JSON 数组没有结束")
                when (text[index]) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return result
                    }
                    else -> throw IllegalArgumentException("JSON 数组里出现意外字符")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val builder = StringBuilder()
            while (true) {
                if (index >= text.length) throw IllegalArgumentException("JSON 字符串没有结束")
                val char = text[index++]
                when (char) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        if (index >= text.length) throw IllegalArgumentException("JSON 转义不完整")
                        when (val escaped = text[index++]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                val hex = text.substring(index, index + 4)
                                index += 4
                                builder.append(hex.toInt(16).toChar())
                            }
                            else -> throw IllegalArgumentException("JSON 转义不认识：$escaped")
                        }
                    }
                    else -> builder.append(char)
                }
            }
        }

        private fun readNumber(): Any {
            val start = index
            if (index < text.length && text[index] == '-') index++
            while (index < text.length && (text[index].isDigit() || text[index] in ".eE+-")) index++
            val token = text.substring(start, index)
            return token.toLongOrNull() ?: token.toDoubleOrNull()
                ?: throw IllegalArgumentException("JSON 数字不合法：$token")
        }

        private fun readLiteral(token: String, value: Any?): Any? {
            if (!text.startsWith(token, index)) throw IllegalArgumentException("JSON 字面量不合法")
            index += token.length
            return value
        }

        private fun expect(char: Char) {
            skipWhitespace()
            if (index >= text.length || text[index] != char) {
                throw IllegalArgumentException("JSON 里缺少 '$char'")
            }
            index++
        }

        private fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }
    }
}

/** 取对象里的数组。 */
@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.array(key: String): List<Any?>? = this[key] as? List<Any?>

/** 取字符串字段。 */
internal fun Map<String, Any?>.string(key: String): String? = this[key] as? String

/** 取数字字段。 */
internal fun Map<String, Any?>.number(key: String): Long? = (this[key] as? Number)?.toLong()
