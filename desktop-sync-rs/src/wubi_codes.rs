// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::sync::OnceLock;

const CHARS_TSV: &str =
    include_str!("../../engine-rime/src/main/assets/rime-wubi/wubi86_chars.tsv");

static CHAR_TABLE: OnceLock<HashMap<char, &'static str>> = OnceLock::new();

pub fn is_han_char(c: char) -> bool {
    matches!(
        c as u32,
        0x3400..=0x4DBF
            | 0x4E00..=0x9FFF
            | 0xF900..=0xFAFF
            | 0x20000..=0x2A6DF
            | 0x2A700..=0x2B73F
            | 0x2B740..=0x2B81F
            | 0x2B820..=0x2CEAF
            | 0x2CEB0..=0x2EBEF
            | 0x2EBF0..=0x2EE5F
            | 0x2F800..=0x2FA1F
            | 0x30000..=0x3134F
            | 0x31350..=0x323AF
    )
}

pub fn is_pure_han_phrase(word: &str) -> bool {
    let mut count = 0usize;
    for ch in word.chars() {
        if !is_han_char(ch) {
            return false;
        }
        count += 1;
    }
    count >= 2
}

fn is_valid_wubi_code(code: &str) -> bool {
    !code.is_empty() && code.bytes().all(|b| (b'a'..=b'y').contains(&b))
}

fn load_char_table() -> HashMap<char, &'static str> {
    let mut map: HashMap<char, &'static str> = HashMap::with_capacity(8192);
    let body = CHARS_TSV.strip_prefix('\u{FEFF}').unwrap_or(CHARS_TSV);
    for line in body.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let mut fields = trimmed.split('\t');
        let Some(ch_col) = fields.next() else {
            continue;
        };
        let Some(code_col) = fields.next() else {
            continue;
        };
        let mut chars = ch_col.trim().chars();
        let Some(ch) = chars.next() else {
            continue;
        };
        if chars.next().is_some() || !is_han_char(ch) {
            continue;
        }
        let code = code_col.trim();
        if !is_valid_wubi_code(code) {
            continue;
        }
        map.entry(ch)
            .and_modify(|existing| {
                if code.len() > existing.len() {
                    *existing = code;
                }
            })
            .or_insert(code);
    }
    map
}

fn char_table() -> &'static HashMap<char, &'static str> {
    CHAR_TABLE.get_or_init(load_char_table)
}

#[allow(dead_code)]
pub fn char_code(ch: char) -> Option<&'static str> {
    char_table().get(&ch).copied()
}

/// Encodes a pure-Han multi-character phrase using standard 86 Wubi phrase rules:
/// - Single characters (`chars.len() < 2`) always return `None` so 1st/2nd/3rd-level
///   single-char short codes are never overridden.
/// - 2 chars `[c0, c1]`: `c0[..min(2, len)] + c1[..min(2, len)]`
/// - 3 chars `[c0, c1, c2]`: `c0[..1] + c1[..1] + c2[..min(2, len)]`
/// - 4+ chars `[c0, c1, c2, ..., clast]`: `c0[..1] + c1[..1] + c2[..1] + clast[..1]`
pub fn encode_phrase(word: &str) -> Option<String> {
    let chars: Vec<char> = word.chars().collect();
    if chars.len() < 2 {
        return None;
    }
    let map = char_table();
    let mut codes: Vec<&'static str> = Vec::with_capacity(chars.len());
    for &ch in &chars {
        if !is_han_char(ch) {
            return None;
        }
        let code = *map.get(&ch)?;
        if !is_valid_wubi_code(code) {
            return None;
        }
        codes.push(code);
    }

    let mut out = String::with_capacity(4);
    match codes.len() {
        2 => {
            let c0 = codes[0];
            let c1 = codes[1];
            out.push_str(&c0[..c0.len().min(2)]);
            out.push_str(&c1[..c1.len().min(2)]);
        }
        3 => {
            let c0 = codes[0];
            let c1 = codes[1];
            let c2 = codes[2];
            out.push_str(&c0[..1]);
            out.push_str(&c1[..1]);
            out.push_str(&c2[..c2.len().min(2)]);
        }
        _ => {
            let c0 = codes[0];
            let c1 = codes[1];
            let c2 = codes[2];
            let clast = codes[codes.len() - 1];
            out.push_str(&c0[..1]);
            out.push_str(&c1[..1]);
            out.push_str(&c2[..1]);
            out.push_str(&clast[..1]);
        }
    }

    if out.len() >= 2 && out.len() <= 4 && is_valid_wubi_code(&out) {
        Some(out)
    } else {
        None
    }
}
