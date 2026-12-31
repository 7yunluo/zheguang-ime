// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/paths.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shlobj.h>
#elif defined(__APPLE__)
#include <mach-o/dyld.h>
#include <unistd.h>
#else
#include <unistd.h>
#endif

#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <string_view>
#include <system_error>
#include <utility>
#include <vector>

namespace zg {
namespace {

#ifdef _WIN32
constexpr const char *kSep = "\\";

std::string wideToUtf8(std::wstring_view wide) {
  if (wide.empty()) {
    return {};
  }
  const int needed = WideCharToMultiByte(
      CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()), nullptr, 0,
      nullptr, nullptr);
  if (needed <= 0) {
    return {};
  }
  std::string out(static_cast<size_t>(needed), '\0');
  WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()),
                      out.data(), needed, nullptr, nullptr);
  return out;
}

std::string winEnv(const wchar_t *name) {
  const DWORD len = GetEnvironmentVariableW(name, nullptr, 0);
  if (len == 0) {
    return {};
  }
  std::wstring buf(len, L'\0');
  const DWORD written = GetEnvironmentVariableW(name, buf.data(), len);
  if (written == 0 || written >= len) {
    return {};
  }
  buf.resize(written);
  return wideToUtf8(buf);
}

std::string knownFolder(REFKNOWNFOLDERID id) {
  PWSTR raw = nullptr;
  if (FAILED(SHGetKnownFolderPath(id, 0, nullptr, &raw)) || raw == nullptr) {
    return {};
  }
  const std::string utf8 = wideToUtf8(raw);
  CoTaskMemFree(raw);
  return utf8;
}

std::string exeDir() {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(
        nullptr, buf.data(), static_cast<DWORD>(buf.size()));
    if (n == 0) {
      return {};
    }
    if (n < buf.size() - 1) {
      buf.resize(n);
      break;
    }
    buf.resize(buf.size() * 2);
  }
  return pathToUtf8(std::filesystem::path(buf).parent_path());
}
#elif defined(__APPLE__)
constexpr const char *kSep = "/";

std::string macExeDir() {
  uint32_t size = 0;
  _NSGetExecutablePath(nullptr, &size);
  if (size == 0) {
    return {};
  }
  std::string buf(size, '\0');
  if (_NSGetExecutablePath(buf.data(), &size) != 0) {
    return {};
  }
  std::error_code ec;
  const std::filesystem::path exePath =
      std::filesystem::weakly_canonical(std::filesystem::path(buf.c_str()), ec);
  const std::filesystem::path resolved =
      ec ? std::filesystem::path(buf.c_str()) : exePath;
  return pathToUtf8(resolved.parent_path());
}

std::string macBundleResourcesDir() {
  const std::string exe = macExeDir();
  if (exe.empty()) {
    return {};
  }
  std::error_code ec;
  const std::filesystem::path exePath = utf8Path(exe);
  const std::filesystem::path resPath =
      std::filesystem::weakly_canonical(exePath / ".." / "Resources", ec);
  if (!ec && std::filesystem::is_directory(resPath, ec)) {
    return pathToUtf8(resPath);
  }
  return {};
}
#else
constexpr const char *kSep = "/";

/** XDG_*_HOME 给了就直接用，否则回落到 $HOME 下的默认位置。 */
std::string xdgDir(const char *env, const std::string &fallback) {
  const char *value = std::getenv(env);
  if (value != nullptr && *value != '\0') {
    return value;
  }
  const char *home = std::getenv("HOME");
  if (home != nullptr && *home != '\0') {
    return std::string(home) + fallback;
  }
  return fallback;
}
#endif

bool isDir(const std::string &path) {
  if (path.empty()) {
    return false;
  }
  std::error_code ec;
  return std::filesystem::is_directory(utf8Path(path), ec);
}

/** 目录里确实有随包资源（至少含 default.yaml）才算有效，空目录或残留旧目录不得遮蔽安装目录。 */
bool hasSharedAssets(const std::string &path) {
  if (!isDir(path)) {
    return false;
  }
  std::error_code ec;
  return std::filesystem::is_regular_file(utf8Path(path) / "default.yaml", ec);
}

}  // namespace

std::filesystem::path utf8Path(const std::string &path) {
#ifdef _WIN32
  return std::filesystem::path(std::u8string_view(
      reinterpret_cast<const char8_t *>(path.data()), path.size()));
#else
  return std::filesystem::path(path);
#endif
}

std::string pathToUtf8(const std::filesystem::path &path) {
#ifdef _WIN32
  const std::u8string u8 = path.u8string();
  return std::string(reinterpret_cast<const char *>(u8.data()), u8.size());
#else
  return path.string();
#endif
}

bool removeFile(const std::string &path) {
  if (path.empty()) {
    return false;
  }
  std::error_code ec;
  return std::filesystem::remove(utf8Path(path), ec);
}

