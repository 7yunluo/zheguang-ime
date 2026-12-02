// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// 1:1 mirror of Windows Direct2D/DirectWrite candidate popup & floating status bar
// layout + offscreen renderer (`windows/server/d2d_popup_layout.cpp`,
// `d2d_popup_window.cpp`, `d2d_status_bar.cpp`) so the Appearance preview matches
// the real typing popup pixel-for-pixel.

#![allow(dead_code)]

use crate::skin_package::{
    compute_cover_image_draw_rect, detect_frame_inner_vertical_bounds, detect_opaque_bounds,
    load_animated_rgba_frames, parse_hex_argb, safe_asset_path, CombinedScheme, ImageFitMode,
    MarginBox, OverlaySpec, PageButtonSpec, SkinPackage, SliceAxis, SliceMode, SplitScheme,
};
use crate::skin_settings::SkinConfig;
use crate::skin_tokens::{pill_base, pill_color, pill_ink, with_alpha, SkinTokens};
use std::collections::HashMap;
use std::path::{Path, PathBuf};

const MIN_FLOAT_WIDTH_DP: f32 = 220.0;
const MIN_VERTICAL_WIDTH_DP: f32 = 176.0;
const MAX_VERTICAL_WIDTH_DP: f32 = 420.0;
const COMMENT_GAP_DP: f32 = 1.0;
const ELLIPSIS_UTF8: &str = "\u{2026}";

#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct RectF {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

