// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "d2d_voice_ball.h"

#include <shellscalingapi.h>

#include <algorithm>
#include <cmath>
#include <cstring>

#include "core/settings.h"

namespace zg::server {
namespace {

constexpr wchar_t kVoiceBallClassName[] = L"ZheGuangVoiceBallWindow";
constexpr UINT_PTR kTimerVoiceHoldId = 101;
constexpr UINT_PTR kTimerVoiceAnimId = 102;
constexpr UINT kVoiceBallHoldMs = 250;
constexpr UINT kVoiceAnimIntervalMs = 33;

D2D1_COLOR_F argbToD2d(uint32_t argb) {
  const float a = static_cast<float>((argb >> 24) & 0xFFu) / 255.0f;
  const float r = static_cast<float>((argb >> 16) & 0xFFu) / 255.0f;
  const float g = static_cast<float>((argb >> 8) & 0xFFu) / 255.0f;
  const float b = static_cast<float>(argb & 0xFFu) / 255.0f;
  return D2D1::ColorF(r, g, b, a);
}

std::wstring utf8ToWide(const std::string& s) {
  if (s.empty()) return {};
  const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0);
  if (n <= 0) return {};
  std::wstring out(static_cast<size_t>(n), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), out.data(), n);
  return out;
}

bool isCaretRectNonZero(const zg::ipc::WireRect& r) {
  return r.left != 0 || r.top != 0 || r.right != 0 || r.bottom != 0;
}

}  // namespace

D2dVoiceBallWindow::D2dVoiceBallWindow(IVoiceBallActions& actions, HINSTANCE hInstance)
    : actions_(actions), hInstance_(hInstance) {
  reloadTheme();
}

D2dVoiceBallWindow::~D2dVoiceBallWindow() {
  if (hwnd_ != nullptr) {
    KillTimer(hwnd_, kTimerVoiceHoldId);
    KillTimer(hwnd_, kTimerVoiceAnimId);
    DestroyWindow(hwnd_);
    hwnd_ = nullptr;
  }
  releaseDib();
}

void D2dVoiceBallWindow::reloadTheme() {
  skinConfig_ = loadSkinConfig();
  const WindowsThemeState sys = queryWindowsThemeState();
  isDark_ = resolveIsDark(skinConfig_, sys);
  skin_ = resolveEffectiveSkin(skinConfig_, sys);
}

void D2dVoiceBallWindow::onSkinSettingsChanged() {
  reloadTheme();
  if (visible_) {
    paint();
  }
}

void D2dVoiceBallWindow::setHiddenForFullscreen(bool hidden) {
  if (hiddenForFullscreen_ == hidden) return;
  hiddenForFullscreen_ = hidden;
  if (hiddenForFullscreen_) {
    if (visible_ && hwnd_ != nullptr) {
      ShowWindow(hwnd_, SW_HIDE);
      visible_ = false;
      updateAnimTimer();
    }
  } else if (view_.mode != VoiceBallMode::Hidden) {
    present(view_);
  }
}

void D2dVoiceBallWindow::hide() {
  view_.mode = VoiceBallMode::Hidden;
  view_.draftTextUTF8.clear();
  view_.hintTextUTF8.clear();
  view_.rms = 0.0f;
  const bool wasCaptured = ballHoldArmed_ || ballHoldActive_;
  ballHoldArmed_ = false;
  ballHoldActive_ = false;
  dragCancelHot_ = false;
  pressedPart_ = HitPart::None;
  hoveredPart_ = HitPart::None;
  if (hwnd_ != nullptr) {
    KillTimer(hwnd_, kTimerVoiceHoldId);
    if (wasCaptured && GetCapture() == hwnd_) {
      ReleaseCapture();
    }
    if (visible_) {
      ShowWindow(hwnd_, SW_HIDE);
    }
  }
  visible_ = false;
  updateAnimTimer();
}

void D2dVoiceBallWindow::present(const VoiceBallView& view) {
  view_ = view;
  const bool suppress =
      hiddenForFullscreen_ || view_.mode == VoiceBallMode::Hidden ||
      (view_.suppressIdleBall && view_.mode == VoiceBallMode::IdleBall);
  if (suppress) {
    if (hwnd_ != nullptr && visible_) {
      ShowWindow(hwnd_, SW_HIDE);
    }
    visible_ = false;
    updateAnimTimer();
    return;
  }
  if (!ensureWindow()) {
    return;
  }
  paint();
  updateAnimTimer();
}

bool D2dVoiceBallWindow::ensureWindow() {
  if (hwnd_ != nullptr) return true;
  WNDCLASSEXW wc{};
  wc.cbSize = sizeof(wc);
  wc.lpfnWndProc = WndProc;
  wc.hInstance = hInstance_;
  wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
  wc.lpszClassName = kVoiceBallClassName;
  RegisterClassExW(&wc);

  hwnd_ = CreateWindowExW(
      WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_TOPMOST | WS_EX_LAYERED,
      kVoiceBallClassName, L"ZheGuangVoiceBall", WS_POPUP,
      0, 0, 1, 1, nullptr, nullptr, hInstance_, this);
  return hwnd_ != nullptr;
}

