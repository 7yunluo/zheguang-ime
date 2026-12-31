// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashSet;
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use crate::error::Result;
use crate::paths;
use crate::pinyin_lexicon;
use crate::rime_tables::{self, RimeRow};
use crate::rime_userdb::{self, DbFile};
use crate::sync_merge;
use crate::user_dict_repo::UserDictRepository;
use crate::user_words;
use crate::wubi_codes;

pub const PHRASE_PREFIX: &str = "custom_phrase";
pub const USER_WORDS_PREFIX: &str = "zheguang_synced";
pub const QUICK_PHRASE_PREFIX: &str = "quick_phrase";

pub fn table_db_name(prefix: &str, suffix: &str) -> String {
    format!("{}_{}", prefix, suffix)
}

pub fn table_file_name(prefix: &str, suffix: &str) -> String {
    format!("{}_{}.txt", prefix, suffix)
}

pub fn exported_table_files() -> Vec<String> {
    let mut files = Vec::with_capacity((rime_tables::TABLE_TARGETS.len() + 1) * 2);
    for target in rime_tables::TABLE_TARGETS {
        files.push(table_file_name(PHRASE_PREFIX, target.suffix));
        files.push(table_file_name(USER_WORDS_PREFIX, target.suffix));
    }
    files.push(table_file_name(PHRASE_PREFIX, rime_tables::WUBI86_SUFFIX));
    files.push(table_file_name(
        USER_WORDS_PREFIX,
        rime_tables::WUBI86_SUFFIX,
    ));
    files
}

const USER_DB_SUFFIX: &str = ".userdb";
const WUBI_USER_DB_PREFIX: &str = "zheguang_wubi";

pub fn is_wubi_user_db_dir(dir: &Path) -> bool {
    dir.file_name()
        .and_then(|n| n.to_str())
        .map(|n| n.to_ascii_lowercase().starts_with(WUBI_USER_DB_PREFIX))
        .unwrap_or(false)
}

/// Converts raw entries read from a Wubi Rime userdb into canonical Pinyin entries.
/// Discards raw Wubi codes completely, keeps only multi-character pure-Han phrases (`>= 2`),
/// and resolves canonical Pinyin via `pinyin_lexicon::pinyin` (skipping unresolvable entries).
pub fn sanitize_wubi_userdb_entries(
    raw_entries: Vec<user_words::UserWordEntry>,
) -> Vec<user_words::UserWordEntry> {
    let mut converted = Vec::with_capacity(raw_entries.len());
    for entry in raw_entries {
        let Some(word) = rime_tables::clean_word(&entry.word) else {
            continue;
        };
        if !wubi_codes::is_pure_han_phrase(&word) {
            continue;
        }
        let Some(pinyin) = pinyin_lexicon::pinyin(&word) else {
            continue;
        };
        converted.push(user_words::UserWordEntry::new(word, pinyin, entry.count));
    }
    user_words::merge_entries(converted)
}

pub fn user_db_dirs() -> Vec<PathBuf> {
    let root = paths::user_dir();
    let Ok(entries) = fs::read_dir(&root) else {
        return Vec::new();
    };
    let mut dirs: Vec<PathBuf> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| {
            p.is_dir()
                && p.file_name()
                    .and_then(|n| n.to_str())
                    .map(|n| n.ends_with(USER_DB_SUFFIX))
                    .unwrap_or(false)
        })
        .collect();
    dirs.sort();
    dirs
}

