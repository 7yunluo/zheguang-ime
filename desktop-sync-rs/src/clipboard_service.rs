// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::fs;
use std::io::{self, BufRead};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use serde::{Deserialize, Serialize};
use tokio::sync::{mpsc, Notify};

use crate::clipboard_platform;
use crate::clipboard_sync::{self, SyncClipboardEntry, SyncClipboardState};
use crate::cloud_client::{CloudClient, CloudConditionalDownload};
use crate::config::{SyncConfig, SyncMode};
use crate::crypto::{self, SyncKeys};
use crate::error::{Result, SyncError};
use crate::lock::SyncLock;
use crate::paths;
use crate::sync_service::read_kv_file;
use crate::sync_shards;
use crate::webdav_client::{self, DavConditionalGet, WebDavClient};

#[derive(Default, Clone)]
struct LocalState {
    device_id: String,
    target_key: String,
    etag: String,
    last_clipboard_hash: String,
    last_cloud_hash: String,
    last_cloud_time: i64,
    last_cloud_device: String,
    token_target: String,
    token: String,
    salt: String,
}

struct CachedKeys {
    target: String,
    salt: String,
    password_hash: String,
    keys: SyncKeys,
}

pub struct ClipboardSyncService {
    config: SyncConfig,
    state_file: PathBuf,
    local_file: PathBuf,
    remote_file: PathBuf,
    cached_cloud_key: String,
    cached_cloud_client: Option<CloudClient>,
    cached_dav_key: String,
    cached_dav_client: Option<WebDavClient>,
    cached_keys: Option<CachedKeys>,
}

impl ClipboardSyncService {
    pub fn new(config: SyncConfig) -> Self {
        Self {
            config,
            state_file: paths::clipboard_state_file(),
            local_file: paths::clipboard_local_file(),
            remote_file: paths::clipboard_remote_file(),
            cached_cloud_key: String::new(),
            cached_cloud_client: None,
            cached_dav_key: String::new(),
            cached_dav_client: None,
            cached_keys: None,
        }
    }

    pub async fn push(
        &mut self,
        text_override: Option<String>,
        cfg_override: Option<&SyncConfig>,
        out: &mut dyn FnMut(&str),
    ) -> Result<i32> {
        let cfg = cfg_override.cloned().unwrap_or_else(|| self.config.clone());
        if !cfg.clipboard_sync || cfg.mode == SyncMode::None || !is_configured(&cfg) {
            return Ok(0);
        }
        let text = match text_override {
            Some(t) => t,
            None => clipboard_platform::read_system_clipboard().unwrap_or_default(),
        };
        if text.is_empty() || clipboard_sync::utf16_len(&text) > clipboard_sync::MAX_TEXT_CHARS {
            return Ok(0);
        }
        let hash = clipboard_sync::key_hash(&text);
        let target = cfg.target_key();
        let mut state = self.load_state();
        if state.target_key != target {
            self.reset_remote_cache(&mut state, &target);
        }
        if state.target_key == target && state.last_clipboard_hash == hash {
            return Ok(0);
        }
        let now = sync_shards::now_millis();
        let mut local_entries = self.load_local_entries();
        local_entries.push(SyncClipboardEntry {
            text,
            mime: "text/plain".to_string(),
            time: now,
            device: state.device_id.clone(),
            device_name: paths::device_name(),
        });
        let cached_remote = self.load_remote_state();
        let local_deleted = cached_remote
            .as_ref()
            .map(|r| r.deleted.as_slice())
            .unwrap_or(&[]);
        let merged = clipboard_sync::merge(&local_entries, local_deleted, cached_remote.as_ref(), now);
        self.save_local_entries(&merged.entries)?;
        self.save_remote_state(&merged)?;
        let encoded = clipboard_sync::encode(&merged)?;

        let new_etag = match cfg.mode {
            SyncMode::WebDav => {
                let client = self.webdav_client(&cfg)?;
                client.ensure_root().await?;
                client.put(clipboard_sync::FILE_NAME, &encoded).await?
            }
            SyncMode::Cloud => self.upload_cloud(&cfg, &encoded).await?,
            SyncMode::None => return Ok(0),
        };

        let mut fresh = self.load_state();
        fresh.target_key = target;
        fresh.etag = new_etag;
        fresh.last_clipboard_hash = hash;
        self.save_state(&fresh)?;
        out(&format!("已上传剪贴板（{} 条）", merged.entries.len()));
        Ok(0)
    }

