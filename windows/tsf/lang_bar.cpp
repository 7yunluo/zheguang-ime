// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "lang_bar.h"
#include "text_service.h"
#include "tsf_guids.h"

#include <ctffunc.h>
#include <olectl.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <cwchar>
#include <vector>

namespace zg::tsf {

namespace {

bool isSystemTaskbarLightTheme() {
  DWORD value = 0;
  DWORD size = sizeof(value);
  const LSTATUS rc = RegGetValueW(
      HKEY_CURRENT_USER,
      L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
      L"SystemUsesLightTheme", RRF_RT_REG_DWORD, nullptr, &value, &size);
  return rc == ERROR_SUCCESS && value != 0;
}

HICON createGlyphIcon(const wchar_t* glyph, int size, bool lightTaskbar) {
  const int ssSize = size * 2;

  BITMAPINFO ssBmi{};
  ssBmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  ssBmi.bmiHeader.biWidth = ssSize;
  ssBmi.bmiHeader.biHeight = -ssSize;
  ssBmi.bmiHeader.biPlanes = 1;
  ssBmi.bmiHeader.biBitCount = 32;
  ssBmi.bmiHeader.biCompression = BI_RGB;

  BITMAPINFO outBmi{};
  outBmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  outBmi.bmiHeader.biWidth = size;
  outBmi.bmiHeader.biHeight = -size;
  outBmi.bmiHeader.biPlanes = 1;
  outBmi.bmiHeader.biBitCount = 32;
  outBmi.bmiHeader.biCompression = BI_RGB;

  void* ssBits = nullptr;
  void* outBits = nullptr;
  HDC screenDc = GetDC(nullptr);
  HDC memDc = CreateCompatibleDC(screenDc);
  HBITMAP ssBmp = CreateDIBSection(memDc, &ssBmi, DIB_RGB_COLORS, &ssBits, nullptr, 0);
  HBITMAP outBmp = CreateDIBSection(memDc, &outBmi, DIB_RGB_COLORS, &outBits, nullptr, 0);
  if (!ssBmp || !ssBits || !outBmp || !outBits) {
    if (ssBmp) DeleteObject(ssBmp);
    if (outBmp) DeleteObject(outBmp);
    DeleteDC(memDc);
    ReleaseDC(nullptr, screenDc);
    return nullptr;
  }

  std::memset(ssBits, 0, static_cast<size_t>(ssSize) * static_cast<size_t>(ssSize) * 4u);
  HGDIOBJ oldBmp = SelectObject(memDc, ssBmp);

  // Render crisp 2x supersampled grayscale text onto a black surface so pixel luminance
  // directly yields smooth alpha coverage for a transparent native-style 中/英 indicator.
  const int fontPx = -std::max(24, (ssSize * 88) / 100);
  HFONT font = CreateFontW(fontPx, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
                           DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
                           ANTIALIASED_QUALITY, DEFAULT_PITCH | FF_SWISS,
                           L"Microsoft YaHei UI");
  HGDIOBJ oldFont = SelectObject(memDc, font);
  SetBkMode(memDc, TRANSPARENT);
  SetTextColor(memDc, RGB(255, 255, 255));
  RECT rc{0, 0, ssSize, ssSize};
  DrawTextW(memDc, glyph, -1, &rc, DT_CENTER | DT_VCENTER | DT_SINGLELINE | DT_NOPREFIX);
  SelectObject(memDc, oldFont);
  DeleteObject(font);
  GdiFlush();

  const uint32_t fgR = lightTaskbar ? 24u : 255u;
  const uint32_t fgG = lightTaskbar ? 24u : 255u;
  const uint32_t fgB = lightTaskbar ? 24u : 255u;

  const auto* src = static_cast<const uint32_t*>(ssBits);
  auto* dst = static_cast<uint32_t*>(outBits);
  for (int y = 0; y < size; ++y) {
    const int sy = y * 2;
    for (int x = 0; x < size; ++x) {
      const int sx = x * 2;
      const uint32_t c00 = (src[sy * ssSize + sx] >> 16) & 0xFFu;
      const uint32_t c01 = (src[sy * ssSize + sx + 1] >> 16) & 0xFFu;
      const uint32_t c10 = (src[(sy + 1) * ssSize + sx] >> 16) & 0xFFu;
      const uint32_t c11 = (src[(sy + 1) * ssSize + sx + 1] >> 16) & 0xFFu;
      const uint32_t alpha = (c00 + c01 + c10 + c11 + 2u) / 4u;
      const uint32_t r = (fgR * alpha + 127u) / 255u;
      const uint32_t g = (fgG * alpha + 127u) / 255u;
      const uint32_t b = (fgB * alpha + 127u) / 255u;
      dst[y * size + x] = (alpha << 24) | (r << 16) | (g << 8) | b;
    }
  }

  SelectObject(memDc, oldBmp);
  DeleteObject(ssBmp);
  DeleteDC(memDc);
  ReleaseDC(nullptr, screenDc);

  const size_t maskStride = static_cast<size_t>(((size + 15) / 16) * 2);
  std::vector<uint8_t> maskBits(maskStride * static_cast<size_t>(size), 0u);
  HBITMAP maskBmp = CreateBitmap(size, size, 1, 1, maskBits.data());
  ICONINFO ii{};
  ii.fIcon = TRUE;
  ii.hbmMask = maskBmp;
  ii.hbmColor = outBmp;
  HICON hIcon = CreateIconIndirect(&ii);
  DeleteObject(maskBmp);
  DeleteObject(outBmp);
  return hIcon;
}

}  // namespace

LangBarButton::LangBarButton(TextService* owner) : owner_(owner) { dllAddRef(); }

LangBarButton::~LangBarButton() {
  clearIconCache();
  if (sink_) {
    sink_->Release();
    sink_ = nullptr;
  }
  dllRelease();
}

void LangBarButton::clearIconCache() {
  if (cachedCnIcon_ != nullptr) {
    DestroyIcon(cachedCnIcon_);
    cachedCnIcon_ = nullptr;
  }
  if (cachedEnIcon_ != nullptr) {
    DestroyIcon(cachedEnIcon_);
    cachedEnIcon_ = nullptr;
  }
}

void LangBarButton::detachOwner() { owner_ = nullptr; }

void LangBarButton::setAsciiMode(bool asciiMode, bool notifySink) {
  const bool changed = (asciiMode_ != asciiMode);
  asciiMode_ = asciiMode;
  if (notifySink && sink_ && changed) {
    sink_->OnUpdate(TF_LBI_TEXT | TF_LBI_ICON | TF_LBI_TOOLTIP | TF_LBI_STATUS);
  }
}

IFACEMETHODIMP LangBarButton::QueryInterface(REFIID riid, void** ppvObj) {
  if (!ppvObj) return E_INVALIDARG;
  *ppvObj = nullptr;
  if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, IID_ITfLangBarItem) ||
      IsEqualIID(riid, IID_ITfLangBarItemButton)) {
    *ppvObj = static_cast<ITfLangBarItemButton*>(this);
    AddRef();
    return S_OK;
  }
  if (IsEqualIID(riid, IID_ITfSource)) {
    *ppvObj = static_cast<ITfSource*>(this);
    AddRef();
    return S_OK;
  }
  return E_NOINTERFACE;
}

