// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::env;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use crate::sync_shards;

static TMP_SEQ: AtomicU64 = AtomicU64::new(0);

pub const IS_WINDOWS: bool = cfg!(windows);
pub const IS_MACOS: bool = cfg!(target_os = "macos");
pub const IS_LINUX: bool = cfg!(target_os = "linux");

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TargetOs {
    Windows,
    Linux,
    MacOS,
}

pub const CURRENT_OS: TargetOs = if cfg!(windows) {
    TargetOs::Windows
} else if cfg!(target_os = "macos") {
    TargetOs::MacOS
} else {
    TargetOs::Linux
};

fn env_non_blank(name: &str) -> Option<String> {
    env::var(name).ok().filter(|v| !v.trim().is_empty())
}

fn user_home() -> PathBuf {
    if let Some(h) = env_non_blank("HOME") {
        return PathBuf::from(h);
    }
    if let Some(h) = env_non_blank("USERPROFILE") {
        return PathBuf::from(h);
    }
    PathBuf::from(".")
}

fn is_absolute_for(os: TargetOs, raw: &str) -> bool {
    match os {
        TargetOs::MacOS | TargetOs::Linux => raw.starts_with('/'),
        TargetOs::Windows => {
            let bytes = raw.as_bytes();
            let has_drive = bytes.len() >= 3
                && bytes[0].is_ascii_alphabetic()
                && bytes[1] == b':'
                && (bytes[2] == b'\\' || bytes[2] == b'/');
            has_drive || raw.starts_with("\\\\") || raw.starts_with("//") || Path::new(raw).is_absolute()
        }
    }
}

pub fn resolve_home_for<F>(os: TargetOs, env_lookup: F, user_home_path: &Path) -> PathBuf
where
    F: Fn(&str) -> Option<String>,
{
    if let Some(zg) = env_lookup("ZHEGUANG_HOME").filter(|s| !s.trim().is_empty()) {
        let p = PathBuf::from(&zg);
        if is_absolute_for(os, &zg) {
            return p;
        }
        return env::current_dir().map(|c| c.join(&p)).unwrap_or(p);
    }
    match os {
        TargetOs::Windows => {
            if let Some(appdata) = env_lookup("APPDATA").filter(|s| !s.trim().is_empty()) {
                PathBuf::from(appdata).join("ZheGuang")
            } else {
                user_home_path
                    .join("AppData")
                    .join("Roaming")
                    .join("ZheGuang")
            }
        }
        TargetOs::MacOS => user_home_path
            .join("Library")
            .join("Application Support")
            .join("ZheGuang"),
        TargetOs::Linux => {
            let base = env_lookup("XDG_DATA_HOME")
                .filter(|s| !s.trim().is_empty())
                .map(PathBuf::from)
                .unwrap_or_else(|| user_home_path.join(".local").join("share"));
            base.join("zheguang")
        }
    }
}

pub fn resolve_home<F>(windows: bool, env_lookup: F, user_home_path: &Path) -> PathBuf
where
    F: Fn(&str) -> Option<String>,
{
    let os = if windows {
        TargetOs::Windows
    } else {
        TargetOs::Linux
    };
    resolve_home_for(os, env_lookup, user_home_path)
}

pub fn resolve_config_dir_for<F>(
    os: TargetOs,
    env_lookup: F,
    home_path: &Path,
    user_home_path: &Path,
) -> PathBuf
where
    F: Fn(&str) -> Option<String>,
{
    match os {
        TargetOs::Windows | TargetOs::MacOS => home_path.join("config"),
        TargetOs::Linux => {
            let base = env_lookup("XDG_CONFIG_HOME")
                .filter(|s| !s.trim().is_empty())
                .map(PathBuf::from)
                .unwrap_or_else(|| user_home_path.join(".config"));
            base.join("zheguang")
        }
    }
}