    pub async fn pull(
        &mut self,
        cfg_override: Option<&SyncConfig>,
        out: &mut dyn FnMut(&str),
    ) -> Result<i32> {
        let cfg = cfg_override.cloned().unwrap_or_else(|| self.config.clone());
        if !cfg.clipboard_sync || cfg.mode == SyncMode::None || !is_configured(&cfg) {
            return Ok(0);
        }
        let mut state = self.load_state();
        let target = cfg.target_key();
        if state.target_key != target {
            self.reset_remote_cache(&mut state, &target);
            let _ = self.save_state(&state);
        }
        let known_etag = if state.etag.trim().is_empty() {
            None
        } else {
            Some(state.etag.clone())
        };
        let (remote, new_etag) = match cfg.mode {
            SyncMode::WebDav => self.pull_webdav(&cfg, known_etag.as_deref()).await?,
            SyncMode::Cloud => self.pull_cloud(&cfg, known_etag.as_deref()).await?,
            SyncMode::None => return Ok(0),
        };
        self.apply_pulled_state(&cfg, remote, new_etag, out)?;
        Ok(0)
    }

    pub async fn watch(&mut self, out: &mut dyn FnMut(&str)) -> Result<i32> {
        let running = Arc::new(AtomicBool::new(true));
        let cancel_wait = Arc::new(Notify::new());
        let (push_tx, mut push_rx) = mpsc::unbounded_channel::<Option<String>>();

        let stdin_running = running.clone();
        let stdin_cancel = cancel_wait.clone();
        let stdin_handle = std::thread::Builder::new()
            .name("clipboard-stdin".to_string())
            .spawn(move || {
                let stdin = io::stdin();
                let reader = stdin.lock();
                for line in reader.lines() {
                    if !stdin_running.load(Ordering::SeqCst) {
                        break;
                    }
                    let Ok(line) = line else { break };
                    let trimmed = line.trim();
                    if trimmed == "PUSH" {
                        let _ = push_tx.send(None);
                        stdin_cancel.notify_one();
                    } else if let Some(b64) = trimmed.strip_prefix("PUSH ") {
                        if let Ok(bytes) = STANDARD.decode(b64.trim().as_bytes()) {
                            if let Ok(decoded) = String::from_utf8(bytes) {
                                let _ = push_tx.send(Some(decoded));
                                stdin_cancel.notify_one();
                            }
                        }
                    }
                }
                stdin_running.store(false, Ordering::SeqCst);
                stdin_cancel.notify_waiters();
            })
            .ok();

        let mut backoff_ms = 2_000u64;

        while running.load(Ordering::SeqCst) {
            // Drain pending PUSH commands first (keep latest)
            let mut pending_push: Option<Option<String>> = None;
            while let Ok(item) = push_rx.try_recv() {
                pending_push = Some(item);
            }
            if let Some(text_opt) = pending_push {
                let cfg = SyncConfig::load(&paths::sync_config_file());
                if let Some(_lock) = SyncLock::acquire_blocking("clipboard.lock", 5_000) {
                    if let Err(e) = self.push(text_opt, Some(&cfg), out).await {
                        out(&format!("剪贴板推送失败：{}", e));
                    }
                }
                continue;
            }
            if !running.load(Ordering::SeqCst) {
                break;
            }

            let cfg = SyncConfig::load(&paths::sync_config_file());
            if !cfg.clipboard_sync || cfg.mode == SyncMode::None || !is_configured(&cfg) {
                tokio::select! {
                    biased;
                    _ = cancel_wait.notified() => {}
                    item = push_rx.recv() => {
                        if let Some(text_opt) = item {
                            let cfg2 = SyncConfig::load(&paths::sync_config_file());
                            if let Some(_lock) = SyncLock::acquire_blocking("clipboard.lock", 5_000) {
                                if let Err(e) = self.push(text_opt, Some(&cfg2), out).await {
                                    out(&format!("剪贴板推送失败：{}", e));
                                }
                            }
                        } else {
                            break;
                        }
                    }
                    _ = tokio::time::sleep(Duration::from_secs(2)) => {}
                }
                continue;
            }

            let res: Result<()> = match cfg.mode {
                SyncMode::Cloud => {
                    let mut state = self.load_state();
                    let target = cfg.target_key();
                    if state.target_key != target {
                        self.reset_remote_cache(&mut state, &target);
                        let _ = self.save_state(&state);
                    }
                    let known_etag = if state.etag.trim().is_empty() {
                        None
                    } else {
                        Some(state.etag.clone())
                    };
                    match self
                        .wait_cloud(&cfg, known_etag.as_deref(), 30, cancel_wait.clone())
                        .await
                    {
                        Ok((remote, new_etag)) => {
                            if running.load(Ordering::SeqCst) && push_rx.is_empty() {
                                if let Some(_lock) =
                                    SyncLock::acquire_blocking("clipboard.lock", 5_000)
                                {
                                    self.apply_pulled_state(&cfg, remote, new_etag, out)?;
                                }
                            }
                            backoff_ms = 2_000;
                            Ok(())
                        }
                        Err(SyncError::Cancelled) => Ok(()),
                        Err(e) => Err(e),
                    }
                }
                SyncMode::WebDav => {
                    let pull_res = if let Some(_lock) =
                        SyncLock::acquire_blocking("clipboard.lock", 5_000)
                    {
                        self.pull(Some(&cfg), out).await.map(|_| ())
                    } else {
                        Ok(())
                    };
                    if let Ok(()) = pull_res {
                        backoff_ms = 2_000;
                        let interval_ms = if webdav_client::is_local_address(&cfg.webdav_url) {
                            1_500
                        } else {
                            5_000
                        };
                        tokio::select! {
                            biased;
                            _ = cancel_wait.notified() => {}
                            item = push_rx.recv() => {
                                if let Some(text_opt) = item {
                                    let cfg2 = SyncConfig::load(&paths::sync_config_file());
                                    if let Some(_lock) = SyncLock::acquire_blocking("clipboard.lock", 5_000) {
                                        if let Err(e) = self.push(text_opt, Some(&cfg2), out).await {
                                            out(&format!("剪贴板推送失败：{}", e));
                                        }
                                    }
                                } else {
                                    running.store(false, Ordering::SeqCst);
                                }
                            }
                            _ = tokio::time::sleep(Duration::from_millis(interval_ms)) => {}
                        }
                    }
                    pull_res
                }
                SyncMode::None => Ok(()),
            };

            if let Err(e) = res {
                if !running.load(Ordering::SeqCst) {
                    break;
                }
                out(&format!("剪贴板同步暂不可用：{}", e));
                tokio::select! {
                    biased;
                    _ = cancel_wait.notified() => {}
                    item = push_rx.recv() => {
                        if let Some(text_opt) = item {
                            let cfg2 = SyncConfig::load(&paths::sync_config_file());
                            if let Some(_lock) = SyncLock::acquire_blocking("clipboard.lock", 5_000) {
                                if let Err(pe) = self.push(text_opt, Some(&cfg2), out).await {
                                    out(&format!("剪贴板推送失败：{}", pe));
                                }
                            }
                        } else {
                            break;
                        }
                    }
                    _ = tokio::time::sleep(Duration::from_millis(backoff_ms)) => {}
                }
                backoff_ms = (backoff_ms * 2).min(30_000);
            }
        }

        running.store(false, Ordering::SeqCst);
        cancel_wait.notify_waiters();
        if let Some(h) = stdin_handle {
            // Do not block forever if stdin is still open
            let _ = std::thread::spawn(move || {
                let _ = h.join();
            });
        }
        Ok(0)
    }

