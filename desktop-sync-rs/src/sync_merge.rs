// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::{HashMap, HashSet};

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
                let count = if le.count == re.count {
                    le.count
                } else if le.count == be.count {
                    re.count
                } else if re.count == be.count {
                    le.count
                } else {
                    let sum = (be.count as i64)
                        + ((le.count - be.count).max(0) as i64)
                        + ((re.count - be.count).max(0) as i64);
                    sum.clamp(1, MAX_COUNT as i64) as i32
                };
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