pub fn resolve_config_dir<F>(
    windows: bool,
    env_lookup: F,
    home_path: &Path,
    user_home_path: &Path,
) -> PathBuf
where
    F: Fn(&str) -> Option<String>,
{
    let os = if windows {
        TargetOs::Windows
    } else {
        TargetOs::Linux
    };
    resolve_config_dir_for(os, env_lookup, home_path, user_home_path)
}

pub fn home() -> PathBuf {
    resolve_home_for(CURRENT_OS, env_non_blank, &user_home())
}

pub fn shared_dir() -> PathBuf {
    home().join("shared")
}

pub fn user_dir() -> PathBuf {
    home().join("user")
}

pub fn data_dir() -> PathBuf {
    home().join("data")
}

pub fn config_dir() -> PathBuf {
    resolve_config_dir_for(CURRENT_OS, env_non_blank, &home(), &user_home())
}

pub fn sync_config_file() -> PathBuf {
    config_dir().join("sync.conf")
}

#[allow(dead_code)]
pub fn settings_file() -> PathBuf {
    config_dir().join("settings.conf")
}

pub fn quick_phrases_file() -> PathBuf {
    config_dir().join("phrases.tsv")
}

pub fn user_dict_root() -> PathBuf {
    data_dir().join("userdict")
}

#[allow(dead_code)]
pub fn word_pairs_zh_file() -> PathBuf {
    user_dict_root().join("word_pairs_zh.tsv")
}

#[allow(dead_code)]
pub fn english_learned_file() -> PathBuf {
    user_dict_root().join("english_learned.tsv")
}

#[allow(dead_code)]
pub fn learned_recent_file() -> PathBuf {
    user_dict_root().join("learned_recent.tsv")
}

/// Normalizes Desktop (`<userdict>/word_pairs_zh.tsv`) vs Android (`word_pairs/zh.tsv`) paths.
pub fn resolve_word_pairs_zh_read_path(user_dict_root: &Path, data_dir: &Path) -> PathBuf {
    let desktop = user_dict_root.join("word_pairs_zh.tsv");
    if desktop.is_file() {
        return desktop;
    }
    let android_in_ud = user_dict_root.join("word_pairs").join("zh.tsv");
    if android_in_ud.is_file() {
        return android_in_ud;
    }
    let android_in_data = data_dir.join("word_pairs").join("zh.tsv");
    if android_in_data.is_file() {
        return android_in_data;
    }
    desktop
}

pub fn typing_stats_root() -> PathBuf {
    data_dir().join("typing_stats")
}

pub fn device_id_file() -> PathBuf {
    data_dir().join("device_id.txt")
}

pub fn sync_dir() -> PathBuf {
    data_dir().join("sync")
}

pub fn base_bundle() -> PathBuf {
    sync_dir().join("base.zgsync")
}

pub fn shards_dir() -> PathBuf {
    sync_dir().join("shards")
}

pub fn shard_file(shard_id: &str) -> PathBuf {
    shards_dir().join(sync_shards::shard_file_name(shard_id))
}

pub fn sync_state_file() -> PathBuf {
    sync_dir().join("state.properties")
}

pub fn clipboard_state_file() -> PathBuf {
    sync_dir().join("clipboard.properties")
}

pub fn clipboard_local_file() -> PathBuf {
    sync_dir().join("clipboard_local.zgclip")
}

pub fn clipboard_remote_file() -> PathBuf {
    sync_dir().join("clipboard_remote.zgclip")
}

pub fn clipboard_history_file() -> PathBuf {
    data_dir().join("clipboard").join("history.json")
}

pub fn cloud_session_file() -> PathBuf {
    sync_dir().join("cloud_session.properties")
}

pub fn ensure_dir(path: &Path) -> io::Result<()> {
    fs::create_dir_all(path)
}

pub fn ensure_layout() -> io::Result<()> {
    for dir in [
        home(),
        shared_dir(),
        user_dir(),
        data_dir(),
        user_dict_root(),
        typing_stats_root(),
        sync_dir(),
        config_dir(),
    ] {
        ensure_dir(&dir)?;
    }
    Ok(())
}

