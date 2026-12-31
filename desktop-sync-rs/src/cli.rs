// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashSet;
use std::env;
use std::fs;
use std::io::{self, Read};
use std::path::{Path, PathBuf};

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use chrono::{Local, TimeZone};

use crate::clipboard_service::ClipboardSyncService;
use crate::cloud_client::CloudClient;
use crate::config::{SyncConfig, SyncMode, SyncStateStore};
use crate::crypto;
use crate::dict_importers;
use crate::error::{Result, SyncError};
use crate::fuzzy;
use crate::han_variant;
use crate::lock::SyncLock;
use crate::paths;
use crate::pinyin_lexicon;
use crate::quick_phrases;
use crate::rime_bridge;
use crate::rime_codes;
use crate::rime_tables::{self, RimeRow};
use crate::sync_service::SyncService;
use crate::sync_shards;
use crate::typing_stats::TypingStatsRepository;
use crate::user_dict_repo::{DictionaryMeta, UserDictRepository, SOURCE_IMPORT};
use crate::user_words::{self, UserWordEntry};
use crate::webdav_client::WebDavClient;
use crate::wubi_codes;

const SCHEMAS: &[&str] = &[
    "zheguang_pinyin",
    "zheguang_flypy",
    "zheguang_ziranma",
    "zheguang_microsoft",
];

const QUICK_PHRASE_WEIGHT: i32 = 100;
const CLOUD_PASSWORD_MIN: usize = 8;

pub fn usage() -> String {
    format!(
        "\
用法：zheguang-sync <命令> [参数]

  init                    建目录并写默认配置
  import <文件...>         识别并导入外部词库 / 用户词库
  export [文件]            导出用户词库为 词<TAB>拼音<TAB>次数
  rime-import             把 rime 自己学的词并入用户词库
  rime-export             按方案生成 rime 的 custom_phrase_*.txt 与 zheguang_synced_*.txt
  fuzzy <组id...|off>      生成模糊音补丁（默认四个拼音方案都写）
  quick-phrase [文件]      把快捷短语转成 rime 表（不给文件时读 stdin）
  config [键=值...]        查看或修改同步配置（密码写进去但不会回显）
  cloud-login [--user 账号] 登录云端同步账号并保存凭据（密码读 ZHEGUANG_SYNC_PASSWORD 或配置）
  cloud-register [--user 账号] 注册云端同步账号并登录
  cloud-logout            退出云端同步账号（保留云端备份）
  webdav-test             测试 WebDAV 连接与目录访问
  sync [--no-deploy]      三路合并同步词库和输入统计
  clipboard-push [-]      把系统剪贴板（或 stdin）推到云端/WebDAV
  clipboard-pull          从云端/WebDAV 拉取最新 1 条写入系统剪贴板
  clipboard-watch         常驻实时监听剪贴板收发（fcitx5 插件调用）
  status                  打印目录、词库条数与上次同步

配置键：mode(none/webdav/cloud) auto clipboard cloud_url cloud_user cloud_password
       webdav_url webdav_user webdav_path webdav_password timeout_seconds cli_path

目录：{}（可用 ZHEGUANG_HOME 改）
配置：{}",
        paths::home().display(),
        paths::sync_config_file().display()
    )
}

pub fn init(out: &mut dyn FnMut(&str)) -> Result<i32> {
    paths::ensure_layout()?;
    let file = paths::sync_config_file();
    if file.is_file() {
        out(&format!("配置文件已存在，保留原样：{}", file.display()));
    } else {
        SyncConfig::write(&file, &SyncConfig::default())?;
        out(&format!("已写默认配置：{}", file.display()));
    }
    out(&format!("home   : {}", paths::home().display()));
    out(&format!("shared : {}", paths::shared_dir().display()));
    out(&format!("user   : {}", paths::user_dir().display()));
    out(&format!("data   : {}", paths::data_dir().display()));
    out("配置里填好 mode / 服务器 / 账号以后就能 sync");
    Ok(0)
}