    fn apply_pulled_state(
        &mut self,
        cfg: &SyncConfig,
        remote: Option<SyncClipboardState>,
        new_etag: Option<String>,
        out: &mut dyn FnMut(&str),
    ) -> Result<()> {
        let mut text_to_write: Option<String> = None;
        let mut from_device = String::new();
        let mut from_device_id = String::new();

        let mut state = self.load_state();
        let target = cfg.target_key();
        if state.target_key != target {
            self.reset_remote_cache(&mut state, &target);
        }
        if let Some(etag) = new_etag {
            if etag != state.etag {
                state.etag = etag;
            }
        }
        if let Some(remote_state) = remote {
            let _ = self.save_remote_state(&remote_state);
            let deleted_map: HashMap<&str, i64> = remote_state
                .deleted
                .iter()
                .map(|d| (d.key_hash.as_str(), d.deleted_at))
                .collect();
            let item = remote_state
                .entries
                .iter()
                .filter(|e| !e.device.trim().is_empty() && e.device != state.device_id)
                .filter(|e| {
                    let kh = clipboard_sync::key_hash(&e.text);
                    deleted_map
                        .get(kh.as_str())
                        .map(|&del_at| e.time > del_at)
                        .unwrap_or(true)
                })
                .max_by_key(|e| e.time)
                .cloned();
            if let Some(it) = item {
                if !it.text.is_empty()
                    && clipboard_sync::utf16_len(&it.text) <= clipboard_sync::MAX_TEXT_CHARS
                {
                    let hash = clipboard_sync::key_hash(&it.text);
                    let newer = hash != state.last_cloud_hash || it.time > state.last_cloud_time;
                    if newer {
                        let disp = it.display_device();
                        state.last_cloud_hash = hash.clone();
                        state.last_cloud_time = it.time;
                        if !disp.is_empty() {
                            state.last_cloud_device = disp.clone();
                        }
                        if hash != state.last_clipboard_hash {
                            state.last_clipboard_hash = hash;
                            let mut local = self.load_local_entries();
                            local.push(it.clone());
                            let merged = clipboard_sync::merge(
                                &local,
                                &remote_state.deleted,
                                Some(&remote_state),
                                sync_shards::now_millis(),
                            );
                            let _ = self.save_local_entries(&merged.entries);
                            text_to_write = Some(it.text);
                            from_device = disp;
                            from_device_id = it.device;
                        }
                    }
                }
            }
        }
        self.save_state(&state)?;

        if let Some(text) = text_to_write {
            let entry_time = if state.last_cloud_time > 0 {
                state.last_cloud_time
            } else {
                sync_shards::now_millis()
            };
            let _ = record_cloud_history_entry(&text, &from_device, &from_device_id, entry_time);
            clipboard_platform::write_system_clipboard(&text)?;
            out(&format!("已写入系统剪贴板（来自 {}）", from_device));
        }
        Ok(())
    }

