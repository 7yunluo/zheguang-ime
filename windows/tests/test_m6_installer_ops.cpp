// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "archive_codec.h"
#include "installer_ops.h"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <map>
#include <string>
#include <vector>

#define ZG_CHECK(expr)                                                     \
  do {                                                                     \
    if (!(expr)) {                                                         \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr); \
      std::exit(1);                                                        \
    }                                                                      \
  } while (0)

namespace {

using namespace zg::installer;

struct TempDirGuard {
  std::filesystem::path dir;
  explicit TempDirGuard(const std::wstring& suffix) {
    wchar_t tmp[MAX_PATH + 1]{};
    GetTempPathW(MAX_PATH + 1, tmp);
    dir = std::filesystem::path(tmp) /
          (L"zg_inst_test_" + std::to_wstring(GetCurrentProcessId()) + L"_" + suffix);
    std::error_code ec;
    std::filesystem::remove_all(dir, ec);
    std::filesystem::create_directories(dir, ec);
  }
  ~TempDirGuard() {
    std::error_code ec;
    std::filesystem::remove_all(dir, ec);
  }
};

void testCliParsing() {
  {
    const wchar_t* argv[] = {L"ZheGuangSetup.exe", L"/S"};
    const SetupOptions o = parseSetupArgs(2, argv, L"C:\\Program Files\\ZheGuang");
    ZG_CHECK(o.silent);
    ZG_CHECK(!o.hasCustomDir);
    ZG_CHECK(o.installDir == L"C:\\Program Files\\ZheGuang");
  }
  {
    const wchar_t* argv[] = {
        L"ZheGuangSetup.exe", L"/s",
        L"/D=C:\\Windows\\System32\\ZheGuangForbidden"};
    const SetupOptions o = parseSetupArgs(3, argv, L"C:\\Program Files\\ZheGuang");
    ZG_CHECK(o.silent);
    ZG_CHECK(o.hasCustomDir);
    ZG_CHECK(o.installDir == L"C:\\Windows\\System32\\ZheGuangForbidden");
  }
  {
    const wchar_t* argv[] = {
        L"ZheGuangSetup.exe", L"/D=\"D:\\Apps\\Zhe Guang\\\"", L"/S"};
    const SetupOptions o = parseSetupArgs(3, argv, L"C:\\Program Files\\ZheGuang");
    ZG_CHECK(o.silent);
    ZG_CHECK(o.hasCustomDir);
    ZG_CHECK(o.installDir == L"D:\\Apps\\Zhe Guang");
  }
  {
    const SetupOptions o = parseSetupCommandLine(
        L"\"ZheGuangSetup.exe\" /S /D=D:\\Custom Folder\\ZheGuang\\",
        L"C:\\Program Files\\ZheGuang");
    ZG_CHECK(o.silent);
    ZG_CHECK(o.hasCustomDir);
    ZG_CHECK(o.installDir == L"D:\\Custom Folder\\ZheGuang");
  }
  {
    const wchar_t* argv[] = {L"Uninstall.exe", L"/s"};
    const UninstallOptions u = parseUninstallArgs(2, argv);
    ZG_CHECK(u.silent);
    ZG_CHECK(!u.cleanupMode);
  }
  {
    const wchar_t* argv[] = {L"Uninstall.exe", L"--cleanup", L"C:\\Program Files\\ZheGuang", L"4242"};
    const UninstallOptions u = parseUninstallArgs(4, argv);
    ZG_CHECK(u.cleanupMode);
    ZG_CHECK(u.cleanupDir == L"C:\\Program Files\\ZheGuang");
    ZG_CHECK(u.cleanupParentPid == 4242u);
  }
}

void testProtectedPaths() {
  const std::wstring sysRoot = L"C:\\Windows";
  const std::wstring pf64 = L"C:\\Program Files";
  const std::wstring pf86 = L"C:\\Program Files (x86)";
  const std::wstring appData = L"C:\\Users\\dev\\AppData\\Roaming";

  ZG_CHECK(isProtectedInstallPath(L"", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"relative\\dir", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"C:\\", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"C:\\Windows", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"C:\\Windows\\System32\\ZheGuangForbidden", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"c:/windows/syswow64/foo", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"C:\\Program Files", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"C:\\Program Files (x86)", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"C:\\Users\\dev\\AppData\\Roaming", sysRoot, pf64, pf86, appData));
  ZG_CHECK(isProtectedInstallPath(L"C:\\Users\\dev\\AppData\\Roaming\\ZheGuang", sysRoot, pf64, pf86, appData));

  ZG_CHECK(!isProtectedInstallPath(L"C:\\Program Files\\ZheGuang", sysRoot, pf64, pf86, appData));
  ZG_CHECK(!isProtectedInstallPath(L"D:\\IME\\ZheGuang", sysRoot, pf64, pf86, appData));

  std::wstring normOut;
  std::string errOut;
  ZG_CHECK(!validateInstallDir(L"C:\\Windows\\System32\\ZheGuangForbidden", normOut, errOut));
  ZG_CHECK(!errOut.empty());
}

void testArchivePathSafety() {
  std::string norm;
  ZG_CHECK(isSafeArchiveRelativePath("ZheGuangServer.exe", norm) &&
           norm == "ZheGuangServer.exe");
  ZG_CHECK(isSafeArchiveRelativePath("shared/opencc/t2s.json", norm) &&
           norm == "shared\\opencc\\t2s.json");

  ZG_CHECK(!isSafeArchiveRelativePath("", norm));
  ZG_CHECK(!isSafeArchiveRelativePath("/etc/passwd", norm));
  ZG_CHECK(!isSafeArchiveRelativePath("\\Windows\\System32\\a.dll", norm));
  ZG_CHECK(!isSafeArchiveRelativePath("C:\\evil.txt", norm));
  ZG_CHECK(!isSafeArchiveRelativePath("../evil.txt", norm));
  ZG_CHECK(!isSafeArchiveRelativePath("shared/../../evil.txt", norm));
  ZG_CHECK(!isSafeArchiveRelativePath("shared//default.yaml", norm));
}

void testArchivePackAndUnpack() {
  TempDirGuard tmp(L"archive");
  const std::filesystem::path stubPath = tmp.dir / "stub.exe";
  const std::filesystem::path packedPath = tmp.dir / "ZheGuangSetup.exe";
  const std::filesystem::path extractDir = tmp.dir / "out";

  // Write dummy PE-like stub header bytes.
  {
    std::ofstream stubOut(stubPath, std::ios::binary);
    const std::string stubBytes = "MZ_DUMMY_STUB_BINARY_0123456789";
    stubOut.write(stubBytes.data(), static_cast<std::streamsize>(stubBytes.size()));
    ZG_CHECK(stubOut.good());
  }

  std::vector<uint8_t> binaryBlob(131072);
  for (size_t i = 0; i < binaryBlob.size(); ++i) {
    binaryBlob[i] = static_cast<uint8_t>((i * 131u + 17u) & 0xFFu);
  }
  const std::vector<ArchiveEntry> entries = {
      {"ZheGuangServer.exe", binaryBlob},
      {"shared/default.yaml", {'c', 'o', 'n', 'f', 'i', 'g', '\n'}},
      {"data/empty.txt", {}},
  };

  std::vector<uint8_t> compressed;
  std::string err;
  ZG_CHECK(packEntriesToCompressed(entries, compressed, &err));
  ZG_CHECK(!compressed.empty());
  ZG_CHECK(appendTrailerToStub(stubPath, compressed, packedPath, &err));

  uint64_t offset = 0;
  uint64_t size = 0;
  uint32_t crc = 0;
  ZG_CHECK(readTrailerHeader(packedPath, offset, size, crc, &err));
  ZG_CHECK(offset == 31u);
  ZG_CHECK(size == compressed.size());
  ZG_CHECK(crc == computeCrc32(compressed.data(), compressed.size()));

  std::map<std::wstring, std::vector<uint8_t>> written;
  size_t progressCalls = 0;
  const bool ok = extractArchiveFromFile(
      packedPath, extractDir.wstring(),
      [&](const std::wstring& fullPath, const uint8_t* data, size_t len, std::string&) {
        std::vector<uint8_t> copy;
        if (data && len > 0) copy.assign(data, data + len);
        written[fullPath] = std::move(copy);
        return true;
      },
      [&](size_t done, size_t total, const std::string&) {
        ++progressCalls;
        ZG_CHECK(done <= total && total == 3);
        return true;
      },
      &err);
  ZG_CHECK(ok);
  ZG_CHECK(progressCalls == 3);
  ZG_CHECK(written.size() == 3);
  ZG_CHECK(written[(extractDir / L"ZheGuangServer.exe").wstring()] == binaryBlob);
  ZG_CHECK(written[(extractDir / L"shared" / L"default.yaml").wstring()] ==
           (std::vector<uint8_t>{'c', 'o', 'n', 'f', 'i', 'g', '\n'}));
  ZG_CHECK(written[(extractDir / L"data" / L"empty.txt").wstring()].empty());

  // Corrupt one byte inside the compressed payload and verify CRC failure is detected cleanly.
  {
    std::fstream f(packedPath, std::ios::binary | std::ios::in | std::ios::out);
    f.seekg(static_cast<std::streamoff>(offset + 2));
    char b = 0;
    f.read(&b, 1);
    b ^= static_cast<char>(0xFF);
    f.seekp(static_cast<std::streamoff>(offset + 2));
    f.write(&b, 1);
    f.flush();
  }
  std::string corruptErr;
  ZG_CHECK(!extractArchiveFromFile(
      packedPath, extractDir.wstring(),
      [](const std::wstring&, const uint8_t*, size_t, std::string&) { return true; },
      {}, &corruptErr));
  ZG_CHECK(!corruptErr.empty());
}

void testLockedFileReplacementAndDeletion() {
  TempDirGuard tmp(L"locked");
  const std::wstring dllPath = (tmp.dir / L"ZheGuangTSF64.dll").wstring();

  // Create initial file.
  {
    std::string err;
    bool locked = false;
    const std::vector<uint8_t> v1 = {'O', 'L', 'D', '_', 'D', 'L', 'L'};
    ZG_CHECK(installFileWithLockedFallback(dllPath, v1.data(), v1.size(), &locked, err));
    ZG_CHECK(!locked);
  }

  // Open with FILE_SHARE_READ | FILE_SHARE_DELETE (exact sharing semantics of a loaded DLL).
  HANDLE hLock = CreateFileW(
      dllPath.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_DELETE,
      nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
  ZG_CHECK(hLock != INVALID_HANDLE_VALUE);

  // Upgrade while locked must succeed and place v2 at dllPath.
  {
    std::string err;
    bool locked = false;
    const std::vector<uint8_t> v2 = {'N', 'E', 'W', '_', 'D', 'L', 'L', '!'};
    ZG_CHECK(installFileWithLockedFallback(dllPath, v2.data(), v2.size(), &locked, err));
    ZG_CHECK(locked);

    std::ifstream in(std::filesystem::path(dllPath), std::ios::binary);
    std::vector<uint8_t> actual((std::istreambuf_iterator<char>(in)),
                                std::istreambuf_iterator<char>());
    ZG_CHECK(actual == v2);
  }
  CloseHandle(hLock);
  cleanupStaleOldFiles(tmp.dir.wstring());

  // Lock with a mapped view (mirrors loaded DLL: DeleteFileW fails with ERROR_USER_MAPPED_FILE,
  // while MoveFileExW succeeds into %TEMP%).
  hLock = CreateFileW(
      dllPath.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_DELETE,
      nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
  ZG_CHECK(hLock != INVALID_HANDLE_VALUE);
  HANDLE hMap = CreateFileMappingW(hLock, nullptr, PAGE_READONLY, 0, 0, nullptr);
  ZG_CHECK(hMap != nullptr);
  const void* view = MapViewOfFile(hMap, FILE_MAP_READ, 0, 0, 0);
  ZG_CHECK(view != nullptr);

  bool delLocked = false;
  ZG_CHECK(deleteFileWithLockedFallback(dllPath, &delLocked));
  ZG_CHECK(delLocked);
  ZG_CHECK(GetFileAttributesW(dllPath.c_str()) == INVALID_FILE_ATTRIBUTES);

  // Recover moved file path via GetFinalPathNameByHandleW so we can delete it cleanly after closing.
  wchar_t finalPath[MAX_PATH * 2]{};
  const DWORD pathLen = GetFinalPathNameByHandleW(hLock, finalPath, MAX_PATH * 2, 0);
  UnmapViewOfFile(view);
  CloseHandle(hMap);
  CloseHandle(hLock);
  if (pathLen > 0 && pathLen < MAX_PATH * 2) {
    DeleteFileW(finalPath);
  }
}

void testTargetProcessNameMatcher() {
  // Exact basenames (case-insensitive)
  ZG_CHECK(isTargetZheGuangProcessName(L"ZheGuangServer.exe"));
  ZG_CHECK(isTargetZheGuangProcessName(L"zheguangserver.exe"));
  ZG_CHECK(isTargetZheGuangProcessName(L"ZheGuangClipboard.exe"));
  ZG_CHECK(isTargetZheGuangProcessName(L"ZheGuangSettings.exe"));
  ZG_CHECK(isTargetZheGuangProcessName(L"zheguang-sync.exe"));
  ZG_CHECK(isTargetZheGuangProcessName(L"zheguang-speech.exe"));

  // Full Windows & forward-slash paths
  ZG_CHECK(isTargetZheGuangProcessName(L"C:\\Program Files\\ZheGuang\\ZheGuangServer.exe"));
  ZG_CHECK(isTargetZheGuangProcessName(L"C:/Program Files/ZheGuang/ZheGuangSettings.exe"));

  // Locked-upgrade renamed *.old.<pid>.<seq> variants (basename and full path)
  ZG_CHECK(isTargetZheGuangProcessName(L"ZheGuangServer.exe.old.29512.1"));
  ZG_CHECK(isTargetZheGuangProcessName(
      L"C:\\Program Files\\ZheGuang\\ZheGuangServer.exe.old.29512.1"));
  ZG_CHECK(isTargetZheGuangProcessName(
      L"C:\\Program Files\\ZheGuang\\ZHEGUANGCLIPBOARD.EXE.OLD.1234.2"));
  ZG_CHECK(isTargetZheGuangProcessName(
      L"C:\\Program Files\\ZheGuang\\zheguang-speech.exe.old.42.9"));
  ZG_CHECK(isTargetZheGuangProcessName(
      L"C:\\Program Files\\ZheGuang\\zheguang-sync.exe.old.99.1"));
  ZG_CHECK(isTargetZheGuangProcessName(
      L"C:\\Program Files\\ZheGuang\\ZheGuangSettings.exe.old.100.3"));

  // Non-target / malformed names must not match
  ZG_CHECK(!isTargetZheGuangProcessName(L""));
  ZG_CHECK(!isTargetZheGuangProcessName(L"C:\\Program Files\\ZheGuang\\"));
  ZG_CHECK(!isTargetZheGuangProcessName(L"ZheGuangSetup.exe"));
  ZG_CHECK(!isTargetZheGuangProcessName(L"ZheGuangSetup.exe.old.1.1"));
  ZG_CHECK(!isTargetZheGuangProcessName(L"ZheGuangServer.exe.old."));
  ZG_CHECK(!isTargetZheGuangProcessName(L"ZheGuangServer.exe.bak"));
  ZG_CHECK(!isTargetZheGuangProcessName(L"ZheGuangServerHelper.exe"));
  ZG_CHECK(!isTargetZheGuangProcessName(L"notZheGuangServer.exe"));
  ZG_CHECK(!isTargetZheGuangProcessName(L"notepad.exe"));
  std::printf("PASS testTargetProcessNameMatcher\n");
}

}  // namespace

int main() {
  testCliParsing();
  testProtectedPaths();
  testArchivePathSafety();
  testArchivePackAndUnpack();
  testTargetProcessNameMatcher();
  testLockedFileReplacementAndDeletion();
  std::printf("PASS test_m6_installer_ops\n");
  return 0;
}
