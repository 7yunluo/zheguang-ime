// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::{BTreeMap, HashSet};
use std::fs;
use std::path::Path;
use std::sync::{Mutex, MutexGuard};

use crate::cli;
use crate::clipboard_sync::{
    self, SyncClipboardEntry, SyncClipboardState, SyncClipboardTombstone,
};
use crate::crypto;
use crate::fuzzy;
use crate::han_variant;
use crate::paths;
use crate::personal_intel;
use crate::pinyin_lexicon;
use crate::quick_phrases;
use crate::rime_bridge;
use crate::rime_codes::{self, Scheme};
use crate::rime_tables;
use crate::sync_bundle;
use crate::sync_merge;
use crate::sync_shards::{self, AutoReadResult, SyncDictManifest, SyncManifest, SyncMeta};
use crate::typing_stats::{
    self, DeviceKey, DeviceTypingStats, KeyPair, TouchPoint, TypingStats, TypingStatsRepository,
    Utf16Key,
};
use crate::user_dict_repo::UserDictRepository;
use crate::user_words::{self, UserWordEntry};
use crate::webdav_client;
use crate::wubi_codes;

#[test]
fn crypto_roundtrip_and_aad_check() {
    let salt = [0x11u8; 16];
    let keys = crypto::derive_keys("secret_password", &salt).unwrap();
    let keys2 = crypto::derive_keys("secret_password", &salt).unwrap();
    assert_eq!(keys, keys2);
    assert_ne!(keys.auth_key, keys.encryption_key);

    let enc = crypto::encrypt_data(&keys.encryption_key, b"hello \xe6\x99\xa2\xe7\x8f\x96", b"auto").unwrap();
    assert_eq!(&enc[..4], b"ZGE1");
    let dec = crypto::decrypt_data(&keys.encryption_key, &enc, b"auto").unwrap();
    assert_eq!(dec, b"hello \xe6\x99\xa2\xe7\x8f\x96");
    assert!(crypto::decrypt_data(&keys.encryption_key, &enc, b"wrong-aad").is_err());

    let txt = crypto::encrypt_text(&keys.encryption_key, "桌面端自动同步").unwrap();
    assert!(!txt.contains('='));
    assert_eq!(crypto::decrypt_text(&keys.encryption_key, &txt).unwrap(), "桌面端自动同步");
}

#[test]
fn han_variant_and_pinyin_lexicon_embedded() {
    assert_eq!(han_variant::to_simplified("繁體測試"), "繁体测试");
    assert_eq!(han_variant::to_simplified("简体测试"), "简体测试");
    assert_eq!(pinyin_lexicon::pinyin("人工智能").as_deref(), Some("ren gong zhi neng"));
    assert_eq!(pinyin_lexicon::pinyin("银行").as_deref(), Some("yin hang"));
}

#[test]
fn three_way_merge_sums_deltas_and_preserves_deletes() {
    let base = vec![
        UserWordEntry::new("词甲", "ci jia", 2),
        UserWordEntry::new("词乙", "ci yi", 1),
    ];
    let local = vec![
        UserWordEntry::new("词甲", "ci jia", 4),
        UserWordEntry::new("词乙", "ci yi", 1),
    ];
    let remote = vec![
        UserWordEntry::new("词甲", "ci jia", 5),
        UserWordEntry::new("词丙", "ci bing", 3),
    ];
    let merged = sync_merge::merge_entries(&base, &local, &remote);
    assert_eq!(merged.len(), 2);
    assert_eq!(merged[0], UserWordEntry::new("词丙", "ci bing", 3));
    assert_eq!(merged[1], UserWordEntry::new("词甲", "ci jia", 7));
}

#[test]
fn manifest_and_shard_roundtrip() {
    let words = vec![
        UserWordEntry::new("人工智能", "ren gong zhi neng", 5),
        UserWordEntry::new("晢珖", "zhe guang", 10),
    ];
    let hash = sync_shards::canonical_entries_hash(&words);
    assert_eq!(hash.len(), 64);
    let encoded = sync_shards::encode_canonical_shard(&words).unwrap();
    let decoded = sync_shards::decode_shard(&encoded).unwrap();
    assert_eq!(decoded, user_words::canonical_entries(words));

    let manifest = SyncManifest {
        base_hash: hash.clone(),
        learned_hash: sync_shards::EMPTY_HASH.to_string(),
        dictionaries: vec![SyncDictManifest {
            id: "user_1".to_string(),
            title: "测试词库".to_string(),
            summary: "摘要".to_string(),
            license: "GPL".to_string(),
            enabled: true,
            entries_hash: hash,
        }],
        meta: SyncMeta {
            created_at: 1_700_000_000_000,
            device: "dev@host".to_string(),
            name: "桌面端自动同步".to_string(),
        },
        stats_months: vec![],
        ..Default::default()
    };
    let zip_bytes = sync_shards::encode_manifest(&manifest).unwrap();
    let read_back = sync_shards::read_auto(&zip_bytes).unwrap();
    match read_back {
        AutoReadResult::Sharded(m) => {
            assert!(m.content_equals(Some(&manifest)));
            assert_eq!(m.fingerprint(), manifest.fingerprint());
            assert_eq!(m.meta.device, "dev@host");
            assert_eq!(m.meta.name, "桌面端自动同步");
        }
        _ => panic!("expected Sharded"),
    }
}

