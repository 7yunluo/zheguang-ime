// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Desktop clipboard history persistence, search, and OS clipboard copy helpers.
// Shares the Android-compatible JSON array schema at `<home>/data/clipboard/history.json`.

use crate::paths::{clipboard_reapply_marker_file_path, write_file_atomically};
use chrono::{Datelike, Local, TimeZone};
use serde::{Deserialize, Serialize};
use std::cell::OnceCell;
use std::fs;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

fn default_mime() -> String {
    "text/plain".to_string()
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopClipboardEntry {
    pub text: String,
    #[serde(default = "default_mime")]
    pub mime: String,
    #[serde(default)]
    pub time: i64,
    #[serde(default)]
    pub from_cloud: bool,
    #[serde(default)]
    pub device: String,
    #[serde(default)]
    pub device_id: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ClipboardSourceFilter {
    All,
    Local,
    Cloud,
}

impl ClipboardSourceFilter {
    pub fn from_id(id: &str) -> Self {
        match id.trim().to_ascii_lowercase().as_str() {
            "local" => Self::Local,
            "cloud" => Self::Cloud,
            _ => Self::All,
        }
    }

    pub fn as_id(self) -> &'static str {
        match self {
            Self::All => "all",
            Self::Local => "local",
            Self::Cloud => "cloud",
        }
    }
}

pub fn file_modified_time(path: &Path) -> Option<SystemTime> {
    fs::metadata(path).ok()?.modified().ok()
}

pub fn load_clipboard_history(path: &Path) -> Vec<DesktopClipboardEntry> {
    let Ok(raw) = fs::read_to_string(path) else {
        return Vec::new();
    };
    if raw.trim().is_empty() {
        return Vec::new();
    }
    let Ok(items) = serde_json::from_str::<Vec<DesktopClipboardEntry>>(&raw) else {
        return Vec::new();
    };
    items
        .into_iter()
        .filter(|e| !e.text.is_empty())
        .collect()
}

pub fn save_clipboard_history(path: &Path, entries: &[DesktopClipboardEntry]) -> bool {
    let Ok(json) = serde_json::to_string_pretty(entries) else {
        return false;
    };
    let ok = write_file_atomically(path, &format!("{json}\n"));
    #[cfg(unix)]
    if ok {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(path, fs::Permissions::from_mode(0o600));
    }
    ok
}

pub fn trim_clipboard_history(path: &Path, max_entries: usize) -> Vec<DesktopClipboardEntry> {
    let mut entries = load_clipboard_history(path);
    let limit = max_entries.clamp(20, 1000);
    if entries.len() > limit {
        entries.truncate(limit);
        let _ = save_clipboard_history(path, &entries);
    }
    entries
}

pub fn delete_clipboard_entry(path: &Path, text: &str) -> Vec<DesktopClipboardEntry> {
    let mut entries = load_clipboard_history(path);
    let before = entries.len();
    entries.retain(|e| e.text != text);
    if entries.len() != before {
        let _ = save_clipboard_history(path, &entries);
    }
    entries
}

pub fn clear_clipboard_history(path: &Path) -> bool {
    write_file_atomically(path, "[]\n")
}

pub fn tokenize_query(query: &str) -> Vec<String> {
    query
        .split_whitespace()
        .filter(|s| !s.is_empty())
        .map(|s| s.to_lowercase())
        .collect()
}

/// The normalized text belongs to a single immutable history snapshot.
#[derive(Debug, Default)]
pub struct ClipboardHistory {
    entries: Vec<DesktopClipboardEntry>,
    normalized: OnceCell<Vec<(String, String)>>,
}

impl From<Vec<DesktopClipboardEntry>> for ClipboardHistory {
    fn from(entries: Vec<DesktopClipboardEntry>) -> Self {
        Self { entries, normalized: OnceCell::new() }
    }
}

impl std::ops::Deref for ClipboardHistory {
    type Target = [DesktopClipboardEntry];

    fn deref(&self) -> &Self::Target {
        &self.entries
    }
}

/// Multi-token case-insensitive AND search over clipboard entries with 3-tier stable ranking:
///   0: exact trimmed phrase appears in entry text
///   1: all tokens appear in entry text
///   2: all tokens appear across entry text + device label
/// Returns indices into `entries`.
pub fn search_clipboard_entries(
    entries: &ClipboardHistory,
    query: &str,
    filter: ClipboardSourceFilter,
) -> Vec<usize> {
    let tokens = tokenize_query(query);
    let phrase = query.trim().to_lowercase();

    if tokens.is_empty() && filter == ClipboardSourceFilter::All {
        return (0..entries.len()).collect();
    }
    let mut exact = Vec::with_capacity(entries.len());
    let mut words = Vec::new();
    let mut devices = Vec::new();
    'entry: for (idx, entry) in entries.iter().enumerate() {
        match filter {
            ClipboardSourceFilter::Local if entry.from_cloud => continue,
            ClipboardSourceFilter::Cloud if !entry.from_cloud => continue,
            _ => {}
        }
        if tokens.is_empty() {
            exact.push(idx);
            continue;
        }

        let normalized = entries.normalized.get_or_init(|| {
            entries.iter().map(|e| (e.text.to_lowercase(), e.device.to_lowercase())).collect()
        });
        let (text, device) = &normalized[idx];
        if text.contains(&phrase) {
            exact.push(idx);
            continue;
        }
        let mut uses_device = false;
        for token in &tokens {
            if token != &phrase && text.contains(token) {
                continue;
            }
            if !device.contains(token) {
                continue 'entry;
            }
            uses_device = true;
        }
        if uses_device {
            devices.push(idx);
        } else {
            words.push(idx);
        }
    }
    exact.extend(words);
    exact.extend(devices);
    exact
}

