// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <userenv.h>

#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

#include "ipc_protocol.h"
#include "ipc_win32.h"
#include "pipe_server.h"

#define ZG_CHECK(expr)                                                            \
  do {                                                                            \
    if (!(expr)) {                                                                \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr);        \
      std::exit(1);                                                               \
    }                                                                             \
  } while (0)

namespace {

class MockDispatcher final : public zg::server::IRpcDispatcher {
 public:
  std::vector<uint8_t> dispatchRequest(uint64_t /*connectionId*/,
                                       const zg::ipc::MsgHeader& hdr,
                                       const uint8_t* payload,
                                       size_t payloadLen) override {
    using namespace zg::ipc;
    if (hdr.op == OP_HELLO) {
      HelloRequest req;
      if (!decodeHelloRequest(payload, payloadLen, req)) return {};
      const uint64_t sid = nextSid_.fetch_add(1);
      return encodeFrame(OP_HELLO, kFlagNone, sid, encodeHelloResponse({sid}));
    }
    if (hdr.op == OP_KEY_EVENT) {
      WireKeyEvent ev;
      if (!decodeKeyEvent(payload, payloadLen, ev)) return {};
      if (hdr.sessionId == 0xDEADBEEFULL) {
        return encodeFrame(OP_KEY_EVENT, kFlagError, hdr.sessionId, {});
      }
      KeyEventResponse resp;
      resp.eaten = 1;
      resp.preeditUTF8 = "test";
      resp.preeditCaretBytes = 4;
      resp.showPopup = 1;
      return encodeFrame(OP_KEY_EVENT, kFlagNone, hdr.sessionId,
                         encodeKeyEventResponse(resp));
    }
    if (hdr.op == OP_END_SESSION) {
      return encodeFrame(OP_END_SESSION, kFlagNone, hdr.sessionId, {});
    }
    return {};
  }

  void dispatchDisconnect(uint64_t /*connectionId*/) override {
    disconnectCount_.fetch_add(1);
  }

