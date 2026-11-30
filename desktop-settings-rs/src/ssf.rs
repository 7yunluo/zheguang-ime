// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Sogou IME (.ssf) skin unpacker & converter to ZheGuang's native SkinPackage format.
// Supports both encrypted SSF (AES-256-CBC + zlib container) and plain ZIP SSF files.
// Note: ZheGuang ships zero Sogou skins; this module solely converts user-supplied .ssf files.

use crate::skin_package::{
    is_safe_asset_rel, make_unique_skin_id, save_skin_package_to_dir, CombinedScheme,
    InstalledSkin, MarginBox, OverlaySpec, PageButtonSpec, SeparatorSpec, SkinDisplayConfig,
    SkinPackage, SliceAxis, SliceMode, SplitScheme, StatusBarButton, StatusBarSpec,
    SKIN_SCHEMA_VERSION,
};
use aes::cipher::{BlockDecrypt, KeyInit};
use aes::Aes256;
use flate2::read::ZlibDecoder;
use std::collections::HashMap;
use std::fs;
use std::io::{Cursor, Read};
use std::path::Path;
use zip::ZipArchive;

// Documented SSF v3 container AES-256-CBC key & IV (cf. KDE kimtoy / ssfconv).
const SSF_AES_KEY: [u8; 32] = [
    0x52, 0x36, 0x46, 0x1A, 0xD3, 0x85, 0x03, 0x66, 0x90, 0x45, 0x16, 0x28, 0x79, 0x03, 0x36, 0x23,
    0xDD, 0xBE, 0x6F, 0x03, 0xFF, 0x04, 0xE3, 0xCA, 0xD5, 0x7F, 0xFC, 0xA3, 0x50, 0xE4, 0x9E, 0xD9,
];

const SSF_AES_IV: [u8; 16] = [
    0xE0, 0x7A, 0xAD, 0x35, 0xE0, 0x90, 0xAA, 0x03, 0x8A, 0x51, 0xFD, 0x05, 0xDF, 0x8C, 0x5D, 0x0F,
];

fn aes256_cbc_decrypt(ciphertext: &[u8], key: &[u8; 32], iv: &[u8; 16]) -> Result<Vec<u8>, String> {
    if ciphertext.is_empty() || ciphertext.len() % 16 != 0 {
        return Err("加密的 SSF 数据长度不是 16 字节对齐".to_string());
    }
    let cipher = Aes256::new_from_slice(key).map_err(|e| format!("初始化 AES 失败: {e}"))?;
    let mut out = Vec::with_capacity(ciphertext.len());
    let mut prev = *iv;
    for chunk in ciphertext.chunks_exact(16) {
        let mut block = aes::Block::clone_from_slice(chunk);
        cipher.decrypt_block(&mut block);
        for i in 0..16 {
            out.push(block[i] ^ prev[i]);
        }
        prev.copy_from_slice(chunk);
    }
    Ok(out)
}

fn read_u32_le(data: &[u8], offset: usize) -> Result<u32, String> {
    let end = offset
        .checked_add(4)
        .ok_or_else(|| "SSF 偏移量溢出".to_string())?;
    if end > data.len() {
        return Err("SSF 数据意外截断".to_string());
    }
    Ok(u32::from_le_bytes([
        data[offset],
        data[offset + 1],
        data[offset + 2],
        data[offset + 3],
    ]))
}

fn decode_utf16_le_bytes(bytes: &[u8]) -> String {
    let mut u16s = Vec::with_capacity(bytes.len() / 2);
    for pair in bytes.chunks_exact(2) {
        let v = u16::from_le_bytes([pair[0], pair[1]]);
        if v != 0 {
            u16s.push(v);
        }
    }
    String::from_utf16_lossy(&u16s)
}

fn decode_utf16_be_bytes(bytes: &[u8]) -> String {
    let mut u16s = Vec::with_capacity(bytes.len() / 2);
    for pair in bytes.chunks_exact(2) {
        let v = u16::from_be_bytes([pair[0], pair[1]]);
        if v != 0 {
            u16s.push(v);
        }
    }
    String::from_utf16_lossy(&u16s)
}

