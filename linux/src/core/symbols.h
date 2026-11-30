// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 快速打符号的名字表：编码或候选正好是符号的名字时补一条符号候选。
#ifndef ZG_CORE_SYMBOLS_H_
#define ZG_CORE_SYMBOLS_H_

#include <string>
#include <unordered_map>

#include "core/types.h"

namespace zg {

class SymbolNames {
 public:
  static SymbolNames &instance();

  /** 载入名字表（`名字<TAB>符号`，`#` 开头是注释）；已载入过直接返回真。 */
  bool load(const std::string &path);
  bool loaded() const { return loaded_; }

  /** 编码整串就是一个英文符号名时的符号（`sigma` → `σ`），没有时为空。 */
  std::string forInput(const std::string &input) const;

  /** 候选最前面几条里有汉字符号名时的符号（`左箭头` → `←`），没有时为空。 */
  std::string forCandidates(const Candidates &candidates) const;

  /** 先按编码、再按候选取符号。 */
  std::string match(const std::string &input,
                    const Candidates &candidates) const;

 private:
  std::unordered_map<std::string, std::string> latin_;
  std::unordered_map<std::string, std::string> han_;
  bool loaded_ = false;
};

}  // namespace zg

#endif  // ZG_CORE_SYMBOLS_H_
