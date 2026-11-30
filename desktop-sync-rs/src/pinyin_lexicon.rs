// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::io::{BufRead, BufReader};
use std::sync::OnceLock;

use flate2::read::GzDecoder;

const LEXICON_GZ: &[u8] = include_bytes!("../../core/src/main/resources/pinyin_lexicon.tsv.gz");

struct LexiconTable {
    chars: HashMap<char, String>,
    words: HashMap<String, Vec<String>>,
    max_word_len: usize,
}

impl LexiconTable {
    fn load() -> Self {
        let mut chars = HashMap::new();
        let mut words = HashMap::new();
        let mut max_word_len = 2usize;

        let reader = BufReader::new(GzDecoder::new(LEXICON_GZ));
        for line in reader.lines().map_while(Result::ok) {
            if line.trim().is_empty() || line.starts_with('#') {
                continue;
            }
            let mut fields = line.split('\t');
            let Some(text) = fields.next() else { continue };
            let Some(py_col) = fields.next() else { continue };
            let syllables: Vec<String> = py_col
                .split(' ')
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string())
                .collect();
            if text.is_empty() || syllables.is_empty() {
                continue;
            }
            let char_len = text.chars().count();
            if char_len == 1 {
                if let Some(c) = text.chars().next() {
                    chars.insert(c, syllables[0].clone());
                }
            } else {
                max_word_len = max_word_len.max(char_len);
                words.insert(text.to_string(), syllables);
            }
        }
        LexiconTable {
            chars,
            words,
            max_word_len,
        }
    }
}

static TABLE: OnceLock<LexiconTable> = OnceLock::new();

fn table() -> &'static LexiconTable {
    TABLE.get_or_init(LexiconTable::load)
}

pub fn pinyin(word: &str) -> Option<String> {
    if word.is_empty() {
        return None;
    }
    let tbl = table();
    if let Some(syllables) = tbl.words.get(word) {
        return Some(syllables.join(" "));
    }
    let chars: Vec<char> = word.chars().collect();
    let mut result: Vec<&str> = Vec::with_capacity(chars.len());
    let mut index = 0usize;
    while index < chars.len() {
        let max_len = tbl.max_word_len.min(chars.len() - index);
        let mut matched = 0usize;
        for len in (2..=max_len).rev() {
            let part: String = chars[index..index + len].iter().collect();
            if let Some(syllables) = tbl.words.get(&part) {
                for s in syllables {
                    result.push(s.as_str());
                }
                matched = len;
                break;
            }
        }
        if matched > 0 {
            index += matched;
            continue;
        }
        let syllable = tbl.chars.get(&chars[index])?;
        result.push(syllable.as_str());
        index += 1;
    }
    Some(result.join(" "))
}