impl RectF {
    pub fn new(left: f32, top: f32, right: f32, bottom: f32) -> Self {
        Self {
            left,
            top,
            right,
            bottom,
        }
    }
    pub fn width(self) -> f32 {
        self.right - self.left
    }
    pub fn height(self) -> f32 {
        self.bottom - self.top
    }
    pub fn empty(self) -> bool {
        self.right <= self.left || self.bottom <= self.top
    }
    pub fn shifted(self, dx: f32, dy: f32) -> Self {
        if self.empty() {
            self
        } else {
            Self {
                left: self.left + dx,
                top: self.top + dy,
                right: self.right + dx,
                bottom: self.bottom + dy,
            }
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum PopupFontRole {
    Preedit = 0,
    CandidateNormal = 1,
    CandidateBold = 2,
    Number = 3,
    Comment = 4,
    Control = 5,
}

pub trait TextMeasurer {
    fn measure_width(&self, utf8: &str, role: PopupFontRole) -> f32;
    fn measure_line_height(&self, _role: PopupFontRole) -> f32 {
        0.0
    }
}

#[derive(Debug, Clone, Copy, Default)]
pub struct ImageSize {
    pub width: i32,
    pub height: i32,
    pub opaque_left: i32,
    pub opaque_top: i32,
    pub opaque_right: i32,
    pub opaque_bottom: i32,
    pub frame_inner_top: i32,
    pub frame_inner_bottom: i32,
}

impl ImageSize {
    pub fn valid(&self) -> bool {
        self.width > 0 && self.height > 0
    }
    pub fn has_frame_inner(&self) -> bool {
        self.frame_inner_bottom > self.frame_inner_top
    }
}

#[derive(Debug, Clone)]
pub struct PreviewCandidate {
    pub text: String,
    pub comment: String,
}

#[derive(Debug, Clone)]
pub struct PreviewPopupState {
    pub preedit: String,
    pub candidates: Vec<PreviewCandidate>,
    pub has_prev_page: bool,
    pub has_next_page: bool,
    pub ascii_mode: bool,
}

pub struct PopupStyleContext<'a> {
    pub skin: &'a SkinTokens,
    pub config: &'a SkinConfig,
    pub package: Option<&'a SkinPackage>,
    pub image_sizes: &'a HashMap<String, ImageSize>,
}

#[derive(Debug, Clone)]
pub struct ImagePanelDraw {
    pub image: String,
    pub rect: RectF,
    pub h_slice: SliceAxis,
    pub v_slice: SliceAxis,
    pub src_width: i32,
    pub src_height: i32,
    pub art_scale: f32,
    pub fit_mode: ImageFitMode,
    pub image_scale: f32,
    pub image_offset_x: f32,
    pub image_offset_y: f32,
    pub image_opacity: f32,
    pub clip_radius_px: f32,
    pub fill_backdrop_argb: u32,
    pub border_argb: u32,
    pub border_width_px: f32,
}

#[derive(Debug, Clone, Default)]
pub struct SeparatorDraw {
    pub enabled: bool,
    pub image: String,
    pub rect: RectF,
    pub color_argb: u32,
}

#[derive(Debug, Clone)]
pub struct OverlayDraw {
    pub image: String,
    pub rect: RectF,
    pub above_text: bool,
}

#[derive(Debug, Clone, Default)]
pub struct SlotLayout {
    pub index: usize,
    pub bounds: RectF,
    pub pill_rect: RectF,
    pub number_rect: RectF,
    pub text_rect: RectF,
    pub comment_rect: RectF,
    pub number_label: String,
    pub text: String,
    pub comment: String,
    pub is_bold: bool,
    pub strong: bool,
    pub pill_radius_px: f32,
    pub pill_fill_argb: u32,
    pub num_argb: u32,
    pub text_argb: u32,
    pub comment_argb: u32,
    pub highlight_image: String,
    pub highlight_slice: MarginBox,
}

#[derive(Debug, Clone, Default)]
pub struct PopupLayout {
    pub dpi: u32,
    pub scale: f32,
    pub content_scale: f32,
    pub window_alpha: u8,
    pub vertical: bool,
    pub image_skinned: bool,

    pub width_px: i32,
    pub height_px: i32,
    pub board_radius_px: f32,
    pub border_width_px: f32,
    pub backdrop_argb: u32,
    pub border_argb: u32,
    pub text_shadow_argb: u32,

    pub image_panels: Vec<ImagePanelDraw>,
    pub separator: SeparatorDraw,
    pub overlays: Vec<OverlayDraw>,

    pub preedit_rect: RectF,
    pub fitted_preedit: String,
    pub preedit_argb: u32,

    pub candidates_clip_rect: RectF,
    pub slots: Vec<SlotLayout>,

    pub show_page_arrows: bool,
    pub show_lang_control: bool,
    pub prev_rect: RectF,
    pub next_rect: RectF,
    pub lang_rect: RectF,
    pub prev_image: String,
    pub next_image: String,
    pub control_radius_px: f32,
    pub lang_label: String,
    pub prev_argb: u32,
    pub next_argb: u32,
    pub lang_argb: u32,
    pub prev_pill_argb: u32,
    pub next_pill_argb: u32,
    pub lang_pill_argb: u32,
    pub has_prev_page: bool,
    pub has_next_page: bool,
}

pub fn format_candidate_number(one_based_index: usize, fmt: &str) -> String {
    if fmt == "none" {
        return String::new();
    }
    let mut num = one_based_index.to_string();
    if fmt == "dot" {
        num.push('.');
    } else if fmt == "comma" {
        num.push('、');
    }
    num
}

pub fn tail_fit_preedit(
    preedit_utf8: &str,
    max_width_px: f32,
    measurer: &dyn TextMeasurer,
) -> String {
    if preedit_utf8.is_empty() || max_width_px <= 0.0 {
        return String::new();
    }
    if measurer.measure_width(preedit_utf8, PopupFontRole::Preedit) <= max_width_px {
        return preedit_utf8.to_string();
    }
    let ellipsis_w = measurer.measure_width(ELLIPSIS_UTF8, PopupFontRole::Preedit);
    let room = max_width_px - ellipsis_w;
    if room <= 0.0 {
        return ELLIPSIS_UTF8.to_string();
    }
    let mut offsets: Vec<usize> = preedit_utf8.char_indices().map(|(i, _)| i).collect();
    offsets.push(preedit_utf8.len());
    let mut lo = 0usize;
    let mut hi = offsets.len() - 1;
    while lo < hi {
        let mid = lo + (hi - lo) / 2;
        if measurer.measure_width(&preedit_utf8[offsets[mid]..], PopupFontRole::Preedit) <= room {
            hi = mid;
        } else {
            lo = mid + 1;
        }
    }
    let mut out = String::from(ELLIPSIS_UTF8);
    out.push_str(&preedit_utf8[offsets[lo]..]);
    out
}

fn lookup_image_size(style: &PopupStyleContext<'_>, rel: &str) -> ImageSize {
    if rel.is_empty() {
        return ImageSize::default();
    }
    style.image_sizes.get(rel).copied().unwrap_or_default()
}

fn effective_cover_margin(
    m: MarginBox,
    def_top: i32,
    def_bot: i32,
    def_left: i32,
    def_right: i32,
) -> MarginBox {
    if m.top == 0 && m.bottom == 0 && m.left == 0 && m.right == 0 {
        MarginBox {
            top: def_top,
            bottom: def_bot,
            left: def_left,
            right: def_right,
        }
    } else {
        MarginBox {
            top: m.top.max(0),
            bottom: m.bottom.max(0),
            left: m.left.max(0),
            right: m.right.max(0),
        }
    }
}

fn compute_overlay_reserved_margins(
    specs: &[OverlaySpec],
    style: &PopupStyleContext<'_>,
    is_vertical: bool,
    s: f32,
) -> (f32, f32) {
    let mut max_right_w = 0.0f32;
    let mut max_bottom_h = 0.0f32;
    for ov in specs {
        let sz = lookup_image_size(style, &ov.image);
        if !sz.valid() {
            continue;
        }
        let w = sz.width as f32 * s;
        let h = sz.height as f32 * s;
        let is_right = matches!(
            ov.anchor.as_str(),
            "top_right" | "middle_right" | "bottom_right"
        );
        let is_bottom = matches!(
            ov.anchor.as_str(),
            "bottom_left" | "bottom_center" | "bottom_right"
        );
        if !is_vertical {
            if is_right {
                max_right_w = max_right_w.max(w);
            }
        } else {
            if matches!(ov.anchor.as_str(), "top_right" | "middle_right") {
                max_right_w = max_right_w.max(w);
            }
            if is_bottom {
                max_bottom_h = max_bottom_h.max(h);
            }
        }
    }
    (max_right_w, max_bottom_h)
}

fn append_overlays(
    out: &mut Vec<OverlayDraw>,
    specs: &[OverlaySpec],
    style: &PopupStyleContext<'_>,
    panel_left: f32,
    panel_top: f32,
    panel_w: f32,
    panel_h: f32,
    s: f32,
) {
    for ov in specs {
        let sz = lookup_image_size(style, &ov.image);
        if !sz.valid() {
            continue;
        }
        let w = sz.width as f32 * s;
        let h = sz.height as f32 * s;
        let ox = ov.offset_x as f32 * s;
        let oy = ov.offset_y as f32 * s;
        let (x, y) = match ov.anchor.as_str() {
            "top_right" => (panel_left + panel_w - w + ox, panel_top + oy),
            "top_center" => (panel_left + (panel_w - w) * 0.5 + ox, panel_top + oy),
            "middle_left" => (panel_left + ox, panel_top + (panel_h - h) * 0.5 + oy),
            "middle_center" => (
                panel_left + (panel_w - w) * 0.5 + ox,
                panel_top + (panel_h - h) * 0.5 + oy,
            ),
            "middle_right" => (
                panel_left + panel_w - w + ox,
                panel_top + (panel_h - h) * 0.5 + oy,
            ),
            "bottom_left" => (panel_left + ox, panel_top + panel_h - h + oy),
            "bottom_center" => (
                panel_left + (panel_w - w) * 0.5 + ox,
                panel_top + panel_h - h + oy,
            ),
            "bottom_right" => (
                panel_left + panel_w - w + ox,
                panel_top + panel_h - h + oy,
            ),
            _ => (panel_left + ox, panel_top + oy),
        };
        out.push(OverlayDraw {
            image: ov.image.clone(),
            rect: RectF::new(x, y, x + w, y + h),
            above_text: ov.above_text,
        });
    }
}

pub(crate) struct HorizontalFrameFit {
    pub(crate) art_scale: f32,
    pub(crate) panel_h: f32,
    pub(crate) body_top_y: f32,
}

pub(crate) fn fit_horizontal_frame(
    bg_sz: ImageSize,
    fallback_nat_h: f32,
    s: f32,
    body_h: f32,
    raw_top_margin: i32,
    raw_bot_margin: i32,
    center_inside_frame: bool,
) -> HorizontalFrameFit {
    let nat_h_raw = if bg_sz.valid() {
        bg_sz.height as f32
    } else {
        fallback_nat_h
    };
    if !bg_sz.has_frame_inner() {
        let nat_h = nat_h_raw * s;
        let pm_top = raw_top_margin as f32 * s;
        let cm_bot = raw_bot_margin as f32 * s;
        let need_h = pm_top + body_h + cm_bot;
        if need_h <= nat_h + 0.5 {
            let top_y = if center_inside_frame {
                ((nat_h - body_h) * 0.5).max(0.0)
            } else {
                pm_top
            };
            return HorizontalFrameFit {
                art_scale: s,
                panel_h: nat_h,
                body_top_y: top_y,
            };
        }
        let usable_nat = (nat_h - pm_top - cm_bot).max(1.0);
        let growth = (body_h / usable_nat).clamp(1.0, 2.8);
        let art_scale = s * growth;
        let panel_h = (nat_h_raw * art_scale)
            .max(raw_top_margin as f32 * art_scale + body_h + raw_bot_margin as f32 * art_scale)
            .ceil();
        let top_y = if center_inside_frame {
            ((panel_h - body_h) * 0.5).max(0.0)
        } else {
            raw_top_margin as f32 * art_scale
        };
        return HorizontalFrameFit {
            art_scale,
            panel_h,
            body_top_y: top_y,
        };
    }

    let inner_top_raw = bg_sz.frame_inner_top as f32;
    let inner_bot_raw = bg_sz.frame_inner_bottom as f32;
    let inner_h_raw = (inner_bot_raw - inner_top_raw).max(1.0);
    let top_pad_from_ini = raw_top_margin as f32 - inner_top_raw;
    let inner_pad_raw = if (2.0..=10.0).contains(&top_pad_from_ini) {
        top_pad_from_ini.clamp(3.0, 8.0)
    } else {
        4.0
    };
    let min_pad_px = 2.0 * s;
    let avail_inner_at_s = inner_h_raw * s;

    if body_h + 2.0 * min_pad_px <= avail_inner_at_s + 0.5 {
        let art_scale = s;
        let panel_h = nat_h_raw * art_scale;
        let inner_top_px = inner_top_raw * art_scale;
        let inner_bot_px = inner_bot_raw * art_scale;
        let raw_top_px = raw_top_margin as f32 * art_scale;
        let mut top_y = raw_top_px;
        if center_inside_frame {
            top_y = inner_top_px + (inner_bot_px - inner_top_px - body_h) * 0.5;
        } else if raw_top_px < inner_top_px + 1.0 * s || raw_top_px + body_h > inner_bot_px - 1.0 * s
        {
            let clamp_pad = (inner_pad_raw * s).min((inner_bot_px - inner_top_px - body_h) * 0.5).max(min_pad_px);
            let lo = inner_top_px + clamp_pad;
            let hi = (inner_bot_px - clamp_pad - body_h).max(lo);
            top_y = raw_top_px.clamp(lo, hi);
        }
        return HorizontalFrameFit {
            art_scale,
            panel_h,
            body_top_y: top_y,
        };
    }

    let growth = ((body_h + 2.0 * min_pad_px) / avail_inner_at_s.max(1.0)).clamp(1.0, 2.8);
    let art_scale = s * growth;
    let panel_h = (nat_h_raw * art_scale).ceil();
    let inner_top_px = inner_top_raw * art_scale;
    let inner_bot_px = inner_bot_raw * art_scale;
    let lo = inner_top_px + min_pad_px;
    let hi = (inner_bot_px - min_pad_px - body_h).max(lo);
    let top_y = if center_inside_frame {
        inner_top_px + (inner_bot_px - inner_top_px - body_h) * 0.5
    } else {
        (raw_top_margin as f32 * art_scale).clamp(lo, hi)
    };
    HorizontalFrameFit {
        art_scale,
        panel_h,
        body_top_y: top_y,
    }
}

pub(crate) fn effective_vertical_top_margin(bg_sz: ImageSize, raw_top_margin: i32, s: f32) -> f32 {
    let mut top_raw = raw_top_margin as f32;
    if bg_sz.has_frame_inner() {
        top_raw = top_raw.max(bg_sz.frame_inner_top as f32 + 2.0);
    }
    top_raw * s
}

pub(crate) fn effective_vertical_bottom_margin(
    bg_sz: ImageSize,
    raw_top_margin: i32,
    raw_bot_margin: i32,
    s: f32,
) -> f32 {
    let mut bot_raw = raw_bot_margin as f32;
    if bg_sz.has_frame_inner() {
        let bot_wall = (bg_sz.height - bg_sz.frame_inner_bottom).max(0) as f32;
        let top_pad = (raw_top_margin - bg_sz.frame_inner_top) as f32;
        let inner_pad = if (2.0..=10.0).contains(&top_pad) {
            top_pad.clamp(3.0, 8.0)
        } else {
            5.0
        };
        bot_raw = bot_raw.max(bot_wall + inner_pad);
    }
    bot_raw * s
}

fn apply_nine_slice_panel_offsets(layout: &mut PopupLayout) {
    let any_offset = layout.image_panels.iter().any(|p| {
        p.fit_mode == ImageFitMode::NineSlice
            && (p.image_offset_x.abs() > 1e-4 || p.image_offset_y.abs() > 1e-4)
    });
    if !any_offset {
        return;
    }

    let mut min_x = 0.0f32;
    let mut min_y = 0.0f32;
    let mut max_x = layout.width_px as f32;
    let mut max_y = layout.height_px as f32;
    let mut last_dx = 0.0f32;
    let mut last_dy = 0.0f32;

    for p in &mut layout.image_panels {
        if p.fit_mode != ImageFitMode::NineSlice {
            continue;
        }
        let dx = p.image_offset_x.clamp(-2.0, 2.0) * p.rect.width();
        let dy = p.image_offset_y.clamp(-2.0, 2.0) * p.rect.height();
        p.rect = p.rect.shifted(dx, dy);
        last_dx = dx;
        last_dy = dy;
        min_x = min_x.min(p.rect.left);
        min_y = min_y.min(p.rect.top);
        max_x = max_x.max(p.rect.right);
        max_y = max_y.max(p.rect.bottom);
    }
    for ov in &mut layout.overlays {
        ov.rect = ov.rect.shifted(last_dx, last_dy);
        min_x = min_x.min(ov.rect.left);
        min_y = min_y.min(ov.rect.top);
        max_x = max_x.max(ov.rect.right);
        max_y = max_y.max(ov.rect.bottom);
    }

    let tx = if min_x < 0.0 { -min_x } else { 0.0 };
    let ty = if min_y < 0.0 { -min_y } else { 0.0 };
    if tx > 0.0 || ty > 0.0 {
        for p in &mut layout.image_panels {
            p.rect = p.rect.shifted(tx, ty);
        }
        for ov in &mut layout.overlays {
            ov.rect = ov.rect.shifted(tx, ty);
        }
        if layout.separator.enabled {
            layout.separator.rect = layout.separator.rect.shifted(tx, ty);
        }
        layout.preedit_rect = layout.preedit_rect.shifted(tx, ty);
        layout.candidates_clip_rect = layout.candidates_clip_rect.shifted(tx, ty);
        for sl in &mut layout.slots {
            sl.bounds = sl.bounds.shifted(tx, ty);
            sl.pill_rect = sl.pill_rect.shifted(tx, ty);
            sl.number_rect = sl.number_rect.shifted(tx, ty);
            sl.text_rect = sl.text_rect.shifted(tx, ty);
            sl.comment_rect = sl.comment_rect.shifted(tx, ty);
        }
        layout.prev_rect = layout.prev_rect.shifted(tx, ty);
        layout.next_rect = layout.next_rect.shifted(tx, ty);
        layout.lang_rect = layout.lang_rect.shifted(tx, ty);
    }
    layout.width_px = (max_x - min_x).ceil().max(1.0) as i32;
    layout.height_px = (max_y - min_y).ceil().max(1.0) as i32;
}

struct MeasuredCand {
    index: usize,
    number_label: String,
    text: String,
    comment: String,
    number_width: f32,
    text_width: f32,
    comment_width: f32,
    total_width: f32,
}

pub fn compute_m3_layout(
    state: &PreviewPopupState,
    style: &PopupStyleContext<'_>,
    dpi: u32,
    work_width_px: i32,
    measurer: &dyn TextMeasurer,
) -> PopupLayout {
    let mut layout = PopupLayout::default();
    let skin = style.skin;
    let cfg = style.config;
    let safe_dpi = if dpi > 0 { dpi } else { 96 };
    let dpi_scale = safe_dpi as f32 / 96.0;
    let user_scale = cfg.scale_pct.clamp(50, 150) as f32 / 100.0;
    let scale = dpi_scale * user_scale;
    let dp = |v: f32| v * scale;
    let m = skin.metrics;

    let is_vertical = cfg.orientation == "vertical";
    let num_fmt = if cfg.number_format == "auto" {
        "space"
    } else {
        cfg.number_format.as_str()
    };
    let show_controls = cfg.show_controls != "hide";

    layout.dpi = safe_dpi;
    layout.scale = dpi_scale;
    layout.content_scale = scale;
    layout.window_alpha = (cfg.opacity_pct.clamp(40, 100) as f32 * 2.55)
        .round()
        .clamp(102.0, 255.0) as u8;
    layout.vertical = is_vertical;
    layout.image_skinned = false;

    let eff_board_radius = if cfg.board_radius >= 0 {
        cfg.board_radius as f32
    } else {
        m.effective_popup_board_radius_dp()
    };
    let eff_pill_radius = if cfg.pill_radius >= 0 {
        cfg.pill_radius as f32
    } else {
        m.effective_popup_pill_radius_dp()
    };
    layout.board_radius_px = dp(eff_board_radius);
    layout.border_width_px = dp(m.border_width_dp);
    layout.backdrop_argb = skin.effective_backdrop;
    layout.border_argb = if (skin.tokens.split_line >> 24) == 0 {
        skin.tokens.key_stroke
    } else {
        skin.tokens.split_line
    };
    layout.has_prev_page = state.has_prev_page;
    layout.has_next_page = state.has_next_page;
    layout.show_page_arrows = show_controls;
    layout.show_lang_control = show_controls;

    let mut digit_width = 0.0f32;
    if num_fmt != "none" {
        for d in 0..=9usize {
            let mut sample = format_candidate_number(d, num_fmt);
            if sample.is_empty() {
                sample = d.to_string();
            }
            digit_width = digit_width.max(measurer.measure_width(&sample, PopupFontRole::Number));
        }
    }

    let font_scale = m.font_scale.clamp(0.7, 1.6);
    let eff_cand_sp = if cfg.font_size > 0 {
        cfg.font_size as f32
    } else {
        m.effective_candidate_sp()
    };
    let eff_preedit_sp = if cfg.font_size > 0 {
        (eff_cand_sp * 0.82).max(11.0)
    } else {
        m.preedit_text_sp * font_scale
    };
    let eff_ctrl_sp = if cfg.font_size > 0 {
        (eff_cand_sp * 0.88).max(11.0)
    } else {
        m.control_text_sp * font_scale
    };
    let measured_preedit_h = measurer.measure_line_height(PopupFontRole::Preedit);
    let measured_cand_h = measurer
        .measure_line_height(PopupFontRole::CandidateNormal)
        .max(measurer.measure_line_height(PopupFontRole::CandidateBold));
    let measured_ctrl_h = measurer.measure_line_height(PopupFontRole::Control);

    let preedit_row_px = dp(m.preedit_row_dp)
        .max(dp(eff_preedit_sp * 1.34 + 2.0))
        .max(measured_preedit_h + dp(2.0));
    let cand_row_px = dp(m.candidate_row_dp)
        .max(dp(eff_cand_sp * 1.36 + 2.0 * m.pill_vertical_inset_dp + 4.0))
        .max(measured_cand_h + dp(2.0 * m.pill_vertical_inset_dp + 4.0));
    let control_height = dp(m.control_height_dp)
        .max(dp(eff_ctrl_sp * 1.32 + 4.0))
        .max(measured_ctrl_h + dp(4.0));

    layout.lang_label = if state.ascii_mode {
        "英".to_string()
    } else {
        "中".to_string()
    };
    let lang_width = dp(m.language_width_dp).max(
        measurer.measure_width(&layout.lang_label, PopupFontRole::Control)
            + dp(m.language_extra_pad_dp),
    );
    let arrow_width = dp(m.arrow_width_dp).max(control_height * 0.78);
    let control_gap = dp(m.control_gap_dp);
    let controls_total_width = if show_controls {
        control_gap + arrow_width + arrow_width + control_gap + lang_width
    } else {
        0.0
    };

    let padding_h = dp(m.padding_horizontal_dp);
    let padding_v = dp(m.padding_vertical_dp);
    let item_padding = dp(m.item_padding_dp);
    let item_gap = dp(m.item_gap_dp);
    let number_gap = if num_fmt == "none" {
        0.0
    } else {
        dp(m.number_gap_dp)
    };
    let comment_gap = dp(COMMENT_GAP_DP);

    let max_slots = state.candidates.len().min(m.max_per_page.max(1) as usize);
    let mut measured = Vec::with_capacity(max_slots);
    let mut candidates_row_width = 0.0f32;
    let mut max_single_cand_width = 0.0f32;
    for (i, c) in state.candidates.iter().take(max_slots).enumerate() {
        let number_label = format_candidate_number(i + 1, num_fmt);
        let text_width = measurer.measure_width(
            &c.text,
            if i == 0 {
                PopupFontRole::CandidateBold
            } else {
                PopupFontRole::CandidateNormal
            },
        );
        let comment_width = if !c.comment.is_empty() {
            measurer.measure_width(&c.comment, PopupFontRole::Comment)
        } else {
            0.0
        };
        let total_width = item_padding
            + digit_width
            + number_gap
            + text_width
            + if c.comment.is_empty() {
                0.0
            } else {
                comment_gap + comment_width
            };
        if i > 0 {
            candidates_row_width += item_gap;
        }
        candidates_row_width += total_width;
        max_single_cand_width = max_single_cand_width.max(total_width);
        measured.push(MeasuredCand {
            index: i,
            number_label,
            text: c.text.clone(),
            comment: c.comment.clone(),
            number_width: digit_width,
            text_width,
            comment_width,
            total_width,
        });
    }

    let show_preedit_row = !state.preedit.is_empty();
    let preedit_width = if show_preedit_row {
        measurer.measure_width(&state.preedit, PopupFontRole::Preedit)
    } else {
        0.0
    };

    let work_w = work_width_px.max(1);
    let work_margin = dp(m.float_margin_dp).round() as i32;
    let avail_work_w = if work_w > 2 * work_margin {
        work_w - 2 * work_margin
    } else {
        work_w
    };

    let pill_v_inset = dp(m.pill_vertical_inset_dp);
    let pill_radius = dp(eff_pill_radius);
    layout.control_radius_px = pill_radius;

    layout.preedit_argb = if cfg.color_pinyin != 0 {
        cfg.color_pinyin
    } else if (skin.tokens.candidate_text >> 24) == 0 {
        skin.tokens.key_text
    } else {
        skin.tokens.candidate_text
    };

    if show_controls {
        layout.prev_argb = if state.has_prev_page {
            with_alpha(skin.tokens.candidate_text, 0xCC)
        } else {
            with_alpha(skin.tokens.candidate_text, 0x33)
        };
        layout.next_argb = if state.has_next_page {
            with_alpha(skin.tokens.candidate_text, 0xCC)
        } else {
            with_alpha(skin.tokens.candidate_text, 0x33)
        };
        layout.lang_argb = with_alpha(skin.tokens.candidate_text, 0xD9);
        layout.lang_pill_argb = with_alpha(skin.tokens.candidate_text, 0x12);
    }

    let style_slot_colors = |slot: &mut SlotLayout| {
        let base = pill_base(
            m.candidate_pill_color,
            slot.strong,
            skin.tokens.candidate_highlight,
            skin.tokens.candidate_text,
        );
        slot.pill_fill_argb = if m.candidate_first_pill_only && !slot.strong {
            0
        } else {
            pill_color(base, m.candidate_pill_alpha, slot.strong)
        };
        let preferred_text = if slot.strong {
            skin.tokens.candidate_highlight
        } else {
            skin.tokens.candidate_text
        };
        slot.text_argb = pill_ink(slot.pill_fill_argb, skin.effective_backdrop, preferred_text);
        slot.num_argb = if cfg.color_number != 0 {
            cfg.color_number
        } else if slot.strong {
            slot.text_argb
        } else {
            pill_ink(
                slot.pill_fill_argb,
                skin.effective_backdrop,
                with_alpha(skin.tokens.candidate_text, 0x99),
            )
        };
        slot.comment_argb = if cfg.color_comment != 0 {
            cfg.color_comment
        } else {
            with_alpha(slot.text_argb, 0xB0)
        };
    };

    if !is_vertical {
        let max_preedit_win_px = dp(m.max_float_width_dp);
        let capped_preedit_total_w =
            (2.0 * padding_h + preedit_width + controls_total_width).min(max_preedit_win_px);
        let candidates_total_w = 2.0 * padding_h + candidates_row_width + controls_total_width;
        let desired_width = capped_preedit_total_w.max(candidates_total_w);
        let min_width_px = dp(MIN_FLOAT_WIDTH_DP).ceil() as i32;
        let cap_w = avail_work_w.max(1);

        layout.width_px = (desired_width.ceil() as i32).clamp(min_width_px.min(cap_w), cap_w);
        let content_height_px = if show_preedit_row {
            preedit_row_px + cand_row_px
        } else {
            cand_row_px
        };
        layout.height_px = ((content_height_px + 2.0 * padding_v).round() as i32).max(1);

        let row1_top = padding_v;
        let row1_bottom = if show_preedit_row {
            row1_top + preedit_row_px
        } else {
            row1_top
        };
        let row2_top = row1_bottom;
        let row2_bottom = row2_top + cand_row_px;
        let row2_center = (row2_top + row2_bottom) * 0.5;
        let half_ctrl = control_height * 0.5;

        let mut candidate_right = layout.width_px as f32 - padding_h;
        if show_controls {
            let mut right = layout.width_px as f32 - padding_h;
            layout.lang_rect = RectF::new(
                right - lang_width,
                row2_center - half_ctrl,
                right,
                row2_center + half_ctrl,
            );
            right = layout.lang_rect.left - control_gap;
            layout.next_rect = RectF::new(
                right - arrow_width,
                row2_center - half_ctrl,
                right,
                row2_center + half_ctrl,
            );
            right = layout.next_rect.left;
            layout.prev_rect = RectF::new(
                right - arrow_width,
                row2_center - half_ctrl,
                right,
                row2_center + half_ctrl,
            );
            candidate_right = (layout.prev_rect.left - control_gap).max(padding_h);
        }

        if show_preedit_row {
            layout.preedit_rect = RectF::new(padding_h, row1_top, candidate_right, row1_bottom);
            layout.fitted_preedit = tail_fit_preedit(
                &state.preedit,
                (candidate_right - padding_h).max(0.0),
                measurer,
            );
        }

        layout.candidates_clip_rect = RectF::new(
            (padding_h - dp(1.0)).max(0.0),
            row2_top,
            candidate_right + dp(1.0),
            row2_bottom,
        );

        let pill_inner_pad_left = item_padding * 0.5;
        let mut x = padding_h;
        for (i, mc) in measured.iter().enumerate() {
            if i > 0 && x + mc.total_width > candidate_right + 0.5 {
                break;
            }
            let slot_right = (x + mc.total_width).min(candidate_right);
            let mut slot = SlotLayout {
                index: mc.index,
                bounds: RectF::new(x, row2_top, slot_right, row2_bottom),
                pill_rect: RectF::new(x, row2_top + pill_v_inset, slot_right, row2_bottom - pill_v_inset),
                number_label: mc.number_label.clone(),
                text: mc.text.clone(),
                comment: mc.comment.clone(),
                is_bold: mc.index == 0,
                strong: mc.index == 0,
                pill_radius_px: pill_radius,
                ..SlotLayout::default()
            };
            style_slot_colors(&mut slot);

            let mut cx = slot.pill_rect.left + pill_inner_pad_left;
            if !mc.number_label.is_empty() {
                slot.number_rect = RectF::new(
                    cx,
                    slot.pill_rect.top,
                    cx + mc.number_width + 2.0,
                    slot.pill_rect.bottom,
                );
                cx += mc.number_width + number_gap;
            }
            let text_right = (cx + mc.text_width + 2.0).min(slot_right);
            slot.text_rect = RectF::new(cx, slot.pill_rect.top, text_right, slot.pill_rect.bottom);
            if !mc.comment.is_empty() {
                let comment_left = cx + mc.text_width + comment_gap;
                slot.comment_rect =
                    RectF::new(comment_left, slot.pill_rect.top, slot_right, slot.pill_rect.bottom);
            }
            layout.slots.push(slot);
            x += mc.total_width + item_gap;
        }
        return layout;
    }

    // M3 VERTICAL
    let header_width = preedit_width + if show_controls { controls_total_width } else { 0.0 };
    let desired_width = 2.0 * padding_h + header_width.max(max_single_cand_width);
    let min_width_px = dp(MIN_VERTICAL_WIDTH_DP).ceil() as i32;
    let max_vert_px = dp(MAX_VERTICAL_WIDTH_DP * (eff_cand_sp / 16.0).max(1.0)).floor() as i32;
    let cap_w = max_vert_px.min(avail_work_w).max(1);

    layout.width_px = (desired_width.ceil() as i32).clamp(min_width_px.min(cap_w), cap_w);

    let show_header_row = show_preedit_row || show_controls;
    let header_row_h = if show_header_row {
        preedit_row_px.max(control_height)
    } else {
        0.0
    };
    let row_h = dp(m.candidate_row_dp - 2.0).max(cand_row_px - dp(2.0));
    let v_gap = dp((m.item_gap_dp * 0.5).max(2.0));
    let cands_total_h = if measured.is_empty() {
        0.0
    } else {
        measured.len() as f32 * row_h + (measured.len() - 1) as f32 * v_gap
    };
    let header_sep_gap = if show_header_row && !measured.is_empty() {
        dp(4.0)
    } else {
        0.0
    };
    layout.height_px = ((2.0 * padding_v + header_row_h + header_sep_gap + cands_total_h).ceil()
        as i32)
        .max(1);

    let content_right = layout.width_px as f32 - padding_h;
    let mut y = padding_v;
    if show_header_row {
        let header_center = y + header_row_h * 0.5;
        let half_ctrl = control_height * 0.5;
        let mut preedit_right = content_right;
        if show_controls {
            let mut right = content_right;
            layout.lang_rect = RectF::new(
                right - lang_width,
                header_center - half_ctrl,
                right,
                header_center + half_ctrl,
            );
            right = layout.lang_rect.left - control_gap;
            layout.next_rect = RectF::new(
                right - arrow_width,
                header_center - half_ctrl,
                right,
                header_center + half_ctrl,
            );
            right = layout.next_rect.left;
            layout.prev_rect = RectF::new(
                right - arrow_width,
                header_center - half_ctrl,
                right,
                header_center + half_ctrl,
            );
            preedit_right = (layout.prev_rect.left - control_gap).max(padding_h);
        }
        if show_preedit_row {
            layout.preedit_rect = RectF::new(padding_h, y, preedit_right, y + header_row_h);
            layout.fitted_preedit = tail_fit_preedit(
                &state.preedit,
                (preedit_right - padding_h).max(0.0),
                measurer,
            );
        }
        y += header_row_h + header_sep_gap;
    }

    layout.candidates_clip_rect = RectF::new(
        (padding_h - dp(1.0)).max(0.0),
        y,
        content_right + dp(1.0),
        layout.height_px as f32 - padding_v,
    );

    let pill_inner_pad_left = item_padding * 0.5;
    for mc in &measured {
        let mut slot = SlotLayout {
            index: mc.index,
            bounds: RectF::new(padding_h, y, content_right, y + row_h),
            pill_rect: RectF::new(padding_h, y + dp(1.5), content_right, y + row_h - dp(1.5)),
            number_label: mc.number_label.clone(),
            text: mc.text.clone(),
            comment: mc.comment.clone(),
            is_bold: mc.index == 0,
            strong: mc.index == 0,
            pill_radius_px: pill_radius,
            ..SlotLayout::default()
        };
        style_slot_colors(&mut slot);

        let mut cx = slot.pill_rect.left + pill_inner_pad_left;
        if !mc.number_label.is_empty() {
            slot.number_rect = RectF::new(
                cx,
                slot.pill_rect.top,
                cx + mc.number_width + 2.0,
                slot.pill_rect.bottom,
            );
            cx += mc.number_width + number_gap;
        }
        let text_right = (cx + mc.text_width + 2.0).min(content_right - dp(4.0));
        slot.text_rect = RectF::new(cx, slot.pill_rect.top, text_right, slot.pill_rect.bottom);
        if !mc.comment.is_empty() {
            let comment_left = cx + mc.text_width + comment_gap;
            slot.comment_rect = RectF::new(
                comment_left,
                slot.pill_rect.top,
                content_right - dp(4.0),
                slot.pill_rect.bottom,
            );
        }
        layout.slots.push(slot);
        y += row_h + v_gap;
    }

    layout
}

fn parse_col_or(raw: &str, fallback: u32) -> u32 {
    parse_hex_argb(raw).unwrap_or(fallback)
}

pub fn compute_image_skinned_layout(
    state: &PreviewPopupState,
    style: &PopupStyleContext<'_>,
    dpi: u32,
    work_width_px: i32,
    measurer: &dyn TextMeasurer,
) -> PopupLayout {
    let pkg = style.package.expect("compute_image_skinned_layout requires package");
    let disp = &pkg.display;
    let cfg = style.config;

    let mut layout = PopupLayout::default();
    let safe_dpi = if dpi > 0 { dpi } else { 96 };
    let dpi_scale = safe_dpi as f32 / 96.0;
    let user_scale = cfg.scale_pct.clamp(50, 150) as f32 / 100.0;
    let s = dpi_scale * user_scale;

    let want_vertical = cfg.orientation == "vertical";
    let want_split = cfg.window_mode == "split";
    let show_preedit = !state.preedit.is_empty();

    let h1 = &pkg.horizontal_combined;
    let h2 = &pkg.horizontal_split;
    let v1 = &pkg.vertical_combined;
    let v2 = &pkg.vertical_split;

    let mut is_vertical = want_vertical;
    let mut fallback_cover_to_other_orient = false;
    if is_vertical && !v1.has_image() && !v2.has_candidate_image() {
        if h1.has_image() && h1.image_mode == ImageFitMode::Cover {
            fallback_cover_to_other_orient = true;
        } else if h1.has_image() || h2.has_candidate_image() {
            is_vertical = false;
        }
    } else if !is_vertical && !h1.has_image() && !h2.has_candidate_image() {
        if v1.has_image() && v1.image_mode == ImageFitMode::Cover {
            fallback_cover_to_other_orient = true;
        } else if v1.has_image() || v2.has_candidate_image() {
            is_vertical = true;
        }
    }

    let combined: &CombinedScheme = if fallback_cover_to_other_orient {
        if is_vertical { h1 } else { v1 }
    } else if is_vertical {
        v1
    } else {
        h1
    };
    let split: &SplitScheme = if is_vertical { v2 } else { h2 };

    let use_cand_only_split = !show_preedit && split.has_candidate_image();
    let use_dual_split =
        show_preedit && want_split && split.has_pinyin_image() && split.has_candidate_image();
    let use_combined = !use_cand_only_split && !use_dual_split;

    layout.dpi = safe_dpi;
    layout.scale = dpi_scale;
    layout.content_scale = s;
    let eff_opacity = (disp.opacity * (cfg.opacity_pct.clamp(40, 100) as f32 / 100.0)).clamp(0.3, 1.0);
    layout.window_alpha = (eff_opacity * 255.0).round().clamp(76.0, 255.0) as u8;
    layout.vertical = is_vertical;
    layout.image_skinned = true;
    layout.has_prev_page = state.has_prev_page;
    layout.has_next_page = state.has_next_page;

    let disp_pinyin = parse_col_or(&disp.pinyin_color, 0xFF19_1B23);
    let disp_first = parse_col_or(&disp.first_candidate_color, 0xFF45_5D97);
    let disp_cand = parse_col_or(&disp.candidate_color, 0xFF19_1B23);
    let disp_num = parse_col_or(&disp.number_color, 0);
    let disp_first_num = parse_col_or(&disp.first_number_color, 0);
    let disp_comment = parse_col_or(&disp.comment_color, 0);
    let disp_ctrl = parse_col_or(&disp.control_color, 0);
    let disp_sep = parse_col_or(&disp.separator_color, 0);
    let disp_hi_bg = parse_col_or(&disp.highlight_bg_color, 0);
    let disp_shadow = parse_col_or(&disp.text_shadow_color, 0);
    let disp_bg = parse_col_or(&disp.background_color, 0);
    let disp_border = parse_col_or(&disp.border_color, 0);

    let pinyin_col = if cfg.color_pinyin != 0 { cfg.color_pinyin } else { disp_pinyin };
    let first_col = if cfg.color_first != 0 { cfg.color_first } else { disp_first };
    let cand_col = if cfg.color_candidate != 0 { cfg.color_candidate } else { disp_cand };
    let num_col = if cfg.color_number != 0 {
        cfg.color_number
    } else if disp_num != 0 {
        disp_num
    } else {
        cand_col
    };
    let first_num_col = if cfg.color_number != 0 {
        cfg.color_number
    } else if disp_first_num != 0 {
        disp_first_num
    } else {
        first_col
    };
    let comment_col = if cfg.color_comment != 0 {
        cfg.color_comment
    } else if disp_comment != 0 {
        disp_comment
    } else {
        pinyin_col
    };
    let ctrl_col = if disp_ctrl != 0 { disp_ctrl } else { cand_col };

    layout.preedit_argb = pinyin_col;
    layout.text_shadow_argb = disp_shadow;
    layout.backdrop_argb = if cfg.color_bg != 0 { cfg.color_bg } else { disp_bg };
    layout.border_argb = if cfg.color_border != 0 { cfg.color_border } else { disp_border };
    layout.board_radius_px =
        (if cfg.board_radius >= 0 { cfg.board_radius } else { disp.board_radius }) as f32 * s;
    layout.border_width_px = (if cfg.border_width_x10 >= 0 {
        cfg.border_width_x10 as f32 / 10.0
    } else {
        disp.border_width
    }) * s;

    let num_fmt = if cfg.number_format == "auto" {
        disp.number_format.as_str()
    } else {
        cfg.number_format.as_str()
    };
    let base_font_px = (if cfg.font_size > 0 { cfg.font_size } else { disp.font_size }) as f32 * s;
    let measured_line_h = measurer
        .measure_line_height(PopupFontRole::Preedit)
        .max(measurer.measure_line_height(PopupFontRole::CandidateNormal))
        .max(measurer.measure_line_height(PopupFontRole::CandidateBold));
    let line_h = (14.0 * s)
        .max((base_font_px * 1.32).ceil())
        .max(measured_line_h.ceil());
    let cand_gap =
        (if cfg.candidate_gap >= 0 { cfg.candidate_gap } else { disp.candidate_gap }) as f32 * s;
    let vert_gap = disp.vertical_item_gap.max(2) as f32 * s;
    let comment_gap = 3.0 * s;
    let pill_pad_h = 4.0 * s;
    let pill_radius =
        (if cfg.pill_radius >= 0 { cfg.pill_radius } else { disp.pill_radius }) as f32 * s;
    layout.control_radius_px = pill_radius;

    let show_arrows = match cfg.show_controls.as_str() {
        "hide" => false,
        "show" => true,
        _ => disp.show_page_arrows,
    };
    let show_lang = match cfg.show_controls.as_str() {
        "show" => true,
        "hide" => false,
        _ => disp.show_language_badge,
    };
    layout.show_page_arrows = show_arrows;
    layout.show_lang_control = show_lang;
    layout.lang_label = if state.ascii_mode {
        "英".to_string()
    } else {
        "中".to_string()
    };

    let prev_spec: &PageButtonSpec = if use_combined {
        &combined.prev_page
    } else {
        &split.prev_page
    };
    let next_spec: &PageButtonSpec = if use_combined {
        &combined.next_page
    } else {
        &split.next_page
    };
    layout.prev_image = prev_spec.image.clone();
    layout.next_image = next_spec.image.clone();

    let prev_img_sz = lookup_image_size(style, &layout.prev_image);
    let next_img_sz = lookup_image_size(style, &layout.next_image);
    let fallback_arrow_w = (14.0 * s).max((base_font_px * 0.72).ceil());
    let prev_w = if prev_img_sz.valid() {
        prev_img_sz.width as f32 * s
    } else {
        fallback_arrow_w
    };
    let prev_h = if prev_img_sz.valid() {
        prev_img_sz.height as f32 * s
    } else {
        line_h
    };
    let next_w = if next_img_sz.valid() {
        next_img_sz.width as f32 * s
    } else {
        fallback_arrow_w
    };
    let next_h = if next_img_sz.valid() {
        next_img_sz.height as f32 * s
    } else {
        line_h
    };
    let arrow_gap = 4.0 * s;
    let lang_w = if show_lang {
        (24.0 * s).max(measurer.measure_width(&layout.lang_label, PopupFontRole::Control) + 8.0 * s)
    } else {
        0.0
    };
    let arrows_auto_placed =
        show_arrows && (prev_spec.x < 0 || prev_spec.y < 0 || next_spec.x < 0 || next_spec.y < 0);
    let inline_controls_w = (if arrows_auto_placed {
        6.0 * s + prev_w + arrow_gap + next_w
    } else {
        0.0
    }) + (if show_lang { 6.0 * s + lang_w } else { 0.0 });

    let max_slots = state
        .candidates
        .len()
        .min(style.skin.metrics.max_per_page.max(1) as usize);
    let mut measured = Vec::with_capacity(max_slots);
    let mut horiz_cands_w = 0.0f32;
    let mut max_single_cand_w = 0.0f32;
    for (i, c) in state.candidates.iter().take(max_slots).enumerate() {
        let number_label = format_candidate_number(i + 1, num_fmt);
        let number_width = if number_label.is_empty() {
            0.0
        } else {
            measurer.measure_width(&number_label, PopupFontRole::Number)
        };
        let role = if i == 0 && disp.first_bold {
            PopupFontRole::CandidateBold
        } else {
            PopupFontRole::CandidateNormal
        };
        let text_width = measurer.measure_width(&c.text, role);
        let comment_width = if !c.comment.is_empty() {
            measurer.measure_width(&c.comment, PopupFontRole::Comment)
        } else {
            0.0
        };
        let total_width = number_width
            + text_width
            + if c.comment.is_empty() {
                0.0
            } else {
                comment_gap + comment_width
            };
        if i > 0 {
            horiz_cands_w += cand_gap;
        }
        horiz_cands_w += total_width;
        max_single_cand_w = max_single_cand_w.max(total_width);
        measured.push(MeasuredCand {
            index: i,
            number_label,
            text: c.text.clone(),
            comment: c.comment.clone(),
            number_width,
            text_width,
            comment_width,
            total_width,
        });
    }

    let preedit_w = if show_preedit {
        measurer.measure_width(&state.preedit, PopupFontRole::Preedit)
    } else {
        0.0
    };

    layout.prev_argb = if state.has_prev_page {
        with_alpha(ctrl_col, 0xE0)
    } else {
        with_alpha(ctrl_col, 0x48)
    };
    layout.next_argb = if state.has_next_page {
        with_alpha(ctrl_col, 0xE0)
    } else {
        with_alpha(ctrl_col, 0x48)
    };
    if show_lang {
        layout.lang_argb = with_alpha(ctrl_col, 0xE0);
        layout.lang_pill_argb = with_alpha(ctrl_col, 0x18);
    }

    let max_win_w = (work_width_px.max(1) - (16.0 * dpi_scale).round() as i32).max(240);

    let cand_start_x: f32;
    let cand_start_y: f32;
    let cand_clip_right: f32;
    let cand_clip_bottom: f32;
    let controls_baseline_y: f32;
    let panel_right_margin_x: f32;
    let overlay_art_scale: f32;

    if use_combined {
        let bg_sz = lookup_image_size(style, &combined.image);
        let is_cover = combined.image_mode == ImageFitMode::Cover;
        let user_img_scale = if is_cover {
            combined.image_scale.clamp(0.2, 5.0)
        } else {
            combined.image_scale.clamp(0.35, 3.0)
        };
        let user_off_x = combined.image_offset_x.clamp(-5.0, 5.0);
        let user_off_y = combined.image_offset_y.clamp(-5.0, 5.0);
        let user_img_opacity = combined.image_opacity.clamp(0.05, 1.0);

        let eff_pm = if is_cover {
            effective_cover_margin(combined.pinyin_margin, 8, 4, 12, 12)
        } else {
            combined.pinyin_margin
        };
        let eff_cm = if is_cover {
            effective_cover_margin(combined.candidate_margin, 4, 8, 12, 12)
        } else {
            combined.candidate_margin
        };
        let sep_h = if show_preedit && combined.separator.enabled {
            combined.separator.thickness.max(1) as f32 * s
        } else {
            0.0
        };
        let pm_bot = if show_preedit {
            eff_pm.bottom as f32 * s
        } else {
            0.0
        };
        let cm_top = if show_preedit {
            eff_cm.top as f32 * s
        } else {
            0.0
        };

        if !is_vertical {
            if is_cover {
                overlay_art_scale = s;
                let (ov_right_w, _ov_bot_h) =
                    compute_overlay_reserved_margins(&combined.overlays, style, false, s);
                let pm_left = eff_pm.left as f32 * s;
                let cm_left = eff_cm.left as f32 * s;
                let raw_cm_right = eff_cm.right as f32 * s;
                let cm_right = if ov_right_w > 0.0 && raw_cm_right < ov_right_w + 16.0 * s {
                    raw_cm_right + ov_right_w
                } else {
                    raw_cm_right
                };
                let raw_pm_right = eff_pm.right as f32 * s;
                let base_pm_right = if ov_right_w > 0.0 && raw_pm_right < ov_right_w + 16.0 * s {
                    raw_pm_right + ov_right_w
                } else {
                    raw_pm_right
                };
                let pm_right = base_pm_right.max(cm_right);

                let min_w = MIN_FLOAT_WIDTH_DP * s;
                let need_preedit_w = if show_preedit {
                    pm_left + preedit_w + pm_right
                } else {
                    0.0
                };
                let need_cand_w = cm_left + horiz_cands_w + inline_controls_w + cm_right;
                layout.width_px = (min_w.max(need_preedit_w).max(need_cand_w).ceil() as i32)
                    .clamp(1, max_win_w);

                let py_top = eff_pm.top as f32 * s;
                let py_bottom = if show_preedit { py_top + line_h } else { py_top };
                let sep_y = py_bottom + pm_bot;
                cand_start_x = cm_left;
                cand_start_y = if show_preedit {
                    sep_y + sep_h + cm_top
                } else {
                    eff_pm.top.max(eff_cm.top) as f32 * s
                };
                let cm_bot = eff_cm.bottom as f32 * s;
                layout.height_px = ((cand_start_y + line_h + cm_bot).ceil() as i32).max(1);

                if bg_sz.valid() {
                    layout.image_panels.push(ImagePanelDraw {
                        image: combined.image.clone(),
                        rect: RectF::new(0.0, 0.0, layout.width_px as f32, layout.height_px as f32),
                        h_slice: combined.horizontal_slice,
                        v_slice: combined.vertical_slice,
                        src_width: bg_sz.width,
                        src_height: bg_sz.height,
                        art_scale: s,
                        fit_mode: ImageFitMode::Cover,
                        image_scale: user_img_scale,
                        image_offset_x: user_off_x,
                        image_offset_y: user_off_y,
                        image_opacity: user_img_opacity,
                        clip_radius_px: layout.board_radius_px,
                        fill_backdrop_argb: layout.backdrop_argb,
                        border_argb: layout.border_argb,
                        border_width_px: layout.border_width_px,
                    });
                }

                if show_preedit {
                    let py_right = (layout.width_px as f32 - pm_right).max(pm_left);
                    layout.preedit_rect = RectF::new(pm_left, py_top, py_right, py_bottom);
                    layout.fitted_preedit =
                        tail_fit_preedit(&state.preedit, (py_right - pm_left).max(0.0), measurer);
                }

                if show_preedit && combined.separator.enabled {
                    let sep_l = cm_left.max(combined.separator.left as f32 * s);
                    let sep_r = layout.width_px as f32
                        - cm_right.max(combined.separator.right as f32 * s);
                    if sep_r > sep_l {
                        let csep = parse_col_or(&combined.separator.color, 0);
                        layout.separator = SeparatorDraw {
                            enabled: true,
                            image: combined.separator.image.clone(),
                            rect: RectF::new(sep_l, sep_y, sep_r, sep_y + sep_h),
                            color_argb: if csep != 0 {
                                csep
                            } else if disp_sep != 0 {
                                disp_sep
                            } else {
                                with_alpha(cand_col, 0x55)
                            },
                        };
                    }
                }

                panel_right_margin_x = layout.width_px as f32 - cm_right;
                cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
                cand_clip_bottom = cand_start_y + line_h;
                controls_baseline_y = cand_start_y;

                append_overlays(
                    &mut layout.overlays,
                    &combined.overlays,
                    style,
                    0.0,
                    0.0,
                    layout.width_px as f32,
                    layout.height_px as f32,
                    s,
                );
            } else {
                let base_art_s = s * user_img_scale;
                let art_scale: f32;
                let panel_h: f32;
                let body_top_y: f32;
                let eff_pm_bot: f32;
                let eff_cm_top: f32;

                if show_preedit && bg_sz.valid() {
                    let nat_h_raw = bg_sz.height as f32;
                    let eff_inner_top_raw = if bg_sz.has_frame_inner()
                        && bg_sz.frame_inner_top >= combined.pinyin_margin.top - 24
                    {
                        bg_sz.frame_inner_top as f32
                    } else {
                        (combined.pinyin_margin.top - 6).max(0) as f32
                    };
                    let eff_inner_bot_raw = if bg_sz.has_frame_inner()
                        && bg_sz.frame_inner_bottom
                            <= bg_sz.height - combined.candidate_margin.bottom + 4
                    {
                        bg_sz.frame_inner_bottom as f32
                    } else {
                        (bg_sz.height - combined.candidate_margin.bottom)
                            .max(eff_inner_top_raw as i32 + 1) as f32
                    };
                    let inner_h_at_base =
                        (eff_inner_bot_raw - eff_inner_top_raw).max(1.0) * base_art_s;
                    let min_pad = 2.0 * base_art_s;
                    let min_gap = sep_h + 2.0 * base_art_s;
                    let min_needed_h = 2.0 * line_h + min_gap + 2.0 * min_pad;
                    let overflow_growth = if min_needed_h <= inner_h_at_base + 0.5 {
                        1.0
                    } else {
                        (min_needed_h / inner_h_at_base.max(1.0)).clamp(1.0, 2.8)
                    };
                    art_scale = base_art_s * overflow_growth;
                    panel_h = if overflow_growth > 1.0 {
                        (nat_h_raw * art_scale).ceil()
                    } else {
                        nat_h_raw * art_scale
                    };

                    let raw_fs = disp.font_size.clamp(10, 36) as f32;
                    let orig_wlh = (raw_fs * 1.32).ceil() * art_scale;
                    let raw_sep_h = if combined.separator.enabled {
                        combined.separator.thickness.max(1) as f32
                    } else {
                        0.0
                    };
                    let orig_gap = ((combined.pinyin_margin.bottom.max(0)
                        + combined.candidate_margin.top.max(0))
                        as f32
                        + raw_sep_h)
                        * art_scale;
                    let orig_py_center =
                        combined.pinyin_margin.top as f32 * art_scale + orig_wlh * 0.5;
                    let orig_cand_center = combined.pinyin_margin.top as f32 * art_scale
                        + orig_wlh
                        + orig_gap
                        + orig_wlh * 0.5;

                    let inner_top_px = eff_inner_top_raw * art_scale;
                    let inner_bot_px = eff_inner_bot_raw * art_scale;
                    let eff_inner_h_px = (inner_bot_px - inner_top_px).max(1.0);
                    let scale_pad = 2.0 * art_scale;
                    let eff_min_gap = sep_h + scale_pad;
                    let max_gap = (eff_inner_h_px - 2.0 * scale_pad - 2.0 * line_h).max(0.0);
                    let low_gap = eff_min_gap.min(max_gap);
                    let target_gap = (orig_cand_center - orig_py_center) - line_h;
                    let eff_gap = target_gap.clamp(low_gap, max_gap);

                    let lo_py = inner_top_px + scale_pad;
                    let hi_py = (inner_bot_px - scale_pad - (2.0 * line_h + eff_gap)).max(lo_py);
                    body_top_y = (orig_py_center - line_h * 0.5).clamp(lo_py, hi_py);

                    let orig_gap_non_sep = (combined.pinyin_margin.bottom.max(0)
                        + combined.candidate_margin.top.max(0))
                        as f32;
                    let sep_frac = if orig_gap_non_sep > 0.5 {
                        combined.pinyin_margin.bottom.max(0) as f32 / orig_gap_non_sep
                    } else {
                        0.5
                    };
                    let rem_gap = (eff_gap - sep_h).max(0.0);
                    eff_pm_bot = rem_gap * sep_frac;
                    eff_cm_top = rem_gap - eff_pm_bot;
                } else {
                    let body_h = if show_preedit {
                        line_h + pm_bot + sep_h + cm_top + line_h
                    } else {
                        line_h
                    };
                    let fit = fit_horizontal_frame(
                        bg_sz,
                        96.0,
                        base_art_s,
                        body_h,
                        if show_preedit {
                            combined.pinyin_margin.top
                        } else {
                            combined.candidate_margin.top
                        },
                        combined.candidate_margin.bottom,
                        !show_preedit,
                    );
                    art_scale = fit.art_scale;
                    panel_h = fit.panel_h;
                    body_top_y = fit.body_top_y;
                    eff_pm_bot = pm_bot;
                    eff_cm_top = cm_top;
                }
                overlay_art_scale = art_scale;

                let (ov_right_w, _ov_bot_h) =
                    compute_overlay_reserved_margins(&combined.overlays, style, false, art_scale);

                let nat_w = if bg_sz.valid() {
                    bg_sz.width as f32 * art_scale
                } else {
                    360.0 * art_scale
                };
                let pm_left = combined.pinyin_margin.left as f32 * art_scale;
                let cm_left = combined.candidate_margin.left as f32 * art_scale;
                let raw_cm_right = combined.candidate_margin.right as f32 * art_scale;
                let cm_right = if ov_right_w > 0.0 && raw_cm_right < ov_right_w + 16.0 * art_scale {
                    raw_cm_right + ov_right_w
                } else {
                    raw_cm_right
                };
                let raw_pm_right = combined.pinyin_margin.right as f32 * art_scale;
                let base_pm_right =
                    if ov_right_w > 0.0 && raw_pm_right < ov_right_w + 16.0 * art_scale {
                        raw_pm_right + ov_right_w
                    } else {
                        raw_pm_right
                    };
                let pm_right = base_pm_right.max(cm_right);

                let need_preedit_w = if show_preedit {
                    pm_left + preedit_w + pm_right
                } else {
                    0.0
                };
                let need_cand_w = cm_left + horiz_cands_w + inline_controls_w + cm_right;
                let desired_w = nat_w.max(need_preedit_w).max(need_cand_w);
                layout.width_px = (desired_w.ceil() as i32).clamp(1, max_win_w);
                layout.height_px = (panel_h.ceil() as i32).max(1);

                let (py_top, py_bottom, sep_y) = if show_preedit {
                    let pt = body_top_y;
                    let pb = pt + line_h;
                    let sy = pb + eff_pm_bot;
                    cand_start_y = sy + sep_h + eff_cm_top;
                    (pt, pb, sy)
                } else {
                    cand_start_y = body_top_y;
                    (0.0, 0.0, 0.0)
                };
                cand_start_x = cm_left;

                if bg_sz.valid() {
                    layout.image_panels.push(ImagePanelDraw {
                        image: combined.image.clone(),
                        rect: RectF::new(0.0, 0.0, layout.width_px as f32, layout.height_px as f32),
                        h_slice: combined.horizontal_slice,
                        v_slice: combined.vertical_slice,
                        src_width: bg_sz.width,
                        src_height: bg_sz.height,
                        art_scale,
                        fit_mode: ImageFitMode::NineSlice,
                        image_scale: user_img_scale,
                        image_offset_x: user_off_x,
                        image_offset_y: user_off_y,
                        image_opacity: user_img_opacity,
                        clip_radius_px: 0.0,
                        fill_backdrop_argb: 0,
                        border_argb: 0,
                        border_width_px: 0.0,
                    });
                }

                if show_preedit {
                    let py_right = (layout.width_px as f32 - pm_right).max(pm_left);
                    layout.preedit_rect = RectF::new(pm_left, py_top, py_right, py_bottom);
                    layout.fitted_preedit =
                        tail_fit_preedit(&state.preedit, (py_right - pm_left).max(0.0), measurer);
                }

                if show_preedit && combined.separator.enabled {
                    let sep_l = cm_left.max(combined.separator.left as f32 * art_scale);
                    let sep_r = layout.width_px as f32
                        - cm_right.max(combined.separator.right as f32 * art_scale);
                    if sep_r > sep_l {
                        let csep = parse_col_or(&combined.separator.color, 0);
                        layout.separator = SeparatorDraw {
                            enabled: true,
                            image: combined.separator.image.clone(),
                            rect: RectF::new(sep_l, sep_y, sep_r, sep_y + sep_h),
                            color_argb: if csep != 0 {
                                csep
                            } else if disp_sep != 0 {
                                disp_sep
                            } else {
                                with_alpha(cand_col, 0x55)
                            },
                        };
                    }
                }

                panel_right_margin_x = layout.width_px as f32 - cm_right;
                cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
                cand_clip_bottom = cand_start_y + line_h;
                controls_baseline_y = cand_start_y;

                append_overlays(
                    &mut layout.overlays,
                    &combined.overlays,
                    style,
                    0.0,
                    0.0,
                    layout.width_px as f32,
                    layout.height_px as f32,
                    art_scale,
                );
            }
        } else if is_cover {
            overlay_art_scale = s;
            let (ov_right_w, ov_bot_h) =
                compute_overlay_reserved_margins(&combined.overlays, style, true, s);
            let pm_top = eff_pm.top as f32 * s;
            let pm_left = eff_pm.left as f32 * s;
            let raw_pm_right = eff_pm.right as f32 * s;
            let pm_right = if ov_right_w > 0.0 && raw_pm_right < ov_right_w + 16.0 * s {
                raw_pm_right + ov_right_w
            } else {
                raw_pm_right
            };
            let base_cm_bot = eff_cm.bottom as f32 * s;
            let cm_bot = if ov_bot_h > 0.0 {
                base_cm_bot.max(ov_bot_h + 4.0 * s)
            } else {
                base_cm_bot
            };
            let cm_left = eff_cm.left as f32 * s;
            let raw_cm_right = eff_cm.right as f32 * s;
            let cm_right = if ov_right_w > 0.0 && raw_cm_right < ov_right_w + 16.0 * s {
                raw_cm_right + ov_right_w
            } else {
                raw_cm_right
            };

            let min_w = MIN_VERTICAL_WIDTH_DP * s;
            let need_preedit_w = if show_preedit {
                pm_left + preedit_w + inline_controls_w + pm_right
            } else {
                0.0
            };
            let need_cand_w = cm_left
                + max_single_cand_w
                + (if show_preedit { 0.0 } else { inline_controls_w })
                + cm_right;
            layout.width_px =
                (min_w.max(need_preedit_w).max(need_cand_w).ceil() as i32).clamp(1, max_win_w);

            let py_top = pm_top;
            let py_bottom = if show_preedit { py_top + line_h } else { py_top };
            let sep_y = py_bottom + pm_bot;
            cand_start_x = cm_left;
            cand_start_y = if show_preedit {
                sep_y + sep_h + cm_top
            } else {
                eff_pm.top.max(eff_cm.top) as f32 * s
            };
            let cands_block_h = if measured.is_empty() {
                line_h
            } else {
                measured.len() as f32 * line_h + (measured.len() - 1) as f32 * vert_gap
            };
            layout.height_px = ((cand_start_y + cands_block_h + cm_bot).ceil() as i32).max(1);

            if bg_sz.valid() {
                layout.image_panels.push(ImagePanelDraw {
                    image: combined.image.clone(),
                    rect: RectF::new(0.0, 0.0, layout.width_px as f32, layout.height_px as f32),
                    h_slice: combined.horizontal_slice,
                    v_slice: combined.vertical_slice,
                    src_width: bg_sz.width,
                    src_height: bg_sz.height,
                    art_scale: s,
                    fit_mode: ImageFitMode::Cover,
                    image_scale: user_img_scale,
                    image_offset_x: user_off_x,
                    image_offset_y: user_off_y,
                    image_opacity: user_img_opacity,
                    clip_radius_px: layout.board_radius_px,
                    fill_backdrop_argb: layout.backdrop_argb,
                    border_argb: layout.border_argb,
                    border_width_px: layout.border_width_px,
                });
            }

            if show_preedit {
                let py_right = (layout.width_px as f32 - pm_right - inline_controls_w).max(pm_left);
                layout.preedit_rect = RectF::new(pm_left, py_top, py_right, py_bottom);
                layout.fitted_preedit =
                    tail_fit_preedit(&state.preedit, (py_right - pm_left).max(0.0), measurer);
            }

            if show_preedit && combined.separator.enabled {
                let sep_l = cm_left.max(combined.separator.left as f32 * s);
                let sep_r = layout.width_px as f32
                    - cm_right.max(combined.separator.right as f32 * s);
                if sep_r > sep_l {
                    let csep = parse_col_or(&combined.separator.color, 0);
                    layout.separator = SeparatorDraw {
                        enabled: true,
                        image: combined.separator.image.clone(),
                        rect: RectF::new(sep_l, sep_y, sep_r, sep_y + sep_h),
                        color_argb: if csep != 0 {
                            csep
                        } else if disp_sep != 0 {
                            disp_sep
                        } else {
                            with_alpha(cand_col, 0x55)
                        },
                    };
                }
            }

            panel_right_margin_x = layout.width_px as f32 - cm_right;
            cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
            cand_clip_bottom = (cand_start_y + line_h).max(layout.height_px as f32 - cm_bot);
            controls_baseline_y = if show_preedit { py_top } else { cand_start_y };

            append_overlays(
                &mut layout.overlays,
                &combined.overlays,
                style,
                0.0,
                0.0,
                layout.width_px as f32,
                layout.height_px as f32,
                s,
            );
        } else {
            let v_art_s = s * user_img_scale;
            overlay_art_scale = v_art_s;
            let nat_w = if bg_sz.valid() {
                bg_sz.width as f32 * v_art_s
            } else {
                360.0 * v_art_s
            };
            let nat_h = if bg_sz.valid() {
                bg_sz.height as f32 * v_art_s
            } else {
                96.0 * v_art_s
            };
            let (ov_right_w, ov_bot_h) =
                compute_overlay_reserved_margins(&combined.overlays, style, true, v_art_s);

            let pm_top = effective_vertical_top_margin(bg_sz, combined.pinyin_margin.top, v_art_s);
            let pm_left = combined.pinyin_margin.left as f32 * v_art_s;
            let raw_pm_right = combined.pinyin_margin.right as f32 * v_art_s;
            let pm_right = if ov_right_w > 0.0 && raw_pm_right < ov_right_w + 16.0 * v_art_s {
                raw_pm_right + ov_right_w
            } else {
                raw_pm_right
            };
            let base_cm_bot = effective_vertical_bottom_margin(
                bg_sz,
                combined.pinyin_margin.top,
                combined.candidate_margin.bottom,
                v_art_s,
            );
            let cm_bot = if ov_bot_h > 0.0 {
                base_cm_bot.max(ov_bot_h + 4.0 * v_art_s)
            } else {
                base_cm_bot
            };
            let cm_left = combined.candidate_margin.left as f32 * v_art_s;
            let raw_cm_right = combined.candidate_margin.right as f32 * v_art_s;
            let cm_right = if ov_right_w > 0.0 && raw_cm_right < ov_right_w + 16.0 * v_art_s {
                raw_cm_right + ov_right_w
            } else {
                raw_cm_right
            };

            let need_preedit_w = if show_preedit {
                pm_left + preedit_w + inline_controls_w + pm_right
            } else {
                0.0
            };
            let need_cand_w = cm_left
                + max_single_cand_w
                + (if show_preedit { 0.0 } else { inline_controls_w })
                + cm_right;
            layout.width_px =
                (nat_w.max(need_preedit_w).max(need_cand_w).ceil() as i32).clamp(1, max_win_w);

            let py_top = pm_top;
            let py_bottom = if show_preedit { py_top + line_h } else { py_top };
            let sep_y = py_bottom + pm_bot;
            cand_start_x = cm_left;
            cand_start_y = if show_preedit {
                sep_y + sep_h + cm_top
            } else {
                pm_top
            };
            let cands_block_h = if measured.is_empty() {
                line_h
            } else {
                measured.len() as f32 * line_h + (measured.len() - 1) as f32 * vert_gap
            };
            let desired_h = nat_h.max(cand_start_y + cands_block_h + cm_bot);
            layout.height_px = (desired_h.ceil() as i32).max(1);

            if bg_sz.valid() {
                layout.image_panels.push(ImagePanelDraw {
                    image: combined.image.clone(),
                    rect: RectF::new(0.0, 0.0, layout.width_px as f32, layout.height_px as f32),
                    h_slice: combined.horizontal_slice,
                    v_slice: combined.vertical_slice,
                    src_width: bg_sz.width,
                    src_height: bg_sz.height,
                    art_scale: v_art_s,
                    fit_mode: ImageFitMode::NineSlice,
                    image_scale: user_img_scale,
                    image_offset_x: user_off_x,
                    image_offset_y: user_off_y,
                    image_opacity: user_img_opacity,
                    clip_radius_px: 0.0,
                    fill_backdrop_argb: 0,
                    border_argb: 0,
                    border_width_px: 0.0,
                });
            }

            if show_preedit {
                let py_right = (layout.width_px as f32 - pm_right - inline_controls_w).max(pm_left);
                layout.preedit_rect = RectF::new(pm_left, py_top, py_right, py_bottom);
                layout.fitted_preedit =
                    tail_fit_preedit(&state.preedit, (py_right - pm_left).max(0.0), measurer);
            }

            if show_preedit && combined.separator.enabled {
                let sep_l = cm_left.max(combined.separator.left as f32 * v_art_s);
                let sep_r = layout.width_px as f32
                    - cm_right.max(combined.separator.right as f32 * v_art_s);
                if sep_r > sep_l {
                    let csep = parse_col_or(&combined.separator.color, 0);
                    layout.separator = SeparatorDraw {
                        enabled: true,
                        image: combined.separator.image.clone(),
                        rect: RectF::new(sep_l, sep_y, sep_r, sep_y + sep_h),
                        color_argb: if csep != 0 {
                            csep
                        } else if disp_sep != 0 {
                            disp_sep
                        } else {
                            with_alpha(cand_col, 0x55)
                        },
                    };
                }
            }

            panel_right_margin_x = layout.width_px as f32 - cm_right;
            cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
            cand_clip_bottom = (cand_start_y + line_h).max(layout.height_px as f32 - cm_bot);
            controls_baseline_y = if show_preedit { py_top } else { cand_start_y };

            append_overlays(
                &mut layout.overlays,
                &combined.overlays,
                style,
                0.0,
                0.0,
                layout.width_px as f32,
                layout.height_px as f32,
                v_art_s,
            );
        }
    } else if use_cand_only_split {
        let bg_sz = lookup_image_size(style, &split.candidate_image);
        let is_cover = split.candidate_image_mode == ImageFitMode::Cover;
        let user_img_scale = if is_cover {
            split.candidate_image_scale.clamp(0.2, 5.0)
        } else {
            split.candidate_image_scale.clamp(0.35, 3.0)
        };
        let user_off_x = split.candidate_image_offset_x.clamp(-5.0, 5.0);
        let user_off_y = split.candidate_image_offset_y.clamp(-5.0, 5.0);
        let user_img_opacity = split.candidate_image_opacity.clamp(0.05, 1.0);
        let eff_cm = if is_cover {
            effective_cover_margin(split.candidate_margin, 8, 8, 12, 12)
        } else {
            split.candidate_margin
        };

        if !is_vertical {
            if is_cover {
                overlay_art_scale = s;
                let (ov_right_w, _) =
                    compute_overlay_reserved_margins(&split.overlays, style, false, s);
                let cm_left = eff_cm.left as f32 * s;
                let raw_cm_right = eff_cm.right as f32 * s;
                let cm_right = if ov_right_w > 0.0 && raw_cm_right < ov_right_w + 16.0 * s {
                    raw_cm_right + ov_right_w
                } else {
                    raw_cm_right
                };
                let min_w = MIN_FLOAT_WIDTH_DP * s;
                let need_cand_w = cm_left + horiz_cands_w + inline_controls_w + cm_right;
                layout.width_px = (min_w.max(need_cand_w).ceil() as i32).clamp(1, max_win_w);
                cand_start_x = cm_left;
                cand_start_y = eff_cm.top as f32 * s;
                let cm_bot = eff_cm.bottom as f32 * s;
                layout.height_px = ((cand_start_y + line_h + cm_bot).ceil() as i32).max(1);

                if bg_sz.valid() {
                    layout.image_panels.push(ImagePanelDraw {
                        image: split.candidate_image.clone(),
                        rect: RectF::new(0.0, 0.0, layout.width_px as f32, layout.height_px as f32),
                        h_slice: split.candidate_horizontal_slice,
                        v_slice: split.candidate_vertical_slice,
                        src_width: bg_sz.width,
                        src_height: bg_sz.height,
                        art_scale: s,
                        fit_mode: ImageFitMode::Cover,
                        image_scale: user_img_scale,
                        image_offset_x: user_off_x,
                        image_offset_y: user_off_y,
                        image_opacity: user_img_opacity,
                        clip_radius_px: layout.board_radius_px,
                        fill_backdrop_argb: layout.backdrop_argb,
                        border_argb: layout.border_argb,
                        border_width_px: layout.border_width_px,
                    });
                }

                panel_right_margin_x = layout.width_px as f32 - cm_right;
                cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
                cand_clip_bottom = cand_start_y + line_h;
                controls_baseline_y = cand_start_y;
                append_overlays(
                    &mut layout.overlays,
                    &split.overlays,
                    style,
                    0.0,
                    0.0,
                    layout.width_px as f32,
                    layout.height_px as f32,
                    s,
                );
            } else {
                let fit = fit_horizontal_frame(
                    bg_sz,
                    72.0,
                    s * user_img_scale,
                    line_h,
                    split.candidate_margin.top,
                    split.candidate_margin.bottom,
                    false,
                );
                let art_scale = fit.art_scale;
                overlay_art_scale = art_scale;
                let (ov_right_w, _) =
                    compute_overlay_reserved_margins(&split.overlays, style, false, art_scale);
                let nat_w = if bg_sz.valid() {
                    bg_sz.width as f32 * art_scale
                } else {
                    360.0 * art_scale
                };
                let cm_left = split.candidate_margin.left as f32 * art_scale;
                let raw_cm_right = split.candidate_margin.right as f32 * art_scale;
                let cm_right = if ov_right_w > 0.0 && raw_cm_right < ov_right_w + 16.0 * art_scale {
                    raw_cm_right + ov_right_w
                } else {
                    raw_cm_right
                };
                let need_cand_w = cm_left + horiz_cands_w + inline_controls_w + cm_right;
                layout.width_px = (nat_w.max(need_cand_w).ceil() as i32).clamp(1, max_win_w);
                layout.height_px = (fit.panel_h.ceil() as i32).max(1);
                cand_start_x = cm_left;
                cand_start_y = fit.body_top_y;

                if bg_sz.valid() {
                    layout.image_panels.push(ImagePanelDraw {
                        image: split.candidate_image.clone(),
                        rect: RectF::new(0.0, 0.0, layout.width_px as f32, layout.height_px as f32),
                        h_slice: split.candidate_horizontal_slice,
                        v_slice: split.candidate_vertical_slice,
                        src_width: bg_sz.width,
                        src_height: bg_sz.height,
                        art_scale,
                        fit_mode: ImageFitMode::NineSlice,
                        image_scale: user_img_scale,
                        image_offset_x: user_off_x,
                        image_offset_y: user_off_y,
                        image_opacity: user_img_opacity,
                        clip_radius_px: 0.0,
                        fill_backdrop_argb: 0,
                        border_argb: 0,
                        border_width_px: 0.0,
                    });
                }

                panel_right_margin_x = layout.width_px as f32 - cm_right;
                cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
                cand_clip_bottom = cand_start_y + line_h;
                controls_baseline_y = cand_start_y;
                append_overlays(
                    &mut layout.overlays,
                    &split.overlays,
                    style,
                    0.0,
                    0.0,
                    layout.width_px as f32,
                    layout.height_px as f32,
                    art_scale,
                );
            }
        } else if is_cover {
            overlay_art_scale = s;
            let (ov_right_w, ov_bot_h) =
                compute_overlay_reserved_margins(&split.overlays, style, true, s);
            let cm_top = eff_cm.top as f32 * s;
            let base_cm_bot = eff_cm.bottom as f32 * s;
            let cm_bot = if ov_bot_h > 0.0 {
                base_cm_bot.max(ov_bot_h + 4.0 * s)
            } else {
                base_cm_bot
            };
            let cm_left = eff_cm.left as f32 * s;
            let raw_cm_right = eff_cm.right as f32 * s;
            let cm_right = if ov_right_w > 0.0 && raw_cm_right < ov_right_w + 16.0 * s {
                raw_cm_right + ov_right_w
            } else {
                raw_cm_right
            };
            let min_w = MIN_VERTICAL_WIDTH_DP * s;
            let need_cand_w = cm_left + max_single_cand_w + inline_controls_w + cm_right;
            layout.width_px = (min_w.max(need_cand_w).ceil() as i32).clamp(1, max_win_w);
            cand_start_x = cm_left;
            cand_start_y = cm_top;
            let cands_block_h = if measured.is_empty() {
                line_h
            } else {
                measured.len() as f32 * line_h + (measured.len() - 1) as f32 * vert_gap
            };
            layout.height_px = ((cand_start_y + cands_block_h + cm_bot).ceil() as i32).max(1);

            if bg_sz.valid() {
                layout.image_panels.push(ImagePanelDraw {
                    image: split.candidate_image.clone(),
                    rect: RectF::new(0.0, 0.0, layout.width_px as f32, layout.height_px as f32),
                    h_slice: split.candidate_horizontal_slice,
                    v_slice: split.candidate_vertical_slice,
                    src_width: bg_sz.width,
                    src_height: bg_sz.height,
                    art_scale: s,
                    fit_mode: ImageFitMode::Cover,
                    image_scale: user_img_scale,
                    image_offset_x: user_off_x,
                    image_offset_y: user_off_y,
                    image_opacity: user_img_opacity,
                    clip_radius_px: layout.board_radius_px,
                    fill_backdrop_argb: layout.backdrop_argb,
                    border_argb: layout.border_argb,
                    border_width_px: layout.border_width_px,
                });
            }

            panel_right_margin_x = layout.width_px as f32 - cm_right;
            cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
            cand_clip_bottom = (cand_start_y + line_h).max(layout.height_px as f32 - cm_bot);
            controls_baseline_y = cand_start_y;
            append_overlays(
                &mut layout.overlays,
                &split.overlays,
                style,
                0.0,
                0.0,
                layout.width_px as f32,
                layout.height_px as f32,
                s,
            );
        } else {
            let v_art_s = s * user_img_scale;
            overlay_art_scale = v_art_s;
            let nat_w = if bg_sz.valid() {
                bg_sz.width as f32 * v_art_s
            } else {
                360.0 * v_art_s
            };
            let nat_h = if bg_sz.valid() {
                bg_sz.height as f32 * v_art_s
            } else {
                72.0 * v_art_s
            };
            let (ov_right_w, ov_bot_h) =
                compute_overlay_reserved_margins(&split.overlays, style, true, v_art_s);
            let cm_top = effective_vertical_top_margin(bg_sz, split.candidate_margin.top, v_art_s);
            let base_cm_bot = effective_vertical_bottom_margin(
                bg_sz,
                split.candidate_margin.top,
                split.candidate_margin.bottom,
                v_art_s,
            );
            let cm_bot = if ov_bot_h > 0.0 {
                base_cm_bot.max(ov_bot_h + 4.0 * v_art_s)
            } else {
                base_cm_bot
            };
            let cm_left = split.candidate_margin.left as f32 * v_art_s;
            let raw_cm_right = split.candidate_margin.right as f32 * v_art_s;
            let cm_right = if ov_right_w > 0.0 && raw_cm_right < ov_right_w + 16.0 * v_art_s {
                raw_cm_right + ov_right_w
            } else {
                raw_cm_right
            };
            let need_cand_w = cm_left + max_single_cand_w + inline_controls_w + cm_right;
            layout.width_px = (nat_w.max(need_cand_w).ceil() as i32).clamp(1, max_win_w);
            cand_start_x = cm_left;
            cand_start_y = cm_top;
            let cands_block_h = if measured.is_empty() {
                line_h
            } else {
                measured.len() as f32 * line_h + (measured.len() - 1) as f32 * vert_gap
            };
            layout.height_px =
                (nat_h.max(cand_start_y + cands_block_h + cm_bot).ceil() as i32).max(1);

            if bg_sz.valid() {
                layout.image_panels.push(ImagePanelDraw {
                    image: split.candidate_image.clone(),
                    rect: RectF::new(0.0, 0.0, layout.width_px as f32, layout.height_px as f32),
                    h_slice: split.candidate_horizontal_slice,
                    v_slice: split.candidate_vertical_slice,
                    src_width: bg_sz.width,
                    src_height: bg_sz.height,
                    art_scale: v_art_s,
                    fit_mode: ImageFitMode::NineSlice,
                    image_scale: user_img_scale,
                    image_offset_x: user_off_x,
                    image_offset_y: user_off_y,
                    image_opacity: user_img_opacity,
                    clip_radius_px: 0.0,
                    fill_backdrop_argb: 0,
                    border_argb: 0,
                    border_width_px: 0.0,
                });
            }

            panel_right_margin_x = layout.width_px as f32 - cm_right;
            cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
            cand_clip_bottom = (cand_start_y + line_h).max(layout.height_px as f32 - cm_bot);
            controls_baseline_y = cand_start_y;
            append_overlays(
                &mut layout.overlays,
                &split.overlays,
                style,
                0.0,
                0.0,
                layout.width_px as f32,
                layout.height_px as f32,
                v_art_s,
            );
        }
    } else {
        // Dual split panels
        let py_sz = lookup_image_size(style, &split.pinyin_image);
        let cd_sz = lookup_image_size(style, &split.candidate_image);

        let py_cover = split.pinyin_image_mode == ImageFitMode::Cover;
        let py_user_scale = if py_cover {
            split.pinyin_image_scale.clamp(0.2, 5.0)
        } else {
            split.pinyin_image_scale.clamp(0.35, 3.0)
        };
        let py_off_x = split.pinyin_image_offset_x.clamp(-5.0, 5.0);
        let py_off_y = split.pinyin_image_offset_y.clamp(-5.0, 5.0);
        let py_opacity = split.pinyin_image_opacity.clamp(0.05, 1.0);

        let (py_scale, pm_left, pm_right, py_panel_w, py_panel_h, py_body_top_y) = if py_cover {
            let eff_pm = effective_cover_margin(split.pinyin_margin, 6, 6, 12, 12);
            let pml = eff_pm.left as f32 * s;
            let pmr = eff_pm.right as f32 * s;
            let pw = (140.0 * s)
                .max(pml + preedit_w + pmr)
                .ceil()
                .clamp(1.0, max_win_w as f32);
            let ptop = eff_pm.top as f32 * s;
            let ph = (ptop + line_h + eff_pm.bottom as f32 * s).ceil();
            (s, pml, pmr, pw, ph, ptop)
        } else {
            let py_fit = fit_horizontal_frame(
                py_sz,
                44.0,
                s * py_user_scale,
                line_h,
                split.pinyin_margin.top,
                split.pinyin_margin.bottom,
                false,
            );
            let ps = py_fit.art_scale;
            let pml = split.pinyin_margin.left as f32 * ps;
            let pmr = split.pinyin_margin.right as f32 * ps;
            let py_nat_w = if py_sz.valid() {
                py_sz.width as f32 * ps
            } else {
                240.0 * ps
            };
            let pw = py_nat_w
                .max(pml + preedit_w + pmr)
                .ceil()
                .clamp(1.0, max_win_w as f32);
            (ps, pml, pmr, pw, py_fit.panel_h.ceil(), py_fit.body_top_y)
        };

        let cd_cover = split.candidate_image_mode == ImageFitMode::Cover;
        let cd_user_scale = if cd_cover {
            split.candidate_image_scale.clamp(0.2, 5.0)
        } else {
            split.candidate_image_scale.clamp(0.35, 3.0)
        };
        let cd_off_x = split.candidate_image_offset_x.clamp(-5.0, 5.0);
        let cd_off_y = split.candidate_image_offset_y.clamp(-5.0, 5.0);
        let cd_opacity = split.candidate_image_opacity.clamp(0.05, 1.0);

        let (cd_scale, cd_panel_w, cd_panel_h, cm_left, cm_right, cm_bot, cd_local_start_y) =
            if !is_vertical {
                if cd_cover {
                    let eff_cm = effective_cover_margin(split.candidate_margin, 8, 8, 12, 12);
                    overlay_art_scale = s;
                    let (ov_right_w, _) =
                        compute_overlay_reserved_margins(&split.overlays, style, false, s);
                    let cml = eff_cm.left as f32 * s;
                    let raw_cmr = eff_cm.right as f32 * s;
                    let cmr = if ov_right_w > 0.0 && raw_cmr < ov_right_w + 16.0 * s {
                        raw_cmr + ov_right_w
                    } else {
                        raw_cmr
                    };
                    let pw = (MIN_FLOAT_WIDTH_DP * s)
                        .max(cml + horiz_cands_w + inline_controls_w + cmr)
                        .ceil()
                        .clamp(1.0, max_win_w as f32);
                    let ctop = eff_cm.top as f32 * s;
                    let cbot = eff_cm.bottom as f32 * s;
                    let ph = (ctop + line_h + cbot).ceil();
                    (s, pw, ph, cml, cmr, cbot, ctop)
                } else {
                    let cd_fit = fit_horizontal_frame(
                        cd_sz,
                        64.0,
                        s * cd_user_scale,
                        line_h,
                        split.candidate_margin.top,
                        split.candidate_margin.bottom,
                        false,
                    );
                    let cs = cd_fit.art_scale;
                    overlay_art_scale = cs;
                    let (ov_right_w, _) =
                        compute_overlay_reserved_margins(&split.overlays, style, false, cs);
                    let cml = split.candidate_margin.left as f32 * cs;
                    let raw_cmr = split.candidate_margin.right as f32 * cs;
                    let cmr = if ov_right_w > 0.0 && raw_cmr < ov_right_w + 16.0 * cs {
                        raw_cmr + ov_right_w
                    } else {
                        raw_cmr
                    };
                    let cd_nat_w = if cd_sz.valid() {
                        cd_sz.width as f32 * cs
                    } else {
                        360.0 * cs
                    };
                    let pw = cd_nat_w
                        .max(cml + horiz_cands_w + inline_controls_w + cmr)
                        .ceil()
                        .clamp(1.0, max_win_w as f32);
                    let ph = cd_fit.panel_h.ceil();
                    let cbot = (ph - (cd_fit.body_top_y + line_h)).max(0.0);
                    (cs, pw, ph, cml, cmr, cbot, cd_fit.body_top_y)
                }
            } else if cd_cover {
                let eff_cm = effective_cover_margin(split.candidate_margin, 8, 8, 12, 12);
                overlay_art_scale = s;
                let (ov_right_w, ov_bot_h) =
                    compute_overlay_reserved_margins(&split.overlays, style, true, s);
                let ctop = eff_cm.top as f32 * s;
                let base_cbot = eff_cm.bottom as f32 * s;
                let cbot = if ov_bot_h > 0.0 {
                    base_cbot.max(ov_bot_h + 4.0 * s)
                } else {
                    base_cbot
                };
                let cml = eff_cm.left as f32 * s;
                let raw_cmr = eff_cm.right as f32 * s;
                let cmr = if ov_right_w > 0.0 && raw_cmr < ov_right_w + 16.0 * s {
                    raw_cmr + ov_right_w
                } else {
                    raw_cmr
                };
                let cands_block_h = if measured.is_empty() {
                    line_h
                } else {
                    measured.len() as f32 * line_h + (measured.len() - 1) as f32 * vert_gap
                };
                let pw = (MIN_VERTICAL_WIDTH_DP * s)
                    .max(cml + max_single_cand_w + inline_controls_w + cmr)
                    .ceil()
                    .clamp(1.0, max_win_w as f32);
                let ph = (ctop + cands_block_h + cbot).ceil();
                (s, pw, ph, cml, cmr, cbot, ctop)
            } else {
                let cs = s * cd_user_scale;
                overlay_art_scale = cs;
                let (ov_right_w, ov_bot_h) =
                    compute_overlay_reserved_margins(&split.overlays, style, true, cs);
                let ctop = effective_vertical_top_margin(cd_sz, split.candidate_margin.top, cs);
                let base_cbot = effective_vertical_bottom_margin(
                    cd_sz,
                    split.candidate_margin.top,
                    split.candidate_margin.bottom,
                    cs,
                );
                let cbot = if ov_bot_h > 0.0 {
                    base_cbot.max(ov_bot_h + 4.0 * cs)
                } else {
                    base_cbot
                };
                let cml = split.candidate_margin.left as f32 * cs;
                let raw_cmr = split.candidate_margin.right as f32 * cs;
                let cmr = if ov_right_w > 0.0 && raw_cmr < ov_right_w + 16.0 * cs {
                    raw_cmr + ov_right_w
                } else {
                    raw_cmr
                };
                let cd_nat_w = if cd_sz.valid() {
                    cd_sz.width as f32 * cs
                } else {
                    360.0 * cs
                };
                let cd_nat_h = if cd_sz.valid() {
                    cd_sz.height as f32 * cs
                } else {
                    64.0 * cs
                };
                let cands_block_h = if measured.is_empty() {
                    line_h
                } else {
                    measured.len() as f32 * line_h + (measured.len() - 1) as f32 * vert_gap
                };
                let pw = cd_nat_w
                    .max(cml + max_single_cand_w + inline_controls_w + cmr)
                    .ceil()
                    .clamp(1.0, max_win_w as f32);
                let ph = cd_nat_h.max(ctop + cands_block_h + cbot).ceil();
                (cs, pw, ph, cml, cmr, cbot, ctop)
            };

        let win_gap = split.window_gap as f32 * s;
        layout.width_px = (py_panel_w.max(cd_panel_w).ceil() as i32).max(1);
        layout.height_px = ((py_panel_h + win_gap + cd_panel_h).ceil() as i32).max(1);

        if py_sz.valid() {
            layout.image_panels.push(ImagePanelDraw {
                image: split.pinyin_image.clone(),
                rect: RectF::new(0.0, 0.0, py_panel_w, py_panel_h),
                h_slice: split.pinyin_horizontal_slice,
                v_slice: split.pinyin_vertical_slice,
                src_width: py_sz.width,
                src_height: py_sz.height,
                art_scale: py_scale,
                fit_mode: split.pinyin_image_mode,
                image_scale: py_user_scale,
                image_offset_x: py_off_x,
                image_offset_y: py_off_y,
                image_opacity: py_opacity,
                clip_radius_px: layout.board_radius_px,
                fill_backdrop_argb: layout.backdrop_argb,
                border_argb: layout.border_argb,
                border_width_px: layout.border_width_px,
            });
        }
        let cd_top = py_panel_h + win_gap;
        if cd_sz.valid() {
            layout.image_panels.push(ImagePanelDraw {
                image: split.candidate_image.clone(),
                rect: RectF::new(0.0, cd_top, cd_panel_w, cd_top + cd_panel_h),
                h_slice: split.candidate_horizontal_slice,
                v_slice: split.candidate_vertical_slice,
                src_width: cd_sz.width,
                src_height: cd_sz.height,
                art_scale: cd_scale,
                fit_mode: split.candidate_image_mode,
                image_scale: cd_user_scale,
                image_offset_x: cd_off_x,
                image_offset_y: cd_off_y,
                image_opacity: cd_opacity,
                clip_radius_px: layout.board_radius_px,
                fill_backdrop_argb: layout.backdrop_argb,
                border_argb: layout.border_argb,
                border_width_px: layout.border_width_px,
            });
        }

        let py_right = (py_panel_w - pm_right).max(pm_left);
        layout.preedit_rect = RectF::new(pm_left, py_body_top_y, py_right, py_body_top_y + line_h);
        layout.fitted_preedit =
            tail_fit_preedit(&state.preedit, (py_right - pm_left).max(0.0), measurer);

        cand_start_x = cm_left;
        cand_start_y = cd_top + cd_local_start_y;
        panel_right_margin_x = cd_panel_w - cm_right;
        cand_clip_right = (panel_right_margin_x - inline_controls_w).max(cm_left);
        cand_clip_bottom = (cand_start_y + line_h).max(cd_top + cd_panel_h - cm_bot);
        controls_baseline_y = cand_start_y;

        append_overlays(
            &mut layout.overlays,
            &split.overlays,
            style,
            0.0,
            cd_top,
            cd_panel_w,
            cd_panel_h,
            cd_scale,
        );
    }

    // Controls
    if show_arrows {
        if !arrows_auto_placed {
            let px = prev_spec.x as f32 * overlay_art_scale;
            let py = prev_spec.y as f32 * overlay_art_scale;
            let nx = next_spec.x as f32 * overlay_art_scale;
            let ny = next_spec.y as f32 * overlay_art_scale;
            let btn_scale = overlay_art_scale / s.max(0.01);
            layout.prev_rect = RectF::new(px, py, px + prev_w * btn_scale, py + prev_h * btn_scale);
            layout.next_rect = RectF::new(nx, ny, nx + next_w * btn_scale, ny + next_h * btn_scale);
            if show_lang {
                layout.lang_rect = RectF::new(
                    panel_right_margin_x - lang_w,
                    controls_baseline_y,
                    panel_right_margin_x,
                    controls_baseline_y + line_h,
                );
            }
        } else {
            let mut right = panel_right_margin_x;
            if show_lang {
                layout.lang_rect = RectF::new(
                    right - lang_w,
                    controls_baseline_y,
                    right,
                    controls_baseline_y + line_h,
                );
                right = layout.lang_rect.left - 6.0 * s;
            }
            let center_y = controls_baseline_y + line_h * 0.5;
            layout.next_rect =
                RectF::new(right - next_w, center_y - next_h * 0.5, right, center_y + next_h * 0.5);
            right = layout.next_rect.left - arrow_gap;
            layout.prev_rect =
                RectF::new(right - prev_w, center_y - prev_h * 0.5, right, center_y + prev_h * 0.5);
        }
    } else if show_lang {
        layout.lang_rect = RectF::new(
            panel_right_margin_x - lang_w,
            controls_baseline_y,
            panel_right_margin_x,
            controls_baseline_y + line_h,
        );
    }

    let eff_pill_pad_h = if is_vertical {
        pill_pad_h
    } else {
        pill_pad_h.min((cand_gap * 0.45).max(0.0))
    };
    layout.candidates_clip_rect = RectF::new(
        (cand_start_x - eff_pill_pad_h).max(0.0),
        (cand_start_y - 2.0 * s).max(0.0),
        ((if is_vertical {
            panel_right_margin_x
        } else {
            cand_clip_right
        }) + eff_pill_pad_h)
            .min(layout.width_px as f32),
        (cand_clip_bottom + 2.0 * s).min(layout.height_px as f32),
    );

    let effective_highlight_bg = if cfg.color_pill != 0 {
        cfg.color_pill
    } else {
        disp_hi_bg
    };
    let draw_first_pill = disp.highlight_first_pill
        || effective_highlight_bg != 0
        || (use_combined && !combined.highlight_image.is_empty());

    if !is_vertical {
        let mut x = cand_start_x;
        for (i, mc) in measured.iter().enumerate() {
            if i > 0 && x + mc.total_width > cand_clip_right + 2.0 {
                break;
            }
            let slot_right = (x + mc.total_width).min(cand_clip_right);
            let is_first = mc.index == 0;
            let bounds = RectF::new(
                x - eff_pill_pad_h,
                cand_start_y - 2.0 * s,
                slot_right + eff_pill_pad_h,
                cand_start_y + line_h + 2.0 * s,
            );
            let mut slot = SlotLayout {
                index: mc.index,
                bounds,
                pill_rect: bounds,
                number_label: mc.number_label.clone(),
                text: mc.text.clone(),
                comment: mc.comment.clone(),
                is_bold: is_first && disp.first_bold,
                strong: is_first,
                pill_radius_px: pill_radius,
                text_argb: if is_first { first_col } else { cand_col },
                num_argb: if is_first { first_num_col } else { num_col },
                comment_argb: comment_col,
                ..SlotLayout::default()
            };
            if is_first && draw_first_pill {
                slot.pill_fill_argb = effective_highlight_bg;
                if use_combined && !combined.highlight_image.is_empty() {
                    slot.highlight_image = combined.highlight_image.clone();
                    slot.highlight_slice = combined.highlight_slice;
                }
            }
            let mut cx = x;
            if !mc.number_label.is_empty() {
                slot.number_rect = RectF::new(cx, cand_start_y, cx + mc.number_width + 2.0, cand_start_y + line_h);
                cx += mc.number_width;
            }
            slot.text_rect = RectF::new(
                cx,
                cand_start_y,
                (cx + mc.text_width + 2.0).min(slot_right),
                cand_start_y + line_h,
            );
            if !mc.comment.is_empty() {
                let comment_left = cx + mc.text_width + comment_gap;
                slot.comment_rect = RectF::new(comment_left, cand_start_y, slot_right, cand_start_y + line_h);
            }
            layout.slots.push(slot);
            x += mc.total_width + cand_gap;
        }
    } else {
        let mut y = cand_start_y;
        let controls_share_first_row =
            (controls_baseline_y - cand_start_y).abs() < 1.0 && inline_controls_w > 0.0;
        for (i, mc) in measured.iter().enumerate() {
            let is_first = mc.index == 0;
            let row_right = if i == 0 && controls_share_first_row {
                cand_clip_right
            } else {
                panel_right_margin_x
            };
            let bounds = RectF::new(cand_start_x - pill_pad_h, y - 1.0 * s, row_right, y + line_h + 1.0 * s);
            let mut slot = SlotLayout {
                index: mc.index,
                bounds,
                pill_rect: bounds,
                number_label: mc.number_label.clone(),
                text: mc.text.clone(),
                comment: mc.comment.clone(),
                is_bold: is_first && disp.first_bold,
                strong: is_first,
                pill_radius_px: pill_radius,
                text_argb: if is_first { first_col } else { cand_col },
                num_argb: if is_first { first_num_col } else { num_col },
                comment_argb: comment_col,
                ..SlotLayout::default()
            };
            if is_first && draw_first_pill {
                slot.pill_fill_argb = effective_highlight_bg;
                if use_combined && !combined.highlight_image.is_empty() {
                    slot.highlight_image = combined.highlight_image.clone();
                    slot.highlight_slice = combined.highlight_slice;
                }
            }
            let mut cx = cand_start_x;
            if !mc.number_label.is_empty() {
                slot.number_rect =
                    RectF::new(cx, y, (cx + mc.number_width + 2.0).min(row_right), y + line_h);
                cx += mc.number_width;
            }
            slot.text_rect =
                RectF::new(cx, y, (cx + mc.text_width + 2.0).min(row_right), y + line_h);
            if !mc.comment.is_empty() {
                let comment_left = cx + mc.text_width + comment_gap;
                if comment_left < row_right {
                    slot.comment_rect = RectF::new(comment_left, y, row_right, y + line_h);
                }
            }
            layout.slots.push(slot);
            y += line_h + vert_gap;
        }
    }

    apply_nine_slice_panel_offsets(&mut layout);
    layout
}

pub fn compute_popup_layout_styled(
    state: &PreviewPopupState,
    style: &PopupStyleContext<'_>,
    dpi: u32,
    work_width_px: i32,
    measurer: &dyn TextMeasurer,
) -> PopupLayout {
    if let Some(pkg) = style.package {
        if pkg.has_any_candidate_image() {
            return compute_image_skinned_layout(state, style, dpi, work_width_px, measurer);
        }
    }
    compute_m3_layout(state, style, dpi, work_width_px, measurer)
}

/// Computes the drag reference dimensions `(ref_w_px, ref_h_px)` in layout device pixels
/// for the primary image panel of `layout` so cursor drag deltas map 1:1 to `image_offset_{x,y}`.
pub fn primary_panel_drag_ref_px(layout: &PopupLayout) -> (f32, f32) {
    let Some(panel) = layout.image_panels.last() else {
        return (
            (layout.width_px as f32).max(1.0),
            (layout.height_px as f32).max(1.0),
        );
    };
    if panel.fit_mode == ImageFitMode::Cover && panel.src_width > 0 && panel.src_height > 0 {
        let (l, t, r, b) = compute_cover_image_draw_rect(
            panel.rect.left,
            panel.rect.top,
            panel.rect.right,
            panel.rect.bottom,
            panel.src_width as f32,
            panel.src_height as f32,
            panel.image_scale,
            panel.image_offset_x,
            panel.image_offset_y,
        );
        return ((r - l).max(1.0), (b - t).max(1.0));
    }
    (panel.rect.width().max(1.0), panel.rect.height().max(1.0))
}

#[derive(Debug, Clone)]
pub struct RenderedPreviewFrame {
    pub image: slint::Image,
    pub width_px: u32,
    pub height_px: u32,
    pub logical_w: f32,
    pub logical_h: f32,
    pub drag_ref_w_px: f32,
    pub drag_ref_h_px: f32,
    pub is_animated: bool,
    pub frame_delay_ms: u32,
}

#[derive(Debug, Clone)]
pub struct RenderedStatusBarFrame {
    pub image: slint::Image,
    pub width_px: u32,
    pub height_px: u32,
    pub logical_w: f32,
    pub logical_h: f32,
    pub drag_ref_w_px: f32,
    pub drag_ref_h_px: f32,
    pub is_animated: bool,
    pub frame_delay_ms: u32,
}

#[cfg(windows)]
use crate::skin_package::AnimatedRgbaFrame;

#[cfg(windows)]
#[allow(dead_code)]
struct DecodedAsset {
    frames: Vec<AnimatedRgbaFrame>,
    size: ImageSize,
    /// `(h_slice_start, h_slice_end)` used to compute `size.frame_inner_*`.
    slice_band: (i32, i32),
}

// ============================================================================
// Windows Native Direct2D + DirectWrite Offscreen Preview Renderer
// ============================================================================

#[cfg(windows)]
mod d2d {
    use super::*;
    use std::cell::RefCell;
    use std::ffi::c_void;
    use std::mem::ManuallyDrop;
    use windows::core::{Interface, PCWSTR};
    use windows::Win32::Foundation::RECT;
    use windows::Win32::Graphics::Direct2D::Common::{
        D2D1_ALPHA_MODE_PREMULTIPLIED, D2D1_COLOR_F, D2D1_PIXEL_FORMAT, D2D_RECT_F, D2D_SIZE_U,
    };
    use windows::Win32::Graphics::Direct2D::{
        D2D1CreateFactory, ID2D1Bitmap, ID2D1DCRenderTarget, ID2D1Factory, ID2D1Geometry,
        ID2D1Layer, ID2D1SolidColorBrush, D2D1_ANTIALIAS_MODE_ALIASED,
        D2D1_ANTIALIAS_MODE_PER_PRIMITIVE, D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
        D2D1_BITMAP_PROPERTIES, D2D1_DRAW_TEXT_OPTIONS_CLIP,
        D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT, D2D1_ELLIPSE, D2D1_FACTORY_TYPE_SINGLE_THREADED,
        D2D1_LAYER_OPTIONS_NONE, D2D1_LAYER_PARAMETERS, D2D1_RENDER_TARGET_PROPERTIES,
        D2D1_RENDER_TARGET_TYPE_DEFAULT, D2D1_ROUNDED_RECT, D2D1_TEXT_ANTIALIAS_MODE_GRAYSCALE,
    };
    use windows::Win32::Graphics::DirectWrite::{
        DWriteCreateFactory, IDWriteFactory, IDWriteTextFormat, DWRITE_FACTORY_TYPE_SHARED,
        DWRITE_FONT_STRETCH_NORMAL, DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_WEIGHT,
        DWRITE_FONT_WEIGHT_NORMAL, DWRITE_FONT_WEIGHT_SEMI_BOLD,
        DWRITE_PARAGRAPH_ALIGNMENT_CENTER, DWRITE_TEXT_ALIGNMENT, DWRITE_TEXT_ALIGNMENT_CENTER,
        DWRITE_TEXT_ALIGNMENT_LEADING, DWRITE_WORD_WRAPPING_NO_WRAP,
    };
    use windows::Win32::Graphics::Dxgi::Common::DXGI_FORMAT_B8G8R8A8_UNORM;
    use windows::Win32::Graphics::Gdi::{
        CreateCompatibleDC, CreateDIBSection, DeleteDC, DeleteObject, GetDC, ReleaseDC,
        SelectObject, BITMAPINFO, BITMAPINFOHEADER, BI_RGB, DIB_RGB_COLORS, HBITMAP, HDC, HGDIOBJ,
    };
    use windows_numerics::{Matrix3x2, Vector2};

    const DEFAULT_FONT_FAMILY: &str = "Microsoft YaHei UI";
    const MAX_TILE_DRAWS: i32 = 64;

    fn utf8_to_wide_z(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(std::iter::once(0)).collect()
    }

    fn utf8_to_wide(s: &str) -> Vec<u16> {
        s.encode_utf16().collect()
    }

    fn argb_to_d2d(argb: u32) -> D2D1_COLOR_F {
        D2D1_COLOR_F {
            r: ((argb >> 16) & 0xFF) as f32 / 255.0,
            g: ((argb >> 8) & 0xFF) as f32 / 255.0,
            b: (argb & 0xFF) as f32 / 255.0,
            a: ((argb >> 24) & 0xFF) as f32 / 255.0,
        }
    }

    fn to_d2d_rect(r: RectF) -> D2D_RECT_F {
        D2D_RECT_F {
            left: r.left,
            top: r.top,
            right: r.right,
            bottom: r.bottom,
        }
    }

    struct CachedD2dAsset {
        decoded: DecodedAsset,
        bitmaps: Vec<ID2D1Bitmap>,
        total_duration_ms: u64,
    }

    impl CachedD2dAsset {
        fn frame_at(&self, elapsed_ms: u64) -> Option<&ID2D1Bitmap> {
            if self.bitmaps.is_empty() {
                return None;
            }
            if self.bitmaps.len() == 1 || self.total_duration_ms == 0 {
                return self.bitmaps.first();
            }
            let mut rem = elapsed_ms % self.total_duration_ms;
            for (i, f) in self.decoded.frames.iter().enumerate() {
                let d = f.delay_ms.clamp(20, 5000) as u64;
                if rem < d {
                    return self.bitmaps.get(i).or_else(|| self.bitmaps.first());
                }
                rem -= d;
            }
            self.bitmaps.first()
        }

        fn is_animated(&self) -> bool {
            self.bitmaps.len() > 1 && self.total_duration_ms > 0
        }

        fn first_delay_ms(&self) -> u32 {
            self.decoded
                .frames
                .first()
                .map(|f| f.delay_ms)
                .filter(|&d| d > 0)
                .unwrap_or(100)
                .clamp(30, 500)
        }
    }

    struct DibSurface {
        mem_dc: HDC,
        bmp: HBITMAP,
        old_bmp: HGDIOBJ,
        bits: *mut u8,
        width: i32,
        height: i32,
    }

    impl Default for DibSurface {
        fn default() -> Self {
            Self {
                mem_dc: HDC::default(),
                bmp: HBITMAP::default(),
                old_bmp: HGDIOBJ::default(),
                bits: std::ptr::null_mut(),
                width: 0,
                height: 0,
            }
        }
    }

    impl DibSurface {
        fn ensure_size(&mut self, w: i32, h: i32) -> bool {
            if w <= 0 || h <= 0 {
                return false;
            }
            unsafe {
                if self.mem_dc.0.is_null() {
                    let screen = GetDC(None);
                    self.mem_dc = CreateCompatibleDC(Some(screen));
                    let _ = ReleaseDC(None, screen);
                    if self.mem_dc.0.is_null() {
                        return false;
                    }
                }
                if !self.bmp.0.is_null() && self.width >= w && self.height >= h {
                    return true;
                }
                if !self.bmp.0.is_null() {
                    let _ = SelectObject(self.mem_dc, self.old_bmp);
                    let _ = DeleteObject(self.bmp.into());
                    self.bmp = HBITMAP::default();
                    self.old_bmp = HGDIOBJ::default();
                    self.bits = std::ptr::null_mut();
                    self.width = 0;
                    self.height = 0;
                }
                let alloc_w = ((w + 255) & !255).max(512);
                let alloc_h = ((h + 63) & !63).max(128);
                let bmi = BITMAPINFO {
                    bmiHeader: BITMAPINFOHEADER {
                        biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32,
                        biWidth: alloc_w,
                        biHeight: -alloc_h,
                        biPlanes: 1,
                        biBitCount: 32,
                        biCompression: BI_RGB.0,
                        ..Default::default()
                    },
                    ..Default::default()
                };
                let mut bits_ptr: *mut c_void = std::ptr::null_mut();
                let Ok(bmp) =
                    CreateDIBSection(Some(self.mem_dc), &bmi, DIB_RGB_COLORS, &mut bits_ptr, None, 0)
                else {
                    return false;
                };
                if bmp.0.is_null() || bits_ptr.is_null() {
                    if !bmp.0.is_null() {
                        let _ = DeleteObject(bmp.into());
                    }
                    return false;
                }
                self.old_bmp = SelectObject(self.mem_dc, bmp.into());
                self.bmp = bmp;
                self.bits = bits_ptr as *mut u8;
                self.width = alloc_w;
                self.height = alloc_h;
                true
            }
        }

        fn extract_slint_image(&self, w: u32, h: u32, window_alpha: u8) -> slint::Image {
            if self.bits.is_null() || w == 0 || h == 0 || w as i32 > self.width || h as i32 > self.height
            {
                return slint::Image::default();
            }
            let mut buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::new(w, h);
            let dst = buf.make_mut_bytes();
            let stride_bytes = (self.width as usize) * 4;
            let alpha_u32 = window_alpha as u32;
            unsafe {
                for y in 0..(h as usize) {
                    let row_src = std::slice::from_raw_parts(
                        self.bits.add(y * stride_bytes),
                        (w as usize) * 4,
                    );
                    let row_dst = &mut dst[y * (w as usize) * 4..(y + 1) * (w as usize) * 4];
                    if window_alpha == 255 {
                        for (s, d) in row_src.chunks_exact(4).zip(row_dst.chunks_exact_mut(4)) {
                            // Premultiplied BGRA -> Premultiplied RGBA
                            d[0] = s[2];
                            d[1] = s[1];
                            d[2] = s[0];
                            d[3] = s[3];
                        }
                    } else {
                        for (s, d) in row_src.chunks_exact(4).zip(row_dst.chunks_exact_mut(4)) {
                            d[0] = ((s[2] as u32 * alpha_u32 + 127) / 255) as u8;
                            d[1] = ((s[1] as u32 * alpha_u32 + 127) / 255) as u8;
                            d[2] = ((s[0] as u32 * alpha_u32 + 127) / 255) as u8;
                            d[3] = ((s[3] as u32 * alpha_u32 + 127) / 255) as u8;
                        }
                    }
                }
            }
            slint::Image::from_rgba8_premultiplied(buf)
        }
    }

    impl Drop for DibSurface {
        fn drop(&mut self) {
            unsafe {
                if !self.mem_dc.0.is_null() {
                    if !self.old_bmp.0.is_null() {
                        let _ = SelectObject(self.mem_dc, self.old_bmp);
                    }
                    if !self.bmp.0.is_null() {
                        let _ = DeleteObject(self.bmp.into());
                    }
                    let _ = DeleteDC(self.mem_dc);
                }
            }
        }
    }

    struct DwriteFormats {
        preedit: IDWriteTextFormat,
        cand_normal: IDWriteTextFormat,
        cand_bold: IDWriteTextFormat,
        number: IDWriteTextFormat,
        comment: IDWriteTextFormat,
        control: IDWriteTextFormat,
    }

    struct DwriteMeasurer<'a> {
        factory: &'a IDWriteFactory,
        formats: &'a DwriteFormats,
        width_cache: RefCell<[HashMap<String, f32>; 6]>,
        line_h_cache: RefCell<[f32; 6]>,
    }

    impl<'a> DwriteMeasurer<'a> {
        fn new(factory: &'a IDWriteFactory, formats: &'a DwriteFormats) -> Self {
            Self {
                factory,
                formats,
                width_cache: RefCell::new(std::array::from_fn(|_| HashMap::new())),
                line_h_cache: RefCell::new([0.0; 6]),
            }
        }

        fn fmt_for(&self, role: PopupFontRole) -> &IDWriteTextFormat {
            match role {
                PopupFontRole::Preedit => &self.formats.preedit,
                PopupFontRole::CandidateNormal => &self.formats.cand_normal,
                PopupFontRole::CandidateBold => &self.formats.cand_bold,
                PopupFontRole::Number => &self.formats.number,
                PopupFontRole::Comment => &self.formats.comment,
                PopupFontRole::Control => &self.formats.control,
            }
        }
    }

    impl TextMeasurer for DwriteMeasurer<'_> {
        fn measure_width(&self, utf8: &str, role: PopupFontRole) -> f32 {
            if utf8.is_empty() {
                return 0.0;
            }
            let idx = role as usize;
            if let Some(&w) = self.width_cache.borrow()[idx].get(utf8) {
                return w;
            }
            let wide = utf8_to_wide(utf8);
            if wide.is_empty() {
                return 0.0;
            }
            let fmt = self.fmt_for(role);
            let width = unsafe {
                let Ok(tl) = self.factory.CreateTextLayout(&wide, fmt, 10000.0, 128.0) else {
                    return 0.0;
                };
                let mut tm = Default::default();
                if tl.GetMetrics(&mut tm).is_err() {
                    return 0.0;
                }
                tm.widthIncludingTrailingWhitespace
            };
            self.width_cache.borrow_mut()[idx].insert(utf8.to_string(), width);
            width
        }

        fn measure_line_height(&self, role: PopupFontRole) -> f32 {
            let idx = role as usize;
            let cached = self.line_h_cache.borrow()[idx];
            if cached > 0.0 {
                return cached;
            }
            let sample: [u16; 3] = [0x56FD, b'A' as u16, b'g' as u16]; // "国Ag"
            let fmt = self.fmt_for(role);
            let h = unsafe {
                let Ok(tl) = self.factory.CreateTextLayout(&sample, fmt, 1000.0, 512.0) else {
                    return 0.0;
                };
                let mut tm = Default::default();
                if tl.GetMetrics(&mut tm).is_err() {
                    return 0.0;
                }
                tm.height.max(0.0)
            };
            self.line_h_cache.borrow_mut()[idx] = h;
            h
        }
    }

