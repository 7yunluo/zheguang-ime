// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// ZheGuangSetup.exe entry point:
//   - /S (silent): headless elevated install/upgrade to %ProgramFiles%\ZheGuang (or /D=<dir>)
//   - interactive: Per-Monitor V2 DPI Win32 + Direct2D/DirectWrite M3 setup wizard
//     (renders labels, checkboxes, buttons, and progress bar in Direct2D/DirectWrite so
//      Light and Dark modes have crisp, high-contrast typography on every Windows 10/11 build).

#include "installer_ops.h"

#ifdef ZG_HAS_SKIN_TOKENS
#include "skin_tokens.h"
#endif

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <windowsx.h>
#include <d2d1.h>
#include <dwrite.h>
#include <dwmapi.h>
#include <shobjidl.h>

#include "../common/zheguang_res.h"

#include <algorithm>
#include <cstdio>
#include <memory>
#include <string>
#include <thread>
#include <vector>

namespace {

constexpr UINT WM_APP_PROGRESS = WM_APP + 10;
constexpr UINT WM_APP_DONE = WM_APP + 11;

constexpr int kIdPathEdit = 101;

// Interactive hit regions rendered in Direct2D.
enum class HitPart {
  None = 0,
  MinBtn,
  CloseBtn,
  BrowseBtn,
  AutostartChk,
  InstallBtn,
  CancelBtn,
  LaunchSettingsChk,
  FinishBtn,
};

struct WizardPalette {
  bool dark = false;
  uint32_t surface = 0xFFFBF8FDu;
  uint32_t surfaceContainer = 0xFFF0EDF4u;
  uint32_t surfaceContainerHigh = 0xFFEAE7EEu;
  uint32_t primary = 0xFF4285F4u;
  uint32_t onPrimary = 0xFFFFFFFFu;
  uint32_t primaryContainer = 0xFFD8E2FFu;
  uint32_t onPrimaryContainer = 0xFF001A41u;
  uint32_t onSurface = 0xFF1B1B1Fu;
  uint32_t onSurfaceVariant = 0xFF44464Fu;
  uint32_t outline = 0xFF757780u;
  uint32_t outlineVariant = 0xFFC5C6D0u;
  uint32_t error = 0xFFBA1A1Au;
};

bool querySystemDarkMode() {
  HKEY key = nullptr;
  if (RegOpenKeyExW(
          HKEY_CURRENT_USER,
          L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
          0, KEY_QUERY_VALUE, &key) != ERROR_SUCCESS) {
    return false;
  }
  DWORD val = 1;
  DWORD size = sizeof(val);
  DWORD type = 0;
  const LSTATUS rc =
      RegQueryValueExW(key, L"AppsUseLightTheme", nullptr, &type,
                       reinterpret_cast<BYTE*>(&val), &size);
  RegCloseKey(key);
  return rc == ERROR_SUCCESS && type == REG_DWORD && val == 0;
}

WizardPalette buildWizardPalette() {
  WizardPalette pal;
  pal.dark = querySystemDarkMode();
#ifdef ZG_HAS_SKIN_TOKENS
  const zg::MaterialScheme s = zg::MaterialSchemes::tonalSpot(0xFF4285F4u, pal.dark);
  pal.surface = s.surface;
  pal.surfaceContainer = s.surfaceContainerLow;
  pal.surfaceContainerHigh = s.surfaceContainerHigh;
  pal.primary = s.primary;
  pal.onPrimary = s.onPrimary;
  pal.primaryContainer = s.primaryContainer;
  pal.onPrimaryContainer = s.onPrimaryContainer;
  pal.onSurface = s.onSurface;
  pal.onSurfaceVariant = s.onSurfaceVariant;
  pal.outline = s.outline;
  pal.outlineVariant = s.outlineVariant;
  pal.error = pal.dark ? 0xFFFFB4ABu : 0xFFBA1A1Au;
#else
  if (pal.dark) {
    pal.surface = 0xFF131318u;
    pal.surfaceContainer = 0xFF1F1F25u;
    pal.surfaceContainerHigh = 0xFF292930u;
    pal.primary = 0xFFAEC6FFu;
    pal.onPrimary = 0xFF112F60u;
    pal.primaryContainer = 0xFF284777u;
    pal.onPrimaryContainer = 0xFFD8E2FFu;
    pal.onSurface = 0xFFE4E1E9u;
    pal.onSurfaceVariant = 0xFFC5C6D0u;
    pal.outline = 0xFF8F909Au;
    pal.outlineVariant = 0xFF44464Fu;
    pal.error = 0xFFFFB4ABu;
  }
#endif
  return pal;
}

COLORREF argbToColorRef(uint32_t argb) {
  return RGB((argb >> 16) & 0xFFu, (argb >> 8) & 0xFFu, argb & 0xFFu);
}

D2D1_COLOR_F argbToD2d(uint32_t argb, float alphaOverride = -1.0f) {
  const float a = alphaOverride >= 0.0f
                      ? alphaOverride
                      : static_cast<float>((argb >> 24) & 0xFFu) / 255.0f;
  return D2D1::ColorF(static_cast<float>((argb >> 16) & 0xFFu) / 255.0f,
                      static_cast<float>((argb >> 8) & 0xFFu) / 255.0f,
                      static_cast<float>(argb & 0xFFu) / 255.0f, a);
}

bool ptInRect(const D2D1_RECT_F& r, float x, float y) {
  return x >= r.left && x < r.right && y >= r.top && y < r.bottom;
}

struct DonePayload {
  bool ok = false;
  bool rebootRecommended = false;
  std::wstring installDir;
  std::string errUtf8;
};

class SetupWizardWindow {
 public:
  SetupWizardWindow(HINSTANCE hInst, zg::installer::SetupOptions opts, std::wstring setupExe)
      : hInst_(hInst), opts_(std::move(opts)), setupExe_(std::move(setupExe)) {
    palette_ = buildWizardPalette();
    autostartChecked_ = opts_.autostart;
    statusText_ = L"\u6b63\u5728\u51c6\u5907\u5b89\u88c5...";
  }

  ~SetupWizardWindow() {
    if (workerThread_.joinable()) {
      workerThread_.join();
    }
    releaseD2dResources();
    if (dwriteFactory_) {
      dwriteFactory_->Release();
      dwriteFactory_ = nullptr;
    }
    if (d2dFactory_) {
      d2dFactory_->Release();
      d2dFactory_ = nullptr;
    }
    if (editBrush_) DeleteObject(editBrush_);
    if (uiFont_) DeleteObject(uiFont_);
  }

  int run() {
    D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, &d2dFactory_);
    DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
                        reinterpret_cast<IUnknown**>(&dwriteFactory_));

    editBrush_ = CreateSolidBrush(argbToColorRef(palette_.surfaceContainerHigh));

