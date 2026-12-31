// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "installer_ops.h"

#include "archive_codec.h"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <shobjidl.h>
#include <tlhelp32.h>

#include <algorithm>
#include <atomic>
#include <cwctype>
#include <filesystem>
#include <vector>

namespace zg::installer {
namespace {

std::atomic<uint64_t> g_uniqueCounter{0};

std::wstring formatWinErr(DWORD err) {
  LPWSTR buf = nullptr;
  const DWORD n = FormatMessageW(
      FORMAT_MESSAGE_ALLOCATE_BUFFER | FORMAT_MESSAGE_FROM_SYSTEM |
          FORMAT_MESSAGE_IGNORE_INSERTS,
      nullptr, err, 0, reinterpret_cast<LPWSTR>(&buf), 0, nullptr);
  std::wstring msg;
  if (n > 0 && buf != nullptr) {
    msg.assign(buf, n);
    while (!msg.empty() && (msg.back() == L'\r' || msg.back() == L'\n')) {
      msg.pop_back();
    }
  }
  if (buf != nullptr) {
    LocalFree(buf);
  }
  return msg.empty() ? (L"Win32 error " + std::to_wstring(err)) : msg;
}

std::wstring toLower(std::wstring_view s) {
  std::wstring out(s);
  for (wchar_t& ch : out) {
    ch = static_cast<wchar_t>(std::towlower(ch));
  }
  return out;
}

std::wstring stripQuotes(std::wstring_view s) {
  while (!s.empty() && std::iswspace(s.front())) {
    s.remove_prefix(1);
  }
  while (!s.empty() && std::iswspace(s.back())) {
    s.remove_suffix(1);
  }
  if (s.size() >= 2 && s.front() == L'"' && s.back() == L'"') {
    s.remove_prefix(1);
    s.remove_suffix(1);
  }
  return std::wstring(s);
}

std::wstring knownFolderPath(REFKNOWNFOLDERID id) {
  PWSTR raw = nullptr;
  std::wstring out;
  if (SUCCEEDED(SHGetKnownFolderPath(id, 0, nullptr, &raw)) && raw != nullptr) {
    out = raw;
  }
  if (raw != nullptr) {
    CoTaskMemFree(raw);
  }
  return out;
}

std::wstring envVar(const wchar_t* name) {
  const DWORD len = GetEnvironmentVariableW(name, nullptr, 0);
  if (len == 0) return {};
  std::wstring buf(len, L'\0');
  const DWORD got = GetEnvironmentVariableW(name, buf.data(), len);
  if (got == 0 || got >= len) return {};
  buf.resize(got);
  return buf;
}

std::wstring windowsDir() {
  std::wstring buf(MAX_PATH, L'\0');
  UINT n = GetWindowsDirectoryW(buf.data(), static_cast<UINT>(buf.size()));
  if (n == 0) return L"C:\\Windows";
  if (n >= buf.size()) {
    buf.resize(n + 1);
    n = GetWindowsDirectoryW(buf.data(), static_cast<UINT>(buf.size()));
  }
  buf.resize(n);
  return buf;
}

std::wstring tempDir() {
  std::wstring buf(MAX_PATH + 1, L'\0');
  DWORD n = GetTempPathW(static_cast<DWORD>(buf.size()), buf.data());
  if (n == 0) return L"C:\\Windows\\Temp";
  if (n >= buf.size()) {
    buf.resize(n + 1);
    n = GetTempPathW(static_cast<DWORD>(buf.size()), buf.data());
  }
  buf.resize(n);
  while (buf.size() > 3 && (buf.back() == L'\\' || buf.back() == L'/')) {
    buf.pop_back();
  }
  return buf;
}

bool isDriveAbsolute(const std::wstring& p) {
  return p.size() >= 3 &&
         ((p[0] >= L'A' && p[0] <= L'Z') || (p[0] >= L'a' && p[0] <= L'z')) &&
         p[1] == L':' && (p[2] == L'\\' || p[2] == L'/');
}

bool pathEqualsOrChildOf(const std::wstring& candidateLower, const std::wstring& baseRaw) {
  if (baseRaw.empty()) return false;
  std::wstring base = toLower(normalizeWindowsPath(baseRaw));
  if (base.empty()) return false;
  if (candidateLower == base) return true;
  if (base.back() != L'\\') {
    base.push_back(L'\\');
  }
  return candidateLower.rfind(base, 0) == 0;
}

bool pathEqualsExact(const std::wstring& candidateLower, const std::wstring& baseRaw) {
  if (baseRaw.empty()) return false;
  return candidateLower == toLower(normalizeWindowsPath(baseRaw));
}

bool ensureDirectoryRecursive(const std::wstring& dirPath, std::string& errOut) {
  if (dirPath.empty()) {
    errOut = "Empty directory path";
    return false;
  }
  std::error_code ec;
  const std::filesystem::path p(dirPath);
  if (std::filesystem::is_directory(p, ec)) {
    return true;
  }
  std::filesystem::create_directories(p, ec);
  if (ec || !std::filesystem::is_directory(p, ec)) {
    errOut = "Failed to create directory: " + wideToUtf8(dirPath) +
             (ec ? (" (" + ec.message() + ")") : "");
    return false;
  }
  return true;
}

bool runCommandSync(const std::wstring& appPath,
                    const std::wstring& cmdLineArgs,
                    DWORD timeoutMs,
                    DWORD* exitCodeOut,
                    std::string* errOut) {
  std::wstring fullCmd = L"\"" + appPath + L"\"";
  if (!cmdLineArgs.empty()) {
    fullCmd.push_back(L' ');
    fullCmd.append(cmdLineArgs);
  }
  STARTUPINFOW si{};
  si.cb = sizeof(si);
  si.dwFlags = STARTF_USESHOWWINDOW;
  si.wShowWindow = SW_HIDE;
  PROCESS_INFORMATION pi{};
  if (!CreateProcessW(appPath.c_str(), fullCmd.data(), nullptr, nullptr, FALSE,
                      CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi)) {
    if (errOut) {
      *errOut = "CreateProcessW failed for " + wideToUtf8(appPath) + ": " +
                wideToUtf8(formatWinErr(GetLastError()));
    }
    return false;
  }
  const DWORD waitRc = WaitForSingleObject(pi.hProcess, timeoutMs);
  DWORD exitCode = 1;
  bool ok = false;
  if (waitRc == WAIT_OBJECT_0) {
    if (GetExitCodeProcess(pi.hProcess, &exitCode)) {
      ok = true;
    } else if (errOut) {
      *errOut = "GetExitCodeProcess failed: " + wideToUtf8(formatWinErr(GetLastError()));
    }
  } else {
    TerminateProcess(pi.hProcess, 1);
    if (errOut) {
      *errOut = "Timed out waiting for " + wideToUtf8(appPath);
    }
  }
  CloseHandle(pi.hThread);
  CloseHandle(pi.hProcess);
  if (exitCodeOut) *exitCodeOut = exitCode;
  return ok;
}

void deleteRegistryTreeView(HKEY root, const std::wstring& subkey, REGSAM wowFlag) {
  HKEY key = nullptr;
  if (RegOpenKeyExW(root, subkey.c_str(), 0,
                    KEY_ENUMERATE_SUB_KEYS | KEY_QUERY_VALUE | DELETE | wowFlag,
                    &key) != ERROR_SUCCESS) {
    return;
  }
  for (;;) {
    wchar_t child[256]{};
    DWORD childLen = static_cast<DWORD>(std::size(child));
    const LONG enumRc =
        RegEnumKeyExW(key, 0, child, &childLen, nullptr, nullptr, nullptr, nullptr);
    if (enumRc == ERROR_NO_MORE_ITEMS) {
      break;
    }
    if (enumRc != ERROR_SUCCESS) {
      break;
    }
    deleteRegistryTreeView(root, subkey + L"\\" + child, wowFlag);
  }
  RegCloseKey(key);
  RegDeleteKeyExW(root, subkey.c_str(), wowFlag, 0);
}

BOOL CALLBACK closeTargetWindowsProc(HWND hwnd, LPARAM) {
  wchar_t cls[128]{};
  if (GetClassNameW(hwnd, cls, static_cast<int>(std::size(cls))) > 0) {
    if (_wcsicmp(cls, L"ZheGuangServerHiddenWindow") == 0 ||
        _wcsicmp(cls, L"ZheGuangSettingsWindow") == 0 ||
        _wcsicmp(cls, L"ZheGuangClipboardPopupWindow") == 0) {
      DWORD_PTR unused = 0;
      SendMessageTimeoutW(hwnd, WM_CLOSE, 0, 0, SMTO_ABORTIFHUNG | SMTO_BLOCK, 500, &unused);
      return TRUE;
    }
  }
  wchar_t title[128]{};
  if (GetWindowTextW(hwnd, title, static_cast<int>(std::size(title))) > 0) {
    if (wcsstr(title, L"ZheGuangServer") != nullptr ||
        wcsstr(title, L"\u6662\u73d6\u8bbe\u7f6e") != nullptr) {
      DWORD_PTR unused = 0;
      SendMessageTimeoutW(hwnd, WM_CLOSE, 0, 0, SMTO_ABORTIFHUNG | SMTO_BLOCK, 500, &unused);
    }
  }
  return TRUE;
}

std::wstring queryProcessImagePath(DWORD pid) {
  HANDLE h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
  if (h == nullptr) {
    return {};
  }
  std::wstring buf(MAX_PATH * 2, L'\0');
  for (;;) {
    DWORD len = static_cast<DWORD>(buf.size());
    if (QueryFullProcessImageNameW(h, 0, buf.data(), &len)) {
      buf.resize(len);
      CloseHandle(h);
      return buf;
    }
    if (GetLastError() == ERROR_INSUFFICIENT_BUFFER && buf.size() < 32768) {
      buf.resize(buf.size() * 2);
      continue;
    }
    CloseHandle(h);
    return {};
  }
}

std::vector<DWORD> findTargetProcessPids() {
  std::vector<DWORD> pids;
  HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
  if (snap == INVALID_HANDLE_VALUE) {
    return pids;
  }
  const DWORD selfPid = GetCurrentProcessId();
  PROCESSENTRY32W pe{};
  pe.dwSize = sizeof(pe);
  if (Process32FirstW(snap, &pe)) {
    do {
      if (pe.th32ProcessID == 0 || pe.th32ProcessID == selfPid) {
        continue;
      }
      if (isTargetZheGuangProcessName(pe.szExeFile)) {
        pids.push_back(pe.th32ProcessID);
        continue;
      }
      const std::wstring imagePath = queryProcessImagePath(pe.th32ProcessID);
      if (!imagePath.empty() && isTargetZheGuangProcessName(imagePath)) {
        pids.push_back(pe.th32ProcessID);
      }
    } while (Process32NextW(snap, &pe));
  }
  CloseHandle(snap);
  return pids;
}

bool setRegSz(HKEY root, const std::wstring& subkey, const wchar_t* name, const std::wstring& val) {
  HKEY key = nullptr;
  if (RegCreateKeyExW(root, subkey.c_str(), 0, nullptr, REG_OPTION_NON_VOLATILE,
                      KEY_SET_VALUE | KEY_WOW64_64KEY, nullptr, &key,
                      nullptr) != ERROR_SUCCESS) {
    return false;
  }
  const DWORD bytes = static_cast<DWORD>((val.size() + 1) * sizeof(wchar_t));
  const LSTATUS rc = RegSetValueExW(key, name, 0, REG_SZ,
                                    reinterpret_cast<const BYTE*>(val.c_str()), bytes);
  RegCloseKey(key);
  return rc == ERROR_SUCCESS;
}

bool setRegDword(HKEY root, const std::wstring& subkey, const wchar_t* name, DWORD val) {
  HKEY key = nullptr;
  if (RegCreateKeyExW(root, subkey.c_str(), 0, nullptr, REG_OPTION_NON_VOLATILE,
                      KEY_SET_VALUE | KEY_WOW64_64KEY, nullptr, &key,
                      nullptr) != ERROR_SUCCESS) {
    return false;
  }
  const LSTATUS rc = RegSetValueExW(key, name, 0, REG_DWORD,
                                    reinterpret_cast<const BYTE*>(&val), sizeof(val));
  RegCloseKey(key);
  return rc == ERROR_SUCCESS;
}

bool deleteRegValue(HKEY root, const std::wstring& subkey, const wchar_t* name, REGSAM view) {
  HKEY key = nullptr;
  if (RegOpenKeyExW(root, subkey.c_str(), 0, KEY_SET_VALUE | view, &key) != ERROR_SUCCESS) {
    return true;
  }
  const LSTATUS rc = RegDeleteValueW(key, name);
  RegCloseKey(key);
  return rc == ERROR_SUCCESS || rc == ERROR_FILE_NOT_FOUND;
}

}  // namespace

std::wstring utf8ToWide(std::string_view utf8) {
  if (utf8.empty()) return {};
  const int n = MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()),
                                    nullptr, 0);
  if (n <= 0) return {};
  std::wstring out(static_cast<size_t>(n), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), out.data(), n);
  return out;
}

