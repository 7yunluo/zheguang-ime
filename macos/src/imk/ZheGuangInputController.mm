// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#import "imk/ZheGuangInputController.h"

#import <Carbon/Carbon.h>

#include <algorithm>
#include <atomic>
#include <string>

#include "engine/mac_ime_bridge.h"
#include "imk/mac_caret_rect.h"
#include "imk/mac_key_map.h"
#include "ipc_protocol.h"
#include "popup/mac_popup_window.h"
#include "win32_compat.h"

namespace {

constexpr NSRange kEmptyRange = {NSNotFound, 0};
constexpr NSUInteger kSurroundingBeforeMaxUnits = 64;
constexpr NSUInteger kSurroundingAfterMaxUnits = 16;

std::atomic<uint64_t> gNextControllerConnId{100};

std::string resolveClientBundleId(id client) {
  NSString* bundleId = nil;
  if (client && [client respondsToSelector:@selector(bundleIdentifier)]) {
    @try {
      bundleId = [client bundleIdentifier];
    } @catch (NSException*) {
      bundleId = nil;
    }
  }
  if (bundleId.length == 0) {
    bundleId = NSWorkspace.sharedWorkspace.frontmostApplication.bundleIdentifier;
  }
  if (bundleId.length == 0) {
    return {};
  }
  const char* utf8 = [bundleId.lowercaseString UTF8String];
  return utf8 ? std::string(utf8) : std::string();
}

uint32_t queryClientInputScopeFlags() {
  if (IsSecureEventInputEnabled()) {
    return zg::ipc::kInputScopePassword;
  }
  return zg::ipc::kInputScopeNone;
}

NSRange queryClientMarkedRange(id client) {
  if (!client || ![client respondsToSelector:@selector(markedRange)]) {
    return kEmptyRange;
  }
  @try {
    return [client markedRange];
  } @catch (NSException*) {
    return kEmptyRange;
  }
}

BOOL hasNonEmptyRange(NSRange r) {
  return r.location != NSNotFound && r.length > 0;
}

NSAttributedString* invisibleCompositionGuard() {
  static NSAttributedString* guard = nil;
  static dispatch_once_t onceToken;
  dispatch_once(&onceToken, ^{
    NSDictionary* attrs = @{
      NSUnderlineStyleAttributeName : @(NSUnderlineStyleNone),
      NSBackgroundColorAttributeName : NSColor.clearColor,
      NSForegroundColorAttributeName : NSColor.clearColor,
    };
    guard = [[NSAttributedString alloc] initWithString:@"\u200B" attributes:attrs];
  });
  return guard;
}

NSString* nsStringFromUtf8(const std::string& s) {
  if (s.empty()) {
    return @"";
  }
  NSString* ns = [[NSString alloc] initWithBytes:s.data()
                                          length:s.size()
                                        encoding:NSUTF8StringEncoding];
  return ns ? ns : @"";
}

NSUInteger utf16OffsetForUtf8ByteOffset(const std::string& utf8, uint32_t byteOffset) {
  const size_t clamped = std::min<size_t>(byteOffset, utf8.size());
  NSString* prefix = [[NSString alloc] initWithBytes:utf8.data()
                                              length:clamped
                                            encoding:NSUTF8StringEncoding];
  return prefix ? prefix.length : 0;
}

void populateSurroundingForClient(id client, zg::ipc::WireKeyEvent& wire) {
  if (!client || IsSecureEventInputEnabled()) {
    return;
  }
  if (![client respondsToSelector:@selector(selectedRange)]) {
    return;
  }
  NSRange sel = kEmptyRange;
  @try {
    sel = [client selectedRange];
  } @catch (NSException*) {
    return;
  }
  if (sel.location == NSNotFound) {
    return;
  }
  wire.hasSelection = (sel.length > 0) ? 1 : 0;
  if (![client respondsToSelector:@selector(attributedSubstringFromRange:)]) {
    return;
  }
  const NSRange mr = queryClientMarkedRange(client);
  const NSUInteger beforeEnd = (mr.location != NSNotFound) ? mr.location : sel.location;
  const NSUInteger afterStart =
      (mr.location != NSNotFound) ? (mr.location + mr.length) : (sel.location + sel.length);

  if (beforeEnd > 0) {
    const NSUInteger len = std::min<NSUInteger>(beforeEnd, kSurroundingBeforeMaxUnits);
    const NSRange beforeRange = NSMakeRange(beforeEnd - len, len);
    @try {
      NSAttributedString* sub = [client attributedSubstringFromRange:beforeRange];
      if (sub.string.length > 0) {
        const char* utf8 = [sub.string UTF8String];
        if (utf8) {
          wire.surroundingBeforeUTF8.assign(utf8);
        }
      }
    } @catch (NSException*) {
    }
  }
  if (afterStart != NSNotFound) {
    const NSRange afterRange = NSMakeRange(afterStart, kSurroundingAfterMaxUnits);
    @try {
      NSAttributedString* sub = [client attributedSubstringFromRange:afterRange];
      if (sub.string.length > 0) {
        const char* utf8 = [sub.string UTF8String];
        if (utf8) {
          wire.surroundingAfterUTF8.assign(utf8);
        }
      }
    } @catch (NSException*) {
    }
  }
}

}  // namespace