std::string homeDir() {
#ifdef _WIN32
  const std::string explicitHome = winEnv(L"ZHEGUANG_HOME");
  if (!explicitHome.empty()) {
    return explicitHome;
  }
  static const std::string kDefaultHome = []() {
    const std::string roaming = knownFolder(FOLDERID_RoamingAppData);
    return roaming.empty() ? std::string("ZheGuang") : (roaming + "\\ZheGuang");
  }();
  return kDefaultHome;
#elif defined(__APPLE__)
  const char *explicitHome = std::getenv("ZHEGUANG_HOME");
  if (explicitHome != nullptr && *explicitHome != '\0') {
    return explicitHome;
  }
  const char *home = std::getenv("HOME");
  if (home != nullptr && *home != '\0') {
    return std::string(home) + "/Library/Application Support/ZheGuang";
  }
  return "Library/Application Support/ZheGuang";
#else
  const char *explicitHome = std::getenv("ZHEGUANG_HOME");
  if (explicitHome != nullptr && *explicitHome != '\0') {
    return explicitHome;
  }
  return xdgDir("XDG_DATA_HOME", "/.local/share") + "/zheguang";
#endif
}

std::string systemSharedDir() {
#ifdef _WIN32
  const std::string exe = exeDir();
  if (!exe.empty()) {
    const std::string local = exe + "\\shared";
    if (isDir(local)) {
      return local;
    }
  }
  const std::string pf = knownFolder(FOLDERID_ProgramFiles);
  return (pf.empty() ? std::string("C:\\Program Files") : pf) +
         "\\ZheGuang\\shared";
#elif defined(__APPLE__)
  const std::string exe = macExeDir();
  if (!exe.empty() && hasSharedAssets(exe + "/shared")) {
    return exe + "/shared";
  }
  const std::string res = macBundleResourcesDir();
  if (!res.empty() && hasSharedAssets(res + "/shared")) {
    return res + "/shared";
  }
  const char *home = std::getenv("HOME");
  if (home != nullptr && *home != '\0') {
    const std::string userApp =
        std::string(home) +
        "/Library/Input Methods/ZheGuang.app/Contents/Resources/shared";
    if (hasSharedAssets(userApp)) {
      return userApp;
    }
  }
  return "/Library/Input Methods/ZheGuang.app/Contents/Resources/shared";
#else
  return "/usr/share/zheguang/rime";
#endif
}

std::string systemDataDir() {
#ifdef _WIN32
  const std::string exe = exeDir();
  if (!exe.empty()) {
    const std::string local = exe + "\\data";
    if (isDir(local)) {
      return local;
    }
  }
  const std::string pf = knownFolder(FOLDERID_ProgramFiles);
  return (pf.empty() ? std::string("C:\\Program Files") : pf) +
         "\\ZheGuang\\data";
#elif defined(__APPLE__)
  const std::string exe = macExeDir();
  if (!exe.empty() && isDir(exe + "/data")) {
    return exe + "/data";
  }
  const std::string res = macBundleResourcesDir();
  if (!res.empty() && isDir(res + "/data")) {
    return res + "/data";
  }
  const char *home = std::getenv("HOME");
  if (home != nullptr && *home != '\0') {
    const std::string userApp =
        std::string(home) +
        "/Library/Input Methods/ZheGuang.app/Contents/Resources/data";
    if (isDir(userApp)) {
      return userApp;
    }
  }
  return "/Library/Input Methods/ZheGuang.app/Contents/Resources/data";
#else
  return "/usr/share/zheguang/data";
#endif
}

std::string sharedDir() {
  const std::string userShared = homeDir() + kSep + "shared";
  const std::string sysShared = systemSharedDir();
#ifdef _WIN32
  // 显式指定 ZHEGUANG_HOME（测试/隔离环境）时优先用其下有效 shared；
  // 常规 Windows 安装一律优先用安装包维护的 <exeDir>\shared，避免旧版或空的 %APPDATA%\ZheGuang\shared 遮蔽新词库与语法模型。
  if (!winEnv(L"ZHEGUANG_HOME").empty()) {
    return hasSharedAssets(userShared) ? userShared : sysShared;
  }
  if (hasSharedAssets(sysShared)) {
    return sysShared;
  }
  return hasSharedAssets(userShared) ? userShared : sysShared;
#elif defined(__APPLE__)
  const char *explicitHome = std::getenv("ZHEGUANG_HOME");
  if (explicitHome != nullptr && *explicitHome != '\0') {
    return hasSharedAssets(userShared) ? userShared : sysShared;
  }
  if (hasSharedAssets(sysShared)) {
    return sysShared;
  }
  return hasSharedAssets(userShared) ? userShared : sysShared;
#else
  return hasSharedAssets(userShared) ? userShared : sysShared;
#endif
}

std::string userDir() { return homeDir() + kSep + "user"; }

std::string userDataDir() { return homeDir() + kSep + "data"; }

std::string dataDir() {
  const std::string userData = userDataDir();
  std::error_code ec;
  const std::filesystem::path base = utf8Path(userData);
  for (const char *marker : {"han_s2t.tsv.gz", "han_t2s.tsv.gz",
                             "rare_chars.tsv.gz", "common_chars.txt",
                             "symbol_names.tsv"}) {
    if (std::filesystem::exists(base / marker, ec)) {
      return userData;
    }
  }
  return systemDataDir();
}

