// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 候选在应用层流动的公共类型。
#ifndef ZG_CORE_TYPES_H_
#define ZG_CORE_TYPES_H_

#include <string>
#include <vector>

namespace zg {

/** 一条候选：词面、拼音注释、rime 侧全局序号（用来回指选词）、是否算生僻，以及是否由内核纠错产出。 */
struct Candidate {
  std::string text;
  std::string comment;
  int index = -1;
  bool rare = false;
  bool corrected = false;
  bool guessed = false;
};

using Candidates = std::vector<Candidate>;

}  // namespace zg

#endif  // ZG_CORE_TYPES_H_