std::string wideToUtf8(std::wstring_view wide) {
  if (wide.empty()) return {};
  const int n = WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()),
                                    nullptr, 0, nullptr, nullptr);
  if (n <= 0) return {};
  std::string out(static_cast<size_t>(n), '\0');
  WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()), out.data(), n,
                      nullptr, nullptr);
  return out;
}

std::wstring selfExePath() {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(nullptr, buf.data(), static_cast<DWORD>(buf.size()));
    if (n == 0) return {};
    if (n < buf.size() - 1) {
      buf.resize(n);
      return buf;
    }
    buf.resize(buf.size() * 2);
  }
}

std::wstring parentDirOf(const std::wstring& path) {
  const size_t pos = path.find_last_of(L"\\/");
  if (pos == std::wstring::npos) return {};
  if (pos == 2 && path[1] == L':') {
    return path.substr(0, 3);
  }
  return path.substr(0, pos);
}

std::wstring readRegSz(HKEY root, const std::wstring& subkey, const wchar_t* name, REGSAM view) {
  HKEY key = nullptr;
  if (RegOpenKeyExW(root, subkey.c_str(), 0, KEY_QUERY_VALUE | view, &key) != ERROR_SUCCESS) {
    return {};
  }
  DWORD type = 0;
  DWORD bytes = 0;
  std::wstring out;
  if (RegQueryValueExW(key, name, nullptr, &type, nullptr, &bytes) == ERROR_SUCCESS &&
      (type == REG_SZ || type == REG_EXPAND_SZ) && bytes >= sizeof(wchar_t)) {
    out.resize(bytes / sizeof(wchar_t), L'\0');
    if (RegQueryValueExW(key, name, nullptr, &type, reinterpret_cast<BYTE*>(out.data()), &bytes) ==
        ERROR_SUCCESS) {
      while (!out.empty() && out.back() == L'\0') {
        out.pop_back();
      }
    } else {
      out.clear();
    }
  }
  RegCloseKey(key);
  return out;
}

