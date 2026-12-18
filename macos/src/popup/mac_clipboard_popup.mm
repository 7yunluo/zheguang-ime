// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "popup/mac_clipboard_popup.h"

#include <Carbon/Carbon.h>

#include <algorithm>
#include <cmath>

#include "core/clipboard_history.h"
#include "core/paths.h"
#include "popup/mac_popup_window.h"
#include "skin_settings.h"
#include "skin_tokens.h"

@interface ZheGuangClipboardPopupView : NSView {
  zg::macos::MacClipboardPopup* _owner;
  NSTrackingArea* _trackingArea;
}
- (instancetype)initWithOwner:(zg::macos::MacClipboardPopup*)owner;
- (void)detachOwner;
@end

@implementation ZheGuangClipboardPopupView

- (instancetype)initWithOwner:(zg::macos::MacClipboardPopup*)owner {
  self = [super initWithFrame:NSZeroRect];
  if (self) {
    _owner = owner;
  }
  return self;
}

- (void)detachOwner {
  _owner = nullptr;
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
  NSTrackingAreaOptions opts = NSTrackingMouseMoved | NSTrackingMouseEnteredAndExited |
                               NSTrackingActiveAlways | NSTrackingInVisibleRect;
  _trackingArea = [[NSTrackingArea alloc] initWithRect:self.bounds
                                               options:opts
                                                 owner:self
                                              userInfo:nil];
  [self addTrackingArea:_trackingArea];
}

- (void)drawRect:(NSRect)dirtyRect {
  (void)dirtyRect;
  if (!_owner) {
    return;
  }
  CGContextRef ctx = NSGraphicsContext.currentContext.CGContext;
  if (!ctx) {
    return;
  }
  _owner->drawInView(ctx, self.bounds);
}

- (void)mouseMoved:(NSEvent*)event {
  if (!_owner) return;
  NSPoint pt = [self convertPoint:event.locationInWindow fromView:nil];
  _owner->handleMouseMovedPt(pt.x, pt.y);
}

- (void)mouseExited:(NSEvent*)event {
  (void)event;
  if (_owner) {
    _owner->handleMouseExited();
  }
}

- (void)mouseUp:(NSEvent*)event {
  if (!_owner) return;
  NSPoint pt = [self convertPoint:event.locationInWindow fromView:nil];
  _owner->handleMouseUpPt(pt.x, pt.y);
}

- (void)scrollWheel:(NSEvent*)event {
  if (_owner) {
    _owner->handleScrollDeltaY(event.scrollingDeltaY);
  }
}

@end

