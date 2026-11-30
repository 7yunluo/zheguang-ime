// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Native macOS mode-switch toast and floating status bar panel.

#ifndef ZG_MACOS_POPUP_MAC_STATUS_BAR_H_
#define ZG_MACOS_POPUP_MAC_STATUS_BAR_H_

#import <Cocoa/Cocoa.h>
#include <cstdint>
#include <string>

#include "popup/mac_image_cache.h"
#include "skin_package.h"
#include "skin_settings.h"
#include "skin_tokens.h"
#include "tray_icon.h"

@class ZheGuangStatusBarView;

namespace zg::server {
class ServerEngine;
}

namespace zg::macos {

class MacStatusBar final {
 public:
  explicit MacStatusBar(zg::server::ServerEngine& engine);
  ~MacStatusBar();

  MacStatusBar(const MacStatusBar&) = delete;
  MacStatusBar& operator=(const MacStatusBar&) = delete;

  void updateState(const zg::server::TrayMenuState& state, bool composingAnywhere);
  void onSkinSettingsChanged();
  void setImeActive(bool active);
  bool isImeActive() const { return imeActive_; }
  void showModeToast(const std::string& text, const zg::ipc::WireRect& anchorRect);
  void hide();

  // Internal UI callbacks
  void drawInView(CGContextRef ctx, NSRect bounds);
  void handleButtonIndex(int idx);
  void handleMovedToOrigin(NSPoint cocoaOrigin);
  int hitTestButton(float xPt, float yPt) const;
  int hoveredButton() const { return hoveredBtn_; }
  void setHoveredButton(int idx);

 private:
  void ensureBarPanel();
  void ensureToastPanel();
  void reloadSkin();
  void layoutBar();
  void hideToast();

  zg::server::ServerEngine& engine_;
  zg::server::TrayMenuState state_;
  zg::server::SkinConfig skinConfig_;
  zg::SkinTokens skin_;
  std::optional<zg::server::SkinPackage> skinPackage_;
  std::string loadedPkgId_;
  MacImageCache imageCache_;

  NSPanel* barPanel_ = nil;
  ZheGuangStatusBarView* barView_ = nil;
  bool imeActive_ = false;
  bool barVisible_ = false;
  int hoveredBtn_ = -1;

  NSPanel* toastPanel_ = nil;
  NSTextField* toastLabel_ = nil;
  NSTimer* toastTimer_ = nil;
  bool hasPrevState_ = false;
  zg::server::TrayMenuState prevState_{};
};

}  // namespace zg::macos

#endif  // ZG_MACOS_POPUP_MAC_STATUS_BAR_H_
