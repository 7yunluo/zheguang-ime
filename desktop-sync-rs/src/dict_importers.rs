// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::io::{Cursor, Read};

use encoding_rs::{GB18030, GBK, UTF_16BE, UTF_16LE};
use flate2::read::ZlibDecoder;
use zip::ZipArchive;

use crate::pinyin_lexicon;
use crate::rime_userdb;
use crate::syllables;
use crate::user_words::{self, UserWordEntry, MAX_COUNT};

#[derive(Debug, Clone)]
pub struct WordListFile {
    pub format: &'static str,
    pub as_user_words: bool,
    pub entries: Vec<UserWordEntry>,
}

const MAX_MEMBER_BYTES: usize = 32 * 1024 * 1024;
const MAX_MEMBERS: usize = 8;
const MAX_ENTRIES: usize = 400_000;

pub fn sniff(bytes: &[u8]) -> Option<WordListFile> {
    if bytes.is_empty() {
        return None;
    }
    if let Some(hit) = packaged(bytes) {
        return Some(hit);
    }
    if let Some(hit) = binary(bytes) {
        return Some(hit);
    }
    let text = decode_text(bytes)?;
    from_text(&text)
}

pub fn from_text(text: &str) -> Option<WordListFile> {
    let body = text.strip_prefix('\u{FEFF}').unwrap_or(text);
    let lines: Vec<&str> = body.lines().collect();

    if let Some(entries) = ms_dctx::parse_or_null(body) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "微软拼音词库",
                as_user_words: true,
                entries,
            });
        }
    }
    if rime_userdb::looks_like_text(body) {
        let entries = rime_userdb::parse_text(body);
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "rime 用户词",
                as_user_words: true,
                entries,
            });
        }
    }
    if xunfei::looks_like_strict(&lines) {
        let entries = xunfei::parse_lines(&lines);
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "讯飞用户词库",
                as_user_words: true,
                entries,
            });
        }
    }
    let structured = user_words::parse_auto(body);
    if !structured.is_empty() {
        return Some(WordListFile {
            format: "词表",
            as_user_words: true,
            entries: structured,
        });
    }
    if wl_text::looks_like(&lines) {
        let loose = wl_text::parse(&lines);
        if !loose.is_empty() {
            return Some(WordListFile {
                format: "词库文本",
                as_user_words: true,
                entries: loose,
            });
        }
    }
    None
}

fn packaged(bytes: &[u8]) -> Option<WordListFile> {
    if !bytes.starts_with(&[b'P', b'K', 3, 4]) {
        return None;
    }
    let mut archive = ZipArchive::new(Cursor::new(bytes)).ok()?;
    let mut seen = 0usize;
    for i in 0..archive.len() {
        if seen >= MAX_MEMBERS {
            break;
        }
        let mut entry = archive.by_index(i).ok()?;
        if entry.is_dir() {
            continue;
        }
        seen += 1;
        let mut data = Vec::new();
        let mut buf = [0u8; 8192];
        let mut ok = true;
        loop {
            match entry.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    if data.len() + n > MAX_MEMBER_BYTES {
                        ok = false;
                        break;
                    }
                    data.extend_from_slice(&buf[..n]);
                }
                Err(_) => {
                    ok = false;
                    break;
                }
            }
        }
        if !ok || data.is_empty() {
            continue;
        }
        if let Some(hit) = binary(&data) {
            return Some(hit);
        }
        if let Some(text) = decode_text(&data) {
            if let Some(hit) = from_text(&text) {
                return Some(hit);
            }
        }
    }
    None
}

fn binary(bytes: &[u8]) -> Option<WordListFile> {
    if let Some(entries) = sogou_backup::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "搜狗词库备份",
                as_user_words: true,
                entries,
            });
        }
    }
    if let Some(entries) = ziguang_uwl::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "紫光拼音词库",
                as_user_words: false,
                entries,
            });
        }
    }
    if let Some(entries) = jidian_mb::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "极点五笔词库",
                as_user_words: false,
                entries,
            });
        }
    }
    if let Some(entries) = gboard::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "Gboard 用户词典",
                as_user_words: true,
                entries,
            });
        }
    }
    if let Some(entries) = baidu_bcd::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "百度分类词库",
                as_user_words: false,
                entries,
            });
        }
    }
    if let Some(entries) = ms_udl::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "微软自定义短语",
                as_user_words: true,
                entries,
            });
        }
    }
    if let Some(entries) = ms_self_study::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "微软拼音自学习词库",
                as_user_words: true,
                entries,
            });
        }
    }
    if let Some(entries) = baidu_backup::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "百度拼音备份",
                as_user_words: true,
                entries,
            });
        }
    }
    if let Some(entries) = qq_qpyd::parse_or_null(bytes) {
        if !entries.is_empty() {
            return Some(WordListFile {
                format: "QQ 分类词库",
                as_user_words: false,
                entries,
            });
        }
    }
    if let Some(entries) = scel::parse_or_null(bytes) {
        if !entries.is_empty() {
            let sogou = bytes.len() > 6 && bytes[4] == 0x44 && bytes[5] == 0x43;
            return Some(WordListFile {
                format: if sogou { "搜狗细胞词库" } else { "QQ 细胞词库" },
                as_user_words: false,
                entries,
            });
        }
    }
    None
}

/* ---------------- TextCodec ---------------- */

fn decode_text(bytes: &[u8]) -> Option<String> {
    if bytes.len() < 2 {
        return None;
    }
    let sample = &bytes[..bytes.len().min(4096)];
    let text = if sample[0] == 0xFF && sample[1] == 0xFE {
        decode_strict(&bytes[2..], UTF_16LE)?
    } else if sample[0] == 0xFE && sample[1] == 0xFF {
        decode_strict(&bytes[2..], UTF_16BE)?
    } else if sample.len() > 3 && sample[0] == 0xEF && sample[1] == 0xBB && sample[2] == 0xBF {
        std::str::from_utf8(&bytes[3..]).ok()?.to_string()
    } else if looks_utf16(sample) {
        decode_strict(bytes, UTF_16LE)?
    } else if let Ok(s) = std::str::from_utf8(bytes) {
        s.to_string()
    } else {
        decode_strict(bytes, GBK)?
    };
    if looks_textual(&text) {
        Some(text)
    } else {
        None
    }
}

fn looks_utf16(sample: &[u8]) -> bool {
    if sample.len() < 16 || sample.len() % 2 != 0 {
        return false;
    }
    let mut zeros = 0usize;
    let total = sample.len() / 2;
    let mut i = 1usize;
    while i < sample.len() {
        if sample[i] == 0 {
            zeros += 1;
        }
        i += 2;
    }
    total > 0 && (zeros as f32 / total as f32) > 0.4
}

fn decode_strict(bytes: &[u8], encoding: &'static encoding_rs::Encoding) -> Option<String> {
    if bytes.is_empty() {
        return None;
    }
    let (cow, had_errors) = encoding.decode_without_bom_handling(bytes);
    if had_errors {
        None
    } else {
        Some(cow.into_owned())
    }
}

fn looks_textual(text: &str) -> bool {
    if text.is_empty() {
        return false;
    }
    let mut total = 0usize;
    let mut control = 0usize;
    for ch in text.chars() {
        total += 1;
        if ch == '\u{FFFD}' {
            return false;
        }
        if matches!(ch, '\n' | '\r' | '\t') {
            continue;
        }
        if (ch as u32) < 0x20 || ch as u32 == 0x7F {
            control += 1;
        }
    }
    (control as f32 / total as f32) <= 0.02
}

/* ---------------- Helpers ---------------- */

fn is_cjk(c: char) -> bool {
    ('\u{4E00}'..='\u{9FFF}').contains(&c)
}

