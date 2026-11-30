// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// literals 的自测：原文的位置、气泡显示与按音节上屏。断言式 main，全通过退出码 0。
#include <iostream>
#include <string>
#include <vector>

#include "literals.h"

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

zg::Literal at(int keys, const std::string &text) {
  zg::Literal literal;
  literal.keys = keys;
  literal.text = text;
  return literal;
}

void testKeyCount() {
  CHECK(zg::keyCount("nihc") == 4);
  CHECK(zg::keyCount("ni'hc") == 4);
  CHECK(zg::keyCount("") == 0);
}

void testInsertLiterals() {
  // 继续打字时新字母出现在大写右边
  CHECK(zg::insertLiterals("nihc", {at(2, "A")}) == "niAhc");
  CHECK(zg::insertLiterals("nihc", {at(4, "A")}) == "nihcA");
  CHECK(zg::insertLiterals("nihc", {at(0, "A")}) == "Anihc");
  CHECK(zg::insertLiterals("ni'hc", {at(2, "A")}) == "ni'Ahc");
  // 多段按顺序
  CHECK(zg::insertLiterals("nihc", {at(1, "A"), at(3, "B")}) == "nAihBc");
  // 没有原文时原样返回
  CHECK(zg::insertLiterals("nihc", {}) == "nihc");
  // 带已选汉字时位置判不出来，整段接在最后
  CHECK(zg::insertLiterals("你hc", {at(2, "A")}) == "你hcA");
}

void testSplitByLiterals() {
  // 双拼两键一个音节
  CHECK(zg::splitByLiterals("你好", "nihc", {at(2, "A")}, true) == "你A好");
  CHECK(zg::splitByLiterals("你好", "nihc", {at(4, "A")}, true) == "你好A");
  CHECK(zg::splitByLiterals("你好", "nihc", {at(1, "A")}, true) == "A你好");
  // 全拼按音节长度切
  CHECK(zg::splitByLiterals("你好", "nihao", {at(2, "A")}, false) == "你A好");
  CHECK(zg::splitByLiterals("你好", "nihao", {at(3, "A")}, false) == "你A好");
  // 字数与音节数对不上时整段接在最后
  CHECK(zg::splitByLiterals("你好吗", "nihc", {at(2, "A")}, true) == "你好吗A");
  // 双拼末尾正在打半个音节：完整的那个音节照样算边界
  CHECK(zg::splitByLiterals("测", "ceu", {at(2, "A")}, true) == "测A");
  CHECK(zg::splitByLiterals("测试", "ceu", {at(2, "A")}, true) == "测试A");
  // 没有原文时原样返回
  CHECK(zg::splitByLiterals("你好", "nihc", {}, true) == "你好");
}

void testDeletesLiteral() {
  const std::vector<zg::Literal> tail = {at(2, "A")};
  // 原文就在编码末尾：退格先删它
  CHECK(zg::deletesLiteral("ni", tail));
  // 原文后面还有没打完的键：先删编码，从最右边往左
  CHECK(!zg::deletesLiteral("nih", tail));
  CHECK(!zg::deletesLiteral("nihc", tail));
  // 没有原文时永远删编码
  CHECK(!zg::deletesLiteral("ni", {}));
  // 原文打在开头时也在它右边有键，删的是编码
  CHECK(!zg::deletesLiteral("ni", {at(0, "A")}));
}

}  // namespace

int main() {
  testKeyCount();
  testInsertLiterals();
  testSplitByLiterals();
  testDeletesLiteral();

  if (gFailures == 0) {
    std::cout << "OK: " << gChecks << " checks passed\n";
    return 0;
  }
  std::cout << "FAILED: " << gFailures << " of " << gChecks << " checks\n";
  return 1;
}
