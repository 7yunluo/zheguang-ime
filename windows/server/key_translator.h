// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Translates Win32 WireKeyEvent (charCode / vkCode / mods) into zg::KeyKind + Rime keysym.
// Printable ASCII charCode (0x20..0x7E) is inspected FIRST because probes/clients may set
// vkCode = char[0] (e.g., 'n' -> 0x6E = VK_DECIMAL).

#ifndef ZG_WINDOWS_SERVER_KEY_TRANSLATOR_H_
#define ZG_WINDOWS_SERVER_KEY_TRANSLATOR_H_

#include <cstdint>

#include "core/keys.h"
#include "ipc_protocol.h"

namespace zg::server {

struct TranslatedKey {
  zg::KeyKind kind = zg::KeyKind::None;
  uint32_t sym = 0;  // X11-compatible keysym used by zg::decideKey, RimeEngine, and stats
  uint16_t vkCode = 0;  // Win32 Virtual-Key code used for custom shortcut matching
  bool isShiftKey = false;
  bool isShiftTap = false;
  bool isCtrlKey = false;
  bool isCtrlTap = false;
  bool isKeyUp = false;
  bool isKeyRepeat = false;
  bool isVoiceKey = false;
  bool shift = false;
  bool ctrl = false;
  bool alt = false;
  bool super = false;
  bool capsLock = false;
};

TranslatedKey translateKey(const zg::ipc::WireKeyEvent& ev);
bool isPunctuationChar(uint32_t sym);

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_KEY_TRANSLATOR_H_