fn read_u16_le(bytes: &[u8], offset: usize) -> u16 {
    if offset + 2 > bytes.len() {
        return 0;
    }
    u16::from_le_bytes([bytes[offset], bytes[offset + 1]])
}

fn read_i32_le(bytes: &[u8], offset: usize) -> i32 {
    if offset + 4 > bytes.len() {
        return 0;
    }
    i32::from_le_bytes([
        bytes[offset],
        bytes[offset + 1],
        bytes[offset + 2],
        bytes[offset + 3],
    ])
}

fn read_utf16_le_nul(bytes: &[u8], offset: usize, byte_len: usize) -> String {
    let end = (offset + byte_len).min(bytes.len());
    let mut units = Vec::with_capacity(byte_len / 2);
    let mut idx = offset;
    while idx + 1 < end {
        let v = u16::from_le_bytes([bytes[idx], bytes[idx + 1]]);
        if v == 0 {
            break;
        }
        units.push(v);
        idx += 2;
    }
    String::from_utf16_lossy(&units)
}

/* ---------------- XunfeiParser ---------------- */

pub mod xunfei {
    use super::*;

    const BODY_MARKER: &str = "###以下为正文内容###";

    pub fn looks_like_strict(lines: &[&str]) -> bool {
        lines.iter().take(256).any(|l| l.trim() == BODY_MARKER)
            || lines.iter().take(256).any(|l| {
                l.contains("讯飞输入法用户词库") || l.trim() == "#文本编码方式:UTF-8"
            })
    }

    pub fn looks_like_lines(lines: &[&str]) -> bool {
        if looks_like_strict(lines) {
            return true;
        }
        lines
            .iter()
            .take(128)
            .filter(|l| parse_line(l).map(|w| is_word_like(&w)).unwrap_or(false))
            .count()
            >= 8
    }

    pub fn parse_lines(lines: &[&str]) -> Vec<UserWordEntry> {
        let start = lines.iter().position(|l| l.trim() == BODY_MARKER);
        let slice = match start {
            Some(pos) => &lines[pos + 1..],
            None => lines,
        };
        let mut entries = Vec::new();
        for &line in slice {
            let Some(word) = parse_line(line) else {
                continue;
            };
            let pinyin = if word.chars().all(is_cjk) {
                pinyin_lexicon::pinyin(&word)
            } else if word.chars().all(|c| c.is_ascii_alphabetic()) {
                Some(word.to_ascii_lowercase())
            } else {
                None
            };
            if let Some(py) = pinyin {
                entries.push(UserWordEntry::new(word, py, 1));
            }
        }
        entries
    }

    fn parse_line(line: &str) -> Option<String> {
        let text = line.trim();
        if text.is_empty() || text.starts_with('#') {
            return None;
        }
        let fields: Vec<&str> = text.split_whitespace().collect();
        let word = if fields.len() == 1 {
            fields[0].to_string()
        } else {
            fields.last()?.parse::<i32>().ok()?;
            fields[..fields.len() - 1].join(" ")
        };
        if word.is_empty() || word.chars().any(|c| c.is_whitespace()) {
            return None;
        }
        Some(word)
    }

    fn is_word_like(word: &str) -> bool {
        word.chars().all(|c| is_cjk(c) || c.is_ascii_alphabetic())
    }
}

/* ---------------- WlTextParser ---------------- */

mod wl_text {
    use super::*;

    const MAX_LINE: usize = 400;
    const LOOK_LINES: usize = 256;
    const MIN_HITS: usize = 3;
    const MAX_BARE_WORD: usize = 8;

    pub fn looks_like(lines: &[&str]) -> bool {
        let sample: Vec<&str> = lines
            .iter()
            .map(|l| l.trim())
            .filter(|l| !l.is_empty())
            .take(LOOK_LINES)
            .collect();
        if sample.is_empty() {
            return false;
        }
        let need = MIN_HITS.min(sample.len());
        let parsed: Vec<&str> = sample
            .iter()
            .copied()
            .filter(|l| parse_line(l).is_some())
            .collect();
        if parsed.len() < need || parsed.len() * 2 < sample.len() {
            return false;
        }
        let with_code = parsed
            .iter()
            .filter(|l| l.chars().any(|c| c.is_ascii_alphabetic() || c.is_ascii_digit()))
            .count();
        if with_code * 2 >= parsed.len() {
            return true;
        }
        parsed.len() == sample.len()
            && parsed
                .iter()
                .all(|l| l.chars().count() <= MAX_BARE_WORD && l.chars().all(is_cjk))
    }

    pub fn parse(lines: &[&str]) -> Vec<UserWordEntry> {
        lines.iter().filter_map(|l| parse_line(l)).collect()
    }

    fn parse_line(raw: &str) -> Option<UserWordEntry> {
        let line = raw.trim();
        if line.is_empty()
            || line.starts_with('#')
            || line.starts_with("---")
            || line.chars().count() > MAX_LINE
            || (line.contains(':') && !line.contains('\t'))
        {
            return None;
        }
        let mut runs: Vec<String> = Vec::new();
        let mut cur = String::new();
        for ch in line.chars() {
            if is_cjk(ch) {
                cur.push(ch);
            } else if !cur.is_empty() {
                runs.push(std::mem::take(&mut cur));
            }
        }
        if !cur.is_empty() {
            runs.push(cur);
        }
        if runs.is_empty() {
            return None;
        }
        let interleaved = line
            .chars()
            .all(|c| is_cjk(c) || c.is_ascii_alphabetic() || matches!(c, 'ü' | 'Ü' | '\''));
        let word = if runs.len() > 1 && runs.iter().all(|r| r.chars().count() == 1) && interleaved {
            runs.concat()
        } else {
            runs.into_iter().max_by_key(|r| r.chars().count())?
        };
        if word.is_empty() {
            return None;
        }
        let rest = line.replace(&word, " ");
        let count = extract_first_number(&rest)
            .filter(|&n| (1..=MAX_COUNT).contains(&n))
            .unwrap_or(1);
        let syls = extract_syllables(&rest);
        let valid_set = syllables::all_set();
        let word_len = word.chars().count();
        let pinyin = if syls.len() == word_len
            && syls
                .iter()
                .all(|s| valid_set.contains(s.as_str()) || (s.len() == 1 && s.as_bytes()[0].is_ascii_lowercase()))
        {
            syls.join(" ")
        } else if word_len <= MAX_BARE_WORD {
            pinyin_lexicon::pinyin(&word)?
        } else {
            return None;
        };
        Some(UserWordEntry::new(word, pinyin, count))
    }

    fn extract_first_number(s: &str) -> Option<i32> {
        let mut digits = String::new();
        for ch in s.chars() {
            if ch.is_ascii_digit() {
                digits.push(ch);
            } else if !digits.is_empty() {
                if digits.len() <= 7 {
                    if let Ok(v) = digits.parse::<i32>() {
                        return Some(v);
                    }
                }
                digits.clear();
            }
        }
        if !digits.is_empty() && digits.len() <= 7 {
            digits.parse::<i32>().ok()
        } else {
            None
        }
    }

    fn extract_syllables(s: &str) -> Vec<String> {
        let mut out = Vec::new();
        let mut cur = String::new();
        for ch in s.chars() {
            if ch.is_ascii_alphabetic() || matches!(ch, 'ü' | 'Ü') {
                cur.push(ch.to_ascii_lowercase());
            } else if !cur.is_empty() {
                out.push(std::mem::take(&mut cur));
            }
        }
        if !cur.is_empty() {
            out.push(cur);
        }
        out
    }
}

/* ---------------- ScelParser ---------------- */

mod scel {
    use super::*;

