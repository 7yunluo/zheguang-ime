// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::{HashMap, HashSet};

use crate::personal_intel::{
    self, EnglishLearnedEntry, RecentWordEntry, WordPairEntry,
};
use crate::quick_phrases::{self, QuickPhrase};
use crate::sync_shards::{
    BLOCKED_SHARD_ID, EN_LEARNED_SHARD_ID, PAIRS_ZH_SHARD_ID, QUICK_PHRASES_SHARD_ID,
    RECENT_SHARD_ID,
};
use crate::user_words::{self, UserWordEntry, MAX_COUNT};

/// Exact port of `SyncMerge.mergeEntries`:
/// - Both deleted -> drop
/// - Added on both sides -> max(local, remote)
/// - Modified on both sides -> base + max(0, local - base) + max(0, remote - base)
/// - Deleted on one side & unchanged on the other -> drop
/// - Deleted on one side & modified on the other -> keep modified
pub fn merge_entries(
    base: &[UserWordEntry],
    local: &[UserWordEntry],
    remote: &[UserWordEntry],
) -> Vec<UserWordEntry> {
    let base_map = index_by_key(base);
    let local_map = index_by_key(local);
    let remote_map = index_by_key(remote);

    let mut keys: Vec<String> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for map in [&base_map, &local_map, &remote_map] {
        for k in map.keys() {
            if seen.insert(k.clone()) {
                keys.push(k.clone());
            }
        }
    }

    let mut merged: Vec<UserWordEntry> = Vec::with_capacity(keys.len());
    for key in keys {
        let b = base_map.get(&key);
        let l = local_map.get(&key);
        let r = remote_map.get(&key);
        let winner: Option<UserWordEntry> = match (b, l, r) {
            (_, None, None) => None,
            (None, Some(le), Some(re)) => Some(UserWordEntry {
                word: le.word.clone(),
                pinyin: le.pinyin.clone(),
                count: le.count.max(re.count).clamp(1, MAX_COUNT),
            }),
            (None, Some(le), None) => Some(le.clone()),
            (None, None, Some(re)) => Some(re.clone()),
            (Some(be), Some(le), Some(re)) => {
                let count = merge_delta_count(Some(be.count), Some(le.count), Some(re.count))
                    .unwrap_or(1);
                Some(UserWordEntry {
                    word: le.word.clone(),
                    pinyin: le.pinyin.clone(),
                    count,
                })
            }
            (Some(be), Some(le), None) => {
                if le.count == be.count {
                    None
                } else {
                    Some(le.clone())
                }
            }
            (Some(be), None, Some(re)) => {
                if re.count == be.count {
                    None
                } else {
                    Some(re.clone())
                }
            }
        };
        if let Some(w) = winner {
            merged.push(w);
        }
    }
    merged.sort_by(user_words::cmp_entry);
    merged
}

/// Shared 3-way delta-sum count merge rule (used by user words, word_pairs_zh, and en_learned).
pub fn merge_delta_count(base: Option<i32>, local: Option<i32>, remote: Option<i32>) -> Option<i32> {
    if local == remote {
        return local;
    }
    if local == base {
        return remote;
    }
    if remote == base {
        return local;
    }
    match (base, local, remote) {
        (_, None, None) => None,
        (_, Some(l), None) => Some(l.clamp(1, MAX_COUNT)),
        (_, None, Some(r)) => Some(r.clamp(1, MAX_COUNT)),
        (None, Some(l), Some(r)) => Some(l.max(r).clamp(1, MAX_COUNT)),
        (Some(b), Some(l), Some(r)) => {
            let sum = (b as i64) + ((l - b).max(0) as i64) + ((r - b).max(0) as i64);
            Some(sum.clamp(1, MAX_COUNT as i64) as i32)
        }
    }
}

