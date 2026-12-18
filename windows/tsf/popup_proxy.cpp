// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "popup_proxy.h"
#include "tsf_guids.h"

#include <windowsx.h>

#include <algorithm>
#include <cstring>

namespace zg::tsf {
namespace {

constexpr wchar_t kProxyWndClass[] = L"ZheGuangTsfPopupProxy";
constexpr size_t kMaxIdleDibBytes = 1024u * 1024u;

using GetWindowBandFn = BOOL(WINAPI*)(HWND, DWORD*);
using CreateWindowInBandFn = HWND(WINAPI*)(DWORD dwExStyle,
                                           LPCWSTR lpClassName,
                                           LPCWSTR lpWindowName,
                                           DWORD dwStyle,
                                           int x,
                                           int y,
                                           int nWidth,
                                           int nHeight,
                                           HWND hWndParent,
                                           HMENU hMenu,
                                           HINSTANCE hInstance,
                                           LPVOID lpParam,
                                           DWORD dwBand);

GetWindowBandFn resolveGetWindowBand() {
  static GetWindowBandFn fn = []() -> GetWindowBandFn {
    HMODULE u32 = GetModuleHandleW(L"user32.dll");
    return u32 ? reinterpret_cast<GetWindowBandFn>(GetProcAddress(u32, "GetWindowBand")) : nullptr;
  }();
  return fn;
}

CreateWindowInBandFn resolveCreateWindowInBand() {
  static CreateWindowInBandFn fn = []() -> CreateWindowInBandFn {
    HMODULE u32 = GetModuleHandleW(L"user32.dll");
    return u32 ? reinterpret_cast<CreateWindowInBandFn>(GetProcAddress(u32, "CreateWindowInBand"))
               : nullptr;
  }();
  return fn;
}

bool needsTopmostRaise(HWND hwnd, DWORD selfBand) {
  if (hwnd == nullptr) {
    return false;
  }
  if ((GetWindowLongPtrW(hwnd, GWL_EXSTYLE) & WS_EX_TOPMOST) == 0) {
    return true;
  }
  for (HWND prev = GetWindow(hwnd, GW_HWNDPREV); prev != nullptr;
       prev = GetWindow(prev, GW_HWNDPREV)) {
    if (!IsWindowVisible(prev)) {
      continue;
    }
    if (selfBand > 0u && queryWindowBand(prev) > selfBand) {
      continue;
    }
    return true;
  }
  return false;
}

}  // namespace

DWORD queryWindowBand(HWND hwnd) {
  if (hwnd == nullptr || !IsWindow(hwnd)) {
    return kZbidDesktop;
  }
  const auto fn = resolveGetWindowBand();
  if (!fn) {
    return kZbidDesktop;
  }
  DWORD band = kZbidDesktop;
  if (!fn(hwnd, &band) || band == 0u) {
    return kZbidDesktop;
  }
  return band;
}

PopupProxyWindow::~PopupProxyWindow() { destroy(); }

LRESULT CALLBACK PopupProxyWindow::WndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  auto* self = reinterpret_cast<PopupProxyWindow*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
  if (msg == WM_NCCREATE) {
    const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
    self = static_cast<PopupProxyWindow*>(cs->lpCreateParams);
    SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
    return TRUE;
  }
  if (self != nullptr) {
    return self->handleMessage(hwnd, msg, wp, lp);
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

LRESULT PopupProxyWindow::handleMessage(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  switch (msg) {
    case WM_MOUSEACTIVATE:
      return MA_NOACTIVATE;

    case WM_NCHITTEST:
      return HTCLIENT;

    case WM_MOUSEMOVE: {
      if (!visible_) return 0;
      if (!trackingMouse_) {
        TRACKMOUSEEVENT tme{};
        tme.cbSize = sizeof(tme);
        tme.dwFlags = TME_LEAVE;
        tme.hwndTrack = hwnd;
        if (TrackMouseEvent(&tme)) {
          trackingMouse_ = true;
        }
      }
      if (mouseCb_) {
        zg::ipc::PopupMouseRequest req{};
        req.kind = zg::ipc::kPopupMouseMove;
        req.x = GET_X_LPARAM(lp);
        req.y = GET_Y_LPARAM(lp);
        mouseCb_(req);
      }
      return 0;
    }

    case WM_MOUSELEAVE:
      trackingMouse_ = false;
      if (visible_ && mouseCb_) {
        zg::ipc::PopupMouseRequest req{};
        req.kind = zg::ipc::kPopupMouseLeave;
        mouseCb_(req);
      }
      return 0;

    case WM_LBUTTONDOWN: {
      if (!visible_) return 0;
      SetCapture(hwnd);
      if (mouseCb_) {
        zg::ipc::PopupMouseRequest req{};
        req.kind = zg::ipc::kPopupMouseLButtonDown;
        req.x = GET_X_LPARAM(lp);
        req.y = GET_Y_LPARAM(lp);
        mouseCb_(req);
      }
      return 0;
    }

    case WM_LBUTTONUP: {
      if (GetCapture() == hwnd) {
        ReleaseCapture();
      }
      if (visible_ && mouseCb_) {
        zg::ipc::PopupMouseRequest req{};
        req.kind = zg::ipc::kPopupMouseLButtonUp;
        req.x = GET_X_LPARAM(lp);
        req.y = GET_Y_LPARAM(lp);
        mouseCb_(req);
      }
      return 0;
    }

    case WM_MOUSEWHEEL: {
      if (!visible_) return 0;
      if (mouseCb_) {
        POINT pt{GET_X_LPARAM(lp), GET_Y_LPARAM(lp)};
        ScreenToClient(hwnd, &pt);
        zg::ipc::PopupMouseRequest req{};
        req.kind = zg::ipc::kPopupMouseWheel;
        req.wheelDelta = static_cast<int16_t>(GET_WHEEL_DELTA_WPARAM(wp));
        req.x = pt.x;
        req.y = pt.y;
        mouseCb_(req);
      }
      return 0;
    }

    default:
      break;
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

bool PopupProxyWindow::ensureWindow(HWND ownerHwnd, DWORD targetBand) {
  if (hwnd_ != nullptr && IsWindow(hwnd_)) {
    if (currentBand_ == targetBand && currentOwner_ == ownerHwnd) {
      return true;
    }
    DestroyWindow(hwnd_);
    hwnd_ = nullptr;
    visible_ = false;
    trackingMouse_ = false;
    currentOwner_ = nullptr;
    currentBand_ = 0;
    actualBand_ = 0;
  }

  WNDCLASSEXW existing{};
  if (!GetClassInfoExW(g_hInst, kProxyWndClass, &existing)) {
    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = &PopupProxyWindow::WndProc;
    wc.hInstance = g_hInst;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.lpszClassName = kProxyWndClass;
    if (!RegisterClassExW(&wc) && GetLastError() != ERROR_CLASS_ALREADY_EXISTS) {
      return false;
    }
  }

  const DWORD exStyle = WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_TOPMOST | WS_EX_LAYERED;
  const auto createInBand = resolveCreateWindowInBand();

  // Attempt 1: CreateWindowInBand in host's ZBID owned by host window.
  if (createInBand && targetBand > kZbidDesktop && ownerHwnd != nullptr && IsWindow(ownerHwnd)) {
    hwnd_ = createInBand(exStyle, kProxyWndClass, L"", WS_POPUP, 0, 0, 1, 1,
                         ownerHwnd, nullptr, g_hInst, this, targetBand);
  }
  // Attempt 2: CreateWindowInBand in host's ZBID unowned.
  if (hwnd_ == nullptr && createInBand && targetBand > kZbidDesktop) {
    hwnd_ = createInBand(exStyle, kProxyWndClass, L"", WS_POPUP, 0, 0, 1, 1,
                         nullptr, nullptr, g_hInst, this, targetBand);
  }
  // Attempt 3: Standard CreateWindowExW owned by host window (inherits band in-proc).
  if (hwnd_ == nullptr && ownerHwnd != nullptr && IsWindow(ownerHwnd)) {
    hwnd_ = CreateWindowExW(exStyle, kProxyWndClass, L"", WS_POPUP, 0, 0, 1, 1,
                            ownerHwnd, nullptr, g_hInst, this);
  }
  // Attempt 4: Unowned fallback.
  if (hwnd_ == nullptr) {
    hwnd_ = CreateWindowExW(exStyle, kProxyWndClass, L"", WS_POPUP, 0, 0, 1, 1,
                            nullptr, nullptr, g_hInst, this);
  }
  if (hwnd_ == nullptr) {
    return false;
  }
  currentOwner_ = ownerHwnd;
  currentBand_ = targetBand;
  actualBand_ = queryWindowBand(hwnd_);
  return true;
}

bool PopupProxyWindow::ensureDibSize(int widthPx, int heightPx) {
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

  const int allocWidth = std::max({256, prevWidth, (widthPx + 127) & ~127});
  const int allocHeight = std::max({64, prevHeight, (heightPx + 63) & ~63});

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

void PopupProxyWindow::releaseDib() {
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

bool PopupProxyWindow::present(HWND ownerHwnd,
                               DWORD targetBand,
                               const zg::ipc::PopupFrameResponse& frame) {
  if (frame.visible == 0) {
    hide();
    return true;
  }
  if (!ensureWindow(ownerHwnd, targetBand)) {
    return false;
  }
  if (frame.unchanged != 0) {
    if (!visible_) {
      SetWindowPos(hwnd_, HWND_TOPMOST, 0, 0, 0, 0,
                   SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW);
      visible_ = true;
    } else if (needsTopmostRaise(hwnd_, actualBand_)) {
      SetWindowPos(hwnd_, HWND_TOPMOST, 0, 0, 0, 0,
                   SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE | SWP_NOOWNERZORDER);
    }
    return true;
  }
  if (frame.width <= 0 || frame.height <= 0) {
    hide();
    return true;
  }
  const size_t rowBytes = static_cast<size_t>(frame.width) * 4u;
  const size_t expectedBytes = rowBytes * static_cast<size_t>(frame.height);
  if (frame.bgraPixels.size() != expectedBytes) {
    return false;
  }
  if (!ensureDibSize(frame.width, frame.height)) {
    return false;
  }

  const uint8_t* src = frame.bgraPixels.data();
  auto* dst = static_cast<uint8_t*>(dibBits_);
  const size_t dstStride = static_cast<size_t>(dibWidth_) * 4u;
  for (int y = 0; y < frame.height; ++y) {
    std::memcpy(dst + static_cast<size_t>(y) * dstStride,
                src + static_cast<size_t>(y) * rowBytes, rowBytes);
  }

  POINT ptDst{frame.left, frame.top};
  SIZE sz{frame.width, frame.height};
  POINT ptSrc{0, 0};
  BLENDFUNCTION blend{};
  blend.BlendOp = AC_SRC_OVER;
  blend.SourceConstantAlpha = frame.windowAlpha;
  blend.AlphaFormat = AC_SRC_ALPHA;

  const RECT targetRc{ptDst.x, ptDst.y, ptDst.x + std::max<LONG>(1, sz.cx),
                      ptDst.y + std::max<LONG>(1, sz.cy)};
  HMONITOR targetMon = MonitorFromRect(&targetRc, MONITOR_DEFAULTTONEAREST);
  HMONITOR curMon = MonitorFromWindow(hwnd_, MONITOR_DEFAULTTONEAREST);
  if (!visible_ && targetMon != nullptr && curMon != targetMon) {
    SetWindowPos(hwnd_, HWND_TOPMOST, ptDst.x, ptDst.y, sz.cx, sz.cy,
                 SWP_NOACTIVATE | SWP_NOOWNERZORDER);
  }

  if (!UpdateLayeredWindow(hwnd_, nullptr, &ptDst, &sz, memDc_, &ptSrc, 0, &blend, ULW_ALPHA)) {
    return false;
  }
  if (!visible_) {
    SetWindowPos(hwnd_, HWND_TOPMOST, ptDst.x, ptDst.y, sz.cx, sz.cy,
                 SWP_NOACTIVATE | SWP_NOOWNERZORDER | SWP_SHOWWINDOW);
    visible_ = true;
  } else if (needsTopmostRaise(hwnd_, actualBand_)) {
    SetWindowPos(hwnd_, HWND_TOPMOST, 0, 0, 0, 0,
                 SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE | SWP_NOOWNERZORDER);
  }
  lastRevision_ = frame.revision;
  return true;
}

void PopupProxyWindow::hide() {
  trackingMouse_ = false;
  lastRevision_ = 0;
  if (hwnd_ != nullptr && IsWindow(hwnd_)) {
    if (GetCapture() == hwnd_) {
      ReleaseCapture();
    }
    if (visible_) {
      ShowWindow(hwnd_, SW_HIDE);
    }
  }
  visible_ = false;
  if (dibBmp_ != nullptr &&
      static_cast<size_t>(dibWidth_) * static_cast<size_t>(dibHeight_) * 4u > kMaxIdleDibBytes) {
    releaseDib();
  }
}

void PopupProxyWindow::destroy() {
  hide();
  if (hwnd_ != nullptr) {
    if (IsWindow(hwnd_)) {
      DestroyWindow(hwnd_);
    }
    hwnd_ = nullptr;
  }
  currentOwner_ = nullptr;
  currentBand_ = 0;
  actualBand_ = 0;
  releaseDib();
}

}  // namespace zg::tsf