pub fn write_bytes_atomic(file: &Path, bytes: &[u8], mode_0600: bool) -> io::Result<()> {
    let parent = file.parent().unwrap_or_else(|| Path::new("."));
    if !parent.as_os_str().is_empty() {
        fs::create_dir_all(parent)?;
    }
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let pid = std::process::id();
    let name = file
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "tmp".to_string());
    let temp = parent.join(format!("{}.{}.{}.tmp", name, pid, seq));
    let res = (|| -> io::Result<()> {
        fs::write(&temp, bytes)?;
        if mode_0600 {
            let _ = set_mode_0600(&temp);
        }
        if let Err(err) = fs::rename(&temp, file) {
            // Windows rename fails if target exists or is transiently held; fallback copy+remove
            #[cfg(windows)]
            {
                let _ = err;
                fs::copy(&temp, file)?;
                let _ = fs::remove_file(&temp);
                if mode_0600 {
                    let _ = set_mode_0600(file);
                }
            }
            #[cfg(not(windows))]
            {
                return Err(err);
            }
        }
        Ok(())
    })();
    if res.is_err() {
        let _ = fs::remove_file(&temp);
    }
    res
}

pub fn write_text(file: &Path, text: &str, mode_0600: bool) -> io::Result<()> {
    write_bytes_atomic(file, text.as_bytes(), mode_0600)
}

#[cfg(unix)]
pub fn set_mode_0600(file: &Path) -> io::Result<()> {
    use std::os::unix::fs::PermissionsExt;
    fs::set_permissions(file, fs::Permissions::from_mode(0o600))
}

#[cfg(not(unix))]
pub fn set_mode_0600(_file: &Path) -> io::Result<()> {
    Ok(())
}

pub fn sanitize_device_name(raw: &str) -> String {
    let cleaned: String = raw
        .replace('\0', "")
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

pub fn sanitize_device_id(raw: &str) -> String {
    sanitize_device_name(raw)
}

/// Persistent per-installation device ID shared with ZheGuangServer / fcitx5 / desktop-settings-rs.
/// Stored in `<home>/data/device_id.txt` and seeded from `clipboard.properties` if present.
pub fn persistent_device_id() -> String {
    let path = device_id_file();
    if let Ok(raw) = fs::read_to_string(&path) {
        let clean = sanitize_device_id(&raw);
        if !clean.is_empty() {
            return clean;
        }
    }
    let clip_path = clipboard_state_file();
    if let Ok(raw) = fs::read_to_string(&clip_path) {
        for line in raw.lines() {
            if let Some((k, v)) = line.trim().split_once('=') {
                if k.trim() == "device_id" {
                    let clean = sanitize_device_id(v);
                    if !clean.is_empty() {
                        let _ = write_text(&path, &format!("{clean}\n"), false);
                        return clean;
                    }
                }
            }
        }
    }
    let prefix = if IS_WINDOWS {
        "win-"
    } else if IS_MACOS {
        "mac-"
    } else {
        "linux-"
    };
    let generated = format!("{}{}", prefix, crate::crypto::random_uuid_prefix8());
    let _ = write_text(&path, &format!("{generated}\n"), false);
    generated
}

pub fn is_placeholder_hardware_name(raw: &str) -> bool {
    let cleaned = sanitize_device_name(raw);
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

pub fn custom_device_name() -> String {
    let settings_file = config_dir().join("settings.conf");
    if let Ok(content) = fs::read_to_string(settings_file) {
        for line in content.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('#') {
                continue;
            }
            if let Some((k, v)) = trimmed.split_once('=') {
                if k.trim() == "device_name" {
                    let clean = sanitize_device_name(v);
                    if !clean.is_empty() {
                        return clean;
                    }
                }
            }
        }
    }
    String::new()
}

pub fn default_device_name() -> String {
    #[cfg(windows)]
    {
        for key in [
            "SystemProductName",
            "BaseBoardProduct",
            "SystemFamily",
            "SystemManufacturer",
            "BaseBoardManufacturer",
        ] {
            if let Some(val) = read_bios_reg_string(key) {
                if !is_placeholder_hardware_name(&val) {
                    return val;
                }
            }
        }
    }
    #[cfg(target_os = "macos")]
    {
        if let Ok(output) = std::process::Command::new("sysctl")
            .args(["-n", "hw.model"])
            .output()
        {
            if output.status.success() {
                let raw = String::from_utf8_lossy(&output.stdout);
                let val = sanitize_device_name(&raw);
                if !is_placeholder_hardware_name(&val) {
                    return val;
                }
            }
        }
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
                let val = sanitize_device_name(&raw);
                if !is_placeholder_hardware_name(&val) {
                    return val;
                }
            }
        }
    }
    if let Some(host) = hostname() {
        let clean = sanitize_device_name(&host);
        if !clean.is_empty() {
            return clean;
        }
    }
    let user = env::var("USER")
        .or_else(|_| env::var("USERNAME"))
        .unwrap_or_default();
    let clean_user = sanitize_device_name(&user);
    if !clean_user.is_empty() {
        clean_user
    } else if cfg!(target_os = "macos") {
        "Mac".to_string()
    } else {
        "desktop".to_string()
    }
}