#[test]
fn typing_stats_merge_and_shard_roundtrip() {
    let mut day_a = TypingStats {
        date: "2026-11-18".to_string(),
        committed: 100,
        keystrokes: 220,
        typing_ms: 60_000,
        deletes: 5,
        commits: 30,
        key_counts: BTreeMap::from([(Utf16Key("A".to_string()), 40)]),
        word_counts: BTreeMap::from([(Utf16Key("你好".to_string()), 10)]),
        touches: BTreeMap::from([(Utf16Key("A".to_string()), vec![TouchPoint { x: 50, y: 50 }])]),
        typos: BTreeMap::from([(
            KeyPair {
                typed: "S".to_string(),
                intended: "A".to_string(),
            },
            2,
        )]),
        devices: BTreeMap::from([(
            DeviceKey {
                name: "Xiaomi 18 fold".to_string(),
                device_id: "android-11112222".to_string(),
            },
            DeviceTypingStats {
                committed: 100,
                keystrokes: 220,
                typing_ms: 60_000,
                deletes: 5,
                commits: 30,
                device_id: "android-11112222".to_string(),
            },
        )]),
    };
    let mut day_b = day_a.clone();
    day_a.committed = 150;
    day_a.devices.insert(
        DeviceKey {
            name: "Xiaomi 18 fold".to_string(),
            device_id: "android-11112222".to_string(),
        },
        DeviceTypingStats {
            committed: 150,
            keystrokes: 220,
            typing_ms: 60_000,
            deletes: 5,
            commits: 30,
            device_id: "android-11112222".to_string(),
        },
    );
    day_b.committed = 130;
    day_b.devices.insert(
        DeviceKey {
            name: "B650M AORUS".to_string(),
            device_id: "win-aabbccdd".to_string(),
        },
        DeviceTypingStats {
            committed: 30,
            keystrokes: 60,
            typing_ms: 15_000,
            deletes: 1,
            commits: 10,
            device_id: "win-aabbccdd".to_string(),
        },
    );
    let base = TypingStats {
        committed: 100,
        ..day_a.clone()
    };
    let mut base_fixed = base;
    base_fixed.devices.insert(
        DeviceKey {
            name: "Xiaomi 18 fold".to_string(),
            device_id: "android-11112222".to_string(),
        },
        DeviceTypingStats {
            committed: 100,
            keystrokes: 220,
            typing_ms: 60_000,
            deletes: 5,
            commits: 30,
            device_id: "android-11112222".to_string(),
        },
    );
    let merged = typing_stats::merge_day(Some(&base_fixed), Some(&day_a), Some(&day_b), false).unwrap();
    assert_eq!(merged.committed, 180);
    assert_eq!(
        merged
            .devices
            .get(&DeviceKey {
                name: "Xiaomi 18 fold".to_string(),
                device_id: "android-11112222".to_string(),
            })
            .map(|d| d.committed),
        Some(150)
    );
    assert_eq!(
        merged
            .devices
            .get(&DeviceKey {
                name: "B650M AORUS".to_string(),
                device_id: "win-aabbccdd".to_string(),
            })
            .map(|d| d.committed),
        Some(30)
    );

    let max_merged = typing_stats::merge_day(Some(&base_fixed), Some(&day_a), Some(&day_b), true).unwrap();
    assert_eq!(max_merged.committed, 150);

    let enc = sync_shards::encode_stats_shard(&[merged.clone()]).unwrap();
    let dec = sync_shards::decode_stats_shard(&enc).unwrap();
    assert_eq!(dec, vec![merged.canonical()]);

    // Renamed device with the same device_id merges into one entry in both 3-way and unknownBase modes.
    let mut renamed_local = base_fixed.clone();
    renamed_local.devices.clear();
    renamed_local.devices.insert(
        DeviceKey {
            name: "我的折叠屏".to_string(),
            device_id: "android-11112222".to_string(),
        },
        DeviceTypingStats {
            committed: 140,
            keystrokes: 260,
            typing_ms: 70_000,
            deletes: 6,
            commits: 36,
            device_id: "android-11112222".to_string(),
        },
    );
    let mut remote_old = base_fixed.clone();
    remote_old.devices.insert(
        DeviceKey {
            name: "Xiaomi 18 fold".to_string(),
            device_id: "android-11112222".to_string(),
        },
        DeviceTypingStats {
            committed: 120,
            keystrokes: 240,
            typing_ms: 65_000,
            deletes: 5,
            commits: 32,
            device_id: "android-11112222".to_string(),
        },
    );
    let merged_rename = typing_stats::merge_day(Some(&base_fixed), Some(&renamed_local), Some(&remote_old), false).unwrap();
    assert_eq!(merged_rename.devices.len(), 1);
    assert_eq!(
        merged_rename
            .devices
            .get(&DeviceKey {
                name: "我的折叠屏".to_string(),
                device_id: "android-11112222".to_string(),
            })
            .map(|d| d.committed),
        Some(160)
    );
    let merged_rename_unknown = typing_stats::merge_day(None, Some(&renamed_local), Some(&remote_old), true).unwrap();
    assert_eq!(merged_rename_unknown.devices.len(), 1);
    assert_eq!(
        merged_rename_unknown
            .devices
            .get(&DeviceKey {
                name: "我的折叠屏".to_string(),
                device_id: "android-11112222".to_string(),
            })
            .map(|d| d.committed),
        Some(140)
    );
}