    fn cloud_client(&mut self, cfg: &SyncConfig) -> Result<CloudClient> {
        let key = format!("{}|{}", cfg.cloud_url, cfg.timeout_seconds);
        if self.cached_cloud_key == key {
            if let Some(c) = &self.cached_cloud_client {
                return Ok(c.clone());
            }
        }
        let client = CloudClient::new(&cfg.cloud_url, cfg.timeout_seconds)?;
        self.cached_cloud_key = key;
        self.cached_cloud_client = Some(client.clone());
        Ok(client)
    }

    fn webdav_client(&mut self, cfg: &SyncConfig) -> Result<WebDavClient> {
        let pw = cfg.password();
        let key = format!(
            "{}|{}|{}|{}|{}",
            cfg.webdav_url, cfg.webdav_user, pw, cfg.webdav_path, cfg.timeout_seconds
        );
        if self.cached_dav_key == key {
            if let Some(c) = &self.cached_dav_client {
                return Ok(c.clone());
            }
        }
        let client = WebDavClient::new(
            &cfg.webdav_url,
            &cfg.webdav_user,
            &pw,
            &cfg.webdav_path,
            cfg.timeout_seconds,
        )?;
        self.cached_dav_key = key;
        self.cached_dav_client = Some(client.clone());
        Ok(client)
    }

    async fn pull_webdav(
        &mut self,
        cfg: &SyncConfig,
        known_etag: Option<&str>,
    ) -> Result<(Option<SyncClipboardState>, Option<String>)> {
        let client = self.webdav_client(cfg)?;
        match client
            .get_if_changed(clipboard_sync::FILE_NAME, known_etag)
            .await?
        {
            DavConditionalGet::NotModified | DavConditionalGet::NotFound => {
                Ok((None, known_etag.map(|s| s.to_string())))
            }
            DavConditionalGet::Hit { bytes, etag } => {
                let tag = if etag.trim().is_empty() {
                    format!("sha256:{}", crypto::sha256_hex(&bytes))
                } else {
                    etag
                };
                if Some(tag.as_str()) == known_etag {
                    return Ok((None, Some(tag)));
                }
                let decoded = clipboard_sync::decode(&bytes).ok();
                Ok((decoded, Some(tag)))
            }
        }
    }

