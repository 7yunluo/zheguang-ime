// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "lang_bar_icon.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace zg::tsf {
namespace {

bool drawFontGlyph(HDC dc, const wchar_t* glyph, int size) {
  WORD index = 0;
  if (GetGlyphIndicesW(dc, glyph, 1, &index, GGI_MARK_NONEXISTING_GLYPHS) != 1 ||
      index == 0xffff) {
    // Let Windows select a fallback font if this face lacks the character.
    RECT rect{0, 0, size, size};
    return DrawTextW(dc, glyph, 1, &rect, DT_CENTER | DT_VCENTER | DT_SINGLELINE) != 0;
  }
  TEXTMETRICW metrics{};
  if (!GetTextMetricsW(dc, &metrics)) return false;
  if (SetTextAlign(dc, TA_CENTER | TA_TOP) == GDI_ERROR) return false;
  const wchar_t glyphId = static_cast<wchar_t>(index);
  return ExtTextOutW(dc, size / 2, (size - metrics.tmHeight) / 2, ETO_GLYPH_INDEX,
                     nullptr, &glyphId, 1, nullptr) != FALSE;
}

}  // namespace

HICON createGlyphIcon(const wchar_t* glyph, int size, bool lightTaskbar) {
  if (!glyph || !*glyph || size <= 0) return nullptr;

  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = size;
  bmi.bmiHeader.biHeight = -size;
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  bmi.bmiHeader.biCompression = BI_RGB;

  HDC dc = CreateCompatibleDC(nullptr);
  if (!dc) return nullptr;
  void* bits = nullptr;
  HBITMAP bitmap = CreateDIBSection(dc, &bmi, DIB_RGB_COLORS, &bits, nullptr, 0);
  if (!bitmap) {
    DeleteDC(dc);
    return nullptr;
  }

  // YaHei UI's 14px hinted 中 has a 12px frame and a 1px stem.
  // Its 13px glyph keeps the same ink height with equal counters.
  const int fontPx = size == 16 ? -13 : -MulDiv(size, 88, 100);
  HFONT font = CreateFontW(fontPx, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
                           DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
                           ANTIALIASED_QUALITY, DEFAULT_PITCH | FF_SWISS,
                           L"Microsoft YaHei UI");
  auto* pixels = static_cast<uint32_t*>(bits);
  std::fill_n(pixels, size * size, 0u);
  HGDIOBJ oldBitmap = SelectObject(dc, bitmap);
  HGDIOBJ oldFont = font ? SelectObject(dc, font) : nullptr;
  SetBkMode(dc, TRANSPARENT);
  SetTextColor(dc, RGB(255, 255, 255));
  const bool drawn = oldBitmap && oldFont && drawFontGlyph(dc, glyph, size);
  GdiFlush();
  DeleteDC(dc);
  if (font) DeleteObject(font);
  if (!drawn) {
    DeleteObject(bitmap);
    return nullptr;
  }

  // White on black gives grayscale coverage, independent of the taskbar color.
  const uint32_t fg = lightTaskbar ? 24u : 255u;
  int left = size, right = -1, top = size, bottom = -1;
  double weight = 0, sumX = 0, sumY = 0;
  for (int y = 0; y < size; ++y) {
    for (int x = 0; x < size; ++x) {
      uint32_t& pixel = pixels[y * size + x];
      const uint32_t alpha = (pixel >> 16) & 0xffu;
      const uint32_t channel = (fg * alpha + 127u) / 255u;
      pixel = (alpha << 24) | (channel * 0x010101u);
      if (alpha) {
        left = std::min(left, x);
        right = std::max(right, x);
        top = std::min(top, y);
        bottom = y;
        weight += alpha;
        sumX += x * alpha;
        sumY += y * alpha;
      }
    }
  }
  if (weight == 0) {
    DeleteObject(bitmap);
    return nullptr;
  }

  // Center the ink in whole pixels. Limit the shift on each axis so
  // only transparent pixels can wrap around a row or bitmap boundary.
  const double center = (size - 1) * 0.5;
  const int dx = std::clamp(static_cast<int>(std::round(center - sumX / weight)),
                            -left, size - 1 - right);
  const int dy = std::clamp(static_cast<int>(std::round(center - sumY / weight)),
                            -top, size - 1 - bottom);
  const int count = size * size;
  const int offset = (count - dy * size - dx) % count;
  std::rotate(pixels, pixels + offset, pixels + count);

  const int maskStride = ((size + 15) / 16) * 2;
  std::vector<uint8_t> maskBits(maskStride * size, 0u);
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

}  // namespace zg::tsf
