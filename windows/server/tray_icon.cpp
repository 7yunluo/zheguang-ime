// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "tray_icon.h"

#include <imm.h>
#include <shellapi.h>

#include <cstdint>
#include <cstring>
#include <mutex>
#include <utility>

#include "../common/zheguang_res.h"

namespace zg::server {
namespace {

constexpr UINT WM_APP_TRAY_CALLBACK = WM_APP + 20;
constexpr UINT WM_APP_SHOW_MENU = WM_APP + 21;
constexpr UINT WM_APP_SET_VISIBLE = WM_APP + 22;
constexpr wchar_t kTrayWindowClass[] = L"ZheGuangServerTrayWindow";

struct BoolScopeGuard {
  bool& flag;
  explicit BoolScopeGuard(bool& f) : flag(f) { flag = true; }
  ~BoolScopeGuard() { flag = false; }
};

struct CrashTrayState {
  HWND hwnd = nullptr;
  UINT id = 1;
  GUID guid{};
  bool useGuid = false;
};

std::atomic<bool> g_crashTrayActive{false};
CrashTrayState g_crashTrayState{};
LPTOP_LEVEL_EXCEPTION_FILTER g_prevExceptionFilter = nullptr;
std::once_flag g_crashFilterOnce;

void setCrashTrayCleanup(HWND hwnd, UINT id, const GUID& guid, bool useGuid, bool active) {
  g_crashTrayActive.store(false, std::memory_order_release);
  if (active && (hwnd != nullptr || useGuid)) {
    g_crashTrayState.hwnd = hwnd;
    g_crashTrayState.id = id;
    g_crashTrayState.guid = guid;
    g_crashTrayState.useGuid = useGuid;
    g_crashTrayActive.store(true, std::memory_order_release);
  }
}

LONG WINAPI trayCrashCleanupFilter(EXCEPTION_POINTERS* info) {
  if (g_crashTrayActive.exchange(false, std::memory_order_acq_rel)) {
    NOTIFYICONDATAW nid{};
    nid.cbSize = sizeof(nid);
    nid.hWnd = g_crashTrayState.hwnd;
    nid.uID = g_crashTrayState.id;
    if (g_crashTrayState.useGuid) {
      nid.uFlags = NIF_GUID;
      nid.guidItem = g_crashTrayState.guid;
    }
    Shell_NotifyIconW(NIM_DELETE, &nid);
  }
  if (g_prevExceptionFilter != nullptr) {
    return g_prevExceptionFilter(info);
  }
  return EXCEPTION_CONTINUE_SEARCH;
}

void installCrashTrayCleanupOnce() {
  std::call_once(g_crashFilterOnce, []() {
    g_prevExceptionFilter = SetUnhandledExceptionFilter(&trayCrashCleanupFilter);
  });
}

// Computes a deterministic RFC 4122 UUIDv5-shaped GUID from the canonical lowercase
// executable path. Windows binds NOTIFYICONDATA.guidItem to the executable path:
// deriving the GUID from the path guarantees that restarts/crashes of the same binary
// reuse the exact same slot (purging ghost icons automatically), while different build
// or install paths never collide and fail NIM_ADD.
bool computeExecutableTrayGuid(GUID& outGuid) {
  std::wstring path(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(nullptr, path.data(), static_cast<DWORD>(path.size()));
    if (n == 0) {
      return false;
    }
    if (n < path.size() - 1) {
      path.resize(n);
      break;
    }
    path.resize(path.size() * 2);
  }
  const DWORD longLen = GetLongPathNameW(path.c_str(), nullptr, 0);
  if (longLen > 1) {
    std::wstring longPath(longLen, L'\0');
    const DWORD got = GetLongPathNameW(path.c_str(), longPath.data(), longLen);
    if (got > 0 && got < longLen) {
      longPath.resize(got);
      path = std::move(longPath);
    }
  }
  if (!path.empty()) {
    CharLowerBuffW(path.data(), static_cast<DWORD>(path.size()));
  }

  uint64_t h1 = 0xcbf29ce484222325ULL;
  uint64_t h2 = 0x84222325cbf29ce4ULL;
  auto feed = [&](uint64_t v) {
    h1 ^= v;
    h1 *= 0x100000001b3ULL;
    h2 ^= (v + 0x9e3779b97f4a7c15ULL);
    h2 *= 0x100000001b3ULL;
    h2 = (h2 << 13) | (h2 >> 51);
  };
  static constexpr wchar_t kNamespace[] = L"ZheGuangServerTrayIconV1|";
  for (wchar_t ch : kNamespace) {
    feed(static_cast<uint64_t>(static_cast<uint16_t>(ch)));
  }
  for (wchar_t ch : path) {
    feed(static_cast<uint64_t>(static_cast<uint16_t>(ch)));
  }

  uint8_t bytes[16]{};
  std::memcpy(bytes, &h1, 8);
  std::memcpy(bytes + 8, &h2, 8);
  bytes[6] = static_cast<uint8_t>((bytes[6] & 0x0Fu) | 0x50u);
  bytes[8] = static_cast<uint8_t>((bytes[8] & 0x3Fu) | 0x80u);
  std::memcpy(&outGuid, bytes, sizeof(outGuid));
  return true;
}

}  // namespace

TrayIcon::~TrayIcon() { stop(); }

bool TrayIcon::start(HWND serverHwnd, HINSTANCE hInstance, bool initialVisible,
                     std::function<TrayMenuState()> stateFn) {
  stop();
  installCrashTrayCleanupOnce();
  serverHwnd_ = serverHwnd;
  hInstance_ = (hInstance != nullptr) ? hInstance : GetModuleHandleW(nullptr);
  stateFn_ = std::move(stateFn);
  desiredVisible_.store(initialVisible, std::memory_order_release);
  hasTrayGuid_ = computeExecutableTrayGuid(trayGuid_);

  HANDLE readyEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  if (readyEvent == nullptr) {
    return false;
  }

  trayThread_ = std::thread([this, readyEvent]() { threadMain(readyEvent); });
  WaitForSingleObject(readyEvent, 3000);
  CloseHandle(readyEvent);
  return trayHwnd_.load(std::memory_order_acquire) != nullptr;
}

void TrayIcon::setVisible(bool visible) {
  desiredVisible_.store(visible, std::memory_order_release);
  HWND hwnd = trayHwnd_.load(std::memory_order_acquire);
  if (hwnd != nullptr) {
    PostMessageW(hwnd, WM_APP_SET_VISIBLE, visible ? 1u : 0u, 0);
  }
}

void TrayIcon::stop() {
  HWND hwnd = trayHwnd_.load(std::memory_order_acquire);
  if (hwnd != nullptr) {
    PostMessageW(hwnd, WM_CANCELMODE, 0, 0);
    PostMessageW(hwnd, WM_CLOSE, 0, 0);
  }
  if (trayThread_.joinable()) {
    trayThread_.join();
  }
  trayHwnd_.store(nullptr, std::memory_order_release);
  serverHwnd_ = nullptr;
  stateFn_ = nullptr;
}

void TrayIcon::threadMain(HANDLE readyEvent) {
  // Never allow TSF or IMM32 to attach to the tray thread; otherwise SetForegroundWindow
  // during right-click could activate ZheGuangTSF in-process and deadlock the IPC pipe.
  ImmDisableIME(GetCurrentThreadId());
  ImmDisableTextFrameService(GetCurrentThreadId());

  WNDCLASSEXW existing{};
  if (!GetClassInfoExW(hInstance_, kTrayWindowClass, &existing)) {
    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = &TrayIcon::trayWndProc;
    wc.hInstance = hInstance_;
    wc.lpszClassName = kTrayWindowClass;
    RegisterClassExW(&wc);
  }

  taskbarCreatedMsg_ = RegisterWindowMessageW(L"TaskbarCreated");

  HWND hwnd = CreateWindowExW(
      WS_EX_TOOLWINDOW, kTrayWindowClass, L"ZheGuangTray", WS_POPUP,
      0, 0, 0, 0, nullptr, nullptr, hInstance_, this);
  trayHwnd_.store(hwnd, std::memory_order_release);
  if (hwnd != nullptr) {
    if (taskbarCreatedMsg_ != 0) {
      ChangeWindowMessageFilterEx(hwnd, taskbarCreatedMsg_, MSGFLT_ALLOW, nullptr);
    }
    // Always purge any orphaned ghost icon left by a previous crashed/killed server instance.
    purgeStaleGuidIcon(hwnd);
    visible_ = desiredVisible_.load(std::memory_order_acquire);
    if (visible_) {
      addIcon(hwnd);
    }
  }
  SetEvent(readyEvent);
  if (hwnd == nullptr) {
    return;
  }

  MSG msg{};
  while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
    TranslateMessage(&msg);
    DispatchMessageW(&msg);
  }