    async fn pull_cloud(
        &mut self,
        cfg: &SyncConfig,
        known_etag: Option<&str>,
    ) -> Result<(Option<SyncClipboardState>, Option<String>)> {
        let client = self.cloud_client(cfg)?;
        let (keys, token) = self.ensure_cloud_auth(cfg, &client, false).await?;
        let dl = match client
            .download_if_changed(&token, clipboard_sync::CLOUD_ID, known_etag)
            .await
        {
            Ok(d) => d,
            Err(e) if e.http_code() == Some(401) => {
                let (fk, ft) = self.ensure_cloud_auth(cfg, &client, true).await?;
                let d2 = client
                    .download_if_changed(&ft, clipboard_sync::CLOUD_ID, known_etag)
                    .await?;
                return decode_cloud_download(&fk, d2);
            }
            Err(e) => return Err(e),
        };
        decode_cloud_download(&keys, dl)
    }

    async fn wait_cloud(
        &mut self,
        cfg: &SyncConfig,
        known_etag: Option<&str>,
        timeout_seconds: i32,
        cancel: Arc<Notify>,
    ) -> Result<(Option<SyncClipboardState>, Option<String>)> {
        let client = self.cloud_client(cfg)?;
        let (keys, token) = self.ensure_cloud_auth(cfg, &client, false).await?;
        let dl = match client
            .wait_clipboard(&token, known_etag, timeout_seconds, cancel.clone())
            .await
        {
            Ok(d) => d,
            Err(e) if e.http_code() == Some(401) => {
                let (fk, ft) = self.ensure_cloud_auth(cfg, &client, true).await?;
                let d2 = client
                    .wait_clipboard(&ft, known_etag, timeout_seconds, cancel)
                    .await?;
                return decode_cloud_download(&fk, d2);
            }
            Err(e) => return Err(e),
        };
        decode_cloud_download(&keys, dl)
    }

    async fn upload_cloud(&mut self, cfg: &SyncConfig, encoded: &[u8]) -> Result<String> {
        let client = self.cloud_client(cfg)?;
        let (keys, token) = self.ensure_cloud_auth(cfg, &client, false).await?;
        let encrypted = crypto::encrypt_data(
            &keys.encryption_key,
            encoded,
            clipboard_sync::CLOUD_ID.as_bytes(),
        )?;
        let encrypted_name = crypto::encrypt_text(&keys.encryption_key, "剪贴板同步")?;
        match client
            .upload(
                &token,
                clipboard_sync::CLOUD_ID,
                clipboard_sync::CLOUD_SLOT,
                &encrypted_name,
                &encrypted,
            )
            .await
        {
            Ok(()) => {}
            Err(e) if e.http_code() == Some(401) => {
                let (_, fresh_token) = self.ensure_cloud_auth(cfg, &client, true).await?;
                client
                    .upload(
                        &fresh_token,
                        clipboard_sync::CLOUD_ID,
                        clipboard_sync::CLOUD_SLOT,
                        &encrypted_name,
                        &encrypted,
                    )
                    .await?;
            }
            Err(e) => return Err(e),
        }
        Ok(crypto::sha256_hex(&encrypted))
    }

    async fn ensure_cloud_auth(
        &mut self,
        cfg: &SyncConfig,
        client: &CloudClient,
        force_relogin: bool,
    ) -> Result<(SyncKeys, String)> {
        let target = cfg.target_key();
        let snapshot = self.load_state();
        let password = cfg.password();
        let mut registered_token: Option<String> = None;

        let salt_text = if snapshot.token_target == target && !snapshot.salt.trim().is_empty() {
            snapshot.salt.clone()
        } else {
            match client.prelogin(&cfg.cloud_user).await? {
                Some(s) => s,
                None => {
                    let fresh_salt = crypto::new_salt();
                    let fresh_keys = crypto::derive_keys(&password, &fresh_salt)?;
                    let salt_b64 = STANDARD.encode(fresh_salt);
                    let tok = client
                        .register(&cfg.cloud_user, &salt_b64, &fresh_keys.auth_key)
                        .await?;
                    registered_token = Some(tok);
                    salt_b64
                }
            }
        };

        let pass_hash = crypto::sha256_hex(password.as_bytes());
        let keys = match &self.cached_keys {
            Some(c)
                if c.target == target && c.salt == salt_text && c.password_hash == pass_hash =>
            {
                c.keys.clone()
            }
            _ => {
                let salt_bytes = STANDARD
                    .decode(salt_text.as_bytes())
                    .map_err(|_| SyncError::msg("账号派生盐损坏"))?;
                let k = crypto::derive_keys(&password, &salt_bytes)?;
                self.cached_keys = Some(CachedKeys {
                    target: target.clone(),
                    salt: salt_text.clone(),
                    password_hash: pass_hash,
                    keys: k.clone(),
                });
                k
            }
        };

        if registered_token.is_none()
            && !force_relogin
            && snapshot.token_target == target
            && !snapshot.token.trim().is_empty()
        {
            if snapshot.salt != salt_text {
                let mut fresh = self.load_state();
                fresh.token_target = target;
                fresh.salt = salt_text;
                let _ = self.save_state(&fresh);
            }
            return Ok((keys, snapshot.token));
        }

        let token = match registered_token {
            Some(t) => t,
            None => client.login(&cfg.cloud_user, &keys.auth_key).await?,
        };
        let mut fresh = self.load_state();
        fresh.token_target = target;
        fresh.token = token.clone();
        fresh.salt = salt_text;
        let _ = self.save_state(&fresh);
        Ok((keys, token))
    }

