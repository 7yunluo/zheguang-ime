// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// DE + WM compatible floating clipboard spotlight popup for desktop (`--clipboard-popup`).
// - Uses a dedicated Wayland app_id (`dev.yunluo.zheguang.Clipboard`) and X11 WM_CLASS +
//   `_NET_WM_WINDOW_TYPE_DIALOG` with `min == max` fixed sizing so tiling WMs (Hyprland, Sway,
//   Niri, i3, bspwm, dwm, AwesomeWM) and DEs (GNOME, KDE, XFCE) all float it cleanly.
// - Separate Unix toggle socket from `zheguang-settings`, so invoking `--clipboard-popup` twice
//   toggles it closed and never conflicts with an open Settings window.

use crate::clipboard::{
    copy_text_to_system_clipboard, load_clipboard_history, preview_clipboard_text,
    search_clipboard_entries, write_clipboard_reapply_marker, ClipboardSourceFilter,
    DesktopClipboardEntry,
};
use crate::model::load_app_settings_from_file;
use crate::paths::{
    clipboard_history_file_path, settings_file_path, write_file_atomically,
};
#[cfg(unix)]
use crate::paths::home_dir;
use crate::platform::query_system_theme_state;
use crate::skin_settings::{resolve_effective_scheme, resolve_is_dark};
use crate::{ClipboardPopupRowItem, ClipboardPopupWindow, Theme};
use chrono::{Datelike, Local, TimeZone};
use slint::{Color, ComponentHandle, ModelRc, SharedString, VecModel};
use std::cell::RefCell;
use std::path::{Path, PathBuf};
use std::rc::Rc;
#[cfg(not(windows))]
use std::time::{Duration, Instant};

pub const POPUP_WIDTH_PX: i32 = 380;
pub const SEARCH_BAR_HEIGHT_PX: i32 = 44;
pub const DIVIDER_HEIGHT_PX: i32 = 1;
pub const ROW_HEIGHT_PX: i32 = 38;
pub const LIST_PAD_TOP_PX: i32 = 4;
pub const LIST_PAD_BOTTOM_PX: i32 = 6;
pub const EMPTY_ROW_HEIGHT_PX: i32 = 44;
pub const MAX_VISIBLE_ROWS: usize = 6;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PopupEnterAction {
    None,
    ExpandList,
    PasteSelected,
}

#[derive(Debug, Default)]
pub struct ClipboardPopupState {
    all_entries: crate::clipboard::ClipboardHistory,
    filtered_indices: Vec<usize>,
    query: String,
    expanded: bool,
    manual_expand: bool,
    selected_index: usize,
    scroll_offset: usize,
}

impl ClipboardPopupState {
    pub fn set_entries(&mut self, entries: Vec<DesktopClipboardEntry>) {
        self.all_entries = entries.into();
        self.recompute_filtered();
    }

    pub fn on_query_changed(&mut self, query: String) -> bool {
        if query == self.query {
            return false;
        }
        self.query = query;
        if !self.query.trim().is_empty() {
            self.expanded = true;
        } else if !self.manual_expand {
            self.expanded = false;
        }
        self.selected_index = 0;
        self.scroll_offset = 0;
        self.recompute_filtered();
        true
    }

    pub fn on_enter_key(&mut self) -> PopupEnterAction {
        if !self.expanded {
            self.manual_expand = true;
            self.expanded = true;
            self.selected_index = 0;
            self.scroll_offset = 0;
            self.recompute_filtered();
            return PopupEnterAction::ExpandList;
        }
        if self.selected_entry().is_some() {
            PopupEnterAction::PasteSelected
        } else {
            PopupEnterAction::None
        }
    }

    pub fn move_selection(&mut self, delta: i32) -> bool {
        if !self.expanded {
            if delta > 0 {
                self.manual_expand = true;
                self.expanded = true;
                self.selected_index = 0;
                self.scroll_offset = 0;
                self.recompute_filtered();
                return true;
            }
            return false;
        }
        if self.filtered_indices.is_empty() {
            return false;
        }
        let max_idx = (self.filtered_indices.len() - 1) as i32;
        let next = (self.selected_index as i32 + delta).clamp(0, max_idx) as usize;
        if next == self.selected_index {
            return false;
        }
        self.selected_index = next;
        self.ensure_selection_visible();
        true
    }

