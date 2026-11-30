// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::io::{BufRead, BufReader};
use std::sync::OnceLock;

use flate2::read::GzDecoder;

const T2S_GZ: &[u8] = include_bytes!("../../core/src/main/resources/han_t2s.tsv.gz");

struct Table {
    chars: HashMap<char, String>,
    phrases: HashMap<usize, HashMap<String, String>>,
    max_phrase_len: usize,
    starts: Vec<bool>,
}

impl Table {
    fn load(gz_bytes: &[u8]) -> Self {
        let mut chars = HashMap::new();
        let mut phrases: HashMap<usize, HashMap<String, String>> = HashMap::new();
        let mut max_phrase_len = 1usize;
        let mut starts = vec![false; 65536];

        let reader = BufReader::new(GzDecoder::new(gz_bytes));
        for line in reader.lines().map_while(Result::ok) {
            let mut parts = line.split('\t');
            let Some(key) = parts.next() else { continue };
            let Some(val) = parts.next() else { continue };
            if key.is_empty() || val.is_empty() {
                continue;
            }
            let char_len = key.chars().count();
            if let Some(first) = key.chars().next() {
                let cp = first as u32;
                if cp < 65536 {
                    starts[cp as usize] = true;
                }
            }
            if char_len == 1 {
                if let Some(c) = key.chars().next() {
                    chars.insert(c, val.to_string());
                }
            } else if char_len > 1 {
                max_phrase_len = max_phrase_len.max(char_len);
                phrases
                    .entry(char_len)
                    .or_default()
                    .insert(key.to_string(), val.to_string());
            }
        }
        Table {
            chars,
            phrases,
            max_phrase_len,
            starts,
        }
    }

    fn starts_hit(&self, c: char) -> bool {
        let cp = c as u32;
        if cp < 65536 {
            self.starts[cp as usize]
        } else {
            self.chars.contains_key(&c)
        }
    }
}

static T2S: OnceLock<Table> = OnceLock::new();

fn table() -> &'static Table {
    T2S.get_or_init(|| Table::load(T2S_GZ))
}

pub fn to_simplified(text: &str) -> String {
    if text.is_empty() {
        return String::new();
    }
    let tbl = table();
    let mut has_hit = false;
    for c in text.chars() {
        if tbl.starts_hit(c) {
            has_hit = true;
            break;
        }
    }
    if !has_hit {
        return text.to_string();
    }
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len());
    let mut index = 0usize;
    while index < chars.len() {
        let ch = chars[index];
        if !tbl.starts_hit(ch) {
            out.push(ch);
            index += 1;
            continue;
        }
        let longest = tbl.max_phrase_len.min(chars.len() - index);
        let mut matched = false;
        for len in (2..=longest).rev() {
            if let Some(bucket) = tbl.phrases.get(&len) {
                let candidate: String = chars[index..index + len].iter().collect();
                if let Some(hit) = bucket.get(&candidate) {
                    out.push_str(hit);
                    index += len;
                    matched = true;
                    break;
                }
            }
        }
        if !matched {
            if let Some(hit) = tbl.chars.get(&ch) {
                out.push_str(hit);
            } else {
                out.push(ch);
            }
            index += 1;
        }
    }
    out
}