    fn reset_remote_cache(&self, state: &mut LocalState, new_target: &str) {
        state.target_key = new_target.to_string();
        state.etag.clear();
        state.last_cloud_hash.clear();
        state.last_cloud_time = 0;
        state.last_cloud_device.clear();
        let _ = fs::remove_file(&self.remote_file);
    }

    fn load_state(&self) -> LocalState {
        let mut state = LocalState::default();
        if self.state_file.is_file() {
            let values = read_kv_file(&self.state_file);
            state.device_id = values.get("device_id").cloned().unwrap_or_default();
            state.target_key = values.get("target_key").cloned().unwrap_or_default();
            state.etag = values.get("etag").cloned().unwrap_or_default();
            state.last_clipboard_hash = values
                .get("last_clipboard_hash")
                .cloned()
                .unwrap_or_default();
            state.last_cloud_hash = values.get("last_cloud_hash").cloned().unwrap_or_default();
            state.last_cloud_time = values
                .get("last_cloud_time")
                .and_then(|s| s.trim().parse::<i64>().ok())
                .unwrap_or(0);
            state.last_cloud_device = values.get("last_cloud_device").cloned().unwrap_or_default();
            state.token_target = values.get("token_target").cloned().unwrap_or_default();
            state.token = values.get("token").cloned().unwrap_or_default();
            state.salt = values.get("salt").cloned().unwrap_or_default();
        }
        if state.device_id.trim().is_empty() {
            state.device_id = paths::persistent_device_id();
            let _ = self.save_state(&state);
        } else {
            let id_file = paths::device_id_file();
            let has_shared = fs::read_to_string(&id_file)
                .map(|s| !paths::sanitize_device_id(&s).is_empty())
                .unwrap_or(false);
            if !has_shared {
                let clean = paths::sanitize_device_id(&state.device_id);
                if !clean.is_empty() {
                    let _ = paths::write_text(&id_file, &format!("{clean}\n"), false);
                }
            }
        }
        state
    }

    fn save_state(&self, state: &LocalState) -> Result<()> {
        let text = format!(
            "device_id={}\ntarget_key={}\netag={}\nlast_clipboard_hash={}\nlast_cloud_hash={}\nlast_cloud_time={}\nlast_cloud_device={}\ntoken_target={}\ntoken={}\nsalt={}\n",
            state.device_id,
            state.target_key,
            state.etag,
            state.last_clipboard_hash,
            state.last_cloud_hash,
            state.last_cloud_time,
            state.last_cloud_device.replace('\n', " "),
            state.token_target,
            state.token,
            state.salt
        );
        paths::write_text(&self.state_file, &text, true)?;
        Ok(())
    }

    fn load_local_entries(&self) -> Vec<SyncClipboardEntry> {
        if !self.local_file.is_file() {
            return Vec::new();
        }
        fs::read(&self.local_file)
            .ok()
            .and_then(|b| clipboard_sync::decode(&b).ok())
            .map(|s| s.entries)
            .unwrap_or_default()
    }