  removeIcon();
  trayHwnd_.store(nullptr, std::memory_order_release);
}

void TrayIcon::purgeStaleGuidIcon(HWND hwnd) const {
  if (!hasTrayGuid_) {
    return;
  }
  NOTIFYICONDATAW nid{};
  nid.cbSize = sizeof(nid);
  nid.hWnd = hwnd;
  nid.uID = id_;
  nid.uFlags = NIF_GUID;
  nid.guidItem = trayGuid_;
  Shell_NotifyIconW(NIM_DELETE, &nid);
}

bool TrayIcon::addIcon(HWND hwnd) {
  removeIcon();
  if (!visible_ || hwnd == nullptr) {
    return false;
  }
  NOTIFYICONDATAW nid{};
  nid.cbSize = sizeof(nid);
  nid.hWnd = hwnd;
  nid.uID = id_;
  nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
  nid.uCallbackMessage = WM_APP_TRAY_CALLBACK;
  HICON hAppIcon = static_cast<HICON>(LoadImageW(
      hInstance_, MAKEINTRESOURCEW(IDI_ZHEGUANG_APP), IMAGE_ICON,
      GetSystemMetrics(SM_CXSMICON), GetSystemMetrics(SM_CYSMICON), LR_SHARED));
  nid.hIcon = (hAppIcon != nullptr) ? hAppIcon : LoadIconW(nullptr, IDI_APPLICATION);
  wcsncpy_s(nid.szTip, L"晢珖输入法 (ZheGuang)", _TRUNCATE);

  if (hasTrayGuid_) {
    nid.uFlags |= NIF_GUID;
    nid.guidItem = trayGuid_;
    if (Shell_NotifyIconW(NIM_ADD, &nid) != FALSE) {
      added_ = true;
      addedWithGuid_ = true;
      setCrashTrayCleanup(hwnd, id_, trayGuid_, true, true);
      return true;
    }
    nid.uFlags &= ~NIF_GUID;
    nid.guidItem = {};
  }

  added_ = (Shell_NotifyIconW(NIM_ADD, &nid) != FALSE);
  addedWithGuid_ = false;
  if (added_) {
    setCrashTrayCleanup(hwnd, id_, trayGuid_, false, true);
  }
  return added_;
}

