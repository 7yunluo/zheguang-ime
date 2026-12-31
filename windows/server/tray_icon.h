// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// System tray icon & context menu on a dedicated UI thread (decoupled from TSF IPC
// dispatch so SetForegroundWindow / TrackPopupMenuEx can never deadlock Explorer or
// TSF clients on Windows 11). Non-fatal in headless Session 0.

#ifndef ZG_WINDOWS_SERVER_TRAY_ICON_H_
#define ZG_WINDOWS_SERVER_TRAY_ICON_H_

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <guiddef.h>
#include <windows.h>
#endif

#include <atomic>
#include <functional>
#include <string>
#include <thread>

namespace zg::server {

struct TrayMenuState {
  bool imeActive = false;
  bool asciiMode = false;
  std::string schema = "zheguang_pinyin";
  bool chinesePunct = true;
  bool traditional = false;
  bool emoji = true;
  bool fullShape = false;
  bool voiceEnabled = true;
  bool voiceShowStatusBarMic = true;
  bool voiceModeActive = false;
};

#ifdef _WIN32
class TrayIcon {
 public:
  static constexpr UINT kCmdDeploy = 1001;
  static constexpr UINT kCmdExit = 1002;
  static constexpr UINT kCmdSettings = 1003;
  static constexpr UINT kCmdToggleTraditional = 1004;
  static constexpr UINT kCmdModeAscii = 1005;
  static constexpr UINT kCmdModePinyin = 1006;
  static constexpr UINT kCmdToggleDoublePinyin = 1007;
  static constexpr UINT kCmdModeFlypy = 1008;
  static constexpr UINT kCmdModeZiranma = 1009;
  static constexpr UINT kCmdModeMicrosoft = 1010;
  static constexpr UINT kCmdTogglePunct = 1011;
  static constexpr UINT kCmdToggleEmoji = 1012;
  static constexpr UINT kCmdToggleFullShape = 1013;
  static constexpr UINT kCmdAppearance = 1014;
  static constexpr UINT kCmdClipboard = 1015;
  static constexpr UINT kCmdToggleVoiceMode = 1016;
  static constexpr UINT kCmdVoiceSettings = 1017;
  static constexpr UINT kCmdModeWubi86 = 1018;
  static constexpr UINT kCmdModeWubi86Pinyin = 1019;

  TrayIcon() = default;
  ~TrayIcon();

  TrayIcon(const TrayIcon&) = delete;
  TrayIcon& operator=(const TrayIcon&) = delete;

  // Starts the dedicated tray thread and optionally registers the tray icon.
  // Commands selected from the menu are posted asynchronously to serverHwnd via WM_COMMAND.
  // Returns true if the tray thread started cleanly (tray icon itself is non-fatal in Session 0).
  bool start(HWND serverHwnd, HINSTANCE hInstance, bool initialVisible,
             std::function<TrayMenuState()> stateFn);
  void setVisible(bool visible);
  void stop();

 private:
  static LRESULT CALLBACK trayWndProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp);

  void threadMain(HANDLE readyEvent);
  void purgeStaleGuidIcon(HWND hwnd) const;
  bool addIcon(HWND hwnd);
  void removeIcon();
  void showContextMenu(HWND hwnd);

  HWND serverHwnd_ = nullptr;
  HINSTANCE hInstance_ = nullptr;
  std::function<TrayMenuState()> stateFn_;
  std::thread trayThread_;
  std::atomic<HWND> trayHwnd_{nullptr};
  std::atomic<bool> desiredVisible_{true};
  UINT id_ = 1;
  UINT taskbarCreatedMsg_ = 0;
  GUID trayGuid_{};
  bool hasTrayGuid_ = false;
  bool visible_ = true;
  bool added_ = false;
  bool addedWithGuid_ = false;
  bool menuOpen_ = false;
  bool menuPending_ = false;
};
#endif  // _WIN32

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_TRAY_ICON_H_
