// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <imm.h>
#include <objbase.h>
#include <shellapi.h>
#include <shlobj.h>

#include <atomic>
#include <cstdio>
#include <deque>
#include <filesystem>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "autostart.h"
#include "core/shortcut.h"
#include "d2d_popup_window.h"
#include "d2d_status_bar.h"
#include "d2d_voice_ball.h"
#include "ipc_win32.h"
#include "pipe_server.h"
#include "server_engine.h"
#include "tray_icon.h"
#include "win32_speech_bridge.h"
#include "win32_sync_bridge.h"

namespace {

constexpr UINT WM_APP_IPC_DISPATCH = WM_APP + 1;
constexpr UINT WM_APP_GUESS_READY = WM_APP + 2;
constexpr UINT WM_APP_SPEECH_EVENT = WM_APP + 3;
constexpr UINT_PTR kTimerIdleId = 1;
constexpr UINT kTimerIdleMs = 100;
constexpr UINT_PTR kTimerWarmupId = 2;
constexpr UINT kTimerWarmupMs = 30;
constexpr UINT_PTR kTimerVoiceTickId = 3;
constexpr UINT kTimerVoiceTickMs = 25;
constexpr int kHotKeyClipboardId = 1;
constexpr int kHotKeyVoiceModeId = 2;

UINT winVkFromShortcutKeyName(const std::string& keyName) {
  if (keyName.size() == 1) {
    const unsigned char ch = static_cast<unsigned char>(keyName[0]);
    if ((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) {
      return static_cast<UINT>(ch);
    }
  }
  if (keyName.size() >= 2 && keyName[0] == 'F') {
    int fn = 0;
    bool allDigits = true;
    for (size_t i = 1; i < keyName.size(); ++i) {
      if (keyName[i] < '0' || keyName[i] > '9') {
        allDigits = false;
        break;
      }
      fn = fn * 10 + (keyName[i] - '0');
    }
    if (allDigits && fn >= 1 && fn <= 12) {
      return static_cast<UINT>(VK_F1 + (fn - 1));
    }
  }
  if (keyName == "Space") return VK_SPACE;
  if (keyName == "Tab") return VK_TAB;
  if (keyName == "Backspace") return VK_BACK;
  if (keyName == "Delete") return VK_DELETE;
  if (keyName == "PageUp") return VK_PRIOR;
  if (keyName == "PageDown") return VK_NEXT;
  if (keyName == "Up") return VK_UP;
  if (keyName == "Down") return VK_DOWN;
  if (keyName == "Left") return VK_LEFT;
  if (keyName == "Right") return VK_RIGHT;
  if (keyName == "Minus") return VK_OEM_MINUS;
  if (keyName == "Equal") return VK_OEM_PLUS;
  if (keyName == "BracketLeft") return VK_OEM_4;
  if (keyName == "BracketRight") return VK_OEM_6;
  if (keyName == "Semicolon") return VK_OEM_1;
  if (keyName == "Apostrophe") return VK_OEM_7;
  if (keyName == "Comma") return VK_OEM_COMMA;
  if (keyName == "Period") return VK_OEM_PERIOD;
  if (keyName == "Slash") return VK_OEM_2;
  if (keyName == "Backslash") return VK_OEM_5;
  if (keyName == "Grave") return VK_OEM_3;
  return 0;
}

std::wstring selfExePath() {
  std::wstring buf(MAX_PATH, L'\0');
  for (;;) {
    const DWORD n = GetModuleFileNameW(nullptr, buf.data(), static_cast<DWORD>(buf.size()));
    if (n == 0) return {};
    if (n < buf.size() - 1) {
      buf.resize(n);
      return buf;
    }
    buf.resize(buf.size() * 2);
  }
}

std::wstring findSiblingExePath(const wchar_t* exeName) {
  std::error_code ec;
  const std::wstring self = selfExePath();
  if (!self.empty()) {
    const std::filesystem::path candidate =
        std::filesystem::path(self).parent_path() / exeName;
    if (std::filesystem::is_regular_file(candidate, ec)) {
      return candidate.wstring();
    }
  }
  PWSTR pfRaw = nullptr;
  if (SUCCEEDED(SHGetKnownFolderPath(FOLDERID_ProgramFiles, 0, nullptr, &pfRaw)) &&
      pfRaw != nullptr) {
    const std::filesystem::path candidate =
        std::filesystem::path(pfRaw) / L"ZheGuang" / exeName;
    CoTaskMemFree(pfRaw);
    if (std::filesystem::is_regular_file(candidate, ec)) {
      return candidate.wstring();
    }
  }
  return {};
}

std::wstring findSettingsExePath() { return findSiblingExePath(L"ZheGuangSettings.exe"); }

void appendHomeArgIfSet(std::wstring& cmdLine) {
  const DWORD homeLen = GetEnvironmentVariableW(L"ZHEGUANG_HOME", nullptr, 0);
  if (homeLen > 1) {
    std::wstring home(homeLen, L'\0');
    const DWORD written = GetEnvironmentVariableW(L"ZHEGUANG_HOME", home.data(), homeLen);
    if (written > 0 && written < homeLen) {
      home.resize(written);
      cmdLine += L" --home \"" + home + L"\"";
    }
  }
}

void launchSettingsApp(const std::wstring& extraArgs = {}) {
  const std::wstring exePath = findSettingsExePath();
  if (exePath.empty()) {
    return;
  }
  std::wstring cmdLine = L"\"" + exePath + L"\"";
  appendHomeArgIfSet(cmdLine);
  if (!extraArgs.empty()) {
    cmdLine += L" " + extraArgs;
  }
  STARTUPINFOW si{};
  si.cb = sizeof(si);
  PROCESS_INFORMATION pi{};
  std::vector<wchar_t> cmdBuf(cmdLine.begin(), cmdLine.end());
  cmdBuf.push_back(L'\0');
  if (CreateProcessW(exePath.c_str(), cmdBuf.data(), nullptr, nullptr, FALSE,
                     DETACHED_PROCESS, nullptr, nullptr, &si, &pi)) {
    AllowSetForegroundWindow(pi.dwProcessId);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
  }
}

void launchClipboardPopup(HWND targetHwnd) {
  if (HWND existing = FindWindowW(L"ZheGuangClipboardPopupWindow", nullptr)) {
    PostMessageW(existing, WM_CLOSE, 0, 0);
    return;
  }
  const std::wstring exePath = findSiblingExePath(L"ZheGuangClipboard.exe");
  if (exePath.empty()) {
    launchSettingsApp(L"--tab clipboard");
    return;
  }
  std::wstring cmdLine = L"\"" + exePath + L"\"";
  appendHomeArgIfSet(cmdLine);
  if (targetHwnd != nullptr) {
    cmdLine += L" --target " +
               std::to_wstring(reinterpret_cast<uintptr_t>(targetHwnd));
  }
  AllowSetForegroundWindow(ASFW_ANY);
  STARTUPINFOW si{};
  si.cb = sizeof(si);
  PROCESS_INFORMATION pi{};
  std::vector<wchar_t> cmdBuf(cmdLine.begin(), cmdLine.end());
  cmdBuf.push_back(L'\0');
  if (CreateProcessW(exePath.c_str(), cmdBuf.data(), nullptr, nullptr, FALSE,
                     DETACHED_PROCESS, nullptr, nullptr, &si, &pi)) {
    AllowSetForegroundWindow(pi.dwProcessId);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
  }
}

class Win32UiDispatcher final : public zg::server::IRpcDispatcher {
 public:
  explicit Win32UiDispatcher(zg::server::ServerEngine& engine) : engine_(engine) {
    shutdownEvent_ = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  }

  ~Win32UiDispatcher() override {
    beginShutdown();
    if (shutdownEvent_ != nullptr) {
      CloseHandle(shutdownEvent_);
      shutdownEvent_ = nullptr;
    }
  }

  void setHwnd(HWND hwnd) { hwnd_ = hwnd; }

  void beginShutdown() {
    {
      std::lock_guard<std::mutex> lock(queueMutex_);
      shuttingDown_.store(true);
    }
    if (shutdownEvent_ != nullptr) {
      SetEvent(shutdownEvent_);
    }
    drainPending();
  }

  std::vector<uint8_t> dispatchRequest(uint64_t connectionId,
                                       const zg::ipc::MsgHeader& hdr,
                                       const uint8_t* payload,
                                       size_t payloadLen) override {
    if (shuttingDown_.load() || hwnd_ == nullptr || shutdownEvent_ == nullptr) {
      return {};
    }
    auto ev = acquireThreadEvent();
    if (!ev || ev->handle == nullptr) {
      return {};
    }
    auto task = std::make_shared<Task>();
    task->isDisconnect = false;
    task->connectionId = connectionId;
    task->hdr = hdr;
    if (payload != nullptr && payloadLen > 0) {
      task->payload.assign(payload, payload + payloadLen);
    }
    task->doneEvent = ev;

    {
      std::lock_guard<std::mutex> lock(queueMutex_);
      if (shuttingDown_.load()) {
        return {};
      }
      queue_.push_back(task);
    }
    PostMessageW(hwnd_, WM_APP_IPC_DISPATCH, 0, 0);

    HANDLE waits[2] = {shutdownEvent_, ev->handle};
    const DWORD w = WaitForMultipleObjects(2, waits, FALSE, INFINITE);
    if (w != WAIT_OBJECT_0 + 1) {
      discardThreadEvent();
      return {};
    }
    return std::move(task->response);
  }

  void dispatchDisconnect(uint64_t connectionId) override {
    if (shuttingDown_.load() || hwnd_ == nullptr || shutdownEvent_ == nullptr) {
      return;
    }
    auto ev = acquireThreadEvent();
    if (!ev || ev->handle == nullptr) {
      return;
    }
    auto task = std::make_shared<Task>();
    task->isDisconnect = true;
    task->connectionId = connectionId;
    task->doneEvent = ev;
    {
      std::lock_guard<std::mutex> lock(queueMutex_);
      if (shuttingDown_.load()) {
        return;
      }
      queue_.push_back(task);
    }
    PostMessageW(hwnd_, WM_APP_IPC_DISPATCH, 0, 0);
    HANDLE waits[2] = {shutdownEvent_, ev->handle};
    const DWORD w = WaitForMultipleObjects(2, waits, FALSE, INFINITE);
    if (w != WAIT_OBJECT_0 + 1) {
      discardThreadEvent();
    }
  }

  void drainPending() {
    for (;;) {
      std::shared_ptr<Task> task;
      {
        std::lock_guard<std::mutex> lock(queueMutex_);
        if (queue_.empty()) {
          return;
        }
        task = std::move(queue_.front());
        queue_.pop_front();
      }
      if (!shuttingDown_.load()) {
        if (task->isDisconnect) {
          engine_.onConnectionDisconnected(task->connectionId);
        } else {
          task->response = engine_.handleRequest(
              task->connectionId, task->hdr,
              task->payload.empty() ? nullptr : task->payload.data(),
              task->payload.size());
        }
      }
      if (task->doneEvent && task->doneEvent->handle != nullptr) {
        SetEvent(task->doneEvent->handle);
      }
    }
  }

 private:
  struct EventHandle {
    HANDLE handle = nullptr;
    EventHandle() = default;
    ~EventHandle() {
      if (handle != nullptr) {
        CloseHandle(handle);
      }
    }
    EventHandle(const EventHandle&) = delete;
    EventHandle& operator=(const EventHandle&) = delete;
  };

  static std::shared_ptr<EventHandle>& threadEventSlot() {
    thread_local std::shared_ptr<EventHandle> slot;
    return slot;
  }

  static std::shared_ptr<EventHandle> acquireThreadEvent() {
    auto& slot = threadEventSlot();
    if (!slot || slot->handle == nullptr) {
      slot = std::make_shared<EventHandle>();
      slot->handle = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    } else {
      ResetEvent(slot->handle);
    }
    return slot;
  }

  static void discardThreadEvent() { threadEventSlot().reset(); }

  struct Task {
    bool isDisconnect = false;
    uint64_t connectionId = 0;
    zg::ipc::MsgHeader hdr{};
    std::vector<uint8_t> payload;
    std::vector<uint8_t> response;
    std::shared_ptr<EventHandle> doneEvent;
  };

  zg::server::ServerEngine& engine_;
  HWND hwnd_ = nullptr;
  HANDLE shutdownEvent_ = nullptr;
  std::atomic<bool> shuttingDown_{false};
  std::mutex queueMutex_;
  std::deque<std::shared_ptr<Task>> queue_;
};

struct AppWindowState {
  zg::server::ServerEngine* engine = nullptr;
  Win32UiDispatcher* dispatcher = nullptr;
  zg::server::D2dPopupWindow* popup = nullptr;
  zg::server::D2dStatusBarWindow* statusBar = nullptr;
  zg::server::PipeServer* pipeServer = nullptr;
  uint32_t idleTicks = 0;
  std::string registeredClipboardHotKeySpec;
  bool clipboardHotKeyRegistered = false;
  std::string registeredVoiceModeHotKeySpec;
  bool voiceModeHotKeyRegistered = false;
  std::mutex speechEvMutex;
  std::deque<zg::server::SpeechEvent> speechEvents;
};

void syncVoiceModeHotKey(HWND hwnd, AppWindowState& app) {
  if (hwnd == nullptr || app.engine == nullptr) {
    return;
  }
  const std::string desired =
      app.engine->settings().voiceEnabled
          ? zg::normalizeShortcut(app.engine->settings().voiceModeShortcut)
          : std::string("none");
  if (desired == app.registeredVoiceModeHotKeySpec) {
    return;
  }
  if (app.voiceModeHotKeyRegistered) {
    UnregisterHotKey(hwnd, kHotKeyVoiceModeId);
    app.voiceModeHotKeyRegistered = false;
  }
  app.registeredVoiceModeHotKeySpec = desired;

  const auto parsed = zg::parseShortcut(desired);
  if (!parsed.has_value()) {
    return;
  }
  UINT mods = MOD_NOREPEAT;
  if (parsed->ctrl) mods |= MOD_CONTROL;
  if (parsed->alt) mods |= MOD_ALT;
  if (parsed->shift) mods |= MOD_SHIFT;
  if (parsed->super) mods |= MOD_WIN;
  const UINT vk = winVkFromShortcutKeyName(parsed->key);
  if (vk == 0 || (mods & (MOD_CONTROL | MOD_ALT | MOD_SHIFT | MOD_WIN)) == 0) {
    return;
  }
  app.voiceModeHotKeyRegistered = (RegisterHotKey(hwnd, kHotKeyVoiceModeId, mods, vk) != FALSE);
}

void syncClipboardHotKey(HWND hwnd, AppWindowState& app) {
  if (hwnd == nullptr || app.engine == nullptr) {
    return;
  }
  const std::string desired = zg::normalizeShortcut(app.engine->settings().clipboardShortcut);
  if (desired == app.registeredClipboardHotKeySpec) {
    return;
  }
  if (app.clipboardHotKeyRegistered) {
    UnregisterHotKey(hwnd, kHotKeyClipboardId);
    app.clipboardHotKeyRegistered = false;
  }
  app.registeredClipboardHotKeySpec = desired;

  const auto parsed = zg::parseShortcut(desired);
  if (!parsed.has_value()) {
    return;
  }
  UINT mods = MOD_NOREPEAT;
  if (parsed->ctrl) mods |= MOD_CONTROL;
  if (parsed->alt) mods |= MOD_ALT;
  if (parsed->shift) mods |= MOD_SHIFT;
  if (parsed->super) mods |= MOD_WIN;
  const UINT vk = winVkFromShortcutKeyName(parsed->key);
  if (vk == 0 || (mods & (MOD_CONTROL | MOD_ALT | MOD_SHIFT | MOD_WIN)) == 0) {
    return;
  }
  app.clipboardHotKeyRegistered = (RegisterHotKey(hwnd, kHotKeyClipboardId, mods, vk) != FALSE);
}

LRESULT CALLBACK ServerWndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
  auto* app = reinterpret_cast<AppWindowState*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
  switch (msg) {
    case WM_NCCREATE: {
      const auto* cs = reinterpret_cast<const CREATESTRUCTW*>(lp);
      SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(cs->lpCreateParams));
      return TRUE;
    }
    case WM_APP_IPC_DISPATCH:
      if (app && app->dispatcher) {
        app->dispatcher->drainPending();
      }
      return 0;
    case WM_APP_GUESS_READY:
      if (app && app->engine) {
        app->engine->onGuessReady();
      }
      return 0;
    case WM_APP_SPEECH_EVENT:
      if (app && app->engine) {
        std::deque<zg::server::SpeechEvent> batch;
        {
          std::lock_guard<std::mutex> lock(app->speechEvMutex);
          batch.swap(app->speechEvents);
        }
        for (const auto& ev : batch) {
          app->engine->onSpeechEvent(ev);
        }
      }
      return 0;
    case WM_TIMER:
      if (wp == kTimerVoiceTickId && app && app->engine) {
        app->engine->onVoiceTick();
        return 0;
      }
      if (wp == kTimerWarmupId && app) {
        KillTimer(hwnd, kTimerWarmupId);
        if (app->dispatcher) {
          app->dispatcher->drainPending();
        }
        if (app->popup) {
          app->popup->warmup();
        }
        if (app->statusBar) {
          app->statusBar->warmup();
        }
        return 0;
      }
      if (wp == kTimerIdleId && app) {
        if (app->engine) {
          app->engine->onIdleTick();
          syncClipboardHotKey(hwnd, *app);
          syncVoiceModeHotKey(hwnd, *app);
        }
        ++app->idleTicks;
        if (app->statusBar && (app->idleTicks % 10u) == 0u) {
          app->statusBar->refreshFullscreenState();
        }
        // Periodically join finished pipe worker threads so closed apps release stack memory promptly.
        if (app->pipeServer && (app->idleTicks % 50u) == 0u) {
          app->pipeServer->reapFinishedClients();
        }
      }
      return 0;
    case WM_SETTINGCHANGE:
      if (app && app->engine) {
        const auto* area = reinterpret_cast<const wchar_t*>(lp);
        if (area == nullptr || _wcsicmp(area, L"ImmersiveColorSet") == 0 ||
            _wcsicmp(area, L"WindowsThemeElement") == 0) {
          app->engine->onSkinSettingChange();
        }
      }
      return 0;
    case WM_CLIPBOARDUPDATE:
      if (app && app->engine) {
        app->engine->onClipboardUpdate();
      }
      return 0;
    case WM_HOTKEY:
      if (wp == static_cast<WPARAM>(kHotKeyClipboardId)) {
        launchClipboardPopup(GetForegroundWindow());
      } else if (wp == static_cast<WPARAM>(kHotKeyVoiceModeId)) {
        if (app && app->engine) {
          app->engine->toggleVoiceMode();
        }
      }
      return 0;
    case WM_COMMAND:
      switch (LOWORD(wp)) {
        case zg::server::TrayIcon::kCmdModeAscii:
          if (app && app->engine) {
            app->engine->switchInputModeFromMenu(/*asciiMode=*/true, {});
          }
          return 0;
        case zg::server::TrayIcon::kCmdModePinyin:
          if (app && app->engine) {
            app->engine->switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_pinyin");
          }
          return 0;
        case zg::server::TrayIcon::kCmdToggleDoublePinyin:
          if (app && app->engine) {
            app->engine->toggleDoublePinyinFromMenu();
          }
          return 0;
        case zg::server::TrayIcon::kCmdModeFlypy:
          if (app && app->engine) {
            app->engine->switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_flypy");
          }
          return 0;
        case zg::server::TrayIcon::kCmdModeZiranma:
          if (app && app->engine) {
            app->engine->switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_ziranma");
          }
          return 0;
        case zg::server::TrayIcon::kCmdModeMicrosoft:
          if (app && app->engine) {
            app->engine->switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_microsoft");
          }
          return 0;
        case zg::server::TrayIcon::kCmdModeWubi86:
          if (app && app->engine) {
            app->engine->switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_wubi86");
          }
          return 0;
        case zg::server::TrayIcon::kCmdModeWubi86Pinyin:
          if (app && app->engine) {
            app->engine->switchInputModeFromMenu(/*asciiMode=*/false, "zheguang_wubi86_pinyin");
          }
          return 0;
        case zg::server::TrayIcon::kCmdTogglePunct:
          if (app && app->engine) {
            app->engine->toggleChinesePunctFromMenu();
          }
          return 0;
        case zg::server::TrayIcon::kCmdToggleTraditional:
          if (app && app->engine) {
            app->engine->toggleTraditionalFromMenu();
          }
          return 0;
        case zg::server::TrayIcon::kCmdToggleEmoji:
          if (app && app->engine) {
            app->engine->toggleEmojiFromMenu();
          }
          return 0;
        case zg::server::TrayIcon::kCmdToggleFullShape:
          if (app && app->engine) {
            app->engine->toggleFullShapeFromMenu();
          }
          return 0;
        case zg::server::TrayIcon::kCmdToggleVoiceMode:
          if (app && app->engine) {
            app->engine->toggleVoiceMode();
          }
          return 0;
        case zg::server::TrayIcon::kCmdVoiceSettings:
          launchSettingsApp(L"--tab voice");
          return 0;
        case zg::server::TrayIcon::kCmdClipboard: {
          HWND prevFg = reinterpret_cast<HWND>(lp);
          launchClipboardPopup(prevFg != nullptr ? prevFg : GetForegroundWindow());
          return 0;
        }
        case zg::server::TrayIcon::kCmdSettings:
          launchSettingsApp();
          return 0;
        case zg::server::TrayIcon::kCmdAppearance:
          launchSettingsApp(L"--tab appearance");
          return 0;
        case zg::server::TrayIcon::kCmdDeploy:
          if (app && app->engine) {
            app->engine->triggerManualDeploy();
          }
          return 0;
        case zg::server::TrayIcon::kCmdExit:
          DestroyWindow(hwnd);
          return 0;
        default:
          break;
      }
      break;
    case WM_QUERYENDSESSION:
      return TRUE;
    case WM_ENDSESSION:
      if (wp != FALSE) {
        DestroyWindow(hwnd);
      }
      return 0;
    case WM_CLOSE:
      DestroyWindow(hwnd);
      return 0;
    case WM_DESTROY:
      if (app && app->clipboardHotKeyRegistered) {
        UnregisterHotKey(hwnd, kHotKeyClipboardId);
        app->clipboardHotKeyRegistered = false;
      }
      if (app && app->voiceModeHotKeyRegistered) {
        UnregisterHotKey(hwnd, kHotKeyVoiceModeId);
        app->voiceModeHotKeyRegistered = false;
      }
      RemoveClipboardFormatListener(hwnd);
      PostQuitMessage(0);
      return 0;
    default:
      break;
  }
  return DefWindowProcW(hwnd, msg, wp, lp);
}

}  // namespace