void TrayIcon::removeIcon() {
  setCrashTrayCleanup(nullptr, id_, trayGuid_, false, false);
  HWND hwnd = trayHwnd_.load(std::memory_order_acquire);
  if (added_ && hwnd != nullptr) {
    NOTIFYICONDATAW nid{};
    nid.cbSize = sizeof(nid);
    nid.hWnd = hwnd;
    nid.uID = id_;
    if (addedWithGuid_ && hasTrayGuid_) {
      nid.uFlags = NIF_GUID;
      nid.guidItem = trayGuid_;
    }
    Shell_NotifyIconW(NIM_DELETE, &nid);
  }
  if (hasTrayGuid_ && !(added_ && addedWithGuid_)) {
    purgeStaleGuidIcon(hwnd);
  }
  added_ = false;
  addedWithGuid_ = false;
}

void TrayIcon::showContextMenu(HWND hwnd) {
  if (menuOpen_) {
    return;
  }
  BoolScopeGuard openGuard(menuOpen_);

  HMENU menu = CreatePopupMenu();
  if (menu == nullptr) {
    return;
  }
  const TrayMenuState st = stateFn_ ? stateFn_() : TrayMenuState{};
  const bool isDouble = (st.schema == "zheguang_flypy" ||
                         st.schema == "zheguang_ziranma" ||
                         st.schema == "zheguang_microsoft");

  // Align right-click menu structure & labels with Linux fcitx5 status actions:
  // Input mode submenu -> Punct -> Traditional -> Emoji -> FullShape -> Settings / Deploy / Exit.
  HMENU modeSub = CreatePopupMenu();
  if (modeSub != nullptr) {
    auto checkedFlag = [](bool on) -> UINT {
      return MF_STRING | (on ? MF_CHECKED : MF_UNCHECKED);
    };
    AppendMenuW(modeSub, checkedFlag(st.asciiMode), kCmdModeAscii, L"英文");
    AppendMenuW(modeSub, checkedFlag(!st.asciiMode && st.schema == "zheguang_pinyin"),
                kCmdModePinyin, L"拼音");
    AppendMenuW(modeSub, checkedFlag(!st.asciiMode && isDouble),
                kCmdToggleDoublePinyin,
                isDouble ? L"双拼模式：开启" : L"双拼模式：关闭");
    AppendMenuW(modeSub, MF_SEPARATOR, 0, nullptr);
    AppendMenuW(modeSub, checkedFlag(!st.asciiMode && st.schema == "zheguang_flypy"),
                kCmdModeFlypy, L"小鹤双拼");
    AppendMenuW(modeSub, checkedFlag(!st.asciiMode && st.schema == "zheguang_ziranma"),
                kCmdModeZiranma, L"自然码双拼");
    AppendMenuW(modeSub, checkedFlag(!st.asciiMode && st.schema == "zheguang_microsoft"),
                kCmdModeMicrosoft, L"微软双拼");
    AppendMenuW(modeSub, MF_SEPARATOR, 0, nullptr);
    AppendMenuW(modeSub, checkedFlag(!st.asciiMode && st.schema == "zheguang_wubi86"),
                kCmdModeWubi86, L"五笔 86");
    AppendMenuW(modeSub, checkedFlag(!st.asciiMode && st.schema == "zheguang_wubi86_pinyin"),
                kCmdModeWubi86Pinyin, L"五笔 86 拼音");

    const wchar_t* modeTitle = L"输入模式：拼音";
    if (st.asciiMode) {
      modeTitle = L"输入模式：英文";
    } else if (st.schema == "zheguang_flypy") {
      modeTitle = L"输入模式：小鹤双拼";
    } else if (st.schema == "zheguang_ziranma") {
      modeTitle = L"输入模式：自然码双拼";
    } else if (st.schema == "zheguang_microsoft") {
      modeTitle = L"输入模式：微软双拼";
    } else if (st.schema == "zheguang_wubi86") {
      modeTitle = L"输入模式：五笔86";
    } else if (st.schema == "zheguang_wubi86_pinyin") {
      modeTitle = L"输入模式：五笔拼音";
    }
    AppendMenuW(menu, MF_POPUP, reinterpret_cast<UINT_PTR>(modeSub), modeTitle);
  }

  AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
  AppendMenuW(menu, MF_STRING, kCmdTogglePunct,
              st.chinesePunct ? L"¥ → $" : L"$ → ¥");
  AppendMenuW(menu, MF_STRING, kCmdToggleTraditional,
              st.traditional ? L"繁 → 简" : L"简 → 繁");
  AppendMenuW(menu, MF_STRING, kCmdToggleEmoji,
              st.emoji ? L"😄 → 💀" : L"💀 → 😄");
  AppendMenuW(menu, MF_STRING, kCmdToggleFullShape,
              st.fullShape ? L"全角 → 半角" : L"半角 → 全角");
  if (st.voiceEnabled) {
    AppendMenuW(menu, MF_STRING | (st.voiceModeActive ? MF_CHECKED : MF_UNCHECKED),
                kCmdToggleVoiceMode, L"语音输入模式 (Voice)");
  }
  AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
  AppendMenuW(menu, MF_STRING, kCmdClipboard, L"剪贴板历史 (Clipboard)");
  AppendMenuW(menu, MF_STRING, kCmdSettings, L"设置 (Settings)");
  SetMenuDefaultItem(menu, kCmdSettings, FALSE);
  AppendMenuW(menu, MF_STRING, kCmdVoiceSettings, L"语音设置 (Voice Settings)");
  AppendMenuW(menu, MF_STRING, kCmdAppearance, L"外观与皮肤 (Appearance)");
  AppendMenuW(menu, MF_STRING, kCmdDeploy, L"重新部署 (Deploy)");
  AppendMenuW(menu, MF_SEPARATOR, 0, nullptr);
  AppendMenuW(menu, MF_STRING, kCmdExit, L"退出 (Exit)");

  POINT pt{};
  GetCursorPos(&pt);
  HWND prevFg = GetForegroundWindow();
  SetForegroundWindow(hwnd);
  const UINT cmd = TrackPopupMenuEx(
      menu, TPM_RIGHTBUTTON | TPM_BOTTOMALIGN | TPM_RETURNCMD | TPM_NONOTIFY,
      pt.x, pt.y, hwnd, nullptr);
  PostMessageW(hwnd, WM_NULL, 0, 0);
  DestroyMenu(menu);

  if (cmd != 0 && serverHwnd_ != nullptr) {
    PostMessageW(serverHwnd_, WM_COMMAND, static_cast<WPARAM>(cmd),
                 reinterpret_cast<LPARAM>(prevFg));
  }
}

