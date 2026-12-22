// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "d2d_status_bar.h"

#include <ShellScalingApi.h>
#include <dwmapi.h>
#include <imm.h>
#include <shellapi.h>
#include <windowsx.h>

#include <algorithm>
#include <cmath>
#include <cwchar>

namespace zg::server {
namespace {

constexpr const wchar_t* kStatusBarClassName = L"ZheGuangFloatingStatusBar";
constexpr UINT_PTR kTimerSbAnimFrame = 1;
constexpr UINT kWmCheckFullscreen = WM_APP + 31;
constexpr UINT kWmFullscreenResult = WM_APP + 32;
constexpr int kMaxTopLevelWalk = 256;
constexpr int kMinMonitorIntersectPx = 16;

D2dStatusBarWindow* gForegroundHookTarget = nullptr;

bool isWindowCloaked(HWND hwnd) {
  DWORD cloaked = 0;
  if (SUCCEEDED(DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, &cloaked, sizeof(cloaked)))) {
    return cloaked != 0;
  }
  return false;
}

bool queryWindowBounds(HWND hwnd, RECT* outRect) {
  if (outRect == nullptr) return false;
  if (SUCCEEDED(DwmGetWindowAttribute(hwnd, DWMWA_EXTENDED_FRAME_BOUNDS, outRect,
                                      sizeof(*outRect)))) {
    return true;
  }
  return GetWindowRect(hwnd, outRect) != FALSE;
}

bool isZeroAlphaLayeredWindow(HWND hwnd, LONG_PTR exStyle) {
  if ((exStyle & WS_EX_LAYERED) == 0) {
    return false;
  }
  BYTE alpha = 255;
  DWORD flags = 0;
  if (GetLayeredWindowAttributes(hwnd, nullptr, &alpha, &flags) &&
      (flags & LWA_ALPHA) != 0 && alpha == 0) {
    return true;
  }
  return false;
}

bool isShellOrDesktopWindow(HWND hwnd) {
  if (hwnd == GetDesktopWindow() || hwnd == GetShellWindow()) {
    return true;
  }
  wchar_t cls[64]{};
  const int n = GetClassNameW(hwnd, cls, static_cast<int>(std::size(cls)));
  if (n <= 0) {
    return false;
  }
  static constexpr const wchar_t* kShellClasses[] = {
      L"Progman",
      L"WorkerW",
      L"Shell_TrayWnd",
      L"Shell_SecondaryTrayWnd",
      L"NotifyIconOverflowWindow",
      L"TaskListThumbnailWnd",
  };
  for (const wchar_t* name : kShellClasses) {
    if (wcscmp(cls, name) == 0) {
      return true;
    }
  }
  return false;
}

bool fillFullscreenWindowInfo(HWND hwnd,
                              const MONITORINFO& mi,
                              DWORD selfPid,
                              FullscreenWindowInfo* out) {
  if (hwnd == nullptr || out == nullptr || !IsWindow(hwnd)) {
    return false;
  }
  out->monitorRect = mi.rcMonitor;
  out->monitorWorkRect = mi.rcWork;
  out->visible = IsWindowVisible(hwnd) != FALSE;
  out->iconic = IsIconic(hwnd) != FALSE;
  out->style = GetWindowLongPtrW(hwnd, GWL_STYLE);
  out->exStyle = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
  if (out->visible && isZeroAlphaLayeredWindow(hwnd, out->exStyle)) {
    out->visible = false;
  }
  DWORD pid = 0;
  GetWindowThreadProcessId(hwnd, &pid);
  out->isSelf = (selfPid != 0 && pid == selfPid);
  out->isShellOrDesktop = isShellOrDesktopWindow(hwnd);
  // Short-circuit BEFORE making cross-process DWM ALPC calls (DWMWA_CLOAKED /
  // DWMWA_EXTENDED_FRAME_BOUNDS) on invisible, iconic, self, click-through, or shell windows.
  if (!out->visible || out->iconic || out->isSelf || out->isShellOrDesktop) {
    out->cloaked = false;
    out->windowRect = RECT{};
    return true;
  }
  if ((out->exStyle & WS_EX_LAYERED) != 0 && (out->exStyle & WS_EX_TRANSPARENT) != 0) {
    out->cloaked = false;
    out->windowRect = RECT{};
    return true;
  }
  RECT roughRect{};
  if (!GetWindowRect(hwnd, &roughRect)) {
    return false;
  }
  if (roughRect.right <= mi.rcMonitor.left || roughRect.left >= mi.rcMonitor.right ||
      roughRect.bottom <= mi.rcMonitor.top || roughRect.top >= mi.rcMonitor.bottom) {
    out->cloaked = false;
    out->windowRect = roughRect;
    return true;
  }
  out->cloaked = isWindowCloaked(hwnd);
  if (out->cloaked) {
    out->windowRect = roughRect;
    return true;
  }
  if (!queryWindowBounds(hwnd, &out->windowRect)) {
    return false;
  }
  return true;
}

bool rectsIntersectAtLeast(const RECT& a, const RECT& b, int minSize) {
  const LONG left = std::max(a.left, b.left);
  const LONG top = std::max(a.top, b.top);
  const LONG right = std::min(a.right, b.right);
  const LONG bottom = std::min(a.bottom, b.bottom);
  return (right - left) >= minSize && (bottom - top) >= minSize;
}

FullscreenNotificationState mapQuns(QUERY_USER_NOTIFICATION_STATE state) {
  switch (state) {
    case QUNS_PRESENTATION_MODE:
      return FullscreenNotificationState::PresentationMode;
    case QUNS_RUNNING_D3D_FULL_SCREEN:
      return FullscreenNotificationState::D3dFullscreen;
    case QUNS_BUSY:
      return FullscreenNotificationState::Busy;
    default:
      return FullscreenNotificationState::Normal;
  }
}

constexpr UINT kCmdSbToggleAscii = 41001;
constexpr UINT kCmdSbTogglePunct = 41002;
constexpr UINT kCmdSbToggleTrad = 41003;
constexpr UINT kCmdSbToggleFull = 41004;
constexpr UINT kCmdSbAppearance = 41005;
constexpr UINT kCmdSbSettings = 41006;
constexpr UINT kCmdSbHide = 41007;
constexpr UINT kCmdSbClipboard = 41008;
constexpr UINT kCmdSbToggleVoice = 41009;
constexpr UINT kCmdSbVoiceSettings = 41010;

D2D1_COLOR_F argbToD2d(uint32_t argb) {
  return D2D1::ColorF(
      static_cast<float>((argb >> 16) & 0xFFu) / 255.0f,
      static_cast<float>((argb >> 8) & 0xFFu) / 255.0f,
      static_cast<float>(argb & 0xFFu) / 255.0f,
      static_cast<float>((argb >> 24) & 0xFFu) / 255.0f);
}

std::wstring utf8ToWide(std::string_view utf8) {
  if (utf8.empty()) return {};
  const int n = MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()),
                                    nullptr, 0);
  if (n <= 0) return {};
  std::wstring out(static_cast<size_t>(n), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), out.data(), n);
  return out;
}

std::string pickStateImage(const std::vector<std::string>& list, size_t idx) {
  if (list.empty()) return {};
  return list[std::min(idx, list.size() - 1)];
}

size_t stateIndexForRole(const std::string& role,
                         const StatusBarUiState& st,
                         const std::vector<std::string>& /*images*/) {
  // Sogou [StatusBar] canonical state order matches the key names:
  // cn_en=[cn, en], biaodian=[cn, en], fan_jian=[fan(trad), jian(simp)], quan_ban=[quan(full), ban(half)]
  if (role == "cn_en") {
    return st.asciiMode ? 1u : 0u;
  }
  if (role == "biaodian") {
    return st.chinesePunct ? 0u : 1u;
  }
  if (role == "fan_jian") {
    return st.traditional ? 0u : 1u;
  }
  if (role == "quan_ban") {
    return st.fullShape ? 0u : 1u;
  }
  return 0u;
}

}  // namespace