pub fn import_files(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    if args.is_empty() {
        return Err(SyncError::msg("要给至少一个文件"));
    }
    let repo = UserDictRepository::new(paths::user_dict_root());
    let mut failed = 0usize;
    for path_str in args {
        let path = Path::new(path_str);
        if !path.is_file() {
            out(&format!("{}：文件不存在，跳过", path_str));
            failed += 1;
            continue;
        }
        let file_name = path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| path_str.clone());
        let bytes = fs::read(path)?;
        match dict_importers::sniff(&bytes) {
            None => {
                let (entries, skipped) = pinyin_less_entries(&bytes);
                if entries.is_empty() {
                    out(&format!("{}：认不出格式，跳过", file_name));
                    failed += 1;
                    continue;
                }
                let raw_count = entries.len();
                let added = repo.import_entries(entries, false)?;
                out(&format!(
                    "{}：无拼音词表，{} 条并入用户词库（手动词 {} 条）",
                    file_name, raw_count, added
                ));
                if skipped > 0 {
                    out(&format!("{}：{} 条推不出拼音，已跳过", file_name, skipped));
                }
            }
            Some(sniffed) => {
                if sniffed.entries.is_empty() {
                    out(&format!(
                        "{}：{}，里面没有可用的词条，跳过",
                        file_name, sniffed.format
                    ));
                    failed += 1;
                    continue;
                }
                if sniffed.as_user_words {
                    let raw_count = sniffed.entries.len();
                    let added = repo.import_entries(sniffed.entries, false)?;
                    out(&format!(
                        "{}：{}，{} 条并入用户词库（手动词 {} 条）",
                        file_name, sniffed.format, raw_count, added
                    ));
                } else {
                    let meta = dictionary_meta(path);
                    let dict = repo.install_entries(meta, sniffed.entries)?;
                    out(&format!(
                        "{}：{}，作为词库 {} 安装 {} 条",
                        file_name, sniffed.format, dict.id, dict.count
                    ));
                }
            }
        }
    }
    Ok(if failed > 0 { 1 } else { 0 })
}

fn pinyin_less_entries(bytes: &[u8]) -> (Vec<UserWordEntry>, usize) {
    let Ok(text) = std::str::from_utf8(bytes) else {
        return (Vec::new(), 0);
    };
    if text.contains('\u{FFFD}') {
        return (Vec::new(), 0);
    }
    let body = text.strip_prefix('\u{FEFF}').unwrap_or(text);
    let mut entries = Vec::new();
    let mut skipped = 0usize;
    for line in body.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let word = trimmed.split(['\t', ',']).next().unwrap_or("").trim();
        if word.is_empty() || !word.chars().any(|c| (c as u32) >= 0x80) {
            continue;
        }
        match pinyin_lexicon::pinyin(word) {
            Some(py) => entries.push(UserWordEntry::new(word, py, 1)),
            None => skipped += 1,
        }
    }
    (user_words::merge_entries(entries), skipped)
}

fn dictionary_meta(file: &Path) -> DictionaryMeta {
    let file_name = file
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "imported".to_string());
    let stem = file
        .file_stem()
        .map(|n| n.to_string_lossy().into_owned())
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "imported".to_string());
    let cleaned: String = stem
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || matches!(c, '.' | '_' | '-') {
                c
            } else {
                '-'
            }
        })
        .collect();
    let trimmed = cleaned.trim_matches('-');
    let id: String = if trimmed.is_empty() {
        "imported".to_string()
    } else {
        trimmed.chars().take(64).collect()
    };
    DictionaryMeta {
        id,
        title: stem,
        summary: format!("桌面端导入：{}", file_name),
        license: String::new(),
        source: SOURCE_IMPORT.to_string(),
    }
}

pub fn export(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    let repo = UserDictRepository::new(paths::user_dict_root());
    let text = repo.user_text();
    match args.first() {
        None => {
            print!("{}", text);
            Ok(0)
        }
        Some(target) => {
            let file = PathBuf::from(target);
            paths::write_text(&file, &text, false)?;
            let lines = text.lines().filter(|l| !l.trim().is_empty()).count();
            out(&format!("已导出 {} 条到 {}", lines, file.display()));
            Ok(0)
        }
    }
}

pub fn rime_import(out: &mut dyn FnMut(&str)) -> Result<i32> {
    let repo = UserDictRepository::new(paths::user_dict_root());
    rime_bridge::import_from_rime(&repo, out)?;
    Ok(0)
}

