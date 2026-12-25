#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later
"""Package ZheGuang IME Windows artifacts into self-extracting ZheGuangSetup.exe."""

from __future__ import annotations

import argparse
import shutil
import struct
import subprocess
import sys
import tempfile
import zlib
from pathlib import Path

PACK_MAGIC = b"ZGPACK01"
TRAILER_MAGIC = b"ZGSETUP1"

DATA_FILES = (
    ("core/src/main/resources/han_t2s.tsv.gz", "han_t2s.tsv.gz"),
    ("core/src/main/resources/han_s2t.tsv.gz", "han_s2t.tsv.gz"),
    ("core/src/main/resources/symbol_names.tsv", "symbol_names.tsv"),
    ("core/src/main/resources/assoc_zh.tsv.gz", "assoc_zh.tsv.gz"),
    ("core/src/main/resources/assoc_char.tsv.gz", "assoc_char.tsv.gz"),
    ("core/src/main/resources/asr_probe.wav", "asr_probe.wav"),
    ("engine/src/main/resources/rare_chars.tsv.gz", "rare_chars.tsv.gz"),
    ("engine/src/main/resources/common_chars.txt", "common_chars.txt"),
)


def _find_first_file(candidates: list[Path], label: str) -> Path:
    for p in candidates:
        if p.is_file():
            return p
    raise FileNotFoundError(
        f"Missing {label}. Checked: " + ", ".join(str(c) for c in candidates)
    )


def _find_first_dir(candidates: list[Path]) -> Path | None:
    for p in candidates:
        if p.is_dir():
            return p
    return None


def _collect_dir_entries(base_dir: Path, archive_prefix: str, entries: list[tuple[str, bytes]]) -> None:
    for p in sorted(base_dir.rglob("*")):
        if not p.is_file():
            continue
        rel = p.relative_to(base_dir).as_posix()
        arc_path = f"{archive_prefix}/{rel}" if archive_prefix else rel
        entries.append((arc_path, p.read_bytes()))


def _build_pack_blob(entries: list[tuple[str, bytes]]) -> bytes:
    parts = [PACK_MAGIC, struct.pack("<I", len(entries))]
    for rel_path, data in entries:
        rel_bytes = rel_path.encode("utf-8")
        if not rel_bytes or len(rel_bytes) > 1024:
            raise ValueError(f"Invalid archive path length: {rel_path}")
        crc = zlib.crc32(data) & 0xFFFFFFFF
        parts.append(struct.pack("<H", len(rel_bytes)))
        parts.append(rel_bytes)
        parts.append(struct.pack("<QI", len(data), crc))
        parts.append(data)
    return b"".join(parts)


def _write_setup_exe(stub_path: Path, entries: list[tuple[str, bytes]], out_path: Path) -> tuple[int, int]:
    raw_blob = _build_pack_blob(entries)
    compressed = zlib.compress(raw_blob, level=6)
    comp_crc = zlib.crc32(compressed) & 0xFFFFFFFF
    footer = struct.pack("<QI8s", len(compressed), comp_crc, TRAILER_MAGIC)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with stub_path.open("rb") as src, out_path.open("wb") as dst:
        shutil.copyfileobj(src, dst, length=64 * 1024)
        dst.write(compressed)
        dst.write(footer)
    return len(raw_blob), len(compressed)


