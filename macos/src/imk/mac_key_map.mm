// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "imk/mac_key_map.h"

#include <Carbon/Carbon.h>

#include "core/shortcut.h"
#include "win32_compat.h"

namespace zg::macos {
namespace {

uint32_t modsFromNSEventFlags(NSEventModifierFlags flags) {
  uint32_t mods = 0;
  if (flags & NSEventModifierFlagShift) {
    mods |= zg::ipc::kModShift;
  }
  if (flags & NSEventModifierFlagControl) {
    mods |= zg::ipc::kModCtrl;
  }
  if (flags & NSEventModifierFlagOption) {
    mods |= zg::ipc::kModAlt;
  }
  if (flags & NSEventModifierFlagCommand) {
    mods |= zg::ipc::kModSuper;
  }
  if (flags & NSEventModifierFlagCapsLock) {
    mods |= zg::ipc::kModCapsLock;
  }
  return mods;
}

bool isConfiguredCustomShortcut(NSEvent* event, const zg::Settings& settings) {
  if (!event) {
    return false;
  }
  const NSEventModifierFlags flags = event.modifierFlags;
  const bool ctrl = (flags & NSEventModifierFlagControl) != 0;
  const bool alt = (flags & NSEventModifierFlagOption) != 0;
  const bool shift = (flags & NSEventModifierFlagShift) != 0;
  const bool super = (flags & NSEventModifierFlagCommand) != 0;
  const uint16_t keyCode = event.keyCode;

  if (ctrl && !alt && !shift && !super) {
    const std::string delSpec = zg::normalizeDeleteCandidateShortcut(settings.deleteCandidateShortcut);
    if (delSpec == "ctrl_digits" || delSpec == "both") {
      const std::string keyName = zg::keyNameFromMacKeyCode(keyCode);
      if (keyName.size() == 1 && keyName[0] >= '0' && keyName[0] <= '9') {
        return true;
      }
    }
    if ((delSpec == "ctrl_delete" || delSpec == "both") &&
        (keyCode == kVK_Delete || keyCode == kVK_ForwardDelete)) {
      return true;
    }
  }

  auto matches = [&](const std::string& spec) -> bool {
    if (spec.empty() || spec == "none") {
      return false;
    }
    return zg::matchesShortcutMacKeyCode(spec, ctrl, alt, shift, super, keyCode);
  };

  if (matches(settings.deleteCandidateShortcut) ||
      matches(settings.traditionalShortcut) ||
      matches(settings.fullShapeShortcut) ||
      matches(settings.chinesePunctShortcut) ||
      matches(settings.clipboardShortcut)) {
    return true;
  }
  if (zg::matchesPagingShortcutListMacKeyCode(settings.pagePrevShortcuts, ctrl, alt, shift,
                                              super, keyCode) ||
      zg::matchesPagingShortcutListMacKeyCode(settings.pageNextShortcuts, ctrl, alt, shift,
                                              super, keyCode)) {
    return true;
  }
  if (!zg::isSoloModifierShortcut(settings.asciiModeShortcut) &&
      matches(settings.asciiModeShortcut)) {
    return true;
  }
  return false;
}

}  // namespace

bool isClipboardShortcutEvent(NSEvent* event, const zg::Settings& settings) {
  if (!event || event.type != NSEventTypeKeyDown) {
    return false;
  }
  const std::string& spec = settings.clipboardShortcut;
  if (spec.empty() || spec == "none") {
    return false;
  }
  const NSEventModifierFlags flags = event.modifierFlags;
  const bool ctrl = (flags & NSEventModifierFlagControl) != 0;
  const bool alt = (flags & NSEventModifierFlagOption) != 0;
  const bool shift = (flags & NSEventModifierFlagShift) != 0;
  const bool super = (flags & NSEventModifierFlagCommand) != 0;
  return zg::matchesShortcutMacKeyCode(spec, ctrl, alt, shift, super, event.keyCode);
}

uint16_t winVkFromMacKeyCode(uint16_t keyCode) {
  switch (keyCode) {
    case kVK_ANSI_A: return 'A';
    case kVK_ANSI_B: return 'B';
    case kVK_ANSI_C: return 'C';
    case kVK_ANSI_D: return 'D';
    case kVK_ANSI_E: return 'E';
    case kVK_ANSI_F: return 'F';
    case kVK_ANSI_G: return 'G';
    case kVK_ANSI_H: return 'H';
    case kVK_ANSI_I: return 'I';
    case kVK_ANSI_J: return 'J';
    case kVK_ANSI_K: return 'K';
    case kVK_ANSI_L: return 'L';
    case kVK_ANSI_M: return 'M';
    case kVK_ANSI_N: return 'N';
    case kVK_ANSI_O: return 'O';
    case kVK_ANSI_P: return 'P';
    case kVK_ANSI_Q: return 'Q';
    case kVK_ANSI_R: return 'R';
    case kVK_ANSI_S: return 'S';
    case kVK_ANSI_T: return 'T';
    case kVK_ANSI_U: return 'U';
    case kVK_ANSI_V: return 'V';
    case kVK_ANSI_W: return 'W';
    case kVK_ANSI_X: return 'X';
    case kVK_ANSI_Y: return 'Y';
    case kVK_ANSI_Z: return 'Z';

    case kVK_ANSI_0: return '0';
    case kVK_ANSI_1: return '1';
    case kVK_ANSI_2: return '2';
    case kVK_ANSI_3: return '3';
    case kVK_ANSI_4: return '4';
    case kVK_ANSI_5: return '5';
    case kVK_ANSI_6: return '6';
    case kVK_ANSI_7: return '7';
    case kVK_ANSI_8: return '8';
    case kVK_ANSI_9: return '9';

    case kVK_ANSI_Keypad0: return VK_NUMPAD0;
    case kVK_ANSI_Keypad1: return VK_NUMPAD1;
    case kVK_ANSI_Keypad2: return VK_NUMPAD2;
    case kVK_ANSI_Keypad3: return VK_NUMPAD3;
    case kVK_ANSI_Keypad4: return VK_NUMPAD4;
    case kVK_ANSI_Keypad5: return VK_NUMPAD5;
    case kVK_ANSI_Keypad6: return VK_NUMPAD6;
    case kVK_ANSI_Keypad7: return VK_NUMPAD7;
    case kVK_ANSI_Keypad8: return VK_NUMPAD8;
    case kVK_ANSI_Keypad9: return VK_NUMPAD9;
    case kVK_ANSI_KeypadEnter: return VK_RETURN;

    case kVK_Return: return VK_RETURN;
    case kVK_Tab: return VK_TAB;
    case kVK_Space: return VK_SPACE;
    case kVK_Delete: return VK_BACK;
    case kVK_ForwardDelete: return VK_DELETE;
    case kVK_Escape: return VK_ESCAPE;

    case kVK_LeftArrow: return VK_LEFT;
    case kVK_RightArrow: return VK_RIGHT;
    case kVK_UpArrow: return VK_UP;
    case kVK_DownArrow: return VK_DOWN;
    case kVK_Home: return VK_HOME;
    case kVK_End: return VK_END;
    case kVK_PageUp: return VK_PRIOR;
    case kVK_PageDown: return VK_NEXT;

    case kVK_ANSI_Semicolon: return VK_OEM_1;
    case kVK_ANSI_Equal: return VK_OEM_PLUS;
    case kVK_ANSI_Comma: return VK_OEM_COMMA;
    case kVK_ANSI_Minus: return VK_OEM_MINUS;
    case kVK_ANSI_Period: return VK_OEM_PERIOD;
    case kVK_ANSI_Slash: return VK_OEM_2;
    case kVK_ANSI_Grave: return VK_OEM_3;
    case kVK_ANSI_LeftBracket: return VK_OEM_4;
    case kVK_ANSI_Backslash: return VK_OEM_5;
    case kVK_ANSI_RightBracket: return VK_OEM_6;
    case kVK_ANSI_Quote: return VK_OEM_7;

    case kVK_Shift: return VK_LSHIFT;
    case kVK_RightShift: return VK_RSHIFT;
    case kVK_Control: return VK_LCONTROL;
    case kVK_RightControl: return VK_RCONTROL;
    case kVK_Option: return VK_LMENU;
    case kVK_RightOption: return VK_RMENU;
    case kVK_Command: return VK_LWIN;
    case kVK_RightCommand: return VK_RWIN;
    case kVK_CapsLock: return VK_CAPITAL;

    case kVK_F1: return VK_F1;
    case kVK_F2: return VK_F2;
    case kVK_F3: return VK_F3;
    case kVK_F4: return VK_F4;
    case kVK_F5: return VK_F5;
    case kVK_F6: return VK_F6;
    case kVK_F7: return VK_F7;
    case kVK_F8: return VK_F8;
    case kVK_F9: return VK_F9;
    case kVK_F10: return VK_F10;
    case kVK_F11: return VK_F11;
    case kVK_F12: return VK_F12;
    default: return 0;
  }
}

bool isShiftOrCtrlModifierKeyCode(uint16_t keyCode, uint16_t* outVk) {
  uint16_t vk = 0;
  switch (keyCode) {
    case kVK_Shift: vk = VK_LSHIFT; break;
    case kVK_RightShift: vk = VK_RSHIFT; break;
    case kVK_Control: vk = VK_LCONTROL; break;
    case kVK_RightControl: vk = VK_RCONTROL; break;
    default: return false;
  }
  if (outVk) {
    *outVk = vk;
  }
  return true;
}

bool shouldPassthroughSystemShortcut(NSEvent* event, const zg::Settings& settings) {
  if (!event || event.type != NSEventTypeKeyDown) {
    return false;
  }
  if (isConfiguredCustomShortcut(event, settings)) {
    return false;
  }
  const NSEventModifierFlags flags = event.modifierFlags;
  if (flags & NSEventModifierFlagCommand) {
    return true;
  }
  if (flags & NSEventModifierFlagControl) {
    return true;
  }
  return false;
}

zg::ipc::WireKeyEvent translateMacKeyEvent(NSEvent* event,
                                           uint16_t vkOverride,
                                           uint32_t extraMods) {
  zg::ipc::WireKeyEvent wire{};
  if (!event) {
    return wire;
  }

  wire.mods = modsFromNSEventFlags(event.modifierFlags) | extraMods;
  const uint16_t macKeyCode = event.keyCode;
  wire.vkCode = vkOverride ? vkOverride : winVkFromMacKeyCode(macKeyCode);

  if (event.type == NSEventTypeKeyDown) {
    const bool hasShortcutMods =
        (wire.mods & (zg::ipc::kModCtrl | zg::ipc::kModAlt | zg::ipc::kModSuper)) != 0;
    if (!hasShortcutMods) {
      NSString* chars = event.characters;
      if (chars.length > 0) {
        const unichar ch = [chars characterAtIndex:0];
        if (ch >= 0x20u && ch <= 0x7Eu) {
          wire.charCode = ch;
        }
      }
    }
  }
  return wire;
}

}  // namespace zg::macos
