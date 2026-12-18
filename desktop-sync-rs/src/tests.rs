// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::{BTreeMap, HashSet};
use std::path::Path;

use crate::clipboard_sync::{
    self, SyncClipboardEntry, SyncClipboardState, SyncClipboardTombstone,
};
use crate::crypto;
use crate::fuzzy;
use crate::han_variant;
use crate::paths;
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
use crate::user_words::{self, UserWordEntry};
use crate::webdav_client;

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
