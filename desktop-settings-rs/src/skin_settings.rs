// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// 1:1 Rust port of windows/server/skin_settings.{h,cpp}.

use crate::skin_tokens::{
    find_builtin_preset, tonal_spot, MaterialScheme, SkinTokens, DEFAULT_SEED,
};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SkinConfig {
    pub mode: String,   // "system" | "light" | "dark"
    pub preset: String, // "default" | "custom" | BuiltinPresets id
    pub seed: u32,
    pub follow_accent: bool,
    pub first_pill_only: bool,

    // Skin package & layout customization (v2)
    pub package: String,          // "" = built-in M3 skin; else folder id in <home>/skins/
    pub orientation: String,      // "horizontal" | "vertical"
    pub window_mode: String,      // "combined" | "split"
    pub font_ch: String,          // "" = skin/default
    pub font_en: String,          // "" = follow font_ch
    pub font_size: i32,           // 0 = auto/skin, else 10..36
    pub scale_pct: i32,           // 50..150, default 100
    pub opacity_pct: i32,         // 40..100, default 100
    pub board_radius: i32,        // -1 = auto, else 0..28
    pub pill_radius: i32,         // -1 = auto, else 0..20
    pub border_width_x10: i32,    // -1 = auto, else 0..40 (0.0..4.0 dp)
    pub candidate_gap: i32,       // -1 = auto, else 0..32
    pub number_format: String,    // "auto" | "space" | "dot" | "comma" | "none"
    pub show_controls: String,    // "auto" | "show" | "hide"

    // Optional ARGB color overrides (0 = auto/follow skin)
    pub color_bg: u32,
    pub color_border: u32,
    pub color_pinyin: u32,
    pub color_first: u32,
    pub color_candidate: u32,
    pub color_number: u32,
    pub color_comment: u32,
    pub color_pill: u32,

    // Floating status bar
    pub statusbar_mode: String,        // "skin" | "always" | "off"
    pub statusbar_x: i32,              // -1 = auto
    pub statusbar_y: i32,              // -1 = auto
    pub statusbar_opacity_pct: i32,    // 50..100, default 100
    pub revision: u64,                 // incremented when active skin.json is edited

    // Linux (Fcitx5 ClassicUI) theme takeover & resolved number format
    pub linux_enabled: bool,
    pub linux_resolved_number_format: String,
}

pub const STATUSBAR_POS_AUTO: i32 = i32::MIN;

impl SkinConfig {
    pub fn has_saved_statusbar_pos(&self) -> bool {
        self.statusbar_x != STATUSBAR_POS_AUTO
            && self.statusbar_y != STATUSBAR_POS_AUTO
            && !(self.statusbar_x == -1 && self.statusbar_y == -1)
    }
}

