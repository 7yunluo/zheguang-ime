// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// 1:1 Rust port of linux/src/core/typing_stats.{h,cpp} + StatsSnapshot.

use chrono::{Datelike, Duration, Local, NaiveDate};
use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::io::{BufRead, BufReader};
use std::path::Path;

const LEVEL_TITLES: [&str; 50] = [
    "拾光", "初笔", "落笔", "成句", "成段", "成篇", "行文", "挥毫", "行云", "流水",
    "龙蛇", "倚马", "得心", "触类", "心手", "炉火", "游刃", "相忘", "妙笔", "出神",
    "珠玑", "惊风", "泉涌", "一挥", "落墨", "点画", "有神", "生云", "生风", "云烟",
    "千川", "星河", "流光", "长庚", "启明", "月华", "皎月", "天光", "星屑", "云汉",
    "银河", "折光", "凝晖", "清辉", "晢珖", "忘形", "无我", "空明", "万象", "无垠",
];

const LEVEL_CHARS: i32 = 800;
const MIN_SPEED_MS: i64 = 5000;

#[derive(Debug, Clone, Copy)]
pub struct SpeedTier {
    pub title: &'static str,
    pub next_cpm: Option<i32>,
    pub next_title: Option<&'static str>,
    pub fill_ratio: f32,
}

pub fn speed_tier_of(cpm: i32) -> SpeedTier {
    let tiers: [(i32, &str); 5] = [
        (0, "微光"),
        (20, "流萤"),
        (40, "清风"),
        (60, "疾电"),
        (90, "光速"),
    ];
    let mut idx = 0usize;
    for (i, &(min_cpm, _)) in tiers.iter().enumerate() {
        if cpm >= min_cpm {
            idx = i;
        }
    }
    let (_, title) = tiers[idx];
    let (next_cpm, next_title) = if idx + 1 < tiers.len() {
        (Some(tiers[idx + 1].0), Some(tiers[idx + 1].1))
    } else {
        (None, None)
    };
    let fill_ratio = ((cpm.max(0) as f32) / 110.0).clamp(0.0, 1.0);
    SpeedTier {
        title,
        next_cpm,
        next_title,
        fill_ratio,
    }
}

