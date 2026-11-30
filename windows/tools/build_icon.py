#!/usr/bin/env python3
"""Generate uniform circular app icons (Windows .ico/.png + Linux .png) from the launcher art."""

from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
SRC_WEBP = ROOT / "app" / "src" / "main" / "res" / "mipmap-xxxhdpi" / "ic_launcher_foreground.webp"
OUT_ICO = ROOT / "windows" / "common" / "zheguang.ico"
OUT_SETTINGS_PNG = ROOT / "desktop-settings-rs" / "assets" / "zheguang.png"
OUT_LINUX_PNG = ROOT / "linux" / "gui" / "dev.yunluo.zheguang.Settings.png"
OUT_LINUX_ICONS_DIR = ROOT / "linux" / "gui" / "icons"
LINUX_ICON_SIZES = (16, 22, 24, 32, 48, 64, 128, 256)


def main() -> None:
    src = Image.open(SRC_WEBP).convert("RGBA")
    # Foreground content bbox inside 432x432 is (67, 86, 354, 359).
    # 292x292 crop flush with both the left (x=67) and bottom (y=359) artwork edges
    # avoids any straight crop seams inside the circle while keeping the face bold at 16px.
    crop = src.crop((67, 67, 359, 359)).resize((1024, 1024), Image.Resampling.LANCZOS)

    # Smooth circular mask (4x supersampled at 1024x1024 for crisp anti-aliased edges).
    mask = Image.new("L", (1024, 1024), 0)
    draw = ImageDraw.Draw(mask)
    draw.ellipse((0, 0, 1023, 1023), fill=255)

    out = Image.new("RGBA", (1024, 1024), (0, 0, 0, 0))
    out.paste(crop, (0, 0), mask)

    base = out.resize((256, 256), Image.Resampling.LANCZOS)
    sizes = [(16, 16), (20, 20), (24, 24), (32, 32), (40, 40), (48, 48), (64, 64), (128, 128), (256, 256)]
    OUT_ICO.parent.mkdir(parents=True, exist_ok=True)
    base.save(OUT_ICO, format="ICO", sizes=sizes)
    print(f"Wrote {OUT_ICO} ({OUT_ICO.stat().st_size} bytes)")

    for png_path in (OUT_SETTINGS_PNG, OUT_LINUX_PNG):
        png_path.parent.mkdir(parents=True, exist_ok=True)
        base.save(png_path, format="PNG", optimize=True)
        print(f"Wrote {png_path} ({png_path.stat().st_size} bytes)")

    OUT_LINUX_ICONS_DIR.mkdir(parents=True, exist_ok=True)
    for sz in LINUX_ICON_SIZES:
        resized = base if sz == 256 else out.resize((sz, sz), Image.Resampling.LANCZOS)
        dest = OUT_LINUX_ICONS_DIR / f"{sz}.png"
        resized.save(dest, format="PNG", optimize=True)
        print(f"Wrote {dest} ({dest.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
