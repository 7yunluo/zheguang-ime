// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Sync v2.1 personal intelligence shards:
//   - auto-pairs-zh      (word_pairs_zh.tsv / word_pairs/zh.tsv)
//   - auto-en-learned    (english_learned.tsv, preserving casing & counts)
//   - auto-recent        (learned_recent.tsv, word + unix timestamp sec)
//   - auto-blocked       (blocked_words in settings.conf)
//   - auto-quick-phrases (phrases.tsv)
//
// Privacy boundary: app_words, app_modes.tsv, and full clipboard history remain device-local.

use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::PathBuf;

use crate::crypto;
use crate::error::Result;
use crate::paths;
use crate::quick_phrases::{self, QuickPhrase};
use crate::sync_shards::{
    self, SyncLocalDelta, SyncManifest, BLOCKED_SHARD_ID, EMPTY_HASH, EN_LEARNED_SHARD_ID,
    PAIRS_ZH_SHARD_ID, QUICK_PHRASES_SHARD_ID, RECENT_SHARD_ID,
};
use crate::user_words::{self, MAX_COUNT};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WordPairEntry {
    pub prev: String,
    pub next: String,
    pub count: i32,
}

impl WordPairEntry {
    pub fn new(prev: impl Into<String>, next: impl Into<String>, count: i32) -> Self {
        Self {
            prev: prev.into(),
            next: next.into(),
            count,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EnglishLearnedEntry {
    pub word: String,
    pub count: i32,
}

impl EnglishLearnedEntry {
    pub fn new(word: impl Into<String>, count: i32) -> Self {
        Self {
            word: word.into(),
            count,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RecentWordEntry {
    pub word: String,
    pub last_used_sec: i64,
}

impl RecentWordEntry {
    pub fn new(word: impl Into<String>, last_used_sec: i64) -> Self {
        Self {
            word: word.into(),
            last_used_sec,
        }
    }
}

/// Maps both Desktop (`word_pairs_zh.tsv`) and Android (`word_pairs/zh.tsv`) relative filenames
/// to the canonical `auto-pairs-zh` shard id.
pub fn normalize_pairs_zh_relative_path(path: &str) -> Option<&'static str> {
    let norm = path.trim().replace('\\', "/");
    let trimmed = norm.trim_start_matches("./").trim_start_matches('/');
    match trimmed {
        "word_pairs_zh.tsv"
        | "word_pairs/zh.tsv"
        | "userdict/word_pairs_zh.tsv"
        | "userdict/word_pairs/zh.tsv" => Some(PAIRS_ZH_SHARD_ID),
        _ => None,
    }
}

pub fn normalize_word_pair(entry: &WordPairEntry) -> Option<WordPairEntry> {
    let prev = entry.prev.trim();
    let next = entry.next.trim();
    if prev.is_empty()
        || next.is_empty()
        || prev == next
        || prev.contains(['\t', '\n', '\r'])
        || next.contains(['\t', '\n', '\r'])
    {
        return None;
    }
    Some(WordPairEntry {
        prev: prev.to_string(),
        next: next.to_string(),
        count: entry.count.clamp(1, MAX_COUNT),
    })
}

pub fn canonical_word_pairs(entries: &[WordPairEntry]) -> Vec<WordPairEntry> {
    let mut map: HashMap<(String, String), i32> = HashMap::with_capacity(entries.len());
    for entry in entries {
        if let Some(norm) = normalize_word_pair(entry) {
            let key = (norm.prev, norm.next);
            map.entry(key)
                .and_modify(|c| {
                    if norm.count > *c {
                        *c = norm.count;
                    }
                })
                .or_insert(norm.count);
        }
    }
    let mut out: Vec<WordPairEntry> = map
        .into_iter()
        .map(|((prev, next), count)| WordPairEntry { prev, next, count })
        .collect();
    out.sort_by(|a, b| {
        user_words::cmp_utf16(&a.prev, &b.prev).then_with(|| user_words::cmp_utf16(&a.next, &b.next))
    });
    out
}

pub fn parse_word_pairs(raw: &str) -> Vec<WordPairEntry> {
    let mut list = Vec::new();
    for line in raw.lines() {
        let line = line.strip_suffix('\r').unwrap_or(line);
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let mut parts = line.split('\t');
        let Some(prev) = parts.next() else { continue };
        let Some(next) = parts.next() else { continue };
        let count = parts
            .next()
            .and_then(|s| s.trim().parse::<i32>().ok())
            .unwrap_or(0);
        if count <= 0 {
            continue;
        }
        if let Some(norm) = normalize_word_pair(&WordPairEntry::new(prev, next, count)) {
            list.push(norm);
        }
    }
    canonical_word_pairs(&list)
}

pub fn format_word_pairs(entries: &[WordPairEntry]) -> String {
    let canonical = canonical_word_pairs(entries);
    if canonical.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(canonical.len() * 16);
    for e in &canonical {
        out.push_str(&e.prev);
        out.push('\t');
        out.push_str(&e.next);
        out.push('\t');
        out.push_str(&e.count.to_string());
        out.push('\n');
    }
    out
}

pub fn word_pairs_hash(entries: &[WordPairEntry]) -> String {
    let text = format_word_pairs(entries);
    if text.is_empty() {
        EMPTY_HASH.to_string()
    } else {
        crypto::sha256_hex(text.as_bytes())
    }
}

pub fn normalize_english_learned(entry: &EnglishLearnedEntry) -> Option<EnglishLearnedEntry> {
    let word = entry.word.trim();
    if word.is_empty() || word.contains(['\t', '\n', '\r']) {
        return None;
    }
    Some(EnglishLearnedEntry {
        word: word.to_string(),
        count: entry.count.clamp(1, MAX_COUNT),
    })
}

pub fn canonical_english_learned(entries: &[EnglishLearnedEntry]) -> Vec<EnglishLearnedEntry> {
    let mut map: HashMap<String, i32> = HashMap::with_capacity(entries.len());
    for entry in entries {
        if let Some(norm) = normalize_english_learned(entry) {
            map.entry(norm.word)
                .and_modify(|c| {
                    if norm.count > *c {
                        *c = norm.count;
                    }
                })
                .or_insert(norm.count);
        }
    }
    let mut out: Vec<EnglishLearnedEntry> = map
        .into_iter()
        .map(|(word, count)| EnglishLearnedEntry { word, count })
        .collect();
    out.sort_by(|a, b| user_words::cmp_utf16(&a.word, &b.word));
    out
}

pub fn parse_english_learned(raw: &str) -> Vec<EnglishLearnedEntry> {
    let mut list = Vec::new();
    for line in raw.lines() {
        let line = line.strip_suffix('\r').unwrap_or(line);
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let Some((word, count_str)) = line.split_once('\t') else {
            continue;
        };
        let count = count_str.trim().parse::<i32>().unwrap_or(0);
        if count <= 0 {
            continue;
        }
        if let Some(norm) = normalize_english_learned(&EnglishLearnedEntry::new(word, count)) {
            list.push(norm);
        }
    }
    canonical_english_learned(&list)
}

pub fn format_english_learned(entries: &[EnglishLearnedEntry]) -> String {
    let canonical = canonical_english_learned(entries);
    if canonical.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(canonical.len() * 14);
    for e in &canonical {
        out.push_str(&e.word);
        out.push('\t');
        out.push_str(&e.count.to_string());
        out.push('\n');
    }
    out
}

pub fn english_learned_hash(entries: &[EnglishLearnedEntry]) -> String {
    let text = format_english_learned(entries);
    if text.is_empty() {
        EMPTY_HASH.to_string()
    } else {
        crypto::sha256_hex(text.as_bytes())
    }
}

pub fn normalize_recent_word(entry: &RecentWordEntry) -> Option<RecentWordEntry> {
    let word = entry.word.trim();
    if word.is_empty() || word.contains(['\t', '\n', '\r']) || entry.last_used_sec <= 0 {
        return None;
    }
    Some(RecentWordEntry {
        word: word.to_string(),
        last_used_sec: entry.last_used_sec,
    })
}

pub fn canonical_recent_words(entries: &[RecentWordEntry]) -> Vec<RecentWordEntry> {
    let mut map: HashMap<String, i64> = HashMap::with_capacity(entries.len());
    for entry in entries {
        if let Some(norm) = normalize_recent_word(entry) {
            map.entry(norm.word)
                .and_modify(|ts| {
                    if norm.last_used_sec > *ts {
                        *ts = norm.last_used_sec;
                    }
                })
                .or_insert(norm.last_used_sec);
        }
    }
    let mut out: Vec<RecentWordEntry> = map
        .into_iter()
        .map(|(word, last_used_sec)| RecentWordEntry {
            word,
            last_used_sec,
        })
        .collect();
    out.sort_by(|a, b| user_words::cmp_utf16(&a.word, &b.word));
    out
}

pub fn parse_recent_words(raw: &str) -> Vec<RecentWordEntry> {
    let mut list = Vec::new();
    for line in raw.lines() {
        let line = line.strip_suffix('\r').unwrap_or(line);
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let Some((word, ts_str)) = line.split_once('\t') else {
            continue;
        };
        let ts = ts_str.trim().parse::<i64>().unwrap_or(0);
        if ts <= 0 {
            continue;
        }
        if let Some(norm) = normalize_recent_word(&RecentWordEntry::new(word, ts)) {
            list.push(norm);
        }
    }
    canonical_recent_words(&list)
}

pub fn format_recent_words(entries: &[RecentWordEntry]) -> String {
    let canonical = canonical_recent_words(entries);
    if canonical.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(canonical.len() * 18);
    for e in &canonical {
        out.push_str(&e.word);
        out.push('\t');
        out.push_str(&e.last_used_sec.to_string());
        out.push('\n');
    }
    out
}

pub fn recent_words_hash(entries: &[RecentWordEntry]) -> String {
    let text = format_recent_words(entries);
    if text.is_empty() {
        EMPTY_HASH.to_string()
    } else {
        crypto::sha256_hex(text.as_bytes())
    }
}

pub fn normalize_blocked_word(word: &str) -> Option<String> {
    let trimmed = word.trim();
    if trimmed.is_empty() || trimmed.contains([',', '\t', '\n', '\r']) {
        return None;
    }
    Some(trimmed.to_string())
}

pub fn canonical_blocked_words(words: &[String]) -> Vec<String> {
    let mut seen = HashSet::with_capacity(words.len());
    let mut out = Vec::with_capacity(words.len());
    for w in words {
        if let Some(norm) = normalize_blocked_word(w) {
            if seen.insert(norm.clone()) {
                out.push(norm);
            }
        }
    }
    out.sort_by(|a, b| user_words::cmp_utf16(a, b));
    out
}

pub fn parse_blocked_words(raw: &str) -> Vec<String> {
    let mut list = Vec::new();
    for line in raw.lines() {
        let line = line.strip_suffix('\r').unwrap_or(line);
        if let Some(norm) = normalize_blocked_word(line) {
            list.push(norm);
        }
    }
    canonical_blocked_words(&list)
}

pub fn parse_blocked_words_csv(csv: &str) -> Vec<String> {
    let list: Vec<String> = csv.split(',').map(|s| s.to_string()).collect();
    canonical_blocked_words(&list)
}

pub fn format_blocked_words(words: &[String]) -> String {
    let canonical = canonical_blocked_words(words);
    if canonical.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(canonical.len() * 10);
    for w in &canonical {
        out.push_str(w);
        out.push('\n');
    }
    out
}

pub fn blocked_words_hash(words: &[String]) -> String {
    let text = format_blocked_words(words);
    if text.is_empty() {
        EMPTY_HASH.to_string()
    } else {
        crypto::sha256_hex(text.as_bytes())
    }
}

pub fn format_quick_phrases(items: &[QuickPhrase]) -> String {
    let canonical = quick_phrases::canonical(items);
    if canonical.is_empty() {
        return String::new();
    }
    let mut encoded = quick_phrases::encode(&canonical);
    if !encoded.is_empty() {
        encoded.push('\n');
    }
    encoded
}

pub fn quick_phrases_hash(items: &[QuickPhrase]) -> String {
    let text = format_quick_phrases(items);
    if text.is_empty() {
        EMPTY_HASH.to_string()
    } else {
        crypto::sha256_hex(text.as_bytes())
    }
}

pub fn canonical_intel_text(shard_id: &str, raw_utf8: &str) -> String {
    match shard_id {
        PAIRS_ZH_SHARD_ID => format_word_pairs(&parse_word_pairs(raw_utf8)),
        EN_LEARNED_SHARD_ID => format_english_learned(&parse_english_learned(raw_utf8)),
        RECENT_SHARD_ID => format_recent_words(&parse_recent_words(raw_utf8)),
        BLOCKED_SHARD_ID => format_blocked_words(&parse_blocked_words(raw_utf8)),
        QUICK_PHRASES_SHARD_ID => format_quick_phrases(&quick_phrases::decode(raw_utf8)),
        _ => String::new(),
    }
}

pub fn intel_shard_hash(shard_id: &str, raw_utf8: &str) -> String {
    let canonical = canonical_intel_text(shard_id, raw_utf8);
    if canonical.is_empty() {
        EMPTY_HASH.to_string()
    } else {
        crypto::sha256_hex(canonical.as_bytes())
    }
}

/// Desktop local storage repository for Sync v2.1 personal intelligence signals.
pub struct PersonalIntelRepository {
    user_dict_root: PathBuf,
    data_dir: PathBuf,
    config_dir: PathBuf,
}

impl PersonalIntelRepository {
    pub fn new(user_dict_root: PathBuf, data_dir: PathBuf, config_dir: PathBuf) -> Self {
        Self {
            user_dict_root,
            data_dir,
            config_dir,
        }
    }

    pub fn read_pairs_zh(&self) -> Vec<WordPairEntry> {
        let path = paths::resolve_word_pairs_zh_read_path(&self.user_dict_root, &self.data_dir);
        fs::read_to_string(path)
            .map(|s| parse_word_pairs(&s))
            .unwrap_or_default()
    }

    pub fn write_pairs_zh(&self, entries: &[WordPairEntry]) -> Result<()> {
        let path = self.user_dict_root.join("word_pairs_zh.tsv");
        let text = format_word_pairs(entries);
        paths::write_text(&path, &text, false)?;
        Ok(())
    }

    pub fn read_en_learned(&self) -> Vec<EnglishLearnedEntry> {
        let path = self.user_dict_root.join("english_learned.tsv");
        fs::read_to_string(path)
            .map(|s| parse_english_learned(&s))
            .unwrap_or_default()
    }

    pub fn write_en_learned(&self, entries: &[EnglishLearnedEntry]) -> Result<()> {
        let path = self.user_dict_root.join("english_learned.tsv");
        let text = format_english_learned(entries);
        paths::write_text(&path, &text, false)?;
        Ok(())
    }

    pub fn read_recent(&self) -> Vec<RecentWordEntry> {
        let path = self.user_dict_root.join("learned_recent.tsv");
        fs::read_to_string(path)
            .map(|s| parse_recent_words(&s))
            .unwrap_or_default()
    }

    pub fn write_recent(&self, entries: &[RecentWordEntry]) -> Result<()> {
        let path = self.user_dict_root.join("learned_recent.tsv");
        let text = format_recent_words(entries);
        paths::write_text(&path, &text, false)?;
        Ok(())
    }

    pub fn read_blocked(&self) -> Vec<String> {
        let path = self.config_dir.join("settings.conf");
        let Ok(raw) = fs::read_to_string(path) else {
            return Vec::new();
        };
        for line in raw.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('#') {
                continue;
            }
            if let Some((k, v)) = trimmed.split_once('=') {
                if k.trim() == "blocked_words" {
                    return parse_blocked_words_csv(v);
                }
            }
        }
        Vec::new()
    }

    pub fn write_blocked(&self, words: &[String]) -> Result<()> {
        let path = self.config_dir.join("settings.conf");
        let canonical = canonical_blocked_words(words);
        let csv = canonical.join(",");
        let existing = fs::read_to_string(&path).unwrap_or_default();
        let mut lines: Vec<String> = Vec::new();
        let mut replaced = false;
        for line in existing.lines() {
            let trimmed = line.trim();
            if !trimmed.is_empty() && !trimmed.starts_with('#') {
                if let Some((k, _)) = trimmed.split_once('=') {
                    if k.trim() == "blocked_words" {
                        if !replaced {
                            lines.push(format!("blocked_words={}", csv));
                            replaced = true;
                        }
                        continue;
                    }
                }
            }
            lines.push(line.to_string());
        }
        if !replaced && !csv.is_empty() {
            lines.push(format!("blocked_words={}", csv));
        }
        if lines.is_empty() && existing.is_empty() {
            return Ok(());
        }
        let mut out = lines.join("\n");
        if !out.is_empty() {
            out.push('\n');
        }
        paths::write_text(&path, &out, false)?;
        Ok(())
    }

    pub fn read_quick_phrases(&self) -> Vec<QuickPhrase> {
        let path = self.config_dir.join("phrases.tsv");
        fs::read_to_string(path)
            .map(|s| quick_phrases::canonical(&quick_phrases::decode(&s)))
            .unwrap_or_default()
    }

    pub fn write_quick_phrases(&self, items: &[QuickPhrase]) -> Result<()> {
        let path = self.config_dir.join("phrases.tsv");
        let text = format_quick_phrases(items);
        paths::write_text(&path, &text, false)?;
        Ok(())
    }

    pub fn populate_manifest_hashes(&self, manifest: &mut SyncManifest) {
        manifest.pairs_zh_hash = word_pairs_hash(&self.read_pairs_zh());
        manifest.en_learned_hash = english_learned_hash(&self.read_en_learned());
        manifest.recent_hash = recent_words_hash(&self.read_recent());
        manifest.blocked_hash = blocked_words_hash(&self.read_blocked());
        manifest.quick_phrases_hash = quick_phrases_hash(&self.read_quick_phrases());
    }

    pub fn read_sync_shard_text(&self, shard_id: &str) -> String {
        match shard_id {
            PAIRS_ZH_SHARD_ID => format_word_pairs(&self.read_pairs_zh()),
            EN_LEARNED_SHARD_ID => format_english_learned(&self.read_en_learned()),
            RECENT_SHARD_ID => format_recent_words(&self.read_recent()),
            BLOCKED_SHARD_ID => format_blocked_words(&self.read_blocked()),
            QUICK_PHRASES_SHARD_ID => format_quick_phrases(&self.read_quick_phrases()),
            _ => String::new(),
        }
    }

    /// Applies any updated intelligence shards from [delta] to local disk.
    /// Returns true if `quick_phrases` changed (so caller may refresh Rime quick_phrase tables).
    pub fn apply_sync_delta(&self, delta: &SyncLocalDelta) -> Result<bool> {
        if let Some(pairs) = &delta.new_pairs_zh {
            self.write_pairs_zh(pairs)?;
        }
        if let Some(en) = &delta.new_en_learned {
            self.write_en_learned(en)?;
        }
        if let Some(recent) = &delta.new_recent {
            self.write_recent(recent)?;
        }
        if let Some(blocked) = &delta.new_blocked {
            self.write_blocked(blocked)?;
        }
        let mut quick_changed = false;
        if let Some(phrases) = &delta.new_quick_phrases {
            self.write_quick_phrases(phrases)?;
            quick_changed = true;
        }
        Ok(quick_changed)
    }

    /// Reconcile-side helper to parse a canonical UTF-8 intel shard into the appropriate delta field.
    pub fn assign_delta_from_text(delta: &mut SyncLocalDelta, shard_id: &str, text: &str) {
        match shard_id {
            PAIRS_ZH_SHARD_ID => delta.new_pairs_zh = Some(parse_word_pairs(text)),
            EN_LEARNED_SHARD_ID => delta.new_en_learned = Some(parse_english_learned(text)),
            RECENT_SHARD_ID => delta.new_recent = Some(parse_recent_words(text)),
            BLOCKED_SHARD_ID => delta.new_blocked = Some(parse_blocked_words(text)),
            QUICK_PHRASES_SHARD_ID => {
                delta.new_quick_phrases = Some(quick_phrases::canonical(&quick_phrases::decode(text)));
            }
            _ => {}
        }
    }
}

pub fn encode_intel_shard(canonical_utf8: &str) -> Result<Vec<u8>> {
    sync_shards::encode_intel_shard_bytes(canonical_utf8.as_bytes())
}

pub fn decode_intel_shard(shard_id: &str, bytes: &[u8]) -> Result<String> {
    let raw = sync_shards::decode_intel_shard_bytes(bytes)?;
    Ok(canonical_intel_text(shard_id, &raw))
}
