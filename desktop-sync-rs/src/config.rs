// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::env;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use crate::paths;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SyncMode {
    None,
    WebDav,
    Cloud,
}

impl SyncMode {
    pub fn of(value: &str) -> Self {
        match value.trim().to_ascii_lowercase().as_str() {
            "webdav" => SyncMode::WebDav,
            "cloud" => SyncMode::Cloud,
            _ => SyncMode::None,
        }
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            SyncMode::None => "none",
            SyncMode::WebDav => "webdav",
            SyncMode::Cloud => "cloud",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncConfig {
    pub mode: SyncMode,
    pub auto_sync: bool,
    pub clipboard_sync: bool,
    pub webdav_url: String,
    pub webdav_user: String,
    pub webdav_path: String,
    pub webdav_password: String,
    pub cloud_url: String,
    pub cloud_user: String,
    pub cloud_password: String,
    pub timeout_seconds: i32,
    pub cli_path: String,
}

impl SyncConfig {
    pub const DEFAULT_CLOUD_URL: &'static str = env!("ZG_DEFAULT_CLOUD_URL");
    pub const DEFAULT_WEBDAV_PATH: &'static str = "zheguang";
    pub const DEFAULT_TIMEOUT_SECONDS: i32 = 60;
    pub const ENV_PASSWORD: &'static str = "ZHEGUANG_SYNC_PASSWORD";

    pub fn default_cli() -> &'static str {
        if paths::IS_WINDOWS {
            "zheguang-cli.exe"
        } else {
            "zheguang-cli"
        }
    }

    pub fn env_password() -> Option<String> {
        env::var(Self::ENV_PASSWORD)
            .ok()
            .filter(|v| !v.trim().is_empty())
    }

    pub fn password(&self) -> String {
        match self.mode {
            SyncMode::WebDav => Self::env_password().unwrap_or_else(|| self.webdav_password.clone()),
            SyncMode::Cloud => Self::env_password().unwrap_or_else(|| self.cloud_password.clone()),
            SyncMode::None => String::new(),
        }
    }

    pub fn url(&self) -> &str {
        if self.mode == SyncMode::WebDav {
            &self.webdav_url
        } else {
            &self.cloud_url
        }
    }

    pub fn target_key(&self) -> String {
        match self.mode {
            SyncMode::None => String::new(),
            SyncMode::WebDav => format!(
                "webdav|{}|{}|{}",
                self.webdav_url.trim_end_matches('/'),
                self.webdav_path.trim_matches('/'),
                self.webdav_user
            ),
            SyncMode::Cloud => format!(
                "cloud|{}|{}",
                self.cloud_url.trim_end_matches('/'),
                self.cloud_user
            ),
        }
    }

    fn to_bool(value: Option<&String>, fallback: bool) -> bool {
        match value.map(|v| v.trim().to_ascii_lowercase()).as_deref() {
            Some("true" | "1" | "yes" | "on") => true,
            Some("false" | "0" | "no" | "off") => false,
            _ => fallback,
        }
    }

    pub fn load(file: &Path) -> Self {
        let defaults = Self::default();
        if !file.is_file() {
            return defaults;
        }
        let Ok(content) = fs::read_to_string(file) else {
            return defaults;
        };
        let mut values = HashMap::new();
        for line in content.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('#') {
                continue;
            }
            if let Some((k, v)) = trimmed.split_once('=') {
                let key = k.trim();
                if !key.is_empty() {
                    values.insert(key.to_string(), v.trim().to_string());
                }
            }
        }
        Self {
            mode: SyncMode::of(values.get("mode").map(|s| s.as_str()).unwrap_or("")),
            auto_sync: Self::to_bool(values.get("auto"), defaults.auto_sync),
            clipboard_sync: Self::to_bool(values.get("clipboard"), defaults.clipboard_sync),
            webdav_url: values
                .get("webdav_url")
                .cloned()
                .unwrap_or(defaults.webdav_url),
            webdav_user: values
                .get("webdav_user")
                .cloned()
                .unwrap_or(defaults.webdav_user),
            webdav_path: values
                .get("webdav_path")
                .cloned()
                .unwrap_or(defaults.webdav_path),
            webdav_password: values
                .get("webdav_password")
                .cloned()
                .unwrap_or(defaults.webdav_password),
            cloud_url: values
                .get("cloud_url")
                .cloned()
                .unwrap_or(defaults.cloud_url),
            cloud_user: values
                .get("cloud_user")
                .cloned()
                .unwrap_or(defaults.cloud_user),
            cloud_password: values
                .get("cloud_password")
                .cloned()
                .unwrap_or(defaults.cloud_password),
            timeout_seconds: values
                .get("timeout_seconds")
                .and_then(|s| s.parse::<i32>().ok())
                .unwrap_or(defaults.timeout_seconds),
            cli_path: values
                .get("cli_path")
                .filter(|s| !s.trim().is_empty())
                .cloned()
                .unwrap_or(defaults.cli_path),
        }
    }

