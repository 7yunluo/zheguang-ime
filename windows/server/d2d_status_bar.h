// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Draggable, non-activating Direct2D + WIC layered floating status bar.
// Supports both Sogou-style [StatusBar] image skins and a native Material 3 floating pill.

#ifndef ZG_WINDOWS_SERVER_D2D_STATUS_BAR_H_
#define ZG_WINDOWS_SERVER_D2D_STATUS_BAR_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <d2d1_1.h>
#include <dwrite.h>
#include <wincodec.h>
#include <wrl/client.h>

#include <condition_variable>
#include <cstdint>
#include <functional>
#include <mutex>
#include <optional>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#include "animated_bitmap.h"
#include "d2d_popup_layout.h"
#include "skin_package.h"
#include "skin_settings.h"
#include "skin_tokens.h"

namespace zg::server {

enum class FullscreenNotificationState {
  Normal,
  Busy,
  D3dFullscreen,
  PresentationMode,
};

struct FullscreenWindowInfo {
  RECT windowRect{};
  RECT monitorRect{};
  RECT monitorWorkRect{};
  LONG_PTR style = 0;
  LONG_PTR exStyle = 0;
  bool visible = false;
  bool iconic = false;
  bool cloaked = false;
  bool isShellOrDesktop = false;
  bool isSelf = false;
};

bool isWindowFullscreenCover(const FullscreenWindowInfo& info);
bool shouldHideStatusBarForFullscreen(FullscreenNotificationState quns,
                                      bool foregroundExists,
                                      bool foregroundOnSameMonitor,
                                      bool foregroundCoversMonitor,
                                      bool zOrderTopIsFullscreen);
bool isMonitorCoveredByFullscreenApp(HMONITOR targetMonitor, DWORD selfPid);

struct StatusBarUiState {
  bool imeActive = true;
  bool asciiMode = false;
  bool chinesePunct = true;
  bool traditional = false;
  bool fullShape = false;
  bool voiceShowMic = false;
  bool voiceModeActive = false;

  bool operator==(const StatusBarUiState&) const = default;
};

class IStatusBarActions {
 public:
  virtual ~IStatusBarActions() = default;
  virtual void onStatusBarToggleAscii() = 0;
  virtual void onStatusBarTogglePunct() = 0;
  virtual void onStatusBarToggleTraditional() = 0;
  virtual void onStatusBarToggleFullShape() = 0;
  virtual void onStatusBarToggleVoiceMode() {}
  virtual void onStatusBarOpenVoiceSettings() {}
  virtual void onStatusBarOpenAppearance() = 0;
  virtual void onStatusBarOpenClipboard(HWND /*prevFg*/) {}
  virtual void onStatusBarOpenSettings() = 0;
  virtual void onStatusBarHide() = 0;
  virtual void onStatusBarPositionChanged(int x, int y) = 0;
};

class D2dStatusBarWindow final {
 public:
  D2dStatusBarWindow(IStatusBarActions& actions, HINSTANCE hInstance);
  ~D2dStatusBarWindow();

  D2dStatusBarWindow(const D2dStatusBarWindow&) = delete;
  D2dStatusBarWindow& operator=(const D2dStatusBarWindow&) = delete;

  void updateState(const StatusBarUiState& state);
  void onSkinSettingsChanged();
  void setImeActive(bool active);
  bool isImeActive() const { return imeActive_; }
  void warmup();
  void hide();
  void refreshFullscreenState();
  void setFullscreenDetectorForTest(std::function<bool(HMONITOR)> detector);
  void setFullscreenChangedCallback(std::function<void(bool)> cb) {
    fullscreenChangedCb_ = std::move(cb);
  }

  bool isVisible() const { return visible_; }
  bool isHiddenForFullscreen() const { return hiddenForFullscreen_; }
  HWND hwnd() const { return hwnd_; }
  const StatusBarUiState& uiState() const { return uiState_; }
  size_t buttonCount() const { return buttons_.size(); }
  std::string buttonRole(size_t idx) const {
    return idx < buttons_.size() ? buttons_[idx].role : std::string{};
  }
  RectF buttonRect(size_t idx) const {
    return idx < buttons_.size() ? buttons_[idx].rect : RectF{};
  }

 private:
  struct ButtonHit {
    std::string role;
    RectF rect{};
    std::string label;
    std::string normalImg;
    std::string hoverImg;
    std::string downImg;
    bool active = false;
  };

