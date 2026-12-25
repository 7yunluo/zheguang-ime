// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashSet;

use crate::user_words;

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct QuickPhrase {
    pub title: String,
    pub text: String,
}

pub fn clean_title(value: &str) -> String {
    value
        .replace("\r\n", " ")
        .replace(['\n', '\r', '\t'], " ")
        .trim()
        .to_string()
}

pub fn clean_text(value: &str) -> String {
    value
        .replace("\r\n", "\n")
        .replace('\r', "\n")
        .trim()
        .to_string()
}

pub fn normalize(phrase: &QuickPhrase) -> Option<QuickPhrase> {
    let text = clean_text(&phrase.text);
    if text.is_empty() {
        return None;
    }
    Some(QuickPhrase {
        title: clean_title(&phrase.title),
        text,
    })
}

pub fn canonical(items: &[QuickPhrase]) -> Vec<QuickPhrase> {
    let mut seen = HashSet::with_capacity(items.len());
    let mut out = Vec::with_capacity(items.len());
    for item in items {
        if let Some(norm) = normalize(item) {
            if seen.insert((norm.title.clone(), norm.text.clone())) {
                out.push(norm);
            }
        }
    }
    out.sort_by(|a, b| {
        user_words::cmp_utf16(&a.title, &b.title)
            .then_with(|| user_words::cmp_utf16(&a.text, &b.text))
    });
    out
}

pub fn decode(raw: &str) -> Vec<QuickPhrase> {
    if raw.is_empty() {
        return Vec::new();
    }
    let mut out = Vec::new();
    for line in raw.split('\n') {
        let line = line.strip_suffix('\r').unwrap_or(line);
        match line.split_once('\t') {
            None => {
                let title = unescape(line);
                if !title.is_empty() {
                    out.push(QuickPhrase {
                        title: String::new(),
                        text: title,
                    });
                }
            }
            Some((a, b)) => {
                let title = unescape(a);
                let text = unescape(b);
                if !text.is_empty() {
                    out.push(QuickPhrase { title, text });
                }
            }
        }
    }
    out
}

pub fn encode(items: &[QuickPhrase]) -> String {
    let mut lines = Vec::with_capacity(items.len());
    for phrase in items {
        let text = clean_text(&phrase.text);
        if text.is_empty() {
            continue;
        }
        let title = clean_title(&phrase.title);
        lines.push(format!("{}\t{}", escape(&title), escape(&text)));
    }
    lines.join("\n")
}

pub fn escape(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for ch in value.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\t' => out.push_str("\\t"),
            other => out.push(other),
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