    pub fn write(file: &Path, config: &SyncConfig) -> io::Result<()> {
        let mut text = String::new();
        text.push_str("# 晢珖桌面端同步配置，0600\n");
        text.push_str("# 同步模式：none / webdav / cloud\n");
        text.push_str(&format!("mode={}\n", config.mode.as_str()));
        text.push_str("# 空闲时自动同步（输入法插件在没打字的时候跑）\n");
        text.push_str(&format!(
            "auto={}\n",
            if config.auto_sync { "true" } else { "false" }
        ));
        text.push_str("# 跨设备同步剪贴板\n");
        text.push_str(&format!(
            "clipboard={}\n",
            if config.clipboard_sync {
                "true"
            } else {
                "false"
            }
        ));
        text.push_str("# WebDAV 服务器地址、账号与子目录\n");
        text.push_str(&format!("webdav_url={}\n", config.webdav_url));
        text.push_str(&format!("webdav_user={}\n", config.webdav_user));
        text.push_str(&format!("webdav_path={}\n", config.webdav_path));
        text.push_str(&format!("webdav_password={}\n", config.webdav_password));
        text.push_str("# 云端同步服务地址与账号\n");
        text.push_str(&format!("cloud_url={}\n", config.cloud_url));
        text.push_str(&format!("cloud_user={}\n", config.cloud_user));
        text.push_str(&format!("cloud_password={}\n", config.cloud_password));
        text.push_str("# 单次同步的网络超时秒数\n");
        text.push_str(&format!("timeout_seconds={}\n", config.timeout_seconds));
        text.push_str("# rime 命令行，同步完用它部署\n");
        text.push_str(&format!("cli_path={}\n", config.cli_path));
        paths::write_text(file, &text, true)
    }
}

impl Default for SyncConfig {
    fn default() -> Self {
        Self {
            mode: SyncMode::None,
            auto_sync: true,
            clipboard_sync: false,
            webdav_url: String::new(),
            webdav_user: String::new(),
            webdav_path: Self::DEFAULT_WEBDAV_PATH.to_string(),
            webdav_password: String::new(),
            cloud_url: Self::DEFAULT_CLOUD_URL.to_string(),
            cloud_user: String::new(),
            cloud_password: String::new(),
            timeout_seconds: Self::DEFAULT_TIMEOUT_SECONDS,
            cli_path: Self::default_cli().to_string(),
        }
    }
}

#[derive(Debug, Clone)]
pub struct SyncStateStore {
    file: PathBuf,
    pub last_at: i64,
    pub last_result: String,
    pub base_target: String,
    pub last_remote_hash: String,
    pub last_device: String,
}

impl SyncStateStore {
    pub fn load(file: PathBuf) -> Self {
        let mut store = Self {
            file,
            last_at: 0,
            last_result: String::new(),
            base_target: String::new(),
            last_remote_hash: String::new(),
            last_device: String::new(),
        };
        if !store.file.is_file() {
            return store;
        }
        if let Ok(content) = fs::read_to_string(&store.file) {
            let mut values = HashMap::new();
            for line in content.lines() {
                if let Some((k, v)) = line.split_once('=') {
                    let key = k.trim();
                    if !key.is_empty() {
                        values.insert(key.to_string(), v.to_string());
                    }
                }
            }
            store.last_at = values
                .get("lastAt")
                .and_then(|s| s.trim().parse::<i64>().ok())
                .unwrap_or(0);
            store.last_result = values.get("lastResult").cloned().unwrap_or_default();
            store.base_target = values.get("baseTarget").cloned().unwrap_or_default();
            store.last_remote_hash = values.get("lastRemoteHash").cloned().unwrap_or_default();
            store.last_device = values.get("lastDevice").cloned().unwrap_or_default();
        }
        store
    }

    pub fn record(
        &mut self,
        target: &str,
        at: i64,
        result: &str,
        remote_hash: &str,
        last_device: &str,
    ) -> io::Result<()> {
        self.base_target = target.to_string();
        self.last_at = at;
        self.last_result = result.to_string();
        self.last_remote_hash = remote_hash.to_string();
        if !last_device.trim().is_empty() {
            self.last_device = last_device.trim().to_string();
        }
        self.save()
    }

    pub fn reset(&mut self, target: &str) -> io::Result<()> {
        self.base_target = target.to_string();
        self.last_at = 0;
        self.last_result.clear();
        self.last_remote_hash.clear();
        self.last_device.clear();
        self.save()
    }

    fn save(&self) -> io::Result<()> {
        let text = format!(
            "lastAt={}\nlastResult={}\nbaseTarget={}\nlastRemoteHash={}\nlastDevice={}\n",
            self.last_at,
            self.last_result.replace('\n', " "),
            self.base_target,
            self.last_remote_hash,
            self.last_device.replace('\n', " ")
        );
        paths::write_text(&self.file, &text, true)
    }
}
