// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Non-activating Direct2D layered caret voice ball & live waveform capsule.
// Follows caret position (with GetGUIThreadInfo & pointer fallbacks), Per-Monitor V2 DPI,
// and active ZheGuang light/dark theme tokens.

#ifndef ZG_WINDOWS_SERVER_D2D_VOICE_BALL_H_
#define ZG_WINDOWS_SERVER_D2D_VOICE_BALL_H_

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <d2d1_1.h>
#include <dwrite.h>
#include <wrl/client.h>

#include <array>
#include <cstdint>
#include <string>

#include "d2d_popup_layout.h"
#include "skin_settings.h"
#include "skin_tokens.h"
#include "voice_ball_presenter.h"

namespace zg::server {

class D2dVoiceBallWindow final : public IVoiceBallPresenter {
 public:
  D2dVoiceBallWindow(IVoiceBallActions& actions, HINSTANCE hInstance);
  ~D2dVoiceBallWindow() override;

  D2dVoiceBallWindow(const D2dVoiceBallWindow&) = delete;
  D2dVoiceBallWindow& operator=(const D2dVoiceBallWindow&) = delete;

  void present(const VoiceBallView& view) override;
  void hide() override;
  void onSkinSettingsChanged() override;
  void setHiddenForFullscreen(bool hidden) override;

  bool isVisible() const { return visible_; }

  // Deterministic layout metrics inspection for unit tests.
  int widthPxForTest() const { return widthPx_; }
  int heightPxForTest() const { return heightPx_; }
  uint32_t draftLineCountForTest() const { return draftLineCount_; }
  float draftScrollTargetForTest() const { return draftScrollTarget_; }

 private:
  enum class HitPart {
    None,
    Body,
    FinishBtn,
    CancelBtn,
    ExitBtn,
  };

  static LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);
  LRESULT handleMessage(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);

  bool ensureWindow();
  bool ensureResources();
  bool ensureDibSize(int widthPx, int heightPx);
  void releaseDib();
  void reloadTheme();

  bool resolveAnchorRect(RECT& outRect) const;
  POINT computeWindowPos(const RECT& anchor, int w, int h) const;
  void computeLayout(int maxWorkWidthPx);
  void rebuildDraftLayoutIfNeeded(float maxBoxWidthPx, float lineHeightPx, float baselinePx);
  void releaseDraftLayout();
  HitPart hitTest(float x, float y) const;
  void paint();
  bool drawScene();
  void updateAnimTimer();

  void drawMicGlyph(float cx, float cy, float scale, uint32_t colorArgb);
  void drawCheckGlyph(float cx, float cy, float scale, uint32_t colorArgb);
  void drawCrossGlyph(float cx, float cy, float scale, uint32_t colorArgb);

  IVoiceBallActions& actions_;
  HINSTANCE hInstance_ = nullptr;
  HWND hwnd_ = nullptr;

  VoiceBallView view_{};
  bool visible_ = false;
  bool hiddenForFullscreen_ = false;
  UINT dpi_ = 96;
  int winX_ = 0;
  int winY_ = 0;
  int widthPx_ = 0;
  int heightPx_ = 0;

  SkinConfig skinConfig_{};
  zg::SkinTokens skin_{};
  bool isDark_ = false;

  // Interactive mouse state
  bool trackingMouse_ = false;
  HitPart hoveredPart_ = HitPart::None;
  HitPart pressedPart_ = HitPart::None;
  bool ballHoldArmed_ = false;
  bool ballHoldActive_ = false;
  bool dragCancelHot_ = false;

  // Layout rects in DIP/physical pixel coordinates of current surface
  RectF bodyRect_{};
  RectF draftRect_{};
  RectF finishRect_{};
  RectF cancelRect_{};
  RectF exitRect_{};

  // Cached multi-line DirectWrite draft layout & smooth vertical scroll state
  Microsoft::WRL::ComPtr<IDWriteTextLayout> draftLayout_;
  std::string draftLayoutText_;
  float draftLayoutMaxWidth_ = 0.0f;
  UINT draftLayoutDpi_ = 0;
  float draftContentHeight_ = 0.0f;
  float draftViewportHeight_ = 0.0f;
  uint32_t draftLineCount_ = 0;
  float draftScrollY_ = 0.0f;
  float draftScrollTarget_ = 0.0f;

  // Smooth waveform animation bars
  std::array<float, 7> waveBars_{0.18f, 0.25f, 0.35f, 0.42f, 0.35f, 0.25f, 0.18f};
  float pulsePhase_ = 0.0f;
  bool animTimerRunning_ = false;

  Microsoft::WRL::ComPtr<ID2D1Factory1> d2dFactory_;
  Microsoft::WRL::ComPtr<IDWriteFactory> dwriteFactory_;
  Microsoft::WRL::ComPtr<ID2D1DCRenderTarget> dcTarget_;
  Microsoft::WRL::ComPtr<ID2D1SolidColorBrush> brush_;
  Microsoft::WRL::ComPtr<IDWriteTextFormat> textFmt_;
  Microsoft::WRL::ComPtr<IDWriteTextFormat> smallFmt_;

  HDC memDc_ = nullptr;
  HBITMAP dibBmp_ = nullptr;
  HGDIOBJ oldBmp_ = nullptr;
  int dibWidth_ = 0;
  int dibHeight_ = 0;
};

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_D2D_VOICE_BALL_H_