  std::atomic<uint64_t> nextSid_{1};
  std::atomic<int> disconnectCount_{0};
};

std::wstring makeTestPipeName() {
  wchar_t buf[256]{};
  swprintf_s(buf, L"\\\\.\\pipe\\ZheGuang\\UnitTest_%lu_%llu",
             GetCurrentProcessId(), static_cast<unsigned long long>(GetTickCount64()));
  return buf;
}

uint64_t doHello(HANDLE pipe) {
  using namespace zg::ipc;
  HelloRequest req{GetCurrentProcessId(), static_cast<uint16_t>(sizeof(void*) * 8), 0, 0, 0};
  std::vector<uint8_t> body;
  MsgHeader hdr{};
  const bool ok = transactFrame(pipe, encodeFrame(OP_HELLO, kFlagNone, 0, encodeHelloRequest(req)),
                                body, hdr);
  ZG_CHECK(ok);
  ZG_CHECK(hdr.flags == kFlagNone);
  HelloResponse resp{};
  ZG_CHECK(decodeHelloResponse(body.data() + sizeof(MsgHeader),
                             body.size() - sizeof(MsgHeader), resp));
  ZG_CHECK(resp.sessionId != 0);
  return resp.sessionId;
}

int runAppContainerChild(const std::wstring& pipeName) {
  // Confirm AppContainer cannot write to %APPDATA%
  wchar_t appData[MAX_PATH]{};
  GetEnvironmentVariableW(L"APPDATA", appData, MAX_PATH);
  const std::wstring fsProbe = std::wstring(appData) + L"\\zg_ac_test_should_fail.tmp";
  HANDLE fh = CreateFileW(fsProbe.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS,
                          FILE_ATTRIBUTE_NORMAL, nullptr);
  if (fh != INVALID_HANDLE_VALUE) {
    CloseHandle(fh);
    DeleteFileW(fsProbe.c_str());
    std::fprintf(stderr, "AppContainer unexpectedly succeeded writing to APPDATA\n");
    return 2;
  }

  HANDLE pipe = zg::ipc::connectPipe(pipeName, 3000);
  if (pipe == INVALID_HANDLE_VALUE) {
    std::fprintf(stderr, "AppContainer failed to connect pipe (%lu)\n", GetLastError());
    return 3;
  }
  const uint64_t sid = doHello(pipe);

  zg::ipc::WireKeyEvent ev;
  ev.charCode = 'n';
  ev.vkCode = 'n';
  std::vector<uint8_t> body;
  zg::ipc::MsgHeader hdr{};
  const bool okKey = zg::ipc::transactFrame(
      pipe, zg::ipc::encodeFrame(zg::ipc::OP_KEY_EVENT, zg::ipc::kFlagNone, sid,
                                 zg::ipc::encodeKeyEvent(ev)),
      body, hdr);
  if (!okKey || hdr.flags != zg::ipc::kFlagNone) {
    CloseHandle(pipe);
    return 4;
  }
  zg::ipc::transactFrame(pipe, zg::ipc::encodeFrame(zg::ipc::OP_END_SESSION, 0, sid, {}),
                         body, hdr);
  CloseHandle(pipe);
  return 0;
}

void testSddlAndServerMutex() {
  const std::wstring sddl = zg::ipc::buildPipeSddl();
  ZG_CHECK(sddl.find(L"(A;;GRGW;;;AC)") != std::wstring::npos);          // ALL APPLICATION PACKAGES
  ZG_CHECK(sddl.find(L"(A;;GRGW;;;S-1-15-2-2)") != std::wstring::npos);  // LPAC / ALL RESTRICTED APPLICATION PACKAGES
  zg::ipc::PipeSecurityAttributes psa;
  ZG_CHECK(psa.init(sddl));

  const std::wstring mutexName = zg::ipc::buildMutexName();
  ZG_CHECK(!mutexName.empty());
  if (!zg::ipc::isServerMutexPresent()) {
    HANDLE hMutex = CreateMutexW(nullptr, FALSE, mutexName.c_str());
    ZG_CHECK(hMutex != nullptr);
    ZG_CHECK(zg::ipc::isServerMutexPresent());
    CloseHandle(hMutex);
    ZG_CHECK(!zg::ipc::isServerMutexPresent());
  } else {
    // Live ZheGuangServer instance already owns the session mutex on this host.
    ZG_CHECK(zg::ipc::isServerMutexPresent());
  }
}

void testRoundTripBadSessionAndFuzz(const std::wstring& pipeName) {
  using namespace zg::ipc;

  // 1. Fuzz bad framing: truncated, oversized 64MB, bad magic, bad version
  {
    HANDLE p = connectPipe(pipeName, 3000);
    ZG_CHECK(p != INVALID_HANDLE_VALUE);
    uint32_t tinyLen = 2;
    ZG_CHECK(writeAll(p, &tinyLen, sizeof(tinyLen)));
    CloseHandle(p);
  }
  {
    HANDLE p = connectPipe(pipeName, 3000);
    ZG_CHECK(p != INVALID_HANDLE_VALUE);
    uint32_t hugeLen = 64u * 1024u * 1024u;
    ZG_CHECK(writeAll(p, &hugeLen, sizeof(hugeLen)));
    CloseHandle(p);
  }
  {
    HANDLE p = connectPipe(pipeName, 3000);
    ZG_CHECK(p != INVALID_HANDLE_VALUE);
    auto f = encodeFrame(OP_HELLO, 0, 0, {});
    f[4] = 0xDE;
    f[5] = 0xAD;
    ZG_CHECK(writeAll(p, f.data(), static_cast<DWORD>(f.size())));
    CloseHandle(p);
  }
  {
    HANDLE p = connectPipe(pipeName, 3000);
    ZG_CHECK(p != INVALID_HANDLE_VALUE);
    auto f = encodeFrame(OP_HELLO, 0, 0, {});
    f[6] = 99;
    f[7] = 0;
    ZG_CHECK(writeAll(p, f.data(), static_cast<DWORD>(f.size())));
    CloseHandle(p);
  }

  // 2. Bad sessionId returns kFlagError without dropping pipe, next call succeeds
  {
    HANDLE p = connectPipe(pipeName, 3000);
    ZG_CHECK(p != INVALID_HANDLE_VALUE);
    const uint64_t sid = doHello(p);

    WireKeyEvent ev;
    ev.charCode = 'n';
    std::vector<uint8_t> body;
    MsgHeader hdr{};
    ZG_CHECK(transactFrame(p, encodeFrame(OP_KEY_EVENT, 0, 0xDEADBEEFULL, encodeKeyEvent(ev)),
                         body, hdr));
    ZG_CHECK(hdr.flags == kFlagError);
    ZG_CHECK(body.size() == sizeof(MsgHeader));

    // Same pipe must still work for valid sid
    ZG_CHECK(transactFrame(p, encodeFrame(OP_KEY_EVENT, 0, sid, encodeKeyEvent(ev)),
                         body, hdr));
    ZG_CHECK(hdr.flags == kFlagNone);
    KeyEventResponse kr{};
    ZG_CHECK(decodeKeyEventResponse(body.data() + sizeof(MsgHeader),
                                  body.size() - sizeof(MsgHeader), kr));
    ZG_CHECK(kr.eaten == 1 && kr.preeditUTF8 == "test");

    ZG_CHECK(transactFrame(p, encodeFrame(OP_END_SESSION, 0, sid, {}), body, hdr));
    CloseHandle(p);
  }

  // 3. Concurrent clients
  std::vector<std::thread> threads;
  for (int t = 0; t < 4; ++t) {
    threads.emplace_back([&]() {
      HANDLE p = connectPipe(pipeName, 3000);
      ZG_CHECK(p != INVALID_HANDLE_VALUE);
      const uint64_t sid = doHello(p);
      std::vector<uint8_t> body;
      MsgHeader hdr{};
      ZG_CHECK(transactFrame(p, encodeFrame(OP_END_SESSION, 0, sid, {}), body, hdr));
      CloseHandle(p);
    });
  }
  for (auto& th : threads) th.join();
}

void testAppContainerAccess(const std::wstring& pipeName) {
  const wchar_t* kProfile = L"ZheGuang.UnitTest.Sandbox";
  PSID acSid = nullptr;
  HRESULT hr = CreateAppContainerProfile(kProfile, L"ZheGuang UnitTest Sandbox",
                                         L"AppContainer IPC unit test", nullptr, 0, &acSid);
  if (hr == HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS)) {
    hr = DeriveAppContainerSidFromAppContainerName(kProfile, &acSid);
  }
  ZG_CHECK(SUCCEEDED(hr) && acSid != nullptr);

