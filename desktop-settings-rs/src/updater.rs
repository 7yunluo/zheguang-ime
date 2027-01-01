// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Desktop in-app updater aligned with Android's AppUpdater / UpdateManifest / UpdateSigning.
// Open-source edition queries GitHub Releases (7yunluo/zheguang-ime); private edition can inject
// a custom signed manifest base URL and RSA-2048 public key at build time.

use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use base64::Engine as _;
use rsa::pkcs1v15::{Signature, VerifyingKey};
use rsa::pkcs8::DecodePublicKey;
use rsa::signature::Verifier;
use rsa::RsaPublicKey;
use serde::Deserialize;
use sha2::{Digest, Sha256};

use crate::paths::{read_text_file, write_file_atomically};

/// Installed desktop build metadata injected from version.properties / CMakeLists by `build.rs`.
pub const INSTALLED_VERSION_NAME: &str = env!("ZG_APP_VERSION_NAME");
pub const INSTALLED_VERSION_CODE_STR: &str = env!("ZG_APP_VERSION_CODE");

/// Optional custom manifest server base injected at build time (empty in open-source edition).
#[cfg(target_os = "macos")]
pub const UPDATE_BASE_URL: &str = env!("ZG_UPDATE_MANIFEST_BASE_MAC");
#[cfg(target_os = "linux")]
pub const UPDATE_BASE_URL: &str = env!("ZG_UPDATE_MANIFEST_BASE_LINUX");
#[cfg(not(any(target_os = "macos", target_os = "linux")))]
pub const UPDATE_BASE_URL: &str = env!("ZG_UPDATE_MANIFEST_BASE_WIN");

pub fn current_platform_id() -> &'static str {
    if cfg!(target_os = "macos") {
        "macos"
    } else if cfg!(target_os = "linux") {
        "linux"
    } else {
        "windows"
    }
}

/// Optional RSA-2048 X.509 SubjectPublicKeyInfo public key (empty in open-source edition).
pub const MANIFEST_PUBLIC_KEY_B64: &str = env!("ZG_UPDATE_MANIFEST_PUBKEY");

/// GitHub repository slug for open-source Releases API.
pub const GITHUB_REPO: &str = env!("ZG_GITHUB_REPO");

pub fn uses_manifest_server() -> bool {
    !UPDATE_BASE_URL.trim().is_empty()
}

pub fn github_releases_api_url() -> String {
    format!("https://api.github.com/repos/{GITHUB_REPO}/releases?per_page=10")
}

pub fn github_releases_web_url() -> String {
    format!("https://github.com/{GITHUB_REPO}/releases")
}

/// Auto-check minimum interval: 6 hours (matches Android `AppUpdater.CHECK_INTERVAL_MS`).
pub const CHECK_INTERVAL_MS: i64 = 6 * 60 * 60 * 1000;

/// Maximum manifest size accepted over plain HTTP (matches Android `MAX_MANIFEST_BYTES`).
pub const MAX_MANIFEST_BYTES: usize = 256 * 1024;

/// Maximum release notes length displayed in dialog (matches Android `NOTES_MAX_CHARS`).
pub const NOTES_MAX_CHARS: usize = 2000;

const CONNECT_TIMEOUT_SECS: u64 = 15;
const MANIFEST_READ_TIMEOUT_SECS: u64 = 15;
const DOWNLOAD_READ_TIMEOUT_SECS: u64 = 60;

/// Trailer magic written by `windows/installer/pack_setup.py` and `archive_codec.h`.
#[cfg_attr(any(target_os = "macos", target_os = "linux"), allow(dead_code))]
const INSTALLER_TRAILER_MAGIC: &[u8; 8] = b"ZGSETUP1";