namespace zg::macos {
namespace {

using zg::clipboard_ui::EnterAction;
using zg::clipboard_ui::PopupMetricsDp;

NSColor* nsColorFromArgb(uint32_t argb) {
  const CGFloat a = static_cast<CGFloat>((argb >> 24) & 0xFFu) / 255.0;
  const CGFloat r = static_cast<CGFloat>((argb >> 16) & 0xFFu) / 255.0;
  const CGFloat g = static_cast<CGFloat>((argb >> 8) & 0xFFu) / 255.0;
  const CGFloat b = static_cast<CGFloat>(argb & 0xFFu) / 255.0;
  return [NSColor colorWithSRGBRed:r green:g blue:b alpha:a];
}

void setFillArgb(CGContextRef ctx, uint32_t argb) {
  const CGFloat a = static_cast<CGFloat>((argb >> 24) & 0xFFu) / 255.0;
  const CGFloat r = static_cast<CGFloat>((argb >> 16) & 0xFFu) / 255.0;
  const CGFloat g = static_cast<CGFloat>((argb >> 8) & 0xFFu) / 255.0;
  const CGFloat b = static_cast<CGFloat>(argb & 0xFFu) / 255.0;
  CGContextSetRGBFillColor(ctx, r, g, b, a);
}

void setStrokeArgb(CGContextRef ctx, uint32_t argb) {
  const CGFloat a = static_cast<CGFloat>((argb >> 24) & 0xFFu) / 255.0;
  const CGFloat r = static_cast<CGFloat>((argb >> 16) & 0xFFu) / 255.0;
  const CGFloat g = static_cast<CGFloat>((argb >> 8) & 0xFFu) / 255.0;
  const CGFloat b = static_cast<CGFloat>(argb & 0xFFu) / 255.0;
  CGContextSetRGBStrokeColor(ctx, r, g, b, a);
}

NSString* nsStringUtf8(const std::string& utf8) {
  if (utf8.empty()) {
    return @"";
  }
  NSString* s = [[NSString alloc] initWithBytes:utf8.data()
                                         length:utf8.size()
                                       encoding:NSUTF8StringEncoding];
  return s ? s : @"";
}

NSScreen* screenContainingPoint(NSPoint pt) {
  for (NSScreen* scr in NSScreen.screens) {
    if (NSPointInRect(pt, scr.frame)) {
      return scr;
    }
  }
  return NSScreen.mainScreen ? NSScreen.mainScreen : NSScreen.screens.firstObject;
}

}  // namespace

MacClipboardPopup::MacClipboardPopup() = default;

MacClipboardPopup::~MacClipboardPopup() {
  hide();
  if (contentView_) {
    [contentView_ detachOwner];
    contentView_ = nil;
  }
  if (panel_) {
    [panel_ close];
    panel_ = nil;
  }
}

void MacClipboardPopup::ensurePanel() {
  if (panel_) {
    return;
  }
  const NSRect initial = NSMakeRect(
      0, 0, PopupMetricsDp::kWindowWidth, PopupMetricsDp::kSearchBarHeight);
  panel_ = [[NSPanel alloc] initWithContentRect:initial
                                      styleMask:(NSWindowStyleMaskBorderless |
                                                 NSWindowStyleMaskNonactivatingPanel)
                                        backing:NSBackingStoreBuffered
                                          defer:NO];
  panel_.level = NSPopUpMenuWindowLevel;
  panel_.collectionBehavior = NSWindowCollectionBehaviorCanJoinAllSpaces |
                              NSWindowCollectionBehaviorFullScreenAuxiliary |
                              NSWindowCollectionBehaviorTransient |
                              NSWindowCollectionBehaviorIgnoresCycle;
  panel_.opaque = NO;
  panel_.backgroundColor = NSColor.clearColor;
  panel_.hasShadow = YES;
  panel_.hidesOnDeactivate = NO;
  panel_.acceptsMouseMovedEvents = YES;

  contentView_ = [[ZheGuangClipboardPopupView alloc] initWithOwner:this];
  contentView_.frame = initial;
  panel_.contentView = contentView_;
}

void MacClipboardPopup::refreshPalette() {
  const auto skinCfg = zg::server::loadSkinConfig();
  const auto sysTheme = queryMacThemeState();
  const bool dark = zg::server::resolveIsDark(skinCfg, sysTheme);
  const zg::SkinTokens st = zg::server::resolveEffectiveSkin(skinCfg, sysTheme);

  palette_.dark = dark;
  const uint32_t bgArgb = zg::ColorMath::opaque(st.effectiveBackdrop);
  const uint32_t textArgb = zg::ColorContrast::readableOn(bgArgb, st.tokens.keyText);
  const uint32_t accentArgb = zg::ColorContrast::accentOn(bgArgb, st.tokens.candidateHighlight);
  palette_.bg = bgArgb;
  palette_.text = textArgb;
  palette_.accent = accentArgb;
  palette_.muted = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.56f : 0.52f);
  palette_.border = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.18f : 0.14f);
  palette_.divider = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.12f : 0.09f);
  palette_.rowSelectedBg = zg::ColorContrast::blend(bgArgb, accentArgb, dark ? 0.24f : 0.14f);
  palette_.rowHoverBg = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.08f : 0.05f);
  palette_.scrollThumb = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.28f : 0.22f);
}

