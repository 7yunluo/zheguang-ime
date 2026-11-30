// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashSet;

pub const PATCH_SUFFIX: &str = ".custom.yaml";

pub const VALID_IDS: &[&str] = &[
    "zh_z",
    "ch_c",
    "sh_s",
    "n_l",
    "f_h",
    "r_l",
    "ang_an",
    "eng_en",
    "ing_in",
    "iang_ian",
    "uang_uan",
];

pub fn is_valid_id(id: &str) -> bool {
    VALID_IDS.contains(&id)
}

fn rules_of(id: &str) -> &'static [&'static str] {
    match id {
        "zh_z" => &["derive/^zh/z/", "derive/^z([^h])/zh$1/"],
        "ch_c" => &["derive/^ch/c/", "derive/^c([^h])/ch$1/"],
        "sh_s" => &["derive/^sh/s/", "derive/^s([^h])/sh$1/"],
        "n_l" => &["derive/^n/l/", "derive/^l/n/"],
        "f_h" => &["derive/^f/h/", "derive/^h/f/"],
        "r_l" => &["derive/^r/l/", "derive/^l/r/"],
        "ang_an" => &["derive/(^|[^iu])ang$/$1an/", "derive/(^|[^iu])an$/$1ang/"],
        "eng_en" => &["derive/eng$/en/", "derive/en$/eng/"],
        "ing_in" => &["derive/ing$/in/", "derive/in$/ing/"],
        "iang_ian" => &["derive/iang$/ian/", "derive/ian$/iang/"],
        "uang_uan" => &["derive/uang$/uan/", "derive/uan$/uang/"],
        _ => &[],
    }
}

pub fn algebra_rules(ids: &HashSet<String>) -> Vec<String> {
    let mut out = Vec::new();
    for &id in VALID_IDS {
        if ids.contains(id) {
            for &rule in rules_of(id) {
                out.push(rule.replacen("derive/", "fuzz/", 1));
            }
        }
    }
    out
}

pub fn parse_algebra(schema_text: &str) -> Vec<String> {
    let mut rules = Vec::new();
    let mut in_algebra = false;
    for raw in schema_text.lines() {
        if !in_algebra {
            if raw.trim_end() == "  algebra:" {
                in_algebra = true;
            }
            continue;
        }
        if raw.trim().is_empty() {
            continue;
        }
        let trimmed_start = raw.trim_start();
        let indent = raw.len() - trimmed_start.len();
        if indent < 4 {
            break;
        }
        if let Some(rest) = trimmed_start.strip_prefix("- ") {
            rules.push(rest.trim().to_string());
        }
    }
    rules
}

pub fn patch(base: &[String], rules: &[String]) -> Option<String> {
    if rules.is_empty() {
        return None;
    }
    let insert_at = base
        .iter()
        .position(|r| !r.starts_with("erase/"))
        .unwrap_or(base.len());
    let mut merged = Vec::with_capacity(base.len() + rules.len());
    merged.extend_from_slice(&base[..insert_at]);
    merged.extend_from_slice(rules);
    merged.extend_from_slice(&base[insert_at..]);

    let mut out = String::new();
    out.push_str("# 模糊音补丁：由设置生成，改动后需要重新部署\n");
    out.push_str("patch:\n");
    out.push_str("  speller/algebra:\n");
    for rule in &merged {
        out.push_str("    - ");
        out.push_str(rule);
        out.push('\n');
    }
    Some(out)
}
