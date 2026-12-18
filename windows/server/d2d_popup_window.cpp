// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "d2d_popup_window.h"

#include <ShellScalingApi.h>
#include <windowsx.h>

#include <algorithm>
#include <cmath>
#include <cstring>

namespace zg::server {
namespace {

constexpr const wchar_t* kPopupClassName = L"ZheGuangCandidatePopup";
constexpr const wchar_t* kDefaultFontFamily = L"Microsoft YaHei UI";
constexpr UINT kWmDeferredPaint = WM_APP + 21;
constexpr UINT kWmDeferredWarmup = WM_APP + 22;
constexpr UINT_PTR kTimerAnimFrame = 1;
constexpr size_t kWidthCacheMaxPerRole = 1024;
constexpr size_t kMaxIdleDibBytes = 1024u * 1024u;  // Trim >1 MiB DIBs when popup hides
constexpr int kMaxTileDraws = 64;
constexpr size_t kMaxExternalFramePixelBytes = ipc::kMaxFrameBytes - 128u;

using GetWindowBandFn = BOOL(WINAPI*)(HWND, DWORD*);

DWORD queryPopupWindowBand(HWND hwnd) {
  static GetWindowBandFn fn = []() -> GetWindowBandFn {
    HMODULE u32 = GetModuleHandleW(L"user32.dll");
    return u32 ? reinterpret_cast<GetWindowBandFn>(GetProcAddress(u32, "GetWindowBand")) : nullptr;
  }();
  if (!fn || hwnd == nullptr) {
    return 1u;
  }
  DWORD band = 1u;
  if (!fn(hwnd, &band) || band == 0u) {
    return 1u;
  }
  return band;
}

bool needsTopmostRaise(HWND hwnd) {
  if (hwnd == nullptr) {
    return false;
  }
  if ((GetWindowLongPtrW(hwnd, GWL_EXSTYLE) & WS_EX_TOPMOST) == 0) {
    return true;
  }
  const DWORD selfBand = queryPopupWindowBand(hwnd);
  for (HWND prev = GetWindow(hwnd, GW_HWNDPREV); prev != nullptr;
       prev = GetWindow(prev, GW_HWNDPREV)) {
    if (!IsWindowVisible(prev)) {
      continue;
    }
    // Windows in higher ZBID bands (e.g. Shell_TrayWnd / Start / system overlays) always
    // sit above desktop topmost windows; never spam SetWindowPos(HWND_TOPMOST) for them.
    if (queryPopupWindowBand(prev) > selfBand) {
      continue;
    }
    return true;
  }
  return false;
}

std::wstring utf8ToWide(std::string_view utf8) {
  if (utf8.empty()) {
    return {};
  }
  const int needed = MultiByteToWideChar(
      CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), nullptr, 0);
  if (needed <= 0) {
    return {};
  }
  std::wstring out(static_cast<size_t>(needed), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()),
                      out.data(), needed);
  return out;
}

D2D1_COLOR_F argbToD2d(uint32_t argb) {
  return D2D1::ColorF(
      static_cast<float>((argb >> 16) & 0xFFu) / 255.0f,
      static_cast<float>((argb >> 8) & 0xFFu) / 255.0f,
      static_cast<float>(argb & 0xFFu) / 255.0f,
      static_cast<float>((argb >> 24) & 0xFFu) / 255.0f);
}

D2D1_RECT_F toD2dRect(const RectF& r) {
  return D2D1::RectF(r.left, r.top, r.right, r.bottom);
}

void collectSchemeImages(const CombinedScheme& c, std::vector<std::string>& out) {
  if (!c.image.empty()) out.push_back(c.image);
  if (!c.separator.image.empty()) out.push_back(c.separator.image);
  if (!c.prevPage.image.empty()) out.push_back(c.prevPage.image);
  if (!c.prevPage.hoverImage.empty()) out.push_back(c.prevPage.hoverImage);
  if (!c.prevPage.downImage.empty()) out.push_back(c.prevPage.downImage);
  if (!c.nextPage.image.empty()) out.push_back(c.nextPage.image);
  if (!c.nextPage.hoverImage.empty()) out.push_back(c.nextPage.hoverImage);
  if (!c.nextPage.downImage.empty()) out.push_back(c.nextPage.downImage);
  if (!c.highlightImage.empty()) out.push_back(c.highlightImage);
  for (const auto& ov : c.overlays) {
    if (!ov.image.empty()) out.push_back(ov.image);
  }
}

void collectSplitImages(const SplitScheme& s, std::vector<std::string>& out) {
  if (!s.pinyinImage.empty()) out.push_back(s.pinyinImage);
  if (!s.candidateImage.empty()) out.push_back(s.candidateImage);
  if (!s.prevPage.image.empty()) out.push_back(s.prevPage.image);
  if (!s.prevPage.hoverImage.empty()) out.push_back(s.prevPage.hoverImage);
  if (!s.prevPage.downImage.empty()) out.push_back(s.prevPage.downImage);
  if (!s.nextPage.image.empty()) out.push_back(s.nextPage.image);
  if (!s.nextPage.hoverImage.empty()) out.push_back(s.nextPage.hoverImage);
  if (!s.nextPage.downImage.empty()) out.push_back(s.nextPage.downImage);
  for (const auto& ov : s.overlays) {
    if (!ov.image.empty()) out.push_back(ov.image);
  }
}

}  // namespace

D2dPopupWindow::D2dPopupWindow(IPopupActions& actions, HINSTANCE hInstance)
    : actions_(actions), hInstance_(hInstance) {
  reloadSkinState();
}

D2dPopupWindow::~D2dPopupWindow() {
  hide();
  clearBitmapCache();
  clipLayer_.Reset();
  brush_.Reset();
  dcTarget_.Reset();
  if (hwnd_ != nullptr) {
    DestroyWindow(hwnd_);
    hwnd_ = nullptr;
  }
  releaseDib();
}

bool D2dPopupWindow::reloadSkinState() {
  const SkinConfig prevCfg = skinConfig_;
  const zg::SkinTokens prevTokens = skin_;
  const bool hadPackage = skinPackage_.has_value();

  skinConfig_ = loadSkinConfig();
  skin_ = resolveEffectiveSkin(skinConfig_, queryWindowsThemeState());
  if (!skinConfig_.package.empty()) {
    if (!hadPackage || skinConfig_.package != cachedPackageId_ ||
        skinConfig_.revision != cachedPackageRevision_) {
      skinPackage_ = loadSkinPackageById(skinConfig_.package);
    }
  } else {
    skinPackage_.reset();
  }
  const bool pkgChanged = (skinPackage_.has_value() != hadPackage) ||
                          (skinConfig_.package != cachedPackageId_) ||
                          (skinConfig_.revision != cachedPackageRevision_);
  if (pkgChanged) {
    clearBitmapCache();
    cachedPackageId_ = skinConfig_.package;
    cachedPackageRevision_ = skinConfig_.revision;
    if (!skinPackage_.has_value()) {
      wicFactory_.Reset();
    }
    bitmapsDirty_ = true;
  } else if (skinPackage_.has_value() &&
             (skinConfig_.orientation != prevCfg.orientation ||
              skinConfig_.windowMode != prevCfg.windowMode ||
              skinConfig_.embedPreedit != prevCfg.embedPreedit)) {
    bitmapsDirty_ = true;
  }

  const bool textNeedsRebuild =
      pkgChanged ||
      skinConfig_.fontCh != prevCfg.fontCh ||
      skinConfig_.fontEn != prevCfg.fontEn ||
      skinConfig_.fontSize != prevCfg.fontSize ||
      skinConfig_.scalePct != prevCfg.scalePct ||
      skin_.metrics.candidateTextSp != prevTokens.metrics.candidateTextSp ||
      skin_.metrics.preeditTextSp != prevTokens.metrics.preeditTextSp ||
      skin_.metrics.numberTextSp != prevTokens.metrics.numberTextSp ||
      skin_.metrics.controlTextSp != prevTokens.metrics.controlTextSp ||
      skin_.metrics.fontScale != prevTokens.metrics.fontScale;
  return textNeedsRebuild;
}