pub fn installed_version_code() -> i32 {
    INSTALLED_VERSION_CODE_STR.trim().parse::<i32>().unwrap_or(1)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UpdateChannel {
    Stable,
    Beta,
}

impl UpdateChannel {
    pub fn from_id(id: &str) -> Self {
        match id.trim() {
            "stable" => Self::Stable,
            _ => Self::Beta,
        }
    }

    pub fn id(self) -> &'static str {
        match self {
            Self::Stable => "stable",
            Self::Beta => "beta",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Stable => "正式版",
            Self::Beta => {
                if uses_manifest_server() {
                    "测试版"
                } else {
                    "预览版"
                }
            }
        }
    }

    pub fn summary(self) -> &'static str {
        match self {
            Self::Stable => "发布正式版本时才更新",
            Self::Beta => {
                if uses_manifest_server() {
                    "当前仅开放测试版通道，抢先体验最新功能与修复"
                } else {
                    "从 GitHub Releases 检查更新（含预发布版本）"
                }
            }
        }
    }

    pub fn manifest_url(self, base_url: &str) -> String {
        let base = ensure_trailing_slash(base_url);
        format!("{base}{}.json", self.id())
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UpdateRelease {
    pub version_name: String,
    pub version_code: i32,
    pub notes: String,
    pub package_name: String,
    pub package_url: String,
    pub size_bytes: u64,
    pub sha256: String,
    pub html_url: String,
    pub from_github: bool,
}

pub fn release_notice_key(rel: &UpdateRelease) -> i32 {
    if rel.version_code > 0 {
        return rel.version_code;
    }
    // Stable positive FNV-1a 31-bit key for GitHub Releases without numeric versionCode.
    let mut hash: u32 = 0x811c_9dc5;
    for b in rel.version_name.as_bytes() {
        hash ^= *b as u32;
        hash = hash.wrapping_mul(0x0100_0193);
    }
    ((hash & 0x7FFF_FFFF) as i32).max(1)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UpdateState {
    Idle,
    Checking,
    UpToDate { latest: Option<String> },
    Available(UpdateRelease),
    Downloading {
        release: UpdateRelease,
        downloaded: u64,
        total: u64,
    },
    Ready {
        release: UpdateRelease,
        file: PathBuf,
    },
    Failed {
        message: String,
        release: Option<UpdateRelease>,
    },
}

impl UpdateState {
    pub fn release(&self) -> Option<&UpdateRelease> {
        match self {
            Self::Available(r)
            | Self::Downloading { release: r, .. }
            | Self::Ready { release: r, .. } => Some(r),
            Self::Failed { release, .. } => release.as_ref(),
            _ => None,
        }
    }

    pub fn kind_str(&self) -> &'static str {
        match self {
            Self::Idle => "idle",
            Self::Checking => "checking",
            Self::UpToDate { .. } => "up_to_date",
            Self::Available(_) => "available",
            Self::Downloading { .. } => "downloading",
            Self::Ready { .. } => "ready",
            Self::Failed { .. } => "failed",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct UpdatePersistState {
    pub last_check_ms: i64,
    pub ignored_version_code: i32,
}

pub fn now_epoch_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub fn load_update_persist_state(path: &Path) -> UpdatePersistState {
    let mut state = UpdatePersistState::default();
    let content = read_text_file(path);
    for raw in content.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            match k.trim() {
                "lastCheckMs" => {
                    if let Ok(ms) = v.trim().parse::<i64>() {
                        state.last_check_ms = ms;
                    }
                }
                "ignoredVersionCode" => {
                    if let Ok(code) = v.trim().parse::<i32>() {
                        state.ignored_version_code = code;
                    }
                }
                _ => {}
            }
        }
    }
    state
}

pub fn save_update_persist_state(path: &Path, state: UpdatePersistState) -> bool {
    let text = format!(
        "lastCheckMs={}\nignoredVersionCode={}\n",
        state.last_check_ms, state.ignored_version_code
    );
    write_file_atomically(path, &text)
}

pub fn is_check_due(last_check_ms: i64, now_ms: i64) -> bool {
    if last_check_ms <= 0 {
        return true;
    }
    let elapsed = now_ms - last_check_ms;
    !(0..CHECK_INTERVAL_MS).contains(&elapsed)
}

pub fn should_prompt_release(release: &UpdateRelease, persist: UpdatePersistState) -> bool {
    release_notice_key(release) != persist.ignored_version_code
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SemVerPrePart {
    Num(u64),
    Text(String),
}

impl Ord for SemVerPrePart {
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        match (self, other) {
            (Self::Num(a), Self::Num(b)) => a.cmp(b),
            (Self::Num(_), Self::Text(_)) => std::cmp::Ordering::Less,
            (Self::Text(_), Self::Num(_)) => std::cmp::Ordering::Greater,
            (Self::Text(a), Self::Text(b)) => a.cmp(b),
        }
    }
}

impl PartialOrd for SemVerPrePart {
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SemVer {
    pub major: u64,
    pub minor: u64,
    pub patch: u64,
    pub pre: Vec<SemVerPrePart>,
}

impl Ord for SemVer {
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        self.major
            .cmp(&other.major)
            .then_with(|| self.minor.cmp(&other.minor))
            .then_with(|| self.patch.cmp(&other.patch))
            .then_with(|| match (self.pre.is_empty(), other.pre.is_empty()) {
                (true, true) => std::cmp::Ordering::Equal,
                (true, false) => std::cmp::Ordering::Greater,
                (false, true) => std::cmp::Ordering::Less,
                (false, false) => self.pre.cmp(&other.pre),
            })
    }
}

impl PartialOrd for SemVer {
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

pub fn parse_semver(raw: &str) -> Option<SemVer> {
    let mut s = raw.trim();
    if let Some((prefix, rest)) = s.split_once('-') {
        if prefix.chars().all(|c| c.is_ascii_alphabetic())
            && rest.chars().next().is_some_and(|c| c == 'v' || c == 'V' || c.is_ascii_digit())
        {
            s = rest;
        }
    }
    s = s.strip_prefix('v').or_else(|| s.strip_prefix('V')).unwrap_or(s);
    let main_and_pre = s.split('+').next().unwrap_or(s);
    let (core_str, pre_str) = match main_and_pre.split_once('-') {
        Some((c, p)) => (c, Some(p)),
        None => (main_and_pre, None),
    };
    let mut nums = core_str.split('.');
    let major = nums.next()?.parse::<u64>().ok()?;
    let minor = nums.next()?.parse::<u64>().ok()?;
    let patch = match nums.next() {
        Some(p) => p.parse::<u64>().ok()?,
        None => 0,
    };
    if nums.next().is_some() {
        return None;
    }
    let pre = match pre_str {
        Some(p) if !p.is_empty() => p
            .split('.')
            .filter(|t| !t.is_empty())
            .map(|t| match t.parse::<u64>() {
                Ok(n) => SemVerPrePart::Num(n),
                Err(_) => SemVerPrePart::Text(t.to_string()),
            })
            .collect(),
        _ => Vec::new(),
    };
    Some(SemVer {
        major,
        minor,
        patch,
        pre,
    })
}

pub fn is_semver_newer(candidate: &str, installed: &str) -> bool {
    let (Some(c), Some(i)) = (parse_semver(candidate), parse_semver(installed)) else {
        return false;
    };
    c > i
}

pub fn is_trusted_github_url(raw: &str) -> bool {
    let trimmed = raw.trim();
    let Some(rest) = trimmed
        .strip_prefix("https://")
        .or_else(|| trimmed.strip_prefix("HTTPS://"))
    else {
        return false;
    };
    let host_port = rest.split('/').next().unwrap_or("");
    let host = host_port.split(':').next().unwrap_or("").to_ascii_lowercase();
    host == "github.com"
        || host == "api.github.com"
        || host.ends_with(".github.com")
        || host.ends_with(".githubusercontent.com")
}

fn ensure_trailing_slash(base: &str) -> String {
    if base.ends_with('/') {
        base.to_string()
    } else {
        format!("{base}/")
    }
}

/// Verify RSA-2048 PKCS#1 v1.5 SHA-256 signature on `signed` UTF-8 bytes using pinned public key.
pub fn verify_manifest_signature(signed: &str, signature_b64: &str) -> bool {
    if MANIFEST_PUBLIC_KEY_B64.trim().is_empty() {
        return false;
    }
    let Ok(pub_der) = base64::engine::general_purpose::STANDARD.decode(MANIFEST_PUBLIC_KEY_B64)
    else {
        return false;
    };
    let Ok(pub_key) = RsaPublicKey::from_public_key_der(&pub_der) else {
        return false;
    };
    let Ok(sig_bytes) = base64::engine::general_purpose::STANDARD.decode(signature_b64.trim())
    else {
        return false;
    };
    let Ok(signature) = Signature::try_from(sig_bytes.as_slice()) else {
        return false;
    };
    let verifying_key = VerifyingKey::<Sha256>::new(pub_key);
    verifying_key.verify(signed.as_bytes(), &signature).is_ok()
}

#[derive(Deserialize)]
struct ManifestEnvelope {
    signed: String,
    sig: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SignedManifestBody {
    schema_version: Option<i32>,
    platform: Option<String>,
    channel: Option<String>,
    version_name: String,
    version_code: i32,
    #[serde(default)]
    notes: String,
    package: Option<PackageEntry>,
}

#[derive(Deserialize)]
struct PackageEntry {
    #[serde(default)]
    name: String,
    url: String,
    size: u64,
    sha256: String,
}

fn is_valid_sha256_hex(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

#[allow(dead_code)]
pub fn parse_manifest(
    text: &str,
    expected_channel: UpdateChannel,
    allowed_base: &str,
) -> Result<UpdateRelease, String> {
    parse_manifest_with_verifier(
        text,
        expected_channel,
        current_platform_id(),
        allowed_base,
        verify_manifest_signature,
    )
}

fn parse_manifest_with_verifier<F>(
    text: &str,
    expected_channel: UpdateChannel,
    expected_platform: &str,
    allowed_base: &str,
    verify_fn: F,
) -> Result<UpdateRelease, String>
where
    F: Fn(&str, &str) -> bool,
{
    let env: ManifestEnvelope =
        serde_json::from_str(text).map_err(|_| "清单格式不对".to_string())?;
    if !verify_fn(&env.signed, &env.sig) {
        return Err("清单签名校验失败".to_string());
    }
    let body: SignedManifestBody =
        serde_json::from_str(&env.signed).map_err(|_| "清单正文格式不对".to_string())?;
    if body.schema_version != Some(1) {
        return Err("不支持的清单版本".to_string());
    }
    if body.platform.as_deref() != Some(expected_platform) {
        return Err("清单平台不匹配".to_string());
    }
    if body.channel.as_deref() != Some(expected_channel.id()) {
        return Err("清单通道不匹配".to_string());
    }
    if body.version_code <= 0 || body.version_name.trim().is_empty() {
        return Err("清单版本号无效".to_string());
    }
    let pkg = body.package.ok_or_else(|| "清单缺少安装包信息".to_string())?;
    let base = ensure_trailing_slash(allowed_base);
    if !pkg.url.starts_with(&base) {
        return Err("安装包地址不在受信任服务器上".to_string());
    }
    if pkg.size == 0 {
        return Err("安装包大小无效".to_string());
    }
    let sha = pkg.sha256.trim().to_ascii_lowercase();
    if !is_valid_sha256_hex(&sha) {
        return Err("安装包校验哈希格式不对".to_string());
    }
    let pkg_name = if pkg.name.trim().is_empty() {
        pkg.url
            .rsplit('/')
            .next()
            .unwrap_or("ZheGuangSetup.exe")
            .to_string()
    } else {
        pkg.name.trim().to_string()
    };
    Ok(UpdateRelease {
        version_name: body.version_name.trim().to_string(),
        version_code: body.version_code,
        notes: body.notes,
        package_name: pkg_name,
        package_url: pkg.url,
        size_bytes: pkg.size,
        sha256: sha,
        html_url: String::new(),
        from_github: false,
    })
}

#[derive(Deserialize)]
struct GitHubReleaseItem {
    #[serde(default)]
    tag_name: String,
    #[serde(default)]
    body: Option<String>,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    #[serde(default)]
    html_url: String,
    #[serde(default)]
    assets: Vec<GitHubAssetItem>,
}

#[derive(Deserialize)]
struct GitHubAssetItem {
    #[serde(default)]
    name: String,
    #[serde(default)]
    browser_download_url: String,
    #[serde(default)]
    size: u64,
    #[serde(default)]
    digest: Option<String>,
}

fn parse_digest_field(digest: Option<&str>) -> Option<String> {
    let raw = digest?.trim();
    let hex = raw
        .strip_prefix("sha256:")
        .or_else(|| raw.strip_prefix("SHA256:"))
        .unwrap_or(raw)
        .to_ascii_lowercase();
    if is_valid_sha256_hex(&hex) {
        Some(hex)
    } else {
        None
    }
}

fn extract_sha256_from_text(text: &str, asset_name: &str) -> Option<String> {
    let lines: Vec<&str> = text
        .lines()
        .map(|l| l.trim())
        .filter(|l| !l.is_empty())
        .collect();
    if lines.len() == 1 {
        let low = lines[0].to_ascii_lowercase();
        if is_valid_sha256_hex(&low) {
            return Some(low);
        }
    }
    let target_base = asset_name.rsplit('/').next().unwrap_or(asset_name);
    let mut single_candidate: Option<String> = None;
    for line in &lines {
        let mut parts = line.split_whitespace();
        let Some(hash_raw) = parts.next() else {
            continue;
        };
        let hash = hash_raw.to_ascii_lowercase();
        if !is_valid_sha256_hex(&hash) {
            continue;
        }
        let Some(file_raw) = parts.next() else {
            continue;
        };
        let file = file_raw
            .trim_start_matches('*')
            .trim_start_matches("./")
            .rsplit('/')
            .next()
            .unwrap_or(file_raw);
        if file.eq_ignore_ascii_case(target_base) {
            return Some(hash);
        }
        if single_candidate.is_none() {
            single_candidate = Some(hash);
        }
    }
    if lines.len() == 1 {
        single_candidate
    } else {
        None
    }
}

fn pick_desktop_asset<'a>(
    assets: &'a [GitHubAssetItem],
    target_platform: &str,
) -> Option<&'a GitHubAssetItem> {
    let mut best: Option<&GitHubAssetItem> = None;
    let mut best_score = i32::MIN;
    let arch = std::env::consts::ARCH;

    for asset in assets {
        if !is_trusted_github_url(&asset.browser_download_url) || asset.size == 0 {
            continue;
        }
        let lower = asset.name.to_ascii_lowercase();
        let mut score = if target_platform == "macos" {
            if lower.ends_with(".dmg") {
                500
            } else if lower.ends_with(".pkg") {
                450
            } else {
                continue;
            }
        } else if target_platform == "linux" {
            if lower.ends_with(".pkg.tar.zst") {
                500
            } else if lower.ends_with(".appimage") {
                450
            } else if lower.ends_with(".deb") || lower.ends_with(".rpm") {
                400
            } else {
                continue;
            }
        } else if lower.ends_with(".exe") {
            if lower.contains("setup") {
                500
            } else {
                400
            }
        } else {
            continue;
        };

        let is_arm = lower.contains("arm64") || lower.contains("aarch64");
        let is_x64 = lower.contains("x86_64") || lower.contains("x64") || lower.contains("amd64");
        if arch == "aarch64" {
            if is_x64 && !lower.contains("universal") {
                continue;
            }
            if is_arm {
                score += 100;
            } else if lower.contains("universal") {
                score += 50;
            }
        } else if arch == "x86_64" {
            if is_arm && !lower.contains("universal") {
                continue;
            }
            if is_x64 {
                score += 100;
            } else if lower.contains("universal") {
                score += 50;
            }
        }

        if score > best_score {
            best_score = score;
            best = Some(asset);
        }
    }
    best
}

fn pick_checksum_asset<'a>(
    assets: &'a [GitHubAssetItem],
    target_name: &str,
) -> Option<&'a GitHubAssetItem> {
    let exact1 = format!("{target_name}.sha256");
    let exact2 = format!("{target_name}.sha256sum");
    for candidate in [&exact1, &exact2] {
        if let Some(a) = assets.iter().find(|a| {
            a.name.eq_ignore_ascii_case(candidate) && is_trusted_github_url(&a.browser_download_url)
        }) {
            return Some(a);
        }
    }
    for generic in ["checksums.txt", "SHA256SUMS.txt", "SHA256SUMS"] {
        if let Some(a) = assets.iter().find(|a| {
            a.name.eq_ignore_ascii_case(generic) && is_trusted_github_url(&a.browser_download_url)
        }) {
            return Some(a);
        }
    }
    None
}

pub fn parse_github_releases_for_platform<F>(
    json_text: &str,
    channel: UpdateChannel,
    target_platform: &str,
    fetch_checksum: F,
) -> Result<Option<UpdateRelease>, String>
where
    F: Fn(&str) -> Option<String>,
{
    let items: Vec<GitHubReleaseItem> =
        serde_json::from_str(json_text).map_err(|_| "GitHub Releases 格式不对".to_string())?;
    let mut best_ver: Option<SemVer> = None;
    let mut best_release: Option<UpdateRelease> = None;
    let mut best_assets: Option<&Vec<GitHubAssetItem>> = None;
    let mut best_asset_name = String::new();

    for item in &items {
        if item.draft {
            continue;
        }
        if channel == UpdateChannel::Stable && item.prerelease {
            continue;
        }
        let Some(ver) = parse_semver(&item.tag_name) else {
            continue;
        };
        let Some(asset) = pick_desktop_asset(&item.assets, target_platform) else {
            continue;
        };
        if best_ver.as_ref().is_none_or(|b| ver > *b) {
            let trimmed_tag = item.tag_name.trim();
            let display = trimmed_tag
                .strip_prefix("windows-")
                .or_else(|| trimmed_tag.strip_prefix("macos-"))
                .or_else(|| trimmed_tag.strip_prefix("linux-"))
                .unwrap_or(trimmed_tag);
            let display = display
                .strip_prefix('v')
                .or_else(|| display.strip_prefix('V'))
                .unwrap_or(display)
                .to_string();
            let html = if is_trusted_github_url(&item.html_url) {
                item.html_url.clone()
            } else {
                github_releases_web_url()
            };
            best_ver = Some(ver);
            best_assets = Some(&item.assets);
            best_asset_name = asset.name.clone();
            best_release = Some(UpdateRelease {
                version_name: display,
                version_code: 0,
                notes: item.body.clone().unwrap_or_default(),
                package_name: asset.name.clone(),
                package_url: asset.browser_download_url.clone(),
                size_bytes: asset.size,
                sha256: parse_digest_field(asset.digest.as_deref()).unwrap_or_default(),
                html_url: html,
                from_github: true,
            });
        }
    }

    let Some(mut selected) = best_release else {
        return Ok(None);
    };
    if selected.sha256.is_empty() {
        if let Some(assets) = best_assets {
            if let Some(cs_asset) = pick_checksum_asset(assets, &best_asset_name) {
                if let Some(text) = fetch_checksum(&cs_asset.browser_download_url) {
                    if let Some(hex) = extract_sha256_from_text(&text, &best_asset_name) {
                        selected.sha256 = hex;
                    }
                }
            }
        }
    }
    Ok(Some(selected))
}

fn build_http_agent(read_timeout_secs: u64) -> ureq::Agent {
    let ua_platform = if cfg!(target_os = "macos") {
        "macOS"
    } else if cfg!(windows) {
        "Windows"
    } else {
        "Linux"
    };
    let builder = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(CONNECT_TIMEOUT_SECS))
        .timeout_read(Duration::from_secs(read_timeout_secs))
        .user_agent(&format!("ZheGuangIME-{ua_platform}/{INSTALLED_VERSION_NAME}"));
    #[cfg(windows)]
    let builder = match native_tls::TlsConnector::new() {
        Ok(connector) => builder.tls_connector(std::sync::Arc::new(connector)),
        Err(_) => builder,
    };
    builder.build()
}