  static LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);
  static void CALLBACK WinEventProc(HWINEVENTHOOK hook,
                                    DWORD event,
                                    HWND hwnd,
                                    LONG idObject,
                                    LONG idChild,
                                    DWORD idEventThread,
                                    DWORD dwmsEventTime);
  LRESULT handleMessage(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);

  void reloadSkinState();
  bool isEnabledByConfig() const;
  bool shouldBeVisible() const;
  HMONITOR resolveTargetMonitor() const;
  bool detectFullscreenOnTargetMonitor() const;
  void startFsProbeThread();
  void stopFsProbeThread();
  void requestAsyncFullscreenProbe();
  void applyFullscreenProbeResult(bool isFullscreen, uint32_t seq);
  void ensureForegroundHook();
  void removeForegroundHook();
  bool ensureWindow();
  bool ensureResources();
  void clearBitmaps();
  void preloadBitmaps();
  bool isCurrentStateAnimated() const;
  ID2D1Bitmap* getBitmap(const std::string& rel) const;
  void scheduleAnimTimer();
  void stopAnimTimer();
  bool ensureDibSize(int widthPx, int heightPx);
  void releaseDib();

  void layoutButtons();
  int hitTestButton(float x, float y) const;
  void triggerButton(const std::string& role);
  void showContextMenu(int screenX, int screenY);
  void repaint();
  void paintFrame();
  bool drawScene();
  POINT resolveInitialPosition(int w, int h) const;
  POINT clampToWorkArea(int x, int y, int w, int h) const;

  IStatusBarActions& actions_;
  HINSTANCE hInstance_ = nullptr;
  HWND hwnd_ = nullptr;

  bool imeActive_ = true;
  bool visible_ = false;
  bool hiddenForFullscreen_ = false;
  bool contextMenuOpen_ = false;
  bool fullscreenCheckQueued_ = false;
  bool trackingMouse_ = false;
  bool dragging_ = false;
  bool hasPos_ = false;
  HWINEVENTHOOK fgHook_ = nullptr;
  std::function<bool(HMONITOR)> fullscreenDetectorOverride_;
  std::function<void(bool)> fullscreenChangedCb_;
  std::mutex fsProbeMutex_;
  std::condition_variable fsProbeCv_;
  std::thread fsProbeThread_;
  bool fsProbeStopping_ = false;
  bool fsProbePending_ = false;
  HMONITOR fsProbeTargetMon_ = nullptr;
  HWND fsProbeNotifyHwnd_ = nullptr;
  uint32_t fsProbeSeq_ = 0;
  uint32_t fsAppliedSeq_ = 0;
  POINT dragStartScreen_{};
  POINT dragStartWin_{};
  int winX_ = SkinConfig::kStatusBarPosAuto;
  int winY_ = SkinConfig::kStatusBarPosAuto;
  int widthPx_ = 0;
  int heightPx_ = 0;
  UINT dpi_ = 96;

  StatusBarUiState uiState_;
  SkinConfig skinConfig_;
  zg::SkinTokens skin_;
  std::optional<SkinPackage> skinPackage_;
  std::string cachedPackageId_;
  uint64_t cachedPackageRevision_ = 0;
  bool bitmapsDirty_ = true;

  std::unordered_map<std::string, ImageSize> imageSizes_;
  std::unordered_map<std::string, AnimatedBitmap> bitmaps_;
  bool hasAnimatedBitmaps_ = false;
  uint64_t animStartMs_ = 0;
  uint64_t currentDrawElapsedMs_ = 0;
  std::vector<ButtonHit> buttons_;
  int hoveredIdx_ = -1;
  int pressedIdx_ = -1;

  Microsoft::WRL::ComPtr<ID2D1Factory1> d2dFactory_;
  Microsoft::WRL::ComPtr<IDWriteFactory> dwriteFactory_;
  Microsoft::WRL::ComPtr<IWICImagingFactory> wicFactory_;
  Microsoft::WRL::ComPtr<ID2D1DCRenderTarget> dcTarget_;
  Microsoft::WRL::ComPtr<ID2D1SolidColorBrush> brush_;
  Microsoft::WRL::ComPtr<ID2D1Layer> clipLayer_;
  Microsoft::WRL::ComPtr<IDWriteTextFormat> textFmt_;

  HDC memDc_ = nullptr;
  HBITMAP dibBmp_ = nullptr;
  HGDIOBJ oldBmp_ = nullptr;
  int dibWidth_ = 0;
  int dibHeight_ = 0;
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_D2D_STATUS_BAR_H_
