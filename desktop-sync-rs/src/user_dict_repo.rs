// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::PathBuf;

use crate::error::{Result, SyncError};
use crate::han_variant;
use crate::paths;
use crate::sync_shards::{self, SyncDictManifest, SyncLocalDelta, SyncManifest, SyncMeta};
use crate::user_words::{self, UserWordEntry, MAX_COUNT};

pub const SOURCE_DOWNLOAD: &str = "download";
pub const SOURCE_IMPORT: &str = "import";
pub const SOURCE_USER: &str = "user";

const HAN_MARKER: &str = "han_variants.v1";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Dictionary {
    pub id: String,
    pub title: String,
    pub summary: String,
    pub license: String,
    pub source: String,
    pub enabled: bool,
    pub count: usize,
    pub bytes: u64,
}

#[derive(Debug, Clone)]
pub struct DictionaryMeta {
    pub id: String,
    pub title: String,
    pub summary: String,
    pub license: String,
    pub source: String,
}

#[derive(Debug, Clone, Default)]
pub struct Summary {
    pub manual: usize,
    pub learned: usize,
    pub imported: usize,
    pub imported_words: usize,
    pub dictionaries: usize,
    pub enabled_dictionaries: usize,
    pub dictionary_words: usize,
}

pub struct UserDictRepository {
    root: PathBuf,
}

impl UserDictRepository {
    pub fn new(root: PathBuf) -> Self {
        let _ = fs::create_dir_all(&root);
        let repo = Self { root };
        repo.migrate_legacy();
        repo.migrate_han_variants();
        repo
    }

    fn base_file(&self) -> PathBuf {
        self.root.join("user_words.txt")
    }

    fn learned_file(&self) -> PathBuf {
        self.root.join("learned.txt")
    }

    fn dicts_dir(&self) -> PathBuf {
        self.root.join("dicts")
    }

    fn manifest_file(&self) -> PathBuf {
        self.root.join("dicts.tsv")
    }

    fn dictionary_file(&self, id: &str) -> PathBuf {
        self.dicts_dir().join(format!("{}.txt", id))
    }

    pub fn base_entries(&self) -> Vec<UserWordEntry> {
        read_entries(&self.base_file())
    }

    pub fn learned_entries(&self) -> Vec<UserWordEntry> {
        read_entries(&self.learned_file())
    }

    pub fn save_base(&self, entries: &[UserWordEntry]) -> Result<()> {
        paths::write_text(&self.base_file(), &user_words::format_entries(entries), false)?;
        Ok(())
    }

    pub fn save_learned_entries(&self, entries: &[UserWordEntry]) -> Result<()> {
        paths::write_text(
            &self.learned_file(),
            &user_words::format_entries(entries),
            false,
        )?;
        Ok(())
    }

    pub fn own_entries(&self) -> Vec<UserWordEntry> {
        let mut all = self.base_entries();
        all.extend(self.learned_entries());
        user_words::merge_entries(all)
    }

    pub fn dictionaries(&self) -> Vec<Dictionary> {
        let mf = self.manifest_file();
        if !mf.is_file() {
            return Vec::new();
        }
        let Ok(content) = fs::read_to_string(&mf) else {
            return Vec::new();
        };
        let mut result = Vec::new();
        for line in content.lines() {
            if line.trim().is_empty() {
                continue;
            }
            let fields: Vec<&str> = line.split('\t').collect();
            if fields.len() < 7 {
                continue;
            }
            let id = fields[0];
            if !self.dictionary_file(id).is_file() {
                continue;
            }
            let (source, offset) = if fields.len() >= 8 {
                (fields[4].to_string(), 1usize)
            } else {
                (SOURCE_DOWNLOAD.to_string(), 0usize)
            };
            result.push(Dictionary {
                id: id.to_string(),
                title: fields[1].to_string(),
                summary: fields[2].to_string(),
                license: fields[3].to_string(),
                source,
                enabled: fields[4 + offset] == "1",
                count: fields[5 + offset].parse::<usize>().unwrap_or(0),
                bytes: fields[6 + offset].parse::<u64>().unwrap_or(0),
            });
        }
        result
    }

    pub fn imported_dictionaries(&self) -> Vec<Dictionary> {
        self.dictionaries()
            .into_iter()
            .filter(|d| d.source == SOURCE_USER)
            .collect()
    }

