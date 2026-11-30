// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 自学习纯英文单词表（保留大小写）与混输管线集成测试。
#include <cstdio>
#include <filesystem>
#include <string>
#include <vector>

#include "english_learned.h"
#include "mixed.h"
#include "paths.h"
#include "pipeline.h"
#include "types.h"

namespace {

int checks = 0;
int failures = 0;

void expectTrue(bool value, const std::string &what) {
  ++checks;
  if (!value) {
    ++failures;
    std::printf("FAIL %s\n", what.c_str());
  }
}

void expectEqual(const std::string &actual, const std::string &expected,
                 const std::string &what) {
  ++checks;
  if (actual != expected) {
    ++failures;
    std::printf("FAIL %s：期望 [%s] 实得 [%s]\n", what.c_str(), expected.c_str(),
                actual.c_str());
  }
}

std::string join(const std::vector<std::string> &items) {
  std::string out;
  for (const auto &item : items) {
    if (!out.empty()) out += ",";
    out += item;
  }
  return out;
}

std::string joinCandidates(const zg::Candidates &items) {
  std::string out;
  for (const auto &item : items) {
    if (!out.empty()) out += ",";
    out += item.text;
  }
  return out;
}

zg::Candidates makeCandidates(const std::vector<std::string> &texts) {
  zg::Candidates out;
  for (const auto &text : texts) {
    zg::Candidate c;
    c.text = text;
    c.index = 0;
    out.push_back(c);
  }
  return out;
}

void testPureEnglishValidation() {
  expectTrue(zg::EnglishLearned::isPureEnglish("AI"), "两字母纯英文合法");
  expectTrue(zg::EnglishLearned::isPureEnglish("Antigravity"), "混合大小写合法");
  expectTrue(zg::EnglishLearned::isPureEnglish("iPhone"), "驼峰大小写合法");
  expectTrue(zg::EnglishLearned::isPureEnglish(std::string(48, 'a')), "48 字母合法");
  expectTrue(!zg::EnglishLearned::isPureEnglish(""), "空串非法");
  expectTrue(!zg::EnglishLearned::isPureEnglish("a"), "单字母非法");
  expectTrue(!zg::EnglishLearned::isPureEnglish(std::string(49, 'a')), "超长非法");
  expectTrue(!zg::EnglishLearned::isPureEnglish("GPT4"), "含数字非法");
  expectTrue(!zg::EnglishLearned::isPureEnglish("don't"), "含撇号非法");
  expectTrue(!zg::EnglishLearned::isPureEnglish("foo_bar"), "含下划线非法");
  expectTrue(!zg::EnglishLearned::isPureEnglish("看go"), "含汉字非法");
}

void testLearnRankPersistRemove() {
  const auto root =
      std::filesystem::temp_directory_path() / "zg-english-learned-test";
  std::filesystem::remove_all(root);
  const std::string path = zg::pathToUtf8(root / "english_learned.tsv");

  auto &el = zg::EnglishLearned::instance();
  el.reset();
  el.load(path);

  expectTrue(el.learn("Antigravity"), "学习 Antigravity");
  expectTrue(el.learn("antigram"), "学习 antigram");
  expectTrue(el.learn("Antigravity"), "再次学习 Antigravity");
  expectTrue(el.learn("anti"), "学习 anti");

  expectEqual(join(el.candidates("anti")), "anti,Antigravity,antigram",
              "整词优先、其次次数与最近使用");
  expectEqual(join(el.candidates("ANTIG")), "Antigravity,antigram",
              "前缀查询忽略大小写并保留原大小写");
  expectTrue(el.contains("Antigravity"), "contains 精确词面命中");
  expectTrue(!el.contains("antigravity"), "contains 区分大小写");

  // 大小写去重：同次数时最近使用胜出，次数多时次数胜出
  el.learn("Hello");
  expectEqual(join(el.candidates("hel")), "Hello", "首次学习 Hello");
  el.learn("hello");
  expectEqual(join(el.candidates("hel")), "hello", "同次数时最近学的小写胜出");
  el.learn("Hello");
  el.learn("Hello");
  expectEqual(join(el.candidates("hel")), "Hello", "次数多的 Hello 胜出");

  // 重载磁盘文件保持内容与顺序
  el.reset();
  el.load(path);
  expectEqual(join(el.candidates("anti")), "anti,Antigravity,antigram",
              "落盘后重新加载一致");
  expectEqual(join(el.candidates("hel")), "Hello", "落盘后大小写频次一致");

  // 删除后立刻消失并同步磁盘
  expectTrue(el.remove("Antigravity"), "删除 Antigravity");
  expectTrue(!el.contains("Antigravity"), "删除后不再包含");
  el.reset();
  el.load(path);
  expectEqual(join(el.candidates("antig")), "antigram", "删除同步到磁盘");

  el.reset();
  std::filesystem::remove_all(root);
}

void testDirectTracker() {
  zg::DirectEnglishTracker tracker;
  // 中文模式下先按 Shift+A，再打 ntigravity 按回车
  expectEqual(tracker.onKeySym('A'), "", "首字母 A 进缓冲");
  expectEqual(tracker.consumeWithRaw("ntigravity"), "Antigravity",
              "与 raw 拼出完整 Antigravity");

  // 英文直通模式遇空格结算
  for (char c : std::string("ZheGuang")) {
    expectEqual(tracker.onKeySym(static_cast<uint32_t>(c)), "", "累积字母");
  }
  expectEqual(tracker.onKeySym(' '), "ZheGuang", "空格结算 ZheGuang");

  // 带数字/下划线不误学
  for (char c : std::string("foo123")) {
    tracker.onKeySym(static_cast<uint32_t>(c));
  }
  expectEqual(tracker.onKeySym(' '), "", "含数字片段不学习");

  for (char c : std::string("var_name")) {
    tracker.onKeySym(static_cast<uint32_t>(c));
  }
  expectEqual(tracker.onKeySym(' '), "", "含下划线片段不学习");

  // 退格
  tracker.onKeySym('A');
  tracker.onKeySym('P');
  tracker.onKeySym('X');
  tracker.onBackspace();
  tracker.onKeySym('I');
  expectEqual(tracker.flush(), "API", "退格后结算 API");
}

void testPipelineMixedIntegration() {
  // 1. 非合法拼音长词：自学习词替换静态小写并置顶
  {
    zg::AssembleOptions opts;
    opts.mixed = true;
    opts.mixedPinyinValid = false;
    opts.correction = false;
    opts.learnedEnglish = {"Antigravity"};
    const zg::Candidates raw = makeCandidates({"安提", "antigravity", "看go"});
    const zg::Candidates out = zg::assemble(raw, "antigravity", opts, {});
    expectEqual(joinCandidates(out), "Antigravity,看go,安提",
                "自学习长词置顶并替换静态小写");
  }

  // 2. 合法拼音：自学习长词与含大写词排第二位且不抢中文首位；小写短词不出
  {
    zg::AssembleOptions opts;
    opts.mixed = true;
    opts.mixedPinyinValid = true;
    opts.correction = false;
    opts.learnedEnglish = {"ZheGuang"};
    const zg::Candidates raw = makeCandidates({"折光", "这光"});
    const zg::Candidates out = zg::assemble(raw, "zheguang", opts, {});
    expectEqual(joinCandidates(out), "折光,ZheGuang,这光",
                "合法拼音下自学习长词进第二位");
  }
  {
    zg::AssembleOptions opts;
    opts.mixed = true;
    opts.mixedPinyinValid = true;
    opts.correction = false;
    opts.learnedEnglish = {"API"};
    const zg::Candidates raw = makeCandidates({"阿批", "阿皮"});
    const zg::Candidates out = zg::assemble(raw, "api", opts, {});
    expectEqual(joinCandidates(out), "阿批,API,阿皮",
                "合法拼音下含大写短词进第二位");
  }
  {
    zg::AssembleOptions opts;
    opts.mixed = true;
    opts.mixedPinyinValid = true;
    opts.correction = false;
    opts.learnedEnglish = {"name"};
    const zg::Candidates raw = makeCandidates({"那么", "那末"});
    const zg::Candidates out = zg::assemble(raw, "name", opts, {});
    expectEqual(joinCandidates(out), "那么,那末",
                "合法拼音下小写短词不污染中文候选");
  }
}

void testEnglishWordModeCandidates() {
  auto &dict = zg::EnglishDict::instance();
  auto &learned = zg::EnglishLearned::instance();
  dict.reset();
  learned.reset();
  dict.loadFromText(
      "# sample\n"
      "and\t942\n"
      "apple\t564\n"
      "apply\t400\n"
      "app\t350\n"
      "application\t300\n"
      "github\t10\n");

  // 单字母 Shift+A：原字母 A 在第一位，其后按词频首字母大写补全
  expectEqual(joinCandidates(zg::englishWordCandidates("A", 4)),
              "A,And,Apple,Apply", "单字母 A 保留原字母首位并补全");

  // Shift+A + pple -> Apple 排第一，首字母大写
  expectEqual(joinCandidates(zg::englishWordCandidates("Apple", 5)),
              "Apple", "整词 Apple 精确命中");

  // Shift+A + pp -> 整词 App 优先，其后 Apple / Apply / Application
  expectEqual(joinCandidates(zg::englishWordCandidates("App", 4)),
              "App,Apple,Apply,Application", "App 前缀补全首字母大写");

  // 全大写 APPLE -> 候选全大写
  expectEqual(joinCandidates(zg::englishWordCandidates("APPLE", 3)),
              "APPLE", "全大写输入输出全大写");

  // 学过自定义大小写词后优先出现并保留大小写
  learned.learn("Antigravity", /*persist=*/false);
  learned.learn("GitHub", /*persist=*/false);
  expectEqual(joinCandidates(zg::englishWordCandidates("Anti", 5)),
              "Antigravity", "自学习词在英文单词模式下命中");
  expectEqual(joinCandidates(zg::englishWordCandidates("Git", 5)),
              "GitHub", "自学习词保留词内大小写 GitHub 并替换静态小写");

  // 词表与学习表都没有的新词回退原输入
  expectEqual(joinCandidates(zg::englishWordCandidates("ZheGuang", 5)),
              "ZheGuang", "词表外新词保留原大小写回退");

  dict.reset();
  learned.reset();
}

}  // namespace

int main() {
  testPureEnglishValidation();
  testLearnRankPersistRemove();
  testDirectTracker();
  testPipelineMixedIntegration();
  testEnglishWordModeCandidates();
  std::printf("%d 项检查，%d 项失败\n", checks, failures);
  return failures == 0 ? 0 : 1;
}
