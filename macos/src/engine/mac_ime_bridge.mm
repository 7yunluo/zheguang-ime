// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "engine/mac_ime_bridge.h"

#import <Carbon/Carbon.h>
#import <CoreFoundation/CoreFoundation.h>
#include <unistd.h>

#include <utility>
#include <vector>

#include "core/paths.h"
#include "imk/ZheGuangInputController.h"
#include "popup/mac_clipboard_popup.h"
#include "popup/mac_popup_window.h"
#include "popup/mac_status_bar.h"
#include "sync/mac_sync_bridge.h"

namespace zg::macos {
namespace {

void distributedNotificationCallback(CFNotificationCenterRef /*center*/,
                                     void* observer,
                                     CFNotificationName name,
                                     const void* /*object*/,
                                     CFDictionaryRef /*userInfo*/) {
  auto* bridge = static_cast<MacImeBridge*>(observer);
  if (!bridge || !name) {
    return;
  }
  NSString* nsName = (__bridge NSString*)name;
  dispatch_async(dispatch_get_main_queue(), ^{
    if ([nsName isEqualToString:@"dev.yunluo.zheguang.reloadConfig"]) {
      bridge->onReloadConfigNotification();
    } else if ([nsName isEqualToString:@"dev.yunluo.zheguang.reloadSkin"] ||
               [nsName isEqualToString:@"AppleInterfaceThemeChangedNotification"]) {
      bridge->onReloadSkinNotification();
    } else if ([nsName isEqualToString:@"dev.yunluo.zheguang.deploy"]) {
      bridge->onDeployNotification();
    } else if ([nsName isEqualToString:(__bridge NSString*)kTISNotifySelectedKeyboardInputSourceChanged]) {
      bridge->onSelectedInputSourceChanged();
    }
  });
}

bool isZheGuangSelectedInputSource() {
  TISInputSourceRef src = TISCopyCurrentKeyboardInputSource();
  if (!src) {
    return false;
  }
  bool active = false;
  CFStringRef bundleId =
      static_cast<CFStringRef>(TISGetInputSourceProperty(src, kTISPropertyBundleID));
  if (bundleId) {
    NSString* nsBundle = (__bridge NSString*)bundleId;
    if ([nsBundle isEqualToString:@"dev.yunluo.inputmethod.ZheGuang"]) {
      active = true;
    }
  }
  if (!active) {
    CFStringRef sourceId =
        static_cast<CFStringRef>(TISGetInputSourceProperty(src, kTISPropertyInputSourceID));
    if (sourceId) {
      NSString* nsSource = (__bridge NSString*)sourceId;
      if ([nsSource hasPrefix:@"dev.yunluo.inputmethod.ZheGuang"]) {
        active = true;
      }
    }
  }
  CFRelease(src);
  return active;
}

NSURL* findSettingsAppUrl() {
  NSFileManager* fm = NSFileManager.defaultManager;
  NSMutableArray<NSString*>* candidates = [NSMutableArray array];

  [candidates addObject:@"/Applications/ZheGuangSettings.app"];
  [candidates addObject:[NSHomeDirectory()
                            stringByAppendingPathComponent:@"Applications/ZheGuangSettings.app"]];
  NSString* bundlePath = NSBundle.mainBundle.bundlePath;
  if (bundlePath.length > 0) {
    [candidates addObject:[bundlePath stringByAppendingPathComponent:
                                          @"Contents/Helpers/ZheGuangSettings.app"]];
  }
  NSString* userApp =
      [NSHomeDirectory() stringByAppendingPathComponent:
                             @"Library/Input Methods/ZheGuang.app/Contents/Helpers/ZheGuangSettings.app"];
  [candidates addObject:userApp];
  [candidates addObject:@"/Library/Input Methods/ZheGuang.app/Contents/Helpers/ZheGuangSettings.app"];

  for (NSString* path in candidates) {
    BOOL isDir = NO;
    if ([fm fileExistsAtPath:path isDirectory:&isDir] && isDir) {
      return [NSURL fileURLWithPath:path];
    }
  }
  return nil;
}

}  // namespace

MacImeBridge& MacImeBridge::shared() {
  static MacImeBridge instance;
  return instance;
}

MacImeBridge::~MacImeBridge() {
  shutdown();
}

bool MacImeBridge::ensureStarted() {
  if (started_) {
    return true;
  }

  auto popup = std::make_unique<MacPopupPresenter>(engine_);
  popupRaw_ = popup.get();
  engine_.setPopupPresenter(std::move(popup));
  engine_.setSyncBridge(std::make_unique<MacSyncBridge>());
  statusBar_ = std::make_unique<MacStatusBar>(engine_);
  clipboardPopup_ = std::make_unique<MacClipboardPopup>();
  clipboardPopup_->setCommitCallback([this](const std::string& text) {
    ZheGuangInputController* ctrl = activeClipboardController_;
    activeClipboardController_ = nil;
    if (ctrl && !text.empty()) {
      [ctrl insertClipboardText:text];
    }
  });

  engine_.setStatusBarCallbacks(
      [this](const zg::server::TrayMenuState& st) {
        const zg::server::TrayMenuState copy = st;
        if (NSThread.isMainThread) {
          if (statusBar_) {
            statusBar_->updateState(copy, engine_.composingAnywhere());
          }
        } else {
          dispatch_async(dispatch_get_main_queue(), ^{
            if (statusBar_) {
              statusBar_->updateState(copy, engine_.composingAnywhere());
            }
          });
        }
      },
      [this]() {
        if (NSThread.isMainThread) {
          if (statusBar_) {
            statusBar_->onSkinSettingsChanged();
          }
        } else {
          dispatch_async(dispatch_get_main_queue(), ^{
            if (statusBar_) {
              statusBar_->onSkinSettingsChanged();
            }
          });
        }
      });

  engine_.setClientNotifyCallback(
      [this](uint64_t sessionId, uint32_t kind, uint32_t param) {
        if (NSThread.isMainThread) {
          handleClientNotify(sessionId, kind, param);
        } else {
          dispatch_async(dispatch_get_main_queue(), ^{
            handleClientNotify(sessionId, kind, param);
          });
        }
      });

  engine_.setGuessWakeCallback([this]() {
    dispatch_async(dispatch_get_main_queue(), ^{
      if (started_) {
        engine_.onGuessReady();
      }
    });
  });

  if (!engine_.initialize(/*deferStartupWork=*/true)) {
    return false;
  }

  refreshSelectedInputSource();
  installNotificationObservers();

  idleTimer_ = [NSTimer timerWithTimeInterval:0.5
                                      repeats:YES
                                        block:^(NSTimer*) {
                                          engine_.onIdleTick();
                                          refreshSelectedInputSource();
                                        }];
  [idleTimer_ setTolerance:0.15];
  [NSRunLoop.mainRunLoop addTimer:idleTimer_ forMode:NSRunLoopCommonModes];

  started_ = true;
  return true;
}

void MacImeBridge::shutdown() {
  if (!started_) {
    return;
  }
  started_ = false;
  if (idleTimer_) {
    [idleTimer_ invalidate];
    idleTimer_ = nil;
  }
  removeNotificationObservers();
  controllers_.clear();
  engine_.setGuessWakeCallback({});
  engine_.shutdown();
  activeClipboardController_ = nil;
  clipboardPopup_.reset();
  statusBar_.reset();
  popupRaw_ = nullptr;
}

void MacImeBridge::installNotificationObservers() {
  if (observersInstalled_) {
    return;
  }
  CFNotificationCenterRef center = CFNotificationCenterGetDistributedCenter();
  if (!center) {
    return;
  }
  CFNotificationCenterAddObserver(center, this, distributedNotificationCallback,
                                  CFSTR("dev.yunluo.zheguang.reloadConfig"), nullptr,
                                  CFNotificationSuspensionBehaviorDeliverImmediately);
  CFNotificationCenterAddObserver(center, this, distributedNotificationCallback,
                                  CFSTR("dev.yunluo.zheguang.reloadSkin"), nullptr,
                                  CFNotificationSuspensionBehaviorDeliverImmediately);
  CFNotificationCenterAddObserver(center, this, distributedNotificationCallback,
                                  CFSTR("dev.yunluo.zheguang.deploy"), nullptr,
                                  CFNotificationSuspensionBehaviorDeliverImmediately);
  CFNotificationCenterAddObserver(center, this, distributedNotificationCallback,
                                  CFSTR("AppleInterfaceThemeChangedNotification"), nullptr,
                                  CFNotificationSuspensionBehaviorDeliverImmediately);
  CFNotificationCenterAddObserver(center, this, distributedNotificationCallback,
                                  kTISNotifySelectedKeyboardInputSourceChanged, nullptr,
                                  CFNotificationSuspensionBehaviorDeliverImmediately);
  observersInstalled_ = true;
}

void MacImeBridge::removeNotificationObservers() {
  if (!observersInstalled_) {
    return;
  }
  CFNotificationCenterRef center = CFNotificationCenterGetDistributedCenter();
  if (center) {
    CFNotificationCenterRemoveEveryObserver(center, this);
  }
  observersInstalled_ = false;
}

void MacImeBridge::onReloadConfigNotification() {
  if (started_) {
    engine_.onConfigFileChanged();
    if (!engine_.settings().embedPreedit) {
      for (const auto& kv : controllers_) {
        ZheGuangInputController* ctrl = kv.second;
        if (ctrl) {
          [ctrl clearMarkedTextIfNeeded];
        }
      }
    }
  }
}

void MacImeBridge::onReloadSkinNotification() {
  if (started_) {
    engine_.onSkinSettingChange();
  }
}

void MacImeBridge::onDeployNotification() {
  if (started_) {
    engine_.triggerManualDeploy();
  }
}

void MacImeBridge::onSelectedInputSourceChanged() {
  refreshSelectedInputSource();
}

void MacImeBridge::refreshSelectedInputSource() {
  const bool active = isZheGuangSelectedInputSource();
  if (statusBar_) {
    statusBar_->setImeActive(active);
  }
  if (!active && popupRaw_) {
    popupRaw_->hide();
  }
}

void MacImeBridge::registerController(uint64_t sessionId, ZheGuangInputController* controller) {
  if (sessionId == 0 || !controller) {
    return;
  }
  controllers_[sessionId] = controller;
}

void MacImeBridge::unregisterController(uint64_t sessionId) {
  if (sessionId != 0) {
    controllers_.erase(sessionId);
  }
}

void MacImeBridge::handleClientNotify(uint64_t sessionId, uint32_t kind, uint32_t param) {
  const auto it = controllers_.find(sessionId);
  if (it == controllers_.end()) {
    return;
  }
  ZheGuangInputController* ctrl = it->second;
  if (!ctrl) {
    controllers_.erase(it);
    return;
  }
  [ctrl handleServerNotifyKind:kind param:param];
}

bool MacImeBridge::decodeReply(const std::vector<uint8_t>& frame,
                               zg::ipc::MsgHeader& outHdr,
                               const uint8_t*& outPayload,
                               size_t& outLen) const {
  if (frame.size() < 4u + sizeof(zg::ipc::MsgHeader)) {
    return false;
  }
  return zg::ipc::decodeBodyHeader(frame.data() + 4, frame.size() - 4, outHdr, outPayload, outLen);
}

uint64_t MacImeBridge::createSession(uint64_t connectionId, const std::string& appId) {
  if (!ensureStarted()) {
    return 0;
  }
  const uint64_t conn = connectionId ? connectionId : nextConnId_++;
  zg::ipc::MsgHeader hdr{};
  hdr.op = zg::ipc::OP_HELLO;
  hdr.flags = zg::ipc::kFlagNone;
  zg::ipc::HelloRequest req{};
  req.pid = static_cast<uint32_t>(getpid());
  req.arch = 64;
  req.appId = appId;
  const auto payload = zg::ipc::encodeHelloRequest(req);
  const auto reply = engine_.handleRequest(conn, hdr, payload.data(), payload.size());
  zg::ipc::MsgHeader outHdr{};
  const uint8_t* outPtr = nullptr;
  size_t outLen = 0;
  zg::ipc::HelloResponse resp{};
  if (!decodeReply(reply, outHdr, outPtr, outLen) ||
      !zg::ipc::decodeHelloResponse(outPtr, outLen, resp)) {
    return 0;
  }
  return resp.sessionId;
}

void MacImeBridge::endSession(uint64_t connectionId, uint64_t sessionId) {
  if (!started_ || sessionId == 0) {
    return;
  }
  unregisterController(sessionId);
  zg::ipc::MsgHeader hdr{};
  hdr.op = zg::ipc::OP_END_SESSION;
  hdr.sessionId = sessionId;
  (void)engine_.handleRequest(connectionId, hdr, nullptr, 0);
}

void MacImeBridge::disconnectConnection(uint64_t connectionId) {
  if (started_ && connectionId != 0) {
    engine_.onConnectionDisconnected(connectionId);
  }
}

bool MacImeBridge::sendKeyEvent(uint64_t connectionId,
                                uint64_t sessionId,
                                const zg::ipc::WireKeyEvent& ev,
                                zg::ipc::KeyEventResponse& outResp) {
  if (!started_ || sessionId == 0) {
    return false;
  }
  zg::ipc::MsgHeader hdr{};
  hdr.op = zg::ipc::OP_KEY_EVENT;
  hdr.sessionId = sessionId;
  const auto payload = zg::ipc::encodeKeyEvent(ev);
  const auto reply = engine_.handleRequest(connectionId, hdr, payload.data(), payload.size());
  zg::ipc::MsgHeader outHdr{};
  const uint8_t* outPtr = nullptr;
  size_t outLen = 0;
  return decodeReply(reply, outHdr, outPtr, outLen) &&
         zg::ipc::decodeKeyEventResponse(outPtr, outLen, outResp);
}

void MacImeBridge::sendFocus(uint64_t connectionId,
                             uint64_t sessionId,
                             bool focused,
                             const zg::ipc::WireRect& caret,
                             const std::string& appId,
                             uint32_t inputScopeFlags) {
  if (!started_ || sessionId == 0) {
    return;
  }
  zg::ipc::MsgHeader hdr{};
  hdr.op = zg::ipc::OP_FOCUS;
  hdr.sessionId = sessionId;
  zg::ipc::FocusRequest req{};
  req.focused = focused ? zg::ipc::kFocusFlagFocused : 0u;
  req.caret = caret;
  req.appId = appId;
  req.inputScopeFlags = focused ? inputScopeFlags : zg::ipc::kInputScopeNone;
  const auto payload = zg::ipc::encodeFocusRequest(req);
  (void)engine_.handleRequest(connectionId, hdr, payload.data(), payload.size());
}

bool MacImeBridge::sendReset(uint64_t connectionId,
                             uint64_t sessionId,
                             zg::ipc::ResetResponse& outResp) {
  if (!started_ || sessionId == 0) {
    return false;
  }
  zg::ipc::MsgHeader hdr{};
  hdr.op = zg::ipc::OP_RESET;
  hdr.sessionId = sessionId;
  const auto reply = engine_.handleRequest(connectionId, hdr, nullptr, 0);
  zg::ipc::MsgHeader outHdr{};
  const uint8_t* outPtr = nullptr;
  size_t outLen = 0;
  return decodeReply(reply, outHdr, outPtr, outLen) &&
         zg::ipc::decodeResetResponse(outPtr, outLen, outResp);
}

void MacImeBridge::toggleOption(uint64_t connectionId,
                                uint64_t sessionId,
                                const std::string& optionName,
                                bool value) {
  if (!started_ || sessionId == 0) {
    return;
  }
  zg::ipc::MsgHeader hdr{};
  hdr.op = zg::ipc::OP_TOGGLE_OPTION;
  hdr.sessionId = sessionId;
  zg::ipc::ToggleOptionRequest req{};
  req.optionName = optionName;
  req.value = value;
  const auto payload = zg::ipc::encodeToggleOptionRequest(req);
  (void)engine_.handleRequest(connectionId, hdr, payload.data(), payload.size());
}

bool MacImeBridge::pollPendingCommit(uint64_t connectionId,
                                     uint64_t sessionId,
                                     zg::ipc::PollPendingCommitResponse& outResp) {
  if (!started_ || sessionId == 0) {
    return false;
  }
  zg::ipc::MsgHeader hdr{};
  hdr.op = zg::ipc::OP_POLL_PENDING_COMMIT;
  hdr.sessionId = sessionId;
  const auto reply = engine_.handleRequest(connectionId, hdr, nullptr, 0);
  zg::ipc::MsgHeader outHdr{};
  const uint8_t* outPtr = nullptr;
  size_t outLen = 0;
  return decodeReply(reply, outHdr, outPtr, outLen) &&
         zg::ipc::decodePollPendingCommitResponse(outPtr, outLen, outResp);
}

void MacImeBridge::warmupPopupForCaret(const zg::ipc::WireRect& caret) {
  if (popupRaw_) {
    popupRaw_->warmupForCaret(caret);
  }
}

void MacImeBridge::showToast(const std::string& text, const zg::ipc::WireRect& caret) {
  if (statusBar_) {
    statusBar_->showModeToast(text, caret);
  }
}

void MacImeBridge::toggleClipboardPopup(const zg::ipc::WireRect& caret,
                                        ZheGuangInputController* controller) {
  if (!clipboardPopup_) {
    return;
  }
  if (clipboardPopup_->isVisible()) {
    hideClipboardPopup();
    return;
  }
  activeClipboardController_ = controller;
  clipboardPopup_->showOrToggle(caret);
}

void MacImeBridge::hideClipboardPopup() {
  activeClipboardController_ = nil;
  if (clipboardPopup_) {
    clipboardPopup_->hide();
  }
}

bool MacImeBridge::isClipboardPopupVisible() const {
  return clipboardPopup_ && clipboardPopup_->isVisible();
}

zg::ipc::WireRect MacImeBridge::clipboardPopupAnchorRect() const {
  return clipboardPopup_ ? clipboardPopup_->searchBarAnchorRectPx() : zg::ipc::WireRect{};
}

bool MacImeBridge::handleClipboardPopupControlKey(NSEvent* event) {
  return clipboardPopup_ && clipboardPopup_->handleControlKeyEvent(event);
}

bool MacImeBridge::handleClipboardPopupTextKey(NSEvent* event) {
  return clipboardPopup_ && clipboardPopup_->handleTextKeyEvent(event);
}

void MacImeBridge::appendClipboardPopupQuery(const std::string& utf8) {
  if (clipboardPopup_) {
    clipboardPopup_->appendQueryUtf8(utf8);
  }
}

void MacImeBridge::openSettingsApp(const std::string& tab) {
  NSURL* url = findSettingsAppUrl();
  if (!url) {
    return;
  }
  NSWorkspaceOpenConfiguration* cfg = [NSWorkspaceOpenConfiguration configuration];
  cfg.activates = YES;
  if (!tab.empty()) {
    // Also write pending tab handoff file so an already-running ZheGuangSettings instance
    // switches to the requested tab when NSWorkspace activates it without spawning a new process.
    const char* tabIndex = nullptr;
    if (tab == "clipboard" || tab == "clip" || tab == "8") {
      tabIndex = "8\n";
    } else if (tab == "appearance" || tab == "skin" || tab == "2") {
      tabIndex = "2\n";
    }
    if (tabIndex != nullptr) {
      zg::writeFile(zg::homeDir() + "/data/settings_pending_tab.txt", tabIndex);
    }
    NSString* nsTab = [NSString stringWithUTF8String:tab.c_str()];
    if (nsTab.length > 0) {
      cfg.arguments = @[ @"--tab", nsTab ];
    }
  }
  [NSWorkspace.sharedWorkspace openApplicationAtURL:url
                                      configuration:cfg
                                  completionHandler:nil];
}

}  // namespace zg::macos
