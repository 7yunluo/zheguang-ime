// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "lang_bar_icon.h"

#include <algorithm>
#include <cstdint>
#include <vector>

namespace zg::tsf {

HICON createGlyphIcon(const wchar_t* glyph, int size, bool lightTaskbar) {
  if (!glyph || size <= 0) return nullptr;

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

  // Hint at the final pixel size. Averaging a 2x raster can split a thin
  // stroke across two translucent rows, especially the lower bar of 中.
  const int fontPx = -MulDiv(size, 88, 100);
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
  RECT rect{0, 0, size, size};
  constexpr UINT flags = DT_CENTER | DT_VCENTER | DT_SINGLELINE | DT_NOPREFIX;
  const bool drawn = oldBitmap && oldFont && DrawTextW(dc, glyph, -1, &rect, flags);
  GdiFlush();
  DeleteDC(dc);
  if (font) DeleteObject(font);
  if (!drawn) {
    DeleteObject(bitmap);
    return nullptr;
  }

  // White on black gives grayscale coverage, independent of the taskbar color.
  const uint32_t fg = lightTaskbar ? 24u : 255u;
  int top = size, bottom = -1;
  for (int y = 0; y < size; ++y) {
    for (int x = 0; x < size; ++x) {
      uint32_t& pixel = pixels[y * size + x];
      const uint32_t alpha = (pixel >> 16) & 0xffu;
      const uint32_t channel = (fg * alpha + 127u) / 255u;
      pixel = (alpha << 24) | (channel * 0x010101u);
      if (alpha) {
        top = std::min(top, y);
        bottom = y;
      }
    }
  }
  if (bottom < top) {
    DeleteObject(bitmap);
    return nullptr;
  }

  // DT_VCENTER centers the font's line box. Move only blank rows around
  // the actual glyph so switching modes keeps both characters centered.
  const int targetTop = (size - (bottom - top + 1)) / 2;
  const int rows = (top - targetTop + size) % size;
  std::rotate(pixels, pixels + rows * size, pixels + size * size);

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
