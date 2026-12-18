// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 本文件的断言式自测入口：标点转换、成对标点、快捷短语存取格式。
#include <cstdio>
#include <string>
#include <vector>

#include "punctuation.h"
#include "quick_phrases.h"

namespace {

int checks = 0;
int failures = 0;

void expectEqual(const std::string &actual, const std::string &expected,
                 const std::string &what) {
  ++checks;
  if (actual != expected) {
    ++failures;
    std::printf("FAIL %s：期望 [%s] 实得 [%s]\n", what.c_str(), expected.c_str(),
                actual.c_str());
  }
}

void expectTrue(bool value, const std::string &what) {
  ++checks;
  if (!value) {
    ++failures;
    std::printf("FAIL %s\n", what.c_str());
  }
}

bool samePhrases(const std::vector<zg::QuickPhrase> &left,
                 const std::vector<zg::QuickPhrase> &right) {
  if (left.size() != right.size()) {
    return false;
  }
  for (size_t i = 0; i < left.size(); ++i) {
    if (left[i].label != right[i].label || left[i].content != right[i].content) {
      return false;
    }
  }
  return true;
}

// 标点转换：中文换中文标点，英文原样。
void testConvert() {
  expectEqual(zg::convertPunctuation(",", true), "，", "中文逗号");
  expectEqual(zg::convertPunctuation(".", true), "。", "中文句号");
  expectEqual(zg::convertPunctuation("?", true), "？", "中文问号");
  expectEqual(zg::convertPunctuation(":", true), "：", "中文冒号");
  expectEqual(zg::convertPunctuation("<>", true), "《》", "书名号");
  expectEqual(zg::convertPunctuation("()", true), "（）", "圆括号");
  expectEqual(zg::convertPunctuation("~", true), "～", "波浪号");
  expectEqual(zg::convertPunctuation("$", true), "￥", "人民币符号");
  expectEqual(zg::convertPunctuation("^", true), "……", "省略号");
  expectEqual(zg::convertPunctuation("_", true), "——", "破折号");
  expectEqual(zg::convertPunctuation("`", true), "·", "反引号转间隔号");
  expectEqual(zg::convertPunctuation("你好,世界!", true), "你好，世界！", "整段转换");
  expectEqual(zg::convertPunctuation("abc123", true), "abc123", "没标点的不动");

  expectEqual(zg::convertPunctuation("...", true), "…", "三连点转省略号");
  expectEqual(zg::convertPunctuation("", true), "", "空串");
  expectEqual(zg::convertPunctuation("", false), "", "英文空串");

  expectEqual(zg::convertPunctuation(",", false), ",", "英文模式半角原样");
  expectEqual(zg::convertPunctuation("，", false), "，", "英文模式全角原样");
  expectEqual(zg::convertPunctuation("...", false), "...", "英文模式三连点原样");
  expectEqual(zg::convertPunctuation("你好,世界!", false), "你好,世界!", "英文模式整段原样");
}

// 成对表：每一组左→右、右半边判定，以及反例。
void testPairs() {
  struct Row {
    const char *open;
    const char *close;
  };
  const Row rows[] = {
      {"(", ")"},   {"（", "）"}, {"[", "]"},  {"【", "】"}, {"〔", "〕"},
      {"{", "}"},   {"｛", "｝"}, {"<", ">"},  {"《", "》"}, {"〈", "〉"},
      {"「", "」"}, {"『", "』"}, {"‘", "’"}, {"“", "”"},
  };
  for (const auto &row : rows) {
    const std::string open = row.open;
    const std::string close = row.close;
    expectEqual(zg::closingPunctOf(open), close, "左标点补右：" + open);
    expectTrue(zg::isClosingPunct(close), "右半边判定：" + close);
    expectTrue(!zg::isClosingPunct(open), "左半边不算右：" + open);
    expectEqual(zg::closingPunctOf(close), "", "右半边不用补：" + close);
    expectTrue(!zg::isClosingPunct(open + close), "两个字符不算右半边：" + open + close);
  }

  expectEqual(zg::closingPunctOf(""), "", "空串没有配对");
  expectEqual(zg::closingPunctOf("a"), "", "字母没有配对");
  expectEqual(zg::closingPunctOf("（）"), "", "成对的两个字符不是单字符");
  expectTrue(!zg::isClosingPunct(""), "空串不是右半边");

  std::printf("成对表：%zu 组\n", sizeof(rows) / sizeof(rows[0]));
}

// 快捷短语：往返一致、单行化、老格式、空条目、标题退化。
void testQuickPhrases() {
  const std::vector<zg::QuickPhrase> items = {
      {"打招呼", "你好，我是七七。"},
      {"", "只有内容"},
      {"多行", "第一行\n第二行\t带制表符\\和反斜杠"},
  };
  const std::string stored = zg::formatQuickPhrases(items);
  expectTrue(stored.find("第一行\\n第二行") != std::string::npos, "内容里的换行写成转义");
  expectEqual(zg::formatQuickPhrases(zg::parseQuickPhrases(stored)), stored,
              "格式化→解析→格式化一致");
  expectTrue(samePhrases(zg::parseQuickPhrases(stored), items), "解析→格式化→再解析往返一致");

  expectTrue(samePhrases(zg::parseQuickPhrases("旧格式"),
                         {{"", "旧格式"}}),
             "老格式单列整行算内容");
  expectTrue(samePhrases(zg::parseQuickPhrases(""), {}), "空串解析为空表");
  expectEqual(zg::formatQuickPhrases({{"标题", ""}}), "", "内容为空的条目不写");
  expectEqual(zg::formatQuickPhrases({}), "", "空表写成空串");
  expectTrue(samePhrases(zg::parseQuickPhrases("标题\t\n\n甲\t乙"), {{"甲", "乙"}}),
             "空行与内容为空的行跳过");

  const std::string multiLine = zg::formatQuickPhrases({{"名", "甲\n乙\t丙\\丁"}});
  expectTrue(multiLine.find('\n') == std::string::npos, "一条短语占一行");
  expectTrue(multiLine.find('\\') != std::string::npos, "写下转义");
  expectTrue(samePhrases(zg::parseQuickPhrases(multiLine), {{"名", "甲\n乙\t丙\\丁"}}),
             "换行制表符反斜杠往返一致");

  // 标题退化
  expectEqual(zg::quickPhraseTitle({"打招呼", "你好"}), "打招呼", "有名称用名称");
  expectEqual(zg::quickPhraseTitle({"  名  ", "内容"}), "  名  ", "名称原样不改");
  expectEqual(zg::quickPhraseTitle({"", "你好，我是七七。"}), "你好，我是七七。",
              "没名称取内容");
  expectEqual(zg::quickPhraseTitle({"   ", "填内容"}), "填内容", "名称只有空白也算空");
  expectEqual(zg::quickPhraseTitle({"", "多行\n第二行"}), "多行", "只取内容第一行");
  expectEqual(zg::quickPhraseTitle({"", "  缩进内容  "}), "缩进内容", "内容去首尾空白");
  expectEqual(zg::quickPhraseTitle({"", "一二三四五六七八九十十一"}), "一二三四五六七八九十",
              "内容开头最多十个字");
  expectEqual(zg::quickPhraseTitle({"", ""}), "", "都空时给空串");
  expectEqual(zg::quickPhraseTitle({"", "\n第二行"}), "", "第一行空时也是空");

  // 名称与内容规整
  expectEqual(zg::cleanQuickPhraseLabel("  名\n称\t  "), "名 称", "名称压成单行");
  expectEqual(zg::cleanQuickPhraseContent("  甲\r\n乙\r丙  "), "甲\n乙\n丙", "内容统一换行");
}

}  // namespace

int main() {
  testConvert();
  testPairs();
  testQuickPhrases();
  std::printf("%d 项检查，%d 项失败\n", checks, failures);
  return failures == 0 ? 0 : 1;
}
