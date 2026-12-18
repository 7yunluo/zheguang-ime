// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "popup/mac_popup_window.h"

#include <algorithm>
#include <cmath>
#include <vector>

@interface ZheGuangPopupContentView : NSView {
  zg::macos::MacPopupPresenter* _presenter;
  NSTrackingArea* _trackingArea;
}
- (instancetype)initWithPresenter:(zg::macos::MacPopupPresenter*)presenter;
- (void)detachPresenter;
@end

@implementation ZheGuangPopupContentView

- (instancetype)initWithPresenter:(zg::macos::MacPopupPresenter*)presenter {
  self = [super initWithFrame:NSZeroRect];
  if (self) {
    _presenter = presenter;
  }
  return self;
}

- (void)detachPresenter {
  _presenter = nullptr;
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
  if (!_presenter) {
    return;
  }
  CGContextRef ctx = NSGraphicsContext.currentContext.CGContext;
  if (!ctx) {
    return;
  }
  _presenter->drawInView(ctx, self.bounds);
}

- (void)mouseMoved:(NSEvent*)event {
  if (!_presenter) return;
  NSPoint pt = [self convertPoint:event.locationInWindow fromView:nil];
  const float scale = _presenter->backingScale();
  _presenter->handleMouseMovedPx(static_cast<float>(pt.x) * scale,
                                 static_cast<float>(pt.y) * scale);
}

- (void)mouseExited:(NSEvent*)event {
  (void)event;
  if (_presenter) {
    _presenter->handleMouseExited();
  }
}

- (void)mouseDown:(NSEvent*)event {
  if (!_presenter) return;
  NSPoint pt = [self convertPoint:event.locationInWindow fromView:nil];
  const float scale = _presenter->backingScale();
  _presenter->handleMouseDownPx(static_cast<float>(pt.x) * scale,
                                static_cast<float>(pt.y) * scale);
}

- (void)mouseUp:(NSEvent*)event {
  if (!_presenter) return;
  NSPoint pt = [self convertPoint:event.locationInWindow fromView:nil];
  const float scale = _presenter->backingScale();
  _presenter->handleMouseUpPx(static_cast<float>(pt.x) * scale,
                              static_cast<float>(pt.y) * scale);
}

- (void)scrollWheel:(NSEvent*)event {
  if (_presenter) {
    _presenter->handleScrollDeltaY(event.scrollingDeltaY);
  }
}

@end

