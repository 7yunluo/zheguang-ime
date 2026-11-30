// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZG_WINDOWS_COMMON_SKIN_TOKENS_H_
#define ZG_WINDOWS_COMMON_SKIN_TOKENS_H_

#include <algorithm>
#include <cstdint>
#include <string_view>
#include <vector>

namespace zg {

/**
 * Core keyboard/popup color palette (1:1 port of core/ThemeTokens.kt).
 */
struct ThemeTokens {
  uint32_t keyboardBackground = 0xFFEBEDF9u;
  uint32_t keyBackground = 0xFFFFFFFFu;
  uint32_t keyPressed = 0xFFD9DEEAu;
  uint32_t keyHint = 0xFF747684u;
  uint32_t keyText = 0xFF191B23u;
  uint32_t candidateBarBackground = 0x00000000u;
  uint32_t candidateText = 0xFF191B23u;
  uint32_t candidateHighlight = 0xFF455D97u;
  uint32_t splitLine = 0x59C3C6D5u;
  uint32_t accentKey = 0xFF455D97u;
  uint32_t accentKeyPressed = 0xFF6A7DABu;
  uint32_t keyStroke = 0x66C3C6D5u;
  uint32_t toolIcon = 0xFF444653u;

  bool operator==(const ThemeTokens&) const = default;

  static ThemeTokens light();
  static ThemeTokens dark();
};

/**
 * Full M3 tonal-spot scheme (1:1 port of core/MaterialColor.kt MaterialScheme).
 */
struct MaterialScheme {
  uint32_t primary = 0;
  uint32_t onPrimary = 0;
  uint32_t primaryContainer = 0;
  uint32_t onPrimaryContainer = 0;
  uint32_t secondaryContainer = 0;
  uint32_t onSecondaryContainer = 0;
  uint32_t surface = 0;
  uint32_t surfaceContainerLowest = 0;
  uint32_t surfaceContainerLow = 0;
  uint32_t surfaceContainer = 0;
  uint32_t surfaceContainerHigh = 0;
  uint32_t surfaceContainerHighest = 0;
  uint32_t onSurface = 0;
  uint32_t surfaceVariant = 0;
  uint32_t onSurfaceVariant = 0;
  uint32_t outline = 0;
  uint32_t outlineVariant = 0;
  uint32_t inverseSurface = 0;
  uint32_t inverseOnSurface = 0;
  bool dark = false;

  bool operator==(const MaterialScheme&) const = default;

  ThemeTokens toThemeTokens() const;
};

/**
 * Desktop floating candidate + preedit window geometry & typography metrics
 * (1:1 port of ime-view/HardwareCandidateBarView.kt + ZheGuangImeService.kt constants).
 */
struct CandidateLookMetrics {
  // Window & container geometry (dp)
  float heightDp = 56.0f;               // HEIGHT_DP (PREEDIT_ROW_DP + CANDIDATE_ROW_DP, excl. vertical padding)
  float preeditRowDp = 22.0f;           // PREEDIT_ROW_DP
  float candidateRowDp = 34.0f;         // CANDIDATE_ROW_DP
  float paddingHorizontalDp = 10.0f;    // Balanced outer horizontal inset for concentric corners
  float paddingVerticalDp = 4.0f;       // PADDING_VERTICAL_DP
  float floatElevationDp = 6.0f;        // FLOAT_ELEVATION_DP
  float boardCornerRadiusDp = 12.0f;    // KeyboardSkin.boardCornerRadiusDp
  float pillCornerRadiusDp = 12.0f;     // KeyboardSkin.cornerRadiusDp
  float borderWidthDp = 1.0f;           // HardwareCandidateBarView.drawBoard: density * 1.0f

  // Floating popup placement (ZheGuangImeService.kt:12093-12095)
  float floatMarginDp = 8.0f;           // HARDWARE_FLOAT_MARGIN_DP
  float floatGapDp = 6.0f;              // HARDWARE_FLOAT_GAP_DP
  float maxFloatWidthDp = 560.0f;       // HARDWARE_FLOAT_MAX_WIDTH_DP