void MacClipboardPopup::showOrToggle(const zg::ipc::WireRect& caretPx) {
  if (visible_) {
    hide();
    return;
  }
  ensurePanel();
  refreshPalette();

  model_ = zg::clipboard_ui::ClipboardPopupModel{};
  zg::ClipboardHistoryStore store;
  model_.setEntries(store.load());
  nowMs_ = zg::clipboardNowEpochMs();
  hoveredIndex_ = -1;
  scrollAccum_ = 0.0;
  caretOn_ = true;

  const CGFloat w = static_cast<CGFloat>(PopupMetricsDp::kWindowWidth);
  const CGFloat maxExpandedH = static_cast<CGFloat>(
      PopupMetricsDp::kSearchBarHeight + PopupMetricsDp::kDividerHeight +
      PopupMetricsDp::kListPadTop +
      PopupMetricsDp::kMaxVisibleRows * PopupMetricsDp::kRowHeight +
      PopupMetricsDp::kListPadBottom);
  const CGFloat margin = 12.0;

  const bool hasCaret = (caretPx.right > caretPx.left || caretPx.bottom > caretPx.top);
  NSScreen* scr = nil;
  NSRect caretCocoa = NSZeroRect;
  if (hasCaret) {
    const CGFloat scale = NSScreen.mainScreen ? NSScreen.mainScreen.backingScaleFactor : 2.0;
    caretCocoa = topLeftPxToCocoaRect(
        RECT{caretPx.left, caretPx.top, caretPx.right, caretPx.bottom}, scale);
    scr = screenContainingPoint(caretCocoa.origin);
  } else {
    scr = screenContainingPoint(NSEvent.mouseLocation);
  }
  visibleFrame_ = scr ? scr.visibleFrame : NSMakeRect(0, 0, 1440, 900);

  if (hasCaret) {
    anchorLeftPt_ = caretCocoa.origin.x - 16.0;
    // Place just below the caret line; if insufficient space below, keep room above bottom edge.
    anchorTopPt_ = caretCocoa.origin.y - 8.0;
    if (anchorTopPt_ - maxExpandedH < NSMinY(visibleFrame_) + margin) {
      anchorTopPt_ = std::min(NSMaxY(visibleFrame_) - margin,
                              NSMinY(visibleFrame_) + margin + maxExpandedH);
    }
  } else {
    anchorLeftPt_ = NSMinX(visibleFrame_) + (visibleFrame_.size.width - w) * 0.5;
    anchorTopPt_ = NSMaxY(visibleFrame_) - visibleFrame_.size.height * 0.24;
  }

  anchorLeftPt_ = std::clamp(anchorLeftPt_,
                             NSMinX(visibleFrame_) + margin,
                             std::max(NSMinX(visibleFrame_) + margin,
                                      NSMaxX(visibleFrame_) - margin - w));
  anchorTopPt_ = std::clamp(anchorTopPt_,
                            NSMinY(visibleFrame_) + margin + PopupMetricsDp::kSearchBarHeight,
                            NSMaxY(visibleFrame_) - margin);

  visible_ = true;
  updatePanelGeometry();
  [panel_ orderFrontRegardless];
  installOutsideClickMonitor();
  startCaretTimer();
}

void MacClipboardPopup::hide() {
  if (!visible_) {
    return;
  }
  visible_ = false;
  removeOutsideClickMonitor();
  stopCaretTimer();
  if (panel_) {
    [panel_ orderOut:nil];
  }
}

zg::ipc::WireRect MacClipboardPopup::searchBarAnchorRectPx() const {
  if (!panel_ || !visible_) {
    return {};
  }
  const NSRect frame = panel_.frame;
  const NSRect barCocoa = NSMakeRect(
      frame.origin.x + 12.0,
      NSMaxY(frame) - PopupMetricsDp::kSearchBarHeight,
      frame.size.width - 24.0,
      PopupMetricsDp::kSearchBarHeight);
  return cocoaRectToTopLeftPx(barCocoa, panel_.screen);
}

void MacClipboardPopup::updatePanelGeometry() {
  if (!panel_) {
    return;
  }
  const CGFloat w = static_cast<CGFloat>(PopupMetricsDp::kWindowWidth);
  const CGFloat h = static_cast<CGFloat>(model_.desiredHeightDp());
  const CGFloat margin = 12.0;
  CGFloat bottomY = anchorTopPt_ - h;
  if (bottomY < NSMinY(visibleFrame_) + margin) {
    bottomY = NSMinY(visibleFrame_) + margin;
  }
  const NSRect frame = NSMakeRect(anchorLeftPt_, bottomY, w, h);
  [panel_ setFrame:frame display:YES];
  contentView_.frame = NSMakeRect(0, 0, w, h);
  [contentView_ setNeedsDisplay:YES];
}

