// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Ultra-lightweight native Win32 spotlight-style clipboard search popup (ZheGuangClipboard.exe).
// - Zero idle RAM: spawned on demand by ZheGuangServer.exe, exits immediately on paste/dismiss.
// - Minimalist visual footprint: opens as a single compact rounded search input bar;
//   press Enter (empty) to expand & scroll all items, or type directly to filter in real time.
// - Full ZheGuang TSF/IME support inside the search box (runs in its own non-server process).
// - Single click or Enter on an item directly pastes into the previous active input field.

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <dwmapi.h>
#include <shellapi.h>
#include <windowsx.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#include "clipboard_popup_logic.h"
#include "core/clipboard_history.h"
#include "core/paths.h"
#include "core/settings.h"
#include "skin_tokens.h"

namespace {

using zg::clipboard_ui::ClipboardPopupModel;
using zg::clipboard_ui::EnterAction;
using zg::clipboard_ui::PopupMetricsDp;

constexpr wchar_t kPopupWindowClass[] = L"ZheGuangClipboardPopupWindow";
constexpr int kEditControlId = 101;
constexpr DWORD kActivateGraceMs = 180;
constexpr DWORD kDwmAttrUseImmersiveDarkMode = 20;
constexpr DWORD kDwmAttrWindowCornerPreference = 33;
constexpr DWORD kDwmAttrBorderColor = 34;
constexpr DWORD kDwmCornerRound = 2;

std::wstring utf8ToWide(const std::string& utf8) {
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

std::string wideToUtf8(const std::wstring& wide) {
  if (wide.empty()) {
    return {};
  }
  const int needed = WideCharToMultiByte(
      CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()), nullptr, 0, nullptr, nullptr);
  if (needed <= 0) {
    return {};
  }
  std::string out(static_cast<size_t>(needed), '\0');
  WideCharToMultiByte(CP_UTF8, 0, wide.data(), static_cast<int>(wide.size()),
                      out.data(), needed, nullptr, nullptr);
  return out;
}

COLORREF argbToColorRef(uint32_t argb) {
  const BYTE r = static_cast<BYTE>((argb >> 16) & 0xFFu);
  const BYTE g = static_cast<BYTE>((argb >> 8) & 0xFFu);
  const BYTE b = static_cast<BYTE>(argb & 0xFFu);
  return RGB(r, g, b);
}

bool querySystemDarkTheme() {
  DWORD value = 1;
  DWORD size = sizeof(value);
  const LSTATUS rc = RegGetValueW(
      HKEY_CURRENT_USER,
      L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
      L"AppsUseLightTheme",
      RRF_RT_REG_DWORD,
      nullptr,
      &value,
      &size);
  if (rc == ERROR_SUCCESS) {
    return value == 0;
  }
  return false;
}

std::string readSimpleSettingKey(const std::string& keyName) {
  const std::string raw = zg::readFile(zg::settingsFilePath());
  size_t pos = 0;
  while (pos < raw.size()) {
    size_t end = raw.find('\n', pos);
    if (end == std::string::npos) {
      end = raw.size();
    }
    std::string line = raw.substr(pos, end - pos);
    if (!line.empty() && line.back() == '\r') {
      line.pop_back();
    }
    const size_t eq = line.find('=');
    if (eq != std::string::npos) {
      std::string k = line.substr(0, eq);
      while (!k.empty() && (k.front() == ' ' || k.front() == '\t')) k.erase(k.begin());
      while (!k.empty() && (k.back() == ' ' || k.back() == '\t')) k.pop_back();
      if (k == keyName) {
        std::string v = line.substr(eq + 1);
        while (!v.empty() && (v.front() == ' ' || v.front() == '\t')) v.erase(v.begin());
        while (!v.empty() && (v.back() == ' ' || v.back() == '\t')) v.pop_back();
        return v;
      }
    }
    pos = end + 1;
  }
  return {};
}

struct PopupPalette {
  bool dark = false;
  COLORREF bg = RGB(250, 250, 253);
  COLORREF border = RGB(212, 215, 226);
  COLORREF divider = RGB(230, 232, 240);
  COLORREF text = RGB(25, 27, 35);
  COLORREF muted = RGB(116, 118, 132);
  COLORREF accent = RGB(69, 93, 151);
  COLORREF rowSelectedBg = RGB(230, 236, 250);
  COLORREF rowHoverBg = RGB(240, 242, 248);
  COLORREF scrollThumb = RGB(188, 192, 206);
};

PopupPalette resolvePopupPalette() {
  const std::string mode = readSimpleSettingKey("skin_mode");
  bool dark = querySystemDarkTheme();
  if (mode == "light") {
    dark = false;
  } else if (mode == "dark") {
    dark = true;
  }
  const std::string preset = readSimpleSettingKey("skin_preset");
  const zg::SkinTokens st = zg::SkinTokens::fromPreset(
      preset.empty() ? "default" : preset, dark, zg::PaletteSeeds::DEFAULT_SEED);

  PopupPalette pal;
  pal.dark = dark;
  const uint32_t bgArgb = zg::ColorMath::opaque(st.effectiveBackdrop);
  const uint32_t textArgb = zg::ColorContrast::readableOn(bgArgb, st.tokens.keyText);
  const uint32_t accentArgb = zg::ColorContrast::accentOn(bgArgb, st.tokens.candidateHighlight);
  const uint32_t mutedArgb = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.56f : 0.52f);
  const uint32_t borderArgb = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.18f : 0.14f);
  const uint32_t dividerArgb = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.12f : 0.09f);
  const uint32_t selArgb = zg::ColorContrast::blend(bgArgb, accentArgb, dark ? 0.24f : 0.14f);
  const uint32_t hovArgb = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.08f : 0.05f);
  const uint32_t thumbArgb = zg::ColorContrast::blend(bgArgb, textArgb, dark ? 0.28f : 0.22f);

  pal.bg = argbToColorRef(bgArgb);
  pal.border = argbToColorRef(borderArgb);
  pal.divider = argbToColorRef(dividerArgb);
  pal.text = argbToColorRef(textArgb);
  pal.muted = argbToColorRef(mutedArgb);
  pal.accent = argbToColorRef(accentArgb);
  pal.rowSelectedBg = argbToColorRef(selArgb);
  pal.rowHoverBg = argbToColorRef(hovArgb);
  pal.scrollThumb = argbToColorRef(thumbArgb);
  return pal;
}

