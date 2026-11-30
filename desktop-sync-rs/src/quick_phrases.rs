// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QuickPhrase {
    pub title: String,
    pub text: String,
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