pub fn fetch_release(
    base_url: &str,
    channel: UpdateChannel,
) -> Result<Option<UpdateRelease>, String> {
    if base_url.trim().is_empty() {
        return fetch_github_release(channel);
    }
    fetch_release_with_verifier(base_url, channel, verify_manifest_signature)
}

fn fetch_github_text(url: &str, accept: &str, max_bytes: usize) -> Result<Option<String>, String> {
    if !is_trusted_github_url(url) {
        return Err("更新地址不是受信任的 GitHub 域名".to_string());
    }
    let agent = build_http_agent(MANIFEST_READ_TIMEOUT_SECS);
    let resp = match agent.get(url).set("Accept", accept).call() {
        Ok(r) => r,
        Err(ureq::Error::Status(404, _)) => return Ok(None),
        Err(ureq::Error::Status(403 | 429, _)) => {
            return Err("GitHub API 请求频率受限，请稍后再试".to_string());
        }
        Err(ureq::Error::Status(code, _)) => return Err(format!("HTTP {code}")),
        Err(ureq::Error::Transport(err)) => return Err(classify_transport_error(&err.to_string())),
    };
    if !is_trusted_github_url(resp.get_url()) {
        return Err("更新请求被重定向到非 GitHub 域名".to_string());
    }
    let mut reader = resp.into_reader();
    let mut buf = Vec::new();
    let mut chunk = [0u8; 16 * 1024];
    loop {
        let n = reader
            .read(&mut chunk)
            .map_err(|e| classify_transport_error(&e.to_string()))?;
        if n == 0 {
            break;
        }
        buf.extend_from_slice(&chunk[..n]);
        if buf.len() > max_bytes {
            return Err("响应内容太大".to_string());
        }
    }
    String::from_utf8(buf)
        .map(Some)
        .map_err(|_| "响应编码不对".to_string())
}