    pub struct D2dPreviewRenderer {
        d2d_factory: Option<ID2D1Factory>,
        dwrite_factory: Option<IDWriteFactory>,
        dc_target: Option<ID2D1DCRenderTarget>,
        brush: Option<ID2D1SolidColorBrush>,
        clip_layer: Option<ID2D1Layer>,
        dib: DibSurface,
        asset_dir: Option<PathBuf>,
        assets: HashMap<String, CachedD2dAsset>,
        asset_mtimes: HashMap<String, std::time::SystemTime>,
    }

    impl Default for D2dPreviewRenderer {
        fn default() -> Self {
            Self {
                d2d_factory: None,
                dwrite_factory: None,
                dc_target: None,
                brush: None,
                clip_layer: None,
                dib: DibSurface::default(),
                asset_dir: None,
                assets: HashMap::new(),
                asset_mtimes: HashMap::new(),
            }
        }
    }

    impl Drop for D2dPreviewRenderer {
        fn drop(&mut self) {
            self.shutdown();
        }
    }

    impl D2dPreviewRenderer {
        /// Release every Direct2D/DirectWrite/GDI resource while the process is still
        /// fully alive.
        ///
        /// This state is kept alive by thread-local destructors, which Rust runs from
        /// inside `ExitProcess` (after `LdrShutdownProcess`). Releasing the D2D objects
        /// at that point lets `d2d1.dll` raise exception `0x0000087A` while the DLL is
        /// already detaching, and the app dies with an application-error report
        /// (`KERNELBASE.dll`, `0x87a`) right after the settings window is closed.
        /// Releasing them here, before the event loop returns, keeps the teardown in a
        /// healthy process where D2D can handle its own exceptions.
        pub fn shutdown(&mut self) {
            // Release D2D resources strictly before DIB/DC teardown.
            self.assets.clear();
            self.asset_mtimes.clear();
            self.asset_dir = None;
            self.clip_layer = None;
            self.brush = None;
            self.dc_target = None;
            self.d2d_factory = None;
            self.dwrite_factory = None;
            self.dib = DibSurface::default();
        }
    }