    const MAGIC_HEAD: [u8; 4] = [0x40, 0x15, 0x00, 0x00];
    const MAGIC_TAIL: [u8; 6] = [0x53, 0x01, 0x01, 0x00, 0x00, 0x00];
    const PINYIN_MAGIC: [u8; 4] = [0x9D, 0x01, 0x00, 0x00];
    const OFFSET_PINYIN: usize = 0x1540;
    const OFFSET_WORDS: usize = 0x2628;

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() <= OFFSET_WORDS {
            return None;
        }
        if bytes[0..4] != MAGIC_HEAD || bytes[6..12] != MAGIC_TAIL {
            return None;
        }
        if bytes[OFFSET_PINYIN..OFFSET_PINYIN + 4] != PINYIN_MAGIC {
            return None;
        }
        let mut pinyins: HashMap<u16, String> = HashMap::new();
        let mut offset = OFFSET_PINYIN + 4;
        while offset + 4 <= OFFSET_WORDS {
            let idx = read_u16_le(bytes, offset);
            let len = read_u16_le(bytes, offset + 2) as usize;
            offset += 4;
            if len == 0 || offset + len > OFFSET_WORDS {
                break;
            }
            pinyins.insert(idx, read_utf16_le_nul(bytes, offset, len));
            offset += len;
        }

        let mut entries = Vec::new();
        let mut pos = OFFSET_WORDS;
        while pos + 4 <= bytes.len() && entries.len() < MAX_ENTRIES {
            let same = read_u16_le(bytes, pos) as usize;
            let py_bytes = read_u16_le(bytes, pos + 2) as usize;
            pos += 4;
            if py_bytes % 2 != 0 || pos + py_bytes > bytes.len() {
                break;
            }
            let mut syls = Vec::with_capacity(py_bytes / 2);
            for i in 0..py_bytes / 2 {
                let key = read_u16_le(bytes, pos + i * 2);
                if let Some(s) = pinyins.get(&key) {
                    syls.push(s.clone());
                } else {
                    let letter = (key as i32) - (pinyins.len() as i32) + ('a' as i32);
                    if ('a' as i32..='z' as i32).contains(&letter) {
                        syls.push(((letter as u8) as char).to_string());
                    }
                }
            }
            pos += py_bytes;
            let pinyin = syls.join(" ");
            for _ in 0..same {
                if pos + 2 > bytes.len() || entries.len() >= MAX_ENTRIES {
                    break;
                }
                let word_bytes = read_u16_le(bytes, pos) as usize;
                pos += 2;
                if word_bytes == 0 || pos + word_bytes > bytes.len() {
                    break;
                }
                let word = read_utf16_le_nul(bytes, pos, word_bytes);
                pos += word_bytes;
                if pos + 2 > bytes.len() {
                    break;
                }
                let ext_bytes = read_u16_le(bytes, pos) as usize;
                pos += 2;
                if ext_bytes > 0 {
                    if pos + ext_bytes > bytes.len() {
                        break;
                    }
                    pos += ext_bytes;
                }
                if !word.is_empty() && !pinyin.is_empty() {
                    entries.push(UserWordEntry::new(word, pinyin.clone(), 1));
                }
            }
        }
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }
}

/* ---------------- SogouBackupParser ---------------- */

mod sogou_backup {
    use super::*;

    const MAGIC_SGPU: u32 = 0x55504753;
    const HASH_BUCKETS: usize = 500;
    const MAX_BUCKET_SLOTS: i32 = 100_000;
    const MAX_KEYS: usize = 64;
    const MAX_FIELDS: usize = 32;
    const DATA_TYPE_SIZES: [usize; 16] = [4, 1, 1, 2, 1, 2, 2, 4, 4, 8, 4, 4, 4, 0, 0, 0];

