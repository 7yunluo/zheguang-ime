// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::{HashMap, HashSet};
use std::fs;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;

use crate::cloud_client::CloudClient;
use crate::config::{SyncConfig, SyncMode, SyncStateStore};
use crate::crypto::{self, SyncKeys};
use crate::error::{Result, SyncError};
use crate::paths;
use crate::personal_intel::{self, PersonalIntelRepository};
use crate::rime_bridge;
use crate::sync_bundle::SyncSnapshot;
use crate::sync_shards::{self, AutoReadResult, ReconcilePlan, SyncManifest, SyncMeta};
use crate::typing_stats::{TypingStats, TypingStatsRepository};
use crate::user_dict_repo::UserDictRepository;
use crate::user_words::UserWordEntry;
use crate::webdav_client::WebDavClient;

const AUTO_ID: &str = "auto";
const AUTO_FILE: &str = "auto.zgsync";
const AUTO_AAD: &[u8] = b"auto";

struct CachedKeys {
    target: String,
    salt: String,
    password_hash: String,
    keys: SyncKeys,
}

struct CloudSession {
    client: CloudClient,
    token: String,
    keys: SyncKeys,
}

pub struct SyncService<'a> {
    config: SyncConfig,
    repo: &'a UserDictRepository,
    stats_repo: &'a TypingStatsRepository,
    state: &'a mut SyncStateStore,
    deploy: bool,
    cached_keys: Option<CachedKeys>,
}

impl<'a> SyncService<'a> {
    pub fn new(
        config: SyncConfig,
        repo: &'a UserDictRepository,
        stats_repo: &'a TypingStatsRepository,
        state: &'a mut SyncStateStore,
        deploy: bool,
    ) -> Self {
        Self {
            config,
            repo,
            stats_repo,
            state,
            deploy,
            cached_keys: None,
        }
    }

    pub async fn run(&mut self, out: &mut dyn FnMut(&str)) -> Result<i32> {
        if self.config.mode == SyncMode::None {
            out(&format!(
                "同步模式是 none，先在 {} 里配好 webdav 或 cloud",
                paths::sync_config_file().display()
            ));
            return Ok(1);
        }
        let target = self.config.target_key();
        if self.state.base_target != target {
            clear_base();
            self.state.reset(&target)?;
            out(&format!("远端换成 {}，旧基线已清空", target));
        }

        out("同步前先收 rime 自己学的词");
        let imported = rime_bridge::import_from_rime(self.repo, out)?;

        // Ensure all historical stats tagged with this machine's device_id reflect its latest name
        // before computing the manifest, so renames always propagate cleanly across devices.
        let _ = self
            .stats_repo
            .sync_own_device_name(&paths::persistent_device_id(), &paths::device_name());

        let intel_repo = PersonalIntelRepository::new(
            paths::user_dict_root(),
            paths::data_dir(),
            paths::config_dir(),
        );
        let mut local_manifest = self.repo.sync_manifest(self.meta());
        local_manifest.stats_months = self.stats_repo.sync_stats_manifest();
        intel_repo.populate_manifest_hashes(&mut local_manifest);
        let base_manifest = load_base_manifest(out);

        let (plan, next_remote_hash, remote_device) = match self.config.mode {
            SyncMode::WebDav => {
                let (plan, remote_dev) = self
                    .sync_webdav(&intel_repo, base_manifest.as_ref(), &local_manifest, out)
                    .await?;
                (plan, String::new(), remote_dev)
            }
            SyncMode::Cloud => {
                self.sync_cloud(&intel_repo, base_manifest.as_ref(), &local_manifest, out)
                    .await?
            }
            SyncMode::None => return Ok(1),
        };

        let uploaded = plan.need_manifest_upload;
        let restored_words = plan.local_delta.new_base.is_some()
            || plan.local_delta.new_learned.is_some()
            || plan.local_delta.dictionaries_changed;
        let restored = plan.local_delta.has_changes();

        if restored_words {
            self.repo.apply_sync_delta(&plan.local_delta)?;
        }
        for (month, days) in &plan.local_delta.updated_stats_months {
            self.stats_repo.apply_month(month, days)?;
        }
        let quick_phrases_changed = intel_repo.apply_sync_delta(&plan.local_delta)?;
        apply_base_delta(&plan)?;

        let self_device = paths::device_name();
        let source_device = if restored && !remote_device.trim().is_empty() {
            remote_device.trim().to_string()
        } else if !uploaded && !remote_device.trim().is_empty() {
            remote_device.trim().to_string()
        } else {
            self_device
        };
        let from_suffix = if source_device.is_empty() {
            String::new()
        } else {
            format!("（来自 {}）", source_device)
        };
        let summary = if uploaded && restored {
            format!("已合并本机与远端的词库和统计{}", from_suffix)
        } else if uploaded {
            format!("已把变更分片推送到远端{}", from_suffix)
        } else if restored {
            format!("已从远端拉取变更分片{}", from_suffix)
        } else {
            format!("已是最新{}", from_suffix)
        };
        self.state.record(
            &target,
            sync_shards::now_millis(),
            &summary,
            &next_remote_hash,
            &source_device,
        )?;
        out(&format!(
            "分片：下载 {} 份、上传 {} 份、未变跳过 {} 份",
            plan.downloaded_shards, plan.uploaded_shards, plan.skipped_shards
        ));
        out(&summary);

        if imported > 0 || restored_words || quick_phrases_changed || !rime_tables_exist() {
            if quick_phrases_changed {
                let qp_file = paths::quick_phrases_file();
                if qp_file.is_file() {
                    let _ = crate::cli::quick_phrase(
                        &[qp_file.to_string_lossy().into_owned()],
                        out,
                    );
                }
            }
            out("同步后重写 rime 表");
            rime_bridge::export(self.repo, out)?;
            if self.deploy {
                rime_bridge::deploy(&self.config.cli_path, out);
            } else {
                out("词表已写好，部署交给输入法自己");
            }
        } else {
            out("本机词库没有变化，跳过重写 rime 表");
        }
        Ok(0)
    }