bool D2dVoiceBallWindow::ensureResources() {
  if (!d2dFactory_) {
    if (FAILED(D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED,
                                 __uuidof(ID2D1Factory1),
                                 reinterpret_cast<void**>(d2dFactory_.GetAddressOf())))) {
      return false;
    }
  }
  if (!dwriteFactory_) {
    if (FAILED(DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
                                   reinterpret_cast<IUnknown**>(dwriteFactory_.GetAddressOf())))) {
      return false;
    }
  }
  if (!dcTarget_) {
    const D2D1_RENDER_TARGET_PROPERTIES props = D2D1::RenderTargetProperties(
        D2D1_RENDER_TARGET_TYPE_DEFAULT,
        D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED),
        96.0f, 96.0f);
    if (FAILED(d2dFactory_->CreateDCRenderTarget(&props, dcTarget_.GetAddressOf()))) {
      return false;
    }
    dcTarget_->SetTextAntialiasMode(D2D1_TEXT_ANTIALIAS_MODE_GRAYSCALE);
    brush_.Reset();
  }
  if (!brush_) {
    if (FAILED(dcTarget_->CreateSolidColorBrush(D2D1::ColorF(1, 1, 1, 1), brush_.GetAddressOf()))) {
      return false;
    }
  }
  const float dpiScale = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
  if (!textFmt_) {
    if (SUCCEEDED(dwriteFactory_->CreateTextFormat(
            L"Microsoft YaHei UI", nullptr, DWRITE_FONT_WEIGHT_MEDIUM,
            DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL,
            13.0f * dpiScale, L"zh-CN", textFmt_.GetAddressOf()))) {
      textFmt_->SetTextAlignment(DWRITE_TEXT_ALIGNMENT_LEADING);
      textFmt_->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
      textFmt_->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
      DWRITE_TRIMMING trim{DWRITE_TRIMMING_GRANULARITY_CHARACTER, 0, 0};
      Microsoft::WRL::ComPtr<IDWriteInlineObject> ellipsis;
      dwriteFactory_->CreateEllipsisTrimmingSign(textFmt_.Get(), ellipsis.GetAddressOf());
      textFmt_->SetTrimming(&trim, ellipsis.Get());
    }
  }
  if (!smallFmt_) {
    if (SUCCEEDED(dwriteFactory_->CreateTextFormat(
            L"Microsoft YaHei UI", nullptr, DWRITE_FONT_WEIGHT_NORMAL,
            DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL,
            11.5f * dpiScale, L"zh-CN", smallFmt_.GetAddressOf()))) {
      smallFmt_->SetTextAlignment(DWRITE_TEXT_ALIGNMENT_LEADING);
      smallFmt_->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
      smallFmt_->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
      DWRITE_TRIMMING trim{DWRITE_TRIMMING_GRANULARITY_CHARACTER, 0, 0};
      Microsoft::WRL::ComPtr<IDWriteInlineObject> ellipsis;
      dwriteFactory_->CreateEllipsisTrimmingSign(smallFmt_.Get(), ellipsis.GetAddressOf());
      smallFmt_->SetTrimming(&trim, ellipsis.Get());
    }
  }
  return dcTarget_ != nullptr && brush_ != nullptr;
}

bool D2dVoiceBallWindow::ensureDibSize(int widthPx, int heightPx) {
  if (widthPx <= 0 || heightPx <= 0) return false;
  if (memDc_ != nullptr && dibBmp_ != nullptr &&
      dibWidth_ == widthPx && dibHeight_ == heightPx) {
    return true;
  }
  releaseDib();
  HDC screenDc = GetDC(nullptr);
  memDc_ = CreateCompatibleDC(screenDc);
  if (screenDc) ReleaseDC(nullptr, screenDc);
  if (!memDc_) return false;

  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = widthPx;
  bmi.bmiHeader.biHeight = -heightPx;
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  bmi.bmiHeader.biCompression = BI_RGB;
  void* bits = nullptr;
  dibBmp_ = CreateDIBSection(memDc_, &bmi, DIB_RGB_COLORS, &bits, nullptr, 0);
  if (!dibBmp_) {
    releaseDib();
    return false;
  }
  oldBmp_ = SelectObject(memDc_, dibBmp_);
  dibWidth_ = widthPx;
  dibHeight_ = heightPx;
  return true;
}