IFACEMETHODIMP_(ULONG) LangBarButton::AddRef() {
  return static_cast<ULONG>(refCount_.fetch_add(1, std::memory_order_relaxed) + 1);
}

IFACEMETHODIMP_(ULONG) LangBarButton::Release() {
  const long next = refCount_.fetch_sub(1, std::memory_order_acq_rel) - 1;
  if (next == 0) {
    delete this;
  }
  return static_cast<ULONG>(next);
}

IFACEMETHODIMP LangBarButton::GetInfo(TF_LANGBARITEMINFO* pInfo) {
  if (!pInfo) return E_INVALIDARG;
  std::memset(pInfo, 0, sizeof(*pInfo));
  pInfo->clsidService = CLSID_ZheGuangTextService;
  pInfo->guidItem = GUID_LBI_INPUTMODE;
  pInfo->dwStyle = TF_LBI_STYLE_BTN_BUTTON | TF_LBI_STYLE_SHOWNINTRAY;
  pInfo->ulSort = 0;
  wcscpy_s(pInfo->szDescription, L"\u4e2d/\u82f1");  // 中/英
  return S_OK;
}

IFACEMETHODIMP LangBarButton::GetStatus(DWORD* pdwStatus) {
  if (!pdwStatus) return E_INVALIDARG;
  *pdwStatus = status_;
  return S_OK;
}

