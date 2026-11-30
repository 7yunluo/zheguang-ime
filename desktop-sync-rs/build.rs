// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashMap;
use std::path::Path;

fn load_private_edition() -> HashMap<String, String> {
    let mut map = HashMap::new();
    if std::env::var("ZG_OPENSOURCE").ok().as_deref() == Some("1") {
        return map;
    }
    let path = Path::new("../private/edition.properties");
    let Ok(content) = std::fs::read_to_string(path) else {
        return map;
    };
    for raw in content.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            map.insert(k.trim().to_string(), v.trim().to_string());
        }
    }
    map
}

fn main() {
    println!("cargo:rerun-if-env-changed=ZG_OPENSOURCE");
    println!("cargo:rerun-if-changed=../private/edition.properties");

    let edition = load_private_edition();
    let get = |k: &str| edition.get(k).map(|s| s.as_str()).unwrap_or("");
    println!("cargo:rustc-env=ZG_DEFAULT_CLOUD_URL={}", get("cloudSyncUrl"));
    println!("cargo:rustc-env=ZG_CLOUD_BRAND={}", get("cloudSyncBrand"));
    println!("cargo:rustc-env=ZG_GITHUB_REPO=7yunluo/zheguang-ime");
}
