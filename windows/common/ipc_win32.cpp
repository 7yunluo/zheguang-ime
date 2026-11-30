// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "ipc_win32.h"

#include <sddl.h>
#include <shlobj.h>

#include <atomic>
#include <cstdio>
#include <cstring>
#include <vector>

namespace zg::ipc {
namespace {

std::wstring moduleDir(HMODULE mod) {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(mod, buf.data(), static_cast<DWORD>(buf.size()));
    if (n == 0) {
      return {};
    }
    if (n < buf.size() - 1) {
      buf.resize(n);
      break;
    }
    buf.resize(buf.size() * 2);
  }
  const size_t slash = buf.find_last_of(L"\\/");
  return slash == std::wstring::npos ? std::wstring() : buf.substr(0, slash);
}

bool fileExists(const std::wstring& path) {
  if (path.empty()) return false;
  const DWORD attr = GetFileAttributesW(path.c_str());
  return attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

std::wstring findServerExecutable(HMODULE callerModule) {
  const std::wstring callerDir = moduleDir(callerModule);
  if (!callerDir.empty()) {
    const std::wstring local = callerDir + L"\\ZheGuangServer.exe";
    if (fileExists(local)) return local;
  }
  if (callerModule != nullptr) {
    const std::wstring exeDir = moduleDir(nullptr);
    if (!exeDir.empty()) {
      const std::wstring local = exeDir + L"\\ZheGuangServer.exe";
      if (fileExists(local)) return local;
    }
  }
  auto tryKnownFolder = [](REFKNOWNFOLDERID id, std::wstring& out) {
    PWSTR pf = nullptr;
    if (SUCCEEDED(SHGetKnownFolderPath(id, 0, nullptr, &pf)) && pf != nullptr) {
      out = pf;
      CoTaskMemFree(pf);
      return true;
    }
    if (pf != nullptr) {
      CoTaskMemFree(pf);
    }
    return false;
  };
  std::wstring pfPath = L"C:\\Program Files";
  if (!tryKnownFolder(FOLDERID_ProgramFilesX64, pfPath)) {
    tryKnownFolder(FOLDERID_ProgramFiles, pfPath);
  }
  const std::wstring installed = pfPath + L"\\ZheGuang\\ZheGuangServer.exe";
  if (fileExists(installed)) return installed;
  return {};
}

bool isPipePresent(const std::wstring& pipeName) {
  if (WaitNamedPipeW(pipeName.c_str(), 0)) {
    return true;
  }
  const DWORD err = GetLastError();
  return err == ERROR_SEM_TIMEOUT || err == ERROR_PIPE_BUSY;
}

struct ThreadIoEvent {
  HANDLE handle = nullptr;
  ThreadIoEvent() = default;
  ~ThreadIoEvent() {
    if (handle != nullptr) {
      CloseHandle(handle);
      handle = nullptr;
    }
  }
  ThreadIoEvent(const ThreadIoEvent&) = delete;
  ThreadIoEvent& operator=(const ThreadIoEvent&) = delete;
};

HANDLE acquireThreadIoEvent() {
  thread_local ThreadIoEvent slot;
  if (slot.handle == nullptr) {
    slot.handle = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  } else {
    ResetEvent(slot.handle);
  }
  return slot.handle;
}

}  // namespace

std::wstring currentUserSidString() {
  static const std::wstring kCachedSid = []() -> std::wstring {
    HANDLE token = nullptr;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) {
      return L"S-1-5-18";
    }
    DWORD len = 0;
    GetTokenInformation(token, TokenUser, nullptr, 0, &len);
    std::wstring sidStr;
    if (len > 0) {
      std::vector<BYTE> buf(len);
      if (GetTokenInformation(token, TokenUser, buf.data(), len, &len)) {
        const auto* user = reinterpret_cast<const TOKEN_USER*>(buf.data());
        LPWSTR rawSid = nullptr;
        if (ConvertSidToStringSidW(user->User.Sid, &rawSid) && rawSid != nullptr) {
          sidStr = rawSid;
          LocalFree(rawSid);
        }
      }
    }
    CloseHandle(token);
    return sidStr.empty() ? std::wstring(L"S-1-5-18") : sidStr;
  }();
  return kCachedSid;
}

DWORD currentWindowsSessionId() {
  DWORD sessionId = 0;
  ProcessIdToSessionId(GetCurrentProcessId(), &sessionId);
  return sessionId;
}

std::wstring buildPipeName() {
  const std::wstring sid = currentUserSidString();
  const DWORD sessionId = currentWindowsSessionId();
  wchar_t buf[320]{};
  swprintf_s(buf, L"\\\\.\\pipe\\ZheGuang\\%s\\%lu", sid.c_str(), sessionId);
  return buf;
}

std::wstring buildMutexName() {
  const std::wstring sid = currentUserSidString();
  const DWORD sessionId = currentWindowsSessionId();
  wchar_t buf[320]{};
  swprintf_s(buf, L"Local\\ZheGuangServer_%s_%lu", sid.c_str(), sessionId);
  return buf;
}