LRESULT CALLBACK D2dPopupWindow::WndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  auto* self = reinterpret_cast<D2dPopupWindow*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
  if (msg == WM_NCCREATE) {
    const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
    self = static_cast<D2dPopupWindow*>(cs->lpCreateParams);
    SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
    return TRUE;
  }
  if (self != nullptr) {
    return self->handleMessage(hwnd, msg, wp, lp);
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

LRESULT D2dPopupWindow::handleMessage(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  switch (msg) {
    case kWmDeferredPaint:
      if (paintPending_) {
        paintPending_ = false;
        if (lastState_.visible) {
          relayoutAndPaint();
        }
      }
      return 0;

    case kWmDeferredWarmup:
      if (warmupPending_) {
        warmupPending_ = false;
        if (!visible_ && !paintPending_) {
          runWarmup(warmupCaret_);
        }
      }
      return 0;

    case WM_TIMER:
      if (wp == kTimerAnimFrame) {
        if ((visible_ || externalVisible_) && hasAnimatedBitmaps_) {
          paintAndCommit(/*notifyExternal=*/externalVisible_);
        } else {
          stopAnimTimer();
        }
        return 0;
      }
      break;

    case WM_MOUSEACTIVATE:
      return MA_NOACTIVATE;

    case WM_NCHITTEST:
      return HTCLIENT;

    case WM_MOUSEMOVE: {
      if (!visible_) {
        return 0;
      }
      if (!trackingMouse_) {
        TRACKMOUSEEVENT tme{};
        tme.cbSize = sizeof(tme);
        tme.dwFlags = TME_LEAVE;
        tme.hwndTrack = hwnd;
        if (TrackMouseEvent(&tme)) {
          trackingMouse_ = true;
        }
      }
      const float x = static_cast<float>(GET_X_LPARAM(lp));
      const float y = static_cast<float>(GET_Y_LPARAM(lp));
      const PopupHitTarget hit = hitTestPopup(layout_, x, y);
      if (hit != hoveredTarget_) {
        hoveredTarget_ = hit;
        relayoutAndPaint();
      }
      return 0;
    }

    case WM_MOUSELEAVE:
      trackingMouse_ = false;
      if (hoveredTarget_.kind != PopupHitKind::None) {
        hoveredTarget_ = {};
        if (visible_) {
          relayoutAndPaint();
        }
      }
      return 0;

    case WM_LBUTTONDOWN: {
      if (!visible_) {
        return 0;
      }
      const float x = static_cast<float>(GET_X_LPARAM(lp));
      const float y = static_cast<float>(GET_Y_LPARAM(lp));
      const PopupHitTarget hit = hitTestPopup(layout_, x, y);
      pressedTarget_ = hit;
      if (pressedTarget_.kind != PopupHitKind::None) {
        SetCapture(hwnd);
        relayoutAndPaint();
      }
      return 0;
    }

    case WM_LBUTTONUP: {
      const float x = static_cast<float>(GET_X_LPARAM(lp));
      const float y = static_cast<float>(GET_Y_LPARAM(lp));
      const PopupHitTarget releasedOn = hitTestPopup(layout_, x, y);
      const PopupHitTarget wasPressed = pressedTarget_;
      pressedTarget_ = {};
      if (GetCapture() == hwnd) {
        ReleaseCapture();
      }
      if (wasPressed.kind != PopupHitKind::None) {
        const uint64_t beforeRev = stateRevision_;
        if (releasedOn == wasPressed) {
          switch (wasPressed.kind) {
            case PopupHitKind::Slot:
              actions_.selectCandidateFromPopup(lastState_.sessionId, wasPressed.slotIndex);
              break;
            case PopupHitKind::Prev:
              if (lastState_.hasPrevPage) {
                actions_.prevPageFromPopup(lastState_.sessionId);
              }
              break;
            case PopupHitKind::Next:
              if (lastState_.hasNextPage) {
                actions_.nextPageFromPopup(lastState_.sessionId);
              }
              break;
            case PopupHitKind::Language:
              actions_.toggleAsciiModeFromPopup(lastState_.sessionId);
              break;
            case PopupHitKind::None:
              break;
          }
        }
        if (visible_ && stateRevision_ == beforeRev) {
          relayoutAndPaint();
        }
      }
      return 0;
    }

    case WM_CAPTURECHANGED:
      if (pressedTarget_.kind != PopupHitKind::None) {
        pressedTarget_ = {};
        if (visible_) {
          relayoutAndPaint();
        }
      }
      return 0;

    case WM_DPICHANGED: {
      const UINT nextDpi = HIWORD(wp);
      if (nextDpi > 0 && nextDpi != dpi_) {
        if (visible_) {
          relayoutAndPaint();
        } else {
          dpi_ = nextDpi;
          rebuildTextFormats();
        }
      }
      return 0;
    }

    case WM_DISPLAYCHANGE:
      if (visible_) {
        relayoutAndPaint();
      }
      return 0;

    default:
      break;
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

bool D2dPopupWindow::ensureWindow() {
  if (hwnd_ != nullptr) {
    return true;
  }
  HINSTANCE inst = hInstance_ != nullptr ? hInstance_ : GetModuleHandleW(nullptr);
  WNDCLASSEXW existing{};
  if (!GetClassInfoExW(inst, kPopupClassName, &existing)) {
    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = &D2dPopupWindow::WndProc;
    wc.hInstance = inst;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.lpszClassName = kPopupClassName;
    if (!RegisterClassExW(&wc) && GetLastError() != ERROR_CLASS_ALREADY_EXISTS) {
      return false;
    }
  }
  hwnd_ = CreateWindowExW(
      WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_TOPMOST | WS_EX_LAYERED,
      kPopupClassName,
      L"",
      WS_POPUP,
      0,
      0,
      1,
      1,
      nullptr,
      nullptr,
      inst,
      this);
  return hwnd_ != nullptr;
}

bool D2dPopupWindow::ensureWicFactory() {
  if (wicFactory_ != nullptr) {
    return true;
  }
  return SUCCEEDED(CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER,
                                    IID_PPV_ARGS(wicFactory_.GetAddressOf())));
}

bool D2dPopupWindow::ensureD2dResources() {
  if (d2dFactory_ == nullptr) {
    if (FAILED(D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED,
                                 d2dFactory_.GetAddressOf()))) {
      return false;
    }
  }
  if (dwriteFactory_ == nullptr) {
    if (FAILED(DWriteCreateFactory(
            DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
            reinterpret_cast<IUnknown**>(dwriteFactory_.GetAddressOf())))) {
      return false;
    }
  }
  if (dcTarget_ == nullptr) {
    const D2D1_RENDER_TARGET_PROPERTIES props = D2D1::RenderTargetProperties(
        D2D1_RENDER_TARGET_TYPE_DEFAULT,
        D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED),
        96.0f, 96.0f);
    if (FAILED(d2dFactory_->CreateDCRenderTarget(&props, dcTarget_.GetAddressOf()))) {
      return false;
    }
    dcTarget_->SetTextAntialiasMode(D2D1_TEXT_ANTIALIAS_MODE_GRAYSCALE);
    clipLayer_.Reset();
    brush_.Reset();
    clearBitmapCache();
    bitmapsDirty_ = true;
  }
  if (brush_ == nullptr) {
    if (FAILED(dcTarget_->CreateSolidColorBrush(D2D1::ColorF(0.0f, 0.0f, 0.0f, 1.0f),
                                                brush_.GetAddressOf()))) {
      return false;
    }
  }
  if (clipLayer_ == nullptr) {
    (void)dcTarget_->CreateLayer(nullptr, clipLayer_.GetAddressOf());
  }
  if (roundStrokeStyle_ == nullptr && d2dFactory_ != nullptr) {
    const D2D1_STROKE_STYLE_PROPERTIES strokeProps = D2D1::StrokeStyleProperties(
        D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND,
        D2D1_LINE_JOIN_ROUND, 10.0f, D2D1_DASH_STYLE_SOLID, 0.0f);
    (void)d2dFactory_->CreateStrokeStyle(strokeProps, nullptr, 0,
                                         roundStrokeStyle_.GetAddressOf());
  }
  if (brainGeometry_ == nullptr && d2dFactory_ != nullptr) {
    Microsoft::WRL::ComPtr<ID2D1PathGeometry> geo;
    if (SUCCEEDED(d2dFactory_->CreatePathGeometry(geo.GetAddressOf())) && geo != nullptr) {
      Microsoft::WRL::ComPtr<ID2D1GeometrySink> sink;
      if (SUCCEEDED(geo->Open(sink.GetAddressOf())) && sink != nullptr) {
        auto pt = [](float x, float y) { return D2D1::Point2F(x, y); };
        auto bez = [&](float x1, float y1, float x2, float y2, float x3, float y3) {
          sink->AddBezier(D2D1::BezierSegment(pt(x1, y1), pt(x2, y2), pt(x3, y3)));
        };
        // Center fissure
        sink->BeginFigure(pt(12.0f, 5.5f), D2D1_FIGURE_BEGIN_HOLLOW);
        sink->AddLine(pt(12.0f, 18.2f));
        sink->EndFigure(D2D1_FIGURE_END_OPEN);
        // Left hemisphere
        sink->BeginFigure(pt(12.0f, 5.5f), D2D1_FIGURE_BEGIN_HOLLOW);
        bez(12.0f, 3.3f, 9.0f, 2.5f, 7.2f, 4.0f);
        bez(5.8f, 4.0f, 4.5f, 5.3f, 4.8f, 7.0f);
        bez(3.0f, 7.7f, 2.4f, 10.2f, 3.8f, 12.0f);
        bez(2.5f, 13.7f, 3.3f, 16.5f, 5.4f, 17.0f);
        bez(5.6f, 19.3f, 8.0f, 20.6f, 10.2f, 19.8f);
        bez(11.2f, 19.5f, 12.0f, 18.8f, 12.0f, 18.0f);
        sink->EndFigure(D2D1_FIGURE_END_OPEN);
        // Right hemisphere (mirror around x = 12)
        sink->BeginFigure(pt(12.0f, 5.5f), D2D1_FIGURE_BEGIN_HOLLOW);
        bez(12.0f, 3.3f, 15.0f, 2.5f, 16.8f, 4.0f);
        bez(18.2f, 4.0f, 19.5f, 5.3f, 19.2f, 7.0f);
        bez(21.0f, 7.7f, 21.6f, 10.2f, 20.2f, 12.0f);
        bez(21.5f, 13.7f, 20.7f, 16.5f, 18.6f, 17.0f);
        bez(18.4f, 19.3f, 16.0f, 20.6f, 13.8f, 19.8f);
        bez(12.8f, 19.5f, 12.0f, 18.8f, 12.0f, 18.0f);
        sink->EndFigure(D2D1_FIGURE_END_OPEN);
        // Inner sulci folds (left & right)
        sink->BeginFigure(pt(12.0f, 9.2f), D2D1_FIGURE_BEGIN_HOLLOW);
        bez(10.2f, 9.2f, 9.0f, 8.2f, 8.4f, 6.8f);
        sink->EndFigure(D2D1_FIGURE_END_OPEN);
        sink->BeginFigure(pt(6.2f, 12.5f), D2D1_FIGURE_BEGIN_HOLLOW);
        bez(7.8f, 12.5f, 9.0f, 13.5f, 9.2f, 15.2f);
        sink->EndFigure(D2D1_FIGURE_END_OPEN);
        sink->BeginFigure(pt(12.0f, 9.2f), D2D1_FIGURE_BEGIN_HOLLOW);
        bez(13.8f, 9.2f, 15.0f, 8.2f, 15.6f, 6.8f);
        sink->EndFigure(D2D1_FIGURE_END_OPEN);
        sink->BeginFigure(pt(17.8f, 12.5f), D2D1_FIGURE_BEGIN_HOLLOW);
        bez(16.2f, 12.5f, 15.0f, 13.5f, 14.8f, 15.2f);
        sink->EndFigure(D2D1_FIGURE_END_OPEN);
        if (SUCCEEDED(sink->Close())) {
          brainGeometry_ = std::move(geo);
        }
      }
    }
  }
  if (preeditFmt_ == nullptr || candNormalFmt_ == nullptr || candBoldFmt_ == nullptr ||
      numberFmt_ == nullptr || commentFmt_ == nullptr || controlFmt_ == nullptr) {
    if (!rebuildTextFormats()) {
      return false;
    }
  }
  if (bitmapsDirty_) {
    const bool preferSplit =
        lastState_.visible ? lastState_.preedit.empty() : skinConfig_.embedPreedit;
    preloadActiveSchemeBitmaps(preferSplit);
  }
  return true;
}