    HICON hIconLarge = static_cast<HICON>(LoadImageW(
        hInst_, MAKEINTRESOURCEW(IDI_ZHEGUANG_APP), IMAGE_ICON,
        GetSystemMetrics(SM_CXICON), GetSystemMetrics(SM_CYICON), LR_SHARED));
    HICON hIconSmall = static_cast<HICON>(LoadImageW(
        hInst_, MAKEINTRESOURCEW(IDI_ZHEGUANG_APP), IMAGE_ICON,
        GetSystemMetrics(SM_CXSMICON), GetSystemMetrics(SM_CYSMICON), LR_SHARED));
    if (!hIconLarge) hIconLarge = LoadIconW(nullptr, IDI_APPLICATION);
    if (!hIconSmall) hIconSmall = hIconLarge;

    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = wndProc;
    wc.hInstance = hInst_;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.hIcon = hIconLarge;
    wc.hIconSm = hIconSmall;
    wc.lpszClassName = L"ZheGuangSetupWizardWnd";
    if (!RegisterClassExW(&wc)) {
      return 1;
    }

    const UINT sysDpi = GetDpiForSystem();
    dpi_ = sysDpi ? sysDpi : 96;
    const int winW = scale(540);
    const int winH = scale(366);
    RECT workArea{};
    SystemParametersInfoW(SPI_GETWORKAREA, 0, &workArea, 0);
    const int posX = workArea.left + ((workArea.right - workArea.left) - winW) / 2;
    const int posY = workArea.top + ((workArea.bottom - workArea.top) - winH) / 2;

    hwnd_ = CreateWindowExW(
        0, wc.lpszClassName,
        L"\u6662\u73d6\u8f93\u5165\u6cd5\u5b89\u88c5\u7a0b\u5e8f",
        WS_POPUP | WS_MINIMIZEBOX | WS_SYSMENU | WS_CLIPCHILDREN,
        posX, posY, winW, winH, nullptr, nullptr, hInst_, this);
    if (!hwnd_) {
      return 1;
    }

    applyDwmTheme();
    applyWindowRounding();
    SetWindowPos(hwnd_, nullptr, 0, 0, 0, 0,
                 SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE);