std::wstring buildPipeSddl() {
  const std::wstring sid = currentUserSidString();
  // Grant SYSTEM, Administrators, Owner, Current User full access; grant ALL APPLICATION PACKAGES
  // (AC) and ALL RESTRICTED APPLICATION PACKAGES (S-1-15-2-2, LPAC e.g. SearchHost/StartMenu/Edge)
  // read/write access at Low Mandatory Integrity Level.
  return L"D:(A;;GA;;;SY)(A;;GA;;;BA)(A;;GA;;;OW)(A;;GA;;;" + sid +
         L")(A;;GRGW;;;AC)(A;;GRGW;;;S-1-15-2-2)S:(ML;;NW;;;LW)";
}

PipeSecurityAttributes::~PipeSecurityAttributes() {
  if (sd_ != nullptr) {
    LocalFree(sd_);
    sd_ = nullptr;
  }
}

bool PipeSecurityAttributes::init(const std::wstring& sddl) {
  if (sd_ != nullptr) {
    LocalFree(sd_);
    sd_ = nullptr;
  }
  initialized_ = false;
  if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(
          sddl.c_str(), SDDL_REVISION_1, &sd_, nullptr)) {
    return false;
  }
  sa_.nLength = sizeof(sa_);
  sa_.lpSecurityDescriptor = sd_;
  sa_.bInheritHandle = FALSE;
  initialized_ = true;
  return true;
}

HANDLE connectPipe(const std::wstring& pipeName, DWORD timeoutMs) {
  const ULONGLONG start = GetTickCount64();
  for (;;) {
    HANDLE h = CreateFileW(pipeName.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr,
                           OPEN_EXISTING, FILE_FLAG_OVERLAPPED, nullptr);
    if (h != INVALID_HANDLE_VALUE) {
      return h;
    }
    const DWORD err = GetLastError();
    if (err != ERROR_PIPE_BUSY && err != ERROR_FILE_NOT_FOUND) {
      return INVALID_HANDLE_VALUE;
    }
    const ULONGLONG elapsed = GetTickCount64() - start;
    if (timeoutMs == 0 || elapsed >= timeoutMs) {
      return INVALID_HANDLE_VALUE;
    }
    if (err == ERROR_PIPE_BUSY) {
      const DWORD rem = static_cast<DWORD>(timeoutMs - elapsed);
      WaitNamedPipeW(pipeName.c_str(), rem < 100u ? rem : 100u);
    } else {
      Sleep(elapsed < 200u ? 5u : 15u);
    }
  }
}

bool writeAll(HANDLE pipe, const void* data, DWORD len, DWORD timeoutMs) {
  if (len == 0) {
    return true;
  }
  HANDLE ioEvent = acquireThreadIoEvent();
  if (ioEvent == nullptr) {
    return false;
  }
  const auto* p = static_cast<const uint8_t*>(data);
  DWORD sent = 0;
  const ULONGLONG deadline = GetTickCount64() + timeoutMs;
  bool ok = true;
  while (sent < len) {
    const ULONGLONG now = GetTickCount64();
    if (now >= deadline) {
      ok = false;
      break;
    }
    const DWORD remaining = static_cast<DWORD>(deadline - now);
    ResetEvent(ioEvent);
    OVERLAPPED ov{};
    ov.hEvent = ioEvent;
    DWORD chunk = 0;
    if (!WriteFile(pipe, p + sent, len - sent, &chunk, &ov)) {
      const DWORD err = GetLastError();
      if (err != ERROR_IO_PENDING) {
        ok = false;
        break;
      }
      const DWORD waitRes = WaitForSingleObject(ioEvent, remaining);
      if (waitRes != WAIT_OBJECT_0) {
        CancelIoEx(pipe, &ov);
        DWORD dummy = 0;
        GetOverlappedResult(pipe, &ov, &dummy, TRUE);
        ok = false;
        break;
      }
      if (!GetOverlappedResult(pipe, &ov, &chunk, FALSE)) {
        ok = false;
        break;
      }
    }
    if (chunk == 0) {
      ok = false;
      break;
    }
    sent += chunk;
  }
  return ok;
}