void D2dPopupWindow::clearBitmapCache() {
  bitmaps_.clear();
  imageSizes_.clear();
  failedAssets_.clear();
  loadedSchemeKey_.clear();
  hasAnimatedBitmaps_ = false;
  stopAnimTimer();
}

void D2dPopupWindow::stopAnimTimer() {
  if (hwnd_ != nullptr) {
    KillTimer(hwnd_, kTimerAnimFrame);
  }
}

bool D2dPopupWindow::isLayoutAnimated() const {
  const auto isAnim = [this](const std::string& rel) -> bool {
    if (rel.empty()) return false;
    const auto it = bitmaps_.find(rel);
    return it != bitmaps_.end() && it->second.isAnimated();
  };
  for (const auto& p : layout_.imagePanels) {
    if (isAnim(p.image)) return true;
  }
  for (const auto& ov : layout_.overlays) {
    if (isAnim(ov.image)) return true;
  }
  for (const auto& slot : layout_.slots) {
    if (isAnim(slot.highlightImage)) return true;
  }
  if (layout_.separator.enabled && isAnim(layout_.separator.image)) return true;
  if (isAnim(layout_.prevImage) || isAnim(layout_.nextImage)) return true;
  return false;
}

void D2dPopupWindow::scheduleAnimTimer() {
  if (!visible_ || !hasAnimatedBitmaps_ || hwnd_ == nullptr) {
    stopAnimTimer();
    return;
  }
  const uint64_t now = GetTickCount64();
  if (animStartMs_ == 0) animStartMs_ = now;
  const uint64_t elapsed = now - animStartMs_;
  uint32_t nextMs = 5000u;
  auto consider = [&](const std::string& rel) {
    if (rel.empty()) return;
    const auto it = bitmaps_.find(rel);
    if (it != bitmaps_.end() && it->second.isAnimated()) {
      nextMs = std::min(nextMs, it->second.msUntilNextFrame(elapsed));
    }
  };
  for (const auto& p : layout_.imagePanels) consider(p.image);
  for (const auto& ov : layout_.overlays) consider(ov.image);
  for (const auto& slot : layout_.slots) consider(slot.highlightImage);
  if (layout_.separator.enabled) consider(layout_.separator.image);
  consider(layout_.prevImage);
  consider(layout_.nextImage);
  SetTimer(hwnd_, kTimerAnimFrame, std::clamp(nextMs, 16u, 5000u), nullptr);
}