bool isWindowFullscreenCover(const FullscreenWindowInfo& info) {
  if (!info.visible || info.iconic || info.cloaked || info.isShellOrDesktop || info.isSelf) {
    return false;
  }
  if (info.monitorRect.right <= info.monitorRect.left ||
      info.monitorRect.bottom <= info.monitorRect.top ||
      info.windowRect.right <= info.windowRect.left ||
      info.windowRect.bottom <= info.windowRect.top) {
    return false;
  }
  if ((info.exStyle & WS_EX_NOACTIVATE) != 0) {
    return false;
  }
  if ((info.exStyle & WS_EX_LAYERED) != 0 && (info.exStyle & WS_EX_TRANSPARENT) != 0) {
    return false;
  }
  const bool coversMonitor =
      info.windowRect.left <= info.monitorRect.left &&
      info.windowRect.top <= info.monitorRect.top &&
      info.windowRect.right >= info.monitorRect.right &&
      info.windowRect.bottom >= info.monitorRect.bottom;
  if (!coversMonitor) {
    return false;
  }
  const bool hasVisibleTaskbarInset =
      (info.monitorWorkRect.left > info.monitorRect.left) ||
      (info.monitorWorkRect.top > info.monitorRect.top) ||
      (info.monitorWorkRect.right < info.monitorRect.right) ||
      (info.monitorWorkRect.bottom < info.monitorRect.bottom);
  // On monitors with an auto-hide taskbar or secondary monitors without a taskbar,
  // rcWork == rcMonitor so normal maximized windows also fill rcMonitor. Exclude windows
  // with a full title bar (WS_CAPTION) unless an explicit fullscreen signal says otherwise.
  if (!hasVisibleTaskbarInset && (info.style & WS_CAPTION) == WS_CAPTION) {
    return false;
  }
  return true;
}

bool shouldHideStatusBarForFullscreen(FullscreenNotificationState quns,
                                      bool foregroundExists,
                                      bool foregroundOnSameMonitor,
                                      bool foregroundCoversMonitor,
                                      bool zOrderTopIsFullscreen) {
  if (quns == FullscreenNotificationState::PresentationMode) {
    return true;
  }
  if (quns == FullscreenNotificationState::D3dFullscreen &&
      (!foregroundExists || foregroundOnSameMonitor)) {
    return true;
  }
  if (quns == FullscreenNotificationState::Busy && foregroundCoversMonitor) {
    return true;
  }
  return zOrderTopIsFullscreen;
}

bool isMonitorCoveredByFullscreenApp(HMONITOR targetMonitor, DWORD selfPid) {
  if (targetMonitor == nullptr) {
    return false;
  }
  MONITORINFO mi{};
  mi.cbSize = sizeof(mi);
  if (!GetMonitorInfoW(targetMonitor, &mi)) {
    return false;
  }

  FullscreenNotificationState qunsState = FullscreenNotificationState::Normal;
  QUERY_USER_NOTIFICATION_STATE rawQuns = QUNS_ACCEPTS_NOTIFICATIONS;
  if (SUCCEEDED(SHQueryUserNotificationState(&rawQuns))) {
    qunsState = mapQuns(rawQuns);
  }

  HWND fg = GetForegroundWindow();
  FullscreenWindowInfo fgInfo{};
  const bool fgValid = fillFullscreenWindowInfo(fg, mi, selfPid, &fgInfo);
  const bool fgExists =
      fgValid && fgInfo.visible && !fgInfo.iconic && !fgInfo.cloaked;
  const bool fgOnSameMonitor =
      fgExists && (MonitorFromWindow(fg, MONITOR_DEFAULTTONULL) == targetMonitor);
  const bool fgCoversMonitor =
      fgExists && !fgInfo.isSelf && !fgInfo.isShellOrDesktop &&
      fgInfo.windowRect.left <= mi.rcMonitor.left &&
      fgInfo.windowRect.top <= mi.rcMonitor.top &&
      fgInfo.windowRect.right >= mi.rcMonitor.right &&
      fgInfo.windowRect.bottom >= mi.rcMonitor.bottom;

  if (shouldHideStatusBarForFullscreen(qunsState, fgExists, fgOnSameMonitor, fgCoversMonitor,
                                       /*zOrderTopIsFullscreen=*/false)) {
    return true;
  }

  bool zOrderTopIsFullscreen = false;
  int visited = 0;
  for (HWND w = GetTopWindow(nullptr); w != nullptr && visited < kMaxTopLevelWalk;
       w = GetWindow(w, GW_HWNDNEXT), ++visited) {
    FullscreenWindowInfo info{};
    if (!fillFullscreenWindowInfo(w, mi, selfPid, &info)) {
      continue;
    }
    if (!info.visible || info.iconic || info.cloaked || info.isSelf || info.isShellOrDesktop) {
      continue;
    }
    if ((info.exStyle & WS_EX_LAYERED) != 0 && (info.exStyle & WS_EX_TRANSPARENT) != 0) {
      continue;
    }
    if (!rectsIntersectAtLeast(info.windowRect, mi.rcMonitor, kMinMonitorIntersectPx)) {
      continue;
    }
    if (isWindowFullscreenCover(info)) {
      zOrderTopIsFullscreen = true;
      break;
    }
    if (w != fg &&
        (info.exStyle & (WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE)) != 0) {
      continue;
    }
    break;
  }

  return shouldHideStatusBarForFullscreen(qunsState, fgExists, fgOnSameMonitor, fgCoversMonitor,
                                          zOrderTopIsFullscreen);
}

D2dStatusBarWindow::D2dStatusBarWindow(IStatusBarActions& actions, HINSTANCE hInstance)
    : actions_(actions), hInstance_(hInstance) {
  reloadSkinState();
}

D2dStatusBarWindow::~D2dStatusBarWindow() {
  fullscreenDetectorOverride_ = {};
  removeForegroundHook();
  stopFsProbeThread();
  hiddenForFullscreen_ = false;
  hide();
  clearBitmaps();
  clipLayer_.Reset();
  brush_.Reset();
  dcTarget_.Reset();
  if (hwnd_ != nullptr) {
    DestroyWindow(hwnd_);
    hwnd_ = nullptr;
  }
  releaseDib();
}

void D2dStatusBarWindow::reloadSkinState() {
  skinConfig_ = loadSkinConfig();
  skin_ = resolveEffectiveSkin(skinConfig_, queryWindowsThemeState());
  if (!skinConfig_.package.empty()) {
    skinPackage_ = loadSkinPackageById(skinConfig_.package);
  } else {
    skinPackage_.reset();
  }
  hasPos_ = skinConfig_.hasSavedStatusbarPos();
  winX_ = hasPos_ ? skinConfig_.statusbarX : SkinConfig::kStatusBarPosAuto;
  winY_ = hasPos_ ? skinConfig_.statusbarY : SkinConfig::kStatusBarPosAuto;
  const bool pkgChanged = !skinPackage_.has_value() ||
                          (skinConfig_.package != cachedPackageId_) ||
                          (skinConfig_.revision != cachedPackageRevision_);
  if (pkgChanged) {
    clearBitmaps();
    cachedPackageId_ = skinConfig_.package;
    cachedPackageRevision_ = skinConfig_.revision;
    bitmapsDirty_ = true;
  }
}

void D2dStatusBarWindow::warmup() {
  if (!isEnabledByConfig()) {
    removeForegroundHook();
    stopFsProbeThread();
    return;
  }
  ensureForegroundHook();
  if (imeActive_) {
    if (fullscreenDetectorOverride_) {
      hiddenForFullscreen_ = detectFullscreenOnTargetMonitor();
    } else {
      requestAsyncFullscreenProbe();
    }
  }
  if (!shouldBeVisible()) {
    return;
  }
  repaint();
}

bool D2dStatusBarWindow::isEnabledByConfig() const {
  if (skinConfig_.statusbarMode == "off") {
    return false;
  }
  if (skinConfig_.statusbarMode == "always") {
    return true;
  }
  // "skin": auto-show when the active skin package supplies [StatusBar] assets
  return skinPackage_.has_value() && skinPackage_->statusBar.hasContent();
}

bool D2dStatusBarWindow::shouldBeVisible() const {
  return imeActive_ && isEnabledByConfig() && !hiddenForFullscreen_;
}

HMONITOR D2dStatusBarWindow::resolveTargetMonitor() const {
  if (hasPos_) {
    const int cx = winX_ + std::max(widthPx_, 32) / 2;
    const int cy = winY_ + std::max(heightPx_, 32) / 2;
    return MonitorFromPoint(POINT{cx, cy}, MONITOR_DEFAULTTONEAREST);
  }
  return MonitorFromPoint(POINT{0, 0}, MONITOR_DEFAULTTOPRIMARY);
}