/// Unpacks an `.ssf` file (encrypted container OR plain ZIP) into an in-memory map of
/// sanitized relative filenames -> raw bytes.
pub fn unpack_ssf_bytes(ssf_bytes: &[u8]) -> Result<Vec<(String, Vec<u8>)>, String> {
    if ssf_bytes.len() < 12 {
        return Err("SSF 文件过小或为空".to_string());
    }

    let mut entries = Vec::new();
    if &ssf_bytes[..4] == b"Skin" {
        // Encrypted SSF container: 8-byte header ("Skin" + u32 version) + AES-256-CBC payload.
        let plain = aes256_cbc_decrypt(&ssf_bytes[8..], &SSF_AES_KEY, &SSF_AES_IV)?;
        if plain.len() < 8 {
            return Err("SSF 解密后载荷过短".to_string());
        }
        let mut decoder = ZlibDecoder::new(&plain[4..]);
        let mut data = Vec::new();
        decoder
            .read_to_end(&mut data)
            .map_err(|e| format!("SSF zlib 解压失败: {e}"))?;

        let _total_size = read_u32_le(&data, 0)?;
        let offsets_size = read_u32_le(&data, 4)? as usize;
        if offsets_size % 4 != 0 || 8 + offsets_size > data.len() {
            return Err("SSF 文件索引表损坏".to_string());
        }
        let count = offsets_size / 4;
        for i in 0..count {
            let offset = read_u32_le(&data, 8 + i * 4)? as usize;
            let name_len = read_u32_le(&data, offset)? as usize;
            let name_start = offset + 4;
            let name_end = name_start
                .checked_add(name_len)
                .ok_or_else(|| "SSF 文件名长度溢出".to_string())?;
            if name_end + 4 > data.len() {
                return Err("SSF 文件名越界".to_string());
            }
            let raw_name = decode_utf16_le_bytes(&data[name_start..name_end]);
            let content_len = read_u32_le(&data, name_end)? as usize;
            let content_start = name_end + 4;
            let content_end = content_start
                .checked_add(content_len)
                .ok_or_else(|| "SSF 文件内容长度溢出".to_string())?;
            if content_end > data.len() {
                return Err("SSF 文件内容越界".to_string());
            }
            let clean_name = raw_name.trim().replace('\\', "/");
            if is_safe_asset_rel(&clean_name) {
                entries.push((clean_name, data[content_start..content_end].to_vec()));
            }
        }
    } else {
        // Plain ZIP SSF
        let cursor = Cursor::new(ssf_bytes);
        let mut archive =
            ZipArchive::new(cursor).map_err(|e| format!("无法识别的 SSF 文件格式: {e}"))?;
        for i in 0..archive.len() {
            let Ok(mut file) = archive.by_index(i) else {
                continue;
            };
            if file.is_dir() || file.size() > 25 * 1024 * 1024 {
                continue;
            }
            let clean_name = file.name().trim().replace('\\', "/");
            if !is_safe_asset_rel(&clean_name) {
                continue;
            }
            let mut buf = Vec::with_capacity(file.size() as usize);
            if file.read_to_end(&mut buf).is_ok() {
                entries.push((clean_name, buf));
            }
        }
    }

    if entries.is_empty() {
        return Err("SSF 文件中未提取到有效内容".to_string());
    }
    Ok(entries)
}

/// Decodes `skin.ini` text from UTF-16LE, UTF-16BE, or UTF-8 (with or without BOM).
pub fn decode_skin_ini_text(raw: &[u8]) -> String {
    if raw.len() >= 2 && raw[0] == 0xFF && raw[1] == 0xFE {
        return decode_utf16_le_bytes(&raw[2..]);
    }
    if raw.len() >= 2 && raw[0] == 0xFE && raw[1] == 0xFF {
        return decode_utf16_be_bytes(&raw[2..]);
    }
    if raw.len() >= 3 && raw[0] == 0xEF && raw[1] == 0xBB && raw[2] == 0xBF {
        return String::from_utf8_lossy(&raw[3..]).into_owned();
    }
    // Heuristic: UTF-16LE without BOM has many zero bytes in odd indices
    if raw.len() >= 4 {
        let sample = raw.len().min(64);
        let odd_zeros = raw[..sample]
            .iter()
            .skip(1)
            .step_by(2)
            .filter(|&&b| b == 0)
            .count();
        if odd_zeros * 4 >= sample {
            return decode_utf16_le_bytes(raw);
        }
    }
    String::from_utf8_lossy(raw).into_owned()
}

/// Simple case-insensitive section/key INI store for Sogou `skin.ini`.
#[derive(Debug, Default)]
pub struct SsfIni {
    sections: HashMap<String, HashMap<String, String>>,
    section_names: Vec<String>,
}

impl SsfIni {
    pub fn parse(text: &str) -> Self {
        let mut ini = Self::default();
        let mut current_sec = String::new();
        for raw_line in text.lines() {
            let line = raw_line.trim().trim_start_matches('\u{FEFF}');
            if line.is_empty() || line.starts_with(';') || line.starts_with('#') {
                continue;
            }
            if line.starts_with('[') && line.ends_with(']') && line.len() >= 2 {
                let sec = line[1..line.len() - 1].trim().to_ascii_lowercase();
                if !ini.sections.contains_key(&sec) {
                    ini.section_names.push(sec.clone());
                }
                current_sec = sec;
                continue;
            }
            if let Some((k, v)) = line.split_once('=') {
                let key = k.trim().to_ascii_lowercase();
                let val = v.trim().to_string();
                if !key.is_empty() {
                    ini.sections
                        .entry(current_sec.clone())
                        .or_default()
                        .insert(key, val);
                }
            }
        }
        ini
    }

    pub fn get(&self, section: &str, key: &str) -> Option<&str> {
        let sec = self.sections.get(&section.to_ascii_lowercase())?;
        sec.get(&key.to_ascii_lowercase())
            .map(|s| s.as_str())
            .filter(|s| !s.is_empty())
    }

    pub fn get_i32(&self, section: &str, key: &str) -> Option<i32> {
        self.get(section, key)?.trim().parse::<i32>().ok()
    }

    pub fn section_names(&self) -> &[String] {
        &self.section_names
    }

    pub fn section_has_key_suffix(&self, section: &str, suffix: &str) -> bool {
        let Some(sec) = self.sections.get(&section.to_ascii_lowercase()) else {
            return false;
        };
        let low_suffix = suffix.to_ascii_lowercase();
        sec.keys().any(|k| k.ends_with(&low_suffix))
    }
}