void D2dPopupWindow::preloadActiveSchemeBitmaps(bool preferCandOnlySplit) {
  bitmapsDirty_ = false;
  if (!skinPackage_.has_value() || dcTarget_ == nullptr) {
    return;
  }
  const auto& pkg = *skinPackage_;
  const bool wantVertical = (skinConfig_.orientation == "vertical");
  const bool wantSplit = (skinConfig_.windowMode == "split");
  const CombinedScheme& h1 = pkg.horizontalCombined;
  const SplitScheme& h2 = pkg.horizontalSplit;
  const CombinedScheme& v1 = pkg.verticalCombined;
  const SplitScheme& v2 = pkg.verticalSplit;

  bool isVertical = wantVertical;
  bool fallbackCoverToOtherOrient = false;
  if (isVertical && !v1.hasImage() && !v2.hasCandidateImage()) {
    if (h1.hasImage() && h1.imageMode == ImageFitMode::Cover) {
      fallbackCoverToOtherOrient = true;
    } else if (h1.hasImage() || h2.hasCandidateImage()) {
      isVertical = false;
    }
  } else if (!isVertical && !h1.hasImage() && !h2.hasCandidateImage()) {
    if (v1.hasImage() && v1.imageMode == ImageFitMode::Cover) {
      fallbackCoverToOtherOrient = true;
    } else if (v1.hasImage() || v2.hasCandidateImage()) {
      isVertical = true;
    }
  }

  const CombinedScheme& combined =
      fallbackCoverToOtherOrient ? (isVertical ? h1 : v1) : (isVertical ? v1 : h1);
  const SplitScheme& split = isVertical ? v2 : h2;
  const bool useSplit = (preferCandOnlySplit && split.hasCandidateImage()) ||
                        (wantSplit && split.hasPinyinImage() && split.hasCandidateImage());

  const std::string schemeKey =
      std::string(isVertical ? "v" : "h") + (useSplit ? "2" : "1") +
      (fallbackCoverToOtherOrient ? "_fb" : "");
  if (schemeKey == loadedSchemeKey_) {
    return;
  }

  if (!ensureWicFactory()) {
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

  // Evict bitmaps belonging solely to previously active schemes to keep memory bounded.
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
    if (rel.empty() || bitmaps_.count(rel) > 0 || failedAssets_.count(rel) > 0) continue;
    const std::filesystem::path fullPath = resolveSkinAssetPath(pkg.dirPath, rel);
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

    AnimatedBitmap anim;
    if (!loadAnimatedBitmap(wicFactory_.Get(), dcTarget_.Get(), fullPath, anim, hSliceStart,
                            hSliceEnd) ||
        !anim.valid()) {
      failedAssets_.insert(rel);
      continue;
    }
    const bool isPanel = (bandIt != panelSliceBands.end());
    imageSizes_[rel] = ImageSize{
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
    bitmaps_[rel] = std::move(anim);
  }
  loadedSchemeKey_ = schemeKey;
  if (animStartMs_ == 0) {
    animStartMs_ = GetTickCount64();
  }
}

void D2dPopupWindow::warmupForCaret(const ipc::WireRect& caret) {
  if (visible_ || paintPending_) {
    return;
  }
  UINT nextDpi = 96;
  RECT workArea{};
  queryMonitorForCaret(caret, nextDpi, workArea);
  const bool dpiDiff = (nextDpi > 0 && nextDpi != dpi_);
  if (warmedUp_ && !dpiDiff && !bitmapsDirty_) {
    return;
  }
  warmupCaret_ = caret;
  if (!ensureWindow()) {
    return;
  }
  if (!warmupPending_) {
    warmupPending_ = true;
    if (!PostMessageW(hwnd_, kWmDeferredWarmup, 0, 0)) {
      warmupPending_ = false;
      runWarmup(caret);
    }
  }
}

void D2dPopupWindow::warmup() {
  runWarmup(ipc::WireRect{0, 0, 1, 1});
}

void D2dPopupWindow::runWarmup(const ipc::WireRect& caret) {
  if (visible_) {
    return;
  }
  if (!ensureWindow()) {
    return;
  }
  UINT nextDpi = 96;
  RECT workArea{};
  queryMonitorForCaret(caret, nextDpi, workArea);
  const bool dpiChanged = (nextDpi > 0 && nextDpi != dpi_);
  if (warmedUp_ && !dpiChanged && !bitmapsDirty_) {
    return;
  }
  if (dpiChanged) {
    dpi_ = nextDpi;
    if (dwriteFactory_ != nullptr) {
      rebuildTextFormats();
    }
  }
  if (!ensureD2dResources()) {
    return;
  }
  if (!ensureDibSize(512, 192)) {
    return;
  }

  // Pre-populate hot glyph width cache entries (digits, labels, common Han/ASCII).
  for (const char* num : {"1", "2", "3", "4", "5", "6", "7", "8", "9",
                          "1.", "2.", "3.", "4.", "5.", "6.", "7.", "8.", "9."}) {
    (void)measureWidth(num, PopupFontRole::Number);
  }
  (void)measureWidth("你好", PopupFontRole::CandidateNormal);
  (void)measureWidth("你好", PopupFontRole::CandidateBold);
  (void)measureWidth("n", PopupFontRole::Preedit);
  (void)measureWidth("ni", PopupFontRole::Comment);
  (void)measureWidth("中", PopupFontRole::Control);

  // Run one off-screen D2D/DirectWrite draw pass (without ShowWindow)
  // so glyph atlases, font fallback, and D2D software/DC rasterizer state are fully hot
  // before the user's very first keypress.
  if (dcTarget_ != nullptr && brush_ != nullptr && memDc_ != nullptr) {
    const RECT bindRc{0, 0, 256, 96};
    if (SUCCEEDED(dcTarget_->BindDC(memDc_, &bindRc))) {
      dcTarget_->BeginDraw();
      dcTarget_->Clear(D2D1::ColorF(0.0f, 0.0f, 0.0f, 0.0f));
      brush_->SetColor(D2D1::ColorF(1.0f, 1.0f, 1.0f, 1.0f));
      dcTarget_->FillRoundedRectangle(
          D2D1::RoundedRect(D2D1::RectF(0.0f, 0.0f, 256.0f, 96.0f), 8.0f, 8.0f),
          brush_.Get());
      const D2D1_DRAW_TEXT_OPTIONS opts =
          D2D1_DRAW_TEXT_OPTIONS_CLIP | D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT;
      const D2D1_RECT_F rc = D2D1::RectF(4.0f, 4.0f, 252.0f, 44.0f);
      brush_->SetColor(D2D1::ColorF(0.0f, 0.0f, 0.0f, 1.0f));
      if (preeditFmt_) dcTarget_->DrawText(L"ni", 2, preeditFmt_.Get(), rc, brush_.Get(), opts);
      if (candBoldFmt_) dcTarget_->DrawText(L"\u4f60\u597d", 2, candBoldFmt_.Get(), rc, brush_.Get(), opts);
      if (candNormalFmt_) dcTarget_->DrawText(L"\u4f60\u597d", 2, candNormalFmt_.Get(), rc, brush_.Get(), opts);
      if (numberFmt_) dcTarget_->DrawText(L"1.", 2, numberFmt_.Get(), rc, brush_.Get(), opts);
      if (commentFmt_) dcTarget_->DrawText(L"ni", 2, commentFmt_.Get(), rc, brush_.Get(), opts);
      if (controlFmt_) dcTarget_->DrawText(L"\u4e2d", 1, controlFmt_.Get(), rc, brush_.Get(), opts);
      (void)dcTarget_->EndDraw();
    }
    // Pre-allocate DWM's WS_EX_LAYERED redirection surface while the popup remains hidden
    // (no ShowWindow / SWP_SHOWWINDOW) so the first visible UpdateLayeredWindow is instant.
    if (!layeredSurfaceWarmed_ && hwnd_ != nullptr) {
      const RECT clearRc{0, 0, 1, 1};
      if (SUCCEEDED(dcTarget_->BindDC(memDc_, &clearRc))) {
        dcTarget_->BeginDraw();
        dcTarget_->Clear(D2D1::ColorF(0.0f, 0.0f, 0.0f, 0.0f));
        (void)dcTarget_->EndDraw();
      }
      POINT ptDst{0, 0};
      SIZE sz{1, 1};
      POINT ptSrc{0, 0};
      BLENDFUNCTION blend{};
      blend.BlendOp = AC_SRC_OVER;
      blend.SourceConstantAlpha = 0;
      blend.AlphaFormat = AC_SRC_ALPHA;
      if (UpdateLayeredWindow(hwnd_, nullptr, &ptDst, &sz, memDc_, &ptSrc, 0, &blend, ULW_ALPHA)) {
        layeredSurfaceWarmed_ = true;
      }
    }
  }
  warmedUp_ = true;
}

ID2D1Bitmap* D2dPopupWindow::getBitmap(const std::string& rel) {
  if (rel.empty()) return nullptr;
  const auto it = bitmaps_.find(rel);
  return (it == bitmaps_.end()) ? nullptr : it->second.frameAt(currentDrawElapsedMs_);
}

bool D2dPopupWindow::rebuildTextFormats() {
  for (auto& cache : widthCache_) {
    cache.clear();
  }
  lineHeightCache_.fill(0.0f);
  if (dwriteFactory_ == nullptr) {
    return false;
  }
  const float dpiScale = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
  const float userScale = static_cast<float>(std::clamp(skinConfig_.scalePct, 50, 150)) / 100.0f;
  const float scale = dpiScale * userScale;

  const bool isImageSkinned =
      skinPackage_.has_value() && skinPackage_->hasAnyCandidateImage();

  // Resolve Chinese & English font families (user override > skin package > default)
  std::wstring fontCh = kDefaultFontFamily;
  std::wstring fontEn = kDefaultFontFamily;
  if (skinPackage_.has_value()) {
    if (!skinPackage_->display.fontCh.empty()) {
      fontCh = utf8ToWide(skinPackage_->display.fontCh);
    }
    if (!skinPackage_->display.fontEn.empty()) {
      fontEn = utf8ToWide(skinPackage_->display.fontEn);
    } else {
      fontEn = fontCh;
    }
  }
  if (!skinConfig_.fontCh.empty()) {
    fontCh = utf8ToWide(skinConfig_.fontCh);
    if (skinConfig_.fontEn.empty()) {
      fontEn = fontCh;
    }
  }
  if (!skinConfig_.fontEn.empty()) {
    fontEn = utf8ToWide(skinConfig_.fontEn);
  }
  if (fontCh.empty()) fontCh = kDefaultFontFamily;
  if (fontEn.empty()) fontEn = fontCh;

  const auto makeFmt = [&](const std::wstring& family, float sizeDip, DWRITE_FONT_WEIGHT weight,
                           DWRITE_TEXT_ALIGNMENT align,
                           Microsoft::WRL::ComPtr<IDWriteTextFormat>& out) -> bool {
    out.Reset();
    if (FAILED(dwriteFactory_->CreateTextFormat(
            family.c_str(), nullptr, weight, DWRITE_FONT_STYLE_NORMAL,
            DWRITE_FONT_STRETCH_NORMAL, std::max(1.0f, sizeDip), L"zh-CN",
            out.GetAddressOf()))) {
      // Fallback to default family if user entered an unavailable font name
      if (FAILED(dwriteFactory_->CreateTextFormat(
              kDefaultFontFamily, nullptr, weight, DWRITE_FONT_STYLE_NORMAL,
              DWRITE_FONT_STRETCH_NORMAL, std::max(1.0f, sizeDip), L"zh-CN",
              out.GetAddressOf()))) {
        return false;
      }
    }
    out->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
    out->SetTextAlignment(align);
    out->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
    return true;
  };

  if (isImageSkinned) {
    const float basePx = static_cast<float>(
        skinConfig_.fontSize > 0 ? skinConfig_.fontSize : skinPackage_->display.fontSize);
    const float candPx = basePx * scale;
    const float preeditPx = basePx * scale;
    const float numPx = basePx * scale;
    const float commentPx = std::max(10.0f, basePx * 0.72f) * scale;
    const float ctrlPx = std::max(11.0f, basePx * 0.90f) * scale;
    return makeFmt(fontEn, preeditPx, DWRITE_FONT_WEIGHT_NORMAL,
                   DWRITE_TEXT_ALIGNMENT_LEADING, preeditFmt_) &&
           makeFmt(fontCh, candPx, DWRITE_FONT_WEIGHT_NORMAL,
                   DWRITE_TEXT_ALIGNMENT_LEADING, candNormalFmt_) &&
           makeFmt(fontCh, candPx, DWRITE_FONT_WEIGHT_SEMI_BOLD,
                   DWRITE_TEXT_ALIGNMENT_LEADING, candBoldFmt_) &&
           makeFmt(fontEn, numPx, DWRITE_FONT_WEIGHT_NORMAL,
                   DWRITE_TEXT_ALIGNMENT_LEADING, numberFmt_) &&
           makeFmt(fontEn, commentPx, DWRITE_FONT_WEIGHT_NORMAL,
                   DWRITE_TEXT_ALIGNMENT_LEADING, commentFmt_) &&
           makeFmt(fontCh, ctrlPx, DWRITE_FONT_WEIGHT_NORMAL,
                   DWRITE_TEXT_ALIGNMENT_CENTER, controlFmt_);
  }

  const auto& m = skin_.metrics;
  const float fontScale = std::clamp(m.fontScale, 0.7f, 1.6f);
  const float baseCandSp =
      (skinConfig_.fontSize > 0) ? static_cast<float>(skinConfig_.fontSize) : m.effectiveCandidateSp();
  const float preeditSp =
      (skinConfig_.fontSize > 0) ? std::max(11.0f, baseCandSp * 0.82f) : (m.preeditTextSp * fontScale);
  const float numSp =
      (skinConfig_.fontSize > 0) ? std::max(10.0f, baseCandSp * 0.72f) : (m.numberTextSp * fontScale);
  const float ctrlSp =
      (skinConfig_.fontSize > 0) ? std::max(11.0f, baseCandSp * 0.88f) : (m.controlTextSp * fontScale);

  return makeFmt(fontEn, preeditSp * scale, DWRITE_FONT_WEIGHT_NORMAL,
                 DWRITE_TEXT_ALIGNMENT_LEADING, preeditFmt_) &&
         makeFmt(fontCh, baseCandSp * scale, DWRITE_FONT_WEIGHT_NORMAL,
                 DWRITE_TEXT_ALIGNMENT_LEADING, candNormalFmt_) &&
         makeFmt(fontCh, baseCandSp * scale, DWRITE_FONT_WEIGHT_SEMI_BOLD,
                 DWRITE_TEXT_ALIGNMENT_LEADING, candBoldFmt_) &&
         makeFmt(fontEn, numSp * scale, DWRITE_FONT_WEIGHT_NORMAL,
                 DWRITE_TEXT_ALIGNMENT_LEADING, numberFmt_) &&
         makeFmt(fontEn, baseCandSp * m.commentScale * scale, DWRITE_FONT_WEIGHT_NORMAL,
                 DWRITE_TEXT_ALIGNMENT_LEADING, commentFmt_) &&
         makeFmt(fontCh, ctrlSp * scale, DWRITE_FONT_WEIGHT_NORMAL,
                 DWRITE_TEXT_ALIGNMENT_CENTER, controlFmt_);
}

bool D2dPopupWindow::ensureDibSize(int widthPx, int heightPx) {
  if (widthPx <= 0 || heightPx <= 0) {
    return false;
  }
  if (memDc_ == nullptr) {
    HDC screenDc = GetDC(nullptr);
    memDc_ = CreateCompatibleDC(screenDc);
    ReleaseDC(nullptr, screenDc);
    if (memDc_ == nullptr) {
      return false;
    }
  }
  if (dibBmp_ != nullptr && dibWidth_ >= widthPx && dibHeight_ >= heightPx) {
    return true;
  }
  const int prevWidth = dibWidth_;
  const int prevHeight = dibHeight_;
  if (dibBmp_ != nullptr) {
    SelectObject(memDc_, oldBmp_);
    DeleteObject(dibBmp_);
    dibBmp_ = nullptr;
    oldBmp_ = nullptr;
    dibBits_ = nullptr;
    dibWidth_ = 0;
    dibHeight_ = 0;
  }

  const int allocWidth = std::max({512, prevWidth, (widthPx + 255) & ~255});
  const int allocHeight = std::max({128, prevHeight, (heightPx + 63) & ~63});

  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = allocWidth;
  bmi.bmiHeader.biHeight = -allocHeight;  // top-down
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  bmi.bmiHeader.biCompression = BI_RGB;

  void* bits = nullptr;
  HBITMAP bmp = CreateDIBSection(memDc_, &bmi, DIB_RGB_COLORS, &bits, nullptr, 0);
  if (bmp == nullptr || bits == nullptr) {
    if (bmp != nullptr) {
      DeleteObject(bmp);
    }
    return false;
  }
  oldBmp_ = SelectObject(memDc_, bmp);
  dibBmp_ = bmp;
  dibBits_ = bits;
  dibWidth_ = allocWidth;
  dibHeight_ = allocHeight;
  return true;
}

void D2dPopupWindow::releaseDib() {
  if (memDc_ != nullptr) {
    if (oldBmp_ != nullptr) {
      SelectObject(memDc_, oldBmp_);
      oldBmp_ = nullptr;
    }
    if (dibBmp_ != nullptr) {
      DeleteObject(dibBmp_);
      dibBmp_ = nullptr;
    }
    DeleteDC(memDc_);
    memDc_ = nullptr;
  }
  dibBits_ = nullptr;
  dibWidth_ = 0;
  dibHeight_ = 0;
}

void D2dPopupWindow::queryMonitorForCaret(const ipc::WireRect& caret,
                                          UINT& outDpi,
                                          RECT& outWorkArea) const {
  HMONITOR mon = nullptr;
  if (caret.left == 0 && caret.top == 0 && caret.right == 0 && caret.bottom == 0) {
    HWND fg = GetForegroundWindow();
    if (fg != nullptr) {
      mon = MonitorFromWindow(fg, MONITOR_DEFAULTTONEAREST);
    }
    if (mon == nullptr) {
      mon = MonitorFromPoint(POINT{0, 0}, MONITOR_DEFAULTTONEAREST);
    }
  } else {
    RECT caretRc{
        caret.left,
        caret.top,
        std::max<LONG>(caret.right, caret.left + 1),
        std::max<LONG>(caret.bottom, caret.top + 1),
    };
    mon = MonitorFromRect(&caretRc, MONITOR_DEFAULTTONEAREST);
  }
  UINT dx = 96;
  UINT dy = 96;
  if (mon != nullptr && SUCCEEDED(GetDpiForMonitor(mon, MDT_EFFECTIVE_DPI, &dx, &dy)) &&
      dx > 0) {
    outDpi = dx;
  } else {
    outDpi = 96;
  }

  MONITORINFO mi{};
  mi.cbSize = sizeof(mi);
  if (mon != nullptr && GetMonitorInfoW(mon, &mi)) {
    outWorkArea = mi.rcWork;
  } else {
    outWorkArea = RECT{0, 0, GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN)};
  }
}