void D2dVoiceBallWindow::releaseDib() {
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

bool D2dVoiceBallWindow::resolveAnchorRect(RECT& outRect) const {
  // Level 1: TSF-reported caret rect
  if (view_.hasValidCaret && isCaretRectNonZero(view_.caret)) {
    outRect.left = view_.caret.left;
    outRect.top = view_.caret.top;
    outRect.right = std::max(view_.caret.right, view_.caret.left + 1);
    outRect.bottom = std::max(view_.caret.bottom, view_.caret.top + 20);
    return true;
  }
  // Level 2: GetGUIThreadInfo foreground caret rect
  HWND fg = GetForegroundWindow();
  if (fg != nullptr) {
    const DWORD tid = GetWindowThreadProcessId(fg, nullptr);
    GUITHREADINFO gti{};
    gti.cbSize = sizeof(gti);
    if (tid != 0 && GetGUIThreadInfo(tid, &gti) && gti.hwndCaret != nullptr) {
      RECT rc = gti.rcCaret;
      if (rc.left != 0 || rc.top != 0 || rc.right != 0 || rc.bottom != 0) {
        MapWindowPoints(gti.hwndCaret, nullptr, reinterpret_cast<LPPOINT>(&rc), 2);
        if (rc.bottom <= rc.top) rc.bottom = rc.top + 20;
        outRect = rc;
        return true;
      }
    }
  }
  // Level 3: Cursor position fallback
  POINT pt{};
  if (GetCursorPos(&pt)) {
    outRect = RECT{pt.x, pt.y, pt.x + 1, pt.y + 20};
    return true;
  }
  return false;
}

POINT D2dVoiceBallWindow::computeWindowPos(const RECT& anchor, int w, int h) const {
  const float dpiScale = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
  const int gapY = static_cast<int>(std::lround(8.0f * dpiScale));
  const int offsetX = static_cast<int>(std::lround(10.0f * dpiScale));

  HMONITOR mon = MonitorFromRect(&anchor, MONITOR_DEFAULTTONEAREST);
  MONITORINFO mi{};
  mi.cbSize = sizeof(mi);
  RECT work{0, 0, GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN)};
  if (mon != nullptr && GetMonitorInfoW(mon, &mi)) {
    work = mi.rcWork;
  }

  int x = (view_.mode == VoiceBallMode::IdleBall)
              ? (static_cast<int>(anchor.right) + offsetX)
              : static_cast<int>(anchor.left);
  int y = static_cast<int>(anchor.bottom) + gapY;
  if (y + h > work.bottom) {
    y = static_cast<int>(anchor.top) - h - gapY;
  }
  const int minX = static_cast<int>(work.left) + 6;
  const int minY = static_cast<int>(work.top) + 6;
  const int maxX = std::max(minX, static_cast<int>(work.right) - w - 6);
  const int maxY = std::max(minY, static_cast<int>(work.bottom) - h - 6);
  return POINT{std::clamp(x, minX, maxX), std::clamp(y, minY, maxY)};
}

void D2dVoiceBallWindow::computeLayout() {
  const float s = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
  const float pad = 4.0f * s;  // shadow/border margin
  finishRect_ = {};
  cancelRect_ = {};
  exitRect_ = {};

  if (view_.mode == VoiceBallMode::IdleBall) {
    const float ball = 38.0f * s;
    const float extra = 8.0f * s;  // room for hover exit badge on top-right
    widthPx_ = static_cast<int>(std::ceil(ball + pad * 2.0f + extra));
    heightPx_ = static_cast<int>(std::ceil(ball + pad * 2.0f + extra));
    bodyRect_ = RectF{pad, pad + extra * 0.5f, pad + ball, pad + extra * 0.5f + ball};
    const float badge = 15.0f * s;
    exitRect_ = RectF{bodyRect_.right - badge * 0.55f, bodyRect_.top - badge * 0.35f,
                      bodyRect_.right + badge * 0.45f, bodyRect_.top + badge * 0.65f};
    return;
  }

  const bool hasDraft = !view_.draftTextUTF8.empty();
  const bool showToggleBtns = (view_.mode == VoiceBallMode::ListeningToggle);
  const bool showCancelOnly = (view_.mode == VoiceBallMode::Loading);
  float w = 232.0f * s;
  if (showToggleBtns) w = 256.0f * s;
  if (hasDraft) w = std::max(w, 300.0f * s);
  if (view_.mode == VoiceBallMode::ErrorNotice) w = 286.0f * s;
  const float h = (hasDraft ? 62.0f : 42.0f) * s;

  widthPx_ = static_cast<int>(std::ceil(w + pad * 2.0f));
  heightPx_ = static_cast<int>(std::ceil(h + pad * 2.0f));
  bodyRect_ = RectF{pad, pad, pad + w, pad + h};

  const float btnSz = 26.0f * s;
  const float btnGap = 6.0f * s;
  const float rowCy = hasDraft ? (bodyRect_.top + 21.0f * s)
                               : ((bodyRect_.top + bodyRect_.bottom) * 0.5f);
  if (showToggleBtns) {
    const float cx2 = bodyRect_.right - 10.0f * s - btnSz;
    cancelRect_ = RectF{cx2, rowCy - btnSz * 0.5f, cx2 + btnSz, rowCy + btnSz * 0.5f};
    const float cx1 = cx2 - btnGap - btnSz;
    finishRect_ = RectF{cx1, rowCy - btnSz * 0.5f, cx1 + btnSz, rowCy + btnSz * 0.5f};
  } else if (showCancelOnly) {
    const float cx2 = bodyRect_.right - 10.0f * s - btnSz;
    cancelRect_ = RectF{cx2, rowCy - btnSz * 0.5f, cx2 + btnSz, rowCy + btnSz * 0.5f};
  }
}

