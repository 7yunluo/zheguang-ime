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

struct GlyphMetrics {
  int left;
  int right;
  int top;
  int bottom;
  int strongRows;
  std::vector<int> strongColumns;
  std::vector<uint8_t> alpha;
};

std::vector<uint32_t> readIcon(const wchar_t* glyph, int size, bool light) {
  HICON icon = zg::tsf::createGlyphIcon(glyph, size, light);
  ZG_CHECK(icon);
  ICONINFO info{};
  ZG_CHECK(GetIconInfo(icon, &info));
  DestroyIcon(icon);
  BITMAP bitmap{};
  ZG_CHECK(GetObjectW(info.hbmColor, sizeof(bitmap), &bitmap));
  ZG_CHECK(bitmap.bmWidth == size && bitmap.bmHeight == size &&
           bitmap.bmBitsPixel == 32);
  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = size;
  bmi.bmiHeader.biHeight = -size;
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  std::vector<uint32_t> pixels(static_cast<size_t>(size) * size);
  HDC dc = CreateCompatibleDC(nullptr);
  ZG_CHECK(GetDIBits(dc, info.hbmColor, 0, size, pixels.data(), &bmi,
                     DIB_RGB_COLORS) == size);
  DeleteDC(dc);
  DeleteObject(info.hbmColor);
  DeleteObject(info.hbmMask);
  return pixels;
}

GlyphMetrics checkGlyph(const wchar_t* glyph, int size) {
  const auto light = readIcon(glyph, size, true);
  const auto dark = readIcon(glyph, size, false);

  GlyphMetrics m{};
  m.left = size;
  m.right = -1;
  m.top = size;
  m.bottom = -1;
  m.strongRows = 0;
  m.strongColumns.assign(size, 0);
  m.alpha.resize(static_cast<size_t>(size) * size);

  for (int y = 0; y < size; ++y) {
    int strong = 0;
    for (int x = 0; x < size; ++x) {
      const size_t i = static_cast<size_t>(y) * size + x;
      const uint32_t alpha = dark[i] >> 24;
      ZG_CHECK(dark[i] == alpha * 0x01010101u);
      ZG_CHECK(light[i] ==
               (alpha << 24) + ((24u * alpha + 127u) / 255u) * 0x010101u);
      m.alpha[i] = static_cast<uint8_t>(alpha);
      if (alpha > 0) {
        m.left = (std::min)(m.left, x);
        m.right = (std::max)(m.right, x);
        m.top = (std::min)(m.top, y);
        m.bottom = y;
      }
      if (alpha == 255) {
        ++strong;
        ++m.strongColumns[x];
      }
    }
    if (strong >= size / 2) ++m.strongRows;
  }

  // Must stay clear of all four edges and be centered by bounding box.
  ZG_CHECK(m.bottom >= m.top && m.top > 0 && m.bottom < size - 1);
  ZG_CHECK(m.right >= m.left && m.left > 0 && m.right < size - 1);
  ZG_CHECK(std::abs(m.top - (size - 1 - m.bottom)) <= 1);
  ZG_CHECK(std::abs(m.left - (size - 1 - m.right)) <= 1);

  // Exact bilateral symmetry around the glyph's horizontal center.
  for (int y = m.top; y <= m.bottom; ++y) {
    for (int x = m.left; x <= m.right; ++x) {
      const int mirrorX = m.left + m.right - x;
      ZG_CHECK(m.alpha[static_cast<size_t>(y) * size + x] ==
               m.alpha[static_cast<size_t>(y) * size + mirrorX]);
    }
  }

  // Every horizontal bar must render crisply without translucent split rows.
  ZG_CHECK(m.strongRows >= 2);

  if (glyph[0] == L'\u4e2d') {
    // Central stem of U+4E2D must be centered with equal counters on both sides.
    const int maxCol =
        *std::max_element(m.strongColumns.begin(), m.strongColumns.end());
    ZG_CHECK(maxCol == m.bottom - m.top + 1);
    int stemFirst = -1, stemLast = -1;
    for (int x = m.left; x <= m.right; ++x) {
      if (m.strongColumns[x] == maxCol) {
        if (stemFirst < 0) stemFirst = x;
        stemLast = x;
      }
    }
    ZG_CHECK(stemFirst > m.left && stemLast < m.right);
    ZG_CHECK(stemFirst - m.left == m.right - stemLast);
  }

  return m;
}

void checkEdgeCases() {
  ZG_CHECK(zg::tsf::createGlyphIcon(nullptr, 16, false) == nullptr);
  ZG_CHECK(zg::tsf::createGlyphIcon(L"", 16, false) == nullptr);
  ZG_CHECK(zg::tsf::createGlyphIcon(L"\u4e2d", 0, false) == nullptr);
  ZG_CHECK(zg::tsf::createGlyphIcon(L"\u4e2d", -16, false) == nullptr);

  // Fallback path for other glyphs and small sizes (< 16px).
  const auto fallback = readIcon(L"A", 16, false);
  ZG_CHECK(std::any_of(fallback.begin(), fallback.end(),
                       [](uint32_t px) { return (px >> 24) > 0; }));
  const auto smallIcon = readIcon(L"\u4e2d", 12, true);
  ZG_CHECK(std::any_of(smallIcon.begin(), smallIcon.end(),
                       [](uint32_t px) { return (px >> 24) > 0; }));

  // Verify repeated creation/destruction does not leak GDI handles.
  const DWORD gdiBefore = GetGuiResources(GetCurrentProcess(), GR_GDIOBJECTS);
  for (int i = 0; i < 200; ++i) {
    HICON icon = zg::tsf::createGlyphIcon(
        (i & 1) ? L"\u82f1" : L"\u4e2d", 16 + (i % 5) * 4, (i & 2) != 0);
    ZG_CHECK(icon != nullptr);
    ZG_CHECK(DestroyIcon(icon) != FALSE);
  }
  const DWORD gdiAfter = GetGuiResources(GetCurrentProcess(), GR_GDIOBJECTS);
  ZG_CHECK(gdiAfter <= gdiBefore);
}

}  // namespace

int main() {
  // Verify every integer icon size from 16 (100% DPI) to 64 (400% DPI).
  for (int size = 16; size <= 64; ++size) {
    const auto cn = checkGlyph(L"\u4e2d", size);
    const auto en = checkGlyph(L"\u82f1", size);
    // Switching between U+4E2D and U+82F1 must stay locked to the exact same
    // vertical bounds and horizontal center axis (zero visual jump).
    ZG_CHECK(cn.top == en.top);
    ZG_CHECK(cn.bottom == en.bottom);
    ZG_CHECK(cn.left + cn.right == en.left + en.right);
  }
  checkEdgeCases();
  std::puts("PASS test_lang_bar_icon");
}
