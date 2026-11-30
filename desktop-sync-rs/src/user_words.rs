// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::cmp::Ordering;
use std::collections::HashMap;
use std::io::Write;

use crate::dict_importers::xunfei;
use crate::han_variant;

pub const MAX_COUNT: i32 = 9_999_999;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UserWordEntry {
    pub word: String,
    pub pinyin: String,
    pub count: i32,
}

impl UserWordEntry {
    pub fn new(word: impl Into<String>, pinyin: impl Into<String>, count: i32) -> Self {
        Self {
            word: word.into(),
            pinyin: pinyin.into(),
            count,
        }
    }
}

/// Compare two UTF-8 strings in Java/Kotlin UTF-16 code-unit order so hashes and sorting match
/// Android `:core` byte-for-byte even for supplementary plane characters.
pub fn cmp_utf16(a: &str, b: &str) -> Ordering {
    if a.is_ascii() && b.is_ascii() {
        return a.cmp(b);
    }
    a.encode_utf16().cmp(b.encode_utf16())
}

pub fn cmp_entry(a: &UserWordEntry, b: &UserWordEntry) -> Ordering {
    cmp_utf16(&a.pinyin, &b.pinyin).then_with(|| cmp_utf16(&a.word, &b.word))
}

pub fn normalize_pinyin(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.trim().to_lowercase().chars() {
        if ch.is_ascii_lowercase() {
            out.push(ch);
        } else if ch == 'ü' {
            out.push('v');
        } else if ch == '\'' {
            out.push(' ');
        } else if ch.is_whitespace() && !out.is_empty() && !out.ends_with(' ') {
            out.push(' ');
        }
    }
    out.trim().to_string()
}

pub fn is_pinyin_token(text: &str) -> bool {
    !text.is_empty()
        && text
            .chars()
            .all(|c| c == ' ' || c == '\'' || c.is_ascii_lowercase() || c == 'ü')
}

pub fn normalize_entry(entry: &UserWordEntry) -> Option<UserWordEntry> {
    let word = han_variant::to_simplified(entry.word.trim());
    if word.is_empty() {
        return None;
    }
    let pinyin = normalize_pinyin(&entry.pinyin);
    if pinyin.is_empty() {
        return None;
    }
    if pinyin
        .bytes()
        .any(|b| b != b' ' && !b.is_ascii_lowercase())
    {
        return None;
    }
    Some(UserWordEntry {
        word,
        pinyin,
        count: entry.count.clamp(1, MAX_COUNT),
    })
}

#[allow(dead_code)]
pub fn canonical_key(entry: &UserWordEntry) -> Option<String> {
    normalize_entry(entry).map(|e| format!("{}\t{}", e.word, e.pinyin))
}

pub fn merge_entries(entries: impl IntoIterator<Item = UserWordEntry>) -> Vec<UserWordEntry> {
    let mut index: HashMap<String, usize> = HashMap::new();
    let mut result: Vec<UserWordEntry> = Vec::new();
    for entry in entries {
        let Some(norm) = normalize_entry(&entry) else {
            continue;
        };
        let key = format!("{}\t{}", norm.word, norm.pinyin);
        if let Some(&pos) = index.get(&key) {
            if norm.count > result[pos].count {
                result[pos].count = norm.count;
            }
        } else {
            let pos = result.len();
            index.insert(key, pos);
            result.push(norm);
        }
    }
    result
}

pub fn canonical_entries(entries: impl IntoIterator<Item = UserWordEntry>) -> Vec<UserWordEntry> {
    let mut merged = merge_entries(entries);
    merged.sort_by(cmp_entry);
    merged
}

pub fn write_to<W: Write>(writer: &mut W, entries: &[UserWordEntry]) -> std::io::Result<usize> {
    let mut clean: Vec<UserWordEntry> = entries.iter().filter_map(normalize_entry).collect();
    clean.sort_by(|a, b| {
        cmp_utf16(&a.pinyin, &b.pinyin)
            .then_with(|| cmp_utf16(&a.word, &b.word))
            .then_with(|| b.count.cmp(&a.count))
    });
    let mut last_word: Option<&str> = None;
    let mut last_pinyin: Option<&str> = None;
    let mut written = 0usize;
    for entry in &clean {
        if last_word == Some(entry.word.as_str()) && last_pinyin == Some(entry.pinyin.as_str()) {
            continue;
        }
        writeln!(writer, "{}\t{}\t{}", entry.word, entry.pinyin, entry.count)?;
        last_word = Some(&entry.word);
        last_pinyin = Some(&entry.pinyin);
        written += 1;
    }
    Ok(written)
}

pub fn format_entries(entries: &[UserWordEntry]) -> String {
    let mut buf = Vec::with_capacity(entries.len() * 24);
    let _ = write_to(&mut buf, entries);
    String::from_utf8(buf).unwrap_or_default()
}

pub fn parse_tsv(text: &str) -> Vec<UserWordEntry> {
    let mut index: HashMap<String, usize> = HashMap::new();
    let mut result: Vec<UserWordEntry> = Vec::new();
    for line in text.lines() {
        parse_tsv_line_into(line, &mut index, &mut result);
    }
    result
}

