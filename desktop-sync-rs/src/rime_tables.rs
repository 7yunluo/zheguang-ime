// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use crate::han_variant;
use crate::pinyin_lexicon;
use crate::rime_codes::{self, Scheme};
use crate::user_words::{cmp_utf16, UserWordEntry, MAX_COUNT};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TableTarget {
    pub suffix: &'static str,
    pub scheme: Option<Scheme>,
}

pub const TABLE_TARGETS: &[TableTarget] = &[
    TableTarget {
        suffix: "pinyin",
        scheme: None,
    },
    TableTarget {
        suffix: "flypy",
        scheme: Some(Scheme::Xiaohe),
    },
    TableTarget {
        suffix: "ziranma",
        scheme: Some(Scheme::Ziranma),
    },
    TableTarget {
        suffix: "microsoft",
        scheme: Some(Scheme::Microsoft),
    },
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RimeRow {
    pub word: String,
    pub code: String,
    pub weight: i32,
}

#[derive(Debug, Clone)]
pub struct ResolvedWord {
    pub word: String,
    pub syllables: Vec<String>,
    pub weight: i32,
}

pub struct ResolvedWords {
    pub words: Vec<ResolvedWord>,
    pub skipped: usize,
}

pub fn code_for_target(syllables: &[String], scheme: Option<Scheme>) -> String {
    match scheme {
        None => rime_codes::full(syllables),
        Some(s) => rime_codes::double_code(syllables, s),
    }
}

pub fn resolve(entries: &[UserWordEntry]) -> ResolvedWords {
    let mut words = Vec::with_capacity(entries.len());
    let mut skipped = 0usize;
    for entry in entries {
        let Some(word) = clean_word(&entry.word) else {
            skipped += 1;
            continue;
        };
        let Some(syllables) = syllables_of(&word, &entry.pinyin) else {
            skipped += 1;
            continue;
        };
        words.push(ResolvedWord {
            word,
            syllables,
            weight: entry.count.clamp(1, MAX_COUNT),
        });
    }
    ResolvedWords { words, skipped }
}

pub fn rows_for_target(words: &[ResolvedWord], scheme: Option<Scheme>) -> Vec<RimeRow> {
    let mut rows = Vec::with_capacity(words.len());
    for item in words {
        let code = code_for_target(&item.syllables, scheme);
        if !code.is_empty() {
            rows.push(RimeRow {
                word: item.word.clone(),
                code,
                weight: item.weight,
            });
        }
    }
    rows
}

pub fn format_table(db_name: &str, rows: &[RimeRow]) -> String {
    let mut sorted = rows.to_vec();
    sorted.sort_by(|a, b| {
        cmp_utf16(&a.code, &b.code)
            .then_with(|| cmp_utf16(&a.word, &b.word))
            .then_with(|| a.weight.cmp(&b.weight))
    });
    let mut out = String::with_capacity(sorted.len() * 16 + 64);
    out.push_str("# Rime table\n");
    out.push_str("#@db_name\t");
    out.push_str(db_name);
    out.push('\n');
    out.push_str("#@db_type\ttabledb\n");
    for row in &sorted {
        out.push_str(&row.word);
        out.push('\t');
        out.push_str(&row.code);
        out.push('\t');
        out.push_str(&row.weight.to_string());
        out.push('\n');
    }
    out
}

pub fn syllables_of(word: &str, pinyin: &str) -> Option<Vec<String>> {
    let clean = clean_word(word)?;
    let resolved = if pinyin.trim().is_empty() {
        pinyin_lexicon::pinyin(&clean)?
    } else {
        pinyin.trim().to_string()
    };
    let syllables = rime_codes::split_pinyin(&resolved);
    if syllables.is_empty() {
        return None;
    }
    if !clean.chars().any(|c| (c as u32) < 0x80) && !rime_codes::valid_syllables(&syllables) {
        return None;
    }
    Some(syllables)
}

pub fn clean_word(word: &str) -> Option<String> {
    let clean = word.replace(['\t', '\n', '\r'], " ");
    let trimmed = clean.trim();
    if trimmed.is_empty() {
        return None;
    }
    let simp = han_variant::to_simplified(trimmed);
    if simp.is_empty() {
        None
    } else {
        Some(simp)
    }
}
