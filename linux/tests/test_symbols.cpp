// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// symbols 的自测：名字表加载、编码与候选两条匹配、装配时符号摆在第二位。
#include <initializer_list>
#include <iostream>
#include <string>
#include <vector>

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
  for (const char *text : texts) {
    zg::Candidate candidate;
    candidate.text = text;
    result.push_back(candidate);
  }
  return result;
}

void testMatch() {
  const auto &names = zg::SymbolNames::instance();
  CHECK(names.forInput("sigma") == "σ");
  CHECK(names.forInput("left") == "←");
  CHECK(names.forInput("degree") == "°");
  // 只是名字的一部分不给
  CHECK(names.forInput("sig").empty());
  CHECK(names.forInput("").empty());
  // 汉字名按候选词面取，只看最前面几条
  CHECK(names.forCandidates(words({"做", "左", "作"})) == "←");
  CHECK(names.forCandidates(words({"左箭头"})) == "←");
  CHECK(names.forCandidates(words({"我", "我", "我", "我", "我", "我", "左箭头"}))
            .empty());
  CHECK(names.match("zuo", words({"做", "左"})) == "←");
}

void testAssemble() {
  zg::AssembleOptions options;
  const auto probe = [](const std::string &) { return zg::Candidates(); };
  const auto result = zg::assemble(words({"做", "左", "作"}), "zuo", options, probe);
  CHECK(result.size() == 4);
  CHECK(result[0].text == "做");
  CHECK(result[1].text == "←");
  // 注入的候选不指回 rime 的序号，选它走直接上屏
  CHECK(result[1].index < 0);

  // 引擎一条候选都没有时符号排在第一位
  const auto only = zg::assemble(zg::Candidates{}, "sigma", options, probe);
  CHECK(only.size() == 1 && only[0].text == "σ");

  // 已经在候选里就不重复
  const auto same = zg::assemble(words({"做", "←"}), "zuo", options, probe);
  CHECK(same.size() == 2);

  // 编码只打了一半（s、zhuo 的中间态）时不出符号
  const auto half = zg::assemble(words({"是", "说", "上"}), "s", options, probe);
  CHECK(half.size() == 3);
}

}  // namespace

int main() {
  if (!zg::SymbolNames::instance().load(ZG_SYMBOL_NAMES)) {
    std::cout << "FAIL 名字表没读进来: " << ZG_SYMBOL_NAMES << "\n";
    return 1;
  }
  testMatch();
  testAssemble();
  if (gFailures == 0) {
    std::cout << "OK: " << gChecks << " checks passed\n";
    return 0;
  }
  std::cout << "FAILED: " << gFailures << " of " << gChecks << " checks\n";
  return 1;
}