bool writeUtf8ToClipboard(const std::string& utf8) {
  const std::wstring wide = utf8ToWide(utf8);
  const size_t bytes = (wide.size() + 1) * sizeof(wchar_t);

  bool opened = false;
  for (int attempt = 0; attempt < 6; ++attempt) {
    if (OpenClipboard(nullptr)) {
      opened = true;
      break;
    }
    Sleep(10);
  }
  if (!opened) {
    return false;
  }
  if (!EmptyClipboard()) {
    CloseClipboard();
    return false;
  }
  HGLOBAL hMem = GlobalAlloc(GMEM_MOVEABLE, bytes);
  if (hMem == nullptr) {
    CloseClipboard();
    return false;
  }
  void* ptr = GlobalLock(hMem);
  if (ptr == nullptr) {
    GlobalFree(hMem);
    CloseClipboard();
    return false;
  }
  std::memcpy(ptr, wide.c_str(), bytes);
  GlobalUnlock(hMem);
  if (SetClipboardData(CF_UNICODETEXT, hMem) == nullptr) {
    GlobalFree(hMem);
    CloseClipboard();
    return false;
  }
  // Mark internal history re-copy so ZheGuangServer does not overwrite cloud metadata or re-push.
  static const UINT kFmtInternalReapply =
      RegisterClipboardFormatW(L"ZheGuangHistoryReapply");
  if (kFmtInternalReapply != 0) {
    HGLOBAL hMark = GlobalAlloc(GMEM_MOVEABLE, sizeof(DWORD));
    if (hMark != nullptr) {
      if (auto* flag = static_cast<DWORD*>(GlobalLock(hMark))) {
        *flag = 1;
        GlobalUnlock(hMark);
        if (SetClipboardData(kFmtInternalReapply, hMark) == nullptr) {
          GlobalFree(hMark);
        }
      } else {
        GlobalFree(hMark);
      }
    }
  }
  CloseClipboard();
  return true;
}

bool isTargetWindowPasteable(HWND targetHwnd) {
  if (targetHwnd == nullptr || !IsWindow(targetHwnd)) {
    return false;
  }
  wchar_t cls[128]{};
  const int len = GetClassNameW(targetHwnd, cls, static_cast<int>(std::size(cls)));
  if (len <= 0) {
    return false;
  }
  return zg::clipboard_ui::isPasteableWindowClass(std::wstring(cls, static_cast<size_t>(len)));
}

void sendCtrlV() {
  // Wait briefly if Alt / Win / Shift are still physically held from the global hotkey.
  for (int i = 0; i < 12; ++i) {
    const bool altDown = (GetAsyncKeyState(VK_MENU) & 0x8000) != 0;
    const bool winDown = ((GetAsyncKeyState(VK_LWIN) | GetAsyncKeyState(VK_RWIN)) & 0x8000) != 0;
    const bool shiftDown = (GetAsyncKeyState(VK_SHIFT) & 0x8000) != 0;
    if (!altDown && !winDown && !shiftDown) {
      break;
    }
    Sleep(10);
  }

  INPUT inputs[4]{};
  inputs[0].type = INPUT_KEYBOARD;
  inputs[0].ki.wVk = VK_CONTROL;
  inputs[1].type = INPUT_KEYBOARD;
  inputs[1].ki.wVk = 'V';
  inputs[2].type = INPUT_KEYBOARD;
  inputs[2].ki.wVk = 'V';
  inputs[2].ki.dwFlags = KEYEVENTF_KEYUP;
  inputs[3].type = INPUT_KEYBOARD;
  inputs[3].ki.wVk = VK_CONTROL;
  inputs[3].ki.dwFlags = KEYEVENTF_KEYUP;
  SendInput(4, inputs, sizeof(INPUT));
}

bool queryTargetCaretScreenPoint(HWND targetHwnd, POINT& outPt) {
  if (targetHwnd == nullptr || !IsWindow(targetHwnd)) {
    return false;
  }
  const DWORD tid = GetWindowThreadProcessId(targetHwnd, nullptr);
  if (tid == 0) {
    return false;
  }
  GUITHREADINFO gti{};
  gti.cbSize = sizeof(gti);
  if (!GetGUIThreadInfo(tid, &gti) || gti.hwndCaret == nullptr) {
    return false;
  }
  if (gti.rcCaret.left == 0 && gti.rcCaret.top == 0 &&
      gti.rcCaret.right == 0 && gti.rcCaret.bottom == 0) {
    return false;
  }
  POINT pt{gti.rcCaret.left, gti.rcCaret.bottom};
  if (!ClientToScreen(gti.hwndCaret, &pt)) {
    return false;
  }
  outPt = pt;
  return true;
}

