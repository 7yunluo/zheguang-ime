// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 词库词表：提供词典命中、最大词频、单字分读音词频及二字词尾音节读音查询。
#ifndef ZG_CORE_WORDSET_H_
#define ZG_CORE_WORDSET_H_

#include <cstdint>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

namespace zg {

class WordSet {
 public:
  WordSet() = default;

  static WordSet &instance();
  /** 载入 rime 词库文件（dict.yaml 的「词<TAB>拼音<TAB>权重」行）；只做一次。 */
  bool load(const std::string &dictYaml);
  /** 从已读入内存的 dict.yaml 正文载入，供与 CodeWeights 共享单次磁盘读取。 */
  bool loadFromBuffer(std::string_view data);
  /** 清空已载入词表（单元测试隔离用）。 */
  void reset();
  bool loaded() const { return loaded_; }
  bool contains(const std::string &word) const;
  /** 词库中该词的最大权重；不存在时返回 0。 */
  int weightOf(const std::string &word) const;
  /**
   * 查询词在指定读音下的词频权重：
   * - 单字且给出非空全拼读音时，返回该读音精确权重（该字存在读音记录但不含此读音时返回 0）；
   * - 多字词或无读音记录时回退至最大权重 `weightOf(word)`。
   */
  int weightOfReading(const std::string &word, const std::string &pinyin) const;
  /** 单字在词库里是否有指定全拼读音。 */
  bool hasReading(const std::string &word, const std::string &pinyin) const;
  /** 返回单字在词库中的所有已收录全拼读音。 */
  std::vector<std::string> readingsOf(const std::string &ch) const;
  /**
   * 判断单字在指定读音下是否属于非主读音（罕见多音字读法，如 哪@ne、说@shui、没@mo）：
   * 条件为 `readingWeight * 5 < maxWeight`（且 `maxWeight > 0`）。
   */
  bool isRarePolyphoneReading(const std::string &ch,
                              const std::string &pinyin) const;
  /** 判断词库中是否存在指定词条且其末音节与 `lastSyllable` 匹配（用于区分 淹没@mo 与 还没@mei）。 */
  bool hasWordEndingWithReading(const std::string &word,
                                const std::string &lastSyllable) const;
  /** 便捷封装：判断 `prevChar + ch` 是否在词库中构成末音节为 `lastSyllable` 的词条。 */
  bool hasCompoundReading(const std::string &prevChar,
                          const std::string &ch,
                          const std::string &lastSyllable) const;
  size_t size() const { return weights_.size(); }

 private:
  bool loaded_ = false;
  std::unordered_map<std::string, uint32_t> weights_;
  std::unordered_map<std::string, std::vector<std::pair<std::string, uint32_t>>>
      charReadingWeights_;
  /** 二字词末音节紧凑编码表（每 10 bit 存一个音节编号，最多内联 6 个不同末读音）。 */
  std::unordered_map<std::string, uint64_t> word2LastReadings_;
  /** 极少数超出 6 个末读音或非标准音节的溢出兜底表。 */
  std::unordered_map<std::string, std::vector<std::string>>
      word2LastReadingsOverflow_;
};

}  // namespace zg

#endif  // ZG_CORE_WORDSET_H_
