// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Compiles ZheGuang SkinConfig + optional static/animated SkinPackage into native
// Fcitx5 ClassicUI themes (`zheguang-light` / `zheguang-dark`) and hot-reloads
// `classicui` via D-Bus. Animated images (GIF / APNG) are flattened to frame 0.

#![allow(dead_code)]

use crate::paths::{config_dir, write_file_atomically};
use crate::popup_preview::{
    effective_vertical_bottom_margin, effective_vertical_top_margin, ImageSize,
};
use crate::skin_package::{
    compute_cover_image_draw_rect, detect_frame_inner_vertical_bounds, detect_opaque_bounds,
    load_animated_rgba_frames, parse_hex_argb, safe_asset_path, CombinedScheme, ImageFitMode,
    MarginBox, OverlaySpec, SkinDisplayConfig, SkinPackage,
};
use crate::skin_settings::{resolve_effective_skin, SkinConfig, SystemThemeState};
use crate::skin_tokens::{pill_base, pill_color, pill_ink, readable_on};
use image::imageops;
#[cfg(any(windows, test))]
use image::ImageBuffer;
use image::{Rgba, RgbaImage};
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

#[cfg(not(windows))]
use std::process::{Command, Stdio};

pub const LIGHT_THEME_NAME: &str = "zheguang-light";
pub const DARK_THEME_NAME: &str = "zheguang-dark";
pub const VERTICAL_THEME_NAME: &str = "zheguang-light-v";
pub const TOAST_THEME_NAME: &str = "zheguang-toast";

const BACKUP_FILE_NAME: &str = "fcitx5_theme_backup.conf";
const BACKUP_KEYS: [&str; 6] = [
    "Theme",
    "DarkTheme",
    "UseDarkTheme",
    "Vertical Candidate List",
    "Font",
    "UseAccentColor",
];

/// Converts `0xAARRGGBB` to Fcitx5 `fcitx::Color` string (`#RRGGBB` or `#RRGGBBAA`).
pub fn argb_to_fcitx_hex(argb: u32) -> String {
    let a = ((argb >> 24) & 0xFF) as u8;
    let r = ((argb >> 16) & 0xFF) as u8;
    let g = ((argb >> 8) & 0xFF) as u8;
    let b = (argb & 0xFF) as u8;
    if a == 0xFF {
        format!("#{r:02x}{g:02x}{b:02x}")
    } else {
        format!("#{r:02x}{g:02x}{b:02x}{a:02x}")
    }
}

pub fn with_alpha_argb(argb: u32, alpha: u8) -> u32 {
    (argb & 0x00FF_FFFF) | ((alpha as u32) << 24)
}

/// Loads frame 0 of a static or animated image (GIF / APNG / WebP / PNG / JPEG).
pub fn load_static_first_frame(path: &Path) -> Option<RgbaImage> {
    if let Some(first) = load_animated_rgba_frames(path, 1).into_iter().next() {
        return Some(first.image);
    }
    image::open(path).ok().map(|im| im.to_rgba8())
}

fn apply_opacity_scale(img: &mut RgbaImage, opacity: f32) {
    let op = opacity.clamp(0.0, 1.0);
    if op >= 0.999 {
        return;
    }
    for px in img.pixels_mut() {
        px[3] = ((px[3] as f32) * op).round().clamp(0.0, 255.0) as u8;
    }
}

pub fn resolved_number_format_for_skin(
    cfg: &SkinConfig,
    pkg: Option<&SkinPackage>,
) -> &'static str {
    match cfg.number_format.as_str() {
        "space" => "space",
        "dot" => "dot",
        "comma" => "comma",
        "none" => "none",
        _ => match pkg.map(|p| p.display.number_format.as_str()) {
            Some("dot") => "dot",
            Some("comma") => "comma",
            Some("none") => "none",
            _ => "space",
        },
    }
}

fn fcitx_data_home() -> PathBuf {
    if let Some(xdg) = std::env::var_os("XDG_DATA_HOME") {
        if !xdg.is_empty() {
            return PathBuf::from(xdg).join("fcitx5");
        }
    }
    if let Some(home) = std::env::var_os("HOME") {
        if !home.is_empty() {
            return PathBuf::from(home).join(".local/share/fcitx5");
        }
    }
    PathBuf::from(".local/share/fcitx5")
}

fn fcitx_config_home() -> PathBuf {
    if let Some(xdg) = std::env::var_os("XDG_CONFIG_HOME") {
        if !xdg.is_empty() {
            return PathBuf::from(xdg).join("fcitx5");
        }
    }
    if let Some(home) = std::env::var_os("HOME") {
        if !home.is_empty() {
            return PathBuf::from(home).join(".config/fcitx5");
        }
    }
    PathBuf::from(".config/fcitx5")
}

pub fn fcitx5_themes_dir() -> PathBuf {
    fcitx_data_home().join("themes")
}

pub fn classicui_conf_path() -> PathBuf {
    fcitx_config_home().join("conf").join("classicui.conf")
}

pub fn theme_backup_path() -> PathBuf {
    config_dir().join(BACKUP_FILE_NAME)
}

pub fn is_zheguang_theme_name(name: &str) -> bool {
    let trimmed = name.trim();
    trimmed == LIGHT_THEME_NAME
        || trimmed == DARK_THEME_NAME
        || trimmed == VERTICAL_THEME_NAME
        || trimmed == TOAST_THEME_NAME
}

// ---- Vector PNG rasterizers (cross-platform pure image buffer or tiny-skia on Unix) ----

#[cfg(not(windows))]
fn pixmap_to_rgba(pixmap: &tiny_skia::Pixmap) -> RgbaImage {
    let w = pixmap.width();
    let h = pixmap.height();
    let mut out = RgbaImage::new(w, h);
    let data = pixmap.data();
    for (dst, src) in out.pixels_mut().zip(data.chunks_exact(4)) {
        let a = src[3];
        if a == 0 {
            *dst = Rgba([0, 0, 0, 0]);
        } else if a == 255 {
            *dst = Rgba([src[0], src[1], src[2], 255]);
        } else {
            let af = a as f32 / 255.0;
            *dst = Rgba([
                ((src[0] as f32) / af).round().clamp(0.0, 255.0) as u8,
                ((src[1] as f32) / af).round().clamp(0.0, 255.0) as u8,
                ((src[2] as f32) / af).round().clamp(0.0, 255.0) as u8,
                a,
            ]);
        }
    }
    out
}

#[cfg(not(windows))]
fn tiny_color_argb(argb: u32) -> tiny_skia::Color {
    tiny_skia::Color::from_rgba8(
        ((argb >> 16) & 0xFF) as u8,
        ((argb >> 8) & 0xFF) as u8,
        (argb & 0xFF) as u8,
        ((argb >> 24) & 0xFF) as u8,
    )
}

#[cfg(not(windows))]
pub fn build_rounded_rect_path(
    x: f32,
    y: f32,
    w: f32,
    h: f32,
    r: f32,
) -> Option<tiny_skia::Path> {
    if w <= 0.0 || h <= 0.0 {
        return None;
    }
    let rr = r.clamp(0.0, (w * 0.5).min(h * 0.5));
    let mut pb = tiny_skia::PathBuilder::new();
    if rr <= 0.05 {
        pb.push_rect(tiny_skia::Rect::from_xywh(x, y, w, h)?);
        return pb.finish();
    }
    const KAPPA: f32 = 0.552_284_8;
    let c = rr * KAPPA;
    let right = x + w;
    let bottom = y + h;
    pb.move_to(x + rr, y);
    pb.line_to(right - rr, y);
    pb.cubic_to(right - rr + c, y, right, y + rr - c, right, y + rr);
    pb.line_to(right, bottom - rr);
    pb.cubic_to(right, bottom - rr + c, right - rr + c, bottom, right - rr, bottom);
    pb.line_to(x + rr, bottom);
    pb.cubic_to(x + rr - c, bottom, x, bottom - rr + c, x, bottom - rr);
    pb.line_to(x, y + rr);
    pb.cubic_to(x, y + rr - c, x + rr - c, y, x + rr, y);
    pb.close();
    pb.finish()
}

#[cfg(not(windows))]
fn render_rounded_rect_png(
    w: u32,
    h: u32,
    radius: f32,
    fill_argb: u32,
    border_argb: u32,
    border_width: f32,
) -> RgbaImage {
    let Some(mut pixmap) = tiny_skia::Pixmap::new(w.max(1), h.max(1)) else {
        return RgbaImage::new(w.max(1), h.max(1));
    };
    let bw = if (border_argb >> 24) > 0 && border_width > 0.05 {
        border_width.clamp(0.5, 6.0)
    } else {
        0.0
    };
    let inset = bw * 0.5;
    let inner_w = (w as f32 - bw).max(1.0);
    let inner_h = (h as f32 - bw).max(1.0);
    let eff_r = (radius - inset).max(0.0);

    if (fill_argb >> 24) > 0 {
        if let Some(path) = build_rounded_rect_path(inset, inset, inner_w, inner_h, eff_r) {
            let mut paint = tiny_skia::Paint::default();
            paint.set_color(tiny_color_argb(fill_argb));
            paint.anti_alias = true;
            pixmap.fill_path(
                &path,
                &paint,
                tiny_skia::FillRule::Winding,
                tiny_skia::Transform::identity(),
                None,
            );
        }
    }

    if bw > 0.0 {
        if let Some(path) = build_rounded_rect_path(inset, inset, inner_w, inner_h, eff_r) {
            let mut paint = tiny_skia::Paint::default();
            paint.set_color(tiny_color_argb(border_argb));
            paint.anti_alias = true;
            let stroke = tiny_skia::Stroke {
                width: bw,
                ..Default::default()
            };
            pixmap.stroke_path(
                &path,
                &paint,
                &stroke,
                tiny_skia::Transform::identity(),
                None,
            );
        }
    }
    pixmap_to_rgba(&pixmap)
}

#[cfg(windows)]
fn render_rounded_rect_png(
    w: u32,
    h: u32,
    _radius: f32,
    fill_argb: u32,
    _border_argb: u32,
    _border_width: f32,
) -> RgbaImage {
    let a = ((fill_argb >> 24) & 0xFF) as u8;
    let r = ((fill_argb >> 16) & 0xFF) as u8;
    let g = ((fill_argb >> 8) & 0xFF) as u8;
    let b = (fill_argb & 0xFF) as u8;
    ImageBuffer::from_pixel(w.max(1), h.max(1), Rgba([r, g, b, a]))
}

#[cfg(not(windows))]
fn render_chevron_png(size: u32, left: bool, color_argb: u32) -> RgbaImage {
    let s = size.max(12);
    let Some(mut pixmap) = tiny_skia::Pixmap::new(s, s) else {
        return RgbaImage::new(s, s);
    };
    let sf = s as f32;
    let mut pb = tiny_skia::PathBuilder::new();
    if left {
        pb.move_to(sf * 0.62, sf * 0.24);
        pb.line_to(sf * 0.34, sf * 0.50);
        pb.line_to(sf * 0.62, sf * 0.76);
    } else {
        pb.move_to(sf * 0.38, sf * 0.24);
        pb.line_to(sf * 0.66, sf * 0.50);
        pb.line_to(sf * 0.38, sf * 0.76);
    }
    if let Some(path) = pb.finish() {
        let mut paint = tiny_skia::Paint::default();
        paint.set_color(tiny_color_argb(color_argb));
        paint.anti_alias = true;
        let stroke = tiny_skia::Stroke {
            width: (sf * 0.11).clamp(1.4, 2.5),
            line_cap: tiny_skia::LineCap::Round,
            line_join: tiny_skia::LineJoin::Round,
            ..Default::default()
        };
        pixmap.stroke_path(
            &path,
            &paint,
            &stroke,
            tiny_skia::Transform::identity(),
            None,
        );
    }
    pixmap_to_rgba(&pixmap)
}

#[cfg(windows)]
fn render_chevron_png(size: u32, _left: bool, _color_argb: u32) -> RgbaImage {
    RgbaImage::new(size.max(12), size.max(12))
}

#[cfg(not(windows))]
fn render_radio_png(size: u32, color_argb: u32) -> RgbaImage {
    let s = size.max(12);
    let Some(mut pixmap) = tiny_skia::Pixmap::new(s, s) else {
        return RgbaImage::new(s, s);
    };
    let sf = s as f32;
    let mut pb = tiny_skia::PathBuilder::new();
    pb.move_to(sf * 0.22, sf * 0.52);
    pb.line_to(sf * 0.43, sf * 0.72);
    pb.line_to(sf * 0.78, sf * 0.30);
    if let Some(path) = pb.finish() {
        let mut paint = tiny_skia::Paint::default();
        paint.set_color(tiny_color_argb(color_argb));
        paint.anti_alias = true;
        let stroke = tiny_skia::Stroke {
            width: (sf * 0.12).clamp(1.5, 2.5),
            line_cap: tiny_skia::LineCap::Round,
            line_join: tiny_skia::LineJoin::Round,
            ..Default::default()
        };
        pixmap.stroke_path(
            &path,
            &paint,
            &stroke,
            tiny_skia::Transform::identity(),
            None,
        );
    }
    pixmap_to_rgba(&pixmap)
}

#[cfg(windows)]
fn render_radio_png(size: u32, _color_argb: u32) -> RgbaImage {
    RgbaImage::new(size.max(12), size.max(12))
}

#[cfg(not(windows))]
fn bake_cover_panel_png(
    src: &RgbaImage,
    w: u32,
    h: u32,
    radius: f32,
    backdrop_argb: u32,
    border_argb: u32,
    border_width: f32,
    image_scale: f32,
    image_offset_x: f32,
    image_offset_y: f32,
    image_opacity: f32,
) -> RgbaImage {
    let Some(mut pixmap) = tiny_skia::Pixmap::new(w.max(1), h.max(1)) else {
        return RgbaImage::new(w.max(1), h.max(1));
    };
    let clip_path = build_rounded_rect_path(0.0, 0.0, w as f32, h as f32, radius);
    let mut clip_mask = None;
    if let Some(path) = clip_path.as_ref() {
        if let Some(mut mask) = tiny_skia::Mask::new(w.max(1), h.max(1)) {
            mask.fill_path(
                path,
                tiny_skia::FillRule::Winding,
                true,
                tiny_skia::Transform::identity(),
            );
            clip_mask = Some(mask);
        }
    }

    if (backdrop_argb >> 24) > 0 {
        if let Some(path) = clip_path.as_ref() {
            let mut paint = tiny_skia::Paint::default();
            paint.set_color(tiny_color_argb(backdrop_argb));
            paint.anti_alias = true;
            pixmap.fill_path(
                path,
                &paint,
                tiny_skia::FillRule::Winding,
                tiny_skia::Transform::identity(),
                None,
            );
        }
    }

    let (dl, dt, dr, db) = compute_cover_image_draw_rect(
        0.0,
        0.0,
        w as f32,
        h as f32,
        src.width().max(1) as f32,
        src.height().max(1) as f32,
        image_scale,
        image_offset_x,
        image_offset_y,
    );
    let dw = (dr - dl).max(1.0);
    let dh = (db - dt).max(1.0);
    if let Some(src_pm) = rgba_to_premultiplied_pixmap(src) {
        let sx = dw / src.width().max(1) as f32;
        let sy = dh / src.height().max(1) as f32;
        let paint = tiny_skia::PixmapPaint {
            opacity: image_opacity.clamp(0.0, 1.0),
            quality: tiny_skia::FilterQuality::Bilinear,
            ..Default::default()
        };
        pixmap.draw_pixmap(
            0,
            0,
            src_pm.as_ref(),
            &paint,
            tiny_skia::Transform::from_scale(sx, sy).post_translate(dl, dt),
            clip_mask.as_ref(),
        );
    }

    if (border_argb >> 24) > 0 && border_width > 0.05 {
        let bw = border_width.clamp(0.5, 6.0);
        let inset = bw * 0.5;
        if let Some(path) = build_rounded_rect_path(
            inset,
            inset,
            (w as f32 - bw).max(1.0),
            (h as f32 - bw).max(1.0),
            (radius - inset).max(0.0),
        ) {
            let mut paint = tiny_skia::Paint::default();
            paint.set_color(tiny_color_argb(border_argb));
            paint.anti_alias = true;
            let stroke = tiny_skia::Stroke {
                width: bw,
                ..Default::default()
            };
            pixmap.stroke_path(
                &path,
                &paint,
                &stroke,
                tiny_skia::Transform::identity(),
                None,
            );
        }
    }
    pixmap_to_rgba(&pixmap)
}

#[cfg(windows)]
fn bake_cover_panel_png(
    src: &RgbaImage,
    w: u32,
    h: u32,
    _radius: f32,
    _backdrop_argb: u32,
    _border_argb: u32,
    _border_width: f32,
    _image_scale: f32,
    _image_offset_x: f32,
    _image_offset_y: f32,
    image_opacity: f32,
) -> RgbaImage {
    let mut out = imageops::resize(src, w.max(1), h.max(1), imageops::FilterType::Triangle);
    apply_opacity_scale(&mut out, image_opacity);
    out
}

#[cfg(not(windows))]
pub fn rgba_to_premultiplied_pixmap(src: &RgbaImage) -> Option<tiny_skia::Pixmap> {
    let (w, h) = src.dimensions();
    let mut pm = tiny_skia::Pixmap::new(w.max(1), h.max(1))?;
    let data = pm.data_mut();
    for (dst, src_px) in data.chunks_exact_mut(4).zip(src.pixels()) {
        let a = src_px[3];
        if a == 0 {
            dst[0] = 0;
            dst[1] = 0;
            dst[2] = 0;
            dst[3] = 0;
        } else if a == 255 {
            dst[0] = src_px[0];
            dst[1] = src_px[1];
            dst[2] = src_px[2];
            dst[3] = 255;
        } else {
            let af = a as f32 / 255.0;
            dst[0] = ((src_px[0] as f32) * af).round().clamp(0.0, 255.0) as u8;
            dst[1] = ((src_px[1] as f32) * af).round().clamp(0.0, 255.0) as u8;
            dst[2] = ((src_px[2] as f32) * af).round().clamp(0.0, 255.0) as u8;
            dst[3] = a;
        }
    }
    Some(pm)
}

