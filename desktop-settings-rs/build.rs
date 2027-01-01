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

fn read_version_properties(path_str: &str) -> (String, String) {
    let path = std::path::Path::new(path_str);
    let mut name = "0.2.0-beta.1".to_string();
    let mut code = "1".to_string();
    if let Ok(content) = std::fs::read_to_string(path) {
        for raw in content.lines() {
            let line = raw.trim();
            if let Some(v) = line.strip_prefix("versionName=") {
                let v = v.trim();
                if !v.is_empty() {
                    name = v.to_string();
                }
            } else if let Some(v) = line.strip_prefix("versionCode=") {
                let v = v.trim();
                if !v.is_empty() {
                    code = v.to_string();
                }
            }
        }
    }
    (name, code)
}

fn read_windows_version_properties() -> (String, String) {
    read_version_properties("../windows/version.properties")
}

fn read_linux_cmake_version() -> Option<String> {
    let content = std::fs::read_to_string("../linux/CMakeLists.txt").ok()?;
    for line in content.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("project(zheguang") {
            let mut parts = rest.split_whitespace();
            while let Some(tok) = parts.next() {
                if tok == "VERSION" {
                    if let Some(ver) = parts.next() {
                        let ver = ver.trim_end_matches(')').trim();
                        if !ver.is_empty() {
                            return Some(ver.to_string());
                        }
                    }
                }
            }
        }
    }
    None
}

fn main() {
    println!("cargo:rerun-if-changed=ui");
    println!("cargo:rerun-if-changed=assets/zheguang.png");
    println!("cargo:rerun-if-changed=../windows/common/zheguang.ico");
    println!("cargo:rerun-if-changed=ZheGuangSettings.manifest");
    println!("cargo:rerun-if-changed=../windows/version.properties");
    println!("cargo:rerun-if-changed=../macos/version.properties");
    println!("cargo:rerun-if-changed=../linux/version.properties");
    println!("cargo:rerun-if-changed=../linux/CMakeLists.txt");
    println!("cargo:rerun-if-env-changed=ZG_OPENSOURCE");
    println!("cargo:rerun-if-changed=../private/edition.properties");

    let edition = load_private_edition();
    let ed = |k: &str| edition.get(k).map(|s| s.as_str()).unwrap_or("");
    println!("cargo:rustc-env=ZG_DEFAULT_CLOUD_URL={}", ed("cloudSyncUrl"));
    println!("cargo:rustc-env=ZG_CLOUD_BRAND={}", ed("cloudSyncBrand"));
    println!(
        "cargo:rustc-env=ZG_UPDATE_MANIFEST_BASE_WIN={}",
        ed("updateManifestBaseWindows")
    );
    println!(
        "cargo:rustc-env=ZG_UPDATE_MANIFEST_BASE_MAC={}",
        ed("updateManifestBaseMacos")
    );
    println!(
        "cargo:rustc-env=ZG_UPDATE_MANIFEST_BASE_LINUX={}",
        ed("updateManifestBaseLinux")
    );
    println!(
        "cargo:rustc-env=ZG_UPDATE_MANIFEST_PUBKEY={}",
        ed("updateManifestPublicKey")
    );
    println!("cargo:rustc-env=ZG_GITHUB_REPO=7yunluo/zheguang-ime");

    let target_os = std::env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    let target_is_windows = target_os == "windows";
    let (ver_name, ver_code) = if target_is_windows {
        read_windows_version_properties()
    } else if target_os == "macos" {
        read_version_properties("../macos/version.properties")
    } else {
        if Path::new("../linux/version.properties").is_file() {
            read_version_properties("../linux/version.properties")
        } else {
            let fallback = read_windows_version_properties();
            let name = read_linux_cmake_version().unwrap_or(fallback.0);
            (name, fallback.1)
        }
    };
    println!("cargo:rustc-env=ZG_APP_VERSION_NAME={ver_name}");
    println!("cargo:rustc-env=ZG_APP_VERSION_CODE={ver_code}");

    let config = slint_build::CompilerConfiguration::new()
        .with_style("fluent".into());
    slint_build::compile_with_config("ui/app.slint", config)
        .expect("Failed to compile Slint UI");

    if target_is_windows {
        let mut res = winresource::WindowsResource::new();
        res.set_icon("../windows/common/zheguang.ico");
        res.set_manifest_file("ZheGuangSettings.manifest");
        res.set("ProductVersion", &ver_name);
        res.set("FileDescription", "晢珖输入法设置");
        res.set("ProductName", "晢珖输入法");
        if let Err(err) = res.compile() {
            println!("cargo:warning=winresource skipped ({err})");
        }
    }
}