@implementation ZheGuangInputController {
  uint64_t _connectionId;
  uint64_t _sessionId;
  __weak id _activeClient;
  zg::ipc::WireRect _lastCaretRect;
  NSRect _lastValidCocoaCaretRect;
  bool _hasValidCaretRect;
  NSTimeInterval _lastDeployToastSec;
  BOOL _hasMarkedText;
  BOOL _markedIsGuard;
  BOOL _isActive;
  BOOL _pendingClearMarkedText;
  uint16_t _heldModKeyCode;
  uint16_t _heldModVk;
  BOOL _modTapAborted;
  NSMenu* _menu;
}

- (instancetype)initWithServer:(IMKServer*)server delegate:(id)delegate client:(id)inputClient {
  self = [super initWithServer:server delegate:delegate client:inputClient];
  if (self) {
    _connectionId = gNextControllerConnId.fetch_add(1);
    _activeClient = inputClient;
    auto& bridge = zg::macos::MacImeBridge::shared();
    const std::string appId = resolveClientBundleId(inputClient);
    _sessionId = bridge.createSession(_connectionId, appId);
    if (_sessionId != 0) {
      bridge.registerController(_sessionId, self);
    }
  }
  return self;
}

- (void)dealloc {
  if (_sessionId != 0) {
    auto& bridge = zg::macos::MacImeBridge::shared();
    bridge.endSession(_connectionId, _sessionId);
    bridge.disconnectConnection(_connectionId);
    _sessionId = 0;
  }
}

- (zg::ipc::WireRect)queryCaretRectForClient:(id)sender {
  id client = sender ? sender : _activeClient;
  const NSRect cocoaRect = zg::macos::resolveCocoaCaretRect(
      client, NSEvent.mouseLocation, _hasValidCaretRect, _lastValidCocoaCaretRect);
  _lastCaretRect = zg::macos::cocoaRectToTopLeftPx(cocoaRect);
  return _lastCaretRect;
}

- (NSUInteger)recognizedEvents:(id)sender {
  (void)sender;
  return NSEventMaskKeyDown | NSEventMaskFlagsChanged;
}

- (id)composedString:(id)sender {
  (void)sender;
  return nil;
}

- (NSAttributedString*)originalString:(id)sender {
  (void)sender;
  return nil;
}

- (NSRange)selectionRange {
  return kEmptyRange;
}

- (NSRange)replacementRange {
  return kEmptyRange;
}

- (void)updateComposition {
}

- (void)cancelComposition {
  id<IMKTextInput> client = _activeClient ? _activeClient : [self client];
  if (_sessionId != 0) {
    zg::ipc::ResetResponse resp{};
    (void)zg::macos::MacImeBridge::shared().sendReset(_connectionId, _sessionId, resp);
  }
  [self clearMarkedTextForClient:client];
}

- (void)ensureGuardMarkedTextForClient:(id)client {
  if (!client) {
    return;
  }
  if (_hasMarkedText && _markedIsGuard && hasNonEmptyRange(queryClientMarkedRange(client))) {
    return;
  }
  @try {
    [client setMarkedText:invisibleCompositionGuard()
           selectionRange:NSMakeRange(0, 0)
         replacementRange:kEmptyRange];
    _hasMarkedText = YES;
    _markedIsGuard = YES;
    _pendingClearMarkedText = NO;
  } @catch (NSException*) {
  }
}