    pub fn set_selected_index(&mut self, idx: usize) -> bool {
        if !self.expanded || self.filtered_indices.is_empty() {
            return false;
        }
        let clamped = idx.min(self.filtered_indices.len() - 1);
        if clamped == self.selected_index {
            return false;
        }
        self.selected_index = clamped;
        true
    }

    pub fn scroll_by_rows(&mut self, delta_rows: i32) -> bool {
        if !self.expanded || self.filtered_indices.is_empty() {
            return false;
        }
        let max_scroll = self.max_scroll_offset() as i32;
        let next = (self.scroll_offset as i32 + delta_rows).clamp(0, max_scroll) as usize;
        if next == self.scroll_offset {
            return false;
        }
        self.scroll_offset = next;
        true
    }

    pub fn is_expanded(&self) -> bool {
        self.expanded
    }

    pub fn scroll_offset(&self) -> usize {
        self.scroll_offset
    }

    pub fn selected_index(&self) -> usize {
        self.selected_index
    }

    pub fn max_scroll_offset(&self) -> usize {
        self.filtered_indices.len().saturating_sub(MAX_VISIBLE_ROWS)
    }

    pub fn visible_row_count(&self) -> usize {
        if !self.expanded {
            0
        } else {
            self.filtered_indices.len().min(MAX_VISIBLE_ROWS)
        }
    }

    pub fn desired_height_px(&self) -> i32 {
        if !self.expanded {
            return SEARCH_BAR_HEIGHT_PX;
        }
        if self.filtered_indices.is_empty() {
            return SEARCH_BAR_HEIGHT_PX + DIVIDER_HEIGHT_PX + EMPTY_ROW_HEIGHT_PX;
        }
        SEARCH_BAR_HEIGHT_PX
            + DIVIDER_HEIGHT_PX
            + LIST_PAD_TOP_PX
            + (self.visible_row_count() as i32) * ROW_HEIGHT_PX
            + LIST_PAD_BOTTOM_PX
    }

    pub fn badge_text(&self) -> String {
        let total = self.all_entries.len();
        if !self.expanded {
            if total > 0 {
                format!("{total} 条")
            } else {
                "空".to_string()
            }
        } else if !self.query.trim().is_empty() {
            format!("{}/{}", self.filtered_indices.len(), total)
        } else {
            format!("{total} 条")
        }
    }

    pub fn selected_entry(&self) -> Option<&DesktopClipboardEntry> {
        if !self.expanded {
            return None;
        }
        let orig_idx = *self.filtered_indices.get(self.selected_index)?;
        self.all_entries.get(orig_idx)
    }

    pub fn entry_at_filtered(&self, filtered_pos: usize) -> Option<&DesktopClipboardEntry> {
        let orig_idx = *self.filtered_indices.get(filtered_pos)?;
        self.all_entries.get(orig_idx)
    }

    fn recompute_filtered(&mut self) {
        if !self.expanded {
            self.filtered_indices.clear();
            self.selected_index = 0;
            self.scroll_offset = 0;
            return;
        }
        self.filtered_indices = search_clipboard_entries(
            &self.all_entries,
            &self.query,
            ClipboardSourceFilter::All,
        );
        if self.filtered_indices.is_empty() {
            self.selected_index = 0;
            self.scroll_offset = 0;
            return;
        }
        self.selected_index = self.selected_index.min(self.filtered_indices.len() - 1);
        self.scroll_offset = self.scroll_offset.min(self.max_scroll_offset());
        self.ensure_selection_visible();
    }

    fn ensure_selection_visible(&mut self) {
        if self.selected_index < self.scroll_offset {
            self.scroll_offset = self.selected_index;
        } else if self.selected_index >= self.scroll_offset + MAX_VISIBLE_ROWS {
            self.scroll_offset = self.selected_index + 1 - MAX_VISIBLE_ROWS;
        }
        self.scroll_offset = self.scroll_offset.min(self.max_scroll_offset());
    }
}

