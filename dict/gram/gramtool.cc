// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 枚举 librime-octagram 的 .gram（MappedFile + Darts-clone 0.32 双数组）。
// 用法：
//   gramtool info <file>                       打印元数据与各层节点数
//   gramtool dump <file> <maxbytes> [minvalue]  逐行输出 hexkey<TAB>value（key 是 encode() 之后的字节）
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <unordered_map>
#include <vector>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

struct Unit {
  uint32_t u;
  inline bool has_leaf() const { return ((u >> 8) & 1u) == 1u; }
  inline int32_t value() const { return (int32_t)(u & 0x7FFFFFFFu); }
  inline uint32_t label() const { return u & (0x80000000u | 0xFFu); }
  inline uint32_t offset() const { return (u >> 10) << ((u & (1u << 9)) >> 6); }
};

static const Unit* g_units = nullptr;
static size_t g_size = 0;

// 每层：节点序号、父节点在本层数组里的下标（-1 = 根）、标签字节
struct Level {
  std::vector<uint32_t> idx;
  std::vector<int32_t> parent;
  std::vector<uint8_t> label;
};

// base -> 该层的父节点下标。DFA 里兄弟节点可能共用同一个 base，一个键要挂多个父节点。
using BaseMap = std::unordered_map<uint32_t, std::vector<int32_t>>;

static void* map_file(const char* path, size_t* out_size) {
  int fd = open(path, O_RDONLY);
  if (fd < 0) { perror("open"); exit(1); }
  struct stat st;
  if (fstat(fd, &st) != 0) { perror("fstat"); exit(1); }
  void* p = mmap(nullptr, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
  if (p == MAP_FAILED) { perror("mmap"); exit(1); }
  close(fd);
  *out_size = (size_t)st.st_size;
  return p;
}

int gramtool_main(int argc, char** argv) {
  if (argc < 3) {
    fprintf(stderr, "用法: gramtool info <file> | gramtool dump <file> <maxbytes> [minvalue]\n");
    return 2;
  }
  std::string mode = argv[1];
  size_t file_size = 0;
  char* base = (char*)map_file(argv[2], &file_size);
  const char* format = base;
  uint32_t db_checksum = *(uint32_t*)(base + 32);
  uint32_t array_size = *(uint32_t*)(base + 36);
  int32_t array_off = *(int32_t*)(base + 40);
  char* array_base = base + 40 + array_off;
  g_units = (const Unit*)array_base;
  g_size = array_size;

  if (mode == "info") {
    fprintf(stderr, "file=%s size=%zu format=%s checksum=%u units=%u (%.1f MB)\n",
            argv[2], file_size, format, db_checksum, array_size,
            array_size * 4.0 / 1048576.0);
    // 统计标签分布
    size_t used = 0, leaves = 0;
    size_t hist[256] = {0};
    for (size_t i = 0; i < g_size; ++i) {
      Unit u = g_units[i];
      if (u.u == 0) continue;
      used++;
      if (u.has_leaf()) leaves++;
      uint32_t l = u.label();
      if (l <= 255) hist[l]++;
    }
    printf("used_units=%zu has_leaf=%zu\n", used, leaves);
    size_t nz = 0;
    for (int i = 1; i < 256; ++i) {
      if (hist[i]) { nz++; if (nz <= 24) printf("label %3d(0x%02x): %zu\n", i, i, hist[i]); }
    }
    printf("distinct_labels=%zu\n", nz);
    return 0;
  }

  if (mode != "dump") { fprintf(stderr, "未知模式\n"); return 2; }
  int max_bytes = argc > 3 ? atoi(argv[3]) : 16;
  int min_value = argc > 4 ? atoi(argv[4]) : -1 << 30;
  FILE* out = stdout;
  static char buf[1 << 22];
  setvbuf(out, buf, _IOFBF, sizeof(buf));

  std::vector<Level> levels;
  levels.resize(max_bytes + 1);
  for (auto& lv : levels) {
    lv.idx.clear(); lv.parent.clear(); lv.label.clear();
  }
  // 根
  levels[0].idx.push_back(0);
  levels[0].parent.push_back(-1);
  levels[0].label.push_back(0);
  size_t emitted = 0;
  size_t total_nodes = 1;

  for (int depth = 0; depth < max_bytes; ++depth) {
    Level& cur = levels[depth];
    Level& nxt = levels[depth + 1];
    nxt.idx.clear(); nxt.parent.clear(); nxt.label.clear();
    // 1) 本层每个节点的 base
    BaseMap bm;
    bm.reserve(cur.idx.size());
    for (size_t k = 0; k < cur.idx.size(); ++k) {
      Unit u = g_units[cur.idx[k]];
      bm[cur.idx[k] ^ u.offset()].push_back((int32_t)k);
      // 2) 该节点是叶子就输出
      if (u.has_leaf()) {
        int32_t v = g_units[cur.idx[k] ^ u.offset()].value();
        if (v >= min_value) {
          // 逐级回溯重建键（父指针指向上层数组内的下标）
          char key[64];
          int n = 0;
          int32_t pos = (int32_t)k;
          for (int d = depth; d > 0; --d) {
            key[n++] = (char)levels[d].label[pos];
            pos = levels[d].parent[pos];
          }
          for (int i = n - 1; i >= 0; --i) fprintf(out, "%02x", (unsigned char)key[i]);
          fprintf(out, "\t%d\n", v);
          emitted++;
        }
      }
    }
    // 3) 扫全表找下一层的子节点
    if (depth + 1 <= max_bytes - 1) {
      for (size_t i = 0; i < g_size; ++i) {
        Unit u = g_units[i];
        uint32_t l = u.label();
        if (l == 0 || l > 255) continue;
        auto found = bm.find((uint32_t)i ^ l);
        if (found == bm.end()) continue;
        for (int32_t par : found->second) {
          nxt.idx.push_back((uint32_t)i);
          nxt.parent.push_back(par);
          nxt.label.push_back((uint8_t)l);
        }
      }
    }
    fprintf(stderr, "depth %d: nodes=%zu emitted_total=%zu next=%zu\n", depth, cur.idx.size(), emitted, nxt.idx.size());
    total_nodes += nxt.idx.size();
    if (nxt.idx.empty()) break;
  }
  fprintf(stderr, "done: nodes=%zu keys=%zu\n", total_nodes, emitted);
  fflush(out);
  return 0;
}