    impl D2dPreviewRenderer {
        pub fn invalidate_assets(&mut self) {
            self.assets.clear();
            self.asset_mtimes.clear();
            self.asset_dir = None;
        }

        fn ensure_d2d(&mut self) -> bool {
            unsafe {
                if self.d2d_factory.is_none() {
                    match D2D1CreateFactory::<ID2D1Factory>(D2D1_FACTORY_TYPE_SINGLE_THREADED, None)
                    {
                        Ok(f) => self.d2d_factory = Some(f),
                        Err(_) => return false,
                    }
                }
                if self.dwrite_factory.is_none() {
                    match DWriteCreateFactory::<IDWriteFactory>(DWRITE_FACTORY_TYPE_SHARED) {
                        Ok(f) => self.dwrite_factory = Some(f),
                        Err(_) => return false,
                    }
                }
                if self.dc_target.is_none() {
                    let props = D2D1_RENDER_TARGET_PROPERTIES {
                        r#type: D2D1_RENDER_TARGET_TYPE_DEFAULT,
                        pixelFormat: D2D1_PIXEL_FORMAT {
                            format: DXGI_FORMAT_B8G8R8A8_UNORM,
                            alphaMode: D2D1_ALPHA_MODE_PREMULTIPLIED,
                        },
                        dpiX: 96.0,
                        dpiY: 96.0,
                        ..Default::default()
                    };
                    let Some(factory) = self.d2d_factory.as_ref() else {
                        return false;
                    };
                    match factory.CreateDCRenderTarget(&props) {
                        Ok(rt) => {
                            rt.SetTextAntialiasMode(D2D1_TEXT_ANTIALIAS_MODE_GRAYSCALE);
                            self.clip_layer = None;
                            self.brush = None;
                            self.assets.clear();
                            self.asset_mtimes.clear();
                            self.dc_target = Some(rt);
                        }
                        Err(_) => return false,
                    }
                }
                if self.brush.is_none() {
                    let Some(rt) = self.dc_target.as_ref() else {
                        return false;
                    };
                    match rt.CreateSolidColorBrush(
                        &D2D1_COLOR_F {
                            r: 0.0,
                            g: 0.0,
                            b: 0.0,
                            a: 1.0,
                        },
                        None,
                    ) {
                        Ok(b) => self.brush = Some(b),
                        Err(_) => return false,
                    }
                }
                if self.clip_layer.is_none() {
                    if let Some(rt) = self.dc_target.as_ref() {
                        self.clip_layer = rt.CreateLayer(None).ok();
                    }
                }
                true
            }
        }

