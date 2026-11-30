// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "animated_bitmap.h"

#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <fstream>

namespace zg::server {
namespace {

constexpr size_t kMaxImageFileBytes = 32u * 1024u * 1024u;
constexpr uint32_t kMaxImageDim = 4096u;
constexpr size_t kMaxDecodedBytesPerAsset = 24u * 1024u * 1024u;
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

constexpr uint8_t kPngSig[8] = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

uint32_t readBe32(const uint8_t* p) {
  return (static_cast<uint32_t>(p[0]) << 24) | (static_cast<uint32_t>(p[1]) << 16) |
         (static_cast<uint32_t>(p[2]) << 8) | static_cast<uint32_t>(p[3]);
}

uint16_t readBe16(const uint8_t* p) {
  return static_cast<uint16_t>((static_cast<uint16_t>(p[0]) << 8) | static_cast<uint16_t>(p[1]));
}

void writeBe32(std::vector<uint8_t>& dst, uint32_t v) {
  dst.push_back(static_cast<uint8_t>((v >> 24) & 0xFFu));
  dst.push_back(static_cast<uint8_t>((v >> 16) & 0xFFu));
  dst.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
  dst.push_back(static_cast<uint8_t>(v & 0xFFu));
}

uint32_t crc32Png(const uint8_t* data, size_t len) {
  static uint32_t table[256];
  static bool initialized = false;
  if (!initialized) {
    for (uint32_t n = 0; n < 256u; ++n) {
      uint32_t c = n;
      for (int k = 0; k < 8; ++k) {
        c = (c & 1u) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
      }
      table[n] = c;
    }
    initialized = true;
  }
  uint32_t c = 0xFFFFFFFFu;
  for (size_t i = 0; i < len; ++i) {
    c = table[(c ^ data[i]) & 0xFFu] ^ (c >> 8);
  }
  return c ^ 0xFFFFFFFFu;
}

void appendPngChunk(std::vector<uint8_t>& out,
                    const char type[4],
                    const uint8_t* payload,
                    size_t len) {
  writeBe32(out, static_cast<uint32_t>(len));
  const size_t typeOffset = out.size();
  out.insert(out.end(), reinterpret_cast<const uint8_t*>(type),
             reinterpret_cast<const uint8_t*>(type) + 4);
  if (len > 0 && payload != nullptr) {
    out.insert(out.end(), payload, payload + len);
  }
  const uint32_t crc = crc32Png(out.data() + typeOffset, 4 + len);
  writeBe32(out, crc);
}

bool readFileBytes(const std::filesystem::path& path, std::vector<uint8_t>& out) {
  std::ifstream in(path, std::ios::binary | std::ios::ate);
  if (!in) return false;
  const std::streamoff sz = in.tellg();
  if (sz <= 0 || static_cast<size_t>(sz) > kMaxImageFileBytes) return false;
  out.resize(static_cast<size_t>(sz));
  in.seekg(0, std::ios::beg);
  return static_cast<bool>(in.read(reinterpret_cast<char*>(out.data()), sz));
}

// Removed unused computeOpaqueBounds wrapper; decode paths call computeOpaqueProfile directly.

// Premultiplied BGRA alpha-over composition of a sub-rect onto a full canvas.
void compositePbgraOver(std::vector<uint8_t>& canvas,
                        int canvasW,
                        int canvasH,
                        const uint8_t* src,
                        int srcW,
                        int srcH,
                        int dstX,
                        int dstY,
                        bool overwrite) {
  const int sx0 = std::max(0, -dstX);
  const int sy0 = std::max(0, -dstY);
  const int sx1 = std::min(srcW, canvasW - dstX);
  const int sy1 = std::min(srcH, canvasH - dstY);
  if (sx0 >= sx1 || sy0 >= sy1) return;

  const size_t copyW = static_cast<size_t>(sx1 - sx0);
  const size_t srcStride = static_cast<size_t>(srcW) * 4u;
  const size_t dstStride = static_cast<size_t>(canvasW) * 4u;

  for (int sy = sy0; sy < sy1; ++sy) {
    const int ty = dstY + sy;
    const uint8_t* sp = src + static_cast<size_t>(sy) * srcStride + static_cast<size_t>(sx0) * 4u;
    uint8_t* dp =
        canvas.data() + static_cast<size_t>(ty) * dstStride + static_cast<size_t>(dstX + sx0) * 4u;
    if (overwrite) {
      std::memcpy(dp, sp, copyW * 4u);
      continue;
    }
    for (size_t i = 0; i < copyW; ++i, sp += 4, dp += 4) {
      const uint32_t sa = sp[3];
      if (sa == 0u) continue;
      if (sa == 255u) {
        dp[0] = sp[0];
        dp[1] = sp[1];
        dp[2] = sp[2];
        dp[3] = 255u;
      } else {
        const uint32_t invA = 255u - sa;
        dp[0] = static_cast<uint8_t>(std::min(255u, sp[0] + (dp[0] * invA + 127u) / 255u));
        dp[1] = static_cast<uint8_t>(std::min(255u, sp[1] + (dp[1] * invA + 127u) / 255u));
        dp[2] = static_cast<uint8_t>(std::min(255u, sp[2] + (dp[2] * invA + 127u) / 255u));
        dp[3] = static_cast<uint8_t>(std::min(255u, sa + (dp[3] * invA + 127u) / 255u));
      }
    }
  }
}

void clearPbgraRect(std::vector<uint8_t>& canvas,
                    int canvasW,
                    int canvasH,
                    int rx,
                    int ry,
                    int rw,
                    int rh) {
  const int x0 = std::clamp(rx, 0, canvasW);
  const int y0 = std::clamp(ry, 0, canvasH);
  const int x1 = std::clamp(rx + rw, 0, canvasW);
  const int y1 = std::clamp(ry + rh, 0, canvasH);
  for (int y = y0; y < y1; ++y) {
    uint8_t* row =
        canvas.data() + (static_cast<size_t>(y) * static_cast<size_t>(canvasW) +
                         static_cast<size_t>(x0)) *
                            4u;
    std::memset(row, 0, static_cast<size_t>(x1 - x0) * 4u);
  }
}

bool createD2dBitmapFromPbgra(ID2D1RenderTarget* rt,
                              const std::vector<uint8_t>& pbgra,
                              int w,
                              int h,
                              Microsoft::WRL::ComPtr<ID2D1Bitmap>& outBmp) {
  if (rt == nullptr || w <= 0 || h <= 0) return false;
  const D2D1_BITMAP_PROPERTIES props = D2D1::BitmapProperties(
      D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED));
  return SUCCEEDED(rt->CreateBitmap(D2D1::SizeU(static_cast<UINT32>(w), static_cast<UINT32>(h)),
                                    pbgra.data(), static_cast<UINT32>(w * 4), &props,
                                    outBmp.GetAddressOf())) &&
         outBmp != nullptr;
}

bool decodeMemoryImageToPbgra(IWICImagingFactory* wic,
                              const uint8_t* bytes,
                              size_t size,
                              std::vector<uint8_t>& outPixels,
                              int& outW,
                              int& outH) {
  if (wic == nullptr || bytes == nullptr || size == 0) return false;
  Microsoft::WRL::ComPtr<IWICStream> stream;
  if (FAILED(wic->CreateStream(stream.GetAddressOf())) || !stream) return false;
  if (FAILED(stream->InitializeFromMemory(const_cast<BYTE*>(bytes), static_cast<DWORD>(size)))) {
    return false;
  }
  Microsoft::WRL::ComPtr<IWICBitmapDecoder> decoder;
  if (FAILED(wic->CreateDecoderFromStream(stream.Get(), nullptr, WICDecodeMetadataCacheOnLoad,
                                          decoder.GetAddressOf())) ||
      !decoder) {
    return false;
  }
  Microsoft::WRL::ComPtr<IWICBitmapFrameDecode> frame;
  if (FAILED(decoder->GetFrame(0, frame.GetAddressOf())) || !frame) return false;
  UINT w = 0, h = 0;
  if (FAILED(frame->GetSize(&w, &h)) || w == 0 || h == 0 ||
      w > kMaxImageDim || h > kMaxImageDim) {
    return false;
  }
  Microsoft::WRL::ComPtr<IWICFormatConverter> conv;
  if (FAILED(wic->CreateFormatConverter(conv.GetAddressOf())) || !conv) return false;
  if (FAILED(conv->Initialize(frame.Get(), GUID_WICPixelFormat32bppPBGRA,
                              WICBitmapDitherTypeNone, nullptr, 0.0,
                              WICBitmapPaletteTypeCustom))) {
    return false;
  }
  outW = static_cast<int>(w);
  outH = static_cast<int>(h);
  const uint64_t stride64 = static_cast<uint64_t>(w) * 4u;
  const uint64_t total64 = stride64 * static_cast<uint64_t>(h);
  if (total64 == 0 || total64 > 0x7FFFFFFFu) return false;
  const UINT stride = static_cast<UINT>(stride64);
  outPixels.resize(static_cast<size_t>(total64));
  return SUCCEEDED(
      conv->CopyPixels(nullptr, stride, static_cast<UINT>(total64), outPixels.data()));
}

struct ApngFrameDesc {
  uint32_t width = 0;
  uint32_t height = 0;
  uint32_t xOffset = 0;
  uint32_t yOffset = 0;
  uint16_t delayNum = 0;
  uint16_t delayDen = 100;
  uint8_t disposeOp = 0;
  uint8_t blendOp = 0;
  std::vector<std::vector<uint8_t>> idatPayloads;
};

bool tryDecodeApng(IWICImagingFactory* wic,
                   ID2D1RenderTarget* rt,
                   const std::vector<uint8_t>& fileBytes,
                   AnimatedBitmap& out,
                   int hSliceStart,
                   int hSliceEnd) {
  if (fileBytes.size() < 33 || std::memcmp(fileBytes.data(), kPngSig, 8) != 0) {
    return false;
  }

  std::vector<uint8_t> ihdrData;
  struct RawChunk {
    char type[4];
    const uint8_t* ptr;
    size_t len;
  };
  std::vector<RawChunk> sharedChunks;
  uint32_t numFrames = 0;
  bool seenActl = false;
  std::vector<ApngFrameDesc> apngFrames;
  bool inFrame = false;

  size_t pos = 8;
  while (pos + 12 <= fileBytes.size()) {
    const uint32_t len = readBe32(fileBytes.data() + pos);
    const char* type = reinterpret_cast<const char*>(fileBytes.data() + pos + 4);
    const size_t dataPos = pos + 8;
    if (dataPos + len + 4 > fileBytes.size()) break;
    const uint8_t* payload = fileBytes.data() + dataPos;

    if (std::memcmp(type, "IHDR", 4) == 0 && len == 13) {
      ihdrData.assign(payload, payload + 13);
    } else if (std::memcmp(type, "acTL", 4) == 0 && len >= 8) {
      numFrames = readBe32(payload);
      seenActl = true;
    } else if (std::memcmp(type, "PLTE", 4) == 0 || std::memcmp(type, "tRNS", 4) == 0 ||
               std::memcmp(type, "gAMA", 4) == 0 || std::memcmp(type, "cHRM", 4) == 0 ||
               std::memcmp(type, "sRGB", 4) == 0 || std::memcmp(type, "iCCP", 4) == 0) {
      RawChunk rc{};
      std::memcpy(rc.type, type, 4);
      rc.ptr = payload;
      rc.len = len;
      sharedChunks.push_back(rc);
    } else if (std::memcmp(type, "fcTL", 4) == 0 && len >= 26) {
      if (apngFrames.size() >= kMaxAnimFrames) break;
      ApngFrameDesc fd;
      fd.width = readBe32(payload + 4);
      fd.height = readBe32(payload + 8);
      fd.xOffset = readBe32(payload + 12);
      fd.yOffset = readBe32(payload + 16);
      fd.delayNum = readBe16(payload + 20);
      fd.delayDen = readBe16(payload + 22);
      fd.disposeOp = payload[24];
      fd.blendOp = payload[25];
      apngFrames.push_back(std::move(fd));
      inFrame = true;
    } else if (std::memcmp(type, "IDAT", 4) == 0) {
      if (inFrame && !apngFrames.empty()) {
        apngFrames.back().idatPayloads.emplace_back(payload, payload + len);
      }
    } else if (std::memcmp(type, "fdAT", 4) == 0 && len > 4) {
      if (inFrame && !apngFrames.empty()) {
        // Strip the 4-byte sequence number from fdAT to turn it into standard IDAT data.
        apngFrames.back().idatPayloads.emplace_back(payload + 4, payload + len);
      }
    } else if (std::memcmp(type, "IEND", 4) == 0) {
      break;
    }

    pos = dataPos + len + 4;
  }

  if (!seenActl || numFrames <= 1 || ihdrData.size() != 13 || apngFrames.size() <= 1) {
    return false;
  }

  const int canvasW = static_cast<int>(readBe32(ihdrData.data()));
  const int canvasH = static_cast<int>(readBe32(ihdrData.data() + 4));
  if (canvasW <= 0 || canvasH <= 0 || static_cast<uint32_t>(canvasW) > kMaxImageDim ||
      static_cast<uint32_t>(canvasH) > kMaxImageDim) {
    return false;
  }

  const size_t frameBytes =
      static_cast<size_t>(canvasW) * static_cast<size_t>(canvasH) * 4u;
  const uint32_t maxFramesByBudget = static_cast<uint32_t>(
      std::max<size_t>(1u, kMaxDecodedBytesPerAsset / std::max<size_t>(1u, frameBytes)));
  const uint32_t frameCap = std::min(kMaxAnimFrames, maxFramesByBudget);

  std::vector<uint8_t> canvas(frameBytes, 0u);
  std::vector<uint8_t> prevCanvas;
  std::vector<uint8_t> synthPng;
  std::vector<uint8_t> framePx;
  std::vector<int16_t> scratchColTop;
  std::vector<int16_t> scratchColBot;
  out.frames.clear();
  out.width = canvasW;
  out.height = canvasH;
  out.totalDurationMs = 0;
  bool opaqueInit = false;

  for (const auto& fd : apngFrames) {
    if (out.frames.size() >= frameCap) break;
    if (fd.width == 0 || fd.height == 0 || fd.idatPayloads.empty()) continue;

    // Synthesize a valid standalone single-frame PNG for this APNG frame.
    synthPng.clear();
    synthPng.insert(synthPng.end(), kPngSig, kPngSig + 8);
    std::vector<uint8_t> frameIhdr = ihdrData;
    frameIhdr[0] = static_cast<uint8_t>((fd.width >> 24) & 0xFFu);
    frameIhdr[1] = static_cast<uint8_t>((fd.width >> 16) & 0xFFu);
    frameIhdr[2] = static_cast<uint8_t>((fd.width >> 8) & 0xFFu);
    frameIhdr[3] = static_cast<uint8_t>(fd.width & 0xFFu);
    frameIhdr[4] = static_cast<uint8_t>((fd.height >> 24) & 0xFFu);
    frameIhdr[5] = static_cast<uint8_t>((fd.height >> 16) & 0xFFu);
    frameIhdr[6] = static_cast<uint8_t>((fd.height >> 8) & 0xFFu);
    frameIhdr[7] = static_cast<uint8_t>(fd.height & 0xFFu);
    appendPngChunk(synthPng, "IHDR", frameIhdr.data(), frameIhdr.size());
    for (const auto& sc : sharedChunks) {
      appendPngChunk(synthPng, sc.type, sc.ptr, sc.len);
    }
    for (const auto& idat : fd.idatPayloads) {
      appendPngChunk(synthPng, "IDAT", idat.data(), idat.size());
    }
    appendPngChunk(synthPng, "IEND", nullptr, 0);

    int fw = 0, fh = 0;
    if (!decodeMemoryImageToPbgra(wic, synthPng.data(), synthPng.size(), framePx, fw, fh)) {
      continue;
    }

    if (fd.disposeOp == 2) {
      prevCanvas = canvas;
    }

    const bool overwrite = (fd.blendOp == 0);
    compositePbgraOver(canvas, canvasW, canvasH, framePx.data(), fw, fh,
                       static_cast<int>(fd.xOffset), static_cast<int>(fd.yOffset), overwrite);

    unionOpaqueProfile(canvas.data(), canvasW, canvasH, opaqueInit, out.opaqueLeft,
                       out.opaqueTop, out.opaqueRight, out.opaqueBottom, out.colOpaqueTop,
                       out.colOpaqueBottom, scratchColTop, scratchColBot);
    if (out.frameInnerBottom <= out.frameInnerTop) {
      detectFrameInnerVerticalBounds(canvas.data(), canvasW, canvasH, hSliceStart, hSliceEnd,
                                     out.frameInnerTop, out.frameInnerBottom);
    }

    Microsoft::WRL::ComPtr<ID2D1Bitmap> bmp;
    if (createD2dBitmapFromPbgra(rt, canvas, canvasW, canvasH, bmp)) {
      const uint32_t den = (fd.delayDen == 0) ? 100u : static_cast<uint32_t>(fd.delayDen);
      uint32_t delayMs =
          (fd.delayNum == 0)
              ? kDefaultFrameDelayMs
              : static_cast<uint32_t>((static_cast<uint64_t>(fd.delayNum) * 1000u) / den);
      delayMs = std::clamp(delayMs, kMinFrameDelayMs, kMaxFrameDelayMs);
      out.frames.push_back(AnimatedFrame{std::move(bmp), delayMs});
      out.totalDurationMs += delayMs;
    }

    if (fd.disposeOp == 1) {
      clearPbgraRect(canvas, canvasW, canvasH, static_cast<int>(fd.xOffset),
                     static_cast<int>(fd.yOffset), fw, fh);
    } else if (fd.disposeOp == 2 && !prevCanvas.empty()) {
      canvas = prevCanvas;
    }
  }

  return !out.frames.empty();
}

bool readMetaUInt(IWICMetadataQueryReader* reader, const wchar_t* query, uint32_t& outVal) {
  if (reader == nullptr) return false;
  PROPVARIANT pv;
  PropVariantInit(&pv);
  const HRESULT hr = reader->GetMetadataByName(query, &pv);
  if (FAILED(hr)) {
    PropVariantClear(&pv);
    return false;
  }
  bool ok = true;
  switch (pv.vt) {
    case VT_UI1: outVal = pv.bVal; break;
    case VT_UI2: outVal = pv.uiVal; break;
    case VT_UI4: outVal = pv.ulVal; break;
    case VT_I2: outVal = pv.iVal >= 0 ? static_cast<uint32_t>(pv.iVal) : 0u; break;
    case VT_I4: outVal = pv.lVal >= 0 ? static_cast<uint32_t>(pv.lVal) : 0u; break;
    default: ok = false; break;
  }
  PropVariantClear(&pv);
  return ok;
}

bool decodeWithWic(IWICImagingFactory* wic,
                   ID2D1RenderTarget* rt,
                   const std::vector<uint8_t>& fileBytes,
                   AnimatedBitmap& out,
                   int hSliceStart,
                   int hSliceEnd) {
  if (wic == nullptr || rt == nullptr || fileBytes.empty()) return false;
  Microsoft::WRL::ComPtr<IWICStream> stream;
  if (FAILED(wic->CreateStream(stream.GetAddressOf())) || !stream) return false;
  if (FAILED(stream->InitializeFromMemory(const_cast<BYTE*>(fileBytes.data()),
                                          static_cast<DWORD>(fileBytes.size())))) {
    return false;
  }
  Microsoft::WRL::ComPtr<IWICBitmapDecoder> decoder;
  if (FAILED(wic->CreateDecoderFromStream(stream.Get(), nullptr, WICDecodeMetadataCacheOnLoad,
                                          decoder.GetAddressOf())) ||
      !decoder) {
    return false;
  }

  UINT frameCount = 0;
  if (FAILED(decoder->GetFrameCount(&frameCount)) || frameCount == 0) {
    return false;
  }

  // Fast single-frame path (standard PNG/JPG/BMP/WebP/static GIF)
  if (frameCount == 1) {
    Microsoft::WRL::ComPtr<IWICBitmapFrameDecode> frame;
    if (FAILED(decoder->GetFrame(0, frame.GetAddressOf())) || !frame) return false;
    UINT w = 0, h = 0;
    if (FAILED(frame->GetSize(&w, &h)) || w == 0 || h == 0 ||
        w > kMaxImageDim || h > kMaxImageDim) {
      return false;
    }
    Microsoft::WRL::ComPtr<IWICFormatConverter> conv;
    if (FAILED(wic->CreateFormatConverter(conv.GetAddressOf())) || !conv) return false;
    if (FAILED(conv->Initialize(frame.Get(), GUID_WICPixelFormat32bppPBGRA,
                                WICBitmapDitherTypeNone, nullptr, 0.0,
                                WICBitmapPaletteTypeCustom))) {
      return false;
    }
    const uint64_t stride64 = static_cast<uint64_t>(w) * 4u;
    const uint64_t total64 = stride64 * static_cast<uint64_t>(h);
    if (total64 == 0 || total64 > 0x7FFFFFFFu) return false;
    const UINT stride = static_cast<UINT>(stride64);
    std::vector<uint8_t> pixels(static_cast<size_t>(total64));
    if (FAILED(conv->CopyPixels(nullptr, stride, static_cast<UINT>(total64), pixels.data()))) {
      return false;
    }
    Microsoft::WRL::ComPtr<ID2D1Bitmap> bmp;
    if (!createD2dBitmapFromPbgra(rt, pixels, static_cast<int>(w), static_cast<int>(h), bmp)) {
      return false;
    }
    out.frames.clear();
    out.frames.push_back(AnimatedFrame{std::move(bmp), 0});
    out.width = static_cast<int>(w);
    out.height = static_cast<int>(h);
    computeOpaqueProfile(pixels.data(), out.width, out.height, out.opaqueLeft, out.opaqueTop,
                         out.opaqueRight, out.opaqueBottom, out.colOpaqueTop, out.colOpaqueBottom);
    detectFrameInnerVerticalBounds(pixels.data(), out.width, out.height, hSliceStart, hSliceEnd,
                                   out.frameInnerTop, out.frameInnerBottom);
    out.totalDurationMs = 0;
    return true;
  }

  // Multi-frame path (GIF / animated WebP / multi-frame containers)
  int canvasW = 0;
  int canvasH = 0;
  Microsoft::WRL::ComPtr<IWICMetadataQueryReader> containerMeta;
  if (SUCCEEDED(decoder->GetMetadataQueryReader(containerMeta.GetAddressOf())) && containerMeta) {
    uint32_t cw = 0, ch = 0;
    if (readMetaUInt(containerMeta.Get(), L"/logscrdesc/Width", cw) &&
        readMetaUInt(containerMeta.Get(), L"/logscrdesc/Height", ch) && cw > 0 && ch > 0) {
      canvasW = static_cast<int>(cw);
      canvasH = static_cast<int>(ch);
    }
  }

  if (canvasW <= 0 || canvasH <= 0) {
    Microsoft::WRL::ComPtr<IWICBitmapFrameDecode> f0;
    UINT w0 = 0, h0 = 0;
    if (SUCCEEDED(decoder->GetFrame(0, f0.GetAddressOf())) && f0 &&
        SUCCEEDED(f0->GetSize(&w0, &h0))) {
      canvasW = static_cast<int>(w0);
      canvasH = static_cast<int>(h0);
    }
  }
  if (canvasW <= 0 || canvasH <= 0 || static_cast<uint32_t>(canvasW) > kMaxImageDim ||
      static_cast<uint32_t>(canvasH) > kMaxImageDim) {
    return false;
  }

  const size_t frameBytes =
      static_cast<size_t>(canvasW) * static_cast<size_t>(canvasH) * 4u;
  const uint32_t maxFramesByBudget = static_cast<uint32_t>(
      std::max<size_t>(1u, kMaxDecodedBytesPerAsset / std::max<size_t>(1u, frameBytes)));
  const UINT count = std::min(frameCount, std::min(kMaxAnimFrames, maxFramesByBudget));
  std::vector<uint8_t> canvas(frameBytes, 0u);
  std::vector<uint8_t> prevCanvas;
  std::vector<uint8_t> framePx;
  std::vector<int16_t> scratchColTop;
  std::vector<int16_t> scratchColBot;
  out.frames.clear();
  out.width = canvasW;
  out.height = canvasH;
  out.totalDurationMs = 0;
  bool opaqueInit = false;

  for (UINT i = 0; i < count; ++i) {
    Microsoft::WRL::ComPtr<IWICBitmapFrameDecode> frame;
    if (FAILED(decoder->GetFrame(i, frame.GetAddressOf())) || !frame) continue;
    UINT fw = 0, fh = 0;
    if (FAILED(frame->GetSize(&fw, &fh)) || fw == 0 || fh == 0 ||
        fw > kMaxImageDim || fh > kMaxImageDim) {
      continue;
    }

    uint32_t left = 0, top = 0, delayCs = 10, disposal = 0;
    bool hasGifMeta = false;
    Microsoft::WRL::ComPtr<IWICMetadataQueryReader> fmeta;
    if (SUCCEEDED(frame->GetMetadataQueryReader(fmeta.GetAddressOf())) && fmeta) {
      const bool hasLeft = readMetaUInt(fmeta.Get(), L"/imgdesc/Left", left);
      const bool hasTop = readMetaUInt(fmeta.Get(), L"/imgdesc/Top", top);
      const bool hasDelay = readMetaUInt(fmeta.Get(), L"/grctlext/Delay", delayCs);
      const bool hasDisp = readMetaUInt(fmeta.Get(), L"/grctlext/Disposal", disposal);
      hasGifMeta = hasLeft || hasTop || hasDelay || hasDisp;
    }

    Microsoft::WRL::ComPtr<IWICFormatConverter> conv;
    if (FAILED(wic->CreateFormatConverter(conv.GetAddressOf())) || !conv) continue;
    if (FAILED(conv->Initialize(frame.Get(), GUID_WICPixelFormat32bppPBGRA,
                                WICBitmapDitherTypeNone, nullptr, 0.0,
                                WICBitmapPaletteTypeCustom))) {
      continue;
    }

    const uint64_t stride64 = static_cast<uint64_t>(fw) * 4u;
    const uint64_t total64 = stride64 * static_cast<uint64_t>(fh);
    if (total64 == 0 || total64 > 0x7FFFFFFFu) continue;
    const UINT stride = static_cast<UINT>(stride64);
    framePx.resize(static_cast<size_t>(total64));
    if (FAILED(conv->CopyPixels(nullptr, stride, static_cast<UINT>(total64),
                                framePx.data()))) {
      continue;
    }

    if (disposal == 3u) {
      prevCanvas = canvas;
    }

    // Non-GIF containers (e.g. animated WebP) without GIF disposal metadata supply full frames.
    const bool overwrite = !hasGifMeta && left == 0 && top == 0 &&
                           static_cast<int>(fw) == canvasW && static_cast<int>(fh) == canvasH;
    compositePbgraOver(canvas, canvasW, canvasH, framePx.data(), static_cast<int>(fw),
                       static_cast<int>(fh), static_cast<int>(left), static_cast<int>(top),
                       overwrite);

    unionOpaqueProfile(canvas.data(), canvasW, canvasH, opaqueInit, out.opaqueLeft,
                       out.opaqueTop, out.opaqueRight, out.opaqueBottom, out.colOpaqueTop,
                       out.colOpaqueBottom, scratchColTop, scratchColBot);
    if (out.frameInnerBottom <= out.frameInnerTop) {
      detectFrameInnerVerticalBounds(canvas.data(), canvasW, canvasH, hSliceStart, hSliceEnd,
                                     out.frameInnerTop, out.frameInnerBottom);
    }

    Microsoft::WRL::ComPtr<ID2D1Bitmap> bmp;
    if (createD2dBitmapFromPbgra(rt, canvas, canvasW, canvasH, bmp)) {
      uint32_t delayMs = (delayCs < 2u) ? kDefaultFrameDelayMs : (delayCs * 10u);
      delayMs = std::clamp(delayMs, kMinFrameDelayMs, kMaxFrameDelayMs);
      out.frames.push_back(AnimatedFrame{std::move(bmp), delayMs});
      out.totalDurationMs += delayMs;
    }

    if (disposal == 2u) {
      clearPbgraRect(canvas, canvasW, canvasH, static_cast<int>(left), static_cast<int>(top),
                     static_cast<int>(fw), static_cast<int>(fh));
    } else if (disposal == 3u && !prevCanvas.empty()) {
      canvas = prevCanvas;
    }
  }

  return !out.frames.empty();
}

}  // namespace

