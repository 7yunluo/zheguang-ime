// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Windows skin settings resolution (settings.conf skin_* keys + Windows Light/Dark & Accent).

#ifndef ZG_WINDOWS_SERVER_SKIN_SETTINGS_H_
#define ZG_WINDOWS_SERVER_SKIN_SETTINGS_H_

#include <cstdint>
#include <string>
#include <string_view>

#include "skin_tokens.h"

namespace zg::server {

struct SkinConfig {
  std::string mode = "system";     // "system" | "light" | "dark"
  std::string preset = "default";  // "default" | "custom" | BuiltinPresets::all()
  uint32_t seed = zg::PaletteSeeds::DEFAULT_SEED;
  bool followAccent = false;
  bool firstPillOnly = false;
  bool embedPreedit = false;

  // Skin package & layout customization (v2)
  std::string package;                 // "" = built-in M3 skin; else folder id under <home>/skins/
  std::string orientation = "horizontal";  // "horizontal" | "vertical"
  std::string windowMode = "combined";     // "combined" | "split"
  std::string fontCh;                      // "" = skin/default
  std::string fontEn;                      // "" = follow fontCh
  int fontSize = 0;                        // 0 = auto/skin, else 10..36
  int scalePct = 100;                      // 50..150
  int opacityPct = 100;                    // 40..100
  int boardRadius = -1;                    // -1 = auto, else 0..28
  int pillRadius = -1;                     // -1 = auto, else 0..20
  int borderWidthX10 = -1;                 // -1 = auto, else 0..40 (0.0..4.0 dp)
  int candidateGap = -1;                   // -1 = auto, else 0..32
  std::string numberFormat = "auto";       // "auto" | "space" | "dot" | "comma" | "none"
  std::string showControls = "auto";       // "auto" | "show" | "hide"

  // Optional ARGB color overrides (0 = auto/follow skin)
  uint32_t colorBg = 0;
  uint32_t colorBorder = 0;
  uint32_t colorPinyin = 0;
  uint32_t colorFirst = 0;
  uint32_t colorCandidate = 0;
  uint32_t colorNumber = 0;
  uint32_t colorComment = 0;
  uint32_t colorPill = 0;

  // Floating status bar
  static constexpr int kStatusBarPosAuto = -2147483647 - 1;  // INT_MIN = auto (supports negative multi-monitor coords)
  std::string statusbarMode = "skin";      // "skin" | "always" | "off"
  int statusbarX = kStatusBarPosAuto;      // kStatusBarPosAuto = auto
  int statusbarY = kStatusBarPosAuto;      // kStatusBarPosAuto = auto
  int statusbarOpacityPct = 100;           // 50..100
  uint64_t revision = 0;

  bool hasSavedStatusbarPos() const {
    return statusbarX != kStatusBarPosAuto && statusbarY != kStatusBarPosAuto &&
           !(statusbarX == -1 && statusbarY == -1);
  }

  bool operator==(const SkinConfig&) const = default;
};

struct WindowsThemeState {
  bool dark = false;
  uint32_t accentArgb = zg::PaletteSeeds::DEFAULT_SEED;
  bool hasAccent = false;

  bool operator==(const WindowsThemeState&) const = default;
};

// Pure helpers (unit-testable without filesystem or Windows registry).
std::string normalizeSkinMode(std::string_view raw);
std::string normalizeSkinPreset(std::string_view raw);
std::string normalizeSkinOrientation(std::string_view raw);
std::string normalizeSkinWindowMode(std::string_view raw);
std::string normalizeSkinNumberFormat(std::string_view raw);
std::string normalizeSkinShowControls(std::string_view raw);
std::string normalizeSkinStatusbarMode(std::string_view raw);
bool parseSkinSeed(std::string_view raw, uint32_t& outArgb);
uint32_t parseOptionalSkinArgb(std::string_view raw);
bool parseSkinBool(std::string_view raw, bool defaultValue = false);
SkinConfig parseSkinConfigContent(const std::string& content);

// Converts Windows DWM AccentColor DWORD (0xAABBGGRR) to opaque ARGB (0xFFRRGGBB).
constexpr uint32_t abgrToOpaqueArgb(uint32_t abgr) {
  const uint32_t r = abgr & 0xFFu;
  const uint32_t g = (abgr >> 8) & 0xFFu;
  const uint32_t b = (abgr >> 16) & 0xFFu;
  return 0xFF000000u | (r << 16) | (g << 8) | b;
}

bool resolveIsDark(const SkinConfig& cfg, const WindowsThemeState& sys);
zg::SkinTokens resolveEffectiveSkin(const SkinConfig& cfg, const WindowsThemeState& sys);

// File & Windows Registry queries.
SkinConfig loadSkinConfigFromFile(const std::string& settingsPath);
SkinConfig loadSkinConfig();
WindowsThemeState queryWindowsThemeState();
zg::SkinTokens loadEffectiveSkin();

}  // namespace zg::server

#endif  // ZG_WINDOWS_SERVER_SKIN_SETTINGS_H_