bool D2dStatusBarWindow::detectFullscreenOnTargetMonitor() const {
  const HMONITOR mon = resolveTargetMonitor();
  if (fullscreenDetectorOverride_) {
    return fullscreenDetectorOverride_(mon);
  }
  return isMonitorCoveredByFullscreenApp(mon, GetCurrentProcessId());
}

void D2dStatusBarWindow::setFullscreenDetectorForTest(std::function<bool(HMONITOR)> detector) {
  fullscreenDetectorOverride_ = std::move(detector);
  if (fullscreenDetectorOverride_) {
    removeForegroundHook();
    stopFsProbeThread();
  }
}

void D2dStatusBarWindow::startFsProbeThread() {
  if (fullscreenDetectorOverride_ || fsProbeThread_.joinable()) {
    return;
  }
  {
    std::lock_guard<std::mutex> lock(fsProbeMutex_);
    fsProbeStopping_ = false;
  }
  fsProbeThread_ = std::thread([this]() {
    // Keep TSF/IMM detached from this helper thread.
    ImmDisableIME(GetCurrentThreadId());
    ImmDisableTextFrameService(GetCurrentThreadId());
    const DWORD selfPid = GetCurrentProcessId();
    for (;;) {
      HMONITOR targetMon = nullptr;
      HWND notifyHwnd = nullptr;
      uint32_t seq = 0;
      {
        std::unique_lock<std::mutex> lock(fsProbeMutex_);
        fsProbeCv_.wait(lock, [this]() { return fsProbeStopping_ || fsProbePending_; });
        if (fsProbeStopping_) {
          break;
        }
        targetMon = fsProbeTargetMon_;
        notifyHwnd = fsProbeNotifyHwnd_;
        seq = fsProbeSeq_;
        fsProbePending_ = false;
      }
      if (targetMon == nullptr || notifyHwnd == nullptr) {
        continue;
      }
      const bool fs = isMonitorCoveredByFullscreenApp(targetMon, selfPid);
      std::lock_guard<std::mutex> lock(fsProbeMutex_);
      if (!fsProbeStopping_ && fsProbeNotifyHwnd_ != nullptr) {
        PostMessageW(fsProbeNotifyHwnd_, kWmFullscreenResult, fs ? 1u : 0u,
                     static_cast<LPARAM>(seq));
      }
    }
  });
}

void D2dStatusBarWindow::stopFsProbeThread() {
  {
    std::lock_guard<std::mutex> lock(fsProbeMutex_);
    fsProbeStopping_ = true;
    fsProbePending_ = false;
    fsProbeNotifyHwnd_ = nullptr;
  }
  fsProbeCv_.notify_all();
  if (fsProbeThread_.joinable()) {
    fsProbeThread_.join();
  }
}

void D2dStatusBarWindow::requestAsyncFullscreenProbe() {
  if (fullscreenDetectorOverride_) {
    const bool fs = detectFullscreenOnTargetMonitor();
    applyFullscreenProbeResult(fs, ++fsProbeSeq_);
    return;
  }
  if (!isEnabledByConfig() || !imeActive_ || dragging_ || contextMenuOpen_) {
    return;
  }
  if (!ensureWindow()) {
    return;
  }
  startFsProbeThread();
  {
    std::lock_guard<std::mutex> lock(fsProbeMutex_);
    fsProbeTargetMon_ = resolveTargetMonitor();
    fsProbeNotifyHwnd_ = hwnd_;
    ++fsProbeSeq_;
    fsProbePending_ = true;
  }
  fsProbeCv_.notify_one();
}

void D2dStatusBarWindow::applyFullscreenProbeResult(bool fs, uint32_t seq) {
  if (static_cast<int32_t>(seq - fsAppliedSeq_) < 0) {
    return;
  }
  fsAppliedSeq_ = seq;
  if (!isEnabledByConfig() || !imeActive_ || dragging_ || contextMenuOpen_) {
    return;
  }
  if (fs != hiddenForFullscreen_) {
    hiddenForFullscreen_ = fs;
    if (fullscreenChangedCb_) {
      fullscreenChangedCb_(hiddenForFullscreen_);
    }
    if (!shouldBeVisible()) {
      hide();
    } else {
      repaint();
    }
  } else if (shouldBeVisible() && !visible_) {
    repaint();
  }
}

void D2dStatusBarWindow::ensureForegroundHook() {
  if (fullscreenDetectorOverride_ || fgHook_ != nullptr || !isEnabledByConfig()) {
    return;
  }
  gForegroundHookTarget = this;
  fgHook_ = SetWinEventHook(EVENT_SYSTEM_FOREGROUND, EVENT_SYSTEM_FOREGROUND, nullptr,
                            &D2dStatusBarWindow::WinEventProc, 0, 0,
                            WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS);
  if (fgHook_ == nullptr && gForegroundHookTarget == this) {
    gForegroundHookTarget = nullptr;
  }
}

void D2dStatusBarWindow::removeForegroundHook() {
  if (fgHook_ != nullptr) {
    UnhookWinEvent(fgHook_);
    fgHook_ = nullptr;
  }
  if (gForegroundHookTarget == this) {
    gForegroundHookTarget = nullptr;
  }
  fullscreenCheckQueued_ = false;
}

void CALLBACK D2dStatusBarWindow::WinEventProc(HWINEVENTHOOK /*hook*/,
                                               DWORD event,
                                               HWND /*hwnd*/,
                                               LONG /*idObject*/,
                                               LONG /*idChild*/,
                                               DWORD /*idEventThread*/,
                                               DWORD /*dwmsEventTime*/) {
  D2dStatusBarWindow* target = gForegroundHookTarget;
  if (target == nullptr || event != EVENT_SYSTEM_FOREGROUND ||
      !target->imeActive_ || !target->isEnabledByConfig()) {
    return;
  }
  if (target->hwnd_ != nullptr) {
    if (!target->fullscreenCheckQueued_) {
      target->fullscreenCheckQueued_ = true;
      if (!PostMessageW(target->hwnd_, kWmCheckFullscreen, 0, 0)) {
        target->fullscreenCheckQueued_ = false;
      }
    }
  }
}

void D2dStatusBarWindow::refreshFullscreenState() {
  if (!isEnabledByConfig()) {
    hiddenForFullscreen_ = false;
    removeForegroundHook();
    stopFsProbeThread();
    if (visible_) {
      hide();
    }
    return;
  }
  ensureForegroundHook();
  if (!imeActive_ || dragging_ || contextMenuOpen_) {
    return;
  }
  if (fullscreenDetectorOverride_) {
    const bool fs = detectFullscreenOnTargetMonitor();
    applyFullscreenProbeResult(fs, ++fsProbeSeq_);
    return;
  }
  requestAsyncFullscreenProbe();
}

void D2dStatusBarWindow::setImeActive(bool active) {
  imeActive_ = active;
  uiState_.imeActive = active;
  if (!isEnabledByConfig()) {
    hiddenForFullscreen_ = false;
    hide();
    return;
  }
  ensureForegroundHook();
  if (!imeActive_) {
    hide();
    return;
  }
  if (!dragging_ && !contextMenuOpen_) {
    if (fullscreenDetectorOverride_) {
      hiddenForFullscreen_ = detectFullscreenOnTargetMonitor();
    } else {
      requestAsyncFullscreenProbe();
    }
  }
  if (!shouldBeVisible()) {
    hide();
    return;
  }
  repaint();
}

void D2dStatusBarWindow::updateState(const StatusBarUiState& state) {
  const bool changed = !(state == uiState_);
  uiState_ = state;
  imeActive_ = state.imeActive;
  if (!isEnabledByConfig()) {
    hiddenForFullscreen_ = false;
    hide();
    return;
  }
  ensureForegroundHook();
  if (!imeActive_) {
    hide();
    return;
  }
  if (!dragging_ && !contextMenuOpen_) {
    if (fullscreenDetectorOverride_) {
      hiddenForFullscreen_ = detectFullscreenOnTargetMonitor();
    } else {
      // Never block the IPC/UI thread calling SHQueryUserNotificationState() synchronously
      // (which deadlocks explorer.exe when explorer.exe is awaiting our Named Pipe reply).
      requestAsyncFullscreenProbe();
    }
  }
  if (!shouldBeVisible()) {
    hide();
    return;
  }
  if (changed || !visible_) {
    repaint();
  }
}

