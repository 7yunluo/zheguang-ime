// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::{HashMap, HashSet};
use std::io::{Cursor, Read, Write};
use std::time::{SystemTime, UNIX_EPOCH};

use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;
use sha2::{Digest, Sha256};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

use crate::crypto;
use crate::error::{Result, SyncError};
use crate::personal_intel::{
    self, EnglishLearnedEntry, PersonalIntelRepository, RecentWordEntry, WordPairEntry,
};
use crate::quick_phrases::QuickPhrase;
use crate::sync_bundle::{
    self, BundleContents, SyncSnapshot, DICTS_MANIFEST, KEY_CREATED, KEY_DEVICE, KEY_FORMAT,
    KEY_NAME, MANIFEST, MAX_TOTAL_BYTES,
};
use crate::sync_merge;
use crate::typing_stats::{self, TypingStats};
use crate::user_words::{self, UserWordEntry};

pub const FORMAT_VERSION: i32 = 2;
pub const SHARD_EXTENSION: &str = "zgshard";
pub const BASE_SHARD_ID: &str = "auto-base";
pub const LEARNED_SHARD_ID: &str = "auto-learned";
pub const DICT_SHARD_PREFIX: &str = "auto-dict-";
pub const STATS_SHARD_PREFIX: &str = "auto-stats-";
pub const PAIRS_ZH_SHARD_ID: &str = "auto-pairs-zh";
pub const EN_LEARNED_SHARD_ID: &str = "auto-en-learned";
pub const RECENT_SHARD_ID: &str = "auto-recent";
pub const BLOCKED_SHARD_ID: &str = "auto-blocked";
pub const QUICK_PHRASES_SHARD_ID: &str = "auto-quick-phrases";
pub const INTEL_SHARD_IDS: &[&str] = &[
    PAIRS_ZH_SHARD_ID,
    EN_LEARNED_SHARD_ID,
    RECENT_SHARD_ID,
    BLOCKED_SHARD_ID,
    QUICK_PHRASES_SHARD_ID,
];
pub const EMPTY_HASH: &str = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

const STATS_MANIFEST: &str = "stats.tsv";
const KEY_BASE_HASH: &str = "zheguang.sync.baseHash";
const KEY_LEARNED_HASH: &str = "zheguang.sync.learnedHash";
const KEY_PAIRS_ZH_HASH: &str = "zheguang.sync.pairsZhHash";
const KEY_EN_LEARNED_HASH: &str = "zheguang.sync.enLearnedHash";
const KEY_RECENT_HASH: &str = "zheguang.sync.recentHash";
const KEY_BLOCKED_HASH: &str = "zheguang.sync.blockedHash";
const KEY_QUICK_PHRASES_HASH: &str = "zheguang.sync.quickPhrasesHash";
const MAX_DICTIONARIES: usize = 256;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncMeta {
    pub created_at: i64,
    pub device: String,
    pub name: String,
}

impl Default for SyncMeta {
    fn default() -> Self {
        Self {
            created_at: now_millis(),
            device: String::new(),
            name: String::new(),
        }
    }
}

pub fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncDictManifest {
    pub id: String,
    pub title: String,
    pub summary: String,
    pub license: String,
    pub enabled: bool,
    pub entries_hash: String,
}