void D2dPopupWindow::update(const PopupState& state) {
  if (!state.visible) {
    hide();
    return;
  }
  if (pressedTarget_.kind != PopupHitKind::None) {
    pressedTarget_ = {};
    if (hwnd_ != nullptr && GetCapture() == hwnd_) {
      ReleaseCapture();
    }
  }
  hoveredTarget_ = {};
  lastState_ = state;
  ++stateRevision_;
  if (!ensureWindow()) {
    return;
  }
  if (state.externalPresent) {
    paintPending_ = false;
    relayoutAndPaint(/*notifyExternal=*/false);
    return;
  }
  if (!paintPending_) {
    paintPending_ = true;
    if (!PostMessageW(hwnd_, kWmDeferredPaint, 0, 0)) {
      paintPending_ = false;
      relayoutAndPaint(/*notifyExternal=*/false);
    }
  }
}

void D2dPopupWindow::hide() {
  const bool wasExternalVisible = externalVisible_;
  const uint64_t prevExternalSession = renderedFrameSessionId_;
  ++stateRevision_;
  paintPending_ = false;
  stopAnimTimer();
  lastState_.visible = false;
  hoveredTarget_ = {};
  pressedTarget_ = {};
  trackingMouse_ = false;
  if (hwnd_ != nullptr && GetCapture() == hwnd_) {
    ReleaseCapture();
  }
  if (hwnd_ != nullptr && visible_) {
    ShowWindow(hwnd_, SW_HIDE);
  }
  visible_ = false;
  externalVisible_ = false;
  if (wasExternalVisible || renderedFrame_.visible != 0) {
    ++renderedFrameRevision_;
    renderedFrame_ = {};
    renderedFrame_.revision = renderedFrameRevision_;
    renderedFrame_.visible = 0;
    if (wasExternalVisible && externalFrameReadyCb_ && prevExternalSession != 0) {
      externalFrameReadyCb_(prevExternalSession);
    }
  }
  if (dibBmp_ != nullptr &&
      static_cast<size_t>(dibWidth_) * static_cast<size_t>(dibHeight_) * 4u > kMaxIdleDibBytes) {
    releaseDib();
  }
}

void D2dPopupWindow::onSkinSettingsChanged() {
  const bool textNeedsRebuild = reloadSkinState();
  if (textNeedsRebuild && dwriteFactory_ != nullptr) {
    rebuildTextFormats();
  }
  if (dcTarget_ != nullptr && bitmapsDirty_) {
    const bool preferSplit =
        lastState_.visible ? lastState_.preedit.empty() : skinConfig_.embedPreedit;
    preloadActiveSchemeBitmaps(preferSplit);
  }
  if ((visible_ || externalVisible_ || paintPending_) && lastState_.visible) {
    relayoutAndPaint(/*notifyExternal=*/externalVisible_);
  }
}

void D2dPopupWindow::relayoutAndPaint(bool notifyExternal) {
  paintPending_ = false;
  if (!ensureWindow() || !ensureD2dResources()) {
    return;
  }
  // Lazily load missing bitmaps if preedit visibility switched between H1/H2 or V1/V2.
  if (skinPackage_.has_value()) {
    preloadActiveSchemeBitmaps(/*preferCandOnlySplit=*/lastState_.preedit.empty());
  }
  UINT nextDpi = 96;
  RECT workArea{};
  queryMonitorForCaret(lastState_.caretRect, nextDpi, workArea);
  if (nextDpi != dpi_) {
    dpi_ = nextDpi;
    rebuildTextFormats();
  }

  PopupStyleContext ctx;
  ctx.skin = skin_;
  ctx.config = skinConfig_;
  ctx.package = skinPackage_.has_value() ? &(*skinPackage_) : nullptr;
  ctx.imageSizes = &imageSizes_;

  layout_ = computePopupLayoutStyled(lastState_, ctx, dpi_, workArea, *this,
                                     hoveredTarget_, pressedTarget_);
  hasAnimatedBitmaps_ = isLayoutAnimated();
  if (!hasAnimatedBitmaps_) {
    stopAnimTimer();
  }
  paintAndCommit(notifyExternal);
}

bool D2dPopupWindow::paintAndCommit(bool notifyExternal) {
  if (!ensureDibSize(layout_.widthPx, layout_.heightPx)) {
    return false;
  }
  const uint64_t nowMs = GetTickCount64();
  if (animStartMs_ == 0) animStartMs_ = nowMs;
  currentDrawElapsedMs_ = nowMs - animStartMs_;

  if (!drawScene()) {
    clipLayer_.Reset();
    brush_.Reset();
    dcTarget_.Reset();
    clearBitmapCache();
    bitmapsDirty_ = true;
    if (!ensureD2dResources() || !drawScene()) {
      return false;
    }
    hasAnimatedBitmaps_ = isLayoutAnimated();
  }

  if (lastState_.externalPresent) {
    if (hwnd_ != nullptr && visible_) {
      ShowWindow(hwnd_, SW_HIDE);
      visible_ = false;
    }
    const size_t w = static_cast<size_t>(std::max(0, layout_.widthPx));
    const size_t h = static_cast<size_t>(std::max(0, layout_.heightPx));
    const size_t rowBytes = w * 4u;
    const size_t totalBytes = rowBytes * h;
    if (dibBits_ == nullptr || w == 0 || h == 0 || totalBytes > kMaxExternalFramePixelBytes) {
      return false;
    }
    ++renderedFrameRevision_;
    renderedFrameSessionId_ = lastState_.sessionId;
    renderedFrame_.visible = 1;
    renderedFrame_.unchanged = 0;
    renderedFrame_.windowAlpha = layout_.windowAlpha;
    renderedFrame_.reserved = 0;
    renderedFrame_.revision = renderedFrameRevision_;
    renderedFrame_.left = layout_.windowRect.left;
    renderedFrame_.top = layout_.windowRect.top;
    renderedFrame_.width = layout_.widthPx;
    renderedFrame_.height = layout_.heightPx;
    renderedFrame_.bgraPixels.resize(totalBytes);
    const auto* src = static_cast<const uint8_t*>(dibBits_);
    const size_t srcStride = static_cast<size_t>(dibWidth_) * 4u;
    uint8_t* dst = renderedFrame_.bgraPixels.data();
    for (size_t y = 0; y < h; ++y) {
      std::memcpy(dst + y * rowBytes, src + y * srcStride, rowBytes);
    }
    externalVisible_ = true;
    warmedUp_ = true;
    if (hasAnimatedBitmaps_) {
      scheduleAnimTimer();
    }
    if (notifyExternal && externalFrameReadyCb_ && lastState_.sessionId != 0) {
      externalFrameReadyCb_(lastState_.sessionId);
    }
    return true;
  }

  if (externalVisible_) {
    const uint64_t prevExternalSession = renderedFrameSessionId_;
    externalVisible_ = false;
    ++renderedFrameRevision_;
    renderedFrame_ = {};
    renderedFrame_.revision = renderedFrameRevision_;
    renderedFrame_.visible = 0;
    if (externalFrameReadyCb_ && prevExternalSession != 0) {
      externalFrameReadyCb_(prevExternalSession);
    }
  }

  POINT ptDst{layout_.windowRect.left, layout_.windowRect.top};
  SIZE sz{layout_.widthPx, layout_.heightPx};
  POINT ptSrc{0, 0};
  BLENDFUNCTION blend{};
  blend.BlendOp = AC_SRC_OVER;
  blend.SourceConstantAlpha = layout_.windowAlpha;
  blend.AlphaFormat = AC_SRC_ALPHA;

  const RECT targetRc{ptDst.x, ptDst.y, ptDst.x + std::max<LONG>(1, sz.cx),
                      ptDst.y + std::max<LONG>(1, sz.cy)};
  HMONITOR targetMon = MonitorFromRect(&targetRc, MONITOR_DEFAULTTONEAREST);
  HMONITOR curMon = MonitorFromWindow(hwnd_, MONITOR_DEFAULTTONEAREST);
  if (!visible_ && targetMon != nullptr && curMon != targetMon) {
    // Move the hidden layered window to the destination monitor before UpdateLayeredWindow
    // so Windows updates its per-monitor DPI association on the very first show.
    SetWindowPos(hwnd_, HWND_TOPMOST, ptDst.x, ptDst.y, sz.cx, sz.cy,
                 SWP_NOACTIVATE | SWP_NOOWNERZORDER);
  }

  if (!UpdateLayeredWindow(hwnd_, nullptr, &ptDst, &sz, memDc_, &ptSrc, 0, &blend,
                           ULW_ALPHA)) {
    return false;
  }
  if (!visible_) {
    SetWindowPos(hwnd_, HWND_TOPMOST, ptDst.x, ptDst.y, sz.cx, sz.cy,
                 SWP_NOACTIVATE | SWP_NOOWNERZORDER | SWP_SHOWWINDOW);
    visible_ = true;
  } else if (needsTopmostRaise(hwnd_)) {
    SetWindowPos(hwnd_, HWND_TOPMOST, 0, 0, 0, 0,
                 SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE | SWP_NOOWNERZORDER);
  }
  layeredSurfaceWarmed_ = true;
  warmedUp_ = true;
  if (hasAnimatedBitmaps_) {
    scheduleAnimTimer();
  }
  return true;
}