    ShowWindow(hwnd_, SW_SHOW);
    RedrawWindow(hwnd_, nullptr, nullptr, RDW_INVALIDATE | RDW_ALLCHILDREN | RDW_UPDATENOW);

    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
      TranslateMessage(&msg);
      DispatchMessageW(&msg);
    }
    return exitCode_;
  }

 private:
  enum class Page { Options, Installing, Finished };

  static constexpr float kHeaderH = 92.0f;

  int scale(int dp) const { return MulDiv(dp, static_cast<int>(dpi_), 96); }
  int dipToPx(float dip) const {
    return static_cast<int>(dip * static_cast<float>(dpi_) / 96.0f + 0.5f);
  }

  void applyDwmTheme() {
    if (!hwnd_) return;
    const BOOL darkAttr = palette_.dark ? TRUE : FALSE;
    DwmSetWindowAttribute(hwnd_, 20 /* DWMWA_USE_IMMERSIVE_DARK_MODE */, &darkAttr,
                          sizeof(darkAttr));
    const DWORD cornerPref = 2;
    const HRESULT cornerHr =
        DwmSetWindowAttribute(hwnd_, 33 /* DWMWA_WINDOW_CORNER_PREFERENCE */, &cornerPref,
                              sizeof(cornerPref));
    dwmRounded_ = SUCCEEDED(cornerHr);
    if (dwmRounded_) {
      const COLORREF borderCol = argbToColorRef(palette_.outlineVariant);
      DwmSetWindowAttribute(hwnd_, 34 /* DWMWA_BORDER_COLOR */, &borderCol, sizeof(borderCol));
    }
  }

  void refreshTheme() {
    palette_ = buildWizardPalette();
    if (editBrush_) {
      DeleteObject(editBrush_);
    }
    editBrush_ = CreateSolidBrush(argbToColorRef(palette_.surfaceContainerHigh));
    applyDwmTheme();
    if (pathEdit_) {
      InvalidateRect(pathEdit_, nullptr, TRUE);
    }
    InvalidateRect(hwnd_, nullptr, TRUE);
  }

  void rebuildUiFont() {
    if (uiFont_) {
      DeleteObject(uiFont_);
      uiFont_ = nullptr;
    }
    LOGFONTW lf{};
    lf.lfHeight = -MulDiv(10, static_cast<int>(dpi_), 72);
    lf.lfWeight = FW_NORMAL;
    lf.lfQuality = CLEARTYPE_QUALITY;
    wcscpy_s(lf.lfFaceName, L"Microsoft YaHei UI");
    uiFont_ = CreateFontIndirectW(&lf);
  }

  void createControls() {
    const UINT d = GetDpiForWindow(hwnd_);
    dpi_ = d ? d : 96;
    rebuildUiFont();

    // Borderless Win32 EDIT sits inside a Direct2D rounded input container so Light/Dark
    // text and background colors are 100% controlled via WM_CTLCOLOREDIT.
    pathEdit_ = CreateWindowExW(
        0, L"EDIT", opts_.installDir.c_str(),
        WS_CHILD | WS_TABSTOP | ES_AUTOHSCROLL,
        0, 0, 0, 0, hwnd_,
        reinterpret_cast<HMENU>(static_cast<INT_PTR>(kIdPathEdit)), hInst_, nullptr);
    if (pathEdit_ && uiFont_) {
      SendMessageW(pathEdit_, WM_SETFONT, reinterpret_cast<WPARAM>(uiFont_), TRUE);
    }

    layoutControls();
    switchPage(Page::Options);
  }

  void getClientDip(float& dipW, float& dipH) const {
    RECT rc{};
    GetClientRect(hwnd_, &rc);
    dipW = static_cast<float>(rc.right - rc.left) * 96.0f / static_cast<float>(dpi_);
    dipH = static_cast<float>(rc.bottom - rc.top) * 96.0f / static_cast<float>(dpi_);
  }

  D2D1_RECT_F closeBtnRect(float dipW) const {
    return D2D1::RectF(dipW - 42.0f, 10.0f, dipW - 10.0f, 38.0f);
  }
  D2D1_RECT_F minBtnRect(float dipW) const {
    return D2D1::RectF(dipW - 76.0f, 10.0f, dipW - 44.0f, 38.0f);
  }
  D2D1_RECT_F bodyCardRect(float dipW, float dipH) const {
    return D2D1::RectF(20.0f, kHeaderH + 16.0f, dipW - 20.0f, dipH - 72.0f);
  }
  D2D1_RECT_F pathBoxRect(float dipW) const {
    return D2D1::RectF(36.0f, kHeaderH + 54.0f, dipW - 36.0f - 88.0f - 10.0f, kHeaderH + 88.0f);
  }
  D2D1_RECT_F browseBtnRect(float dipW) const {
    return D2D1::RectF(dipW - 36.0f - 88.0f, kHeaderH + 54.0f, dipW - 36.0f, kHeaderH + 88.0f);
  }
  D2D1_RECT_F autostartChkRect(float dipW) const {
    return D2D1::RectF(36.0f, kHeaderH + 102.0f, dipW - 36.0f, kHeaderH + 130.0f);
  }
  D2D1_RECT_F cancelBtnRect(float dipW, float dipH) const {
    return D2D1::RectF(dipW - 20.0f - 104.0f, dipH - 54.0f, dipW - 20.0f, dipH - 18.0f);
  }
  D2D1_RECT_F installBtnRect(float dipW, float dipH) const {
    return D2D1::RectF(dipW - 20.0f - 104.0f * 2.0f - 10.0f, dipH - 54.0f,
                       dipW - 20.0f - 104.0f - 10.0f, dipH - 18.0f);
  }
  D2D1_RECT_F launchSettingsChkRect(float dipW) const {
    return D2D1::RectF(36.0f, kHeaderH + 128.0f, dipW - 36.0f, kHeaderH + 156.0f);
  }
  D2D1_RECT_F finishBtnRect(float dipW, float dipH) const {
    return cancelBtnRect(dipW, dipH);
  }

  void layoutControls() {
    if (!pathEdit_) return;
    float dipW = 540.0f, dipH = 366.0f;
    getClientDip(dipW, dipH);
    const D2D1_RECT_F box = pathBoxRect(dipW);
    // Vertically center single-line EDIT inside the 34dp rounded input container.
    const int editH = std::max(18, dipToPx(20.0f));
    const int boxTop = dipToPx(box.top);
    const int boxH = dipToPx(box.bottom - box.top);
    const int padX = dipToPx(10.0f);
    const int editY = boxTop + (boxH - editH) / 2;
    MoveWindow(pathEdit_, dipToPx(box.left) + padX, editY,
               std::max(40, dipToPx(box.right - box.left) - padX * 2), editH, TRUE);
  }

  void switchPage(Page p) {
    page_ = p;
    hoveredPart_ = HitPart::None;
    pressedPart_ = HitPart::None;
    if (pathEdit_) {
      ShowWindow(pathEdit_, (p == Page::Options) ? SW_SHOW : SW_HIDE);
    }
    InvalidateRect(hwnd_, nullptr, TRUE);
  }

  HitPart hitTestDip(float x, float y) const {
    float dipW = 540.0f, dipH = 366.0f;
    getClientDip(dipW, dipH);
    if (ptInRect(minBtnRect(dipW), x, y)) return HitPart::MinBtn;
    if (ptInRect(closeBtnRect(dipW), x, y)) return HitPart::CloseBtn;
    if (page_ == Page::Options) {
      if (ptInRect(browseBtnRect(dipW), x, y)) return HitPart::BrowseBtn;
      if (ptInRect(autostartChkRect(dipW), x, y)) return HitPart::AutostartChk;
      if (ptInRect(installBtnRect(dipW, dipH), x, y)) return HitPart::InstallBtn;
      if (ptInRect(cancelBtnRect(dipW, dipH), x, y)) return HitPart::CancelBtn;
    } else if (page_ == Page::Finished) {
      if (installSucceeded_ && ptInRect(launchSettingsChkRect(dipW), x, y)) {
        return HitPart::LaunchSettingsChk;
      }
      if (ptInRect(finishBtnRect(dipW, dipH), x, y)) return HitPart::FinishBtn;
    }
    return HitPart::None;
  }

  void activatePart(HitPart part) {
    switch (part) {
      case HitPart::MinBtn:
        ShowWindow(hwnd_, SW_MINIMIZE);
        break;
      case HitPart::CloseBtn:
        PostMessageW(hwnd_, WM_CLOSE, 0, 0);
        break;
      case HitPart::BrowseBtn:
        browseFolder();
        break;
      case HitPart::AutostartChk:
        autostartChecked_ = !autostartChecked_;
        InvalidateRect(hwnd_, nullptr, FALSE);
        break;
      case HitPart::InstallBtn:
        startInstall();
        break;
      case HitPart::CancelBtn:
        exitCode_ = 1;
        DestroyWindow(hwnd_);
        break;
      case HitPart::LaunchSettingsChk:
        launchSettingsChecked_ = !launchSettingsChecked_;
        InvalidateRect(hwnd_, nullptr, FALSE);
        break;
      case HitPart::FinishBtn:
        if (installSucceeded_ && launchSettingsChecked_) {
          zg::installer::launchProcessMediumIL(
              opts_.installDir + L"\\ZheGuangSettings.exe", L"", opts_.installDir);
        }
        DestroyWindow(hwnd_);
        break;
      case HitPart::None:
        break;
    }
  }

  void browseFolder() {
    const HRESULT coHr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    IFileOpenDialog* dlg = nullptr;
    if (SUCCEEDED(CoCreateInstance(CLSID_FileOpenDialog, nullptr, CLSCTX_INPROC_SERVER,
                                   IID_PPV_ARGS(&dlg))) &&
        dlg != nullptr) {
      DWORD opts = 0;
      if (SUCCEEDED(dlg->GetOptions(&opts))) {
        dlg->SetOptions(opts | FOS_PICKFOLDERS | FOS_FORCEFILESYSTEM);
      }
      dlg->SetTitle(L"\u9009\u62e9\u5b89\u88c5\u76ee\u5f55");
      if (SUCCEEDED(dlg->Show(hwnd_))) {
        IShellItem* item = nullptr;
        if (SUCCEEDED(dlg->GetResult(&item)) && item != nullptr) {
          PWSTR path = nullptr;
          if (SUCCEEDED(item->GetDisplayName(SIGDN_FILESYSPATH, &path)) &&
              path != nullptr) {
            std::wstring selected = zg::installer::normalizeWindowsPath(path);
            if (!selected.empty()) {
              const size_t pos = selected.find_last_of(L'\\');
              const std::wstring leaf =
                  (pos == std::wstring::npos) ? selected : selected.substr(pos + 1);
              if (_wcsicmp(leaf.c_str(), L"ZheGuang") != 0) {
                selected += L"\\ZheGuang";
              }
              SetWindowTextW(pathEdit_, selected.c_str());
            }
            CoTaskMemFree(path);
          }
          item->Release();
        }
      }
      dlg->Release();
    }
    if (SUCCEEDED(coHr)) {
      CoUninitialize();
    }
  }

  void startInstall() {
    wchar_t buf[1024]{};
    GetWindowTextW(pathEdit_, buf, static_cast<int>(std::size(buf)));
    opts_.installDir = zg::installer::normalizeWindowsPath(buf);
    opts_.autostart = autostartChecked_;

    std::wstring normOut;
    std::string errOut;
    if (!zg::installer::validateInstallDir(opts_.installDir, normOut, errOut)) {
      const std::wstring msg = zg::installer::utf8ToWide(errOut);
      MessageBoxW(hwnd_, msg.c_str(),
                  L"\u5b89\u88c5\u8def\u5f84\u65e0\u6548",
                  MB_OK | MB_ICONERROR);
      return;
    }
    opts_.installDir = normOut;

    progressPct_ = 5;
    statusText_ = L"\u6b63\u5728\u51c6\u5907\u5b89\u88c5...";
    switchPage(Page::Installing);

    const HWND targetHwnd = hwnd_;
    const zg::installer::SetupOptions copyOpts = opts_;
    const std::wstring copySetup = setupExe_;
    if (workerThread_.joinable()) {
      workerThread_.join();
    }
    workerThread_ = std::thread([targetHwnd, copyOpts, copySetup]() {
      auto* done = new DonePayload();
      done->installDir = copyOpts.installDir;
      done->ok = zg::installer::runInstallPipeline(
          copyOpts, copySetup,
          [targetHwnd](int pct, const std::wstring& txt) {
            auto* msgText = new std::wstring(txt);
            if (!PostMessageW(targetHwnd, WM_APP_PROGRESS,
                              static_cast<WPARAM>(pct),
                              reinterpret_cast<LPARAM>(msgText))) {
              delete msgText;
            }
          },
          &done->rebootRecommended, done->errUtf8);
      if (!PostMessageW(targetHwnd, WM_APP_DONE, done->ok ? 1 : 0,
                        reinterpret_cast<LPARAM>(done))) {
        delete done;
      }
    });
  }

  void applyWindowRounding() {
    if (!hwnd_) return;
    if (dwmRounded_) {
      SetWindowRgn(hwnd_, nullptr, FALSE);
      return;
    }
    RECT rc{};
    GetWindowRect(hwnd_, &rc);
    const int w = std::max(1, static_cast<int>(rc.right - rc.left));
    const int h = std::max(1, static_cast<int>(rc.bottom - rc.top));
    const int diam = std::max(16, scale(28));
    HRGN rgn = CreateRoundRectRgn(0, 0, w + 1, h + 1, diam, diam);
    if (rgn && !SetWindowRgn(hwnd_, rgn, FALSE)) {
      DeleteObject(rgn);
    }
  }

  void ensureD2dResources() {
    if (!d2dFactory_ || renderTarget_) return;
    RECT rc{};
    GetClientRect(hwnd_, &rc);
    const D2D1_SIZE_U sz = D2D1::SizeU(
        static_cast<UINT32>(rc.right - rc.left),
        static_cast<UINT32>(rc.bottom - rc.top));
    D2D1_RENDER_TARGET_PROPERTIES props = D2D1::RenderTargetProperties();
    props.dpiX = static_cast<float>(dpi_);
    props.dpiY = static_cast<float>(dpi_);
    D2D1_HWND_RENDER_TARGET_PROPERTIES hwndProps =
        D2D1::HwndRenderTargetProperties(hwnd_, sz);
    d2dFactory_->CreateHwndRenderTarget(props, hwndProps, &renderTarget_);

    if (renderTarget_ && !iconBitmap_) {
      HICON hIcon = static_cast<HICON>(LoadImageW(
          hInst_, MAKEINTRESOURCEW(IDI_ZHEGUANG_APP), IMAGE_ICON, 128, 128, LR_DEFAULTCOLOR));
      if (hIcon) {
        ICONINFO ii{};
        BITMAP bm{};
        if (GetIconInfo(hIcon, &ii) && ii.hbmColor && GetObjectW(ii.hbmColor, sizeof(bm), &bm) > 0 &&
            bm.bmWidth > 0 && bm.bmHeight > 0) {
          BITMAPINFO bmi{};
          bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
          bmi.bmiHeader.biWidth = bm.bmWidth;
          bmi.bmiHeader.biHeight = -bm.bmHeight;
          bmi.bmiHeader.biPlanes = 1;
          bmi.bmiHeader.biBitCount = 32;
          bmi.bmiHeader.biCompression = BI_RGB;
          std::vector<uint8_t> pixels(static_cast<size_t>(bm.bmWidth) * bm.bmHeight * 4);
          HDC screenDc = GetDC(nullptr);
          if (screenDc &&
              GetDIBits(screenDc, ii.hbmColor, 0, static_cast<UINT>(bm.bmHeight), pixels.data(),
                        &bmi, DIB_RGB_COLORS) > 0) {
            for (size_t i = 0; i + 3 < pixels.size(); i += 4) {
              const uint32_t a = pixels[i + 3];
              pixels[i + 0] = static_cast<uint8_t>((pixels[i + 0] * a + 127) / 255);
              pixels[i + 1] = static_cast<uint8_t>((pixels[i + 1] * a + 127) / 255);
              pixels[i + 2] = static_cast<uint8_t>((pixels[i + 2] * a + 127) / 255);
            }
            const D2D1_BITMAP_PROPERTIES bProps = D2D1::BitmapProperties(
                D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED));
            renderTarget_->CreateBitmap(
                D2D1::SizeU(static_cast<UINT32>(bm.bmWidth), static_cast<UINT32>(bm.bmHeight)),
                pixels.data(), static_cast<UINT32>(bm.bmWidth * 4), bProps, &iconBitmap_);
          }
          if (screenDc) ReleaseDC(nullptr, screenDc);
        }
        if (ii.hbmColor) DeleteObject(ii.hbmColor);
        if (ii.hbmMask) DeleteObject(ii.hbmMask);
        DestroyIcon(hIcon);
      }
    }
  }

  void releaseD2dResources() {
    if (iconBitmap_) {
      iconBitmap_->Release();
      iconBitmap_ = nullptr;
    }
    if (renderTarget_) {
      renderTarget_->Release();
      renderTarget_ = nullptr;
    }
  }

  void drawText(const wchar_t* text, const D2D1_RECT_F& rect, float fontSize,
                DWRITE_FONT_WEIGHT weight, uint32_t color,
                DWRITE_TEXT_ALIGNMENT align = DWRITE_TEXT_ALIGNMENT_LEADING,
                DWRITE_PARAGRAPH_ALIGNMENT valign = DWRITE_PARAGRAPH_ALIGNMENT_NEAR,
                bool wrap = false) {
    if (!dwriteFactory_ || !renderTarget_ || !text || !text[0]) return;
    IDWriteTextFormat* fmt = nullptr;
    if (FAILED(dwriteFactory_->CreateTextFormat(
            L"Microsoft YaHei UI", nullptr, weight, DWRITE_FONT_STYLE_NORMAL,
            DWRITE_FONT_STRETCH_NORMAL, fontSize, L"zh-CN", &fmt)) ||
        !fmt) {
      return;
    }
    fmt->SetTextAlignment(align);
    fmt->SetParagraphAlignment(valign);
    fmt->SetWordWrapping(wrap ? DWRITE_WORD_WRAPPING_WRAP : DWRITE_WORD_WRAPPING_NO_WRAP);
    ID2D1SolidColorBrush* br = nullptr;
    if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(argbToD2d(color), &br)) && br) {
      renderTarget_->DrawTextW(text, static_cast<UINT32>(wcslen(text)), fmt, rect, br);
      br->Release();
    }
    fmt->Release();
  }

  void drawButton(const D2D1_RECT_F& r, const wchar_t* label, bool primary, HitPart part) {
    const bool hov = (hoveredPart_ == part);
    const bool prs = (pressedPart_ == part);
    const D2D1_ROUNDED_RECT rr = D2D1::RoundedRect(r, 10.0f, 10.0f);

    ID2D1SolidColorBrush* fillBr = nullptr;
    const uint32_t baseFill = primary ? palette_.primary : palette_.surfaceContainerHigh;
    if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(argbToD2d(baseFill), &fillBr)) && fillBr) {
      renderTarget_->FillRoundedRectangle(rr, fillBr);
      fillBr->Release();
    }

    if (hov || prs) {
      const float alpha = prs ? 0.16f : 0.09f;
      const uint32_t tint = primary ? palette_.onPrimary : palette_.onSurface;
      ID2D1SolidColorBrush* tintBr = nullptr;
      if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(argbToD2d(tint, alpha), &tintBr)) &&
          tintBr) {
        renderTarget_->FillRoundedRectangle(rr, tintBr);
        tintBr->Release();
      }
    }

    if (!primary) {
      ID2D1SolidColorBrush* borderBr = nullptr;
      if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(
              argbToD2d(palette_.outlineVariant), &borderBr)) &&
          borderBr) {
        renderTarget_->DrawRoundedRectangle(rr, borderBr, 1.0f);
        borderBr->Release();
      }
    }

    drawText(label, r, 13.0f, primary ? DWRITE_FONT_WEIGHT_SEMI_BOLD : DWRITE_FONT_WEIGHT_NORMAL,
             primary ? palette_.onPrimary : palette_.onSurface,
             DWRITE_TEXT_ALIGNMENT_CENTER, DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
  }

  void drawCheckbox(const D2D1_RECT_F& rowRect, const wchar_t* label, bool checked, HitPart part) {
    const bool hov = (hoveredPart_ == part);
    const float boxSize = 18.0f;
    const float boxY = rowRect.top + (rowRect.bottom - rowRect.top - boxSize) * 0.5f;
    const D2D1_RECT_F boxRc =
        D2D1::RectF(rowRect.left, boxY, rowRect.left + boxSize, boxY + boxSize);
    const D2D1_ROUNDED_RECT boxRr = D2D1::RoundedRect(boxRc, 4.5f, 4.5f);

    if (hov) {
      ID2D1SolidColorBrush* hovBr = nullptr;
      if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(
              argbToD2d(palette_.onSurface, 0.06f), &hovBr)) &&
          hovBr) {
        renderTarget_->FillRoundedRectangle(
            D2D1::RoundedRect(
                D2D1::RectF(rowRect.left - 6.0f, rowRect.top, rowRect.right + 6.0f, rowRect.bottom),
                8.0f, 8.0f),
            hovBr);
        hovBr->Release();
      }
    }

    if (checked) {
      ID2D1SolidColorBrush* fillBr = nullptr;
      if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(
              argbToD2d(palette_.primary), &fillBr)) &&
          fillBr) {
        renderTarget_->FillRoundedRectangle(boxRr, fillBr);
        fillBr->Release();
      }
      ID2D1SolidColorBrush* tickBr = nullptr;
      if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(
              argbToD2d(palette_.onPrimary), &tickBr)) &&
          tickBr) {
        const float x0 = boxRc.left;
        const float y0 = boxRc.top;
        renderTarget_->DrawLine(D2D1::Point2F(x0 + 4.2f, y0 + 9.2f),
                                D2D1::Point2F(x0 + 7.6f, y0 + 12.6f), tickBr, 2.0f);
        renderTarget_->DrawLine(D2D1::Point2F(x0 + 7.6f, y0 + 12.6f),
                                D2D1::Point2F(x0 + 13.8f, y0 + 5.6f), tickBr, 2.0f);
        tickBr->Release();
      }
    } else {
      ID2D1SolidColorBrush* strokeBr = nullptr;
      if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(
              argbToD2d(palette_.outline), &strokeBr)) &&
          strokeBr) {
        renderTarget_->DrawRoundedRectangle(boxRr, strokeBr, 1.5f);
        strokeBr->Release();
      }
    }

    const D2D1_RECT_F textRc =
        D2D1::RectF(boxRc.right + 10.0f, rowRect.top, rowRect.right, rowRect.bottom);
    drawText(label, textRc, 13.0f, DWRITE_FONT_WEIGHT_NORMAL, palette_.onSurface,
             DWRITE_TEXT_ALIGNMENT_LEADING, DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
  }

  void onPaint() {
    PAINTSTRUCT ps{};
    BeginPaint(hwnd_, &ps);

    ensureD2dResources();
    if (renderTarget_) {
      float dipW = 540.0f, dipH = 366.0f;
      getClientDip(dipW, dipH);

      renderTarget_->BeginDraw();
      renderTarget_->Clear(argbToD2d(palette_.surface));

      ID2D1SolidColorBrush* headerBrush = nullptr;
      ID2D1SolidColorBrush* accentBrush = nullptr;
      ID2D1SolidColorBrush* lineBrush = nullptr;
      ID2D1SolidColorBrush* editBgBrush = nullptr;

      renderTarget_->CreateSolidColorBrush(argbToD2d(palette_.surfaceContainer), &headerBrush);
      renderTarget_->CreateSolidColorBrush(argbToD2d(palette_.primary), &accentBrush);
      renderTarget_->CreateSolidColorBrush(argbToD2d(palette_.outlineVariant), &lineBrush);
      renderTarget_->CreateSolidColorBrush(argbToD2d(palette_.surfaceContainerHigh), &editBgBrush);

      if (headerBrush && accentBrush && lineBrush && editBgBrush) {
        // Header banner
        renderTarget_->FillRectangle(D2D1::RectF(0.0f, 0.0f, dipW, kHeaderH), headerBrush);
        renderTarget_->DrawLine(D2D1::Point2F(0.0f, kHeaderH),
                                D2D1::Point2F(dipW, kHeaderH), lineBrush, 1.0f);

        // Circular app icon (52x52 vertically centered inside 92dp header)
        const D2D1_RECT_F iconRc = D2D1::RectF(26.0f, 20.0f, 78.0f, 72.0f);
        if (iconBitmap_) {
          renderTarget_->DrawBitmap(iconBitmap_, iconRc);
        } else {
          renderTarget_->FillRoundedRectangle(D2D1::RoundedRect(iconRc, 26.0f, 26.0f), accentBrush);
          drawText(L"\u6662", iconRc, 24.0f, DWRITE_FONT_WEIGHT_BOLD, palette_.onPrimary,
                   DWRITE_TEXT_ALIGNMENT_CENTER, DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
        }

        // Single clean title vertically aligned with the circular icon
        drawText(L"\u6b22\u8fce\u5b89\u88c5 \u6662\u73d6\u8f93\u5165\u6cd5",
                 D2D1::RectF(92.0f, 20.0f, dipW - 88.0f, 72.0f),
                 20.0f, DWRITE_FONT_WEIGHT_SEMI_BOLD, palette_.onSurface,
                 DWRITE_TEXT_ALIGNMENT_LEADING, DWRITE_PARAGRAPH_ALIGNMENT_CENTER);

        // Caption minimize / close buttons
        auto drawCap = [&](const D2D1_RECT_F& r, HitPart part) {
          const bool hov = (hoveredPart_ == part);
          const bool isClose = (part == HitPart::CloseBtn);
          if (hov) {
            ID2D1SolidColorBrush* hovBr = nullptr;
            const uint32_t col = isClose ? 0xFFE81123u
                                         : (palette_.dark ? 0x22FFFFFFu : 0x16000000u);
            if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(argbToD2d(col), &hovBr)) && hovBr) {
              renderTarget_->FillRoundedRectangle(D2D1::RoundedRect(r, 7.0f, 7.0f), hovBr);
              hovBr->Release();
            }
          }
          ID2D1SolidColorBrush* fgBr = nullptr;
          const uint32_t fgCol = (hov && isClose) ? 0xFFFFFFFFu : palette_.onSurfaceVariant;
          if (SUCCEEDED(renderTarget_->CreateSolidColorBrush(argbToD2d(fgCol), &fgBr)) && fgBr) {
            const float cx = (r.left + r.right) * 0.5f;
            const float cy = (r.top + r.bottom) * 0.5f;
            if (!isClose) {
              renderTarget_->DrawLine(D2D1::Point2F(cx - 5.0f, cy + 1.0f),
                                      D2D1::Point2F(cx + 5.0f, cy + 1.0f), fgBr, 1.4f);
            } else {
              renderTarget_->DrawLine(D2D1::Point2F(cx - 4.5f, cy - 4.5f),
                                      D2D1::Point2F(cx + 4.5f, cy + 4.5f), fgBr, 1.4f);
              renderTarget_->DrawLine(D2D1::Point2F(cx + 4.5f, cy - 4.5f),
                                      D2D1::Point2F(cx - 4.5f, cy + 4.5f), fgBr, 1.4f);
            }
            fgBr->Release();
          }
        };
        drawCap(minBtnRect(dipW), HitPart::MinBtn);
        drawCap(closeBtnRect(dipW), HitPart::CloseBtn);

        // Body card container
        const D2D1_RECT_F cardRc = bodyCardRect(dipW, dipH);
        const D2D1_ROUNDED_RECT cardRr = D2D1::RoundedRect(cardRc, 14.0f, 14.0f);
        renderTarget_->FillRoundedRectangle(cardRr, headerBrush);
        renderTarget_->DrawRoundedRectangle(cardRr, lineBrush, 1.0f);

        if (page_ == Page::Options) {
          drawText(L"\u5b89\u88c5\u76ee\u5f55",
                   D2D1::RectF(36.0f, kHeaderH + 28.0f, dipW - 36.0f, kHeaderH + 50.0f),
                   13.0f, DWRITE_FONT_WEIGHT_SEMI_BOLD, palette_.onSurface);

          // Rounded input container behind borderless pathEdit_
          const D2D1_RECT_F boxRc = pathBoxRect(dipW);
          const D2D1_ROUNDED_RECT boxRr = D2D1::RoundedRect(boxRc, 9.0f, 9.0f);
          renderTarget_->FillRoundedRectangle(boxRr, editBgBrush);
          renderTarget_->DrawRoundedRectangle(
              boxRr, editFocused_ ? accentBrush : lineBrush, editFocused_ ? 1.5f : 1.0f);

          drawButton(browseBtnRect(dipW), L"\u6d4f\u89c8...", false, HitPart::BrowseBtn);
          drawCheckbox(autostartChkRect(dipW),
                       L"\u5f00\u673a\u81ea\u52a8\u542f\u52a8\u540e\u53f0\u670d\u52a1",
                       autostartChecked_, HitPart::AutostartChk);

          drawText(
              L"\u5347\u7ea7\u5b89\u88c5\u4f1a\u4fdd\u7559\u60a8\u7684\u4e2a\u4eba\u8bcd\u5e93\u4e0e\u914d\u7f6e\uff08%APPDATA%\\ZheGuang\uff09",
              D2D1::RectF(36.0f, kHeaderH + 140.0f, dipW - 36.0f, cardRc.bottom - 12.0f),
              12.0f, DWRITE_FONT_WEIGHT_NORMAL, palette_.onSurfaceVariant,
              DWRITE_TEXT_ALIGNMENT_LEADING, DWRITE_PARAGRAPH_ALIGNMENT_NEAR, /*wrap=*/true);

          drawButton(installBtnRect(dipW, dipH), L"\u7acb\u5373\u5b89\u88c5",
                     true, HitPart::InstallBtn);
          drawButton(cancelBtnRect(dipW, dipH), L"\u53d6\u6d88",
                     false, HitPart::CancelBtn);
        } else if (page_ == Page::Installing) {
          drawText(statusText_.c_str(),
                   D2D1::RectF(36.0f, kHeaderH + 46.0f, dipW - 96.0f, kHeaderH + 72.0f),
                   13.5f, DWRITE_FONT_WEIGHT_SEMI_BOLD, palette_.onSurface);

          wchar_t pctBuf[16]{};
          swprintf_s(pctBuf, L"%d%%", std::clamp(progressPct_, 0, 100));
          drawText(pctBuf,
                   D2D1::RectF(dipW - 96.0f, kHeaderH + 46.0f, dipW - 36.0f, kHeaderH + 72.0f),
                   13.0f, DWRITE_FONT_WEIGHT_SEMI_BOLD, palette_.primary,
                   DWRITE_TEXT_ALIGNMENT_TRAILING);

          // M3 pill progress bar
          const D2D1_RECT_F trackRc =
              D2D1::RectF(36.0f, kHeaderH + 84.0f, dipW - 36.0f, kHeaderH + 96.0f);
          renderTarget_->FillRoundedRectangle(D2D1::RoundedRect(trackRc, 6.0f, 6.0f), editBgBrush);
          const float ratio = static_cast<float>(std::clamp(progressPct_, 0, 100)) / 100.0f;
          const float fillW = std::max(12.0f, (trackRc.right - trackRc.left) * ratio);
          const D2D1_RECT_F fillRc =
              D2D1::RectF(trackRc.left, trackRc.top,
                          std::min(trackRc.right, trackRc.left + fillW), trackRc.bottom);
          renderTarget_->FillRoundedRectangle(D2D1::RoundedRect(fillRc, 6.0f, 6.0f), accentBrush);

          drawText(L"\u5b89\u88c5\u8fc7\u7a0b\u4e2d\u8bf7\u52ff\u5173\u95ed\u6b64\u7a97\u53e3",
                   D2D1::RectF(36.0f, kHeaderH + 112.0f, dipW - 36.0f, kHeaderH + 136.0f),
                   12.0f, DWRITE_FONT_WEIGHT_NORMAL, palette_.onSurfaceVariant);
        } else {
          const uint32_t msgColor = installSucceeded_ ? palette_.onSurface : palette_.error;
          drawText(resultText_.c_str(),
                   D2D1::RectF(36.0f, kHeaderH + 34.0f, dipW - 36.0f, kHeaderH + 122.0f),
                   13.5f, DWRITE_FONT_WEIGHT_NORMAL, msgColor,
                   DWRITE_TEXT_ALIGNMENT_LEADING, DWRITE_PARAGRAPH_ALIGNMENT_NEAR, /*wrap=*/true);

          if (installSucceeded_) {
            drawCheckbox(launchSettingsChkRect(dipW),
                         L"\u5b89\u88c5\u5b8c\u6210\u540e\u6253\u5f00\u6662\u73d6\u8bbe\u7f6e",
                         launchSettingsChecked_, HitPart::LaunchSettingsChk);
          }

          drawButton(finishBtnRect(dipW, dipH),
                     installSucceeded_ ? L"\u5b8c\u6210" : L"\u5173\u95ed",
                     true, HitPart::FinishBtn);
        }

        // Outer 1dp rounded window border (Win10 fallback; Win11 uses DWMWA_BORDER_COLOR).
        if (!dwmRounded_) {
          renderTarget_->DrawRoundedRectangle(
              D2D1::RoundedRect(D2D1::RectF(0.5f, 0.5f, dipW - 0.5f, dipH - 0.5f), 14.0f, 14.0f),
              lineBrush, 1.0f);
        }
      }

      if (headerBrush) headerBrush->Release();
      if (accentBrush) accentBrush->Release();
      if (lineBrush) lineBrush->Release();
      if (editBgBrush) editBgBrush->Release();

      if (renderTarget_->EndDraw() == D2DERR_RECREATE_TARGET) {
        releaseD2dResources();
      }
    }

    EndPaint(hwnd_, &ps);
  }

  static LRESULT CALLBACK wndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    SetupWizardWindow* self = nullptr;
    if (msg == WM_NCCREATE) {
      const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
      self = static_cast<SetupWizardWindow*>(cs->lpCreateParams);
      SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(self));
      self->hwnd_ = hwnd;
    } else {
      self = reinterpret_cast<SetupWizardWindow*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    }
    if (!self) return DefWindowProcW(hwnd, msg, wp, lp);

    switch (msg) {
      case WM_CREATE:
        self->createControls();
        return 0;
      case WM_NCCALCSIZE:
        return 0;
      case WM_NCACTIVATE:
        if (IsIconic(hwnd)) {
          return DefWindowProcW(hwnd, msg, wp, lp);
        }
        return TRUE;
      case WM_NCPAINT:
        return 0;
      case WM_ERASEBKGND:
        return 1;
      case WM_SETTINGCHANGE:
        if (lp != 0 && _wcsicmp(reinterpret_cast<const wchar_t*>(lp), L"ImmersiveColorSet") == 0) {
          self->refreshTheme();
        }
        return 0;
      case WM_NCHITTEST: {
        POINT pt{GET_X_LPARAM(lp), GET_Y_LPARAM(lp)};
        ScreenToClient(hwnd, &pt);
        const float dipX = static_cast<float>(pt.x) * 96.0f / static_cast<float>(self->dpi_);
        const float dipY = static_cast<float>(pt.y) * 96.0f / static_cast<float>(self->dpi_);
        const HitPart hit = self->hitTestDip(dipX, dipY);
        if (hit == HitPart::MinBtn || hit == HitPart::CloseBtn) {
          return HTCLIENT;
        }
        if (dipY < kHeaderH) {
          return HTCAPTION;
        }
        return HTCLIENT;
      }
      case WM_SETCURSOR:
        if (LOWORD(lp) == HTCLIENT && self->hoveredPart_ != HitPart::None) {
          SetCursor(LoadCursorW(nullptr, IDC_HAND));
          return TRUE;
        }
        return DefWindowProcW(hwnd, msg, wp, lp);
      case WM_MOUSEMOVE: {
        const float dipX = static_cast<float>(GET_X_LPARAM(lp)) * 96.0f /
                           static_cast<float>(self->dpi_);
        const float dipY = static_cast<float>(GET_Y_LPARAM(lp)) * 96.0f /
                           static_cast<float>(self->dpi_);
        const HitPart nextHov = self->hitTestDip(dipX, dipY);
        if (nextHov != self->hoveredPart_) {
          self->hoveredPart_ = nextHov;
          if (nextHov != HitPart::None) {
            TRACKMOUSEEVENT tme{sizeof(tme), TME_LEAVE, hwnd, 0};
            TrackMouseEvent(&tme);
          }
          InvalidateRect(hwnd, nullptr, FALSE);
        }
        return 0;
      }
      case WM_MOUSELEAVE:
        if (self->hoveredPart_ != HitPart::None) {
          self->hoveredPart_ = HitPart::None;
          InvalidateRect(hwnd, nullptr, FALSE);
        }
        return 0;
      case WM_LBUTTONDOWN: {
        const float dipX = static_cast<float>(GET_X_LPARAM(lp)) * 96.0f /
                           static_cast<float>(self->dpi_);
        const float dipY = static_cast<float>(GET_Y_LPARAM(lp)) * 96.0f /
                           static_cast<float>(self->dpi_);
        const HitPart hit = self->hitTestDip(dipX, dipY);
        if (hit != HitPart::None) {
          self->pressedPart_ = hit;
          SetCapture(hwnd);
          InvalidateRect(hwnd, nullptr, FALSE);
        } else {
          SetFocus(hwnd);
        }
        return 0;
      }
      case WM_LBUTTONUP: {
        const HitPart wasPressed = self->pressedPart_;
        self->pressedPart_ = HitPart::None;
        if (GetCapture() == hwnd) {
          ReleaseCapture();
        }
        const float dipX = static_cast<float>(GET_X_LPARAM(lp)) * 96.0f /
                           static_cast<float>(self->dpi_);
        const float dipY = static_cast<float>(GET_Y_LPARAM(lp)) * 96.0f /
                           static_cast<float>(self->dpi_);
        const HitPart hit = self->hitTestDip(dipX, dipY);
        InvalidateRect(hwnd, nullptr, FALSE);
        if (wasPressed != HitPart::None && hit == wasPressed) {
          self->activatePart(hit);
        }
        return 0;
      }
      case WM_KEYDOWN:
        if (wp == VK_RETURN) {
          if (self->page_ == Page::Options) {
            self->activatePart(HitPart::InstallBtn);
            return 0;
          }
          if (self->page_ == Page::Finished) {
            self->activatePart(HitPart::FinishBtn);
            return 0;
          }
        } else if (wp == VK_ESCAPE) {
          if (self->page_ == Page::Options) {
            self->activatePart(HitPart::CancelBtn);
            return 0;
          }
          if (self->page_ == Page::Finished) {
            self->activatePart(HitPart::FinishBtn);
            return 0;
          }
        }
        return 0;
      case WM_DPICHANGED: {
        self->dpi_ = HIWORD(wp);
        self->releaseD2dResources();
        self->rebuildUiFont();
        if (self->pathEdit_ && self->uiFont_) {
          SendMessageW(self->pathEdit_, WM_SETFONT,
                       reinterpret_cast<WPARAM>(self->uiFont_), TRUE);
        }
        const auto* suggested = reinterpret_cast<const RECT*>(lp);
        SetWindowPos(hwnd, nullptr, suggested->left, suggested->top,
                     suggested->right - suggested->left,
                     suggested->bottom - suggested->top,
                     SWP_NOZORDER | SWP_NOACTIVATE);
        self->applyWindowRounding();
        self->layoutControls();
        InvalidateRect(hwnd, nullptr, TRUE);
        return 0;
      }
      case WM_CTLCOLOREDIT: {
        HDC hdc = reinterpret_cast<HDC>(wp);
        SetTextColor(hdc, argbToColorRef(self->palette_.onSurface));
        SetBkColor(hdc, argbToColorRef(self->palette_.surfaceContainerHigh));
        return reinterpret_cast<LRESULT>(self->editBrush_);
      }
      case WM_COMMAND:
        if (LOWORD(wp) == kIdPathEdit) {
          if (HIWORD(wp) == EN_SETFOCUS) {
            self->editFocused_ = true;
            InvalidateRect(hwnd, nullptr, FALSE);
            return 0;
          }
          if (HIWORD(wp) == EN_KILLFOCUS) {
            self->editFocused_ = false;
            InvalidateRect(hwnd, nullptr, FALSE);
            return 0;
          }
        }
        break;
      case WM_PAINT:
        self->onPaint();
        return 0;
      case WM_APP_PROGRESS: {
        std::unique_ptr<std::wstring> txt(reinterpret_cast<std::wstring*>(lp));
        self->progressPct_ = static_cast<int>(wp);
        if (txt) {
          self->statusText_ = *txt;
        }
        InvalidateRect(hwnd, nullptr, FALSE);
        return 0;
      }
      case WM_APP_DONE: {
        std::unique_ptr<DonePayload> done(reinterpret_cast<DonePayload*>(lp));
        if (self->workerThread_.joinable()) {
          self->workerThread_.join();
        }
        self->installSucceeded_ = (done && done->ok);
        self->exitCode_ = self->installSucceeded_ ? 0 : 1;
        if (self->installSucceeded_) {
          self->resultText_ =
              L"\u6662\u73d6\u8f93\u5165\u6cd5\u5df2\u5b89\u88c5\u81f3\uff1a\r\n" +
              done->installDir;
          if (done->rebootRecommended) {
            self->resultText_ +=
                L"\r\n\r\n\u68c0\u6d4b\u5230\u90e8\u5206\u65e7\u7248 DLL "
                L"\u6b63\u5728\u88ab\u5176\u4ed6\u5e94\u7528\u5360\u7528\uff0c"
                L"\u5df2\u9884\u7ea6\u91cd\u542f\u65f6\u81ea\u52a8\u6e05\u7406\u3002";
          }
        } else {
          self->resultText_ =
              L"\u5b89\u88c5\u5931\u8d25\uff1a\r\n" +
              zg::installer::utf8ToWide(done ? done->errUtf8 : "Unknown error");
        }
        self->switchPage(Page::Finished);
        return 0;
      }
      case WM_CLOSE:
        if (self->page_ == Page::Installing) {
          return 0;  // Do not close mid-install.
        }
        self->exitCode_ = self->installSucceeded_ ? 0 : 1;
        DestroyWindow(hwnd);
        return 0;
      case WM_DESTROY:
        PostQuitMessage(0);
        return 0;
      default:
        break;
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
  }

  HINSTANCE hInst_ = nullptr;
  zg::installer::SetupOptions opts_;
  std::wstring setupExe_;
  WizardPalette palette_;

  HWND hwnd_ = nullptr;
  HWND pathEdit_ = nullptr;
  UINT dpi_ = 96;
  HFONT uiFont_ = nullptr;
  HBRUSH editBrush_ = nullptr;
  ID2D1Factory* d2dFactory_ = nullptr;
  IDWriteFactory* dwriteFactory_ = nullptr;
  ID2D1HwndRenderTarget* renderTarget_ = nullptr;
  ID2D1Bitmap* iconBitmap_ = nullptr;

  HitPart hoveredPart_ = HitPart::None;
  HitPart pressedPart_ = HitPart::None;
  bool dwmRounded_ = false;
  bool editFocused_ = false;
  bool autostartChecked_ = true;
  bool launchSettingsChecked_ = false;

  Page page_ = Page::Options;
  int progressPct_ = 0;
  std::wstring statusText_;
  std::wstring resultText_;
  bool installSucceeded_ = false;
  int exitCode_ = 1;
  std::thread workerThread_;
};

}  // namespace

int WINAPI WinMain(HINSTANCE hInstance, HINSTANCE, LPSTR, int) {
  SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);

  const zg::installer::SetupOptions opts =
      zg::installer::parseSetupCommandLine(GetCommandLineW(),
                                           zg::installer::defaultInstallDir());
  const std::wstring setupExe = zg::installer::selfExePath();

  if (opts.silent) {
    bool rebootRecommended = false;
    std::string errOut;
    if (!zg::installer::runInstallPipeline(opts, setupExe, nullptr,
                                           &rebootRecommended, errOut)) {
      if (AttachConsole(ATTACH_PARENT_PROCESS)) {
        FILE* f = nullptr;
        freopen_s(&f, "CONOUT$", "w", stderr);
        std::fprintf(stderr, "ZheGuangSetup failed: %s\n", errOut.c_str());
      }
      return 1;
    }
    return 0;
  }

  SetupWizardWindow wizard(hInstance, opts, setupExe);
  return wizard.run();
}
