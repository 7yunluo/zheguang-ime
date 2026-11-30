// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 中英混输：把英文词与中英混词按移动端的规则摆回中文候选里。
#ifndef ZG_CORE_MIXED_H_
#define ZG_CORE_MIXED_H_

#include <set>
#include <string>

#include "core/types.h"

namespace zg {

/** 混输的摆放参数。 */
struct MixedOptions {
  bool enabled = false;     // 中英混输开关，关掉时拉丁候选整批不要
  bool pinyinValid = true;  // 整串输入能不能读成合法拼音
  std::set<std::string> learnedWords;  // 本机自学习的英文词集合（精确词面）
};

/** 含 ASCII 字母的候选：纯英文词与中英混词都算。 */
bool isLatinText(const std::string &text);

/** 把拉丁候选从候选表里摘出来，中文候选保持原顺序。 */
void splitLatinCandidates(const Candidates &items, Candidates *chinese,
                          Candidates *latin);

/** 把拉丁候选按输入摆回中文候选里；开关关掉时原样返回中文候选。 */
Candidates placeMixed(const Candidates &chinese, const Candidates &latin,
                      const std::string &input, const MixedOptions &options);

/** 英文词面的编码：转小写后只留 a-z。 */
std::string englishCode(const std::string &word);

}  // namespace zg

#endif  // ZG_CORE_MIXED_H_
