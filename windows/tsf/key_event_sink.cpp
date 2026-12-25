// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "edit_session.h"
#include "text_service.h"

#include <new>

namespace zg::tsf {

namespace {

bool isOtherModifierKeyOnly(WPARAM vk) {
  return vk == VK_MENU || vk == VK_LMENU || vk == VK_RMENU ||
         vk == VK_LWIN || vk == VK_RWIN || vk == VK_CAPITAL;
}

bool isShiftVirtualKey(WPARAM vk) {
  return vk == VK_SHIFT || vk == VK_LSHIFT || vk == VK_RSHIFT;
}

bool isCtrlVirtualKey(WPARAM vk) {
  return vk == VK_CONTROL || vk == VK_LCONTROL || vk == VK_RCONTROL;
}

WPARAM resolveTapModifierVk(WPARAM wParam, LPARAM lParam) {
  if (wParam == VK_LSHIFT || wParam == VK_RSHIFT ||
      wParam == VK_LCONTROL || wParam == VK_RCONTROL) {
    return wParam;
  }
  if (wParam == VK_SHIFT) {
    const UINT sc = static_cast<UINT>((lParam >> 16) & 0xFF);
    if (sc != 0) {
      const UINT ex = MapVirtualKeyW(sc, MAPVK_VSC_TO_VK_EX);
      if (ex == VK_LSHIFT || ex == VK_RSHIFT) {
        return static_cast<WPARAM>(ex);
      }
    }
    return VK_SHIFT;
  }
  if (wParam == VK_CONTROL) {
    if ((lParam & 0x01000000L) != 0) {
      return VK_RCONTROL;
    }
    const UINT sc = static_cast<UINT>((lParam >> 16) & 0xFF);
    if (sc != 0) {
      return VK_LCONTROL;
    }
    return VK_CONTROL;
  }
  return 0;
}

WPARAM resolveVoiceKeyVk(WPARAM wParam, LPARAM lParam) {
  const WPARAM tapVk = resolveTapModifierVk(wParam, lParam);
  if (tapVk != 0) {
    return tapVk;
  }
  if (wParam == VK_LMENU || wParam == VK_RMENU) {
    return wParam;
  }
  if (wParam == VK_MENU) {
    return ((lParam & 0x01000000L) != 0) ? VK_RMENU : VK_LMENU;
  }
  return wParam;
}

uint16_t collectModifierFlags(bool isKeyUp, BYTE (&keyState)[256]) {
  if (!GetKeyboardState(keyState)) {
    for (int i = 0; i < 256; ++i) keyState[i] = 0;
  }
  auto isDown = [&](int vk) -> bool {
    return ((GetKeyState(vk) & 0x8000) != 0) || ((keyState[vk] & 0x80) != 0);
  };

  const bool shift = isDown(VK_SHIFT) || isDown(VK_LSHIFT) || isDown(VK_RSHIFT);
  const bool ctrl = isDown(VK_CONTROL) || isDown(VK_LCONTROL) || isDown(VK_RCONTROL);
  const bool alt = isDown(VK_MENU) || isDown(VK_LMENU) || isDown(VK_RMENU);
  const bool super = isDown(VK_LWIN) || isDown(VK_RWIN);
  const bool caps = ((GetKeyState(VK_CAPITAL) & 1) != 0) || ((keyState[VK_CAPITAL] & 1) != 0);

  if (shift) keyState[VK_SHIFT] |= 0x80;
  if (ctrl) keyState[VK_CONTROL] |= 0x80;
  if (alt) keyState[VK_MENU] |= 0x80;
  if (caps) keyState[VK_CAPITAL] |= 0x01;

  uint16_t mods = 0;
  if (shift) mods |= zg::ipc::kModShift;
  if (ctrl) mods |= zg::ipc::kModCtrl;
  if (alt) mods |= zg::ipc::kModAlt;
  if (super) mods |= zg::ipc::kModSuper;
  if (caps) mods |= zg::ipc::kModCapsLock;
  if (isKeyUp) mods |= zg::ipc::kModKeyUp;
  return mods;
}

uint16_t translateAsciiChar(WPARAM wParam, LPARAM lParam, const BYTE (&keyState)[256]) {
  wchar_t buf[8]{};
  const UINT scanCode = static_cast<UINT>((lParam >> 16) & 0xFF);
  // Bit 2 (4) avoids mutating kernel dead-key state on Windows 10 1607+
  const int n = ToUnicode(static_cast<UINT>(wParam), scanCode, keyState, buf, 4, 4);
  if (n == 1 && buf[0] >= 0x20 && buf[0] <= 0x7E) {
    return static_cast<uint16_t>(buf[0]);
  }
  return 0;
}

bool isFallbackPunctVk(WPARAM vk, bool shift) {
  switch (vk) {
    case VK_OEM_1:
    case VK_OEM_PLUS:
    case VK_OEM_COMMA:
    case VK_OEM_MINUS:
    case VK_OEM_PERIOD:
    case VK_OEM_2:
    case VK_OEM_3:
    case VK_OEM_4:
    case VK_OEM_5:
    case VK_OEM_6:
    case VK_OEM_7:
      return true;
    default:
      return shift && vk >= 0x30u && vk <= 0x39u;
  }
}

}  // namespace

IFACEMETHODIMP TextService::OnSetFocus(BOOL fForeground) {
  cachedKey_ = {};
  tapModVk_ = 0;
  tapModAborted_ = false;
  if (!fForeground) {
    unadviseVoiceEditSink();
    unadviseLayoutSink();
    lastFocusedDim_ = nullptr;
    hasKeyActivitySinceReset_ = false;
    popupVisible_ = false;
    lastKeyCaretExact_ = false;
    lastSentCaret_ = {};
    lastInputScopeFlags_ = zg::ipc::kInputScopeNone;
    popupProxy_.hide();
    if (focusSentActive_) {
      focusSentActive_ = false;
      if (ipc_.isConnected()) {
        ipc_.sendFocus(false, {}, false);
      }
    }
    return S_OK;
  }
  if (threadMgr_) {
    ITfDocumentMgr* focusDim = nullptr;
    if (SUCCEEDED(threadMgr_->GetFocus(&focusDim)) && focusDim) {
      // Deduplicate consecutive OnSetFocus(pdim) + OnSetFocus(TRUE) callbacks for the same focus.
      if (!(focusDim == lastFocusedDim_ && focusSentActive_ && !contextDisabled_)) {
        handleFocusDocument(focusDim);
      }
      focusDim->Release();
    }
  }
  return S_OK;
}

IFACEMETHODIMP TextService::OnPreservedKey(ITfContext* /*pic*/, REFGUID /*rguid*/,
                                           BOOL* pfEaten) {
  if (pfEaten) *pfEaten = FALSE;
  return S_OK;
}

HRESULT TextService::handleTestKey(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                                   bool isKeyUp, BOOL* pfEaten) {
  if (!pfEaten) return E_INVALIDARG;
  *pfEaten = FALSE;
  cachedKey_ = {};

  if (static_cast<ULONG_PTR>(GetMessageExtraInfo()) == kSyntheticCaretMoveTag) {
    return S_OK;
  }

  if (isKeyInputDisabled(pic)) {
    popupProxy_.hide();
    lastFocusedDim_ = nullptr;
    hasKeyActivitySinceReset_ = false;
    if ((!contextDisabled_ || focusSentActive_) && ipc_.isConnected()) {
      ipc_.sendFocus(false, {}, false);
    }
    focusSentActive_ = false;
    contextDisabled_ = true;
    lastInputScopeFlags_ = zg::ipc::kInputScopeNone;
    return S_OK;
  }
  contextDisabled_ = false;

  const WPARAM tapVk = resolveTapModifierVk(wParam, lParam);
  const bool isTapMod = (tapVk != 0);
  const WPARAM resolvedVoiceVk = resolveVoiceKeyVk(wParam, lParam);
  const bool isVoiceHoldKey =
      (voiceHoldVk_ != 0 && static_cast<uint16_t>(resolvedVoiceVk) == voiceHoldVk_);
  const bool isKeyRepeat = (!isKeyUp && (lParam & 0x40000000L) != 0);

  if (isKeyUp && !isTapMod && !isVoiceHoldKey) {
    return S_OK;
  }
  if (isOtherModifierKeyOnly(wParam) && !isVoiceHoldKey) {
    if (!isKeyUp) {
      tapModAborted_ = true;
    }
    return S_OK;
  }
  if (isVoiceHoldKey && isKeyUp && !ipc_.isConnected()) {
    return S_OK;
  }

  BYTE keyState[256]{};
  uint16_t mods = collectModifierFlags(isKeyUp, keyState);
  if (isKeyRepeat) {
    mods |= zg::ipc::kModKeyRepeat;
  }
  if (isVoiceHoldKey) {
    mods |= zg::ipc::kModVoiceKey;
  }
  const bool shift = (mods & zg::ipc::kModShift) != 0;
  const bool ctrl = (mods & zg::ipc::kModCtrl) != 0;
  const bool alt = (mods & zg::ipc::kModAlt) != 0;
  const bool super = (mods & zg::ipc::kModSuper) != 0;
  const bool hasShortcutMod = ctrl || alt || super;

  // Track solo Shift / Ctrl tap locally: prevents Ctrl+Shift / Alt+Shift / Win+Shift / Shift+key
  // from accidentally toggling Chinese/English AND avoids 2 IPC round-trips per modifier press.
  bool isSoloTapEvent = false;
  WPARAM recordedTapVk = 0;
  if (isTapMod) {
    const bool isTapShift = isShiftVirtualKey(tapVk);
    const bool otherMods =
        isTapShift ? (ctrl || alt || super) : (shift || alt || super);
    if (!isKeyUp) {
      if (otherMods) {
        tapModAborted_ = true;
      } else if (tapModVk_ == 0) {
        tapModVk_ = tapVk;
        tapModAborted_ = false;
        tapModPressedAtMs_ = GetTickCount64();
      } else if (tapModVk_ != tapVk) {
        tapModAborted_ = true;
      }
      if (!isVoiceHoldKey) {
        return S_OK;
      }
    } else {
      const bool sameFamily =
          (tapModVk_ != 0) &&
          (isTapShift ? isShiftVirtualKey(tapModVk_) : isCtrlVirtualKey(tapModVk_));
      const bool sideMatches =
          sameFamily &&
          (tapModVk_ == tapVk ||
           tapModVk_ == (isTapShift ? VK_SHIFT : VK_CONTROL) ||
           tapVk == (isTapShift ? VK_SHIFT : VK_CONTROL));
      const bool soloTap = sideMatches && !tapModAborted_ && !otherMods &&
                           (GetTickCount64() - tapModPressedAtMs_) <= 500;
      recordedTapVk =
          (tapVk != VK_SHIFT && tapVk != VK_CONTROL) ? tapVk : tapModVk_;
      tapModVk_ = 0;
      tapModAborted_ = false;
      if (soloTap) {
        isSoloTapEvent = true;
        mods |= isTapShift ? zg::ipc::kModShiftTap : zg::ipc::kModCtrlTap;
      } else if (!isVoiceHoldKey) {
        return S_OK;
      }
    }
  } else if (!isKeyUp) {
    tapModAborted_ = true;
  }

  // Modifier combinations only need to be checked when the server is already connected
  // (e.g. for ascii_mode_shortcut, traditional_shortcut, Ctrl+Delete/1..9, Ctrl+Backspace demote);
  // never stall or read surrounding text. Voice hold key always passes through so hold-to-talk works.
  if (!isSoloTapEvent && !isVoiceHoldKey && hasShortcutMod &&
      (isKeyUp || isTapMod || !ipc_.isConnected())) {
    return S_OK;
  }

  const uint16_t wireVk = isVoiceHoldKey
                              ? static_cast<uint16_t>(resolvedVoiceVk)
                              : (isSoloTapEvent ? static_cast<uint16_t>(recordedTapVk)
                                                : static_cast<uint16_t>(wParam));
  zg::ipc::WireKeyEvent ev;
  ev.vkCode = wireVk;
  ev.mods = mods;
  if (!isTapMod && !hasShortcutMod && !isKeyUp && !isVoiceHoldKey) {
    ev.charCode = translateAsciiChar(wParam, lParam, keyState);
  } else if (isVoiceHoldKey && !isKeyUp && !isTapMod && !hasShortcutMod) {
    ev.charCode = translateAsciiChar(wParam, lParam, keyState);
  } else {
    ev.charCode = 0;
  }

  bool readExactCaret = false;
  const bool needCaretForVoicePress = (isVoiceHoldKey && !isKeyUp && !isKeyRepeat);
  if ((!isKeyUp && !isTapMod && !hasShortcutMod) || needCaretForVoicePress) {
    const bool composing = (composition_ != nullptr || popupVisible_);
    const bool isAsciiPunct =
        (ev.charCode >= 0x21 && ev.charCode <= 0x7E &&
         !((ev.charCode >= 'a' && ev.charCode <= 'z') ||
           (ev.charCode >= 'A' && ev.charCode <= 'Z') ||
           (ev.charCode >= '0' && ev.charCode <= '9'))) ||
        (ev.charCode == 0 && isFallbackPunctVk(wParam, shift));
    const bool isBoundaryKey =
        (wParam == VK_BACK || wParam == VK_SPACE || wParam == VK_RETURN ||
         (composing && wParam >= '1' && wParam <= '9'));
    const bool isPasswordField =
        (lastInputScopeFlags_ & zg::ipc::kInputScopePassword) != 0;
    // Query ITfInputScope on composition start (!composing) so browser/Electron/UWP/dialog
    // password fields (IS_PASSWORD without ITfDocumentMgr swap or ES_PASSWORD) are caught
    // BEFORE reading surrounding text.
    const bool readScopeNow = !composing;
    // Read surrounding text on ASCII punctuation, on the first key of a new composition
    // (!composing), and on backspace/commit boundaries — zero extra overhead mid-word.
    const bool needSurrounding =
        !needCaretForVoicePress && !isPasswordField &&
        (isAsciiPunct || !composing || isBoundaryKey);
    ReadContextSession::Result ctxInfo;
    auto* readSession = new (std::nothrow)
        ReadContextSession(this, pic, &ctxInfo, needSurrounding, readScopeNow);
    if (readSession) {
      HRESULT hrSession = S_OK;
      pic->RequestEditSession(clientId_, readSession, TF_ES_SYNC | TF_ES_READ,
                              &hrSession);
      readSession->Release();
    }
    if (readScopeNow && ctxInfo.inputScopeFlags != lastInputScopeFlags_) {
      lastInputScopeFlags_ = ctxInfo.inputScopeFlags;
      if (ipc_.isConnected()) {
        ipc_.sendFocus(true, ctxInfo.caret, clientPopup_, appId_, lastInputScopeFlags_);
      }
    }
    if ((lastInputScopeFlags_ & zg::ipc::kInputScopePassword) != 0) {
      ctxInfo.surroundingBeforeUTF8.clear();
      ctxInfo.surroundingAfterUTF8.clear();
    }
    ev.caret = ctxInfo.caret;
    ev.surroundingBeforeUTF8 = std::move(ctxInfo.surroundingBeforeUTF8);
    ev.surroundingAfterUTF8 = std::move(ctxInfo.surroundingAfterUTF8);
    ev.hasSelection = ctxInfo.hasSelection ? 1 : 0;
    readExactCaret = ctxInfo.exactCaret;
  }

  adviseLayoutSink(pic);
  const bool wasClientPopup = clientPopup_;
  updateHostBand(pic);
  if (clientPopup_ != wasClientPopup && ipc_.isConnected()) {
    ipc_.sendFocus(true, ev.caret, clientPopup_, appId_, lastInputScopeFlags_);
  }

  zg::ipc::KeyEventResponse resp{};
  if (!ipc_.sendKeyEvent(ev, resp)) {
    return S_OK;
  }
  syncVoiceConfigFromHello();
  focusSentActive_ = true;
  hasKeyActivitySinceReset_ = true;
  popupVisible_ = (resp.showPopup != 0);
  if (!isKeyUp && !isTapMod && !hasShortcutMod) {
    lastKeyCaretExact_ = readExactCaret;
    if (ev.caret.left != 0 || ev.caret.top != 0 ||
        ev.caret.right != 0 || ev.caret.bottom != 0) {
      lastSentCaret_ = ev.caret;
    }
  }

  if (clientPopup_) {
    if (resp.showPopup != 0) {
      syncClientPopup();
    } else {
      popupProxy_.hide();
    }
  }

  const bool nextAscii = (resp.asciiMode != 0);
  if (nextAscii != asciiMode_) {
    syncAsciiState(nextAscii, /*updateCompartments=*/true);
  }

  if (resp.eaten != 0) {
    cachedKey_.valid = true;
    cachedKey_.isKeyUp = isKeyUp;
    cachedKey_.wParam = wParam;
    cachedKey_.lParam = lParam;
    cachedKey_.resp = std::move(resp);
    *pfEaten = TRUE;
  }
  return S_OK;
}

HRESULT TextService::handleKey(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                               bool isKeyUp, BOOL* pfEaten) {
  if (!pfEaten) return E_INVALIDARG;
  *pfEaten = FALSE;

  if (!pic) {
    cachedKey_ = {};
    return S_OK;
  }

  // msctf.dll zeroes bits 0..15 (repeat count) and may alter transition bits in OnKeyDown/OnKeyUp
  // compared to OnTestKeyDown/OnTestKeyUp; compare scan code + extended bit (bits 16..24).
  constexpr LPARAM kScanExtMask = 0x01FF0000L;
  if (cachedKey_.valid && cachedKey_.isKeyUp == isKeyUp &&
      cachedKey_.wParam == wParam &&
      ((cachedKey_.lParam ^ lParam) & kScanExtMask) == 0) {
    const zg::ipc::KeyEventResponse resp = std::move(cachedKey_.resp);
    cachedKey_ = {};
    *pfEaten = (resp.eaten != 0) ? TRUE : FALSE;
    if (*pfEaten) {
      const bool hadComp = (composition_ != nullptr);
      applyResponse(pic, resp, /*asyncFallback=*/false);
      if (resp.showPopup != 0 && (!lastKeyCaretExact_ || (!hadComp && composition_ != nullptr))) {
        if (!refreshCaretPosition(pic, /*requireExact=*/true)) {
          scheduleCaretRefresh();
        }
      }
    }
    return S_OK;
  }

  // Fallback when a host calls OnKeyDown/OnKeyUp without OnTestKeyDown/OnTestKeyUp
  BOOL testEaten = FALSE;
  handleTestKey(pic, wParam, lParam, isKeyUp, &testEaten);
  if (testEaten && cachedKey_.valid) {
    const zg::ipc::KeyEventResponse resp = std::move(cachedKey_.resp);
    cachedKey_ = {};
    *pfEaten = TRUE;
    const bool hadComp = (composition_ != nullptr);
    applyResponse(pic, resp, /*asyncFallback=*/false);
    if (resp.showPopup != 0 && (!lastKeyCaretExact_ || (!hadComp && composition_ != nullptr))) {
      if (!refreshCaretPosition(pic, /*requireExact=*/true)) {
        scheduleCaretRefresh();
      }
    }
  }
  return S_OK;
}

IFACEMETHODIMP TextService::OnTestKeyDown(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                                          BOOL* pfEaten) {
  return handleTestKey(pic, wParam, lParam, /*isKeyUp=*/false, pfEaten);
}

IFACEMETHODIMP TextService::OnTestKeyUp(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                                        BOOL* pfEaten) {
  return handleTestKey(pic, wParam, lParam, /*isKeyUp=*/true, pfEaten);
}

IFACEMETHODIMP TextService::OnKeyDown(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                                      BOOL* pfEaten) {
  return handleKey(pic, wParam, lParam, /*isKeyUp=*/false, pfEaten);
}

IFACEMETHODIMP TextService::OnKeyUp(ITfContext* pic, WPARAM wParam, LPARAM lParam,
                                    BOOL* pfEaten) {
  return handleKey(pic, wParam, lParam, /*isKeyUp=*/true, pfEaten);
}

}  // namespace zg::tsf
