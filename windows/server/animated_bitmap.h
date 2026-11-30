// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Multi-frame animated image loader (APNG + GIF + multi-frame WIC containers + static images)
// producing premultiplied-BGRA ID2D1Bitmaps with per-frame timing for D2D skin rendering.

#ifndef ZG_WINDOWS_SERVER_ANIMATED_BITMAP_H_
#define ZG_WINDOWS_SERVER_ANIMATED_BITMAP_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <d2d1.h>
#include <wincodec.h>
#include <wrl/client.h>

#include <cstdint>
#include <filesystem>
#include <vector>

namespace zg::server {

struct AnimatedFrame {
  Microsoft::WRL::ComPtr<ID2D1Bitmap> bitmap;
  uint32_t delayMs = 100;
};

struct AnimatedBitmap {
  std::vector<AnimatedFrame> frames;
  int width = 0;
  int height = 0;
  int opaqueLeft = 0;
  int opaqueTop = 0;
  int opaqueRight = 0;
  int opaqueBottom = 0;
  std::vector<int16_t> colOpaqueTop;     // size == width when populated; >= height means empty
  std::vector<int16_t> colOpaqueBottom;  // size == width when populated; 0 means empty
  int frameInnerTop = 0;
  int frameInnerBottom = 0;
  uint64_t totalDurationMs = 0;

  bool valid() const { return !frames.empty() && width > 0 && height > 0; }
  bool isAnimated() const { return frames.size() > 1 && totalDurationMs > 0; }

  ID2D1Bitmap* frameAt(uint64_t elapsedMs) const;
  uint32_t msUntilNextFrame(uint64_t elapsedMs) const;
};

// Scans premultiplied BGRA pixels in a single pass to compute both the overall opaque
// bounding box [outLeft..outRight, outTop..outBottom) and per-column vertical opaque bounds
// (pixels with alpha >= 16). Exposed for unit testing.
void computeOpaqueProfile(const uint8_t* pbgra,
                          int w,
                          int h,
                          int& outLeft,
                          int& outTop,
                          int& outRight,
                          int& outBottom,
                          std::vector<int16_t>& outColTop,
                          std::vector<int16_t>& outColBottom);

// Detects the inner vertical text-box bounds [outInnerTop, outInnerBottom) inside a 9-slice skin
// frame by inspecting the horizontal stretch band [hSliceStart, w - hSliceEnd) of premultiplied
// BGRA pixels (excludes outer transparent margins, character art, and top/bottom frame borders).
void detectFrameInnerVerticalBounds(const uint8_t* pbgra,
                                    int w,
                                    int h,
                                    int hSliceStart,
                                    int hSliceEnd,
                                    int& outInnerTop,
                                    int& outInnerBottom);

// Loads a static or animated image (APNG, GIF, WebP, PNG, JPG, BMP) into `out`.
// Optional `hSliceStart`/`hSliceEnd` identify the horizontal stretch band for frame detection.
// Returns true on success (at least 1 decoded frame).
bool loadAnimatedBitmap(IWICImagingFactory* wic,
                        ID2D1RenderTarget* rt,
                        const std::filesystem::path& filePath,
                        AnimatedBitmap& out,
                        int hSliceStart = -1,
                        int hSliceEnd = -1);

// Pure helper exposed for unit tests: detects whether raw bytes are a multi-frame APNG
// and returns the declared frame count (0 if not APNG or single-frame).
uint32_t inspectApngFrameCount(const uint8_t* data, size_t size);

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_ANIMATED_BITMAP_H_