- (void)clearMarkedTextForClient:(id)client {
  if (!client) {
    _hasMarkedText = NO;
    _markedIsGuard = NO;
    if (_isActive) {
      _pendingClearMarkedText = NO;
    }
    return;
  }
  const NSRange mr = queryClientMarkedRange(client);
  const BOOL clientHasMarked = hasNonEmptyRange(mr);
  if (_hasMarkedText || _pendingClearMarkedText || clientHasMarked) {
    @try {
      [client setMarkedText:@""
             selectionRange:NSMakeRange(0, 0)
           replacementRange:kEmptyRange];
    } @catch (NSException*) {
    }
    const NSRange afterMr = queryClientMarkedRange(client);
    if (hasNonEmptyRange(afterMr)) {
      @try {
        [client insertText:@"" replacementRange:afterMr];
      } @catch (NSException*) {
      }
    }
    const BOOL stillMarked = hasNonEmptyRange(queryClientMarkedRange(client));
    _hasMarkedText = stillMarked;
    if (!stillMarked) {
      _markedIsGuard = NO;
      if (_isActive) {
        _pendingClearMarkedText = NO;
      }
    }
  }
}

- (void)clearMarkedTextIfNeeded {
  _pendingClearMarkedText = YES;
  [self clearMarkedTextForClient:(_activeClient ? _activeClient : [self client])];
}

- (void)insertClipboardText:(const std::string&)utf8 {
  if (utf8.empty()) {
    return;
  }
  id client = _activeClient ? _activeClient : [self client];
  if (!client) {
    return;
  }
  [self clearMarkedTextForClient:client];
  @try {
    [client insertText:nsStringFromUtf8(utf8) replacementRange:kEmptyRange];
  } @catch (NSException*) {
  }
}

- (void)applyResponse:(const zg::ipc::KeyEventResponse&)resp client:(id)sender {
  id client = sender ? sender : _activeClient;
  if (!client) {
    return;
  }

  if (!resp.commitTextUTF8.empty()) {
    NSString* commitStr = nsStringFromUtf8(resp.commitTextUTF8);
    _hasMarkedText = NO;
    _markedIsGuard = NO;
    [client insertText:commitStr replacementRange:kEmptyRange];

    if (resp.cursorBackSteps > 0 && [client respondsToSelector:@selector(selectedRange)] &&
        [client respondsToSelector:@selector(setSelectedRange:)]) {
      const NSRange sel = [client selectedRange];
      const NSUInteger backSteps = static_cast<NSUInteger>(resp.cursorBackSteps);
      if (sel.location != NSNotFound && sel.location >= backSteps) {
        [(id)client setSelectedRange:NSMakeRange(sel.location - backSteps, 0)];
      }
    }
  }

  const bool useEmbedPreedit = zg::macos::MacImeBridge::shared().settings().embedPreedit;
  if (useEmbedPreedit && !resp.preeditUTF8.empty()) {
    NSString* preeditStr = nsStringFromUtf8(resp.preeditUTF8);
    const NSUInteger caretUtf16 =
        utf16OffsetForUtf8ByteOffset(resp.preeditUTF8, resp.preeditCaretBytes);
    NSDictionary* markAttrs =
        [self markForStyle:kTSMHiliteSelectedRawText atRange:NSMakeRange(0, preeditStr.length)];
    id markedObj = markAttrs
                       ? [[NSAttributedString alloc] initWithString:preeditStr attributes:markAttrs]
                       : static_cast<id>(preeditStr);
    [client setMarkedText:markedObj
           selectionRange:NSMakeRange(caretUtf16, 0)
         replacementRange:kEmptyRange];
    _hasMarkedText = YES;
    _markedIsGuard = NO;
    _pendingClearMarkedText = NO;
  } else if (!useEmbedPreedit && resp.showPopup != 0) {
    [self ensureGuardMarkedTextForClient:client];
  } else {
    [self clearMarkedTextForClient:client];
  }
}