IFACEMETHODIMP LangBarButton::Show(BOOL fShow) {
  if (fShow) {
    status_ &= ~TF_LBI_STATUS_HIDDEN;
  } else {
    status_ |= TF_LBI_STATUS_HIDDEN;
  }
  if (sink_) {
    sink_->OnUpdate(TF_LBI_STATUS);
  }
  return S_OK;
}

IFACEMETHODIMP LangBarButton::GetTooltipString(BSTR* pbstrToolTip) {
  if (!pbstrToolTip) return E_INVALIDARG;
  const wchar_t* tip = asciiMode_
                           ? L"\u6662\u73d6\u8f93\u5165\u6cd5 - \u82f1\u6587"
                           : L"\u6662\u73d6\u8f93\u5165\u6cd5 - \u4e2d\u6587";
  *pbstrToolTip = SysAllocString(tip);
  return *pbstrToolTip ? S_OK : E_OUTOFMEMORY;
}

IFACEMETHODIMP LangBarButton::OnClick(TfLBIClick click, POINT /*pt*/,
                                    const RECT* /*prcArea*/) {
  if (click == TF_LBI_CLK_LEFT && owner_) {
    owner_->toggleAsciiModeFromLangBar();
  }
  return S_OK;
}

IFACEMETHODIMP LangBarButton::InitMenu(ITfMenu* /*pMenu*/) { return E_NOTIMPL; }

IFACEMETHODIMP LangBarButton::OnMenuSelect(UINT /*wID*/) { return E_NOTIMPL; }

IFACEMETHODIMP LangBarButton::GetIcon(HICON* phIcon) {
  if (!phIcon) return E_INVALIDARG;
  const int size = std::max(16, GetSystemMetrics(SM_CXSMICON));
  const ULONGLONG now = GetTickCount64();
  bool lightTaskbar = cachedLightTaskbar_;
  if (lastThemeCheckMs_ == 0 || (now - lastThemeCheckMs_) >= 2000u) {
    lightTaskbar = isSystemTaskbarLightTheme();
    lastThemeCheckMs_ = now;
  }
  if (size != cachedIconSize_ || lightTaskbar != cachedLightTaskbar_) {
    clearIconCache();
    cachedIconSize_ = size;
    cachedLightTaskbar_ = lightTaskbar;
  }
  // Always display 中 / 英 glyphs instead of the app icon to avoid duplicating the IME/tray icons.
  HICON& slot = asciiMode_ ? cachedEnIcon_ : cachedCnIcon_;
  if (slot == nullptr) {
    const wchar_t* glyph = asciiMode_ ? L"\u82f1" : L"\u4e2d";
    slot = createGlyphIcon(glyph, size, lightTaskbar);
  }
  if (slot == nullptr) {
    *phIcon = nullptr;
    return E_FAIL;
  }
  *phIcon = CopyIcon(slot);
  return *phIcon ? S_OK : E_FAIL;
}

IFACEMETHODIMP LangBarButton::GetText(BSTR* pbstrText) {
  if (!pbstrText) return E_INVALIDARG;
  *pbstrText = SysAllocString(asciiMode_ ? L"\u82f1" : L"\u4e2d");
  return *pbstrText ? S_OK : E_OUTOFMEMORY;
}

IFACEMETHODIMP LangBarButton::AdviseSink(REFIID riid, IUnknown* punk, DWORD* pdwCookie) {
  if (!punk || !pdwCookie) return E_INVALIDARG;
  *pdwCookie = 0;
  if (!IsEqualIID(riid, IID_ITfLangBarItemSink)) {
    return CONNECT_E_CANNOTCONNECT;
  }
  if (sink_) {
    return CONNECT_E_ADVISELIMIT;
  }
  const HRESULT hr = punk->QueryInterface(IID_PPV_ARGS(&sink_));
  if (FAILED(hr)) return hr;
  *pdwCookie = 1;
  return S_OK;
}

IFACEMETHODIMP LangBarButton::UnadviseSink(DWORD dwCookie) {
  if (dwCookie != 1 || !sink_) {
    return CONNECT_E_NOCONNECTION;
  }
  sink_->Release();
  sink_ = nullptr;
  return S_OK;
}

}  // namespace zg::tsf