/// Converts Sogou `0xBBGGRR` hex color string into `#FFRRGGBB`.
pub fn parse_sogou_bgr_color(raw: &str) -> Option<String> {
    let mut s = raw.trim();
    if s.is_empty() {
        return None;
    }
    if let Some(rest) = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X")) {
        s = rest;
    } else if let Some(rest) = s.strip_prefix('#') {
        s = rest;
    }
    let val = u32::from_str_radix(s, 16).ok()?;
    let r = val & 0xFF;
    let g = (val >> 8) & 0xFF;
    let b = (val >> 16) & 0xFF;
    Some(format!("#FF{r:02X}{g:02X}{b:02X}"))
}

fn parse_csv_ints(raw: &str) -> Vec<i32> {
    raw.split(',')
        .filter_map(|part| part.trim().parse::<i32>().ok())
        .collect()
}

fn parse_slice_axis(raw: Option<&str>) -> SliceAxis {
    let Some(s) = raw else {
        return SliceAxis::default();
    };
    let nums = parse_csv_ints(s);
    if nums.len() >= 3 {
        SliceAxis {
            mode: if nums[0] == 1 {
                SliceMode::Tile
            } else {
                SliceMode::Stretch
            },
            start: nums[1].max(0),
            end: nums[2].max(0),
        }
    } else if nums.len() == 2 {
        SliceAxis {
            mode: SliceMode::Stretch,
            start: nums[0].max(0),
            end: nums[1].max(0),
        }
    } else {
        SliceAxis::default()
    }
}

fn parse_margin_box(raw: Option<&str>) -> MarginBox {
    let Some(s) = raw else {
        return MarginBox::default();
    };
    let nums = parse_csv_ints(s);
    if nums.len() >= 4 {
        MarginBox {
            top: nums[0],
            bottom: nums[1],
            left: nums[2],
            right: nums[3],
        }
    } else if nums.len() == 2 {
        MarginBox {
            top: nums[0],
            bottom: nums[0],
            left: nums[1],
            right: nums[1],
        }
    } else {
        MarginBox::default()
    }
}

fn resolve_asset_name(raw: Option<&str>, file_lookup: &HashMap<String, String>) -> String {
    let Some(val) = raw else {
        return String::new();
    };
    let first = val.split(',').next().unwrap_or("").trim().replace('\\', "/");
    if first.is_empty() {
        return String::new();
    }
    file_lookup
        .get(&first.to_ascii_lowercase())
        .cloned()
        .unwrap_or_default()
}

fn resolve_asset_list(raw: Option<&str>, file_lookup: &HashMap<String, String>) -> Vec<String> {
    let Some(val) = raw else {
        return Vec::new();
    };
    val.split(',')
        .map(|part| {
            let clean = part.trim().replace('\\', "/");
            if clean.is_empty() {
                String::new()
            } else {
                file_lookup
                    .get(&clean.to_ascii_lowercase())
                    .cloned()
                    .unwrap_or_default()
            }
        })
        .filter(|s| !s.is_empty())
        .collect()
}

fn parse_separator(
    ini: &SsfIni,
    section: &str,
    default_color: &str,
    file_lookup: &HashMap<String, String>,
) -> SeparatorSpec {
    // Sogou supports `separator=0xBBGGRR`, `separator=0xBBGGRR,left,right`, or `separator=sep.png[,left,right]`.
    let sep_raw = ini.get(section, "separator").unwrap_or("").trim();
    let sep_parts: Vec<&str> = sep_raw.split(',').map(|s| s.trim()).collect();
    let sep_head = sep_parts.first().copied().unwrap_or("");
    let sep_pic = resolve_asset_name(
        ini.get(section, "separator_pic").or_else(|| {
            let low = sep_head.to_ascii_lowercase();
            if low.ends_with(".png")
                || low.ends_with(".bmp")
                || low.ends_with(".gif")
                || low.ends_with(".webp")
                || low.ends_with(".apng")
            {
                Some(sep_head)
            } else {
                None
            }
        }),
        file_lookup,
    );
    let sep_color = ini
        .get(section, "separator_color")
        .or_else(|| ini.get(section, "line_color"))
        .and_then(parse_sogou_bgr_color)
        .unwrap_or_else(|| {
            if !sep_head.is_empty() && sep_head != "0" && sep_pic.is_empty() {
                parse_sogou_bgr_color(sep_head).unwrap_or_else(|| default_color.to_string())
            } else {
                String::new()
            }
        });
    let enabled = !sep_pic.is_empty() || (!sep_head.is_empty() && sep_head != "0");
    let explicit_margin = parse_csv_ints(ini.get(section, "separator_marge").unwrap_or(""));
    let inline_left = sep_parts
        .get(1)
        .and_then(|s| s.parse::<i32>().ok())
        .unwrap_or(0);
    let inline_right = sep_parts
        .get(2)
        .and_then(|s| s.parse::<i32>().ok())
        .unwrap_or(0);
    let left = explicit_margin.first().copied().unwrap_or(inline_left).max(0);
    let right = explicit_margin.get(1).copied().unwrap_or(inline_right).max(0);
    SeparatorSpec {
        enabled,
        image: sep_pic,
        color: sep_color,
        thickness: 1,
        left,
        right,
    }
}

