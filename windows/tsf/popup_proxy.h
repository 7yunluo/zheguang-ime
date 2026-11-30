// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Thin in-process layered popup proxy for high-ZBID host processes
// (e.g. Windows Start Menu / SearchApp / SearchHost in ZBID_IMMERSIVE_SEARCH,
// Task Manager in ZBID_SYSTEM_TOOLS). Receives pre-rendered BGRA frames from
// ZheGuangServer.exe so the candidate bar renders in the host's own Z-order band
// without requiring UIAccess signing.

#ifndef ZG_WINDOWS_TSF_POPUP_PROXY_H_
#define ZG_WINDOWS_TSF_POPUP_PROXY_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <cstdint>
#include <functional>

#include "ipc_protocol.h"

namespace zg::tsf {

inline constexpr DWORD kZbidDesktop = 1u;

DWORD queryWindowBand(HWND hwnd);

class PopupProxyWindow {
 public:
  using MouseCallback = std::function<void(const zg::ipc::PopupMouseRequest&)>;

  PopupProxyWindow() = default;
  ~PopupProxyWindow();

  PopupProxyWindow(const PopupProxyWindow&) = delete;
  PopupProxyWindow& operator=(const PopupProxyWindow&) = delete;

  void setMouseCallback(MouseCallback cb) { mouseCb_ = std::move(cb); }

  bool present(HWND ownerHwnd, DWORD targetBand, const zg::ipc::PopupFrameResponse& frame);
  void hide();
  void destroy();

  bool isVisible() const { return visible_; }
  uint64_t lastRevision() const { return lastRevision_; }
  HWND hwnd() const { return hwnd_; }
  DWORD actualBand() const { return actualBand_; }

 private:
  static LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);
  LRESULT handleMessage(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);

  bool ensureWindow(HWND ownerHwnd, DWORD targetBand);
  bool ensureDibSize(int widthPx, int heightPx);
  void releaseDib();

  HWND hwnd_ = nullptr;
  HWND currentOwner_ = nullptr;
  DWORD currentBand_ = 0;
  DWORD actualBand_ = 0;
  bool visible_ = false;
  bool trackingMouse_ = false;
  uint64_t lastRevision_ = 0;

  HDC memDc_ = nullptr;
  HBITMAP dibBmp_ = nullptr;
  HGDIOBJ oldBmp_ = nullptr;
  void* dibBits_ = nullptr;
  int dibWidth_ = 0;
  int dibHeight_ = 0;

  MouseCallback mouseCb_;
};

}  // namespace zg::tsf

#endif  // ZG_WINDOWS_TSF_POPUP_PROXY_H_