int WINAPI WinMain(HINSTANCE hInstance, HINSTANCE, LPSTR, int) {
  int argc = 0;
  LPWSTR* argv = CommandLineToArgvW(GetCommandLineW(), &argc);
  std::wstring homeOverride;
  bool doRegisterAutostart = false;
  bool doUnregisterAutostart = false;
  bool doEnableTip = false;

  if (argv != nullptr) {
    for (int i = 1; i < argc; ++i) {
      const std::wstring arg = argv[i];
      if (arg == L"--home" && i + 1 < argc) {
        homeOverride = argv[++i];
      } else if (arg == L"--register-autostart") {
        doRegisterAutostart = true;
      } else if (arg == L"--unregister-autostart") {
        doUnregisterAutostart = true;
      } else if (arg == L"--enable-tip") {
        doEnableTip = true;
      }
    }
    LocalFree(argv);
  }

  if (doRegisterAutostart) {
    return zg::server::registerAutostart(selfExePath()) ? 0 : 1;
  }
  if (doUnregisterAutostart) {
    return zg::server::unregisterAutostart() ? 0 : 1;
  }

  if (doEnableTip) {
    using InstallLayoutOrTipFn = BOOL(WINAPI*)(LPCWSTR psz, DWORD dwFlags);
    if (HMODULE hInput = LoadLibraryW(L"input.dll")) {
      auto fn = reinterpret_cast<InstallLayoutOrTipFn>(
          GetProcAddress(hInput, "InstallLayoutOrTip"));
      if (fn) {
        fn(L"0804:{77C8A9E0-5E1B-4D4A-9B01-770000000001}{77C8A9E0-5E1B-4D4A-9B01-770000000002}", 0);
      }
      FreeLibrary(hInput);
    }
  }

  if (!homeOverride.empty()) {
    SetEnvironmentVariableW(L"ZHEGUANG_HOME", homeOverride.c_str());
  }

  // Prevent TSF / IMM32 from ever loading ZheGuangTSF into ZheGuangServer.exe itself.
  ImmDisableIME(static_cast<DWORD>(-1));
  ImmDisableTextFrameService(static_cast<DWORD>(-1));

  SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
  const HRESULT comHr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);

  // Single-instance per-user per-session mutex.
  const std::wstring mutexName = zg::ipc::buildMutexName();
  HANDLE hMutex = CreateMutexW(nullptr, FALSE, mutexName.c_str());
  if (hMutex == nullptr) {
    if (SUCCEEDED(comHr)) CoUninitialize();
    if (GetLastError() == ERROR_ACCESS_DENIED) {
      return 0;
    }
    std::fprintf(stderr, "Failed to create single-instance mutex (%lu)\n", GetLastError());
    return 1;
  }
  if (GetLastError() == ERROR_ALREADY_EXISTS) {
    CloseHandle(hMutex);
    if (SUCCEEDED(comHr)) CoUninitialize();
    return 0;
  }

  zg::server::ServerEngine engine;
  engine.setSyncBridge(std::make_unique<zg::server::Win32SyncBridge>());
  auto speechBridge = std::make_unique<zg::server::Win32SpeechBridge>();
  auto* speechBridgeRaw = speechBridge.get();
  engine.setSpeechBridge(std::move(speechBridge));
  engine.setOpenVoiceSettingsCallback([]() { launchSettingsApp(L"--tab voice"); });
  // Defer heavy Rime/pipeline startup to the background worker so PipeServer starts
  // listening immediately and never stalls explorer.exe / TSF clients during cold boot.
  if (!engine.initialize(/*deferStartupWork=*/true)) {
    std::fprintf(stderr, "ServerEngine initialization failed\n");
    CloseHandle(hMutex);
    if (SUCCEEDED(comHr)) CoUninitialize();
    return 1;
  }
  auto popupWindow = std::make_unique<zg::server::D2dPopupWindow>(engine, hInstance);
  auto* popupRaw = popupWindow.get();
  engine.setPopupPresenter(std::move(popupWindow));

  auto voiceBall = std::make_unique<zg::server::D2dVoiceBallWindow>(engine, hInstance);
  auto* voiceBallRaw = voiceBall.get();
  engine.setVoiceBallPresenter(std::move(voiceBall));

  class StatusBarBridge final : public zg::server::IStatusBarActions {
   public:
    explicit StatusBarBridge(zg::server::ServerEngine& eng) : eng_(eng) {}
    void onStatusBarToggleAscii() override {
      const auto st = eng_.trayMenuStateThreadSafe();
      eng_.switchInputModeFromMenu(!st.asciiMode, {});
    }
    void onStatusBarTogglePunct() override { eng_.toggleChinesePunctFromMenu(); }
    void onStatusBarToggleTraditional() override { eng_.toggleTraditionalFromMenu(); }
    void onStatusBarToggleFullShape() override { eng_.toggleFullShapeFromMenu(); }
    void onStatusBarToggleVoiceMode() override { eng_.toggleVoiceMode(); }
    void onStatusBarOpenVoiceSettings() override { launchSettingsApp(L"--tab voice"); }
    void onStatusBarOpenAppearance() override { launchSettingsApp(L"--tab appearance"); }
    void onStatusBarOpenClipboard(HWND prevFg) override {
      launchClipboardPopup(prevFg != nullptr ? prevFg : GetForegroundWindow());
    }
    void onStatusBarOpenSettings() override { launchSettingsApp(); }
    void onStatusBarHide() override {
      eng_.saveSkinKeysFromUi({{"skin_statusbar_mode", "off"}});
    }
    void onStatusBarPositionChanged(int x, int y) override {
      eng_.saveSkinKeysFromUi({
          {"skin_statusbar_x", std::to_string(x)},
          {"skin_statusbar_y", std::to_string(y)},
      });
    }

   private:
    zg::server::ServerEngine& eng_;
  };

  StatusBarBridge statusBarBridge(engine);
  auto statusBar = std::make_unique<zg::server::D2dStatusBarWindow>(statusBarBridge, hInstance);
  statusBar->setImeActive(false);
  statusBar->setFullscreenChangedCallback(
      [vb = voiceBallRaw](bool hidden) { vb->setHiddenForFullscreen(hidden); });
  engine.setStatusBarCallbacks(
      [sb = statusBar.get()](const zg::server::TrayMenuState& st) {
        zg::server::StatusBarUiState ui;
        ui.imeActive = st.imeActive;
        ui.asciiMode = st.asciiMode;
        ui.chinesePunct = st.chinesePunct;
        ui.traditional = st.traditional;
        ui.fullShape = st.fullShape;
        ui.voiceShowMic = st.voiceEnabled && st.voiceShowStatusBarMic;
        ui.voiceModeActive = st.voiceModeActive;
        sb->updateState(ui);
      },
      [sb = statusBar.get()]() { sb->onSkinSettingsChanged(); });

  Win32UiDispatcher dispatcher(engine);
  zg::server::TrayIcon tray;
  AppWindowState appState{&engine, &dispatcher, popupRaw, statusBar.get()};

  WNDCLASSEXW wc{};
  wc.cbSize = sizeof(wc);
  wc.lpfnWndProc = ServerWndProc;
  wc.hInstance = hInstance;
  wc.lpszClassName = L"ZheGuangServerHiddenWindow";
  if (!RegisterClassExW(&wc)) {
    std::fprintf(stderr, "RegisterClassExW failed (%lu)\n", GetLastError());
    engine.setStatusBarCallbacks({}, {});
    statusBar.reset();
    engine.setPopupPresenter(std::make_unique<zg::server::NullPopupPresenter>());
    engine.shutdown();
    CloseHandle(hMutex);
    if (SUCCEEDED(comHr)) CoUninitialize();
    return 1;
  }

  // Hidden top-level WS_POPUP window (never shown) receives WM_SETTINGCHANGE, WM_TIMER,
  // WM_CLIPBOARDUPDATE, tray callbacks, and PostMessageW marshaling.
  HWND hwnd = CreateWindowExW(
      WS_EX_TOOLWINDOW, wc.lpszClassName, L"ZheGuangServer", WS_POPUP,
      0, 0, 0, 0, nullptr, nullptr, hInstance, &appState);
  if (hwnd == nullptr) {
    std::fprintf(stderr, "CreateWindowExW failed (%lu)\n", GetLastError());
    engine.setStatusBarCallbacks({}, {});
    statusBar.reset();
    engine.setPopupPresenter(std::make_unique<zg::server::NullPopupPresenter>());
    engine.shutdown();
    CloseHandle(hMutex);
    if (SUCCEEDED(comHr)) CoUninitialize();
    return 1;
  }

  dispatcher.setHwnd(hwnd);
  engine.setGuessWakeCallback([hwnd]() { PostMessageW(hwnd, WM_APP_GUESS_READY, 0, 0); });
  engine.setVoiceTickWakeCallback([hwnd](bool active) {
    if (active) {
      SetTimer(hwnd, kTimerVoiceTickId, kTimerVoiceTickMs, nullptr);
    } else {
      KillTimer(hwnd, kTimerVoiceTickId);
    }
  });
  speechBridgeRaw->setEventCallback([hwnd, &appState](const zg::server::SpeechEvent& ev) {
    {
      std::lock_guard<std::mutex> lock(appState.speechEvMutex);
      appState.speechEvents.push_back(ev);
    }
    PostMessageW(hwnd, WM_APP_SPEECH_EVENT, 0, 0);
  });
  AddClipboardFormatListener(hwnd);
  syncClipboardHotKey(hwnd, appState);
  syncVoiceModeHotKey(hwnd, appState);

  zg::server::PipeServer pipeServer(
      zg::ipc::buildPipeName(), zg::ipc::buildPipeSddl(), dispatcher);
  if (!pipeServer.start()) {
    std::fprintf(stderr, "PipeServer start failed (%lu)\n", GetLastError());
    engine.setGuessWakeCallback({});
    DestroyWindow(hwnd);
    engine.setStatusBarCallbacks({}, {});
    statusBar.reset();
    engine.setPopupPresenter(std::make_unique<zg::server::NullPopupPresenter>());
    engine.shutdown();
    CloseHandle(hMutex);
    if (SUCCEEDED(comHr)) CoUninitialize();
    return 1;
  }
  appState.pipeServer = &pipeServer;

  // Tray runs on its own thread (non-fatal in headless Session 0 CI environments).
  tray.start(hwnd, hInstance, engine.showTrayIcon(),
             [&engine]() { return engine.trayMenuStateThreadSafe(); });
  engine.setTrayVisibilityCallback([&tray](bool visible) { tray.setVisible(visible); });
  SetTimer(hwnd, kTimerIdleId, kTimerIdleMs, nullptr);
  // Warm up D2D/DirectWrite/WIC & active skin bitmaps after a brief 30ms delay so
  // on-demand startup serves the first IPC frame immediately while autostart is fully hot.
  SetTimer(hwnd, kTimerWarmupId, kTimerWarmupMs, nullptr);

  MSG msg{};
  while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
    TranslateMessage(&msg);
    DispatchMessageW(&msg);
  }

  KillTimer(hwnd, kTimerVoiceTickId);
  KillTimer(hwnd, kTimerWarmupId);
  KillTimer(hwnd, kTimerIdleId);
  speechBridgeRaw->setEventCallback({});
  engine.setVoiceTickWakeCallback({});
  engine.setGuessWakeCallback({});
  appState.pipeServer = nullptr;
  engine.setTrayVisibilityCallback({});
  tray.stop();
  dispatcher.beginShutdown();
  pipeServer.stop();
  appState.popup = nullptr;
  appState.statusBar = nullptr;
  engine.setStatusBarCallbacks({}, {});
  statusBar->setFullscreenChangedCallback({});
  statusBar.reset();
  engine.setVoiceBallPresenter(std::make_unique<zg::server::NullVoiceBallPresenter>());
  engine.setPopupPresenter(std::make_unique<zg::server::NullPopupPresenter>());
  engine.shutdown();
  CloseHandle(hMutex);
  if (SUCCEEDED(comHr)) CoUninitialize();
  return 0;
}