fn fetch_github_release(channel: UpdateChannel) -> Result<Option<UpdateRelease>, String> {
    let api_url = github_releases_api_url();
    let Some(json_text) = fetch_github_text(&api_url, "application/vnd.github+json", 1024 * 1024)?
    else {
        return Ok(None);
    };
    parse_github_releases_for_platform(
        &json_text,
        channel,
        current_platform_id(),
        |cs_url| fetch_github_text(cs_url, "text/plain", MAX_MANIFEST_BYTES).ok().flatten(),
    )
}

fn fetch_release_with_verifier<F>(
    base_url: &str,
    channel: UpdateChannel,
    verify_fn: F,
) -> Result<Option<UpdateRelease>, String>
where
    F: Fn(&str, &str) -> bool,
{
    let allowed_base = ensure_trailing_slash(base_url);
    let url = format!("{}?t={}", channel.manifest_url(&allowed_base), now_epoch_ms());
    let agent = build_http_agent(MANIFEST_READ_TIMEOUT_SECS);
    let resp = match agent.get(&url).call() {
        Ok(r) => r,
        Err(ureq::Error::Status(404, _)) => return Ok(None),
        Err(ureq::Error::Status(code, _)) => return Err(format!("HTTP {code}")),
        Err(ureq::Error::Transport(err)) => return Err(classify_transport_error(&err.to_string())),
    };
    if !resp.get_url().starts_with(&allowed_base) {
        return Err("清单被指向了别处".to_string());
    }
    let mut reader = resp.into_reader();
    let mut buf = Vec::new();
    let mut chunk = [0u8; 16 * 1024];
    loop {
        let n = reader
            .read(&mut chunk)
            .map_err(|e| classify_transport_error(&e.to_string()))?;
        if n == 0 {
            break;
        }
        buf.extend_from_slice(&chunk[..n]);
        if buf.len() > MAX_MANIFEST_BYTES {
            return Err("清单太大".to_string());
        }
    }
    let text = String::from_utf8(buf).map_err(|_| "清单编码不对".to_string())?;
    let rel = parse_manifest_with_verifier(
        &text,
        channel,
        current_platform_id(),
        &allowed_base,
        verify_fn,
    )?;
    Ok(Some(rel))
}

pub fn installer_file_name(version_code: i32) -> String {
    if cfg!(target_os = "macos") {
        format!("ZheGuang-{version_code}.dmg")
    } else if cfg!(target_os = "linux") {
        format!("zheguang-fcitx5-{version_code}.pkg.tar.zst")
    } else {
        format!("ZheGuangSetup-{version_code}.exe")
    }
}

