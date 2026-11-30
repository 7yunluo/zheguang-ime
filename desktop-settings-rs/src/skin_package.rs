// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// ZheGuang Windows native skin package format (skin.json + image assets + .zgskin ZIP).

use image::codecs::gif::GifDecoder;
use image::codecs::png::PngDecoder;
use image::{imageops, AnimationDecoder, GenericImageView, ImageBuffer, Rgba, RgbaImage};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::fs;
use std::io::{BufReader, Cursor, Read, Write};
use std::path::{Component, Path, PathBuf};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

pub const SKIN_SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum SliceMode {
    #[default]
    Stretch,
    Tile,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum ImageFitMode {
    #[default]
    NineSlice,
    Cover,
}

fn default_one_f32() -> f32 {
    1.0
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SliceAxis {
    #[serde(default)]
    pub mode: SliceMode,
    #[serde(default)]
    pub start: i32,
    #[serde(default)]
    pub end: i32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct MarginBox {
    #[serde(default)]
    pub top: i32,
    #[serde(default)]
    pub bottom: i32,
    #[serde(default)]
    pub left: i32,
    #[serde(default)]
    pub right: i32,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct SeparatorSpec {
    #[serde(default)]
    pub enabled: bool,
    #[serde(default)]
    pub image: String,
    #[serde(default)]
    pub color: String,
    #[serde(default = "default_sep_thickness")]
    pub thickness: i32,
    #[serde(default)]
    pub left: i32,
    #[serde(default)]
    pub right: i32,
}

fn default_sep_thickness() -> i32 {
    1
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PageButtonSpec {
    #[serde(default)]
    pub image: String,
    #[serde(default)]
    pub hover_image: String,
    #[serde(default)]
    pub down_image: String,
    #[serde(default = "default_neg_one")]
    pub x: i32,
    #[serde(default = "default_neg_one")]
    pub y: i32,
}

fn default_neg_one() -> i32 {
    -1
}

impl Default for PageButtonSpec {
    fn default() -> Self {
        Self {
            image: String::new(),
            hover_image: String::new(),
            down_image: String::new(),
            x: -1,
            y: -1,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct OverlaySpec {
    #[serde(default)]
    pub image: String,
    /// "top_left" | "top_right" | "bottom_left" | "bottom_right" | "top_center" | "bottom_center"
    #[serde(default = "default_anchor")]
    pub anchor: String,
    #[serde(default)]
    pub offset_x: i32,
    #[serde(default)]
    pub offset_y: i32,
    #[serde(default)]
    pub above_text: bool,
}

fn default_anchor() -> String {
    "top_left".to_string()
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkinDisplayConfig {
    #[serde(default = "default_font_size")]
    pub font_size: i32,
    #[serde(default = "default_font_family")]
    pub font_ch: String,
    #[serde(default = "default_font_family")]
    pub font_en: String,
    #[serde(default = "default_pinyin_color")]
    pub pinyin_color: String,
    #[serde(default = "default_first_color")]
    pub first_candidate_color: String,
    #[serde(default = "default_cand_color")]
    pub candidate_color: String,
    #[serde(default)]
    pub number_color: String,
    #[serde(default)]
    pub first_number_color: String,
    #[serde(default)]
    pub comment_color: String,
    #[serde(default)]
    pub control_color: String,
    #[serde(default)]
    pub separator_color: String,
    #[serde(default)]
    pub highlight_bg_color: String,
    #[serde(default = "default_hover_pill_color")]
    pub hover_pill_color: String,
    #[serde(default)]
    pub text_shadow_color: String,
    #[serde(default)]
    pub background_color: String,
    #[serde(default)]
    pub border_color: String,
    #[serde(default)]
    pub border_width: f32,
    #[serde(default = "default_board_radius")]
    pub board_radius: i32,
    #[serde(default = "default_pill_radius")]
    pub pill_radius: i32,
    #[serde(default = "default_cand_gap")]
    pub candidate_gap: i32,
    #[serde(default = "default_vert_gap")]
    pub vertical_item_gap: i32,
    /// "space" ("1 你好") | "dot" ("1.你好") | "comma" ("1、你好") | "none" ("你好")
    #[serde(default = "default_number_format")]
    pub number_format: String,
    #[serde(default)]
    pub first_bold: bool,
    #[serde(default = "default_true")]
    pub show_page_arrows: bool,
    #[serde(default)]
    pub show_language_badge: bool,
    #[serde(default)]
    pub highlight_first_pill: bool,
    #[serde(default = "default_opacity")]
    pub opacity: f32,
    #[serde(default)]
    pub glow: bool,
}

fn default_font_size() -> i32 {
    16
}
fn default_font_family() -> String {
    "Microsoft YaHei UI".to_string()
}
fn default_pinyin_color() -> String {
    "#FF191B23".to_string()
}
fn default_first_color() -> String {
    "#FF455D97".to_string()
}
fn default_cand_color() -> String {
    "#FF191B23".to_string()
}
fn default_hover_pill_color() -> String {
    "#26808080".to_string()
}
fn default_board_radius() -> i32 {
    12
}
fn default_pill_radius() -> i32 {
    8
}
fn default_cand_gap() -> i32 {
    12
}
fn default_vert_gap() -> i32 {
    4
}
fn default_number_format() -> String {
    "dot".to_string()
}
fn default_true() -> bool {
    true
}
fn default_opacity() -> f32 {
    1.0
}

impl Default for SkinDisplayConfig {
    fn default() -> Self {
        Self {
            font_size: default_font_size(),
            font_ch: default_font_family(),
            font_en: default_font_family(),
            pinyin_color: default_pinyin_color(),
            first_candidate_color: default_first_color(),
            candidate_color: default_cand_color(),
            number_color: String::new(),
            first_number_color: String::new(),
            comment_color: String::new(),
            control_color: String::new(),
            separator_color: String::new(),
            highlight_bg_color: String::new(),
            hover_pill_color: default_hover_pill_color(),
            text_shadow_color: String::new(),
            background_color: String::new(),
            border_color: String::new(),
            border_width: 0.0,
            board_radius: default_board_radius(),
            pill_radius: default_pill_radius(),
            candidate_gap: default_cand_gap(),
            vertical_item_gap: default_vert_gap(),
            number_format: default_number_format(),
            first_bold: false,
            show_page_arrows: true,
            show_language_badge: false,
            highlight_first_pill: false,
            opacity: 1.0,
            glow: false,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CombinedScheme {
    #[serde(default)]
    pub image: String,
    #[serde(default)]
    pub image_mode: ImageFitMode,
    #[serde(default = "default_one_f32")]
    pub image_scale: f32,
    #[serde(default)]
    pub image_offset_x: f32,
    #[serde(default)]
    pub image_offset_y: f32,
    #[serde(default = "default_one_f32")]
    pub image_opacity: f32,
    #[serde(default)]
    pub horizontal_slice: SliceAxis,
    #[serde(default)]
    pub vertical_slice: SliceAxis,
    #[serde(default)]
    pub pinyin_margin: MarginBox,
    #[serde(default)]
    pub candidate_margin: MarginBox,
    #[serde(default)]
    pub separator: SeparatorSpec,
    #[serde(default)]
    pub prev_page: PageButtonSpec,
    #[serde(default)]
    pub next_page: PageButtonSpec,
    #[serde(default)]
    pub highlight_image: String,
    #[serde(default)]
    pub highlight_slice: MarginBox,
    #[serde(default)]
    pub overlays: Vec<OverlaySpec>,
}

impl Default for CombinedScheme {
    fn default() -> Self {
        Self {
            image: String::new(),
            image_mode: ImageFitMode::NineSlice,
            image_scale: 1.0,
            image_offset_x: 0.0,
            image_offset_y: 0.0,
            image_opacity: 1.0,
            horizontal_slice: SliceAxis::default(),
            vertical_slice: SliceAxis::default(),
            pinyin_margin: MarginBox::default(),
            candidate_margin: MarginBox::default(),
            separator: SeparatorSpec::default(),
            prev_page: PageButtonSpec::default(),
            next_page: PageButtonSpec::default(),
            highlight_image: String::new(),
            highlight_slice: MarginBox::default(),
            overlays: Vec::new(),
        }
    }
}

impl CombinedScheme {
    pub fn has_image(&self) -> bool {
        !self.image.trim().is_empty()
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SplitScheme {
    #[serde(default)]
    pub pinyin_image: String,
    #[serde(default)]
    pub pinyin_image_mode: ImageFitMode,
    #[serde(default = "default_one_f32")]
    pub pinyin_image_scale: f32,
    #[serde(default)]
    pub pinyin_image_offset_x: f32,
    #[serde(default)]
    pub pinyin_image_offset_y: f32,
    #[serde(default = "default_one_f32")]
    pub pinyin_image_opacity: f32,
    #[serde(default)]
    pub pinyin_horizontal_slice: SliceAxis,
    #[serde(default)]
    pub pinyin_vertical_slice: SliceAxis,
    #[serde(default)]
    pub pinyin_margin: MarginBox,
    #[serde(default)]
    pub candidate_image: String,
    #[serde(default)]
    pub candidate_image_mode: ImageFitMode,
    #[serde(default = "default_one_f32")]
    pub candidate_image_scale: f32,
    #[serde(default)]
    pub candidate_image_offset_x: f32,
    #[serde(default)]
    pub candidate_image_offset_y: f32,
    #[serde(default = "default_one_f32")]
    pub candidate_image_opacity: f32,
    #[serde(default)]
    pub candidate_horizontal_slice: SliceAxis,
    #[serde(default)]
    pub candidate_vertical_slice: SliceAxis,
    #[serde(default)]
    pub candidate_margin: MarginBox,
    #[serde(default = "default_window_gap")]
    pub window_gap: i32,
    #[serde(default)]
    pub prev_page: PageButtonSpec,
    #[serde(default)]
    pub next_page: PageButtonSpec,
    #[serde(default)]
    pub overlays: Vec<OverlaySpec>,
}

fn default_window_gap() -> i32 {
    4
}

impl Default for SplitScheme {
    fn default() -> Self {
        Self {
            pinyin_image: String::new(),
            pinyin_image_mode: ImageFitMode::NineSlice,
            pinyin_image_scale: 1.0,
            pinyin_image_offset_x: 0.0,
            pinyin_image_offset_y: 0.0,
            pinyin_image_opacity: 1.0,
            pinyin_horizontal_slice: SliceAxis::default(),
            pinyin_vertical_slice: SliceAxis::default(),
            pinyin_margin: MarginBox::default(),
            candidate_image: String::new(),
            candidate_image_mode: ImageFitMode::NineSlice,
            candidate_image_scale: 1.0,
            candidate_image_offset_x: 0.0,
            candidate_image_offset_y: 0.0,
            candidate_image_opacity: 1.0,
            candidate_horizontal_slice: SliceAxis::default(),
            candidate_vertical_slice: SliceAxis::default(),
            candidate_margin: MarginBox::default(),
            window_gap: default_window_gap(),
            prev_page: PageButtonSpec::default(),
            next_page: PageButtonSpec::default(),
            overlays: Vec::new(),
        }
    }
}

impl SplitScheme {
    pub fn has_candidate_image(&self) -> bool {
        !self.candidate_image.trim().is_empty()
    }
    pub fn has_pinyin_image(&self) -> bool {
        !self.pinyin_image.trim().is_empty()
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct StatusBarButton {
    /// "cn_en" | "biaodian" | "fan_jian" | "quan_ban" | "skinmanager" | "menu" | "softkeyboard"
    #[serde(default)]
    pub role: String,
    #[serde(default)]
    pub x: i32,
    #[serde(default)]
    pub y: i32,
    #[serde(default)]
    pub images: Vec<String>,
    #[serde(default)]
    pub hover_images: Vec<String>,
    #[serde(default)]
    pub down_images: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StatusBarSpec {
    #[serde(default)]
    pub image: String,
    #[serde(default)]
    pub image_mode: ImageFitMode,
    #[serde(default = "default_one_f32")]
    pub image_scale: f32,
    #[serde(default)]
    pub image_offset_x: f32,
    #[serde(default)]
    pub image_offset_y: f32,
    #[serde(default = "default_one_f32")]
    pub image_opacity: f32,
    #[serde(default)]
    pub buttons: Vec<StatusBarButton>,
    #[serde(default)]
    pub overlays: Vec<OverlaySpec>,
}

impl Default for StatusBarSpec {
    fn default() -> Self {
        Self {
            image: String::new(),
            image_mode: ImageFitMode::NineSlice,
            image_scale: 1.0,
            image_offset_x: 0.0,
            image_offset_y: 0.0,
            image_opacity: 1.0,
            buttons: Vec::new(),
            overlays: Vec::new(),
        }
    }
}

impl StatusBarSpec {
    pub fn has_content(&self) -> bool {
        !self.image.trim().is_empty() || !self.buttons.is_empty() || !self.overlays.is_empty()
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkinPackage {
    #[serde(default = "default_schema_version")]
    pub schema_version: u32,
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub author: String,
    #[serde(default)]
    pub version: String,
    #[serde(default)]
    pub description: String,
    /// "zgskin" | "ssf" | "custom"
    #[serde(default = "default_source_format")]
    pub source_format: String,
    #[serde(default)]
    pub preview_image: String,
    #[serde(default)]
    pub square_preview_image: String,
    #[serde(default)]
    pub display: SkinDisplayConfig,
    #[serde(default)]
    pub horizontal_combined: CombinedScheme,
    #[serde(default)]
    pub horizontal_split: SplitScheme,
    #[serde(default)]
    pub vertical_combined: CombinedScheme,
    #[serde(default)]
    pub vertical_split: SplitScheme,
    #[serde(default)]
    pub status_bar: StatusBarSpec,
}

impl SkinPackage {
    pub fn has_any_candidate_image(&self) -> bool {
        self.horizontal_combined.has_image()
            || self.vertical_combined.has_image()
            || self.horizontal_split.has_candidate_image()
            || self.vertical_split.has_candidate_image()
    }
}

fn default_schema_version() -> u32 {
    SKIN_SCHEMA_VERSION
}
fn default_source_format() -> String {
    "zgskin".to_string()
}

impl Default for SkinPackage {
    fn default() -> Self {
        Self {
            schema_version: SKIN_SCHEMA_VERSION,
            id: String::new(),
            name: "自定义皮肤".to_string(),
            author: String::new(),
            version: "1.0".to_string(),
            description: String::new(),
            source_format: "custom".to_string(),
            preview_image: String::new(),
            square_preview_image: String::new(),
            display: SkinDisplayConfig {
                background_color: "#FFEBEDF9".to_string(),
                border_color: "#66C3C6D5".to_string(),
                border_width: 1.0,
                board_radius: 14,
                pill_radius: 7,
                highlight_first_pill: true,
                highlight_bg_color: "#29455D97".to_string(),
                ..SkinDisplayConfig::default()
            },
            horizontal_combined: CombinedScheme {
                image_mode: ImageFitMode::Cover,
                pinyin_margin: MarginBox {
                    top: 8,
                    bottom: 4,
                    left: 12,
                    right: 12,
                },
                candidate_margin: MarginBox {
                    top: 4,
                    bottom: 8,
                    left: 12,
                    right: 12,
                },
                ..CombinedScheme::default()
            },
            horizontal_split: SplitScheme {
                pinyin_image_mode: ImageFitMode::Cover,
                candidate_image_mode: ImageFitMode::Cover,
                pinyin_margin: MarginBox {
                    top: 6,
                    bottom: 6,
                    left: 12,
                    right: 12,
                },
                candidate_margin: MarginBox {
                    top: 8,
                    bottom: 8,
                    left: 12,
                    right: 12,
                },
                ..SplitScheme::default()
            },
            vertical_combined: CombinedScheme {
                image_mode: ImageFitMode::Cover,
                pinyin_margin: MarginBox {
                    top: 8,
                    bottom: 4,
                    left: 12,
                    right: 12,
                },
                candidate_margin: MarginBox {
                    top: 4,
                    bottom: 8,
                    left: 12,
                    right: 12,
                },
                ..CombinedScheme::default()
            },
            vertical_split: SplitScheme {
                pinyin_image_mode: ImageFitMode::Cover,
                candidate_image_mode: ImageFitMode::Cover,
                pinyin_margin: MarginBox {
                    top: 6,
                    bottom: 6,
                    left: 12,
                    right: 12,
                },
                candidate_margin: MarginBox {
                    top: 8,
                    bottom: 8,
                    left: 12,
                    right: 12,
                },
                ..SplitScheme::default()
            },
            status_bar: StatusBarSpec {
                image_mode: ImageFitMode::Cover,
                ..StatusBarSpec::default()
            },
        }
    }
}

#[derive(Debug, Clone)]
pub struct InstalledSkin {
    pub dir: PathBuf,
    pub package: SkinPackage,
}

/// Validates a relative asset path inside a skin folder (no traversal / absolute paths).
pub fn is_safe_asset_rel(rel: &str) -> bool {
    let trimmed = rel.trim();
    if trimmed.is_empty() || trimmed.len() > 240 {
        return false;
    }
    let normalized = trimmed.replace('\\', "/");
    let p = Path::new(&normalized);
    if p.is_absolute() {
        return false;
    }
    for comp in p.components() {
        match comp {
            Component::Normal(_) => {}
            _ => return false,
        }
    }
    true
}

pub fn safe_asset_path(skin_dir: &Path, rel: &str) -> Option<PathBuf> {
    if !is_safe_asset_rel(rel) {
        return None;
    }
    let normalized = rel.trim().replace('\\', "/");
    let candidate = skin_dir.join(&normalized);
    if candidate.is_file() {
        return Some(candidate);
    }
    // Case-insensitive fallback (common in Windows skin.ini files)
    let target_lower = normalized.to_ascii_lowercase();
    if let Ok(rd) = fs::read_dir(skin_dir) {
        for entry in rd.flatten() {
            if let Some(fname) = entry.file_name().to_str() {
                if fname.to_ascii_lowercase() == target_lower && entry.path().is_file() {
                    return Some(entry.path());
                }
            }
        }
    }
    None
}

/// Generates a filesystem-safe unique folder id for a new skin.
pub fn make_unique_skin_id(skins_dir: &Path, raw_name: &str) -> String {
    let mut slug = String::new();
    let mut prev_dash = false;
    for ch in raw_name.trim().chars() {
        if ch.is_ascii_alphanumeric() {
            slug.push(ch.to_ascii_lowercase());
            prev_dash = false;
        } else if ch >= '\u{4E00}' && ch <= '\u{9FFF}' {
            slug.push(ch);
            prev_dash = false;
        } else if !prev_dash && !slug.is_empty() {
            slug.push('-');
            prev_dash = true;
        }
        if slug.chars().count() >= 36 {
            break;
        }
    }
    let base = slug.trim_matches('-').to_string();
    let base = if base.is_empty() {
        "skin".to_string()
    } else {
        base
    };
    if !skins_dir.join(&base).exists() {
        return base;
    }
    for i in 2..=999 {
        let cand = format!("{base}-{i}");
        if !skins_dir.join(&cand).exists() {
            return cand;
        }
    }
    format!(
        "{base}-{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(1)
    )
}

pub fn load_skin_package_from_dir(dir: &Path) -> Result<SkinPackage, String> {
    let manifest_path = dir.join("skin.json");
    let raw = fs::read_to_string(&manifest_path)
        .map_err(|e| format!("读取 skin.json 失败: {e}"))?;
    let mut pkg: SkinPackage = serde_json::from_str(&raw)
        .map_err(|e| format!("解析 skin.json 失败: {e}"))?;
    if pkg.id.trim().is_empty() {
        pkg.id = dir
            .file_name()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_default();
    }
    if pkg.name.trim().is_empty() {
        pkg.name = pkg.id.clone();
    }
    Ok(pkg)
}

pub fn save_skin_package_to_dir(dir: &Path, pkg: &SkinPackage) -> Result<(), String> {
    fs::create_dir_all(dir).map_err(|e| format!("创建皮肤目录失败: {e}"))?;
    let json = serde_json::to_string_pretty(pkg)
        .map_err(|e| format!("序列化 skin.json 失败: {e}"))?;
    let manifest_path = dir.join("skin.json");
    if !crate::paths::write_file_atomically(&manifest_path, &json) {
        return Err("写入 skin.json 失败".to_string());
    }
    Ok(())
}

pub fn list_installed_skins(skins_dir: &Path) -> Vec<InstalledSkin> {
    let mut out = Vec::new();
    let Ok(rd) = fs::read_dir(skins_dir) else {
        return out;
    };
    for entry in rd.flatten() {
        let path = entry.path();
        if !path.is_dir() {
            continue;
        }
        if let Ok(pkg) = load_skin_package_from_dir(&path) {
            out.push(InstalledSkin {
                dir: path,
                package: pkg,
            });
        }
    }
    out.sort_by(|a, b| a.package.name.cmp(&b.package.name));
    out
}

pub fn create_blank_skin(skins_dir: &Path, name: &str) -> Result<InstalledSkin, String> {
    let clean_name = if name.trim().is_empty() {
        "我的自定义皮肤"
    } else {
        name.trim()
    };
    let id = make_unique_skin_id(skins_dir, clean_name);
    let dir = skins_dir.join(&id);
    let mut pkg = SkinPackage::default();
    pkg.id = id;
    pkg.name = clean_name.to_string();
    pkg.author = "用户自定义".to_string();
    pkg.source_format = "custom".to_string();
    save_skin_package_to_dir(&dir, &pkg)?;
    Ok(InstalledSkin { dir, package: pkg })
}

pub fn delete_skin_package(skins_dir: &Path, skin_id: &str) -> Result<(), String> {
    if !is_safe_asset_rel(skin_id) {
        return Err("非法的皮肤标识".to_string());
    }
    let dir = skins_dir.join(skin_id);
    if !dir.exists() {
        return Ok(());
    }
    fs::remove_dir_all(&dir).map_err(|e| format!("删除皮肤失败: {e}"))
}

pub fn copy_image_into_skin(
    skin_dir: &Path,
    src_path: &Path,
    slot_stem: &str,
) -> Result<String, String> {
    let ext = src_path
        .extension()
        .and_then(|s| s.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_else(|| "png".to_string());
    if !matches!(ext.as_str(), "png" | "apng" | "jpg" | "jpeg" | "bmp" | "gif" | "webp") {
        return Err("仅支持 PNG / APNG / GIF / JPG / BMP / WebP 图片".to_string());
    }
    // Validate decodable image
    let bytes = fs::read(src_path).map_err(|e| format!("读取图片失败: {e}"))?;
    image::load_from_memory(&bytes).map_err(|e| format!("图片格式无效: {e}"))?;
    let dest_name = format!("{slot_stem}.{ext}");
    fs::create_dir_all(skin_dir).map_err(|e| format!("创建目录失败: {e}"))?;
    fs::write(skin_dir.join(&dest_name), &bytes).map_err(|e| format!("复制图片失败: {e}"))?;
    Ok(dest_name)
}

/// Collects all unique asset filenames referenced by a SkinPackage.
pub fn collect_referenced_assets(pkg: &SkinPackage) -> BTreeSet<String> {
    let mut set = BTreeSet::new();
    let mut push = |s: &str| {
        let t = s.trim();
        if is_safe_asset_rel(t) {
            set.insert(t.to_string());
        }
    };
    push(&pkg.preview_image);
    push(&pkg.square_preview_image);
    for c in [&pkg.horizontal_combined, &pkg.vertical_combined] {
        push(&c.image);
        push(&c.separator.image);
        push(&c.prev_page.image);
        push(&c.prev_page.hover_image);
        push(&c.prev_page.down_image);
        push(&c.next_page.image);
        push(&c.next_page.hover_image);
        push(&c.next_page.down_image);
        push(&c.highlight_image);
        for ov in &c.overlays {
            push(&ov.image);
        }
    }
    for s in [&pkg.horizontal_split, &pkg.vertical_split] {
        push(&s.pinyin_image);
        push(&s.candidate_image);
        push(&s.prev_page.image);
        push(&s.prev_page.hover_image);
        push(&s.prev_page.down_image);
        push(&s.next_page.image);
        push(&s.next_page.hover_image);
        push(&s.next_page.down_image);
        for ov in &s.overlays {
            push(&ov.image);
        }
    }
    push(&pkg.status_bar.image);
    for b in &pkg.status_bar.buttons {
        for img in &b.images {
            push(img);
        }
        for img in &b.hover_images {
            push(img);
        }
        for img in &b.down_images {
            push(img);
        }
    }
    for ov in &pkg.status_bar.overlays {
        push(&ov.image);
    }
    set
}

/// Exports an installed skin folder to a portable `.zgskin` ZIP archive.
pub fn export_zgskin_zip(skin_dir: &Path, dest_zip: &Path) -> Result<(), String> {
    let pkg = load_skin_package_from_dir(skin_dir)?;
    let file = fs::File::create(dest_zip).map_err(|e| format!("创建导出文件失败: {e}"))?;
    let mut zw = ZipWriter::new(file);
    let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);

    let manifest = serde_json::to_string_pretty(&pkg)
        .map_err(|e| format!("序列化 skin.json 失败: {e}"))?;
    zw.start_file("skin.json", opts)
        .map_err(|e| format!("写入压缩包失败: {e}"))?;
    zw.write_all(manifest.as_bytes())
        .map_err(|e| format!("写入 skin.json 失败: {e}"))?;

    for asset in collect_referenced_assets(&pkg) {
        if let Some(src) = safe_asset_path(skin_dir, &asset) {
            if let Ok(bytes) = fs::read(&src) {
                zw.start_file(asset.replace('\\', "/"), opts)
                    .map_err(|e| format!("写入图片 {asset} 失败: {e}"))?;
                zw.write_all(&bytes)
                    .map_err(|e| format!("写入图片 {asset} 失败: {e}"))?;
            }
        }
    }
    zw.finish().map_err(|e| format!("完成压缩包失败: {e}"))?;
    Ok(())
}

/// Imports a `.zgskin` ZIP archive into `<skins_dir>/<unique_id>/`.
pub fn import_zgskin_zip(zip_path: &Path, skins_dir: &Path) -> Result<InstalledSkin, String> {
    let file = fs::File::open(zip_path).map_err(|e| format!("打开 .zgskin 失败: {e}"))?;
    let mut archive = ZipArchive::new(file).map_err(|e| format!("不是有效的 .zgskin 压缩包: {e}"))?;

    // First locate and parse skin.json
    let mut manifest_str = String::new();
    {
        let mut mf = archive
            .by_name("skin.json")
            .map_err(|_| "压缩包中缺少 skin.json".to_string())?;
        mf.read_to_string(&mut manifest_str)
            .map_err(|e| format!("读取 skin.json 失败: {e}"))?;
    }
    let mut pkg: SkinPackage = serde_json::from_str(&manifest_str)
        .map_err(|e| format!("解析 skin.json 失败: {e}"))?;
    let fallback_name = zip_path
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| "imported-skin".to_string());
    if pkg.name.trim().is_empty() {
        pkg.name = fallback_name.clone();
    }
    let id = make_unique_skin_id(skins_dir, &pkg.name);
    pkg.id = id.clone();

    let dest_dir = skins_dir.join(&id);
    fs::create_dir_all(&dest_dir).map_err(|e| format!("创建皮肤目录失败: {e}"))?;

    for i in 0..archive.len() {
        let Ok(mut entry) = archive.by_index(i) else {
            continue;
        };
        if entry.is_dir() {
            continue;
        }
        let name = entry.name().replace('\\', "/");
        if name == "skin.json" || !is_safe_asset_rel(&name) {
            continue;
        }
        // Guard against oversized bombs (> 20 MB per asset)
        if entry.size() > 20 * 1024 * 1024 {
            continue;
        }
        let mut buf = Vec::with_capacity(entry.size() as usize);
        if entry.read_to_end(&mut buf).is_ok() {
            let target = dest_dir.join(&name);
            if let Some(parent) = target.parent() {
                let _ = fs::create_dir_all(parent);
            }
            let _ = fs::write(target, &buf);
        }
    }

    save_skin_package_to_dir(&dest_dir, &pkg)?;
    Ok(InstalledSkin {
        dir: dest_dir,
        package: pkg,
    })
}

/// Parses "#RRGGBB", "#AARRGGBB", or "0xAARRGGBB" into ARGB u32.
pub fn parse_hex_argb(raw: &str) -> Option<u32> {
    let mut s = raw.trim();
    if s.is_empty() {
        return None;
    }
    if let Some(rest) = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X")) {
        s = rest;
    } else if let Some(rest) = s.strip_prefix('#') {
        s = rest;
    }
    match s.len() {
        6 => u32::from_str_radix(s, 16)
            .ok()
            .map(|v| 0xFF00_0000 | (v & 0x00FF_FFFF)),
        8 => u32::from_str_radix(s, 16).ok(),
        _ => None,
    }
}

#[allow(dead_code)]
pub fn format_hex_argb(argb: u32) -> String {
    if (argb >> 24) == 0xFF {
        format!("#{:06X}", argb & 0x00FF_FFFF)
    } else {
        format!("#{:08X}", argb)
    }
}

/// Scans opaque bounding box `(left, top, right_excl, bottom_excl)` across `alpha >= 16`.
/// Mirrors C++ `AnimatedBitmap` opaque bbox scan in `windows/server/animated_bitmap.cpp`.
#[allow(dead_code)]
pub fn detect_opaque_bounds(src: &RgbaImage) -> (u32, u32, u32, u32) {
    let (w, h) = src.dimensions();
    if w == 0 || h == 0 {
        return (0, 0, 0, 0);
    }
    let mut min_x = w;
    let mut min_y = h;
    let mut max_x = 0u32;
    let mut max_y = 0u32;
    let mut found = false;
    for y in 0..h {
        for x in 0..w {
            if src.get_pixel(x, y)[3] >= 16 {
                min_x = min_x.min(x);
                min_y = min_y.min(y);
                max_x = max_x.max(x);
                max_y = max_y.max(y);
                found = true;
            }
        }
    }
    if found {
        (min_x, min_y, max_x + 1, max_y + 1)
    } else {
        (0, 0, w, h)
    }
}

/// Computes destination draw rect `(left, top, right, bottom)` for a Cover-mode background image.
/// Exact 1:1 mirror of C++ `computeCoverImageDrawRect` in `windows/server/d2d_popup_layout.cpp`.
pub fn compute_cover_image_draw_rect(
    panel_left: f32,
    panel_top: f32,
    panel_right: f32,
    panel_bottom: f32,
    src_w: f32,
    src_h: f32,
    image_scale: f32,
    image_offset_x: f32,
    image_offset_y: f32,
) -> (f32, f32, f32, f32) {
    let panel_w = panel_right - panel_left;
    let panel_h = panel_bottom - panel_top;
    if panel_w <= 0.0 || panel_h <= 0.0 || src_w <= 0.0 || src_h <= 0.0 {
        return (panel_left, panel_top, panel_right, panel_bottom);
    }
    let safe_scale = if image_scale.is_finite() && image_scale > 0.0 {
        image_scale.clamp(0.2, 5.0)
    } else {
        1.0
    };
    let safe_off_x = if image_offset_x.is_finite() {
        image_offset_x.clamp(-5.0, 5.0)
    } else {
        0.0
    };
    let safe_off_y = if image_offset_y.is_finite() {
        image_offset_y.clamp(-5.0, 5.0)
    } else {
        0.0
    };
    let base_scale = (panel_w / src_w).max(panel_h / src_h);
    let eff_scale = base_scale * safe_scale;
    let draw_w = src_w * eff_scale;
    let draw_h = src_h * eff_scale;
    let draw_x = panel_left + (panel_w - draw_w) * 0.5 + safe_off_x * draw_w;
    let draw_y = panel_top + (panel_h - draw_h) * 0.5 + safe_off_y * draw_h;
    (draw_x, draw_y, draw_x + draw_w, draw_y + draw_h)
}

/// Detects the inner vertical text-box bounds `(inner_top, inner_bottom_exclusive)` inside a
/// 9-slice skin frame by inspecting the horizontal stretch band `[h_slice.start, w - h_slice.end)`.
/// Mirrors C++ `detectFrameInnerVerticalBounds` in `windows/server/animated_bitmap.cpp`.
#[allow(dead_code)]
pub fn detect_frame_inner_vertical_bounds(src: &RgbaImage, h_slice: SliceAxis) -> (u32, u32) {
    let w = src.width();
    let h = src.height();
    if w == 0 || h == 0 {
        return (0, h);
    }

    let mut x0 = w / 4;
    let mut x1 = ((w * 3) / 4).max(x0 + 1).min(w);
    if h_slice.start >= 0 && h_slice.end >= 0 && (h_slice.start + h_slice.end) < w as i32 {
        let sx0 = (h_slice.start as u32).min(w - 1);
        let sx1 = (w.saturating_sub(h_slice.end as u32)).clamp(sx0 + 1, w);
        if sx1.saturating_sub(sx0) >= 2 {
            x0 = sx0;
            x1 = sx1;
        }
    }
    let band_w = (x1 - x0).max(1) as usize;

    let find_opaque_span = |alpha_thresh: u8| -> Option<(u32, u32)> {
        let mut first: Option<u32> = None;
        let mut last: u32 = 0;
        for y in 0..h {
            let mut cnt = 0usize;
            for x in x0..x1 {
                if src.get_pixel(x, y)[3] >= alpha_thresh {
                    cnt += 1;
                }
            }
            if cnt * 2 >= band_w {
                if first.is_none() {
                    first = Some(y);
                }
                last = y;
            }
        }
        first.map(|f| (f, last + 1))
    };

    let Some((card_top, card_bot)) = find_opaque_span(128).or_else(|| find_opaque_span(24)) else {
        return (0, h);
    };
    let card_h = card_bot.saturating_sub(card_top);
    if card_h < 12 {
        return (card_top, card_bot);
    }

    let row_median = |y: u32| -> [i32; 4] {
        let mut rs = Vec::with_capacity(band_w);
        let mut gs = Vec::with_capacity(band_w);
        let mut bs = Vec::with_capacity(band_w);
        let mut a_s = Vec::with_capacity(band_w);
        for x in x0..x1 {
            let p = src.get_pixel(x, y).0;
            rs.push(p[0] as i32);
            gs.push(p[1] as i32);
            bs.push(p[2] as i32);
            a_s.push(p[3] as i32);
        }
        let mid = rs.len() / 2;
        rs.select_nth_unstable(mid);
        gs.select_nth_unstable(mid);
        bs.select_nth_unstable(mid);
        a_s.select_nth_unstable(mid);
        [rs[mid], gs[mid], bs[mid], a_s[mid]]
    };

    let ref_top = row_median(card_top + (card_h / 4).max(1));
    let ref_bot = row_median(card_top + ((card_h * 3) / 4).max(1));

    let row_matches_ref = |y: u32, rref: [i32; 4]| -> bool {
        let min_a = (rref[3] - 32).max(24);
        let mut matched = 0usize;
        for x in x0..x1 {
            let p = src.get_pixel(x, y).0;
            if (p[3] as i32) >= min_a
                && (p[0] as i32 - rref[0]).abs() <= 32
                && (p[1] as i32 - rref[1]).abs() <= 32
                && (p[2] as i32 - rref[2]).abs() <= 32
            {
                matched += 1;
            }
        }
        matched * 100 >= band_w * 82
    };

    let max_border = (card_h / 3).min(24);
    let mut inner_top = None;
    for y in card_top..(card_top + max_border) {
        if row_matches_ref(y, ref_top) {
            inner_top = Some(y);
            break;
        }
    }
    let inner_top = inner_top.unwrap_or_else(|| card_top + max_border.min(4));

    let mut inner_bot = None;
    for y in (card_bot.saturating_sub(max_border)..card_bot).rev() {
        if row_matches_ref(y, ref_bot) {
            inner_bot = Some(y + 1);
            break;
        }
    }
    let inner_bot = inner_bot.unwrap_or_else(|| card_bot.saturating_sub(max_border.min(4)));

    if inner_bot.saturating_sub(inner_top) < (card_h / 3).max(12) {
        (card_top, card_bot)
    } else {
        (inner_top, inner_bot)
    }
}

/// Renders a 9-slice image with independent horizontal & vertical Stretch/Tile modes.
/// Matches the exact pixel math of `D2dPopupWindow::drawNineSlice` on Windows.
#[allow(dead_code)]
pub fn render_nine_slice_rgba(
    src: &RgbaImage,
    dst_w: u32,
    dst_h: u32,
    h_slice: SliceAxis,
    v_slice: SliceAxis,
) -> RgbaImage {
    render_nine_slice_rgba_scaled(src, dst_w, dst_h, h_slice, v_slice, 1.0)
}

/// Renders a 9-slice image whose corners and border thickness scale uniformly by `art_scale`.
pub fn render_nine_slice_rgba_scaled(
    src: &RgbaImage,
    dst_w: u32,
    dst_h: u32,
    h_slice: SliceAxis,
    v_slice: SliceAxis,
    art_scale: f32,
) -> RgbaImage {
    let dst_w = dst_w.max(1);
    let dst_h = dst_h.max(1);
    let sw = src.width();
    let sh = src.height();
    if sw == 0 || sh == 0 {
        return ImageBuffer::from_pixel(dst_w, dst_h, Rgba([0, 0, 0, 0]));
    }
    let eff_scale = if art_scale.is_finite() && art_scale > 0.05 {
        art_scale
    } else {
        1.0
    };

    let mut sl = h_slice.start.max(0) as u32;
    let mut sr = h_slice.end.max(0) as u32;
    if sl + sr >= sw && sl + sr > 0 {
        let scale = (sw.saturating_sub(1)) as f32 / (sl + sr) as f32;
        sl = (sl as f32 * scale) as u32;
        sr = (sr as f32 * scale) as u32;
    }
    let mut st = v_slice.start.max(0) as u32;
    let mut sb = v_slice.end.max(0) as u32;
    if st + sb >= sh && st + sb > 0 {
        let scale = (sh.saturating_sub(1)) as f32 / (st + sb) as f32;
        st = (st as f32 * scale) as u32;
        sb = (sb as f32 * scale) as u32;
    }

    let dl = ((sl as f32 * eff_scale).round() as u32).min(dst_w);
    let dr = ((sr as f32 * eff_scale).round() as u32).min(dst_w.saturating_sub(dl));
    let dt = ((st as f32 * eff_scale).round() as u32).min(dst_h);
    let db = ((sb as f32 * eff_scale).round() as u32).min(dst_h.saturating_sub(dt));

    let smw = sw.saturating_sub(sl + sr);
    let smh = sh.saturating_sub(st + sb);
    let dmw = dst_w.saturating_sub(dl + dr);
    let dmh = dst_h.saturating_sub(dt + db);

    let mut out = ImageBuffer::from_pixel(dst_w, dst_h, Rgba([0, 0, 0, 0]));

    let blit_region = |out: &mut RgbaImage,
                       sx: u32,
                       sy: u32,
                       rw: u32,
                       rh: u32,
                       dx: u32,
                       dy: u32,
                       dw: u32,
                       dh: u32,
                       h_mode: SliceMode,
                       v_mode: SliceMode| {
        if rw == 0 || rh == 0 || dw == 0 || dh == 0 {
            return;
        }
        let sub = src.view(sx, sy, rw, rh).to_image();
        let tile_w = ((rw as f32 * eff_scale).round() as u32).max(1);
        let tile_h = ((rh as f32 * eff_scale).round() as u32).max(1);
        match (h_mode, v_mode) {
            (SliceMode::Stretch, SliceMode::Stretch) => {
                let resized = if rw == dw && rh == dh {
                    sub
                } else {
                    imageops::resize(&sub, dw, dh, imageops::FilterType::Triangle)
                };
                imageops::overlay(out, &resized, dx as i64, dy as i64);
            }
            (SliceMode::Tile, SliceMode::Stretch) => {
                let tile = if rw == tile_w && rh == dh {
                    sub
                } else {
                    imageops::resize(&sub, tile_w, dh, imageops::FilterType::Triangle)
                };
                let mut x = 0;
                while x < dw {
                    let cw = tile_w.min(dw - x);
                    let piece = tile.view(0, 0, cw, dh).to_image();
                    imageops::overlay(out, &piece, (dx + x) as i64, dy as i64);
                    x += tile_w;
                }
            }
            (SliceMode::Stretch, SliceMode::Tile) => {
                let tile = if rw == dw && rh == tile_h {
                    sub
                } else {
                    imageops::resize(&sub, dw, tile_h, imageops::FilterType::Triangle)
                };
                let mut y = 0;
                while y < dh {
                    let ch = tile_h.min(dh - y);
                    let piece = tile.view(0, 0, dw, ch).to_image();
                    imageops::overlay(out, &piece, dx as i64, (dy + y) as i64);
                    y += tile_h;
                }
            }
            (SliceMode::Tile, SliceMode::Tile) => {
                let tile = if rw == tile_w && rh == tile_h {
                    sub
                } else {
                    imageops::resize(&sub, tile_w, tile_h, imageops::FilterType::Triangle)
                };
                let mut y = 0;
                while y < dh {
                    let ch = tile_h.min(dh - y);
                    let mut x = 0;
                    while x < dw {
                        let cw = tile_w.min(dw - x);
                        let piece = tile.view(0, 0, cw, ch).to_image();
                        imageops::overlay(out, &piece, (dx + x) as i64, (dy + y) as i64);
                        x += tile_w;
                    }
                    y += tile_h;
                }
            }
        }
    };

    // 4 Corners (1:1 / stretch if clamped)
    blit_region(&mut out, 0, 0, sl, st, 0, 0, dl, dt, SliceMode::Stretch, SliceMode::Stretch);
    blit_region(&mut out, sw - sr, 0, sr, st, dst_w - dr, 0, dr, dt, SliceMode::Stretch, SliceMode::Stretch);
    blit_region(&mut out, 0, sh - sb, sl, sb, 0, dst_h - db, dl, db, SliceMode::Stretch, SliceMode::Stretch);
    blit_region(&mut out, sw - sr, sh - sb, sr, sb, dst_w - dr, dst_h - db, dr, db, SliceMode::Stretch, SliceMode::Stretch);

    // Top & Bottom edges
    blit_region(&mut out, sl, 0, smw, st, dl, 0, dmw, dt, h_slice.mode, SliceMode::Stretch);
    blit_region(&mut out, sl, sh - sb, smw, sb, dl, dst_h - db, dmw, db, h_slice.mode, SliceMode::Stretch);

    // Left & Right edges
    blit_region(&mut out, 0, st, sl, smh, 0, dt, dl, dmh, SliceMode::Stretch, v_slice.mode);
    blit_region(&mut out, sw - sr, st, sr, smh, dst_w - dr, dt, dr, dmh, SliceMode::Stretch, v_slice.mode);

    // Center
    blit_region(&mut out, sl, st, smw, smh, dl, dt, dmw, dmh, h_slice.mode, v_slice.mode);

    out
}

#[derive(Debug, Clone)]
pub struct AnimatedRgbaFrame {
    pub image: RgbaImage,
    pub delay_ms: u32,
}

/// Loads static or animated (GIF / APNG) RGBA frames for WYSIWYG preview.
pub fn load_animated_rgba_frames(path: &Path, max_frames: usize) -> Vec<AnimatedRgbaFrame> {
    let Ok(bytes) = fs::read(path) else {
        return Vec::new();
    };
    let cap = max_frames.max(1);

    // 1. GIF animation
    if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        if let Ok(decoder) = GifDecoder::new(Cursor::new(&bytes)) {
            let mut frames = Vec::new();
            for frame in decoder.into_frames().take(cap).flatten() {
                let (num, den) = frame.delay().numer_denom_ms();
                let ms = if den == 0 {
                    100
                } else {
                    (num / den).clamp(20, 5000)
                };
                frames.push(AnimatedRgbaFrame {
                    image: frame.into_buffer(),
                    delay_ms: ms,
                });
            }
            if !frames.is_empty() {
                return frames;
            }
        }
    }

    // 2. APNG animation (PNG with acTL chunk)
    if bytes.starts_with(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]) {
        if let Ok(decoder) = PngDecoder::new(BufReader::new(Cursor::new(&bytes))) {
            if decoder.is_apng().unwrap_or(false) {
                if let Ok(apng) = decoder.apng() {
                    let mut frames = Vec::new();
                    for frame in apng.into_frames().take(cap).flatten() {
                        let (num, den) = frame.delay().numer_denom_ms();
                        let ms = if den == 0 {
                            100
                        } else {
                            (num / den).clamp(20, 5000)
                        };
                        frames.push(AnimatedRgbaFrame {
                            image: frame.into_buffer(),
                            delay_ms: ms,
                        });
                    }
                    if !frames.is_empty() {
                        return frames;
                    }
                }
            }
        }
    }

    // 3. Static image fallback
    if let Ok(im) = image::load_from_memory(&bytes) {
        return vec![AnimatedRgbaFrame {
            image: im.to_rgba8(),
            delay_ms: 0,
        }];
    }
    Vec::new()
}

/// Composes animated or static preview frames of the status bar (background + buttons + overlays).
pub fn render_statusbar_preview_frames(
    skin_dir: &Path,
    sb: &StatusBarSpec,
    max_frames: usize,
) -> Vec<AnimatedRgbaFrame> {
    if !sb.has_content() {
        return Vec::new();
    }
    let bg_frames = safe_asset_path(skin_dir, &sb.image)
        .map(|p| load_animated_rgba_frames(&p, max_frames))
        .unwrap_or_default();

    let mut w = bg_frames.first().map(|f| f.image.width()).unwrap_or(0);
    let mut h = bg_frames.first().map(|f| f.image.height()).unwrap_or(0);

    let mut loaded_btns: Vec<(i32, i32, RgbaImage)> = Vec::new();
    for btn in &sb.buttons {
        let idx = match btn.role.as_str() {
            "fan_jian" | "quan_ban" if btn.images.len() > 1 => 1,
            _ => 0,
        };
        if let Some(chosen) = btn.images.get(idx).or_else(|| btn.images.first()) {
            if let Some(p) = safe_asset_path(skin_dir, chosen) {
                if let Ok(im) = image::open(p) {
                    let rgba = im.to_rgba8();
                    w = w.max((btn.x.max(0) as u32) + rgba.width());
                    h = h.max((btn.y.max(0) as u32) + rgba.height());
                    loaded_btns.push((btn.x, btn.y, rgba));
                }
            }
        }
    }

    let mut loaded_overlays: Vec<(OverlaySpec, Vec<AnimatedRgbaFrame>)> = Vec::new();
    for ov in &sb.overlays {
        if let Some(p) = safe_asset_path(skin_dir, &ov.image) {
            let frames = load_animated_rgba_frames(&p, max_frames);
            if let Some(first) = frames.first() {
                w = w.max((ov.offset_x.max(0) as u32) + first.image.width());
                h = h.max((ov.offset_y.max(0) as u32) + first.image.height());
                loaded_overlays.push((ov.clone(), frames));
            }
        }
    }

    if w == 0 || h == 0 {
        return Vec::new();
    }

    let frame_count = bg_frames
        .len()
        .max(
            loaded_overlays
                .iter()
                .map(|(_, fs)| fs.len())
                .max()
                .unwrap_or(1),
        )
        .max(1);

    let mut out = Vec::with_capacity(frame_count);
    for idx in 0..frame_count {
        let mut canvas = ImageBuffer::from_pixel(w, h, Rgba([0, 0, 0, 0]));
        let mut delay_ms = 100u32;
        if let Some(bg_f) = bg_frames.get(idx % bg_frames.len().max(1)) {
            imageops::overlay(&mut canvas, &bg_f.image, 0, 0);
            if bg_f.delay_ms > 0 {
                delay_ms = bg_f.delay_ms;
            }
        }
        for (x, y, im) in &loaded_btns {
            imageops::overlay(&mut canvas, im, *x as i64, *y as i64);
        }
        for (ov, fs) in &loaded_overlays {
            if let Some(f) = fs.get(idx % fs.len().max(1)) {
                if f.delay_ms > 0 && bg_frames.len() <= 1 {
                    delay_ms = f.delay_ms;
                }
                let ow = f.image.width() as i64;
                let oh = f.image.height() as i64;
                let ox = match ov.anchor.as_str() {
                    "top_right" | "bottom_right" => (w as i64 - ow) + ov.offset_x as i64,
                    _ => ov.offset_x as i64,
                };
                let oy = match ov.anchor.as_str() {
                    "bottom_left" | "bottom_right" => (h as i64 - oh) + ov.offset_y as i64,
                    _ => ov.offset_y as i64,
                };
                imageops::overlay(&mut canvas, &f.image, ox, oy);
            }
        }
        out.push(AnimatedRgbaFrame {
            image: canvas,
            delay_ms: if frame_count > 1 { delay_ms } else { 0 },
        });
    }
    out
}

/// Composes a thumbnail preview of the status bar (background + active state buttons).
#[allow(dead_code)]
pub fn render_statusbar_preview_rgba(skin_dir: &Path, sb: &StatusBarSpec) -> Option<RgbaImage> {
    render_statusbar_preview_frames(skin_dir, sb, 1)
        .into_iter()
        .next()
        .map(|f| f.image)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nine_slice_tile_and_stretch_preserve_corners() {
        let mut src = ImageBuffer::from_pixel(20, 12, Rgba([100, 100, 100, 255]));
        // Distinct top-left & bottom-right corner colors
        for y in 0..4 {
            for x in 0..5 {
                src.put_pixel(x, y, Rgba([255, 0, 0, 255]));
            }
        }
        for y in 8..12 {
            for x in 15..20 {
                src.put_pixel(x, y, Rgba([0, 0, 255, 255]));
            }
        }
        let out = render_nine_slice_rgba(
            &src,
            40,
            24,
            SliceAxis {
                mode: SliceMode::Tile,
                start: 5,
                end: 5,
            },
            SliceAxis {
                mode: SliceMode::Stretch,
                start: 4,
                end: 4,
            },
        );
        assert_eq!(out.dimensions(), (40, 24));
        assert_eq!(*out.get_pixel(0, 0), Rgba([255, 0, 0, 255]));
        assert_eq!(*out.get_pixel(39, 23), Rgba([0, 0, 255, 255]));
    }

    #[test]
    fn safe_asset_rejects_traversal() {
        assert!(is_safe_asset_rel("skin1.png"));
        assert!(is_safe_asset_rel("assets/bg.png"));
        assert!(!is_safe_asset_rel("../secret.txt"));
        assert!(!is_safe_asset_rel("/etc/passwd"));
        assert!(!is_safe_asset_rel(""));
    }

    #[test]
    fn zgskin_export_and_import_roundtrip() {
        let tmp = std::env::temp_dir().join(format!("zg_skin_rt_{}", std::process::id()));
        let _ = fs::remove_dir_all(&tmp);
        let skins_a = tmp.join("skins_a");
        let skins_b = tmp.join("skins_b");
        let created = create_blank_skin(&skins_a, "测试皮肤").expect("create");
        let zip_path = tmp.join("export.zgskin");
        export_zgskin_zip(&created.dir, &zip_path).expect("export");
        let imported = import_zgskin_zip(&zip_path, &skins_b).expect("import");
        assert_eq!(imported.package.name, "测试皮肤");
        assert_eq!(imported.package.schema_version, SKIN_SCHEMA_VERSION);
        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn detects_frame_inner_bounds_excluding_transparent_art_and_borders() {
        // 120x100 image: transparent y=0..20 and y=92..100, pink 6px border y=20..26 & y=86..92,
        // white interior y=26..86, plus tall character art on right side x=85..120 y=0..100.
        let mut img = ImageBuffer::from_pixel(120, 100, Rgba([0, 0, 0, 0]));
        for y in 20..92 {
            for x in 10..85 {
                let is_border = y < 26 || y >= 86;
                let px = if is_border {
                    Rgba([220, 110, 150, 255])
                } else {
                    Rgba([255, 255, 255, 255])
                };
                img.put_pixel(x, y, px);
            }
        }
        // Tall illustration on right outside horizontal slice band
        for y in 0..100 {
            for x in 85..120 {
                img.put_pixel(x, y, Rgba([40, 50, 90, 255]));
            }
        }
        let h_slice = SliceAxis {
            mode: SliceMode::Tile,
            start: 30,
            end: 50,
        };
        let (it, ib) = detect_frame_inner_vertical_bounds(&img, h_slice);
        assert_eq!(it, 26);
        assert_eq!(ib, 86);
    }
}