pub fn device_name() -> String {
    let custom = custom_device_name();
    if !custom.is_empty() {
        custom
    } else {
        default_device_name()
    }
}

#[cfg(windows)]
fn read_bios_reg_string(value_name: &str) -> Option<String> {
    #[link(name = "advapi32")]
    extern "system" {
        fn RegGetValueW(
            hkey: isize,
            lp_sub_key: *const u16,
            lp_value: *const u16,
            dw_flags: u32,
            pdw_type: *mut u32,
            pv_data: *mut core::ffi::c_void,
            pcb_data: *mut u32,
        ) -> i32;
    }
    const HKEY_LOCAL_MACHINE: isize = -2147483646i32 as isize; // 0x80000002
    const RRF_RT_REG_SZ: u32 = 0x0000_0002;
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
        return None;
    }
    let end = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
    let s = sanitize_device_name(&String::from_utf16_lossy(&buf[..end]));
    if s.is_empty() {
        None
    } else {
        Some(s)
    }
}

#[cfg(windows)]
fn hostname() -> Option<String> {
    if let Ok(name) = env::var("COMPUTERNAME") {
        if !name.trim().is_empty() {
            return Some(name);
        }
    }
    use windows_sys::Win32::System::SystemInformation::GetComputerNameExW;
    let mut size: u32 = 0;
    unsafe {
        GetComputerNameExW(0, std::ptr::null_mut(), &mut size);
    }
    if size == 0 {
        return None;
    }
    let mut buf = vec![0u16; size as usize];
    let ok = unsafe { GetComputerNameExW(0, buf.as_mut_ptr(), &mut size) };
    if ok != 0 {
        Some(String::from_utf16_lossy(&buf[..size as usize]))
    } else {
        None
    }
}

#[cfg(target_os = "macos")]
fn hostname() -> Option<String> {
    if let Ok(output) = std::process::Command::new("scutil")
        .args(["--get", "LocalHostName"])
        .output()
    {
        if output.status.success() {
            let trimmed = String::from_utf8_lossy(&output.stdout).trim().to_string();
            if !trimmed.is_empty() {
                return Some(trimmed);
            }
        }
    }
    if let Ok(output) = std::process::Command::new("hostname").arg("-s").output() {
        if output.status.success() {
            let trimmed = String::from_utf8_lossy(&output.stdout).trim().to_string();
            if !trimmed.is_empty() {
                return Some(trimmed);
            }
        }
    }
    env::var("HOSTNAME").ok().filter(|s| !s.trim().is_empty())
}

#[cfg(all(unix, not(target_os = "macos")))]
fn hostname() -> Option<String> {
    if let Ok(s) = fs::read_to_string("/etc/hostname") {
        let trimmed = s.trim();
        if !trimmed.is_empty() {
            return Some(trimmed.to_string());
        }
    }
    env::var("HOSTNAME").ok().filter(|s| !s.trim().is_empty())
}