    fn syllable_table() -> Vec<String> {
        let mut v: Vec<String> = syllables::indexed().iter().map(|s| s.to_string()).collect();
        for c in 'a'..='z' {
            v.push(c.to_string());
        }
        for d in 0..=9 {
            v.push(d.to_string());
        }
        v.push("#".to_string());
        v
    }

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() <= 0x60 {
            return None;
        }
        let magic = read_i32_le(bytes, 0) as u32;
        let table = syllable_table();
        let raw = if magic == MAGIC_SGPU {
            parse_new(bytes, &table)?
        } else {
            parse_old(bytes, &table)?
        };
        let entries: Vec<UserWordEntry> = raw
            .into_iter()
            .filter_map(|(word, syls, count)| {
                if word.is_empty() || syls.is_empty() {
                    return None;
                }
                if !word.chars().all(is_cjk) || syls.len() != word.chars().count() {
                    return None;
                }
                Some(UserWordEntry::new(word, syls.join(" "), count.max(1)))
            })
            .collect();
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }

    fn parse_new(bytes: &[u8], table: &[String]) -> Option<Vec<(String, Vec<String>, i32)>> {
        let index_begin = read_i32_le(bytes, 0x38);
        let word_count = read_i32_le(bytes, 0x40);
        let dict_begin = read_i32_le(bytes, 0x44);
        if word_count < 0 || word_count as usize > MAX_ENTRIES || index_begin < 0 || dict_begin < 0
        {
            return None;
        }
        let mut out = Vec::with_capacity((word_count as usize).min(4096));
        for i in 0..word_count as usize {
            let idx_pos = (index_begin as usize).checked_add(4 * i)?;
            let idx = read_i32_le(bytes, idx_pos);
            let mut pos = (idx as isize + dict_begin as isize) as usize;
            if pos + 11 > bytes.len() {
                continue;
            }
            let count = read_u16_le(bytes, pos) as i32;
            pos += 9;
            let (syls, next_pos) = read_syllables(bytes, pos, table);
            pos = next_pos + 2;
            if pos + 2 > bytes.len() {
                continue;
            }
            let len = read_u16_le(bytes, pos) as usize;
            pos += 2;
            if len == 0 || pos + len > bytes.len() {
                continue;
            }
            let word = read_utf16_le_raw(bytes, pos, len);
            out.push((word, syls, count));
        }
        Some(out)
    }

    fn parse_old(bytes: &[u8], table: &[String]) -> Option<Vec<(String, Vec<String>, i32)>> {
        let size = bytes.len();
        let header_end = read_i32_le(bytes, 4) as usize;
        let key_count = read_i32_le(bytes, 8) as usize;
        let attr_count = read_i32_le(bytes, 12) as usize;
        let int_count = read_i32_le(bytes, 16) as usize;
        if !(1..=MAX_KEYS).contains(&key_count)
            || !(1..=MAX_KEYS).contains(&attr_count)
            || int_count > MAX_KEYS
        {
            return None;
        }
        let mut pos = 20usize;
        struct KeyItem {
            type_def: usize,
            data_types: Vec<usize>,
            attr_index: usize,
            pinyin_data_index: usize,
        }
        let mut keys = Vec::with_capacity(key_count);
        for _ in 0..key_count {
            if pos + 4 > size {
                return None;
            }
            let type_def = read_u16_le(bytes, pos) as usize;
            let field_count = read_u16_le(bytes, pos + 2) as usize;
            pos += 4;
            if type_def >= 100 || !(1..=MAX_FIELDS).contains(&field_count) {
                return None;
            }
            let mut data_types = Vec::with_capacity(field_count);
            for _ in 0..field_count {
                data_types.push(read_u16_le(bytes, pos) as usize);
                pos += 2;
            }
            let attr_index = read_i32_le(bytes, pos);
            let pinyin_data_index = read_i32_le(bytes, pos + 4);
            pos += 16;
            if attr_index < 0 || pinyin_data_index < 0 {
                return None;
            }
            keys.push(KeyItem {
                type_def,
                data_types,
                attr_index: attr_index as usize,
                pinyin_data_index: pinyin_data_index as usize,
            });
        }
        struct AttrItem {
            count: usize,
            data_id: usize,
        }
        let mut attrs = Vec::with_capacity(attr_count);
        for _ in 0..attr_count {
            let count = read_i32_le(bytes, pos);
            let data_id = read_i32_le(bytes, pos + 8);
            pos += 16;
            if count < 0 || data_id < 0 {
                return None;
            }
            attrs.push(AttrItem {
                count: count as usize,
                data_id: data_id as usize,
            });
        }
        pos += int_count * 4;
        if pos != header_end.checked_add(8)? {
            return None;
        }
        let table_size = 12 * (attrs.len() + int_count + keys.len()) + 24;
        pos += 8;
        let data_size = read_i32_le(bytes, pos) as usize;
        pos += 4;
        if data_size + table_size + header_end + 8 != size.checked_sub(80)? {
            return None;
        }
        let index_count = read_i32_le(bytes, pos) as usize;
        let attr_item_count = read_i32_le(bytes, pos + 4) as usize;
        let data_count = read_i32_le(bytes, pos + 8) as usize;
        pos += 12;
        if index_count > MAX_KEYS || attr_item_count > MAX_KEYS || data_count > MAX_KEYS {
            return None;
        }
        let read_regions = |p: &mut usize, n: usize| -> Option<Vec<usize>> {
            let mut v = Vec::with_capacity(n);
            for _ in 0..n {
                if *p + 12 > size {
                    return None;
                }
                v.push(read_i32_le(bytes, *p) as usize);
                *p += 12;
            }
            Some(v)
        };
        let index_items = read_regions(&mut pos, index_count)?;
        let attr_items = read_regions(&mut pos, attr_item_count)?;
        let data_items = read_regions(&mut pos, data_count)?;
        let base = pos;
        if header_end + 8 + table_size != base
            || index_items.is_empty()
            || attr_items.is_empty()
            || data_items.is_empty()
        {
            return None;
        }
        let key = &keys[0];
        if key.attr_index >= attrs.len()
            || key.attr_index >= attr_items.len()
            || key.pinyin_data_index >= data_items.len()
        {
            return None;
        }
        let attr = &attrs[key.attr_index];
        if attr.data_id >= data_items.len() || attr.count > key.data_types.len() {
            return None;
        }

        let field_size = |t: usize| -> Option<usize> { DATA_TYPE_SIZES.get(t).copied() };
        let masked = key.type_def & !0x70;
        let mut slot_size = (key.type_def >> 2) & 4;
        let plain = key.data_types.len() - attr.count;
        for idx in 0..plain {
            if idx > 0 || masked != 4 {
                slot_size += field_size(key.data_types[idx])?;
            }
        }
        if (key.type_def & 0x60) > 0 {
            slot_size += 4;
        }
        slot_size += 4;

        let mut attr_size = 0usize;
        for idx in (key.data_types.len() - attr.count)..key.data_types.len() {
            attr_size += field_size(key.data_types[idx])?;
        }
        if (key.type_def & 0x40) == 0 {
            attr_size += 4;
        }

        let attr_base = base + attr_items[key.attr_index];
        let index_base = base + index_items[0];
        let pinyin_base = base + data_items[key.pinyin_data_index];
        let word_base = base + data_items[attr.data_id];

        let salt_pos = size.checked_sub(0x4C)? + 56;
        let salt2 = read_i32_le(bytes, salt_pos);
        let salt3 = read_i32_le(bytes, salt_pos + 4);

        let mut entries = Vec::new();
        let Some(mut store_end) = (base + index_items[0]).checked_sub(8 * HASH_BUCKETS) else {
            return Some(Vec::new());
        };
        for _ in 0..HASH_BUCKETS {
            if entries.len() >= MAX_ENTRIES || store_end + 8 > size {
                break;
            }
            let bucket_offset = read_i32_le(bytes, store_end);
            let bucket_count = read_i32_le(bytes, store_end + 4).clamp(0, MAX_BUCKET_SLOTS) as usize;
            store_end += 8;
            for slot in 0..bucket_count {
                if entries.len() >= MAX_ENTRIES {
                    break;
                }
                let slot_pos = (index_base as isize) + (bucket_offset as isize) + (slot * slot_size) as isize;
                if slot_pos < 0 || (slot_pos as usize) + slot_size > size {
                    break;
                }
                let sp = slot_pos as usize;
                let pinyin_offset = read_i32_le(bytes, sp) as usize;
                let mut offset = read_i32_le(bytes, sp + slot_size - 4);
                let mut guard = 0usize;
                while offset >= 0 && guard < MAX_ENTRIES {
                    guard += 1;
                    let entry_pos = (attr_base as isize) + (offset as isize);
                    if entry_pos < 0 || (entry_pos as usize) + attr_size > size {
                        break;
                    }
                    let ep = entry_pos as usize;
                    let word_offset = read_i32_le(bytes, ep);
                    let count = read_u16_le(bytes, ep + 4) as i32;
                    let salt1 = read_u16_le(bytes, ep + 12) as i32;
                    let next = read_i32_le(bytes, ep + attr_size - 4);
                    let (syls, _) = read_syllables(bytes, pinyin_base + pinyin_offset, table);
                    let wpos = (word_base as isize) + (word_offset as isize);
                    if wpos >= 0 {
                        let word = read_encrypted_word(bytes, wpos as usize, salt1, salt2, salt3);
                        if !word.is_empty() {
                            entries.push((word, syls, count));
                        }
                    }
                    if next < 0 {
                        break;
                    }
                    offset = next;
                }
            }
        }
        Some(entries)
    }

    fn read_syllables(bytes: &[u8], mut pos: usize, table: &[String]) -> (Vec<String>, usize) {
        if pos + 2 > bytes.len() {
            return (Vec::new(), pos);
        }
        let len = (read_u16_le(bytes, pos) / 2) as usize;
        pos += 2;
        let mut out = Vec::with_capacity(len);
        for _ in 0..len {
            if pos + 2 > bytes.len() {
                break;
            }
            let key = read_u16_le(bytes, pos) as usize;
            pos += 2;
            if key < table.len() {
                out.push(table[key].clone());
            }
        }
        (out, pos)
    }

    fn read_encrypted_word(
        bytes: &[u8],
        mut pos: usize,
        salt1: i32,
        salt2: i32,
        salt3: i32,
    ) -> String {
        if pos + 2 > bytes.len() {
            return String::new();
        }
        let len = (read_u16_le(bytes, pos) / 2) as usize;
        pos += 2;
        let xor_key = ((salt1.wrapping_add(salt2).wrapping_shl(2))
            .wrapping_add(salt1.wrapping_add(salt3).wrapping_shl(2))
            & 0xFFFF) as u16;
        let shift = (salt2.rem_euclid(8)) as u32;
        let mut units = Vec::with_capacity(len);
        for _ in 0..len {
            if pos + 2 > bytes.len() {
                break;
            }
            let val = read_u16_le(bytes, pos);
            pos += 2;
            let rotated = if shift == 0 {
                val
            } else {
                val.rotate_right(shift)
            };
            units.push(rotated ^ xor_key);
        }
        String::from_utf16_lossy(&units)
    }

    fn read_utf16_le_raw(bytes: &[u8], offset: usize, byte_len: usize) -> String {
        let end = (offset + byte_len).min(bytes.len());
        let mut units = Vec::with_capacity(byte_len / 2);
        let mut idx = offset;
        while idx + 1 < end {
            units.push(u16::from_le_bytes([bytes[idx], bytes[idx + 1]]));
            idx += 2;
        }
        String::from_utf16_lossy(&units)
    }
}