std::string dataFile(const std::string &dataDir, const std::string &name) {
  std::error_code ec;
  const std::string primary = dataDir + kSep + name;
  if (std::filesystem::exists(utf8Path(primary), ec)) {
    return primary;
  }
  const std::string fallback = systemDataDir() + kSep + name;
  if (std::filesystem::exists(utf8Path(fallback), ec)) {
    return fallback;
  }
  return primary;
}

std::string configDir() {
#ifdef _WIN32
  return homeDir() + "\\config";
#elif defined(__APPLE__)
  return homeDir() + "/config";
#else
  return xdgDir("XDG_CONFIG_HOME", "/.config") + "/zheguang";
#endif
}

std::string settingsFilePath() { return configDir() + kSep + "settings.conf"; }

std::string phrasesFilePath() { return configDir() + kSep + "phrases.tsv"; }

std::string deviceIdFilePath() { return userDataDir() + kSep + "device_id.txt"; }

std::string typingStatsDir() {
  return userDataDir() + kSep + "typing_stats";
}

std::string clipboardHistoryFilePath() {
  return userDataDir() + kSep + "clipboard" + kSep + "history.json";
}

std::string speechModelsDir() {
  return homeDir() + kSep + "models" + kSep + "speech";
}

std::string voiceCorrectionRulesFilePath() {
  return userDataDir() + kSep + "voice_correction_rules.txt";
}

std::string speechHotwordsFilePath() {
  return userDataDir() + kSep + "speech_hotwords.txt";
}

void ensureWordTables(const std::string &userDir) {
  if (userDir.empty() || !ensureDir(userDir)) {
    return;
  }
  static const char *const kPrefixes[] = {
      "custom_phrase",
      "zheguang_synced",
      "quick_phrase",
  };
  static const char *const kSuffixes[] = {
      "pinyin",
      "flypy",
      "ziranma",
      "microsoft",
      "wubi86",
  };
  for (const char *prefix : kPrefixes) {
    for (const char *suffix : kSuffixes) {
      const std::string dbName = std::string(prefix) + "_" + suffix;
      const std::filesystem::path path = utf8Path(userDir) / (dbName + ".txt");
      std::error_code ec;
      if (std::filesystem::exists(path, ec)) {
        continue;
      }
      writeFile(pathToUtf8(path),
                "# Rime table\n#@db_name\t" + dbName + "\n");
    }
  }
}

bool ensureDir(const std::string &path) {
  if (path.empty()) {
    return false;
  }
  std::error_code ec;
  const std::filesystem::path fsPath = utf8Path(path);
  if (std::filesystem::is_directory(fsPath, ec)) {
    return true;
  }
  std::filesystem::create_directories(fsPath, ec);
  return std::filesystem::is_directory(fsPath, ec);
}

std::string readFile(const std::string &path) {
  if (path.empty()) {
    return {};
  }
  std::ifstream input(utf8Path(path), std::ios::binary | std::ios::ate);
  if (!input) {
    return {};
  }
  const std::streamoff size = input.tellg();
  if (size > 0) {
    std::string data(static_cast<size_t>(size), '\0');
    input.seekg(0, std::ios::beg);
    if (input.read(data.data(), size)) {
      return data;
    }
    return {};
  }
  input.seekg(0, std::ios::beg);
  std::ostringstream buffer;
  buffer << input.rdbuf();
  return buffer.str();
}

bool writeFile(const std::string &path, const std::string &content) {
  if (path.empty()) {
    return false;
  }
  const std::filesystem::path fsPath = utf8Path(path);
  const std::filesystem::path parent = fsPath.parent_path();
  std::error_code ec;
  if (!parent.empty()) {
    std::filesystem::create_directories(parent, ec);
  }
  static std::atomic<uint64_t> counter{0};
  const uint64_t seq = ++counter;
#ifdef _WIN32
  const unsigned long pid = static_cast<unsigned long>(GetCurrentProcessId());
#else
  const unsigned long pid = static_cast<unsigned long>(::getpid());
#endif
  const std::filesystem::path tmpPath =
      parent / ("." + pathToUtf8(fsPath.filename()) + ".tmp." +
                std::to_string(pid) + "." + std::to_string(seq));
  {
    std::ofstream output(tmpPath, std::ios::binary | std::ios::trunc);
    if (!output) {
      return false;
    }
    output.write(content.data(), static_cast<std::streamsize>(content.size()));
    output.flush();
    if (!output.good()) {
      output.close();
      std::filesystem::remove(tmpPath, ec);
      return false;
    }
  }
#ifdef _WIN32
  if (MoveFileExW(tmpPath.c_str(), fsPath.c_str(),
                  MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) {
    return true;
  }
  std::filesystem::remove(tmpPath, ec);
  std::ofstream fallback(fsPath, std::ios::binary | std::ios::trunc);
  if (!fallback) {
    return false;
  }
  fallback.write(content.data(), static_cast<std::streamsize>(content.size()));
  return fallback.good();
#else
  std::filesystem::rename(tmpPath, fsPath, ec);
  if (ec) {
    std::filesystem::remove(tmpPath, ec);
    return false;
  }
  return true;
#endif
}

}  // namespace zg
