// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Maps Cocoa NSEvent (keyDown / flagsChanged) into zg::ipc::WireKeyEvent and
// decides when system / terminal shortcuts should pass straight through to macOS.

#ifndef ZG_MACOS_IMK_MAC_KEY_MAP_H_
#define ZG_MACOS_IMK_MAC_KEY_MAP_H_

#import <Cocoa/Cocoa.h>
#include <cstdint>

#include "core/settings.h"
#include "ipc_protocol.h"

namespace zg::macos {

// Maps a macOS Carbon virtual keyCode to a Win32 VK_* constant (0 if unmapped).
uint16_t winVkFromMacKeyCode(uint16_t keyCode);

// Returns true if the event is a Cmd+* shortcut or an unbound Ctrl+* shortcut
// that macOS or the target app (Terminal, Emacs keybindings, etc.) expects to handle.
bool shouldPassthroughSystemShortcut(NSEvent* event, const zg::Settings& settings);

// Returns true if the keyDown event matches the configured clipboard history popup shortcut.
bool isClipboardShortcutEvent(NSEvent* event, const zg::Settings& settings);

// Converts a Cocoa keyDown or flagsChanged event into a WireKeyEvent for ServerEngine.
zg::ipc::WireKeyEvent translateMacKeyEvent(NSEvent* event,
                                           uint16_t vkOverride = 0,
                                           uint32_t extraMods = 0);

// Returns true if `keyCode` is Left/Right Shift or Left/Right Control, and sets `outVk`.
bool isShiftOrCtrlModifierKeyCode(uint16_t keyCode, uint16_t* outVk);

}  // namespace zg::macos

#endif  // ZG_MACOS_IMK_MAC_KEY_MAP_H_