pub fn rime_export(out: &mut dyn FnMut(&str)) -> Result<i32> {
    let repo = UserDictRepository::new(paths::user_dict_root());
    rime_bridge::export(&repo, out)?;
    Ok(0)
}

pub fn fuzzy_cmd(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    if args.is_empty() {
        return Err(SyncError::msg(format!(
            "用法：fuzzy <组id...|off>，组 id 见 {}",
            fuzzy::VALID_IDS.join(", ")
        )));
    }
    if args.len() == 1 && args[0].eq_ignore_ascii_case("off") {
        for &schema in SCHEMAS {
            let file = paths::user_dir().join(format!("{}{}", schema, fuzzy::PATCH_SUFFIX));
            if file.is_file() && fs::remove_file(&file).is_ok() {
                out(&format!("已删掉 {}", file.display()));
            }
        }
        out("模糊音补丁已全部清掉");
        return Ok(0);
    }
    let unknown: Vec<&str> = args
        .iter()
        .map(|s| s.as_str())
        .filter(|s| !fuzzy::is_valid_id(s))
        .collect();
    if !unknown.is_empty() {
        return Err(SyncError::msg(format!(
            "不认识的组 id：{}；可用：{}",
            unknown.join(", "),
            fuzzy::VALID_IDS.join(", ")
        )));
    }
    let id_set: HashSet<String> = args.iter().cloned().collect();
    let rules = fuzzy::algebra_rules(&id_set);
    if rules.is_empty() {
        return Err(SyncError::msg("没有生成任何规则"));
    }
    let mut written = 0usize;
    for &schema in SCHEMAS {
        let Some(base_text) = rime_bridge::read_shared(&format!("{}.schema.yaml", schema)) else {
            out(&format!(
                "找不到 {}，跳过 {}",
                paths::shared_dir()
                    .join(format!("{}.schema.yaml", schema))
                    .display(),
                schema
            ));
            continue;
        };
        let base_rules = fuzzy::parse_algebra(&base_text);
        let patch_text = fuzzy::patch(&base_rules, &rules);
        let patch_name = format!("{}{}", schema, fuzzy::PATCH_SUFFIX);
        rime_bridge::write_patch(&patch_name, patch_text.as_deref())?;
        written += 1;
        out(&format!(
            "已写 {}（{} 条规则）",
            paths::user_dir().join(&patch_name).display(),
            rules.len()
        ));
    }
    if written > 0 {
        out("改完记得重新部署一次 rime（zheguang-cli deploy）");
        Ok(0)
    } else {
        Ok(1)
    }
}

/// 按安卓端 QuickPhraseTyping 口径把短语名称编成指定拼音/双拼方案的编码：
/// - 跳过空白与标点；
/// - 连续 ASCII 字母/数字原样转小写；
/// - 连续汉字段先转简体再查词表拼音（双拼逐音节按方案编码，ASCII 段保留原样）。
fn encode_quick_phrase_title(title: &str, scheme: Option<rime_codes::Scheme>) -> Option<String> {
    let chars: Vec<char> = title.chars().collect();
    let mut code = String::new();
    let mut i = 0usize;
    while i < chars.len() {
        if !chars[i].is_alphanumeric() {
            i += 1;
            continue;
        }
        let ascii = chars[i].is_ascii_alphanumeric();
        let mut end = i + 1;
        while end < chars.len()
            && chars[end].is_alphanumeric()
            && chars[end].is_ascii_alphanumeric() == ascii
        {
            end += 1;
        }
        let part: String = chars[i..end].iter().collect();
        if ascii {
            code.push_str(&part.to_ascii_lowercase());
        } else {
            let simp = han_variant::to_simplified(&part);
            let py = pinyin_lexicon::pinyin(&simp)?;
            for syl in rime_codes::split_pinyin(&py) {
                match scheme {
                    None => code.push_str(&syl),
                    Some(s) => code.push_str(&rime_codes::encode_syllable(&syl, s)),
                }
            }
        }
        i = end;
    }
    if code.is_empty() {
        None
    } else {
        Some(code)
    }
}