  // Candidate slots & pagination
  int maxPerPage = 9;                   // MAX_PER_PAGE
  float itemPaddingDp = 24.0f;          // ITEM_PADDING_DP (12dp left + 12dp right inside pill)
  float itemGapDp = 4.0f;               // ITEM_GAP_DP
  float numberGapDp = 3.0f;             // NUMBER_GAP_DP
  float pillVerticalInsetDp = 3.0f;     // Matches 28dp control height cleanly inside 34dp row

  float effectivePopupBoardRadiusDp() const {
    return std::clamp(14.0f + (boardCornerRadiusDp - 12.0f) * 0.16f, 13.0f, 16.0f);
  }
  float effectivePopupPillRadiusDp() const {
    const float maxPill = std::max(4.0f, (candidateRowDp - 2.0f * pillVerticalInsetDp) * 0.5f);
    const float concentric = effectivePopupBoardRadiusDp() - (paddingVerticalDp + pillVerticalInsetDp);
    return std::clamp(concentric, 6.0f, maxPill);
  }

  // Right-side controls (dp)
  float controlGapDp = 4.0f;            // CONTROL_GAP_DP
  float controlHeightDp = 28.0f;        // CONTROL_HEIGHT_DP
  float arrowWidthDp = 22.0f;           // ARROW_WIDTH_DP
  float languageWidthDp = 32.0f;        // LANGUAGE_WIDTH_DP (min width; expands to label + 14dp)
  float languageExtraPadDp = 14.0f;     // compactWidthPx / updateGeometry
  float keyboardWidthDp = 32.0f;        // KEYBOARD_WIDTH_DP

  // Typography (sp) & scaling
  float preeditTextSp = 14.0f;          // PREEDIT_TEXT_SP
  float candidateTextSp = 17.0f;        // CANDIDATE_TEXT_SP
  float numberTextSp = 12.0f;           // NUMBER_TEXT_SP
  float controlTextSp = 15.0f;          // CONTROL_TEXT_SP
  float commentScale = 0.6f;            // CandidateStripView.COMMENT_SCALE
  float commentAlpha = 0.690196f;       // 0xB0 / 255.0f
  float fontScale = 1.0f;               // clamped to [0.7f, 1.6f]
  float candidateTextScale = 1.0f;      // clamped to [0.6f, 1.6f]

  // Pill styling
  float candidatePillAlpha = 0.08f;     // ZgSettings.DEFAULT_CANDIDATE_PILL_ALPHA
  uint32_t candidatePillColor = 0;      // 0 = auto (highlight for strong, candidateText for normal)
  bool candidateFirstPillOnly = false;  // true = only draw resting pill for the first candidate

  /** Actual candidate sp after fontScale * candidateTextScale and row cap (CANDIDATE_ROW_DP - 8dp). */
  float effectiveCandidateSp() const;
};

/**
 * Look overrides & metadata for a named builtin preset
 * (1:1 port of settings/BuiltinPresets.kt Preset + LookSpec).
 */
struct PresetSkinSpec {
  std::string_view id;
  std::string_view nameUtf8;
  uint32_t seedColor = 0xFF4285F4u;
  float keyboardAlpha = 0.85f;
  float keyCornerRadiusDp = 12.0f;
  float keyboardCornerRadiusDp = 12.0f;
  float keyGapDp = 2.0f;
  uint32_t keyFillColor = 0;
  float keyFillAlpha = 1.0f;
  uint32_t keyBorderColor = 0;
  float keyBorderAlpha = 1.0f;
  float keyBorderWidthDp = 1.0f;
  bool keyShadowEnabled = true;
  uint32_t fontColor = 0;               // 0 = follow M3 scheme; != 0 overrides RGB of keyText/keyHint/candidateText
  float candidatePillAlpha = 0.08f;
  uint32_t candidatePillColor = 0;      // 0 = auto
  float candidateTextScale = 1.0f;
};

/**
 * Resolved runtime skin consumed by ZheGuangServer.exe D2D/DWrite renderer
 * (combines ThemeTokens + KeyboardSkin + LookSpec + CandidateLookMetrics).
 */
struct SkinTokens {
  ThemeTokens tokens;
  uint32_t popupBackground = 0xFFFFFFFFu;
  uint32_t popupText = 0xFF1B1D21u;
  uint32_t effectiveBackdrop = 0xFFEBEDF9u; // Opaque RGB of keyboardBackground
  uint32_t fontColor = 0;                   // Non-zero if preset/user forced font RGB
  float keyboardAlpha = 0.85f;              // Retained for board transparency; desktop popup fills opaque(kb)
  float keyCornerRadiusDp = 12.0f;
  float boardCornerRadiusDp = 12.0f;
  float keyGapDp = 2.0f;
  uint32_t keyFillColor = 0;
  float keyFillAlpha = 1.0f;
  uint32_t keyBorderColor = 0;
  float keyBorderAlpha = 1.0f;
  float keyBorderWidthDp = 1.0f;
  bool keyShadowEnabled = true;
  CandidateLookMetrics metrics;

