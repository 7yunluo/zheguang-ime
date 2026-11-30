// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 多工具入口：按程序名或第一个参数分派到 gramtool / prune / mkggram。
#include <cstdio>
#include <cstring>

int gramtool_main(int argc, char** argv);
int prune_main(int argc, char** argv);
int mkggram_main(int argc, char* argv[]);

namespace {

const char* base_name(const char* path) {
  const char* slash = std::strrchr(path, '/');
  return slash ? slash + 1 : path;
}

void usage() {
  std::fprintf(stderr,
               "用法:\n"
               "  gram info <file>\n"
               "  gram dump <file> <maxbytes> [minvalue]\n"
               "  gram prune [--max-bytes N] [--min-value V] ... < keys.tsv\n"
               "  gram mkg <out.gram> < keys.tsv\n");
}

}  // namespace

int main(int argc, char** argv) {
  const char* name = base_name(argv[0]);
  if (std::strcmp(name, "gramtool") == 0) return gramtool_main(argc, argv);
  if (std::strcmp(name, "prune") == 0) return prune_main(argc, argv);
  if (std::strcmp(name, "mkggram") == 0) return mkggram_main(argc, argv);
  if (argc < 2) {
    usage();
    return 2;
  }
  if (std::strcmp(argv[1], "info") == 0 || std::strcmp(argv[1], "dump") == 0)
    return gramtool_main(argc, argv);
  if (std::strcmp(argv[1], "prune") == 0) return prune_main(argc, argv);
  if (std::strcmp(argv[1], "mkg") == 0 || std::strcmp(argv[1], "mkggram") == 0)
    return mkggram_main(argc - 1, argv + 1);
  usage();
  return 2;
}
