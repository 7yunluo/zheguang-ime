// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 标点键的最终输出：中文转换 + 成对补全，英文模式原样不补。
#include <cstdio>
#include <string>

#include "punctuation.h"
#include "text.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

}  // namespace

int main() {
  {  // 中文 + 转换 + 成对
    auto out = zg::punctuationOutput("(", false, true, true);
    check("中文左括号补全为全角", out.text == "（）");
    check("光标落在括号中间（字符数）", out.cursorInside && out.cursor == 1);
  }
  {  // 中文单个标点
    auto out = zg::punctuationOutput(",", false, true, true);
    check("中文逗号", out.text == "，");
    check("逗号不补全", !out.cursorInside);
  }
  {  // 英文模式：原样、不补全
    auto out = zg::punctuationOutput("(", true, true, true);
    check("英文左括号原样", out.text == "(");
    check("英文不补全", !out.cursorInside);
  }
  {  // 关掉中文标点：半角原样，但仍可成对补全
    auto out = zg::punctuationOutput("(", false, false, true);
    check("关掉中文标点保持半角", out.text == "()");
  }
  {  // 关掉成对补全
    auto out = zg::punctuationOutput("(", false, true, false);
    check("关掉补全只剩全角左括号", out.text == "（");
  }
  {  // 不需要补全的符号
    auto out = zg::punctuationOutput(";", false, true, true);
    check("分号只转换", out.text == "；");
  }
  {  // 反斜杠是顿号、竖线是间隔号；英文模式与关掉中文标点时原样
    check("中文反斜杠是顿号",
          zg::punctuationOutput("\\", false, true, true).text == "、");
    check("中文竖线是间隔号",
          zg::punctuationOutput("|", false, true, true).text == "·");
    check("顿号不补全", !zg::punctuationOutput("\\", false, true, true).cursorInside);
    check("英文模式反斜杠原样",
          zg::punctuationOutput("\\", true, true, true).text == "\\");
    check("英文模式竖线原样",
          zg::punctuationOutput("|", true, true, true).text == "|");
    check("关掉中文标点竖线原样",
          zg::punctuationOutput("|", false, false, true).text == "|");
    check("中文反引号是间隔号",
          zg::punctuationOutput("`", false, true, true).text == "·");
    check("中文美元符是人民币符号",
          zg::punctuationOutput("$", false, true, true).text == "￥");
    check("中文脱字符是省略号",
          zg::punctuationOutput("^", false, true, true).text == "……");
    check("中文下划线是破折号",
          zg::punctuationOutput("_", false, true, true).text == "——");
    check("英文模式美元符原样",
          zg::punctuationOutput("$", true, true, true).text == "$");
    check("英文模式脱字符原样",
          zg::punctuationOutput("^", true, true, true).text == "^");
    check("英文模式下划线原样",
          zg::punctuationOutput("_", true, true, true).text == "_");
    check("英文模式反引号原样",
          zg::punctuationOutput("`", true, true, true).text == "`");
    check("关掉中文标点脱字符原样",
          zg::punctuationOutput("^", false, false, true).text == "^");
  }
  {  // 中文双引号与单引号成对补全
    auto dbl = zg::punctuationOutput("\"", false, true, true);
    check("中文双引号补全", dbl.text == "“”");
    check("中文双引号光标居中", dbl.cursorInside && dbl.cursor == 1);
    auto sgl = zg::punctuationOutput("'", false, true, true);
    check("中文单引号补全", sgl.text == "‘’");
    check("中文单引号光标居中", sgl.cursorInside && sgl.cursor == 1);
  }
  {  // 全角转换：空格、数字、字母、半角标点转全角，已有中文标点保持不变
    check("全角空格", zg::toFullWidth(" ") == "　");
    check("全角字母与数字", zg::toFullWidth("Abc123") == "Ａｂｃ１２３");
    check("全角标点与中文混合", zg::toFullWidth("$，。") == "＄，。");
  }
  {  // 前文英数自动半角标点 + 退格恢复正常状态
    zg::SmartPunctTracker tracker;
    check("www 后按 . 保持英文点",
          tracker.shouldKeepHalf('.', "", true, "www"));
    tracker.onPunctuationCommitted(".");

    check("11 后按 . 保持英文点",
          tracker.shouldKeepHalf('.', "", true, "11"));
    tracker.onPunctuationCommitted(".");

    check("hello 后按 , 保持英文逗号",
          tracker.shouldKeepHalf(',', "", true, "hello"));
    tracker.onPunctuationCommitted(",");

    check("http 后按 : 保持英文冒号",
          tracker.shouldKeepHalf(':', "", true, "http"));
    tracker.onPunctuationCommitted(":");

    check("括号在英文后不转半角（避免破坏中文配对）",
          !tracker.shouldKeepHalf(')', "", true, "abc"));
    check("中文后按 . 仍为中文句号",
          !tracker.shouldKeepHalf('.', "", true, "你好"));
    check("空格后按 . 仍为中文句号",
          !tracker.shouldKeepHalf('.', "", true, "www "));

    // 退格后变回正常状态：11. -> 退格 -> 再按 . -> 中文句号
    check("退格前 11 后按 . 为半角",
          tracker.shouldKeepHalf('.', "", true, "11"));
    tracker.onPunctuationCommitted(".");
    tracker.onBackspace();
    check("退格后即使前文仍是 11 也恢复中文句号",
          !tracker.shouldKeepHalf('.', "", true, "11"));
    tracker.onPunctuationCommitted("。");

    // 退格后重新输入数字，恢复智能检测
    tracker.onBackspace();
    tracker.onPassThroughKey('2');
    check("退格后再输数字 2 恢复自动半角",
          tracker.shouldKeepHalf('.', "", true, "12"));
    tracker.onPunctuationCommitted(".");

    // 组字同键落词优先于滞后的 surrounding
    check("前文为中文但刚落词 hello 时 . 保持半角",
          tracker.shouldKeepHalf('.', "hello", true, "访问"));
    check("前文为数字但刚落词 你 时 . 保持中文",
          !tracker.shouldKeepHalf('.', "你", true, "123"));

    // 不支持 surroundingText 的终端等宿主：依赖兜底字符
    tracker.reset();
    tracker.onPassThroughKey('1');
    tracker.onPassThroughKey('1');
    check("无 surrounding 时直通数字 11 后 . 保持半角",
          tracker.shouldKeepHalf('.', "", false, ""));
    tracker.onPunctuationCommitted(".");
    tracker.onBackspace();
    check("无 surrounding 时退格后恢复中文句号",
          !tracker.shouldKeepHalf('.', "", false, ""));
    tracker.onTextCommitted("www");
    check("无 surrounding 时刚提交 www 后 . 保持半角",
          tracker.shouldKeepHalf('.', "", false, ""));
    tracker.onPunctuationCommitted(".");
    check("无 surrounding 时 www. 后连续按 . 保持半角",
          tracker.shouldKeepHalf('.', "", false, ""));
    tracker.onPunctuationCommitted(".");
    check("无 surrounding 时 www.. 后连续按 , 保持半角",
          tracker.shouldKeepHalf(',', "", false, ""));
    tracker.onPunctuationCommitted(",");
    tracker.onBackspace();
    check("无 surrounding 时连续半角后退格恢复中文逗号",
          !tracker.shouldKeepHalf(',', "", false, ""));
    tracker.onPunctuationCommitted("，");
    check("无 surrounding 时退格恢复中文后再按 , 仍为中文",
          !tracker.shouldKeepHalf(',', "", false, ""));
    tracker.onPunctuationCommitted("，");

    tracker.onTextCommitted("www");
    tracker.onPassThroughKey(' ');
    check("无 surrounding 时按空格后 . 恢复中文",
          !tracker.shouldKeepHalf('.', "", false, ""));

    // 有 surrounding 时：连续输入标点保持英文半角，仅退格后切回中文
    tracker.reset();
    check("www 后按 . 为半角",
          tracker.shouldKeepHalf('.', "", true, "www"));
    tracker.onPunctuationCommitted(".");
    check("www. 后连续按 . 保持半角",
          tracker.shouldKeepHalf('.', "", true, "www."));
    tracker.onPunctuationCommitted(".");
    check("www.. 后连续按 , 保持半角（单字符 surrounding 同样生效）",
          tracker.shouldKeepHalf(',', "", true, "."));
    tracker.onPunctuationCommitted(",");
    check("www.., 后连续按 ! 保持半角",
          tracker.shouldKeepHalf('!', "", true, "www..,"));
    tracker.onPunctuationCommitted("!");
    tracker.onBackspace();
    check("连续半角标点后按退格，下一次 , 变回中文逗号",
          !tracker.shouldKeepHalf(',', "", true, "www..,"));
    tracker.onPunctuationCommitted("，");
    check("退格变回中文后继续按 , 保持中文逗号",
          !tracker.shouldKeepHalf(',', "", true, "www..,，"));
    tracker.onPunctuationCommitted("，");

    // 连续半角态下若光标移至中文后或插入配对中文标点/中文词，不误判为半角
    tracker.reset();
    check("www 后按 , 为半角",
          tracker.shouldKeepHalf(',', "", true, "www"));
    tracker.onPunctuationCommitted(",");
    check("光标移至中文后按 . 恢复中文句号",
          !tracker.shouldKeepHalf('.', "", true, "你好"));
    tracker.onPunctuationCommitted("。");

    tracker.reset();
    check("www 后按 . 为半角（配对测试）",
          tracker.shouldKeepHalf('.', "", true, "www"));
    tracker.onPunctuationCommitted(".");
    check("连续态后按左括号不保持半角",
          !tracker.shouldKeepHalf('(', "", true, "www."));
    tracker.onPunctuationCommitted("（）");
    check("插入中文括号后再按 . 恢复中文句号",
          !tracker.shouldKeepHalf('.', "", true, "www.（"));
    tracker.onPunctuationCommitted("。");
  }

  {  // 语境感知标点（小数/时间/版本号/网址 vs 中文散文夹英文）+ 空配对退格 + 盘古之白自动空格
    zg::SmartPunctTracker tracker;
    check("小数 3 后按 . 保持半角",
          tracker.shouldKeepHalfWithScene('.', "", true, "价格3", zg::InputScene::Chat));
    tracker.reset();
    check("时间 12 后按 : 保持半角",
          tracker.shouldKeepHalfWithScene(':', "", true, "现在12", zg::InputScene::Chat));
    tracker.reset();
    check("版本号 v1 后按 . 保持半角",
          tracker.shouldKeepHalfWithScene('.', "", true, "发布v1", zg::InputScene::Chat));
    tracker.reset();
    check("网址 https 后按 : 保持半角",
          tracker.shouldKeepHalfWithScene(':', "", true, "打开https", zg::InputScene::Chat));
    tracker.reset();
    check("中文散文夹英文词后按 , 恢复中文逗号",
          !tracker.shouldKeepHalfWithScene(',', "", true, "我用Python", zg::InputScene::Chat));
    tracker.reset();
    check("CodeTerminal 场景英文词后按 , 保持半角",
          tracker.shouldKeepHalfWithScene(',', "", true, "我用Python", zg::InputScene::CodeTerminal));

    // 空配对自动退格检测
    check("空中文括号识别为成对空框", zg::isEmptyAutoPair("测试（", "）后文"));
    check("空中文双引号识别为成对空框", zg::isEmptyAutoPair("“", "”"));
    check("空英文括号识别为成对空框", zg::isEmptyAutoPair("fn(", ")"));
    check("非空括号不误判", !zg::isEmptyAutoPair("（内容", "）"));
    check("不匹配括号不误判", !zg::isEmptyAutoPair("（", "】"));

    // 盘古之白中英/数字自动空格（左、右、内部、句中及智能例外）
    check("中文接英文自动加空格",
          zg::autoSpaceBetween("使用", "Python", zg::InputScene::DocsNotes) == " Python");
    check("英文接中文自动加空格",
          zg::autoSpaceBetween("Python", "脚本", zg::InputScene::DocsNotes) == " 脚本");
    check("单位符号不加空格",
          zg::autoSpaceBetween("增长50", "%", zg::InputScene::DocsNotes) == "%");
    check("温度单位不加空格",
          zg::autoSpaceBetween("室温26", "℃", zg::InputScene::DocsNotes) == "℃");
    check("角度单位不加空格",
          zg::autoSpaceBetween("旋转90", "°", zg::InputScene::DocsNotes) == "°");
    check("货币前缀不加空格",
          zg::autoSpaceBetween("￥", "100", zg::InputScene::DocsNotes) == "100");
    check("CodeTerminal 不自动加空格",
          zg::autoSpaceBetween("使用", "Python", zg::InputScene::CodeTerminal) == "Python");
    check("开关关闭时不自动加空格",
          zg::autoSpaceBetween("使用", "Python", zg::InputScene::DocsNotes, false) == "Python");

    // 内部中英/数字交界自动空格
    {
      const auto p1 = zg::planAutoSpacing("", "写Python", "", true, false);
      check("单次混排 写Python -> 写 Python",
            p1.text == "写 Python" && !p1.leadingSpaceAdded &&
                p1.internalSpaceAdded && !p1.trailingSpaceAdded);
      const auto p2 = zg::planAutoSpacing("", "买3个苹果", "", true, false);
      check("单次混排 买3个苹果 -> 买 3 个苹果",
            p2.text == "买 3 个苹果" && p2.internalSpaceAdded);
      const auto p3 = zg::planAutoSpacing("", "打开GitHub", "", true, false);
      check("单次混排 打开GitHub -> 打开 GitHub",
            p3.text == "打开 GitHub" && p3.internalSpaceAdded);
    }

    // 句中插入（左右双向空格）
    {
      const auto mid = zg::planAutoSpacing("你好", "GitHub", "世界", true, false);
      check("句中插入 你好|世界 + GitHub -> ' GitHub '",
            mid.text == " GitHub " && mid.leadingSpaceAdded &&
                mid.trailingSpaceAdded && !mid.internalSpaceAdded);
      const auto noDouble =
          zg::planAutoSpacing("你好 ", "GitHub", " 世界", true, false);
      check("两侧已有空格绝不产生双空格",
            noDouble.text == "GitHub" && !noDouble.anySpaceAdded());
    }

    // 智能例外：序数、日期时间、网址/邮箱/版本号/路径
    {
      check("第1个 不插空格",
            zg::planAutoSpacing("", "第1个", "", true, false).text == "第1个");
      check("第 + 1 不插空格",
            zg::planAutoSpacing("第", "1", "", true, false).text == "1");
      check("第1 + 个 不插空格",
            zg::planAutoSpacing("第1", "个", "", true, false).text == "个");
      check("周3 不插空格",
            zg::planAutoSpacing("", "周3", "", true, false).text == "周3");
      check("初2 不插空格",
            zg::planAutoSpacing("", "初2", "", true, false).text == "初2");
      check("高3 不插空格",
            zg::planAutoSpacing("", "高3", "", true, false).text == "高3");
      check("2026年12月25日 不插空格",
            zg::planAutoSpacing("", "2026年12月25日", "", true, false).text ==
                "2026年12月25日");
      check("3点15分 不插空格",
            zg::planAutoSpacing("", "3点15分", "", true, false).text == "3点15分");
      check("网址 https:// 不插空格",
            zg::planAutoSpacing("访问", "https://example.com", "", true, false).text ==
                "https://example.com");
      check("邮箱 a@b.com 不插空格",
            zg::planAutoSpacing("联系", "a@b.com", "", true, false).text == "a@b.com");
      check("版本号 v1.2 不插空格",
            zg::planAutoSpacing("升级", "v1.2", "", true, false).text == "v1.2");
      check("路径 /usr/bin 不插空格",
            zg::planAutoSpacing("目录", "/usr/bin", "", true, false).text == "/usr/bin");
    }

    // 连续对话模拟：你好 -> pangu -> 的 => 你好 pangu 的
    {
      std::string doc = "你好";
      const auto s1 = zg::planAutoSpacing(doc, "pangu", "", true, false);
      doc += s1.text;
      const auto s2 = zg::planAutoSpacing(doc, "的", "", true, false);
      doc += s2.text;
      check("你好 -> pangu -> 的 => 你好 pangu 的", doc == "你好 pangu 的");
    }
  }

  if (failures == 0) {
    std::puts("OK: 标点输出用例全部通过");
  }
  return failures == 0 ? 0 : 1;
}