fn parse_page_button(
    ini: &SsfIni,
    section: &str,
    prefix: &str,
    file_lookup: &HashMap<String, String>,
) -> PageButtonSpec {
    let image = resolve_asset_name(
        ini.get(section, prefix)
            .or_else(|| ini.get(section, &format!("{prefix}_pic"))),
        file_lookup,
    );
    let hover = resolve_asset_name(ini.get(section, &format!("{prefix}_hover")), file_lookup);
    let down = resolve_asset_name(ini.get(section, &format!("{prefix}_down")), file_lookup);
    let pos = parse_csv_ints(ini.get(section, &format!("{prefix}_pos")).unwrap_or(""));
    PageButtonSpec {
        image,
        hover_image: hover,
        down_image: down,
        x: pos.first().copied().unwrap_or(-1),
        y: pos.get(1).copied().unwrap_or(-1),
    }
}

/// Parses Sogou `custom{i}_align` / `cand_custom{i}_align`.
/// Supports both Sogou's 10-int vector (`a5`: 0=top/1=middle/2=bottom, `a8`: 6=right/5=center/else=left)
/// and legacy single-integer align codes (`0..5`).
pub fn parse_sogou_overlay_align(raw: Option<&str>) -> &'static str {
    let Some(s) = raw else {
        return "top_left";
    };
    let nums = parse_csv_ints(s);
    if nums.len() >= 9 {
        let v = nums[5];
        let h = nums[8];
        return match (v, h) {
            (0, 6) => "top_right",
            (0, 5) => "top_center",
            (0, _) => "top_left",
            (1, 6) => "middle_right",
            (1, 5) => "middle_center",
            (1, _) => "middle_left",
            (2, 6) => "bottom_right",
            (2, 5) => "bottom_center",
            (2, _) => "bottom_left",
            (_, 6) => "top_right",
            (_, 5) => "top_center",
            _ => "top_left",
        };
    }
    if nums.len() == 1 {
        return match nums[0] {
            1 => "top_right",
            2 => "bottom_left",
            3 => "bottom_right",
            4 => "top_center",
            5 => "bottom_center",
            _ => "top_left",
        };
    }
    "top_left"
}

fn parse_custom_overlays(
    ini: &SsfIni,
    section: &str,
    prefix: &str,
    require_display: bool,
    file_lookup: &HashMap<String, String>,
) -> Vec<OverlaySpec> {
    let mut out = Vec::new();
    for i in 0..16 {
        let display_val = ini.get(section, &format!("{prefix}{i}_display"));
        if require_display {
            if !matches!(display_val, Some("1")) {
                continue;
            }
        } else if matches!(display_val, Some("0")) {
            continue;
        }
        let key_pic = format!("{prefix}{i}");
        let img = resolve_asset_name(
            ini.get(section, &key_pic)
                .or_else(|| ini.get(section, &format!("{prefix}{i}_pic"))),
            file_lookup,
        );
        if img.is_empty() {
            continue;
        }
        let pos = parse_csv_ints(ini.get(section, &format!("{prefix}{i}_pos")).unwrap_or(""));
        let anchor = parse_sogou_overlay_align(ini.get(section, &format!("{prefix}{i}_align")));
        out.push(OverlaySpec {
            image: img,
            anchor: anchor.to_string(),
            offset_x: pos.first().copied().unwrap_or(0),
            offset_y: pos.get(1).copied().unwrap_or(0),
            above_text: true,
        });
    }
    out
}

fn parse_combined_scheme(
    ini: &SsfIni,
    section: &str,
    default_sep_color: &str,
    file_lookup: &HashMap<String, String>,
) -> CombinedScheme {
    CombinedScheme {
        image: resolve_asset_name(ini.get(section, "pic"), file_lookup),
        horizontal_slice: parse_slice_axis(ini.get(section, "layout_horizontal")),
        vertical_slice: parse_slice_axis(ini.get(section, "layout_vertical")),
        pinyin_margin: parse_margin_box(ini.get(section, "pinyin_marge")),
        candidate_margin: parse_margin_box(ini.get(section, "zhongwen_marge")),
        separator: parse_separator(ini, section, default_sep_color, file_lookup),
        prev_page: parse_page_button(ini, section, "prev_page", file_lookup),
        next_page: parse_page_button(ini, section, "next_page", file_lookup),
        highlight_image: resolve_asset_name(ini.get(section, "highlight_pic"), file_lookup),
        highlight_slice: MarginBox {
            top: 4,
            bottom: 4,
            left: 4,
            right: 4,
        },
        overlays: parse_custom_overlays(ini, section, "custom", true, file_lookup),
        ..CombinedScheme::default()
    }
}