pub fn sha256_file_hex(path: &Path) -> std::io::Result<String> {
    let mut file = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 256 * 1024];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    let digest = hasher.finalize();
    let mut out = String::with_capacity(64);
    for b in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut out, "{b:02x}");
    }
    Ok(out)
}

/// Check installer magic bytes (PE `MZ` + `ZGSETUP1` on Windows/Linux tests, `xar!` or `koly` on macOS).
pub fn has_valid_installer_magic(path: &Path) -> bool {
    let Ok(mut file) = File::open(path) else {
        return false;
    };
    let Ok(len) = file.metadata().map(|m| m.len()) else {
        return false;
    };
    #[cfg(target_os = "macos")]
    {
        if len < 512 {
            return false;
        }
        let mut head = [0u8; 4];
        if file.read_exact(&mut head).is_ok() && &head == b"xar!" {
            return true;
        }
        if file.seek(SeekFrom::End(-512)).is_ok() {
            let mut koly = [0u8; 4];
            if file.read_exact(&mut koly).is_ok() && &koly == b"koly" {
                return true;
            }
        }
        let ext = path
            .extension()
            .and_then(|s| s.to_str())
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();
        return len >= 4096 && (ext == "dmg" || ext == "pkg");
    }
    #[cfg(target_os = "linux")]
    {
        if len < 4 {
            return false;
        }
        let mut head = [0u8; 6];
        let n = file.read(&mut head).unwrap_or(0);
        if n >= 4 {
            // zstd (.pkg.tar.zst)
            if head[..4] == [0x28, 0xB5, 0x2F, 0xFD] {
                return true;
            }
            // ELF (AppImage)
            if head[..4] == [0x7F, b'E', b'L', b'F'] {
                return true;
            }
            // gzip (.tar.gz)
            if head[..2] == [0x1F, 0x8B] {
                return true;
            }
        }
        // xz (.pkg.tar.xz)
        n >= 6 && head == [0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00]
    }
    #[cfg(not(any(target_os = "macos", target_os = "linux")))]
    {
        if len < 22 {
            return false;
        }
        let mut head = [0u8; 2];
        if file.read_exact(&mut head).is_err() || &head != b"MZ" {
            return false;
        }
        if file.seek(SeekFrom::End(-8)).is_err() {
            return false;
        }
        let mut tail = [0u8; 8];
        if file.read_exact(&mut tail).is_err() {
            return false;
        }
        &tail == INSTALLER_TRAILER_MAGIC
    }
}