  /** Resolve from M3 seed + dark flag + optional preset look overrides. */
  static SkinTokens fromSeed(uint32_t seed, bool dark, const PresetSkinSpec* preset = nullptr);

  /** Resolve from static ThemeTokens (light/dark fallback) + default metrics. */
  static SkinTokens fromThemeTokens(const ThemeTokens& tokens);

  /** Resolve by preset id ("default" or one of the 8 BuiltinPresets); unknown id falls back to default seed. */
  static SkinTokens fromPreset(std::string_view presetId, bool dark, uint32_t fallbackSeed = 0xFF4285F4u);
};

// --- ColorMath (1:1 port of core/MaterialColor.kt internal object ColorMath) ---
namespace ColorMath {
struct Lch {
  double l;
  double c;
  double h;
};

Lch lch(uint32_t argb);
uint32_t argb(double lightness, double chroma, double hue);
uint32_t mix(uint32_t from, uint32_t to, float t);
uint32_t withAlpha(uint32_t color, int alpha);
constexpr uint32_t opaque(uint32_t color) { return (color & 0x00FFFFFFu) | 0xFF000000u; }
}  // namespace ColorMath

// --- MaterialSchemes & PaletteSeeds ---
namespace MaterialSchemes {
MaterialScheme tonalSpot(uint32_t seed, bool dark);
uint32_t seedOf(const std::vector<uint32_t>& colors);
}  // namespace MaterialSchemes

namespace PaletteSeeds {
inline constexpr uint32_t DEFAULT_SEED = 0xFF4285F4u;
const std::vector<uint32_t>& presets();  // 12 swatches (MaterialColor.kt:190-203)
}  // namespace PaletteSeeds

namespace BuiltinPresets {
const std::vector<PresetSkinSpec>& all();  // 8 presets (BuiltinPresets.kt:85-355)
const PresetSkinSpec* findById(std::string_view id);
}  // namespace BuiltinPresets

// --- ColorContrast (1:1 port of core/ColorContrast.kt) ---
namespace ColorContrast {
inline constexpr uint32_t LIGHT_FOREGROUND = 0xFFEDEDEDu;
inline constexpr uint32_t DARK_FOREGROUND = 0xFF1B1D21u;
inline constexpr float MIN_CONTRAST = 3.0f;

float relativeLuminance(uint32_t color);
float contrastRatio(uint32_t first, uint32_t second);
uint32_t composite(uint32_t overlay, uint32_t backdrop);
uint32_t readableOn(uint32_t backdrop, uint32_t preferred);
uint32_t accentOn(uint32_t backdrop, uint32_t accent);
uint32_t blend(uint32_t from, uint32_t to, float fraction);
}  // namespace ColorContrast

// --- CandidatePill (1:1 port of ime-view/CandidateStripView.kt:471-492) ---
namespace CandidatePill {
inline constexpr float STRONG_FACTOR = 2.0f;
uint32_t base(uint32_t custom, bool strong, uint32_t highlight, uint32_t normal);
uint32_t color(uint32_t baseColor, float alpha, bool strong);
uint32_t ink(uint32_t pill, uint32_t backdrop, uint32_t preferred);
}  // namespace CandidatePill

// --- CandidatePaging (1:1 port of core/CandidatePaging.kt) ---
namespace CandidatePaging {
std::vector<int> paginate(const std::vector<float>& widths, float available, int maxPerPage, float itemGap = 0.0f);
int pageOf(const std::vector<int>& starts, int index);
int pageSize(const std::vector<int>& starts, int page, int total);
}  // namespace CandidatePaging

}  // namespace zg

#endif  // ZG_WINDOWS_COMMON_SKIN_TOKENS_H_
