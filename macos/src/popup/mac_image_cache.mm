// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "popup/mac_image_cache.h"

#import <Foundation/Foundation.h>
#import <ImageIO/ImageIO.h>

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>

#include "core/paths.h"

namespace zg::macos {
namespace {

constexpr uint32_t kMaxImageDim = 4096u;
constexpr uint32_t kMaxAnimFrames = 180u;
constexpr uint32_t kMinFrameDelayMs = 20u;
constexpr uint32_t kMaxFrameDelayMs = 5000u;
constexpr uint32_t kDefaultFrameDelayMs = 100u;

void unionOpaqueProfile(const uint8_t* pbgra,
                        int w,
                        int h,
                        bool& initialized,
                        int& outLeft,
                        int& outTop,
                        int& outRight,
                        int& outBottom,
                        std::vector<int16_t>& outColTop,
                        std::vector<int16_t>& outColBottom,
                        std::vector<int16_t>& scratchTop,
                        std::vector<int16_t>& scratchBot) {
  int l = 0, t = 0, r = w, b = h;
  computeOpaqueProfile(pbgra, w, h, l, t, r, b, scratchTop, scratchBot);
  if (!initialized) {
    outLeft = l;
    outTop = t;
    outRight = r;
    outBottom = b;
    outColTop = scratchTop;
    outColBottom = scratchBot;
    initialized = true;
  } else {
    outLeft = std::min(outLeft, l);
    outTop = std::min(outTop, t);
    outRight = std::max(outRight, r);
    outBottom = std::max(outBottom, b);
    if (static_cast<int>(outColTop.size()) == w && static_cast<int>(scratchTop.size()) == w &&
        static_cast<int>(outColBottom.size()) == w && static_cast<int>(scratchBot.size()) == w) {
      for (int x = 0; x < w; ++x) {
        const size_t idx = static_cast<size_t>(x);
        outColTop[idx] = std::min(outColTop[idx], scratchTop[idx]);
        outColBottom[idx] = std::max(outColBottom[idx], scratchBot[idx]);
      }
    }
  }
}

bool renderCGImageToPbgra(CGImageRef cgImg, int w, int h, std::vector<uint8_t>& outPbgra) {
  if (!cgImg || w <= 0 || h <= 0) {
    return false;
  }
  const size_t stride = static_cast<size_t>(w) * 4u;
  outPbgra.assign(stride * static_cast<size_t>(h), 0);

  CGColorSpaceRef cs = CGColorSpaceCreateDeviceRGB();
  if (!cs) {
    return false;
  }
  const CGBitmapInfo info = kCGImageAlphaPremultipliedFirst | kCGBitmapByteOrder32Host;
  CGContextRef ctx = CGBitmapContextCreate(outPbgra.data(), static_cast<size_t>(w),
                                           static_cast<size_t>(h), 8, stride, cs, info);
  CGColorSpaceRelease(cs);
  if (!ctx) {
    return false;
  }
  CGContextSetBlendMode(ctx, kCGBlendModeCopy);
  CGContextDrawImage(ctx, CGRectMake(0, 0, static_cast<CGFloat>(w), static_cast<CGFloat>(h)),
                     cgImg);
  CGContextRelease(ctx);
  return true;
}

uint32_t readFrameDelayMs(CGImageSourceRef src, size_t index) {
  NSDictionary* props = CFBridgingRelease(
      CGImageSourceCopyPropertiesAtIndex(src, index, nullptr));
  if (!props) {
    return kDefaultFrameDelayMs;
  }
  NSNumber* delaySec = nil;
  NSDictionary* gifDict = props[(id)kCGImagePropertyGIFDictionary];
  if (gifDict) {
    delaySec = gifDict[(id)kCGImagePropertyGIFUnclampedDelayTime];
    if (!delaySec || delaySec.doubleValue <= 0.0) {
      delaySec = gifDict[(id)kCGImagePropertyGIFDelayTime];
    }
  }
  if (!delaySec) {
    NSDictionary* pngDict = props[(id)kCGImagePropertyPNGDictionary];
    if (pngDict) {
      delaySec = pngDict[(id)kCGImagePropertyAPNGUnclampedDelayTime];
      if (!delaySec || delaySec.doubleValue <= 0.0) {
        delaySec = pngDict[(id)kCGImagePropertyAPNGDelayTime];
      }
    }
  }
  if (!delaySec) {
    NSDictionary* webpDict = props[(id)kCGImagePropertyWebPDictionary];
    if (webpDict) {
      delaySec = webpDict[(id)kCGImagePropertyWebPUnclampedDelayTime];
      if (!delaySec || delaySec.doubleValue <= 0.0) {
        delaySec = webpDict[(id)kCGImagePropertyWebPDelayTime];
      }
    }
  }
  if (!delaySec || delaySec.doubleValue <= 0.0) {
    return kDefaultFrameDelayMs;
  }
  const uint32_t ms = static_cast<uint32_t>(std::llround(delaySec.doubleValue * 1000.0));
  return std::clamp(ms, kMinFrameDelayMs, kMaxFrameDelayMs);
}

void pushUniqueRel(std::vector<std::string>& out, const std::string& rel) {
  if (!rel.empty() && std::find(out.begin(), out.end(), rel) == out.end()) {
    out.push_back(rel);
  }
}

void collectPageBtnImages(const zg::server::PageButtonSpec& btn, std::vector<std::string>& out) {
  pushUniqueRel(out, btn.image);
  pushUniqueRel(out, btn.hoverImage);
  pushUniqueRel(out, btn.downImage);
}

void collectSchemeImages(const zg::server::CombinedScheme& scheme, std::vector<std::string>& out) {
  pushUniqueRel(out, scheme.image);
  pushUniqueRel(out, scheme.separator.image);
  collectPageBtnImages(scheme.prevPage, out);
  collectPageBtnImages(scheme.nextPage, out);
  pushUniqueRel(out, scheme.highlightImage);
  for (const auto& ov : scheme.overlays) {
    pushUniqueRel(out, ov.image);
  }
}

void collectSplitImages(const zg::server::SplitScheme& scheme, std::vector<std::string>& out) {
  pushUniqueRel(out, scheme.pinyinImage);
  pushUniqueRel(out, scheme.candidateImage);
  collectPageBtnImages(scheme.prevPage, out);
  collectPageBtnImages(scheme.nextPage, out);
  for (const auto& ov : scheme.overlays) {
    pushUniqueRel(out, ov.image);
  }
}

}  // namespace

MacAnimatedBitmap::~MacAnimatedBitmap() {
  releaseFrames();
}

MacAnimatedBitmap::MacAnimatedBitmap(MacAnimatedBitmap&& other) noexcept
    : frames(std::move(other.frames)),
      frameEndMs(std::move(other.frameEndMs)),
      totalDurationMs(other.totalDurationMs),
      width(other.width),
      height(other.height),
      opaqueLeft(other.opaqueLeft),
      opaqueTop(other.opaqueTop),
      opaqueRight(other.opaqueRight),
      opaqueBottom(other.opaqueBottom),
      frameInnerTop(other.frameInnerTop),
      frameInnerBottom(other.frameInnerBottom),
      colOpaqueTop(std::move(other.colOpaqueTop)),
      colOpaqueBottom(std::move(other.colOpaqueBottom)) {
  other.frames.clear();
  other.width = 0;
  other.height = 0;
  other.totalDurationMs = 0;
}

MacAnimatedBitmap& MacAnimatedBitmap::operator=(MacAnimatedBitmap&& other) noexcept {
  if (this == &other) {
    return *this;
  }
  releaseFrames();
  frames = std::move(other.frames);
  frameEndMs = std::move(other.frameEndMs);
  totalDurationMs = other.totalDurationMs;
  width = other.width;
  height = other.height;
  opaqueLeft = other.opaqueLeft;
  opaqueTop = other.opaqueTop;
  opaqueRight = other.opaqueRight;
  opaqueBottom = other.opaqueBottom;
  frameInnerTop = other.frameInnerTop;
  frameInnerBottom = other.frameInnerBottom;
  colOpaqueTop = std::move(other.colOpaqueTop);
  colOpaqueBottom = std::move(other.colOpaqueBottom);
  other.frames.clear();
  other.width = 0;
  other.height = 0;
  other.totalDurationMs = 0;
  return *this;
}

void MacAnimatedBitmap::releaseFrames() {
  for (CGImageRef img : frames) {
    if (img) {
      CGImageRelease(img);
    }
  }
  frames.clear();
  frameEndMs.clear();
  totalDurationMs = 0;
}

CGImageRef MacAnimatedBitmap::frameAt(uint64_t elapsedMs) const {
  if (frames.empty()) {
    return nullptr;
  }
  if (frames.size() == 1 || totalDurationMs == 0 || frameEndMs.size() != frames.size()) {
    return frames[0];
  }
  const uint32_t t = static_cast<uint32_t>(elapsedMs % totalDurationMs);
  const auto it = std::upper_bound(frameEndMs.begin(), frameEndMs.end(), t);
  const size_t idx = (it == frameEndMs.end()) ? (frames.size() - 1u)
                                              : static_cast<size_t>(it - frameEndMs.begin());
  return frames[idx];
}

uint32_t MacAnimatedBitmap::msUntilNextFrame(uint64_t elapsedMs) const {
  if (!isAnimated() || frameEndMs.size() != frames.size()) {
    return 0;
  }
  const uint32_t t = static_cast<uint32_t>(elapsedMs % totalDurationMs);
  const auto it = std::upper_bound(frameEndMs.begin(), frameEndMs.end(), t);
  if (it == frameEndMs.end()) {
    return kMinFrameDelayMs;
  }
  return std::max<uint32_t>(kMinFrameDelayMs, *it - t);
}

void computeOpaqueProfile(const uint8_t* pbgra,
                          int w,
                          int h,
                          int& outLeft,
                          int& outTop,
                          int& outRight,
                          int& outBottom,
                          std::vector<int16_t>& outColTop,
                          std::vector<int16_t>& outColBottom) {
  outLeft = 0;
  outTop = 0;
  outRight = std::max(0, w);
  outBottom = std::max(0, h);
  if (w <= 0 || h <= 0) {
    outColTop.clear();
    outColBottom.clear();
    return;
  }
  const int16_t h16 = static_cast<int16_t>(std::min(h, 32767));
  outColTop.assign(static_cast<size_t>(w), h16);
  outColBottom.assign(static_cast<size_t>(w), 0);
  if (!pbgra) {
    return;
  }

  int minX = w;
  int minY = h;
  int maxX = -1;
  int maxY = -1;
  constexpr uint8_t kAlphaThresh = 16u;
  const size_t rowBytes = static_cast<size_t>(w) * 4u;

  for (int y = 0; y < h; ++y) {
    const uint8_t* row = pbgra + static_cast<size_t>(y) * rowBytes;
    const int16_t yTop = static_cast<int16_t>(y);
    const int16_t yBot = static_cast<int16_t>(y + 1);
    for (int x = 0; x < w; ++x) {
      if (row[static_cast<size_t>(x) * 4u + 3u] >= kAlphaThresh) {
        if (x < minX) minX = x;
        if (x > maxX) maxX = x;
        if (y < minY) minY = y;
        if (y > maxY) maxY = y;
        const size_t idx = static_cast<size_t>(x);
        if (yTop < outColTop[idx]) outColTop[idx] = yTop;
        if (yBot > outColBottom[idx]) outColBottom[idx] = yBot;
      }
    }
  }
  if (maxX >= minX && maxY >= minY) {
    outLeft = minX;
    outTop = minY;
    outRight = maxX + 1;
    outBottom = maxY + 1;
  }
}

void detectFrameInnerVerticalBounds(const uint8_t* pbgra,
                                    int w,
                                    int h,
                                    int hSliceStart,
                                    int hSliceEnd,
                                    int& outInnerTop,
                                    int& outInnerBottom) {
  outInnerTop = 0;
  outInnerBottom = h;
  if (!pbgra || w <= 0 || h <= 0) {
    return;
  }

  int x0 = w / 4;
  int x1 = std::max(x0 + 1, (w * 3) / 4);
  if (hSliceStart >= 0 && hSliceEnd >= 0 && hSliceStart + hSliceEnd < w) {
    const int sx0 = std::clamp(hSliceStart, 0, w - 1);
    const int sx1 = std::clamp(w - hSliceEnd, sx0 + 1, w);
    if (sx1 - sx0 >= 2) {
      x0 = sx0;
      x1 = sx1;
    }
  }
  const int bandW = std::max(1, x1 - x0);
  const size_t rowBytes = static_cast<size_t>(w) * 4u;

  auto findOpaqueSpan = [&](uint8_t alphaThresh, int& topOut, int& botOut) -> bool {
    int first = -1;
    int last = -1;
    for (int y = 0; y < h; ++y) {
      const uint8_t* row = pbgra + static_cast<size_t>(y) * rowBytes;
      int cnt = 0;
      for (int x = x0; x < x1; ++x) {
        if (row[static_cast<size_t>(x) * 4u + 3u] >= alphaThresh) {
          ++cnt;
        }
      }
      if (cnt * 2 >= bandW) {
        if (first < 0) first = y;
        last = y;
      }
    }
    if (first < 0 || last < first) {
      return false;
    }
    topOut = first;
    botOut = last + 1;
    return true;
  };

  int cardTop = 0;
  int cardBot = h;
  if (!findOpaqueSpan(128u, cardTop, cardBot) && !findOpaqueSpan(24u, cardTop, cardBot)) {
    return;
  }

  const int cardH = cardBot - cardTop;
  if (cardH < 12) {
    outInnerTop = cardTop;
    outInnerBottom = cardBot;
    return;
  }

  struct UnpremulPx {
    int r = 0;
    int g = 0;
    int b = 0;
    int a = 0;
  };
  auto readPx = [&](int y, int x) -> UnpremulPx {
    const uint8_t* p = pbgra + static_cast<size_t>(y) * rowBytes + static_cast<size_t>(x) * 4u;
    const int a = p[3];
    if (a <= 0) return {0, 0, 0, 0};
    if (a >= 255) return {p[2], p[1], p[0], 255};
    return {
        std::min(255, (static_cast<int>(p[2]) * 255 + a / 2) / a),
        std::min(255, (static_cast<int>(p[1]) * 255 + a / 2) / a),
        std::min(255, (static_cast<int>(p[0]) * 255 + a / 2) / a),
        a,
    };
  };

  auto rowMedian = [&](int y) -> UnpremulPx {
    std::vector<int> rs, gs, bs, as;
    rs.reserve(static_cast<size_t>(bandW));
    gs.reserve(static_cast<size_t>(bandW));
    bs.reserve(static_cast<size_t>(bandW));
    as.reserve(static_cast<size_t>(bandW));
    for (int x = x0; x < x1; ++x) {
      const auto px = readPx(y, x);
      rs.push_back(px.r);
      gs.push_back(px.g);
      bs.push_back(px.b);
      as.push_back(px.a);
    }
    const size_t mid = rs.size() / 2;
    std::nth_element(rs.begin(), rs.begin() + static_cast<ptrdiff_t>(mid), rs.end());
    std::nth_element(gs.begin(), gs.begin() + static_cast<ptrdiff_t>(mid), gs.end());
    std::nth_element(bs.begin(), bs.begin() + static_cast<ptrdiff_t>(mid), bs.end());
    std::nth_element(as.begin(), as.begin() + static_cast<ptrdiff_t>(mid), as.end());
    return {rs[mid], gs[mid], bs[mid], as[mid]};
  };

  const UnpremulPx refTop = rowMedian(cardTop + std::max(1, cardH / 4));
  const UnpremulPx refBot = rowMedian(cardTop + std::max(1, (cardH * 3) / 4));

  auto rowMatchesRef = [&](int y, const UnpremulPx& ref) -> bool {
    const int minA = std::max(24, ref.a - 32);
    int matched = 0;
    for (int x = x0; x < x1; ++x) {
      const auto px = readPx(y, x);
      if (px.a >= minA && std::abs(px.r - ref.r) <= 32 && std::abs(px.g - ref.g) <= 32 &&
          std::abs(px.b - ref.b) <= 32) {
        ++matched;
      }
    }
    return matched * 100 >= bandW * 82;
  };

  const int maxBorder = std::min(24, cardH / 3);
  int innerTop = -1;
  for (int y = cardTop; y < cardTop + maxBorder; ++y) {
    if (rowMatchesRef(y, refTop)) {
      innerTop = y;
      break;
    }
  }
  if (innerTop < 0) {
    innerTop = cardTop + std::min(4, maxBorder);
  }

  int innerBot = -1;
  for (int y = cardBot - 1; y >= cardBot - maxBorder; --y) {
    if (rowMatchesRef(y, refBot)) {
      innerBot = y + 1;
      break;
    }
  }
  if (innerBot < 0) {
    innerBot = cardBot - std::min(4, maxBorder);
  }

  if (innerBot - innerTop < std::max(12, cardH / 3)) {
    outInnerTop = cardTop;
    outInnerBottom = cardBot;
  } else {
    outInnerTop = innerTop;
    outInnerBottom = innerBot;
  }
}

bool loadAnimatedBitmapFromPath(const std::filesystem::path& filePath,
                                MacAnimatedBitmap& out,
                                int hSliceStart,
                                int hSliceEnd) {
  out = MacAnimatedBitmap{};
  if (filePath.empty()) {
    return false;
  }
  const std::string utf8Path = zg::pathToUtf8(filePath);
  NSString* nsPath = [NSString stringWithUTF8String:utf8Path.c_str()];
  if (!nsPath) {
    return false;
  }
  NSURL* url = [NSURL fileURLWithPath:nsPath];
  if (!url) {
    return false;
  }
  CGImageSourceRef src = CGImageSourceCreateWithURL((__bridge CFURLRef)url, nullptr);
  if (!src) {
    return false;
  }

  const size_t totalFrames = CGImageSourceGetCount(src);
  const size_t count = std::min<size_t>(totalFrames, kMaxAnimFrames);
  if (count == 0) {
    CFRelease(src);
    return false;
  }

  bool opaqueInit = false;
  std::vector<uint8_t> pixels;
  std::vector<int16_t> scratchTop;
  std::vector<int16_t> scratchBot;
  uint64_t accumMs = 0;

  for (size_t i = 0; i < count; ++i) {
    NSDictionary* opts = @{(id)kCGImageSourceShouldCache : @YES};
    CGImageRef frame = CGImageSourceCreateImageAtIndex(src, i, (__bridge CFDictionaryRef)opts);
    if (!frame) {
      continue;
    }
    const int fw = static_cast<int>(CGImageGetWidth(frame));
    const int fh = static_cast<int>(CGImageGetHeight(frame));
    if (fw <= 0 || fh <= 0 || fw > static_cast<int>(kMaxImageDim) ||
        fh > static_cast<int>(kMaxImageDim)) {
      CGImageRelease(frame);
      continue;
    }
    if (out.frames.empty()) {
      out.width = fw;
      out.height = fh;
    }

    if (renderCGImageToPbgra(frame, out.width, out.height, pixels)) {
      if (out.frames.empty() && hSliceStart >= 0) {
        detectFrameInnerVerticalBounds(pixels.data(), out.width, out.height,
                                       hSliceStart, hSliceEnd,
                                       out.frameInnerTop, out.frameInnerBottom);
      }
      unionOpaqueProfile(pixels.data(), out.width, out.height, opaqueInit,
                         out.opaqueLeft, out.opaqueTop, out.opaqueRight, out.opaqueBottom,
                         out.colOpaqueTop, out.colOpaqueBottom, scratchTop, scratchBot);
    }

    out.frames.push_back(frame);
    const uint32_t delayMs = (count > 1) ? readFrameDelayMs(src, i) : kDefaultFrameDelayMs;
    accumMs += delayMs;
    out.frameEndMs.push_back(static_cast<uint32_t>(std::min<uint64_t>(accumMs, UINT32_MAX)));
  }

  CFRelease(src);
  if (out.frames.empty()) {
    return false;
  }
  if (out.frames.size() > 1) {
    out.totalDurationMs = std::max<uint64_t>(accumMs, kMinFrameDelayMs);
  }
  return true;
}

void MacImageCache::clear() {
  bitmaps_.clear();
  imageSizes_.clear();
  failedAssets_.clear();
  loadedSchemeKey_.clear();
  hasAnimatedBitmaps_ = false;
}

void MacImageCache::preloadForPopup(const zg::server::SkinPackage& pkg,
                                    const zg::server::SkinConfig& cfg,
                                    bool preferCandOnlySplit) {
  const bool wantVertical = (cfg.orientation == "vertical");
  const bool wantSplit = (cfg.windowMode == "split");
  const auto& h1 = pkg.horizontalCombined;
  const auto& h2 = pkg.horizontalSplit;
  const auto& v1 = pkg.verticalCombined;
  const auto& v2 = pkg.verticalSplit;

  bool isVertical = wantVertical;
  bool fallbackCover = false;
  if (isVertical && !v1.hasImage() && !v2.hasCandidateImage()) {
    if (h1.hasImage() && h1.imageMode == zg::server::ImageFitMode::Cover) {
      fallbackCover = true;
    } else if (h1.hasImage() || h2.hasCandidateImage()) {
      isVertical = false;
    }
  } else if (!isVertical && !h1.hasImage() && !h2.hasCandidateImage()) {
    if (v1.hasImage() && v1.imageMode == zg::server::ImageFitMode::Cover) {
      fallbackCover = true;
    } else if (v1.hasImage() || v2.hasCandidateImage()) {
      isVertical = true;
    }
  }

  const auto& combined = fallbackCover ? (isVertical ? h1 : v1) : (isVertical ? v1 : h1);
  const auto& split = isVertical ? v2 : h2;
  const bool useSplit = (preferCandOnlySplit && split.hasCandidateImage()) ||
                        (wantSplit && split.hasPinyinImage() && split.hasCandidateImage());

  const std::string schemeKey =
      pkg.id + "|" + (isVertical ? "v" : "h") + (useSplit ? "2" : "1") +
      (fallbackCover ? "_fb" : "");
  if (schemeKey == loadedSchemeKey_) {
    return;
  }

  std::vector<std::string> rels;
  std::unordered_map<std::string, std::pair<int, int>> panelSliceBands;
  if (useSplit) {
    collectSplitImages(split, rels);
    if (!split.pinyinImage.empty()) {
      panelSliceBands[split.pinyinImage] = {split.pinyinHorizontalSlice.start,
                                            split.pinyinHorizontalSlice.end};
    }
    if (!split.candidateImage.empty()) {
      panelSliceBands[split.candidateImage] = {split.candidateHorizontalSlice.start,
                                               split.candidateHorizontalSlice.end};
    }
  } else {
    collectSchemeImages(combined, rels);
    if (!combined.image.empty()) {
      panelSliceBands[combined.image] = {combined.horizontalSlice.start,
                                         combined.horizontalSlice.end};
    }
  }

  loadAssets(pkg.dirPath, rels, panelSliceBands);
  loadedSchemeKey_ = schemeKey;
}

void MacImageCache::preloadForStatusBar(const zg::server::SkinPackage& pkg) {
  const std::string schemeKey = pkg.id + "|statusbar";
  if (schemeKey == loadedSchemeKey_) {
    return;
  }
  std::vector<std::string> rels;
  pushUniqueRel(rels, pkg.statusBar.image);
  for (const auto& btn : pkg.statusBar.buttons) {
    for (const auto& r : btn.images) pushUniqueRel(rels, r);
    for (const auto& r : btn.hoverImages) pushUniqueRel(rels, r);
    for (const auto& r : btn.downImages) pushUniqueRel(rels, r);
  }
  for (const auto& ov : pkg.statusBar.overlays) {
    pushUniqueRel(rels, ov.image);
  }
  loadAssets(pkg.dirPath, rels, {});
  loadedSchemeKey_ = schemeKey;
}

void MacImageCache::loadAssets(
    const std::filesystem::path& dirPath,
    const std::vector<std::string>& rels,
    const std::unordered_map<std::string, std::pair<int, int>>& panelSliceBands) {
  if (!bitmaps_.empty()) {
    std::unordered_set<std::string> keep(rels.begin(), rels.end());
    for (auto it = bitmaps_.begin(); it != bitmaps_.end();) {
      if (keep.count(it->first) == 0) {
        imageSizes_.erase(it->first);
        it = bitmaps_.erase(it);
      } else {
        ++it;
      }
    }
  }

  for (const auto& rel : rels) {
    if (rel.empty() || bitmaps_.count(rel) > 0 || failedAssets_.count(rel) > 0) {
      continue;
    }
    const std::filesystem::path fullPath = zg::server::resolveSkinAssetPath(dirPath, rel);
    if (fullPath.empty()) {
      failedAssets_.insert(rel);
      continue;
    }

    int hSliceStart = -1;
    int hSliceEnd = -1;
    const auto bandIt = panelSliceBands.find(rel);
    if (bandIt != panelSliceBands.end()) {
      hSliceStart = bandIt->second.first;
      hSliceEnd = bandIt->second.second;
    }

    MacAnimatedBitmap anim;
    if (!loadAnimatedBitmapFromPath(fullPath, anim, hSliceStart, hSliceEnd) || !anim.valid()) {
      failedAssets_.insert(rel);
      continue;
    }
    const bool isPanel = (bandIt != panelSliceBands.end());
    imageSizes_[rel] = zg::server::ImageSize{
        anim.width,
        anim.height,
        anim.opaqueLeft,
        anim.opaqueTop,
        anim.opaqueRight,
        anim.opaqueBottom,
        isPanel ? anim.frameInnerTop : 0,
        isPanel ? anim.frameInnerBottom : 0,
        anim.colOpaqueTop,
        anim.colOpaqueBottom,
    };
    if (anim.isAnimated()) {
      hasAnimatedBitmaps_ = true;
    }
    bitmaps_[rel] = std::move(anim);
  }
}

CGImageRef MacImageCache::imageAt(const std::string& rel, uint64_t elapsedMs) const {
  if (rel.empty()) {
    return nullptr;
  }
  const auto it = bitmaps_.find(rel);
  return (it == bitmaps_.end()) ? nullptr : it->second.frameAt(elapsedMs);
}

bool MacImageCache::isAnimated(const std::string& rel) const {
  if (rel.empty()) {
    return false;
  }
  const auto it = bitmaps_.find(rel);
  return it != bitmaps_.end() && it->second.isAnimated();
}

uint32_t MacImageCache::msUntilNextFrame(const std::string& rel, uint64_t elapsedMs) const {
  if (rel.empty()) {
    return 0;
  }
  const auto it = bitmaps_.find(rel);
  return (it == bitmaps_.end()) ? 0 : it->second.msUntilNextFrame(elapsedMs);
}

}  // namespace zg::macos
