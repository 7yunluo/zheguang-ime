// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "skin_tokens.h"

namespace {

int gChecks = 0;
int gFailures = 0;

void checkEq(const char* label, uint32_t expected, uint32_t actual) {
  ++gChecks;
  if (expected != actual) {
    ++gFailures;
    std::printf("FAIL %s: expected 0x%08X got 0x%08X\n", label, expected,
                actual);
  }
}

void checkNear(const char* label, float expected, float actual,
               float eps = 1e-4f) {
  ++gChecks;
  if (std::fabs(expected - actual) > eps) {
    ++gFailures;
    std::printf("FAIL %s: expected %.6f got %.6f\n", label, expected, actual);
  }
}

void checkBool(const char* label, bool ok) {
  ++gChecks;
  if (!ok) {
    ++gFailures;
    std::printf("FAIL %s\n", label);
  }
}

struct ExpectedTheme {
  uint32_t kb;
  uint32_t key;
  uint32_t pressed;
  uint32_t hint;
  uint32_t text;
  uint32_t candHi;
  uint32_t accentPressed;
  uint32_t split;
  uint32_t stroke;
  uint32_t tool;
};

void verifyTheme(const char* name, const zg::ThemeTokens& t,
                 const ExpectedTheme& e, uint32_t accentOverride = 0) {
  std::string prefix(name);
  checkEq((prefix + ".kb").c_str(), e.kb, t.keyboardBackground);
  checkEq((prefix + ".key").c_str(), e.key, t.keyBackground);
  checkEq((prefix + ".pressed").c_str(), e.pressed, t.keyPressed);
  checkEq((prefix + ".hint").c_str(), e.hint, t.keyHint);
  checkEq((prefix + ".text").c_str(), e.text, t.keyText);
  checkEq((prefix + ".candBarBg").c_str(), 0x00000000u,
          t.candidateBarBackground);
  checkEq((prefix + ".candText").c_str(), e.text, t.candidateText);
  checkEq((prefix + ".candHi").c_str(), e.candHi, t.candidateHighlight);
  checkEq((prefix + ".accent").c_str(),
          accentOverride != 0 ? accentOverride : e.candHi, t.accentKey);
  checkEq((prefix + ".accentPressed").c_str(), e.accentPressed,
          t.accentKeyPressed);
  checkEq((prefix + ".split").c_str(), e.split, t.splitLine);
  checkEq((prefix + ".stroke").c_str(), e.stroke, t.keyStroke);
  checkEq((prefix + ".tool").c_str(), e.tool, t.toolIcon);
}

void testStaticThemesExact() {
  const auto light = zg::ThemeTokens::light();
  checkEq("light.kb", 0xF2F2F3F5u, light.keyboardBackground);
  checkEq("light.key", 0xFFFFFFFFu, light.keyBackground);
  checkEq("light.pressed", 0xFFD8DBE1u, light.keyPressed);
  checkEq("light.hint", 0xFF7A7F87u, light.keyHint);
  checkEq("light.text", 0xFF1B1D21u, light.keyText);
  checkEq("light.candBg", 0x00000000u, light.candidateBarBackground);
  checkEq("light.candText", 0xFF1B1D21u, light.candidateText);
  checkEq("light.candHi", 0xFF1A73E8u, light.candidateHighlight);
  checkEq("light.split", 0x14000000u, light.splitLine);
  checkEq("light.accent", 0xFF3D7EFFu, light.accentKey);
  checkEq("light.accentPressed", 0xFF6B9BFFu, light.accentKeyPressed);
  checkEq("light.stroke", 0x14000000u, light.keyStroke);
  checkEq("light.tool", 0xDD1B1D21u, light.toolIcon);

  const auto dark = zg::ThemeTokens::dark();
  checkEq("dark.kb", 0xF21B1B1Du, dark.keyboardBackground);
  checkEq("dark.key", 0x2EFFFFFFu, dark.keyBackground);
  checkEq("dark.pressed", 0x5CFFFFFFu, dark.keyPressed);
  checkEq("dark.hint", 0x8AFFFFFFu, dark.keyHint);
  checkEq("dark.text", 0xFFFFFFFFu, dark.keyText);
  checkEq("dark.candBg", 0x00000000u, dark.candidateBarBackground);
  checkEq("dark.candText", 0xFFEDEDEDu, dark.candidateText);
  checkEq("dark.candHi", 0xFF8AB4F8u, dark.candidateHighlight);
  checkEq("dark.split", 0x1AFFFFFFu, dark.splitLine);
  checkEq("dark.accent", 0xFF3D7EFFu, dark.accentKey);
  checkEq("dark.accentPressed", 0xFF6B9BFFu, dark.accentKeyPressed);
  checkEq("dark.stroke", 0x1FFFFFFFu, dark.keyStroke);
  checkEq("dark.tool", 0xCCFFFFFFu, dark.toolIcon);
}

void testDefaultM3Scheme() {
  const auto light = zg::MaterialSchemes::tonalSpot(0xFF4285F4u, false);
  checkEq("m3.light.primary", 0xFF455D97u, light.primary);
  checkEq("m3.light.onPrimary", 0xFFFFFFFFu, light.onPrimary);
  checkEq("m3.light.primaryContainer", 0xFFDBE1FFu, light.primaryContainer);
  checkEq("m3.light.onPrimaryContainer", 0xFF001B3Fu, light.onPrimaryContainer);
  checkEq("m3.light.secondaryContainer", 0xFFDBE1FFu, light.secondaryContainer);
  checkEq("m3.light.onSecondaryContainer", 0xFF131B30u,
          light.onSecondaryContainer);
  checkEq("m3.light.surface", 0xFFFCFCFFu, light.surface);
  checkEq("m3.light.surfaceContainerLowest", 0xFFFFFFFFu,
          light.surfaceContainerLowest);
  checkEq("m3.light.surfaceContainerLow", 0xFFF1F3FFu,
          light.surfaceContainerLow);
  checkEq("m3.light.surfaceContainer", 0xFFEBEDF9u, light.surfaceContainer);
  checkEq("m3.light.surfaceContainerHigh", 0xFFE6E8F3u,
          light.surfaceContainerHigh);
  checkEq("m3.light.surfaceContainerHighest", 0xFFE0E2EDu,
          light.surfaceContainerHighest);
  checkEq("m3.light.onSurface", 0xFF191B23u, light.onSurface);
  checkEq("m3.light.surfaceVariant", 0xFFDFE2F1u, light.surfaceVariant);
  checkEq("m3.light.onSurfaceVariant", 0xFF444653u, light.onSurfaceVariant);
  checkEq("m3.light.outline", 0xFF747684u, light.outline);
  checkEq("m3.light.outlineVariant", 0xFFC3C6D5u, light.outlineVariant);
  checkEq("m3.light.inverseSurface", 0xFF2E3039u, light.inverseSurface);
  checkEq("m3.light.inverseOnSurface", 0xFFEEF0FCu, light.inverseOnSurface);

  const auto dark = zg::MaterialSchemes::tonalSpot(0xFF4285F4u, true);
  checkEq("m3.dark.primary", 0xFFB5C4FFu, dark.primary);
  checkEq("m3.dark.onPrimary", 0xFF042F64u, dark.onPrimary);
  checkEq("m3.dark.primaryContainer", 0xFF29457Du, dark.primaryContainer);
  checkEq("m3.dark.onPrimaryContainer", 0xFFDBE1FFu, dark.onPrimaryContainer);
  checkEq("m3.dark.secondaryContainer", 0xFF3F465Fu, dark.secondaryContainer);
  checkEq("m3.dark.onSecondaryContainer", 0xFFDBE1FFu,
          dark.onSecondaryContainer);
  checkEq("m3.dark.surface", 0xFF191B23u, dark.surface);
  checkEq("m3.dark.surfaceContainerLowest", 0xFF0C0E17u,
          dark.surfaceContainerLowest);
  checkEq("m3.dark.surfaceContainerLow", 0xFF191B23u,
          dark.surfaceContainerLow);
  checkEq("m3.dark.surfaceContainer", 0xFF1D1F27u, dark.surfaceContainer);
  checkEq("m3.dark.surfaceContainerHigh", 0xFF282A32u,
          dark.surfaceContainerHigh);
  checkEq("m3.dark.surfaceContainerHighest", 0xFF33343Du,
          dark.surfaceContainerHighest);
  checkEq("m3.dark.onSurface", 0xFFE0E2EDu, dark.onSurface);
  checkEq("m3.dark.surfaceVariant", 0xFF444653u, dark.surfaceVariant);
  checkEq("m3.dark.onSurfaceVariant", 0xFFC3C6D5u, dark.onSurfaceVariant);
  checkEq("m3.dark.outline", 0xFF8D909Eu, dark.outline);
  checkEq("m3.dark.outlineVariant", 0xFF444653u, dark.outlineVariant);
  checkEq("m3.dark.inverseSurface", 0xFFE0E2EDu, dark.inverseSurface);
  checkEq("m3.dark.inverseOnSurface", 0xFF2E3039u, dark.inverseOnSurface);

  const auto skinLight = zg::SkinTokens::fromSeed(0xFF4285F4u, false);
  checkEq("skinLight.kb", 0xD8EBEDF9u, skinLight.tokens.keyboardBackground);
  checkEq("skinLight.popupBg", 0xFFFFFFFFu, skinLight.popupBackground);
  checkEq("skinLight.popupText", 0xFF1B1D21u, skinLight.popupText);
  checkEq("skinLight.effectiveBackdrop", 0xFFEBEDF9u,
          skinLight.effectiveBackdrop);

  const auto skinDark = zg::SkinTokens::fromSeed(0xFF4285F4u, true);
  checkEq("skinDark.kb", 0xD8191B23u, skinDark.tokens.keyboardBackground);
  checkEq("skinDark.popupBg", 0xFF3A3D45u, skinDark.popupBackground);
  checkEq("skinDark.popupText", 0xFFFFFFFFu, skinDark.popupText);
  checkEq("skinDark.effectiveBackdrop", 0xFF191B23u,
          skinDark.effectiveBackdrop);
}

void testAllPaletteSeeds() {
  struct SeedCase {
    const char* name;
    uint32_t seed;
    bool dark;
    ExpectedTheme exp;
  };
  const SeedCase cases[] = {
      {"0xFF4285F4_L", 0xFF4285F4u, false,
       {0xFFEBEDF9u, 0xFFFFFFFFu, 0xFFD9DEEAu, 0xFF747684u, 0xFF191B23u,
        0xFF455D97u, 0xFF6A7DABu, 0x59C3C6D5u, 0x66C3C6D5u, 0xFF444653u}},
      {"0xFF4285F4_D", 0xFF4285F4u, true,
       {0xFF191B23u, 0xFF282A32u, 0xFF52586Fu, 0xFF8D909Eu, 0xFFE0E2EDu,
        0xFFB5C4FFu, 0xFF91A6E0u, 0x59444653u, 0x66444653u, 0xFFC3C6D5u}},
      {"0xFF26A69A_L", 0xFF26A69Au, false,
       {0xFFE1F1EFu, 0xFFFFFFFFu, 0xFFCCE1DFu, 0xFF677B78u, 0xFF111E1Cu,
        0xFF006A62u, 0xFF338781u, 0x59B5CBC7u, 0x66B5CBC7u, 0xFF384A48u}},
      {"0xFF26A69A_D", 0xFF26A69Au, true,
       {0xFF111E1Cu, 0xFF202C2Bu, 0xFF355F5Bu, 0xFF809592u, 0xFFD5E6E3u,
        0xFF66D9CCu, 0xFF51B8ADu, 0x59384A48u, 0x66384A48u, 0xFFB5CBC7u}},
      {"0xFF66BB6A_L", 0xFF66BB6Au, false,
       {0xFFE7F0E7u, 0xFFFFFFFFu, 0xFFD6E1D7u, 0xFF6F7A6Eu, 0xFF171D16u,
        0xFF366939u, 0xFF5E8760u, 0x59BECABDu, 0x66BECABDu, 0xFF40493Fu}},
      {"0xFF66BB6A_D", 0xFF66BB6Au, true,
       {0xFF171D16u, 0xFF252C25u, 0xFF495E48u, 0xFF899488u, 0xFFDCE5DBu,
        0xFF9DD49Cu, 0xFF7DB57Fu, 0x5940493Fu, 0x6640493Fu, 0xFFBECABDu}},
      {"0xFFC0CA33_L", 0xFFC0CA33u, false,
       {0xFFEFEEE3u, 0xFFFFFFFFu, 0xFFDFDFD3u, 0xFF78786Au, 0xFF1C1C14u,
        0xFF5F6223u, 0xFF7F814Fu, 0x59C8C7B8u, 0x66C8C7B8u, 0xFF48473Bu}},
      {"0xFFC0CA33_D", 0xFFC0CA33u, true,
       {0xFF1C1C14u, 0xFF2B2A22u, 0xFF5A5A3Fu, 0xFF929183u, 0xFFE4E3D7u,
        0xFFCACA85u, 0xFFABAB6Au, 0x5948473Bu, 0x6648473Bu, 0xFFC8C7B8u}},
      {"0xFFF9AB00_L", 0xFFF9AB00u, false,
       {0xFFF5ECE3u, 0xFFFFFFFFu, 0xFFE4DDD3u, 0xFF80756Au, 0xFF201B13u,
        0xFF7A5823u, 0xFF94794Fu, 0x59D0C5B8u, 0x66D0C5B8u, 0xFF4E453Bu}},
      {"0xFFF9AB00_D", 0xFFF9AB00u, true,
       {0xFF201B13u, 0xFF2F2922u, 0xFF67563Fu, 0xFF9A8F83u, 0xFFEAE1D7u,
        0xFFEBBF85u, 0xFFC9A16Au, 0x594E453Bu, 0x664E453Bu, 0xFFD0C5B8u}},
      {"0xFFEF6C00_L", 0xFFEF6C00u, false,
       {0xFFF9EBE4u, 0xFFFFFFFFu, 0xFFE7DCD5u, 0xFF83746Cu, 0xFF221A15u,
        0xFF88502Eu, 0xFF9F7357u, 0x59D4C3BAu, 0x66D4C3BAu, 0xFF52443Du}},
      {"0xFFEF6C00_D", 0xFFEF6C00u, true,
       {0xFF221A15u, 0xFF312823u, 0xFF6D5243u, 0xFF9D8E85u, 0xFFEDE0D9u,
        0xFFFCB790u, 0xFFDA9973u, 0x5952443Du, 0x6652443Du, 0xFFD4C3BAu}},
      {"0xFFE53935_L", 0xFFE53935u, false,
       {0xFFFBEAE8u, 0xFFFFFFFFu, 0xFFE9DAD8u, 0xFF857370u, 0xFF241917u,
        0xFF92493Fu, 0xFFA76D65u, 0x59D7C2BEu, 0x66D7C2BEu, 0xFF544340u}},
      {"0xFFE53935_D", 0xFFE53935u, true,
       {0xFF241917u, 0xFF332725u, 0xFF70514Cu, 0xFFA08C89u, 0xFFEFDFDCu,
        0xFFFFB4A8u, 0xFFDE958Au, 0x59544340u, 0x66544340u, 0xFFD7C2BEu}},
      {"0xFFEC407A_L", 0xFFEC407Au, false,
       {0xFFFAEAEDu, 0xFFFFFFFFu, 0xFFE9D9DDu, 0xFF857276u, 0xFF24191Bu,
        0xFF944459u, 0xFFA9697Au, 0x59D6C1C5u, 0x66D6C1C5u, 0xFF534246u}},
      {"0xFFEC407A_D", 0xFFEC407Au, true,
       {0xFF24191Bu, 0xFF332729u, 0xFF705056u, 0xFF9F8C8Fu, 0xFFEFDFE1u,
        0xFFFFB1C1u, 0xFFDE91A3u, 0x59534246u, 0x66534246u, 0xFFD6C1C5u}},
      {"0xFFAB47BC_L", 0xFFAB47BCu, false,
       {0xFFF4EBF5u, 0xFFFFFFFFu, 0xFFE4DBE6u, 0xFF7E747Fu, 0xFF201920u,
        0xFF7C4D82u, 0xFF96709Bu, 0x59CFC3CFu, 0x66CFC3CFu, 0xFF4D444Eu}},
      {"0xFFAB47BC_D", 0xFFAB47BCu, true,
       {0xFF201920u, 0xFF2F282Fu, 0xFF675268u, 0xFF988D99u, 0xFFE9E0E9u,
        0xFFEAB5EFu, 0xFFC997CFu, 0x594D444Eu, 0x664D444Eu, 0xFFCFC3CFu}},
      {"0xFF7E57C2_L", 0xFF7E57C2u, false,
       {0xFFF1ECF7u, 0xFFFFFFFFu, 0xFFE1DCE8u, 0xFF7B7582u, 0xFF1E1A22u,
        0xFF6A538Du, 0xFF8775A3u, 0x59CAC4D2u, 0x66CAC4D2u, 0xFF4A4550u}},
      {"0xFF7E57C2_D", 0xFF7E57C2u, true,
       {0xFF1E1A22u, 0xFF2C2831u, 0xFF5F546Du, 0xFF948E9Cu, 0xFFE5E0EBu,
        0xFFD6BBFBu, 0xFFB69DDAu, 0x594A4550u, 0x664A4550u, 0xFFCAC4D2u}},
      {"0xFF8D6E63_L", 0xFF8D6E63u, false,
       {0xFFFAEBE6u, 0xFFFFFFFFu, 0xFFE8DBD6u, 0xFF84736Du, 0xFF231916u,
        0xFF8E4D35u, 0xFFA4705Du, 0x59D6C3BCu, 0x66D6C3BCu, 0xFF53433Eu}},
      {"0xFF8D6E63_D", 0xFF8D6E63u, true,
       {0xFF231916u, 0xFF322824u, 0xFF6F5247u, 0xFF9F8D87u, 0xFFEEDFDAu,
        0xFFFFB59Au, 0xFFDD967Du, 0x5953433Eu, 0x6653433Eu, 0xFFD6C3BCu}},
      {"0xFF546E7A_L", 0xFF546E7Au, false,
       {0xFFE2F0F7u, 0xFFFFFFFFu, 0xFFCCE0E6u, 0xFF687A82u, 0xFF121D22u,
        0xFF006782u, 0xFF33859Bu, 0x59B7C9D3u, 0x66B7C9D3u, 0xFF394951u}},
      {"0xFF546E7A_D", 0xFF546E7Au, true,
       {0xFF121D22u, 0xFF202C31u, 0xFF345E6Eu, 0xFF82939Cu, 0xFFD7E5ECu,
        0xFF64D3FEu, 0xFF50B3D9u, 0x59394951u, 0x66394951u, 0xFFB7C9D3u}},
      {"0xFF9E9E9E_L", 0xFF9E9E9Eu, false,
       {0xFFFAEAEEu, 0xFFFFFFFFu, 0xFFDEDEDEu, 0xFF857277u, 0xFF23191Cu,
        0xFF5E5E5Eu, 0xFF7E7E7Eu, 0x59D6C1C7u, 0x66D6C1C7u, 0xFF534247u}},
      {"0xFF9E9E9E_D", 0xFF9E9E9Eu, true,
       {0xFF23191Cu, 0xFF32272Au, 0xFF5E5658u, 0xFF9F8C91u, 0xFFEEDFE3u,
        0xFFC6C6C6u, 0xFFA8A8A8u, 0x59534247u, 0x66534247u, 0xFFD6C1C7u}},
  };
  checkBool("PaletteSeeds::presets().size() == 12",
            zg::PaletteSeeds::presets().size() == 12);
  for (const auto& c : cases) {
    const auto tokens = zg::MaterialSchemes::tonalSpot(c.seed, c.dark).toThemeTokens();
    verifyTheme(c.name, tokens, c.exp);
  }
  checkEq("seedOf_empty", 0xFF4285F4u, zg::MaterialSchemes::seedOf({}));
  checkEq("seedOf_picks_most_chromatic", 0xFF4285F4u,
          zg::MaterialSchemes::seedOf({0xFF9E9E9Eu, 0xFF4285F4u, 0xFFBDBDBDu}));
}

void testAllBuiltinPresets() {
  checkBool("BuiltinPresets::all().size() == 8",
            zg::BuiltinPresets::all().size() == 8);
  struct PresetCase {
    const char* id;
    bool dark;
    uint32_t kbWithAlpha;
    uint32_t effectiveBackdrop;
    uint32_t key;
    uint32_t pressed;
    uint32_t hint;
    uint32_t text;
    uint32_t candHi;
    uint32_t accentPressed;
    uint32_t split;
    uint32_t stroke;
    uint32_t tool;
  };
  const PresetCase cases[] = {
      {"qingci", false, 0xE5E1F1EFu, 0xFFE1F1EFu, 0xFFFFFFFFu, 0xFFCCE1DFu,
       0xFF677B78u, 0xFF111E1Cu, 0xFF006A62u, 0xFF338781u, 0x59B5CBC7u,
       0x66B5CBC7u, 0xFF384A48u},
      {"qingci", true, 0xE5111E1Cu, 0xFF111E1Cu, 0xFF202C2Bu, 0xFF355F5Bu,
       0xFF809592u, 0xFFD5E6E3u, 0xFF66D9CCu, 0xFF51B8ADu, 0x59384A48u,
       0x66384A48u, 0xFFB5CBC7u},
      {"moye", false, 0xE0F3EDE2u, 0xFFF3EDE2u, 0xFFFFFFFFu, 0xFFE2DED2u,
       0xFF7D7669u, 0xFF1F1B13u, 0xFF705C21u, 0xFF8C7C4Du, 0x59CDC6B8u,
       0x66CDC6B8u, 0xFF4C463Au},
      {"moye", true, 0xE01F1B13u, 0xFF1F1B13u, 0xFF2D2A21u, 0xFF62583Eu,
       0xFF979083u, 0xFFE8E2D7u, 0xFFDFC483u, 0xFFBEA668u, 0x594C463Au,
       0x664C463Au, 0xFFCDC6B8u},
      {"sakura", false, 0xC6FAEAEDu, 0xFFFAEAEDu, 0xFFFFFFFFu, 0xFFE9D9DDu,
       0xFF857276u, 0xFF24191Bu, 0xFF944459u, 0xFFA9697Au, 0x59D6C1C5u,
       0x66D6C1C5u, 0xFF534246u},
      {"sakura", true, 0xC624191Bu, 0xFF24191Bu, 0xFF332729u, 0xFF705056u,
       0xFF9F8C8Fu, 0xFFEFDFE1u, 0xFFFFB1C1u, 0xFFDE91A3u, 0x59534246u,
       0x66534246u, 0xFFD6C1C5u},
      {"aurora", false, 0xB7EFECF8u, 0xFFEFECF8u, 0xFFFFFFFFu, 0xFFDFDDE9u,
       0xFF797583u, 0xFF1C1A22u, 0xFF605691u, 0xFF7F77A7u, 0x59C8C4D3u,
       0x66C8C4D3u, 0xFF484551u},
      {"aurora", true, 0xB71C1A22u, 0xFF1C1A22u, 0xFF2B2931u, 0xFF5B556Eu,
       0xFF928F9Du, 0xFFE4E1ECu, 0xFFCCBEFFu, 0xFFACA0DEu, 0x59484551u,
       0x66484551u, 0xFFC8C4D3u},
      {"latte", false, 0xDBFAEBE6u, 0xFFFAEBE6u, 0xFFFFFFFFu, 0xFFE8DBD6u,
       0xFF4E342Eu, 0xFF4E342Eu, 0xFF8E4D35u, 0xFFA4705Du, 0x59D6C3BCu,
       0x66D6C3BCu, 0xFF53433Eu},
      {"latte", true, 0xDB231916u, 0xFF231916u, 0xFF322824u, 0xFF6F5247u,
       0xFF4E342Eu, 0xFF4E342Eu, 0xFFFFB59Au, 0xFFDD967Du, 0x5953433Eu,
       0x6653433Eu, 0xFFD6C3BCu},
      {"neon", false, 0xC1F2ECF7u, 0xFFF2ECF7u, 0xFFFFFFFFu, 0xFFE2DCE7u,
       0xFFF3E8FFu, 0xFFF3E8FFu, 0xFF6E528Bu, 0xFF8B74A2u, 0x59CBC4D2u,
       0x66CBC4D2u, 0xFF4B4450u},
      {"neon", true, 0xC11E1A22u, 0xFF1E1A22u, 0xFF2D2830u, 0xFF60536Cu,
       0xFFF3E8FFu, 0xFFF3E8FFu, 0xFFDAB9F9u, 0xFFBA9BD9u, 0x594B4450u,
       0x664B4450u, 0xFFCBC4D2u},
      {"mint", false, 0xCCE0F1F4u, 0xFFE0F1F4u, 0xFFFFFFFFu, 0xFFCCE0E3u,
       0xFF667B7Fu, 0xFF111E20u, 0xFF006876u, 0xFF338691u, 0x59B5CACFu,
       0x66B5CACFu, 0xFF374A4Eu},
      {"mint", true, 0xCC111E20u, 0xFF111E20u, 0xFF1F2C2Fu, 0xFF2F5F68u,
       0xFF809499u, 0xFFD5E5E9u, 0xFF55D7EEu, 0xFF44B6CAu, 0x59374A4Eu,
       0x66374A4Eu, 0xFFB5CACFu},
      {"peach", false, 0xD1FAEBE6u, 0xFFFAEBE6u, 0xFFFFFFFFu, 0xFFE8DBD6u,
       0xFF85736Eu, 0xFF231916u, 0xFF8E4C36u, 0xFFA46F5Eu, 0x59D6C2BCu,
       0x66D6C2BCu, 0xFF53433Eu},
      {"peach", true, 0xD1231916u, 0xFF231916u, 0xFF322824u, 0xFF6F5248u,
       0xFF9F8D87u, 0xFFEEDFDBu, 0xFFFFB59Cu, 0xFFDD967Fu, 0x5953433Eu,
       0x6653433Eu, 0xFFD6C2BCu},
  };
  for (const auto& c : cases) {
    const auto skin = zg::SkinTokens::fromPreset(c.id, c.dark);
    std::string p = std::string(c.id) + (c.dark ? "_D" : "_L");
    checkEq((p + ".kbAlpha").c_str(), c.kbWithAlpha,
            skin.tokens.keyboardBackground);
    checkEq((p + ".backdrop").c_str(), c.effectiveBackdrop,
            skin.effectiveBackdrop);
    checkEq((p + ".key").c_str(), c.key, skin.tokens.keyBackground);
    checkEq((p + ".pressed").c_str(), c.pressed, skin.tokens.keyPressed);
    checkEq((p + ".hint").c_str(), c.hint, skin.tokens.keyHint);
    checkEq((p + ".text").c_str(), c.text, skin.tokens.keyText);
    checkEq((p + ".candText").c_str(), c.text, skin.tokens.candidateText);
    checkEq((p + ".candHi").c_str(), c.candHi, skin.tokens.candidateHighlight);
    checkEq((p + ".accentPressed").c_str(), c.accentPressed,
            skin.tokens.accentKeyPressed);
    checkEq((p + ".split").c_str(), c.split, skin.tokens.splitLine);
    checkEq((p + ".stroke").c_str(), c.stroke, skin.tokens.keyStroke);
    checkEq((p + ".tool").c_str(), c.tool, skin.tokens.toolIcon);
  }
  const auto def = zg::SkinTokens::fromPreset("unknown_id", false);
  checkEq("fallback_default_seed", 0xD8EBEDF9u, def.tokens.keyboardBackground);
}

void testColorContrastAndCandidatePill() {
  using namespace zg::ColorContrast;
  checkNear("lum_black", 0.0f, relativeLuminance(0xFF000000u));
  checkNear("lum_white", 1.0f, relativeLuminance(0xFFFFFFFFu));
  checkNear("lum_gray", 0.215861f, relativeLuminance(0xFF808080u));
  checkNear("lum_seed", 0.244650f, relativeLuminance(0xFF4285F4u));
  checkNear("contrast_max", 21.0f, contrastRatio(0xFFFFFFFFu, 0xFF000000u));
  checkEq("composite_half_white", 0xFF808080u,
          composite(0x80FFFFFFu, 0xFF000000u));
  checkEq("readableOn_light_flip", 0xFF1B1D21u,
          readableOn(0xFFFFFFFFu, 0xFFEDEDEDu));
  checkEq("readableOn_dark_flip", 0xFFEDEDEDu,
          readableOn(0xFF101010u, 0xFF1B1D21u));
  checkEq("readableOn_just_below_3", 0xFFEDEDEDu,
          readableOn(0xFF101010u, 0xFF455D97u));
  checkEq("readableOn_above_3_keep", 0xFF455D97u,
          readableOn(0xFF000000u, 0xFF455D97u));
  checkEq("readableOn_keep_light", 0xFFEDEDEDu,
          readableOn(0xFF888888u, 0xFFEDEDEDu));
  checkEq("readableOn_flip_dark", 0xFF1B1D21u,
          readableOn(0xFF8E8E8Eu, 0xFFEDEDEDu));
  checkEq("readableOn_both_fail_pick_light", 0xFFEDEDEDu,
          readableOn(0xFF767676u, 0xFF455D97u));
  checkEq("readableOn_prefer_fails_pick_dark", 0xFF1B1D21u,
          readableOn(0xFF888888u, 0xFF455D97u));
  checkEq("readableOn_949494_white_keep", 0xFF949494u,
          readableOn(0xFFFFFFFFu, 0xFF949494u));
  checkEq("readableOn_949494_ebedf9_flip", 0xFF1B1D21u,
          readableOn(0xFFEBEDF9u, 0xFF949494u));
  checkEq("accentOn_f5f5f5", 0xFF6886B7u,
          accentOn(0xFFF5F5F5u, 0xFF8AB4F8u));
  checkEq("accentOn_b0b0b0", 0xFF475977u,
          accentOn(0xFFB0B0B0u, 0xFF8AB4F8u));
  checkEq("accentOn_191b23", 0xFF556B9Fu,
          accentOn(0xFF191B23u, 0xFF455D97u));

  struct PillCase {
    const char* name;
    zg::SkinTokens skin;
    float alphaOverride;
    uint32_t strongFill;
    uint32_t strongComp;
    uint32_t strongInk;
    uint32_t normalFill;
    uint32_t normalComp;
    uint32_t normalInk;
    uint32_t normalIndex;
  };
  auto makeSkin = [](const char* id, bool dark, float alpha = -1.0f) {
    auto s = zg::SkinTokens::fromPreset(id, dark);
    if (alpha >= 0.0f) {
      s.metrics.candidatePillAlpha = alpha;
    }
    return s;
  };
  const PillCase pillCases[] = {
      {"def_L_008", makeSkin("default", false, 0.08f), -1.0f, 0x28455D97u,
       0xFFD0D6E9u, 0xFF455D97u, 0x14191B23u, 0xFFDADCE8u, 0xFF191B23u,
       0x99191B23u},
      {"def_D_008", makeSkin("default", true, 0.08f), -1.0f, 0x28B5C4FFu,
       0xFF313545u, 0xFFB5C4FFu, 0x14E0E2EDu, 0xFF282A32u, 0xFFE0E2EDu,
       0x99E0E2EDu},
      {"def_L_050", makeSkin("default", false, 0.50f), -1.0f, 0xFF455D97u,
       0xFF455D97u, 0xFFEDEDEDu, 0x7F191B23u, 0xFF82848Eu, 0xFF191B23u,
       0x99191B23u},
      {"def_D_050", makeSkin("default", true, 0.50f), -1.0f, 0xFFB5C4FFu,
       0xFFB5C4FFu, 0xFF1B1D21u, 0x7FE0E2EDu, 0xFF7C7E87u, 0xFFE0E2EDu,
       0x99E0E2EDu},
      {"def_L_100", makeSkin("default", false, 1.00f), -1.0f, 0xFF455D97u,
       0xFF455D97u, 0xFFEDEDEDu, 0xFF191B23u, 0xFF191B23u, 0xFFEDEDEDu,
       0x99EDEDEDu},
      {"def_D_100", makeSkin("default", true, 1.00f), -1.0f, 0xFFB5C4FFu,
       0xFFB5C4FFu, 0xFF1B1D21u, 0xFFE0E2EDu, 0xFFE0E2EDu, 0xFF1B1D21u,
       0x991B1D21u},
      {"qingci_L", makeSkin("qingci", false), -1.0f, 0x33006A62u, 0xFFB4D6D2u,
       0xFF006A62u, 0x19111E1Cu, 0xFFCCDCDAu, 0xFF111E1Cu, 0x99111E1Cu},
      {"qingci_D", makeSkin("qingci", true), -1.0f, 0x3366D9CCu, 0xFF22433Fu,
       0xFF66D9CCu, 0x19D5E6E3u, 0xFF24312Fu, 0xFFD5E6E3u, 0x99D5E6E3u},
      {"moye_L", makeSkin("moye", false), -1.0f, 0x3DD4AF37u, 0xFFEBDEB9u,
       0xFF705C21u, 0x1ED4AF37u, 0xFFEFE5CDu, 0xFF1F1B13u, 0x991F1B13u},
      {"moye_D", makeSkin("moye", true), -1.0f, 0x3DD4AF37u, 0xFF4A3E1Bu,
       0xFFDFC483u, 0x1ED4AF37u, 0xFF342C17u, 0xFFE8E2D7u, 0x99E8E2D7u},
      {"sakura_L", makeSkin("sakura", false), -1.0f, 0x51944459u, 0xFFD9B5BDu,
       0xFF944459u, 0x2824191Bu, 0xFFD8C9CCu, 0xFF24191Bu, 0x9924191Bu},
      {"sakura_D", makeSkin("sakura", true), -1.0f, 0x51FFB1C1u, 0xFF69494Fu,
       0xFFFFB1C1u, 0x28EFDFE1u, 0xFF43383Au, 0xFFEFDFE1u, 0x99EFDFE1u},
      {"aurora_L", makeSkin("aurora", false), -1.0f, 0x5BA5B4FCu, 0xFFD4D8F9u,
       0xFF605691u, 0x2DA5B4FCu, 0xFFE1E2F8u, 0xFF1C1A22u, 0x991C1A22u},
      {"aurora_D", makeSkin("aurora", true), -1.0f, 0x5BA5B4FCu, 0xFF4C506Fu,
       0xFFCCBEFFu, 0x2DA5B4FCu, 0xFF343548u, 0xFFE4E1ECu, 0x99E4E1ECu},
      {"latte_L", makeSkin("latte", false), -1.0f, 0x3DD7B899u, 0xFFF1DED3u,
       0xFF8E4D35u, 0x1ED7B899u, 0xFFF5E5DCu, 0xFF4E342Eu, 0x994E342Eu},
      {"latte_D", makeSkin("latte", true), -1.0f, 0x3DD7B899u, 0xFF4E3F35u,
       0xFFFFB59Au, 0x1ED7B899u, 0xFF382B25u, 0xFFEDEDEDu, 0x99EDEDEDu},
      {"neon_L", makeSkin("neon", false), -1.0f, 0x70AA4FF6u, 0xFFD2A7F6u,
       0xFF6E528Bu, 0x38AA4FF6u, 0xFFE2C9F6u, 0xFF1B1D21u, 0x991B1D21u},
      {"neon_D", makeSkin("neon", true), -1.0f, 0x70AA4FF6u, 0xFF5B317Fu,
       0xFFDAB9F9u, 0x38AA4FF6u, 0xFF3C2550u, 0xFFF3E8FFu, 0x99F3E8FFu},
      {"mint_L", makeSkin("mint", false), -1.0f, 0x474DD0E1u, 0xFFB7E7EEu,
       0xFF006876u, 0x234DD0E1u, 0xFFCBECF1u, 0xFF111E20u, 0x99111E20u},
      {"mint_D", makeSkin("mint", true), -1.0f, 0x474DD0E1u, 0xFF214F55u,
       0xFF55D7EEu, 0x234DD0E1u, 0xFF19363Au, 0xFFD5E5E9u, 0x99D5E5E9u},
      {"peach_L", makeSkin("peach", false), -1.0f, 0x51FFAB91u, 0xFFFBD6CBu,
       0xFF8E4C36u, 0x28FFAB91u, 0xFFFAE0D8u, 0xFF231916u, 0x99231916u},
      {"peach_D", makeSkin("peach", true), -1.0f, 0x51FFAB91u, 0xFF68473Du,
       0xFFFFB59Cu, 0x28FFAB91u, 0xFF452F29u, 0xFFEEDFDBu, 0x99EEDFDBu},
  };
  for (const auto& c : pillCases) {
    const uint32_t sBase = zg::CandidatePill::base(
        c.skin.metrics.candidatePillColor, true,
        c.skin.tokens.candidateHighlight, c.skin.tokens.candidateText);
    const uint32_t sFill = zg::CandidatePill::color(
        sBase, c.skin.metrics.candidatePillAlpha, true);
    const uint32_t sComp = composite(sFill, c.skin.effectiveBackdrop);
    const uint32_t sInk = zg::CandidatePill::ink(
        sFill, c.skin.effectiveBackdrop, c.skin.tokens.candidateHighlight);

    const uint32_t nBase = zg::CandidatePill::base(
        c.skin.metrics.candidatePillColor, false,
        c.skin.tokens.candidateHighlight, c.skin.tokens.candidateText);
    const uint32_t nFill = zg::CandidatePill::color(
        nBase, c.skin.metrics.candidatePillAlpha, false);
    const uint32_t nComp = composite(nFill, c.skin.effectiveBackdrop);
    const uint32_t nInk = zg::CandidatePill::ink(
        nFill, c.skin.effectiveBackdrop, c.skin.tokens.candidateText);
    const uint32_t nIdx = zg::CandidatePill::ink(
        nFill, c.skin.effectiveBackdrop,
        zg::ColorMath::withAlpha(c.skin.tokens.candidateText, 0x99));

    std::string p(c.name);
    checkEq((p + ".strongFill").c_str(), c.strongFill, sFill);
    checkEq((p + ".strongComp").c_str(), c.strongComp, sComp);
    checkEq((p + ".strongInk").c_str(), c.strongInk, sInk);
    checkEq((p + ".normalFill").c_str(), c.normalFill, nFill);
    checkEq((p + ".normalComp").c_str(), c.normalComp, nComp);
    checkEq((p + ".normalInk").c_str(), c.normalInk, nInk);
    checkEq((p + ".normalIdx").c_str(), c.normalIndex, nIdx);
  }
}

void testCandidatePagingAndMetrics() {
  checkBool("paginate_empty",
            zg::CandidatePaging::paginate({}, 100.0f, 9).empty());
  checkBool("paginate_zero_available",
            zg::CandidatePaging::paginate({30.0f, 40.0f}, 0.0f, 9) ==
                (std::vector<int>{0, 1}));
  const auto pages = zg::CandidatePaging::paginate(
      {50.0f, 40.0f, 60.0f, 30.0f, 30.0f}, 100.0f, 9, 4.0f);
  // Page 0: 50 + 40 + 4 = 94 <= 100 (+60+4=158 > 100) -> [0..1]
  // Page 1: 60 + 30 + 4 = 94 <= 100 (+30+4=128 > 100) -> [2..3]
  // Page 2: 30 -> [4]
  checkBool("paginate_with_gap", pages == (std::vector<int>{0, 2, 4}));
  checkBool("pageOf_0", zg::CandidatePaging::pageOf(pages, 0) == 0);
  checkBool("pageOf_1", zg::CandidatePaging::pageOf(pages, 1) == 0);
  checkBool("pageOf_2", zg::CandidatePaging::pageOf(pages, 2) == 1);
  checkBool("pageOf_4", zg::CandidatePaging::pageOf(pages, 4) == 2);
  checkBool("pageSize_empty", zg::CandidatePaging::pageSize({}, 0, 5) == 0);
  checkBool("pageSize_0", zg::CandidatePaging::pageSize(pages, 0, 5) == 2);
  checkBool("pageSize_2", zg::CandidatePaging::pageSize(pages, 2, 5) == 1);
  checkBool("pageSize_neg_clamped",
            zg::CandidatePaging::pageSize(pages, -2, 5) == 2);
  checkBool("pageSize_oob_clamped",
            zg::CandidatePaging::pageSize(pages, 3, 5) == 1);
  checkBool("pageSize_high_clamped",
            zg::CandidatePaging::pageSize(pages, 9, 5) == 1);
  checkBool("pageSize_zero_total",
            zg::CandidatePaging::pageSize(pages, 0, 0) == 0);
  checkBool("pageSize_neg_total",
            zg::CandidatePaging::pageSize(pages, 2, -1) == 0);
  checkBool("pageSize_start_after_total",
            zg::CandidatePaging::pageSize(pages, 2, 3) == 0);
  checkBool("pageSize_unsorted_starts",
            zg::CandidatePaging::pageSize({5, 2}, 0, 3) == 0);

  zg::CandidateLookMetrics metrics;
  checkNear("effectiveCandidateSp_default", 17.0f,
            metrics.effectiveCandidateSp());
  metrics.fontScale = 2.0f;
  metrics.candidateTextScale = 2.0f;
  checkNear("effectiveCandidateSp_capped", 26.0f,
            metrics.effectiveCandidateSp());
  metrics.fontScale = 0.5f;  // clamped to 0.7f
  metrics.candidateTextScale = 0.5f;  // clamped to 0.6f
  checkNear("effectiveCandidateSp_floor", 17.0f * 0.7f * 0.6f,
            metrics.effectiveCandidateSp());
}

}  // namespace

int main() {
  testStaticThemesExact();
  testDefaultM3Scheme();
  testAllPaletteSeeds();
  testAllBuiltinPresets();
  testColorContrastAndCandidatePill();
  testCandidatePagingAndMetrics();
  if (gFailures == 0) {
    std::printf("OK: %d skin_tokens checks passed\n", gChecks);
    return 0;
  }
  std::printf("FAILED: %d of %d skin_tokens checks\n", gFailures, gChecks);
  return 1;
}