    pub fn read_dictionary(&self, id: &str) -> Vec<UserWordEntry> {
        let file = self.dictionary_file(id);
        if !file.is_file() {
            return Vec::new();
        }
        match fs::read_to_string(&file) {
            Ok(text) => user_words::parse_auto(&text),
            Err(_) => Vec::new(),
        }
    }

    pub fn imported_entries(&self) -> Vec<UserWordEntry> {
        let dicts: Vec<Dictionary> = self
            .imported_dictionaries()
            .into_iter()
            .filter(|d| d.enabled)
            .collect();
        if dicts.is_empty() {
            return Vec::new();
        }
        if dicts.len() == 1 {
            return self.read_dictionary(&dicts[0].id);
        }
        let mut all = Vec::new();
        for d in &dicts {
            all.extend(self.read_dictionary(&d.id));
        }
        user_words::canonical_entries(all)
    }

    pub fn user_entries(&self) -> Vec<UserWordEntry> {
        let imports = self.imported_entries();
        let own = self.own_entries();
        if own.is_empty() {
            return imports;
        }
        if imports.is_empty() {
            return own;
        }
        let mut own_map: HashMap<String, UserWordEntry> = HashMap::with_capacity(own.len());
        let mut own_order: Vec<String> = Vec::with_capacity(own.len());
        for entry in own {
            let key = format!("{}\t{}", entry.word, entry.pinyin);
            if !own_map.contains_key(&key) {
                own_order.push(key.clone());
            }
            own_map.insert(key, entry);
        }
        let mut merged = Vec::with_capacity(imports.len() + own_map.len());
        for entry in imports {
            let key = format!("{}\t{}", entry.word, entry.pinyin);
            if let Some(extra) = own_map.remove(&key) {
                let total = (entry.count as i64 + extra.count as i64).min(MAX_COUNT as i64) as i32;
                merged.push(UserWordEntry {
                    word: entry.word,
                    pinyin: entry.pinyin,
                    count: total,
                });
            } else {
                merged.push(entry);
            }
        }
        for key in own_order {
            if let Some(entry) = own_map.remove(&key) {
                merged.push(entry);
            }
        }
        merged
    }

    pub fn user_text(&self) -> String {
        user_words::format_entries(&self.user_entries())
    }

    pub fn import_entries(&self, entries: Vec<UserWordEntry>, replace: bool) -> Result<usize> {
        let incoming = user_words::merge_entries(entries);
        if incoming.is_empty() {
            return Err(SyncError::msg("没有可导入的词条"));
        }
        let count = incoming.len();
        let target = if replace {
            incoming
        } else {
            let mut combined = self.base_entries();
            combined.extend(incoming);
            user_words::merge_entries(combined)
        };
        self.save_base(&target)?;
        Ok(count)
    }

    pub fn install_entries(&self, meta: DictionaryMeta, entries: Vec<UserWordEntry>) -> Result<Dictionary> {
        let mut parsed = user_words::merge_entries(entries);
        if parsed.is_empty() {
            return Err(SyncError::msg("词库内容为空"));
        }
        parsed.sort_by(user_words::cmp_entry);
        fs::create_dir_all(self.dicts_dir())?;
        let file = self.dictionary_file(&meta.id);
        let text = user_words::format_entries(&parsed);
        paths::write_text(&file, &text, false)?;
        let bytes = fs::metadata(&file).map(|m| m.len()).unwrap_or(0);
        let dictionary = Dictionary {
            id: meta.id.clone(),
            title: meta.title,
            summary: meta.summary,
            license: meta.license,
            source: meta.source,
            enabled: true,
            count: parsed.len(),
            bytes,
        };
        let mut list: Vec<Dictionary> = self
            .dictionaries()
            .into_iter()
            .filter(|d| d.id != meta.id)
            .collect();
        list.push(dictionary.clone());
        self.save_manifest(&list)?;
        Ok(dictionary)
    }

