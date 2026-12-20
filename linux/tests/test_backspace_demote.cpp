// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// backspace_demote 的自测：退格首位词临时后移 1 位、链式顺延、表情跟随与符号保第二位。
#include <initializer_list>
#include <iostream>
#include <string>
#include <vector>

#include "backspace_demote.h"
#include "pipeline.h"
#include "symbols.h"

namespace {

int gChecks = 0;
int gFailures = 0;

void check(bool ok, const char *expr, int line) {
  ++gChecks;
  if (ok) {
    return;
  }
  ++gFailures;
  std::cout << "FAIL line " << line << ": " << expr << "\n";
}

#define CHECK(expr) check((expr), #expr, __LINE__)

zg::Candidates words(std::initializer_list<const char *> texts) {
  zg::Candidates result;
  int idx = 0;
  for (const char *text : texts) {
    zg::Candidate candidate;
    candidate.text = text;
    candidate.index = idx++;
    result.push_back(candidate);
  }
  return result;
}

std::vector<std::string> textsOf(const zg::Candidates &items) {
  std::vector<std::string> out;
  out.reserve(items.size());
  for (const auto &item : items) {
    out.push_back(item.text);
  }
  return out;
}

void testBasicTemporaryDemote() {
  zg::BackspaceDemoteTracker tracker;
  const auto raw = words({"事实", "实施", "试试", "实时"});

  tracker.onTopCommit("事实");
  CHECK(tracker.onBackspaceChars(1));
  CHECK(tracker.activeDemoted() == std::vector<std::string>{"实"});
  CHECK(tracker.onBackspaceChars(1));
  CHECK(tracker.activeDemoted() == std::vector<std::string>{"事实"});

  tracker.onComposingInput();
  bool applied = false;
  const auto demoted = zg::demoteCandidates(raw, tracker.activeDemoted(), &applied);
  CHECK(applied);
  CHECK(textsOf(demoted) == (std::vector<std::string>{"实施", "事实", "试试", "实时"}));
  tracker.setApplied(applied);

  // 正常选定替换词后临时后移失效
  tracker.onTopCommit("实施");
  tracker.onComposingInput();
  CHECK(tracker.activeDemoted().empty());
  bool appliedAgain = false;
  const auto restored = zg::demoteCandidates(raw, tracker.activeDemoted(), &appliedAgain);
  CHECK(!appliedAgain);
  CHECK(textsOf(restored) == (std::vector<std::string>{"事实", "实施", "试试", "实时"}));
}

void testConsecutiveRetryChain() {
  zg::BackspaceDemoteTracker tracker;
  const auto raw = words({"事实", "实施", "试试", "实时"});

  tracker.onTopCommit("事实");
  tracker.onBackspaceChars(2);
  tracker.onComposingInput();
  bool applied1 = false;
  const auto first = zg::demoteCandidates(raw, tracker.activeDemoted(), &applied1);
  CHECK(applied1);
  CHECK(textsOf(first) == (std::vector<std::string>{"实施", "事实", "试试", "实时"}));
  tracker.setApplied(applied1);

  // 再次把新首位「实施」上屏并立刻退格：顺延到「试试」，不来回横跳
  tracker.onTopCommit("实施");
  tracker.onBackspaceChars(2);
  tracker.onComposingInput();
  bool applied2 = false;
  const auto second = zg::demoteCandidates(raw, tracker.activeDemoted(), &applied2);
  CHECK(applied2);
  CHECK(textsOf(second) == (std::vector<std::string>{"试试", "事实", "实施", "实时"}));
  tracker.setApplied(applied2);

  // 选定非首位词后彻底恢复
  tracker.onNonTopCommit();
  CHECK(tracker.activeDemoted().empty());
}

void testUnrelatedWordDoesNotChain() {
  zg::BackspaceDemoteTracker tracker;
  tracker.onTopCommit("事实");
  tracker.onBackspaceChars(2);
  tracker.onComposingInput();

  bool applied = false;
  const auto other = zg::demoteCandidates(words({"你好", "拟好"}), tracker.activeDemoted(), &applied);
  CHECK(!applied);
  CHECK(textsOf(other) == (std::vector<std::string>{"你好", "拟好"}));
  tracker.setApplied(applied);

  tracker.onTopCommit("你好");
  tracker.onBackspaceChars(2);
  CHECK(tracker.activeDemoted() == std::vector<std::string>{"你好"});
}

void testTrailingPunctAndWholeWord() {
  zg::BackspaceDemoteTracker tracker;
  tracker.onTopCommit("事实");
  tracker.appendTrailing("，");
  // 先删掉逗号还不算删到词本身
  CHECK(!tracker.onBackspaceChars(1));
  CHECK(tracker.activeDemoted().empty());
  CHECK(tracker.onBackspaceChars(1));
  CHECK(tracker.onBackspaceChars(1));
  CHECK(tracker.activeDemoted() == std::vector<std::string>{"事实"});

  // Ctrl+Backspace 整词删
  zg::BackspaceDemoteTracker whole;
  whole.onTopCommit("事实", "，");
  CHECK(whole.onBackspaceWholeWord());
  CHECK(whole.activeDemoted() == std::vector<std::string>{"事实"});

  // 删完整词后再多按退格不丢已触发的后移
  CHECK(!whole.onBackspaceChars(1));
  CHECK(whole.activeDemoted() == std::vector<std::string>{"事实"});
}

void testDeletedTextMatching() {
  zg::BackspaceDemoteTracker tracker;
  tracker.onTopCommit("事实", "，");
  CHECK(!tracker.onBackspaceDeleted("，"));
  CHECK(tracker.activeDemoted().empty());
  CHECK(tracker.onBackspaceDeleted("事实"));
  CHECK(tracker.activeDemoted() == std::vector<std::string>{"事实"});

  // 删到不匹配的别处文字会作废监听
  zg::BackspaceDemoteTracker mismatch;
  mismatch.onTopCommit("事实");
  CHECK(!mismatch.onBackspaceDeleted("我"));
  CHECK(!mismatch.onBackspaceDeleted("实"));
  CHECK(mismatch.activeDemoted().empty());
}

void testEmojiAndSymbolWithAssemble() {
  // 表情紧跟首位词：一起后移，不能顶到首位
  bool applied = false;
  const auto withEmoji =
      zg::demoteCandidates(words({"书", "📖", "数", "术"}), {"书"}, &applied);
  CHECK(applied);
  CHECK(textsOf(withEmoji) == (std::vector<std::string>{"数", "书", "📖", "术"}));

  // 表情紧跟第二位词：跟着第二位一起顶到首位
  const auto secondEmoji =
      zg::demoteCandidates(words({"不", "树", "🌳", "书"}), {"不"}, &applied);
  CHECK(applied);
  CHECK(textsOf(secondEmoji) == (std::vector<std::string>{"树", "🌳", "不", "书"}));

  // 通过完整 pipeline 装配：快速打符号仍固定在第二位，置顶用户词同样能被临时后移
  zg::AssembleOptions options;
  options.correction = false;
  options.priorityWords = {"做"};
  options.demoted = {"做"};
  bool pipeApplied = false;
  options.demotedApplied = &pipeApplied;
  const auto probe = [](const std::string &) { return zg::Candidates(); };
  const auto assembled = zg::assemble(words({"做", "左", "作"}), "zuo", options, probe);
  CHECK(pipeApplied);
  CHECK(assembled.size() == 4);
  CHECK(assembled[0].text == "左");
  CHECK(assembled[1].text == "←");
  CHECK(assembled[2].text == "做");
  CHECK(assembled[3].text == "作");
}

void testNeverPromoteShorterHanOverMultiCharWord() {
  // 只有一条两字词、后面紧跟单字前缀时，退格重打不能把单字顶到首位
  bool applied = false;
  const auto onlySingleAfter = zg::demoteCandidates(
      words({"笑答", "小", "笑", "😄", "消", "效"}), {"笑答"}, &applied);
  CHECK(!applied);
  CHECK(textsOf(onlySingleAfter) ==
        (std::vector<std::string>{"笑答", "小", "笑", "😄", "消", "效"}));

  // 有另一条同字数词时正常顺延，但同字数词都退完后不能继续顺延到单字
  const auto withPeer = zg::demoteCandidates(
      words({"笑答", "小大", "小", "笑"}), {"笑答"}, &applied);
  CHECK(applied);
  CHECK(textsOf(withPeer) == (std::vector<std::string>{"小大", "笑答", "小", "笑"}));

  const auto allMultiDemoted = zg::demoteCandidates(
      words({"笑答", "小大", "小", "笑"}), {"笑答", "小大"}, &applied);
  CHECK(!applied);
  CHECK(textsOf(allMultiDemoted) ==
        (std::vector<std::string>{"笑答", "小大", "小", "笑"}));

  // 跨过单字前缀区后，不把末尾的英文回退项拉到首位
  const auto trailingLatin = zg::demoteCandidates(
      words({"小的", "小", "笑", "xnda"}), {"小的"}, &applied);
  CHECK(!applied);
  CHECK(textsOf(trailingLatin) ==
        (std::vector<std::string>{"小的", "小", "笑", "xnda"}));

  // 紧邻首位的中英混输英文候选仍可替补首位
  const auto mixedEnglish = zg::demoteCandidates(
      words({"阿婆", "app", "阿", "啊"}), {"阿婆"}, &applied);
  CHECK(applied);
  CHECK(textsOf(mixedEnglish) ==
        (std::vector<std::string>{"app", "阿婆", "阿", "啊"}));

  // 单字首位不被后面的多字补全词替补
  const auto singleWithCompletion = zg::demoteCandidates(
      words({"小", "小学"}), {"小"}, &applied);
  CHECK(!applied);
  CHECK(textsOf(singleWithCompletion) == (std::vector<std::string>{"小", "小学"}));
}

}  // namespace

int main() {
  if (!zg::SymbolNames::instance().load(ZG_SYMBOL_NAMES)) {
    std::cout << "FAIL 名字表没读进来: " << ZG_SYMBOL_NAMES << "\n";
    return 1;
  }
  testBasicTemporaryDemote();
  testConsecutiveRetryChain();
  testUnrelatedWordDoesNotChain();
  testTrailingPunctAndWholeWord();
  testDeletedTextMatching();
  testEmojiAndSymbolWithAssemble();
  testNeverPromoteShorterHanOverMultiCharWord();
  if (gFailures == 0) {
    std::cout << "OK: " << gChecks << " checks passed\n";
    return 0;
  }
  std::cout << "FAILED: " << gFailures << "/" << gChecks << "\n";
  return 1;
}