bool readExact(HANDLE pipe, void* data, DWORD len, DWORD timeoutMs) {
  if (len == 0) {
    return true;
  }
  HANDLE ioEvent = acquireThreadIoEvent();
  if (ioEvent == nullptr) {
    return false;
  }
  auto* p = static_cast<uint8_t*>(data);
  DWORD got = 0;
  const ULONGLONG deadline = GetTickCount64() + timeoutMs;
  bool ok = true;
  while (got < len) {
    const ULONGLONG now = GetTickCount64();
    if (now >= deadline) {
      ok = false;
      break;
    }
    const DWORD remaining = static_cast<DWORD>(deadline - now);
    ResetEvent(ioEvent);
    OVERLAPPED ov{};
    ov.hEvent = ioEvent;
    DWORD chunk = 0;
    if (!ReadFile(pipe, p + got, len - got, &chunk, &ov)) {
      const DWORD err = GetLastError();
      if (err != ERROR_IO_PENDING) {
        ok = false;
        break;
      }
      const DWORD waitRes = WaitForSingleObject(ioEvent, remaining);
      if (waitRes != WAIT_OBJECT_0) {
        CancelIoEx(pipe, &ov);
        DWORD dummy = 0;
        GetOverlappedResult(pipe, &ov, &dummy, TRUE);
        ok = false;
        break;
      }
      if (!GetOverlappedResult(pipe, &ov, &chunk, FALSE)) {
        ok = false;
        break;
      }
    }
    if (chunk == 0) {
      ok = false;
      break;
    }
    got += chunk;
  }
  return ok;
}

bool transactFrame(HANDLE pipe, const std::vector<uint8_t>& requestFrame,
                   std::vector<uint8_t>& outBody, MsgHeader& outHdr, DWORD timeoutMs) {
  if (pipe == INVALID_HANDLE_VALUE || requestFrame.empty()) {
    return false;
  }
  const ULONGLONG deadline = GetTickCount64() + timeoutMs;
  auto remainingMs = [deadline]() -> DWORD {
    const ULONGLONG now = GetTickCount64();
    return (now < deadline) ? static_cast<DWORD>(deadline - now) : 0u;
  };
  if (!writeAll(pipe, requestFrame.data(), static_cast<DWORD>(requestFrame.size()),
                remainingMs())) {
    return false;
  }
  uint32_t bodyLen = 0;
  if (!readExact(pipe, &bodyLen, sizeof(bodyLen), remainingMs())) {
    return false;
  }
  if (!validateBodyLength(bodyLen)) {
    return false;
  }
  outBody.resize(bodyLen);
  if (!readExact(pipe, outBody.data(), bodyLen, remainingMs())) {
    return false;
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  return decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen);
}

namespace {
std::atomic<ULONGLONG> g_lastAsyncLaunchMs{0};
constexpr ULONGLONG kAsyncLaunchCooldownMs = 2000u;
}  // namespace

bool isServerMutexPresent() {
  const std::wstring mutexName = buildMutexName();
  HANDLE h = OpenMutexW(SYNCHRONIZE, FALSE, mutexName.c_str());
  if (h != nullptr) {
    CloseHandle(h);
    return true;
  }
  return GetLastError() == ERROR_ACCESS_DENIED;
}

bool launchServerAsync(HMODULE callerModule) {
  const std::wstring pipeName = buildPipeName();
  if (isPipePresent(pipeName)) {
    return true;
  }
  // If ZheGuangServer.exe already holds its single-instance mutex (e.g. cold-starting),
  // do not spawn redundant copies from explorer.exe or other TSF hosts.
  if (isServerMutexPresent()) {
    return false;
  }
  const ULONGLONG now = GetTickCount64();
  ULONGLONG prev = g_lastAsyncLaunchMs.load(std::memory_order_relaxed);
  if (prev != 0 && (now - prev) < kAsyncLaunchCooldownMs) {
    return false;
  }
  if (!g_lastAsyncLaunchMs.compare_exchange_strong(prev, now, std::memory_order_acq_rel)) {
    return false;
  }

  const std::wstring exe = findServerExecutable(callerModule);
  if (exe.empty()) {
    return false;
  }
  std::wstring cmdLine = L"\"" + exe + L"\"";
  STARTUPINFOW si{};
  si.cb = sizeof(si);
  PROCESS_INFORMATION pi{};
  if (CreateProcessW(exe.c_str(), cmdLine.data(), nullptr, nullptr, FALSE,
                     DETACHED_PROCESS | CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi)) {
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
  }
  return isPipePresent(pipeName);
}

bool ensureServerRunning(HMODULE callerModule, DWORD waitMs) {
  const std::wstring pipeName = buildPipeName();
  if (isPipePresent(pipeName)) {
    return true;
  }
  if (!isServerMutexPresent()) {
    const std::wstring exe = findServerExecutable(callerModule);
    if (exe.empty()) {
      return false;
    }
    std::wstring cmdLine = L"\"" + exe + L"\"";
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi{};
    const BOOL launched = CreateProcessW(
        exe.c_str(), cmdLine.data(), nullptr, nullptr, FALSE,
        DETACHED_PROCESS | CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi);
    if (!launched) {
      return isPipePresent(pipeName);
    }
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    g_lastAsyncLaunchMs.store(GetTickCount64(), std::memory_order_release);
  }
  const ULONGLONG start = GetTickCount64();
  const ULONGLONG deadline = start + waitMs;
  while (GetTickCount64() < deadline) {
    if (isPipePresent(pipeName)) {
      return true;
    }
    Sleep((GetTickCount64() - start) < 500u ? 5u : 15u);
  }
  return isPipePresent(pipeName);
}

}  // namespace zg::ipc
