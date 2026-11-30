// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Uninstall.exe entry point:
//   - /S: silent uninstall (stops services, unregisters x64/x86 COM+TSF, cleans
//         registry, removes installed binaries while preserving %APPDATA%\ZheGuang,
//         schedules locked-DLL reboot deletion, and self-cleans Uninstall.exe).
//   - --cleanup <dir> <pid>: internal temp-helper mode for deleting Uninstall.exe.

#include "installer_ops.h"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shellapi.h>

#include <cstdio>
#include <string>

int WINAPI WinMain(HINSTANCE, HINSTANCE, LPSTR, int) {
  int argc = 0;
  LPWSTR* argv = CommandLineToArgvW(GetCommandLineW(), &argc);
  const zg::installer::UninstallOptions opts =
      zg::installer::parseUninstallArgs(argc, argv);
  if (argv != nullptr) {
    LocalFree(argv);
  }

  if (opts.cleanupMode) {
    return zg::installer::runSelfCleanupMode(opts.cleanupDir, opts.cleanupParentPid);
  }

  const std::wstring selfPath = zg::installer::selfExePath();
  const std::wstring installDir = zg::installer::parentDirOf(selfPath);

  if (!opts.silent) {
    const std::wstring prompt =
        L"\u786e\u5b9a\u8981\u5378\u8f7d \u6662\u73d6\u8f93\u5165\u6cd5 \u5417\uff1f\n"
        L"\u60a8\u7684\u4e2a\u4eba\u8bcd\u5e93\u4e0e\u914d\u7f6e\uff08%APPDATA%\\ZheGuang\uff09\u5c06\u4f1a\u4fdd\u7559\u3002";
    const int choice = MessageBoxW(
        nullptr, prompt.c_str(),
        L"\u5378\u8f7d \u6662\u73d6\u8f93\u5165\u6cd5",
        MB_YESNO | MB_ICONQUESTION);
    if (choice != IDYES) {
      return 0;
    }
  }

  bool rebootRecommended = false;
  std::string errOut;
  if (!zg::installer::runUninstallPipeline(installDir, &rebootRecommended, errOut)) {
    if (!opts.silent) {
      const std::wstring werr = zg::installer::utf8ToWide(errOut);
      MessageBoxW(nullptr, werr.c_str(),
                  L"\u5378\u8f7d\u5931\u8d25", MB_OK | MB_ICONERROR);
    } else if (AttachConsole(ATTACH_PARENT_PROCESS)) {
      FILE* f = nullptr;
      freopen_s(&f, "CONOUT$", "w", stderr);
      std::fprintf(stderr, "Uninstall failed: %s\n", errOut.c_str());
    }
    return 1;
  }

  zg::installer::spawnSelfCleanupHelper(selfPath, installDir);

  if (!opts.silent) {
    const std::wstring doneMsg =
        rebootRecommended
            ? L"\u6662\u73d6\u8f93\u5165\u6cd5\u5df2\u5378\u8f7d\u5b8c\u6210\u3002\n"
              L"\u90e8\u5206\u6b63\u5728\u4f7f\u7528\u7684\u6a21\u5757\u5c06\u5728\u91cd\u542f\u540e\u6e05\u7406\u3002"
            : L"\u6662\u73d6\u8f93\u5165\u6cd5\u5df2\u5378\u8f7d\u5b8c\u6210\u3002";
    MessageBoxW(nullptr, doneMsg.c_str(),
                L"\u5378\u8f7d \u6662\u73d6\u8f93\u5165\u6cd5",
                MB_OK | MB_ICONINFORMATION);
  }
  return 0;
}
