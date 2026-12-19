// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// word_pairs 静默推测自测：词对学习、行满淘汰不锁死、落盘读回、标点断句、assemble 组字静默提权。
#include <filesystem>
#include <iostream>
#include <string>
#include <vector>

#include "paths.h"
#include "pipeline.h"
#include "text.h"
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

  CHECK(!pairs.onCommittedText("其实我想明天出去玩"));
  CHECK(pairs.activeRecentContext() == "部门其实我想明天出去玩");
  CHECK(pairs.activeLastWord().empty() && pairs.observations("部门") == 0);
  CHECK(pairs.onCommittedText("可以吗"));
  CHECK(pairs.observations("出去玩") == 1);
  CHECK(!pairs.onCommittedText("如果明天不下雨我们就一起出去玩吧"));
  CHECK(pairs.activeRecentContext() ==
        "部门其实我想明天出去玩可以吗如果明天不下雨我们就一起出去玩吧");
  CHECK(!pairs.onCommittedText("今天天气非常好我们去了海边的咖啡店一边看着远处的海浪一边讨论新版本的设计方案"));
  CHECK(zg::utf8Length(pairs.activeRecentContext()) == zg::WordPairs::kMaxRecentChars);
  CHECK(!pairs.onCommittedText("。") && pairs.activeRecentContext().empty());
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

}  // namespace

int main() {
  testCommitContextAndBreak();
  testRowFullEvictionNeverLocksOut();
  testPersistenceRoundTrip();

  if (gFailures == 0) {
    std::cout << "OK: " << gChecks << " checks passed\n";
    return 0;
  }
  std::cout << "FAILED: " << gFailures << " of " << gChecks << " checks\n";
  return 1;
}
