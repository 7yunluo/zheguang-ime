// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Process-wide singleton hosting ServerEngine, MacPopupPresenter, MacStatusBar,
// MacSyncBridge, CFNotificationCenter listeners, and weak IMK controller routing.

#ifndef ZG_MACOS_ENGINE_MAC_IME_BRIDGE_H_
#define ZG_MACOS_ENGINE_MAC_IME_BRIDGE_H_

#import <Cocoa/Cocoa.h>
#include <cstdint>
#include <memory>
#include <string>
#include <unordered_map>

#include "ipc_protocol.h"
#include "server_engine.h"

@class ZheGuangInputController;

namespace zg::macos {

class MacPopupPresenter;
class MacStatusBar;

class MacImeBridge final {
 public:
  static MacImeBridge& shared();

  MacImeBridge(const MacImeBridge&) = delete;
  MacImeBridge& operator=(const MacImeBridge&) = delete;

  bool ensureStarted();
  void shutdown();

  // Weak controller registration for async ServerEngine notifications (deploy pending commit, etc.)
  void registerController(uint64_t sessionId, ZheGuangInputController* controller);
  void unregisterController(uint64_t sessionId);

  // IPC-equivalent typed entry points dispatched directly into ServerEngine on main thread.
  uint64_t createSession(uint64_t connectionId);
  void endSession(uint64_t connectionId, uint64_t sessionId);
  void disconnectConnection(uint64_t connectionId);
  bool sendKeyEvent(uint64_t connectionId,
                    uint64_t sessionId,
                    const zg::ipc::WireKeyEvent& ev,
                    zg::ipc::KeyEventResponse& outResp);
  void sendFocus(uint64_t connectionId,
                 uint64_t sessionId,
                 bool focused,
                 const zg::ipc::WireRect& caret);
  bool sendReset(uint64_t connectionId,
                 uint64_t sessionId,
                 zg::ipc::ResetResponse& outResp);
  void toggleOption(uint64_t connectionId,
                    uint64_t sessionId,
                    const std::string& optionName,
                    bool value);
  bool pollPendingCommit(uint64_t connectionId,
                         uint64_t sessionId,
                         zg::ipc::PollPendingCommitResponse& outResp);

  void warmupPopupForCaret(const zg::ipc::WireRect& caret);
  void showToast(const std::string& text, const zg::ipc::WireRect& caret);
  void openSettingsApp(const std::string& tab = {});
  void refreshSelectedInputSource();

  zg::server::ServerEngine& engine() { return engine_; }
  const zg::Settings& settings() const { return engine_.settings(); }
  bool isDeployRunning() const { return engine_.isDeployRunning(); }
  bool isSessionComposing(uint64_t sessionId) const {
    return engine_.isSessionComposing(sessionId);
  }
  zg::server::TrayMenuState trayMenuState() const {
    return engine_.trayMenuStateThreadSafe();
  }

  // Notification handlers
  void onReloadConfigNotification();
  void onReloadSkinNotification();
  void onDeployNotification();
  void onSelectedInputSourceChanged();

 private:
  MacImeBridge() = default;
  ~MacImeBridge();

  void installNotificationObservers();
  void removeNotificationObservers();
  void handleClientNotify(uint64_t sessionId, uint32_t kind, uint32_t param);
  bool decodeReply(const std::vector<uint8_t>& frame,
                   zg::ipc::MsgHeader& outHdr,
                   const uint8_t*& outPayload,
                   size_t& outLen) const;

  zg::server::ServerEngine engine_;
  MacPopupPresenter* popupRaw_ = nullptr;  // owned by engine_
  std::unique_ptr<MacStatusBar> statusBar_;
  bool started_ = false;
  uint64_t nextConnId_ = 1;
  NSTimer* idleTimer_ = nil;
  bool observersInstalled_ = false;

  std::unordered_map<uint64_t, __weak ZheGuangInputController*> controllers_;
};

}  // namespace zg::macos

#endif  // ZG_MACOS_ENGINE_MAC_IME_BRIDGE_H_