pub fn preview_clipboard_text(text: &str) -> String {
    let mut collapsed = String::new();
    let mut prev_ws = false;
    let mut char_count = 0usize;
    const MAX_PREVIEW_CHARS: usize = 180;

    for ch in text.trim().chars() {
        let is_ws = ch == '\n' || ch == '\r' || ch == '\t' || ch.is_whitespace();
        if is_ws {
            if !prev_ws && !collapsed.is_empty() {
                collapsed.push(' ');
                char_count += 1;
            }
            prev_ws = true;
        } else {
            collapsed.push(ch);
            char_count += 1;
            prev_ws = false;
        }
        if char_count >= MAX_PREVIEW_CHARS {
            collapsed.push('…');
            break;
        }
    }
    collapsed
}

pub fn format_clipboard_char_count(text: &str) -> String {
    let chars = text.chars().count();
    let lines = text.lines().count().max(1);
    if lines > 1 {
        format!("{chars} 字 · {lines} 行")
    } else {
        format!("{chars} 字")
    }
}

pub fn format_clipboard_source(entry: &DesktopClipboardEntry) -> String {
    if entry.from_cloud {
        let dev = entry.device.trim();
        if dev.is_empty() {
            "云端".to_string()
        } else {
            format!("云端 · {dev}")
        }
    } else {
        "本机".to_string()
    }
}

pub fn format_clipboard_time(time_ms: i64) -> String {
    if time_ms <= 0 {
        return String::new();
    }
    let Some(dt) = Local.timestamp_millis_opt(time_ms).single() else {
        return String::new();
    };
    let now = Local::now();
    if dt.year() == now.year() && dt.month() == now.month() && dt.day() == now.day() {
        dt.format("%H:%M").to_string()
    } else if dt.year() == now.year() {
        dt.format("%m-%d %H:%M").to_string()
    } else {
        dt.format("%Y-%m-%d %H:%M").to_string()
    }
}

