// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 平台无关的 UTF-8 路径转换工具，避免共享核心依赖桌面端 paths.h 与平台头文件。
#ifndef ZG_CORE_UTF8_PATH_H_
#define ZG_CORE_UTF8_PATH_H_

#include <filesystem>
#include <string>
#include <string_view>

namespace zg {

/** 将 UTF-8 路径串转为 std::filesystem::path（Windows 上避免走 ANSI 代码页）。 */
inline std::filesystem::path utf8Path(const std::string &path) {
#ifdef _WIN32
  return std::filesystem::path(std::u8string_view(
      reinterpret_cast<const char8_t *>(path.data()), path.size()));
#else
  return std::filesystem::path(path);
#endif
}

/** 将 std::filesystem::path 转为 UTF-8 字符串。 */
inline std::string pathToUtf8(const std::filesystem::path &path) {
#ifdef _WIN32
  const std::u8string u8 = path.u8string();
  return std::string(reinterpret_cast<const char *>(u8.data()), u8.size());
#else
  return path.string();
#endif
}

}  // namespace zg

#endif  // ZG_CORE_UTF8_PATH_H_
