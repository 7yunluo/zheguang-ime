// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "../tsf/lang_bar_icon.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <vector>

namespace {

#define ZG_CHECK(expr)                                                      \
  do {                                                                      \
    if (!(expr)) {                                                          \
      std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #expr); \
      std::exit(1);                                                         \
    }                                                                       \
  } while (0)

std::vector<uint32_t> readIcon(const wchar_t* glyph, int size, bool light) {
  HICON icon = zg::tsf::createGlyphIcon(glyph, size, light);
  ZG_CHECK(icon);
  ICONINFO info{};
  ZG_CHECK(GetIconInfo(icon, &info));
  DestroyIcon(icon);
  BITMAP bitmap{};
  ZG_CHECK(GetObjectW(info.hbmColor, sizeof(bitmap), &bitmap));
  ZG_CHECK(bitmap.bmWidth == size && bitmap.bmHeight == size && bitmap.bmBitsPixel == 32);
  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = size;
  bmi.bmiHeader.biHeight = -size;
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  std::vector<uint32_t> pixels(size * size);
  HDC dc = CreateCompatibleDC(nullptr);
  ZG_CHECK(GetDIBits(dc, info.hbmColor, 0, size, pixels.data(), &bmi, DIB_RGB_COLORS) == size);
  DeleteDC(dc);
  DeleteObject(info.hbmColor);
  DeleteObject(info.hbmMask);
  return pixels;
}

void checkGlyph(const wchar_t* glyph, int size) {
  const auto light = readIcon(glyph, size, true);
  const auto dark = readIcon(glyph, size, false);
  int top = size, bottom = -1, strongRows = 0;
  for (int y = 0; y < size; ++y) {
    int strong = 0;
    for (int x = 0; x < size; ++x) {
      const int i = y * size + x;
      const uint32_t alpha = dark[i] >> 24;
      ZG_CHECK(dark[i] == alpha * 0x01010101u);
      ZG_CHECK(light[i] == (alpha << 24) + ((24u * alpha + 127u) / 255u) * 0x010101u);
      if (alpha > 0) {
        top = std::min(top, y);
        bottom = y;
      }
      if (alpha >= 192) ++strong;
    }
    if (strong >= size / 2) ++strongRows;
  }
  ZG_CHECK(bottom >= top && top > 0 && bottom < size - 1);
  ZG_CHECK(std::abs(top - (size - 1 - bottom)) <= 1);
  // At 16px the old 2x box filter left only one strong horizontal in each
  // glyph. Check coverage instead of pinning a particular font bitmap.
  if (size == 16) ZG_CHECK(strongRows >= 2);
}

}  // namespace

int main() {
  for (int size : {16, 20, 24, 32}) {
    checkGlyph(L"中", size);
    checkGlyph(L"英", size);
  }
  std::puts("PASS test_lang_bar_icon");
}