bool D2dPopupWindow::snapshotFrame(uint64_t sessionId,
                                   uint64_t lastRevision,
                                   ipc::PopupFrameResponse& out) {
  out = {};
  if (!externalVisible_ || renderedFrame_.visible == 0 || renderedFrameSessionId_ != sessionId) {
    out.visible = 0;
    out.unchanged = 0;
    out.revision = renderedFrameRevision_;
    return true;
  }
  if (lastRevision != 0 && lastRevision == renderedFrame_.revision) {
    out.visible = 1;
    out.unchanged = 1;
    out.windowAlpha = renderedFrame_.windowAlpha;
    out.revision = renderedFrame_.revision;
    out.left = renderedFrame_.left;
    out.top = renderedFrame_.top;
    out.width = renderedFrame_.width;
    out.height = renderedFrame_.height;
    return true;
  }
  out = renderedFrame_;
  return true;
}

bool D2dPopupWindow::handleExternalMouse(uint64_t sessionId, const ipc::PopupMouseRequest& req) {
  if (!externalVisible_ || !lastState_.visible || lastState_.sessionId != sessionId) {
    return false;
  }
  const float x = static_cast<float>(req.x);
  const float y = static_cast<float>(req.y);
  switch (req.kind) {
    case ipc::kPopupMouseMove: {
      const PopupHitTarget hit = hitTestPopup(layout_, x, y);
      if (hit != hoveredTarget_) {
        hoveredTarget_ = hit;
        relayoutAndPaint(/*notifyExternal=*/false);
        return true;
      }
      return false;
    }
    case ipc::kPopupMouseLeave:
      if (hoveredTarget_.kind != PopupHitKind::None) {
        hoveredTarget_ = {};
        relayoutAndPaint(/*notifyExternal=*/false);
        return true;
      }
      return false;
    case ipc::kPopupMouseLButtonDown: {
      const PopupHitTarget hit = hitTestPopup(layout_, x, y);
      pressedTarget_ = hit;
      if (pressedTarget_.kind != PopupHitKind::None) {
        relayoutAndPaint(/*notifyExternal=*/false);
        return true;
      }
      return false;
    }
    case ipc::kPopupMouseLButtonUp: {
      const PopupHitTarget releasedOn = hitTestPopup(layout_, x, y);
      const PopupHitTarget wasPressed = pressedTarget_;
      pressedTarget_ = {};
      if (wasPressed.kind != PopupHitKind::None) {
        const uint64_t beforeRev = stateRevision_;
        if (releasedOn == wasPressed) {
          switch (wasPressed.kind) {
            case PopupHitKind::Slot:
              actions_.selectCandidateFromPopup(lastState_.sessionId, wasPressed.slotIndex);
              break;
            case PopupHitKind::Prev:
              if (lastState_.hasPrevPage) {
                actions_.prevPageFromPopup(lastState_.sessionId);
              }
              break;
            case PopupHitKind::Next:
              if (lastState_.hasNextPage) {
                actions_.nextPageFromPopup(lastState_.sessionId);
              }
              break;
            case PopupHitKind::Language:
              actions_.toggleAsciiModeFromPopup(lastState_.sessionId);
              break;
            case PopupHitKind::None:
              break;
          }
        }
        if (externalVisible_ && stateRevision_ == beforeRev) {
          relayoutAndPaint(/*notifyExternal=*/false);
        }
        return true;
      }
      return false;
    }
    case ipc::kPopupMouseWheel:
      if (req.wheelDelta > 0 && lastState_.hasPrevPage) {
        actions_.prevPageFromPopup(lastState_.sessionId);
        return true;
      }
      if (req.wheelDelta < 0 && lastState_.hasNextPage) {
        actions_.nextPageFromPopup(lastState_.sessionId);
        return true;
      }
      return false;
    default:
      return false;
  }
}