pub fn quick_phrase(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    let text = match args.first() {
        None => {
            let mut buf = String::new();
            io::stdin().read_to_string(&mut buf)?;
            buf
        }
        Some(source) => {
            let path = Path::new(source);
            if !path.is_file() {
                return Err(SyncError::msg(format!("{} 不存在", source)));
            }
            fs::read_to_string(path)?
        }
    };
    let phrases = quick_phrases::decode(&text);
    paths::ensure_dir(&paths::user_dir())?;
    if phrases.is_empty() {
        for target in rime_tables::TABLE_TARGETS {
            let db_name =
                rime_bridge::table_db_name(rime_bridge::QUICK_PHRASE_PREFIX, target.suffix);
            let file = paths::user_dir().join(rime_bridge::table_file_name(
                rime_bridge::QUICK_PHRASE_PREFIX,
                target.suffix,
            ));
            paths::write_text(&file, &rime_tables::format_table(&db_name, &[]), false)?;
        }
        let wubi_db = rime_bridge::table_db_name(
            rime_bridge::QUICK_PHRASE_PREFIX,
            rime_tables::WUBI86_SUFFIX,
        );
        let wubi_file = paths::user_dir().join(rime_bridge::table_file_name(
            rime_bridge::QUICK_PHRASE_PREFIX,
            rime_tables::WUBI86_SUFFIX,
        ));
        paths::write_text(&wubi_file, &rime_tables::format_table(&wubi_db, &[]), false)?;
        out("没有读到短语，已清空 quick_phrase_* 表");
        return Ok(0);
    }
    let mut rows_by_target: Vec<Vec<RimeRow>> =
        vec![Vec::new(); rime_tables::TABLE_TARGETS.len()];
    let mut wubi_rows = Vec::new();
    let mut multiline = 0usize;
    let mut no_pinyin = 0usize;
    for phrase in phrases {
        if phrase.text.contains('\n') {
            multiline += 1;
            continue;
        }
        // Rime 表保留原始词面（不做繁转简），仅清理不可放进 TSV 列的制表符与回车
        let word = phrase.text.replace(['\t', '\r', '\n'], " ");
        let word = word.trim().to_string();
        if word.is_empty() {
            continue;
        }
        let title_trimmed = phrase.title.trim();
        if !title_trimmed.is_empty() {
            let mut matched_any = false;
            for (idx, target) in rime_tables::TABLE_TARGETS.iter().enumerate() {
                if let Some(code) = encode_quick_phrase_title(title_trimmed, target.scheme) {
                    rows_by_target[idx].push(RimeRow {
                        word: word.clone(),
                        code,
                        weight: QUICK_PHRASE_WEIGHT,
                    });
                    matched_any = true;
                }
            }
            if !matched_any {
                no_pinyin += 1;
            }
        }

        let wubi_source = if title_trimmed.is_empty() {
            word.as_str()
        } else {
            title_trimmed
        };
        let clean_wubi =
            rime_tables::clean_word(wubi_source).unwrap_or_else(|| wubi_source.to_string());
        if let Some(wubi_code) = wubi_codes::encode_phrase(&clean_wubi) {
            wubi_rows.push(RimeRow {
                word,
                code: wubi_code,
                weight: QUICK_PHRASE_WEIGHT,
            });
        } else if !title_trimmed.is_empty()
            && clean_wubi.len() >= 2
            && clean_wubi.chars().all(|c| c.is_ascii_alphabetic())
        {
            wubi_rows.push(RimeRow {
                word,
                code: clean_wubi.to_ascii_lowercase(),
                weight: QUICK_PHRASE_WEIGHT,
            });
        }
    }
    let mut total_rows = 0usize;
    for (idx, target) in rime_tables::TABLE_TARGETS.iter().enumerate() {
        let rows = &rows_by_target[idx];
        let db_name = rime_bridge::table_db_name(rime_bridge::QUICK_PHRASE_PREFIX, target.suffix);
        let file = paths::user_dir().join(rime_bridge::table_file_name(
            rime_bridge::QUICK_PHRASE_PREFIX,
            target.suffix,
        ));
        paths::write_text(&file, &rime_tables::format_table(&db_name, rows), false)?;
        total_rows += rows.len();
    }
    let wubi_db = rime_bridge::table_db_name(
        rime_bridge::QUICK_PHRASE_PREFIX,
        rime_tables::WUBI86_SUFFIX,
    );
    let wubi_file = paths::user_dir().join(rime_bridge::table_file_name(
        rime_bridge::QUICK_PHRASE_PREFIX,
        rime_tables::WUBI86_SUFFIX,
    ));
    paths::write_text(
        &wubi_file,
        &rime_tables::format_table(&wubi_db, &wubi_rows),
        false,
    )?;
    total_rows += wubi_rows.len();
    out(&format!(
        "已按方案写入 {}_*（共 {} 个方案，{} 行）",
        rime_bridge::QUICK_PHRASE_PREFIX,
        rime_tables::TABLE_TARGETS.len() + 1,
        total_rows
    ));
    if multiline > 0 {
        out(&format!(
            "有 {} 条多行短语已由输入法直接从 phrases.tsv 读取（rime 表跳过）",
            multiline
        ));
    }
    if no_pinyin > 0 {
        out(&format!("有 {} 条短语推不出拼音，已跳过", no_pinyin));
    }
    out(&format!(
        "这些短语也会并进 {}_*，下次 rime-export 就带上",
        rime_bridge::PHRASE_PREFIX
    ));
    Ok(0)
}

