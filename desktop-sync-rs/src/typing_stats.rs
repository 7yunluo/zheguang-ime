// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::cmp::Ordering;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io::{self, BufRead, BufReader, Write};
use std::path::PathBuf;

use crate::paths;
use crate::sync_shards::{self, SyncStatsManifest};
use crate::user_words::cmp_utf16;

pub const TOUCH_SCALE: i32 = 100;
pub const STORE_KEYS: usize = 120;
pub const STORE_WORDS: usize = 300;
pub const STORE_TOUCHES_PER_KEY: usize = 60;
pub const STORE_TYPOS: usize = 60;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TouchPoint {
    pub x: i32,
    pub y: i32,
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct KeyPair {
    pub typed: String,
    pub intended: String,
}

impl Ord for KeyPair {
    fn cmp(&self, other: &Self) -> Ordering {
        cmp_utf16(&self.typed, &other.typed).then_with(|| cmp_utf16(&self.intended, &other.intended))
    }
}

impl PartialOrd for KeyPair {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct DeviceKey {
    pub name: String,
    pub device_id: String,
}

impl Ord for DeviceKey {
    fn cmp(&self, other: &Self) -> Ordering {
        cmp_utf16(&self.name, &other.name)
            .then_with(|| cmp_utf16(&self.device_id, &other.device_id))
    }
}

impl PartialOrd for DeviceKey {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct DeviceTypingStats {
    pub committed: i32,
    pub keystrokes: i32,
    pub typing_ms: i64,
    pub deletes: i32,
    pub commits: i32,
    pub device_id: String,
}

impl DeviceTypingStats {
    pub fn is_empty(&self) -> bool {
        self.committed <= 0
            && self.keystrokes <= 0
            && self.typing_ms <= 0
            && self.deletes <= 0
            && self.commits <= 0
    }

    pub fn canonical(&self) -> DeviceTypingStats {
        DeviceTypingStats {
            committed: self.committed.max(0),
            keystrokes: self.keystrokes.max(0),
            typing_ms: self.typing_ms.max(0),
            deletes: self.deletes.max(0),
            commits: self.commits.max(0),
            device_id: paths::sanitize_device_id(&self.device_id),
        }
    }

    pub fn plus(&self, other: &DeviceTypingStats) -> DeviceTypingStats {
        let other_id = paths::sanitize_device_id(&other.device_id);
        let device_id = if !other_id.is_empty() {
            other_id
        } else {
            paths::sanitize_device_id(&self.device_id)
        };
        DeviceTypingStats {
            committed: self.committed + other.committed,
            keystrokes: self.keystrokes + other.keystrokes,
            typing_ms: self.typing_ms + other.typing_ms,
            deletes: self.deletes + other.deletes,
            commits: self.commits + other.commits,
            device_id,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct TypingStats {
    pub date: String,
    pub committed: i32,
    pub keystrokes: i32,
    pub typing_ms: i64,
    pub key_counts: BTreeMap<Utf16Key, i32>,
    pub word_counts: BTreeMap<Utf16Key, i32>,
    pub deletes: i32,
    pub commits: i32,
    pub touches: BTreeMap<Utf16Key, Vec<TouchPoint>>,
    pub typos: BTreeMap<KeyPair, i32>,
    pub devices: BTreeMap<DeviceKey, DeviceTypingStats>,
}

/// Wrapper so BTreeMap orders strings by UTF-16 code units (matching Kotlin `toSortedMap()`).
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct Utf16Key(pub String);

impl Ord for Utf16Key {
    fn cmp(&self, other: &Self) -> Ordering {
        cmp_utf16(&self.0, &other.0)
    }
}

impl PartialOrd for Utf16Key {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl TypingStats {
    pub fn is_blank_for_sync(&self) -> bool {
        self.committed == 0
            && self.keystrokes == 0
            && self.typing_ms == 0
            && self.deletes == 0
            && self.commits == 0
            && self.key_counts.is_empty()
            && self.word_counts.is_empty()
            && self.touches.is_empty()
            && self.typos.is_empty()
            && self.devices.is_empty()
    }

    pub fn trimmed(&self) -> TypingStats {
        let devices = normalize_device_map(&self.devices);
        TypingStats {
            date: self.date.clone(),
            committed: self.committed,
            keystrokes: self.keystrokes,
            typing_ms: self.typing_ms,
            key_counts: top_counts_str(&self.key_counts, STORE_KEYS),
            word_counts: top_counts_str(&self.word_counts, STORE_WORDS),
            deletes: self.deletes,
            commits: self.commits,
            touches: self
                .touches
                .iter()
                .filter_map(|(k, pts)| {
                    if pts.is_empty() {
                        None
                    } else {
                        let start = pts.len().saturating_sub(STORE_TOUCHES_PER_KEY);
                        Some((k.clone(), pts[start..].to_vec()))
                    }
                })
                .collect(),
            typos: top_counts_typos(&self.typos, STORE_TYPOS),
            devices,
        }
    }

    pub fn canonical(&self) -> TypingStats {
        let t = self.trimmed();
        TypingStats {
            date: t.date,
            committed: t.committed,
            keystrokes: t.keystrokes,
            typing_ms: t.typing_ms,
            key_counts: t.key_counts.into_iter().filter(|(_, v)| *v > 0).collect(),
            word_counts: t.word_counts.into_iter().filter(|(_, v)| *v > 0).collect(),
            deletes: t.deletes,
            commits: t.commits,
            touches: t
                .touches
                .into_iter()
                .filter(|(_, v)| !v.is_empty())
                .collect(),
            typos: t.typos.into_iter().filter(|(_, v)| *v > 0).collect(),
            devices: t
                .devices
                .into_iter()
                .filter(|(k, v)| !k.name.is_empty() && !v.is_empty())
                .collect(),
        }
    }
}

fn top_counts_str(counts: &BTreeMap<Utf16Key, i32>, limit: usize) -> BTreeMap<Utf16Key, i32> {
    if limit == 0 {
        return BTreeMap::new();
    }
    let mut vec: Vec<(&Utf16Key, i32)> = counts.iter().map(|(k, &v)| (k, v)).collect();
    vec.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(b.0)));
    vec.truncate(limit);
    vec.into_iter().map(|(k, v)| (k.clone(), v)).collect()
}

fn top_counts_typos(counts: &BTreeMap<KeyPair, i32>, limit: usize) -> BTreeMap<KeyPair, i32> {
    if limit == 0 {
        return BTreeMap::new();
    }
    let mut vec: Vec<(&KeyPair, i32)> = counts.iter().map(|(k, &v)| (k, v)).collect();
    vec.sort_by(|a, b| {
        b.1.cmp(&a.1).then_with(|| {
            let ka = format!("{}\0{}", a.0.typed, a.0.intended);
            let kb = format!("{}\0{}", b.0.typed, b.0.intended);
            cmp_utf16(&ka, &kb)
        })
    });
    vec.truncate(limit);
    vec.into_iter().map(|(k, v)| (k.clone(), v)).collect()
}

pub fn is_valid_date(s: &str) -> bool {
    let b = s.as_bytes();
    b.len() == 10
        && b[0..4].iter().all(|c| c.is_ascii_digit())
        && b[4] == b'-'
        && b[5..7].iter().all(|c| c.is_ascii_digit())
        && b[7] == b'-'
        && b[8..10].iter().all(|c| c.is_ascii_digit())
}

pub fn is_valid_month(s: &str) -> bool {
    let b = s.as_bytes();
    b.len() == 7
        && b[0..4].iter().all(|c| c.is_ascii_digit())
        && b[4] == b'-'
        && b[5..7].iter().all(|c| c.is_ascii_digit())
}

pub fn canonical_stats(days: &[TypingStats]) -> Vec<TypingStats> {
    let mut map: BTreeMap<String, TypingStats> = BTreeMap::new();
    for day in days {
        if !is_valid_date(&day.date) || day.is_blank_for_sync() {
            continue;
        }
        map.entry(day.date.clone())
            .or_insert_with(|| day.canonical());
    }
    map.into_values().collect()
}

pub fn parse_day(date: &str, text: &str) -> TypingStats {
    let mut committed = 0i32;
    let mut keystrokes = 0i32;
    let mut typing_ms = 0i64;
    let mut deletes = 0i32;
    let mut commits = 0i32;
    let mut key_counts = BTreeMap::new();
    let mut word_counts = BTreeMap::new();
    let mut touches = BTreeMap::new();
    let mut typos = BTreeMap::new();
    let mut devices = BTreeMap::new();

    for line in text.lines() {
        if line.trim().is_empty() {
            continue;
        }
        let fields: Vec<&str> = line.split('\t').collect();
        match fields.first().copied().unwrap_or("") {
            "committed" => {
                if let Some(v) = fields.get(1).and_then(|s| s.parse::<i32>().ok()) {
                    committed = v;
                }
            }
            "keystrokes" => {
                if let Some(v) = fields.get(1).and_then(|s| s.parse::<i32>().ok()) {
                    keystrokes = v;
                }
            }
            "typingMs" => {
                if let Some(v) = fields.get(1).and_then(|s| s.parse::<i64>().ok()) {
                    typing_ms = v;
                }
            }
            "deletes" => {
                if let Some(v) = fields.get(1).and_then(|s| s.parse::<i32>().ok()) {
                    deletes = v;
                }
            }
            "commits" => {
                if let Some(v) = fields.get(1).and_then(|s| s.parse::<i32>().ok()) {
                    commits = v;
                }
            }
            "touch" => {
                let name = fields.get(1).copied().unwrap_or("");
                let points: Vec<TouchPoint> = fields
                    .get(2)
                    .copied()
                    .unwrap_or("")
                    .split(' ')
                    .filter_map(parse_touch)
                    .collect();
                if !name.is_empty() && !points.is_empty() {
                    touches.insert(Utf16Key(name.to_string()), points);
                }
            }
            "typo" => {
                let typed = fields.get(1).copied().unwrap_or("");
                let intended = fields.get(2).copied().unwrap_or("");
                let count = fields
                    .get(3)
                    .and_then(|s| s.parse::<i32>().ok())
                    .unwrap_or(0);
                if !typed.is_empty() && !intended.is_empty() && count > 0 {
                    typos.insert(
                        KeyPair {
                            typed: typed.to_string(),
                            intended: intended.to_string(),
                        },
                        count,
                    );
                }
            }
            "key" => {
                let name = fields.get(1).copied().unwrap_or("");
                let count = fields
                    .get(2)
                    .and_then(|s| s.parse::<i32>().ok())
                    .unwrap_or(0);
                if !name.is_empty() && count > 0 {
                    key_counts.insert(Utf16Key(name.to_string()), count);
                }
            }
            "word" => {
                let word = fields.get(1).copied().unwrap_or("");
                let count = fields
                    .get(2)
                    .and_then(|s| s.parse::<i32>().ok())
                    .unwrap_or(0);
                if !word.is_empty() && count > 0 {
                    word_counts.insert(Utf16Key(word.to_string()), count);
                }
            }
            "device" => {
                let name = paths::sanitize_device_name(fields.get(1).copied().unwrap_or(""));
                let dev_stats = DeviceTypingStats {
                    committed: fields.get(2).and_then(|s| s.parse::<i32>().ok()).unwrap_or(0),
                    keystrokes: fields.get(3).and_then(|s| s.parse::<i32>().ok()).unwrap_or(0),
                    typing_ms: fields.get(4).and_then(|s| s.parse::<i64>().ok()).unwrap_or(0),
                    deletes: fields.get(5).and_then(|s| s.parse::<i32>().ok()).unwrap_or(0),
                    commits: fields.get(6).and_then(|s| s.parse::<i32>().ok()).unwrap_or(0),
                    device_id: paths::sanitize_device_id(fields.get(7).copied().unwrap_or("")),
                }
                .canonical();
                if !name.is_empty() && !dev_stats.is_empty() {
                    let key = DeviceKey {
                        name,
                        device_id: dev_stats.device_id.clone(),
                    };
                    devices
                        .entry(key)
                        .and_modify(|cur: &mut DeviceTypingStats| *cur = cur.plus(&dev_stats))
                        .or_insert(dev_stats);
                }
            }
            _ => {}
        }
    }

    TypingStats {
        date: date.to_string(),
        committed,
        keystrokes,
        typing_ms,
        key_counts,
        word_counts,
        deletes,
        commits,
        touches,
        typos,
        devices,
    }
}

fn parse_touch(text: &str) -> Option<TouchPoint> {
    let (xs, ys) = text.split_once(',')?;
    if xs.is_empty() {
        return None;
    }
    let x = xs.parse::<i32>().ok()?;
    let y = ys.parse::<i32>().ok()?;
    if (0..=TOUCH_SCALE).contains(&x) && (0..=TOUCH_SCALE).contains(&y) {
        Some(TouchPoint { x, y })
    } else {
        None
    }
}

pub fn format_day(stats: &TypingStats) -> String {
    let c = stats.canonical();
    let mut out = String::new();
    out.push_str(&format!("committed\t{}\n", c.committed));
    out.push_str(&format!("keystrokes\t{}\n", c.keystrokes));
    out.push_str(&format!("typingMs\t{}\n", c.typing_ms));
    out.push_str(&format!("deletes\t{}\n", c.deletes));
    out.push_str(&format!("commits\t{}\n", c.commits));
    for (name, count) in &c.key_counts {
        out.push_str(&format!("key\t{}\t{}\n", name.0.replace('\t', " "), count));
    }
    for (word, count) in &c.word_counts {
        out.push_str(&format!("word\t{}\t{}\n", word.0.replace('\t', " "), count));
    }
    for (name, pts) in &c.touches {
        if pts.is_empty() {
            continue;
        }
        out.push_str("touch\t");
        out.push_str(&name.0.replace('\t', " "));
        out.push('\t');
        for (i, p) in pts.iter().enumerate() {
            if i > 0 {
                out.push(' ');
            }
            out.push_str(&format!("{},{}", p.x, p.y));
        }
        out.push('\n');
    }
    for (pair, count) in &c.typos {
        out.push_str(&format!(
            "typo\t{}\t{}\t{}\n",
            pair.typed.replace('\t', " "),
            pair.intended.replace('\t', " "),
            count
        ));
    }
    for (device, d) in &c.devices {
        let clean = paths::sanitize_device_name(&device.name);
        if clean.is_empty() || d.is_empty() {
            continue;
        }
        let clean_id = {
            let s = paths::sanitize_device_id(&d.device_id);
            if !s.is_empty() {
                s
            } else {
                paths::sanitize_device_id(&device.device_id)
            }
        };
        if clean_id.is_empty() {
            out.push_str(&format!(
                "device\t{}\t{}\t{}\t{}\t{}\t{}\n",
                clean, d.committed, d.keystrokes, d.typing_ms, d.deletes, d.commits
            ));
        } else {
            out.push_str(&format!(
                "device\t{}\t{}\t{}\t{}\t{}\t{}\t{}\n",
                clean, d.committed, d.keystrokes, d.typing_ms, d.deletes, d.commits, clean_id
            ));
        }
    }
    out
}

pub fn write_days_to<W: Write>(writer: &mut W, days: &[TypingStats]) -> io::Result<()> {
    let mut sorted: Vec<TypingStats> = days
        .iter()
        .filter(|d| is_valid_date(&d.date) && !d.is_blank_for_sync())
        .map(|d| d.canonical())
        .collect();
    sorted.sort_by(|a, b| cmp_utf16(&a.date, &b.date));
    for day in &sorted {
        writeln!(writer, "date\t{}", day.date)?;
        writer.write_all(format_day(day).as_bytes())?;
    }
    Ok(())
}

pub fn read_days(text: &str) -> Vec<TypingStats> {
    let mut map: BTreeMap<String, TypingStats> = BTreeMap::new();
    let mut current_date: Option<String> = None;
    let mut buffer = String::new();

    let flush = |date_opt: &Option<String>, buf: &str, map: &mut BTreeMap<String, TypingStats>| {
        let Some(date) = date_opt.as_ref() else {
            return;
        };
        if !is_valid_date(date) {
            return;
        }
        let parsed = parse_day(date, buf);
        if !parsed.is_blank_for_sync() {
            map.entry(date.clone())
                .or_insert_with(|| parsed.canonical());
        }
    };

    for line in text.lines() {
        if let Some(rest) = line.strip_prefix("date\t") {
            flush(&current_date, &buffer, &mut map);
            current_date = Some(rest.trim().to_string());
            buffer.clear();
        } else if current_date.is_some() {
            buffer.push_str(line);
            buffer.push('\n');
        }
    }
    flush(&current_date, &buffer, &mut map);
    map.into_values().collect()
}

pub fn merge_day(
    base: Option<&TypingStats>,
    local: Option<&TypingStats>,
    remote: Option<&TypingStats>,
    unknown_base: bool,
) -> Option<TypingStats> {
    merge_day_with_preferred_names(base, local, remote, unknown_base, None)
}

fn merge_day_with_preferred_names(
    base: Option<&TypingStats>,
    local: Option<&TypingStats>,
    remote: Option<&TypingStats>,
    unknown_base: bool,
    preferred_names: Option<&HashMap<String, String>>,
) -> Option<TypingStats> {
    let b = if unknown_base {
        None
    } else {
        base.filter(|s| !s.is_blank_for_sync())
            .map(|s| s.canonical())
    };
    let l = local
        .filter(|s| !s.is_blank_for_sync())
        .map(|s| s.canonical());
    let r = remote
        .filter(|s| !s.is_blank_for_sync())
        .map(|s| s.canonical());

    if l == r {
        return l;
    }
    if l == b {
        return r;
    }
    if r == b {
        return l;
    }
    match (l, r) {
        (None, None) => None,
        (None, Some(re)) => Some(re),
        (Some(le), None) => Some(le),
        (Some(le), Some(re)) => {
            if unknown_base {
                return max_day(&le, &re, preferred_names);
            }
            let date = if !le.date.is_empty() {
                le.date.clone()
            } else if !re.date.is_empty() {
                re.date.clone()
            } else {
                b.as_ref().map(|x| x.date.clone()).unwrap_or_default()
            };
            let empty_str_map = BTreeMap::new();
            let empty_touch_map = BTreeMap::new();
            let empty_typo_map = BTreeMap::new();
            let empty_dev_map = BTreeMap::new();
            let merged = TypingStats {
                date,
                committed: merge_int(b.as_ref().map(|x| x.committed), le.committed, re.committed),
                keystrokes: merge_int(
                    b.as_ref().map(|x| x.keystrokes),
                    le.keystrokes,
                    re.keystrokes,
                ),
                typing_ms: merge_long(b.as_ref().map(|x| x.typing_ms), le.typing_ms, re.typing_ms),
                key_counts: merge_count_map(
                    b.as_ref().map(|x| &x.key_counts).unwrap_or(&empty_str_map),
                    &le.key_counts,
                    &re.key_counts,
                ),
                word_counts: merge_count_map(
                    b.as_ref().map(|x| &x.word_counts).unwrap_or(&empty_str_map),
                    &le.word_counts,
                    &re.word_counts,
                ),
                deletes: merge_int(b.as_ref().map(|x| x.deletes), le.deletes, re.deletes),
                commits: merge_int(b.as_ref().map(|x| x.commits), le.commits, re.commits),
                touches: merge_touch_map(
                    b.as_ref().map(|x| &x.touches).unwrap_or(&empty_touch_map),
                    &le.touches,
                    &re.touches,
                ),
                typos: merge_count_map(
                    b.as_ref().map(|x| &x.typos).unwrap_or(&empty_typo_map),
                    &le.typos,
                    &re.typos,
                ),
                devices: merge_device_map(
                    b.as_ref().map(|x| &x.devices).unwrap_or(&empty_dev_map),
                    &le.devices,
                    &re.devices,
                    preferred_names,
                ),
            }
            .canonical();
            if merged.is_blank_for_sync() {
                None
            } else {
                Some(merged)
            }
        }
    }
}

fn collect_latest_names_by_id(
    dates: &[&str],
    l_map: &HashMap<&str, &TypingStats>,
    r_map: &HashMap<&str, &TypingStats>,
) -> HashMap<String, String> {
    let mut latest: HashMap<String, String> = HashMap::new();
    for &date in dates {
        let mut l_by_id: HashMap<String, (String, i32)> = HashMap::new();
        if let Some(day) = l_map.get(date) {
            for (k, raw) in &day.devices {
                let clean = paths::sanitize_device_name(&k.name);
                let id = {
                    let s = paths::sanitize_device_id(&raw.device_id);
                    if !s.is_empty() {
                        s
                    } else {
                        paths::sanitize_device_id(&k.device_id)
                    }
                };
                if !clean.is_empty() && !id.is_empty() && !raw.is_empty() {
                    l_by_id
                        .entry(id)
                        .and_modify(|(n, c)| {
                            if raw.committed >= *c {
                                *n = clean.clone();
                                *c = raw.committed;
                            }
                        })
                        .or_insert((clean, raw.committed));
                }
            }
        }
        let mut r_by_id: HashMap<String, (String, i32)> = HashMap::new();
        if let Some(day) = r_map.get(date) {
            for (k, raw) in &day.devices {
                let clean = paths::sanitize_device_name(&k.name);
                let id = {
                    let s = paths::sanitize_device_id(&raw.device_id);
                    if !s.is_empty() {
                        s
                    } else {
                        paths::sanitize_device_id(&k.device_id)
                    }
                };
                if !clean.is_empty() && !id.is_empty() && !raw.is_empty() {
                    r_by_id
                        .entry(id)
                        .and_modify(|(n, c)| {
                            if raw.committed >= *c {
                                *n = clean.clone();
                                *c = raw.committed;
                            }
                        })
                        .or_insert((clean, raw.committed));
                }
            }
        }
        let mut ids: Vec<&String> = l_by_id.keys().chain(r_by_id.keys()).collect();
        ids.sort();
        ids.dedup();
        for id in ids {
            match (l_by_id.get(id), r_by_id.get(id)) {
                (Some((ln, _)), None) => {
                    latest.insert(id.clone(), ln.clone());
                }
                (None, Some((rn, _))) => {
                    latest.insert(id.clone(), rn.clone());
                }
                (Some((ln, lc)), Some((rn, rc))) => {
                    if ln == rn {
                        latest.insert(id.clone(), ln.clone());
                    } else if rc > lc {
                        latest.insert(id.clone(), rn.clone());
                    } else if lc > rc {
                        latest.insert(id.clone(), ln.clone());
                    }
                }
                (None, None) => {}
            }
        }
    }
    latest
}

pub fn merge_month(
    base: &[TypingStats],
    local: &[TypingStats],
    remote: &[TypingStats],
    unknown_base: bool,
) -> Vec<TypingStats> {
    let b_map: HashMap<&str, &TypingStats> = base.iter().map(|d| (d.date.as_str(), d)).collect();
    let l_map: HashMap<&str, &TypingStats> = local.iter().map(|d| (d.date.as_str(), d)).collect();
    let r_map: HashMap<&str, &TypingStats> = remote.iter().map(|d| (d.date.as_str(), d)).collect();

    let mut dates: Vec<&str> = Vec::new();
    let mut seen: HashSet<&str> = HashSet::new();
    for map in [&b_map, &l_map, &r_map] {
        for &d in map.keys() {
            if seen.insert(d) {
                dates.push(d);
            }
        }
    }
    dates.sort_by(|a, b| cmp_utf16(a, b));
    let preferred_names = collect_latest_names_by_id(&dates, &l_map, &r_map);
    let mut merged = Vec::with_capacity(dates.len());
    for date in dates {
        if let Some(day) = merge_day_with_preferred_names(
            b_map.get(date).copied(),
            l_map.get(date).copied(),
            r_map.get(date).copied(),
            unknown_base,
            Some(&preferred_names),
        ) {
            merged.push(day);
        }
    }
    merged
}

fn max_day(
    l: &TypingStats,
    r: &TypingStats,
    preferred_names: Option<&HashMap<String, String>>,
) -> Option<TypingStats> {
    let date = if !l.date.is_empty() {
        l.date.clone()
    } else {
        r.date.clone()
    };
    let merged = TypingStats {
        date,
        committed: l.committed.max(r.committed),
        keystrokes: l.keystrokes.max(r.keystrokes),
        typing_ms: l.typing_ms.max(r.typing_ms),
        key_counts: max_count_map(&l.key_counts, &r.key_counts),
        word_counts: max_count_map(&l.word_counts, &r.word_counts),
        deletes: l.deletes.max(r.deletes),
        commits: l.commits.max(r.commits),
        touches: max_touch_map(&l.touches, &r.touches),
        typos: max_count_map(&l.typos, &r.typos),
        devices: max_device_map(&l.devices, &r.devices, preferred_names),
    }
    .canonical();
    if merged.is_blank_for_sync() {
        None
    } else {
        Some(merged)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct NamedDevice {
    name: String,
    stats: DeviceTypingStats,
}

fn normalize_device_map(
    source: &BTreeMap<DeviceKey, DeviceTypingStats>,
) -> BTreeMap<DeviceKey, DeviceTypingStats> {
    if source.is_empty() {
        return BTreeMap::new();
    }
    let mut by_identity: BTreeMap<Utf16Key, NamedDevice> = BTreeMap::new();
    for (raw_key, raw_stats) in source {
        let clean = paths::sanitize_device_name(&raw_key.name);
        let mut c = raw_stats.canonical();
        if c.device_id.is_empty() {
            c.device_id = paths::sanitize_device_id(&raw_key.device_id);
        }
        if clean.is_empty() || c.is_empty() {
            continue;
        }
        let id_key = if !c.device_id.is_empty() {
            format!("id:{}", c.device_id)
        } else {
            format!("name:{clean}")
        };
        let entry = NamedDevice {
            name: clean,
            stats: c,
        };
        by_identity
            .entry(Utf16Key(id_key))
            .and_modify(|prev| {
                let keep_name = if prev.stats.committed > entry.stats.committed {
                    prev.name.clone()
                } else {
                    entry.name.clone()
                };
                prev.stats = prev.stats.plus(&entry.stats);
                prev.name = keep_name;
            })
            .or_insert(entry);
    }

    let mut out: BTreeMap<DeviceKey, DeviceTypingStats> = BTreeMap::new();
    for dev in by_identity.into_values() {
        let key = DeviceKey {
            name: dev.name,
            device_id: dev.stats.device_id.clone(),
        };
        out.entry(key)
            .and_modify(|cur| *cur = cur.plus(&dev.stats))
            .or_insert(dev.stats);
    }
    out
}

fn index_devices_by_identity(
    maps: &[&BTreeMap<DeviceKey, DeviceTypingStats>],
) -> Vec<BTreeMap<Utf16Key, NamedDevice>> {
    // Only map empty-ID legacy entries to a device_id when that name maps to ONE unambiguous device_id.
    let mut ids_by_name: HashMap<String, HashSet<String>> = HashMap::new();
    for m in maps {
        for (raw_key, raw) in *m {
            let clean = paths::sanitize_device_name(&raw_key.name);
            let id = {
                let s = paths::sanitize_device_id(&raw.device_id);
                if !s.is_empty() {
                    s
                } else {
                    paths::sanitize_device_id(&raw_key.device_id)
                }
            };
            if !clean.is_empty() && !id.is_empty() && !raw.is_empty() {
                ids_by_name.entry(clean).or_default().insert(id);
            }
        }
    }
    let name_to_id: HashMap<String, String> = ids_by_name
        .into_iter()
        .filter_map(|(name, ids)| {
            if ids.len() == 1 {
                ids.into_iter().next().map(|id| (name, id))
            } else {
                None
            }
        })
        .collect();

    maps.iter()
        .map(|m| {
            let mut out: BTreeMap<Utf16Key, NamedDevice> = BTreeMap::new();
            for (raw_key, raw) in *m {
                let clean = paths::sanitize_device_name(&raw_key.name);
                let mut c = raw.canonical();
                if c.device_id.is_empty() {
                    c.device_id = paths::sanitize_device_id(&raw_key.device_id);
                }
                if clean.is_empty() || c.is_empty() {
                    continue;
                }
                if c.device_id.is_empty() {
                    if let Some(mapped) = name_to_id.get(&clean) {
                        c.device_id = mapped.clone();
                    }
                }
                let key = if !c.device_id.is_empty() {
                    format!("id:{}", c.device_id)
                } else {
                    format!("name:{clean}")
                };
                let entry = NamedDevice {
                    name: clean,
                    stats: c,
                };
                out.entry(Utf16Key(key))
                    .and_modify(|prev| {
                        let keep_name = if prev.stats.committed > entry.stats.committed {
                            prev.name.clone()
                        } else {
                            entry.name.clone()
                        };
                        prev.stats = prev.stats.plus(&entry.stats);
                        prev.name = keep_name;
                    })
                    .or_insert(entry);
            }
            out
        })
        .collect()
}

fn device_counter_sig(s: &DeviceTypingStats) -> (i32, i32, i64, i32, i32) {
    (s.committed, s.keystrokes, s.typing_ms, s.deletes, s.commits)
}

fn find_upgraded_legacy_duplicates(
    with_id_side: &BTreeMap<Utf16Key, NamedDevice>,
    legacy_side: &BTreeMap<Utf16Key, NamedDevice>,
) -> HashSet<Utf16Key> {
    let mut id_by_sig: HashMap<(i32, i32, i64, i32, i32), usize> = HashMap::new();
    for (k, v) in with_id_side {
        if k.0.starts_with("id:") && !legacy_side.contains_key(k) && v.stats.committed > 0 {
            *id_by_sig.entry(device_counter_sig(&v.stats)).or_insert(0) += 1;
        }
    }
    let mut legacy_by_sig: HashMap<(i32, i32, i64, i32, i32), Vec<Utf16Key>> = HashMap::new();
    for (k, v) in legacy_side {
        if k.0.starts_with("name:") && !with_id_side.contains_key(k) && v.stats.committed > 0 {
            legacy_by_sig
                .entry(device_counter_sig(&v.stats))
                .or_default()
                .push(k.clone());
        }
    }
    let mut skip = HashSet::new();
    for (sig, keys) in legacy_by_sig {
        if keys.len() == 1 && id_by_sig.get(&sig).copied() == Some(1) {
            skip.insert(keys.into_iter().next().unwrap());
        }
    }
    skip
}

fn max_device_map(
    local: &BTreeMap<DeviceKey, DeviceTypingStats>,
    remote: &BTreeMap<DeviceKey, DeviceTypingStats>,
    preferred_names: Option<&HashMap<String, String>>,
) -> BTreeMap<DeviceKey, DeviceTypingStats> {
    if remote.is_empty() {
        return normalize_device_map(local);
    }
    if local.is_empty() {
        return normalize_device_map(remote);
    }
    let indexed = index_devices_by_identity(&[local, remote]);
    let l_idx = &indexed[0];
    let r_idx = &indexed[1];
    let skip_remote_legacy = find_upgraded_legacy_duplicates(l_idx, r_idx);
    let skip_local_legacy = find_upgraded_legacy_duplicates(r_idx, l_idx);

    let mut keys: Vec<&Utf16Key> = l_idx.keys().chain(r_idx.keys()).collect();
    keys.sort();
    keys.dedup();
    let mut out = BTreeMap::new();
    for k in keys {
        let l = if skip_local_legacy.contains(k) {
            None
        } else {
            l_idx.get(k)
        };
        let r = if skip_remote_legacy.contains(k) {
            None
        } else {
            r_idx.get(k)
        };
        let chosen = match (l, r) {
            (None, None) => None,
            (Some(lv), None) => Some(lv.clone()),
            (None, Some(rv)) => Some(rv.clone()),
            (Some(lv), Some(rv)) => {
                let device_id = if !lv.stats.device_id.is_empty() {
                    lv.stats.device_id.clone()
                } else {
                    rv.stats.device_id.clone()
                };
                let name = if lv.name == rv.name {
                    lv.name.clone()
                } else if rv.stats.committed > lv.stats.committed {
                    rv.name.clone()
                } else if lv.stats.committed > rv.stats.committed {
                    lv.name.clone()
                } else if let Some(pref) = preferred_names.and_then(|m| m.get(&device_id)) {
                    if pref == &rv.name {
                        rv.name.clone()
                    } else if pref == &lv.name {
                        lv.name.clone()
                    } else {
                        lv.name.clone()
                    }
                } else {
                    lv.name.clone()
                };
                Some(NamedDevice {
                    name,
                    stats: DeviceTypingStats {
                        committed: lv.stats.committed.max(rv.stats.committed),
                        keystrokes: lv.stats.keystrokes.max(rv.stats.keystrokes),
                        typing_ms: lv.stats.typing_ms.max(rv.stats.typing_ms),
                        deletes: lv.stats.deletes.max(rv.stats.deletes),
                        commits: lv.stats.commits.max(rv.stats.commits),
                        device_id,
                    }
                    .canonical(),
                })
            }
        };
        if let Some(dev) = chosen {
            if !dev.stats.is_empty() {
                let key = DeviceKey {
                    name: dev.name,
                    device_id: dev.stats.device_id.clone(),
                };
                out.entry(key)
                    .and_modify(|cur: &mut DeviceTypingStats| *cur = cur.plus(&dev.stats))
                    .or_insert(dev.stats);
            }
        }
    }
    normalize_device_map(&out)
}

fn merge_device_map(
    base: &BTreeMap<DeviceKey, DeviceTypingStats>,
    local: &BTreeMap<DeviceKey, DeviceTypingStats>,
    remote: &BTreeMap<DeviceKey, DeviceTypingStats>,
    preferred_names: Option<&HashMap<String, String>>,
) -> BTreeMap<DeviceKey, DeviceTypingStats> {
    let indexed = index_devices_by_identity(&[base, local, remote]);
    let b_idx = &indexed[0];
    let l_idx = &indexed[1];
    let r_idx = &indexed[2];
    let mut keys: Vec<&Utf16Key> = b_idx
        .keys()
        .chain(l_idx.keys())
        .chain(r_idx.keys())
        .collect();
    keys.sort();
    keys.dedup();
    let mut out = BTreeMap::new();
    for k in keys {
        let b = b_idx.get(k);
        let l = l_idx.get(k);
        let r = r_idx.get(k);
        let chosen = match (b, l, r) {
            (_, None, None) => None,
            (_, Some(lv), Some(rv)) if lv == rv => Some(lv.clone()),
            (Some(bv), Some(lv), r_opt) if lv == bv => r_opt.cloned(),
            (Some(bv), l_opt, Some(rv)) if rv == bv => l_opt.cloned(),
            (_, None, Some(rv)) => Some(rv.clone()),
            (_, Some(lv), None) => Some(lv.clone()),
            (b_opt, Some(lv), Some(rv)) => {
                let device_id = if !lv.stats.device_id.is_empty() {
                    lv.stats.device_id.clone()
                } else if !rv.stats.device_id.is_empty() {
                    rv.stats.device_id.clone()
                } else {
                    b_opt
                        .map(|x| x.stats.device_id.clone())
                        .unwrap_or_default()
                };
                let name = if lv.name == rv.name {
                    lv.name.clone()
                } else if let Some(bv) = b_opt {
                    if lv.name != bv.name && rv.name == bv.name {
                        lv.name.clone()
                    } else if rv.name != bv.name && lv.name == bv.name {
                        rv.name.clone()
                    } else if rv.stats.committed > lv.stats.committed {
                        rv.name.clone()
                    } else if lv.stats.committed > rv.stats.committed {
                        lv.name.clone()
                    } else if let Some(pref) = preferred_names.and_then(|m| m.get(&device_id)) {
                        if pref == &rv.name {
                            rv.name.clone()
                        } else {
                            lv.name.clone()
                        }
                    } else {
                        lv.name.clone()
                    }
                } else if rv.stats.committed > lv.stats.committed {
                    rv.name.clone()
                } else if lv.stats.committed > rv.stats.committed {
                    lv.name.clone()
                } else if let Some(pref) = preferred_names.and_then(|m| m.get(&device_id)) {
                    if pref == &rv.name {
                        rv.name.clone()
                    } else {
                        lv.name.clone()
                    }
                } else {
                    lv.name.clone()
                };
                Some(NamedDevice {
                    name,
                    stats: DeviceTypingStats {
                        committed: merge_int(
                            b_opt.map(|x| x.stats.committed),
                            lv.stats.committed,
                            rv.stats.committed,
                        ),
                        keystrokes: merge_int(
                            b_opt.map(|x| x.stats.keystrokes),
                            lv.stats.keystrokes,
                            rv.stats.keystrokes,
                        ),
                        typing_ms: merge_long(
                            b_opt.map(|x| x.stats.typing_ms),
                            lv.stats.typing_ms,
                            rv.stats.typing_ms,
                        ),
                        deletes: merge_int(
                            b_opt.map(|x| x.stats.deletes),
                            lv.stats.deletes,
                            rv.stats.deletes,
                        ),
                        commits: merge_int(
                            b_opt.map(|x| x.stats.commits),
                            lv.stats.commits,
                            rv.stats.commits,
                        ),
                        device_id,
                    }
                    .canonical(),
                })
            }
        };
        if let Some(dev) = chosen {
            if !dev.stats.is_empty() {
                let key = DeviceKey {
                    name: dev.name,
                    device_id: dev.stats.device_id.clone(),
                };
                out.entry(key)
                    .and_modify(|cur: &mut DeviceTypingStats| *cur = cur.plus(&dev.stats))
                    .or_insert(dev.stats);
            }
        }
    }
    normalize_device_map(&out)
}

fn max_count_map<K: Ord + Clone>(
    local: &BTreeMap<K, i32>,
    remote: &BTreeMap<K, i32>,
) -> BTreeMap<K, i32> {
    let mut out = local.clone();
    for (k, &v) in remote {
        out.entry(k.clone())
            .and_modify(|cur| {
                if v > *cur {
                    *cur = v;
                }
            })
            .or_insert(v);
    }
    out
}

fn max_touch_map(
    local: &BTreeMap<Utf16Key, Vec<TouchPoint>>,
    remote: &BTreeMap<Utf16Key, Vec<TouchPoint>>,
) -> BTreeMap<Utf16Key, Vec<TouchPoint>> {
    let mut out = local.clone();
    for (k, pts) in remote {
        match out.get(k) {
            Some(cur) if cur.len() >= pts.len() => {}
            _ => {
                out.insert(k.clone(), pts.clone());
            }
        }
    }
    out
}

fn merge_int(base: Option<i32>, local: i32, remote: i32) -> i32 {
    match base {
        None => ((local as i64) + (remote as i64)).clamp(0, i32::MAX as i64) as i32,
        Some(b) => {
            if local == remote {
                local
            } else if local == b {
                remote
            } else if remote == b {
                local
            } else {
                let total = (b as i64) + ((local - b).max(0) as i64) + ((remote - b).max(0) as i64);
                total.clamp(0, i32::MAX as i64) as i32
            }
        }
    }
}

fn merge_long(base: Option<i64>, local: i64, remote: i64) -> i64 {
    match base {
        None => local.saturating_add(remote).max(0),
        Some(b) => {
            if local == remote {
                local
            } else if local == b {
                remote
            } else if remote == b {
                local
            } else {
                b.saturating_add((local - b).max(0))
                    .saturating_add((remote - b).max(0))
                    .max(0)
            }
        }
    }
}

fn merge_count_map<K: Ord + Clone>(
    base: &BTreeMap<K, i32>,
    local: &BTreeMap<K, i32>,
    remote: &BTreeMap<K, i32>,
) -> BTreeMap<K, i32> {
    let mut keys: Vec<&K> = Vec::new();
    for k in base.keys().chain(local.keys()).chain(remote.keys()) {
        keys.push(k);
    }
    keys.sort();
    keys.dedup();
    let mut out = BTreeMap::new();
    for k in keys {
        let b = base.get(k).copied();
        let l = local.get(k).copied();
        let r = remote.get(k).copied();
        let count = match (b, l, r) {
            (_, None, None) => None,
            (None, Some(lv), Some(rv)) => {
                Some(((lv as i64) + (rv as i64)).clamp(1, i32::MAX as i64) as i32)
            }
            (_, Some(lv), Some(rv)) if lv == rv => Some(lv),
            (Some(bv), Some(lv), r_opt) if lv == bv => r_opt,
            (Some(bv), l_opt, Some(rv)) if rv == bv => l_opt,
            (_, None, Some(rv)) => Some(rv),
            (_, Some(lv), None) => Some(lv),
            (Some(bv), Some(lv), Some(rv)) => Some(
                ((bv as i64) + ((lv - bv).max(0) as i64) + ((rv - bv).max(0) as i64))
                    .clamp(1, i32::MAX as i64) as i32,
            ),
        };
        if let Some(c) = count {
            if c > 0 {
                out.insert(k.clone(), c);
            }
        }
    }
    out
}

fn merge_touch_map(
    base: &BTreeMap<Utf16Key, Vec<TouchPoint>>,
    local: &BTreeMap<Utf16Key, Vec<TouchPoint>>,
    remote: &BTreeMap<Utf16Key, Vec<TouchPoint>>,
) -> BTreeMap<Utf16Key, Vec<TouchPoint>> {
    let mut keys: Vec<&Utf16Key> = base
        .keys()
        .chain(local.keys())
        .chain(remote.keys())
        .collect();
    keys.sort();
    keys.dedup();
    let mut out = BTreeMap::new();
    for k in keys {
        let b = base.get(k).map(|v| v.as_slice()).unwrap_or(&[]);
        let l = local.get(k).map(|v| v.as_slice()).unwrap_or(&[]);
        let r = remote.get(k).map(|v| v.as_slice()).unwrap_or(&[]);
        let pts: Vec<TouchPoint> = if l == r {
            l.to_vec()
        } else if l == b {
            r.to_vec()
        } else if r == b {
            l.to_vec()
        } else if !b.is_empty() && r.len() >= b.len() && &r[..b.len()] == b {
            let mut combined = l.to_vec();
            combined.extend_from_slice(&r[b.len()..]);
            take_last(combined, STORE_TOUCHES_PER_KEY)
        } else {
            let mut combined = l.to_vec();
            combined.extend_from_slice(r);
            take_last(combined, STORE_TOUCHES_PER_KEY)
        };
        if !pts.is_empty() {
            out.insert(k.clone(), pts);
        }
    }
    out
}

fn take_last<T>(mut v: Vec<T>, max: usize) -> Vec<T> {
    if v.len() > max {
        let drain_end = v.len() - max;
        v.drain(..drain_end);
    }
    v
}

/* ---------------- TypingStatsRepository ---------------- */

pub struct TypingStatsRepository {
    root: PathBuf,
}

impl TypingStatsRepository {
    pub fn new(root: PathBuf) -> Self {
        let _ = fs::create_dir_all(&root);
        Self { root }
    }

    fn file_of(&self, date: &str) -> PathBuf {
        self.root.join(format!("{}.txt", date))
    }

    pub fn read(&self, date: &str) -> TypingStats {
        let file = self.file_of(date);
        if !file.is_file() {
            return TypingStats {
                date: date.to_string(),
                ..Default::default()
            };
        }
        match fs::read_to_string(&file) {
            Ok(text) => parse_day(date, &text),
            Err(_) => TypingStats {
                date: date.to_string(),
                ..Default::default()
            },
        }
    }

    pub fn total_committed(&self) -> i32 {
        let mut total = 0i32;
        let Ok(entries) = fs::read_dir(&self.root) else {
            return 0;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if !path.is_file() {
                continue;
            }
            let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
                continue;
            };
            if !name.ends_with(".txt") {
                continue;
            }
            let Ok(file) = fs::File::open(&path) else {
                continue;
            };
            let mut reader = BufReader::new(file);
            let mut first = String::new();
            if reader.read_line(&mut first).is_ok() {
                if let Some(rest) = first.strip_prefix("committed\t") {
                    if let Ok(v) = rest.trim().parse::<i32>() {
                        total = total.saturating_add(v);
                    }
                }
            }
        }
        total
    }

    pub fn dates(&self) -> Vec<String> {
        let Ok(entries) = fs::read_dir(&self.root) else {
            return Vec::new();
        };
        let mut list: Vec<String> = entries
            .flatten()
            .filter_map(|e| {
                let p = e.path();
                if !p.is_file() {
                    return None;
                }
                let name = p.file_name()?.to_str()?;
                let stem = name.strip_suffix(".txt")?;
                if is_valid_date(stem) {
                    Some(stem.to_string())
                } else {
                    None
                }
            })
            .collect();
        list.sort();
        list
    }

    pub fn months(&self) -> Vec<String> {
        let mut out: Vec<String> = self
            .dates()
            .into_iter()
            .map(|d| d[0..7].to_string())
            .collect();
        out.dedup();
        out
    }

    pub fn read_month(&self, month: &str) -> Vec<TypingStats> {
        if !is_valid_month(month) {
            return Vec::new();
        }
        let prefix = format!("{}-", month);
        self.dates()
            .into_iter()
            .filter(|d| d.starts_with(&prefix))
            .map(|d| self.read(&d).canonical())
            .filter(|s| !s.is_blank_for_sync())
            .collect()
    }

    pub fn apply_month(&self, month: &str, days: &[TypingStats]) -> io::Result<()> {
        if !is_valid_month(month) {
            return Ok(());
        }
        let prefix = format!("{}-", month);
        let valid_days: Vec<TypingStats> = days
            .iter()
            .filter(|d| d.date.starts_with(&prefix) && is_valid_date(&d.date) && !d.is_blank_for_sync())
            .map(|d| d.canonical())
            .collect();
        let keep: HashSet<&str> = valid_days.iter().map(|d| d.date.as_str()).collect();
        for existing in self.dates() {
            if existing.starts_with(&prefix) && !keep.contains(existing.as_str()) {
                let _ = fs::remove_file(self.file_of(&existing));
            }
        }
        for day in &valid_days {
            paths::write_text(&self.file_of(&day.date), &format_day(day), false)?;
        }
        Ok(())
    }

    pub fn sync_own_device_name(&self, device_id: &str, device_name: &str) -> io::Result<bool> {
        let clean_id = paths::sanitize_device_id(device_id);
        let clean_name = paths::sanitize_device_name(device_name);
        if clean_id.is_empty() || clean_name.is_empty() {
            return Ok(false);
        }
        let mut any_changed = false;
        for date in self.dates() {
            let mut day = self.read(&date);
            if day.devices.is_empty() {
                continue;
            }
            let mut touched = false;
            let mut next: BTreeMap<DeviceKey, DeviceTypingStats> = BTreeMap::new();
            for (k, mut ds) in day.devices {
                let row_id = if !ds.device_id.is_empty() {
                    paths::sanitize_device_id(&ds.device_id)
                } else {
                    paths::sanitize_device_id(&k.device_id)
                };
                ds.device_id = row_id.clone();
                let next_name = if row_id == clean_id {
                    if k.name != clean_name {
                        touched = true;
                    }
                    clean_name.clone()
                } else {
                    k.name
                };
                let next_key = DeviceKey {
                    name: next_name,
                    device_id: row_id,
                };
                next.entry(next_key)
                    .and_modify(|cur| *cur = cur.plus(&ds))
                    .or_insert(ds);
            }
            if !touched {
                continue;
            }
            any_changed = true;
            day.devices = normalize_device_map(&next);
            paths::write_text(&self.file_of(&date), &format_day(&day), false)?;
        }
        Ok(any_changed)
    }

    pub fn sync_stats_manifest(&self) -> Vec<SyncStatsManifest> {
        let mut result = Vec::new();
        for month in self.months() {
            let days = self.read_month(&month);
            if days.is_empty() {
                continue;
            }
            let hash = sync_shards::stats_shard_hash(&days);
            if hash != sync_shards::EMPTY_HASH {
                result.push(SyncStatsManifest { month, hash });
            }
        }
        result
    }
}