    async fn sync_webdav(
        &self,
        intel_repo: &PersonalIntelRepository,
        base_manifest: Option<&SyncManifest>,
        local_manifest: &SyncManifest,
        out: &mut dyn FnMut(&str),
    ) -> Result<(ReconcilePlan, String)> {
        let client = WebDavClient::new(
            &self.config.webdav_url,
            &self.config.webdav_user,
            &self.config.password(),
            &self.config.webdav_path,
            self.config.timeout_seconds,
        )?;
        client.ensure_root().await?;
        let listing = client.list("").await?;
        out(&format!(
            "WebDAV 目录 {} 可访问，列到 {} 项",
            self.config.webdav_path.trim_matches('/'),
            listing.len()
        ));
        let suffix = format!(".{}", sync_shards::SHARD_EXTENSION);
        let existing_shards: HashSet<String> = listing
            .iter()
            .filter(|e| !e.directory && e.name.ends_with(&suffix))
            .map(|e| e.name[..e.name.len() - suffix.len()].to_string())
            .collect();
        let remote_auto = match client.get(AUTO_FILE).await? {
            Some(bytes) => Some(
                sync_shards::read_auto(&bytes)
                    .map_err(|_| SyncError::msg("WebDAV 上的自动同步包损坏"))?,
            ),
            None => None,
        };
        let remote_device = remote_auto
            .as_ref()
            .map(|r| r.manifest().meta.device.clone())
            .unwrap_or_default();

        let rt = tokio::runtime::Handle::current();
        let plan = sync_shards::reconcile_with_intel(
            base_manifest,
            local_manifest,
            remote_auto.as_ref(),
            self.meta(),
            Some(&existing_shards),
            load_base_shard,
            |shard_id| self.repo.read_sync_shard(shard_id),
            |shard_id| {
                let fname = sync_shards::shard_file_name(shard_id);
                let raw_opt = tokio::task::block_in_place(|| rt.block_on(client.get(&fname)))?;
                match raw_opt {
                    Some(raw) => Ok(Some(
                        sync_shards::decode_shard(&raw)
                            .map_err(|_| SyncError::msg(format!("WebDAV 上的词库分片损坏：{}", shard_id)))?,
                    )),
                    None => Ok(None),
                }
            },
            load_base_stats_shard,
            |month| self.stats_repo.read_month(month),
            |shard_id| {
                let fname = sync_shards::shard_file_name(shard_id);
                let raw_opt = tokio::task::block_in_place(|| rt.block_on(client.get(&fname)))?;
                match raw_opt {
                    Some(raw) => Ok(Some(sync_shards::decode_stats_shard(&raw).map_err(|_| {
                        SyncError::msg(format!("WebDAV 上的输入统计分片损坏：{}", shard_id))
                    })?)),
                    None => Ok(None),
                }
            },
            load_base_intel_shard,
            |shard_id| intel_repo.read_sync_shard_text(shard_id),
            |shard_id| {
                let fname = sync_shards::shard_file_name(shard_id);
                let raw_opt = tokio::task::block_in_place(|| rt.block_on(client.get(&fname)))?;
                match raw_opt {
                    Some(raw) => Ok(Some(personal_intel::decode_intel_shard(shard_id, &raw).map_err(|_| {
                        SyncError::msg(format!("WebDAV 上的个人智能分片损坏：{}", shard_id))
                    })?)),
                    None => Ok(None),
                }
            },
        )?;

        if plan.need_manifest_upload {
            for (shard_id, entries) in &plan.shards_to_upload {
                let encoded = sync_shards::encode_canonical_shard(entries)?;
                client
                    .put(&sync_shards::shard_file_name(shard_id), &encoded)
                    .await?;
            }
            for (shard_id, days) in &plan.stats_shards_to_upload {
                let encoded = sync_shards::encode_stats_shard(days)?;
                client
                    .put(&sync_shards::shard_file_name(shard_id), &encoded)
                    .await?;
            }
            for (shard_id, text) in &plan.intel_shards_to_upload {
                let encoded = personal_intel::encode_intel_shard(text)?;
                client
                    .put(&sync_shards::shard_file_name(shard_id), &encoded)
                    .await?;
            }
            let manifest_bytes = sync_shards::encode_manifest(&plan.merged_manifest)?;
            client.put(AUTO_FILE, &manifest_bytes).await?;
            for shard_id in &plan.remote_shards_to_delete {
                let _ = client.delete(&sync_shards::shard_file_name(shard_id)).await;
            }
        }
        Ok((plan, remote_device))
    }

