// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Minimal Win32 geometry & VK_* compatibility layer so portable desktop server
// modules (d2d_popup_layout, key_translator, server_engine) compile on macOS/POSIX
// without altering any Windows code paths.

#ifndef ZG_WINDOWS_SERVER_WIN32_COMPAT_H_
#define ZG_WINDOWS_SERVER_WIN32_COMPAT_H_

#ifdef _WIN32

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#else  // !_WIN32

#include <cstdint>

using UINT = uint32_t;
using LONG = int32_t;

struct RECT {
  LONG left = 0;
  LONG top = 0;
  LONG right = 0;
  LONG bottom = 0;
};

inline constexpr uint16_t VK_BACK = 0x08u;
inline constexpr uint16_t VK_TAB = 0x09u;
inline constexpr uint16_t VK_RETURN = 0x0Du;
inline constexpr uint16_t VK_SHIFT = 0x10u;
inline constexpr uint16_t VK_CONTROL = 0x11u;
inline constexpr uint16_t VK_MENU = 0x12u;
inline constexpr uint16_t VK_CAPITAL = 0x14u;
inline constexpr uint16_t VK_ESCAPE = 0x1Bu;
inline constexpr uint16_t VK_SPACE = 0x20u;
inline constexpr uint16_t VK_PRIOR = 0x21u;
inline constexpr uint16_t VK_NEXT = 0x22u;
inline constexpr uint16_t VK_END = 0x23u;
inline constexpr uint16_t VK_HOME = 0x24u;
inline constexpr uint16_t VK_LEFT = 0x25u;
inline constexpr uint16_t VK_UP = 0x26u;
inline constexpr uint16_t VK_RIGHT = 0x27u;
inline constexpr uint16_t VK_DOWN = 0x28u;
inline constexpr uint16_t VK_DELETE = 0x2Eu;
inline constexpr uint16_t VK_LWIN = 0x5Bu;
inline constexpr uint16_t VK_RWIN = 0x5Cu;
inline constexpr uint16_t VK_NUMPAD0 = 0x60u;
inline constexpr uint16_t VK_NUMPAD1 = 0x61u;
inline constexpr uint16_t VK_NUMPAD2 = 0x62u;
inline constexpr uint16_t VK_NUMPAD3 = 0x63u;
inline constexpr uint16_t VK_NUMPAD4 = 0x64u;
inline constexpr uint16_t VK_NUMPAD5 = 0x65u;
inline constexpr uint16_t VK_NUMPAD6 = 0x66u;
inline constexpr uint16_t VK_NUMPAD7 = 0x67u;
inline constexpr uint16_t VK_NUMPAD8 = 0x68u;
inline constexpr uint16_t VK_NUMPAD9 = 0x69u;
inline constexpr uint16_t VK_F1 = 0x70u;
inline constexpr uint16_t VK_F2 = 0x71u;
inline constexpr uint16_t VK_F3 = 0x72u;
inline constexpr uint16_t VK_F4 = 0x73u;
inline constexpr uint16_t VK_F5 = 0x74u;
inline constexpr uint16_t VK_F6 = 0x75u;
inline constexpr uint16_t VK_F7 = 0x76u;
inline constexpr uint16_t VK_F8 = 0x77u;
inline constexpr uint16_t VK_F9 = 0x78u;
inline constexpr uint16_t VK_F10 = 0x79u;
inline constexpr uint16_t VK_F11 = 0x7Au;
inline constexpr uint16_t VK_F12 = 0x7Bu;
inline constexpr uint16_t VK_NUMLOCK = 0x90u;
inline constexpr uint16_t VK_SCROLL = 0x91u;
inline constexpr uint16_t VK_LSHIFT = 0xA0u;
inline constexpr uint16_t VK_RSHIFT = 0xA1u;
inline constexpr uint16_t VK_LCONTROL = 0xA2u;
inline constexpr uint16_t VK_RCONTROL = 0xA3u;
inline constexpr uint16_t VK_LMENU = 0xA4u;
inline constexpr uint16_t VK_RMENU = 0xA5u;
inline constexpr uint16_t VK_OEM_1 = 0xBAu;
inline constexpr uint16_t VK_OEM_PLUS = 0xBBu;
inline constexpr uint16_t VK_OEM_COMMA = 0xBCu;
inline constexpr uint16_t VK_OEM_MINUS = 0xBDu;
inline constexpr uint16_t VK_OEM_PERIOD = 0xBEu;
inline constexpr uint16_t VK_OEM_2 = 0xBFu;
inline constexpr uint16_t VK_OEM_3 = 0xC0u;
inline constexpr uint16_t VK_OEM_4 = 0xDBu;
inline constexpr uint16_t VK_OEM_5 = 0xDCu;
inline constexpr uint16_t VK_OEM_6 = 0xDDu;
inline constexpr uint16_t VK_OEM_7 = 0xDEu;

#endif  // _WIN32

#endif  // ZG_WINDOWS_SERVER_WIN32_COMPAT_H_