  SECURITY_CAPABILITIES secCap{};
  secCap.AppContainerSid = acSid;

  SIZE_T attrSize = 0;
  InitializeProcThreadAttributeList(nullptr, 1, 0, &attrSize);
  std::vector<BYTE> attrBuf(attrSize);
  auto* attrList = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(attrBuf.data());
  ZG_CHECK(InitializeProcThreadAttributeList(attrList, 1, 0, &attrSize));
  ZG_CHECK(UpdateProcThreadAttribute(attrList, 0, PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES,
                                   &secCap, sizeof(secCap), nullptr, nullptr));

  wchar_t exePath[MAX_PATH]{};
  GetModuleFileNameW(nullptr, exePath, MAX_PATH);
  std::wstring cmdLine = std::wstring(L"\"") + exePath + L"\" --ac-child \"" + pipeName + L"\"";

  STARTUPINFOEXW si{};
  si.StartupInfo.cb = sizeof(si);
  si.lpAttributeList = attrList;
  PROCESS_INFORMATION pi{};
  const BOOL ok = CreateProcessW(exePath, cmdLine.data(), nullptr, nullptr, FALSE,
                                 EXTENDED_STARTUPINFO_PRESENT, nullptr, nullptr,
                                 &si.StartupInfo, &pi);
  DeleteProcThreadAttributeList(attrList);
  FreeSid(acSid);
  ZG_CHECK(ok);

  WaitForSingleObject(pi.hProcess, 15000);
  DWORD exitCode = 99;
  GetExitCodeProcess(pi.hProcess, &exitCode);
  CloseHandle(pi.hThread);
  CloseHandle(pi.hProcess);
  DeleteAppContainerProfile(kProfile);
  ZG_CHECK(exitCode == 0);
}

}  // namespace

int wmain(int argc, wchar_t** argv) {
  if (argc >= 3 && std::wstring(argv[1]) == L"--ac-child") {
    return runAppContainerChild(argv[2]);
  }

  const std::wstring pipeName = makeTestPipeName();
  MockDispatcher dispatcher;
  zg::server::PipeServer server(pipeName, zg::ipc::buildPipeSddl(), dispatcher);
  ZG_CHECK(server.start());

  // Duplicate server on the same pipe name MUST fail (FILE_FLAG_FIRST_PIPE_INSTANCE).
  MockDispatcher dupDispatcher;
  zg::server::PipeServer dupServer(pipeName, zg::ipc::buildPipeSddl(), dupDispatcher);
  ZG_CHECK(!dupServer.start());

  testSddlAndServerMutex();
  testRoundTripBadSessionAndFuzz(pipeName);
  testAppContainerAccess(pipeName);

  server.stop();
  std::printf("test_ipc_pipe: all assertions passed\n");
  return 0;
}