void D2dStatusBarWindow::onSkinSettingsChanged() {
  reloadSkinState();
  if (!isEnabledByConfig()) {
    hiddenForFullscreen_ = false;
    hide();
    return;
  }
  ensureForegroundHook();
  if (!imeActive_) {
    hide();
    return;
  }
  if (!dragging_ && !contextMenuOpen_) {
    if (fullscreenDetectorOverride_) {
      hiddenForFullscreen_ = detectFullscreenOnTargetMonitor();
    } else {
      requestAsyncFullscreenProbe();
    }
  }
  if (!shouldBeVisible()) {
    hide();
    return;
  }
  repaint();
}

void D2dStatusBarWindow::hide() {
  stopAnimTimer();
  hoveredIdx_ = -1;
  pressedIdx_ = -1;
  dragging_ = false;
  trackingMouse_ = false;
  if (hwnd_ != nullptr && GetCapture() == hwnd_) {
    ReleaseCapture();
  }
  if (hwnd_ != nullptr && visible_) {
    ShowWindow(hwnd_, SW_HIDE);
  }
  visible_ = false;
  if (!isEnabledByConfig()) {
    removeForegroundHook();
    stopFsProbeThread();
    // Release skin bitmaps, WIC, and DIB memory when the floating status bar is disabled.
    clearBitmaps();
    bitmapsDirty_ = true;
    clipLayer_.Reset();
    brush_.Reset();
    dcTarget_.Reset();
    wicFactory_.Reset();
    releaseDib();
  }
}

