// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "core/shortcut.h"

#include <algorithm>
#include <cctype>

#include "core/text.h"

namespace zg {
namespace {

std::string asciiLower(const std::string &text) {
  std::string out = text;
  std::transform(out.begin(), out.end(), out.begin(),
                 [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
  return out;
}

std::string normalizeKeyToken(const std::string &rawToken) {
  const std::string token = trim(rawToken);
  if (token.empty()) {
    return {};
  }
  const std::string lower = asciiLower(token);

  if (lower.size() == 1) {
    const char c = lower[0];
    if (c >= 'a' && c <= 'z') {
      return std::string(1, static_cast<char>(c - 'a' + 'A'));
    }
    if (c >= '0' && c <= '9') {
      return std::string(1, c);
    }
    switch (c) {
      case '-':
        return "Minus";
      case '=':
        return "Equal";
      case '[':
        return "BracketLeft";
      case ']':
        return "BracketRight";
      case ';':
        return "Semicolon";
      case '\'':
        return "Apostrophe";
      case ',':
        return "Comma";
      case '.':
        return "Period";
      case '/':
        return "Slash";
      case '\\':
        return "Backslash";
      case '`':
        return "Grave";
      default:
        return {};
    }
  }

  if (lower[0] == 'f' && lower.size() >= 2 && lower.size() <= 3) {
    bool allDigits = true;
    for (size_t i = 1; i < lower.size(); ++i) {
      if (lower[i] < '0' || lower[i] > '9') {
        allDigits = false;
        break;
      }
    }
    if (allDigits) {
      const int num = std::atoi(lower.c_str() + 1);
      if (num >= 1 && num <= 12) {
        return "F" + std::to_string(num);
      }
    }
  }

  if (lower == "space") return "Space";
  if (lower == "tab") return "Tab";
  if (lower == "backspace" || lower == "back") return "Backspace";
  if (lower == "delete" || lower == "del") return "Delete";
  if (lower == "pageup" || lower == "page_up" || lower == "pgup") return "PageUp";
  if (lower == "pagedown" || lower == "page_down" || lower == "pgdn") return "PageDown";
  if (lower == "up" || lower == "arrowup") return "Up";
  if (lower == "down" || lower == "arrowdown") return "Down";
  if (lower == "left" || lower == "arrowleft") return "Left";
  if (lower == "right" || lower == "arrowright") return "Right";
  if (lower == "minus") return "Minus";
  if (lower == "equal" || lower == "plus") return "Equal";
  if (lower == "bracketleft") return "BracketLeft";
  if (lower == "bracketright") return "BracketRight";
  if (lower == "semicolon") return "Semicolon";
  if (lower == "apostrophe" || lower == "quote") return "Apostrophe";
  if (lower == "comma") return "Comma";
  if (lower == "period") return "Period";
  if (lower == "slash") return "Slash";
  if (lower == "backslash") return "Backslash";
  if (lower == "grave") return "Grave";
  return {};
}

bool isNavigationOrTabKey(const std::string &keyName) {
  return keyName == "Tab" || keyName == "PageUp" || keyName == "PageDown" ||
         keyName == "Up" || keyName == "Down" || keyName == "Left" ||
         keyName == "Right";
}

bool isAllowedPagingShortcut(const KeyShortcut &sc) {
  if (sc.key.empty()) {
    return false;
  }
  if (sc.ctrl || sc.alt || sc.super) {
    return true;
  }
  if (sc.shift) {
    return isNavigationOrTabKey(sc.key);
  }
  if (sc.key.size() == 1 &&
      ((sc.key[0] >= 'A' && sc.key[0] <= 'Z') ||
       (sc.key[0] >= '0' && sc.key[0] <= '9'))) {
    return false;
  }
  return sc.key != "Space" && sc.key != "Backspace" && sc.key != "Delete";
}

std::optional<KeyShortcut> parseShortcutTokens(const std::string &raw) {
  const std::string text = trim(raw);
  if (text.empty()) {
    return std::nullopt;
  }
  const std::string lowerAll = asciiLower(text);
  if (lowerAll == "none" || lowerAll == "off" || lowerAll == "disabled") {
    return std::nullopt;
  }

  KeyShortcut out;
  for (const auto &part : splitKeepEmpty(text, '+')) {
    const std::string token = trim(part);
    if (token.empty()) {
      return std::nullopt;
    }
    const std::string lower = asciiLower(token);
    if (lower == "ctrl" || lower == "control") {
      out.ctrl = true;
    } else if (lower == "alt" || lower == "opt" || lower == "option") {
      out.alt = true;
    } else if (lower == "shift") {
      out.shift = true;
    } else if (lower == "super" || lower == "meta" || lower == "win" ||
               lower == "cmd" || lower == "command") {
      out.super = true;
    } else {
      if (!out.key.empty()) {
        return std::nullopt;
      }
      const std::string norm = normalizeKeyToken(token);
      if (norm.empty()) {
        return std::nullopt;
      }
      out.key = norm;
    }
  }
  return out;
}

std::string joinFormattedShortcut(const KeyShortcut &shortcut) {
  std::string out;
  auto append = [&](const std::string &piece) {
    if (!out.empty()) {
      out.push_back('+');
    }
    out += piece;
  };
  if (shortcut.ctrl) append("Ctrl");
  if (shortcut.alt) append("Alt");
  if (shortcut.shift) append("Shift");
  if (shortcut.super) append("Super");
  append(shortcut.key);
  return out;
}

bool matchesKeyName(const std::string &spec, bool ctrl, bool alt, bool shift,
                    bool super, const std::string &keyName) {
  if (keyName.empty()) {
    return false;
  }
  const auto parsed = parseShortcut(spec);
  if (!parsed.has_value()) {
    return false;
  }
  return parsed->ctrl == ctrl && parsed->alt == alt &&
         parsed->shift == shift && parsed->super == super &&
         parsed->key == keyName;
}

bool matchesPagingKeyName(const std::string &specList, bool ctrl, bool alt,
                          bool shift, bool super, const std::string &keyName) {
  if (keyName.empty()) {
    return false;
  }
  for (const auto &item : parsePagingShortcutList(specList)) {
    const auto parsed = parsePagingShortcut(item);
    if (parsed.has_value() && parsed->ctrl == ctrl && parsed->alt == alt &&
        parsed->shift == shift && parsed->super == super &&
        parsed->key == keyName) {
      return true;
    }
  }
  return false;
}

}  // namespace

std::optional<KeyShortcut> parseShortcut(const std::string &raw) {
  auto parsed = parseShortcutTokens(raw);
  if (!parsed.has_value()) {
    return std::nullopt;
  }
  // 必须至少带一个 Ctrl / Alt / Super 修饰键，或为 Shift+Space，避免拦住普通打字或 Shift 大写
  if (parsed->key.empty() ||
      (!parsed->ctrl && !parsed->alt && !parsed->super &&
       !(parsed->shift && parsed->key == "Space"))) {
    return std::nullopt;
  }
  return parsed;
}

std::string formatShortcut(const KeyShortcut &shortcut) {
  if (shortcut.empty() ||
      (!shortcut.ctrl && !shortcut.alt && !shortcut.super &&
       !(shortcut.shift && shortcut.key == "Space"))) {
    return "none";
  }
  return joinFormattedShortcut(shortcut);
}

std::string normalizeShortcut(const std::string &raw) {
  const auto parsed = parseShortcut(raw);
  if (!parsed.has_value()) {
    return "none";
  }
  return formatShortcut(*parsed);
}

std::string normalizeDeleteCandidateShortcut(const std::string &raw) {
  const std::string text = trim(raw);
  if (text.empty()) {
    return "none";
  }
  const std::string lower = asciiLower(text);
  if (lower == "none" || lower == "off" || lower == "disabled") {
    return "none";
  }
  if (lower == "ctrl_delete") {
    return "Ctrl+Delete";
  }
  if (lower == "ctrl_digits") {
    return "ctrl_digits";
  }
  if (lower == "both") {
    return "both";
  }
  return normalizeShortcut(text);
}

std::string normalizeAsciiModeShortcut(const std::string &raw) {
  const std::string text = trim(raw);
  if (text.empty()) {
    return "none";
  }
  const std::string lower = asciiLower(text);
  if (lower == "none" || lower == "off" || lower == "disabled") {
    return "none";
  }
  if (lower == "shift") {
    return "Shift";
  }
  if (lower == "shift_l" || lower == "lshift" || lower == "left_shift") {
    return "Shift_L";
  }
  if (lower == "shift_r" || lower == "rshift" || lower == "right_shift") {
    return "Shift_R";
  }
  if (lower == "ctrl" || lower == "control") {
    return "Ctrl";
  }
  if (lower == "ctrl_l" || lower == "lctrl" || lower == "control_l" ||
      lower == "left_ctrl") {
    return "Ctrl_L";
  }
  if (lower == "ctrl_r" || lower == "rctrl" || lower == "control_r" ||
      lower == "right_ctrl") {
    return "Ctrl_R";
  }
  return normalizeShortcut(text);
}

std::string normalizeVoiceHoldKey(const std::string &raw) {
  const std::string text = trim(raw);
  if (text.empty()) {
    return "none";
  }
  const std::string lower = asciiLower(text);
  if (lower == "none" || lower == "off" || lower == "disabled") {
    return "none";
  }
  if (lower == "alt_r" || lower == "ralt" || lower == "right_alt" ||
      lower == "rmenu" || lower == "alt") {
    return "Alt_R";
  }
  if (lower == "alt_l" || lower == "lalt" || lower == "left_alt" ||
      lower == "lmenu") {
    return "Alt_L";
  }
  if (lower == "ctrl_r" || lower == "rctrl" || lower == "control_r" ||
      lower == "right_ctrl" || lower == "ctrl" || lower == "control") {
    return "Ctrl_R";
  }
  if (lower == "ctrl_l" || lower == "lctrl" || lower == "control_l" ||
      lower == "left_ctrl") {
    return "Ctrl_L";
  }
  if (lower == "shift_r" || lower == "rshift" || lower == "right_shift" ||
      lower == "shift") {
    return "Shift_R";
  }
  if (lower == "shift_l" || lower == "lshift" || lower == "left_shift") {
    return "Shift_L";
  }
  if (lower == "capslock" || lower == "caps_lock" || lower == "caps") {
    return "CapsLock";
  }
  if (lower == "insert" || lower == "ins") {
    return "Insert";
  }
  if (lower == "pause" || lower == "break") {
    return "Pause";
  }
  const std::string norm = normalizeKeyToken(text);
  if (norm.empty()) {
    return "none";
  }
  // Allow F1-F12, Space, Grave, and single punctuation/navigation keys (exclude plain A-Z / 0-9 / Backspace / Delete).
  if (norm.size() == 1) {
    return "none";
  }
  if (norm == "Backspace" || norm == "Delete") {
    return "none";
  }
  return norm;
}

bool isVoiceHoldModifierKey(const std::string &spec) {
  const std::string norm = normalizeVoiceHoldKey(spec);
  return norm == "Alt_R" || norm == "Alt_L" || norm == "Ctrl_R" ||
         norm == "Ctrl_L" || norm == "Shift_R" || norm == "Shift_L";
}

uint16_t voiceHoldKeyToWinVk(const std::string &spec) {
  const std::string norm = normalizeVoiceHoldKey(spec);
  if (norm == "none") return 0u;
  if (norm == "Alt_R") return 0xA5u;      // VK_RMENU
  if (norm == "Alt_L") return 0xA4u;      // VK_LMENU
  if (norm == "Ctrl_R") return 0xA3u;     // VK_RCONTROL
  if (norm == "Ctrl_L") return 0xA2u;     // VK_LCONTROL
  if (norm == "Shift_R") return 0xA1u;    // VK_RSHIFT
  if (norm == "Shift_L") return 0xA0u;    // VK_LSHIFT
  if (norm == "CapsLock") return 0x14u;   // VK_CAPITAL
  if (norm == "Insert") return 0x2Du;     // VK_INSERT
  if (norm == "Pause") return 0x13u;      // VK_PAUSE
  if (norm == "Space") return 0x20u;      // VK_SPACE
  if (norm == "Tab") return 0x09u;        // VK_TAB
  if (norm == "Grave") return 0xC0u;      // VK_OEM_3
  if (norm == "Minus") return 0xBDu;      // VK_OEM_MINUS
  if (norm == "Equal") return 0xBBu;      // VK_OEM_PLUS
  if (norm == "BracketLeft") return 0xDBu;
  if (norm == "BracketRight") return 0xDDu;
  if (norm == "Semicolon") return 0xBAu;
  if (norm == "Apostrophe") return 0xDEu;
  if (norm == "Comma") return 0xBCu;
  if (norm == "Period") return 0xBEu;
  if (norm == "Slash") return 0xBFu;
  if (norm == "Backslash") return 0xDCu;
  if (norm == "PageUp") return 0x21u;
  if (norm == "PageDown") return 0x22u;
  if (norm == "Up") return 0x26u;
  if (norm == "Down") return 0x28u;
  if (norm == "Left") return 0x25u;
  if (norm == "Right") return 0x27u;
  if (norm.size() >= 2 && norm[0] == 'F') {
    const int n = std::atoi(norm.c_str() + 1);
    if (n >= 1 && n <= 12) {
      return static_cast<uint16_t>(0x70u + (n - 1));  // VK_F1..VK_F12
    }
  }
  return 0u;
}

bool isSoloModifierShortcut(const std::string &spec) {
  const std::string norm = normalizeAsciiModeShortcut(spec);
  return norm == "Shift" || norm == "Shift_L" || norm == "Shift_R" ||
         norm == "Ctrl" || norm == "Ctrl_L" || norm == "Ctrl_R";
}

bool matchesSoloModifierTapX11(const std::string &spec, uint32_t x11Sym) {
  constexpr uint32_t kSymShiftL = 0xFFE1u;
  constexpr uint32_t kSymShiftR = 0xFFE2u;
  constexpr uint32_t kSymControlL = 0xFFE3u;
  constexpr uint32_t kSymControlR = 0xFFE4u;

  const std::string norm = normalizeAsciiModeShortcut(spec);
  if (norm == "Shift") {
    return x11Sym == kSymShiftL || x11Sym == kSymShiftR;
  }
  if (norm == "Shift_L") {
    return x11Sym == kSymShiftL;
  }
  if (norm == "Shift_R") {
    return x11Sym == kSymShiftR;
  }
  if (norm == "Ctrl") {
    return x11Sym == kSymControlL || x11Sym == kSymControlR;
  }
  if (norm == "Ctrl_L") {
    return x11Sym == kSymControlL;
  }
  if (norm == "Ctrl_R") {
    return x11Sym == kSymControlR;
  }
  return false;
}

bool matchesSoloModifierTapWinVk(const std::string &spec, uint16_t vkCode) {
  constexpr uint16_t kVkShift = 0x10u;
  constexpr uint16_t kVkControl = 0x11u;
  constexpr uint16_t kVkLShift = 0xA0u;
  constexpr uint16_t kVkRShift = 0xA1u;
  constexpr uint16_t kVkLControl = 0xA2u;
  constexpr uint16_t kVkRControl = 0xA3u;

  const std::string norm = normalizeAsciiModeShortcut(spec);
  if (norm == "Shift") {
    return vkCode == kVkShift || vkCode == kVkLShift || vkCode == kVkRShift;
  }
  if (norm == "Shift_L") {
    return vkCode == kVkLShift;
  }
  if (norm == "Shift_R") {
    return vkCode == kVkRShift;
  }
  if (norm == "Ctrl") {
    return vkCode == kVkControl || vkCode == kVkLControl ||
           vkCode == kVkRControl;
  }
  if (norm == "Ctrl_L") {
    return vkCode == kVkLControl;
  }
  if (norm == "Ctrl_R") {
    return vkCode == kVkRControl;
  }
  return false;
}

bool matchesSoloModifierTapMacKeyCode(const std::string &spec,
                                      uint16_t keyCode) {
  constexpr uint16_t kMacShiftL = 0x38u;
  constexpr uint16_t kMacShiftR = 0x3Cu;
  constexpr uint16_t kMacControlL = 0x3Bu;
  constexpr uint16_t kMacControlR = 0x3Eu;

  const std::string norm = normalizeAsciiModeShortcut(spec);
  if (norm == "Shift") {
    return keyCode == kMacShiftL || keyCode == kMacShiftR;
  }
  if (norm == "Shift_L") {
    return keyCode == kMacShiftL;
  }
  if (norm == "Shift_R") {
    return keyCode == kMacShiftR;
  }
  if (norm == "Ctrl") {
    return keyCode == kMacControlL || keyCode == kMacControlR;
  }
  if (norm == "Ctrl_L") {
    return keyCode == kMacControlL;
  }
  if (norm == "Ctrl_R") {
    return keyCode == kMacControlR;
  }
  return false;
}

std::string keyNameFromX11Sym(uint32_t sym) {
  if (sym >= 'a' && sym <= 'z') {
    return std::string(1, static_cast<char>(sym - 'a' + 'A'));
  }
  if (sym >= 'A' && sym <= 'Z') {
    return std::string(1, static_cast<char>(sym));
  }
  if (sym >= '0' && sym <= '9') {
    return std::string(1, static_cast<char>(sym));
  }
  if (sym >= 0xFFBEu && sym <= 0xFFC9u) {
    return "F" + std::to_string(sym - 0xFFBEu + 1u);
  }
  switch (sym) {
    case ')': return "0";
    case '!': return "1";
    case '@': return "2";
    case '#': return "3";
    case '$': return "4";
    case '%': return "5";
    case '^': return "6";
    case '&': return "7";
    case '*': return "8";
    case '(': return "9";
    case 0x0020u: return "Space";
    case 0xFF09u:
    case 0xFE20u:  // XK_ISO_Left_Tab (Shift+Tab)
      return "Tab";
    case 0xFF08u: return "Backspace";
    case 0xFFFFu: return "Delete";
    case 0xFF51u: return "Left";
    case 0xFF52u: return "Up";
    case 0xFF53u: return "Right";
    case 0xFF54u: return "Down";
    case 0xFF55u: return "PageUp";
    case 0xFF56u: return "PageDown";
    case '-':
    case '_':
      return "Minus";
    case '=':
    case '+':
      return "Equal";
    case '[':
    case '{':
      return "BracketLeft";
    case ']':
    case '}':
      return "BracketRight";
    case ';':
    case ':':
      return "Semicolon";
    case '\'':
    case '"':
      return "Apostrophe";
    case ',':
    case '<':
      return "Comma";
    case '.':
    case '>':
      return "Period";
    case '/':
    case '?':
      return "Slash";
    case '\\':
    case '|':
      return "Backslash";
    case '`':
    case '~':
      return "Grave";
    default:
      return {};
  }
}

std::string keyNameFromWinVk(uint16_t vk) {
  if (vk >= 'A' && vk <= 'Z') {
    return std::string(1, static_cast<char>(vk));
  }
  if (vk >= '0' && vk <= '9') {
    return std::string(1, static_cast<char>(vk));
  }
  if (vk >= 0x70u && vk <= 0x7Bu) {  // VK_F1 .. VK_F12
    return "F" + std::to_string(vk - 0x70u + 1u);
  }
  switch (vk) {
    case 0x20u: return "Space";
    case 0x09u: return "Tab";
    case 0x08u: return "Backspace";
    case 0x2Eu: return "Delete";
    case 0x21u: return "PageUp";
    case 0x22u: return "PageDown";
    case 0x25u: return "Left";
    case 0x26u: return "Up";
    case 0x27u: return "Right";
    case 0x28u: return "Down";
    case 0xBDu: return "Minus";
    case 0xBBu: return "Equal";
    case 0xDBu: return "BracketLeft";
    case 0xDDu: return "BracketRight";
    case 0xBAu: return "Semicolon";
    case 0xDEu: return "Apostrophe";
    case 0xBCu: return "Comma";
    case 0xBEu: return "Period";
    case 0xBFu: return "Slash";
    case 0xDCu: return "Backslash";
    case 0xC0u: return "Grave";
    default:
      return {};
  }
}

bool matchesShortcutX11(const std::string &spec, bool ctrl, bool alt,
                        bool shift, bool super, uint32_t x11Sym) {
  return matchesKeyName(spec, ctrl, alt, shift, super,
                        keyNameFromX11Sym(x11Sym));
}

bool matchesShortcutWinVk(const std::string &spec, bool ctrl, bool alt,
                          bool shift, bool super, uint16_t vkCode) {
  return matchesKeyName(spec, ctrl, alt, shift, super,
                        keyNameFromWinVk(vkCode));
}

std::string keyNameFromMacKeyCode(uint16_t keyCode) {
  switch (keyCode) {
    case 0x00u: return "A";
    case 0x0Bu: return "B";
    case 0x08u: return "C";
    case 0x02u: return "D";
    case 0x0Eu: return "E";
    case 0x03u: return "F";
    case 0x05u: return "G";
    case 0x04u: return "H";
    case 0x22u: return "I";
    case 0x26u: return "J";
    case 0x28u: return "K";
    case 0x25u: return "L";
    case 0x2Eu: return "M";
    case 0x2Du: return "N";
    case 0x1Fu: return "O";
    case 0x23u: return "P";
    case 0x0Cu: return "Q";
    case 0x0Fu: return "R";
    case 0x01u: return "S";
    case 0x11u: return "T";
    case 0x20u: return "U";
    case 0x09u: return "V";
    case 0x0Du: return "W";
    case 0x07u: return "X";
    case 0x10u: return "Y";
    case 0x06u: return "Z";
    case 0x1Du: return "0";
    case 0x12u: return "1";
    case 0x13u: return "2";
    case 0x14u: return "3";
    case 0x15u: return "4";
    case 0x17u: return "5";
    case 0x16u: return "6";
    case 0x1Au: return "7";
    case 0x1Cu: return "8";
    case 0x19u: return "9";
    case 0x31u: return "Space";
    case 0x30u: return "Tab";
    case 0x33u: return "Backspace";
    case 0x75u: return "Delete";
    case 0x1Bu: return "Minus";
    case 0x18u: return "Equal";
    case 0x21u: return "BracketLeft";
    case 0x1Eu: return "BracketRight";
    case 0x29u: return "Semicolon";
    case 0x27u: return "Apostrophe";
    case 0x2Bu: return "Comma";
    case 0x2Fu: return "Period";
    case 0x2Cu: return "Slash";
    case 0x2Au: return "Backslash";
    case 0x32u: return "Grave";
    case 0x7Au: return "F1";
    case 0x78u: return "F2";
    case 0x63u: return "F3";
    case 0x76u: return "F4";
    case 0x60u: return "F5";
    case 0x61u: return "F6";
    case 0x62u: return "F7";
    case 0x64u: return "F8";
    case 0x65u: return "F9";
    case 0x6Du: return "F10";
    case 0x67u: return "F11";
    case 0x6Fu: return "F12";
    case 0x74u: return "PageUp";
    case 0x79u: return "PageDown";
    case 0x7Bu: return "Left";
    case 0x7Cu: return "Right";
    case 0x7Du: return "Down";
    case 0x7Eu: return "Up";
    default:
      return {};
  }
}

bool matchesShortcutMacKeyCode(const std::string &spec, bool ctrl, bool alt,
                               bool shift, bool super, uint16_t keyCode) {
  return matchesKeyName(spec, ctrl, alt, shift, super,
                        keyNameFromMacKeyCode(keyCode));
}

std::optional<KeyShortcut> parsePagingShortcut(const std::string &raw) {
  auto parsed = parseShortcutTokens(raw);
  if (!parsed.has_value() || !isAllowedPagingShortcut(*parsed)) {
    return std::nullopt;
  }
  return parsed;
}

std::string formatPagingShortcut(const KeyShortcut &shortcut) {
  if (!isAllowedPagingShortcut(shortcut)) {
    return "none";
  }
  return joinFormattedShortcut(shortcut);
}

std::vector<std::string> parsePagingShortcutList(const std::string &raw) {
  const std::string text = trim(raw);
  if (text.empty()) {
    return {};
  }
  const std::string lowerAll = asciiLower(text);
  if (lowerAll == "none" || lowerAll == "off" || lowerAll == "disabled") {
    return {};
  }
  std::vector<std::string> out;
  for (const auto &part : splitKeepEmpty(text, ',')) {
    const auto parsed = parsePagingShortcut(part);
    if (!parsed.has_value()) {
      continue;
    }
    const std::string formatted = formatPagingShortcut(*parsed);
    if (formatted != "none" &&
        std::find(out.begin(), out.end(), formatted) == out.end()) {
      out.push_back(formatted);
    }
  }
  return out;
}

std::string normalizePagingShortcutList(const std::string &raw) {
  const auto list = parsePagingShortcutList(raw);
  if (list.empty()) {
    return "none";
  }
  std::string out;
  for (size_t i = 0; i < list.size(); ++i) {
    if (i > 0) {
      out.push_back(',');
    }
    out += list[i];
  }
  return out;
}

bool matchesPagingShortcutListX11(const std::string &specList, bool ctrl,
                                  bool alt, bool shift, bool super,
                                  uint32_t x11Sym) {
  return matchesPagingKeyName(specList, ctrl, alt, shift, super,
                              keyNameFromX11Sym(x11Sym));
}

bool matchesPagingShortcutListWinVk(const std::string &specList, bool ctrl,
                                    bool alt, bool shift, bool super,
                                    uint16_t vkCode) {
  return matchesPagingKeyName(specList, ctrl, alt, shift, super,
                              keyNameFromWinVk(vkCode));
}

bool matchesPagingShortcutListMacKeyCode(const std::string &specList, bool ctrl,
                                         bool alt, bool shift, bool super,
                                         uint16_t keyCode) {
  return matchesPagingKeyName(specList, ctrl, alt, shift, super,
                              keyNameFromMacKeyCode(keyCode));
}

}  // namespace zg