pub fn import_from_rime(repo: &UserDictRepository, out: &mut dyn FnMut(&str)) -> Result<usize> {
    let dirs = user_db_dirs();
    if dirs.is_empty() {
        out(&format!(
            "没有找到 rime 用户词典目录：{}/zheguang_user{}",
            paths::user_dir().display(),
            USER_DB_SUFFIX
        ));
        return Ok(0);
    }
    let mut entries = Vec::new();
    for dir in dirs {
        let mut db_paths = Vec::new();
        collect_db_files(&dir, &mut db_paths);
        db_paths.sort_by(|a, b| a.file_name().cmp(&b.file_name()));
        let mut files = Vec::new();
        for p in db_paths {
            if let (Some(name), Ok(bytes)) = (p.file_name().and_then(|n| n.to_str()), fs::read(&p))
            {
                files.push(DbFile {
                    name: name.to_string(),
                    bytes,
                });
            }
        }
        if !files.is_empty() {
            let raw = rime_userdb::entries_from_files(&files);
            if is_wubi_user_db_dir(&dir) {
                entries.extend(sanitize_wubi_userdb_entries(raw));
            } else {
                entries.extend(raw);
            }
        }
    }
    let entries = user_words::merge_entries(entries);
    if entries.is_empty() {
        out("rime 用户词典里没有可导入的中文词");
        return Ok(0);
    }
    let mut current_learned = repo.learned_entries();
    current_learned.sort_by(user_words::cmp_entry);
    let merged = sync_merge::merge_entries(&[], &current_learned, &entries);
    if merged == current_learned {
        out(&format!("rime 用户词典里的词都已收录（{} 条）", entries.len()));
        return Ok(0);
    }
    repo.save_learned_entries(&merged)?;
    let added = merged.len().saturating_sub(current_learned.len());
    out(&format!(
        "rime 用户词典并入学习词 {} 条（新增 {} 条）",
        merged.len(),
        added
    ));
    Ok(added)
}

fn collect_db_files(dir: &Path, out: &mut Vec<PathBuf>) {
    let Ok(rd) = fs::read_dir(dir) else {
        return;
    };
    for entry in rd.flatten() {
        let p = entry.path();
        if p.is_dir() {
            collect_db_files(&p, out);
        } else if p.is_file() {
            if let Some(ext) = p.extension().and_then(|e| e.to_str()) {
                let lower = ext.to_ascii_lowercase();
                if matches!(lower.as_str(), "ldb" | "sst" | "log") {
                    out.push(p);
                }
            }
        }
    }
}

/// 过滤导出到 Rime 表的词条：
/// - `custom_phrase_*`（`initial_quality: 5.0`）：不导出任何单字，避免导入/学习词库里的生僻单字压过主词库首选；
/// - `zheguang_synced_*`（`initial_quality: 6.0`）：对齐「自动学习单字锁首」策略，仅显式手动添加的单字保留，
///   自动学习单字与批量导入词库单字一律不导出抢位。
pub fn filter_export_entries(
    entries: &[user_words::UserWordEntry],
    manual_entries: &[user_words::UserWordEntry],
) -> (Vec<user_words::UserWordEntry>, Vec<user_words::UserWordEntry>) {
    let manual_keys: HashSet<(&str, &str)> = manual_entries
        .iter()
        .map(|e| (e.word.trim(), e.pinyin.trim()))
        .collect();
    let mut phrase_entries = Vec::with_capacity(entries.len());
    let mut user_entries = Vec::with_capacity(entries.len());
    for entry in entries {
        let trimmed = entry.word.trim();
        let is_single = trimmed.chars().count() <= 1;
        if !is_single {
            phrase_entries.push(entry.clone());
            user_entries.push(entry.clone());
        } else if manual_keys.contains(&(trimmed, entry.pinyin.trim())) {
            user_entries.push(entry.clone());
        }
    }
    (phrase_entries, user_entries)
}