fn argb_to_svg_rgb_opacity(argb: u32) -> (String, String) {
    let a = ((argb >> 24) & 0xFF) as f32 / 255.0;
    let r = (argb >> 16) & 0xFF;
    let g = (argb >> 8) & 0xFF;
    let b = argb & 0xFF;
    (format!("#{r:02x}{g:02x}{b:02x}"), format!("{a:.4}"))
}

/// Renders a crisp rounded-rectangle SVG for librsvg/Cairo in Fcitx5 ClassicUI.
pub fn render_rounded_rect_svg(
    w: u32,
    h: u32,
    radius: f32,
    fill_argb: u32,
    border_argb: u32,
    border_width: f32,
) -> String {
    let w = w.max(1);
    let h = h.max(1);
    let bw = if (border_argb >> 24) > 0 && border_width > 0.05 {
        border_width.clamp(0.5, 6.0)
    } else {
        0.0
    };
    let inset = bw * 0.5;
    let inner_w = (w as f32 - bw).max(1.0);
    let inner_h = (h as f32 - bw).max(1.0);
    let eff_r = (radius - inset).clamp(0.0, (inner_w * 0.5).min(inner_h * 0.5));

    let fill_attr = if (fill_argb >> 24) > 0 {
        let (hex, op) = argb_to_svg_rgb_opacity(fill_argb);
        format!("fill=\"{hex}\" fill-opacity=\"{op}\"")
    } else {
        "fill=\"none\"".to_string()
    };
    let stroke_attr = if bw > 0.0 {
        let (hex, op) = argb_to_svg_rgb_opacity(border_argb);
        format!("stroke=\"{hex}\" stroke-opacity=\"{op}\" stroke-width=\"{bw:.2}\"")
    } else {
        "stroke=\"none\"".to_string()
    };
    format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"{w}\" height=\"{h}\" viewBox=\"0 0 {w} {h}\">\n  <rect x=\"{inset:.3}\" y=\"{inset:.3}\" width=\"{inner_w:.3}\" height=\"{inner_h:.3}\" rx=\"{eff_r:.3}\" ry=\"{eff_r:.3}\" {fill_attr} {stroke_attr}/>\n</svg>\n"
    )
}

fn render_chevron_svg(size: u32, left: bool, color_argb: u32) -> String {
    let s = size.max(12);
    let sf = s as f32;
    let (hex, op) = argb_to_svg_rgb_opacity(color_argb);
    let sw = (sf * 0.11).clamp(1.4, 2.5);
    let d = if left {
        format!(
            "M{:.2},{:.2} L{:.2},{:.2} L{:.2},{:.2}",
            sf * 0.62,
            sf * 0.24,
            sf * 0.34,
            sf * 0.50,
            sf * 0.62,
            sf * 0.76
        )
    } else {
        format!(
            "M{:.2},{:.2} L{:.2},{:.2} L{:.2},{:.2}",
            sf * 0.38,
            sf * 0.24,
            sf * 0.66,
            sf * 0.50,
            sf * 0.38,
            sf * 0.76
        )
    };
    format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"{s}\" height=\"{s}\" viewBox=\"0 0 {s} {s}\">\n  <path d=\"{d}\" fill=\"none\" stroke=\"{hex}\" stroke-opacity=\"{op}\" stroke-width=\"{sw:.2}\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>\n</svg>\n"
    )
}

fn render_radio_svg(size: u32, color_argb: u32) -> String {
    let s = size.max(12);
    let sf = s as f32;
    let (hex, op) = argb_to_svg_rgb_opacity(color_argb);
    let sw = (sf * 0.12).clamp(1.5, 2.5);
    let d = format!(
        "M{:.2},{:.2} L{:.2},{:.2} L{:.2},{:.2}",
        sf * 0.22,
        sf * 0.52,
        sf * 0.43,
        sf * 0.72,
        sf * 0.78,
        sf * 0.30
    );
    format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"{s}\" height=\"{s}\" viewBox=\"0 0 {s} {s}\">\n  <path d=\"{d}\" fill=\"none\" stroke=\"{hex}\" stroke-opacity=\"{op}\" stroke-width=\"{sw:.2}\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>\n</svg>\n"
    )
}

fn write_svg_atomically(path: &Path, svg: &str) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("创建主题目录失败: {e}"))?;
    }
    if !write_file_atomically(path, svg) {
        return Err(format!("写 SVG 失败 ({})", path.display()));
    }
    Ok(())
}

fn save_png_atomically(path: &Path, img: &RgbaImage) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("创建主题目录失败: {e}"))?;
    }
    let tmp = path.with_extension("png.tmp");
    img.save_with_format(&tmp, image::ImageFormat::Png)
        .map_err(|e| format!("写 PNG 失败 ({}): {e}", path.display()))?;
    fs::rename(&tmp, path).map_err(|e| format!("替换 PNG 失败 ({}): {e}", path.display()))
}

fn fcitx_gravity(anchor: &str) -> &'static str {
    match anchor.trim().to_ascii_lowercase().as_str() {
        "top_right" => "Top Right",
        "bottom_left" => "Bottom Left",
        "bottom_right" => "Bottom Right",
        "top_center" => "Top Center",
        "bottom_center" => "Bottom Center",
        _ => "Top Left",
    }
}

fn clamp_margin_pair(a: i32, b: i32, total: u32) -> (u32, u32) {
    let mut sa = a.max(0) as u32;
    let mut sb = b.max(0) as u32;
    if total <= 1 {
        return (0, 0);
    }
    if sa + sb >= total {
        let ratio = (total - 1) as f32 / (sa + sb) as f32;
        sa = (sa as f32 * ratio).floor() as u32;
        sb = (sb as f32 * ratio).floor() as u32;
    }
    (sa, sb)
}

fn select_package_scheme<'a>(
    pkg: &'a SkinPackage,
    vertical: bool,
) -> &'a crate::skin_package::CombinedScheme {
    if vertical {
        if pkg.vertical_combined.has_image() {
            &pkg.vertical_combined
        } else if pkg.horizontal_combined.has_image() {
            &pkg.horizontal_combined
        } else {
            &pkg.vertical_combined
        }
    } else if pkg.horizontal_combined.has_image() {
        &pkg.horizontal_combined
    } else if pkg.vertical_combined.has_image() {
        &pkg.vertical_combined
    } else {
        &pkg.horizontal_combined
    }
}

/// Compiles one Fcitx5 ClassicUI theme directory (`theme.conf` + static `.svg`/`.png` assets).
pub fn compile_theme_variant_to_dir(
    out_dir: &Path,
    meta_name: &str,
    cfg: &SkinConfig,
    sys: SystemThemeState,
    pkg_and_dir: Option<(&SkinPackage, &Path)>,
) -> Result<(), String> {
    compile_theme_variant_inner(out_dir, meta_name, cfg, sys, pkg_and_dir).map(|_| ())
}

