// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Native macOS Cocoa non-activating spotlight popup for clipboard history search.
// Reuses windows/clipboard/clipboard_popup_logic.{h,cpp} and SkinTokens for visual parity.

#ifndef ZG_MACOS_POPUP_MAC_CLIPBOARD_POPUP_H_
#define ZG_MACOS_POPUP_MAC_CLIPBOARD_POPUP_H_

#import <Cocoa/Cocoa.h>

#include <cstdint>
#include <functional>
#include <string>

#include "clipboard_popup_logic.h"
#include "ipc_protocol.h"

@class ZheGuangClipboardPopupView;

namespace zg::macos {

class MacClipboardPopup final {
 public:
  using CommitCallback = std::function<void(const std::string& utf8Text)>;

  MacClipboardPopup();
  ~MacClipboardPopup();

  MacClipboardPopup(const MacClipboardPopup&) = delete;
  MacClipboardPopup& operator=(const MacClipboardPopup&) = delete;

  void setCommitCallback(CommitCallback cb) { onCommit_ = std::move(cb); }

  void showOrToggle(const zg::ipc::WireRect& caretPx);
  void hide();
  bool isVisible() const { return visible_; }

  // Returns bottom-edge anchor rect (top-left screen px) so IME candidate popup positions below.
  zg::ipc::WireRect searchBarAnchorRectPx() const;

  // Keyboard routing from ZheGuangInputController while popup is open.
  // Control keys (Esc, Return, Up/Down/PgUp/PgDn, Backspace) when not composing.
  bool handleControlKeyEvent(NSEvent* event);
  // Printable text keys (ASCII mode, digits, Space, symbols) when not eaten by Rime.
  bool handleTextKeyEvent(NSEvent* event);
  // Appends committed IME text (e.g. Chinese words from Rime) to the search query.
  void appendQueryUtf8(const std::string& utf8);

  // View drawing & mouse callbacks (main thread).
  void drawInView(CGContextRef ctx, NSRect bounds);
  void handleMouseMovedPt(CGFloat xPt, CGFloat yPt);
  void handleMouseExited();
  void handleMouseUpPt(CGFloat xPt, CGFloat yPt);
  void handleScrollDeltaY(CGFloat deltaY);
  void onCaretBlinkTick();

  // Writes text to macOS NSPasteboard with internal marker so MacSyncBridge ignores re-copy.
  static void writeToPasteboardWithReapplyMarker(const std::string& utf8);

 private:
  struct Palette {
    bool dark = false;
    uint32_t bg = 0xFFFAFAFDu;
    uint32_t border = 0xFFD4D7E2u;
    uint32_t divider = 0xFFE6E8F0u;
    uint32_t text = 0xFF191B23u;
    uint32_t muted = 0xFF747684u;
    uint32_t accent = 0xFF455D97u;
    uint32_t rowSelectedBg = 0xFFE6ECFAu;
    uint32_t rowHoverBg = 0xFFF0F2F8u;
    uint32_t scrollThumb = 0xFFBCC0CEu;
  };

  void ensurePanel();
  void refreshPalette();
  void updatePanelGeometry();
  int hitTestRowPt(CGFloat xPt, CGFloat yPt) const;
  void commitEntryAndHide(const zg::ClipboardHistoryEntry& entry);
  void installOutsideClickMonitor();
  void removeOutsideClickMonitor();
  void startCaretTimer();
  void stopCaretTimer();
  void popLastUtf8Codepoint();

  CommitCallback onCommit_;
  NSPanel* panel_ = nil;
  ZheGuangClipboardPopupView* contentView_ = nil;
  id globalMouseMonitor_ = nil;
  NSTimer* caretTimer_ = nil;

  Palette palette_;
  zg::clipboard_ui::ClipboardPopupModel model_;
  int64_t nowMs_ = 0;
  bool visible_ = false;
  bool caretOn_ = true;
  int hoveredIndex_ = -1;
  CGFloat scrollAccum_ = 0.0;
  NSRect visibleFrame_ = NSMakeRect(0, 0, 1440, 900);
  CGFloat anchorLeftPt_ = 200.0;
  CGFloat anchorTopPt_ = 600.0;  // Cocoa top edge (bottom-left origin)
};

}  // namespace zg::macos

#endif  // ZG_MACOS_POPUP_MAC_CLIPBOARD_POPUP_H_