fn format_compact_row_meta(entry: &DesktopClipboardEntry) -> String {
    let mut parts = String::new();
    if entry.from_cloud {
        parts.push('云');
    }
    if entry.time > 0 {
        if let Some(dt) = Local.timestamp_millis_opt(entry.time).single() {
            let now = Local::now();
            let t = if dt.year() == now.year() && dt.month() == now.month() && dt.day() == now.day()
            {
                dt.format("%H:%M").to_string()
            } else {
                dt.format("%m-%d").to_string()
            };
            if !parts.is_empty() {
                parts.push(' ');
            }
            parts.push_str(&t);
        }
    }
    parts
}

fn color_from_argb(argb: u32) -> Color {
    let a = ((argb >> 24) & 0xFF) as u8;
    let r = ((argb >> 16) & 0xFF) as u8;
    let g = ((argb >> 8) & 0xFF) as u8;
    let b = (argb & 0xFF) as u8;
    Color::from_argb_u8(a, r, g, b)
}

#[cfg(unix)]
struct PopupToggleGuard {
    socket_path: Option<PathBuf>,
}

#[cfg(unix)]
impl Drop for PopupToggleGuard {
    fn drop(&mut self) {
        if let Some(path) = self.socket_path.take() {
            let _ = std::fs::remove_file(path);
        }
    }
}

#[cfg(unix)]
fn popup_toggle_socket_path(home: &Path) -> PathBuf {
    use crate::model::build_settings_mutex_name;
    let base = std::env::var_os("XDG_RUNTIME_DIR")
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(std::env::temp_dir);
    let raw = build_settings_mutex_name(home);
    let safe: String = raw
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '_' || c == '-' {
                c
            } else {
                '_'
            }
        })
        .collect();
    base.join(format!("zheguang-clipboard-{safe}.sock"))
}

/// Acquires the dedicated clipboard-popup single-instance socket.
/// If another popup is already open, signals it to close (toggle behavior) and returns `None`.
#[cfg(unix)]
fn acquire_popup_toggle_guard(home: &Path) -> Option<PopupToggleGuard> {
    use std::io::{Read, Write};
    use std::os::unix::fs::PermissionsExt;
    use std::os::unix::net::{UnixListener, UnixStream};

    let sock_path = popup_toggle_socket_path(home);
    if let Ok(mut stream) = UnixStream::connect(&sock_path) {
        let _ = stream.set_write_timeout(Some(Duration::from_millis(250)));
        let _ = stream.write_all(b"close\n");
        return None;
    }
    let _ = std::fs::remove_file(&sock_path);
    match UnixListener::bind(&sock_path) {
        Ok(listener) => {
            let _ = std::fs::set_permissions(&sock_path, std::fs::Permissions::from_mode(0o600));
            std::thread::spawn(move || {
                for conn in listener.incoming().flatten() {
                    let mut s = conn;
                    let _ = s.set_read_timeout(Some(Duration::from_millis(150)));
                    let mut buf = [0u8; 32];
                    let _ = s.read(&mut buf);
                    let _ = slint::invoke_from_event_loop(|| {
                        let _ = slint::quit_event_loop();
                    });
                    break;
                }
            });
            Some(PopupToggleGuard {
                socket_path: Some(sock_path),
            })
        }
        Err(_) => Some(PopupToggleGuard { socket_path: None }),
    }
}

fn resize_popup_window(ui: &ClipboardPopupWindow, height_px: i32) {
    ui.set_popup_height_px(height_px);
    #[cfg(not(windows))]
    {
        use i_slint_backend_winit::winit::dpi::LogicalSize;
        use i_slint_backend_winit::WinitWindowAccessor;
        let size = LogicalSize::new(POPUP_WIDTH_PX as f64, height_px as f64);
        let _ = ui.window().with_winit_window(|winit_win| {
            winit_win.set_resizable(false);
            winit_win.set_min_inner_size(Some(size));
            winit_win.set_max_inner_size(Some(size));
            let _ = winit_win.request_inner_size(size);
        });
    }
    #[cfg(windows)]
    {
        ui.window().set_size(slint::LogicalSize::new(
            POPUP_WIDTH_PX as f32,
            height_px as f32,
        ));
    }
}

