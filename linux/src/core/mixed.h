// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 中英混输：基于中英似然竞争的概率化摆放引擎（兼容全拼与双拼、驼峰缩写与技术词）。
#ifndef ZG_CORE_MIXED_H_
#define ZG_CORE_MIXED_H_

#include <cstdint>
#include <set>
#include <string>

#include "core/app_scene.h"
#include "core/types.h"

namespace zg {

/** 混输的摆放参数（新增字段均有向后兼容默认值）。 */
struct MixedOptions {
  bool enabled = false;                // 中英混输开关，关掉时拉丁候选整批不要
  bool pinyinValid = true;             // 整串输入能不能读成合法拼音
  std::set<std::string> learnedWords;  // 本机自学习的英文词集合（精确词面）
  bool doublePinyin = false;           // 当前处于双拼模式（决定 looksLikePinyin 判定口径）
  std::string schema;                  // 当前双拼方案 id
  InputScene scene = InputScene::General;  // 前景应用场景（CodeTerminal 等放宽英文竞争）
  bool hasWholeDictHit = false;        // 中文首选是否为整码词典词（非组句/简拼碎片）
  uint64_t cnTopWeight = 0;            // 中文首选词典词频（用于中英似然竞争）
};

/** 含 ASCII 字母的候选：纯英文词与中英混词都算。 */
bool isLatinText(const std::string &text);

/** 把拉丁候选从候选表里摘出来，中文候选保持原顺序。 */
void splitLatinCandidates(const Candidates &items, Candidates *chinese,
                          Candidates *latin);

/** 把拉丁候选按概率似然竞争摆回中文候选里；开关关掉时原样返回中文候选。 */
Candidates placeMixed(const Candidates &chinese, const Candidates &latin,
                      const std::string &input, const MixedOptions &options);

/** 英文词面的编码：转小写后只留 a-z。 */
std::string englishCode(const std::string &word);

/** 驼峰首字母/缩写匹配（如 "gh" -> "GitHub", "ts" -> "TypeScript", "cgpt" -> "ChatGPT"）。 */
bool matchesCamelOrAcronym(const std::string &word, const std::string &input);

}  // namespace zg

#endif  // ZG_CORE_MIXED_H_