impl Default for SkinConfig {
    fn default() -> Self {
        Self {
            mode: "system".to_string(),
            preset: "default".to_string(),
            seed: DEFAULT_SEED,
            follow_accent: false,
            first_pill_only: false,
            package: String::new(),
            orientation: "horizontal".to_string(),
            window_mode: "combined".to_string(),
            font_ch: String::new(),
            font_en: String::new(),
            font_size: 0,
            scale_pct: 100,
            opacity_pct: 100,
            board_radius: -1,
            pill_radius: -1,
            border_width_x10: -1,
            candidate_gap: -1,
            number_format: "auto".to_string(),
            show_controls: "auto".to_string(),
            color_bg: 0,
            color_border: 0,
            color_pinyin: 0,
            color_first: 0,
            color_candidate: 0,
            color_number: 0,
            color_comment: 0,
            color_pill: 0,
            statusbar_mode: "skin".to_string(),
            statusbar_x: STATUSBAR_POS_AUTO,
            statusbar_y: STATUSBAR_POS_AUTO,
            statusbar_opacity_pct: 100,
            revision: 0,
            linux_enabled: false,
            linux_resolved_number_format: String::new(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SystemThemeState {
    pub dark: bool,
    pub accent_argb: u32,
    pub has_accent: bool,
}

impl Default for SystemThemeState {
    fn default() -> Self {
        Self {
            dark: false,
            accent_argb: DEFAULT_SEED,
            has_accent: false,
        }
    }
}

pub fn normalize_skin_mode(raw: &str) -> String {
    let v = raw.trim().to_ascii_lowercase();
    if v == "light" || v == "dark" {
        v
    } else {
        "system".to_string()
    }
}

pub fn normalize_skin_preset(raw: &str) -> String {
    let v = raw.trim().to_ascii_lowercase();
    if v.is_empty() || v == "default" {
        return "default".to_string();
    }
    if v == "custom" {
        return "custom".to_string();
    }
    if find_builtin_preset(&v).is_some() {
        v
    } else {
        "default".to_string()
    }
}

pub fn normalize_orientation(raw: &str) -> String {
    if raw.trim().eq_ignore_ascii_case("vertical") {
        "vertical".to_string()
    } else {
        "horizontal".to_string()
    }
}

pub fn normalize_window_mode(raw: &str) -> String {
    if raw.trim().eq_ignore_ascii_case("split") {
        "split".to_string()
    } else {
        "combined".to_string()
    }
}

pub fn normalize_number_format(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "space" => "space".to_string(),
        "dot" => "dot".to_string(),
        "comma" => "comma".to_string(),
        "none" => "none".to_string(),
        _ => "auto".to_string(),
    }
}

pub fn normalize_show_controls(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "show" => "show".to_string(),
        "hide" => "hide".to_string(),
        _ => "auto".to_string(),
    }
}

pub fn normalize_statusbar_mode(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "always" => "always".to_string(),
        "off" => "off".to_string(),
        _ => "skin".to_string(),
    }
}

pub fn parse_skin_seed(raw: &str) -> Option<u32> {
    let mut s = raw.trim();
    if s.is_empty() {
        return None;
    }
    if let Some(rest) = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X")) {
        s = rest;
    } else if let Some(rest) = s.strip_prefix('#') {
        s = rest;
    }
    if s.len() != 6 && s.len() != 8 {
        return None;
    }
    let val = u32::from_str_radix(s, 16).ok()?;
    Some((val & 0x00FF_FFFF) | 0xFF00_0000)
}

pub fn parse_optional_argb(raw: &str) -> u32 {
    let mut s = raw.trim();
    if s.is_empty() || s == "0" || s.eq_ignore_ascii_case("auto") {
        return 0;
    }
    if let Some(rest) = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X")) {
        s = rest;
    } else if let Some(rest) = s.strip_prefix('#') {
        s = rest;
    }
    match s.len() {
        6 => u32::from_str_radix(s, 16)
            .map(|v| (v & 0x00FF_FFFF) | 0xFF00_0000)
            .unwrap_or(0),
        8 => u32::from_str_radix(s, 16).unwrap_or(0),
        _ => 0,
    }
}

pub fn format_optional_argb(argb: u32) -> String {
    if argb == 0 {
        String::new()
    } else if (argb >> 24) == 0xFF {
        format!("#{:06X}", argb & 0x00FF_FFFF)
    } else {
        format!("#{:08X}", argb)
    }
}

pub fn parse_skin_bool(raw: &str, default_value: bool) -> bool {
    match raw.trim().to_ascii_lowercase().as_str() {
        "1" | "true" | "yes" | "on" => true,
        "0" | "false" | "no" | "off" => false,
        _ => default_value,
    }
}