        fn make_text_format(
            dw: &IDWriteFactory,
            family: &str,
            size_dip: f32,
            weight: DWRITE_FONT_WEIGHT,
            align: DWRITE_TEXT_ALIGNMENT,
        ) -> Option<IDWriteTextFormat> {
            let fam_w = utf8_to_wide_z(family);
            let loc_w = utf8_to_wide_z("zh-CN");
            let sz = size_dip.max(1.0);
            let fmt = unsafe {
                dw.CreateTextFormat(
                    PCWSTR(fam_w.as_ptr()),
                    None,
                    weight,
                    DWRITE_FONT_STYLE_NORMAL,
                    DWRITE_FONT_STRETCH_NORMAL,
                    sz,
                    PCWSTR(loc_w.as_ptr()),
                )
                .or_else(|_| {
                    let def_w = utf8_to_wide_z(DEFAULT_FONT_FAMILY);
                    dw.CreateTextFormat(
                        PCWSTR(def_w.as_ptr()),
                        None,
                        weight,
                        DWRITE_FONT_STYLE_NORMAL,
                        DWRITE_FONT_STRETCH_NORMAL,
                        sz,
                        PCWSTR(loc_w.as_ptr()),
                    )
                })
                .ok()?
            };
            unsafe {
                let _ = fmt.SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
                let _ = fmt.SetTextAlignment(align);
                let _ = fmt.SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
            }
            Some(fmt)
        }

        fn build_formats(
            &self,
            skin: &SkinTokens,
            cfg: &SkinConfig,
            pkg: Option<&SkinPackage>,
            dpi: u32,
        ) -> Option<DwriteFormats> {
            let dw = self.dwrite_factory.as_ref()?;
            let dpi_scale = dpi.max(96) as f32 / 96.0;
            let user_scale = cfg.scale_pct.clamp(50, 150) as f32 / 100.0;
            let scale = dpi_scale * user_scale;
            let is_image_skinned = pkg.map(|p| p.has_any_candidate_image()).unwrap_or(false);

            let mut font_ch = DEFAULT_FONT_FAMILY.to_string();
            let mut font_en = DEFAULT_FONT_FAMILY.to_string();
            if let Some(p) = pkg {
                if !p.display.font_ch.trim().is_empty() {
                    font_ch = p.display.font_ch.clone();
                }
                if !p.display.font_en.trim().is_empty() {
                    font_en = p.display.font_en.clone();
                } else {
                    font_en = font_ch.clone();
                }
            }
            if !cfg.font_ch.trim().is_empty() {
                font_ch = cfg.font_ch.clone();
                if cfg.font_en.trim().is_empty() {
                    font_en = font_ch.clone();
                }
            }
            if !cfg.font_en.trim().is_empty() {
                font_en = cfg.font_en.clone();
            }
            if font_ch.is_empty() {
                font_ch = DEFAULT_FONT_FAMILY.to_string();
            }
            if font_en.is_empty() {
                font_en = font_ch.clone();
            }

            if is_image_skinned {
                let p = pkg.unwrap();
                let base_px =
                    (if cfg.font_size > 0 { cfg.font_size } else { p.display.font_size }) as f32;
                let cand_px = base_px * scale;
                let preedit_px = base_px * scale;
                let num_px = base_px * scale;
                let comment_px = (base_px * 0.72).max(10.0) * scale;
                let ctrl_px = (base_px * 0.90).max(11.0) * scale;
                return Some(DwriteFormats {
                    preedit: Self::make_text_format(
                        dw,
                        &font_en,
                        preedit_px,
                        DWRITE_FONT_WEIGHT_NORMAL,
                        DWRITE_TEXT_ALIGNMENT_LEADING,
                    )?,
                    cand_normal: Self::make_text_format(
                        dw,
                        &font_ch,
                        cand_px,
                        DWRITE_FONT_WEIGHT_NORMAL,
                        DWRITE_TEXT_ALIGNMENT_LEADING,
                    )?,
                    cand_bold: Self::make_text_format(
                        dw,
                        &font_ch,
                        cand_px,
                        DWRITE_FONT_WEIGHT_SEMI_BOLD,
                        DWRITE_TEXT_ALIGNMENT_LEADING,
                    )?,
                    number: Self::make_text_format(
                        dw,
                        &font_en,
                        num_px,
                        DWRITE_FONT_WEIGHT_NORMAL,
                        DWRITE_TEXT_ALIGNMENT_LEADING,
                    )?,
                    comment: Self::make_text_format(
                        dw,
                        &font_en,
                        comment_px,
                        DWRITE_FONT_WEIGHT_NORMAL,
                        DWRITE_TEXT_ALIGNMENT_LEADING,
                    )?,
                    control: Self::make_text_format(
                        dw,
                        &font_ch,
                        ctrl_px,
                        DWRITE_FONT_WEIGHT_NORMAL,
                        DWRITE_TEXT_ALIGNMENT_CENTER,
                    )?,
                });
            }

            let m = skin.metrics;
            let font_scale = m.font_scale.clamp(0.7, 1.6);
            let base_cand_sp = if cfg.font_size > 0 {
                cfg.font_size as f32
            } else {
                m.effective_candidate_sp()
            };
            let preedit_sp = if cfg.font_size > 0 {
                (base_cand_sp * 0.82).max(11.0)
            } else {
                m.preedit_text_sp * font_scale
            };
            let num_sp = if cfg.font_size > 0 {
                (base_cand_sp * 0.72).max(10.0)
            } else {
                m.number_text_sp * font_scale
            };
            let ctrl_sp = if cfg.font_size > 0 {
                (base_cand_sp * 0.88).max(11.0)
            } else {
                m.control_text_sp * font_scale
            };

            Some(DwriteFormats {
                preedit: Self::make_text_format(
                    dw,
                    &font_en,
                    preedit_sp * scale,
                    DWRITE_FONT_WEIGHT_NORMAL,
                    DWRITE_TEXT_ALIGNMENT_LEADING,
                )?,
                cand_normal: Self::make_text_format(
                    dw,
                    &font_ch,
                    base_cand_sp * scale,
                    DWRITE_FONT_WEIGHT_NORMAL,
                    DWRITE_TEXT_ALIGNMENT_LEADING,
                )?,
                cand_bold: Self::make_text_format(
                    dw,
                    &font_ch,
                    base_cand_sp * scale,
                    DWRITE_FONT_WEIGHT_SEMI_BOLD,
                    DWRITE_TEXT_ALIGNMENT_LEADING,
                )?,
                number: Self::make_text_format(
                    dw,
                    &font_en,
                    num_sp * scale,
                    DWRITE_FONT_WEIGHT_NORMAL,
                    DWRITE_TEXT_ALIGNMENT_LEADING,
                )?,
                comment: Self::make_text_format(
                    dw,
                    &font_en,
                    base_cand_sp * m.comment_scale * scale,
                    DWRITE_FONT_WEIGHT_NORMAL,
                    DWRITE_TEXT_ALIGNMENT_LEADING,
                )?,
                control: Self::make_text_format(
                    dw,
                    &font_ch,
                    ctrl_sp * scale,
                    DWRITE_FONT_WEIGHT_NORMAL,
                    DWRITE_TEXT_ALIGNMENT_CENTER,
                )?,
            })
        }

        fn upload_rgba_bitmap(rt: &ID2D1DCRenderTarget, img: &image::RgbaImage) -> Option<ID2D1Bitmap> {
            let (w, h) = img.dimensions();
            if w == 0 || h == 0 {
                return None;
            }
            let mut bgra = vec![0u8; (w as usize) * (h as usize) * 4];
            for (src, dst) in img.as_raw().chunks_exact(4).zip(bgra.chunks_exact_mut(4)) {
                let a = src[3] as u32;
                dst[0] = ((src[2] as u32 * a + 127) / 255) as u8;
                dst[1] = ((src[1] as u32 * a + 127) / 255) as u8;
                dst[2] = ((src[0] as u32 * a + 127) / 255) as u8;
                dst[3] = src[3];
            }
            let props = D2D1_BITMAP_PROPERTIES {
                pixelFormat: D2D1_PIXEL_FORMAT {
                    format: DXGI_FORMAT_B8G8R8A8_UNORM,
                    alphaMode: D2D1_ALPHA_MODE_PREMULTIPLIED,
                },
                dpiX: 96.0,
                dpiY: 96.0,
            };
            unsafe {
                rt.CreateBitmap(
                    D2D_SIZE_U {
                        width: w,
                        height: h,
                    },
                    Some(bgra.as_ptr() as *const c_void),
                    w * 4,
                    &props,
                )
                .ok()
            }
        }

        fn ensure_asset_loaded(
            &mut self,
            skin_dir: &Path,
            rel: &str,
            panel_h_slice: Option<SliceAxis>,
        ) {
            if rel.trim().is_empty() {
                return;
            }
            if self.asset_dir.as_deref() != Some(skin_dir) {
                self.assets.clear();
                self.asset_mtimes.clear();
                self.asset_dir = Some(skin_dir.to_path_buf());
            }
            let Some(full_path) = safe_asset_path(skin_dir, rel) else {
                return;
            };
            let mtime = std::fs::metadata(&full_path)
                .and_then(|m| m.modified())
                .ok();
            let desired_band = panel_h_slice
                .map(|sl| (sl.start, sl.end))
                .unwrap_or((-1, -1));

            if let Some(existing) = self.assets.get_mut(rel) {
                let same_mtime = match (mtime, self.asset_mtimes.get(rel).copied()) {
                    (Some(a), Some(b)) => a == b,
                    (None, None) => true,
                    _ => false,
                };
                if same_mtime {
                    if let Some(sl) = panel_h_slice {
                        if existing.decoded.slice_band != desired_band {
                            if let Some(first) = existing.decoded.frames.first() {
                                let (it, ib) = detect_frame_inner_vertical_bounds(&first.image, sl);
                                existing.decoded.size.frame_inner_top = it as i32;
                                existing.decoded.size.frame_inner_bottom = ib as i32;
                                existing.decoded.slice_band = desired_band;
                            }
                        }
                    }
                    return;
                }
            }

            let frames = load_animated_rgba_frames(&full_path, 48);
            let Some(first) = frames.first() else {
                return;
            };
            let (w, h) = first.image.dimensions();
            let (mut o_l, mut o_t, mut o_r, mut o_b) = (w, h, 0u32, 0u32);
            let mut found_op = false;
            for f in &frames {
                let (fl, ft, fr, fb) = detect_opaque_bounds(&f.image);
                if fr > fl && fb > ft {
                    o_l = o_l.min(fl);
                    o_t = o_t.min(ft);
                    o_r = o_r.max(fr);
                    o_b = o_b.max(fb);
                    found_op = true;
                }
            }
            if !found_op {
                o_l = 0;
                o_t = 0;
                o_r = w;
                o_b = h;
            }
            let (fi_top, fi_bot) = if let Some(sl) = panel_h_slice {
                let (it, ib) = detect_frame_inner_vertical_bounds(&first.image, sl);
                (it as i32, ib as i32)
            } else {
                (0, 0)
            };

            let Some(rt) = self.dc_target.as_ref() else {
                return;
            };
            let mut bitmaps = Vec::with_capacity(frames.len());
            let mut total_dur = 0u64;
            for f in &frames {
                if let Some(bmp) = Self::upload_rgba_bitmap(rt, &f.image) {
                    bitmaps.push(bmp);
                    if frames.len() > 1 {
                        total_dur += f.delay_ms.clamp(20, 5000) as u64;
                    }
                }
            }
            if bitmaps.is_empty() {
                return;
            }
            let size = ImageSize {
                width: w as i32,
                height: h as i32,
                opaque_left: o_l as i32,
                opaque_top: o_t as i32,
                opaque_right: o_r as i32,
                opaque_bottom: o_b as i32,
                frame_inner_top: fi_top,
                frame_inner_bottom: fi_bot,
            };
            if let Some(mt) = mtime {
                self.asset_mtimes.insert(rel.to_string(), mt);
            }
            self.assets.insert(
                rel.to_string(),
                CachedD2dAsset {
                    decoded: DecodedAsset {
                        frames,
                        size,
                        slice_band: desired_band,
                    },
                    bitmaps,
                    total_duration_ms: total_dur,
                },
            );
        }

        fn ensure_package_assets(&mut self, skin_dir: &Path, pkg: &SkinPackage) {
            let mut load_c = |sc: &CombinedScheme| {
                if !sc.image.is_empty() {
                    self.ensure_asset_loaded(skin_dir, &sc.image, Some(sc.horizontal_slice));
                }
                self.ensure_asset_loaded(skin_dir, &sc.separator.image, None);
                self.ensure_asset_loaded(skin_dir, &sc.prev_page.image, None);
                self.ensure_asset_loaded(skin_dir, &sc.next_page.image, None);
                self.ensure_asset_loaded(skin_dir, &sc.highlight_image, None);
                for ov in &sc.overlays {
                    self.ensure_asset_loaded(skin_dir, &ov.image, None);
                }
            };
            load_c(&pkg.horizontal_combined);
            load_c(&pkg.vertical_combined);

            let mut load_s = |sc: &SplitScheme| {
                if !sc.pinyin_image.is_empty() {
                    self.ensure_asset_loaded(
                        skin_dir,
                        &sc.pinyin_image,
                        Some(sc.pinyin_horizontal_slice),
                    );
                }
                if !sc.candidate_image.is_empty() {
                    self.ensure_asset_loaded(
                        skin_dir,
                        &sc.candidate_image,
                        Some(sc.candidate_horizontal_slice),
                    );
                }
                self.ensure_asset_loaded(skin_dir, &sc.prev_page.image, None);
                self.ensure_asset_loaded(skin_dir, &sc.next_page.image, None);
                for ov in &sc.overlays {
                    self.ensure_asset_loaded(skin_dir, &ov.image, None);
                }
            };
            load_s(&pkg.horizontal_split);
            load_s(&pkg.vertical_split);
        }

        fn ensure_statusbar_assets(&mut self, skin_dir: &Path, pkg: &SkinPackage) {
            let sb = &pkg.status_bar;
            if !sb.image.is_empty() {
                self.ensure_asset_loaded(skin_dir, &sb.image, None);
            }
            for btn in &sb.buttons {
                let idx = match btn.role.as_str() {
                    "fan_jian" | "quan_ban" if btn.images.len() > 1 => 1,
                    _ => 0,
                };
                if let Some(rel) = btn.images.get(idx).or_else(|| btn.images.first()) {
                    self.ensure_asset_loaded(skin_dir, rel, None);
                }
            }
            for ov in &sb.overlays {
                self.ensure_asset_loaded(skin_dir, &ov.image, None);
            }
        }

        fn draw_region(
            rt: &ID2D1DCRenderTarget,
            bmp: &ID2D1Bitmap,
            sx: f32,
            sy: f32,
            sw: f32,
            sh: f32,
            dx: f32,
            dy: f32,
            dw: f32,
            dh: f32,
            h_mode: SliceMode,
            v_mode: SliceMode,
            scale: f32,
            opacity: f32,
        ) {
            if sw <= 0.0 || sh <= 0.0 || dw <= 0.0 || dh <= 0.0 {
                return;
            }
            let op = opacity.clamp(0.05, 1.0);
            let eff_h = if h_mode == SliceMode::Tile && sw <= 1.5 {
                SliceMode::Stretch
            } else {
                h_mode
            };
            let eff_v = if v_mode == SliceMode::Tile && sh <= 1.5 {
                SliceMode::Stretch
            } else {
                v_mode
            };
            let tile_w = if eff_h == SliceMode::Tile {
                (sw * scale).round().max(1.0)
            } else {
                dw
            };
            let tile_h = if eff_v == SliceMode::Tile {
                (sh * scale).round().max(1.0)
            } else {
                dh
            };
            let tiles_x = if eff_h == SliceMode::Tile {
                ((dw / tile_w).ceil() as i32).max(1)
            } else {
                1
            };
            let tiles_y = if eff_v == SliceMode::Tile {
                ((dh / tile_h).ceil() as i32).max(1)
            } else {
                1
            };
            unsafe {
                if (eff_h == SliceMode::Stretch && eff_v == SliceMode::Stretch)
                    || (tiles_x * tiles_y > MAX_TILE_DRAWS)
                {
                    let src_rc = D2D_RECT_F {
                        left: sx,
                        top: sy,
                        right: sx + sw,
                        bottom: sy + sh,
                    };
                    let dst_rc = D2D_RECT_F {
                        left: dx,
                        top: dy,
                        right: dx + dw,
                        bottom: dy + dh,
                    };
                    rt.DrawBitmap(
                        bmp,
                        Some(&dst_rc),
                        op,
                        D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                        Some(&src_rc),
                    );
                    return;
                }
                let dx_end = dx + dw;
                let dy_end = dy + dh;
                let mut cur_y = dy;
                while cur_y < dy_end - 0.5 {
                    let next_y = if eff_v == SliceMode::Tile {
                        (cur_y + tile_h).min(dy_end)
                    } else {
                        dy_end
                    };
                    let step_h = next_y - cur_y;
                    let src_step_h = if eff_v == SliceMode::Tile {
                        (sh * (step_h / tile_h)).min(sh)
                    } else {
                        sh
                    };
                    let mut cur_x = dx;
                    while cur_x < dx_end - 0.5 {
                        let next_x = if eff_h == SliceMode::Tile {
                            (cur_x + tile_w).min(dx_end)
                        } else {
                            dx_end
                        };
                        let step_w = next_x - cur_x;
                        let src_step_w = if eff_h == SliceMode::Tile {
                            (sw * (step_w / tile_w)).min(sw)
                        } else {
                            sw
                        };
                        let src_rc = D2D_RECT_F {
                            left: sx,
                            top: sy,
                            right: sx + src_step_w,
                            bottom: sy + src_step_h,
                        };
                        let dst_rc = D2D_RECT_F {
                            left: cur_x,
                            top: cur_y,
                            right: next_x,
                            bottom: next_y,
                        };
                        rt.DrawBitmap(
                            bmp,
                            Some(&dst_rc),
                            op,
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                            Some(&src_rc),
                        );
                        cur_x = next_x;
                    }
                    cur_y = next_y;
                }
            }
        }

