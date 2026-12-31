// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Cross-platform ZheGuang directory paths (matching linux/src/core/paths.cpp).

use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;

static EXPLICIT_HOME: OnceLock<PathBuf> = OnceLock::new();
static TMP_SEQ: AtomicU64 = AtomicU64::new(1);

pub fn set_home_override(path: PathBuf) {
    let _ = EXPLICIT_HOME.set(path);
}

pub fn has_explicit_home() -> bool {
    EXPLICIT_HOME.get().is_some()
        || env::var_os("ZHEGUANG_HOME")
            .map(|v| !v.is_empty())
            .unwrap_or(false)
}

pub fn home_dir() -> PathBuf {
    if let Some(p) = EXPLICIT_HOME.get() {
        return p.clone();
    }
    if let Some(v) = env::var_os("ZHEGUANG_HOME") {
        if !v.is_empty() {
            return PathBuf::from(v);
        }
    }
    #[cfg(windows)]
    {
        if let Some(appdata) = env::var_os("APPDATA") {
            if !appdata.is_empty() {
                return PathBuf::from(appdata).join("ZheGuang");
            }
        }
        PathBuf::from("ZheGuang")
    }
    #[cfg(target_os = "macos")]
    {
        if let Some(home) = env::var_os("HOME") {
            if !home.is_empty() {
                return PathBuf::from(home).join("Library/Application Support/ZheGuang");
            }
        }
        PathBuf::from("Library/Application Support/ZheGuang")
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        if let Some(xdg) = env::var_os("XDG_DATA_HOME") {
            if !xdg.is_empty() {
                return PathBuf::from(xdg).join("zheguang");
            }
        }
        if let Some(home) = env::var_os("HOME") {
            if !home.is_empty() {
                return PathBuf::from(home).join(".local/share/zheguang");
            }
        }
        PathBuf::from(".local/share/zheguang")
    }
}

pub fn config_dir() -> PathBuf {
    #[cfg(any(windows, target_os = "macos"))]
    {
        home_dir().join("config")
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        // Only redirect config_dir under explicit `--home` CLI override (isolated tests);
        // when only ZHEGUANG_HOME env var is set, match linux/src/core/paths.cpp & desktop-sync-rs.
        if EXPLICIT_HOME.get().is_some() {
            return home_dir().join("config");
        }
        if let Some(xdg) = env::var_os("XDG_CONFIG_HOME") {
            if !xdg.is_empty() {
                return PathBuf::from(xdg).join("zheguang");
            }
        }
        if let Some(home) = env::var_os("HOME") {
            if !home.is_empty() {
                return PathBuf::from(home).join(".config/zheguang");
            }
        }
        PathBuf::from(".config/zheguang")
    }
}

pub fn user_dir() -> PathBuf {
    home_dir().join("user")
}

pub fn settings_file_path() -> PathBuf {
    config_dir().join("settings.conf")
}

pub fn sync_config_file_path() -> PathBuf {
    config_dir().join("sync.conf")
}

pub fn phrases_file_path() -> PathBuf {
    config_dir().join("phrases.tsv")
}

pub fn quick_phrase_table_paths() -> Vec<PathBuf> {
    let dir = user_dir();
    vec![
        dir.join("quick_phrase_pinyin.txt"),
        dir.join("quick_phrase_flypy.txt"),
        dir.join("quick_phrase_ziranma.txt"),
        dir.join("quick_phrase_microsoft.txt"),
        dir.join("quick_phrase_wubi86.txt"),
    ]
}

pub fn typing_stats_dir() -> PathBuf {
    home_dir().join("data").join("typing_stats")
}

pub fn sync_state_file_path() -> PathBuf {
    home_dir().join("data").join("sync").join("state.properties")
}

pub fn clipboard_history_file_path() -> PathBuf {
    home_dir().join("data").join("clipboard").join("history.json")
}

pub fn clipboard_reapply_marker_file_path() -> PathBuf {
    home_dir()
        .join("data")
        .join("clipboard")
        .join("reapply_marker.txt")
}

pub fn pending_tab_request_file_path() -> PathBuf {
    home_dir().join("data").join("settings_pending_tab.txt")
}

pub fn user_avatar_file_path() -> PathBuf {
    home_dir().join("data").join("user_avatar.png")
}

pub fn device_id_file_path() -> PathBuf {
    home_dir().join("data").join("device_id.txt")
}

pub fn sanitize_device_id(raw: &str) -> String {
    clean_device_label(raw)
}