fn compile_theme_variant_inner(
    out_dir: &Path,
    meta_name: &str,
    cfg: &SkinConfig,
    sys: SystemThemeState,
    pkg_and_dir: Option<(&SkinPackage, &Path)>,
) -> Result<f32, String> {
    fs::create_dir_all(out_dir).map_err(|e| format!("创建主题目录失败: {e}"))?;
    let vertical = cfg.orientation == "vertical";
    let skin = resolve_effective_skin(cfg, sys);
    let m = skin.metrics;

    // Remove stale assets from previous skin switches (including raster/SVG switches)
    for stale in [
        "overlay.png",
        "panel.png",
        "panel.svg",
        "highlight.png",
        "highlight.svg",
        "prev.png",
        "prev.svg",
        "next.png",
        "next.svg",
        "arrow.png",
        "arrow.svg",
        "radio.png",
        "radio.svg",
    ] {
        let p = out_dir.join(stale);
        if p.exists() {
            let _ = fs::remove_file(&p);
        }
    }

    let mut overlay_conf: Option<(String, String, i32, i32)> = None;
    let mut enable_blur = false;
    let mut blur_mask_name: Option<&'static str> = None;

    let normal_color: u32;
    let normal_label_color: u32;
    let preedit_color: u32;
    let highlight_cand_color: u32;
    let highlight_label_color: u32;
    let comment_color: u32;
    let highlight_comment_color: u32;
    let control_color: u32;

    let menu_bg: u32;
    let menu_border: u32;
    let menu_fg: u32;
    let menu_hi_bg: u32;
    let menu_hi_fg: u32;
    let menu_sep: u32;

    let bg_margin: MarginBox;
    let content_margin: MarginBox;
    let text_margin: MarginBox;
    let hi_margin: MarginBox;
    let mut min_content_em: i32 = 0;
    let mut min_vertical_rows: i32 = 0;

    let panel_image_name: &'static str;
    let highlight_image_name: &'static str;
    let prev_image_name: &'static str;
    let next_image_name: &'static str;

    let user_scale = user_scale_factor(cfg);
    let sc = |v: f32| -> f32 { v * user_scale };
    let sc_i = |v: f32| -> i32 { (v * user_scale).round() as i32 };
    let sc_u = |v: f32| -> u32 { (v * user_scale).round().max(1.0) as u32 };

    let label_size_factor = if pkg_and_dir.is_some() { 100 } else { 76 };

    // Preload background frame 0 + compute SmartSkinFit before font / highlight sizing so
    // ClassicUI Font, highlight.svg height, and panel.png scaling stay 100% locked together.
    let preloaded_pkg = if let Some((pkg, pkg_dir)) = pkg_and_dir {
        let scheme = select_package_scheme(pkg, vertical);
        let bg_img_opt = if scheme.has_image() {
            safe_asset_path(pkg_dir, &scheme.image).and_then(|p| load_static_first_frame(&p))
        } else {
            None
        };
        let (smart_fit, bg_sz_opt) = if let Some(ref img) = bg_img_opt {
            let (orig_w, orig_h) = img.dimensions();
            let (ol, ot, or_, ob) = detect_opaque_bounds(img);
            let (it, ib) = detect_frame_inner_vertical_bounds(img, scheme.horizontal_slice);
            let bg_sz = ImageSize {
                width: orig_w as i32,
                height: orig_h as i32,
                opaque_left: ol as i32,
                opaque_top: ot as i32,
                opaque_right: or_ as i32,
                opaque_bottom: ob as i32,
                frame_inner_top: it as i32,
                frame_inner_bottom: ib as i32,
            };
            let fit = compute_smart_skin_fit(scheme, &pkg.display, bg_sz, vertical);
            (fit, Some(bg_sz))
        } else {
            let raw_gap = (scheme.pinyin_margin.bottom.max(0) + scheme.candidate_margin.top.max(0))
                as f32
                + if scheme.separator.enabled {
                    scheme.separator.thickness.max(1) as f32
                } else {
                    0.0
                };
            (
                SmartSkinFit {
                    art_scale: 1.0,
                    auto_font_px: pkg.display.font_size.clamp(10, 36) as f32,
                    eff_row_gap_1x: raw_gap,
                    eff_pinyin_top_raw: scheme.pinyin_margin.top,
                },
                None,
            )
        };
        Some((pkg, pkg_dir, scheme, bg_img_opt, bg_sz_opt, smart_fit))
    } else {
        None
    };

    let eff_font_px = if let Some((pkg, _, _, _, _, smart_fit)) = &preloaded_pkg {
        if cfg.font_size > 0 {
            cfg.font_size.clamp(10, 36) as f32 * user_scale
        } else if (smart_fit.art_scale - 1.0).abs() > 0.001
            || (smart_fit.auto_font_px - pkg.display.font_size.clamp(10, 36) as f32).abs() > 0.001
        {
            smart_fit.auto_font_px * user_scale
        } else {
            effective_font_px(cfg, Some(pkg), m.effective_candidate_sp())
        }
    } else {
        effective_font_px(cfg, None, m.effective_candidate_sp())
    };
    // Measure Pango row heights directly from resolved OpenType metrics (`hhea`) + CJK fallback.
    let font_family = resolved_fcitx_font_family(cfg, preloaded_pkg.as_ref().map(|(p, ..)| *p));
    let (py_line_h, cand_line_h) = measure_pango_row_heights(&font_family, eff_font_px);
    let pango_line_h = cand_line_h;
    let icon_sz = sc_u(16.0).clamp(10, 28);

    if let Some((pkg, pkg_dir, scheme, bg_img_opt, bg_sz_opt, smart_fit)) = preloaded_pkg {
        let d = &pkg.display;
        let op_cfg = (cfg.opacity_pct as f32 / 100.0).clamp(0.4, 1.0);
        let eff_opacity = (op_cfg * d.opacity).clamp(0.1, 1.0);

        let base_bg = if cfg.color_bg != 0 {
            cfg.color_bg
        } else {
            parse_hex_argb(&d.background_color).unwrap_or(skin.effective_backdrop)
        };
        let bg_alpha = (((base_bg >> 24) & 0xFF) as f32 * eff_opacity)
            .round()
            .clamp(0.0, 255.0) as u8;
        let eff_bg = with_alpha_argb(base_bg, bg_alpha);
        let eff_backdrop_opaque = with_alpha_argb(base_bg, 0xFF);

        let border_col = if cfg.color_border != 0 {
            cfg.color_border
        } else {
            parse_hex_argb(&d.border_color).unwrap_or(0)
        };
        let border_w = sc(if cfg.border_width_x10 >= 0 {
            cfg.border_width_x10 as f32 / 10.0
        } else {
            d.border_width
        });
        let board_radius = sc(if cfg.board_radius >= 0 {
            cfg.board_radius as f32
        } else {
            d.board_radius.max(0) as f32
        });
        let pill_radius = sc(if cfg.pill_radius >= 0 {
            cfg.pill_radius as f32
        } else {
            d.pill_radius.max(0) as f32
        });

        let cand_col = if cfg.color_candidate != 0 {
            cfg.color_candidate
        } else {
            parse_hex_argb(&d.candidate_color).unwrap_or(skin.tokens.candidate_text)
        };
        let first_col = if cfg.color_first != 0 {
            cfg.color_first
        } else {
            parse_hex_argb(&d.first_candidate_color).unwrap_or(skin.tokens.candidate_highlight)
        };
        let raw_pinyin = if cfg.color_pinyin != 0 {
            cfg.color_pinyin
        } else {
            parse_hex_argb(&d.pinyin_color).unwrap_or(cand_col)
        };
        let raw_number = if cfg.color_number != 0 {
            cfg.color_number
        } else {
            parse_hex_argb(&d.number_color).unwrap_or_else(|| with_alpha_argb(cand_col, 0x99))
        };
        let raw_first_number = if cfg.color_number != 0 {
            cfg.color_number
        } else {
            parse_hex_argb(&d.first_number_color).unwrap_or(first_col)
        };
        let raw_comment = if cfg.color_comment != 0 {
            cfg.color_comment
        } else {
            parse_hex_argb(&d.comment_color)
                .unwrap_or_else(|| with_alpha_argb(cand_col, 0xB0))
        };
        let explicit_pill = if cfg.color_pill != 0 {
            Some(cfg.color_pill)
        } else {
            parse_hex_argb(&d.highlight_bg_color)
        };
        let pill_fallback_fill = explicit_pill
            .or_else(|| parse_hex_argb(&d.hover_pill_color))
            .unwrap_or_else(|| {
                pill_color(
                    pill_base(0, true, first_col, cand_col),
                    m.candidate_pill_alpha,
                    true,
                )
            });
        let want_pill_fallback = cfg.color_pill != 0 || d.highlight_first_pill;

        // Highlight image (or crisp SVG pill / transparent placeholder when skin disables pill)
        let hi_img_opt = if !scheme.highlight_image.trim().is_empty() {
            safe_asset_path(pkg_dir, &scheme.highlight_image)
                .and_then(|p| load_static_first_frame(&p))
        } else {
            None
        };
        if let Some(mut hi_img) = hi_img_opt {
            let hi_scale = smart_fit.art_scale * user_scale;
            highlight_image_name = "highlight.png";
            if (hi_scale - 1.0).abs() > 0.02 {
                let nw = (hi_img.width() as f32 * hi_scale).round().max(1.0) as u32;
                let nh = (hi_img.height() as f32 * hi_scale).round().max(1.0) as u32;
                hi_img = imageops::resize(&hi_img, nw, nh, imageops::FilterType::Lanczos3);
            }
            let (hw, hh) = hi_img.dimensions();
            save_png_atomically(&out_dir.join("highlight.png"), &hi_img)?;
            let (hl_raw, hr_raw) = clamp_margin_pair(
                (scheme.highlight_slice.left as f32 * hi_scale).round() as i32,
                (scheme.highlight_slice.right as f32 * hi_scale).round() as i32,
                hw,
            );
            let (ht_raw, hb_raw) = clamp_margin_pair(
                (scheme.highlight_slice.top as f32 * hi_scale).round() as i32,
                (scheme.highlight_slice.bottom as f32 * hi_scale).round() as i32,
                hh,
            );
            let max_h = sc_i(14.0).max(8);
            let max_v = sc_i(8.0).max(4);
            hi_margin = MarginBox {
                left: (hl_raw as i32).clamp(0, max_h),
                right: (hr_raw as i32).clamp(0, max_h),
                top: (ht_raw as i32).clamp(0, max_v),
                bottom: (hb_raw as i32).clamp(0, max_v),
            };
        } else if want_pill_fallback {
            highlight_image_name = "highlight.svg";
            let (hl, hr, ht, hb) = if vertical {
                (
                    sc_i(10.0).max(4),
                    sc_i(10.0).max(4),
                    sc_i(4.0).max(2),
                    sc_i(4.0).max(2),
                )
            } else {
                (
                    sc_i(9.0).max(4),
                    sc_i(9.0).max(4),
                    sc_i(4.0).max(2),
                    sc_i(4.0).max(2),
                )
            };
            hi_margin = MarginBox {
                left: hl,
                right: hr,
                top: ht,
                bottom: hb,
            };
            let hw = (hl + hr + sc_i(24.0).max(12)) as u32;
            let hh = (ht + hb + (pango_line_h.round() as i32 - 4).max(10)) as u32;
            let hi_svg = render_rounded_rect_svg(
                hw,
                hh,
                pill_radius.clamp(0.0, sc(14.0).max(8.0)),
                pill_fallback_fill,
                0,
                0.0,
            );
            write_svg_atomically(&out_dir.join("highlight.svg"), &hi_svg)?;
        } else {
            highlight_image_name = "highlight.svg";
            hi_margin = MarginBox {
                left: sc_i(4.0).max(2),
                right: sc_i(4.0).max(2),
                top: sc_i(2.0).max(1),
                bottom: sc_i(2.0).max(1),
            };
            let hi_svg = render_rounded_rect_svg(16, 16, 0.0, 0, 0, 0.0);
            write_svg_atomically(&out_dir.join("highlight.svg"), &hi_svg)?;
        }

        // Load first valid overlay sticker before margin computation so reservation & scaling match.
        let mut loaded_overlay: Option<(RgbaImage, &OverlaySpec)> = None;
        for ov in &scheme.overlays {
            if let Some(ov_path) = safe_asset_path(pkg_dir, &ov.image) {
                if let Some(ov_img) = load_static_first_frame(&ov_path) {
                    loaded_overlay = Some((ov_img, ov));
                    break;
                }
            }
        }
        let compute_ov_reserved = |art_s: f32| -> (f32, f32) {
            let Some((ref ov_img, ov)) = loaded_overlay else {
                return (0.0, 0.0);
            };
            let w = ov_img.width() as f32 * art_s;
            let h = ov_img.height() as f32 * art_s;
            let is_right = matches!(
                ov.anchor.as_str(),
                "top_right" | "middle_right" | "bottom_right"
            );
            let is_bottom = matches!(
                ov.anchor.as_str(),
                "bottom_left" | "bottom_center" | "bottom_right"
            );
            if !vertical {
                (if is_right { w } else { 0.0 }, 0.0)
            } else {
                (
                    if matches!(ov.anchor.as_str(), "top_right" | "middle_right") {
                        w
                    } else {
                        0.0
                    },
                    if is_bottom { h } else { 0.0 },
                )
            }
        };

        let cand_gap = sc_i((if cfg.candidate_gap >= 0 {
            cfg.candidate_gap
        } else {
            d.candidate_gap.max(2)
        }) as f32)
        .clamp(0, sc_i(32.0).max(24));
        let mut overlay_art_scale = user_scale;

        if let Some(mut src_img) = bg_img_opt {
            panel_image_name = "panel.png";
            if scheme.image_mode == ImageFitMode::NineSlice {
                // Shaped NineSlice skins rely on clean alpha cutouts; never blur bounding rect.
                enable_blur = false;
                blur_mask_name = None;

                let (orig_w, orig_h) = src_img.dimensions();
                let bg_sz = bg_sz_opt.unwrap_or(ImageSize {
                    width: orig_w as i32,
                    height: orig_h as i32,
                    ..ImageSize::default()
                });
                apply_opacity_scale(&mut src_img, eff_opacity * scheme.image_opacity);
                let base_art_s =
                    scheme.image_scale.clamp(0.35, 3.0) * smart_fit.art_scale * user_scale;

                if !vertical {
                    // Keep horizontal NineSlice panel size governed strictly by smart_fit + scale_pct
                    // so changing `font_size` only resizes & re-centers text inside the existing frame,
                    // only growing if the two text rows physically overflow the inner band box.
                    let eff_inner_top_raw = if bg_sz.has_frame_inner()
                        && bg_sz.frame_inner_top >= scheme.pinyin_margin.top - 24
                    {
                        bg_sz.frame_inner_top
                    } else {
                        (scheme.pinyin_margin.top - 6).max(0)
                    };
                    let eff_inner_bot_raw = if bg_sz.has_frame_inner()
                        && bg_sz.frame_inner_bottom <= bg_sz.height - scheme.candidate_margin.bottom + 4
                    {
                        bg_sz.frame_inner_bottom
                    } else {
                        (bg_sz.height - scheme.candidate_margin.bottom).max(eff_inner_top_raw + 1)
                    };
                    let inner_h_at_base =
                        (eff_inner_bot_raw - eff_inner_top_raw).max(1) as f32 * base_art_s;
                    let min_overflow_pad = (6.0 * user_scale).max(2.0);
                    let actual_two_lines = py_line_h + cand_line_h;
                    let overflow_growth = if actual_two_lines + min_overflow_pad > inner_h_at_base {
                        ((actual_two_lines + min_overflow_pad) / inner_h_at_base.max(1.0))
                            .clamp(1.0, 2.5)
                    } else {
                        1.0
                    };
                    let art_scale = base_art_s * overflow_growth;
                    overlay_art_scale = art_scale;

                    if (art_scale - 1.0).abs() > 0.02 {
                        let new_w = (orig_w as f32 * art_scale).round().max(1.0) as u32;
                        let new_h = (orig_h as f32 * art_scale).round().max(1.0) as u32;
                        src_img =
                            imageops::resize(&src_img, new_w, new_h, imageops::FilterType::Lanczos3);
                    }
                    let (final_iw, final_ih) = src_img.dimensions();
                    save_png_atomically(&out_dir.join("panel.png"), &src_img)?;

                    let (sl, sr) = clamp_margin_pair(
                        (scheme.horizontal_slice.start as f32 * art_scale).round() as i32,
                        (scheme.horizontal_slice.end as f32 * art_scale).round() as i32,
                        final_iw,
                    );

                    // Band-centered Yoga 3-equation vertical solve for (CT, CB, TT, TB) across
                    // both `font_size = 0` and manual font sizes using measured Pango row heights.
                    let raw_fs = d.font_size.clamp(10, 36) as f32;
                    let orig_wlh = (raw_fs * 1.32).ceil();
                    let sep_h = if scheme.separator.enabled {
                        scheme.separator.thickness.max(1) as f32
                    } else {
                        0.0
                    };
                    let orig_gap = (scheme.pinyin_margin.bottom.max(0)
                        + scheme.candidate_margin.top.max(0)) as f32
                        + sep_h;
                    let orig_py_center =
                        (scheme.pinyin_margin.top as f32 + orig_wlh * 0.5) * art_scale;
                    let orig_cand_center = (scheme.pinyin_margin.top as f32
                        + orig_wlh
                        + orig_gap
                        + orig_wlh * 0.5)
                        * art_scale;

                    let inner_top_px = eff_inner_top_raw as f32 * art_scale;
                    let inner_bot_px = eff_inner_bot_raw as f32 * art_scale;
                    let py_hi = py_line_h.round() as i32;
                    let cand_hi = cand_line_h.round() as i32;

                    let avail_inner_i = (inner_bot_px - inner_top_px).round() as i32;
                    let max_gap_frame = (final_ih as i32 - py_hi - cand_hi).max(0);
                    let target_gap = ((orig_cand_center - orig_py_center)
                        - 0.5 * (py_hi + cand_hi) as f32)
                        .round() as i32;
                    let min_gap = if avail_inner_i >= py_hi + cand_hi + 2 && max_gap_frame >= 2 {
                        2
                    } else {
                        0
                    };
                    let max_gap = (avail_inner_i - 4 - py_hi - cand_hi)
                        .clamp(min_gap, max_gap_frame.max(min_gap))
                        .min(max_gap_frame);
                    let row_gap = target_gap.clamp(min_gap.min(max_gap), max_gap);

                    let hi_py_frame = (final_ih as i32 - (py_hi + row_gap + cand_hi)).max(0);
                    let lo_py = (inner_top_px.round() as i32 + 2).clamp(0, hi_py_frame);
                    let hi_py = (inner_bot_px.round() as i32 - 2 - (py_hi + row_gap + cand_hi))
                        .clamp(lo_py, hi_py_frame.max(lo_py))
                        .min(hi_py_frame);
                    let py_top = (orig_py_center - py_hi as f32 * 0.5)
                        .round()
                        .clamp(lo_py as f32, hi_py as f32) as i32;
                    let cand_top = py_top + py_hi + row_gap;
                    let cand_bottom_pad = (final_ih as i32 - (cand_top + cand_hi)).max(0);
                    let mut tt = (row_gap / 2).clamp(hi_margin.top.min(py_top), py_top.max(0));
                    let mut tb = (row_gap - tt).max(0);
                    if tb > cand_bottom_pad {
                        let extra = tb - cand_bottom_pad;
                        if tt + extra <= py_top {
                            tt += extra;
                            tb = cand_bottom_pad;
                        }
                    }
                    let ct = (py_top - tt).max(0);
                    let cb = (cand_bottom_pad - tb).max(0);

                    // Keep upper artwork/preedit band and bottom edge in unstretched 9-slice caps.
                    let cand_mid = (cand_top + cand_hi / 2).clamp(3, (final_ih as i32 - 4).max(3));
                    let v_top = (cand_mid - 3).clamp(1, (final_ih as i32 - 3).max(1));
                    let v_bot =
                        (final_ih as i32 - (cand_mid + 3)).clamp(1, (final_ih as i32 - v_top - 1).max(1));
                    bg_margin = MarginBox {
                        left: sl as i32,
                        right: sr as i32,
                        top: v_top,
                        bottom: v_bot,
                    };

                    let (ov_right_w, _) = compute_ov_reserved(art_scale);
                    let raw_left = scheme
                        .candidate_margin
                        .left
                        .max(scheme.pinyin_margin.left)
                        .max(0) as f32
                        * art_scale;
                    let raw_right = scheme
                        .candidate_margin
                        .right
                        .max(scheme.pinyin_margin.right)
                        .max(0) as f32
                        * art_scale;
                    let eff_right = if ov_right_w > 0.0 && raw_right < ov_right_w + 16.0 * art_scale
                    {
                        raw_right + ov_right_w
                    } else {
                        raw_right
                    };
                    let gap_l = (cand_gap / 2).max(hi_margin.left);
                    let gap_r = (cand_gap - cand_gap / 2).max(hi_margin.right);
                    text_margin = MarginBox {
                        left: gap_l,
                        right: gap_r,
                        top: tt,
                        bottom: tb,
                    };
                    content_margin = MarginBox {
                        left: (raw_left.round() as i32 - gap_l)
                            .max(hi_margin.left - gap_l)
                            .max(0),
                        right: (eff_right.round() as i32 - gap_r)
                            .max(hi_margin.right - gap_r)
                            .max(0),
                        top: ct,
                        bottom: cb,
                    };

                    let cap_w = bg_margin.left + bg_margin.right + 4;
                    let chrome_w = content_margin.left
                        + content_margin.right
                        + text_margin.left
                        + text_margin.right;
                    let needed_px = (cap_w - chrome_w).max(0);
                    if needed_px > 0 && eff_font_px > 1.0 {
                        min_content_em =
                            ((needed_px as f32) / eff_font_px).ceil().clamp(1.0, 24.0) as i32;
                    }
                } else {
                    let art_scale = base_art_s;
                    overlay_art_scale = art_scale;
                    if (art_scale - 1.0).abs() > 0.02 {
                        let new_w = (orig_w as f32 * art_scale).round().max(1.0) as u32;
                        let new_h = (orig_h as f32 * art_scale).round().max(1.0) as u32;
                        src_img =
                            imageops::resize(&src_img, new_w, new_h, imageops::FilterType::Lanczos3);
                    }
                    let (final_iw, final_ih) = src_img.dimensions();
                    save_png_atomically(&out_dir.join("panel.png"), &src_img)?;
                    let (sl, sr) = clamp_margin_pair(
                        (scheme.horizontal_slice.start as f32 * art_scale).round() as i32,
                        (scheme.horizontal_slice.end as f32 * art_scale).round() as i32,
                        final_iw,
                    );
                    let (st, sb) = clamp_margin_pair(
                        (scheme.vertical_slice.start as f32 * art_scale).round() as i32,
                        (scheme.vertical_slice.end as f32 * art_scale).round() as i32,
                        final_ih,
                    );
                    bg_margin = MarginBox {
                        left: sl as i32,
                        right: sr as i32,
                        top: st as i32,
                        bottom: sb as i32,
                    };

                    let (ov_right_w, ov_bot_h) = compute_ov_reserved(art_scale);
                    let eff_top =
                        effective_vertical_top_margin(bg_sz, scheme.pinyin_margin.top, art_scale)
                            .round()
                            .max(0.0) as i32;
                    let base_bot = effective_vertical_bottom_margin(
                        bg_sz,
                        scheme.pinyin_margin.top,
                        scheme.candidate_margin.bottom,
                        art_scale,
                    );
                    let eff_bot = if ov_bot_h > 0.0 {
                        base_bot.max(ov_bot_h + 4.0 * art_scale)
                    } else {
                        base_bot
                    }
                    .round()
                    .max(0.0) as i32;
                    let raw_left = scheme
                        .candidate_margin
                        .left
                        .max(scheme.pinyin_margin.left)
                        .max(0) as f32
                        * art_scale;
                    let raw_right = scheme
                        .candidate_margin
                        .right
                        .max(scheme.pinyin_margin.right)
                        .max(0) as f32
                        * art_scale;
                    let eff_right = if ov_right_w > 0.0 && raw_right < ov_right_w + 16.0 * art_scale
                    {
                        raw_right + ov_right_w
                    } else {
                        raw_right
                    };
                    let vgap = sc_i((if cfg.candidate_gap >= 0 {
                        cfg.candidate_gap
                    } else {
                        d.vertical_item_gap.max(2)
                    }) as f32)
                    .clamp(0, sc_i(20.0).max(16));
                    let min_pad_v = sc_i(2.0).max(1);
                    let min_pad_h = sc_i(4.0).max(2);
                    let tt = (hi_margin.top + vgap / 2).max(min_pad_v);
                    let tb = (hi_margin.bottom + (vgap - vgap / 2)).max(min_pad_v);
                    let tl = hi_margin.left.max(min_pad_h);
                    let tr = hi_margin.right.max(min_pad_h);
                    text_margin = MarginBox {
                        left: tl,
                        right: tr,
                        top: tt,
                        bottom: tb,
                    };
                    content_margin = MarginBox {
                        left: (raw_left.round() as i32 - tl)
                            .max(hi_margin.left - tl)
                            .max(0),
                        right: (eff_right.round() as i32 - tr)
                            .max(hi_margin.right - tr)
                            .max(0),
                        top: (eff_top - tt).max(0),
                        bottom: (eff_bot - tb).max(hi_margin.bottom - tb).max(0),
                    };

                    let cap_w = bg_margin.left + bg_margin.right + 4;
                    let chrome_w = content_margin.left
                        + content_margin.right
                        + text_margin.left
                        + text_margin.right;
                    let needed_w = (cap_w - chrome_w).max(0);
                    if needed_w > 0 && eff_font_px > 1.0 {
                        min_content_em =
                            ((needed_w as f32) / eff_font_px).ceil().clamp(1.0, 24.0) as i32;
                    }
                    let cap_h = bg_margin.top + bg_margin.bottom + 4;
                    let chrome_h = content_margin.top + content_margin.bottom;
                    let row_h =
                        (pango_line_h.round() as i32 + text_margin.top + text_margin.bottom).max(1);
                    let needed_h = (cap_h - chrome_h).max(0);
                    if needed_h > 0 {
                        min_vertical_rows = ((needed_h + row_h - 1) / row_h).clamp(2, 8);
                    }
                }
            } else {
                // Cover mode: pre-bake a representative static rounded card 9-patch
                let (cw, ch) = if vertical {
                    (sc_u(220.0), sc_u(260.0))
                } else {
                    (sc_u(440.0), sc_u(86.0))
                };
                let r = board_radius.clamp(0.0, sc(28.0).max(18.0));
                let panel_png = bake_cover_panel_png(
                    &src_img,
                    cw,
                    ch,
                    r,
                    eff_bg,
                    border_col,
                    border_w,
                    scheme.image_scale,
                    scheme.image_offset_x,
                    scheme.image_offset_y,
                    eff_opacity * scheme.image_opacity,
                );
                save_png_atomically(&out_dir.join("panel.png"), &panel_png)?;
                let pad = (r.ceil() as i32 + border_w.ceil() as i32 + sc_i(2.0).max(1))
                    .clamp(4, sc_i(34.0).max(24));
                bg_margin = MarginBox {
                    left: pad,
                    right: pad,
                    top: pad,
                    bottom: pad,
                };
                if eff_opacity * scheme.image_opacity < 0.98 {
                    enable_blur = true;
                    blur_mask_name = Some("panel.png");
                }
                let (ov_right_w, ov_bot_h) = compute_ov_reserved(user_scale);
                let raw_left =
                    sc_i(scheme.candidate_margin.left.max(scheme.pinyin_margin.left).max(10) as f32);
                let raw_right =
                    sc_i(scheme.candidate_margin.right.max(scheme.pinyin_margin.right).max(10) as f32);
                let eff_right =
                    if ov_right_w > 0.0 && (raw_right as f32) < ov_right_w + 16.0 * user_scale {
                        raw_right + ov_right_w.round() as i32
                    } else {
                        raw_right
                    };
                if !vertical {
                    let gap_l = (cand_gap / 2).max(hi_margin.left);
                    let gap_r = (cand_gap - cand_gap / 2).max(hi_margin.right);
                    let min_t = sc_i(4.0).max(2);
                    let min_b = sc_i(5.0).max(3);
                    let pad3 = sc_i(3.0).max(2);
                    text_margin = MarginBox {
                        left: gap_l,
                        right: gap_r,
                        top: hi_margin.top.max(min_t),
                        bottom: (hi_margin.bottom + 1).max(min_b),
                    };
                    content_margin = MarginBox {
                        left: (raw_left - gap_l).max(hi_margin.left + pad3 - gap_l).max(min_t),
                        right: (eff_right - gap_r).max(hi_margin.right + pad3 - gap_r).max(min_t),
                        top: sc_i(scheme.pinyin_margin.top as f32).max(min_t),
                        bottom: sc_i(scheme.candidate_margin.bottom as f32)
                            .max(hi_margin.bottom + pad3 - text_margin.bottom)
                            .max(min_b),
                    };
                } else {
                    let vgap = cand_gap.clamp(0, sc_i(20.0).max(16));
                    let min_v = sc_i(2.0).max(1);
                    let min_s = sc_i(4.0).max(2);
                    let pad3 = sc_i(3.0).max(2);
                    let tt = (hi_margin.top + vgap / 2).max(min_v);
                    let tb = (hi_margin.bottom + (vgap - vgap / 2)).max(min_v);
                    text_margin = MarginBox {
                        left: hi_margin.left,
                        right: hi_margin.right,
                        top: tt,
                        bottom: tb,
                    };
                    let eff_bot = sc_i(scheme.candidate_margin.bottom as f32).max(
                        if ov_bot_h > 0.0 {
                            ov_bot_h.round() as i32 + min_s
                        } else {
                            sc_i(6.0).max(3)
                        },
                    );
                    content_margin = MarginBox {
                        left: (raw_left - hi_margin.left).max(min_s),
                        right: (eff_right - hi_margin.right).max(min_s),
                        top: sc_i(scheme.pinyin_margin.top as f32).max(min_s),
                        bottom: (eff_bot - tb).max(hi_margin.bottom + pad3 - tb).max(min_s),
                    };
                }
            }
        } else {
            panel_image_name = "panel.svg";
            if bg_alpha < 250 {
                enable_blur = true;
                blur_mask_name = Some("panel.svg");
            }
            let bg_pad = (board_radius.ceil() as i32 + border_w.ceil() as i32 + 1)
                .clamp(4, sc_i(34.0).max(24));
            let dim = (bg_pad * 2 + sc_i(24.0).max(16)) as u32;
            let panel_svg = render_rounded_rect_svg(
                dim,
                dim,
                board_radius,
                eff_bg,
                border_col,
                border_w,
            );
            write_svg_atomically(&out_dir.join("panel.svg"), &panel_svg)?;
            bg_margin = MarginBox {
                left: bg_pad,
                right: bg_pad,
                top: bg_pad,
                bottom: bg_pad,
            };
            let (ov_right_w, ov_bot_h) = compute_ov_reserved(user_scale);
            let raw_left =
                sc_i(scheme.candidate_margin.left.max(scheme.pinyin_margin.left).max(8) as f32);
            let raw_right =
                sc_i(scheme.candidate_margin.right.max(scheme.pinyin_margin.right).max(8) as f32);
            let eff_right =
                if ov_right_w > 0.0 && (raw_right as f32) < ov_right_w + 16.0 * user_scale {
                    raw_right + ov_right_w.round() as i32
                } else {
                    raw_right
                };
            if !vertical {
                let gap_l = (cand_gap / 2).max(hi_margin.left);
                let gap_r = (cand_gap - cand_gap / 2).max(hi_margin.right);
                let min_t = sc_i(4.0).max(2);
                let min_b = sc_i(5.0).max(3);
                let pad3 = sc_i(3.0).max(2);
                text_margin = MarginBox {
                    left: gap_l,
                    right: gap_r,
                    top: hi_margin.top.max(min_t),
                    bottom: (hi_margin.bottom + 1).max(min_b),
                };
                content_margin = MarginBox {
                    left: (raw_left - gap_l).max(hi_margin.left + pad3 - gap_l).max(min_t),
                    right: (eff_right - gap_r).max(hi_margin.right + pad3 - gap_r).max(min_t),
                    top: sc_i(scheme.pinyin_margin.top as f32).max(min_t),
                    bottom: sc_i(scheme.candidate_margin.bottom as f32)
                        .max(hi_margin.bottom + pad3 - text_margin.bottom)
                        .max(min_b),
                };
            } else {
                let vgap = cand_gap.clamp(0, sc_i(20.0).max(16));
                let min_v = sc_i(2.0).max(1);
                let min_s = sc_i(4.0).max(2);
                let pad3 = sc_i(3.0).max(2);
                let tt = (hi_margin.top + vgap / 2).max(min_v);
                let tb = (hi_margin.bottom + (vgap - vgap / 2)).max(min_v);
                text_margin = MarginBox {
                    left: hi_margin.left,
                    right: hi_margin.right,
                    top: tt,
                    bottom: tb,
                };
                let eff_bot = sc_i(scheme.candidate_margin.bottom as f32).max(if ov_bot_h > 0.0 {
                    ov_bot_h.round() as i32 + min_s
                } else {
                    sc_i(6.0).max(3)
                });
                content_margin = MarginBox {
                    left: (raw_left - hi_margin.left).max(min_s),
                    right: (eff_right - hi_margin.right).max(min_s),
                    top: sc_i(scheme.pinyin_margin.top as f32).max(min_s),
                    bottom: (eff_bot - tb).max(hi_margin.bottom + pad3 - tb).max(min_s),
                };
            }
        }

        // Write scaled overlay if present, negating offset for right/bottom Fcitx5 gravities
        if let Some((ov_img, ov)) = loaded_overlay {
            let ov_out = if (overlay_art_scale - 1.0).abs() > 0.02 {
                let nw = (ov_img.width() as f32 * overlay_art_scale).round().max(1.0) as u32;
                let nh = (ov_img.height() as f32 * overlay_art_scale).round().max(1.0) as u32;
                imageops::resize(&ov_img, nw, nh, imageops::FilterType::Lanczos3)
            } else {
                ov_img
            };
            if save_png_atomically(&out_dir.join("overlay.png"), &ov_out).is_ok() {
                let is_right = matches!(
                    ov.anchor.as_str(),
                    "top_right" | "middle_right" | "bottom_right"
                );
                let is_bottom = matches!(
                    ov.anchor.as_str(),
                    "bottom_left" | "bottom_center" | "bottom_right"
                );
                let raw_ox = (ov.offset_x as f32 * overlay_art_scale).round() as i32;
                let raw_oy = (ov.offset_y as f32 * overlay_art_scale).round() as i32;
                overlay_conf = Some((
                    "overlay.png".to_string(),
                    ov.anchor.clone(),
                    if is_right { -raw_ox } else { raw_ox },
                    if is_bottom { -raw_oy } else { raw_oy },
                ));
            }
        }

        normal_color = cand_col;
        normal_label_color = raw_number;
        preedit_color = raw_pinyin;
        highlight_cand_color = first_col;
        highlight_label_color = raw_first_number;
        comment_color = raw_comment;
        highlight_comment_color = raw_comment;
        control_color = parse_hex_argb(&d.control_color)
            .unwrap_or_else(|| readable_on(eff_backdrop_opaque, cand_col));

        // Page buttons
        let prev_custom = safe_asset_path(pkg_dir, &scheme.prev_page.image)
            .and_then(|p| load_static_first_frame(&p));
        let next_custom = safe_asset_path(pkg_dir, &scheme.next_page.image)
            .and_then(|p| load_static_first_frame(&p));
        if let Some(mut img) = prev_custom {
            if (overlay_art_scale - 1.0).abs() > 0.02 {
                let nw = (img.width() as f32 * overlay_art_scale).round().max(1.0) as u32;
                let nh = (img.height() as f32 * overlay_art_scale).round().max(1.0) as u32;
                img = imageops::resize(&img, nw, nh, imageops::FilterType::Lanczos3);
            }
            save_png_atomically(&out_dir.join("prev.png"), &img)?;
            prev_image_name = "prev.png";
        } else {
            write_svg_atomically(
                &out_dir.join("prev.svg"),
                &render_chevron_svg(icon_sz, true, control_color),
            )?;
            prev_image_name = "prev.svg";
        }
        if let Some(mut img) = next_custom {
            if (overlay_art_scale - 1.0).abs() > 0.02 {
                let nw = (img.width() as f32 * overlay_art_scale).round().max(1.0) as u32;
                let nh = (img.height() as f32 * overlay_art_scale).round().max(1.0) as u32;
                img = imageops::resize(&img, nw, nh, imageops::FilterType::Lanczos3);
            }
            save_png_atomically(&out_dir.join("next.png"), &img)?;
            next_image_name = "next.png";
        } else {
            write_svg_atomically(
                &out_dir.join("next.svg"),
                &render_chevron_svg(icon_sz, false, control_color),
            )?;
            next_image_name = "next.svg";
        }

        menu_bg = eff_backdrop_opaque;
        menu_border = if (border_col >> 24) > 0 {
            border_col
        } else {
            with_alpha_argb(cand_col, 0x33)
        };
        menu_fg = readable_on(menu_bg, cand_col);
        menu_hi_bg = pill_fallback_fill;
        menu_hi_fg = readable_on(pill_fallback_fill, first_col);
        menu_sep = with_alpha_argb(cand_col, 0x2A);
    } else {
        // Built-in Material 3 / preset / custom seed
        let op = (cfg.opacity_pct as f32 / 100.0).clamp(0.4, 1.0);
        let bg_alpha = (op * 255.0).round().clamp(0.0, 255.0) as u8;
        if bg_alpha < 250 {
            enable_blur = true;
            blur_mask_name = Some("panel.svg");
        }
        let bg_base = if cfg.color_bg != 0 {
            cfg.color_bg
        } else {
            skin.effective_backdrop
        };
        let eff_bg = with_alpha_argb(bg_base, bg_alpha);
        let eff_backdrop_opaque = with_alpha_argb(bg_base, 0xFF);

        let border_col = if cfg.color_border != 0 {
            cfg.color_border
        } else if (skin.tokens.split_line >> 24) == 0 {
            skin.tokens.key_stroke
        } else {
            skin.tokens.split_line
        };
        let border_w = sc(m.border_width_dp.max(0.0));
        let board_r = sc(if cfg.board_radius >= 0 {
            cfg.board_radius as f32
        } else {
            m.effective_popup_board_radius_dp()
        });
        let pill_r = sc(if cfg.pill_radius >= 0 {
            cfg.pill_radius as f32
        } else {
            m.effective_popup_pill_radius_dp()
        });

        panel_image_name = "panel.svg";
        let bg_pad =
            (board_r.ceil() as i32 + border_w.ceil() as i32 + 1).clamp(4, sc_i(34.0).max(24));
        let dim = (bg_pad * 2 + sc_i(24.0).max(16)) as u32;
        let panel_svg = render_rounded_rect_svg(dim, dim, board_r, eff_bg, border_col, border_w);
        write_svg_atomically(&out_dir.join("panel.svg"), &panel_svg)?;
        bg_margin = MarginBox {
            left: bg_pad,
            right: bg_pad,
            top: bg_pad,
            bottom: bg_pad,
        };

        let first_pill_base = pill_base(
            m.candidate_pill_color,
            true,
            skin.tokens.candidate_highlight,
            skin.tokens.candidate_text,
        );
        let pill_fill = if cfg.color_pill != 0 {
            cfg.color_pill
        } else {
            pill_color(first_pill_base, m.candidate_pill_alpha, true)
        };
        highlight_image_name = "highlight.svg";
        let (hl, hr, ht, hb) = if vertical {
            (
                sc_i(10.0).max(4),
                sc_i(10.0).max(4),
                sc_i(4.0).max(2),
                sc_i(4.0).max(2),
            )
        } else {
            (
                sc_i(9.0).max(4),
                sc_i(9.0).max(4),
                sc_i(4.0).max(2),
                sc_i(4.0).max(2),
            )
        };
        hi_margin = MarginBox {
            left: hl,
            right: hr,
            top: ht,
            bottom: hb,
        };
        let hw = (hl + hr + sc_i(24.0).max(12)) as u32;
        let hh = (ht + hb + (pango_line_h.round() as i32 - 4).max(10)) as u32;
        let hi_svg =
            render_rounded_rect_svg(hw, hh, pill_r.clamp(0.0, sc(14.0).max(8.0)), pill_fill, 0, 0.0);
        write_svg_atomically(&out_dir.join("highlight.svg"), &hi_svg)?;

        let cand_ink = readable_on(eff_backdrop_opaque, skin.tokens.candidate_text);
        let first_ink = pill_ink(pill_fill, eff_backdrop_opaque, skin.tokens.candidate_highlight);
        let preedit_ink = if cfg.color_pinyin != 0 {
            cfg.color_pinyin
        } else {
            cand_ink
        };
        let label_ink = if cfg.color_number != 0 {
            cfg.color_number
        } else {
            with_alpha_argb(cand_ink, 0x99)
        };
        let cmt_ink = if cfg.color_comment != 0 {
            cfg.color_comment
        } else {
            with_alpha_argb(cand_ink, 0xB0)
        };
        control_color = readable_on(eff_backdrop_opaque, skin.tokens.tool_icon);

        write_svg_atomically(
            &out_dir.join("prev.svg"),
            &render_chevron_svg(icon_sz, true, control_color),
        )?;
        write_svg_atomically(
            &out_dir.join("next.svg"),
            &render_chevron_svg(icon_sz, false, control_color),
        )?;
        prev_image_name = "prev.svg";
        next_image_name = "next.svg";

        normal_color = cand_ink;
        normal_label_color = label_ink;
        preedit_color = preedit_ink;
        highlight_cand_color = first_ink;
        highlight_label_color = first_ink;
        comment_color = cmt_ink;
        highlight_comment_color = with_alpha_argb(first_ink, 0xCC);

        if !vertical {
            let gap = sc_i(if cfg.candidate_gap >= 0 {
                cfg.candidate_gap as f32
            } else {
                m.item_gap_dp
            })
            .clamp(0, sc_i(24.0).max(18));
            let gap_l = gap / 2;
            let gap_r = gap - gap_l;
            text_margin = MarginBox {
                left: hl + gap_l,
                right: hr + gap_r,
                top: ht,
                bottom: hb + 1,
            };
            let min_h = sc_i(4.0).max(2);
            let max_h = sc_i(14.0).max(10);
            let pad10 = sc_i(10.0).max(4);
            content_margin = MarginBox {
                left: (pad10 - gap_l).clamp(min_h, max_h),
                right: (pad10 - gap_r).clamp(min_h, max_h),
                top: ht,
                bottom: sc_i(6.0).max(3),
            };
        } else {
            let vgap = sc_i(if cfg.candidate_gap >= 0 {
                cfg.candidate_gap as f32
            } else {
                4.0
            })
            .clamp(0, sc_i(20.0).max(16));
            let vgap_t = vgap / 2;
            let vgap_b = vgap - vgap_t;
            text_margin = MarginBox {
                left: hl,
                right: hr,
                top: ht + vgap_t,
                bottom: hb + vgap_b,
            };
            content_margin = MarginBox {
                left: sc_i(10.0).max(5),
                right: sc_i(10.0).max(5),
                top: sc_i(4.0).max(3),
                bottom: (sc_i(7.0) - vgap_b).clamp(sc_i(4.0).max(3), sc_i(12.0).max(8)),
            };
        }

        menu_bg = eff_backdrop_opaque;
        menu_border = border_col;
        menu_fg = cand_ink;
        menu_hi_bg = pill_fill;
        menu_hi_fg = first_ink;
        menu_sep = crate::skin_tokens::color_mix(eff_backdrop_opaque, cand_ink, 0.16);
    }

    write_svg_atomically(
        &out_dir.join("arrow.svg"),
        &render_chevron_svg(icon_sz, false, menu_fg),
    )?;
    write_svg_atomically(
        &out_dir.join("radio.svg"),
        &render_radio_svg(icon_sz, menu_hi_fg),
    )?;

    let mut conf = String::new();
    conf.push_str("# Generated by ZheGuang Settings. Manual edits will be overwritten.\n");
    if min_content_em > 0 {
        conf.push_str(&format!("# ZheGuangMinContentEm={min_content_em}\n"));
    }
    if min_vertical_rows > 0 {
        conf.push_str(&format!("# ZheGuangMinRows={min_vertical_rows}\n"));
    }
    conf.push_str("[Metadata]\n");
    conf.push_str(&format!("Name={meta_name}\n"));
    conf.push_str("Version=1\n");
    conf.push_str("Author=ZheGuang\n");
    conf.push_str("Description=ZheGuang dynamic theme for Fcitx5 ClassicUI\n\n");

    conf.push_str("[InputPanel]\n");
    conf.push_str(&format!("NormalColor={}\n", argb_to_fcitx_hex(normal_color)));
    conf.push_str(&format!("HighlightColor={}\n", argb_to_fcitx_hex(preedit_color)));
    conf.push_str("HighlightBackgroundColor=#00000000\n");
    conf.push_str(&format!(
        "HighlightCandidateColor={}\n",
        argb_to_fcitx_hex(highlight_cand_color)
    ));
    conf.push_str(&format!(
        "CandidateLabelColor={}\n",
        argb_to_fcitx_hex(normal_label_color)
    ));
    conf.push_str(&format!(
        "HighlightCandidateLabelColor={}\n",
        argb_to_fcitx_hex(highlight_label_color)
    ));
    conf.push_str(&format!(
        "CandidateCommentColor={}\n",
        argb_to_fcitx_hex(comment_color)
    ));
    conf.push_str(&format!(
        "HighlightCandidateCommentColor={}\n",
        argb_to_fcitx_hex(highlight_comment_color)
    ));
    // Fcitx5 parses LabelTextSizeFactor / CommentTextSizeFactor as integer percentages (0..400).
    conf.push_str(&format!("LabelTextSizeFactor={label_size_factor}\n"));
    conf.push_str("CommentTextSizeFactor=68\n");
    conf.push_str(&format!(
        "FullWidthHighlight={}\n",
        if vertical { "True" } else { "False" }
    ));
    conf.push_str(&format!(
        "PageButtonAlignment={}\n",
        if vertical { "Top" } else { "Last Candidate" }
    ));
    conf.push_str(&format!(
        "EnableBlur={}\n",
        if enable_blur { "True" } else { "False" }
    ));
    if let Some(mask) = blur_mask_name {
        conf.push_str(&format!("BlurMask={mask}\n"));
    }
    conf.push('\n');

    conf.push_str("[InputPanel/ContentMargin]\n");
    conf.push_str(&format!("Left={}\n", content_margin.left));
    conf.push_str(&format!("Right={}\n", content_margin.right));
    conf.push_str(&format!("Top={}\n", content_margin.top));
    conf.push_str(&format!("Bottom={}\n\n", content_margin.bottom));

    conf.push_str("[InputPanel/TextMargin]\n");
    conf.push_str(&format!("Left={}\n", text_margin.left));
    conf.push_str(&format!("Right={}\n", text_margin.right));
    conf.push_str(&format!("Top={}\n", text_margin.top));
    conf.push_str(&format!("Bottom={}\n\n", text_margin.bottom));

    conf.push_str("[InputPanel/Background]\n");
    conf.push_str(&format!("Image={panel_image_name}\n"));
    if let Some((ov_name, anchor, ox, oy)) = overlay_conf {
        conf.push_str(&format!("Overlay={ov_name}\n"));
        conf.push_str(&format!("Gravity={}\n", fcitx_gravity(&anchor)));
        conf.push_str(&format!("OverlayOffsetX={ox}\n"));
        conf.push_str(&format!("OverlayOffsetY={oy}\n"));
        conf.push_str("HideOverlayIfOversize=False\n");
    }
    conf.push('\n');

    conf.push_str("[InputPanel/Background/Margin]\n");
    conf.push_str(&format!("Left={}\n", bg_margin.left));
    conf.push_str(&format!("Right={}\n", bg_margin.right));
    conf.push_str(&format!("Top={}\n", bg_margin.top));
    conf.push_str(&format!("Bottom={}\n\n", bg_margin.bottom));

    conf.push_str("[InputPanel/Highlight]\n");
    conf.push_str(&format!("Image={highlight_image_name}\n\n"));

    conf.push_str("[InputPanel/Highlight/Margin]\n");
    conf.push_str(&format!("Left={}\n", hi_margin.left));
    conf.push_str(&format!("Right={}\n", hi_margin.right));
    conf.push_str(&format!("Top={}\n", hi_margin.top));
    conf.push_str(&format!("Bottom={}\n\n", hi_margin.bottom));

    conf.push_str(&format!("[InputPanel/PrevPage]\nImage={prev_image_name}\n\n"));
    conf.push_str("[InputPanel/PrevPage/ClickMargin]\nLeft=5\nRight=5\nTop=4\nBottom=4\n\n");
    conf.push_str(&format!("[InputPanel/NextPage]\nImage={next_image_name}\n\n"));
    conf.push_str("[InputPanel/NextPage/ClickMargin]\nLeft=5\nRight=5\nTop=4\nBottom=4\n\n");

    conf.push_str("[Menu]\n");
    conf.push_str(&format!("NormalColor={}\n", argb_to_fcitx_hex(menu_fg)));
    conf.push_str(&format!(
        "HighlightCandidateColor={}\n\n",
        argb_to_fcitx_hex(menu_hi_fg)
    ));
    conf.push_str("[Menu/Background]\n");
    conf.push_str(&format!("Color={}\n", argb_to_fcitx_hex(menu_bg)));
    conf.push_str(&format!("BorderColor={}\n", argb_to_fcitx_hex(menu_border)));
    conf.push_str("BorderWidth=1\n\n");
    conf.push_str("[Menu/Background/Margin]\nLeft=2\nRight=2\nTop=2\nBottom=2\n\n");
    conf.push_str("[Menu/ContentMargin]\nLeft=4\nRight=4\nTop=4\nBottom=4\n\n");
    conf.push_str("[Menu/Highlight]\n");
    conf.push_str(&format!("Color={}\n\n", argb_to_fcitx_hex(menu_hi_bg)));
    conf.push_str("[Menu/Highlight/Margin]\nLeft=5\nRight=5\nTop=5\nBottom=5\n\n");
    conf.push_str("[Menu/Separator]\n");
    conf.push_str(&format!("Color={}\n\n", argb_to_fcitx_hex(menu_sep)));
    conf.push_str("[Menu/CheckBox]\nImage=radio.svg\n\n");
    conf.push_str("[Menu/SubMenu]\nImage=arrow.svg\n\n");
    conf.push_str("[Menu/TextMargin]\nLeft=6\nRight=6\nTop=5\nBottom=5\n");

    let conf_path = out_dir.join("theme.conf");
    if !write_file_atomically(&conf_path, &conf) {
        return Err(format!("写入 {} 失败", conf_path.display()));
    }
    Ok(eff_font_px)
}