pub fn parse_skin_config_content(content: &str) -> SkinConfig {
    let mut cfg = SkinConfig::default();
    for raw_line in content.split('\n') {
        let line = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let Some((k, v)) = line.split_once('=') else {
            continue;
        };
        let key = k.trim().to_ascii_lowercase();
        let val = v.trim();
        match key.as_str() {
            "skin_mode" => cfg.mode = normalize_skin_mode(val),
            "skin_preset" => cfg.preset = normalize_skin_preset(val),
            "skin_seed" => cfg.seed = parse_skin_seed(val).unwrap_or(DEFAULT_SEED),
            "skin_follow_accent" => cfg.follow_accent = parse_skin_bool(val, false),
            "skin_first_pill_only" => cfg.first_pill_only = parse_skin_bool(val, false),
            "skin_package" => {
                if !val.contains("..") && !val.contains('/') && !val.contains('\\') {
                    cfg.package = val.to_string();
                }
            }
            "skin_orientation" => cfg.orientation = normalize_orientation(val),
            "skin_window_mode" => cfg.window_mode = normalize_window_mode(val),
            "skin_font_ch" => cfg.font_ch = val.to_string(),
            "skin_font_en" => cfg.font_en = val.to_string(),
            "skin_font_size" => {
                let n = val.parse::<i32>().unwrap_or(0);
                cfg.font_size = if n <= 0 { 0 } else { n.clamp(10, 36) };
            }
            "skin_scale_pct" => {
                cfg.scale_pct = val.parse::<i32>().unwrap_or(100).clamp(50, 150);
            }
            "skin_opacity_pct" => {
                cfg.opacity_pct = val.parse::<i32>().unwrap_or(100).clamp(40, 100);
            }
            "skin_board_radius" => {
                let n = val.parse::<i32>().unwrap_or(-1);
                cfg.board_radius = if n < 0 { -1 } else { n.clamp(0, 28) };
            }
            "skin_pill_radius" => {
                let n = val.parse::<i32>().unwrap_or(-1);
                cfg.pill_radius = if n < 0 { -1 } else { n.clamp(0, 20) };
            }
            "skin_border_width_x10" => {
                let n = val.parse::<i32>().unwrap_or(-1);
                cfg.border_width_x10 = if n < 0 { -1 } else { n.clamp(0, 40) };
            }
            "skin_candidate_gap" => {
                let n = val.parse::<i32>().unwrap_or(-1);
                cfg.candidate_gap = if n < 0 { -1 } else { n.clamp(0, 32) };
            }
            "skin_number_format" => cfg.number_format = normalize_number_format(val),
            "skin_show_controls" => cfg.show_controls = normalize_show_controls(val),
            "skin_color_bg" => cfg.color_bg = parse_optional_argb(val),
            "skin_color_border" => cfg.color_border = parse_optional_argb(val),
            "skin_color_pinyin" => cfg.color_pinyin = parse_optional_argb(val),
            "skin_color_first" => cfg.color_first = parse_optional_argb(val),
            "skin_color_candidate" => cfg.color_candidate = parse_optional_argb(val),
            "skin_color_number" => cfg.color_number = parse_optional_argb(val),
            "skin_color_comment" => cfg.color_comment = parse_optional_argb(val),
            "skin_color_pill" => cfg.color_pill = parse_optional_argb(val),
            "skin_statusbar_mode" => cfg.statusbar_mode = normalize_statusbar_mode(val),
            "skin_statusbar_x" => cfg.statusbar_x = val.parse::<i32>().unwrap_or(STATUSBAR_POS_AUTO),
            "skin_statusbar_y" => cfg.statusbar_y = val.parse::<i32>().unwrap_or(STATUSBAR_POS_AUTO),
            "skin_statusbar_opacity_pct" => {
                cfg.statusbar_opacity_pct = val.parse::<i32>().unwrap_or(100).clamp(50, 100);
            }
            "skin_revision" => cfg.revision = val.parse::<u64>().unwrap_or(0),
            "linux_skin_enabled" => cfg.linux_enabled = parse_skin_bool(val, false),
            "linux_resolved_number_format" => {
                cfg.linux_resolved_number_format = normalize_number_format(val);
            }
            _ => {}
        }
    }
    cfg
}

pub fn resolve_is_dark(cfg: &SkinConfig, sys: SystemThemeState) -> bool {
    match cfg.mode.as_str() {
        "dark" => true,
        "light" => false,
        _ => sys.dark,
    }
}

pub fn resolve_effective_scheme(cfg: &SkinConfig, sys: SystemThemeState) -> MaterialScheme {
    let dark = resolve_is_dark(cfg, sys);
    let seed = if cfg.preset == "custom" {
        cfg.seed
    } else if cfg.preset != "default" {
        find_builtin_preset(&cfg.preset)
            .map(|p| p.seed_color)
            .unwrap_or(DEFAULT_SEED)
    } else if cfg.follow_accent && sys.has_accent {
        sys.accent_argb
    } else {
        DEFAULT_SEED
    };
    tonal_spot(seed, dark)
}

