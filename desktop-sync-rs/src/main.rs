// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

mod cli;
mod clipboard_platform;
mod clipboard_service;
mod clipboard_sync;
mod cloud_client;
mod config;
mod crypto;
mod dict_importers;
mod error;
mod fuzzy;
mod han_variant;
mod leveldb;
mod lock;
mod paths;
mod personal_intel;
mod pinyin_lexicon;
mod quick_phrases;
mod rime_bridge;
mod rime_codes;
mod rime_tables;
mod rime_userdb;
mod syllables;
mod sync_bundle;
mod sync_merge;
mod sync_service;
mod sync_shards;
mod typing_stats;
mod user_dict_repo;
mod user_words;
mod webdav_client;
mod wubi_codes;

use std::env;
use std::process::ExitCode;

use crate::error::Result;

fn main() -> ExitCode {
    let args: Vec<String> = env::args().skip(1).collect();
    let mut out = |line: &str| {
        println!("{}", line);
    };
    let rt = match tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
    {
        Ok(r) => r,
        Err(e) => {
            eprintln!("出错了：初始化运行时失败：{}", e);
            return ExitCode::from(1);
        }
    };
    let code = match rt.block_on(dispatch(&args, &mut out)) {
        Ok(c) => c,
        Err(e) => {
            eprintln!("出错了：{}", e);
            1
        }
    };
    ExitCode::from(code as u8)
}

async fn dispatch(args: &[String], out: &mut dyn FnMut(&str)) -> Result<i32> {
    let Some(cmd) = args.first().map(|s| s.as_str()) else {
        println!("{}", cli::usage());
        return Ok(0);
    };
    let rest = &args[1..];
    match cmd {
        "help" | "-h" | "--help" => {
            println!("{}", cli::usage());
            Ok(0)
        }
        "init" => cli::init(out),
        "import" => cli::import_files(rest, out),
        "export" => cli::export(rest, out),
        "rime-import" => cli::rime_import(out),
        "rime-export" => cli::rime_export(out),
        "fuzzy" => cli::fuzzy_cmd(rest, out),
        "quick-phrase" => cli::quick_phrase(rest, out),
        "config" => cli::config_cmd(rest, out),
        "cloud-login" => cli::cloud_login(rest, out).await,
        "cloud-register" => cli::cloud_register(rest, out).await,
        "cloud-logout" => cli::cloud_logout(out),
        "webdav-test" => cli::webdav_test(out).await,
        "sync" => cli::sync_cmd(rest, out).await,
        "clipboard-push" => cli::clipboard_push(rest, out).await,
        "clipboard-pull" => cli::clipboard_pull(out).await,
        "clipboard-watch" => cli::clipboard_watch(out).await,
        "status" => cli::status(out),
        other => {
            eprintln!("不认识的命令：{}", other);
            println!("{}", cli::usage());
            Ok(2)
        }
    }
}

#[cfg(test)]
mod tests;
