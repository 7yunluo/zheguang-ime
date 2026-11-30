#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""生成 macOS 应用图标（ZheGuang.icns）与状态栏全彩头像图标（MenuIcon*.png）。"""

from __future__ import annotations

import shutil
import struct
import subprocess
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SRC_APP_ICON = REPO_ROOT / "desktop-settings-rs" / "assets" / "zheguang.png"
SRC_SMALL_ICON = REPO_ROOT / "linux" / "gui" / "icons" / "48.png"


def _resize_png_bytes_pillow(src: Path, size: int) -> bytes:
    import io
    from PIL import Image

    with Image.open(src) as img:
        rgba = img.convert("RGBA").resize((size, size), Image.Resampling.LANCZOS)
        buf = io.BytesIO()
        rgba.save(buf, format="PNG")
        return buf.getvalue()


def _resize_png_bytes_sips(src: Path, size: int, tmp_dir: Path) -> bytes:
    tmp_out = tmp_dir / f"icon_{size}.png"
    subprocess.run(
        ["sips", "-z", str(size), str(size), str(src), "--out", str(tmp_out)],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    return tmp_out.read_bytes()


def _load_resized_png(src: Path, size: int, tmp_dir: Path) -> bytes:
    try:
        return _resize_png_bytes_pillow(src, size)
    except ImportError:
        pass
    if shutil.which("sips"):
        return _resize_png_bytes_sips(src, size, tmp_dir)
    if shutil.which("magick"):
        tmp_out = tmp_dir / f"icon_{size}.png"
        subprocess.run(
            ["magick", str(src), "-resize", f"{size}x{size}", str(tmp_out)],
            check=True,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return tmp_out.read_bytes()
    return src.read_bytes()


def write_icns(src: Path, dst: Path, tmp_dir: Path) -> None:
    # macOS ICNS PNG-backed icon types
    specs = [
        (b"ic11", 32),
        (b"ic12", 64),
        (b"ic07", 128),
        (b"ic08", 256),
        (b"ic09", 512),
        (b"ic10", 1024),
    ]
    chunks = bytearray()
    for tag, size in specs:
        png = _load_resized_png(src, size, tmp_dir)
        chunks.extend(struct.pack(">4sI", tag, len(png) + 8))
        chunks.extend(png)
    total = 8 + len(chunks)
    dst.write_bytes(struct.pack(">4sI", b"icns", total) + bytes(chunks))


def main() -> int:
    out_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else (REPO_ROOT / "macos" / "build" / "icons")
    out_dir.mkdir(parents=True, exist_ok=True)
    tmp_dir = out_dir / "_tmp"
    tmp_dir.mkdir(parents=True, exist_ok=True)
    try:
        src = SRC_APP_ICON if SRC_APP_ICON.is_file() else SRC_SMALL_ICON
        if not src.is_file():
            raise FileNotFoundError(f"找不到应用图标源文件: {SRC_APP_ICON}")
        write_icns(src, out_dir / "ZheGuang.icns", tmp_dir)
        (out_dir / "MenuIcon.png").write_bytes(_load_resized_png(src, 18, tmp_dir))
        (out_dir / "MenuIcon@2x.png").write_bytes(_load_resized_png(src, 36, tmp_dir))
    finally:
        shutil.rmtree(tmp_dir, ignore_errors=True)
    print(f"已生成 macOS 图标资源: {out_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