std::wstring defaultInstallDir() {
  // Reuse the previously recorded InstallLocation so overwrite upgrades default to the
  // existing install folder (e.g. D:\Programs\ZheGuang) automatically.
  const std::wstring existing = normalizeWindowsPath(
      readRegSz(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"InstallLocation", KEY_WOW64_64KEY));
  if (!existing.empty() && !isProtectedInstallPath(existing)) {
    return existing;
  }
  std::wstring pf = knownFolderPath(FOLDERID_ProgramFilesX64);
  if (pf.empty()) {
    pf = knownFolderPath(FOLDERID_ProgramFiles);
  }
  if (pf.empty()) {
    pf = envVar(L"ProgramFiles");
  }
  if (pf.empty()) {
    pf = L"C:\\Program Files";
  }
  return normalizeWindowsPath(pf + L"\\ZheGuang");
}

std::wstring normalizeWindowsPath(const std::wstring& path) {
  std::wstring trimmed = stripQuotes(path);
  if (trimmed.empty()) return {};
  std::replace(trimmed.begin(), trimmed.end(), L'/', L'\\');
  if (isDriveAbsolute(trimmed)) {
    std::wstring buf(MAX_PATH, L'\0');
    DWORD needed = GetFullPathNameW(trimmed.c_str(), static_cast<DWORD>(buf.size()), buf.data(), nullptr);
    if (needed >= buf.size()) {
      buf.resize(needed + 1);
      needed = GetFullPathNameW(trimmed.c_str(), static_cast<DWORD>(buf.size()), buf.data(), nullptr);
    }
    if (needed > 0 && needed < buf.size()) {
      buf.resize(needed);
      trimmed = buf;
    }
  }
  while (trimmed.size() > 3 && trimmed.back() == L'\\') {
    trimmed.pop_back();
  }
  return trimmed;
}

SetupOptions parseSetupArgs(int argc,
                            const wchar_t* const* argv,
                            const std::wstring& fallbackDefaultDir) {
  SetupOptions opts;
  opts.installDir = fallbackDefaultDir;
  if (argv == nullptr || argc <= 1) {
    return opts;
  }
  for (int i = 1; i < argc; ++i) {
    if (argv[i] == nullptr) continue;
    const std::wstring arg = argv[i];
    if (_wcsicmp(arg.c_str(), L"/S") == 0 || _wcsicmp(arg.c_str(), L"--silent") == 0) {
      opts.silent = true;
      continue;
    }
    if (arg.size() >= 3 &&
        (arg[0] == L'/' || arg[0] == L'-') &&
        (arg[1] == L'D' || arg[1] == L'd') &&
        arg[2] == L'=') {
      std::wstring val = arg.substr(3);
      // Support unquoted /D=C:\Program Files\ZheGuang split by CommandLineToArgvW.
      if (val.find(L'"') == std::wstring::npos) {
        while (i + 1 < argc && argv[i + 1] != nullptr &&
               argv[i + 1][0] != L'/' && argv[i + 1][0] != L'-') {
          val.push_back(L' ');
          val.append(argv[++i]);
        }
      }
      val = normalizeWindowsPath(val);
      if (!val.empty()) {
        opts.installDir = val;
        opts.hasCustomDir = true;
      }
      continue;
    }
    if ((_wcsicmp(arg.c_str(), L"--dir") == 0 || _wcsicmp(arg.c_str(), L"-d") == 0) &&
        i + 1 < argc && argv[i + 1] != nullptr) {
      const std::wstring val = normalizeWindowsPath(argv[++i]);
      if (!val.empty()) {
        opts.installDir = val;
        opts.hasCustomDir = true;
      }
      continue;
    }
  }
  return opts;
}

SetupOptions parseSetupCommandLine(const wchar_t* cmdLine,
                                   const std::wstring& fallbackDefaultDir) {
  if (cmdLine == nullptr || *cmdLine == L'\0') {
    SetupOptions opts;
    opts.installDir = fallbackDefaultDir;
    return opts;
  }
  int argc = 0;
  LPWSTR* argv = CommandLineToArgvW(cmdLine, &argc);
  if (argv == nullptr) {
    SetupOptions opts;
    opts.installDir = fallbackDefaultDir;
    return opts;
  }
  SetupOptions opts = parseSetupArgs(argc, argv, fallbackDefaultDir);
  LocalFree(argv);
  return opts;
}

UninstallOptions parseUninstallArgs(int argc, const wchar_t* const* argv) {
  UninstallOptions opts;
  if (argv == nullptr || argc <= 1) {
    return opts;
  }
  for (int i = 1; i < argc; ++i) {
    if (argv[i] == nullptr) continue;
    const std::wstring arg = argv[i];
    if (_wcsicmp(arg.c_str(), L"/S") == 0 || _wcsicmp(arg.c_str(), L"--silent") == 0) {
      opts.silent = true;
    } else if (_wcsicmp(arg.c_str(), L"--cleanup") == 0 && i + 2 < argc &&
               argv[i + 1] != nullptr && argv[i + 2] != nullptr) {
      opts.cleanupMode = true;
      opts.cleanupDir = normalizeWindowsPath(argv[i + 1]);
      opts.cleanupParentPid = static_cast<uint32_t>(wcstoul(argv[i + 2], nullptr, 10));
      i += 2;
    }
  }
  return opts;
}

bool isProtectedInstallPath(const std::wstring& candidatePath,
                            const std::wstring& systemRootOverride,
                            const std::wstring& programFilesOverride,
                            const std::wstring& programFilesX86Override,
                            const std::wstring& appDataOverride) {
  const std::wstring norm = normalizeWindowsPath(candidatePath);
  if (norm.empty() || !isDriveAbsolute(norm)) {
    return true;
  }
  // Reject bare drive root like "C:\".
  if (norm.size() == 3 && norm[1] == L':' && norm[2] == L'\\') {
    return true;
  }
  // Reject invalid filename characters after drive prefix "X:\".
  for (size_t i = 3; i < norm.size(); ++i) {
    const wchar_t c = norm[i];
    if (c < 0x20 || c == L'<' || c == L'>' || c == L'"' || c == L'|' ||
        c == L'?' || c == L'*' || c == L':') {
      return true;
    }
  }

  const std::wstring lower = toLower(norm);
  const std::wstring sysRoot =
      !systemRootOverride.empty() ? systemRootOverride : windowsDir();
  if (pathEqualsOrChildOf(lower, sysRoot)) {
    return true;
  }

  const std::wstring pf64 =
      !programFilesOverride.empty() ? programFilesOverride : knownFolderPath(FOLDERID_ProgramFilesX64);
  const std::wstring pf =
      !programFilesOverride.empty() ? programFilesOverride : knownFolderPath(FOLDERID_ProgramFiles);
  const std::wstring pf86 =
      !programFilesX86Override.empty() ? programFilesX86Override : knownFolderPath(FOLDERID_ProgramFilesX86);
  if (pathEqualsExact(lower, pf64) || pathEqualsExact(lower, pf) ||
      pathEqualsExact(lower, pf86)) {
    return true;
  }

  const std::wstring appData =
      !appDataOverride.empty() ? appDataOverride : knownFolderPath(FOLDERID_RoamingAppData);
  if (!appData.empty()) {
    if (pathEqualsExact(lower, appData) ||
        pathEqualsOrChildOf(lower, appData + L"\\ZheGuang")) {
      return true;
    }
  }
  return false;
}

