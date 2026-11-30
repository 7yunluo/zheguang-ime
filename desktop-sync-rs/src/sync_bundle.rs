// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::io::{Cursor, Read};

use zip::ZipArchive;

use crate::error::{Result, SyncError};
use crate::sync_shards::SyncMeta;
use crate::typing_stats::{self, TypingStats};
use crate::user_words::{self, UserWordEntry};

pub const FORMAT_VERSION: i32 = 1;
pub const MAX_TOTAL_BYTES: u64 = 64 << 20;
const MAX_ENTRIES: usize = 1024;
const MAX_DICTIONARIES: usize = 256;

pub const MANIFEST: &str = "manifest.properties";
const USER_WORDS: &str = "user_words.txt";
const LEARNED: &str = "learned.txt";
pub const DICTS_MANIFEST: &str = "dicts.tsv";
const DICTS_ROOT: &str = "dicts/";
const TYPING_STATS: &str = "typing_stats.txt";

pub const KEY_FORMAT: &str = "zheguang.sync.format";
pub const KEY_CREATED: &str = "zheguang.sync.createdAt";
pub const KEY_DEVICE: &str = "zheguang.sync.device";
pub const KEY_NAME: &str = "zheguang.sync.name";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncDictionary {
    pub id: String,
    pub title: String,
    pub summary: String,
    pub license: String,
    pub enabled: bool,
    pub entries: Vec<UserWordEntry>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SyncSnapshot {
    pub base: Vec<UserWordEntry>,
    pub learned: Vec<UserWordEntry>,
    pub dictionaries: Vec<SyncDictionary>,
    pub typing_stats: Vec<TypingStats>,
}

impl SyncSnapshot {
    pub fn canonical(&self) -> Self {
        let mut dicts = self.dictionaries.clone();
        dicts.sort_by(|a, b| user_words::cmp_utf16(&a.id, &b.id));
        let mut seen = std::collections::HashSet::new();
        let dictionaries = dicts
            .into_iter()
            .filter(|d| seen.insert(d.id.clone()))
            .map(|d| SyncDictionary {
                id: d.id,
                title: d.title,
                summary: d.summary,
                license: d.license,
                enabled: d.enabled,
                entries: user_words::canonical_entries(d.entries),
            })
            .collect();
        Self {
            base: user_words::canonical_entries(self.base.clone()),
            learned: user_words::canonical_entries(self.learned.clone()),
            dictionaries,
            typing_stats: typing_stats::canonical_stats(&self.typing_stats),
        }
    }
}

#[derive(Debug, Clone)]
pub struct BundleContents {
    pub snapshot: SyncSnapshot,
    pub meta: SyncMeta,
}

pub fn is_safe_id(id: &str) -> bool {
    let mut chars = id.chars();
    let Some(first) = chars.next() else {
        return false;
    };
    if !first.is_alphanumeric() {
        return false;
    }
    let mut count = 1usize;
    for ch in chars {
        count += 1;
        if count > 128 {
            return false;
        }
        if !(ch.is_alphanumeric() || matches!(ch, '.' | '_' | '-')) {
            return false;
        }
    }
    true
}

pub fn read_limited<R: Read>(reader: &mut R, limit: u64) -> Result<Vec<u8>> {
    let mut out = Vec::new();
    let mut buf = [0u8; 16 * 1024];
    let mut total = 0u64;
    loop {
        let n = reader.read(&mut buf)?;
        if n == 0 {
            break;
        }
        total += n as u64;
        if total > limit {
            return Err(SyncError::bundle("同步包太大了"));
        }
        out.extend_from_slice(&buf[..n]);
    }
    Ok(out)
}

/// Read a legacy v1 full `.zgsync` zip bundle.
pub fn read_v1(raw: &[u8]) -> Result<BundleContents> {
    let mut archive = ZipArchive::new(Cursor::new(raw))
        .map_err(|_| SyncError::bundle("不是有效的同步包"))?;
    if archive.len() > MAX_ENTRIES {
        return Err(SyncError::bundle("同步包条目太多"));
    }

    let mut manifest: Option<HashMap<String, String>> = None;
    let mut user_words_bytes: Option<Vec<u8>> = None;
    let mut learned_bytes: Option<Vec<u8>> = None;
    let mut dicts_manifest: Option<String> = None;
    let mut typing_stats_bytes: Option<Vec<u8>> = None;
    let mut dict_bytes: HashMap<String, Vec<u8>> = HashMap::new();
    let mut total = 0u64;

    for i in 0..archive.len() {
        let mut entry = archive
            .by_index(i)
            .map_err(|_| SyncError::bundle("不是有效的同步包"))?;
        if entry.is_dir() {
            continue;
        }
        let path = entry.name().to_string();
        let remaining = MAX_TOTAL_BYTES.saturating_sub(total);
        if path == MANIFEST {
            let bytes = read_limited(&mut entry, remaining)?;
            total += bytes.len() as u64;
            let text = String::from_utf8(bytes)
                .map_err(|_| SyncError::bundle("不是有效的同步包"))?;
            manifest = Some(parse_java_properties(&text));
        } else if path == USER_WORDS {
            let bytes = read_limited(&mut entry, remaining)?;
            total += bytes.len() as u64;
            user_words_bytes = Some(bytes);
        } else if path == LEARNED {
            let bytes = read_limited(&mut entry, remaining)?;
            total += bytes.len() as u64;
            learned_bytes = Some(bytes);
        } else if path == DICTS_MANIFEST {
            let bytes = read_limited(&mut entry, remaining)?;
            total += bytes.len() as u64;
            dicts_manifest = Some(
                String::from_utf8(bytes)
                    .map_err(|_| SyncError::bundle("不是有效的同步包"))?,
            );
        } else if path == TYPING_STATS {
            let bytes = read_limited(&mut entry, remaining)?;
            total += bytes.len() as u64;
            typing_stats_bytes = Some(bytes);
        } else if path.starts_with(DICTS_ROOT) && path.ends_with(".txt") {
            let id = &path[DICTS_ROOT.len()..path.len() - 4];
            if !is_safe_id(id) || id.contains('/') {
                continue;
            }
            if dict_bytes.len() >= MAX_DICTIONARIES {
                return Err(SyncError::bundle("同步包里词库太多"));
            }
            let bytes = read_limited(&mut entry, remaining)?;
            total += bytes.len() as u64;
            dict_bytes.insert(id.to_string(), bytes);
        }
    }

    let raw_base = user_words_bytes.ok_or_else(|| SyncError::bundle("同步包缺少必要文件"))?;
    let raw_learned = learned_bytes.ok_or_else(|| SyncError::bundle("同步包缺少必要文件"))?;
    let raw_manifest = dicts_manifest.ok_or_else(|| SyncError::bundle("同步包缺少必要文件"))?;
    let props = manifest.ok_or_else(|| SyncError::bundle("不是有效的同步包"))?;
    let format = props
        .get(KEY_FORMAT)
        .and_then(|s| s.parse::<i32>().ok())
        .ok_or_else(|| SyncError::bundle("不是有效的同步包"))?;
    if format > FORMAT_VERSION {
        return Err(SyncError::bundle("这个同步包来自更新的版本"));
    }

    let mut dictionaries = Vec::new();
    for line in raw_manifest.lines() {
        if line.trim().is_empty() {
            continue;
        }
        let fields: Vec<&str> = line.split('\t').collect();
        if fields.len() < 5 {
            return Err(SyncError::bundle("词库清单格式不对"));
        }
        let id = fields[0];
        if !is_safe_id(id) {
            return Err(SyncError::bundle("词库 id 不合法"));
        }
        let bytes = dict_bytes
            .remove(id)
            .ok_or_else(|| SyncError::bundle("同步包缺少词库文件"))?;
        let text = String::from_utf8_lossy(&bytes);
        dictionaries.push(SyncDictionary {
            id: id.to_string(),
            title: fields[1].to_string(),
            summary: fields[2].to_string(),
            license: fields[3].to_string(),
            enabled: fields[4] == "1",
            entries: user_words::canonical_entries(user_words::parse_tsv(&text)),
        });
    }

    let typing_stats = typing_stats_bytes
        .map(|b| typing_stats::read_days(&String::from_utf8_lossy(&b)))
        .unwrap_or_default();

    let snapshot = SyncSnapshot {
        base: user_words::canonical_entries(user_words::parse_tsv(&String::from_utf8_lossy(
            &raw_base,
        ))),
        learned: user_words::canonical_entries(user_words::parse_tsv(&String::from_utf8_lossy(
            &raw_learned,
        ))),
        dictionaries,
        typing_stats,
    }
    .canonical();

    let meta = SyncMeta {
        created_at: props
            .get(KEY_CREATED)
            .and_then(|s| s.parse::<i64>().ok())
            .unwrap_or(0),
        device: props.get(KEY_DEVICE).cloned().unwrap_or_default(),
        name: props.get(KEY_NAME).cloned().unwrap_or_default(),
    };

    Ok(BundleContents { snapshot, meta })
}

/* ---------------- Java Properties codec ---------------- */

/// Parse a UTF-8 Java `.properties` stream (compatible with `java.util.Properties.load(Reader)`).
pub fn parse_java_properties(text: &str) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let lines: Vec<&str> = text.lines().collect();
    let mut i = 0usize;
    while i < lines.len() {
        let mut logical = String::new();
        let trimmed_start = lines[i].trim_start_matches([' ', '\t', '\x0C']);
        if trimmed_start.is_empty()
            || trimmed_start.starts_with('#')
            || trimmed_start.starts_with('!')
        {
            i += 1;
            continue;
        }
        loop {
            let chunk = if logical.is_empty() {
                lines[i].trim_start_matches([' ', '\t', '\x0C'])
            } else {
                lines[i].trim_start_matches([' ', '\t', '\x0C'])
            };
            let trailing_bs = chunk.chars().rev().take_while(|&c| c == '\\').count();
            if trailing_bs % 2 == 1 {
                logical.push_str(&chunk[..chunk.len() - 1]);
                i += 1;
                if i >= lines.len() {
                    break;
                }
            } else {
                logical.push_str(chunk);
                i += 1;
                break;
            }
        }
        let chars: Vec<char> = logical.chars().collect();
        let mut idx = 0usize;
        let mut key = String::new();
        while idx < chars.len() {
            let c = chars[idx];
            if c == '\\' {
                idx += 1;
                if let Some((ch, next)) = unescape_prop_char(&chars, idx) {
                    key.push(ch);
                    idx = next;
                }
                continue;
            }
            if matches!(c, '=' | ':' | ' ' | '\t' | '\x0C') {
                break;
            }
            key.push(c);
            idx += 1;
        }
        while idx < chars.len() && matches!(chars[idx], ' ' | '\t' | '\x0C') {
            idx += 1;
        }
        if idx < chars.len() && matches!(chars[idx], '=' | ':') {
            idx += 1;
        }
        while idx < chars.len() && matches!(chars[idx], ' ' | '\t' | '\x0C') {
            idx += 1;
        }
        let mut val = String::new();
        while idx < chars.len() {
            let c = chars[idx];
            if c == '\\' {
                idx += 1;
                if let Some((ch, next)) = unescape_prop_char(&chars, idx) {
                    val.push(ch);
                    idx = next;
                }
                continue;
            }
            val.push(c);
            idx += 1;
        }
        if !key.is_empty() {
            map.insert(key, val);
        }
    }
    map
}