/// 3-way delta-sum merge for `auto-pairs-zh`.
pub fn merge_word_pairs(
    base: &[WordPairEntry],
    local: &[WordPairEntry],
    remote: &[WordPairEntry],
) -> Vec<WordPairEntry> {
    let to_map = |items: &[WordPairEntry]| -> HashMap<(String, String), i32> {
        let mut map = HashMap::with_capacity(items.len());
        for e in personal_intel::canonical_word_pairs(items) {
            map.insert((e.prev, e.next), e.count);
        }
        map
    };
    let b_map = to_map(base);
    let l_map = to_map(local);
    let r_map = to_map(remote);
    let mut keys: Vec<(String, String)> = Vec::new();
    let mut seen: HashSet<(String, String)> = HashSet::new();
    for map in [&b_map, &l_map, &r_map] {
        for k in map.keys() {
            if seen.insert(k.clone()) {
                keys.push(k.clone());
            }
        }
    }
    let mut out = Vec::with_capacity(keys.len());
    for (prev, next) in keys {
        let key = (prev.clone(), next.clone());
        if let Some(count) = merge_delta_count(
            b_map.get(&key).copied(),
            l_map.get(&key).copied(),
            r_map.get(&key).copied(),
        ) {
            out.push(WordPairEntry { prev, next, count });
        }
    }
    personal_intel::canonical_word_pairs(&out)
}

/// 3-way delta-sum merge for `auto-en-learned` preserving exact casing & counts.
pub fn merge_english_learned(
    base: &[EnglishLearnedEntry],
    local: &[EnglishLearnedEntry],
    remote: &[EnglishLearnedEntry],
) -> Vec<EnglishLearnedEntry> {
    let to_map = |items: &[EnglishLearnedEntry]| -> HashMap<String, i32> {
        let mut map = HashMap::with_capacity(items.len());
        for e in personal_intel::canonical_english_learned(items) {
            map.insert(e.word, e.count);
        }
        map
    };
    let b_map = to_map(base);
    let l_map = to_map(local);
    let r_map = to_map(remote);
    let mut keys: Vec<String> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for map in [&b_map, &l_map, &r_map] {
        for k in map.keys() {
            if seen.insert(k.clone()) {
                keys.push(k.clone());
            }
        }
    }
    let mut out = Vec::with_capacity(keys.len());
    for word in keys {
        if let Some(count) = merge_delta_count(
            b_map.get(&word).copied(),
            l_map.get(&word).copied(),
            r_map.get(&word).copied(),
        ) {
            out.push(EnglishLearnedEntry { word, count });
        }
    }
    personal_intel::canonical_english_learned(&out)
}

/// 3-way max-timestamp merge for `auto-recent`.
pub fn merge_recent_words(
    base: &[RecentWordEntry],
    local: &[RecentWordEntry],
    remote: &[RecentWordEntry],
) -> Vec<RecentWordEntry> {
    let to_map = |items: &[RecentWordEntry]| -> HashMap<String, i64> {
        let mut map = HashMap::with_capacity(items.len());
        for e in personal_intel::canonical_recent_words(items) {
            map.insert(e.word, e.last_used_sec);
        }
        map
    };
    let b_map = to_map(base);
    let l_map = to_map(local);
    let r_map = to_map(remote);
    let mut keys: Vec<String> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for map in [&b_map, &l_map, &r_map] {
        for k in map.keys() {
            if seen.insert(k.clone()) {
                keys.push(k.clone());
            }
        }
    }
    let mut out = Vec::with_capacity(keys.len());
    for word in keys {
        let b = b_map.get(&word).copied();
        let l = l_map.get(&word).copied();
        let r = r_map.get(&word).copied();
        let winner = if l == r {
            l
        } else if l == b {
            r
        } else if r == b {
            l
        } else {
            match (l, r) {
                (Some(lv), Some(rv)) => Some(lv.max(rv)),
                (Some(lv), None) => Some(lv),
                (None, Some(rv)) => Some(rv),
                (None, None) => None,
            }
        };
        if let Some(ts) = winner {
            if ts > 0 {
                out.push(RecentWordEntry {
                    word,
                    last_used_sec: ts,
                });
            }
        }
    }
    personal_intel::canonical_recent_words(&out)
}

