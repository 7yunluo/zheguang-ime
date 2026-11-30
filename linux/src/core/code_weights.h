// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 读音 → 词频表：纠错变体按读音在词库里的词频排先后。
#ifndef ZG_CORE_CODE_WEIGHTS_H_
#define ZG_CORE_CODE_WEIGHTS_H_

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace zg {

class CodeWeights {
 public:
  /** 低于这个词频的读音不参与排序，压体积。 */
  static constexpr int kMinWeight = 100;

  static CodeWeights &instance();

  /** 载入 rime 词库（dict.yaml 的「词<TAB>编码<TAB>权重」行）；只做一次。 */
  bool load(const std::string &dictYaml);
  /** 从已读入内存的 dict.yaml 正文载入，供与 WordSet 共享单次磁盘读取。 */
  bool loadFromBuffer(std::string_view data);
  bool loaded() const { return loaded_; }

  /** 读音（去掉分隔符）在词库里的最高词频；没有这个读音、太冷门或者还没载入时是 0。 */
  int weightOf(const std::string &code) const;
  size_t size() const { return entries_.size(); }

 private:
  bool loaded_ = false;
  // 按哈希排序的 (哈希, 词频)，二分查找
  std::vector<std::pair<uint32_t, uint32_t>> entries_;
};

}  // namespace zg

#endif  // ZG_CORE_CODE_WEIGHTS_H_
