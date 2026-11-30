// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// ImageIO-backed skin asset decoder & animation frame cache for macOS popup/status bar.

#ifndef ZG_MACOS_POPUP_MAC_IMAGE_CACHE_H_
#define ZG_MACOS_POPUP_MAC_IMAGE_CACHE_H_

#import <CoreGraphics/CoreGraphics.h>
#include <cstdint>
#include <filesystem>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#include "d2d_popup_layout.h"
#include "skin_package.h"
#include "skin_settings.h"

namespace zg::macos {

struct MacAnimatedBitmap {
  std::vector<CGImageRef> frames;
  std::vector<uint32_t> frameEndMs;
  uint64_t totalDurationMs = 0;

  int width = 0;
  int height = 0;
  int opaqueLeft = 0;
  int opaqueTop = 0;
  int opaqueRight = 0;
  int opaqueBottom = 0;
  int frameInnerTop = 0;
  int frameInnerBottom = 0;
  std::vector<int16_t> colOpaqueTop;
  std::vector<int16_t> colOpaqueBottom;

  MacAnimatedBitmap() = default;
  ~MacAnimatedBitmap();
  MacAnimatedBitmap(const MacAnimatedBitmap&) = delete;
  MacAnimatedBitmap& operator=(const MacAnimatedBitmap&) = delete;
  MacAnimatedBitmap(MacAnimatedBitmap&& other) noexcept;
  MacAnimatedBitmap& operator=(MacAnimatedBitmap&& other) noexcept;

  void releaseFrames();
  bool valid() const { return width > 0 && height > 0 && !frames.empty(); }
  bool isAnimated() const { return frames.size() > 1 && totalDurationMs > 0; }
  CGImageRef frameAt(uint64_t elapsedMs) const;
  uint32_t msUntilNextFrame(uint64_t elapsedMs) const;
};

// Computes opaque bounds + per-column vertical opaque span on top-down premultiplied BGRA pixels.
void computeOpaqueProfile(const uint8_t* pbgra,
                          int w,
                          int h,
                          int& outLeft,
                          int& outTop,
                          int& outRight,
                          int& outBottom,
                          std::vector<int16_t>& outColTop,
                          std::vector<int16_t>& outColBottom);

// Detects interior text-box top/bottom for bordered 9-slice skin frames.
void detectFrameInnerVerticalBounds(const uint8_t* pbgra,
                                    int w,
                                    int h,
                                    int hSliceStart,
                                    int hSliceEnd,
                                    int& outInnerTop,
                                    int& outInnerBottom);

// Decodes a static or animated image (PNG/APNG/GIF/WebP/JPEG) via ImageIO.
bool loadAnimatedBitmapFromPath(const std::filesystem::path& filePath,
                                MacAnimatedBitmap& out,
                                int hSliceStart = -1,
                                int hSliceEnd = -1);

class MacImageCache {
 public:
  void clear();
  void preloadForPopup(const zg::server::SkinPackage& pkg,
                       const zg::server::SkinConfig& cfg,
                       bool preferCandOnlySplit);
  void preloadForStatusBar(const zg::server::SkinPackage& pkg);

  CGImageRef imageAt(const std::string& rel, uint64_t elapsedMs) const;
  bool isAnimated(const std::string& rel) const;
  uint32_t msUntilNextFrame(const std::string& rel, uint64_t elapsedMs) const;

  const std::unordered_map<std::string, zg::server::ImageSize>& imageSizes() const {
    return imageSizes_;
  }
  bool hasAnyAnimatedBitmap() const { return hasAnimatedBitmaps_; }

 private:
  void loadAssets(const std::filesystem::path& dirPath,
                  const std::vector<std::string>& rels,
                  const std::unordered_map<std::string, std::pair<int, int>>& panelSliceBands);

  std::string loadedSchemeKey_;
  std::unordered_map<std::string, MacAnimatedBitmap> bitmaps_;
  std::unordered_map<std::string, zg::server::ImageSize> imageSizes_;
  std::unordered_set<std::string> failedAssets_;
  bool hasAnimatedBitmaps_ = false;
};

}  // namespace zg::macos

#endif  // ZG_MACOS_POPUP_MAC_IMAGE_CACHE_H_
