// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 用已编码的键重建 .gram：stdin 每行 hexkey<TAB>value，值直接写回（不再取 log）。
// 用法：mkg <输出.gram>（stdin: hexkey<TAB>value）
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <string>
#include <utility>
#include <vector>

#include "darts.h"

namespace {

constexpr char kFormat[] = "Rime::Grammar/1.0";

// .gram 的文件头：格式名、校验和、双数组单元数、数组相对偏移
struct Metadata {
  char format[32];
  uint32_t db_checksum;
  uint32_t double_array_size;
  int32_t double_array_offset;
};

std::string unhex(const std::string& hex) {
  std::string out;
  out.reserve(hex.size() / 2);
  for (size_t i = 0; i + 1 < hex.size(); i += 2) {
    unsigned int byte = 0;
    std::sscanf(hex.c_str() + i, "%2x", &byte);
    out.push_back(static_cast<char>(byte));
  }
  return out;
}

bool byte_less(const std::string& a, const std::string& b) {
  return std::lexicographical_compare(
      reinterpret_cast<const unsigned char*>(a.data()),
      reinterpret_cast<const unsigned char*>(a.data()) + a.size(),
      reinterpret_cast<const unsigned char*>(b.data()),
      reinterpret_cast<const unsigned char*>(b.data()) + b.size());
}

}  // namespace

int mkggram_main(int argc, char* argv[]) {
  if (argc < 2) {
    std::fprintf(stderr, "用法: mkg <输出.gram>（stdin: hexkey<TAB>value）\n");
    return 2;
  }
  std::vector<std::pair<std::string, int>> data;
  data.reserve(22000000);
  std::string line;
  while (std::getline(std::cin, line)) {
    size_t tab = line.find('\t');
    if (tab == std::string::npos) continue;
    int value = std::atoi(line.c_str() + tab + 1);
    if (value < 0) continue;
    data.emplace_back(unhex(line.substr(0, tab)), value);
  }
  if (data.empty()) {
    std::fprintf(stderr, "没有数据\n");
    return 2;
  }
  std::sort(data.begin(), data.end(),
            [](const auto& a, const auto& b) { return byte_less(a.first, b.first); });
  data.erase(std::unique(data.begin(), data.end(),
                         [](const auto& a, const auto& b) { return a.first == b.first; }),
             data.end());
  std::vector<const char*> keys;
  std::vector<int> values;
  keys.reserve(data.size());
  values.reserve(data.size());
  for (auto& kv : data) {
    keys.push_back(kv.first.c_str());
    values.push_back(kv.second);
  }
  Darts::DoubleArray trie;
  if (trie.build(static_cast<int>(data.size()), keys.data(), nullptr, values.data()) != 0) {
    std::fprintf(stderr, "建库失败\n");
    return 1;
  }
  Metadata meta{};
  std::memcpy(meta.format, kFormat, sizeof(kFormat));
  meta.db_checksum = 0;
  meta.double_array_size = static_cast<uint32_t>(trie.size());
  meta.double_array_offset = 4;
  FILE* file = std::fopen(argv[1], "wb");
  if (!file) {
    std::perror("fopen");
    return 1;
  }
  std::fwrite(&meta, sizeof(meta), 1, file);
  std::fwrite(trie.array(), trie.total_size(), 1, file);
  std::fclose(file);
  std::fprintf(stderr, "写出 %s：%zu 键 / %zu 单元 / %lld 字节\n", argv[1], data.size(),
               trie.size(), static_cast<long long>(sizeof(meta) + trie.total_size()));
  return 0;
}
