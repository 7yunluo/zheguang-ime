// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 纯规则层模糊音展开（声母/韵母近音变换），桌面端与 Android 共享。
#ifndef ZG_CORE_FUZZY_RULES_H_
#define ZG_CORE_FUZZY_RULES_H_

#include <set>
#include <string>
#include <vector>

namespace zg {

/** 一组模糊音开关：id 与显示名。 */
struct FuzzyGroup {
  const char *id;
  const char *label;
};

/** 11 组开关，顺序与设置页一致。 */
const std::vector<FuzzyGroup> &fuzzyGroups();

/** 这组开关对应的 derive 规则（近音两个方向都写）；不认识的 id 返回空。 */
std::vector<std::string> fuzzyRulesOf(const std::string &id);

/** 只保留认识的 id。 */
std::set<std::string> normalizeFuzzyIds(const std::set<std::string> &ids);

/** 返回 [reading] 在 [ids] 规则下的近音写法（不含原读音，按声母先、韵母后的规则展开）。 */
std::vector<std::string> fuzzyAlternativeReadings(
    const std::string &reading, const std::set<std::string> &ids);

/** 判断两段以 sep 分隔的拼音串在激活的模糊音规则下是否逐音节等价。 */
bool spellingsFuzzyRelated(const std::string &left,
                           const std::string &right,
                           const std::set<std::string> &ids,
                           char sep = '\'');

}  // namespace zg

#endif  // ZG_CORE_FUZZY_RULES_H_
