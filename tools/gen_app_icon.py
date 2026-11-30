#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""从 docs/icon-source.jpg 生成自适应启动图标。

自适应图标是 108dp 画布、只有中间 72dp 保证可见，所以：
取一个"可见窗口"（VISIBLE_CENTER / VISIBLE_SIDE），四周各留 18dp 环，
环里的内容会被启动器的形状遮罩裁掉。
"""

from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "docs" / "icon-source.jpg"
RES = ROOT / "app" / "src" / "main" / "res"

BACKGROUND = (54, 53, 58)

# 可见窗口：正方形，边长按源图比例给，中心按脸的位置微调
VISIBLE_SIDE = 1200
VISIBLE_CENTER = (615, 660)

DENSITIES = {
    "mdpi": 1.0,
    "hdpi": 1.5,
    "xhdpi": 2.0,
    "xxhdpi": 3.0,
    "xxxhdpi": 4.0,
}

CANVAS_DP = 108
VISIBLE_DP = 72


def build_foreground(source: Image.Image, size: int) -> Image.Image:
    """按可见窗口算出整张 108dp 画布，超出源图的部分补背景色。"""
    # 可见窗口边长 VISIBLE_SIDE 要铺满 72dp，整张画布是 108dp，所以按 1.5 倍取景
    crop_side = round(VISIBLE_SIDE * CANVAS_DP / VISIBLE_DP)
    left = round(VISIBLE_CENTER[0] - crop_side / 2)
    top = round(VISIBLE_CENTER[1] - crop_side / 2)

    canvas = Image.new("RGB", (crop_side, crop_side), BACKGROUND)
    source_rect = (left, top, left + crop_side, top + crop_side)
    overlap = (
        max(0, source_rect[0]),
        max(0, source_rect[1]),
        min(source.width, source_rect[2]),
        min(source.height, source_rect[3]),
    )
    if overlap[2] > overlap[0] and overlap[3] > overlap[1]:
        canvas.paste(
            source.crop(overlap),
            (overlap[0] - left, overlap[1] - top),
        )
    return canvas.resize((size, size), Image.LANCZOS).convert("RGBA")


def mask_preview(image: Image.Image) -> Image.Image:
    """按启动器的圆形遮罩裁一张预览，只看中间 72dp。"""
    size = image.size[0]
    visible = image.crop(
        (
            round(size * 18 / CANVAS_DP),
            round(size * 18 / CANVAS_DP),
            round(size * (18 + VISIBLE_DP) / CANVAS_DP),
            round(size * (18 + VISIBLE_DP) / CANVAS_DP),
        ),
    )
    mask = Image.new("L", visible.size, 0)
    ImageDraw.Draw(mask).ellipse((0, 0, visible.size[0] - 1, visible.size[1] - 1), fill=255)
    preview = Image.new("RGB", visible.size, (245, 245, 245))
    preview.paste(visible, (0, 0), mask)
    return preview


def main() -> None:
    source = Image.open(SOURCE).convert("RGB")

    for name, factor in DENSITIES.items():
        size = round(CANVAS_DP * factor)
        foreground = build_foreground(source, size)
        folder = RES / f"mipmap-{name}"
        folder.mkdir(parents=True, exist_ok=True)
        foreground.save(folder / "ic_launcher_foreground.webp", quality=92, method=6)
        if name == "xxxhdpi":
            mask_preview(foreground).save(ROOT / "build" / "icon-preview.png")


if __name__ == "__main__":
    (ROOT / "build").mkdir(exist_ok=True)
    main()