pub fn config_cmd(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    paths::ensure_layout()?;
    let file = paths::sync_config_file();
    let mut current = SyncConfig::load(&file);
    let mut changed = false;
    for arg in args {
        let Some((k, v)) = arg.split_once('=') else {
            out(&format!("跳过不识别的参数：{}（要写成 键=值）", arg));
            continue;
        };
        let key = k.trim();
        if key.is_empty() {
            out(&format!("跳过不识别的参数：{}（要写成 键=值）", arg));
            continue;
        }
        let value = v.trim();
        match key {
            "mode" => current.mode = SyncMode::of(value),
            "cloud_url" => current.cloud_url = value.to_string(),
            "cloud_user" => current.cloud_user = value.to_string(),
            "cloud_password" => current.cloud_password = value.to_string(),
            "webdav_url" => current.webdav_url = value.to_string(),
            "webdav_user" => current.webdav_user = value.to_string(),
            "webdav_path" => current.webdav_path = value.to_string(),
            "webdav_password" => current.webdav_password = value.to_string(),
            "timeout_seconds" => {
                if let Ok(n) = value.parse::<i32>() {
                    current.timeout_seconds = n;
                }
            }
            "auto" => {
                current.auto_sync = matches!(
                    value.to_ascii_lowercase().as_str(),
                    "true" | "1" | "yes" | "on"
                );
            }
            "clipboard" => {
                current.clipboard_sync = matches!(
                    value.to_ascii_lowercase().as_str(),
                    "true" | "1" | "yes" | "on"
                );
            }
            "cli_path" => current.cli_path = value.to_string(),
            _ => {
                out(&format!("未知键：{}", key));
                continue;
            }
        }
        changed = true;
    }
    if changed {
        SyncConfig::write(&file, &current)?;
        out(&format!("已写入 {}", file.display()));
    }
    out(&format!("配置：{}", file.display()));
    out(&format!("  模式      : {}", current.mode.as_str()));
    out(&format!(
        "  自动同步  : {}",
        if current.auto_sync {
            "空闲时开"
        } else {
            "关"
        }
    ));
    out(&format!(
        "  同步剪贴板: {}",
        if current.clipboard_sync { "开" } else { "关" }
    ));
    out(&format!(
        "  云端      : {}（账号 {}，密码 {}）",
        current.cloud_url,
        if current.cloud_user.trim().is_empty() {
            "未填"
        } else {
            &current.cloud_user
        },
        masked(&current.cloud_password)
    ));
    out(&format!(
        "  WebDAV    : {}（账号 {}，目录 {}，密码 {}）",
        if current.webdav_url.trim().is_empty() {
            "未填"
        } else {
            &current.webdav_url
        },
        if current.webdav_user.trim().is_empty() {
            "未填"
        } else {
            &current.webdav_user
        },
        current.webdav_path,
        masked(&current.webdav_password)
    ));
    out(&format!("  超时      : {} 秒", current.timeout_seconds));
    out(&format!("  rime 命令行: {}", current.cli_path));
    Ok(0)
}

fn masked(secret: &str) -> &'static str {
    if secret.trim().is_empty() {
        "未填"
    } else {
        "已设置"
    }
}