fn parse_split_scheme(
    ini: &SsfIni,
    section: &str,
    file_lookup: &HashMap<String, String>,
) -> SplitScheme {
    let mut overlays = parse_custom_overlays(ini, section, "cand_custom", true, file_lookup);
    overlays.extend(parse_custom_overlays(ini, section, "custom", true, file_lookup));
    SplitScheme {
        pinyin_image: resolve_asset_name(ini.get(section, "pinyin_pic"), file_lookup),
        pinyin_horizontal_slice: parse_slice_axis(ini.get(section, "pinyin_layout_horizontal")),
        pinyin_vertical_slice: parse_slice_axis(ini.get(section, "pinyin_layout_vertical")),
        pinyin_margin: parse_margin_box(ini.get(section, "pinyin_marge")),
        candidate_image: resolve_asset_name(ini.get(section, "zhongwen_pic"), file_lookup),
        candidate_horizontal_slice: parse_slice_axis(ini.get(section, "zhongwen_layout_horizontal")),
        candidate_vertical_slice: parse_slice_axis(ini.get(section, "zhongwen_layout_vertical")),
        candidate_margin: parse_margin_box(ini.get(section, "zhongwen_marge")),
        window_gap: 4,
        prev_page: parse_page_button(ini, section, "prev_page", file_lookup),
        next_page: parse_page_button(ini, section, "next_page", file_lookup),
        overlays,
        ..SplitScheme::default()
    }
}

fn parse_status_bar(ini: &SsfIni, file_lookup: &HashMap<String, String>) -> StatusBarSpec {
    let bg = resolve_asset_name(ini.get("StatusBar", "pic"), file_lookup);
    let strict_display = ini.section_has_key_suffix("StatusBar", "_display");
    let mut buttons = Vec::new();
    const ROLES: [&str; 7] = [
        "cn_en",
        "biaodian",
        "fan_jian",
        "quan_ban",
        "skinmanager",
        "menu",
        "softkeyboard",
    ];
    for role in ROLES {
        let display_val = ini.get("StatusBar", &format!("{role}_display"));
        if strict_display {
            if !matches!(display_val, Some("1")) {
                continue;
            }
        } else if matches!(display_val, Some("0")) {
            continue;
        }
        let images = resolve_asset_list(ini.get("StatusBar", role), file_lookup);
        if images.is_empty() {
            continue;
        }
        let pos = parse_csv_ints(ini.get("StatusBar", &format!("{role}_pos")).unwrap_or(""));
        if pos.len() < 2 {
            continue;
        }
        let hover_images = resolve_asset_list(
            ini.get("StatusBar", &format!("{role}_hover")),
            file_lookup,
        );
        let down_images = resolve_asset_list(
            ini.get("StatusBar", &format!("{role}_down")),
            file_lookup,
        );
        buttons.push(StatusBarButton {
            role: role.to_string(),
            x: pos[0],
            y: pos[1],
            images,
            hover_images,
            down_images,
        });
    }
    let overlays = parse_custom_overlays(ini, "StatusBar", "custom", strict_display, file_lookup);
    StatusBarSpec {
        image: bg,
        buttons,
        overlays,
        ..StatusBarSpec::default()
    }
}

/// Builds a `SkinPackage` from parsed `skin.ini` + map of extracted filenames.
pub fn convert_ssf_ini_to_package(
    ini: &SsfIni,
    fallback_name: &str,
    file_lookup: &HashMap<String, String>,
) -> SkinPackage {
    let name = ini
        .get("General", "skin_name")
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| fallback_name.to_string());
    let author = ini
        .get("General", "skin_author")
        .unwrap_or("")
        .trim()
        .to_string();
    let version = ini
        .get("General", "skin_version")
        .unwrap_or("1.0")
        .trim()
        .to_string();
    let description = ini
        .get("General", "skin_info")
        .unwrap_or("")
        .trim()
        .to_string();
    let preview_image = resolve_asset_name(ini.get("General", "preview_comp"), file_lookup);
    let square_preview_image = resolve_asset_name(ini.get("General", "preview_square"), file_lookup);

    let font_size = ini.get_i32("Display", "font_size").unwrap_or(15).clamp(10, 36);
    let font_ch = ini
        .get("Display", "font_ch")
        .unwrap_or("Microsoft YaHei UI")
        .trim()
        .to_string();
    let font_en = ini
        .get("Display", "font_en")
        .unwrap_or(&font_ch)
        .trim()
        .to_string();

    let pinyin_color = ini
        .get("Display", "pinyin_color")
        .and_then(parse_sogou_bgr_color)
        .unwrap_or_else(|| "#FF191B23".to_string());
    let first_color = ini
        .get("Display", "zhongwen_first_color")
        .and_then(parse_sogou_bgr_color)
        .unwrap_or_else(|| "#FF455D97".to_string());
    let cand_color = ini
        .get("Display", "zhongwen_color")
        .and_then(parse_sogou_bgr_color)
        .unwrap_or_else(|| "#FF191B23".to_string());
    let comment_color = ini
        .get("Display", "comphint_color")
        .and_then(parse_sogou_bgr_color)
        .unwrap_or_else(|| pinyin_color.clone());
    let sep_color = ini
        .get("Display", "line_color")
        .and_then(parse_sogou_bgr_color)
        .unwrap_or_default();
    let glow = ini.get_i32("Display", "glow").unwrap_or(0) != 0;

    let display = SkinDisplayConfig {
        font_size,
        font_ch,
        font_en,
        pinyin_color: pinyin_color.clone(),
        first_candidate_color: first_color.clone(),
        candidate_color: cand_color.clone(),
        number_color: cand_color.clone(),
        first_number_color: first_color.clone(),
        comment_color,
        control_color: cand_color.clone(),
        separator_color: sep_color.clone(),
        highlight_bg_color: String::new(),
        hover_pill_color: "#28FFFFFF".to_string(),
        text_shadow_color: if glow {
            "#66000000".to_string()
        } else {
            String::new()
        },
        background_color: String::new(),
        border_color: String::new(),
        border_width: 0.0,
        board_radius: 12,
        pill_radius: 6,
        candidate_gap: 14,
        vertical_item_gap: 4,
        number_format: "dot".to_string(),
        first_bold: false,
        show_page_arrows: true,
        show_language_badge: false,
        highlight_first_pill: false,
        opacity: 1.0,
        glow,
    };

    let default_sep = if sep_color.is_empty() {
        cand_color.as_str()
    } else {
        sep_color.as_str()
    };

    let horizontal_combined = parse_combined_scheme(ini, "Scheme_H1", default_sep, file_lookup);
    let horizontal_split = parse_split_scheme(ini, "Scheme_H2", file_lookup);
    let vertical_combined = parse_combined_scheme(ini, "Scheme_V1", default_sep, file_lookup);
    let vertical_split = parse_split_scheme(ini, "Scheme_V2", file_lookup);
    let status_bar = parse_status_bar(ini, file_lookup);

    // Also inspect any standalone [Custom*] sections for decorations
    let mut pkg = SkinPackage {
        schema_version: SKIN_SCHEMA_VERSION,
        id: String::new(),
        name,
        author,
        version,
        description,
        source_format: "ssf".to_string(),
        preview_image,
        square_preview_image,
        display,
        horizontal_combined,
        horizontal_split,
        vertical_combined,
        vertical_split,
        status_bar,
    };

    for sec in ini.section_names() {
        if sec.starts_with("custom") {
            let img = resolve_asset_name(ini.get(sec, "pic"), file_lookup);
            if !img.is_empty() {
                let pos = parse_csv_ints(ini.get(sec, "pos").unwrap_or(""));
                pkg.horizontal_combined.overlays.push(OverlaySpec {
                    image: img,
                    anchor: "top_left".to_string(),
                    offset_x: pos.first().copied().unwrap_or(0),
                    offset_y: pos.get(1).copied().unwrap_or(0),
                    above_text: true,
                });
            }
        }
    }

    pkg
}