    async fn sync_cloud(
        &mut self,
        intel_repo: &PersonalIntelRepository,
        base_manifest: Option<&SyncManifest>,
        local_manifest: &SyncManifest,
        out: &mut dyn FnMut(&str),
    ) -> Result<(ReconcilePlan, String, String)> {
        let mut session = self.cloud_session(false, out).await?;
        let metas = match session.client.list(&session.token).await {
            Ok(m) => m,
            Err(e) if e.http_code() == Some(401) => {
                session = self.cloud_session(true, out).await?;
                session.client.list(&session.token).await?
            }
            Err(e) => return Err(e),
        };
        let existing_ids: HashSet<String> = metas.iter().map(|m| m.id.clone()).collect();
        let auto = metas.iter().find(|m| m.id == AUTO_ID).cloned();

        let remote_auto = match (&auto, base_manifest) {
            (None, _) => None,
            (Some(a), Some(bm))
                if !a.sha256.is_empty()
                    && self.state.last_remote_hash == format!("{}|{}", bm.fingerprint(), a.sha256)
                    && sync_shards::active_shard_ids(bm)
                        .iter()
                        .all(|id| existing_ids.contains(id)) =>
            {
                Some(AutoReadResult::Sharded(bm.clone()))
            }
            (Some(a), _) => {
                let encrypted = match session.client.download(&session.token, &a.id).await {
                    Ok(b) => b,
                    Err(e) if e.http_code() == Some(401) => {
                        session = self.cloud_session(true, out).await?;
                        session.client.download(&session.token, &a.id).await?
                    }
                    Err(e) => return Err(e),
                };
                let plain = crypto::decrypt_data(&session.keys.encryption_key, &encrypted, AUTO_AAD)
                    .map_err(|_| SyncError::msg("云端自动同步包损坏或密码不对"))?;
                let parsed = sync_shards::read_auto(&plain)
                    .map_err(|_| SyncError::msg("云端自动同步包损坏或密码不对"))?;
                Some(parsed)
            }
        };
        let remote_device = remote_auto
            .as_ref()
            .map(|r| r.manifest().meta.device.clone())
            .unwrap_or_default();

        let rt = tokio::runtime::Handle::current();
        let client_clone = session.client.clone();
        let token_clone = session.token.clone();
        let enc_key = session.keys.encryption_key;

        let plan = sync_shards::reconcile_with_intel(
            base_manifest,
            local_manifest,
            remote_auto.as_ref(),
            self.meta(),
            Some(&existing_ids),
            load_base_shard,
            |shard_id| self.repo.read_sync_shard(shard_id),
            |shard_id| {
                let raw_opt = tokio::task::block_in_place(|| {
                    rt.block_on(client_clone.download_or_null(&token_clone, shard_id))
                })?;
                match raw_opt {
                    Some(enc) => {
                        let plain = crypto::decrypt_data(&enc_key, &enc, shard_id.as_bytes())
                            .map_err(|_| SyncError::msg(format!("云端词库分片解密失败：{}", shard_id)))?;
                        let entries = sync_shards::decode_shard(&plain)
                            .map_err(|_| SyncError::msg(format!("云端词库分片损坏：{}", shard_id)))?;
                        Ok(Some(entries))
                    }
                    None => Ok(None),
                }
            },
            load_base_stats_shard,
            |month| self.stats_repo.read_month(month),
            |shard_id| {
                let raw_opt = tokio::task::block_in_place(|| {
                    rt.block_on(client_clone.download_or_null(&token_clone, shard_id))
                })?;
                match raw_opt {
                    Some(enc) => {
                        let plain = crypto::decrypt_data(&enc_key, &enc, shard_id.as_bytes())
                            .map_err(|_| {
                                SyncError::msg(format!("云端输入统计分片解密失败：{}", shard_id))
                            })?;
                        let days = sync_shards::decode_stats_shard(&plain).map_err(|_| {
                            SyncError::msg(format!("云端输入统计分片损坏：{}", shard_id))
                        })?;
                        Ok(Some(days))
                    }
                    None => Ok(None),
                }
            },
            load_base_intel_shard,
            |shard_id| intel_repo.read_sync_shard_text(shard_id),
            |shard_id| {
                let raw_opt = tokio::task::block_in_place(|| {
                    rt.block_on(client_clone.download_or_null(&token_clone, shard_id))
                })?;
                match raw_opt {
                    Some(enc) => {
                        let plain = crypto::decrypt_data(&enc_key, &enc, shard_id.as_bytes())
                            .map_err(|_| {
                                SyncError::msg(format!("云端个人智能分片解密失败：{}", shard_id))
                            })?;
                        let text = personal_intel::decode_intel_shard(shard_id, &plain).map_err(|_| {
                            SyncError::msg(format!("云端个人智能分片损坏：{}", shard_id))
                        })?;
                        Ok(Some(text))
                    }
                    None => Ok(None),
                }
            },
        )?;

        let mut remote_hash = match &auto {
            Some(a) if !a.sha256.is_empty() => format!("{}|{}", plan.merged_hash, a.sha256),
            _ => plan.merged_hash.clone(),
        };

        if plan.need_manifest_upload {
            let uploaded_sha = match self.upload_plan_cloud(&session, &plan).await {
                Ok(sha) => sha,
                Err(e) if e.http_code() == Some(401) => {
                    session = self.cloud_session(true, out).await?;
                    self.upload_plan_cloud(&session, &plan).await?
                }
                Err(e) => return Err(e),
            };
            remote_hash = format!("{}|{}", plan.merged_hash, uploaded_sha);
        }

        Ok((plan, remote_hash, remote_device))
    }