bool validateInstallDir(const std::wstring& candidatePath,
                        std::wstring& normalizedOut,
                        std::string& errOut) {
  normalizedOut = normalizeWindowsPath(candidatePath);
  if (normalizedOut.empty()) {
    errOut = "Install directory is empty";
    return false;
  }
  if (isProtectedInstallPath(normalizedOut)) {
    errOut = "Refusing protected or invalid install path: " + wideToUtf8(normalizedOut);
    return false;
  }
  if (!ensureDirectoryRecursive(normalizedOut, errOut)) {
    return false;
  }
  // Verify write permission with a temporary probe file.
  const std::wstring probe = normalizedOut + L"\\.zg_write_probe_" +
                             std::to_wstring(GetCurrentProcessId());
  HANDLE h = CreateFileW(probe.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS,
                         FILE_ATTRIBUTE_HIDDEN | FILE_FLAG_DELETE_ON_CLOSE, nullptr);
  if (h == INVALID_HANDLE_VALUE) {
    errOut = "Install directory is not writable (" + wideToUtf8(formatWinErr(GetLastError())) +
             "): " + wideToUtf8(normalizedOut);
    return false;
  }
  CloseHandle(h);
  return true;
}

bool isTargetZheGuangProcessName(std::wstring_view exeOrPath) {
  const size_t slash = exeOrPath.find_last_of(L"\\/");
  const std::wstring_view baseRaw =
      (slash == std::wstring_view::npos) ? exeOrPath : exeOrPath.substr(slash + 1);
  if (baseRaw.empty()) {
    return false;
  }
  const std::wstring base = toLower(baseRaw);
  static constexpr std::wstring_view kTargets[] = {
      L"zheguangserver.exe",
      L"zheguangclipboard.exe",
      L"zheguangsettings.exe",
      L"zheguang-sync.exe",
      L"zheguang-speech.exe",
  };
  for (std::wstring_view target : kTargets) {
    if (base == target) {
      return true;
    }
    constexpr std::wstring_view kOldMarker = L".old.";
    const size_t prefixLen = target.size() + kOldMarker.size();
    if (base.size() > prefixLen &&
        base.compare(0, target.size(), target) == 0 &&
        base.compare(target.size(), kOldMarker.size(), kOldMarker) == 0) {
      return true;
    }
  }
  return false;
}

bool isCurrentProcessElevated() {
  HANDLE token = nullptr;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) {
    return false;
  }
  TOKEN_ELEVATION elev{};
  DWORD len = sizeof(elev);
  const BOOL ok = GetTokenInformation(token, TokenElevation, &elev, sizeof(elev), &len);
  CloseHandle(token);
  return ok && elev.TokenIsElevated != 0;
}

bool stopZheGuangProcesses(uint32_t waitMs) {
  EnumWindows(closeTargetWindowsProc, 0);

  auto pids = findTargetProcessPids();
  if (pids.empty()) {
    return true;
  }

  std::vector<HANDLE> handles;
  handles.reserve(pids.size());
  for (DWORD pid : pids) {
    HANDLE h = OpenProcess(SYNCHRONIZE, FALSE, pid);
    if (h != nullptr) {
      handles.push_back(h);
    }
  }
  if (!handles.empty()) {
    const DWORD count = static_cast<DWORD>((std::min)(
        handles.size(), static_cast<size_t>(MAXIMUM_WAIT_OBJECTS)));
    WaitForMultipleObjects(count, handles.data(), TRUE, waitMs);
    for (HANDLE h : handles) {
      CloseHandle(h);
    }
  }

  // Force-terminate any stragglers (e.g. headless or hung processes).
  pids = findTargetProcessPids();
  for (DWORD pid : pids) {
    HANDLE h = OpenProcess(PROCESS_TERMINATE | SYNCHRONIZE, FALSE, pid);
    if (h != nullptr) {
      TerminateProcess(h, 1);
      WaitForSingleObject(h, 2000);
      CloseHandle(h);
    }
  }
  Sleep(100);
  return findTargetProcessPids().empty();
}

bool enablePrivilege(const wchar_t* privName) {
  HANDLE hToken = nullptr;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, &hToken)) {
    return false;
  }
  TOKEN_PRIVILEGES tp{};
  bool ok = false;
  if (LookupPrivilegeValueW(nullptr, privName, &tp.Privileges[0].Luid)) {
    tp.PrivilegeCount = 1;
    tp.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED;
    ok = AdjustTokenPrivileges(hToken, FALSE, &tp, sizeof(tp), nullptr, nullptr) != FALSE &&
         GetLastError() == ERROR_SUCCESS;
  }
  CloseHandle(hToken);
  return ok;
}

bool launchProcessMediumIL(const std::wstring& exePath,
                           const std::wstring& args,
                           const std::wstring& workDir) {
  DWORD sessionId = 0;
  if (!ProcessIdToSessionId(GetCurrentProcessId(), &sessionId) || sessionId == 0) {
    // Headless Session 0 (CI/SSH): never spawn interactive tray daemon here.
    return false;
  }
  if (GetFileAttributesW(exePath.c_str()) == INVALID_FILE_ATTRIBUTES) {
    return false;
  }

  HWND shellWnd = GetShellWindow();
  if (shellWnd == nullptr) {
    shellWnd = FindWindowW(L"Shell_TrayWnd", nullptr);
  }
  if (shellWnd == nullptr) {
    return false;
  }
  DWORD shellPid = 0;
  GetWindowThreadProcessId(shellWnd, &shellPid);
  if (shellPid == 0) {
    return false;
  }

  enablePrivilege(SE_IMPERSONATE_NAME);

  HANDLE hShellProc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, shellPid);
  if (hShellProc == nullptr) {
    return false;
  }
  HANDLE hShellToken = nullptr;
  const BOOL gotToken =
      OpenProcessToken(hShellProc, TOKEN_DUPLICATE | TOKEN_QUERY, &hShellToken);
  CloseHandle(hShellProc);
  if (!gotToken || hShellToken == nullptr) {
    return false;
  }

  HANDLE hPrimaryToken = nullptr;
  const BOOL dupOk = DuplicateTokenEx(
      hShellToken,
      TOKEN_ASSIGN_PRIMARY | TOKEN_DUPLICATE | TOKEN_QUERY | TOKEN_ADJUST_DEFAULT |
          TOKEN_ADJUST_SESSIONID,
      nullptr, SecurityImpersonation, TokenPrimary, &hPrimaryToken);
  CloseHandle(hShellToken);
  if (!dupOk || hPrimaryToken == nullptr) {
    return false;
  }

  std::wstring cmd = L"\"" + exePath + L"\"";
  if (!args.empty()) {
    cmd.push_back(L' ');
    cmd.append(args);
  }
  wchar_t desktop[] = L"winsta0\\default";
  STARTUPINFOW si{};
  si.cb = sizeof(si);
  si.lpDesktop = desktop;
  si.dwFlags = STARTF_USESHOWWINDOW;
  si.wShowWindow = SW_HIDE;
  PROCESS_INFORMATION pi{};
  const BOOL created = CreateProcessWithTokenW(
      hPrimaryToken, LOGON_WITH_PROFILE, exePath.c_str(), cmd.data(),
      0, nullptr, workDir.empty() ? nullptr : workDir.c_str(), &si, &pi);
  CloseHandle(hPrimaryToken);
  if (!created) {
    return false;
  }
  CloseHandle(pi.hThread);
  CloseHandle(pi.hProcess);
  return true;
}

