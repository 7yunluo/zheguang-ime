// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/auto_sync.h"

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
#include <sys/stat.h>
#include <unistd.h>
#else
#include <sys/stat.h>
#include <unistd.h>
#endif

#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <filesystem>
#include <string_view>
#include <system_error>

#include "core/paths.h"
#include "core/text.h"

namespace zg {
namespace {

bool toBool(const std::string &value, bool fallback) {
  if (value == "true" || value == "1" || value == "yes") {
    return true;
  }
  if (value == "false" || value == "0" || value == "no") {
    return false;
  }
  return fallback;
}

int64_t mtimeMs(const std::string &path) {
#ifdef _WIN32
  WIN32_FILE_ATTRIBUTE_DATA data{};
  const std::filesystem::path fsPath = utf8Path(path);
  if (!GetFileAttributesExW(fsPath.c_str(), GetFileExInfoStandard, &data)) {
    return 0;
  }
  ULARGE_INTEGER ull{};
  ull.LowPart = data.ftLastWriteTime.dwLowDateTime;
  ull.HighPart = data.ftLastWriteTime.dwHighDateTime;
  constexpr uint64_t kUnixEpochOffset100Ns = 116444736000000000ULL;
  if (ull.QuadPart < kUnixEpochOffset100Ns) {
    return 0;
  }
  return static_cast<int64_t>((ull.QuadPart - kUnixEpochOffset100Ns) / 10000ULL);
#elif defined(__APPLE__)
  struct stat info {};
  if (::stat(path.c_str(), &info) != 0) {
    return 0;
  }
  return static_cast<int64_t>(info.st_mtimespec.tv_sec) * 1000 +
         info.st_mtimespec.tv_nsec / 1000000;
#else
  struct stat info {};
  if (::stat(path.c_str(), &info) != 0) {
    return 0;
  }
  return static_cast<int64_t>(info.st_mtim.tv_sec) * 1000 +
         info.st_mtim.tv_nsec / 1000000;
#endif
}

bool isExecutable(const std::string &path) {
#ifdef _WIN32
  std::error_code ec;
  return std::filesystem::is_regular_file(utf8Path(path), ec);
#else
  return ::access(path.c_str(), X_OK) == 0;
#endif
}

#ifdef _WIN32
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

std::string programFilesDir() {
  PWSTR raw = nullptr;
  if (FAILED(SHGetKnownFolderPath(FOLDERID_ProgramFiles, 0, nullptr, &raw)) ||
      raw == nullptr) {
    return "C:\\Program Files";
  }
  const std::string utf8 = wideToUtf8(raw);
  CoTaskMemFree(raw);
  return utf8.empty() ? std::string("C:\\Program Files") : utf8;
}
#endif

}  // namespace

std::string syncConfigFilePath() {
  return pathToUtf8(utf8Path(configDir()) / "sync.conf");
}

SyncSettings parseSyncSettings(const std::string &text) {
  SyncSettings settings;
  for (const auto &line : splitKeepEmpty(text, '\n')) {
    const std::string trimmed = trim(line);
    if (trimmed.empty() || trimmed[0] == '#') {
      continue;
    }
    const size_t eq = trimmed.find('=');
    if (eq == std::string::npos) {
      continue;
    }
    const std::string key = trim(trimmed.substr(0, eq));
    const std::string value = trim(trimmed.substr(eq + 1));
    if (key == "auto") {
      settings.enabled = toBool(value, settings.enabled);
    } else if (key == "clipboard") {
      settings.clipboard = toBool(value, settings.clipboard);
    } else if (key == "mode") {
      settings.mode = value.empty() ? "none" : value;
    }
  }
  return settings;
}

SyncSettings loadSyncSettings() { return parseSyncSettings(readFile(syncConfigFilePath())); }

std::string syncBinaryPath() {
#ifdef _WIN32
  std::vector<std::string> candidates;
  const std::string exe = exeDir();
  if (!exe.empty()) {
    candidates.push_back(exe + "\\zheguang-sync.exe");
  }
  candidates.push_back(programFilesDir() + "\\ZheGuang\\zheguang-sync.exe");
  for (const std::string &path : candidates) {
    if (isExecutable(path)) {
      return path;
    }
  }
  const std::string envPath = winEnv(L"PATH");
  if (!envPath.empty()) {
    for (const std::string &part : splitKeepEmpty(envPath, ';')) {
      if (part.empty()) {
        continue;
      }
      const std::string path = pathToUtf8(utf8Path(part) / "zheguang-sync.exe");
      if (isExecutable(path)) {
        return path;
      }
    }
  }
  return {};
#elif defined(__APPLE__)
  std::vector<std::string> candidates;
  {
    uint32_t size = 0;
    _NSGetExecutablePath(nullptr, &size);
    if (size > 0) {
      std::string buf(size, '\0');
      if (_NSGetExecutablePath(buf.data(), &size) == 0) {
        std::error_code ec;
        const std::filesystem::path exePath =
            std::filesystem::weakly_canonical(std::filesystem::path(buf.c_str()), ec);
        const std::filesystem::path resolved =
            ec ? std::filesystem::path(buf.c_str()) : exePath;
        candidates.push_back(pathToUtf8(resolved.parent_path() / "zheguang-sync"));
      }
    }
  }
  const char *home = std::getenv("HOME");
  if (home != nullptr && *home != '\0') {
    candidates.push_back(std::string(home) +
                         "/Library/Input Methods/ZheGuang.app/Contents/MacOS/zheguang-sync");
  }
  candidates.push_back("/Library/Input Methods/ZheGuang.app/Contents/MacOS/zheguang-sync");
  if (home != nullptr && *home != '\0') {
    candidates.push_back(std::string(home) + "/.local/bin/zheguang-sync");
  }
  candidates.push_back("/opt/homebrew/bin/zheguang-sync");
  candidates.push_back("/usr/local/bin/zheguang-sync");
  candidates.push_back("/usr/bin/zheguang-sync");
  for (const std::string &path : candidates) {
    if (isExecutable(path)) {
      return path;
    }
  }
  const char *envPath = std::getenv("PATH");
  if (envPath != nullptr) {
    for (const std::string &part : splitKeepEmpty(envPath, ':')) {
      if (part.empty()) {
        continue;
      }
      const std::string path = part + "/zheguang-sync";
      if (isExecutable(path)) {
        return path;
      }
    }
  }
  return {};
#else
  // 装出来的位置优先，其次在 PATH 里找
  std::vector<std::string> candidates;
  const char *home = std::getenv("HOME");
  if (home != nullptr && *home != '\0') {
    candidates.push_back(std::string(home) + "/.local/bin/zheguang-sync");
  }
  candidates.push_back("/usr/local/bin/zheguang-sync");
  candidates.push_back("/usr/bin/zheguang-sync");
  for (const std::string &path : candidates) {
    if (isExecutable(path)) {
      return path;
    }
  }
  const char *envPath = std::getenv("PATH");
  if (envPath != nullptr) {
    for (const std::string &part : splitKeepEmpty(envPath, ':')) {
      if (part.empty()) {
        continue;
      }
      const std::string path = part + "/zheguang-sync";
      if (isExecutable(path)) {
        return path;
      }
    }
  }
  return {};
#endif
}

int64_t monotonicMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

int64_t newestChangeMs(const std::vector<std::string> &paths) {
  int64_t newest = 0;
  std::error_code ec;
  for (const std::string &path : paths) {
    if (path.empty()) {
      continue;
    }
    const std::filesystem::path fsPath = utf8Path(path);
    const std::filesystem::file_status st = std::filesystem::status(fsPath, ec);
    if (ec || !std::filesystem::exists(st)) {
      continue;
    }
    if (!std::filesystem::is_directory(st)) {
      newest = std::max(newest, mtimeMs(path));
      continue;
    }
    for (const auto &entry : std::filesystem::directory_iterator(fsPath, ec)) {
      if (ec) {
        break;
      }
      newest = std::max(newest, mtimeMs(pathToUtf8(entry.path())));
    }
  }
  return newest;
}

std::vector<std::string> autoSyncWatchPaths() {
  const std::filesystem::path user = utf8Path(userDir());
  const std::filesystem::path home = utf8Path(homeDir());
  return {
      pathToUtf8(user / "zheguang_user.userdb"),  // rime 自己学到的词
      pathToUtf8(home / "data" / "userdict"),     // 手动词、学习词、导入的用户词库
      typingStatsDir(),                           // 每日输入统计（含设备改名与删除）
      phrasesFilePath(),                          // 快捷短语（phrases.tsv）
      syncConfigFilePath(),
  };
}

std::vector<std::string> rimeTablePaths() {
  const std::filesystem::path user = utf8Path(userDir());
  return {
      pathToUtf8(user / "custom_phrase_pinyin.txt"),
      pathToUtf8(user / "custom_phrase_flypy.txt"),
      pathToUtf8(user / "custom_phrase_ziranma.txt"),
      pathToUtf8(user / "custom_phrase_microsoft.txt"),
      pathToUtf8(user / "custom_phrase_wubi86.txt"),
      pathToUtf8(user / "zheguang_synced_pinyin.txt"),
      pathToUtf8(user / "zheguang_synced_flypy.txt"),
      pathToUtf8(user / "zheguang_synced_ziranma.txt"),
      pathToUtf8(user / "zheguang_synced_microsoft.txt"),
      pathToUtf8(user / "zheguang_synced_wubi86.txt"),
      pathToUtf8(user / "quick_phrase_pinyin.txt"),
      pathToUtf8(user / "quick_phrase_flypy.txt"),
      pathToUtf8(user / "quick_phrase_ziranma.txt"),
      pathToUtf8(user / "quick_phrase_microsoft.txt"),
      pathToUtf8(user / "quick_phrase_wubi86.txt"),
      pathToUtf8(user / "custom_phrase.txt"),
      pathToUtf8(user / "zheguang_synced.txt"),
      pathToUtf8(user / "quick_phrase.txt"),
  };
}

std::string syncStateFilePath() {
  return pathToUtf8(utf8Path(homeDir()) / "data" / "sync" / "state.properties");
}

bool autoSyncDue(const AutoSyncInputs &inputs) {
  // 没跑过时以启动时间为准，跑过以后按每小时兜底
  const bool scheduled = inputs.lastRunMs == 0
                             ? inputs.nowMs >= inputs.startupMs + inputs.idleMs
                             : inputs.nowMs - inputs.lastRunMs >= inputs.hourlyMs;
  if (!inputs.pending && !scheduled) {
    return false;
  }
  const int64_t quietFrom = std::max(inputs.lastKeyMs, inputs.startupMs);
  if (inputs.nowMs - quietFrom < inputs.idleMs) {
    return false;
  }
  return inputs.lastRunMs == 0 || inputs.nowMs - inputs.lastRunMs >= inputs.minGapMs;
}

}  // namespace zg