#[cfg(windows)]
pub fn copy_text_to_system_clipboard(text: &str) -> Result<(), String> {
    use std::ptr::{copy_nonoverlapping, null_mut};
    use std::thread;
    use std::time::Duration;
    use windows_sys::Win32::Foundation::{GlobalFree, HANDLE};
    use windows_sys::Win32::System::DataExchange::{
        CloseClipboard, EmptyClipboard, OpenClipboard, RegisterClipboardFormatW, SetClipboardData,
    };
    use windows_sys::Win32::System::Memory::{
        GlobalAlloc, GlobalLock, GlobalUnlock, GMEM_MOVEABLE,
    };

    const CF_UNICODETEXT: u32 = 13;

    let mut utf16: Vec<u16> = text.encode_utf16().collect();
    utf16.push(0);
    let byte_len = utf16.len() * std::mem::size_of::<u16>();

    unsafe {
        let mut opened = false;
        for _ in 0..5 {
            if OpenClipboard(null_mut()) != 0 {
                opened = true;
                break;
            }
            thread::sleep(Duration::from_millis(15));
        }
        if !opened {
            return Err("无法打开系统剪贴板（可能正被其他程序占用）".to_string());
        }

        if EmptyClipboard() == 0 {
            CloseClipboard();
            return Err("清空系统剪贴板失败".to_string());
        }

        let hmem = GlobalAlloc(GMEM_MOVEABLE, byte_len);
        if hmem.is_null() {
            CloseClipboard();
            return Err("分配剪贴板内存失败".to_string());
        }

        let dst = GlobalLock(hmem) as *mut u16;
        if dst.is_null() {
            GlobalFree(hmem);
            CloseClipboard();
            return Err("锁定剪贴板内存失败".to_string());
        }
        copy_nonoverlapping(utf16.as_ptr(), dst, utf16.len());
        GlobalUnlock(hmem);

        let res = SetClipboardData(CF_UNICODETEXT, hmem as HANDLE);
        if res.is_null() {
            GlobalFree(hmem);
            CloseClipboard();
            return Err("写入系统剪贴板失败".to_string());
        }
        // Mark internal history re-copy so ZheGuangServer does not overwrite cloud metadata or re-push.
        let marker_name: Vec<u16> = "ZheGuangHistoryReapply\0".encode_utf16().collect();
        let fmt_marker = RegisterClipboardFormatW(marker_name.as_ptr());
        if fmt_marker != 0 {
            let hmark = GlobalAlloc(GMEM_MOVEABLE, std::mem::size_of::<u32>());
            if !hmark.is_null() {
                let mark_ptr = GlobalLock(hmark) as *mut u32;
                if !mark_ptr.is_null() {
                    *mark_ptr = 1;
                    GlobalUnlock(hmark);
                    if SetClipboardData(fmt_marker, hmark as HANDLE).is_null() {
                        GlobalFree(hmark);
                    }
                } else {
                    GlobalFree(hmark);
                }
            }
        }
        CloseClipboard();
    }
    Ok(())
}

pub fn write_clipboard_reapply_marker(text: &str) {
    if text.is_empty() || text.len() > 80_000 {
        return;
    }
    let now_ms = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0);
    let path = clipboard_reapply_marker_file_path();
    #[cfg_attr(windows, allow(unused_variables))]
    let ok = write_file_atomically(&path, &format!("{now_ms}\n{text}"));
    #[cfg(unix)]
    if ok {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(&path, fs::Permissions::from_mode(0o600));
    }
}

