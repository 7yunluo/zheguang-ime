// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 快捷短语的存储格式：一行一条，名称与内容用制表符隔开，内容里的换行/制表符/反斜杠转义。
#ifndef ZG_CORE_QUICK_PHRASES_H_
#define ZG_CORE_QUICK_PHRASES_H_

#include <cstdint>
#include <mutex>
#include <set>
#include <string>
#include <unordered_map>
#include <vector>

namespace zg {

/** 一条快捷短语：名称做列表标签，内容是要上屏的文字。 */
struct QuickPhrase {
  std::string label;    // 名称，可以为空
  std::string content;  // 内容，可含换行
};

/** 解析存储串；空条目、坏行与内容为空的条目跳过。 */
std::vector<QuickPhrase> parseQuickPhrases(const std::string &stored);
/** 写回存储串，内容为空的条目不写。 */
std::string formatQuickPhrases(const std::vector<QuickPhrase> &phrases);
/** 面板里显示用的标题：名称优先，否则取内容第一行开头十个字。 */
std::string quickPhraseTitle(const QuickPhrase &phrase);

/** 名称压成单行并去掉首尾空白。 */
std::string cleanQuickPhraseLabel(const std::string &value);
/** 内容统一成换行符并去掉首尾空白。 */
std::string cleanQuickPhraseContent(const std::string &value);

/**
 * 从整段上屏文本中按顺序剔除本次部分选字已选中的快捷短语片段，
 * 仅保留用户真实拼写上屏的文字用于输入统计。
 */
std::string stripQuickPhraseParts(
    const std::string &committed,
    const std::vector<std::string> &pickedQuickPhrases);

/**
 * 快捷短语命中查询器（按路径与 mtime/size 惰性缓存 `quick_phrase_<schema>.txt`）。
 * 仅用于精确识别来自 `table_translator@quick_phrase` 的快捷短语候选，
 * 避免把快捷短语展开计入输入统计，同时不误伤普通词库与用户自造词/学习词。
 */
class QuickPhraseLookup {
 public:
  static QuickPhraseLookup &instance();

  /**
   * 判断在 [schemaId] 下使用编码 [code] 选出的无拼音注释候选 [text] 是否来自快捷短语表。
   * 支持繁体输出回查简体表项以及部分选字前缀码匹配。
   */
  bool matches(const std::string &schemaId, const std::string &code,
               const std::string &text);

  /** 清空内存缓存（重新部署或测试切换目录时调用）。 */
  void reset();

 private:
  struct TableCache {
    std::string path;
    bool exists = false;
    int64_t mtimeTicks = 0;
    uintmax_t fileSize = 0;
    std::unordered_map<std::string, std::set<std::string>> codesByWord;
  };

  void reloadLocked(TableCache &cache, const std::string &path);

  std::mutex mutex_;
  std::unordered_map<std::string, TableCache> tablesBySuffix_;
};

}  // namespace zg

#endif  // ZG_CORE_QUICK_PHRASES_H_