    fn save_local_entries(&self, entries: &[SyncClipboardEntry]) -> Result<()> {
        let state = SyncClipboardState {
            entries: entries
                .iter()
                .take(clipboard_sync::MAX_ENTRIES)
                .cloned()
                .collect(),
            deleted: Vec::new(),
        };
        let encoded = clipboard_sync::encode(&state)?;
        paths::write_bytes_atomic(&self.local_file, &encoded, true)?;
        Ok(())
    }

    fn load_remote_state(&self) -> Option<SyncClipboardState> {
        if !self.remote_file.is_file() {
            return None;
        }
        let bytes = fs::read(&self.remote_file).ok()?;
        clipboard_sync::decode(&bytes).ok()
    }

    fn save_remote_state(&self, state: &SyncClipboardState) -> Result<()> {
        let encoded = clipboard_sync::encode(state)?;
        paths::write_bytes_atomic(&self.remote_file, &encoded, true)?;
        Ok(())
    }
}

fn is_configured(cfg: &SyncConfig) -> bool {
    match cfg.mode {
        SyncMode::None => false,
        SyncMode::WebDav => {
            !cfg.webdav_url.trim().is_empty()
                && !cfg.webdav_user.trim().is_empty()
                && !cfg.password().trim().is_empty()
        }
        SyncMode::Cloud => !cfg.cloud_user.trim().is_empty() && !cfg.password().trim().is_empty(),
    }
}

fn decode_cloud_download(
    keys: &SyncKeys,
    dl: CloudConditionalDownload,
) -> Result<(Option<SyncClipboardState>, Option<String>)> {
    match dl {
        CloudConditionalDownload::NotModified | CloudConditionalDownload::NotFound => {
            Ok((None, None))
        }
        CloudConditionalDownload::Hit { bytes, sha256 } => {
            let plain = crypto::decrypt_data(
                &keys.encryption_key,
                &bytes,
                clipboard_sync::CLOUD_ID.as_bytes(),
            )
            .map_err(|_| SyncError::msg("云端剪贴板包解密失败或密码不对"))?;
            let state = clipboard_sync::decode(&plain)?;
            let sha = if sha256.trim().is_empty() {
                crypto::sha256_hex(&bytes)
            } else {
                sha256
            };
            Ok((Some(state), Some(sha)))
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct DesktopHistoryEntry {
    text: String,
    #[serde(default = "default_mime")]
    mime: String,
    #[serde(default)]
    time: i64,
    #[serde(default)]
    from_cloud: bool,
    #[serde(default)]
    device: String,
    #[serde(default)]
    device_id: String,
}

fn default_mime() -> String {
    "text/plain".to_string()
}

fn read_history_settings() -> (bool, usize) {
    let settings = read_kv_file(&paths::config_dir().join("settings.conf"));
    let enabled = settings
        .get("clipboard_history_enabled")
        .map(|s| !matches!(s.trim().to_ascii_lowercase().as_str(), "false" | "0" | "no" | "off"))
        .unwrap_or(true);
    let limit = settings
        .get("clipboard_history_limit")
        .and_then(|s| s.trim().parse::<usize>().ok())
        .map(|v| v.clamp(20, 1000))
        .unwrap_or(100);
    (enabled, limit)
}

fn record_cloud_history_entry(
    text: &str,
    from_device: &str,
    device_id: &str,
    time_ms: i64,
) -> Result<()> {
    if text.is_empty() || clipboard_sync::utf16_len(text) > clipboard_sync::MAX_TEXT_CHARS {
        return Ok(());
    }
    let (enabled, limit) = read_history_settings();
    if !enabled {
        return Ok(());
    }
    let path = paths::clipboard_history_file();
    let mut entries: Vec<DesktopHistoryEntry> = fs::read_to_string(&path)
        .ok()
        .and_then(|raw| serde_json::from_str(&raw).ok())
        .unwrap_or_default();
    entries.retain(|e| e.text != text);
    entries.insert(
        0,
        DesktopHistoryEntry {
            text: text.to_string(),
            mime: "text/plain".to_string(),
            time: time_ms,
            from_cloud: true,
            device: from_device.to_string(),
            device_id: device_id.to_string(),
        },
    );
    if entries.len() > limit {
        entries.truncate(limit);
    }
    let serialized = serde_json::to_string_pretty(&entries)
        .map_err(|e| SyncError::msg(format!("序列化剪贴板历史失败: {}", e)))?;
    paths::write_text(&path, &serialized, true)?;
    Ok(())
}