LRESULT CALLBACK TrayIcon::trayWndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  if (msg == WM_NCCREATE) {
    const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
    SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(cs->lpCreateParams));
    return TRUE;
  }
  auto* self = reinterpret_cast<TrayIcon*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
  if (self == nullptr) {
    return DefWindowProcW(hwnd, msg, wp, lp);
  }

  if (self->taskbarCreatedMsg_ != 0 && msg == self->taskbarCreatedMsg_) {
    if (self->visible_) {
      self->addIcon(hwnd);
    } else {
      self->purgeStaleGuidIcon(hwnd);
    }
    return 0;
  }

  switch (msg) {
    case WM_APP_TRAY_CALLBACK: {
      const UINT ev = LOWORD(lp);
      if (ev == WM_LBUTTONDBLCLK) {
        if (self->serverHwnd_ != nullptr) {
          PostMessageW(self->serverHwnd_, WM_COMMAND, kCmdSettings, 0);
        }
      } else if (ev == WM_RBUTTONUP || ev == WM_CONTEXTMENU) {
        if (!self->menuOpen_ && !self->menuPending_) {
          self->menuPending_ = true;
          PostMessageW(hwnd, WM_APP_SHOW_MENU, 0, 0);
        }
      }
      return 0;
    }
    case WM_APP_SHOW_MENU:
      self->menuPending_ = false;
      if (self->visible_) {
        self->showContextMenu(hwnd);
      }
      return 0;
    case WM_APP_SET_VISIBLE: {
      const bool want = (wp != 0);
      self->visible_ = want;
      if (want) {
        if (!self->added_) {
          self->addIcon(hwnd);
        }
      } else {
        if (self->menuOpen_) {
          SendMessageW(hwnd, WM_CANCELMODE, 0, 0);
        }
        self->removeIcon();
      }
      return 0;
    }
    case WM_QUERYENDSESSION:
      return TRUE;
    case WM_ENDSESSION:
      if (wp != FALSE) {
        self->removeIcon();
      }
      return 0;
    case WM_CLOSE:
      self->removeIcon();
      DestroyWindow(hwnd);
      return 0;
    case WM_DESTROY:
      self->removeIcon();
      PostQuitMessage(0);
      return 0;
    default:
      break;
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

}  // namespace zg::server