pub fn export(repo: &UserDictRepository, out: &mut dyn FnMut(&str)) -> Result<usize> {
    let entries = repo.user_entries();
    let manual = repo.base_entries();
    let (phrase_entries, user_entries) = filter_export_entries(&entries, &manual);
    let phrase_resolved = rime_tables::resolve(&phrase_entries);
    let user_resolved = rime_tables::resolve(&user_entries);
    let has_any_quick = rime_tables::TABLE_TARGETS
        .iter()
        .any(|t| paths::user_dir().join(table_file_name(QUICK_PHRASE_PREFIX, t.suffix)).is_file())
        || paths::user_dir()
            .join(table_file_name(
                QUICK_PHRASE_PREFIX,
                rime_tables::WUBI86_SUFFIX,
            ))
            .is_file();
    if entries.is_empty() && !has_any_quick {
        out("用户词库里没有能写进 rime 表的词");
        return Ok(0);
    }
    paths::ensure_dir(&paths::user_dir())?;
    let mut total_rows = 0usize;
    for target in rime_tables::TABLE_TARGETS {
        let quick_rows = quick_phrase_rows(target.suffix);
        let mut phrase_rows = rime_tables::rows_for_target(&phrase_resolved.words, target.scheme);
        phrase_rows.extend(quick_rows.iter().cloned());
        let user_rows = rime_tables::rows_for_target(&user_resolved.words, target.scheme);

        let phrase_db = table_db_name(PHRASE_PREFIX, target.suffix);
        let user_db = table_db_name(USER_WORDS_PREFIX, target.suffix);
        let phrase_path = paths::user_dir().join(table_file_name(PHRASE_PREFIX, target.suffix));
        let user_words_path =
            paths::user_dir().join(table_file_name(USER_WORDS_PREFIX, target.suffix));
        paths::write_text(
            &phrase_path,
            &rime_tables::format_table(&phrase_db, &phrase_rows),
            false,
        )?;
        paths::write_text(
            &user_words_path,
            &rime_tables::format_table(&user_db, &user_rows),
            false,
        )?;
        total_rows += phrase_rows.len() + user_rows.len();
    }

    // Export shared multi-char Han phrases to Wubi86 tables (never single-char entries).
    let wubi_quick_rows = quick_phrase_rows(rime_tables::WUBI86_SUFFIX);
    let wubi_user_rows = rime_tables::rows_for_wubi86(&phrase_entries);
    let mut wubi_phrase_rows = wubi_user_rows.clone();
    wubi_phrase_rows.extend(wubi_quick_rows);

    let wubi_phrase_db = table_db_name(PHRASE_PREFIX, rime_tables::WUBI86_SUFFIX);
    let wubi_user_db = table_db_name(USER_WORDS_PREFIX, rime_tables::WUBI86_SUFFIX);
    let wubi_phrase_path =
        paths::user_dir().join(table_file_name(PHRASE_PREFIX, rime_tables::WUBI86_SUFFIX));
    let wubi_user_path =
        paths::user_dir().join(table_file_name(USER_WORDS_PREFIX, rime_tables::WUBI86_SUFFIX));
    paths::write_text(
        &wubi_phrase_path,
        &rime_tables::format_table(&wubi_phrase_db, &wubi_phrase_rows),
        false,
    )?;
    paths::write_text(
        &wubi_user_path,
        &rime_tables::format_table(&wubi_user_db, &wubi_user_rows),
        false,
    )?;
    total_rows += wubi_phrase_rows.len() + wubi_user_rows.len();

    out(&format!(
        "已按方案写入 {}_* 与 {}_*（共 {} 个方案，{} 行）",
        PHRASE_PREFIX,
        USER_WORDS_PREFIX,
        rime_tables::TABLE_TARGETS.len() + 1,
        total_rows
    ));
    if user_resolved.skipped > 0 {
        out(&format!("有 {} 条推不出拼音，已跳过", user_resolved.skipped));
    }
    Ok(total_rows)
}