void MacClipboardPopup::installOutsideClickMonitor() {
  removeOutsideClickMonitor();
  __block MacClipboardPopup* raw = this;
  globalMouseMonitor_ = [NSEvent
      addGlobalMonitorForEventsMatchingMask:(NSEventMaskLeftMouseDown | NSEventMaskRightMouseDown)
                                    handler:^(NSEvent*) {
                                      if (!raw || !raw->visible_ || !raw->panel_) {
                                        return;
                                      }
                                      if (!NSPointInRect(NSEvent.mouseLocation, raw->panel_.frame)) {
                                        raw->hide();
                                      }
                                    }];
}

void MacClipboardPopup::removeOutsideClickMonitor() {
  if (globalMouseMonitor_) {
    [NSEvent removeMonitor:globalMouseMonitor_];
    globalMouseMonitor_ = nil;
  }
}

void MacClipboardPopup::startCaretTimer() {
  stopCaretTimer();
  __block MacClipboardPopup* raw = this;
  caretTimer_ = [NSTimer timerWithTimeInterval:0.55
                                       repeats:YES
                                         block:^(NSTimer*) {
                                           if (raw) {
                                             raw->onCaretBlinkTick();
                                           }
                                         }];
  [NSRunLoop.mainRunLoop addTimer:caretTimer_ forMode:NSRunLoopCommonModes];
}

void MacClipboardPopup::stopCaretTimer() {
  if (caretTimer_) {
    [caretTimer_ invalidate];
    caretTimer_ = nil;
  }
}

void MacClipboardPopup::onCaretBlinkTick() {
  if (!visible_) {
    return;
  }
  caretOn_ = !caretOn_;
  [contentView_ setNeedsDisplay:YES];
}

void MacClipboardPopup::popLastUtf8Codepoint() {
  std::string q = model_.query();
  if (q.empty()) {
    return;
  }
  size_t len = q.size();
  while (len > 0 && (static_cast<unsigned char>(q[len - 1]) & 0xC0u) == 0x80u) {
    --len;
  }
  if (len > 0) {
    --len;
  }
  q.resize(len);
  const int prevH = model_.desiredHeightDp();
  if (model_.onQueryChanged(q)) {
    hoveredIndex_ = -1;
    caretOn_ = true;
    if (model_.desiredHeightDp() != prevH) {
      updatePanelGeometry();
    } else {
      [contentView_ setNeedsDisplay:YES];
    }
  }
}

void MacClipboardPopup::appendQueryUtf8(const std::string& utf8) {
  if (!visible_ || utf8.empty()) {
    return;
  }
  std::string q = model_.query();
  if (q.size() + utf8.size() > 256) {
    return;
  }
  q += utf8;
  const int prevH = model_.desiredHeightDp();
  if (model_.onQueryChanged(q)) {
    hoveredIndex_ = -1;
    caretOn_ = true;
    if (model_.desiredHeightDp() != prevH) {
      updatePanelGeometry();
    } else {
      [contentView_ setNeedsDisplay:YES];
    }
  }
}

