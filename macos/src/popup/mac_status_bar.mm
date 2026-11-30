// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "popup/mac_status_bar.h"

#include <algorithm>
#include <cmath>

#include "popup/mac_popup_window.h"
#include "server_engine.h"

@interface ZheGuangStatusBarView : NSView {
  zg::macos::MacStatusBar* _bar;
  NSTrackingArea* _trackingArea;
  NSPoint _dragStartScreen;
  NSPoint _dragStartOrigin;
  BOOL _dragging;
}
- (instancetype)initWithBar:(zg::macos::MacStatusBar*)bar;
- (void)detachBar;
@end

@implementation ZheGuangStatusBarView

- (instancetype)initWithBar:(zg::macos::MacStatusBar*)bar {
  self = [super initWithFrame:NSZeroRect];
  if (self) {
    _bar = bar;
  }
  return self;
}

- (void)detachBar {
  _bar = nullptr;
}

- (BOOL)isFlipped {
  return YES;
}

- (BOOL)acceptsFirstMouse:(NSEvent*)event {
  (void)event;
  return YES;
}

- (void)updateTrackingAreas {
  [super updateTrackingAreas];
  if (_trackingArea) {
    [self removeTrackingArea:_trackingArea];
  }
  _trackingArea = [[NSTrackingArea alloc]
      initWithRect:self.bounds
           options:(NSTrackingMouseMoved | NSTrackingMouseEnteredAndExited |
                    NSTrackingActiveAlways | NSTrackingInVisibleRect)
             owner:self
          userInfo:nil];
  [self addTrackingArea:_trackingArea];
}

- (void)drawRect:(NSRect)dirtyRect {
  (void)dirtyRect;
  if (!_bar) return;
  CGContextRef ctx = NSGraphicsContext.currentContext.CGContext;
  if (ctx) {
    _bar->drawInView(ctx, self.bounds);
  }
}

- (void)mouseMoved:(NSEvent*)event {
  if (!_bar) return;
  NSPoint pt = [self convertPoint:event.locationInWindow fromView:nil];
  _bar->setHoveredButton(_bar->hitTestButton(static_cast<float>(pt.x), static_cast<float>(pt.y)));
}

- (void)mouseExited:(NSEvent*)event {
  (void)event;
  if (_bar) {
    _bar->setHoveredButton(-1);
  }
}

- (void)mouseDown:(NSEvent*)event {
  _dragStartScreen = [self.window convertPointToScreen:event.locationInWindow];
  _dragStartOrigin = self.window.frame.origin;
  _dragging = NO;
}

- (void)mouseDragged:(NSEvent*)event {
  NSPoint cur = [self.window convertPointToScreen:event.locationInWindow];
  const CGFloat dx = cur.x - _dragStartScreen.x;
  const CGFloat dy = cur.y - _dragStartScreen.y;
  if (!_dragging && (std::abs(dx) > 3.0 || std::abs(dy) > 3.0)) {
    _dragging = YES;
  }
  if (_dragging) {
    [self.window setFrameOrigin:NSMakePoint(_dragStartOrigin.x + dx, _dragStartOrigin.y + dy)];
  }
}

- (void)mouseUp:(NSEvent*)event {
  if (!_bar) return;
  if (_dragging) {
    _bar->handleMovedToOrigin(self.window.frame.origin);
    _dragging = NO;
    return;
  }
  NSPoint pt = [self convertPoint:event.locationInWindow fromView:nil];
  const int idx = _bar->hitTestButton(static_cast<float>(pt.x), static_cast<float>(pt.y));
  if (idx >= 0) {
    _bar->handleButtonIndex(idx);
  }
}

@end

