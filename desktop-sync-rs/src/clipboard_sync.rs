// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::io::{Read, Write};

use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;

use crate::crypto;
use crate::error::{Result, SyncError};

pub const MAX_ENTRIES: usize = 1;
pub const MAX_TOMBSTONES: usize = 30;
pub const MAX_TEXT_CHARS: usize = 20_000;
pub const TOMBSTONE_TTL_MS: i64 = 7 * 24 * 3600 * 1000;
pub const MAX_PAYLOAD_BYTES: usize = 1024 * 1024;
pub const FILE_NAME: &str = "clipboard.zgclip";
pub const CLOUD_ID: &str = "clipboard";
pub const CLOUD_SLOT: &str = "clipboard";

const HEADER: &str = "ZGC1\t1";
const KIND_ENTRY: &str = "E";
const KIND_DELETED: &str = "D";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncClipboardEntry {
    pub text: String,
    pub mime: String,
    pub time: i64,
    pub device: String,
    pub device_name: String,
}

impl SyncClipboardEntry {
    pub fn display_device(&self) -> String {
        let name = self.device_name.trim();
        if !name.is_empty() {
            name.to_string()
        } else {
            self.device.trim().to_string()
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncClipboardTombstone {
    pub key_hash: String,
    pub deleted_at: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SyncClipboardState {
    pub entries: Vec<SyncClipboardEntry>,
    pub deleted: Vec<SyncClipboardTombstone>,
}

pub fn key_hash(text: &str) -> String {
    crypto::sha256_hex(text.as_bytes())
}

pub fn utf16_len(text: &str) -> usize {
    text.encode_utf16().count()
}

pub fn encode(state: &SyncClipboardState) -> Result<Vec<u8>> {
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    writeln!(encoder, "{}", HEADER)?;
    for entry in &state.entries {
        if entry.text.is_empty() || utf16_len(&entry.text) > MAX_TEXT_CHARS {
            continue;
        }
        let mime = if entry.mime.trim().is_empty() {
            "text/plain"
        } else {
            &entry.mime
        };
        if entry.device_name.trim().is_empty() {
            writeln!(
                encoder,
                "{}\t{}\t{}\t{}\t{}",
                KIND_ENTRY,
                entry.time,
                escape(&entry.device),
                escape(mime),
                escape(&entry.text)
            )?;
        } else {
            writeln!(
                encoder,
                "{}\t{}\t{}\t{}\t{}\t{}",
                KIND_ENTRY,
                entry.time,
                escape(&entry.device),
                escape(mime),
                escape(&entry.text),
                escape(entry.device_name.trim())
            )?;
        }
    }
    for tomb in &state.deleted {
        if tomb.key_hash.trim().is_empty() {
            continue;
        }
        writeln!(
            encoder,
            "{}\t{}\t{}",
            KIND_DELETED,
            tomb.deleted_at,
            escape(&tomb.key_hash)
        )?;
    }
    Ok(encoder.finish()?)
}

pub fn decode(bytes: &[u8]) -> Result<SyncClipboardState> {
    if bytes.is_empty() {
        return Err(SyncError::msg("剪贴板同步包为空"));
    }
    let mut decoder = GzDecoder::new(bytes);
    let mut raw = Vec::new();
    let mut buf = [0u8; 4096];
    loop {
        let n = decoder
            .read(&mut buf)
            .map_err(|_| SyncError::msg("剪贴板同步包损坏"))?;
        if n == 0 {
            break;
        }
        if raw.len() + n > MAX_PAYLOAD_BYTES {
            return Err(SyncError::msg("剪贴板同步包太大"));
        }
        raw.extend_from_slice(&buf[..n]);
    }
    let text = String::from_utf8(raw).map_err(|_| SyncError::msg("剪贴板同步包损坏"))?;
    let mut lines = text.lines();
    let header = lines
        .next()
        .ok_or_else(|| SyncError::msg("剪贴板同步包缺少文件头"))?;
    if header != HEADER {
        return Err(SyncError::msg(format!("剪贴板同步包版本不支持：{}", header)));
    }
    let mut entries = Vec::new();
    let mut deleted = Vec::new();
    for line in lines {
        if line.is_empty() {
            continue;
        }
        let parts: Vec<&str> = line.split('\t').collect();
        match parts[0] {
            KIND_ENTRY => {
                if parts.len() < 5 {
                    continue;
                }
                let Ok(time) = parts[1].parse::<i64>() else {
                    continue;
                };
                let device = unescape(parts[2]);
                let raw_mime = unescape(parts[3]);
                let mime = if raw_mime.trim().is_empty() {
                    "text/plain".to_string()
                } else {
                    raw_mime
                };
                let text = unescape(parts[4]);
                let device_name = if parts.len() >= 6 {
                    unescape(parts[5]).trim().to_string()
                } else {
                    String::new()
                };
                if text.is_empty() || utf16_len(&text) > MAX_TEXT_CHARS || time <= 0 {
                    continue;
                }
                entries.push(SyncClipboardEntry {
                    text,
                    mime,
                    time,
                    device,
                    device_name,
                });
            }
            KIND_DELETED => {
                if parts.len() < 3 {
                    continue;
                }
                let Ok(deleted_at) = parts[1].parse::<i64>() else {
                    continue;
                };
                let hash = unescape(parts[2]);
                if !hash.trim().is_empty() && deleted_at > 0 {
                    deleted.push(SyncClipboardTombstone {
                        key_hash: hash,
                        deleted_at,
                    });
                }
            }
            _ => {}
        }
    }
    Ok(SyncClipboardState { entries, deleted })
}

pub fn merge(
    local_entries: &[SyncClipboardEntry],
    local_deleted: &[SyncClipboardTombstone],
    remote: Option<&SyncClipboardState>,
    now: i64,
) -> SyncClipboardState {
    let mut deleted_map: HashMap<String, i64> = HashMap::new();
    let mut record_deleted = |item: &SyncClipboardTombstone| {
        if item.key_hash.trim().is_empty() || item.deleted_at <= 0 {
            return;
        }
        deleted_map
            .entry(item.key_hash.clone())
            .and_modify(|prev| {
                if item.deleted_at > *prev {
                    *prev = item.deleted_at;
                }
            })
            .or_insert(item.deleted_at);
    };
    if let Some(r) = remote {
        for d in &r.deleted {
            record_deleted(d);
        }
    }
    for d in local_deleted {
        record_deleted(d);
    }

    let mut by_hash: HashMap<String, SyncClipboardEntry> = HashMap::new();
    let mut record_entry = |entry: &SyncClipboardEntry| {
        if entry.text.is_empty() || utf16_len(&entry.text) > MAX_TEXT_CHARS || entry.time <= 0 {
            return;
        }
        let hash = key_hash(&entry.text);
        if let Some(&removed_at) = deleted_map.get(&hash) {
            if entry.time <= removed_at {
                return;
            }
        }
        match by_hash.get(&hash) {
            Some(existing)
                if existing.time > entry.time
                    || (existing.time == entry.time && existing.device >= entry.device) => {}
            _ => {
                by_hash.insert(hash, entry.clone());
            }
        }
    };
    if let Some(r) = remote {
        for e in &r.entries {
            record_entry(e);
        }
    }
    for e in local_entries {
        record_entry(e);
    }

    let mut merged_entries: Vec<SyncClipboardEntry> = by_hash.into_values().collect();
    merged_entries.sort_by(|a, b| {
        b.time
            .cmp(&a.time)
            .then_with(|| key_hash(&a.text).cmp(&key_hash(&b.text)))
    });
    merged_entries.truncate(MAX_ENTRIES);

    let min_keep_at = now - TOMBSTONE_TTL_MS;
    let mut merged_deleted: Vec<SyncClipboardTombstone> = deleted_map
        .into_iter()
        .filter(|(_, ts)| *ts >= min_keep_at)
        .map(|(key_hash, deleted_at)| SyncClipboardTombstone {
            key_hash,
            deleted_at,
        })
        .collect();
    merged_deleted.sort_by(|a, b| {
        b.deleted_at
            .cmp(&a.deleted_at)
            .then_with(|| a.key_hash.cmp(&b.key_hash))
    });
    merged_deleted.truncate(MAX_TOMBSTONES);

    SyncClipboardState {
        entries: merged_entries,
        deleted: merged_deleted,
    }
}

fn escape(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for ch in value.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            _ => out.push(ch),
        }
    }
    out
}

fn unescape(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    let mut chars = value.chars();
    while let Some(ch) = chars.next() {
        if ch == '\\' {
            match chars.next() {
                Some('n') => out.push('\n'),
                Some('r') => out.push('\r'),
                Some('t') => out.push('\t'),
                Some('\\') => out.push('\\'),
                Some(other) => out.push(other),
                None => out.push('\\'),
            }
        } else {
            out.push(ch);
        }
    }
    out
}
