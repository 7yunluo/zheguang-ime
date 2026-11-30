// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 生僻字读音表：按音节查常用字表之外的汉字。
#ifndef ZG_ENGINE_RARE_CHARS_H_
#define ZG_ENGINE_RARE_CHARS_H_

#include <set>
#include <string>
#include <unordered_map>
#include <vector>

namespace zg {

class RareChars {
 public:
  static RareChars &instance();

  /** 载入读音表（支持 .gz）；已载入过直接返回真。 */
  bool load(const std::string &path);
  bool loaded() const { return loaded_; }

  /** 该音节的生僻字，按表里的顺序逐字切成 UTF-8 串；没有这个音节时为空。 */
  std::vector<std::string> charsOf(const std::string &syllable) const;

 private:
  std::unordered_map<std::string, std::string> table_;
  bool loaded_ = false;
};

/** 常用字表读成集合：一行若干字，逐字去重。 */
std::set<std::string> loadCommonChars(const std::string &path);

}  // namespace zg

#endif  // ZG_ENGINE_RARE_CHARS_H_