#[cfg(target_os = "macos")]
pub fn copy_text_to_system_clipboard(text: &str) -> Result<(), String> {
    use std::io::Write;
    use std::process::{Command, Stdio};

    write_clipboard_reapply_marker(text);
    let mut child = Command::new("pbcopy")
        .stdin(Stdio::piped())
        .spawn()
        .map_err(|e| format!("启动 pbcopy 失败：{e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        stdin
            .write_all(text.as_bytes())
            .map_err(|e| format!("写入 pbcopy 失败：{e}"))?;
    }
    let status = child.wait().map_err(|e| format!("等待 pbcopy 失败：{e}"))?;
    if status.success() {
        Ok(())
    } else {
        Err("pbcopy 返回错误".to_string())
    }
}

#[cfg(all(unix, not(target_os = "macos")))]
pub fn copy_text_to_system_clipboard(text: &str) -> Result<(), String> {
    use std::io::Write;
    use std::process::{Command, Stdio};

    write_clipboard_reapply_marker(text);
    let candidates: &[(&str, &[&str])] = if std::env::var_os("WAYLAND_DISPLAY").is_some() {
        &[
            ("wl-copy", &[]),
            ("xclip", &["-selection", "clipboard"]),
            ("xsel", &["--clipboard", "--input"]),
        ]
    } else {
        &[
            ("xclip", &["-selection", "clipboard"]),
            ("xsel", &["--clipboard", "--input"]),
            ("wl-copy", &[]),
        ]
    };

    for (cmd, args) in candidates {
        if let Ok(mut child) = Command::new(cmd)
            .args(*args)
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
        {
            if let Some(mut stdin) = child.stdin.take() {
                if stdin.write_all(text.as_bytes()).is_ok() {
                    drop(stdin);
                    if child.wait().map(|s| s.success()).unwrap_or(false) {
                        return Ok(());
                    }
                }
            }
        }
    }
    Err("未找到可用的剪贴板工具（wl-copy / xclip / xsel）".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_entries() -> Vec<DesktopClipboardEntry> {
        vec![
            DesktopClipboardEntry {
                text: "Hello Rust World".into(),
                mime: "text/plain".into(),
                time: 1_700_000_003_000,
                from_cloud: false,
                device: "Work-PC".into(),
                device_id: "win-1".into(),
            },
            DesktopClipboardEntry {
                text: "Rust World guide".into(),
                mime: "text/plain".into(),
                time: 1_700_000_002_000,
                from_cloud: true,
                device: "Pixel 9".into(),
                device_id: "android-1".into(),
            },
            DesktopClipboardEntry {
                text: "晢珖输入法剪贴板搜索".into(),
                mime: "text/plain".into(),
                time: 1_700_000_001_000,
                from_cloud: true,
                device: "MacBook Pro".into(),
                device_id: "mac-1".into(),
            },
        ]
    }

    #[test]
    fn search_ranks_exact_phrase_then_tokens_then_device() {
        let entries = ClipboardHistory::from(sample_entries());

        // Blank query returns all in original recency order
        assert_eq!(
            search_clipboard_entries(&entries, "   ", ClipboardSourceFilter::All),
            vec![0, 1, 2]
        );

        // Source filters
        assert_eq!(
            search_clipboard_entries(&entries, "", ClipboardSourceFilter::Local),
            vec![0]
        );
        assert_eq!(
            search_clipboard_entries(&entries, "", ClipboardSourceFilter::Cloud),
            vec![1, 2]
        );

        // Exact phrase "rust world" is in both entry 0 ("Hello Rust World") and entry 1 ("Rust World guide")
        assert_eq!(
            search_clipboard_entries(&entries, "rust world", ClipboardSourceFilter::All),
            vec![0, 1]
        );

        // Phrase "world guide" is exact only in entry 1
        assert_eq!(
            search_clipboard_entries(&entries, "world guide", ClipboardSourceFilter::All),
            vec![1]
        );

        // Non-contiguous token order: "world hello" matches entry 0 (Tier 1)
        assert_eq!(
            search_clipboard_entries(&entries, "world hello", ClipboardSourceFilter::All),
            vec![0]
        );

        // Device name search combined with Chinese text
        assert_eq!(
            search_clipboard_entries(&entries, "macbook 剪贴板", ClipboardSourceFilter::All),
            vec![2]
        );
        assert_eq!(
            search_clipboard_entries(&entries, "macbook 剪贴板", ClipboardSourceFilter::Local),
            Vec::<usize>::new()
        );
    }

    #[test]
    fn persistence_roundtrip_delete_trim_clear() {
        let dir = std::env::temp_dir().join(format!(
            "zheguang_clip_test_{}_{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let path = dir.join("history.json");

        let entries = sample_entries();
        assert!(save_clipboard_history(&path, &entries));
        let raw = fs::read_to_string(&path).unwrap();
        assert!(raw.contains("\"fromCloud\": true"));
        assert!(raw.contains("\"deviceId\": \"android-1\""));

        let loaded = load_clipboard_history(&path);
        assert_eq!(loaded, entries);

        let after_del = delete_clipboard_entry(&path, "Rust World guide");
        assert_eq!(after_del.len(), 2);
        assert_eq!(load_clipboard_history(&path).len(), 2);

        assert!(clear_clipboard_history(&path));
        assert!(load_clipboard_history(&path).is_empty());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn preview_and_metadata_formatting() {
        assert_eq!(
            preview_clipboard_text("  hello\n\tworld   test  "),
            "hello world test"
        );
        assert_eq!(format_clipboard_char_count("abc"), "3 字");
        assert_eq!(format_clipboard_char_count("a\nb\nc"), "5 字 · 3 行");
    }
}