class ClipboardPopupApp {
 public:
  ClipboardPopupApp(HINSTANCE hInstance, HWND targetHwnd)
      : hInstance_(hInstance), targetHwnd_(targetHwnd) {}

  ~ClipboardPopupApp() { cleanupGdi(); }

  int run() {
    palette_ = resolvePopupPalette();
    zg::ClipboardHistoryStore store;
    model_.setEntries(store.load());
    nowMs_ = zg::clipboardNowEpochMs();

    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.style = CS_HREDRAW | CS_VREDRAW | CS_DROPSHADOW;
    wc.lpfnWndProc = &ClipboardPopupApp::wndProc;
    wc.hInstance = hInstance_;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.lpszClassName = kPopupWindowClass;
    if (!RegisterClassExW(&wc)) {
      return 1;
    }

    // Resolve target monitor & initial DPI before creating window.
    HMONITOR hMon = nullptr;
    POINT anchorPt{};
    const bool hasCaret = queryTargetCaretScreenPoint(targetHwnd_, anchorPt);
    if (hasCaret) {
      hMon = MonitorFromPoint(anchorPt, MONITOR_DEFAULTTONEAREST);
    } else if (targetHwnd_ != nullptr && IsWindow(targetHwnd_)) {
      hMon = MonitorFromWindow(targetHwnd_, MONITOR_DEFAULTTONEAREST);
    } else {
      POINT cur{};
      GetCursorPos(&cur);
      hMon = MonitorFromPoint(cur, MONITOR_DEFAULTTONEAREST);
    }
    MONITORINFO mi{};
    mi.cbSize = sizeof(mi);
    if (hMon != nullptr && GetMonitorInfoW(hMon, &mi)) {
      workArea_ = mi.rcWork;
    } else {
      SystemParametersInfoW(SPI_GETWORKAREA, 0, &workArea_, 0);
    }

    dpi_ = 96;
    if (HDC screenDc = GetDC(nullptr)) {
      dpi_ = static_cast<UINT>(GetDeviceCaps(screenDc, LOGPIXELSX));
      ReleaseDC(nullptr, screenDc);
    }

    const int w = dp(PopupMetricsDp::kWindowWidth);
    const int collapsedH = dp(PopupMetricsDp::kSearchBarHeight);
    const int maxExpandedH = dp(
        PopupMetricsDp::kSearchBarHeight + PopupMetricsDp::kDividerHeight +
        PopupMetricsDp::kListPadTop +
        PopupMetricsDp::kMaxVisibleRows * PopupMetricsDp::kRowHeight +
        PopupMetricsDp::kListPadBottom);
    const int margin = dp(12);

    if (hasCaret) {
      anchorX_ = anchorPt.x - dp(16);
      anchorY_ = anchorPt.y + dp(8);
      if (anchorY_ + maxExpandedH > workArea_.bottom - margin) {
        anchorY_ = std::max<int>(workArea_.top + margin,
                                 workArea_.bottom - margin - maxExpandedH);
      }
    } else {
      anchorX_ = workArea_.left + ((workArea_.right - workArea_.left) - w) / 2;
      anchorY_ = workArea_.top + ((workArea_.bottom - workArea_.top) * 26) / 100;
    }
    anchorX_ = std::clamp<int>(anchorX_, workArea_.left + margin,
                               std::max<int>(workArea_.left + margin,
                                             workArea_.right - margin - w));
    anchorY_ = std::clamp<int>(anchorY_, workArea_.top + margin,
                               std::max<int>(workArea_.top + margin,
                                             workArea_.bottom - margin - collapsedH));

    hwnd_ = CreateWindowExW(
        WS_EX_TOPMOST | WS_EX_TOOLWINDOW,
        kPopupWindowClass,
        L"ZheGuangClipboard",
        WS_POPUP | WS_CLIPCHILDREN,
        anchorX_, anchorY_, w, collapsedH,
        nullptr, nullptr, hInstance_, this);
    if (hwnd_ == nullptr) {
      return 1;
    }

    // Refresh accurate per-monitor DPI now that the window exists.
    if (HMODULE u32 = GetModuleHandleW(L"user32.dll")) {
      using GetDpiForWindowFn = UINT(WINAPI*)(HWND);
      if (auto fn = reinterpret_cast<GetDpiForWindowFn>(GetProcAddress(u32, "GetDpiForWindow"))) {
        const UINT realDpi = fn(hwnd_);
        if (realDpi >= 96) {
          dpi_ = realDpi;
        }
      }
    }

    applyDwmStyle();
    rebuildGdiResources();
    createEditControl();
    updateWindowGeometry();

    createdTickMs_ = GetTickCount64();
    ShowWindow(hwnd_, SW_SHOW);
    SetForegroundWindow(hwnd_);
    SetFocus(editHwnd_);

    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
      TranslateMessage(&msg);
      DispatchMessageW(&msg);
    }
    return 0;
  }

 private:
  int dp(int logical) const { return MulDiv(logical, static_cast<int>(dpi_), 96); }

  void applyDwmStyle() {
    const BOOL dark = palette_.dark ? TRUE : FALSE;
    DwmSetWindowAttribute(hwnd_, kDwmAttrUseImmersiveDarkMode, &dark, sizeof(dark));
    const DWORD corner = kDwmCornerRound;
    const HRESULT cornerHr =
        DwmSetWindowAttribute(hwnd_, kDwmAttrWindowCornerPreference, &corner, sizeof(corner));
    dwmRounded_ = SUCCEEDED(cornerHr);
    const COLORREF border = palette_.border;
    DwmSetWindowAttribute(hwnd_, kDwmAttrBorderColor, &border, sizeof(border));
  }

  void cleanupGdi() {
    if (bgBrush_ != nullptr) {
      DeleteObject(bgBrush_);
      bgBrush_ = nullptr;
    }
    if (editFont_ != nullptr) {
      DeleteObject(editFont_);
      editFont_ = nullptr;
    }
    if (rowFont_ != nullptr) {
      DeleteObject(rowFont_);
      rowFont_ = nullptr;
    }
    if (metaFont_ != nullptr) {
      DeleteObject(metaFont_);
      metaFont_ = nullptr;
    }
  }

  void rebuildGdiResources() {
    cleanupGdi();
    bgBrush_ = CreateSolidBrush(palette_.bg);
    editFont_ = CreateFontW(
        -dp(15), 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
        DEFAULT_PITCH | FF_DONTCARE, L"Microsoft YaHei UI");
    rowFont_ = CreateFontW(
        -dp(14), 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
        DEFAULT_PITCH | FF_DONTCARE, L"Microsoft YaHei UI");
    metaFont_ = CreateFontW(
        -dp(11), 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
        DEFAULT_PITCH | FF_DONTCARE, L"Microsoft YaHei UI");
    if (editHwnd_ != nullptr) {
      SendMessageW(editHwnd_, WM_SETFONT, reinterpret_cast<WPARAM>(editFont_), TRUE);
    }
  }

  void createEditControl() {
    editHwnd_ = CreateWindowExW(
        0, L"EDIT", L"",
        WS_CHILD | WS_VISIBLE | ES_LEFT | ES_AUTOHSCROLL,
        0, 0, 100, dp(22),
        hwnd_,
        reinterpret_cast<HMENU>(static_cast<intptr_t>(kEditControlId)),
        hInstance_, nullptr);
    if (editHwnd_ == nullptr) {
      return;
    }
    SendMessageW(editHwnd_, WM_SETFONT, reinterpret_cast<WPARAM>(editFont_), FALSE);
    SendMessageW(editHwnd_, EM_SETLIMITTEXT, 256, 0);
    SetWindowLongPtrW(editHwnd_, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(this));
    origEditProc_ = reinterpret_cast<WNDPROC>(
        SetWindowLongPtrW(editHwnd_, GWLP_WNDPROC,
                          reinterpret_cast<LONG_PTR>(&ClipboardPopupApp::editSubclassProc)));
  }

  void layoutEditControl() {
    if (editHwnd_ == nullptr) {
      return;
    }
    const int barH = dp(PopupMetricsDp::kSearchBarHeight);
    const int editH = dp(22);
    const int editY = (barH - editH) / 2 + dp(1);
    const int left = dp(38);
    const int rightReserve = dp(68);
    const int w = std::max(dp(80), dp(PopupMetricsDp::kWindowWidth) - left - rightReserve);
    MoveWindow(editHwnd_, left, editY, w, editH, TRUE);
  }

  void updateWindowGeometry() {
    if (hwnd_ == nullptr) {
      return;
    }
    const int w = dp(PopupMetricsDp::kWindowWidth);
    const int h = dp(model_.desiredHeightDp());
    const int margin = dp(12);
    const int x = std::clamp<int>(anchorX_, workArea_.left + margin,
                                  std::max<int>(workArea_.left + margin,
                                                workArea_.right - margin - w));
    int y = anchorY_;
    if (y + h > workArea_.bottom - margin) {
      y = std::max<int>(workArea_.top + margin, workArea_.bottom - margin - h);
    }
    SetWindowPos(hwnd_, HWND_TOPMOST, x, y, w, h, SWP_NOACTIVATE);
    layoutEditControl();
    InvalidateRect(hwnd_, nullptr, FALSE);
  }

  void handleQueryEditChange() {
    if (editHwnd_ == nullptr) {
      return;
    }
    const int len = GetWindowTextLengthW(editHwnd_);
    std::wstring wide(static_cast<size_t>(std::max(0, len)) + 1, L'\0');
    if (len > 0) {
      GetWindowTextW(editHwnd_, wide.data(), len + 1);
      wide.resize(static_cast<size_t>(len));
    } else {
      wide.clear();
    }
    const std::string utf8 = wideToUtf8(wide);
    const int prevHeight = model_.desiredHeightDp();
    if (model_.onQueryChanged(utf8)) {
      hoveredIndex_ = -1;
      if (model_.desiredHeightDp() != prevHeight) {
        updateWindowGeometry();
      } else {
        InvalidateRect(hwnd_, nullptr, FALSE);
      }
    }
  }

  void handleEnter() {
    const int prevHeight = model_.desiredHeightDp();
    const EnterAction action = model_.onEnterKey();
    if (action == EnterAction::ExpandList) {
      hoveredIndex_ = -1;
      if (model_.desiredHeightDp() != prevHeight) {
        updateWindowGeometry();
      } else {
        InvalidateRect(hwnd_, nullptr, FALSE);
      }
    } else if (action == EnterAction::PasteSelected) {
      if (const auto* entry = model_.selectedEntry()) {
        pasteAndClose(*entry);
      }
    }
  }

  void handleSelectionStep(int delta) {
    const int prevHeight = model_.desiredHeightDp();
    if (model_.moveSelection(delta)) {
      hoveredIndex_ = -1;
      if (model_.desiredHeightDp() != prevHeight) {
        updateWindowGeometry();
      } else {
        InvalidateRect(hwnd_, nullptr, FALSE);
      }
    }
  }

  void handleWheelDelta(int wheelDelta) {
    if (!model_.isExpanded() || model_.filtered().empty()) {
      return;
    }
    wheelAccum_ += wheelDelta;
    const int step = WHEEL_DELTA;
    int rows = 0;
    while (wheelAccum_ >= step) {
      rows -= 1;
      wheelAccum_ -= step;
    }
    while (wheelAccum_ <= -step) {
      rows += 1;
      wheelAccum_ += step;
    }
    if (rows != 0 && model_.scrollByRows(rows)) {
      InvalidateRect(hwnd_, nullptr, FALSE);
    }
  }

  int hitTestRow(int clientX, int clientY) const {
    if (!model_.isExpanded() || model_.filtered().empty()) {
      return -1;
    }
    const int listTop = dp(PopupMetricsDp::kSearchBarHeight + PopupMetricsDp::kDividerHeight +
                           PopupMetricsDp::kListPadTop);
    const int rowH = dp(PopupMetricsDp::kRowHeight);
    const int vis = model_.visibleRowCount();
    if (clientX < dp(4) || clientX > dp(PopupMetricsDp::kWindowWidth) - dp(4)) {
      return -1;
    }
    if (clientY < listTop || clientY >= listTop + vis * rowH) {
      return -1;
    }
    const int localRow = (clientY - listTop) / rowH;
    const int idx = model_.scrollOffset() + localRow;
    if (idx < 0 || idx >= static_cast<int>(model_.filtered().size())) {
      return -1;
    }
    return idx;
  }

  void pasteAndClose(const zg::ClipboardHistoryEntry& entry) {
    if (closing_) {
      return;
    }
    closing_ = true;
    const std::string textToPaste = entry.text;
    const bool wrote = writeUtf8ToClipboard(textToPaste);

    ShowWindow(hwnd_, SW_HIDE);

    if (wrote && isTargetWindowPasteable(targetHwnd_)) {
      SetForegroundWindow(targetHwnd_);
      Sleep(45);
      sendCtrlV();
      Sleep(30);
    }

    DestroyWindow(hwnd_);
  }

  void dismiss() {
    if (closing_) {
      return;
    }
    closing_ = true;
    DestroyWindow(hwnd_);
  }

  void paintWindow(HDC hdc) {
    RECT rc{};
    GetClientRect(hwnd_, &rc);
    const int w = rc.right - rc.left;
    const int h = rc.bottom - rc.top;
    if (w <= 0 || h <= 0) {
      return;
    }

    HDC memDc = CreateCompatibleDC(hdc);
    HBITMAP bmp = CreateCompatibleBitmap(hdc, w, h);
    HGDIOBJ oldBmp = SelectObject(memDc, bmp);

    // Fill background
    FillRect(memDc, &rc, bgBrush_);

    // Draw subtle 1px border on Win10 where DWM rounded border isn't available
    if (!dwmRounded_) {
      HPEN borderPen = CreatePen(PS_SOLID, 1, palette_.border);
      HGDIOBJ oldPen = SelectObject(memDc, borderPen);
      HGDIOBJ oldBrush = SelectObject(memDc, GetStockObject(NULL_BRUSH));
      Rectangle(memDc, 0, 0, w, h);
      SelectObject(memDc, oldBrush);
      SelectObject(memDc, oldPen);
      DeleteObject(borderPen);
    }

    const int barH = dp(PopupMetricsDp::kSearchBarHeight);

    // Draw crisp minimalist magnifying glass icon on the left of the search bar
    {
      const int penW = std::max(1, dp(16) / 10);
      HPEN iconPen = CreatePen(PS_SOLID, penW, palette_.muted);
      HGDIOBJ oldPen = SelectObject(memDc, iconPen);
      HGDIOBJ oldBrush = SelectObject(memDc, GetStockObject(NULL_BRUSH));
      const int cx = dp(20);
      const int cy = barH / 2 - dp(1);
      const int r = dp(5);
      Ellipse(memDc, cx - r, cy - r, cx + r + 1, cy + r + 1);
      MoveToEx(memDc, cx + dp(4), cy + dp(4), nullptr);
      LineTo(memDc, cx + dp(8), cy + dp(8));
      SelectObject(memDc, oldBrush);
      SelectObject(memDc, oldPen);
      DeleteObject(iconPen);
    }

    // Draw subtle right-side hint / count badge in search bar
    {
      SetBkMode(memDc, TRANSPARENT);
      SetTextColor(memDc, palette_.muted);
      HGDIOBJ oldFont = SelectObject(memDc, metaFont_);
      std::wstring badge;
      const size_t total = model_.allEntries().size();
      if (!model_.isExpanded()) {
        badge = total > 0 ? (std::to_wstring(total) + L" \u6761") : L"\u7a7a";
      } else if (!model_.query().empty()) {
        badge = std::to_wstring(model_.filtered().size()) + L"/" + std::to_wstring(total);
      } else {
        badge = std::to_wstring(total) + L" \u6761";
      }
      RECT badgeRc{w - dp(66), 0, w - dp(12), barH};
      DrawTextW(memDc, badge.c_str(), static_cast<int>(badge.size()), &badgeRc,
                DT_RIGHT | DT_VCENTER | DT_SINGLELINE | DT_NOPREFIX);
      SelectObject(memDc, oldFont);
    }

    if (model_.isExpanded()) {
      // Hairline divider
      const int divH = dp(PopupMetricsDp::kDividerHeight);
      RECT divRc{dp(10), barH, w - dp(10), barH + divH};
      HBRUSH divBrush = CreateSolidBrush(palette_.divider);
      FillRect(memDc, &divRc, divBrush);
      DeleteObject(divBrush);

      const int listTop = barH + divH;
      if (model_.filtered().empty()) {
        SetBkMode(memDc, TRANSPARENT);
        SetTextColor(memDc, palette_.muted);
        HGDIOBJ oldFont = SelectObject(memDc, rowFont_);
        const wchar_t* msg = model_.allEntries().empty()
                                 ? L"\u6682\u65e0\u526a\u8d34\u677f\u8bb0\u5f55"
                                 : L"\u6ca1\u6709\u627e\u5230\u5339\u914d\u5185\u5bb9";
        RECT emptyRc{dp(14), listTop, w - dp(14), h};
        DrawTextW(memDc, msg, -1, &emptyRc,
                  DT_CENTER | DT_VCENTER | DT_SINGLELINE | DT_NOPREFIX);
        SelectObject(memDc, oldFont);
      } else {
        const int rowH = dp(PopupMetricsDp::kRowHeight);
        const int padTop = dp(PopupMetricsDp::kListPadTop);
        const int vis = model_.visibleRowCount();
        const bool showScroll =
            static_cast<int>(model_.filtered().size()) > PopupMetricsDp::kMaxVisibleRows;
        const int rightPad = showScroll ? dp(14) : dp(8);
        const int radius = dp(8);

        for (int r = 0; r < vis; ++r) {
          const int idx = model_.scrollOffset() + r;
          const auto& item = model_.filtered()[static_cast<size_t>(idx)];
          const int y0 = listTop + padTop + r * rowH;
          const int y1 = y0 + rowH;

          const bool isSelected = (idx == model_.selectedIndex());
          const bool isHovered = (idx == hoveredIndex_);
          if (isSelected || isHovered) {
            HBRUSH rowBrush = CreateSolidBrush(
                isSelected ? palette_.rowSelectedBg : palette_.rowHoverBg);
            HPEN nullPen = static_cast<HPEN>(GetStockObject(NULL_PEN));
            HGDIOBJ oldPen = SelectObject(memDc, nullPen);
            HGDIOBJ oldBrush = SelectObject(memDc, rowBrush);
            RoundRect(memDc, dp(6), y0 + dp(2), w - rightPad + dp(2), y1 - dp(2),
                      radius, radius);
            SelectObject(memDc, oldBrush);
            SelectObject(memDc, oldPen);
            DeleteObject(rowBrush);
          }

          // Right-side compact metadata ("云 · 14:20" or "14:20")
          std::string metaUtf8;
          if (item.fromCloud) {
            metaUtf8 = "\xE4\xBA\x91";  // 云
          }
          const std::string timeStr = zg::clipboard_ui::formatShortLocalTime(item.timeMs, nowMs_);
          if (!timeStr.empty()) {
            if (!metaUtf8.empty()) {
              metaUtf8 += " ";
            }
            metaUtf8 += timeStr;
          }
          const std::wstring metaWide = utf8ToWide(metaUtf8);
          int metaWidth = 0;
          if (!metaWide.empty()) {
            HGDIOBJ oldFont = SelectObject(memDc, metaFont_);
            SIZE sz{};
            GetTextExtentPoint32W(memDc, metaWide.c_str(), static_cast<int>(metaWide.size()), &sz);
            metaWidth = sz.cx + dp(10);
            SetBkMode(memDc, TRANSPARENT);
            SetTextColor(memDc, item.fromCloud ? palette_.accent : palette_.muted);
            RECT metaRc{w - rightPad - dp(6) - sz.cx, y0, w - rightPad - dp(6), y1};
            DrawTextW(memDc, metaWide.c_str(), static_cast<int>(metaWide.size()), &metaRc,
                      DT_RIGHT | DT_VCENTER | DT_SINGLELINE | DT_NOPREFIX);
            SelectObject(memDc, oldFont);
          }

          // Single-line text preview
          const std::wstring previewWide =
              utf8ToWide(zg::clipboard_ui::collapsePreviewUtf8(item.text, 96));
          HGDIOBJ oldFont = SelectObject(memDc, rowFont_);
          SetBkMode(memDc, TRANSPARENT);
          SetTextColor(memDc, palette_.text);
          RECT textRc{dp(14), y0, w - rightPad - dp(8) - metaWidth, y1};
          DrawTextW(memDc, previewWide.c_str(), static_cast<int>(previewWide.size()), &textRc,
                    DT_LEFT | DT_VCENTER | DT_SINGLELINE | DT_END_ELLIPSIS | DT_NOPREFIX);
          SelectObject(memDc, oldFont);
        }

        // Thin rounded scrollbar thumb when scrollable
        if (showScroll) {
          const int total = static_cast<int>(model_.filtered().size());
          const int trackTop = listTop + padTop + dp(4);
          const int trackH = vis * rowH - dp(8);
          const int thumbH = std::max(dp(20), (trackH * vis) / total);
          const int maxOff = std::max(1, model_.maxScrollOffset());
          const int thumbY = trackTop + ((trackH - thumbH) * model_.scrollOffset()) / maxOff;
          const int thumbW = std::max(3, dp(3));
          const int thumbX = w - dp(7);
          HBRUSH thumbBrush = CreateSolidBrush(palette_.scrollThumb);
          HPEN nullPen = static_cast<HPEN>(GetStockObject(NULL_PEN));
          HGDIOBJ oldPen = SelectObject(memDc, nullPen);
          HGDIOBJ oldBrush = SelectObject(memDc, thumbBrush);
          RoundRect(memDc, thumbX, thumbY, thumbX + thumbW, thumbY + thumbH, thumbW, thumbW);
          SelectObject(memDc, oldBrush);
          SelectObject(memDc, oldPen);
          DeleteObject(thumbBrush);
        }
      }
    }

    BitBlt(hdc, 0, 0, w, h, memDc, 0, 0, SRCCOPY);
    SelectObject(memDc, oldBmp);
    DeleteObject(bmp);
    DeleteDC(memDc);
  }

  static LRESULT CALLBACK editSubclassProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    auto* self = reinterpret_cast<ClipboardPopupApp*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    if (self == nullptr || self->origEditProc_ == nullptr) {
      return DefWindowProcW(hwnd, msg, wp, lp);
    }
    switch (msg) {
      case WM_KEYDOWN:
        switch (wp) {
          case VK_ESCAPE:
            self->dismiss();
            return 0;
          case VK_RETURN:
            self->handleEnter();
            return 0;
          case VK_DOWN:
            self->handleSelectionStep(+1);
            return 0;
          case VK_UP:
            self->handleSelectionStep(-1);
            return 0;
          case VK_NEXT:
            self->handleSelectionStep(+PopupMetricsDp::kMaxVisibleRows);
            return 0;
          case VK_PRIOR:
            self->handleSelectionStep(-PopupMetricsDp::kMaxVisibleRows);
            return 0;
          default:
            break;
        }
        break;
      case WM_CHAR:
        if (wp == L'\r' || wp == 0x1B) {
          return 0;  // Suppress default Win32 EDIT error beep on Enter/Esc
        }
        break;
      case WM_MOUSEWHEEL:
        self->handleWheelDelta(GET_WHEEL_DELTA_WPARAM(wp));
        return 0;
      case WM_PAINT: {
        const LRESULT res = CallWindowProcW(self->origEditProc_, hwnd, msg, wp, lp);
        if (GetWindowTextLengthW(hwnd) == 0) {
          HDC dc = GetDC(hwnd);
          if (dc != nullptr) {
            RECT rc{};
            GetClientRect(hwnd, &rc);
            rc.left += self->dp(2);
            HGDIOBJ oldFont = SelectObject(dc, self->editFont_);
            SetBkMode(dc, TRANSPARENT);
            SetTextColor(dc, self->palette_.muted);
            const wchar_t* hint =
                L"\u641c\u7d22\u526a\u8d34\u677f\u2026\uff08\u56de\u8f66\u5c55\u5f00\uff09";
            DrawTextW(dc, hint, -1, &rc,
                      DT_LEFT | DT_VCENTER | DT_SINGLELINE | DT_END_ELLIPSIS | DT_NOPREFIX);
            SelectObject(dc, oldFont);
            ReleaseDC(hwnd, dc);
          }
        }
        return res;
      }
      default:
        break;
    }
    return CallWindowProcW(self->origEditProc_, hwnd, msg, wp, lp);
  }

  static LRESULT CALLBACK wndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    if (msg == WM_NCCREATE) {
      const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
      SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(cs->lpCreateParams));
      return TRUE;
    }
    auto* self = reinterpret_cast<ClipboardPopupApp*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    if (self == nullptr) {
      return DefWindowProcW(hwnd, msg, wp, lp);
    }
    return self->handleMessage(hwnd, msg, wp, lp);
  }

  LRESULT handleMessage(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    switch (msg) {
      case WM_ERASEBKGND:
        return 1;
      case WM_PAINT: {
        PAINTSTRUCT ps{};
        HDC hdc = BeginPaint(hwnd, &ps);
        paintWindow(hdc);
        EndPaint(hwnd, &ps);
        return 0;
      }
      case WM_CTLCOLOREDIT: {
        HDC editDc = reinterpret_cast<HDC>(wp);
        SetTextColor(editDc, palette_.text);
        SetBkColor(editDc, palette_.bg);
        return reinterpret_cast<LRESULT>(bgBrush_);
      }
      case WM_COMMAND:
        if (LOWORD(wp) == kEditControlId && HIWORD(wp) == EN_CHANGE) {
          handleQueryEditChange();
          return 0;
        }
        break;
      case WM_MOUSEWHEEL:
        handleWheelDelta(GET_WHEEL_DELTA_WPARAM(wp));
        return 0;
      case WM_MOUSEMOVE: {
        if (!trackingMouse_) {
          TRACKMOUSEEVENT tme{};
          tme.cbSize = sizeof(tme);
          tme.dwFlags = TME_LEAVE;
          tme.hwndTrack = hwnd;
          TrackMouseEvent(&tme);
          trackingMouse_ = true;
        }
        const int hit = hitTestRow(GET_X_LPARAM(lp), GET_Y_LPARAM(lp));
        bool dirty = false;
        if (hit != hoveredIndex_) {
          hoveredIndex_ = hit;
          dirty = true;
        }
        if (hit >= 0 && model_.setSelectedIndex(hit)) {
          dirty = true;
        }
        if (dirty) {
          InvalidateRect(hwnd, nullptr, FALSE);
        }
        return 0;
      }
      case WM_MOUSELEAVE:
        trackingMouse_ = false;
        if (hoveredIndex_ != -1) {
          hoveredIndex_ = -1;
          InvalidateRect(hwnd, nullptr, FALSE);
        }
        return 0;
      case WM_SETCURSOR:
        if (LOWORD(lp) == HTCLIENT) {
          POINT pt{};
          GetCursorPos(&pt);
          ScreenToClient(hwnd, &pt);
          if (hitTestRow(pt.x, pt.y) >= 0) {
            SetCursor(LoadCursorW(nullptr, IDC_HAND));
            return TRUE;
          }
        }
        break;
      case WM_LBUTTONUP: {
        const int hit = hitTestRow(GET_X_LPARAM(lp), GET_Y_LPARAM(lp));
        if (hit >= 0 && hit < static_cast<int>(model_.filtered().size())) {
          pasteAndClose(model_.filtered()[static_cast<size_t>(hit)]);
        } else if (editHwnd_ != nullptr) {
          SetFocus(editHwnd_);
        }
        return 0;
      }
      case WM_ACTIVATE: {
        if (LOWORD(wp) == WA_INACTIVE && !closing_) {
          const ULONGLONG elapsed = GetTickCount64() - createdTickMs_;
          if (elapsed >= kActivateGraceMs) {
            HWND nextHwnd = reinterpret_cast<HWND>(lp);
            DWORD nextPid = 0;
            if (nextHwnd != nullptr) {
              GetWindowThreadProcessId(nextHwnd, &nextPid);
            }
            if (nextPid != GetCurrentProcessId()) {
              dismiss();
            }
          }
        }
        return 0;
      }
      case WM_DPICHANGED: {
        dpi_ = HIWORD(wp);
        rebuildGdiResources();
        updateWindowGeometry();
        return 0;
      }
      case WM_CLOSE:
        dismiss();
        return 0;
      case WM_DESTROY:
        PostQuitMessage(0);
        return 0;
      default:
        break;
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
  }

  HINSTANCE hInstance_ = nullptr;
  HWND targetHwnd_ = nullptr;
  HWND hwnd_ = nullptr;
  HWND editHwnd_ = nullptr;
  WNDPROC origEditProc_ = nullptr;
  PopupPalette palette_;
  ClipboardPopupModel model_;
  int64_t nowMs_ = 0;
  UINT dpi_ = 96;
  RECT workArea_{0, 0, 1920, 1080};
  int anchorX_ = 100;
  int anchorY_ = 100;
  bool dwmRounded_ = false;
  bool trackingMouse_ = false;
  bool closing_ = false;
  int hoveredIndex_ = -1;
  int wheelAccum_ = 0;
  ULONGLONG createdTickMs_ = 0;
  HBRUSH bgBrush_ = nullptr;
  HFONT editFont_ = nullptr;
  HFONT rowFont_ = nullptr;
  HFONT metaFont_ = nullptr;
};

}  // namespace

