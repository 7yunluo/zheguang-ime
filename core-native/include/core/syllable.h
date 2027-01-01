// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 拼音音节表、音节切分与音节计数。
#ifndef ZG_ENGINE_SYLLABLE_H_
#define ZG_ENGINE_SYLLABLE_H_

#include <string>
#include <vector>

namespace zg {

/** 是否为《汉语拼音音节表》里的合法音节（常规 411 条，外加 lve/nve 这类异拼）。 */
bool isValidSyllable(const std::string &syllable);

/** 常规音节表（411 条，按字母序），供别的模块遍历。 */
const std::vector<std::string> &allSyllables();

/** 26 键全拼合法音节表（常规 + 异拼 + j/q/x/y+v）。 */
const std::vector<std::string> &fullPinyinSyllables();

/** 把全拼编码或音节里的 j/q/x/y+v 还原成 j/q/x/y+u，lue/nue 归一成词库标准写法 lve/nve。 */
std::string canonicalFullPinyin(const std::string &input);

/** 小写化并且只保留 a-z，分隔符与空格一并丢掉。 */
std::string normalizePinyin(const std::string &input);

/** 全拼串按音节切分，末尾切不动的残片也作为最后一段保留。 */
std::vector<std::string> splitFullPinyin(const std::string &input);

/** 全拼音节数，末尾没打完的音节也算一个；输入为空返回 0。 */
int fullPinyinSyllableCount(const std::string &input);

/** 双拼音节数，两个键一个音节，末尾单个键也算一个；按 ' 分段后逐段算。 */
int doublePinyinSyllableCount(const std::string &input);

/** 这串输入能不能读成「恰好一个完整音节」。 */
bool isSingleSyllable(const std::string &input, bool doublePinyin);

/** 这串字母是不是声母（zh / ch / sh 与单字母声母，含 y / w）。 */
bool isPinyinInitial(const std::string &text);

/** 音节的声母（零声母音节返回空串）。 */
std::string syllableInitial(const std::string &syllable);

/** 这串字母能不能当一个还没打完的音节前缀。 */
bool isSyllablePrefix(const std::string &text);

/** 一个全拼音节按方案编成双拼码；方案按 rime 的 schema id 认，认不出返回空串。 */
std::string encodeDoublePinyin(const std::string &syllable,
                               const std::string &schemaId);

/** 一个两键双拼码在指定方案下对应的全拼音节列表。 */
std::vector<std::string> doublePinyinSyllablesOf(const std::string &code,
                                                 const std::string &schemaId);

/** 返回整串全拼的若干种合法音节切分（长音节优先，最多 [limit] 种）。 */
std::vector<std::vector<std::string>> fullPinyinSegmentations(
    const std::string &input, size_t limit = 4);

/** 整串双拼码能不能逐段解成音节；分隔符与末尾单个键都算读懂。 */
bool readsDoublePinyin(const std::string &input, const std::string &schemaId);

/** 这串双拼码读不读得下去（末音节只打一半也算）；一个音节都解不出返回 false。 */
bool doublePinyinReads(const std::string &input);

/**
 * 格式化预编辑区显示串：把音节间分隔符统一为 `'`（全拼按音节切、双拼两键一分），
 * 已选汉字与手打的末尾 `'` 原样保留；混输英文单词时不插入分隔符。
 */
std::string formatPreedit(const std::string &rimePreedit,
                          const std::string &input, bool doublePinyin,
                          bool latinMode = false);

/** 严格音节切分：整串都能切成常规音节，单字母乱码（womn）不算读得通。 */
bool strictSplits(const std::string &input);

/** 九键数字编码：将单个全拼音节映射为 2-9 数字串。 */
std::string nineKeyCode(const std::string &syllable);

/** 九键数字编码：将音节列表拼为连续数字串。 */
std::string nineKeyDigits(const std::vector<std::string> &syllables);

/** 格式化五笔预编辑显示串：保留引擎预编辑或原编码，不按拼音音节插撇号。 */
std::string formatWubiPreedit(const std::string &rimePreedit,
                              const std::string &input);

}  // namespace zg

#endif  // ZG_ENGINE_SYLLABLE_H_