ID2D1Bitmap* AnimatedBitmap::frameAt(uint64_t elapsedMs) const {
  if (frames.empty()) return nullptr;
  if (frames.size() == 1 || totalDurationMs == 0) {
    return frames[0].bitmap.Get();
  }
  uint64_t t = elapsedMs % totalDurationMs;
  for (const auto& f : frames) {
    const uint64_t d = std::max<uint64_t>(1u, f.delayMs);
    if (t < d) {
      return f.bitmap.Get();
    }
    t -= d;
  }
  return frames.back().bitmap.Get();
}

uint32_t AnimatedBitmap::msUntilNextFrame(uint64_t elapsedMs) const {
  if (frames.size() <= 1 || totalDurationMs == 0) {
    return kMaxFrameDelayMs;
  }
  uint64_t t = elapsedMs % totalDurationMs;
  for (const auto& f : frames) {
    const uint64_t d = std::max<uint64_t>(1u, f.delayMs);
    if (t < d) {
      return static_cast<uint32_t>(std::clamp<uint64_t>(d - t, 16u, kMaxFrameDelayMs));
    }
    t -= d;
  }
  return kMinFrameDelayMs;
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
  if (pbgra == nullptr) {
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

uint32_t inspectApngFrameCount(const uint8_t* data, size_t size) {
  if (data == nullptr || size < 33 || std::memcmp(data, kPngSig, 8) != 0) {
    return 0;
  }
  size_t pos = 8;
  while (pos + 12 <= size) {
    const uint32_t len = readBe32(data + pos);
    const char* type = reinterpret_cast<const char*>(data + pos + 4);
    const size_t dataPos = pos + 8;
    if (dataPos + len + 4 > size) break;
    if (std::memcmp(type, "acTL", 4) == 0 && len >= 8) {
      const uint32_t n = readBe32(data + dataPos);
      return n > 1 ? n : 0;
    }
    if (std::memcmp(type, "IDAT", 4) == 0 || std::memcmp(type, "IEND", 4) == 0) {
      break;
    }
    pos = dataPos + len + 4;
  }
  return 0;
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
  if (pbgra == nullptr || w <= 0 || h <= 0) return;

  // Inspect the horizontal stretch band [hSliceStart, w - hSliceEnd) which by 9-slice construction
  // spans the clean text box without corner stickers or side character illustrations.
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
    if (first < 0 || last < first) return false;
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

  // Sample interior reference colors at 25% (upper half) and 75% (lower half) so both
  // uniform frames and two-tone frames (e.g. white top / colored bottom) are handled cleanly.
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

bool loadAnimatedBitmap(IWICImagingFactory* wic,
                        ID2D1RenderTarget* rt,
                        const std::filesystem::path& filePath,
                        AnimatedBitmap& out,
                        int hSliceStart,
                        int hSliceEnd) {
  out = AnimatedBitmap{};
  if (wic == nullptr || rt == nullptr || filePath.empty()) return false;
  std::vector<uint8_t> bytes;
  if (!readFileBytes(filePath, bytes)) return false;

  if (inspectApngFrameCount(bytes.data(), bytes.size()) > 1) {
    if (tryDecodeApng(wic, rt, bytes, out, hSliceStart, hSliceEnd)) {
      return true;
    }
  }
  return decodeWithWic(wic, rt, bytes, out, hSliceStart, hSliceEnd);
}

}  // namespace zg::server
