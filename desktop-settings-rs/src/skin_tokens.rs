// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// 1:1 Rust port of windows/common/skin_tokens.{h,cpp} (Material 3 tonalSpot,
// ColorMath, ColorContrast, BuiltinPresets, PaletteSeeds, CandidatePill, SkinTokens).

use slint::Color;

const XN: f64 = 0.95047;
const YN: f64 = 1.0;
const ZN: f64 = 1.08883;
const EPSILON: f64 = 216.0 / 24389.0;
const KAPPA: f64 = 24389.0 / 27.0;
const MAX_CHROMA: f64 = 150.0;
const GAMUT_STEPS: usize = 20;

const PRIMARY_CHROMA: f32 = 36.0;
const SECONDARY_CHROMA: f32 = 16.0;
const NEUTRAL_CHROMA: f32 = 6.0;
const NEUTRAL_VARIANT_CHROMA: f32 = 8.0;
const NEUTRAL_SEED_CHROMA: f32 = 8.0;

const PRESS_TINT_LIGHT: f32 = 0.20;
const PRESS_TINT_DARK: f32 = 0.30;
const ACCENT_PRESS_TINT: f32 = 0.20;
const SPLIT_ALPHA: i32 = 0x59;
const STROKE_ALPHA: i32 = 0x66;
const BLEND_STEPS: usize = 10;

pub const DEFAULT_SEED: u32 = 0xFF42_85F4;
pub const LIGHT_FOREGROUND: u32 = 0xFFED_EDED;
pub const DARK_FOREGROUND: u32 = 0xFF1B_1D21;
pub const MIN_CONTRAST: f32 = 3.0;
pub const STRONG_FACTOR: f32 = 2.0;