    async fn upload_plan_cloud(
        &self,
        session: &CloudSession,
        plan: &ReconcilePlan,
    ) -> Result<String> {
        let shard_name = crypto::encrypt_text(&session.keys.encryption_key, "桌面端自动同步分片")?;
        for (shard_id, entries) in &plan.shards_to_upload {
            let bytes = sync_shards::encode_canonical_shard(entries)?;
            let enc = crypto::encrypt_data(&session.keys.encryption_key, &bytes, shard_id.as_bytes())?;
            session
                .client
                .upload(&session.token, shard_id, AUTO_ID, &shard_name, &enc)
                .await?;
        }
        for (shard_id, days) in &plan.stats_shards_to_upload {
            let bytes = sync_shards::encode_stats_shard(days)?;
            let enc = crypto::encrypt_data(&session.keys.encryption_key, &bytes, shard_id.as_bytes())?;
            session
                .client
                .upload(&session.token, shard_id, AUTO_ID, &shard_name, &enc)
                .await?;
        }
        for (shard_id, text) in &plan.intel_shards_to_upload {
            let bytes = personal_intel::encode_intel_shard(text)?;
            let enc = crypto::encrypt_data(&session.keys.encryption_key, &bytes, shard_id.as_bytes())?;
            session
                .client
                .upload(&session.token, shard_id, AUTO_ID, &shard_name, &enc)
                .await?;
        }
        let manifest_bytes = sync_shards::encode_manifest(&plan.merged_manifest)?;
        let enc_manifest =
            crypto::encrypt_data(&session.keys.encryption_key, &manifest_bytes, AUTO_AAD)?;
        let name = crypto::encrypt_text(&session.keys.encryption_key, "桌面端自动同步")?;
        session
            .client
            .upload(&session.token, AUTO_ID, AUTO_ID, &name, &enc_manifest)
            .await?;
        for shard_id in &plan.remote_shards_to_delete {
            let _ = session.client.delete(&session.token, shard_id).await;
        }
        Ok(crypto::sha256_hex(&enc_manifest))
    }

