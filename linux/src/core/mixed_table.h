// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 中英混输表：从随包词条按方案编出 rime 的 stabledb 文本表。
#ifndef ZG_CORE_MIXED_TABLE_H_
#define ZG_CORE_MIXED_TABLE_H_

#include <string>

namespace zg {

/**
 * 从 sharedDir 的混输词条生成 rime 文本表写进 userDir（英文一份、混词按方案各一份）。
 *
 * 词条缺失时写只有表头的空表；词条没变过时不重写。
 */
bool ensureMixedTables(const std::string &userDir, const std::string &sharedDir);

}  // namespace zg

#endif  // ZG_CORE_MIXED_TABLE_H_