D2dVoiceBallWindow::HitPart D2dVoiceBallWindow::hitTest(float x, float y) const {
  if (view_.mode == VoiceBallMode::IdleBall) {
    if (hoveredPart_ != HitPart::None && exitRect_.contains(x, y)) {
      return HitPart::ExitBtn;
    }
    if (bodyRect_.contains(x, y)) {
      return HitPart::Body;
    }
    return HitPart::None;
  }
  if (finishRect_.right > finishRect_.left && finishRect_.contains(x, y)) {
    return HitPart::FinishBtn;
  }
  if (cancelRect_.right > cancelRect_.left && cancelRect_.contains(x, y)) {
    return HitPart::CancelBtn;
  }
  if (bodyRect_.contains(x, y)) {
    return HitPart::Body;
  }
  return HitPart::None;
}

void D2dVoiceBallWindow::updateAnimTimer() {
  const bool needAnim =
      visible_ && (view_.mode == VoiceBallMode::ListeningPtt ||
                   view_.mode == VoiceBallMode::ListeningToggle ||
                   view_.mode == VoiceBallMode::Loading ||
                   view_.mode == VoiceBallMode::Finishing);
  if (needAnim && !animTimerRunning_ && hwnd_ != nullptr) {
    SetTimer(hwnd_, kTimerVoiceAnimId, kVoiceAnimIntervalMs, nullptr);
    animTimerRunning_ = true;
  } else if (!needAnim && animTimerRunning_ && hwnd_ != nullptr) {
    KillTimer(hwnd_, kTimerVoiceAnimId);
    animTimerRunning_ = false;
  }
}

void D2dVoiceBallWindow::drawMicGlyph(float cx, float cy, float scale, uint32_t colorArgb) {
  brush_->SetColor(argbToD2d(colorArgb));
  // Mic capsule
  const float mw = 5.4f * scale;
  const float mh = 9.0f * scale;
  const float topY = cy - 6.5f * scale;
  dcTarget_->FillRoundedRectangle(
      D2D1::RoundedRect(D2D1::RectF(cx - mw * 0.5f, topY, cx + mw * 0.5f, topY + mh),
                        mw * 0.5f, mw * 0.5f),
      brush_.Get());
  // Cradle U-arc approximated cleanly with rounded bottom bracket + stand
  const float stroke = 1.65f * scale;
  const float arcR = 5.2f * scale;
  const float arcY = cy + 0.2f * scale;
  Microsoft::WRL::ComPtr<ID2D1PathGeometry> path;
  if (d2dFactory_ && SUCCEEDED(d2dFactory_->CreatePathGeometry(path.GetAddressOf()))) {
    Microsoft::WRL::ComPtr<ID2D1GeometrySink> sink;
    if (SUCCEEDED(path->Open(sink.GetAddressOf()))) {
      sink->BeginFigure(D2D1::Point2F(cx - arcR, arcY), D2D1_FIGURE_BEGIN_HOLLOW);
      sink->AddArc(D2D1::ArcSegment(
          D2D1::Point2F(cx + arcR, arcY), D2D1::SizeF(arcR, arcR), 0.0f,
          D2D1_SWEEP_DIRECTION_COUNTER_CLOCKWISE, D2D1_ARC_SIZE_SMALL));
      sink->EndFigure(D2D1_FIGURE_END_OPEN);
      sink->Close();
      dcTarget_->DrawGeometry(path.Get(), brush_.Get(), stroke);
    }
  }
  const float stemTop = arcY + arcR;
  const float stemBot = stemTop + 2.8f * scale;
  dcTarget_->DrawLine(D2D1::Point2F(cx, stemTop), D2D1::Point2F(cx, stemBot), brush_.Get(), stroke);
  dcTarget_->DrawLine(D2D1::Point2F(cx - 3.4f * scale, stemBot),
                      D2D1::Point2F(cx + 3.4f * scale, stemBot), brush_.Get(), stroke);
}

void D2dVoiceBallWindow::drawCheckGlyph(float cx, float cy, float scale, uint32_t colorArgb) {
  brush_->SetColor(argbToD2d(colorArgb));
  const float st = 1.9f * scale;
  dcTarget_->DrawLine(D2D1::Point2F(cx - 4.2f * scale, cy + 0.3f * scale),
                      D2D1::Point2F(cx - 1.1f * scale, cy + 3.4f * scale), brush_.Get(), st);
  dcTarget_->DrawLine(D2D1::Point2F(cx - 1.1f * scale, cy + 3.4f * scale),
                      D2D1::Point2F(cx + 4.5f * scale, cy - 3.2f * scale), brush_.Get(), st);
}

void D2dVoiceBallWindow::drawCrossGlyph(float cx, float cy, float scale, uint32_t colorArgb) {
  brush_->SetColor(argbToD2d(colorArgb));
  const float r = 3.5f * scale;
  const float st = 1.75f * scale;
  dcTarget_->DrawLine(D2D1::Point2F(cx - r, cy - r), D2D1::Point2F(cx + r, cy + r), brush_.Get(), st);
  dcTarget_->DrawLine(D2D1::Point2F(cx + r, cy - r), D2D1::Point2F(cx - r, cy + r), brush_.Get(), st);
}