    async fn cloud_session(
        &mut self,
        force_relogin: bool,
        out: &mut dyn FnMut(&str),
    ) -> Result<CloudSession> {
        let user = self.config.cloud_user.trim().to_string();
        if user.is_empty() {
            return Err(SyncError::msg("sync.conf 里没填 cloud_user"));
        }
        let password = self.config.password();
        if password.is_empty() {
            return Err(SyncError::msg(
                "sync.conf 里没填 cloud_password（也可以设环境变量 ZHEGUANG_SYNC_PASSWORD）",
            ));
        }
        let client = CloudClient::new(&self.config.cloud_url, self.config.timeout_seconds)?;
        let target = self.config.target_key();
        let session_file = paths::cloud_session_file();
        let saved = read_kv_file(&session_file);
        let cached_target = saved.get("target").map(|s| s.as_str()).unwrap_or("");
        let mut salt_text = if cached_target == target {
            saved.get("salt").cloned().unwrap_or_default()
        } else {
            String::new()
        };
        let mut token = if !force_relogin && cached_target == target {
            saved.get("token").cloned().unwrap_or_default()
        } else {
            String::new()
        };
        let mut registered = false;

        if salt_text.trim().is_empty() {
            match client.prelogin(&user).await? {
                Some(s) => salt_text = s,
                None => {
                    let fresh = crypto::new_salt();
                    let keys = crypto::derive_keys(&password, &fresh)?;
                    let salt_b64 = STANDARD.encode(fresh);
                    let fresh_token = client.register(&user, &salt_b64, &keys.auth_key).await?;
                    salt_text = salt_b64;
                    token = fresh_token;
                    registered = true;
                    out(&format!("云端账号 {} 不存在，已注册", user));
                }
            }
        }

        let salt_bytes = STANDARD
            .decode(salt_text.as_bytes())
            .map_err(|_| SyncError::msg("账号派生盐损坏"))?;
        let pass_hash = crypto::sha256_hex(password.as_bytes());
        let keys = match &self.cached_keys {
            Some(c)
                if c.target == target && c.salt == salt_text && c.password_hash == pass_hash =>
            {
                c.keys.clone()
            }
            _ => {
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

        if token.trim().is_empty() {
            token = client.login(&user, &keys.auth_key).await?;
        }

        if registered
            || force_relogin
            || saved.get("target").map(|s| s.as_str()) != Some(target.as_str())
            || saved.get("salt").map(|s| s.as_str()) != Some(salt_text.as_str())
            || saved.get("token").map(|s| s.as_str()) != Some(token.as_str())
        {
            let content = format!("target={}\nsalt={}\ntoken={}\n", target, salt_text, token);
            paths::write_text(&session_file, &content, true)?;
        }

        Ok(CloudSession {
            client,
            token,
            keys,
        })
    }

    fn meta(&self) -> SyncMeta {
        SyncMeta {
            created_at: sync_shards::now_millis(),
            device: paths::device_name(),
            name: "桌面端自动同步".to_string(),
        }
    }
}

fn rime_tables_exist() -> bool {
    let dir = paths::user_dir();
    rime_bridge::exported_table_files()
        .iter()
        .all(|name| dir.join(name).is_file())
}

fn load_base_manifest(out: &mut dyn FnMut(&str)) -> Option<SyncManifest> {
    let file = paths::base_bundle();
    if !file.is_file() {
        return None;
    }
    let Ok(bytes) = fs::read(&file) else {
        out("基线文件读不出来，按没有基线处理");
        return None;
    };
    match sync_shards::read_auto(&bytes) {
        Ok(AutoReadResult::Sharded(m)) => Some(m),
        Ok(AutoReadResult::LegacyFull { contents, manifest }) => {
            let _ = save_legacy_base_as_shards(&contents.snapshot, &manifest);
            Some(manifest)
        }
        Err(_) => {
            out("基线文件读不出来，按没有基线处理");
            None
        }
    }
}

fn load_base_shard(shard_id: &str) -> Option<Vec<UserWordEntry>> {
    let file = paths::shard_file(shard_id);
    if !file.is_file() {
        return None;
    }
    let bytes = fs::read(&file).ok()?;
    sync_shards::decode_shard(&bytes).ok()
}

fn load_base_stats_shard(shard_id: &str) -> Option<Vec<TypingStats>> {
    let file = paths::shard_file(shard_id);
    if !file.is_file() {
        return None;
    }
    let bytes = fs::read(&file).ok()?;
    sync_shards::decode_stats_shard(&bytes).ok()
}

fn load_base_intel_shard(shard_id: &str) -> Option<String> {
    let file = paths::shard_file(shard_id);
    if !file.is_file() {
        return None;
    }
    let bytes = fs::read(&file).ok()?;
    personal_intel::decode_intel_shard(shard_id, &bytes).ok()
}

fn apply_base_delta(plan: &ReconcilePlan) -> Result<()> {
    paths::ensure_dir(&paths::sync_dir())?;
    paths::ensure_dir(&paths::shards_dir())?;
    for shard_id in &plan.base_shards_to_delete {
        let p = paths::shard_file(shard_id);
        if p.exists() {
            let _ = fs::remove_file(p);
        }
    }
    for (shard_id, entries) in &plan.base_shards_to_save {
        let encoded = sync_shards::encode_canonical_shard(entries)?;
        fs::write(paths::shard_file(shard_id), encoded)?;
    }
    for (shard_id, days) in &plan.base_stats_shards_to_save {
        let encoded = sync_shards::encode_stats_shard(days)?;
        fs::write(paths::shard_file(shard_id), encoded)?;
    }
    for (shard_id, text) in &plan.base_intel_shards_to_save {
        let encoded = personal_intel::encode_intel_shard(text)?;
        fs::write(paths::shard_file(shard_id), encoded)?;
    }
    if plan.need_base_manifest_save || !paths::base_bundle().is_file() {
        let encoded = sync_shards::encode_manifest(&plan.merged_manifest)?;
        fs::write(paths::base_bundle(), encoded)?;
    }
    Ok(())
}

fn save_legacy_base_as_shards(snapshot: &SyncSnapshot, manifest: &SyncManifest) -> Result<()> {
    clear_base();
    paths::ensure_dir(&paths::sync_dir())?;
    paths::ensure_dir(&paths::shards_dir())?;
    let canonical = snapshot.canonical();
    if !canonical.base.is_empty() {
        fs::write(
            paths::shard_file(sync_shards::BASE_SHARD_ID),
            sync_shards::encode_canonical_shard(&canonical.base)?,
        )?;
    }
    if !canonical.learned.is_empty() {
        fs::write(
            paths::shard_file(sync_shards::LEARNED_SHARD_ID),
            sync_shards::encode_canonical_shard(&canonical.learned)?,
        )?;
    }
    for dict in &canonical.dictionaries {
        if !dict.entries.is_empty() {
            fs::write(
                paths::shard_file(&sync_shards::dict_shard_id(&dict.id)),
                sync_shards::encode_canonical_shard(&dict.entries)?,
            )?;
        }
    }
    let mut by_month: HashMap<String, Vec<TypingStats>> = HashMap::new();
    for day in &canonical.typing_stats {
        by_month
            .entry(day.date[0..7].to_string())
            .or_default()
            .push(day.clone());
    }
    for (month, days) in &by_month {
        if !days.is_empty() {
            fs::write(
                paths::shard_file(&sync_shards::stats_shard_id(month)),
                sync_shards::encode_stats_shard(days)?,
            )?;
        }
    }
    fs::write(paths::base_bundle(), sync_shards::encode_manifest(manifest)?)?;
    Ok(())
}

fn clear_base() {
    let base = paths::base_bundle();
    if base.exists() {
        let _ = fs::remove_file(base);
    }
    let shards = paths::shards_dir();
    if shards.exists() {
        let _ = fs::remove_dir_all(shards);
    }
}

pub fn read_kv_file(file: &std::path::Path) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let Ok(text) = fs::read_to_string(file) else {
        return map;
    };
    for line in text.lines() {
        if let Some((k, v)) = line.split_once('=') {
            let key = k.trim();
            if !key.is_empty() {
                map.insert(key.to_string(), v.to_string());
            }
        }
    }
    map
}