// ---- classicui.conf INI helpers ----

pub fn parse_ini_kv(content: &str) -> BTreeMap<String, String> {
    let mut map = BTreeMap::new();
    for raw_line in content.split('\n') {
        let line = raw_line.strip_suffix('\r').unwrap_or(raw_line).trim();
        if line.is_empty() || line.starts_with('#') || line.starts_with('[') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            let key = k.trim();
            if !key.is_empty() {
                map.insert(key.to_string(), unquote_fcitx_ini_value(v.trim()));
            }
        }
    }
    map
}

fn unquote_fcitx_ini_value(v: &str) -> String {
    if v.len() >= 2 && v.starts_with('"') && v.ends_with('"') {
        v[1..v.len() - 1].to_string()
    } else {
        v.to_string()
    }
}

fn format_fcitx_ini_value(v: &str) -> String {
    if v.contains(' ') {
        format!("\"{v}\"")
    } else {
        v.to_string()
    }
}

pub fn patch_ini_content(existing: &str, updates: &BTreeMap<String, String>) -> String {
    let mut seen = BTreeMap::<String, bool>::new();
    let mut lines: Vec<String> = Vec::new();
    for raw_line in existing.split('\n') {
        let clean = raw_line.strip_suffix('\r').unwrap_or(raw_line);
        let trimmed = clean.trim();
        if !trimmed.is_empty() && !trimmed.starts_with('#') && !trimmed.starts_with('[') {
            if let Some((k, _)) = trimmed.split_once('=') {
                let key = k.trim();
                if let Some(new_val) = updates.get(key) {
                    lines.push(format!("{key}={}", format_fcitx_ini_value(new_val)));
                    seen.insert(key.to_string(), true);
                    continue;
                }
            }
        }
        lines.push(clean.to_string());
    }
    while lines.last().is_some_and(|l| l.is_empty()) {
        lines.pop();
    }
    for (k, v) in updates {
        if !seen.contains_key(k) {
            lines.push(format!("{k}={}", format_fcitx_ini_value(v)));
        }
    }
    let mut out = lines.join("\n");
    out.push('\n');
    out
}