impl SyncDictManifest {
    pub fn meta_equals(&self, other: Option<&Self>) -> bool {
        match other {
            Some(o) => {
                self.title == o.title
                    && self.summary == o.summary
                    && self.license == o.license
                    && self.enabled == o.enabled
            }
            None => false,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncStatsManifest {
    pub month: String,
    pub hash: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncManifest {
    pub base_hash: String,
    pub learned_hash: String,
    pub dictionaries: Vec<SyncDictManifest>,
    pub meta: SyncMeta,
    pub stats_months: Vec<SyncStatsManifest>,
    pub pairs_zh_hash: String,
    pub en_learned_hash: String,
    pub recent_hash: String,
    pub blocked_hash: String,
    pub quick_phrases_hash: String,
}

impl Default for SyncManifest {
    fn default() -> Self {
        Self {
            base_hash: EMPTY_HASH.to_string(),
            learned_hash: EMPTY_HASH.to_string(),
            dictionaries: Vec::new(),
            meta: SyncMeta::default(),
            stats_months: Vec::new(),
            pairs_zh_hash: EMPTY_HASH.to_string(),
            en_learned_hash: EMPTY_HASH.to_string(),
            recent_hash: EMPTY_HASH.to_string(),
            blocked_hash: EMPTY_HASH.to_string(),
            quick_phrases_hash: EMPTY_HASH.to_string(),
        }
    }
}

impl SyncManifest {
    pub fn is_empty(&self) -> bool {
        self.base_hash == EMPTY_HASH
            && self.learned_hash == EMPTY_HASH
            && self.dictionaries.iter().all(|d| d.entries_hash == EMPTY_HASH)
            && self.stats_months.iter().all(|s| s.hash == EMPTY_HASH)
            && self.pairs_zh_hash == EMPTY_HASH
            && self.en_learned_hash == EMPTY_HASH
            && self.recent_hash == EMPTY_HASH
            && self.blocked_hash == EMPTY_HASH
            && self.quick_phrases_hash == EMPTY_HASH
    }

    pub fn content_equals(&self, other: Option<&Self>) -> bool {
        match other {
            Some(o) => {
                self.base_hash == o.base_hash
                    && self.learned_hash == o.learned_hash
                    && self.dictionaries == o.dictionaries
                    && self.stats_months == o.stats_months
                    && self.pairs_zh_hash == o.pairs_zh_hash
                    && self.en_learned_hash == o.en_learned_hash
                    && self.recent_hash == o.recent_hash
                    && self.blocked_hash == o.blocked_hash
                    && self.quick_phrases_hash == o.quick_phrases_hash
            }
            None => false,
        }
    }

    pub fn intel_hash(&self, shard_id: &str) -> &str {
        match shard_id {
            PAIRS_ZH_SHARD_ID => &self.pairs_zh_hash,
            EN_LEARNED_SHARD_ID => &self.en_learned_hash,
            RECENT_SHARD_ID => &self.recent_hash,
            BLOCKED_SHARD_ID => &self.blocked_hash,
            QUICK_PHRASES_SHARD_ID => &self.quick_phrases_hash,
            _ => EMPTY_HASH,
        }
    }

    pub fn set_intel_hash(&mut self, shard_id: &str, hash: String) {
        match shard_id {
            PAIRS_ZH_SHARD_ID => self.pairs_zh_hash = hash,
            EN_LEARNED_SHARD_ID => self.en_learned_hash = hash,
            RECENT_SHARD_ID => self.recent_hash = hash,
            BLOCKED_SHARD_ID => self.blocked_hash = hash,
            QUICK_PHRASES_SHARD_ID => self.quick_phrases_hash = hash,
            _ => {}
        }
    }

    pub fn fingerprint(&self) -> String {
        fingerprint(self)
    }
}

#[derive(Debug, Clone)]
pub enum AutoReadResult {
    Sharded(SyncManifest),
    LegacyFull {
        contents: BundleContents,
        manifest: SyncManifest,
    },
}

impl AutoReadResult {
    pub fn manifest(&self) -> &SyncManifest {
        match self {
            AutoReadResult::Sharded(m) => m,
            AutoReadResult::LegacyFull { manifest, .. } => manifest,
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct SyncLocalDelta {
    pub new_base: Option<Vec<UserWordEntry>>,
    pub new_learned: Option<Vec<UserWordEntry>>,
    pub updated_dictionaries: HashMap<String, Vec<UserWordEntry>>,
    pub dictionaries: Vec<SyncDictManifest>,
    pub dictionaries_changed: bool,
    pub updated_stats_months: HashMap<String, Vec<TypingStats>>,
    pub new_pairs_zh: Option<Vec<WordPairEntry>>,
    pub new_en_learned: Option<Vec<EnglishLearnedEntry>>,
    pub new_recent: Option<Vec<RecentWordEntry>>,
    pub new_blocked: Option<Vec<String>>,
    pub new_quick_phrases: Option<Vec<QuickPhrase>>,
}

impl SyncLocalDelta {
    pub fn has_changes(&self) -> bool {
        self.new_base.is_some()
            || self.new_learned.is_some()
            || self.dictionaries_changed
            || !self.updated_stats_months.is_empty()
            || self.new_pairs_zh.is_some()
            || self.new_en_learned.is_some()
            || self.new_recent.is_some()
            || self.new_blocked.is_some()
            || self.new_quick_phrases.is_some()
    }
}

#[derive(Debug, Clone)]
pub struct ReconcilePlan {
    pub merged_manifest: SyncManifest,
    pub merged_hash: String,
    pub shards_to_upload: Vec<(String, Vec<UserWordEntry>)>,
    pub stats_shards_to_upload: Vec<(String, Vec<TypingStats>)>,
    pub intel_shards_to_upload: Vec<(String, String)>,
    pub remote_shards_to_delete: Vec<String>,
    pub need_manifest_upload: bool,
    pub local_delta: SyncLocalDelta,
    pub base_shards_to_save: Vec<(String, Vec<UserWordEntry>)>,
    pub base_stats_shards_to_save: Vec<(String, Vec<TypingStats>)>,
    pub base_intel_shards_to_save: Vec<(String, String)>,
    pub base_shards_to_delete: Vec<String>,
    pub need_base_manifest_save: bool,
    pub downloaded_shards: usize,
    pub uploaded_shards: usize,
    pub skipped_shards: usize,
}

#[allow(dead_code)]
pub fn is_intel_shard_id(shard_id: &str) -> bool {
    INTEL_SHARD_IDS.contains(&shard_id)
}

pub fn dict_shard_id(dict_id: &str) -> String {
    let hex = crypto::sha256_hex(dict_id.as_bytes());
    format!("{}{}", DICT_SHARD_PREFIX, &hex[..24])
}

pub fn stats_shard_id(month: &str) -> String {
    format!("{}{}", STATS_SHARD_PREFIX, month)
}

pub fn shard_file_name(shard_id: &str) -> String {
    format!("{}.{}", shard_id, SHARD_EXTENSION)
}

pub fn active_shard_ids(manifest: &SyncManifest) -> HashSet<String> {
    let mut ids = HashSet::new();
    if manifest.base_hash != EMPTY_HASH {
        ids.insert(BASE_SHARD_ID.to_string());
    }
    if manifest.learned_hash != EMPTY_HASH {
        ids.insert(LEARNED_SHARD_ID.to_string());
    }
    for dict in &manifest.dictionaries {
        if dict.entries_hash != EMPTY_HASH {
            ids.insert(dict_shard_id(&dict.id));
        }
    }
    for stat in &manifest.stats_months {
        if stat.hash != EMPTY_HASH {
            ids.insert(stats_shard_id(&stat.month));
        }
    }
    for &shard_id in INTEL_SHARD_IDS {
        if manifest.intel_hash(shard_id) != EMPTY_HASH {
            ids.insert(shard_id.to_string());
        }
    }
    ids
}

struct HashWriter(Sha256);

impl Write for HashWriter {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        self.0.update(buf);
        Ok(buf.len())
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

pub fn canonical_entries_hash(entries: &[UserWordEntry]) -> String {
    if entries.is_empty() {
        return EMPTY_HASH.to_string();
    }
    let mut w = HashWriter(Sha256::new());
    let written = user_words::write_to(&mut w, entries).unwrap_or(0);
    if written == 0 {
        return EMPTY_HASH.to_string();
    }
    crypto::hex_lower(&w.0.finalize())
}

pub fn stats_shard_hash(days: &[TypingStats]) -> String {
    let canonical = typing_stats::canonical_stats(days);
    if canonical.is_empty() {
        return EMPTY_HASH.to_string();
    }
    let mut w = HashWriter(Sha256::new());
    let _ = typing_stats::write_days_to(&mut w, &canonical);
    crypto::hex_lower(&w.0.finalize())
}

pub fn manifest_of(snapshot: &SyncSnapshot, meta: SyncMeta) -> SyncManifest {
    let canonical = snapshot.canonical();
    let mut by_month: HashMap<String, Vec<TypingStats>> = HashMap::new();
    for day in &canonical.typing_stats {
        by_month
            .entry(day.date[0..7].to_string())
            .or_default()
            .push(day.clone());
    }
    let mut months: Vec<String> = by_month.keys().cloned().collect();
    months.sort();
    let mut stats_months = Vec::new();
    for month in months {
        let days = &by_month[&month];
        let hash = stats_shard_hash(days);
        if hash != EMPTY_HASH {
            stats_months.push(SyncStatsManifest { month, hash });
        }
    }
    SyncManifest {
        base_hash: canonical_entries_hash(&canonical.base),
        learned_hash: canonical_entries_hash(&canonical.learned),
        dictionaries: canonical
            .dictionaries
            .iter()
            .map(|d| SyncDictManifest {
                id: d.id.clone(),
                title: d.title.clone(),
                summary: d.summary.clone(),
                license: d.license.clone(),
                enabled: d.enabled,
                entries_hash: canonical_entries_hash(&d.entries),
            })
            .collect(),
        meta,
        stats_months,
        pairs_zh_hash: EMPTY_HASH.to_string(),
        en_learned_hash: EMPTY_HASH.to_string(),
        recent_hash: EMPTY_HASH.to_string(),
        blocked_hash: EMPTY_HASH.to_string(),
        quick_phrases_hash: EMPTY_HASH.to_string(),
    }
}

pub fn fingerprint(manifest: &SyncManifest) -> String {
    let mut w = HashWriter(Sha256::new());
    let _ = write!(
        w,
        "base\t{}\nlearned\t{}\ndicts\n",
        manifest.base_hash, manifest.learned_hash
    );
    let mut dicts = manifest.dictionaries.clone();
    dicts.sort_by(|a, b| user_words::cmp_utf16(&a.id, &b.id));
    let mut seen_d = HashSet::new();
    for d in &dicts {
        if !seen_d.insert(d.id.as_str()) {
            continue;
        }
        let _ = writeln!(
            w,
            "{}\t{}\t{}\t{}\t{}\t{}",
            d.id,
            d.title,
            d.summary,
            d.license,
            if d.enabled { "1" } else { "0" },
            d.entries_hash
        );
    }
    let mut stats = manifest.stats_months.clone();
    stats.sort_by(|a, b| user_words::cmp_utf16(&a.month, &b.month));
    let mut seen_s = HashSet::new();
    let stats_dedup: Vec<&SyncStatsManifest> = stats
        .iter()
        .filter(|s| seen_s.insert(s.month.as_str()))
        .collect();
    if !stats_dedup.is_empty() {
        let _ = writeln!(w, "stats");
        for s in stats_dedup {
            let _ = writeln!(w, "{}\t{}", s.month, s.hash);
        }
    }
    let intel_rows: [(&str, &str); 5] = [
        ("pairs_zh", &manifest.pairs_zh_hash),
        ("en_learned", &manifest.en_learned_hash),
        ("recent", &manifest.recent_hash),
        ("blocked", &manifest.blocked_hash),
        ("quick_phrases", &manifest.quick_phrases_hash),
    ];
    if intel_rows.iter().any(|(_, h)| *h != EMPTY_HASH) {
        let _ = writeln!(w, "intel");
        for (k, h) in intel_rows {
            if h != EMPTY_HASH {
                let _ = writeln!(w, "{}\t{}", k, h);
            }
        }
    }
    crypto::hex_lower(&w.0.finalize())
}

pub fn encode_canonical_shard(entries: &[UserWordEntry]) -> Result<Vec<u8>> {
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    user_words::write_to(&mut encoder, entries)?;
    let bytes = encoder.finish()?;
    if bytes.len() as u64 > MAX_TOTAL_BYTES {
        return Err(SyncError::bundle("同步分片太大了"));
    }
    Ok(bytes)
}

pub fn decode_shard(bytes: &[u8]) -> Result<Vec<UserWordEntry>> {
    if bytes.is_empty() {
        return Ok(Vec::new());
    }
    let raw = gunzip_limited(bytes, MAX_TOTAL_BYTES, "同步分片损坏")?;
    let text = String::from_utf8(raw).map_err(|_| SyncError::bundle("同步分片损坏"))?;
    let mut entries = user_words::parse_tsv(&text);
    entries.sort_by(user_words::cmp_entry);
    Ok(entries)
}

pub fn encode_stats_shard(days: &[TypingStats]) -> Result<Vec<u8>> {
    let canonical = typing_stats::canonical_stats(days);
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    typing_stats::write_days_to(&mut encoder, &canonical)?;
    let bytes = encoder.finish()?;
    if bytes.len() as u64 > MAX_TOTAL_BYTES {
        return Err(SyncError::bundle("同步分片太大了"));
    }
    Ok(bytes)
}

pub fn decode_stats_shard(bytes: &[u8]) -> Result<Vec<TypingStats>> {
    if bytes.is_empty() {
        return Ok(Vec::new());
    }
    let raw = gunzip_limited(bytes, MAX_TOTAL_BYTES, "输入统计分片损坏")?;
    let text = String::from_utf8(raw).map_err(|_| SyncError::bundle("输入统计分片损坏"))?;
    Ok(typing_stats::read_days(&text))
}

pub fn encode_intel_shard_bytes(raw_utf8: &[u8]) -> Result<Vec<u8>> {
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(raw_utf8)?;
    let bytes = encoder.finish()?;
    if bytes.len() as u64 > MAX_TOTAL_BYTES {
        return Err(SyncError::bundle("同步分片太大了"));
    }
    Ok(bytes)
}

pub fn decode_intel_shard_bytes(bytes: &[u8]) -> Result<String> {
    if bytes.is_empty() {
        return Ok(String::new());
    }
    let raw = gunzip_limited(bytes, MAX_TOTAL_BYTES, "个人智能分片损坏")?;
    String::from_utf8(raw).map_err(|_| SyncError::bundle("个人智能分片损坏"))
}

fn gunzip_limited(bytes: &[u8], limit: u64, err_msg: &str) -> Result<Vec<u8>> {
    let mut decoder = GzDecoder::new(bytes);
    let mut out = Vec::new();
    let mut buf = [0u8; 16 * 1024];
    let mut total = 0u64;
    loop {
        let n = decoder
            .read(&mut buf)
            .map_err(|_| SyncError::bundle(err_msg))?;
        if n == 0 {
            break;
        }
        total += n as u64;
        if total > limit {
            return Err(SyncError::bundle("同步分片太大了"));
        }
        out.extend_from_slice(&buf[..n]);
    }
    Ok(out)
}

pub fn encode_manifest(manifest: &SyncManifest) -> Result<Vec<u8>> {
    let mut dicts = manifest.dictionaries.clone();
    dicts.sort_by(|a, b| user_words::cmp_utf16(&a.id, &b.id));
    let mut seen = HashSet::new();
    dicts.retain(|d| seen.insert(d.id.clone()));
    if dicts.len() > MAX_DICTIONARIES {
        return Err(SyncError::bundle("词库太多，装不进同步清单"));
    }
    for d in &dicts {
        if !sync_bundle::is_safe_id(&d.id) {
            return Err(SyncError::bundle(format!("词库 id 不合法：{}", d.id)));
        }
    }

    let mut buf = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut buf);
        let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);

        let fmt_str = FORMAT_VERSION.to_string();
        let created_str = manifest.meta.created_at.to_string();
        let mut prop_pairs: Vec<(&str, &str)> = vec![
            (KEY_FORMAT, &fmt_str),
            (KEY_CREATED, &created_str),
            (KEY_DEVICE, &manifest.meta.device),
            (KEY_NAME, &manifest.meta.name),
            (KEY_BASE_HASH, &manifest.base_hash),
            (KEY_LEARNED_HASH, &manifest.learned_hash),
        ];
        if manifest.pairs_zh_hash != EMPTY_HASH {
            prop_pairs.push((KEY_PAIRS_ZH_HASH, &manifest.pairs_zh_hash));
        }
        if manifest.en_learned_hash != EMPTY_HASH {
            prop_pairs.push((KEY_EN_LEARNED_HASH, &manifest.en_learned_hash));
        }
        if manifest.recent_hash != EMPTY_HASH {
            prop_pairs.push((KEY_RECENT_HASH, &manifest.recent_hash));
        }
        if manifest.blocked_hash != EMPTY_HASH {
            prop_pairs.push((KEY_BLOCKED_HASH, &manifest.blocked_hash));
        }
        if manifest.quick_phrases_hash != EMPTY_HASH {
            prop_pairs.push((KEY_QUICK_PHRASES_HASH, &manifest.quick_phrases_hash));
        }
        let props_text = sync_bundle::format_java_properties(&prop_pairs);
        zip.start_file(MANIFEST, options)
            .map_err(|e| SyncError::bundle(format!("写清单失败：{e}")))?;
        zip.write_all(props_text.as_bytes())?;

        zip.start_file(DICTS_MANIFEST, options)
            .map_err(|e| SyncError::bundle(format!("写词库表失败：{e}")))?;
        for d in &dicts {
            writeln!(
                zip,
                "{}\t{}\t{}\t{}\t{}\t{}",
                d.id,
                d.title.replace(['\t', '\n'], " "),
                d.summary.replace(['\t', '\n'], " "),
                d.license.replace(['\t', '\n'], " "),
                if d.enabled { "1" } else { "0" },
                d.entries_hash
            )?;
        }

        let mut stats = manifest.stats_months.clone();
        stats.sort_by(|a, b| user_words::cmp_utf16(&a.month, &b.month));
        let mut seen_s = HashSet::new();
        stats.retain(|s| seen_s.insert(s.month.clone()));
        if !stats.is_empty() {
            zip.start_file(STATS_MANIFEST, options)
                .map_err(|e| SyncError::bundle(format!("写统计表失败：{e}")))?;
            for s in &stats {
                writeln!(zip, "{}\t{}", s.month, s.hash)?;
            }
        }
        zip.finish()
            .map_err(|e| SyncError::bundle(format!("封装清单失败：{e}")))?;
    }
    Ok(buf.into_inner())
}

pub fn read_auto(raw: &[u8]) -> Result<AutoReadResult> {
    if raw.len() as u64 > MAX_TOTAL_BYTES {
        return Err(SyncError::bundle("同步分片太大了"));
    }
    let mut archive = ZipArchive::new(Cursor::new(raw))
        .map_err(|_| SyncError::bundle("不是有效的同步包"))?;
    let mut props: Option<HashMap<String, String>> = None;
    let mut dicts_manifest: Option<String> = None;
    let mut stats_manifest: Option<String> = None;

    for i in 0..archive.len() {
        let mut entry = archive
            .by_index(i)
            .map_err(|_| SyncError::bundle("不是有效的同步包"))?;
        if entry.is_dir() {
            continue;
        }
        match entry.name() {
            MANIFEST => {
                let bytes = sync_bundle::read_limited(&mut entry, 64 * 1024)?;
                let text = String::from_utf8(bytes)
                    .map_err(|_| SyncError::bundle("不是有效的同步包"))?;
                props = Some(sync_bundle::parse_java_properties(&text));
            }
            DICTS_MANIFEST => {
                let bytes = sync_bundle::read_limited(&mut entry, 1024 * 1024)?;
                dicts_manifest = Some(
                    String::from_utf8(bytes)
                        .map_err(|_| SyncError::bundle("不是有效的同步包"))?,
                );
            }
            STATS_MANIFEST => {
                let bytes = sync_bundle::read_limited(&mut entry, 1024 * 1024)?;
                stats_manifest = Some(
                    String::from_utf8(bytes)
                        .map_err(|_| SyncError::bundle("不是有效的同步包"))?,
                );
            }
            _ => {}
        }
    }

    let props = props.ok_or_else(|| SyncError::bundle("不是有效的同步包"))?;
    let format = props
        .get(KEY_FORMAT)
        .and_then(|s| s.parse::<i32>().ok())
        .ok_or_else(|| SyncError::bundle("不是有效的同步包"))?;
    if format > FORMAT_VERSION {
        return Err(SyncError::bundle("这个同步包来自更新的版本"));
    }
    if format == sync_bundle::FORMAT_VERSION {
        let contents = sync_bundle::read_v1(raw)?;
        let manifest = manifest_of(&contents.snapshot, contents.meta.clone());
        return Ok(AutoReadResult::LegacyFull { contents, manifest });
    }

    let base_hash = props
        .get(KEY_BASE_HASH)
        .filter(|s| !s.trim().is_empty())
        .cloned()
        .ok_or_else(|| SyncError::bundle("同步清单缺少 baseHash"))?;
    let learned_hash = props
        .get(KEY_LEARNED_HASH)
        .filter(|s| !s.trim().is_empty())
        .cloned()
        .ok_or_else(|| SyncError::bundle("同步清单缺少 learnedHash"))?;
    let raw_dicts = dicts_manifest.ok_or_else(|| SyncError::bundle("同步清单缺少词库表"))?;

    let mut dictionaries = Vec::new();
    for line in raw_dicts.lines() {
        if line.trim().is_empty() {
            continue;
        }
        let fields: Vec<&str> = line.split('\t').collect();
        if fields.len() < 6 {
            return Err(SyncError::bundle("词库清单格式不对"));
        }
        let id = fields[0];
        if !sync_bundle::is_safe_id(id) {
            return Err(SyncError::bundle("词库 id 不合法"));
        }
        if dictionaries.len() >= MAX_DICTIONARIES {
            return Err(SyncError::bundle("同步清单里词库太多"));
        }
        dictionaries.push(SyncDictManifest {
            id: id.to_string(),
            title: fields[1].to_string(),
            summary: fields[2].to_string(),
            license: fields[3].to_string(),
            enabled: fields[4] == "1",
            entries_hash: if fields[5].trim().is_empty() {
                EMPTY_HASH.to_string()
            } else {
                fields[5].to_string()
            },
        });
    }
    dictionaries.sort_by(|a, b| user_words::cmp_utf16(&a.id, &b.id));
    let mut seen_d = HashSet::new();
    dictionaries.retain(|d| seen_d.insert(d.id.clone()));

    let mut stats_months = Vec::new();
    if let Some(raw_stats) = stats_manifest {
        for line in raw_stats.lines() {
            if line.trim().is_empty() {
                continue;
            }
            let fields: Vec<&str> = line.split('\t').collect();
            if fields.len() < 2 {
                return Err(SyncError::bundle("输入统计清单格式不对"));
            }
            let month = fields[0];
            if !typing_stats::is_valid_month(month) {
                return Err(SyncError::bundle("输入统计月份不合法"));
            }
            stats_months.push(SyncStatsManifest {
                month: month.to_string(),
                hash: if fields[1].trim().is_empty() {
                    EMPTY_HASH.to_string()
                } else {
                    fields[1].to_string()
                },
            });
        }
    }
    stats_months.sort_by(|a, b| user_words::cmp_utf16(&a.month, &b.month));
    let mut seen_s = HashSet::new();
    stats_months.retain(|s| seen_s.insert(s.month.clone()));

    let meta = SyncMeta {
        created_at: props
            .get(KEY_CREATED)
            .and_then(|s| s.parse::<i64>().ok())
            .unwrap_or(0),
        device: props.get(KEY_DEVICE).cloned().unwrap_or_default(),
        name: props.get(KEY_NAME).cloned().unwrap_or_default(),
    };

    let opt_hash = |key: &str| -> String {
        props
            .get(key)
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .map(|s| s.to_string())
            .unwrap_or_else(|| EMPTY_HASH.to_string())
    };

    Ok(AutoReadResult::Sharded(SyncManifest {
        base_hash,
        learned_hash,
        dictionaries,
        meta,
        stats_months,
        pairs_zh_hash: opt_hash(KEY_PAIRS_ZH_HASH),
        en_learned_hash: opt_hash(KEY_EN_LEARNED_HASH),
        recent_hash: opt_hash(KEY_RECENT_HASH),
        blocked_hash: opt_hash(KEY_BLOCKED_HASH),
        quick_phrases_hash: opt_hash(KEY_QUICK_PHRASES_HASH),
    }))
}

struct ReconcileAcc {
    shards_to_upload: HashMap<String, Vec<UserWordEntry>>,
    shards_upload_order: Vec<String>,
    stats_to_upload: HashMap<String, Vec<TypingStats>>,
    stats_upload_order: Vec<String>,
    intel_to_upload: HashMap<String, String>,
    intel_upload_order: Vec<String>,
    remote_to_delete: Vec<String>,
    remote_delete_set: HashSet<String>,
    base_to_save: HashMap<String, Vec<UserWordEntry>>,
    base_save_order: Vec<String>,
    base_stats_to_save: HashMap<String, Vec<TypingStats>>,
    base_stats_order: Vec<String>,
    base_intel_to_save: HashMap<String, String>,
    base_intel_order: Vec<String>,
    base_to_delete: Vec<String>,
    base_delete_set: HashSet<String>,
    updated_dictionaries: HashMap<String, Vec<UserWordEntry>>,
    updated_stats_months: HashMap<String, Vec<TypingStats>>,
    updated_intel_shards: HashMap<String, String>,
    local_shards_cache: HashMap<String, Vec<UserWordEntry>>,
    local_stats_cache: HashMap<String, Vec<TypingStats>>,
    local_intel_cache: HashMap<String, String>,
    downloaded: usize,
    uploaded: usize,
    skipped: usize,
}

impl ReconcileAcc {
    fn new() -> Self {
        Self {
            shards_to_upload: HashMap::new(),
            shards_upload_order: Vec::new(),
            stats_to_upload: HashMap::new(),
            stats_upload_order: Vec::new(),
            intel_to_upload: HashMap::new(),
            intel_upload_order: Vec::new(),
            remote_to_delete: Vec::new(),
            remote_delete_set: HashSet::new(),
            base_to_save: HashMap::new(),
            base_save_order: Vec::new(),
            base_stats_to_save: HashMap::new(),
            base_stats_order: Vec::new(),
            base_intel_to_save: HashMap::new(),
            base_intel_order: Vec::new(),
            base_to_delete: Vec::new(),
            base_delete_set: HashSet::new(),
            updated_dictionaries: HashMap::new(),
            updated_stats_months: HashMap::new(),
            updated_intel_shards: HashMap::new(),
            local_shards_cache: HashMap::new(),
            local_stats_cache: HashMap::new(),
            local_intel_cache: HashMap::new(),
            downloaded: 0,
            uploaded: 0,
            skipped: 0,
        }
    }

    fn push_upload(&mut self, id: &str, entries: Vec<UserWordEntry>) {
        if !self.shards_to_upload.contains_key(id) {
            self.shards_upload_order.push(id.to_string());
        }
        self.shards_to_upload.insert(id.to_string(), entries);
    }

    fn push_stats_upload(&mut self, id: &str, days: Vec<TypingStats>) {
        if !self.stats_to_upload.contains_key(id) {
            self.stats_upload_order.push(id.to_string());
        }
        self.stats_to_upload.insert(id.to_string(), days);
    }

    fn push_intel_upload(&mut self, id: &str, text: String) {
        if !self.intel_to_upload.contains_key(id) {
            self.intel_upload_order.push(id.to_string());
        }
        self.intel_to_upload.insert(id.to_string(), text);
    }

    fn push_base_save(&mut self, id: &str, entries: Vec<UserWordEntry>) {
        if !self.base_to_save.contains_key(id) {
            self.base_save_order.push(id.to_string());
        }
        self.base_to_save.insert(id.to_string(), entries);
    }

    fn push_base_stats_save(&mut self, id: &str, days: Vec<TypingStats>) {
        if !self.base_stats_to_save.contains_key(id) {
            self.base_stats_order.push(id.to_string());
        }
        self.base_stats_to_save.insert(id.to_string(), days);
    }

    fn push_base_intel_save(&mut self, id: &str, text: String) {
        if !self.base_intel_to_save.contains_key(id) {
            self.base_intel_order.push(id.to_string());
        }
        self.base_intel_to_save.insert(id.to_string(), text);
    }

    fn read_local_intel<F8: FnMut(&str) -> String>(
        &mut self,
        shard_id: &str,
        loader: &mut F8,
    ) -> String {
        if let Some(v) = self.local_intel_cache.get(shard_id) {
            return v.clone();
        }
        let v = personal_intel::canonical_intel_text(shard_id, &loader(shard_id));
        self.local_intel_cache
            .insert(shard_id.to_string(), v.clone());
        v
    }

    #[allow(clippy::too_many_arguments)]
    fn reconcile_intel_shard<F7, F8, F9>(
        &mut self,
        shard_id: &str,
        b_hash: Option<&str>,
        l_hash: &str,
        r_hash: &str,
        remote_is_legacy: bool,
        existing_remote: Option<&HashSet<String>>,
        load_base_intel: &mut F7,
        load_local_intel: &mut F8,
        fetch_remote_intel: &mut F9,
    ) -> Result<String>
    where
        F7: FnMut(&str) -> Option<String>,
        F8: FnMut(&str) -> String,
        F9: FnMut(&str) -> Result<Option<String>>,
    {
        // Unused optional intelligence shard: preserve exact skippedShards count for legacy v2 clients.
        if b_hash.unwrap_or(EMPTY_HASH) == EMPTY_HASH
            && l_hash == EMPTY_HASH
            && r_hash == EMPTY_HASH
        {
            return Ok(EMPTY_HASH.to_string());
        }
        let remote_missing = |hash: &str| -> bool {
            if hash == EMPTY_HASH {
                return false;
            }
            if remote_is_legacy {
                return true;
            }
            existing_remote
                .map(|ids| !ids.contains(shard_id))
                .unwrap_or(false)
        };
        let remote_trusted_fn = |text: &str, rh: &str| -> bool {
            remote_is_legacy || personal_intel::intel_shard_hash(shard_id, text) == rh
        };

        if l_hash == r_hash {
            let force_upload = remote_missing(l_hash);
            let need_base_save = b_hash != Some(l_hash);
            if l_hash == EMPTY_HASH {
                if need_base_save {
                    self.push_base_delete(shard_id);
                }
                self.skipped += 1;
            } else if force_upload || need_base_save {
                let text = self.read_local_intel(shard_id, load_local_intel);
                if force_upload {
                    self.push_intel_upload(shard_id, text.clone());
                    self.uploaded += 1;
                } else {
                    self.skipped += 1;
                }
                if need_base_save {
                    self.push_base_intel_save(shard_id, text);
                }
            } else {
                self.skipped += 1;
            }
            return Ok(l_hash.to_string());
        }

        if Some(r_hash) == b_hash || (b_hash.is_none() && r_hash == EMPTY_HASH) {
            if l_hash == EMPTY_HASH {
                if r_hash != EMPTY_HASH && !remote_is_legacy {
                    self.push_remote_delete(shard_id);
                }
                self.push_base_delete(shard_id);
                self.skipped += 1;
            } else {
                let text = self.read_local_intel(shard_id, load_local_intel);
                self.push_base_intel_save(shard_id, text.clone());
                self.push_intel_upload(shard_id, text);
                self.uploaded += 1;
            }
            return Ok(l_hash.to_string());
        }

        let mut prefetched_remote: Option<String> = None;
        if Some(l_hash) == b_hash || (b_hash.is_none() && l_hash == EMPTY_HASH) {
            let text = if r_hash == EMPTY_HASH {
                self.skipped += 1;
                String::new()
            } else {
                self.downloaded += 1;
                fetch_remote_intel(shard_id)?
                    .ok_or_else(|| SyncError::bundle(format!("远端缺少个人智能分片：{}", shard_id)))?
            };
            let canonical_remote = personal_intel::canonical_intel_text(shard_id, &text);
            if remote_trusted_fn(&canonical_remote, r_hash) {
                if r_hash == EMPTY_HASH {
                    self.push_base_delete(shard_id);
                } else {
                    self.push_base_intel_save(shard_id, canonical_remote.clone());
                    if remote_missing(r_hash) {
                        self.push_intel_upload(shard_id, canonical_remote.clone());
                        self.uploaded += 1;
                    }
                }
                self.updated_intel_shards
                    .insert(shard_id.to_string(), canonical_remote);
                return Ok(r_hash.to_string());
            }
            prefetched_remote = Some(canonical_remote);
        }

        let l_text = if l_hash == EMPTY_HASH {
            String::new()
        } else {
            self.read_local_intel(shard_id, load_local_intel)
        };
        let had_prefetch = prefetched_remote.is_some();
        let r_text = match prefetched_remote {
            Some(v) => v,
            None => {
                if r_hash == EMPTY_HASH {
                    String::new()
                } else {
                    self.downloaded += 1;
                    let raw = fetch_remote_intel(shard_id)?.ok_or_else(|| {
                        SyncError::bundle(format!("远端缺少个人智能分片：{}", shard_id))
                    })?;
                    personal_intel::canonical_intel_text(shard_id, &raw)
                }
            }
        };
        let remote_trusted = !had_prefetch && remote_trusted_fn(&r_text, r_hash);
        let loaded_base = match b_hash {
            Some(bh) if remote_trusted && bh != EMPTY_HASH => load_base_intel(shard_id),
            _ => None,
        };
        let missing_base_file =
            matches!(b_hash, Some(bh) if bh != EMPTY_HASH) && loaded_base.is_none();
        let b_text = loaded_base.unwrap_or_default();
        let merged_text = sync_merge::merge_intel_shard_text(shard_id, &b_text, &l_text, &r_text);
        let m_hash = personal_intel::intel_shard_hash(shard_id, &merged_text);
        if m_hash == EMPTY_HASH {
            if r_hash != EMPTY_HASH && !remote_is_legacy {
                self.push_remote_delete(shard_id);
            }
            if b_hash != Some(EMPTY_HASH) {
                self.push_base_delete(shard_id);
            }
        } else {
            if m_hash != r_hash || !remote_trusted || remote_missing(&m_hash) {
                self.push_intel_upload(shard_id, merged_text.clone());
                self.uploaded += 1;
            }
            if Some(m_hash.as_str()) != b_hash || missing_base_file {
                self.push_base_intel_save(shard_id, merged_text.clone());
            }
        }
        if m_hash != l_hash {
            self.updated_intel_shards
                .insert(shard_id.to_string(), merged_text);
        }
        Ok(m_hash)
    }

    fn push_base_delete(&mut self, id: &str) {
        if self.base_delete_set.insert(id.to_string()) {
            self.base_to_delete.push(id.to_string());
        }
    }

    fn push_remote_delete(&mut self, id: &str) {
        if self.remote_delete_set.insert(id.to_string()) {
            self.remote_to_delete.push(id.to_string());
        }
    }

    fn read_local<F2: FnMut(&str) -> Vec<UserWordEntry>>(
        &mut self,
        shard_id: &str,
        loader: &mut F2,
    ) -> Vec<UserWordEntry> {
        if let Some(v) = self.local_shards_cache.get(shard_id) {
            return v.clone();
        }
        let v = loader(shard_id);
        self.local_shards_cache
            .insert(shard_id.to_string(), v.clone());
        v
    }

    fn read_local_stats<F5: FnMut(&str) -> Vec<TypingStats>>(
        &mut self,
        month: &str,
        loader: &mut F5,
    ) -> Vec<TypingStats> {
        let key = stats_shard_id(month);
        if let Some(v) = self.local_stats_cache.get(&key) {
            return v.clone();
        }
        let v = loader(month);
        self.local_stats_cache.insert(key, v.clone());
        v
    }

    fn get_remote_entries<F3: FnMut(&str) -> Result<Option<Vec<UserWordEntry>>>>(
        &mut self,
        shard_id: &str,
        dict_id: Option<&str>,
        legacy_snapshot: Option<&SyncSnapshot>,
        legacy_dicts: &HashMap<&str, &[UserWordEntry]>,
        fetch: &mut F3,
    ) -> Result<Vec<UserWordEntry>> {
        if let Some(snap) = legacy_snapshot {
            return Ok(match shard_id {
                BASE_SHARD_ID => snap.base.clone(),
                LEARNED_SHARD_ID => snap.learned.clone(),
                _ => dict_id
                    .and_then(|id| legacy_dicts.get(id).copied())
                    .map(|s| s.to_vec())
                    .unwrap_or_default(),
            });
        }
        self.downloaded += 1;
        fetch(shard_id)?
            .ok_or_else(|| SyncError::bundle(format!("远端缺少词库分片：{}", shard_id)))
    }

    fn get_remote_stats<F6: FnMut(&str) -> Result<Option<Vec<TypingStats>>>>(
        &mut self,
        shard_id: &str,
        month: &str,
        legacy_snapshot: Option<&SyncSnapshot>,
        fetch: &mut F6,
    ) -> Result<Vec<TypingStats>> {
        if let Some(snap) = legacy_snapshot {
            let prefix = format!("{}-", month);
            return Ok(snap
                .typing_stats
                .iter()
                .filter(|d| d.date.starts_with(&prefix))
                .cloned()
                .collect());
        }
        self.downloaded += 1;
        fetch(shard_id)?
            .ok_or_else(|| SyncError::bundle(format!("远端缺少输入统计分片：{}", shard_id)))
    }

    #[allow(clippy::too_many_arguments)]
    fn reconcile_word_shard<F1, F2, F3>(
        &mut self,
        shard_id: &str,
        b_hash: Option<&str>,
        l_hash: &str,
        r_hash: &str,
        dict_id: Option<&str>,
        remote_is_legacy: bool,
        existing_remote: Option<&HashSet<String>>,
        legacy_snapshot: Option<&SyncSnapshot>,
        legacy_dicts: &HashMap<&str, &[UserWordEntry]>,
        load_base_shard: &mut F1,
        load_local_shard: &mut F2,
        fetch_remote_shard: &mut F3,
    ) -> Result<(String, Option<Vec<UserWordEntry>>)>
    where
        F1: FnMut(&str) -> Option<Vec<UserWordEntry>>,
        F2: FnMut(&str) -> Vec<UserWordEntry>,
        F3: FnMut(&str) -> Result<Option<Vec<UserWordEntry>>>,
    {
        let remote_missing = |hash: &str| -> bool {
            if hash == EMPTY_HASH {
                return false;
            }
            if remote_is_legacy {
                return true;
            }
            existing_remote
                .map(|ids| !ids.contains(shard_id))
                .unwrap_or(false)
        };
        let remote_trusted_fn = |entries: &[UserWordEntry], rh: &str| -> bool {
            remote_is_legacy || canonical_entries_hash(entries) == rh
        };

        if l_hash == r_hash {
            let force_upload = remote_missing(l_hash);
            let need_base_save = b_hash != Some(l_hash);
            if l_hash == EMPTY_HASH {
                if need_base_save {
                    self.push_base_delete(shard_id);
                }
                self.skipped += 1;
            } else if force_upload || need_base_save {
                let entries = self.read_local(shard_id, load_local_shard);
                if force_upload {
                    self.push_upload(shard_id, entries.clone());
                    self.uploaded += 1;
                } else {
                    self.skipped += 1;
                }
                if need_base_save {
                    self.push_base_save(shard_id, entries);
                }
            } else {
                self.skipped += 1;
            }
            return Ok((l_hash.to_string(), None));
        }

        if Some(r_hash) == b_hash || (b_hash.is_none() && r_hash == EMPTY_HASH) {
            if l_hash == EMPTY_HASH {
                if r_hash != EMPTY_HASH && !remote_is_legacy {
                    self.push_remote_delete(shard_id);
                }
                self.push_base_delete(shard_id);
                self.skipped += 1;
            } else {
                let entries = self.read_local(shard_id, load_local_shard);
                self.push_base_save(shard_id, entries.clone());
                self.push_upload(shard_id, entries);
                self.uploaded += 1;
            }
            return Ok((l_hash.to_string(), None));
        }

        let mut prefetched_remote: Option<Vec<UserWordEntry>> = None;
        if Some(l_hash) == b_hash || (b_hash.is_none() && l_hash == EMPTY_HASH) {
            let entries = if r_hash == EMPTY_HASH {
                self.skipped += 1;
                Vec::new()
            } else {
                self.get_remote_entries(
                    shard_id,
                    dict_id,
                    legacy_snapshot,
                    legacy_dicts,
                    fetch_remote_shard,
                )?
            };
            if remote_trusted_fn(&entries, r_hash) {
                if r_hash == EMPTY_HASH {
                    self.push_base_delete(shard_id);
                } else {
                    self.push_base_save(shard_id, entries.clone());
                    if remote_missing(r_hash) {
                        self.push_upload(shard_id, entries.clone());
                        self.uploaded += 1;
                    }
                }
                return Ok((r_hash.to_string(), Some(entries)));
            }
            prefetched_remote = Some(entries);
        }

        let l_entries = if l_hash == EMPTY_HASH {
            Vec::new()
        } else {
            self.read_local(shard_id, load_local_shard)
        };
        let had_prefetch = prefetched_remote.is_some();
        let r_entries = match prefetched_remote {
            Some(v) => v,
            None => {
                if r_hash == EMPTY_HASH {
                    Vec::new()
                } else {
                    self.get_remote_entries(
                        shard_id,
                        dict_id,
                        legacy_snapshot,
                        legacy_dicts,
                        fetch_remote_shard,
                    )?
                }
            }
        };
        let remote_trusted = !had_prefetch && remote_trusted_fn(&r_entries, r_hash);
        let loaded_base = match b_hash {
            Some(bh) if remote_trusted && bh != EMPTY_HASH => load_base_shard(shard_id),
            _ => None,
        };
        let missing_base_file =
            matches!(b_hash, Some(bh) if bh != EMPTY_HASH) && loaded_base.is_none();
        let b_entries = loaded_base.unwrap_or_default();
        let merged_entries = sync_merge::merge_entries(&b_entries, &l_entries, &r_entries);
        let m_hash = canonical_entries_hash(&merged_entries);
        if m_hash == EMPTY_HASH {
            if r_hash != EMPTY_HASH && !remote_is_legacy {
                self.push_remote_delete(shard_id);
            }
            if b_hash != Some(EMPTY_HASH) {
                self.push_base_delete(shard_id);
            }
        } else {
            if m_hash != r_hash || !remote_trusted || remote_missing(&m_hash) {
                self.push_upload(shard_id, merged_entries.clone());
                self.uploaded += 1;
            }
            if Some(m_hash.as_str()) != b_hash || missing_base_file {
                self.push_base_save(shard_id, merged_entries.clone());
            }
        }
        let new_local = if m_hash != l_hash {
            Some(merged_entries)
        } else {
            None
        };
        Ok((m_hash, new_local))
    }

    #[allow(clippy::too_many_arguments)]
    fn merge_stats_month<F4, F5, F6>(
        &mut self,
        month: &str,
        shard_id: &str,
        has_base_manifest: bool,
        b_hash: Option<&str>,
        l_hash: &str,
        r_hash: &str,
        prefetched: Option<Vec<TypingStats>>,
        remote_is_legacy: bool,
        existing_remote: Option<&HashSet<String>>,
        legacy_snapshot: Option<&SyncSnapshot>,
        load_base_stats_shard: &mut F4,
        load_local_stats_shard: &mut F5,
        fetch_remote_stats_shard: &mut F6,
    ) -> Result<String>
    where
        F4: FnMut(&str) -> Option<Vec<TypingStats>>,
        F5: FnMut(&str) -> Vec<TypingStats>,
        F6: FnMut(&str) -> Result<Option<Vec<TypingStats>>>,
    {
        let remote_missing = |hash: &str| -> bool {
            if hash == EMPTY_HASH {
                return false;
            }
            if remote_is_legacy {
                return true;
            }
            existing_remote
                .map(|ids| !ids.contains(shard_id))
                .unwrap_or(false)
        };
        let had_prefetch = prefetched.is_some();
        let remote_days = match prefetched {
            Some(v) => v,
            None => {
                if r_hash == EMPTY_HASH {
                    Vec::new()
                } else {
                    self.get_remote_stats(shard_id, month, legacy_snapshot, fetch_remote_stats_shard)?
                }
            }
        };
        let local_days = if l_hash == EMPTY_HASH {
            Vec::new()
        } else {
            self.read_local_stats(month, load_local_stats_shard)
        };
        let remote_trusted =
            !had_prefetch && (remote_is_legacy || stats_shard_hash(&remote_days) == r_hash);
        let mut unknown_base = !has_base_manifest || !remote_trusted;
        let base_days = match b_hash {
            Some(bh) if !unknown_base && bh != EMPTY_HASH => match load_base_stats_shard(shard_id) {
                Some(v) => v,
                None => {
                    unknown_base = true;
                    Vec::new()
                }
            },
            _ => Vec::new(),
        };
        let merged = typing_stats::merge_month(&base_days, &local_days, &remote_days, unknown_base);
        let m_hash = stats_shard_hash(&merged);
        if m_hash != l_hash {
            self.updated_stats_months
                .insert(month.to_string(), merged.clone());
        }
        if m_hash == EMPTY_HASH {
            if r_hash != EMPTY_HASH && !remote_is_legacy {
                self.push_remote_delete(shard_id);
            }
            if b_hash.is_some() {
                self.push_base_delete(shard_id);
            }
        } else {
            if m_hash != r_hash || !remote_trusted || remote_missing(&m_hash) {
                self.push_stats_upload(shard_id, merged.clone());
                self.uploaded += 1;
            }
            if Some(m_hash.as_str()) != b_hash || unknown_base {
                self.push_base_stats_save(shard_id, merged);
            }
        }
        Ok(m_hash)
    }

    fn into_plan(
        mut self,
        merged_manifest: SyncManifest,
        merged_hash: String,
        need_manifest_upload: bool,
        need_base_manifest_save: bool,
        new_base: Option<Vec<UserWordEntry>>,
        new_learned: Option<Vec<UserWordEntry>>,
        dictionaries: Vec<SyncDictManifest>,
        dictionaries_changed: bool,
    ) -> ReconcilePlan {
        let mut local_delta = SyncLocalDelta {
            new_base,
            new_learned,
            updated_dictionaries: self.updated_dictionaries,
            dictionaries,
            dictionaries_changed,
            updated_stats_months: self.updated_stats_months,
            new_pairs_zh: None,
            new_en_learned: None,
            new_recent: None,
            new_blocked: None,
            new_quick_phrases: None,
        };
        for (shard_id, text) in &self.updated_intel_shards {
            PersonalIntelRepository::assign_delta_from_text(&mut local_delta, shard_id, text);
        }
        ReconcilePlan {
            merged_manifest,
            merged_hash,
            shards_to_upload: self
                .shards_upload_order
                .into_iter()
                .filter_map(|k| self.shards_to_upload.remove(&k).map(|v| (k, v)))
                .collect(),
            stats_shards_to_upload: self
                .stats_upload_order
                .into_iter()
                .filter_map(|k| self.stats_to_upload.remove(&k).map(|v| (k, v)))
                .collect(),
            intel_shards_to_upload: self
                .intel_upload_order
                .into_iter()
                .filter_map(|k| self.intel_to_upload.remove(&k).map(|v| (k, v)))
                .collect(),
            remote_shards_to_delete: self.remote_to_delete,
            need_manifest_upload,
            local_delta,
            base_shards_to_save: self
                .base_save_order
                .into_iter()
                .filter_map(|k| self.base_to_save.remove(&k).map(|v| (k, v)))
                .collect(),
            base_stats_shards_to_save: self
                .base_stats_order
                .into_iter()
                .filter_map(|k| self.base_stats_to_save.remove(&k).map(|v| (k, v)))
                .collect(),
            base_intel_shards_to_save: self
                .base_intel_order
                .into_iter()
                .filter_map(|k| self.base_intel_to_save.remove(&k).map(|v| (k, v)))
                .collect(),
            base_shards_to_delete: self.base_to_delete,
            need_base_manifest_save,
            downloaded_shards: self.downloaded,
            uploaded_shards: self.uploaded,
            skipped_shards: self.skipped,
        }
    }
}

#[allow(clippy::too_many_arguments, dead_code)]
pub fn reconcile<F1, F2, F3, F4, F5, F6>(
    base_manifest: Option<&SyncManifest>,
    local_manifest: &SyncManifest,
    remote_auto: Option<&AutoReadResult>,
    meta: SyncMeta,
    existing_remote_shard_ids: Option<&HashSet<String>>,
    load_base_shard: F1,
    load_local_shard: F2,
    fetch_remote_shard: F3,
    load_base_stats_shard: F4,
    load_local_stats_shard: F5,
    fetch_remote_stats_shard: F6,
) -> Result<ReconcilePlan>
where
    F1: FnMut(&str) -> Option<Vec<UserWordEntry>>,
    F2: FnMut(&str) -> Vec<UserWordEntry>,
    F3: FnMut(&str) -> Result<Option<Vec<UserWordEntry>>>,
    F4: FnMut(&str) -> Option<Vec<TypingStats>>,
    F5: FnMut(&str) -> Vec<TypingStats>,
    F6: FnMut(&str) -> Result<Option<Vec<TypingStats>>>,
{
    reconcile_inner(
        base_manifest,
        local_manifest,
        remote_auto,
        meta,
        existing_remote_shard_ids,
        false,
        load_base_shard,
        load_local_shard,
        fetch_remote_shard,
        load_base_stats_shard,
        load_local_stats_shard,
        fetch_remote_stats_shard,
        |_| None,
        |_| String::new(),
        |_| Ok(None),
    )
}

#[allow(clippy::too_many_arguments)]
pub fn reconcile_with_intel<F1, F2, F3, F4, F5, F6, F7, F8, F9>(
    base_manifest: Option<&SyncManifest>,
    local_manifest: &SyncManifest,
    remote_auto: Option<&AutoReadResult>,
    meta: SyncMeta,
    existing_remote_shard_ids: Option<&HashSet<String>>,
    load_base_shard: F1,
    load_local_shard: F2,
    fetch_remote_shard: F3,
    load_base_stats_shard: F4,
    load_local_stats_shard: F5,
    fetch_remote_stats_shard: F6,
    load_base_intel_shard: F7,
    load_local_intel_shard: F8,
    fetch_remote_intel_shard: F9,
) -> Result<ReconcilePlan>
where
    F1: FnMut(&str) -> Option<Vec<UserWordEntry>>,
    F2: FnMut(&str) -> Vec<UserWordEntry>,
    F3: FnMut(&str) -> Result<Option<Vec<UserWordEntry>>>,
    F4: FnMut(&str) -> Option<Vec<TypingStats>>,
    F5: FnMut(&str) -> Vec<TypingStats>,
    F6: FnMut(&str) -> Result<Option<Vec<TypingStats>>>,
    F7: FnMut(&str) -> Option<String>,
    F8: FnMut(&str) -> String,
    F9: FnMut(&str) -> Result<Option<String>>,
{
    reconcile_inner(
        base_manifest,
        local_manifest,
        remote_auto,
        meta,
        existing_remote_shard_ids,
        true,
        load_base_shard,
        load_local_shard,
        fetch_remote_shard,
        load_base_stats_shard,
        load_local_stats_shard,
        fetch_remote_stats_shard,
        load_base_intel_shard,
        load_local_intel_shard,
        fetch_remote_intel_shard,
    )
}

#[allow(clippy::too_many_arguments)]
fn reconcile_inner<F1, F2, F3, F4, F5, F6, F7, F8, F9>(
    base_manifest: Option<&SyncManifest>,
    local_manifest: &SyncManifest,
    remote_auto: Option<&AutoReadResult>,
    meta: SyncMeta,
    existing_remote_shard_ids: Option<&HashSet<String>>,
    intel_sync_enabled: bool,
    mut load_base_shard: F1,
    mut load_local_shard: F2,
    mut fetch_remote_shard: F3,
    mut load_base_stats_shard: F4,
    mut load_local_stats_shard: F5,
    mut fetch_remote_stats_shard: F6,
    mut load_base_intel_shard: F7,
    mut load_local_intel_shard: F8,
    mut fetch_remote_intel_shard: F9,
) -> Result<ReconcilePlan>
where
    F1: FnMut(&str) -> Option<Vec<UserWordEntry>>,
    F2: FnMut(&str) -> Vec<UserWordEntry>,
    F3: FnMut(&str) -> Result<Option<Vec<UserWordEntry>>>,
    F4: FnMut(&str) -> Option<Vec<TypingStats>>,
    F5: FnMut(&str) -> Vec<TypingStats>,
    F6: FnMut(&str) -> Result<Option<Vec<TypingStats>>>,
    F7: FnMut(&str) -> Option<String>,
    F8: FnMut(&str) -> String,
    F9: FnMut(&str) -> Result<Option<String>>,
{
    let mut acc = ReconcileAcc::new();

    if remote_auto.is_none() {
        let need_upload = !local_manifest.is_empty();
        if need_upload {
            if local_manifest.base_hash != EMPTY_HASH {
                let entries = acc.read_local(BASE_SHARD_ID, &mut load_local_shard);
                if base_manifest.map(|m| m.base_hash.as_str())
                    != Some(local_manifest.base_hash.as_str())
                {
                    acc.push_base_save(BASE_SHARD_ID, entries.clone());
                }
                acc.push_upload(BASE_SHARD_ID, entries);
                acc.uploaded += 1;
            } else {
                acc.skipped += 1;
            }
            if local_manifest.learned_hash != EMPTY_HASH {
                let entries = acc.read_local(LEARNED_SHARD_ID, &mut load_local_shard);
                if base_manifest.map(|m| m.learned_hash.as_str())
                    != Some(local_manifest.learned_hash.as_str())
                {
                    acc.push_base_save(LEARNED_SHARD_ID, entries.clone());
                }
                acc.push_upload(LEARNED_SHARD_ID, entries);
                acc.uploaded += 1;
            } else {
                acc.skipped += 1;
            }
            let base_dicts: HashMap<&str, &SyncDictManifest> = base_manifest
                .map(|m| m.dictionaries.iter().map(|d| (d.id.as_str(), d)).collect())
                .unwrap_or_default();
            for dict in &local_manifest.dictionaries {
                let shard_id = dict_shard_id(&dict.id);
                if dict.entries_hash != EMPTY_HASH {
                    let entries = acc.read_local(&shard_id, &mut load_local_shard);
                    if base_dicts
                        .get(dict.id.as_str())
                        .map(|d| d.entries_hash.as_str())
                        != Some(dict.entries_hash.as_str())
                    {
                        acc.push_base_save(&shard_id, entries.clone());
                    }
                    acc.push_upload(&shard_id, entries);
                    acc.uploaded += 1;
                } else {
                    acc.skipped += 1;
                }
            }
            let base_stats: HashMap<&str, &SyncStatsManifest> = base_manifest
                .map(|m| {
                    m.stats_months
                        .iter()
                        .map(|s| (s.month.as_str(), s))
                        .collect()
                })
                .unwrap_or_default();
            for stat in &local_manifest.stats_months {
                let shard_id = stats_shard_id(&stat.month);
                if stat.hash != EMPTY_HASH {
                    let days = acc.read_local_stats(&stat.month, &mut load_local_stats_shard);
                    if base_stats.get(stat.month.as_str()).map(|s| s.hash.as_str())
                        != Some(stat.hash.as_str())
                    {
                        acc.push_base_stats_save(&shard_id, days.clone());
                    }
                    acc.push_stats_upload(&shard_id, days);
                    acc.uploaded += 1;
                } else {
                    acc.skipped += 1;
                }
            }
            if intel_sync_enabled {
                for &shard_id in INTEL_SHARD_IDS {
                    let l_hash = local_manifest.intel_hash(shard_id);
                    if l_hash != EMPTY_HASH {
                        let text = acc.read_local_intel(shard_id, &mut load_local_intel_shard);
                        if base_manifest.map(|m| m.intel_hash(shard_id)) != Some(l_hash) {
                            acc.push_base_intel_save(shard_id, text.clone());
                        }
                        acc.push_intel_upload(shard_id, text);
                        acc.uploaded += 1;
                    }
                }
            }
        }
        let mut merged = local_manifest.clone();
        merged.meta = meta;
        let merged_hash = merged.fingerprint();
        let need_base = !merged.content_equals(base_manifest);
        let dicts = merged.dictionaries.clone();
        return Ok(acc.into_plan(
            merged,
            merged_hash,
            need_upload,
            need_base,
            None,
            None,
            dicts,
            false,
        ));
    }

    let remote_auto = remote_auto.unwrap();
    let remote_manifest = remote_auto.manifest();
    let legacy_snapshot = match remote_auto {
        AutoReadResult::LegacyFull { contents, .. } => Some(&contents.snapshot),
        AutoReadResult::Sharded(_) => None,
    };
    let legacy_dicts: HashMap<&str, &[UserWordEntry]> = legacy_snapshot
        .map(|s| {
            s.dictionaries
                .iter()
                .map(|d| (d.id.as_str(), d.entries.as_slice()))
                .collect()
        })
        .unwrap_or_default();
    let remote_is_legacy = legacy_snapshot.is_some();

    let remote_missing_on_server = |shard_id: &str, hash: &str| -> bool {
        if hash == EMPTY_HASH {
            return false;
        }
        if remote_is_legacy {
            return true;
        }
        existing_remote_shard_ids
            .map(|ids| !ids.contains(shard_id))
            .unwrap_or(false)
    };

    let (base_merged_hash, new_base) = acc.reconcile_word_shard(
        BASE_SHARD_ID,
        base_manifest.map(|m| m.base_hash.as_str()),
        &local_manifest.base_hash,
        &remote_manifest.base_hash,
        None,
        remote_is_legacy,
        existing_remote_shard_ids,
        legacy_snapshot,
        &legacy_dicts,
        &mut load_base_shard,
        &mut load_local_shard,
        &mut fetch_remote_shard,
    )?;
    let (learned_merged_hash, new_learned) = acc.reconcile_word_shard(
        LEARNED_SHARD_ID,
        base_manifest.map(|m| m.learned_hash.as_str()),
        &local_manifest.learned_hash,
        &remote_manifest.learned_hash,
        None,
        remote_is_legacy,
        existing_remote_shard_ids,
        legacy_snapshot,
        &legacy_dicts,
        &mut load_base_shard,
        &mut load_local_shard,
        &mut fetch_remote_shard,
    )?;

    let base_dicts: HashMap<&str, &SyncDictManifest> = base_manifest
        .map(|m| m.dictionaries.iter().map(|d| (d.id.as_str(), d)).collect())
        .unwrap_or_default();
    let local_dicts: HashMap<&str, &SyncDictManifest> = local_manifest
        .dictionaries
        .iter()
        .map(|d| (d.id.as_str(), d))
        .collect();
    let remote_dicts: HashMap<&str, &SyncDictManifest> = remote_manifest
        .dictionaries
        .iter()
        .map(|d| (d.id.as_str(), d))
        .collect();

    let mut all_ids: Vec<&str> = Vec::new();
    let mut seen_ids: HashSet<&str> = HashSet::new();
    for map in [&base_dicts, &local_dicts, &remote_dicts] {
        for &id in map.keys() {
            if seen_ids.insert(id) {
                all_ids.push(id);
            }
        }
    }

    let mut merged_dicts = Vec::with_capacity(all_ids.len());
    for id in all_ids {
        let b = base_dicts.get(id).copied();
        let l = local_dicts.get(id).copied();
        let r = remote_dicts.get(id).copied();
        let shard_id = dict_shard_id(id);
        match (l, r) {
            (Some(ld), Some(rd)) => {
                let (m_hash, new_entries) = acc.reconcile_word_shard(
                    &shard_id,
                    b.map(|x| x.entries_hash.as_str()),
                    &ld.entries_hash,
                    &rd.entries_hash,
                    Some(id),
                    remote_is_legacy,
                    existing_remote_shard_ids,
                    legacy_snapshot,
                    &legacy_dicts,
                    &mut load_base_shard,
                    &mut load_local_shard,
                    &mut fetch_remote_shard,
                )?;
                if let Some(e) = new_entries {
                    acc.updated_dictionaries.insert(id.to_string(), e);
                }
                let template = if ld.meta_equals(b) && !rd.meta_equals(b) {
                    rd
                } else {
                    ld
                };
                let enabled = merge_enabled(b.map(|x| x.enabled), ld.enabled, rd.enabled);
                let mut item = template.clone();
                item.enabled = enabled;
                item.entries_hash = m_hash;
                merged_dicts.push(item);
            }
            (Some(ld), None) => {
                if let Some(bd) = b {
                    if ld.meta_equals(Some(bd)) && ld.entries_hash == bd.entries_hash {
                        acc.push_base_delete(&shard_id);
                        acc.skipped += 1;
                        continue;
                    }
                }
                merged_dicts.push(ld.clone());
                if ld.entries_hash == EMPTY_HASH {
                    if b.map(|x| x.entries_hash.as_str() != EMPTY_HASH)
                        .unwrap_or(false)
                    {
                        acc.push_base_delete(&shard_id);
                    }
                    acc.skipped += 1;
                } else {
                    let entries = acc.read_local(&shard_id, &mut load_local_shard);
                    if b.map(|x| x.entries_hash.as_str()) != Some(ld.entries_hash.as_str()) {
                        acc.push_base_save(&shard_id, entries.clone());
                    }
                    acc.push_upload(&shard_id, entries);
                    acc.uploaded += 1;
                }
            }
            (None, Some(rd)) => {
                if let Some(bd) = b {
                    if rd.meta_equals(Some(bd)) && rd.entries_hash == bd.entries_hash {
                        if rd.entries_hash != EMPTY_HASH && !remote_is_legacy {
                            acc.push_remote_delete(&shard_id);
                        }
                        acc.push_base_delete(&shard_id);
                        acc.skipped += 1;
                        continue;
                    }
                }
                let entries = if rd.entries_hash == EMPTY_HASH {
                    acc.skipped += 1;
                    Vec::new()
                } else {
                    acc.get_remote_entries(
                        &shard_id,
                        Some(id),
                        legacy_snapshot,
                        &legacy_dicts,
                        &mut fetch_remote_shard,
                    )?
                };
                let trusted =
                    remote_is_legacy || canonical_entries_hash(&entries) == rd.entries_hash;
                let actual_hash = if trusted {
                    rd.entries_hash.clone()
                } else {
                    canonical_entries_hash(&entries)
                };
                let mut item = rd.clone();
                item.entries_hash = actual_hash.clone();
                merged_dicts.push(item);
                acc.updated_dictionaries
                    .insert(id.to_string(), entries.clone());
                if actual_hash == EMPTY_HASH {
                    acc.push_base_delete(&shard_id);
                } else {
                    acc.push_base_save(&shard_id, entries.clone());
                    if actual_hash != rd.entries_hash
                        || remote_missing_on_server(&shard_id, &actual_hash)
                    {
                        acc.push_upload(&shard_id, entries);
                        acc.uploaded += 1;
                    }
                }
            }
            (None, None) => {
                if b.is_some() {
                    acc.push_base_delete(&shard_id);
                }
            }
        }
    }

    merged_dicts.sort_by(|a, b| user_words::cmp_utf16(&a.id, &b.id));
    let mut seen_md = HashSet::new();
    merged_dicts.retain(|d| seen_md.insert(d.id.clone()));

    let mut sorted_local_dicts = local_manifest.dictionaries.clone();
    sorted_local_dicts.sort_by(|a, b| user_words::cmp_utf16(&a.id, &b.id));
    let mut seen_ld = HashSet::new();
    sorted_local_dicts.retain(|d| seen_ld.insert(d.id.clone()));
    let dictionaries_changed =
        merged_dicts != sorted_local_dicts || !acc.updated_dictionaries.is_empty();

    let base_stats_map: HashMap<&str, &SyncStatsManifest> = base_manifest
        .map(|m| {
            m.stats_months
                .iter()
                .map(|s| (s.month.as_str(), s))
                .collect()
        })
        .unwrap_or_default();
    let local_stats_map: HashMap<&str, &SyncStatsManifest> = local_manifest
        .stats_months
        .iter()
        .map(|s| (s.month.as_str(), s))
        .collect();
    let remote_stats_map: HashMap<&str, &SyncStatsManifest> = remote_manifest
        .stats_months
        .iter()
        .map(|s| (s.month.as_str(), s))
        .collect();

    let mut all_months: Vec<&str> = Vec::new();
    let mut seen_m: HashSet<&str> = HashSet::new();
    for map in [&base_stats_map, &local_stats_map, &remote_stats_map] {
        for &m in map.keys() {
            if seen_m.insert(m) {
                all_months.push(m);
            }
        }
    }
    all_months.sort_by(|a, b| user_words::cmp_utf16(a, b));

    let mut merged_stats_months = Vec::new();
    for month in all_months {
        let shard_id = stats_shard_id(month);
        let b_hash = base_stats_map.get(month).map(|s| s.hash.as_str());
        let l_hash = local_stats_map
            .get(month)
            .map(|s| s.hash.as_str())
            .unwrap_or(EMPTY_HASH);
        let r_hash = remote_stats_map
            .get(month)
            .map(|s| s.hash.as_str())
            .unwrap_or(EMPTY_HASH);

        let merged_hash = if l_hash == r_hash {
            let force_upload = remote_missing_on_server(&shard_id, l_hash);
            let need_base_save = b_hash != Some(l_hash);
            if l_hash == EMPTY_HASH {
                if need_base_save {
                    acc.push_base_delete(&shard_id);
                }
                acc.skipped += 1;
            } else if force_upload || need_base_save {
                let days = acc.read_local_stats(month, &mut load_local_stats_shard);
                if force_upload {
                    acc.push_stats_upload(&shard_id, days.clone());
                    acc.uploaded += 1;
                } else {
                    acc.skipped += 1;
                }
                if need_base_save {
                    acc.push_base_stats_save(&shard_id, days);
                }
            } else {
                acc.skipped += 1;
            }
            l_hash.to_string()
        } else if Some(r_hash) == b_hash || (b_hash.is_none() && r_hash == EMPTY_HASH) {
            if l_hash == EMPTY_HASH {
                if r_hash != EMPTY_HASH && !remote_is_legacy {
                    acc.push_remote_delete(&shard_id);
                }
                acc.push_base_delete(&shard_id);
                acc.skipped += 1;
            } else {
                let days = acc.read_local_stats(month, &mut load_local_stats_shard);
                acc.push_base_stats_save(&shard_id, days.clone());
                acc.push_stats_upload(&shard_id, days);
                acc.uploaded += 1;
            }
            l_hash.to_string()
        } else if Some(l_hash) == b_hash || (b_hash.is_none() && l_hash == EMPTY_HASH) {
            let days = if r_hash == EMPTY_HASH {
                acc.skipped += 1;
                Vec::new()
            } else {
                acc.get_remote_stats(
                    &shard_id,
                    month,
                    legacy_snapshot,
                    &mut fetch_remote_stats_shard,
                )?
            };
            let trusted = remote_is_legacy || stats_shard_hash(&days) == r_hash;
            if trusted {
                acc.updated_stats_months
                    .insert(month.to_string(), days.clone());
                if r_hash == EMPTY_HASH {
                    acc.push_base_delete(&shard_id);
                } else {
                    acc.push_base_stats_save(&shard_id, days.clone());
                    if remote_missing_on_server(&shard_id, r_hash) {
                        acc.push_stats_upload(&shard_id, days);
                        acc.uploaded += 1;
                    }
                }
                r_hash.to_string()
            } else {
                acc.merge_stats_month(
                    month,
                    &shard_id,
                    base_manifest.is_some(),
                    b_hash,
                    l_hash,
                    r_hash,
                    Some(days),
                    remote_is_legacy,
                    existing_remote_shard_ids,
                    legacy_snapshot,
                    &mut load_base_stats_shard,
                    &mut load_local_stats_shard,
                    &mut fetch_remote_stats_shard,
                )?
            }
        } else {
            acc.merge_stats_month(
                month,
                &shard_id,
                base_manifest.is_some(),
                b_hash,
                l_hash,
                r_hash,
                None,
                remote_is_legacy,
                existing_remote_shard_ids,
                legacy_snapshot,
                &mut load_base_stats_shard,
                &mut load_local_stats_shard,
                &mut fetch_remote_stats_shard,
            )?
        };

        if merged_hash != EMPTY_HASH {
            merged_stats_months.push(SyncStatsManifest {
                month: month.to_string(),
                hash: merged_hash,
            });
        }
    }

    let mut merged_manifest = SyncManifest {
        base_hash: base_merged_hash,
        learned_hash: learned_merged_hash,
        dictionaries: merged_dicts.clone(),
        meta,
        stats_months: merged_stats_months,
        pairs_zh_hash: EMPTY_HASH.to_string(),
        en_learned_hash: EMPTY_HASH.to_string(),
        recent_hash: EMPTY_HASH.to_string(),
        blocked_hash: EMPTY_HASH.to_string(),
        quick_phrases_hash: EMPTY_HASH.to_string(),
    };
    for &shard_id in INTEL_SHARD_IDS {
        let r_hash = remote_manifest.intel_hash(shard_id);
        let m_hash = if !intel_sync_enabled {
            r_hash.to_string()
        } else {
            acc.reconcile_intel_shard(
                shard_id,
                base_manifest.map(|m| m.intel_hash(shard_id)),
                local_manifest.intel_hash(shard_id),
                r_hash,
                remote_is_legacy,
                existing_remote_shard_ids,
                &mut load_base_intel_shard,
                &mut load_local_intel_shard,
                &mut fetch_remote_intel_shard,
            )?
        };
        merged_manifest.set_intel_hash(shard_id, m_hash);
    }
    let merged_hash = merged_manifest.fingerprint();
    let need_manifest_upload = remote_is_legacy
        || !merged_manifest.content_equals(Some(remote_manifest))
        || !acc.shards_to_upload.is_empty()
        || !acc.stats_to_upload.is_empty()
        || !acc.intel_to_upload.is_empty()
        || !acc.remote_to_delete.is_empty();
    let need_base_manifest_save = !merged_manifest.content_equals(base_manifest)
        || !acc.base_to_save.is_empty()
        || !acc.base_stats_to_save.is_empty()
        || !acc.base_intel_to_save.is_empty()
        || !acc.base_to_delete.is_empty();

    Ok(acc.into_plan(
        merged_manifest,
        merged_hash,
        need_manifest_upload,
        need_base_manifest_save,
        new_base,
        new_learned,
        merged_dicts,
        dictionaries_changed,
    ))
}

fn merge_enabled(base: Option<bool>, local: bool, remote: bool) -> bool {
    if local == remote {
        local
    } else if Some(local) == base {
        remote
    } else if Some(remote) == base {
        local
    } else {
        local
    }
}