pub const PALETTE_SEED_PRESETS: [u32; 12] = [
    0xFF42_85F4,
    0xFF26_A69A,
    0xFF66_BB6A,
    0xFFC0_CA33,
    0xFFF9_AB00,
    0xFFEF_6C00,
    0xFFE5_3935,
    0xFFEC_407A,
    0xFFAB_47BC,
    0xFF7E_57C2,
    0xFF8D_6E63,
    0xFF54_6E7A,
];

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ThemeTokens {
    pub keyboard_background: u32,
    pub key_background: u32,
    pub key_pressed: u32,
    pub key_hint: u32,
    pub key_text: u32,
    pub candidate_bar_background: u32,
    pub candidate_text: u32,
    pub candidate_highlight: u32,
    pub split_line: u32,
    pub accent_key: u32,
    pub accent_key_pressed: u32,
    pub key_stroke: u32,
    pub tool_icon: u32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct MaterialScheme {
    pub primary: u32,
    pub on_primary: u32,
    pub primary_container: u32,
    pub on_primary_container: u32,
    pub secondary_container: u32,
    pub on_secondary_container: u32,
    pub surface: u32,
    pub surface_container_lowest: u32,
    pub surface_container_low: u32,
    pub surface_container: u32,
    pub surface_container_high: u32,
    pub surface_container_highest: u32,
    pub on_surface: u32,
    pub surface_variant: u32,
    pub on_surface_variant: u32,
    pub outline: u32,
    pub outline_variant: u32,
    pub inverse_surface: u32,
    pub inverse_on_surface: u32,
    pub dark: bool,
}

impl MaterialScheme {
    pub fn to_theme_tokens(self) -> ThemeTokens {
        let keyboard_background = if self.dark {
            self.surface
        } else {
            self.surface_container
        };
        let key_background = if self.dark {
            self.surface_container_high
        } else {
            self.surface_container_lowest
        };
        ThemeTokens {
            keyboard_background,
            key_background,
            key_pressed: color_mix(
                key_background,
                self.primary,
                if self.dark {
                    PRESS_TINT_DARK
                } else {
                    PRESS_TINT_LIGHT
                },
            ),
            key_hint: self.outline,
            key_text: self.on_surface,
            candidate_bar_background: 0x0000_0000,
            candidate_text: self.on_surface,
            candidate_highlight: self.primary,
            split_line: with_alpha(self.outline_variant, SPLIT_ALPHA),
            accent_key: self.primary,
            accent_key_pressed: color_mix(self.primary, self.on_primary, ACCENT_PRESS_TINT),
            key_stroke: with_alpha(self.outline_variant, STROKE_ALPHA),
            tool_icon: self.on_surface_variant,
        }
    }

    pub fn card_bg(self) -> u32 {
        if self.dark {
            self.surface_container
        } else {
            self.surface_container_low
        }
    }

    pub fn rail_bg(self) -> u32 {
        if self.dark {
            self.surface
        } else {
            self.surface_container_lowest
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CandidateLookMetrics {
    pub height_dp: f32,
    pub preedit_row_dp: f32,
    pub candidate_row_dp: f32,
    pub padding_horizontal_dp: f32,
    pub padding_vertical_dp: f32,
    pub float_elevation_dp: f32,
    pub board_corner_radius_dp: f32,
    pub pill_corner_radius_dp: f32,
    pub border_width_dp: f32,

    pub float_margin_dp: f32,
    pub float_gap_dp: f32,
    pub max_float_width_dp: f32,

    pub max_per_page: i32,
    pub item_padding_dp: f32,
    pub item_gap_dp: f32,
    pub number_gap_dp: f32,
    pub pill_vertical_inset_dp: f32,

    pub control_gap_dp: f32,
    pub control_height_dp: f32,
    pub arrow_width_dp: f32,
    pub language_width_dp: f32,
    pub language_extra_pad_dp: f32,
    pub keyboard_width_dp: f32,

    pub preedit_text_sp: f32,
    pub candidate_text_sp: f32,
    pub number_text_sp: f32,
    pub control_text_sp: f32,
    pub comment_scale: f32,
    pub comment_alpha: f32,
    pub font_scale: f32,
    pub candidate_text_scale: f32,

    pub candidate_pill_alpha: f32,
    pub candidate_pill_color: u32,
    pub candidate_first_pill_only: bool,
}

impl Default for CandidateLookMetrics {
    fn default() -> Self {
        Self {
            height_dp: 56.0,
            preedit_row_dp: 22.0,
            candidate_row_dp: 34.0,
            padding_horizontal_dp: 10.0,
            padding_vertical_dp: 4.0,
            float_elevation_dp: 6.0,
            board_corner_radius_dp: 12.0,
            pill_corner_radius_dp: 12.0,
            border_width_dp: 1.0,
            float_margin_dp: 8.0,
            float_gap_dp: 6.0,
            max_float_width_dp: 560.0,
            max_per_page: 9,
            item_padding_dp: 24.0,
            item_gap_dp: 4.0,
            number_gap_dp: 3.0,
            pill_vertical_inset_dp: 3.0,
            control_gap_dp: 4.0,
            control_height_dp: 28.0,
            arrow_width_dp: 22.0,
            language_width_dp: 32.0,
            language_extra_pad_dp: 14.0,
            keyboard_width_dp: 32.0,
            preedit_text_sp: 14.0,
            candidate_text_sp: 17.0,
            number_text_sp: 12.0,
            control_text_sp: 15.0,
            comment_scale: 0.6,
            comment_alpha: 0.690196,
            font_scale: 1.0,
            candidate_text_scale: 1.0,
            candidate_pill_alpha: 0.08,
            candidate_pill_color: 0,
            candidate_first_pill_only: false,
        }
    }
}

impl CandidateLookMetrics {
    pub fn effective_popup_board_radius_dp(self) -> f32 {
        (14.0 + (self.board_corner_radius_dp - 12.0) * 0.16).clamp(13.0, 16.0)
    }

    pub fn effective_popup_pill_radius_dp(self) -> f32 {
        let max_pill = ((self.candidate_row_dp - 2.0 * self.pill_vertical_inset_dp) * 0.5).max(4.0);
        let concentric = self.effective_popup_board_radius_dp()
            - (self.padding_vertical_dp + self.pill_vertical_inset_dp);
        concentric.clamp(6.0, max_pill)
    }

    pub fn effective_candidate_sp(self) -> f32 {
        let fs = self.font_scale.clamp(0.7, 1.6);
        let cts = self.candidate_text_scale.clamp(0.6, 1.6);
        (self.candidate_text_sp * fs * cts).min(self.candidate_row_dp - 8.0)
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PresetSkinSpec {
    pub id: &'static str,
    pub name: &'static str,
    pub seed_color: u32,
    pub keyboard_alpha: f32,
    pub key_corner_radius_dp: f32,
    pub keyboard_corner_radius_dp: f32,
    pub key_gap_dp: f32,
    pub key_fill_color: u32,
    pub key_fill_alpha: f32,
    pub key_border_color: u32,
    pub key_border_alpha: f32,
    pub key_border_width_dp: f32,
    pub key_shadow_enabled: bool,
    pub font_color: u32,
    pub candidate_pill_alpha: f32,
    pub candidate_pill_color: u32,
    pub candidate_text_scale: f32,
}

pub const BUILTIN_PRESETS: [PresetSkinSpec; 8] = [
    PresetSkinSpec {
        id: "qingci",
        name: "青瓷听雨",
        seed_color: 0xFF26_A69A,
        keyboard_alpha: 0.90,
        key_corner_radius_dp: 14.0,
        keyboard_corner_radius_dp: 18.0,
        key_gap_dp: 3.0,
        key_fill_color: 0,
        key_fill_alpha: 0.90,
        key_border_color: 0,
        key_border_alpha: 0.65,
        key_border_width_dp: 1.0,
        key_shadow_enabled: true,
        font_color: 0,
        candidate_pill_alpha: 0.10,
        candidate_pill_color: 0,
        candidate_text_scale: 1.00,
    },
    PresetSkinSpec {
        id: "moye",
        name: "墨夜流金",
        seed_color: 0xFFD4_AF37,
        keyboard_alpha: 0.88,
        key_corner_radius_dp: 10.0,
        keyboard_corner_radius_dp: 16.0,
        key_gap_dp: 2.0,
        key_fill_color: 0,
        key_fill_alpha: 0.78,
        key_border_color: 0x66D4_AF37,
        key_border_alpha: 0.55,
        key_border_width_dp: 1.0,
        key_shadow_enabled: true,
        font_color: 0,
        candidate_pill_alpha: 0.12,
        candidate_pill_color: 0xFFD4_AF37,
        candidate_text_scale: 1.00,
    },
    PresetSkinSpec {
        id: "sakura",
        name: "樱见",
        seed_color: 0xFFEC_407A,
        keyboard_alpha: 0.78,
        key_corner_radius_dp: 18.0,
        keyboard_corner_radius_dp: 24.0,
        key_gap_dp: 4.0,
        key_fill_color: 0,
        key_fill_alpha: 0.82,
        key_border_color: 0x40FF_FFFF,
        key_border_alpha: 0.50,
        key_border_width_dp: 1.0,
        key_shadow_enabled: true,
        font_color: 0,
        candidate_pill_alpha: 0.16,
        candidate_pill_color: 0,
        candidate_text_scale: 1.05,
    },
    PresetSkinSpec {
        id: "aurora",
        name: "极光漫游",
        seed_color: 0xFF62_5AD8,
        keyboard_alpha: 0.72,
        key_corner_radius_dp: 16.0,
        keyboard_corner_radius_dp: 22.0,
        key_gap_dp: 3.0,
        key_fill_color: 0,
        key_fill_alpha: 0.62,
        key_border_color: 0x66A5_B4FC,
        key_border_alpha: 0.65,
        key_border_width_dp: 1.0,
        key_shadow_enabled: false,
        font_color: 0,
        candidate_pill_alpha: 0.18,
        candidate_pill_color: 0xFFA5_B4FC,
        candidate_text_scale: 1.02,
    },
    PresetSkinSpec {
        id: "latte",
        name: "燕麦拿铁",
        seed_color: 0xFF8D_6E63,
        keyboard_alpha: 0.86,
        key_corner_radius_dp: 20.0,
        keyboard_corner_radius_dp: 26.0,
        key_gap_dp: 4.0,
        key_fill_color: 0xFFFF_FAF4,
        key_fill_alpha: 0.80,
        key_border_color: 0x33A1_887F,
        key_border_alpha: 0.55,
        key_border_width_dp: 1.0,
        key_shadow_enabled: false,
        font_color: 0xFF4E_342E,
        candidate_pill_alpha: 0.12,
        candidate_pill_color: 0xFFD7_B899,
        candidate_text_scale: 1.00,
    },
    PresetSkinSpec {
        id: "neon",
        name: "霓虹脉冲",
        seed_color: 0xFF78_27E6,
        keyboard_alpha: 0.76,
        key_corner_radius_dp: 14.0,
        keyboard_corner_radius_dp: 20.0,
        key_gap_dp: 2.0,
        key_fill_color: 0,
        key_fill_alpha: 0.55,
        key_border_color: 0xAA78_27E6,
        key_border_alpha: 0.80,
        key_border_width_dp: 1.5,
        key_shadow_enabled: false,
        font_color: 0xFFF3_E8FF,
        candidate_pill_alpha: 0.22,
        candidate_pill_color: 0xFFAA_4FF6,
        candidate_text_scale: 1.00,
    },
    PresetSkinSpec {
        id: "mint",
        name: "薄荷汽水",
        seed_color: 0xFF00_BCD4,
        keyboard_alpha: 0.80,
        key_corner_radius_dp: 16.0,
        keyboard_corner_radius_dp: 22.0,
        key_gap_dp: 3.0,
        key_fill_color: 0,
        key_fill_alpha: 0.75,
        key_border_color: 0,
        key_border_alpha: 0.45,
        key_border_width_dp: 1.0,
        key_shadow_enabled: true,
        font_color: 0,
        candidate_pill_alpha: 0.14,
        candidate_pill_color: 0xFF4D_D0E1,
        candidate_text_scale: 1.00,
    },
    PresetSkinSpec {
        id: "peach",
        name: "蜜桃气泡",
        seed_color: 0xFFFF_7043,
        keyboard_alpha: 0.82,
        key_corner_radius_dp: 18.0,
        keyboard_corner_radius_dp: 22.0,
        key_gap_dp: 4.0,
        key_fill_color: 0,
        key_fill_alpha: 0.78,
        key_border_color: 0x33FF_7043,
        key_border_alpha: 0.50,
        key_border_width_dp: 1.0,
        key_shadow_enabled: true,
        font_color: 0,
        candidate_pill_alpha: 0.16,
        candidate_pill_color: 0xFFFF_AB91,
        candidate_text_scale: 1.00,
    },
];

pub fn find_builtin_preset(id: &str) -> Option<&'static PresetSkinSpec> {
    BUILTIN_PRESETS.iter().find(|p| p.id == id)
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SkinTokens {
    pub tokens: ThemeTokens,
    pub effective_backdrop: u32,
    pub font_color: u32,
    pub keyboard_alpha: f32,
    pub metrics: CandidateLookMetrics,
}

impl SkinTokens {
    pub fn from_theme_tokens(tokens: ThemeTokens) -> Self {
        Self {
            tokens,
            effective_backdrop: opaque(tokens.keyboard_background),
            font_color: 0,
            keyboard_alpha: 0.85,
            metrics: CandidateLookMetrics::default(),
        }
    }

    pub fn from_seed(seed: u32, dark: bool, preset: Option<&PresetSkinSpec>) -> Self {
        let scheme = tonal_spot(seed, dark);
        let mut skin = Self::from_theme_tokens(scheme.to_theme_tokens());
        let target_board_alpha = preset.map(|p| p.keyboard_alpha).unwrap_or(skin.keyboard_alpha);
        skin.keyboard_alpha = target_board_alpha;
        skin.tokens.keyboard_background = with_alpha(
            skin.tokens.keyboard_background,
            (target_board_alpha.clamp(0.0, 1.0) * 255.0) as i32,
        );
        skin.effective_backdrop = opaque(skin.tokens.keyboard_background);
        if let Some(p) = preset {
            skin.font_color = p.font_color;
            skin.metrics.board_corner_radius_dp = p.keyboard_corner_radius_dp;
            skin.metrics.pill_corner_radius_dp = p.key_corner_radius_dp;
            skin.metrics.candidate_pill_alpha = p.candidate_pill_alpha;
            skin.metrics.candidate_pill_color = p.candidate_pill_color;
            skin.metrics.candidate_text_scale = p.candidate_text_scale;
            if p.font_color != 0 {
                skin.tokens.key_text = replace_rgb_keep_alpha(p.font_color, skin.tokens.key_text);
                skin.tokens.key_hint = replace_rgb_keep_alpha(p.font_color, skin.tokens.key_hint);
                skin.tokens.candidate_text =
                    replace_rgb_keep_alpha(p.font_color, skin.tokens.candidate_text);
            }
        }
        skin
    }

    pub fn from_preset(preset_id: &str, dark: bool, fallback_seed: u32) -> Self {
        if let Some(preset) = find_builtin_preset(preset_id) {
            Self::from_seed(preset.seed_color, dark, Some(preset))
        } else {
            Self::from_seed(fallback_seed, dark, None)
        }
    }
}

#[derive(Debug, Clone, Copy)]
pub struct Lch {
    #[allow(dead_code)]
    pub l: f64,
    pub c: f64,
    pub h: f64,
}

#[derive(Debug, Clone, Copy)]
struct RgbLinear {
    r: f64,
    g: f64,
    b: f64,
}

fn to_linear(value: f64) -> f64 {
    if value <= 0.04045 {
        value / 12.92
    } else {
        ((value + 0.055) / 1.055).powf(2.4)
    }
}

fn to_srgb(value: f64) -> f64 {
    if value <= 0.0031308 {
        value * 12.92
    } else {
        1.055 * value.powf(1.0 / 2.4) - 0.055
    }
}

fn lab_f(value: f64) -> f64 {
    if value > EPSILON {
        value.cbrt()
    } else {
        (KAPPA * value + 16.0) / 116.0
    }
}

fn lab_f_inverse(value: f64) -> f64 {
    let cube = value * value * value;
    if cube > EPSILON {
        cube
    } else {
        (116.0 * value - 16.0) / KAPPA
    }
}

fn to_rgb(lightness: f64, chroma: f64, hue: f64) -> RgbLinear {
    let rad = hue * (std::f64::consts::PI / 180.0);
    let a = chroma * rad.cos();
    let b = chroma * rad.sin();
    let fy = (lightness + 16.0) / 116.0;
    let fx = fy + a / 500.0;
    let fz = fy - b / 200.0;
    let x = XN * lab_f_inverse(fx);
    let y = YN * lab_f_inverse(fy);
    let z = ZN * lab_f_inverse(fz);
    RgbLinear {
        r: 3.2404542 * x - 1.5371385 * y - 0.4985314 * z,
        g: -0.9692660 * x + 1.8760108 * y + 0.0415560 * z,
        b: 0.0556434 * x - 0.2040259 * y + 1.0572252 * z,
    }
}

fn in_gamut(rgb: RgbLinear) -> bool {
    rgb.r >= -0.0005
        && rgb.r <= 1.0005
        && rgb.g >= -0.0005
        && rgb.g <= 1.0005
        && rgb.b >= -0.0005
        && rgb.b <= 1.0005
}

fn pack_channel(v: f64) -> u32 {
    let srgb = to_srgb(v.clamp(0.0, 1.0));
    let rounded = (srgb * 255.0).round() as i64;
    rounded.clamp(0, 255) as u32
}

fn pack_rgb(rgb: RgbLinear) -> u32 {
    let r = pack_channel(rgb.r);
    let g = pack_channel(rgb.g);
    let b = pack_channel(rgb.b);
    0xFF00_0000 | (r << 16) | (g << 8) | b
}

pub fn color_lch(argb: u32) -> Lch {
    let r = to_linear((((argb >> 16) & 0xFF) as f64) / 255.0);
    let g = to_linear((((argb >> 8) & 0xFF) as f64) / 255.0);
    let b = to_linear(((argb & 0xFF) as f64) / 255.0);
    let x = (0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / XN;
    let y = (0.2126729 * r + 0.7151522 * g + 0.0721750 * b) / YN;
    let z = (0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / ZN;
    let fx = lab_f(x);
    let fy = lab_f(y);
    let fz = lab_f(z);
    let lightness = 116.0 * fy - 16.0;
    let a = 500.0 * (fx - fy);
    let bb = 200.0 * (fy - fz);
    let chroma = (a * a + bb * bb).sqrt();
    let hue = if chroma >= 0.01 {
        let deg = bb.atan2(a) * (180.0 / std::f64::consts::PI);
        if deg < 0.0 {
            deg + 360.0
        } else {
            deg
        }
    } else {
        0.0
    };
    Lch {
        l: lightness,
        c: chroma,
        h: hue,
    }
}

pub fn color_argb(lightness: f64, chroma: f64, hue: f64) -> u32 {
    if lightness <= 0.0 {
        return 0xFF00_0000;
    }
    if lightness >= 100.0 {
        return 0xFFFF_FFFF;
    }
    let mut c = chroma.clamp(0.0, MAX_CHROMA);
    if !in_gamut(to_rgb(lightness, c, hue)) {
        let mut low = 0.0;
        let mut high = c;
        for _ in 0..GAMUT_STEPS {
            let mid = (low + high) / 2.0;
            if in_gamut(to_rgb(lightness, mid, hue)) {
                low = mid;
            } else {
                high = mid;
            }
        }
        c = low;
    }
    pack_rgb(to_rgb(lightness, c, hue))
}

pub const fn opaque(color: u32) -> u32 {
    (color & 0x00FF_FFFF) | 0xFF00_0000
}

pub fn with_alpha(color: u32, alpha: i32) -> u32 {
    (color & 0x00FF_FFFF) | ((alpha.clamp(0, 255) as u32) << 24)
}

fn replace_rgb_keep_alpha(rgb_source: u32, alpha_source: u32) -> u32 {
    (rgb_source & 0x00FF_FFFF) | (alpha_source & 0xFF00_0000)
}

fn blend_linear(from: i32, to: i32, t: f32) -> i32 {
    ((from as f32) + ((to - from) as f32) * t) as i32
}

pub fn color_mix(from: u32, to: u32, t: f32) -> u32 {
    let k = t.clamp(0.0, 1.0);
    let r = blend_linear(((from >> 16) & 0xFF) as i32, ((to >> 16) & 0xFF) as i32, k)
        .clamp(0, 255) as u32;
    let g = blend_linear(((from >> 8) & 0xFF) as i32, ((to >> 8) & 0xFF) as i32, k)
        .clamp(0, 255) as u32;
    let b = blend_linear((from & 0xFF) as i32, (to & 0xFF) as i32, k).clamp(0, 255) as u32;
    0xFF00_0000 | (r << 16) | (g << 8) | b
}

fn tone_color(hue: f32, chroma: f32, tone: i32) -> u32 {
    let clamped = tone.clamp(0, 100);
    color_argb(clamped as f64, chroma as f64, hue as f64)
}

pub fn tonal_spot(seed: u32, dark: bool) -> MaterialScheme {
    let seed_lch = color_lch(seed);
    let hue = seed_lch.h as f32;
    let chroma = seed_lch.c as f32;
    let primary_chroma = if chroma < NEUTRAL_SEED_CHROMA {
        chroma
    } else {
        PRIMARY_CHROMA
    };
    let p = |t: i32| tone_color(hue, primary_chroma, t);
    let s = |t: i32| tone_color(hue, SECONDARY_CHROMA, t);
    let n = |t: i32| tone_color(hue, NEUTRAL_CHROMA, t);
    let v = |t: i32| tone_color(hue, NEUTRAL_VARIANT_CHROMA, t);

    if dark {
        MaterialScheme {
            primary: p(80),
            on_primary: p(20),
            primary_container: p(30),
            on_primary_container: p(90),
            secondary_container: s(30),
            on_secondary_container: s(90),
            surface: n(10),
            surface_container_lowest: n(4),
            surface_container_low: n(10),
            surface_container: n(12),
            surface_container_high: n(17),
            surface_container_highest: n(22),
            on_surface: n(90),
            surface_variant: v(30),
            on_surface_variant: v(80),
            outline: v(60),
            outline_variant: v(30),
            inverse_surface: n(90),
            inverse_on_surface: n(20),
            dark: true,
        }
    } else {
        MaterialScheme {
            primary: p(40),
            on_primary: p(100),
            primary_container: p(90),
            on_primary_container: p(10),
            secondary_container: s(90),
            on_secondary_container: s(10),
            surface: n(99),
            surface_container_lowest: n(100),
            surface_container_low: n(96),
            surface_container: n(94),
            surface_container_high: n(92),
            surface_container_highest: n(90),
            on_surface: n(10),
            surface_variant: v(90),
            on_surface_variant: v(30),
            outline: v(50),
            outline_variant: v(80),
            inverse_surface: n(20),
            inverse_on_surface: n(95),
            dark: false,
        }
    }
}

fn linear_channel(channel: u32) -> f32 {
    let c = (channel as f32) / 255.0;
    if c <= 0.03928 {
        c / 12.92
    } else {
        ((c + 0.055) / 1.055).powf(2.4)
    }
}

pub fn relative_luminance(color: u32) -> f32 {
    let r = (color >> 16) & 0xFF;
    let g = (color >> 8) & 0xFF;
    let b = color & 0xFF;
    0.2126 * linear_channel(r) + 0.7152 * linear_channel(g) + 0.0722 * linear_channel(b)
}

pub fn contrast_ratio(first: u32, second: u32) -> f32 {
    let a = relative_luminance(first);
    let b = relative_luminance(second);
    (a.max(b) + 0.05) / (a.min(b) + 0.05)
}

pub fn color_blend(from: u32, to: u32, fraction: f32) -> u32 {
    color_mix(from, to, fraction)
}

pub fn composite(overlay: u32, backdrop: u32) -> u32 {
    let alpha = (((overlay >> 24) & 0xFF) as f32) / 255.0;
    if alpha <= 0.0 {
        return backdrop;
    }
    if alpha >= 1.0 {
        return opaque(overlay);
    }
    color_mix(backdrop, overlay, alpha)
}

fn contrast_pick(backdrop: u32) -> u32 {
    if contrast_ratio(LIGHT_FOREGROUND, backdrop) >= contrast_ratio(DARK_FOREGROUND, backdrop) {
        LIGHT_FOREGROUND
    } else {
        DARK_FOREGROUND
    }
}

pub fn readable_on(backdrop: u32, preferred: u32) -> u32 {
    if contrast_ratio(preferred, backdrop) >= MIN_CONTRAST {
        preferred
    } else {
        contrast_pick(backdrop)
    }
}

#[allow(dead_code)]
pub fn accent_on(backdrop: u32, accent: u32) -> u32 {
    if contrast_ratio(accent, backdrop) >= MIN_CONTRAST {
        return accent;
    }
    let target = contrast_pick(backdrop);
    let mut best = accent;
    for step in 1..=BLEND_STEPS {
        let cand = color_blend(accent, target, (step as f32) / (BLEND_STEPS as f32));
        if contrast_ratio(cand, backdrop) >= MIN_CONTRAST {
            return cand;
        }
        if contrast_ratio(cand, backdrop) > contrast_ratio(best, backdrop) {
            best = cand;
        }
    }
    if contrast_ratio(target, backdrop) > contrast_ratio(best, backdrop) {
        target
    } else {
        best
    }
}

pub fn pill_base(custom: u32, strong: bool, highlight: u32, normal: u32) -> u32 {
    if custom != 0 {
        custom
    } else if strong {
        highlight
    } else {
        normal
    }
}

pub fn pill_color(base_color: u32, alpha: f32, strong: bool) -> u32 {
    let ratio = if strong {
        (alpha * STRONG_FACTOR).min(1.0)
    } else {
        alpha
    };
    let value = ((ratio.clamp(0.0, 1.0) * 255.0) as i32).clamp(0, 255) as u32;
    (base_color & 0x00FF_FFFF) | (value << 24)
}

pub fn pill_ink(pill: u32, backdrop: u32, preferred: u32) -> u32 {
    let ink_rgb = readable_on(composite(pill, backdrop), preferred);
    (ink_rgb & 0x00FF_FFFF) | (preferred & 0xFF00_0000)
}

pub fn argb_to_slint(argb: u32) -> Color {
    let a = ((argb >> 24) & 0xFF) as u8;
    let r = ((argb >> 16) & 0xFF) as u8;
    let g = ((argb >> 8) & 0xFF) as u8;
    let b = (argb & 0xFF) as u8;
    Color::from_argb_u8(a, r, g, b)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tonal_spot_produces_readable_contrast() {
        for &dark in &[false, true] {
            for &seed in &PALETTE_SEED_PRESETS {
                let s = tonal_spot(seed, dark);
                assert!(contrast_ratio(s.on_surface, s.surface) >= 7.0);
                assert!(contrast_ratio(s.on_primary, s.primary) >= 3.0);
                assert!(contrast_ratio(s.on_primary_container, s.primary_container) >= 4.5);
            }
        }
    }

    #[test]
    fn builtin_presets_resolve_and_have_readable_pills() {
        assert_eq!(BUILTIN_PRESETS.len(), 8);
        for p in &BUILTIN_PRESETS {
            assert!(find_builtin_preset(p.id).is_some());
            for &dark in &[false, true] {
                let skin = SkinTokens::from_preset(p.id, dark, DEFAULT_SEED);
                let base = pill_base(
                    skin.metrics.candidate_pill_color,
                    true,
                    skin.tokens.candidate_highlight,
                    skin.tokens.candidate_text,
                );
                let fill = pill_color(base, skin.metrics.candidate_pill_alpha, true);
                let ink = pill_ink(fill, skin.effective_backdrop, skin.tokens.candidate_highlight);
                let effective_bg = composite(fill, skin.effective_backdrop);
                assert!(contrast_ratio(ink, effective_bg) >= MIN_CONTRAST);
            }
        }
    }
}