bool D2dVoiceBallWindow::drawScene() {
  if (!dcTarget_ || !brush_ || !memDc_) return false;
  const RECT bindRc{0, 0, widthPx_, heightPx_};
  if (FAILED(dcTarget_->BindDC(memDc_, &bindRc))) return false;

  const float s = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
  const bool dark = isDark_;
  const uint32_t accent = skin_.tokens.candidateHighlight;
  const uint32_t bg = skin_.effectiveBackdrop;
  const uint32_t fg = skin_.tokens.candidateText;
  const uint32_t muted = zg::ColorMath::withAlpha(fg, 0xA8);
  const uint32_t border = ((skin_.tokens.splitLine >> 24) == 0u)
                              ? skin_.tokens.keyStroke
                              : skin_.tokens.splitLine;
  const uint32_t dangerBg = dark ? 0xF05C2222u : 0xF5FDE8E8u;
  const uint32_t dangerFg = dark ? 0xFFFFB4ABu : 0xFFB3261Eu;

  dcTarget_->BeginDraw();
  dcTarget_->Clear(D2D1::ColorF(0, 0, 0, 0));

  if (view_.mode == VoiceBallMode::IdleBall) {
    const float cx = (bodyRect_.left + bodyRect_.right) * 0.5f;
    const float cy = (bodyRect_.top + bodyRect_.bottom) * 0.5f;
    const float r = (bodyRect_.right - bodyRect_.left) * 0.5f;

    // Soft elevation shadow
    brush_->SetColor(D2D1::ColorF(0.0f, 0.0f, 0.0f, dark ? 0.36f : 0.16f));
    dcTarget_->FillEllipse(D2D1::Ellipse(D2D1::Point2F(cx, cy + 1.5f * s), r, r), brush_.Get());

    // Circular ball body
    const bool hot = (hoveredPart_ == HitPart::Body || pressedPart_ == HitPart::Body);
    const uint32_t fillCol = (pressedPart_ == HitPart::Body)
                                 ? accent
                                 : (hot ? zg::ColorContrast::blend(bg, accent, 0.18f) : bg);
    brush_->SetColor(argbToD2d(fillCol));
    dcTarget_->FillEllipse(D2D1::Ellipse(D2D1::Point2F(cx, cy), r, r), brush_.Get());

    brush_->SetColor(argbToD2d(hot ? accent : border));
    dcTarget_->DrawEllipse(D2D1::Ellipse(D2D1::Point2F(cx, cy), r - 0.5f * s, r - 0.5f * s),
                           brush_.Get(), (hot ? 1.5f : 1.0f) * s);

    const uint32_t micCol = (pressedPart_ == HitPart::Body) ? 0xFFFFFFFFu : accent;
    drawMicGlyph(cx, cy, s, micCol);

    // Subtle close badge when hovered
    if (hoveredPart_ != HitPart::None) {
      const float ex = (exitRect_.left + exitRect_.right) * 0.5f;
      const float ey = (exitRect_.top + exitRect_.bottom) * 0.5f;
      const float er = (exitRect_.right - exitRect_.left) * 0.5f;
      const bool exitHot = (hoveredPart_ == HitPart::ExitBtn);
      brush_->SetColor(argbToD2d(exitHot ? dangerFg : (dark ? 0xFF3A3D44u : 0xFFE5E7EBu)));
      dcTarget_->FillEllipse(D2D1::Ellipse(D2D1::Point2F(ex, ey), er, er), brush_.Get());
      drawCrossGlyph(ex, ey, s * 0.72f, exitHot ? 0xFFFFFFFFu : fg);
    }
    return SUCCEEDED(dcTarget_->EndDraw());
  }

  // Expanded capsule
  const bool isDanger =
      (view_.mode == VoiceBallMode::ErrorNotice) ||
      (view_.mode == VoiceBallMode::ListeningPtt && dragCancelHot_);
  const float capRadius = std::min((bodyRect_.bottom - bodyRect_.top) * 0.5f, 18.0f * s);
  const D2D1_ROUNDED_RECT capRr = D2D1::RoundedRect(
      D2D1::RectF(bodyRect_.left, bodyRect_.top, bodyRect_.right, bodyRect_.bottom),
      capRadius, capRadius);

  // Subtle shadow
  brush_->SetColor(D2D1::ColorF(0.0f, 0.0f, 0.0f, dark ? 0.35f : 0.14f));
  dcTarget_->FillRoundedRectangle(
      D2D1::RoundedRect(D2D1::RectF(bodyRect_.left, bodyRect_.top + 1.5f * s,
                                    bodyRect_.right, bodyRect_.bottom + 1.5f * s),
                        capRadius, capRadius),
      brush_.Get());

  brush_->SetColor(argbToD2d(isDanger ? dangerBg : bg));
  dcTarget_->FillRoundedRectangle(capRr, brush_.Get());

  brush_->SetColor(argbToD2d(isDanger ? dangerFg : zg::ColorMath::withAlpha(accent, 0x88)));
  dcTarget_->DrawRoundedRectangle(capRr, brush_.Get(), 1.2f * s);

  const bool hasDraft = !view_.draftTextUTF8.empty();
  const float topRowCy = hasDraft ? (bodyRect_.top + 21.0f * s)
                                  : ((bodyRect_.top + bodyRect_.bottom) * 0.5f);

  // Pulsing status mic dot on the left
  const float dotCx = bodyRect_.left + 20.0f * s;
  const float pulse = 0.5f + 0.5f * std::sin(pulsePhase_);
  const uint32_t dotColor = isDanger ? dangerFg : accent;
  if (view_.mode == VoiceBallMode::ListeningPtt || view_.mode == VoiceBallMode::ListeningToggle) {
    const float haloR = (10.5f + 2.5f * pulse) * s;
    brush_->SetColor(argbToD2d(zg::ColorMath::withAlpha(dotColor, static_cast<uint8_t>(45 + 45 * pulse))));
    dcTarget_->FillEllipse(D2D1::Ellipse(D2D1::Point2F(dotCx, topRowCy), haloR, haloR), brush_.Get());
  }
  brush_->SetColor(argbToD2d(dotColor));
  dcTarget_->FillEllipse(D2D1::Ellipse(D2D1::Point2F(dotCx, topRowCy), 9.5f * s, 9.5f * s), brush_.Get());
  drawMicGlyph(dotCx, topRowCy, s * 0.68f, 0xFFFFFFFFu);

  float contentLeft = dotCx + 16.0f * s;
  float contentRight = bodyRect_.right - 12.0f * s;
  if (finishRect_.right > finishRect_.left) {
    contentRight = finishRect_.left - 8.0f * s;
  } else if (cancelRect_.right > cancelRect_.left) {
    contentRight = cancelRect_.left - 8.0f * s;
  }

  // Animated waveform bars when listening
  if (view_.mode == VoiceBallMode::ListeningPtt || view_.mode == VoiceBallMode::ListeningToggle) {
    const float barW = 3.0f * s;
    const float barGap = 3.0f * s;
    const float maxBarH = 18.0f * s;
    for (size_t i = 0; i < waveBars_.size(); ++i) {
      const float bh = std::clamp(waveBars_[i], 0.14f, 1.0f) * maxBarH;
      const float bx = contentLeft + static_cast<float>(i) * (barW + barGap);
      brush_->SetColor(argbToD2d(isDanger ? dangerFg : accent));
      dcTarget_->FillRoundedRectangle(
          D2D1::RoundedRect(D2D1::RectF(bx, topRowCy - bh * 0.5f, bx + barW, topRowCy + bh * 0.5f),
                            barW * 0.5f, barW * 0.5f),
          brush_.Get());
    }
    contentLeft += static_cast<float>(waveBars_.size()) * (barW + barGap) + 6.0f * s;
  }

  // Primary hint text on top row
  std::string statusLabel = view_.hintTextUTF8;
  if (statusLabel.empty()) {
    switch (view_.mode) {
      case VoiceBallMode::Loading: statusLabel = "加载模型中…"; break;
      case VoiceBallMode::ListeningPtt:
        statusLabel = dragCancelHot_ ? "松手取消" : "松手完成";
        break;
      case VoiceBallMode::ListeningToggle: statusLabel = "聆听中…"; break;
      case VoiceBallMode::Finishing: statusLabel = "识别精校中…"; break;
      case VoiceBallMode::ErrorNotice: statusLabel = "语音识别不可用"; break;
      default: break;
    }
  } else if (view_.mode == VoiceBallMode::ListeningPtt && dragCancelHot_) {
    statusLabel = "松手取消";
  }

  const std::wstring wStatus = utf8ToWide(statusLabel);
  if (!wStatus.empty() && smallFmt_ != nullptr && contentRight > contentLeft + 8.0f * s) {
    brush_->SetColor(argbToD2d(isDanger ? dangerFg : muted));
    dcTarget_->DrawText(wStatus.c_str(), static_cast<UINT32>(wStatus.size()), smallFmt_.Get(),
                        D2D1::RectF(contentLeft, topRowCy - 10.0f * s, contentRight, topRowCy + 10.0f * s),
                        brush_.Get());
  }

  // Optional streaming draft line on bottom row (when embedPreedit is off or uiLess)
  if (hasDraft && textFmt_ != nullptr) {
    const std::wstring wDraft = utf8ToWide(view_.draftTextUTF8);
    brush_->SetColor(argbToD2d(fg));
    dcTarget_->DrawText(wDraft.c_str(), static_cast<UINT32>(wDraft.size()), textFmt_.Get(),
                        D2D1::RectF(bodyRect_.left + 14.0f * s, bodyRect_.top + 36.0f * s,
                                    bodyRect_.right - 14.0f * s, bodyRect_.bottom - 6.0f * s),
                        brush_.Get());
  }

  // Action buttons (Finish ✓ & Cancel ✕)
  if (finishRect_.right > finishRect_.left) {
    const bool hot = (hoveredPart_ == HitPart::FinishBtn);
    const uint32_t bFill = hot ? accent : zg::ColorMath::withAlpha(accent, 0x26);
    brush_->SetColor(argbToD2d(bFill));
    dcTarget_->FillRoundedRectangle(
        D2D1::RoundedRect(D2D1::RectF(finishRect_.left, finishRect_.top,
                                      finishRect_.right, finishRect_.bottom),
                          8.0f * s, 8.0f * s),
        brush_.Get());
    drawCheckGlyph((finishRect_.left + finishRect_.right) * 0.5f,
                   (finishRect_.top + finishRect_.bottom) * 0.5f,
                   s, hot ? 0xFFFFFFFFu : accent);
  }
  if (cancelRect_.right > cancelRect_.left) {
    const bool hot = (hoveredPart_ == HitPart::CancelBtn);
    const uint32_t bFill = hot ? dangerFg : zg::ColorMath::withAlpha(fg, 0x16);
    brush_->SetColor(argbToD2d(bFill));
    dcTarget_->FillRoundedRectangle(
        D2D1::RoundedRect(D2D1::RectF(cancelRect_.left, cancelRect_.top,
                                      cancelRect_.right, cancelRect_.bottom),
                          8.0f * s, 8.0f * s),
        brush_.Get());
    drawCrossGlyph((cancelRect_.left + cancelRect_.right) * 0.5f,
                   (cancelRect_.top + cancelRect_.bottom) * 0.5f,
                   s, hot ? 0xFFFFFFFFu : muted);
  }

  return SUCCEEDED(dcTarget_->EndDraw());
}