void D2dPopupWindow::drawCoverPanel(ID2D1Bitmap* bmp, const ImagePanelDraw& panel) const {
  if (panel.rect.empty() || dcTarget_ == nullptr || brush_ == nullptr) {
    return;
  }
  const float radius = std::max(0.0f, panel.clipRadiusPx);
  const D2D1_ROUNDED_RECT rounded = D2D1::RoundedRect(toD2dRect(panel.rect), radius, radius);

  Microsoft::WRL::ComPtr<ID2D1RoundedRectangleGeometry> clipGeo;
  bool pushedLayer = false;
  if (d2dFactory_ != nullptr && radius > 0.0f && clipLayer_ != nullptr &&
      SUCCEEDED(d2dFactory_->CreateRoundedRectangleGeometry(rounded, clipGeo.GetAddressOf())) &&
      clipGeo != nullptr) {
    D2D1_LAYER_PARAMETERS lp = D2D1::LayerParameters(
        toD2dRect(panel.rect), clipGeo.Get(), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE,
        D2D1::IdentityMatrix(), 1.0f, nullptr, D2D1_LAYER_OPTIONS_NONE);
    dcTarget_->PushLayer(lp, clipLayer_.Get());
    pushedLayer = true;
  } else {
    dcTarget_->PushAxisAlignedClip(toD2dRect(panel.rect), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
  }

  if (((panel.fillBackdropArgb >> 24) & 0xFFu) > 0u) {
    brush_->SetColor(argbToD2d(panel.fillBackdropArgb));
    dcTarget_->FillRectangle(toD2dRect(panel.rect), brush_.Get());
  }

  if (bmp != nullptr) {
    const D2D1_SIZE_F bmpSz = bmp->GetSize();
    const RectF dst = computeCoverImageDrawRect(panel.rect, bmpSz.width, bmpSz.height,
                                                panel.imageScale, panel.imageOffsetX,
                                                panel.imageOffsetY);
    const float op = std::clamp(panel.imageOpacity, 0.05f, 1.0f);
    dcTarget_->DrawBitmap(bmp, toD2dRect(dst), op, D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
  }

  if (pushedLayer) {
    dcTarget_->PopLayer();
  } else {
    dcTarget_->PopAxisAlignedClip();
  }

  if (((panel.borderArgb >> 24) & 0xFFu) > 0u && panel.borderWidthPx > 0.0f) {
    const float half = panel.borderWidthPx * 0.5f;
    const float borderRadius = std::max(0.0f, radius - half);
    const D2D1_ROUNDED_RECT borderRc = D2D1::RoundedRect(
        D2D1::RectF(panel.rect.left + half, panel.rect.top + half, panel.rect.right - half,
                    panel.rect.bottom - half),
        borderRadius, borderRadius);
    brush_->SetColor(argbToD2d(panel.borderArgb));
    dcTarget_->DrawRoundedRectangle(borderRc, brush_.Get(), panel.borderWidthPx);
  }
}

void D2dPopupWindow::drawRegion(ID2D1Bitmap* bmp,
                                float sx,
                                float sy,
                                float sw,
                                float sh,
                                float dx,
                                float dy,
                                float dw,
                                float dh,
                                SliceMode hMode,
                                SliceMode vMode,
                                float scale,
                                float opacity) const {
  if (bmp == nullptr || sw <= 0.0f || sh <= 0.0f || dw <= 0.0f || dh <= 0.0f) {
    return;
  }
  const D2D1_BITMAP_INTERPOLATION_MODE interp = D2D1_BITMAP_INTERPOLATION_MODE_LINEAR;
  const float op = std::clamp(opacity, 0.05f, 1.0f);

  // 1px slices are uniform strips; stretching is visually identical and avoids O(W*H) draw storms.
  SliceMode effH = (hMode == SliceMode::Tile && sw <= 1.5f) ? SliceMode::Stretch : hMode;
  SliceMode effV = (vMode == SliceMode::Tile && sh <= 1.5f) ? SliceMode::Stretch : vMode;

  const float tileW = (effH == SliceMode::Tile) ? std::max(1.0f, std::round(sw * scale)) : dw;
  const float tileH = (effV == SliceMode::Tile) ? std::max(1.0f, std::round(sh * scale)) : dh;
  const int tilesX = (effH == SliceMode::Tile) ? std::max(1, static_cast<int>(std::ceil(dw / tileW))) : 1;
  const int tilesY = (effV == SliceMode::Tile) ? std::max(1, static_cast<int>(std::ceil(dh / tileH))) : 1;

  if ((effH == SliceMode::Stretch && effV == SliceMode::Stretch) ||
      (tilesX * tilesY > kMaxTileDraws)) {
    const D2D1_RECT_F srcRc = D2D1::RectF(sx, sy, sx + sw, sy + sh);
    const D2D1_RECT_F dstRc = D2D1::RectF(dx, dy, dx + dw, dy + dh);
    dcTarget_->DrawBitmap(bmp, dstRc, op, interp, srcRc);
    return;
  }

  const float dxEnd = dx + dw;
  const float dyEnd = dy + dh;

  float curY = dy;
  while (curY < dyEnd - 0.5f) {
    const float nextY = (effV == SliceMode::Tile) ? std::min(dyEnd, curY + tileH) : dyEnd;
    const float stepH = nextY - curY;
    const float srcStepH =
        (effV == SliceMode::Tile) ? std::min(sh, sh * (stepH / tileH)) : sh;
    float curX = dx;
    while (curX < dxEnd - 0.5f) {
      const float nextX = (effH == SliceMode::Tile) ? std::min(dxEnd, curX + tileW) : dxEnd;
      const float stepW = nextX - curX;
      const float srcStepW =
          (effH == SliceMode::Tile) ? std::min(sw, sw * (stepW / tileW)) : sw;
      const D2D1_RECT_F srcRc = D2D1::RectF(sx, sy, sx + srcStepW, sy + srcStepH);
      const D2D1_RECT_F dstRc = D2D1::RectF(curX, curY, nextX, nextY);
      dcTarget_->DrawBitmap(bmp, dstRc, op, interp, srcRc);
      curX = nextX;
    }
    curY = nextY;
  }
}

void D2dPopupWindow::drawNineSlice(ID2D1Bitmap* bmp,
                                   const RectF& dstRect,
                                   const SliceAxis& hSlice,
                                   const SliceAxis& vSlice,
                                   float scale,
                                   float opacity) const {
  if (bmp == nullptr || dstRect.empty()) {
    return;
  }
  const D2D1_SIZE_F bmpSz = bmp->GetSize();
  const float sw = bmpSz.width;
  const float sh = bmpSz.height;
  if (sw <= 0.0f || sh <= 0.0f) return;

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

  // Snap all 9-slice region boundaries to exact integer device pixels and disable
  // per-primitive edge AA while blitting so adjacent slices/tiles never show 0.5px seams
  // at fractional DPI scales (e.g. 125% / 150%).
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

  const D2D1_ANTIALIAS_MODE prevAa = dcTarget_->GetAntialiasMode();
  dcTarget_->SetAntialiasMode(D2D1_ANTIALIAS_MODE_ALIASED);

  // 4 corners (never tiled)
  drawRegion(bmp, 0, 0, sl, st, x0, y0, dl, dt, SliceMode::Stretch, SliceMode::Stretch, scale, opacity);
  drawRegion(bmp, sw - sr, 0, sr, st, x3 - dr, y0, dr, dt, SliceMode::Stretch, SliceMode::Stretch, scale, opacity);
  drawRegion(bmp, 0, sh - sb, sl, sb, x0, y3 - db, dl, db, SliceMode::Stretch, SliceMode::Stretch, scale, opacity);
  drawRegion(bmp, sw - sr, sh - sb, sr, sb, x3 - dr, y3 - db, dr, db, SliceMode::Stretch, SliceMode::Stretch, scale, opacity);

  // Top & bottom edges
  drawRegion(bmp, sl, 0, smw, st, x0 + dl, y0, dmw, dt, hSlice.mode, SliceMode::Stretch, scale, opacity);
  drawRegion(bmp, sl, sh - sb, smw, sb, x0 + dl, y3 - db, dmw, db, hSlice.mode, SliceMode::Stretch, scale, opacity);

  // Left & right edges
  drawRegion(bmp, 0, st, sl, smh, x0, y0 + dt, dl, dmh, SliceMode::Stretch, vSlice.mode, scale, opacity);
  drawRegion(bmp, sw - sr, st, sr, smh, x3 - dr, y0 + dt, dr, dmh, SliceMode::Stretch, vSlice.mode, scale, opacity);

  // Center
  drawRegion(bmp, sl, st, smw, smh, x0 + dl, y0 + dt, dmw, dmh, hSlice.mode, vSlice.mode, scale, opacity);

  dcTarget_->SetAntialiasMode(prevAa);
}

bool D2dPopupWindow::drawScene() {
  if (dcTarget_ == nullptr || brush_ == nullptr || memDc_ == nullptr) {
    return false;
  }
  const RECT bindRc{0, 0, layout_.widthPx, layout_.heightPx};
  if (FAILED(dcTarget_->BindDC(memDc_, &bindRc))) {
    return false;
  }

  dcTarget_->BeginDraw();
  dcTarget_->Clear(D2D1::ColorF(0.0f, 0.0f, 0.0f, 0.0f));

  if (layout_.imageSkinned && !layout_.imagePanels.empty()) {
    // Draw skin panel(s): Cover (rounded clip + offset/zoom) or 9-slice
    for (const auto& panel : layout_.imagePanels) {
      ID2D1Bitmap* bmp = getBitmap(panel.image);
      if (panel.fitMode == ImageFitMode::Cover) {
        drawCoverPanel(bmp, panel);
      } else if (bmp != nullptr) {
        const float sliceScale = (panel.artScale > 0.0f) ? panel.artScale : layout_.contentScale;
        drawNineSlice(bmp, panel.rect, panel.hSlice, panel.vSlice, sliceScale, panel.imageOpacity);
      }
    }
  } else {
    // Opaque/styled card backdrop inside tight rounded-rect bounds.
    const D2D1_ROUNDED_RECT cardRc = D2D1::RoundedRect(
        D2D1::RectF(0.0f, 0.0f, static_cast<float>(layout_.widthPx),
                    static_cast<float>(layout_.heightPx)),
        layout_.boardRadiusPx, layout_.boardRadiusPx);
    const uint32_t effectiveBg =
        (((layout_.backdropArgb >> 24) & 0xFFu) > 0u) ? layout_.backdropArgb
                                                      : skin_.effectiveBackdrop;
    brush_->SetColor(argbToD2d(effectiveBg));
    dcTarget_->FillRoundedRectangle(cardRc, brush_.Get());

    if (((layout_.borderArgb >> 24) & 0xFFu) > 0u && layout_.borderWidthPx > 0.0f) {
      const float half = layout_.borderWidthPx * 0.5f;
      const float borderRadius = std::max(0.0f, layout_.boardRadiusPx - half);
      const D2D1_ROUNDED_RECT borderRc = D2D1::RoundedRect(
          D2D1::RectF(half, half, static_cast<float>(layout_.widthPx) - half,
                      static_cast<float>(layout_.heightPx) - half),
          borderRadius, borderRadius);
      brush_->SetColor(argbToD2d(layout_.borderArgb));
      dcTarget_->DrawRoundedRectangle(borderRc, brush_.Get(), layout_.borderWidthPx);
    }
  }

  // Below-text overlays
  for (const auto& ov : layout_.overlays) {
    if (!ov.aboveText) {
      if (ID2D1Bitmap* bmp = getBitmap(ov.image)) {
        dcTarget_->DrawBitmap(bmp, toD2dRect(ov.rect), 1.0f,
                              D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
      }
    }
  }

  // Optional separator (image or solid line)
  if (layout_.separator.enabled && !layout_.separator.rect.empty()) {
    if (ID2D1Bitmap* sepBmp = getBitmap(layout_.separator.image)) {
      dcTarget_->DrawBitmap(sepBmp, toD2dRect(layout_.separator.rect), 1.0f,
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
    } else if (((layout_.separator.colorArgb >> 24) & 0xFFu) > 0u) {
      brush_->SetColor(argbToD2d(layout_.separator.colorArgb));
      dcTarget_->FillRectangle(toD2dRect(layout_.separator.rect), brush_.Get());
    }
  }

  // Row 1: preedit
  if (!layout_.fittedPreedit.empty()) {
    drawUtf8Text(layout_.fittedPreedit, preeditFmt_.Get(), layout_.preeditRect,
                 layout_.preeditArgb);
  }

  // Row 2 / Vertical list: candidates clipped cleanly
  dcTarget_->PushAxisAlignedClip(toD2dRect(layout_.candidatesClipRect),
                                 D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
  for (const auto& slot : layout_.slots) {
    if (ID2D1Bitmap* hiBmp = getBitmap(slot.highlightImage)) {
      SliceAxis hs{SliceMode::Stretch, slot.highlightSlice.left, slot.highlightSlice.right};
      SliceAxis vs{SliceMode::Stretch, slot.highlightSlice.top, slot.highlightSlice.bottom};
      drawNineSlice(hiBmp, slot.pillRect, hs, vs, layout_.contentScale);
    } else if (((slot.pillFillArgb >> 24) & 0xFFu) > 0u) {
      const D2D1_ROUNDED_RECT pillRc =
          D2D1::RoundedRect(toD2dRect(slot.pillRect), slot.pillRadiusPx, slot.pillRadiusPx);
      brush_->SetColor(argbToD2d(slot.pillFillArgb));
      dcTarget_->FillRoundedRectangle(pillRc, brush_.Get());
    }
    if (!slot.numberLabel.empty()) {
      drawUtf8Text(slot.numberLabel, numberFmt_.Get(), slot.numberRect, slot.numArgb);
    }
    RectF textDrawRc = slot.textRect;
    textDrawRc.right += 4.0f;
    drawUtf8Text(slot.text,
                 slot.isBold ? candBoldFmt_.Get() : candNormalFmt_.Get(),
                 textDrawRc, slot.textArgb);
    if (slot.guessed && !slot.guessIconRect.empty()) {
      drawBrainIcon(slot.guessIconRect, slot.guessIconArgb);
    }
    if (!slot.comment.empty() && !slot.commentRect.empty()) {
      RectF commentDrawRc = slot.commentRect;
      commentDrawRc.right += 4.0f;
      drawUtf8Text(slot.comment, commentFmt_.Get(), commentDrawRc, slot.commentArgb);
    }
  }
  dcTarget_->PopAxisAlignedClip();

  // Controls: prev/next arrows & optional language badge
  auto drawControlPill = [&](const RectF& rc, uint32_t pillArgb) {
    if (!rc.empty() && ((pillArgb >> 24) & 0xFFu) > 0u) {
      brush_->SetColor(argbToD2d(pillArgb));
      dcTarget_->FillRoundedRectangle(
          D2D1::RoundedRect(toD2dRect(rc), layout_.controlRadiusPx, layout_.controlRadiusPx),
          brush_.Get());
    }
  };

  if (layout_.showPageArrows) {
    if (ID2D1Bitmap* pb = getBitmap(layout_.prevImage)) {
      dcTarget_->DrawBitmap(pb, toD2dRect(layout_.prevRect),
                            layout_.hasPrevPage ? 1.0f : 0.35f,
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
    } else if (!layout_.prevRect.empty()) {
      drawControlPill(layout_.prevRect, layout_.prevPillArgb);
      constexpr wchar_t kLeftArrow = L'\x2039';
      drawWideText(&kLeftArrow, 1, controlFmt_.Get(), layout_.prevRect, layout_.prevArgb);
    }

    if (ID2D1Bitmap* nb = getBitmap(layout_.nextImage)) {
      dcTarget_->DrawBitmap(nb, toD2dRect(layout_.nextRect),
                            layout_.hasNextPage ? 1.0f : 0.35f,
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
    } else if (!layout_.nextRect.empty()) {
      drawControlPill(layout_.nextRect, layout_.nextPillArgb);
      constexpr wchar_t kRightArrow = L'\x203A';
      drawWideText(&kRightArrow, 1, controlFmt_.Get(), layout_.nextRect, layout_.nextArgb);
    }
  }

  if (layout_.showLangControl && !layout_.langRect.empty()) {
    drawControlPill(layout_.langRect, layout_.langPillArgb);
    drawUtf8Text(layout_.langLabel, controlFmt_.Get(), layout_.langRect, layout_.langArgb);
  }

  // Above-text overlays (stickers / custom decorations)
  for (const auto& ov : layout_.overlays) {
    if (ov.aboveText) {
      if (ID2D1Bitmap* bmp = getBitmap(ov.image)) {
        dcTarget_->DrawBitmap(bmp, toD2dRect(ov.rect), 1.0f,
                              D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
      }
    }
  }

  const HRESULT hr = dcTarget_->EndDraw();
  return SUCCEEDED(hr);
}

IDWriteTextFormat* D2dPopupWindow::formatForRole(PopupFontRole role) const {
  switch (role) {
    case PopupFontRole::Preedit:
      return preeditFmt_.Get();
    case PopupFontRole::CandidateNormal:
      return candNormalFmt_.Get();
    case PopupFontRole::CandidateBold:
      return candBoldFmt_.Get();
    case PopupFontRole::Number:
      return numberFmt_.Get();
    case PopupFontRole::Comment:
      return commentFmt_.Get();
    case PopupFontRole::Control:
      return controlFmt_.Get();
  }
  return candNormalFmt_.Get();
}

float D2dPopupWindow::measureWidth(std::string_view utf8, PopupFontRole role) const {
  if (utf8.empty() || dwriteFactory_ == nullptr) {
    return 0.0f;
  }
  const size_t roleIdx = static_cast<size_t>(role);
  if (roleIdx < widthCache_.size()) {
    auto& cache = widthCache_[roleIdx];
    const auto it = cache.find(utf8);
    if (it != cache.end()) {
      return it->second;
    }
  }
  IDWriteTextFormat* fmt = formatForRole(role);
  if (fmt == nullptr) {
    return 0.0f;
  }
  const std::wstring wide = utf8ToWide(utf8);
  if (wide.empty()) {
    return 0.0f;
  }
  Microsoft::WRL::ComPtr<IDWriteTextLayout> textLayout;
  if (FAILED(dwriteFactory_->CreateTextLayout(
          wide.c_str(), static_cast<UINT32>(wide.size()), fmt, 10000.0f, 128.0f,
          textLayout.GetAddressOf())) ||
      textLayout == nullptr) {
    return 0.0f;
  }
  DWRITE_TEXT_METRICS tm{};
  if (FAILED(textLayout->GetMetrics(&tm))) {
    return 0.0f;
  }
  const float width = tm.widthIncludingTrailingWhitespace;
  if (roleIdx < widthCache_.size()) {
    auto& cache = widthCache_[roleIdx];
    if (cache.size() >= kWidthCacheMaxPerRole) {
      // Evict longer transient strings first while keeping short hot glyphs (digits/single Han).
      for (auto it = cache.begin(); it != cache.end();) {
        if (it->first.size() > 6) {
          it = cache.erase(it);
        } else {
          ++it;
        }
      }
      if (cache.size() >= kWidthCacheMaxPerRole) {
        cache.clear();
      }
    }
    cache.emplace(std::string(utf8), width);
  }
  return width;
}

float D2dPopupWindow::measureLineHeight(PopupFontRole role) const {
  if (dwriteFactory_ == nullptr) {
    return 0.0f;
  }
  const size_t roleIdx = static_cast<size_t>(role);
  if (roleIdx < lineHeightCache_.size() && lineHeightCache_[roleIdx] > 0.0f) {
    return lineHeightCache_[roleIdx];
  }
  IDWriteTextFormat* fmt = formatForRole(role);
  if (fmt == nullptr) {
    return 0.0f;
  }
  constexpr const wchar_t* kSample = L"\u56fdAg";
  Microsoft::WRL::ComPtr<IDWriteTextLayout> textLayout;
  if (FAILED(dwriteFactory_->CreateTextLayout(kSample, 3, fmt, 1000.0f, 512.0f,
                                              textLayout.GetAddressOf())) ||
      textLayout == nullptr) {
    return 0.0f;
  }
  DWRITE_TEXT_METRICS tm{};
  if (FAILED(textLayout->GetMetrics(&tm))) {
    return 0.0f;
  }
  const float h = std::max(0.0f, tm.height);
  if (roleIdx < lineHeightCache_.size()) {
    lineHeightCache_[roleIdx] = h;
  }
  return h;
}

void D2dPopupWindow::drawUtf8Text(std::string_view utf8,
                                  IDWriteTextFormat* fmt,
                                  const RectF& rect,
                                  uint32_t argb) const {
  if (utf8.empty() || fmt == nullptr) {
    return;
  }
  const std::wstring wide = utf8ToWide(utf8);
  if (wide.empty()) {
    return;
  }
  drawWideText(wide.c_str(), wide.size(), fmt, rect, argb);
}

void D2dPopupWindow::drawWideText(const wchar_t* text,
                                  size_t len,
                                  IDWriteTextFormat* fmt,
                                  const RectF& rect,
                                  uint32_t argb) const {
  if (text == nullptr || len == 0 || fmt == nullptr || dcTarget_ == nullptr ||
      brush_ == nullptr || rect.empty()) {
    return;
  }
  const D2D1_DRAW_TEXT_OPTIONS drawOpts =
      D2D1_DRAW_TEXT_OPTIONS_CLIP | D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT;
  if (((layout_.textShadowArgb >> 24) & 0xFFu) > 0u) {
    const float off = std::max(1.0f, layout_.scale);
    const D2D1_RECT_F shadowRc =
        D2D1::RectF(rect.left + off, rect.top + off, rect.right + off, rect.bottom + off);
    brush_->SetColor(argbToD2d(layout_.textShadowArgb));
    dcTarget_->DrawText(text, static_cast<UINT32>(len), fmt, shadowRc, brush_.Get(), drawOpts);
  }
  brush_->SetColor(argbToD2d(argb));
  dcTarget_->DrawText(text, static_cast<UINT32>(len), fmt, toD2dRect(rect), brush_.Get(), drawOpts);
}

void D2dPopupWindow::drawBrainIcon(const RectF& rect, uint32_t argb) const {
  if (dcTarget_ == nullptr || brush_ == nullptr || brainGeometry_ == nullptr ||
      rect.empty() || ((argb >> 24) & 0xFFu) == 0u) {
    return;
  }
  const float size = std::min(rect.width(), rect.height());
  if (size <= 0.5f) {
    return;
  }
  const float scale = size / 24.0f;
  const float ox = rect.left + (rect.width() - size) * 0.5f;
  const float oy = rect.top + (rect.height() - size) * 0.5f;
  D2D1_MATRIX_3X2_F prev{};
  dcTarget_->GetTransform(&prev);
  dcTarget_->SetTransform(D2D1::Matrix3x2F::Scale(scale, scale) *
                          D2D1::Matrix3x2F::Translation(ox, oy) * prev);
  brush_->SetColor(argbToD2d(argb));
  dcTarget_->DrawGeometry(brainGeometry_.Get(), brush_.Get(), 1.8f, roundStrokeStyle_.Get());
  dcTarget_->SetTransform(prev);
}

}  // namespace zg::server
