// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 繁简互转：词库统一存简体，繁体模式下显示候选时再换字形。
#ifndef ZG_CORE_HAN_VARIANT_H_
#define ZG_CORE_HAN_VARIANT_H_

#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>

namespace zg {

class HanVariant {
 public:
  HanVariant() = default;

  static HanVariant &instance();

  /** 载入繁→简与简→繁两张表（支持 .gz）；已载入过直接返回真。 */
  bool load(const std::string &t2sPath, const std::string &s2tPath);
  /** 从内存 TSV 文本载入繁→简与简→繁两张表（供 Android/JVM 从资源流初始化）。 */
  bool loadFromBuffers(std::string_view t2sData, std::string_view s2tData);
  /** 清空已载入的表（单元测试隔离用）。 */
  void reset();
  bool loaded() const { return loaded_; }

  /** 繁体写法转简体；未命中的字与符号原样留下。 */
  std::string toSimplified(const std::string &text) const;
  /** 简体写法转繁体；未命中的字与符号原样留下。 */
  std::string toTraditional(const std::string &text) const;

 private:
  /** 一张转换表：全部词条（含单字）、可作开头的首字、最长词条字数。 */
  struct Table {
    std::unordered_map<std::string, std::string> entries;
    std::unordered_set<std::string> starts;
    size_t maxChars = 1;
  };

  static bool loadTableFromText(std::string_view data, Table &table);
  /** 读一张 TSV 表，每行 `源<TAB>目标`。 */
  static bool loadTable(const std::string &path, Table &table);
  /** 按最长匹配转换；查不到时逐字原样复制。 */
  static std::string convert(const std::string &text, const Table &table);

  Table t2s_;
  Table s2t_;
  bool loaded_ = false;
};

}  // namespace zg

#endif  // ZG_CORE_HAN_VARIANT_H_