fn unescape_prop_char(chars: &[char], idx: usize) -> Option<(char, usize)> {
    if idx >= chars.len() {
        return None;
    }
    let c = chars[idx];
    match c {
        't' => Some(('\t', idx + 1)),
        'n' => Some(('\n', idx + 1)),
        'r' => Some(('\r', idx + 1)),
        'f' => Some(('\x0C', idx + 1)),
        'u' if idx + 4 < chars.len() => {
            let hex: String = chars[idx + 1..idx + 5].iter().collect();
            if let Ok(code) = u32::from_str_radix(&hex, 16) {
                if let Some(ch) = char::from_u32(code) {
                    return Some((ch, idx + 5));
                }
            }
            Some(('u', idx + 1))
        }
        other => Some((other, idx + 1)),
    }
}

/// Format key-value pairs compatible with `java.util.Properties.load(UTF-8 Reader)`.
pub fn format_java_properties(entries: &[(&str, &str)]) -> String {
    let mut out = String::new();
    for &(k, v) in entries {
        out.push_str(&escape_prop(k, true));
        out.push('=');
        out.push_str(&escape_prop(v, false));
        out.push('\n');
    }
    out
}

fn escape_prop(input: &str, is_key: bool) -> String {
    let mut out = String::with_capacity(input.len());
    for (i, ch) in input.chars().enumerate() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '\t' => out.push_str("\\t"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\x0C' => out.push_str("\\f"),
            '=' | ':' | '#' | '!' => {
                out.push('\\');
                out.push(ch);
            }
            ' ' if is_key || i == 0 => out.push_str("\\ "),
            other => out.push(other),
        }
    }
    out
}
