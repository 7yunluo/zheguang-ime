// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "ipc_client.h"
#include "ipc_win32.h"
#include "tsf_guids.h"

namespace zg::tsf {

IpcClient::IpcClient() : isAppContainer_(queryAppContainer()) {}

IpcClient::~IpcClient() { disconnect(); }

bool IpcClient::queryAppContainer() {
  HANDLE token = nullptr;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) {
    return false;
  }
  DWORD isAc = 0;
  DWORD len = sizeof(isAc);
  const BOOL ok = GetTokenInformation(token, TokenIsAppContainer, &isAc, sizeof(isAc), &len);
  CloseHandle(token);
  return ok && isAc != 0;
}

void IpcClient::configure(bool uiLess, HWND notifyHwnd, UINT notifyMsg,
                          const std::string& appId) {
  uiLess_ = uiLess;
  notifyHwnd_ = notifyHwnd;
  notifyMsg_ = notifyMsg;
  if (!appId.empty()) {
    appId_ = appId;
  }
}

void IpcClient::disconnect() {
  if (pipe_ != INVALID_HANDLE_VALUE) {
    CloseHandle(pipe_);
    pipe_ = INVALID_HANDLE_VALUE;
  }
  sessionId_ = 0;
  helloVoiceConfigPending_ = false;
}

bool IpcClient::sendHello(DWORD timeoutMs) {
  if (pipe_ == INVALID_HANDLE_VALUE) return false;
  zg::ipc::HelloRequest req;
  req.pid = GetCurrentProcessId();
  req.arch = (sizeof(void*) == 8) ? 64 : 32;
  req.uiLess = (uiLess_ ? zg::ipc::kHelloFlagUiLess : 0u) |
               (clientPopup_ ? zg::ipc::kHelloFlagClientPopup : 0u);
  req.clientNotifyHwnd = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(notifyHwnd_));
  req.clientNotifyMsg = notifyMsg_;
  req.appId = appId_;

  const auto frame = zg::ipc::encodeFrame(zg::ipc::OP_HELLO, zg::ipc::kFlagNone, 0,
                                          zg::ipc::encodeHelloRequest(req));
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  if (!zg::ipc::transactFrame(pipe_, frame, outBody, outHdr, timeoutMs)) {
    return false;
  }
  if ((outHdr.flags & zg::ipc::kFlagError) != 0 || outHdr.op != zg::ipc::OP_HELLO) {
    return false;
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  if (!zg::ipc::decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen)) {
    return false;
  }
  zg::ipc::HelloResponse resp;
  if (!zg::ipc::decodeHelloResponse(payload, payloadLen, resp) || resp.sessionId == 0) {
    return false;
  }
  sessionId_ = resp.sessionId;
  helloVoiceHoldVk_ = resp.voiceHoldVk;
  helloVoiceFlags_ = resp.voiceFlags;
  helloVoiceConfigPending_ = true;
  return true;
}

bool IpcClient::ensureConnected() {
  if (pipe_ != INVALID_HANDLE_VALUE && sessionId_ != 0) {
    return true;
  }
  disconnect();

  const std::wstring pipeName = zg::ipc::buildPipeName();
  // Fast zero-wait probe first so an absent server is launched immediately without sleeping 50ms.
  pipe_ = zg::ipc::connectPipe(pipeName, 0);
  if (pipe_ == INVALID_HANDLE_VALUE && GetLastError() == ERROR_PIPE_BUSY) {
    pipe_ = zg::ipc::connectPipe(pipeName, 50);
  }
  if (pipe_ == INVALID_HANDLE_VALUE) {
    if (!isAppContainer_) {
      if (zg::ipc::ensureServerRunning(g_hInst, 1500)) {
        pipe_ = zg::ipc::connectPipe(pipeName, 500);
      }
    } else {
      // AppContainer processes (e.g. Microsoft Edge) must never invoke CreateProcessW
      // or SHGetKnownFolderPath. Retry briefly, with cooldown to avoid stalling every keypress.
      const ULONGLONG now = GetTickCount64();
      if (lastAppContainerFailMs_ == 0 || (now - lastAppContainerFailMs_) >= 500u) {
        pipe_ = zg::ipc::connectPipe(pipeName, 120);
        if (pipe_ == INVALID_HANDLE_VALUE) {
          lastAppContainerFailMs_ = GetTickCount64();
        }
      }
    }
  }
  if (pipe_ == INVALID_HANDLE_VALUE) {
    return false;
  }
  lastAppContainerFailMs_ = 0;
  lastPrewarmFailMs_ = 0;
  if (!sendHello(zg::ipc::kDefaultClientIoTimeoutMs)) {
    disconnect();
    return false;
  }
  return true;
}