namespace zg::macos {
namespace {

constexpr size_t kMaxTileDraws = 256u;

CGFloat primaryScreenHeight() {
  NSArray<NSScreen*>* screens = NSScreen.screens;
  if (screens.count > 0) {
    return screens[0].frame.size.height;
  }
  return NSScreen.mainScreen ? NSScreen.mainScreen.frame.size.height : 1080.0;
}

NSScreen* screenForCocoaPoint(NSPoint pt) {
  for (NSScreen* scr in NSScreen.screens) {
    if (NSPointInRect(pt, scr.frame)) {
      return scr;
    }
  }
  return NSScreen.mainScreen ? NSScreen.mainScreen : NSScreen.screens.firstObject;
}

CGColorRef createColorFromArgb(uint32_t argb) {
  const CGFloat a = static_cast<CGFloat>((argb >> 24) & 0xFFu) / 255.0;
  const CGFloat r = static_cast<CGFloat>((argb >> 16) & 0xFFu) / 255.0;
  const CGFloat g = static_cast<CGFloat>((argb >> 8) & 0xFFu) / 255.0;
  const CGFloat b = static_cast<CGFloat>(argb & 0xFFu) / 255.0;
  CGColorSpaceRef cs = CGColorSpaceCreateWithName(kCGColorSpaceSRGB);
  const CGFloat comps[4] = {r, g, b, a};
  CGColorRef color = CGColorCreate(cs, comps);
  CGColorSpaceRelease(cs);
  return color;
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

void drawBrainIcon(CGContextRef ctx, const zg::server::RectF& rc, uint32_t argb) {
  if (!ctx || rc.empty() || ((argb >> 24) & 0xFFu) == 0u) return;
  const CGFloat size = std::min(rc.width(), rc.height());
  if (size <= 0.5) return;
  const CGFloat scale = size / 24.0;
  const CGFloat ox = rc.left + (rc.width() - size) * 0.5;
  const CGFloat oy = rc.top + (rc.height() - size) * 0.5;

  CGMutablePathRef path = CGPathCreateMutable();
  // Center fissure
  CGPathMoveToPoint(path, nullptr, 12.0, 5.5);
  CGPathAddLineToPoint(path, nullptr, 12.0, 18.2);
  // Left hemisphere
  CGPathMoveToPoint(path, nullptr, 12.0, 5.5);
  CGPathAddCurveToPoint(path, nullptr, 12.0, 3.3, 9.0, 2.5, 7.2, 4.0);
  CGPathAddCurveToPoint(path, nullptr, 5.8, 4.0, 4.5, 5.3, 4.8, 7.0);
  CGPathAddCurveToPoint(path, nullptr, 3.0, 7.7, 2.4, 10.2, 3.8, 12.0);
  CGPathAddCurveToPoint(path, nullptr, 2.5, 13.7, 3.3, 16.5, 5.4, 17.0);
  CGPathAddCurveToPoint(path, nullptr, 5.6, 19.3, 8.0, 20.6, 10.2, 19.8);
  CGPathAddCurveToPoint(path, nullptr, 11.2, 19.5, 12.0, 18.8, 12.0, 18.0);
  // Right hemisphere
  CGPathMoveToPoint(path, nullptr, 12.0, 5.5);
  CGPathAddCurveToPoint(path, nullptr, 12.0, 3.3, 15.0, 2.5, 16.8, 4.0);
  CGPathAddCurveToPoint(path, nullptr, 18.2, 4.0, 19.5, 5.3, 19.2, 7.0);
  CGPathAddCurveToPoint(path, nullptr, 21.0, 7.7, 21.6, 10.2, 20.2, 12.0);
  CGPathAddCurveToPoint(path, nullptr, 21.5, 13.7, 20.7, 16.5, 18.6, 17.0);
  CGPathAddCurveToPoint(path, nullptr, 18.4, 19.3, 16.0, 20.6, 13.8, 19.8);
  CGPathAddCurveToPoint(path, nullptr, 12.8, 19.5, 12.0, 18.8, 12.0, 18.0);
  // Inner sulci folds
  CGPathMoveToPoint(path, nullptr, 12.0, 9.2);
  CGPathAddCurveToPoint(path, nullptr, 10.2, 9.2, 9.0, 8.2, 8.4, 6.8);
  CGPathMoveToPoint(path, nullptr, 6.2, 12.5);
  CGPathAddCurveToPoint(path, nullptr, 7.8, 12.5, 9.0, 13.5, 9.2, 15.2);
  CGPathMoveToPoint(path, nullptr, 12.0, 9.2);
  CGPathAddCurveToPoint(path, nullptr, 13.8, 9.2, 15.0, 8.2, 15.6, 6.8);
  CGPathMoveToPoint(path, nullptr, 17.8, 12.5);
  CGPathAddCurveToPoint(path, nullptr, 16.2, 12.5, 15.0, 13.5, 14.8, 15.2);

  CGContextSaveGState(ctx);
  CGContextTranslateCTM(ctx, ox, oy);
  CGContextScaleCTM(ctx, scale, scale);
  setStrokeArgb(ctx, argb);
  CGContextSetLineWidth(ctx, 1.8);
  CGContextSetLineCap(ctx, kCGLineCapRound);
  CGContextSetLineJoin(ctx, kCGLineJoinRound);
  CGContextAddPath(ctx, path);
  CGContextStrokePath(ctx);
  CGContextRestoreGState(ctx);
  CGPathRelease(path);
}

CGPathRef createRoundedRectPath(CGRect rc, CGFloat radius) {
  if (rc.size.width <= 0 || rc.size.height <= 0) {
    return CGPathCreateWithRect(CGRectZero, nullptr);
  }
  const CGFloat maxR = std::min(rc.size.width, rc.size.height) * 0.5;
  const CGFloat r = std::clamp(radius, 0.0, maxR);
  if (r <= 0.1) {
    return CGPathCreateWithRect(rc, nullptr);
  }
  return CGPathCreateWithRoundedRect(rc, r, r, nullptr);
}

CGRect toCgRect(const zg::server::RectF& rc) {
  return CGRectMake(rc.left, rc.top, rc.width(), rc.height());
}

void drawImageInFlippedRect(CGContextRef ctx, CGImageRef img, CGRect dstRect, float opacity = 1.0f) {
  if (!ctx || !img || dstRect.size.width <= 0 || dstRect.size.height <= 0) {
    return;
  }
  CGContextSaveGState(ctx);
  CGContextSetAlpha(ctx, std::clamp(opacity, 0.05f, 1.0f));
  CGContextTranslateCTM(ctx, dstRect.origin.x, dstRect.origin.y + dstRect.size.height);
  CGContextScaleCTM(ctx, 1.0, -1.0);
  CGContextDrawImage(ctx, CGRectMake(0, 0, dstRect.size.width, dstRect.size.height), img);
  CGContextRestoreGState(ctx);
}

void drawRegion(CGContextRef ctx,
                CGImageRef bmp,
                float sx,
                float sy,
                float sw,
                float sh,
                float dx,
                float dy,
                float dw,
                float dh,
                zg::server::SliceMode hMode,
                zg::server::SliceMode vMode,
                float scale,
                float opacity) {
  if (!bmp || sw <= 0.0f || sh <= 0.0f || dw <= 0.0f || dh <= 0.0f) {
    return;
  }
  const float op = std::clamp(opacity, 0.05f, 1.0f);
  auto effH = (hMode == zg::server::SliceMode::Tile && sw <= 1.5f)
                  ? zg::server::SliceMode::Stretch
                  : hMode;
  auto effV = (vMode == zg::server::SliceMode::Tile && sh <= 1.5f)
                  ? zg::server::SliceMode::Stretch
                  : vMode;

  const float tileW =
      (effH == zg::server::SliceMode::Tile) ? std::max(1.0f, std::round(sw * scale)) : dw;
  const float tileH =
      (effV == zg::server::SliceMode::Tile) ? std::max(1.0f, std::round(sh * scale)) : dh;
  const int tilesX =
      (effH == zg::server::SliceMode::Tile) ? std::max(1, static_cast<int>(std::ceil(dw / tileW))) : 1;
  const int tilesY =
      (effV == zg::server::SliceMode::Tile) ? std::max(1, static_cast<int>(std::ceil(dh / tileH))) : 1;

  if ((effH == zg::server::SliceMode::Stretch && effV == zg::server::SliceMode::Stretch) ||
      (static_cast<size_t>(tilesX) * static_cast<size_t>(tilesY) > kMaxTileDraws)) {
    CGImageRef sub = CGImageCreateWithImageInRect(bmp, CGRectMake(sx, sy, sw, sh));
    if (sub) {
      drawImageInFlippedRect(ctx, sub, CGRectMake(dx, dy, dw, dh), op);
      CGImageRelease(sub);
    }
    return;
  }

  const float dxEnd = dx + dw;
  const float dyEnd = dy + dh;
  float curY = dy;
  while (curY < dyEnd - 0.5f) {
    const float nextY =
        (effV == zg::server::SliceMode::Tile) ? std::min(dyEnd, curY + tileH) : dyEnd;
    const float stepH = nextY - curY;
    const float srcStepH =
        (effV == zg::server::SliceMode::Tile) ? std::min(sh, sh * (stepH / tileH)) : sh;
    float curX = dx;
    while (curX < dxEnd - 0.5f) {
      const float nextX =
          (effH == zg::server::SliceMode::Tile) ? std::min(dxEnd, curX + tileW) : dxEnd;
      const float stepW = nextX - curX;
      const float srcStepW =
          (effH == zg::server::SliceMode::Tile) ? std::min(sw, sw * (stepW / tileW)) : sw;
      CGImageRef sub = CGImageCreateWithImageInRect(bmp, CGRectMake(sx, sy, srcStepW, srcStepH));
      if (sub) {
        drawImageInFlippedRect(ctx, sub, CGRectMake(curX, curY, stepW, stepH), op);
        CGImageRelease(sub);
      }
      curX = nextX;
    }
    curY = nextY;
  }
}

void drawNineSlice(CGContextRef ctx,
                   CGImageRef bmp,
                   const zg::server::RectF& dstRect,
                   const zg::server::SliceAxis& hSlice,
                   const zg::server::SliceAxis& vSlice,
                   float scale,
                   float opacity) {
  if (!bmp || dstRect.empty()) {
    return;
  }
  const float sw = static_cast<float>(CGImageGetWidth(bmp));
  const float sh = static_cast<float>(CGImageGetHeight(bmp));
  if (sw <= 0.0f || sh <= 0.0f) {
    return;
  }

  float sl = static_cast<float>(std::max(0, hSlice.start));
  float sr = static_cast<float>(std::max(0, hSlice.end));
  if (sl + sr >= sw && (sl + sr) > 0.0f) {
    const float k = std::max(0.0f, sw - 1.0f) / (sl + sr);
    sl *= k;
    sr *= k;
  }
  float st = static_cast<float>(std::max(0, vSlice.start));
  float sb = static_cast<float>(std::max(0, vSlice.end));
  if (st + sb >= sh && (st + sb) > 0.0f) {
    const float k = std::max(0.0f, sh - 1.0f) / (st + sb);
    st *= k;
    sb *= k;
  }

  const float x0 = std::floor(dstRect.left);
  const float y0 = std::floor(dstRect.top);
  const float x3 = std::ceil(dstRect.right);
  const float y3 = std::ceil(dstRect.bottom);
  const float dw = std::max(0.0f, x3 - x0);
  const float dh = std::max(0.0f, y3 - y0);

  const float dl = std::min(std::round(sl * scale), dw);
  const float dr = std::min(std::round(sr * scale), std::max(0.0f, dw - dl));
  const float dt = std::min(std::round(st * scale), dh);
  const float db = std::min(std::round(sb * scale), std::max(0.0f, dh - dt));

  const float smw = std::max(0.0f, sw - sl - sr);
  const float smh = std::max(0.0f, sh - st - sb);
  const float dmw = std::max(0.0f, dw - dl - dr);
  const float dmh = std::max(0.0f, dh - dt - db);

  CGContextSaveGState(ctx);
  CGContextSetAllowsAntialiasing(ctx, false);
  CGContextSetInterpolationQuality(ctx, kCGInterpolationMedium);

  drawRegion(ctx, bmp, 0, 0, sl, st, x0, y0, dl, dt,
             zg::server::SliceMode::Stretch, zg::server::SliceMode::Stretch, scale, opacity);
  drawRegion(ctx, bmp, sw - sr, 0, sr, st, x3 - dr, y0, dr, dt,
             zg::server::SliceMode::Stretch, zg::server::SliceMode::Stretch, scale, opacity);
  drawRegion(ctx, bmp, 0, sh - sb, sl, sb, x0, y3 - db, dl, db,
             zg::server::SliceMode::Stretch, zg::server::SliceMode::Stretch, scale, opacity);
  drawRegion(ctx, bmp, sw - sr, sh - sb, sr, sb, x3 - dr, y3 - db, dr, db,
             zg::server::SliceMode::Stretch, zg::server::SliceMode::Stretch, scale, opacity);

  drawRegion(ctx, bmp, sl, 0, smw, st, x0 + dl, y0, dmw, dt,
             hSlice.mode, zg::server::SliceMode::Stretch, scale, opacity);
  drawRegion(ctx, bmp, sl, sh - sb, smw, sb, x0 + dl, y3 - db, dmw, db,
             hSlice.mode, zg::server::SliceMode::Stretch, scale, opacity);

  drawRegion(ctx, bmp, 0, st, sl, smh, x0, y0 + dt, dl, dmh,
             zg::server::SliceMode::Stretch, vSlice.mode, scale, opacity);
  drawRegion(ctx, bmp, sw - sr, st, sr, smh, x3 - dr, y0 + dt, dr, dmh,
             zg::server::SliceMode::Stretch, vSlice.mode, scale, opacity);

  drawRegion(ctx, bmp, sl, st, smw, smh, x0 + dl, y0 + dt, dmw, dmh,
             hSlice.mode, vSlice.mode, scale, opacity);

  CGContextRestoreGState(ctx);
}

void drawCoverPanel(CGContextRef ctx, CGImageRef bmp, const zg::server::ImagePanelDraw& panel) {
  if (panel.rect.empty()) {
    return;
  }
  const float radius = std::max(0.0f, panel.clipRadiusPx);
  const CGRect rc = toCgRect(panel.rect);

  CGContextSaveGState(ctx);
  CGPathRef clipPath = createRoundedRectPath(rc, radius);
  CGContextAddPath(ctx, clipPath);
  CGContextClip(ctx);
  CGPathRelease(clipPath);

  if (((panel.fillBackdropArgb >> 24) & 0xFFu) > 0u) {
    setFillArgb(ctx, panel.fillBackdropArgb);
    CGContextFillRect(ctx, rc);
  }
  if (bmp) {
    const float bw = static_cast<float>(CGImageGetWidth(bmp));
    const float bh = static_cast<float>(CGImageGetHeight(bmp));
    const auto dst = zg::server::computeCoverImageDrawRect(
        panel.rect, bw, bh, panel.imageScale, panel.imageOffsetX, panel.imageOffsetY);
    drawImageInFlippedRect(ctx, bmp, toCgRect(dst), panel.imageOpacity);
  }
  CGContextRestoreGState(ctx);

  if (((panel.borderArgb >> 24) & 0xFFu) > 0u && panel.borderWidthPx > 0.0f) {
    const float half = panel.borderWidthPx * 0.5f;
    const CGRect borderRc = CGRectInset(rc, half, half);
    CGPathRef borderPath = createRoundedRectPath(borderRc, std::max(0.0f, radius - half));
    setStrokeArgb(ctx, panel.borderArgb);
    CGContextSetLineWidth(ctx, panel.borderWidthPx);
    CGContextAddPath(ctx, borderPath);
    CGContextStrokePath(ctx);
    CGPathRelease(borderPath);
  }
}

void drawTextUtf8(CGContextRef ctx,
                  std::string_view utf8,
                  CTFontRef font,
                  const zg::server::RectF& rect,
                  uint32_t argb,
                  bool centered,
                  uint32_t shadowArgb) {
  if (utf8.empty() || !font || rect.empty() || ((argb >> 24) & 0xFFu) == 0u) {
    return;
  }
  NSString* str = [[NSString alloc] initWithBytes:utf8.data()
                                           length:utf8.size()
                                         encoding:NSUTF8StringEncoding];
  if (!str || str.length == 0) {
    return;
  }

  CGColorRef color = createColorFromArgb(argb);
  NSDictionary* attrs = @{
      (id)kCTFontAttributeName : (__bridge id)font,
      (id)kCTForegroundColorAttributeName : (__bridge id)color,
  };
  NSAttributedString* attrStr = [[NSAttributedString alloc] initWithString:str attributes:attrs];
  CTLineRef line = CTLineCreateWithAttributedString((__bridge CFAttributedStringRef)attrStr);
  CGColorRelease(color);
  if (!line) {
    return;
  }

  CGFloat ascent = 0;
  CGFloat descent = 0;
  CGFloat leading = 0;
  const double lineWidth = CTLineGetTypographicBounds(line, &ascent, &descent, &leading);

  CGFloat x = rect.left;
  if (centered) {
    x = rect.centerX() - lineWidth * 0.5;
  }
  const CGFloat baselineY = rect.centerY() + (ascent - descent) * 0.5;

  CGContextSaveGState(ctx);
  CGContextSetTextMatrix(ctx, CGAffineTransformMakeScale(1.0, -1.0));

  if (((shadowArgb >> 24) & 0xFFu) > 0u) {
    CGColorRef shadowColor = createColorFromArgb(shadowArgb);
    NSDictionary* shadowAttrs = @{
        (id)kCTFontAttributeName : (__bridge id)font,
        (id)kCTForegroundColorAttributeName : (__bridge id)shadowColor,
    };
    NSAttributedString* shadowAttrStr =
        [[NSAttributedString alloc] initWithString:str attributes:shadowAttrs];
    CTLineRef shadowLine =
        CTLineCreateWithAttributedString((__bridge CFAttributedStringRef)shadowAttrStr);
    CGColorRelease(shadowColor);
    if (shadowLine) {
      CGContextSetTextPosition(ctx, x + 1.0, baselineY + 1.0);
      CTLineDraw(shadowLine, ctx);
      CFRelease(shadowLine);
    }
  }

  CGContextSetTextPosition(ctx, x, baselineY);
  CTLineDraw(line, ctx);
  CGContextRestoreGState(ctx);
  CFRelease(line);
}

CTFontRef createMacFont(const std::string& familyUtf8, float pxSize, bool bold) {
  const CGFloat size = std::max(8.0f, pxSize);
  CTFontRef base = nullptr;
  if (!familyUtf8.empty()) {
    NSString* name = [NSString stringWithUTF8String:familyUtf8.c_str()];
    if (name.length > 0) {
      NSFont* ns = [NSFont fontWithName:name size:size];
      if (!ns) {
        NSFontDescriptor* desc = [NSFontDescriptor fontDescriptorWithFontAttributes:@{
          NSFontFamilyAttribute : name,
        }];
        ns = [NSFont fontWithDescriptor:desc size:size];
      }
      if (ns) {
        base = (__bridge_retained CTFontRef)ns;
      }
    }
  }
  if (!base) {
    NSFont* fallback = [NSFont systemFontOfSize:size
                                         weight:(bold ? NSFontWeightSemibold : NSFontWeightRegular)];
    base = (__bridge_retained CTFontRef)fallback;
    return base;
  }
  if (bold) {
    CTFontRef boldFont = CTFontCreateCopyWithSymbolicTraits(
        base, size, nullptr, kCTFontBoldTrait, kCTFontBoldTrait);
    if (boldFont) {
      CFRelease(base);
      return boldFont;
    }
  }
  return base;
}

}  // namespace

zg::server::WindowsThemeState queryMacThemeState() {
  zg::server::WindowsThemeState state;
  NSUserDefaults* defs = NSUserDefaults.standardUserDefaults;
  NSString* style = [defs stringForKey:@"AppleInterfaceStyle"];
  state.dark = (style && [style.lowercaseString isEqualToString:@"dark"]);

  if (@available(macOS 10.14, *)) {
    NSColor* accent = [NSColor.controlAccentColor colorUsingColorSpace:NSColorSpace.sRGBColorSpace];
    if (accent) {
      const uint32_t r = static_cast<uint32_t>(std::clamp(std::llround(accent.redComponent * 255.0), 0LL, 255LL));
      const uint32_t g = static_cast<uint32_t>(std::clamp(std::llround(accent.greenComponent * 255.0), 0LL, 255LL));
      const uint32_t b = static_cast<uint32_t>(std::clamp(std::llround(accent.blueComponent * 255.0), 0LL, 255LL));
      state.accentArgb = 0xFF000000u | (r << 16) | (g << 8) | b;
      state.hasAccent = true;
    }
  }
  return state;
}

zg::ipc::WireRect cocoaRectToTopLeftPx(NSRect cocoaRect, NSScreen* screen) {
  NSScreen* scr = screen ? screen : screenForCocoaPoint(cocoaRect.origin);
  const CGFloat scale = scr ? scr.backingScaleFactor : 2.0;
  const CGFloat primH = primaryScreenHeight();
  const CGFloat topPt = primH - (cocoaRect.origin.y + cocoaRect.size.height);
  const CGFloat bottomPt = primH - cocoaRect.origin.y;
  zg::ipc::WireRect out{};
  out.left = static_cast<int32_t>(std::llround(cocoaRect.origin.x * scale));
  out.top = static_cast<int32_t>(std::llround(topPt * scale));
  out.right = static_cast<int32_t>(std::llround((cocoaRect.origin.x + cocoaRect.size.width) * scale));
  out.bottom = static_cast<int32_t>(std::llround(bottomPt * scale));
  return out;
}

NSRect topLeftPxToCocoaRect(const RECT& pxRect, CGFloat scaleFactor) {
  const CGFloat scale = std::max<CGFloat>(1.0, scaleFactor);
  const CGFloat primH = primaryScreenHeight();
  const CGFloat leftPt = static_cast<CGFloat>(pxRect.left) / scale;
  const CGFloat topPt = static_cast<CGFloat>(pxRect.top) / scale;
  const CGFloat widthPt = static_cast<CGFloat>(std::max<LONG>(1, pxRect.right - pxRect.left)) / scale;
  const CGFloat heightPt = static_cast<CGFloat>(std::max<LONG>(1, pxRect.bottom - pxRect.top)) / scale;
  const CGFloat cocoaY = primH - (topPt + heightPt);
  return NSMakeRect(leftPt, cocoaY, widthPt, heightPt);
}

MacPopupPresenter::MacPopupPresenter(zg::server::IPopupActions& actions) : actions_(actions) {
  skin_ = zg::SkinTokens::fromSeed(zg::PaletteSeeds::DEFAULT_SEED, false);
}

MacPopupPresenter::~MacPopupPresenter() {
  stopAnimTimer();
  if (contentView_) {
    [contentView_ detachPresenter];
    contentView_ = nil;
  }
  if (panel_) {
    [panel_ close];
    panel_ = nil;
  }
  releaseTextFonts();
}

void MacPopupPresenter::ensurePanel() {
  if (panel_) {
    return;
  }
  contentView_ = [[ZheGuangPopupContentView alloc] initWithPresenter:this];
  panel_ = [[NSPanel alloc]
      initWithContentRect:NSMakeRect(0, 0, 120, 48)
                styleMask:NSWindowStyleMaskBorderless | NSWindowStyleMaskNonactivatingPanel
                  backing:NSBackingStoreBuffered
                    defer:NO];
  panel_.level = NSScreenSaverWindowLevel;
  panel_.collectionBehavior = NSWindowCollectionBehaviorCanJoinAllSpaces |
                              NSWindowCollectionBehaviorFullScreenAuxiliary |
                              NSWindowCollectionBehaviorIgnoresCycle;
  panel_.opaque = NO;
  panel_.backgroundColor = NSColor.clearColor;
  panel_.hidesOnDeactivate = NO;
  panel_.ignoresMouseEvents = NO;
  panel_.contentView = contentView_;
}

void MacPopupPresenter::queryMonitorForCaret(const zg::ipc::WireRect& caret,
                                             UINT& outDpi,
                                             RECT& outWorkArea) const {
  const CGFloat primH = primaryScreenHeight();
  NSScreen* mainScr = NSScreen.mainScreen ? NSScreen.mainScreen : NSScreen.screens.firstObject;
  const CGFloat guessScale = mainScr ? mainScr.backingScaleFactor : 2.0;

  // Approximate caret point in Cocoa points to identify which screen contains it.
  const CGFloat ptX = static_cast<CGFloat>(caret.left) / guessScale;
  const CGFloat ptY = primH - (static_cast<CGFloat>(caret.bottom) / guessScale);
  NSScreen* scr = screenForCocoaPoint(NSMakePoint(ptX, ptY));
  if (!scr) {
    outDpi = 96;
    outWorkArea = {0, 0, 1440, 900};
    return;
  }
  const CGFloat scale = scr.backingScaleFactor;
  outDpi = static_cast<UINT>(std::llround(96.0 * scale));
  const auto wr = cocoaRectToTopLeftPx(scr.visibleFrame, scr);
  outWorkArea = {wr.left, wr.top, wr.right, wr.bottom};
}

void MacPopupPresenter::releaseTextFonts() {
  for (CTFontRef& f : fonts_) {
    if (f) {
      CFRelease(f);
      f = nullptr;
    }
  }
  for (auto& c : widthCache_) {
    c.clear();
  }
  lineHeightCache_.fill(0.0f);
}

void MacPopupPresenter::rebuildTextFonts() {
  releaseTextFonts();

  const float dpiScale = backingScale();
  const float userScale = static_cast<float>(std::clamp(skinConfig_.scalePct, 50, 150)) / 100.0f;
  const float scale = dpiScale * userScale;
  const bool isImageSkinned = skinPackage_.has_value() && skinPackage_->hasAnyCandidateImage();

  std::string fontCh = "PingFang SC";
  std::string fontEn = "PingFang SC";
  if (skinPackage_.has_value()) {
    if (!skinPackage_->display.fontCh.empty() &&
        skinPackage_->display.fontCh != "Microsoft YaHei UI") {
      fontCh = skinPackage_->display.fontCh;
    }
    if (!skinPackage_->display.fontEn.empty() &&
        skinPackage_->display.fontEn != "Microsoft YaHei UI") {
      fontEn = skinPackage_->display.fontEn;
    } else {
      fontEn = fontCh;
    }
  }
  if (!skinConfig_.fontCh.empty()) {
    fontCh = skinConfig_.fontCh;
    if (skinConfig_.fontEn.empty()) {
      fontEn = fontCh;
    }
  }
  if (!skinConfig_.fontEn.empty()) {
    fontEn = skinConfig_.fontEn;
  }

  using Role = zg::server::PopupFontRole;
  if (isImageSkinned) {
    const float basePx = static_cast<float>(
        skinConfig_.fontSize > 0 ? skinConfig_.fontSize : skinPackage_->display.fontSize);
    fonts_[static_cast<size_t>(Role::Preedit)] = createMacFont(fontEn, basePx * scale, false);
    fonts_[static_cast<size_t>(Role::CandidateNormal)] = createMacFont(fontCh, basePx * scale, false);
    fonts_[static_cast<size_t>(Role::CandidateBold)] = createMacFont(fontCh, basePx * scale, true);
    fonts_[static_cast<size_t>(Role::Number)] = createMacFont(fontEn, basePx * scale, false);
    fonts_[static_cast<size_t>(Role::Comment)] =
        createMacFont(fontEn, std::max(10.0f, basePx * 0.72f) * scale, false);
    fonts_[static_cast<size_t>(Role::Control)] =
        createMacFont(fontCh, std::max(11.0f, basePx * 0.90f) * scale, false);
    return;
  }

  const auto& m = skin_.metrics;
  const float fontScale = std::clamp(m.fontScale, 0.7f, 1.6f);
  const float baseCandSp = (skinConfig_.fontSize > 0)
                               ? static_cast<float>(skinConfig_.fontSize)
                               : m.effectiveCandidateSp();
  const float preeditSp = (skinConfig_.fontSize > 0)
                              ? std::max(11.0f, baseCandSp * 0.82f)
                              : (m.preeditTextSp * fontScale);
  const float numSp = (skinConfig_.fontSize > 0)
                          ? std::max(10.0f, baseCandSp * 0.72f)
                          : (m.numberTextSp * fontScale);
  const float ctrlSp = (skinConfig_.fontSize > 0)
                           ? std::max(11.0f, baseCandSp * 0.88f)
                           : (m.controlTextSp * fontScale);

  fonts_[static_cast<size_t>(Role::Preedit)] = createMacFont(fontEn, preeditSp * scale, false);
  fonts_[static_cast<size_t>(Role::CandidateNormal)] =
      createMacFont(fontCh, baseCandSp * scale, false);
  fonts_[static_cast<size_t>(Role::CandidateBold)] =
      createMacFont(fontCh, baseCandSp * scale, true);
  fonts_[static_cast<size_t>(Role::Number)] = createMacFont(fontEn, numSp * scale, false);
  fonts_[static_cast<size_t>(Role::Comment)] =
      createMacFont(fontEn, baseCandSp * m.commentScale * scale, false);
  fonts_[static_cast<size_t>(Role::Control)] = createMacFont(fontCh, ctrlSp * scale, false);
}

CTFontRef MacPopupPresenter::fontForRole(zg::server::PopupFontRole role) const {
  return fonts_[static_cast<size_t>(role)];
}

float MacPopupPresenter::measureWidth(std::string_view utf8,
                                      zg::server::PopupFontRole role) const {
  if (utf8.empty()) {
    return 0.0f;
  }
  const size_t idx = static_cast<size_t>(role);
  if (idx >= fonts_.size() || !fonts_[idx]) {
    return 0.0f;
  }
  auto& cache = widthCache_[idx];
  const std::string key(utf8);
  const auto it = cache.find(key);
  if (it != cache.end()) {
    return it->second;
  }

  NSString* str = [[NSString alloc] initWithBytes:utf8.data()
                                           length:utf8.size()
                                         encoding:NSUTF8StringEncoding];
  float width = 0.0f;
  if (str.length > 0) {
    NSDictionary* attrs = @{(id)kCTFontAttributeName : (__bridge id)fonts_[idx]};
    NSAttributedString* attr = [[NSAttributedString alloc] initWithString:str attributes:attrs];
    CTLineRef line = CTLineCreateWithAttributedString((__bridge CFAttributedStringRef)attr);
    if (line) {
      width = static_cast<float>(std::ceil(CTLineGetTypographicBounds(line, nullptr, nullptr, nullptr)));
      CFRelease(line);
    }
  }
  if (cache.size() >= 1024u) {
    cache.clear();
  }
  cache.emplace(key, width);
  return width;
}

float MacPopupPresenter::measureLineHeight(zg::server::PopupFontRole role) const {
  const size_t idx = static_cast<size_t>(role);
  if (idx >= fonts_.size() || !fonts_[idx]) {
    return 0.0f;
  }
  if (lineHeightCache_[idx] > 0.0f) {
    return lineHeightCache_[idx];
  }
  const CGFloat ascent = CTFontGetAscent(fonts_[idx]);
  const CGFloat descent = CTFontGetDescent(fonts_[idx]);
  const CGFloat leading = CTFontGetLeading(fonts_[idx]);
  const float h = static_cast<float>(std::ceil(ascent + descent + leading));
  lineHeightCache_[idx] = h;
  return h;
}

void MacPopupPresenter::refreshSkinIfNeeded(bool preferSplit) {
  if (skinDirty_) {
    skinConfig_ = zg::server::loadSkinConfig();
    skin_ = zg::server::resolveEffectiveSkin(skinConfig_, queryMacThemeState());
    if (skinConfig_.package != loadedPackageId_) {
      imageCache_.clear();
      skinPackage_.reset();
      if (!skinConfig_.package.empty()) {
        skinPackage_ = zg::server::loadSkinPackageById(skinConfig_.package);
      }
      loadedPackageId_ = skinConfig_.package;
    }
    skinDirty_ = false;
    rebuildTextFonts();
  }
  if (skinPackage_.has_value()) {
    imageCache_.preloadForPopup(*skinPackage_, skinConfig_, preferSplit);
  }
}

void MacPopupPresenter::update(const zg::server::PopupState& state) {
  if (!state.visible || (state.candidates.empty() && state.preedit.empty())) {
    hide();
    return;
  }
  lastState_ = state;
  relayoutAndRepaint();
}

void MacPopupPresenter::relayoutAndRepaint() {
  ensurePanel();

  UINT nextDpi = dpi_;
  RECT workArea{0, 0, 1440, 900};
  queryMonitorForCaret(lastState_.caretRect, nextDpi, workArea);
  const bool dpiChanged = (nextDpi > 0 && nextDpi != dpi_);
  dpi_ = nextDpi > 0 ? nextDpi : 192u;

  const bool wasDirty = skinDirty_;
  refreshSkinIfNeeded(lastState_.preedit.empty());
  if (!wasDirty && dpiChanged) {
    rebuildTextFonts();
  }

  zg::server::PopupStyleContext ctx;
  ctx.skin = skin_;
  ctx.config = skinConfig_;
  ctx.package = skinPackage_.has_value() ? &(*skinPackage_) : nullptr;
  ctx.imageSizes = skinPackage_.has_value() ? &imageCache_.imageSizes() : nullptr;

  layout_ = zg::server::computePopupLayoutStyled(
      lastState_, ctx, dpi_, workArea, *this, hoveredTarget_, pressedTarget_);

  const NSRect cocoaFrame = topLeftPxToCocoaRect(layout_.windowRect, backingScale());
  panel_.hasShadow = !layout_.imageSkinned;
  panel_.alphaValue = static_cast<CGFloat>(layout_.windowAlpha) / 255.0;
  [panel_ setFrame:cocoaFrame display:NO];
  contentView_.frame = NSMakeRect(0, 0, cocoaFrame.size.width, cocoaFrame.size.height);

  if (animStartMs_ == 0) {
    animStartMs_ = static_cast<uint64_t>(std::llround(NSDate.timeIntervalSinceReferenceDate * 1000.0));
  }
  const uint64_t nowMs =
      static_cast<uint64_t>(std::llround(NSDate.timeIntervalSinceReferenceDate * 1000.0));
  currentDrawElapsedMs_ = nowMs - animStartMs_;

  [panel_ orderFrontRegardless];
  [contentView_ setNeedsDisplay:YES];
  visible_ = true;
  scheduleAnimTimer();
}

void MacPopupPresenter::hide() {
  stopAnimTimer();
  visible_ = false;
  lastState_.visible = false;
  hoveredTarget_ = {};
  pressedTarget_ = {};
  if (panel_) {
    [panel_ orderOut:nil];
  }
}

void MacPopupPresenter::onSkinSettingsChanged() {
  skinDirty_ = true;
  loadedPackageId_.clear();
  imageCache_.clear();
  if (visible_ && lastState_.visible) {
    relayoutAndRepaint();
  }
}

void MacPopupPresenter::warmupForCaret(const zg::ipc::WireRect& caret) {
  if (visible_) {
    return;
  }
  UINT nextDpi = dpi_;
  RECT workArea{};
  queryMonitorForCaret(caret, nextDpi, workArea);
  if (nextDpi > 0) {
    dpi_ = nextDpi;
  }
  refreshSkinIfNeeded(skinConfig_.embedPreedit);
}

void MacPopupPresenter::drawInView(CGContextRef ctx, NSRect /*bounds*/) {
  const float scale = backingScale();
  CGContextSaveGState(ctx);
  CGContextScaleCTM(ctx, 1.0 / scale, 1.0 / scale);

  if (layout_.imageSkinned && !layout_.imagePanels.empty()) {
    for (const auto& panel : layout_.imagePanels) {
      CGImageRef bmp = imageCache_.imageAt(panel.image, currentDrawElapsedMs_);
      if (panel.fitMode == zg::server::ImageFitMode::Cover) {
        drawCoverPanel(ctx, bmp, panel);
      } else if (bmp) {
        const float sliceScale = (panel.artScale > 0.0f) ? panel.artScale : layout_.contentScale;
        drawNineSlice(ctx, bmp, panel.rect, panel.hSlice, panel.vSlice,
                      sliceScale, panel.imageOpacity);
      }
    }
  } else {
    const CGRect cardRc = CGRectMake(0, 0, layout_.widthPx, layout_.heightPx);
    const uint32_t bgArgb = (((layout_.backdropArgb >> 24) & 0xFFu) > 0u)
                                ? layout_.backdropArgb
                                : skin_.effectiveBackdrop;
    CGPathRef bgPath = createRoundedRectPath(cardRc, layout_.boardRadiusPx);
    setFillArgb(ctx, bgArgb);
    CGContextAddPath(ctx, bgPath);
    CGContextFillPath(ctx);
    CGPathRelease(bgPath);

    if (((layout_.borderArgb >> 24) & 0xFFu) > 0u && layout_.borderWidthPx > 0.0f) {
      const float half = layout_.borderWidthPx * 0.5f;
      CGPathRef borderPath = createRoundedRectPath(
          CGRectInset(cardRc, half, half), std::max(0.0f, layout_.boardRadiusPx - half));
      setStrokeArgb(ctx, layout_.borderArgb);
      CGContextSetLineWidth(ctx, layout_.borderWidthPx);
      CGContextAddPath(ctx, borderPath);
      CGContextStrokePath(ctx);
      CGPathRelease(borderPath);
    }
  }

  for (const auto& ov : layout_.overlays) {
    if (!ov.aboveText) {
      if (CGImageRef bmp = imageCache_.imageAt(ov.image, currentDrawElapsedMs_)) {
        drawImageInFlippedRect(ctx, bmp, toCgRect(ov.rect), 1.0f);
      }
    }
  }

  if (layout_.separator.enabled && !layout_.separator.rect.empty()) {
    if (CGImageRef sepBmp = imageCache_.imageAt(layout_.separator.image, currentDrawElapsedMs_)) {
      drawImageInFlippedRect(ctx, sepBmp, toCgRect(layout_.separator.rect), 1.0f);
    } else if (((layout_.separator.colorArgb >> 24) & 0xFFu) > 0u) {
      setFillArgb(ctx, layout_.separator.colorArgb);
      CGContextFillRect(ctx, toCgRect(layout_.separator.rect));
    }
  }

  using Role = zg::server::PopupFontRole;
  if (!layout_.fittedPreedit.empty()) {
    drawTextUtf8(ctx, layout_.fittedPreedit, fontForRole(Role::Preedit),
                 layout_.preeditRect, layout_.preeditArgb, false, layout_.textShadowArgb);
  }

  if (!layout_.candidatesClipRect.empty()) {
    CGContextSaveGState(ctx);
    CGContextClipToRect(ctx, toCgRect(layout_.candidatesClipRect));
    for (const auto& slot : layout_.slots) {
      if (CGImageRef hiBmp = imageCache_.imageAt(slot.highlightImage, currentDrawElapsedMs_)) {
        zg::server::SliceAxis hs{zg::server::SliceMode::Stretch,
                                 slot.highlightSlice.left, slot.highlightSlice.right};
        zg::server::SliceAxis vs{zg::server::SliceMode::Stretch,
                                 slot.highlightSlice.top, slot.highlightSlice.bottom};
        drawNineSlice(ctx, hiBmp, slot.pillRect, hs, vs, layout_.contentScale, 1.0f);
      } else if (((slot.pillFillArgb >> 24) & 0xFFu) > 0u) {
        CGPathRef pillPath = createRoundedRectPath(toCgRect(slot.pillRect), slot.pillRadiusPx);
        setFillArgb(ctx, slot.pillFillArgb);
        CGContextAddPath(ctx, pillPath);
        CGContextFillPath(ctx);
        CGPathRelease(pillPath);
      }

      if (!slot.numberLabel.empty()) {
        drawTextUtf8(ctx, slot.numberLabel, fontForRole(Role::Number),
                     slot.numberRect, slot.numArgb, false, layout_.textShadowArgb);
      }
      auto textRc = slot.textRect;
      textRc.right += 4.0f;
      drawTextUtf8(ctx, slot.text,
                   fontForRole(slot.isBold ? Role::CandidateBold : Role::CandidateNormal),
                   textRc, slot.textArgb, false, layout_.textShadowArgb);
      if (slot.guessed && !slot.guessIconRect.empty()) {
        drawBrainIcon(ctx, slot.guessIconRect, slot.guessIconArgb);
      }
      if (!slot.comment.empty() && !slot.commentRect.empty()) {
        auto commentRc = slot.commentRect;
        commentRc.right += 4.0f;
        drawTextUtf8(ctx, slot.comment, fontForRole(Role::Comment),
                     commentRc, slot.commentArgb, false, layout_.textShadowArgb);
      }
    }
    CGContextRestoreGState(ctx);
  }

  auto drawControlPill = [&](const zg::server::RectF& rc, uint32_t pillArgb) {
    if (!rc.empty() && ((pillArgb >> 24) & 0xFFu) > 0u) {
      CGPathRef path = createRoundedRectPath(toCgRect(rc), layout_.controlRadiusPx);
      setFillArgb(ctx, pillArgb);
      CGContextAddPath(ctx, path);
      CGContextFillPath(ctx);
      CGPathRelease(path);
    }
  };

  if (layout_.showPageArrows) {
    if (CGImageRef pb = imageCache_.imageAt(layout_.prevImage, currentDrawElapsedMs_)) {
      drawImageInFlippedRect(ctx, pb, toCgRect(layout_.prevRect),
                             layout_.hasPrevPage ? 1.0f : 0.35f);
    } else if (!layout_.prevRect.empty()) {
      drawControlPill(layout_.prevRect, layout_.prevPillArgb);
      drawTextUtf8(ctx, "\xE2\x80\xB9", fontForRole(Role::Control),
                   layout_.prevRect, layout_.prevArgb, true, layout_.textShadowArgb);
    }

    if (CGImageRef nb = imageCache_.imageAt(layout_.nextImage, currentDrawElapsedMs_)) {
      drawImageInFlippedRect(ctx, nb, toCgRect(layout_.nextRect),
                             layout_.hasNextPage ? 1.0f : 0.35f);
    } else if (!layout_.nextRect.empty()) {
      drawControlPill(layout_.nextRect, layout_.nextPillArgb);
      drawTextUtf8(ctx, "\xE2\x80\xBA", fontForRole(Role::Control),
                   layout_.nextRect, layout_.nextArgb, true, layout_.textShadowArgb);
    }
  }

  if (layout_.showLangControl && !layout_.langRect.empty()) {
    drawControlPill(layout_.langRect, layout_.langPillArgb);
    drawTextUtf8(ctx, layout_.langLabel, fontForRole(Role::Control),
                 layout_.langRect, layout_.langArgb, true, layout_.textShadowArgb);
  }

  for (const auto& ov : layout_.overlays) {
    if (ov.aboveText) {
      if (CGImageRef bmp = imageCache_.imageAt(ov.image, currentDrawElapsedMs_)) {
        drawImageInFlippedRect(ctx, bmp, toCgRect(ov.rect), 1.0f);
      }
    }
  }

  CGContextRestoreGState(ctx);
}

void MacPopupPresenter::handleMouseMovedPx(float xPx, float yPx) {
  if (!visible_) return;
  const auto hit = zg::server::hitTestPopup(layout_, xPx, yPx);
  if (hit != hoveredTarget_) {
    hoveredTarget_ = hit;
    relayoutAndRepaint();
  }
}

void MacPopupPresenter::handleMouseExited() {
  if (hoveredTarget_.kind != zg::server::PopupHitKind::None ||
      pressedTarget_.kind != zg::server::PopupHitKind::None) {
    hoveredTarget_ = {};
    pressedTarget_ = {};
    if (visible_) {
      relayoutAndRepaint();
    }
  }
}

void MacPopupPresenter::handleMouseDownPx(float xPx, float yPx) {
  if (!visible_) return;
  const auto hit = zg::server::hitTestPopup(layout_, xPx, yPx);
  if (hit != pressedTarget_) {
    pressedTarget_ = hit;
    relayoutAndRepaint();
  }
}

void MacPopupPresenter::handleMouseUpPx(float xPx, float yPx) {
  if (!visible_) return;
  const auto hit = zg::server::hitTestPopup(layout_, xPx, yPx);
  const auto prevPressed = pressedTarget_;
  pressedTarget_ = {};
  if (hit.kind != zg::server::PopupHitKind::None && hit == prevPressed) {
    switch (hit.kind) {
      case zg::server::PopupHitKind::Slot:
        actions_.selectCandidateFromPopup(lastState_.sessionId, hit.slotIndex);
        break;
      case zg::server::PopupHitKind::Prev:
        if (lastState_.hasPrevPage) {
          actions_.prevPageFromPopup(lastState_.sessionId);
        }
        break;
      case zg::server::PopupHitKind::Next:
        if (lastState_.hasNextPage) {
          actions_.nextPageFromPopup(lastState_.sessionId);
        }
        break;
      case zg::server::PopupHitKind::Language:
        actions_.toggleAsciiModeFromPopup(lastState_.sessionId);
        break;
      case zg::server::PopupHitKind::None:
        break;
    }
    return;
  }
  if (visible_) {
    relayoutAndRepaint();
  }
}

void MacPopupPresenter::handleScrollDeltaY(CGFloat deltaY) {
  if (!visible_ || deltaY == 0.0) return;
  if (deltaY > 0.0 && lastState_.hasPrevPage) {
    actions_.prevPageFromPopup(lastState_.sessionId);
  } else if (deltaY < 0.0 && lastState_.hasNextPage) {
    actions_.nextPageFromPopup(lastState_.sessionId);
  }
}

void MacPopupPresenter::scheduleAnimTimer() {
  stopAnimTimer();
  if (!visible_ || !imageCache_.hasAnyAnimatedBitmap()) {
    return;
  }
  const uint64_t nowMs =
      static_cast<uint64_t>(std::llround(NSDate.timeIntervalSinceReferenceDate * 1000.0));
  if (animStartMs_ == 0) {
    animStartMs_ = nowMs;
  }
  const uint64_t elapsed = nowMs - animStartMs_;
  uint32_t nextMs = 5000u;
  auto consider = [&](const std::string& rel) {
    if (!rel.empty() && imageCache_.isAnimated(rel)) {
      nextMs = std::min(nextMs, imageCache_.msUntilNextFrame(rel, elapsed));
    }
  };
  for (const auto& p : layout_.imagePanels) consider(p.image);
  for (const auto& ov : layout_.overlays) consider(ov.image);
  for (const auto& s : layout_.slots) consider(s.highlightImage);
  if (layout_.separator.enabled) consider(layout_.separator.image);
  consider(layout_.prevImage);
  consider(layout_.nextImage);

  if (nextMs >= 5000u && !imageCache_.hasAnyAnimatedBitmap()) {
    return;
  }
  const NSTimeInterval sec = static_cast<double>(std::clamp(nextMs, 16u, 5000u)) / 1000.0;
  __block MacPopupPresenter* raw = this;
  animTimer_ = [NSTimer timerWithTimeInterval:sec
                                      repeats:NO
                                        block:^(NSTimer*) {
                                          if (raw) {
                                            raw->onAnimTimerTick();
                                          }
                                        }];
  [NSRunLoop.mainRunLoop addTimer:animTimer_ forMode:NSRunLoopCommonModes];
}

void MacPopupPresenter::stopAnimTimer() {
  if (animTimer_) {
    [animTimer_ invalidate];
    animTimer_ = nil;
  }
}

void MacPopupPresenter::onAnimTimerTick() {
  if (!visible_) {
    return;
  }
  const uint64_t nowMs =
      static_cast<uint64_t>(std::llround(NSDate.timeIntervalSinceReferenceDate * 1000.0));
  currentDrawElapsedMs_ = nowMs - animStartMs_;
  [contentView_ setNeedsDisplay:YES];
  scheduleAnimTimer();
}

}  // namespace zg::macos