bool MacClipboardPopup::handleControlKeyEvent(NSEvent* event) {
  if (!visible_ || !event) {
    return false;
  }
  const uint16_t kc = event.keyCode;
  const NSEventModifierFlags mods = event.modifierFlags;
  switch (kc) {
    case kVK_Escape:
      hide();
      return true;
    case kVK_Return:
    case kVK_ANSI_KeypadEnter: {
      const int prevH = model_.desiredHeightDp();
      const EnterAction act = model_.onEnterKey();
      if (act == EnterAction::ExpandList) {
        hoveredIndex_ = -1;
        if (model_.desiredHeightDp() != prevH) {
          updatePanelGeometry();
        } else {
          [contentView_ setNeedsDisplay:YES];
        }
      } else if (act == EnterAction::PasteSelected) {
        if (const auto* entry = model_.selectedEntry()) {
          commitEntryAndHide(*entry);
        }
      }
      return true;
    }
    case kVK_DownArrow: {
      const int prevH = model_.desiredHeightDp();
      if (model_.moveSelection(+1)) {
        hoveredIndex_ = -1;
        if (model_.desiredHeightDp() != prevH) {
          updatePanelGeometry();
        } else {
          [contentView_ setNeedsDisplay:YES];
        }
      }
      return true;
    }
    case kVK_UpArrow: {
      if (model_.moveSelection(-1)) {
        hoveredIndex_ = -1;
        [contentView_ setNeedsDisplay:YES];
      }
      return true;
    }
    case kVK_PageDown: {
      const int prevH = model_.desiredHeightDp();
      if (model_.moveSelection(+PopupMetricsDp::kMaxVisibleRows)) {
        hoveredIndex_ = -1;
        if (model_.desiredHeightDp() != prevH) {
          updatePanelGeometry();
        } else {
          [contentView_ setNeedsDisplay:YES];
        }
      }
      return true;
    }
    case kVK_PageUp: {
      if (model_.moveSelection(-PopupMetricsDp::kMaxVisibleRows)) {
        hoveredIndex_ = -1;
        [contentView_ setNeedsDisplay:YES];
      }
      return true;
    }
    case kVK_Delete: {
      if ((mods & NSEventModifierFlagCommand) != 0) {
        const int prevH = model_.desiredHeightDp();
        if (model_.onQueryChanged("")) {
          hoveredIndex_ = -1;
          caretOn_ = true;
          if (model_.desiredHeightDp() != prevH) {
            updatePanelGeometry();
          } else {
            [contentView_ setNeedsDisplay:YES];
          }
        }
      } else {
        popLastUtf8Codepoint();
      }
      return true;
    }
    default:
      return false;
  }
}

bool MacClipboardPopup::handleTextKeyEvent(NSEvent* event) {
  if (!visible_ || !event) {
    return false;
  }
  const NSEventModifierFlags mods = event.modifierFlags;
  if ((mods & (NSEventModifierFlagCommand | NSEventModifierFlagControl)) != 0) {
    return false;
  }
  NSString* chars = event.characters;
  if (!chars || chars.length == 0) {
    return false;
  }
  const unichar ch = [chars characterAtIndex:0];
  if (ch < 0x20 || ch == 0x7F || (ch >= 0xF700 && ch <= 0xF8FF)) {
    return false;
  }
  const char* utf8 = chars.UTF8String;
  if (!utf8 || utf8[0] == '\0') {
    return false;
  }
  appendQueryUtf8(utf8);
  return true;
}

void MacClipboardPopup::writeToPasteboardWithReapplyMarker(const std::string& utf8) {
  @autoreleasepool {
    NSPasteboard* pb = NSPasteboard.generalPasteboard;
    if (!pb) {
      return;
    }
    NSString* str = nsStringUtf8(utf8);
    [pb clearContents];
    [pb declareTypes:@[ NSPasteboardTypeString, @"dev.yunluo.zheguang.historyReapply" ] owner:nil];
    [pb setString:str forType:NSPasteboardTypeString];
    [pb setData:[NSData dataWithBytes:"1" length:1] forType:@"dev.yunluo.zheguang.historyReapply"];
  }
}

void MacClipboardPopup::commitEntryAndHide(const zg::ClipboardHistoryEntry& entry) {
  const std::string text = entry.text;
  hide();
  writeToPasteboardWithReapplyMarker(text);
  if (onCommit_) {
    onCommit_(text);
  }
}

int MacClipboardPopup::hitTestRowPt(CGFloat xPt, CGFloat yPt) const {
  if (!model_.isExpanded() || model_.filtered().empty()) {
    return -1;
  }
  const CGFloat listTop = PopupMetricsDp::kSearchBarHeight + PopupMetricsDp::kDividerHeight +
                          PopupMetricsDp::kListPadTop;
  const CGFloat rowH = PopupMetricsDp::kRowHeight;
  const int vis = model_.visibleRowCount();
  if (xPt < 4.0 || xPt > PopupMetricsDp::kWindowWidth - 4.0) {
    return -1;
  }
  if (yPt < listTop || yPt >= listTop + vis * rowH) {
    return -1;
  }
  const int localRow = static_cast<int>((yPt - listTop) / rowH);
  const int idx = model_.scrollOffset() + localRow;
  if (idx < 0 || idx >= static_cast<int>(model_.filtered().size())) {
    return -1;
  }
  return idx;
}