fn sync_popup_to_ui(ui: &ClipboardPopupWindow, state: &ClipboardPopupState) {
    let vis = state.visible_row_count();
    let mut rows = Vec::with_capacity(vis);
    for r in 0..vis {
        let filtered_idx = state.scroll_offset + r;
        if let Some(entry) = state.entry_at_filtered(filtered_idx) {
            rows.push(ClipboardPopupRowItem {
                index: filtered_idx as i32,
                preview: SharedString::from(preview_clipboard_text(&entry.text)),
                meta: SharedString::from(format_compact_row_meta(entry)),
                from_cloud: entry.from_cloud,
            });
        }
    }
    let desired_h = state.desired_height_px();
    let height_changed = ui.get_popup_height_px() != desired_h;
    ui.set_expanded(state.is_expanded());
    ui.set_has_entries(!state.all_entries.is_empty());
    ui.set_badge_text(SharedString::from(state.badge_text()));
    ui.set_selected_index(state.selected_index() as i32);
    ui.set_scroll_offset(state.scroll_offset() as i32);
    ui.set_total_filtered(state.filtered_indices.len() as i32);
    ui.set_visible_rows(ModelRc::new(VecModel::from(rows)));
    if height_changed {
        resize_popup_window(ui, desired_h);
    }
}

fn commit_and_exit(entry: &DesktopClipboardEntry, commit_file: Option<&Path>) {
    if let Some(path) = commit_file {
        #[cfg_attr(windows, allow(unused_variables))]
        let ok = write_file_atomically(path, &entry.text);
        #[cfg(unix)]
        if ok {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600));
        }
    }
    // Always record internal reapply marker + copy to system clipboard as fallback.
    write_clipboard_reapply_marker(&entry.text);
    let _ = copy_text_to_system_clipboard(&entry.text);
    let _ = slint::quit_event_loop();
}

