// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 词库词表：判断某个词是不是词库里现成的词（纠错判可信度用）。
#ifndef ZG_CORE_WORDSET_H_
#define ZG_CORE_WORDSET_H_

#include <cstdint>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace zg {

class WordSet {
 public:
  static WordSet &instance();
  /** 载入 rime 词库文件（dict.yaml 的「词<TAB>拼音<TAB>权重」行）；只做一次。 */
  bool load(const std::string &dictYaml);
  /** 从已读入内存的 dict.yaml 正文载入，供与 CodeWeights 共享单次磁盘读取。 */
  bool loadFromBuffer(std::string_view data);
  bool loaded() const { return loaded_; }
  bool contains(const std::string &word) const;
  /** 词库中该词的最大权重；不存在时返回 0。 */
  int weightOf(const std::string &word) const;
  /** 单字在词库里是否有指定全拼读音。 */
  bool hasReading(const std::string &word, const std::string &pinyin) const;
  size_t size() const { return weights_.size(); }

 private:
  bool loaded_ = false;
  std::unordered_map<std::string, uint32_t> weights_;
  std::unordered_map<std::string, std::vector<std::string>> charReadings_;
};

}  // namespace zg

#endif  // ZG_CORE_WORDSET_H_
