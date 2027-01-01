// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod clipboard;
mod clipboard_popup;
mod fcitx5_theme;
mod fuzzy;
mod grammar_model;
mod guess_model;
mod model;
mod npu;
mod paths;
mod platform;
mod popup_preview;
mod shortcut;
mod skin_package;
mod skin_settings;
mod skin_tokens;
mod ssf;
mod typing_stats;
mod updater;
mod voice_model;
mod word_cloud;

use crate::clipboard::{
    clear_clipboard_history, copy_text_to_system_clipboard, delete_clipboard_entry,
    file_modified_time, format_clipboard_char_count, format_clipboard_source,
    format_clipboard_time, load_clipboard_history, preview_clipboard_text,
    search_clipboard_entries, trim_clipboard_history, ClipboardSourceFilter,
};
use crate::fuzzy::{ordered_fuzzy_csv, FUZZY_GROUPS};
use crate::grammar_model::{
    delete_wanxiang_files_with_retry, download_wanxiang_model, format_bytes, format_speed,
    inspect_wanxiang_status, DownloadOutcome, GrammarUiState, WanxiangDiskStatus,
    GRAMMAR_ID_BUILTIN, GRAMMAR_ID_WANXIANG, WANXIANG_APPROX_BYTES,
};
use crate::guess_model::{
    delete_guess_files_with_retry, download_guess_model, inspect_guess_status, GuessDiskStatus,
    GuessUiState, GUESS_TOTAL_APPROX_BYTES,
};
use crate::model::{
    clamp_candidate_limit, clamp_clipboard_history_limit, clamp_page_size,
    clamp_voice_hold_threshold_ms, cloud_brand_label, cloud_mode_pill_label,
    effective_device_name, first_meaningful_line, format_skin_seed_hex, has_fixed_cloud,
    is_cloud_logged_in, is_default_cli_placeholder, load_app_settings_from_file,
    load_phrases_from_file, load_sync_conf_from_file, load_sync_state_summary,
    clean_phrase_content, clean_phrase_label,
    load_user_dict_summary, normalize_accelerator_provider, normalize_blocked_words,
    normalize_correction_strength, normalize_grammar_model_id, normalize_switch_behavior,
    normalize_voice_engine_mode, normalize_voice_offline_engine_mode, normalize_voice_online_format,
    normalize_voice_polish_preset, normalize_voice_punctuation_mode, normalize_wubi_auto_clear,
    prepare_sync_conf_for_sync_now, sanitize_device_name, save_app_settings_to_file,
    save_phrases_to_file, save_sync_conf_to_file, write_empty_quick_phrase_table,
    AppSettingsState, CoreInputSettings, QuickPhraseItem, SyncConfState, DEFAULT_CLOUD_URL,
    DEFAULT_WEBDAV_PATH,
};
use crate::npu::{
    clear_npu_cache, format_guess_compat_note, format_hardware_banner, open_ep_user_dir,
    provider_display_name, run_npu_probe, NpuProbeOutcome,
};
use crate::paths::{
    clipboard_history_file_path, config_dir, default_hardware_device_name, grammar_models_dir,
    guess_models_dir, home_dir, pending_tab_request_file_path, persistent_device_id,
    phrases_file_path, quick_phrase_table_paths, self_exe_dir, set_home_override,
    settings_file_path, skins_dir, speech_models_dir, sync_config_file_path,
    sync_state_file_path, typing_stats_dir, update_state_file_path, updates_cache_dir,
    user_avatar_file_path, user_dir, voice_correction_rules_path, write_file_atomically,
};
use crate::platform::{
    acquire_single_instance, apply_window_chrome, begin_window_drag, begin_window_resize,
    cleanup_window_on_exit, flush_win10_maximize_frame, focus_window,
    install_pre_show_frameless_hook, is_effective_autostart_enabled, is_fcitx5_running,
    is_hklm_autostart_registered, is_macos_imk_installed, is_macos_imk_running,
    is_server_process_running, is_tsf_tip_registered, is_window_maximized,
    is_zheguang_addon_installed, launch_installer, minimize_window, notify_macos_config_changed,
    notify_macos_skin_changed, open_directory_in_file_manager, open_fcitx5_configtool,
    open_macos_keyboard_settings, open_windows_language_settings,
    open_windows_mic_privacy_settings, prepare_window_close, query_system_theme_state,
    register_single_instance_raise_handler, resolve_sibling_executable, restart_fcitx5,
    restart_macos_imk, restart_server_process, run_hidden_process_capture,
    set_user_autostart_enabled, signal_running_server_deploy, toggle_window_maximize,
    CLI_EXE_NAME, HAS_IN_APP_UPDATER, HAS_NATIVE_POPUP_SKIN, IS_LINUX, IS_MACOS, IS_WINDOWS,
    SYNC_EXE_NAME, USES_FCITX5_SKIN,
};
use crate::popup_preview::{D2dPreviewRenderer, PreviewCandidate, PreviewPopupState};
use crate::shortcut::{
    format_paging_shortcut, format_paging_shortcut_display, format_shortcut,
    format_shortcut_display, format_voice_hold_key_display, is_modifier_only_slint_text,
    key_name_from_slint_text, normalize_ascii_mode_shortcut, normalize_delete_candidate_shortcut,
    normalize_paging_shortcut_list, normalize_shortcut, normalize_voice_hold_key,
    parse_paging_shortcut_list, solo_modifier_from_slint_text, voice_hold_key_from_slint_text,
    KeyShortcut,
};
use crate::voice_model::{
    base_models_status_text, default_voice_polish_provider_id, delete_dir_with_retry,
    download_speech_model, find_model_spec, find_online_preset, find_voice_polish_provider,
    inspect_model_status, is_base_models_ready, list_mic_devices, load_voice_correction_rules,
    model_dir as speech_model_dir, online_config_signature, save_voice_correction_rules,
    test_online_asr_connection, test_voice_polish_connection, MicDeviceEntry, MicTestHandle,
    OnlineAsrConfig, VoiceDownloadProgress, VoiceModelDiskStatus, VoiceModelUiState,
    VoicePolishConfig, MODEL_QWEN3_ASR, MODEL_SENSEVOICE, MODEL_XASR, MODEL_XASR_STREAMING,
    SPEECH_MODELS,
};
use crate::skin_package::{
    copy_image_into_skin, create_blank_skin, delete_skin_package, export_zgskin_zip,
    import_zgskin_zip, list_installed_skins, parse_hex_argb, safe_asset_path,
    save_skin_package_to_dir, ImageFitMode, InstalledSkin, SkinPackage, SliceMode,
};
use crate::skin_settings::{
    format_optional_argb, parse_optional_argb, parse_skin_seed, resolve_effective_scheme,
    resolve_effective_skin, resolve_is_dark, SkinConfig,
};
use crate::skin_tokens::{
    argb_to_slint, color_blend, pill_base, pill_color, pill_ink, readable_on, SkinTokens,
    BUILTIN_PRESETS, DEFAULT_SEED, PALETTE_SEED_PRESETS,
};
use crate::ssf::import_ssf_file;
use crate::typing_stats::{
    build_month_calendar, clear_stats_dir, default_today, delete_device_in_stats_dir,
    format_typing_duration, load_stats_snapshot, rename_device_in_stats_dir, speed_tier_of,
    StatsSnapshot, TypingStats,
};
use crate::updater::{
    cleanup_installed_updates, download_percent, download_release, fetch_release, format_size,
    installed_version_code, is_check_due, is_semver_newer, load_update_persist_state,
    now_epoch_ms, release_notice_key, save_update_persist_state, should_prompt_release,
    truncate_notes, update_badge, update_summary, uses_manifest_server, verify_installer_file,
    DownloadError, UpdateChannel, UpdateRelease, UpdateState, INSTALLED_VERSION_NAME,
    UPDATE_BASE_URL,
};

use slint::{ComponentHandle, ModelRc, SharedString, Timer, TimerMode, VecModel};
use std::cell::{Cell, RefCell};
use std::collections::BTreeSet;
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

slint::include_modules!();

struct AsyncCommandOutput {
    command_desc: String,
    output: String,
    op_tag: String,
    exit_code: i32,
    refresh_dict: bool,
    refresh_sync: bool,
    refresh_status: bool,
}

#[derive(Clone, Copy)]
struct PreviewTransformMetrics {
    dpi: u32,
    popup_fit: f32,
    popup_drag_ref_w_px: f32,
    popup_drag_ref_h_px: f32,
    sb_fit: f32,
    sb_drag_ref_w_px: f32,
    sb_drag_ref_h_px: f32,
    stage_max_w: f32,
}

impl Default for PreviewTransformMetrics {
    fn default() -> Self {
        Self {
            dpi: 96,
            popup_fit: 1.0,
            popup_drag_ref_w_px: 360.0,
            popup_drag_ref_h_px: 76.0,
            sb_fit: 1.0,
            sb_drag_ref_w_px: 170.0,
            sb_drag_ref_h_px: 36.0,
            stage_max_w: 680.0,
        }
    }
}

struct PreviewAnimSnapshot {
    popup_state: PreviewPopupState,
    skin: SkinTokens,
    cfg: SkinConfig,
    pkg_and_dir: Option<(SkinPackage, PathBuf)>,
    dpi: u32,
    show_sb: bool,
    focus_statusbar: bool,
    popup_animated: bool,
    sb_animated: bool,
    start: Instant,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ShortcutCaptureTarget {
    None,
    AsciiMode,
    DeleteCandidate,
    Traditional,
    FullShape,
    ChinesePunct,
    Clipboard,
    PagePrev,
    PageNext,
    VoiceHoldKey,
    VoiceMode,
}

impl ShortcutCaptureTarget {
    fn from_id(id: &str) -> Self {
        match id {
            "ascii" => Self::AsciiMode,
            "delete" => Self::DeleteCandidate,
            "traditional" => Self::Traditional,
            "full_shape" => Self::FullShape,
            "chinese_punct" => Self::ChinesePunct,
            "clipboard" => Self::Clipboard,
            "page_prev" => Self::PagePrev,
            "page_next" => Self::PageNext,
            "voice_hold" => Self::VoiceHoldKey,
            "voice_mode" => Self::VoiceMode,
            _ => Self::None,
        }
    }

    fn label(self) -> &'static str {
        match self {
            Self::None => "",
            Self::AsciiMode => "中英切换",
            Self::DeleteCandidate => "删除候选词",
            Self::Traditional => "简繁切换",
            Self::FullShape => "半/全角切换",
            Self::ChinesePunct => "中/英文标点切换",
            Self::Clipboard => "剪贴板历史搜索",
            Self::PagePrev => "上一页翻页",
            Self::PageNext => "下一页翻页",
            Self::VoiceHoldKey => "长按说话键",
            Self::VoiceMode => "切换语音模式",
        }
    }
}

const MAX_PAGING_SHORTCUTS: usize = 8;

const PAGING_PRESETS: &[(&str, &str, &str)] = &[
    ("Minus", "Equal", "- / ="),
    ("Comma", "Period", ", / ."),
    ("BracketLeft", "BracketRight", "[ / ]"),
    ("PageUp", "PageDown", "PgUp / PgDn"),
    ("Up", "Down", "↑ / ↓"),
    ("Shift+Tab", "Tab", "Shift+Tab / Tab"),
];

struct AppState {
    settings: AppSettingsState,
    last_applied_fuzzy: BTreeSet<String>,
    last_applied_fuzzy_enabled: bool,
    last_applied_full_pinyin_abbrev: bool,
    last_applied_double_pinyin_abbrev: bool,
    last_applied_wubi_auto_select: bool,
    last_applied_wubi_auto_clear: String,
    last_applied_wubi_user_dict: bool,
    last_applied_wubi_auto_encode: bool,
    last_applied_wubi_single_char_first: bool,
    sync_conf: SyncConfState,
    cloud_logged_in: bool,
    cloud_auth_error: String,
    sync_busy: bool,
    sync_op_kind: String,
    phrases: Vec<QuickPhraseItem>,
    editing_phrase_index: Option<usize>,
    clipboard_entries: Rc<clipboard::ClipboardHistory>,
    clipboard_first: Option<usize>,
    clipboard_date: String,
    clipboard_query: String,
    clipboard_filter: ClipboardSourceFilter,
    clipboard_file_mtime: Option<std::time::SystemTime>,
    clipboard_focus_seq: i32,
    shortcut_capture: ShortcutCaptureTarget,
    pending_solo_mod: Option<&'static str>,
    output_buffer: String,
    stats_snap: StatsSnapshot,
    stats_request: u64,
    dict_request: u64,
    theme_refresh_pending: bool,
    thumbnails: RefCell<std::collections::HashMap<PathBuf, (std::time::SystemTime, slint::Image)>>,
    stats_subpage: String,
    selected_stat_date: String,
    calendar_year: i32,
    calendar_month: u32,
    calendar_open: bool,
    analysis_range_days: i32,
    analysis_selected_key: Option<String>,
    words_range_days: i32,
    words_selected_word: Option<String>,
    selected_device_stat: Option<String>,
    pending_delete_device: Option<(String, String)>,
    cached_avatar: Option<slint::Image>,
    toast_timer: Timer,
    fuzzy_deploy_timer: Timer,
    resize_cloud_timer: Timer,
    post_max_redraw_timer: Timer,
    rename_sweep_timer: Timer,
    last_sys_theme: crate::skin_settings::SystemThemeState,
    update_state: UpdateState,
    update_dialog_visible: bool,
    update_busy: bool,
    update_cancel: Arc<AtomicBool>,
    grammar_disk: WanxiangDiskStatus,
    grammar_ui: GrammarUiState,
    grammar_busy: bool,
    grammar_cancel: Arc<AtomicBool>,
    guess_disk: GuessDiskStatus,
    guess_ui: GuessUiState,
    guess_busy: bool,
    guess_cancel: Arc<AtomicBool>,
    npu_probe: NpuProbeOutcome,
    npu_probing: bool,
    npu_clearing: bool,
    npu_reprobe_pending: bool,
    npu_reprobe_toast: bool,
    npu_probe_gen: u64,
    npu_probed_once: bool,
    voice_models_disk: std::collections::HashMap<&'static str, VoiceModelDiskStatus>,
    voice_models_ui: std::collections::HashMap<&'static str, VoiceModelUiState>,
    voice_active_op_model: Option<&'static str>,
    voice_cancel: Arc<AtomicBool>,
    voice_mic_devices: Vec<MicDeviceEntry>,
    voice_mic_hint: String,
    voice_mic_testing: bool,
    voice_mic_level: f32,
    voice_mic_handle: MicTestHandle,
    voice_online_testing: bool,
    voice_online_test_status: String,
    voice_online_test_error: bool,
    voice_polish_testing: bool,
    voice_polish_test_status: String,
    voice_polish_test_error: bool,
    voice_correction_rules: String,
    installed_skins: Vec<InstalledSkin>,
    editor_pkg: Option<SkinPackage>,
    editor_dir: Option<PathBuf>,
    editor_scheme: String,
    preview_anim_timer: RefCell<Timer>,
    d2d_preview: Rc<RefCell<D2dPreviewRenderer>>,
    preview_metrics: Cell<PreviewTransformMetrics>,
    preview_anim_snapshot: Rc<RefCell<Option<PreviewAnimSnapshot>>>,
}

impl AppState {
    fn load() -> Self {
        let settings = load_app_settings_from_file(&settings_file_path());
        let last_applied_fuzzy = settings.core.fuzzy_rules.clone();
        let last_applied_fuzzy_enabled = settings.core.fuzzy_enabled;
        let last_applied_full_pinyin_abbrev = settings.core.full_pinyin_abbrev;
        let last_applied_double_pinyin_abbrev = settings.core.double_pinyin_abbrev;
        let last_applied_wubi_auto_select = settings.core.wubi_auto_select;
        let last_applied_wubi_auto_clear = settings.core.wubi_auto_clear.clone();
        let last_applied_wubi_user_dict = settings.core.wubi_user_dict;
        let last_applied_wubi_auto_encode = settings.core.wubi_auto_encode;
        let last_applied_wubi_single_char_first = settings.core.wubi_single_char_first;
        let sync_conf = load_sync_conf_from_file(&sync_config_file_path());
        let cloud_logged_in = is_cloud_logged_in(&sync_conf);
        let phrases = load_phrases_from_file(&phrases_file_path());
        let today_str = default_today();
        let stats_snap = load_stats_snapshot(&typing_stats_dir(), &today_str);
        let (cal_year, cal_month) = parse_year_month(&today_str);
        let installed_skins = list_installed_skins(&skins_dir());
        let grammar_disk = inspect_wanxiang_status(&grammar_models_dir());
        let guess_disk = inspect_guess_status(&guess_models_dir());
        let speech_root = speech_models_dir();
        let mut voice_models_disk = std::collections::HashMap::new();
        let mut voice_models_ui = std::collections::HashMap::new();
        for spec in SPEECH_MODELS {
            voice_models_disk.insert(spec.id, inspect_model_status(&speech_root, spec));
            voice_models_ui.insert(spec.id, VoiceModelUiState::Idle);
        }
        let voice_correction_rules = load_voice_correction_rules(&voice_correction_rules_path());
        let voice_mic_devices = vec![MicDeviceEntry {
            label: "跟随系统默认".to_string(),
            value: String::new(),
            is_default: true,
        }];
        Self {
            settings,
            last_applied_fuzzy,
            last_applied_fuzzy_enabled,
            last_applied_full_pinyin_abbrev,
            last_applied_double_pinyin_abbrev,
            last_applied_wubi_auto_select,
            last_applied_wubi_auto_clear,
            last_applied_wubi_user_dict,
            last_applied_wubi_auto_encode,
            last_applied_wubi_single_char_first,
            sync_conf,
            cloud_logged_in,
            cloud_auth_error: String::new(),
            sync_busy: false,
            sync_op_kind: String::new(),
            phrases,
            editing_phrase_index: None,
            clipboard_entries: Rc::default(),
            clipboard_first: None,
            clipboard_date: String::new(),
            clipboard_query: String::new(),
            clipboard_filter: ClipboardSourceFilter::All,
            clipboard_file_mtime: None,
            clipboard_focus_seq: 0,
            shortcut_capture: ShortcutCaptureTarget::None,
            pending_solo_mod: None,
            output_buffer: String::new(),
            stats_snap,
            stats_request: 0,
            dict_request: 0,
            theme_refresh_pending: false,
            thumbnails: RefCell::default(),
            stats_subpage: "overview".to_string(),
            selected_stat_date: today_str,
            calendar_year: cal_year,
            calendar_month: cal_month,
            calendar_open: false,
            analysis_range_days: 1,
            analysis_selected_key: None,
            words_range_days: 1,
            words_selected_word: None,
            selected_device_stat: None,
            pending_delete_device: None,
            cached_avatar: load_circular_user_avatar(),
            toast_timer: Timer::default(),
            fuzzy_deploy_timer: Timer::default(),
            resize_cloud_timer: Timer::default(),
            post_max_redraw_timer: Timer::default(),
            rename_sweep_timer: Timer::default(),
            last_sys_theme: query_system_theme_state(),
            update_state: UpdateState::Idle,
            update_dialog_visible: false,
            update_busy: false,
            update_cancel: Arc::new(AtomicBool::new(false)),
            grammar_disk,
            grammar_ui: GrammarUiState::Idle,
            grammar_busy: false,
            grammar_cancel: Arc::new(AtomicBool::new(false)),
            guess_disk,
            guess_ui: GuessUiState::Idle,
            guess_busy: false,
            guess_cancel: Arc::new(AtomicBool::new(false)),
            npu_probe: NpuProbeOutcome::default(),
            npu_probing: false,
            npu_clearing: false,
            npu_reprobe_pending: false,
            npu_reprobe_toast: false,
            npu_probe_gen: 0,
            npu_probed_once: false,
            voice_models_disk,
            voice_models_ui,
            voice_active_op_model: None,
            voice_cancel: Arc::new(AtomicBool::new(false)),
            voice_mic_devices,
            voice_mic_hint: String::new(),
            voice_mic_testing: false,
            voice_mic_level: 0.0,
            voice_mic_handle: MicTestHandle::default(),
            voice_online_testing: false,
            voice_online_test_status: String::new(),
            voice_online_test_error: false,
            voice_polish_testing: false,
            voice_polish_test_status: String::new(),
            voice_polish_test_error: false,
            voice_correction_rules,
            installed_skins,
            editor_pkg: None,
            editor_dir: None,
            editor_scheme: "h1".to_string(),
            preview_anim_timer: RefCell::new(Timer::default()),
            d2d_preview: Rc::new(RefCell::new(D2dPreviewRenderer::default())),
            preview_metrics: Cell::new(PreviewTransformMetrics::default()),
            preview_anim_snapshot: Rc::new(RefCell::new(None)),
        }
    }
}

fn parse_year_month(date_iso: &str) -> (i32, u32) {
    if date_iso.len() >= 7 {
        let y = date_iso[0..4].parse::<i32>().unwrap_or(2026);
        let m = date_iso[5..7].parse::<u32>().unwrap_or(1).clamp(1, 12);
        return (y, m);
    }
    (2026, 1)
}

fn show_toast(ui: &AppWindow, state: &mut AppState, msg: &str) {
    ui.set_toast_message(SharedString::from(msg));
    let weak = ui.as_weak();
    state
        .toast_timer
        .start(TimerMode::SingleShot, Duration::from_millis(3200), move || {
            if let Some(win) = weak.upgrade() {
                win.set_toast_message(SharedString::default());
            }
        });
}

fn append_output(ui: &AppWindow, state: &mut AppState, text: &str) {
    if text.is_empty() {
        return;
    }
    if !state.output_buffer.is_empty() && !state.output_buffer.ends_with('\n') {
        state.output_buffer.push('\n');
    }
    state.output_buffer.push_str(text);
    if state.output_buffer.len() > 32_768 {
        let keep_from = state.output_buffer.len() - 24_576;
        let boundary = state
            .output_buffer
            .char_indices()
            .find(|(idx, _)| *idx >= keep_from)
            .map(|(idx, _)| idx)
            .unwrap_or(0);
        state.output_buffer.drain(..boundary);
    }
    ui.set_log_text(SharedString::from(&state.output_buffer));
}

fn effective_ui_skin(state: &AppState) -> SkinConfig {
    if !USES_FCITX5_SKIN || state.settings.skin.linux_enabled {
        state.settings.skin.clone()
    } else {
        // Linux settings app follows the desktop light/dark theme when Fcitx5 takeover is off.
        let mut cfg = SkinConfig::default();
        cfg.mode = "system".to_string();
        cfg.follow_accent = true;
        cfg
    }
}

fn ensure_linux_skin_enabled(state: &mut AppState) {
    if USES_FCITX5_SKIN && !state.settings.skin.linux_enabled {
        state.settings.skin.linux_enabled = true;
    }
}

fn active_installed_skin(state: &AppState) -> Option<&InstalledSkin> {
    let pkg_id = state.settings.skin.package.trim();
    if pkg_id.is_empty() {
        return None;
    }
    state
        .installed_skins
        .iter()
        .find(|s| s.package.id == pkg_id)
}

fn apply_theme_and_skin(ui: &AppWindow, state: &AppState) {
    let sys = if IS_WINDOWS { query_system_theme_state() } else { state.last_sys_theme };
    let eff_skin = effective_ui_skin(state);
    let dark = resolve_is_dark(&eff_skin, sys);
    let sc = resolve_effective_scheme(&eff_skin, sys);
    let skin = resolve_effective_skin(&eff_skin, sys);

    let theme = ui.global::<Theme>();
    theme.set_dark(dark);
    theme.set_primary(argb_to_slint(sc.primary));
    theme.set_on_primary(argb_to_slint(sc.on_primary));
    theme.set_primary_container(argb_to_slint(sc.primary_container));
    theme.set_on_primary_container(argb_to_slint(sc.on_primary_container));
    theme.set_secondary_container(argb_to_slint(sc.secondary_container));
    theme.set_on_secondary_container(argb_to_slint(sc.on_secondary_container));
    theme.set_surface(argb_to_slint(sc.surface));
    theme.set_surface_container_lowest(argb_to_slint(sc.surface_container_lowest));
    theme.set_surface_container_low(argb_to_slint(sc.surface_container_low));
    theme.set_surface_container(argb_to_slint(sc.surface_container));
    theme.set_surface_container_high(argb_to_slint(sc.surface_container_high));
    theme.set_surface_container_highest(argb_to_slint(sc.surface_container_highest));
    theme.set_on_surface(argb_to_slint(sc.on_surface));
    theme.set_on_surface_variant(argb_to_slint(sc.on_surface_variant));
    theme.set_outline(argb_to_slint(sc.outline));
    theme.set_outline_variant(argb_to_slint(sc.outline_variant));
    theme.set_rail_bg(argb_to_slint(sc.rail_bg()));
    theme.set_card_bg(argb_to_slint(sc.card_bg()));
    if dark {
        theme.set_error(argb_to_slint(0xFFFF_B4AB));
        theme.set_error_container(argb_to_slint(0xFF93_000A));
        theme.set_on_error_container(argb_to_slint(0xFFFF_DAD6));
    } else {
        theme.set_error(argb_to_slint(0xFFBA_1A1A));
        theme.set_error_container(argb_to_slint(0xFFFF_DAD6));
        theme.set_on_error_container(argb_to_slint(0xFF41_0002));
    }

    // Live candidate popup preview tokens
    let m = skin.metrics;
    let border_col = if (skin.tokens.split_line >> 24) == 0 {
        skin.tokens.key_stroke
    } else {
        skin.tokens.split_line
    };
    let preedit_ink = readable_on(
        skin.effective_backdrop,
        if skin.font_color != 0 {
            skin.tokens.key_text
        } else {
            skin.tokens.candidate_text
        },
    );
    let ctrl_ink = readable_on(skin.effective_backdrop, skin.tokens.tool_icon);

    theme.set_preview_backdrop(argb_to_slint(skin.effective_backdrop));
    theme.set_preview_border(argb_to_slint(border_col));
    theme.set_preview_preedit_fg(argb_to_slint(preedit_ink));
    theme.set_preview_ctrl_fg(argb_to_slint(ctrl_ink));
    theme.set_preview_board_radius(m.effective_popup_board_radius_dp());
    theme.set_preview_pill_radius(m.effective_popup_pill_radius_dp());

    let dwm_rounded = apply_window_chrome(ui.window(), dark, sc.outline_variant);
    ui.set_dwm_rounded(dwm_rounded);

    if ui.get_active_tab() != 2 {
        // collect_input_edits also reads these before the appearance page has been shown.
        ui.set_skin_font_ch_text(SharedString::from(&state.settings.skin.font_ch));
        ui.set_skin_font_en_text(SharedString::from(&state.settings.skin.font_en));
        if ui.get_active_tab() == 0 {
            sync_stats_details(ui, state, sc);
        }
        return;
    }

    let using_package = !state.settings.skin.package.trim().is_empty()
        && state
            .installed_skins
            .iter()
            .any(|s| s.package.id == state.settings.skin.package);

    // Preset cards (default + 7 BuiltinPresets + custom = 9 -> 3x3)
    let make_card = |id: &str, name: &str, card_skin: SkinTokens| -> PresetCardItem {
        let cm = card_skin.metrics;
        let base = pill_base(
            cm.candidate_pill_color,
            true,
            card_skin.tokens.candidate_highlight,
            card_skin.tokens.candidate_text,
        );
        let p_fill = pill_color(base, cm.candidate_pill_alpha, true);
        let p_ink = pill_ink(
            p_fill,
            card_skin.effective_backdrop,
            card_skin.tokens.candidate_highlight,
        );
        PresetCardItem {
            id: SharedString::from(id),
            name: SharedString::from(name),
            bg: argb_to_slint(card_skin.effective_backdrop),
            pill_bg: argb_to_slint(p_fill),
            pill_fg: argb_to_slint(p_ink),
            accent: argb_to_slint(card_skin.tokens.accent_key),
            selected: !using_package && state.settings.skin.preset == id,
        }
    };

    let def_seed = if state.settings.skin.follow_accent && sys.has_accent {
        sys.accent_argb
    } else {
        DEFAULT_SEED
    };
    let mut presets = Vec::with_capacity(9);
    presets.push(make_card(
        "default",
        "默认",
        SkinTokens::from_seed(def_seed, dark, None),
    ));
    for p in BUILTIN_PRESETS.iter().filter(|p| p.id != "peach") {
        presets.push(make_card(
            p.id,
            p.name,
            SkinTokens::from_preset(p.id, dark, DEFAULT_SEED),
        ));
    }
    presets.push(make_card(
        "custom",
        "自定义颜色",
        SkinTokens::from_seed(state.settings.skin.seed, dark, None),
    ));
    ui.set_preset_row_0(ModelRc::new(VecModel::from(presets[0..3].to_vec())));
    ui.set_preset_row_1(ModelRc::new(VecModel::from(presets[3..6].to_vec())));
    ui.set_preset_row_2(ModelRc::new(VecModel::from(presets[6..9].to_vec())));

    let is_custom = !using_package && state.settings.skin.preset == "custom";
    ui.set_skin_is_custom(is_custom);
    ui.set_custom_seed_hex_text(SharedString::from(format!(
        "#{:06X}",
        state.settings.skin.seed & 0x00FF_FFFF
    )));

    // 12 Color Seed swatches (shown when "自定义颜色" is active)
    let swatches: Vec<ColorSwatchItem> = PALETTE_SEED_PRESETS
        .iter()
        .map(|&seed| {
            let hex = format_skin_seed_hex(seed);
            let uia_name = format!("主题色 #{:06X}", seed & 0x00FF_FFFF);
            let selected = is_custom && state.settings.skin.seed == seed;
            ColorSwatchItem {
                seed_hex: SharedString::from(hex),
                uia_name: SharedString::from(uia_name),
                swatch_color: argb_to_slint(seed),
                check_color: argb_to_slint(readable_on(seed, 0xFFFF_FFFF)),
                selected,
            }
        })
        .collect();
    ui.set_swatches(ModelRc::new(VecModel::from(swatches)));

    sync_appearance_to_ui(ui, state);
}

fn rgba_to_slint_image(img: &image::RgbaImage) -> slint::Image {
    let (w, h) = img.dimensions();
    if w == 0 || h == 0 {
        return slint::Image::default();
    }
    let buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(img.as_raw(), w, h);
    slint::Image::from_rgba8(buf)
}

fn load_skin_thumbnail(state: &AppState, skin: &InstalledSkin) -> Option<slint::Image> {
    let candidates = [
        skin.package.square_preview_image.as_str(),
        skin.package.preview_image.as_str(),
        skin.package.horizontal_combined.image.as_str(),
        skin.package.vertical_combined.image.as_str(),
        skin.package.horizontal_split.candidate_image.as_str(),
    ];
    for rel in candidates {
        if rel.is_empty() {
            continue;
        }
        if let Some(path) = safe_asset_path(&skin.dir, rel) {
            let modified = file_modified_time(&path);
            if let Some((stamp, image)) = state.thumbnails.borrow().get(&path) {
                if Some(*stamp) == modified {
                    return Some(image.clone());
                }
            }
            if let Ok(im) = image::open(&path) {
                let thumb = rgba_to_slint_image(&im.thumbnail(144, 92).to_rgba8());
                if let Some(stamp) = modified {
                    state.thumbnails.borrow_mut().insert(path, (stamp, thumb.clone()));
                }
                return Some(thumb);
            }
        }
    }
    None
}

fn preview_stage_max_width(ui: &AppWindow) -> f32 {
    let sf = ui.window().scale_factor().max(0.5);
    let win_w = ui.window().size().width as f32 / sf;
    let base = if win_w > 400.0 { win_w } else { 980.0 };
    // Rail (192) + page padding (44) + card padding (36) + stage padding (28)
    (base - 300.0).clamp(400.0, 960.0)
}

fn preview_window_dpi(ui: &AppWindow) -> u32 {
    let sf = ui.window().scale_factor();
    let eff = if sf > 0.25 { sf } else { 1.0 };
    (eff * 96.0).round().clamp(96.0, 288.0) as u32
}

fn build_preview_popup_state(state: &AppState, force_embed: Option<bool>) -> PreviewPopupState {
    const SAMPLES: [(&str, &str); 9] = [
        ("你好", "nǐ hǎo"),
        ("你哈", "nǐ hā"),
        ("拟好", "nǐ hǎo"),
        ("泥嚎", "ní háo"),
        ("逆号", "nì hào"),
        ("尼", "ní"),
        ("泥", "ní"),
        ("逆", "nì"),
        ("腻", "nì"),
    ];
    let embed = force_embed.unwrap_or(state.settings.core.embed_preedit);
    let show_py = state.settings.core.show_pinyin;
    let count = state.settings.core.page_size.clamp(1, 9) as usize;
    PreviewPopupState {
        preedit: if embed {
            String::new()
        } else {
            "ni'hao".to_string()
        },
        candidates: SAMPLES
            .iter()
            .take(count)
            .map(|(w, py)| PreviewCandidate {
                text: (*w).to_string(),
                comment: if show_py {
                    (*py).to_string()
                } else {
                    String::new()
                },
            })
            .collect(),
        has_prev_page: false,
        has_next_page: true,
        ascii_mode: false,
    }
}

fn editor_scheme_display_label(scheme: &str) -> &'static str {
    match scheme {
        "v1" => "竖排合窗 (V1)",
        "h2" => "横排候选 (H2)",
        "v2" => "竖排候选 (V2)",
        "statusbar" => "悬浮状态栏",
        _ => "横排合窗 (H1)",
    }
}

fn scheme_transform_info(pkg: &SkinPackage, scheme: &str) -> (bool, ImageFitMode, f32, f32, f32, f32) {
    match scheme {
        "v1" => {
            let sc = &pkg.vertical_combined;
            (
                !sc.image.trim().is_empty(),
                sc.image_mode,
                sc.image_scale,
                sc.image_offset_x,
                sc.image_offset_y,
                sc.image_opacity,
            )
        }
        "h2" => {
            let sc = &pkg.horizontal_split;
            (
                !sc.candidate_image.trim().is_empty(),
                sc.candidate_image_mode,
                sc.candidate_image_scale,
                sc.candidate_image_offset_x,
                sc.candidate_image_offset_y,
                sc.candidate_image_opacity,
            )
        }
        "v2" => {
            let sc = &pkg.vertical_split;
            (
                !sc.candidate_image.trim().is_empty(),
                sc.candidate_image_mode,
                sc.candidate_image_scale,
                sc.candidate_image_offset_x,
                sc.candidate_image_offset_y,
                sc.candidate_image_opacity,
            )
        }
        "statusbar" => {
            let sb = &pkg.status_bar;
            (
                !sb.image.trim().is_empty(),
                sb.image_mode,
                sb.image_scale,
                sb.image_offset_x,
                sb.image_offset_y,
                sb.image_opacity,
            )
        }
        _ => {
            let sc = &pkg.horizontal_combined;
            (
                !sc.image.trim().is_empty(),
                sc.image_mode,
                sc.image_scale,
                sc.image_offset_x,
                sc.image_offset_y,
                sc.image_opacity,
            )
        }
    }
}

fn scheme_transform_mut<'a>(
    pkg: &'a mut SkinPackage,
    scheme: &str,
) -> (bool, &'a mut ImageFitMode, &'a mut f32, &'a mut f32, &'a mut f32, &'a mut f32) {
    match scheme {
        "v1" => {
            let sc = &mut pkg.vertical_combined;
            let has = !sc.image.trim().is_empty();
            (
                has,
                &mut sc.image_mode,
                &mut sc.image_scale,
                &mut sc.image_offset_x,
                &mut sc.image_offset_y,
                &mut sc.image_opacity,
            )
        }
        "h2" => {
            let sc = &mut pkg.horizontal_split;
            let has = !sc.candidate_image.trim().is_empty();
            (
                has,
                &mut sc.candidate_image_mode,
                &mut sc.candidate_image_scale,
                &mut sc.candidate_image_offset_x,
                &mut sc.candidate_image_offset_y,
                &mut sc.candidate_image_opacity,
            )
        }
        "v2" => {
            let sc = &mut pkg.vertical_split;
            let has = !sc.candidate_image.trim().is_empty();
            (
                has,
                &mut sc.candidate_image_mode,
                &mut sc.candidate_image_scale,
                &mut sc.candidate_image_offset_x,
                &mut sc.candidate_image_offset_y,
                &mut sc.candidate_image_opacity,
            )
        }
        "statusbar" => {
            let sb = &mut pkg.status_bar;
            let has = !sb.image.trim().is_empty();
            (
                has,
                &mut sb.image_mode,
                &mut sb.image_scale,
                &mut sb.image_offset_x,
                &mut sb.image_offset_y,
                &mut sb.image_opacity,
            )
        }
        _ => {
            let sc = &mut pkg.horizontal_combined;
            let has = !sc.image.trim().is_empty();
            (
                has,
                &mut sc.image_mode,
                &mut sc.image_scale,
                &mut sc.image_offset_x,
                &mut sc.image_offset_y,
                &mut sc.image_opacity,
            )
        }
    }
}

fn sync_editor_transform_controls_to_ui(ui: &AppWindow, pkg: &SkinPackage, scheme: &str) {
    let (has_img, mode, scale, _ox, _oy, opacity) = scheme_transform_info(pkg, scheme);
    let (min_s, max_s) = match mode {
        ImageFitMode::Cover => (0.2f32, 4.0f32),
        ImageFitMode::NineSlice => (0.35f32, 2.5f32),
    };
    let clamped_s = scale.clamp(min_s, max_s);
    let clamped_op = opacity.clamp(0.1, 1.0);
    ui.set_editor_can_transform(has_img);
    ui.set_editor_scheme_label(SharedString::from(editor_scheme_display_label(scheme)));
    ui.set_editor_image_mode(SharedString::from(match mode {
        ImageFitMode::Cover => "cover",
        ImageFitMode::NineSlice => "nine_slice",
    }));
    ui.set_editor_image_scale_min(min_s);
    ui.set_editor_image_scale_max(max_s);
    ui.set_editor_image_scale(clamped_s);
    ui.set_editor_image_scale_text(SharedString::from(format!(
        "{}%",
        (clamped_s * 100.0).round() as i32
    )));
    ui.set_editor_image_opacity(clamped_op);
    ui.set_editor_image_opacity_text(SharedString::from(format!(
        "{}%",
        (clamped_op * 100.0).round() as i32
    )));
}

fn sync_editor_color_swatches(ui: &AppWindow, pkg: &SkinPackage) {
    let preview_col = |hex: &str, fallback: u32| -> slint::Color {
        argb_to_slint(parse_hex_argb(hex).unwrap_or(fallback))
    };
    ui.set_editor_bg_preview(preview_col(&pkg.display.background_color, 0));
    ui.set_editor_border_preview(preview_col(&pkg.display.border_color, 0));
    ui.set_editor_pinyin_preview(preview_col(&pkg.display.pinyin_color, 0xFF19_1B23));
    ui.set_editor_first_preview(preview_col(
        &pkg.display.first_candidate_color,
        0xFF45_5D97,
    ));
    ui.set_editor_cand_preview(preview_col(&pkg.display.candidate_color, 0xFF19_1B23));
    ui.set_editor_comment_preview(preview_col(&pkg.display.comment_color, 0xFF45_5D97));
}

fn render_live_preview_frame(
    ui: &AppWindow,
    state: &AppState,
    restart_anim: bool,
) {
    if restart_anim {
        state.preview_anim_timer.borrow().stop();
    }

    let editing = state.editor_pkg.is_some() && state.editor_dir.is_some();
    let focus_statusbar = editing && state.editor_scheme == "statusbar";
    ui.set_preview_focus_statusbar(focus_statusbar);

    let mut cfg = state.settings.skin.clone();
    if !HAS_NATIVE_POPUP_SKIN {
        cfg.window_mode = "combined".to_string();
    }
    let mut force_embed = None;
    if editing {
        match state.editor_scheme.as_str() {
            "v1" => {
                cfg.orientation = "vertical".to_string();
                cfg.window_mode = "combined".to_string();
                force_embed = Some(false);
            }
            "h2" => {
                cfg.orientation = "horizontal".to_string();
                cfg.window_mode = "split".to_string();
                force_embed = Some(true);
            }
            "v2" => {
                cfg.orientation = "vertical".to_string();
                cfg.window_mode = "split".to_string();
                force_embed = Some(true);
            }
            "statusbar" => {}
            _ => {
                cfg.orientation = "horizontal".to_string();
                cfg.window_mode = "combined".to_string();
                force_embed = Some(false);
            }
        }
        // While authoring a skin package, show the package's true defaults unobstructed
        // by user-level global overrides so live color/font/radius edits match what saves.
        cfg.font_size = 0;
        cfg.board_radius = -1;
        cfg.pill_radius = -1;
        cfg.border_width_x10 = -1;
        cfg.candidate_gap = -1;
        cfg.color_bg = 0;
        cfg.color_border = 0;
        cfg.color_pinyin = 0;
        cfg.color_first = 0;
        cfg.color_candidate = 0;
        cfg.color_number = 0;
        cfg.color_comment = 0;
        cfg.color_pill = 0;
    }

    let active_installed = if !editing && !cfg.package.is_empty() {
        state
            .installed_skins
            .iter()
            .find(|s| s.package.id == cfg.package)
    } else {
        None
    };

    let pkg_and_dir: Option<(&SkinPackage, &Path)> = if editing {
        match (&state.editor_pkg, &state.editor_dir) {
            (Some(pkg), Some(dir)) => Some((pkg, dir.as_path())),
            _ => None,
        }
    } else {
        active_installed.map(|ins| (&ins.package, ins.dir.as_path()))
    };

    let title = if let Some((pkg, _)) = pkg_and_dir {
        if !editing && !pkg.has_any_candidate_image() && !pkg.status_bar.has_content() {
            format!("{}（未设置背景图）", pkg.name)
        } else {
            pkg.name.clone()
        }
    } else if cfg.preset == "default" {
        "默认主题".to_string()
    } else if cfg.preset == "custom" {
        "自定义颜色".to_string()
    } else {
        BUILTIN_PRESETS
            .iter()
            .find(|p| p.id == cfg.preset)
            .map(|p| p.name)
            .unwrap_or("默认主题")
            .to_string()
    };
    ui.set_active_skin_title(SharedString::from(title));

    let sys = state.last_sys_theme;
    let skin = resolve_effective_skin(&cfg, sys);
    let popup_state = build_preview_popup_state(state, force_embed);
    let dpi = preview_window_dpi(ui);
    let stage_w = preview_stage_max_width(ui);

    let pkg_has_sb = pkg_and_dir
        .map(|(p, _)| p.status_bar.has_content())
        .unwrap_or(false);
    let show_sb = HAS_NATIVE_POPUP_SKIN
        && (focus_statusbar || (!editing && (pkg_has_sb || cfg.statusbar_mode == "always")));

    let elapsed_ms = if restart_anim {
        0
    } else {
        state
            .preview_anim_snapshot
            .borrow()
            .as_ref()
            .map(|s| s.start.elapsed().as_millis() as u64)
            .unwrap_or(0)
    };

    let mut metrics = PreviewTransformMetrics {
        dpi,
        stage_max_w: stage_w,
        ..state.preview_metrics.get()
    };

    let mut popup_animated = false;
    let mut sb_animated = false;
    let mut frame_delay_ms = 100u32;

    {
        let mut renderer = state.d2d_preview.borrow_mut();

        if !focus_statusbar {
            if let Some(frame) =
                renderer.render_popup(&popup_state, &skin, &cfg, pkg_and_dir, dpi, elapsed_ms)
            {
                let max_popup_w = if show_sb {
                    (stage_w - 156.0).max(260.0)
                } else {
                    stage_w
                };
                let max_popup_h = if editing { 184.0f32 } else { 172.0f32 };
                let fit = (max_popup_w / frame.logical_w.max(1.0))
                    .min(max_popup_h / frame.logical_h.max(1.0))
                    .min(1.0);
                ui.set_preview_has_rendered(true);
                ui.set_preview_bg_image(frame.image);
                ui.set_preview_bg_width((frame.logical_w * fit).max(1.0));
                ui.set_preview_bg_height((frame.logical_h * fit).max(1.0));
                metrics.popup_fit = fit;
                metrics.popup_drag_ref_w_px = frame.drag_ref_w_px.max(1.0);
                metrics.popup_drag_ref_h_px = frame.drag_ref_h_px.max(1.0);
                if frame.is_animated {
                    popup_animated = true;
                    frame_delay_ms = frame.frame_delay_ms;
                }
            } else {
                ui.set_preview_has_rendered(false);
                ui.set_preview_bg_width(360.0);
                ui.set_preview_bg_height(72.0);
            }
        }

        if show_sb {
            if let Some(sb) = renderer.render_statusbar(&skin, &cfg, pkg_and_dir, dpi, elapsed_ms) {
                let max_sb_w = if focus_statusbar {
                    stage_w.min(480.0)
                } else {
                    136.0f32
                };
                let max_sb_h = if focus_statusbar { 164.0f32 } else { 112.0f32 };
                let sfit = (max_sb_w / sb.logical_w.max(1.0))
                    .min(max_sb_h / sb.logical_h.max(1.0))
                    .min(1.0);
                ui.set_preview_has_statusbar_image(true);
                ui.set_preview_statusbar_image(sb.image);
                ui.set_preview_statusbar_width((sb.logical_w * sfit).max(1.0));
                ui.set_preview_statusbar_height((sb.logical_h * sfit).max(1.0));
                metrics.sb_fit = sfit;
                metrics.sb_drag_ref_w_px = sb.drag_ref_w_px.max(1.0);
                metrics.sb_drag_ref_h_px = sb.drag_ref_h_px.max(1.0);
                if sb.is_animated {
                    if !popup_animated {
                        frame_delay_ms = sb.frame_delay_ms;
                    } else {
                        frame_delay_ms = frame_delay_ms.min(sb.frame_delay_ms);
                    }
                    sb_animated = true;
                }
            } else {
                ui.set_preview_has_statusbar_image(false);
            }
        } else {
            ui.set_preview_has_statusbar_image(false);
        }
    }

    state.preview_metrics.set(metrics);

    if popup_animated || sb_animated {
        let start = if restart_anim {
            Instant::now()
        } else {
            state
                .preview_anim_snapshot
                .borrow()
                .as_ref()
                .map(|s| s.start)
                .unwrap_or_else(Instant::now)
        };
        *state.preview_anim_snapshot.borrow_mut() = Some(PreviewAnimSnapshot {
            popup_state,
            skin,
            cfg,
            pkg_and_dir: pkg_and_dir.map(|(p, d)| (p.clone(), d.to_path_buf())),
            dpi,
            show_sb,
            focus_statusbar,
            popup_animated,
            sb_animated,
            start,
        });

        if restart_anim {
            let interval_ms = frame_delay_ms.clamp(40, 500);
            let weak = ui.as_weak();
            let renderer_rc = Rc::clone(&state.d2d_preview);
            let snap_rc = Rc::clone(&state.preview_anim_snapshot);
            state.preview_anim_timer.borrow().start(
                TimerMode::Repeated,
                Duration::from_millis(interval_ms as u64),
                move || {
                    let Some(win) = weak.upgrade() else { return };
                    if win.get_active_tab() != 2 {
                        return;
                    }
                    let snap_ref = snap_rc.borrow();
                    let Some(snap) = snap_ref.as_ref() else { return };
                    let elapsed = snap.start.elapsed().as_millis() as u64;
                    let pkg_pair = snap
                        .pkg_and_dir
                        .as_ref()
                        .map(|(p, d)| (p, d.as_path()));
                    let mut renderer = renderer_rc.borrow_mut();
                    if snap.popup_animated && !snap.focus_statusbar {
                        if let Some(frame) = renderer.render_popup(
                            &snap.popup_state,
                            &snap.skin,
                            &snap.cfg,
                            pkg_pair,
                            snap.dpi,
                            elapsed,
                        ) {
                            win.set_preview_bg_image(frame.image);
                        }
                    }
                    if snap.sb_animated && snap.show_sb {
                        if let Some(sb) = renderer.render_statusbar(
                            &snap.skin,
                            &snap.cfg,
                            pkg_pair,
                            snap.dpi,
                            elapsed,
                        ) {
                            win.set_preview_statusbar_image(sb.image);
                        }
                    }
                },
            );
        }
    } else if restart_anim {
        *state.preview_anim_snapshot.borrow_mut() = None;
    }
}

fn sync_appearance_to_ui(ui: &AppWindow, state: &AppState) {
    let sk = &state.settings.skin;
    ui.set_linux_skin_enabled(sk.linux_enabled);
    if USES_FCITX5_SKIN {
        ui.set_linux_skin_status_text(SharedString::from(
            crate::fcitx5_theme::read_current_classicui_theme_summary(sk.linux_enabled),
        ));
    }
    ui.set_active_skin_package(SharedString::from(&sk.package));
    ui.set_skin_orientation(SharedString::from(&sk.orientation));
    ui.set_skin_window_mode(SharedString::from(&sk.window_mode));
    ui.set_skin_font_ch_text(SharedString::from(&sk.font_ch));
    ui.set_skin_font_en_text(SharedString::from(&sk.font_en));

    if sk.font_size > 0 {
        ui.set_skin_font_size_text(SharedString::from(format!("{} px", sk.font_size)));
        ui.set_skin_font_size_custom(true);
    } else {
        ui.set_skin_font_size_text(SharedString::from("自动"));
        ui.set_skin_font_size_custom(false);
    }
    ui.set_skin_scale_text(SharedString::from(format!("{}%", sk.scale_pct)));
    ui.set_skin_opacity_text(SharedString::from(format!("{}%", sk.opacity_pct)));

    if sk.board_radius >= 0 {
        ui.set_skin_board_radius_text(SharedString::from(format!("{} dp", sk.board_radius)));
        ui.set_skin_board_radius_custom(true);
    } else {
        ui.set_skin_board_radius_text(SharedString::from("自动"));
        ui.set_skin_board_radius_custom(false);
    }
    if sk.pill_radius >= 0 {
        ui.set_skin_pill_radius_text(SharedString::from(format!("{} dp", sk.pill_radius)));
        ui.set_skin_pill_radius_custom(true);
    } else {
        ui.set_skin_pill_radius_text(SharedString::from("自动"));
        ui.set_skin_pill_radius_custom(false);
    }
    if sk.border_width_x10 >= 0 {
        ui.set_skin_border_width_text(SharedString::from(format!(
            "{:.1} dp",
            sk.border_width_x10 as f32 / 10.0
        )));
        ui.set_skin_border_width_custom(true);
    } else {
        ui.set_skin_border_width_text(SharedString::from("自动"));
        ui.set_skin_border_width_custom(false);
    }
    if sk.candidate_gap >= 0 {
        ui.set_skin_candidate_gap_text(SharedString::from(format!("{} px", sk.candidate_gap)));
        ui.set_skin_candidate_gap_custom(true);
    } else {
        ui.set_skin_candidate_gap_text(SharedString::from("自动"));
        ui.set_skin_candidate_gap_custom(false);
    }

    ui.set_skin_number_format(SharedString::from(&sk.number_format));
    ui.set_skin_show_controls(SharedString::from(&sk.show_controls));
    ui.set_skin_statusbar_mode(SharedString::from(&sk.statusbar_mode));
    ui.set_skin_statusbar_opacity_text(SharedString::from(format!(
        "{}%",
        sk.statusbar_opacity_pct
    )));

    // Color overrides
    ui.set_ov_bg_text(SharedString::from(format_optional_argb(sk.color_bg)));
    ui.set_ov_bg_color(argb_to_slint(sk.color_bg));
    ui.set_ov_bg_set(sk.color_bg != 0);
    ui.set_ov_border_text(SharedString::from(format_optional_argb(sk.color_border)));
    ui.set_ov_border_color(argb_to_slint(sk.color_border));
    ui.set_ov_border_set(sk.color_border != 0);
    ui.set_ov_pinyin_text(SharedString::from(format_optional_argb(sk.color_pinyin)));
    ui.set_ov_pinyin_color(argb_to_slint(sk.color_pinyin));
    ui.set_ov_pinyin_set(sk.color_pinyin != 0);
    ui.set_ov_first_text(SharedString::from(format_optional_argb(sk.color_first)));
    ui.set_ov_first_color(argb_to_slint(sk.color_first));
    ui.set_ov_first_set(sk.color_first != 0);
    ui.set_ov_cand_text(SharedString::from(format_optional_argb(sk.color_candidate)));
    ui.set_ov_cand_color(argb_to_slint(sk.color_candidate));
    ui.set_ov_cand_set(sk.color_candidate != 0);
    ui.set_ov_num_text(SharedString::from(format_optional_argb(sk.color_number)));
    ui.set_ov_num_color(argb_to_slint(sk.color_number));
    ui.set_ov_num_set(sk.color_number != 0);
    ui.set_ov_comment_text(SharedString::from(format_optional_argb(sk.color_comment)));
    ui.set_ov_comment_color(argb_to_slint(sk.color_comment));
    ui.set_ov_comment_set(sk.color_comment != 0);
    ui.set_ov_pill_text(SharedString::from(format_optional_argb(sk.color_pill)));
    ui.set_ov_pill_color(argb_to_slint(sk.color_pill));
    ui.set_ov_pill_set(sk.color_pill != 0);

    // Drop thumbnails for removed packages, reuse the rest across edits and tab switches.
    state.thumbnails.borrow_mut().retain(|path, _| {
        state.installed_skins.iter().any(|skin| path.starts_with(&skin.dir))
    });
    ui.set_has_installed_skins(!state.installed_skins.is_empty());
    let skin_items: Vec<InstalledSkinItem> = state
        .installed_skins
        .iter()
        .map(|ins| {
            let badge = match ins.package.source_format.as_str() {
                "ssf" => "SSF 转换",
                "custom" => "自定义",
                _ => "晢珖皮肤",
            };
            let thumb = load_skin_thumbnail(state, ins);
            InstalledSkinItem {
                id: SharedString::from(&ins.package.id),
                name: SharedString::from(&ins.package.name),
                author: SharedString::from(&ins.package.author),
                source_badge: SharedString::from(badge),
                has_statusbar: ins.package.status_bar.has_content(),
                selected: sk.package == ins.package.id,
                has_thumb: thumb.is_some(),
                thumb: thumb.unwrap_or_default(),
            }
        })
        .collect();
    ui.set_installed_skins(ModelRc::new(VecModel::from(skin_items)));

    // Render 1:1 Direct2D/DirectWrite WYSIWYG live preview
    render_live_preview_frame(ui, state, true);
}

fn sync_editor_to_ui(ui: &AppWindow, state: &AppState) {
    let Some(pkg) = &state.editor_pkg else {
        ui.set_editor_open(false);
        ui.set_editor_can_transform(false);
        ui.set_preview_focus_statusbar(false);
        return;
    };
    ui.set_editor_open(true);
    ui.set_editor_skin_id(SharedString::from(&pkg.id));
    ui.set_editor_name(SharedString::from(&pkg.name));
    ui.set_editor_author(SharedString::from(&pkg.author));
    ui.set_editor_desc(SharedString::from(&pkg.description));
    ui.set_editor_scheme(SharedString::from(&state.editor_scheme));

    ui.set_editor_font_size(SharedString::from(pkg.display.font_size.to_string()));
    ui.set_editor_board_radius(SharedString::from(pkg.display.board_radius.to_string()));
    ui.set_editor_bg_hex(SharedString::from(&pkg.display.background_color));
    ui.set_editor_border_hex(SharedString::from(&pkg.display.border_color));
    ui.set_editor_pinyin_hex(SharedString::from(&pkg.display.pinyin_color));
    ui.set_editor_first_hex(SharedString::from(&pkg.display.first_candidate_color));
    ui.set_editor_cand_hex(SharedString::from(&pkg.display.candidate_color));
    ui.set_editor_comment_hex(SharedString::from(&pkg.display.comment_color));
    sync_editor_color_swatches(ui, pkg);
    sync_editor_transform_controls_to_ui(ui, pkg, &state.editor_scheme);

    let slice_str = |m: SliceMode| match m {
        SliceMode::Tile => "tile",
        SliceMode::Stretch => "stretch",
    };

    match state.editor_scheme.as_str() {
        "v1" => {
            let sc = &pkg.vertical_combined;
            ui.set_editor_image_label(SharedString::from(if sc.image.is_empty() {
                "未设置背景图"
            } else {
                sc.image.as_str()
            }));
            ui.set_editor_hslice_mode(SharedString::from(slice_str(sc.horizontal_slice.mode)));
            ui.set_editor_hslice_start(SharedString::from(sc.horizontal_slice.start.to_string()));
            ui.set_editor_hslice_end(SharedString::from(sc.horizontal_slice.end.to_string()));
            ui.set_editor_vslice_mode(SharedString::from(slice_str(sc.vertical_slice.mode)));
            ui.set_editor_vslice_start(SharedString::from(sc.vertical_slice.start.to_string()));
            ui.set_editor_vslice_end(SharedString::from(sc.vertical_slice.end.to_string()));
            ui.set_editor_pm_top(SharedString::from(sc.pinyin_margin.top.to_string()));
            ui.set_editor_pm_bottom(SharedString::from(sc.pinyin_margin.bottom.to_string()));
            ui.set_editor_pm_left(SharedString::from(sc.pinyin_margin.left.to_string()));
            ui.set_editor_pm_right(SharedString::from(sc.pinyin_margin.right.to_string()));
            ui.set_editor_cm_top(SharedString::from(sc.candidate_margin.top.to_string()));
            ui.set_editor_cm_bottom(SharedString::from(sc.candidate_margin.bottom.to_string()));
            ui.set_editor_cm_left(SharedString::from(sc.candidate_margin.left.to_string()));
            ui.set_editor_cm_right(SharedString::from(sc.candidate_margin.right.to_string()));
        }
        "h2" => {
            let sc = &pkg.horizontal_split;
            ui.set_editor_image_label(SharedString::from(if sc.candidate_image.is_empty() {
                "未设置背景图"
            } else {
                sc.candidate_image.as_str()
            }));
            ui.set_editor_hslice_mode(SharedString::from(slice_str(
                sc.candidate_horizontal_slice.mode,
            )));
            ui.set_editor_hslice_start(SharedString::from(
                sc.candidate_horizontal_slice.start.to_string(),
            ));
            ui.set_editor_hslice_end(SharedString::from(
                sc.candidate_horizontal_slice.end.to_string(),
            ));
            ui.set_editor_vslice_mode(SharedString::from(slice_str(
                sc.candidate_vertical_slice.mode,
            )));
            ui.set_editor_vslice_start(SharedString::from(
                sc.candidate_vertical_slice.start.to_string(),
            ));
            ui.set_editor_vslice_end(SharedString::from(
                sc.candidate_vertical_slice.end.to_string(),
            ));
            ui.set_editor_cm_top(SharedString::from(sc.candidate_margin.top.to_string()));
            ui.set_editor_cm_bottom(SharedString::from(sc.candidate_margin.bottom.to_string()));
            ui.set_editor_cm_left(SharedString::from(sc.candidate_margin.left.to_string()));
            ui.set_editor_cm_right(SharedString::from(sc.candidate_margin.right.to_string()));
        }
        "v2" => {
            let sc = &pkg.vertical_split;
            ui.set_editor_image_label(SharedString::from(if sc.candidate_image.is_empty() {
                "未设置背景图"
            } else {
                sc.candidate_image.as_str()
            }));
            ui.set_editor_hslice_mode(SharedString::from(slice_str(
                sc.candidate_horizontal_slice.mode,
            )));
            ui.set_editor_hslice_start(SharedString::from(
                sc.candidate_horizontal_slice.start.to_string(),
            ));
            ui.set_editor_hslice_end(SharedString::from(
                sc.candidate_horizontal_slice.end.to_string(),
            ));
            ui.set_editor_vslice_mode(SharedString::from(slice_str(
                sc.candidate_vertical_slice.mode,
            )));
            ui.set_editor_vslice_start(SharedString::from(
                sc.candidate_vertical_slice.start.to_string(),
            ));
            ui.set_editor_vslice_end(SharedString::from(
                sc.candidate_vertical_slice.end.to_string(),
            ));
            ui.set_editor_cm_top(SharedString::from(sc.candidate_margin.top.to_string()));
            ui.set_editor_cm_bottom(SharedString::from(sc.candidate_margin.bottom.to_string()));
            ui.set_editor_cm_left(SharedString::from(sc.candidate_margin.left.to_string()));
            ui.set_editor_cm_right(SharedString::from(sc.candidate_margin.right.to_string()));
        }
        "statusbar" => {
            ui.set_editor_image_label(SharedString::from(if pkg.status_bar.image.is_empty() {
                "未设置状态栏背景图"
            } else {
                pkg.status_bar.image.as_str()
            }));
        }
        _ => {
            let sc = &pkg.horizontal_combined;
            ui.set_editor_image_label(SharedString::from(if sc.image.is_empty() {
                "未设置背景图"
            } else {
                sc.image.as_str()
            }));
            ui.set_editor_hslice_mode(SharedString::from(slice_str(sc.horizontal_slice.mode)));
            ui.set_editor_hslice_start(SharedString::from(sc.horizontal_slice.start.to_string()));
            ui.set_editor_hslice_end(SharedString::from(sc.horizontal_slice.end.to_string()));
            ui.set_editor_vslice_mode(SharedString::from(slice_str(sc.vertical_slice.mode)));
            ui.set_editor_vslice_start(SharedString::from(sc.vertical_slice.start.to_string()));
            ui.set_editor_vslice_end(SharedString::from(sc.vertical_slice.end.to_string()));
            ui.set_editor_pm_top(SharedString::from(sc.pinyin_margin.top.to_string()));
            ui.set_editor_pm_bottom(SharedString::from(sc.pinyin_margin.bottom.to_string()));
            ui.set_editor_pm_left(SharedString::from(sc.pinyin_margin.left.to_string()));
            ui.set_editor_pm_right(SharedString::from(sc.pinyin_margin.right.to_string()));
            ui.set_editor_cm_top(SharedString::from(sc.candidate_margin.top.to_string()));
            ui.set_editor_cm_bottom(SharedString::from(sc.candidate_margin.bottom.to_string()));
            ui.set_editor_cm_left(SharedString::from(sc.candidate_margin.left.to_string()));
            ui.set_editor_cm_right(SharedString::from(sc.candidate_margin.right.to_string()));
        }
    }
}

fn collect_editor_from_ui(ui: &AppWindow, state: &mut AppState) {
    let Some(pkg) = state.editor_pkg.as_mut() else {
        return;
    };
    let name = ui.get_editor_name().trim().to_string();
    if !name.is_empty() {
        pkg.name = name;
    }
    pkg.author = ui.get_editor_author().trim().to_string();
    pkg.description = ui.get_editor_desc().trim().to_string();

    if let Ok(fs) = ui.get_editor_font_size().trim().parse::<i32>() {
        pkg.display.font_size = fs.clamp(10, 36);
    }
    if let Ok(rad) = ui.get_editor_board_radius().trim().parse::<i32>() {
        pkg.display.board_radius = rad.clamp(0, 28);
    }
    let bg_hex = ui.get_editor_bg_hex().trim().to_string();
    if bg_hex.is_empty() || parse_hex_argb(&bg_hex).is_some() {
        pkg.display.background_color = bg_hex;
    }
    let bd_hex = ui.get_editor_border_hex().trim().to_string();
    if bd_hex.is_empty() || parse_hex_argb(&bd_hex).is_some() {
        pkg.display.border_color = bd_hex;
    }
    if parse_hex_argb(ui.get_editor_pinyin_hex().as_str()).is_some() {
        pkg.display.pinyin_color = ui.get_editor_pinyin_hex().trim().to_string();
    }
    if parse_hex_argb(ui.get_editor_first_hex().as_str()).is_some() {
        pkg.display.first_candidate_color = ui.get_editor_first_hex().trim().to_string();
    }
    if parse_hex_argb(ui.get_editor_cand_hex().as_str()).is_some() {
        pkg.display.candidate_color = ui.get_editor_cand_hex().trim().to_string();
    }
    let com_hex = ui.get_editor_comment_hex().trim().to_string();
    if com_hex.is_empty() || parse_hex_argb(&com_hex).is_some() {
        pkg.display.comment_color = com_hex;
    }

    let parse_i = |s: SharedString, def: i32| s.trim().parse::<i32>().unwrap_or(def);
    let h_mode = if ui.get_editor_hslice_mode() == "tile" {
        SliceMode::Tile
    } else {
        SliceMode::Stretch
    };
    let v_mode = if ui.get_editor_vslice_mode() == "tile" {
        SliceMode::Tile
    } else {
        SliceMode::Stretch
    };
    let hs_start = parse_i(ui.get_editor_hslice_start(), 0).max(0);
    let hs_end = parse_i(ui.get_editor_hslice_end(), 0).max(0);
    let vs_start = parse_i(ui.get_editor_vslice_start(), 0).max(0);
    let vs_end = parse_i(ui.get_editor_vslice_end(), 0).max(0);

    match state.editor_scheme.as_str() {
        "v1" => {
            let sc = &mut pkg.vertical_combined;
            sc.horizontal_slice.mode = h_mode;
            sc.horizontal_slice.start = hs_start;
            sc.horizontal_slice.end = hs_end;
            sc.vertical_slice.mode = v_mode;
            sc.vertical_slice.start = vs_start;
            sc.vertical_slice.end = vs_end;
            sc.pinyin_margin.top = parse_i(ui.get_editor_pm_top(), sc.pinyin_margin.top);
            sc.pinyin_margin.bottom = parse_i(ui.get_editor_pm_bottom(), sc.pinyin_margin.bottom);
            sc.pinyin_margin.left = parse_i(ui.get_editor_pm_left(), sc.pinyin_margin.left);
            sc.pinyin_margin.right = parse_i(ui.get_editor_pm_right(), sc.pinyin_margin.right);
            sc.candidate_margin.top = parse_i(ui.get_editor_cm_top(), sc.candidate_margin.top);
            sc.candidate_margin.bottom =
                parse_i(ui.get_editor_cm_bottom(), sc.candidate_margin.bottom);
            sc.candidate_margin.left = parse_i(ui.get_editor_cm_left(), sc.candidate_margin.left);
            sc.candidate_margin.right =
                parse_i(ui.get_editor_cm_right(), sc.candidate_margin.right);
        }
        "h2" => {
            let sc = &mut pkg.horizontal_split;
            sc.candidate_horizontal_slice.mode = h_mode;
            sc.candidate_horizontal_slice.start = hs_start;
            sc.candidate_horizontal_slice.end = hs_end;
            sc.candidate_vertical_slice.mode = v_mode;
            sc.candidate_vertical_slice.start = vs_start;
            sc.candidate_vertical_slice.end = vs_end;
            sc.candidate_margin.top = parse_i(ui.get_editor_cm_top(), sc.candidate_margin.top);
            sc.candidate_margin.bottom =
                parse_i(ui.get_editor_cm_bottom(), sc.candidate_margin.bottom);
            sc.candidate_margin.left = parse_i(ui.get_editor_cm_left(), sc.candidate_margin.left);
            sc.candidate_margin.right =
                parse_i(ui.get_editor_cm_right(), sc.candidate_margin.right);
        }
        "v2" => {
            let sc = &mut pkg.vertical_split;
            sc.candidate_horizontal_slice.mode = h_mode;
            sc.candidate_horizontal_slice.start = hs_start;
            sc.candidate_horizontal_slice.end = hs_end;
            sc.candidate_vertical_slice.mode = v_mode;
            sc.candidate_vertical_slice.start = vs_start;
            sc.candidate_vertical_slice.end = vs_end;
            sc.candidate_margin.top = parse_i(ui.get_editor_cm_top(), sc.candidate_margin.top);
            sc.candidate_margin.bottom =
                parse_i(ui.get_editor_cm_bottom(), sc.candidate_margin.bottom);
            sc.candidate_margin.left = parse_i(ui.get_editor_cm_left(), sc.candidate_margin.left);
            sc.candidate_margin.right =
                parse_i(ui.get_editor_cm_right(), sc.candidate_margin.right);
        }
        "statusbar" => {}
        _ => {
            let sc = &mut pkg.horizontal_combined;
            sc.horizontal_slice.mode = h_mode;
            sc.horizontal_slice.start = hs_start;
            sc.horizontal_slice.end = hs_end;
            sc.vertical_slice.mode = v_mode;
            sc.vertical_slice.start = vs_start;
            sc.vertical_slice.end = vs_end;
            sc.pinyin_margin.top = parse_i(ui.get_editor_pm_top(), sc.pinyin_margin.top);
            sc.pinyin_margin.bottom = parse_i(ui.get_editor_pm_bottom(), sc.pinyin_margin.bottom);
            sc.pinyin_margin.left = parse_i(ui.get_editor_pm_left(), sc.pinyin_margin.left);
            sc.pinyin_margin.right = parse_i(ui.get_editor_pm_right(), sc.pinyin_margin.right);
            sc.candidate_margin.top = parse_i(ui.get_editor_cm_top(), sc.candidate_margin.top);
            sc.candidate_margin.bottom =
                parse_i(ui.get_editor_cm_bottom(), sc.candidate_margin.bottom);
            sc.candidate_margin.left = parse_i(ui.get_editor_cm_left(), sc.candidate_margin.left);
            sc.candidate_margin.right =
                parse_i(ui.get_editor_cm_right(), sc.candidate_margin.right);
        }
    }
}

fn open_folder_in_explorer(dir: &std::path::Path) {
    open_directory_in_file_manager(dir);
}

const HEATMAP_ROWS: [&[(&str, &str, f32)]; 4] = [
    &[
        ("Q", "Q", 1.0),
        ("W", "W", 1.0),
        ("E", "E", 1.0),
        ("R", "R", 1.0),
        ("T", "T", 1.0),
        ("Y", "Y", 1.0),
        ("U", "U", 1.0),
        ("I", "I", 1.0),
        ("O", "O", 1.0),
        ("P", "P", 1.0),
    ],
    &[
        ("A", "A", 1.0),
        ("S", "S", 1.0),
        ("D", "D", 1.0),
        ("F", "F", 1.0),
        ("G", "G", 1.0),
        ("H", "H", 1.0),
        ("J", "J", 1.0),
        ("K", "K", 1.0),
        ("L", "L", 1.0),
    ],
    &[
        ("Shift", "⇧", 1.4),
        ("Z", "Z", 1.0),
        ("X", "X", 1.0),
        ("C", "C", 1.0),
        ("V", "V", 1.0),
        ("B", "B", 1.0),
        ("N", "N", 1.0),
        ("M", "M", 1.0),
        ("退格", "⌫", 1.4),
    ],
    &[("，", "，", 1.1), ("空格", "空格", 4.6), ("。", "。", 1.1)],
];

fn build_heatmap_rows(
    stats: &TypingStats,
    sc: crate::skin_tokens::MaterialScheme,
    selected_key: Option<&str>,
) -> [ModelRc<HeatmapKeyItem>; 4] {
    let max_key = stats.key_counts.values().copied().max().unwrap_or(1).max(1);
    let build_row = |defs: &[(&str, &str, f32)]| -> ModelRc<HeatmapKeyItem> {
        let items: Vec<HeatmapKeyItem> = defs
            .iter()
            .map(|&(label, key_name, weight)| {
                let cnt = stats.key_counts.get(key_name).copied().unwrap_or(0);
                let is_selected = selected_key == Some(key_name);
                let is_dimmed = selected_key.is_some() && !is_selected;
                let bg = if is_selected {
                    sc.primary
                } else if cnt > 0 {
                    let ratio = ((cnt as f32) / (max_key as f32)).powf(0.75);
                    color_blend(sc.surface_container_highest, sc.primary, ratio * 0.85)
                } else {
                    sc.surface_container_high
                };
                let fg = if is_selected {
                    sc.on_primary
                } else {
                    readable_on(bg, sc.on_surface)
                };
                HeatmapKeyItem {
                    key_name: SharedString::from(key_name),
                    label: SharedString::from(label),
                    weight,
                    bg: argb_to_slint(bg),
                    fg: argb_to_slint(fg),
                    selected: is_selected,
                    dimmed: is_dimmed,
                }
            })
            .collect();
        ModelRc::new(VecModel::from(items))
    };
    [
        build_row(HEATMAP_ROWS[0]),
        build_row(HEATMAP_ROWS[1]),
        build_row(HEATMAP_ROWS[2]),
        build_row(HEATMAP_ROWS[3]),
    ]
}

fn display_key_label(key_name: &str) -> &str {
    match key_name {
        "⌫" => "退格",
        "⇧" => "Shift",
        other => other,
    }
}

fn chunk_word_items(chips: &[WordCloudItem], row_idx: usize, per_row: usize) -> ModelRc<WordCloudItem> {
    let start = row_idx * per_row;
    if start >= chips.len() {
        ModelRc::new(VecModel::from(Vec::new()))
    } else {
        let end = (start + per_row).min(chips.len());
        ModelRc::new(VecModel::from(chips[start..end].to_vec()))
    }
}

fn cloud_canvas_width(ui: &AppWindow) -> f32 {
    let sf = ui.window().scale_factor().max(0.5);
    let win_w = ui.window().size().width as f32 / sf;
    let base = if win_w > 400.0 { win_w } else { 980.0 };
    // Rail (192) + page padding (56) + card padding (36) + scrollbar margin (20)
    (base - 304.0).clamp(380.0, 740.0)
}

fn placed_cloud_to_model(layout: &word_cloud::WordCloudLayout) -> ModelRc<CloudPlacedWord> {
    let items: Vec<CloudPlacedWord> = layout
        .items
        .iter()
        .map(|p| CloudPlacedWord {
            word: SharedString::from(&p.word),
            x: p.x,
            y: p.y,
            width: p.width,
            height: p.height,
            font_px: p.font_px,
            font_weight: p.font_weight,
            text_color: argb_to_slint(p.color_argb),
            selected: p.selected,
            dimmed: p.dimmed,
        })
        .collect();
    ModelRc::new(VecModel::from(items))
}

fn sync_heatmap_and_words(
    ui: &AppWindow,
    stats: &TypingStats,
    sc: crate::skin_tokens::MaterialScheme,
) {
    let [r0, r1, r2, r3] = build_heatmap_rows(stats, sc, None);
    ui.set_heat_row_0(r0);
    ui.set_heat_row_1(r1);
    ui.set_heat_row_2(r2);
    ui.set_heat_row_3(r3);

    let typos = stats.top_typos(3);
    let typo_line = if typos.is_empty() {
        "常见改错：暂无".to_string()
    } else {
        let joined: Vec<String> = typos
            .iter()
            .map(|(kp, cnt)| format!("{} → {} ({cnt})", kp.typed, kp.intended))
            .collect();
        format!("常见改错：{}", joined.join("   ·   "))
    };
    ui.set_typos_text(SharedString::from(typo_line));

    let top_words = stats.top_words(32);
    ui.set_has_top_words(!top_words.is_empty());
    let top_label = top_words
        .first()
        .map(|(w, cnt)| format!("最常输入：{w}（{cnt} 次）"))
        .unwrap_or_default();
    ui.set_overview_top_word_text(SharedString::from(top_label));

    let cw = cloud_canvas_width(ui);
    let cloud = word_cloud::layout_word_cloud(&top_words, cw, 210.0, None, sc);
    ui.set_overview_cloud_width(cloud.width);
    ui.set_overview_cloud_height(cloud.height);
    ui.set_overview_cloud_items(placed_cloud_to_model(&cloud));
}

fn sync_stats_details(
    ui: &AppWindow,
    state: &AppState,
    sc: crate::skin_tokens::MaterialScheme,
) {
    let snap = &state.stats_snap;
    ui.set_stats_subpage(SharedString::from(&state.stats_subpage));

    match state.stats_subpage.as_str() {
        "analysis" => sync_analysis(ui, state, sc),
        "words" => sync_words(ui, state, sc),
        "today" => {
            sync_day(ui, state, sc);
            sync_devices(ui, state);
        }
        _ => {
            sync_heatmap_and_words(ui, &snap.aggregated, sc);
            sync_devices(ui, state);
        }
    }
}

fn sync_day(ui: &AppWindow, state: &AppState, sc: crate::skin_tokens::MaterialScheme) {
    let snap = &state.stats_snap;
    let sel_date = if state.selected_stat_date.is_empty() {
        snap.today_date.as_str()
    } else {
        state.selected_stat_date.as_str()
    };
    let day = snap.day_or_empty(sel_date);
    let date_title = if sel_date == snap.today_date {
        format!("{sel_date}（今天）")
    } else {
        sel_date.to_string()
    };
    ui.set_detail_date_title(SharedString::from(date_title));
    ui.set_detail_can_prev_day(snap.step_recorded_date(sel_date, -1).is_some());
    ui.set_detail_can_next_day(snap.step_recorded_date(sel_date, 1).is_some());
    ui.set_calendar_open(state.calendar_open);
    ui.set_calendar_month_title(SharedString::from(format!(
        "{} 年 {} 月",
        state.calendar_year, state.calendar_month
    )));

    let cal_cells = build_month_calendar(
        state.calendar_year,
        state.calendar_month,
        &snap.today_date,
        &snap.by_date,
    );
    let max_month_chars = cal_cells
        .iter()
        .map(|c| c.committed)
        .max()
        .unwrap_or(1)
        .max(1);
    let cal_items: Vec<CalendarDayItem> = cal_cells
        .into_iter()
        .map(|c| {
            let is_sel = c.day_num > 0 && c.date_iso == sel_date;
            let clickable = c.day_num > 0 && !c.is_future;
            let bg = if c.day_num == 0 {
                0x0000_0000
            } else if is_sel {
                sc.primary
            } else if c.committed > 0 {
                let ratio = ((c.committed as f32) / (max_month_chars as f32)).powf(0.65);
                color_blend(sc.surface_container_highest, sc.primary, ratio * 0.65)
            } else {
                sc.surface_container
            };
            let fg = if c.day_num == 0 {
                0x0000_0000
            } else if is_sel {
                sc.on_primary
            } else if c.is_future {
                color_blend(sc.surface_container, sc.on_surface_variant, 0.45)
            } else {
                readable_on(bg, sc.on_surface)
            };
            CalendarDayItem {
                day_num: c.day_num,
                date_iso: SharedString::from(c.date_iso),
                label: if c.day_num > 0 {
                    SharedString::from(c.day_num.to_string())
                } else {
                    SharedString::new()
                },
                bg: argb_to_slint(bg),
                fg: argb_to_slint(fg),
                selected: is_sel,
                is_today: c.is_today,
                clickable,
            }
        })
        .collect();
    let cal_row = |r: usize| -> ModelRc<CalendarDayItem> {
        let start = r * 7;
        let end = (start + 7).min(cal_items.len());
        ModelRc::new(VecModel::from(cal_items[start..end].to_vec()))
    };
    ui.set_cal_row_0(cal_row(0));
    ui.set_cal_row_1(cal_row(1));
    ui.set_cal_row_2(cal_row(2));
    ui.set_cal_row_3(cal_row(3));
    ui.set_cal_row_4(cal_row(4));
    ui.set_cal_row_5(cal_row(5));

    let cpm = day.chars_per_minute();
    let tier = speed_tier_of(cpm);
    ui.set_detail_speed_text(SharedString::from(format!("{cpm} 字/分")));
    ui.set_detail_speed_tier(SharedString::from(tier.title));
    let speed_hint = if day.typing_ms < 5000 {
        "有效输入满 5 秒后计算速度".to_string()
    } else if let (Some(nc), Some(nt)) = (tier.next_cpm, tier.next_title) {
        format!("当前「{}」档 · 再提速 {} 字/分进入「{}」", tier.title, (nc - cpm).max(1), nt)
    } else {
        format!("已达最高速度档「{}」", tier.title)
    };
    ui.set_detail_speed_hint(SharedString::from(speed_hint));
    ui.set_detail_speed_fill(if day.typing_ms < 5000 { 0.0 } else { tier.fill_ratio });

    let del_pct = (day.delete_ratio() * 100.0).round() as i32;
    ui.set_detail_chars_text(SharedString::from(format!("{} 字", day.committed)));
    ui.set_detail_time_text(SharedString::from(format_typing_duration(day.typing_ms)));
    ui.set_detail_keys_text(SharedString::from(format!("{} 次", day.keystrokes)));
    ui.set_detail_deletes_text(SharedString::from(if day.keystrokes > 0 {
        format!("{} 次（{}%）", day.deletes, del_pct)
    } else {
        format!("{} 次", day.deletes)
    }));
    ui.set_detail_avg_commit_text(SharedString::from(if day.commits > 0 {
        format!("{:.1} 字/次", (day.committed as f64) / (day.commits as f64))
    } else {
        "—".to_string()
    }));

    let day_words = day.top_words(12);
    ui.set_detail_has_words(!day_words.is_empty());
    let day_chips: Vec<WordCloudItem> = day_words
        .into_iter()
        .enumerate()
        .map(|(i, (w, cnt))| WordCloudItem {
            word: SharedString::from(&w),
            label: SharedString::from(format!("{w} ×{cnt}")),
            highlight: i < 3,
            selected: false,
            dimmed: false,
            font_px: 12.5,
        })
        .collect();
    ui.set_detail_words_row_0(chunk_word_items(&day_chips, 0, 4));
    ui.set_detail_words_row_1(chunk_word_items(&day_chips, 1, 4));
    ui.set_detail_words_row_2(chunk_word_items(&day_chips, 2, 4));

    let week = snap.week_ending(&snap.today_date);
    let week_max = week.iter().map(|b| b.committed).max().unwrap_or(1).max(1);
    let week_sum: i32 = week.iter().map(|b| b.committed).sum();
    let week_avg = ((week_sum as f64) / (week.len().max(1) as f64)).round() as i32;
    let week_count = week.len();
    let week_items: Vec<DayBarItem> = week
        .into_iter()
        .enumerate()
        .map(|(i, b)| DayBarItem {
            selected: b.date == sel_date,
            date_iso: SharedString::from(b.date),
            label: SharedString::from(b.short_label),
            committed: b.committed,
            ratio: (b.committed as f32) / (week_max as f32),
            is_latest: i + 1 == week_count,
        })
        .collect();
    ui.set_detail_week_bars(ModelRc::new(VecModel::from(week_items)));
    ui.set_detail_week_summary(SharedString::from(format!(
        "7 天共输入 {week_sum} 字，日均 {week_avg} 字"
    )));
}

fn sync_devices(ui: &AppWindow, state: &AppState) {
    let snap = &state.stats_snap;
    let sel_date = if state.selected_stat_date.is_empty() {
        snap.today_date.as_str()
    } else {
        state.selected_stat_date.as_str()
    };
    let current_device = effective_device_name(&state.settings.core);
    let current_device_id = persistent_device_id();
    let device_summaries = snap.summarize_devices(sel_date, &current_device_id, &current_device);
    let max_dev_chars = device_summaries
        .iter()
        .map(|d| d.total.committed)
        .max()
        .unwrap_or(1)
        .max(1);
    fn device_key_of(device_id: &str, device_name: &str) -> String {
        if !device_id.is_empty() {
            format!("id:{device_id}")
        } else {
            format!("name:{device_name}")
        }
    }
    let device_key = |d: &crate::typing_stats::DeviceStatsSummary| -> String {
        device_key_of(&d.device_id, &d.device_name)
    };
    let is_current_dev = |d: &crate::typing_stats::DeviceStatsSummary| -> bool {
        if !current_device_id.is_empty() {
            d.device_id == current_device_id
        } else {
            d.device_name == current_device
        }
    };
    let active_device_key = state
        .selected_device_stat
        .as_deref()
        .and_then(|sel| {
            device_summaries
                .iter()
                .find(|d| device_key(d) == sel)
                .map(device_key)
        })
        .or_else(|| {
            device_summaries
                .iter()
                .find(|d| is_current_dev(d))
                .map(device_key)
        })
        .or_else(|| device_summaries.first().map(device_key))
        .unwrap_or_default();
    let is_today_sel = sel_date == snap.today_date;
    let day_prefix = if is_today_sel { "今日" } else { "当日" };

    let dev_items: Vec<DeviceStatItem> = device_summaries
        .iter()
        .enumerate()
        .map(|(i, ds)| {
            let dcpm = ds.recent_chars_per_minute();
            let dtier = speed_tier_of(dcpm);
            let dkey = device_key(ds);
            DeviceStatItem {
                rank: (i + 1) as i32,
                device_key: SharedString::from(&dkey),
                device_name: SharedString::from(&ds.device_name),
                device_id: SharedString::from(&ds.device_id),
                is_current: is_current_dev(ds),
                selected: dkey == active_device_key,
                speed_text: SharedString::from(format!("{dcpm} 字/分")),
                speed_tier: SharedString::from(dtier.title),
                today_chars_text: SharedString::from(format!("{day_prefix} {} 字", ds.today.committed)),
                week_chars_text: SharedString::from(format!("近 7 天 {} 字", ds.recent_7_days.committed)),
                month_chars_text: SharedString::from(format!("近 30 天 {} 字", ds.recent_30_days.committed)),
                total_chars_text: SharedString::from(format!("累计 {} 字", ds.total.committed)),
                meta_text: SharedString::from(format!("活跃 {} 天", ds.active_days)),
                ratio: (ds.total.committed as f32) / (max_dev_chars as f32),
            }
        })
        .collect();
    ui.set_device_stats(ModelRc::new(VecModel::from(dev_items)));
    let pending_delete_match = state.pending_delete_device.as_ref().and_then(|(n, id)| {
        device_summaries.iter().find(|d| {
            if !id.is_empty() {
                d.device_id == *id
            } else {
                d.device_id.is_empty() && d.device_name == *n
            }
        })
    });
    ui.set_pending_delete_device_name(
        pending_delete_match
            .map(|d| SharedString::from(&d.device_name))
            .unwrap_or_default(),
    );
    ui.set_pending_delete_device_detail(
        pending_delete_match
            .map(|d| SharedString::from(format!("（累计 {} 字）", d.total.committed)))
            .unwrap_or_default(),
    );

    if device_summaries.len() > 1 {
        let preview_names: Vec<String> = device_summaries
            .iter()
            .take(3)
            .map(|d| format!("{}（{} 字/分）", d.device_name, d.recent_chars_per_minute()))
            .collect();
        ui.set_device_overview_summary(SharedString::from(format!(
            "共 {} 台设备 · {}",
            device_summaries.len(),
            preview_names.join("、")
        )));
    } else {
        ui.set_device_overview_summary(SharedString::default());
    }

    if let Some(sel_ds) = device_summaries
        .iter()
        .find(|d| device_key(d) == active_device_key)
        .or_else(|| device_summaries.first())
    {
        let dcpm = sel_ds.recent_chars_per_minute();
        let dtier = speed_tier_of(dcpm);
        let d_del_pct = (sel_ds.total.delete_ratio() * 100.0).round() as i32;
        ui.set_selected_device_name(SharedString::from(&sel_ds.device_name));
        ui.set_selected_device_id(SharedString::from(&sel_ds.device_id));
        ui.set_selected_device_is_current(is_current_dev(sel_ds));
        ui.set_selected_device_speed(SharedString::from(format!("{dcpm} 字/分")));
        ui.set_selected_device_tier(SharedString::from(dtier.title));
        ui.set_selected_device_day_label(SharedString::from(if is_today_sel {
            "今日字数"
        } else {
            "当日字数"
        }));
        ui.set_selected_device_day_chars(SharedString::from(format!("{} 字", sel_ds.today.committed)));
        ui.set_selected_device_week_chars(SharedString::from(format!(
            "{} 字",
            sel_ds.recent_7_days.committed
        )));
        ui.set_selected_device_month_chars(SharedString::from(format!(
            "{} 字",
            sel_ds.recent_30_days.committed
        )));
        ui.set_selected_device_total_chars(SharedString::from(format!(
            "{} 字",
            sel_ds.total.committed
        )));
        ui.set_selected_device_time(SharedString::from(format_typing_duration(
            sel_ds.total.typing_ms,
        )));
        ui.set_selected_device_keys(SharedString::from(format!(
            "{} 次按键 · 退格 {} 次（{}%）",
            sel_ds.total.keystrokes, sel_ds.total.deletes, d_del_pct
        )));
        ui.set_selected_device_active(SharedString::from(if sel_ds.last_active_date.is_empty() {
            format!("{} 天", sel_ds.active_days)
        } else {
            format!("{} 天（最近活跃 {}）", sel_ds.active_days, sel_ds.last_active_date)
        }));
    }
}

fn sync_analysis(ui: &AppWindow, state: &AppState, sc: crate::skin_tokens::MaterialScheme) {
    let snap = &state.stats_snap;
    let an_stats = snap.range_stats(state.analysis_range_days);
    let sel_key = state.analysis_selected_key.as_deref();
    ui.set_analysis_range_days(state.analysis_range_days);
    let [ar0, ar1, ar2, ar3] = build_heatmap_rows(&an_stats, sc, sel_key);
    ui.set_analysis_heat_row_0(ar0);
    ui.set_analysis_heat_row_1(ar1);
    ui.set_analysis_heat_row_2(ar2);
    ui.set_analysis_heat_row_3(ar3);

    let total_an_keys: i32 = an_stats.key_counts.values().copied().sum();
    let key_info = if let Some(k) = sel_key {
        let cnt = an_stats.key_counts.get(k).copied().unwrap_or(0);
        let pct = if total_an_keys > 0 {
            (cnt as f64) * 100.0 / (total_an_keys as f64)
        } else {
            0.0
        };
        format!(
            "已选中「{}」键：共按 {} 次（占全部按键 {:.1}%），再点一次取消筛选",
            display_key_label(k),
            cnt,
            pct
        )
    } else {
        let del_pct_an = (an_stats.delete_ratio() * 100.0).round() as i32;
        format!(
            "共 {} 次按键（退格 {} 次，退格率 {}%）",
            an_stats.keystrokes, an_stats.deletes, del_pct_an
        )
    };
    ui.set_analysis_key_info(SharedString::from(key_info));

    let all_typos = an_stats.top_typos(50);
    let filtered_typos: Vec<_> = all_typos
        .into_iter()
        .filter(|(kp, _)| match sel_key {
            Some(k) => kp.typed.eq_ignore_ascii_case(k) || kp.intended.eq_ignore_ascii_case(k),
            None => true,
        })
        .take(10)
        .collect();
    let max_typo = filtered_typos.first().map(|(_, c)| *c).unwrap_or(1).max(1);
    let typo_models: Vec<TypoRankItem> = filtered_typos
        .into_iter()
        .map(|(kp, cnt)| TypoRankItem {
            typed_key: SharedString::from(kp.typed),
            intended_key: SharedString::from(kp.intended),
            count_text: SharedString::from(format!("{cnt} 次")),
            ratio: (cnt as f32) / (max_typo as f32),
        })
        .collect();
    ui.set_analysis_typos(ModelRc::new(VecModel::from(typo_models)));

    let top_keys = an_stats.top_keys(12);
    let max_top_key = top_keys.first().map(|(_, c)| *c).unwrap_or(1).max(1);
    let key_rank_models: Vec<KeyRankItem> = top_keys
        .into_iter()
        .enumerate()
        .map(|(i, (k, cnt))| {
            let pct = if total_an_keys > 0 {
                (cnt as f64) * 100.0 / (total_an_keys as f64)
            } else {
                0.0
            };
            KeyRankItem {
                rank: (i + 1) as i32,
                selected: sel_key == Some(k.as_str()),
                label: SharedString::from(display_key_label(&k)),
                key_name: SharedString::from(k),
                count_text: SharedString::from(format!("{cnt} 次 · {pct:.1}%")),
                ratio: (cnt as f32) / (max_top_key as f32),
            }
        })
        .collect();
    ui.set_analysis_key_ranks(ModelRc::new(VecModel::from(key_rank_models)));
}

fn sync_words(ui: &AppWindow, state: &AppState, sc: crate::skin_tokens::MaterialScheme) {
    let snap = &state.stats_snap;
    let wd_stats = snap.range_stats(state.words_range_days);
    let sel_word = state.words_selected_word.as_deref();
    ui.set_words_range_days(state.words_range_days);
    let total_word_hits: i32 = wd_stats.word_counts.values().copied().sum();
    let wd_top = wd_stats.top_words(36);
    ui.set_words_has_data(!wd_top.is_empty());

    let words_info = if wd_top.is_empty() || total_word_hits <= 0 {
        "这段时间没有输入词记录".to_string()
    } else if let Some(w) = sel_word {
        let cnt = wd_stats.word_counts.get(w).copied().unwrap_or(0);
        let pct = (cnt as f64) * 100.0 / (total_word_hits as f64);
        let rank_str = wd_top
            .iter()
            .position(|(tw, _)| tw == w)
            .map(|i| format!("第 {} 名 · ", i + 1))
            .unwrap_or_default();
        format!("「{w}」：上屏 {cnt} 次（{rank_str}占已记录词 {pct:.1}%），再点一次取消")
    } else {
        let top3: Vec<String> = wd_top
            .iter()
            .take(3)
            .map(|(w, c)| format!("{w} {c} 次"))
            .collect();
        format!(
            "最常输入：{}（共 {} 个词 · {} 次）",
            top3.join("、"),
            wd_stats.word_counts.len(),
            total_word_hits
        )
    };
    ui.set_words_info_text(SharedString::from(words_info));

    let cw = cloud_canvas_width(ui);
    let wd_cloud = word_cloud::layout_word_cloud(&wd_top, cw, 220.0, sel_word, sc);
    ui.set_words_cloud_width(wd_cloud.width);
    ui.set_words_cloud_height(wd_cloud.height);
    ui.set_words_cloud_items(placed_cloud_to_model(&wd_cloud));

    let max_wd = wd_top.first().map(|(_, c)| *c).unwrap_or(1).max(1);
    let wd_rank_models: Vec<WordRankItem> = wd_top
        .into_iter()
        .take(24)
        .enumerate()
        .map(|(i, (w, cnt))| {
            let pct = if total_word_hits > 0 {
                (cnt as f64) * 100.0 / (total_word_hits as f64)
            } else {
                0.0
            };
            WordRankItem {
                rank: (i + 1) as i32,
                selected: sel_word == Some(w.as_str()),
                word: SharedString::from(w),
                count_text: SharedString::from(format!("{cnt} 次 · {pct:.1}%")),
                ratio: (cnt as f32) / (max_wd as f32),
            }
        })
        .collect();
    ui.set_words_ranks(ModelRc::new(VecModel::from(wd_rank_models)));
}

fn load_circular_user_avatar() -> Option<slint::Image> {
    let path = user_avatar_file_path();
    if !path.is_file() {
        return None;
    }
    let img = image::open(&path).ok()?.to_rgba8();
    Some(rgba_to_slint_image(&img))
}

fn save_cropped_user_avatar(src_path: &std::path::Path) -> Result<(), String> {
    let raw = image::open(src_path).map_err(|e| format!("无法读取图片：{e}"))?;
    let rgba = raw.to_rgba8();
    let (w, h) = rgba.dimensions();
    if w == 0 || h == 0 {
        return Err("图片尺寸无效".to_string());
    }
    let side = w.min(h);
    let x0 = (w - side) / 2;
    let y0 = (h - side) / 2;
    let cropped = image::imageops::crop_imm(&rgba, x0, y0, side, side).to_image();
    let target_size = 256u32;
    let mut resized = image::imageops::resize(
        &cropped,
        target_size,
        target_size,
        image::imageops::FilterType::Lanczos3,
    );
    // Apply smooth circular alpha mask so avatar is circular across all Slint renderers
    let center = (target_size as f32 - 1.0) * 0.5;
    let radius = (target_size as f32) * 0.5;
    for y in 0..target_size {
        for x in 0..target_size {
            let dx = x as f32 - center;
            let dy = y as f32 - center;
            let dist = (dx * dx + dy * dy).sqrt();
            let edge = (radius - dist).clamp(0.0, 1.0);
            let px = resized.get_pixel_mut(x, y);
            px[3] = ((px[3] as f32) * edge).round() as u8;
        }
    }
    let dest = user_avatar_file_path();
    if let Some(parent) = dest.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    resized
        .save_with_format(&dest, image::ImageFormat::Png)
        .map_err(|e| format!("保存头像失败：{e}"))?;
    Ok(())
}

// Only the latest disk read may replace the snapshot. Local edits invalidate older reads.
fn reload_stats(state: &mut AppState, today: &str) {
    state.stats_request = state.stats_request.wrapping_add(1);
    state.stats_snap = load_stats_snapshot(&typing_stats_dir(), today);
}

fn open_stats(ui: &AppWindow, state: &mut AppState, subpage: &str) {
    state.stats_subpage = subpage.to_string();
    sync_stats_to_ui(ui, state);
    state.stats_request = state.stats_request.wrapping_add(1);
    let request = state.stats_request;
    let weak = ui.as_weak();
    std::thread::spawn(move || {
        let snapshot = load_stats_snapshot(&typing_stats_dir(), &default_today());
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else { return };
                let mut state = rc.borrow_mut();
                if state.stats_request == request && state.stats_snap != snapshot {
                    state.stats_snap = snapshot;
                    sync_stats_to_ui(&win, &state);
                }
            });
        });
    });
}

fn sync_stats_summary(ui: &AppWindow, state: &AppState) {
    let default_hw = default_hardware_device_name();
    let eff_dev = effective_device_name(&state.settings.core);
    let custom_raw = sanitize_device_name(&state.settings.core.device_name);
    let initial = eff_dev
        .chars()
        .find(|c| !c.is_whitespace())
        .map(|c| c.to_uppercase().to_string())
        .unwrap_or_else(|| "晢".to_string());
    ui.set_device_display_name(SharedString::from(&eff_dev));
    ui.set_device_default_name(SharedString::from(&default_hw));
    ui.set_device_initial(SharedString::from(initial));
    ui.set_device_is_custom(!custom_raw.is_empty());

    if let Some(avatar_img) = state.cached_avatar.clone() {
        ui.set_has_user_avatar(true);
        ui.set_user_avatar(avatar_img);
    } else {
        ui.set_has_user_avatar(false);
        ui.set_user_avatar(slint::Image::default());
    }

    let snap = &state.stats_snap;
    let lv = &snap.level;
    ui.set_level_uia_label(SharedString::from(format!(
        "输入等级 Lv.{} {} · 累计 {} 字",
        lv.number, lv.title, lv.chars
    )));
    ui.set_level_number(lv.number);
    ui.set_level_title(SharedString::from(&lv.title));
    ui.set_total_chars(lv.chars);
    ui.set_level_progress(lv.progress as f32);
    ui.set_level_nums_text(SharedString::from(if lv.is_max {
        "MAX".to_string()
    } else {
        format!("{}/{}", lv.into_level, lv.span)
    }));
    ui.set_level_hint_text(SharedString::from(if lv.is_max {
        "已到达最高境界".to_string()
    } else {
        format!("再打 {} 字升到「{}」", lv.to_next, lv.next_title)
    }));
    ui.set_today_chars(snap.today.committed);

    ui.set_typing_today_enabled(state.settings.core.typing_today_enabled);
    ui.set_typing_analysis_enabled(state.settings.core.typing_analysis_enabled);
    ui.set_typing_words_enabled(state.settings.core.typing_words_enabled);

    let cpm = if snap.today.is_empty() {
        0
    } else {
        snap.today.chars_per_minute()
    };
    let del_pct = (snap.today.delete_ratio() * 100.0).round() as i32;
    ui.set_metric_cpm(SharedString::from(cpm.to_string()));
    ui.set_metric_today(SharedString::from(snap.today.committed.to_string()));
    ui.set_metric_keys(SharedString::from(snap.today.keystrokes.to_string()));
    ui.set_metric_del_pct(SharedString::from(format!("{del_pct}%")));

    let max_bar = snap
        .recent_7_days
        .iter()
        .map(|b| b.committed)
        .max()
        .unwrap_or(1)
        .max(1);
    let count = snap.recent_7_days.len();
    let bars: Vec<DayBarItem> = snap
        .recent_7_days
        .iter()
        .enumerate()
        .map(|(i, b)| DayBarItem {
            date_iso: SharedString::from(&b.date),
            label: SharedString::from(&b.short_label),
            committed: b.committed,
            ratio: (b.committed as f32) / (max_bar as f32),
            is_latest: i + 1 == count,
            selected: i + 1 == count,
        })
        .collect();
    ui.set_recent_7_days(ModelRc::new(VecModel::from(bars)));
}

fn sync_stats_to_ui(ui: &AppWindow, state: &AppState) {
    sync_stats_summary(ui, state);
    if ui.get_active_tab() == 0 {
        let sc = resolve_effective_scheme(&effective_ui_skin(state), state.last_sys_theme);
        sync_stats_details(ui, state, sc);
    }
}

fn sync_input_to_ui(ui: &AppWindow, state: &AppState) {
    let c = &state.settings.core;
    ui.set_current_schema(SharedString::from(&c.schema));
    ui.set_last_wubi_schema(SharedString::from(
        if CoreInputSettings::is_wubi_schema(&c.last_wubi_schema) {
            c.last_wubi_schema.as_str()
        } else {
            "zheguang_wubi86"
        },
    ));
    ui.set_wubi_auto_select(c.wubi_auto_select);
    ui.set_wubi_auto_clear(SharedString::from(normalize_wubi_auto_clear(
        &c.wubi_auto_clear,
    )));
    ui.set_wubi_code_hint(c.wubi_code_hint);
    ui.set_wubi_user_dict(c.wubi_user_dict);
    ui.set_wubi_auto_encode(c.wubi_auto_encode);
    ui.set_wubi_single_char_first(c.wubi_single_char_first);
    ui.set_wubi_semicolon_select(c.wubi_semicolon_select);
    ui.set_skin_mode(SharedString::from(&state.settings.skin.mode));
    ui.set_skin_follow_accent(state.settings.skin.follow_accent);
    ui.set_skin_first_pill_only(state.settings.skin.first_pill_only);

    ui.set_correction(c.correction);
    ui.set_correction_neighbor(c.neighbor);
    ui.set_correction_transposition(c.transposition);
    ui.set_correction_extra(c.extra);
    ui.set_correction_omission(c.omission);
    ui.set_correction_strength(SharedString::from(normalize_correction_strength(
        &c.correction_strength,
    )));

    ui.set_fuzzy_enabled(c.fuzzy_enabled);
    let pills: Vec<FuzzyPillItem> = FUZZY_GROUPS
        .iter()
        .map(|g| FuzzyPillItem {
            id: SharedString::from(g.id),
            label: SharedString::from(g.label),
            selected: c.fuzzy_rules.contains(g.id),
        })
        .collect();
    ui.set_fuzzy_initial_row_0(ModelRc::new(VecModel::from(pills[0..3].to_vec())));
    ui.set_fuzzy_initial_row_1(ModelRc::new(VecModel::from(pills[3..6].to_vec())));
    ui.set_fuzzy_final_row(ModelRc::new(VecModel::from(pills[6..11].to_vec())));

    ui.set_rare_chars(c.rare_chars);
    ui.set_mixed_input(c.mixed_input);
    ui.set_pangu_auto_space(c.pangu_auto_space);
    ui.set_pinyin_abbrev(c.active_pinyin_abbrev());
    ui.set_capital_english_compose(c.capital_english_compose);
    ui.set_chinese_punct(c.chinese_punct);
    ui.set_auto_pair(c.auto_pair);
    ui.set_show_pinyin(c.show_pinyin);
    ui.set_embed_preedit(c.embed_preedit);
    ui.set_switch_behavior(SharedString::from(normalize_switch_behavior(
        &c.switch_behavior,
    )));
    ui.set_traditional(c.traditional);
    ui.set_emoji(c.emoji);
    ui.set_full_shape(c.full_shape);

    ui.set_page_size_text(SharedString::from(clamp_page_size(c.page_size).to_string()));
    ui.set_candidate_limit_text(SharedString::from(
        clamp_candidate_limit(c.candidate_limit).to_string(),
    ));
    let norm_ascii = normalize_ascii_mode_shortcut(&c.ascii_mode_shortcut);
    ui.set_ascii_shortcut_display(SharedString::from(format_shortcut_display(&norm_ascii)));
    ui.set_ascii_shortcut_set(norm_ascii != "none");
    ui.set_capturing_ascii_shortcut(state.shortcut_capture == ShortcutCaptureTarget::AsciiMode);

    let norm_del = normalize_delete_candidate_shortcut(&c.delete_candidate_shortcut);
    ui.set_delete_shortcut_display(SharedString::from(format_shortcut_display(&norm_del)));
    ui.set_delete_shortcut_set(norm_del != "none");
    ui.set_capturing_delete_shortcut(
        state.shortcut_capture == ShortcutCaptureTarget::DeleteCandidate,
    );

    let norm_trad = normalize_shortcut(&c.traditional_shortcut);
    ui.set_traditional_shortcut_display(SharedString::from(format_shortcut_display(&norm_trad)));
    ui.set_traditional_shortcut_set(norm_trad != "none");
    ui.set_capturing_traditional_shortcut(
        state.shortcut_capture == ShortcutCaptureTarget::Traditional,
    );

    let norm_full = normalize_shortcut(&c.full_shape_shortcut);
    ui.set_full_shape_shortcut_display(SharedString::from(format_shortcut_display(&norm_full)));
    ui.set_full_shape_shortcut_set(norm_full != "none");
    ui.set_capturing_full_shape_shortcut(
        state.shortcut_capture == ShortcutCaptureTarget::FullShape,
    );

    let norm_punct = normalize_shortcut(&c.chinese_punct_shortcut);
    ui.set_chinese_punct_shortcut_display(SharedString::from(format_shortcut_display(&norm_punct)));
    ui.set_chinese_punct_shortcut_set(norm_punct != "none");
    ui.set_capturing_chinese_punct_shortcut(
        state.shortcut_capture == ShortcutCaptureTarget::ChinesePunct,
    );

    let norm_clip = normalize_shortcut(&c.clipboard_shortcut);
    ui.set_clipboard_shortcut_display(SharedString::from(format_shortcut_display(&norm_clip)));
    ui.set_clipboard_shortcut_set(norm_clip != "none");
    ui.set_capturing_clipboard_shortcut(state.shortcut_capture == ShortcutCaptureTarget::Clipboard);
    ui.set_clipboard_history_enabled(c.clipboard_history_enabled);
    ui.set_clipboard_history_limit(clamp_clipboard_history_limit(c.clipboard_history_limit));
    let clip_prefix = if IS_WINDOWS { "全局热键" } else { "浮窗快捷键" };
    let clip_hint = if norm_clip == "none" {
        format!("{clip_prefix}：已关闭（可在「快捷键」页设置）")
    } else {
        format!(
            "{clip_prefix}：{}（可在「快捷键」页调整）",
            format_shortcut_display(&norm_clip)
        )
    };
    ui.set_clipboard_shortcut_hint(SharedString::from(clip_hint));

    let prev_list = parse_paging_shortcut_list(&c.page_prev_shortcuts);
    let next_list = parse_paging_shortcut_list(&c.page_next_shortcuts);
    let to_chip_model = |items: &[String]| -> ModelRc<PagingChipItem> {
        let chips: Vec<PagingChipItem> = items
            .iter()
            .map(|raw| PagingChipItem {
                raw: SharedString::from(raw.as_str()),
                label: SharedString::from(format_paging_shortcut_display(raw)),
            })
            .collect();
        ModelRc::new(VecModel::from(chips))
    };
    ui.set_page_prev_chips(to_chip_model(&prev_list));
    ui.set_page_next_chips(to_chip_model(&next_list));
    ui.set_capturing_page_prev(state.shortcut_capture == ShortcutCaptureTarget::PagePrev);
    ui.set_capturing_page_next(state.shortcut_capture == ShortcutCaptureTarget::PageNext);

    let preset_items: Vec<PagingPresetItem> = PAGING_PRESETS
        .iter()
        .map(|(prev_k, next_k, label)| PagingPresetItem {
            prev_key: SharedString::from(*prev_k),
            next_key: SharedString::from(*next_k),
            label: SharedString::from(*label),
            active: prev_list.iter().any(|p| p == prev_k) && next_list.iter().any(|n| n == next_k),
        })
        .collect();
    ui.set_paging_presets(ModelRc::new(VecModel::from(preset_items)));

    // Blocked words in up to 4 rows of 4 chips
    let bw: Vec<SharedString> = c.blocked_words.iter().map(SharedString::from).collect();
    ui.set_has_blocked_words(!bw.is_empty());
    let bw_row = |idx: usize| -> ModelRc<SharedString> {
        let start = idx * 4;
        if start >= bw.len() {
            ModelRc::new(VecModel::from(Vec::new()))
        } else {
            let end = (start + 4).min(bw.len());
            ModelRc::new(VecModel::from(bw[start..end].to_vec()))
        }
    };
    ui.set_blocked_words_row_0(bw_row(0));
    ui.set_blocked_words_row_1(bw_row(1));
    ui.set_blocked_words_row_2(bw_row(2));
    ui.set_blocked_words_row_3(bw_row(3));

    ui.set_show_tray_icon(c.show_tray_icon);
    ui.set_update_auto_check(c.update_auto_check);

    apply_theme_and_skin(ui, state);
}

fn sync_update_to_ui(ui: &AppWindow, state: &AppState) {
    if !HAS_IN_APP_UPDATER {
        let plat_label = if IS_MACOS {
            "macOS IMK"
        } else {
            "Linux Fcitx5"
        };
        ui.set_app_version_text(SharedString::from(format!(
            "v{INSTALLED_VERSION_NAME} · {plat_label}"
        )));
        ui.set_app_version_short(SharedString::from(format!("v{INSTALLED_VERSION_NAME}")));
        return;
    }
    let channel = UpdateChannel::from_id(&state.settings.core.update_channel);
    let ver_code = installed_version_code();
    ui.set_app_version_text(SharedString::from(format!(
        "{INSTALLED_VERSION_NAME} ({ver_code}) · {}",
        channel.label()
    )));
    ui.set_app_version_short(SharedString::from(format!("v{INSTALLED_VERSION_NAME}")));
    ui.set_update_channel_label(SharedString::from(channel.label()));
    ui.set_update_channel_summary(SharedString::from(channel.summary()));
    ui.set_update_auto_check(state.settings.core.update_auto_check);
    ui.set_update_state_kind(SharedString::from(state.update_state.kind_str()));
    ui.set_update_summary_text(SharedString::from(update_summary(
        INSTALLED_VERSION_NAME,
        &state.update_state,
    )));
    ui.set_update_badge_text(SharedString::from(update_badge(&state.update_state)));

    let action_label = match &state.update_state {
        UpdateState::Checking => "检查中…",
        UpdateState::Available(_) => "查看更新",
        UpdateState::Downloading { .. } => "查看进度",
        UpdateState::Ready { .. } => "立即安装",
        UpdateState::Failed { .. } => "重试",
        UpdateState::Idle | UpdateState::UpToDate { .. } => "检查更新",
    };
    ui.set_update_action_label(SharedString::from(action_label));

    let rail_sub = match &state.update_state {
        UpdateState::Idle => format!("{} · 检查更新", channel.label()),
        UpdateState::Checking => "正在检查更新…".to_string(),
        UpdateState::UpToDate { .. } => format!("{} · 已是最新", channel.label()),
        UpdateState::Available(r) => format!("发现新版本 {}", r.version_name),
        UpdateState::Downloading {
            downloaded, total, ..
        } => {
            if *total > 0 {
                format!("正在下载 {}%", download_percent(*downloaded, *total))
            } else {
                "正在下载更新…".to_string()
            }
        }
        UpdateState::Ready { .. } => "更新已就绪 · 点击安装".to_string(),
        UpdateState::Failed { .. } => "检查失败 · 点击重试".to_string(),
    };
    ui.set_update_rail_subtext(SharedString::from(rail_sub));

    let has_release = state.update_state.release().is_some();
    ui.set_update_dialog_visible(state.update_dialog_visible && has_release);
    if let Some(rel) = state.update_state.release() {
        ui.set_update_dialog_title(SharedString::from(format!(
            "发现新版本 {}",
            rel.version_name
        )));
        ui.set_update_dialog_meta(SharedString::from(format!(
            "现在是 {INSTALLED_VERSION_NAME} · {} · {}",
            channel.label(),
            format_size(rel.size_bytes)
        )));
        ui.set_update_dialog_notes(SharedString::from(truncate_notes(&rel.notes)));
    }

    match &state.update_state {
        UpdateState::Downloading {
            downloaded, total, ..
        } => {
            let ratio = if *total > 0 {
                ((*downloaded as f64) / (*total as f64)).clamp(0.0, 1.0) as f32
            } else {
                0.0
            };
            ui.set_update_progress_ratio(ratio);
            let pct = download_percent(*downloaded, *total);
            ui.set_update_progress_text(SharedString::from(if *total > 0 {
                format!(
                    "正在下载 {} / {} ({pct}%)",
                    format_size(*downloaded),
                    format_size(*total)
                )
            } else {
                format!("正在下载 {}", format_size(*downloaded))
            }));
            ui.set_update_error_text(SharedString::default());
        }
        UpdateState::Failed { message, .. } => {
            ui.set_update_progress_ratio(0.0);
            ui.set_update_progress_text(SharedString::default());
            ui.set_update_error_text(SharedString::from(message.as_str()));
        }
        _ => {
            ui.set_update_progress_ratio(0.0);
            ui.set_update_progress_text(SharedString::default());
            ui.set_update_error_text(SharedString::default());
        }
    }
}

fn trigger_update_check(
    ui: &AppWindow,
    state_rc: &Rc<RefCell<AppState>>,
    manual: bool,
) {
    let channel = {
        let mut st = state_rc.borrow_mut();
        if st.update_busy {
            return;
        }
        st.update_busy = true;
        if manual {
            st.update_state = UpdateState::Checking;
            sync_update_to_ui(ui, &st);
        }
        UpdateChannel::from_id(&st.settings.core.update_channel)
    };

    let weak = ui.as_weak();
    let state_path = update_state_file_path();
    std::thread::spawn(move || {
        let res = fetch_release(UPDATE_BASE_URL, channel);
        let now_ms = now_epoch_ms();
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut st = rc.borrow_mut();
                st.update_busy = false;
                let mut persist = load_update_persist_state(&state_path);
                match res {
                    Ok(release) => {
                        persist.last_check_ms = now_ms;
                        save_update_persist_state(&state_path, persist);
                        let installed = installed_version_code();
                        let newer = release
                            .as_ref()
                            .filter(|r| {
                                if r.from_github {
                                    is_semver_newer(&r.version_name, INSTALLED_VERSION_NAME)
                                } else {
                                    r.version_code > installed
                                }
                            })
                            .cloned();
                        if let Some(rel) = newer {
                            let should_pop = manual || should_prompt_release(&rel, persist);
                            append_output(
                                &win,
                                &mut st,
                                &format!(
                                    "$ 检查更新 ({}) -> 发现新版本 {} ({})",
                                    channel.label(),
                                    rel.version_name,
                                    release_notice_key(&rel)
                                ),
                            );
                            st.update_state = UpdateState::Available(rel);
                            if should_pop {
                                st.update_dialog_visible = true;
                            }
                        } else {
                            let latest_name = release.map(|r| r.version_name);
                            if manual {
                                let msg = match &latest_name {
                                    Some(v) => format!("当前已是最新版本（线上 {v}）"),
                                    None => "测试版通道暂未发布版本".to_string(),
                                };
                                append_output(&win, &mut st, &format!("$ 检查更新 -> {msg}"));
                                show_toast(&win, &mut st, &msg);
                            }
                            st.update_state = UpdateState::UpToDate {
                                latest: latest_name,
                            };
                        }
                    }
                    Err(err) => {
                        if manual {
                            append_output(&win, &mut st, &format!("! 检查更新失败：{err}"));
                            st.update_state = UpdateState::Failed {
                                message: err.clone(),
                                release: None,
                            };
                            show_toast(&win, &mut st, &err);
                        } else {
                            persist.last_check_ms = now_ms;
                            save_update_persist_state(&state_path, persist);
                        }
                    }
                }
                sync_update_to_ui(&win, &st);
            });
        });
    });
}

fn start_update_download(
    ui: &AppWindow,
    state_rc: &Rc<RefCell<AppState>>,
    release: UpdateRelease,
) {
    let cancel_flag = {
        let mut st = state_rc.borrow_mut();
        if st.update_busy {
            return;
        }
        st.update_busy = true;
        let flag = Arc::new(AtomicBool::new(false));
        st.update_cancel = Arc::clone(&flag);
        let total = release.size_bytes;
        st.update_state = UpdateState::Downloading {
            release: release.clone(),
            downloaded: 0,
            total,
        };
        st.update_dialog_visible = true;
        append_output(
            ui,
            &mut st,
            &format!(
                "$ 开始下载更新 {} ({})",
                release.version_name,
                format_size(release.size_bytes)
            ),
        );
        sync_update_to_ui(ui, &st);
        flag
    };

    let weak = ui.as_weak();
    let updates_dir = updates_cache_dir();
    std::thread::spawn(move || {
        let weak_prog = weak.clone();
        let rel_prog = release.clone();
        let res = download_release(
            &release,
            &updates_dir,
            UPDATE_BASE_URL,
            &cancel_flag,
            move |downloaded, total| {
                let w = weak_prog.clone();
                let r = rel_prog.clone();
                let _ = slint::invoke_from_event_loop(move || {
                    let Some(win) = w.upgrade() else { return };
                    UI_STATE.with(|cell| {
                        let Some(rc) = cell.borrow().clone() else {
                            return;
                        };
                        let mut st = rc.borrow_mut();
                        if matches!(st.update_state, UpdateState::Downloading { .. }) {
                            st.update_state = UpdateState::Downloading {
                                release: r,
                                downloaded,
                                total,
                            };
                            sync_update_to_ui(&win, &st);
                        }
                    });
                });
            },
        );

        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut st = rc.borrow_mut();
                st.update_busy = false;
                match res {
                    Ok(path) => {
                        append_output(
                            &win,
                            &mut st,
                            &format!("$ 更新包校验通过：{}", path.to_string_lossy()),
                        );
                        st.update_state = UpdateState::Ready {
                            release: release.clone(),
                            file: path,
                        };
                        st.update_dialog_visible = true;
                        show_toast(&win, &mut st, "更新包已下载，点击立即安装");
                    }
                    Err(DownloadError::Cancelled) => {
                        append_output(&win, &mut st, "$ 已取消更新下载");
                        st.update_state = UpdateState::Available(release);
                        show_toast(&win, &mut st, "已取消下载");
                    }
                    Err(DownloadError::Failed(msg)) => {
                        append_output(&win, &mut st, &format!("! 更新下载失败：{msg}"));
                        st.update_state = UpdateState::Failed {
                            message: msg.clone(),
                            release: Some(release),
                        };
                        show_toast(&win, &mut st, &msg);
                    }
                }
                sync_update_to_ui(&win, &st);
            });
        });
    });
}

fn install_ready_update(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let (release, file) = {
        let st = state_rc.borrow();
        match &st.update_state {
            UpdateState::Ready { release, file } => (release.clone(), file.clone()),
            _ => return,
        }
    };
    let updates_dir = updates_cache_dir();
    if let Err(err) = verify_installer_file(&file, &updates_dir, &release) {
        let mut st = state_rc.borrow_mut();
        append_output(ui, &mut st, &format!("! 安装前校验失败：{err}"));
        st.update_state = UpdateState::Failed {
            message: err.clone(),
            release: Some(release),
        };
        sync_update_to_ui(ui, &st);
        show_toast(ui, &mut st, &err);
        return;
    }

    let install_dir = self_exe_dir();
    match launch_installer(&file, Some(&install_dir)) {
        Ok(()) => {
            let mut st = state_rc.borrow_mut();
            append_output(
                ui,
                &mut st,
                &format!("$ 已启动安装程序：{}", file.to_string_lossy()),
            );
            st.update_dialog_visible = false;
            sync_update_to_ui(ui, &st);
            let msg = if IS_LINUX {
                "已启动更新安装，请在系统授权弹窗中确认"
            } else {
                "已启动安装程序，请按向导完成更新"
            };
            show_toast(ui, &mut st, msg);
        }
        Err(err) => {
            let mut st = state_rc.borrow_mut();
            append_output(ui, &mut st, &format!("! 启动安装程序失败：{err}"));
            show_toast(ui, &mut st, &err);
        }
    }
}

// macOS defaults and Linux desktop probes may start processes or read files.
fn refresh_system_theme(ui: &AppWindow, state: &mut AppState) {
    if state.theme_refresh_pending {
        return;
    }
    state.theme_refresh_pending = true;
    let weak = ui.as_weak();
    std::thread::spawn(move || {
        let theme = query_system_theme_state();
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else { return };
                let mut state = rc.borrow_mut();
                state.theme_refresh_pending = false;
                if theme != state.last_sys_theme {
                    state.last_sys_theme = theme;
                    apply_theme_and_skin(&win, &state);
                }
            });
        });
    });
}

fn refresh_desktop_status(ui: &AppWindow) {
    if IS_MACOS || USES_FCITX5_SKIN {
        static CHECKING: AtomicBool = AtomicBool::new(false);
        if CHECKING.swap(true, Ordering::Relaxed) {
            return;
        }
        let weak = ui.as_weak();
        std::thread::spawn(move || {
            let status = if IS_MACOS {
                format!(
                    "macOS 输入法包：{}   ·   输入法进程：{}",
                    if is_macos_imk_installed() { "已安装" } else { "未检测到" },
                    if is_macos_imk_running() { "运行中" } else { "未运行" }
                )
            } else {
                format!(
                    "fcitx5 输入法框架：{}   ·   晢珖插件：{}",
                    if is_fcitx5_running() { "运行中" } else { "未运行" },
                    if is_zheguang_addon_installed() { "已安装" } else { "未检测到" }
                )
            };
            let _ = slint::invoke_from_event_loop(move || {
                CHECKING.store(false, Ordering::Relaxed);
                if let Some(win) = weak.upgrade() {
                    win.set_desktop_status_text(status.into());
                }
            });
        });
        return;
    }
    let srv = is_server_process_running();
    let tsf = is_tsf_tip_registered();
    ui.set_desktop_status_text(SharedString::from(format!(
        "TSF 输入法服务：{}   ·   后台服务：{}",
        if tsf { "已注册" } else { "未注册" },
        if srv { "运行中" } else { "未启动" }
    )));
    ui.set_autostart_enabled(is_effective_autostart_enabled());
    ui.set_autostart_subtitle(SharedString::from(if is_hklm_autostart_registered() {
        "已由系统安装程序配置开机自启（也可开启当前用户项）"
    } else {
        "登录 Windows 时自动拉起 ZheGuangServer.exe"
    }));
}

fn refresh_dict_summary(ui: &AppWindow, state: &mut AppState, notify: bool) {
    state.dict_request = state.dict_request.wrapping_add(1);
    let request = state.dict_request;
    let weak = ui.as_weak();
    std::thread::spawn(move || {
        let summary = load_user_dict_summary(&home_dir());
        let label = format!(
            "用户词库合计 {} 条（手动 {} · 学习 {} · 导入词典 {} 个 / {} 条）",
            summary.total_words(),
            summary.manual_words,
            summary.learned_words,
            summary.extra_dict_files,
            summary.extra_dict_words
        );
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else { return };
                let mut state = rc.borrow_mut();
                if state.dict_request == request {
                    win.set_dict_stats_text(label.into());
                    if notify {
                        show_toast(&win, &mut state, "已刷新词库统计");
                    }
                }
            });
        });
    });
}

fn sync_grammar_to_ui(ui: &AppWindow, state: &AppState) {
    let installed = matches!(state.grammar_disk, WanxiangDiskStatus::Installed { .. });
    let partial = matches!(state.grammar_disk, WanxiangDiskStatus::Partial { .. });
    let active_id = if state.settings.core.grammar_model == GRAMMAR_ID_WANXIANG && installed {
        GRAMMAR_ID_WANXIANG
    } else {
        GRAMMAR_ID_BUILTIN
    };
    ui.set_grammar_active_id(SharedString::from(active_id));
    ui.set_grammar_wanxiang_installed(installed);
    ui.set_grammar_wanxiang_partial(partial);

    let (downloading, deleting, status_text, error_text, ratio) = match &state.grammar_ui {
        GrammarUiState::Downloading {
            downloaded,
            total,
            speed_bps,
        } => {
            let denom = (*total).max(1);
            let r = (*downloaded as f64 / denom as f64).clamp(0.0, 1.0) as f32;
            let spd = format_speed(*speed_bps);
            let text = if spd.is_empty() {
                format!(
                    "正在下载 {} / {}",
                    format_bytes(*downloaded),
                    format_bytes(denom)
                )
            } else {
                format!(
                    "正在下载 {} / {} · {}",
                    format_bytes(*downloaded),
                    format_bytes(denom),
                    spd
                )
            };
            (true, false, text, String::new(), r)
        }
        GrammarUiState::Deleting => (
            false,
            true,
            "正在停用并释放模型文件…".to_string(),
            String::new(),
            0.0,
        ),
        GrammarUiState::Failed { message } => {
            let base = match state.grammar_disk {
                WanxiangDiskStatus::Installed { bytes } => {
                    format!("已下载 {} · 更强的长句与多词连打预测", format_bytes(bytes))
                }
                WanxiangDiskStatus::Partial { bytes } => format!(
                    "已下载 {} / {}（支持断点续传）",
                    format_bytes(bytes),
                    format_bytes(WANXIANG_APPROX_BYTES)
                ),
                WanxiangDiskStatus::NotInstalled => {
                    "未下载 · 约 373 MB · 更强的长句与多词连打预测".to_string()
                }
            };
            let r = match state.grammar_disk {
                WanxiangDiskStatus::Partial { bytes } => {
                    (bytes as f64 / WANXIANG_APPROX_BYTES as f64).clamp(0.0, 1.0) as f32
                }
                _ => 0.0,
            };
            (false, false, base, message.clone(), r)
        }
        GrammarUiState::Idle => match state.grammar_disk {
            WanxiangDiskStatus::Installed { bytes } => (
                false,
                false,
                format!("已下载 {} · 更强的长句与多词连打预测", format_bytes(bytes)),
                String::new(),
                1.0,
            ),
            WanxiangDiskStatus::Partial { bytes } => {
                let r = (bytes as f64 / WANXIANG_APPROX_BYTES as f64).clamp(0.0, 1.0) as f32;
                (
                    false,
                    false,
                    format!(
                        "已暂停 {} / {}（支持断点续传）",
                        format_bytes(bytes),
                        format_bytes(WANXIANG_APPROX_BYTES)
                    ),
                    String::new(),
                    r,
                )
            }
            WanxiangDiskStatus::NotInstalled => (
                false,
                false,
                "未下载 · 约 373 MB · 更强的长句与多词连打预测".to_string(),
                String::new(),
                0.0,
            ),
        },
    };

    ui.set_grammar_downloading(downloading);
    ui.set_grammar_deleting(deleting);
    ui.set_grammar_status_text(SharedString::from(status_text));
    ui.set_grammar_error_text(SharedString::from(error_text));
    ui.set_grammar_progress_ratio(ratio);
}

fn refresh_grammar_status(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let mut st = state_rc.borrow_mut();
    st.grammar_disk = inspect_wanxiang_status(&grammar_models_dir());
    sync_grammar_to_ui(ui, &st);
}

fn apply_grammar_model_selection(
    ui: &AppWindow,
    state_rc: &Rc<RefCell<AppState>>,
    target_id: &str,
    toast: &str,
) {
    let normalized = normalize_grammar_model_id(target_id).to_string();
    let rev = {
        let mut st = state_rc.borrow_mut();
        st.settings.core.grammar_model = normalized.clone();
        st.settings.core.grammar_model_revision =
            st.settings.core.grammar_model_revision.saturating_add(1);
        save_app_settings_to_file(&settings_file_path(), &st.settings);
        if IS_MACOS {
            notify_macos_config_changed();
        }
        let log_line = format!(
            "$ 语言模型已更新：grammar_model={} (rev={})",
            st.settings.core.grammar_model, st.settings.core.grammar_model_revision
        );
        append_output(ui, &mut st, &log_line);
        sync_grammar_to_ui(ui, &st);
        show_toast(ui, &mut st, toast);
        st.settings.core.grammar_model_revision
    };

    // Notify running IME daemon to hot-reload & release old .gram mapping, or deploy via CLI if daemon isn't active.
    if IS_WINDOWS {
        if is_server_process_running() {
            let _ = signal_running_server_deploy();
            return;
        }
    } else if IS_MACOS {
        if is_macos_imk_running() {
            let _ = signal_running_server_deploy();
            return;
        }
    } else if is_fcitx5_running() && is_zheguang_addon_installed() {
        // fcitx5 addon polls settings.conf every ~1s and immediately resets runtime + deploys in background.
        return;
    }

    if resolve_sibling_executable(CLI_EXE_NAME).is_some() {
        spawn_async_cli_or_sync(
            ui,
            state_rc,
            CLI_EXE_NAME,
            vec![
                "config".into(),
                format!("grammar_model={normalized}"),
                format!("grammar_model_revision={rev}"),
            ],
            "更新语言模型补丁",
            true,
            false,
            false,
            Vec::new(),
            "",
        );
    }
}

fn start_grammar_download(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let cancel_flag = {
        let mut st = state_rc.borrow_mut();
        if st.grammar_busy {
            return;
        }
        st.grammar_disk = inspect_wanxiang_status(&grammar_models_dir());
        if matches!(st.grammar_disk, WanxiangDiskStatus::Installed { .. }) {
            sync_grammar_to_ui(ui, &st);
            return;
        }
        st.grammar_busy = true;
        let flag = Arc::new(AtomicBool::new(false));
        st.grammar_cancel = Arc::clone(&flag);
        let initial_bytes = match st.grammar_disk {
            WanxiangDiskStatus::Partial { bytes } => bytes,
            _ => 0,
        };
        st.grammar_ui = GrammarUiState::Downloading {
            downloaded: initial_bytes,
            total: WANXIANG_APPROX_BYTES,
            speed_bps: 0,
        };
        append_output(ui, &mut st, "$ 开始下载万象 LTS 语言模型…");
        sync_grammar_to_ui(ui, &st);
        flag
    };

    let weak = ui.as_weak();
    let models_dir = grammar_models_dir();
    std::thread::spawn(move || {
        let weak_prog = weak.clone();
        let res = download_wanxiang_model(&models_dir, &cancel_flag, move |downloaded, total, speed_bps| {
            let w = weak_prog.clone();
            let _ = slint::invoke_from_event_loop(move || {
                let Some(win) = w.upgrade() else { return };
                UI_STATE.with(|cell| {
                    let Some(rc) = cell.borrow().clone() else {
                        return;
                    };
                    let mut st = rc.borrow_mut();
                    if matches!(st.grammar_ui, GrammarUiState::Downloading { .. }) {
                        st.grammar_ui = GrammarUiState::Downloading {
                            downloaded,
                            total,
                            speed_bps,
                        };
                        sync_grammar_to_ui(&win, &st);
                    }
                });
            });
        });

        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut should_activate = false;
                {
                    let mut st = rc.borrow_mut();
                    st.grammar_busy = false;
                    st.grammar_disk = inspect_wanxiang_status(&grammar_models_dir());
                    match res {
                        Ok(DownloadOutcome::Completed { bytes }) => {
                            st.grammar_ui = GrammarUiState::Idle;
                            append_output(
                                &win,
                                &mut st,
                                &format!("$ 万象 LTS 模型校验通过（{}）", format_bytes(bytes)),
                            );
                            should_activate = true;
                        }
                        Ok(DownloadOutcome::Paused { downloaded, .. }) => {
                            st.grammar_ui = GrammarUiState::Idle;
                            append_output(
                                &win,
                                &mut st,
                                &format!("$ 已暂停下载万象 LTS 模型（已缓存 {}）", format_bytes(downloaded)),
                            );
                            show_toast(&win, &mut st, "已暂停下载");
                        }
                        Err(msg) => {
                            append_output(&win, &mut st, &format!("$ 下载万象 LTS 模型失败：{msg}"));
                            st.grammar_ui = GrammarUiState::Failed {
                                message: msg.clone(),
                            };
                            show_toast(&win, &mut st, "模型下载失败");
                        }
                    }
                    sync_grammar_to_ui(&win, &st);
                }
                if should_activate {
                    apply_grammar_model_selection(
                        &win,
                        &rc,
                        GRAMMAR_ID_WANXIANG,
                        "已下载并启用万象 LTS 大模型",
                    );
                }
            });
        });
    });
}

fn delete_wanxiang_model(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let was_active = {
        let mut st = state_rc.borrow_mut();
        if st.grammar_busy {
            return;
        }
        st.grammar_busy = true;
        st.grammar_ui = GrammarUiState::Deleting;
        sync_grammar_to_ui(ui, &st);
        st.settings.core.grammar_model == GRAMMAR_ID_WANXIANG
    };

    // If Wanxiang LTS is currently active, switch back to built-in FIRST so ZheGuangServer/fcitx5
    // immediately finalizes librime and releases the file lock before we unlink the 373 MB file.
    if was_active {
        apply_grammar_model_selection(ui, state_rc, GRAMMAR_ID_BUILTIN, "已切回内置模型，正在删除…");
    }

    let weak = ui.as_weak();
    let models_dir = grammar_models_dir();
    std::thread::spawn(move || {
        let res = delete_wanxiang_files_with_retry(&models_dir);
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut st = rc.borrow_mut();
                st.grammar_busy = false;
                st.grammar_disk = inspect_wanxiang_status(&grammar_models_dir());
                match res {
                    Ok(()) => {
                        st.grammar_ui = GrammarUiState::Idle;
                        append_output(&win, &mut st, "$ 已删除万象 LTS 语言模型");
                        show_toast(&win, &mut st, "已删除万象 LTS 大模型");
                    }
                    Err(msg) => {
                        append_output(&win, &mut st, &format!("$ 删除万象 LTS 模型失败：{msg}"));
                        st.grammar_ui = GrammarUiState::Failed {
                            message: msg.clone(),
                        };
                        show_toast(&win, &mut st, "模型文件仍被占用，请稍后重试");
                    }
                }
                sync_grammar_to_ui(&win, &st);
            });
        });
    });
}

fn current_online_asr_config(core: &crate::model::CoreInputSettings) -> OnlineAsrConfig {
    OnlineAsrConfig {
        provider: core.voice_online_provider.clone(),
        api_key: core.voice_online_api_key.clone(),
        url: core.voice_online_url.clone(),
        model: core.voice_online_model.clone(),
        format: core.voice_online_format.clone(),
        json_body: core.voice_online_json_body.clone(),
        response_path: core.voice_online_response_path.clone(),
        prompt: core.voice_online_prompt.clone(),
    }
}

fn collect_voice_online_edits(ui: &AppWindow, state: &mut AppState) {
    let c = &mut state.settings.core;
    c.voice_online_api_key = ui.get_voice_online_api_key().to_string();
    c.voice_online_url = ui.get_voice_online_url().to_string();
    c.voice_online_model = ui.get_voice_online_model().to_string();
    c.voice_online_json_body = ui.get_voice_online_json_body().to_string();
    c.voice_online_response_path = ui.get_voice_online_response_path().to_string();
    c.voice_online_prompt = ui.get_voice_online_prompt().to_string();
}

fn current_voice_polish_config(c: &crate::model::CoreInputSettings) -> VoicePolishConfig {
    let provider_id = if c.voice_polish_provider.trim().is_empty() {
        default_voice_polish_provider_id().to_string()
    } else {
        find_voice_polish_provider(&c.voice_polish_provider).id.to_string()
    };
    VoicePolishConfig {
        provider: provider_id,
        api_key: c.voice_polish_api_key.clone(),
        url: c.voice_polish_url.clone(),
        model: c.voice_polish_model.clone(),
        preset: normalize_voice_polish_preset(&c.voice_polish_preset).to_string(),
        custom_prompt: c.voice_polish_custom_prompt.clone(),
    }
}

fn collect_voice_polish_edits(ui: &AppWindow, state: &mut AppState) {
    let c = &mut state.settings.core;
    c.voice_polish_api_key = ui.get_voice_polish_api_key().to_string();
    c.voice_polish_url = ui.get_voice_polish_url().to_string();
    c.voice_polish_model = ui.get_voice_polish_model().to_string();
    c.voice_polish_custom_prompt = ui.get_voice_polish_custom_prompt().to_string();
}

fn refresh_voice_models_disk(state: &mut AppState) {
    let root = speech_models_dir();
    for spec in SPEECH_MODELS {
        state
            .voice_models_disk
            .insert(spec.id, inspect_model_status(&root, spec));
    }
}

fn is_voice_model_in_use(core: &crate::model::CoreInputSettings, model_id: &str) -> bool {
    match core.voice_engine_mode.as_str() {
        "xasr_streaming" => model_id == MODEL_XASR_STREAMING,
        "qwen3_asr" => model_id == MODEL_QWEN3_ASR,
        "xasr" => model_id == MODEL_XASR,
        "sensevoice" => model_id == MODEL_SENSEVOICE,
        "two_pass" => {
            model_id == MODEL_XASR_STREAMING
                || match core.voice_offline_engine_mode.as_str() {
                    "qwen3_asr" => model_id == MODEL_QWEN3_ASR,
                    "xasr" => model_id == MODEL_XASR,
                    "sensevoice" => model_id == MODEL_SENSEVOICE,
                    _ => false,
                }
        }
        _ => false,
    }
}

fn sync_voice_to_ui(ui: &AppWindow, state: &AppState) {
    let c = &state.settings.core;
    ui.set_voice_enabled(c.voice_enabled);
    ui.set_voice_engine_mode(SharedString::from(normalize_voice_engine_mode(&c.voice_engine_mode)));
    ui.set_voice_offline_engine_mode(SharedString::from(normalize_voice_offline_engine_mode(
        &c.voice_offline_engine_mode,
    )));

    let hold_norm = normalize_voice_hold_key(&c.voice_hold_key);
    ui.set_voice_hold_key(SharedString::from(&hold_norm));
    ui.set_voice_hold_key_display(SharedString::from(format_voice_hold_key_display(&hold_norm)));
    ui.set_voice_hold_key_set(hold_norm != "none");
    ui.set_capturing_voice_hold_key(state.shortcut_capture == ShortcutCaptureTarget::VoiceHoldKey);

    let threshold = clamp_voice_hold_threshold_ms(c.voice_hold_threshold_ms);
    ui.set_voice_hold_threshold_ms(threshold as f32);
    ui.set_voice_hold_threshold_text(SharedString::from(format!("{threshold} ms")));

    let mode_sc = normalize_shortcut(&c.voice_mode_shortcut);
    ui.set_voice_mode_shortcut_display(SharedString::from(format_shortcut_display(&mode_sc)));
    ui.set_voice_mode_shortcut_set(mode_sc != "none");
    ui.set_capturing_voice_mode_shortcut(
        state.shortcut_capture == ShortcutCaptureTarget::VoiceMode,
    );

    ui.set_voice_show_statusbar_mic(c.voice_show_statusbar_mic);
    ui.set_voice_denoise_enabled(c.voice_denoise_enabled);
    ui.set_voice_punctuation_mode(SharedString::from(normalize_voice_punctuation_mode(
        &c.voice_punctuation_mode,
    )));
    ui.set_voice_hotwords_enabled(c.voice_hotwords_enabled);
    ui.set_voice_keep_model_resident(c.voice_keep_model_resident);

    let mic_items: Vec<MicDeviceItem> = state
        .voice_mic_devices
        .iter()
        .map(|d| MicDeviceItem {
            label: SharedString::from(&d.label),
            value: SharedString::from(&d.value),
            selected: d.value == c.voice_mic_device.trim(),
        })
        .collect();
    ui.set_voice_mic_devices(ModelRc::new(VecModel::from(mic_items)));
    ui.set_voice_mic_hint(SharedString::from(&state.voice_mic_hint));
    ui.set_voice_mic_testing(state.voice_mic_testing);
    ui.set_voice_mic_level(state.voice_mic_level.clamp(0.0, 1.0));

    let speech_root = speech_models_dir();
    ui.set_voice_base_ready(is_base_models_ready(&speech_root));
    ui.set_voice_base_status_text(SharedString::from(base_models_status_text(&speech_root)));

    let model_items: Vec<VoiceModelItem> = SPEECH_MODELS
        .iter()
        .map(|spec| {
            let disk = state
                .voice_models_disk
                .get(spec.id)
                .copied()
                .unwrap_or(VoiceModelDiskStatus::NotInstalled);
            let ui_state = state
                .voice_models_ui
                .get(spec.id)
                .cloned()
                .unwrap_or(VoiceModelUiState::Idle);
            let (installed, partial, disk_bytes) = match disk {
                VoiceModelDiskStatus::Installed { bytes } => (true, false, bytes),
                VoiceModelDiskStatus::Partial { bytes } => (false, true, bytes),
                VoiceModelDiskStatus::NotInstalled => (false, false, 0),
            };
            let mut downloading = false;
            let mut extracting = false;
            let mut deleting = false;
            let mut error_text = String::new();
            let mut progress_ratio = 0.0f32;
            let status_text = match ui_state {
                VoiceModelUiState::Downloading {
                    stage,
                    downloaded,
                    total,
                    speed_bps,
                } => {
                    downloading = true;
                    let denom = total.max(1);
                    progress_ratio = ((downloaded as f64) / (denom as f64)).clamp(0.0, 1.0) as f32;
                    let spd = format_speed(speed_bps);
                    if total > 0 {
                        if spd.is_empty() {
                            format!("{stage} · {} / {}", format_bytes(downloaded), format_bytes(total))
                        } else {
                            format!(
                                "{stage} · {} / {} · {spd}",
                                format_bytes(downloaded),
                                format_bytes(total)
                            )
                        }
                    } else if spd.is_empty() {
                        format!("{stage} · {}", format_bytes(downloaded))
                    } else {
                        format!("{stage} · {} · {spd}", format_bytes(downloaded))
                    }
                }
                VoiceModelUiState::Extracting => {
                    downloading = true;
                    extracting = true;
                    progress_ratio = 1.0;
                    "正在解压并校验模型文件…".to_string()
                }
                VoiceModelUiState::Deleting => {
                    deleting = true;
                    "正在释放并删除模型文件…".to_string()
                }
                VoiceModelUiState::Failed { message } => {
                    error_text = message;
                    if partial {
                        format!("已缓存 {}（可继续下载）", format_bytes(disk_bytes))
                    } else {
                        "下载未完成".to_string()
                    }
                }
                VoiceModelUiState::Idle => {
                    if installed {
                        format!("已安装 · 占用 {}", format_bytes(disk_bytes))
                    } else if partial {
                        let denom = spec.archive_expected_bytes.max(1);
                        if spec.archive_expected_bytes > 0 {
                            progress_ratio =
                                ((disk_bytes as f64) / (denom as f64)).clamp(0.0, 1.0) as f32;
                        }
                        format!("已缓存 {}（可继续下载）", format_bytes(disk_bytes))
                    } else {
                        "未下载".to_string()
                    }
                }
            };
            VoiceModelItem {
                id: SharedString::from(spec.id),
                name: SharedString::from(spec.name),
                badge: SharedString::from(spec.badge),
                description: SharedString::from(spec.description),
                size_label: SharedString::from(spec.size_label),
                status_text: SharedString::from(status_text),
                error_text: SharedString::from(error_text),
                installed,
                partial,
                downloading,
                extracting,
                deleting,
                progress_ratio,
                in_use: is_voice_model_in_use(c, spec.id),
            }
        })
        .collect();
    ui.set_voice_models(ModelRc::new(VecModel::from(model_items)));

    ui.set_voice_online_provider(SharedString::from(&c.voice_online_provider));
    ui.set_voice_online_api_key(SharedString::from(&c.voice_online_api_key));
    ui.set_voice_online_url(SharedString::from(&c.voice_online_url));
    ui.set_voice_online_model(SharedString::from(&c.voice_online_model));
    ui.set_voice_online_format(SharedString::from(normalize_voice_online_format(
        &c.voice_online_format,
    )));
    ui.set_voice_online_json_body(SharedString::from(&c.voice_online_json_body));
    ui.set_voice_online_response_path(SharedString::from(&c.voice_online_response_path));
    ui.set_voice_online_prompt(SharedString::from(&c.voice_online_prompt));

    let cur_sig = online_config_signature(&current_online_asr_config(c));
    let verified = !c.voice_online_verified_sig.is_empty() && c.voice_online_verified_sig == cur_sig;
    ui.set_voice_online_verified(verified);
    ui.set_voice_online_testing(state.voice_online_testing);
    ui.set_voice_online_test_status(SharedString::from(&state.voice_online_test_status));
    ui.set_voice_online_test_error(state.voice_online_test_error);

    let polish_provider = find_voice_polish_provider(if c.voice_polish_provider.trim().is_empty() {
        default_voice_polish_provider_id()
    } else {
        &c.voice_polish_provider
    });
    ui.set_voice_polish_enabled(c.voice_polish_enabled);
    ui.set_voice_polish_provider(SharedString::from(polish_provider.id));
    ui.set_voice_polish_api_key(SharedString::from(&c.voice_polish_api_key));
    let shown_polish_url = if c.voice_polish_url.trim().is_empty() {
        polish_provider.default_url.to_string()
    } else {
        c.voice_polish_url.clone()
    };
    let shown_polish_model = if c.voice_polish_model.trim().is_empty() {
        polish_provider.default_model.to_string()
    } else {
        c.voice_polish_model.clone()
    };
    ui.set_voice_polish_url(SharedString::from(shown_polish_url));
    ui.set_voice_polish_model(SharedString::from(shown_polish_model));
    ui.set_voice_polish_preset(SharedString::from(normalize_voice_polish_preset(
        &c.voice_polish_preset,
    )));
    ui.set_voice_polish_custom_prompt(SharedString::from(&c.voice_polish_custom_prompt));
    ui.set_voice_polish_testing(state.voice_polish_testing);
    ui.set_voice_polish_test_status(SharedString::from(&state.voice_polish_test_status));
    ui.set_voice_polish_test_error(state.voice_polish_test_error);

    ui.set_voice_correction_rules_text(SharedString::from(&state.voice_correction_rules));
}

fn start_voice_model_download(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>, model_id: &str) {
    let Some(spec) = find_model_spec(model_id) else {
        return;
    };
    let cancel_flag = {
        let mut st = state_rc.borrow_mut();
        if st.voice_active_op_model.is_some() {
            show_toast(ui, &mut st, "已有语音模型正在下载或删除，请稍候");
            return;
        }
        let root = speech_models_dir();
        let disk = inspect_model_status(&root, spec);
        st.voice_models_disk.insert(spec.id, disk);
        if matches!(disk, VoiceModelDiskStatus::Installed { .. }) {
            sync_voice_to_ui(ui, &st);
            return;
        }
        st.voice_active_op_model = Some(spec.id);
        let flag = Arc::new(AtomicBool::new(false));
        st.voice_cancel = Arc::clone(&flag);
        let initial_bytes = match disk {
            VoiceModelDiskStatus::Partial { bytes } => bytes,
            _ => 0,
        };
        st.voice_models_ui.insert(
            spec.id,
            VoiceModelUiState::Downloading {
                stage: format!("准备下载 {}", spec.name),
                downloaded: initial_bytes,
                total: spec.archive_expected_bytes,
                speed_bps: 0,
            },
        );
        append_output(ui, &mut st, &format!("$ 开始下载语音模型：{} ({})", spec.name, spec.id));
        sync_voice_to_ui(ui, &st);
        flag
    };

    let weak = ui.as_weak();
    let root = speech_models_dir();
    let id_static = spec.id;
    let name_static = spec.name;
    std::thread::spawn(move || {
        let weak_prog = weak.clone();
        let res = download_speech_model(&root, spec, &cancel_flag, move |prog| {
            let w = weak_prog.clone();
            let _ = slint::invoke_from_event_loop(move || {
                let Some(win) = w.upgrade() else { return };
                UI_STATE.with(|cell| {
                    let Some(rc) = cell.borrow().clone() else {
                        return;
                    };
                    let mut st = rc.borrow_mut();
                    match prog {
                        VoiceDownloadProgress::Downloading {
                            stage,
                            downloaded,
                            total,
                            speed_bps,
                        } => {
                            st.voice_models_ui.insert(
                                id_static,
                                VoiceModelUiState::Downloading {
                                    stage,
                                    downloaded,
                                    total,
                                    speed_bps,
                                },
                            );
                        }
                        VoiceDownloadProgress::Extracting => {
                            st.voice_models_ui
                                .insert(id_static, VoiceModelUiState::Extracting);
                        }
                    }
                    sync_voice_to_ui(&win, &st);
                });
            });
        });

        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut st = rc.borrow_mut();
                st.voice_active_op_model = None;
                refresh_voice_models_disk(&mut st);
                match res {
                    Ok(DownloadOutcome::Completed { bytes }) => {
                        st.voice_models_ui.insert(id_static, VoiceModelUiState::Idle);
                        st.settings.core.voice_model_revision =
                            st.settings.core.voice_model_revision.wrapping_add(1);
                        save_app_settings_to_file(&settings_file_path(), &st.settings);
                        let _ = signal_running_server_deploy();
                        append_output(
                            &win,
                            &mut st,
                            &format!("$ 语音模型 {name_static} 安装完成（{}）", format_bytes(bytes)),
                        );
                        show_toast(&win, &mut st, &format!("已下载并校验 {name_static}"));
                    }
                    Ok(DownloadOutcome::Paused { downloaded, .. }) => {
                        st.voice_models_ui.insert(id_static, VoiceModelUiState::Idle);
                        append_output(
                            &win,
                            &mut st,
                            &format!(
                                "$ 已暂停下载 {name_static}（已缓存 {}）",
                                format_bytes(downloaded)
                            ),
                        );
                        show_toast(&win, &mut st, "已暂停下载");
                    }
                    Err(msg) => {
                        append_output(
                            &win,
                            &mut st,
                            &format!("$ 下载语音模型 {name_static} 失败：{msg}"),
                        );
                        st.voice_models_ui
                            .insert(id_static, VoiceModelUiState::Failed { message: msg });
                        show_toast(&win, &mut st, "语音模型下载失败");
                    }
                }
                sync_voice_to_ui(&win, &st);
            });
        });
    });
}

fn start_voice_model_delete(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>, model_id: &str) {
    let Some(spec) = find_model_spec(model_id) else {
        return;
    };
    {
        let mut st = state_rc.borrow_mut();
        if st.voice_active_op_model.is_some() {
            show_toast(ui, &mut st, "已有语音模型正在下载或删除，请稍候");
            return;
        }
        st.voice_active_op_model = Some(spec.id);
        st.voice_models_ui
            .insert(spec.id, VoiceModelUiState::Deleting);
        // Bump voice_model_revision and notify running server FIRST so file handles are released.
        st.settings.core.voice_model_revision =
            st.settings.core.voice_model_revision.wrapping_add(1);
        save_app_settings_to_file(&settings_file_path(), &st.settings);
        let _ = signal_running_server_deploy();
        sync_voice_to_ui(ui, &st);
    }

    let weak = ui.as_weak();
    let target_dir = speech_model_dir(&speech_models_dir(), spec.id);
    let id_static = spec.id;
    let name_static = spec.name;
    std::thread::spawn(move || {
        let res = delete_dir_with_retry(&target_dir);
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut st = rc.borrow_mut();
                st.voice_active_op_model = None;
                refresh_voice_models_disk(&mut st);
                match res {
                    Ok(()) => {
                        st.voice_models_ui.insert(id_static, VoiceModelUiState::Idle);
                        append_output(&win, &mut st, &format!("$ 已删除语音模型：{name_static}"));
                        show_toast(&win, &mut st, &format!("已删除 {name_static}"));
                    }
                    Err(msg) => {
                        append_output(
                            &win,
                            &mut st,
                            &format!("$ 删除语音模型 {name_static} 失败：{msg}"),
                        );
                        st.voice_models_ui
                            .insert(id_static, VoiceModelUiState::Failed { message: msg });
                        show_toast(&win, &mut st, "模型文件仍被占用，请稍后重试");
                    }
                }
                sync_voice_to_ui(&win, &st);
            });
        });
    });
}

fn sync_npu_to_ui(ui: &AppWindow, state: &AppState) {
    let guess_prov = normalize_accelerator_provider(&state.settings.core.guess_provider);
    let banner = format_hardware_banner(&state.npu_probe, state.npu_probing);
    let guess_note = format_guess_compat_note(&state.npu_probe, guess_prov, state.npu_probing);
    ui.set_guess_provider(SharedString::from(guess_prov));
    ui.set_guess_provider_label(SharedString::from(provider_display_name(guess_prov)));
    ui.set_npu_detected(banner.npu_detected);
    ui.set_npu_ready(banner.npu_ready);
    ui.set_npu_probing(state.npu_probing);
    ui.set_npu_clearing(state.npu_clearing);
    ui.set_npu_status_title(SharedString::from(banner.title));
    ui.set_guess_npu_compat_note(SharedString::from(guess_note));
}

fn refresh_npu_probe_async(
    ui: &AppWindow,
    state_rc: &Rc<RefCell<AppState>>,
    show_done_toast: bool,
) {
    let (probe_gen, probed_guess_provider) = {
        let mut st = state_rc.borrow_mut();
        if st.npu_probing || st.npu_clearing {
            st.npu_reprobe_pending = true;
            st.npu_reprobe_toast |= show_done_toast;
            return;
        }
        st.npu_probing = true;
        st.npu_reprobe_pending = false;
        st.npu_reprobe_toast = false;
        st.npu_probe_gen = st.npu_probe_gen.wrapping_add(1);
        let probe_gen = st.npu_probe_gen;
        let guess_prov =
            normalize_accelerator_provider(&st.settings.core.guess_provider).to_string();
        sync_npu_to_ui(ui, &st);
        (probe_gen, guess_prov)
    };
    let weak = ui.as_weak();
    std::thread::spawn(move || {
        let mut outcome = run_npu_probe();
        if outcome.probe_available
            && outcome
                .report
                .models
                .guess
                .configured_provider
                .trim()
                .is_empty()
        {
            outcome.report.models.guess.configured_provider = probed_guess_provider;
        }
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let (reprobe_now, reprobe_toast) = {
                    let mut st = rc.borrow_mut();
                    if probe_gen != st.npu_probe_gen {
                        // Discard stale older probe so it can never overwrite newer state.
                        return;
                    }
                    st.npu_probe = outcome;
                    st.npu_probing = false;
                    st.npu_probed_once = true;
                    let pending = st.npu_reprobe_pending && !st.npu_clearing;
                    let pending_toast = st.npu_reprobe_toast;
                    if pending {
                        st.npu_reprobe_pending = false;
                        st.npu_reprobe_toast = false;
                    }
                    sync_npu_to_ui(&win, &st);
                    if show_done_toast && !pending {
                        let banner = format_hardware_banner(&st.npu_probe, false);
                        append_output(&win, &mut st, &format!("$ NPU 硬件探测完成：{}", banner.title));
                        show_toast(&win, &mut st, &banner.title);
                    }
                    (pending, show_done_toast || pending_toast)
                };
                if reprobe_now {
                    refresh_npu_probe_async(&win, &rc, reprobe_toast);
                }
            });
        });
    });
}

fn refresh_voice_mic_devices_async(ui: &AppWindow, _state_rc: &Rc<RefCell<AppState>>) {
    let weak = ui.as_weak();
    std::thread::spawn(move || {
        let (devices, hint) = list_mic_devices();
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut st = rc.borrow_mut();
                st.voice_mic_devices = devices;
                st.voice_mic_hint = hint.unwrap_or_default();
                sync_voice_to_ui(&win, &st);
            });
        });
    });
}

fn toggle_voice_mic_test(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let (was_testing, handle, device) = {
        let st = state_rc.borrow();
        (
            st.voice_mic_testing,
            st.voice_mic_handle.clone(),
            st.settings.core.voice_mic_device.clone(),
        )
    };
    if was_testing || handle.is_running() {
        handle.stop();
        let mut st = state_rc.borrow_mut();
        st.voice_mic_testing = false;
        st.voice_mic_level = 0.0;
        sync_voice_to_ui(ui, &st);
        return;
    }

    let weak_lvl = ui.as_weak();
    let weak_done = ui.as_weak();
    match handle.start(
        &device,
        15_000,
        move |rms| {
            let w = weak_lvl.clone();
            let _ = slint::invoke_from_event_loop(move || {
                let Some(win) = w.upgrade() else { return };
                UI_STATE.with(|cell| {
                    if let Some(rc) = cell.borrow().clone() {
                        let mut st = rc.borrow_mut();
                        if st.voice_mic_testing {
                            st.voice_mic_level = rms;
                            win.set_voice_mic_level(rms);
                        }
                    }
                });
            });
        },
        move |err_opt| {
            let w = weak_done.clone();
            let _ = slint::invoke_from_event_loop(move || {
                let Some(win) = w.upgrade() else { return };
                UI_STATE.with(|cell| {
                    if let Some(rc) = cell.borrow().clone() {
                        let mut st = rc.borrow_mut();
                        st.voice_mic_testing = false;
                        st.voice_mic_level = 0.0;
                        if let Some(err) = err_opt {
                            st.voice_mic_hint = err;
                        }
                        sync_voice_to_ui(&win, &st);
                    }
                });
            });
        },
    ) {
        Ok(()) => {
            let mut st = state_rc.borrow_mut();
            st.voice_mic_testing = true;
            st.voice_mic_level = 0.0;
            sync_voice_to_ui(ui, &st);
        }
        Err(msg) => {
            let mut st = state_rc.borrow_mut();
            st.voice_mic_testing = false;
            st.voice_mic_level = 0.0;
            st.voice_mic_hint = msg.clone();
            show_toast(ui, &mut st, &msg);
            sync_voice_to_ui(ui, &st);
        }
    }
}

fn start_voice_online_test(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let cfg = {
        let mut st = state_rc.borrow_mut();
        if st.voice_online_testing {
            return;
        }
        collect_voice_online_edits(ui, &mut st);
        save_app_settings_to_file(&settings_file_path(), &st.settings);
        st.voice_online_testing = true;
        st.voice_online_test_status = "正在测试在线语音识别接口…".to_string();
        st.voice_online_test_error = false;
        sync_voice_to_ui(ui, &st);
        current_online_asr_config(&st.settings.core)
    };
    let sig = online_config_signature(&cfg);
    let home = home_dir();
    let weak = ui.as_weak();
    std::thread::spawn(move || {
        let res = test_online_asr_connection(&home, &cfg);
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut st = rc.borrow_mut();
                st.voice_online_testing = false;
                match res {
                    Ok(msg) => {
                        st.voice_online_test_status = msg;
                        st.voice_online_test_error = false;
                        st.settings.core.voice_online_verified_sig = sig;
                        save_app_settings_to_file(&settings_file_path(), &st.settings);
                        let _ = signal_running_server_deploy();
                        show_toast(&win, &mut st, "在线 API 连接测试成功");
                    }
                    Err(err) => {
                        st.voice_online_test_status = err;
                        st.voice_online_test_error = true;
                        show_toast(&win, &mut st, "在线 API 连接测试失败");
                    }
                }
                sync_voice_to_ui(&win, &st);
            });
        });
    });
}

fn start_voice_polish_test(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let cfg = {
        let mut st = state_rc.borrow_mut();
        if st.voice_polish_testing {
            return;
        }
        collect_voice_polish_edits(ui, &mut st);
        save_app_settings_to_file(&settings_file_path(), &st.settings);
        st.voice_polish_testing = true;
        st.voice_polish_test_status = "正在测试 AI 语音润色接口…".to_string();
        st.voice_polish_test_error = false;
        sync_voice_to_ui(ui, &st);
        current_voice_polish_config(&st.settings.core)
    };
    let home = home_dir();
    let weak = ui.as_weak();
    std::thread::spawn(move || {
        let res = test_voice_polish_connection(&home, &cfg);
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut st = rc.borrow_mut();
                st.voice_polish_testing = false;
                match res {
                    Ok(msg) => {
                        st.voice_polish_test_status = msg;
                        st.voice_polish_test_error = false;
                        show_toast(&win, &mut st, "AI 润色连接测试成功");
                    }
                    Err(err) => {
                        st.voice_polish_test_status = err;
                        st.voice_polish_test_error = true;
                        show_toast(&win, &mut st, "AI 润色连接测试失败");
                    }
                }
                sync_voice_to_ui(&win, &st);
            });
        });
    });
}

fn sync_guess_to_ui(ui: &AppWindow, state: &AppState) {
    let installed = matches!(state.guess_disk, GuessDiskStatus::Installed { .. });
    let partial = matches!(state.guess_disk, GuessDiskStatus::Partial { .. });
    ui.set_sentence_guess_enabled(state.settings.core.sentence_guess && installed);
    ui.set_guess_provider(SharedString::from(normalize_accelerator_provider(
        &state.settings.core.guess_provider,
    )));
    ui.set_guess_model_installed(installed);
    ui.set_guess_model_partial(partial);

    let (downloading, deleting, status_text, error_text, ratio) = match &state.guess_ui {
        GuessUiState::Downloading {
            downloaded,
            total,
            speed_bps,
        } => {
            let denom = (*total).max(1);
            let r = (*downloaded as f64 / denom as f64).clamp(0.0, 1.0) as f32;
            let spd = format_speed(*speed_bps);
            let text = if spd.is_empty() {
                format!(
                    "正在下载 {} / {}",
                    format_bytes(*downloaded),
                    format_bytes(denom)
                )
            } else {
                format!(
                    "正在下载 {} / {} · {}",
                    format_bytes(*downloaded),
                    format_bytes(denom),
                    spd
                )
            };
            (true, false, text, String::new(), r)
        }
        GuessUiState::Deleting => (
            false,
            true,
            "正在停用并释放模型文件…".to_string(),
            String::new(),
            0.0,
        ),
        GuessUiState::Failed { message } => {
            let base = match state.guess_disk {
                GuessDiskStatus::Installed {
                    bytes,
                } => format!(
                    "预测模型已就绪 {} · 已内置候选重排（Apache-2.0）",
                    format_bytes(bytes)
                ),
                GuessDiskStatus::Partial { bytes } => format!(
                    "已下载 {} / {}（支持断点续传）",
                    format_bytes(bytes),
                    format_bytes(GUESS_TOTAL_APPROX_BYTES)
                ),
                GuessDiskStatus::NotInstalled => {
                    "未下载 · 约 99 MB（MacBERT 纠错 · 已内置候选重排 · Apache-2.0）"
                        .to_string()
                }
            };
            let r = match state.guess_disk {
                GuessDiskStatus::Partial { bytes } => {
                    (bytes as f64 / GUESS_TOTAL_APPROX_BYTES as f64).clamp(0.0, 1.0) as f32
                }
                _ => 0.0,
            };
            (false, false, base, message.clone(), r)
        }
        GuessUiState::Idle => match state.guess_disk {
            GuessDiskStatus::Installed {
                bytes,
            } => (
                false,
                false,
                format!(
                    "预测模型已就绪 {} · 已内置候选重排（Apache-2.0）",
                    format_bytes(bytes)
                ),
                String::new(),
                1.0,
            ),
            GuessDiskStatus::Partial { bytes } => {
                let r = (bytes as f64 / GUESS_TOTAL_APPROX_BYTES as f64).clamp(0.0, 1.0) as f32;
                (
                    false,
                    false,
                    format!(
                        "已暂停 {} / {}（支持断点续传）",
                        format_bytes(bytes),
                        format_bytes(GUESS_TOTAL_APPROX_BYTES)
                    ),
                    String::new(),
                    r,
                )
            }
            GuessDiskStatus::NotInstalled => (
                false,
                false,
                "未下载 · 约 99 MB（MacBERT 纠错 · 已内置候选重排 · Apache-2.0）".to_string(),
                String::new(),
                0.0,
            ),
        },
    };

    ui.set_guess_downloading(downloading);
    ui.set_guess_deleting(deleting);
    ui.set_guess_status_text(SharedString::from(status_text));
    ui.set_guess_error_text(SharedString::from(error_text));
    ui.set_guess_progress_ratio(ratio);
}

fn refresh_guess_status(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let mut st = state_rc.borrow_mut();
    st.guess_disk = inspect_guess_status(&guess_models_dir());
    sync_guess_to_ui(ui, &st);
}

fn apply_sentence_guess_setting(
    ui: &AppWindow,
    state_rc: &Rc<RefCell<AppState>>,
    enabled: bool,
    bump_revision: bool,
    toast: &str,
) {
    let mut st = state_rc.borrow_mut();
    st.settings.core.sentence_guess = enabled;
    if bump_revision {
        st.settings.core.sentence_guess_model_revision = st
            .settings
            .core
            .sentence_guess_model_revision
            .saturating_add(1);
    }
    save_app_settings_to_file(&settings_file_path(), &st.settings);
    if IS_MACOS {
        notify_macos_config_changed();
    }
    let log_line = format!(
        "$ 智能预测已更新：sentence_guess={} (rev={})",
        st.settings.core.sentence_guess, st.settings.core.sentence_guess_model_revision
    );
    append_output(ui, &mut st, &log_line);
    sync_guess_to_ui(ui, &st);
    show_toast(ui, &mut st, toast);
}

fn start_guess_download(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let cancel_flag = {
        let mut st = state_rc.borrow_mut();
        if st.guess_busy {
            return;
        }
        st.guess_disk = inspect_guess_status(&guess_models_dir());
        if matches!(st.guess_disk, GuessDiskStatus::Installed { .. }) {
            sync_guess_to_ui(ui, &st);
            return;
        }
        st.guess_busy = true;
        let flag = Arc::new(AtomicBool::new(false));
        st.guess_cancel = Arc::clone(&flag);
        let initial_bytes = match st.guess_disk {
            GuessDiskStatus::Partial { bytes } => bytes,
            _ => 0,
        };
        st.guess_ui = GuessUiState::Downloading {
            downloaded: initial_bytes,
            total: GUESS_TOTAL_APPROX_BYTES,
            speed_bps: 0,
        };
        append_output(
            ui,
            &mut st,
            "$ 开始下载智能预测模型（MacBERT4CSC）…",
        );
        sync_guess_to_ui(ui, &st);
        flag
    };

    let weak = ui.as_weak();
    let models_dir = guess_models_dir();
    std::thread::spawn(move || {
        let weak_prog = weak.clone();
        let res = download_guess_model(
            &models_dir,
            &cancel_flag,
            move |downloaded, total, speed_bps| {
                let w = weak_prog.clone();
                let _ = slint::invoke_from_event_loop(move || {
                    let Some(win) = w.upgrade() else { return };
                    UI_STATE.with(|cell| {
                        let Some(rc) = cell.borrow().clone() else {
                            return;
                        };
                        let mut st = rc.borrow_mut();
                        if matches!(st.guess_ui, GuessUiState::Downloading { .. }) {
                            st.guess_ui = GuessUiState::Downloading {
                                downloaded,
                                total,
                                speed_bps,
                            };
                            sync_guess_to_ui(&win, &st);
                        }
                    });
                });
            },
        );

        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut should_activate = false;
                {
                    let mut st = rc.borrow_mut();
                    st.guess_busy = false;
                    st.guess_disk = inspect_guess_status(&guess_models_dir());
                    match res {
                        Ok(DownloadOutcome::Completed { bytes }) => {
                            st.guess_ui = GuessUiState::Idle;
                            append_output(
                                &win,
                                &mut st,
                                &format!("$ 智能预测模型校验通过（{}）", format_bytes(bytes)),
                            );
                            should_activate = true;
                        }
                        Ok(DownloadOutcome::Paused { downloaded, .. }) => {
                            st.guess_ui = GuessUiState::Idle;
                            append_output(
                                &win,
                                &mut st,
                                &format!(
                                    "$ 已暂停下载智能预测模型（已缓存 {}）",
                                    format_bytes(downloaded)
                                ),
                            );
                            show_toast(&win, &mut st, "已暂停下载");
                        }
                        Err(msg) => {
                            append_output(
                                &win,
                                &mut st,
                                &format!("$ 下载智能预测模型失败：{msg}"),
                            );
                            st.guess_ui = GuessUiState::Failed {
                                message: msg.clone(),
                            };
                            show_toast(&win, &mut st, "模型下载失败");
                        }
                    }
                    sync_guess_to_ui(&win, &st);
                }
                if should_activate {
                    apply_sentence_guess_setting(
                        &win,
                        &rc,
                        true,
                        true,
                        "已下载并启用智能预测",
                    );
                    refresh_npu_probe_async(&win, &rc, false);
                }
            });
        });
    });
}

fn delete_guess_model_files(ui: &AppWindow, state_rc: &Rc<RefCell<AppState>>) {
    let was_enabled = {
        let mut st = state_rc.borrow_mut();
        if st.guess_busy {
            return;
        }
        st.guess_busy = true;
        st.guess_ui = GuessUiState::Deleting;
        sync_guess_to_ui(ui, &st);
        st.settings.core.sentence_guess
    };

    // Disable & bump revision first so desktop IME backends unload the ONNX session
    // and release file handles on Windows before we delete the files.
    if was_enabled {
        apply_sentence_guess_setting(ui, state_rc, false, true, "已停用智能预测，正在删除模型…");
    } else {
        apply_sentence_guess_setting(ui, state_rc, false, true, "正在删除智能预测模型…");
    }

    let weak = ui.as_weak();
    let models_dir = guess_models_dir();
    std::thread::spawn(move || {
        let res = delete_guess_files_with_retry(&models_dir);
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else {
                    return;
                };
                let mut deleted = false;
                {
                    let mut st = rc.borrow_mut();
                    st.guess_busy = false;
                    st.guess_disk = inspect_guess_status(&guess_models_dir());
                    match res {
                        Ok(()) => {
                            deleted = true;
                            st.guess_ui = GuessUiState::Idle;
                            append_output(&win, &mut st, "$ 已删除智能预测模型");
                            show_toast(&win, &mut st, "已删除智能预测模型");
                        }
                        Err(msg) => {
                            append_output(&win, &mut st, &format!("$ 删除智能预测模型失败：{msg}"));
                            st.guess_ui = GuessUiState::Failed {
                                message: msg.clone(),
                            };
                            show_toast(&win, &mut st, "模型文件仍被占用，请稍后重试");
                        }
                    }
                    sync_guess_to_ui(&win, &st);
                }
                if deleted {
                    refresh_npu_probe_async(&win, &rc, false);
                }
            });
        });
    });
}

fn sync_sync_to_ui(ui: &AppWindow, state: &AppState) {
    ui.set_sync_mode(SharedString::from(&state.sync_conf.mode));
    ui.set_sync_busy(state.sync_busy);
    ui.set_sync_op_kind(SharedString::from(&state.sync_op_kind));
    ui.set_sync_clipboard(state.sync_conf.clipboard);
    ui.set_sync_auto(state.sync_conf.auto_sync);

    ui.set_cloud_mode_pill_label(SharedString::from(cloud_mode_pill_label()));
    ui.set_cloud_service_label(SharedString::from(cloud_brand_label()));
    ui.set_cloud_url_editable(!has_fixed_cloud());
    ui.set_cloud_logged_in(state.cloud_logged_in);
    let effective_cloud_url = if has_fixed_cloud() && state.sync_conf.cloud_url.trim().is_empty() {
        DEFAULT_CLOUD_URL
    } else {
        &state.sync_conf.cloud_url
    };
    ui.set_cloud_url(SharedString::from(effective_cloud_url));
    ui.set_cloud_user(SharedString::from(&state.sync_conf.cloud_user));
    ui.set_cloud_password(SharedString::from(&state.sync_conf.cloud_password));

    let (auth_msg, accent) = if state.sync_op_kind == "cloud_login" {
        ("正在登录，请稍候…".to_string(), true)
    } else if state.sync_op_kind == "cloud_register" {
        ("正在注册，请稍候…".to_string(), true)
    } else if !state.cloud_auth_error.is_empty() {
        (state.cloud_auth_error.clone(), false)
    } else {
        ("还没有登录云端账号".to_string(), false)
    };
    ui.set_cloud_auth_status(SharedString::from(auth_msg));
    ui.set_cloud_auth_accent(accent);

    ui.set_webdav_url(SharedString::from(&state.sync_conf.webdav_url));
    ui.set_webdav_user(SharedString::from(&state.sync_conf.webdav_user));
    ui.set_webdav_password(SharedString::from(&state.sync_conf.webdav_password));
    ui.set_webdav_path(SharedString::from(&state.sync_conf.webdav_path));
}

fn refresh_sync_status_label(ui: &AppWindow) {
    let summary = load_sync_state_summary(&sync_state_file_path());
    if !summary.has_state {
        ui.set_sync_status_text(SharedString::from("上次同步：还没同步"));
        return;
    }
    let mut msg = String::new();
    if !summary.last_sync_at.is_empty() || !summary.last_result.is_empty() {
        msg.push_str("上次同步：");
        if !summary.last_sync_at.is_empty() {
            msg.push_str(&summary.last_sync_at);
        }
        if !summary.last_result.is_empty() {
            if !summary.last_sync_at.is_empty() {
                msg.push_str(" · ");
            }
            msg.push_str(&summary.last_result);
        }
        if !summary.last_device.is_empty() && !summary.last_result.contains(&summary.last_device) {
            msg.push_str(&format!("（来自 {} 设备）", summary.last_device));
        }
    } else {
        msg.push_str("上次同步：还没同步");
    }
    if !summary.last_clipboard_device.is_empty() {
        msg.push_str("\n上次剪贴板同步：");
        if !summary.last_clipboard_at.is_empty() {
            msg.push_str(&summary.last_clipboard_at);
            msg.push_str(" · ");
        }
        msg.push_str(&format!("来自 {} 设备", summary.last_clipboard_device));
    }
    ui.set_sync_status_text(SharedString::from(msg));
}

fn sync_phrases_to_ui(ui: &AppWindow, state: &AppState) {
    ui.set_quick_phrase_typing(state.settings.core.quick_phrase_typing);
    ui.set_editing_phrase_index(
        state
            .editing_phrase_index
            .map(|i| i as i32)
            .unwrap_or(-1),
    );
    let rows: Vec<PhraseRowItem> = state
        .phrases
        .iter()
        .enumerate()
        .map(|(idx, p)| {
            let has_title = !p.label.trim().is_empty();
            let preview = p
                .content
                .split_whitespace()
                .collect::<Vec<_>>()
                .join(" ");
            PhraseRowItem {
                title: SharedString::from(p.label.as_str()),
                preview: SharedString::from(preview),
                has_title,
                editing: state.editing_phrase_index == Some(idx),
            }
        })
        .collect();
    ui.set_phrases(ModelRc::new(VecModel::from(rows)));
}

fn persist_phrases_now(
    ui: &AppWindow,
    state_rc: &Rc<RefCell<AppState>>,
    toast_msg: &str,
) {
    let (tsv_path, is_empty) = {
        let mut st = state_rc.borrow_mut();
        let tsv = phrases_file_path();
        save_phrases_to_file(&tsv, &st.phrases);
        let msg = format!(
            "$ 已写入 {} ({} 条)",
            tsv.to_string_lossy(),
            st.phrases.len()
        );
        append_output(ui, &mut st, &msg);
        show_toast(ui, &mut st, toast_msg);
        (tsv, st.phrases.is_empty())
    };

    if is_empty {
        for table_path in quick_phrase_table_paths() {
            write_empty_quick_phrase_table(&table_path);
        }
        return;
    }

    // 拼音 / 双拼引擎直接热读 phrases.tsv 零延迟生效；
    // 后台顺带刷新 quick_phrase_*.txt，保证五笔码表与语音热词同步更新。
    if resolve_sibling_executable(SYNC_EXE_NAME).is_some() {
        spawn_async_cli_or_sync(
            ui,
            state_rc,
            SYNC_EXE_NAME,
            vec![
                "quick-phrase".into(),
                tsv_path.to_string_lossy().into_owned(),
            ],
            "刷新快捷短语表",
            false,
            false,
            false,
            Vec::new(),
            "apply_phrases_bg",
        );
    }
}

fn sync_clipboard_to_ui(ui: &AppWindow, state: &mut AppState) {
    let matched = search_clipboard_entries(
        &state.clipboard_entries,
        &state.clipboard_query,
        state.clipboard_filter,
    );
    state.clipboard_first = matched.first().copied();
    let total = state.clipboard_entries.len();
    let shown = matched.len();
    // ListView 只请求可见记录，查询与滚动都复用同一份原文。
    let entries = Rc::clone(&state.clipboard_entries);
    let rows = VecModel::from(matched).map(move |idx| {
        let entry = &entries[idx];
        ClipboardRowItem {
            entry_index: idx as i32,
            preview: SharedString::from(preview_clipboard_text(&entry.text)),
            meta: SharedString::from(format_clipboard_time(entry.time)),
            source_label: SharedString::from(format_clipboard_source(entry)),
            from_cloud: entry.from_cloud,
            char_count: SharedString::from(format_clipboard_char_count(&entry.text)),
        }
    });
    let summary = if state.clipboard_query.trim().is_empty()
        && state.clipboard_filter == ClipboardSourceFilter::All
    {
        format!("共 {total} 条")
    } else {
        format!("匹配 {shown} / 共 {total} 条")
    };

    ui.set_clipboard_items(ModelRc::new(rows));
    ui.set_clipboard_total_count(total as i32);
    ui.set_clipboard_summary_text(SharedString::from(summary));
    ui.set_clipboard_source_filter(SharedString::from(state.clipboard_filter.as_id()));
    ui.set_clipboard_history_enabled(state.settings.core.clipboard_history_enabled);
    ui.set_clipboard_history_limit(clamp_clipboard_history_limit(
        state.settings.core.clipboard_history_limit,
    ));
}

fn reload_clipboard_from_disk(ui: &AppWindow, state: &mut AppState) {
    let path = clipboard_history_file_path();
    state.clipboard_file_mtime = file_modified_time(&path);
    state.clipboard_entries = Rc::new(load_clipboard_history(&path).into());
    state.clipboard_date = default_today();
    sync_clipboard_to_ui(ui, state);
}

// Opening settings on another tab should not block its first frame on history JSON.
fn preload_clipboard(ui: &AppWindow) {
    let weak = ui.as_weak();
    std::thread::spawn(move || {
        let path = clipboard_history_file_path();
        let modified = file_modified_time(&path);
        let entries = load_clipboard_history(&path);
        let _ = slint::invoke_from_event_loop(move || {
            let Some(win) = weak.upgrade() else { return };
            UI_STATE.with(|cell| {
                let Some(rc) = cell.borrow().clone() else { return };
                let mut state = rc.borrow_mut();
                // Opening or refreshing the page in the meantime takes precedence.
                if state.clipboard_date.is_empty() {
                    state.clipboard_entries = Rc::new(entries.into());
                    state.clipboard_file_mtime = modified;
                    state.clipboard_date = default_today();
                    sync_clipboard_to_ui(&win, &mut state);
                }
            });
        });
    });
}

fn open_clipboard(ui: &AppWindow, state: &mut AppState) {
    if state.clipboard_date.is_empty()
        || file_modified_time(&clipboard_history_file_path()) != state.clipboard_file_mtime
    {
        reload_clipboard_from_disk(ui, state);
    } else if state.clipboard_date != default_today() {
        state.clipboard_date = default_today();
        sync_clipboard_to_ui(ui, state);
    }
    state.clipboard_focus_seq = state.clipboard_focus_seq.wrapping_add(1);
    ui.set_clipboard_focus_seq(state.clipboard_focus_seq);
}

fn collect_input_edits(ui: &AppWindow, state: &mut AppState) {
    let ps_raw = ui.get_page_size_text();
    if let Ok(v) = ps_raw.trim().parse::<i32>() {
        state.settings.core.page_size = clamp_page_size(v);
    } else {
        state.settings.core.page_size = clamp_page_size(state.settings.core.page_size);
    }
    let cl_raw = ui.get_candidate_limit_text();
    if let Ok(v) = cl_raw.trim().parse::<i32>() {
        state.settings.core.candidate_limit = clamp_candidate_limit(v);
    } else {
        state.settings.core.candidate_limit =
            clamp_candidate_limit(state.settings.core.candidate_limit);
    }
    state.settings.core.blocked_words = normalize_blocked_words(&state.settings.core.blocked_words);
    state.settings.skin.font_ch = ui.get_skin_font_ch_text().trim().to_string();
    state.settings.skin.font_en = ui.get_skin_font_en_text().trim().to_string();
}

fn collect_sync_edits(ui: &AppWindow, state: &mut AppState) {
    if has_fixed_cloud() {
        if state.sync_conf.cloud_url.is_empty() {
            state.sync_conf.cloud_url = DEFAULT_CLOUD_URL.to_string();
        }
    } else if !state.cloud_logged_in {
        state.sync_conf.cloud_url = ui.get_cloud_url().trim().trim_end_matches('/').to_string();
    }
    if !state.cloud_logged_in {
        state.sync_conf.cloud_user = ui.get_cloud_user().trim().to_string();
        state.sync_conf.cloud_password = ui.get_cloud_password().to_string();
    }
    state.sync_conf.webdav_url = ui.get_webdav_url().trim().to_string();
    state.sync_conf.webdav_user = ui.get_webdav_user().trim().to_string();
    let wp = ui.get_webdav_path().trim().to_string();
    state.sync_conf.webdav_path = if wp.is_empty() {
        DEFAULT_WEBDAV_PATH.to_string()
    } else {
        wp
    };
    state.sync_conf.webdav_password = ui.get_webdav_password().to_string();
}

static CLI_EXEC_LOCK: std::sync::OnceLock<std::sync::Mutex<()>> = std::sync::OnceLock::new();
static FILE_DIALOG_OPEN: AtomicBool = AtomicBool::new(false);

fn spawn_file_dialog<G>(win: &AppWindow, dialog: rfd::FileDialog, save: bool, on_done: G)
where
    G: FnOnce(&AppWindow, &Rc<RefCell<AppState>>, PathBuf) + Send + 'static,
{
    if FILE_DIALOG_OPEN
        .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
        .is_err()
    {
        return;
    }
    struct OpenGuard;
    impl Drop for OpenGuard {
        fn drop(&mut self) {
            FILE_DIALOG_OPEN.store(false, Ordering::SeqCst);
        }
    }
    let handle = win.window().window_handle();
    let dialog = dialog.set_parent(&handle);
    let weak = win.as_weak();
    std::thread::spawn(move || {
        let _guard = OpenGuard;
        let picked = if save {
            dialog.save_file()
        } else {
            dialog.pick_file()
        };
        let _ = slint::invoke_from_event_loop(move || {
            let Some(path) = picked else { return };
            if let Some(win) = weak.upgrade() {
                UI_STATE.with(|cell| {
                    if let Some(rc) = cell.borrow().as_ref() {
                        on_done(&win, rc, path);
                    }
                });
            }
        });
    });
}

fn spawn_async_cli_or_sync(
    ui: &AppWindow,
    state_rc: &Rc<RefCell<AppState>>,
    exe_name: &'static str,
    args: Vec<String>,
    title: &'static str,
    deploy_after_if_no_server: bool,
    refresh_dict: bool,
    refresh_sync: bool,
    extra_env: Vec<(String, String)>,
    op_tag: &'static str,
) {
    let exe_path = resolve_sibling_executable(exe_name);
    let weak = ui.as_weak();
    let state_ptr_clone = Rc::downgrade(state_rc);

    // Note: state_rc lives on the UI thread; we bounce back via invoke_from_event_loop.
    // We pass a channel-less closure by re-borrowing state via thread-local or weak handle.
    // Instead, we store a thread-local UI callback registry below.
    let _ = state_ptr_clone;

    std::thread::spawn(move || {
        // Serialize background CLI / sync / deploy runs so concurrent clicks cannot race on
        // settings.conf or Rime's user/build directory.
        let lock = CLI_EXEC_LOCK.get_or_init(|| std::sync::Mutex::new(()));
        let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());
        let mut desc = format!("$ {exe_name}");
        for a in &args {
            desc.push(' ');
            desc.push_str(a);
        }
        let (exit_code, mut output) = match exe_path {
            None => (1, format!("{title} 失败：找不到 {exe_name}")),
            Some(path) => {
                let res = run_hidden_process_capture(&path, &args, 30_000, &extra_env);
                let mut out = res.output_utf8;
                if res.exit_code == 0 && deploy_after_if_no_server && !is_server_process_running() {
                    if let Some(cli) = resolve_sibling_executable(CLI_EXE_NAME) {
                        let dep = run_hidden_process_capture(&cli, &["deploy".into()], 15_000, &[]);
                        out.push_str("\n$ zheguang-cli deploy\n");
                        out.push_str(&dep.output_utf8);
                    }
                }
                (res.exit_code, out)
            }
        };
        if output.is_empty() && exit_code == 0 {
            output = format!("{title} 完成");
        }
        let payload = AsyncCommandOutput {
            command_desc: desc,
            output,
            op_tag: op_tag.to_string(),
            exit_code,
            refresh_dict,
            refresh_sync,
            refresh_status: true,
        };
        let _ = slint::invoke_from_event_loop(move || {
            if let Some(win) = weak.upgrade() {
                UI_STATE.with(|cell| {
                    if let Some(rc) = cell.borrow().as_ref() {
                        handle_async_done(&win, &mut rc.borrow_mut(), payload);
                    }
                });
            }
        });
    });
}

thread_local! {
    static UI_STATE: RefCell<Option<Rc<RefCell<AppState>>>> = const { RefCell::new(None) };
}

/// Release the native (Direct2D/DirectWrite/GDI) preview resources before the process
/// starts shutting down.
///
/// `UI_STATE` is a thread-local, so `AppState` — and the D2D renderer it owns — is
/// normally dropped by thread-local destructors, which run from inside `ExitProcess`
/// after `LdrShutdownProcess`. Releasing COM objects there makes `d2d1.dll` raise
/// exception `0x0000087A` while the DLL is already detaching, and the process is
/// reported by WER as a crash in `KERNELBASE.dll` with exception `0x87a` immediately
/// after the settings window is closed. Dropping them here, while the process is still
/// healthy, keeps that teardown handled.
#[cfg(windows)]
fn shutdown_native_preview() {
    UI_STATE.with(|cell| {
        let state = cell.borrow().clone();
        let Some(state) = state else {
            return;
        };
        let Ok(mut state) = state.try_borrow_mut() else {
            return;
        };
        let Ok(mut preview) = state.d2d_preview.try_borrow_mut() else {
            return;
        };
        preview.shutdown();
    });
}

fn handle_async_done(ui: &AppWindow, state: &mut AppState, res: AsyncCommandOutput) {
    append_output(ui, state, &format!("{}\n{}", res.command_desc, res.output));
    if res.refresh_dict {
        refresh_dict_summary(ui, state, false);
    }
    if res.refresh_sync {
        refresh_sync_status_label(ui);
    }
    if res.refresh_status {
        refresh_desktop_status(ui);
    }

    if res.op_tag == "apply_phrases_bg" {
        return;
    }

    if res.op_tag == "apply_phrases" {
        show_toast(
            ui,
            state,
            if res.exit_code == 0 {
                "快捷短语已保存并应用"
            } else {
                "生成短语表时出错，请看输出页"
            },
        );
        return;
    }

    if res.op_tag.is_empty() {
        show_toast(
            ui,
            state,
            if res.exit_code == 0 {
                "操作完成"
            } else {
                "操作返回错误，请查看输出页"
            },
        );
        return;
    }

    state.sync_busy = false;
    state.sync_op_kind.clear();
    let msg_line = first_meaningful_line(&res.output);

    match res.op_tag.as_str() {
        "cloud_login" | "cloud_register" => {
            let is_reg = res.op_tag == "cloud_register";
            if res.exit_code == 0 {
                state.sync_conf = load_sync_conf_from_file(&sync_config_file_path());
                state.cloud_logged_in = is_cloud_logged_in(&state.sync_conf);
                state.cloud_auth_error.clear();
                sync_sync_to_ui(ui, state);
                refresh_sync_status_label(ui);
                let toast = if msg_line.is_empty() {
                    if is_reg { "注册成功" } else { "登录成功" }.to_string()
                } else {
                    msg_line
                };
                show_toast(ui, state, &toast);
            } else {
                state.cloud_logged_in = false;
                let prefix = if is_reg { "注册失败：" } else { "登录失败：" };
                let detail = if msg_line.is_empty() {
                    "未知错误"
                } else {
                    msg_line.as_str()
                };
                state.cloud_auth_error = format!("{prefix}{detail}");
                sync_sync_to_ui(ui, state);
                let err = state.cloud_auth_error.clone();
                show_toast(ui, state, &err);
            }
        }
        "cloud_logout" => {
            state.sync_conf = load_sync_conf_from_file(&sync_config_file_path());
            if !state.sync_conf.cloud_password.is_empty() {
                state.sync_conf.cloud_password.clear();
                save_sync_conf_to_file(&sync_config_file_path(), &state.sync_conf);
            }
            state.cloud_logged_in = false;
            state.cloud_auth_error.clear();
            sync_sync_to_ui(ui, state);
            refresh_sync_status_label(ui);
            show_toast(ui, state, "已退出云端账号，已有备份不会被删除");
        }
        "webdav_test" => {
            sync_sync_to_ui(ui, state);
            if res.exit_code == 0 {
                let toast = if msg_line.is_empty() {
                    "连接成功".to_string()
                } else {
                    msg_line
                };
                show_toast(ui, state, &toast);
            } else {
                let detail = if msg_line.is_empty() {
                    "未知错误"
                } else {
                    msg_line.as_str()
                };
                show_toast(ui, state, &format!("连接失败：{detail}"));
            }
        }
        "sync" => {
            if res.exit_code == 0
                && state.sync_conf.mode == "cloud"
                && is_cloud_logged_in(&state.sync_conf)
            {
                state.cloud_logged_in = true;
                state.cloud_auth_error.clear();
            }
            sync_sync_to_ui(ui, state);
            refresh_sync_status_label(ui);
            if res.exit_code == 0 {
                reload_stats(state, &default_today());
                sync_stats_to_ui(ui, state);
                state.phrases = load_phrases_from_file(&phrases_file_path());
                state.editing_phrase_index = None;
                sync_phrases_to_ui(ui, state);
                show_toast(ui, state, "同步完成");
            } else {
                let detail = if msg_line.is_empty() {
                    "请查看输出页"
                } else {
                    msg_line.as_str()
                };
                show_toast(ui, state, &format!("同步失败：{detail}"));
            }
        }
        _ => {}
    }
}

fn persist_input_settings(
    ui: &AppWindow,
    state_rc: &Rc<RefCell<AppState>>,
    check_fuzzy_deploy: bool,
    toast: &str,
) {
    let mut st = state_rc.borrow_mut();
    st.settings.core.page_size = clamp_page_size(st.settings.core.page_size);
    st.settings.core.candidate_limit = clamp_candidate_limit(st.settings.core.candidate_limit);
    st.settings.core.blocked_words = normalize_blocked_words(&st.settings.core.blocked_words);
    st.settings.core.wubi_auto_clear =
        normalize_wubi_auto_clear(&st.settings.core.wubi_auto_clear).to_string();
    if CoreInputSettings::is_wubi_schema(&st.settings.core.schema) {
        st.settings.core.last_wubi_schema = st.settings.core.schema.clone();
    } else if !CoreInputSettings::is_wubi_schema(&st.settings.core.last_wubi_schema) {
        st.settings.core.last_wubi_schema = "zheguang_wubi86".into();
    }

    if USES_FCITX5_SKIN {
        let resolved_nf = {
            let active_pkg = active_installed_skin(&st).map(|ins| &ins.package);
            crate::fcitx5_theme::resolved_number_format_for_skin(&st.settings.skin, active_pkg)
                .to_string()
        };
        st.settings.skin.linux_resolved_number_format = resolved_nf;
    }

    save_app_settings_to_file(&settings_file_path(), &st.settings);
    if IS_MACOS {
        notify_macos_config_changed();
        notify_macos_skin_changed();
    }
    let log_line = format!(
        "$ 已写入 settings.conf (schema={}, skin_preset={})",
        st.settings.core.schema, st.settings.skin.preset
    );
    append_output(ui, &mut st, &log_line);

    let mut effective_toast = toast.to_string();
    if USES_FCITX5_SKIN && st.settings.skin.linux_enabled {
        let pkg_pair = active_installed_skin(&st).map(|ins| (ins.package.clone(), ins.dir.clone()));
        let res = crate::fcitx5_theme::apply_zheguang_theme(
            &st.settings.skin,
            st.last_sys_theme,
            pkg_pair.as_ref().map(|(p, d)| (p, d.as_path())),
        );
        match res {
            Ok(()) => {
                append_output(ui, &mut st, "$ 已编译并热重载 Fcitx5 ClassicUI 主题");
                ui.set_linux_skin_status_text(SharedString::from(
                    crate::fcitx5_theme::read_current_classicui_theme_summary(true),
                ));
            }
            Err(e) => {
                append_output(ui, &mut st, &format!("[Fcitx5 主题编译失败] {e}"));
                effective_toast = format!("Fcitx5 主题应用失败：{e}");
            }
        }
    }

    let schema_patch_changed = st.settings.core.fuzzy_rules != st.last_applied_fuzzy
        || st.settings.core.fuzzy_enabled != st.last_applied_fuzzy_enabled
        || st.settings.core.full_pinyin_abbrev != st.last_applied_full_pinyin_abbrev
        || st.settings.core.double_pinyin_abbrev != st.last_applied_double_pinyin_abbrev
        || st.settings.core.wubi_auto_select != st.last_applied_wubi_auto_select
        || st.settings.core.wubi_auto_clear != st.last_applied_wubi_auto_clear
        || st.settings.core.wubi_user_dict != st.last_applied_wubi_user_dict
        || st.settings.core.wubi_auto_encode != st.last_applied_wubi_auto_encode
        || st.settings.core.wubi_single_char_first != st.last_applied_wubi_single_char_first;
    st.last_applied_fuzzy = st.settings.core.fuzzy_rules.clone();
    st.last_applied_fuzzy_enabled = st.settings.core.fuzzy_enabled;
    st.last_applied_full_pinyin_abbrev = st.settings.core.full_pinyin_abbrev;
    st.last_applied_double_pinyin_abbrev = st.settings.core.double_pinyin_abbrev;
    st.last_applied_wubi_auto_select = st.settings.core.wubi_auto_select;
    st.last_applied_wubi_auto_clear = st.settings.core.wubi_auto_clear.clone();
    st.last_applied_wubi_user_dict = st.settings.core.wubi_user_dict;
    st.last_applied_wubi_auto_encode = st.settings.core.wubi_auto_encode;
    st.last_applied_wubi_single_char_first = st.settings.core.wubi_single_char_first;

    show_toast(ui, &mut st, &effective_toast);

    if check_fuzzy_deploy
        && schema_patch_changed
        && !is_server_process_running()
        && resolve_sibling_executable(CLI_EXE_NAME).is_some()
    {
        // Debounce rapid clicks across multiple fuzzy/wubi patch controls so only one zheguang-cli config + deploy runs.
        let weak = ui.as_weak();
        let st_rc_clone = Rc::clone(state_rc);
        st.fuzzy_deploy_timer
            .start(TimerMode::SingleShot, Duration::from_millis(450), move || {
                let Some(win) = weak.upgrade() else { return };
                let args = {
                    let s = st_rc_clone.borrow();
                    let csv = ordered_fuzzy_csv(&s.settings.core.fuzzy_rules);
                    vec![
                        "config".to_string(),
                        format!("fuzzy_enabled={}", s.settings.core.fuzzy_enabled),
                        format!("fuzzy_rules={csv}"),
                        format!("full_pinyin_abbrev={}", s.settings.core.full_pinyin_abbrev),
                        format!("double_pinyin_abbrev={}", s.settings.core.double_pinyin_abbrev),
                        format!("wubi_auto_select={}", s.settings.core.wubi_auto_select),
                        format!(
                            "wubi_auto_clear={}",
                            normalize_wubi_auto_clear(&s.settings.core.wubi_auto_clear)
                        ),
                        format!("wubi_user_dict={}", s.settings.core.wubi_user_dict),
                        format!("wubi_auto_encode={}", s.settings.core.wubi_auto_encode),
                        format!(
                            "wubi_single_char_first={}",
                            s.settings.core.wubi_single_char_first
                        ),
                    ]
                };
                spawn_async_cli_or_sync(
                    &win,
                    &st_rc_clone,
                    CLI_EXE_NAME,
                    args,
                    "更新方案补丁",
                    true,
                    false,
                    false,
                    Vec::new(),
                    "",
                );
            });
    }
}

struct CliArgs {
    initial_tab: Option<i32>,
    import_skin: Option<PathBuf>,
    clipboard_popup: bool,
    commit_file: Option<PathBuf>,
}

fn parse_cli_args() -> CliArgs {
    let mut out = CliArgs {
        initial_tab: None,
        import_skin: None,
        clipboard_popup: false,
        commit_file: None,
    };
    let mut args = std::env::args_os().skip(1);
    while let Some(arg) = args.next() {
        if arg == "--home" {
            if let Some(val) = args.next() {
                if !val.is_empty() {
                    let path = PathBuf::from(&val);
                    // Also propagate to child processes (zheguang-cli / zheguang-sync)
                    unsafe {
                        std::env::set_var("ZHEGUANG_HOME", &val);
                    }
                    set_home_override(path);
                }
            }
        } else if arg == "--tab" {
            if let Some(val) = args.next() {
                let s = val.to_string_lossy().to_ascii_lowercase();
                out.initial_tab = match s.as_str() {
                    "stats" | "0" => Some(0),
                    "input" | "1" => Some(1),
                    "appearance" | "skin" | "2" => Some(2),
                    "dict" | "3" => Some(3),
                    "shortcuts" | "shortcut" | "4" => Some(4),
                    "sync" | "5" => Some(5),
                    "phrases" | "6" => Some(6),
                    "output" | "7" => Some(7),
                    "clipboard" | "clip" | "8" => Some(8),
                    "voice" | "speech" | "9" => Some(9),
                    _ => None,
                };
            }
        } else if arg == "--import-skin" {
            if let Some(val) = args.next() {
                if !val.is_empty() {
                    out.import_skin = Some(PathBuf::from(val));
                }
            }
        } else if arg == "--clipboard-popup" {
            out.clipboard_popup = true;
        } else if arg == "--commit-file" {
            if let Some(val) = args.next() {
                if !val.is_empty() {
                    out.commit_file = Some(PathBuf::from(val));
                }
            }
        }
    }
    out
}

fn main() -> Result<(), slint::PlatformError> {
    let cli = parse_cli_args();

    if cli.clipboard_popup {
        return clipboard_popup::run_clipboard_popup(cli.commit_file);
    }

    let pending_tab_path = pending_tab_request_file_path();
    if let Some(tab) = cli.initial_tab {
        let _ = write_file_atomically(&pending_tab_path, &format!("{tab}\n"));
    }

    let _single_instance = match acquire_single_instance(&home_dir()) {
        Some(guard) => {
            let _ = std::fs::remove_file(&pending_tab_path);
            guard
        }
        None => return Ok(()),
    };

    #[cfg(windows)]
    {
        // Disable winit's default `with_transparent(true)` (set by i-slint-backend-winit), which
        // causes winit to call legacy `DwmEnableBlurBehindWindow(..., fTransitionOnMaximized=FALSE)`
        // on our opaque GDI softbuffer window and trigger DWM/MPO freezes on maximize/minimize/switch.
        let mut selector = slint::BackendSelector::new()
            .with_winit_window_attributes_hook(|attrs| attrs.with_transparent(false));
        if std::env::var_os("SLINT_BACKEND").is_none() {
            selector = selector
                .backend_name("winit".to_string())
                .renderer_name("software".to_string());
        }
        let _ = selector.select();
    }

    #[cfg(target_os = "macos")]
    {
        use i_slint_backend_winit::winit::platform::macos::WindowAttributesExtMacOS;

        let mut selector = slint::BackendSelector::new().with_winit_window_attributes_hook(
            |attrs| {
                attrs
                    .with_decorations(true)
                    .with_titlebar_transparent(true)
                    .with_fullsize_content_view(true)
                    .with_title_hidden(true)
            },
        );
        if std::env::var_os("SLINT_BACKEND").is_none() {
            selector = selector.backend_name("winit".to_string());
        }
        let _ = selector.select();
    }

    // Install thread-local Win32 hook before window creation/show so the frameless WNDPROC
    // subclass suppresses WM_NCPAINT / WM_NCACTIVATE / WM_NCUAHDRAWCAPTION before the very
    // first ShowWindow paints a classic titlebar over softbuffer's GDI surface.
    install_pre_show_frameless_hook();

    let ui = AppWindow::new()?;
    #[cfg(all(unix, not(target_os = "macos")))]
    let _ = slint::set_xdg_app_id("dev.yunluo.zheguang.Settings");
    ui.set_is_windows(IS_WINDOWS);
    ui.set_is_macos(IS_MACOS);
    ui.set_has_native_popup_skin(HAS_NATIVE_POPUP_SKIN);
    ui.set_has_in_app_updater(HAS_IN_APP_UPDATER);
    ui.set_uses_fcitx5_skin(USES_FCITX5_SKIN);
    if IS_MACOS {
        ui.set_app_font_family(SharedString::from("PingFang SC"));
    } else if !IS_WINDOWS {
        ui.set_app_font_family(SharedString::default());
    }
    if !IS_WINDOWS {
        let weak_raise = ui.as_weak();
        register_single_instance_raise_handler(Box::new(move || {
            let weak = weak_raise.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(win) = weak.upgrade() {
                    focus_window(win.window());
                }
            });
        }));
    }
    let state_rc = Rc::new(RefCell::new(AppState::load()));
    UI_STATE.with(|cell| {
        *cell.borrow_mut() = Some(Rc::clone(&state_rc));
    });

    if let Some(skin_path) = cli.import_skin.filter(|_| HAS_NATIVE_POPUP_SKIN) {
        let ext = skin_path
            .extension()
            .and_then(|s| s.to_str())
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();
        let sdir = skins_dir();
        let res = if ext == "zgskin" || ext == "zip" {
            import_zgskin_zip(&skin_path, &sdir)
        } else {
            import_ssf_file(&skin_path, &sdir)
        };
        if let Ok(installed) = res {
            let mut st = state_rc.borrow_mut();
            st.installed_skins = list_installed_skins(&sdir);
            st.settings.skin.package = installed.package.id;
            st.settings.skin.revision = st.settings.skin.revision.wrapping_add(1);
            let _ = save_app_settings_to_file(&settings_file_path(), &st.settings);
            if IS_MACOS {
                notify_macos_skin_changed();
            }
            ui.set_active_tab(2);
        }
    } else if let Some(tab) = cli.initial_tab {
        let effective_tab = if !HAS_NATIVE_POPUP_SKIN && tab == 2 {
            1
        } else {
            tab
        };
        ui.set_active_tab(effective_tab);
    }

    // Populate initial paths & views
    ui.set_config_dir_text(SharedString::from(config_dir().to_string_lossy().as_ref()));
    ui.set_data_dir_text(SharedString::from(home_dir().to_string_lossy().as_ref()));
    ui.set_stats_dir_text(SharedString::from(
        typing_stats_dir().to_string_lossy().as_ref(),
    ));
    ui.set_user_dir_text(SharedString::from(user_dir().to_string_lossy().as_ref()));
    ui.set_install_dir_text(SharedString::from(
        self_exe_dir().to_string_lossy().as_ref(),
    ));

    {
        let mut st = state_rc.borrow_mut();
        sync_stats_summary(&ui, &st);
        sync_input_to_ui(&ui, &st);
        sync_sync_to_ui(&ui, &st);
        sync_phrases_to_ui(&ui, &st);
        if ui.get_active_tab() == 8 {
            open_clipboard(&ui, &mut st);
        } else {
            preload_clipboard(&ui);
        }
        sync_update_to_ui(&ui, &st);
        sync_grammar_to_ui(&ui, &st);
        sync_guess_to_ui(&ui, &st);
        sync_voice_to_ui(&ui, &st);
        sync_npu_to_ui(&ui, &st);
    }
    if ui.get_active_tab() == 9 {
        refresh_voice_mic_devices_async(&ui, &state_rc);
    }
    if ui.get_active_tab() == 1 {
        refresh_desktop_status(&ui);
    }
    refresh_npu_probe_async(&ui, &state_rc, false);
    refresh_dict_summary(&ui, &mut state_rc.borrow_mut(), false);
    refresh_sync_status_label(&ui);

    // Startup update cache cleanup & throttled silent beta update check (6h interval, Windows & Linux)
    if HAS_IN_APP_UPDATER {
        if uses_manifest_server() {
            let dir = updates_cache_dir();
            let installed = installed_version_code();
            std::thread::spawn(move || {
                cleanup_installed_updates(&dir, installed);
            });
        }
        let auto_check = state_rc.borrow().settings.core.update_auto_check;
        if auto_check {
            let persist = load_update_persist_state(&update_state_file_path());
            if is_check_due(persist.last_check_ms, now_epoch_ms()) {
                trigger_update_check(&ui, &state_rc, false);
            }
        }
    }

    // ---- Custom Frameless Window Chrome ----
    // Always defer native WM_NCLBUTTONDOWN drag/resize to the next event-loop turn so Slint's
    // current pointer-event dispatch finishes before resetting the TouchArea grabber.
    {
        let weak = ui.as_weak();
        ui.on_begin_window_drag(move || {
            let weak_inner = weak.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(win) = weak_inner.upgrade() {
                    begin_window_drag(win.window());
                }
            });
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_begin_window_resize(move |edge| {
            let weak_inner = weak.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(win) = weak_inner.upgrade() {
                    begin_window_resize(win.window(), edge);
                }
            });
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_minimize_window(move || {
            let weak_inner = weak.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(win) = weak_inner.upgrade() {
                    minimize_window(win.window());
                }
            });
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_toggle_window_maximize(move || {
            let weak_inner = weak.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(win) = weak_inner.upgrade() {
                    toggle_window_maximize(win.window());
                }
            });
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_close_window(move || {
            if let Some(win) = weak.upgrade() {
                prepare_window_close(win.window());
                let _ = win.hide();
            }
        });
    }
    {
        let weak = ui.as_weak();
        ui.window().on_close_requested(move || {
            if let Some(win) = weak.upgrade() {
                prepare_window_close(win.window());
            }
            slint::CloseRequestResponse::HideWindow
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_window_resized(move || {
            if let Some(win) = weak.upgrade() {
                let is_max = is_window_maximized(win.window());
                let max_changed = win.get_window_maximized() != is_max;
                if max_changed {
                    win.set_window_maximized(is_max);
                }
                let st = st_rc.borrow();
                let sys = st.last_sys_theme;
                let eff_skin = effective_ui_skin(&st);
                let dark = resolve_is_dark(&eff_skin, sys);
                let sc = resolve_effective_scheme(&eff_skin, sys);
                let dwm = apply_window_chrome(win.window(), dark, sc.outline_variant);
                if win.get_dwm_rounded() != dwm {
                    win.set_dwm_rounded(dwm);
                }
                if max_changed && is_max && !dwm {
                    let weak_max = win.as_weak();
                    st.post_max_redraw_timer.start(
                        TimerMode::SingleShot,
                        Duration::from_millis(120),
                        move || {
                            if let Some(w) = weak_max.upgrade() {
                                flush_win10_maximize_frame(w.window());
                            }
                        },
                    );
                }
                let next_cw = cloud_canvas_width(&win);
                if win.get_active_tab() == 0 && (win.get_overview_cloud_width() - next_cw).abs() >= 24.0 {
                    let weak_cloud = win.as_weak();
                    let st_cloud = Rc::clone(&st_rc);
                    st.resize_cloud_timer.start(
                        TimerMode::SingleShot,
                        Duration::from_millis(80),
                        move || {
                            if let Some(w) = weak_cloud.upgrade() {
                                let s = st_cloud.borrow();
                                let eff = effective_ui_skin(&s);
                                let scheme = resolve_effective_scheme(&eff, s.last_sys_theme);
                                if w.get_active_tab() == 0 {
                                    sync_stats_details(&w, &s, scheme);
                                }
                            }
                        },
                    );
                }
                if win.get_active_tab() == 2 {
                    let m = st.preview_metrics.get();
                    let next_dpi = preview_window_dpi(&win);
                    let next_stage_w = preview_stage_max_width(&win);
                    if next_dpi != m.dpi || (next_stage_w - m.stage_max_w).abs() >= 16.0 {
                        render_live_preview_frame(&win, &st, true);
                    }
                }
            }
        });
    }

    // Apply Win10/Win11 DWM rounded corners (and refresh Linux winit portal theme) right after window is shown
    let init_chrome_timer = Timer::default();
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        init_chrome_timer.start(TimerMode::SingleShot, Duration::from_millis(60), move || {
            if let Some(win) = weak.upgrade() {
                let mut st = st_rc.borrow_mut();
                let eff_skin = effective_ui_skin(&st);
                let sys_before = st.last_sys_theme;
                let dark = resolve_is_dark(&eff_skin, sys_before);
                let sc = resolve_effective_scheme(&eff_skin, sys_before);
                let dwm = apply_window_chrome(win.window(), dark, sc.outline_variant);
                win.set_dwm_rounded(dwm);
                refresh_system_theme(&win, &mut st);
                let next_cw = cloud_canvas_width(&win);
                if win.get_active_tab() == 0 && (win.get_overview_cloud_width() - next_cw).abs() >= 24.0 {
                    sync_stats_details(&win, &st, sc);
                }
                if win.get_active_tab() == 2 && preview_window_dpi(&win) != st.preview_metrics.get().dpi {
                    render_live_preview_frame(&win, &st, true);
                }
            }
        });
    }

    // ---- Tab switch ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_tab_selected(move |idx| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                if st.shortcut_capture != ShortcutCaptureTarget::None {
                    st.shortcut_capture = ShortcutCaptureTarget::None;
                    st.pending_solo_mod = None;
                    sync_input_to_ui(&win, &st);
                    sync_voice_to_ui(&win, &st);
                }
                if idx != 2 {
                    st.preview_anim_timer.borrow().stop();
                }
                if idx != 9 && st.voice_mic_testing {
                    st.voice_mic_handle.stop();
                    st.voice_mic_testing = false;
                    st.voice_mic_level = 0.0;
                    sync_voice_to_ui(&win, &st);
                }
                if idx == 0 {
                    open_stats(&win, &mut st, "overview");
                } else if idx == 2 {
                    st.installed_skins = list_installed_skins(&skins_dir());
                    apply_theme_and_skin(&win, &st);
                } else if idx == 6 {
                    st.phrases = load_phrases_from_file(&phrases_file_path());
                    if st
                        .editing_phrase_index
                        .map(|i| i >= st.phrases.len())
                        .unwrap_or(false)
                    {
                        st.editing_phrase_index = None;
                    }
                    sync_phrases_to_ui(&win, &st);
                } else if idx == 8 {
                    open_clipboard(&win, &mut st);
                } else if idx == 9 {
                    refresh_voice_models_disk(&mut st);
                    sync_voice_to_ui(&win, &st);
                }
            }
            match idx {
                1 => {
                    refresh_desktop_status(&win);
                    refresh_grammar_status(&win, &st_rc);
                    refresh_guess_status(&win, &st_rc);
                    if !st_rc.borrow().npu_probed_once {
                        refresh_npu_probe_async(&win, &st_rc, false);
                    }
                }
                3 => refresh_dict_summary(&win, &mut st_rc.borrow_mut(), false),
                5 => refresh_sync_status_label(&win),
                9 => {
                    refresh_voice_mic_devices_async(&win, &st_rc);
                }
                _ => {}
            }
        });
    }

    // ---- Stats callbacks ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_typing_today(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.typing_today_enabled = !st.settings.core.typing_today_enabled;
                win.set_typing_today_enabled(st.settings.core.typing_today_enabled);
            }
            persist_input_settings(&win, &st_rc, false, "已更新今日统计开关");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_typing_analysis(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.typing_analysis_enabled =
                    !st.settings.core.typing_analysis_enabled;
                win.set_typing_analysis_enabled(st.settings.core.typing_analysis_enabled);
            }
            persist_input_settings(&win, &st_rc, false, "已更新输入分析开关");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_typing_words(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.typing_words_enabled = !st.settings.core.typing_words_enabled;
                win.set_typing_words_enabled(st.settings.core.typing_words_enabled);
            }
            persist_input_settings(&win, &st_rc, false, "已更新输入词开关");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_refresh_stats(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            reload_stats(&mut st, &default_today());
            sync_stats_to_ui(&win, &st);
            show_toast(&win, &mut st, "统计已刷新");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clear_stats(move || {
            let Some(win) = weak.upgrade() else { return };
            clear_stats_dir(&typing_stats_dir());
            let mut st = st_rc.borrow_mut();
            let today = default_today();
            st.selected_stat_date = today.clone();
            let (y, m) = parse_year_month(&today);
            st.calendar_year = y;
            st.calendar_month = m;
            st.analysis_selected_key = None;
            st.words_selected_word = None;
            reload_stats(&mut st, &today);
            sync_stats_to_ui(&win, &st);
            append_output(&win, &mut st, "$ 已清空输入统计");
            show_toast(&win, &mut st, "已清空所有输入统计");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_open_stats_subpage(move |subpage| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let today = default_today();
            if st.selected_stat_date.is_empty() {
                st.selected_stat_date = today.clone();
                let (y, m) = parse_year_month(&today);
                st.calendar_year = y;
                st.calendar_month = m;
            }
            open_stats(&win, &mut st, subpage.as_str());
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_detail_day(move |dir| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if let Some(next) = st.stats_snap.step_recorded_date(&st.selected_stat_date, dir) {
                let (y, m) = parse_year_month(&next);
                st.selected_stat_date = next;
                st.calendar_year = y;
                st.calendar_month = m;
                sync_stats_to_ui(&win, &st);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_detail_date(move |iso| {
            let Some(win) = weak.upgrade() else { return };
            let iso_str = iso.to_string();
            if iso_str.is_empty() {
                return;
            }
            let mut st = st_rc.borrow_mut();
            let (y, m) = parse_year_month(&iso_str);
            st.selected_stat_date = iso_str;
            st.calendar_year = y;
            st.calendar_month = m;
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_calendar(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.calendar_open = !st.calendar_open;
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_calendar_month(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let mut y = st.calendar_year;
            let mut m = st.calendar_month as i32 + delta;
            if m < 1 {
                y -= 1;
                m = 12;
            } else if m > 12 {
                y += 1;
                m = 1;
            }
            st.calendar_year = y;
            st.calendar_month = m as u32;
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_analysis_range(move |days| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.analysis_range_days = days;
            st.analysis_selected_key = None;
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_analysis_key(move |key| {
            let Some(win) = weak.upgrade() else { return };
            let key_str = key.to_string();
            let mut st = st_rc.borrow_mut();
            if st.analysis_selected_key.as_deref() == Some(key_str.as_str()) {
                st.analysis_selected_key = None;
            } else {
                st.analysis_selected_key = Some(key_str);
            }
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_words_range(move |days| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.words_range_days = days;
            st.words_selected_word = None;
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_words_item(move |word| {
            let Some(win) = weak.upgrade() else { return };
            let word_str = word.to_string();
            let mut st = st_rc.borrow_mut();
            if st.words_selected_word.as_deref() == Some(word_str.as_str()) {
                st.words_selected_word = None;
            } else {
                st.words_selected_word = Some(word_str);
            }
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_pick_user_avatar(move || {
            let Some(win) = weak.upgrade() else { return };
            let dialog = rfd::FileDialog::new()
                .set_title("选择用户头像")
                .add_filter("图片文件", &["png", "jpg", "jpeg", "webp", "bmp", "gif"]);
            spawn_file_dialog(&win, dialog, false, |win, st_rc, path| {
                let mut st = st_rc.borrow_mut();
                match save_cropped_user_avatar(&path) {
                    Ok(()) => {
                        st.cached_avatar = load_circular_user_avatar();
                        sync_stats_to_ui(win, &st);
                        append_output(
                            win,
                            &mut st,
                            &format!("$ 已更新用户头像：{}", user_avatar_file_path().display()),
                        );
                        show_toast(win, &mut st, "已更新用户头像");
                    }
                    Err(err) => {
                        show_toast(win, &mut st, &err);
                    }
                }
            });
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clear_user_avatar(move || {
            let Some(win) = weak.upgrade() else { return };
            let _ = std::fs::remove_file(user_avatar_file_path());
            let mut st = st_rc.borrow_mut();
            st.cached_avatar = None;
            sync_stats_to_ui(&win, &st);
            show_toast(&win, &mut st, "已恢复默认头像");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_start_edit_device_name(move || {
            let Some(win) = weak.upgrade() else { return };
            let st = st_rc.borrow();
            let eff = effective_device_name(&st.settings.core);
            win.set_draft_device_name(SharedString::from(eff));
            win.set_editing_device_name(true);
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_cancel_edit_device_name(move || {
            let Some(win) = weak.upgrade() else { return };
            win.set_editing_device_name(false);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_save_device_name(move |raw_name| {
            let Some(win) = weak.upgrade() else { return };
            let cleaned = sanitize_device_name(raw_name.as_str());
            let default_hw = default_hardware_device_name();
            let self_id = persistent_device_id();
            let (old_eff, new_eff) = {
                let mut st = st_rc.borrow_mut();
                let old_eff = effective_device_name(&st.settings.core);
                if cleaned.is_empty() || cleaned == default_hw {
                    st.settings.core.device_name.clear();
                } else {
                    st.settings.core.device_name = cleaned;
                }
                let new_eff = effective_device_name(&st.settings.core);
                // Persist settings.conf FIRST so ZheGuangServer / fcitx5 sees the new device_name
                // before flushing any pending keystrokes typed in the rename box.
                let _ = save_app_settings_to_file(&settings_file_path(), &st.settings);
                if old_eff != new_eff {
                    let _ = rename_device_in_stats_dir(&typing_stats_dir(), &old_eff, &new_eff, &self_id);
                    reload_stats(&mut st, &default_today());
                    if st.selected_device_stat.as_deref() == Some(format!("name:{old_eff}").as_str()) {
                        st.selected_device_stat = Some(format!("id:{self_id}"));
                    }
                    let weak_sweep = win.as_weak();
                    let st_sweep = Rc::clone(&st_rc);
                    let old_c = old_eff.clone();
                    let new_c = new_eff.clone();
                    let id_c = self_id.clone();
                    st.rename_sweep_timer.start(
                        TimerMode::SingleShot,
                        Duration::from_millis(1200),
                        move || {
                            if rename_device_in_stats_dir(&typing_stats_dir(), &old_c, &new_c, &id_c) {
                                if let Some(w) = weak_sweep.upgrade() {
                                    let mut s = st_sweep.borrow_mut();
                                    reload_stats(&mut s, &default_today());
                                    sync_stats_to_ui(&w, &s);
                                }
                            }
                        },
                    );
                }
                win.set_editing_device_name(false);
                sync_stats_to_ui(&win, &st);
                (old_eff, new_eff)
            };
            let _ = old_eff;
            persist_input_settings(
                &win,
                &st_rc,
                false,
                &format!("设备名称已设为「{new_eff}」"),
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_device_name(move || {
            let Some(win) = weak.upgrade() else { return };
            let self_id = persistent_device_id();
            {
                let mut st = st_rc.borrow_mut();
                let old_eff = effective_device_name(&st.settings.core);
                st.settings.core.device_name.clear();
                let new_eff = effective_device_name(&st.settings.core);
                let _ = save_app_settings_to_file(&settings_file_path(), &st.settings);
                if old_eff != new_eff {
                    let _ = rename_device_in_stats_dir(&typing_stats_dir(), &old_eff, &new_eff, &self_id);
                    reload_stats(&mut st, &default_today());
                    if st.selected_device_stat.as_deref() == Some(format!("name:{old_eff}").as_str()) {
                        st.selected_device_stat = Some(format!("id:{self_id}"));
                    }
                    let weak_sweep = win.as_weak();
                    let st_sweep = Rc::clone(&st_rc);
                    let old_c = old_eff.clone();
                    let new_c = new_eff.clone();
                    let id_c = self_id.clone();
                    st.rename_sweep_timer.start(
                        TimerMode::SingleShot,
                        Duration::from_millis(1200),
                        move || {
                            if rename_device_in_stats_dir(&typing_stats_dir(), &old_c, &new_c, &id_c) {
                                if let Some(w) = weak_sweep.upgrade() {
                                    let mut s = st_sweep.borrow_mut();
                                    reload_stats(&mut s, &default_today());
                                    sync_stats_to_ui(&w, &s);
                                }
                            }
                        },
                    );
                }
                win.set_editing_device_name(false);
                sync_stats_to_ui(&win, &st);
            }
            let def_hw = default_hardware_device_name();
            persist_input_settings(
                &win,
                &st_rc,
                false,
                &format!("已恢复默认型号「{def_hw}」"),
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_device_stat(move |key| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.selected_device_stat = Some(key.to_string());
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_request_delete_device(move |name, dev_id| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.pending_delete_device = Some((name.to_string(), dev_id.to_string()));
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_cancel_delete_device(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.pending_delete_device = None;
            sync_stats_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_confirm_delete_device(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let Some((dev_name, dev_id)) = st.pending_delete_device.take() else {
                return;
            };
            let _ = delete_device_in_stats_dir(&typing_stats_dir(), &dev_name, &dev_id);
            reload_stats(&mut st, &default_today());
            let del_key = if !dev_id.is_empty() {
                format!("id:{dev_id}")
            } else {
                format!("name:{dev_name}")
            };
            if st.selected_device_stat.as_deref() == Some(del_key.as_str()) {
                st.selected_device_stat = None;
            }
            sync_stats_to_ui(&win, &st);
            show_toast(&win, &mut st, &format!("已删除设备「{dev_name}」的统计记录"));
        });
    }

    // ---- Input callbacks ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_schema(move |id| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                let schema = id.to_string();
                if matches!(
                    schema.as_str(),
                    "zheguang_pinyin"
                        | "zheguang_flypy"
                        | "zheguang_ziranma"
                        | "zheguang_microsoft"
                        | "zheguang_wubi86"
                        | "zheguang_wubi86_pinyin"
                ) {
                    if CoreInputSettings::is_double_pinyin_schema(&schema) {
                        st.settings.core.last_double_schema = schema.clone();
                    }
                    if CoreInputSettings::is_wubi_schema(&schema) {
                        st.settings.core.last_wubi_schema = schema.clone();
                    }
                    st.settings.core.schema = schema;
                }
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已切换输入方案");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_wubi_option(move |key| {
            let Some(win) = weak.upgrade() else { return };
            let (needs_patch_deploy, toast) = {
                let mut st = st_rc.borrow_mut();
                let c = &mut st.settings.core;
                let res = match key.as_str() {
                    "wubi_auto_select" => {
                        c.wubi_auto_select = !c.wubi_auto_select;
                        (true, "已更新四码唯一自动上屏")
                    }
                    "wubi_code_hint" => {
                        c.wubi_code_hint = !c.wubi_code_hint;
                        (false, "已更新编码与反查提示")
                    }
                    "wubi_user_dict" => {
                        c.wubi_user_dict = !c.wubi_user_dict;
                        (true, "已更新动态调频")
                    }
                    "wubi_auto_encode" => {
                        c.wubi_auto_encode = !c.wubi_auto_encode;
                        (true, "已更新连续打字自动造词")
                    }
                    "wubi_single_char_first" => {
                        c.wubi_single_char_first = !c.wubi_single_char_first;
                        (true, "已更新单字优先")
                    }
                    "wubi_semicolon_select" => {
                        c.wubi_semicolon_select = !c.wubi_semicolon_select;
                        (false, "已更新分号 / 引号选重")
                    }
                    _ => (false, "已保存设置"),
                };
                sync_input_to_ui(&win, &st);
                res
            };
            persist_input_settings(&win, &st_rc, needs_patch_deploy, toast);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_wubi_auto_clear(move |mode| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.wubi_auto_clear =
                    normalize_wubi_auto_clear(mode.as_str()).to_string();
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, true, "已更新空码清屏策略");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_linux_skin_enabled(move || {
            let Some(win) = weak.upgrade() else { return };
            let (enabled, toast) = {
                let mut st = st_rc.borrow_mut();
                st.settings.skin.linux_enabled = !st.settings.skin.linux_enabled;
                let en = st.settings.skin.linux_enabled;
                let msg = if en {
                    "已启用晢珖外观（即时应用到 Fcitx5）".to_string()
                } else {
                    match crate::fcitx5_theme::restore_backed_up_theme() {
                        Ok(restored) => format!("已关闭晢珖外观，恢复原主题：{restored}"),
                        Err(e) => format!("已关闭晢珖外观（恢复原主题失败：{e}）"),
                    }
                };
                sync_input_to_ui(&win, &st);
                (en, msg)
            };
            let _ = enabled;
            persist_input_settings(&win, &st_rc, false, &toast);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_skin_mode(move |mode| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.mode = mode.to_string();
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已切换外观模式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_follow_accent(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.follow_accent = !st.settings.skin.follow_accent;
                if st.settings.skin.follow_accent {
                    st.settings.skin.package.clear();
                    st.settings.skin.preset = "default".to_string();
                }
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新主题色跟随");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_first_pill_only(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.first_pill_only = !st.settings.skin.first_pill_only;
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新候选词气泡样式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_preset(move |id| {
            let Some(win) = weak.upgrade() else { return };
            let toast = if id == "default" {
                "已切换为默认皮肤"
            } else if id == "custom" {
                "已切换为自定义颜色"
            } else {
                "已切换皮肤预设"
            };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                if st.editor_pkg.is_some() {
                    st.editor_pkg = None;
                    st.editor_dir = None;
                    sync_editor_to_ui(&win, &st);
                }
                st.settings.skin.package.clear();
                st.settings.skin.preset = id.to_string();
                if id != "default" {
                    st.settings.skin.follow_accent = false;
                }
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, toast);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_seed_hex(move |hex| {
            let Some(win) = weak.upgrade() else { return };
            if let Some(seed) = parse_skin_seed(&hex) {
                {
                    let mut st = st_rc.borrow_mut();
                    ensure_linux_skin_enabled(&mut st);
                    if st.editor_pkg.is_some() {
                        st.editor_pkg = None;
                        st.editor_dir = None;
                        sync_editor_to_ui(&win, &st);
                    }
                    st.settings.skin.package.clear();
                    st.settings.skin.seed = seed;
                    st.settings.skin.preset = "custom".to_string();
                    st.settings.skin.follow_accent = false;
                    sync_input_to_ui(&win, &st);
                }
                persist_input_settings(&win, &st_rc, false, "已应用自定义主题色");
            } else {
                let mut st = st_rc.borrow_mut();
                show_toast(&win, &mut st, "请输入 6 位十六进制颜色，例如 #4285F4");
            }
        });
    }

    // ---- Appearance v2 callbacks (SSF / .zgskin / Layout / Font / Colors / Editor) ----
    {
        let weak = ui.as_weak();
        ui.on_import_skin_file(move || {
            let Some(win) = weak.upgrade() else { return };
            let dialog = rfd::FileDialog::new()
                .set_title("导入搜狗皮肤 (.ssf) 或晢珖皮肤 (.zgskin)")
                .add_filter("皮肤文件 (*.ssf, *.zgskin)", &["ssf", "zgskin"])
                .add_filter("搜狗皮肤 (*.ssf)", &["ssf"])
                .add_filter("晢珖皮肤 (*.zgskin)", &["zgskin"]);
            spawn_file_dialog(&win, dialog, false, |win, st_rc, path| {
                let ext = path
                    .extension()
                    .and_then(|s| s.to_str())
                    .map(|s| s.to_ascii_lowercase())
                    .unwrap_or_default();
                let sdir = skins_dir();
                let res = if ext == "zgskin" || ext == "zip" {
                    import_zgskin_zip(&path, &sdir)
                } else {
                    import_ssf_file(&path, &sdir)
                };
                match res {
                    Ok(installed) => {
                        let msg = format!("已导入并启用皮肤「{}」", installed.package.name);
                        {
                            let mut st = st_rc.borrow_mut();
                            ensure_linux_skin_enabled(&mut st);
                            st.d2d_preview.borrow_mut().invalidate_assets();
                            if st.editor_pkg.is_some() {
                                st.editor_pkg = None;
                                st.editor_dir = None;
                                sync_editor_to_ui(win, &st);
                            }
                            st.installed_skins = list_installed_skins(&sdir);
                            st.settings.skin.package = installed.package.id;
                            st.settings.skin.font_size = 0;
                            st.settings.skin.revision = st.settings.skin.revision.wrapping_add(1);
                            apply_theme_and_skin(win, &st);
                        }
                        persist_input_settings(win, st_rc, false, &msg);
                    }
                    Err(err) => {
                        let mut st = st_rc.borrow_mut();
                        append_output(win, &mut st, &format!("[皮肤导入失败] {err}"));
                        show_toast(win, &mut st, &format!("导入失败：{err}"));
                    }
                }
            });
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_create_blank_skin(move || {
            let Some(win) = weak.upgrade() else { return };
            let sdir = skins_dir();
            match create_blank_skin(&sdir, "我的自定义皮肤") {
                Ok(created) => {
                    {
                        let mut st = st_rc.borrow_mut();
                        ensure_linux_skin_enabled(&mut st);
                        st.d2d_preview.borrow_mut().invalidate_assets();
                        st.installed_skins = list_installed_skins(&sdir);
                        st.settings.skin.package = created.package.id.clone();
                        st.settings.skin.revision = st.settings.skin.revision.wrapping_add(1);
                        st.editor_pkg = Some(created.package);
                        st.editor_dir = Some(created.dir);
                        st.editor_scheme = "h1".to_string();
                        win.set_editor_advanced_open(false);
                        sync_editor_to_ui(&win, &st);
                        apply_theme_and_skin(&win, &st);
                    }
                    persist_input_settings(&win, &st_rc, false, "已新建自定义皮肤，点击「选择图片…」后可在顶部预览框直接拖动缩放");
                }
                Err(err) => {
                    let mut st = st_rc.borrow_mut();
                    show_toast(&win, &mut st, &format!("新建失败：{err}"));
                }
            }
        });
    }
    {
        ui.on_open_skins_folder(move || {
            open_folder_in_explorer(&skins_dir());
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_skin_package(move |id| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                if st.editor_pkg.as_ref().map(|p| p.id.as_str()) != Some(id.as_str())
                    && st.editor_pkg.is_some()
                {
                    st.editor_pkg = None;
                    st.editor_dir = None;
                    sync_editor_to_ui(&win, &st);
                }
                st.settings.skin.package = id.to_string();
                st.settings.skin.revision = st.settings.skin.revision.wrapping_add(1);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已切换皮肤包");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_edit_skin_package(move |id| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if let Some(ins) = st.installed_skins.iter().find(|s| s.package.id == id.as_str()).cloned() {
                st.d2d_preview.borrow_mut().invalidate_assets();
                st.editor_pkg = Some(ins.package);
                st.editor_dir = Some(ins.dir);
                st.editor_scheme = "h1".to_string();
                win.set_editor_advanced_open(false);
                sync_editor_to_ui(&win, &st);
                render_live_preview_frame(&win, &st, true);
                show_toast(&win, &mut st, "已打开皮肤包编辑器 · 可在上方预览框直接拖动与缩放图片");
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_export_skin_package(move |id| {
            let Some(win) = weak.upgrade() else { return };
            let found = st_rc
                .borrow()
                .installed_skins
                .iter()
                .find(|s| s.package.id == id.as_str())
                .cloned();
            let Some(ins) = found else { return };
            let default_name = format!("{}.zgskin", ins.package.name);
            let dialog = rfd::FileDialog::new()
                .set_title("导出晢珖皮肤包 (.zgskin)")
                .set_file_name(&default_name)
                .add_filter("晢珖皮肤包 (*.zgskin)", &["zgskin"]);
            let ins_dir = ins.dir;
            spawn_file_dialog(&win, dialog, true, move |win, st_rc, dest| {
                let mut st = st_rc.borrow_mut();
                match export_zgskin_zip(&ins_dir, &dest) {
                    Ok(()) => show_toast(win, &mut st, "已导出 .zgskin 皮肤包"),
                    Err(e) => show_toast(win, &mut st, &format!("导出失败：{e}")),
                }
            });
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_delete_skin_package(move |id| {
            let Some(win) = weak.upgrade() else { return };
            let sdir = skins_dir();
            if let Err(e) = delete_skin_package(&sdir, &id) {
                let mut st = st_rc.borrow_mut();
                show_toast(&win, &mut st, &format!("删除失败：{e}"));
                return;
            }
            {
                let mut st = st_rc.borrow_mut();
                if st.settings.skin.package == id.as_str() {
                    st.settings.skin.package.clear();
                }
                if st.editor_pkg.as_ref().map(|p| p.id.as_str()) == Some(id.as_str()) {
                    st.editor_pkg = None;
                    st.editor_dir = None;
                    sync_editor_to_ui(&win, &st);
                }
                st.d2d_preview.borrow_mut().invalidate_assets();
                st.installed_skins = list_installed_skins(&sdir);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已删除皮肤包");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_appearance_defaults(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                let keep_linux = st.settings.skin.linux_enabled;
                st.settings.skin = SkinConfig::default();
                st.settings.skin.linux_enabled = keep_linux;
                st.editor_pkg = None;
                st.editor_dir = None;
                sync_editor_to_ui(&win, &st);
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已恢复默认外观");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_orientation(move |o| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.orientation = o.to_string();
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已切换候选排列方向");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_window_mode(move |m| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.window_mode = m.to_string();
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已切换窗口样式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_apply_font_families(move |ch, en| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.font_ch = ch.trim().to_string();
                st.settings.skin.font_en = en.trim().to_string();
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已应用自定义字体");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_font_size(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                let base = if st.settings.skin.font_size <= 0 {
                    17
                } else {
                    st.settings.skin.font_size
                };
                st.settings.skin.font_size = (base + delta).clamp(10, 36);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已调整字号");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_font_size(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.font_size = 0;
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "字号已恢复跟随皮肤");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_scale(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.scale_pct =
                    (st.settings.skin.scale_pct + delta * 5).clamp(50, 150);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已调整候选窗缩放");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_opacity(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.opacity_pct =
                    (st.settings.skin.opacity_pct + delta * 5).clamp(40, 100);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已调整候选窗不透明度");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_board_radius(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                let base = if st.settings.skin.board_radius < 0 {
                    14
                } else {
                    st.settings.skin.board_radius
                };
                st.settings.skin.board_radius = (base + delta * 2).clamp(0, 28);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已调整窗口圆角");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_board_radius(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.board_radius = -1;
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "窗口圆角已恢复自动");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_pill_radius(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                let base = if st.settings.skin.pill_radius < 0 {
                    8
                } else {
                    st.settings.skin.pill_radius
                };
                st.settings.skin.pill_radius = (base + delta * 2).clamp(0, 20);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已调整气泡圆角");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_pill_radius(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.pill_radius = -1;
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "气泡圆角已恢复自动");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_border_width(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                let base = if st.settings.skin.border_width_x10 < 0 {
                    10
                } else {
                    st.settings.skin.border_width_x10
                };
                st.settings.skin.border_width_x10 = (base + delta * 5).clamp(0, 40);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已调整边框宽度");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_border_width(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.border_width_x10 = -1;
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "边框宽度已恢复自动");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_candidate_gap(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                let base = if st.settings.skin.candidate_gap < 0 {
                    12
                } else {
                    st.settings.skin.candidate_gap
                };
                st.settings.skin.candidate_gap = (base + delta * 2).clamp(0, 32);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已调整候选词间距");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_candidate_gap(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.candidate_gap = -1;
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "候选间距已恢复自动");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_number_format(move |fmt| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                st.settings.skin.number_format = fmt.to_string();
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新候选序号格式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_show_controls(move |c| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.skin.show_controls = c.to_string();
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新控制按钮显示");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_statusbar_mode(move |m| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.skin.statusbar_mode = m.to_string();
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新悬浮状态栏模式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_statusbar_opacity(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.skin.statusbar_opacity_pct =
                    (st.settings.skin.statusbar_opacity_pct + delta * 5).clamp(50, 100);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已调整状态栏不透明度");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_statusbar_position(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.skin.statusbar_x = crate::skin_settings::STATUSBAR_POS_AUTO;
                st.settings.skin.statusbar_y = crate::skin_settings::STATUSBAR_POS_AUTO;
                st.settings.skin.revision = st.settings.skin.revision.wrapping_add(1);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已重置悬浮状态栏位置");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_set_color_override(move |slot, val| {
            let Some(win) = weak.upgrade() else { return };
            let trimmed = val.trim();
            let parsed = if trimmed.is_empty() {
                0
            } else {
                let c = parse_optional_argb(trimmed);
                if c == 0 {
                    let mut st = st_rc.borrow_mut();
                    show_toast(&win, &mut st, "请输入 6 位或 8 位十六进制色值，如 #400080");
                    return;
                }
                c
            };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                let sk = &mut st.settings.skin;
                match slot.as_str() {
                    "bg" => sk.color_bg = parsed,
                    "border" => sk.color_border = parsed,
                    "pinyin" => sk.color_pinyin = parsed,
                    "first" => sk.color_first = parsed,
                    "candidate" => sk.color_candidate = parsed,
                    "number" => sk.color_number = parsed,
                    "comment" => sk.color_comment = parsed,
                    "pill" => sk.color_pill = parsed,
                    _ => {}
                }
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(
                &win,
                &st_rc,
                false,
                if parsed == 0 {
                    "已恢复该项自动配色"
                } else {
                    "已应用自定义颜色覆盖"
                },
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clear_all_color_overrides(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                ensure_linux_skin_enabled(&mut st);
                let sk = &mut st.settings.skin;
                sk.color_bg = 0;
                sk.color_border = 0;
                sk.color_pinyin = 0;
                sk.color_first = 0;
                sk.color_candidate = 0;
                sk.color_number = 0;
                sk.color_comment = 0;
                sk.color_pill = 0;
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已清除全部颜色覆盖");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_select_scheme(move |scheme| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            collect_editor_from_ui(&win, &mut st);
            st.editor_scheme = scheme.to_string();
            sync_editor_to_ui(&win, &st);
            render_live_preview_frame(&win, &st, true);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_drag_image(move |dx_logical, dy_logical| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let scheme = st.editor_scheme.clone();
            let m = st.preview_metrics.get();
            let dpi_scale = (m.dpi as f32 / 96.0).max(1.0);
            let (fit, ref_w, ref_h) = if scheme == "statusbar" {
                (
                    m.sb_fit.max(0.05),
                    m.sb_drag_ref_w_px.max(1.0),
                    m.sb_drag_ref_h_px.max(1.0),
                )
            } else {
                (
                    m.popup_fit.max(0.05),
                    m.popup_drag_ref_w_px.max(1.0),
                    m.popup_drag_ref_h_px.max(1.0),
                )
            };
            let dx_dev = dx_logical * dpi_scale / fit;
            let dy_dev = dy_logical * dpi_scale / fit;
            let changed = if let Some(pkg) = st.editor_pkg.as_mut() {
                let (has_img, mode, _scale, off_x, off_y, _op) =
                    scheme_transform_mut(pkg, &scheme);
                if has_img {
                    let lim = match *mode {
                        ImageFitMode::Cover => 2.5f32,
                        ImageFitMode::NineSlice => 1.5f32,
                    };
                    *off_x = (*off_x + dx_dev / ref_w).clamp(-lim, lim);
                    *off_y = (*off_y + dy_dev / ref_h).clamp(-lim, lim);
                    true
                } else {
                    false
                }
            } else {
                false
            };
            if changed {
                render_live_preview_frame(&win, &st, false);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_zoom_wheel(move |delta_y| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let scheme = st.editor_scheme.clone();
            let steps = (delta_y / 120.0).clamp(-3.0, 3.0);
            let factor = 1.12_f32.powf(steps);
            let updated = if let Some(pkg) = st.editor_pkg.as_mut() {
                let (has_img, mode, scale, _ox, _oy, _op) = scheme_transform_mut(pkg, &scheme);
                if has_img {
                    let (min_s, max_s) = match *mode {
                        ImageFitMode::Cover => (0.2f32, 4.0f32),
                        ImageFitMode::NineSlice => (0.35f32, 2.5f32),
                    };
                    *scale = (*scale * factor).clamp(min_s, max_s);
                    Some(*scale)
                } else {
                    None
                }
            } else {
                None
            };
            if let Some(new_s) = updated {
                win.set_editor_image_scale(new_s);
                win.set_editor_image_scale_text(SharedString::from(format!(
                    "{}%",
                    (new_s * 100.0).round() as i32
                )));
                render_live_preview_frame(&win, &st, false);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_corner_zoom(move |delta_px| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let scheme = st.editor_scheme.clone();
            let factor = (1.0 + delta_px * 0.006).clamp(0.5, 2.0);
            let updated = if let Some(pkg) = st.editor_pkg.as_mut() {
                let (has_img, mode, scale, _ox, _oy, _op) = scheme_transform_mut(pkg, &scheme);
                if has_img {
                    let (min_s, max_s) = match *mode {
                        ImageFitMode::Cover => (0.2f32, 4.0f32),
                        ImageFitMode::NineSlice => (0.35f32, 2.5f32),
                    };
                    *scale = (*scale * factor).clamp(min_s, max_s);
                    Some(*scale)
                } else {
                    None
                }
            } else {
                None
            };
            if let Some(new_s) = updated {
                win.set_editor_image_scale(new_s);
                win.set_editor_image_scale_text(SharedString::from(format!(
                    "{}%",
                    (new_s * 100.0).round() as i32
                )));
                render_live_preview_frame(&win, &st, false);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_set_image_scale(move |val| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let scheme = st.editor_scheme.clone();
            let updated = if let Some(pkg) = st.editor_pkg.as_mut() {
                let (has_img, mode, scale, _ox, _oy, _op) = scheme_transform_mut(pkg, &scheme);
                if has_img {
                    let (min_s, max_s) = match *mode {
                        ImageFitMode::Cover => (0.2f32, 4.0f32),
                        ImageFitMode::NineSlice => (0.35f32, 2.5f32),
                    };
                    *scale = val.clamp(min_s, max_s);
                    Some(*scale)
                } else {
                    None
                }
            } else {
                None
            };
            if let Some(new_s) = updated {
                win.set_editor_image_scale_text(SharedString::from(format!(
                    "{}%",
                    (new_s * 100.0).round() as i32
                )));
                render_live_preview_frame(&win, &st, false);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_set_image_opacity(move |val| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let scheme = st.editor_scheme.clone();
            let updated = if let Some(pkg) = st.editor_pkg.as_mut() {
                let (has_img, _mode, _scale, _ox, _oy, op) = scheme_transform_mut(pkg, &scheme);
                if has_img {
                    *op = val.clamp(0.1, 1.0);
                    Some(*op)
                } else {
                    None
                }
            } else {
                None
            };
            if let Some(new_op) = updated {
                win.set_editor_image_opacity_text(SharedString::from(format!(
                    "{}%",
                    (new_op * 100.0).round() as i32
                )));
                render_live_preview_frame(&win, &st, false);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_set_image_mode(move |mode_str| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let scheme = st.editor_scheme.clone();
            let new_mode = if mode_str == "nine_slice" {
                ImageFitMode::NineSlice
            } else {
                ImageFitMode::Cover
            };
            if let Some(pkg) = st.editor_pkg.as_mut() {
                let (_has_img, mode, scale, off_x, off_y, _op) =
                    scheme_transform_mut(pkg, &scheme);
                if *mode != new_mode {
                    *mode = new_mode;
                    *scale = 1.0;
                    *off_x = 0.0;
                    *off_y = 0.0;
                }
                sync_editor_transform_controls_to_ui(&win, pkg, &scheme);
            }
            render_live_preview_frame(&win, &st, true);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_reset_image_transform(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let scheme = st.editor_scheme.clone();
            if let Some(pkg) = st.editor_pkg.as_mut() {
                let (_has_img, _mode, scale, off_x, off_y, op) =
                    scheme_transform_mut(pkg, &scheme);
                *scale = 1.0;
                *off_x = 0.0;
                *off_y = 0.0;
                *op = 1.0;
                sync_editor_transform_controls_to_ui(&win, pkg, &scheme);
            }
            render_live_preview_frame(&win, &st, false);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_apply_image_to_all(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            collect_editor_from_ui(&win, &mut st);
            let scheme = st.editor_scheme.clone();
            if scheme == "statusbar" {
                return;
            }
            if let Some(pkg) = st.editor_pkg.as_mut() {
                let (img, mode, scale, ox, oy, op) = match scheme.as_str() {
                    "v1" => (
                        pkg.vertical_combined.image.clone(),
                        pkg.vertical_combined.image_mode,
                        pkg.vertical_combined.image_scale,
                        pkg.vertical_combined.image_offset_x,
                        pkg.vertical_combined.image_offset_y,
                        pkg.vertical_combined.image_opacity,
                    ),
                    "h2" => (
                        pkg.horizontal_split.candidate_image.clone(),
                        pkg.horizontal_split.candidate_image_mode,
                        pkg.horizontal_split.candidate_image_scale,
                        pkg.horizontal_split.candidate_image_offset_x,
                        pkg.horizontal_split.candidate_image_offset_y,
                        pkg.horizontal_split.candidate_image_opacity,
                    ),
                    "v2" => (
                        pkg.vertical_split.candidate_image.clone(),
                        pkg.vertical_split.candidate_image_mode,
                        pkg.vertical_split.candidate_image_scale,
                        pkg.vertical_split.candidate_image_offset_x,
                        pkg.vertical_split.candidate_image_offset_y,
                        pkg.vertical_split.candidate_image_opacity,
                    ),
                    _ => (
                        pkg.horizontal_combined.image.clone(),
                        pkg.horizontal_combined.image_mode,
                        pkg.horizontal_combined.image_scale,
                        pkg.horizontal_combined.image_offset_x,
                        pkg.horizontal_combined.image_offset_y,
                        pkg.horizontal_combined.image_opacity,
                    ),
                };
                if img.trim().is_empty() {
                    return;
                }
                for sc in [&mut pkg.horizontal_combined, &mut pkg.vertical_combined] {
                    sc.image = img.clone();
                    sc.image_mode = mode;
                    sc.image_scale = scale;
                    sc.image_offset_x = ox;
                    sc.image_offset_y = oy;
                    sc.image_opacity = op;
                }
                for sp in [&mut pkg.horizontal_split, &mut pkg.vertical_split] {
                    sp.candidate_image = img.clone();
                    sp.candidate_image_mode = mode;
                    sp.candidate_image_scale = scale;
                    sp.candidate_image_offset_x = ox;
                    sp.candidate_image_offset_y = oy;
                    sp.candidate_image_opacity = op;
                }
            }
            render_live_preview_frame(&win, &st, true);
            show_toast(&win, &mut st, "已将当前背景图与构图同步到横排/竖排及合/分窗口方案");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_live_changed(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            collect_editor_from_ui(&win, &mut st);
            if let Some(pkg) = &st.editor_pkg {
                sync_editor_color_swatches(&win, pkg);
            }
            render_live_preview_frame(&win, &st, false);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_select_hslice_mode(move |mode| {
            let Some(win) = weak.upgrade() else { return };
            win.set_editor_hslice_mode(mode);
            let mut st = st_rc.borrow_mut();
            collect_editor_from_ui(&win, &mut st);
            render_live_preview_frame(&win, &st, false);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_select_vslice_mode(move |mode| {
            let Some(win) = weak.upgrade() else { return };
            win.set_editor_vslice_mode(mode);
            let mut st = st_rc.borrow_mut();
            collect_editor_from_ui(&win, &mut st);
            render_live_preview_frame(&win, &st, false);
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_editor_pick_image(move || {
            let Some(win) = weak.upgrade() else { return };
            let dialog = rfd::FileDialog::new()
                .set_title("选择皮肤背景图片（支持静态与 GIF/APNG 动图）")
                .add_filter(
                    "图片/动图 (*.png, *.gif, *.apng, *.jpg, *.bmp, *.webp)",
                    &["png", "gif", "apng", "jpg", "jpeg", "bmp", "webp"],
                );
            spawn_file_dialog(&win, dialog, false, |win, st_rc, src| {
                let mut st = st_rc.borrow_mut();
                collect_editor_from_ui(win, &mut st);
                let Some(dir) = st.editor_dir.clone() else { return };
                let scheme = st.editor_scheme.clone();
                let slot_stem = match scheme.as_str() {
                    "v1" => "bg_v1",
                    "h2" => "bg_h2",
                    "v2" => "bg_v2",
                    "statusbar" => "statusbar_bg",
                    _ => "bg_h1",
                };
                match copy_image_into_skin(&dir, &src, slot_stem) {
                    Ok(dest_name) => {
                        if let Some(pkg) = st.editor_pkg.as_mut() {
                            match scheme.as_str() {
                                "v1" => {
                                    let sc = &mut pkg.vertical_combined;
                                    let had_cuts = sc.horizontal_slice.start > 0
                                        || sc.vertical_slice.start > 0;
                                    sc.image = dest_name;
                                    if !had_cuts {
                                        sc.image_mode = ImageFitMode::Cover;
                                    }
                                    sc.image_scale = 1.0;
                                    sc.image_offset_x = 0.0;
                                    sc.image_offset_y = 0.0;
                                }
                                "h2" => {
                                    let sc = &mut pkg.horizontal_split;
                                    let had_cuts = sc.candidate_horizontal_slice.start > 0
                                        || sc.candidate_vertical_slice.start > 0;
                                    sc.candidate_image = dest_name;
                                    if !had_cuts {
                                        sc.candidate_image_mode = ImageFitMode::Cover;
                                    }
                                    sc.candidate_image_scale = 1.0;
                                    sc.candidate_image_offset_x = 0.0;
                                    sc.candidate_image_offset_y = 0.0;
                                }
                                "v2" => {
                                    let sc = &mut pkg.vertical_split;
                                    let had_cuts = sc.candidate_horizontal_slice.start > 0
                                        || sc.candidate_vertical_slice.start > 0;
                                    sc.candidate_image = dest_name;
                                    if !had_cuts {
                                        sc.candidate_image_mode = ImageFitMode::Cover;
                                    }
                                    sc.candidate_image_scale = 1.0;
                                    sc.candidate_image_offset_x = 0.0;
                                    sc.candidate_image_offset_y = 0.0;
                                }
                                "statusbar" => {
                                    let sb = &mut pkg.status_bar;
                                    sb.image = dest_name;
                                    if sb.buttons.is_empty() && sb.overlays.is_empty() {
                                        sb.image_mode = ImageFitMode::Cover;
                                    }
                                    sb.image_scale = 1.0;
                                    sb.image_offset_x = 0.0;
                                    sb.image_offset_y = 0.0;
                                }
                                _ => {
                                    let sc = &mut pkg.horizontal_combined;
                                    let had_cuts = sc.horizontal_slice.start > 0
                                        || sc.vertical_slice.start > 0;
                                    sc.image = dest_name;
                                    if !had_cuts {
                                        sc.image_mode = ImageFitMode::Cover;
                                    }
                                    sc.image_scale = 1.0;
                                    sc.image_offset_x = 0.0;
                                    sc.image_offset_y = 0.0;
                                }
                            }
                        }
                        st.d2d_preview.borrow_mut().invalidate_assets();
                        sync_editor_to_ui(win, &st);
                        render_live_preview_frame(win, &st, true);
                        show_toast(win, &mut st, "已加载图片 · 直接在顶部预览框拖动定位、滚轮缩放，满意后点击保存");
                    }
                    Err(e) => {
                        show_toast(win, &mut st, &format!("加载图片失败：{e}"));
                    }
                }
            });
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_clear_image(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            collect_editor_from_ui(&win, &mut st);
            let scheme = st.editor_scheme.clone();
            if let Some(pkg) = st.editor_pkg.as_mut() {
                match scheme.as_str() {
                    "v1" => pkg.vertical_combined.image.clear(),
                    "h2" => pkg.horizontal_split.candidate_image.clear(),
                    "v2" => pkg.vertical_split.candidate_image.clear(),
                    "statusbar" => pkg.status_bar.image.clear(),
                    _ => pkg.horizontal_combined.image.clear(),
                }
            }
            sync_editor_to_ui(&win, &st);
            render_live_preview_frame(&win, &st, true);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_save(move || {
            let Some(win) = weak.upgrade() else { return };
            let save_res = {
                let mut st = st_rc.borrow_mut();
                collect_editor_from_ui(&win, &mut st);
                if let (Some(dir), Some(pkg)) = (st.editor_dir.clone(), st.editor_pkg.clone()) {
                    let r = save_skin_package_to_dir(&dir, &pkg);
                    if r.is_ok() {
                        ensure_linux_skin_enabled(&mut st);
                        st.d2d_preview.borrow_mut().invalidate_assets();
                        st.installed_skins = list_installed_skins(&skins_dir());
                        st.settings.skin.revision = st.settings.skin.revision.wrapping_add(1);
                        apply_theme_and_skin(&win, &st);
                    }
                    r
                } else {
                    Err("未打开皮肤包".to_string())
                }
            };
            match save_res {
                Ok(()) => persist_input_settings(&win, &st_rc, false, "皮肤包修改已保存并即时生效"),
                Err(e) => {
                    let mut st = st_rc.borrow_mut();
                    show_toast(&win, &mut st, &format!("保存皮肤失败：{e}"));
                }
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_editor_close(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.editor_pkg = None;
            st.editor_dir = None;
            sync_editor_to_ui(&win, &st);
            render_live_preview_frame(&win, &st, true);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_correction(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.correction = !st.settings.core.correction;
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新智能纠错");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_correction_sub(move |idx| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                match idx {
                    0 => st.settings.core.neighbor = !st.settings.core.neighbor,
                    1 => st.settings.core.transposition = !st.settings.core.transposition,
                    2 => st.settings.core.extra = !st.settings.core.extra,
                    3 => st.settings.core.omission = !st.settings.core.omission,
                    _ => {}
                }
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新纠错细分");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_correction_strength(move |strength| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.correction_strength =
                    normalize_correction_strength(strength.as_str()).to_string();
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新纠错强度");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_fuzzy_enabled(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.fuzzy_enabled = !st.settings.core.fuzzy_enabled;
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, true, "已更新模糊音总开关");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_fuzzy_rule(move |gid| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                let id_str = gid.to_string();
                if st.settings.core.fuzzy_rules.contains(&id_str) {
                    st.settings.core.fuzzy_rules.remove(&id_str);
                } else {
                    st.settings.core.fuzzy_rules.insert(id_str);
                    st.settings.core.fuzzy_enabled = true;
                }
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, true, "已更新模糊音规则");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_behavior(move |key| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                let c = &mut st.settings.core;
                match key.as_str() {
                    "rare_chars" => c.rare_chars = !c.rare_chars,
                    "mixed_input" => c.mixed_input = !c.mixed_input,
                    "pangu_auto_space" => c.pangu_auto_space = !c.pangu_auto_space,
                    "pinyin_abbrev" => {
                        c.toggle_active_pinyin_abbrev();
                    }
                    "capital_english_compose" => {
                        c.capital_english_compose = !c.capital_english_compose
                    }
                    "chinese_punct" => c.chinese_punct = !c.chinese_punct,
                    "auto_pair" => c.auto_pair = !c.auto_pair,
                    "show_pinyin" => c.show_pinyin = !c.show_pinyin,
                    "embed_preedit" => c.embed_preedit = !c.embed_preedit,
                    "traditional" => c.traditional = !c.traditional,
                    "emoji" => c.emoji = !c.emoji,
                    "full_shape" => c.full_shape = !c.full_shape,
                    _ => {}
                }
                sync_input_to_ui(&win, &st);
                if matches!(key.as_str(), "embed_preedit" | "show_pinyin") {
                    apply_theme_and_skin(&win, &st);
                }
            }
            let needs_patch_deploy = key.as_str() == "pinyin_abbrev";
            persist_input_settings(
                &win,
                &st_rc,
                needs_patch_deploy,
                if needs_patch_deploy {
                    "已更新简拼输入"
                } else {
                    "已保存设置"
                },
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_switch_behavior(move |val| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.switch_behavior = normalize_switch_behavior(val.as_str()).to_string();
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新切换输入法行为");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_page_size(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                collect_input_edits(&win, &mut st);
                st.settings.core.page_size = clamp_page_size(st.settings.core.page_size + delta);
                sync_input_to_ui(&win, &st);
                apply_theme_and_skin(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新每页候选条数");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_step_candidate_limit(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                collect_input_edits(&win, &mut st);
                st.settings.core.candidate_limit =
                    clamp_candidate_limit(st.settings.core.candidate_limit + delta);
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新候选读取上限");
        });
    }
    let find_shortcut_conflict =
        |st: &AppState, target: ShortcutCaptureTarget, candidate: &str| -> Option<&'static str> {
            let entries = [
                (
                    ShortcutCaptureTarget::AsciiMode,
                    normalize_ascii_mode_shortcut(&st.settings.core.ascii_mode_shortcut),
                ),
                (
                    ShortcutCaptureTarget::DeleteCandidate,
                    normalize_delete_candidate_shortcut(&st.settings.core.delete_candidate_shortcut),
                ),
                (
                    ShortcutCaptureTarget::Traditional,
                    normalize_shortcut(&st.settings.core.traditional_shortcut),
                ),
                (
                    ShortcutCaptureTarget::FullShape,
                    normalize_shortcut(&st.settings.core.full_shape_shortcut),
                ),
                (
                    ShortcutCaptureTarget::ChinesePunct,
                    normalize_shortcut(&st.settings.core.chinese_punct_shortcut),
                ),
                (
                    ShortcutCaptureTarget::Clipboard,
                    normalize_shortcut(&st.settings.core.clipboard_shortcut),
                ),
                (
                    ShortcutCaptureTarget::VoiceMode,
                    normalize_shortcut(&st.settings.core.voice_mode_shortcut),
                ),
            ];
            for (other_target, existing) in entries {
                if other_target != target && existing != "none" && existing == candidate {
                    return Some(other_target.label());
                }
            }
            if target != ShortcutCaptureTarget::PagePrev
                && parse_paging_shortcut_list(&st.settings.core.page_prev_shortcuts)
                    .iter()
                    .any(|item| item == candidate)
            {
                return Some(ShortcutCaptureTarget::PagePrev.label());
            }
            if target != ShortcutCaptureTarget::PageNext
                && parse_paging_shortcut_list(&st.settings.core.page_next_shortcuts)
                    .iter()
                    .any(|item| item == candidate)
            {
                return Some(ShortcutCaptureTarget::PageNext.label());
            }
            None
        };
    let set_shortcut_for_target =
        |st: &mut AppState, target: ShortcutCaptureTarget, value: String| match target {
            ShortcutCaptureTarget::AsciiMode => st.settings.core.ascii_mode_shortcut = value,
            ShortcutCaptureTarget::DeleteCandidate => {
                st.settings.core.delete_candidate_shortcut = value;
            }
            ShortcutCaptureTarget::Traditional => st.settings.core.traditional_shortcut = value,
            ShortcutCaptureTarget::FullShape => st.settings.core.full_shape_shortcut = value,
            ShortcutCaptureTarget::ChinesePunct => st.settings.core.chinese_punct_shortcut = value,
            ShortcutCaptureTarget::Clipboard => st.settings.core.clipboard_shortcut = value,
            ShortcutCaptureTarget::VoiceHoldKey => {
                st.settings.core.voice_hold_key = normalize_voice_hold_key(&value);
            }
            ShortcutCaptureTarget::VoiceMode => {
                st.settings.core.voice_mode_shortcut = normalize_shortcut(&value);
            }
            ShortcutCaptureTarget::PagePrev => {
                st.settings.core.page_prev_shortcuts = normalize_paging_shortcut_list(&value);
            }
            ShortcutCaptureTarget::PageNext => {
                st.settings.core.page_next_shortcuts = normalize_paging_shortcut_list(&value);
            }
            ShortcutCaptureTarget::None => {}
        };
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_capture_shortcut(move |id| {
            let Some(win) = weak.upgrade() else { return };
            let target = ShortcutCaptureTarget::from_id(id.as_str());
            let mut st = st_rc.borrow_mut();
            st.pending_solo_mod = None;
            st.shortcut_capture = if st.shortcut_capture == target {
                ShortcutCaptureTarget::None
            } else {
                target
            };
            sync_input_to_ui(&win, &st);
            sync_voice_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clear_shortcut(move |id| {
            let Some(win) = weak.upgrade() else { return };
            let target = ShortcutCaptureTarget::from_id(id.as_str());
            if target == ShortcutCaptureTarget::None {
                return;
            }
            {
                let mut st = st_rc.borrow_mut();
                st.shortcut_capture = ShortcutCaptureTarget::None;
                st.pending_solo_mod = None;
                set_shortcut_for_target(&mut st, target, "none".to_string());
                sync_input_to_ui(&win, &st);
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(
                &win,
                &st_rc,
                false,
                &format!("已清除{}快捷键", target.label()),
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_shortcut_key_pressed(move |id, ev| {
            let Some(win) = weak.upgrade() else { return };
            let target = ShortcutCaptureTarget::from_id(id.as_str());
            if target == ShortcutCaptureTarget::None {
                return;
            }
            let ctrl = ev.modifiers.control;
            let alt = ev.modifiers.alt;
            let shift = ev.modifiers.shift;
            let super_key = ev.modifiers.meta;
            let text = ev.text.as_str();

            if !ctrl && !alt && !shift && !super_key {
                if text == "\u{001b}" {
                    let mut st = st_rc.borrow_mut();
                    st.shortcut_capture = ShortcutCaptureTarget::None;
                    st.pending_solo_mod = None;
                    sync_input_to_ui(&win, &st);
                    sync_voice_to_ui(&win, &st);
                    return;
                }
                if text == "\u{0008}" {
                    {
                        let mut st = st_rc.borrow_mut();
                        st.shortcut_capture = ShortcutCaptureTarget::None;
                        st.pending_solo_mod = None;
                        set_shortcut_for_target(&mut st, target, "none".to_string());
                        sync_input_to_ui(&win, &st);
                        sync_voice_to_ui(&win, &st);
                    }
                    persist_input_settings(
                        &win,
                        &st_rc,
                        false,
                        &format!("已清除{}快捷键", target.label()),
                    );
                    return;
                }
            }

            if target == ShortcutCaptureTarget::VoiceHoldKey {
                let Some(hold_key) = voice_hold_key_from_slint_text(text) else {
                    let mut st = st_rc.borrow_mut();
                    show_toast(
                        &win,
                        &mut st,
                        "不支持该按键，请使用 Alt/Ctrl/Shift、F1–F12、CapsLock、空格或点击预设",
                    );
                    return;
                };
                {
                    let mut st = st_rc.borrow_mut();
                    st.shortcut_capture = ShortcutCaptureTarget::None;
                    st.pending_solo_mod = None;
                    st.settings.core.voice_hold_key = hold_key;
                    sync_voice_to_ui(&win, &st);
                }
                persist_input_settings(&win, &st_rc, false, "已更新长按说话键");
                return;
            }

            if is_modifier_only_slint_text(text) {
                if target == ShortcutCaptureTarget::AsciiMode {
                    let mut st = st_rc.borrow_mut();
                    if let Some(solo) = solo_modifier_from_slint_text(text) {
                        let other_mods = if solo.starts_with("Shift") {
                            ctrl || alt || super_key
                        } else {
                            shift || alt || super_key
                        };
                        if other_mods {
                            st.pending_solo_mod = None;
                        } else if st.pending_solo_mod.is_none() {
                            st.pending_solo_mod = Some(solo);
                        } else if st.pending_solo_mod != Some(solo) {
                            st.pending_solo_mod = None;
                        }
                    } else {
                        st.pending_solo_mod = None;
                    }
                }
                return;
            }

            {
                let mut st = st_rc.borrow_mut();
                st.pending_solo_mod = None;
            }

            let Some(key_name) = key_name_from_slint_text(text) else {
                let mut st = st_rc.borrow_mut();
                show_toast(&win, &mut st, "不支持该按键，请换一个字母、数字或功能键");
                return;
            };

            let sc = KeyShortcut {
                ctrl,
                alt,
                shift,
                super_key,
                key: key_name.clone(),
            };

            if matches!(
                target,
                ShortcutCaptureTarget::PagePrev | ShortcutCaptureTarget::PageNext
            ) {
                let formatted = format_paging_shortcut(&sc);
                if formatted == "none" {
                    let mut st = st_rc.borrow_mut();
                    show_toast(
                        &win,
                        &mut st,
                        "翻页键支持符号键、方向键/PgUp/PgDn/Tab、Shift+Tab/方向键或修饰组合键",
                    );
                    return;
                }
                {
                    let mut st = st_rc.borrow_mut();
                    if let Some(conflict_label) = find_shortcut_conflict(&st, target, &formatted) {
                        show_toast(
                            &win,
                            &mut st,
                            &format!("与「{conflict_label}」快捷键冲突，请换一个按键"),
                        );
                        return;
                    }
                    let current_csv = if target == ShortcutCaptureTarget::PagePrev {
                        &st.settings.core.page_prev_shortcuts
                    } else {
                        &st.settings.core.page_next_shortcuts
                    };
                    let mut list = parse_paging_shortcut_list(current_csv);
                    if list.iter().any(|item| item == &formatted) {
                        st.shortcut_capture = ShortcutCaptureTarget::None;
                        st.pending_solo_mod = None;
                        sync_input_to_ui(&win, &st);
                        show_toast(&win, &mut st, "该翻页快捷键已存在");
                        return;
                    }
                    if list.len() >= MAX_PAGING_SHORTCUTS {
                        show_toast(
                            &win,
                            &mut st,
                            &format!("单个方向最多添加 {MAX_PAGING_SHORTCUTS} 个翻页快捷键"),
                        );
                        return;
                    }
                    list.push(formatted);
                    let updated = normalize_paging_shortcut_list(&list.join(","));
                    st.shortcut_capture = ShortcutCaptureTarget::None;
                    st.pending_solo_mod = None;
                    set_shortcut_for_target(&mut st, target, updated);
                    sync_input_to_ui(&win, &st);
                }
                persist_input_settings(
                    &win,
                    &st_rc,
                    false,
                    &format!("已添加{}快捷键", target.label()),
                );
                return;
            }

            let is_shift_space = shift && key_name == "Space";
            if !ctrl && !alt && !super_key && !is_shift_space {
                let mut st = st_rc.borrow_mut();
                show_toast(
                    &win,
                    &mut st,
                    if IS_WINDOWS {
                        "组合键请同时按住 Ctrl、Alt 或 Win（或 Shift+Space）"
                    } else if IS_MACOS {
                        "组合键请同时按住 Control、Option 或 Command（或 Shift+Space）"
                    } else {
                        "组合键请同时按住 Ctrl、Alt 或 Super（或 Shift+Space）"
                    },
                );
                return;
            }

            let formatted = format_shortcut(&sc);
            {
                let mut st = st_rc.borrow_mut();
                if let Some(conflict_label) = find_shortcut_conflict(&st, target, &formatted) {
                    show_toast(
                        &win,
                        &mut st,
                        &format!("与「{conflict_label}」快捷键冲突，请换一个按键"),
                    );
                    return;
                }
                st.shortcut_capture = ShortcutCaptureTarget::None;
                st.pending_solo_mod = None;
                set_shortcut_for_target(&mut st, target, formatted);
                sync_input_to_ui(&win, &st);
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(
                &win,
                &st_rc,
                false,
                &format!("已更新{}快捷键", target.label()),
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_paging_preset(move |prev_key, next_key| {
            let Some(win) = weak.upgrade() else { return };
            let prev_k = prev_key.as_str().to_string();
            let next_k = next_key.as_str().to_string();
            let msg = {
                let mut st = st_rc.borrow_mut();
                st.shortcut_capture = ShortcutCaptureTarget::None;
                st.pending_solo_mod = None;
                let mut prev_list = parse_paging_shortcut_list(&st.settings.core.page_prev_shortcuts);
                let mut next_list = parse_paging_shortcut_list(&st.settings.core.page_next_shortcuts);
                let both_active =
                    prev_list.iter().any(|p| p == &prev_k) && next_list.iter().any(|n| n == &next_k);
                if both_active {
                    prev_list.retain(|p| p != &prev_k);
                    next_list.retain(|n| n != &next_k);
                    st.settings.core.page_prev_shortcuts =
                        normalize_paging_shortcut_list(&prev_list.join(","));
                    st.settings.core.page_next_shortcuts =
                        normalize_paging_shortcut_list(&next_list.join(","));
                    sync_input_to_ui(&win, &st);
                    "已关闭该组翻页快捷键".to_string()
                } else {
                    for (label, existing) in [
                        (
                            ShortcutCaptureTarget::AsciiMode.label(),
                            normalize_ascii_mode_shortcut(&st.settings.core.ascii_mode_shortcut),
                        ),
                        (
                            ShortcutCaptureTarget::DeleteCandidate.label(),
                            normalize_delete_candidate_shortcut(
                                &st.settings.core.delete_candidate_shortcut,
                            ),
                        ),
                        (
                            ShortcutCaptureTarget::Traditional.label(),
                            normalize_shortcut(&st.settings.core.traditional_shortcut),
                        ),
                        (
                            ShortcutCaptureTarget::FullShape.label(),
                            normalize_shortcut(&st.settings.core.full_shape_shortcut),
                        ),
                        (
                            ShortcutCaptureTarget::ChinesePunct.label(),
                            normalize_shortcut(&st.settings.core.chinese_punct_shortcut),
                        ),
                        (
                            ShortcutCaptureTarget::Clipboard.label(),
                            normalize_shortcut(&st.settings.core.clipboard_shortcut),
                        ),
                        (
                            ShortcutCaptureTarget::VoiceMode.label(),
                            normalize_shortcut(&st.settings.core.voice_mode_shortcut),
                        ),
                    ] {
                        if existing != "none" && (existing == prev_k || existing == next_k) {
                            show_toast(
                                &win,
                                &mut st,
                                &format!("与「{label}」快捷键冲突，请先调整该快捷键"),
                            );
                            return;
                        }
                    }
                    prev_list.retain(|p| p != &next_k);
                    next_list.retain(|n| n != &prev_k);
                    let need_prev = !prev_list.iter().any(|p| p == &prev_k);
                    let need_next = !next_list.iter().any(|n| n == &next_k);
                    if (need_prev && prev_list.len() >= MAX_PAGING_SHORTCUTS)
                        || (need_next && next_list.len() >= MAX_PAGING_SHORTCUTS)
                    {
                        show_toast(
                            &win,
                            &mut st,
                            &format!("单个方向最多添加 {MAX_PAGING_SHORTCUTS} 个翻页快捷键"),
                        );
                        return;
                    }
                    if need_prev {
                        prev_list.push(prev_k);
                    }
                    if need_next {
                        next_list.push(next_k);
                    }
                    st.settings.core.page_prev_shortcuts =
                        normalize_paging_shortcut_list(&prev_list.join(","));
                    st.settings.core.page_next_shortcuts =
                        normalize_paging_shortcut_list(&next_list.join(","));
                    sync_input_to_ui(&win, &st);
                    "已添加翻页快捷键组合".to_string()
                }
            };
            persist_input_settings(&win, &st_rc, false, &msg);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_remove_paging_shortcut(move |dir, raw_key| {
            let Some(win) = weak.upgrade() else { return };
            let key_str = raw_key.as_str();
            let ok = {
                let mut st = st_rc.borrow_mut();
                match dir.as_str() {
                    "page_prev" => {
                        let mut list =
                            parse_paging_shortcut_list(&st.settings.core.page_prev_shortcuts);
                        list.retain(|item| item != key_str);
                        st.settings.core.page_prev_shortcuts =
                            normalize_paging_shortcut_list(&list.join(","));
                        sync_input_to_ui(&win, &st);
                        true
                    }
                    "page_next" => {
                        let mut list =
                            parse_paging_shortcut_list(&st.settings.core.page_next_shortcuts);
                        list.retain(|item| item != key_str);
                        st.settings.core.page_next_shortcuts =
                            normalize_paging_shortcut_list(&list.join(","));
                        sync_input_to_ui(&win, &st);
                        true
                    }
                    _ => false,
                }
            };
            if ok {
                persist_input_settings(&win, &st_rc, false, "已移除翻页快捷键");
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_shortcut_key_released(move |id, ev| {
            let Some(win) = weak.upgrade() else { return };
            let target = ShortcutCaptureTarget::from_id(id.as_str());
            if target != ShortcutCaptureTarget::AsciiMode {
                return;
            }
            let Some(released_solo) = solo_modifier_from_slint_text(ev.text.as_str()) else {
                return;
            };
            let committed = {
                let mut st = st_rc.borrow_mut();
                if st.shortcut_capture != ShortcutCaptureTarget::AsciiMode
                    || st.pending_solo_mod != Some(released_solo)
                {
                    false
                } else {
                    st.pending_solo_mod = None;
                    st.shortcut_capture = ShortcutCaptureTarget::None;
                    st.settings.core.ascii_mode_shortcut = released_solo.to_string();
                    sync_input_to_ui(&win, &st);
                    true
                }
            };
            if committed {
                persist_input_settings(&win, &st_rc, false, "已更新中英切换快捷键");
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_shortcut_defaults(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.shortcut_capture = ShortcutCaptureTarget::None;
                st.pending_solo_mod = None;
                st.settings.core.ascii_mode_shortcut = "Shift".to_string();
                st.settings.core.delete_candidate_shortcut = "Ctrl+Delete".to_string();
                st.settings.core.traditional_shortcut = "none".to_string();
                st.settings.core.full_shape_shortcut = "none".to_string();
                st.settings.core.chinese_punct_shortcut = "Ctrl+Period".to_string();
                st.settings.core.clipboard_shortcut = "Ctrl+Alt+V".to_string();
                st.settings.core.page_prev_shortcuts = "Minus".to_string();
                st.settings.core.page_next_shortcuts = "Equal".to_string();
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已恢复默认快捷键");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_add_blocked_word(move || {
            let Some(win) = weak.upgrade() else { return };
            let word = win.get_blocked_input_text().trim().to_string();
            if word.is_empty() {
                return;
            }
            win.set_blocked_input_text(SharedString::default());
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.blocked_words.push(word);
                st.settings.core.blocked_words =
                    normalize_blocked_words(&st.settings.core.blocked_words);
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已添加屏蔽词");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_remove_blocked_word(move |word| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.blocked_words.retain(|w| w != word.as_str());
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已移除屏蔽词");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_show_tray_icon(move || {
            let Some(win) = weak.upgrade() else { return };
            let next = {
                let mut st = st_rc.borrow_mut();
                st.settings.core.show_tray_icon = !st.settings.core.show_tray_icon;
                sync_input_to_ui(&win, &st);
                st.settings.core.show_tray_icon
            };
            persist_input_settings(
                &win,
                &st_rc,
                false,
                if next {
                    "已开启系统托盘图标"
                } else {
                    "已隐藏系统托盘图标"
                },
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_autostart(move || {
            let Some(win) = weak.upgrade() else { return };
            let next = !win.get_autostart_enabled();
            let mut st = st_rc.borrow_mut();
            if set_user_autostart_enabled(next) {
                refresh_desktop_status(&win);
                show_toast(
                    &win,
                    &mut st,
                    if next {
                        "已开启开机自启"
                    } else {
                        "已关闭用户级自启"
                    },
                );
            } else {
                show_toast(&win, &mut st, "找不到 ZheGuangServer.exe，无法设置自启");
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_restart_server(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if IS_WINDOWS {
                match restart_server_process() {
                    Ok(()) => {
                        append_output(&win, &mut st, "$ 已重启 ZheGuangServer.exe");
                        show_toast(&win, &mut st, "已拉起后台服务");
                    }
                    Err(msg) => show_toast(&win, &mut st, msg),
                }
            } else if IS_MACOS {
                match restart_macos_imk() {
                    Ok(()) => {
                        append_output(&win, &mut st, "$ killall ZheGuang");
                        show_toast(&win, &mut st, "已重启晢珖输入法进程");
                    }
                    Err(msg) => show_toast(&win, &mut st, msg),
                }
            } else {
                match restart_fcitx5() {
                    Ok(()) => {
                        append_output(&win, &mut st, "$ fcitx5 -r -d");
                        show_toast(&win, &mut st, "已重启 fcitx5");
                    }
                    Err(msg) => show_toast(&win, &mut st, msg),
                }
            }
            refresh_desktop_status(&win);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_deploy_rime(move || {
            let Some(win) = weak.upgrade() else { return };
            if is_server_process_running() && signal_running_server_deploy() {
                let mut st = st_rc.borrow_mut();
                append_output(&win, &mut st, "$ 已通知运行中的后台服务重新部署");
                show_toast(&win, &mut st, "已触发后台服务重新部署");
                return;
            }
            spawn_async_cli_or_sync(
                &win,
                &st_rc,
                CLI_EXE_NAME,
                vec!["deploy".into()],
                "部署 Rime",
                false,
                false,
                false,
                Vec::new(),
                "",
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_open_windows_lang(move || {
            if IS_WINDOWS {
                open_windows_language_settings();
            } else if IS_MACOS {
                open_macos_keyboard_settings();
            } else if let Err(msg) = open_fcitx5_configtool() {
                if let Some(win) = weak.upgrade() {
                    show_toast(&win, &mut st_rc.borrow_mut(), msg);
                }
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_reset_defaults(move || {
            let Some(win) = weak.upgrade() else { return };
            let guess_provider_changed = {
                let mut st = st_rc.borrow_mut();
                st.shortcut_capture = ShortcutCaptureTarget::None;
                st.pending_solo_mod = None;
                let extras = st.settings.extras.clone();
                let skin = st.settings.skin.clone();
                let device_name = st.settings.core.device_name.clone();
                let grammar_model = st.settings.core.grammar_model.clone();
                let grammar_rev = st.settings.core.grammar_model_revision;
                let guess_rev = st.settings.core.sentence_guess_model_revision;
                let prev_core = st.settings.core.clone();
                st.settings = AppSettingsState::default();
                st.settings.core.device_name = device_name;
                st.settings.core.grammar_model = grammar_model;
                st.settings.core.grammar_model_revision = grammar_rev;
                st.settings.core.sentence_guess_model_revision = guess_rev;
                st.settings.core.voice_enabled = prev_core.voice_enabled;
                st.settings.core.voice_engine_mode = prev_core.voice_engine_mode;
                st.settings.core.voice_offline_engine_mode = prev_core.voice_offline_engine_mode;
                st.settings.core.voice_provider = prev_core.voice_provider;
                st.settings.core.voice_hold_key = prev_core.voice_hold_key;
                st.settings.core.voice_hold_threshold_ms = prev_core.voice_hold_threshold_ms;
                st.settings.core.voice_mode_shortcut = prev_core.voice_mode_shortcut;
                st.settings.core.voice_show_statusbar_mic = prev_core.voice_show_statusbar_mic;
                st.settings.core.voice_mic_device = prev_core.voice_mic_device;
                st.settings.core.voice_denoise_enabled = prev_core.voice_denoise_enabled;
                st.settings.core.voice_hotwords_enabled = prev_core.voice_hotwords_enabled;
                st.settings.core.voice_keep_model_resident = prev_core.voice_keep_model_resident;
                st.settings.core.voice_punctuation_mode = prev_core.voice_punctuation_mode;
                st.settings.core.voice_model_revision = prev_core.voice_model_revision;
                st.settings.core.voice_online_provider = prev_core.voice_online_provider;
                st.settings.core.voice_online_api_key = prev_core.voice_online_api_key;
                st.settings.core.voice_online_url = prev_core.voice_online_url;
                st.settings.core.voice_online_model = prev_core.voice_online_model;
                st.settings.core.voice_online_format = prev_core.voice_online_format;
                st.settings.core.voice_online_json_body = prev_core.voice_online_json_body;
                st.settings.core.voice_online_response_path = prev_core.voice_online_response_path;
                st.settings.core.voice_online_prompt = prev_core.voice_online_prompt;
                st.settings.core.voice_online_verified_sig = prev_core.voice_online_verified_sig;
                st.settings.core.voice_polish_enabled = prev_core.voice_polish_enabled;
                st.settings.core.voice_polish_provider = prev_core.voice_polish_provider;
                st.settings.core.voice_polish_api_key = prev_core.voice_polish_api_key;
                st.settings.core.voice_polish_url = prev_core.voice_polish_url;
                st.settings.core.voice_polish_model = prev_core.voice_polish_model;
                st.settings.core.voice_polish_preset = prev_core.voice_polish_preset;
                st.settings.core.voice_polish_custom_prompt = prev_core.voice_polish_custom_prompt;
                st.settings.skin = skin;
                st.settings.extras = extras;
                let changed = normalize_accelerator_provider(&prev_core.guess_provider)
                    != normalize_accelerator_provider(&st.settings.core.guess_provider);
                sync_input_to_ui(&win, &st);
                sync_guess_to_ui(&win, &st);
                sync_voice_to_ui(&win, &st);
                sync_npu_to_ui(&win, &st);
                sync_stats_to_ui(&win, &st);
                changed
            };
            persist_input_settings(&win, &st_rc, true, "已恢复默认输入设置");
            if guess_provider_changed {
                refresh_npu_probe_async(&win, &st_rc, false);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_save_settings(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                collect_input_edits(&win, &mut st);
                sync_input_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, true, "已保存并应用设置");
        });
    }

    // ---- Dict callbacks ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_refresh_dict(move || {
            let Some(win) = weak.upgrade() else { return };
            refresh_dict_summary(&win, &mut st_rc.borrow_mut(), true);
            refresh_grammar_status(&win, &st_rc);
            refresh_guess_status(&win, &st_rc);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_grammar_model(move |id| {
            let Some(win) = weak.upgrade() else { return };
            let target = normalize_grammar_model_id(id.as_str());
            {
                let mut st = st_rc.borrow_mut();
                if st.grammar_busy {
                    return;
                }
                st.grammar_disk = inspect_wanxiang_status(&grammar_models_dir());
                if target == GRAMMAR_ID_WANXIANG
                    && !matches!(st.grammar_disk, WanxiangDiskStatus::Installed { .. })
                {
                    sync_grammar_to_ui(&win, &st);
                    show_toast(&win, &mut st, "请先下载万象 LTS 大模型");
                    return;
                }
                if st.settings.core.grammar_model == target {
                    sync_grammar_to_ui(&win, &st);
                    return;
                }
                st.grammar_ui = GrammarUiState::Idle;
            }
            let toast = if target == GRAMMAR_ID_WANXIANG {
                "已切换为万象 LTS 大模型"
            } else {
                "已切换为内置白霜墨奇模型"
            };
            apply_grammar_model_selection(&win, &st_rc, target, toast);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_download_grammar_model(move || {
            let Some(win) = weak.upgrade() else { return };
            start_grammar_download(&win, &st_rc);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_pause_grammar_download(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.grammar_cancel.store(true, Ordering::Relaxed);
            show_toast(&win, &mut st, "正在暂停下载…");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_delete_grammar_model(move || {
            let Some(win) = weak.upgrade() else { return };
            delete_wanxiang_model(&win, &st_rc);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_sentence_guess(move || {
            let Some(win) = weak.upgrade() else { return };
            let target = {
                let mut st = st_rc.borrow_mut();
                if st.guess_busy {
                    return;
                }
                st.guess_disk = inspect_guess_status(&guess_models_dir());
                let installed = matches!(st.guess_disk, GuessDiskStatus::Installed { .. });
                let next = !(st.settings.core.sentence_guess && installed);
                if next && !installed {
                    sync_guess_to_ui(&win, &st);
                    show_toast(&win, &mut st, "请先下载智能预测模型");
                    return;
                }
                st.guess_ui = GuessUiState::Idle;
                next
            };
            let toast = if target {
                "已开启智能预测"
            } else {
                "已关闭智能预测"
            };
            apply_sentence_guess_setting(&win, &st_rc, target, false, toast);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_download_guess_model(move || {
            let Some(win) = weak.upgrade() else { return };
            start_guess_download(&win, &st_rc);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_pause_guess_download(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.guess_cancel.store(true, Ordering::Relaxed);
            show_toast(&win, &mut st, "正在暂停下载…");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_delete_guess_model(move || {
            let Some(win) = weak.upgrade() else { return };
            delete_guess_model_files(&win, &st_rc);
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_import_dict(move || {
            let Some(win) = weak.upgrade() else { return };
            let dialog = rfd::FileDialog::new()
                .set_title("选择要导入的词库文件")
                .add_filter("词库文件", &["txt", "yaml", "csv"]);
            spawn_file_dialog(&win, dialog, false, |win, st_rc, path| {
                spawn_async_cli_or_sync(
                    win,
                    st_rc,
                    SYNC_EXE_NAME,
                    vec!["import".into(), path.to_string_lossy().into_owned()],
                    "导入词库",
                    false,
                    true,
                    false,
                    Vec::new(),
                    "",
                );
            });
        });
    }
    {
        let weak = ui.as_weak();
        ui.on_export_dict(move || {
            let Some(win) = weak.upgrade() else { return };
            let dialog = rfd::FileDialog::new()
                .set_title("导出用户词库")
                .set_file_name("zheguang-words.txt")
                .add_filter("文本文件", &["txt"]);
            spawn_file_dialog(&win, dialog, true, |win, st_rc, path| {
                spawn_async_cli_or_sync(
                    win,
                    st_rc,
                    SYNC_EXE_NAME,
                    vec!["export".into(), path.to_string_lossy().into_owned()],
                    "导出词库",
                    false,
                    false,
                    false,
                    Vec::new(),
                    "",
                );
            });
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_rime_import(move || {
            let Some(win) = weak.upgrade() else { return };
            spawn_async_cli_or_sync(
                &win,
                &st_rc,
                SYNC_EXE_NAME,
                vec!["rime-import".into()],
                "从 rime 收词",
                false,
                true,
                false,
                Vec::new(),
                "",
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_rime_export(move || {
            let Some(win) = weak.upgrade() else { return };
            spawn_async_cli_or_sync(
                &win,
                &st_rc,
                SYNC_EXE_NAME,
                vec!["rime-export".into()],
                "重建 rime 词表",
                true,
                true,
                false,
                Vec::new(),
                "",
            );
        });
    }

    // ---- Sync callbacks ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_sync_mode(move |mode| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if st.sync_busy {
                return;
            }
            collect_sync_edits(&win, &mut st);
            st.sync_conf.mode = mode.to_string();
            st.cloud_auth_error.clear();
            sync_sync_to_ui(&win, &st);
            save_sync_conf_to_file(&sync_config_file_path(), &st.sync_conf);
            show_toast(&win, &mut st, "已切换同步方式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_sync_clipboard(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            collect_sync_edits(&win, &mut st);
            st.sync_conf.clipboard = !st.sync_conf.clipboard;
            win.set_sync_clipboard(st.sync_conf.clipboard);
            save_sync_conf_to_file(&sync_config_file_path(), &st.sync_conf);
            show_toast(&win, &mut st, "已更新剪贴板同步开关");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_sync_auto(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            collect_sync_edits(&win, &mut st);
            st.sync_conf.auto_sync = !st.sync_conf.auto_sync;
            win.set_sync_auto(st.sync_conf.auto_sync);
            save_sync_conf_to_file(&sync_config_file_path(), &st.sync_conf);
            show_toast(&win, &mut st, "已更新自动同步开关");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_cloud_login(move || {
            let Some(win) = weak.upgrade() else { return };
            let url = win.get_cloud_url().trim().trim_end_matches('/').to_string();
            let user = win.get_cloud_user().trim().to_string();
            let pass = win.get_cloud_password().to_string();
            {
                let mut st = st_rc.borrow_mut();
                if st.sync_busy {
                    return;
                }
                if !has_fixed_cloud() && url.is_empty() {
                    show_toast(&win, &mut st, "请填写云端服务器地址");
                    return;
                }
                if user.is_empty() {
                    show_toast(&win, &mut st, "账号不能为空");
                    return;
                }
                if user.len() > 64 {
                    show_toast(&win, &mut st, "账号太长");
                    return;
                }
                if pass.len() < 8 {
                    show_toast(&win, &mut st, "密码至少 8 位");
                    return;
                }
                if has_fixed_cloud() {
                    if st.sync_conf.cloud_url.is_empty() {
                        st.sync_conf.cloud_url = DEFAULT_CLOUD_URL.to_string();
                    }
                } else {
                    st.sync_conf.cloud_url = url;
                }
                st.sync_conf.mode = "cloud".to_string();
                st.sync_conf.cloud_user = user.clone();
                st.sync_conf.cloud_password.clear();
                if let Some(cli) = resolve_sibling_executable(CLI_EXE_NAME) {
                    if is_default_cli_placeholder(&st.sync_conf.cli_path) {
                        st.sync_conf.cli_path = cli.to_string_lossy().into_owned();
                    }
                }
                save_sync_conf_to_file(&sync_config_file_path(), &st.sync_conf);
                st.sync_busy = true;
                st.sync_op_kind = "cloud_login".to_string();
                st.cloud_auth_error.clear();
                sync_sync_to_ui(&win, &st);
            }
            spawn_async_cli_or_sync(
                &win,
                &st_rc,
                SYNC_EXE_NAME,
                vec!["cloud-login".into(), "--user".into(), user],
                if has_fixed_cloud() {
                    "登录云端账号"
                } else {
                    "登录自建云同步"
                },
                false,
                false,
                true,
                vec![("ZHEGUANG_SYNC_PASSWORD".into(), pass)],
                "cloud_login",
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_cloud_register(move || {
            let Some(win) = weak.upgrade() else { return };
            let url = win.get_cloud_url().trim().trim_end_matches('/').to_string();
            let user = win.get_cloud_user().trim().to_string();
            let pass = win.get_cloud_password().to_string();
            {
                let mut st = st_rc.borrow_mut();
                if st.sync_busy {
                    return;
                }
                if !has_fixed_cloud() && url.is_empty() {
                    show_toast(&win, &mut st, "请填写云端服务器地址");
                    return;
                }
                if user.is_empty() {
                    show_toast(&win, &mut st, "账号不能为空");
                    return;
                }
                if user.len() > 64 {
                    show_toast(&win, &mut st, "账号太长");
                    return;
                }
                if pass.len() < 8 {
                    show_toast(&win, &mut st, "密码至少 8 位");
                    return;
                }
                if has_fixed_cloud() {
                    if st.sync_conf.cloud_url.is_empty() {
                        st.sync_conf.cloud_url = DEFAULT_CLOUD_URL.to_string();
                    }
                } else {
                    st.sync_conf.cloud_url = url;
                }
                st.sync_conf.mode = "cloud".to_string();
                st.sync_conf.cloud_user = user.clone();
                st.sync_conf.cloud_password.clear();
                if let Some(cli) = resolve_sibling_executable(CLI_EXE_NAME) {
                    if is_default_cli_placeholder(&st.sync_conf.cli_path) {
                        st.sync_conf.cli_path = cli.to_string_lossy().into_owned();
                    }
                }
                save_sync_conf_to_file(&sync_config_file_path(), &st.sync_conf);
                st.sync_busy = true;
                st.sync_op_kind = "cloud_register".to_string();
                st.cloud_auth_error.clear();
                sync_sync_to_ui(&win, &st);
            }
            spawn_async_cli_or_sync(
                &win,
                &st_rc,
                SYNC_EXE_NAME,
                vec!["cloud-register".into(), "--user".into(), user],
                if has_fixed_cloud() {
                    "注册云端账号"
                } else {
                    "注册自建云同步"
                },
                false,
                false,
                true,
                vec![("ZHEGUANG_SYNC_PASSWORD".into(), pass)],
                "cloud_register",
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_cloud_logout(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                if st.sync_busy {
                    return;
                }
                st.sync_busy = true;
                st.sync_op_kind = "cloud_logout".to_string();
                st.cloud_auth_error.clear();
                sync_sync_to_ui(&win, &st);
            }
            spawn_async_cli_or_sync(
                &win,
                &st_rc,
                SYNC_EXE_NAME,
                vec!["cloud-logout".into()],
                if has_fixed_cloud() {
                    "退出云端账号"
                } else {
                    "退出自建云同步"
                },
                false,
                false,
                true,
                Vec::new(),
                "cloud_logout",
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_webdav_save(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            collect_sync_edits(&win, &mut st);
            if let Some(cli) = resolve_sibling_executable(CLI_EXE_NAME) {
                if is_default_cli_placeholder(&st.sync_conf.cli_path) {
                    st.sync_conf.cli_path = cli.to_string_lossy().into_owned();
                }
            }
            save_sync_conf_to_file(&sync_config_file_path(), &st.sync_conf);
            let mode = st.sync_conf.mode.clone();
            append_output(&win, &mut st, &format!("$ 已写入 sync.conf (mode={mode})"));
            show_toast(
                &win,
                &mut st,
                if mode == "webdav" {
                    "WebDAV 配置已保存"
                } else {
                    "同步配置已保存"
                },
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_webdav_test(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                if st.sync_busy {
                    return;
                }
                collect_sync_edits(&win, &mut st);
                if let Some(cli) = resolve_sibling_executable(CLI_EXE_NAME) {
                    if is_default_cli_placeholder(&st.sync_conf.cli_path) {
                        st.sync_conf.cli_path = cli.to_string_lossy().into_owned();
                    }
                }
                save_sync_conf_to_file(&sync_config_file_path(), &st.sync_conf);
                st.sync_busy = true;
                st.sync_op_kind = "webdav_test".to_string();
                sync_sync_to_ui(&win, &st);
            }
            spawn_async_cli_or_sync(
                &win,
                &st_rc,
                SYNC_EXE_NAME,
                vec!["webdav-test".into()],
                "测试 WebDAV 连接",
                false,
                false,
                false,
                Vec::new(),
                "webdav_test",
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_sync_now(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                if st.sync_busy {
                    return;
                }
                collect_sync_edits(&win, &mut st);
                if st.sync_conf.mode == "cloud"
                    && (st.sync_conf.cloud_url.trim().is_empty()
                        || st.sync_conf.cloud_user.trim().is_empty()
                        || st.sync_conf.cloud_password.is_empty())
                {
                    show_toast(&win, &mut st, "请先填写服务器地址并登录云端账号");
                    return;
                }
                let cli_str = resolve_sibling_executable(CLI_EXE_NAME)
                    .map(|p| p.to_string_lossy().into_owned())
                    .unwrap_or_default();
                prepare_sync_conf_for_sync_now(&mut st.sync_conf, &cli_str);
                save_sync_conf_to_file(&sync_config_file_path(), &st.sync_conf);
                let msg = format!(
                    "$ 已写入 sync.conf (mode={}, cloud_user={})",
                    st.sync_conf.mode, st.sync_conf.cloud_user
                );
                append_output(&win, &mut st, &msg);
                st.sync_busy = true;
                st.sync_op_kind = "sync".to_string();
                sync_sync_to_ui(&win, &st);
            }
            spawn_async_cli_or_sync(
                &win,
                &st_rc,
                SYNC_EXE_NAME,
                vec!["sync".into()],
                "立即同步",
                true,
                true,
                true,
                Vec::new(),
                "sync",
            );
        });
    }

    // ---- Phrases callbacks ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_quick_phrase_typing(move || {
            let Some(win) = weak.upgrade() else { return };
            let enabled = {
                let mut st = st_rc.borrow_mut();
                st.settings.core.quick_phrase_typing = !st.settings.core.quick_phrase_typing;
                let enabled = st.settings.core.quick_phrase_typing;
                sync_phrases_to_ui(&win, &st);
                enabled
            };
            persist_input_settings(
                &win,
                &st_rc,
                false,
                if enabled {
                    "已开启输入名称出短语内容"
                } else {
                    "已关闭输入名称出短语内容"
                },
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_add_phrase(move || {
            let Some(win) = weak.upgrade() else { return };
            let label = clean_phrase_label(&win.get_draft_phrase_label());
            let content = clean_phrase_content(&win.get_draft_phrase_content());
            if content.is_empty() {
                let mut st = st_rc.borrow_mut();
                show_toast(&win, &mut st, "请先输入短语内容");
                return;
            }
            let was_edit = {
                let mut st = st_rc.borrow_mut();
                let editing = st.editing_phrase_index;
                if let Some(i) = editing.filter(|&idx| idx < st.phrases.len()) {
                    st.phrases[i] = QuickPhraseItem { label, content };
                    st.editing_phrase_index = None;
                } else {
                    st.phrases.push(QuickPhraseItem { label, content });
                    st.editing_phrase_index = None;
                }
                win.set_draft_phrase_label(SharedString::default());
                win.set_draft_phrase_content(SharedString::default());
                sync_phrases_to_ui(&win, &st);
                editing.is_some()
            };
            persist_phrases_now(
                &win,
                &st_rc,
                if was_edit {
                    "短语已更新，立即生效"
                } else {
                    "短语已添加，立即生效"
                },
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_edit_phrase(move |idx| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let i = idx as usize;
            if let Some(item) = st.phrases.get(i).cloned() {
                st.editing_phrase_index = Some(i);
                win.set_draft_phrase_label(SharedString::from(item.label));
                win.set_draft_phrase_content(SharedString::from(item.content));
                sync_phrases_to_ui(&win, &st);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_cancel_edit_phrase(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.editing_phrase_index = None;
            win.set_draft_phrase_label(SharedString::default());
            win.set_draft_phrase_content(SharedString::default());
            sync_phrases_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_move_phrase_up(move |idx| {
            let Some(win) = weak.upgrade() else { return };
            let moved = {
                let mut st = st_rc.borrow_mut();
                let i = idx as usize;
                if i > 0 && i < st.phrases.len() {
                    st.phrases.swap(i - 1, i);
                    if st.editing_phrase_index == Some(i) {
                        st.editing_phrase_index = Some(i - 1);
                    } else if st.editing_phrase_index == Some(i - 1) {
                        st.editing_phrase_index = Some(i);
                    }
                    sync_phrases_to_ui(&win, &st);
                    true
                } else {
                    false
                }
            };
            if moved {
                persist_phrases_now(&win, &st_rc, "短语顺序已保存");
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_move_phrase_down(move |idx| {
            let Some(win) = weak.upgrade() else { return };
            let moved = {
                let mut st = st_rc.borrow_mut();
                let i = idx as usize;
                if i + 1 < st.phrases.len() {
                    st.phrases.swap(i, i + 1);
                    if st.editing_phrase_index == Some(i) {
                        st.editing_phrase_index = Some(i + 1);
                    } else if st.editing_phrase_index == Some(i + 1) {
                        st.editing_phrase_index = Some(i);
                    }
                    sync_phrases_to_ui(&win, &st);
                    true
                } else {
                    false
                }
            };
            if moved {
                persist_phrases_now(&win, &st_rc, "短语顺序已保存");
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_remove_phrase(move |idx| {
            let Some(win) = weak.upgrade() else { return };
            let removed = {
                let mut st = st_rc.borrow_mut();
                let i = idx as usize;
                if i < st.phrases.len() {
                    st.phrases.remove(i);
                    if let Some(ed) = st.editing_phrase_index {
                        if ed == i {
                            st.editing_phrase_index = None;
                            win.set_draft_phrase_label(SharedString::default());
                            win.set_draft_phrase_content(SharedString::default());
                        } else if ed > i {
                            st.editing_phrase_index = Some(ed - 1);
                        }
                    }
                    sync_phrases_to_ui(&win, &st);
                    true
                } else {
                    false
                }
            };
            if removed {
                persist_phrases_now(&win, &st_rc, "短语已删除，立即生效");
            }
        });
    }

    // ---- Output callbacks ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clear_output(move || {
            let Some(win) = weak.upgrade() else { return };
            st_rc.borrow_mut().output_buffer.clear();
            win.set_log_text(SharedString::default());
        });
    }

    // ---- Clipboard callbacks ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_query_changed(move |q| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.clipboard_query = q.to_string();
            sync_clipboard_to_ui(&win, &mut st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_select_filter(move |filter_id| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.clipboard_filter = ClipboardSourceFilter::from_id(filter_id.as_str());
            sync_clipboard_to_ui(&win, &mut st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_copy_item(move |entry_idx| {
            let Some(win) = weak.upgrade() else { return };
            let text_opt = {
                let st = st_rc.borrow();
                if entry_idx >= 0 {
                    st.clipboard_entries
                        .get(entry_idx as usize)
                        .map(|e| e.text.clone())
                } else {
                    None
                }
            };
            let Some(text) = text_opt else { return };
            let mut st = st_rc.borrow_mut();
            match copy_text_to_system_clipboard(&text) {
                Ok(()) => show_toast(&win, &mut st, "已复制到系统剪贴板"),
                Err(err) => show_toast(&win, &mut st, &err),
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_copy_first(move || {
            let Some(win) = weak.upgrade() else { return };
            let text_opt = {
                let st = st_rc.borrow();
                st.clipboard_first
                    .and_then(|idx| st.clipboard_entries.get(idx))
                    .map(|e| e.text.clone())
            };
            let Some(text) = text_opt else {
                let mut st = st_rc.borrow_mut();
                show_toast(&win, &mut st, "没有可复制的匹配记录");
                return;
            };
            let mut st = st_rc.borrow_mut();
            match copy_text_to_system_clipboard(&text) {
                Ok(()) => show_toast(&win, &mut st, "已复制首条匹配记录"),
                Err(err) => show_toast(&win, &mut st, &err),
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_delete_item(move |entry_idx| {
            let Some(win) = weak.upgrade() else { return };
            let text_opt = {
                let st = st_rc.borrow();
                if entry_idx >= 0 {
                    st.clipboard_entries
                        .get(entry_idx as usize)
                        .map(|e| e.text.clone())
                } else {
                    None
                }
            };
            let Some(text) = text_opt else { return };
            let path = clipboard_history_file_path();
            let remaining = delete_clipboard_entry(&path, &text);
            let mtime = file_modified_time(&path);
            let mut st = st_rc.borrow_mut();
            st.clipboard_entries = Rc::new(remaining.into());
            st.clipboard_file_mtime = mtime;
            sync_clipboard_to_ui(&win, &mut st);
            show_toast(&win, &mut st, "已删除该条剪贴板记录");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_refresh(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            reload_clipboard_from_disk(&win, &mut st);
            show_toast(&win, &mut st, "已刷新剪贴板历史");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_clear_all(move || {
            let Some(win) = weak.upgrade() else { return };
            let path = clipboard_history_file_path();
            if clear_clipboard_history(&path) {
                let mut st = st_rc.borrow_mut();
                st.clipboard_entries = Rc::default();
                st.clipboard_file_mtime = file_modified_time(&path);
                sync_clipboard_to_ui(&win, &mut st);
                show_toast(&win, &mut st, "已清空剪贴板历史");
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_toggle_enabled(move || {
            let Some(win) = weak.upgrade() else { return };
            let enabled = {
                let mut st = st_rc.borrow_mut();
                st.settings.core.clipboard_history_enabled =
                    !st.settings.core.clipboard_history_enabled;
                let now_on = st.settings.core.clipboard_history_enabled;
                sync_input_to_ui(&win, &st);
                now_on
            };
            persist_input_settings(
                &win,
                &st_rc,
                false,
                if enabled {
                    "已开启本地剪贴板历史记录"
                } else {
                    "已关闭本地剪贴板历史记录"
                },
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clipboard_set_limit(move |limit| {
            let Some(win) = weak.upgrade() else { return };
            let clamped = clamp_clipboard_history_limit(limit);
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.clipboard_history_limit = clamped;
                let path = clipboard_history_file_path();
                st.clipboard_entries = Rc::new(trim_clipboard_history(&path, clamped as usize).into());
                st.clipboard_file_mtime = file_modified_time(&path);
                sync_input_to_ui(&win, &st);
                sync_clipboard_to_ui(&win, &mut st);
            }
            persist_input_settings(
                &win,
                &st_rc,
                false,
                &format!("剪贴板本地保留上限已设为 {clamped} 条"),
            );
        });
    }

    // ---- Version & Update callbacks (Beta channel) ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_update_primary_action(move || {
            let Some(win) = weak.upgrade() else { return };
            let state_snapshot = st_rc.borrow().update_state.clone();
            match state_snapshot {
                UpdateState::Available(_) | UpdateState::Downloading { .. } => {
                    let mut st = st_rc.borrow_mut();
                    st.update_dialog_visible = true;
                    sync_update_to_ui(&win, &st);
                }
                UpdateState::Ready { .. } => {
                    install_ready_update(&win, &st_rc);
                }
                UpdateState::Failed {
                    release: Some(rel), ..
                } => {
                    start_update_download(&win, &st_rc, rel);
                }
                UpdateState::Checking => {}
                UpdateState::Idle
                | UpdateState::UpToDate { .. }
                | UpdateState::Failed { release: None, .. } => {
                    trigger_update_check(&win, &st_rc, true);
                }
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_update_auto_check(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.update_auto_check = !st.settings.core.update_auto_check;
                sync_update_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新自动检查设置");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_dismiss_update_dialog(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.update_dialog_visible = false;
            sync_update_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_ignore_update(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if let Some(rel) = st.update_state.release().cloned() {
                let path = update_state_file_path();
                let mut persist = load_update_persist_state(&path);
                persist.ignored_version_code = release_notice_key(&rel);
                save_update_persist_state(&path, persist);
                show_toast(&win, &mut st, &format!("已忽略 {}", rel.version_name));
            }
            st.update_dialog_visible = false;
            sync_update_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_download_update(move || {
            let Some(win) = weak.upgrade() else { return };
            let rel = st_rc.borrow().update_state.release().cloned();
            if let Some(release) = rel {
                start_update_download(&win, &st_rc, release);
            } else {
                trigger_update_check(&win, &st_rc, true);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_cancel_update_download(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            st.update_cancel.store(true, Ordering::Relaxed);
            if let UpdateState::Downloading { release, .. } = st.update_state.clone() {
                st.update_state = UpdateState::Available(release);
            }
            sync_update_to_ui(&win, &st);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_install_update(move || {
            let Some(win) = weak.upgrade() else { return };
            install_ready_update(&win, &st_rc);
        });
    }

    // ---- Voice callbacks ----
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_voice_enabled(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_enabled = !st.settings.core.voice_enabled;
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新语音输入开关");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_engine_mode(move |mode| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_engine_mode =
                    normalize_voice_engine_mode(mode.as_str()).to_string();
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已切换语音识别模式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_offline_engine_mode(move |mode| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_offline_engine_mode =
                    normalize_voice_offline_engine_mode(mode.as_str()).to_string();
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新精校后端模型");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_guess_provider(move |provider| {
            let Some(win) = weak.upgrade() else { return };
            let norm = normalize_accelerator_provider(provider.as_str()).to_string();
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.guess_provider = norm.clone();
                sync_guess_to_ui(&win, &st);
                sync_npu_to_ui(&win, &st);
            }
            let toast = format!("已切换整句猜想推理加速：{}", provider_display_name(&norm));
            persist_input_settings(&win, &st_rc, false, &toast);
            refresh_npu_probe_async(&win, &st_rc, false);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_refresh_npu_probe(move || {
            let Some(win) = weak.upgrade() else { return };
            refresh_npu_probe_async(&win, &st_rc, true);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_clear_npu_cache(move || {
            let Some(win) = weak.upgrade() else { return };
            let report = {
                let mut st = st_rc.borrow_mut();
                if st.npu_clearing || st.npu_probing {
                    return;
                }
                st.npu_clearing = true;
                st.npu_probe_gen = st.npu_probe_gen.wrapping_add(1);
                sync_npu_to_ui(&win, &st);
                st.npu_probe.report.clone()
            };
            let weak_done = win.as_weak();
            std::thread::spawn(move || {
                let res = clear_npu_cache(&report);
                let _ = slint::invoke_from_event_loop(move || {
                    let Some(w) = weak_done.upgrade() else { return };
                    UI_STATE.with(|cell| {
                        let Some(rc) = cell.borrow().clone() else {
                            return;
                        };
                        let (should_probe, reprobe_toast) = {
                            let mut st = rc.borrow_mut();
                            st.npu_clearing = false;
                            match res {
                                Ok(msg) => {
                                    append_output(&w, &mut st, &format!("$ {msg}"));
                                    show_toast(&w, &mut st, &msg);
                                }
                                Err(err) => {
                                    append_output(&w, &mut st, &format!("$ 清理 NPU 缓存失败：{err}"));
                                    show_toast(&w, &mut st, &err);
                                }
                            }
                            let toast = st.npu_reprobe_toast;
                            if st.npu_probing {
                                st.npu_reprobe_pending = true;
                                sync_npu_to_ui(&w, &st);
                                (false, false)
                            } else {
                                st.npu_reprobe_pending = false;
                                st.npu_reprobe_toast = false;
                                sync_npu_to_ui(&w, &st);
                                (true, toast)
                            }
                        };
                        if should_probe {
                            refresh_npu_probe_async(&w, &rc, reprobe_toast);
                        }
                    });
                });
            });
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_open_npu_ep_dir(move || {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            let dir = open_ep_user_dir(&st.npu_probe.report);
            let msg = format!("已打开插件目录：{}", dir.display());
            append_output(&win, &mut st, &format!("$ {msg}"));
            show_toast(&win, &mut st, "已打开 NPU 插件目录");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_hold_key_preset(move |key| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.shortcut_capture = ShortcutCaptureTarget::None;
                st.pending_solo_mod = None;
                st.settings.core.voice_hold_key = normalize_voice_hold_key(key.as_str());
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新长按说话键");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_set_voice_hold_threshold_ms(move |ms| {
            let Some(win) = weak.upgrade() else { return };
            let clamped = clamp_voice_hold_threshold_ms(ms);
            {
                let mut st = st_rc.borrow_mut();
                if st.settings.core.voice_hold_threshold_ms == clamped {
                    return;
                }
                st.settings.core.voice_hold_threshold_ms = clamped;
                win.set_voice_hold_threshold_text(SharedString::from(format!("{clamped} ms")));
            }
            save_app_settings_to_file(&settings_file_path(), &st_rc.borrow().settings);
            if IS_MACOS {
                notify_macos_config_changed();
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_voice_show_statusbar_mic(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_show_statusbar_mic =
                    !st.settings.core.voice_show_statusbar_mic;
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新状态栏麦克风入口设置");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_mic_device(move |dev| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_mic_device = dev.as_str().trim().to_string();
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已切换麦克风设备");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_refresh_voice_mic_devices(move || {
            let Some(win) = weak.upgrade() else { return };
            refresh_voice_mic_devices_async(&win, &st_rc);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_voice_mic_test(move || {
            let Some(win) = weak.upgrade() else { return };
            toggle_voice_mic_test(&win, &st_rc);
        });
    }
    {
        ui.on_open_mic_privacy_settings(move || {
            open_windows_mic_privacy_settings();
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_voice_denoise(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_denoise_enabled = !st.settings.core.voice_denoise_enabled;
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新前端降噪设置");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_punctuation_mode(move |mode| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_punctuation_mode =
                    normalize_voice_punctuation_mode(mode.as_str()).to_string();
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新语音标点模式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_voice_hotwords(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_hotwords_enabled = !st.settings.core.voice_hotwords_enabled;
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新词库热词加权设置");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_voice_keep_model_resident(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_keep_model_resident =
                    !st.settings.core.voice_keep_model_resident;
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新模型常驻设置");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_download_voice_model(move |id| {
            let Some(win) = weak.upgrade() else { return };
            start_voice_model_download(&win, &st_rc, id.as_str());
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_pause_voice_model_download(move |_id| {
            let Some(win) = weak.upgrade() else { return };
            let st = st_rc.borrow();
            st.voice_cancel.store(true, Ordering::Relaxed);
            drop(st);
            let mut st_mut = st_rc.borrow_mut();
            show_toast(&win, &mut st_mut, "正在暂停下载…");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_delete_voice_model(move |id| {
            let Some(win) = weak.upgrade() else { return };
            start_voice_model_delete(&win, &st_rc, id.as_str());
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_online_preset(move |preset_id| {
            let Some(win) = weak.upgrade() else { return };
            let preset = find_online_preset(preset_id.as_str());
            {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_online_provider = preset.id.to_string();
                st.settings.core.voice_online_url = preset.default_url.to_string();
                st.settings.core.voice_online_model = preset.default_model.to_string();
                st.settings.core.voice_online_format = preset.default_format.to_string();
                st.settings.core.voice_online_json_body = preset.default_json_body.to_string();
                st.settings.core.voice_online_response_path =
                    preset.default_response_path.to_string();
                st.voice_online_test_status.clear();
                st.voice_online_test_error = false;
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, &format!("已切换预设：{}", preset.label));
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_online_format(move |fmt| {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                collect_voice_online_edits(&win, &mut st);
                st.settings.core.voice_online_format =
                    normalize_voice_online_format(fmt.as_str()).to_string();
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新请求格式");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_save_voice_online_config(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                collect_voice_online_edits(&win, &mut st);
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已保存在线 API 配置");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_test_voice_online_connection(move || {
            let Some(win) = weak.upgrade() else { return };
            start_voice_online_test(&win, &st_rc);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_toggle_voice_polish_enabled(move || {
            let Some(win) = weak.upgrade() else { return };
            let enabled = {
                let mut st = st_rc.borrow_mut();
                st.settings.core.voice_polish_enabled = !st.settings.core.voice_polish_enabled;
                if st.settings.core.voice_polish_provider.trim().is_empty() {
                    st.settings.core.voice_polish_provider =
                        default_voice_polish_provider_id().to_string();
                }
                sync_voice_to_ui(&win, &st);
                st.settings.core.voice_polish_enabled
            };
            persist_input_settings(
                &win,
                &st_rc,
                false,
                if enabled {
                    "已开启 AI 语音润色"
                } else {
                    "已关闭 AI 语音润色"
                },
            );
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_polish_provider(move |provider_id| {
            let Some(win) = weak.upgrade() else { return };
            let prov = find_voice_polish_provider(provider_id.as_str());
            {
                let mut st = st_rc.borrow_mut();
                collect_voice_polish_edits(&win, &mut st);
                st.settings.core.voice_polish_provider = prov.id.to_string();
                if prov.id != "custom" {
                    st.settings.core.voice_polish_url = prov.default_url.to_string();
                    st.settings.core.voice_polish_model = prov.default_model.to_string();
                }
                st.voice_polish_test_status.clear();
                st.voice_polish_test_error = false;
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, &format!("已切换润色服务商：{}", prov.label));
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_select_voice_polish_preset(move |preset_id| {
            let Some(win) = weak.upgrade() else { return };
            let norm = normalize_voice_polish_preset(preset_id.as_str());
            {
                let mut st = st_rc.borrow_mut();
                collect_voice_polish_edits(&win, &mut st);
                st.settings.core.voice_polish_preset = norm.to_string();
                st.voice_polish_test_status.clear();
                st.voice_polish_test_error = false;
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已更新润色风格");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_save_voice_polish_config(move || {
            let Some(win) = weak.upgrade() else { return };
            {
                let mut st = st_rc.borrow_mut();
                collect_voice_polish_edits(&win, &mut st);
                sync_voice_to_ui(&win, &st);
            }
            persist_input_settings(&win, &st_rc, false, "已保存 AI 语音润色配置");
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_test_voice_polish_connection(move || {
            let Some(win) = weak.upgrade() else { return };
            start_voice_polish_test(&win, &st_rc);
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_save_voice_correction_rules(move || {
            let Some(win) = weak.upgrade() else { return };
            let text = win.get_voice_correction_rules_text().to_string();
            let path = voice_correction_rules_path();
            let ok = save_voice_correction_rules(&path, &text);
            let mut st = st_rc.borrow_mut();
            if ok {
                st.voice_correction_rules = text;
                st.settings.core.voice_model_revision =
                    st.settings.core.voice_model_revision.wrapping_add(1);
                save_app_settings_to_file(&settings_file_path(), &st.settings);
                let _ = signal_running_server_deploy();
                append_output(
                    &win,
                    &mut st,
                    &format!("$ 已保存语音纠错规则：{}", path.to_string_lossy()),
                );
                show_toast(&win, &mut st, "已保存语音纠错规则");
            } else {
                show_toast(&win, &mut st, "保存语音纠错规则失败");
            }
        });
    }

    // Periodic status refresh on Input tab (3s) + live Linux desktop theme sync
    let status_timer = Timer::default();
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        status_timer.start(TimerMode::Repeated, Duration::from_secs(3), move || {
            if let Some(win) = weak.upgrade() {
                if win.get_active_tab() == 1 {
                    refresh_desktop_status(&win);
                }
                if !IS_WINDOWS {
                    let mut st = st_rc.borrow_mut();
                    let eff_skin = effective_ui_skin(&st);
                    let dark = resolve_is_dark(&eff_skin, st.last_sys_theme);
                    let sc = resolve_effective_scheme(&eff_skin, st.last_sys_theme);
                    let _ = apply_window_chrome(win.window(), dark, sc.outline_variant);
                    refresh_system_theme(&win, &mut st);
                }
            }
        });
    }

    // Fast polling timer (250ms) for single-instance `--tab` handoff and live clipboard history reload
    let clipboard_watch_timer = Timer::default();
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        let tick_count = Cell::new(0u32);
        clipboard_watch_timer.start(TimerMode::Repeated, Duration::from_millis(250), move || {
            let Some(win) = weak.upgrade() else { return };
            let req_path = pending_tab_request_file_path();
            if req_path.exists() {
                if let Ok(raw) = std::fs::read_to_string(&req_path) {
                    let _ = std::fs::remove_file(&req_path);
                    if let Ok(tab) = raw.trim().parse::<i32>() {
                        if (0..=9).contains(&tab) {
                            let effective_tab = if !HAS_NATIVE_POPUP_SKIN && tab == 2 {
                                1
                            } else {
                                tab
                            };
                            win.set_active_tab(effective_tab);
                            win.invoke_tab_selected(effective_tab);
                            if !IS_WINDOWS {
                                focus_window(win.window());
                            }
                        }
                    }
                }
            }

            let ticks = tick_count.get().wrapping_add(1);
            tick_count.set(ticks);
            if ticks % 6 == 0 && win.get_active_tab() == 8 {
                let path = clipboard_history_file_path();
                let cur_mtime = file_modified_time(&path);
                let mut st = st_rc.borrow_mut();
                if cur_mtime != st.clipboard_file_mtime {
                    reload_clipboard_from_disk(&win, &mut st);
                }
            }
        });
    }

    let res = ui.run();
    state_rc.borrow().voice_mic_handle.stop();
    // Release the native preview resources while the process is still healthy. They are
    // otherwise dropped by thread-local destructors inside ExitProcess, which makes
    // d2d1.dll raise 0x0000087A and the app crash in KERNELBASE.dll right after the
    // window is closed.
    #[cfg(windows)]
    shutdown_native_preview();
    cleanup_window_on_exit();
    res
}