        fn draw_nine_slice(
            rt: &ID2D1DCRenderTarget,
            bmp: &ID2D1Bitmap,
            dst_rect: RectF,
            h_slice: SliceAxis,
            v_slice: SliceAxis,
            scale: f32,
            opacity: f32,
        ) {
            if dst_rect.empty() {
                return;
            }
            let bmp_sz = unsafe { bmp.GetSize() };
            let sw = bmp_sz.width;
            let sh = bmp_sz.height;
            if sw <= 0.0 || sh <= 0.0 {
                return;
            }
            let mut sl = h_slice.start.max(0) as f32;
            let mut sr = h_slice.end.max(0) as f32;
            if sl + sr >= sw && (sl + sr) > 0.0 {
                let k = (sw - 1.0).max(0.0) / (sl + sr);
                sl *= k;
                sr *= k;
            }
            let mut st = v_slice.start.max(0) as f32;
            let mut sb = v_slice.end.max(0) as f32;
            if st + sb >= sh && (st + sb) > 0.0 {
                let k = (sh - 1.0).max(0.0) / (st + sb);
                st *= k;
                sb *= k;
            }
            let x0 = dst_rect.left.floor();
            let y0 = dst_rect.top.floor();
            let x3 = dst_rect.right.ceil();
            let y3 = dst_rect.bottom.ceil();
            let dw = (x3 - x0).max(0.0);
            let dh = (y3 - y0).max(0.0);

            let dl = (sl * scale).round().min(dw);
            let dr = (sr * scale).round().min((dw - dl).max(0.0));
            let dt = (st * scale).round().min(dh);
            let db = (sb * scale).round().min((dh - dt).max(0.0));

            let smw = (sw - sl - sr).max(0.0);
            let smh = (sh - st - sb).max(0.0);
            let dmw = (dw - dl - dr).max(0.0);
            let dmh = (dh - dt - db).max(0.0);

            unsafe {
                let prev_aa = rt.GetAntialiasMode();
                rt.SetAntialiasMode(D2D1_ANTIALIAS_MODE_ALIASED);

                Self::draw_region(rt, bmp, 0.0, 0.0, sl, st, x0, y0, dl, dt, SliceMode::Stretch, SliceMode::Stretch, scale, opacity);
                Self::draw_region(rt, bmp, sw - sr, 0.0, sr, st, x3 - dr, y0, dr, dt, SliceMode::Stretch, SliceMode::Stretch, scale, opacity);
                Self::draw_region(rt, bmp, 0.0, sh - sb, sl, sb, x0, y3 - db, dl, db, SliceMode::Stretch, SliceMode::Stretch, scale, opacity);
                Self::draw_region(rt, bmp, sw - sr, sh - sb, sr, sb, x3 - dr, y3 - db, dr, db, SliceMode::Stretch, SliceMode::Stretch, scale, opacity);

                Self::draw_region(rt, bmp, sl, 0.0, smw, st, x0 + dl, y0, dmw, dt, h_slice.mode, SliceMode::Stretch, scale, opacity);
                Self::draw_region(rt, bmp, sl, sh - sb, smw, sb, x0 + dl, y3 - db, dmw, db, h_slice.mode, SliceMode::Stretch, scale, opacity);

                Self::draw_region(rt, bmp, 0.0, st, sl, smh, x0, y0 + dt, dl, dmh, SliceMode::Stretch, v_slice.mode, scale, opacity);
                Self::draw_region(rt, bmp, sw - sr, st, sr, smh, x3 - dr, y0 + dt, dr, dmh, SliceMode::Stretch, v_slice.mode, scale, opacity);

                Self::draw_region(rt, bmp, sl, st, smw, smh, x0 + dl, y0 + dt, dmw, dmh, h_slice.mode, v_slice.mode, scale, opacity);

                rt.SetAntialiasMode(prev_aa);
            }
        }

        fn draw_cover_panel(
            factory: &ID2D1Factory,
            rt: &ID2D1DCRenderTarget,
            brush: &ID2D1SolidColorBrush,
            clip_layer: Option<&ID2D1Layer>,
            bmp: Option<&ID2D1Bitmap>,
            panel: &ImagePanelDraw,
        ) {
            if panel.rect.empty() {
                return;
            }
            let radius = panel.clip_radius_px.max(0.0);
            let panel_d2d = to_d2d_rect(panel.rect);
            let rounded = D2D1_ROUNDED_RECT {
                rect: panel_d2d,
                radiusX: radius,
                radiusY: radius,
            };

            unsafe {
                let mut pushed_layer = false;
                let mut kept_geo: Option<ID2D1Geometry> = None;
                if radius > 0.0 {
                    if let Some(layer) = clip_layer {
                        if let Ok(rgeo) = factory.CreateRoundedRectangleGeometry(&rounded) {
                            if let Ok(geo) = rgeo.cast::<ID2D1Geometry>() {
                                let lp = D2D1_LAYER_PARAMETERS {
                                    contentBounds: panel_d2d,
                                    geometricMask: ManuallyDrop::new(Some(geo.clone())),
                                    maskAntialiasMode: D2D1_ANTIALIAS_MODE_PER_PRIMITIVE,
                                    maskTransform: Matrix3x2::identity(),
                                    opacity: 1.0,
                                    opacityBrush: ManuallyDrop::new(None),
                                    layerOptions: D2D1_LAYER_OPTIONS_NONE,
                                };
                                rt.PushLayer(&lp, layer);
                                // Drop the extra COM ref held inside `ManuallyDrop` after PushLayer returns.
                                let _ = ManuallyDrop::into_inner(lp.geometricMask);
                                kept_geo = Some(geo);
                                pushed_layer = true;
                            }
                        }
                    }
                }
                if !pushed_layer {
                    rt.PushAxisAlignedClip(&panel_d2d, D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
                }

                if ((panel.fill_backdrop_argb >> 24) & 0xFF) > 0 {
                    brush.SetColor(&argb_to_d2d(panel.fill_backdrop_argb));
                    rt.FillRectangle(&panel_d2d, brush);
                }

                if let Some(b) = bmp {
                    let bsz = b.GetSize();
                    let (dl, dt, dr, db) = compute_cover_image_draw_rect(
                        panel.rect.left,
                        panel.rect.top,
                        panel.rect.right,
                        panel.rect.bottom,
                        bsz.width,
                        bsz.height,
                        panel.image_scale,
                        panel.image_offset_x,
                        panel.image_offset_y,
                    );
                    let dst = D2D_RECT_F {
                        left: dl,
                        top: dt,
                        right: dr,
                        bottom: db,
                    };
                    rt.DrawBitmap(
                        b,
                        Some(&dst),
                        panel.image_opacity.clamp(0.05, 1.0),
                        D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                        None,
                    );
                }

                if pushed_layer {
                    rt.PopLayer();
                } else {
                    rt.PopAxisAlignedClip();
                }
                drop(kept_geo);

                if ((panel.border_argb >> 24) & 0xFF) > 0 && panel.border_width_px > 0.0 {
                    let half = panel.border_width_px * 0.5;
                    let br = (radius - half).max(0.0);
                    let border_rc = D2D1_ROUNDED_RECT {
                        rect: D2D_RECT_F {
                            left: panel.rect.left + half,
                            top: panel.rect.top + half,
                            right: panel.rect.right - half,
                            bottom: panel.rect.bottom - half,
                        },
                        radiusX: br,
                        radiusY: br,
                    };
                    brush.SetColor(&argb_to_d2d(panel.border_argb));
                    rt.DrawRoundedRectangle(&border_rc, brush, panel.border_width_px, None);
                }
            }
        }

        fn draw_text(
            rt: &ID2D1DCRenderTarget,
            brush: &ID2D1SolidColorBrush,
            text: &str,
            fmt: &IDWriteTextFormat,
            rect: RectF,
            argb: u32,
            shadow_argb: u32,
            scale: f32,
        ) {
            if text.is_empty() || rect.empty() {
                return;
            }
            let wide = utf8_to_wide(text);
            if wide.is_empty() {
                return;
            }
            let opts = D2D1_DRAW_TEXT_OPTIONS_CLIP | D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT;
            unsafe {
                if ((shadow_argb >> 24) & 0xFF) > 0 {
                    let off = scale.max(1.0);
                    let shadow_rc = D2D_RECT_F {
                        left: rect.left + off,
                        top: rect.top + off,
                        right: rect.right + off,
                        bottom: rect.bottom + off,
                    };
                    brush.SetColor(&argb_to_d2d(shadow_argb));
                    rt.DrawText(&wide, fmt, &shadow_rc, brush, opts, Default::default());
                }
                brush.SetColor(&argb_to_d2d(argb));
                let rc = to_d2d_rect(rect);
                rt.DrawText(&wide, fmt, &rc, brush, opts, Default::default());
            }
        }

        pub fn render_popup(
            &mut self,
            state: &PreviewPopupState,
            skin: &SkinTokens,
            cfg: &SkinConfig,
            pkg_and_dir: Option<(&SkinPackage, &Path)>,
            dpi: u32,
            elapsed_ms: u64,
        ) -> Option<RenderedPreviewFrame> {
            if !self.ensure_d2d() {
                return None;
            }
            let safe_dpi = dpi.clamp(96, 288);
            let dpi_scale = safe_dpi as f32 / 96.0;

            if let Some((pkg, dir)) = pkg_and_dir {
                self.ensure_package_assets(dir, pkg);
            }
            let image_sizes: HashMap<String, ImageSize> = self
                .assets
                .iter()
                .map(|(k, v)| (k.clone(), v.decoded.size))
                .collect();

            let pkg_opt = pkg_and_dir.map(|(p, _)| p);
            let formats = self.build_formats(skin, cfg, pkg_opt, safe_dpi)?;
            let layout = {
                let dw = self.dwrite_factory.as_ref()?;
                let measurer = DwriteMeasurer::new(dw, &formats);
                let style = PopupStyleContext {
                    skin,
                    config: cfg,
                    package: pkg_opt,
                    image_sizes: &image_sizes,
                };
                compute_popup_layout_styled(state, &style, safe_dpi, (1920.0 * dpi_scale) as i32, &measurer)
            };

            if layout.width_px <= 0 || layout.height_px <= 0 {
                return None;
            }
            if !self.dib.ensure_size(layout.width_px, layout.height_px) {
                return None;
            }

            let factory = self.d2d_factory.as_ref()?;
            let rt = self.dc_target.as_ref()?;
            let brush = self.brush.as_ref()?;
            let clip_layer = self.clip_layer.as_ref();

            let get_bmp = |rel: &str| -> Option<&ID2D1Bitmap> {
                if rel.is_empty() {
                    return None;
                }
                self.assets.get(rel).and_then(|a| a.frame_at(elapsed_ms))
            };

            let mut is_animated = false;
            let mut frame_delay_ms = 100u32;
            let mut check_anim = |rel: &str| {
                if let Some(a) = self.assets.get(rel) {
                    if a.is_animated() {
                        if !is_animated {
                            frame_delay_ms = a.first_delay_ms();
                        } else {
                            frame_delay_ms = frame_delay_ms.min(a.first_delay_ms());
                        }
                        is_animated = true;
                    }
                }
            };
            for p in &layout.image_panels {
                check_anim(&p.image);
            }
            for ov in &layout.overlays {
                check_anim(&ov.image);
            }
            for sl in &layout.slots {
                check_anim(&sl.highlight_image);
            }
            if layout.separator.enabled {
                check_anim(&layout.separator.image);
            }
            check_anim(&layout.prev_image);
            check_anim(&layout.next_image);

            unsafe {
                let bind_rc = RECT {
                    left: 0,
                    top: 0,
                    right: layout.width_px,
                    bottom: layout.height_px,
                };
                if rt.BindDC(self.dib.mem_dc, &bind_rc).is_err() {
                    return None;
                }
                rt.BeginDraw();
                rt.Clear(Some(&D2D1_COLOR_F {
                    r: 0.0,
                    g: 0.0,
                    b: 0.0,
                    a: 0.0,
                }));

                if layout.image_skinned && !layout.image_panels.is_empty() {
                    for panel in &layout.image_panels {
                        let bmp = get_bmp(&panel.image);
                        if panel.fit_mode == ImageFitMode::Cover {
                            Self::draw_cover_panel(factory, rt, brush, clip_layer, bmp, panel);
                        } else if let Some(b) = bmp {
                            let slice_scale = if panel.art_scale > 0.0 {
                                panel.art_scale
                            } else {
                                layout.content_scale
                            };
                            Self::draw_nine_slice(
                                rt,
                                b,
                                panel.rect,
                                panel.h_slice,
                                panel.v_slice,
                                slice_scale,
                                panel.image_opacity,
                            );
                        }
                    }
                } else {
                    let card_rc = D2D1_ROUNDED_RECT {
                        rect: D2D_RECT_F {
                            left: 0.0,
                            top: 0.0,
                            right: layout.width_px as f32,
                            bottom: layout.height_px as f32,
                        },
                        radiusX: layout.board_radius_px,
                        radiusY: layout.board_radius_px,
                    };
                    let eff_bg = if ((layout.backdrop_argb >> 24) & 0xFF) > 0 {
                        layout.backdrop_argb
                    } else {
                        skin.effective_backdrop
                    };
                    brush.SetColor(&argb_to_d2d(eff_bg));
                    rt.FillRoundedRectangle(&card_rc, brush);

                    if ((layout.border_argb >> 24) & 0xFF) > 0 && layout.border_width_px > 0.0 {
                        let half = layout.border_width_px * 0.5;
                        let br = (layout.board_radius_px - half).max(0.0);
                        let border_rc = D2D1_ROUNDED_RECT {
                            rect: D2D_RECT_F {
                                left: half,
                                top: half,
                                right: layout.width_px as f32 - half,
                                bottom: layout.height_px as f32 - half,
                            },
                            radiusX: br,
                            radiusY: br,
                        };
                        brush.SetColor(&argb_to_d2d(layout.border_argb));
                        rt.DrawRoundedRectangle(&border_rc, brush, layout.border_width_px, None);
                    }
                }

                // Below-text overlays
                for ov in &layout.overlays {
                    if !ov.above_text {
                        if let Some(bmp) = get_bmp(&ov.image) {
                            let dst = to_d2d_rect(ov.rect);
                            rt.DrawBitmap(
                                bmp,
                                Some(&dst),
                                1.0,
                                D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                                None,
                            );
                        }
                    }
                }

                // Separator
                if layout.separator.enabled && !layout.separator.rect.empty() {
                    let sep_rc = to_d2d_rect(layout.separator.rect);
                    if let Some(sep_bmp) = get_bmp(&layout.separator.image) {
                        rt.DrawBitmap(
                            sep_bmp,
                            Some(&sep_rc),
                            1.0,
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                            None,
                        );
                    } else if ((layout.separator.color_argb >> 24) & 0xFF) > 0 {
                        brush.SetColor(&argb_to_d2d(layout.separator.color_argb));
                        rt.FillRectangle(&sep_rc, brush);
                    }
                }

                // Preedit
                if !layout.fitted_preedit.is_empty() {
                    Self::draw_text(
                        rt,
                        brush,
                        &layout.fitted_preedit,
                        &formats.preedit,
                        layout.preedit_rect,
                        layout.preedit_argb,
                        layout.text_shadow_argb,
                        layout.scale,
                    );
                }

                // Candidates clipped cleanly
                let clip_rc = to_d2d_rect(layout.candidates_clip_rect);
                rt.PushAxisAlignedClip(&clip_rc, D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
                for slot in &layout.slots {
                    if let Some(hi_bmp) = get_bmp(&slot.highlight_image) {
                        let hs = SliceAxis {
                            mode: SliceMode::Stretch,
                            start: slot.highlight_slice.left,
                            end: slot.highlight_slice.right,
                        };
                        let vs = SliceAxis {
                            mode: SliceMode::Stretch,
                            start: slot.highlight_slice.top,
                            end: slot.highlight_slice.bottom,
                        };
                        Self::draw_nine_slice(
                            rt,
                            hi_bmp,
                            slot.pill_rect,
                            hs,
                            vs,
                            layout.content_scale,
                            1.0,
                        );
                    } else if ((slot.pill_fill_argb >> 24) & 0xFF) > 0 {
                        let pill_rc = D2D1_ROUNDED_RECT {
                            rect: to_d2d_rect(slot.pill_rect),
                            radiusX: slot.pill_radius_px,
                            radiusY: slot.pill_radius_px,
                        };
                        brush.SetColor(&argb_to_d2d(slot.pill_fill_argb));
                        rt.FillRoundedRectangle(&pill_rc, brush);
                    }
                    if !slot.number_label.is_empty() {
                        Self::draw_text(
                            rt,
                            brush,
                            &slot.number_label,
                            &formats.number,
                            slot.number_rect,
                            slot.num_argb,
                            layout.text_shadow_argb,
                            layout.scale,
                        );
                    }
                    let mut text_rc = slot.text_rect;
                    text_rc.right += 4.0;
                    Self::draw_text(
                        rt,
                        brush,
                        &slot.text,
                        if slot.is_bold {
                            &formats.cand_bold
                        } else {
                            &formats.cand_normal
                        },
                        text_rc,
                        slot.text_argb,
                        layout.text_shadow_argb,
                        layout.scale,
                    );
                    if !slot.comment.is_empty() && !slot.comment_rect.empty() {
                        let mut c_rc = slot.comment_rect;
                        c_rc.right += 4.0;
                        Self::draw_text(
                            rt,
                            brush,
                            &slot.comment,
                            &formats.comment,
                            c_rc,
                            slot.comment_argb,
                            layout.text_shadow_argb,
                            layout.scale,
                        );
                    }
                }
                rt.PopAxisAlignedClip();

                // Controls
                let draw_ctrl_pill = |rc: RectF, pill_argb: u32| {
                    if !rc.empty() && ((pill_argb >> 24) & 0xFF) > 0 {
                        brush.SetColor(&argb_to_d2d(pill_argb));
                        let rr = D2D1_ROUNDED_RECT {
                            rect: to_d2d_rect(rc),
                            radiusX: layout.control_radius_px,
                            radiusY: layout.control_radius_px,
                        };
                        rt.FillRoundedRectangle(&rr, brush);
                    }
                };
                if layout.show_page_arrows {
                    if let Some(pb) = get_bmp(&layout.prev_image) {
                        let dst = to_d2d_rect(layout.prev_rect);
                        rt.DrawBitmap(
                            pb,
                            Some(&dst),
                            if layout.has_prev_page { 1.0 } else { 0.35 },
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                            None,
                        );
                    } else if !layout.prev_rect.empty() {
                        draw_ctrl_pill(layout.prev_rect, layout.prev_pill_argb);
                        Self::draw_text(
                            rt,
                            brush,
                            "\u{2039}",
                            &formats.control,
                            layout.prev_rect,
                            layout.prev_argb,
                            layout.text_shadow_argb,
                            layout.scale,
                        );
                    }

                    if let Some(nb) = get_bmp(&layout.next_image) {
                        let dst = to_d2d_rect(layout.next_rect);
                        rt.DrawBitmap(
                            nb,
                            Some(&dst),
                            if layout.has_next_page { 1.0 } else { 0.35 },
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                            None,
                        );
                    } else if !layout.next_rect.empty() {
                        draw_ctrl_pill(layout.next_rect, layout.next_pill_argb);
                        Self::draw_text(
                            rt,
                            brush,
                            "\u{203A}",
                            &formats.control,
                            layout.next_rect,
                            layout.next_argb,
                            layout.text_shadow_argb,
                            layout.scale,
                        );
                    }
                }
                if layout.show_lang_control && !layout.lang_rect.empty() {
                    draw_ctrl_pill(layout.lang_rect, layout.lang_pill_argb);
                    Self::draw_text(
                        rt,
                        brush,
                        &layout.lang_label,
                        &formats.control,
                        layout.lang_rect,
                        layout.lang_argb,
                        layout.text_shadow_argb,
                        layout.scale,
                    );
                }

                // Above-text overlays
                for ov in &layout.overlays {
                    if ov.above_text {
                        if let Some(bmp) = get_bmp(&ov.image) {
                            let dst = to_d2d_rect(ov.rect);
                            rt.DrawBitmap(
                                bmp,
                                Some(&dst),
                                1.0,
                                D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                                None,
                            );
                        }
                    }
                }

                if rt.EndDraw(None, None).is_err() {
                    self.clip_layer = None;
                    self.brush = None;
                    self.dc_target = None;
                    self.assets.clear();
                    return None;
                }
            }

            let w = layout.width_px as u32;
            let h = layout.height_px as u32;
            let image = self.dib.extract_slint_image(w, h, layout.window_alpha);
            let (drag_ref_w_px, drag_ref_h_px) = primary_panel_drag_ref_px(&layout);

            Some(RenderedPreviewFrame {
                image,
                width_px: w,
                height_px: h,
                logical_w: w as f32 / dpi_scale,
                logical_h: h as f32 / dpi_scale,
                drag_ref_w_px,
                drag_ref_h_px,
                is_animated,
                frame_delay_ms,
            })
        }

        pub fn render_statusbar(
            &mut self,
            skin: &SkinTokens,
            cfg: &SkinConfig,
            pkg_and_dir: Option<(&SkinPackage, &Path)>,
            dpi: u32,
            elapsed_ms: u64,
        ) -> Option<RenderedStatusBarFrame> {
            if !self.ensure_d2d() {
                return None;
            }
            let safe_dpi = dpi.clamp(96, 288);
            let dpi_scale = safe_dpi as f32 / 96.0;
            let user_scale = cfg.scale_pct.clamp(50, 150) as f32 / 100.0;
            let s = dpi_scale * user_scale;
            let sb_alpha = (cfg.statusbar_opacity_pct.clamp(50, 100) as f32 * 2.55)
                .round()
                .clamp(127.0, 255.0) as u8;

            if let Some((pkg, dir)) = pkg_and_dir {
                self.ensure_statusbar_assets(dir, pkg);
            }

            let pkg_opt = pkg_and_dir.map(|(p, _)| p);
            let use_cover_pill = pkg_opt
                .map(|p| {
                    !p.status_bar.image.trim().is_empty()
                        && p.status_bar.image_mode == ImageFitMode::Cover
                        && p.status_bar.buttons.is_empty()
                        && p.status_bar.overlays.is_empty()
                })
                .unwrap_or(false);
            let use_skin_bar = pkg_opt
                .map(|p| p.status_bar.has_content() && !use_cover_pill)
                .unwrap_or(false);

            let mut is_animated = false;
            let mut frame_delay_ms = 100u32;

            let (w_px, h_px, drag_ref_w, drag_ref_h) = if use_skin_bar {
                let sb = &pkg_opt.unwrap().status_bar;
                let art_s = s * sb.image_scale.clamp(0.35, 3.0);
                let mut w = 0.0f32;
                let mut h = 0.0f32;
                let mut bg_w = 1.0f32;
                let mut bg_h = 1.0f32;
                if let Some(a) = self.assets.get(&sb.image) {
                    bg_w = a.decoded.size.width as f32 * art_s;
                    bg_h = a.decoded.size.height as f32 * art_s;
                    w = w.max(bg_w);
                    h = h.max(bg_h);
                    if a.is_animated() {
                        is_animated = true;
                        frame_delay_ms = a.first_delay_ms();
                    }
                }
                for btn in &sb.buttons {
                    let idx = match btn.role.as_str() {
                        "fan_jian" | "quan_ban" if btn.images.len() > 1 => 1,
                        _ => 0,
                    };
                    let mut bw = 22.0 * art_s;
                    let mut bh = 22.0 * art_s;
                    if let Some(rel) = btn.images.get(idx).or_else(|| btn.images.first()) {
                        if let Some(a) = self.assets.get(rel) {
                            bw = a.decoded.size.width as f32 * art_s;
                            bh = a.decoded.size.height as f32 * art_s;
                        }
                    }
                    w = w.max(btn.x as f32 * art_s + bw);
                    h = h.max(btn.y as f32 * art_s + bh);
                }
                for ov in &sb.overlays {
                    if let Some(a) = self.assets.get(&ov.image) {
                        let ow = a.decoded.size.width as f32 * art_s;
                        let oh = a.decoded.size.height as f32 * art_s;
                        if ov.anchor == "top_left" {
                            w = w.max(ov.offset_x.max(0) as f32 * art_s + ow);
                            h = h.max(ov.offset_y.max(0) as f32 * art_s + oh);
                        } else {
                            w = w.max(ow);
                            h = h.max(oh);
                        }
                        if a.is_animated() {
                            if !is_animated {
                                frame_delay_ms = a.first_delay_ms();
                            } else {
                                frame_delay_ms = frame_delay_ms.min(a.first_delay_ms());
                            }
                            is_animated = true;
                        }
                    }
                }
                let wi = (w.ceil() as i32).max(32);
                let hi = (h.ceil() as i32).max(32);
                (wi, hi, bg_w.max(wi as f32), bg_h.max(hi as f32))
            } else {
                // M3 floating pill status bar (optionally with Cover backdrop image)
                let pad_h = 8.0 * dpi_scale;
                let pad_v = 5.0 * dpi_scale;
                let btn_w = 28.0 * dpi_scale;
                let btn_h = 26.0 * dpi_scale;
                let gap = 4.0 * dpi_scale;
                let grip_w = 10.0 * dpi_scale;
                let wi = (pad_h + grip_w + 5.0 * btn_w + 4.0 * gap + pad_h).ceil() as i32;
                let hi = (btn_h + 2.0 * pad_v).ceil() as i32;
                let mut ref_w = wi as f32;
                let mut ref_h = hi as f32;
                if use_cover_pill {
                    let sb = &pkg_opt.unwrap().status_bar;
                    if let Some(a) = self.assets.get(&sb.image) {
                        let (l, t, r, b) = compute_cover_image_draw_rect(
                            0.0,
                            0.0,
                            wi as f32,
                            hi as f32,
                            a.decoded.size.width as f32,
                            a.decoded.size.height as f32,
                            sb.image_scale,
                            sb.image_offset_x,
                            sb.image_offset_y,
                        );
                        ref_w = (r - l).max(1.0);
                        ref_h = (b - t).max(1.0);
                        if a.is_animated() {
                            is_animated = true;
                            frame_delay_ms = a.first_delay_ms();
                        }
                    }
                }
                (wi, hi, ref_w, ref_h)
            };

            if !self.dib.ensure_size(w_px, h_px) {
                return None;
            }

            let dw = self.dwrite_factory.as_ref()?;
            let text_fmt = Self::make_text_format(
                dw,
                DEFAULT_FONT_FAMILY,
                13.0 * dpi_scale,
                DWRITE_FONT_WEIGHT_SEMI_BOLD,
                DWRITE_TEXT_ALIGNMENT_CENTER,
            )?;
            let factory = self.d2d_factory.as_ref()?;
            let rt = self.dc_target.as_ref()?;
            let brush = self.brush.as_ref()?;
            let clip_layer = self.clip_layer.as_ref();

            let get_bmp = |rel: &str| -> Option<&ID2D1Bitmap> {
                if rel.is_empty() {
                    return None;
                }
                self.assets.get(rel).and_then(|a| a.frame_at(elapsed_ms))
            };

            unsafe {
                let bind_rc = RECT {
                    left: 0,
                    top: 0,
                    right: w_px,
                    bottom: h_px,
                };
                if rt.BindDC(self.dib.mem_dc, &bind_rc).is_err() {
                    return None;
                }
                rt.BeginDraw();
                rt.Clear(Some(&D2D1_COLOR_F {
                    r: 0.0,
                    g: 0.0,
                    b: 0.0,
                    a: 0.0,
                }));

                if use_skin_bar {
                    let sb = &pkg_opt.unwrap().status_bar;
                    let art_s = s * sb.image_scale.clamp(0.35, 3.0);
                    if let Some(bg_bmp) = get_bmp(&sb.image) {
                        let bsz = bg_bmp.GetSize();
                        let bw = bsz.width * art_s;
                        let bh = bsz.height * art_s;
                        let bx = sb.image_offset_x.clamp(-2.0, 2.0) * bw;
                        let by = sb.image_offset_y.clamp(-2.0, 2.0) * bh;
                        let dst = D2D_RECT_F {
                            left: bx,
                            top: by,
                            right: bx + bw,
                            bottom: by + bh,
                        };
                        rt.DrawBitmap(
                            bg_bmp,
                            Some(&dst),
                            sb.image_opacity.clamp(0.05, 1.0),
                            D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                            None,
                        );
                    }
                    for btn in &sb.buttons {
                        let idx = match btn.role.as_str() {
                            "fan_jian" | "quan_ban" if btn.images.len() > 1 => 1,
                            _ => 0,
                        };
                        if let Some(rel) = btn.images.get(idx).or_else(|| btn.images.first()) {
                            if let Some(btn_bmp) = get_bmp(rel) {
                                let bsz = btn_bmp.GetSize();
                                let bx = btn.x as f32 * art_s;
                                let by = btn.y as f32 * art_s;
                                let dst = D2D_RECT_F {
                                    left: bx,
                                    top: by,
                                    right: bx + bsz.width * art_s,
                                    bottom: by + bsz.height * art_s,
                                };
                                rt.DrawBitmap(
                                    btn_bmp,
                                    Some(&dst),
                                    1.0,
                                    D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                                    None,
                                );
                            }
                        }
                    }
                    for ov in &sb.overlays {
                        if let Some(ov_bmp) = get_bmp(&ov.image) {
                            let osz = ov_bmp.GetSize();
                            let ow = osz.width * art_s;
                            let oh = osz.height * art_s;
                            let mut ox = ov.offset_x as f32 * art_s;
                            let mut oy = ov.offset_y as f32 * art_s;
                            match ov.anchor.as_str() {
                                "top_right" => ox = w_px as f32 - ow + ox,
                                "bottom_left" => oy = h_px as f32 - oh + oy,
                                "bottom_right" => {
                                    ox = w_px as f32 - ow + ox;
                                    oy = h_px as f32 - oh + oy;
                                }
                                _ => {}
                            }
                            let dst = D2D_RECT_F {
                                left: ox,
                                top: oy,
                                right: ox + ow,
                                bottom: oy + oh,
                            };
                            rt.DrawBitmap(
                                ov_bmp,
                                Some(&dst),
                                1.0,
                                D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                                None,
                            );
                        }
                    }
                } else {
                    let radius = h_px as f32 * 0.5;
                    let pill_panel = RectF::new(0.0, 0.0, w_px as f32, h_px as f32);
                    let pill_rounded = D2D1_ROUNDED_RECT {
                        rect: to_d2d_rect(pill_panel),
                        radiusX: radius,
                        radiusY: radius,
                    };
                    brush.SetColor(&argb_to_d2d(skin.effective_backdrop));
                    rt.FillRoundedRectangle(&pill_rounded, brush);

                    if use_cover_pill {
                        let sb = &pkg_opt.unwrap().status_bar;
                        if let Some(bg_bmp) = get_bmp(&sb.image) {
                            let cover_panel = ImagePanelDraw {
                                image: sb.image.clone(),
                                rect: pill_panel,
                                h_slice: SliceAxis::default(),
                                v_slice: SliceAxis::default(),
                                src_width: 0,
                                src_height: 0,
                                art_scale: dpi_scale,
                                fit_mode: ImageFitMode::Cover,
                                image_scale: sb.image_scale,
                                image_offset_x: sb.image_offset_x,
                                image_offset_y: sb.image_offset_y,
                                image_opacity: sb.image_opacity,
                                clip_radius_px: radius,
                                fill_backdrop_argb: 0,
                                border_argb: 0,
                                border_width_px: 0.0,
                            };
                            Self::draw_cover_panel(
                                factory,
                                rt,
                                brush,
                                clip_layer,
                                Some(bg_bmp),
                                &cover_panel,
                            );
                        }
                    }

                    let border_col = if (skin.tokens.split_line >> 24) == 0 {
                        skin.tokens.key_stroke
                    } else {
                        skin.tokens.split_line
                    };
                    brush.SetColor(&argb_to_d2d(border_col));
                    let border_rr = D2D1_ROUNDED_RECT {
                        rect: D2D_RECT_F {
                            left: 0.5,
                            top: 0.5,
                            right: w_px as f32 - 0.5,
                            bottom: h_px as f32 - 0.5,
                        },
                        radiusX: (radius - 0.5).max(0.0),
                        radiusY: (radius - 0.5).max(0.0),
                    };
                    rt.DrawRoundedRectangle(&border_rr, brush, 1.0 * dpi_scale, None);

                    // Subtle 1x3 drag grip dots
                    brush.SetColor(&argb_to_d2d(with_alpha(skin.tokens.candidate_text, 0x55)));
                    let dot_r = 1.2 * dpi_scale;
                    let gx = 9.0 * dpi_scale;
                    let cy = h_px as f32 * 0.5;
                    for dy in -1..=1 {
                        let ell = D2D1_ELLIPSE {
                            point: Vector2::new(gx, cy + dy as f32 * 4.0 * dpi_scale),
                            radiusX: dot_r,
                            radiusY: dot_r,
                        };
                        rt.FillEllipse(&ell, brush);
                    }

                    let pad_h = 8.0 * dpi_scale;
                    let pad_v = 5.0 * dpi_scale;
                    let btn_w = 28.0 * dpi_scale;
                    let btn_h = 26.0 * dpi_scale;
                    let gap = 4.0 * dpi_scale;
                    let grip_w = 10.0 * dpi_scale;
                    let defs = [("中", true), ("，", true), ("简", false), ("半", false), ("肤", false)];
                    let mut x = pad_h + grip_w;
                    for (label, active) in defs {
                        let rc = RectF::new(x, pad_v, x + btn_w, pad_v + btn_h);
                        if active {
                            brush.SetColor(&argb_to_d2d(with_alpha(
                                skin.tokens.candidate_highlight,
                                0x1E,
                            )));
                            let rr = D2D1_ROUNDED_RECT {
                                rect: to_d2d_rect(rc),
                                radiusX: 8.0 * dpi_scale,
                                radiusY: 8.0 * dpi_scale,
                            };
                            rt.FillRoundedRectangle(&rr, brush);
                        }
                        let fg = if active {
                            skin.tokens.candidate_highlight
                        } else {
                            skin.tokens.candidate_text
                        };
                        Self::draw_text(rt, brush, label, &text_fmt, rc, fg, 0, dpi_scale);
                        x += btn_w + gap;
                    }
                }

                if rt.EndDraw(None, None).is_err() {
                    self.clip_layer = None;
                    self.brush = None;
                    self.dc_target = None;
                    self.assets.clear();
                    return None;
                }
            }

            let w = w_px as u32;
            let h = h_px as u32;
            let image = self.dib.extract_slint_image(w, h, sb_alpha);
            Some(RenderedStatusBarFrame {
                image,
                width_px: w,
                height_px: h,
                logical_w: w as f32 / dpi_scale,
                logical_h: h as f32 / dpi_scale,
                drag_ref_w_px: drag_ref_w,
                drag_ref_h_px: drag_ref_h,
                is_animated,
                frame_delay_ms,
            })
        }
    }
}

#[cfg(windows)]
pub use d2d::D2dPreviewRenderer;

#[cfg(not(windows))]
mod linux_sw {
    use super::*;
    use crate::fcitx5_theme::{build_rounded_rect_path, rgba_to_premultiplied_pixmap};
    use crate::skin_package::render_nine_slice_rgba_scaled;
    use ab_glyph::{Font, FontVec, PxScale, ScaleFont};
    use image::RgbaImage;
    use std::sync::{Arc, Mutex, OnceLock};