pub fn parse_auto(text: &str) -> Vec<UserWordEntry> {
    let stripped = text.strip_prefix('\u{FEFF}').unwrap_or(text);
    let lines: Vec<&str> = stripped.lines().collect();
    if xunfei::looks_like_lines(&lines) {
        return merge_entries(xunfei::parse_lines(&lines));
    }
    let has_ellipsis = lines.iter().any(|l| l.trim() == "...");
    let mut iter = lines.into_iter();
    if has_ellipsis {
        for line in iter.by_ref() {
            if line.trim() == "..." {
                break;
            }
        }
    }
    let mut first_content: Option<&str> = None;
    for line in iter.by_ref() {
        if !is_auto_skipped(line, has_ellipsis) {
            first_content = Some(line);
            break;
        }
    }
    let Some(first) = first_content else {
        return Vec::new();
    };
    if looks_csv(first) {
        let mut csv_lines = vec![first];
        for line in iter {
            if !is_auto_skipped(line, has_ellipsis) {
                csv_lines.push(line);
            }
        }
        return merge_entries(parse_csv(&csv_lines));
    }
    let mut index: HashMap<String, usize> = HashMap::new();
    let mut result: Vec<UserWordEntry> = Vec::new();
    parse_tsv_line_into(first, &mut index, &mut result);
    for line in iter {
        if !is_auto_skipped(line, has_ellipsis) {
            parse_tsv_line_into(line, &mut index, &mut result);
        }
    }
    result
}

fn is_auto_skipped(line: &str, has_ellipsis: bool) -> bool {
    let trimmed = line.trim();
    if trimmed.is_empty() || trimmed.starts_with('#') {
        return true;
    }
    if !has_ellipsis && (trimmed.starts_with("---") || (trimmed.contains(':') && !trimmed.contains('\t'))) {
        return true;
    }
    false
}

fn looks_csv(first_line: &str) -> bool {
    let first = first_line.trim();
    if first.starts_with("simp_word,")
        || first.starts_with("word,pinyin")
        || first.starts_with("词,")
    {
        return true;
    }
    let fields: Vec<&str> = first.split(',').collect();
    if fields.len() < 2 {
        return false;
    }
    let second = fields[1].trim();
    match fields.len() {
        2 => is_pinyin_token(second),
        3 => is_pinyin_token(second) || is_pinyin_token(fields[0].trim()),
        _ => fields[2].trim().parse::<i32>().is_ok(),
    }
}

fn parse_csv(lines: &[&str]) -> Vec<UserWordEntry> {
    let mut result = Vec::with_capacity(lines.len());
    for &line in lines {
        let fields: Vec<&str> = line.split(',').map(|s| s.trim()).collect();
        if fields.is_empty() {
            continue;
        }
        if matches!(fields[0], "simp_word" | "word" | "词") {
            continue;
        }
        let (word, pinyin, count) = match fields.len() {
            n if n >= 4 => {
                let Ok(c) = fields[2].parse::<i32>() else {
                    continue;
                };
                (fields[0], fields[3], c)
            }
            3 => {
                let Ok(c) = fields[2].parse::<i32>() else {
                    continue;
                };
                if is_pinyin_token(fields[1]) {
                    (fields[0], fields[1], c)
                } else {
                    (fields[1], fields[0], c)
                }
            }
            2 => (fields[0], fields[1], 1),
            _ => continue,
        };
        if word.is_empty() || pinyin.is_empty() {
            continue;
        }
        result.push(UserWordEntry::new(word, pinyin, count));
    }
    result
}

fn parse_tsv_line_into(
    line: &str,
    index: &mut HashMap<String, usize>,
    result: &mut Vec<UserWordEntry>,
) {
    let Some(first_tab) = line.find('\t') else {
        return;
    };
    let rest = &line[first_tab + 1..];
    let second_tab_rel = rest.find('\t');
    let first = line[..first_tab].trim();
    let second = match second_tab_rel {
        Some(pos) => rest[..pos].trim(),
        None => rest.trim(),
    };
    let count: Option<i32> = second_tab_rel.and_then(|pos| {
        let after = &rest[pos + 1..];
        let raw = match after.find('\t') {
            Some(t3) => &after[..t3],
            None => after,
        };
        raw.trim().parse::<i32>().ok()
    });
    let first_py = is_pinyin_token(first);
    let second_py = is_pinyin_token(second);
    let (word, pinyin) = if count.is_some() {
        if first_py && !second_py {
            (second, first)
        } else {
            (first, second)
        }
    } else if first_py && !second_py {
        (second, first)
    } else if second_py && !first_py {
        (first, second)
    } else {
        return;
    };
    if word.is_empty() || !is_pinyin_token(pinyin) {
        return;
    }
    let norm_word = han_variant::to_simplified(word.trim());
    if norm_word.is_empty() {
        return;
    }
    let norm_py = normalize_pinyin(pinyin);
    if norm_py.is_empty() || norm_py.bytes().any(|b| b != b' ' && !b.is_ascii_lowercase()) {
        return;
    }
    let key = format!("{}\t{}", norm_word, norm_py);
    let c = count.unwrap_or(1).clamp(1, MAX_COUNT);
    if let Some(&pos) = index.get(&key) {
        if c > result[pos].count {
            result[pos].count = c;
        }
    } else {
        let pos = result.len();
        index.insert(key, pos);
        result.push(UserWordEntry::new(norm_word, norm_py, c));
    }
}
