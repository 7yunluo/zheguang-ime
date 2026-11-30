// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "skin_settings.h"

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <dwmapi.h>
#endif

#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <string>

#include "core/paths.h"
#include "core/text.h"

namespace zg::server {
namespace {

std::string asciiLowerTrim(std::string_view raw) {
  std::string trimmed = zg::trim(std::string(raw));
  for (char& ch : trimmed) {
    ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
  }
  return trimmed;
}

int parseIntOr(std::string_view raw, int fallback) {
  const std::string s = zg::trim(std::string(raw));
  if (s.empty()) return fallback;
  char* end = nullptr;
  const long v = std::strtol(s.c_str(), &end, 10);
  if (end == s.c_str()) return fallback;
  return static_cast<int>(v);
}

uint64_t parseU64Or(std::string_view raw, uint64_t fallback) {
  const std::string s = zg::trim(std::string(raw));
  if (s.empty()) return fallback;
  char* end = nullptr;
  const unsigned long long v = std::strtoull(s.c_str(), &end, 10);
  if (end == s.c_str()) return fallback;
  return static_cast<uint64_t>(v);
}

#ifdef _WIN32
bool readHkcuDword(const wchar_t* subKey, const wchar_t* valueName, DWORD& outValue) {
  HKEY key = nullptr;
  if (RegOpenKeyExW(HKEY_CURRENT_USER, subKey, 0, KEY_QUERY_VALUE, &key) != ERROR_SUCCESS) {
    return false;
  }
  DWORD type = 0;
  DWORD value = 0;
  DWORD size = sizeof(value);
  const LONG status = RegQueryValueExW(
      key, valueName, nullptr, &type, reinterpret_cast<LPBYTE>(&value), &size);
  RegCloseKey(key);
  if (status != ERROR_SUCCESS || type != REG_DWORD || size != sizeof(DWORD)) {
    return false;
  }
  outValue = value;
  return true;
}
#endif

}  // namespace

std::string normalizeSkinMode(std::string_view raw) {
  const std::string v = asciiLowerTrim(raw);
  if (v == "light" || v == "dark") {
    return v;
  }
  return "system";
}

std::string normalizeSkinPreset(std::string_view raw) {
  const std::string v = asciiLowerTrim(raw);
  if (v.empty() || v == "default") {
    return "default";
  }
  if (v == "custom") {
    return "custom";
  }
  if (zg::BuiltinPresets::findById(v) != nullptr) {
    return v;
  }
  return "default";
}

std::string normalizeSkinOrientation(std::string_view raw) {
  return (asciiLowerTrim(raw) == "vertical") ? "vertical" : "horizontal";
}

std::string normalizeSkinWindowMode(std::string_view raw) {
  return (asciiLowerTrim(raw) == "split") ? "split" : "combined";
}

std::string normalizeSkinNumberFormat(std::string_view raw) {
  const std::string v = asciiLowerTrim(raw);
  if (v == "space" || v == "dot" || v == "comma" || v == "none") {
    return v;
  }
  return "auto";
}

std::string normalizeSkinShowControls(std::string_view raw) {
  const std::string v = asciiLowerTrim(raw);
  if (v == "show" || v == "hide") {
    return v;
  }
  return "auto";
}

std::string normalizeSkinStatusbarMode(std::string_view raw) {
  const std::string v = asciiLowerTrim(raw);
  if (v == "always" || v == "off") {
    return v;
  }
  return "skin";
}

bool parseSkinSeed(std::string_view raw, uint32_t& outArgb) {
  std::string s = zg::trim(std::string(raw));
  if (s.empty()) {
    return false;
  }
  if (s.size() >= 2 && s[0] == '0' && (s[1] == 'x' || s[1] == 'X')) {
    s.erase(0, 2);
  } else if (s[0] == '#') {
    s.erase(0, 1);
  }
  if (s.size() != 6 && s.size() != 8) {
    return false;
  }
  uint32_t acc = 0;
  for (char ch : s) {
    uint32_t nibble = 0;
    if (ch >= '0' && ch <= '9') {
      nibble = static_cast<uint32_t>(ch - '0');
    } else if (ch >= 'a' && ch <= 'f') {
      nibble = static_cast<uint32_t>(ch - 'a' + 10);
    } else if (ch >= 'A' && ch <= 'F') {
      nibble = static_cast<uint32_t>(ch - 'A' + 10);
    } else {
      return false;
    }
    acc = (acc << 4) | nibble;
  }
  outArgb = (acc & 0x00FFFFFFu) | 0xFF000000u;
  return true;
}

uint32_t parseOptionalSkinArgb(std::string_view raw) {
  std::string s = zg::trim(std::string(raw));
  if (s.empty() || s == "0" || asciiLowerTrim(s) == "auto") {
    return 0;
  }
  if (s.size() >= 2 && s[0] == '0' && (s[1] == 'x' || s[1] == 'X')) {
    s.erase(0, 2);
  } else if (s[0] == '#') {
    s.erase(0, 1);
  }
  if (s.size() != 6 && s.size() != 8) {
    return 0;
  }
  uint32_t acc = 0;
  for (char ch : s) {
    uint32_t nibble = 0;
    if (ch >= '0' && ch <= '9') nibble = static_cast<uint32_t>(ch - '0');
    else if (ch >= 'a' && ch <= 'f') nibble = static_cast<uint32_t>(ch - 'a' + 10);
    else if (ch >= 'A' && ch <= 'F') nibble = static_cast<uint32_t>(ch - 'A' + 10);
    else return 0;
    acc = (acc << 4) | nibble;
  }
  return (s.size() == 6) ? (0xFF000000u | (acc & 0x00FFFFFFu)) : acc;
}

bool parseSkinBool(std::string_view raw, bool defaultValue) {
  const std::string v = asciiLowerTrim(raw);
  if (v == "1" || v == "true" || v == "yes" || v == "on") {
    return true;
  }
  if (v == "0" || v == "false" || v == "no" || v == "off") {
    return false;
  }
  return defaultValue;
}

SkinConfig parseSkinConfigContent(const std::string& content) {
  SkinConfig cfg;
  for (const auto& rawLine : zg::splitKeepEmpty(content, '\n')) {
    std::string line = rawLine;
    if (!line.empty() && line.back() == '\r') {
      line.pop_back();
    }
    const std::string trimmed = zg::trim(line);
    if (trimmed.empty() || trimmed[0] == '#') {
      continue;
    }
    const size_t eq = trimmed.find('=');
    if (eq == std::string::npos) {
      continue;
    }
    const std::string key = asciiLowerTrim(trimmed.substr(0, eq));
    const std::string val = zg::trim(trimmed.substr(eq + 1));
    if (key == "skin_mode") {
      cfg.mode = normalizeSkinMode(val);
    } else if (key == "skin_preset") {
      cfg.preset = normalizeSkinPreset(val);
    } else if (key == "skin_seed") {
      uint32_t parsed = zg::PaletteSeeds::DEFAULT_SEED;
      if (parseSkinSeed(val, parsed)) {
        cfg.seed = parsed;
      } else {
        cfg.seed = zg::PaletteSeeds::DEFAULT_SEED;
      }
    } else if (key == "skin_follow_accent") {
      cfg.followAccent = parseSkinBool(val, false);
    } else if (key == "skin_first_pill_only") {
      cfg.firstPillOnly = parseSkinBool(val, false);
    } else if (key == "embed_preedit") {
      cfg.embedPreedit = parseSkinBool(val, false);
    } else if (key == "skin_package") {
      if (val.find("..") == std::string::npos && val.find('/') == std::string::npos &&
          val.find('\\') == std::string::npos) {
        cfg.package = val;
      }
    } else if (key == "skin_orientation") {
      cfg.orientation = normalizeSkinOrientation(val);
    } else if (key == "skin_window_mode") {
      cfg.windowMode = normalizeSkinWindowMode(val);
    } else if (key == "skin_font_ch") {
      cfg.fontCh = val;
    } else if (key == "skin_font_en") {
      cfg.fontEn = val;
    } else if (key == "skin_font_size") {
      const int n = parseIntOr(val, 0);
      cfg.fontSize = (n <= 0) ? 0 : std::clamp(n, 10, 36);
    } else if (key == "skin_scale_pct") {
      cfg.scalePct = std::clamp(parseIntOr(val, 100), 50, 150);
    } else if (key == "skin_opacity_pct") {
      cfg.opacityPct = std::clamp(parseIntOr(val, 100), 40, 100);
    } else if (key == "skin_board_radius") {
      const int n = parseIntOr(val, -1);
      cfg.boardRadius = (n < 0) ? -1 : std::clamp(n, 0, 28);
    } else if (key == "skin_pill_radius") {
      const int n = parseIntOr(val, -1);
      cfg.pillRadius = (n < 0) ? -1 : std::clamp(n, 0, 20);
    } else if (key == "skin_border_width_x10") {
      const int n = parseIntOr(val, -1);
      cfg.borderWidthX10 = (n < 0) ? -1 : std::clamp(n, 0, 40);
    } else if (key == "skin_candidate_gap") {
      const int n = parseIntOr(val, -1);
      cfg.candidateGap = (n < 0) ? -1 : std::clamp(n, 0, 32);
    } else if (key == "skin_number_format") {
      cfg.numberFormat = normalizeSkinNumberFormat(val);
    } else if (key == "skin_show_controls") {
      cfg.showControls = normalizeSkinShowControls(val);
    } else if (key == "skin_color_bg") {
      cfg.colorBg = parseOptionalSkinArgb(val);
    } else if (key == "skin_color_border") {
      cfg.colorBorder = parseOptionalSkinArgb(val);
    } else if (key == "skin_color_pinyin") {
      cfg.colorPinyin = parseOptionalSkinArgb(val);
    } else if (key == "skin_color_first") {
      cfg.colorFirst = parseOptionalSkinArgb(val);
    } else if (key == "skin_color_candidate") {
      cfg.colorCandidate = parseOptionalSkinArgb(val);
    } else if (key == "skin_color_number") {
      cfg.colorNumber = parseOptionalSkinArgb(val);
    } else if (key == "skin_color_comment") {
      cfg.colorComment = parseOptionalSkinArgb(val);
    } else if (key == "skin_color_pill") {
      cfg.colorPill = parseOptionalSkinArgb(val);
    } else if (key == "skin_statusbar_mode") {
      cfg.statusbarMode = normalizeSkinStatusbarMode(val);
    } else if (key == "skin_statusbar_x") {
      cfg.statusbarX = parseIntOr(val, SkinConfig::kStatusBarPosAuto);
    } else if (key == "skin_statusbar_y") {
      cfg.statusbarY = parseIntOr(val, SkinConfig::kStatusBarPosAuto);
    } else if (key == "skin_statusbar_opacity_pct") {
      cfg.statusbarOpacityPct = std::clamp(parseIntOr(val, 100), 50, 100);
    } else if (key == "skin_revision") {
      cfg.revision = parseU64Or(val, 0);
    }
  }
  return cfg;
}

SkinConfig loadSkinConfigFromFile(const std::string& settingsPath) {
  const std::string content = zg::readFile(settingsPath);
  if (content.empty()) {
    return SkinConfig{};
  }
  return parseSkinConfigContent(content);
}

SkinConfig loadSkinConfig() {
  return loadSkinConfigFromFile(zg::settingsFilePath());
}

WindowsThemeState queryWindowsThemeState() {
  WindowsThemeState state;
#ifdef _WIN32
  DWORD appsUseLightTheme = 1;
  if (readHkcuDword(L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                    L"AppsUseLightTheme", appsUseLightTheme)) {
    state.dark = (appsUseLightTheme == 0);
  }

  DWORD regColor = 0;
  if (readHkcuDword(L"Software\\Microsoft\\Windows\\DWM", L"AccentColor", regColor)) {
    state.accentArgb = abgrToOpaqueArgb(regColor);
    state.hasAccent = true;
    return state;
  }
  if (readHkcuDword(L"Software\\Microsoft\\Windows\\DWM", L"ColorizationColor", regColor)) {
    state.accentArgb = (regColor & 0x00FFFFFFu) | 0xFF000000u;
    state.hasAccent = true;
    return state;
  }

  DWORD dwmColor = 0;
  BOOL opaqueBlend = FALSE;
  if (SUCCEEDED(DwmGetColorizationColor(&dwmColor, &opaqueBlend))) {
    state.accentArgb = (dwmColor & 0x00FFFFFFu) | 0xFF000000u;
    state.hasAccent = true;
  }
#endif
  return state;
}

bool resolveIsDark(const SkinConfig& cfg, const WindowsThemeState& sys) {
  if (cfg.mode == "dark") {
    return true;
  }
  if (cfg.mode == "light") {
    return false;
  }
  return sys.dark;
}

zg::SkinTokens resolveEffectiveSkin(const SkinConfig& cfg, const WindowsThemeState& sys) {
  const bool dark = resolveIsDark(cfg, sys);
  zg::SkinTokens skin;
  if (cfg.preset == "custom") {
    skin = zg::SkinTokens::fromSeed(cfg.seed, dark, nullptr);
  } else if (cfg.preset != "default" && zg::BuiltinPresets::findById(cfg.preset) != nullptr) {
    skin = zg::SkinTokens::fromPreset(cfg.preset, dark, cfg.seed);
  } else {
    const uint32_t seed =
        (cfg.followAccent && sys.hasAccent) ? sys.accentArgb : zg::PaletteSeeds::DEFAULT_SEED;
    skin = zg::SkinTokens::fromSeed(seed, dark, nullptr);
  }
  skin.metrics.candidateFirstPillOnly = cfg.firstPillOnly;
  if (cfg.colorBg != 0) {
    skin.effectiveBackdrop = (cfg.colorBg & 0x00FFFFFFu) | 0xFF000000u;
    skin.tokens.keyboardBackground = cfg.colorBg;
  }
  if (cfg.colorBorder != 0) {
    skin.tokens.splitLine = cfg.colorBorder;
  }
  if (cfg.colorFirst != 0) {
    skin.tokens.candidateHighlight = cfg.colorFirst;
  }
  if (cfg.colorCandidate != 0) {
    skin.tokens.candidateText = cfg.colorCandidate;
  }
  if (cfg.colorPill != 0) {
    skin.metrics.candidatePillColor = cfg.colorPill;
  }
  if (cfg.boardRadius >= 0) {
    skin.metrics.boardCornerRadiusDp = static_cast<float>(cfg.boardRadius);
  }
  if (cfg.pillRadius >= 0) {
    skin.metrics.pillCornerRadiusDp = static_cast<float>(cfg.pillRadius);
  }
  if (cfg.borderWidthX10 >= 0) {
    skin.metrics.borderWidthDp = static_cast<float>(cfg.borderWidthX10) / 10.0f;
  }
  if (cfg.candidateGap >= 0) {
    skin.metrics.itemGapDp = static_cast<float>(cfg.candidateGap);
  }
  return skin;
}

zg::SkinTokens loadEffectiveSkin() {
  return resolveEffectiveSkin(loadSkinConfig(), queryWindowsThemeState());
}

}  // namespace zg::server