- (BOOL)handleFlagsChangedEvent:(NSEvent*)event client:(id)sender {
  const uint16_t keyCode = event.keyCode;
  uint16_t vk = 0;
  if (!zg::macos::isShiftOrCtrlModifierKeyCode(keyCode, &vk)) {
    if (_heldModKeyCode != 0) {
      _modTapAborted = YES;
    }
    return NO;
  }

  const BOOL isShift = (vk == VK_LSHIFT || vk == VK_RSHIFT);
  const NSEventModifierFlags mask = isShift ? NSEventModifierFlagShift : NSEventModifierFlagControl;
  const BOOL isDown = (event.modifierFlags & mask) != 0;
  auto& bridge = zg::macos::MacImeBridge::shared();
  if (bridge.isDeployRunning()) {
    _heldModKeyCode = 0;
    _heldModVk = 0;
    _modTapAborted = NO;
    return NO;
  }

  if (isDown) {
    const NSEventModifierFlags otherMods =
        event.modifierFlags &
        (NSEventModifierFlagShift | NSEventModifierFlagControl |
         NSEventModifierFlagOption | NSEventModifierFlagCommand) &
        ~mask;
    if (otherMods != 0 || _heldModKeyCode != 0) {
      _modTapAborted = YES;
      return NO;
    }
    _heldModKeyCode = keyCode;
    _heldModVk = vk;
    _modTapAborted = NO;

    zg::ipc::WireKeyEvent wire = zg::macos::translateMacKeyEvent(event, vk, 0);
    wire.caret = [self queryCaretRectForClient:sender];
    zg::ipc::KeyEventResponse resp{};
    (void)bridge.sendKeyEvent(_connectionId, _sessionId, wire, resp);
    return NO;
  }

  // Modifier key released
  if (_heldModKeyCode == keyCode) {
    const BOOL aborted = _modTapAborted;
    const uint16_t heldVk = _heldModVk;
    _heldModKeyCode = 0;
    _heldModVk = 0;
    _modTapAborted = NO;
    if (!aborted) {
      zg::ipc::WireKeyEvent wire = zg::macos::translateMacKeyEvent(
          event, heldVk, zg::ipc::kModKeyUp);
      wire.caret = [self queryCaretRectForClient:sender];
      zg::ipc::KeyEventResponse resp{};
      if (bridge.sendKeyEvent(_connectionId, _sessionId, wire, resp)) {
        [self applyResponse:resp client:sender];
      }
    }
  }
  return NO;
}

- (BOOL)handleEvent:(NSEvent*)event client:(id)sender {
  if (!event) {
    return NO;
  }
  _activeClient = sender ? sender : _activeClient;
  auto& bridge = zg::macos::MacImeBridge::shared();
  if (_sessionId == 0) {
    const std::string appId = resolveClientBundleId(_activeClient);
    _sessionId = bridge.createSession(_connectionId, appId);
    if (_sessionId != 0) {
      bridge.registerController(_sessionId, self);
    }
  }

  if (event.type == NSEventTypeFlagsChanged) {
    return [self handleFlagsChangedEvent:event client:sender];
  }

  if (event.type != NSEventTypeKeyDown) {
    return NO;
  }

  if (_heldModKeyCode != 0) {
    _modTapAborted = YES;
  }

  // Handle floating clipboard spotlight popup toggle & live search input
  if (bridge.isClipboardPopupVisible()) {
    if (zg::macos::isClipboardShortcutEvent(event, bridge.settings())) {
      bridge.hideClipboardPopup();
      return YES;
    }
    const bool composing = bridge.isSessionComposing(_sessionId);
    if (!composing && bridge.handleClipboardPopupControlKey(event)) {
      return YES;
    }
    if (!zg::macos::shouldPassthroughSystemShortcut(event, bridge.settings()) &&
        !bridge.isDeployRunning()) {
      zg::ipc::WireKeyEvent wire = zg::macos::translateMacKeyEvent(event);
      wire.caret = bridge.clipboardPopupAnchorRect();
      zg::ipc::KeyEventResponse resp{};
      if (bridge.sendKeyEvent(_connectionId, _sessionId, wire, resp)) {
        if (!resp.commitTextUTF8.empty()) {
          bridge.appendClipboardPopupQuery(resp.commitTextUTF8);
        }
        if (resp.eaten) {
          return YES;
        }
      }
    }
    if (!composing && bridge.handleClipboardPopupTextKey(event)) {
      return YES;
    }
    return YES;
  }

  if (zg::macos::isClipboardShortcutEvent(event, bridge.settings())) {
    if (_sessionId != 0 && bridge.isSessionComposing(_sessionId)) {
      zg::ipc::ResetResponse resetResp{};
      (void)bridge.sendReset(_connectionId, _sessionId, resetResp);
      [self clearMarkedTextForClient:sender];
    }
    bridge.toggleClipboardPopup([self queryCaretRectForClient:sender], self);
    return YES;
  }

  if (zg::macos::shouldPassthroughSystemShortcut(event, bridge.settings())) {
    if (!bridge.settings().embedPreedit && !bridge.isSessionComposing(_sessionId) &&
        (_hasMarkedText || _pendingClearMarkedText)) {
      [self clearMarkedTextForClient:sender];
    }
    return NO;
  }

  if (bridge.isDeployRunning()) {
    const NSTimeInterval now = NSDate.timeIntervalSinceReferenceDate;
    if (now - _lastDeployToastSec >= 1.5) {
      _lastDeployToastSec = now;
      bridge.showToast("词库准备中…", [self queryCaretRectForClient:sender]);
    }
    return NO;
  }

  zg::ipc::WireKeyEvent wire = zg::macos::translateMacKeyEvent(event);
  wire.caret = [self queryCaretRectForClient:sender];
  const bool composing = bridge.isSessionComposing(_sessionId);
  const bool isAsciiPunct =
      (wire.charCode >= 0x21 && wire.charCode <= 0x7E &&
       !((wire.charCode >= 'a' && wire.charCode <= 'z') ||
         (wire.charCode >= 'A' && wire.charCode <= 'Z') ||
         (wire.charCode >= '0' && wire.charCode <= '9')));
  const bool isBoundaryKey =
      (wire.vkCode == VK_BACK || wire.vkCode == VK_SPACE || wire.vkCode == VK_RETURN);
  if (!composing || isAsciiPunct || isBoundaryKey) {
    populateSurroundingForClient(sender ? sender : _activeClient, wire);
  }
  zg::ipc::KeyEventResponse resp{};
  if (!bridge.sendKeyEvent(_connectionId, _sessionId, wire, resp)) {
    return NO;
  }
  if (!resp.eaten) {
    if (!bridge.settings().embedPreedit && !bridge.isSessionComposing(_sessionId)) {
      [self clearMarkedTextForClient:sender];
    }
    return NO;
  }
  [self applyResponse:resp client:sender];
  return YES;
}

