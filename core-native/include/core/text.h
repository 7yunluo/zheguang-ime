// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// UTF-8 文本与数据表读取的小工具，其余模块共用。
#ifndef ZG_CORE_TEXT_H_
#define ZG_CORE_TEXT_H_

#include <cstdint>
#include <string>
#include <vector>

namespace zg {

/** 按码点切开，每段是一个完整字符的 UTF-8 字节串。 */
std::vector<std::string> utf8Split(const std::string &text);
/** 码点个数。 */
size_t utf8Length(const std::string &text);
/** 这个字符的码点；非法字节返回 0。 */
uint32_t utf8Codepoint(const std::string &ch);
/** 汉字（基本区 + 扩展 A 起）。 */
bool isHan(uint32_t codepoint);
/** 拉丁字母（ASCII）。 */
bool isLatinAlpha(uint32_t codepoint);
/** 词里汉字的字数。 */
int hanCount(const std::string &text);
/** 只保留小写 ascii 字母。 */
std::string asciiLetters(const std::string &text);

/**
 * 预编辑串中已确认前缀的结束字节位置（最后一个非 ASCII UTF-8 字符之后）。
 *
 * 未选字时 rime 的 preedit 全是 ASCII 编码，返回 0；部分选字后（含汉字、emoji 及 1️⃣ 这类
 * 键帽表情），已选段必以非 ASCII 字符收尾，其前为已选文本，其后为剩余未选编码。
 */
size_t selectedPreeditEnd(const std::string &preedit);
/** 预编辑串里是否已包含部分选字（汉字、emoji 等非 ASCII 已选片段）。 */
bool hasSelectedPreedit(const std::string &preedit);
/** 预编辑串里已选中的前缀文本；没有部分选字时返回空串。 */
std::string selectedPreeditPrefix(const std::string &preedit);

/**
 * 部分选字后气泡里剩下的编码。
 *
 * 已选的字/表情留在 preedit 里（「你hc」「📖zd na」），rime 的 input 却是整串（「nihc」「uuzdna」），
 * 查用户词要按剩下的这一段。没有已选片段时原样返回 input。
 */
std::string appendedCode(const std::string &preedit, const std::string &input);
/** 全角转半角（含全角标点）。 */
std::string toHalfWidth(const std::string &text);
/** 半角转全角。 */
std::string toFullWidth(const std::string &text);
/** 去首尾空白。 */
std::string trim(const std::string &text);
/** 按分隔符切（保留空段，与 Kotlin 的 split 一致）。 */
std::vector<std::string> splitKeepEmpty(const std::string &text, char sep);
/** 按分隔符切（丢掉空段）。 */
std::vector<std::string> split(const std::string &text, char sep);
/** 以 prefix 开头。 */
bool startsWith(const std::string &text, const std::string &prefix);

/** 读文本文件，支持 .gz；文件不存在返回空串。 */
std::string readTextFile(const std::string &path);
/** 把 TSV（含 .gz）读成行 → 列。 */
std::vector<std::vector<std::string>> loadTsv(const std::string &path);

}  // namespace zg

#endif  // ZG_CORE_TEXT_H_
