// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 快捷短语的存储格式：一行一条，名称与内容用制表符隔开，内容里的换行/制表符/反斜杠转义。
#ifndef ZG_CORE_QUICK_PHRASES_H_
#define ZG_CORE_QUICK_PHRASES_H_

#include <string>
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

}  // namespace zg

#endif  // ZG_CORE_QUICK_PHRASES_H_