- (void)activateServer:(id)sender {
  [super activateServer:sender];
  _isActive = YES;
  _activeClient = sender;
  _hasValidCaretRect = false;
  _lastValidCocoaCaretRect = NSZeroRect;
  auto& bridge = zg::macos::MacImeBridge::shared();
  const std::string appId = resolveClientBundleId(sender);
  const uint32_t scopeFlags = queryClientInputScopeFlags();
  if (_sessionId == 0) {
    _sessionId = bridge.createSession(_connectionId, appId);
  }
  if (_sessionId != 0) {
    bridge.registerController(_sessionId, self);
    const zg::ipc::WireRect caret = [self queryCaretRectForClient:sender];
    bridge.sendFocus(_connectionId, _sessionId, true, caret, appId, scopeFlags);
    bridge.warmupPopupForCaret(caret);
  }
  if (!bridge.settings().embedPreedit) {
    [self clearMarkedTextForClient:sender];
  }
  bridge.refreshSelectedInputSource();
}

- (void)deactivateServer:(id)sender {
  id<IMKTextInput> client = sender ? sender : _activeClient;
  auto& bridge = zg::macos::MacImeBridge::shared();
  bridge.hideClipboardPopup();
  if (_sessionId != 0) {
    zg::ipc::ResetResponse resetResp{};
    if (bridge.sendReset(_connectionId, _sessionId, resetResp) &&
        !resetResp.commitOrClearUTF8.empty() && client) {
      _hasMarkedText = NO;
      _markedIsGuard = NO;
      [client insertText:nsStringFromUtf8(resetResp.commitOrClearUTF8)
          replacementRange:kEmptyRange];
    }
    [self clearMarkedTextForClient:client];
    bridge.sendFocus(_connectionId, _sessionId, false, _lastCaretRect);
  } else {
    [self clearMarkedTextForClient:client];
  }
  _isActive = NO;
  _hasValidCaretRect = false;
  _lastValidCocoaCaretRect = NSZeroRect;
  bridge.refreshSelectedInputSource();
  [super deactivateServer:sender];
}

