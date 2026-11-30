// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// dataFile：用户数据目录缺哪张表，就单独回落系统目录那张，不能整套按用户目录读。
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <string>

#include "core/paths.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

}  // namespace

int main() {
  namespace fs = std::filesystem;
  const fs::path root = fs::temp_directory_path() / "zg_test_paths";
  fs::remove_all(root);
  fs::create_directories(root);
  // 旧安装：用户目录里只有几张老表，没有后来加的 symbol_names.tsv
  std::ofstream(root / "han_s2t.tsv.gz") << "x";

  check("用户目录里有的表用用户目录的",
        zg::dataFile(root.string(), "han_s2t.tsv.gz") ==
            (root / "han_s2t.tsv.gz").string());

  // 缺的那张：系统目录有就回落过去，没有就保持用户目录路径（加载失败由调用方报）
  const std::string missing = zg::dataFile(root.string(), "symbol_names.tsv");
  const fs::path systemPath = fs::path(zg::systemDataDir()) / "symbol_names.tsv";
  const std::string system = systemPath.string();
  check("缺的表回落系统目录或保持原路径",
        missing == system || missing == (root / "symbol_names.tsv").string());
  if (fs::exists(systemPath)) {
    check("系统目录有这张表时必须回落过去", missing == system);
  }

  // writeFile 原子覆盖写：重复写入目标文件内容一致且不残留临时文件
  const std::string target = (root / "settings.conf").string();
  check("首次原子写入成功", zg::writeFile(target, "schema=zheguang_flypy\n"));
  check("读回内容一致", zg::readFile(target) == "schema=zheguang_flypy\n");
  check("覆盖原子写入成功", zg::writeFile(target, "schema=zheguang_ziranma\n"));
  check("覆盖后读回一致", zg::readFile(target) == "schema=zheguang_ziranma\n");
  bool hasLeftoverTmp = false;
  for (const auto &entry : fs::directory_iterator(root)) {
    if (entry.path().filename().string().find(".tmp.") != std::string::npos) {
      hasLeftoverTmp = true;
    }
  }
  check("原子写入不残留临时文件", !hasLeftoverTmp);

  // sharedDir：空的用户 shared 目录不得遮蔽系统资源目录，放入 default.yaml 后才算有效
  {
    const fs::path fakeHome = root / "home";
    fs::create_directories(fakeHome / "shared");
#ifdef _WIN32
    _putenv_s("ZHEGUANG_HOME", fakeHome.string().c_str());
#else
    setenv("ZHEGUANG_HOME", fakeHome.c_str(), 1);
#endif
    check("空 shared 目录回落系统目录",
          zg::sharedDir() == zg::systemSharedDir());
    std::ofstream(fakeHome / "shared" / "default.yaml") << "config_version: \"1.0\"\n";
    check("含 default.yaml 的 shared 目录生效",
          zg::sharedDir() == (fakeHome / "shared").string());
#ifdef _WIN32
    _putenv_s("ZHEGUANG_HOME", "");
#else
    unsetenv("ZHEGUANG_HOME");
#endif
  }

  fs::remove_all(root);
  if (failures == 0) {
    std::puts("OK: dataFile 逐张回落检查通过");
  }
  return failures == 0 ? 0 : 1;
}
