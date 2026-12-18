// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// word_pairs 静默推测自测：词对学习、行满淘汰不锁死、落盘读回、标点断句、assemble 组字静默提权。
#include <filesystem>
#include <iostream>
#include <string>
#include <vector>

#include "paths.h"
#include "pipeline.h"
#include "word_pairs.h"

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

void testCommitContextAndBreak() {
  zg::WordPairs &pairs = zg::WordPairs::instance();
  pairs.reset();

  // 首词仅推进上文，不自环计数
  CHECK(!pairs.onCommittedText("中国政府"));
  CHECK(pairs.activeLastWord() == "中国政府");
  // 第二词同时记整词「中国政府 -> 采购」与后缀「政府 -> 采购」
  CHECK(pairs.onCommittedText("采购"));
  CHECK(pairs.observations("中国政府") == 1);
  CHECK(pairs.observations("政府") == 1);

  // 标点或英文断句清空活跃上文，后续词不再串到上一句末尾
  CHECK(!pairs.onCommittedText("，"));
  CHECK(pairs.activeRecentContext().empty());
  CHECK(pairs.activeLastWord().empty());
  CHECK(!pairs.onCommittedText("部门"));
  CHECK(pairs.observations("采购") == 0);
}

void testRowFullEvictionNeverLocksOut() {
  zg::WordPairs &pairs = zg::WordPairs::instance();
  pairs.reset();

  for (int i = 0; i < 5; ++i) {
    pairs.record("我们", "一起");
  }
  for (size_t i = 1; i < zg::WordPairs::kMaxNext; ++i) {
    pairs.record("我们", "路人" + std::to_string(i));
  }
  // 行已满 kMaxNext，新习惯「出发」仍可淘汰低频项写入，且高频项「一起」保持第一
  for (int i = 0; i < 3; ++i) {
    pairs.record("我们", "出发");
  }
  const auto top = pairs.candidatesWithCounts("我们", 4);
  CHECK(top.size() >= 2);
  CHECK(top[0].first == "一起");
  CHECK(top[1].first == "出发");
}

void testPersistenceRoundTrip() {
  const std::filesystem::path dir =
      std::filesystem::temp_directory_path() / "zg_test_word_pairs";
  std::filesystem::remove_all(dir);
  std::filesystem::create_directories(dir);
  const std::string file = zg::pathToUtf8(dir / "word_pairs_zh.tsv");

  zg::WordPairs &pairs = zg::WordPairs::instance();
  pairs.reset();
  pairs.load(file);
  pairs.record("人工", "智能");
  pairs.record("人工", "智能");
  pairs.record("人工", "审核");
  CHECK(pairs.hasPendingFlush());
  CHECK(pairs.flush(/*force=*/true));
  CHECK(!pairs.hasPendingFlush());

  pairs.reset();
  pairs.load(file);
  const auto loaded = pairs.candidatesWithCounts("人工", 4);
  CHECK(loaded.size() == 2);
  CHECK(loaded[0].first == "智能" && loaded[0].second == 2);
  CHECK(loaded[1].first == "审核" && loaded[1].second == 1);

  std::filesystem::remove_all(dir);
}

void testSilentAssemblePromotion() {
  zg::WordPairs &pairs = zg::WordPairs::instance();
  pairs.reset();
  for (int i = 0; i < 3; ++i) {
    pairs.record("人工智能", "发展");
    pairs.record("前往", "市");
  }

  // 1. 同读音单字静默调序（shi: 是 / 事 / 市 -> 市 提至首位）
  zg::Candidates homophones = {
      {"是", "shi", 0, false},
      {"事", "shi", 1, false},
      {"市", "shi", 2, false},
  };
  zg::AssembleOptions shiOpts;
  shiOpts.correction = false;
  shiOpts.mixed = false;
  shiOpts.contextReorder = true;
  shiOpts.precedingContext = "前往";
  shiOpts.precedingWord = "前往";
  const zg::Candidates shiOut = zg::assemble(
      homophones, "shi", shiOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(shiOut.size() == 3);
  CHECK(shiOut[0].text == "市" && shiOut[0].index == 2);

  // 2. 多音节简拼跨读音静默提权（fz: 负责 / 发自 / 发展 -> 发展 前移，且绝不越过置顶用户词「法制」）
  zg::Candidates fzRaw = {
      {"负责", "fu ze", 0, false},
      {"发自", "fa zi", 1, false},
      {"发展", "fa zhan", 2, false},
      {"发", "fa", 3, false},
  };
  zg::AssembleOptions fzOpts;
  fzOpts.correction = false;
  fzOpts.mixed = false;
  fzOpts.contextReorder = true;
  fzOpts.priorityWords = {"法制"};
  fzOpts.precedingContext = "人工智能";
  fzOpts.precedingWord = "人工智能";
  const zg::Candidates fzOut = zg::assemble(
      fzRaw, "fz", fzOpts,
      [](const std::string &) { return zg::Candidates{}; });
  CHECK(fzOut.size() >= 4);
  CHECK(fzOut[0].text == "法制");
  CHECK(fzOut[1].text == "发展" && fzOut[1].index == 2);
  CHECK(fzOut[2].text == "负责");
}

}  // namespace

int main() {
  testCommitContextAndBreak();
  testRowFullEvictionNeverLocksOut();
  testPersistenceRoundTrip();
  testSilentAssemblePromotion();

  if (gFailures == 0) {
    std::cout << "OK: " << gChecks << " checks passed\n";
    return 0;
  }
  std::cout << "FAILED: " << gFailures << " of " << gChecks << " checks\n";
  return 1;
}
