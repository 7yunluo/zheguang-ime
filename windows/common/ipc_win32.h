// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Win32 Named Pipe, AppContainer SDDL, single-instance mutex, and client transport helpers.
// Dual-arch (x64 & x86). MUST NOT include <rime_api.h> or server/core headers.

#ifndef ZG_WINDOWS_COMMON_IPC_WIN32_H_
#define ZG_WINDOWS_COMMON_IPC_WIN32_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <cstdint>
#include <string>
#include <vector>

#include "ipc_protocol.h"

namespace zg::ipc {

std::wstring currentUserSidString();
DWORD currentWindowsSessionId();

// Returns \\.\pipe\ZheGuang\<UserSID>\<WindowsSessionId>
std::wstring buildPipeName();

// Returns Local\ZheGuangServer_<UserSID>_<WindowsSessionId>
std::wstring buildMutexName();

// Returns SDDL allowing SYSTEM, Administrators, Owner, Current User, and ALL APPLICATION PACKAGES (AC)
// at Low Mandatory Integrity Level (LW).
std::wstring buildPipeSddl();

class PipeSecurityAttributes {
 public:
  PipeSecurityAttributes() = default;
  ~PipeSecurityAttributes();

  PipeSecurityAttributes(const PipeSecurityAttributes&) = delete;
  PipeSecurityAttributes& operator=(const PipeSecurityAttributes&) = delete;

  bool init(const std::wstring& sddl = buildPipeSddl());
  SECURITY_ATTRIBUTES* get() { return initialized_ ? &sa_ : nullptr; }

 private:
  SECURITY_ATTRIBUTES sa_{};
  PSECURITY_DESCRIPTOR sd_ = nullptr;
  bool initialized_ = false;
};

// Client-side pipe connect & frame transaction helpers (safe for x64 & x86 TSF DLLs).
inline constexpr DWORD kDefaultClientIoTimeoutMs = 3000;
inline constexpr DWORD kLifecycleClientIoTimeoutMs = 200;
HANDLE connectPipe(const std::wstring& pipeName = buildPipeName(), DWORD timeoutMs = 3000);
bool writeAll(HANDLE pipe, const void* data, DWORD len,
              DWORD timeoutMs = kDefaultClientIoTimeoutMs);
bool readExact(HANDLE pipe, void* data, DWORD len,
               DWORD timeoutMs = kDefaultClientIoTimeoutMs);
bool transactFrame(HANDLE pipe, const std::vector<uint8_t>& requestFrame,
                   std::vector<uint8_t>& outBody, MsgHeader& outHdr,
                   DWORD timeoutMs = kDefaultClientIoTimeoutMs);

// Returns true if ZheGuangServer.exe's single-instance mutex currently exists
// (indicating the server is already running or warming up in this session).
bool isServerMutexPresent();

// Probes pipe availability and launches ZheGuangServer.exe on-demand if not running.
// Optional moduleHandle locates ZheGuangServer.exe adjacent to the caller DLL/EXE first.
bool ensureServerRunning(HMODULE callerModule = nullptr, DWORD waitMs = 5000);

// Non-blocking check/launch: returns true if the pipe is already ready; otherwise spawns
// ZheGuangServer.exe in the background without waiting (guarded by mutex check & cooldown)
// and returns false.
bool launchServerAsync(HMODULE callerModule = nullptr);

}  // namespace zg::ipc

#endif  // ZG_WINDOWS_COMMON_IPC_WIN32_H_