bool installFileWithLockedFallback(const std::wstring& targetPath,
                                   const uint8_t* data,
                                   size_t size,
                                   bool* hadLockedOut,
                                   std::string& errOut) {
  const std::wstring parent = parentDirOf(targetPath);
  if (!parent.empty() && !ensureDirectoryRecursive(parent, errOut)) {
    return false;
  }

  auto writeNewFile = [&](const std::wstring& path) -> DWORD {
    SetFileAttributesW(path.c_str(), FILE_ATTRIBUTE_NORMAL);
    HANDLE h = CreateFileW(path.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, nullptr);
    if (h == INVALID_HANDLE_VALUE) {
      return GetLastError();
    }
    size_t writtenTotal = 0;
    while (writtenTotal < size) {
      const DWORD chunk = static_cast<DWORD>((std::min)(
          size - writtenTotal, static_cast<size_t>(1024u * 1024u)));
      DWORD written = 0;
      if (!WriteFile(h, data + writtenTotal, chunk, &written, nullptr) || written == 0) {
        const DWORD err = GetLastError();
        CloseHandle(h);
        return err ? err : ERROR_WRITE_FAULT;
      }
      writtenTotal += written;
    }
    CloseHandle(h);
    return ERROR_SUCCESS;
  };

  DWORD err = writeNewFile(targetPath);
  if (err == ERROR_SUCCESS) {
    return true;
  }

  if (err != ERROR_SHARING_VIOLATION && err != ERROR_ACCESS_DENIED &&
      err != ERROR_LOCK_VIOLATION) {
    errOut = "Failed writing " + wideToUtf8(targetPath) + ": " +
             wideToUtf8(formatWinErr(err));
    return false;
  }

  if (hadLockedOut) *hadLockedOut = true;

  // Rename loaded DLL / locked file out of the way on the same NTFS volume, then schedule reboot delete.
  const uint64_t seq = ++g_uniqueCounter;
  const std::wstring oldPath = targetPath + L".old." +
                               std::to_wstring(GetCurrentProcessId()) + L"." +
                               std::to_wstring(seq);
  if (MoveFileExW(targetPath.c_str(), oldPath.c_str(), MOVEFILE_REPLACE_EXISTING)) {
    // Best-effort schedule deletion of the renamed old binary on next reboot.
    MoveFileExW(oldPath.c_str(), nullptr, MOVEFILE_DELAY_UNTIL_REBOOT);
    // Try immediate delete just in case the handle was released in the meantime.
    DeleteFileW(oldPath.c_str());

    const DWORD errAfterMove = writeNewFile(targetPath);
    if (errAfterMove == ERROR_SUCCESS) {
      return true;
    }
    err = errAfterMove;
  }

  // Last-resort fallback: stage .new file and schedule atomic reboot replacement.
  const std::wstring newPath = targetPath + L".new." +
                               std::to_wstring(GetCurrentProcessId()) + L"." +
                               std::to_wstring(seq);
  const DWORD stageErr = writeNewFile(newPath);
  if (stageErr != ERROR_SUCCESS) {
    errOut = "Failed staging locked replacement for " + wideToUtf8(targetPath) +
             ": " + wideToUtf8(formatWinErr(stageErr));
    return false;
  }
  if (!MoveFileExW(newPath.c_str(), targetPath.c_str(),
                   MOVEFILE_DELAY_UNTIL_REBOOT | MOVEFILE_REPLACE_EXISTING)) {
    DeleteFileW(newPath.c_str());
    errOut = "Failed scheduling reboot replacement for " + wideToUtf8(targetPath) +
             ": " + wideToUtf8(formatWinErr(GetLastError()));
    return false;
  }
  return true;
}

bool deleteFileWithLockedFallback(const std::wstring& targetPath, bool* hadLockedOut) {
  if (GetFileAttributesW(targetPath.c_str()) == INVALID_FILE_ATTRIBUTES) {
    return true;
  }
  SetFileAttributesW(targetPath.c_str(), FILE_ATTRIBUTE_NORMAL);
  if (DeleteFileW(targetPath.c_str())) {
    return true;
  }
  const DWORD err = GetLastError();
  if (err == ERROR_FILE_NOT_FOUND || err == ERROR_PATH_NOT_FOUND) {
    return true;
  }
  if (hadLockedOut) *hadLockedOut = true;

  // Move locked DLL out of the install directory into %TEMP% on the same volume if possible,
  // then schedule MOVEFILE_DELAY_UNTIL_REBOOT so <installDir> has no locked residue.
  const uint64_t seq = ++g_uniqueCounter;
  const std::wstring stagedTemp = tempDir() + L"\\zg_del_" +
                                  std::to_wstring(GetCurrentProcessId()) + L"_" +
                                  std::to_wstring(seq) + L".tmp";
  if (MoveFileExW(targetPath.c_str(), stagedTemp.c_str(), MOVEFILE_REPLACE_EXISTING)) {
    MoveFileExW(stagedTemp.c_str(), nullptr, MOVEFILE_DELAY_UNTIL_REBOOT);
    return true;
  }

  MoveFileExW(targetPath.c_str(), nullptr, MOVEFILE_DELAY_UNTIL_REBOOT);
  return true;
}

void cleanupStaleOldFiles(const std::wstring& dir) {
  std::error_code ec;
  const std::filesystem::path root(dir);
  if (!std::filesystem::is_directory(root, ec)) {
    return;
  }
  for (std::filesystem::recursive_directory_iterator it(
           root, std::filesystem::directory_options::skip_permission_denied, ec);
       it != std::filesystem::recursive_directory_iterator(); it.increment(ec)) {
    if (ec) continue;
    if (!it->is_regular_file(ec)) continue;
    const std::wstring name = it->path().filename().wstring();
    if (name.find(L".old.") != std::wstring::npos ||
        name.find(L".new.") != std::wstring::npos) {
      DeleteFileW(it->path().c_str());
    }
  }
  // 清理旧版随包遗留的废弃语法模型文件（0.4.7 起改用 zh-moqi.gram）
  const std::filesystem::path sharedRoot = root / L"shared";
  for (const wchar_t* obsolete : {L"wanxiang-lts-2char.gram",
                                  L"wanxiang-lts-2char.LICENSE.txt",
                                  L"wanxiang-lts-2char.NOTICE.txt"}) {
    DeleteFileW((sharedRoot / obsolete).c_str());
  }
}