bool IpcClient::transactWithReconnect(uint16_t op, const std::vector<uint8_t>& payload,
                                      std::vector<uint8_t>& outBody,
                                      zg::ipc::MsgHeader& outHdr) {
  for (int attempt = 0; attempt < 2; ++attempt) {
    if (!ensureConnected()) {
      return false;
    }
    const auto frame = zg::ipc::encodeFrame(op, zg::ipc::kFlagNone, sessionId_, payload);
    if (zg::ipc::transactFrame(pipe_, frame, outBody, outHdr) &&
        (outHdr.flags & zg::ipc::kFlagError) == 0 && outHdr.op == op) {
      return true;
    }
    disconnect();
  }
  return false;
}

bool IpcClient::sendKeyEvent(const zg::ipc::WireKeyEvent& ev,
                             zg::ipc::KeyEventResponse& out) {
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  if (!transactWithReconnect(zg::ipc::OP_KEY_EVENT, zg::ipc::encodeKeyEvent(ev), outBody,
                             outHdr)) {
    return false;
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  if (!zg::ipc::decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen)) {
    return false;
  }
  return zg::ipc::decodeKeyEventResponse(payload, payloadLen, out);
}

bool IpcClient::prewarmOnActivate() {
  if (pipe_ != INVALID_HANDLE_VALUE && sessionId_ != 0) {
    return true;
  }
  disconnect();

  const ULONGLONG now = GetTickCount64();
  if (lastPrewarmFailMs_ != 0 && (now - lastPrewarmFailMs_) < 2000u) {
    return false;
  }

  const std::wstring pipeName = zg::ipc::buildPipeName();
  pipe_ = zg::ipc::connectPipe(pipeName, 0);
  if (pipe_ == INVALID_HANDLE_VALUE && GetLastError() == ERROR_PIPE_BUSY) {
    pipe_ = zg::ipc::connectPipe(pipeName, 10);
  }
  if (pipe_ == INVALID_HANDLE_VALUE) {
    if (!isAppContainer_) {
      // Launch ZheGuangServer.exe in the background so startup/warmup overlaps with
      // the user moving from Win+Space to their first keystroke (0ms UI stall).
      (void)zg::ipc::launchServerAsync(g_hInst);
    }
    lastPrewarmFailMs_ = GetTickCount64();
    return false;
  }
  lastAppContainerFailMs_ = 0;
  if (!sendHello(zg::ipc::kLifecycleClientIoTimeoutMs)) {
    disconnect();
    lastPrewarmFailMs_ = GetTickCount64();
    return false;
  }
  lastPrewarmFailMs_ = 0;
  return true;
}

bool IpcClient::sendFocus(bool focused, const zg::ipc::WireRect& caret, bool clientPopup,
                          const std::string& appId, uint32_t inputScopeFlags) {
  clientPopup_ = focused && clientPopup;
  if (!isConnected()) {
    if (!focused) {
      return true;
    }
    // Never stall focus-in / IME activation waiting for a cold server process to start;
    // launch it asynchronously if absent so the UI stays instant, and only send OP_FOCUS
    // right now if the pipe is already ready.
    if (!prewarmOnActivate()) {
      return false;
    }
  }
  zg::ipc::FocusRequest req;
  req.focused = focused ? (zg::ipc::kFocusFlagFocused |
                           (clientPopup ? zg::ipc::kFocusFlagClientPopup : 0u))
                        : 0u;
  req.caret = caret;
  req.appId = appId.empty() ? appId_ : appId;
  req.inputScopeFlags = focused ? inputScopeFlags : zg::ipc::kInputScopeNone;
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  const auto frame = zg::ipc::encodeFrame(
      zg::ipc::OP_FOCUS, zg::ipc::kFlagNone, sessionId_, zg::ipc::encodeFocusRequest(req));
  if (!zg::ipc::transactFrame(pipe_, frame, outBody, outHdr,
                              zg::ipc::kLifecycleClientIoTimeoutMs) ||
      (outHdr.flags & zg::ipc::kFlagError) != 0 || outHdr.op != zg::ipc::OP_FOCUS) {
    disconnect();
    lastPrewarmFailMs_ = GetTickCount64();
    return false;
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  if (!zg::ipc::decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen)) {
    return false;
  }
  zg::ipc::FocusResponse resp;
  return zg::ipc::decodeFocusResponse(payload, payloadLen, resp);
}

bool IpcClient::sendReset(std::string* outCommitOrClear) {
  if (!isConnected()) {
    return true;
  }
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  const auto frame =
      zg::ipc::encodeFrame(zg::ipc::OP_RESET, zg::ipc::kFlagNone, sessionId_, {});
  if (!zg::ipc::transactFrame(pipe_, frame, outBody, outHdr,
                              zg::ipc::kLifecycleClientIoTimeoutMs) ||
      (outHdr.flags & zg::ipc::kFlagError) != 0 || outHdr.op != zg::ipc::OP_RESET) {
    disconnect();
    return false;
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  if (!zg::ipc::decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen)) {
    return false;
  }
  zg::ipc::ResetResponse resp;
  if (!zg::ipc::decodeResetResponse(payload, payloadLen, resp)) {
    return false;
  }
  if (outCommitOrClear) {
    *outCommitOrClear = std::move(resp.commitOrClearUTF8);
  }
  return true;
}