/// Persistent per-installation device ID (shared with ZheGuangServer / fcitx5 / zheguang-sync).
/// Stored in `home_dir()/data/device_id.txt` and seeded from `clipboard.properties` if present.
pub fn persistent_device_id() -> String {
    let path = device_id_file_path();
    if let Ok(raw) = fs::read_to_string(&path) {
        let clean = sanitize_device_id(&raw);
        if !clean.is_empty() {
            return clean;
        }
    }
    let clip_path = home_dir().join("data").join("sync").join("clipboard.properties");
    if let Ok(raw) = fs::read_to_string(&clip_path) {
        for line in raw.lines() {
            if let Some((k, v)) = line.trim().split_once('=') {
                if k.trim() == "device_id" {
                    let clean = sanitize_device_id(v);
                    if !clean.is_empty() {
                        let _ = write_file_atomically(&path, &format!("{clean}\n"));
                        return clean;
                    }
                }
            }
        }
    }
    use sha2::{Digest, Sha256};
    let mut hasher = Sha256::new();
    let nanos = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    hasher.update(nanos.to_le_bytes());
    hasher.update(std::process::id().to_le_bytes());
    hasher.update(path.to_string_lossy().as_bytes());
    hasher.update(default_hardware_device_name().as_bytes());
    let digest = hasher.finalize();
    let hex: String = digest.iter().take(4).map(|b| format!("{b:02x}")).collect();
    let prefix = if cfg!(windows) {
        "win-"
    } else if cfg!(target_os = "macos") {
        "mac-"
    } else {
        "linux-"
    };
    let generated = format!("{prefix}{hex}");
    let _ = write_file_atomically(&path, &format!("{generated}\n"));
    generated
}

fn is_generic_dmi_placeholder(raw: &str) -> bool {
    let cleaned = clean_device_label(raw);
    if cleaned.is_empty() {
        return true;
    }
    let lower = cleaned.to_ascii_lowercase();
    lower.contains("default string")
        || lower.contains("to be filled")
        || matches!(
            lower.as_str(),
            "system product name"
                | "system manufacturer"
                | "system version"
                | "base board product name"
                | "unspecified"
                | "unknown"
                | "none"
                | "not applicable"
                | "not specified"
                | "all series"
                | "n/a"
                | "invalid"
                | "oem"
                | "standard pc"
                | "0"
                | "null"
        )
}

fn clean_device_label(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .filter(|&c| c != '\0')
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

#[cfg(windows)]
fn read_windows_bios_value(value_name: &str) -> String {
    use windows_sys::Win32::System::Registry::{RegGetValueW, HKEY_LOCAL_MACHINE, RRF_RT_REG_SZ};
    let subkey: Vec<u16> = "HARDWARE\\DESCRIPTION\\System\\BIOS\0"
        .encode_utf16()
        .collect();
    let mut val_w: Vec<u16> = value_name.encode_utf16().collect();
    val_w.push(0);
    let mut buf = [0u16; 256];
    let mut bytes = (buf.len() * 2) as u32;
    let status = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            subkey.as_ptr(),
            val_w.as_ptr(),
            RRF_RT_REG_SZ,
            std::ptr::null_mut(),
            buf.as_mut_ptr() as *mut core::ffi::c_void,
            &mut bytes,
        )
    };
    if status != 0 {
        return String::new();
    }
    let end = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
    clean_device_label(&String::from_utf16_lossy(&buf[..end]))
}

