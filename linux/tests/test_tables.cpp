// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 繁简互转与生僻字表的自测：用真数据文件跑一遍。
#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shellapi.h>
#endif

#include <ctime>
#include <iostream>
#include <string>
#include <vector>

#include "core/text.h"
#include "han_variant.h"
#include "rare_chars.h"

namespace {

#ifdef _WIN32
std::string wideToUtf8(const wchar_t *wide) {
  if (wide == nullptr || *wide == L'\0') {
    return {};
  }
  const int needed = WideCharToMultiByte(CP_UTF8, 0, wide, -1, nullptr, 0,
                                         nullptr, nullptr);
  if (needed <= 1) {
    return {};
  }
  std::string out(static_cast<size_t>(needed - 1), '\0');
  WideCharToMultiByte(CP_UTF8, 0, wide, -1, out.data(), needed, nullptr,
                      nullptr);
  return out;
}
#endif

int failures = 0;

void check(const std::string &label, const std::string &expected,
           const std::string &actual) {
  if (expected == actual) {
    std::cout << "PASS  " << label << " → " << actual << "\n";
    return;
  }
  ++failures;
  std::cout << "FAIL  " << label << " 期望 " << expected << " 实际 " << actual
            << "\n";
}

void checkTrue(const std::string &label, bool value) {
  if (value) {
    std::cout << "PASS  " << label << "\n";
    return;
  }
  ++failures;
  std::cout << "FAIL  " << label << "\n";
}

/** 表里真正会进索引的行数：至少两列且都不为空。 */
size_t countEntries(const std::string &path) {
  size_t count = 0;
  for (const auto &row : zg::loadTsv(path)) {
    if (row.size() >= 2 && !row[0].empty() && !row[1].empty()) {
      ++count;
    }
  }
  return count;
}

}  // namespace

int main(int argc, char **argv) {
#ifdef _WIN32
  SetConsoleOutputCP(CP_UTF8);
  std::vector<std::string> utf8ArgsStorage;
  std::vector<char *> utf8Argv;
  int wargc = 0;
  if (LPWSTR *wargv = CommandLineToArgvW(GetCommandLineW(), &wargc)) {
    utf8ArgsStorage.reserve(static_cast<size_t>(wargc));
    utf8Argv.reserve(static_cast<size_t>(wargc));
    for (int i = 0; i < wargc; ++i) {
      utf8ArgsStorage.push_back(wideToUtf8(wargv[i]));
    }
    LocalFree(wargv);
    for (auto &s : utf8ArgsStorage) {
      utf8Argv.push_back(s.data());
    }
    argc = wargc;
    argv = utf8Argv.data();
  }
#endif
  if (argc < 5) {
    std::cerr << "用法: selftest <t2s> <s2t> <rare_chars> <common_chars>\n";
    return 2;
  }
  const std::string t2sPath = argv[1];
  const std::string s2tPath = argv[2];
  const std::string rarePath = argv[3];
  const std::string commonPath = argv[4];

  const clock_t begin = clock();
  const bool loaded = zg::HanVariant::instance().load(t2sPath, s2tPath);
  const clock_t mid = clock();
  const bool rareLoaded = zg::RareChars::instance().load(rarePath);
  const auto common = zg::loadCommonChars(commonPath);
  const clock_t done = clock();

  checkTrue("HanVariant::load 成功", loaded);
  checkTrue("HanVariant::loaded", zg::HanVariant::instance().loaded());
  checkTrue("HanVariant 重复 load 返回成功",
            zg::HanVariant::instance().load(t2sPath, s2tPath));
  checkTrue("RareChars::load 成功", rareLoaded);
  checkTrue("RareChars::loaded", zg::RareChars::instance().loaded());

  const auto &variant = zg::HanVariant::instance();
  check("漢字 → 汉字", "汉字", variant.toSimplified("漢字"));
  check("後臺 → 后台", "后台", variant.toSimplified("後臺"));
  check("汉字 → 简体原样", "汉字", variant.toSimplified("汉字"));
  check("漢字 → 繁体原样", "漢字", variant.toTraditional("漢字"));
  check("后台 → 後臺", "後臺", variant.toTraditional("后台"));
  // 单字「乾」转「干」，但词条「乾隆」按保护词原样留下
  check("乾 → 干（单字）", "干", variant.toSimplified("乾"));
  check("乾隆 → 乾隆（词级优先）", "乾隆", variant.toSimplified("乾隆"));
  check("标点与空格原样", "abc， 123", variant.toSimplified("abc， 123"));
  check("空串", "", variant.toSimplified(""));

  const auto rare = zg::RareChars::instance().charsOf("a");
  checkTrue("charsOf(\"a\") 非空", !rare.empty());
  if (!rare.empty()) {
    checkTrue("charsOf(\"a\") 首个字是汉字",
              zg::isHan(zg::utf8Codepoint(rare.front())));
    checkTrue("charsOf(\"a\") 每个字都是单个 UTF-8 字符",
              rare.front() == zg::utf8Split(rare.front()).front() &&
                  zg::utf8Split(rare.front()).size() == 1);
  }
  checkTrue("charsOf 未命中返回空", zg::RareChars::instance().charsOf("zzz").empty());
  checkTrue("charsOf 大小写不敏感",
            !zg::RareChars::instance().charsOf("AI").empty());
  checkTrue("charsOf(\"lue\") 与 lve 一致且非空",
            !zg::RareChars::instance().charsOf("lue").empty() &&
                zg::RareChars::instance().charsOf("lue") ==
                    zg::RareChars::instance().charsOf("lve"));
  checkTrue("charsOf(\"nue\") 与 nve 一致且非空",
            !zg::RareChars::instance().charsOf("nue").empty() &&
                zg::RareChars::instance().charsOf("nue") ==
                    zg::RareChars::instance().charsOf("nve"));
  checkTrue("hasSyllable(\"nun\") 为真且非空",
            zg::RareChars::instance().hasSyllable("nun") &&
                !zg::RareChars::instance().charsOf("nun").empty());

  checkTrue("loadCommonChars 非空", !common.empty());

  std::cout << "\n繁→简表 " << countEntries(t2sPath) << " 条\n"
            << "简→繁表 " << countEntries(s2tPath) << " 条\n"
            << "常见字 " << common.size() << " 字\n"
            << "生僻字音节 " << countEntries(rarePath) << " 个\n"
            << "载入耗时 繁简表 "
            << (100.0 * (mid - begin) / CLOCKS_PER_SEC) << " ms，读音表与常用字 "
            << (100.0 * (done - mid) / CLOCKS_PER_SEC) << " ms\n";

  if (failures != 0) {
    std::cout << "\n失败 " << failures << " 项\n";
    return 1;
  }
  std::cout << "\n全部通过\n";
  return 0;
}