    struct LinuxFontDb {
        db: fontdb::Database,
        loaded: Mutex<HashMap<fontdb::ID, Option<Arc<FontVec>>>>,
        fallback_ids: Vec<fontdb::ID>,
    }

    static FONT_DB: OnceLock<LinuxFontDb> = OnceLock::new();

    fn linux_font_db() -> &'static LinuxFontDb {
        FONT_DB.get_or_init(|| {
            let mut db = fontdb::Database::new();
            db.load_system_fonts();
            let mut fallback_ids = Vec::new();
            #[cfg(target_os = "macos")]
            let preferred_families = [
                "PingFang SC",
                "Hiragino Sans GB",
                "Heiti SC",
                "STHeiti",
                "Noto Sans CJK SC",
                "Source Han Sans SC",
                "Noto Sans",
                "DejaVu Sans",
                "Liberation Sans",
            ];
            #[cfg(not(target_os = "macos"))]
            let preferred_families = [
                "Noto Sans CJK SC",
                "Source Han Sans SC",
                "Source Han Sans CN",
                "WenQuanYi Micro Hei",
                "Sarasa Gothic SC",
                "PingFang SC",
                "Microsoft YaHei",
                "Noto Sans",
                "DejaVu Sans",
                "Liberation Sans",
            ];
            for fam in preferred_families {
                let query = fontdb::Query {
                    families: &[fontdb::Family::Name(fam)],
                    weight: fontdb::Weight::NORMAL,
                    ..Default::default()
                };
                if let Some(id) = db.query(&query) {
                    if !fallback_ids.contains(&id) {
                        fallback_ids.push(id);
                    }
                }
            }
            for fam in [fontdb::Family::SansSerif, fontdb::Family::Monospace] {
                let query = fontdb::Query {
                    families: &[fam],
                    ..Default::default()
                };
                if let Some(id) = db.query(&query) {
                    if !fallback_ids.contains(&id) {
                        fallback_ids.push(id);
                    }
                }
            }
            LinuxFontDb {
                db,
                loaded: Mutex::new(HashMap::new()),
                fallback_ids,
            }
        })
    }

    impl LinuxFontDb {
        fn load_font_by_id(&self, id: fontdb::ID) -> Option<Arc<FontVec>> {
            if let Ok(guard) = self.loaded.lock() {
                if let Some(cached) = guard.get(&id) {
                    return cached.clone();
                }
            }
            let loaded = self.db.with_face_data(id, |data, face_index| {
                FontVec::try_from_vec_and_index(data.to_vec(), face_index).ok().map(Arc::new)
            }).flatten();
            if let Ok(mut guard) = self.loaded.lock() {
                guard.insert(id, loaded.clone());
            }
            loaded
        }

        fn resolve_family(&self, family: &str, bold: bool) -> Vec<Arc<FontVec>> {
            let mut chain: Vec<Arc<FontVec>> = Vec::new();
            let mut seen_ids: Vec<fontdb::ID> = Vec::new();
            let trimmed = family.trim();
            if !trimmed.is_empty() {
                let query = fontdb::Query {
                    families: &[fontdb::Family::Name(trimmed)],
                    weight: if bold {
                        fontdb::Weight::SEMIBOLD
                    } else {
                        fontdb::Weight::NORMAL
                    },
                    ..Default::default()
                };
                if let Some(id) = self.db.query(&query) {
                    if let Some(font) = self.load_font_by_id(id) {
                        seen_ids.push(id);
                        chain.push(font);
                    }
                }
            }
            for &id in &self.fallback_ids {
                if !seen_ids.contains(&id) {
                    if let Some(font) = self.load_font_by_id(id) {
                        seen_ids.push(id);
                        chain.push(font);
                    }
                }
            }
            // Last-resort scan for any CJK-capable font if preferred names weren't installed.
            let has_cjk = chain.iter().any(|f| f.glyph_id('汉').0 != 0);
            if !has_cjk {
                for face in self.db.faces().take(120) {
                    if !seen_ids.contains(&face.id) {
                        if let Some(font) = self.load_font_by_id(face.id) {
                            if font.glyph_id('汉').0 != 0 {
                                seen_ids.push(face.id);
                                chain.push(font);
                                break;
                            }
                        }
                    }
                }
            }
            chain
        }
    }

    fn em_px_scale(font: &FontVec, em_px: f32) -> PxScale {
        let upm = font.units_per_em().unwrap_or(1000.0).max(1.0);
        let h_unscaled = (font.ascent_unscaled() - font.descent_unscaled()).max(1.0);
        PxScale::from(em_px.max(1.0) * (h_unscaled / upm))
    }

    struct RoleFont {
        chain: Vec<Arc<FontVec>>,
        px_size: f32,
    }

    impl RoleFont {
        fn pick_font(&self, ch: char) -> Option<(&FontVec, ab_glyph::GlyphId)> {
            for font in &self.chain {
                let gid = font.glyph_id(ch);
                if gid.0 != 0 {
                    return Some((font.as_ref(), gid));
                }
            }
            self.chain.first().map(|f| (f.as_ref(), f.glyph_id(ch)))
        }

        fn measure_width(&self, text: &str) -> f32 {
            let mut total = 0.0f32;
            for ch in text.chars() {
                if let Some((font, gid)) = self.pick_font(ch) {
                    let scale = em_px_scale(font, self.px_size);
                    total += font.as_scaled(scale).h_advance(gid);
                } else {
                    total += self.px_size * 0.55;
                }
            }
            total
        }

        fn line_height(&self) -> f32 {
            (self.px_size * 1.32).max(1.0)
        }
    }

    struct SwFonts {
        preedit: RoleFont,
        cand_normal: RoleFont,
        cand_bold: RoleFont,
        number: RoleFont,
        comment: RoleFont,
        control: RoleFont,
    }

    impl SwFonts {
        fn for_role(&self, role: PopupFontRole) -> &RoleFont {
            match role {
                PopupFontRole::Preedit => &self.preedit,
                PopupFontRole::CandidateNormal => &self.cand_normal,
                PopupFontRole::CandidateBold => &self.cand_bold,
                PopupFontRole::Number => &self.number,
                PopupFontRole::Comment => &self.comment,
                PopupFontRole::Control => &self.control,
            }
        }
    }

    impl TextMeasurer for SwFonts {
        fn measure_width(&self, utf8: &str, role: PopupFontRole) -> f32 {
            self.for_role(role).measure_width(utf8)
        }
        fn measure_line_height(&self, role: PopupFontRole) -> f32 {
            self.for_role(role).line_height()
        }
    }

    struct CachedSwAsset {
        image: RgbaImage,
        pixmap: Option<tiny_skia::Pixmap>,
        size: ImageSize,
        slice_band: (i32, i32),
    }

    #[derive(Default)]
    pub struct LinuxPreviewRenderer {
        asset_dir: Option<PathBuf>,
        assets: HashMap<String, CachedSwAsset>,
        asset_mtimes: HashMap<String, std::time::SystemTime>,
    }

    fn tiny_color(argb: u32) -> tiny_skia::Color {
        tiny_skia::Color::from_rgba8(
            ((argb >> 16) & 0xFF) as u8,
            ((argb >> 8) & 0xFF) as u8,
            (argb & 0xFF) as u8,
            ((argb >> 24) & 0xFF) as u8,
        )
    }

    fn blend_premul_pixel(dst: &mut [u8], r: u8, g: u8, b: u8, cov_alpha: u8) {
        if cov_alpha == 0 {
            return;
        }
        let sa = cov_alpha as u32;
        let inv = 255 - sa;
        let sr = (r as u32 * sa + 127) / 255;
        let sg = (g as u32 * sa + 127) / 255;
        let sb = (b as u32 * sa + 127) / 255;
        dst[0] = ((sr + (dst[0] as u32 * inv + 127) / 255).min(255)) as u8;
        dst[1] = ((sg + (dst[1] as u32 * inv + 127) / 255).min(255)) as u8;
        dst[2] = ((sb + (dst[2] as u32 * inv + 127) / 255).min(255)) as u8;
        dst[3] = ((sa + (dst[3] as u32 * inv + 127) / 255).min(255)) as u8;
    }

    fn draw_text_sw(
        pixmap: &mut tiny_skia::Pixmap,
        text: &str,
        rf: &RoleFont,
        rect: RectF,
        argb: u32,
        shadow_argb: u32,
        centered: bool,
        clip: Option<RectF>,
    ) {
        if text.is_empty() || rect.empty() {
            return;
        }
        let a = ((argb >> 24) & 0xFF) as u8;
        if a == 0 {
            return;
        }
        let pw = pixmap.width() as i32;
        let ph = pixmap.height() as i32;
        let clip_l = clip.map(|c| c.left.floor() as i32).unwrap_or(0).max(0);
        let clip_t = clip.map(|c| c.top.floor() as i32).unwrap_or(0).max(0);
        let clip_r = clip
            .map(|c| c.right.ceil() as i32)
            .unwrap_or(pw)
            .min(pw);
        let clip_b = clip
            .map(|c| c.bottom.ceil() as i32)
            .unwrap_or(ph)
            .min(ph);

        let (ascent, descent) = if let Some(f) = rf.chain.first() {
            let s = f.as_scaled(em_px_scale(f, rf.px_size));
            (s.ascent(), s.descent())
        } else {
            (rf.px_size * 0.8, -rf.px_size * 0.2)
        };
        let baseline_y = rect.top + (rect.height() + ascent + descent) * 0.5;
        let text_w = rf.measure_width(text);
        let start_x = if centered {
            rect.left + ((rect.width() - text_w) * 0.5).max(0.0)
        } else {
            rect.left
        };

        let draw_pass = |pm: &mut tiny_skia::Pixmap, pass_argb: u32, ox: f32, oy: f32| {
            let pa = ((pass_argb >> 24) & 0xFF) as f32 / 255.0;
            let pr = ((pass_argb >> 16) & 0xFF) as u8;
            let pg = ((pass_argb >> 8) & 0xFF) as u8;
            let pb = (pass_argb & 0xFF) as u8;
            let data = pm.data_mut();
            let mut pen_x = start_x + ox;
            for ch in text.chars() {
                let Some((font, gid)) = rf.pick_font(ch) else {
                    pen_x += rf.px_size * 0.55;
                    continue;
                };
                let scale = em_px_scale(font, rf.px_size);
                let scaled = font.as_scaled(scale);
                let advance = scaled.h_advance(gid);
                let glyph = gid.with_scale_and_position(scale, ab_glyph::point(pen_x, baseline_y + oy));
                if let Some(outlined) = font.outline_glyph(glyph) {
                    let bounds = outlined.px_bounds();
                    let bx0 = bounds.min.x.floor() as i32;
                    let by0 = bounds.min.y.floor() as i32;
                    outlined.draw(|gx, gy, cov| {
                        let px = bx0 + gx as i32;
                        let py = by0 + gy as i32;
                        if px >= clip_l && px < clip_r && py >= clip_t && py < clip_b {
                            let eff_a = (cov * pa * 255.0).round().clamp(0.0, 255.0) as u8;
                            let idx = ((py * pw + px) * 4) as usize;
                            blend_premul_pixel(&mut data[idx..idx + 4], pr, pg, pb, eff_a);
                        }
                    });
                }
                pen_x += advance;
            }
        };

        if (shadow_argb >> 24) > 0 {
            draw_pass(pixmap, shadow_argb, 1.0, 1.0);
        }
        draw_pass(pixmap, argb, 0.0, 0.0);
    }

    fn draw_pixmap_rect(
        dst: &mut tiny_skia::Pixmap,
        src: &tiny_skia::Pixmap,
        rect: RectF,
        opacity: f32,
        clip: Option<&tiny_skia::Mask>,
    ) {
        if rect.empty() || src.width() == 0 || src.height() == 0 {
            return;
        }
        let sx = rect.width() / src.width() as f32;
        let sy = rect.height() / src.height() as f32;
        let paint = tiny_skia::PixmapPaint {
            opacity: opacity.clamp(0.0, 1.0),
            quality: tiny_skia::FilterQuality::Bilinear,
            ..Default::default()
        };
        dst.draw_pixmap(
            0,
            0,
            src.as_ref(),
            &paint,
            tiny_skia::Transform::from_scale(sx, sy).post_translate(rect.left, rect.top),
            clip,
        );
    }