/* ---------------- Microsoft parsers ---------------- */

mod ms_dctx {
    use super::*;
    use quick_xml::events::Event;
    use quick_xml::Reader;

    const MARKER: &str = "microsoft.com/ime/dctx";

    pub fn parse_or_null(text: &str) -> Option<Vec<UserWordEntry>> {
        if !text.contains(MARKER) {
            return None;
        }
        let mut reader = Reader::from_str(text);
        let mut entries = Vec::new();
        let mut in_entry = false;
        let mut cur_input = String::new();
        let mut cur_output = String::new();
        let mut field = 0u8; // 1 = InputString, 2 = OutputString
        let valid_set = syllables::indexed_set();

        loop {
            match reader.read_event() {
                Ok(Event::Start(e)) => {
                    let qn = e.name();
                    let loc = local(qn.as_ref());
                    if loc == b"DictionaryEntry" {
                        in_entry = true;
                        cur_input.clear();
                        cur_output.clear();
                        field = 0;
                    } else if in_entry && loc == b"InputString" {
                        field = 1;
                    } else if in_entry && loc == b"OutputString" {
                        field = 2;
                    }
                }
                Ok(Event::Text(e)) => {
                    if let Ok(t) = e.unescape() {
                        if field == 1 {
                            cur_input.push_str(&t);
                        } else if field == 2 {
                            cur_output.push_str(&t);
                        }
                    }
                }
                Ok(Event::End(e)) => {
                    let qn = e.name();
                    let loc = local(qn.as_ref());
                    if loc == b"DictionaryEntry" && in_entry {
                        in_entry = false;
                        if entries.len() < MAX_ENTRIES {
                            let word = cur_output.trim();
                            if !word.is_empty() {
                                let cleaned: String = cur_input
                                    .chars()
                                    .map(|c| if ('1'..='5').contains(&c) { ' ' } else { c })
                                    .collect();
                                let syls: Vec<&str> = cleaned
                                    .split([' ', '\'', '\t'])
                                    .map(|s| s.trim())
                                    .filter(|s| !s.is_empty())
                                    .collect();
                                let py = if syls.len() == word.chars().count()
                                    && syls.iter().all(|s| valid_set.contains(s))
                                {
                                    Some(syls.join(" "))
                                } else {
                                    pinyin_lexicon::pinyin(word)
                                };
                                if let Some(pinyin) = py {
                                    entries.push(UserWordEntry::new(word, pinyin, 1));
                                }
                            }
                        }
                    }
                    field = 0;
                }
                Ok(Event::Eof) => break,
                Err(_) => break,
                _ => {}
            }
        }
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }

    fn local(name: &[u8]) -> &[u8] {
        match name.iter().rposition(|&b| b == b':') {
            Some(p) => &name[p + 1..],
            None => name,
        }
    }
}

mod ms_udl {
    use super::*;

    const MAGIC: &[u8] = b"mschxudp";
    const RECORD_MAGIC: i32 = 0x00100010;
    const RECORD_HEADER: usize = 16;

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() < 0x40 || !bytes.starts_with(MAGIC) {
            return None;
        }
        let offset_start = read_i32_le(bytes, 0x10) as usize;
        let phrase_start = read_i32_le(bytes, 0x14) as usize;
        let phrase_end = read_i32_le(bytes, 0x18) as usize;
        let count = read_i32_le(bytes, 0x1C);
        if count < 0 || count as usize > MAX_ENTRIES {
            return None;
        }
        let count = count as usize;
        if offset_start < 0x40
            || phrase_start < offset_start + 4 * count
            || phrase_end < phrase_start
            || phrase_end > bytes.len()
        {
            return None;
        }
        let mut offsets = Vec::with_capacity(count + 1);
        for i in 0..count {
            offsets.push(read_i32_le(bytes, offset_start + 4 * i) as usize);
        }
        offsets.push(phrase_end - phrase_start);

        let valid_set = syllables::indexed_set();
        let mut entries = Vec::with_capacity(count);
        for i in 0..count {
            let start = phrase_start + offsets[i];
            let next = phrase_start + offsets[i + 1];
            if next > bytes.len() || next < start + RECORD_HEADER + 4 {
                continue;
            }
            if read_i32_le(bytes, start) != RECORD_MAGIC {
                continue;
            }
            let word_offset = read_u16_le(bytes, start + 4) as usize;
            if word_offset <= RECORD_HEADER + 2 {
                continue;
            }
            let code_len = word_offset - RECORD_HEADER - 2;
            if start + RECORD_HEADER + code_len + 2 > bytes.len() {
                continue;
            }
            let code = read_utf16_le_nul(bytes, start + RECORD_HEADER, code_len);
            let word_start = start + RECORD_HEADER + code_len + 2;
            if next <= word_start + 2 {
                continue;
            }
            let word_len = next - word_start - 2;
            let word = read_utf16_le_nul(bytes, word_start, word_len);
            if word.is_empty() {
                continue;
            }
            let segs: Vec<&str> = code.split('\'').filter(|s| !s.is_empty()).collect();
            let py = if segs.len() == word.chars().count()
                && segs.iter().all(|s| valid_set.contains(s))
            {
                Some(segs.join(" "))
            } else {
                pinyin_lexicon::pinyin(&word)
            };
            let Some(pinyin) = py else { continue };
            let candidate = (bytes[start + 6] as i32).max(1);
            entries.push(UserWordEntry::new(word, pinyin, candidate));
        }
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }
}

mod ms_self_study {
    use super::*;

    const MAGIC: [u8; 12] = [0x55, 0xAA, 0x88, 0x81, 0x02, 0x00, 0x60, 0x00, 0x55, 0xAA, 0x55, 0xAA];
    const WORD_BASE: usize = 0x2400;
    const ENTRY_SIZE: usize = 60;
    const MAX_WORD: usize = 12;

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() < WORD_BASE || !bytes.starts_with(&MAGIC) {
            return None;
        }
        let count = read_i32_le(bytes, 12);
        if count < 0 || count as usize > MAX_ENTRIES {
            return None;
        }
        let indexed = syllables::indexed();
        let mut entries = Vec::with_capacity((count as usize).min(4096));
        for i in 0..count as usize {
            let start = WORD_BASE + i * ENTRY_SIZE;
            if start + ENTRY_SIZE > bytes.len() {
                break;
            }
            let len = bytes[start + 10] as usize;
            if len == 0 || len > MAX_WORD {
                continue;
            }
            let word_start = start + 12;
            if word_start + len * 2 > bytes.len() {
                break;
            }
            let mut units = Vec::with_capacity(len);
            for off in 0..len {
                units.push(read_u16_le(bytes, word_start + off * 2));
            }
            let word = String::from_utf16_lossy(&units);
            if word.is_empty() {
                continue;
            }
            let mut syls = Vec::with_capacity(len);
            for off in 0..len {
                let at = word_start + len * 2 + off * 2;
                if at + 2 > bytes.len() {
                    break;
                }
                let id = read_u16_le(bytes, at) as usize;
                if id < indexed.len() {
                    syls.push(indexed[id]);
                }
            }
            let py = if syls.len() == word.chars().count() {
                Some(syls.join(" "))
            } else {
                pinyin_lexicon::pinyin(&word)
            };
            if let Some(pinyin) = py {
                entries.push(UserWordEntry::new(word, pinyin, 1));
            }
        }
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }
}

/* ---------------- BaiduBackupParser ---------------- */

mod baidu_backup {
    use super::*;