pub fn format_typing_duration(ms: i64) -> String {
    let total_secs = (ms.max(0) / 1000) as i64;
    if total_secs < 60 {
        format!("{total_secs} 秒")
    } else if total_secs < 3600 {
        let mins = total_secs / 60;
        let secs = total_secs % 60;
        if secs == 0 {
            format!("{mins} 分")
        } else {
            format!("{mins} 分 {secs} 秒")
        }
    } else {
        let hours = total_secs / 3600;
        let mins = (total_secs % 3600) / 60;
        format!("{hours} 小时 {mins} 分")
    }
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub struct KeyPair {
    pub typed: String,
    pub intended: String,
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub struct DeviceKey {
    pub name: String,
    pub device_id: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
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

    pub fn chars_per_minute(&self) -> i32 {
        if self.typing_ms < MIN_SPEED_MS || self.committed <= 0 {
            return 0;
        }
        ((self.committed as f64) * 60000.0 / (self.typing_ms as f64)).round() as i32
    }

    pub fn delete_ratio(&self) -> f64 {
        if self.keystrokes <= 0 {
            return 0.0;
        }
        (self.deletes as f64) / (self.keystrokes as f64)
    }

    pub fn add_assign(&mut self, other: &DeviceTypingStats) {
        self.committed += other.committed;
        self.keystrokes += other.keystrokes;
        self.typing_ms += other.typing_ms;
        self.deletes += other.deletes;
        self.commits += other.commits;
        let other_id = crate::paths::sanitize_device_id(&other.device_id);
        if !other_id.is_empty() {
            self.device_id = other_id;
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeviceStatsSummary {
    pub device_name: String,
    pub device_id: String,
    pub today: DeviceTypingStats,
    pub recent_7_days: DeviceTypingStats,
    pub recent_30_days: DeviceTypingStats,
    pub total: DeviceTypingStats,
    pub active_days: i32,
    pub last_active_date: String,
}

impl DeviceStatsSummary {
    pub fn recent_chars_per_minute(&self) -> i32 {
        if self.today.typing_ms >= MIN_SPEED_MS {
            self.today.chars_per_minute()
        } else if self.recent_7_days.typing_ms >= MIN_SPEED_MS {
            self.recent_7_days.chars_per_minute()
        } else if self.recent_30_days.typing_ms >= MIN_SPEED_MS {
            self.recent_30_days.chars_per_minute()
        } else {
            self.total.chars_per_minute()
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct TypingStats {
    pub date: String,
    pub committed: i32,
    pub keystrokes: i32,
    pub typing_ms: i64,
    pub deletes: i32,
    pub commits: i32,
    pub key_counts: BTreeMap<String, i32>,
    pub word_counts: BTreeMap<String, i32>,
    pub typos: BTreeMap<KeyPair, i32>,
    pub devices: BTreeMap<DeviceKey, DeviceTypingStats>,
}

impl TypingStats {
    pub fn is_empty(&self) -> bool {
        self.committed == 0
            && self.keystrokes == 0
            && self.key_counts.is_empty()
            && self.word_counts.is_empty()
    }

    pub fn chars_per_minute(&self) -> i32 {
        if self.typing_ms < MIN_SPEED_MS {
            return 0;
        }
        ((self.committed as f64) * 60000.0 / (self.typing_ms as f64)).round() as i32
    }

    pub fn delete_ratio(&self) -> f64 {
        if self.keystrokes <= 0 {
            return 0.0;
        }
        (self.deletes as f64) / (self.keystrokes as f64)
    }

    pub fn top_words(&self, limit: usize) -> Vec<(String, i32)> {
        if limit == 0 || self.word_counts.is_empty() {
            return Vec::new();
        }
        let mut items: Vec<(String, i32)> = self
            .word_counts
            .iter()
            .map(|(k, &v)| (k.clone(), v))
            .collect();
        items.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        items.truncate(limit);
        items
    }

    pub fn top_typos(&self, limit: usize) -> Vec<(KeyPair, i32)> {
        if limit == 0 || self.typos.is_empty() {
            return Vec::new();
        }
        let mut items: Vec<(KeyPair, i32)> = self
            .typos
            .iter()
            .map(|(k, &v)| (k.clone(), v))
            .collect();
        items.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        items.truncate(limit);
        items
    }

    pub fn top_keys(&self, limit: usize) -> Vec<(String, i32)> {
        if limit == 0 || self.key_counts.is_empty() {
            return Vec::new();
        }
        let mut items: Vec<(String, i32)> = self
            .key_counts
            .iter()
            .map(|(k, &v)| (k.clone(), v))
            .collect();
        items.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        items.truncate(limit);
        items
    }

    pub fn sum(days: &[TypingStats]) -> TypingStats {
        let mut acc = TypingStats::default();
        for day in days {
            acc.committed += day.committed;
            acc.keystrokes += day.keystrokes;
            acc.typing_ms += day.typing_ms;
            acc.deletes += day.deletes;
            acc.commits += day.commits;
            for (k, &v) in &day.key_counts {
                *acc.key_counts.entry(k.clone()).or_insert(0) += v;
            }
            for (k, &v) in &day.word_counts {
                *acc.word_counts.entry(k.clone()).or_insert(0) += v;
            }
            for (k, &v) in &day.typos {
                *acc.typos.entry(k.clone()).or_insert(0) += v;
            }
            for (key, dev) in &day.devices {
                if !key.name.is_empty() && !dev.is_empty() {
                    acc.devices.entry(key.clone()).or_default().add_assign(dev);
                }
            }
        }
        if let Some(last) = days.last() {
            acc.date = last.date.clone();
        }
        acc
    }

    pub fn parse(date: &str, text: &str) -> TypingStats {
        let mut stats = TypingStats {
            date: date.to_string(),
            ..Default::default()
        };
        for raw_line in text.split('\n') {
            let line = raw_line.trim();
            if line.is_empty() {
                continue;
            }
            let fields: Vec<&str> = line.split('\t').collect();
            if fields.is_empty() {
                continue;
            }
            match fields[0] {
                "committed" if fields.len() >= 2 => {
                    stats.committed = fields[1].trim().parse().unwrap_or(0);
                }
                "keystrokes" if fields.len() >= 2 => {
                    stats.keystrokes = fields[1].trim().parse().unwrap_or(0);
                }
                "typingMs" if fields.len() >= 2 => {
                    stats.typing_ms = fields[1].trim().parse().unwrap_or(0);
                }
                "deletes" if fields.len() >= 2 => {
                    stats.deletes = fields[1].trim().parse().unwrap_or(0);
                }
                "commits" if fields.len() >= 2 => {
                    stats.commits = fields[1].trim().parse().unwrap_or(0);
                }
                "key" if fields.len() >= 3 => {
                    let count: i32 = fields[2].trim().parse().unwrap_or(0);
                    if !fields[1].is_empty() && count > 0 {
                        stats.key_counts.insert(fields[1].to_string(), count);
                    }
                }
                "word" if fields.len() >= 3 => {
                    let count: i32 = fields[2].trim().parse().unwrap_or(0);
                    if !fields[1].is_empty() && count > 0 {
                        stats.word_counts.insert(fields[1].to_string(), count);
                    }
                }
                "typo" if fields.len() >= 4 => {
                    let count: i32 = fields[3].trim().parse().unwrap_or(0);
                    if !fields[1].is_empty() && !fields[2].is_empty() && count > 0 {
                        stats.typos.insert(
                            KeyPair {
                                typed: fields[1].to_string(),
                                intended: fields[2].to_string(),
                            },
                            count,
                        );
                    }
                }
                "device" if fields.len() >= 7 => {
                    let name = fields[1].trim();
                    if !name.is_empty() {
                        let dev = DeviceTypingStats {
                            committed: fields[2].trim().parse::<i32>().unwrap_or(0).max(0),
                            keystrokes: fields[3].trim().parse::<i32>().unwrap_or(0).max(0),
                            typing_ms: fields[4].trim().parse::<i64>().unwrap_or(0).max(0),
                            deletes: fields[5].trim().parse::<i32>().unwrap_or(0).max(0),
                            commits: fields[6].trim().parse::<i32>().unwrap_or(0).max(0),
                            device_id: crate::paths::sanitize_device_id(
                                fields.get(7).copied().unwrap_or(""),
                            ),
                        };
                        if !dev.is_empty() {
                            let key = DeviceKey {
                                name: name.to_string(),
                                device_id: dev.device_id.clone(),
                            };
                            stats.devices.entry(key).or_default().add_assign(&dev);
                        }
                    }
                }
                _ => {}
            }
        }
        stats
    }
}

#[derive(Debug, Clone)]
pub struct TypingLevelProgress {
    pub number: i32,
    pub title: String,
    pub chars: i32,
    pub into_level: i32,
    pub span: i32,
    pub to_next: i32,
    pub next_title: String,
    pub is_max: bool,
    pub progress: f64,
}

fn chars_for_level(number: i32) -> i32 {
    if number <= 1 {
        return 0;
    }
    let step = (number - 1) as i64;
    (step * step * (LEVEL_CHARS as i64)) as i32
}

impl TypingLevelProgress {
    pub fn of(total_chars: i32) -> Self {
        let total = total_chars.max(0);
        let mut level_idx = 0usize;
        for i in 0..LEVEL_TITLES.len() {
            if total >= chars_for_level((i + 1) as i32) {
                level_idx = i;
            } else {
                break;
            }
        }
        let number = (level_idx + 1) as i32;
        let start_chars = chars_for_level(number);
        let into_level = total - start_chars;
        if level_idx + 1 >= LEVEL_TITLES.len() {
            return Self {
                number,
                title: LEVEL_TITLES[level_idx].to_string(),
                chars: total,
                into_level,
                span: 0,
                to_next: 0,
                next_title: String::new(),
                is_max: true,
                progress: 1.0,
            };
        }
        let next_start = chars_for_level(number + 1);
        let span = next_start - start_chars;
        let to_next = next_start - total;
        let progress = if span <= 0 {
            1.0
        } else {
            ((into_level as f64) / (span as f64)).clamp(0.0, 1.0)
        };
        Self {
            number,
            title: LEVEL_TITLES[level_idx].to_string(),
            chars: total,
            into_level,
            span,
            to_next,
            next_title: LEVEL_TITLES[level_idx + 1].to_string(),
            is_max: false,
            progress,
        }
    }
}

#[derive(Debug, Clone)]
pub struct DayBarStat {
    pub date: String,
    pub short_label: String,
    pub committed: i32,
}

#[derive(Debug, Clone)]
pub struct StatsSnapshot {
    #[allow(dead_code)]
    pub total_chars: i32,
    pub today_date: String,
    pub level: TypingLevelProgress,
    pub today: TypingStats,
    pub aggregated: TypingStats,
    pub all_dates: Vec<String>,
    pub by_date: BTreeMap<String, TypingStats>,
    pub recent_7_days: Vec<DayBarStat>,
}

impl StatsSnapshot {
    pub fn day_or_empty(&self, date: &str) -> TypingStats {
        self.by_date.get(date).cloned().unwrap_or_else(|| TypingStats {
            date: date.to_string(),
            ..Default::default()
        })
    }

    pub fn range_stats(&self, days: i32) -> TypingStats {
        let Ok(today) = NaiveDate::parse_from_str(&self.today_date, "%Y-%m-%d") else {
            return if days <= 1 {
                self.today.clone()
            } else {
                self.aggregated.clone()
            };
        };
        if days <= 1 {
            return self.day_or_empty(&self.today_date);
        }
        let start = today - Duration::days((days - 1) as i64);
        let mut matched = Vec::new();
        for (date_str, st) in &self.by_date {
            if let Ok(d) = NaiveDate::parse_from_str(date_str, "%Y-%m-%d") {
                if d >= start && d <= today {
                    matched.push(st.clone());
                }
            }
        }
        TypingStats::sum(&matched)
    }

    pub fn week_ending(&self, anchor_date: &str) -> Vec<DayBarStat> {
        let Ok(anchor) = NaiveDate::parse_from_str(anchor_date, "%Y-%m-%d") else {
            return self.recent_7_days.clone();
        };
        let mut out = Vec::with_capacity(7);
        for offset in (0..7).rev() {
            let d = anchor - Duration::days(offset);
            let iso = d.format("%Y-%m-%d").to_string();
            let committed = self.by_date.get(&iso).map(|s| s.committed).unwrap_or(0);
            out.push(DayBarStat {
                date: iso.clone(),
                short_label: short_date_label(&iso),
                committed,
            });
        }
        out
    }

    pub fn step_recorded_date(&self, current: &str, direction: i32) -> Option<String> {
        if direction < 0 {
            self.all_dates
                .iter()
                .rev()
                .find(|d| d.as_str() < current)
                .cloned()
        } else {
            if let Some(next) = self
                .all_dates
                .iter()
                .find(|d| d.as_str() > current && d.as_str() <= self.today_date.as_str())
            {
                Some(next.clone())
            } else if current < self.today_date.as_str() {
                Some(self.today_date.clone())
            } else {
                None
            }
        }
    }

    pub fn summarize_devices(
        &self,
        selected_date: &str,
        current_device_id: &str,
        current_device_name: &str,
    ) -> Vec<DeviceStatsSummary> {
        let cur_id = crate::paths::sanitize_device_id(current_device_id);
        let cur_name = current_device_name.trim();

        // Map names -> unique stable device_id so pre-upgrade empty-ID days fold into their device
        // without ambiguously guessing when multiple distinct device_ids share the same name.
        let mut candidates_by_name: BTreeMap<String, BTreeSet<String>> = BTreeMap::new();
        if !cur_id.is_empty() && !cur_name.is_empty() {
            candidates_by_name
                .entry(cur_name.to_string())
                .or_default()
                .insert(cur_id.clone());
        }
        for day in self.by_date.values() {
            for (dev_key, ds) in &day.devices {
                let clean = dev_key.name.trim();
                let id = {
                    let s = crate::paths::sanitize_device_id(&ds.device_id);
                    if !s.is_empty() {
                        s
                    } else {
                        crate::paths::sanitize_device_id(&dev_key.device_id)
                    }
                };
                if !clean.is_empty() && !id.is_empty() && !ds.is_empty() {
                    candidates_by_name
                        .entry(clean.to_string())
                        .or_default()
                        .insert(id);
                }
            }
        }
        let mut name_to_id: BTreeMap<String, String> = BTreeMap::new();
        for (name, ids) in candidates_by_name {
            if ids.len() == 1 {
                if let Some(only_id) = ids.into_iter().next() {
                    name_to_id.insert(name, only_id);
                }
            }
        }

        let selected_local = NaiveDate::parse_from_str(selected_date, "%Y-%m-%d").ok();
        let today_local = NaiveDate::parse_from_str(&self.today_date, "%Y-%m-%d")
            .ok()
            .or(selected_local);
        let week_end = match (selected_local, today_local) {
            (Some(sel), Some(tod)) if sel < tod - Duration::days(6) => Some(sel),
            _ => today_local,
        };
        let week_start = week_end.map(|d| d - Duration::days(6));
        let month_start = today_local.map(|d| d - Duration::days(29));

        #[derive(Default)]
        struct Acc {
            display_name: String,
            device_id: String,
            today: DeviceTypingStats,
            week: DeviceTypingStats,
            month: DeviceTypingStats,
            total: DeviceTypingStats,
            active_days: i32,
            last_date: String,
        }

        let mut groups: BTreeMap<String, Acc> = BTreeMap::new();
        for (day_date, day) in &self.by_date {
            let parsed = NaiveDate::parse_from_str(day_date, "%Y-%m-%d").ok();
            let in_week = matches!((parsed, week_start, week_end), (Some(dl), Some(ws), Some(we)) if dl >= ws && dl <= we);
            let in_month = matches!((parsed, month_start, today_local), (Some(dl), Some(ms), Some(tl)) if dl >= ms && dl <= tl);

            let mut day_by_group: BTreeMap<String, (String, DeviceTypingStats)> = BTreeMap::new();
            for (dev_key, ds) in &day.devices {
                let clean = dev_key.name.trim();
                if clean.is_empty() || ds.is_empty() {
                    continue;
                }
                let id = {
                    let raw_id = {
                        let s = crate::paths::sanitize_device_id(&ds.device_id);
                        if !s.is_empty() {
                            s
                        } else {
                            crate::paths::sanitize_device_id(&dev_key.device_id)
                        }
                    };
                    if !raw_id.is_empty() {
                        raw_id
                    } else {
                        name_to_id.get(clean).cloned().unwrap_or_default()
                    }
                };
                let key = if !id.is_empty() {
                    format!("id:{id}")
                } else {
                    format!("name:{clean}")
                };
                let mut stamped = ds.clone();
                stamped.device_id = id;
                day_by_group
                    .entry(key)
                    .and_modify(|(n, cur)| {
                        cur.add_assign(&stamped);
                        *n = clean.to_string();
                    })
                    .or_insert_with(|| (clean.to_string(), stamped));
            }

            for (key, (clean, ds)) in day_by_group {
                let acc = groups.entry(key).or_default();
                if acc.device_id.is_empty() && !ds.device_id.is_empty() {
                    acc.device_id = ds.device_id.clone();
                }
                acc.total.add_assign(&ds);
                acc.active_days += 1;
                if day_date.as_str() >= acc.last_date.as_str() {
                    acc.last_date = day_date.clone();
                    acc.display_name = clean;
                }
                if day_date == selected_date {
                    acc.today.add_assign(&ds);
                }
                if in_week {
                    acc.week.add_assign(&ds);
                }
                if in_month {
                    acc.month.add_assign(&ds);
                }
            }
        }

        let mut list: Vec<DeviceStatsSummary> = groups
            .into_values()
            .filter_map(|acc| {
                if acc.total.is_empty() {
                    return None;
                }
                let device_name =
                    if !cur_id.is_empty() && acc.device_id == cur_id && !cur_name.is_empty() {
                        cur_name.to_string()
                    } else {
                        acc.display_name
                    };
                Some(DeviceStatsSummary {
                    device_name,
                    device_id: acc.device_id,
                    today: acc.today,
                    recent_7_days: acc.week,
                    recent_30_days: acc.month,
                    total: acc.total,
                    active_days: acc.active_days,
                    last_active_date: acc.last_date,
                })
            })
            .collect();

        list.sort_by(|a, b| {
            b.today
                .committed
                .cmp(&a.today.committed)
                .then_with(|| b.recent_7_days.committed.cmp(&a.recent_7_days.committed))
                .then_with(|| b.total.committed.cmp(&a.total.committed))
                .then_with(|| a.device_name.cmp(&b.device_name))
                .then_with(|| a.device_id.cmp(&b.device_id))
        });
        list
    }
}

#[derive(Debug, Clone)]
pub struct CalendarCellData {
    pub day_num: i32, // 0 = empty padding cell
    pub date_iso: String,
    pub committed: i32,
    pub is_today: bool,
    pub is_future: bool,
}

pub fn build_month_calendar(
    year: i32,
    month: u32,
    today_date: &str,
    by_date: &BTreeMap<String, TypingStats>,
) -> Vec<CalendarCellData> {
    let mut cells = Vec::with_capacity(42);
    let Some(first) = NaiveDate::from_ymd_opt(year, month, 1) else {
        return cells;
    };
    let next_month = if month == 12 {
        NaiveDate::from_ymd_opt(year + 1, 1, 1)
    } else {
        NaiveDate::from_ymd_opt(year, month + 1, 1)
    };
    let days_in_month = next_month
        .map(|nm| (nm - first).num_days() as u32)
        .unwrap_or(30);
    // Monday = 0 .. Sunday = 6
    let leading = first.weekday().num_days_from_monday() as usize;
    for _ in 0..leading {
        cells.push(CalendarCellData {
            day_num: 0,
            date_iso: String::new(),
            committed: 0,
            is_today: false,
            is_future: false,
        });
    }
    for day in 1..=days_in_month {
        let iso = format!("{year:04}-{month:02}-{day:02}");
        let committed = by_date.get(&iso).map(|s| s.committed).unwrap_or(0);
        cells.push(CalendarCellData {
            day_num: day as i32,
            is_today: iso == today_date,
            is_future: iso.as_str() > today_date,
            committed,
            date_iso: iso,
        });
    }
    while cells.len() < 42 {
        cells.push(CalendarCellData {
            day_num: 0,
            date_iso: String::new(),
            committed: 0,
            is_today: false,
            is_future: false,
        });
    }
    cells
}

pub fn default_today() -> String {
    Local::now().format("%Y-%m-%d").to_string()
}

fn short_date_label(yyyy_mm_dd: &str) -> String {
    if yyyy_mm_dd.len() >= 10 {
        yyyy_mm_dd[5..10].to_string()
    } else {
        yyyy_mm_dd.to_string()
    }
}

pub fn list_stat_dates(stats_dir: &Path) -> Vec<String> {
    let Ok(entries) = fs::read_dir(stats_dir) else {
        return Vec::new();
    };
    let mut dates = Vec::new();
    for entry in entries.flatten() {
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if let Some(stem) = name_str.strip_suffix(".txt") {
            if !stem.is_empty() {
                dates.push(stem.to_string());
            }
        }
    }
    dates.sort();
    dates
}

pub fn total_committed(stats_dir: &Path) -> i32 {
    let Ok(entries) = fs::read_dir(stats_dir) else {
        return 0;
    };
    let mut total = 0i32;
    for entry in entries.flatten() {
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if !name_str.ends_with(".txt") {
            continue;
        }
        let Ok(file) = fs::File::open(entry.path()) else {
            continue;
        };
        let mut reader = BufReader::new(file);
        let mut first_line = String::new();
        if reader.read_line(&mut first_line).is_ok() {
            if let Some(rest) = first_line.strip_prefix("committed\t") {
                let value: i32 = rest.trim().parse().unwrap_or(0);
                if value > 0 {
                    total += value;
                }
            }
        }
    }
    total
}

pub fn read_stat_day(stats_dir: &Path, date: &str) -> TypingStats {
    let path = stats_dir.join(format!("{date}.txt"));
    match fs::read_to_string(path) {
        Ok(text) if !text.is_empty() => TypingStats::parse(date, &text),
        _ => TypingStats {
            date: date.to_string(),
            ..Default::default()
        },
    }
}

pub fn load_stats_snapshot(stats_dir: &Path, today_date: &str) -> StatsSnapshot {
    let all_dates = list_stat_dates(stats_dir);
    let total = total_committed(stats_dir);
    let level = TypingLevelProgress::of(total);
    let today = read_stat_day(stats_dir, today_date);

    let all_days: Vec<TypingStats> = all_dates
        .iter()
        .map(|d| read_stat_day(stats_dir, d))
        .collect();
    let aggregated = TypingStats::sum(&all_days);
    let mut by_date = BTreeMap::new();
    for d in &all_days {
        by_date.insert(d.date.clone(), d.clone());
    }

    let recent_7_days = if let Ok(today_d) = NaiveDate::parse_from_str(today_date, "%Y-%m-%d") {
        (0..7)
            .rev()
            .map(|offset| {
                let d = today_d - Duration::days(offset);
                let iso = d.format("%Y-%m-%d").to_string();
                let committed = by_date.get(&iso).map(|s| s.committed).unwrap_or(0);
                DayBarStat {
                    date: iso.clone(),
                    short_label: short_date_label(&iso),
                    committed,
                }
            })
            .collect()
    } else {
        vec![DayBarStat {
            date: today_date.to_string(),
            short_label: short_date_label(today_date),
            committed: today.committed,
        }]
    };

    StatsSnapshot {
        total_chars: total,
        today_date: today_date.to_string(),
        level,
        today,
        aggregated,
        all_dates,
        by_date,
        recent_7_days,
    }
}

pub fn clear_stats_dir(stats_dir: &Path) {
    if let Ok(entries) = fs::read_dir(stats_dir) {
        for entry in entries.flatten() {
            let _ = fs::remove_file(entry.path());
        }
    }
}

fn any_other_device_id_has_name(stats_dir: &Path, name: &str, excluded_id: &str) -> bool {
    if name.is_empty() || excluded_id.is_empty() {
        return false;
    }
    let Ok(entries) = fs::read_dir(stats_dir) else {
        return false;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if !path
            .file_name()
            .map(|n| n.to_string_lossy().ends_with(".txt"))
            .unwrap_or(false)
        {
            continue;
        }
        let Ok(content) = fs::read_to_string(&path) else {
            continue;
        };
        if !content.contains("device\t") {
            continue;
        }
        for raw_line in content.split('\n') {
            let line = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
            let fields: Vec<&str> = line.split('\t').collect();
            if fields.first() == Some(&"device") && fields.len() >= 7 {
                let dev_name = fields[1].trim();
                let dev_id =
                    crate::paths::sanitize_device_id(fields.get(7).copied().unwrap_or(""));
                if dev_name == name && !dev_id.is_empty() && dev_id != excluded_id {
                    return true;
                }
            }
        }
    }
    false
}

pub fn rename_device_in_stats_dir(
    stats_dir: &Path,
    old_name: &str,
    new_name: &str,
    device_id: &str,
) -> bool {
    let old_clean = old_name.trim();
    let new_clean = new_name.trim();
    let id_clean = crate::paths::sanitize_device_id(device_id);
    if new_clean.is_empty()
        || (old_clean.is_empty() && id_clean.is_empty())
        || (old_clean == new_clean && id_clean.is_empty())
    {
        return false;
    }
    let other_id_shares_old_name = any_other_device_id_has_name(stats_dir, old_clean, &id_clean);
    let Ok(entries) = fs::read_dir(stats_dir) else {
        return false;
    };
    let mut any_changed = false;
    for entry in entries.flatten() {
        let path = entry.path();
        if !path
            .file_name()
            .map(|n| n.to_string_lossy().ends_with(".txt"))
            .unwrap_or(false)
        {
            continue;
        }
        let Ok(content) = fs::read_to_string(&path) else {
            continue;
        };
        if !content.contains("device\t") {
            continue;
        }
        let mut non_device_lines = Vec::new();
        let mut devices: BTreeMap<DeviceKey, DeviceTypingStats> = BTreeMap::new();
        let mut touched = false;
        for raw_line in content.split('\n') {
            let line = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
            if line.is_empty() {
                continue;
            }
            let fields: Vec<&str> = line.split('\t').collect();
            if fields.first() == Some(&"device") && fields.len() >= 7 {
                let mut dev_name = fields[1].trim().to_string();
                let mut dev_id =
                    crate::paths::sanitize_device_id(fields.get(7).copied().unwrap_or(""));
                let should_rename = if !id_clean.is_empty() {
                    if !dev_id.is_empty() {
                        dev_id == id_clean
                    } else {
                        !old_clean.is_empty() && dev_name == old_clean && !other_id_shares_old_name
                    }
                } else {
                    dev_id.is_empty() && !old_clean.is_empty() && dev_name == old_clean
                };
                if should_rename {
                    let next_id = if !id_clean.is_empty() {
                        id_clean.clone()
                    } else {
                        dev_id.clone()
                    };
                    if dev_name != new_clean || dev_id != next_id {
                        touched = true;
                    }
                    dev_name = new_clean.to_string();
                    dev_id = next_id;
                }
                let ds = DeviceTypingStats {
                    committed: fields[2].trim().parse::<i32>().unwrap_or(0).max(0),
                    keystrokes: fields[3].trim().parse::<i32>().unwrap_or(0).max(0),
                    typing_ms: fields[4].trim().parse::<i64>().unwrap_or(0).max(0),
                    deletes: fields[5].trim().parse::<i32>().unwrap_or(0).max(0),
                    commits: fields[6].trim().parse::<i32>().unwrap_or(0).max(0),
                    device_id: dev_id.clone(),
                };
                if !dev_name.is_empty() && !ds.is_empty() {
                    let key = DeviceKey {
                        name: dev_name,
                        device_id: dev_id,
                    };
                    devices.entry(key).or_default().add_assign(&ds);
                }
            } else {
                non_device_lines.push(line.to_string());
            }
        }
        if !touched {
            continue;
        }
        any_changed = true;
        let mut out = String::new();
        for l in non_device_lines {
            out.push_str(&l);
            out.push('\n');
        }
        for (key, ds) in devices {
            if !key.name.is_empty() && !ds.is_empty() {
                let clean_id = if !ds.device_id.is_empty() {
                    &ds.device_id
                } else {
                    &key.device_id
                };
                if clean_id.is_empty() {
                    out.push_str(&format!(
                        "device\t{}\t{}\t{}\t{}\t{}\t{}\n",
                        key.name, ds.committed, ds.keystrokes, ds.typing_ms, ds.deletes, ds.commits
                    ));
                } else {
                    out.push_str(&format!(
                        "device\t{}\t{}\t{}\t{}\t{}\t{}\t{}\n",
                        key.name,
                        ds.committed,
                        ds.keystrokes,
                        ds.typing_ms,
                        ds.deletes,
                        ds.commits,
                        clean_id
                    ));
                }
            }
        }
        let _ = crate::paths::write_file_atomically(&path, &out);
    }
    any_changed
}

pub fn delete_device_in_stats_dir(stats_dir: &Path, device_name: &str, device_id: &str) -> bool {
    let target_name = device_name.trim();
    let target_id = crate::paths::sanitize_device_id(device_id);
    if target_name.is_empty() && target_id.is_empty() {
        return false;
    }
    let other_id_shares_target_name =
        any_other_device_id_has_name(stats_dir, target_name, &target_id);
    let Ok(entries) = fs::read_dir(stats_dir) else {
        return false;
    };
    let mut any_changed = false;
    for entry in entries.flatten() {
        let path = entry.path();
        if !path
            .file_name()
            .map(|n| n.to_string_lossy().ends_with(".txt"))
            .unwrap_or(false)
        {
            continue;
        }
        let Ok(content) = fs::read_to_string(&path) else {
            continue;
        };
        if !content.contains("device\t") {
            continue;
        }
        let mut non_device_lines = Vec::new();
        let mut devices: BTreeMap<DeviceKey, DeviceTypingStats> = BTreeMap::new();
        let mut removed = false;
        for raw_line in content.split('\n') {
            let line = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
            if line.is_empty() {
                continue;
            }
            let fields: Vec<&str> = line.split('\t').collect();
            if fields.first() == Some(&"device") && fields.len() >= 7 {
                let dev_name = fields[1].trim().to_string();
                let dev_id =
                    crate::paths::sanitize_device_id(fields.get(7).copied().unwrap_or(""));
                let should_delete = if !target_id.is_empty() {
                    if !dev_id.is_empty() {
                        dev_id == target_id
                    } else {
                        !target_name.is_empty()
                            && dev_name == target_name
                            && !other_id_shares_target_name
                    }
                } else {
                    dev_id.is_empty() && !target_name.is_empty() && dev_name == target_name
                };
                if should_delete {
                    removed = true;
                    continue;
                }
                let ds = DeviceTypingStats {
                    committed: fields[2].trim().parse::<i32>().unwrap_or(0).max(0),
                    keystrokes: fields[3].trim().parse::<i32>().unwrap_or(0).max(0),
                    typing_ms: fields[4].trim().parse::<i64>().unwrap_or(0).max(0),
                    deletes: fields[5].trim().parse::<i32>().unwrap_or(0).max(0),
                    commits: fields[6].trim().parse::<i32>().unwrap_or(0).max(0),
                    device_id: dev_id.clone(),
                };
                if !dev_name.is_empty() && !ds.is_empty() {
                    let key = DeviceKey {
                        name: dev_name,
                        device_id: dev_id,
                    };
                    devices.entry(key).or_default().add_assign(&ds);
                }
            } else {
                non_device_lines.push(line.to_string());
            }
        }
        if !removed {
            continue;
        }
        any_changed = true;
        let mut out = String::new();
        for l in non_device_lines {
            out.push_str(&l);
            out.push('\n');
        }
        for (key, ds) in devices {
            if !key.name.is_empty() && !ds.is_empty() {
                let clean_id = if !ds.device_id.is_empty() {
                    &ds.device_id
                } else {
                    &key.device_id
                };
                if clean_id.is_empty() {
                    out.push_str(&format!(
                        "device\t{}\t{}\t{}\t{}\t{}\t{}\n",
                        key.name, ds.committed, ds.keystrokes, ds.typing_ms, ds.deletes, ds.commits
                    ));
                } else {
                    out.push_str(&format!(
                        "device\t{}\t{}\t{}\t{}\t{}\t{}\t{}\n",
                        key.name,
                        ds.committed,
                        ds.keystrokes,
                        ds.typing_ms,
                        ds.deletes,
                        ds.commits,
                        clean_id
                    ));
                }
            }
        }
        let _ = crate::paths::write_file_atomically(&path, &out);
    }
    any_changed
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn level_progression_matches_formula() {
        let lv1 = TypingLevelProgress::of(0);
        assert_eq!(lv1.number, 1);
        assert_eq!(lv1.title, "拾光");
        assert_eq!(lv1.to_next, 800);

        let lv2 = TypingLevelProgress::of(800);
        assert_eq!(lv2.number, 2);
        assert_eq!(lv2.title, "初笔");
        assert_eq!(lv2.into_level, 0);
        assert_eq!(lv2.span, 2400);
    }

    #[test]
    fn per_device_summarize_and_rename() {
        let dir = std::env::temp_dir().join(format!("zg_dev_stats_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        fs::write(
            dir.join("2026-11-18.txt"),
            "committed\t300\nkeystrokes\t600\ntypingMs\t60000\ndeletes\t10\ncommits\t80\n\
             device\tXiaomi 18 fold\t200\t400\t40000\t6\t50\n\
             device\tB650M AORUS\t100\t200\t20000\t4\t30\n",
        )
        .unwrap();

        let snap = load_stats_snapshot(&dir, "2026-11-18");
        let devices = snap.summarize_devices("2026-11-18", "", "");
        assert_eq!(devices.len(), 2);
        assert_eq!(devices[0].device_name, "Xiaomi 18 fold");
        assert_eq!(devices[0].today.committed, 200);
        assert_eq!(devices[0].recent_chars_per_minute(), 300);
        assert_eq!(devices[1].device_name, "B650M AORUS");
        assert_eq!(devices[1].today.committed, 100);
        assert_eq!(devices[1].recent_chars_per_minute(), 300);

        assert!(rename_device_in_stats_dir(
            &dir,
            "B650M AORUS",
            "书房台式机",
            "win-12345678"
        ));
        let snap2 = load_stats_snapshot(&dir, "2026-11-18");
        let devices2 = snap2.summarize_devices("2026-11-18", "win-12345678", "书房台式机");
        assert_eq!(devices2.len(), 2);
        assert_eq!(devices2[1].device_name, "书房台式机");
        assert_eq!(devices2[1].device_id, "win-12345678");
        assert_eq!(devices2[1].total.committed, 100);

        // Next day written under another name with the same device_id collapses into one device
        fs::write(
            dir.join("2026-11-19.txt"),
            "committed\t80\nkeystrokes\t160\ntypingMs\t16000\ndeletes\t2\ncommits\t20\n\
             device\t我的新台式机\t80\t160\t16000\t2\t20\twin-12345678\n",
        )
        .unwrap();
        let snap3 = load_stats_snapshot(&dir, "2026-11-19");
        let devices3 = snap3.summarize_devices("2026-11-19", "win-12345678", "我的新台式机");
        assert_eq!(devices3.len(), 2);
        assert_eq!(devices3[0].device_name, "我的新台式机");
        assert_eq!(devices3[0].total.committed, 180);

        // Deleting the phone leaves only the PC while preserving day totals
        assert!(delete_device_in_stats_dir(&dir, "Xiaomi 18 fold", ""));
        let snap4 = load_stats_snapshot(&dir, "2026-11-19");
        let devices4 = snap4.summarize_devices("2026-11-19", "win-12345678", "我的新台式机");
        assert_eq!(devices4.len(), 1);
        assert_eq!(devices4[0].device_name, "我的新台式机");
        assert_eq!(snap4.total_chars, 380);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn single_device_with_legacy_data_stays_single_device() {
        let dir = std::env::temp_dir().join(format!("zg_dev_legacy_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        // Legacy day with no device lines
        fs::write(
            dir.join("2026-11-17.txt"),
            "committed\t500\nkeystrokes\t900\ntypingMs\t90000\ndeletes\t20\ncommits\t150\n",
        )
        .unwrap();
        // Upgrade day: 300 total, 100 recorded after upgrade with device line
        fs::write(
            dir.join("2026-11-18.txt"),
            "committed\t300\nkeystrokes\t600\ntypingMs\t60000\ndeletes\t10\ncommits\t80\n\
             device\tB650M AORUS\t100\t200\t20000\t4\t30\n",
        )
        .unwrap();

        let snap = load_stats_snapshot(&dir, "2026-11-18");
        let devices = snap.summarize_devices("2026-11-18", "", "");
        assert_eq!(devices.len(), 1);
        assert_eq!(devices[0].device_name, "B650M AORUS");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn duplicate_name_devices_delete_and_rename_only_target_id() {
        let dir = std::env::temp_dir().join(format!("zg_dev_dup_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        // Same day has TWO distinct devices with the SAME name, plus a legacy empty-ID entry
        fs::write(
            dir.join("2026-12-17.txt"),
            "committed\t350\nkeystrokes\t700\ntypingMs\t70000\ndeletes\t7\ncommits\t70\n\
             device\tB650M AORUS ELITE AX ICE\t200\t400\t40000\t4\t40\twin-11111111\n\
             device\tB650M AORUS ELITE AX ICE\t100\t200\t20000\t2\t20\twin-22222222\n\
             device\tB650M AORUS ELITE AX ICE\t50\t100\t10000\t1\t10\n",
        )
        .unwrap();
        // Another day has a third duplicate-name ID and a single upgraded phone (legacy + ID)
        fs::write(
            dir.join("2026-12-18.txt"),
            "committed\t180\nkeystrokes\t360\ntypingMs\t36000\ndeletes\t3\ncommits\t30\n\
             device\tB650M AORUS ELITE AX ICE\t80\t160\t16000\t1\t15\twin-33333333\n\
             device\tXiaomi 18\t100\t200\t20000\t2\t15\tandroid-99999999\n",
        )
        .unwrap();
        fs::write(
            dir.join("2026-12-16.txt"),
            "committed\t60\nkeystrokes\t120\ntypingMs\t12000\ndeletes\t1\ncommits\t10\n\
             device\tXiaomi 18\t60\t120\t12000\t1\t10\n",
        )
        .unwrap();

        let snap0 = load_stats_snapshot(&dir, "2026-12-18");
        let devs0 = snap0.summarize_devices("2026-12-18", "win-11111111", "B650M AORUS ELITE AX ICE");
        // Expect: win-11111111 (200), win-22222222 (100), win-33333333 (80), legacy B650M "" (50), Xiaomi 18 (160)
        assert_eq!(devs0.len(), 5);

        // Deleting ONE duplicate-name device (win-22222222) MUST NOT delete win-11111111, win-33333333, or legacy ""
        assert!(delete_device_in_stats_dir(
            &dir,
            "B650M AORUS ELITE AX ICE",
            "win-22222222"
        ));
        let snap1 = load_stats_snapshot(&dir, "2026-12-18");
        let devs1 = snap1.summarize_devices("2026-12-18", "win-11111111", "B650M AORUS ELITE AX ICE");
        assert_eq!(devs1.len(), 4);
        assert!(devs1.iter().any(|d| d.device_id == "win-11111111" && d.total.committed == 200));
        assert!(!devs1.iter().any(|d| d.device_id == "win-22222222"));
        assert!(devs1.iter().any(|d| d.device_id == "win-33333333" && d.total.committed == 80));
        assert!(devs1
            .iter()
            .any(|d| d.device_id.is_empty() && d.device_name == "B650M AORUS ELITE AX ICE" && d.total.committed == 50));

        // Deleting the legacy empty-ID duplicate MUST ONLY delete the empty-ID entry
        assert!(delete_device_in_stats_dir(&dir, "B650M AORUS ELITE AX ICE", ""));
        let snap2 = load_stats_snapshot(&dir, "2026-12-18");
        let devs2 = snap2.summarize_devices("2026-12-18", "win-11111111", "B650M AORUS ELITE AX ICE");
        assert_eq!(devs2.len(), 3);
        assert!(devs2.iter().any(|d| d.device_id == "win-11111111" && d.total.committed == 200));
        assert!(devs2.iter().any(|d| d.device_id == "win-33333333" && d.total.committed == 80));

        // Renaming win-11111111 MUST ONLY rename win-11111111, leaving win-33333333 untouched
        assert!(rename_device_in_stats_dir(
            &dir,
            "B650M AORUS ELITE AX ICE",
            "书房台式机",
            "win-11111111"
        ));
        let snap3 = load_stats_snapshot(&dir, "2026-12-18");
        let devs3 = snap3.summarize_devices("2026-12-18", "win-11111111", "书房台式机");
        assert_eq!(devs3.len(), 3);
        assert!(devs3.iter().any(|d| d.device_id == "win-11111111" && d.device_name == "书房台式机" && d.total.committed == 200));
        assert!(devs3.iter().any(|d| d.device_id == "win-33333333" && d.device_name == "B650M AORUS ELITE AX ICE" && d.total.committed == 80));

        // Deleting single upgraded Xiaomi 18 removes BOTH its ID'd day and its folded legacy day
        assert!(delete_device_in_stats_dir(&dir, "Xiaomi 18", "android-99999999"));
        let snap4 = load_stats_snapshot(&dir, "2026-12-18");
        let devs4 = snap4.summarize_devices("2026-12-18", "win-11111111", "书房台式机");
        assert_eq!(devs4.len(), 2);
        assert!(!devs4.iter().any(|d| d.device_name == "Xiaomi 18"));
        let _ = fs::remove_dir_all(&dir);
    }
}