namespace zg::macos {
namespace {

constexpr int kBtnCount = 4;  // 中/英, 标点, 繁/简, 全/半
constexpr CGFloat kCellW = 28.0;
constexpr CGFloat kCellH = 26.0;
constexpr CGFloat kPadX = 6.0;
constexpr CGFloat kPadY = 4.0;
constexpr CGFloat kCellGap = 2.0;

CGRect cellRectPt(int idx) {
  const CGFloat x = kPadX + static_cast<CGFloat>(idx) * (kCellW + kCellGap);
  return CGRectMake(x, kPadY, kCellW, kCellH);
}

void setFillColorArgb(CGContextRef ctx, uint32_t argb) {
  const CGFloat a = static_cast<CGFloat>((argb >> 24) & 0xFFu) / 255.0;
  const CGFloat r = static_cast<CGFloat>((argb >> 16) & 0xFFu) / 255.0;
  const CGFloat g = static_cast<CGFloat>((argb >> 8) & 0xFFu) / 255.0;
  const CGFloat b = static_cast<CGFloat>(argb & 0xFFu) / 255.0;
  CGContextSetRGBFillColor(ctx, r, g, b, a);
}

void setStrokeColorArgb(CGContextRef ctx, uint32_t argb) {
  const CGFloat a = static_cast<CGFloat>((argb >> 24) & 0xFFu) / 255.0;
  const CGFloat r = static_cast<CGFloat>((argb >> 16) & 0xFFu) / 255.0;
  const CGFloat g = static_cast<CGFloat>((argb >> 8) & 0xFFu) / 255.0;
  const CGFloat b = static_cast<CGFloat>(argb & 0xFFu) / 255.0;
  CGContextSetRGBStrokeColor(ctx, r, g, b, a);
}

}  // namespace

MacStatusBar::MacStatusBar(zg::server::ServerEngine& engine) : engine_(engine) {
  reloadSkin();
}

MacStatusBar::~MacStatusBar() {
  hideToast();
  if (barView_) {
    [barView_ detachBar];
    barView_ = nil;
  }
  if (barPanel_) {
    [barPanel_ close];
    barPanel_ = nil;
  }
  if (toastPanel_) {
    [toastPanel_ close];
    toastPanel_ = nil;
  }
}

void MacStatusBar::reloadSkin() {
  skinConfig_ = zg::server::loadSkinConfig();
  skin_ = zg::server::resolveEffectiveSkin(skinConfig_, queryMacThemeState());
  if (skinConfig_.package != loadedPkgId_) {
    imageCache_.clear();
    skinPackage_.reset();
    if (!skinConfig_.package.empty()) {
      skinPackage_ = zg::server::loadSkinPackageById(skinConfig_.package);
      if (skinPackage_.has_value() && skinPackage_->statusBar.hasContent()) {
        imageCache_.preloadForStatusBar(*skinPackage_);
      }
    }
    loadedPkgId_ = skinConfig_.package;
  }
}

void MacStatusBar::ensureBarPanel() {
  if (barPanel_) {
    return;
  }
  const CGFloat w = kPadX * 2 + kBtnCount * kCellW + (kBtnCount - 1) * kCellGap;
  const CGFloat h = kPadY * 2 + kCellH;
  barView_ = [[ZheGuangStatusBarView alloc] initWithBar:this];
  barPanel_ = [[NSPanel alloc]
      initWithContentRect:NSMakeRect(0, 0, w, h)
                styleMask:NSWindowStyleMaskBorderless | NSWindowStyleMaskNonactivatingPanel
                  backing:NSBackingStoreBuffered
                    defer:NO];
  barPanel_.level = NSFloatingWindowLevel;
  barPanel_.collectionBehavior = NSWindowCollectionBehaviorCanJoinAllSpaces |
                              NSWindowCollectionBehaviorFullScreenAuxiliary |
                              NSWindowCollectionBehaviorIgnoresCycle;
  barPanel_.opaque = NO;
  barPanel_.backgroundColor = NSColor.clearColor;
  barPanel_.hasShadow = YES;
  barPanel_.hidesOnDeactivate = NO;
  barPanel_.contentView = barView_;
}

void MacStatusBar::layoutBar() {
  ensureBarPanel();
  const CGFloat w = kPadX * 2 + kBtnCount * kCellW + (kBtnCount - 1) * kCellGap;
  const CGFloat h = kPadY * 2 + kCellH;
  NSPoint origin = NSZeroPoint;
  if (skinConfig_.hasSavedStatusbarPos()) {
    const CGFloat scale = NSScreen.mainScreen ? NSScreen.mainScreen.backingScaleFactor : 2.0;
    const RECT px{skinConfig_.statusbarX, skinConfig_.statusbarY,
                  skinConfig_.statusbarX + static_cast<LONG>(std::llround(w * scale)),
                  skinConfig_.statusbarY + static_cast<LONG>(std::llround(h * scale))};
    origin = topLeftPxToCocoaRect(px, scale).origin;
  } else {
    NSScreen* scr = NSScreen.mainScreen ? NSScreen.mainScreen : NSScreen.screens.firstObject;
    const NSRect vf = scr ? scr.visibleFrame : NSMakeRect(0, 0, 1440, 900);
    origin = NSMakePoint(NSMaxX(vf) - w - 24.0, NSMinY(vf) + 24.0);
  }
  [barPanel_ setFrame:NSMakeRect(origin.x, origin.y, w, h) display:NO];
  barView_.frame = NSMakeRect(0, 0, w, h);
  barPanel_.alphaValue = static_cast<CGFloat>(std::clamp(skinConfig_.statusbarOpacityPct, 50, 100)) / 100.0;
}

void MacStatusBar::updateState(const zg::server::TrayMenuState& state, bool composingAnywhere) {
  const bool modeChanged = hasPrevState_ && (state.asciiMode != prevState_.asciiMode ||
                                             state.chinesePunct != prevState_.chinesePunct ||
                                             state.traditional != prevState_.traditional ||
                                             state.fullShape != prevState_.fullShape);
  if (imeActive_ && modeChanged && !composingAnywhere) {
    if (state.asciiMode != prevState_.asciiMode) {
      showModeToast(state.asciiMode ? "英" : "中", {});
    } else if (state.chinesePunct != prevState_.chinesePunct) {
      showModeToast(state.chinesePunct ? "。" : ".", {});
    } else if (state.traditional != prevState_.traditional) {
      showModeToast(state.traditional ? "繁" : "简", {});
    } else if (state.fullShape != prevState_.fullShape) {
      showModeToast(state.fullShape ? "全" : "半", {});
    }
  }
  prevState_ = state;
  hasPrevState_ = true;
  state_ = state;

  const bool shouldShow =
      imeActive_ &&
      ((skinConfig_.statusbarMode == "always") ||
       (skinConfig_.statusbarMode == "skin" && skinPackage_.has_value() &&
        skinPackage_->statusBar.hasContent()));
  if (!shouldShow) {
    hide();
    return;
  }
  layoutBar();
  [barPanel_ orderFrontRegardless];
  [barView_ setNeedsDisplay:YES];
  barVisible_ = true;
}

void MacStatusBar::onSkinSettingsChanged() {
  loadedPkgId_.clear();
  reloadSkin();
  updateState(state_, false);
}

void MacStatusBar::setImeActive(bool active) {
  if (imeActive_ == active) {
    return;
  }
  imeActive_ = active;
  if (!imeActive_) {
    hide();
    hideToast();
    return;
  }
  const bool shouldShow =
      (skinConfig_.statusbarMode == "always") ||
      (skinConfig_.statusbarMode == "skin" && skinPackage_.has_value() &&
       skinPackage_->statusBar.hasContent());
  if (!shouldShow) {
    hide();
    return;
  }
  layoutBar();
  [barPanel_ orderFrontRegardless];
  [barView_ setNeedsDisplay:YES];
  barVisible_ = true;
}

void MacStatusBar::hide() {
  barVisible_ = false;
  if (barPanel_) {
    [barPanel_ orderOut:nil];
  }
}

void MacStatusBar::setHoveredButton(int idx) {
  if (hoveredBtn_ != idx) {
    hoveredBtn_ = idx;
    if (barVisible_ && barView_) {
      [barView_ setNeedsDisplay:YES];
    }
  }
}

int MacStatusBar::hitTestButton(float xPt, float yPt) const {
  for (int i = 0; i < kBtnCount; ++i) {
    if (CGRectContainsPoint(cellRectPt(i), CGPointMake(xPt, yPt))) {
      return i;
    }
  }
  return -1;
}

void MacStatusBar::handleButtonIndex(int idx) {
  switch (idx) {
    case 0:
      engine_.switchInputModeFromMenu(!state_.asciiMode, state_.schema);
      break;
    case 1:
      engine_.toggleChinesePunctFromMenu();
      break;
    case 2:
      engine_.toggleTraditionalFromMenu();
      break;
    case 3:
      engine_.toggleFullShapeFromMenu();
      break;
    default:
      break;
  }
}

void MacStatusBar::handleMovedToOrigin(NSPoint cocoaOrigin) {
  const CGFloat w = barPanel_ ? barPanel_.frame.size.width : 120.0;
  const CGFloat h = barPanel_ ? barPanel_.frame.size.height : 34.0;
  const auto px = cocoaRectToTopLeftPx(NSMakeRect(cocoaOrigin.x, cocoaOrigin.y, w, h));
  skinConfig_.statusbarX = px.left;
  skinConfig_.statusbarY = px.top;
  engine_.saveSkinKeysFromUi({
      {"skin_statusbar_x", std::to_string(px.left)},
      {"skin_statusbar_y", std::to_string(px.top)},
  });
}

void MacStatusBar::drawInView(CGContextRef ctx, NSRect bounds) {
  const CGRect rc = NSRectToCGRect(bounds);
  const CGFloat r = rc.size.height * 0.5;
  CGPathRef bgPath = CGPathCreateWithRoundedRect(rc, r, r, nullptr);
  setFillColorArgb(ctx, skin_.effectiveBackdrop);
  CGContextAddPath(ctx, bgPath);
  CGContextFillPath(ctx);
  CGPathRelease(bgPath);

  if (((skin_.tokens.keyStroke >> 24) & 0xFFu) > 0u) {
    const CGRect borderRc = CGRectInset(rc, 0.5, 0.5);
    CGPathRef borderPath = CGPathCreateWithRoundedRect(borderRc, std::max(0.0, r - 0.5),
                                                      std::max(0.0, r - 0.5), nullptr);
    setStrokeColorArgb(ctx, skin_.tokens.keyStroke);
    CGContextSetLineWidth(ctx, 1.0);
    CGContextAddPath(ctx, borderPath);
    CGContextStrokePath(ctx);
    CGPathRelease(borderPath);
  }

  NSString* labels[kBtnCount] = {
      state_.asciiMode ? @"英" : @"中",
      state_.chinesePunct ? @"。" : @".",
      state_.traditional ? @"繁" : @"简",
      state_.fullShape ? @"全" : @"半",
  };
  NSFont* font = [NSFont systemFontOfSize:13.0 weight:NSFontWeightMedium];
  const uint32_t textArgb = skin_.tokens.candidateText;
  const uint32_t activeArgb = skin_.tokens.candidateHighlight;

  for (int i = 0; i < kBtnCount; ++i) {
    const CGRect cell = cellRectPt(i);
    if (i == hoveredBtn_) {
      CGPathRef pill = CGPathCreateWithRoundedRect(cell, 8.0, 8.0, nullptr);
      setFillColorArgb(ctx, skin_.tokens.keyPressed);
      CGContextAddPath(ctx, pill);
      CGContextFillPath(ctx);
      CGPathRelease(pill);
    }
    const uint32_t fg = (i == 0 && !state_.asciiMode) ? activeArgb : textArgb;
    NSColor* nsColor = [NSColor colorWithSRGBRed:static_cast<CGFloat>((fg >> 16) & 0xFFu) / 255.0
                                           green:static_cast<CGFloat>((fg >> 8) & 0xFFu) / 255.0
                                            blue:static_cast<CGFloat>(fg & 0xFFu) / 255.0
                                           alpha:static_cast<CGFloat>((fg >> 24) & 0xFFu) / 255.0];
    NSMutableParagraphStyle* ps = [[NSMutableParagraphStyle alloc] init];
    ps.alignment = NSTextAlignmentCenter;
    NSDictionary* attrs = @{
        NSFontAttributeName : font,
        NSForegroundColorAttributeName : nsColor,
        NSParagraphStyleAttributeName : ps,
    };
    const NSSize sz = [labels[i] sizeWithAttributes:attrs];
    const NSRect drawRc = NSMakeRect(cell.origin.x,
                                     cell.origin.y + (cell.size.height - sz.height) * 0.5,
                                     cell.size.width, sz.height);
    [labels[i] drawInRect:drawRc withAttributes:attrs];
  }
}

void MacStatusBar::ensureToastPanel() {
  if (toastPanel_) {
    return;
  }
  toastPanel_ = [[NSPanel alloc]
      initWithContentRect:NSMakeRect(0, 0, 56, 36)
                styleMask:NSWindowStyleMaskBorderless | NSWindowStyleMaskNonactivatingPanel
                  backing:NSBackingStoreBuffered
                    defer:NO];
  toastPanel_.level = NSScreenSaverWindowLevel;
  toastPanel_.collectionBehavior = NSWindowCollectionBehaviorCanJoinAllSpaces |
                                   NSWindowCollectionBehaviorFullScreenAuxiliary |
                                   NSWindowCollectionBehaviorIgnoresCycle;
  toastPanel_.opaque = NO;
  toastPanel_.backgroundColor = NSColor.clearColor;
  toastPanel_.ignoresMouseEvents = YES;
  toastPanel_.hasShadow = YES;

  NSVisualEffectView* vfx = [[NSVisualEffectView alloc] initWithFrame:NSMakeRect(0, 0, 56, 36)];
  vfx.material = NSVisualEffectMaterialPopover;
  vfx.state = NSVisualEffectStateActive;
  vfx.wantsLayer = YES;
  vfx.layer.cornerRadius = 10.0;
  vfx.layer.masksToBounds = YES;

  toastLabel_ = [[NSTextField alloc] initWithFrame:NSMakeRect(0, 7, 56, 22)];
  toastLabel_.editable = NO;
  toastLabel_.selectable = NO;
  toastLabel_.bordered = NO;
  toastLabel_.drawsBackground = NO;
  toastLabel_.alignment = NSTextAlignmentCenter;
  toastLabel_.font = [NSFont systemFontOfSize:16.0 weight:NSFontWeightSemibold];
  [vfx addSubview:toastLabel_];
  toastPanel_.contentView = vfx;
}

void MacStatusBar::showModeToast(const std::string& text, const zg::ipc::WireRect& anchorRect) {
  if (text.empty()) {
    return;
  }
  ensureToastPanel();
  NSString* nsText = [NSString stringWithUTF8String:text.c_str()];
  if (!nsText) {
    return;
  }
  toastLabel_.stringValue = nsText;
  const CGFloat w = 56.0;
  const CGFloat h = 36.0;

  NSPoint origin;
  if (anchorRect.right > anchorRect.left || anchorRect.bottom > anchorRect.top) {
    const CGFloat scale = NSScreen.mainScreen ? NSScreen.mainScreen.backingScaleFactor : 2.0;
    const NSRect caretCocoa = topLeftPxToCocoaRect(
        RECT{anchorRect.left, anchorRect.top, anchorRect.right, anchorRect.bottom}, scale);
    origin = NSMakePoint(caretCocoa.origin.x, caretCocoa.origin.y + caretCocoa.size.height + 8.0);
  } else {
    NSScreen* scr = NSScreen.mainScreen ? NSScreen.mainScreen : NSScreen.screens.firstObject;
    const NSRect vf = scr ? scr.visibleFrame : NSMakeRect(0, 0, 1440, 900);
    origin = NSMakePoint(NSMidX(vf) - w * 0.5, NSMinY(vf) + vf.size.height * 0.18);
  }

  [toastPanel_ setFrame:NSMakeRect(origin.x, origin.y, w, h) display:NO];
  toastPanel_.alphaValue = 1.0;
  [toastPanel_ orderFrontRegardless];

  if (toastTimer_) {
    [toastTimer_ invalidate];
    toastTimer_ = nil;
  }
  __block MacStatusBar* raw = this;
  toastTimer_ = [NSTimer timerWithTimeInterval:0.85
                                       repeats:NO
                                         block:^(NSTimer*) {
                                           if (raw) {
                                             raw->hideToast();
                                           }
                                         }];
  [NSRunLoop.mainRunLoop addTimer:toastTimer_ forMode:NSRunLoopCommonModes];
}

void MacStatusBar::hideToast() {
  if (toastTimer_) {
    [toastTimer_ invalidate];
    toastTimer_ = nil;
  }
  if (toastPanel_) {
    [toastPanel_ orderOut:nil];
  }
}

}  // namespace zg::macos