bool grantAppContainerReadExecute(const std::wstring& installDir, std::string& errOut) {
  wchar_t sysDir[MAX_PATH]{};
  const UINT n = GetSystemDirectoryW(sysDir, MAX_PATH);
  const std::wstring icaclsExe =
      (n > 0 && n < MAX_PATH ? std::wstring(sysDir) : L"C:\\Windows\\System32") +
      L"\\icacls.exe";
  // *S-1-15-2-1 = ALL APPLICATION PACKAGES, *S-1-5-32-545 = BUILTIN\Users
  const std::wstring args = L"\"" + installDir +
                            L"\" /grant \"*S-1-15-2-1:(OI)(CI)(RX)\" "
                            L"/grant \"*S-1-5-32-545:(OI)(CI)(RX)\" /T /C /Q";
  DWORD exitCode = 1;
  if (!runCommandSync(icaclsExe, args, 30000, &exitCode, &errOut)) {
    return false;
  }
  if (exitCode != 0) {
    errOut = "icacls exited with code " + std::to_string(exitCode);
    return false;
  }
  // Best-effort LPAC (*S-1-15-2-2 = ALL RESTRICTED APPLICATION PACKAGES) RX grant so
  // SearchHost/StartMenuExperienceHost/Edge can load ZheGuangTSF64.dll from custom paths.
  DWORD lpacExit = 0;
  const std::wstring lpacArgs = L"\"" + installDir +
                                L"\" /grant \"*S-1-15-2-2:(OI)(CI)(RX)\" /T /C /Q";
  runCommandSync(icaclsExe, lpacArgs, 30000, &lpacExit, nullptr);
  return true;
}

bool registerTsfDlls(const std::wstring& installDir, std::string& errOut) {
  const std::wstring win = windowsDir();
  const std::wstring regsvr64 = win + L"\\System32\\regsvr32.exe";
  const std::wstring regsvr32 = win + L"\\SysWOW64\\regsvr32.exe";
  const std::wstring dll64 = installDir + L"\\ZheGuangTSF64.dll";
  const std::wstring dll32 = installDir + L"\\ZheGuangTSF32.dll";

  if (GetFileAttributesW(dll64.c_str()) == INVALID_FILE_ATTRIBUTES) {
    errOut = "Missing ZheGuangTSF64.dll in " + wideToUtf8(installDir);
    return false;
  }
  if (GetFileAttributesW(dll32.c_str()) == INVALID_FILE_ATTRIBUTES) {
    errOut = "Missing ZheGuangTSF32.dll in " + wideToUtf8(installDir);
    return false;
  }

  // Register 32-bit WOW64 first, then 64-bit second so HKLM\...\CTF\TIP\...\IconFile
  // points to ZheGuangTSF64.dll (both DLLs embed zheguang.ico).
  DWORD exitCode = 1;
  if (!runCommandSync(regsvr32, L"/s \"" + dll32 + L"\"", 15000, &exitCode, &errOut) ||
      exitCode != 0) {
    if (errOut.empty()) {
      errOut = "32-bit regsvr32 failed with code " + std::to_string(exitCode);
    }
    return false;
  }
  if (!runCommandSync(regsvr64, L"/s \"" + dll64 + L"\"", 15000, &exitCode, &errOut) ||
      exitCode != 0) {
    if (errOut.empty()) {
      errOut = "64-bit regsvr32 failed with code " + std::to_string(exitCode);
    }
    return false;
  }
  return true;
}

bool unregisterTsfDlls(const std::wstring& installDir) {
  const std::wstring win = windowsDir();
  const std::wstring regsvr64 = win + L"\\System32\\regsvr32.exe";
  const std::wstring regsvr32 = win + L"\\SysWOW64\\regsvr32.exe";
  const std::wstring dll64 = installDir + L"\\ZheGuangTSF64.dll";
  const std::wstring dll32 = installDir + L"\\ZheGuangTSF32.dll";

  {
    using InstallLayoutOrTipFn = BOOL(WINAPI*)(LPCWSTR psz, DWORD dwFlags);
    constexpr DWORD kIlotUninstall = 0x00000001u;
    if (HMODULE hInput = LoadLibraryW(L"input.dll")) {
      auto fn = reinterpret_cast<InstallLayoutOrTipFn>(
          GetProcAddress(hInput, "InstallLayoutOrTip"));
      if (fn) {
        const std::wstring tipId = std::wstring(L"0804:") + kTsfClsid + kTsfProfileGuid;
        fn(tipId.c_str(), kIlotUninstall);
      }
      FreeLibrary(hInput);
    }
  }

  if (GetFileAttributesW(dll64.c_str()) != INVALID_FILE_ATTRIBUTES) {
    DWORD code = 0;
    runCommandSync(regsvr64, L"/u /s \"" + dll64 + L"\"", 15000, &code, nullptr);
  }
  if (GetFileAttributesW(dll32.c_str()) != INVALID_FILE_ATTRIBUTES) {
    DWORD code = 0;
    runCommandSync(regsvr32, L"/u /s \"" + dll32 + L"\"", 15000, &code, nullptr);
  }

  // Belt-and-suspenders: ensure both 64-bit and WOW64 32-bit TIP & CLSID keys are gone.
  const std::wstring tipKey = std::wstring(L"SOFTWARE\\Microsoft\\CTF\\TIP\\") + kTsfClsid;
  const std::wstring tipWowKey =
      std::wstring(L"SOFTWARE\\WOW6432Node\\Microsoft\\CTF\\TIP\\") + kTsfClsid;
  const std::wstring clsidKey = std::wstring(L"CLSID\\") + kTsfClsid;
  const std::wstring clsidWowKey = std::wstring(L"WOW6432Node\\CLSID\\") + kTsfClsid;
  const std::wstring classesClsid =
      std::wstring(L"SOFTWARE\\Classes\\CLSID\\") + kTsfClsid;
  const std::wstring classesClsidWow =
      std::wstring(L"SOFTWARE\\Classes\\WOW6432Node\\CLSID\\") + kTsfClsid;
  const std::wstring hkcuClassesClsid =
      std::wstring(L"Software\\Classes\\CLSID\\") + kTsfClsid;
  const std::wstring hkcuClassesClsidWow =
      std::wstring(L"Software\\Classes\\WOW6432Node\\CLSID\\") + kTsfClsid;

  deleteRegistryTreeView(HKEY_LOCAL_MACHINE, tipKey, KEY_WOW64_64KEY);
  deleteRegistryTreeView(HKEY_LOCAL_MACHINE, tipKey, KEY_WOW64_32KEY);
  deleteRegistryTreeView(HKEY_LOCAL_MACHINE, tipWowKey, KEY_WOW64_64KEY);

  deleteRegistryTreeView(HKEY_CLASSES_ROOT, clsidKey, KEY_WOW64_64KEY);
  deleteRegistryTreeView(HKEY_CLASSES_ROOT, clsidKey, KEY_WOW64_32KEY);
  deleteRegistryTreeView(HKEY_CLASSES_ROOT, clsidWowKey, KEY_WOW64_64KEY);

  deleteRegistryTreeView(HKEY_LOCAL_MACHINE, classesClsid, KEY_WOW64_64KEY);
  deleteRegistryTreeView(HKEY_LOCAL_MACHINE, classesClsidWow, KEY_WOW64_64KEY);
  deleteRegistryTreeView(HKEY_CURRENT_USER, hkcuClassesClsid, KEY_WOW64_64KEY);
  deleteRegistryTreeView(HKEY_CURRENT_USER, hkcuClassesClsidWow, KEY_WOW64_64KEY);
  return true;
}