int WINAPI WinMain(HINSTANCE hInstance, HINSTANCE, LPSTR, int) {
  SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);

  int argc = 0;
  LPWSTR* argv = CommandLineToArgvW(GetCommandLineW(), &argc);
  HWND targetHwnd = nullptr;
  std::wstring homeOverride;

  if (argv != nullptr) {
    for (int i = 1; i < argc; ++i) {
      const std::wstring arg = argv[i];
      if (arg == L"--home" && i + 1 < argc) {
        homeOverride = argv[++i];
      } else if (arg == L"--target" && i + 1 < argc) {
        uintptr_t raw = 0;
        if (zg::clipboard_ui::parseTargetHwndValue(argv[++i], raw)) {
          targetHwnd = reinterpret_cast<HWND>(raw);
        }
      }
    }
    LocalFree(argv);
  }

  if (!homeOverride.empty()) {
    SetEnvironmentVariableW(L"ZHEGUANG_HOME", homeOverride.c_str());
  }

  // Toggle behavior: if a popup is already open, close it and exit cleanly.
  if (HWND existing = FindWindowW(kPopupWindowClass, nullptr)) {
    PostMessageW(existing, WM_CLOSE, 0, 0);
    return 0;
  }

  if (targetHwnd == nullptr) {
    targetHwnd = GetForegroundWindow();
  }

  ClipboardPopupApp app(hInstance, targetHwnd);
  return app.run();
}