pub fn resolve_effective_skin(cfg: &SkinConfig, sys: SystemThemeState) -> SkinTokens {
    let dark = resolve_is_dark(cfg, sys);
    let mut skin = if cfg.preset == "custom" {
        SkinTokens::from_seed(cfg.seed, dark, None)
    } else if cfg.preset != "default" && find_builtin_preset(&cfg.preset).is_some() {
        SkinTokens::from_preset(&cfg.preset, dark, cfg.seed)
    } else {
        let seed = if cfg.follow_accent && sys.has_accent {
            sys.accent_argb
        } else {
            DEFAULT_SEED
        };
        SkinTokens::from_seed(seed, dark, None)
    };
    skin.metrics.candidate_first_pill_only = cfg.first_pill_only;
    if cfg.color_bg != 0 {
        skin.effective_backdrop = (cfg.color_bg & 0x00FF_FFFF) | 0xFF00_0000;
        skin.tokens.keyboard_background = cfg.color_bg;
    }
    if cfg.color_border != 0 {
        skin.tokens.split_line = cfg.color_border;
    }
    if cfg.color_first != 0 {
        skin.tokens.candidate_highlight = cfg.color_first;
    }
    if cfg.color_candidate != 0 {
        skin.tokens.candidate_text = cfg.color_candidate;
    }
    if cfg.color_pill != 0 {
        skin.metrics.candidate_pill_color = cfg.color_pill;
    }
    if cfg.board_radius >= 0 {
        skin.metrics.board_corner_radius_dp = cfg.board_radius as f32;
    }
    if cfg.pill_radius >= 0 {
        skin.metrics.pill_corner_radius_dp = cfg.pill_radius as f32;
    }
    if cfg.border_width_x10 >= 0 {
        skin.metrics.border_width_dp = cfg.border_width_x10 as f32 / 10.0;
    }
    if cfg.candidate_gap >= 0 {
        skin.metrics.item_gap_dp = cfg.candidate_gap as f32;
    }
    skin
}

#[allow(dead_code)]
pub const fn abgr_to_opaque_argb(abgr: u32) -> u32 {
    let r = abgr & 0xFF;
    let g = (abgr >> 8) & 0xFF;
    let b = (abgr >> 16) & 0xFF;
    0xFF00_0000 | (r << 16) | (g << 8) | b
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_skin_keys() {
        let cfg = parse_skin_config_content(
            "skin_mode=DARK\nskin_preset=sakura\nskin_seed=#EC407A\nskin_follow_accent=1\nskin_first_pill_only=true\nskin_package=zhan-shuang-21\nskin_orientation=vertical\nskin_window_mode=split\nskin_font_size=18\nskin_scale_pct=125\nskin_statusbar_mode=always\n",
        );
        assert_eq!(cfg.mode, "dark");
        assert_eq!(cfg.preset, "sakura");
        assert_eq!(cfg.seed, 0xFFEC_407A);
        assert!(cfg.follow_accent);
        assert!(cfg.first_pill_only);
        assert_eq!(cfg.package, "zhan-shuang-21");
        assert_eq!(cfg.orientation, "vertical");
        assert_eq!(cfg.window_mode, "split");
        assert_eq!(cfg.font_size, 18);
        assert_eq!(cfg.scale_pct, 125);
        assert_eq!(cfg.statusbar_mode, "always");
        let skin = resolve_effective_skin(&cfg, SystemThemeState::default());
        assert!(skin.metrics.candidate_first_pill_only);

        let min_scale = parse_skin_config_content("skin_scale_pct=50\n");
        assert_eq!(min_scale.scale_pct, 50);
        let below_min = parse_skin_config_content("skin_scale_pct=30\n");
        assert_eq!(below_min.scale_pct, 50);
    }

    #[test]
    fn custom_preset_uses_seed_and_default_uses_default_seed() {
        let mut cfg = parse_skin_config_content("skin_preset=custom\nskin_seed=#EC407A\nskin_follow_accent=1\n");
        assert_eq!(cfg.preset, "custom");
        let sys = SystemThemeState {
            dark: false,
            accent_argb: 0xFF00_9688,
            has_accent: true,
        };
        let custom_scheme = resolve_effective_scheme(&cfg, sys);
        assert_eq!(custom_scheme, tonal_spot(0xFFEC_407A, false));

        cfg.preset = "default".to_string();
        cfg.follow_accent = false;
        let def_scheme = resolve_effective_scheme(&cfg, sys);
        assert_eq!(def_scheme, tonal_spot(DEFAULT_SEED, false));
    }

    #[test]
    fn abgr_conversion_matches_dwm() {
        assert_eq!(abgr_to_opaque_argb(0xFF33_2211), 0xFF11_2233);
    }
}