    pub fn summary(&self) -> Summary {
        let all = self.dictionaries();
        let base = self.base_entries();
        let base_keys: HashSet<String> = base
            .iter()
            .map(|e| format!("{}\t{}", e.word, e.pinyin))
            .collect();
        let learned = self
            .learned_entries()
            .iter()
            .filter(|e| !base_keys.contains(&format!("{}\t{}", e.word, e.pinyin)))
            .count();
        let imported: Vec<&Dictionary> = all.iter().filter(|d| d.source == SOURCE_USER).collect();
        let wordlists: Vec<&Dictionary> = all.iter().filter(|d| d.source != SOURCE_USER).collect();
        Summary {
            manual: base.len(),
            learned,
            imported: imported.len(),
            imported_words: imported.iter().filter(|d| d.enabled).map(|d| d.count).sum(),
            dictionaries: wordlists.len(),
            enabled_dictionaries: wordlists.iter().filter(|d| d.enabled).count(),
            dictionary_words: wordlists
                .iter()
                .filter(|d| d.enabled)
                .map(|d| d.count)
                .sum(),
        }
    }

    pub fn sync_manifest(&self, meta: SyncMeta) -> SyncManifest {
        let base = user_words::canonical_entries(self.base_entries());
        let learned = user_words::canonical_entries(self.learned_entries());
        let base_hash = sync_shards::canonical_entries_hash(&base);
        let learned_hash = sync_shards::canonical_entries_hash(&learned);

        let mut dicts_raw = self.imported_dictionaries();
        dicts_raw.sort_by(|a, b| user_words::cmp_utf16(&a.id, &b.id));
        let mut seen = HashSet::new();
        let mut dictionaries = Vec::new();
        for d in dicts_raw {
            if !seen.insert(d.id.clone()) {
                continue;
            }
            let entries = user_words::canonical_entries(self.read_dictionary(&d.id));
            let entries_hash = sync_shards::canonical_entries_hash(&entries);
            dictionaries.push(SyncDictManifest {
                id: d.id,
                title: d.title,
                summary: d.summary,
                license: d.license,
                enabled: d.enabled,
                entries_hash,
            });
        }

        SyncManifest {
            base_hash,
            learned_hash,
            dictionaries,
            meta,
            stats_months: Vec::new(),
            ..Default::default()
        }
    }

    pub fn read_sync_shard(&self, shard_id: &str) -> Vec<UserWordEntry> {
        match shard_id {
            sync_shards::BASE_SHARD_ID => user_words::canonical_entries(self.base_entries()),
            sync_shards::LEARNED_SHARD_ID => user_words::canonical_entries(self.learned_entries()),
            _ => {
                for d in self.imported_dictionaries() {
                    if sync_shards::dict_shard_id(&d.id) == shard_id {
                        return user_words::canonical_entries(self.read_dictionary(&d.id));
                    }
                }
                Vec::new()
            }
        }
    }

    pub fn apply_sync_delta(&self, delta: &SyncLocalDelta) -> Result<()> {
        if !delta.has_changes() {
            return Ok(());
        }
        if let Some(new_base) = &delta.new_base {
            let canonical = user_words::canonical_entries(new_base.clone());
            self.save_base(&canonical)?;
        }
        if let Some(new_learned) = &delta.new_learned {
            let canonical = user_words::canonical_entries(new_learned.clone());
            self.save_learned_entries(&canonical)?;
        }
        if delta.dictionaries_changed {
            let existing_user: HashMap<String, Dictionary> = self
                .imported_dictionaries()
                .into_iter()
                .map(|d| (d.id.clone(), d))
                .collect();
            let wanted: HashSet<&str> = delta.dictionaries.iter().map(|d| d.id.as_str()).collect();
            for id in existing_user.keys() {
                if !wanted.contains(id.as_str()) {
                    let _ = fs::remove_file(self.dictionary_file(id));
                }
            }
            let others: Vec<Dictionary> = self
                .dictionaries()
                .into_iter()
                .filter(|d| d.source != SOURCE_USER)
                .collect();
            let other_ids: HashSet<&str> = others.iter().map(|d| d.id.as_str()).collect();
            fs::create_dir_all(self.dicts_dir())?;
            let mut installed = Vec::with_capacity(delta.dictionaries.len());
            for dict_meta in &delta.dictionaries {
                if dict_meta.id.trim().is_empty()
                    || dict_meta
                        .id
                        .chars()
                        .any(|c| matches!(c, '/' | '\\' | '\t' | '\n'))
                {
                    return Err(SyncError::msg("同步包里的词库 id 不合法"));
                }
                if other_ids.contains(dict_meta.id.as_str()) {
                    return Err(SyncError::msg(format!(
                        "同步包里的词库与本地词库 id 冲突：{}",
                        dict_meta.id
                    )));
                }
                let file = self.dictionary_file(&dict_meta.id);
                let count = if let Some(updated) = delta.updated_dictionaries.get(&dict_meta.id) {
                    let entries = user_words::canonical_entries(updated.clone());
                    paths::write_text(&file, &user_words::format_entries(&entries), false)?;
                    entries.len()
                } else if !file.is_file() {
                    paths::write_text(&file, "", false)?;
                    0
                } else {
                    existing_user
                        .get(&dict_meta.id)
                        .map(|d| d.count)
                        .unwrap_or_else(|| self.read_dictionary(&dict_meta.id).len())
                };
                let bytes = fs::metadata(&file).map(|m| m.len()).unwrap_or(0);
                installed.push(Dictionary {
                    id: dict_meta.id.clone(),
                    title: dict_meta.title.clone(),
                    summary: dict_meta.summary.clone(),
                    license: dict_meta.license.clone(),
                    source: SOURCE_USER.to_string(),
                    enabled: dict_meta.enabled,
                    count,
                    bytes,
                });
            }
            let mut all = others;
            all.extend(installed);
            self.save_manifest(&all)?;
        }
        Ok(())
    }