fn parse_user_flag(args: &[String]) -> Option<String> {
    let mut i = 0;
    while i < args.len() {
        if args[i] == "--user" && i + 1 < args.len() {
            return Some(args[i + 1].clone());
        }
        if let Some(rest) = args[i].strip_prefix("--user=") {
            return Some(rest.to_string());
        }
        i += 1;
    }
    args.iter().find(|a| !a.starts_with('-')).cloned()
}

fn validate_cloud_account(username: &str, password: &str) -> Result<()> {
    let trimmed = username.trim();
    if trimmed.is_empty() {
        return Err(SyncError::msg("账号不能为空"));
    }
    if trimmed.chars().count() > 64 {
        return Err(SyncError::msg("账号太长"));
    }
    if password.chars().count() < CLOUD_PASSWORD_MIN {
        return Err(SyncError::msg(format!(
            "密码至少 {} 位",
            CLOUD_PASSWORD_MIN
        )));
    }
    Ok(())
}

pub async fn cloud_login(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    paths::ensure_layout()?;
    let config_file = paths::sync_config_file();
    let session_file = paths::cloud_session_file();
    let current = SyncConfig::load(&config_file);
    let name = parse_user_flag(args)
        .unwrap_or_else(|| current.cloud_user.clone())
        .trim()
        .to_string();
    let password = env::var(SyncConfig::ENV_PASSWORD)
        .ok()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| current.cloud_password.clone());
    validate_cloud_account(&name, &password)?;

    let cloud_url = if current.cloud_url.trim().is_empty() {
        SyncConfig::DEFAULT_CLOUD_URL.to_string()
    } else {
        current.cloud_url.trim().to_string()
    };
    if cloud_url.is_empty() {
        return Err(SyncError::msg(
            "未配置云端服务器地址，请先运行 zheguang-sync config cloud_url=<服务器地址>",
        ));
    }
    let client = CloudClient::new(&cloud_url, current.timeout_seconds)?;
    let salt_text = client
        .prelogin(&name)
        .await?
        .ok_or_else(|| SyncError::msg("这个账号还没注册过"))?;
    let salt = STANDARD
        .decode(salt_text.as_bytes())
        .map_err(|_| SyncError::msg("账号派生盐损坏"))?;
    let keys = crypto::derive_keys(&password, &salt)?;
    let token = client.login(&name, &keys.auth_key).await?;

    let mut updated = current;
    updated.mode = SyncMode::Cloud;
    updated.cloud_url = cloud_url;
    updated.cloud_user = name.clone();
    updated.cloud_password = password;
    SyncConfig::write(&config_file, &updated)?;
    let session_text = format!(
        "target={}\nsalt={}\ntoken={}\n",
        updated.target_key(),
        salt_text,
        token
    );
    paths::write_text(&session_file, &session_text, true)?;
    out(&format!("登录成功，账号 {}", name));
    Ok(0)
}

pub async fn cloud_register(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    paths::ensure_layout()?;
    let config_file = paths::sync_config_file();
    let session_file = paths::cloud_session_file();
    let current = SyncConfig::load(&config_file);
    let name = parse_user_flag(args)
        .unwrap_or_else(|| current.cloud_user.clone())
        .trim()
        .to_string();
    let password = env::var(SyncConfig::ENV_PASSWORD)
        .ok()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| current.cloud_password.clone());
    validate_cloud_account(&name, &password)?;

    let cloud_url = if current.cloud_url.trim().is_empty() {
        SyncConfig::DEFAULT_CLOUD_URL.to_string()
    } else {
        current.cloud_url.trim().to_string()
    };
    if cloud_url.is_empty() {
        return Err(SyncError::msg(
            "未配置云端服务器地址，请先运行 zheguang-sync config cloud_url=<服务器地址>",
        ));
    }
    let client = CloudClient::new(&cloud_url, current.timeout_seconds)?;
    let salt = crypto::new_salt();
    let salt_text = STANDARD.encode(salt);
    let keys = crypto::derive_keys(&password, &salt)?;
    let token = client.register(&name, &salt_text, &keys.auth_key).await?;

    let mut updated = current;
    updated.mode = SyncMode::Cloud;
    updated.cloud_url = cloud_url;
    updated.cloud_user = name.clone();
    updated.cloud_password = password;
    SyncConfig::write(&config_file, &updated)?;
    let session_text = format!(
        "target={}\nsalt={}\ntoken={}\n",
        updated.target_key(),
        salt_text,
        token
    );
    paths::write_text(&session_file, &session_text, true)?;
    out(&format!("注册成功，已登录 {}", name));
    Ok(0)
}

