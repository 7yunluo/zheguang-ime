// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// 1:1 Rust port of linux/src/core/fuzzy.cpp group list & normalization.

use std::collections::BTreeSet;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FuzzyGroup {
    pub id: &'static str,
    pub label: &'static str,
}

pub const FUZZY_GROUPS: [FuzzyGroup; 11] = [
    FuzzyGroup { id: "zh_z", label: "zh ↔ z" },
    FuzzyGroup { id: "ch_c", label: "ch ↔ c" },
    FuzzyGroup { id: "sh_s", label: "sh ↔ s" },
    FuzzyGroup { id: "n_l", label: "n ↔ l" },
    FuzzyGroup { id: "f_h", label: "f ↔ h" },
    FuzzyGroup { id: "r_l", label: "r ↔ l" },
    FuzzyGroup { id: "ang_an", label: "ang ↔ an" },
    FuzzyGroup { id: "eng_en", label: "eng ↔ en" },
    FuzzyGroup { id: "ing_in", label: "ing ↔ in" },
    FuzzyGroup { id: "iang_ian", label: "iang ↔ ian" },
    FuzzyGroup { id: "uang_uan", label: "uang ↔ uan" },
];

pub fn normalize_fuzzy_ids(ids: &BTreeSet<String>) -> BTreeSet<String> {
    let mut out = BTreeSet::new();
    for g in &FUZZY_GROUPS {
        if ids.contains(g.id) {
            out.insert(g.id.to_string());
        }
    }
    out
}

pub fn ordered_fuzzy_csv(ids: &BTreeSet<String>) -> String {
    let mut parts = Vec::new();
    for g in &FUZZY_GROUPS {
        if ids.contains(g.id) {
            parts.push(g.id);
        }
    }
    parts.join(",")
}