    fn save_manifest(&self, dictionaries: &[Dictionary]) -> Result<()> {
        let mut text = String::new();
        for item in dictionaries {
            text.push_str(&format!(
                "{}\t{}\t{}\t{}\t{}\t{}\t{}\t{}\n",
                item.id,
                item.title.replace('\t', " "),
                item.summary.replace('\t', " "),
                item.license.replace('\t', " "),
                item.source,
                if item.enabled { "1" } else { "0" },
                item.count,
                item.bytes
            ));
        }
        paths::write_text(&self.manifest_file(), &text, false)?;
        Ok(())
    }

    fn migrate_legacy(&self) {
        let legacy_dir = self.root.join("downloads");
        let legacy_manifest = self.root.join("downloads.tsv");
        if !legacy_dir.is_dir() {
            return;
        }
        let dicts = self.dicts_dir();
        if !dicts.exists() {
            let _ = fs::rename(&legacy_dir, &dicts);
        }
        if !legacy_manifest.is_file() {
            return;
        }
        let mf = self.manifest_file();
        if !mf.exists() {
            if fs::rename(&legacy_manifest, &mf).is_err() {
                if let Ok(content) = fs::read_to_string(&legacy_manifest) {
                    let _ = paths::write_text(&mf, &content, false);
                }
                let _ = fs::remove_file(&legacy_manifest);
            }
        } else {
            let _ = fs::remove_file(&legacy_manifest);
        }
    }

    fn migrate_han_variants(&self) {
        let marker = self.root.join(HAN_MARKER);
        if marker.is_file() {
            return;
        }
        rewrite_simplified(&self.base_file(), user_words::parse_tsv);
        rewrite_simplified(&self.learned_file(), user_words::parse_tsv);
        let mut touched = HashSet::new();
        for d in self.dictionaries() {
            if rewrite_simplified(&self.dictionary_file(&d.id), user_words::parse_auto) {
                touched.insert(d.id);
            }
        }
        if !touched.is_empty() {
            let updated: Vec<Dictionary> = self
                .dictionaries()
                .into_iter()
                .map(|mut d| {
                    if touched.contains(&d.id) {
                        d.bytes = fs::metadata(self.dictionary_file(&d.id))
                            .map(|m| m.len())
                            .unwrap_or(d.bytes);
                    }
                    d
                })
                .collect();
            let _ = self.save_manifest(&updated);
        }
        let _ = paths::write_text(&marker, "1", false);
    }
}

fn read_entries(file: &PathBuf) -> Vec<UserWordEntry> {
    if !file.is_file() {
        return Vec::new();
    }
    match fs::read_to_string(file) {
        Ok(text) => user_words::parse_tsv(&text),
        Err(_) => Vec::new(),
    }
}

fn rewrite_simplified(file: &PathBuf, parse: fn(&str) -> Vec<UserWordEntry>) -> bool {
    if !file.is_file() {
        return false;
    }
    let Ok(text) = fs::read_to_string(file) else {
        return false;
    };
    let changed = text.lines().any(|line| {
        let word = line.split('\t').next().unwrap_or("").trim();
        !word.is_empty() && han_variant::to_simplified(word) != word
    });
    if !changed {
        return false;
    }
    let entries = parse(&text);
    let _ = paths::write_text(file, &user_words::format_entries(&entries), false);
    true
}