fn quick_phrase_rows(suffix: &str) -> Vec<RimeRow> {
    let file = paths::user_dir().join(table_file_name(QUICK_PHRASE_PREFIX, suffix));
    let Ok(content) = fs::read_to_string(&file) else {
        return Vec::new();
    };
    let mut rows = Vec::new();
    for line in content.lines() {
        if line.trim().is_empty() || line.starts_with('#') {
            continue;
        }
        let fields: Vec<&str> = line.split('\t').collect();
        if fields.len() < 3 {
            continue;
        }
        let Ok(weight) = fields[2].trim().parse::<i32>() else {
            continue;
        };
        rows.push(RimeRow {
            word: fields[0].to_string(),
            code: fields[1].to_string(),
            weight,
        });
    }
    rows
}

pub fn resolve_cli_path(cli_path: &str) -> String {
    if !paths::IS_WINDOWS {
        if paths::IS_MACOS && !cli_path.contains('/') && !cli_path.contains('\\') {
            let mut search_dirs: Vec<PathBuf> = Vec::new();
            if let Ok(exe) = env::current_exe() {
                if let Some(parent) = exe.parent() {
                    search_dirs.push(parent.to_path_buf());
                }
            }
            if let Ok(home) = env::var("HOME") {
                if !home.trim().is_empty() {
                    search_dirs.push(
                        PathBuf::from(home)
                            .join("Library/Input Methods/ZheGuang.app/Contents/MacOS"),
                    );
                }
            }
            search_dirs.push(PathBuf::from(
                "/Library/Input Methods/ZheGuang.app/Contents/MacOS",
            ));
            for dir in search_dirs {
                let cand = dir.join(cli_path);
                if cand.is_file() {
                    return cand.to_string_lossy().into_owned();
                }
            }
        }
        return cli_path.to_string();
    }
    if cli_path.contains('/') || cli_path.contains('\\') {
        return cli_path.to_string();
    }
    let names: Vec<String> = if cli_path.to_ascii_lowercase().ends_with(".exe") {
        vec![cli_path.to_string()]
    } else {
        vec![format!("{}.exe", cli_path), cli_path.to_string()]
    };
    let mut search_dirs: Vec<PathBuf> = Vec::new();
    if let Ok(exe) = env::current_exe() {
        if let Some(parent) = exe.parent() {
            search_dirs.push(parent.to_path_buf());
        }
    }
    if let Ok(pf) = env::var("ProgramFiles") {
        if !pf.trim().is_empty() {
            search_dirs.push(PathBuf::from(pf).join("ZheGuang"));
        }
    }
    for dir in search_dirs {
        for name in &names {
            let cand = dir.join(name);
            if cand.is_file() {
                return cand.to_string_lossy().into_owned();
            }
        }
    }
    cli_path.to_string()
}

pub fn deploy(cli_path: &str, out: &mut dyn FnMut(&str)) -> bool {
    let resolved = resolve_cli_path(cli_path);
    match Command::new(&resolved)
        .arg("deploy")
        .stdout(Stdio::inherit())
        .stderr(Stdio::inherit())
        .status()
    {
        Ok(status) if status.success() => {
            out(&format!("已调用 `{} deploy`", resolved));
            true
        }
        Ok(status) => {
            let code = status
                .code()
                .map(|c| format!("退出码 {}", c))
                .unwrap_or_else(|| "异常终止".to_string());
            out(&format!(
                "没跑成 `{} deploy`（{}），稍后手动部署一次",
                resolved, code
            ));
            false
        }
        Err(e) => {
            out(&format!(
                "没跑成 `{} deploy`（{}），稍后手动部署一次",
                resolved, e
            ));
            false
        }
    }
}

pub fn read_shared(name: &str) -> Option<String> {
    let file = paths::shared_dir().join(name);
    if !file.is_file() {
        return None;
    }
    fs::read_to_string(&file).ok()
}

pub fn write_patch(name: &str, content: Option<&str>) -> Result<()> {
    let file = paths::user_dir().join(name);
    match content {
        None => {
            if file.exists() {
                let _ = fs::remove_file(&file);
            }
        }
        Some(text) => {
            paths::ensure_dir(&paths::user_dir())?;
            paths::write_text(&file, text, false)?;
        }
    }
    Ok(())
}
