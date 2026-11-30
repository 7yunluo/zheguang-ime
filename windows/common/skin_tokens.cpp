// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include "skin_tokens.h"

#include <algorithm>
#include <array>
#include <cmath>

namespace zg {
namespace {

constexpr double kXn = 0.95047;
constexpr double kYn = 1.0;
constexpr double kZn = 1.08883;
constexpr double kEpsilon = 216.0 / 24389.0;
constexpr double kKappa = 24389.0 / 27.0;
constexpr double kMaxChroma = 150.0;
constexpr int kGamutSteps = 20;
constexpr double kPi = 3.14159265358979323846;

constexpr float kPrimaryChroma = 36.0f;
constexpr float kSecondaryChroma = 16.0f;
constexpr float kNeutralChroma = 6.0f;
constexpr float kNeutralVariantChroma = 8.0f;
constexpr float kNeutralSeedChroma = 8.0f;

constexpr float kPressTintLight = 0.20f;
constexpr float kPressTintDark = 0.30f;
constexpr float kAccentPressTint = 0.20f;
constexpr int kSplitAlpha = 0x59;
constexpr int kStrokeAlpha = 0x66;

constexpr int kBlendSteps = 10;

double toLinear(double value) {
  return value <= 0.04045 ? value / 12.92
                          : std::pow((value + 0.055) / 1.055, 2.4);
}

double toSrgb(double value) {
  return value <= 0.0031308 ? value * 12.92
                            : 1.055 * std::pow(value, 1.0 / 2.4) - 0.055;
}

double labF(double value) {
  return value > kEpsilon ? std::cbrt(value)
                          : (kKappa * value + 16.0) / 116.0;
}

double labFInverse(double value) {
  const double cube = value * value * value;
  return cube > kEpsilon ? cube : (116.0 * value - 16.0) / kKappa;
}

struct RgbLinear {
  double r;
  double g;
  double b;
};

RgbLinear toRgb(double lightness, double chroma, double hue) {
  const double rad = hue * (kPi / 180.0);
  const double a = chroma * std::cos(rad);
  const double b = chroma * std::sin(rad);
  const double fy = (lightness + 16.0) / 116.0;
  const double fx = fy + a / 500.0;
  const double fz = fy - b / 200.0;
  const double x = kXn * labFInverse(fx);
  const double y = kYn * labFInverse(fy);
  const double z = kZn * labFInverse(fz);
  return {
      3.2404542 * x - 1.5371385 * y - 0.4985314 * z,
      -0.9692660 * x + 1.8760108 * y + 0.0415560 * z,
      0.0556434 * x - 0.2040259 * y + 1.0572252 * z,
  };
}

bool inGamut(const RgbLinear& rgb) {
  return rgb.r >= -0.0005 && rgb.r <= 1.0005 &&
         rgb.g >= -0.0005 && rgb.g <= 1.0005 &&
         rgb.b >= -0.0005 && rgb.b <= 1.0005;
}

uint32_t packChannel(double v) {
  const double srgb = toSrgb(std::clamp(v, 0.0, 1.0));
  const long long rounded = std::llround(srgb * 255.0);
  return static_cast<uint32_t>(std::clamp(rounded, 0LL, 255LL));
}

uint32_t packRgb(const RgbLinear& rgb) {
  const uint32_t r = packChannel(rgb.r);
  const uint32_t g = packChannel(rgb.g);
  const uint32_t b = packChannel(rgb.b);
  return 0xFF000000u | (r << 16) | (g << 8) | b;
}

uint32_t toneColor(float hue, float chroma, int tone) {
  const int clamped = std::clamp(tone, 0, 100);
  return ColorMath::argb(static_cast<double>(clamped),
                         static_cast<double>(chroma),
                         static_cast<double>(hue));
}

int blendLinear(int from, int to, float t) {
  return std::clamp(static_cast<int>(from + (to - from) * t), 0, 255);
}

uint32_t contrastPick(uint32_t backdrop) {
  const float light =
      ColorContrast::contrastRatio(ColorContrast::LIGHT_FOREGROUND, backdrop);
  const float dark =
      ColorContrast::contrastRatio(ColorContrast::DARK_FOREGROUND, backdrop);
  return light >= dark ? ColorContrast::LIGHT_FOREGROUND
                       : ColorContrast::DARK_FOREGROUND;
}

uint32_t replaceRgbKeepAlpha(uint32_t rgbSource, uint32_t alphaSource) {
  return (rgbSource & 0x00FFFFFFu) | (alphaSource & 0xFF000000u);
}

}  // namespace

ThemeTokens ThemeTokens::light() {
  ThemeTokens t;
  t.keyboardBackground = 0xF2F2F3F5u;
  t.keyBackground = 0xFFFFFFFFu;
  t.keyPressed = 0xFFD8DBE1u;
  t.keyHint = 0xFF7A7F87u;
  t.keyText = 0xFF1B1D21u;
  t.candidateBarBackground = 0x00000000u;
  t.candidateText = 0xFF1B1D21u;
  t.candidateHighlight = 0xFF1A73E8u;
  t.splitLine = 0x14000000u;
  t.accentKey = 0xFF3D7EFFu;
  t.accentKeyPressed = 0xFF6B9BFFu;
  t.keyStroke = 0x14000000u;
  t.toolIcon = 0xDD1B1D21u;
  return t;
}

ThemeTokens ThemeTokens::dark() {
  ThemeTokens t;
  t.keyboardBackground = 0xF21B1B1Du;
  t.keyBackground = 0x2EFFFFFFu;
  t.keyPressed = 0x5CFFFFFFu;
  t.keyHint = 0x8AFFFFFFu;
  t.keyText = 0xFFFFFFFFu;
  t.candidateBarBackground = 0x00000000u;
  t.candidateText = 0xFFEDEDEDu;
  t.candidateHighlight = 0xFF8AB4F8u;
  t.splitLine = 0x1AFFFFFFu;
  t.accentKey = 0xFF3D7EFFu;
  t.accentKeyPressed = 0xFF6B9BFFu;
  t.keyStroke = 0x1FFFFFFFu;
  t.toolIcon = 0xCCFFFFFFu;
  return t;
}

ThemeTokens MaterialScheme::toThemeTokens() const {
  ThemeTokens t;
  t.keyboardBackground = dark ? surface : surfaceContainer;
  t.keyBackground = dark ? surfaceContainerHigh : surfaceContainerLowest;
  t.keyPressed = ColorMath::mix(t.keyBackground, primary,
                                dark ? kPressTintDark : kPressTintLight);
  t.keyHint = outline;
  t.keyText = onSurface;
  t.candidateBarBackground = 0x00000000u;
  t.candidateText = onSurface;
  t.candidateHighlight = primary;
  t.splitLine = ColorMath::withAlpha(outlineVariant, kSplitAlpha);
  t.accentKey = primary;
  t.accentKeyPressed = ColorMath::mix(primary, onPrimary, kAccentPressTint);
  t.keyStroke = ColorMath::withAlpha(outlineVariant, kStrokeAlpha);
  t.toolIcon = onSurfaceVariant;
  return t;
}

float CandidateLookMetrics::effectiveCandidateSp() const {
  const float fs = std::clamp(fontScale, 0.7f, 1.6f);
  const float cts = std::clamp(candidateTextScale, 0.6f, 1.6f);
  return std::min(candidateTextSp * fs * cts, candidateRowDp - 8.0f);
}

SkinTokens SkinTokens::fromThemeTokens(const ThemeTokens& tokens) {
  SkinTokens skin;
  skin.tokens = tokens;
  const float r = static_cast<float>((tokens.keyboardBackground >> 16) & 0xFFu);
  const float g = static_cast<float>((tokens.keyboardBackground >> 8) & 0xFFu);
  const float b = static_cast<float>(tokens.keyboardBackground & 0xFFu);
  const float lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255.0f;
  const bool isDarkBoard = lum < 0.5f;
  skin.popupBackground = isDarkBoard ? 0xFF3A3D45u : 0xFFFFFFFFu;
  skin.popupText = isDarkBoard ? 0xFFFFFFFFu : 0xFF1B1D21u;
  skin.effectiveBackdrop = ColorMath::opaque(tokens.keyboardBackground);
  return skin;
}

SkinTokens SkinTokens::fromSeed(uint32_t seed, bool dark,
                                const PresetSkinSpec* preset) {
  const MaterialScheme scheme = MaterialSchemes::tonalSpot(seed, dark);
  SkinTokens skin = fromThemeTokens(scheme.toThemeTokens());
  const float targetBoardAlpha =
      preset != nullptr ? preset->keyboardAlpha : skin.keyboardAlpha;
  skin.keyboardAlpha = targetBoardAlpha;
  skin.tokens.keyboardBackground = ColorMath::withAlpha(
      skin.tokens.keyboardBackground,
      static_cast<int>(std::clamp(targetBoardAlpha, 0.0f, 1.0f) * 255.0f));
  skin.effectiveBackdrop = ColorMath::opaque(skin.tokens.keyboardBackground);
  if (preset != nullptr) {
    skin.keyCornerRadiusDp = preset->keyCornerRadiusDp;
    skin.boardCornerRadiusDp = preset->keyboardCornerRadiusDp;
    skin.keyGapDp = preset->keyGapDp;
    skin.keyFillColor = preset->keyFillColor;
    skin.keyFillAlpha = preset->keyFillAlpha;
    skin.keyBorderColor = preset->keyBorderColor;
    skin.keyBorderAlpha = preset->keyBorderAlpha;
    skin.keyBorderWidthDp = preset->keyBorderWidthDp;
    skin.keyShadowEnabled = preset->keyShadowEnabled;
    skin.fontColor = preset->fontColor;
    skin.metrics.boardCornerRadiusDp = preset->keyboardCornerRadiusDp;
    skin.metrics.pillCornerRadiusDp = preset->keyCornerRadiusDp;
    skin.metrics.candidatePillAlpha = preset->candidatePillAlpha;
    skin.metrics.candidatePillColor = preset->candidatePillColor;
    skin.metrics.candidateTextScale = preset->candidateTextScale;
    if (preset->fontColor != 0) {
      skin.tokens.keyText =
          replaceRgbKeepAlpha(preset->fontColor, skin.tokens.keyText);
      skin.tokens.keyHint =
          replaceRgbKeepAlpha(preset->fontColor, skin.tokens.keyHint);
      skin.tokens.candidateText =
          replaceRgbKeepAlpha(preset->fontColor, skin.tokens.candidateText);
    }
  }
  return skin;
}

SkinTokens SkinTokens::fromPreset(std::string_view presetId, bool dark,
                                  uint32_t fallbackSeed) {
  if (const PresetSkinSpec* preset = BuiltinPresets::findById(presetId)) {
    return fromSeed(preset->seedColor, dark, preset);
  }
  return fromSeed(fallbackSeed, dark, nullptr);
}

namespace ColorMath {

Lch lch(uint32_t argb) {
  const double r = toLinear(((argb >> 16) & 0xFFu) / 255.0);
  const double g = toLinear(((argb >> 8) & 0xFFu) / 255.0);
  const double b = toLinear((argb & 0xFFu) / 255.0);
  const double x = (0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / kXn;
  const double y = (0.2126729 * r + 0.7151522 * g + 0.0721750 * b) / kYn;
  const double z = (0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / kZn;
  const double fx = labF(x);
  const double fy = labF(y);
  const double fz = labF(z);
  const double lightness = 116.0 * fy - 16.0;
  const double a = 500.0 * (fx - fy);
  const double bb = 200.0 * (fy - fz);
  const double chroma = std::sqrt(a * a + bb * bb);
  double hue = 0.0;
  if (chroma >= 0.01) {
    const double deg = std::atan2(bb, a) * (180.0 / kPi);
    hue = deg < 0.0 ? deg + 360.0 : deg;
  }
  return {lightness, chroma, hue};
}

uint32_t argb(double lightness, double chroma, double hue) {
  if (lightness <= 0.0) {
    return 0xFF000000u;
  }
  if (lightness >= 100.0) {
    return 0xFFFFFFFFu;
  }
  double c = std::clamp(chroma, 0.0, kMaxChroma);
  if (!inGamut(toRgb(lightness, c, hue))) {
    double low = 0.0;
    double high = c;
    for (int i = 0; i < kGamutSteps; ++i) {
      const double mid = (low + high) / 2.0;
      if (inGamut(toRgb(lightness, mid, hue))) {
        low = mid;
      } else {
        high = mid;
      }
    }
    c = low;
  }
  return packRgb(toRgb(lightness, c, hue));
}

uint32_t mix(uint32_t from, uint32_t to, float t) {
  const float k = std::clamp(t, 0.0f, 1.0f);
  const int r1 = static_cast<int>((from >> 16) & 0xFFu);
  const int g1 = static_cast<int>((from >> 8) & 0xFFu);
  const int b1 = static_cast<int>(from & 0xFFu);
  const int r2 = static_cast<int>((to >> 16) & 0xFFu);
  const int g2 = static_cast<int>((to >> 8) & 0xFFu);
  const int b2 = static_cast<int>(to & 0xFFu);
  const uint32_t r =
      static_cast<uint32_t>(std::clamp(static_cast<int>(r1 + (r2 - r1) * k), 0, 255));
  const uint32_t g =
      static_cast<uint32_t>(std::clamp(static_cast<int>(g1 + (g2 - g1) * k), 0, 255));
  const uint32_t b =
      static_cast<uint32_t>(std::clamp(static_cast<int>(b1 + (b2 - b1) * k), 0, 255));
  return 0xFF000000u | (r << 16) | (g << 8) | b;
}

uint32_t withAlpha(uint32_t color, int alpha) {
  return (color & 0x00FFFFFFu) |
         (static_cast<uint32_t>(std::clamp(alpha, 0, 255)) << 24);
}

}  // namespace ColorMath

namespace MaterialSchemes {

MaterialScheme tonalSpot(uint32_t seed, bool dark) {
  const ColorMath::Lch seedLch = ColorMath::lch(seed);
  const float hue = static_cast<float>(seedLch.h);
  const float chroma = static_cast<float>(seedLch.c);
  const float primaryChroma =
      chroma < kNeutralSeedChroma ? chroma : kPrimaryChroma;
  const auto p = [&](int t) { return toneColor(hue, primaryChroma, t); };
  const auto s = [&](int t) { return toneColor(hue, kSecondaryChroma, t); };
  const auto n = [&](int t) { return toneColor(hue, kNeutralChroma, t); };
  const auto v = [&](int t) { return toneColor(hue, kNeutralVariantChroma, t); };

  MaterialScheme scheme;
  scheme.dark = dark;
  if (dark) {
    scheme.primary = p(80);
    scheme.onPrimary = p(20);
    scheme.primaryContainer = p(30);
    scheme.onPrimaryContainer = p(90);
    scheme.secondaryContainer = s(30);
    scheme.onSecondaryContainer = s(90);
    scheme.surface = n(10);
    scheme.surfaceContainerLowest = n(4);
    scheme.surfaceContainerLow = n(10);
    scheme.surfaceContainer = n(12);
    scheme.surfaceContainerHigh = n(17);
    scheme.surfaceContainerHighest = n(22);
    scheme.onSurface = n(90);
    scheme.surfaceVariant = v(30);
    scheme.onSurfaceVariant = v(80);
    scheme.outline = v(60);
    scheme.outlineVariant = v(30);
    scheme.inverseSurface = n(90);
    scheme.inverseOnSurface = n(20);
  } else {
    scheme.primary = p(40);
    scheme.onPrimary = p(100);
    scheme.primaryContainer = p(90);
    scheme.onPrimaryContainer = p(10);
    scheme.secondaryContainer = s(90);
    scheme.onSecondaryContainer = s(10);
    scheme.surface = n(99);
    scheme.surfaceContainerLowest = n(100);
    scheme.surfaceContainerLow = n(96);
    scheme.surfaceContainer = n(94);
    scheme.surfaceContainerHigh = n(92);
    scheme.surfaceContainerHighest = n(90);
    scheme.onSurface = n(10);
    scheme.surfaceVariant = v(90);
    scheme.onSurfaceVariant = v(30);
    scheme.outline = v(50);
    scheme.outlineVariant = v(80);
    scheme.inverseSurface = n(20);
    scheme.inverseOnSurface = n(95);
  }
  return scheme;
}

uint32_t seedOf(const std::vector<uint32_t>& colors) {
  if (colors.empty()) {
    return PaletteSeeds::DEFAULT_SEED;
  }
  uint32_t best = colors.front();
  double bestChroma = ColorMath::lch(best).c;
  for (size_t i = 1; i < colors.size(); ++i) {
    const double c = ColorMath::lch(colors[i]).c;
    if (c > bestChroma) {
      bestChroma = c;
      best = colors[i];
    }
  }
  return best;
}

}  // namespace MaterialSchemes

namespace PaletteSeeds {

const std::vector<uint32_t>& presets() {
  static const std::vector<uint32_t> kPresets = {
      0xFF4285F4u,
      0xFF26A69Au,
      0xFF66BB6Au,
      0xFFC0CA33u,
      0xFFF9AB00u,
      0xFFEF6C00u,
      0xFFE53935u,
      0xFFEC407Au,
      0xFFAB47BCu,
      0xFF7E57C2u,
      0xFF8D6E63u,
      0xFF546E7Au,
  };
  return kPresets;
}

}  // namespace PaletteSeeds

namespace BuiltinPresets {

const std::vector<PresetSkinSpec>& all() {
  static const std::vector<PresetSkinSpec> kAll = {
      PresetSkinSpec{
          .id = "qingci",
          .nameUtf8 = "青瓷听雨",
          .seedColor = 0xFF26A69Au,
          .keyboardAlpha = 0.90f,
          .keyCornerRadiusDp = 14.0f,
          .keyboardCornerRadiusDp = 18.0f,
          .keyGapDp = 3.0f,
          .keyFillColor = 0,
          .keyFillAlpha = 0.90f,
          .keyBorderColor = 0,
          .keyBorderAlpha = 0.65f,
          .keyBorderWidthDp = 1.0f,
          .keyShadowEnabled = true,
          .fontColor = 0,
          .candidatePillAlpha = 0.10f,
          .candidatePillColor = 0,
          .candidateTextScale = 1.00f,
      },
      PresetSkinSpec{
          .id = "moye",
          .nameUtf8 = "墨夜流金",
          .seedColor = 0xFFD4AF37u,
          .keyboardAlpha = 0.88f,
          .keyCornerRadiusDp = 10.0f,
          .keyboardCornerRadiusDp = 16.0f,
          .keyGapDp = 2.0f,
          .keyFillColor = 0,
          .keyFillAlpha = 0.78f,
          .keyBorderColor = 0x66D4AF37u,
          .keyBorderAlpha = 0.55f,
          .keyBorderWidthDp = 1.0f,
          .keyShadowEnabled = true,
          .fontColor = 0,
          .candidatePillAlpha = 0.12f,
          .candidatePillColor = 0xFFD4AF37u,
          .candidateTextScale = 1.00f,
      },
      PresetSkinSpec{
          .id = "sakura",
          .nameUtf8 = "樱见",
          .seedColor = 0xFFEC407Au,
          .keyboardAlpha = 0.78f,
          .keyCornerRadiusDp = 18.0f,
          .keyboardCornerRadiusDp = 24.0f,
          .keyGapDp = 4.0f,
          .keyFillColor = 0,
          .keyFillAlpha = 0.82f,
          .keyBorderColor = 0x40FFFFFFu,
          .keyBorderAlpha = 0.50f,
          .keyBorderWidthDp = 1.0f,
          .keyShadowEnabled = true,
          .fontColor = 0,
          .candidatePillAlpha = 0.16f,
          .candidatePillColor = 0,
          .candidateTextScale = 1.05f,
      },
      PresetSkinSpec{
          .id = "aurora",
          .nameUtf8 = "极光漫游",
          .seedColor = 0xFF625AD8u,
          .keyboardAlpha = 0.72f,
          .keyCornerRadiusDp = 16.0f,
          .keyboardCornerRadiusDp = 22.0f,
          .keyGapDp = 3.0f,
          .keyFillColor = 0,
          .keyFillAlpha = 0.62f,
          .keyBorderColor = 0x66A5B4FCu,
          .keyBorderAlpha = 0.65f,
          .keyBorderWidthDp = 1.0f,
          .keyShadowEnabled = false,
          .fontColor = 0,
          .candidatePillAlpha = 0.18f,
          .candidatePillColor = 0xFFA5B4FCu,
          .candidateTextScale = 1.02f,
      },
      PresetSkinSpec{
          .id = "latte",
          .nameUtf8 = "燕麦拿铁",
          .seedColor = 0xFF8D6E63u,
          .keyboardAlpha = 0.86f,
          .keyCornerRadiusDp = 20.0f,
          .keyboardCornerRadiusDp = 26.0f,
          .keyGapDp = 4.0f,
          .keyFillColor = 0xFFFFFAF4u,
          .keyFillAlpha = 0.80f,
          .keyBorderColor = 0x33A1887Fu,
          .keyBorderAlpha = 0.55f,
          .keyBorderWidthDp = 1.0f,
          .keyShadowEnabled = false,
          .fontColor = 0xFF4E342Eu,
          .candidatePillAlpha = 0.12f,
          .candidatePillColor = 0xFFD7B899u,
          .candidateTextScale = 1.00f,
      },
      PresetSkinSpec{
          .id = "neon",
          .nameUtf8 = "霓虹脉冲",
          .seedColor = 0xFF7827E6u,
          .keyboardAlpha = 0.76f,
          .keyCornerRadiusDp = 14.0f,
          .keyboardCornerRadiusDp = 20.0f,
          .keyGapDp = 2.0f,
          .keyFillColor = 0,
          .keyFillAlpha = 0.55f,
          .keyBorderColor = 0xAA7827E6u,
          .keyBorderAlpha = 0.80f,
          .keyBorderWidthDp = 1.5f,
          .keyShadowEnabled = false,
          .fontColor = 0xFFF3E8FFu,
          .candidatePillAlpha = 0.22f,
          .candidatePillColor = 0xFFAA4FF6u,
          .candidateTextScale = 1.00f,
      },
      PresetSkinSpec{
          .id = "mint",
          .nameUtf8 = "薄荷汽水",
          .seedColor = 0xFF00BCD4u,
          .keyboardAlpha = 0.80f,
          .keyCornerRadiusDp = 16.0f,
          .keyboardCornerRadiusDp = 22.0f,
          .keyGapDp = 3.0f,
          .keyFillColor = 0,
          .keyFillAlpha = 0.75f,
          .keyBorderColor = 0,
          .keyBorderAlpha = 0.45f,
          .keyBorderWidthDp = 1.0f,
          .keyShadowEnabled = true,
          .fontColor = 0,
          .candidatePillAlpha = 0.14f,
          .candidatePillColor = 0xFF4DD0E1u,
          .candidateTextScale = 1.00f,
      },
      PresetSkinSpec{
          .id = "peach",
          .nameUtf8 = "蜜桃气泡",
          .seedColor = 0xFFFF7043u,
          .keyboardAlpha = 0.82f,
          .keyCornerRadiusDp = 18.0f,
          .keyboardCornerRadiusDp = 22.0f,
          .keyGapDp = 4.0f,
          .keyFillColor = 0,
          .keyFillAlpha = 0.78f,
          .keyBorderColor = 0x33FF7043u,
          .keyBorderAlpha = 0.50f,
          .keyBorderWidthDp = 1.0f,
          .keyShadowEnabled = true,
          .fontColor = 0,
          .candidatePillAlpha = 0.16f,
          .candidatePillColor = 0xFFFFAB91u,
          .candidateTextScale = 1.00f,
      },
  };
  return kAll;
}

const PresetSkinSpec* findById(std::string_view id) {
  for (const auto& preset : all()) {
    if (preset.id == id) {
      return &preset;
    }
  }
  return nullptr;
}

}  // namespace BuiltinPresets

namespace ColorContrast {

namespace {

float linearChannel(int channel) {
  const float c = static_cast<float>(channel) / 255.0f;
  return c <= 0.03928f ? c / 12.92f
                       : std::pow((c + 0.055f) / 1.055f, 2.4f);
}

}  // namespace

float relativeLuminance(uint32_t color) {
  const int r = static_cast<int>((color >> 16) & 0xFFu);
  const int g = static_cast<int>((color >> 8) & 0xFFu);
  const int b = static_cast<int>(color & 0xFFu);
  return 0.2126f * linearChannel(r) + 0.7152f * linearChannel(g) +
         0.0722f * linearChannel(b);
}

float contrastRatio(uint32_t first, uint32_t second) {
  const float a = relativeLuminance(first);
  const float b = relativeLuminance(second);
  return (std::max(a, b) + 0.05f) / (std::min(a, b) + 0.05f);
}

uint32_t blend(uint32_t from, uint32_t to, float fraction) {
  const float t = std::clamp(fraction, 0.0f, 1.0f);
  const uint32_t r = static_cast<uint32_t>(blendLinear(
      static_cast<int>((from >> 16) & 0xFFu),
      static_cast<int>((to >> 16) & 0xFFu), t));
  const uint32_t g = static_cast<uint32_t>(blendLinear(
      static_cast<int>((from >> 8) & 0xFFu),
      static_cast<int>((to >> 8) & 0xFFu), t));
  const uint32_t b = static_cast<uint32_t>(blendLinear(
      static_cast<int>(from & 0xFFu),
      static_cast<int>(to & 0xFFu), t));
  return 0xFF000000u | (r << 16) | (g << 8) | b;
}

uint32_t composite(uint32_t overlay, uint32_t backdrop) {
  const float alpha = static_cast<float>((overlay >> 24) & 0xFFu) / 255.0f;
  if (alpha <= 0.0f) {
    return backdrop;
  }
  if (alpha >= 1.0f) {
    return ColorMath::opaque(overlay);
  }
  const uint32_t r = static_cast<uint32_t>(blendLinear(
      static_cast<int>((backdrop >> 16) & 0xFFu),
      static_cast<int>((overlay >> 16) & 0xFFu), alpha));
  const uint32_t g = static_cast<uint32_t>(blendLinear(
      static_cast<int>((backdrop >> 8) & 0xFFu),
      static_cast<int>((overlay >> 8) & 0xFFu), alpha));
  const uint32_t b = static_cast<uint32_t>(blendLinear(
      static_cast<int>(backdrop & 0xFFu),
      static_cast<int>(overlay & 0xFFu), alpha));
  return 0xFF000000u | (r << 16) | (g << 8) | b;
}

uint32_t readableOn(uint32_t backdrop, uint32_t preferred) {
  if (contrastRatio(preferred, backdrop) >= MIN_CONTRAST) {
    return preferred;
  }
  return contrastPick(backdrop);
}

uint32_t accentOn(uint32_t backdrop, uint32_t accent) {
  if (contrastRatio(accent, backdrop) >= MIN_CONTRAST) {
    return accent;
  }
  const uint32_t target = contrastPick(backdrop);
  uint32_t best = accent;
  for (int step = 1; step <= kBlendSteps; ++step) {
    const uint32_t cand =
        blend(accent, target, static_cast<float>(step) / static_cast<float>(kBlendSteps));
    if (contrastRatio(cand, backdrop) >= MIN_CONTRAST) {
      return cand;
    }
    if (contrastRatio(cand, backdrop) > contrastRatio(best, backdrop)) {
      best = cand;
    }
  }
  return contrastRatio(target, backdrop) > contrastRatio(best, backdrop)
             ? target
             : best;
}

}  // namespace ColorContrast

namespace CandidatePill {

uint32_t base(uint32_t custom, bool strong, uint32_t highlight,
              uint32_t normal) {
  if (custom != 0) {
    return custom;
  }
  return strong ? highlight : normal;
}

uint32_t color(uint32_t baseColor, float alpha, bool strong) {
  const float ratio = strong ? std::min(alpha * STRONG_FACTOR, 1.0f) : alpha;
  const int value = std::clamp(
      static_cast<int>(std::clamp(ratio, 0.0f, 1.0f) * 255.0f), 0, 255);
  return (baseColor & 0x00FFFFFFu) | (static_cast<uint32_t>(value) << 24);
}

uint32_t ink(uint32_t pill, uint32_t backdrop, uint32_t preferred) {
  const uint32_t inkRgb = ColorContrast::readableOn(
      ColorContrast::composite(pill, backdrop), preferred);
  return (inkRgb & 0x00FFFFFFu) | (preferred & 0xFF000000u);
}

}  // namespace CandidatePill

namespace CandidatePaging {

std::vector<int> paginate(const std::vector<float>& widths, float available,
                          int maxPerPage, float itemGap) {
  if (widths.empty()) {
    return {};
  }
  const int limit = std::max(1, maxPerPage);
  const int total = static_cast<int>(widths.size());
  if (available <= 0.0f) {
    std::vector<int> starts;
    starts.reserve(static_cast<size_t>(total));
    for (int i = 0; i < total; ++i) {
      starts.push_back(i);
    }
    return starts;
  }
  std::vector<int> starts;
  int start = 0;
  while (start < total) {
    starts.push_back(start);
    float used = widths[static_cast<size_t>(start)];
    int count = 1;
    while (start + count < total && count < limit) {
      const float next = widths[static_cast<size_t>(start + count)] + itemGap;
      if (used + next > available) {
        break;
      }
      used += next;
      ++count;
    }
    start += count;
  }
  return starts;
}

int pageOf(const std::vector<int>& starts, int index) {
  if (starts.empty()) {
    return 0;
  }
  int page = 0;
  for (size_t i = 0; i < starts.size(); ++i) {
    if (starts[i] <= index) {
      page = static_cast<int>(i);
    } else {
      break;
    }
  }
  return page;
}

int pageSize(const std::vector<int>& starts, int page, int total) {
  if (starts.empty()) {
    return 0;
  }
  const int current =
      std::clamp(page, 0, static_cast<int>(starts.size()) - 1);
  const int clampedTotal = std::max(0, total);
  const int start =
      std::clamp(starts[static_cast<size_t>(current)], 0, clampedTotal);
  const int end =
      (current + 1 < static_cast<int>(starts.size()))
          ? std::clamp(starts[static_cast<size_t>(current + 1)], start,
                       clampedTotal)
          : clampedTotal;
  return std::max(0, end - start);
}

}  // namespace CandidatePaging

}  // namespace zg
