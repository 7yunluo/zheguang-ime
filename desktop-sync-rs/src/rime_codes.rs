// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use crate::syllables;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Scheme {
    Xiaohe,
    Ziranma,
    Microsoft,
}

#[allow(dead_code)]
pub const ALL_SCHEMES: &[Scheme] = &[Scheme::Xiaohe, Scheme::Ziranma, Scheme::Microsoft];

fn initial_key(initial: &str) -> &str {
    match initial {
        "zh" => "v",
        "ch" => "i",
        "sh" => "u",
        other => other,
    }
}

fn final_key(final_part: &str, scheme: Scheme) -> Option<&'static str> {
    match scheme {
        Scheme::Xiaohe => match final_part {
            "a" => Some("a"),
            "o" => Some("o"),
            "e" => Some("e"),
            "ai" => Some("d"),
            "ei" => Some("w"),
            "ao" => Some("c"),
            "ou" => Some("z"),
            "an" => Some("j"),
            "en" => Some("f"),
            "ang" => Some("h"),
            "eng" => Some("g"),
            "er" => Some("r"),
            "i" => Some("i"),
            "ia" => Some("x"),
            "ie" => Some("p"),
            "iao" => Some("n"),
            "iu" => Some("q"),
            "ian" => Some("m"),
            "in" => Some("b"),
            "iang" => Some("l"),
            "ing" => Some("k"),
            "iong" => Some("s"),
            "u" => Some("u"),
            "ua" => Some("x"),
            "uo" => Some("o"),
            "uai" => Some("k"),
            "ui" => Some("v"),
            "uan" => Some("r"),
            "un" => Some("y"),
            "uang" => Some("l"),
            "ong" => Some("s"),
            "v" => Some("v"),
            "ue" | "ve" => Some("t"),
            _ => None,
        },
        Scheme::Ziranma => match final_part {
            "a" => Some("a"),
            "o" => Some("o"),
            "e" => Some("e"),
            "ai" => Some("l"),
            "ei" => Some("z"),
            "ao" => Some("k"),
            "ou" => Some("b"),
            "an" => Some("j"),
            "en" => Some("f"),
            "ang" => Some("h"),
            "eng" => Some("g"),
            "er" => Some("r"),
            "i" => Some("i"),
            "ia" => Some("w"),
            "ie" => Some("x"),
            "iao" => Some("c"),
            "iu" => Some("q"),
            "ian" => Some("m"),
            "in" => Some("n"),
            "iang" => Some("d"),
            "ing" => Some("y"),
            "iong" => Some("s"),
            "u" => Some("u"),
            "ua" => Some("w"),
            "uo" => Some("o"),
            "uai" => Some("y"),
            "ui" => Some("v"),
            "uan" => Some("r"),
            "un" => Some("p"),
            "uang" => Some("d"),
            "ong" => Some("s"),
            "v" => Some("v"),
            "ue" | "ve" => Some("t"),
            _ => None,
        },
        Scheme::Microsoft => match final_part {
            "a" => Some("a"),
            "o" => Some("o"),
            "e" => Some("e"),
            "ai" => Some("l"),
            "ei" => Some("z"),
            "ao" => Some("k"),
            "ou" => Some("b"),
            "an" => Some("j"),
            "en" => Some("f"),
            "ang" => Some("h"),
            "eng" => Some("g"),
            "er" => Some("r"),
            "i" => Some("i"),
            "ia" => Some("w"),
            "ie" => Some("x"),
            "iao" => Some("c"),
            "iu" => Some("q"),
            "ian" => Some("m"),
            "in" => Some("n"),
            "iang" => Some("d"),
            "ing" => Some(";"),
            "iong" => Some("s"),
            "u" => Some("u"),
            "ua" => Some("w"),
            "uo" => Some("o"),
            "uai" => Some("y"),
            "ui" => Some("v"),
            "uan" => Some("r"),
            "un" => Some("p"),
            "uang" => Some("d"),
            "ong" => Some("s"),
            "v" => Some("y"),
            "ue" | "ve" => Some("t"),
            _ => None,
        },
    }
}

pub fn split_pinyin(pinyin: &str) -> Vec<String> {
    let normalized = pinyin.trim().to_ascii_lowercase();
    if normalized.is_empty() {
        return Vec::new();
    }
    if normalized.contains(' ') {
        return normalized
            .split(' ')
            .filter(|s| !s.is_empty())
            .map(|s| s.to_string())
            .collect();
    }
    split_continuous(&normalized).unwrap_or_else(|| vec![normalized])
}

pub fn valid_syllables(syls: &[String]) -> bool {
    let set = syllables::all_set();
    !syls.is_empty() && syls.iter().all(|s| set.contains(s.as_str()))
}

pub fn full(syls: &[String]) -> String {
    syls.concat()
}

pub fn double_code(syls: &[String], scheme: Scheme) -> String {
    let mut out = String::with_capacity(syls.len() * 2);
    for s in syls {
        out.push_str(&encode_syllable(s, scheme));
    }
    out
}

pub fn encode_syllable(syllable: &str, scheme: Scheme) -> String {
    let (initial, final_part) = syllables::split(syllable);
    let fk = final_key(final_part, scheme);
    if !initial.is_empty() {
        let mut s = String::from(initial_key(initial));
        s.push_str(fk.unwrap_or(final_part));
        return s;
    }
    if scheme == Scheme::Microsoft {
        let mut s = String::from("o");
        s.push_str(fk.unwrap_or(final_part));
        return s;
    }
    match final_part.len() {
        1 => format!("{}{}", final_part, final_part),
        2 => final_part.to_string(),
        _ => {
            let first = final_part.chars().next().unwrap_or(' ');
            let mut s = String::new();
            s.push(first);
            s.push_str(fk.unwrap_or(&final_part[1..]));
            s
        }
    }
}

fn split_continuous(input: &str) -> Option<Vec<String>> {
    if input.is_empty() || !input.is_ascii() {
        return None;
    }
    let set = syllables::all_set();
    let max_len = 6usize;
    let n = input.len();
    let mut reachable = vec![false; n + 1];
    reachable[0] = true;
    for i in 0..n {
        if !reachable[i] {
            continue;
        }
        let limit = max_len.min(n - i);
        for len in 1..=limit {
            if set.contains(&input[i..i + len]) {
                reachable[i + len] = true;
            }
        }
    }
    if !reachable[n] {
        return None;
    }
    let mut take = vec![0usize; n + 1];
    let mut can = vec![false; n + 1];
    can[n] = true;
    for i in (0..n).rev() {
        let limit = max_len.min(n - i);
        for len in (1..=limit).rev() {
            if !can[i + len] {
                continue;
            }
            if !set.contains(&input[i..i + len]) {
                continue;
            }
            can[i] = true;
            take[i] = len;
            break;
        }
    }
    let mut result = Vec::with_capacity(4);
    let mut i = 0usize;
    while take[i] != 0 {
        let len = take[i];
        result.push(input[i..i + len].to_string());
        i += len;
    }
    Some(result)
}