- (void)commitComposition:(id)sender {
  id<IMKTextInput> client = sender ? sender : _activeClient;
  if (_sessionId != 0) {
    zg::ipc::ResetResponse resp{};
    if (zg::macos::MacImeBridge::shared().sendReset(_connectionId, _sessionId, resp)) {
      if (!resp.commitOrClearUTF8.empty() && client) {
        _hasMarkedText = NO;
        _markedIsGuard = NO;
        [client insertText:nsStringFromUtf8(resp.commitOrClearUTF8)
            replacementRange:kEmptyRange];
      }
    }
  }
  [self clearMarkedTextForClient:client];
}

- (void)handleServerNotifyKind:(uint32_t)kind param:(uint32_t)param {
  (void)param;
  if (_sessionId == 0) {
    return;
  }
  auto& bridge = zg::macos::MacImeBridge::shared();
  if (kind == zg::ipc::kNotifyPendingCommit) {
    id<IMKTextInput> client = _activeClient;
    for (int i = 0; i < 8; ++i) {
      zg::ipc::PollPendingCommitResponse resp{};
      if (!bridge.pollPendingCommit(_connectionId, _sessionId, resp)) {
        break;
      }
      if (!resp.commitTextUTF8.empty()) {
        if (bridge.isClipboardPopupVisible()) {
          bridge.appendClipboardPopupQuery(resp.commitTextUTF8);
        } else if (client) {
          _hasMarkedText = NO;
          _markedIsGuard = NO;
          [client insertText:nsStringFromUtf8(resp.commitTextUTF8)
              replacementRange:kEmptyRange];
        }
      }
      if (bridge.settings().embedPreedit && !resp.preeditUTF8.empty() && client) {
        NSString* pre = nsStringFromUtf8(resp.preeditUTF8);
        NSDictionary* markAttrs =
            [self markForStyle:kTSMHiliteSelectedRawText atRange:NSMakeRange(0, pre.length)];
        id markedObj = markAttrs
                           ? [[NSAttributedString alloc] initWithString:pre attributes:markAttrs]
                           : static_cast<id>(pre);
        [client setMarkedText:markedObj
               selectionRange:NSMakeRange(pre.length, 0)
             replacementRange:kEmptyRange];
        _hasMarkedText = YES;
        _markedIsGuard = NO;
        _pendingClearMarkedText = NO;
      } else if (!bridge.settings().embedPreedit && bridge.isSessionComposing(_sessionId) && client) {
        [self ensureGuardMarkedTextForClient:client];
      } else {
        [self clearMarkedTextForClient:client];
      }
      if (!resp.hasMore) {
        break;
      }
    }
  } else if (kind == zg::ipc::kNotifyAsciiMode) {
    const auto st = bridge.trayMenuState();
    bridge.showToast(st.asciiMode ? "英" : "中", _lastCaretRect);
  }
}

