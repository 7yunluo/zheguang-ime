// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 本文件的断言式自测入口：标点转换、成对标点、快捷短语存取格式。
#include <cstdio>
#include <string>
#include <vector>

#include "punctuation.h"
#include "quick_phrases.h"
#include "text.h"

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

// 快捷短语快速输入编码与匹配（对齐安卓端 QuickPhraseTypingTest）。
void testQuickPhraseTyping() {
  zg::resetQuickPhraseLexiconForTest();
  const std::string miniDict =
      "---\nname: test\n...\n"
      "公\tgong\t5000\n"
      "司\tsi\t5000\n"
      "邮\tyou\t4000\n"
      "箱\txiang\t4000\n"
      "我\two\t9000\n"
      "的\tde\t9000\n"
      "长\tchang\t4000\n"
      "有\tyou\t5000\n"
      "银\tyin\t3000\n"
      "行\thang\t8000\n"
      "行\txing\t7000\n"
      "银行\tyin hang\t43000\n"
      "北\tbei\t5000\n"
      "京\tjing\t5000\n";
  expectTrue(zg::loadQuickPhraseLexiconFromDictBuffer(miniDict), "加载测试拼音表");
  expectEqual(zg::quickPhrasePinyinOfHan("行"), "xing", "单字默认读音覆盖");
  expectEqual(zg::quickPhrasePinyinOfHan("银行"), "yin hang", "多音词级读音优先");

  const std::vector<zg::QuickPhrase> phrases = {
      {"公司", "晢珖输入法工作室"},
      {"qq", "123456789"},
      {"", "没有名字的短语"},
      {"邮箱", "abc@example.com\n第二行"},
      {"我的，QQ", "987654321"},
      {"公司 wifi", "office-5g"},
      {"北京", "海淀区"},
      {"🙂", "表情名"},
      {"有", "有的"},
  };

  // 全拼精准匹配（含分隔符、大小写、混排名称、跳过无名与不可读名称）
  const auto fullEntries = zg::indexQuickPhrases(phrases, "zheguang_pinyin");
  const auto mGongsi = zg::matchQuickPhrases(fullEntries, "gongsi");
  expectTrue(mGongsi.size() == 1 && mGongsi[0].text == "晢珖输入法工作室", "全拼命中公司");
  const auto mSep = zg::matchQuickPhrases(fullEntries, "gong'si");
  expectTrue(mSep.size() == 1 && mSep[0].text == "晢珖输入法工作室", "全拼忽略音节分隔符");
  expectTrue(zg::matchQuickPhrases(fullEntries, "gong").empty(), "只打一半不命中");
  const auto mQq = zg::matchQuickPhrases(fullEntries, "QQ");
  expectTrue(mQq.size() == 1 && mQq[0].text == "123456789", "英文名称不区分大小写");
  const auto mMix = zg::matchQuickPhrases(fullEntries, "wodeqq");
  expectTrue(mMix.size() == 1 && mMix[0].text == "987654321", "中英标点混排名称命中");
  const auto mWifi = zg::matchQuickPhrases(fullEntries, "gongsiwifi");
  expectTrue(mWifi.size() == 1 && mWifi[0].text == "office-5g", "中英空格混排名称命中");
  expectTrue(zg::matchQuickPhrases(fullEntries, "meiyoumingzideduanyu").empty(), "无名称短语跳过");

  // 多行短语：候选栏单行预览、上屏保留换行
  const auto mMail = zg::matchQuickPhrases(fullEntries, "youxiang");
  expectTrue(mMail.size() == 1, "全拼命中邮箱");
  if (!mMail.empty()) {
    expectEqual(mMail[0].display, "abc@example.com 第二行", "多行短语单行预览");
    expectEqual(mMail[0].text, "abc@example.com\n第二行", "多行短语保留完整内容");
  }

  // 超长内容仅在候选栏截断至 24 字 + …
  std::string forty;
  for (int i = 0; i < 40; ++i) forty += "一";
  const auto longEntries = zg::indexQuickPhrases({{"长", forty}}, "zheguang_pinyin");
  expectTrue(longEntries.size() == 1, "超长短语编入索引");
  if (!longEntries.empty()) {
    expectTrue(zg::utf8Length(longEntries[0].display) == 25, "超长短语预览 25 字");
    expectTrue(longEntries[0].display.size() >= 3 &&
                   longEntries[0].display.substr(longEntries[0].display.size() - 3) == "…",
               "超长短语末尾带省略号");
    expectEqual(longEntries[0].text, forty, "超长短语上屏保持 40 字完整内容");
  }

  // 小鹤双拼与微软双拼（含分号韵母）
  const auto xhEntries = zg::indexQuickPhrases(phrases, "zheguang_flypy");
  const auto xhGs = zg::matchQuickPhrases(xhEntries, "gssi");
  expectTrue(xhGs.size() == 1 && xhGs[0].text == "晢珖输入法工作室", "小鹤双拼命中公司");
  expectTrue(zg::matchQuickPhrases(xhEntries, "gongsi").empty(), "双拼下打全拼不命中");
  const auto xhWifi = zg::matchQuickPhrases(xhEntries, "gssiwifi");
  expectTrue(xhWifi.size() == 1 && xhWifi[0].text == "office-5g", "小鹤双拼中英混排命中");
  const auto xhMail = zg::matchQuickPhrases(xhEntries, "yzxl");
  expectTrue(xhMail.size() == 1 && xhMail[0].text == "abc@example.com\n第二行", "小鹤双拼命中邮箱");

  const auto msEntries = zg::indexQuickPhrases(phrases, "zheguang_microsoft");
  const auto msBj = zg::matchQuickPhrases(msEntries, "bzj;");
  expectTrue(msBj.size() == 1 && msBj[0].text == "海淀区", "微软双拼含分号韵母命中");

  zg::resetQuickPhraseLexiconForTest();
}

}  // namespace

int main() {
  testConvert();
  testPairs();
  testQuickPhrases();
  testQuickPhraseTyping();
  std::printf("%d 项检查，%d 项失败\n", checks, failures);
  return failures == 0 ? 0 : 1;
}