void MacClipboardPopup::handleMouseMovedPt(CGFloat xPt, CGFloat yPt) {
  const int hit = hitTestRowPt(xPt, yPt);
  bool dirty = false;
  if (hit != hoveredIndex_) {
    hoveredIndex_ = hit;
    dirty = true;
  }
  if (hit >= 0 && model_.setSelectedIndex(hit)) {
    dirty = true;
  }
  if (dirty) {
    [contentView_ setNeedsDisplay:YES];
  }
}

void MacClipboardPopup::handleMouseExited() {
  if (hoveredIndex_ != -1) {
    hoveredIndex_ = -1;
    [contentView_ setNeedsDisplay:YES];
  }
}

void MacClipboardPopup::handleMouseUpPt(CGFloat xPt, CGFloat yPt) {
  const int hit = hitTestRowPt(xPt, yPt);
  if (hit >= 0 && hit < static_cast<int>(model_.filtered().size())) {
    commitEntryAndHide(model_.filtered()[static_cast<size_t>(hit)]);
  }
}

void MacClipboardPopup::handleScrollDeltaY(CGFloat deltaY) {
  if (!model_.isExpanded() || model_.filtered().empty()) {
    return;
  }
  scrollAccum_ += deltaY;
  constexpr CGFloat kStep = 14.0;
  int rows = 0;
  while (scrollAccum_ >= kStep) {
    rows -= 1;
    scrollAccum_ -= kStep;
  }
  while (scrollAccum_ <= -kStep) {
    rows += 1;
    scrollAccum_ += kStep;
  }
  if (rows != 0 && model_.scrollByRows(rows)) {
    [contentView_ setNeedsDisplay:YES];
  }
}