fn is_windows_default_font(fam: &str) -> bool {
    matches!(
        fam.trim().to_ascii_lowercase().as_str(),
        "microsoft yahei ui"
            | "microsoft yahei"
            | "微软雅黑"
            | "simhei"
            | "黑体"
            | "simsun"
            | "宋体"
    )
}

#[derive(Debug, Clone, Copy)]
pub(crate) struct SmartSkinFit {
    /// Baseline art scale factor at `scale_pct == 100` (multiplies `scheme.image_scale`).
    pub art_scale: f32,
    /// Baseline font size in px at `scale_pct == 100` when `cfg.font_size == 0` ("自动").
    pub auto_font_px: f32,
    /// Adjusted horizontal row gap at `user_scale == 1.0` preserving original band centers.
    pub eff_row_gap_1x: f32,
    /// Adjusted raw `pinyin_margin.top` passed to `fit_horizontal_frame` so enlarged auto-font stays centered in band 1 without inflating `inner_pad_raw` or triggering growth.
    pub eff_pinyin_top_raw: i32,
}

/// Computes balanced Linux display scaling and automatic font size for NineSlice image skins
/// so tall illustration cards aren't oversized and tiny default fonts (`14~15px`) remain legible
/// inside their scaled artwork bands without forcing NineSlice growth.
pub(crate) fn compute_smart_skin_fit(
    scheme: &CombinedScheme,
    disp: &SkinDisplayConfig,
    bg_sz: ImageSize,
    vertical: bool,
) -> SmartSkinFit {
    let raw_fs = disp.font_size.clamp(10, 36) as f32;
    let sep_h = if scheme.separator.enabled {
        scheme.separator.thickness.max(1) as f32
    } else {
        0.0
    };
    let raw_gap =
        (scheme.pinyin_margin.bottom.max(0) + scheme.candidate_margin.top.max(0)) as f32 + sep_h;
    if scheme.image_mode != ImageFitMode::NineSlice || !bg_sz.valid() {
        return SmartSkinFit {
            art_scale: 1.0,
            auto_font_px: raw_fs,
            eff_row_gap_1x: raw_gap,
            eff_pinyin_top_raw: scheme.pinyin_margin.top,
        };
    }

    const TARGET_INNER_H: f32 = 68.0;
    const SHRINK_TRIGGER_INNER_H: f32 = 76.0;
    const MAX_TOTAL_H: f32 = 180.0;
    const TARGET_FONT_PX: f32 = 17.0;
    const MIN_AUTO_FONT_PX: f32 = 16.0;
    const MAX_AUTO_FONT_PX: f32 = 18.5;

    if !vertical {
        let eff_inner_top = if bg_sz.has_frame_inner()
            && bg_sz.frame_inner_top >= scheme.pinyin_margin.top - 24
        {
            bg_sz.frame_inner_top
        } else {
            (scheme.pinyin_margin.top - 6).max(0)
        };
        let eff_inner_bot = if bg_sz.has_frame_inner()
            && bg_sz.frame_inner_bottom <= bg_sz.height - scheme.candidate_margin.bottom + 4
        {
            bg_sz.frame_inner_bottom
        } else {
            (bg_sz.height - scheme.candidate_margin.bottom).max(eff_inner_top + 1)
        };
        let inner_h_raw = (eff_inner_bot - eff_inner_top).max(1) as f32;

        let mut smart_s = 1.0f32;
        if bg_sz.height > 100 && inner_h_raw > SHRINK_TRIGGER_INNER_H {
            smart_s = smart_s.min(TARGET_INNER_H / inner_h_raw);
        }
        if bg_sz.height as f32 > MAX_TOTAL_H {
            smart_s = smart_s.min(MAX_TOTAL_H / bg_sz.height as f32);
        }
        smart_s = smart_s.clamp(0.35, 1.0);

        let mut scaled_inner = inner_h_raw * smart_s;
        let mut max_fit_px = (((scaled_inner - 14.0) * 0.5) / 1.50).floor().max(12.0);
        if max_fit_px < MIN_AUTO_FONT_PX && inner_h_raw > 1.0 {
            let need_inner = 2.0 * (MIN_AUTO_FONT_PX * 1.50).round() + 14.0;
            smart_s = smart_s.max((need_inner / inner_h_raw).min(1.0));
            scaled_inner = inner_h_raw * smart_s;
            max_fit_px = (((scaled_inner - 14.0) * 0.5) / 1.50).floor().max(12.0);
        }

        let desired = (raw_fs * smart_s).clamp(TARGET_FONT_PX, MAX_AUTO_FONT_PX);
        let auto_font_px = desired.min(max_fit_px).max(12.0);

        let orig_wlh = (raw_fs * 1.32).ceil();
        let new_wlh = (auto_font_px * 1.32).ceil();
        let new_plh = (auto_font_px * 1.50).round();
        let extra_v = (new_plh - new_wlh).max(0.0);
        let min_win_gap = extra_v + 2.0;
        let max_win_gap = (scaled_inner - 8.0 - 2.0 * new_wlh).max(min_win_gap);
        let orig_center_dist = orig_wlh + raw_gap;
        let eff_row_gap_1x = (orig_center_dist * smart_s - new_wlh).clamp(min_win_gap, max_win_gap);

        let orig_py_center = scheme.pinyin_margin.top as f32 + orig_wlh * 0.5;
        let target_py_top_1x = orig_py_center * smart_s - new_wlh * 0.5;
        let lo = eff_inner_top as f32 * smart_s + 3.0;
        let hi =
            (eff_inner_bot as f32 * smart_s - 3.0 - (2.0 * new_wlh + eff_row_gap_1x)).max(lo);
        let clamped_py_top_1x = target_py_top_1x.clamp(lo, hi);
        let eff_pinyin_top_raw = (clamped_py_top_1x / smart_s).round().max(0.0) as i32;

        SmartSkinFit {
            art_scale: smart_s,
            auto_font_px,
            eff_row_gap_1x,
            eff_pinyin_top_raw,
        }
    } else {
        let mut smart_s = 1.0f32;
        if bg_sz.height > 240 {
            smart_s = smart_s.min(220.0 / bg_sz.height as f32);
        }
        if bg_sz.width > 340 {
            smart_s = smart_s.min(300.0 / bg_sz.width as f32);
        }
        smart_s = smart_s.clamp(0.78, 1.0);
        let auto_font_px = (raw_fs * smart_s).clamp(MIN_AUTO_FONT_PX, MAX_AUTO_FONT_PX);
        SmartSkinFit {
            art_scale: smart_s,
            auto_font_px,
            eff_row_gap_1x: raw_gap * smart_s,
            eff_pinyin_top_raw: scheme.pinyin_margin.top,
        }
    }
}

fn user_scale_factor(cfg: &SkinConfig) -> f32 {
    (cfg.scale_pct as f32 / 100.0).clamp(0.50, 1.50)
}

fn effective_font_px(
    cfg: &SkinConfig,
    pkg: Option<&SkinPackage>,
    skin_candidate_sp: f32,
) -> f32 {
    let base_px = if cfg.font_size > 0 {
        cfg.font_size.clamp(10, 36) as f32
    } else if let Some(p) = pkg {
        p.display.font_size.clamp(10, 36) as f32
    } else {
        skin_candidate_sp.clamp(12.0, 32.0)
    };
    base_px * user_scale_factor(cfg)
}

fn format_pango_pt(pt: f32) -> String {
    let rounded = (pt * 100.0).round() / 100.0;
    let s = format!("{rounded:.2}");
    s.trim_end_matches('0').trim_end_matches('.').to_string()
}

fn resolved_fcitx_font_family(cfg: &SkinConfig, pkg: Option<&SkinPackage>) -> String {
    if !cfg.font_ch.trim().is_empty() {
        cfg.font_ch.trim().to_string()
    } else if let Some(p) = pkg {
        let pf = p.display.font_ch.trim();
        if !pf.is_empty() && !is_windows_default_font(pf) {
            pf.to_string()
        } else {
            "Sans".to_string()
        }
    } else {
        "Sans".to_string()
    }
}

#[cfg(not(windows))]
fn query_fontconfig_line_ratio(query: &str) -> Option<f32> {
    use ab_glyph::{Font, FontRef};
    let output = Command::new("fc-match")
        .args(["-f", "%{file}\t%{index}", query])
        .stdin(Stdio::null())
        .output()
        .ok()?;
    if !output.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&output.stdout);
    let mut parts = text.trim().splitn(2, '\t');
    let file_path = parts.next()?.trim();
    if file_path.is_empty() {
        return None;
    }
    let face_index: u32 = parts.next().and_then(|s| s.trim().parse().ok()).unwrap_or(0);
    let bytes = fs::read(file_path).ok()?;
    let font = FontRef::try_from_slice_and_index(&bytes, face_index).ok()?;
    let upm = font.units_per_em()?;
    if upm <= 0.0 {
        return None;
    }
    let ratio =
        (font.ascent_unscaled() - font.descent_unscaled() + font.line_gap_unscaled().max(0.0))
            / upm;
    Some(ratio.clamp(0.95, 1.85))
}

/// Returns `(preedit_row_height_px, candidate_row_height_px)` matching Pango's actual layout box
/// for the resolved font family (including CJK fallback).
pub(crate) fn measure_pango_row_heights(family: &str, eff_font_px: f32) -> (f32, f32) {
    #[cfg(not(windows))]
    {
        use std::collections::HashMap;
        use std::sync::{Mutex, OnceLock};

        static CACHE: OnceLock<Mutex<HashMap<String, (f32, f32)>>> = OnceLock::new();
        let key = family.trim().to_string();
        let map = CACHE.get_or_init(|| Mutex::new(HashMap::new()));
        if let Ok(guard) = map.lock() {
            if let Some(&(lat, cjk)) = guard.get(&key) {
                return (
                    (eff_font_px * lat).ceil().max(8.0),
                    (eff_font_px * cjk).ceil().max(8.0),
                );
            }
        }
        let latin_ratio = query_fontconfig_line_ratio(&key).unwrap_or(1.42);
        let cjk_query = format!("{key}:charset=4e2d");
        let cjk_ratio = query_fontconfig_line_ratio(&cjk_query)
            .unwrap_or(latin_ratio)
            .max(latin_ratio);
        if let Ok(mut guard) = map.lock() {
            guard.insert(key, (latin_ratio, cjk_ratio));
        }
        (
            (eff_font_px * latin_ratio).ceil().max(8.0),
            (eff_font_px * cjk_ratio).ceil().max(8.0),
        )
    }
    #[cfg(windows)]
    {
        let _ = family;
        (
            (eff_font_px * 1.36).ceil().max(8.0),
            (eff_font_px * 1.38).ceil().max(8.0),
        )
    }
}

fn build_fcitx_font_string_for_px(
    cfg: &SkinConfig,
    pkg: Option<&SkinPackage>,
    eff_font_px: f32,
) -> String {
    let fam = resolved_fcitx_font_family(cfg, pkg);
    let pt = (eff_font_px * 0.75).clamp(6.0, 42.0);
    format!("{fam} {}", format_pango_pt(pt))
}

fn build_fcitx_font_string(
    cfg: &SkinConfig,
    pkg: Option<&SkinPackage>,
    skin_candidate_sp: f32,
) -> String {
    let eff_px = effective_font_px(cfg, pkg, skin_candidate_sp);
    build_fcitx_font_string_for_px(cfg, pkg, eff_px)
}

