// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Core Windows installer & uninstaller operations (CLI parsing, protected-path
// validation, locked-DLL replacement/deletion, ACLs, dual-arch TSF COM
// registration, autostart/ARP registry, and medium-IL server launch).

#ifndef ZG_WINDOWS_INSTALLER_INSTALLER_OPS_H_
#define ZG_WINDOWS_INSTALLER_INSTALLER_OPS_H_

#include <cstdint>
#include <functional>
#include <string>
#include <string_view>

namespace zg::installer {

inline constexpr wchar_t kTsfClsid[] = L"{77C8A9E0-5E1B-4D4A-9B01-770000000001}";
inline constexpr wchar_t kTsfProfileGuid[] = L"{77C8A9E0-5E1B-4D4A-9B01-770000000002}";
inline constexpr wchar_t kAppDisplayName[] = L"\u6662\u73d6\u8f93\u5165\u6cd5";  // 晢珖输入法
#ifdef ZG_APP_VERSION_WIDE
inline constexpr wchar_t kAppVersion[] = ZG_APP_VERSION_WIDE;
#else
inline constexpr wchar_t kAppVersion[] = L"0.2.0-beta.1";
#endif
inline constexpr wchar_t kPublisher[] = L"7yunluo";
inline constexpr wchar_t kUninstallRegKey[] =
    L"Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\ZheGuangIME";
inline constexpr wchar_t kRunRegKey[] =
    L"Software\\Microsoft\\Windows\\CurrentVersion\\Run";
inline constexpr wchar_t kRunValueName[] = L"ZheGuangServer";

struct SetupOptions {
  bool silent = false;
  bool hasCustomDir = false;
  bool autostart = true;
  std::wstring installDir;
};

struct UninstallOptions {
  bool silent = false;
  bool cleanupMode = false;
  std::wstring cleanupDir;
  uint32_t cleanupParentPid = 0;
};

using InstallProgressCallback =
    std::function<void(int percent, const std::wstring& statusText)>;

// String & path helpers.
std::wstring utf8ToWide(std::string_view utf8);
std::string wideToUtf8(std::wstring_view wide);
std::wstring selfExePath();
std::wstring parentDirOf(const std::wstring& path);
std::wstring defaultInstallDir();
std::wstring normalizeWindowsPath(const std::wstring& path);

// CLI parsing.
SetupOptions parseSetupArgs(int argc,
                            const wchar_t* const* argv,
                            const std::wstring& fallbackDefaultDir);
SetupOptions parseSetupCommandLine(const wchar_t* cmdLine,
                                   const std::wstring& fallbackDefaultDir);
UninstallOptions parseUninstallArgs(int argc, const wchar_t* const* argv);

// Safety validation: rejects relative paths, drive roots, %SystemRoot% / System32,
// bare %ProgramFiles% roots, and %APPDATA% user directories.
bool isProtectedInstallPath(const std::wstring& candidatePath,
                            const std::wstring& systemRootOverride = L"",
                            const std::wstring& programFilesOverride = L"",
                            const std::wstring& programFilesX86Override = L"",
                            const std::wstring& appDataOverride = L"");

bool validateInstallDir(const std::wstring& candidatePath,
                        std::wstring& normalizedOut,
                        std::string& errOut);

// Process & elevation helpers.
bool isTargetZheGuangProcessName(std::wstring_view exeOrPath);
bool isCurrentProcessElevated();
bool stopZheGuangProcesses(uint32_t waitMs = 2500);
bool launchProcessMediumIL(const std::wstring& exePath,
                           const std::wstring& args,
                           const std::wstring& workDir);

// Locked-file handling (for DLLs held open by Notepad / Edge / tsf_host).
bool installFileWithLockedFallback(const std::wstring& targetPath,
                                   const uint8_t* data,
                                   size_t size,
                                   bool* hadLockedOut,
                                   std::string& errOut);
bool deleteFileWithLockedFallback(const std::wstring& targetPath, bool* hadLockedOut);
void cleanupStaleOldFiles(const std::wstring& dir);

// Recursive NTFS RX ACLs for BUILTIN\Users (S-1-5-32-545) and ALL APPLICATION PACKAGES (S-1-15-2-1).
bool grantAppContainerReadExecute(const std::wstring& installDir, std::string& errOut);

// Dual-arch COM/TSF registration & unregistration.
bool registerTsfDlls(const std::wstring& installDir, std::string& errOut);
bool unregisterTsfDlls(const std::wstring& installDir);

// Run & Add/Remove Programs registry & Start Menu shortcut.
bool writeInstallRegistryEntries(const std::wstring& installDir,
                                 bool enableAutostart,
                                 uint64_t totalBytes,
                                 std::string& errOut);
void removeInstallRegistryEntries();
void createStartMenuShortcut(const std::wstring& installDir);
void removeStartMenuShortcut();

// Full install & uninstall pipelines.
bool runInstallPipeline(const SetupOptions& opts,
                        const std::wstring& setupExePath,
                        const InstallProgressCallback& onProgress,
                        bool* rebootRecommendedOut,
                        std::string& errOut);

bool runUninstallPipeline(const std::wstring& installDir,
                          bool* rebootRecommendedOut,
                          std::string& errOut);

// Self-delete helper spawned into %TEMP% during Uninstall.exe exit.
bool spawnSelfCleanupHelper(const std::wstring& uninstallExePath,
                            const std::wstring& installDir);
int runSelfCleanupMode(const std::wstring& installDir, uint32_t parentPid);

}  // namespace zg::installer

#endif  // ZG_WINDOWS_INSTALLER_INSTALLER_OPS_H_