void D2dVoiceBallWindow::paint() {
  if (!ensureWindow()) return;

  RECT anchor{};
  if (!resolveAnchorRect(anchor)) {
    anchor = RECT{100, 100, 101, 120};
  }
  HMONITOR mon = MonitorFromRect(&anchor, MONITOR_DEFAULTTONEAREST);
  UINT dx = 96;
  UINT dy = 96;
  if (mon != nullptr && SUCCEEDED(GetDpiForMonitor(mon, MDT_EFFECTIVE_DPI, &dx, &dy)) &&
      dx > 0 && dx != dpi_) {
    dpi_ = dx;
    textFmt_.Reset();
    smallFmt_.Reset();
  }
  if (!ensureResources()) return;
  computeLayout();
  if (!ensureDibSize(widthPx_, heightPx_)) return;

  const POINT pos = computeWindowPos(anchor, widthPx_, heightPx_);
  winX_ = pos.x;
  winY_ = pos.y;

  if (!drawScene()) {
    brush_.Reset();
    dcTarget_.Reset();
    if (!ensureResources() || !drawScene()) return;
  }

  POINT ptDst{winX_, winY_};
  SIZE sz{widthPx_, heightPx_};
  POINT ptSrc{0, 0};
  BLENDFUNCTION blend{};
  blend.BlendOp = AC_SRC_OVER;
  blend.SourceConstantAlpha = 255;
  blend.AlphaFormat = AC_SRC_ALPHA;

  if (!UpdateLayeredWindow(hwnd_, nullptr, &ptDst, &sz, memDc_, &ptSrc, 0, &blend, ULW_ALPHA)) {
    return;
  }
  if (!visible_) {
    SetWindowPos(hwnd_, HWND_TOPMOST, 0, 0, 0, 0,
                 SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW);
    visible_ = true;
  }
}