pub fn run_clipboard_popup(commit_file: Option<PathBuf>) -> Result<(), slint::PlatformError> {
    #[cfg(unix)]
    let _toggle_guard = match acquire_popup_toggle_guard(&home_dir()) {
        Some(g) => g,
        None => return Ok(()),
    };

    let use_transparent = cfg!(target_os = "linux")
        && std::env::var_os("WAYLAND_DISPLAY")
            .map(|v| !v.is_empty())
            .unwrap_or(false);

    #[cfg(all(unix, not(target_os = "macos")))]
    {
        use i_slint_backend_winit::winit::dpi::LogicalSize;
        use i_slint_backend_winit::winit::platform::wayland::WindowAttributesExtWayland;
        use i_slint_backend_winit::winit::platform::x11::{
            WindowAttributesExtX11, WindowType as XWindowType,
        };
        use i_slint_backend_winit::winit::window::WindowLevel;

        let _ = slint::set_xdg_app_id("dev.yunluo.zheguang.Clipboard");
        let initial = LogicalSize::new(POPUP_WIDTH_PX as f64, SEARCH_BAR_HEIGHT_PX as f64);
        let mut selector = slint::BackendSelector::new().with_winit_window_attributes_hook(
            move |attrs| {
                let attrs = attrs
                    .with_title("晢珖剪贴板")
                    .with_decorations(false)
                    .with_resizable(false)
                    .with_inner_size(initial)
                    .with_min_inner_size(initial)
                    .with_max_inner_size(initial)
                    .with_window_level(WindowLevel::AlwaysOnTop)
                    .with_transparent(use_transparent);
                let attrs = WindowAttributesExtWayland::with_name(
                    attrs,
                    "dev.yunluo.zheguang.Clipboard",
                    "zheguang-clipboard",
                );
                WindowAttributesExtX11::with_name(
                    attrs,
                    "zheguang-clipboard",
                    "ZheGuangClipboard",
                )
                .with_x11_window_type(vec![XWindowType::Dialog])
            },
        );
        if std::env::var_os("SLINT_BACKEND").is_none() {
            selector = selector.backend_name("winit".to_string());
        }
        let _ = selector.select();
    }

    #[cfg(windows)]
    {
        let mut selector = slint::BackendSelector::new()
            .with_winit_window_attributes_hook(|attrs| attrs.with_transparent(false));
        if std::env::var_os("SLINT_BACKEND").is_none() {
            selector = selector
                .backend_name("winit".to_string())
                .renderer_name("software".to_string());
        }
        let _ = selector.select();
    }

    let ui = ClipboardPopupWindow::new()?;
    ui.set_transparent_surface(use_transparent);

    // Apply ZheGuang Material 3 theme (follows skin_mode & skin_preset + OS dark mode).
    let settings = load_app_settings_from_file(&settings_file_path());
    let sys_theme = query_system_theme_state();
    let dark = resolve_is_dark(&settings.skin, sys_theme);
    let sc = resolve_effective_scheme(&settings.skin, sys_theme);
    {
        let theme = ui.global::<Theme>();
        theme.set_dark(dark);
        theme.set_surface(color_from_argb(sc.surface));
        theme.set_surface_container(color_from_argb(sc.surface_container));
        theme.set_surface_container_high(color_from_argb(sc.surface_container_high));
        theme.set_surface_container_highest(color_from_argb(sc.surface_container_highest));
        theme.set_on_surface(color_from_argb(sc.on_surface));
        theme.set_on_surface_variant(color_from_argb(sc.on_surface_variant));
        theme.set_outline(color_from_argb(sc.outline));
        theme.set_outline_variant(color_from_argb(sc.outline_variant));
        theme.set_primary(color_from_argb(sc.primary));
        theme.set_on_primary(color_from_argb(sc.on_primary));
        theme.set_primary_container(color_from_argb(sc.primary_container));
        theme.set_on_primary_container(color_from_argb(sc.on_primary_container));
    }

    let entries = load_clipboard_history(&clipboard_history_file_path());
    let state_rc = Rc::new(RefCell::new(ClipboardPopupState::default()));
    {
        let mut st = state_rc.borrow_mut();
        st.set_entries(entries);
        sync_popup_to_ui(&ui, &st);
    }

    let commit_file_rc = Rc::new(commit_file);

    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_query_changed(move |q| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if st.on_query_changed(q.to_string()) {
                sync_popup_to_ui(&win, &st);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        let cf_rc = Rc::clone(&commit_file_rc);
        ui.on_enter_pressed(move || {
            let Some(win) = weak.upgrade() else { return };
            let chosen = {
                let mut st = st_rc.borrow_mut();
                match st.on_enter_key() {
                    PopupEnterAction::ExpandList => {
                        sync_popup_to_ui(&win, &st);
                        None
                    }
                    PopupEnterAction::PasteSelected => st.selected_entry().cloned(),
                    PopupEnterAction::None => None,
                }
            };
            if let Some(entry) = chosen {
                commit_and_exit(&entry, cf_rc.as_deref());
            }
        });
    }
    {
        ui.on_escape_pressed(|| {
            let _ = slint::quit_event_loop();
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_move_selection(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if st.move_selection(delta) {
                sync_popup_to_ui(&win, &st);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_wheel_scroll(move |delta| {
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if st.scroll_by_rows(delta) {
                sync_popup_to_ui(&win, &st);
            }
        });
    }
    {
        let weak = ui.as_weak();
        let st_rc = Rc::clone(&state_rc);
        ui.on_hover_row(move |idx| {
            if idx < 0 {
                return;
            }
            let Some(win) = weak.upgrade() else { return };
            let mut st = st_rc.borrow_mut();
            if st.set_selected_index(idx as usize) {
                sync_popup_to_ui(&win, &st);
            }
        });
    }
    {
        let st_rc = Rc::clone(&state_rc);
        let cf_rc = Rc::clone(&commit_file_rc);
        ui.on_click_row(move |idx| {
            if idx < 0 {
                return;
            }
            let chosen = {
                let st = st_rc.borrow();
                st.entry_at_filtered(idx as usize).cloned()
            };
            if let Some(entry) = chosen {
                commit_and_exit(&entry, cf_rc.as_deref());
            }
        });
    }

    // Auto-dismiss when clicking outside / losing window focus (after a brief grace window
    // so Wayland/X11 WMs settling initial focus never close the popup prematurely).
    #[cfg(not(windows))]
    {
        use i_slint_backend_winit::winit::event::WindowEvent as WinitWindowEvent;
        use i_slint_backend_winit::{EventResult, WinitWindowAccessor};
        let started_at = Instant::now();
        let ever_focused = Rc::new(std::cell::Cell::new(false));
        let ever_focused_cb = Rc::clone(&ever_focused);
        ui.window().on_winit_window_event(move |_win, event| {
            if let WinitWindowEvent::Focused(focused) = event {
                if *focused {
                    ever_focused_cb.set(true);
                } else if ever_focused_cb.get()
                    && started_at.elapsed() >= Duration::from_millis(220)
                {
                    let _ = slint::quit_event_loop();
                }
            }
            EventResult::Propagate
        });
    }

    ui.set_focus_seq(1);
    ui.run()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_entry(text: &str, from_cloud: bool, device: &str) -> DesktopClipboardEntry {
        DesktopClipboardEntry {
            text: text.to_string(),
            mime: "text/plain".to_string(),
            time: 1_700_000_000_000,
            from_cloud,
            device: device.to_string(),
            device_id: String::new(),
        }
    }

    #[test]
    fn collapsed_enter_expands_then_pastes_and_scrolls() {
        let mut st = ClipboardPopupState::default();
        let entries: Vec<_> = (0..8)
            .map(|i| make_entry(&format!("clip-item-{i}"), false, ""))
            .collect();
        st.set_entries(entries);

        assert!(!st.is_expanded());
        assert_eq!(st.desired_height_px(), SEARCH_BAR_HEIGHT_PX);
        assert!(st.selected_entry().is_none());

        assert_eq!(st.on_enter_key(), PopupEnterAction::ExpandList);
        assert!(st.is_expanded());
        assert_eq!(st.visible_row_count(), MAX_VISIBLE_ROWS);
        assert_eq!(st.selected_index(), 0);
        assert_eq!(st.selected_entry().unwrap().text, "clip-item-0");

        for _ in 0..7 {
            assert!(st.move_selection(1));
        }
        assert_eq!(st.selected_index(), 7);
        assert_eq!(st.scroll_offset(), 2);
        assert_eq!(st.selected_entry().unwrap().text, "clip-item-7");
        assert_eq!(st.on_enter_key(), PopupEnterAction::PasteSelected);
    }

    #[test]
    fn typing_auto_expands_filters_and_collapses_when_cleared() {
        let mut st = ClipboardPopupState::default();
        st.set_entries(vec![
            make_entry("GitHub token for CI", false, ""),
            make_entry("会议纪要 明天三点", true, "Pixel 9"),
            make_entry("Linux Wayland popup", false, ""),
        ]);

        assert!(st.on_query_changed("pixel 会议".to_string()));
        assert!(st.is_expanded());
        assert_eq!(st.visible_row_count(), 1);
        assert_eq!(st.selected_entry().unwrap().text, "会议纪要 明天三点");
        assert_eq!(st.on_enter_key(), PopupEnterAction::PasteSelected);

        assert!(st.on_query_changed("no-such-match".to_string()));
        assert_eq!(st.visible_row_count(), 0);
        assert_eq!(
            st.desired_height_px(),
            SEARCH_BAR_HEIGHT_PX + DIVIDER_HEIGHT_PX + EMPTY_ROW_HEIGHT_PX
        );
        assert_eq!(st.on_enter_key(), PopupEnterAction::None);

        assert!(st.on_query_changed(String::new()));
        assert!(!st.is_expanded());
        assert_eq!(st.desired_height_px(), SEARCH_BAR_HEIGHT_PX);
    }
}
