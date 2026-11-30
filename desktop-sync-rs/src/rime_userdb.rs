// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;

use crate::leveldb::{self, Item};
use crate::syllables;
use crate::user_words::{self, UserWordEntry};

pub struct DbFile {
    pub name: String,
    pub bytes: Vec<u8>,
}

pub fn looks_like_text(text: &str) -> bool {
    let body = text.strip_prefix('\u{FEFF}').unwrap_or(text);
    body.lines().take(8).any(|line| {
        let t = line.trim();
        t.starts_with("# Rime user dictionary") || t.starts_with("#@/db_name")
    })
}

pub fn parse_text(text: &str) -> Vec<UserWordEntry> {
    let body = text.strip_prefix('\u{FEFF}').unwrap_or(text);
    let mut result = Vec::new();
    for line in body.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let fields: Vec<&str> = line.split('\t').collect();
        if fields.len() < 2 {
            continue;
        }
        let code = fields[0].trim();
        let word = fields[1].trim();
        if code.is_empty() || word.is_empty() || word.is_ascii() {
            continue;
        }
        let Some(pinyin) = pinyin_of(code, word) else {
            continue;
        };
        let count = count_of_str(fields.get(2).copied().unwrap_or(""));
        if count <= 0 {
            continue;
        }
        result.push(UserWordEntry::new(word, pinyin, count));
    }
    user_words::merge_entries(result)
}

pub fn entries_from_files(files: &[DbFile]) -> Vec<UserWordEntry> {
    let mut merged: HashMap<String, UserWordEntry> = HashMap::new();
    let mut order: Vec<String> = Vec::new();

    for file in files {
        let lower = file.name.to_ascii_lowercase();
        let items = if lower.ends_with(".ldb") || lower.ends_with(".sst") {
            leveldb::table(&file.bytes)
        } else if lower.ends_with(".log") {
            leveldb::log(&file.bytes)
        } else {
            Vec::new()
        };
        for item in items {
            let Some(entry) = entry_of(&item) else {
                continue;
            };
            let key = format!("{}\t{}", entry.word, entry.pinyin);
            if item.deleted || entry.count <= 0 {
                merged.remove(&key);
                continue;
            }
            if let Some(old) = merged.get_mut(&key) {
                if entry.count > old.count {
                    *old = entry;
                }
            } else {
                order.push(key.clone());
                merged.insert(key, entry);
            }
        }
    }

    let ordered: Vec<UserWordEntry> = order
        .into_iter()
        .filter_map(|k| merged.remove(&k))
        .collect();
    user_words::merge_entries(ordered)
}

fn entry_of(item: &Item) -> Option<UserWordEntry> {
    let key = &item.key;
    if key.is_empty() || key[0] == b'/' {
        return None;
    }
    let tab = key.iter().position(|&b| b == b'\t')?;
    if tab == 0 {
        return None;
    }
    let code = std::str::from_utf8(&key[..tab]).ok()?.trim();
    if code.is_empty() {
        return None;
    }
    let mut end = tab + 1;
    while end < key.len() && key[end] >= 0x20 {
        end += 1;
    }
    if end == tab + 1 {
        return None;
    }
    let word = std::str::from_utf8(&key[tab + 1..end]).ok()?.trim();
    if word.is_empty() || word.is_ascii() {
        return None;
    }
    let pinyin = pinyin_of(code, word)?;
    let val_str = std::str::from_utf8(&item.value).unwrap_or("");
    Some(UserWordEntry::new(word, pinyin, count_of_str(val_str)))
}

fn pinyin_of(code: &str, word: &str) -> Option<String> {
    if syllables::is_digits(code) {
        syllables::nine_key_to_pinyin(code, Some(word))
    } else {
        Some(code.to_string())
    }
}

fn count_of_str(field: &str) -> i32 {
    let text = field.trim();
    if text.is_empty() {
        return 1;
    }
    if let Ok(v) = text.parse::<i32>() {
        return v;
    }
    for token in text.split_whitespace() {
        if let Some(rest) = token.strip_prefix("c=") {
            if let Ok(v) = rest.parse::<i32>() {
                return v;
            }
        }
    }
    1
}