bool writeInstallRegistryEntries(const std::wstring& installDir,
                                 bool enableAutostart,
                                 uint64_t totalBytes,
                                 std::string& errOut) {
  if (enableAutostart) {
    const std::wstring serverCmd = L"\"" + installDir + L"\\ZheGuangServer.exe\"";
    if (!setRegSz(HKEY_LOCAL_MACHINE, kRunRegKey, kRunValueName, serverCmd)) {
      errOut = "Failed writing HKLM Run autostart entry";
      return false;
    }
  } else {
    deleteRegValue(HKEY_LOCAL_MACHINE, kRunRegKey, kRunValueName, KEY_WOW64_64KEY);
    deleteRegValue(HKEY_CURRENT_USER, kRunRegKey, kRunValueName, KEY_WOW64_64KEY);
  }

  const std::wstring uninstExe = installDir + L"\\Uninstall.exe";
  const std::wstring settingsExe = installDir + L"\\ZheGuangSettings.exe";
  const DWORD sizeKb = static_cast<DWORD>((totalBytes + 1023ull) / 1024ull);

  bool ok = true;
  ok = ok && setRegSz(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"DisplayName", kAppDisplayName);
  ok = ok && setRegSz(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"DisplayVersion", kAppVersion);
  ok = ok && setRegSz(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"Publisher", kPublisher);
  ok = ok && setRegSz(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"InstallLocation", installDir);
  ok = ok && setRegSz(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"UninstallString",
                      L"\"" + uninstExe + L"\"");
  ok = ok && setRegSz(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"QuietUninstallString",
                      L"\"" + uninstExe + L"\" /S");
  ok = ok && setRegSz(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"DisplayIcon",
                      L"\"" + settingsExe + L"\",0");
  ok = ok && setRegDword(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"NoModify", 1);
  ok = ok && setRegDword(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"NoRepair", 1);
  ok = ok && setRegDword(HKEY_LOCAL_MACHINE, kUninstallRegKey, L"EstimatedSize", sizeKb);
  if (!ok) {
    errOut = "Failed writing Add/Remove Programs registry entries";
    return false;
  }
  return true;
}

void removeInstallRegistryEntries() {
  deleteRegValue(HKEY_LOCAL_MACHINE, kRunRegKey, kRunValueName, KEY_WOW64_64KEY);
  deleteRegValue(HKEY_LOCAL_MACHINE, kRunRegKey, kRunValueName, KEY_WOW64_32KEY);
  deleteRegValue(HKEY_CURRENT_USER, kRunRegKey, kRunValueName, KEY_WOW64_64KEY);
  deleteRegistryTreeView(HKEY_LOCAL_MACHINE, kUninstallRegKey, KEY_WOW64_64KEY);
  deleteRegistryTreeView(HKEY_LOCAL_MACHINE, kUninstallRegKey, KEY_WOW64_32KEY);
}

void createStartMenuShortcut(const std::wstring& installDir) {
  const std::wstring programsDir = knownFolderPath(FOLDERID_CommonPrograms);
  if (programsDir.empty()) return;
  const std::wstring folder = programsDir + L"\\" + kAppDisplayName;
  std::string unusedErr;
  if (!ensureDirectoryRecursive(folder, unusedErr)) return;

  const HRESULT coHr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
  IShellLinkW* link = nullptr;
  if (SUCCEEDED(CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER,
                                 IID_PPV_ARGS(&link))) &&
      link != nullptr) {
    const std::wstring target = installDir + L"\\ZheGuangSettings.exe";
    link->SetPath(target.c_str());
    link->SetWorkingDirectory(installDir.c_str());
    link->SetDescription(L"\u6662\u73d6\u8f93\u5165\u6cd5\u8bbe\u7f6e");
    IPersistFile* pf = nullptr;
    if (SUCCEEDED(link->QueryInterface(IID_PPV_ARGS(&pf))) && pf != nullptr) {
      const std::wstring lnkPath =
          folder + L"\\\u6662\u73d6\u8bbe\u7f6e.lnk";  // 晢珖设置.lnk
      pf->Save(lnkPath.c_str(), TRUE);
      pf->Release();
    }
    link->Release();
  }
  if (SUCCEEDED(coHr)) {
    CoUninitialize();
  }
}

void removeStartMenuShortcut() {
  const std::wstring programsDir = knownFolderPath(FOLDERID_CommonPrograms);
  if (programsDir.empty()) return;
  const std::wstring folder = programsDir + L"\\" + kAppDisplayName;
  std::error_code ec;
  std::filesystem::remove_all(std::filesystem::path(folder), ec);
}

bool runInstallPipeline(const SetupOptions& opts,
                        const std::wstring& setupExePath,
                        const InstallProgressCallback& onProgress,
                        bool* rebootRecommendedOut,
                        std::string& errOut) {
  auto report = [&](int pct, const std::wstring& msg) {
    if (onProgress) onProgress(pct, msg);
  };
  if (rebootRecommendedOut) *rebootRecommendedOut = false;

  if (!isCurrentProcessElevated()) {
    errOut = "Administrator privileges are required to install ZheGuang IME";
    return false;
  }

  std::wstring targetDir;
  if (!validateInstallDir(opts.installDir, targetDir, errOut)) {
    return false;
  }

  report(10, L"\u6b63\u5728\u505c\u6b62\u8fd0\u884c\u4e2d\u7684\u670d\u52a1...");
  stopZheGuangProcesses(2500);
  cleanupStaleOldFiles(targetDir);

  report(18, L"\u6b63\u5728\u89e3\u538b\u5b89\u88c5\u6587\u4ef6...");
  uint64_t totalExtractedBytes = 0;
  bool hadLocked = false;
  const bool extracted = extractArchiveFromFile(
      std::filesystem::path(setupExePath), targetDir,
      [&](const std::wstring& fullTargetPath, const uint8_t* data, size_t size,
          std::string& writeErr) -> bool {
        totalExtractedBytes += size;
        return installFileWithLockedFallback(fullTargetPath, data, size, &hadLocked,
                                             writeErr);
      },
      [&](size_t done, size_t total, const std::string&) -> bool {
        if (total > 0) {
          const int pct = 18 + static_cast<int>((done * 57) / total);
          report(pct, L"\u6b63\u5728\u89e3\u538b\u5b89\u88c5\u6587\u4ef6 (" +
                          std::to_wstring(done) + L"/" + std::to_wstring(total) + L")...");
        }
        return true;
      },
      &errOut);
  if (!extracted) {
    return false;
  }
  if (rebootRecommendedOut) *rebootRecommendedOut = hadLocked;

  report(80, L"\u6b63\u5728\u914d\u7f6e\u76ee\u5f55\u8bbf\u95ee\u6743\u9650...");
  if (!grantAppContainerReadExecute(targetDir, errOut)) {
    return false;
  }

  report(88, L"\u6b63\u5728\u6ce8\u518c TSF \u8f93\u5165\u6cd5\u670d\u52a1...");
  if (!registerTsfDlls(targetDir, errOut)) {
    return false;
  }

  report(94, L"\u6b63\u5728\u5199\u5165\u542f\u52a8\u9879\u4e0e\u5378\u8f7d\u4fe1\u606f...");
  if (!writeInstallRegistryEntries(targetDir, opts.autostart, totalExtractedBytes, errOut)) {
    return false;
  }
  createStartMenuShortcut(targetDir);

  report(98, L"\u6b63\u5728\u542f\u52a8\u540e\u53f0\u670d\u52a1...");
  // Re-stop any server/helper auto-respawned by an active TSF host during extraction
  // (including processes whose image was renamed to *.old.<pid>.<seq>) and clean up
  // their stale .old.* files so the freshly installed ZheGuangServer.exe takes over.
  stopZheGuangProcesses(2500);
  cleanupStaleOldFiles(targetDir);
  // Pass --enable-tip so Medium-IL interactive user profile also runs InstallLayoutOrTip
  // even when setup was elevated under a separate administrator account.
  launchProcessMediumIL(targetDir + L"\\ZheGuangServer.exe", L"--enable-tip", targetDir);

  report(100, L"\u5b89\u88c5\u5b8c\u6210");
  return true;
}

