// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// 1:1 Rust port of windows/settings/settings_model.{h,cpp}.

use crate::fuzzy::{normalize_fuzzy_ids, ordered_fuzzy_csv};
use crate::paths::{read_text_file, write_file_atomically};
use crate::shortcut::{
    normalize_ascii_mode_shortcut, normalize_delete_candidate_shortcut,
    normalize_paging_shortcut_list, normalize_shortcut, normalize_voice_hold_key,
};
use crate::skin_settings::{
    format_optional_argb, normalize_number_format, normalize_orientation, normalize_show_controls,
    normalize_skin_mode, normalize_skin_preset, normalize_statusbar_mode, normalize_window_mode,
    parse_skin_config_content, SkinConfig,
};
use chrono::{Local, TimeZone};
use std::collections::{BTreeSet, HashSet};
use std::fs;
use std::path::Path;

pub const DEFAULT_CLOUD_URL: &str = env!("ZG_DEFAULT_CLOUD_URL");
pub const CLOUD_BRAND: &str = env!("ZG_CLOUD_BRAND");
pub const DEFAULT_WEBDAV_PATH: &str = "zheguang";
pub const DEFAULT_SYNC_TIMEOUT_SEC: i32 = 60;

pub fn has_fixed_cloud() -> bool {
    !DEFAULT_CLOUD_URL.is_empty()
}

pub fn cloud_brand_label() -> &'static str {
    if CLOUD_BRAND.is_empty() {
        "自建云同步"
    } else {
        CLOUD_BRAND
    }
}

pub fn cloud_mode_pill_label() -> String {
    if has_fixed_cloud() {
        format!("云端（{}）", cloud_brand_label())
    } else {
        "自建云同步".to_string()
    }
}
#[cfg(windows)]
pub const DEFAULT_CLI_PATH: &str = "zheguang-cli.exe";
#[cfg(not(windows))]
pub const DEFAULT_CLI_PATH: &str = "zheguang-cli";

pub fn normalize_switch_behavior(raw: &str) -> &'static str {
    match raw.trim() {
        "clear" => "clear",
        "commit_raw" => "commit_raw",
        "commit_composing" => "commit_composing",
        "commit_preview" => "commit_preview",
        _ => "clear",
    }
}

pub fn normalize_wubi_auto_clear(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "max_length" => "max_length",
        "auto" => "auto",
        "manual" => "manual",
        _ => "max_length",
    }
}

pub fn normalize_grammar_model_id(raw: &str) -> &'static str {
    match raw.trim() {
        "wanxiang_lts" => "wanxiang_lts",
        _ => "builtin",
    }
}

pub fn normalize_voice_engine_mode(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "xasr_streaming" => "xasr_streaming",
        "qwen3_asr" => "qwen3_asr",
        "two_pass" => "two_pass",
        "xasr" => "xasr",
        "sensevoice" => "sensevoice",
        "online_api" => "online_api",
        _ => "xasr_streaming",
    }
}

pub fn normalize_voice_offline_engine_mode(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "qwen3_asr" => "qwen3_asr",
        "xasr" => "xasr",
        "sensevoice" => "sensevoice",
        _ => "",
    }
}

pub fn normalize_accelerator_provider(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "cpu" => "cpu",
        "auto" => "auto",
        "npu" => "npu",
        "vitisai" => "vitisai",
        "openvino" => "openvino",
        "qnn" => "qnn",
        "directml" => "directml",
        "cuda" => "cuda",
        "coreml" => "coreml",
        _ => "cpu",
    }
}

pub fn normalize_voice_provider(raw: &str) -> &'static str {
    normalize_accelerator_provider(raw)
}

pub fn normalize_voice_online_format(raw: &str) -> &'static str {
    if raw.trim().eq_ignore_ascii_case("json") {
        "json"
    } else {
        "multipart"
    }
}

pub fn normalize_voice_punctuation_mode(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "auto" => "auto",
        "omit_trailing" => "omit_trailing",
        "omit_all" => "omit_all",
        "space" => "space",
        _ => "auto",
    }
}

pub fn normalize_voice_polish_preset(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "cleanup" => "cleanup",
        "faithful" => "faithful",
        "zh2en" => "zh2en",
        "casual" => "casual",
        "custom" => "custom",
        _ => "cleanup",
    }
}

pub fn voice_punctuation_legacy_keep(mode: &str) -> bool {
    let normalized = normalize_voice_punctuation_mode(mode);
    normalized != "space" && normalized != "omit_all"
}

pub fn clamp_voice_hold_threshold_ms(value: i32) -> i32 {
    if value <= 0 {
        300
    } else {
        value.clamp(200, 600)
    }
}

fn escape_conf_line(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => {}
            _ => out.push(ch),
        }
    }
    out
}

fn unescape_conf_line(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut chars = raw.chars().peekable();
    while let Some(ch) = chars.next() {
        if ch == '\\' {
            match chars.peek() {
                Some('n') => {
                    chars.next();
                    out.push('\n');
                    continue;
                }
                Some('\\') => {
                    chars.next();
                    out.push('\\');
                    continue;
                }
                _ => {}
            }
        }
        out.push(ch);
    }
    out
}