def main(argv: list[str] | None = None) -> int:
    repo_root = Path(__file__).resolve().parents[2]
    win_root = repo_root / "windows"

    parser = argparse.ArgumentParser(description="Pack ZheGuangSetup.exe installer")
    parser.add_argument("--bin-dir", default=str(win_root / "build-x64"))
    parser.add_argument("--x86-bin-dir", default=str(win_root / "build-x86"))
    parser.add_argument("--stub", default="")
    parser.add_argument("--sync-dir", default="")
    parser.add_argument("--shared-dir", default="")
    parser.add_argument("--data-dir", default="")
    parser.add_argument("--ort-dir", default="")
    parser.add_argument("--out", default=str(win_root / "build" / "ZheGuangSetup.exe"))
    parser.add_argument("--also-copy", default=str(win_root / "build-x64" / "ZheGuangSetup.exe"))
    parser.add_argument("--skip-sync", action="store_true", help="Do not fail if zheguang-sync is absent")
    args = parser.parse_args(argv)

    bin_dir = Path(args.bin_dir)
    x86_bin_dir = Path(args.x86_bin_dir)

    stub_path = (
        Path(args.stub)
        if args.stub
        else _find_first_file(
            [
                bin_dir / "ZheGuangSetupStub.exe",
                bin_dir / "Release" / "ZheGuangSetupStub.exe",
            ],
            "ZheGuangSetupStub.exe",
        )
    )

    entries: list[tuple[str, bytes]] = []

    required_x64 = (
        "ZheGuangServer.exe",
        "ZheGuangClipboard.exe",
        "ZheGuangTSF64.dll",
        "zheguang-cli.exe",
        "zheguang-speech.exe",
        "ZheGuangSettings.exe",
        "Uninstall.exe",
    )
    for name in required_x64:
        p = _find_first_file([bin_dir / name, bin_dir / "Release" / name], name)
        entries.append((name, p.read_bytes()))

    tsf32 = _find_first_file(
        [
            x86_bin_dir / "ZheGuangTSF32.dll",
            x86_bin_dir / "Release" / "ZheGuangTSF32.dll",
            bin_dir / "ZheGuangTSF32.dll",
            bin_dir / "Release" / "ZheGuangTSF32.dll",
        ],
        "ZheGuangTSF32.dll",
    )
    entries.append(("ZheGuangTSF32.dll", tsf32.read_bytes()))

    # Both candidate ranking and optional sentence correction use this runtime.
    ort_candidates: list[Path] = []
    if args.ort_dir:
        ort_candidates.append(Path(args.ort_dir) / "onnxruntime.dll")
    ort_candidates += [
        bin_dir / "onnxruntime.dll",
        bin_dir / "Release" / "onnxruntime.dll",
        Path("C:/deps/bin/onnxruntime.dll"),
    ]
    for ort_dll in ort_candidates:
        if ort_dll.is_file():
            entries.append(("onnxruntime.dll", ort_dll.read_bytes()))
            break
    else:
        raise FileNotFoundError("Missing onnxruntime.dll for candidate ranking")

    # sherpa-onnx C API shared runtime used by zheguang-speech.exe (shares onnxruntime.dll).
    sherpa_candidates: list[Path] = []
    if args.ort_dir:
        sherpa_candidates.append(Path(args.ort_dir) / "sherpa-onnx-c-api.dll")
    sherpa_candidates += [
        bin_dir / "sherpa-onnx-c-api.dll",
        bin_dir / "Release" / "sherpa-onnx-c-api.dll",
        Path("C:/deps/bin/sherpa-onnx-c-api.dll"),
    ]
    for sherpa_dll in sherpa_candidates:
        if sherpa_dll.is_file():
            entries.append(("sherpa-onnx-c-api.dll", sherpa_dll.read_bytes()))
            break
    else:
        raise FileNotFoundError("Missing sherpa-onnx-c-api.dll for desktop voice ASR")

    # Locate or build standalone Rust zheguang-sync.exe (or legacy app-image fallback).
    sync_candidates = [Path(args.sync_dir)] if args.sync_dir else []
    sync_candidates += [
        bin_dir,
        repo_root / "desktop-sync-rs" / "target" / "release",
        win_root / "build" / "zheguang-sync",
        win_root / "build",
    ]
    sync_exe: Path | None = None
    sync_legacy_dir: Path | None = None
    for cand in sync_candidates:
        exe_cand = cand / "zheguang-sync.exe"
        if exe_cand.is_file():
            sync_exe = exe_cand
            if (cand / "app").is_dir() and (cand / "runtime").is_dir():
                sync_legacy_dir = cand
            break

    if sync_exe is None and not args.skip_sync:
        sync_manifest = repo_root / "desktop-sync-rs" / "Cargo.toml"
        cargo_exe = shutil.which("cargo")
        if sync_manifest.is_file() and cargo_exe:
            print(f"Building Rust zheguang-sync.exe via {cargo_exe} ...")
            subprocess.run(
                [cargo_exe, "build", "--release", "--manifest-path", str(sync_manifest)],
                check=True,
            )
            built = repo_root / "desktop-sync-rs" / "target" / "release" / "zheguang-sync.exe"
            if built.is_file():
                sync_exe = built

    if sync_exe is not None:
        entries.append(("zheguang-sync.exe", sync_exe.read_bytes()))
        if sync_legacy_dir is not None:
            _collect_dir_entries(sync_legacy_dir / "app", "app", entries)
            _collect_dir_entries(sync_legacy_dir / "runtime", "runtime", entries)
    elif not args.skip_sync:
        raise FileNotFoundError(
            "Missing zheguang-sync.exe and could not build desktop-sync-rs."
        )

    # Locate or generate shared/ Rime assets.
    temp_dirs: list[tempfile.TemporaryDirectory[str]] = []
    try:
        shared_dir = (
            Path(args.shared_dir)
            if args.shared_dir
            else _find_first_dir(
                [
                    win_root / "build" / "shared",
                    bin_dir / "shared",
                    bin_dir / "test_rime_shared",
                ]
            )
        )
        if shared_dir is None or not (shared_dir / "default.yaml").is_file():
            td = tempfile.TemporaryDirectory(prefix="zg_pack_shared_")
            temp_dirs.append(td)
            shared_dir = Path(td.name) / "shared"
            build_assets = repo_root / "linux" / "tools" / "build_assets.py"
            subprocess.run(
                [
                    sys.executable,
                    str(build_assets),
                    "--target-os",
                    "windows",
                    "--native-correction",
                    "--out",
                    str(shared_dir),
                ],
                check=True,
            )
        _collect_dir_entries(shared_dir, "shared", entries)
        # Prebuilt Rime directories may predate the bundled model.
        entries[:] = [entry for entry in entries if not entry[0].startswith("shared/rerank/")]
        _collect_dir_entries(repo_root / "engine-handwriting/src/main/assets/rerank", "shared/rerank", entries)

        # Locate or collect data/ pipeline tables.
        data_dir = (
            Path(args.data_dir)
            if args.data_dir
            else _find_first_dir(
                [
                    win_root / "build" / "data",
                    bin_dir / "data",
                ]
            )
        )
        if data_dir is not None and (data_dir / "symbol_names.tsv").is_file():
            _collect_dir_entries(data_dir, "data", entries)
        else:
            for rel_src, dst_name in DATA_FILES:
                src = repo_root / rel_src
                if not src.is_file():
                    raise FileNotFoundError(f"Missing data asset: {src}")
                entries.append((f"data/{dst_name}", src.read_bytes()))

        # Deduplicate while preserving deterministic sorted order.
        dedup: dict[str, bytes] = {}
        for rel_path, blob in entries:
            dedup[rel_path] = blob
        ordered_entries = sorted(dedup.items(), key=lambda kv: kv[0])

        out_path = Path(args.out)
        raw_bytes, comp_bytes = _write_setup_exe(stub_path, ordered_entries, out_path)
        if args.also_copy:
            copy_path = Path(args.also_copy)
            if copy_path.resolve() != out_path.resolve():
                copy_path.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(out_path, copy_path)

        final_size = out_path.stat().st_size
        print(
            f"Packed {len(ordered_entries)} entries "
            f"({raw_bytes / (1024 * 1024):.2f} MiB raw -> "
            f"{comp_bytes / (1024 * 1024):.2f} MiB compressed) into "
            f"{out_path} ({final_size / (1024 * 1024):.2f} MiB total)"
        )
    finally:
        for td in temp_dirs:
            td.cleanup()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