    const MASK: u32 = 0x2D382324;
    const ALPHABET: &[u8] = b"qogjOuCRNkfil5p4SQ3LAmxGKZTdesvB6z_YPahMI9t80rJyHW1DEwFbc7nUVX2-";

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() < 16 || bytes[0] != 0xFF || bytes[1] != 0xFE {
            return None;
        }
        let mut decode = [-1i8; 256];
        for (i, &b) in ALPHABET.iter().enumerate() {
            decode[b as usize] = i as i8;
        }
        let mut entries = Vec::new();
        let mut in_words = false;
        let mut found = false;
        let mut pos = 2usize;
        while pos + 1 < bytes.len() {
            let start = pos;
            while pos + 1 < bytes.len() {
                if bytes[pos] == 0x0A && bytes[pos + 1] == 0x00 {
                    break;
                }
                pos += 2;
            }
            let end = pos;
            pos += 2;
            if end <= start {
                continue;
            }
            let Some(raw_line) = decode_line(bytes, start, end, &decode) else {
                continue;
            };
            let line = raw_line.trim();
            match line {
                "<cnword>" => {
                    in_words = true;
                    found = true;
                    continue;
                }
                "<enword>" | "<sysusrword>" => {
                    if in_words {
                        return if entries.is_empty() { None } else { Some(entries) };
                    }
                }
                _ => {}
            }
            if !in_words || entries.len() >= MAX_ENTRIES {
                continue;
            }
            let Some(open) = line.find('(') else { continue };
            let Some(close_rel) = line[open + 1..].find(')') else {
                continue;
            };
            let word = line[..open].trim();
            if word.is_empty() {
                continue;
            }
            let py_inner = &line[open + 1..open + 1 + close_rel];
            let syls: Vec<&str> = py_inner
                .split('|')
                .map(|s| s.trim())
                .filter(|s| !s.is_empty())
                .collect();
            if syls.is_empty() {
                continue;
            }
            let count = line
                .split(' ')
                .nth(1)
                .and_then(|s| s.parse::<i32>().ok())
                .map(|c| c.clamp(1, MAX_COUNT))
                .unwrap_or(1);
            entries.push(UserWordEntry::new(word, syls.join(" "), count));
        }
        if found && !entries.is_empty() {
            Some(entries)
        } else {
            None
        }
    }

    fn decode_line(bytes: &[u8], start: usize, end: usize, decode: &[i8; 256]) -> Option<String> {
        let len = end - start;
        if len < 2 || len % 4 != 2 {
            return None;
        }
        let rem = (bytes[end - 2] as i32) - (b'A' as i32);
        if !(0..=2).contains(&rem) || bytes[end - 1] != 0 {
            return None;
        }
        let mut mapped = Vec::with_capacity(len - 2);
        for &b in &bytes[start..end - 2] {
            let v = decode[b as usize];
            if v < 0 {
                return None;
            }
            mapped.push(v as u8);
        }
        let mut plain = vec![0u8; mapped.len() / 4 * 3];
        for i in 0..mapped.len() / 4 {
            let high = mapped[i * 4 + 3];
            plain[i * 3] = mapped[i * 4] | ((high & 0b110000) << 2);
            plain[i * 3 + 1] = mapped[i * 4 + 1] | ((high & 0b1100) << 4);
            plain[i * 3 + 2] = mapped[i * 4 + 2] | ((high & 0b11) << 6);
        }
        let mut size = plain.len();
        if rem > 0 {
            for _ in 0..(3 - rem) {
                if size == 0 || plain[size - 1] != 0 {
                    return None;
                }
                size -= 1;
            }
        }
        let mut offset = 0usize;
        while offset < size {
            let chunk = 4.min(size - offset);
            let mut val = 0u32;
            for i in 0..chunk {
                val |= (plain[offset + i] as u32) << (8 * i);
            }
            val ^= MASK;
            if chunk == 4 {
                val = val.rotate_left(3);
            }
            for i in 0..chunk {
                plain[offset + i] = ((val >> (8 * i)) & 0xff) as u8;
            }
            offset += 4;
        }
        let mut units = Vec::with_capacity(size / 2);
        let mut i = 0usize;
        while i + 1 < size {
            units.push(u16::from_le_bytes([plain[i], plain[i + 1]]));
            i += 2;
        }
        Some(String::from_utf16_lossy(&units))
    }
}

/* ---------------- BaiduBcdParser ---------------- */

mod baidu_bcd {
    use super::*;

    const MAGIC: &[u8] = b"biptbdsw";
    const BODY_BASE: usize = 0x350;
    const END_FIELD: usize = 0x60;
    const LENGTH_FIELD: usize = 0x44;
    const MAX_WORD: usize = 64;

    const INITIALS: &[&str] = &[
        "c", "d", "b", "f", "g", "h", "ch", "j", "k", "l", "m", "n", "", "p", "q", "r", "s", "t",
        "sh", "zh", "w", "x", "y", "z",
    ];
    const FINALS: &[&str] = &[
        "uang", "iang", "iong", "ang", "eng", "ian", "iao", "ing", "ong", "uai", "uan", "ai", "an",
        "ao", "ei", "en", "er", "ua", "ie", "in", "iu", "ou", "ia", "ue", "ui", "un", "uo", "a",
        "e", "i", "o", "u", "v",
    ];

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() < BODY_BASE || !bytes.starts_with(MAGIC) {
            return None;
        }
        let declared = read_i32_le(bytes, END_FIELD);
        let len_field = read_i32_le(bytes, LENGTH_FIELD);
        let end = if declared > BODY_BASE as i32 && (declared as usize) <= bytes.len() {
            declared as usize
        } else if len_field > 0 && BODY_BASE + (len_field as usize) <= bytes.len() {
            BODY_BASE + (len_field as usize)
        } else {
            bytes.len()
        };
        let mut entries = Vec::new();
        let mut pos = BODY_BASE;
        while pos + 4 <= end && entries.len() < MAX_ENTRIES {
            let length = read_u16_le(bytes, pos) as i16;
            pos += 4;
            if length < 1 || length as usize > MAX_WORD {
                break;
            }
            let length = length as usize;
            if pos + length * 4 > end {
                break;
            }
            let mut syls = Vec::with_capacity(length);
            for _ in 0..length {
                let ini = bytes[pos] as usize;
                let fin = bytes[pos + 1] as usize;
                pos += 2;
                if ini < INITIALS.len() && fin < FINALS.len() {
                    syls.push(format!("{}{}", INITIALS[ini], FINALS[fin]));
                }
            }
            let mut units = Vec::with_capacity(length);
            for i in 0..length {
                units.push(read_u16_le(bytes, pos + i * 2));
            }
            pos += length * 2;
            let word = String::from_utf16_lossy(&units);
            if !word.is_empty() && syls.len() == word.chars().count() {
                entries.push(UserWordEntry::new(word, syls.join(" "), 1));
            }
        }
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }
}

/* ---------------- QqQpydParser ---------------- */

mod qq_qpyd {
    use super::*;

    const INDEX_SIZE: usize = 10;
    const MAX_PLAIN: usize = 128 * 1024 * 1024;

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() < 0x4C {
            return None;
        }
        let data_offset = read_i32_le(bytes, 0x38);
        let data_length = read_i32_le(bytes, 0x3C);
        let plain_length = read_i32_le(bytes, 0x40);
        let count = read_i32_le(bytes, 0x44);
        if data_offset < 0x4C
            || data_length <= 0
            || (data_offset as usize) + (data_length as usize) != bytes.len()
        {
            return None;
        }
        if !(INDEX_SIZE as i32..=MAX_PLAIN as i32).contains(&plain_length)
            || !(1..=MAX_ENTRIES as i32).contains(&count)
        {
            return None;
        }
        let data_offset = data_offset as usize;
        let data_length = data_length as usize;
        let plain_length = plain_length as usize;
        if bytes[data_offset] != 0x78 {
            return None;
        }
        let mut decoder = ZlibDecoder::new(&bytes[data_offset..data_offset + data_length]);
        let mut plain = Vec::with_capacity(plain_length);
        decoder.read_to_end(&mut plain).ok()?;
        if plain.len() < plain_length {
            return None;
        }