- (NSMenu*)menu {
  if (!_menu) {
    _menu = [[NSMenu alloc] initWithTitle:@"晢珖"];
  }
  [_menu removeAllItems];
  const auto st = zg::macos::MacImeBridge::shared().trayMenuState();

  NSMenuItem* toggleLang = [[NSMenuItem alloc]
      initWithTitle:(st.asciiMode ? @"切换到中文" : @"切换到英文")
             action:@selector(menuToggleAscii:)
      keyEquivalent:@""];
  toggleLang.target = self;
  [_menu addItem:toggleLang];

  NSString* schemaTitle = @"输入方案：拼音";
  if (st.schema == "zheguang_flypy") {
    schemaTitle = @"输入方案：小鹤双拼";
  } else if (st.schema == "zheguang_ziranma") {
    schemaTitle = @"输入方案：自然码双拼";
  } else if (st.schema == "zheguang_microsoft") {
    schemaTitle = @"输入方案：微软双拼";
  } else if (st.schema == "zheguang_wubi86") {
    schemaTitle = @"输入方案：五笔86";
  } else if (st.schema == "zheguang_wubi86_pinyin") {
    schemaTitle = @"输入方案：五笔拼音";
  }
  NSMenuItem* schemaRoot = [[NSMenuItem alloc] initWithTitle:schemaTitle
                                                      action:nil
                                               keyEquivalent:@""];
  NSMenu* schemaSub = [[NSMenu alloc] initWithTitle:@"输入方案"];
  auto addSchemaItem = [&](NSString* title, const char* schemaId) {
    const bool selected = (!st.asciiMode && st.schema == schemaId);
    NSMenuItem* item = [[NSMenuItem alloc] initWithTitle:title
                                                  action:@selector(menuSelectSchema:)
                                           keyEquivalent:@""];
    item.target = self;
    item.representedObject = [NSString stringWithUTF8String:schemaId];
    item.state = selected ? NSControlStateValueOn : NSControlStateValueOff;
    [schemaSub addItem:item];
  };
  addSchemaItem(@"拼音", "zheguang_pinyin");
  [schemaSub addItem:NSMenuItem.separatorItem];
  addSchemaItem(@"小鹤双拼", "zheguang_flypy");
  addSchemaItem(@"自然码双拼", "zheguang_ziranma");
  addSchemaItem(@"微软双拼", "zheguang_microsoft");
  [schemaSub addItem:NSMenuItem.separatorItem];
  addSchemaItem(@"五笔 86", "zheguang_wubi86");
  addSchemaItem(@"五笔 86 拼音", "zheguang_wubi86_pinyin");
  schemaRoot.submenu = schemaSub;
  [_menu addItem:schemaRoot];

  [_menu addItem:NSMenuItem.separatorItem];

  NSMenuItem* tradItem = [[NSMenuItem alloc]
      initWithTitle:(st.traditional ? @"✓ 繁体输出" : @"繁体输出")
             action:@selector(menuToggleTraditional:)
      keyEquivalent:@""];
  tradItem.target = self;
  [_menu addItem:tradItem];

  NSMenuItem* punctItem = [[NSMenuItem alloc]
      initWithTitle:(st.chinesePunct ? @"✓ 中文标点" : @"中文标点")
             action:@selector(menuToggleChinesePunct:)
      keyEquivalent:@""];
  punctItem.target = self;
  [_menu addItem:punctItem];

  [_menu addItem:NSMenuItem.separatorItem];

  NSMenuItem* deployItem = [[NSMenuItem alloc] initWithTitle:@"重新部署词库"
                                                      action:@selector(menuDeploy:)
                                               keyEquivalent:@""];
  deployItem.target = self;
  [_menu addItem:deployItem];

  NSMenuItem* clipboardItem = [[NSMenuItem alloc] initWithTitle:@"剪贴板历史…"
                                                         action:@selector(menuOpenClipboard:)
                                                  keyEquivalent:@""];
  clipboardItem.target = self;
  [_menu addItem:clipboardItem];

  NSMenuItem* settingsItem = [[NSMenuItem alloc] initWithTitle:@"晢珖设置…"
                                                        action:@selector(menuOpenSettings:)
                                                 keyEquivalent:@","];
  settingsItem.target = self;
  [_menu addItem:settingsItem];

  return _menu;
}

- (void)menuToggleAscii:(id)sender {
  (void)sender;
  auto& bridge = zg::macos::MacImeBridge::shared();
  const auto st = bridge.trayMenuState();
  bridge.engine().switchInputModeFromMenu(!st.asciiMode, st.schema);
}

- (void)menuSelectSchema:(id)sender {
  if (![sender isKindOfClass:[NSMenuItem class]]) {
    return;
  }
  id rep = [(NSMenuItem*)sender representedObject];
  if (![rep isKindOfClass:[NSString class]]) {
    return;
  }
  const char* utf8 = [(NSString*)rep UTF8String];
  if (utf8 != nullptr && utf8[0] != '\0') {
    zg::macos::MacImeBridge::shared().engine().switchInputModeFromMenu(
        /*asciiMode=*/false, std::string(utf8));
  }
}

- (void)menuToggleTraditional:(id)sender {
  (void)sender;
  zg::macos::MacImeBridge::shared().engine().toggleTraditionalFromMenu();
}

- (void)menuToggleChinesePunct:(id)sender {
  (void)sender;
  zg::macos::MacImeBridge::shared().engine().toggleChinesePunctFromMenu();
}

- (void)menuDeploy:(id)sender {
  (void)sender;
  zg::macos::MacImeBridge::shared().engine().triggerManualDeploy();
}

- (void)menuOpenClipboard:(id)sender {
  (void)sender;
  auto& bridge = zg::macos::MacImeBridge::shared();
  bridge.toggleClipboardPopup([self queryCaretRectForClient:_activeClient], self);
}

- (void)menuOpenSettings:(id)sender {
  (void)sender;
  zg::macos::MacImeBridge::shared().openSettingsApp();
}

@end