pub fn cloud_logout(out: &mut dyn FnMut(&str)) -> Result<i32> {
    paths::ensure_layout()?;
    let config_file = paths::sync_config_file();
    let mut current = SyncConfig::load(&config_file);
    current.cloud_password.clear();
    SyncConfig::write(&config_file, &current)?;
    let _ = fs::remove_file(paths::cloud_session_file());
    let _ = fs::remove_file(paths::base_bundle());
    let shards = paths::shards_dir();
    if shards.exists() {
        let _ = fs::remove_dir_all(shards);
    }
    let mut state = SyncStateStore::load(paths::sync_state_file());
    state.reset("")?;
    let clip_state_file = paths::clipboard_state_file();
    if clip_state_file.is_file() {
        if let Ok(content) = fs::read_to_string(&clip_state_file) {
            let cleaned: String = content
                .lines()
                .map(|line| {
                    if line.starts_with("last_cloud_device=") {
                        "last_cloud_device="
                    } else if line.starts_with("last_cloud_time=") {
                        "last_cloud_time=0"
                    } else if line.starts_with("last_cloud_hash=") {
                        "last_cloud_hash="
                    } else if line.starts_with("token=") {
                        "token="
                    } else if line.starts_with("salt=") {
                        "salt="
                    } else {
                        line
                    }
                })
                .collect::<Vec<_>>()
                .join("\n")
                + "\n";
            let _ = paths::write_text(&clip_state_file, &cleaned, true);
        }
    }
    out("已退出云端账号，已有备份不会被删除");
    Ok(0)
}

pub async fn webdav_test(out: &mut dyn FnMut(&str)) -> Result<i32> {
    let cfg = SyncConfig::load(&paths::sync_config_file());
    let url = cfg.webdav_url.trim().to_string();
    let user = cfg.webdav_user.trim().to_string();
    let password = env::var(SyncConfig::ENV_PASSWORD)
        .ok()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| cfg.webdav_password.clone());
    if url.is_empty() || user.is_empty() || password.is_empty() {
        return Err(SyncError::msg("先填服务器、用户名和密码"));
    }
    let client = WebDavClient::new(&url, &user, &password, &cfg.webdav_path, cfg.timeout_seconds)?;
    client.ensure_root().await?;
    let entries = client.list("").await?;
    out(&format!("连接成功，目录里有 {} 项", entries.len()));
    Ok(0)
}

pub async fn sync_cmd(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    let deploy = !args.iter().any(|a| a == "--no-deploy");
    let Some(_lock) = SyncLock::acquire("lock") else {
        out("另一个同步正在跑，这一轮跳过");
        return Ok(1);
    };
    let repo = UserDictRepository::new(paths::user_dict_root());
    let stats_repo = TypingStatsRepository::new(paths::typing_stats_root());
    let cfg = SyncConfig::load(&paths::sync_config_file());
    let mut state = SyncStateStore::load(paths::sync_state_file());
    let mut service = SyncService::new(cfg, &repo, &stats_repo, &mut state, deploy);
    service.run(out).await
}

pub async fn clipboard_push(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    let text = if args.iter().any(|a| a == "-") {
        let mut buf = Vec::new();
        io::stdin().read_to_end(&mut buf)?;
        Some(String::from_utf8_lossy(&buf).into_owned())
    } else {
        None
    };
    let Some(_lock) = SyncLock::acquire("clipboard.lock") else {
        return Ok(0);
    };
    let cfg = SyncConfig::load(&paths::sync_config_file());
    let mut svc = ClipboardSyncService::new(cfg);
    svc.push(text, None, out).await
}

pub async fn clipboard_pull(out: &mut dyn FnMut(&str)) -> Result<i32> {
    let Some(_lock) = SyncLock::acquire("clipboard.lock") else {
        return Ok(0);
    };
    let cfg = SyncConfig::load(&paths::sync_config_file());
    let mut svc = ClipboardSyncService::new(cfg);
    svc.pull(None, out).await
}