pub fn is_default_cli_placeholder(path: &str) -> bool {
    let p = path.trim();
    p.is_empty() || p == "zheguang-cli" || p == "zheguang-cli.exe"
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CoreInputSettings {
    pub schema: String,
    pub last_double_schema: String,
    pub last_wubi_schema: String,
    pub wubi_auto_select: bool,
    pub wubi_auto_clear: String,
    pub wubi_code_hint: bool,
    pub wubi_user_dict: bool,
    pub wubi_auto_encode: bool,
    pub wubi_single_char_first: bool,
    pub wubi_semicolon_select: bool,
    pub correction: bool,
    pub neighbor: bool,
    pub transposition: bool,
    pub extra: bool,
    pub omission: bool,
    pub correction_strength: String,
    pub rare_chars: bool,
    pub mixed_input: bool,
    pub quick_phrase_typing: bool,
    pub pangu_auto_space: bool,
    pub full_pinyin_abbrev: bool,
    pub double_pinyin_abbrev: bool,
    pub capital_english_compose: bool,
    pub chinese_punct: bool,
    pub auto_pair: bool,
    pub show_pinyin: bool,
    pub embed_preedit: bool,
    pub switch_behavior: String,
    pub traditional: bool,
    pub emoji: bool,
    pub full_shape: bool,
    pub blocked_words: Vec<String>,
    pub delete_candidate_shortcut: String,
    pub traditional_shortcut: String,
    pub ascii_mode_shortcut: String,
    pub full_shape_shortcut: String,
    pub chinese_punct_shortcut: String,
    pub page_prev_shortcuts: String,
    pub page_next_shortcuts: String,
    pub clipboard_shortcut: String,
    pub clipboard_history_enabled: bool,
    pub clipboard_history_limit: i32,
    pub fuzzy_enabled: bool,
    pub fuzzy_rules: BTreeSet<String>,
    pub grammar_model: String,
    pub grammar_model_revision: i64,
    pub sentence_guess: bool,
    pub sentence_guess_model_revision: i64,
    pub guess_provider: String,
    pub page_size: i32,
    pub candidate_limit: i32,
    pub typing_today_enabled: bool,
    pub typing_analysis_enabled: bool,
    pub typing_words_enabled: bool,
    pub device_name: String,
    pub show_tray_icon: bool,
    pub update_channel: String,
    pub update_auto_check: bool,
    pub voice_enabled: bool,
    pub voice_engine_mode: String,
    pub voice_offline_engine_mode: String,
    pub voice_provider: String,
    pub voice_hold_key: String,
    pub voice_hold_threshold_ms: i32,
    pub voice_mode_shortcut: String,
    pub voice_show_statusbar_mic: bool,
    pub voice_mic_device: String,
    pub voice_denoise_enabled: bool,
    pub voice_hotwords_enabled: bool,
    pub voice_keep_model_resident: bool,
    pub voice_punctuation_mode: String,
    pub voice_model_revision: i64,
    pub voice_online_provider: String,
    pub voice_online_api_key: String,
    pub voice_online_url: String,
    pub voice_online_model: String,
    pub voice_online_format: String,
    pub voice_online_json_body: String,
    pub voice_online_response_path: String,
    pub voice_online_prompt: String,
    pub voice_online_verified_sig: String,
    pub voice_polish_enabled: bool,
    pub voice_polish_provider: String,
    pub voice_polish_api_key: String,
    pub voice_polish_url: String,
    pub voice_polish_model: String,
    pub voice_polish_preset: String,
    pub voice_polish_custom_prompt: String,
}

impl Default for CoreInputSettings {
    fn default() -> Self {
        Self {
            schema: "zheguang_pinyin".into(),
            last_double_schema: "zheguang_flypy".into(),
            last_wubi_schema: "zheguang_wubi86".into(),
            wubi_auto_select: true,
            wubi_auto_clear: "max_length".into(),
            wubi_code_hint: true,
            wubi_user_dict: false,
            wubi_auto_encode: true,
            wubi_single_char_first: false,
            wubi_semicolon_select: false,
            correction: true,
            neighbor: true,
            transposition: true,
            extra: true,
            omission: true,
            correction_strength: "careful".into(),
            rare_chars: false,
            mixed_input: true,
            quick_phrase_typing: true,
            pangu_auto_space: false,
            full_pinyin_abbrev: true,
            double_pinyin_abbrev: false,
            capital_english_compose: true,
            chinese_punct: true,
            auto_pair: cfg!(any(windows, target_os = "macos")),
            show_pinyin: false,
            embed_preedit: false,
            switch_behavior: "clear".into(),
            traditional: false,
            emoji: true,
            full_shape: false,
            blocked_words: Vec::new(),
            delete_candidate_shortcut: "Ctrl+Delete".into(),
            traditional_shortcut: "none".into(),
            ascii_mode_shortcut: "Shift".into(),
            full_shape_shortcut: "none".into(),
            chinese_punct_shortcut: "Ctrl+Period".into(),
            page_prev_shortcuts: "Minus".into(),
            page_next_shortcuts: "Equal".into(),
            clipboard_shortcut: "Ctrl+Alt+V".into(),
            clipboard_history_enabled: true,
            clipboard_history_limit: 100,
            fuzzy_enabled: false,
            fuzzy_rules: BTreeSet::new(),
            grammar_model: "builtin".into(),
            grammar_model_revision: 0,
            sentence_guess: false,
            sentence_guess_model_revision: 0,
            guess_provider: "cpu".into(),
            page_size: 9,
            candidate_limit: 40,
            typing_today_enabled: true,
            typing_analysis_enabled: true,
            typing_words_enabled: true,
            device_name: String::new(),
            show_tray_icon: true,
            update_channel: "beta".into(),
            update_auto_check: true,
            voice_enabled: true,
            voice_engine_mode: "xasr_streaming".into(),
            voice_offline_engine_mode: String::new(),
            voice_provider: "cpu".into(),
            voice_hold_key: "Alt_R".into(),
            voice_hold_threshold_ms: 300,
            voice_mode_shortcut: "none".into(),
            voice_show_statusbar_mic: true,
            voice_mic_device: String::new(),
            voice_denoise_enabled: false,
            voice_hotwords_enabled: true,
            voice_keep_model_resident: true,
            voice_punctuation_mode: "auto".into(),
            voice_model_revision: 0,
            voice_online_provider: "openai".into(),
            voice_online_api_key: String::new(),
            voice_online_url: "https://api.openai.com/v1/audio/transcriptions".into(),
            voice_online_model: "gpt-4o-mini-transcribe".into(),
            voice_online_format: "multipart".into(),
            voice_online_json_body: String::new(),
            voice_online_response_path: "text".into(),
            voice_online_prompt: String::new(),
            voice_online_verified_sig: String::new(),
            voice_polish_enabled: false,
            voice_polish_provider: String::new(),
            voice_polish_api_key: String::new(),
            voice_polish_url: String::new(),
            voice_polish_model: String::new(),
            voice_polish_preset: "cleanup".into(),
            voice_polish_custom_prompt: String::new(),
        }
    }
}

impl CoreInputSettings {
    pub fn is_double_pinyin_schema(schema: &str) -> bool {
        matches!(
            schema,
            "zheguang_flypy" | "zheguang_ziranma" | "zheguang_microsoft"
        )
    }

    pub fn is_wubi_schema(schema: &str) -> bool {
        Self::is_pure_wubi_schema(schema) || Self::is_wubi_pinyin_schema(schema)
    }

    pub fn is_pure_wubi_schema(schema: &str) -> bool {
        schema == "zheguang_wubi86"
    }

    pub fn is_wubi_pinyin_schema(schema: &str) -> bool {
        schema == "zheguang_wubi86_pinyin"
    }

    pub fn active_pinyin_abbrev(&self) -> bool {
        if Self::is_double_pinyin_schema(&self.schema) {
            self.double_pinyin_abbrev
        } else {
            self.full_pinyin_abbrev
        }
    }

    pub fn toggle_active_pinyin_abbrev(&mut self) -> bool {
        if Self::is_double_pinyin_schema(&self.schema) {
            self.double_pinyin_abbrev = !self.double_pinyin_abbrev;
            self.double_pinyin_abbrev
        } else {
            self.full_pinyin_abbrev = !self.full_pinyin_abbrev;
            self.full_pinyin_abbrev
        }
    }
}

pub fn sanitize_device_name(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .map(|c| {
            if c == '\t' || c == '\r' || c == '\n' || c.is_control() {
                ' '
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.chars().count() > 48 {
        trimmed.chars().take(48).collect::<String>().trim().to_string()
    } else {
        trimmed.to_string()
    }
}

pub fn effective_device_name(core: &CoreInputSettings) -> String {
    let custom = sanitize_device_name(&core.device_name);
    if !custom.is_empty() {
        custom
    } else {
        crate::paths::default_hardware_device_name()
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct AppSettingsState {
    pub core: CoreInputSettings,
    pub skin: SkinConfig,
    pub extras: Vec<(String, String)>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncConfState {
    pub mode: String, // "cloud" | "webdav" | "none"
    pub auto_sync: bool,
    pub clipboard: bool,
    pub webdav_url: String,
    pub webdav_user: String,
    pub webdav_path: String,
    pub webdav_password: String,
    pub cloud_url: String,
    pub cloud_user: String,
    pub cloud_password: String,
    pub timeout_seconds: i32,
    pub cli_path: String,
    pub extras: Vec<(String, String)>,
}

impl Default for SyncConfState {
    fn default() -> Self {
        Self {
            mode: "none".into(),
            auto_sync: true,
            clipboard: false,
            webdav_url: String::new(),
            webdav_user: String::new(),
            webdav_path: DEFAULT_WEBDAV_PATH.into(),
            webdav_password: String::new(),
            cloud_url: DEFAULT_CLOUD_URL.into(),
            cloud_user: String::new(),
            cloud_password: String::new(),
            timeout_seconds: DEFAULT_SYNC_TIMEOUT_SEC,
            cli_path: DEFAULT_CLI_PATH.into(),
            extras: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QuickPhraseItem {
    pub label: String,
    pub content: String,
}

#[derive(Debug, Clone, Default)]
pub struct SyncStateSummary {
    pub has_state: bool,
    pub last_sync_at: String,
    pub last_result: String,
    pub last_device: String,
    pub last_clipboard_device: String,
    pub last_clipboard_at: String,
    pub mode: String,
}

#[derive(Debug, Clone, Default)]
pub struct UserDictSummary {
    pub manual_words: i32,
    pub learned_words: i32,
    pub extra_dict_files: i32,
    pub extra_dict_words: i32,
}

impl UserDictSummary {
    pub fn total_words(&self) -> i32 {
        self.manual_words + self.learned_words + self.extra_dict_words
    }
}

pub fn clamp_page_size(value: i32) -> i32 {
    if value <= 0 {
        1
    } else {
        value.clamp(1, 9)
    }
}

pub fn clamp_candidate_limit(value: i32) -> i32 {
    value.clamp(10, 200)
}

pub fn clamp_clipboard_history_limit(value: i32) -> i32 {
    if value <= 0 {
        100
    } else {
        value.clamp(20, 1000)
    }
}

pub fn normalize_blocked_words(raw: &[String]) -> Vec<String> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for item in raw {
        let w = item.trim();
        if w.is_empty() {
            continue;
        }
        if seen.insert(w.to_string()) {
            out.push(w.to_string());
        }
    }
    out
}

pub fn split_blocked_words(csv: &str) -> Vec<String> {
    let parts: Vec<String> = csv.split(',').map(|s| s.to_string()).collect();
    normalize_blocked_words(&parts)
}

pub fn format_skin_seed_hex(argb: u32) -> String {
    format!("0x{:08X}", (argb & 0x00FF_FFFF) | 0xFF00_0000)
}

fn parse_bool_loose(raw: &str, fallback: bool) -> bool {
    match raw.trim().to_ascii_lowercase().as_str() {
        "true" | "1" | "yes" | "on" => true,
        "false" | "0" | "no" | "off" => false,
        _ => fallback,
    }
}

fn bool_str(v: bool) -> &'static str {
    if v { "true" } else { "false" }
}

pub fn normalize_correction_strength(raw: &str) -> &'static str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "never" => "never",
        "careful" => "careful",
        "standard" => "standard",
        "eager" => "eager",
        _ => "careful",
    }
}

fn is_core_settings_key(key: &str) -> bool {
    matches!(
        key,
        "schema"
            | "last_double_schema"
            | "last_wubi_schema"
            | "wubi_auto_select"
            | "wubi_auto_clear"
            | "wubi_code_hint"
            | "wubi_user_dict"
            | "wubi_auto_encode"
            | "wubi_single_char_first"
            | "wubi_semicolon_select"
            | "correction"
            | "correction_neighbor"
            | "correction_transposition"
            | "correction_extra"
            | "correction_omission"
            | "correction_strength"
            | "rare_chars"
            | "mixed_input"
            | "quick_phrase_typing"
            | "pangu_auto_space"
            | "full_pinyin_abbrev"
            | "double_pinyin_abbrev"
            | "context_reorder"
            | "capital_english_compose"
            | "chinese_punct"
            | "auto_pair"
            | "show_pinyin"
            | "embed_preedit"
            | "switch_behavior"
            | "traditional"
            | "emoji"
            | "full_shape"
            | "blocked_words"
            | "delete_candidate_shortcut"
            | "traditional_shortcut"
            | "ascii_mode_shortcut"
            | "full_shape_shortcut"
            | "chinese_punct_shortcut"
            | "page_prev_shortcuts"
            | "page_next_shortcuts"
            | "clipboard_shortcut"
            | "clipboard_history_enabled"
            | "clipboard_history_limit"
            | "fuzzy_enabled"
            | "fuzzy_rules"
            | "grammar_model"
            | "grammar_model_revision"
            | "sentence_guess"
            | "sentence_guess_model_revision"
            | "guess_provider"
            | "page_size"
            | "candidate_limit"
            | "typing_today_enabled"
            | "typing_analysis_enabled"
            | "typing_words_enabled"
            | "device_name"
            | "show_tray_icon"
            | "update_channel"
            | "update_auto_check"
            | "voice_enabled"
            | "voice_engine_mode"
            | "voice_offline_engine_mode"
            | "voice_provider"
            | "voice_hold_key"
            | "voice_hold_threshold_ms"
            | "voice_mode_shortcut"
            | "voice_show_statusbar_mic"
            | "voice_mic_device"
            | "voice_denoise_enabled"
            | "voice_hotwords_enabled"
            | "voice_keep_model_resident"
            | "voice_punctuation_mode"
            | "voice_keep_punctuation"
            | "voice_model_revision"
            | "voice_online_provider"
            | "voice_online_api_key"
            | "voice_online_url"
            | "voice_online_model"
            | "voice_online_format"
            | "voice_online_json_body"
            | "voice_online_response_path"
            | "voice_online_prompt"
            | "voice_online_verified_sig"
            | "voice_polish_enabled"
            | "voice_polish_provider"
            | "voice_polish_api_key"
            | "voice_polish_url"
            | "voice_polish_model"
            | "voice_polish_preset"
            | "voice_polish_custom_prompt"
            | "skin_mode"
            | "skin_preset"
            | "skin_seed"
            | "skin_follow_accent"
            | "skin_first_pill_only"
            | "skin_package"
            | "skin_orientation"
            | "skin_window_mode"
            | "skin_font_ch"
            | "skin_font_en"
            | "skin_font_size"
            | "skin_scale_pct"
            | "skin_opacity_pct"
            | "skin_board_radius"
            | "skin_pill_radius"
            | "skin_border_width_x10"
            | "skin_candidate_gap"
            | "skin_number_format"
            | "skin_show_controls"
            | "skin_color_bg"
            | "skin_color_border"
            | "skin_color_pinyin"
            | "skin_color_first"
            | "skin_color_candidate"
            | "skin_color_number"
            | "skin_color_comment"
            | "skin_color_pill"
            | "skin_statusbar_mode"
            | "skin_statusbar_x"
            | "skin_statusbar_y"
            | "skin_statusbar_opacity_pct"
            | "skin_revision"
            | "linux_skin_enabled"
            | "linux_resolved_number_format"
    )
}

fn is_known_sync_key(key: &str) -> bool {
    matches!(
        key,
        "mode"
            | "auto"
            | "clipboard"
            | "webdav_url"
            | "webdav_user"
            | "webdav_path"
            | "webdav_password"
            | "cloud_url"
            | "cloud_user"
            | "cloud_password"
            | "timeout_seconds"
            | "cli_path"
    )
}

pub fn parse_app_settings_content(content: &str) -> AppSettingsState {
    let mut state = AppSettingsState::default();
    state.skin = parse_skin_config_content(content);
    if content.is_empty() {
        return state;
    }
    let mut has_voice_punctuation_mode = false;
    let mut legacy_voice_keep_punctuation: Option<bool> = None;
    for raw_line in content.split('\n') {
        let text = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
        if text.is_empty() || text.starts_with('#') {
            continue;
        }
        let Some((k, v)) = text.split_once('=') else {
            continue;
        };
        let key = k.trim();
        let value = v.trim();
        if key.is_empty() {
            continue;
        }
        match key {
            "schema" => {
                if matches!(
                    value,
                    "zheguang_pinyin"
                        | "zheguang_flypy"
                        | "zheguang_ziranma"
                        | "zheguang_microsoft"
                        | "zheguang_wubi86"
                        | "zheguang_wubi86_pinyin"
                ) {
                    state.core.schema = value.to_string();
                }
                if CoreInputSettings::is_double_pinyin_schema(value) {
                    state.core.last_double_schema = value.to_string();
                }
                if CoreInputSettings::is_wubi_schema(value) {
                    state.core.last_wubi_schema = value.to_string();
                }
            }
            "last_double_schema" => {
                if CoreInputSettings::is_double_pinyin_schema(value) {
                    state.core.last_double_schema = value.to_string();
                }
            }
            "last_wubi_schema" => {
                if CoreInputSettings::is_wubi_schema(value) {
                    state.core.last_wubi_schema = value.to_string();
                }
            }
            "wubi_auto_select" => {
                state.core.wubi_auto_select = parse_bool_loose(value, state.core.wubi_auto_select)
            }
            "wubi_auto_clear" => {
                state.core.wubi_auto_clear = normalize_wubi_auto_clear(value).to_string();
            }
            "wubi_code_hint" => {
                state.core.wubi_code_hint = parse_bool_loose(value, state.core.wubi_code_hint)
            }
            "wubi_user_dict" => {
                state.core.wubi_user_dict = parse_bool_loose(value, state.core.wubi_user_dict)
            }
            "wubi_auto_encode" => {
                state.core.wubi_auto_encode = parse_bool_loose(value, state.core.wubi_auto_encode)
            }
            "wubi_single_char_first" => {
                state.core.wubi_single_char_first =
                    parse_bool_loose(value, state.core.wubi_single_char_first)
            }
            "wubi_semicolon_select" => {
                state.core.wubi_semicolon_select =
                    parse_bool_loose(value, state.core.wubi_semicolon_select)
            }
            "correction" => state.core.correction = parse_bool_loose(value, state.core.correction),
            "correction_neighbor" => {
                state.core.neighbor = parse_bool_loose(value, state.core.neighbor)
            }
            "correction_transposition" => {
                state.core.transposition = parse_bool_loose(value, state.core.transposition)
            }
            "correction_extra" => state.core.extra = parse_bool_loose(value, state.core.extra),
            "correction_omission" => {
                state.core.omission = parse_bool_loose(value, state.core.omission)
            }
            "correction_strength" => {
                state.core.correction_strength =
                    normalize_correction_strength(value).to_string();
            }
            "rare_chars" => state.core.rare_chars = parse_bool_loose(value, state.core.rare_chars),
            "mixed_input" => {
                state.core.mixed_input = parse_bool_loose(value, state.core.mixed_input)
            }
            "quick_phrase_typing" => {
                state.core.quick_phrase_typing =
                    parse_bool_loose(value, state.core.quick_phrase_typing)
            }
            "pangu_auto_space" => {
                state.core.pangu_auto_space =
                    parse_bool_loose(value, state.core.pangu_auto_space)
            }
            "full_pinyin_abbrev" => {
                state.core.full_pinyin_abbrev =
                    parse_bool_loose(value, state.core.full_pinyin_abbrev)
            }
            "double_pinyin_abbrev" => {
                state.core.double_pinyin_abbrev =
                    parse_bool_loose(value, state.core.double_pinyin_abbrev)
            }
            "capital_english_compose" => {
                state.core.capital_english_compose =
                    parse_bool_loose(value, state.core.capital_english_compose)
            }
            "chinese_punct" => {
                state.core.chinese_punct = parse_bool_loose(value, state.core.chinese_punct)
            }
            "auto_pair" => state.core.auto_pair = parse_bool_loose(value, state.core.auto_pair),
            "show_pinyin" => {
                state.core.show_pinyin = parse_bool_loose(value, state.core.show_pinyin)
            }
            "embed_preedit" => {
                state.core.embed_preedit = parse_bool_loose(value, state.core.embed_preedit)
            }
            "switch_behavior" => {
                state.core.switch_behavior = normalize_switch_behavior(value).to_string();
            }
            "traditional" => {
                state.core.traditional = parse_bool_loose(value, state.core.traditional)
            }
            "emoji" => state.core.emoji = parse_bool_loose(value, state.core.emoji),
            "full_shape" => state.core.full_shape = parse_bool_loose(value, state.core.full_shape),
            "blocked_words" => state.core.blocked_words = split_blocked_words(value),
            "delete_candidate_shortcut" => {
                state.core.delete_candidate_shortcut = normalize_delete_candidate_shortcut(value);
            }
            "traditional_shortcut" => state.core.traditional_shortcut = normalize_shortcut(value),
            "ascii_mode_shortcut" => {
                state.core.ascii_mode_shortcut = normalize_ascii_mode_shortcut(value)
            }
            "full_shape_shortcut" => state.core.full_shape_shortcut = normalize_shortcut(value),
            "chinese_punct_shortcut" => {
                state.core.chinese_punct_shortcut = normalize_shortcut(value)
            }
            "page_prev_shortcuts" => {
                state.core.page_prev_shortcuts = normalize_paging_shortcut_list(value)
            }
            "page_next_shortcuts" => {
                state.core.page_next_shortcuts = normalize_paging_shortcut_list(value)
            }
            "clipboard_shortcut" => {
                state.core.clipboard_shortcut = normalize_shortcut(value)
            }
            "clipboard_history_enabled" => {
                state.core.clipboard_history_enabled =
                    parse_bool_loose(value, state.core.clipboard_history_enabled)
            }
            "clipboard_history_limit" => {
                state.core.clipboard_history_limit =
                    clamp_clipboard_history_limit(value.parse().unwrap_or(100))
            }
            "fuzzy_enabled" => {
                state.core.fuzzy_enabled = parse_bool_loose(value, state.core.fuzzy_enabled)
            }
            "fuzzy_rules" => {
                let raw: BTreeSet<String> = value
                    .split(',')
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty())
                    .collect();
                state.core.fuzzy_rules = normalize_fuzzy_ids(&raw);
            }
            "grammar_model" => {
                state.core.grammar_model = normalize_grammar_model_id(value).to_string();
            }
            "grammar_model_revision" => {
                state.core.grammar_model_revision = value.parse().unwrap_or(0);
            }
            "sentence_guess" => {
                state.core.sentence_guess = parse_bool_loose(value, state.core.sentence_guess);
            }
            "sentence_guess_model_revision" => {
                state.core.sentence_guess_model_revision = value.parse().unwrap_or(0);
            }
            "guess_provider" => {
                state.core.guess_provider = normalize_accelerator_provider(value).to_string();
            }
            "page_size" => state.core.page_size = clamp_page_size(value.parse().unwrap_or(0)),
            "candidate_limit" => {
                state.core.candidate_limit = clamp_candidate_limit(value.parse().unwrap_or(0))
            }
            "typing_today_enabled" => {
                state.core.typing_today_enabled =
                    parse_bool_loose(value, state.core.typing_today_enabled)
            }
            "typing_analysis_enabled" => {
                state.core.typing_analysis_enabled =
                    parse_bool_loose(value, state.core.typing_analysis_enabled)
            }
            "typing_words_enabled" => {
                state.core.typing_words_enabled =
                    parse_bool_loose(value, state.core.typing_words_enabled)
            }
            "device_name" => {
                state.core.device_name = sanitize_device_name(value);
            }
            "show_tray_icon" => {
                state.core.show_tray_icon =
                    parse_bool_loose(value, state.core.show_tray_icon)
            }
            "update_channel" => {
                // Currently Windows only exposes the beta channel.
                let normalized = value.trim().to_ascii_lowercase();
                state.core.update_channel = if normalized == "beta" {
                    "beta".to_string()
                } else {
                    "beta".to_string()
                };
            }
            "update_auto_check" => {
                state.core.update_auto_check =
                    parse_bool_loose(value, state.core.update_auto_check)
            }
            "voice_enabled" => {
                state.core.voice_enabled = parse_bool_loose(value, state.core.voice_enabled)
            }
            "voice_engine_mode" => {
                state.core.voice_engine_mode = normalize_voice_engine_mode(value).to_string();
            }
            "voice_offline_engine_mode" => {
                state.core.voice_offline_engine_mode =
                    normalize_voice_offline_engine_mode(value).to_string();
            }
            "voice_provider" => {
                state.core.voice_provider = normalize_voice_provider(value).to_string();
            }
            "voice_hold_key" => {
                state.core.voice_hold_key = normalize_voice_hold_key(value);
            }
            "voice_hold_threshold_ms" => {
                state.core.voice_hold_threshold_ms =
                    clamp_voice_hold_threshold_ms(value.parse().unwrap_or(300));
            }
            "voice_mode_shortcut" => {
                state.core.voice_mode_shortcut = normalize_shortcut(value);
            }
            "voice_show_statusbar_mic" => {
                state.core.voice_show_statusbar_mic =
                    parse_bool_loose(value, state.core.voice_show_statusbar_mic)
            }
            "voice_mic_device" => {
                state.core.voice_mic_device = value.to_string();
            }
            "voice_denoise_enabled" => {
                state.core.voice_denoise_enabled =
                    parse_bool_loose(value, state.core.voice_denoise_enabled)
            }
            "voice_hotwords_enabled" => {
                state.core.voice_hotwords_enabled =
                    parse_bool_loose(value, state.core.voice_hotwords_enabled)
            }
            "voice_keep_model_resident" => {
                state.core.voice_keep_model_resident =
                    parse_bool_loose(value, state.core.voice_keep_model_resident)
            }
            "voice_punctuation_mode" => {
                state.core.voice_punctuation_mode =
                    normalize_voice_punctuation_mode(value).to_string();
                has_voice_punctuation_mode = true;
            }
            "voice_keep_punctuation" => {
                legacy_voice_keep_punctuation = Some(parse_bool_loose(value, true));
            }
            "voice_model_revision" => {
                state.core.voice_model_revision = value.parse().unwrap_or(0);
            }
            "voice_online_provider" => {
                let p = value.trim().to_ascii_lowercase();
                state.core.voice_online_provider = if p.is_empty() { "openai".into() } else { p };
            }
            "voice_online_api_key" => {
                state.core.voice_online_api_key = value.to_string();
            }
            "voice_online_url" => {
                state.core.voice_online_url = value.to_string();
            }
            "voice_online_model" => {
                state.core.voice_online_model = value.to_string();
            }
            "voice_online_format" => {
                state.core.voice_online_format = normalize_voice_online_format(value).to_string();
            }
            "voice_online_json_body" => {
                state.core.voice_online_json_body = unescape_conf_line(value);
            }
            "voice_online_response_path" => {
                state.core.voice_online_response_path = value.to_string();
            }
            "voice_online_prompt" => {
                state.core.voice_online_prompt = unescape_conf_line(value);
            }
            "voice_online_verified_sig" => {
                state.core.voice_online_verified_sig = value.to_string();
            }
            "voice_polish_enabled" => {
                state.core.voice_polish_enabled =
                    parse_bool_loose(value, state.core.voice_polish_enabled);
            }
            "voice_polish_provider" => {
                state.core.voice_polish_provider = value.trim().to_ascii_lowercase();
            }
            "voice_polish_api_key" => {
                state.core.voice_polish_api_key = value.to_string();
            }
            "voice_polish_url" => {
                state.core.voice_polish_url = value.to_string();
            }
            "voice_polish_model" => {
                state.core.voice_polish_model = value.to_string();
            }
            "voice_polish_preset" => {
                state.core.voice_polish_preset = normalize_voice_polish_preset(value).to_string();
            }
            "voice_polish_custom_prompt" => {
                state.core.voice_polish_custom_prompt = unescape_conf_line(value);
            }
            _ if !is_core_settings_key(&key.to_ascii_lowercase()) => {
                if let Some(entry) = state.extras.iter_mut().find(|(ek, _)| ek == key) {
                    entry.1 = value.to_string();
                } else {
                    state.extras.push((key.to_string(), value.to_string()));
                }
            }
            _ => {}
        }
    }
    if !has_voice_punctuation_mode {
        if let Some(keep) = legacy_voice_keep_punctuation {
            state.core.voice_punctuation_mode = if keep { "auto" } else { "space" }.to_string();
        }
    }
    if CoreInputSettings::is_double_pinyin_schema(&state.core.schema) {
        state.core.last_double_schema = state.core.schema.clone();
    }
    if CoreInputSettings::is_wubi_schema(&state.core.schema) {
        state.core.last_wubi_schema = state.core.schema.clone();
    }
    state
}

pub fn serialize_app_settings(input: &AppSettingsState) -> String {
    let mut state = input.clone();
    state.core.page_size = clamp_page_size(state.core.page_size);
    state.core.candidate_limit = clamp_candidate_limit(state.core.candidate_limit);
    state.core.clipboard_history_limit =
        clamp_clipboard_history_limit(state.core.clipboard_history_limit);
    state.core.blocked_words = normalize_blocked_words(&state.core.blocked_words);
    state.core.fuzzy_rules = normalize_fuzzy_ids(&state.core.fuzzy_rules);
    if CoreInputSettings::is_double_pinyin_schema(&state.core.schema) {
        state.core.last_double_schema = state.core.schema.clone();
    }
    if CoreInputSettings::is_wubi_schema(&state.core.schema) {
        state.core.last_wubi_schema = state.core.schema.clone();
    } else if !CoreInputSettings::is_wubi_schema(&state.core.last_wubi_schema) {
        state.core.last_wubi_schema = "zheguang_wubi86".into();
    }
    state.core.wubi_auto_clear = normalize_wubi_auto_clear(&state.core.wubi_auto_clear).to_string();

    let mut out = String::new();
    out.push_str(&format!("schema={}\n", state.core.schema));
    out.push_str(&format!("last_double_schema={}\n", state.core.last_double_schema));
    out.push_str(&format!("last_wubi_schema={}\n", state.core.last_wubi_schema));
    out.push_str(&format!(
        "wubi_auto_select={}\n",
        bool_str(state.core.wubi_auto_select)
    ));
    out.push_str(&format!(
        "wubi_auto_clear={}\n",
        state.core.wubi_auto_clear
    ));
    out.push_str(&format!(
        "wubi_code_hint={}\n",
        bool_str(state.core.wubi_code_hint)
    ));
    out.push_str(&format!(
        "wubi_user_dict={}\n",
        bool_str(state.core.wubi_user_dict)
    ));
    out.push_str(&format!(
        "wubi_auto_encode={}\n",
        bool_str(state.core.wubi_auto_encode)
    ));
    out.push_str(&format!(
        "wubi_single_char_first={}\n",
        bool_str(state.core.wubi_single_char_first)
    ));
    out.push_str(&format!(
        "wubi_semicolon_select={}\n",
        bool_str(state.core.wubi_semicolon_select)
    ));
    out.push_str(&format!("correction={}\n", bool_str(state.core.correction)));
    out.push_str(&format!("correction_neighbor={}\n", bool_str(state.core.neighbor)));
    out.push_str(&format!(
        "correction_transposition={}\n",
        bool_str(state.core.transposition)
    ));
    out.push_str(&format!("correction_extra={}\n", bool_str(state.core.extra)));
    out.push_str(&format!("correction_omission={}\n", bool_str(state.core.omission)));
    out.push_str(&format!(
        "correction_strength={}\n",
        normalize_correction_strength(&state.core.correction_strength)
    ));
    out.push_str(&format!("rare_chars={}\n", bool_str(state.core.rare_chars)));
    out.push_str(&format!("mixed_input={}\n", bool_str(state.core.mixed_input)));
    out.push_str(&format!(
        "quick_phrase_typing={}\n",
        bool_str(state.core.quick_phrase_typing)
    ));
    out.push_str(&format!(
        "pangu_auto_space={}\n",
        bool_str(state.core.pangu_auto_space)
    ));
    out.push_str(&format!(
        "full_pinyin_abbrev={}\n",
        bool_str(state.core.full_pinyin_abbrev)
    ));
    out.push_str(&format!(
        "double_pinyin_abbrev={}\n",
        bool_str(state.core.double_pinyin_abbrev)
    ));
    out.push_str(&format!(
        "capital_english_compose={}\n",
        bool_str(state.core.capital_english_compose)
    ));
    out.push_str(&format!("chinese_punct={}\n", bool_str(state.core.chinese_punct)));
    out.push_str(&format!("auto_pair={}\n", bool_str(state.core.auto_pair)));
    out.push_str(&format!("show_pinyin={}\n", bool_str(state.core.show_pinyin)));
    out.push_str(&format!("embed_preedit={}\n", bool_str(state.core.embed_preedit)));
    out.push_str(&format!(
        "switch_behavior={}\n",
        normalize_switch_behavior(&state.core.switch_behavior)
    ));
    out.push_str(&format!("traditional={}\n", bool_str(state.core.traditional)));
    out.push_str(&format!("emoji={}\n", bool_str(state.core.emoji)));
    out.push_str(&format!("full_shape={}\n", bool_str(state.core.full_shape)));
    out.push_str(&format!("blocked_words={}\n", state.core.blocked_words.join(",")));
    out.push_str(&format!(
        "delete_candidate_shortcut={}\n",
        normalize_delete_candidate_shortcut(&state.core.delete_candidate_shortcut)
    ));
    out.push_str(&format!(
        "traditional_shortcut={}\n",
        normalize_shortcut(&state.core.traditional_shortcut)
    ));
    out.push_str(&format!(
        "ascii_mode_shortcut={}\n",
        normalize_ascii_mode_shortcut(&state.core.ascii_mode_shortcut)
    ));
    out.push_str(&format!(
        "full_shape_shortcut={}\n",
        normalize_shortcut(&state.core.full_shape_shortcut)
    ));
    out.push_str(&format!(
        "chinese_punct_shortcut={}\n",
        normalize_shortcut(&state.core.chinese_punct_shortcut)
    ));
    out.push_str(&format!(
        "page_prev_shortcuts={}\n",
        normalize_paging_shortcut_list(&state.core.page_prev_shortcuts)
    ));
    out.push_str(&format!(
        "page_next_shortcuts={}\n",
        normalize_paging_shortcut_list(&state.core.page_next_shortcuts)
    ));
    out.push_str(&format!(
        "clipboard_shortcut={}\n",
        normalize_shortcut(&state.core.clipboard_shortcut)
    ));
    out.push_str(&format!(
        "clipboard_history_enabled={}\n",
        bool_str(state.core.clipboard_history_enabled)
    ));
    out.push_str(&format!(
        "clipboard_history_limit={}\n",
        state.core.clipboard_history_limit
    ));
    out.push_str(&format!("fuzzy_enabled={}\n", bool_str(state.core.fuzzy_enabled)));
    out.push_str(&format!("fuzzy_rules={}\n", ordered_fuzzy_csv(&state.core.fuzzy_rules)));
    out.push_str(&format!(
        "grammar_model={}\n",
        normalize_grammar_model_id(&state.core.grammar_model)
    ));
    out.push_str(&format!(
        "grammar_model_revision={}\n",
        state.core.grammar_model_revision
    ));
    out.push_str(&format!(
        "sentence_guess={}\n",
        bool_str(state.core.sentence_guess)
    ));
    out.push_str(&format!(
        "sentence_guess_model_revision={}\n",
        state.core.sentence_guess_model_revision
    ));
    out.push_str(&format!(
        "guess_provider={}\n",
        normalize_accelerator_provider(&state.core.guess_provider)
    ));
    out.push_str(&format!("page_size={}\n", state.core.page_size));
    out.push_str(&format!("candidate_limit={}\n", state.core.candidate_limit));
    out.push_str(&format!(
        "typing_today_enabled={}\n",
        bool_str(state.core.typing_today_enabled)
    ));
    out.push_str(&format!(
        "typing_analysis_enabled={}\n",
        bool_str(state.core.typing_analysis_enabled)
    ));
    out.push_str(&format!(
        "typing_words_enabled={}\n",
        bool_str(state.core.typing_words_enabled)
    ));
    out.push_str(&format!(
        "device_name={}\n",
        sanitize_device_name(&state.core.device_name)
    ));
    out.push_str(&format!(
        "show_tray_icon={}\n",
        bool_str(state.core.show_tray_icon)
    ));
    out.push_str(&format!(
        "update_channel={}\n",
        if state.core.update_channel == "beta" {
            "beta"
        } else {
            "beta"
        }
    ));
    out.push_str(&format!(
        "update_auto_check={}\n",
        bool_str(state.core.update_auto_check)
    ));
    out.push_str(&format!("voice_enabled={}\n", bool_str(state.core.voice_enabled)));
    out.push_str(&format!(
        "voice_engine_mode={}\n",
        normalize_voice_engine_mode(&state.core.voice_engine_mode)
    ));
    let offline_mode = normalize_voice_offline_engine_mode(&state.core.voice_offline_engine_mode);
    if !offline_mode.is_empty() {
        out.push_str(&format!("voice_offline_engine_mode={offline_mode}\n"));
    }
    out.push_str(&format!(
        "voice_provider={}\n",
        normalize_voice_provider(&state.core.voice_provider)
    ));
    out.push_str(&format!(
        "voice_hold_key={}\n",
        normalize_voice_hold_key(&state.core.voice_hold_key)
    ));
    out.push_str(&format!(
        "voice_hold_threshold_ms={}\n",
        clamp_voice_hold_threshold_ms(state.core.voice_hold_threshold_ms)
    ));
    out.push_str(&format!(
        "voice_mode_shortcut={}\n",
        normalize_shortcut(&state.core.voice_mode_shortcut)
    ));
    out.push_str(&format!(
        "voice_show_statusbar_mic={}\n",
        bool_str(state.core.voice_show_statusbar_mic)
    ));
    if !state.core.voice_mic_device.trim().is_empty() {
        out.push_str(&format!("voice_mic_device={}\n", state.core.voice_mic_device.trim()));
    }
    out.push_str(&format!(
        "voice_denoise_enabled={}\n",
        bool_str(state.core.voice_denoise_enabled)
    ));
    out.push_str(&format!(
        "voice_hotwords_enabled={}\n",
        bool_str(state.core.voice_hotwords_enabled)
    ));
    out.push_str(&format!(
        "voice_keep_model_resident={}\n",
        bool_str(state.core.voice_keep_model_resident)
    ));
    let punct_mode = normalize_voice_punctuation_mode(&state.core.voice_punctuation_mode);
    out.push_str(&format!("voice_punctuation_mode={punct_mode}\n"));
    out.push_str(&format!(
        "voice_keep_punctuation={}\n",
        bool_str(voice_punctuation_legacy_keep(punct_mode))
    ));
    out.push_str(&format!(
        "voice_model_revision={}\n",
        state.core.voice_model_revision
    ));
    let online_provider = state.core.voice_online_provider.trim().to_ascii_lowercase();
    out.push_str(&format!(
        "voice_online_provider={}\n",
        if online_provider.is_empty() { "openai" } else { &online_provider }
    ));
    if !state.core.voice_online_api_key.is_empty() {
        out.push_str(&format!("voice_online_api_key={}\n", state.core.voice_online_api_key));
    }
    out.push_str(&format!("voice_online_url={}\n", state.core.voice_online_url));
    if !state.core.voice_online_model.is_empty() {
        out.push_str(&format!("voice_online_model={}\n", state.core.voice_online_model));
    }
    out.push_str(&format!(
        "voice_online_format={}\n",
        normalize_voice_online_format(&state.core.voice_online_format)
    ));
    if !state.core.voice_online_json_body.is_empty() {
        out.push_str(&format!(
            "voice_online_json_body={}\n",
            escape_conf_line(&state.core.voice_online_json_body)
        ));
    }
    out.push_str(&format!(
        "voice_online_response_path={}\n",
        state.core.voice_online_response_path
    ));
    if !state.core.voice_online_prompt.is_empty() {
        out.push_str(&format!(
            "voice_online_prompt={}\n",
            escape_conf_line(&state.core.voice_online_prompt)
        ));
    }
    if !state.core.voice_online_verified_sig.is_empty() {
        out.push_str(&format!(
            "voice_online_verified_sig={}\n",
            state.core.voice_online_verified_sig
        ));
    }
    out.push_str(&format!(
        "voice_polish_enabled={}\n",
        bool_str(state.core.voice_polish_enabled)
    ));
    let polish_provider = state.core.voice_polish_provider.trim().to_ascii_lowercase();
    if !polish_provider.is_empty() {
        out.push_str(&format!("voice_polish_provider={polish_provider}\n"));
    }
    if !state.core.voice_polish_api_key.is_empty() {
        out.push_str(&format!(
            "voice_polish_api_key={}\n",
            state.core.voice_polish_api_key
        ));
    }
    if !state.core.voice_polish_url.is_empty() {
        out.push_str(&format!("voice_polish_url={}\n", state.core.voice_polish_url));
    }
    if !state.core.voice_polish_model.is_empty() {
        out.push_str(&format!(
            "voice_polish_model={}\n",
            state.core.voice_polish_model
        ));
    }
    out.push_str(&format!(
        "voice_polish_preset={}\n",
        normalize_voice_polish_preset(&state.core.voice_polish_preset)
    ));
    if !state.core.voice_polish_custom_prompt.is_empty() {
        out.push_str(&format!(
            "voice_polish_custom_prompt={}\n",
            escape_conf_line(&state.core.voice_polish_custom_prompt)
        ));
    }
    out.push_str(&format!("skin_mode={}\n", normalize_skin_mode(&state.skin.mode)));
    out.push_str(&format!(
        "skin_preset={}\n",
        normalize_skin_preset(&state.skin.preset)
    ));
    out.push_str(&format!("skin_seed={}\n", format_skin_seed_hex(state.skin.seed)));
    out.push_str(&format!(
        "skin_follow_accent={}\n",
        bool_str(state.skin.follow_accent)
    ));
    out.push_str(&format!(
        "skin_first_pill_only={}\n",
        bool_str(state.skin.first_pill_only)
    ));
    out.push_str(&format!("skin_package={}\n", state.skin.package.trim()));
    out.push_str(&format!(
        "skin_orientation={}\n",
        normalize_orientation(&state.skin.orientation)
    ));
    out.push_str(&format!(
        "skin_window_mode={}\n",
        normalize_window_mode(&state.skin.window_mode)
    ));
    if !state.skin.font_ch.trim().is_empty() {
        out.push_str(&format!("skin_font_ch={}\n", state.skin.font_ch.trim()));
    }
    if !state.skin.font_en.trim().is_empty() {
        out.push_str(&format!("skin_font_en={}\n", state.skin.font_en.trim()));
    }
    if state.skin.font_size > 0 {
        out.push_str(&format!(
            "skin_font_size={}\n",
            state.skin.font_size.clamp(10, 36)
        ));
    }
    if state.skin.scale_pct != 100 {
        out.push_str(&format!(
            "skin_scale_pct={}\n",
            state.skin.scale_pct.clamp(50, 150)
        ));
    }
    if state.skin.opacity_pct != 100 {
        out.push_str(&format!(
            "skin_opacity_pct={}\n",
            state.skin.opacity_pct.clamp(40, 100)
        ));
    }
    if state.skin.board_radius >= 0 {
        out.push_str(&format!(
            "skin_board_radius={}\n",
            state.skin.board_radius.clamp(0, 28)
        ));
    }
    if state.skin.pill_radius >= 0 {
        out.push_str(&format!(
            "skin_pill_radius={}\n",
            state.skin.pill_radius.clamp(0, 20)
        ));
    }
    if state.skin.border_width_x10 >= 0 {
        out.push_str(&format!(
            "skin_border_width_x10={}\n",
            state.skin.border_width_x10.clamp(0, 40)
        ));
    }
    if state.skin.candidate_gap >= 0 {
        out.push_str(&format!(
            "skin_candidate_gap={}\n",
            state.skin.candidate_gap.clamp(0, 32)
        ));
    }
    let nf = normalize_number_format(&state.skin.number_format);
    if nf != "auto" {
        out.push_str(&format!("skin_number_format={nf}\n"));
    }
    let sc = normalize_show_controls(&state.skin.show_controls);
    if sc != "auto" {
        out.push_str(&format!("skin_show_controls={sc}\n"));
    }
    for (k, v) in [
        ("skin_color_bg", state.skin.color_bg),
        ("skin_color_border", state.skin.color_border),
        ("skin_color_pinyin", state.skin.color_pinyin),
        ("skin_color_first", state.skin.color_first),
        ("skin_color_candidate", state.skin.color_candidate),
        ("skin_color_number", state.skin.color_number),
        ("skin_color_comment", state.skin.color_comment),
        ("skin_color_pill", state.skin.color_pill),
    ] {
        if v != 0 {
            out.push_str(&format!("{k}={}\n", format_optional_argb(v)));
        }
    }
    out.push_str(&format!(
        "skin_statusbar_mode={}\n",
        normalize_statusbar_mode(&state.skin.statusbar_mode)
    ));
    if state.skin.has_saved_statusbar_pos() {
        out.push_str(&format!("skin_statusbar_x={}\n", state.skin.statusbar_x));
        out.push_str(&format!("skin_statusbar_y={}\n", state.skin.statusbar_y));
    }
    if state.skin.statusbar_opacity_pct != 100 {
        out.push_str(&format!(
            "skin_statusbar_opacity_pct={}\n",
            state.skin.statusbar_opacity_pct.clamp(50, 100)
        ));
    }
    if state.skin.revision > 0 {
        out.push_str(&format!("skin_revision={}\n", state.skin.revision));
    }
    out.push_str(&format!(
        "linux_skin_enabled={}\n",
        bool_str(state.skin.linux_enabled)
    ));
    let resolved_nf = normalize_number_format(&state.skin.linux_resolved_number_format);
    if resolved_nf != "auto" {
        out.push_str(&format!("linux_resolved_number_format={resolved_nf}\n"));
    }

    for (k, v) in &state.extras {
        if !k.is_empty() {
            out.push_str(&format!("{k}={v}\n"));
        }
    }
    out
}

pub fn load_app_settings_from_file(path: &Path) -> AppSettingsState {
    parse_app_settings_content(&read_text_file(path))
}

pub fn save_app_settings_to_file(path: &Path, state: &AppSettingsState) -> bool {
    write_file_atomically(path, &serialize_app_settings(state))
}

pub fn normalize_sync_mode(raw: &str) -> String {
    let m = raw.trim().to_ascii_lowercase();
    if m == "cloud" || m == "webdav" {
        m
    } else {
        "none".to_string()
    }
}

pub fn is_cloud_logged_in(cfg: &SyncConfState) -> bool {
    !cfg.cloud_url.trim().is_empty()
        && !cfg.cloud_user.trim().is_empty()
        && !cfg.cloud_password.is_empty()
}

pub fn parse_sync_conf_content(content: &str) -> SyncConfState {
    let mut cfg = SyncConfState::default();
    if content.is_empty() {
        return cfg;
    }
    for raw_line in content.split('\n') {
        let text = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
        if text.is_empty() || text.starts_with('#') {
            continue;
        }
        let Some((k, v)) = text.split_once('=') else {
            continue;
        };
        let key = k.trim();
        let val = v.trim();
        match key {
            "mode" => cfg.mode = normalize_sync_mode(val),
            "auto" => cfg.auto_sync = parse_bool_loose(val, cfg.auto_sync),
            "clipboard" => cfg.clipboard = parse_bool_loose(val, cfg.clipboard),
            "webdav_url" => cfg.webdav_url = val.to_string(),
            "webdav_user" => cfg.webdav_user = val.to_string(),
            "webdav_path" => {
                cfg.webdav_path = if val.is_empty() {
                    DEFAULT_WEBDAV_PATH.into()
                } else {
                    val.to_string()
                }
            }
            "webdav_password" => cfg.webdav_password = val.to_string(),
            "cloud_url" => {
                cfg.cloud_url = if val.is_empty() {
                    DEFAULT_CLOUD_URL.into()
                } else {
                    val.to_string()
                }
            }
            "cloud_user" => cfg.cloud_user = val.to_string(),
            "cloud_password" => cfg.cloud_password = val.to_string(),
            "timeout_seconds" => {
                if let Ok(t) = val.parse::<i32>() {
                    if t > 0 {
                        cfg.timeout_seconds = t;
                    }
                }
            }
            "cli_path" => {
                if !val.is_empty() {
                    cfg.cli_path = val.to_string();
                }
            }
            _ if !key.is_empty() && !is_known_sync_key(key) => {
                cfg.extras.push((key.to_string(), val.to_string()));
            }
            _ => {}
        }
    }
    cfg
}

pub fn serialize_sync_conf(cfg: &SyncConfState) -> String {
    let mut out = String::new();
    out.push_str("# 晢珖桌面端同步配置\n");
    out.push_str(&format!("mode={}\n", normalize_sync_mode(&cfg.mode)));
    out.push_str(&format!("auto={}\n", bool_str(cfg.auto_sync)));
    out.push_str(&format!("clipboard={}\n", bool_str(cfg.clipboard)));
    out.push_str(&format!("webdav_url={}\n", cfg.webdav_url));
    out.push_str(&format!("webdav_user={}\n", cfg.webdav_user));
    out.push_str(&format!(
        "webdav_path={}\n",
        if cfg.webdav_path.is_empty() {
            DEFAULT_WEBDAV_PATH
        } else {
            &cfg.webdav_path
        }
    ));
    out.push_str(&format!("webdav_password={}\n", cfg.webdav_password));
    out.push_str(&format!(
        "cloud_url={}\n",
        if cfg.cloud_url.is_empty() {
            DEFAULT_CLOUD_URL
        } else {
            &cfg.cloud_url
        }
    ));
    out.push_str(&format!("cloud_user={}\n", cfg.cloud_user));
    out.push_str(&format!("cloud_password={}\n", cfg.cloud_password));
    out.push_str(&format!(
        "timeout_seconds={}\n",
        if cfg.timeout_seconds > 0 {
            cfg.timeout_seconds
        } else {
            DEFAULT_SYNC_TIMEOUT_SEC
        }
    ));
    out.push_str(&format!(
        "cli_path={}\n",
        if cfg.cli_path.is_empty() {
            DEFAULT_CLI_PATH
        } else {
            &cfg.cli_path
        }
    ));
    for (k, v) in &cfg.extras {
        if !k.is_empty() {
            out.push_str(&format!("{k}={v}\n"));
        }
    }
    out
}

pub fn prepare_sync_conf_for_sync_now(cfg: &mut SyncConfState, resolved_cli_path: &str) {
    cfg.mode = normalize_sync_mode(&cfg.mode);
    if cfg.mode == "none" {
        if !cfg.cloud_user.trim().is_empty() || !cfg.cloud_password.trim().is_empty() {
            cfg.mode = "cloud".into();
        } else if !cfg.webdav_url.trim().is_empty() && !cfg.webdav_user.trim().is_empty() {
            cfg.mode = "webdav".into();
        }
    }
    if is_default_cli_placeholder(&cfg.cli_path) && !resolved_cli_path.is_empty() {
        cfg.cli_path = resolved_cli_path.to_string();
    }
}

pub fn load_sync_conf_from_file(path: &Path) -> SyncConfState {
    parse_sync_conf_content(&read_text_file(path))
}

pub fn save_sync_conf_to_file(path: &Path, cfg: &SyncConfState) -> bool {
    write_file_atomically(path, &serialize_sync_conf(cfg))
}

pub fn clean_phrase_label(value: &str) -> String {
    value
        .replace("\r\n", " ")
        .replace(['\n', '\r', '\t'], " ")
        .trim()
        .to_string()
}

pub fn clean_phrase_content(value: &str) -> String {
    value
        .replace("\r\n", "\n")
        .replace('\r', "\n")
        .trim()
        .to_string()
}

fn escape_phrase_field(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for ch in value.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\t' => out.push_str("\\t"),
            other => out.push(other),
        }
    }
    out
}

fn unescape_phrase_field(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    let mut chars = value.chars();
    while let Some(ch) = chars.next() {
        if ch == '\\' {
            match chars.next() {
                Some('n') => out.push('\n'),
                Some('t') => out.push('\t'),
                Some('\\') => out.push('\\'),
                Some(other) => out.push(other),
                None => out.push('\\'),
            }
        } else {
            out.push(ch);
        }
    }
    out
}

pub fn parse_phrases_tsv(content: &str) -> Vec<QuickPhraseItem> {
    let mut items = Vec::new();
    if content.is_empty() {
        return items;
    }
    for raw_line in content.split('\n') {
        let line = raw_line.strip_suffix('\r').unwrap_or(raw_line);
        if line.is_empty() {
            continue;
        }
        match line.split_once('\t') {
            None => {
                // 老格式单列：整行视作内容（对齐安卓 QuickPhrases.decode 与 desktop-sync-rs）
                let text = unescape_phrase_field(line);
                if !text.is_empty() {
                    items.push(QuickPhraseItem {
                        label: String::new(),
                        content: text,
                    });
                }
            }
            Some((lhs, rhs)) => {
                let label = unescape_phrase_field(lhs);
                let content = unescape_phrase_field(rhs);
                if content.is_empty() {
                    continue;
                }
                items.push(QuickPhraseItem { label, content });
            }
        }
    }
    items
}

pub fn serialize_phrases_tsv(items: &[QuickPhraseItem]) -> String {
    let mut out = String::new();
    for item in items {
        let content = clean_phrase_content(&item.content);
        if content.is_empty() {
            continue;
        }
        let label = clean_phrase_label(&item.label);
        out.push_str(&format!(
            "{}\t{}\n",
            escape_phrase_field(&label),
            escape_phrase_field(&content)
        ));
    }
    out
}

pub fn load_phrases_from_file(path: &Path) -> Vec<QuickPhraseItem> {
    parse_phrases_tsv(&read_text_file(path))
}

pub fn save_phrases_to_file(path: &Path, items: &[QuickPhraseItem]) -> bool {
    write_file_atomically(path, &serialize_phrases_tsv(items))
}

pub fn write_empty_quick_phrase_table(table_path: &Path) -> bool {
    let db_name = table_path
        .file_stem()
        .and_then(|s| s.to_str())
        .filter(|s| !s.is_empty())
        .unwrap_or("quick_phrase");
    write_file_atomically(
        table_path,
        &format!("# Rime table\n#@db_name\t{}\n", db_name),
    )
}

fn format_epoch_millis_local(millis: i64) -> String {
    if millis <= 0 {
        return String::new();
    }
    let secs = millis / 1000;
    match Local.timestamp_opt(secs, 0).single() {
        Some(dt) => dt.format("%Y-%m-%d %H:%M").to_string(),
        None => String::new(),
    }
}

pub fn load_sync_state_summary(state_file_path: &Path) -> SyncStateSummary {
    let mut summary = SyncStateSummary::default();
    let content = read_text_file(state_file_path);
    if content.is_empty() {
        return summary;
    }
    for raw_line in content.split('\n') {
        let text = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
        if text.is_empty() || text.starts_with('#') {
            continue;
        }
        let Some((k, v)) = text.split_once('=') else {
            continue;
        };
        let key = k.trim();
        let val = v.trim();
        match key {
            "lastAt" => {
                if let Ok(ms) = val.parse::<i64>() {
                    if ms > 0 {
                        summary.last_sync_at = format_epoch_millis_local(ms);
                    }
                }
            }
            "lastSyncAt" | "last_sync_at" | "timestamp" => summary.last_sync_at = val.to_string(),
            "lastResult" | "result" | "status" => summary.last_result = val.to_string(),
            "lastDevice" | "last_device" => summary.last_device = val.to_string(),
            "mode" => summary.mode = val.to_string(),
            _ => {}
        }
    }
    if let Some(parent) = state_file_path.parent() {
        let clip_file = parent.join("clipboard.properties");
        let clip_content = read_text_file(&clip_file);
        for raw_line in clip_content.split('\n') {
            let text = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
            if text.is_empty() || text.starts_with('#') {
                continue;
            }
            let Some((k, v)) = text.split_once('=') else {
                continue;
            };
            match k.trim() {
                "last_cloud_device" => summary.last_clipboard_device = v.trim().to_string(),
                "last_cloud_time" => {
                    if let Ok(ms) = v.trim().parse::<i64>() {
                        if ms > 0 {
                            summary.last_clipboard_at = format_epoch_millis_local(ms);
                        }
                    }
                }
                _ => {}
            }
        }
    }
    summary.has_state = !summary.last_sync_at.is_empty()
        || !summary.last_result.is_empty()
        || !summary.last_clipboard_device.is_empty();
    summary
}

fn count_non_comment_lines(path: &Path) -> i32 {
    let data = read_text_file(path);
    if data.is_empty() {
        return 0;
    }
    data.split('\n')
        .map(|l| l.trim())
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
        .count() as i32
}

pub fn load_user_dict_summary(home_dir: &Path) -> UserDictSummary {
    let mut out = UserDictSummary::default();
    let dict_dir = home_dir.join("data").join("userdict");
    out.manual_words = count_non_comment_lines(&dict_dir.join("user_words.txt"));
    out.learned_words = count_non_comment_lines(&dict_dir.join("learned.txt"));

    let extra_dir = dict_dir.join("dicts");
    if let Ok(entries) = fs::read_dir(&extra_dir) {
        for entry in entries.flatten() {
            if entry.file_type().map(|t| t.is_file()).unwrap_or(false) {
                out.extra_dict_files += 1;
                out.extra_dict_words += count_non_comment_lines(&entry.path());
            }
        }
    }
    out
}

#[cfg_attr(not(windows), allow(dead_code))]
fn fnv1a64(bytes: &[u8]) -> u64 {
    let mut h: u64 = 14695981039346656037;
    for &b in bytes {
        h ^= b as u64;
        h = h.wrapping_mul(1099511628211);
    }
    h
}

#[cfg_attr(not(windows), allow(dead_code))]
pub fn build_settings_mutex_name(home_dir: &Path) -> String {
    let canonical = fs::canonicalize(home_dir).unwrap_or_else(|_| home_dir.to_path_buf());
    let mut norm = canonical.to_string_lossy().to_ascii_lowercase();
    while norm.ends_with('\\') || norm.ends_with('/') {
        norm.pop();
    }
    format!("Local\\ZheGuangSettings_{:016x}", fnv1a64(norm.as_bytes()))
}

pub fn first_meaningful_line(raw: &str) -> String {
    for line in raw.split('\n') {
        let mut t = line.trim();
        if !t.is_empty() {
            if let Some(rest) = t.strip_prefix("出错了：") {
                t = rest.trim();
            }
            if !t.is_empty() {
                return t.to_string();
            }
        }
    }
    String::new()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::typing_stats::{clear_stats_dir, load_stats_snapshot};
    use std::path::PathBuf;

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(tag: &str) -> Self {
            let dir = std::env::temp_dir().join(format!(
                "zg_settings_rs_{tag}_{}",
                std::process::id()
            ));
            let _ = fs::remove_dir_all(&dir);
            fs::create_dir_all(&dir).unwrap();
            Self(dir)
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn clamping_and_blocked_words_dedup() {
        assert_eq!(clamp_page_size(0), 1);
        assert_eq!(clamp_page_size(-5), 1);
        assert_eq!(clamp_page_size(99), 9);
        assert_eq!(clamp_page_size(5), 5);

        assert_eq!(clamp_candidate_limit(5), 10);
        assert_eq!(clamp_candidate_limit(-1), 10);
        assert_eq!(clamp_candidate_limit(40), 40);
        assert_eq!(clamp_candidate_limit(999), 200);

        let words = split_blocked_words(" 屏蔽词 , 屏蔽词,   , 测试词 , 屏蔽词 ");
        assert_eq!(words, vec!["屏蔽词", "测试词"]);
    }

    #[test]
    fn app_settings_roundtrip_preserves_skin_and_extras() {
        let raw = "\
schema=zheguang_flypy\n\
embed_preedit=true\n\
page_size=99\n\
candidate_limit=5\n\
blocked_words=屏蔽词,屏蔽词,   \n\
fuzzy_enabled=true\n\
fuzzy_rules=zh_z,sh_s,unknown_rule\n\
traditional_shortcut=ctrl+alt+t\n\
show_tray_icon=false\n\
update_channel=beta\n\
update_auto_check=false\n\
skin_mode=dark\n\
skin_preset=sakura\n\
skin_seed=0xFFEC407A\n\
skin_follow_accent=true\n\
skin_first_pill_only=true\n\
custom_plugin_flag=hello_world\n";

        let parsed = parse_app_settings_content(raw);
        assert_eq!(parsed.core.schema, "zheguang_flypy");
        assert_eq!(parsed.core.last_double_schema, "zheguang_flypy");
        assert!(parsed.core.embed_preedit);
        assert_eq!(parsed.core.page_size, 9);
        assert_eq!(parsed.core.candidate_limit, 10);
        assert_eq!(parsed.core.blocked_words, vec!["屏蔽词"]);
        assert!(parsed.core.fuzzy_enabled);
        assert_eq!(parsed.core.fuzzy_rules.len(), 2);
        assert!(parsed.core.fuzzy_rules.contains("zh_z"));
        assert!(parsed.core.fuzzy_rules.contains("sh_s"));
        assert_eq!(parsed.core.traditional_shortcut, "Ctrl+Alt+T");
        assert!(!parsed.core.show_tray_icon);
        assert_eq!(parsed.core.update_channel, "beta");
        assert!(!parsed.core.update_auto_check);
        assert_eq!(parsed.skin.mode, "dark");
        assert_eq!(parsed.skin.preset, "sakura");
        assert_eq!(parsed.skin.seed, 0xFFEC_407A);
        assert!(parsed.skin.follow_accent);
        assert!(parsed.skin.first_pill_only);
        assert_eq!(
            parsed.extras,
            vec![("custom_plugin_flag".to_string(), "hello_world".to_string())]
        );

        let serialized = serialize_app_settings(&parsed);
        let reparsed = parse_app_settings_content(&serialized);
        assert_eq!(reparsed, parsed);
    }

    #[test]
    fn missing_settings_returns_defaults() {
        let tmp = TempDir::new("missing_conf");
        let s = load_app_settings_from_file(&tmp.0.join("does_not_exist.conf"));
        assert_eq!(s.core.schema, "zheguang_pinyin");
        assert!(!s.core.embed_preedit);
        assert!(s.core.correction);
        assert_eq!(s.core.correction_strength, "careful");
        assert!(s.core.mixed_input);
        assert!(s.core.chinese_punct);
        assert!(s.core.emoji);
        assert_eq!(s.core.page_size, 9);
        assert_eq!(s.core.candidate_limit, 40);
        assert_eq!(s.core.delete_candidate_shortcut, "Ctrl+Delete");
        assert_eq!(s.core.traditional_shortcut, "none");
        assert_eq!(s.core.ascii_mode_shortcut, "Shift");
        assert_eq!(s.core.full_shape_shortcut, "none");
        assert!(s.core.show_tray_icon);
        assert_eq!(s.core.update_channel, "beta");
        assert!(s.core.update_auto_check);
        assert_eq!(s.skin.mode, "system");
        assert_eq!(s.skin.preset, "default");
        assert!(!s.skin.first_pill_only);
    }

    #[test]
    fn sync_conf_auto_mode_and_roundtrip() {
        let mut empty = parse_sync_conf_content("");
        assert_eq!(empty.mode, "none");
        assert_eq!(empty.cloud_url, DEFAULT_CLOUD_URL);
        assert!(empty.auto_sync);
        assert!(!empty.clipboard);

        empty.cloud_url = "https://sync.example.com/zheguang-sync".into();
        empty.cloud_user = "gui_user".into();
        empty.cloud_password = "gui_pw".into();
        prepare_sync_conf_for_sync_now(&mut empty, r"C:\ZheGuang\zheguang-cli.exe");
        assert_eq!(empty.mode, "cloud");
        assert_eq!(empty.cli_path, r"C:\ZheGuang\zheguang-cli.exe");

        let text = serialize_sync_conf(&empty);
        let reloaded = parse_sync_conf_content(&text);
        assert_eq!(reloaded.mode, "cloud");
        assert_eq!(reloaded.cloud_url, "https://sync.example.com/zheguang-sync");
        assert_eq!(reloaded.cloud_user, "gui_user");
        assert_eq!(reloaded.cloud_password, "gui_pw");
        assert_eq!(reloaded.cli_path, r"C:\ZheGuang\zheguang-cli.exe");
        assert!(is_cloud_logged_in(&reloaded));

        let mut logged_out = reloaded;
        logged_out.cloud_password.clear();
        assert!(!is_cloud_logged_in(&logged_out));

        let tmp = TempDir::new("sync_state");
        let st_file = tmp.0.join("state.properties");
        assert!(write_file_atomically(
            &st_file,
            "lastAt=1763890000000\nlastResult=已是最新\nbaseTarget=cloud|u\n"
        ));
        let st = load_sync_state_summary(&st_file);
        assert!(st.has_state);
        assert_eq!(st.last_sync_at.len(), 16);
        assert_eq!(st.last_result, "已是最新");
    }

    #[test]
    fn correction_strength_roundtrips_and_normalizes() {
        assert_eq!(normalize_correction_strength("NEVER"), "never");
        assert_eq!(normalize_correction_strength("standard"), "standard");
        assert_eq!(normalize_correction_strength("Eager"), "eager");
        assert_eq!(normalize_correction_strength("unknown"), "careful");

        let parsed = parse_app_settings_content("correction_strength=eager\n");
        assert_eq!(parsed.core.correction_strength, "eager");
        let serialized = serialize_app_settings(&parsed);
        assert!(serialized.contains("correction_strength=eager\n"));
        assert_eq!(parse_app_settings_content(&serialized).core.correction_strength, "eager");
    }

    #[test]
    fn phrases_tsv_roundtrip() {
        let items = vec![
            QuickPhraseItem { label: "yx".into(), content: "test@example.com".into() },
            QuickPhraseItem { label: "dz".into(), content: "北京市海淀区".into() },
            QuickPhraseItem { label: "多行".into(), content: "第一行\r\n第二行\t带\\反斜杠".into() },
            QuickPhraseItem { label: "".into(), content: "无名称短语".into() },
            QuickPhraseItem { label: "empty_content".into(), content: "   ".into() },
        ];
        let tsv = serialize_phrases_tsv(&items);
        assert!(tsv.contains("多行\t第一行\\n第二行\\t带\\\\反斜杠\n"));
        let parsed = parse_phrases_tsv(&tsv);
        assert_eq!(parsed.len(), 4);
        assert_eq!(parsed[0].label, "yx");
        assert_eq!(parsed[0].content, "test@example.com");
        assert_eq!(parsed[1].label, "dz");
        assert_eq!(parsed[1].content, "北京市海淀区");
        assert_eq!(parsed[2].label, "多行");
        assert_eq!(parsed[2].content, "第一行\n第二行\t带\\反斜杠");
        assert_eq!(parsed[3].label, "");
        assert_eq!(parsed[3].content, "无名称短语");

        // Legacy 1-column line is treated as content with empty label
        let legacy = parse_phrases_tsv("单列旧格式\\n第二行\n");
        assert_eq!(legacy.len(), 1);
        assert_eq!(legacy[0].label, "");
        assert_eq!(legacy[0].content, "单列旧格式\n第二行");
    }

    #[test]
    fn quick_phrase_typing_defaults_true_and_roundtrips() {
        let def = AppSettingsState::default();
        assert!(def.core.quick_phrase_typing);
        let ser_def = serialize_app_settings(&def);
        assert!(ser_def.contains("quick_phrase_typing=true\n"));
        let reparsed_def = parse_app_settings_content(&ser_def);
        assert!(reparsed_def.core.quick_phrase_typing);
        assert!(reparsed_def.extras.is_empty());

        let parsed_off = parse_app_settings_content("quick_phrase_typing=false\n");
        assert!(!parsed_off.core.quick_phrase_typing);
        assert!(parsed_off.extras.is_empty());
        let ser_off = serialize_app_settings(&parsed_off);
        assert!(ser_off.contains("quick_phrase_typing=false\n"));
        assert!(!parse_app_settings_content(&ser_off).core.quick_phrase_typing);
    }

    #[test]
    fn stats_snapshot_and_clear() {
        let tmp = TempDir::new("stats");
        let stats_dir = tmp.0.join("typing_stats");
        fs::create_dir_all(&stats_dir).unwrap();
        assert!(write_file_atomically(
            &stats_dir.join("2026-11-17.txt"),
            "committed\t800\nkeystrokes\t1400\ntypingMs\t60000\ndeletes\t25\ncommits\t240\n\
             key\tN\t220\nword\t你好\t18\n"
        ));

        let snap = load_stats_snapshot(&stats_dir, "2026-11-18");
        assert_eq!(snap.total_chars, 800);
        assert_eq!(snap.level.number, 2);
        assert_eq!(snap.level.title, "初笔");
        assert_eq!(snap.aggregated.word_counts.get("你好"), Some(&18));

        clear_stats_dir(&stats_dir);
        let after = load_stats_snapshot(&stats_dir, "2026-11-18");
        assert_eq!(after.total_chars, 0);
        assert_eq!(after.level.number, 1);
        assert_eq!(after.level.title, "拾光");
    }

    #[test]
    fn single_instance_mutex_names_normalize_case_and_slashes() {
        let a = build_settings_mutex_name(Path::new(r"C:\Users\Dev\AppData\Roaming\ZheGuang"));
        let b = build_settings_mutex_name(Path::new(r"c:\users\dev\appdata\roaming\zheguang\"));
        let c = build_settings_mutex_name(Path::new(r"C:\Temp\OtherEnv"));
        assert_eq!(a, b);
        assert_ne!(a, c);
    }

    #[test]
    fn switch_behavior_normalize_and_roundtrip() {
        assert_eq!(normalize_switch_behavior("clear"), "clear");
        assert_eq!(normalize_switch_behavior("commit_raw"), "commit_raw");
        assert_eq!(normalize_switch_behavior("commit_composing"), "commit_composing");
        assert_eq!(normalize_switch_behavior("commit_preview"), "commit_preview");
        assert_eq!(normalize_switch_behavior("bogus"), "clear");

        let parsed = parse_app_settings_content("switch_behavior=commit_preview\n");
        assert_eq!(parsed.core.switch_behavior, "commit_preview");
        let serialized = serialize_app_settings(&parsed);
        assert!(serialized.contains("switch_behavior=commit_preview\n"));
        assert_eq!(parse_app_settings_content(&serialized).core.switch_behavior, "commit_preview");
    }

    #[test]
    fn grammar_model_normalize_and_roundtrip() {
        assert_eq!(normalize_grammar_model_id("builtin"), "builtin");
        assert_eq!(normalize_grammar_model_id("wanxiang_lts"), "wanxiang_lts");
        assert_eq!(normalize_grammar_model_id("unknown"), "builtin");

        let parsed =
            parse_app_settings_content("grammar_model=wanxiang_lts\ngrammar_model_revision=7\n");
        assert_eq!(parsed.core.grammar_model, "wanxiang_lts");
        assert_eq!(parsed.core.grammar_model_revision, 7);
        let serialized = serialize_app_settings(&parsed);
        assert!(serialized.contains("grammar_model=wanxiang_lts\n"));
        assert!(serialized.contains("grammar_model_revision=7\n"));
        let reloaded = parse_app_settings_content(&serialized);
        assert_eq!(reloaded.core.grammar_model, "wanxiang_lts");
        assert_eq!(reloaded.core.grammar_model_revision, 7);

        let fallback = parse_app_settings_content("grammar_model=bogus\n");
        assert_eq!(fallback.core.grammar_model, "builtin");
    }

    #[test]
    fn sentence_guess_defaults_false_and_roundtrips() {
        let def = AppSettingsState::default();
        assert!(!def.core.sentence_guess);
        assert_eq!(def.core.sentence_guess_model_revision, 0);

        let parsed = parse_app_settings_content(
            "sentence_guess=true\nsentence_guess_model_revision=4\n",
        );
        assert!(parsed.core.sentence_guess);
        assert_eq!(parsed.core.sentence_guess_model_revision, 4);
        let serialized = serialize_app_settings(&parsed);
        assert!(serialized.contains("sentence_guess=true\n"));
        assert!(serialized.contains("sentence_guess_model_revision=4\n"));
        let reloaded = parse_app_settings_content(&serialized);
        assert!(reloaded.core.sentence_guess);
        assert_eq!(reloaded.core.sentence_guess_model_revision, 4);
    }

    #[test]
    fn ascii_mode_shortcut_roundtrip() {
        for (raw, expected) in [
            ("Shift_R", "Shift_R"),
            ("lctrl", "Ctrl_L"),
            ("ctrl+space", "Ctrl+Space"),
            ("none", "none"),
        ] {
            let parsed = parse_app_settings_content(&format!("ascii_mode_shortcut={raw}\n"));
            assert_eq!(parsed.core.ascii_mode_shortcut, expected);
            let serialized = serialize_app_settings(&parsed);
            assert!(serialized.contains(&format!("ascii_mode_shortcut={expected}\n")));
            assert_eq!(
                parse_app_settings_content(&serialized).core.ascii_mode_shortcut,
                expected
            );
        }

        let fs_parsed = parse_app_settings_content(
            "delete_candidate_shortcut=ctrl_delete\nfull_shape_shortcut=shift+space\n",
        );
        assert_eq!(fs_parsed.core.delete_candidate_shortcut, "Ctrl+Delete");
        assert_eq!(fs_parsed.core.full_shape_shortcut, "Shift+Space");
        let fs_ser = serialize_app_settings(&fs_parsed);
        assert!(fs_ser.contains("delete_candidate_shortcut=Ctrl+Delete\n"));
        assert!(fs_ser.contains("full_shape_shortcut=Shift+Space\n"));
    }

    #[test]
    fn paging_and_chinese_punct_shortcuts_roundtrip() {
        let def = AppSettingsState::default();
        assert_eq!(def.core.chinese_punct_shortcut, "Ctrl+Period");
        assert_eq!(def.core.page_prev_shortcuts, "Minus");
        assert_eq!(def.core.page_next_shortcuts, "Equal");

        let parsed = parse_app_settings_content(
            "chinese_punct_shortcut=ctrl+.\npage_prev_shortcuts=minus,comma,pgup,Minus\npage_next_shortcuts=equal,period,pgdn\n",
        );
        assert_eq!(parsed.core.chinese_punct_shortcut, "Ctrl+Period");
        assert_eq!(parsed.core.page_prev_shortcuts, "Minus,Comma,PageUp");
        assert_eq!(parsed.core.page_next_shortcuts, "Equal,Period,PageDown");

        let serialized = serialize_app_settings(&parsed);
        assert!(serialized.contains("chinese_punct_shortcut=Ctrl+Period\n"));
        assert!(serialized.contains("page_prev_shortcuts=Minus,Comma,PageUp\n"));
        assert!(serialized.contains("page_next_shortcuts=Equal,Period,PageDown\n"));

        let cleared = parse_app_settings_content(
            "chinese_punct_shortcut=none\npage_prev_shortcuts=off\npage_next_shortcuts=\n",
        );
        assert_eq!(cleared.core.chinese_punct_shortcut, "none");
        assert_eq!(cleared.core.page_prev_shortcuts, "none");
        assert_eq!(cleared.core.page_next_shortcuts, "none");
    }

    #[test]
    fn clipboard_settings_roundtrip_and_clamp() {
        let def = AppSettingsState::default();
        assert_eq!(def.core.clipboard_shortcut, "Ctrl+Alt+V");
        assert!(def.core.clipboard_history_enabled);
        assert_eq!(def.core.clipboard_history_limit, 100);

        let parsed = parse_app_settings_content(
            "clipboard_shortcut=ctrl+shift+v\nclipboard_history_enabled=false\nclipboard_history_limit=500\n",
        );
        assert_eq!(parsed.core.clipboard_shortcut, "Ctrl+Shift+V");
        assert!(!parsed.core.clipboard_history_enabled);
        assert_eq!(parsed.core.clipboard_history_limit, 500);
        let serialized = serialize_app_settings(&parsed);
        assert!(serialized.contains("clipboard_shortcut=Ctrl+Shift+V\n"));
        assert!(serialized.contains("clipboard_history_enabled=false\n"));
        assert!(serialized.contains("clipboard_history_limit=500\n"));

        let clamped = parse_app_settings_content(
            "clipboard_shortcut=off\nclipboard_history_limit=5000\n",
        );
        assert_eq!(clamped.core.clipboard_shortcut, "none");
        assert_eq!(clamped.core.clipboard_history_limit, 1000);
        assert_eq!(clamp_clipboard_history_limit(5), 20);
        assert_eq!(clamp_clipboard_history_limit(0), 100);
    }

    #[test]
    fn voice_settings_defaults_roundtrip_and_escaping() {
        let def = AppSettingsState::default();
        assert!(def.core.voice_enabled);
        assert_eq!(def.core.voice_engine_mode, "xasr_streaming");
        assert_eq!(def.core.voice_offline_engine_mode, "");
        assert_eq!(def.core.voice_provider, "cpu");
        assert_eq!(def.core.voice_hold_key, "Alt_R");
        assert_eq!(def.core.voice_hold_threshold_ms, 300);
        assert_eq!(def.core.voice_mode_shortcut, "none");
        assert!(def.core.voice_show_statusbar_mic);
        assert_eq!(def.core.voice_mic_device, "");
        assert!(!def.core.voice_denoise_enabled);
        assert!(def.core.voice_hotwords_enabled);
        assert!(def.core.voice_keep_model_resident);
        assert_eq!(def.core.voice_punctuation_mode, "auto");
        assert_eq!(def.core.voice_model_revision, 0);
        assert_eq!(def.core.voice_online_provider, "openai");
        assert_eq!(def.core.voice_online_url, "https://api.openai.com/v1/audio/transcriptions");
        assert_eq!(def.core.voice_online_model, "gpt-4o-mini-transcribe");
        assert_eq!(def.core.voice_online_format, "multipart");
        assert_eq!(def.core.voice_online_response_path, "text");

        let mut st = AppSettingsState::default();
        st.core.voice_enabled = false;
        st.core.voice_engine_mode = "two_pass".into();
        st.core.voice_offline_engine_mode = "qwen3_asr".into();
        st.core.voice_provider = "directml".into();
        st.core.voice_hold_key = "Ctrl_R".into();
        st.core.voice_hold_threshold_ms = 450;
        st.core.voice_mode_shortcut = "ctrl+alt+m".into();
        st.core.voice_show_statusbar_mic = false;
        st.core.voice_mic_device = "USB Mic (Realtek)".into();
        st.core.voice_denoise_enabled = true;
        st.core.voice_hotwords_enabled = false;
        st.core.voice_keep_model_resident = false;
        st.core.voice_punctuation_mode = "omit_all".into();
        st.core.voice_model_revision = 12;
        st.core.voice_online_provider = "DASHSCOPE".into();
        st.core.voice_online_api_key = "sk-test-123".into();
        st.core.voice_online_url = "".into();
        st.core.voice_online_model = "qwen3-asr-flash".into();
        st.core.voice_online_format = "json".into();
        st.core.voice_online_json_body = "{\n  \"path\": \"a\\\\b\",\n  \"model\": \"{{model}}\"\n}".into();
        st.core.voice_online_response_path = "".into();
        st.core.voice_online_prompt = "第一行\n第二行\\结束".into();
        st.core.voice_online_verified_sig = "deadbeefcafebabe01234567".into();

        let serialized = serialize_app_settings(&st);
        assert!(serialized.contains("voice_punctuation_mode=omit_all\n"));
        assert!(serialized.contains("voice_keep_punctuation=false\n"));
        assert!(serialized.contains("voice_online_json_body={\\n  \"path\": \"a\\\\\\\\b\",\\n  \"model\": \"{{model}}\"\\n}\n"));
        assert!(serialized.contains("voice_online_prompt=第一行\\n第二行\\\\结束\n"));
        assert!(serialized.contains("voice_mode_shortcut=Ctrl+Alt+M\n"));
        assert!(serialized.contains("voice_online_provider=dashscope\n"));

        let parsed = parse_app_settings_content(&serialized);
        assert!(!parsed.core.voice_enabled);
        assert_eq!(parsed.core.voice_engine_mode, "two_pass");
        assert_eq!(parsed.core.voice_offline_engine_mode, "qwen3_asr");
        assert_eq!(parsed.core.voice_provider, "directml");
        assert_eq!(parsed.core.voice_hold_key, "Ctrl_R");
        assert_eq!(parsed.core.voice_hold_threshold_ms, 450);
        assert_eq!(parsed.core.voice_mode_shortcut, "Ctrl+Alt+M");
        assert!(!parsed.core.voice_show_statusbar_mic);
        assert_eq!(parsed.core.voice_mic_device, "USB Mic (Realtek)");
        assert!(parsed.core.voice_denoise_enabled);
        assert!(!parsed.core.voice_hotwords_enabled);
        assert!(!parsed.core.voice_keep_model_resident);
        assert_eq!(parsed.core.voice_punctuation_mode, "omit_all");
        assert_eq!(parsed.core.voice_model_revision, 12);
        assert_eq!(parsed.core.voice_online_provider, "dashscope");
        assert_eq!(parsed.core.voice_online_api_key, "sk-test-123");
        assert_eq!(parsed.core.voice_online_url, "");
        assert_eq!(parsed.core.voice_online_model, "qwen3-asr-flash");
        assert_eq!(parsed.core.voice_online_format, "json");
        assert_eq!(parsed.core.voice_online_json_body, st.core.voice_online_json_body);
        assert_eq!(parsed.core.voice_online_response_path, "");
        assert_eq!(parsed.core.voice_online_prompt, st.core.voice_online_prompt);
        assert_eq!(parsed.core.voice_online_verified_sig, "deadbeefcafebabe01234567");
        assert!(parsed.extras.is_empty());

        let retired = parse_app_settings_content(
            "voice_engine_mode=dolphin\nvoice_offline_engine_mode=dolphin\n",
        );
        assert_eq!(retired.core.voice_engine_mode, "xasr_streaming");
        assert_eq!(retired.core.voice_offline_engine_mode, "");

        let clamped = parse_app_settings_content(
            "voice_engine_mode=bad\nvoice_offline_engine_mode=xasr_streaming\nvoice_provider=metal\nvoice_hold_threshold_ms=900\nvoice_online_format=xml\nvoice_punctuation_mode=invalid\n",
        );
        assert_eq!(clamped.core.voice_engine_mode, "xasr_streaming");
        assert_eq!(clamped.core.voice_offline_engine_mode, "");
        assert_eq!(clamped.core.voice_provider, "cpu");
        assert_eq!(clamped.core.voice_hold_threshold_ms, 600);
        assert_eq!(clamped.core.voice_online_format, "multipart");
        assert_eq!(clamped.core.voice_punctuation_mode, "auto");
        assert_eq!(clamp_voice_hold_threshold_ms(100), 200);

        // Legacy voice_keep_punctuation compatibility & precedence
        let legacy_false = parse_app_settings_content("voice_keep_punctuation=false\n");
        assert_eq!(legacy_false.core.voice_punctuation_mode, "space");
        assert!(legacy_false.extras.is_empty());

        let legacy_true = parse_app_settings_content("voice_keep_punctuation=true\n");
        assert_eq!(legacy_true.core.voice_punctuation_mode, "auto");
        assert!(legacy_true.extras.is_empty());

        let new_wins_after = parse_app_settings_content(
            "voice_keep_punctuation=false\nvoice_punctuation_mode=omit_trailing\n",
        );
        assert_eq!(new_wins_after.core.voice_punctuation_mode, "omit_trailing");
        assert!(new_wins_after.extras.is_empty());

        let new_wins_before = parse_app_settings_content(
            "voice_punctuation_mode=omit_trailing\nvoice_keep_punctuation=false\n",
        );
        assert_eq!(new_wins_before.core.voice_punctuation_mode, "omit_trailing");
        assert!(new_wins_before.extras.is_empty());
        assert!(serialize_app_settings(&new_wins_before).contains("voice_keep_punctuation=true\n"));
        assert_eq!(clamp_voice_hold_threshold_ms(0), 300);

        // AI voice polish round-trip & multiline custom prompt escaping
        let mut pst = AppSettingsState::default();
        assert!(!pst.core.voice_polish_enabled);
        assert_eq!(pst.core.voice_polish_preset, "cleanup");
        pst.core.voice_polish_enabled = true;
        pst.core.voice_polish_provider = "DeepSeek".into();
        pst.core.voice_polish_api_key = "sk-test-123".into();
        pst.core.voice_polish_url = "https://api.deepseek.com/v1".into();
        pst.core.voice_polish_model = "deepseek-chat".into();
        pst.core.voice_polish_preset = "custom".into();
        pst.core.voice_polish_custom_prompt = "第一行\n第二行\\结束".into();

        let pser = serialize_app_settings(&pst);
        assert!(pser.contains("voice_polish_enabled=true\n"));
        assert!(pser.contains("voice_polish_provider=deepseek\n"));
        assert!(pser.contains("voice_polish_preset=custom\n"));
        assert!(pser.contains("voice_polish_custom_prompt=第一行\\n第二行\\\\结束\n"));

        let pparsed = parse_app_settings_content(&pser);
        assert!(pparsed.core.voice_polish_enabled);
        assert_eq!(pparsed.core.voice_polish_provider, "deepseek");
        assert_eq!(pparsed.core.voice_polish_api_key, "sk-test-123");
        assert_eq!(pparsed.core.voice_polish_url, "https://api.deepseek.com/v1");
        assert_eq!(pparsed.core.voice_polish_model, "deepseek-chat");
        assert_eq!(pparsed.core.voice_polish_preset, "custom");
        assert_eq!(pparsed.core.voice_polish_custom_prompt, "第一行\n第二行\\结束");
        assert!(pparsed.extras.is_empty());

        let bad_preset = parse_app_settings_content("voice_polish_preset=unknown_mode\n");
        assert_eq!(bad_preset.core.voice_polish_preset, "cleanup");
    }

    #[test]
    fn pangu_auto_space_defaults_off_and_roundtrips() {
        let def = AppSettingsState::default();
        assert!(!def.core.pangu_auto_space);
        let serialized_default = serialize_app_settings(&def);
        assert!(serialized_default.contains("pangu_auto_space=false\n"));

        let mut on = AppSettingsState::default();
        on.core.pangu_auto_space = true;
        let serialized_on = serialize_app_settings(&on);
        assert!(serialized_on.contains("pangu_auto_space=true\n"));
        let parsed_on = parse_app_settings_content(&serialized_on);
        assert!(parsed_on.core.pangu_auto_space);
        assert!(parsed_on.extras.is_empty());

        let parsed_off = parse_app_settings_content("pangu_auto_space=false\n");
        assert!(!parsed_off.core.pangu_auto_space);
        assert!(parsed_off.extras.is_empty());
    }

    #[test]
    fn pinyin_abbrev_defaults_roundtrip_and_scheme_aware_toggle() {
        let mut st = AppSettingsState::default();
        assert_eq!(st.core.schema, "zheguang_pinyin");
        assert!(st.core.full_pinyin_abbrev);
        assert!(!st.core.double_pinyin_abbrev);
        assert!(st.core.active_pinyin_abbrev());

        let ser_default = serialize_app_settings(&st);
        assert!(ser_default.contains("full_pinyin_abbrev=true\n"));
        assert!(ser_default.contains("double_pinyin_abbrev=false\n"));
        let reparsed_default = parse_app_settings_content(&ser_default);
        assert!(reparsed_default.core.full_pinyin_abbrev);
        assert!(!reparsed_default.core.double_pinyin_abbrev);
        assert!(reparsed_default.extras.is_empty());

        // Switching to any double-pinyin scheme reflects double_pinyin_abbrev (default false)
        for dp_schema in ["zheguang_flypy", "zheguang_ziranma", "zheguang_microsoft"] {
            st.core.schema = dp_schema.into();
            assert!(CoreInputSettings::is_double_pinyin_schema(&st.core.schema));
            assert!(!st.core.active_pinyin_abbrev());
        }

        // Toggling in double-pinyin only flips double_pinyin_abbrev, leaving full_pinyin_abbrev true
        st.core.schema = "zheguang_flypy".into();
        assert!(st.core.toggle_active_pinyin_abbrev());
        assert!(st.core.double_pinyin_abbrev);
        assert!(st.core.full_pinyin_abbrev);
        assert!(st.core.active_pinyin_abbrev());

        // Toggling in full-pinyin only flips full_pinyin_abbrev, leaving double_pinyin_abbrev true
        st.core.schema = "zheguang_pinyin".into();
        assert!(!st.core.toggle_active_pinyin_abbrev());
        assert!(!st.core.full_pinyin_abbrev);
        assert!(st.core.double_pinyin_abbrev);
        assert!(!st.core.active_pinyin_abbrev());

        // Roundtrip flipped values
        let ser_flipped = serialize_app_settings(&st);
        assert!(ser_flipped.contains("full_pinyin_abbrev=false\n"));
        assert!(ser_flipped.contains("double_pinyin_abbrev=true\n"));
        let reparsed = parse_app_settings_content(&ser_flipped);
        assert!(!reparsed.core.full_pinyin_abbrev);
        assert!(reparsed.core.double_pinyin_abbrev);
        assert!(reparsed.extras.is_empty());
    }

    #[test]
    fn accelerator_providers_normalize_and_roundtrip_all_variants() {
        let def = AppSettingsState::default();
        assert_eq!(def.core.voice_provider, "cpu");
        assert_eq!(def.core.guess_provider, "cpu");
        let ser_def = serialize_app_settings(&def);
        assert!(ser_def.contains("guess_provider=cpu\n"));
        assert!(ser_def.contains("voice_provider=cpu\n"));

        for valid in [
            "cpu", "auto", "npu", "vitisai", "openvino", "qnn", "directml", "cuda", "coreml",
        ] {
            let mixed = format!("  {}  ", valid.to_ascii_uppercase());
            assert_eq!(normalize_accelerator_provider(&mixed), valid);
            assert_eq!(normalize_voice_provider(&mixed), valid);

            let mut st = AppSettingsState::default();
            st.core.voice_provider = mixed.clone();
            st.core.guess_provider = mixed;
            let ser = serialize_app_settings(&st);
            assert!(ser.contains(&format!("voice_provider={valid}\n")));
            assert!(ser.contains(&format!("guess_provider={valid}\n")));

            let parsed = parse_app_settings_content(&ser);
            assert_eq!(parsed.core.voice_provider, valid);
            assert_eq!(parsed.core.guess_provider, valid);
            assert!(parsed.extras.is_empty());
        }

        for invalid in ["", "metal", "rocm", "vulkan", "invalid_ep"] {
            assert_eq!(normalize_accelerator_provider(invalid), "cpu");
            let parsed = parse_app_settings_content(&format!(
                "voice_provider={invalid}\nguess_provider={invalid}\n"
            ));
            assert_eq!(parsed.core.voice_provider, "cpu");
            assert_eq!(parsed.core.guess_provider, "cpu");
            assert!(parsed.extras.is_empty());
        }
    }

    #[test]
    fn wubi_schema_classification_and_defaults() {
        assert!(!CoreInputSettings::is_wubi_schema("zheguang_pinyin"));
        assert!(!CoreInputSettings::is_wubi_schema("zheguang_flypy"));
        assert!(!CoreInputSettings::is_wubi_schema("zheguang_ziranma"));
        assert!(!CoreInputSettings::is_wubi_schema("zheguang_microsoft"));
        assert!(CoreInputSettings::is_wubi_schema("zheguang_wubi86"));
        assert!(CoreInputSettings::is_wubi_schema("zheguang_wubi86_pinyin"));

        assert!(CoreInputSettings::is_pure_wubi_schema("zheguang_wubi86"));
        assert!(!CoreInputSettings::is_pure_wubi_schema("zheguang_wubi86_pinyin"));
        assert!(!CoreInputSettings::is_pure_wubi_schema("zheguang_pinyin"));

        assert!(CoreInputSettings::is_wubi_pinyin_schema("zheguang_wubi86_pinyin"));
        assert!(!CoreInputSettings::is_wubi_pinyin_schema("zheguang_wubi86"));
        assert!(!CoreInputSettings::is_wubi_pinyin_schema("zheguang_flypy"));

        assert!(!CoreInputSettings::is_double_pinyin_schema("zheguang_wubi86"));
        assert!(!CoreInputSettings::is_double_pinyin_schema("zheguang_wubi86_pinyin"));

        let def = AppSettingsState::default();
        assert_eq!(def.core.last_wubi_schema, "zheguang_wubi86");
        assert!(def.core.wubi_auto_select);
        assert_eq!(def.core.wubi_auto_clear, "max_length");
        assert!(def.core.wubi_code_hint);
        assert!(!def.core.wubi_user_dict);
        assert!(def.core.wubi_auto_encode);
        assert!(!def.core.wubi_single_char_first);
        assert!(!def.core.wubi_semicolon_select);
    }

    #[test]
    fn wubi_settings_parse_normalize_and_roundtrip() {
        assert_eq!(normalize_wubi_auto_clear("max_length"), "max_length");
        assert_eq!(normalize_wubi_auto_clear(" AUTO "), "auto");
        assert_eq!(normalize_wubi_auto_clear("Manual"), "manual");
        assert_eq!(normalize_wubi_auto_clear("bogus"), "max_length");

        let raw = "\
schema=zheguang_wubi86_pinyin\n\
wubi_auto_select=false\n\
wubi_auto_clear=AUTO\n\
wubi_code_hint=false\n\
wubi_user_dict=true\n\
wubi_auto_encode=false\n\
wubi_single_char_first=true\n\
wubi_semicolon_select=true\n";

        let parsed = parse_app_settings_content(raw);
        assert_eq!(parsed.core.schema, "zheguang_wubi86_pinyin");
        assert_eq!(parsed.core.last_wubi_schema, "zheguang_wubi86_pinyin");
        assert!(!parsed.core.wubi_auto_select);
        assert_eq!(parsed.core.wubi_auto_clear, "auto");
        assert!(!parsed.core.wubi_code_hint);
        assert!(parsed.core.wubi_user_dict);
        assert!(!parsed.core.wubi_auto_encode);
        assert!(parsed.core.wubi_single_char_first);
        assert!(parsed.core.wubi_semicolon_select);
        assert!(parsed.extras.is_empty());

        let serialized = serialize_app_settings(&parsed);
        assert!(serialized.contains("schema=zheguang_wubi86_pinyin\n"));
        assert!(serialized.contains("last_wubi_schema=zheguang_wubi86_pinyin\n"));
        assert!(serialized.contains("wubi_auto_select=false\n"));
        assert!(serialized.contains("wubi_auto_clear=auto\n"));
        assert!(serialized.contains("wubi_code_hint=false\n"));
        assert!(serialized.contains("wubi_user_dict=true\n"));
        assert!(serialized.contains("wubi_auto_encode=false\n"));
        assert!(serialized.contains("wubi_single_char_first=true\n"));
        assert!(serialized.contains("wubi_semicolon_select=true\n"));

        let reparsed = parse_app_settings_content(&serialized);
        assert_eq!(reparsed, parsed);

        // Switching back to pinyin preserves last_wubi_schema
        let switched = parse_app_settings_content(
            "schema=zheguang_pinyin\nlast_wubi_schema=zheguang_wubi86_pinyin\nwubi_auto_clear=manual\n",
        );
        assert_eq!(switched.core.schema, "zheguang_pinyin");
        assert_eq!(switched.core.last_wubi_schema, "zheguang_wubi86_pinyin");
        assert_eq!(switched.core.wubi_auto_clear, "manual");
        assert!(switched.extras.is_empty());

        // Invalid values fall back cleanly to defaults and never leak to extras
        let invalid = parse_app_settings_content(
            "schema=unknown_schema\nlast_wubi_schema=zheguang_pinyin\nwubi_auto_clear=nope\nwubi_auto_select=maybe\n",
        );
        assert_eq!(invalid.core.schema, "zheguang_pinyin");
        assert_eq!(invalid.core.last_wubi_schema, "zheguang_wubi86");
        assert_eq!(invalid.core.wubi_auto_clear, "max_length");
        assert!(invalid.core.wubi_auto_select);
        assert!(invalid.extras.is_empty());

        // Setting schema to pure wubi overrides stale last_wubi_schema both on parse and serialize
        let pure = parse_app_settings_content(
            "schema=zheguang_wubi86\nlast_wubi_schema=zheguang_wubi86_pinyin\n",
        );
        assert_eq!(pure.core.schema, "zheguang_wubi86");
        assert_eq!(pure.core.last_wubi_schema, "zheguang_wubi86");
        let pure_ser = serialize_app_settings(&pure);
        assert!(pure_ser.contains("last_wubi_schema=zheguang_wubi86\n"));
        assert_eq!(parse_app_settings_content(&pure_ser), pure);
    }
}