LRESULT CALLBACK D2dStatusBarWindow::WndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  auto* self = reinterpret_cast<D2dStatusBarWindow*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
  if (msg == WM_NCCREATE) {
    const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
    self = static_cast<D2dStatusBarWindow*>(cs->lpCreateParams);
    SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
    return TRUE;
  }
  if (self != nullptr) {
    return self->handleMessage(hwnd, msg, wp, lp);
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

LRESULT D2dStatusBarWindow::handleMessage(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  switch (msg) {
    case WM_TIMER:
      if (wp == kTimerSbAnimFrame) {
        if (visible_ && hasAnimatedBitmaps_) {
          paintFrame();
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

    case WM_SETCURSOR:
      if (LOWORD(lp) == HTCLIENT) {
        LPCWSTR cursorId = dragging_ ? IDC_SIZEALL
                                     : (hoveredIdx_ >= 0 ? IDC_HAND : IDC_ARROW);
        SetCursor(LoadCursorW(nullptr, cursorId));
        return TRUE;
      }
      break;

    case WM_MOUSEMOVE: {
      if (!visible_) return 0;
      if (dragging_) {
        POINT cur{};
        GetCursorPos(&cur);
        const int nx = dragStartWin_.x + (cur.x - dragStartScreen_.x);
        const int ny = dragStartWin_.y + (cur.y - dragStartScreen_.y);
        const POINT clamped = clampToWorkArea(nx, ny, widthPx_, heightPx_);
        winX_ = clamped.x;
        winY_ = clamped.y;
        hasPos_ = true;
        SetWindowPos(hwnd, HWND_TOPMOST, winX_, winY_, 0, 0,
                     SWP_NOSIZE | SWP_NOACTIVATE | SWP_NOZORDER);
        return 0;
      }
      if (!trackingMouse_) {
        TRACKMOUSEEVENT tme{};
        tme.cbSize = sizeof(tme);
        tme.dwFlags = TME_LEAVE;
        tme.hwndTrack = hwnd;
        if (TrackMouseEvent(&tme)) trackingMouse_ = true;
      }
      const float x = static_cast<float>(GET_X_LPARAM(lp));
      const float y = static_cast<float>(GET_Y_LPARAM(lp));
      const int hit = hitTestButton(x, y);
      if (hit != hoveredIdx_) {
        hoveredIdx_ = hit;
        repaint();
      }
      return 0;
    }

    case WM_MOUSELEAVE:
      trackingMouse_ = false;
      if (hoveredIdx_ != -1) {
        hoveredIdx_ = -1;
        if (visible_) repaint();
      }
      return 0;

    case WM_LBUTTONDOWN: {
      if (!visible_) return 0;
      const float x = static_cast<float>(GET_X_LPARAM(lp));
      const float y = static_cast<float>(GET_Y_LPARAM(lp));
      const int hit = hitTestButton(x, y);
      if (hit >= 0) {
        hoveredIdx_ = hit;
        pressedIdx_ = hit;
        SetCapture(hwnd);
        repaint();
      } else {
        dragging_ = true;
        GetCursorPos(&dragStartScreen_);
        RECT wr{};
        GetWindowRect(hwnd, &wr);
        dragStartWin_ = {wr.left, wr.top};
        SetCapture(hwnd);
      }
      return 0;
    }

    case WM_LBUTTONUP: {
      // Snapshot & clear state BEFORE ReleaseCapture(): Win32 dispatches WM_CAPTURECHANGED
      // synchronously inside ReleaseCapture(), which would otherwise wipe dragging_ / pressedIdx_.
      const bool wasDragging = dragging_;
      const int wasPressed = pressedIdx_;
      dragging_ = false;
      pressedIdx_ = -1;
      if (GetCapture() == hwnd) {
        ReleaseCapture();
      }
      if (wasDragging) {
        if (hasPos_) {
          actions_.onStatusBarPositionChanged(winX_, winY_);
        }
        refreshFullscreenState();
        return 0;
      }
      const float x = static_cast<float>(GET_X_LPARAM(lp));
      const float y = static_cast<float>(GET_Y_LPARAM(lp));
      const int releasedOn = hitTestButton(x, y);
      hoveredIdx_ = releasedOn;
      bool triggered = false;
      if (wasPressed >= 0 && releasedOn == wasPressed &&
          static_cast<size_t>(wasPressed) < buttons_.size()) {
        const std::string role = buttons_[static_cast<size_t>(wasPressed)].role;
        const StatusBarUiState prevUi = uiState_;
        triggerButton(role);
        triggered = !(uiState_ == prevUi);
      }
      if (visible_ && !triggered) repaint();
      return 0;
    }

    case WM_RBUTTONUP: {
      POINT pt{};
      GetCursorPos(&pt);
      showContextMenu(pt.x, pt.y);
      return 0;
    }

    case WM_CAPTURECHANGED:
      dragging_ = false;
      if (pressedIdx_ != -1) {
        pressedIdx_ = -1;
        if (visible_) repaint();
      }
      return 0;

    case WM_DPICHANGED: {
      const UINT nextDpi = HIWORD(wp);
      if (nextDpi > 0 && nextDpi != dpi_) {
        dpi_ = nextDpi;
        textFmt_.Reset();
        if (visible_ && !dragging_) repaint();
      }
      return 0;
    }

    case WM_DISPLAYCHANGE:
      refreshFullscreenState();
      if (visible_ && !dragging_) {
        repaint();
      }
      return 0;

    case kWmCheckFullscreen:
      fullscreenCheckQueued_ = false;
      refreshFullscreenState();
      return 0;

    case kWmFullscreenResult:
      applyFullscreenProbeResult(wp != 0, static_cast<uint32_t>(lp));
      return 0;

    default:
      break;
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

bool D2dStatusBarWindow::ensureWindow() {
  if (hwnd_ != nullptr) return true;
  HINSTANCE inst = hInstance_ != nullptr ? hInstance_ : GetModuleHandleW(nullptr);
  WNDCLASSEXW existing{};
  if (!GetClassInfoExW(inst, kStatusBarClassName, &existing)) {
    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = &D2dStatusBarWindow::WndProc;
    wc.hInstance = inst;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.lpszClassName = kStatusBarClassName;
    if (!RegisterClassExW(&wc) && GetLastError() != ERROR_CLASS_ALREADY_EXISTS) {
      return false;
    }
  }
  hwnd_ = CreateWindowExW(
      WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_TOPMOST | WS_EX_LAYERED,
      kStatusBarClassName, L"", WS_POPUP, 0, 0, 1, 1, nullptr, nullptr, inst, this);
  return hwnd_ != nullptr;
}

bool D2dStatusBarWindow::ensureResources() {
  if (d2dFactory_ == nullptr) {
    if (FAILED(D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED,
                                 d2dFactory_.GetAddressOf()))) {
      return false;
    }
  }
  if (dwriteFactory_ == nullptr) {
    if (FAILED(DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
                                   reinterpret_cast<IUnknown**>(dwriteFactory_.GetAddressOf())))) {
      return false;
    }
  }
  if (wicFactory_ == nullptr) {
    CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER,
                     IID_PPV_ARGS(wicFactory_.GetAddressOf()));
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
    clearBitmaps();
    bitmapsDirty_ = true;
  }
  if (brush_ == nullptr) {
    if (FAILED(dcTarget_->CreateSolidColorBrush(D2D1::ColorF(0, 0, 0, 1),
                                                brush_.GetAddressOf()))) {
      return false;
    }
  }
  if (clipLayer_ == nullptr) {
    (void)dcTarget_->CreateLayer(nullptr, clipLayer_.GetAddressOf());
  }
  if (textFmt_ == nullptr) {
    const float scale = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
    if (FAILED(dwriteFactory_->CreateTextFormat(
            L"Microsoft YaHei UI", nullptr, DWRITE_FONT_WEIGHT_SEMI_BOLD,
            DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL, 13.0f * scale, L"zh-CN",
            textFmt_.GetAddressOf()))) {
      return false;
    }
    textFmt_->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
    textFmt_->SetTextAlignment(DWRITE_TEXT_ALIGNMENT_CENTER);
    textFmt_->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
  }
  if (bitmapsDirty_) {
    preloadBitmaps();
  }
  return true;
}

void D2dStatusBarWindow::clearBitmaps() {
  bitmaps_.clear();
  imageSizes_.clear();
  hasAnimatedBitmaps_ = false;
  stopAnimTimer();
}

void D2dStatusBarWindow::stopAnimTimer() {
  if (hwnd_ != nullptr) {
    KillTimer(hwnd_, kTimerSbAnimFrame);
  }
}

bool D2dStatusBarWindow::isCurrentStateAnimated() const {
  if (!skinPackage_.has_value() || !skinPackage_->statusBar.hasContent()) {
    return false;
  }
  const auto isAnim = [this](const std::string& rel) -> bool {
    if (rel.empty()) return false;
    const auto it = bitmaps_.find(rel);
    return it != bitmaps_.end() && it->second.isAnimated();
  };
  const auto& sb = skinPackage_->statusBar;
  if (isAnim(sb.image)) return true;
  for (const auto& ov : sb.overlays) {
    if (isAnim(ov.image)) return true;
  }
  for (size_t i = 0; i < buttons_.size(); ++i) {
    const auto& b = buttons_[i];
    std::string img = b.normalImg;
    if (static_cast<int>(i) == pressedIdx_ && !b.downImg.empty()) {
      img = b.downImg;
    } else if (static_cast<int>(i) == hoveredIdx_ && !b.hoverImg.empty()) {
      img = b.hoverImg;
    }
    if (isAnim(img)) return true;
  }
  return false;
}

void D2dStatusBarWindow::scheduleAnimTimer() {
  if (!visible_ || !hasAnimatedBitmaps_ || hwnd_ == nullptr || !skinPackage_.has_value()) {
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
  const auto& sb = skinPackage_->statusBar;
  consider(sb.image);
  for (const auto& ov : sb.overlays) consider(ov.image);
  for (size_t i = 0; i < buttons_.size(); ++i) {
    const auto& b = buttons_[i];
    std::string img = b.normalImg;
    if (static_cast<int>(i) == pressedIdx_ && !b.downImg.empty()) {
      img = b.downImg;
    } else if (static_cast<int>(i) == hoveredIdx_ && !b.hoverImg.empty()) {
      img = b.hoverImg;
    }
    consider(img);
  }
  SetTimer(hwnd_, kTimerSbAnimFrame, std::clamp(nextMs, 16u, 5000u), nullptr);
}

void D2dStatusBarWindow::preloadBitmaps() {
  clearBitmaps();
  bitmapsDirty_ = false;
  if (!skinPackage_.has_value() || !skinPackage_->statusBar.hasContent() ||
      dcTarget_ == nullptr || wicFactory_ == nullptr) {
    return;
  }
  const auto& sb = skinPackage_->statusBar;
  std::vector<std::string> rels;
  if (!sb.image.empty()) rels.push_back(sb.image);
  for (const auto& b : sb.buttons) {
    for (const auto& s : b.images) rels.push_back(s);
    for (const auto& s : b.hoverImages) rels.push_back(s);
    for (const auto& s : b.downImages) rels.push_back(s);
  }
  for (const auto& ov : sb.overlays) {
    if (!ov.image.empty()) rels.push_back(ov.image);
  }
  for (const auto& rel : rels) {
    if (rel.empty() || bitmaps_.count(rel) > 0) continue;
    const auto fullPath = resolveSkinAssetPath(skinPackage_->dirPath, rel);
    if (fullPath.empty()) continue;
    AnimatedBitmap anim;
    if (!loadAnimatedBitmap(wicFactory_.Get(), dcTarget_.Get(), fullPath, anim) || !anim.valid()) {
      continue;
    }
    if (anim.isAnimated()) {
      hasAnimatedBitmaps_ = true;
    }
    imageSizes_[rel] = ImageSize{anim.width, anim.height};
    bitmaps_[rel] = std::move(anim);
  }
  animStartMs_ = GetTickCount64();
}

ID2D1Bitmap* D2dStatusBarWindow::getBitmap(const std::string& rel) const {
  if (rel.empty()) return nullptr;
  const auto it = bitmaps_.find(rel);
  return (it == bitmaps_.end()) ? nullptr : it->second.frameAt(currentDrawElapsedMs_);
}

bool D2dStatusBarWindow::ensureDibSize(int widthPx, int heightPx) {
  if (widthPx <= 0 || heightPx <= 0) return false;
  if (memDc_ == nullptr) {
    HDC screenDc = GetDC(nullptr);
    memDc_ = CreateCompatibleDC(screenDc);
    ReleaseDC(nullptr, screenDc);
    if (memDc_ == nullptr) return false;
  }
  if (dibBmp_ != nullptr && dibWidth_ >= widthPx && dibHeight_ >= heightPx) {
    return true;
  }
  if (dibBmp_ != nullptr) {
    SelectObject(memDc_, oldBmp_);
    DeleteObject(dibBmp_);
    dibBmp_ = nullptr;
    oldBmp_ = nullptr;
    dibWidth_ = 0;
    dibHeight_ = 0;
  }
  const int allocW = std::max(256, (widthPx + 63) & ~63);
  const int allocH = std::max(64, (heightPx + 63) & ~63);
  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = allocW;
  bmi.bmiHeader.biHeight = -allocH;
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  bmi.bmiHeader.biCompression = BI_RGB;
  void* bits = nullptr;
  HBITMAP bmp = CreateDIBSection(memDc_, &bmi, DIB_RGB_COLORS, &bits, nullptr, 0);
  if (!bmp) return false;
  oldBmp_ = SelectObject(memDc_, bmp);
  dibBmp_ = bmp;
  dibWidth_ = allocW;
  dibHeight_ = allocH;
  return true;
}

void D2dStatusBarWindow::releaseDib() {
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
  dibWidth_ = 0;
  dibHeight_ = 0;
}

void D2dStatusBarWindow::layoutButtons() {
  buttons_.clear();
  const float dpiScale = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
  const float userScale = static_cast<float>(std::clamp(skinConfig_.scalePct, 50, 150)) / 100.0f;
  const float s = dpiScale * userScale;

  const bool useSkinBar =
      skinPackage_.has_value() && skinPackage_->statusBar.hasContent() &&
      !(skinPackage_->statusBar.imageMode == ImageFitMode::Cover &&
        skinPackage_->statusBar.buttons.empty() && skinPackage_->statusBar.overlays.empty());
  if (useSkinBar) {
    const auto& sb = skinPackage_->statusBar;
    const float artS = s * std::clamp(sb.imageScale, 0.35f, 3.0f);
    float w = 0.0f;
    float h = 0.0f;
    if (const auto it = imageSizes_.find(sb.image); it != imageSizes_.end()) {
      w = static_cast<float>(it->second.width) * artS;
      h = static_cast<float>(it->second.height) * artS;
    }
    for (const auto& b : sb.buttons) {
      const size_t stIdx = stateIndexForRole(b.role, uiState_, b.images);
      const std::string normalImg = pickStateImage(b.images, stIdx);
      const std::string hoverImg =
          b.hoverImages.empty() ? normalImg : pickStateImage(b.hoverImages, stIdx);
      const std::string downImg =
          b.downImages.empty() ? hoverImg : pickStateImage(b.downImages, stIdx);
      float bw = 22.0f * artS;
      float bh = 22.0f * artS;
      if (const auto it = imageSizes_.find(normalImg); it != imageSizes_.end()) {
        bw = static_cast<float>(it->second.width) * artS;
        bh = static_cast<float>(it->second.height) * artS;
      }
      const float bx = static_cast<float>(b.x) * artS;
      const float by = static_cast<float>(b.y) * artS;
      w = std::max(w, bx + bw);
      h = std::max(h, by + bh);
      buttons_.push_back(ButtonHit{b.role, RectF{bx, by, bx + bw, by + bh}, {},
                                   normalImg, hoverImg, downImg, false});
    }
    for (const auto& ov : sb.overlays) {
      if (const auto it = imageSizes_.find(ov.image); it != imageSizes_.end()) {
        const float ow = static_cast<float>(it->second.width) * artS;
        const float oh = static_cast<float>(it->second.height) * artS;
        if (ov.anchor == "top_left") {
          w = std::max(w, static_cast<float>(std::max(0, ov.offsetX)) * artS + ow);
          h = std::max(h, static_cast<float>(std::max(0, ov.offsetY)) * artS + oh);
        } else {
          w = std::max(w, ow);
          h = std::max(h, oh);
        }
      }
    }
    widthPx_ = std::max(32, static_cast<int>(std::ceil(w)));
    heightPx_ = std::max(32, static_cast<int>(std::ceil(h)));
    return;
  }

  // Built-in M3 floating pill status bar
  const float padH = 8.0f * dpiScale;
  const float padV = 5.0f * dpiScale;
  const float btnW = 28.0f * dpiScale;
  const float btnH = 26.0f * dpiScale;
  const float gap = 4.0f * dpiScale;
  const float gripW = 10.0f * dpiScale;

  struct PillDef {
    const char* role;
    const char* label;
    bool active;
  };
  std::vector<PillDef> defs = {
      {"cn_en", uiState_.asciiMode ? "英" : "中", !uiState_.asciiMode},
      {"biaodian", uiState_.chinesePunct ? "，" : ",", uiState_.chinesePunct},
      {"fan_jian", uiState_.traditional ? "繁" : "简", uiState_.traditional},
      {"quan_ban", uiState_.fullShape ? "全" : "半", uiState_.fullShape},
  };
  if (uiState_.voiceShowMic) {
    defs.push_back({"voice", "", uiState_.voiceModeActive});
  }
  defs.push_back({"skinmanager", "肤", false});
  float x = padH + gripW;
  for (const auto& d : defs) {
    buttons_.push_back(
        ButtonHit{d.role, RectF{x, padV, x + btnW, padV + btnH}, d.label, {}, {}, {}, d.active});
    x += btnW + gap;
  }
  widthPx_ = static_cast<int>(std::ceil(x - gap + padH));
  heightPx_ = static_cast<int>(std::ceil(btnH + 2.0f * padV));
}

int D2dStatusBarWindow::hitTestButton(float x, float y) const {
  for (int i = static_cast<int>(buttons_.size()) - 1; i >= 0; --i) {
    if (buttons_[static_cast<size_t>(i)].rect.contains(x, y)) {
      return i;
    }
  }
  return -1;
}

void D2dStatusBarWindow::triggerButton(const std::string& role) {
  if (role == "cn_en") {
    actions_.onStatusBarToggleAscii();
  } else if (role == "biaodian") {
    actions_.onStatusBarTogglePunct();
  } else if (role == "fan_jian") {
    actions_.onStatusBarToggleTraditional();
  } else if (role == "quan_ban") {
    actions_.onStatusBarToggleFullShape();
  } else if (role == "voice") {
    actions_.onStatusBarToggleVoiceMode();
  } else if (role == "skinmanager") {
    actions_.onStatusBarOpenAppearance();
  } else if (role == "menu") {
    POINT pt{};
    GetCursorPos(&pt);
    showContextMenu(pt.x, pt.y);
  } else {
    actions_.onStatusBarOpenSettings();
  }
}

void D2dStatusBarWindow::showContextMenu(int screenX, int screenY) {
  if (hwnd_ == nullptr) return;
  HMENU menu = CreatePopupMenu();
  if (!menu) return;
  AppendMenuW(menu, MF_STRING, kCmdSbToggleAscii,
              uiState_.asciiMode ? L"切换为中文" : L"切换为英文");
  AppendMenuW(menu, MF_STRING, kCmdSbTogglePunct,
              uiState_.chinesePunct ? L"切换为英文标点" : L"切换为中文标点");
  AppendMenuW(menu, MF_STRING, kCmdSbToggleTrad,
              uiState_.traditional ? L"切换为简体" : L"切换为繁体");
  AppendMenuW(menu, MF_STRING, kCmdSbToggleFull,
              uiState_.fullShape ? L"切换为半角" : L"切换为全角");
  AppendMenuW(menu, MF_STRING | (uiState_.voiceModeActive ? MF_CHECKED : MF_UNCHECKED),
              kCmdSbToggleVoice,
              uiState_.voiceModeActive ? L"关闭语音模式" : L"开启语音输入模式");
  AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
  AppendMenuW(menu, MF_STRING, kCmdSbClipboard, L"剪贴板历史...");
  AppendMenuW(menu, MF_STRING, kCmdSbVoiceSettings, L"语音输入设置...");
  AppendMenuW(menu, MF_STRING, kCmdSbAppearance, L"外观与皮肤设置...");
  AppendMenuW(menu, MF_STRING, kCmdSbSettings, L"打开晢珖设置...");
  AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
  AppendMenuW(menu, MF_STRING, kCmdSbHide, L"隐藏悬浮状态栏");

  hoveredIdx_ = -1;
  pressedIdx_ = -1;
  contextMenuOpen_ = true;
  HWND prevFg = GetForegroundWindow();
  SetForegroundWindow(hwnd_);
  const UINT cmd = static_cast<UINT>(TrackPopupMenu(
      menu, TPM_RIGHTBUTTON | TPM_NONOTIFY | TPM_RETURNCMD, screenX, screenY, 0, hwnd_, nullptr));
  contextMenuOpen_ = false;
  PostMessageW(hwnd_, WM_NULL, 0, 0);
  DestroyMenu(menu);

  switch (cmd) {
    case kCmdSbToggleAscii: actions_.onStatusBarToggleAscii(); break;
    case kCmdSbTogglePunct: actions_.onStatusBarTogglePunct(); break;
    case kCmdSbToggleTrad: actions_.onStatusBarToggleTraditional(); break;
    case kCmdSbToggleFull: actions_.onStatusBarToggleFullShape(); break;
    case kCmdSbToggleVoice: actions_.onStatusBarToggleVoiceMode(); break;
    case kCmdSbClipboard: actions_.onStatusBarOpenClipboard(prevFg); break;
    case kCmdSbVoiceSettings: actions_.onStatusBarOpenVoiceSettings(); break;
    case kCmdSbAppearance: actions_.onStatusBarOpenAppearance(); break;
    case kCmdSbSettings: actions_.onStatusBarOpenSettings(); break;
    case kCmdSbHide: actions_.onStatusBarHide(); break;
    default: break;
  }
  if (cmd != kCmdSbHide) {
    refreshFullscreenState();
  }
}

POINT D2dStatusBarWindow::resolveInitialPosition(int w, int h) const {
  if (hasPos_) {
    return clampToWorkArea(winX_, winY_, w, h);
  }
  RECT work{};
  SystemParametersInfoW(SPI_GETWORKAREA, 0, &work, 0);
  const int x = static_cast<int>(work.right) - w - 32;
  const int y = static_cast<int>(work.bottom) - h - 24;
  return clampToWorkArea(x, y, w, h);
}

POINT D2dStatusBarWindow::clampToWorkArea(int x, int y, int w, int h) const {
  POINT pt{x + w / 2, y + h / 2};
  HMONITOR mon = MonitorFromPoint(pt, MONITOR_DEFAULTTONEAREST);
  MONITORINFO mi{};
  mi.cbSize = sizeof(mi);
  RECT work{0, 0, GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN)};
  if (mon != nullptr && GetMonitorInfoW(mon, &mi)) {
    work = mi.rcWork;
  }
  const int minX = static_cast<int>(work.left);
  const int minY = static_cast<int>(work.top);
  const int maxX = std::max(minX, static_cast<int>(work.right) - w);
  const int maxY = std::max(minY, static_cast<int>(work.bottom) - h);
  return POINT{std::clamp(x, minX, maxX), std::clamp(y, minY, maxY)};
}

void D2dStatusBarWindow::repaint() {
  if (!shouldBeVisible()) {
    hide();
    return;
  }
  if (!ensureWindow()) {
    return;
  }
  // Query target monitor DPI so the status bar matches Per-Monitor DPI scaling.
  POINT refPt{hasPos_ ? winX_ : 0, hasPos_ ? winY_ : 0};
  HMONITOR mon = MonitorFromPoint(refPt, MONITOR_DEFAULTTOPRIMARY);
  UINT dx = 96;
  UINT dy = 96;
  if (mon != nullptr && SUCCEEDED(GetDpiForMonitor(mon, MDT_EFFECTIVE_DPI, &dx, &dy)) &&
      dx > 0 && dx != dpi_) {
    dpi_ = dx;
    textFmt_.Reset();
  }
  if (!ensureResources()) {
    return;
  }
  layoutButtons();
  hasAnimatedBitmaps_ = isCurrentStateAnimated();
  if (!hasAnimatedBitmaps_) {
    stopAnimTimer();
  }
  if (!ensureDibSize(widthPx_, heightPx_)) {
    return;
  }

  POINT ptDst = resolveInitialPosition(widthPx_, heightPx_);
  winX_ = ptDst.x;
  winY_ = ptDst.y;
  hasPos_ = true;
  paintFrame();
}

void D2dStatusBarWindow::paintFrame() {
  if (!shouldBeVisible()) {
    hide();
    return;
  }
  if (!ensureWindow() || !ensureResources() || widthPx_ <= 0 || heightPx_ <= 0) {
    return;
  }
  if (!ensureDibSize(widthPx_, heightPx_)) {
    return;
  }
  const uint64_t nowMs = GetTickCount64();
  if (animStartMs_ == 0) animStartMs_ = nowMs;
  currentDrawElapsedMs_ = nowMs - animStartMs_;

  if (!drawScene()) {
    clipLayer_.Reset();
    brush_.Reset();
    dcTarget_.Reset();
    clearBitmaps();
    bitmapsDirty_ = true;
    if (!ensureResources()) {
      return;
    }
    layoutButtons();
    hasAnimatedBitmaps_ = isCurrentStateAnimated();
    if (!ensureDibSize(widthPx_, heightPx_) || !drawScene()) {
      return;
    }
  }

  POINT ptDst{winX_, winY_};
  SIZE sz{widthPx_, heightPx_};
  POINT ptSrc{0, 0};
  BLENDFUNCTION blend{};
  blend.BlendOp = AC_SRC_OVER;
  blend.SourceConstantAlpha = static_cast<BYTE>(std::clamp(
      std::lround(static_cast<float>(std::clamp(skinConfig_.statusbarOpacityPct, 50, 100)) * 2.55f),
      127L, 255L));
  blend.AlphaFormat = AC_SRC_ALPHA;

  if (!UpdateLayeredWindow(hwnd_, nullptr, &ptDst, &sz, memDc_, &ptSrc, 0, &blend, ULW_ALPHA)) {
    return;
  }
  if (!visible_) {
    SetWindowPos(hwnd_, HWND_TOPMOST, 0, 0, 0, 0,
                 SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW);
    visible_ = true;
  } else if ((GetWindowLongPtrW(hwnd_, GWL_EXSTYLE) & WS_EX_TOPMOST) == 0) {
    SetWindowPos(hwnd_, HWND_TOPMOST, 0, 0, 0, 0,
                 SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE | SWP_NOOWNERZORDER);
  }
  if (hasAnimatedBitmaps_) {
    scheduleAnimTimer();
  }
}

bool D2dStatusBarWindow::drawScene() {
  if (dcTarget_ == nullptr || brush_ == nullptr || memDc_ == nullptr) return false;
  const RECT bindRc{0, 0, widthPx_, heightPx_};
  if (FAILED(dcTarget_->BindDC(memDc_, &bindRc))) return false;

  dcTarget_->BeginDraw();
  dcTarget_->Clear(D2D1::ColorF(0, 0, 0, 0));

  const bool useCoverPill =
      skinPackage_.has_value() && !skinPackage_->statusBar.image.empty() &&
      skinPackage_->statusBar.imageMode == ImageFitMode::Cover &&
      skinPackage_->statusBar.buttons.empty() && skinPackage_->statusBar.overlays.empty();
  const bool useSkinBar =
      skinPackage_.has_value() && skinPackage_->statusBar.hasContent() && !useCoverPill;
  if (useSkinBar) {
    const auto& sb = skinPackage_->statusBar;
    const float dpiScale = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
    const float userScale = static_cast<float>(std::clamp(skinConfig_.scalePct, 50, 150)) / 100.0f;
    const float artS = dpiScale * userScale * std::clamp(sb.imageScale, 0.35f, 3.0f);
    if (ID2D1Bitmap* bgBmp = getBitmap(sb.image)) {
      const D2D1_SIZE_F bsz = bgBmp->GetSize();
      const float bw = bsz.width * artS;
      const float bh = bsz.height * artS;
      const float bx = std::clamp(sb.imageOffsetX, -2.0f, 2.0f) * bw;
      const float by = std::clamp(sb.imageOffsetY, -2.0f, 2.0f) * bh;
      const float op = std::clamp(sb.imageOpacity, 0.05f, 1.0f);
      dcTarget_->DrawBitmap(bgBmp, D2D1::RectF(bx, by, bx + bw, by + bh), op,
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
    }
    for (int i = 0; i < static_cast<int>(buttons_.size()); ++i) {
      const auto& b = buttons_[static_cast<size_t>(i)];
      const bool isPressed = (i == pressedIdx_ && i == hoveredIdx_);
      const bool isHovered = (pressedIdx_ < 0) ? (i == hoveredIdx_) : isPressed;
      const std::string& imgKey =
          isPressed ? b.downImg : (isHovered ? b.hoverImg : b.normalImg);
      // Ensure the entire button bounding box has alpha >= 1 so WS_EX_LAYERED hit-testing
      // does not let clicks fall through transparent gaps inside icon glyphs.
      brush_->SetColor(D2D1::ColorF(0.0f, 0.0f, 0.0f, 1.0f / 255.0f));
      dcTarget_->FillRectangle(
          D2D1::RectF(b.rect.left, b.rect.top, b.rect.right, b.rect.bottom), brush_.Get());
      if (isHovered || isPressed) {
        brush_->SetColor(D2D1::ColorF(1.0f, 1.0f, 1.0f, isPressed ? 0.30f : 0.18f));
        dcTarget_->FillRoundedRectangle(
            D2D1::RoundedRect(D2D1::RectF(b.rect.left - 2.0f, b.rect.top - 2.0f,
                                          b.rect.right + 2.0f, b.rect.bottom + 2.0f),
                              5.0f, 5.0f),
            brush_.Get());
      }
      if (ID2D1Bitmap* btnBmp = getBitmap(imgKey)) {
        dcTarget_->DrawBitmap(btnBmp,
                              D2D1::RectF(b.rect.left, b.rect.top, b.rect.right, b.rect.bottom),
                              1.0f, D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
      }
    }
    for (const auto& ov : sb.overlays) {
      if (ID2D1Bitmap* ovBmp = getBitmap(ov.image)) {
        const D2D1_SIZE_F osz = ovBmp->GetSize();
        const float ow = osz.width * artS;
        const float oh = osz.height * artS;
        float ox = static_cast<float>(ov.offsetX) * artS;
        float oy = static_cast<float>(ov.offsetY) * artS;
        if (ov.anchor == "top_right") {
          ox = static_cast<float>(widthPx_) - ow + ox;
        } else if (ov.anchor == "bottom_left") {
          oy = static_cast<float>(heightPx_) - oh + oy;
        } else if (ov.anchor == "bottom_right") {
          ox = static_cast<float>(widthPx_) - ow + ox;
          oy = static_cast<float>(heightPx_) - oh + oy;
        }
        dcTarget_->DrawBitmap(ovBmp, D2D1::RectF(ox, oy, ox + ow, oy + oh), 1.0f,
                              D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
      }
    }
  } else {
    // M3 floating pill status bar (optionally with rounded-clipped custom Cover backdrop image)
    const float dpiScale = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
    const float radius = static_cast<float>(heightPx_) * 0.5f;
    const RectF pillPanel{0.0f, 0.0f, static_cast<float>(widthPx_), static_cast<float>(heightPx_)};
    const D2D1_ROUNDED_RECT pillRounded = D2D1::RoundedRect(
        D2D1::RectF(pillPanel.left, pillPanel.top, pillPanel.right, pillPanel.bottom), radius,
        radius);
    brush_->SetColor(argbToD2d(skin_.effectiveBackdrop));
    dcTarget_->FillRoundedRectangle(pillRounded, brush_.Get());

    if (useCoverPill) {
      const auto& sb = skinPackage_->statusBar;
      if (ID2D1Bitmap* bgBmp = getBitmap(sb.image)) {
        Microsoft::WRL::ComPtr<ID2D1RoundedRectangleGeometry> clipGeo;
        bool pushedLayer = false;
        if (d2dFactory_ != nullptr && clipLayer_ != nullptr &&
            SUCCEEDED(d2dFactory_->CreateRoundedRectangleGeometry(pillRounded,
                                                                  clipGeo.GetAddressOf())) &&
            clipGeo != nullptr) {
          D2D1_LAYER_PARAMETERS lp = D2D1::LayerParameters(
              D2D1::RectF(pillPanel.left, pillPanel.top, pillPanel.right, pillPanel.bottom),
              clipGeo.Get(), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE, D2D1::IdentityMatrix(), 1.0f,
              nullptr, D2D1_LAYER_OPTIONS_NONE);
          dcTarget_->PushLayer(lp, clipLayer_.Get());
          pushedLayer = true;
        } else {
          dcTarget_->PushAxisAlignedClip(
              D2D1::RectF(pillPanel.left, pillPanel.top, pillPanel.right, pillPanel.bottom),
              D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
        }
        const D2D1_SIZE_F bsz = bgBmp->GetSize();
        const RectF dst = computeCoverImageDrawRect(pillPanel, bsz.width, bsz.height, sb.imageScale,
                                                    sb.imageOffsetX, sb.imageOffsetY);
        const float op = std::clamp(sb.imageOpacity, 0.05f, 1.0f);
        dcTarget_->DrawBitmap(bgBmp, D2D1::RectF(dst.left, dst.top, dst.right, dst.bottom), op,
                              D2D1_BITMAP_INTERPOLATION_MODE_LINEAR);
        if (pushedLayer) {
          dcTarget_->PopLayer();
        } else {
          dcTarget_->PopAxisAlignedClip();
        }
      }
    }
    const uint32_t borderCol = ((skin_.tokens.splitLine >> 24) == 0u)
                                   ? skin_.tokens.keyStroke
                                   : skin_.tokens.splitLine;
    brush_->SetColor(argbToD2d(borderCol));
    dcTarget_->DrawRoundedRectangle(
        D2D1::RoundedRect(D2D1::RectF(0.5f, 0.5f, static_cast<float>(widthPx_) - 0.5f,
                                      static_cast<float>(heightPx_) - 0.5f),
                          std::max(0.0f, radius - 0.5f), std::max(0.0f, radius - 0.5f)),
        brush_.Get(), 1.0f * dpiScale);

    // Subtle 2x3 drag grip dots on the left
    brush_->SetColor(argbToD2d(zg::ColorMath::withAlpha(skin_.tokens.candidateText, 0x55)));
    const float dotR = 1.2f * dpiScale;
    const float gx = 9.0f * dpiScale;
    const float cy = static_cast<float>(heightPx_) * 0.5f;
    for (int dy = -1; dy <= 1; ++dy) {
      dcTarget_->FillEllipse(D2D1::Ellipse(D2D1::Point2F(gx, cy + dy * 4.0f * dpiScale), dotR, dotR),
                             brush_.Get());
    }

    for (int i = 0; i < static_cast<int>(buttons_.size()); ++i) {
      const auto& b = buttons_[static_cast<size_t>(i)];
      const bool isPressed = (i == pressedIdx_ && i == hoveredIdx_);
      const bool hot = (pressedIdx_ < 0) ? (i == hoveredIdx_) : isPressed;
      if (hot || b.active) {
        const uint32_t fill =
            isPressed ? zg::ColorMath::withAlpha(skin_.tokens.candidateHighlight, 0x48)
                      : (hot ? zg::ColorMath::withAlpha(skin_.tokens.candidateHighlight, 0x36)
                             : zg::ColorMath::withAlpha(skin_.tokens.candidateHighlight, 0x1E));
        brush_->SetColor(argbToD2d(fill));
        dcTarget_->FillRoundedRectangle(
            D2D1::RoundedRect(D2D1::RectF(b.rect.left, b.rect.top, b.rect.right, b.rect.bottom),
                              8.0f * dpiScale, 8.0f * dpiScale),
            brush_.Get());
      }
      const uint32_t fg = (hot || b.active) ? skin_.tokens.candidateHighlight
                                            : skin_.tokens.candidateText;
      if (b.role == "voice") {
        const float btnCx = (b.rect.left + b.rect.right) * 0.5f;
        const float btnCy = (b.rect.top + b.rect.bottom) * 0.5f;
        const float sc = dpiScale * 0.85f;
        brush_->SetColor(argbToD2d(fg));
        const float mw = 4.6f * sc;
        const float mh = 7.6f * sc;
        const float topY = btnCy - 5.6f * sc;
        dcTarget_->FillRoundedRectangle(
            D2D1::RoundedRect(D2D1::RectF(btnCx - mw * 0.5f, topY, btnCx + mw * 0.5f, topY + mh),
                              mw * 0.5f, mw * 0.5f),
            brush_.Get());
        const float stroke = 1.45f * sc;
        const float arcR = 4.5f * sc;
        const float arcY = btnCy + 0.1f * sc;
        Microsoft::WRL::ComPtr<ID2D1PathGeometry> micArc;
        if (d2dFactory_ && SUCCEEDED(d2dFactory_->CreatePathGeometry(micArc.GetAddressOf()))) {
          Microsoft::WRL::ComPtr<ID2D1GeometrySink> sink;
          if (SUCCEEDED(micArc->Open(sink.GetAddressOf()))) {
            sink->BeginFigure(D2D1::Point2F(btnCx - arcR, arcY), D2D1_FIGURE_BEGIN_HOLLOW);
            sink->AddArc(D2D1::ArcSegment(
                D2D1::Point2F(btnCx + arcR, arcY), D2D1::SizeF(arcR, arcR), 0.0f,
                D2D1_SWEEP_DIRECTION_COUNTER_CLOCKWISE, D2D1_ARC_SIZE_SMALL));
            sink->EndFigure(D2D1_FIGURE_END_OPEN);
            sink->Close();
            dcTarget_->DrawGeometry(micArc.Get(), brush_.Get(), stroke);
          }
        }
        const float stemTop = arcY + arcR;
        const float stemBot = stemTop + 2.4f * sc;
        dcTarget_->DrawLine(D2D1::Point2F(btnCx, stemTop), D2D1::Point2F(btnCx, stemBot),
                            brush_.Get(), stroke);
        dcTarget_->DrawLine(D2D1::Point2F(btnCx - 2.9f * sc, stemBot),
                            D2D1::Point2F(btnCx + 2.9f * sc, stemBot), brush_.Get(), stroke);
      } else {
        const std::wstring wlabel = utf8ToWide(b.label);
        if (!wlabel.empty() && textFmt_ != nullptr) {
          brush_->SetColor(argbToD2d(fg));
          dcTarget_->DrawText(
              wlabel.c_str(), static_cast<UINT32>(wlabel.size()), textFmt_.Get(),
              D2D1::RectF(b.rect.left, b.rect.top, b.rect.right, b.rect.bottom), brush_.Get());
        }
      }
    }
  }

  return SUCCEEDED(dcTarget_->EndDraw());
}

}  // namespace zg::server