#[test]
fn typing_stats_same_name_distinct_ids_and_unknown_base_rename_dedup() {
    // 1. Two distinct device_ids with the same name on the same day survive merge & shard roundtrip
    let local = TypingStats {
        date: "2026-12-18".to_string(),
        committed: 100,
        keystrokes: 200,
        typing_ms: 30_000,
        deletes: 2,
        commits: 20,
        devices: BTreeMap::from([(
            DeviceKey {
                name: "B650M AORUS".to_string(),
                device_id: "win-11111111".to_string(),
            },
            DeviceTypingStats {
                committed: 100,
                keystrokes: 200,
                typing_ms: 30_000,
                deletes: 2,
                commits: 20,
                device_id: "win-11111111".to_string(),
            },
        )]),
        ..Default::default()
    };
    let remote = TypingStats {
        date: "2026-12-18".to_string(),
        committed: 60,
        keystrokes: 120,
        typing_ms: 18_000,
        deletes: 1,
        commits: 12,
        devices: BTreeMap::from([(
            DeviceKey {
                name: "B650M AORUS".to_string(),
                device_id: "win-22222222".to_string(),
            },
            DeviceTypingStats {
                committed: 60,
                keystrokes: 120,
                typing_ms: 18_000,
                deletes: 1,
                commits: 12,
                device_id: "win-22222222".to_string(),
            },
        )]),
        ..Default::default()
    };
    let merged = typing_stats::merge_day(None, Some(&local), Some(&remote), false).unwrap();
    assert_eq!(merged.devices.len(), 2);
    let enc = sync_shards::encode_stats_shard(&[merged.clone()]).unwrap();
    let dec = sync_shards::decode_stats_shard(&enc).unwrap();
    assert_eq!(dec.len(), 1);
    assert_eq!(dec[0].devices.len(), 2);

    // 2. unknownBase merge deduplicates a renamed+stamped device against its legacy empty-ID twin
    let renamed_with_id = TypingStats {
        date: "2026-12-10".to_string(),
        committed: 500,
        keystrokes: 1000,
        typing_ms: 300_000,
        deletes: 10,
        commits: 100,
        devices: BTreeMap::from([(
            DeviceKey {
                name: "书房台式机".to_string(),
                device_id: "win-11111111".to_string(),
            },
            DeviceTypingStats {
                committed: 500,
                keystrokes: 1000,
                typing_ms: 300_000,
                deletes: 10,
                commits: 100,
                device_id: "win-11111111".to_string(),
            },
        )]),
        ..Default::default()
    };
    let legacy_no_id = TypingStats {
        date: "2026-12-10".to_string(),
        committed: 500,
        keystrokes: 1000,
        typing_ms: 300_000,
        deletes: 10,
        commits: 100,
        devices: BTreeMap::from([(
            DeviceKey {
                name: "B650M AORUS".to_string(),
                device_id: String::new(),
            },
            DeviceTypingStats {
                committed: 500,
                keystrokes: 1000,
                typing_ms: 300_000,
                deletes: 10,
                commits: 100,
                device_id: String::new(),
            },
        )]),
        ..Default::default()
    };
    let deduped = typing_stats::merge_day(None, Some(&renamed_with_id), Some(&legacy_no_id), true).unwrap();
    assert_eq!(deduped.devices.len(), 1);
    assert!(deduped.devices.contains_key(&DeviceKey {
        name: "书房台式机".to_string(),
        device_id: "win-11111111".to_string(),
    }));

    // 3. unknownBase month merge propagates latest day's renamed name onto earlier equal-count days
    let old_day_local = TypingStats {
        date: "2026-12-10".to_string(),
        committed: 500,
        keystrokes: 1000,
        typing_ms: 300_000,
        deletes: 10,
        commits: 100,
        devices: BTreeMap::from([(
            DeviceKey {
                name: "B650M AORUS".to_string(),
                device_id: "win-11111111".to_string(),
            },
            DeviceTypingStats {
                committed: 500,
                keystrokes: 1000,
                typing_ms: 300_000,
                deletes: 10,
                commits: 100,
                device_id: "win-11111111".to_string(),
            },
        )]),
        ..Default::default()
    };
    let new_day_remote = TypingStats {
        date: "2026-12-18".to_string(),
        committed: 120,
        keystrokes: 240,
        typing_ms: 40_000,
        deletes: 2,
        commits: 24,
        devices: BTreeMap::from([(
            DeviceKey {
                name: "书房台式机".to_string(),
                device_id: "win-11111111".to_string(),
            },
            DeviceTypingStats {
                committed: 120,
                keystrokes: 240,
                typing_ms: 40_000,
                deletes: 2,
                commits: 24,
                device_id: "win-11111111".to_string(),
            },
        )]),
        ..Default::default()
    };
    let merged_month = typing_stats::merge_month(
        &[],
        &[old_day_local],
        &[renamed_with_id.clone(), new_day_remote],
        true,
    );
    assert_eq!(merged_month.len(), 2);
    assert!(merged_month[0].devices.contains_key(&DeviceKey {
        name: "书房台式机".to_string(),
        device_id: "win-11111111".to_string(),
    }));

    // 4. sync_own_device_name updates only exact device_id without touching sibling IDs
    let dir = std::env::temp_dir().join(format!("zg_sync_own_{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    let repo = TypingStatsRepository::new(dir.clone());
    repo.apply_month("2026-12", &[merged]).unwrap();
    assert!(repo.sync_own_device_name("win-11111111", "主力电脑").unwrap());
    let after = repo.read("2026-12-18");
    assert_eq!(after.devices.len(), 2);
    assert!(after.devices.contains_key(&DeviceKey {
        name: "主力电脑".to_string(),
        device_id: "win-11111111".to_string(),
    }));
    assert!(after.devices.contains_key(&DeviceKey {
        name: "B650M AORUS".to_string(),
        device_id: "win-22222222".to_string(),
    }));
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn clipboard_codec_and_merge() {
    let state = SyncClipboardState {
        entries: vec![SyncClipboardEntry {
            text: "line1\nline2\t\\end".to_string(),
            mime: "text/plain".to_string(),
            time: 1000,
            device: "linux-1234".to_string(),
            device_name: "Xiaomi 18 fold".to_string(),
        }],
        deleted: vec![SyncClipboardTombstone {
            key_hash: clipboard_sync::key_hash("deleted"),
            deleted_at: 900,
        }],
    };
    let enc = clipboard_sync::encode(&state).unwrap();
    let dec = clipboard_sync::decode(&enc).unwrap();
    assert_eq!(dec, state);
    assert_eq!(dec.entries[0].display_device(), "Xiaomi 18 fold");

    let merged = clipboard_sync::merge(
        &[SyncClipboardEntry {
            text: "deleted".to_string(),
            mime: "text/plain".to_string(),
            time: 850,
            device: "win-1".to_string(),
            device_name: String::new(),
        }],
        &[],
        Some(&state),
        1500,
    );
    assert_eq!(merged.entries.len(), 1);
    assert_eq!(merged.entries[0].text, "line1\nline2\t\\end");
}

#[test]
fn rime_codes_and_fuzzy_and_quick_phrases() {
    let syls = rime_codes::split_pinyin("zhe guang");
    assert_eq!(syls, vec!["zhe", "guang"]);
    assert_eq!(rime_codes::double_code(&syls, Scheme::Xiaohe), "vegl");
    assert_eq!(rime_codes::double_code(&syls, Scheme::Ziranma), "vegd");
    assert_eq!(rime_codes::double_code(&syls, Scheme::Microsoft), "vegd");

    let resolved = rime_tables::resolve(&[
        UserWordEntry::new("晢珖", "zhe guang", 3),
        UserWordEntry::new("抱", "bao", 10),
        UserWordEntry::new("冰", "bing", 10),
    ]);
    assert_eq!(resolved.words.len(), 3);
    let pinyin_rows = rime_tables::rows_for_target(&resolved.words, None);
    assert!(pinyin_rows.iter().any(|r| r.word == "晢珖" && r.code == "zheguang"));
    assert!(pinyin_rows.iter().all(|r| r.code != "vegl" && r.code != "bk"));

    let flypy_rows = rime_tables::rows_for_target(&resolved.words, Some(Scheme::Xiaohe));
    assert!(flypy_rows.iter().any(|r| r.word == "晢珖" && r.code == "vegl"));
    assert!(flypy_rows.iter().any(|r| r.word == "抱" && r.code == "bc"));
    assert!(flypy_rows.iter().any(|r| r.word == "冰" && r.code == "bk"));
    // Xiaohe must never emit Ziranma/Microsoft `bk` for `bao`!
    assert!(!flypy_rows.iter().any(|r| r.word == "抱" && r.code == "bk"));

    let ziranma_rows = rime_tables::rows_for_target(&resolved.words, Some(Scheme::Ziranma));
    assert!(ziranma_rows.iter().any(|r| r.word == "晢珖" && r.code == "vegd"));
    assert!(ziranma_rows.iter().any(|r| r.word == "抱" && r.code == "bk"));
    assert!(!ziranma_rows.iter().any(|r| r.word == "冰" && r.code == "bk"));

    let mut ids = HashSet::new();
    ids.insert("zh_z".to_string());
    let rules = fuzzy::algebra_rules(&ids);
    assert_eq!(rules, vec!["fuzz/^zh/z/", "fuzz/^z([^h])/zh$1/"]);
    let patch = fuzzy::patch(&["erase/^xx$/".to_string(), "abbrev/^([a-z]).+$/$1/".to_string()], &rules).unwrap();
    assert!(patch.contains("    - erase/^xx$/\n    - fuzz/^zh/z/"));

    let phrases = quick_phrases::decode("yx\ttest@example.com\n换行\ta\\nb\n");
    assert_eq!(phrases.len(), 2);
    assert_eq!(phrases[0].title, "yx");
    assert_eq!(phrases[1].text, "a\nb");
}

#[test]
fn java_properties_roundtrip() {
    let text = sync_bundle::format_java_properties(&[
        ("zheguang.sync.format", "2"),
        ("zheguang.sync.device", "user@pc:1=2"),
        ("zheguang.sync.name", "桌面端自动同步"),
    ]);
    let parsed = sync_bundle::parse_java_properties(&text);
    assert_eq!(parsed.get("zheguang.sync.format").map(String::as_str), Some("2"));
    assert_eq!(parsed.get("zheguang.sync.device").map(String::as_str), Some("user@pc:1=2"));
    assert_eq!(parsed.get("zheguang.sync.name").map(String::as_str), Some("桌面端自动同步"));
}

#[test]
fn webdav_propfind_xml_parse() {
    let xml = br#"<?xml version="1.0" encoding="utf-8"?>
    <D:multistatus xmlns:D="DAV:">
      <D:response>
        <D:href>/zheguang/</D:href>
        <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
      </D:response>
      <D:response>
        <D:href>/zheguang/auto-base.zgshard</D:href>
        <D:propstat><D:prop><D:getcontentlength>1234</D:getcontentlength><D:resourcetype/></D:prop></D:propstat>
      </D:response>
    </D:multistatus>"#;
    let entries = webdav_client::parse_propfind_xml(xml).unwrap();
    assert_eq!(entries.len(), 2);
    assert!(entries[0].directory);
    assert_eq!(entries[1].name, "auto-base.zgshard");
    assert!(!entries[1].directory);
    assert_eq!(entries[1].bytes, 1234);
}

#[test]
fn paths_windows_vs_linux_resolution() {
    let uh = Path::new("/home/alice");
    let h_lin = paths::resolve_home(false, |_| None, uh);
    assert_eq!(h_lin, Path::new("/home/alice/.local/share/zheguang"));
    let h_win = paths::resolve_home(
        true,
        |k| if k == "APPDATA" { Some("C:\\Users\\a\\AppData\\Roaming".to_string()) } else { None },
        uh,
    );
    assert!(h_win.to_string_lossy().ends_with("ZheGuang"));
    let c_win = paths::resolve_config_dir(true, |_| None, Path::new("/tmp/zg"), uh);
    assert_eq!(c_win, Path::new("/tmp/zg/config"));
}

#[test]
fn paths_macos_resolution() {
    let uh = Path::new("/Users/alice");
    let h_mac = paths::resolve_home_for(paths::TargetOs::MacOS, |_| None, uh);
    assert_eq!(
        h_mac,
        Path::new("/Users/alice/Library/Application Support/ZheGuang")
    );
    let c_mac = paths::resolve_config_dir_for(paths::TargetOs::MacOS, |_| None, &h_mac, uh);
    assert_eq!(
        c_mac,
        Path::new("/Users/alice/Library/Application Support/ZheGuang/config")
    );
    let h_override = paths::resolve_home_for(
        paths::TargetOs::MacOS,
        |k| {
            if k == "ZHEGUANG_HOME" {
                Some("/tmp/custom_zg".to_string())
            } else {
                None
            }
        },
        uh,
    );
    assert_eq!(h_override, Path::new("/tmp/custom_zg"));
}

#[test]
fn rime_bridge_export_filters_non_manual_single_chars() {
    let entries = vec![
        UserWordEntry::new("鲃", "ba", 2),
        UserWordEntry::new("𬶋", "ju", 2),
        UserWordEntry::new("吧", "ba", 3851),
        UserWordEntry::new("喵", "miao", 5),
        UserWordEntry::new("晢珖", "zhe guang", 9),
    ];
    let manual = vec![UserWordEntry::new("喵", "miao", 5)];
    let (phrase, user) = rime_bridge::filter_export_entries(&entries, &manual);
    assert_eq!(phrase.len(), 1);
    assert_eq!(phrase[0].word, "晢珖");
    let user_words: Vec<&str> = user.iter().map(|e| e.word.as_str()).collect();
    assert_eq!(user_words, vec!["喵", "晢珖"]);
}

#[test]
fn sync_v21_manifest_backward_compat_and_optional_intel_keys() {
    let base_manifest = SyncManifest {
        base_hash: sync_shards::canonical_entries_hash(&[UserWordEntry::new("晢珖", "zhe guang", 2)]),
        meta: SyncMeta {
            created_at: 1_700_000_000_000,
            device: "dev-a".to_string(),
            name: "auto".to_string(),
        },
        ..Default::default()
    };
    let legacy_fp = base_manifest.fingerprint();
    let encoded_v2 = sync_shards::encode_manifest(&base_manifest).unwrap();
    let decoded_v2 = match sync_shards::read_auto(&encoded_v2).unwrap() {
        AutoReadResult::Sharded(m) => m,
        _ => panic!("expected Sharded"),
    };
    assert_eq!(decoded_v2.fingerprint(), legacy_fp);
    assert_eq!(decoded_v2.pairs_zh_hash, sync_shards::EMPTY_HASH);
    assert_eq!(decoded_v2.en_learned_hash, sync_shards::EMPTY_HASH);
    assert_eq!(decoded_v2.recent_hash, sync_shards::EMPTY_HASH);
    assert_eq!(decoded_v2.blocked_hash, sync_shards::EMPTY_HASH);
    assert_eq!(decoded_v2.quick_phrases_hash, sync_shards::EMPTY_HASH);

    let pairs = vec![personal_intel::WordPairEntry::new("我们", "一起", 4)];
    let en = vec![personal_intel::EnglishLearnedEntry::new("GitHub", 3)];
    let recent = vec![personal_intel::RecentWordEntry::new("晢珖", 1_700_000_500)];
    let blocked = vec!["错别字".to_string()];
    let phrases = vec![quick_phrases::QuickPhrase {
        title: "yx".to_string(),
        text: "hello@example.com".to_string(),
    }];

    let mut v21 = base_manifest.clone();
    v21.pairs_zh_hash = personal_intel::word_pairs_hash(&pairs);
    v21.en_learned_hash = personal_intel::english_learned_hash(&en);
    v21.recent_hash = personal_intel::recent_words_hash(&recent);
    v21.blocked_hash = personal_intel::blocked_words_hash(&blocked);
    v21.quick_phrases_hash = personal_intel::quick_phrases_hash(&phrases);

    assert_ne!(v21.fingerprint(), legacy_fp);
    assert_eq!(
        sync_shards::active_shard_ids(&v21).contains(sync_shards::PAIRS_ZH_SHARD_ID),
        true
    );
    assert_eq!(
        sync_shards::active_shard_ids(&v21).contains(sync_shards::EN_LEARNED_SHARD_ID),
        true
    );
    assert_eq!(
        sync_shards::active_shard_ids(&v21).contains(sync_shards::RECENT_SHARD_ID),
        true
    );
    assert_eq!(
        sync_shards::active_shard_ids(&v21).contains(sync_shards::BLOCKED_SHARD_ID),
        true
    );
    assert_eq!(
        sync_shards::active_shard_ids(&v21).contains(sync_shards::QUICK_PHRASES_SHARD_ID),
        true
    );

    let encoded_v21 = sync_shards::encode_manifest(&v21).unwrap();
    let decoded_v21 = match sync_shards::read_auto(&encoded_v21).unwrap() {
        AutoReadResult::Sharded(m) => m,
        _ => panic!("expected Sharded"),
    };
    assert!(decoded_v21.content_equals(Some(&v21)));
    assert_eq!(decoded_v21.fingerprint(), v21.fingerprint());
    assert_eq!(decoded_v21.pairs_zh_hash, v21.pairs_zh_hash);
    assert_eq!(decoded_v21.en_learned_hash, v21.en_learned_hash);
    assert_eq!(decoded_v21.recent_hash, v21.recent_hash);
    assert_eq!(decoded_v21.blocked_hash, v21.blocked_hash);
    assert_eq!(decoded_v21.quick_phrases_hash, v21.quick_phrases_hash);
}

#[test]
fn sync_v21_three_way_merge_all_five_intel_shards() {
    use crate::personal_intel::{EnglishLearnedEntry, RecentWordEntry, WordPairEntry};
    use crate::quick_phrases::QuickPhrase;

    // 1. auto-pairs-zh: 3-way delta-sum merge + Android/Desktop filename normalization
    assert_eq!(
        personal_intel::normalize_pairs_zh_relative_path("word_pairs/zh.tsv"),
        Some(sync_shards::PAIRS_ZH_SHARD_ID)
    );
    assert_eq!(
        personal_intel::normalize_pairs_zh_relative_path("word_pairs_zh.tsv"),
        Some(sync_shards::PAIRS_ZH_SHARD_ID)
    );
    let pairs_b = vec![
        WordPairEntry::new("我们", "一起", 3),
        WordPairEntry::new("今天", "天气", 2),
    ];
    let pairs_l = vec![
        WordPairEntry::new("我们", "一起", 5), // +2
        WordPairEntry::new("今天", "天气", 2), // unchanged
        WordPairEntry::new("开始", "工作", 1), // added locally
    ];
    let pairs_r = vec![
        WordPairEntry::new("我们", "一起", 6), // +3 -> 3 + 2 + 3 = 8
        // ("今天", "天气") deleted remotely while local unchanged -> deleted
        WordPairEntry::new("晚上", "散步", 4), // added remotely
    ];
    let pairs_m = sync_merge::merge_word_pairs(&pairs_b, &pairs_l, &pairs_r);
    assert_eq!(
        pairs_m,
        vec![
            WordPairEntry::new("开始", "工作", 1),
            WordPairEntry::new("我们", "一起", 8),
            WordPairEntry::new("晚上", "散步", 4),
        ]
    );

    // 2. auto-en-learned: 3-way delta-sum merge preserving exact casing
    let en_b = vec![EnglishLearnedEntry::new("GitHub", 2)];
    let en_l = vec![
        EnglishLearnedEntry::new("GitHub", 4), // +2
        EnglishLearnedEntry::new("ZheGuang", 1),
    ];
    let en_r = vec![
        EnglishLearnedEntry::new("GitHub", 5), // +3 -> 7
        EnglishLearnedEntry::new("github", 2), // distinct casing preserved!
    ];
    let en_m = sync_merge::merge_english_learned(&en_b, &en_l, &en_r);
    assert_eq!(
        en_m,
        vec![
            EnglishLearnedEntry::new("GitHub", 7),
            EnglishLearnedEntry::new("ZheGuang", 1),
            EnglishLearnedEntry::new("github", 2),
        ]
    );

    // 3. auto-recent: max-timestamp merge + deletion propagation
    let rec_b = vec![
        RecentWordEntry::new("旧词", 1000),
        RecentWordEntry::new("热词", 2000),
    ];
    let rec_l = vec![
        RecentWordEntry::new("旧词", 1000),
        RecentWordEntry::new("热词", 2500),
        RecentWordEntry::new("本地新词", 3000),
    ];
    let rec_r = vec![
        // "旧词" deleted remotely while unchanged locally -> dropped
        RecentWordEntry::new("热词", 2900), // max(2500, 2900) -> 2900
        RecentWordEntry::new("远端新词", 2800),
    ];
    let rec_m = sync_merge::merge_recent_words(&rec_b, &rec_l, &rec_r);
    assert_eq!(
        rec_m,
        vec![
            RecentWordEntry::new("本地新词", 3000),
            RecentWordEntry::new("热词", 2900),
            RecentWordEntry::new("远端新词", 2800),
        ]
    );

    // 4. auto-blocked: 3-way set merge
    let blk_b = vec!["旧屏蔽".to_string(), "保留屏蔽".to_string()];
    let blk_l = vec!["保留屏蔽".to_string(), "本地屏蔽".to_string()]; // removed 旧屏蔽
    let blk_r = vec![
        "旧屏蔽".to_string(),
        "保留屏蔽".to_string(),
        "远端屏蔽".to_string(),
    ];
    let blk_m = sync_merge::merge_string_set(&blk_b, &blk_l, &blk_r);
    assert_eq!(
        blk_m,
        vec![
            "保留屏蔽".to_string(),
            "本地屏蔽".to_string(),
            "远端屏蔽".to_string(),
        ]
    );

    // 5. auto-quick-phrases: 3-way set merge (including multiline escaping)
    let qp_b = vec![QuickPhrase {
        title: "old".to_string(),
        text: "drop me".to_string(),
    }];
    let qp_l = vec![QuickPhrase {
        title: "sig".to_string(),
        text: "Line1\nLine2".to_string(),
    }];
    let qp_r = vec![
        QuickPhrase {
            title: "old".to_string(),
            text: "drop me".to_string(),
        },
        QuickPhrase {
            title: "yx".to_string(),
            text: "me@example.com".to_string(),
        },
    ];
    let qp_m = sync_merge::merge_quick_phrases(&qp_b, &qp_l, &qp_r);
    assert_eq!(
        qp_m,
        vec![
            QuickPhrase {
                title: "sig".to_string(),
                text: "Line1\nLine2".to_string(),
            },
            QuickPhrase {
                title: "yx".to_string(),
                text: "me@example.com".to_string(),
            },
        ]
    );
}

#[test]
fn sync_v21_reconcile_with_intel_and_repo_roundtrip() {
    use crate::personal_intel::{
        EnglishLearnedEntry, PersonalIntelRepository, RecentWordEntry, WordPairEntry,
    };
    use crate::quick_phrases::QuickPhrase;
    use std::collections::HashMap;

    let tmp = std::env::temp_dir().join(format!(
        "zg_sync_v21_test_{}_{}",
        std::process::id(),
        sync_shards::now_millis()
    ));
    let ud = tmp.join("data/userdict");
    let data = tmp.join("data");
    let cfg = tmp.join("config");
    fs::create_dir_all(&ud).unwrap();
    fs::create_dir_all(&cfg).unwrap();

    // Seed settings.conf with unrelated keys + blocked_words, and Android-style word_pairs/zh.tsv
    fs::write(
        cfg.join("settings.conf"),
        "schema=zheguang_flypy\nblocked_words=旧词,测试\nskin_preset=qingci\n",
    )
    .unwrap();
    fs::create_dir_all(data.join("word_pairs")).unwrap();
    fs::write(data.join("word_pairs/zh.tsv"), "我们\t一起\t3\n").unwrap();

    let repo = PersonalIntelRepository::new(ud.clone(), data.clone(), cfg.clone());
    assert_eq!(repo.read_pairs_zh(), vec![WordPairEntry::new("我们", "一起", 3)]);
    assert_eq!(
        repo.read_blocked(),
        vec!["旧词".to_string(), "测试".to_string()]
    );

    // Concurrent reconcile on auto-en-learned while auto-pairs-zh is unchanged
    let base_pairs = personal_intel::format_word_pairs(&[WordPairEntry::new("我们", "一起", 3)]);
    let base_en = personal_intel::format_english_learned(&[EnglishLearnedEntry::new("GitHub", 2)]);
    let local_en = personal_intel::format_english_learned(&[
        EnglishLearnedEntry::new("GitHub", 4),
        EnglishLearnedEntry::new("Rust", 2),
    ]);
    let remote_en = personal_intel::format_english_learned(&[
        EnglishLearnedEntry::new("GitHub", 5),
        EnglishLearnedEntry::new("Kotlin", 3),
    ]);

    let mut base_m = SyncManifest::default();
    base_m.pairs_zh_hash = personal_intel::intel_shard_hash(sync_shards::PAIRS_ZH_SHARD_ID, &base_pairs);
    base_m.en_learned_hash = personal_intel::intel_shard_hash(sync_shards::EN_LEARNED_SHARD_ID, &base_en);

    let mut local_m = base_m.clone();
    local_m.en_learned_hash = personal_intel::intel_shard_hash(sync_shards::EN_LEARNED_SHARD_ID, &local_en);

    let mut remote_m = base_m.clone();
    remote_m.en_learned_hash = personal_intel::intel_shard_hash(sync_shards::EN_LEARNED_SHARD_ID, &remote_en);
    let remote_rec = personal_intel::format_recent_words(&[RecentWordEntry::new("晢珖", 1_700_001_000)]);
    remote_m.recent_hash = personal_intel::intel_shard_hash(sync_shards::RECENT_SHARD_ID, &remote_rec);

    let mut remote_store: HashMap<&str, String> = HashMap::new();
    remote_store.insert(sync_shards::EN_LEARNED_SHARD_ID, remote_en.clone());
    remote_store.insert(sync_shards::RECENT_SHARD_ID, remote_rec.clone());

    let mut fetched = Vec::new();
    let plan = sync_shards::reconcile_with_intel(
        Some(&base_m),
        &local_m,
        Some(&AutoReadResult::Sharded(remote_m)),
        SyncMeta::default(),
        None,
        |_| None,
        |_| Vec::new(),
        |_| Ok(None),
        |_| None,
        |_| Vec::new(),
        |_| Ok(None),
        |id| {
            if id == sync_shards::EN_LEARNED_SHARD_ID {
                Some(base_en.clone())
            } else {
                panic!("should not read unchanged base shard {}", id);
            }
        },
        |id| {
            if id == sync_shards::EN_LEARNED_SHARD_ID {
                local_en.clone()
            } else {
                panic!("should not read unchanged local shard {}", id);
            }
        },
        |id| {
            fetched.push(id.to_string());
            Ok(remote_store.get(id).cloned())
        },
    )
    .unwrap();

    // Unchanged auto-pairs-zh was NOT fetched!
    assert!(!fetched.contains(&sync_shards::PAIRS_ZH_SHARD_ID.to_string()));
    assert!(plan.need_manifest_upload);
    assert_eq!(
        plan.local_delta.new_en_learned,
        Some(vec![
            EnglishLearnedEntry::new("GitHub", 7),
            EnglishLearnedEntry::new("Kotlin", 3),
            EnglishLearnedEntry::new("Rust", 2),
        ])
    );
    assert_eq!(
        plan.local_delta.new_recent,
        Some(vec![RecentWordEntry::new("晢珖", 1_700_001_000)])
    );
    assert!(plan.local_delta.new_pairs_zh.is_none());

    // Apply delta + blocked + quick_phrases and verify settings.conf preservation
    let mut delta = plan.local_delta.clone();
    delta.new_blocked = Some(vec!["屏蔽甲".to_string(), "屏蔽乙".to_string()]);
    delta.new_quick_phrases = Some(vec![QuickPhrase {
        title: "mail".to_string(),
        text: "user@example.com".to_string(),
    }]);
    let qp_changed = repo.apply_sync_delta(&delta).unwrap();
    assert!(qp_changed);
    assert_eq!(repo.read_en_learned().len(), 3);
    assert_eq!(repo.read_recent(), vec![RecentWordEntry::new("晢珖", 1_700_001_000)]);
    assert_eq!(
        repo.read_blocked(),
        vec!["屏蔽乙".to_string(), "屏蔽甲".to_string()]
    );
    let conf_after = fs::read_to_string(cfg.join("settings.conf")).unwrap();
    assert!(conf_after.contains("schema=zheguang_flypy"));
    assert!(conf_after.contains("skin_preset=qingci"));
    assert_eq!(
        repo.read_quick_phrases(),
        vec![QuickPhrase {
            title: "mail".to_string(),
            text: "user@example.com".to_string(),
        }]
    );

    // Cross-platform deterministic SHA-256 vector (asserted identically in Kotlin SyncShardsTest!)
    assert_eq!(
        personal_intel::word_pairs_hash(&[WordPairEntry::new("我们", "一起", 4)]),
        crypto::sha256_hex("我们\t一起\t4\n".as_bytes())
    );
    assert_eq!(
        personal_intel::english_learned_hash(&[EnglishLearnedEntry::new("GitHub", 3)]),
        crypto::sha256_hex("GitHub\t3\n".as_bytes())
    );

    let _ = fs::remove_dir_all(&tmp);
}

static ENV_LOCK: Mutex<()> = Mutex::new(());

struct EnvHomeGuard<'a> {
    _lock: MutexGuard<'a, ()>,
    prev_zheguang_home: Option<std::ffi::OsString>,
    prev_xdg_config_home: Option<std::ffi::OsString>,
    prev_xdg_data_home: Option<std::ffi::OsString>,
    root: std::path::PathBuf,
}

impl<'a> EnvHomeGuard<'a> {
    fn new(tag: &str) -> Self {
        let lock = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let prev_zheguang_home = std::env::var_os("ZHEGUANG_HOME");
        let prev_xdg_config_home = std::env::var_os("XDG_CONFIG_HOME");
        let prev_xdg_data_home = std::env::var_os("XDG_DATA_HOME");
        let root = std::env::temp_dir().join(format!(
            "zg_wubi_sync_{}_{}_{}",
            tag,
            std::process::id(),
            sync_shards::now_millis()
        ));
        let _ = fs::remove_dir_all(&root);
        let xdg_config_home = root.join("xdg_config");
        let xdg_data_home = root.join("xdg_data");
        fs::create_dir_all(&xdg_config_home).unwrap();
        fs::create_dir_all(&xdg_data_home).unwrap();
        // Linux 上 paths::config_dir() 读取 XDG_CONFIG_HOME 而不受 ZHEGUANG_HOME 影响，
        // 必须同时隔离 XDG_CONFIG_HOME / XDG_DATA_HOME，避免测试污染真实用户目录。
        std::env::set_var("ZHEGUANG_HOME", &root);
        std::env::set_var("XDG_CONFIG_HOME", &xdg_config_home);
        std::env::set_var("XDG_DATA_HOME", &xdg_data_home);
        Self {
            _lock: lock,
            prev_zheguang_home,
            prev_xdg_config_home,
            prev_xdg_data_home,
            root,
        }
    }
}

impl Drop for EnvHomeGuard<'_> {
    fn drop(&mut self) {
        fn restore_env(key: &str, prev: &Option<std::ffi::OsString>) {
            match prev {
                Some(v) => std::env::set_var(key, v),
                None => std::env::remove_var(key),
            }
        }
        restore_env("ZHEGUANG_HOME", &self.prev_zheguang_home);
        restore_env("XDG_CONFIG_HOME", &self.prev_xdg_config_home);
        restore_env("XDG_DATA_HOME", &self.prev_xdg_data_home);
        let _ = fs::remove_dir_all(&self.root);
    }
}

#[test]
fn env_home_guard_isolates_config_and_quick_phrases_inside_temp_root() {
    let guard = EnvHomeGuard::new("env_isolation");
    assert!(
        paths::home().starts_with(&guard.root),
        "paths::home() escaped temp root: {:?}",
        paths::home()
    );
    assert!(
        paths::config_dir().starts_with(&guard.root),
        "paths::config_dir() escaped temp root: {:?}",
        paths::config_dir()
    );
    assert!(
        paths::quick_phrases_file().starts_with(&guard.root),
        "paths::quick_phrases_file() escaped temp root: {:?}",
        paths::quick_phrases_file()
    );
    assert!(
        paths::sync_config_file().starts_with(&guard.root),
        "paths::sync_config_file() escaped temp root: {:?}",
        paths::sync_config_file()
    );
    #[cfg(target_os = "linux")]
    assert_eq!(
        paths::config_dir(),
        guard.root.join("xdg_config").join("zheguang")
    );
}

fn push_varint(buf: &mut Vec<u8>, mut v: usize) {
    loop {
        let byte = (v & 0x7f) as u8;
        v >>= 7;
        if v == 0 {
            buf.push(byte);
            break;
        }
        buf.push(byte | 0x80);
    }
}

fn build_leveldb_log(records: &[(&str, &str)]) -> Vec<u8> {
    let mut payload = Vec::new();
    payload.extend_from_slice(&1u64.to_le_bytes());
    payload.extend_from_slice(&(records.len() as u32).to_le_bytes());
    for (k, v) in records {
        payload.push(1u8); // kTypeValue
        push_varint(&mut payload, k.len());
        payload.extend_from_slice(k.as_bytes());
        push_varint(&mut payload, v.len());
        payload.extend_from_slice(v.as_bytes());
    }
    let mut log = Vec::with_capacity(7 + payload.len());
    log.extend_from_slice(&0u32.to_le_bytes());
    log.extend_from_slice(&(payload.len() as u16).to_le_bytes());
    log.push(1u8); // kFullType
    log.extend_from_slice(&payload);
    log
}

#[test]
fn wubi_codes_encode_phrase_rules() {
    // 2-char phrase: c0[..2] + c1[..2]
    assert_eq!(wubi_codes::encode_phrase("中国").as_deref(), Some("khlg"));
    assert_eq!(wubi_codes::encode_phrase("我们").as_deref(), Some("trwu"));

    // 3-char phrase: c0[..1] + c1[..1] + c2[..2]
    assert_eq!(wubi_codes::encode_phrase("计算机").as_deref(), Some("ytsm"));

    // 4-char phrase: c0[..1] + c1[..1] + c2[..1] + c3[..1]
    assert_eq!(
        wubi_codes::encode_phrase("人工智能").as_deref(),
        Some("watc")
    );

    // 5+-char phrase: c0[..1] + c1[..1] + c2[..1] + clast[..1]
    assert_eq!(
        wubi_codes::encode_phrase("中华人民共和国").as_deref(),
        Some("kwwl")
    );
    let long_code = wubi_codes::encode_phrase("五笔字型输入法").unwrap();
    assert_eq!(long_code.len(), 4);
    assert!(long_code.bytes().all(|b| (b'a'..=b'y').contains(&b)));
    assert_eq!(
        long_code,
        format!(
            "{}{}{}{}",
            &wubi_codes::char_code('五').unwrap()[..1],
            &wubi_codes::char_code('笔').unwrap()[..1],
            &wubi_codes::char_code('字').unwrap()[..1],
            &wubi_codes::char_code('法').unwrap()[..1],
        )
    );

    // Single characters MUST NEVER be encoded (preserve 1st/2nd/3rd-level short codes)
    for single in ["一", "工", "我", "的", "中", "国"] {
        assert_eq!(
            wubi_codes::encode_phrase(single),
            None,
            "single char {} must not be encoded",
            single
        );
    }

    // Empty, ASCII, mixed Han+ASCII, punctuation, whitespace MUST return None
    for invalid in ["", "hello", "a", "ggtt", "中文a", "VSCode中文", "你好！", "中国 "] {
        assert_eq!(
            wubi_codes::encode_phrase(invalid),
            None,
            "non-pure-Han input {:?} must return None",
            invalid
        );
    }
}

#[test]
fn rime_bridge_exported_table_files_includes_wubi86() {
    let files = rime_bridge::exported_table_files();
    assert_eq!(files.len(), (rime_tables::TABLE_TARGETS.len() + 1) * 2);
    for suffix in ["pinyin", "flypy", "ziranma", "microsoft", "wubi86"] {
        assert!(files.contains(&format!("custom_phrase_{}.txt", suffix)));
        assert!(files.contains(&format!("zheguang_synced_{}.txt", suffix)));
    }
}

#[test]
fn rime_bridge_export_and_quick_phrase_wubi86_without_single_chars() {
    let _guard = EnvHomeGuard::new("export");
    paths::ensure_layout().unwrap();
    let repo = UserDictRepository::new(paths::user_dict_root());

    // Manual base includes a manual single char ("我") plus multi-char phrases and a polyphonic phrase.
    repo.save_base(&[
        UserWordEntry::new("我", "wo", 10),
        UserWordEntry::new("一", "yi", 20),
        UserWordEntry::new("中国", "zhong guo", 8),
        UserWordEntry::new("计算机", "ji suan ji", 4),
        UserWordEntry::new("银行", "yin hang", 5),
        UserWordEntry::new("银行", "yin xing", 2),
        UserWordEntry::new("VSCode", "vscode", 3),
    ])
    .unwrap();
    repo.save_learned_entries(&[
        UserWordEntry::new("的", "de", 50),
        UserWordEntry::new("人工智能", "ren gong zhi neng", 6),
        UserWordEntry::new("中华人民共和国", "zhong hua ren min gong he guo", 3),
    ])
    .unwrap();

    // Write quick phrases covering: multi-char Han label, 2-char ASCII label,
    // 1-char ASCII label (must skip in Wubi), 1-char Han label (must skip in Wubi),
    // empty-title multi-char Han content fallback, and multiline (must skip).
    let qp_src = paths::config_dir().join("phrases.tsv");
    fs::write(
        &qp_src,
        "常用邮箱\tme@example.com\n\
         yx\twork@example.com\n\
         a\tsingle-ascii-conflict\n\
         我\tsingle-han-conflict\n\
         \t人工智能\n\
         ml\tline1\\nline2\n",
    )
    .unwrap();

    let mut logs = Vec::new();
    let rc = cli::quick_phrase(
        &[qp_src.to_string_lossy().into_owned()],
        &mut |line| logs.push(line.to_string()),
    )
    .unwrap();
    assert_eq!(rc, 0);

    let qp_wubi = fs::read_to_string(paths::user_dir().join("quick_phrase_wubi86.txt")).unwrap();
    assert!(qp_wubi.contains("#@db_name\tquick_phrase_wubi86\n"));
    let expected_mail_code = wubi_codes::encode_phrase("常用邮箱").unwrap();
    assert!(qp_wubi.contains(&format!("me@example.com\t{}\t100\n", expected_mail_code)));
    assert!(qp_wubi.contains("work@example.com\tyx\t100\n"));
    assert!(qp_wubi.contains("人工智能\twatc\t100\n"));
    assert!(!qp_wubi.contains("single-ascii-conflict"));
    assert!(!qp_wubi.contains("single-han-conflict"));
    assert!(!qp_wubi.contains("line1"));

    let mut export_logs = Vec::new();
    let total = rime_bridge::export(&repo, &mut |line| export_logs.push(line.to_string())).unwrap();
    assert!(total > 0);

    let custom_wubi =
        fs::read_to_string(paths::user_dir().join("custom_phrase_wubi86.txt")).unwrap();
    let synced_wubi =
        fs::read_to_string(paths::user_dir().join("zheguang_synced_wubi86.txt")).unwrap();
    let synced_pinyin =
        fs::read_to_string(paths::user_dir().join("zheguang_synced_pinyin.txt")).unwrap();

    assert!(custom_wubi.contains("#@db_name\tcustom_phrase_wubi86\n"));
    assert!(synced_wubi.contains("#@db_name\tzheguang_synced_wubi86\n"));

    // Multi-char phrases present with Wubi86 codes in BOTH Wubi tables
    for expected in [
        "中国\tkhlg\t8\n",
        "计算机\tytsm\t4\n",
        "人工智能\twatc\t6\n",
        "中华人民共和国\tkwwl\t3\n",
    ] {
        assert!(custom_wubi.contains(expected), "missing {} in custom_phrase_wubi86", expected);
        assert!(synced_wubi.contains(expected), "missing {} in zheguang_synced_wubi86", expected);
    }

    // Quick phrases merged into custom_phrase_wubi86.txt (just like pinyin)
    assert!(custom_wubi.contains("work@example.com\tyx\t100\n"));
    assert!(custom_wubi.contains(&format!("me@example.com\t{}\t100\n", expected_mail_code)));

    // Polyphonic word deduplicated to a single Wubi row with max weight (5)
    let bank_code = wubi_codes::encode_phrase("银行").unwrap();
    let bank_lines: Vec<&str> = synced_wubi
        .lines()
        .filter(|l| l.starts_with("银行\t"))
        .collect();
    assert_eq!(bank_lines, vec![format!("银行\t{}\t5", bank_code)]);

    // ZERO single chars and ZERO ASCII-only words in BOTH Wubi tables
    for (label, content) in [
        ("custom_phrase_wubi86.txt", &custom_wubi),
        ("zheguang_synced_wubi86.txt", &synced_wubi),
    ] {
        for line in content.lines().filter(|l| !l.trim().is_empty() && !l.starts_with('#')) {
            let word = line.split('\t').next().unwrap();
            assert!(
                word.chars().count() >= 2,
                "single-char entry {:?} leaked into {}",
                line,
                label
            );
            assert_ne!(word, "VSCode", "ASCII word leaked into {}", label);
        }
    }

    // Existing pinyin behavior intact: manual single char "我" still exported to zheguang_synced_pinyin.txt
    assert!(synced_pinyin.contains("我\two\t10\n"));
    assert!(synced_pinyin.contains("中国\tzhongguo\t8\n"));
}

#[test]
fn rime_bridge_import_from_rime_sanitizes_wubi_userdb_no_code_leak() {
    let _guard = EnvHomeGuard::new("import");
    paths::ensure_layout().unwrap();
    let repo = UserDictRepository::new(paths::user_dict_root());

    // 1. Mock Wubi86 userdb with raw Wubi codes, single chars, mixed ASCII, duplicate codes,
    //    and a non-lexicon rare phrase.
    let wubi_dir = paths::user_dir().join("zheguang_wubi86_user.userdb");
    fs::create_dir_all(&wubi_dir).unwrap();
    let rare_unresolvable = "\u{2A6A5}\u{2A6A5}"; // 𪚥𪚥 (Ext-B, not in pinyin_lexicon)
    assert_eq!(pinyin_lexicon::pinyin(rare_unresolvable), None);
    let wubi_log = build_leveldb_log(&[
        ("/db_name", "zheguang_wubi86_user"),
        ("ggtt \t五笔", "c=6 d=1.0 t=100"),
        ("watc \t人工智能", "c=4 d=1.0 t=101"),
        ("khlg \t中国", "c=3 d=1.0 t=102"),
        ("khl \t中国", "c=9 d=1.0 t=103"),
        ("trnt \t我", "c=20 d=1.0 t=104"),
        ("ggll \t一", "c=50 d=1.0 t=105"),
        ("iyyy \t测试A", "c=5 d=1.0 t=106"),
        (&format!("xxxx \t{}", rare_unresolvable), "c=2 d=1.0 t=107"),
    ]);
    fs::write(wubi_dir.join("000001.log"), wubi_log).unwrap();

    // 2. Mock Pinyin userdb to confirm existing pinyin import behavior stays 100% intact.
    let pinyin_dir = paths::user_dir().join("zheguang_user.userdb");
    fs::create_dir_all(&pinyin_dir).unwrap();
    let pinyin_log = build_leveldb_log(&[
        ("/db_name", "zheguang_user"),
        ("zhe guang \t晢珖", "c=7 d=1.0 t=200"),
    ]);
    fs::write(pinyin_dir.join("000001.log"), pinyin_log).unwrap();

    let mut logs = Vec::new();
    let added =
        rime_bridge::import_from_rime(&repo, &mut |line| logs.push(line.to_string())).unwrap();
    assert_eq!(added, 4);

    let learned = repo.learned_entries();
    assert!(learned.contains(&UserWordEntry::new("五笔", "wu bi", 6)));
    assert!(learned.contains(&UserWordEntry::new("人工智能", "ren gong zhi neng", 4)));
    assert!(learned.contains(&UserWordEntry::new("中国", "zhong guo", 9)));
    assert!(learned.contains(&UserWordEntry::new("晢珖", "zhe guang", 7)));
    assert_eq!(learned.len(), 4);

    // Verify raw learned.txt on disk has ZERO leaked Wubi codes and ZERO Wubi single chars!
    let learned_text = fs::read_to_string(paths::user_dict_root().join("learned.txt")).unwrap();
    for forbidden in [
        "ggtt",
        "watc",
        "khlg",
        "khl",
        "trnt",
        "ggll",
        "iyyy",
        "xxxx",
        "测试A",
        rare_unresolvable,
    ] {
        assert!(
            !learned_text.contains(forbidden),
            "forbidden token {:?} leaked into learned.txt:\n{}",
            forbidden,
            learned_text
        );
    }
    assert!(!learned.iter().any(|e| e.word == "我" || e.word == "一"));
}

#[test]
fn quick_phrase_cli_aligns_with_android_mixed_and_traditional_titles() {
    let _guard = EnvHomeGuard::new("qp_android_align");
    paths::ensure_layout().unwrap();
    let qp_src = paths::config_dir().join("phrases.tsv");
    fs::write(
        &qp_src,
        "公司\t晢珖輸入法工作室\n\
         我的，QQ\t987654321\n\
         公司 wifi\toffice-5g\n\
         郵箱\tme@example.com\n\
         \t无名称短语\n",
    )
    .unwrap();

    let mut logs = Vec::new();
    let rc = cli::quick_phrase(&[qp_src.to_string_lossy().into_owned()], &mut |l| {
        logs.push(l.to_string())
    })
    .unwrap();
    assert_eq!(rc, 0);

    let qp_pinyin = fs::read_to_string(paths::user_dir().join("quick_phrase_pinyin.txt")).unwrap();
    let qp_flypy = fs::read_to_string(paths::user_dir().join("quick_phrase_flypy.txt")).unwrap();

    // Preserves verbatim Traditional content (not simplified) and encodes mixed/Traditional titles
    assert!(qp_pinyin.contains("晢珖輸入法工作室\tgongsi\t100\n"));
    assert!(qp_pinyin.contains("987654321\twodeqq\t100\n"));
    assert!(qp_pinyin.contains("office-5g\tgongsiwifi\t100\n"));
    assert!(qp_pinyin.contains("me@example.com\tyouxiang\t100\n"));
    assert!(!qp_pinyin.contains("无名称短语"));

    // Double pinyin encodes Han syllables via Xiaohe and keeps ASCII segments verbatim
    assert!(qp_flypy.contains("晢珖輸入法工作室\tgssi\t100\n"));
    assert!(qp_flypy.contains("987654321\twodeqq\t100\n"));
    assert!(qp_flypy.contains("office-5g\tgssiwifi\t100\n"));
    assert!(qp_flypy.contains("me@example.com\tyzxl\t100\n"));

    // Empty phrases.tsv clears all quick_phrase_*.txt cleanly with exit code 0
    fs::write(&qp_src, "").unwrap();
    let rc_empty = cli::quick_phrase(&[qp_src.to_string_lossy().into_owned()], &mut |_| {}).unwrap();
    assert_eq!(rc_empty, 0);
    let qp_pinyin_after =
        fs::read_to_string(paths::user_dir().join("quick_phrase_pinyin.txt")).unwrap();
    assert!(!qp_pinyin_after.contains("me@example.com"));
}

#[test]
fn reconcile_without_intel_preserves_remote_intel_hashes() {
    use crate::personal_intel::WordPairEntry;

    let pairs_hash =
        personal_intel::word_pairs_hash(&[WordPairEntry::new("我们", "一起", 4)]);
    let base_entries = vec![UserWordEntry::new("晢珖", "zhe guang", 2)];
    let base_hash = sync_shards::canonical_entries_hash(&base_entries);

    let mut remote_m = SyncManifest::default();
    remote_m.base_hash = base_hash.clone();
    remote_m.pairs_zh_hash = pairs_hash.clone();

    let mut local_m = SyncManifest::default();
    local_m.base_hash = base_hash;

    let plan = sync_shards::reconcile(
        Some(&remote_m),
        &local_m,
        Some(&AutoReadResult::Sharded(remote_m.clone())),
        SyncMeta::default(),
        None,
        |_| None,
        |_| base_entries.clone(),
        |_| panic!("should not fetch unchanged shard"),
        |_| None,
        |_| Vec::new(),
        |_| panic!("should not fetch unchanged stats shard"),
    )
    .unwrap();

    assert!(!plan.need_manifest_upload);
    assert!(plan.intel_shards_to_upload.is_empty());
    assert!(plan.remote_shards_to_delete.is_empty());
    assert!(plan.base_shards_to_delete.is_empty());
    assert_eq!(plan.merged_manifest.pairs_zh_hash, pairs_hash);
}