/// Imports a Sogou `.ssf` file into `<skins_dir>/<unique_id>/` as a native ZheGuang SkinPackage.
pub fn import_ssf_file(ssf_path: &Path, skins_dir: &Path) -> Result<InstalledSkin, String> {
    let raw_bytes = fs::read(ssf_path).map_err(|e| format!("读取 .ssf 文件失败: {e}"))?;
    let entries = unpack_ssf_bytes(&raw_bytes)?;

    let mut file_lookup: HashMap<String, String> = HashMap::new();
    let mut skin_ini_bytes: Option<&[u8]> = None;
    for (name, bytes) in &entries {
        let lower = name.to_ascii_lowercase();
        if lower == "skin.ini" || lower.ends_with("/skin.ini") {
            skin_ini_bytes = Some(bytes.as_slice());
        } else {
            file_lookup.insert(lower, name.clone());
        }
    }
    let ini_raw = skin_ini_bytes.ok_or_else(|| "SSF 文件中缺少 skin.ini".to_string())?;
    let ini_text = decode_skin_ini_text(ini_raw);
    let ini = SsfIni::parse(&ini_text);

    let fallback_name = ssf_path
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| "sogou-skin".to_string());
    let mut pkg = convert_ssf_ini_to_package(&ini, &fallback_name, &file_lookup);

    if !pkg.horizontal_combined.has_image()
        && !pkg.vertical_combined.has_image()
        && !pkg.horizontal_split.has_candidate_image()
        && !pkg.vertical_split.has_candidate_image()
    {
        return Err("SSF skin.ini 中未找到有效的候选窗背景图片".to_string());
    }

    let id = make_unique_skin_id(skins_dir, &pkg.name);
    pkg.id = id.clone();
    let dest_dir = skins_dir.join(&id);
    fs::create_dir_all(&dest_dir).map_err(|e| format!("创建皮肤目录失败: {e}"))?;

    for (name, bytes) in &entries {
        let lower = name.to_ascii_lowercase();
        if lower == "skin.ini" || lower.ends_with("/skin.ini") {
            continue;
        }
        let target = dest_dir.join(name);
        if let Some(parent) = target.parent() {
            let _ = fs::create_dir_all(parent);
        }
        fs::write(&target, bytes).map_err(|e| format!("写入素材 {name} 失败: {e}"))?;
    }

    save_skin_package_to_dir(&dest_dir, &pkg)?;
    Ok(InstalledSkin {
        dir: dest_dir,
        package: pkg,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_sogou_bgr_color_accurately() {
        // 0x800040 -> R=0x40, G=0x00, B=0x80 (deep purple)
        assert_eq!(parse_sogou_bgr_color("0x800040").as_deref(), Some("#FF400080"));
        assert_eq!(parse_sogou_bgr_color("0xffffff").as_deref(), Some("#FFFFFFFF"));
        assert_eq!(parse_sogou_bgr_color("0x00ff00").as_deref(), Some("#FF00FF00"));
        assert_eq!(parse_sogou_bgr_color("0xff0000").as_deref(), Some("#FF0000FF"));
    }

    #[test]
    fn parses_utf16le_skin_ini_and_all_schemes() {
        let sample = "\
[General]
skin_name=示例皮肤
skin_author=Tester
[Display]
font_size=15
font_ch=微软雅黑
pinyin_color=0x800040
zhongwen_first_color=0x800040
zhongwen_color=0xffffff
[Scheme_H1]
pic=skin1.png
layout_horizontal=1,147,244
layout_vertical=0,3,11
pinyin_marge=128,3,75,180
zhongwen_marge=16,3,73,180
[Scheme_V1]
pic=skin2.png
layout_horizontal=1,133,180
layout_vertical=1,186,67
pinyin_marge=103,3,64,140
zhongwen_marge=22,26,64,140
[StatusBar]
pic=bar.png
cn_en_display=1
cn_en_pos=0,112
cn_en=cn3.png,en3.png
";
        let mut utf16 = vec![0xFFu8, 0xFEu8];
        for cu in sample.encode_utf16() {
            utf16.extend_from_slice(&cu.to_le_bytes());
        }
        let decoded = decode_skin_ini_text(&utf16);
        let ini = SsfIni::parse(&decoded);
        let mut lookup = HashMap::new();
        for f in ["skin1.png", "skin2.png", "bar.png", "cn3.png", "en3.png"] {
            lookup.insert(f.to_string(), f.to_string());
        }
        let pkg = convert_ssf_ini_to_package(&ini, "fallback", &lookup);
        assert_eq!(pkg.name, "示例皮肤");
        assert_eq!(pkg.display.font_size, 15);
        assert_eq!(pkg.display.pinyin_color, "#FF400080");
        assert_eq!(pkg.display.candidate_color, "#FFFFFFFF");
        assert_eq!(pkg.horizontal_combined.image, "skin1.png");
        assert_eq!(pkg.horizontal_combined.horizontal_slice.mode, SliceMode::Tile);
        assert_eq!(pkg.horizontal_combined.horizontal_slice.start, 147);
        assert_eq!(pkg.horizontal_combined.horizontal_slice.end, 244);
        assert_eq!(pkg.horizontal_combined.pinyin_margin.top, 128);
        assert_eq!(pkg.vertical_combined.vertical_slice.mode, SliceMode::Tile);
        assert_eq!(pkg.status_bar.image, "bar.png");
        assert_eq!(pkg.status_bar.buttons.len(), 1);
        assert_eq!(pkg.status_bar.buttons[0].role, "cn_en");
    }

    #[test]
    fn imports_real_sample_ssf_if_present() {
        let sample_path = Path::new("/home/7yunluo/Downloads/战双帕弥什 · 21号.ssf");
        if !sample_path.is_file() {
            return;
        }
        let tmp = std::env::temp_dir().join(format!("zg_ssf_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&tmp);
        let installed = import_ssf_file(sample_path, &tmp).expect("import real ssf");
        assert_eq!(installed.package.name, "战双帕弥什 · 21号");
        assert_eq!(installed.package.source_format, "ssf");
        assert_eq!(installed.package.horizontal_combined.image, "skin1.png");
        assert_eq!(installed.package.vertical_combined.image, "skin2.png");
        assert_eq!(installed.package.horizontal_split.candidate_image, "skin1_2.png");
        assert_eq!(installed.package.vertical_split.candidate_image, "skin2_2.png");
        assert_eq!(installed.package.status_bar.image, "bar.png");
        assert_eq!(installed.package.status_bar.buttons.len(), 4);
        assert!(installed.dir.join("skin.json").is_file());
        assert!(installed.dir.join("skin1.png").is_file());
        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn parses_sogou_10_int_overlay_align_and_strict_display_rules() {
        assert_eq!(
            parse_sogou_overlay_align(Some("0,0,0,0,0,0,0,0,6,0")),
            "top_right"
        );
        assert_eq!(
            parse_sogou_overlay_align(Some("0,0,0,6,0,0,0,0,6,0")),
            "top_right"
        );
        assert_eq!(
            parse_sogou_overlay_align(Some("0,0,0,0,0,2,0,2,5,0")),
            "bottom_center"
        );
        assert_eq!(
            parse_sogou_overlay_align(Some("0,0,0,0,0,2,0,0,6,0")),
            "bottom_right"
        );
        assert_eq!(parse_sogou_overlay_align(Some("1")), "top_right");
        assert_eq!(parse_sogou_overlay_align(None), "top_left");

        let ini = SsfIni::parse(
            "[Scheme_H1]\n\
             pic=skin1.png\n\
             custom0=hidden_vinyl.png\n\
             custom_cnt=1\n\
             [Scheme_H2]\n\
             zhongwen_pic=skin1_2.png\n\
             cand_custom0_display=1\n\
             cand_custom0_align=0,0,0,6,0,0,0,0,6,0\n\
             cand_custom0=cat.png\n\
             [StatusBar]\n\
             pic=bar.png\n\
             cn_en_display=1\n\
             cn_en_pos=18,85\n\
             cn_en=cn1.png,en1.png\n\
             biaodian_pos=63,1\n\
             biaodian=cn_biaodian1.bmp\n\
             custom0_pos=22,105\n\
             custom0=custom01.png\n",
        );
        let mut lookup = HashMap::new();
        for f in [
            "skin1.png",
            "skin1_2.png",
            "hidden_vinyl.png",
            "cat.png",
            "bar.png",
            "cn1.png",
            "en1.png",
            "cn_biaodian1.bmp",
            "custom01.png",
        ] {
            lookup.insert(f.to_string(), f.to_string());
        }
        let pkg = convert_ssf_ini_to_package(&ini, "test", &lookup);
        // Omitted custom0_display=1 must skip hidden template overlay!
        assert!(pkg.horizontal_combined.overlays.is_empty());
        // H2 cand_custom0_display=1 + 10-int align -> top_right!
        assert_eq!(pkg.horizontal_split.overlays.len(), 1);
        assert_eq!(pkg.horizontal_split.overlays[0].image, "cat.png");
        assert_eq!(pkg.horizontal_split.overlays[0].anchor, "top_right");
        // StatusBar strict _display=1 skips biaodian and custom01!
        assert_eq!(pkg.status_bar.buttons.len(), 1);
        assert_eq!(pkg.status_bar.buttons[0].role, "cn_en");
        assert!(pkg.status_bar.overlays.is_empty());
    }

    #[test]
    fn imports_dynamic_cat_and_sheep_ssf_if_present() {
        let cat_path = Path::new("/home/7yunluo/Downloads/踩奶喵喵.ssf");
        if cat_path.is_file() {
            let tmp = std::env::temp_dir().join(format!("zg_ssf_cat_{}", std::process::id()));
            let _ = fs::remove_dir_all(&tmp);
            let ins = import_ssf_file(cat_path, &tmp).expect("import cat ssf");
            assert_eq!(ins.package.horizontal_combined.overlays.len(), 1);
            assert_eq!(ins.package.horizontal_combined.overlays[0].image, "oh_custom01.png");
            assert_eq!(ins.package.horizontal_combined.overlays[0].anchor, "top_right");
            assert_eq!(ins.package.horizontal_split.overlays.len(), 1);
            assert_eq!(ins.package.horizontal_split.overlays[0].anchor, "top_right");
            assert_eq!(ins.package.vertical_combined.overlays.len(), 1);
            assert_eq!(ins.package.vertical_combined.overlays[0].anchor, "bottom_center");
            assert_eq!(ins.package.vertical_split.overlays.len(), 1);
            assert_eq!(ins.package.vertical_split.overlays[0].anchor, "bottom_right");
            assert_eq!(ins.package.status_bar.buttons.len(), 2);
            assert!(ins.package.status_bar.overlays.is_empty());
            let _ = fs::remove_dir_all(&tmp);
        }

        let sheep_path = Path::new("/home/7yunluo/Downloads/滚滚呆萌咩.ssf");
        if sheep_path.is_file() {
            let tmp = std::env::temp_dir().join(format!("zg_ssf_sheep_{}", std::process::id()));
            let _ = fs::remove_dir_all(&tmp);
            let ins = import_ssf_file(sheep_path, &tmp).expect("import sheep ssf");
            assert!(ins.package.horizontal_combined.overlays.is_empty());
            assert!(ins.package.horizontal_split.overlays.is_empty());
            assert!(ins.package.vertical_combined.overlays.is_empty());
            assert!(ins.package.vertical_split.overlays.is_empty());
            assert_eq!(ins.package.status_bar.buttons.len(), 2);
            assert!(ins.package.status_bar.overlays.is_empty());
            let _ = fs::remove_dir_all(&tmp);
        }
    }

    #[test]
    fn parses_inline_separator_color_and_margins() {
        let ini = SsfIni::parse(
            "[Scheme_H1]\n\
             pic=skin1.png\n\
             separator=0xd8d8d8,22,196\n\
             [Scheme_V1]\n\
             pic=skin2.png\n\
             separator=0xcbcbcb,22,69\n",
        );
        let mut lookup = HashMap::new();
        lookup.insert("skin1.png".to_string(), "skin1.png".to_string());
        lookup.insert("skin2.png".to_string(), "skin2.png".to_string());
        let pkg = convert_ssf_ini_to_package(&ini, "emma", &lookup);
        assert!(pkg.horizontal_combined.separator.enabled);
        assert_eq!(pkg.horizontal_combined.separator.color, "#FFD8D8D8");
        assert_eq!(pkg.horizontal_combined.separator.left, 22);
        assert_eq!(pkg.horizontal_combined.separator.right, 196);
        assert!(pkg.vertical_combined.separator.enabled);
        assert_eq!(pkg.vertical_combined.separator.color, "#FFCBCBCB");
        assert_eq!(pkg.vertical_combined.separator.left, 22);
        assert_eq!(pkg.vertical_combined.separator.right, 69);

        let emma_path = Path::new("/home/7yunluo/Projects/输入法艾玛.ssf");
        if emma_path.is_file() {
            let tmp = std::env::temp_dir().join(format!("zg_ssf_emma_{}", std::process::id()));
            let _ = fs::remove_dir_all(&tmp);
            let ins = import_ssf_file(emma_path, &tmp).expect("import emma ssf");
            assert_eq!(ins.package.display.font_size, 24);
            assert_eq!(ins.package.horizontal_combined.separator.color, "#FFD8D8D8");
            assert_eq!(ins.package.horizontal_combined.separator.left, 22);
            assert_eq!(ins.package.horizontal_combined.separator.right, 196);
            let _ = fs::remove_dir_all(&tmp);
        }
    }
}
