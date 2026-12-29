// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "lang_bar_icon.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace zg::tsf {
namespace {

constexpr int kMaxIconSize = 4096;

struct Vec2 {
  double x;
  double y;
};

void fillRectCoverage(std::vector<double>& cov, int size,
                      double x0, double y0, double x1, double y1) {
  if (x1 <= x0 || y1 <= y0) return;
  const int ix0 = (std::max)(0, static_cast<int>(std::floor(x0)));
  const int iy0 = (std::max)(0, static_cast<int>(std::floor(y0)));
  const int ix1 = (std::min)(size, static_cast<int>(std::ceil(x1)));
  const int iy1 = (std::min)(size, static_cast<int>(std::ceil(y1)));
  for (int y = iy0; y < iy1; ++y) {
    const double oy = (std::min)(y1, static_cast<double>(y + 1)) -
                      (std::max)(y0, static_cast<double>(y));
    if (oy <= 0.0) continue;
    for (int x = ix0; x < ix1; ++x) {
      const double ox = (std::min)(x1, static_cast<double>(x + 1)) -
                        (std::max)(x0, static_cast<double>(x));
      if (ox <= 0.0) continue;
      double& cell = cov[static_cast<size_t>(y) * size + x];
      cell = (std::max)(cell, ox * oy);
    }
  }
}

double distToSegment(Vec2 p, Vec2 a, Vec2 b, double& outT) {
  const double dx = b.x - a.x;
  const double dy = b.y - a.y;
  const double lenSq = dx * dx + dy * dy;
  double t = 0.0;
  if (lenSq > 1e-12) {
    t = std::clamp(((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq, 0.0, 1.0);
  }
  outT = t;
  const double px = a.x + t * dx - p.x;
  const double py = a.y + t * dy - p.y;
  return std::sqrt(px * px + py * py);
}

// Rasterizes a symmetric pair of quadratic Bezier strokes mirrored across `cx`,
// clipped to [clipXMin, clipXMax] x [clipY0, clipY1] for crisp flat terminals.
void fillSymmetricBezierCoverage(std::vector<double>& cov, int size, double cx,
                                 Vec2 p0, Vec2 p1, Vec2 p2,
                                 double widthStart, double widthEnd,
                                 double clipY0, double clipY1,
                                 double clipXMin, double clipXMax) {
  constexpr int kSegs = 24;
  Vec2 pts[kSegs + 1];
  for (int i = 0; i <= kSegs; ++i) {
    const double t = static_cast<double>(i) / kSegs;
    const double u = 1.0 - t;
    pts[i] = {u * u * p0.x + 2.0 * u * t * p1.x + t * t * p2.x,
              u * u * p0.y + 2.0 * u * t * p1.y + t * t * p2.y};
  }

  constexpr int kSub = 4;  // 4x4 supersampling for smooth diagonals.
  const int iy0 = (std::max)(0, static_cast<int>(std::floor(clipY0)) - 1);
  const int iy1 = (std::min)(size, static_cast<int>(std::ceil(clipY1)) + 1);
  const int ix0 = (std::max)(0, static_cast<int>(std::floor(clipXMin)) - 1);
  const int ix1 = (std::min)(size, static_cast<int>(std::ceil(clipXMax)) + 1);
  for (int y = iy0; y < iy1; ++y) {
    for (int x = ix0; x < ix1; ++x) {
      int hits = 0;
      for (int sy = 0; sy < kSub; ++sy) {
        const double py = y + (sy + 0.5) / kSub;
        if (py < clipY0 || py > clipY1) continue;
        for (int sx = 0; sx < kSub; ++sx) {
          const double rawX = x + (sx + 0.5) / kSub;
          if (rawX < clipXMin || rawX > clipXMax) continue;
          const double px = (rawX > cx) ? (2.0 * cx - rawX) : rawX;
          for (int i = 0; i < kSegs; ++i) {
            double segT = 0.0;
            const double d = distToSegment({px, py}, pts[i], pts[i + 1], segT);
            const double curveT = (i + segT) / kSegs;
            const double halfW =
                0.5 * (widthStart + (widthEnd - widthStart) * curveT);
            if (d <= halfW) {
              ++hits;
              break;
            }
          }
        }
      }
      if (hits > 0) {
        const double alpha = static_cast<double>(hits) / (kSub * kSub);
        double& cell = cov[static_cast<size_t>(y) * size + x];
        cell = (std::max)(cell, alpha);
      }
    }
  }
}

int chooseStrokeWidth(int size) {
  // Crisp integer stroke width (~6.25%-8.3% of icon size):
  // 16..21 -> 1px, 22..36 -> 2px, 37..51 -> 3px, 52+ -> round(size / 15).
  return (std::max)(1, static_cast<int>(std::lround(size / 15.0)));
}

int chooseVerticalMargin(int size) {
  return (std::max)(1, static_cast<int>(std::lround(size * 0.085)));
}

std::vector<uint8_t> coverageToAlpha(const std::vector<double>& cov) {
  std::vector<uint8_t> alpha(cov.size());
  for (size_t i = 0; i < cov.size(); ++i) {
    const int val = static_cast<int>(std::lround(cov[i] * 255.0));
    alpha[i] = static_cast<uint8_t>(std::clamp(val, 0, 255));
  }
  return alpha;
}

// Original pixel-grid-aligned geometric sans-serif U+4E2D (CN mode glyph).
// Independent of Windows system font versions and ClearType/gasp settings.
std::vector<uint8_t> renderZhongAlpha(int size) {
  std::vector<double> cov(static_cast<size_t>(size) * size, 0.0);
  const int sw = chooseStrokeWidth(size);
  const int margin = chooseVerticalMargin(size);
  const int stemL = (size - sw) / 2;
  const int stemR = stemL + sw;

  const int top = margin;
  const int bottom = size - margin;
  const int h = bottom - top;

  const int maxHalf = (std::min)(stemL - 1, size - 1 - stemR);
  const int half = (std::min)(
      maxHalf,
      (std::max)(sw + 2, static_cast<int>(std::lround((size * 0.72 - sw) * 0.5))));
  const int boxL = stemL - half;
  const int boxR = stemR + half;

  const int boxTop =
      top + (std::max)(sw + 1, static_cast<int>(std::lround(h * 0.19)));
  int boxBot = top + static_cast<int>(std::lround(h * 0.62));
  if (boxBot - boxTop < 3 * sw + 1) boxBot = boxTop + 3 * sw + 1;
  // Subtle traditional CJK overhang below the bottom bar of the outer frame at >= 20px.
  const int overhang =
      (size >= 20) ? (std::max)(1, static_cast<int>(std::lround(sw * 0.55))) : 0;

  fillRectCoverage(cov, size, stemL, top, stemR, bottom);
  fillRectCoverage(cov, size, boxL, boxTop, boxR, boxTop + sw);
  fillRectCoverage(cov, size, boxL, boxBot - sw, boxR, boxBot);
  fillRectCoverage(cov, size, boxL, boxTop, boxL + sw, boxBot + overhang);
  fillRectCoverage(cov, size, boxR - sw, boxTop, boxR, boxBot + overhang);
  return coverageToAlpha(cov);
}

// Original pixel-grid-aligned geometric sans-serif U+82F1 (EN mode glyph).
// Shares exact vertical bounds and horizontal symmetry axis with renderZhongAlpha.
std::vector<uint8_t> renderYingAlpha(int size) {
  std::vector<double> cov(static_cast<size_t>(size) * size, 0.0);
  const int sw = chooseStrokeWidth(size);
  const int margin = chooseVerticalMargin(size);
  const int stemL = (size - sw) / 2;
  const int stemR = stemL + sw;
  const double cx = stemL + sw * 0.5;

  const int top = margin;
  const int bottom = size - margin;
  const int h = bottom - top;

  const int maxHalf = (std::min)(stemL - 1, size - 1 - stemR);
  const int wideHalf = (std::min)(
      maxHalf,
      (std::max)(sw + 3, static_cast<int>(std::lround((size * 0.84 - sw) * 0.5))));
  const int grassHalf =
      (std::max)(sw + 2, wideHalf - (size >= 24 ? (std::max)(1, sw / 2) : 0));
  const int boxHalf =
      (std::max)(sw + 2, static_cast<int>(std::lround(wideHalf * 0.72)));

  // Place top-radical vertical ticks symmetrically inside the outer wings.
  const int tickGap =
      (std::max)(2, static_cast<int>(std::lround((boxHalf - sw) * 0.65)));
  const int lTickR = (std::max)(stemL - grassHalf + sw + 1, stemL - tickGap);
  const int lTickL = lTickR - sw;
  const int rTickL = stemR + (stemL - lTickR);
  const int rTickR = rTickL + sw;

  const int grassTipUp =
      (std::max)(1, static_cast<int>(std::lround(h * 0.075)));
  const int grassBarY = top + grassTipUp;
  const int grassTipDn =
      (std::max)(1, static_cast<int>(std::lround(h * 0.085)));
  const int grassBot = grassBarY + sw + grassTipDn;

  int yangTopY = top + static_cast<int>(std::lround(h * 0.34));
  if (yangTopY < grassBot + 1) yangTopY = grassBot + 1;

  int midBarY = top + static_cast<int>(std::lround(h * 0.59));
  const int minBoxHole =
      (std::max)(2, static_cast<int>(std::lround(sw * 1.25)));
  if (midBarY < yangTopY + sw + minBoxHole) {
    midBarY = yangTopY + sw + minBoxHole;
  }
  const int midBarBot = midBarY + sw;

  // 1) Top grass radical horizontal bar and symmetric vertical ticks.
  fillRectCoverage(cov, size, stemL - grassHalf, grassBarY, stemR + grassHalf,
                   grassBarY + sw);
  fillRectCoverage(cov, size, lTickL, top, lTickR, grassBot);
  fillRectCoverage(cov, size, rTickL, top, rTickR, grassBot);

  // 2) Lower upper-frame (top bar + left/right walls down to wide bar).
  const int boxL = stemL - boxHalf;
  const int boxR = stemR + boxHalf;
  fillRectCoverage(cov, size, boxL, yangTopY, boxR, yangTopY + sw);
  fillRectCoverage(cov, size, boxL, yangTopY, boxL + sw, midBarBot);
  fillRectCoverage(cov, size, boxR - sw, yangTopY, boxR, midBarBot);

  // 3) Wide middle horizontal bar.
  const int wideL = stemL - wideHalf;
  const int wideR = stemR + wideHalf;
  fillRectCoverage(cov, size, wideL, midBarY, wideR, midBarBot);

  // 4) Central vertical stem.
  const int centerStemTop = (std::min)(
      yangTopY - 1,
      grassBarY + sw + (std::max)(1, (yangTopY - grassBarY - sw) / 3));
  fillRectCoverage(cov, size, stemL, centerStemTop, stemR, midBarBot);

  // 5) Symmetric sweeping curved lower legs below the wide bar.
  const double legStartY = midBarY + sw * 0.55;
  const double legEndY = static_cast<double>(bottom);
  const double legEndX = wideL + sw * 0.35;
  const double legSpanY = legEndY - legStartY;

  const Vec2 p0{cx, legStartY};
  const Vec2 p1{cx - (cx - legEndX) * 0.16, legStartY + legSpanY * 0.72};
  const Vec2 p2{legEndX, legEndY - sw * 0.32};

  const double wStart = sw * (sw == 1 ? 1.12 : 1.00);
  const double wEnd = sw * (sw == 1 ? 1.04 : 0.96);
  fillSymmetricBezierCoverage(cov, size, cx, p0, p1, p2, wStart, wEnd,
                              static_cast<double>(midBarBot) - 0.05,
                              static_cast<double>(bottom),
                              static_cast<double>(wideL),
                              static_cast<double>(wideR));
  return coverageToAlpha(cov);
}

// Generic GDI fallback for non-standard glyphs or sizes < 16px, centered by ink bbox.
bool renderGdiFallbackAlpha(const wchar_t* glyph, int size,
                            std::vector<uint8_t>& outAlpha) {
  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = size;
  bmi.bmiHeader.biHeight = -size;
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  bmi.bmiHeader.biCompression = BI_RGB;

  HDC dc = CreateCompatibleDC(nullptr);
  if (!dc) return false;
  void* bits = nullptr;
  HBITMAP bitmap = CreateDIBSection(dc, &bmi, DIB_RGB_COLORS, &bits, nullptr, 0);
  if (!bitmap || !bits) {
    if (bitmap) DeleteObject(bitmap);
    DeleteDC(dc);
    return false;
  }

  const int fontPx = -(std::max)(1, MulDiv(size, 88, 100));
  HFONT font = CreateFontW(fontPx, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
                           DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
                           ANTIALIASED_QUALITY, DEFAULT_PITCH | FF_SWISS,
                           L"Microsoft YaHei UI");
  auto* pixels = static_cast<uint32_t*>(bits);
  std::fill_n(pixels, static_cast<size_t>(size) * size, 0u);
  HGDIOBJ oldBitmap = SelectObject(dc, bitmap);
  HGDIOBJ oldFont = font ? SelectObject(dc, font) : nullptr;
  SetBkMode(dc, TRANSPARENT);
  SetTextColor(dc, RGB(255, 255, 255));
  RECT rect{0, 0, size, size};
  constexpr UINT flags = DT_CENTER | DT_VCENTER | DT_SINGLELINE | DT_NOPREFIX;
  const bool drawn = oldBitmap && oldFont && DrawTextW(dc, glyph, -1, &rect, flags);
  GdiFlush();
  if (oldFont) SelectObject(dc, oldFont);
  if (oldBitmap) SelectObject(dc, oldBitmap);
  DeleteDC(dc);
  if (font) DeleteObject(font);

  if (!drawn) {
    DeleteObject(bitmap);
    return false;
  }

  int left = size, right = -1, top = size, bottom = -1;
  std::vector<uint8_t> raw(static_cast<size_t>(size) * size, 0u);
  for (int y = 0; y < size; ++y) {
    for (int x = 0; x < size; ++x) {
      const size_t idx = static_cast<size_t>(y) * size + x;
      const uint8_t a = static_cast<uint8_t>((pixels[idx] >> 16) & 0xffu);
      raw[idx] = a;
      if (a > 0) {
        left = (std::min)(left, x);
        right = (std::max)(right, x);
        top = (std::min)(top, y);
        bottom = y;
      }
    }
  }
  DeleteObject(bitmap);

  if (bottom < top || right < left) return false;

  const int dx = (size - (right - left + 1)) / 2 - left;
  const int dy = (size - (bottom - top + 1)) / 2 - top;
  outAlpha.assign(static_cast<size_t>(size) * size, 0u);
  for (int y = top; y <= bottom; ++y) {
    for (int x = left; x <= right; ++x) {
      outAlpha[static_cast<size_t>(y + dy) * size + (x + dx)] =
          raw[static_cast<size_t>(y) * size + x];
    }
  }
  return true;
}

HICON buildAlphaIcon(const std::vector<uint8_t>& alpha, int size,
                     bool lightTaskbar) {
  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = size;
  bmi.bmiHeader.biHeight = -size;
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  bmi.bmiHeader.biCompression = BI_RGB;

  void* bits = nullptr;
  HBITMAP bitmap =
      CreateDIBSection(nullptr, &bmi, DIB_RGB_COLORS, &bits, nullptr, 0);
  if (!bitmap || !bits) {
    if (bitmap) DeleteObject(bitmap);
    return nullptr;
  }

  // Premultiplied BGRA using Windows 11 taskbar foreground luminance.
  const uint32_t fg = lightTaskbar ? 24u : 255u;
  auto* pixels = static_cast<uint32_t*>(bits);
  const size_t count = static_cast<size_t>(size) * size;
  for (size_t i = 0; i < count; ++i) {
    const uint32_t a = alpha[i];
    const uint32_t channel = (fg * a + 127u) / 255u;
    pixels[i] = (a << 24) | (channel * 0x010101u);
  }

  const int maskStride = ((size + 15) / 16) * 2;
  std::vector<uint8_t> maskBits(static_cast<size_t>(maskStride) * size, 0u);
  HBITMAP mask = CreateBitmap(size, size, 1, 1, maskBits.data());
  ICONINFO info{};
  info.fIcon = TRUE;
  info.hbmMask = mask;
  info.hbmColor = bitmap;
  HICON icon = mask ? CreateIconIndirect(&info) : nullptr;
  if (mask) DeleteObject(mask);
  DeleteObject(bitmap);
  return icon;
}

}  // namespace

HICON createGlyphIcon(const wchar_t* glyph, int size, bool lightTaskbar) {
  if (!glyph || !*glyph || size <= 0 || size > kMaxIconSize) return nullptr;

  std::vector<uint8_t> alpha;
  if (size >= 16 && glyph[0] == L'\u4e2d' && glyph[1] == L'\0') {
    alpha = renderZhongAlpha(size);
  } else if (size >= 16 && glyph[0] == L'\u82f1' && glyph[1] == L'\0') {
    alpha = renderYingAlpha(size);
  } else {
    if (!renderGdiFallbackAlpha(glyph, size, alpha)) return nullptr;
  }
  return buildAlphaIcon(alpha, size, lightTaskbar);
}

}  // namespace zg::tsf