void MacClipboardPopup::drawInView(CGContextRef ctx, NSRect bounds) {
  const CGRect rc = NSRectToCGRect(bounds);
  const CGFloat w = rc.size.width;
  const CGFloat h = rc.size.height;
  const CGFloat cornerR = 12.0;

  // Rounded window backdrop + crisp 1px border
  CGPathRef bgPath = CGPathCreateWithRoundedRect(rc, cornerR, cornerR, nullptr);
  setFillArgb(ctx, palette_.bg);
  CGContextAddPath(ctx, bgPath);
  CGContextFillPath(ctx);
  CGPathRelease(bgPath);

  CGPathRef borderPath =
      CGPathCreateWithRoundedRect(CGRectInset(rc, 0.5, 0.5), cornerR - 0.5, cornerR - 0.5, nullptr);
  setStrokeArgb(ctx, palette_.border);
  CGContextSetLineWidth(ctx, 1.0);
  CGContextAddPath(ctx, borderPath);
  CGContextStrokePath(ctx);
  CGPathRelease(borderPath);

  const CGFloat barH = PopupMetricsDp::kSearchBarHeight;

  // Minimalist magnifying glass icon on the left
  {
    setStrokeArgb(ctx, palette_.muted);
    CGContextSetLineWidth(ctx, 1.6);
    CGContextSetLineCap(ctx, kCGLineCapRound);
    const CGFloat cx = 20.0;
    const CGFloat cy = barH * 0.5 - 1.0;
    const CGFloat r = 5.0;
    CGContextStrokeEllipseInRect(ctx, CGRectMake(cx - r, cy - r, r * 2.0, r * 2.0));
    CGContextMoveToPoint(ctx, cx + 3.6, cy + 3.6);
    CGContextAddLineToPoint(ctx, cx + 7.5, cy + 7.5);
    CGContextStrokePath(ctx);
  }

  // Right-side count badge
  NSFont* metaFont = [NSFont systemFontOfSize:11.0 weight:NSFontWeightRegular];
  NSFont* searchFont = [NSFont systemFontOfSize:14.0 weight:NSFontWeightRegular];
  NSFont* rowFont = [NSFont systemFontOfSize:13.5 weight:NSFontWeightRegular];

  {
    const size_t total = model_.allEntries().size();
    NSString* badge = nil;
    if (!model_.isExpanded()) {
      badge = total > 0 ? [NSString stringWithFormat:@"%zu 条", total] : @"空";
    } else if (!model_.query().empty()) {
      badge = [NSString stringWithFormat:@"%zu/%zu", model_.filtered().size(), total];
    } else {
      badge = [NSString stringWithFormat:@"%zu 条", total];
    }
    NSMutableParagraphStyle* ps = [[NSMutableParagraphStyle alloc] init];
    ps.alignment = NSTextAlignmentRight;
    ps.lineBreakMode = NSLineBreakByTruncatingTail;
    NSDictionary* attrs = @{
      NSFontAttributeName : metaFont,
      NSForegroundColorAttributeName : nsColorFromArgb(palette_.muted),
      NSParagraphStyleAttributeName : ps,
    };
    const NSSize sz = [badge sizeWithAttributes:attrs];
    [badge drawInRect:NSMakeRect(w - 68.0, (barH - sz.height) * 0.5, 56.0, sz.height)
       withAttributes:attrs];
  }

  // Search query or placeholder + blinking caret
  {
    const CGFloat textLeft = 36.0;
    const CGFloat textWidth = std::max<CGFloat>(60.0, w - textLeft - 72.0);
    NSMutableParagraphStyle* ps = [[NSMutableParagraphStyle alloc] init];
    ps.lineBreakMode = NSLineBreakByTruncatingHead;
    if (model_.query().empty()) {
      NSString* placeholder = @"搜索剪贴板…（回车展开）";
      NSDictionary* attrs = @{
        NSFontAttributeName : searchFont,
        NSForegroundColorAttributeName : nsColorFromArgb(palette_.muted),
        NSParagraphStyleAttributeName : ps,
      };
      const NSSize sz = [placeholder sizeWithAttributes:attrs];
      [placeholder drawInRect:NSMakeRect(textLeft, (barH - sz.height) * 0.5, textWidth, sz.height)
               withAttributes:attrs];
      if (caretOn_) {
        setFillArgb(ctx, palette_.accent);
        CGContextFillRect(ctx, CGRectMake(textLeft, (barH - 16.0) * 0.5, 1.5, 16.0));
      }
    } else {
      NSString* q = nsStringUtf8(model_.query());
      NSDictionary* attrs = @{
        NSFontAttributeName : searchFont,
        NSForegroundColorAttributeName : nsColorFromArgb(palette_.text),
        NSParagraphStyleAttributeName : ps,
      };
      const NSSize sz = [q sizeWithAttributes:attrs];
      [q drawInRect:NSMakeRect(textLeft, (barH - sz.height) * 0.5, textWidth, sz.height)
          withAttributes:attrs];
      if (caretOn_) {
        const CGFloat caretX = textLeft + std::min(sz.width + 1.0, textWidth);
        setFillArgb(ctx, palette_.accent);
        CGContextFillRect(ctx, CGRectMake(caretX, (barH - 16.0) * 0.5, 1.5, 16.0));
      }
    }
  }

  if (!model_.isExpanded()) {
    return;
  }

  // Hairline divider
  const CGFloat divH = PopupMetricsDp::kDividerHeight;
  setFillArgb(ctx, palette_.divider);
  CGContextFillRect(ctx, CGRectMake(10.0, barH, w - 20.0, divH));

  const CGFloat listTop = barH + divH;
  if (model_.filtered().empty()) {
    NSString* msg = model_.allEntries().empty() ? @"暂无剪贴板记录" : @"没有找到匹配内容";
    NSMutableParagraphStyle* ps = [[NSMutableParagraphStyle alloc] init];
    ps.alignment = NSTextAlignmentCenter;
    NSDictionary* attrs = @{
      NSFontAttributeName : rowFont,
      NSForegroundColorAttributeName : nsColorFromArgb(palette_.muted),
      NSParagraphStyleAttributeName : ps,
    };
    const NSSize sz = [msg sizeWithAttributes:attrs];
    [msg drawInRect:NSMakeRect(14.0, listTop + (h - listTop - sz.height) * 0.5, w - 28.0, sz.height)
        withAttributes:attrs];
    return;
  }

  const CGFloat rowH = PopupMetricsDp::kRowHeight;
  const CGFloat padTop = PopupMetricsDp::kListPadTop;
  const int vis = model_.visibleRowCount();
  const bool showScroll =
      static_cast<int>(model_.filtered().size()) > PopupMetricsDp::kMaxVisibleRows;
  const CGFloat rightPad = showScroll ? 14.0 : 8.0;

  for (int r = 0; r < vis; ++r) {
    const int idx = model_.scrollOffset() + r;
    const auto& item = model_.filtered()[static_cast<size_t>(idx)];
    const CGFloat y0 = listTop + padTop + r * rowH;

    const bool isSelected = (idx == model_.selectedIndex());
    const bool isHovered = (idx == hoveredIndex_);
    if (isSelected || isHovered) {
      const CGRect rowRc = CGRectMake(6.0, y0 + 2.0, w - rightPad - 4.0, rowH - 4.0);
      CGPathRef pill = CGPathCreateWithRoundedRect(rowRc, 8.0, 8.0, nullptr);
      setFillArgb(ctx, isSelected ? palette_.rowSelectedBg : palette_.rowHoverBg);
      CGContextAddPath(ctx, pill);
      CGContextFillPath(ctx);
      CGPathRelease(pill);
    }

    // Compact right metadata ("云 14:20" / "14:20" / "12-18")
    std::string metaUtf8;
    if (item.fromCloud) {
      metaUtf8 = "\xE4\xBA\x91";
    }
    const std::string timeStr = zg::clipboard_ui::formatShortLocalTime(item.timeMs, nowMs_);
    if (!timeStr.empty()) {
      if (!metaUtf8.empty()) {
        metaUtf8 += " ";
      }
      metaUtf8 += timeStr;
    }
    CGFloat metaWidth = 0.0;
    if (!metaUtf8.empty()) {
      NSString* metaNs = nsStringUtf8(metaUtf8);
      NSMutableParagraphStyle* ps = [[NSMutableParagraphStyle alloc] init];
      ps.alignment = NSTextAlignmentRight;
      NSDictionary* attrs = @{
        NSFontAttributeName : metaFont,
        NSForegroundColorAttributeName :
            nsColorFromArgb(item.fromCloud ? palette_.accent : palette_.muted),
        NSParagraphStyleAttributeName : ps,
      };
      const NSSize sz = [metaNs sizeWithAttributes:attrs];
      metaWidth = sz.width + 10.0;
      [metaNs drawInRect:NSMakeRect(w - rightPad - 6.0 - sz.width,
                                    y0 + (rowH - sz.height) * 0.5,
                                    sz.width + 2.0,
                                    sz.height)
          withAttributes:attrs];
    }

    // Single-line text preview
    NSString* previewNs = nsStringUtf8(zg::clipboard_ui::collapsePreviewUtf8(item.text, 96));
    NSMutableParagraphStyle* ps = [[NSMutableParagraphStyle alloc] init];
    ps.lineBreakMode = NSLineBreakByTruncatingTail;
    NSDictionary* attrs = @{
      NSFontAttributeName : rowFont,
      NSForegroundColorAttributeName : nsColorFromArgb(palette_.text),
      NSParagraphStyleAttributeName : ps,
    };
    const NSSize sz = [previewNs sizeWithAttributes:attrs];
    const CGFloat textW = std::max<CGFloat>(40.0, w - rightPad - 22.0 - metaWidth);
    [previewNs drawInRect:NSMakeRect(14.0, y0 + (rowH - sz.height) * 0.5, textW, sz.height)
           withAttributes:attrs];
  }

  // Thin rounded scrollbar thumb when scrollable
  if (showScroll) {
    const CGFloat total = static_cast<CGFloat>(model_.filtered().size());
    const CGFloat trackTop = listTop + padTop + 4.0;
    const CGFloat trackH = vis * rowH - 8.0;
    const CGFloat thumbH = std::max<CGFloat>(20.0, (trackH * vis) / total);
    const CGFloat maxOff = std::max<CGFloat>(1.0, static_cast<CGFloat>(model_.maxScrollOffset()));
    const CGFloat thumbY = trackTop + ((trackH - thumbH) * model_.scrollOffset()) / maxOff;
    const CGRect thumbRc = CGRectMake(w - 7.0, thumbY, 3.0, thumbH);
    CGPathRef thumbPath = CGPathCreateWithRoundedRect(thumbRc, 1.5, 1.5, nullptr);
    setFillArgb(ctx, palette_.scrollThumb);
    CGContextAddPath(ctx, thumbPath);
    CGContextFillPath(ctx);
    CGPathRelease(thumbPath);
  }
}

}  // namespace zg::macos