pub fn ensure_backup_at(classicui_path: &Path, backup_path: &Path) {
    if backup_path.exists() {
        return;
    }
    let current = fs::read_to_string(classicui_path).unwrap_or_default();
    let parsed = parse_ini_kv(&current);
    if let Some(theme) = parsed.get("Theme") {
        if is_zheguang_theme_name(theme) {
            return;
        }
    }
    let mut lines = Vec::new();
    for key in BACKUP_KEYS {
        if let Some(val) = parsed.get(key) {
            lines.push(format!("{key}={}", format_fcitx_ini_value(val)));
        }
    }
    if lines.is_empty() {
        lines.push("Theme=default".to_string());
        lines.push("DarkTheme=default-dark".to_string());
        lines.push("UseDarkTheme=True".to_string());
        lines.push("Vertical Candidate List=False".to_string());
    }
    let _ = write_file_atomically(backup_path, &(lines.join("\n") + "\n"));
}

pub fn restore_backup_at(classicui_path: &Path, backup_path: &Path) -> Result<String, String> {
    let mut restore_map = BTreeMap::new();
    if let Ok(raw) = fs::read_to_string(backup_path) {
        for (k, v) in parse_ini_kv(&raw) {
            if !is_zheguang_theme_name(&v) {
                restore_map.insert(k, v);
            }
        }
    }
    if !restore_map.contains_key("Theme") {
        restore_map.insert("Theme".to_string(), "default".to_string());
    }
    if !restore_map.contains_key("DarkTheme") {
        restore_map.insert("DarkTheme".to_string(), "default-dark".to_string());
    }
    let existing = fs::read_to_string(classicui_path).unwrap_or_default();
    let patched = patch_ini_content(&existing, &restore_map);
    if !write_file_atomically(classicui_path, &patched) {
        return Err(format!("写回 {} 失败", classicui_path.display()));
    }
    let restored_name = restore_map
        .get("Theme")
        .cloned()
        .unwrap_or_else(|| "default".to_string());
    let _ = fs::remove_file(backup_path);
    Ok(restored_name)
}

#[cfg(not(windows))]
fn reload_classicui_dbus() {
    let attempts: [(&str, &[&str]); 3] = [
        (
            "gdbus",
            &[
                "call",
                "--session",
                "--dest",
                "org.fcitx.Fcitx5",
                "--object-path",
                "/controller",
                "--method",
                "org.fcitx.Fcitx.Controller1.ReloadAddonConfig",
                "classicui",
            ],
        ),
        (
            "busctl",
            &[
                "--user",
                "call",
                "org.fcitx.Fcitx5",
                "/controller",
                "org.fcitx.Fcitx.Controller1",
                "ReloadAddonConfig",
                "s",
                "classicui",
            ],
        ),
        (
            "dbus-send",
            &[
                "--session",
                "--type=method_call",
                "--dest=org.fcitx.Fcitx5",
                "/controller",
                "org.fcitx.Fcitx.Controller1.ReloadAddonConfig",
                "string:classicui",
            ],
        ),
    ];
    for (cmd, args) in attempts {
        if let Ok(status) = Command::new(cmd)
            .args(args)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
        {
            if status.success() {
                return;
            }
        }
    }
}