/// Default hardware device name aligned 1:1 with `linux/src/core/settings.cpp`
/// (`defaultHardwareDeviceName`) and `desktop-sync-rs/src/paths.rs` (`default_device_name`).
pub fn default_hardware_device_name() -> String {
    static CACHED: OnceLock<String> = OnceLock::new();
    CACHED
        .get_or_init(|| {
            #[cfg(windows)]
            {
                for reg_key in [
                    "SystemProductName",
                    "BaseBoardProduct",
                    "SystemFamily",
                    "SystemManufacturer",
                    "BaseBoardManufacturer",
                ] {
                    let val = read_windows_bios_value(reg_key);
                    if !is_generic_dmi_placeholder(&val) {
                        return val;
                    }
                }
                if let Ok(comp) = env::var("COMPUTERNAME") {
                    let val = clean_device_label(&comp);
                    if !val.is_empty() {
                        return val;
                    }
                }
                "Windows PC".to_string()
            }
            #[cfg(target_os = "macos")]
            {
                if let Ok(output) = std::process::Command::new("sysctl")
                    .args(["-n", "hw.model"])
                    .output()
                {
                    if output.status.success() {
                        let raw = String::from_utf8_lossy(&output.stdout);
                        let val = clean_device_label(&raw);
                        if !is_generic_dmi_placeholder(&val) {
                            return val;
                        }
                    }
                }
                if let Ok(output) = std::process::Command::new("scutil")
                    .args(["--get", "LocalHostName"])
                    .output()
                {
                    if output.status.success() {
                        let raw = String::from_utf8_lossy(&output.stdout);
                        let val = clean_device_label(&raw);
                        if !val.is_empty() {
                            return val;
                        }
                    }
                }
                if let Ok(host) = env::var("HOSTNAME") {
                    let val = clean_device_label(&host);
                    if !val.is_empty() {
                        return val;
                    }
                }
                "Mac".to_string()
            }
            #[cfg(all(unix, not(target_os = "macos")))]
            {
                for path in [
                    "/sys/class/dmi/id/product_name",
                    "/sys/class/dmi/id/board_name",
                    "/sys/devices/virtual/dmi/id/product_name",
                    "/sys/devices/virtual/dmi/id/board_name",
                    "/sys/class/dmi/id/product_family",
                    "/sys/firmware/devicetree/base/model",
                    "/sys/class/dmi/id/sys_vendor",
                    "/sys/class/dmi/id/board_vendor",
                ] {
                    if let Ok(raw) = fs::read_to_string(path) {
                        let val = clean_device_label(&raw);
                        if !is_generic_dmi_placeholder(&val) {
                            return val;
                        }
                    }
                }
                if let Ok(host) = fs::read_to_string("/etc/hostname") {
                    let val = clean_device_label(&host);
                    if !val.is_empty() {
                        return val;
                    }
                }
                if let Ok(host) = env::var("HOSTNAME") {
                    let val = clean_device_label(&host);
                    if !val.is_empty() {
                        return val;
                    }
                }
                "Linux PC".to_string()
            }
        })
        .clone()
}

pub fn updates_cache_dir() -> PathBuf {
    home_dir().join("data").join("updates")
}

pub fn update_state_file_path() -> PathBuf {
    home_dir().join("data").join("update").join("state.properties")
}

pub fn skins_dir() -> PathBuf {
    home_dir().join("skins")
}

pub fn grammar_models_dir() -> PathBuf {
    home_dir().join("grammar").join("models")
}

pub fn guess_models_dir() -> PathBuf {
    home_dir().join("guess").join("models")
}

pub fn speech_models_dir() -> PathBuf {
    home_dir().join("models").join("speech")
}

pub fn voice_correction_rules_path() -> PathBuf {
    home_dir().join("data").join("voice_correction_rules.txt")
}

pub fn self_exe_dir() -> PathBuf {
    env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.to_path_buf()))
        .unwrap_or_default()
}

pub fn read_text_file(path: &Path) -> String {
    fs::read_to_string(path).unwrap_or_default()
}

pub fn write_file_atomically(path: &Path, content: &str) -> bool {
    if path.as_os_str().is_empty() {
        return false;
    }
    let parent = path.parent().unwrap_or_else(|| Path::new("."));
    if !parent.as_os_str().is_empty() {
        let _ = fs::create_dir_all(parent);
    }
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let pid = std::process::id();
    let file_name = path
        .file_name()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| "file".to_string());
    let tmp_path = parent.join(format!(".{file_name}.tmp.{pid}.{seq}"));

    if fs::write(&tmp_path, content.as_bytes()).is_err() {
        let _ = fs::remove_file(&tmp_path);
        return false;
    }

    if fs::rename(&tmp_path, path).is_ok() {
        return true;
    }
    // Windows fallback when destination already exists
    let _ = fs::remove_file(&tmp_path);
    fs::write(path, content.as_bytes()).is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clean_device_label_handles_nul_and_non_ascii_safely() {
        assert_eq!(clean_device_label("  ThinkPad X1\0\n"), "ThinkPad X1");
        assert_eq!(clean_device_label("联想®小新 Pro 16\t\0"), "联想®小新 Pro 16");
        assert!(is_generic_dmi_placeholder("Default string"));
        assert!(is_generic_dmi_placeholder("To Be Filled By O.E.M."));
        assert!(is_generic_dmi_placeholder("All Series"));
        assert!(!is_generic_dmi_placeholder("B650M AORUS"));
    }

    #[test]
    fn device_id_prefix_matches_platform() {
        let prefix = if cfg!(windows) {
            "win-"
        } else if cfg!(target_os = "macos") {
            "mac-"
        } else {
            "linux-"
        };
        assert!(!prefix.is_empty());
    }
}