bool runUninstallPipeline(const std::wstring& installDir,
                          bool* rebootRecommendedOut,
                          std::string& errOut) {
  if (rebootRecommendedOut) *rebootRecommendedOut = false;
  if (!isCurrentProcessElevated()) {
    errOut = "Administrator privileges are required to uninstall ZheGuang IME";
    return false;
  }
  const std::wstring normDir = normalizeWindowsPath(installDir);
  if (normDir.empty() || isProtectedInstallPath(normDir)) {
    errOut = "Refusing uninstall in protected or invalid directory: " + wideToUtf8(normDir);
    return false;
  }

  stopZheGuangProcesses(2500);
  unregisterTsfDlls(normDir);
  removeInstallRegistryEntries();
  removeStartMenuShortcut();

  // Delete all files & subdirectories except Uninstall.exe itself (which self-deletes).
  const std::wstring selfPathLower = toLower(normalizeWindowsPath(selfExePath()));
  bool hadLocked = false;

  std::error_code ec;
  std::vector<std::wstring> filesToDelete;
  std::vector<std::wstring> dirsToRemove;
  const std::filesystem::path root(normDir);
  if (std::filesystem::is_directory(root, ec)) {
    for (std::filesystem::recursive_directory_iterator it(
             root, std::filesystem::directory_options::skip_permission_denied, ec);
         it != std::filesystem::recursive_directory_iterator(); it.increment(ec)) {
      if (ec) continue;
      const std::wstring itemPath = normalizeWindowsPath(it->path().wstring());
      if (it->is_directory(ec)) {
        dirsToRemove.push_back(itemPath);
      } else {
        if (toLower(itemPath) != selfPathLower) {
          filesToDelete.push_back(itemPath);
        }
      }
    }
  }

  for (const auto& f : filesToDelete) {
    deleteFileWithLockedFallback(f, &hadLocked);
  }
  // Remove deepest directories first.
  std::sort(dirsToRemove.begin(), dirsToRemove.end(),
            [](const std::wstring& a, const std::wstring& b) { return a.size() > b.size(); });
  for (const auto& d : dirsToRemove) {
    RemoveDirectoryW(d.c_str());
  }

  if (rebootRecommendedOut) *rebootRecommendedOut = hadLocked;
  return true;
}

bool spawnSelfCleanupHelper(const std::wstring& uninstallExePath,
                            const std::wstring& installDir) {
  if (uninstallExePath.empty() || installDir.empty()) return false;
  const std::wstring helperPath =
      tempDir() + L"\\ZheGuangUninstallCleanup_" +
      std::to_wstring(GetCurrentProcessId()) + L".exe";
  if (!CopyFileW(uninstallExePath.c_str(), helperPath.c_str(), FALSE)) {
    return false;
  }
  std::wstring cmd = L"\"" + helperPath + L"\" --cleanup \"" + installDir + L"\" " +
                     std::to_wstring(GetCurrentProcessId());
  STARTUPINFOW si{};
  si.cb = sizeof(si);
  si.dwFlags = STARTF_USESHOWWINDOW;
  si.wShowWindow = SW_HIDE;
  PROCESS_INFORMATION pi{};
  const BOOL ok = CreateProcessW(helperPath.c_str(), cmd.data(), nullptr, nullptr, FALSE,
                                 DETACHED_PROCESS | CREATE_NO_WINDOW, nullptr,
                                 tempDir().c_str(), &si, &pi);
  if (!ok) {
    DeleteFileW(helperPath.c_str());
    return false;
  }
  CloseHandle(pi.hThread);
  CloseHandle(pi.hProcess);
  return true;
}

int runSelfCleanupMode(const std::wstring& installDir, uint32_t parentPid) {
  if (parentPid != 0) {
    HANDLE hParent = OpenProcess(SYNCHRONIZE, FALSE, parentPid);
    if (hParent != nullptr) {
      WaitForSingleObject(hParent, 5000);
      CloseHandle(hParent);
    }
  }

  const std::wstring normDir = normalizeWindowsPath(installDir);
  if (!normDir.empty() && !isProtectedInstallPath(normDir)) {
    const std::wstring origUninst = normDir + L"\\Uninstall.exe";
    for (int attempt = 0; attempt < 20; ++attempt) {
      if (GetFileAttributesW(origUninst.c_str()) == INVALID_FILE_ATTRIBUTES) {
        break;
      }
      SetFileAttributesW(origUninst.c_str(), FILE_ATTRIBUTE_NORMAL);
      if (DeleteFileW(origUninst.c_str())) {
        break;
      }
      Sleep(50);
    }
    if (GetFileAttributesW(origUninst.c_str()) != INVALID_FILE_ATTRIBUTES) {
      bool unusedLocked = false;
      deleteFileWithLockedFallback(origUninst, &unusedLocked);
    }
    RemoveDirectoryW(normDir.c_str());
  }

  // Delete our own temporary helper copy in %TEMP% after exit.
  const std::wstring me = selfExePath();
  if (!me.empty()) {
    const std::wstring win = windowsDir();
    const std::wstring cmdExe = win + L"\\System32\\cmd.exe";
    std::wstring cmdArgs = L"\"" + cmdExe + L"\" /c ping -n 2 127.0.0.1 >nul & del /f /q \"" +
                           me + L"\"";
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESHOWWINDOW;
    si.wShowWindow = SW_HIDE;
    PROCESS_INFORMATION pi{};
    if (CreateProcessW(cmdExe.c_str(), cmdArgs.data(), nullptr, nullptr, FALSE,
                       DETACHED_PROCESS | CREATE_NO_WINDOW, nullptr,
                       tempDir().c_str(), &si, &pi)) {
      CloseHandle(pi.hThread);
      CloseHandle(pi.hProcess);
    }
  }
  return 0;
}

}  // namespace zg::installer