        let mut entries = Vec::with_capacity((count as usize).min(4096));
        let mut idx = 0usize;
        let mut data_start: Option<usize> = None;
        while entries.len() < count as usize && idx + INDEX_SIZE <= plain_length {
            if let Some(ds) = data_start {
                if idx >= ds {
                    break;
                }
            }
            let py_len = plain[idx] as usize;
            let word_len = plain[idx + 1] as usize;
            let py_off = read_i32_le(&plain, idx + 6);
            idx += INDEX_SIZE;
            if py_off < INDEX_SIZE as i32 {
                continue;
            }
            let py_off = py_off as usize;
            if data_start.is_none() {
                data_start = Some(py_off);
            }
            if py_off + py_len + word_len > plain_length {
                continue;
            }
            let py_str = std::str::from_utf8(&plain[py_off..py_off + py_len]).unwrap_or("");
            let syls: Vec<&str> = py_str.split('\'').filter(|s| !s.is_empty()).collect();
            let word = read_utf16_le_nul(&plain, py_off + py_len, word_len);
            if word.is_empty() {
                continue;
            }
            let py = if syls.len() == word.chars().count() {
                Some(syls.join(" "))
            } else {
                pinyin_lexicon::pinyin(&word)
            };
            if let Some(pinyin) = py {
                entries.push(UserWordEntry::new(word, pinyin, 1));
            }
        }
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }
}

/* ---------------- ZiGuangUwlParser ---------------- */

mod ziguang_uwl {
    use super::*;

    const SEGMENT_BASE: usize = 0xC00;
    const SEGMENT_SIZE: usize = 1024;
    const MAX_SEGMENTS: i32 = 4096;

    const INITIALS: &[&str] = &[
        "", "b", "c", "ch", "d", "f", "g", "h", "j", "k", "l", "m", "n", "p", "q", "r", "s", "sh",
        "t", "w", "x", "y", "z", "zh",
    ];
    const FINALS: &[&str] = &[
        "", "a", "ai", "an", "ang", "ao", "e", "ei", "en", "eng", "er", "i", "ia", "ian", "iang",
        "iao", "ie", "in", "ing", "iong", "iu", "o", "ong", "ou", "u", "ua", "uai", "uan", "uang",
        "ue", "ui", "un", "uo", "v",
    ];

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() < SEGMENT_BASE + SEGMENT_SIZE {
            return None;
        }
        let count = read_i32_le(bytes, 0x44);
        let segments = read_i32_le(bytes, 0x48);
        if !(1..=MAX_ENTRIES as i32).contains(&count) || !(1..=MAX_SEGMENTS).contains(&segments) {
            return None;
        }
        let segments = segments as usize;
        if SEGMENT_BASE + segments * SEGMENT_SIZE > bytes.len() {
            return None;
        }
        let is_utf16 = bytes[0x02] == 0x09;
        let mut entries = Vec::with_capacity((count as usize).min(4096));
        for seg in 0..segments {
            if entries.len() >= MAX_ENTRIES {
                break;
            }
            let start = SEGMENT_BASE + seg * SEGMENT_SIZE;
            let end = start + SEGMENT_SIZE;
            let body_len = read_i32_le(bytes, start + 12);
            if body_len <= 0 {
                continue;
            }
            let body_len = body_len as usize;
            let mut pos = start + 16;
            let mut read = 0usize;
            while read < body_len && pos + 4 <= end {
                let first = bytes[pos] as usize;
                let second = bytes[pos + 1] as usize;
                let syl_count = (second & 0x0F) * 2 + (first >> 7);
                let raw_wlen = first & 0x7F;
                if raw_wlen == 0 {
                    break;
                }
                let word_len = raw_wlen - 1;
                let record_len = 4 + word_len + syl_count * 2;
                if pos + record_len > end {
                    break;
                }
                let rank = read_u16_le(bytes, pos + 2) as i32;
                let mut cursor = pos + 4;
                let mut py_parts = Vec::with_capacity(syl_count);
                for _ in 0..syl_count {
                    let ib = bytes[cursor] as usize;
                    let fb = bytes[cursor + 1] as usize;
                    cursor += 2;
                    let ini = ib & 0x1F;
                    let fin = (ib >> 5) + (fb << 3);
                    if ini < INITIALS.len() && fin < FINALS.len() {
                        py_parts.push(format!("{}{}", INITIALS[ini], FINALS[fin]));
                    } else {
                        py_parts.push(String::new());
                    }
                }
                let word_slice = &bytes[cursor..cursor + word_len];
                let word_raw = if is_utf16 {
                    let (cow, _) = UTF_16LE.decode_without_bom_handling(word_slice);
                    cow.into_owned()
                } else {
                    let (cow, _) = GB18030.decode_without_bom_handling(word_slice);
                    cow.into_owned()
                };
                let word = word_raw.trim();
                pos += record_len;
                read += record_len;
                if word.is_empty() {
                    continue;
                }
                let code = if py_parts.len() == word.chars().count()
                    && py_parts.iter().all(|s| !s.is_empty())
                {
                    Some(py_parts.join(" "))
                } else {
                    pinyin_lexicon::pinyin(word)
                };
                if let Some(pinyin) = code {
                    entries.push(UserWordEntry::new(word, pinyin, rank.clamp(1, MAX_COUNT)));
                }
            }
        }
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }
}

/* ---------------- JidianMbParser ---------------- */

mod jidian_mb {
    use super::*;

    const MAGIC: &[u8] = b"Freeime Dictionary";
    const PHRASE_BASE: usize = 0x1B620;
    const FLAG_SIMPLIFIED: u8 = 0x32;

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() < PHRASE_BASE + 3 || !bytes.starts_with(MAGIC) {
            return None;
        }
        let valid_set = syllables::all_set();
        let mut entries = Vec::new();
        let mut pos = PHRASE_BASE;
        while pos + 3 <= bytes.len() && entries.len() < MAX_ENTRIES {
            let code_len = bytes[pos] as usize;
            let word_len = bytes[pos + 1] as usize;
            let flag = bytes[pos + 2];
            pos += 3;
            if code_len == 0 || word_len == 0 || pos + code_len + word_len > bytes.len() {
                break;
            }
            let code = std::str::from_utf8(&bytes[pos..pos + code_len]).unwrap_or("");
            pos += code_len;
            let mut word = read_utf16_le_nul(bytes, pos, word_len);
            pos += word_len;
            if flag == FLAG_SIMPLIFIED {
                if let Some(first) = word.chars().next() {
                    word = first.to_string();
                }
            }
            if word.is_empty() {
                continue;
            }
            let py = split_greedy(code, valid_set)
                .map(|v| v.join(" "))
                .or_else(|| pinyin_lexicon::pinyin(&word));
            if let Some(pinyin) = py {
                entries.push(UserWordEntry::new(word, pinyin, 1));
            }
        }
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }

    fn split_greedy<'a>(
        code: &'a str,
        valid: &std::collections::HashSet<&'static str>,
    ) -> Option<Vec<&'a str>> {
        if code.is_empty() || !code.bytes().all(|b| b.is_ascii_lowercase()) {
            return None;
        }
        let mut out = Vec::new();
        let mut i = 0usize;
        while i < code.len() {
            let max_len = 6.min(code.len() - i);
            let mut hit = None;
            for len in (1..=max_len).rev() {
                let cand = &code[i..i + len];
                if valid.contains(cand) {
                    hit = Some(cand);
                    break;
                }
            }
            let matched = hit?;
            out.push(matched);
            i += matched.len();
        }
        Some(out)
    }
}