/// 3-way set merge for `auto-blocked`.
pub fn merge_string_set(base: &[String], local: &[String], remote: &[String]) -> Vec<String> {
    let b_set: HashSet<String> = personal_intel::canonical_blocked_words(base)
        .into_iter()
        .collect();
    let l_set: HashSet<String> = personal_intel::canonical_blocked_words(local)
        .into_iter()
        .collect();
    let r_set: HashSet<String> = personal_intel::canonical_blocked_words(remote)
        .into_iter()
        .collect();
    let mut all: HashSet<String> = HashSet::new();
    all.extend(b_set.iter().cloned());
    all.extend(l_set.iter().cloned());
    all.extend(r_set.iter().cloned());
    let mut out = Vec::new();
    for item in all {
        let in_b = b_set.contains(&item);
        let in_l = l_set.contains(&item);
        let in_r = r_set.contains(&item);
        let keep = match (in_b, in_l, in_r) {
            (_, true, true) => true,
            (false, true, false) => true,
            (false, false, true) => true,
            _ => false,
        };
        if keep {
            out.push(item);
        }
    }
    personal_intel::canonical_blocked_words(&out)
}

/// 3-way set merge for `auto-quick-phrases`.
pub fn merge_quick_phrases(
    base: &[QuickPhrase],
    local: &[QuickPhrase],
    remote: &[QuickPhrase],
) -> Vec<QuickPhrase> {
    let to_set = |items: &[QuickPhrase]| -> HashSet<(String, String)> {
        quick_phrases::canonical(items)
            .into_iter()
            .map(|p| (p.title, p.text))
            .collect()
    };
    let b_set = to_set(base);
    let l_set = to_set(local);
    let r_set = to_set(remote);
    let mut all: HashSet<(String, String)> = HashSet::new();
    all.extend(b_set.iter().cloned());
    all.extend(l_set.iter().cloned());
    all.extend(r_set.iter().cloned());
    let mut out = Vec::new();
    for key in all {
        let in_b = b_set.contains(&key);
        let in_l = l_set.contains(&key);
        let in_r = r_set.contains(&key);
        let keep = match (in_b, in_l, in_r) {
            (_, true, true) => true,
            (false, true, false) => true,
            (false, false, true) => true,
            _ => false,
        };
        if keep {
            out.push(QuickPhrase {
                title: key.0,
                text: key.1,
            });
        }
    }
    quick_phrases::canonical(&out)
}

/// Dispatches 3-way merge for any Sync v2.1 intelligence shard using canonical UTF-8 text.
pub fn merge_intel_shard_text(shard_id: &str, base: &str, local: &str, remote: &str) -> String {
    match shard_id {
        PAIRS_ZH_SHARD_ID => {
            let b = personal_intel::parse_word_pairs(base);
            let l = personal_intel::parse_word_pairs(local);
            let r = personal_intel::parse_word_pairs(remote);
            personal_intel::format_word_pairs(&merge_word_pairs(&b, &l, &r))
        }
        EN_LEARNED_SHARD_ID => {
            let b = personal_intel::parse_english_learned(base);
            let l = personal_intel::parse_english_learned(local);
            let r = personal_intel::parse_english_learned(remote);
            personal_intel::format_english_learned(&merge_english_learned(&b, &l, &r))
        }
        RECENT_SHARD_ID => {
            let b = personal_intel::parse_recent_words(base);
            let l = personal_intel::parse_recent_words(local);
            let r = personal_intel::parse_recent_words(remote);
            personal_intel::format_recent_words(&merge_recent_words(&b, &l, &r))
        }
        BLOCKED_SHARD_ID => {
            let b = personal_intel::parse_blocked_words(base);
            let l = personal_intel::parse_blocked_words(local);
            let r = personal_intel::parse_blocked_words(remote);
            personal_intel::format_blocked_words(&merge_string_set(&b, &l, &r))
        }
        QUICK_PHRASES_SHARD_ID => {
            let b = quick_phrases::decode(base);
            let l = quick_phrases::decode(local);
            let r = quick_phrases::decode(remote);
            personal_intel::format_quick_phrases(&merge_quick_phrases(&b, &l, &r))
        }
        _ => String::new(),
    }
}

fn index_by_key(entries: &[UserWordEntry]) -> HashMap<String, UserWordEntry> {
    let mut map = HashMap::with_capacity(entries.len());
    for entry in entries {
        if let Some(norm) = user_words::normalize_entry(entry) {
            let key = format!("{}\t{}", norm.word, norm.pinyin);
            map.entry(key)
                .and_modify(|old: &mut UserWordEntry| {
                    if norm.count > old.count {
                        old.count = norm.count;
                    }
                })
                .or_insert(norm);
        }
    }
    map
}
