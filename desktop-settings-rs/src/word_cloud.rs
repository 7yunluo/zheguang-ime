// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Archimedean elliptical spiral collision word cloud layout (1:1 port of Android
// StatsPage.kt WordCloudLayout and Linux zheguang-settings.py WordCloudWidget).

use std::f32::consts::TAU;

use crate::skin_tokens::MaterialScheme;

#[derive(Debug, Clone, PartialEq)]
pub struct PlacedWord {
    pub word: String,
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
    pub font_px: f32,
    pub font_weight: i32,
    pub color_argb: u32,
    pub selected: bool,
    pub dimmed: bool,
}

#[derive(Debug, Clone)]
pub struct WordCloudLayout {
    pub width: f32,
    pub height: f32,
    pub items: Vec<PlacedWord>,
}

fn lerp_channel(a: u32, b: u32, t: f32) -> u32 {
    let af = a as f32;
    let bf = b as f32;
    (af + (bf - af) * t).round().clamp(0.0, 255.0) as u32
}

fn lerp_argb(c1: u32, c2: u32, t: f32) -> u32 {
    let t = t.clamp(0.0, 1.0);
    let r = lerp_channel((c1 >> 16) & 0xFF, (c2 >> 16) & 0xFF, t);
    let g = lerp_channel((c1 >> 8) & 0xFF, (c2 >> 8) & 0xFF, t);
    let b = lerp_channel(c1 & 0xFF, c2 & 0xFF, t);
    0xFF00_0000 | (r << 16) | (g << 8) | b
}

fn word_weight(count: i32, min_c: i32, max_c: i32, index: usize, total: usize) -> f32 {
    if total <= 1 {
        return 1.0;
    }
    let rank_factor = 1.0 - (index as f32) / ((total - 1).max(1) as f32);
    if max_c <= min_c {
        return (0.22 + 0.58 * rank_factor).clamp(0.0, 1.0);
    }
    let range_ratio = ((count - min_c) as f32 / (max_c - min_c) as f32).clamp(0.0, 1.0);
    let max_ratio = (count as f32 / max_c as f32).clamp(0.0, 1.0);
    let freq_w = 0.68 * range_ratio.powf(0.62) + 0.32 * max_ratio.powf(0.62);
    (freq_w * 0.86 + rank_factor * 0.14).clamp(0.0, 1.0)
}

fn stable_hash_str(s: &str) -> u32 {
    let mut h: u32 = 2166136261;
    for b in s.as_bytes() {
        h ^= *b as u32;
        h = h.wrapping_mul(16777619);
    }
    h
}

/// Estimate rendered pill box (width, height) in logical pixels for Microsoft YaHei UI.
fn measure_word_box(word: &str, font_px: f32, font_weight: i32) -> (f32, f32) {
    let mut em_units = 0.0f32;
    for ch in word.chars() {
        let u = if ch >= '\u{2E80}' {
            1.04
        } else if matches!(
            ch,
            'i' | 'l' | 'I' | '1' | '.' | ',' | ':' | ';' | '!' | '|' | '\'' | ' '
        ) {
            0.38
        } else if matches!(ch, 'W' | 'M' | 'm' | 'w' | '@' | '%') {
            0.88
        } else if ch.is_ascii_uppercase() {
            0.70
        } else if ch.is_ascii() {
            0.58
        } else {
            0.96
        };
        em_units += u;
    }
    let bold_mul = if font_weight >= 700 {
        1.06
    } else if font_weight >= 600 {
        1.03
    } else {
        1.0
    };
    let text_w = (em_units * font_px * bold_mul).max(font_px);
    let pill_w = (text_w + 12.0).ceil();
    let pill_h = (font_px * 1.30 + 6.0).ceil();
    (pill_w, pill_h)
}