/* ---------------- GboardParser ---------------- */

mod gboard {
    use super::*;

    const MAGIC: [u8; 4] = [0x96, 0xA4, 0xCB, 0xA7];
    const DA_TRIE: &[u8] = b"DA-TRIE\0";
    const PHRASE_TABLE: &[u8] = b"FixedPhraseTable";
    const P_TABLE: &[u8] = b"P-TABLE\0";

    fn gboard_initial(b: u8) -> Option<&'static str> {
        match b {
            0x81 => Some(""),
            0x82 => Some("b"),
            0x83 => Some("c"),
            0x84 => Some("ch"),
            0x85 => Some("d"),
            0x86 => Some("f"),
            0x87 => Some("g"),
            0x88 => Some("h"),
            0x89 => Some("j"),
            0x8A => Some("k"),
            0x8B => Some("l"),
            0x8C => Some("m"),
            0x8D => Some("n"),
            0x8E => Some("p"),
            0x8F => Some("q"),
            0x90 => Some("r"),
            0x91 => Some("s"),
            0x92 => Some("sh"),
            0x93 => Some("t"),
            0x94 => Some("w"),
            0x95 => Some("x"),
            0x96 => Some("y"),
            0x97 => Some("z"),
            0x98 => Some("zh"),
            _ => None,
        }
    }

    fn gboard_final(b: u8) -> Option<&'static str> {
        match b {
            0x82 => Some("ang"),
            0x83 => Some("ei"),
            0x85 => Some("ai"),
            0x86 => Some("in"),
            0x87 => Some("iu"),
            0x88 => Some("ong"),
            0x89 => Some("ao"),
            0x8A => Some("an"),
            0x8B => Some("uai"),
            0x8C => Some("en"),
            0x8D => Some("iong"),
            0x8E => Some("uan"),
            0x8F => Some("ia"),
            0x90 => Some("ing"),
            0x91 => Some("ie"),
            0x92 => Some("er"),
            0x93 => Some("iao"),
            0x94 => Some("ian"),
            0x96 => Some("eng"),
            0x97 => Some("iang"),
            0x98 => Some("ui"),
            0x9A => Some("uang"),
            0x9B => Some("a"),
            0x9C => Some("e"),
            0x9D => Some("i"),
            0x9E => Some("o"),
            0x9F => Some("uo"),
            0xA0 => Some("un"),
            0xA1 => Some("u"),
            0xA2 => Some("v"),
            0xA3 => Some("ve"),
            0xA4 => Some("ou"),
            0xA5 => Some("ua"),
            _ => None,
        }
    }

    pub fn parse_or_null(bytes: &[u8]) -> Option<Vec<UserWordEntry>> {
        if bytes.len() < 0x400 || !bytes.starts_with(&MAGIC) {
            return None;
        }
        let trie_at = find_bytes(bytes, DA_TRIE, 0)?;
        let rows_at = find_bytes(bytes, PHRASE_TABLE, 0)?;
        find_bytes(bytes, P_TABLE, 0)?;
        let words_at = find_bytes(bytes, PHRASE_TABLE, rows_at + 1)?;

        let structure = trie_at + 16;
        let node_count = read_i32_le(bytes, structure + 12);
        let node_base = structure + 536;
        if !(2..=1_000_000).contains(&node_count)
            || node_base + (node_count as usize) * 8 > bytes.len()
        {
            return None;
        }
        let row_count = read_i32_le(bytes, words_at + 20);
        let row_size = read_i32_le(bytes, words_at + 24);
        let row_base = words_at + 28;
        if !(1..=MAX_ENTRIES as i32).contains(&row_count) || row_size < 14 {
            return None;
        }
        let row_count = row_count as usize;
        let row_size = row_size as usize;
        if row_base + row_count * row_size > bytes.len() {
            return None;
        }

        let mut words: HashMap<String, (String, i32)> = HashMap::new();
        let mut order: Vec<String> = Vec::new();
        for i in 0..row_count {
            let off = row_base + i * row_size;
            let key_node = read_i32_le(bytes, off);
            let val_node = read_i32_le(bytes, off + 4);
            let flags = bytes[off + 11];
            if (flags & 0x08) != 0 {
                continue;
            }
            let Some(val_path) = trie_path(bytes, node_base, node_count, val_node) else {
                continue;
            };
            let trimmed = if val_path.last() == Some(&0) {
                &val_path[..val_path.len() - 1]
            } else {
                &val_path[..]
            };
            let word = String::from_utf8_lossy(trimmed).trim().to_string();
            if word.is_empty() {
                continue;
            }
            if !words.contains_key(&word) {
                order.push(word.clone());
            }
            let entry = words.entry(word).or_insert_with(|| (String::new(), 0));
            if (flags & 0x40) != 0 {
                if let Some(kp) = trie_path(bytes, node_base, node_count, key_node) {
                    let dec = decode_pinyin(&kp);
                    if !dec.is_empty() {
                        entry.0 = dec;
                    }
                }
                let freq = read_i32_le(bytes, off + 8) & 0xFFFFFF;
                if freq > entry.1 {
                    entry.1 = freq;
                }
            }
        }

        let entries: Vec<UserWordEntry> = order
            .into_iter()
            .filter_map(|word| {
                let (py, rank) = words.remove(&word)?;
                let code = if !py.is_empty() {
                    py
                } else {
                    pinyin_lexicon::pinyin(&word)?
                };
                Some(UserWordEntry::new(word, code, rank.max(1)))
            })
            .collect();
        if entries.is_empty() {
            None
        } else {
            Some(entries)
        }
    }

    fn trie_path(bytes: &[u8], node_base: usize, node_count: i32, target: i32) -> Option<Vec<u8>> {
        if target <= 0 || target >= node_count {
            return None;
        }
        let mut out = Vec::new();
        let mut node = target;
        for _ in 0..4096 {
            if node == 1 {
                out.reverse();
                return Some(out);
            }
            if node <= 0 || node >= node_count {
                return None;
            }
            let parent = read_i32_le(bytes, node_base + (node as usize) * 8 + 4);
            if parent <= 0 || parent >= node_count {
                return None;
            }
            let parent_base = read_i32_le(bytes, node_base + (parent as usize) * 8);
            let ch = node - parent_base;
            if !(0..=255).contains(&ch) {
                return None;
            }
            out.push(ch as u8);
            node = parent;
        }
        None
    }

    fn decode_pinyin(path: &[u8]) -> String {
        let mut syls = Vec::new();
        let mut i = 0usize;
        while i < path.len() {
            let lead = path[i];
            if lead == 0 {
                break;
            }
            if lead < 0x80 {
                i += 1;
                continue;
            }
            if lead != 0xEE || i + 2 >= path.len() {
                break;
            }
            let Some(ini) = gboard_initial(path[i + 1]) else {
                break;
            };
            let fin_b = path[i + 2];
            if fin_b == 0x80 {
                i += 3;
                continue;
            }
            let Some(fin) = gboard_final(fin_b) else {
                break;
            };
            syls.push(format!("{}{}", ini, fin));
            i += 3;
        }
        syls.join(" ")
    }

    fn find_bytes(haystack: &[u8], needle: &[u8], from: usize) -> Option<usize> {
        if needle.is_empty() || from + needle.len() > haystack.len() {
            return None;
        }
        haystack[from..]
            .windows(needle.len())
            .position(|w| w == needle)
            .map(|p| p + from)
    }
}