    fn fill_rounded_rect(
        pixmap: &mut tiny_skia::Pixmap,
        rect: RectF,
        radius: f32,
        argb: u32,
    ) {
        if (argb >> 24) == 0 || rect.empty() {
            return;
        }
        if let Some(path) =
            build_rounded_rect_path(rect.left, rect.top, rect.width(), rect.height(), radius)
        {
            let mut paint = tiny_skia::Paint::default();
            paint.set_color(tiny_color(argb));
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

    fn stroke_rounded_rect(
        pixmap: &mut tiny_skia::Pixmap,
        rect: RectF,
        radius: f32,
        argb: u32,
        width: f32,
    ) {
        if (argb >> 24) == 0 || width <= 0.05 || rect.empty() {
            return;
        }
        if let Some(path) =
            build_rounded_rect_path(rect.left, rect.top, rect.width(), rect.height(), radius)
        {
            let mut paint = tiny_skia::Paint::default();
            paint.set_color(tiny_color(argb));
            paint.anti_alias = true;
            let stroke = tiny_skia::Stroke {
                width,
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

    impl LinuxPreviewRenderer {
        pub fn invalidate_assets(&mut self) {
            self.assets.clear();
            self.asset_mtimes.clear();
            self.asset_dir = None;
        }

        fn build_fonts(
            &self,
            skin: &SkinTokens,
            cfg: &SkinConfig,
            pkg: Option<&SkinPackage>,
            dpi: u32,
        ) -> SwFonts {
            let db = linux_font_db();
            let dpi_scale = dpi.max(96) as f32 / 96.0;
            let user_scale = cfg.scale_pct.clamp(50, 150) as f32 / 100.0;
            let scale = dpi_scale * user_scale;
            let is_image_skinned = pkg.map(|p| p.has_any_candidate_image()).unwrap_or(false);

            let mut family = String::new();
            if let Some(p) = pkg {
                if !p.display.font_ch.trim().is_empty()
                    && !p.display.font_ch.eq_ignore_ascii_case("Microsoft YaHei UI")
                {
                    family = p.display.font_ch.clone();
                }
            }
            if !cfg.font_ch.trim().is_empty() {
                family = cfg.font_ch.clone();
            }

            let normal_chain = db.resolve_family(&family, false);
            let bold_chain = db.resolve_family(&family, true);

            if is_image_skinned {
                let p = pkg.unwrap();
                let base_px = (if cfg.font_size > 0 {
                    cfg.font_size
                } else {
                    p.display.font_size
                }) as f32;
                return SwFonts {
                    preedit: RoleFont {
                        chain: normal_chain.clone(),
                        px_size: base_px * scale,
                    },
                    cand_normal: RoleFont {
                        chain: normal_chain.clone(),
                        px_size: base_px * scale,
                    },
                    cand_bold: RoleFont {
                        chain: bold_chain,
                        px_size: base_px * scale,
                    },
                    number: RoleFont {
                        chain: normal_chain.clone(),
                        px_size: base_px * scale,
                    },
                    comment: RoleFont {
                        chain: normal_chain.clone(),
                        px_size: (base_px * 0.72).max(10.0) * scale,
                    },
                    control: RoleFont {
                        chain: normal_chain,
                        px_size: (base_px * 0.90).max(11.0) * scale,
                    },
                };
            }

            let m = skin.metrics;
            let font_scale = m.font_scale.clamp(0.7, 1.6);
            let base_cand_sp = if cfg.font_size > 0 {
                cfg.font_size as f32
            } else {
                m.effective_candidate_sp()
            };
            let preedit_sp = if cfg.font_size > 0 {
                (base_cand_sp * 0.82).max(11.0)
            } else {
                m.preedit_text_sp * font_scale
            };
            let num_sp = if cfg.font_size > 0 {
                (base_cand_sp * 0.72).max(10.0)
            } else {
                m.number_text_sp * font_scale
            };
            let ctrl_sp = if cfg.font_size > 0 {
                (base_cand_sp * 0.88).max(11.0)
            } else {
                m.control_text_sp * font_scale
            };

            SwFonts {
                preedit: RoleFont {
                    chain: normal_chain.clone(),
                    px_size: preedit_sp * scale,
                },
                cand_normal: RoleFont {
                    chain: normal_chain.clone(),
                    px_size: base_cand_sp * scale,
                },
                cand_bold: RoleFont {
                    chain: bold_chain,
                    px_size: base_cand_sp * scale,
                },
                number: RoleFont {
                    chain: normal_chain.clone(),
                    px_size: num_sp * scale,
                },
                comment: RoleFont {
                    chain: normal_chain.clone(),
                    px_size: base_cand_sp * m.comment_scale * scale,
                },
                control: RoleFont {
                    chain: normal_chain,
                    px_size: ctrl_sp * scale,
                },
            }
        }

        fn ensure_asset_loaded(
            &mut self,
            skin_dir: &Path,
            rel: &str,
            panel_h_slice: Option<SliceAxis>,
        ) {
            if rel.trim().is_empty() {
                return;
            }
            if self.asset_dir.as_deref() != Some(skin_dir) {
                self.assets.clear();
                self.asset_mtimes.clear();
                self.asset_dir = Some(skin_dir.to_path_buf());
            }
            let Some(full_path) = safe_asset_path(skin_dir, rel) else {
                return;
            };
            let mtime = std::fs::metadata(&full_path)
                .and_then(|m| m.modified())
                .ok();
            let desired_band = panel_h_slice
                .map(|sl| (sl.start, sl.end))
                .unwrap_or((-1, -1));

            if let Some(existing) = self.assets.get_mut(rel) {
                let same_mtime = match (mtime, self.asset_mtimes.get(rel).copied()) {
                    (Some(a), Some(b)) => a == b,
                    (None, None) => true,
                    _ => false,
                };
                if same_mtime {
                    if let Some(sl) = panel_h_slice {
                        if existing.slice_band != desired_band {
                            let (it, ib) = detect_frame_inner_vertical_bounds(&existing.image, sl);
                            existing.size.frame_inner_top = it as i32;
                            existing.size.frame_inner_bottom = ib as i32;
                            existing.slice_band = desired_band;
                        }
                    }
                    return;
                }
            }

            // Flatten dynamic GIF/APNG assets to static frame 0 on Linux
            let Some(first) = load_animated_rgba_frames(&full_path, 1).into_iter().next() else {
                return;
            };
            let img = first.image;
            let (ol, ot, or, ob) = detect_opaque_bounds(&img);
            let (it, ib) = if let Some(sl) = panel_h_slice {
                let (t, b) = detect_frame_inner_vertical_bounds(&img, sl);
                (t as i32, b as i32)
            } else {
                (0, 0)
            };
            let size = ImageSize {
                width: img.width() as i32,
                height: img.height() as i32,
                opaque_left: ol as i32,
                opaque_top: ot as i32,
                opaque_right: or as i32,
                opaque_bottom: ob as i32,
                frame_inner_top: it,
                frame_inner_bottom: ib,
            };
            let pixmap = rgba_to_premultiplied_pixmap(&img);
            if let Some(mt) = mtime {
                self.asset_mtimes.insert(rel.to_string(), mt);
            }
            self.assets.insert(
                rel.to_string(),
                CachedSwAsset {
                    image: img,
                    pixmap,
                    size,
                    slice_band: desired_band,
                },
            );
        }

        fn ensure_package_assets(&mut self, skin_dir: &Path, pkg: &SkinPackage) {
            self.ensure_asset_loaded(
                skin_dir,
                &pkg.horizontal_combined.image,
                Some(pkg.horizontal_combined.horizontal_slice),
            );
            self.ensure_asset_loaded(
                skin_dir,
                &pkg.vertical_combined.image,
                Some(pkg.vertical_combined.horizontal_slice),
            );
            for rel in [
                &pkg.horizontal_combined.highlight_image,
                &pkg.horizontal_combined.separator.image,
                &pkg.horizontal_combined.prev_page.image,
                &pkg.horizontal_combined.next_page.image,
                &pkg.vertical_combined.highlight_image,
                &pkg.vertical_combined.separator.image,
                &pkg.vertical_combined.prev_page.image,
                &pkg.vertical_combined.next_page.image,
            ] {
                self.ensure_asset_loaded(skin_dir, rel, None);
            }
            for ov in pkg
                .horizontal_combined
                .overlays
                .iter()
                .chain(pkg.vertical_combined.overlays.iter())
            {
                self.ensure_asset_loaded(skin_dir, &ov.image, None);
            }
        }

        pub fn render_popup(
            &mut self,
            state: &PreviewPopupState,
            skin: &SkinTokens,
            cfg: &SkinConfig,
            pkg_and_dir: Option<(&SkinPackage, &Path)>,
            dpi: u32,
            _elapsed_ms: u64,
        ) -> Option<RenderedPreviewFrame> {
            let safe_dpi = dpi.clamp(96, 288);
            let dpi_scale = safe_dpi as f32 / 96.0;

            if let Some((pkg, dir)) = pkg_and_dir {
                self.ensure_package_assets(dir, pkg);
            }
            let image_sizes: HashMap<String, ImageSize> = self
                .assets
                .iter()
                .map(|(k, v)| (k.clone(), v.size))
                .collect();

            let mut preview_cfg = cfg.clone();
            preview_cfg.show_controls = "hide".to_string();
            let mut auto_font_override = 0i32;
            let preview_pkg_owned = pkg_and_dir.map(|(pkg, _)| {
                let mut cloned = pkg.clone();
                let sz_h = image_sizes
                    .get(&pkg.horizontal_combined.image)
                    .copied()
                    .unwrap_or_default();
                let sz_v = image_sizes
                    .get(&pkg.vertical_combined.image)
                    .copied()
                    .unwrap_or_default();
                let fit_h = crate::fcitx5_theme::compute_smart_skin_fit(
                    &pkg.horizontal_combined,
                    &pkg.display,
                    sz_h,
                    false,
                );
                let fit_v = crate::fcitx5_theme::compute_smart_skin_fit(
                    &pkg.vertical_combined,
                    &pkg.display,
                    sz_v,
                    true,
                );
                cloned.horizontal_combined.image_scale *= fit_h.art_scale;
                cloned.vertical_combined.image_scale *= fit_v.art_scale;
                if preview_cfg.font_size == 0 {
                    let auto_px = if preview_cfg.orientation == "vertical" {
                        fit_v.auto_font_px
                    } else {
                        fit_h.auto_font_px
                    };
                    auto_font_override = auto_px.round().clamp(10.0, 36.0) as i32;
                }
                cloned
            });
            if auto_font_override > 0 {
                preview_cfg.font_size = auto_font_override;
            }
            let pkg_opt = preview_pkg_owned.as_ref();
            let fonts = self.build_fonts(skin, &preview_cfg, pkg_opt, safe_dpi);
            let style = PopupStyleContext {
                skin,
                config: &preview_cfg,
                package: pkg_opt,
                image_sizes: &image_sizes,
            };
            let layout = compute_popup_layout_styled(
                state,
                &style,
                safe_dpi,
                (1920.0 * dpi_scale) as i32,
                &fonts,
            );
            if layout.width_px <= 0 || layout.height_px <= 0 {
                return None;
            }
            let w = layout.width_px as u32;
            let h = layout.height_px as u32;
            let mut pixmap = tiny_skia::Pixmap::new(w, h)?;

            if layout.image_skinned && !layout.image_panels.is_empty() {
                for panel in &layout.image_panels {
                    if panel.fit_mode == ImageFitMode::Cover {
                        let radius = panel.clip_radius_px.max(0.0);
                        let mut clip_mask = None;
                        if let Some(path) = build_rounded_rect_path(
                            panel.rect.left,
                            panel.rect.top,
                            panel.rect.width(),
                            panel.rect.height(),
                            radius,
                        ) {
                            if let Some(mut mask) = tiny_skia::Mask::new(w, h) {
                                mask.fill_path(
                                    &path,
                                    tiny_skia::FillRule::Winding,
                                    true,
                                    tiny_skia::Transform::identity(),
                                );
                                clip_mask = Some(mask);
                            }
                        }
                        if (panel.fill_backdrop_argb >> 24) > 0 {
                            fill_rounded_rect(
                                &mut pixmap,
                                panel.rect,
                                radius,
                                panel.fill_backdrop_argb,
                            );
                        }
                        if let Some(asset) = self.assets.get(&panel.image) {
                            if let Some(src_pm) = asset.pixmap.as_ref() {
                                let (dl, dt, dr, db) = compute_cover_image_draw_rect(
                                    panel.rect.left,
                                    panel.rect.top,
                                    panel.rect.right,
                                    panel.rect.bottom,
                                    asset.image.width().max(1) as f32,
                                    asset.image.height().max(1) as f32,
                                    panel.image_scale,
                                    panel.image_offset_x,
                                    panel.image_offset_y,
                                );
                                draw_pixmap_rect(
                                    &mut pixmap,
                                    src_pm,
                                    RectF::new(dl, dt, dr, db),
                                    panel.image_opacity,
                                    clip_mask.as_ref(),
                                );
                            }
                        }
                        if (panel.border_argb >> 24) > 0 && panel.border_width_px > 0.0 {
                            let half = panel.border_width_px * 0.5;
                            stroke_rounded_rect(
                                &mut pixmap,
                                RectF::new(
                                    panel.rect.left + half,
                                    panel.rect.top + half,
                                    panel.rect.right - half,
                                    panel.rect.bottom - half,
                                ),
                                (radius - half).max(0.0),
                                panel.border_argb,
                                panel.border_width_px,
                            );
                        }
                    } else if let Some(asset) = self.assets.get(&panel.image) {
                        let dst_w = panel.rect.width().round().max(1.0) as u32;
                        let dst_h = panel.rect.height().round().max(1.0) as u32;
                        let art_scale = if panel.art_scale > 0.0 {
                            panel.art_scale
                        } else {
                            layout.content_scale
                        };
                        let sliced = render_nine_slice_rgba_scaled(
                            &asset.image,
                            dst_w,
                            dst_h,
                            panel.h_slice,
                            panel.v_slice,
                            art_scale,
                        );
                        if let Some(pm) = rgba_to_premultiplied_pixmap(&sliced) {
                            draw_pixmap_rect(
                                &mut pixmap,
                                &pm,
                                panel.rect,
                                panel.image_opacity,
                                None,
                            );
                        }
                    }
                }
            } else {
                let eff_bg = if (layout.backdrop_argb >> 24) > 0 {
                    layout.backdrop_argb
                } else {
                    skin.effective_backdrop
                };
                fill_rounded_rect(
                    &mut pixmap,
                    RectF::new(0.0, 0.0, w as f32, h as f32),
                    layout.board_radius_px,
                    eff_bg,
                );
                if (layout.border_argb >> 24) > 0 && layout.border_width_px > 0.0 {
                    let half = layout.border_width_px * 0.5;
                    stroke_rounded_rect(
                        &mut pixmap,
                        RectF::new(half, half, w as f32 - half, h as f32 - half),
                        (layout.board_radius_px - half).max(0.0),
                        layout.border_argb,
                        layout.border_width_px,
                    );
                }
            }

            // Below-text overlays (first valid sticker mirrors Fcitx5 single Overlay)
            for ov in &layout.overlays {
                if !ov.above_text {
                    if let Some(asset) = self.assets.get(&ov.image) {
                        if let Some(pm) = asset.pixmap.as_ref() {
                            draw_pixmap_rect(&mut pixmap, pm, ov.rect, 1.0, None);
                        }
                    }
                }
            }

            // Separator
            if layout.separator.enabled && !layout.separator.rect.empty() {
                if let Some(asset) = self.assets.get(&layout.separator.image) {
                    if let Some(pm) = asset.pixmap.as_ref() {
                        draw_pixmap_rect(&mut pixmap, pm, layout.separator.rect, 1.0, None);
                    }
                } else if (layout.separator.color_argb >> 24) > 0 {
                    fill_rounded_rect(
                        &mut pixmap,
                        layout.separator.rect,
                        0.0,
                        layout.separator.color_argb,
                    );
                }
            }

            // Preedit
            if !layout.fitted_preedit.is_empty() {
                draw_text_sw(
                    &mut pixmap,
                    &layout.fitted_preedit,
                    &fonts.preedit,
                    layout.preedit_rect,
                    layout.preedit_argb,
                    layout.text_shadow_argb,
                    false,
                    None,
                );
            }

            // Candidates (in Fcitx5 ClassicUI only the highlighted candidate has pill fill)
            for slot in &layout.slots {
                if slot.strong {
                    if let Some(asset) = self.assets.get(&slot.highlight_image) {
                        let dst_w = slot.pill_rect.width().round().max(1.0) as u32;
                        let dst_h = slot.pill_rect.height().round().max(1.0) as u32;
                        let hs = SliceAxis {
                            mode: SliceMode::Stretch,
                            start: slot.highlight_slice.left,
                            end: slot.highlight_slice.right,
                        };
                        let vs = SliceAxis {
                            mode: SliceMode::Stretch,
                            start: slot.highlight_slice.top,
                            end: slot.highlight_slice.bottom,
                        };
                        let sliced = render_nine_slice_rgba_scaled(
                            &asset.image,
                            dst_w,
                            dst_h,
                            hs,
                            vs,
                            layout.content_scale,
                        );
                        if let Some(pm) = rgba_to_premultiplied_pixmap(&sliced) {
                            draw_pixmap_rect(&mut pixmap, &pm, slot.pill_rect, 1.0, None);
                        }
                    } else if (slot.pill_fill_argb >> 24) > 0 {
                        fill_rounded_rect(
                            &mut pixmap,
                            slot.pill_rect,
                            slot.pill_radius_px,
                            slot.pill_fill_argb,
                        );
                    }
                }
                if !slot.number_label.is_empty() {
                    draw_text_sw(
                        &mut pixmap,
                        &slot.number_label,
                        &fonts.number,
                        slot.number_rect,
                        slot.num_argb,
                        layout.text_shadow_argb,
                        false,
                        Some(layout.candidates_clip_rect),
                    );
                }
                let mut text_rc = slot.text_rect;
                text_rc.right += 4.0;
                draw_text_sw(
                    &mut pixmap,
                    &slot.text,
                    if slot.is_bold {
                        &fonts.cand_bold
                    } else {
                        &fonts.cand_normal
                    },
                    text_rc,
                    slot.text_argb,
                    layout.text_shadow_argb,
                    false,
                    Some(layout.candidates_clip_rect),
                );
                if !slot.comment.is_empty() && !slot.comment_rect.empty() {
                    let mut c_rc = slot.comment_rect;
                    c_rc.right += 4.0;
                    draw_text_sw(
                        &mut pixmap,
                        &slot.comment,
                        &fonts.comment,
                        c_rc,
                        slot.comment_argb,
                        layout.text_shadow_argb,
                        false,
                        Some(layout.candidates_clip_rect),
                    );
                }
            }

            // Page arrows (only when package provides or builtin)
            if layout.show_page_arrows {
                if let Some(asset) = self.assets.get(&layout.prev_image) {
                    if let Some(pm) = asset.pixmap.as_ref() {
                        draw_pixmap_rect(
                            &mut pixmap,
                            pm,
                            layout.prev_rect,
                            if layout.has_prev_page { 1.0 } else { 0.35 },
                            None,
                        );
                    }
                } else if !layout.prev_rect.empty() {
                    draw_text_sw(
                        &mut pixmap,
                        "\u{2039}",
                        &fonts.control,
                        layout.prev_rect,
                        layout.prev_argb,
                        layout.text_shadow_argb,
                        true,
                        None,
                    );
                }
                if let Some(asset) = self.assets.get(&layout.next_image) {
                    if let Some(pm) = asset.pixmap.as_ref() {
                        draw_pixmap_rect(
                            &mut pixmap,
                            pm,
                            layout.next_rect,
                            if layout.has_next_page { 1.0 } else { 0.35 },
                            None,
                        );
                    }
                } else if !layout.next_rect.empty() {
                    draw_text_sw(
                        &mut pixmap,
                        "\u{203A}",
                        &fonts.control,
                        layout.next_rect,
                        layout.next_argb,
                        layout.text_shadow_argb,
                        true,
                        None,
                    );
                }
            }

            // Above-text overlays
            for ov in &layout.overlays {
                if ov.above_text {
                    if let Some(asset) = self.assets.get(&ov.image) {
                        if let Some(pm) = asset.pixmap.as_ref() {
                            draw_pixmap_rect(&mut pixmap, pm, ov.rect, 1.0, None);
                        }
                    }
                }
            }

            if layout.window_alpha < 255 {
                let factor = layout.window_alpha as u32;
                for b in pixmap.data_mut() {
                    *b = ((*b as u32 * factor + 127) / 255) as u8;
                }
            }

            let buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(
                pixmap.data(),
                w,
                h,
            );
            let (drag_ref_w_px, drag_ref_h_px) = primary_panel_drag_ref_px(&layout);
            Some(RenderedPreviewFrame {
                image: slint::Image::from_rgba8_premultiplied(buf),
                width_px: w,
                height_px: h,
                logical_w: w as f32 / dpi_scale,
                logical_h: h as f32 / dpi_scale,
                drag_ref_w_px,
                drag_ref_h_px,
                is_animated: false,
                frame_delay_ms: 0,
            })
        }

        pub fn render_statusbar(
            &mut self,
            _skin: &SkinTokens,
            _cfg: &SkinConfig,
            _pkg_and_dir: Option<(&SkinPackage, &Path)>,
            _dpi: u32,
            _elapsed_ms: u64,
        ) -> Option<RenderedStatusBarFrame> {
            None
        }
    }
}

#[cfg(not(windows))]
pub use linux_sw::LinuxPreviewRenderer as D2dPreviewRenderer;

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skin_settings::{resolve_effective_skin, SystemThemeState};

    struct MockMeasurer {
        scale: f32,
    }

    impl TextMeasurer for MockMeasurer {
        fn measure_width(&self, utf8: &str, role: PopupFontRole) -> f32 {
            if utf8.is_empty() {
                return 0.0;
            }
            let per_char = match role {
                PopupFontRole::Preedit => 8.0,
                PopupFontRole::CandidateNormal | PopupFontRole::CandidateBold => {
                    if utf8.as_bytes()[0] >= 0x80 {
                        17.0
                    } else {
                        10.0
                    }
                }
                PopupFontRole::Number => 7.0,
                PopupFontRole::Comment => 6.0,
                PopupFontRole::Control => 15.0,
            };
            utf8.chars().count() as f32 * per_char * self.scale
        }
    }

    fn sample_state(n: usize, preedit: &str, with_comment: bool) -> PreviewPopupState {
        let words = [
            ("你好", "nǐ hǎo"),
            ("你哈", "nǐ hā"),
            ("拟好", "nǐ hǎo"),
            ("泥嚎", "ní háo"),
            ("逆号", "nì hào"),
            ("尼", "ní"),
            ("泥", "ní"),
            ("逆", "nì"),
            ("腻", "nì"),
        ];
        PreviewPopupState {
            preedit: preedit.to_string(),
            candidates: words
                .iter()
                .take(n)
                .map(|(w, py)| PreviewCandidate {
                    text: (*w).to_string(),
                    comment: if with_comment {
                        (*py).to_string()
                    } else {
                        String::new()
                    },
                })
                .collect(),
            has_prev_page: false,
            has_next_page: true,
            ascii_mode: false,
        }
    }

    #[test]
    fn m3_horizontal_and_vertical_match_cpp_metrics() {
        let mut cfg = SkinConfig::default();
        let sys = SystemThemeState::default();
        let skin = resolve_effective_skin(&cfg, sys);
        let sizes = HashMap::new();
        let style = PopupStyleContext {
            skin: &skin,
            config: &cfg,
            package: None,
            image_sizes: &sizes,
        };
        let m = MockMeasurer { scale: 1.0 };
        let st = sample_state(9, "ni'hao", false);

        let lo_h = compute_popup_layout_styled(&st, &style, 96, 1920, &m);
        assert!(!lo_h.image_skinned);
        assert!(!lo_h.vertical);
        assert_eq!(lo_h.height_px, 64);
        assert_eq!(lo_h.slots.len(), 9);
        assert!(lo_h.slots[0].is_bold);
        assert!(!lo_h.slots[1].is_bold);
        assert_eq!(lo_h.lang_label, "中");
        assert!(lo_h.lang_pill_argb != 0);

        cfg.orientation = "vertical".to_string();
        let style_v = PopupStyleContext {
            skin: &skin,
            config: &cfg,
            package: None,
            image_sizes: &sizes,
        };
        let lo_v = compute_popup_layout_styled(&st, &style_v, 96, 1920, &m);
        assert!(lo_v.vertical);
        assert_eq!(lo_v.slots.len(), 9);
        assert!(lo_v.height_px > 250);
    }

    #[test]
    fn cover_mode_keeps_compact_size_for_4k_wallpaper_and_tracks_drag_1_to_1() {
        let mut pkg = SkinPackage::default();
        pkg.horizontal_combined.image = "bg_h1.jpg".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::Cover;
        pkg.horizontal_combined.image_scale = 1.5;
        pkg.horizontal_combined.image_offset_x = 0.1;
        pkg.horizontal_combined.image_offset_y = -0.2;

        let mut sizes = HashMap::new();
        sizes.insert(
            "bg_h1.jpg".to_string(),
            ImageSize {
                width: 3840,
                height: 2160,
                opaque_left: 0,
                opaque_top: 0,
                opaque_right: 3840,
                opaque_bottom: 2160,
                frame_inner_top: 0,
                frame_inner_bottom: 0,
            },
        );

        let cfg = SkinConfig::default();
        let skin = resolve_effective_skin(&cfg, SystemThemeState::default());
        let style = PopupStyleContext {
            skin: &skin,
            config: &cfg,
            package: Some(&pkg),
            image_sizes: &sizes,
        };
        let m = MockMeasurer { scale: 1.0 };
        let st = sample_state(5, "ni'hao", false);

        let lo = compute_popup_layout_styled(&st, &style, 96, 1920, &m);
        assert!(lo.image_skinned);
        assert!(lo.width_px < 700 && lo.height_px < 120);
        assert_eq!(lo.image_panels.len(), 1);
        assert_eq!(lo.image_panels[0].fit_mode, ImageFitMode::Cover);

        // Verify 1:1 drag divisor math
        let (ref_w, ref_h) = primary_panel_drag_ref_px(&lo);
        let p = &lo.image_panels[0];
        let (l0, t0, _, _) = compute_cover_image_draw_rect(
            p.rect.left,
            p.rect.top,
            p.rect.right,
            p.rect.bottom,
            p.src_width as f32,
            p.src_height as f32,
            p.image_scale,
            p.image_offset_x,
            p.image_offset_y,
        );
        let dx = 25.0f32;
        let dy = -14.0f32;
        let (l1, t1, _, _) = compute_cover_image_draw_rect(
            p.rect.left,
            p.rect.top,
            p.rect.right,
            p.rect.bottom,
            p.src_width as f32,
            p.src_height as f32,
            p.image_scale,
            p.image_offset_x + dx / ref_w,
            p.image_offset_y + dy / ref_h,
        );
        assert!(((l1 - l0) - dx).abs() < 0.01);
        assert!(((t1 - t0) - dy).abs() < 0.01);
    }

    #[test]
    fn nine_slice_offset_expands_canvas_without_clipping() {
        let mut pkg = SkinPackage::default();
        pkg.horizontal_combined.image = "frame.png".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::NineSlice;
        pkg.horizontal_combined.image_scale = 1.0;
        pkg.horizontal_combined.image_offset_x = -0.15;
        pkg.horizontal_combined.image_offset_y = 0.1;

        let mut sizes = HashMap::new();
        sizes.insert(
            "frame.png".to_string(),
            ImageSize {
                width: 360,
                height: 96,
                opaque_left: 0,
                opaque_top: 0,
                opaque_right: 360,
                opaque_bottom: 96,
                frame_inner_top: 12,
                frame_inner_bottom: 84,
            },
        );
        let cfg = SkinConfig::default();
        let skin = resolve_effective_skin(&cfg, SystemThemeState::default());
        let style = PopupStyleContext {
            skin: &skin,
            config: &cfg,
            package: Some(&pkg),
            image_sizes: &sizes,
        };
        let m = MockMeasurer { scale: 1.0 };
        let st = sample_state(5, "ni'hao", false);
        let lo = compute_popup_layout_styled(&st, &style, 96, 1920, &m);
        assert_eq!(lo.image_panels.len(), 1);
        let rc = lo.image_panels[0].rect;
        assert!(rc.left >= 0.0 && rc.top >= 0.0);
        assert!(rc.right <= lo.width_px as f32 + 0.5);
        assert!(rc.bottom <= lo.height_px as f32 + 0.5);
    }

    #[cfg(not(windows))]
    #[test]
    fn linux_software_renderer_renders_builtin_and_gif_skin() {
        use image::codecs::gif::GifEncoder;
        use image::{Delay, Frame, ImageBuffer, Rgba};
        use std::time::{SystemTime, UNIX_EPOCH};

        let mut renderer = D2dPreviewRenderer::default();
        let cfg = SkinConfig {
            preset: "qingci".to_string(),
            ..SkinConfig::default()
        };
        let skin = resolve_effective_skin(&cfg, SystemThemeState::default());
        let st = sample_state(5, "ni'hao", false);
        let builtin_frame = renderer
            .render_popup(&st, &skin, &cfg, None, 96, 0)
            .expect("builtin linux preview should render");
        assert!(builtin_frame.width_px > 40);
        assert!(builtin_frame.height_px > 20);
        assert!(!builtin_frame.is_animated);

        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let tmp_dir = std::env::temp_dir().join(format!("zg_linux_preview_{nanos}"));
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let gif_path = tmp_dir.join("bg.gif");
        {
            let file = std::fs::File::create(&gif_path).unwrap();
            let mut enc = GifEncoder::new(file);
            let f1 = Frame::from_parts(
                ImageBuffer::from_pixel(40, 40, Rgba([40, 120, 200, 255])),
                0,
                0,
                Delay::from_numer_denom_ms(80, 1),
            );
            let f2 = Frame::from_parts(
                ImageBuffer::from_pixel(40, 40, Rgba([200, 40, 40, 255])),
                0,
                0,
                Delay::from_numer_denom_ms(80, 1),
            );
            enc.encode_frames([f1, f2]).unwrap();
        }
        let mut pkg = SkinPackage::default();
        pkg.horizontal_combined.image = "bg.gif".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::Cover;
        let gif_frame = renderer
            .render_popup(&st, &skin, &cfg, Some((&pkg, &tmp_dir)), 96, 0)
            .expect("gif linux preview should flatten and render");
        assert!(gif_frame.width_px > 40);
        assert!(!gif_frame.is_animated);
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    #[test]
    fn nineslice_font_size_decouples_from_scale_and_supports_50_pct() {
        let mut pkg = SkinPackage::default();
        pkg.display.font_size = 24;
        pkg.horizontal_combined.image = "emma_h1.png".to_string();
        pkg.horizontal_combined.image_mode = ImageFitMode::NineSlice;
        pkg.horizontal_combined.pinyin_margin = MarginBox {
            top: 76,
            bottom: 5,
            left: 24,
            right: 78,
        };
        pkg.horizontal_combined.candidate_margin = MarginBox {
            top: 5,
            bottom: 0,
            left: 22,
            right: 135,
        };
        pkg.horizontal_combined.separator.enabled = true;
        pkg.horizontal_combined.separator.thickness = 1;

        let mut sizes = HashMap::new();
        sizes.insert(
            "emma_h1.png".to_string(),
            ImageSize {
                width: 448,
                height: 150,
                opaque_left: 2,
                opaque_top: 1,
                opaque_right: 447,
                opaque_bottom: 147,
                frame_inner_top: 70,
                frame_inner_bottom: 138,
            },
        );

        let st = sample_state(5, "ni'hao", false);
        for fs_val in [14, 16, 20, 22] {
            let cfg = SkinConfig {
                font_size: fs_val,
                scale_pct: 100,
                ..SkinConfig::default()
            };
            let skin = resolve_effective_skin(&cfg, SystemThemeState::default());
            let style = PopupStyleContext {
                skin: &skin,
                config: &cfg,
                package: Some(&pkg),
                image_sizes: &sizes,
            };
            let m = MockMeasurer {
                scale: (fs_val as f32 / 14.0),
            };
            let lo = compute_popup_layout_styled(&st, &style, 96, 1920, &m);
            assert_eq!(lo.height_px, 150, "font_size={fs_val}");
            assert!((lo.image_panels[0].art_scale - 1.0).abs() < 0.001);
            assert!(lo.preedit_rect.top >= 70.0);
            assert!(lo.slots[0].text_rect.bottom <= 138.0);
        }

        let cfg50 = SkinConfig {
            font_size: 14,
            scale_pct: 50,
            ..SkinConfig::default()
        };
        let skin50 = resolve_effective_skin(&cfg50, SystemThemeState::default());
        let style50 = PopupStyleContext {
            skin: &skin50,
            config: &cfg50,
            package: Some(&pkg),
            image_sizes: &sizes,
        };
        let lo50 = compute_popup_layout_styled(&st, &style50, 96, 1920, &MockMeasurer { scale: 0.5 });
        assert_eq!(lo50.height_px, 75);
        assert!((lo50.image_panels[0].art_scale - 0.5).abs() < 0.001);

        let cfg36 = SkinConfig {
            font_size: 36,
            scale_pct: 100,
            ..SkinConfig::default()
        };
        let skin36 = resolve_effective_skin(&cfg36, SystemThemeState::default());
        let style36 = PopupStyleContext {
            skin: &skin36,
            config: &cfg36,
            package: Some(&pkg),
            image_sizes: &sizes,
        };
        let lo36 = compute_popup_layout_styled(&st, &style36, 96, 1920, &MockMeasurer { scale: 2.5 });
        let sc36 = lo36.image_panels[0].art_scale;
        assert!(sc36 > 1.35);
        assert!(lo36.preedit_rect.top >= 70.0 * sc36);
        assert!(lo36.slots[0].text_rect.bottom <= 138.0 * sc36 + 0.5);
    }
}