pub fn verify_installer_file(
    file: &Path,
    updates_dir: &Path,
    release: &UpdateRelease,
) -> Result<(), String> {
    if !file.is_file() {
        return Err("安装包已经不在缓存里了，请重新下载".to_string());
    }
    let canon_file = fs::canonicalize(file).map_err(|_| "无法访问安装包".to_string())?;
    let canon_dir = fs::canonicalize(updates_dir).map_err(|_| "无法访问下载目录".to_string())?;
    if canon_file.parent() != Some(canon_dir.as_path()) {
        return Err("安装包不在下载目录里，拒绝安装".to_string());
    }
    let meta_len = fs::metadata(&canon_file)
        .map(|m| m.len())
        .map_err(|_| "无法读取安装包大小".to_string())?;
    if release.size_bytes > 0 && meta_len != release.size_bytes {
        return Err("下载的安装包不完整，请重试".to_string());
    }
    if !release.sha256.is_empty() {
        let actual_sha =
            sha256_file_hex(&canon_file).map_err(|_| "无法校验安装包哈希".to_string())?;
        if actual_sha != release.sha256 {
            return Err("安装包校验失败，请重新下载".to_string());
        }
    }
    if !has_valid_installer_magic(&canon_file) {
        return Err("下载的文件不是有效的晢珖安装包".to_string());
    }
    Ok(())
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DownloadError {
    Cancelled,
    Failed(String),
}

pub fn download_release<F>(
    release: &UpdateRelease,
    updates_dir: &Path,
    allowed_base: &str,
    cancel: &AtomicBool,
    mut on_progress: F,
) -> Result<PathBuf, DownloadError>
where
    F: FnMut(u64, u64),
{
    fs::create_dir_all(updates_dir)
        .map_err(|e| DownloadError::Failed(format!("无法创建下载目录：{e}")))?;

    let name = installer_file_name(release_notice_key(release));
    let part_name = format!("{name}.part");
    if let Ok(entries) = fs::read_dir(updates_dir) {
        for entry in entries.flatten() {
            let fname = entry.file_name();
            let fname_str = fname.to_string_lossy();
            if fname_str != name && fname_str != part_name {
                let _ = fs::remove_file(entry.path());
            }
        }
    }

    let target = updates_dir.join(&name);
    let partial = updates_dir.join(&part_name);

    // Reuse already-downloaded intact installer if present.
    if verify_installer_file(&target, updates_dir, release).is_ok() {
        on_progress(release.size_bytes, release.size_bytes);
        return Ok(target);
    }
    let _ = fs::remove_file(&target);

    let mut offset = fs::metadata(&partial).map(|m| m.len()).unwrap_or(0);
    if release.size_bytes > 0 && offset > release.size_bytes {
        let _ = fs::remove_file(&partial);
        offset = 0;
    }

    let allowed = if release.from_github {
        String::new()
    } else {
        ensure_trailing_slash(allowed_base)
    };
    if release.from_github {
        if !is_trusted_github_url(&release.package_url) {
            return Err(DownloadError::Failed("安装包地址不是受信任的 GitHub 域名".to_string()));
        }
    } else if !release.package_url.starts_with(&allowed) {
        return Err(DownloadError::Failed("安装包地址不在受信任服务器上".to_string()));
    }

    let agent = build_http_agent(DOWNLOAD_READ_TIMEOUT_SECS);
    let mut req = agent.get(&release.package_url);
    if offset > 0 {
        req = req.set("Range", &format!("bytes={offset}-"));
    }

    let resp = match req.call() {
        Ok(r) => r,
        Err(ureq::Error::Status(404, _)) => {
            return Err(DownloadError::Failed(
                "服务器上找不到这个安装包，可能刚被清理掉了".to_string(),
            ));
        }
        Err(ureq::Error::Status(416, _)) => {
            // Range not satisfiable -> restart from byte 0
            let _ = fs::remove_file(&partial);
            offset = 0;
            agent
                .get(&release.package_url)
                .call()
                .map_err(|e| DownloadError::Failed(classify_transport_error(&e.to_string())))?
        }
        Err(ureq::Error::Status(code, _)) => {
            return Err(DownloadError::Failed(format!("下载失败：HTTP {code}")));
        }
        Err(ureq::Error::Transport(err)) => {
            return Err(DownloadError::Failed(classify_transport_error(
                &err.to_string(),
            )));
        }
    };

    if release.from_github {
        if !is_trusted_github_url(resp.get_url()) {
            return Err(DownloadError::Failed("安装包被指向了非 GitHub 域名".to_string()));
        }
    } else if !resp.get_url().starts_with(&allowed) {
        return Err(DownloadError::Failed("安装包被指向了别处".to_string()));
    }

    let status = resp.status();
    let append = offset > 0 && status == 206;
    let mut downloaded = if append { offset } else { 0 };
    let content_len = resp
        .header("Content-Length")
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(0);
    let total = if release.size_bytes > 0 {
        release.size_bytes
    } else if content_len > 0 {
        downloaded.saturating_add(content_len)
    } else {
        0
    };

    on_progress(downloaded, total);

    let mut out_file = if append {
        OpenOptions::new()
            .create(true)
            .append(true)
            .open(&partial)
            .map_err(|e| DownloadError::Failed(format!("无法写入下载缓存：{e}")))?
    } else {
        File::create(&partial)
            .map_err(|e| DownloadError::Failed(format!("无法创建下载缓存：{e}")))?
    };

    let mut reader = resp.into_reader();
    let mut buf = [0u8; 64 * 1024];
    let mut last_report = Instant::now();

    loop {
        if cancel.load(Ordering::Relaxed) {
            return Err(DownloadError::Cancelled);
        }
        let n = reader
            .read(&mut buf)
            .map_err(|e| DownloadError::Failed(classify_transport_error(&e.to_string())))?;
        if n == 0 {
            break;
        }
        out_file
            .write_all(&buf[..n])
            .map_err(|e| DownloadError::Failed(format!("写入磁盘失败：{e}")))?;
        downloaded = downloaded.saturating_add(n as u64);
        if total > 0 && downloaded > total {
            let _ = fs::remove_file(&partial);
            return Err(DownloadError::Failed("下载内容超出预期".to_string()));
        }
        if last_report.elapsed() >= Duration::from_millis(150) {
            last_report = Instant::now();
            on_progress(downloaded, total);
        }
    }
    out_file
        .flush()
        .map_err(|e| DownloadError::Failed(format!("写入磁盘失败：{e}")))?;
    drop(out_file);

    on_progress(downloaded, total);

    if cancel.load(Ordering::Relaxed) {
        return Err(DownloadError::Cancelled);
    }

    let partial_len = fs::metadata(&partial).map(|m| m.len()).unwrap_or(0);
    if release.size_bytes > 0 && partial_len != release.size_bytes {
        return Err(DownloadError::Failed("下载的安装包不完整，请重试".to_string()));
    }

    if !release.sha256.is_empty() {
        let actual_sha = sha256_file_hex(&partial)
            .map_err(|_| DownloadError::Failed("无法校验安装包哈希".to_string()))?;
        if actual_sha != release.sha256 {
            let _ = fs::remove_file(&partial);
            return Err(DownloadError::Failed("下载的安装包校验失败，请重试".to_string()));
        }
    }

    if !has_valid_installer_magic(&partial) {
        let _ = fs::remove_file(&partial);
        return Err(DownloadError::Failed("下载的文件不是有效的晢珖安装包".to_string()));
    }

    fs::rename(&partial, &target)
        .map_err(|e| DownloadError::Failed(format!("无法保存安装包：{e}")))?;
    Ok(target)
}

/// Remove cached installers whose versionCode <= installed_code (matches Android `cleanupInstalled`).
pub fn cleanup_installed_updates(updates_dir: &Path, installed_code: i32) {
    let Ok(entries) = fs::read_dir(updates_dir) else {
        return;
    };
    for entry in entries.flatten() {
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        let code = parse_cached_installer_code(&name_str);
        if code.map(|c| c <= installed_code).unwrap_or(true) {
            let _ = fs::remove_file(entry.path());
        }
    }
}

fn parse_cached_installer_code(file_name: &str) -> Option<i32> {
    let rest = file_name
        .strip_prefix("ZheGuangSetup-")
        .or_else(|| file_name.strip_prefix("zheguang-fcitx5-"))
        .or_else(|| file_name.strip_prefix("ZheGuang-"))?;
    let num = rest
        .strip_suffix(".exe.part")
        .or_else(|| rest.strip_suffix(".exe"))
        .or_else(|| rest.strip_suffix(".pkg.tar.zst.part"))
        .or_else(|| rest.strip_suffix(".pkg.tar.zst"))
        .or_else(|| rest.strip_suffix(".pkg.part"))
        .or_else(|| rest.strip_suffix(".pkg"))
        .or_else(|| rest.strip_suffix(".dmg.part"))
        .or_else(|| rest.strip_suffix(".dmg"))?;
    num.parse::<i32>().ok()
}

pub fn format_size(bytes: u64) -> String {
    if bytes == 0 {
        "大小未知".to_string()
    } else if bytes >= 1024 * 1024 * 1024 {
        format!("{:.1} GB", (bytes as f64) / (1024.0 * 1024.0 * 1024.0))
    } else if bytes >= 1024 * 1024 {
        format!("{:.1} MB", (bytes as f64) / (1024.0 * 1024.0))
    } else {
        format!("{:.0} KB", (bytes as f64) / 1024.0)
    }
}

pub fn download_percent(downloaded: u64, total: u64) -> i32 {
    if total == 0 {
        0
    } else {
        ((downloaded.saturating_mul(100)) / total).min(100) as i32
    }
}

pub fn update_summary(installed_version: &str, state: &UpdateState) -> String {
    match state {
        UpdateState::Idle => format!("现在是 {installed_version}，点一下检查最新版本"),
        UpdateState::Checking => "正在检查…".to_string(),
        UpdateState::UpToDate { latest } => match latest {
            Some(ver) => format!("已是最新，服务器上是 {ver}"),
            None => "这个通道上还没有发布过版本".to_string(),
        },
        UpdateState::Available(r) => {
            format!("{} {}，点一下更新", r.version_name, format_size(r.size_bytes))
        }
        UpdateState::Downloading {
            release,
            downloaded,
            total,
        } => {
            if *total > 0 {
                format!(
                    "正在下载 {}：{}%",
                    release.version_name,
                    download_percent(*downloaded, *total)
                )
            } else {
                format!("正在下载 {}…", release.version_name)
            }
        }
        UpdateState::Ready { release, .. } => {
            format!("{} 已下载，点一下安装", release.version_name)
        }
        UpdateState::Failed { message, .. } => format!("{message}，点一下重试"),
    }
}

pub fn update_badge(state: &UpdateState) -> String {
    match state {
        UpdateState::Idle => String::new(),
        UpdateState::Checking => "检查中".to_string(),
        UpdateState::UpToDate { .. } => "已是最新".to_string(),
        UpdateState::Available(_) => "新版本".to_string(),
        UpdateState::Downloading {
            downloaded, total, ..
        } => {
            if *total > 0 {
                format!("{}%", download_percent(*downloaded, *total))
            } else {
                "下载中".to_string()
            }
        }
        UpdateState::Ready { .. } => "可安装".to_string(),
        UpdateState::Failed { .. } => "失败".to_string(),
    }
}

pub fn truncate_notes(notes: &str) -> String {
    let trimmed = notes.trim();
    if trimmed.is_empty() {
        return "这一版没有写更新说明".to_string();
    }
    trimmed.chars().take(NOTES_MAX_CHARS).collect()
}

fn classify_transport_error(raw: &str) -> String {
    let lower = raw.to_ascii_lowercase();
    if lower.contains("dns")
        || lower.contains("timed out")
        || lower.contains("timeout")
        || lower.contains("connection refused")
        || lower.contains("unreachable")
        || lower.contains("connect")
    {
        "连不上更新服务器，请检查网络后重试".to_string()
    } else if lower.contains("no space") || lower.contains("space") {
        "存储空间不够，清理一些后重试".to_string()
    } else {
        format!("更新失败：{raw}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{BufRead, BufReader};
    use std::net::TcpListener;
    use std::thread;

    struct TempDir(PathBuf);
    impl TempDir {
        fn new(label: &str) -> Self {
            let p = std::env::temp_dir().join(format!(
                "zg_updater_test_{label}_{}_{}",
                std::process::id(),
                now_epoch_ms()
            ));
            let _ = fs::remove_dir_all(&p);
            fs::create_dir_all(&p).unwrap();
            Self(p)
        }
    }
    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn semver_and_github_releases_parser_select_platform_asset() {
        assert!(is_semver_newer("v0.2.1", "0.2.0"));
        assert!(is_semver_newer("v0.2.1", "0.2.1-beta.10"));
        assert!(is_semver_newer("v0.2.1-beta.10", "0.2.1-beta.2"));
        assert!(!is_semver_newer("v0.2.0-beta.1", "0.2.0"));
        assert!(is_trusted_github_url(
            "https://github.com/7yunluo/zheguang-ime/releases/download/v0.2.1/ZheGuangSetup-0.2.1.exe"
        ));
        assert!(is_trusted_github_url(
            "https://objects.githubusercontent.com/github-production-release-asset/1"
        ));
        assert!(!is_trusted_github_url("http://github.com/7yunluo/zheguang-ime"));

        let sha = "b".repeat(64);
        let releases_json = serde_json::json!([
            {
                "tag_name": "v0.2.2-beta.1",
                "draft": false,
                "prerelease": true,
                "html_url": "https://github.com/7yunluo/zheguang-ime/releases/tag/v0.2.2-beta.1",
                "body": "预览版",
                "assets": [
                    {
                        "name": "ZheGuangSetup-0.2.2-beta.1.exe",
                        "browser_download_url": "https://github.com/7yunluo/zheguang-ime/releases/download/v0.2.2-beta.1/ZheGuangSetup-0.2.2-beta.1.exe",
                        "size": 123456,
                        "digest": format!("sha256:{sha}")
                    }
                ]
            },
            {
                "tag_name": "v0.2.1",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/7yunluo/zheguang-ime/releases/tag/v0.2.1",
                "body": "正式版",
                "assets": [
                    {
                        "name": "ZheGuangSetup-0.2.1.exe",
                        "browser_download_url": "https://github.com/7yunluo/zheguang-ime/releases/download/v0.2.1/ZheGuangSetup-0.2.1.exe",
                        "size": 100000
                    },
                    {
                        "name": "checksums.txt",
                        "browser_download_url": "https://github.com/7yunluo/zheguang-ime/releases/download/v0.2.1/checksums.txt",
                        "size": 128
                    }
                ]
            }
        ])
        .to_string();

        let beta_rel = parse_github_releases_for_platform(
            &releases_json,
            UpdateChannel::Beta,
            "windows",
            |_| None,
        )
        .unwrap()
        .expect("beta release");
        assert_eq!(beta_rel.version_name, "0.2.2-beta.1");
        assert_eq!(beta_rel.sha256, sha);
        assert!(beta_rel.from_github);

        let stable_sha = "c".repeat(64);
        let stable_rel = parse_github_releases_for_platform(
            &releases_json,
            UpdateChannel::Stable,
            "windows",
            |_| Some(format!("{stable_sha}  ZheGuangSetup-0.2.1.exe\n")),
        )
        .unwrap()
        .expect("stable release");
        assert_eq!(stable_rel.version_name, "0.2.1");
        assert_eq!(stable_rel.sha256, stable_sha);

        let linux_sha = "d".repeat(64);
        let linux_json = serde_json::json!([
            {
                "tag_name": "v1.1.0",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/7yunluo/zheguang-ime/releases/tag/v1.1.0",
                "body": "Linux 正式版",
                "assets": [
                    {
                        "name": "zheguang-fcitx5-1.1.0-1-x86_64.pkg.tar.zst",
                        "browser_download_url": "https://github.com/7yunluo/zheguang-ime/releases/download/v1.1.0/zheguang-fcitx5-1.1.0-1-x86_64.pkg.tar.zst",
                        "size": 555555,
                        "digest": format!("sha256:{linux_sha}")
                    }
                ]
            }
        ])
        .to_string();
        let linux_rel = parse_github_releases_for_platform(
            &linux_json,
            UpdateChannel::Stable,
            "linux",
            |_| None,
        )
        .unwrap()
        .expect("linux release");
        assert_eq!(linux_rel.version_name, "1.1.0");
        assert_eq!(linux_rel.sha256, linux_sha);
    }

    #[test]
    fn manifest_parser_enforces_schema_platform_url_and_sha() {
        let base = "http://example.invalid/zheguang/windows/";
        let sha = "a".repeat(64);
        let body = format!(
            r#"{{"schemaVersion":1,"platform":"windows","channel":"beta","versionName":"0.2.0-beta.2","versionCode":2,"notes":"新增了测试更新","package":{{"name":"ZheGuangSetup-0.2.0-beta.2-2.exe","url":"{base}beta/ZheGuangSetup-0.2.0-beta.2-2.exe","size":1024,"sha256":"{sha}"}}}}"#
        );
        let envelope = serde_json::json!({"signed": body, "sig": "ok"}).to_string();

        let rel = parse_manifest_with_verifier(
            &envelope,
            UpdateChannel::Beta,
            "windows",
            base,
            |_, s| s == "ok",
        )
        .expect("valid manifest");
        assert_eq!(rel.version_code, 2);
        assert_eq!(rel.version_name, "0.2.0-beta.2");
        assert_eq!(rel.notes, "新增了测试更新");

        // Wrong signature rejected
        assert!(parse_manifest_with_verifier(
            &envelope,
            UpdateChannel::Beta,
            "windows",
            base,
            |_, _| false,
        )
        .is_err());

        // Evil host URL rejected
        let evil_body = body.replace(base, "http://evil.example/zheguang/windows/");
        let evil_env = serde_json::json!({"signed": evil_body, "sig": "ok"}).to_string();
        assert!(parse_manifest_with_verifier(
            &evil_env,
            UpdateChannel::Beta,
            "windows",
            base,
            |_, _| true,
        )
        .is_err());

        // Wrong platform rejected
        let android_body = body.replace(r#""platform":"windows""#, r#""platform":"android""#);
        let android_env = serde_json::json!({"signed": android_body, "sig": "ok"}).to_string();
        assert!(parse_manifest_with_verifier(
            &android_env,
            UpdateChannel::Beta,
            "windows",
            base,
            |_, _| true,
        )
        .is_err());

        // Linux manifest accepted for linux platform
        let linux_base = "http://example.invalid/zheguang/linux/";
        let linux_body = format!(
            r#"{{"schemaVersion":1,"platform":"linux","channel":"beta","versionName":"1.1.0","versionCode":12,"notes":"Linux 更新","package":{{"name":"zheguang-fcitx5-1.1.0-1-x86_64.pkg.tar.zst","url":"{linux_base}beta/zheguang-fcitx5-1.1.0-1-x86_64.pkg.tar.zst","size":2048,"sha256":"{sha}"}}}}"#
        );
        let linux_env = serde_json::json!({"signed": linux_body, "sig": "ok"}).to_string();
        let linux_rel = parse_manifest_with_verifier(
            &linux_env,
            UpdateChannel::Beta,
            "linux",
            linux_base,
            |_, s| s == "ok",
        )
        .expect("valid linux manifest");
        assert_eq!(linux_rel.version_code, 12);
        assert_eq!(linux_rel.version_name, "1.1.0");
    }

    #[test]
    fn mock_http_fetch_download_resume_and_verify() {
        // Fake valid installer payload matching current target OS magic bytes.
        let mut fake_exe = Vec::with_capacity(4096);
        #[cfg(target_os = "macos")]
        {
            fake_exe.extend_from_slice(b"xar!");
            fake_exe.extend(std::iter::repeat_n(b'X', 4092));
        }
        #[cfg(target_os = "linux")]
        {
            fake_exe.extend_from_slice(&[0x28, 0xB5, 0x2F, 0xFD]);
            fake_exe.extend(std::iter::repeat_n(b'X', 4092));
        }
        #[cfg(not(any(target_os = "macos", target_os = "linux")))]
        {
            fake_exe.extend_from_slice(b"MZ");
            fake_exe.extend(std::iter::repeat_n(b'X', 4086));
            fake_exe.extend_from_slice(INSTALLER_TRAILER_MAGIC);
        }
        let exe_len = fake_exe.len() as u64;
        let exe_sha = {
            let mut h = Sha256::new();
            h.update(&fake_exe);
            h.finalize()
                .iter()
                .map(|b| format!("{b:02x}"))
                .collect::<String>()
        };

        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let plat = current_platform_id();
        let base = format!("http://{addr}/zheguang/{plat}/");
        let pkg_name = if cfg!(target_os = "linux") {
            "zheguang-fcitx5-0.2.0-beta.9-1-x86_64.pkg.tar.zst"
        } else {
            "ZheGuangSetup-0.2.0-beta.9-9.exe"
        };

        let body_json = format!(
            r#"{{"schemaVersion":1,"platform":"{plat}","channel":"beta","versionName":"0.2.0-beta.9","versionCode":9,"notes":"测试说明","package":{{"name":"{pkg_name}","url":"{base}beta/{pkg_name}","size":{exe_len},"sha256":"{exe_sha}"}}}}"#
        );
        let manifest_resp = serde_json::json!({"signed": body_json, "sig": "test-sig"}).to_string();
        let exe_for_srv = fake_exe.clone();

        let srv = thread::spawn(move || {
            for _ in 0..3 {
                let Ok((mut stream, _)) = listener.accept() else {
                    break;
                };
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let mut req_line = String::new();
                let _ = reader.read_line(&mut req_line);
                let mut range_start: Option<usize> = None;
                loop {
                    let mut hline = String::new();
                    let n = reader.read_line(&mut hline).unwrap_or(0);
                    if n == 0 || hline == "\r\n" || hline == "\n" {
                        break;
                    }
                    if let Some(rest) = hline
                        .to_ascii_lowercase()
                        .strip_prefix("range: bytes=")
                    {
                        if let Some(num) = rest.trim().strip_suffix('-') {
                            range_start = num.parse::<usize>().ok();
                        }
                    }
                }
                if req_line.contains("/beta.json") {
                    let resp = format!(
                        "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                        manifest_resp.len(),
                        manifest_resp
                    );
                    let _ = stream.write_all(resp.as_bytes());
                } else if req_line.contains(".exe") || req_line.contains(".pkg.tar.zst") {
                    if let Some(start) = range_start {
                        let slice = &exe_for_srv[start..];
                        let header = format!(
                            "HTTP/1.1 206 Partial Content\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            slice.len()
                        );
                        let _ = stream.write_all(header.as_bytes());
                        let _ = stream.write_all(slice);
                    } else {
                        let header = format!(
                            "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            exe_for_srv.len()
                        );
                        let _ = stream.write_all(header.as_bytes());
                        let _ = stream.write_all(&exe_for_srv);
                    }
                } else {
                    let _ = stream.write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                }
            }
        });

        let rel = fetch_release_with_verifier(&base, UpdateChannel::Beta, |_, s| s == "test-sig")
            .expect("fetch ok")
            .expect("some release");
        assert_eq!(rel.version_code, 9);

        let tmp = TempDir::new("resume");
        // Seed first 1000 bytes as .part to verify Range resume!
        let partial = tmp.0.join(format!("{}.part", installer_file_name(9)));
        fs::write(&partial, &fake_exe[..1000]).unwrap();

        let cancel = AtomicBool::new(false);
        let mut progress_seen = Vec::new();
        let downloaded_path = download_release(&rel, &tmp.0, &base, &cancel, |d, t| {
            progress_seen.push((d, t));
        })
        .expect("download ok");

        assert!(downloaded_path.is_file());
        assert_eq!(progress_seen.first().copied(), Some((1000, exe_len)));
        assert_eq!(progress_seen.last().copied(), Some((exe_len, exe_len)));
        assert!(verify_installer_file(&downloaded_path, &tmp.0, &rel).is_ok());

        // Cleanup removes code <= installed and keeps newer
        let old_exe = tmp.0.join(installer_file_name(5));
        fs::write(&old_exe, b"old").unwrap();
        cleanup_installed_updates(&tmp.0, 5);
        assert!(!old_exe.exists());
        assert!(downloaded_path.exists());

        // Re-running download_release reuses cached file without hitting server again
        let reused = download_release(&rel, &tmp.0, &base, &cancel, |_, _| {}).unwrap();
        assert_eq!(reused, downloaded_path);

        // Drain server thread cleanly
        let _ = ureq::get(&format!("{base}404")).call();
        let _ = srv.join();
    }

    #[test]
    fn persist_state_throttle_and_ignore() {
        let tmp = TempDir::new("persist");
        let p = tmp.0.join("state.properties");
        let st = UpdatePersistState {
            last_check_ms: 1_700_000_000_000,
            ignored_version_code: 7,
        };
        assert!(save_update_persist_state(&p, st));
        assert_eq!(load_update_persist_state(&p), st);
        assert!(!is_check_due(st.last_check_ms, st.last_check_ms + 1000));
        assert!(is_check_due(
            st.last_check_ms,
            st.last_check_ms + CHECK_INTERVAL_MS
        ));
    }
}