pub async fn clipboard_watch(out: &mut dyn FnMut(&str)) -> Result<i32> {
    let cfg = SyncConfig::load(&paths::sync_config_file());
    let mut svc = ClipboardSyncService::new(cfg);
    svc.watch(out).await
}

pub fn status(out: &mut dyn FnMut(&str)) -> Result<i32> {
    let repo = UserDictRepository::new(paths::user_dict_root());
    let stats_repo = TypingStatsRepository::new(paths::typing_stats_root());
    let summary = repo.summary();
    let config = SyncConfig::load(&paths::sync_config_file());
    let state = SyncStateStore::load(paths::sync_state_file());

    out(&format!("home   : {}", paths::home().display()));
    out(&format!("shared : {}", paths::shared_dir().display()));
    out(&format!("user   : {}", paths::user_dir().display()));
    out(&format!("data   : {}", paths::data_dir().display()));
    out(&format!(
        "配置   : {}",
        paths::sync_config_file().display()
    ));
    out(&format!("设备名 : {}", paths::device_name()));
    out(&format!(
        "手动词 {} 条、学习词 {} 条",
        summary.manual, summary.learned
    ));
    out(&format!(
        "导入的用户词库 {} 份 / {} 条",
        summary.imported, summary.imported_words
    ));
    out(&format!(
        "词库 {} 份（启用 {}）/ {} 条",
        summary.dictionaries, summary.enabled_dictionaries, summary.dictionary_words
    ));
    out(&format!("用户词库合计 {} 条", repo.user_entries().len()));
    out(&format!(
        "输入统计 {} 天 / 累计 {} 字",
        stats_repo.dates().len(),
        stats_repo.total_committed()
    ));
    let mode_line = if config.mode == SyncMode::None {
        format!("同步模式 {}", config.mode.as_str())
    } else {
        format!("同步模式 {}（{}）", config.mode.as_str(), config.url())
    };
    out(&mode_line);
    if state.last_at > 0 {
        let from_part = if !state.last_device.trim().is_empty()
            && !state.last_result.contains(&state.last_device)
        {
            format!("（来自 {}）", state.last_device.trim())
        } else {
            String::new()
        };
        out(&format!(
            "上次同步 {}：{}{}",
            format_time(state.last_at),
            state.last_result,
            from_part
        ));
    } else {
        out("上次同步 还没有同步过");
    }
    let base = paths::base_bundle();
    if base.is_file() {
        let fp = fs::read(&base)
            .ok()
            .and_then(|b| sync_shards::read_auto(&b).ok())
            .map(|r| r.manifest().fingerprint());
        let suffix = match fp {
            Some(f) => format!("（{}）", &f[..12.min(f.len())]),
            None => "（读不出来）".to_string(),
        };
        out(&format!("基线   : {}{}", base.display(), suffix));
    } else {
        out("基线   : 还没有（还没同步过）");
    }
    out(&format!("rime 表：{}", table_summary()));
    Ok(0)
}

fn table_summary() -> String {
    let mut names = rime_bridge::exported_table_files();
    for target in rime_tables::TABLE_TARGETS {
        names.push(rime_bridge::table_file_name(
            rime_bridge::QUICK_PHRASE_PREFIX,
            target.suffix,
        ));
    }
    names.push(rime_bridge::table_file_name(
        rime_bridge::QUICK_PHRASE_PREFIX,
        rime_tables::WUBI86_SUFFIX,
    ));
    names
        .iter()
        .map(|name| {
            let file = paths::user_dir().join(name);
            if file.is_file() {
                let rows = fs::read_to_string(&file)
                    .map(|s| {
                        s.lines()
                            .filter(|l| !l.trim().is_empty() && !l.starts_with('#'))
                            .count()
                    })
                    .unwrap_or(0);
                format!("{} {} 行", name, rows)
            } else {
                format!("{} 没有", name)
            }
        })
        .collect::<Vec<_>>()
        .join("、")
}

fn format_time(millis: i64) -> String {
    match Local.timestamp_millis_opt(millis).single() {
        Some(dt) => dt.format("%Y-%m-%d %H:%M:%S").to_string(),
        None => millis.to_string(),
    }
}
