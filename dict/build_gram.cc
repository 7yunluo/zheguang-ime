// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 把 `窗口<TAB>值` 的文本建成 librime-octagram 的 gram 数据库。
//
// 与 librime-octagram 自带的 tools/build_grammar.cc 等价，区别是输出路径由参数给出，
// 不需要先定义 kGramDbType 常量，所以只依赖 gram_db / gram_encoding 两个编译单元。
//
// 用法：build_gram <输出.gram>    （stdin 每行 `窗口<TAB>值`，值为正数）

#include <algorithm>
#include <iostream>
#include <string>
#include <utility>
#include <vector>

#include "gram_db.h"
#include "gram_encoding.h"

using namespace rime;

int main(int argc, char* argv[]) {
  if (argc < 2) {
    std::cerr << "用法: build_gram <输出.gram>（stdin: 窗口<TAB>值）\n";
    return 2;
  }
  std::vector<std::pair<std::string, double>> data;
  std::string key;
  double value = 0;
  while (std::cin >> key >> value) {
    if (key.empty() || value <= 0) {
      continue;
    }
    data.emplace_back(grammar::encode(key), value);
  }
  if (data.empty()) {
    std::cerr << "没有数据\n";
    return 2;
  }
  std::sort(data.begin(), data.end());
  GramDb db(path{argv[1]});
  if (!db.Build(data) || !db.Save()) {
    std::cerr << "建库失败\n";
    return 1;
  }
  return 0;
}