LRESULT CALLBACK D2dVoiceBallWindow::WndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  if (msg == WM_NCCREATE) {
    const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
    SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(cs->lpCreateParams));
    return TRUE;
  }
  auto* self = reinterpret_cast<D2dVoiceBallWindow*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
  if (self != nullptr) {
    return self->handleMessage(hwnd, msg, wp, lp);
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

LRESULT D2dVoiceBallWindow::handleMessage(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  switch (msg) {
    case WM_MOUSEACTIVATE:
      return MA_NOACTIVATE;
    case WM_ERASEBKGND:
      return 1;
    case WM_DPICHANGED: {
      const UINT nextDpi = HIWORD(wp);
      if (nextDpi > 0 && nextDpi != dpi_) {
        dpi_ = nextDpi;
        textFmt_.Reset();
        smallFmt_.Reset();
        if (visible_) paint();
      }
      return 0;
    }
    case WM_TIMER:
      if (wp == kTimerVoiceHoldId) {
        KillTimer(hwnd, kTimerVoiceHoldId);
        if (ballHoldArmed_ && !ballHoldActive_) {
          ballHoldActive_ = true;
          dragCancelHot_ = false;
          actions_.onVoiceBallHoldStart();
        }
        return 0;
      }
      if (wp == kTimerVoiceAnimId) {
        pulsePhase_ += 0.24f;
        if (pulsePhase_ > 628.0f) pulsePhase_ -= 628.0f;
        const float rms = std::clamp(view_.rms, 0.0f, 1.0f);
        static constexpr float kWeights[7] = {0.42f, 0.68f, 0.90f, 1.0f, 0.90f, 0.68f, 0.42f};
        for (size_t i = 0; i < waveBars_.size(); ++i) {
          const float wave = 0.5f + 0.5f * std::sin(pulsePhase_ * 1.4f + static_cast<float>(i) * 0.85f);
          const float target = 0.16f + kWeights[i] * (0.14f * wave + 0.72f * rms * (0.65f + 0.35f * wave));
          waveBars_[i] = waveBars_[i] * 0.55f + target * 0.45f;
        }
        if (visible_) {
          paint();
        }
        return 0;
      }
      return 0;
    case WM_MOUSEMOVE: {
      if (!trackingMouse_) {
        TRACKMOUSEEVENT tme{};
        tme.cbSize = sizeof(tme);
        tme.dwFlags = TME_LEAVE;
        tme.hwndTrack = hwnd;
        trackingMouse_ = (TrackMouseEvent(&tme) != FALSE);
      }
      const float x = static_cast<float>(static_cast<short>(LOWORD(lp)));
      const float y = static_cast<float>(static_cast<short>(HIWORD(lp)));
      if (ballHoldActive_) {
        const float s = static_cast<float>(dpi_ > 0 ? dpi_ : 96u) / 96.0f;
        const float margin = 48.0f * s;
        const bool outside = (x < bodyRect_.left - margin || x > bodyRect_.right + margin ||
                              y < bodyRect_.top - margin || y > bodyRect_.bottom + margin);
        if (outside != dragCancelHot_) {
          dragCancelHot_ = outside;
          paint();
        }
        return 0;
      }
      const HitPart nextHover = hitTest(x, y);
      if (nextHover != hoveredPart_) {
        hoveredPart_ = nextHover;
        if (visible_) paint();
      }
      return 0;
    }
    case WM_MOUSELEAVE:
      trackingMouse_ = false;
      if (!ballHoldActive_ && hoveredPart_ != HitPart::None) {
        hoveredPart_ = HitPart::None;
        if (visible_) paint();
      }
      return 0;
    case WM_LBUTTONDOWN: {
      const float x = static_cast<float>(static_cast<short>(LOWORD(lp)));
      const float y = static_cast<float>(static_cast<short>(HIWORD(lp)));
      const HitPart part = hitTest(x, y);
      pressedPart_ = part;
      if (view_.mode == VoiceBallMode::IdleBall && part == HitPart::Body) {
        ballHoldArmed_ = true;
        ballHoldActive_ = false;
        dragCancelHot_ = false;
        SetCapture(hwnd);
        SetTimer(hwnd, kTimerVoiceHoldId, kVoiceBallHoldMs, nullptr);
        actions_.onVoiceBallPressDown();
        paint();
      } else if (part != HitPart::None) {
        SetCapture(hwnd);
        paint();
      }
      return 0;
    }
    case WM_LBUTTONUP: {
      const float x = static_cast<float>(static_cast<short>(LOWORD(lp)));
      const float y = static_cast<float>(static_cast<short>(HIWORD(lp)));
      const HitPart hit = hitTest(x, y);
      const HitPart pressed = pressedPart_;
      const bool wasHoldArmed = ballHoldArmed_;
      const bool wasHoldActive = ballHoldActive_;
      const bool cancelOnRelease = dragCancelHot_;

      // Clear capture/press state BEFORE ReleaseCapture() to avoid WM_CAPTURECHANGED re-entrancy.
      KillTimer(hwnd, kTimerVoiceHoldId);
      pressedPart_ = HitPart::None;
      ballHoldArmed_ = false;
      ballHoldActive_ = false;
      dragCancelHot_ = false;
      if (GetCapture() == hwnd) {
        ReleaseCapture();
      }

      if (wasHoldActive) {
        actions_.onVoiceBallHoldRelease(cancelOnRelease);
      } else if (wasHoldArmed) {
        actions_.onVoiceBallShortClick();
      } else if (pressed != HitPart::None && hit == pressed) {
        switch (pressed) {
          case HitPart::FinishBtn:
            actions_.onVoiceBallFinishClick();
            break;
          case HitPart::CancelBtn:
            actions_.onVoiceBallCancelClick();
            break;
          case HitPart::ExitBtn:
            actions_.onVoiceBallExitModeClick();
            break;
          case HitPart::Body:
            if (view_.mode == VoiceBallMode::ListeningToggle) {
              actions_.onVoiceBallFinishClick();
            } else if (view_.mode == VoiceBallMode::ErrorNotice) {
              actions_.onVoiceBallOpenSettingsClick();
            }
            break;
          default:
            break;
        }
      }
      if (visible_) paint();
      return 0;
    }
    case WM_CAPTURECHANGED: {
      const bool wasHoldArmed = ballHoldArmed_;
      const bool wasHoldActive = ballHoldActive_;
      KillTimer(hwnd, kTimerVoiceHoldId);
      pressedPart_ = HitPart::None;
      ballHoldArmed_ = false;
      ballHoldActive_ = false;
      dragCancelHot_ = false;
      if (wasHoldActive) {
        actions_.onVoiceBallHoldRelease(/*cancelled=*/true);
      } else if (wasHoldArmed) {
        actions_.onVoiceBallPressCancelled();
      }
      return 0;
    }
    default:
      break;
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

}  // namespace zg::server
