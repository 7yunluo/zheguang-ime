// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 按策略裁剪 gramtool 导出的键表（hexkey<TAB>value）；输出仍然是 hexkey<TAB>value，按编码字节排好序。
// 用法：prune [--max-bytes N] [--min-value V] [--ctx-bytes N --top-n K] [--keep-dollar 0|1]
//              [--only-dollar 0|1] [--drop-ascii 0|1] [--min-value-ctx L:V ...]
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <sys/types.h>
#include <unordered_map>
#include <vector>

static int arg_int(int argc, char** argv, const char* name, int def, bool* found = nullptr) {
  for (int i = 1; i + 1 < argc; ++i) {
    if (strcmp(argv[i], name) == 0) {
      if (found) *found = true;
      return atoi(argv[i + 1]);
    }
  }
  return def;
}

int prune_main(int argc, char** argv) {
  int max_bytes = arg_int(argc, argv, "--max-bytes", 64);
  int min_value = arg_int(argc, argv, "--min-value", -2000000000);
  int ctx_bytes = arg_int(argc, argv, "--ctx-bytes", 0);
  int top_n = arg_int(argc, argv, "--top-n", 0);
  int keep_dollar = arg_int(argc, argv, "--keep-dollar", 1);
  int only_dollar = arg_int(argc, argv, "--only-dollar", 0);
  int drop_ascii = arg_int(argc, argv, "--drop-ascii", 0);
  // 整组保留：某个上下文里最高的值 ≥ 阈值时，这一组的全部后继都留下（避免上下文被裁成半覆盖）
  int group_min_max = arg_int(argc, argv, "--group-min-max", -2000000000);
  int group_top = arg_int(argc, argv, "--group-top", 0);
  // 随机抽样（按键的哈希取前 N 条），用来区分「留哪些键」和「留多少键」
  int sample = arg_int(argc, argv, "--sample", 0);
  int sample_seed = arg_int(argc, argv, "--seed", 12345);

  std::vector<std::pair<std::string, int>> rows;
  rows.reserve(22000000);
  char* line = nullptr;
  size_t cap = 0;
  ssize_t len;
  while ((len = getline(&line, &cap, stdin)) > 0) {
    char* tab = (char*)memchr(line, '\t', len);
    if (!tab) continue;
    *tab = 0;
    int value = atoi(tab + 1);
    std::string key(line);
    if ((int)(key.size() / 2) > max_bytes) continue;
    if (value < min_value) continue;
    bool dollar = key.size() >= 2 && key.compare(key.size() - 2, 2, "24") == 0;
    if (!keep_dollar && dollar) continue;
    if (only_dollar && !dollar) continue;
    if (drop_ascii) {
      // 键里出现 0x01-0x7f 的单字节（数字 / 标点 / $）就丢掉（$ 单独由 keep-dollar 管）
      bool ascii = false;
      for (size_t i = 0; i < key.size(); i += 2) {
        unsigned int b = 0;
        sscanf(key.c_str() + i, "%2x", &b);
        if (b > 0 && b < 0x80 && b != 0x24) { ascii = true; break; }
      }
      if (ascii) continue;
    }
    rows.emplace_back(std::move(key), value);
  }
  free(line);
  std::sort(rows.begin(), rows.end(), [](const auto& a, const auto& b) { return a.first < b.first; });
  rows.erase(std::unique(rows.begin(), rows.end(),
                         [](const auto& a, const auto& b) { return a.first == b.first; }),
             rows.end());

  std::vector<char> keep(rows.size(), 0);
  if (sample > 0) {
    // 用 64 位哈希排序，取哈希最小的一批（近似均匀抽样，且与键的顺序无关）
    std::vector<size_t> order(rows.size());
    for (size_t k = 0; k < order.size(); ++k) order[k] = k;
    auto hash_of = [&](size_t k) {
      uint64_t h = 1469598103934665603ull ^ (uint64_t)sample_seed;
      for (char ch : rows[k].first) { h ^= (unsigned char)ch; h *= 1099511628211ull; }
      return h;
    };
    std::vector<uint64_t> hashes(rows.size());
    for (size_t k = 0; k < rows.size(); ++k) hashes[k] = hash_of(k);
    std::vector<size_t> idx(rows.size());
    for (size_t k = 0; k < idx.size(); ++k) idx[k] = k;
    size_t take = (size_t)(std::min)((size_t)sample, rows.size());
    std::partial_sort(idx.begin(), idx.begin() + take, idx.end(),
                      [&](size_t a, size_t b) { return hashes[a] < hashes[b]; });
    for (size_t k = 0; k < take; ++k) keep[idx[k]] = 1;
  } else if (ctx_bytes > 0 && group_top > 0) {
    // 按「组内最高值」给上下文排序，只保留前 group_top 组，组内全部留下
    struct Group { size_t begin, end; int best; };
    std::vector<Group> groups;
    size_t i = 0;
    while (i < rows.size()) {
      const std::string prefix = rows[i].first.substr(0, 2 * ctx_bytes);
      size_t j = i;
      int best = -2000000000;
      while (j < rows.size() && rows[j].first.size() >= prefix.size() &&
             rows[j].first.compare(0, prefix.size(), prefix) == 0) {
        if (rows[j].second > best) best = rows[j].second;
        ++j;
      }
      groups.push_back({i, j, best});
      i = j;
    }
    std::vector<size_t> order(groups.size());
    for (size_t k = 0; k < order.size(); ++k) order[k] = k;
    size_t take = (size_t)(std::min)((size_t)group_top, groups.size());
    std::partial_sort(order.begin(), order.begin() + take, order.end(),
                      [&](size_t a, size_t b) { return groups[a].best > groups[b].best; });
    for (size_t k = 0; k < take; ++k) {
      const Group& g = groups[order[k]];
      for (size_t m = g.begin; m < g.end; ++m) keep[m] = 1;
    }
  } else if (ctx_bytes > 0 && group_min_max > -2000000000) {
    size_t i = 0;
    while (i < rows.size()) {
      const std::string prefix = rows[i].first.substr(0, 2 * ctx_bytes);
      size_t j = i;
      int best = -2000000000;
      while (j < rows.size() && rows[j].first.size() >= prefix.size() &&
             rows[j].first.compare(0, prefix.size(), prefix) == 0) {
        if (rows[j].second > best) best = rows[j].second;
        ++j;
      }
      if (best >= group_min_max) {
        for (size_t k = i; k < j; ++k) keep[k] = 1;
      }
      i = j;
    }
  } else if (ctx_bytes > 0 && top_n > 0) {
    size_t i = 0;
    std::vector<size_t> group;
    while (i < rows.size()) {
      size_t j = i;
      const std::string prefix = rows[i].first.substr(0, 2 * ctx_bytes);
      while (j < rows.size() && rows[j].first.size() >= prefix.size() &&
             rows[j].first.compare(0, prefix.size(), prefix) == 0) {
        ++j;
      }
      (void)group;
      // 组内按值从大到小，留下前 top_n 个
      std::vector<size_t> inside;
      for (size_t k = i; k < j; ++k) inside.push_back(k);
      if ((int)inside.size() > top_n) {
        std::nth_element(inside.begin(), inside.begin() + top_n, inside.end(),
                         [&](size_t a, size_t b) { return rows[a].second > rows[b].second; });
        inside.resize(top_n);
      }
      for (size_t k : inside) keep[k] = 1;
      i = j;
    }
  } else {
    std::fill(keep.begin(), keep.end(), 1);
  }

  size_t n = 0, bytes = 0;
  for (size_t i = 0; i < rows.size(); ++i) {
    if (!keep[i]) continue;
    fwrite(rows[i].first.data(), 1, rows[i].first.size(), stdout);
    printf("\t%d\n", rows[i].second);
    ++n;
    bytes += rows[i].first.size() / 2;
  }
  fprintf(stderr, "prune: in=%zu out=%zu key_bytes=%zu\n", rows.size(), n, bytes);
  return 0;
}
