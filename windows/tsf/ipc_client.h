// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_TSF_IPC_CLIENT_H_
#define ZG_WINDOWS_TSF_IPC_CLIENT_H_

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

namespace zg::tsf {

class IpcClient {
 public:
  IpcClient();
  ~IpcClient();

  IpcClient(const IpcClient&) = delete;
  IpcClient& operator=(const IpcClient&) = delete;

  void configure(bool uiLess, HWND notifyHwnd, UINT notifyMsg,
                 const std::string& appId = {});
  void setClientPopup(bool enabled) { clientPopup_ = enabled; }
  bool isAppContainer() const { return isAppContainer_; }
  bool isConnected() const { return pipe_ != INVALID_HANDLE_VALUE && sessionId_ != 0; }
  uint64_t sessionId() const { return sessionId_; }
  bool consumeHelloVoiceConfig(uint16_t& outHoldVk, uint8_t& outFlags) {
    if (!helloVoiceConfigPending_) return false;
    helloVoiceConfigPending_ = false;
    outHoldVk = helloVoiceHoldVk_;
    outFlags = helloVoiceFlags_;
    return true;
  }

  bool ensureConnected();
  // Non-blocking prewarm on IME activation: connects immediately if the server pipe is ready,
  // or launches ZheGuangServer.exe asynchronously without stalling UI / Win+Space switching.
  bool prewarmOnActivate();
  void disconnect();

  bool sendKeyEvent(const zg::ipc::WireKeyEvent& ev, zg::ipc::KeyEventResponse& out);
  bool sendFocus(bool focused, const zg::ipc::WireRect& caret, bool clientPopup = false,
                 const std::string& appId = {},
                 uint32_t inputScopeFlags = zg::ipc::kInputScopeNone);
  bool sendReset(std::string* outCommitOrClear = nullptr);
  void sendEndSession();
  bool sendToggleOption(const std::string& optionName, bool value,
                        zg::ipc::ToggleOptionResponse& out, bool allowReconnect = true);
  bool pollPendingCommit(zg::ipc::PollPendingCommitResponse& out);
  bool getPopupFrame(uint64_t lastRevision, zg::ipc::PopupFrameResponse& out);
  bool sendPopupMouse(const zg::ipc::PopupMouseRequest& req, zg::ipc::PopupMouseResponse& out);

 private:
  bool queryAppContainer();
  bool sendHello(DWORD timeoutMs);
  bool transactWithReconnect(uint16_t op, const std::vector<uint8_t>& payload,
                             std::vector<uint8_t>& outBody, zg::ipc::MsgHeader& outHdr);

  HANDLE pipe_ = INVALID_HANDLE_VALUE;
  uint64_t sessionId_ = 0;
  uint16_t helloVoiceHoldVk_ = 0;
  uint8_t helloVoiceFlags_ = 0;
  bool helloVoiceConfigPending_ = false;
  bool uiLess_ = false;
  bool clientPopup_ = false;
  HWND notifyHwnd_ = nullptr;
  UINT notifyMsg_ = 0;
  std::string appId_;
  bool isAppContainer_ = false;
  ULONGLONG lastAppContainerFailMs_ = 0;
  ULONGLONG lastPrewarmFailMs_ = 0;
};

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_IPC_CLIENT_H_