#[cfg(not(windows))]
fn sync_kimpanel_best_effort(font_str: &str, vertical: bool) {
    let desktop = std::env::var("XDG_CURRENT_DESKTOP")
        .unwrap_or_default()
        .to_ascii_uppercase();
    if !desktop.contains("GNOME") {
        return;
    }
    let _ = Command::new("gsettings")
        .args(["set", "org.gnome.shell.extensions.kimpanel", "font", font_str])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();
    let _ = Command::new("gsettings")
        .args([
            "set",
            "org.gnome.shell.extensions.kimpanel",
            "vertical",
            if vertical { "true" } else { "false" },
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status();
}

pub fn apply_zheguang_theme(
    cfg: &SkinConfig,
    sys: SystemThemeState,
    pkg_and_dir: Option<(&SkinPackage, &Path)>,
) -> Result<(), String> {
    let themes_root = fcitx5_themes_dir();
    let classicui_path = classicui_conf_path();
    let backup_path = theme_backup_path();

    ensure_backup_at(&classicui_path, &backup_path);

    let light_dir = themes_root.join(LIGHT_THEME_NAME);
    let dark_dir = themes_root.join(DARK_THEME_NAME);
    let vert_dir = themes_root.join(VERTICAL_THEME_NAME);
    let toast_dir = themes_root.join(TOAST_THEME_NAME);

    let compiled_font_px = if let Some((pkg, pkg_dir)) = pkg_and_dir {
        let px = compile_theme_variant_inner(&light_dir, "ZheGuang", cfg, sys, Some((pkg, pkg_dir)))?;
        if cfg.orientation != "vertical" && pkg.vertical_combined.has_image() {
            let mut v_cfg = cfg.clone();
            v_cfg.orientation = "vertical".to_string();
            compile_theme_variant_inner(
                &vert_dir,
                "ZheGuang Vertical",
                &v_cfg,
                sys,
                Some((pkg, pkg_dir)),
            )?;
        } else {
            let _ = fs::remove_dir_all(&vert_dir);
        }
        let mut toast_cfg = cfg.clone();
        toast_cfg.orientation = "horizontal".to_string();
        toast_cfg.font_size = 0;
        let toast_dark = match cfg.mode.as_str() {
            "dark" => true,
            "light" => false,
            _ => sys.dark,
        };
        compile_theme_variant_inner(
            &toast_dir,
            "ZheGuang Toast",
            &toast_cfg,
            SystemThemeState {
                dark: toast_dark,
                ..sys
            },
            None,
        )?;
        px
    } else {
        let _ = fs::remove_dir_all(&vert_dir);
        let _ = fs::remove_dir_all(&toast_dir);
        let mut light_cfg = cfg.clone();
        light_cfg.mode = "light".to_string();
        let mut dark_cfg = cfg.clone();
        dark_cfg.mode = "dark".to_string();
        let px = compile_theme_variant_inner(
            &light_dir,
            "ZheGuang",
            &light_cfg,
            SystemThemeState {
                dark: false,
                ..sys
            },
            None,
        )?;
        compile_theme_variant_inner(
            &dark_dir,
            "ZheGuang Dark",
            &dark_cfg,
            SystemThemeState { dark: true, ..sys },
            None,
        )?;
        px
    };

    let existing = fs::read_to_string(&classicui_path).unwrap_or_default();
    let font_str =
        build_fcitx_font_string_for_px(cfg, pkg_and_dir.map(|(p, _)| p), compiled_font_px);
    let vertical = cfg.orientation == "vertical";

    let mut updates = BTreeMap::new();
    if pkg_and_dir.is_some() {
        updates.insert("Theme".to_string(), LIGHT_THEME_NAME.to_string());
        updates.insert("DarkTheme".to_string(), LIGHT_THEME_NAME.to_string());
        updates.insert("UseDarkTheme".to_string(), "False".to_string());
    } else {
        match cfg.mode.as_str() {
            "light" => {
                updates.insert("Theme".to_string(), LIGHT_THEME_NAME.to_string());
                updates.insert("DarkTheme".to_string(), LIGHT_THEME_NAME.to_string());
                updates.insert("UseDarkTheme".to_string(), "False".to_string());
            }
            "dark" => {
                updates.insert("Theme".to_string(), DARK_THEME_NAME.to_string());
                updates.insert("DarkTheme".to_string(), DARK_THEME_NAME.to_string());
                updates.insert("UseDarkTheme".to_string(), "False".to_string());
            }
            _ => {
                updates.insert("Theme".to_string(), LIGHT_THEME_NAME.to_string());
                updates.insert("DarkTheme".to_string(), DARK_THEME_NAME.to_string());
                updates.insert("UseDarkTheme".to_string(), "True".to_string());
            }
        }
    }
    updates.insert(
        "Vertical Candidate List".to_string(),
        if vertical { "True" } else { "False" }.to_string(),
    );
    updates.insert("Font".to_string(), font_str.clone());
    updates.insert("UseAccentColor".to_string(), "False".to_string());

    let patched = patch_ini_content(&existing, &updates);
    if !write_file_atomically(&classicui_path, &patched) {
        return Err(format!("写入 {} 失败", classicui_path.display()));
    }

    #[cfg(not(windows))]
    {
        reload_classicui_dbus();
        sync_kimpanel_best_effort(&font_str, vertical);
    }

    Ok(())
}

pub fn restore_backed_up_theme() -> Result<String, String> {
    let restored = restore_backup_at(&classicui_conf_path(), &theme_backup_path())?;
    #[cfg(not(windows))]
    reload_classicui_dbus();
    Ok(restored)
}

pub fn read_current_classicui_theme_summary(linux_enabled: bool) -> String {
    let classicui = fs::read_to_string(classicui_conf_path()).unwrap_or_default();
    let parsed = parse_ini_kv(&classicui);
    let current = parsed
        .get("Theme")
        .cloned()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "default".to_string());
    if linux_enabled {
        let backup = fs::read_to_string(theme_backup_path()).unwrap_or_default();
        let prev = parse_ini_kv(&backup)
            .get("Theme")
            .cloned()
            .filter(|s| !s.is_empty() && !is_zheguang_theme_name(s));
        if let Some(prev_name) = prev {
            format!("已接管 Fcitx5 ClassicUI 候选框（关闭后恢复原主题：{prev_name}）")
        } else {
            "已接管 Fcitx5 ClassicUI 候选框外观（改完即时生效）".to_string()
        }
    } else if is_zheguang_theme_name(&current) {
        "未接管外观 · 检测到 Fcitx5 仍在使用晢珖主题".to_string()
    } else {
        format!("当前保留 Fcitx5 原有主题：{current}；开启后将自动备份并即时应用以下外观")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::codecs::gif::GifEncoder;
    use image::{Delay, Frame};
    use std::time::{SystemTime, UNIX_EPOCH};

    fn unique_tmp_dir(tag: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!("zg_fcitx5_theme_{tag}_{nanos}"));
        let _ = fs::create_dir_all(&dir);
        dir
    }

    #[test]
    fn formats_argb_as_fcitx_rgba() {
        assert_eq!(argb_to_fcitx_hex(0xFF1A_2B3C), "#1a2b3c");
        assert_eq!(argb_to_fcitx_hex(0x801A_2B3C), "#1a2b3c80");
        assert_eq!(argb_to_fcitx_hex(0x0000_0000), "#00000000");
    }

    fn parse_ini_sections(content: &str) -> BTreeMap<String, BTreeMap<String, String>> {
        let mut sections: BTreeMap<String, BTreeMap<String, String>> = BTreeMap::new();
        let mut cur = String::new();
        for raw in content.split('\n') {
            let line = raw.strip_suffix('\r').unwrap_or(raw).trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            if line.starts_with('[') && line.ends_with(']') {
                cur = line[1..line.len() - 1].to_string();
                continue;
            }
            if let Some((k, v)) = line.split_once('=') {
                sections
                    .entry(cur.clone())
                    .or_default()
                    .insert(k.trim().to_string(), unquote_fcitx_ini_value(v.trim()));
            }
        }
        sections
    }

    fn section_margin(sections: &BTreeMap<String, BTreeMap<String, String>>, sec: &str) -> (i32, i32, i32, i32) {
        let m = sections.get(sec).expect(sec);
        let get = |k: &str| m.get(k).and_then(|v| v.parse::<i32>().ok()).unwrap_or(0);
        (get("Left"), get("Right"), get("Top"), get("Bottom"))
    }

    #[test]
    fn compiles_builtin_light_and_dark_themes() {
        let root = unique_tmp_dir("builtin");
        let cfg = SkinConfig {
            preset: "qingci".to_string(),
            orientation: "vertical".to_string(),
            candidate_gap: 6,
            opacity_pct: 90,
            ..SkinConfig::default()
        };
        let light_dir = root.join("zheguang-light");
        compile_theme_variant_to_dir(
            &light_dir,
            "ZheGuang",
            &cfg,
            SystemThemeState {
                dark: false,
                accent_argb: crate::skin_tokens::DEFAULT_SEED,
                has_accent: false,
            },
            None,
        )
        .expect("compile builtin light");

        let conf = fs::read_to_string(light_dir.join("theme.conf")).expect("read theme.conf");
        assert!(conf.contains("Name=ZheGuang"));
        assert!(conf.contains("FullWidthHighlight=True"));
        assert!(conf.contains("LabelTextSizeFactor=76"));
        assert!(conf.contains("CommentTextSizeFactor=68"));
        assert!(conf.contains("CandidateLabelColor="));
        assert!(conf.contains("EnableBlur=True"));
        assert!(!conf.contains("ScaleWithDPI="));
        let secs = parse_ini_sections(&conf);
        assert!(!secs["InputPanel"].contains_key("Spacing"));

        let (cl, _cr, _ct, cb) = section_margin(&secs, "InputPanel/ContentMargin");
        let (tl, _tr, _tt, tb) = section_margin(&secs, "InputPanel/TextMargin");
        let (hl, _hr, ht, hb) = section_margin(&secs, "InputPanel/Highlight/Margin");
        assert!(cb + tb > hb);
        assert!(cl + tl > hl);
        assert!(tl >= hl);
        assert!(ht <= 6);

        for asset in ["panel.svg", "highlight.svg", "prev.svg", "next.svg", "arrow.svg", "radio.svg"] {
            let p = light_dir.join(asset);
            assert!(p.is_file(), "missing {asset}");
            let svg = fs::read_to_string(&p).unwrap();
            assert!(svg.contains("<svg "));
            assert!(svg.contains("width=\""));
            assert!(svg.contains("height=\""));
            assert!(svg.contains("viewBox=\""));
        }
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn sakura_horizontal_produces_balanced_margins_and_valid_svg() {
        let root = unique_tmp_dir("sakura_h");
        let cfg = SkinConfig {
            preset: "sakura".to_string(),
            orientation: "horizontal".to_string(),
            ..SkinConfig::default()
        };
        let out_dir = root.join("zheguang-dark");
        compile_theme_variant_to_dir(
            &out_dir,
            "ZheGuang Dark",
            &cfg,
            SystemThemeState {
                dark: true,
                accent_argb: crate::skin_tokens::DEFAULT_SEED,
                has_accent: false,
            },
            None,
        )
        .expect("compile sakura horizontal");

        let conf = fs::read_to_string(out_dir.join("theme.conf")).expect("read theme.conf");
        let secs = parse_ini_sections(&conf);
        let (cl, _cr, _ct, cb) = section_margin(&secs, "InputPanel/ContentMargin");
        let (tl, tr, _tt, tb) = section_margin(&secs, "InputPanel/TextMargin");
        let (hl, hr, _ht, hb) = section_margin(&secs, "InputPanel/Highlight/Margin");
        assert_eq!(cl + tl - hl, 10);
        assert_eq!(cb + tb - hb, 7);
        assert_eq!((tl - hl) + (tr - hr), 4);

        for name in ["panel.svg", "highlight.svg", "prev.svg", "next.svg", "arrow.svg", "radio.svg"] {
            let svg = fs::read_to_string(out_dir.join(name)).expect(name);
            assert!(svg.starts_with("<svg "), "{name}");
            assert!(svg.contains("width=\""), "{name}");
            assert!(svg.contains("height=\""), "{name}");
            assert!(svg.contains("viewBox=\""), "{name}");
            // Ensure SVG never uses 8-digit #rrggbbaa colors
            for tok in svg.split('"') {
                if let Some(hex) = tok.strip_prefix('#') {
                    assert!(hex.len() == 6 || hex.len() == 3, "bad svg hex #{hex} in {name}");
                }
            }
        }
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn flattens_animated_gif_skin_to_static_png() {
        let root = unique_tmp_dir("gif");
        let skin_dir = root.join("skin");
        let out_dir = root.join("out");
        fs::create_dir_all(&skin_dir).unwrap();

        // Create a 2-frame animated GIF as background and sticker (tall enough for 2 rows at 1.0x)
        let gif_path = skin_dir.join("bg.gif");
        {
            let file = fs::File::create(&gif_path).unwrap();
            let mut enc = GifEncoder::new(file);
            let f1 = Frame::from_parts(
                ImageBuffer::from_pixel(120, 80, Rgba([255, 0, 0, 255])),
                0,
                0,
                Delay::from_numer_denom_ms(100, 1),
            );
            let f2 = Frame::from_parts(
                ImageBuffer::from_pixel(120, 80, Rgba([0, 255, 0, 255])),
                0,
                0,
                Delay::from_numer_denom_ms(100, 1),
            );
            enc.encode_frames([f1, f2]).unwrap();
        }

        let mut pkg = SkinPackage::default();
        pkg.horizontal_combined.image = "bg.gif".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::NineSlice;
        pkg.horizontal_combined.horizontal_slice.start = 6;
        pkg.horizontal_combined.horizontal_slice.end = 6;
        pkg.horizontal_combined.vertical_slice.start = 6;
        pkg.horizontal_combined.vertical_slice.end = 6;
        pkg.horizontal_combined.pinyin_margin.top = 8;
        pkg.horizontal_combined.pinyin_margin.bottom = 4;
        pkg.horizontal_combined.candidate_margin.top = 4;
        pkg.horizontal_combined.candidate_margin.bottom = 8;
        pkg.horizontal_combined.overlays.push(OverlaySpec {
            image: "bg.gif".to_string(),
            anchor: "top_right".to_string(),
            offset_x: -4,
            offset_y: 2,
            above_text: true,
        });

        let cfg = SkinConfig::default();
        compile_theme_variant_to_dir(
            &out_dir,
            "ZheGuang",
            &cfg,
            SystemThemeState::default(),
            Some((&pkg, &skin_dir)),
        )
        .expect("compile gif skin");

        let panel_bytes = fs::read(out_dir.join("panel.png")).unwrap();
        assert!(panel_bytes.starts_with(&[0x89, b'P', b'N', b'G']));
        let panel_img = image::load_from_memory(&panel_bytes).unwrap().to_rgba8();
        assert_eq!(panel_img.dimensions(), (120, 80));
        // Must be frame 0 (red), not animated
        assert!(panel_img.get_pixel(16, 16)[0] > 200);

        assert!(out_dir.join("overlay.png").is_file());
        let conf = fs::read_to_string(out_dir.join("theme.conf")).unwrap();
        assert!(conf.contains("Overlay=overlay.png"));
        assert!(conf.contains("Gravity=Top Right"));
        assert!(conf.contains("EnableBlur=False"));

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn sogou_horizontal_nineslice_preserves_margins_disables_blur_and_separates_preedit() {
        let root = unique_tmp_dir("sogou_h1");
        let skin_dir = root.join("skin");
        let out_dir = root.join("out");
        fs::create_dir_all(&skin_dir).unwrap();

        // 414x217 shaped card with anti-aliased semi-transparent top edge pixels (must NOT trigger blur)
        let mut img = RgbaImage::from_pixel(414, 217, Rgba([245u8, 240, 255, 255]));
        for x in 0..414 {
            img.put_pixel(x, 0, Rgba([245u8, 240, 255, 128]));
        }
        img.save(skin_dir.join("skin1.png")).unwrap();

        let mut pkg = SkinPackage::default();
        pkg.display.font_size = 15;
        pkg.display.font_ch = "微软雅黑".to_string();
        pkg.display.pinyin_color = "#FF400080".to_string();
        pkg.display.candidate_color = "#FFFFFFFF".to_string();
        pkg.display.first_candidate_color = "#FF400080".to_string();
        pkg.display.number_color = "#FFFFFFFF".to_string();
        pkg.display.first_number_color = "#FF400080".to_string();
        pkg.display.highlight_bg_color = String::new();
        pkg.display.background_color = String::new();
        pkg.display.border_color = String::new();
        pkg.display.highlight_first_pill = false;
        pkg.display.candidate_gap = 14;
        pkg.horizontal_combined.image = "skin1.png".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::NineSlice;
        pkg.horizontal_combined.horizontal_slice.start = 147;
        pkg.horizontal_combined.horizontal_slice.end = 244;
        pkg.horizontal_combined.vertical_slice.start = 3;
        pkg.horizontal_combined.vertical_slice.end = 11;
        pkg.horizontal_combined.pinyin_margin = MarginBox {
            top: 128,
            bottom: 3,
            left: 75,
            right: 180,
        };
        pkg.horizontal_combined.candidate_margin = MarginBox {
            top: 16,
            bottom: 3,
            left: 73,
            right: 180,
        };

        let cfg = SkinConfig {
            orientation: "horizontal".to_string(),
            ..SkinConfig::default()
        };
        compile_theme_variant_to_dir(
            &out_dir,
            "ZheGuang",
            &cfg,
            SystemThemeState::default(),
            Some((&pkg, &skin_dir)),
        )
        .expect("compile sogou h1");

        let conf = fs::read_to_string(out_dir.join("theme.conf")).unwrap();
        let secs = parse_ini_sections(&conf);
        let ip = &secs["InputPanel"];
        assert_eq!(ip.get("EnableBlur").map(String::as_str), Some("False"));
        assert!(!ip.contains_key("BlurMask"));
        assert_eq!(ip.get("HighlightColor").map(String::as_str), Some("#400080"));
        assert_eq!(
            ip.get("HighlightBackgroundColor").map(String::as_str),
            Some("#00000000")
        );
        assert_eq!(ip.get("NormalColor").map(String::as_str), Some("#ffffff"));
        assert_eq!(ip.get("LabelTextSizeFactor").map(String::as_str), Some("100"));

        let panel_img = image::open(out_dir.join("panel.png")).unwrap().to_rgba8();
        assert!(
            panel_img.height() < 200 && panel_img.width() < 380,
            "expected smart-scaled compact panel < 380x200, got {}x{}",
            panel_img.width(),
            panel_img.height()
        );
        let art_scale = panel_img.height() as f32 / 217.0;

        let (cl, cr, ct, cb) = section_margin(&secs, "InputPanel/ContentMargin");
        let (tl, tr, tt, tb) = section_margin(&secs, "InputPanel/TextMargin");
        let (_bl, _br, bt, _bb) = section_margin(&secs, "InputPanel/Background/Margin");
        assert!(
            (cl + tl - (75.0 * art_scale).round() as i32).abs() <= 1,
            "cl={cl} tl={tl} art_scale={art_scale}"
        );
        assert!(
            (cr + tr - (180.0 * art_scale).round() as i32).abs() <= 1,
            "cr={cr} tr={tr} art_scale={art_scale}"
        );
        let (py_hi, cand_hi) = measure_pango_row_heights("Sans", 17.0);
        let (py_hi, cand_hi) = (py_hi.round() as i32, cand_hi.round() as i32);
        assert!(tt + tb > 0, "tt={tt} tb={tb}");
        assert_eq!(ct + tt + py_hi + tb + tt + cand_hi + tb + cb, panel_img.height() as i32);
        assert!(
            bt >= (140.0 * art_scale) as i32,
            "expected scaled top 9-slice margin >= {}, got {bt}",
            (140.0 * art_scale) as i32
        );

        let hi_svg = fs::read_to_string(out_dir.join("highlight.svg")).unwrap();
        assert!(hi_svg.contains("fill=\"none\""));

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn compiles_real_sogou_ssf_if_present() {
        let sample = Path::new("/home/7yunluo/Downloads/战双帕弥什 · 21号.ssf");
        if !sample.is_file() {
            return;
        }
        let root = unique_tmp_dir("real_ssf");
        let skins_dir = root.join("skins");
        let out_dir = root.join("out");
        let out_26 = root.join("out_26");
        let out_26_125 = root.join("out_26_125");
        let installed = crate::ssf::import_ssf_file(sample, &skins_dir).expect("import ssf");

        let cfg = SkinConfig {
            orientation: "horizontal".to_string(),
            ..SkinConfig::default()
        };
        let compiled_px = compile_theme_variant_inner(
            &out_dir,
            "ZheGuang",
            &cfg,
            SystemThemeState::default(),
            Some((&installed.package, &installed.dir)),
        )
        .expect("compile real ssf");
        assert!(
            (16.0..=18.5).contains(&compiled_px),
            "expected smart auto font 16..18.5px, got {compiled_px}"
        );

        let img_def = image::open(out_dir.join("panel.png")).unwrap().to_rgba8();
        assert!(
            img_def.width() <= 355 && img_def.height() <= 185,
            "expected compact smart-scaled panel <=355x185, got {}x{}",
            img_def.width(),
            img_def.height()
        );
        let art_scale = img_def.height() as f32 / 217.0;

        let conf = fs::read_to_string(out_dir.join("theme.conf")).unwrap();
        let secs = parse_ini_sections(&conf);
        let ip = &secs["InputPanel"];
        assert_eq!(ip.get("EnableBlur").map(String::as_str), Some("False"));
        assert!(!ip.contains_key("BlurMask"));
        assert_eq!(ip.get("HighlightColor").map(String::as_str), Some("#400080"));
        assert_eq!(ip.get("NormalColor").map(String::as_str), Some("#ffffff"));
        assert_eq!(ip.get("LabelTextSizeFactor").map(String::as_str), Some("100"));

        let (cl, cr, ct, cb) = section_margin(&secs, "InputPanel/ContentMargin");
        let (tl, tr, tt, tb) = section_margin(&secs, "InputPanel/TextMargin");
        assert!((cl + tl - (75.0 * art_scale).round() as i32).abs() <= 1);
        assert!((cr + tr - (180.0 * art_scale).round() as i32).abs() <= 1);
        assert!(tt + tb > 0);
        let (py_hi, cand_hi) = measure_pango_row_heights(
            &resolved_fcitx_font_family(&cfg, Some(&installed.package)),
            compiled_px,
        );
        let (py_hi, cand_hi) = (py_hi.round() as i32, cand_hi.round() as i32);
        assert_eq!(
            ct + tt + py_hi + tb + tt + cand_hi + tb + cb,
            img_def.height() as i32
        );

        let hi_svg = fs::read_to_string(out_dir.join("highlight.svg")).unwrap();
        assert!(hi_svg.contains("fill=\"none\""));

        // Explicit 26px override keeps Windows-aligned growth and scales proportionally at 125%.
        let mut cfg26 = cfg.clone();
        cfg26.font_size = 26;
        compile_theme_variant_to_dir(
            &out_26,
            "ZheGuang",
            &cfg26,
            SystemThemeState::default(),
            Some((&installed.package, &installed.dir)),
        )
        .expect("compile real ssf 26px");
        let img26 = image::open(out_26.join("panel.png")).unwrap().to_rgba8();
        assert!(
            img26.width() <= 545 && img26.height() <= 290,
            "expected Windows-aligned bounds <=545x290, got {}x{}",
            img26.width(),
            img26.height()
        );

        let mut cfg26_125 = cfg26.clone();
        cfg26_125.scale_pct = 125;
        compile_theme_variant_to_dir(
            &out_26_125,
            "ZheGuang",
            &cfg26_125,
            SystemThemeState::default(),
            Some((&installed.package, &installed.dir)),
        )
        .expect("compile real ssf 26px 125%");
        let img26_125 = image::open(out_26_125.join("panel.png")).unwrap().to_rgba8();
        let ratio = img26_125.height() as f32 / img26.height() as f32;
        assert!(
            (ratio - 1.25).abs() < 0.04,
            "expected ~1.25x scaling from {}x{} -> got {}x{}",
            img26.width(),
            img26.height(),
            img26_125.width(),
            img26_125.height()
        );

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn smart_skin_fit_balances_all_real_ssf_skins_if_present() {
        let samples = [
            "/home/7yunluo/Downloads/战双帕弥什 · 21号.ssf",
            "/home/7yunluo/Downloads/滚滚呆萌咩.ssf",
            "/home/7yunluo/Downloads/踩奶喵喵.ssf",
            "/home/7yunluo/Projects/输入法艾玛.ssf",
        ];
        let root = unique_tmp_dir("smart_all_ssf");
        let skins_dir = root.join("skins");
        let cfg = SkinConfig {
            orientation: "horizontal".to_string(),
            ..SkinConfig::default()
        };
        for (idx, path_str) in samples.iter().enumerate() {
            let p = Path::new(path_str);
            if !p.is_file() {
                continue;
            }
            let installed = crate::ssf::import_ssf_file(p, &skins_dir).expect("import ssf");
            let out_dir = root.join(format!("out_{idx}"));
            let px = compile_theme_variant_inner(
                &out_dir,
                "ZheGuang",
                &cfg,
                SystemThemeState::default(),
                Some((&installed.package, &installed.dir)),
            )
            .expect("compile ssf");
            assert!(
                (15.5..=18.5).contains(&px),
                "{path_str}: expected smart font 15.5..18.5px, got {px}"
            );
            let panel = image::open(out_dir.join("panel.png")).unwrap().to_rgba8();
            assert!(
                panel.height() <= 185,
                "{path_str}: expected compact height <=185, got {}x{}",
                panel.width(),
                panel.height()
            );
            let conf = fs::read_to_string(out_dir.join("theme.conf")).unwrap();
            let secs = parse_ini_sections(&conf);
            let (_cl, _cr, ct, cb) = section_margin(&secs, "InputPanel/ContentMargin");
            let (_tl, _tr, tt, tb) = section_margin(&secs, "InputPanel/TextMargin");
            assert!(tt + tb > 0, "{path_str}: row_gap <= 0");
            let (py_hi, cand_hi) = measure_pango_row_heights(
                &resolved_fcitx_font_family(&cfg, Some(&installed.package)),
                px,
            );
            let (py_hi, cand_hi) = (py_hi.round() as i32, cand_hi.round() as i32);
            assert_eq!(
                ct + tt + py_hi + tb + tt + cand_hi + tb + cb,
                panel.height() as i32,
                "{path_str}: Yoga vertical equation mismatch"
            );
            let (_bl, _br, bt, bb) = section_margin(&secs, "InputPanel/Background/Margin");
            assert!(
                ct + tt + py_hi + tb + tt + cand_hi + tb + cb >= bt + bb,
                "{path_str}: total height < bg_margin top+bottom ({bt}+{bb})"
            );
        }
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn top_right_overlay_reserves_right_clearance_and_negates_offset() {
        let root = unique_tmp_dir("overlay_res");
        let skin_dir = root.join("skin");
        let out_dir = root.join("out");
        fs::create_dir_all(&skin_dir).unwrap();

        RgbaImage::from_pixel(350, 150, Rgba([240u8, 240, 240, 255]))
            .save(skin_dir.join("skin1.png"))
            .unwrap();
        RgbaImage::from_pixel(146, 150, Rgba([200u8, 100, 100, 255]))
            .save(skin_dir.join("sticker.png"))
            .unwrap();

        let mut pkg = SkinPackage::default();
        pkg.display.font_size = 18;
        pkg.display.highlight_first_pill = false;
        pkg.horizontal_combined.image = "skin1.png".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::NineSlice;
        pkg.horizontal_combined.horizontal_slice.start = 157;
        pkg.horizontal_combined.horizontal_slice.end = 169;
        pkg.horizontal_combined.pinyin_margin = MarginBox {
            top: 62,
            bottom: 4,
            left: 32,
            right: 20,
        };
        pkg.horizontal_combined.candidate_margin = MarginBox {
            top: 0,
            bottom: 3,
            left: 32,
            right: 20,
        };
        pkg.horizontal_combined.overlays.push(OverlaySpec {
            image: "sticker.png".to_string(),
            anchor: "top_right".to_string(),
            offset_x: 4,
            offset_y: 0,
            above_text: true,
        });

        let cfg = SkinConfig {
            orientation: "horizontal".to_string(),
            ..SkinConfig::default()
        };
        compile_theme_variant_to_dir(
            &out_dir,
            "ZheGuang",
            &cfg,
            SystemThemeState::default(),
            Some((&pkg, &skin_dir)),
        )
        .expect("compile overlay skin");

        let panel_img = image::open(out_dir.join("panel.png")).unwrap().to_rgba8();
        let art_scale = panel_img.height() as f32 / 150.0;
        let conf = fs::read_to_string(out_dir.join("theme.conf")).unwrap();
        let secs = parse_ini_sections(&conf);
        let (_cl, cr, _ct, _cb) = section_margin(&secs, "InputPanel/ContentMargin");
        let (_tl, tr, _tt, _tb) = section_margin(&secs, "InputPanel/TextMargin");
        assert!(
            cr + tr >= (166.0 * art_scale).round() as i32 - 1,
            "cr={cr} tr={tr} art_scale={art_scale}"
        );
        let ox: i32 = secs["InputPanel/Background"]
            .get("OverlayOffsetX")
            .unwrap()
            .parse()
            .unwrap();
        assert!(ox < 0, "expected negated OverlayOffsetX, got {ox}");

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn backup_and_restore_preserves_unrelated_classicui_keys() {
        let root = unique_tmp_dir("backup");
        let classicui = root.join("classicui.conf");
        let backup = root.join("backup.conf");
        let initial = "# Header comment\nWheelForPaging=True\nFont=\"JetBrainsMono 14\"\nTheme=Matugen\nDarkTheme=Matugen\nUseDarkTheme=False\nUseAccentColor=True\n";
        fs::write(&classicui, initial).unwrap();

        ensure_backup_at(&classicui, &backup);
        assert!(backup.is_file());

        let mut updates = BTreeMap::new();
        updates.insert("Theme".to_string(), LIGHT_THEME_NAME.to_string());
        updates.insert("DarkTheme".to_string(), DARK_THEME_NAME.to_string());
        updates.insert("UseDarkTheme".to_string(), "True".to_string());
        updates.insert("UseAccentColor".to_string(), "False".to_string());
        let patched = patch_ini_content(initial, &updates);
        fs::write(&classicui, patched).unwrap();

        let restored = restore_backup_at(&classicui, &backup).unwrap();
        assert_eq!(restored, "Matugen");
        let final_content = fs::read_to_string(&classicui).unwrap();
        let parsed = parse_ini_kv(&final_content);
        assert_eq!(parsed.get("Theme").map(String::as_str), Some("Matugen"));
        assert_eq!(parsed.get("DarkTheme").map(String::as_str), Some("Matugen"));
        assert_eq!(parsed.get("WheelForPaging").map(String::as_str), Some("True"));
        assert_eq!(parsed.get("Font").map(String::as_str), Some("JetBrainsMono 14"));
        assert!(!backup.exists());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn vertical_nineslice_uses_skin2_vertical_slice_without_stretching_art() {
        assert!(is_zheguang_theme_name(VERTICAL_THEME_NAME));
        let samples = [
            "/home/7yunluo/Downloads/战双帕弥什 · 21号.ssf",
            "/home/7yunluo/Projects/输入法艾玛.ssf",
        ];
        let root = unique_tmp_dir("vertical_v1");
        let skins_dir = root.join("skins");
        let cfg = SkinConfig {
            orientation: "vertical".to_string(),
            ..SkinConfig::default()
        };
        for (idx, path_str) in samples.iter().enumerate() {
            let p = Path::new(path_str);
            if !p.is_file() {
                continue;
            }
            let installed = crate::ssf::import_ssf_file(p, &skins_dir).expect("import ssf");
            let out_dir = root.join(format!("out_{idx}"));
            let px = compile_theme_variant_inner(
                &out_dir,
                "ZheGuang Vertical",
                &cfg,
                SystemThemeState::default(),
                Some((&installed.package, &installed.dir)),
            )
            .expect("compile vertical ssf");
            assert!((15.5..=18.5).contains(&px), "{path_str}: vertical font={px}");
            let panel = image::open(out_dir.join("panel.png")).unwrap().to_rgba8();
            let conf = fs::read_to_string(out_dir.join("theme.conf")).unwrap();
            let secs = parse_ini_sections(&conf);
            assert_eq!(
                secs["InputPanel"]
                    .get("FullWidthHighlight")
                    .map(String::as_str),
                Some("True")
            );
            let (_bl, _br, bt, bb) = section_margin(&secs, "InputPanel/Background/Margin");
            assert!(
                bt + bb < panel.height() as i32,
                "{path_str}: bt={bt} bb={bb} >= h={}",
                panel.height()
            );
            assert!(
                bt > 30 || bb > 50,
                "{path_str}: expected vertical_slice cap preserved (bt={bt}, bb={bb})"
            );
            let min_em: i32 = conf
                .lines()
                .find(|l| l.starts_with("# ZheGuangMinContentEm="))
                .expect("expected vertical # ZheGuangMinContentEm")
                .trim_start_matches("# ZheGuangMinContentEm=")
                .parse()
                .unwrap();
            let min_rows: i32 = conf
                .lines()
                .find(|l| l.starts_with("# ZheGuangMinRows="))
                .expect("expected vertical # ZheGuangMinRows")
                .trim_start_matches("# ZheGuangMinRows=")
                .parse()
                .unwrap();
            assert!(min_em >= 3, "{path_str}: min_em={min_em}");
            assert!(min_rows >= 3, "{path_str}: min_rows={min_rows}");
        }
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn scale_pct_uniformly_scales_theme_and_aligns_font_metrics() {
        let root = unique_tmp_dir("scale_pct");
        let m3_100 = root.join("m3_100");
        let m3_125 = root.join("m3_125");
        let skin_dir = root.join("skin");
        let ns_26_100 = root.join("ns_26_100");
        let ns_26_125 = root.join("ns_26_125");
        fs::create_dir_all(&skin_dir).unwrap();

        let cfg100 = SkinConfig {
            preset: "sakura".to_string(),
            orientation: "horizontal".to_string(),
            scale_pct: 100,
            ..SkinConfig::default()
        };
        let cfg125 = SkinConfig {
            scale_pct: 125,
            ..cfg100.clone()
        };
        compile_theme_variant_to_dir(
            &m3_100,
            "ZheGuang",
            &cfg100,
            SystemThemeState::default(),
            None,
        )
        .unwrap();
        compile_theme_variant_to_dir(
            &m3_125,
            "ZheGuang",
            &cfg125,
            SystemThemeState::default(),
            None,
        )
        .unwrap();
        let secs100 = parse_ini_sections(&fs::read_to_string(m3_100.join("theme.conf")).unwrap());
        let secs125 = parse_ini_sections(&fs::read_to_string(m3_125.join("theme.conf")).unwrap());
        let (cl100, _, _, _) = section_margin(&secs100, "InputPanel/ContentMargin");
        let (cl125, _, _, _) = section_margin(&secs125, "InputPanel/ContentMargin");
        let (tl100, _, _, _) = section_margin(&secs100, "InputPanel/TextMargin");
        let (tl125, _, _, _) = section_margin(&secs125, "InputPanel/TextMargin");
        assert!(cl125 + tl125 > cl100 + tl100);
        let arrow125 = fs::read_to_string(m3_125.join("arrow.svg")).unwrap();
        assert!(arrow125.contains("width=\"20\""), "{arrow125}");

        // Synthetic NineSlice 414x217 frame: test 26px at 100% and 125%
        RgbaImage::from_pixel(414, 217, Rgba([245u8, 240, 255, 255]))
            .save(skin_dir.join("bg.png"))
            .unwrap();
        let mut pkg = SkinPackage::default();
        pkg.display.font_size = 26;
        pkg.display.highlight_first_pill = false;
        pkg.horizontal_combined.image = "bg.png".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::NineSlice;
        pkg.horizontal_combined.horizontal_slice.start = 147;
        pkg.horizontal_combined.horizontal_slice.end = 244;
        pkg.horizontal_combined.pinyin_margin = MarginBox {
            top: 128,
            bottom: 3,
            left: 75,
            right: 180,
        };
        pkg.horizontal_combined.candidate_margin = MarginBox {
            top: 16,
            bottom: 3,
            left: 73,
            right: 180,
        };

        let sk100 = SkinConfig {
            orientation: "horizontal".to_string(),
            font_size: 26,
            scale_pct: 100,
            ..SkinConfig::default()
        };
        let sk125 = SkinConfig {
            scale_pct: 125,
            ..sk100.clone()
        };
        compile_theme_variant_to_dir(
            &ns_26_100,
            "ZheGuang",
            &sk100,
            SystemThemeState::default(),
            Some((&pkg, &skin_dir)),
        )
        .unwrap();
        compile_theme_variant_to_dir(
            &ns_26_125,
            "ZheGuang",
            &sk125,
            SystemThemeState::default(),
            Some((&pkg, &skin_dir)),
        )
        .unwrap();

        let img100 = image::open(ns_26_100.join("panel.png")).unwrap().to_rgba8();
        let img125 = image::open(ns_26_125.join("panel.png")).unwrap().to_rgba8();
        assert!(
            img100.height() <= 235,
            "expected compact/Windows-aligned height <=235, got {}",
            img100.height()
        );
        let ratio_h = img125.height() as f32 / img100.height() as f32;
        assert!(
            (ratio_h - 1.25).abs() < 0.04,
            "expected ~1.25x scaling ratio, got {ratio_h} ({} vs {})",
            img125.height(),
            img100.height()
        );

        let ns_secs = parse_ini_sections(&fs::read_to_string(ns_26_100.join("theme.conf")).unwrap());
        let (_cl, _cr, ct, cb) = section_margin(&ns_secs, "InputPanel/ContentMargin");
        let (_tl, _tr, tt, tb) = section_margin(&ns_secs, "InputPanel/TextMargin");
        let (py_hi, cand_hi) = measure_pango_row_heights("Sans", 26.0);
        let (py_hi, cand_hi) = (py_hi.round() as i32, cand_hi.round() as i32);
        assert_eq!(
            ct + tt + py_hi + tb + tt + cand_hi + tb + cb,
            img100.height() as i32
        );

        let ns_26_50 = root.join("ns_26_50");
        let sk50 = SkinConfig {
            scale_pct: 50,
            ..sk100.clone()
        };
        let eff_50 = compile_theme_variant_inner(
            &ns_26_50,
            "ZheGuang",
            &sk50,
            SystemThemeState::default(),
            Some((&pkg, &skin_dir)),
        )
        .unwrap();
        let img50 = image::open(ns_26_50.join("panel.png")).unwrap().to_rgba8();
        let ratio_50 = img50.height() as f32 / img100.height() as f32;
        #[cfg(target_os = "linux")]
        let tol_50 = 0.04;
        #[cfg(not(target_os = "linux"))]
        let tol_50 = 0.06;
        assert!(
            (ratio_50 - 0.50).abs() < tol_50,
            "expected ~0.50x scaling ratio, got {ratio_50} ({} vs {})",
            img50.height(),
            img100.height()
        );
        let secs50 = parse_ini_sections(&fs::read_to_string(ns_26_50.join("theme.conf")).unwrap());
        let (_cl50, _cr50, ct50, cb50) = section_margin(&secs50, "InputPanel/ContentMargin");
        let (_tl50, _tr50, tt50, tb50) = section_margin(&secs50, "InputPanel/TextMargin");
        let (py50, cand50) = measure_pango_row_heights("Sans", eff_50);
        assert_eq!(
            ct50 + tt50 + py50.round() as i32 + tb50 + tt50 + cand50.round() as i32 + tb50 + cb50,
            img50.height() as i32
        );

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn build_fcitx_font_string_uses_sans_default_and_respects_overrides() {
        let cfg = SkinConfig::default();
        assert_eq!(build_fcitx_font_string(&cfg, None, 17.0), "Sans 12.75");

        let mut custom = SkinConfig::default();
        custom.font_ch = "Noto Sans CJK SC".to_string();
        custom.font_size = 20;
        assert_eq!(
            build_fcitx_font_string(&custom, None, 17.0),
            "Noto Sans CJK SC 15"
        );

        let mut pkg = SkinPackage::default();
        pkg.display.font_ch = "LXGW WenKai".to_string();
        pkg.display.font_size = 18;
        assert_eq!(
            build_fcitx_font_string(&cfg, Some(&pkg), 17.0),
            "LXGW WenKai 13.5"
        );

        let mut win_pkg = SkinPackage::default();
        win_pkg.display.font_ch = "微软雅黑".to_string();
        win_pkg.display.font_size = 15;
        assert_eq!(
            build_fcitx_font_string(&cfg, Some(&win_pkg), 17.0),
            "Sans 11.25"
        );

        let mut win26 = SkinConfig::default();
        win26.font_size = 26;
        assert_eq!(
            build_fcitx_font_string(&win26, Some(&win_pkg), 17.0),
            "Sans 19.5"
        );
        win26.scale_pct = 125;
        assert_eq!(
            build_fcitx_font_string(&win26, Some(&win_pkg), 17.0),
            "Sans 24.38"
        );
    }

    #[test]
    fn horizontal_nineslice_emits_min_content_em_and_toast_uses_builtin_m3() {
        assert!(is_zheguang_theme_name(TOAST_THEME_NAME));
        assert!(is_zheguang_theme_name(VERTICAL_THEME_NAME));

        let root = unique_tmp_dir("min_em_toast");
        let skin_dir = root.join("skin");
        let ns_dir = root.join("ns");
        let toast_light = root.join("toast_light");
        let toast_dark = root.join("toast_dark");
        fs::create_dir_all(&skin_dir).unwrap();

        // Wide left+right 9-slice caps (e.g. 122 + 202 = 324) must emit ZheGuangMinContentEm >= 4.
        RgbaImage::from_pixel(440, 210, Rgba([245u8, 240, 255, 255]))
            .save(skin_dir.join("bg.png"))
            .unwrap();
        let mut pkg = SkinPackage::default();
        pkg.display.font_size = 17;
        pkg.display.highlight_first_pill = false;
        pkg.horizontal_combined.image = "bg.png".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::NineSlice;
        pkg.horizontal_combined.horizontal_slice.start = 122;
        pkg.horizontal_combined.horizontal_slice.end = 202;
        pkg.horizontal_combined.pinyin_margin = MarginBox {
            top: 120,
            bottom: 4,
            left: 24,
            right: 24,
        };
        pkg.horizontal_combined.candidate_margin = MarginBox {
            top: 8,
            bottom: 8,
            left: 24,
            right: 24,
        };

        let cfg = SkinConfig {
            orientation: "horizontal".to_string(),
            font_size: 17,
            ..SkinConfig::default()
        };
        let eff_px = compile_theme_variant_inner(
            &ns_dir,
            "ZheGuang",
            &cfg,
            SystemThemeState::default(),
            Some((&pkg, &skin_dir)),
        )
        .unwrap();
        let ns_conf = fs::read_to_string(ns_dir.join("theme.conf")).unwrap();
        let min_em_line = ns_conf
            .lines()
            .find(|l| l.starts_with("# ZheGuangMinContentEm="))
            .expect("expected # ZheGuangMinContentEm header");
        let min_em: i32 = min_em_line
            .trim_start_matches("# ZheGuangMinContentEm=")
            .parse()
            .unwrap();
        assert!(min_em >= 4, "expected min_em >= 4, got {min_em}");
        let secs = parse_ini_sections(&ns_conf);
        let (bl, br, _, _) = section_margin(&secs, "InputPanel/Background/Margin");
        let (cl, cr, _, _) = section_margin(&secs, "InputPanel/ContentMargin");
        let (tl, tr, _, _) = section_margin(&secs, "InputPanel/TextMargin");
        assert!(
            (min_em as f32 * eff_px) + (cl + cr + tl + tr) as f32 >= (bl + br) as f32,
            "min_em={min_em} eff_px={eff_px} cl={cl} cr={cr} tl={tl} tr={tr} bl={bl} br={br}"
        );

        let real_path = Path::new("/home/7yunluo/Downloads/战双帕弥什 · 21号.ssf");
        if real_path.is_file() {
            let skins_dir = root.join("real_skins");
            let installed = crate::ssf::import_ssf_file(real_path, &skins_dir).unwrap();
            let real_out = root.join("real_out");
            let mut real_cfg = SkinConfig::default();
            real_cfg.orientation = "horizontal".to_string();
            compile_theme_variant_inner(
                &real_out,
                "ZheGuang",
                &real_cfg,
                SystemThemeState::default(),
                Some((&installed.package, &installed.dir)),
            )
            .unwrap();
            let real_conf = fs::read_to_string(real_out.join("theme.conf")).unwrap();
            let real_em: i32 = real_conf
                .lines()
                .find(|l| l.starts_with("# ZheGuangMinContentEm="))
                .expect("expected # ZheGuangMinContentEm on 21hao")
                .trim_start_matches("# ZheGuangMinContentEm=")
                .parse()
                .unwrap();
            assert!(real_em >= 4, "21hao min_em={real_em}");
        }

        // Toast theme uses built-in M3 vector panel.svg and omits ZheGuangMinContentEm.
        let mut toast_cfg = SkinConfig::default();
        toast_cfg.preset = "sakura".to_string();
        compile_theme_variant_inner(
            &toast_light,
            "ZheGuang Toast",
            &toast_cfg,
            SystemThemeState {
                dark: false,
                ..SystemThemeState::default()
            },
            None,
        )
        .unwrap();
        compile_theme_variant_inner(
            &toast_dark,
            "ZheGuang Toast",
            &toast_cfg,
            SystemThemeState {
                dark: true,
                ..SystemThemeState::default()
            },
            None,
        )
        .unwrap();
        let tl_conf = fs::read_to_string(toast_light.join("theme.conf")).unwrap();
        let td_conf = fs::read_to_string(toast_dark.join("theme.conf")).unwrap();
        assert!(!tl_conf.contains("ZheGuangMinContentEm="));
        assert!(toast_light.join("panel.svg").is_file());
        assert!(toast_dark.join("panel.svg").is_file());
        let tl_secs = parse_ini_sections(&tl_conf);
        let td_secs = parse_ini_sections(&td_conf);
        assert_ne!(
            tl_secs["InputPanel"].get("NormalColor"),
            td_secs["InputPanel"].get("NormalColor")
        );

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn changing_font_size_keeps_panel_art_scale_constant() {
        let root = unique_tmp_dir("font_decouple");
        let skin_dir = root.join("synth_skin");
        fs::create_dir_all(&skin_dir).unwrap();

        RgbaImage::from_pixel(414, 217, Rgba([245u8, 240, 255, 255]))
            .save(skin_dir.join("bg.png"))
            .unwrap();
        let mut pkg = SkinPackage::default();
        pkg.display.font_size = 15;
        pkg.display.highlight_first_pill = false;
        pkg.horizontal_combined.image = "bg.png".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::NineSlice;
        pkg.horizontal_combined.horizontal_slice.start = 120;
        pkg.horizontal_combined.horizontal_slice.end = 240;
        pkg.horizontal_combined.pinyin_margin = MarginBox {
            top: 120,
            bottom: 4,
            left: 40,
            right: 40,
        };
        pkg.horizontal_combined.candidate_margin = MarginBox {
            top: 12,
            bottom: 6,
            left: 40,
            right: 40,
        };

        let mut synth_dims = Vec::new();
        for fs_val in [12, 16, 20] {
            let out_dir = root.join(format!("synth_{fs_val}"));
            let cfg = SkinConfig {
                orientation: "horizontal".to_string(),
                font_size: fs_val,
                ..SkinConfig::default()
            };
            compile_theme_variant_to_dir(
                &out_dir,
                "ZheGuang",
                &cfg,
                SystemThemeState::default(),
                Some((&pkg, &skin_dir)),
            )
            .unwrap();
            let im = image::open(out_dir.join("panel.png")).unwrap().to_rgba8();
            synth_dims.push(im.dimensions());
        }
        assert_eq!(synth_dims[0], synth_dims[1]);
        assert_eq!(synth_dims[1], synth_dims[2]);

        let real_cases: [(&str, &[i32]); 2] = [
            ("/home/7yunluo/Downloads/战双帕弥什 · 21号.ssf", &[14, 17, 20]),
            ("/home/7yunluo/Projects/输入法艾玛.ssf", &[14, 18, 24]),
        ];
        let real_skins = root.join("real_skins");
        for (idx, (path_str, sizes)) in real_cases.iter().enumerate() {
            let p = Path::new(path_str);
            if !p.is_file() {
                continue;
            }
            let installed = crate::ssf::import_ssf_file(p, &real_skins).unwrap();
            let mut dims = Vec::new();
            let mut prev_font_pt = 0.0f32;
            for &fs_val in *sizes {
                let out_dir = root.join(format!("real_{idx}_{fs_val}"));
                let cfg = SkinConfig {
                    orientation: "horizontal".to_string(),
                    font_size: fs_val,
                    ..SkinConfig::default()
                };
                let eff_px = compile_theme_variant_inner(
                    &out_dir,
                    "ZheGuang",
                    &cfg,
                    SystemThemeState::default(),
                    Some((&installed.package, &installed.dir)),
                )
                .unwrap();
                assert!(eff_px > prev_font_pt);
                prev_font_pt = eff_px;
                let panel = image::open(out_dir.join("panel.png")).unwrap().to_rgba8();
                dims.push(panel.dimensions());
                let conf = fs::read_to_string(out_dir.join("theme.conf")).unwrap();
                let secs = parse_ini_sections(&conf);
                let (_cl, _cr, ct, cb) = section_margin(&secs, "InputPanel/ContentMargin");
                let (_tl, _tr, tt, tb) = section_margin(&secs, "InputPanel/TextMargin");
                let (py_hi, cand_hi) = measure_pango_row_heights(
                    &resolved_fcitx_font_family(&cfg, Some(&installed.package)),
                    eff_px,
                );
                assert_eq!(
                    ct + tt + py_hi.round() as i32 + tb + tt + cand_hi.round() as i32 + tb + cb,
                    panel.height() as i32
                );
            }
            assert!(
                dims.windows(2).all(|w| w[0] == w[1]),
                "{path_str}: panel dimensions changed with font_size: {dims:?}"
            );
        }

        let _ = fs::remove_dir_all(&root);
    }
}