/// Lay out up to `words.len()` frequency-ranked words into an organic elliptical spiral cloud.
pub fn layout_word_cloud(
    words: &[(String, i32)],
    canvas_width: f32,
    min_height: f32,
    selected: Option<&str>,
    sc: MaterialScheme,
) -> WordCloudLayout {
    let width = canvas_width.clamp(320.0, 900.0);
    let min_h = min_height.max(160.0);
    if words.is_empty() {
        return WordCloudLayout {
            width,
            height: min_h,
            items: Vec::new(),
        };
    }

    let max_c = words.first().map(|(_, c)| *c).unwrap_or(1);
    let min_c = words.last().map(|(_, c)| *c).unwrap_or(1).min(max_c);
    let total = words.len();

    let mut seed: u32 = 0x0034_A9B1;
    for (w, c) in words {
        seed = seed
            .wrapping_mul(31)
            .wrapping_add(stable_hash_str(w).wrapping_mul(7))
            .wrapping_add(*c as u32);
    }

    let p1 = ((seed & 0xFF) as f32) * (TAU / 256.0);
    let p2 = (((seed >> 8) & 0xFF) as f32) * (TAU / 256.0);
    let p3 = (((seed >> 16) & 0xFF) as f32) * (TAU / 256.0);

    let contour_scale = |theta: f32| -> f32 {
        1.0 + 0.12 * (2.0 * theta + p1).cos()
            + 0.08 * (3.0 * theta + p2).sin()
            + 0.04 * (5.0 * theta + p3).cos()
    };

    struct Measured<'a> {
        word: &'a str,
        weight: f32,
        font_px: f32,
        font_weight: i32,
        w: f32,
        h: f32,
    }

    let mut measured = Vec::with_capacity(total);
    for (i, (w, c)) in words.iter().enumerate() {
        let wt = word_weight(*c, min_c, max_c, i, total);
        let font_px = (13.0 + 20.0 * wt).round();
        let font_weight = if wt >= 0.65 {
            700
        } else if wt >= 0.35 {
            600
        } else {
            400
        };
        let (bw, bh) = measure_word_box(w, font_px, font_weight);
        measured.push(Measured {
            word: w.as_str(),
            weight: wt,
            font_px,
            font_weight,
            w: bw,
            h: bh,
        });
    }

    let spiral_step = 2.2f32;
    let aspect = 1.48f32;
    let max_half_w = width * 0.5 - 8.0;

    // (cx, cy, hcw, hch, hbw, hbh)
    let mut placed: Vec<(f32, f32, f32, f32, f32, f32)> = Vec::with_capacity(total);

    for (i, m) in measured.iter().enumerate() {
        let hbw = m.w * 0.5;
        let hbh = m.h * 0.5;
        // Include breathing margin between neighboring word boxes so pills never touch.
        let hcw = hbw + 3.0;
        let hch = hbh + 2.0;

        if i == 0 {
            placed.push((0.0, 0.0, hcw, hch, hbw, hbh));
            continue;
        }

        let start_theta = (i as f32) * 2.3999632 + p1;
        let d_theta = 0.28f32;
        let mut best_cx = 0.0f32;
        let mut best_cy = 0.0f32;
        let mut best_score = f32::INFINITY;
        let mut found = 0usize;

        for step in 1..=1800 {
            let theta = start_theta + (step as f32) * d_theta;
            let radius = spiral_step * ((step as f32) * d_theta);
            let shape = contour_scale(theta);
            let cx = radius * aspect * shape * theta.cos();
            let cy = radius * shape * theta.sin();

            if hbw < max_half_w && (cx - hbw < -max_half_w || cx + hbw > max_half_w) {
                continue;
            }
            let mut overlap = false;
            for &(ocx, ocy, ohcw, ohch, _, _) in &placed {
                if (cx - ocx).abs() < hcw + ohcw && (cy - ocy).abs() < hch + ohch {
                    overlap = true;
                    break;
                }
            }
            if !overlap {
                let nx = cx / (aspect * shape);
                let ny = cy / shape;
                let score = nx * nx + ny * ny;
                if score < best_score {
                    best_score = score;
                    best_cx = cx;
                    best_cy = cy;
                }
                found += 1;
                if found >= 12 {
                    break;
                }
            }
        }
        placed.push((best_cx, best_cy, hcw, hch, hbw, hbh));
    }

    let mut min_x = f32::INFINITY;
    let mut max_x = f32::NEG_INFINITY;
    let mut min_y = f32::INFINITY;
    let mut max_y = f32::NEG_INFINITY;
    for &(bx, by, _, _, hbw, hbh) in &placed {
        min_x = min_x.min(bx - hbw);
        max_x = max_x.max(bx + hbw);
        min_y = min_y.min(by - hbh);
        max_y = max_y.max(by + hbh);
    }

    let cloud_cx = (min_x + max_x) * 0.5;
    let cloud_cy = (min_y + max_y) * 0.5;
    let needed_h = (max_y - min_y + 20.0).ceil();
    let height = needed_h.max(min_h);

    let mid_tone = lerp_argb(sc.on_surface_variant, sc.on_surface, 0.45);
    let mut items = Vec::with_capacity(total);

    for (i, m) in measured.iter().enumerate() {
        let (bx, by, _, _, hbw, hbh) = placed[i];
        let cx = width * 0.5 + (bx - cloud_cx);
        let cy = height * 0.5 + (by - cloud_cy);
        let x = (cx - hbw).clamp(2.0, (width - m.w - 2.0).max(2.0));
        let y = (cy - hbh).clamp(2.0, (height - m.h - 2.0).max(2.0));

        let color_argb = if m.weight >= 0.5 {
            lerp_argb(mid_tone, sc.primary, ((m.weight - 0.15) / 0.85).clamp(0.0, 1.0))
        } else {
            lerp_argb(sc.on_surface_variant, sc.primary, (0.25 + m.weight * 0.9).clamp(0.0, 1.0))
        };

        let is_sel = selected == Some(m.word);
        let is_dim = selected.is_some() && !is_sel;

        items.push(PlacedWord {
            word: m.word.to_string(),
            x,
            y,
            width: m.w,
            height: m.h,
            font_px: m.font_px,
            font_weight: m.font_weight,
            color_argb: if is_sel { sc.primary } else { color_argb },
            selected: is_sel,
            dimmed: is_dim,
        });
    }

    WordCloudLayout {
        width,
        height,
        items,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skin_tokens::tonal_spot;

    #[test]
    fn spiral_cloud_has_zero_overlaps_and_stays_in_bounds() {
        let words: Vec<(String, i32)> = vec![
            ("输入法", 88), ("词云", 62), ("晢珖", 55), ("今天", 49), ("没有", 41),
            ("可以", 37), ("我们", 33), ("应该", 28), ("时间", 25), ("系统", 21),
            ("设置", 19), ("Windows", 17), ("Linux", 15), ("安卓", 14), ("同步", 12),
            ("测试", 10), ("双拼", 9), ("拼音", 8), ("快捷键", 7), ("外观", 6),
            ("深色", 5), ("圆形", 4), ("图标", 4), ("流畅", 3), ("候选", 3),
        ]
        .into_iter()
        .map(|(w, c)| (w.to_string(), c))
        .collect();

        let sc = tonal_spot(0xFF4285F4, false);
        let cloud = layout_word_cloud(&words, 620.0, 210.0, Some("词云"), sc);
        assert_eq!(cloud.items.len(), words.len());
        assert!(cloud.height >= 210.0);

        // Top word is largest and selected/dimmed states match
        assert!(cloud.items[0].font_px > cloud.items.last().unwrap().font_px);
        assert!(cloud.items[1].selected && !cloud.items[1].dimmed);
        assert!(!cloud.items[0].selected && cloud.items[0].dimmed);

        // Every box lies within [0, width] x [0, height] and no pair overlaps
        for (i, a) in cloud.items.iter().enumerate() {
            assert!(a.x >= 0.0 && a.x + a.width <= cloud.width + 0.5);
            assert!(a.y >= 0.0 && a.y + a.height <= cloud.height + 0.5);
            for b in &cloud.items[i + 1..] {
                let x_overlap = a.x < b.x + b.width && a.x + a.width > b.x;
                let y_overlap = a.y < b.y + b.height && a.y + a.height > b.y;
                assert!(
                    !(x_overlap && y_overlap),
                    "Overlap between '{}' ({:?}) and '{}' ({:?})",
                    a.word,
                    (a.x, a.y, a.width, a.height),
                    b.word,
                    (b.x, b.y, b.width, b.height)
                );
            }
        }
    }

    #[test]
    fn empty_input_returns_empty_cloud() {
        let sc = tonal_spot(0xFF4285F4, true);
        let cloud = layout_word_cloud(&[], 620.0, 210.0, None, sc);
        assert!(cloud.items.is_empty());
        assert_eq!(cloud.height, 210.0);
    }
}