void IpcClient::sendEndSession() {
  if (pipe_ == INVALID_HANDLE_VALUE || sessionId_ == 0) {
    disconnect();
    return;
  }
  const auto frame =
      zg::ipc::encodeFrame(zg::ipc::OP_END_SESSION, zg::ipc::kFlagNone, sessionId_, {});
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  (void)zg::ipc::transactFrame(pipe_, frame, outBody, outHdr, 150u);
  disconnect();
}

bool IpcClient::sendToggleOption(const std::string& optionName, bool value,
                                 zg::ipc::ToggleOptionResponse& out, bool allowReconnect) {
  zg::ipc::ToggleOptionRequest req;
  req.optionName = optionName;
  req.value = value ? 1 : 0;
  const auto encoded = zg::ipc::encodeToggleOptionRequest(req);
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  if (allowReconnect) {
    if (!transactWithReconnect(zg::ipc::OP_TOGGLE_OPTION, encoded, outBody, outHdr)) {
      return false;
    }
  } else {
    if (!isConnected()) {
      return false;
    }
    const auto frame =
        zg::ipc::encodeFrame(zg::ipc::OP_TOGGLE_OPTION, zg::ipc::kFlagNone, sessionId_, encoded);
    if (!zg::ipc::transactFrame(pipe_, frame, outBody, outHdr,
                                zg::ipc::kLifecycleClientIoTimeoutMs) ||
        (outHdr.flags & zg::ipc::kFlagError) != 0 || outHdr.op != zg::ipc::OP_TOGGLE_OPTION) {
      disconnect();
      return false;
    }
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  if (!zg::ipc::decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen)) {
    return false;
  }
  return zg::ipc::decodeToggleOptionResponse(payload, payloadLen, out);
}

bool IpcClient::pollPendingCommit(zg::ipc::PollPendingCommitResponse& out) {
  if (!isConnected()) {
    return false;
  }
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  const auto frame = zg::ipc::encodeFrame(
      zg::ipc::OP_POLL_PENDING_COMMIT, zg::ipc::kFlagNone, sessionId_, {});
  if (!zg::ipc::transactFrame(pipe_, frame, outBody, outHdr,
                              zg::ipc::kLifecycleClientIoTimeoutMs) ||
      (outHdr.flags & zg::ipc::kFlagError) != 0 ||
      outHdr.op != zg::ipc::OP_POLL_PENDING_COMMIT) {
    disconnect();
    return false;
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  if (!zg::ipc::decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen)) {
    return false;
  }
  return zg::ipc::decodePollPendingCommitResponse(payload, payloadLen, out);
}

bool IpcClient::getPopupFrame(uint64_t lastRevision, zg::ipc::PopupFrameResponse& out) {
  if (!isConnected()) {
    return false;
  }
  zg::ipc::GetPopupFrameRequest req{};
  req.lastRevision = lastRevision;
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  const auto frame = zg::ipc::encodeFrame(
      zg::ipc::OP_GET_POPUP_FRAME, zg::ipc::kFlagNone, sessionId_,
      zg::ipc::encodeGetPopupFrameRequest(req));
  if (!zg::ipc::transactFrame(pipe_, frame, outBody, outHdr,
                              zg::ipc::kLifecycleClientIoTimeoutMs) ||
      (outHdr.flags & zg::ipc::kFlagError) != 0 || outHdr.op != zg::ipc::OP_GET_POPUP_FRAME) {
    return false;
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  if (!zg::ipc::decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen)) {
    return false;
  }
  return zg::ipc::decodePopupFrameResponse(payload, payloadLen, out);
}

bool IpcClient::sendPopupMouse(const zg::ipc::PopupMouseRequest& req,
                               zg::ipc::PopupMouseResponse& out) {
  if (!isConnected()) {
    return false;
  }
  std::vector<uint8_t> outBody;
  zg::ipc::MsgHeader outHdr{};
  const auto frame = zg::ipc::encodeFrame(
      zg::ipc::OP_POPUP_MOUSE, zg::ipc::kFlagNone, sessionId_,
      zg::ipc::encodePopupMouseRequest(req));
  if (!zg::ipc::transactFrame(pipe_, frame, outBody, outHdr,
                              zg::ipc::kLifecycleClientIoTimeoutMs) ||
      (outHdr.flags & zg::ipc::kFlagError) != 0 || outHdr.op != zg::ipc::OP_POPUP_MOUSE) {
    return false;
  }
  const uint8_t* payload = nullptr;
  size_t payloadLen = 0;
  if (!zg::ipc::decodeBodyHeader(outBody.data(), outBody.size(), outHdr, payload, payloadLen)) {
    return false;
  }
  return zg::ipc::decodePopupMouseResponse(payload, payloadLen, out);
}

}  // namespace zg::tsf
